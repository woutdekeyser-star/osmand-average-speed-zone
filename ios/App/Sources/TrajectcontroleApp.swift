import SwiftUI
import ZoneEngine

@main
struct TrajectcontroleApp: App {
    @StateObject private var router = Router()

    var body: some Scene {
        WindowGroup {
            MainView()
                .environmentObject(router)
                .environmentObject(ZoneStore.shared)
                .environmentObject(ReportStore.shared)
                .environmentObject(Tracker.shared)
                .environmentObject(PiPArrow.shared)
                .onOpenURL { router.handle(url: $0) }
        }
    }
}

/// What the edit zone screen shows: a zone, a change to a built-in zone, a zone recorded while
/// driving, cameras picked from OsmAnd, or a new zone.
struct EditTarget: Hashable {
    var zoneId: String?
    var change: Change?
    var pendingId: String?
    var fromDraft = false
    var fromMap = false

    enum Change: String, Hashable {
        case speed, position, removed, confirm
    }
}

enum Route: Hashable {
    case manage
    case chooser
    case edit(EditTarget)
    case map(focus: String?)
}

@MainActor
final class Router: ObservableObject {
    @Published var path: [Route] = []
    /// A location shared to the app (geo: link, trajectcontrole:// link, CSV file), waiting for the
    /// user to say which camera it is.
    @Published var sharedPoint: GeoPoint?
    @Published var message: String?

    func handle(url: URL) {
        if url.isFileURL {
            ZoneImport.importFile(url) { self.message = $0 }
            return
        }
        let text = url.absoluteString.removingPercentEncoding ?? url.absoluteString
        if let p = SharedLocation.parse(text) {
            sharedPoint = p
        } else {
            message = "No coordinates found in the link."
        }
    }
}
