package net.trajectcontrole.app

import android.content.Context
import java.io.File
import net.trajectcontrole.engine.GeoPoint
import net.trajectcontrole.engine.Zone
import net.trajectcontrole.engine.ZoneCsv

/** The user's zone list, kept as a CSV file in the app's private storage. */
class ZoneStore(context: Context) {
    private val file = File(context.filesDir, "zones.csv")
    private val prefs = context.getSharedPreferences("draft", Context.MODE_PRIVATE)

    fun load(): List<Zone> = if (file.exists()) ZoneCsv.parse(file.readText()).zones else emptyList()

    fun save(zones: List<Zone>) {
        val tmp = File(file.parentFile, "zones.csv.tmp")
        tmp.writeText(ZoneCsv.write(zones))
        tmp.renameTo(file)
        listeners.forEach { it() }
    }

    fun upsert(zone: Zone) {
        val zones = load().toMutableList()
        val i = zones.indexOfFirst { it.id == zone.id }
        if (i >= 0) zones[i] = zone else zones += zone
        save(zones)
    }

    fun delete(id: String) = save(load().filterNot { it.id == id })

    fun newId(): String = "z" + System.currentTimeMillis().toString(36)

    /** A start or end point picked from a shared location, waiting for its other half. */
    var draftStart: GeoPoint?
        get() = readPoint("start")
        set(value) = writePoint("start", value)

    var draftEnd: GeoPoint?
        get() = readPoint("end")
        set(value) = writePoint("end", value)

    /** Extra cameras picked for a new village zone. */
    var draftExtra: List<GeoPoint>
        get() = prefs.getString("extra", null).orEmpty().split('|').filter { it.isNotBlank() }.mapNotNull { s ->
            val p = s.split(' ')
            val lat = p.getOrNull(0)?.toDoubleOrNull()
            val lon = p.getOrNull(1)?.toDoubleOrNull()
            if (lat != null && lon != null) GeoPoint(lat, lon) else null
        }
        set(value) = prefs.edit().putString("extra", value.joinToString("|") { "${it.lat} ${it.lon}" }).apply()

    private fun readPoint(key: String): GeoPoint? {
        val lat = prefs.getString("${key}_lat", null)?.toDoubleOrNull() ?: return null
        val lon = prefs.getString("${key}_lon", null)?.toDoubleOrNull() ?: return null
        return GeoPoint(lat, lon)
    }

    private fun writePoint(key: String, p: GeoPoint?) {
        prefs.edit().apply {
            if (p == null) {
                remove("${key}_lat")
                remove("${key}_lon")
            } else {
                putString("${key}_lat", p.lat.toString())
                putString("${key}_lon", p.lon.toString())
            }
        }.apply()
    }

    companion object {
        /** Called after every save, so a running tracker picks up edits. Main thread only. */
        val listeners = mutableListOf<() -> Unit>()
    }
}
