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
        mavenLocal()
        maven { url = uri("https://maven.mozilla.org/maven2/") }
        maven { url = uri("https://jitpack.io") }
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
