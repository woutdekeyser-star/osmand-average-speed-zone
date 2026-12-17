import Foundation

/// Merges the zone list shipped with the app into the user's own list. Same rules as
/// `BuiltinZones` in the Kotlin engine: deleted built-in zones stay deleted, edited ones stay as
/// the user saved them, the on/off switch is kept, the user's own zones are never touched.
public enum BuiltinZones {
    public static let prefixes = ["osm-", "awv-", "man-"]

    public static func isBuiltin(_ id: String) -> Bool { prefixes.contains { id.hasPrefix($0) } }

    public struct State: Equatable {
        public var deleted: Set<String>
        public var customized: Set<String>
        public init(deleted: Set<String> = [], customized: Set<String> = []) {
            self.deleted = deleted
            self.customized = customized
        }
    }

    public static func merge(stored: [Zone], builtin: [Zone], state: State) -> [Zone] {
        var storedById: [String: Zone] = [:]
        for z in stored where storedById[z.id] == nil { storedById[z.id] = z }
        var result: [Zone] = []
        for z in stored {
            if !isBuiltin(z.id) || state.customized.contains(z.id) { result.append(z) }
            // Shipped ones are replaced below; ones no longer shipped are dropped.
        }
        for b in builtin {
            if state.deleted.contains(b.id) || state.customized.contains(b.id) { continue }
            if let old = storedById[b.id] {
                result.append(b.with(enabled: old.enabled))
            } else {
                result.append(b)
            }
        }
        return result
    }

    /// Whether `edited` differs from `original` in more than the on/off switch.
    public static func isCustomized(original: Zone, edited: Zone) -> Bool {
        original.with(enabled: edited.enabled) != edited
    }
}
