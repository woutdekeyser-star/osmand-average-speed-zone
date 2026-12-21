package net.trajectcontrole.app

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.text.InputType
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.FileProvider
import java.io.File
import kotlin.concurrent.thread
import net.trajectcontrole.engine.GeoPoint
import net.trajectcontrole.engine.ReportPhoto
import net.trajectcontrole.engine.SharedLocation
import net.trajectcontrole.engine.Zone
import net.trajectcontrole.engine.ZoneReport
import net.trajectcontrole.engine.ZoneReports

/**
 * The edit zone screen. Opened without a zone it shows three buttons: a new zone while driving
 * (one tap at each camera), a new zone now (entered by hand or from photos), or a change to a zone
 * nearby. With a zone it shows the zone's details, and for a zone everyone has (built-in) buttons
 * for the kind of change to report: speed limit, camera position, cameras gone, estimate right.
 *
 * Save keeps the zone or the change in the user's own list only. Send opens the email app with the
 * report written out and the photos attached, addressed to [ZoneReports.REPORT_EMAIL]; the
 * prefilled GitHub issue form is the alternative for people with a GitHub account. Photos are taken
 * here with the phone's camera (not picked from the gallery), so the app knows where and when.
 */
class EditZoneActivity : Activity() {
    private lateinit var store: ZoneStore
    private lateinit var reports: ReportStore
    private lateinit var kind: ZoneReport.Kind
    private var change: String? = null
    private var original: Zone? = null
    private var targetId: String? = null
    private var pending: ReportStore.Pending? = null
    private val fromDraft get() = intent.getBooleanExtra(EXTRA_FROM_DRAFT, false)

    private lateinit var name: EditText
    private lateinit var limit: EditText
    private lateinit var cameras: EditText
    private lateinit var bothWays: CheckBox
    private lateinit var length: EditText
    private lateinit var enabled: CheckBox
    private lateinit var notes: EditText
    private lateinit var photoList: TextView

    private val photos = mutableListOf<ReportPhoto>()
    private var captureCamera: Int? = null
    private var captureFile: File? = null
    private var waitingPermissionFor: Int? = null

    private val main = Handler(Looper.getMainLooper())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        reports = ReportStore(this)
        store = ZoneStore(this)
        if (intent.getBooleanExtra(EXTRA_CHOOSER, false)) {
            title = "Add or change a zone"
            setContentView(buildChooser())
            return
        }
        val zoneId = intent.getStringExtra(EXTRA_ZONE_ID)
        original = zoneId?.let { id -> store.load().firstOrNull { it.id == id } }
        change = intent.getStringExtra(EXTRA_CHANGE)
        pending = intent.getStringExtra(EXTRA_PENDING_ID)?.let { reports.find(it) }
        val orig = original
        if (zoneId != null && orig == null) {
            Toast.makeText(this, "This zone is no longer in your list.", Toast.LENGTH_LONG).show()
            finish()
            return
        }
        targetId = orig?.baseId?.takeIf { ZoneStore.isShared(it) }
        kind = when {
            change == CHANGE_REMOVED -> ZoneReport.Kind.REMOVED
            targetId != null -> ZoneReport.Kind.CORRECTION
            else -> ZoneReport.Kind.NEW
        }
        if (change != null && targetId == null) {
            Toast.makeText(this, "This is your own zone: edit it and tap Save.", Toast.LENGTH_LONG).show()
            finish()
            return
        }
        setContentView(buildLayout())
        prefill()
        savedInstanceState?.let { restore(it) }
        renderPhotos()
    }

    // --- Add or change a zone: the three choices ----------------------------------------------

    private fun buildChooser(): View {
        val pad = (16 * resources.displayMetrics.density).toInt()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }
        root.addView(TextView(this).apply {
            text = "What do you want to do?"
            textSize = 18f
            setPadding(0, 0, 0, pad / 2)
        })
        root.addView(bigButton("New zone: register while driving by tapping the screen when passing a camera") { explainOneTap() })
        root.addView(bigButton("New zone: register manually") {
            open(this)
            finish()
        })
        root.addView(bigButton("Something changed in a zone near me") { pickNearbyZone() })
        return ScrollView(this).apply { addView(root) }
    }

    private fun bigButton(label: String, onClick: () -> Unit) = Button(this).apply {
        text = label
        isAllCaps = false
        val pad = (12 * resources.displayMetrics.density).toInt()
        setPadding(pad, pad, pad, pad)
        setOnClickListener { onClick() }
    }

    private fun explainOneTap() {
        AlertDialog.Builder(this)
            .setTitle("New zone while driving")
            .setMessage(
                "Tap Camera here when you pass the first camera, and again at the last one. The app saves both " +
                    "positions and the road in between, with a beep each time.\n\n" +
                    "The button is in this app's notification while monitoring runs. For a button on OsmAnd's map, " +
                    "open Menu, Configure screen, Left panel, Add widget, Trajectcontrole, Report camera.\n\n" +
                    "When you're parked, the zone waits on the main screen: add the speed limit and photos, then " +
                    "save it or send it.",
            )
            .setPositiveButton(if (TrackingService.isRunning) "OK" else "Start monitoring") { _, _ ->
                if (!TrackingService.isRunning) startMonitoring()
            }
            .show()
    }

    private fun startMonitoring() {
        val needed = buildList {
            add(Manifest.permission.ACCESS_FINE_LOCATION)
            if (android.os.Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
        }.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (needed.isNotEmpty()) {
            requestPermissions(needed.toTypedArray(), REQ_MONITOR_PERMISSIONS)
            return
        }
        TrackingService.start(this)
        toast("Monitoring started.")
    }

    /** The zones closest to the phone's last known position, to pick the one that changed. */
    private fun pickNearbyZone() {
        val lm = getSystemService(LOCATION_SERVICE) as LocationManager
        val here = try {
            listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
                .mapNotNull { lm.getLastKnownLocation(it) }.maxByOrNull { it.time }
        } catch (e: SecurityException) {
            null
        }
        val candidates = store.load().filterNot { it.id.endsWith(Zone.REVERSE_SUFFIX) }
        val sorted = if (here == null) {
            candidates.sortedBy { it.name }
        } else {
            val p = GeoPoint(here.latitude, here.longitude)
            candidates.sortedBy { z -> z.cameras.minOf { ZoneReports.length(listOf(p, it)) } }.take(20)
        }
        if (sorted.isEmpty()) {
            toast("No zones in the list.")
            return
        }
        AlertDialog.Builder(this)
            .setTitle(if (here == null) "Which zone?" else "Which zone? (nearest first)")
            .setItems(sorted.map { it.name }.toTypedArray()) { _, i ->
                open(this, zoneId = sorted[i].id)
                finish()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    // --- Layout ---------------------------------------------------------------------------------

    private fun buildLayout(): View {
        val pad = (16 * resources.displayMetrics.density).toInt()
        val form = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }
        fun field(id: Int, hint: String, type: Int = InputType.TYPE_CLASS_TEXT) = EditText(this).apply {
            this.id = id
            this.hint = hint
            inputType = type
        }
        val multi = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
        title = when {
            change == CHANGE_SPEED -> "Speed limit changed"
            change == CHANGE_POSITION -> "Camera in another place"
            change == CHANGE_REMOVED -> "Cameras are gone"
            change == CHANGE_CONFIRM -> "Estimate is right"
            original != null -> "Edit zone"
            else -> "New zone"
        }
        form.addView(TextView(this).apply {
            text = intro()
            setPadding(0, 0, 0, pad / 2)
        })
        val orig = original
        if (orig != null && change == null) {
            if (!intent.getBooleanExtra(EXTRA_FROM_MAP, false)) {
                // The map opens on top; Back returns here with any edits still in place.
                form.addView(Button(this).apply {
                    text = "Show map"
                    setOnClickListener { MapActivity.open(this@EditZoneActivity, focusZoneId = orig.id) }
                })
            }
            if (targetId != null) {
                form.addView(TextView(this).apply {
                    text = "Something changed? Pick what, to report it or save it:"
                    setPadding(0, pad / 2, 0, pad / 4)
                })
                val options = mutableListOf(
                    "Speed limit changed" to CHANGE_SPEED,
                    "A camera is in another place" to CHANGE_POSITION,
                    "The cameras are gone" to CHANGE_REMOVED,
                )
                if (ZoneReports.isEstimate(orig)) options.add(0, "This estimated zone is right" to CHANGE_CONFIRM)
                for ((label, code) in options) {
                    form.addView(bigButton(label) {
                        open(this, zoneId = orig.id, change = code)
                        finish()
                    })
                }
                form.addView(TextView(this).apply {
                    text = "Or edit the details below."
                    setPadding(0, pad / 2, 0, pad / 4)
                })
            }
        }
        name = field(ID_NAME, "Name: road and place, e.g. N9 Aalter - Maria-Aalter")
        limit = field(ID_LIMIT, "Speed limit (km/h)", InputType.TYPE_CLASS_NUMBER)
        cameras = field(
            ID_CAMERAS,
            "Cameras, one per line: latitude, longitude, in driving order. A photo taken at a camera fills its line.",
            multi,
        ).apply { minLines = 2 }
        bothWays = CheckBox(this).apply {
            id = ID_BOTH
            text = "Both directions (cameras on both sides of the road)"
        }
        length = field(
            ID_LENGTH, "Official length in metres, if a sign shows it (optional)",
            InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL,
        )
        enabled = CheckBox(this).apply {
            id = ID_ENABLED
            text = "Enabled"
            isChecked = true
        }
        notes = field(ID_NOTES, "Notes for the moderator", multi)
        form.addView(name)
        if (kind != ZoneReport.Kind.REMOVED) {
            listOf(limit, cameras, bothWays, length).forEach { form.addView(it) }
            if (original != null) form.addView(enabled)
        }

        form.addView(TextView(this).apply {
            text = "Photos"
            textSize = 18f
            setPadding(0, pad, 0, pad / 4)
        })
        form.addView(TextView(this).apply {
            text = "Only needed when you send the zone. Take the photos using the buttons below, not from your " +
                "gallery, so the app records where and when. Stand near the camera or sign and aim at it; keep faces and number plates out of the picture."
        })
        val cameraCount = if (kind == ZoneReport.Kind.REMOVED) original?.cameras?.size ?: 2 else 2
        for (i in 0 until cameraCount.coerceAtMost(4)) {
            form.addView(Button(this).apply {
                text = if (kind == ZoneReport.Kind.REMOVED) "Photo where camera ${i + 1} was" else "Photo of camera ${i + 1}"
                setOnClickListener { takePhoto(i) }
            })
        }
        if (kind != ZoneReport.Kind.REMOVED) {
            form.addView(Button(this).apply {
                text = "Photo of the speed sign"
                setOnClickListener { takePhoto(null) }
            })
        }
        photoList = TextView(this).apply { setPadding(0, pad / 2, 0, pad / 2) }
        form.addView(photoList)

        form.addView(Button(this).apply {
            text = if (kind == ZoneReport.Kind.REMOVED) "Save: delete it from my list" else "Save"
            setOnClickListener { save() }
        })
        form.addView(TextView(this).apply {
            text = "Save keeps the zone in your own list only. Send also reports the zone to the moderator, so it " +
                "can go in the built-in list for everyone."
            setPadding(0, 0, 0, pad / 4)
        })
        form.addView(notes)
        form.addView(Button(this).apply {
            text = "Send by email"
            setOnClickListener { send() }
        })
        if (orig != null && change == null) {
            form.addView(Button(this).apply {
                text = "Delete this zone"
                setOnClickListener {
                    AlertDialog.Builder(this@EditZoneActivity)
                        .setMessage("Delete ${orig.name} from your zone list?")
                        .setPositiveButton("Delete") { _, _ ->
                            store.delete(orig.id)
                            finish()
                        }
                        .setNegativeButton("Cancel", null)
                        .show()
                }
            })
        }
        if (pending != null) {
            form.addView(Button(this).apply {
                text = "Discard this report"
                setOnClickListener {
                    AlertDialog.Builder(this@EditZoneActivity)
                        .setMessage("Delete this zone report?")
                        .setPositiveButton("Delete") { _, _ ->
                            reports.remove(pending!!.id)
                            finish()
                        }
                        .setNegativeButton("Cancel", null)
                        .show()
                }
            })
        }
        return ScrollView(this).apply { addView(form) }
    }

    private fun intro(): String = when {
        pending != null -> {
            val p = pending!!
            "Recorded while driving: camera 1 and camera 2 and ${ZoneReports.length(p.track).toInt()} m of road " +
                "in between. Add the name and the speed limit. Then save the zone or send the zone to the " +
                "moderator so it can go in the built-in list for everyone. Photos of both cameras " +
                "and the sign help the moderator approve it."
        }
        change == CHANGE_SPEED -> "Enter the new speed limit and take a photo of the speed sign."
        change == CHANGE_POSITION ->
            "Stand where the camera really is and take a photo of it: the app offers to move the camera to " +
                "that spot. You can also edit the lines by hand."
        change == CHANGE_REMOVED -> "Take a photo where the cameras used to be, so the moderator can see they are gone."
        change == CHANGE_CONFIRM ->
            "This zone's end camera was estimated. Take a photo at each camera; correct a camera's position " +
                "if it is somewhere else."
        original != null -> "Tap Save to keep your changes in your zone list."
        else -> "Enter the zone, or take a photo at each camera to fill in its position. Then save the zone or " +
            "send the zone to the moderator so it can go in the built-in list for everyone."
    }

    private fun prefill() {
        val z = original
        val p = pending
        if (z != null) {
            name.setText(if (change == CHANGE_CONFIRM) ZoneReports.confirmedName(z.name) else z.name)
            limit.setText(z.maxSpeedKmh.toInt().toString())
            cameras.setText(z.cameras.joinToString("\n") { pt(it) })
            bothWays.isChecked = z.bidirectional
            z.lengthMeters?.let { length.setText(it.toInt().toString()) }
            enabled.isChecked = z.enabled
            if (change == CHANGE_REMOVED) name.isEnabled = false
            if (change == CHANGE_SPEED) {
                limit.setText("")
                limit.hint = "New speed limit (was ${z.maxSpeedKmh.toInt()} km/h)"
                limit.requestFocus()
            }
        } else if (p != null) {
            cameras.setText(pt(p.start.point) + "\n" + pt(p.end.point))
        } else if (fromDraft) {
            // Cameras shared from OsmAnd (long-press on the map, Share).
            cameras.setText(listOfNotNull(store.draftStart, store.draftEnd).plus(store.draftExtra).joinToString("\n") { pt(it) })
        }
    }

    private fun pt(p: GeoPoint) = "%.6f, %.6f".format(java.util.Locale.ROOT, p.lat, p.lon)

    // --- Photos ---------------------------------------------------------------------------------

    private fun takePhoto(camera: Int?) {
        val needed = buildList {
            add(Manifest.permission.ACCESS_FINE_LOCATION)
            if (ReportPhotos.needsStoragePermission) add(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        }.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (needed.isNotEmpty()) {
            waitingPermissionFor = camera ?: SIGN
            requestPermissions(needed.toTypedArray(), REQ_PERMISSIONS)
            return
        }
        val dir = File(cacheDir, "photos").apply { mkdirs() }
        val file = File(dir, "raw_${System.currentTimeMillis()}.jpg")
        val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
        val intent = Intent(MediaStore.ACTION_IMAGE_CAPTURE)
            .putExtra(MediaStore.EXTRA_OUTPUT, uri)
            .addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        intent.clipData = ClipData.newRawUri("photo", uri)
        captureCamera = camera
        captureFile = file
        try {
            startActivityForResult(intent, REQ_PHOTO)
        } catch (e: ActivityNotFoundException) {
            toast("No camera app found.")
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_MONITOR_PERMISSIONS) {
            if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED) {
                startMonitoring()
            } else {
                toast("Location permission is needed to record the cameras.")
            }
            return
        }
        val target = waitingPermissionFor ?: return
        waitingPermissionFor = null
        if (grantResults.isNotEmpty() && grantResults.all { it == PackageManager.PERMISSION_GRANTED }) {
            takePhoto(target.takeIf { it != SIGN })
        } else {
            toast("Photos need the location permission, so the moderator can see where they were taken.")
        }
    }

    @Deprecated("Deprecated in Android")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQ_PHOTO) return
        val raw = captureFile ?: return
        val camera = captureCamera
        captureFile = null
        if (resultCode != RESULT_OK || !raw.exists() || raw.length() == 0L) {
            raw.delete()
            return
        }
        val time = System.currentTimeMillis()
        val waiting = AlertDialog.Builder(this)
            .setMessage("Getting your GPS position for the photo…")
            .setCancelable(false)
            .create()
        waiting.show()
        currentLocation { location ->
            waiting.dismiss()
            if (location == null) toast("No GPS position: the photo is kept without one.")
            val photoName = ReportPhotos.fileName(camera, time)
            val subject = (camera?.let { "camera ${it + 1}" } ?: "speed sign") + " of " + name.text.toString().ifBlank { "new zone" }
            thread {
                val ok = ReportPhotos.process(applicationContext, raw, photoName, subject, location, time)
                main.post {
                    if (!ok) {
                        toast("The photo could not be saved.")
                        return@post
                    }
                    val photo = ReportPhoto(
                        photoName, camera, location?.let { GeoPoint(it.latitude, it.longitude) },
                        location?.takeIf { it.hasAccuracy() }?.accuracy?.toDouble(), time,
                    )
                    photos.removeAll { it.camera == camera }
                    photos += photo
                    renderPhotos()
                    afterCameraPhoto(photo)
                }
            }
        }
    }

    /** A camera photo can fill in an empty camera line, or move a camera in a position correction. */
    private fun afterCameraPhoto(photo: ReportPhoto) {
        val index = photo.camera ?: return
        val at = photo.point ?: return
        if (kind == ZoneReport.Kind.REMOVED) return
        val lines = cameras.text.lines().toMutableList()
        while (lines.size <= index) lines += ""
        val current = SharedLocation.parse(lines[index])
        if (current == null) {
            lines[index] = pt(at)
            cameras.setText(lines.joinToString("\n").trimEnd())
            renderPhotos()
            return
        }
        val d = ZoneReports.length(listOf(current, at))
        if (d < MOVE_SUGGEST_METERS || (change != CHANGE_POSITION && change != CHANGE_CONFIRM)) return
        AlertDialog.Builder(this)
            .setMessage("You took this photo ${d.toInt()} m from camera ${index + 1}. Move camera ${index + 1} to where you are?")
            .setPositiveButton("Move it") { _, _ ->
                lines[index] = pt(at)
                cameras.setText(lines.joinToString("\n").trimEnd())
                renderPhotos()
            }
            .setNegativeButton("Keep", null)
            .show()
    }

    /**
     * The phone's position right after a photo: a recent GPS fix if there is one, otherwise the
     * first good fix within [LOCATION_WAIT_MILLIS], otherwise the best one seen, or null.
     */
    private fun currentLocation(done: (Location?) -> Unit) {
        val lm = getSystemService(Context.LOCATION_SERVICE) as LocationManager
        val recent = try {
            lm.getLastKnownLocation(LocationManager.GPS_PROVIDER)
        } catch (e: SecurityException) {
            null
        }
        if (recent != null && System.currentTimeMillis() - recent.time < RECENT_FIX_MILLIS && recent.accuracy <= GOOD_ACCURACY) {
            done(recent)
            return
        }
        var best: Location? = null
        var finished = false
        lateinit var listener: LocationListener
        fun complete() {
            if (finished) return
            finished = true
            lm.removeUpdates(listener)
            done(best)
        }
        listener = object : LocationListener {
            override fun onLocationChanged(location: Location) {
                if (best == null || location.accuracy < best!!.accuracy) best = location
                if (location.accuracy <= GOOD_ACCURACY) complete()
            }

            @Deprecated("Deprecated in Android")
            override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit
            override fun onProviderEnabled(provider: String) = Unit
            override fun onProviderDisabled(provider: String) = Unit
        }
        try {
            for (provider in listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)) {
                if (lm.isProviderEnabled(provider)) lm.requestLocationUpdates(provider, 500L, 0f, listener, Looper.getMainLooper())
            }
        } catch (e: SecurityException) {
            complete()
            return
        }
        main.postDelayed({ complete() }, LOCATION_WAIT_MILLIS)
    }

    private fun renderPhotos() {
        if (photos.isEmpty()) {
            photoList.text = "No photos yet."
            return
        }
        val zone = zoneOrNull()
        photoList.text = photos.sortedBy { it.camera ?: 99 }.joinToString("\n") { p ->
            val where = when {
                p.point == null -> "no GPS position"
                else -> ZoneReports.photoDistance(p, zone)?.let { d ->
                    if (d > ZoneReports.PHOTO_NEAR_METERS) "⚠️ ${d.toInt()} m from ${p.subject}, take it closer"
                    else "✓ ${d.toInt()} m from ${p.subject}"
                } ?: "✓ position recorded"
            }
            "${p.subject.replaceFirstChar { it.uppercase() }}: $where\n   ${ReportPhotos.ALBUM}/${p.fileName}"
        }
    }

    // --- Sending --------------------------------------------------------------------------------

    /** The zone as the form describes it, or null while the form is incomplete. */
    private fun zoneOrNull(): Zone? = try {
        buildZone()
    } catch (e: IllegalArgumentException) {
        null
    }

    private fun buildZone(id: String = targetId ?: "report", on: Boolean = true): Zone {
        if (kind == ZoneReport.Kind.REMOVED) return original!!
        val points = cameras.text.lines().filter { it.isNotBlank() }.map {
            SharedLocation.parse(it) ?: throw IllegalArgumentException("Camera line \"$it\" is not latitude, longitude.")
        }
        require(points.size >= 2) { "A zone needs at least two cameras: take a photo at each, or enter them." }
        val kmh = limit.text.toString().toDoubleOrNull()
        require(kmh != null && kmh > 0) { "Enter the speed limit." }
        require(name.text.isNotBlank()) { "Give the zone a name: road and place." }
        return Zone(
            id = id,
            name = name.text.toString().trim(),
            start = points[0],
            end = points[1],
            maxSpeedKmh = kmh,
            lengthMeters = length.text.toString().replace(',', '.').toDoubleOrNull()?.takeIf { it > 0 },
            enabled = on,
            bidirectional = bothWays.isChecked,
            extraCameras = points.drop(2),
        )
    }

    /** Keeps the zone, or the change, in the user's own list only; nothing is sent. */
    private fun save() {
        val orig = original
        if (kind == ZoneReport.Kind.REMOVED && orig != null) {
            AlertDialog.Builder(this)
                .setMessage("Delete ${orig.name} from your zone list? Nothing is sent.")
                .setPositiveButton("Delete") { _, _ ->
                    store.delete(orig.id)
                    toast("Deleted from your zone list.")
                    finish()
                }
                .setNegativeButton("Cancel", null)
                .show()
            return
        }
        val zone = try {
            buildZone(id = orig?.id ?: store.newId(), on = if (orig != null) enabled.isChecked else true)
        } catch (e: IllegalArgumentException) {
            toast(e.message ?: "The zone is incomplete.")
            return
        }
        store.upsert(zone)
        pending?.let { reports.remove(it.id) }
        clearDraft()
        toast("Saved in your zone list.")
        finish()
    }

    private fun send() {
        val zone = try {
            buildZone()
        } catch (e: IllegalArgumentException) {
            toast(e.message ?: "The report is incomplete.")
            return
        }
        val reason = when (change) {
            CHANGE_SPEED -> "speed limit changed (was ${original?.maxSpeedKmh?.toInt()} km/h)"
            CHANGE_POSITION -> "camera in another place"
            CHANGE_REMOVED -> "cameras are gone"
            CHANGE_CONFIRM -> "estimated zone confirmed"
            else -> if (pending != null) "recorded with the one-tap button while driving" else ""
        }
        val report = ZoneReport(
            kind = kind,
            zone = zone,
            targetId = targetId,
            reason = reason,
            notes = notes.text.toString(),
            photos = photos.sortedBy { it.camera ?: 99 },
            track = pending?.track ?: emptyList(),
        )
        val version = try {
            packageManager.getPackageInfo(packageName, 0).versionName ?: "?"
        } catch (e: PackageManager.NameNotFoundException) {
            "?"
        }
        val steps = buildString {
            append("Your email app opens with the report written out")
            append(if (photos.isEmpty()) "." else " and your ${photos.size} photo(s) attached.")
            append(" Check it and tap Send. It goes to the zone list's moderator, who checks reports before they go in the shared list.")
            if (photos.isEmpty()) append("\n\nYou took no photos. Without them the report may be hard to check.")
            append("\n\nHave a GitHub account? You can file it there instead; then attach the photos from Pictures/${ReportPhotos.ALBUM} yourself.")
        }
        AlertDialog.Builder(this)
            .setTitle("Send report")
            .setMessage(steps)
            .setPositiveButton("Email") { _, _ -> if (sendEmail(report, version)) done() }
            .setNeutralButton("GitHub") { _, _ -> if (photos.isEmpty()) openGitHub(report, version) else explainGitHubPhotos(report, version) }
            .setNegativeButton("Cancel", null)
            .show()
    }

    /**
     * GitHub's issue form can't receive files through a link, so the photos have to be attached by
     * hand in the form's Photos box. Say so, with the file names, before opening GitHub.
     */
    private fun explainGitHubPhotos(report: ZoneReport, version: String) {
        val names = report.photos.joinToString("\n") { "• ${it.fileName}" }
        AlertDialog.Builder(this)
            .setTitle("Attach the photos on GitHub")
            .setMessage(
                "GitHub can't receive photos from the app; you attach them in the form yourself.\n\n" +
                    "Scroll down to Photos, tap that box, then the paperclip or \"Paste, drop, or click to add files\", " +
                    "and pick these from Pictures/${ReportPhotos.ALBUM}:\n\n$names\n\n" +
                    "Wait until each photo shows as a link in the box, then tap Create.",
            )
            .setPositiveButton("Open GitHub") { _, _ -> openGitHub(report, version) }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun openGitHub(report: ZoneReport, version: String) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(ZoneReports.issueUrl(report, version))))
            done()
        } catch (e: ActivityNotFoundException) {
            toast("No browser found to open GitHub.")
        }
    }

    /**
     * Opens an email app with the report and the photos attached. Only email apps are offered,
     * so the photos can't end up in a chat app by mistake.
     *
     * Email apps are found by asking which apps handle a "mailto:" link; the SEND intent with the
     * attachments is then addressed to each of those apps by package name. (The earlier approach,
     * a SEND intent with a mailto: selector, is rejected by recent Android versions for Gmail,
     * which showed up as "No email app found" with Gmail installed.)
     */
    private fun sendEmail(report: ZoneReport, version: String): Boolean {
        val uris = ArrayList(report.photos.mapNotNull { p ->
            ReportPhotos.sharedFile(this, p.fileName)?.let { FileProvider.getUriForFile(this, "$packageName.fileprovider", it) }
        })
        val send = Intent(if (uris.isEmpty()) Intent.ACTION_SEND else Intent.ACTION_SEND_MULTIPLE)
            .setType(if (uris.isEmpty()) "text/plain" else "image/jpeg")
            .putExtra(Intent.EXTRA_EMAIL, arrayOf(ZoneReports.REPORT_EMAIL))
            .putExtra(Intent.EXTRA_SUBJECT, ZoneReports.emailSubject(report))
            .putExtra(Intent.EXTRA_TEXT, ZoneReports.emailBody(report, version))
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        if (uris.isNotEmpty()) {
            send.putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
            send.clipData = ClipData.newRawUri("photo", uris[0]).apply { uris.drop(1).forEach { addItem(ClipData.Item(it)) } }
        }
        if (uris.size < report.photos.size) toast("Some photos were cleared from the app's cache: attach them from the gallery.")

        val mailApps = emailPackages()
        val targets = mailApps.map { Intent(send).setPackage(it) }
            .filter { resolves(it) }
        val launch = when {
            targets.size == 1 -> targets[0]
            targets.size > 1 -> Intent.createChooser(targets[0], "Send report with")
                .putExtra(Intent.EXTRA_INITIAL_INTENTS, targets.drop(1).toTypedArray())
            mailApps.isNotEmpty() -> {
                // An email app exists but doesn't accept attachments this way: let the user pick
                // any app that can send the report.
                toast("Pick your email app to send the report.")
                Intent.createChooser(send, "Send report with")
            }
            else -> null
        }
        if (launch == null) {
            toast("No email app found. Use GitHub instead.")
            return false
        }
        return try {
            startActivity(launch)
            true
        } catch (e: ActivityNotFoundException) {
            toast("No email app found. Use GitHub instead.")
            false
        }
    }

    /** Packages of the apps that handle mailto: links (Gmail, Outlook, K-9, ...). */
    @Suppress("DEPRECATION")
    private fun emailPackages(): List<String> {
        val mailto = Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:"))
        val found = if (android.os.Build.VERSION.SDK_INT >= 33) {
            packageManager.queryIntentActivities(mailto, PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_DEFAULT_ONLY.toLong()))
        } else {
            packageManager.queryIntentActivities(mailto, PackageManager.MATCH_DEFAULT_ONLY)
        }
        return found.map { it.activityInfo.packageName }.distinct()
    }

    @Suppress("DEPRECATION")
    private fun resolves(intent: Intent): Boolean =
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            packageManager.queryIntentActivities(intent, PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_DEFAULT_ONLY.toLong())).isNotEmpty()
        } else {
            packageManager.queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY).isNotEmpty()
        }

    private fun clearDraft() {
        if (!fromDraft) return
        store.draftStart = null
        store.draftEnd = null
        store.draftExtra = emptyList()
    }

    private fun done() {
        pending?.let { reports.remove(it.id) }
        clearDraft()
        finish()
    }

    // --- State ----------------------------------------------------------------------------------

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putStringArrayList("photos", ArrayList(photos.map { p ->
            listOf(p.fileName, p.camera ?: "", p.point?.lat ?: "", p.point?.lon ?: "", p.accuracyMeters ?: "", p.timeMillis)
                .joinToString("|")
        }))
        captureFile?.let { outState.putString("capture_file", it.path) }
        outState.putInt("capture_camera", captureCamera ?: SIGN)
    }

    private fun restore(state: Bundle) {
        state.getStringArrayList("photos")?.forEach { line ->
            val f = line.split("|")
            if (f.size < 6) return@forEach
            val lat = f[2].toDoubleOrNull()
            val lon = f[3].toDoubleOrNull()
            photos += ReportPhoto(
                f[0], f[1].toIntOrNull(), if (lat != null && lon != null) GeoPoint(lat, lon) else null,
                f[4].toDoubleOrNull(), f[5].toLongOrNull() ?: 0L,
            )
        }
        state.getString("capture_file")?.let { captureFile = File(it) }
        captureCamera = state.getInt("capture_camera", SIGN).takeIf { it != SIGN }
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_LONG).show()

    companion object {
        const val EXTRA_ZONE_ID = "zone_id"
        const val EXTRA_CHANGE = "change"
        const val EXTRA_PENDING_ID = "pending_id"
        const val EXTRA_CHOOSER = "chooser"
        const val EXTRA_FROM_MAP = "from_map"
        const val EXTRA_FROM_DRAFT = "from_draft"
        const val CHANGE_SPEED = "speed"
        const val CHANGE_POSITION = "position"
        const val CHANGE_REMOVED = "removed"
        const val CHANGE_CONFIRM = "confirm"

        private const val REQ_PHOTO = 1
        private const val REQ_PERMISSIONS = 2
        private const val REQ_MONITOR_PERMISSIONS = 3
        private const val SIGN = -1
        private const val RECENT_FIX_MILLIS = 20_000L
        private const val LOCATION_WAIT_MILLIS = 20_000L
        private const val GOOD_ACCURACY = 25f
        private const val MOVE_SUGGEST_METERS = 30.0

        private const val ID_NAME = 0x7f0a1001
        private const val ID_LIMIT = 0x7f0a1002
        private const val ID_CAMERAS = 0x7f0a1003
        private const val ID_BOTH = 0x7f0a1004
        private const val ID_LENGTH = 0x7f0a1005
        private const val ID_NOTES = 0x7f0a1006
        private const val ID_ENABLED = 0x7f0a1007

        /** The edit zone screen for one zone, a change to it, a zone recorded while driving, or a new zone. */
        fun open(
            context: Context,
            zoneId: String? = null,
            change: String? = null,
            pendingId: String? = null,
            fromMap: Boolean = false,
            fromDraft: Boolean = false,
        ) {
            context.startActivity(
                Intent(context, EditZoneActivity::class.java)
                    .putExtra(EXTRA_ZONE_ID, zoneId)
                    .putExtra(EXTRA_CHANGE, change)
                    .putExtra(EXTRA_PENDING_ID, pendingId)
                    .putExtra(EXTRA_FROM_MAP, fromMap)
                    .putExtra(EXTRA_FROM_DRAFT, fromDraft),
            )
        }

        /** Add or change a zone: the three choices. */
        fun openChooser(context: Context) {
            context.startActivity(Intent(context, EditZoneActivity::class.java).putExtra(EXTRA_CHOOSER, true))
        }
    }
}
