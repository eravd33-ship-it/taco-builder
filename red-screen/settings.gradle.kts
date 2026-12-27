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
    }
}
rootProject.name = "RedScreen"
include(":app")
// Stand-ins for TikTok, YouTube, WhatsApp and the Play Store. Used only by the emulator tests.
include(":testapps")
