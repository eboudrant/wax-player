rootProject.name = "wax-player-server"

// Google's copy of Maven Central, and on purpose not Maven Central behind it. Written twice: pluginManagement is read before the rest of this file
pluginManagement {
    repositories { maven("https://maven-central.storage-download.googleapis.com/maven2/") }
}

dependencyResolutionManagement {
    repositories { maven("https://maven-central.storage-download.googleapis.com/maven2/") }
}

include(":base", ":server", ":launcher")
