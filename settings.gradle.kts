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

rootProject.name = "android-local-llm-server"

// Android app modules (feature-chat, -models, -admin, -settings come later)
include(":android-app:app")
include(":android-app:feature-server")
include(":android-app:core-design")

// Core modules (platform-agnostic JVM)
include(":core:core-inference")
include(":core:core-model")
include(":core:core-scheduler")
include(":core:core-network")

// Server module
include(":server")
