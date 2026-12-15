package net.trajectcontrole.engine

import kotlin.test.Test
import kotlin.test.assertEquals

class DisplayTest {
    private val zone = Zone("z", "N9", GeoPoint(51.0, 4.0), GeoPoint(51.01, 4.0), 70.0)

    private fun status(advice: Advice, target: Double, avg: Double = 72.4, remaining: Double = 1830.0) = ZoneStatus(
        zone = zone, elapsedSeconds = 30.0, distanceDrivenMeters = 600.0, distanceRemainingMeters = remaining,
        currentSpeedKmh = 74.6, averageSpeedKmh = avg, deviationKmh = avg - 70, deviationPercent = (avg - 70) / 70 * 100,
        targetSpeedKmh = target, projectedAverageKmh = 73.0, advice = advice,
    )

    @Test
    fun `slow down state`() {
        val d = Display.of(status(Advice.SLOW_DOWN, 66.2))
        assertEquals(WidgetText("70", "limit, 1.8 km left"), d.limit)
        assertEquals("75", d.current.value)
        assertEquals("72", d.average.value)
        assertEquals(WidgetText("▼ 66", "max km/h, slow down"), d.advice)
        assertEquals(WidgetText("+2", "km/h vs limit (+3%)"), d.deviation)
        assertEquals(AdviceIcon.DOWN, d.adviceIcon)
    }

    @Test
    fun `speed up state under the limit`() {
        val d = Display.of(status(Advice.SPEED_UP, 70.0, avg = 61.0, remaining = 420.0))
        assertEquals("▲ 70", d.advice.value)
        assertEquals("−9", d.deviation.value)
        assertEquals("limit, 420 m left", d.limit.caption)
        assertEquals(AdviceIcon.UP, d.adviceIcon)
    }

    @Test
    fun `idle is empty so OsmAnd hides the widgets`() {
        val d = Display.idle()
        for (w in listOf(d.limit, d.current, d.average, d.advice, d.deviation, d.summary)) assertEquals("", w.value)
        assertEquals(AdviceIcon.NONE, d.adviceIcon)
    }

    @Test
    fun `summary packs average, limit, advice and deviation`() {
        val d = Display.of(status(Advice.SLOW_DOWN, 66.2))
        assertEquals(WidgetText("72 / 70", "avg / limit, \u25BC 66 max, +2 km/h"), d.summary)
    }

    @Test
    fun `arrow shows one decimal comma below 1 km per hour`() {
        assertEquals("0,9", Display.deviationLabel(0.94))
        assertEquals("0,3", Display.deviationLabel(-0.3))
        assertEquals("0,0", Display.deviationLabel(0.0))
        assertEquals("1", Display.deviationLabel(0.96))
        assertEquals("1", Display.deviationLabel(1.4))
        assertEquals("6", Display.deviationLabel(-6.2))
        assertEquals("13", Display.deviationLabel(12.6))
    }

    @Test
    fun `colour and direction follow one comparison of average and limit`() {
        // Average above the limit: red arrow down, whatever the current speed.
        val over = Display.of(status(Advice.SLOW_DOWN, 66.2).copy(currentSpeedKmh = 50.0))
        assertEquals(true, over.overLimit)
        assertEquals(WidgetText("2", "km/h over"), over.arrow)
        // Average below the limit: green arrow up, even when driving too fast right now.
        val under = Display.of(status(Advice.SPEED_UP, 70.0, avg = 61.0).copy(currentSpeedKmh = 90.0))
        assertEquals(false, under.overLimit)
        assertEquals("km/h under", under.arrow.caption)
        // 1 km/h over to 0.9 km/h over: still red and down, only the number changes.
        val nearlyOk = Display.of(status(Advice.SLOW_DOWN, 69.0, avg = 70.9))
        assertEquals(true, nearlyOk.overLimit)
        assertEquals("0,9", nearlyOk.arrow.value)
        assertEquals(null, Display.idle().overLimit)
    }
}
