plugins {
    id("com.android.library")
}

android {
    namespace = "com.courtcommander.court"
    compileSdk = 37
    defaultConfig { minSdk = 29 }
}

dependencies {
    testImplementation("junit:junit:4.13.2")
}
