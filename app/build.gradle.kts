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
        versionCode = 1
        versionName = "0.1.0"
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
}

dependencies {
    implementation(project(":core"))
}
