plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// A Tab test build (`-PsbTestBuild=true`): skips the app lock so screens can be driven over adb, and says "-test" in its
// version. Only ever installed on the Galaxy Tab over adb; the published release is built without it, and
// scripts/release-check.sh refuses an APK whose version ends in -test.
val sbTestBuild = (project.findProperty("sbTestBuild") as String?) == "true"
// The Tab test harness (`-PsbSandbox=true`, debug only): the preview build talks to a sandboxed laptop server on
// 127.0.0.1 over `adb reverse` instead of showing invented data. Never in a release.
val sbSandbox = (project.findProperty("sbSandbox") as String?) == "true"

android {
    namespace = "app.pmosinbox"
    compileSdk = 36

    defaultConfig {
        applicationId = "app.pmosinbox"
        minSdk = 29
        targetSdk = 36
        versionCode = 40
        versionName = "2.0.0"
        buildConfigField("boolean", "TEST_NO_LOCK", sbTestBuild.toString())
    }

    buildFeatures {
        buildConfig = true
    }

    buildTypes {
        // The preview build: invented sample data, no laptop, installs beside the real app (for screenshots).
        debug {
            applicationIdSuffix = ".preview"
            versionNameSuffix = "-preview"
            buildConfigField("boolean", "SB_SANDBOX", sbSandbox.toString())
        }
        release {
            buildConfigField("boolean", "SB_SANDBOX", "false")
            isMinifyEnabled = false
            // Sideload build, signed with the build machine's debug keystore (ANDROID_USER_HOME/debug.keystore)
            // so the APK installs directly and Obtainium updates it in place. No key or secret is in the APK.
            signingConfig = signingConfigs.getByName("debug")
            if (sbTestBuild) versionNameSuffix = "-test"
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    // Reproducible release: AGP otherwise adds a dependency report to the signing block, encrypted fresh on every
    // build, so two builds of one commit never matched. Without it, a rebuild of a tag matches the published APK
    // byte for byte. The report is read only by the Play Console, and Switchboard is not on Play.
    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }
}

dependencies {
    // QR scanning through Google Play services: no camera permission, the scanner UI runs in Play services.
    implementation("com.google.android.gms:play-services-code-scanner:16.1.0")
    // Pull to refresh on the Workers tab.
    implementation("androidx.swiperefreshlayout:swiperefreshlayout:1.1.0")
    // Material 3 components (Switchboard 1.2 redesign): cards, buttons, navigation bar and rail, sheets, chips.
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.appcompat:appcompat:1.7.0")
    testImplementation("junit:junit:4.13.2")
    // Unit tests only: Android's own JSON classes are empty there. Never part of the app.
    testImplementation("org.json:json:20250517")
}
