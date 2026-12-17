import Foundation

/// One trajectcontrole: either a **section** between a start and an end camera, or an **area**
/// (for example a village centre) with three or more cameras on its edge, where the average counts
/// from whichever camera you enter by to whichever other camera you leave by.
/// Same rules as `Zone` in the Kotlin engine.
public struct Zone: Equatable, Hashable, Identifiable, Sendable {
    public static let reverseSuffix = "~reverse"

    public let id: String
    public let name: String
    public let start: GeoPoint
    public let end: GeoPoint
    public let maxSpeedKmh: Double
    /// Official section length along the road, if known.
    public let lengthMeters: Double?
    public let enabled: Bool
    /// Also enforced the other way, from end to start.
    public let bidirectional: Bool
    /// Cameras 3 and up. Any extra camera makes this an area zone.
    public let extraCameras: [GeoPoint]

    public init(
        id: String, name: String, start: GeoPoint, end: GeoPoint, maxSpeedKmh: Double,
        lengthMeters: Double? = nil, enabled: Bool = true, bidirectional: Bool = false,
        extraCameras: [GeoPoint] = []
    ) throws {
        guard maxSpeedKmh > 0 else { throw ZoneError("maxSpeedKmh must be positive") }
        if let l = lengthMeters, !(l > 0) { throw ZoneError("lengthMeters must be positive") }
        guard Geo.distance(start, end) > 1.0 else { throw ZoneError("start and end camera are the same point") }
        if !extraCameras.isEmpty {
            let all = [start, end] + extraCameras
            let mid = GeoPoint(
                unchecked: all.map(\.lat).reduce(0, +) / Double(all.count),
                all.map(\.lon).reduce(0, +) / Double(all.count)
            )
            guard all.allSatisfy({ Geo.distance($0, mid) > 20.0 }) else {
                throw ZoneError("cameras of a village zone must lie around its edge, not in the middle")
            }
        }
        self.id = id
        self.name = name
        self.start = start
        self.end = end
        self.maxSpeedKmh = maxSpeedKmh
        self.lengthMeters = lengthMeters
        self.enabled = enabled
        self.bidirectional = bidirectional
        self.extraCameras = extraCameras
    }

    /// True for a zone with three or more cameras: enter and leave by any of them.
    public var isArea: Bool { !extraCameras.isEmpty }

    /// All cameras, in order: start (camera 1), end (camera 2), then the extra ones.
    public var cameras: [GeoPoint] { [start, end] + extraCameras }

    /// Id of the zone as the user defined it, also for the reversed direction.
    public var baseId: String { id.hasSuffix(Zone.reverseSuffix) ? String(id.dropLast(Zone.reverseSuffix.count)) : id }

    /// The same zone driven the other way: start and end swapped.
    public func reversed() -> Zone {
        if isArea { return self }
        var z = self
        z.setUnchecked(id: id + Zone.reverseSuffix, start: end, end: start, bidirectional: false)
        return z
    }

    /// A copy with some fields changed. Only fields that can't break the zone's checks.
    public func with(id: String? = nil, name: String? = nil, enabled: Bool? = nil) -> Zone {
        var z = self
        z.setUnchecked(id: id ?? self.id, name: name ?? self.name, enabled: enabled ?? self.enabled)
        return z
    }

    /// A copy with any field changed, checked again.
    public func copy(
        id: String? = nil, name: String? = nil, start: GeoPoint? = nil, end: GeoPoint? = nil,
        maxSpeedKmh: Double? = nil, lengthMeters: Double?? = nil, enabled: Bool? = nil,
        bidirectional: Bool? = nil, extraCameras: [GeoPoint]? = nil
    ) throws -> Zone {
        try Zone(
            id: id ?? self.id, name: name ?? self.name, start: start ?? self.start, end: end ?? self.end,
            maxSpeedKmh: maxSpeedKmh ?? self.maxSpeedKmh, lengthMeters: lengthMeters ?? self.lengthMeters,
            enabled: enabled ?? self.enabled, bidirectional: bidirectional ?? self.bidirectional,
            extraCameras: extraCameras ?? self.extraCameras
        )
    }

    private mutating func setUnchecked(
        id: String, name: String? = nil, start: GeoPoint? = nil, end: GeoPoint? = nil,
        enabled: Bool? = nil, bidirectional: Bool? = nil
    ) {
        self = Zone(
            uncheckedId: id, name: name ?? self.name, start: start ?? self.start, end: end ?? self.end,
            maxSpeedKmh: maxSpeedKmh, lengthMeters: lengthMeters, enabled: enabled ?? self.enabled,
            bidirectional: bidirectional ?? self.bidirectional, extraCameras: extraCameras
        )
    }

    private init(
        uncheckedId id: String, name: String, start: GeoPoint, end: GeoPoint, maxSpeedKmh: Double,
        lengthMeters: Double?, enabled: Bool, bidirectional: Bool, extraCameras: [GeoPoint]
    ) {
        self.id = id
        self.name = name
        self.start = start
        self.end = end
        self.maxSpeedKmh = maxSpeedKmh
        self.lengthMeters = lengthMeters
        self.enabled = enabled
        self.bidirectional = bidirectional
        self.extraCameras = extraCameras
    }
}

/// One GPS fix. `speedMps` is the speed reported by the GPS chip; computed from the previous fix
/// when absent.
public struct Fix: Equatable, Sendable {
    public let timeMillis: Int64
    public let point: GeoPoint
    public let speedMps: Double?

    public init(timeMillis: Int64, point: GeoPoint, speedMps: Double? = nil) {
        self.timeMillis = timeMillis
        self.point = point
        self.speedMps = speedMps
    }
}

public enum Advice: Sendable {
    case speedUp, hold, slowDown
}

/// Live numbers while driving through a zone. Speeds in km/h, distances in metres.
public struct ZoneStatus: Equatable, Sendable {
    public var zone: Zone
    public var elapsedSeconds: Double
    public var distanceDrivenMeters: Double
    /// NaN for an area zone, where the exit camera is unknown.
    public var distanceRemainingMeters: Double
    public var currentSpeedKmh: Double
    public var averageSpeedKmh: Double
    /// Average minus limit; negative means under the limit.
    public var deviationKmh: Double
    public var deviationPercent: Double
    public var targetSpeedKmh: Double
    public var projectedAverageKmh: Double
    public var advice: Advice

    public init(
        zone: Zone, elapsedSeconds: Double, distanceDrivenMeters: Double, distanceRemainingMeters: Double,
        currentSpeedKmh: Double, averageSpeedKmh: Double, deviationKmh: Double, deviationPercent: Double,
        targetSpeedKmh: Double, projectedAverageKmh: Double, advice: Advice
    ) {
        self.zone = zone
        self.elapsedSeconds = elapsedSeconds
        self.distanceDrivenMeters = distanceDrivenMeters
        self.distanceRemainingMeters = distanceRemainingMeters
        self.currentSpeedKmh = currentSpeedKmh
        self.averageSpeedKmh = averageSpeedKmh
        self.deviationKmh = deviationKmh
        self.deviationPercent = deviationPercent
        self.targetSpeedKmh = targetSpeedKmh
        self.projectedAverageKmh = projectedAverageKmh
        self.advice = advice
    }

    // NaN != NaN would make two equal area statuses unequal.
    public static func == (a: ZoneStatus, b: ZoneStatus) -> Bool {
        func same(_ x: Double, _ y: Double) -> Bool { x == y || (x.isNaN && y.isNaN) }
        return a.zone == b.zone && a.elapsedSeconds == b.elapsedSeconds && a.distanceDrivenMeters == b.distanceDrivenMeters &&
            same(a.distanceRemainingMeters, b.distanceRemainingMeters) && a.currentSpeedKmh == b.currentSpeedKmh &&
            a.averageSpeedKmh == b.averageSpeedKmh && a.deviationKmh == b.deviationKmh &&
            a.deviationPercent == b.deviationPercent && a.targetSpeedKmh == b.targetSpeedKmh &&
            a.projectedAverageKmh == b.projectedAverageKmh && a.advice == b.advice
    }
}

public enum ExitReason: Sendable {
    /// Passed the end camera.
    case completed
    /// Moved too far sideways from the zone: took another road.
    case leftZone
    /// Drove back past the start camera.
    case turnedBack
    /// Spent far longer in the zone than driving it at the limit would take.
    case timedOut
}

public struct ZoneExit: Equatable, Sendable {
    public let zone: Zone
    public let reason: ExitReason
    public let elapsedSeconds: Double
    /// For `.completed`, the average the enforcement system would compute.
    public let averageSpeedKmh: Double
}

public enum ZoneEvent: Equatable, Sendable {
    case entered(Zone, timeMillis: Int64)
    case update(ZoneStatus)
    case exited(ZoneExit)
}

/// Tuning values. The defaults suit 1 Hz phone GPS on Belgian roads.
public struct TrackerConfig: Sendable {
    public var gateHalfWidthMeters = 40.0
    public var minCorridorHalfWidthMeters = 300.0
    public var corridorFraction = 0.3
    public var adviceHysteresisKmh = 2.0
    public var capTargetAtLimit = true
    public var timeoutFactor = 4.0
    public var timeoutExtraSeconds = 15 * 60.0

    public init(capTargetAtLimit: Bool = true) {
        self.capTargetAtLimit = capTargetAtLimit
    }
}
