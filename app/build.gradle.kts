import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    kotlin("android")
}

android {
    namespace = "net.trajectcontrole.app"
    compileSdk = 36

    defaultConfig {
        // Never change this id: Android would see a different app, and updates would no longer install.
        applicationId = "net.trajectcontrole.app"
        minSdk = 24
        targetSdk = 36
        // Every CI build gets a higher version number, so Android always accepts it as an update.
        val build = System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull() ?: 0
        versionCode = 100 + build
        versionName = "0.4.$build"
    }

    signingConfigs {
        // A fixed debug key, kept in the repository, so every debug build is signed the same way.
        // It is the standard public debug setup, not a secret: debug builds are for testing only.
        getByName("debug") {
            storeFile = file("debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
        // The private release key. CI writes it from the repository secrets (see README, "Release
        // signing"); it is never committed. Without it, release builds are left unsigned.
        val releaseStore = System.getenv("RELEASE_KEYSTORE_FILE")?.let { file(it) }
        if (releaseStore != null && releaseStore.exists()) {
            create("release") {
                storeFile = releaseStore
                storePassword = System.getenv("RELEASE_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("RELEASE_KEY_ALIAS")
                keyPassword = System.getenv("RELEASE_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.findByName("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    implementation(project(":zone-engine"))
    // OsmAnd's AIDL client: IOsmAndAidlInterface and its parameter classes.
    implementation("net.osmand:android-aidl-lib:master-snapshot@aar")
    implementation("androidx.core:core-ktx:1.16.0")
    // The zone map: OpenStreetMap tiles with scrolling and zooming (Apache 2.0).
    implementation("org.osmdroid:osmdroid-android:6.1.20")
}
