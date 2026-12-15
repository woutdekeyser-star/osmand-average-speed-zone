package net.trajectcontrole.app

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread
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
                    "you already have. Your own zones are kept.\n\nSubmit sends one of your zones for review. " +
                    "It opens a form on GitHub (a free account is needed).",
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
        val merge = CommunityZones.merge(store.load(), list.zones)
        store.save(merge.zones)
        publishedIds = list.zones.map { it.id }.toSet()
        onChanged()
        val msg = buildString {
            append("${list.zones.size} zones in the community list: ${merge.added} new, ${merge.updated} updated.")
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

    private fun submit(zone: Zone) {
        val url = CommunityZones.submissionUrl(zone, correctsPublished = zone.baseId in publishedIds)
        try {
            activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (e: Exception) {
            toast("No browser found to open GitHub.")
        }
    }

    private fun toast(msg: String) = Toast.makeText(activity, msg, Toast.LENGTH_LONG).show()
}
