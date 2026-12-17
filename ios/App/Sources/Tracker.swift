import AudioToolbox
import CoreLocation
import Foundation
import UIKit
import ZoneEngine

/// Reads GPS once a second, runs the zone engine and shows the result: on the app screen, in the
/// Live Activity (Lock Screen, Dynamic Island, CarPlay dashboard) and in the floating
/// picture-in-picture arrow. The iPhone's counterpart of TrackingService in the Android app.
///
/// It also records one-tap zone reports: "Camera here" (in the Live Activity or on the app screen)
/// saves the current position as the first camera, a second tap the last camera, with the GPS
/// track in between. The report is finished later on the edit zone screen.
@MainActor
final class Tracker: NSObject, ObservableObject, CLLocationManagerDelegate {
    static let shared = Tracker()

    @Published private(set) var isRunning = false
    @Published private(set) var display: DisplayState = Display.idle()
    @Published private(set) var activeZone: Zone?
    @Published private(set) var title = "Not monitoring."
    @Published private(set) var detail: String?
    @Published private(set) var authorization: CLAuthorizationStatus = .notDetermined
    /// A short message after a tap on Camera here, shown on the app screen.
    @Published var feedbackMessage: String?

    private let manager = CLLocationManager()
    private var tracker = ZoneTracker([])
    private var lastFixMillis: Int64 = 0
    private var summary: String?
    private(set) var lastLocation: CLLocation?
    private var tapWaitingForFix = false
    private var reportTrack: [GeoPoint] = []
    private var startWhenAuthorized = false

    private static let gpsGapMillis: Int64 = 30_000
    private static let freshFixSeconds = 5.0
    private static let trackStepMeters = 10.0
    private static let minZoneMeters = 100.0

    override private init() {
        super.init()
        manager.delegate = self
        manager.activityType = .automotiveNavigation
        manager.desiredAccuracy = kCLLocationAccuracyBestForNavigation
        manager.distanceFilter = kCLDistanceFilterNone
        manager.pausesLocationUpdatesAutomatically = false
        authorization = manager.authorizationStatus
    }

    // MARK: Monitoring

    func start() {
        if isRunning { return }
        switch manager.authorizationStatus {
        case .notDetermined:
            startWhenAuthorized = true
            manager.requestWhenInUseAuthorization()
            return
        case .denied, .restricted:
            title = "Location access is off. Allow it in Settings, Trajectcontrole, Location."
            return
        default:
            break
        }
        tracker = ZoneTracker(ZoneStore.shared.zones)
        if let start = ReportStore.shared.recordingStart { reportTrack = [start.point] }
        // Keeps GPS running while OsmAnd is on screen; the blue pill in the status bar shows it.
        manager.allowsBackgroundLocationUpdates = true
        manager.showsBackgroundLocationIndicator = true
        manager.startUpdatingLocation()
        isRunning = true
        title = "Waiting for GPS"
        detail = nil
        LiveArrow.shared.start(state: liveState())
        PiPArrow.shared.update(over: nil, label: "")
    }

    func stop() {
        guard isRunning else { return }
        manager.stopUpdatingLocation()
        manager.allowsBackgroundLocationUpdates = false
        isRunning = false
        tracker.reset()
        lastFixMillis = 0
        activeZone = nil
        display = Display.idle()
        title = "Not monitoring."
        detail = nil
        LiveArrow.shared.stop()
        PiPArrow.shared.update(over: nil, label: "")
    }

    func zonesChanged(_ zones: [Zone]) {
        tracker.setZones(zones)
    }

    nonisolated func locationManagerDidChangeAuthorization(_ manager: CLLocationManager) {
        Task { @MainActor in
            self.authorization = self.manager.authorizationStatus
            if self.startWhenAuthorized && self.authorization != .notDetermined {
                self.startWhenAuthorized = false
                self.start()
            }
        }
    }

    nonisolated func locationManager(_ manager: CLLocationManager, didUpdateLocations locations: [CLLocation]) {
        Task { @MainActor in
            for l in locations { self.onLocation(l) }
        }
    }

    nonisolated func locationManager(_ manager: CLLocationManager, didFailWithError error: Error) {}

    private func onLocation(_ location: CLLocation) {
        guard location.horizontalAccuracy >= 0,
              let point = try? GeoPoint(location.coordinate.latitude, location.coordinate.longitude) else { return }
        lastLocation = location
        if tapWaitingForFix {
            tapWaitingForFix = false
            cameraHere(at: location)
        } else if ReportStore.shared.recordingStart != nil {
            if let last = reportTrack.last {
                if ZoneReports.length([last, point]) >= Tracker.trackStepMeters { reportTrack.append(point) }
            } else {
                reportTrack.append(point)
            }
        }
        guard isRunning else { return }
        let time = Int64(location.timestamp.timeIntervalSince1970 * 1000)
        // A long gap means the previous fix says nothing about how we got here.
        if lastFixMillis != 0 && time - lastFixMillis > Tracker.gpsGapMillis { tracker.reset() }
        lastFixMillis = time
        handle(Fix(timeMillis: time, point: point, speedMps: location.speed >= 0 ? location.speed : nil))
    }

    private func handle(_ fix: Fix) {
        var state: DisplayState?
        for event in tracker.onFix(fix) {
            switch event {
            case .entered: summary = nil
            case .update(let status): state = Display.of(status)
            case .exited(let exit):
                summary = Display.finished(exit)
                state = Display.idle()
            }
        }
        activeZone = tracker.activeZone
        if state == nil && tracker.activeZone == nil { state = Display.idle() }
        guard let s = state else { return }
        display = s
        if let zone = tracker.activeZone {
            let glyph = s.overLimit == true ? Display.arrowDown : Display.arrowUp
            title = "\(zone.name): \(glyph) \(s.arrow.value) \(s.arrow.caption)"
            detail = "Average \(s.average.value) km/h, limit \(s.limit.value)"
        } else {
            title = summary ?? "No zone"
            detail = nil
        }
        LiveArrow.shared.update(liveState())
        PiPArrow.shared.update(over: s.overLimit, label: s.deviationLabel)
    }

    func liveState() -> ArrowAttributes.ContentState {
        let zone = activeZone
        return ArrowAttributes.ContentState(
            overLimit: zone == nil ? nil : display.overLimit,
            label: display.arrow.value,
            caption: zone == nil ? (isRunning ? (summary ?? "Monitoring, no zone") : "Not monitoring") : display.arrow.caption,
            zoneName: zone?.name ?? "",
            detail: zone == nil ? "" : "Average \(display.average.value) km/h, limit \(display.limit.value)",
            reportStatus: reportStatus
        )
    }

    // MARK: One-tap zone report

    /// Short state of the one-tap report, for the Live Activity and the app screen.
    var reportStatus: String? {
        if tapWaitingForFix { return "waiting for GPS" }
        if ReportStore.shared.recordingStart != nil { return "camera 1 saved" }
        return nil
    }

    /// One tap on "Camera here": starts monitoring first if needed.
    func cameraHere() {
        if !isRunning { start() }
        if let loc = lastLocation, -loc.timestamp.timeIntervalSinceNow < Tracker.freshFixSeconds {
            cameraHere(at: loc)
        } else {
            tapWaitingForFix = true
            manager.startUpdatingLocation()
            feedback("Waiting for GPS: the camera is saved at the next position fix.", ok: false)
        }
    }

    func cancelReport() {
        ReportStore.shared.recordingStart = nil
        reportTrack = []
        tapWaitingForFix = false
        feedback("Camera report cancelled.", ok: false)
    }

    private func cameraHere(at location: CLLocation) {
        guard let p = try? GeoPoint(location.coordinate.latitude, location.coordinate.longitude) else { return }
        let tap = ReportStore.Tap(
            point: p,
            accuracyMeters: location.horizontalAccuracy >= 0 ? location.horizontalAccuracy : nil,
            timeMillis: Int64(Date().timeIntervalSince1970 * 1000)
        )
        let reports = ReportStore.shared
        guard let start = reports.recordingStart else {
            reports.recordingStart = tap
            reportTrack = [tap.point]
            feedback("First camera saved. Tap Camera here again at the last camera.", ok: true)
            return
        }
        if ZoneReports.length([start.point, tap.point]) < Tracker.minZoneMeters {
            feedback("Still close to the first camera. Tap again at the last camera, or cancel.", ok: false)
            return
        }
        reportTrack.append(tap.point)
        reports.add(ReportStore.Pending(
            id: "r" + String(Int64(Date().timeIntervalSince1970 * 1000), radix: 36),
            start: start, end: tap, track: reportTrack
        ))
        reports.recordingStart = nil
        reportTrack = []
        feedback("Zone report saved. When you're parked, finish it in the app: speed limit and photos.", ok: true)
    }

    /// A short sound and a vibration, so the driver knows the tap worked without looking.
    private func feedback(_ message: String, ok: Bool) {
        AudioServicesPlaySystemSound(ok ? 1057 : 1053)
        UINotificationFeedbackGenerator().notificationOccurred(ok ? .success : .warning)
        feedbackMessage = message
        objectWillChange.send()
        LiveArrow.shared.update(liveState())
    }
}
