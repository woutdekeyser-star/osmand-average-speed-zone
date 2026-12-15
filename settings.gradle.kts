rootProject.name = "osmand-trajectory-control"

pluginManagement {
    repositories {
        gradlePluginPortal()
        mavenCentral()
        google()
    }
}

dependencyResolutionManagement {
    repositories {
        mavenCentral()
    }
}

// Pure Kotlin zone logic, no Android dependencies, testable on any JVM.
include(":zone-engine")
// The Android companion app (OsmAnd widgets, GPS service, zone editor) will be added as ":app".
