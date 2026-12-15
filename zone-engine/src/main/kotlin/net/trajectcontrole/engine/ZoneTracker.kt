package net.trajectcontrole.engine

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Follows GPS fixes and reports when the driver enters, drives through and leaves a zone.
 *
 * A zone starts when the track crosses the line through the start camera, square to the
 * start-end direction, heading towards the end camera (or the other way round for a
 * [Zone.bidirectional] zone). It completes when the track crosses the
 * matching line through the end camera. Crossing times are interpolated between fixes, so 1 Hz
 * GPS at motorway speed is enough. Driving the other way only triggers bidirectional zones.
 *
 * Not thread-safe: feed fixes from one thread.
 */
class ZoneTracker(
    zones: List<Zone>,
    private val config: TrackerConfig = TrackerConfig(),
) {
    private class Prepared(val zone: Zone, val frame: ZoneFrame)

    private class Active(
        val prepared: Prepared,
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
        if (prepared.none { it.zone == current.prepared.zone }) active = null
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
        var justCompleted: Zone? = null
        if (current != null) {
            val exit = advance(current, previous, fix, events)
            if (exit != null) {
                active = null
                if (exit.reason == ExitReason.COMPLETED) justCompleted = exit.zone
            }
        }
        if (active == null) {
            // Back-to-back zones: the end camera of one can be the start camera of the next.
            tryStart(previous, fix, exclude = justCompleted, events)
        }
        return events
    }

    private fun advance(a: Active, previous: Fix, fix: Fix, events: MutableList<ZoneEvent>): ZoneEvent.Exited? {
        val zone = a.prepared.zone
        val frame = a.prepared.frame
        val alongPrev = frame.along(previous.point)
        val alongNow = frame.along(fix.point)

        // End camera crossed between the two fixes?
        if (alongPrev < frame.chordLength && alongNow >= frame.chordLength) {
            val f = (frame.chordLength - alongPrev) / (alongNow - alongPrev)
            val crossing = Geo.interpolate(previous.point, fix.point, f)
            if (abs(frame.across(crossing)) <= config.gateHalfWidthMeters) {
                val crossingMillis = previous.timeMillis + f * (fix.timeMillis - previous.timeMillis)
                a.distanceDriven += Geo.distance(a.lastPoint, crossing)
                val elapsed = (crossingMillis - a.startMillis) / 1000.0
                val length = zone.lengthMeters ?: a.distanceDriven
                val exit = ZoneEvent.Exited(zone, ExitReason.COMPLETED, elapsed, kmh(length / elapsed))
                events += exit
                return exit
            }
        }

        a.distanceDriven += Geo.distance(a.lastPoint, fix.point)
        a.lastPoint = fix.point
        val elapsed = (fix.timeMillis - a.startMillis) / 1000.0

        val corridor = max(config.minCorridorHalfWidthMeters, config.corridorFraction * frame.chordLength)
        val allowedSeconds = (zone.lengthMeters ?: frame.chordLength) / mps(zone.maxSpeedKmh)
        val reason = when {
            abs(frame.across(fix.point)) > corridor -> ExitReason.LEFT_ZONE
            alongNow < -config.gateHalfWidthMeters -> ExitReason.TURNED_BACK
            alongNow > frame.chordLength + corridor -> ExitReason.LEFT_ZONE
            elapsed > allowedSeconds * config.timeoutFactor + config.timeoutExtraSeconds -> ExitReason.TIMED_OUT
            else -> null
        }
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
            val alongPrev = p.frame.along(previous.point)
            val alongNow = p.frame.along(fix.point)
            if (!(alongPrev < 0.0 && alongNow >= 0.0)) continue
            val f = -alongPrev / (alongNow - alongPrev)
            val crossing = Geo.interpolate(previous.point, fix.point, f)
            if (abs(p.frame.across(crossing)) > config.gateHalfWidthMeters) continue

            val startMillis = previous.timeMillis + f * (fix.timeMillis - previous.timeMillis)
            val a = Active(p, startMillis, Geo.distance(crossing, fix.point), fix.point)
            active = a
            events += ZoneEvent.Entered(p.zone, startMillis.toLong())
            val elapsed = (fix.timeMillis - startMillis) / 1000.0
            events += ZoneEvent.Update(status(a, fix, previous, elapsed))
            return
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
        val remaining = zone.lengthMeters?.let { max(it - driven, 0.0) } ?: Geo.distance(fix.point, zone.end)
        val averageKmh = if (elapsedSeconds >= 1.0) kmh(driven / elapsedSeconds) else currentKmh

        // The legal minimum time for the whole section is driving it at exactly the limit.
        // Whatever of that minimum is still left must be spent on the remaining distance.
        val minimumSeconds = (driven + remaining) / mps(limitKmh)
        val minimumSecondsLeft = minimumSeconds - elapsedSeconds
        val rawTarget = when {
            remaining <= 0.0 -> limitKmh
            // Already slower than the minimum time: the average cannot end above the limit.
            minimumSecondsLeft <= 0.0 -> Double.POSITIVE_INFINITY
            else -> kmh(remaining / minimumSecondsLeft)
        }
        val targetKmh = if (config.capTargetAtLimit) min(rawTarget, limitKmh) else rawTarget

        val projectedKmh = if (currentKmh > 0.5 && remaining > 0.0) {
            kmh((driven + remaining) / (elapsedSeconds + remaining / mps(currentKmh)))
        } else {
            averageKmh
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
        fun prepare(zones: List<Zone>) = zones
            .flatMap { if (it.bidirectional) listOf(it, it.reversed()) else listOf(it) }
            .map { Prepared(it, ZoneFrame(it.start, it.end)) }
        fun kmh(mps: Double) = mps * 3.6
        fun mps(kmh: Double) = kmh / 3.6
        fun average(meters: Double, seconds: Double) = if (seconds > 0) kmh(meters / seconds) else 0.0
    }
}
