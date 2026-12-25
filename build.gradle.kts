plugins {
    // AGP has built-in Kotlin. Declaring the Kotlin plugin here makes it use our version.
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.kotlin.jvm) apply false
}
