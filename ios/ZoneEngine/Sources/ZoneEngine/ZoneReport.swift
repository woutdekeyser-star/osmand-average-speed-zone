import Foundation

/// A report sent from the app about a zone. Same as `ZoneReport` in the Kotlin engine, so the
/// moderator gets the same email from an iPhone as from an Android phone.
public struct ZoneReport {
    public enum Kind: Sendable {
        case new, correction, removed
        public var label: String {
            switch self {
            case .new: return "new zone"
            case .correction: return "correction"
            case .removed: return "zone removed"
            }
        }
    }

    public var kind: Kind
    /// The zone as the reporter says it is now. For `.removed`, the zone that is gone.
    public var zone: Zone
    /// Id of the built-in zone this report corrects or removes; nil for a new zone.
    public var targetId: String?
    public var reason: String
    public var notes: String
    public var photos: [ReportPhoto]
    /// GPS track from camera 1 to camera 2 of a one-tap report.
    public var track: [GeoPoint]

    public init(
        kind: Kind, zone: Zone, targetId: String? = nil, reason: String = "", notes: String = "",
        photos: [ReportPhoto] = [], track: [GeoPoint] = []
    ) {
        self.kind = kind
        self.zone = zone
        self.targetId = targetId
        self.reason = reason
        self.notes = notes
        self.photos = photos
        self.track = track
    }
}

/// A photo taken in the app. `point` is the phone's GPS position when it was taken, or nil.
/// `camera` is the camera it shows, counted from 0, or nil for the speed sign.
public struct ReportPhoto: Equatable, Codable, Sendable {
    public let fileName: String
    public let camera: Int?
    public let point: GeoPoint?
    public let accuracyMeters: Double?
    public let timeMillis: Int64

    public init(fileName: String, camera: Int?, point: GeoPoint?, accuracyMeters: Double?, timeMillis: Int64) {
        self.fileName = fileName
        self.camera = camera
        self.point = point
        self.accuracyMeters = accuracyMeters
        self.timeMillis = timeMillis
    }

    public var subject: String { camera.map { "camera \($0 + 1)" } ?? "speed sign" }
}

public enum ZoneReports {
    public static let repo = "woutdekeyser-star/osmandTrajectoryControl"

    /// A photo further than this from the camera it shows is flagged for the moderator.
    public static let photoNearMeters = 150.0

    public static func photoDistance(_ photo: ReportPhoto, _ zone: Zone?) -> Double? {
        guard let p = photo.point, let i = photo.camera, let cams = zone?.cameras, i < cams.count else { return nil }
        return Geo.distance(p, cams[i])
    }

    /// Length of a GPS track in metres.
    public static func length(_ track: [GeoPoint]) -> Double {
        guard track.count >= 2 else { return 0 }
        return zip(track, track.dropFirst()).map { Geo.distance($0, $1) }.reduce(0, +)
    }

    /// Douglas-Peucker simplification, so a long drive fits in an issue.
    public static func simplify(_ track: [GeoPoint], toleranceMeters: Double = 15.0) -> [GeoPoint] {
        if track.count < 3 { return track }
        var keep = [Bool](repeating: false, count: track.count)
        keep[0] = true
        keep[track.count - 1] = true
        var stack = [(0, track.count - 1)]
        while let (from, to) = stack.popLast() {
            var worst = -1
            var worstDist = toleranceMeters
            if from + 1 < to {
                for i in (from + 1)..<to {
                    let d = offLine(track[i], track[from], track[to])
                    if d > worstDist {
                        worst = i
                        worstDist = d
                    }
                }
            }
            if worst >= 0 {
                keep[worst] = true
                stack.append((from, worst))
                stack.append((worst, to))
            }
        }
        return track.enumerated().filter { keep[$0.offset] }.map(\.element)
    }

    private static func offLine(_ p: GeoPoint, _ a: GeoPoint, _ b: GeoPoint) -> Double {
        let k = cos(radians(a.lat)) * 111_320.0
        let bx = (b.lon - a.lon) * k
        let by = (b.lat - a.lat) * 110_540.0
        let px = (p.lon - a.lon) * k
        let py = (p.lat - a.lat) * 110_540.0
        let len2 = bx * bx + by * by
        let t = len2 == 0.0 ? 0.0 : min(max((px * bx + py * by) / len2, 0.0), 1.0)
        let dx = px - t * bx
        let dy = py - t * by
        return (dx * dx + dy * dy).squareRoot()
    }

    /// The "App evidence" block: photos, distances and the driven track.
    public static func evidence(_ report: ZoneReport, appVersion: String) -> String {
        var s = "Sent from the Trajectcontrole app \(appVersion)\n"
        if !isBlank(report.reason) { s += "Reason: \(report.reason)\n" }
        if report.photos.isEmpty { s += "Photos: none taken in the app\n" }
        for photo in report.photos {
            s += "Photo \(photo.fileName): \(photo.subject), taken \(utc(photo.timeMillis))"
            if let p = photo.point {
                s += " at \(fmt(p.lat)), \(fmt(p.lon))"
                if let acc = photo.accuracyMeters { s += " (±\(Int(acc)) m)" }
                if let d = photoDistance(photo, report.zone) {
                    s += ", \(Int(d)) m from \(photo.subject)"
                    if d > photoNearMeters { s += " ⚠️ far from the camera" }
                }
            } else {
                s += ", no GPS fix"
            }
            s += "\n"
        }
        if report.track.count >= 2 {
            s += "Driven from camera 1 to camera 2: \(Int(length(report.track))) m by GPS\n"
            let simple = simplify(report.track)
            s += "Track (\(simple.count) points): "
            s += simple.map { "\(fmt($0.lat)),\(fmt($0.lon))" }.joined(separator: " ")
            s += "\n"
        }
        return s
    }

    /// Link to the "Submit or correct a zone" issue form, filled in with the report.
    public static func issueUrl(_ report: ZoneReport, appVersion: String) -> String {
        let zone = report.zone
        let title: String
        switch report.kind {
        case .new: title = "Zone: \(zone.name)"
        case .correction: title = "Correction: \(zone.name)"
        case .removed: title = "Removed: \(zone.name)"
        }
        let fields: [(String, String)] = [
            ("template", "zone.yml"),
            ("title", title),
            ("report", report.kind.label),
            ("zone_id", report.targetId ?? ""),
            ("name", zone.name),
            ("maxspeed", num(zone.maxSpeedKmh)),
            ("cameras", zone.cameras.map { "\($0.lat), \($0.lon)" }.joined(separator: "\n")),
            ("bidirectional", zone.bidirectional && !zone.isArea ? "yes" : "no"),
            ("length_m", zone.lengthMeters.map(num) ?? ""),
            ("notes", report.notes.trimmingCharacters(in: .whitespacesAndNewlines)),
            ("evidence", evidence(report, appVersion: appVersion))
        ]
        return "https://github.com/\(repo)/issues/new?" + fields.filter { !$0.1.isEmpty }
            .map { "\($0.0)=\(formEncode($0.1))" }
            .joined(separator: "&")
    }

    /// Java's URLEncoder (UTF-8) with spaces as %20.
    static func formEncode(_ s: String) -> String {
        var out = ""
        for byte in s.utf8 {
            let c = Character(UnicodeScalar(byte))
            if (byte >= 0x30 && byte <= 0x39) || (byte >= 0x41 && byte <= 0x5A) || (byte >= 0x61 && byte <= 0x7A)
                || c == "." || c == "-" || c == "*" || c == "_" {
                out.append(c)
            } else {
                out += String(format: "%%%02X", byte)
            }
        }
        return out
    }

    /// Where the app sends reports by email; stored encoded (each character XOR 0x5A, as hex), as
    /// in the Android app.
    public static let reportEmail = decodeAddress("2d352f2e3e3f313f23293f281a3d373b333674393537")

    static func decodeAddress(_ hex: String) -> String {
        let chars = Array(hex)
        return stride(from: 0, to: chars.count - 1, by: 2).map { i -> String in
            let v = UInt8(String(chars[i...i + 1]), radix: 16) ?? 0
            return String(UnicodeScalar(v ^ 0x5A))
        }.joined()
    }

    static func encodeAddress(_ address: String) -> String {
        address.unicodeScalars.map { String(format: "%02x", UInt8($0.value & 0xFF) ^ 0x5A) }.joined()
    }

    public static func emailSubject(_ report: ZoneReport) -> String {
        "Trajectcontrole report: \(report.kind.label), \(report.zone.name)"
    }

    public static func emailBody(_ report: ZoneReport, appVersion: String) -> String {
        let z = report.zone
        var s = "Hello,\n\n"
        switch report.kind {
        case .new:
            s += "I'd like to report a trajectcontrole (average speed check) that is not yet in the Trajectcontrole app, " +
                "so it can be added to the shared zone list after a check."
        case .correction:
            s += "Something has changed in a trajectcontrole in the Trajectcontrole app (\(isBlank(report.reason) ? "correction" : report.reason)). " +
                "Below is the zone as it is now, so the shared zone list can be corrected after a check."
        case .removed:
            s += "The cameras of a trajectcontrole in the Trajectcontrole app are gone. Could it be removed from the shared zone list after a check?"
        }
        s += "\n\n"
        s += "Report: \(report.kind.label)\n"
        if let t = report.targetId { s += "Zone id: \(t)\n" }
        s += "Zone: \(z.name)\n"
        if report.kind != .removed {
            s += "Speed limit: \(num(z.maxSpeedKmh)) km/h\n"
            s += z.isArea ? "Village zone: enter and leave by any camera\n" : "Both directions: \(z.bidirectional ? "yes" : "no")\n"
            if let l = z.lengthMeters { s += "Official length: \(num(l)) m\n" }
        }
        s += "Cameras (latitude, longitude, in driving order):\n"
        for (i, c) in z.cameras.enumerated() {
            s += "\(i + 1). \(c.lat), \(c.lon)  https://www.openstreetmap.org/?mlat=\(c.lat)&mlon=\(c.lon)#map=18/\(c.lat)/\(c.lon)\n"
        }
        if !isBlank(report.notes) { s += "\nNotes: \(report.notes.trimmingCharacters(in: .whitespacesAndNewlines))\n" }
        s += "\nRecorded by the app:\n"
        s += evidence(report, appVersion: appVersion)
        if !report.photos.isEmpty {
            s += "\nThe \(report.photos.count) photo(s) are attached; each shows where and when it was taken along the bottom.\n"
        }
        s += "\nThank you!\n\n"
        s += "---\nFor the moderator: this link opens the report as a prefilled GitHub issue for the community list "
        s += "(attach the photos there, then add the label approved):\n"
        s += issueUrl(report, appVersion: appVersion)
        s += "\n"
        return s
    }

    private static let estimateMark = try! NSRegularExpression(pattern: #"\s*(\(estimate\)|-\s*estimate)\s*$"#)

    /// The name of an estimated built-in zone without its "- estimate" (or older "(estimate)") mark.
    public static func confirmedName(_ name: String) -> String {
        estimateMark.stringByReplacingMatches(in: name, range: NSRange(name.startIndex..., in: name), withTemplate: "")
            .trimmingCharacters(in: .whitespacesAndNewlines)
    }

    /// Estimated built-in zones have ids starting with man-est- and a name ending in "estimate".
    public static func isEstimate(_ zone: Zone) -> Bool {
        zone.baseId.hasPrefix("man-est-") ||
            estimateMark.firstMatch(in: zone.name, range: NSRange(zone.name.startIndex..., in: zone.name)) != nil
    }

    static func num(_ d: Double) -> String { ZoneCsv.fmt(d) }

    private static func fmt(_ d: Double) -> String { String(format: "%.6f", d) }

    private static func isBlank(_ s: String) -> Bool { s.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty }

    private static func utc(_ millis: Int64) -> String {
        let f = DateFormatter()
        f.locale = Locale(identifier: "en_US_POSIX")
        f.timeZone = TimeZone(identifier: "UTC")
        f.dateFormat = "yyyy-MM-dd HH:mm:ss 'UTC'"
        return f.string(from: Date(timeIntervalSince1970: Double(millis) / 1000))
    }
}
