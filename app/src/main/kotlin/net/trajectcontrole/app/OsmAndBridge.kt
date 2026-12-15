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
import net.osmand.aidlapi.map.ALocation
import net.osmand.aidlapi.map.SetLocationParams
import net.osmand.aidlapi.maplayer.AMapLayer
import net.osmand.aidlapi.maplayer.AddMapLayerParams
import net.osmand.aidlapi.maplayer.RemoveMapLayerParams
import net.osmand.aidlapi.maplayer.point.AMapPoint
import net.osmand.aidlapi.mapwidget.AMapWidget
import net.osmand.aidlapi.mapwidget.AWidgetGroup
import net.osmand.aidlapi.mapwidget.AddMapWidgetParams
import net.osmand.aidlapi.mapwidget.AddWidgetGroupParams
import net.osmand.aidlapi.mapwidget.RemoveMapWidgetParams
import net.osmand.aidlapi.mapwidget.RemoveWidgetGroupParams
import net.osmand.aidlapi.mapwidget.UpdateMapWidgetParams
import net.trajectcontrole.engine.AdviceIcon
import net.trajectcontrole.engine.DisplayState
import net.trajectcontrole.engine.WidgetText
import net.trajectcontrole.engine.Zone

/**
 * Connection to OsmAnd's AIDL service. Adds a widget group with five widgets to OsmAnd's map
 * screen and draws the zone cameras as points on the map. OsmAnd's own navigation is untouched.
 *
 * The widgets appear in OsmAnd under Menu, Configure screen, where the user can place them.
 */
class OsmAndBridge(private val context: Context, private val icons: IconFactory) {
    private var api: IOsmAndAidlInterface? = null
    private var bound = false
    private var zones: List<Zone> = emptyList()
    private var lastState: DisplayState? = null

    /** The OsmAnd package found on the device, or null when none is installed. */
    val osmandPackage: String? = OSMAND_PACKAGES.firstOrNull { isInstalled(it) }

    val isConnected: Boolean get() = api != null

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, service: IBinder) {
            api = IOsmAndAidlInterface.Stub.asInterface(service)
            Log.i(TAG, "connected to $name")
            connectionInfo = "Connected to ${name.packageName}"
            // OsmAnd may have restarted: (re)create everything.
            addWidgets()
            showZones(zones)
            lastState?.let { show(it) }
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
            WIDGETS.forEach { a.removeMapWidget(RemoveMapWidgetParams(it.id)) }
            a.removeWidgetGroup(RemoveWidgetGroupParams(GROUP_ID))
            a.removeMapLayer(RemoveMapLayerParams(LAYER_ID))
        }
        if (bound) context.unbindService(connection)
        bound = false
        api = null
        refusedByOsmAnd = false
        connectionInfo = null
    }

    /** Pushes new widget texts. Called once per GPS fix. */
    fun show(state: DisplayState) {
        lastState = state
        call { a ->
            var missing = false
            for (w in WIDGETS) {
                val widget = buildWidget(w, w.text(state), if (w.id in ADVICE_ICON_IDS) state.adviceIcon else null)
                if (!a.updateMapWidget(UpdateMapWidgetParams(widget))) missing = true
            }
            // OsmAnd does not know our widgets: it restarted, or the user only just switched this
            // app on in OsmAnd's Plugins screen. Register the group and widgets again.
            if (missing) addWidgets()
        }
    }

    /**
     * Moves OsmAnd's own position marker, so the map follows a simulated drive. OsmAnd only
     * accepts this when the app has the System permission in OsmAnd's Plugins screen; without it
     * the widgets still work, the map just does not move.
     */
    fun setOsmAndLocation(lat: Double, lon: Double, speedMps: Double, bearing: Double, timeMillis: Long) {
        call { a ->
            val loc = ALocation.builder()
                .setLatitude(lat).setLongitude(lon).setTime(timeMillis)
                .hasSpeed(true).setSpeed(speedMps.toFloat())
                .hasBearing(true).setBearing(bearing.toFloat())
                .hasAccuracy(true).setAccuracy(5f)
                .build()
            a.setLocation(SetLocationParams(loc, 5000L))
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
            val group = AWidgetGroup(GROUP_ID, "Trajectcontrole", "Average speed zone monitor")
            group.setIconNames("widget_speed_day", "widget_speed_night")
            a.addWidgetGroup(AddWidgetGroupParams(group))
            val current = lastState
            var accepted = true
            for (w in WIDGETS) {
                val text = current?.let { w.text(it) } ?: WidgetText("", "")
                val icon = if (w.id in ADVICE_ICON_IDS) current?.adviceIcon ?: AdviceIcon.NONE else null
                if (!a.addMapWidget(AddMapWidgetParams(buildWidget(w, text, icon)))) accepted = false
            }
            // OsmAnd lists apps that use its API under Menu, Plugins, switched off until the user
            // turns them on; until then it refuses every call.
            refusedByOsmAnd = !accepted
            connectionInfo = (connectionInfo?.substringBefore(";") ?: "Connected") +
                if (accepted) "; OsmAnd accepted the widgets" else "; OsmAnd refused the widgets"
        }
    }

    private fun buildWidget(w: WidgetDef, text: WidgetText, advice: AdviceIcon?): AMapWidget {
        val widget = AMapWidget(
            w.id, "ic_action_speed", w.title, "widget_speed_day", "widget_speed_night",
            text.value, text.caption, w.order, openAppIntent(),
        )
        widget.setGroupId(GROUP_ID)
        val uri = when (w.id) {
            LIMIT_ID -> icons.limitIconUri()
            ADVICE_ID, SUMMARY_ID -> icons.adviceIconUri(advice ?: AdviceIcon.NONE)
            else -> null
        }
        if (uri != null) widget.setIconUris(uri, uri, uri)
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

    private class WidgetDef(val id: String, val title: String, val order: Int, val text: (DisplayState) -> WidgetText)

    companion object {
        /** True while OsmAnd refuses our widgets, usually because this app is switched off in its Plugins list. */
        @Volatile
        var refusedByOsmAnd = false
            private set

        /** One line on the OsmAnd connection, shown in the app to help diagnose missing widgets. */
        @Volatile
        var connectionInfo: String? = null
            private set

        private const val TAG = "OsmAndBridge"
        val OSMAND_PACKAGES = listOf("net.osmand.plus", "net.osmand", "net.osmand.dev")
        private const val GROUP_ID = "trajectcontrole"
        private const val LAYER_ID = "trajectcontrole_zones"
        private const val LIMIT_ID = "tc_limit"
        private const val ADVICE_ID = "tc_advice"
        private const val SUMMARY_ID = "tc_summary"
        private val ADVICE_ICON_IDS = setOf(ADVICE_ID, SUMMARY_ID)

        private val WIDGETS = listOf(
            WidgetDef(LIMIT_ID, "Zone limit", 900) { it.limit },
            WidgetDef("tc_current", "Current speed", 901) { it.current },
            WidgetDef("tc_average", "Zone average", 902) { it.average },
            WidgetDef(ADVICE_ID, "Speed advice", 903) { it.advice },
            WidgetDef("tc_deviation", "Deviation from limit", 904) { it.deviation },
            WidgetDef(SUMMARY_ID, "Zone summary (all in one)", 905) { it.summary },
        )
    }
}
