package net.trajectcontrole.engine

import kotlin.math.abs
import kotlin.math.roundToInt

/** What one OsmAnd widget shows: a big value and a small line under it. */
data class WidgetText(val value: String, val caption: String)

/** The texts for all widgets, plus which arrow icon to show. */
data class DisplayState(
    val limit: WidgetText,
    val current: WidgetText,
    val average: WidgetText,
    val advice: WidgetText,
    val deviation: WidgetText,
    /** Everything in one widget, for drivers who want to give up only one widget's space. */
    val summary: WidgetText,
    val adviceIcon: AdviceIcon,
    /** For the arrow pop-up: true when the zone average is above the limit, null outside a zone. */
    val overLimit: Boolean? = null,
    /**
     * For the arrow pop-up's colour: true (red) while the current speed is above the limit, false
     * (green) while at or below it, null outside a zone. The arrow's direction and number follow
     * the zone average instead ([overLimit], [deviationLabel]).
     */
    val speedingNow: Boolean? = null,
    /** For the arrow pop-up: how far the average is from the limit, without sign, e.g. "1,4" or "6". */
    val deviationLabel: String = "",
)

enum class AdviceIcon { NONE, UP, HOLD, DOWN }

/**
 * Turns engine output into widget texts. Kept free of Android so it is unit-tested with the engine.
 */
object Display {
    private const val DASH = "—"
    const val ARROW_UP = "▲"
    const val ARROW_DOWN = "▼"
    const val HOLD = "●"

    private val HIDDEN = WidgetText("", "")

    /**
     * Shown when not inside a zone: empty texts, which makes OsmAnd hide the widgets so they
     * take no space on the map.
     */
    fun idle() = DisplayState(HIDDEN, HIDDEN, HIDDEN, HIDDEN, HIDDEN, HIDDEN, AdviceIcon.NONE)

    /** Placeholder before the first GPS fix: lets OsmAnd list the widgets without showing numbers. */
    fun placeholder() = WidgetText(DASH, "")

    fun of(s: ZoneStatus): DisplayState {
        val (arrow, icon) = when (s.advice) {
            Advice.SPEED_UP -> ARROW_UP to AdviceIcon.UP
            Advice.HOLD -> HOLD to AdviceIcon.HOLD
            Advice.SLOW_DOWN -> ARROW_DOWN to AdviceIcon.DOWN
        }
        val target = s.targetSpeedKmh
        val adviceValue = when {
            target.isInfinite() -> arrow
            target <= 0.5 -> "$arrow 0"
            else -> "$arrow ${target.roundToInt()}"
        }
        val adviceCaption = when (s.advice) {
            Advice.SPEED_UP -> "max km/h, can go faster"
            Advice.HOLD -> "max km/h, hold speed"
            Advice.SLOW_DOWN -> "max km/h, slow down"
        }
        return DisplayState(
            limit = WidgetText(
                s.zone.maxSpeedKmh.roundToInt().toString(),
                if (s.distanceRemainingMeters.isNaN()) "limit" else "limit, ${km(s.distanceRemainingMeters)} left",
            ),
            current = WidgetText(s.currentSpeedKmh.roundToInt().toString(), "km/h"),
            average = WidgetText(s.averageSpeedKmh.roundToInt().toString(), "avg km/h"),
            advice = WidgetText(adviceValue, adviceCaption),
            deviation = WidgetText(signed(s.deviationKmh), "km/h vs limit (${signed(s.deviationPercent)}%)"),
            summary = WidgetText(
                "${s.averageSpeedKmh.roundToInt()} / ${s.zone.maxSpeedKmh.roundToInt()}",
                "avg / limit, $adviceValue max, ${signed(s.deviationKmh)} km/h",
            ),
            adviceIcon = icon,
            overLimit = s.deviationKmh > 0.0,
            speedingNow = s.currentSpeedKmh > s.zone.maxSpeedKmh,
            deviationLabel = deviationLabel(s.deviationKmh),
        )
    }

    /**
     * The number inside the arrow pop-up: the distance between average and limit in km/h, with one
     * decimal (decimal comma) below 2 km/h, where it matters most, and whole numbers above.
     */
    fun deviationLabel(deviationKmh: Double): String {
        val a = abs(deviationKmh)
        return if (a < 1.95) "%.1f".format(java.util.Locale.ROOT, a).replace('.', ',') else a.roundToInt().toString()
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

    private fun signed(v: Double): String {
        val r = v.roundToInt()
        return when {
            r > 0 -> "+$r"
            r < 0 -> "−${abs(r)}"
            else -> "0"
        }
    }

    private fun km(m: Double) = if (m >= 1000) "%.1f km".format(java.util.Locale.ROOT, m / 1000) else "${m.roundToInt()} m"
}
