plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// The build number is the CI run number, as on the iPhone app.
val buildNumber = (System.getenv("GITHUB_RUN_NUMBER") ?: "1").toInt()
// A branch's test build (firmware issue #181): CI sets FAVILLA_BENCH=1 off main and off tags. Its release
// build shows what is parked as a TEST (Parked.SIGN_FOR_OTHER_APPS) and its version name ends "test".
// A build from main or a tag never has it: the workflow fails if one does.
val bench = System.getenv("FAVILLA_BENCH") == "1"

android {
    namespace = "io.favillakey.app"
    compileSdk = 36

    defaultConfig {
        applicationId = "io.favillakey.app"
        minSdk = 34            // Android 14: Credential Manager providers
        targetSdk = 36
        versionCode = buildNumber
        // Shown in Settings and by Android. "beta" until the first store release (firmware issue #174).
        versionName = if (bench) "0.1 beta test" else "0.1 beta"
        buildConfigField("boolean", "BENCH", bench.toString())
    }

    // CI keeps one debug key (see the workflow) so a new build installs over the last.
    System.getenv("FAVILLA_DEBUG_KEYSTORE")?.let { path ->
        signingConfigs.getByName("debug") {
            storeFile = file(path)
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }

    buildTypes {
        debug { }
        release { isMinifyEnabled = false }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
}

kotlin { jvmToolchain(17) }

dependencies {
    implementation(project(":protocol"))
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    implementation("androidx.core:core-ktx:1.16.0")
    implementation("androidx.activity:activity-compose:1.10.1")
    // Not used directly: another library brings in one from before 1.3.0, which breaks file and permission answers (the release check refuses it).
    implementation("androidx.fragment:fragment:1.8.6")
    implementation(platform("androidx.compose:compose-bom:2025.06.00"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.credentials:credentials:1.5.0")
    // Credential Transfer, "From another app" (firmware issue #177). A beta: the version is pinned, and
    // a change of version is a change to look at (ImportFromApp.kt says what the library does with the hand-over).
    implementation("androidx.credentials.providerevents:providerevents:1.0.0-beta01")
    implementation("androidx.credentials.providerevents:providerevents-play-services:1.0.0-beta01")
    implementation("androidx.webkit:webkit:1.12.1")
    implementation("androidx.browser:browser:1.8.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    // Camera QR scanner for BITCOIN mode (reads the KEY's export and PSBT codes); also encodes QR for Receive.
    // Offline, no Google Play services; pulls com.google.zxing:core transitively for encoding.
    implementation("com.journeyapps:zxing-android-embedded:4.3.0")
    implementation("androidx.work:work-runtime-ktx:2.9.1")
}
