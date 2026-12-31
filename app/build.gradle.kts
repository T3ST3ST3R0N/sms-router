plugins {
    alias(libs.plugins.android.application)
}

android {
    namespace = "io.github.t3st3st3r0n.smsrouter"
    compileSdk = 36

    defaultConfig {
        applicationId = "io.github.t3st3st3r0n.smsrouter"
        minSdk = 26
        targetSdk = 36
        versionCode = 4
        versionName = "0.9.3"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    // Android has its own regex engine, so these tests of core run there too.
    sourceSets.getByName("androidTest").kotlin.directories.add("../core/src/sharedTest/kotlin")
}

dependencies {
    implementation(project(":core"))
    implementation(libs.zxing.embedded)
    implementation(libs.zxing.core)
    // The scanner uses AndroidX for camera permissions but omits it from its POM.
    implementation(libs.androidx.activity)
    androidTestImplementation(libs.junit)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.junit)
}
