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
        // GeckoView (moteur de Firefox)
        maven { url = uri("https://maven.mozilla.org/maven2/") }
    }
}

rootProject.name = "Clair"
include(":app")
