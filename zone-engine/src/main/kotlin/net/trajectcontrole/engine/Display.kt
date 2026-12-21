package net.trajectcontrole.engine

import kotlin.math.abs
import kotlin.math.roundToInt

/** What the OsmAnd widget shows: a big value and a small line under it. */
data class WidgetText(val value: String, val caption: String)

/** What the app shows at one moment: the arrow, and the numbers for the notification. */
data class DisplayState(
    /** The zone's limit and the average so far, whole km/h. Empty outside a zone. */
    val limit: String = "",
    val average: String = "",
    /**
     * The arrow, in the OsmAnd widget and the pop-up alike. True when the measured zone average is
     * above the limit (red arrow pointing down), false when at or below it (green arrow pointing
     * up), null outside a zone. Colour and direction both follow this one comparison.
     */
    val overLimit: Boolean? = null,
    /** How far the zone average is from the limit, without sign: "0,4" below 1 km/h, else "6". */
    val deviationLabel: String = "",
    /** The OsmAnd widget: the deviation, with "km/h over" or "km/h under" under it. */
    val arrow: WidgetText = WidgetText("", ""),
)

/**
 * Turns engine output into display texts. Kept free of Android so it is unit-tested with the engine.
 */
object Display {
    const val ARROW_UP = "▲"
    const val ARROW_DOWN = "▼"

    /** Shown when not inside a zone: empty texts, which makes OsmAnd hide the widget. */
    fun idle() = DisplayState()

    fun of(s: ZoneStatus): DisplayState {
        val over = s.deviationKmh > 0.0
        val label = deviationLabel(s.deviationKmh)
        return DisplayState(
            limit = s.zone.maxSpeedKmh.roundToInt().toString(),
            average = s.averageSpeedKmh.roundToInt().toString(),
            overLimit = over,
            deviationLabel = label,
            arrow = WidgetText(label, if (over) "km/h over" else "km/h under"),
        )
    }

    /**
     * The number in the arrow: the distance between zone average and limit in km/h, with one
     * decimal (decimal comma) below 1 km/h and whole numbers from 1 km/h up.
     */
    fun deviationLabel(deviationKmh: Double): String {
        val a = abs(deviationKmh)
        val oneDecimal = "%.1f".format(java.util.Locale.ROOT, a)
        // Below 1 by the shown decimal: 0.96 would print as "1,0", so it gets the whole number "1".
        return if (oneDecimal.toDouble() < 1.0) oneDecimal.replace('.', ',') else a.roundToInt().toString()
    }

    /** Summary after leaving a zone, shown until the next fix outside any zone clears it. */
    fun finished(exit: ZoneEvent.Exited): String {
        val avg = exit.averageSpeedKmh.roundToInt()
        val limit = exit.zone.maxSpeedKmh.roundToInt()
        return when (exit.reason) {
            ExitReason.COMPLETED -> "${exit.zone.name}: average $avg km/h (limit $limit)"
            else -> "${exit.zone.name}: left the zone"
        }
    }
}
