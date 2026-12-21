package net.trajectcontrole.app

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import java.text.DateFormat
import java.util.Date
import net.trajectcontrole.engine.BuiltinZones
import net.trajectcontrole.engine.Repository

/**
 * The About screen: app version, the zone list and its nightly download, the OsmAnd connection,
 * and where the zones come from.
 */
class AboutActivity : Activity() {
    private lateinit var store: ZoneStore
    private lateinit var zonesText: TextView
    private lateinit var osmandText: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = "About"
        store = ZoneStore(this)
        setContentView(buildLayout())
    }

    private val ticker = object : Runnable {
        override fun run() {
            zonesText.text = zonesInfo()
            osmandText.text = osmandInfo()
            zonesText.postDelayed(this, 2000)
        }
    }

    override fun onResume() {
        super.onResume()
        ticker.run()
    }

    override fun onPause() {
        zonesText.removeCallbacks(ticker)
        super.onPause()
    }

    private fun buildLayout(): View {
        val pad = (16 * resources.displayMetrics.density).toInt()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }
        fun heading(label: String) = root.addView(TextView(this).apply {
            text = label
            textSize = 18f
            setPadding(0, pad, 0, pad / 4)
        })
        fun body(content: String) = TextView(this).apply { text = content }.also { root.addView(it) }

        root.addView(TextView(this).apply {
            text = getString(R.string.app_name)
            textSize = 22f
        })
        body(versionInfo()).setTextIsSelectable(true)
        body("Shows in OsmAnd how far your average speed is above or below the limit while you drive through an average speed zone.")
            .setPadding(0, pad / 2, 0, 0)

        heading("Zones")
        zonesText = body("")
        root.addView(Switch(this).apply {
            text = "Download the built-in zones every night"
            isChecked = store.nightlyUpdate
            setPadding(0, pad / 2, 0, pad / 4)
            setOnCheckedChangeListener { _, on ->
                store.nightlyUpdate = on
                BuiltinUpdateJob.plan(this@AboutActivity)
            }
        })
        body("Keeps the list up to date by itself. Zones you added, changed or deleted stay as they are. When this is off, use Manage zones, Built-in.")

        heading("OsmAnd")
        osmandText = body("")

        heading("Good to know")
        body(
            "Limits and cameras change: the road signs always decide. Zones marked \"estimate\" are not confirmed yet.\n\n" +
                "Zone data and map: © OpenStreetMap contributors (ODbL), with the zone list of the Agentschap Wegen en Verkeer.",
        )
        root.addView(Button(this).apply {
            text = "Open the project on GitHub"
            setOnClickListener {
                try {
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(Repository.URL)))
                } catch (e: ActivityNotFoundException) {
                    Toast.makeText(this@AboutActivity, "No browser found.", Toast.LENGTH_LONG).show()
                }
            }
        })
        return ScrollView(this).apply { addView(root) }
    }

    private fun versionInfo(): String {
        val info = packageManager.getPackageInfo(packageName, 0)
        val date = DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(info.lastUpdateTime))
        return "Version ${info.versionName}\nInstalled or updated on $date"
    }

    private fun zonesInfo(): String {
        val zones = store.load()
        val builtin = zones.count { BuiltinZones.isBuiltin(it.id) }
        return "$builtin built-in zones, ${zones.size - builtin} of your own\n${store.lastDownloadText()}"
    }

    private fun osmandInfo(): String {
        val pkg = OsmAndBridge(this, IconFactory(this)).osmandPackage ?: return "OsmAnd is not installed."
        val version = packageManager.getPackageInfo(pkg, 0).versionName
        val connection = if (TrackingService.isRunning) OsmAndBridge.connectionInfo ?: "Not connected" else "Not monitoring, so not connected"
        return "Version $version ($pkg)\n$connection"
    }

    companion object {
        fun open(context: Context) = context.startActivity(Intent(context, AboutActivity::class.java))
    }
}
