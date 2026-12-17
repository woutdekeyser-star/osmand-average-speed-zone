import ActivityKit
import Foundation

/// Starts, updates and ends the Live Activity with the arrow. Updates only go out when something
/// shown changes, at most once a second, to stay within what iOS allows.
@MainActor
final class LiveArrow {
    static let shared = LiveArrow()

    private var activity: Activity<ArrowAttributes>?
    private var last: ArrowAttributes.ContentState?
    private var lastSent = Date.distantPast
    private var queued: ArrowAttributes.ContentState?

    var enabled: Bool { ActivityAuthorizationInfo().areActivitiesEnabled }

    func start(state: ArrowAttributes.ContentState) {
        // End leftovers, e.g. from before the app was closed.
        for a in Activity<ArrowAttributes>.activities where a.id != activity?.id {
            Task { await a.end(nil, dismissalPolicy: .immediate) }
        }
        guard activity == nil, enabled else { return }
        activity = try? Activity.request(
            attributes: ArrowAttributes(),
            content: ActivityContent(state: state, staleDate: nil),
            pushType: nil
        )
        last = state
        lastSent = Date()
    }

    func update(_ state: ArrowAttributes.ContentState) {
        guard let activity, state != last else { return }
        let wait = 1.0 - Date().timeIntervalSince(lastSent)
        if wait > 0 {
            // Send the newest state once the second is over.
            let first = queued == nil
            queued = state
            if first {
                Task { @MainActor in
                    try? await Task.sleep(nanoseconds: UInt64(wait * 1_000_000_000))
                    if let q = self.queued {
                        self.queued = nil
                        self.update(q)
                    }
                }
            }
            return
        }
        last = state
        lastSent = Date()
        Task { await activity.update(ActivityContent(state: state, staleDate: nil)) }
    }

    func stop() {
        guard let activity else { return }
        self.activity = nil
        last = nil
        queued = nil
        Task { await activity.end(nil, dismissalPolicy: .immediate) }
    }
}
