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

enableFeaturePreview("TYPESAFE_PROJECT_ACCESSORS")

rootProject.name = "StillAlive"

include(":app")

include(":core:model")
include(":core:common")
include(":core:plugin-api")
include(":core:ml")
include(":core:sensing")
include(":core:datahub")
include(":core:notify")
include(":core:plugin-host")
include(":core:scripting")
include(":core:runtime")
include(":core:testing")

include(":core:database")
include(":core:permissions")
include(":core:platform")
include(":core:ui")

include(":feature:sedentary")
include(":feature:hydration")
include(":feature:activity")
include(":feature:export")
include(":feature:safety")
