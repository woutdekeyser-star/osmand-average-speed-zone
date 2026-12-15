package net.trajectcontrole.engine

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Follows GPS fixes and reports when the driver enters, drives through and leaves a zone.
 *
 * Every camera is a gate: a short line through the camera, square to the direction of travel it
 * measures. Crossing times are interpolated between fixes, so 1 Hz GPS at motorway speed is enough.
 *
 * - A **section** zone (two cameras) starts when the track crosses the start camera heading towards
 *   the end camera, and completes at the end camera. Driving the other way only counts for a
 *   [Zone.bidirectional] zone.
 * - An **area** zone (three or more cameras, [Zone.isArea]) starts when the track passes any camera
 *   heading into the area (towards the middle of the cameras) and completes when it passes a
 *   different camera heading out. Leaving by the camera you came in through ends it without a result.
 *
 * Not thread-safe: feed fixes from one thread.
 */
class ZoneTracker(
    zones: List<Zone>,
    private val config: TrackerConfig = TrackerConfig(),
) {
    /** A camera gate. Crossing it means `along` goes from negative to zero or positive. */
    private class Gate(val camera: Int, val frame: ZoneFrame)

    private class Prepared(
        val zone: Zone,
        val entries: List<Gate>,
        val exits: List<Gate>,
        /** Section zones only: frame from start to end camera. */
        val line: ZoneFrame?,
        /** Middle of the cameras, and the largest camera distance from it. */
        val center: GeoPoint,
        val radius: Double,
        /** Typical distance through the zone, for the timeout. */
        val nominalLength: Double,
    )

    private class Active(
        val prepared: Prepared,
        val entryCamera: Int,
        val startMillis: Double,
        var distanceDriven: Double,
        var lastPoint: GeoPoint,
    )

    private var prepared: List<Prepared> = prepare(zones)
    private var lastFix: Fix? = null
    private var active: Active? = null

    /** The zone currently being driven, if any. */
    val activeZone: Zone? get() = active?.prepared?.zone

    /** Replaces the zone list. A zone in progress keeps being tracked if it is still in the list. */
    fun setZones(zones: List<Zone>) {
        prepared = prepare(zones)
        val current = active ?: return
        val same = prepared.firstOrNull { it.zone == current.prepared.zone }
        active = same?.let { Active(it, current.entryCamera, current.startMillis, current.distanceDriven, current.lastPoint) }
    }

    /** Forgets the previous fix and any zone in progress, e.g. after a long GPS outage. */
    fun reset() {
        lastFix = null
        active = null
    }

    /** Feeds one fix; returns what happened, in order. Fixes must arrive in time order. */
    fun onFix(fix: Fix): List<ZoneEvent> {
        val previous = lastFix
        lastFix = fix
        if (previous == null || fix.timeMillis <= previous.timeMillis) return emptyList()

        val events = mutableListOf<ZoneEvent>()
        val current = active
        var justEnded: Zone? = null
        if (current != null) {
            val exit = advance(current, previous, fix, events)
            if (exit != null) {
                active = null
                justEnded = exit.zone
            }
        }
        if (active == null) {
            // Back-to-back zones: the end camera of one can be the start camera of the next.
            tryStart(previous, fix, exclude = justEnded, events)
        }
        return events
    }

    /** Fraction between the two fixes where the gate is crossed, or null when it is not. */
    private fun crossing(gate: Gate, previous: Fix, fix: Fix): Double? {
        val a0 = gate.frame.along(previous.point)
        val a1 = gate.frame.along(fix.point)
        if (!(a0 < 0.0 && a1 >= 0.0)) return null
        val f = -a0 / (a1 - a0)
        val at = Geo.interpolate(previous.point, fix.point, f)
        return if (abs(gate.frame.across(at)) <= config.gateHalfWidthMeters) f else null
    }

    private fun advance(a: Active, previous: Fix, fix: Fix, events: MutableList<ZoneEvent>): ZoneEvent.Exited? {
        val p = a.prepared
        val zone = p.zone

        for (gate in p.exits) {
            val f = crossing(gate, previous, fix) ?: continue
            val at = Geo.interpolate(previous.point, fix.point, f)
            val crossingMillis = previous.timeMillis + f * (fix.timeMillis - previous.timeMillis)
            a.distanceDriven += Geo.distance(a.lastPoint, at)
            val elapsed = (crossingMillis - a.startMillis) / 1000.0
            val exit = if (gate.camera == a.entryCamera) {
                ZoneEvent.Exited(zone, ExitReason.LEFT_ZONE, elapsed, average(a.distanceDriven, elapsed))
            } else {
                val length = if (zone.isArea) a.distanceDriven else zone.lengthMeters ?: a.distanceDriven
                ZoneEvent.Exited(zone, ExitReason.COMPLETED, elapsed, kmh(length / elapsed))
            }
            events += exit
            return exit
        }

        a.distanceDriven += Geo.distance(a.lastPoint, fix.point)
        a.lastPoint = fix.point
        val elapsed = (fix.timeMillis - a.startMillis) / 1000.0

        val line = p.line
        val outside = if (line != null) {
            val corridor = max(config.minCorridorHalfWidthMeters, config.corridorFraction * line.chordLength)
            val along = line.along(fix.point)
            when {
                abs(line.across(fix.point)) > corridor -> ExitReason.LEFT_ZONE
                along < -config.gateHalfWidthMeters -> ExitReason.TURNED_BACK
                along > line.chordLength + corridor -> ExitReason.LEFT_ZONE
                else -> null
            }
        } else {
            val margin = max(config.minCorridorHalfWidthMeters, config.corridorFraction * 2 * p.radius)
            if (Geo.distance(fix.point, p.center) > p.radius + margin) ExitReason.LEFT_ZONE else null
        }
        val allowedSeconds = p.nominalLength / mps(zone.maxSpeedKmh)
        val reason = outside
            ?: if (elapsed > allowedSeconds * config.timeoutFactor + config.timeoutExtraSeconds) ExitReason.TIMED_OUT else null
        if (reason != null) {
            val exit = ZoneEvent.Exited(zone, reason, elapsed, average(a.distanceDriven, elapsed))
            events += exit
            return exit
        }

        events += ZoneEvent.Update(status(a, fix, previous, elapsed))
        return null
    }

    private fun tryStart(previous: Fix, fix: Fix, exclude: Zone?, events: MutableList<ZoneEvent>) {
        for (p in prepared) {
            if (!p.zone.enabled || p.zone == exclude) continue
            for (gate in p.entries) {
                val f = crossing(gate, previous, fix) ?: continue
                val at = Geo.interpolate(previous.point, fix.point, f)
                val startMillis = previous.timeMillis + f * (fix.timeMillis - previous.timeMillis)
                val a = Active(p, gate.camera, startMillis, Geo.distance(at, fix.point), fix.point)
                active = a
                events += ZoneEvent.Entered(p.zone, startMillis.toLong())
                val elapsed = (fix.timeMillis - startMillis) / 1000.0
                events += ZoneEvent.Update(status(a, fix, previous, elapsed))
                return
            }
        }
    }

    private fun status(a: Active, fix: Fix, previous: Fix, elapsedSeconds: Double): ZoneStatus {
        val zone = a.prepared.zone
        val limitKmh = zone.maxSpeedKmh
        val currentKmh = kmh(
            fix.speedMps ?: (Geo.distance(previous.point, fix.point) /
                ((fix.timeMillis - previous.timeMillis) / 1000.0)),
        )
        val driven = a.distanceDriven
        val averageKmh = if (elapsedSeconds >= 1.0) kmh(driven / elapsedSeconds) else currentKmh

        // Area zones: the exit camera is unknown, so there is no remaining distance.
        val remaining = when {
            zone.isArea -> Double.NaN
            zone.lengthMeters != null -> max(zone.lengthMeters - driven, 0.0)
            else -> Geo.distance(fix.point, zone.end)
        }

        val targetKmh: Double
        val projectedKmh: Double
        if (remaining.isNaN()) {
            // Without knowing the rest of the route, aim to bring the average back to the limit.
            targetKmh = if (averageKmh > limitKmh) max(0.0, 2 * limitKmh - averageKmh) else limitKmh
            projectedKmh = averageKmh
        } else {
            // The legal minimum time for the whole section is driving it at exactly the limit.
            // Whatever of that minimum is still left must be spent on the remaining distance.
            val minimumSecondsLeft = (driven + remaining) / mps(limitKmh) - elapsedSeconds
            val rawTarget = when {
                remaining <= 0.0 -> limitKmh
                // Already slower than the minimum time: the average cannot end above the limit.
                minimumSecondsLeft <= 0.0 -> Double.POSITIVE_INFINITY
                else -> kmh(remaining / minimumSecondsLeft)
            }
            targetKmh = if (config.capTargetAtLimit) min(rawTarget, limitKmh) else rawTarget
            projectedKmh = if (currentKmh > 0.5 && remaining > 0.0) {
                kmh((driven + remaining) / (elapsedSeconds + remaining / mps(currentKmh)))
            } else {
                averageKmh
            }
        }

        val advice = when {
            currentKmh > targetKmh + config.adviceHysteresisKmh -> Advice.SLOW_DOWN
            currentKmh < targetKmh - config.adviceHysteresisKmh -> Advice.SPEED_UP
            else -> Advice.HOLD
        }

        val deviation = averageKmh - limitKmh
        return ZoneStatus(
            zone = zone,
            elapsedSeconds = elapsedSeconds,
            distanceDrivenMeters = driven,
            distanceRemainingMeters = remaining,
            currentSpeedKmh = currentKmh,
            averageSpeedKmh = averageKmh,
            deviationKmh = deviation,
            deviationPercent = deviation / limitKmh * 100.0,
            targetSpeedKmh = targetKmh,
            projectedAverageKmh = projectedKmh,
            advice = advice,
        )
    }

    private companion object {
        fun prepare(zones: List<Zone>): List<Prepared> = zones
            .flatMap { if (it.bidirectional && !it.isArea) listOf(it, it.reversed()) else listOf(it) }
            .map { if (it.isArea) prepareArea(it) else prepareSection(it) }

        fun prepareSection(z: Zone): Prepared {
            val line = ZoneFrame(z.start, z.end)
            // Exit gate at the end camera, facing on along the start-end direction.
            val beyond = GeoPoint(2 * z.end.lat - z.start.lat, 2 * z.end.lon - z.start.lon)
            return Prepared(
                zone = z,
                entries = listOf(Gate(0, line)),
                exits = listOf(Gate(1, ZoneFrame(z.end, beyond))),
                line = line,
                center = Geo.interpolate(z.start, z.end, 0.5),
                radius = line.chordLength / 2,
                nominalLength = z.lengthMeters ?: line.chordLength,
            )
        }

        fun prepareArea(z: Zone): Prepared {
            val cams = z.cameras
            val center = GeoPoint(cams.sumOf { it.lat } / cams.size, cams.sumOf { it.lon } / cams.size)
            val entries = cams.mapIndexed { i, c -> Gate(i, ZoneFrame(c, center)) }
            // Exit gates face outwards: from the camera, away from the middle.
            val exits = cams.mapIndexed { i, c ->
                Gate(i, ZoneFrame(c, GeoPoint(2 * c.lat - center.lat, 2 * c.lon - center.lon)))
            }
            val radius = cams.maxOf { Geo.distance(it, center) }
            return Prepared(z, entries, exits, null, center, radius, 2 * radius)
        }

        fun kmh(mps: Double) = mps * 3.6
        fun mps(kmh: Double) = kmh / 3.6
        fun average(meters: Double, seconds: Double) = if (seconds > 0) kmh(meters / seconds) else 0.0
    }
}
