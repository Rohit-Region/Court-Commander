plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.courtcommander.app"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.courtcommander.app"
        minSdk = 29
        targetSdk = 37
        versionCode = 1
        versionName = "0.1.0"
        // Both court phones are 64-bit ARM; the player models' native code for other chips would triple the app.
        ndk { abiFilters += listOf("arm64-v8a") }
    }

    buildFeatures { compose = true }

    // The player models are read straight from the APK; compressed they would have to be unpacked first.
    androidResources { noCompress += listOf("tflite", "task") }

    buildTypes {
        release {
            // Debuggable builds run the per-frame vision code far slower on the phone; court
            // tests use this build. Signed with the local debug key until there is a store key.
            signingConfig = signingConfigs.getByName("debug")
            isMinifyEnabled = false
        }
    }
}

dependencies {
    testImplementation("junit:junit:4.13.2")
    // Android's org.json is a stub in unit tests; the real library lets file formats be tested off the phone.
    testImplementation("org.json:json:20240303")
    implementation(project(":court"))
    implementation(project(":capture"))

    implementation(platform("androidx.compose:compose-bom:2026.09.00"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.core:core-ktx:1.19.1")
    implementation("com.google.zxing:core:3.5.3")
    // Cuts a rally out of its pieces and writes its stats onto the picture, for saving to the gallery.
    implementation("androidx.media3:media3-transformer:1.8.0")
    implementation("androidx.media3:media3-effect:1.8.0")
    implementation("androidx.media3:media3-common:1.8.0")
    // Google's own scanner screen: no camera permission or scanning code of our own for one QR code.
    implementation("com.google.android.gms:play-services-code-scanner:16.1.0")
    // Person boxes and body points for the live player tracker.
    implementation("com.google.mediapipe:tasks-vision:1.2.1")
}
