import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.jvm)
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions {
        jvmTarget = JvmTarget.JVM_17
        // Refuse newer JDK calls (such as List.removeFirst) that old Android versions lack.
        freeCompilerArgs.add("-Xjdk-release=17")
    }
    // The app runs these tests too, on Android.
    sourceSets.test {
        kotlin.srcDir("src/sharedTest/kotlin")
    }
}

dependencies {
    testImplementation(libs.junit)
}
