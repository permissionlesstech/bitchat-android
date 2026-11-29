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
        // JitPack for third-party libraries like DantSu ESC/POS Thermal Printer
        maven { url = uri("https://jitpack.io") }
    }
}

rootProject.name = "KomBLE.mesh"
include(":app")
include(":wear")
// Using published Arti AAR; local module not included
