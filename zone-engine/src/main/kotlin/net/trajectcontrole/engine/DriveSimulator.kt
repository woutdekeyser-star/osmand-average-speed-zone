package net.trajectcontrole.engine

import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max

/**
 * A made-up drive through one zone, for trying the app without leaving the house: it starts
 * [leadInMeters] before the start camera and ends [leadOutMeters] after the end camera, along the
 * straight line between them. It drives 15% over the limit for the first [fastFraction] of the
 * zone, then 15% under, so every advice state shows up.
 */
object DriveSimulator {
    class SimFix(val fix: Fix, val bearingDegrees: Double)

    fun drive(
        zone: Zone,
        startMillis: Long,
        intervalMillis: Long = 1000,
        leadInMeters: Double = 400.0,
        leadOutMeters: Double = 300.0,
        fastFraction: Double = 0.45,
    ): List<SimFix> {
        val length = Geo.distance(zone.start, zone.end)
        val fast = zone.maxSpeedKmh * 1.15 / 3.6
        val slow = zone.maxSpeedKmh * 0.85 / 3.6
        val lead = max(40.0 / 3.6, fast) // approach at the fast speed
        val cosLat = cos(Math.toRadians(zone.start.lat))
        val dLat = zone.end.lat - zone.start.lat
        val dLon = zone.end.lon - zone.start.lon
        val bearing = (Math.toDegrees(atan2(dLon * cosLat, dLat)) + 360) % 360

        fun pointAt(meters: Double): GeoPoint {
            val f = meters / length
            return GeoPoint(zone.start.lat + dLat * f, zone.start.lon + dLon * f)
        }

        fun speedAt(meters: Double) = when {
            meters < 0 -> lead
            meters < length * fastFraction -> fast
            else -> slow
        }

        val out = mutableListOf<SimFix>()
        var pos = -leadInMeters
        var t = startMillis
        while (pos <= length + leadOutMeters) {
            val v = speedAt(pos)
            out += SimFix(Fix(t, pointAt(pos), v), bearing)
            pos += v * intervalMillis / 1000.0
            t += intervalMillis
        }
        return out
    }
}
