package net.trajectcontrole.app

import android.content.Context
import java.io.File
import net.trajectcontrole.engine.BuiltinZones
import net.trajectcontrole.engine.GeoPoint
import net.trajectcontrole.engine.Zone
import net.trajectcontrole.engine.ZoneCsv

/**
 * The user's zone list, kept as a CSV file in the app's private storage.
 *
 * The known Flemish zones shipped in assets/builtin-zones.csv are merged in once per app version,
 * see [BuiltinZones] for how the user's own edits and deletions are kept.
 */
class ZoneStore(private val context: Context) {
    private val file = File(context.filesDir, "zones.csv")
    private val prefs = context.getSharedPreferences("draft", Context.MODE_PRIVATE)
    private val builtinPrefs = context.getSharedPreferences("builtin_zones", Context.MODE_PRIVATE)

    fun load(): List<Zone> {
        mergeBuiltinIfNeeded()
        return readFile()
    }

    private fun readFile(): List<Zone> = if (file.exists()) ZoneCsv.parse(file.readText()).zones else emptyList()

    private fun builtinState() = BuiltinZones.State(
        deleted = builtinPrefs.getStringSet("deleted", emptySet())!!.toSet(),
        customized = builtinPrefs.getStringSet("customized", emptySet())!!.toSet(),
    )

    private fun addToSet(key: String, id: String) {
        val set = builtinPrefs.getStringSet(key, emptySet())!!.toMutableSet()
        if (set.add(id)) builtinPrefs.edit().putStringSet(key, set).apply()
    }

    private fun shippedZones(): List<Zone> = try {
        context.assets.open(BUILTIN_ASSET).bufferedReader().use { ZoneCsv.parse(it.readText()).zones }
    } catch (e: java.io.IOException) {
        emptyList()
    }

    /** Merges the shipped zones after a fresh install or an update that may carry a new list. */
    private fun mergeBuiltinIfNeeded() {
        @Suppress("DEPRECATION")
        val version = context.packageManager.getPackageInfo(context.packageName, 0).lastUpdateTime
        if (mergedFor == version) return
        if (builtinPrefs.getLong("merged_for", -1L) == version) {
            mergedFor = version
            return
        }
        val merged = BuiltinZones.merge(readFile(), shippedZones(), builtinState())
        builtinPrefs.edit().putLong("merged_for", version).apply()
        mergedFor = version
        writeFile(merged)
    }

    /** Puts the zone list back to the shipped built-in zones the user deleted or edited. */
    fun restoreBuiltin() {
        builtinPrefs.edit().remove("deleted").remove("customized").apply()
        save(BuiltinZones.merge(readFile().filterNot { BuiltinZones.isBuiltin(it.id) }, shippedZones(), builtinState()))
    }

    fun save(zones: List<Zone>) {
        writeFile(zones)
        listeners.forEach { it() }
    }

    private fun writeFile(zones: List<Zone>) {
        val tmp = File(file.parentFile, "zones.csv.tmp")
        tmp.writeText(ZoneCsv.write(zones))
        tmp.renameTo(file)
    }

    fun upsert(zone: Zone) {
        val zones = load().toMutableList()
        val i = zones.indexOfFirst { it.id == zone.id }
        if (i >= 0 && BuiltinZones.isBuiltin(zone.id) && BuiltinZones.isCustomized(zones[i], zone)) addToSet("customized", zone.id)
        if (i >= 0) zones[i] = zone else zones += zone
        save(zones)
    }

    /** Records built-in zones changed or removed by the community list, see [BuiltinZones.State]. */
    fun markBuiltin(customized: Collection<String>, deleted: Collection<String>) {
        customized.forEach { addToSet("customized", it) }
        deleted.forEach { addToSet("deleted", it) }
    }

    fun delete(id: String) {
        if (BuiltinZones.isBuiltin(id)) addToSet("deleted", id)
        save(load().filterNot { it.id == id })
    }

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
        const val BUILTIN_ASSET = "builtin-zones.csv"

        /** App version whose built-in list was merged in this process, to skip the prefs check. */
        @Volatile private var mergedFor = -1L

        /** Called after every save, so a running tracker picks up edits. Main thread only. */
        val listeners = mutableListOf<() -> Unit>()
    }
}
