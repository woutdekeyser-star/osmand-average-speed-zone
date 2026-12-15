package net.trajectcontrole.app

import android.app.Activity
import android.app.AlertDialog
import android.text.InputType
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Toast
import net.trajectcontrole.engine.GeoPoint
import net.trajectcontrole.engine.SharedLocation
import net.trajectcontrole.engine.Zone

/**
 * The zone details dialog: add, edit or delete one zone. Used by the zone list and by the map.
 *
 * @param onChanged runs after a zone was saved or deleted.
 */
class ZoneEditor(
    private val activity: Activity,
    private val store: ZoneStore,
    private val onChanged: () -> Unit,
) {
    /**
     * @param start, end, extra cameras to fill in for a new zone, e.g. points shared from OsmAnd.
     * @param onShowMap when given, an existing zone gets a Show map button that calls it.
     * @param onCreated runs after a new zone was saved.
     */
    fun show(
        existing: Zone?,
        start: GeoPoint? = null,
        end: GeoPoint? = null,
        extra: List<GeoPoint> = emptyList(),
        onShowMap: ((Zone) -> Unit)? = null,
        onCreated: () -> Unit = {},
    ) {
        val pad = (16 * activity.resources.displayMetrics.density).toInt()
        fun field(hint: String, value: String, type: Int = InputType.TYPE_CLASS_TEXT) = EditText(activity).apply {
            this.hint = hint
            setText(value)
            inputType = type
        }
        fun pt(p: GeoPoint?) = p?.let { "${it.lat}, ${it.lon}" } ?: ""
        val decimal = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL

        val name = field("Name, e.g. E40 Aalter", existing?.name ?: "")
        val startField = field("Start camera (camera 1): lat, lon or a link", pt(existing?.start ?: start))
        val endField = field("End camera (camera 2): lat, lon or a link", pt(existing?.end ?: end))
        val extraField = field(
            "Village zone only: more cameras, one lat, lon per line. Then you can enter and leave by any camera.",
            (existing?.extraCameras ?: extra).joinToString("\n") { pt(it) },
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE,
        ).apply { minLines = 2 }
        val limit = field("Limit (km/h)", existing?.maxSpeedKmh?.toInt()?.toString() ?: "", InputType.TYPE_CLASS_NUMBER)
        val length = field("Official length in metres (optional)", existing?.lengthMeters?.toInt()?.toString() ?: "", decimal)
        val enabled = CheckBox(activity).apply {
            text = "Enabled"
            isChecked = existing?.enabled ?: true
        }
        val bothWays = CheckBox(activity).apply {
            text = "Both directions (also counts from end to start)"
            isChecked = existing?.bidirectional ?: false
        }
        val form = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, 0)
            if (existing != null && onShowMap != null) {
                // Opens the map on top of this dialog; Back returns here with any edits still in place.
                addView(Button(activity).apply {
                    text = "Show map"
                    setOnClickListener { onShowMap(existing) }
                })
            }
            listOf(name, startField, endField, extraField, limit, length, bothWays, enabled).forEach { addView(it) }
        }

        val dialog = AlertDialog.Builder(activity)
            .setTitle(if (existing == null) "New zone" else "Edit zone")
            .setView(ScrollView(activity).apply { addView(form) })
            .setPositiveButton("Save", null)
            .setNegativeButton("Cancel", null)
            .apply {
                if (existing != null) {
                    setNeutralButton("Delete") { _, _ ->
                        store.delete(existing.id)
                        onChanged()
                    }
                }
            }
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val s = SharedLocation.parse(startField.text.toString())
                val e = SharedLocation.parse(endField.text.toString())
                val extraLines = extraField.text.lines().filter { it.isNotBlank() }
                val extraPoints = extraLines.map { SharedLocation.parse(it) }
                val kmh = limit.text.toString().toDoubleOrNull()
                val len = length.text.toString().replace(',', '.').toDoubleOrNull()
                val error = when {
                    name.text.isBlank() -> "Give the zone a name."
                    s == null -> "Start: enter latitude, longitude (e.g. 51.0543, 3.7251)."
                    e == null -> "End: enter latitude, longitude (e.g. 51.0612, 3.7480)."
                    extraPoints.any { it == null } ->
                        "More cameras: line ${extraPoints.indexOf(null) + 1} is not a lat, lon pair."
                    kmh == null || kmh <= 0 -> "Enter the speed limit in km/h."
                    else -> null
                }
                if (error != null) {
                    toast(error)
                    return@setOnClickListener
                }
                try {
                    store.upsert(
                        Zone(
                            id = existing?.id ?: store.newId(),
                            name = name.text.toString().trim(),
                            start = s!!,
                            end = e!!,
                            maxSpeedKmh = kmh!!,
                            lengthMeters = len?.takeIf { it > 0 },
                            enabled = enabled.isChecked,
                            bidirectional = bothWays.isChecked,
                            extraCameras = extraPoints.filterNotNull(),
                        ),
                    )
                } catch (ex: IllegalArgumentException) {
                    toast(ex.message ?: "Invalid zone")
                    return@setOnClickListener
                }
                if (existing == null) onCreated()
                dialog.dismiss()
                onChanged()
            }
        }
        dialog.show()
    }

    private fun toast(msg: String) = Toast.makeText(activity, msg, Toast.LENGTH_LONG).show()
}
