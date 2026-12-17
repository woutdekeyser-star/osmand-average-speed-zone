import Foundation

/// Finds a coordinate in text shared from OsmAnd or another map app: `geo:` URIs, OsmAnd links
/// (`pin=lat,lon`, `lat=..&lon=..`, `#zoom/lat/lon`), Google and Apple Maps links (`@lat,lon`,
/// `q=lat,lon`, `ll=lat,lon`), or a bare `lat, lon` pair.
public enum SharedLocation {
    private static let num = #"(-?\d{1,3}\.\d+)"#

    private static let patterns: [NSRegularExpression] = [
        #"geo:\#(num)\s*,\s*\#(num)"#,
        #"[?&]pin=\#(num)\s*,\s*\#(num)"#,
        #"[?&]lat=\#(num)&(?:amp;)?lon=\#(num)"#,
        #"[?&]q=\#(num)\s*,\s*\#(num)"#,
        // Apple Maps links, as the iPhone's share sheet makes them.
        #"[?&](?:ll|sll)=\#(num)\s*,\s*\#(num)"#,
        #"@\#(num),\#(num)"#,
        #"#\d{1,2}(?:\.\d+)?/\#(num)/\#(num)"#,
        #"(?<![\d.])\#(num)\s*,\s*\#(num)(?![\d.])"#
    ].map { try! NSRegularExpression(pattern: $0) }

    public static func parse(_ text: String) -> GeoPoint? {
        let range = NSRange(text.startIndex..., in: text)
        for p in patterns {
            guard let m = p.firstMatch(in: text, range: range),
                  let r1 = Range(m.range(at: 1), in: text), let r2 = Range(m.range(at: 2), in: text),
                  let lat = Double(text[r1]), let lon = Double(text[r2])
            else { continue }
            if (-90.0...90.0).contains(lat) && (-180.0...180.0).contains(lon) && !(lat == 0.0 && lon == 0.0) {
                return try? GeoPoint(lat, lon)
            }
        }
        return nil
    }
}
