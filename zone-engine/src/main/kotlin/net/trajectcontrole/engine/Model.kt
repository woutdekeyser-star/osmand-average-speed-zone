package net.trajectcontrole.engine

/**
 * One trajectcontrole (average speed section).
 *
 * @property start position of the start camera, on the road.
 * @property end position of the end camera, on the road.
 * @property maxSpeedKmh the limit the average is checked against.
 * @property lengthMeters official section length along the road, if known. Without it the
 *   engine uses the distance driven according to GPS, plus the straight line to the end camera.
 * @property bidirectional the zone is also enforced the other way, from [end] to [start], as when
 *   both carriageways have cameras at the same places.
 */
data class Zone(
    val id: String,
    val name: String,
    val start: GeoPoint,
    val end: GeoPoint,
    val maxSpeedKmh: Double,
    val lengthMeters: Double? = null,
    val enabled: Boolean = true,
    val bidirectional: Boolean = false,
) {
    init {
        require(maxSpeedKmh > 0) { "maxSpeedKmh must be positive" }
        require(lengthMeters == null || lengthMeters > 0) { "lengthMeters must be positive" }
    }

    /** The same zone driven the other way: start and end swapped. */
    fun reversed(): Zone = copy(id = id + REVERSE_SUFFIX, start = end, end = start, bidirectional = false)

    /** Id of the zone as the user defined it, also for the reversed direction. */
    val baseId: String get() = id.removeSuffix(REVERSE_SUFFIX)

    companion object {
        const val REVERSE_SUFFIX = "~reverse"
    }
}

/**
 * One GPS fix.
 *
 * @property speedMps speed reported by the GPS chip, metres per second; computed from the
 *   previous fix when absent.
 */
data class Fix(
    val timeMillis: Long,
    val point: GeoPoint,
    val speedMps: Double? = null,
)

enum class Advice {
    /** Current speed is below the target: there is room to go faster. */
    SPEED_UP,

    /** Current speed is close to the target. */
    HOLD,

    /** Current speed is above the target: slow down to keep the average legal. */
    SLOW_DOWN,
}

/** Live numbers while driving through a zone. Speeds in km/h, distances in metres. */
data class ZoneStatus(
    val zone: Zone,
    val elapsedSeconds: Double,
    val distanceDrivenMeters: Double,
    val distanceRemainingMeters: Double,
    val currentSpeedKmh: Double,
    val averageSpeedKmh: Double,
    /** Average minus limit; negative means under the limit. */
    val deviationKmh: Double,
    /** Deviation as a percentage of the limit. */
    val deviationPercent: Double,
    /**
     * Speed to hold for the rest of the zone so the final average lands on the limit.
     * Never above the limit when [TrackerConfig.capTargetAtLimit] is set (the default).
     * Without the cap it is infinite once the average can no longer end above the limit.
     */
    val targetSpeedKmh: Double,
    /** Final average if the current speed is kept until the end camera. */
    val projectedAverageKmh: Double,
    val advice: Advice,
)

enum class ExitReason {
    /** Passed the end camera. */
    COMPLETED,

    /** Moved too far sideways from the zone: took another road. */
    LEFT_ZONE,

    /** Drove back past the start camera. */
    TURNED_BACK,

    /** Spent far longer in the zone than driving it at the limit would take. */
    TIMED_OUT,
}

sealed interface ZoneEvent {
    data class Entered(val zone: Zone, val timeMillis: Long) : ZoneEvent

    data class Update(val status: ZoneStatus) : ZoneEvent

    /**
     * @property averageSpeedKmh for [ExitReason.COMPLETED], the average the enforcement system
     *   would compute: section length divided by time between the cameras.
     */
    data class Exited(
        val zone: Zone,
        val reason: ExitReason,
        val elapsedSeconds: Double,
        val averageSpeedKmh: Double,
    ) : ZoneEvent
}

/**
 * Tuning values. The defaults suit 1 Hz phone GPS on Belgian roads.
 *
 * @property gateHalfWidthMeters how far beside a camera the crossing may be detected.
 * @property minCorridorHalfWidthMeters sideways distance from the start-end line that ends a zone,
 *   at least this much...
 * @property corridorFraction ...or this fraction of the start-end distance, whichever is larger,
 *   so curved roads on long sections are not cut off.
 * @property adviceHysteresisKmh the HOLD band around the target speed.
 * @property capTargetAtLimit never advise a target above the limit itself.
 * @property timeoutFactor a zone ends after this many times the legal driving time, plus
 *   [timeoutExtraSeconds], to cover traffic jams.
 */
data class TrackerConfig(
    val gateHalfWidthMeters: Double = 40.0,
    val minCorridorHalfWidthMeters: Double = 300.0,
    val corridorFraction: Double = 0.3,
    val adviceHysteresisKmh: Double = 2.0,
    val capTargetAtLimit: Boolean = true,
    val timeoutFactor: Double = 4.0,
    val timeoutExtraSeconds: Double = 15 * 60.0,
)
