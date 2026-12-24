// An app that plays test sounds, for trying out the guard on a virtual TV. It is never released.
plugins {
    alias(libs.plugins.android.application)
}

android {
    namespace = "com.danielpetty.accessibilitv.player"
    compileSdk = 37
    compileSdkMinor = 1

    defaultConfig {
        applicationId = "com.danielpetty.accessibilitv.player"
        minSdk = 29
        targetSdk = 34
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    // For the recorded speech.
    sourceSets["main"].assets.srcDir("../app/src/main/assets")
}
