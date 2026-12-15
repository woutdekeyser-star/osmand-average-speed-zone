package net.trajectcontrole.engine

import kotlin.math.cos
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Simulated drives along a straight east-west road near Ghent (latitude 51).
 * Positions are given in metres east (x) and north (y) of a fixed origin.
 */
class ZoneTrackerTest {
    private val origin = GeoPoint(51.0, 4.0)

    private fun at(x: Double, y: Double = 0.0) = GeoPoint(
        origin.lat + y / 111_195.0,
        origin.lon + x / (111_195.0 * cos(Math.toRadians(origin.lat))),
    )

    /** Zone from 500 m to 2500 m east of the origin: a 2 km section at 70 km/h. */
    private val zone = Zone("e40", "E40 test", at(500.0), at(2500.0), maxSpeedKmh = 70.0)

    /**
     * Drives along the x axis from [fromX] to [toX] (either direction), one fix every
     * [intervalS] seconds, at the speed [kmhAt] gives for the current x.
     */
    private fun drive(
        fromX: Double,
        toX: Double,
        intervalS: Double = 1.0,
        y: Double = 0.0,
        startMillis: Long = 1_000_000L,
        kmhAt: (Double) -> Double,
    ): List<Fix> {
        val dir = if (toX >= fromX) 1.0 else -1.0
        val fixes = mutableListOf<Fix>()
        var x = fromX
        var t = 0.0
        while ((toX - x) * dir > 0) {
            val v = kmhAt(x) / 3.6
            fixes += Fix(startMillis + (t * 1000).toLong(), at(x, y), v)
            x += dir * v * intervalS
            t += intervalS
        }
        fixes += Fix(startMillis + (t * 1000).toLong(), at(x, y), kmhAt(x) / 3.6)
        return fixes
    }

    private fun run(tracker: ZoneTracker, fixes: List<Fix>) = fixes.flatMap { tracker.onFix(it) }

    private fun List<ZoneEvent>.updates() = filterIsInstance<ZoneEvent.Update>().map { it.status }

    private fun List<ZoneEvent>.exits() = filterIsInstance<ZoneEvent.Exited>()

    @Test
    fun `steady drive under the limit completes with that average and advises speeding up`() {
        val events = run(ZoneTracker(listOf(zone)), drive(0.0, 3000.0) { 60.0 })

        assertIs<ZoneEvent.Entered>(events.first())
        val exit = events.exits().single()
        assertEquals(ExitReason.COMPLETED, exit.reason)
        assertEquals(60.0, exit.averageSpeedKmh, 0.3)
        assertEquals(2000.0 / (60 / 3.6), exit.elapsedSeconds, 0.2)

        val mid = events.updates()[events.updates().size / 2]
        assertEquals(60.0, mid.averageSpeedKmh, 0.3)
        assertEquals(-10.0, mid.deviationKmh, 0.3)
        assertEquals(Advice.SPEED_UP, mid.advice)
        assertEquals(70.0, mid.targetSpeedKmh, 0.01) // capped at the limit
    }

    @Test
    fun `steady drive over the limit advises slowing down and reports the deviation`() {
        val events = run(ZoneTracker(listOf(zone)), drive(0.0, 3000.0) { 80.0 })

        val mid = events.updates()[events.updates().size / 2]
        assertEquals(Advice.SLOW_DOWN, mid.advice)
        assertEquals(10.0, mid.deviationKmh, 0.3)
        assertEquals(100.0 * 10 / 70, mid.deviationPercent, 0.5)
        assertTrue(mid.targetSpeedKmh < 70.0)
        assertEquals(80.0, events.exits().single().averageSpeedKmh, 0.3)
    }

    @Test
    fun `target speed compensates for a fast first half`() {
        // 90 km/h for the first kilometre of the zone, then 50 km/h.
        val events = run(ZoneTracker(listOf(zone)), drive(0.0, 3000.0) { x -> if (x < 1500) 90.0 else 50.0 })

        // Last update still at 90 km/h, just before the 1000 m mark.
        val halfway = events.updates().last { it.distanceDrivenMeters < 1000.0 }
        // Budget at 70 km/h: 2000 m / 19.44 m/s = 102.9 s. After 1000 m at 90 km/h (40 s),
        // 1000 m remain in 62.9 s: 57.3 km/h.
        assertEquals(57.3, halfway.targetSpeedKmh, 1.0)
        assertEquals(90.0, halfway.averageSpeedKmh, 0.5)
        assertEquals(Advice.SLOW_DOWN, halfway.advice)

        val lateUpdate = events.updates().last()
        assertEquals(Advice.SPEED_UP, lateUpdate.advice) // 50 km/h overcorrects
        assertTrue(events.exits().single().averageSpeedKmh < 70.0)
    }

    @Test
    fun `without the cap the target may exceed the limit after a slow start`() {
        val slowStart = drive(0.0, 3000.0) { x -> if (x < 1500) 40.0 else 70.0 }
        val capped = run(ZoneTracker(listOf(zone)), slowStart).updates()
            .first { it.distanceDrivenMeters > 1000 }
        val uncapped = run(ZoneTracker(listOf(zone), TrackerConfig(capTargetAtLimit = false)), slowStart).updates()
            .first { it.distanceDrivenMeters > 1000 }

        assertEquals(70.0, capped.targetSpeedKmh, 0.01)
        assertTrue(uncapped.targetSpeedKmh > 100.0, "was ${uncapped.targetSpeedKmh}")
    }

    @Test
    fun `projected average equals current speed when driving steadily`() {
        val status = run(ZoneTracker(listOf(zone)), drive(0.0, 3000.0) { 75.0 }).updates()[30]
        assertEquals(75.0, status.projectedAverageKmh, 0.5)
    }

    @Test
    fun `driving the opposite direction never starts the zone`() {
        val events = run(ZoneTracker(listOf(zone)), drive(3000.0, 0.0) { 70.0 })
        assertTrue(events.isEmpty(), "got $events")
    }

    @Test
    fun `a parallel road 100 m away does not start the zone`() {
        val events = run(ZoneTracker(listOf(zone)), drive(0.0, 3000.0, y = 100.0) { 70.0 })
        assertTrue(events.isEmpty(), "got $events")
    }

    @Test
    fun `disabled zones are ignored`() {
        val events = run(ZoneTracker(listOf(zone.copy(enabled = false))), drive(0.0, 3000.0) { 70.0 })
        assertTrue(events.isEmpty())
    }

    @Test
    fun `turning off the road ends the zone as left`() {
        val tracker = ZoneTracker(listOf(zone))
        val east = drive(0.0, 1500.0) { 70.0 }
        val last = east.last()
        val north = (1..60).map { i ->
            Fix(last.timeMillis + i * 1000L, at(1500.0, i * 19.4), 19.4)
        }
        val events = run(tracker, east + north)

        val exit = events.exits().single()
        assertEquals(ExitReason.LEFT_ZONE, exit.reason)
        assertNull(tracker.activeZone)
    }

    @Test
    fun `sparse fixes at motorway speed still catch both cameras`() {
        val fast = zone.copy(maxSpeedKmh = 120.0)
        for (interval in listOf(1.0, 2.0, 5.0)) {
            val exit = run(ZoneTracker(listOf(fast)), drive(0.0, 3000.0, intervalS = interval) { 120.0 })
                .exits().single()
            assertEquals(ExitReason.COMPLETED, exit.reason, "interval $interval s")
            assertEquals(120.0, exit.averageSpeedKmh, 0.5, "interval $interval s")
        }
    }

    @Test
    fun `official section length is used for the final average when known`() {
        val measured = zone.copy(lengthMeters = 2100.0)
        val exit = run(ZoneTracker(listOf(measured)), drive(0.0, 3000.0) { 60.0 }).exits().single()
        assertEquals(2100.0 / exit.elapsedSeconds * 3.6, exit.averageSpeedKmh, 0.001)
    }

    @Test
    fun `back to back zones are both tracked`() {
        val next = Zone("e40b", "E40 next", at(2500.0), at(4500.0), maxSpeedKmh = 90.0)
        val events = run(ZoneTracker(listOf(zone, next)), drive(0.0, 5000.0) { 80.0 })

        assertEquals(listOf("e40", "e40b"), events.filterIsInstance<ZoneEvent.Entered>().map { it.zone.id })
        assertEquals(listOf(ExitReason.COMPLETED, ExitReason.COMPLETED), events.exits().map { it.reason })
    }

    @Test
    fun `a long standstill times the zone out`() {
        val tracker = ZoneTracker(listOf(zone))
        val toMiddle = drive(0.0, 1500.0) { 70.0 }
        val last = toMiddle.last()
        val parked = (1..40).map { i -> Fix(last.timeMillis + i * 60_000L, last.point, 0.0) }
        val exit = run(tracker, toMiddle + parked).exits().single()
        assertEquals(ExitReason.TIMED_OUT, exit.reason)
    }

    @Test
    fun `bidirectional zone counts both ways with start and end swapped`() {
        val both = zone.copy(bidirectional = true)
        val eastbound = run(ZoneTracker(listOf(both)), drive(0.0, 3000.0) { 60.0 })
        val westbound = run(ZoneTracker(listOf(both)), drive(3000.0, 0.0) { 80.0 })

        assertEquals("e40", eastbound.filterIsInstance<ZoneEvent.Entered>().single().zone.id)
        val back = westbound.filterIsInstance<ZoneEvent.Entered>().single().zone
        assertEquals("e40", back.baseId)
        assertEquals(both.end, back.start)
        val exit = westbound.exits().single()
        assertEquals(ExitReason.COMPLETED, exit.reason)
        assertEquals(80.0, exit.averageSpeedKmh, 0.3)
        assertEquals(Advice.SLOW_DOWN, westbound.updates()[westbound.updates().size / 2].advice)
    }

    @Test
    fun `there and back again through a bidirectional zone`() {
        val both = zone.copy(bidirectional = true)
        val out = drive(0.0, 3000.0) { 70.0 }
        val back = drive(3000.0, 0.0, startMillis = out.last().timeMillis + 60_000) { 70.0 }
        val exits = run(ZoneTracker(listOf(both)), out + back).exits()
        assertEquals(listOf(ExitReason.COMPLETED, ExitReason.COMPLETED), exits.map { it.reason })
    }
}
