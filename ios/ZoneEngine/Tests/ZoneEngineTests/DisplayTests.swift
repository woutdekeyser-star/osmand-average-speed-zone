import XCTest
@testable import ZoneEngine

final class DisplayTests: XCTestCase {
    let z = zone("z", "N9", gp(51.0, 4.0), gp(51.01, 4.0), 70)

    func status(_ advice: Advice, _ target: Double, avg: Double = 72.4, remaining: Double = 1830, current: Double = 74.6) -> ZoneStatus {
        ZoneStatus(
            zone: z, elapsedSeconds: 30, distanceDrivenMeters: 600, distanceRemainingMeters: remaining,
            currentSpeedKmh: current, averageSpeedKmh: avg, deviationKmh: avg - 70, deviationPercent: (avg - 70) / 70 * 100,
            targetSpeedKmh: target, projectedAverageKmh: 73, advice: advice
        )
    }

    func testSlowDown() {
        let d = Display.of(status(.slowDown, 66.2))
        XCTAssertEqual(d.limit, WidgetText("70", "limit, 1.8 km left"))
        XCTAssertEqual(d.current.value, "75")
        XCTAssertEqual(d.average.value, "72")
        XCTAssertEqual(d.advice, WidgetText("▼ 66", "max km/h, slow down"))
        XCTAssertEqual(d.deviation, WidgetText("+2", "km/h vs limit (+3%)"))
        XCTAssertEqual(d.adviceIcon, .down)
    }

    func testSpeedUp() {
        let d = Display.of(status(.speedUp, 70, avg: 61, remaining: 420))
        XCTAssertEqual(d.advice.value, "▲ 70")
        XCTAssertEqual(d.deviation.value, "−9")
        XCTAssertEqual(d.limit.caption, "limit, 420 m left")
    }

    func testSummary() {
        XCTAssertEqual(Display.of(status(.slowDown, 66.2)).summary, WidgetText("72 / 70", "avg / limit, ▼ 66 max, +2 km/h"))
    }

    func testDeviationLabel() {
        XCTAssertEqual(Display.deviationLabel(0.94), "0,9")
        XCTAssertEqual(Display.deviationLabel(-0.3), "0,3")
        XCTAssertEqual(Display.deviationLabel(0.0), "0,0")
        XCTAssertEqual(Display.deviationLabel(0.96), "1")
        XCTAssertEqual(Display.deviationLabel(1.4), "1")
        XCTAssertEqual(Display.deviationLabel(-6.2), "6")
        XCTAssertEqual(Display.deviationLabel(12.6), "13")
    }

    func testColourAndDirectionFollowOneComparison() {
        let over = Display.of(status(.slowDown, 66.2, current: 50))
        XCTAssertEqual(over.overLimit, true)
        XCTAssertEqual(over.arrow, WidgetText("2", "km/h over"))
        let under = Display.of(status(.speedUp, 70, avg: 61, current: 90))
        XCTAssertEqual(under.overLimit, false)
        XCTAssertEqual(under.arrow.caption, "km/h under")
        let nearlyOk = Display.of(status(.slowDown, 69, avg: 70.9))
        XCTAssertEqual(nearlyOk.overLimit, true)
        XCTAssertEqual(nearlyOk.arrow.value, "0,9")
        XCTAssertNil(Display.idle().overLimit)
    }
}
