import XCTest
@testable import ZoneEngine

final class ZoneReportTests: XCTestCase {
    let z = zone("osm-1", "N9 Aalter", gp(51.0, 3.4), gp(51.02, 3.4), 70, bidirectional: true)

    func params(_ url: String) -> [String: String] {
        let query = url.split(separator: "?", maxSplits: 1)[1]
        var out: [String: String] = [:]
        for pair in query.split(separator: "&") {
            let kv = pair.split(separator: "=", maxSplits: 1, omittingEmptySubsequences: false)
            out[String(kv[0])] = String(kv[1]).removingPercentEncoding
        }
        return out
    }

    func testPhotoDistance() {
        let near = ReportPhoto(fileName: "a.jpg", camera: 0, point: gp(51.0003, 3.4), accuracyMeters: 5, timeMillis: 0)
        XCTAssertEqual(ZoneReports.photoDistance(near, z)!, 33, accuracy: 1)
        let end = ReportPhoto(fileName: "b.jpg", camera: 1, point: gp(51.0, 3.4), accuracyMeters: 5, timeMillis: 0)
        XCTAssertEqual(ZoneReports.photoDistance(end, z)!, 2224, accuracy: 5)
        XCTAssertNil(ZoneReports.photoDistance(ReportPhoto(fileName: "a", camera: nil, point: near.point, accuracyMeters: nil, timeMillis: 0), z))
        XCTAssertNil(ZoneReports.photoDistance(ReportPhoto(fileName: "a", camera: 0, point: nil, accuracyMeters: nil, timeMillis: 0), z))
    }

    func testSimplify() {
        let straight = (0...100).map { gp(51.0 + Double($0) * 0.0001, 3.4) }
        XCTAssertEqual(ZoneReports.simplify(straight), [straight.first!, straight.last!])
        let corner = (0...50).map { gp(51.0 + Double($0) * 0.0001, 3.4) } + (1...50).map { gp(51.005, 3.4 + Double($0) * 0.0001) }
        let s = ZoneReports.simplify(corner)
        XCTAssertEqual(s.count, 3)
        XCTAssertEqual(s[1], gp(51.005, 3.4))
        XCTAssertEqual(ZoneReports.length(corner), ZoneReports.length(s), accuracy: 1)
    }

    func testIssueUrl() throws {
        let report = ZoneReport(
            kind: .correction, zone: try z.copy(maxSpeedKmh: 50), targetId: "osm-1", reason: "speed limit changed",
            photos: [
                ReportPhoto(fileName: "TC_1_sign.jpg", camera: nil, point: gp(51.001, 3.4), accuracyMeters: 4, timeMillis: 1_765_800_000_000),
                ReportPhoto(fileName: "TC_2_cam1.jpg", camera: 0, point: gp(51.01, 3.4), accuracyMeters: 4, timeMillis: 1_765_800_060_000)
            ],
            track: (0...20).map { gp(51.0 + Double($0) * 0.001, 3.4) }
        )
        let url = ZoneReports.issueUrl(report, appVersion: "0.3.7")
        XCTAssertFalse(url.contains(" "))
        let p = params(url)
        XCTAssertEqual(p["template"], "zone.yml")
        XCTAssertEqual(p["title"], "Correction: N9 Aalter")
        XCTAssertEqual(p["report"], "correction")
        XCTAssertEqual(p["zone_id"], "osm-1")
        XCTAssertEqual(p["maxspeed"], "50")
        XCTAssertEqual(p["bidirectional"], "yes")
        let ev = p["evidence"]!
        XCTAssertTrue(ev.contains("Trajectcontrole app 0.3.7"))
        XCTAssertTrue(ev.contains("Reason: speed limit changed"))
        XCTAssertTrue(ev.contains("TC_1_sign.jpg: speed sign"))
        XCTAssertTrue(ev.contains("1111 m from camera 1 ⚠️ far from the camera"), ev)
        XCTAssertTrue(ev.contains("2223 m by GPS") || ev.contains("2224 m by GPS"), ev)
        XCTAssertTrue(ev.contains("Track (2 points)"), ev)
        XCTAssertTrue(ev.contains("taken 2025-12-15 12:00:00 UTC"), ev)
    }

    func testNewZoneAndEstimateNames() throws {
        let p = params(ZoneReports.issueUrl(ZoneReport(kind: .new, zone: z), appVersion: "x"))
        XCTAssertNil(p["zone_id"])
        XCTAssertEqual(p["report"], "new zone")
        XCTAssertTrue(p["evidence"]!.contains("Photos: none"))
        XCTAssertEqual(ZoneReports.confirmedName("N36 Roeselare (estimate)"), "N36 Roeselare")
        XCTAssertTrue(ZoneReports.isEstimate(z.with(name: "A (estimate)")))
        XCTAssertEqual(ZoneReports.confirmedName("A11 - Brugge - richting noordoost - estimate"), "A11 - Brugge - richting noordoost")
        XCTAssertTrue(ZoneReports.isEstimate(z.with(id: "man-est-a011")))
        XCTAssertFalse(ZoneReports.isEstimate(z))
    }

    func testEmail() throws {
        let report = ZoneReport(
            kind: .correction, zone: try z.copy(maxSpeedKmh: 50), targetId: "osm-1", reason: "speed limit changed",
            notes: "New signs since last week",
            photos: [ReportPhoto(fileName: "TC_1_sign.jpg", camera: nil, point: gp(51.001, 3.4), accuracyMeters: 4, timeMillis: 0)]
        )
        XCTAssertEqual(ZoneReports.emailSubject(report), "Trajectcontrole report: correction, N9 Aalter")
        let body = ZoneReports.emailBody(report, appVersion: "0.3.9")
        XCTAssertTrue(body.contains("(speed limit changed)"), body)
        XCTAssertTrue(body.contains("Zone id: osm-1\nZone: N9 Aalter\nSpeed limit: 50 km/h\nBoth directions: yes\n"), body)
        XCTAssertTrue(body.contains("1. 51.0, 3.4  https://www.openstreetmap.org/?mlat=51.0&mlon=3.4"), body)
        XCTAssertTrue(body.contains("Notes: New signs since last week"))
        XCTAssertTrue(body.contains("TC_1_sign.jpg: speed sign"))
        XCTAssertTrue(body.contains("The 1 photo(s) are attached"))
        XCTAssertTrue(body.contains("https://github.com/\(ZoneReports.repo)/issues/new?template=zone.yml"))
        let gone = ZoneReports.emailBody(ZoneReport(kind: .removed, zone: z, targetId: "osm-1"), appVersion: "x")
        XCTAssertTrue(gone.contains("cameras of a trajectcontrole"))
        XCTAssertFalse(gone.contains("Speed limit"))
    }

    func testReportAddressIsStoredEncoded() {
        let address = ZoneReports.reportEmail
        XCTAssertNotNil(address.range(of: #"^[^@\s]+@[^@\s]+\.[a-z]+$"#, options: .regularExpression))
        XCTAssertEqual(ZoneReports.decodeAddress(ZoneReports.encodeAddress(address)), address)
        XCTAssertFalse(ZoneReports.encodeAddress(address).contains("@"))
    }
}
