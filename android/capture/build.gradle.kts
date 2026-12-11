plugins {
    id("com.android.library")
}

android {
    namespace = "com.courtcommander.capture"
    compileSdk = 37
    defaultConfig { minSdk = 29 }
}

dependencies {
    implementation("androidx.core:core-ktx:1.19.1")
}

dependencies {
    testImplementation("junit:junit:4.13.2")
}
