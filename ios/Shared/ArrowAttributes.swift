import ActivityKit
import Foundation

/// The Live Activity that shows the arrow on the Lock Screen, in the Dynamic Island and on the
/// CarPlay dashboard: the iPhone's stand-in for the OsmAnd widget of the Android app, because
/// OsmAnd for iPhone has no API for other apps.
struct ArrowAttributes: ActivityAttributes {
    struct ContentState: Codable, Hashable {
        /// True: zone average above the limit, red arrow pointing down. False: at or below it,
        /// green arrow pointing up. Nil: not in a zone.
        var overLimit: Bool?
        /// The deviation, "0,4" below 1 km/h, else whole km/h.
        var label: String
        /// "km/h over" or "km/h under", or a status line outside a zone.
        var caption: String
        var zoneName: String
        /// "Average 72 km/h, limit 70", or the summary after a zone.
        var detail: String
        /// "camera 1 saved" or "waiting for GPS" while a one-tap zone report is recorded.
        var reportStatus: String?
    }
}
