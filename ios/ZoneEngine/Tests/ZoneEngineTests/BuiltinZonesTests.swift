import XCTest
@testable import ZoneEngine

final class BuiltinZonesTests: XCTestCase {
    func z(_ id: String, _ limit: Double = 70, enabled: Bool = true) -> Zone {
        zone(id, "Zone \(id)", gp(51.0, 4.0), gp(51.01, 4.0), limit, enabled: enabled)
    }

    func testFirstStart() {
        XCTAssertEqual(BuiltinZones.merge(stored: [z("z1")], builtin: [z("osm-1"), z("awv-n18")], state: .init()).map(\.id), ["z1", "osm-1", "awv-n18"])
    }

    func testUpdateKeepsOnOff() {
        let merged = BuiltinZones.merge(stored: [z("osm-1", 70, enabled: false), z("z1")], builtin: [z("osm-1", 50)], state: .init())
        let o = merged.first { $0.id == "osm-1" }!
        XCTAssertEqual(o.maxSpeedKmh, 50)
        XCTAssertFalse(o.enabled)
        XCTAssertEqual(Set(merged.map(\.id)), ["z1", "osm-1"])
    }

    func testDeletedStaysDeleted() {
        XCTAssertEqual(BuiltinZones.merge(stored: [], builtin: [z("osm-1"), z("osm-2")], state: .init(deleted: ["osm-1"])).map(\.id), ["osm-2"])
    }

    func testEditedKept() {
        XCTAssertEqual(BuiltinZones.merge(stored: [z("osm-1", 60)], builtin: [z("osm-1", 70)], state: .init(customized: ["osm-1"])).single.maxSpeedKmh, 60)
    }

    func testNoLongerShipped() {
        XCTAssertEqual(BuiltinZones.merge(stored: [z("osm-old"), z("awv-mine")], builtin: [], state: .init(customized: ["awv-mine"])).map(\.id), ["awv-mine"])
    }

    func testOnOffIsNotCustomization() throws {
        let o = z("osm-1")
        XCTAssertFalse(BuiltinZones.isCustomized(original: o, edited: o.with(enabled: false)))
        XCTAssertTrue(BuiltinZones.isCustomized(original: o, edited: try o.copy(maxSpeedKmh: 50)))
    }

    /// The iPhone app ships the very file the Android app ships.
    func testShippedFileParses() throws {
        let url = URL(fileURLWithPath: #filePath)
            .deletingLastPathComponent().deletingLastPathComponent().deletingLastPathComponent()
            .deletingLastPathComponent().deletingLastPathComponent()
            .appendingPathComponent("app/src/main/assets/builtin-zones.csv")
        let r = ZoneCsv.parse(try String(contentsOf: url, encoding: .utf8))
        XCTAssertEqual(r.errors, [])
        XCTAssertGreaterThan(r.zones.count, 100)
        XCTAssertTrue(r.zones.allSatisfy { BuiltinZones.isBuiltin($0.id) })
        XCTAssertEqual(Set(r.zones.map(\.id)).count, r.zones.count)
        XCTAssertTrue(r.zones.allSatisfy { (20.0...120.0).contains($0.maxSpeedKmh) })
    }
}
