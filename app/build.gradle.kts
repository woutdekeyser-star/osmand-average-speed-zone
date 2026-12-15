import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    kotlin("android")
}

android {
    namespace = "net.trajectcontrole.app"
    compileSdk = 36

    defaultConfig {
        applicationId = "net.trajectcontrole.app"
        minSdk = 24
        targetSdk = 36
        // Every CI build gets a higher version number, so Android always accepts it as an update.
        val build = System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull() ?: 0
        versionCode = 100 + build
        versionName = "0.3.$build"
    }

    // A fixed debug key, kept in the repository, so every CI build is signed the same way and
    // installs over the previous one. It is the standard public debug setup, not a secret.
    signingConfigs {
        getByName("debug") {
            storeFile = file("debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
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
}
