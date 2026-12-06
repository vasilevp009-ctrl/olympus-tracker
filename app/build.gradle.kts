plugins {
    id("com.android.application")
}

android {
    namespace = "com.olympus.tracker"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.olympus.tracker"
        minSdk = 26
        targetSdk = 36
        versionCode = 1
        versionName = "1.0"
    }
}

dependencies {
    implementation("cz.adaptech.tesseract4android:tesseract4android:4.8.0")
}
