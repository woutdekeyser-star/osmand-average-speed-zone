package net.trajectcontrole.app

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Build
import android.os.IBinder
import android.os.RemoteException
import android.util.Log
import net.osmand.aidlapi.IOsmAndAidlInterface
import net.osmand.aidlapi.map.ALatLon
import net.osmand.aidlapi.maplayer.AMapLayer
import net.osmand.aidlapi.maplayer.AddMapLayerParams
import net.osmand.aidlapi.maplayer.RemoveMapLayerParams
import net.osmand.aidlapi.maplayer.point.AMapPoint
import net.osmand.aidlapi.maplayer.point.UpdateMapPointParams
import net.osmand.aidlapi.mapwidget.AMapWidget
import net.osmand.aidlapi.mapwidget.AWidgetGroup
import net.osmand.aidlapi.mapwidget.AddMapWidgetParams
import net.osmand.aidlapi.mapwidget.AddWidgetGroupParams
import net.osmand.aidlapi.mapwidget.RemoveMapWidgetParams
import net.osmand.aidlapi.mapwidget.RemoveWidgetGroupParams
import net.osmand.aidlapi.mapwidget.UpdateMapWidgetParams
import net.trajectcontrole.engine.DisplayState
import net.trajectcontrole.engine.GeoPoint
import net.trajectcontrole.engine.WidgetText
import net.trajectcontrole.engine.Zone

/**
 * Connection to OsmAnd's AIDL service (this app shows up in OsmAnd as a plugin under Menu, Plugins).
 *
 * - One compact arrow widget, meant for OsmAnd's left panel (Configure screen, Left panel, Add widget).
 * - The same arrow as a marker on the map at the car's position. OsmAnd draws map layers on the
 *   Android Auto screen too, where it shows no panel widgets.
 * - The zone cameras as points on the map.
 * - A "Report camera" widget: one tap saves the car's position as a camera of a new zone.
 *
 * OsmAnd's own navigation is untouched.
 */
class OsmAndBridge(private val context: Context, private val icons: IconFactory) {
    private var api: IOsmAndAidlInterface? = null
    private var bound = false
    private var zones: List<Zone> = emptyList()
    private var lastState: DisplayState? = null
    private var lastPosition: GeoPoint? = null
    private var markerShown = false
    private var reportStatus: String? = null

    /** The OsmAnd package found on the device, or null when none is installed. */
    val osmandPackage: String? = OSMAND_PACKAGES.firstOrNull { isInstalled(it) }

    val isConnected: Boolean get() = api != null

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, service: IBinder) {
            api = IOsmAndAidlInterface.Stub.asInterface(service)
            Log.i(TAG, "connected to $name")
            connectionInfo = "Connected to ${name.packageName}"
            // OsmAnd may have restarted: (re)create everything.
            markerShown = false
            addWidgets()
            lastPanelCheck = 0L
            if (!refusedByOsmAnd) checkWidgetOnPanel()
            showZones(zones)
            lastState?.let { show(it, lastPosition) }
        }

        override fun onServiceDisconnected(name: ComponentName) {
            api = null
            Log.i(TAG, "disconnected from $name")
            connectionInfo = "Lost the connection to OsmAnd; reconnecting"
        }
    }

    fun connect(): Boolean {
        val pkg = osmandPackage ?: return false
        if (bound) return true
        val intent = Intent("net.osmand.aidl.OsmandAidlServiceV2").setPackage(pkg)
        var flags = Context.BIND_AUTO_CREATE
        if (Build.VERSION.SDK_INT >= 34) flags = flags or Context.BIND_ALLOW_ACTIVITY_STARTS
        bound = context.bindService(intent, connection, flags)
        connectionInfo = if (bound) "Connecting to $pkg" else "OsmAnd ($pkg) refused the connection"
        return bound
    }

    fun disconnect() {
        call { a ->
            a.removeMapWidget(RemoveMapWidgetParams(ARROW_ID))
            a.removeMapWidget(RemoveMapWidgetParams(REPORT_ID))
            a.removeWidgetGroup(RemoveWidgetGroupParams(GROUP_ID))
            a.removeMapLayer(RemoveMapLayerParams(LAYER_ID))
            a.removeMapLayer(RemoveMapLayerParams(MARKER_LAYER_ID))
        }
        if (bound) context.unbindService(connection)
        bound = false
        api = null
        refusedByOsmAnd = false
        widgetOnPanel = null
        connectionInfo = null
    }

    private var lastPanelCheck = 0L

    /**
     * Asks OsmAnd, off the main thread, whether the arrow widget is on one of its panels, and
     * keeps the answer in [widgetOnPanel]. OsmAnd versions without this call, or a closed map,
     * leave it unknown (null).
     */
    private fun checkWidgetOnPanel() {
        val now = System.currentTimeMillis()
        val a = api ?: return
        if (now - lastPanelCheck < PANEL_CHECK_MILLIS) return
        lastPanelCheck = now
        Thread {
            widgetOnPanel = try {
                val widgets = ArrayList<net.osmand.aidlapi.info.AMapWidgetValue>()
                if (a.getMapWidgetValues(widgets)) widgets.any { it.id?.contains(ARROW_ID) == true } else null
            } catch (e: Exception) {
                // RemoteException, or an OsmAnd too old to know the call.
                null
            } catch (e: LinkageError) {
                null
            }
        }.start()
    }

    /** Pushes the arrow to the widget and the map marker. Called once per GPS fix. */
    fun show(state: DisplayState, position: GeoPoint? = null) {
        if (!refusedByOsmAnd) checkWidgetOnPanel()
        lastState = state
        if (position != null) lastPosition = position
        call { a ->
            // OsmAnd does not know our widget: it restarted, or the user only just switched this
            // app on in OsmAnd's Plugins screen. Register the group and widget again.
            if (!a.updateMapWidget(UpdateMapWidgetParams(buildWidget(state)))) addWidgets()
        }
        showMarker(state, position)
    }

    /** Updates the Report camera widget; [status] is null when no report is being recorded. */
    fun showReportWidget(status: String?) {
        reportStatus = status
        call { a -> if (!a.updateMapWidget(UpdateMapWidgetParams(buildReportWidget()))) addWidgets() }
    }

    /**
     * The arrow as a picture on the map at the car's position, visible on the phone and on
     * Android Auto. Removed outside a zone.
     */
    private fun showMarker(state: DisplayState, position: GeoPoint?) {
        val over = state.overLimit
        call { a ->
            if (over == null || position == null) {
                if (markerShown) a.removeMapLayer(RemoveMapLayerParams(MARKER_LAYER_ID))
                markerShown = false
                return@call
            }
            val image = icons.arrowUri(over, state.deviationLabel)
            val point = AMapPoint(
                MARKER_ID, "", "Trajectcontrole", "${state.arrow.value} ${state.arrow.caption}", MARKER_LAYER_ID,
                if (over) ArrowArt.RED else ArrowArt.GREEN, ALatLon(position.lat, position.lon), null,
                mapOf(AMapPoint.POINT_IMAGE_URI_PARAM to image),
            )
            if (markerShown && a.updateMapPoint(UpdateMapPointParams(MARKER_LAYER_ID, point, false))) return@call
            val layer = AMapLayer(MARKER_LAYER_ID, "Trajectcontrole arrow", 6.5f, listOf(point))
            layer.setImagePoints(true)
            // Always the big picture marker, at every zoom level.
            layer.setCirclePointZoomBounds(0, 0)
            layer.setSmallPointZoomBounds(0, 0)
            layer.setBigPointZoomBounds(1, 22)
            a.removeMapLayer(RemoveMapLayerParams(MARKER_LAYER_ID))
            markerShown = a.addMapLayer(AddMapLayerParams(layer))
        }
    }

    /** Draws the start (S) and end (E) camera of every enabled zone on OsmAnd's map. */
    fun showZones(list: List<Zone>) {
        zones = list
        call { a ->
            a.removeMapLayer(RemoveMapLayerParams(LAYER_ID))
            val points = list.filter { it.enabled }.flatMap { z ->
                val limit = "${z.maxSpeedKmh.toInt()} km/h" + if (z.bidirectional) ", both directions" else ""
                if (z.isArea) {
                    z.cameras.mapIndexed { i, c ->
                        AMapPoint("${z.id}-c$i", "C", z.name, "Village zone camera ${i + 1}, $limit", LAYER_ID,
                            Color.rgb(21, 101, 192), ALatLon(c.lat, c.lon), null, null)
                    }
                } else {
                    listOf(
                        AMapPoint("${z.id}-s", "S", z.name, "Trajectcontrole start, $limit", LAYER_ID,
                            Color.rgb(46, 125, 50), ALatLon(z.start.lat, z.start.lon), null, null),
                        AMapPoint("${z.id}-e", "E", z.name, "Trajectcontrole end, $limit", LAYER_ID,
                            Color.rgb(198, 40, 40), ALatLon(z.end.lat, z.end.lon), null, null),
                    )
                }
            }
            a.addMapLayer(AddMapLayerParams(AMapLayer(LAYER_ID, "Trajectcontroles", 5.5f, points)))
        }
    }

    private fun addWidgets() {
        call { a ->
            val group = AWidgetGroup(GROUP_ID, "Trajectcontrole", "Average speed zone arrow")
            group.setIconNames("widget_speed_day", "widget_speed_night")
            a.addWidgetGroup(AddWidgetGroupParams(group))
            // Earlier versions had six widgets; take them off the screen.
            LEGACY_WIDGET_IDS.forEach { a.removeMapWidget(RemoveMapWidgetParams(it)) }
            val accepted = a.addMapWidget(AddMapWidgetParams(buildWidget(lastState)))
            a.addMapWidget(AddMapWidgetParams(buildReportWidget()))
            // OsmAnd lists apps that use its API under Menu, Plugins, switched off until the user
            // turns them on; until then it refuses every call.
            refusedByOsmAnd = !accepted
            // Remembered, so the app stops explaining how to add the widget once OsmAnd took it.
            if (accepted) context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_ACCEPTED, true).apply()
            connectionInfo = (connectionInfo?.substringBefore(";") ?: "Connected") +
                if (accepted) "; OsmAnd accepted the widget" else "; OsmAnd refused the widget"
        }
    }

    /**
     * The left-panel widget: the arrow as its icon, the deviation as its value and "km/h over" or
     * "km/h under" below it. Outside a zone the text is empty, so OsmAnd hides the widget.
     */
    private fun buildWidget(state: DisplayState?): AMapWidget {
        val text = state?.arrow ?: WidgetText("", "")
        val widget = AMapWidget(
            ARROW_ID, "ic_action_speed", "Zone arrow (average vs limit)", "widget_speed_day", "widget_speed_night",
            text.value, text.caption, 900, openAppIntent(),
        )
        widget.setGroupId(GROUP_ID)
        widget.setRightPanelByDefault(false)
        val over = state?.overLimit
        val uri = icons.arrowUri(over ?: false, state?.deviationLabel ?: "")
        widget.setIconUris(uri, uri, uri)
        return widget
    }

    /**
     * Always visible once the user adds it (Configure screen, Add widget, Trajectcontrole, Report
     * camera). A tap opens an invisible screen that records the position and closes again.
     */
    private fun buildReportWidget(): AMapWidget {
        val recording = reportStatus != null
        val click = Intent(context, QuickReportActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
        val widget = AMapWidget(
            REPORT_ID, "ic_action_speed", "Report camera (tap at each camera)", "widget_speed_day", "widget_speed_night",
            if (recording) "1 of 2" else "Report", if (recording) "tap at last camera" else "camera here", 910, click,
        )
        widget.setGroupId(GROUP_ID)
        widget.setRightPanelByDefault(false)
        val uri = icons.cameraUri(recording)
        widget.setIconUris(uri, uri, uri)
        return widget
    }

    private fun openAppIntent() = Intent(context, MainActivity::class.java)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)

    private inline fun call(block: (IOsmAndAidlInterface) -> Unit) {
        val a = api ?: return
        try {
            block(a)
        } catch (e: RemoteException) {
            Log.w(TAG, "OsmAnd call failed", e)
        } catch (e: SecurityException) {
            Log.w(TAG, "OsmAnd refused the call", e)
        }
    }

    private fun isInstalled(pkg: String) = try {
        context.packageManager.getPackageInfo(pkg, 0)
        true
    } catch (_: PackageManager.NameNotFoundException) {
        false
    }

    companion object {
        /** True while OsmAnd refuses our widgets, usually because this app is switched off in its Plugins list. */
        @Volatile
        var refusedByOsmAnd = false
            private set

        /** One line on the OsmAnd connection, shown in the app to help diagnose missing widgets. */
        @Volatile
        var connectionInfo: String? = null
            private set

        /** Whether the arrow widget is on one of OsmAnd's panels; null when OsmAnd can't tell. */
        @Volatile
        var widgetOnPanel: Boolean? = null
            private set

        private const val PANEL_CHECK_MILLIS = 15_000L

        /** Whether OsmAnd ever accepted the arrow widget, i.e. this app is switched on in its Plugins list. */
        fun widgetAccepted(context: Context): Boolean =
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_ACCEPTED, false)

        private const val PREFS = "osmand"
        private const val KEY_ACCEPTED = "widget_accepted"
        private const val TAG = "OsmAndBridge"
        val OSMAND_PACKAGES = listOf("net.osmand.plus", "net.osmand", "net.osmand.dev")
        private const val GROUP_ID = "trajectcontrole"
        private const val LAYER_ID = "trajectcontrole_zones"
        private const val MARKER_LAYER_ID = "trajectcontrole_arrow"
        private const val MARKER_ID = "tc_arrow_marker"
        private const val ARROW_ID = "tc_arrow"
        private const val REPORT_ID = "tc_report"
        private val LEGACY_WIDGET_IDS = listOf("tc_limit", "tc_current", "tc_average", "tc_advice", "tc_deviation", "tc_summary")
    }
}
