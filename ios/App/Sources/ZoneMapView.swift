import MapKit
import SwiftUI
import ZoneEngine

/// All zones on an OpenStreetMap map, view only. Tap a zone to open its edit zone screen.
/// Opened only from a Show map button, so no map tiles are downloaded until the user asks.
struct ZoneMapView: View {
    let focusId: String?
    @EnvironmentObject var store: ZoneStore
    @EnvironmentObject var router: Router

    var body: some View {
        ZStack(alignment: .top) {
            ZoneMap(zones: store.zones, focusId: focusId) { id in
                router.path.append(.edit(EditTarget(zoneId: id, fromMap: true)))
            }
            .ignoresSafeArea(edges: .bottom)
            Text("Tap a zone to open it. Orange dashed: estimate. Grey: switched off.")
                .font(.footnote)
                .padding(.horizontal, 8).padding(.vertical, 4)
                .frame(maxWidth: .infinity)
                .background(Color.white.opacity(0.86))
                .foregroundStyle(Color(red: 29 / 255, green: 36 / 255, blue: 48 / 255))
        }
        .navigationTitle("Zone map")
        .navigationBarTitleDisplayMode(.inline)
    }
}

private final class ZoneLine: MKPolyline {
    var zoneId = ""
    var color = UIColor.black
    var dash: [NSNumber]?
    var selected = false
    var off = false
}

private final class ZoneArea: MKPolygon {
    var zoneId = ""
    var color = UIColor.black
    var dash: [NSNumber]?
    var selected = false
}

struct ZoneMap: UIViewRepresentable {
    let zones: [Zone]
    let focusId: String?
    let onTap: (String) -> Void

    static let zoneColor = UIColor(red: 36 / 255, green: 50 / 255, blue: 74 / 255, alpha: 1)
    static let selectedColor = UIColor(red: 31 / 255, green: 111 / 255, blue: 235 / 255, alpha: 1)
    static let estimateColor = UIColor(red: 224 / 255, green: 122 / 255, blue: 0, alpha: 1)
    static let offColor = UIColor(red: 160 / 255, green: 168 / 255, blue: 182 / 255, alpha: 1)

    func makeCoordinator() -> Coordinator { Coordinator(self) }

    func makeUIView(context: Context) -> MKMapView {
        let map = MKMapView()
        map.delegate = context.coordinator
        // OpenStreetMap tiles, as in the Android app. They load only while this map is open.
        let tiles = MKTileOverlay(urlTemplate: "https://tile.openstreetmap.org/{z}/{x}/{y}.png")
        tiles.canReplaceMapContent = true
        tiles.maximumZ = 19
        map.addOverlay(tiles, level: .aboveLabels)
        map.showsUserLocation = true
        map.pointOfInterestFilter = .excludingAll
        map.addGestureRecognizer(UITapGestureRecognizer(target: context.coordinator, action: #selector(Coordinator.tapped(_:))))
        let credit = UILabel()
        credit.text = " © OpenStreetMap contributors "
        credit.font = .systemFont(ofSize: 11)
        credit.backgroundColor = UIColor.white.withAlphaComponent(0.8)
        credit.translatesAutoresizingMaskIntoConstraints = false
        map.addSubview(credit)
        NSLayoutConstraint.activate([
            credit.trailingAnchor.constraint(equalTo: map.safeAreaLayoutGuide.trailingAnchor, constant: -4),
            credit.bottomAnchor.constraint(equalTo: map.safeAreaLayoutGuide.bottomAnchor, constant: -4)
        ])
        context.coordinator.selectedId = focusId
        draw(map, context.coordinator)
        zoomTo(map, zones.first { $0.id == focusId })
        return map
    }

    func updateUIView(_ map: MKMapView, context: Context) {
        context.coordinator.parent = self
        draw(map, context.coordinator)
    }

    /// A section zone as a line from start to end; a village zone as a ring through its cameras.
    static func outline(_ z: Zone) -> [CLLocationCoordinate2D] {
        if !z.isArea { return [z.start, z.end].map { CLLocationCoordinate2D(latitude: $0.lat, longitude: $0.lon) } }
        let lat = z.cameras.map(\.lat).reduce(0, +) / Double(z.cameras.count)
        let lon = z.cameras.map(\.lon).reduce(0, +) / Double(z.cameras.count)
        let ring = z.cameras.sorted { atan2($0.lat - lat, $0.lon - lon) < atan2($1.lat - lat, $1.lon - lon) }
        return (ring + [ring[0]]).map { CLLocationCoordinate2D(latitude: $0.lat, longitude: $0.lon) }
    }

    func draw(_ map: MKMapView, _ c: Coordinator) {
        map.removeOverlays(map.overlays.filter { $0 is ZoneLine || $0 is ZoneArea })
        let selected = zones.filter { $0.id == c.selectedId }
        for z in zones.filter({ $0.id != c.selectedId }) + selected {
            let isSel = z.id == c.selectedId
            let estimate = ZoneReports.isEstimate(z)
            let color: UIColor = isSel ? (estimate ? Self.estimateColor : Self.selectedColor)
                : (!z.enabled ? Self.offColor : (estimate ? Self.estimateColor : Self.zoneColor))
            let dash: [NSNumber]? = estimate ? [10, 6] : (!z.enabled ? [4, 6] : nil)
            var pts = Self.outline(z)
            if z.isArea {
                let a = ZoneArea(coordinates: &pts, count: pts.count)
                a.zoneId = z.id; a.color = color; a.dash = dash; a.selected = isSel
                map.addOverlay(a, level: .aboveLabels)
            } else {
                let l = ZoneLine(coordinates: &pts, count: pts.count)
                l.zoneId = z.id; l.color = color; l.dash = dash; l.selected = isSel; l.off = !z.enabled
                map.addOverlay(l, level: .aboveLabels)
            }
        }
    }

    func zoomTo(_ map: MKMapView, _ zone: Zone?) {
        let pts = zone.map(Self.outline) ?? zones.flatMap(\.cameras).map { CLLocationCoordinate2D(latitude: $0.lat, longitude: $0.lon) }
        guard !pts.isEmpty else {
            // No zones at all: show Flanders.
            map.setRegion(MKCoordinateRegion(center: .init(latitude: 51.0, longitude: 4.3), span: .init(latitudeDelta: 1.2, longitudeDelta: 2.4)), animated: false)
            return
        }
        var rect = MKMapRect.null
        for p in pts { rect = rect.union(MKMapRect(origin: MKMapPoint(p), size: MKMapSize(width: 1, height: 1))) }
        let minSide = zone == nil ? 0.0 : 1500.0 // at most about zoom 17 for one zone
        if rect.size.width < minSide || rect.size.height < minSide {
            rect = rect.insetBy(dx: -(minSide - rect.size.width) / 2, dy: -(minSide - rect.size.height) / 2)
        }
        map.setVisibleMapRect(rect, edgePadding: UIEdgeInsets(top: 60, left: 48, bottom: 48, right: 48), animated: false)
    }

    final class Coordinator: NSObject, MKMapViewDelegate {
        var parent: ZoneMap
        var selectedId: String?

        init(_ parent: ZoneMap) { self.parent = parent }

        func mapView(_ mapView: MKMapView, rendererFor overlay: MKOverlay) -> MKOverlayRenderer {
            if let t = overlay as? MKTileOverlay { return MKTileOverlayRenderer(tileOverlay: t) }
            if let l = overlay as? ZoneLine {
                let r = MKPolylineRenderer(polyline: l)
                r.strokeColor = l.color.withAlphaComponent(l.off && !l.selected ? 0.6 : 0.86)
                r.lineWidth = l.selected ? 6 : 4
                r.lineCap = .round
                r.lineDashPattern = l.dash
                return r
            }
            if let a = overlay as? ZoneArea {
                let r = MKPolygonRenderer(polygon: a)
                r.strokeColor = a.color.withAlphaComponent(0.86)
                r.fillColor = a.color.withAlphaComponent(a.selected ? 0.2 : 0.1)
                r.lineWidth = a.selected ? 6 : 4
                r.lineDashPattern = a.dash
                return r
            }
            return MKOverlayRenderer(overlay: overlay)
        }

        /// Opens the zone nearest to the tap, within a finger's width; a tap inside a village
        /// zone counts as on it.
        @objc func tapped(_ g: UITapGestureRecognizer) {
            guard let map = g.view as? MKMapView else { return }
            let tap = g.location(in: map)
            let tolerance: CGFloat = 24
            var best: (String, CGFloat)?
            for z in parent.zones {
                let ring = ZoneMap.outline(z).map { map.convert($0, toPointTo: map) }
                var inside = false
                for i in 0..<(ring.count - 1) {
                    let d = Self.segmentDistance(tap, ring[i], ring[i + 1])
                    if best == nil || d < best!.1 { best = (z.id, d) }
                    let a = ring[i], b = ring[i + 1]
                    if (a.y > tap.y) != (b.y > tap.y) && tap.x < a.x + (b.x - a.x) * (tap.y - a.y) / (b.y - a.y) { inside.toggle() }
                }
                if z.isArea && inside && (best == nil || best!.1 > tolerance) { best = (z.id, tolerance) }
            }
            guard let best, best.1 <= tolerance else { return }
            selectedId = best.0
            parent.draw(map, self)
            parent.onTap(best.0)
        }

        static func segmentDistance(_ p: CGPoint, _ a: CGPoint, _ b: CGPoint) -> CGFloat {
            let dx = b.x - a.x, dy = b.y - a.y
            let len2 = dx * dx + dy * dy
            let t = len2 == 0 ? 0 : min(max(((p.x - a.x) * dx + (p.y - a.y) * dy) / len2, 0), 1)
            return hypot(p.x - (a.x + t * dx), p.y - (a.y + t * dy))
        }
    }
}
