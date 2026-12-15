rootProject.name = "osmand-trajectory-control"

pluginManagement {
    repositories {
        gradlePluginPortal()
        google()
        mavenCentral()
    }
    // Versions live here so each module loads only the plugins it needs: the engine never
    // touches the Android plugin, so it builds without the Android SDK or Google's repository.
    plugins {
        kotlin("jvm") version "2.2.0"
        kotlin("android") version "2.2.0"
        id("com.android.application") version "8.10.1"
    }
}

dependencyResolutionManagement {
    repositories {
        mavenCentral()
        google()
        // OsmAnd publishes its AIDL client library here (same setup as osmand-api-demo).
        ivy {
            name = "OsmAndBinariesIvy"
            url = uri("https://builder.osmand.net")
            patternLayout {
                artifact("ivy/[organisation]/[module]/[revision]/[artifact]-[revision](-[classifier]).[ext]")
            }
            metadataSources { artifact() }
        }
    }
}

// Pure Kotlin zone logic, no Android dependencies, testable on any JVM.
include(":zone-engine")

// The Android app needs the Android SDK. It is included when one is configured (Android Studio
// writes sdk.dir to local.properties; CI sets ANDROID_HOME), so the engine alone still builds
// and tests on a machine with only a JDK.
val localProperties = file("local.properties")
val hasAndroidSdk = System.getenv("ANDROID_HOME") != null ||
    System.getenv("ANDROID_SDK_ROOT") != null ||
    (localProperties.exists() && localProperties.readText().contains("sdk.dir"))
if (hasAndroidSdk) {
    include(":app")
}
