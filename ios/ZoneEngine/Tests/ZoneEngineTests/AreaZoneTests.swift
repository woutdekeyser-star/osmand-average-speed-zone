import XCTest
@testable import ZoneEngine

/// A village centre with cameras on the four roads in, 500 m from the middle.
final class AreaZoneTests: XCTestCase {
    let village = zone("v", "Village", at(-500, 0), at(500, 0), 30, extra: [at(0, 500), at(0, -500)])

    func drive(_ pts: [(Double, Double)], kmh: Double, t0: Int64 = 0) -> [Fix] {
        let v = kmh / 3.6
        var fixes: [Fix] = []
        var t = t0
        for i in 1..<pts.count {
            let (x0, y0) = pts[i - 1]
            let (x1, y1) = pts[i]
            let d = hypot(x1 - x0, y1 - y0)
            var s = 0.0
            while s < d {
                fixes.append(Fix(timeMillis: t, point: at(x0 + (x1 - x0) * s / d, y0 + (y1 - y0) * s / d), speedMps: v))
                s += v
                t += 1000
            }
        }
        fixes.append(Fix(timeMillis: t, point: at(pts.last!.0, pts.last!.1), speedMps: v))
        return fixes
    }

    func testWestInNorthOut() {
        let events = feed(ZoneTracker([village]), drive([(-800, 0), (0, 0), (0, 800)], kmh: 36))
        XCTAssertEqual(events.entered.count, 1)
        let exit = events.exits.single
        XCTAssertEqual(exit.reason, .completed)
        XCTAssertEqual(exit.averageSpeedKmh, 36, accuracy: 0.5)
        let mid = events.updates[40]
        XCTAssertTrue(mid.distanceRemainingMeters.isNaN)
        XCTAssertEqual(mid.deviationKmh, 6, accuracy: 0.5)
        XCTAssertEqual(mid.advice, .slowDown)
    }

    func testStraightThrough() {
        let exit = feed(ZoneTracker([village]), drive([(800, 0), (-800, 0)], kmh: 25)).exits.single
        XCTAssertEqual(exit.reason, .completed)
        XCTAssertEqual(exit.averageSpeedKmh, 25, accuracy: 0.5)
    }

    func testLeavingBySameCamera() {
        XCTAssertEqual(feed(ZoneTracker([village]), drive([(-800, 0), (-200, 0), (-800, 0)], kmh: 30)).exits.single.reason, .leftZone)
    }

    func testRoadOutsideDoesNotStart() {
        XCTAssertTrue(feed(ZoneTracker([village]), drive([(-1500, 700), (1500, 700)], kmh: 50)).isEmpty)
    }

    func testCamerasInTheMiddleAreRejected() {
        XCTAssertThrowsError(try village.copy(extraCameras: [at(0, 0)]))
    }

    func testCsvKeepsExtraCameras() {
        let back = ZoneCsv.parse(ZoneCsv.write([village]))
        XCTAssertEqual(back.errors, [])
        XCTAssertEqual(back.zones, [village])
        let semi = ZoneCsv.parse("V;51,0;3,99;51,0;4,01;30;;true;v;false;51,005 4,0|50,995 4,0").zones.single
        XCTAssertEqual(semi.cameras.count, 4)
    }
}
