package net.trajectcontrole.engine

import kotlin.test.Test
import kotlin.test.assertEquals

class DisplayTest {
    private val zone = Zone("z", "N9", GeoPoint(51.0, 4.0), GeoPoint(51.01, 4.0), 70.0)

    private fun status(avg: Double) = ZoneStatus(
        zone = zone, elapsedSeconds = 30.0, distanceDrivenMeters = 600.0, averageSpeedKmh = avg, deviationKmh = avg - 70,
    )

    @Test
    fun `average and limit are whole numbers`() {
        val d = Display.of(status(72.4))
        assertEquals("70", d.limit)
        assertEquals("72", d.average)
    }

    @Test
    fun `idle is empty so OsmAnd hides the widget`() {
        assertEquals(WidgetText("", ""), Display.idle().arrow)
        assertEquals(null, Display.idle().overLimit)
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
        // Average above the limit: red arrow down.
        val over = Display.of(status(72.4))
        assertEquals(true, over.overLimit)
        assertEquals(WidgetText("2", "km/h over"), over.arrow)
        // Average below the limit: green arrow up.
        val under = Display.of(status(61.0))
        assertEquals(false, under.overLimit)
        assertEquals("km/h under", under.arrow.caption)
        // 1 km/h over to 0.9 km/h over: still red and down, only the number changes.
        val nearlyOk = Display.of(status(70.9))
        assertEquals(true, nearlyOk.overLimit)
        assertEquals("0,9", nearlyOk.arrow.value)
    }
}
