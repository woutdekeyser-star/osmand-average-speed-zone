import Foundation

/// A WGS84 position in decimal degrees.
public struct GeoPoint: Equatable, Hashable, Codable, Sendable {
    public let lat: Double
    public let lon: Double

    /// Fails for coordinates outside -90...90 and -180...180.
    public init(_ lat: Double, _ lon: Double) throws {
        guard (-90.0...90.0).contains(lat) else { throw ZoneError("latitude out of range: \(lat)") }
        guard (-180.0...180.0).contains(lon) else { throw ZoneError("longitude out of range: \(lon)") }
        self.lat = lat
        self.lon = lon
    }

    /// For coordinates known to be valid (computed from valid ones).
    init(unchecked lat: Double, _ lon: Double) {
        self.lat = lat
        self.lon = lon
    }
}

/// What Kotlin's `require` throws: a message for the user.
public struct ZoneError: Error, Equatable, CustomStringConvertible, LocalizedError {
    public let message: String
    public init(_ message: String) { self.message = message }
    public var description: String { message }
    public var errorDescription: String? { message }
}

func radians(_ deg: Double) -> Double { deg * .pi / 180 }

/// Kotlin's roundToInt: halves round up (towards positive infinity).
func kRound(_ v: Double) -> Int { Int((v + 0.5).rounded(.down)) }

public enum Geo {
    static let earthRadius = 6_371_008.8

    /// Great-circle distance in metres.
    public static func distance(_ a: GeoPoint, _ b: GeoPoint) -> Double {
        let dLat = radians(b.lat - a.lat)
        let dLon = radians(b.lon - a.lon)
        let h = sin(dLat / 2) * sin(dLat / 2) +
            cos(radians(a.lat)) * cos(radians(b.lat)) * sin(dLon / 2) * sin(dLon / 2)
        return 2 * earthRadius * atan2(h.squareRoot(), (1 - h).squareRoot())
    }

    /// Linear interpolation between two points; fine for the short distances between GPS fixes.
    static func interpolate(_ a: GeoPoint, _ b: GeoPoint, _ fraction: Double) -> GeoPoint {
        GeoPoint(unchecked: a.lat + (b.lat - a.lat) * fraction, a.lon + (b.lon - a.lon) * fraction)
    }
}

/// A flat x/y frame (metres) centred on a zone's start point, with the x axis pointing at the end
/// point. `along` is progress along the zone's chord, `across` the sideways offset from it.
struct ZoneFrame {
    private let start: GeoPoint
    private let cosLat: Double
    private let ux: Double
    private let uy: Double
    /// Straight-line length from start to end, metres.
    let chordLength: Double

    init(_ start: GeoPoint, _ end: GeoPoint) {
        self.start = start
        cosLat = cos(radians(start.lat))
        let ex = radians(end.lon - start.lon) * cosLat * Geo.earthRadius
        let ey = radians(end.lat - start.lat) * Geo.earthRadius
        let len = (ex * ex + ey * ey).squareRoot()
        chordLength = len
        // Zones are checked on creation, so start and end are never the same point here.
        ux = len > 0 ? ex / len : 1
        uy = len > 0 ? ey / len : 0
    }

    private func raw(_ p: GeoPoint) -> (Double, Double) {
        (radians(p.lon - start.lon) * cosLat * Geo.earthRadius, radians(p.lat - start.lat) * Geo.earthRadius)
    }

    func along(_ p: GeoPoint) -> Double {
        let (x, y) = raw(p)
        return x * ux + y * uy
    }

    func across(_ p: GeoPoint) -> Double {
        let (x, y) = raw(p)
        return -x * uy + y * ux
    }
}
