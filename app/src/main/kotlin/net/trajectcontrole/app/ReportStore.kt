package net.trajectcontrole.app

import android.content.Context
import java.io.File
import net.trajectcontrole.engine.GeoPoint
import org.json.JSONArray
import org.json.JSONObject

/**
 * Zone reports made with the one-tap "Camera here" button while driving: the first camera while
 * the second one is still to come, and the finished reports waiting to be completed in the app
 * (speed limit, name, photos) and sent.
 */
class ReportStore(context: Context) {
    private val file = File(context.filesDir, "reports.json")
    private val prefs = context.getSharedPreferences("quick_report", Context.MODE_PRIVATE)

    /** A position tapped as a camera. */
    data class Tap(val point: GeoPoint, val accuracyMeters: Double?, val timeMillis: Long)

    /** A zone from two taps, with the GPS track driven between them. */
    data class Pending(val id: String, val start: Tap, val end: Tap, val track: List<GeoPoint>)

    /** The first camera of the report being recorded, or null when none is. */
    var recordingStart: Tap?
        get() {
            val lat = prefs.getString("lat", null)?.toDoubleOrNull() ?: return null
            val lon = prefs.getString("lon", null)?.toDoubleOrNull() ?: return null
            return Tap(GeoPoint(lat, lon), prefs.getString("acc", null)?.toDoubleOrNull(), prefs.getLong("time", 0L))
        }
        set(value) {
            prefs.edit().apply {
                if (value == null) {
                    clear()
                } else {
                    putString("lat", value.point.lat.toString())
                    putString("lon", value.point.lon.toString())
                    putString("acc", value.accuracyMeters?.toString())
                    putLong("time", value.timeMillis)
                }
            }.apply()
        }

    fun pending(): List<Pending> = try {
        val arr = if (file.exists()) JSONArray(file.readText()) else JSONArray()
        (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            val track = o.getJSONArray("track")
            Pending(
                id = o.getString("id"),
                start = tap(o.getJSONObject("start")),
                end = tap(o.getJSONObject("end")),
                track = (0 until track.length()).map { j ->
                    val p = track.getJSONArray(j)
                    GeoPoint(p.getDouble(0), p.getDouble(1))
                },
            )
        }
    } catch (e: Exception) {
        emptyList()
    }

    fun find(id: String): Pending? = pending().firstOrNull { it.id == id }

    fun add(report: Pending) = write(pending() + report)

    fun remove(id: String) = write(pending().filterNot { it.id == id })

    private fun write(list: List<Pending>) {
        val arr = JSONArray()
        for (r in list) {
            val track = JSONArray()
            r.track.forEach { track.put(JSONArray().put(it.lat).put(it.lon)) }
            arr.put(
                JSONObject()
                    .put("id", r.id)
                    .put("start", json(r.start))
                    .put("end", json(r.end))
                    .put("track", track),
            )
        }
        val tmp = File(file.parentFile, "reports.json.tmp")
        tmp.writeText(arr.toString())
        tmp.renameTo(file)
    }

    private fun json(t: Tap) = JSONObject()
        .put("lat", t.point.lat)
        .put("lon", t.point.lon)
        .put("acc", t.accuracyMeters ?: JSONObject.NULL)
        .put("time", t.timeMillis)

    private fun tap(o: JSONObject) = Tap(
        GeoPoint(o.getDouble("lat"), o.getDouble("lon")),
        if (o.isNull("acc")) null else o.getDouble("acc"),
        o.getLong("time"),
    )
}
