package net.trajectcontrole.app

import android.content.Context
import java.io.File
import java.text.DateFormat
import java.util.Date
import net.trajectcontrole.engine.BuiltinZones
import net.trajectcontrole.engine.GeoPoint
import net.trajectcontrole.engine.Zone
import net.trajectcontrole.engine.ZoneCsv

/**
 * The user's zone list, kept as a CSV file in the app's private storage.
 *
 * The known zones shipped in assets/builtin-zones.csv are merged in once per app version,
 * see [BuiltinZones] for how the user's own edits and deletions are kept. The Built-in button
 * and the nightly [BuiltinUpdateJob] download the newest list from GitHub; it is kept in
 * [latestFile] and used instead of the shipped one until the next app update.
 */
class ZoneStore(private val context: Context) {
    private val file = File(context.filesDir, "zones.csv")
    private val latestFile = File(context.filesDir, "builtin-zones-latest.csv")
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
        if (latestFile.exists()) {
            ZoneCsv.parse(latestFile.readText()).zones
        } else {
            context.assets.open(BUILTIN_ASSET).bufferedReader().use { ZoneCsv.parse(it.readText()).zones }
        }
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
        // A new app version ships a list at least as new as an earlier download.
        latestFile.delete()
        val merged = BuiltinZones.merge(readFile(), shippedZones(), builtinState())
        builtinPrefs.edit().putLong("merged_for", version).apply()
        mergedFor = version
        writeFile(merged)
    }

    /**
     * Takes [csv], the newest built-in list downloaded from GitHub, and merges it in. With
     * [restore], built-in zones the user deleted or edited come back as the list has them;
     * otherwise the user's edits and deletions are kept. Returns the number of zones in the list.
     */
    fun updateBuiltin(csv: String, restore: Boolean): Int {
        val list = ZoneCsv.parse(csv).zones.filter { BuiltinZones.isBuiltin(it.id) }
        require(list.isNotEmpty()) { "the downloaded list holds no zones" }
        // First handle a just installed app version, which would otherwise put its own list back later.
        mergeBuiltinIfNeeded()
        val before = readFile()
        val tmp = File(latestFile.parentFile, "builtin-zones-latest.csv.tmp")
        tmp.writeText(csv)
        tmp.renameTo(latestFile)
        val stored = if (restore) {
            builtinPrefs.edit().remove("deleted").remove("customized").apply()
            before.filterNot { BuiltinZones.isBuiltin(it.id) }
        } else {
            before
        }
        val merged = BuiltinZones.merge(stored, list, builtinState())
        if (merged != before) save(merged)
        builtinPrefs.edit().putLong("downloaded_at", System.currentTimeMillis()).apply()
        return list.size
    }

    /** When the built-in list was last downloaded, by hand or at night; null when never. */
    val lastDownload: Long?
        get() = builtinPrefs.getLong("downloaded_at", 0L).takeIf { it > 0 }

    fun lastDownloadText(): String = lastDownload?.let {
        "Latest download: " + DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(it))
    } ?: "Not downloaded yet: this is the list that came with the app."

    /** Whether the built-in list is downloaded every night, see [BuiltinUpdateJob]. On by default. */
    var nightlyUpdate: Boolean
        get() = builtinPrefs.getBoolean("nightly_update", true)
        set(value) = builtinPrefs.edit().putBoolean("nightly_update", value).apply()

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
