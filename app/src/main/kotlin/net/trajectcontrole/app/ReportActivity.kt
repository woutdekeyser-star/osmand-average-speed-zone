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
import net.trajectcontrole.engine.BuiltinZones
import net.trajectcontrole.engine.GeoPoint
import net.trajectcontrole.engine.ReportPhoto
import net.trajectcontrole.engine.SharedLocation
import net.trajectcontrole.engine.Zone
import net.trajectcontrole.engine.ZoneReport
import net.trajectcontrole.engine.ZoneReports

/**
 * Finishes and sends a zone report: a zone recorded with the one-tap button, a new zone entered
 * by hand, or a change to a known zone (speed limit, camera position, cameras gone, estimate
 * confirmed). Photos are taken here with the phone's camera (not picked from the gallery), so the
 * app knows where and when each one was taken. Sending opens the email app with the report
 * written out and the photos attached, addressed to [ZoneReports.REPORT_EMAIL]; the prefilled
 * GitHub issue form is the alternative for people with a GitHub account.
 */
class ReportActivity : Activity() {
    private lateinit var reports: ReportStore
    private lateinit var kind: ZoneReport.Kind
    private var change: String? = null
    private var original: Zone? = null
    private var targetId: String? = null
    private var pending: ReportStore.Pending? = null

    private lateinit var name: EditText
    private lateinit var limit: EditText
    private lateinit var cameras: EditText
    private lateinit var bothWays: CheckBox
    private lateinit var length: EditText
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
        val store = ZoneStore(this)
        val zoneId = intent.getStringExtra(EXTRA_ZONE_ID)
        original = zoneId?.let { id -> store.load().firstOrNull { it.id == id } }
        change = intent.getStringExtra(EXTRA_CHANGE)
        pending = intent.getStringExtra(EXTRA_PENDING_ID)?.let { reports.find(it) }
        val orig = original
        targetId = orig?.baseId?.takeIf { BuiltinZones.isBuiltin(it) || Community.isPublished(this, it) }
        kind = when {
            change == CHANGE_REMOVED -> ZoneReport.Kind.REMOVED
            targetId != null -> ZoneReport.Kind.CORRECTION
            else -> ZoneReport.Kind.NEW
        }
        if (change != null && targetId == null) {
            Toast.makeText(this, "This is your own zone: edit it in the list instead.", Toast.LENGTH_LONG).show()
            finish()
            return
        }
        setContentView(buildLayout())
        prefill()
        savedInstanceState?.let { restore(it) }
        renderPhotos()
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
            change == CHANGE_SPEED -> "Report: speed limit changed"
            change == CHANGE_POSITION -> "Report: camera in another place"
            change == CHANGE_REMOVED -> "Report: cameras are gone"
            change == CHANGE_CONFIRM -> "Report: estimate is right"
            kind == ZoneReport.Kind.CORRECTION -> "Report a correction"
            else -> "Report a new zone"
        }
        form.addView(TextView(this).apply {
            text = intro()
            setPadding(0, 0, 0, pad / 2)
        })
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
        notes = field(ID_NOTES, "Notes for the moderator (optional)", multi)
        form.addView(name)
        if (kind != ZoneReport.Kind.REMOVED) {
            listOf(limit, cameras, bothWays, length).forEach { form.addView(it) }
        }
        form.addView(notes)

        form.addView(TextView(this).apply {
            text = "Photos"
            textSize = 18f
            setPadding(0, pad, 0, pad / 4)
        })
        form.addView(TextView(this).apply {
            text = "Take them here, not from your gallery, so the app records where and when. Stand near the " +
                "camera or sign and aim at it; keep faces and number plates out of the picture."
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
            text = "Send report by email"
            setOnClickListener { send() }
        })
        if (pending != null) {
            form.addView(Button(this).apply {
                text = "Discard this report"
                setOnClickListener {
                    AlertDialog.Builder(this@ReportActivity)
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
                "in between. Add the name and the speed limit. Photos of both cameras and the sign help the " +
                "moderator approve it."
        }
        change == CHANGE_SPEED -> "Enter the new speed limit and take a photo of the speed sign."
        change == CHANGE_POSITION ->
            "Stand where the camera really is and take a photo of it: the app offers to move the camera to " +
                "that spot. You can also edit the lines by hand."
        change == CHANGE_REMOVED -> "Take a photo where the cameras used to be, so the moderator can see they are gone."
        change == CHANGE_CONFIRM ->
            "This zone's end camera was estimated. Take a photo at each camera; correct a camera's position " +
                "if it is somewhere else."
        else -> "Enter the zone, or take a photo at each camera to fill in its position."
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
            if (change == CHANGE_REMOVED) name.isEnabled = false
            if (change == CHANGE_SPEED) {
                limit.setText("")
                limit.hint = "New speed limit (was ${z.maxSpeedKmh.toInt()} km/h)"
                limit.requestFocus()
            }
        } else if (p != null) {
            cameras.setText(pt(p.start.point) + "\n" + pt(p.end.point))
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

    private fun buildZone(): Zone {
        if (kind == ZoneReport.Kind.REMOVED) return original!!
        val points = cameras.text.lines().filter { it.isNotBlank() }.map {
            SharedLocation.parse(it) ?: throw IllegalArgumentException("Camera line \"$it\" is not latitude, longitude.")
        }
        require(points.size >= 2) { "A zone needs at least two cameras: take a photo at each, or enter them." }
        val kmh = limit.text.toString().toDoubleOrNull()
        require(kmh != null && kmh > 0) { "Enter the speed limit." }
        require(name.text.isNotBlank()) { "Give the zone a name: road and place." }
        return Zone(
            id = targetId ?: "report",
            name = name.text.toString().trim(),
            start = points[0],
            end = points[1],
            maxSpeedKmh = kmh,
            lengthMeters = length.text.toString().replace(',', '.').toDoubleOrNull()?.takeIf { it > 0 },
            bidirectional = bothWays.isChecked,
            extraCameras = points.drop(2),
        )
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
            append(" Check it and tap Send. It goes to ${ZoneReports.REPORT_EMAIL}, who checks reports before they go in the shared list.")
            if (photos.isEmpty()) append("\n\nYou took no photos. Without them the report may be hard to check.")
            append("\n\nHave a GitHub account? You can file it there instead; then attach the photos from Pictures/${ReportPhotos.ALBUM} yourself.")
        }
        AlertDialog.Builder(this)
            .setTitle("Send report")
            .setMessage(steps)
            .setPositiveButton("Email") { _, _ -> if (sendEmail(report, version)) done() }
            .setNeutralButton("GitHub") { _, _ ->
                try {
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(ZoneReports.issueUrl(report, version))))
                    done()
                } catch (e: ActivityNotFoundException) {
                    toast("No browser found to open GitHub.")
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    /**
     * Opens an email app with the report and the photos attached. Only email apps are offered
     * (the mailto: selector), so the photos can't end up in a chat app by mistake.
     */
    private fun sendEmail(report: ZoneReport, version: String): Boolean {
        val uris = ArrayList(report.photos.mapNotNull { p ->
            ReportPhotos.sharedFile(this, p.fileName)?.let { FileProvider.getUriForFile(this, "$packageName.fileprovider", it) }
        })
        val intent = Intent(if (uris.isEmpty()) Intent.ACTION_SEND else Intent.ACTION_SEND_MULTIPLE)
            .setType(if (uris.isEmpty()) "text/plain" else "image/jpeg")
            .putExtra(Intent.EXTRA_EMAIL, arrayOf(ZoneReports.REPORT_EMAIL))
            .putExtra(Intent.EXTRA_SUBJECT, ZoneReports.emailSubject(report))
            .putExtra(Intent.EXTRA_TEXT, ZoneReports.emailBody(report, version))
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        if (uris.isNotEmpty()) {
            intent.putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
            intent.clipData = ClipData.newRawUri("photo", uris[0]).apply { uris.drop(1).forEach { addItem(ClipData.Item(it)) } }
        }
        intent.selector = Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:"))
        if (uris.size < report.photos.size) toast("Some photos were cleared from the app's cache: attach them from the gallery.")
        return try {
            startActivity(intent)
            true
        } catch (e: ActivityNotFoundException) {
            toast("No email app found. Use GitHub instead, or email ${ZoneReports.REPORT_EMAIL} yourself.")
            false
        }
    }

    private fun done() {
        pending?.let { reports.remove(it.id) }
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
        const val CHANGE_SPEED = "speed"
        const val CHANGE_POSITION = "position"
        const val CHANGE_REMOVED = "removed"
        const val CHANGE_CONFIRM = "confirm"

        private const val REQ_PHOTO = 1
        private const val REQ_PERMISSIONS = 2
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

        fun open(context: Context, zoneId: String? = null, change: String? = null, pendingId: String? = null) {
            context.startActivity(
                Intent(context, ReportActivity::class.java)
                    .putExtra(EXTRA_ZONE_ID, zoneId)
                    .putExtra(EXTRA_CHANGE, change)
                    .putExtra(EXTRA_PENDING_ID, pendingId),
            )
        }
    }
}
