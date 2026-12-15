package net.trajectcontrole.app

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
import net.trajectcontrole.engine.GeoPoint
import net.trajectcontrole.engine.SharedLocation
import net.trajectcontrole.engine.Zone
import net.trajectcontrole.engine.ZoneReports

/**
 * The main screen: start and stop the zone monitor, the zone list (tap a zone to open its edit
 * zone screen, [EditZoneActivity]), the map, and Manage zones ([ManageZonesActivity]). Also builds
 * a zone from points shared from OsmAnd (long-press on the map, Share).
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
        val manageButton = Button(this).apply {
            text = "Manage zones"
            setOnClickListener { ManageZonesActivity.open(this@MainActivity) }
        }
        // The map only opens on request, so no map tiles are downloaded until the user asks for them.
        val mapButton = Button(this).apply {
            text = "Show map"
            setOnClickListener { MapActivity.open(this@MainActivity) }
        }
        adapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, mutableListOf())
        val list = ListView(this).apply {
            adapter = this@MainActivity.adapter
            setOnItemClickListener { _, _, position, _ -> EditZoneActivity.open(this@MainActivity, zoneId = zones[position].id) }
            emptyView = TextView(this@MainActivity).apply { text = "No zones yet." }
        }
        root.addView(status)
        root.addView(toggle)
        root.addView(overlayButton)
        root.addView(draft)
        root.addView(pendingReports)
        root.addView(manageButton)
        root.addView(mapButton)
        root.addView(TextView(this).apply {
            text = "Zones (tap to edit)"
            setPadding(0, pad, 0, pad / 4)
            textSize = 14f
        })
        root.addView(list, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        root.addView(list.emptyView)
        return root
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
            // OsmAnd took the widget but it is on no panel yet: say how to add it.
            TrackingService.isRunning && OsmAndBridge.widgetOnPanel == false ->
                "Monitoring. OsmAnd accepted the arrow widget, but it is not on the screen yet. In OsmAnd, open " +
                    "Menu, Configure screen, Left panel, tap Add widget and choose Trajectcontrole, Zone arrow."
            // Once OsmAnd took the widget, the user knows where to find it: no need to explain again.
            TrackingService.isRunning && OsmAndBridge.widgetAccepted(this) -> "Monitoring."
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
        if (zones.none { it.enabled }) toast("No zones yet: add one under Manage zones so there is something to monitor.")
        TrackingService.start(this)
        toggle.postDelayed({ refresh() }, 300)
    }

    // --- Reports recorded while driving --------------------------------------------------------

    private fun pickPendingReport() {
        val list = reports.pending()
        if (list.isEmpty()) return
        if (list.size == 1) {
            EditZoneActivity.open(this, pendingId = list[0].id)
            return
        }
        val fmt = java.text.SimpleDateFormat("d MMM HH:mm", java.util.Locale.getDefault())
        AlertDialog.Builder(this)
            .setTitle("Finish which report?")
            .setItems(list.map { "Recorded ${fmt.format(java.util.Date(it.start.timeMillis))}, ${ZoneReports.length(it.track).toInt()} m" }.toTypedArray()) { _, i ->
                EditZoneActivity.open(this, pendingId = list[i].id)
            }
            .setNegativeButton("Cancel", null)
            .show()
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
            EditZoneActivity.open(this, fromDraft = true)
        } else {
            store.draftStart = null
            store.draftEnd = null
            store.draftExtra = emptyList()
            refresh()
        }
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_LONG).show()

    companion object {
        private const val REQ_PERMISSIONS = 1
    }
}
