import org.gradle.api.tasks.testing.logging.TestExceptionFormat

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "com.danielpetty.accessibilitv"
    compileSdk = 37
    compileSdkMinor = 1

    defaultConfig {
        applicationId = "com.danielpetty.accessibilitv"
        minSdk = 29
        // Apps that aim at Android 17 may no longer change the volume while another app is on the screen.
        targetSdk = 34
        versionCode = providers.environmentVariable("VERSION_CODE").getOrElse("1").toInt()
        versionName = providers.environmentVariable("VERSION_NAME").getOrElse("0.0.0-dev")
        // What TVs are made of.
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }
    }

    // Android only updates an app when the new version has the same signature. See scripts/make-release-key.sh.
    val releaseKey = providers.environmentVariable("RELEASE_KEY_FILE").orNull
    if (releaseKey != null) signingConfigs.create("release") {
        storeFile = file(releaseKey)
        storePassword = providers.environmentVariable("RELEASE_KEY_PASSWORD").orNull
        keyAlias = "accessibilitv"
        keyPassword = storePassword
    }

    buildTypes {
        release { signingConfig = signingConfigs.findByName("release") }
        debug {
            // Can be installed next to a release.
            applicationIdSuffix = ".debug"
            // What emulators are made of.
            ndk { abiFilters += listOf("x86_64", "x86") }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures { compose = true }

    packaging { resources.excludes += "META-INF/{AL2.0,LGPL2.1,DEPENDENCIES,INDEX.LIST,LICENSE*,NOTICE*}" }

    lint {
        // See targetSdk.
        disable += listOf("OldTargetApi", "ExpiredTargetSdkVersion")
    }

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
            all {
                it.maxHeapSize = "3g"
                it.testLogging.exceptionFormat = TestExceptionFormat.FULL
                // Robolectric fetches Android itself. See settings.gradle.kts for the address.
                it.systemProperty("robolectric.dependency.repo.url", "https://maven-central.storage-download.googleapis.com/maven2")
            }
        }
    }
}

dependencies {
    implementation(project(":core"))
    implementation(project(":connect"))
    implementation(libs.kotlinx.coroutines.android)
    implementation(platform(libs.compose.bom))
    implementation(libs.activity.compose)
    implementation(libs.compose.foundation)
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.tv.material)
    implementation(libs.vosk.android)
    implementation(libs.vosk.model.en)
    debugImplementation(platform(libs.compose.bom))
    debugImplementation(libs.compose.ui.test.manifest)
    testImplementation(platform(libs.compose.bom))
    testImplementation(libs.compose.ui.test.junit4)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.okhttp.mockwebserver)
    testImplementation(libs.robolectric)
    testImplementation(libs.zxing.core)
}
