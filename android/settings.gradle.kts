pluginManagement {
    repositories {
        google()
        maven { url = uri("https://maven-central.storage-download.googleapis.com/maven2/") }
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        maven { url = uri("https://maven-central.storage-download.googleapis.com/maven2/") }
        mavenCentral()
        maven {
            url = uri("https://maven.mozilla.org/maven2/")
            content {
                includeGroupByRegex("org\\.mozilla\\..*")
            }
        }
        maven {
            url = uri("https://jitpack.io")
            content {
                includeModule("cz.adaptech.tesseract4android", "tesseract4android")
            }
        }
    }
}

rootProject.name = "MBrowser"
include(
    ":core:rust",
    ":core:model",
    ":core:data",
    ":core:designsystem",
    ":engine:documents",
    ":engine:ml",
    ":app",
)
