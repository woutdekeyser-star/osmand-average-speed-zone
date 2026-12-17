import SwiftUI
import ZoneEngine

/// The main screen: start and stop the zone monitor, the arrow, the floating arrow switch, the
/// zone list (tap a zone to edit it), the map and Manage zones.
struct MainView: View {
    @EnvironmentObject var router: Router
    @EnvironmentObject var store: ZoneStore
    @EnvironmentObject var reports: ReportStore
    @EnvironmentObject var tracker: Tracker
    @EnvironmentObject var pip: PiPArrow
    @State private var pickReport = false

    var body: some View {
        NavigationStack(path: $router.path) {
            List {
                Section {
                    StatusBlock()
                    Button(tracker.isRunning ? "Stop monitoring" : "Start monitoring") {
                        if tracker.isRunning {
                            tracker.stop()
                        } else {
                            if !store.zones.contains(where: \.enabled) {
                                router.message = "No zones yet: add one under Manage zones so there is something to monitor."
                            }
                            tracker.start()
                        }
                    }
                    .buttonStyle(.borderedProminent)
                    if tracker.isRunning {
                        Button {
                            tracker.cameraHere()
                        } label: {
                            Label("Camera here", systemImage: "camera.viewfinder")
                        }
                    }
                    Button("Open OsmAnd") {
                        UIApplication.shared.open(URL(string: "osmandmaps://")!) { ok in
                            if !ok { router.message = "OsmAnd is not installed." }
                        }
                    }
                }
                if PiPArrow.isSupported {
                    Section {
                        Toggle("Floating arrow over OsmAnd", isOn: $pip.enabled)
                        if pip.enabled {
                            // PiP starts from a picture that is on screen: this is it.
                            PiPLayerView().frame(height: 90)
                            Text("The arrow floats over OsmAnd as soon as you switch to it. Drag it where you want it, or push it against the side of the screen to tuck it away.")
                                .font(.footnote).foregroundStyle(.secondary)
                        }
                    }
                }
                drafts
                Section {
                    NavigationLink("Manage zones", value: Route.manage)
                    // The map only opens on request, so no map tiles are downloaded until asked for.
                    NavigationLink("Show map", value: Route.map(focus: nil))
                }
                Section("Zones (tap to edit)") {
                    if store.zones.isEmpty { Text("No zones yet.").foregroundStyle(.secondary) }
                    ForEach(store.zones) { z in
                        NavigationLink(value: Route.edit(EditTarget(zoneId: z.id))) { ZoneRow(zone: z) }
                    }
                }
            }
            .navigationTitle("Trajectcontrole")
            .navigationDestination(for: Route.self) { route in
                switch route {
                case .manage: ManageZonesView()
                case .chooser: ChooserView()
                case .edit(let t): EditZoneView(target: t)
                case .map(let focus): ZoneMapView(focusId: focus)
                }
            }
            .confirmationDialog(
                router.sharedPoint.map { String(format: "Use %.5f, %.5f as", $0.lat, $0.lon) } ?? "",
                isPresented: Binding(get: { router.sharedPoint != nil }, set: { if !$0 { router.sharedPoint = nil } }),
                titleVisibility: .visible
            ) {
                if let p = router.sharedPoint {
                    Button("Start camera (camera 1)") { pick(start: p) }
                    Button("End camera (camera 2)") { pick(end: p) }
                    Button("Extra camera of a village zone (camera 3 and up)") { store.draftExtra.append(p) }
                }
            }
            .confirmationDialog("Finish which report?", isPresented: $pickReport, titleVisibility: .visible) {
                ForEach(reports.pending) { r in
                    Button("Recorded \(Self.time(r.start.timeMillis)), \(Int(ZoneReports.length(r.track))) m") {
                        router.path.append(.edit(EditTarget(pendingId: r.id)))
                    }
                }
            }
            .alert(router.message ?? "", isPresented: Binding(get: { router.message != nil }, set: { if !$0 { router.message = nil } })) {
                Button("OK", role: .cancel) {}
            }
            .alert(tracker.feedbackMessage ?? "", isPresented: Binding(get: { tracker.feedbackMessage != nil }, set: { if !$0 { tracker.feedbackMessage = nil } })) {
                Button("OK", role: .cancel) {}
            }
        }
        .onAppear { store.loadDraft() }
    }

    @ViewBuilder private var drafts: some View {
        let recording = reports.recordingStart != nil
        let waiting = reports.pending.count
        let picked = [store.draftStart.map { _ in "start" }, store.draftEnd.map { _ in "end" },
                      store.draftExtra.isEmpty ? nil : "\(store.draftExtra.count) extra camera(s)"].compactMap { $0 }
        if recording || waiting > 0 || !picked.isEmpty {
            Section {
                if recording {
                    Text("Recording a zone report: camera 1 saved, tap Camera here at the last camera.").foregroundStyle(.orange)
                }
                if waiting > 0 {
                    Button(waiting == 1 ? "1 zone report from driving is waiting. Tap to finish and send it."
                        : "\(waiting) zone reports from driving are waiting. Tap to finish one.") {
                        if waiting == 1 {
                            router.path.append(.edit(EditTarget(pendingId: reports.pending[0].id)))
                        } else {
                            pickReport = true
                        }
                    }
                    .foregroundStyle(.orange)
                }
                if !picked.isEmpty {
                    if store.draftStart != nil && store.draftEnd != nil {
                        Button("Picked: \(picked.joined(separator: ", ")). Tap to create the zone.") {
                            router.path.append(.edit(EditTarget(fromDraft: true)))
                        }
                    } else {
                        Text("Picked: \(picked.joined(separator: ", ")). Add more cameras (a zone needs at least a start and an end).")
                        Button("Cancel picked cameras", role: .destructive) { store.clearDraft() }
                    }
                }
            }
        }
    }

    private func pick(start: GeoPoint? = nil, end: GeoPoint? = nil) {
        if let start { store.draftStart = start }
        if let end { store.draftEnd = end }
        if store.draftStart != nil && store.draftEnd != nil {
            router.path.append(.edit(EditTarget(fromDraft: true)))
        }
    }

    static func time(_ millis: Int64) -> String {
        let f = DateFormatter()
        f.dateFormat = "d MMM HH:mm"
        return f.string(from: Date(timeIntervalSince1970: Double(millis) / 1000))
    }
}

/// Monitoring state and, inside a zone, the arrow as large as it fits.
struct StatusBlock: View {
    @EnvironmentObject var tracker: Tracker

    var body: some View {
        HStack(spacing: 16) {
            if let over = tracker.display.overLimit, tracker.activeZone != nil {
                ArrowView(over: over, label: tracker.display.deviationLabel, showUnit: true).frame(height: 110)
            }
            VStack(alignment: .leading, spacing: 4) {
                Text(tracker.isRunning ? tracker.title : "Not monitoring.").font(.headline)
                if let d = tracker.detail { Text(d).font(.subheadline) }
                if tracker.isRunning && tracker.activeZone == nil {
                    Text("The arrow shows on the Lock Screen, in the Dynamic Island and on the CarPlay dashboard while you navigate in OsmAnd.")
                        .font(.footnote).foregroundStyle(.secondary)
                }
                if tracker.authorization == .denied {
                    Button("Location access is off: open Settings") {
                        UIApplication.shared.open(URL(string: UIApplication.openSettingsURLString)!)
                    }
                    .font(.footnote)
                }
                if tracker.isRunning && !LiveArrow.shared.enabled {
                    Text("Live Activities are off for this app: switch them on in Settings, Trajectcontrole, to see the arrow outside the app.")
                        .font(.footnote).foregroundStyle(.orange)
                }
            }
        }
        .padding(.vertical, 4)
    }
}

struct ZoneRow: View {
    let zone: Zone

    var body: some View {
        let kind = zone.isArea ? ", village zone, \(zone.cameras.count) cameras" : (zone.bidirectional ? ", both directions" : "")
        Text("\(zone.name): \(Int(zone.maxSpeedKmh)) km/h\(kind)\(zone.enabled ? "" : "  (off)")")
            .foregroundStyle(zone.enabled ? .primary : .secondary)
    }
}
