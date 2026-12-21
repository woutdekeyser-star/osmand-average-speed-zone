package net.trajectcontrole.app

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Point
import android.os.Bundle
import android.view.MotionEvent
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import java.io.File
import kotlin.math.atan2
import kotlin.math.hypot
import net.trajectcontrole.engine.Zone
import net.trajectcontrole.engine.ZoneReports
import org.osmdroid.config.Configuration
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.util.BoundingBox
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.CopyrightOverlay
import org.osmdroid.views.overlay.Overlay
import org.osmdroid.views.overlay.Polygon
import org.osmdroid.views.overlay.Polyline

/**
 * All zones on an OpenStreetMap map, view only. Tap a zone to open its edit zone screen.
 *
 * Opened only from a Show map button, so the app downloads no map tiles until the user asks for
 * the map. Tiles are cached in the app's cache folder, so areas seen before load without data.
 */
class MapActivity : Activity() {
    private lateinit var store: ZoneStore
    private lateinit var map: MapView
    private var zones: List<Zone> = emptyList()
    private var selectedId: String? = null
    private var density = 1f

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = "Zone map"
        density = resources.displayMetrics.density
        configureOsmdroid(this)
        store = ZoneStore(this)
        selectedId = savedInstanceState?.getString(STATE_SELECTED) ?: intent.getStringExtra(EXTRA_FOCUS)

        map = MapView(this).apply {
            setTileSource(TileSourceFactory.MAPNIK)
            setMultiTouchControls(true)
            isTilesScaledToDpi = true
            setMinZoomLevel(6.0)
            setMaxZoomLevel(19.0)
        }
        val hint = TextView(this).apply {
            text = "Tap a zone to open it. Orange dashed: estimate. Grey: switched off."
            setBackgroundColor(Color.argb(220, 255, 255, 255))
            setTextColor(Color.rgb(29, 36, 48))
            val p = (8 * density).toInt()
            setPadding(p, p / 2, p, p / 2)
            textSize = 13f
        }
        setContentView(FrameLayout(this).apply {
            addView(map, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            addView(hint, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        })
        draw()
        if (savedInstanceState == null) {
            // Zooming needs the map's size, so wait for its first layout.
            map.addOnFirstLayoutListener { _, _, _, _, _ -> zoomTo(zones.firstOrNull { it.id == selectedId }) }
        } else {
            map.controller.setZoom(savedInstanceState.getDouble(STATE_ZOOM, 8.0))
            map.controller.setCenter(GeoPoint(savedInstanceState.getDouble(STATE_LAT), savedInstanceState.getDouble(STATE_LON)))
        }
    }

    override fun onResume() {
        super.onResume()
        map.onResume()
        draw() // the zone may have been edited or deleted on the edit zone screen
    }

    override fun onPause() {
        map.onPause()
        super.onPause()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_SELECTED, selectedId)
        outState.putDouble(STATE_ZOOM, map.zoomLevelDouble)
        outState.putDouble(STATE_LAT, map.mapCenter.latitude)
        outState.putDouble(STATE_LON, map.mapCenter.longitude)
    }

    /** Draws every zone; the selected one last, so it lies on top. */
    private fun draw() {
        zones = store.load()
        map.overlays.clear()
        val (selected, others) = zones.partition { it.id == selectedId }
        for (z in others + selected) map.overlays.add(zoneOverlay(z, z.id == selectedId))
        map.overlays.add(CopyrightOverlay(this))
        map.overlays.add(TapOverlay())
        map.invalidate()
    }

    private fun zoneOverlay(z: Zone, selected: Boolean): Overlay {
        val estimate = ZoneReports.isEstimate(z)
        val color = when {
            selected -> if (estimate) EST_COLOR else SELECTED_COLOR
            !z.enabled -> OFF_COLOR
            estimate -> EST_COLOR
            else -> ZONE_COLOR
        }
        val width = (if (selected) 6f else 4f) * density
        fun Paint.style() {
            this.color = color
            strokeWidth = width
            strokeCap = Paint.Cap.ROUND
            alpha = if (z.enabled || selected) 220 else 150
            pathEffect = when {
                estimate -> DashPathEffect(floatArrayOf(10 * density, 6 * density), 0f)
                !z.enabled -> DashPathEffect(floatArrayOf(4 * density, 6 * density), 0f)
                else -> null
            }
        }
        val points = outline(z).map { GeoPoint(it.lat, it.lon) }
        return if (z.isArea) {
            Polygon().apply {
                setPoints(points)
                outlinePaint.style()
                fillPaint.color = Color.argb(if (selected) 50 else 25, Color.red(color), Color.green(color), Color.blue(color))
            }
        } else {
            Polyline().apply {
                setPoints(points)
                outlinePaint.style()
            }
        }
    }

    /** A section zone as a line from start to end; a village zone as a ring through its cameras. */
    private fun outline(z: Zone): List<net.trajectcontrole.engine.GeoPoint> {
        if (!z.isArea) return listOf(z.start, z.end)
        val lat = z.cameras.map { it.lat }.average()
        val lon = z.cameras.map { it.lon }.average()
        val ring = z.cameras.sortedBy { atan2(it.lat - lat, it.lon - lon) }
        return ring + ring.first()
    }

    private fun zoomTo(zone: Zone?) {
        val pts = (zone?.let { outline(it) } ?: zones.flatMap { it.cameras })
            .map { GeoPoint(it.lat, it.lon) }
        if (pts.isEmpty()) {
            // No zones at all: show the middle of Belgium.
            map.controller.setZoom(8.5)
            map.controller.setCenter(GeoPoint(50.85, 4.35))
            return
        }
        val box = BoundingBox.fromGeoPoints(pts)
        val border = (48 * density).toInt()
        if (zone != null && box.latitudeSpan < 0.002 && box.longitudeSpanWithDateLine < 0.002) {
            map.controller.setZoom(16.0)
            map.controller.setCenter(box.centerWithDateLine)
        } else {
            map.zoomToBoundingBox(box.increaseByScale(1.2f), false, border)
            if (zone != null && map.zoomLevelDouble > 17.0) map.controller.setZoom(17.0)
        }
    }

    /**
     * Finds the zone nearest to a tap, within a finger's width, and opens its details. Done here
     * rather than by the lines themselves so thin lines are easy to hit and the nearest one wins.
     */
    private inner class TapOverlay : Overlay() {
        override fun onSingleTapConfirmed(e: MotionEvent, mapView: MapView): Boolean {
            val proj = mapView.projection
            val tolerance = 24 * density
            val a = Point()
            val b = Point()
            var best: Zone? = null
            var bestDist = Double.MAX_VALUE
            for (z in zones) {
                val ring = outline(z)
                var inside = false
                for (i in 0 until ring.size - 1) {
                    proj.toPixels(GeoPoint(ring[i].lat, ring[i].lon), a)
                    proj.toPixels(GeoPoint(ring[i + 1].lat, ring[i + 1].lon), b)
                    val d = segmentDistance(e.x.toDouble(), e.y.toDouble(), a, b)
                    if (d < bestDist) {
                        bestDist = d
                        best = z
                    }
                    // Ray casting: a tap inside a village zone counts as on it.
                    if ((a.y > e.y) != (b.y > e.y) && e.x < a.x + (b.x - a.x) * (e.y - a.y) / (b.y - a.y).toFloat()) {
                        inside = !inside
                    }
                }
                if (z.isArea && inside && bestDist > tolerance) {
                    bestDist = tolerance.toDouble()
                    best = z
                }
            }
            val zone = best?.takeIf { bestDist <= tolerance } ?: return false
            selectedId = zone.id
            draw()
            EditZoneActivity.open(this@MapActivity, zoneId = zone.id, fromMap = true)
            return true
        }
    }

    companion object {
        private const val EXTRA_FOCUS = "focus_zone_id"
        private const val STATE_SELECTED = "selected"
        private const val STATE_ZOOM = "zoom"
        private const val STATE_LAT = "lat"
        private const val STATE_LON = "lon"
        private val ZONE_COLOR = Color.rgb(36, 50, 74)
        private val SELECTED_COLOR = Color.rgb(31, 111, 235)
        private val EST_COLOR = Color.rgb(224, 122, 0)
        private val OFF_COLOR = Color.rgb(160, 168, 182)

        /** Opens the map; with [focusZoneId], zoomed in on that zone and highlighted. */
        fun open(context: Context, focusZoneId: String? = null) {
            context.startActivity(Intent(context, MapActivity::class.java).putExtra(EXTRA_FOCUS, focusZoneId))
        }

        /**
         * osmdroid settings: identify the app to the OpenStreetMap tile servers, as their usage
         * policy asks, and keep the tile cache in app storage, which needs no storage permission.
         */
        private fun configureOsmdroid(context: Context) {
            val config = Configuration.getInstance()
            config.load(context, context.getSharedPreferences("osmdroid", Context.MODE_PRIVATE))
            config.userAgentValue = context.packageName
            val base = File(context.cacheDir, "osmdroid")
            config.osmdroidBasePath = base
            config.osmdroidTileCache = File(base, "tiles")
        }

        /** Distance in pixels from point (px, py) to the segment a-b. */
        private fun segmentDistance(px: Double, py: Double, a: Point, b: Point): Double {
            val dx = (b.x - a.x).toDouble()
            val dy = (b.y - a.y).toDouble()
            val len2 = dx * dx + dy * dy
            val t = if (len2 == 0.0) 0.0 else (((px - a.x) * dx + (py - a.y) * dy) / len2).coerceIn(0.0, 1.0)
            return hypot(px - (a.x + t * dx), py - (a.y + t * dy))
        }
    }
}
