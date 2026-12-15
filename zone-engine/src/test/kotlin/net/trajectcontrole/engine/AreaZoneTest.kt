package net.trajectcontrole.engine

import kotlin.math.cos
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** A village centre with cameras on the four roads in, 500 m from the middle. */
class AreaZoneTest {
    private val origin = GeoPoint(51.0, 4.0)

    private fun at(x: Double, y: Double) = GeoPoint(
        origin.lat + y / 111_195.0,
        origin.lon + x / (111_195.0 * cos(Math.toRadians(origin.lat))),
    )

    private val village = Zone(
        "v", "Village", start = at(-500.0, 0.0), end = at(500.0, 0.0), maxSpeedKmh = 30.0,
        extraCameras = listOf(at(0.0, 500.0), at(0.0, -500.0)),
    )

    /** Straight drive through the given points at a constant speed, one fix per second. */
    private fun drive(vararg pts: Pair<Double, Double>, kmh: Double, t0: Long = 0L): List<Fix> {
        val v = kmh / 3.6
        val fixes = mutableListOf<Fix>()
        var t = t0
        for (i in 1 until pts.size) {
            val (x0, y0) = pts[i - 1]
            val (x1, y1) = pts[i]
            val d = Math.hypot(x1 - x0, y1 - y0)
            var s = 0.0
            while (s < d) {
                fixes += Fix(t, at(x0 + (x1 - x0) * s / d, y0 + (y1 - y0) * s / d), v)
                s += v
                t += 1000
            }
        }
        fixes += Fix(t, at(pts.last().first, pts.last().second), v)
        return fixes
    }

    private fun run(fixes: List<Fix>, zones: List<Zone> = listOf(village)): List<ZoneEvent> {
        val tracker = ZoneTracker(zones)
        return fixes.flatMap { tracker.onFix(it) }
    }

    @Test
    fun `west in, north out completes with the average over the driven route`() {
        val events = run(drive(-800.0 to 0.0, 0.0 to 0.0, 0.0 to 800.0, kmh = 36.0))
        assertEquals(1, events.filterIsInstance<ZoneEvent.Entered>().size)
        val exit = events.filterIsInstance<ZoneEvent.Exited>().single()
        assertEquals(ExitReason.COMPLETED, exit.reason)
        assertEquals(36.0, exit.averageSpeedKmh, 0.5)
        val mid = events.filterIsInstance<ZoneEvent.Update>().map { it.status }[40]
        assertTrue(mid.distanceRemainingMeters.isNaN())
        assertEquals(6.0, mid.deviationKmh, 0.5)
        assertEquals(Advice.SLOW_DOWN, mid.advice)
    }

    @Test
    fun `straight through east to west also counts`() {
        val exit = run(drive(800.0 to 0.0, -800.0 to 0.0, kmh = 25.0)).filterIsInstance<ZoneEvent.Exited>().single()
        assertEquals(ExitReason.COMPLETED, exit.reason)
        assertEquals(25.0, exit.averageSpeedKmh, 0.5)
    }

    @Test
    fun `leaving by the camera you came in through gives no result`() {
        val exit = run(drive(-800.0 to 0.0, -200.0 to 0.0, -800.0 to 0.0, kmh = 30.0))
            .filterIsInstance<ZoneEvent.Exited>().single()
        assertEquals(ExitReason.LEFT_ZONE, exit.reason)
    }

    @Test
    fun `a road passing outside the cameras does not start the zone`() {
        val events = run(drive(-1500.0 to 700.0, 1500.0 to 700.0, kmh = 50.0))
        assertTrue(events.isEmpty(), "got $events")
    }

    @Test
    fun `simulated drive through a village zone completes`() {
        val tracker = ZoneTracker(listOf(village))
        val events = DriveSimulator.drive(village, 0L, entryCamera = 2, exitCamera = 3).flatMap { tracker.onFix(it.fix) }
        assertEquals(ExitReason.COMPLETED, events.filterIsInstance<ZoneEvent.Exited>().single().reason)
    }

    @Test
    fun `cameras in the middle are rejected`() {
        assertFailsWith<IllegalArgumentException> {
            village.copy(extraCameras = listOf(at(0.0, 0.0)))
        }
    }

    @Test
    fun `csv keeps the extra cameras`() {
        val back = ZoneCsv.parse(ZoneCsv.write(listOf(village)))
        assertEquals(emptyList(), back.errors)
        assertEquals(village, back.zones.single())
        val semi = ZoneCsv.parse("V;51,0;3,99;51,0;4,01;30;;true;v;false;51,005 4,0|50,995 4,0").zones.single()
        assertEquals(4, semi.cameras.size)
    }
}
