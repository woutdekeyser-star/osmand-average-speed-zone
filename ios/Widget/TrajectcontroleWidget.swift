import ActivityKit
import AppIntents
import SwiftUI
import WidgetKit

@main
struct TrajectcontroleWidgetBundle: WidgetBundle {
    var body: some Widget {
        ArrowLiveActivity()
    }
}

/// The arrow on the Lock Screen, in the Dynamic Island, on the Apple Watch Smart Stack and on the
/// CarPlay dashboard (iOS 26).
struct ArrowLiveActivity: Widget {
    var body: some WidgetConfiguration {
        ActivityConfiguration(for: ArrowAttributes.self) { context in
            LockScreenView(state: context.state)
                .activityBackgroundTint(Color.black.opacity(0.75))
                .activitySystemActionForegroundColor(.white)
        } dynamicIsland: { context in
            let s = context.state
            return DynamicIsland {
                DynamicIslandExpandedRegion(.leading) {
                    if let over = s.overLimit {
                        ArrowView(over: over, label: s.label).frame(height: 56)
                    } else {
                        Image(systemName: "gauge.with.dots.needle.33percent").font(.title)
                    }
                }
                DynamicIslandExpandedRegion(.center) {
                    VStack(alignment: .leading, spacing: 2) {
                        Text(s.overLimit == nil ? s.caption : "\(s.label) \(s.caption)").font(.headline)
                        Text(s.zoneName).font(.caption).lineLimit(1)
                    }
                }
                DynamicIslandExpandedRegion(.bottom) {
                    BottomRow(state: s)
                }
            } compactLeading: {
                if let over = s.overLimit {
                    ArrowShape(over: over).fill(over ? ArrowColors.red : ArrowColors.green).frame(width: 14, height: 18)
                } else {
                    Image(systemName: "gauge.with.dots.needle.33percent")
                }
            } compactTrailing: {
                Text(s.overLimit == nil ? "" : s.label)
                    .font(.system(.body, design: .rounded).bold())
                    .foregroundStyle(s.overLimit == true ? ArrowColors.red : ArrowColors.green)
            } minimal: {
                if let over = s.overLimit {
                    ArrowShape(over: over).fill(over ? ArrowColors.red : ArrowColors.green).frame(width: 12, height: 15)
                } else {
                    Image(systemName: "gauge.with.dots.needle.33percent")
                }
            }
        }
        .supplementalActivityFamilies([.small, .medium])
    }
}

struct LockScreenView: View {
    @Environment(\.activityFamily) private var family
    let state: ArrowAttributes.ContentState

    var body: some View {
        // .small is how CarPlay and the Apple Watch show it: the arrow as large as possible.
        if family == .small {
            HStack(spacing: 8) {
                if let over = state.overLimit {
                    ArrowView(over: over, label: state.label)
                    Text(state.caption).font(.caption).foregroundStyle(.white)
                } else {
                    Text(state.caption).font(.caption).foregroundStyle(.white)
                }
            }
            .padding(6)
        } else {
            VStack(alignment: .leading, spacing: 8) {
                HStack(spacing: 14) {
                    if let over = state.overLimit {
                        ArrowView(over: over, label: state.label, showUnit: true).frame(height: 70)
                    }
                    VStack(alignment: .leading, spacing: 2) {
                        Text(state.overLimit == nil ? state.caption : "\(state.label) \(state.caption)")
                            .font(.title3.bold()).foregroundStyle(.white)
                        if !state.zoneName.isEmpty {
                            Text(state.zoneName).font(.subheadline).foregroundStyle(.white.opacity(0.85)).lineLimit(1)
                        }
                        if !state.detail.isEmpty {
                            Text(state.detail).font(.caption).foregroundStyle(.white.opacity(0.75)).lineLimit(2)
                        }
                    }
                    Spacer(minLength: 0)
                }
                BottomRow(state: state)
            }
            .padding(14)
        }
    }
}

/// The one-tap report buttons: Camera here, and Cancel while a report is being recorded.
struct BottomRow: View {
    let state: ArrowAttributes.ContentState

    var body: some View {
        HStack {
            Button(intent: CameraHereIntent()) {
                Label("Camera here", systemImage: "camera.viewfinder")
            }
            .tint(.orange)
            if let report = state.reportStatus {
                Text(report).font(.caption).foregroundStyle(.white.opacity(0.85))
                Spacer(minLength: 0)
                Button(intent: CancelReportIntent()) {
                    Text("Cancel")
                }
                .tint(.gray)
            }
        }
        .font(.subheadline)
    }
}
