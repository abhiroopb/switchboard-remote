plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "app.pmosinbox"
    compileSdk = 36

    defaultConfig {
        applicationId = "app.pmosinbox"
        minSdk = 29
        targetSdk = 36
        versionCode = 2
        versionName = "1.1.0"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            // Sideload build, signed with the build machine's debug keystore (ANDROID_USER_HOME/debug.keystore)
            // so the APK installs directly and Obtainium updates it in place. No key or secret is in the APK.
            signingConfig = signingConfigs.getByName("debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    // QR scanning through Google Play services: no camera permission, the scanner UI runs in Play services.
    implementation("com.google.android.gms:play-services-code-scanner:16.1.0")
    // Pull to refresh on the Workers tab.
    implementation("androidx.swiperefreshlayout:swiperefreshlayout:1.1.0")
    testImplementation("junit:junit:4.13.2")
}
