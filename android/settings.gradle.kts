// Дзеркало Maven Central від Google (той самий вміст) — на випадок, коли Maven Central обмежує завантаження.
val centralMirror = "https://maven-central.storage-download.googleapis.com/maven2/"
pluginManagement {
    repositories { gradlePluginPortal(); mavenCentral(); maven("https://maven-central.storage-download.googleapis.com/maven2/") }
}
dependencyResolutionManagement {
    repositories { maven(centralMirror); mavenCentral() }
}
rootProject.name = "lastivka"
include(":core", ":app")
