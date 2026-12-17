// swift-tools-version:5.9
// The zone engine of the iPhone app: a Swift port of the Kotlin module zone-engine, with the same
// behaviour and the same tests. Foundation only, so `swift test` also runs on Linux.
import PackageDescription

let package = Package(
    name: "ZoneEngine",
    platforms: [.iOS(.v17), .macOS(.v13)],
    products: [
        .library(name: "ZoneEngine", targets: ["ZoneEngine"]),
    ],
    targets: [
        .target(name: "ZoneEngine"),
        .testTarget(name: "ZoneEngineTests", dependencies: ["ZoneEngine"]),
    ]
)
