import AppIntents
import Foundation

/// The "Camera here" button of the Live Activity: the iPhone's stand-in for the notification
/// button and the Report camera widget in OsmAnd of the Android app. A LiveActivityIntent runs in
/// the app's own process, where the GPS is, also when the button is tapped on the Lock Screen.
struct CameraHereIntent: LiveActivityIntent {
    static var title: LocalizedStringResource = "Camera here"
    static var description = IntentDescription("Saves your position as a camera of a new zone.")

    init() {}

    func perform() async throws -> some IntentResult {
        #if MAIN_APP
        await MainActor.run { Tracker.shared.cameraHere() }
        #endif
        return .result()
    }
}

/// Cancels the zone report being recorded.
struct CancelReportIntent: LiveActivityIntent {
    static var title: LocalizedStringResource = "Cancel report"

    init() {}

    func perform() async throws -> some IntentResult {
        #if MAIN_APP
        await MainActor.run { Tracker.shared.cancelReport() }
        #endif
        return .result()
    }
}
