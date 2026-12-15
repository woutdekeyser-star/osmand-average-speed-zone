package net.trajectcontrole.app

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread
import net.trajectcontrole.engine.BuiltinZones
import net.trajectcontrole.engine.CommunityZones
import net.trajectcontrole.engine.Zone

/**
 * The "Community" button: download the shared zone list into the user's own, or submit one of the
 * user's zones for review (opens a filled-in GitHub issue form in the browser).
 */
class Community(private val activity: Activity, private val store: ZoneStore, private val onChanged: () -> Unit) {
    private val prefs = activity.getSharedPreferences("community", Context.MODE_PRIVATE)
    private val main = Handler(Looper.getMainLooper())

    /** Ids of zones that came from the community list, so a submission for one is a correction. */
    private var publishedIds: Set<String>
        get() = prefs.getStringSet("ids", emptySet())!!
        set(value) = prefs.edit().putStringSet("ids", value).apply()

    fun show() {
        AlertDialog.Builder(activity)
            .setTitle("Community zones")
            .setMessage(
                "Download adds zones shared by other drivers and checked by a moderator, and updates the ones " +
                    "you already have. Your own zones are kept.\n\nSubmit sends one of your zones for review, " +
                    "with photos you take in the app. It opens a form on GitHub (a free account is needed).",
            )
            .setPositiveButton("Download") { _, _ -> download() }
            .setNeutralButton("Submit a zone") { _, _ -> pickZoneToSubmit() }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun download() {
        toast("Downloading community zones…")
        thread {
            val result = runCatching {
                val conn = URL(CommunityZones.LIST_URL).openConnection() as HttpURLConnection
                conn.connectTimeout = 15_000
                conn.readTimeout = 15_000
                try {
                    if (conn.responseCode != 200) throw RuntimeException("server answered ${conn.responseCode}")
                    CommunityZones.parse(conn.inputStream.bufferedReader().use { it.readText() })
                } finally {
                    conn.disconnect()
                }
            }
            main.post { result.fold(::apply, { toast("Download failed: ${it.message}") }) }
        }
    }

    private fun apply(list: CommunityZones.ParseResult) {
        val merge = CommunityZones.merge(store.load(), list.zones, list.removed)
        store.save(merge.zones)
        // Approved corrections of built-in zones stay when an app update ships the old version;
        // built-in zones reported gone stay deleted.
        store.markBuiltin(
            customized = list.zones.map { it.id }.filter { BuiltinZones.isBuiltin(it) },
            deleted = list.removed.filter { BuiltinZones.isBuiltin(it) },
        )
        publishedIds = list.zones.map { it.id }.toSet()
        onChanged()
        val msg = buildString {
            append("${list.zones.size} zones in the community list: ${merge.added} new, ${merge.updated} updated.")
            if (merge.removed > 0) append(" ${merge.removed} removed because their cameras are gone.")
            if (list.errors.isNotEmpty()) append("\n\nSkipped (needs a newer app?):\n" + list.errors.take(5).joinToString("\n"))
        }
        AlertDialog.Builder(activity).setMessage(msg).setPositiveButton("OK", null).show()
    }

    private fun pickZoneToSubmit() {
        val zones = store.load().filterNot { it.id.endsWith(Zone.REVERSE_SUFFIX) }
        if (zones.isEmpty()) {
            toast("Add a zone first.")
            return
        }
        AlertDialog.Builder(activity)
            .setTitle("Submit which zone?")
            .setItems(zones.map { it.name }.toTypedArray()) { _, i -> submit(zones[i]) }
            .setNegativeButton("Cancel", null)
            .show()
    }

    /** Opens the report screen, where photos can be added before GitHub opens. */
    private fun submit(zone: Zone) = ReportActivity.open(activity, zoneId = zone.baseId)

    private fun toast(msg: String) = Toast.makeText(activity, msg, Toast.LENGTH_LONG).show()

    companion object {
        /** Whether [id] came from the community list, so a report about it is a correction. */
        fun isPublished(context: Context, id: String): Boolean =
            id in context.getSharedPreferences("community", Context.MODE_PRIVATE).getStringSet("ids", emptySet())!!
    }
}
