pluginManagement {
    includeBuild("build-logic")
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

rootProject.name = "bitchat-android"
include(":app")
include(":wear")
include(":core:domain")
include(":core:designsystem")
include(":core:tor")
include(":core:protocol")
include(":core:identity")
include(":core:conversations")
include(":core:voice")
include(":core:mesh")
