import Foundation

/// Follows GPS fixes and reports when the driver enters, drives through and leaves a zone.
/// A line-by-line port of `ZoneTracker` in the Kotlin engine; see there for the full explanation.
///
/// Every camera is a gate: a short line through the camera, square to the direction of travel it
/// measures. Crossing times are interpolated between fixes, so 1 Hz GPS at motorway speed is enough.
/// Not thread-safe: feed fixes from one thread.
public final class ZoneTracker {
    private struct Gate {
        let camera: Int
        let frame: ZoneFrame
    }

    private struct Prepared {
        let zone: Zone
        let entries: [Gate]
        let exits: [Gate]
        /// Section zones only: frame from start to end camera.
        let line: ZoneFrame?
        let center: GeoPoint
        let radius: Double
        /// Typical distance through the zone, for the timeout.
        let nominalLength: Double
    }

    private final class Active {
        let prepared: Prepared
        let entryCamera: Int
        let startMillis: Double
        var distanceDriven: Double
        var lastPoint: GeoPoint

        init(_ prepared: Prepared, _ entryCamera: Int, _ startMillis: Double, _ distanceDriven: Double, _ lastPoint: GeoPoint) {
            self.prepared = prepared
            self.entryCamera = entryCamera
            self.startMillis = startMillis
            self.distanceDriven = distanceDriven
            self.lastPoint = lastPoint
        }
    }

    private let config: TrackerConfig
    private var prepared: [Prepared]
    private var lastFix: Fix?
    private var active: Active?

    public init(_ zones: [Zone], config: TrackerConfig = TrackerConfig()) {
        self.config = config
        prepared = ZoneTracker.prepare(zones)
    }

    /// The zone currently being driven, if any.
    public var activeZone: Zone? { active?.prepared.zone }

    /// Replaces the zone list. A zone in progress keeps being tracked if it is still in the list.
    public func setZones(_ zones: [Zone]) {
        prepared = ZoneTracker.prepare(zones)
        guard let current = active else { return }
        if let same = prepared.first(where: { $0.zone == current.prepared.zone }) {
            active = Active(same, current.entryCamera, current.startMillis, current.distanceDriven, current.lastPoint)
        } else {
            active = nil
        }
    }

    /// Forgets the previous fix and any zone in progress, e.g. after a long GPS outage.
    public func reset() {
        lastFix = nil
        active = nil
    }

    /// Feeds one fix; returns what happened, in order. Fixes must arrive in time order.
    public func onFix(_ fix: Fix) -> [ZoneEvent] {
        let previous = lastFix
        lastFix = fix
        guard let previous, fix.timeMillis > previous.timeMillis else { return [] }

        var events: [ZoneEvent] = []
        var justEnded: Zone?
        if let current = active, let exit = advance(current, previous, fix, &events) {
            active = nil
            justEnded = exit.zone
        }
        if active == nil {
            // Back-to-back zones: the end camera of one can be the start camera of the next.
            tryStart(previous, fix, exclude: justEnded, &events)
        }
        return events
    }

    /// Fraction between the two fixes where the gate is crossed, or nil when it is not.
    private func crossing(_ gate: Gate, _ previous: Fix, _ fix: Fix) -> Double? {
        let a0 = gate.frame.along(previous.point)
        let a1 = gate.frame.along(fix.point)
        guard a0 < 0.0 && a1 >= 0.0 else { return nil }
        let f = -a0 / (a1 - a0)
        let at = Geo.interpolate(previous.point, fix.point, f)
        return abs(gate.frame.across(at)) <= config.gateHalfWidthMeters ? f : nil
    }

    private func advance(_ a: Active, _ previous: Fix, _ fix: Fix, _ events: inout [ZoneEvent]) -> ZoneExit? {
        let p = a.prepared
        let zone = p.zone

        for gate in p.exits {
            guard let f = crossing(gate, previous, fix) else { continue }
            let at = Geo.interpolate(previous.point, fix.point, f)
            let crossingMillis = Double(previous.timeMillis) + f * Double(fix.timeMillis - previous.timeMillis)
            a.distanceDriven += Geo.distance(a.lastPoint, at)
            let elapsed = (crossingMillis - a.startMillis) / 1000.0
            let exit: ZoneExit
            if gate.camera == a.entryCamera {
                exit = ZoneExit(zone: zone, reason: .leftZone, elapsedSeconds: elapsed, averageSpeedKmh: ZoneTracker.average(a.distanceDriven, elapsed))
            } else {
                let length = zone.isArea ? a.distanceDriven : (zone.lengthMeters ?? a.distanceDriven)
                exit = ZoneExit(zone: zone, reason: .completed, elapsedSeconds: elapsed, averageSpeedKmh: ZoneTracker.kmh(length / elapsed))
            }
            events.append(.exited(exit))
            return exit
        }

        a.distanceDriven += Geo.distance(a.lastPoint, fix.point)
        a.lastPoint = fix.point
        let elapsed = (Double(fix.timeMillis) - a.startMillis) / 1000.0

        var outside: ExitReason?
        if let line = p.line {
            let corridor = max(config.minCorridorHalfWidthMeters, config.corridorFraction * line.chordLength)
            let along = line.along(fix.point)
            if abs(line.across(fix.point)) > corridor {
                outside = .leftZone
            } else if along < -config.gateHalfWidthMeters {
                outside = .turnedBack
            } else if along > line.chordLength + corridor {
                outside = .leftZone
            }
        } else {
            let margin = max(config.minCorridorHalfWidthMeters, config.corridorFraction * 2 * p.radius)
            if Geo.distance(fix.point, p.center) > p.radius + margin { outside = .leftZone }
        }
        let allowedSeconds = p.nominalLength / ZoneTracker.mps(zone.maxSpeedKmh)
        let reason = outside
            ?? (elapsed > allowedSeconds * config.timeoutFactor + config.timeoutExtraSeconds ? .timedOut : nil)
        if let reason {
            let exit = ZoneExit(zone: zone, reason: reason, elapsedSeconds: elapsed, averageSpeedKmh: ZoneTracker.average(a.distanceDriven, elapsed))
            events.append(.exited(exit))
            return exit
        }

        events.append(.update(status(a, fix, previous, elapsed)))
        return nil
    }

    private func tryStart(_ previous: Fix, _ fix: Fix, exclude: Zone?, _ events: inout [ZoneEvent]) {
        for p in prepared {
            if !p.zone.enabled || p.zone == exclude { continue }
            for gate in p.entries {
                guard let f = crossing(gate, previous, fix) else { continue }
                let at = Geo.interpolate(previous.point, fix.point, f)
                let startMillis = Double(previous.timeMillis) + f * Double(fix.timeMillis - previous.timeMillis)
                let a = Active(p, gate.camera, startMillis, Geo.distance(at, fix.point), fix.point)
                active = a
                events.append(.entered(p.zone, timeMillis: Int64(startMillis)))
                let elapsed = (Double(fix.timeMillis) - startMillis) / 1000.0
                events.append(.update(status(a, fix, previous, elapsed)))
                return
            }
        }
    }

    private func status(_ a: Active, _ fix: Fix, _ previous: Fix, _ elapsedSeconds: Double) -> ZoneStatus {
        let zone = a.prepared.zone
        let limitKmh = zone.maxSpeedKmh
        let currentKmh = ZoneTracker.kmh(
            fix.speedMps ?? (Geo.distance(previous.point, fix.point) / (Double(fix.timeMillis - previous.timeMillis) / 1000.0))
        )
        let driven = a.distanceDriven
        let averageKmh = elapsedSeconds >= 1.0 ? ZoneTracker.kmh(driven / elapsedSeconds) : currentKmh

        // Area zones: the exit camera is unknown, so there is no remaining distance.
        let remaining: Double
        if zone.isArea {
            remaining = .nan
        } else if let length = zone.lengthMeters {
            remaining = max(length - driven, 0.0)
        } else {
            remaining = Geo.distance(fix.point, zone.end)
        }

        let targetKmh: Double
        let projectedKmh: Double
        if remaining.isNaN {
            // Without knowing the rest of the route, aim to bring the average back to the limit.
            targetKmh = averageKmh > limitKmh ? max(0.0, 2 * limitKmh - averageKmh) : limitKmh
            projectedKmh = averageKmh
        } else {
            // The legal minimum time for the whole section is driving it at exactly the limit.
            let minimumSecondsLeft = (driven + remaining) / ZoneTracker.mps(limitKmh) - elapsedSeconds
            let rawTarget: Double
            if remaining <= 0.0 {
                rawTarget = limitKmh
            } else if minimumSecondsLeft <= 0.0 {
                // Already slower than the minimum time: the average cannot end above the limit.
                rawTarget = .infinity
            } else {
                rawTarget = ZoneTracker.kmh(remaining / minimumSecondsLeft)
            }
            targetKmh = config.capTargetAtLimit ? min(rawTarget, limitKmh) : rawTarget
            if currentKmh > 0.5 && remaining > 0.0 {
                projectedKmh = ZoneTracker.kmh((driven + remaining) / (elapsedSeconds + remaining / ZoneTracker.mps(currentKmh)))
            } else {
                projectedKmh = averageKmh
            }
        }

        let advice: Advice
        if currentKmh > targetKmh + config.adviceHysteresisKmh {
            advice = .slowDown
        } else if currentKmh < targetKmh - config.adviceHysteresisKmh {
            advice = .speedUp
        } else {
            advice = .hold
        }

        let deviation = averageKmh - limitKmh
        return ZoneStatus(
            zone: zone, elapsedSeconds: elapsedSeconds, distanceDrivenMeters: driven,
            distanceRemainingMeters: remaining, currentSpeedKmh: currentKmh, averageSpeedKmh: averageKmh,
            deviationKmh: deviation, deviationPercent: deviation / limitKmh * 100.0,
            targetSpeedKmh: targetKmh, projectedAverageKmh: projectedKmh, advice: advice
        )
    }

    private static func prepare(_ zones: [Zone]) -> [Prepared] {
        zones
            .flatMap { $0.bidirectional && !$0.isArea ? [$0, $0.reversed()] : [$0] }
            .map { $0.isArea ? prepareArea($0) : prepareSection($0) }
    }

    private static func prepareSection(_ z: Zone) -> Prepared {
        let line = ZoneFrame(z.start, z.end)
        // Exit gate at the end camera, facing on along the start-end direction.
        let beyond = GeoPoint(unchecked: 2 * z.end.lat - z.start.lat, 2 * z.end.lon - z.start.lon)
        return Prepared(
            zone: z,
            entries: [Gate(camera: 0, frame: line)],
            exits: [Gate(camera: 1, frame: ZoneFrame(z.end, beyond))],
            line: line,
            center: Geo.interpolate(z.start, z.end, 0.5),
            radius: line.chordLength / 2,
            nominalLength: z.lengthMeters ?? line.chordLength
        )
    }

    private static func prepareArea(_ z: Zone) -> Prepared {
        let cams = z.cameras
        let center = GeoPoint(
            unchecked: cams.map(\.lat).reduce(0, +) / Double(cams.count),
            cams.map(\.lon).reduce(0, +) / Double(cams.count)
        )
        let entries = cams.enumerated().map { Gate(camera: $0.offset, frame: ZoneFrame($0.element, center)) }
        // Exit gates face outwards: from the camera, away from the middle.
        let exits = cams.enumerated().map { i, c in
            Gate(camera: i, frame: ZoneFrame(c, GeoPoint(unchecked: 2 * c.lat - center.lat, 2 * c.lon - center.lon)))
        }
        let radius = cams.map { Geo.distance($0, center) }.max() ?? 0
        return Prepared(zone: z, entries: entries, exits: exits, line: nil, center: center, radius: radius, nominalLength: 2 * radius)
    }

    static func kmh(_ mps: Double) -> Double { mps * 3.6 }
    static func mps(_ kmh: Double) -> Double { kmh / 3.6 }
    static func average(_ meters: Double, _ seconds: Double) -> Double { seconds > 0 ? kmh(meters / seconds) : 0.0 }
}
