pluginManagement {
    repositories {
        gradlePluginPortal()
        mavenCentral()
        google()
    }
}
rootProject.name = "gym-ecosystem"
include(":shared")
include(":backend")
include(":client")
include(":desktop")
include(":android")
