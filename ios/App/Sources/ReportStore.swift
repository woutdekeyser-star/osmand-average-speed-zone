import Foundation
import ZoneEngine

/// Zone reports made with the one-tap "Camera here" button while driving: the first camera while
/// the second one is still to come, and the finished reports waiting to be completed in the app.
@MainActor
final class ReportStore: ObservableObject {
    static let shared = ReportStore()

    struct Tap: Codable, Equatable {
        var point: GeoPoint
        var accuracyMeters: Double?
        var timeMillis: Int64
    }

    struct Pending: Codable, Identifiable, Equatable {
        var id: String
        var start: Tap
        var end: Tap
        var track: [GeoPoint]
    }

    @Published private(set) var pending: [Pending] = []
    @Published var recordingStart: Tap? {
        didSet {
            if let t = recordingStart, let data = try? JSONEncoder().encode(t) {
                UserDefaults.standard.set(data, forKey: "report.recordingStart")
            } else {
                UserDefaults.standard.removeObject(forKey: "report.recordingStart")
            }
        }
    }

    private let file = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
        .appendingPathComponent("reports.json")

    private init() {
        if let data = try? Data(contentsOf: file), let list = try? JSONDecoder().decode([Pending].self, from: data) {
            pending = list
        }
        if let data = UserDefaults.standard.data(forKey: "report.recordingStart") {
            recordingStart = try? JSONDecoder().decode(Tap.self, from: data)
        }
    }

    func find(_ id: String) -> Pending? { pending.first { $0.id == id } }

    func add(_ r: Pending) { write(pending + [r]) }

    func remove(_ id: String) { write(pending.filter { $0.id != id }) }

    private func write(_ list: [Pending]) {
        pending = list
        if let data = try? JSONEncoder().encode(list) { try? data.write(to: file, options: .atomic) }
    }
}
