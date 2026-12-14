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

// Android app modules
include(":android-app:app")
include(":android-app:feature-chat")
include(":android-app:feature-models")
include(":android-app:feature-server")
include(":android-app:feature-admin")
include(":android-app:feature-settings")
include(":android-app:core-ui")
include(":android-app:core-design")

// Core modules (platform-agnostic)
include(":core:core-inference")
include(":core:core-model")
include(":core:core-scheduler")
include(":core:core-session")
include(":core:core-network")
include(":core:core-storage")

// Server module
include(":server")
