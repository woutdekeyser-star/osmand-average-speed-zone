import Foundation
import XCTest
@testable import ZoneEngine

func gp(_ lat: Double, _ lon: Double) -> GeoPoint { try! GeoPoint(lat, lon) }

func zone(
    _ id: String, _ name: String, _ start: GeoPoint, _ end: GeoPoint, _ limit: Double,
    length: Double? = nil, enabled: Bool = true, bidirectional: Bool = false, extra: [GeoPoint] = []
) -> Zone {
    try! Zone(
        id: id, name: name, start: start, end: end, maxSpeedKmh: limit, lengthMeters: length,
        enabled: enabled, bidirectional: bidirectional, extraCameras: extra
    )
}

/// Positions in metres east (x) and north (y) of a point near Ghent.
let origin = gp(51.0, 4.0)

func at(_ x: Double, _ y: Double = 0.0) -> GeoPoint {
    gp(origin.lat + y / 111_195.0, origin.lon + x / (111_195.0 * cos(origin.lat * .pi / 180)))
}

extension Array where Element == ZoneEvent {
    var updates: [ZoneStatus] { compactMap { if case .update(let s) = $0 { return s } else { return nil } } }
    var exits: [ZoneExit] { compactMap { if case .exited(let e) = $0 { return e } else { return nil } } }
    var entered: [Zone] { compactMap { if case .entered(let z, _) = $0 { return z } else { return nil } } }
}

func feed(_ tracker: ZoneTracker, _ fixes: [Fix]) -> [ZoneEvent] { fixes.flatMap { tracker.onFix($0) } }
