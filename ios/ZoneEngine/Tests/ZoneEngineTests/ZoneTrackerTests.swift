import XCTest
@testable import ZoneEngine

/// Same simulated drives as ZoneTrackerTest in the Kotlin engine.
final class ZoneTrackerTests: XCTestCase {
    let z = zone("e40", "E40 test", at(500), at(2500), 70)

    func drive(_ fromX: Double, _ toX: Double, interval: Double = 1.0, y: Double = 0.0,
               startMillis: Int64 = 1_000_000, kmhAt: (Double) -> Double) -> [Fix] {
        let dir = toX >= fromX ? 1.0 : -1.0
        var fixes: [Fix] = []
        var x = fromX
        var t = 0.0
        while (toX - x) * dir > 0 {
            let v = kmhAt(x) / 3.6
            fixes.append(Fix(timeMillis: startMillis + Int64(t * 1000), point: at(x, y), speedMps: v))
            x += dir * v * interval
            t += interval
        }
        fixes.append(Fix(timeMillis: startMillis + Int64(t * 1000), point: at(x, y), speedMps: kmhAt(x) / 3.6))
        return fixes
    }

    func testSteadyDriveUnderTheLimit() {
        let events = feed(ZoneTracker([z]), drive(0, 3000) { _ in 60 })
        guard case .entered = events.first else { return XCTFail("first event is not Entered") }
        XCTAssertEqual(events.exits.count, 1)
        let exit = events.exits[0]
        XCTAssertEqual(exit.reason, .completed)
        XCTAssertEqual(exit.averageSpeedKmh, 60, accuracy: 0.3)
        XCTAssertEqual(exit.elapsedSeconds, 2000 / (60 / 3.6), accuracy: 0.2)
        let mid = events.updates[events.updates.count / 2]
        XCTAssertEqual(mid.averageSpeedKmh, 60, accuracy: 0.3)
        XCTAssertEqual(mid.deviationKmh, -10, accuracy: 0.3)
        XCTAssertEqual(mid.advice, .speedUp)
        XCTAssertEqual(mid.targetSpeedKmh, 70, accuracy: 0.01)
    }

    func testSteadyDriveOverTheLimit() {
        let events = feed(ZoneTracker([z]), drive(0, 3000) { _ in 80 })
        let mid = events.updates[events.updates.count / 2]
        XCTAssertEqual(mid.advice, .slowDown)
        XCTAssertEqual(mid.deviationKmh, 10, accuracy: 0.3)
        XCTAssertEqual(mid.deviationPercent, 100.0 * 10 / 70, accuracy: 0.5)
        XCTAssertLessThan(mid.targetSpeedKmh, 70)
        XCTAssertEqual(events.exits.single.averageSpeedKmh, 80, accuracy: 0.3)
    }

    func testTargetCompensatesForFastFirstHalf() {
        let events = feed(ZoneTracker([z]), drive(0, 3000) { $0 < 1500 ? 90 : 50 })
        let halfway = events.updates.last { $0.distanceDrivenMeters < 1000 }!
        XCTAssertEqual(halfway.targetSpeedKmh, 57.3, accuracy: 1.0)
        XCTAssertEqual(halfway.averageSpeedKmh, 90, accuracy: 0.5)
        XCTAssertEqual(halfway.advice, .slowDown)
        XCTAssertEqual(events.updates.last!.advice, .speedUp)
        XCTAssertLessThan(events.exits.single.averageSpeedKmh, 70)
    }

    func testUncappedTargetAfterSlowStart() {
        let slow = drive(0, 3000) { $0 < 1500 ? 40 : 70 }
        let capped = feed(ZoneTracker([z]), slow).updates.first { $0.distanceDrivenMeters > 1000 }!
        let uncapped = feed(ZoneTracker([z], config: TrackerConfig(capTargetAtLimit: false)), slow).updates.first { $0.distanceDrivenMeters > 1000 }!
        XCTAssertEqual(capped.targetSpeedKmh, 70, accuracy: 0.01)
        XCTAssertGreaterThan(uncapped.targetSpeedKmh, 100)
    }

    func testProjectedAverage() {
        XCTAssertEqual(feed(ZoneTracker([z]), drive(0, 3000) { _ in 75 }).updates[30].projectedAverageKmh, 75, accuracy: 0.5)
    }

    func testOppositeDirectionNeverStarts() {
        XCTAssertTrue(feed(ZoneTracker([z]), drive(3000, 0) { _ in 70 }).isEmpty)
    }

    func testParallelRoadDoesNotStart() {
        XCTAssertTrue(feed(ZoneTracker([z]), drive(0, 3000, y: 100) { _ in 70 }).isEmpty)
    }

    func testDisabledZonesAreIgnored() {
        XCTAssertTrue(feed(ZoneTracker([z.with(enabled: false)]), drive(0, 3000) { _ in 70 }).isEmpty)
    }

    func testTurningOffEndsAsLeft() {
        let tracker = ZoneTracker([z])
        let east = drive(0, 1500) { _ in 70 }
        let last = east.last!
        let north = (1...60).map { i in Fix(timeMillis: last.timeMillis + Int64(i) * 1000, point: at(1500, Double(i) * 19.4), speedMps: 19.4) }
        XCTAssertEqual(feed(tracker, east + north).exits.single.reason, .leftZone)
        XCTAssertNil(tracker.activeZone)
    }

    func testSparseFixesAtMotorwaySpeed() throws {
        let fast = try z.copy(maxSpeedKmh: 120)
        for interval in [1.0, 2.0, 5.0] {
            let exit = feed(ZoneTracker([fast]), drive(0, 3000, interval: interval) { _ in 120 }).exits.single
            XCTAssertEqual(exit.reason, .completed, "interval \(interval)")
            XCTAssertEqual(exit.averageSpeedKmh, 120, accuracy: 0.5, "interval \(interval)")
        }
    }

    func testOfficialLengthIsUsed() throws {
        let measured = try z.copy(lengthMeters: 2100)
        let exit = feed(ZoneTracker([measured]), drive(0, 3000) { _ in 60 }).exits.single
        XCTAssertEqual(exit.averageSpeedKmh, 2100 / exit.elapsedSeconds * 3.6, accuracy: 0.001)
    }

    func testBackToBackZones() {
        let next = zone("e40b", "E40 next", at(2500), at(4500), 90)
        let events = feed(ZoneTracker([z, next]), drive(0, 5000) { _ in 80 })
        XCTAssertEqual(events.entered.map(\.id), ["e40", "e40b"])
        XCTAssertEqual(events.exits.map(\.reason), [.completed, .completed])
    }

    func testLongStandstillTimesOut() {
        let tracker = ZoneTracker([z])
        let toMiddle = drive(0, 1500) { _ in 70 }
        let last = toMiddle.last!
        let parked = (1...40).map { i in Fix(timeMillis: last.timeMillis + Int64(i) * 60_000, point: last.point, speedMps: 0) }
        XCTAssertEqual(feed(tracker, toMiddle + parked).exits.single.reason, .timedOut)
    }

    func testBidirectionalBothWays() throws {
        let both = try z.copy(bidirectional: true)
        let eastbound = feed(ZoneTracker([both]), drive(0, 3000) { _ in 60 })
        let westbound = feed(ZoneTracker([both]), drive(3000, 0) { _ in 80 })
        XCTAssertEqual(eastbound.entered.single.id, "e40")
        let back = westbound.entered.single
        XCTAssertEqual(back.baseId, "e40")
        XCTAssertEqual(back.start, both.end)
        XCTAssertEqual(westbound.exits.single.reason, .completed)
        XCTAssertEqual(westbound.exits.single.averageSpeedKmh, 80, accuracy: 0.3)
        XCTAssertEqual(westbound.updates[westbound.updates.count / 2].advice, .slowDown)
    }

    func testThereAndBackAgain() throws {
        let both = try z.copy(bidirectional: true)
        let out = drive(0, 3000) { _ in 70 }
        let back = drive(3000, 0, startMillis: out.last!.timeMillis + 60_000) { _ in 70 }
        XCTAssertEqual(feed(ZoneTracker([both]), out + back).exits.map(\.reason), [.completed, .completed])
    }
}

extension Array {
    var single: Element {
        XCTAssertEqual(count, 1, "expected exactly one element")
        return self[0]
    }
}
