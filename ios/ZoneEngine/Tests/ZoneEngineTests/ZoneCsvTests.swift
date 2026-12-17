import XCTest
@testable import ZoneEngine

final class ZoneCsvTests: XCTestCase {
    func testSemicolonInQuotedName() {
        let z = zone("z1", "Leest; Mechelen", gp(51.03, 4.42), gp(51.04, 4.43), 50)
        let r = ZoneCsv.parse(ZoneCsv.write([z]))
        XCTAssertEqual(r.errors, [])
        XCTAssertEqual(r.zones, [z])
    }

    func testMinimalLines() {
        let r = ZoneCsv.parse("""
        name,start_lat,start_lon,end_lat,end_lon,maxspeed
        # E40 near Ghent
        E40 Wetteren,51.0,3.9,51.01,3.95,120
        "N9, Aalter",51.08,3.44,51.09,3.47,70
        """)
        XCTAssertEqual(r.errors, [])
        XCTAssertEqual(r.zones.count, 2)
        let n9 = r.zones[1]
        XCTAssertEqual(n9.name, "N9, Aalter")
        XCTAssertEqual(n9.maxSpeedKmh, 70)
        XCTAssertNil(n9.lengthMeters)
        XCTAssertTrue(n9.enabled)
        XCTAssertEqual(r.zones.map(\.id), ["zone-1", "zone-2"])
    }

    func testSemicolonDecimalCommas() {
        let r = ZoneCsv.parse("R4 Gent;51,05;3,72;51,06;3,75;70;2100,5;nee")
        XCTAssertEqual(r.errors, [])
        let z = r.zones.single
        XCTAssertEqual(z.start, gp(51.05, 3.72))
        XCTAssertEqual(z.lengthMeters, 2100.5)
        XCTAssertFalse(z.enabled)
        XCTAssertFalse(z.bidirectional)
    }

    func testBidirectionalColumn() {
        XCTAssertTrue(ZoneCsv.parse("A,51,4,51.1,4.1,70,,true,a,yes").zones.single.bidirectional)
    }

    func testBadLines() {
        let r = ZoneCsv.parse("A,51,4,51.1,4.1,70\nB,abc,4,51,4,70\nC,51,4\nD,51,4,51.1,4.1,0")
        XCTAssertEqual(r.zones.map(\.name), ["A"])
        XCTAssertEqual(r.errors.count, 3)
        XCTAssertTrue(r.errors[0].hasPrefix("line 2"), r.errors[0])
    }

    func testRoundTrip() {
        let zones = [
            zone("a", "Plain", gp(51.0, 4.0), gp(51.01, 4.02), 70),
            zone("b", "With \"quotes\", comma", gp(50.5, 5.5), gp(50.51, 5.52), 90, length: 1234.5, enabled: false, bidirectional: true)
        ]
        let back = ZoneCsv.parse(ZoneCsv.write(zones))
        XCTAssertEqual(back.errors, [])
        XCTAssertEqual(back.zones, zones)
    }

    func testDuplicateIds() {
        XCTAssertEqual(Set(ZoneCsv.parse("A,51,4,51.1,4.1,70,,true,x\nB,51,4,51.1,4.1,70,,true,x").zones.map(\.id)).count, 2)
    }

    func testHeaderAfterComments() {
        let r = ZoneCsv.parse("# a comment\n\n\(ZoneCsv.header)\nA,51.0,4.0,51.01,4.0,70\n")
        XCTAssertEqual(r.errors, [])
        XCTAssertEqual(r.zones.count, 1)
    }

    func testEstimateColumn() {
        let r = ZoneCsv.parse("\(ZoneCsv.header),estimate\nA (estimate),51.0,4.0,51.01,4.0,70,1100,true,man-est-a,true,,true\n")
        XCTAssertEqual(r.errors, [])
        XCTAssertEqual(r.zones.single.id, "man-est-a")
        XCTAssertTrue(r.zones.single.bidirectional)
    }

    /// The Android app writes the same file: what Kotlin writes, Swift reads, and the other way round.
    func testWritesTheSameTextAsTheAndroidApp() {
        let z = zone("osm-1", "N9 Aalter", gp(51.0, 3.4), gp(51.02, 3.4123), 70, length: 2100, bidirectional: true)
        XCTAssertEqual(ZoneCsv.write([z]), ZoneCsv.header + "\nN9 Aalter,51.0,3.4,51.02,3.4123,70,2100,true,osm-1,true,\n")
    }
}
