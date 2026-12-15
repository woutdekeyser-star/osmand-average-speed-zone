package net.trajectcontrole.app

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.location.LocationManager
import android.os.Build
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
import net.trajectcontrole.engine.BuiltinZones
import net.trajectcontrole.engine.GeoPoint
import net.trajectcontrole.engine.SharedLocation
import net.trajectcontrole.engine.Zone
import net.trajectcontrole.engine.ZoneCsv
import net.trajectcontrole.engine.ZoneReports

/**
 * Start and stop the zone monitor, and manage the zone list: add and edit by hand, import and
 * export CSV, or build a zone from two points shared from OsmAnd (long-press on the map, Share).
 * Report new zones and changes to the community, see [ReportActivity].
 */
class MainActivity : Activity() {
    private lateinit var store: ZoneStore
    private lateinit var status: TextView
    private lateinit var toggle: Button
    private lateinit var overlayButton: Button
    private lateinit var draft: TextView
    private lateinit var pendingReports: TextView
    private lateinit var reports: ReportStore
    private lateinit var adapter: ArrayAdapter<String>
    private var zones: List<Zone> = emptyList()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = ZoneStore(this)
        reports = ReportStore(this)
        setContentView(buildLayout())
        handleShare(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleShare(intent)
    }

    private val ticker = object : Runnable {
        override fun run() {
            refresh()
            status.postDelayed(this, 2000)
        }
    }

    private val reportChanged: () -> Unit = { refresh() }

    override fun onResume() {
        super.onResume()
        TrackingService.reportListeners += reportChanged
        ticker.run()
    }

    override fun onPause() {
        status.removeCallbacks(ticker)
        TrackingService.reportListeners -= reportChanged
        super.onPause()
    }

    private fun buildLayout(): View {
        val pad = (16 * resources.displayMetrics.density).toInt()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }
        status = TextView(this).apply { textSize = 16f }
        toggle = Button(this).apply { setOnClickListener { onToggle() } }
        overlayButton = Button(this).apply {
            text = "Allow the arrow pop-up over OsmAnd"
            setOnClickListener {
                startActivity(
                    Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")),
                )
            }
        }
        draft = TextView(this).apply {
            setPadding(0, pad / 2, 0, pad / 2)
            setOnClickListener { onDraftClicked() }
        }
        pendingReports = TextView(this).apply {
            setPadding(0, pad / 2, 0, pad / 2)
            setTextColor(android.graphics.Color.rgb(230, 81, 0))
            setOnClickListener { pickPendingReport() }
        }
        val buttons = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            // Keep all buttons the same height and top-aligned, whatever their label.
            isBaselineAligned = false
            addView(button("Add zone") { editZone(null) })
            addView(button("Import") { pickImport() })
            addView(button("Export") { pickExport() })
            addView(button("Built-in") { confirmRestoreBuiltin() })
        }
        val community = Community(this, store) { refresh() }
        val communityButton = Button(this).apply {
            text = "Community zones: download or submit"
            setOnClickListener { community.show() }
        }
        val reportButton = Button(this).apply {
            text = "Report a new zone or a change"
            setOnClickListener { showReportMenu() }
        }
        adapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, mutableListOf())
        val list = ListView(this).apply {
            adapter = this@MainActivity.adapter
            setOnItemClickListener { _, _, position, _ -> editZone(zones[position]) }
            setOnItemLongClickListener { _, _, position, _ ->
                zoneMenu(zones[position])
                true
            }
            emptyView = TextView(this@MainActivity).apply { text = "No zones yet." }
        }
        root.addView(status)
        root.addView(toggle)
        root.addView(overlayButton)
        root.addView(draft)
        root.addView(pendingReports)
        root.addView(buttons)
        root.addView(communityButton)
        root.addView(reportButton)
        root.addView(TextView(this).apply {
            text = "Zones (tap to edit, long-press to simulate a drive or report a change)"
            setPadding(0, pad, 0, pad / 4)
            textSize = 14f
        })
        root.addView(list, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        root.addView(list.emptyView)
        return root
    }

    private fun button(label: String, onClick: () -> Unit) = Button(this).apply {
        text = label
        setOnClickListener { onClick() }
        maxLines = 1
        ellipsize = android.text.TextUtils.TruncateAt.END
        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
    }

    private fun refresh() {
        zones = store.load()
        val labels = zones.map { z ->
            val both = when {
                z.isArea -> ", village zone, ${z.cameras.size} cameras"
                z.bidirectional -> ", both directions"
                else -> ""
            }
            val off = if (z.enabled) "" else "  (off)"
            "${z.name}: ${z.maxSpeedKmh.toInt()} km/h$both$off"
        }
        // refresh() also runs every 2 s for the status text: only touch the list when it changed,
        // otherwise rebuilding it throws the user back to the top while scrolling.
        if (labels != (0 until adapter.count).map { adapter.getItem(it) }) {
            adapter.setNotifyOnChange(false)
            adapter.clear()
            adapter.addAll(labels)
            adapter.notifyDataSetChanged()
        }
        val osmand = OsmAndBridge(this, IconFactory(this)).osmandPackage
        status.text = when {
            osmand == null -> "OsmAnd is not installed. Install OsmAnd to see the arrow on its map."
            TrackingService.isRunning && OsmAndBridge.refusedByOsmAnd ->
                "OsmAnd is blocking this app. In OsmAnd, open Menu, Plugins, and switch on Trajectcontrole. " +
                    "The arrow widget then appears under Menu, Configure screen."
            TrackingService.isRunning ->
                "Monitoring. In OsmAnd, open Menu, Configure screen, Left panel, tap Add widget and " +
                    "choose Trajectcontrole, Zone arrow. On Android Auto the arrow shows on the map at your position."
            else -> "Not monitoring."
        }
        if (TrackingService.isRunning) {
            OsmAndBridge.connectionInfo?.let { status.append("\n\nOsmAnd: $it.") }
        }
        overlayButton.visibility = if (ArrowOverlay.canShow(this)) View.GONE else View.VISIBLE
        toggle.text = if (TrackingService.isRunning) "Stop monitoring" else "Start monitoring"

        val waiting = reports.pending().size
        val recording = reports.recordingStart != null
        pendingReports.visibility = if (waiting == 0 && !recording) View.GONE else View.VISIBLE
        pendingReports.text = listOfNotNull(
            if (recording) "Recording a zone report: camera 1 saved, tap Camera here at the last camera." else null,
            when (waiting) {
                0 -> null
                1 -> "1 zone report from driving is waiting. Tap to finish and send it."
                else -> "$waiting zone reports from driving are waiting. Tap to finish one."
            },
        ).joinToString("\n")

        val s = store.draftStart
        val e = store.draftEnd
        val extra = store.draftExtra.size
        draft.visibility = if (s == null && e == null && extra == 0) View.GONE else View.VISIBLE
        val picked = listOfNotNull(
            s?.let { "start" }, e?.let { "end" }, if (extra > 0) "$extra extra camera(s)" else null,
        ).joinToString(", ")
        draft.text = if (s != null && e != null) {
            "Picked: $picked. Tap to create the zone."
        } else {
            "Picked: $picked. Share more cameras from OsmAnd (a zone needs at least a start and an end), or tap to cancel."
        }
    }

    // --- Monitoring ---------------------------------------------------------------------------

    private fun onToggle() {
        if (TrackingService.isRunning) {
            TrackingService.stop(this)
            toggle.postDelayed({ refresh() }, 300)
            return
        }
        val needed = buildList {
            add(Manifest.permission.ACCESS_FINE_LOCATION)
            if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
        }.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (needed.isNotEmpty()) {
            requestPermissions(needed.toTypedArray(), REQ_PERMISSIONS)
            return
        }
        startMonitoring()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != REQ_PERMISSIONS) return
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED) {
            startMonitoring()
        } else {
            toast("Location permission is needed to measure your speed.")
        }
    }

    private fun startMonitoring() {
        if (zones.none { it.enabled }) toast("No zones yet: add one so there is something to monitor.")
        TrackingService.start(this)
        toggle.postDelayed({ refresh() }, 300)
    }

    // --- Reports --------------------------------------------------------------------------------

    private fun showReportMenu() {
        val options = arrayOf(
            "New zone, while driving: tap at each camera",
            "New zone, now: enter it or take photos at the cameras",
            "Something changed in a zone near me",
        )
        AlertDialog.Builder(this)
            .setTitle("Report")
            .setItems(options) { _, which ->
                when (which) {
                    0 -> explainOneTap()
                    1 -> ReportActivity.open(this)
                    else -> pickNearbyZone()
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun explainOneTap() {
        AlertDialog.Builder(this)
            .setTitle("Report while driving")
            .setMessage(
                "Tap Camera here when you pass the first camera, and again at the last one. The app saves both " +
                    "positions and the road in between, with a beep each time.\n\n" +
                    "The button is in this app's notification while monitoring runs. For a button on OsmAnd's map, " +
                    "open Menu, Configure screen, Left panel, Add widget, Trajectcontrole, Report camera.\n\n" +
                    "When you're parked, the report waits here: add the speed limit and photos, then send it.",
            )
            .setPositiveButton(if (TrackingService.isRunning) "OK" else "Start monitoring") { _, _ ->
                if (!TrackingService.isRunning) onToggle()
            }
            .show()
    }

    /** The zones closest to the phone's last known position, to pick one to report about. */
    private fun pickNearbyZone() {
        val lm = getSystemService(LOCATION_SERVICE) as LocationManager
        val here = try {
            listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
                .mapNotNull { lm.getLastKnownLocation(it) }.maxByOrNull { it.time }
        } catch (e: SecurityException) {
            null
        }
        val candidates = zones.filterNot { it.id.endsWith(Zone.REVERSE_SUFFIX) }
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
            .setItems(sorted.map { it.name }.toTypedArray()) { _, i -> reportChange(sorted[i]) }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun zoneMenu(zone: Zone) {
        AlertDialog.Builder(this)
            .setTitle(zone.name)
            .setItems(arrayOf("Simulated drive", "Report a change")) { _, which ->
                if (which == 0) offerSimulation(zone) else reportChange(zone)
            }
            .show()
    }

    private fun reportChange(zone: Zone) {
        if (!BuiltinZones.isBuiltin(zone.baseId) && !Community.isPublished(this, zone.baseId)) {
            AlertDialog.Builder(this)
                .setMessage("This is your own zone. Edit it in the list, or send it to the community with Community zones, Submit.")
                .setPositiveButton("OK", null)
                .show()
            return
        }
        val options = mutableListOf(
            "Speed limit changed" to ReportActivity.CHANGE_SPEED,
            "A camera is in another place" to ReportActivity.CHANGE_POSITION,
            "The cameras are gone" to ReportActivity.CHANGE_REMOVED,
        )
        if (ZoneReports.isEstimate(zone)) options.add(0, "This estimated zone is right" to ReportActivity.CHANGE_CONFIRM)
        AlertDialog.Builder(this)
            .setTitle("What changed in ${zone.name}?")
            .setItems(options.map { it.first }.toTypedArray()) { _, i ->
                ReportActivity.open(this, zoneId = zone.baseId, change = options[i].second)
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun pickPendingReport() {
        val list = reports.pending()
        if (list.isEmpty()) return
        if (list.size == 1) {
            ReportActivity.open(this, pendingId = list[0].id)
            return
        }
        val fmt = java.text.SimpleDateFormat("d MMM HH:mm", java.util.Locale.getDefault())
        AlertDialog.Builder(this)
            .setTitle("Finish which report?")
            .setItems(list.map { "Recorded ${fmt.format(java.util.Date(it.start.timeMillis))}, ${ZoneReports.length(it.track).toInt()} m" }.toTypedArray()) { _, i ->
                ReportActivity.open(this, pendingId = list[i].id)
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    // --- Simulated drive ----------------------------------------------------------------------

    private fun offerSimulation(zone: Zone) {
        // (label, zone id, entry camera, exit camera)
        val options = mutableListOf<Triple<String, String, Pair<Int, Int>>>()
        if (zone.isArea) {
            for (i in zone.cameras.indices) for (j in zone.cameras.indices) {
                if (i != j) options += Triple("In at camera ${i + 1}, out at camera ${j + 1}", zone.id, i to j)
            }
        } else {
            options += Triple("Start to end", zone.id, 0 to 1)
            if (zone.bidirectional) options += Triple("End to start", zone.reversed().id, 0 to 1)
        }
        AlertDialog.Builder(this)
            .setTitle("Simulated drive through ${zone.name}")
            .setItems(options.map { it.first }.toTypedArray()) { _, which ->
                if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
                    toast("Tap Start monitoring first to allow location access.")
                    return@setItems
                }
                val (_, id, cams) = options[which]
                TrackingService.simulate(this, id, cams.first, cams.second)
                toast(
                    "Simulated drive started: 15% over the limit, then 15% under. Switch to OsmAnd to watch. " +
                        "The map follows only if Trajectcontrole has the System permission in OsmAnd's Plugins screen.",
                )
            }
            .show()
    }

    // --- Zone editing -------------------------------------------------------------------------

    private fun editZone(
        existing: Zone?,
        start: GeoPoint? = null,
        end: GeoPoint? = null,
        extra: List<GeoPoint> = emptyList(),
    ) {
        val pad = (16 * resources.displayMetrics.density).toInt()
        fun field(hint: String, value: String, type: Int = InputType.TYPE_CLASS_TEXT) = EditText(this).apply {
            this.hint = hint
            setText(value)
            inputType = type
        }
        fun pt(p: GeoPoint?) = p?.let { "${it.lat}, ${it.lon}" } ?: ""
        val decimal = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL

        val name = field("Name, e.g. E40 Aalter", existing?.name ?: "")
        val startField = field("Start camera (camera 1): lat, lon or a link", pt(existing?.start ?: start))
        val endField = field("End camera (camera 2): lat, lon or a link", pt(existing?.end ?: end))
        val extraField = field(
            "Village zone only: more cameras, one lat, lon per line. Then you can enter and leave by any camera.",
            (existing?.extraCameras ?: extra).joinToString("\n") { pt(it) },
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE,
        ).apply { minLines = 2 }
        val limit = field("Limit (km/h)", existing?.maxSpeedKmh?.toInt()?.toString() ?: "", InputType.TYPE_CLASS_NUMBER)
        val length = field("Official length in metres (optional)", existing?.lengthMeters?.toInt()?.toString() ?: "", decimal)
        val enabled = CheckBox(this).apply {
            text = "Enabled"
            isChecked = existing?.enabled ?: true
        }
        val bothWays = CheckBox(this).apply {
            text = "Both directions (also counts from end to start)"
            isChecked = existing?.bidirectional ?: false
        }
        val form = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, 0)
            listOf(name, startField, endField, extraField, limit, length, bothWays, enabled).forEach { addView(it) }
        }

        val dialog = AlertDialog.Builder(this)
            .setTitle(if (existing == null) "New zone" else "Edit zone")
            .setView(form)
            .setPositiveButton("Save", null)
            .setNegativeButton("Cancel", null)
            .apply {
                if (existing != null) {
                    setNeutralButton("Delete") { _, _ ->
                        store.delete(existing.id)
                        refresh()
                    }
                }
            }
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val s = SharedLocation.parse(startField.text.toString())
                val e = SharedLocation.parse(endField.text.toString())
                val extraLines = extraField.text.lines().filter { it.isNotBlank() }
                val extraPoints = extraLines.map { SharedLocation.parse(it) }
                val kmh = limit.text.toString().toDoubleOrNull()
                val len = length.text.toString().replace(',', '.').toDoubleOrNull()
                val error = when {
                    name.text.isBlank() -> "Give the zone a name."
                    s == null -> "Start: enter latitude, longitude (e.g. 51.0543, 3.7251)."
                    e == null -> "End: enter latitude, longitude (e.g. 51.0612, 3.7480)."
                    extraPoints.any { it == null } ->
                        "More cameras: line ${extraPoints.indexOf(null) + 1} is not a lat, lon pair."
                    kmh == null || kmh <= 0 -> "Enter the speed limit in km/h."
                    else -> null
                }
                if (error != null) {
                    toast(error)
                    return@setOnClickListener
                }
                try {
                    store.upsert(
                        Zone(
                            id = existing?.id ?: store.newId(),
                            name = name.text.toString().trim(),
                            start = s!!,
                            end = e!!,
                            maxSpeedKmh = kmh!!,
                            lengthMeters = len?.takeIf { it > 0 },
                            enabled = enabled.isChecked,
                            bidirectional = bothWays.isChecked,
                            extraCameras = extraPoints.filterNotNull(),
                        ),
                    )
                } catch (ex: IllegalArgumentException) {
                    toast(ex.message ?: "Invalid zone")
                    return@setOnClickListener
                }
                if (existing == null && (start != null || end != null || extra.isNotEmpty())) {
                    store.draftStart = null
                    store.draftEnd = null
                    store.draftExtra = emptyList()
                }
                dialog.dismiss()
                refresh()
            }
        }
        dialog.show()
    }

    // --- Points shared from OsmAnd ------------------------------------------------------------

    private fun handleShare(intent: Intent?) {
        val text = when (intent?.action) {
            Intent.ACTION_SEND -> intent.getStringExtra(Intent.EXTRA_TEXT)
            Intent.ACTION_VIEW -> intent.dataString
            else -> null
        } ?: return
        setIntent(Intent(this, MainActivity::class.java)) // handle once, not again on rotation
        val point = SharedLocation.parse(text)
        if (point == null) {
            toast("No coordinates found in the shared text.")
            return
        }
        val choices = arrayOf(
            "Start camera (camera 1)",
            "End camera (camera 2)",
            "Extra camera of a village zone (camera 3 and up)",
        )
        AlertDialog.Builder(this)
            .setTitle("Use ${"%.5f".format(point.lat)}, ${"%.5f".format(point.lon)} as")
            .setItems(choices) { _, which ->
                when (which) {
                    0 -> pick(start = point)
                    1 -> pick(end = point)
                    else -> {
                        store.draftExtra = store.draftExtra + point
                        refresh()
                    }
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun pick(start: GeoPoint? = null, end: GeoPoint? = null) {
        if (start != null) store.draftStart = start
        if (end != null) store.draftEnd = end
        refresh()
        if (store.draftStart != null && store.draftEnd != null) onDraftClicked()
    }

    private fun onDraftClicked() {
        val s = store.draftStart
        val e = store.draftEnd
        if (s != null && e != null) {
            editZone(null, s, e, store.draftExtra)
        } else {
            store.draftStart = null
            store.draftEnd = null
            store.draftExtra = emptyList()
            refresh()
        }
    }

    private fun confirmRestoreBuiltin() {
        AlertDialog.Builder(this)
            .setMessage(
                "The app comes with the known trajectcontroles in Flanders (from OpenStreetMap and the " +
                    "Agentschap Wegen en Verkeer list). Restore the built-in zones you deleted or edited? " +
                    "Your own zones stay as they are."
            )
            .setPositiveButton("Restore") { _, _ ->
                store.restoreBuiltin()
                refresh()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    // --- Import and export --------------------------------------------------------------------

    private fun pickImport() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE)
            .setType("*/*")
            .putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("text/csv", "text/comma-separated-values", "text/plain"))
        startActivityForResult(intent, REQ_IMPORT)
    }

    private fun pickExport() {
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE)
            .setType("text/csv")
            .putExtra(Intent.EXTRA_TITLE, "trajectcontroles.csv")
        startActivityForResult(intent, REQ_EXPORT)
    }

    @Deprecated("Deprecated in Android")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val uri = data?.data
        if (resultCode != RESULT_OK || uri == null) return
        try {
            when (requestCode) {
                REQ_IMPORT -> {
                    val text = contentResolver.openInputStream(uri)!!.bufferedReader().use { it.readText() }
                    val result = ZoneCsv.parse(text)
                    // Imported zones get fresh ids so they never overwrite existing ones, except built-in
                    // zones already in the list (an older export holds them too): those are skipped.
                    val current = store.load()
                    val have = current.map { it.id }.toSet()
                    val imported = result.zones
                        .filterNot { BuiltinZones.isBuiltin(it.id) && it.id in have }
                        .map { if (BuiltinZones.isBuiltin(it.id)) it else it.copy(id = store.newId() + "-" + it.id) }
                    store.save(current + imported)
                    val msg = "Imported ${imported.size} zones." +
                        if (result.errors.isEmpty()) "" else "\nSkipped:\n" + result.errors.take(5).joinToString("\n")
                    AlertDialog.Builder(this).setMessage(msg).setPositiveButton("OK", null).show()
                }
                REQ_EXPORT -> {
                    contentResolver.openOutputStream(uri)!!.bufferedWriter().use { it.write(ZoneCsv.write(store.load())) }
                    toast("Exported ${zones.size} zones.")
                }
            }
        } catch (e: Exception) {
            toast("Failed: ${e.message}")
        }
        refresh()
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_LONG).show()

    companion object {
        private const val REQ_PERMISSIONS = 1
        private const val REQ_IMPORT = 2
        private const val REQ_EXPORT = 3
    }
}
