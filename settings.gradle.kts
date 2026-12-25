pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode = RepositoriesMode.FAIL_ON_PROJECT_REPOS
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "sms-router"

include(":core")

// The app needs the Android SDK. Without it, core can still be built and tested.
if (!System.getenv("ANDROID_HOME").isNullOrEmpty()) {
    include(":app")
}
