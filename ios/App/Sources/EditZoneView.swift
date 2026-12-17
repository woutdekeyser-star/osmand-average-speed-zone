import CoreLocation
import MessageUI
import SwiftUI
import ZoneEngine

/// Add or change a zone: the choices, as in the Android app, plus pasting a camera position
/// copied from OsmAnd (OsmAnd for iPhone can't share a point to another app directly).
struct ChooserView: View {
    @EnvironmentObject var router: Router
    @EnvironmentObject var store: ZoneStore
    @EnvironmentObject var tracker: Tracker
    @State private var explainOneTap = false
    @State private var nearby: [Zone] = []
    @State private var pickNearby = false
    @State private var message: String?

    var body: some View {
        List {
            Section("What do you want to do?") {
                Button("New zone: register while driving by tapping the screen when passing a camera") { explainOneTap = true }
                NavigationLink("New zone: register manually", value: Route.edit(EditTarget()))
                Button("Something changed in a zone near me") { findNearby() }
            }
            Section {
                PasteButton(payloadType: String.self) { strings in
                    Task { @MainActor in
                        if let p = strings.lazy.compactMap({ SharedLocation.parse($0) }).first {
                            router.sharedPoint = p
                            router.path.removeAll()
                        } else {
                            message = "No coordinates found in what you copied."
                        }
                    }
                }
                Text("In OsmAnd, long-press the camera on the map, tap Share and then Copy. Back here, tap Paste and say which camera it is. Do the same for the other cameras.")
                    .font(.footnote).foregroundStyle(.secondary)
            } header: {
                Text("Camera position copied from OsmAnd")
            }
        }
        .navigationTitle("Add or change a zone")
        .alert("New zone while driving", isPresented: $explainOneTap) {
            if tracker.isRunning {
                Button("OK", role: .cancel) {}
            } else {
                Button("Start monitoring") { tracker.start() }
                Button("Cancel", role: .cancel) {}
            }
        } message: {
            Text("Tap Camera here when you pass the first camera, and again at the last one. The app saves both positions and the road in between, with a sound each time.\n\nThe button is on the Lock Screen and in the Dynamic Island while monitoring runs (press and hold the Dynamic Island to open it), and on this app's main screen.\n\nWhen you're parked, the zone waits on the main screen: add the speed limit and photos, then save it or send it.")
        }
        .confirmationDialog(tracker.lastLocation == nil ? "Which zone?" : "Which zone? (nearest first)", isPresented: $pickNearby, titleVisibility: .visible) {
            ForEach(nearby) { z in
                Button(z.name) { router.path.append(.edit(EditTarget(zoneId: z.id))) }
            }
        }
        .alert(message ?? "", isPresented: Binding(get: { message != nil }, set: { if !$0 { message = nil } })) {
            Button("OK", role: .cancel) {}
        }
    }

    /// The zones closest to the phone's last known position, to pick the one that changed.
    private func findNearby() {
        let candidates = store.zones.filter { !$0.id.hasSuffix(Zone.reverseSuffix) }
        let here = tracker.lastLocation ?? CLLocationManager().location
        if let here, let p = try? GeoPoint(here.coordinate.latitude, here.coordinate.longitude) {
            nearby = Array(candidates.sorted { a, b in
                a.cameras.map { ZoneReports.length([p, $0]) }.min()! < b.cameras.map { ZoneReports.length([p, $0]) }.min()!
            }.prefix(20))
        } else {
            nearby = candidates.sorted { $0.name < $1.name }
        }
        if nearby.isEmpty { message = "No zones in the list." } else { pickNearby = true }
    }
}

/// The edit zone screen. For a built-in zone it offers the kind of change to report: speed limit,
/// camera position, cameras gone, estimate right. Save keeps the zone or the change in the user's
/// own list only. Send opens the email with the report written out and the photos attached.
struct EditZoneView: View {
    let target: EditTarget

    @EnvironmentObject var router: Router
    @EnvironmentObject var store: ZoneStore
    @EnvironmentObject var reports: ReportStore
    @Environment(\.dismiss) private var dismiss

    @State private var loaded = false
    @State private var original: Zone?
    @State private var pending: ReportStore.Pending?
    @State private var name = ""
    @State private var limit = ""
    @State private var limitHint = "Speed limit (km/h)"
    @State private var cameras = ""
    @State private var bothWays = false
    @State private var length = ""
    @State private var enabled = true
    @State private var notes = ""
    @State private var photos: [ReportPhoto] = []
    @State private var captureFor: CaptureTarget?
    @State private var busy: String?
    @State private var message: String?
    @State private var confirmDelete = false
    @State private var confirmDiscard = false
    @State private var confirmRemoveSave = false
    @State private var moveSuggestion: (index: Int, point: GeoPoint, meters: Int)?
    @State private var sendChoice: ZoneReport?
    @State private var mail: ZoneReport?

    struct CaptureTarget: Identifiable {
        let camera: Int?
        var id: Int { camera ?? -1 }
    }

    private var change: EditTarget.Change? { target.change }
    private var targetId: String? { original.map(\.baseId).flatMap { ZoneStore.isShared($0) ? $0 : nil } }
    private var kind: ZoneReport.Kind {
        if change == .removed { return .removed }
        return targetId != nil ? .correction : .new
    }

    var body: some View {
        Form {
            Section { Text(intro) }
            if let orig = original, change == nil {
                Section {
                    if !target.fromMap {
                        NavigationLink("Show map", value: Route.map(focus: orig.id))
                    }
                }
                if targetId != nil {
                    Section("Something changed? Pick what, to report it or save it:") {
                        if ZoneReports.isEstimate(orig) { changeLink("This estimated zone is right", .confirm, orig) }
                        changeLink("Speed limit changed", .speed, orig)
                        changeLink("A camera is in another place", .position, orig)
                        changeLink("The cameras are gone", .removed, orig)
                    }
                }
            }
            Section(targetId != nil && change == nil && original != nil ? "Or edit the details below" : "Zone") {
                TextField("Name: road and place, e.g. N9 Aalter - Maria-Aalter", text: $name)
                    .disabled(change == .removed)
                if kind != .removed {
                    TextField(limitHint, text: $limit).keyboardType(.numberPad)
                    VStack(alignment: .leading) {
                        Text("Cameras, one per line: latitude, longitude, in driving order. A photo taken at a camera fills its line.")
                            .font(.caption).foregroundStyle(.secondary)
                        TextEditor(text: $cameras).frame(minHeight: 70).font(.system(.body, design: .monospaced))
                    }
                    Toggle("Both directions (cameras on both sides of the road)", isOn: $bothWays)
                    TextField("Official length in metres, if a sign shows it (optional)", text: $length).keyboardType(.decimalPad)
                    if original != nil { Toggle("Enabled", isOn: $enabled) }
                }
            }
            Section {
                Text("Only needed when you send the zone. Take the photos using the buttons below, not from your gallery, so the app records where and when. Stand near the camera or sign and aim at it; keep faces and number plates out of the picture.")
                    .font(.footnote)
                let count = kind == .removed ? min(original?.cameras.count ?? 2, 4) : 2
                ForEach(0..<count, id: \.self) { i in
                    Button(kind == .removed ? "Photo where camera \(i + 1) was" : "Photo of camera \(i + 1)") { captureFor = CaptureTarget(camera: i) }
                }
                if kind != .removed {
                    Button("Photo of the speed sign") { captureFor = CaptureTarget(camera: nil) }
                }
                Text(photoText).font(.footnote)
            } header: {
                Text("Photos")
            }
            Section {
                Button(kind == .removed ? "Save: delete it from my list" : "Save") { save() }
                Text("Save keeps the zone in your own list only. Send also reports the zone to the moderator, so it can go in the built-in list for everyone.")
                    .font(.footnote).foregroundStyle(.secondary)
                TextField("Notes for the moderator", text: $notes, axis: .vertical)
                Button("Send by email") { send() }
            }
            if let orig = original, change == nil {
                Section { Button("Delete this zone", role: .destructive) { confirmDelete = true } }
                    .confirmationDialog("Delete \(orig.name) from your zone list?", isPresented: $confirmDelete, titleVisibility: .visible) {
                        Button("Delete", role: .destructive) {
                            store.delete(orig.id)
                            dismiss()
                        }
                    }
            }
            if pending != nil {
                Section { Button("Discard this report", role: .destructive) { confirmDiscard = true } }
                    .confirmationDialog("Delete this zone report?", isPresented: $confirmDiscard, titleVisibility: .visible) {
                        Button("Delete", role: .destructive) {
                            if let p = pending { reports.remove(p.id) }
                            dismiss()
                        }
                    }
            }
        }
        .navigationTitle(title)
        .onAppear(perform: prefill)
        .fullScreenCover(item: $captureFor) { t in
            CameraPicker { image in
                captureFor = nil
                if let image { photoTaken(image, camera: t.camera) }
            }
            .ignoresSafeArea()
        }
        .sheet(item: Binding(get: { mail.map { MailItem(report: $0) } }, set: { if $0 == nil { mail = nil } })) { item in
            MailView(
                to: ZoneReports.reportEmail,
                subject: ZoneReports.emailSubject(item.report),
                body: ZoneReports.emailBody(item.report, appVersion: appVersion),
                attachments: item.report.photos.compactMap { ReportPhotos.sharedFile($0.fileName) }
            ) { result in
                mail = nil
                if result == .sent || result == .saved { done() }
            }
            .ignoresSafeArea()
        }
        .confirmationDialog("Send report", isPresented: Binding(get: { sendChoice != nil }, set: { if !$0 { sendChoice = nil } }), titleVisibility: .visible) {
            if let r = sendChoice {
                Button("Email") { sendEmail(r) }
                Button("GitHub") {
                    if let url = URL(string: ZoneReports.issueUrl(r, appVersion: appVersion)) {
                        UIApplication.shared.open(url)
                        done()
                    }
                }
            }
        } message: {
            Text(sendSteps)
        }
        .confirmationDialog(original.map { "Delete \($0.name) from your zone list? Nothing is sent." } ?? "", isPresented: $confirmRemoveSave, titleVisibility: .visible) {
            Button("Delete", role: .destructive) {
                if let o = original { store.delete(o.id) }
                dismiss()
            }
        }
        .alert(moveSuggestion.map { "You took this photo \($0.meters) m from camera \($0.index + 1). Move camera \($0.index + 1) to where you are?" } ?? "",
               isPresented: Binding(get: { moveSuggestion != nil }, set: { if !$0 { moveSuggestion = nil } })) {
            Button("Move it") {
                if let m = moveSuggestion { setCameraLine(m.index, m.point) }
            }
            Button("Keep", role: .cancel) {}
        }
        .alert(message ?? "", isPresented: Binding(get: { message != nil }, set: { if !$0 { message = nil } })) {
            Button("OK", role: .cancel) {}
        }
        .overlay {
            if let busy {
                ProgressView(busy).padding().background(.regularMaterial, in: RoundedRectangle(cornerRadius: 12))
            }
        }
    }

    struct MailItem: Identifiable {
        let report: ZoneReport
        var id: String { report.zone.id + report.kind.label }
    }

    private func changeLink(_ label: String, _ c: EditTarget.Change, _ z: Zone) -> some View {
        Button(label) {
            router.path.removeLast()
            router.path.append(.edit(EditTarget(zoneId: z.id, change: c)))
        }
    }

    private var title: String {
        switch change {
        case .speed: return "Speed limit changed"
        case .position: return "Camera in another place"
        case .removed: return "Cameras are gone"
        case .confirm: return "Estimate is right"
        case nil: return original != nil ? "Edit zone" : "New zone"
        }
    }

    private var intro: String {
        if let p = pending {
            return "Recorded while driving: camera 1 and camera 2 and \(Int(ZoneReports.length(p.track))) m of road in between. Add the name and the speed limit. Then save the zone or send the zone to the moderator so it can go in the built-in list for everyone. Photos of both cameras and the sign help the moderator approve it."
        }
        switch change {
        case .speed: return "Enter the new speed limit and take a photo of the speed sign."
        case .position: return "Stand where the camera really is and take a photo of it: the app offers to move the camera to that spot. You can also edit the lines by hand."
        case .removed: return "Take a photo where the cameras used to be, so the moderator can see they are gone."
        case .confirm: return "This zone's end camera was estimated. Take a photo at each camera; correct a camera's position if it is somewhere else."
        case nil:
            return original != nil ? "Tap Save to keep your changes in your zone list."
                : "Enter the zone, or take a photo at each camera to fill in its position. Then save the zone or send the zone to the moderator so it can go in the built-in list for everyone."
        }
    }

    private func pt(_ p: GeoPoint) -> String { String(format: "%.6f, %.6f", p.lat, p.lon) }

    private func prefill() {
        guard !loaded else { return }
        loaded = true
        if let id = target.zoneId {
            guard let z = store.zone(id) else {
                message = "This zone is no longer in your list."
                return
            }
            original = z
            if change != nil && !ZoneStore.isShared(z.baseId) {
                message = "This is your own zone: edit it and tap Save."
            }
            name = change == .confirm ? ZoneReports.confirmedName(z.name) : z.name
            limit = String(Int(z.maxSpeedKmh))
            cameras = z.cameras.map(pt).joined(separator: "\n")
            bothWays = z.bidirectional
            length = z.lengthMeters.map { String(Int($0)) } ?? ""
            enabled = z.enabled
            if change == .speed {
                limit = ""
                limitHint = "New speed limit (was \(Int(z.maxSpeedKmh)) km/h)"
            }
        } else if let pid = target.pendingId, let p = reports.find(pid) {
            pending = p
            cameras = pt(p.start.point) + "\n" + pt(p.end.point)
        } else if target.fromDraft {
            // Cameras pasted or shared from OsmAnd.
            cameras = ([store.draftStart, store.draftEnd].compactMap { $0 } + store.draftExtra).map(pt).joined(separator: "\n")
        }
    }

    // MARK: Photos

    private var photoText: String {
        if photos.isEmpty { return "No photos yet." }
        let zone = try? buildZone()
        return photos.sorted { ($0.camera ?? 99) < ($1.camera ?? 99) }.map { p in
            let whereText: String
            if p.point == nil {
                whereText = "no GPS position"
            } else if let d = ZoneReports.photoDistance(p, zone) {
                whereText = d > ZoneReports.photoNearMeters ? "⚠️ \(Int(d)) m from \(p.subject), take it closer" : "✓ \(Int(d)) m from \(p.subject)"
            } else {
                whereText = "✓ position recorded"
            }
            return "\(p.subject.prefix(1).uppercased() + p.subject.dropFirst()): \(whereText)\n   \(p.fileName)"
        }.joined(separator: "\n")
    }

    private func photoTaken(_ image: UIImage, camera: Int?) {
        let time = Int64(Date().timeIntervalSince1970 * 1000)
        busy = "Getting your GPS position for the photo…"
        Task {
            let location = await OneShotLocation.current()
            busy = nil
            if location == nil { message = "No GPS position: the photo is kept without one." }
            let photoName = ReportPhotos.fileName(camera: camera, timeMillis: time)
            let subject = (camera.map { "camera \($0 + 1)" } ?? "speed sign") + " of " + (name.isEmpty ? "new zone" : name)
            let ok = await ReportPhotos.process(image, name: photoName, subject: subject, location: location, timeMillis: time)
            guard ok else {
                message = "The photo could not be saved."
                return
            }
            let point = location.flatMap { try? GeoPoint($0.coordinate.latitude, $0.coordinate.longitude) }
            let photo = ReportPhoto(
                fileName: photoName, camera: camera, point: point,
                accuracyMeters: location.flatMap { $0.horizontalAccuracy >= 0 ? $0.horizontalAccuracy : nil }, timeMillis: time
            )
            photos.removeAll { $0.camera == camera }
            photos.append(photo)
            afterCameraPhoto(photo)
        }
    }

    /// A camera photo can fill in an empty camera line, or move a camera in a position correction.
    private func afterCameraPhoto(_ photo: ReportPhoto) {
        guard let index = photo.camera, let at = photo.point, kind != .removed else { return }
        var lines = ZoneCsv.lines(cameras)
        while lines.count <= index { lines.append("") }
        guard let current = SharedLocation.parse(lines[index]) else {
            setCameraLine(index, at)
            return
        }
        let d = ZoneReports.length([current, at])
        if d < 30 || (change != .position && change != .confirm) { return }
        moveSuggestion = (index, at, Int(d))
    }

    private func setCameraLine(_ index: Int, _ p: GeoPoint) {
        var lines = ZoneCsv.lines(cameras)
        while lines.count <= index { lines.append("") }
        lines[index] = pt(p)
        cameras = lines.joined(separator: "\n").trimmingCharacters(in: .whitespacesAndNewlines)
    }

    // MARK: Save and send

    private func buildZone(id: String? = nil, on: Bool = true) throws -> Zone {
        if kind == .removed, let o = original { return o }
        let points = try ZoneCsv.lines(cameras).filter { !$0.trimmingCharacters(in: .whitespaces).isEmpty }.map { line -> GeoPoint in
            guard let p = SharedLocation.parse(line) else { throw ZoneError("Camera line \"\(line)\" is not latitude, longitude.") }
            return p
        }
        guard points.count >= 2 else { throw ZoneError("A zone needs at least two cameras: take a photo at each, or enter them.") }
        guard let kmh = Double(limit.trimmingCharacters(in: .whitespaces)), kmh > 0 else { throw ZoneError("Enter the speed limit.") }
        let trimmedName = name.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmedName.isEmpty else { throw ZoneError("Give the zone a name: road and place.") }
        let len = Double(length.replacingOccurrences(of: ",", with: ".")).flatMap { $0 > 0 ? $0 : nil }
        return try Zone(
            id: id ?? targetId ?? "report", name: trimmedName, start: points[0], end: points[1], maxSpeedKmh: kmh,
            lengthMeters: len, enabled: on, bidirectional: bothWays, extraCameras: Array(points.dropFirst(2))
        )
    }

    private func save() {
        if kind == .removed {
            confirmRemoveSave = true
            return
        }
        do {
            let zone = try buildZone(id: original?.id ?? store.newId(), on: original != nil ? enabled : true)
            store.upsert(zone)
            if let p = pending { reports.remove(p.id) }
            if target.fromDraft { store.clearDraft() }
            dismiss()
        } catch {
            message = (error as? ZoneError)?.message ?? "The zone is incomplete."
        }
    }

    private var appVersion: String {
        Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String ?? "?"
    }

    private var sendSteps: String {
        var s = "Your email app opens with the report written out"
        s += photos.isEmpty ? "." : " and your \(photos.count) photo(s) attached."
        s += " Check it and tap Send. It goes to the zone list's moderator, who checks reports before they go in the shared list."
        if photos.isEmpty { s += "\n\nYou took no photos. Without them the report may be hard to check." }
        s += "\n\nHave a GitHub account? You can file it there instead; then attach the photos from your photo library yourself."
        return s
    }

    private func send() {
        let zone: Zone
        do { zone = try buildZone() } catch {
            message = (error as? ZoneError)?.message ?? "The report is incomplete."
            return
        }
        let reason: String
        switch change {
        case .speed: reason = "speed limit changed (was \(original.map { String(Int($0.maxSpeedKmh)) } ?? "?") km/h)"
        case .position: reason = "camera in another place"
        case .removed: reason = "cameras are gone"
        case .confirm: reason = "estimated zone confirmed"
        case nil: reason = pending != nil ? "recorded with the one-tap button while driving" : ""
        }
        sendChoice = ZoneReport(
            kind: kind, zone: zone, targetId: targetId, reason: reason, notes: notes,
            photos: photos.sorted { ($0.camera ?? 99) < ($1.camera ?? 99) }, track: pending?.track ?? []
        )
    }

    private func sendEmail(_ report: ZoneReport) {
        if MailView.canSend {
            if report.photos.contains(where: { ReportPhotos.sharedFile($0.fileName) == nil }) {
                message = "Some photos were cleared from the app's cache: attach them from your photo library."
            }
            mail = report
            return
        }
        // No Mail account on the phone: another email app via a mailto link, without attachments.
        var c = URLComponents()
        c.scheme = "mailto"
        c.path = ZoneReports.reportEmail
        c.queryItems = [
            URLQueryItem(name: "subject", value: ZoneReports.emailSubject(report)),
            URLQueryItem(name: "body", value: ZoneReports.emailBody(report, appVersion: appVersion))
        ]
        if let url = c.url {
            UIApplication.shared.open(url) { ok in
                if ok {
                    if !report.photos.isEmpty { message = "Attach the photos from your photo library before you send the email." }
                    done()
                } else {
                    message = "No email app found. Use GitHub instead."
                }
            }
        }
    }

    private func done() {
        if let p = pending { reports.remove(p.id) }
        if target.fromDraft { store.clearDraft() }
        dismiss()
    }
}

/// The phone's position right after a photo: a recent good fix if there is one, otherwise the
/// first good fix within 20 seconds, otherwise the best one seen, or nil.
@MainActor
final class OneShotLocation: NSObject, CLLocationManagerDelegate {
    private let manager = CLLocationManager()
    private var best: CLLocation?
    private var continuation: CheckedContinuation<CLLocation?, Never>?
    private static var running: [OneShotLocation] = []

    static func current() async -> CLLocation? {
        if let l = Tracker.shared.lastLocation ?? CLLocationManager().location,
           -l.timestamp.timeIntervalSinceNow < 20, l.horizontalAccuracy >= 0, l.horizontalAccuracy <= 25 {
            return l
        }
        let one = OneShotLocation()
        running.append(one)
        defer { running.removeAll { $0 === one } }
        return await one.run()
    }

    private func run() async -> CLLocation? {
        await withCheckedContinuation { c in
            continuation = c
            manager.delegate = self
            manager.desiredAccuracy = kCLLocationAccuracyBest
            if manager.authorizationStatus == .notDetermined { manager.requestWhenInUseAuthorization() }
            manager.startUpdatingLocation()
            Task { @MainActor in
                try? await Task.sleep(nanoseconds: 20_000_000_000)
                self.finish()
            }
        }
    }

    private func finish() {
        manager.stopUpdatingLocation()
        continuation?.resume(returning: best)
        continuation = nil
    }

    nonisolated func locationManager(_ manager: CLLocationManager, didUpdateLocations locations: [CLLocation]) {
        Task { @MainActor in
            for l in locations where l.horizontalAccuracy >= 0 {
                if self.best == nil || l.horizontalAccuracy < self.best!.horizontalAccuracy { self.best = l }
                if l.horizontalAccuracy <= 25 { self.finish() }
            }
        }
    }

    nonisolated func locationManager(_ manager: CLLocationManager, didFailWithError error: Error) {}
}
