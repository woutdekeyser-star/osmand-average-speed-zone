import XCTest
@testable import ZoneEngine

final class SharedLocationTests: XCTestCase {
    func testCommonShareFormats() {
        let gent = gp(51.05436, 3.72509)
        let samples = [
            "geo:51.05436,3.72509?z=17",
            "Location: https://osmand.net/map?pin=51.05436,3.72509#17/51.05436/3.72509",
            "https://osmand.net/go?lat=51.05436&lon=3.72509&z=17",
            "https://osmand.net/map#17/51.05436/3.72509",
            "https://www.google.com/maps/@51.05436,3.72509,17z",
            "https://maps.google.com/?q=51.05436,3.72509",
            "https://maps.apple.com/?ll=51.05436,3.72509&q=Dropped%20Pin",
            "Korenmarkt\n51.05436, 3.72509"
        ]
        for s in samples { XCTAssertEqual(SharedLocation.parse(s), gent, s) }
    }

    func testNoCoordinate() {
        XCTAssertNil(SharedLocation.parse("Korenmarkt, Gent"))
        XCTAssertNil(SharedLocation.parse("geo:0.0,0.0"))
    }
}
