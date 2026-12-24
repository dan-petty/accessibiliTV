plugins {
    // Has to be loaded together with Kotlin, but not everyone who works on the other parts has the Android SDK.
    if (System.getenv("ANDROID_HOME") != null) alias(libs.plugins.android.application) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.serialization) apply false
}
