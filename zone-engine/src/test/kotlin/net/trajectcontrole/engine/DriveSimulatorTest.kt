package net.trajectcontrole.engine

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DriveSimulatorTest {
    private val zone = Zone("n9", "N9", GeoPoint(51.08, 3.44), GeoPoint(51.09, 3.47), 70.0)

    @Test
    fun `simulated drive goes through the zone and shows every advice`() {
        val tracker = ZoneTracker(listOf(zone))
        val events = DriveSimulator.drive(zone, 0L).flatMap { tracker.onFix(it.fix) }

        assertEquals(1, events.filterIsInstance<ZoneEvent.Entered>().size)
        assertEquals(ExitReason.COMPLETED, events.filterIsInstance<ZoneEvent.Exited>().single().reason)
        val advice = events.filterIsInstance<ZoneEvent.Update>().map { it.status.advice }.toSet()
        assertTrue(Advice.SLOW_DOWN in advice && Advice.SPEED_UP in advice, "got $advice")
    }

    @Test
    fun `reversed zone drives the other way`() {
        val tracker = ZoneTracker(listOf(zone.copy(bidirectional = true)))
        val events = DriveSimulator.drive(zone.reversed(), 0L).flatMap { tracker.onFix(it.fix) }
        val entered = events.filterIsInstance<ZoneEvent.Entered>().single().zone
        assertEquals(zone.end, entered.start)
    }
}
