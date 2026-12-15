package net.trajectcontrole.engine

import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** A WGS84 position in decimal degrees. */
data class GeoPoint(val lat: Double, val lon: Double) {
    init {
        require(lat in -90.0..90.0) { "latitude out of range: $lat" }
        require(lon in -180.0..180.0) { "longitude out of range: $lon" }
    }
}

internal object Geo {
    private const val EARTH_RADIUS_M = 6_371_008.8

    /** Great-circle distance in metres. */
    fun distance(a: GeoPoint, b: GeoPoint): Double {
        val dLat = Math.toRadians(b.lat - a.lat)
        val dLon = Math.toRadians(b.lon - a.lon)
        val h = sin(dLat / 2) * sin(dLat / 2) +
            cos(Math.toRadians(a.lat)) * cos(Math.toRadians(b.lat)) * sin(dLon / 2) * sin(dLon / 2)
        return 2 * EARTH_RADIUS_M * atan2(sqrt(h), sqrt(1 - h))
    }

    /** Linear interpolation between two points; fine for the short distances between GPS fixes. */
    fun interpolate(a: GeoPoint, b: GeoPoint, fraction: Double) =
        GeoPoint(a.lat + (b.lat - a.lat) * fraction, a.lon + (b.lon - a.lon) * fraction)
}

/**
 * A flat x/y frame (metres) centred on a zone's start point, with the x axis pointing at the
 * end point. `x` is progress along the zone's chord, `y` is the sideways offset from it.
 * Equirectangular projection: accurate to well under 0.1% over a few tens of kilometres.
 */
internal class ZoneFrame(private val start: GeoPoint, end: GeoPoint) {
    private val cosLat = cos(Math.toRadians(start.lat))
    private val ux: Double
    private val uy: Double

    /** Straight-line length from start to end, metres. */
    val chordLength: Double

    init {
        val (ex, ey) = rawXY(end)
        chordLength = sqrt(ex * ex + ey * ey)
        require(chordLength > 1.0) { "zone start and end are the same point" }
        ux = ex / chordLength
        uy = ey / chordLength
    }

    private fun rawXY(p: GeoPoint): Pair<Double, Double> {
        val x = Math.toRadians(p.lon - start.lon) * cosLat * 6_371_008.8
        val y = Math.toRadians(p.lat - start.lat) * 6_371_008.8
        return x to y
    }

    /** Progress along the chord, metres; 0 at the start point, [chordLength] at the end point. */
    fun along(p: GeoPoint): Double {
        val (x, y) = rawXY(p)
        return x * ux + y * uy
    }

    /** Signed sideways distance from the chord, metres. */
    fun across(p: GeoPoint): Double {
        val (x, y) = rawXY(p)
        return -x * uy + y * ux
    }
}
