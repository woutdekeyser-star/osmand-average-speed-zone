import Foundation

/// Reads and writes zone lists as CSV, the same format as the Android app (`ZoneCsv` in the Kotlin
/// engine), so backups move between phones and the built-in list is shared.
///
/// Columns: `name,start_lat,start_lon,end_lat,end_lon,maxspeed[,length_m][,enabled][,id][,bidirectional][,extra_cameras]`.
/// A 12th column `estimate` is ignored. A header line is optional; `#` lines and blank lines are
/// ignored. Fields may be double-quoted. A line with an unquoted semicolon is split on semicolons,
/// with decimal commas allowed.
public enum ZoneCsv {
    public static let header = "name,start_lat,start_lon,end_lat,end_lon,maxspeed,length_m,enabled,id,bidirectional,extra_cameras"

    public struct ParseResult {
        public let zones: [Zone]
        public let errors: [String]
    }

    public static func lines(_ text: String) -> [String] {
        text.replacingOccurrences(of: "\r\n", with: "\n")
            .replacingOccurrences(of: "\r", with: "\n")
            .split(separator: "\n", omittingEmptySubsequences: false)
            .map(String.init)
    }

    public static func parse(_ text: String) -> ParseResult {
        var zones: [Zone] = []
        var errors: [String] = []
        var usedIds = Set<String>()
        var firstRow = true
        for (index, raw) in lines(text).enumerated() {
            var line = raw.trimmingCharacters(in: .whitespacesAndNewlines)
            if line.hasPrefix("\u{FEFF}") { line.removeFirst() }
            if line.isEmpty || line.hasPrefix("#") { continue }
            let separator: Character = hasUnquoted(line, ";") ? ";" : ","
            let f = splitLine(line, separator)
            // The header is the first line that is not blank or a comment.
            let isHeader = firstRow && (f.count < 2 || Double(f[1].replacingOccurrences(of: ",", with: ".")) == nil)
            firstRow = false
            if isHeader { continue }
            do {
                guard f.count >= 6 else { throw ZoneError("expected at least 6 fields, found \(f.count)") }
                func num(_ i: Int, _ what: String) throws -> Double {
                    guard let v = Double(f[i].replacingOccurrences(of: ",", with: ".")) else {
                        throw ZoneError("\(what) is not a number: '\(f[i])'")
                    }
                    return v
                }
                func field(_ i: Int) -> String? {
                    i < f.count && !f[i].trimmingCharacters(in: .whitespaces).isEmpty ? f[i] : nil
                }
                let length = try field(6).map { _ in try num(6, "length_m") }
                let enabled = try field(7).map(parseBool) ?? true
                let extra = try field(10).map(parseCameras) ?? []
                let bidirectional = try field(9).map(parseBool) ?? false
                var id = field(8) ?? "zone-\(zones.count + 1)"
                while !usedIds.insert(id).inserted { id += "'" }
                let zone = try Zone(
                    id: id,
                    name: f[0],
                    start: GeoPoint(try num(1, "start_lat"), try num(2, "start_lon")),
                    end: GeoPoint(try num(3, "end_lat"), try num(4, "end_lon")),
                    maxSpeedKmh: try num(5, "maxspeed"),
                    lengthMeters: length,
                    enabled: enabled,
                    bidirectional: bidirectional,
                    extraCameras: extra
                )
                zones.append(zone)
            } catch let e as ZoneError {
                errors.append("line \(index + 1): \(e.message)")
            } catch {
                errors.append("line \(index + 1): \(error)")
            }
        }
        return ParseResult(zones: zones, errors: errors)
    }

    public static func write(_ zones: [Zone]) -> String {
        var out = header + "\n"
        for z in zones {
            let fields: [String] = [
                quote(z.name),
                "\(z.start.lat)", "\(z.start.lon)",
                "\(z.end.lat)", "\(z.end.lon)",
                fmt(z.maxSpeedKmh),
                z.lengthMeters.map(fmt) ?? "",
                z.enabled ? "true" : "false",
                quote(z.id),
                z.bidirectional ? "true" : "false",
                z.extraCameras.map { "\($0.lat) \($0.lon)" }.joined(separator: "|")
            ]
            out += fields.joined(separator: ",") + "\n"
        }
        return out
    }

    private static func parseCameras(_ s: String) throws -> [GeoPoint] {
        try s.split(separator: "|", omittingEmptySubsequences: false).map { cam in
            let parts = cam.trimmingCharacters(in: .whitespaces).split(whereSeparator: { $0 == " " || $0 == "\t" })
            guard parts.count == 2 else { throw ZoneError("extra_cameras: expected 'lat lon', found '\(cam)'") }
            guard let lat = Double(parts[0].replacingOccurrences(of: ",", with: ".")),
                  let lon = Double(parts[1].replacingOccurrences(of: ",", with: "."))
            else { throw ZoneError("extra_cameras: not a coordinate: '\(cam)'") }
            return try GeoPoint(lat, lon)
        }
    }

    static func fmt(_ d: Double) -> String {
        d == d.rounded(.down) && abs(d) < 1e15 ? String(Int64(d)) : "\(d)"
    }

    private static func parseBool(_ s: String) throws -> Bool {
        switch s.trimmingCharacters(in: .whitespaces).lowercased() {
        case "true", "1", "yes", "ja", "y", "on": return true
        case "false", "0", "no", "nee", "n", "off": return false
        default: throw ZoneError("expected true or false: '\(s)'")
        }
    }

    private static func quote(_ s: String) -> String {
        s.contains(where: { $0 == "," || $0 == ";" || $0 == "\"" || $0 == "\n" })
            ? "\"" + s.replacingOccurrences(of: "\"", with: "\"\"") + "\""
            : s
    }

    private static func hasUnquoted(_ line: String, _ c: Character) -> Bool {
        var inQuotes = false
        for ch in line {
            if ch == "\"" { inQuotes.toggle() } else if ch == c && !inQuotes { return true }
        }
        return false
    }

    private static func splitLine(_ line: String, _ sep: Character) -> [String] {
        var out: [String] = []
        var cur = ""
        var inQuotes = false
        let chars = Array(line)
        var i = 0
        while i < chars.count {
            let c = chars[i]
            if inQuotes && c == "\"" && i + 1 < chars.count && chars[i + 1] == "\"" {
                cur.append("\"")
                i += 1
            } else if c == "\"" {
                inQuotes.toggle()
            } else if c == sep && !inQuotes {
                out.append(cur.trimmingCharacters(in: .whitespacesAndNewlines))
                cur = ""
            } else {
                cur.append(c)
            }
            i += 1
        }
        out.append(cur.trimmingCharacters(in: .whitespacesAndNewlines))
        return out
    }
}
