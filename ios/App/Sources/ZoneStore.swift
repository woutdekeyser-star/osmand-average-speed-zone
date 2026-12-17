import Foundation
import ZoneEngine

/// The user's zone list, kept as a CSV file in the app's storage, in the same format as the
/// Android app (so a backup from one phone restores on the other).
///
/// The known Flemish zones (builtin-zones.csv, the same file the Android app ships) are merged in
/// once per app build, see BuiltinZones for how the user's own edits and deletions are kept. The
/// Built-in button downloads the newest list from GitHub; it is kept and used instead of the
/// shipped one until the next app update.
@MainActor
final class ZoneStore: ObservableObject {
    static let shared = ZoneStore()

    static let builtinURL = URL(string: "https://raw.githubusercontent.com/\(ZoneReports.repo)/main/app/src/main/assets/builtin-zones.csv")!

    @Published private(set) var zones: [Zone] = []

    private let dir: URL
    private var file: URL { dir.appendingPathComponent("zones.csv") }
    private var latestFile: URL { dir.appendingPathComponent("builtin-zones-latest.csv") }
    private let defaults = UserDefaults.standard

    private init() {
        dir = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        mergeBuiltinIfNeeded()
        zones = readFile()
    }

    func reload() { zones = readFile() }

    private func readFile() -> [Zone] {
        guard let text = try? String(contentsOf: file, encoding: .utf8) else { return [] }
        return ZoneCsv.parse(text).zones
    }

    private func writeFile(_ zones: [Zone]) {
        try? ZoneCsv.write(zones).write(to: file, atomically: true, encoding: .utf8)
    }

    private var builtinState: BuiltinZones.State {
        BuiltinZones.State(
            deleted: Set(defaults.stringArray(forKey: "builtin.deleted") ?? []),
            customized: Set(defaults.stringArray(forKey: "builtin.customized") ?? [])
        )
    }

    private func addToSet(_ key: String, _ id: String) {
        var set = Set(defaults.stringArray(forKey: key) ?? [])
        if set.insert(id).inserted { defaults.set(Array(set), forKey: key) }
    }

    private func shippedZones() -> [Zone] {
        if let text = try? String(contentsOf: latestFile, encoding: .utf8) { return ZoneCsv.parse(text).zones }
        guard let url = Bundle.main.url(forResource: "builtin-zones", withExtension: "csv"),
              let text = try? String(contentsOf: url, encoding: .utf8) else { return [] }
        return ZoneCsv.parse(text).zones
    }

    /// Merges the shipped zones after a fresh install or an update that may carry a new list.
    private func mergeBuiltinIfNeeded() {
        let build = (Bundle.main.infoDictionary?["CFBundleVersion"] as? String ?? "0") +
            "/" + (Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String ?? "0")
        if defaults.string(forKey: "builtin.mergedFor") == build { return }
        // A new app version ships a list at least as new as an earlier download.
        try? FileManager.default.removeItem(at: latestFile)
        writeFile(BuiltinZones.merge(stored: readFile(), builtin: shippedZones(), state: builtinState))
        defaults.set(build, forKey: "builtin.mergedFor")
    }

    /// Takes the newest built-in list downloaded from GitHub and merges it in. With `restore`,
    /// built-in zones the user deleted or edited come back as the list has them. Returns the
    /// number of zones in the list.
    func updateBuiltin(csv: String, restore: Bool) throws -> Int {
        let list = ZoneCsv.parse(csv).zones.filter { BuiltinZones.isBuiltin($0.id) }
        guard !list.isEmpty else { throw ZoneError("the downloaded list holds no zones") }
        try csv.write(to: latestFile, atomically: true, encoding: .utf8)
        let stored: [Zone]
        if restore {
            defaults.removeObject(forKey: "builtin.deleted")
            defaults.removeObject(forKey: "builtin.customized")
            stored = readFile().filter { !BuiltinZones.isBuiltin($0.id) }
        } else {
            stored = readFile()
        }
        save(BuiltinZones.merge(stored: stored, builtin: list, state: builtinState))
        return list.count
    }

    func save(_ list: [Zone]) {
        writeFile(list)
        zones = list
        Tracker.shared.zonesChanged(list)
    }

    func upsert(_ zone: Zone) {
        var list = readFile()
        if let i = list.firstIndex(where: { $0.id == zone.id }) {
            if BuiltinZones.isBuiltin(zone.id) && BuiltinZones.isCustomized(original: list[i], edited: zone) {
                addToSet("builtin.customized", zone.id)
            }
            list[i] = zone
        } else {
            list.append(zone)
        }
        save(list)
    }

    func delete(_ id: String) {
        if BuiltinZones.isBuiltin(id) { addToSet("builtin.deleted", id) }
        save(readFile().filter { $0.id != id })
    }

    func zone(_ id: String) -> Zone? { zones.first { $0.id == id } }

    func newId() -> String { "z" + String(Int64(Date().timeIntervalSince1970 * 1000), radix: 36) }

    /// Whether `id` is a zone everyone has, so a report about it is a correction.
    static func isShared(_ id: String) -> Bool { BuiltinZones.isBuiltin(id) || id.hasPrefix("c-") }

    // MARK: Cameras picked from shared or pasted locations, waiting for the rest of the zone

    @Published var draftStart: GeoPoint? { didSet { writePoint("draft.start", draftStart) } }
    @Published var draftEnd: GeoPoint? { didSet { writePoint("draft.end", draftEnd) } }
    @Published var draftExtra: [GeoPoint] = [] {
        didSet { defaults.set(draftExtra.map { "\($0.lat) \($0.lon)" }.joined(separator: "|"), forKey: "draft.extra") }
    }

    func loadDraft() {
        draftStart = readPoint("draft.start")
        draftEnd = readPoint("draft.end")
        draftExtra = (defaults.string(forKey: "draft.extra") ?? "").split(separator: "|").compactMap { s in
            let p = s.split(separator: " ")
            guard p.count == 2, let lat = Double(p[0]), let lon = Double(p[1]) else { return nil }
            return try? GeoPoint(lat, lon)
        }
    }

    func clearDraft() {
        draftStart = nil
        draftEnd = nil
        draftExtra = []
    }

    private func readPoint(_ key: String) -> GeoPoint? {
        guard let s = defaults.string(forKey: key) else { return nil }
        let p = s.split(separator: " ")
        guard p.count == 2, let lat = Double(p[0]), let lon = Double(p[1]) else { return nil }
        return try? GeoPoint(lat, lon)
    }

    private func writePoint(_ key: String, _ p: GeoPoint?) {
        if let p { defaults.set("\(p.lat) \(p.lon)", forKey: key) } else { defaults.removeObject(forKey: key) }
    }
}
