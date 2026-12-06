pluginManagement {
    repositories {
        google()
        // Google-hosted Maven Central mirror reduces CI failures caused by Maven Central rate limits.
        maven {
            url = uri("https://maven-central-eu.storage-download.googleapis.com/maven2/")
        }
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        // Keep Maven Central as fallback while preferring the Google-hosted mirror.
        maven {
            url = uri("https://maven-central-eu.storage-download.googleapis.com/maven2/")
        }
        mavenCentral()
    }
}

rootProject.name = "XXX-CORE-VPN"
include(":app", ":admin-signer")
