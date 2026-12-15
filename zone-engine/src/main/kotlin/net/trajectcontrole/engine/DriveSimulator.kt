package net.trajectcontrole.engine

import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max

/**
 * A made-up drive through one zone, for trying the app without leaving the house. It approaches
 * the entry camera from [leadInMeters] outside, drives straight to the exit camera (through the
 * middle of the cameras for an area zone) and carries on for [leadOutMeters]. It drives 15% over
 * the limit for the first [fastFraction] of the zone, then 15% under, so every state shows up.
 */
object DriveSimulator {
    class SimFix(val fix: Fix, val bearingDegrees: Double)

    fun drive(
        zone: Zone,
        startMillis: Long,
        entryCamera: Int = 0,
        exitCamera: Int = 1,
        intervalMillis: Long = 1000,
        leadInMeters: Double = 400.0,
        leadOutMeters: Double = 300.0,
        fastFraction: Double = 0.45,
    ): List<SimFix> {
        val cams = zone.cameras
        val entry = cams[entryCamera]
        val exit = cams[exitCamera]
        val cosLat = cos(Math.toRadians(entry.lat))
        val mPerDegLat = 111_195.0
        fun xy(p: GeoPoint) = Pair((p.lon - entry.lon) * mPerDegLat * cosLat, (p.lat - entry.lat) * mPerDegLat)
        fun geo(x: Double, y: Double) = GeoPoint(entry.lat + y / mPerDegLat, entry.lon + x / (mPerDegLat * cosLat))
        fun extend(from: GeoPoint, through: GeoPoint, meters: Double): GeoPoint {
            val (x0, y0) = xy(from)
            val (x1, y1) = xy(through)
            val d = Math.hypot(x1 - x0, y1 - y0)
            return geo(x1 + (x1 - x0) / d * meters, y1 + (y1 - y0) / d * meters)
        }

        val middle = if (zone.isArea) {
            GeoPoint(cams.sumOf { it.lat } / cams.size, cams.sumOf { it.lon } / cams.size)
        } else {
            null
        }
        val inside = listOfNotNull(entry, middle, exit)
        val before = extend(inside[1], entry, leadInMeters)
        val after = extend(inside[inside.size - 2], exit, leadOutMeters)
        val path = listOf(before) + inside + after

        // Cumulative distance of each path point; the zone runs from path[1] to path[size - 2].
        val cum = DoubleArray(path.size)
        for (i in 1 until path.size) {
            val (ax, ay) = xy(path[i - 1])
            val (bx, by) = xy(path[i])
            cum[i] = cum[i - 1] + Math.hypot(bx - ax, by - ay)
        }
        val zoneStart = cum[1]
        val zoneLength = cum[path.size - 2] - zoneStart

        val fast = zone.maxSpeedKmh * 1.15 / 3.6
        val slow = zone.maxSpeedKmh * 0.85 / 3.6
        val lead = max(40.0 / 3.6, fast)
        fun speedAt(s: Double) = when {
            s < zoneStart -> lead
            s < zoneStart + zoneLength * fastFraction -> fast
            else -> slow
        }

        val out = mutableListOf<SimFix>()
        var s = 0.0
        var t = startMillis
        var seg = 1
        while (s <= cum.last()) {
            while (seg < path.size - 1 && s > cum[seg]) seg++
            val (ax, ay) = xy(path[seg - 1])
            val (bx, by) = xy(path[seg])
            val f = (s - cum[seg - 1]) / (cum[seg] - cum[seg - 1])
            val bearing = (Math.toDegrees(atan2(bx - ax, by - ay)) + 360) % 360
            val v = speedAt(s)
            out += SimFix(Fix(t, geo(ax + (bx - ax) * f, ay + (by - ay) * f), v), bearing)
            s += v * intervalMillis / 1000.0
            t += intervalMillis
        }
        return out
    }
}
