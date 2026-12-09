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
        maven { url = java.net.URI.create("https://jitpack.io") }
    }
}
rootProject.name = "QuasarPlayer"
include(":shared")
if (providers.gradleProperty("desktopOnly").orNull != "true") {
    include(":app")
}
include(":desktop")
if (providers.gradleProperty("includeIos").orNull == "true") {
    include(":iosAppShared")
}
