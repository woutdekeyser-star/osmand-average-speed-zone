package net.trajectcontrole.app

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread
import net.trajectcontrole.engine.BuiltinZones
import net.trajectcontrole.engine.ZoneCsv

/**
 * The Manage zones screen: back up and restore the zone list as CSV (export and import), get the newest built-in zones
 * from GitHub, and add or change a zone (the edit zone screen, [EditZoneActivity]).
 */
class ManageZonesActivity : Activity() {
    private lateinit var store: ZoneStore

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = "Manage zones"
        store = ZoneStore(this)
        setContentView(buildLayout())
    }

    private fun buildLayout(): View {
        val pad = (16 * resources.displayMetrics.density).toInt()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }
        fun entry(label: String, explanation: String, onClick: () -> Unit) {
            root.addView(Button(this).apply {
                text = label
                setOnClickListener { onClick() }
            })
            root.addView(TextView(this).apply {
                text = explanation
                setPadding(pad / 4, 0, pad / 4, pad)
            })
        }
        entry("Add or change a zone", "Add, change or delete a zone, save the change or report it to the moderator so it can go into the built-in list for everyone.") {
            EditZoneActivity.openChooser(this)
        }
        entry("Built-in", "Get the newest list of known trajectcontroles in Flanders from GitHub.") { confirmBuiltin() }
        entry("Create backup", "Save all your zones as a CSV file on your phone.") { pickExport() }
        entry("Restore backup", "Add zones from a CSV file on your phone.") { pickImport() }
        return ScrollView(this).apply { addView(root) }
    }

    // --- Built-in zones -----------------------------------------------------------------------

    private fun confirmBuiltin() {
        AlertDialog.Builder(this)
            .setTitle("Built-in zones")
            .setMessage(
                "Downloads the newest list of known trajectcontroles in Flanders (from OpenStreetMap and the " +
                    "Agentschap Wegen en Verkeer list) from GitHub.\n\n" +
                    "Update keeps the built-in zones you edited or deleted as they are. Update and restore " +
                    "also brings those back as the list has them. Your own zones always stay.",
            )
            .setPositiveButton("Update") { _, _ -> downloadBuiltin(restore = false) }
            .setNeutralButton("Update and restore") { _, _ -> downloadBuiltin(restore = true) }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun downloadBuiltin(restore: Boolean) {
        val waiting = AlertDialog.Builder(this)
            .setMessage("Downloading the built-in zones…")
            .setCancelable(false)
            .create()
        waiting.show()
        val app = applicationContext
        thread {
            val result = runCatching {
                val conn = URL(ZoneStore.BUILTIN_URL).openConnection() as HttpURLConnection
                conn.connectTimeout = 15_000
                conn.readTimeout = 30_000
                conn.useCaches = false
                try {
                    if (conn.responseCode != 200) throw RuntimeException("GitHub answered ${conn.responseCode}")
                    conn.inputStream.bufferedReader().use { it.readText() }
                } finally {
                    conn.disconnect()
                }
            }
            runOnUiThread {
                // Saved on the main thread: a running monitor listens to zone changes there.
                val updated = result.mapCatching { csv -> ZoneStore(app).updateBuiltin(csv, restore) }
                if (isDestroyed) return@runOnUiThread
                waiting.dismiss()
                updated.fold(
                    { n -> message("Updated: the newest built-in list has $n zones.") },
                    { message("Download failed: ${it.message}. Check your internet connection and try again.") },
                )
            }
        }
    }

    // --- Import and export --------------------------------------------------------------------

    private fun pickImport() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE)
            .setType("*/*")
            .putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("text/csv", "text/comma-separated-values", "text/plain"))
        startActivityForResult(intent, REQ_IMPORT)
    }

    private fun pickExport() {
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE)
            .setType("text/csv")
            .putExtra(Intent.EXTRA_TITLE, "trajectcontrole-backup.csv")
        startActivityForResult(intent, REQ_EXPORT)
    }

    @Deprecated("Deprecated in Android")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val uri = data?.data
        if (resultCode != RESULT_OK || uri == null) return
        try {
            when (requestCode) {
                REQ_IMPORT -> {
                    val text = contentResolver.openInputStream(uri)!!.bufferedReader().use { it.readText() }
                    val result = ZoneCsv.parse(text)
                    // A backup never overwrites a zone in the list: zones already there (same id) are
                    // skipped, so restoring the same backup twice adds nothing. Own zones keep their id
                    // unless another zone already has it with other details; then they get a fresh one.
                    val current = store.load()
                    val byId = current.associateBy { it.id }
                    val imported = result.zones.mapNotNull { z ->
                        val there = byId[z.id]
                        when {
                            there == null -> z
                            BuiltinZones.isBuiltin(z.id) || there == z -> null
                            else -> z.copy(id = store.newId() + "-" + z.id)
                        }
                    }
                    store.save(current + imported)
                    message(
                        "Restored ${imported.size} zones from the backup" +
                            (if (imported.size < result.zones.size) "; ${result.zones.size - imported.size} were already in your list." else ".") +
                            if (result.errors.isEmpty()) "" else "\nSkipped:\n" + result.errors.take(5).joinToString("\n"),
                    )
                }
                REQ_EXPORT -> {
                    val zones = store.load()
                    contentResolver.openOutputStream(uri)!!.bufferedWriter().use { it.write(ZoneCsv.write(zones)) }
                    Toast.makeText(this, "Backup created: ${zones.size} zones.", Toast.LENGTH_LONG).show()
                }
            }
        } catch (e: Exception) {
            Toast.makeText(this, "Failed: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    private fun message(text: String) {
        AlertDialog.Builder(this).setMessage(text).setPositiveButton("OK", null).show()
    }

    companion object {
        private const val REQ_IMPORT = 2
        private const val REQ_EXPORT = 3

        fun open(context: Context) = context.startActivity(Intent(context, ManageZonesActivity::class.java))
    }
}
