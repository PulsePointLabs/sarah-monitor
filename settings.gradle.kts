pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        // usb-serial-for-android (Arduino EMG over USB)
        maven { url = uri("https://jitpack.io") }
    }
}

rootProject.name = "SarahMonitor"
include(":app")
// The shared analysis (same source files the app compiles) and the Windows home base server.
include(":analysis", ":homebase")
