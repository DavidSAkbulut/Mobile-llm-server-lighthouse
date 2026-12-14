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

rootProject.name = "Mobile-llm-server-lighthouse"

// Android app modules (feature-chat, -admin, -settings come later)
include(":android-app:app")
include(":android-app:feature-server")
include(":android-app:feature-models")
include(":android-app:core-design")

// Core modules (platform-agnostic JVM)
include(":core:core-inference")
include(":core:core-model")
include(":core:core-scheduler")
include(":core:core-network")

// Server module
include(":server")
