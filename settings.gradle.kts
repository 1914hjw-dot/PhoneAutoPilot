pluginManagement {
    includeBuild("build-logic")
    repositories {
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("androidx.*")
            }
        }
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

rootProject.name = "PhoneAutoPilot"

include(":app")

include(":core:common")
include(":core:model")
include(":core:database")
include(":core:datastore")
include(":core:security")
include(":core:llm-api")
include(":core:llm-runtime")
include(":core:nlu")
include(":core:prompt")
include(":core:agent")
include(":core:policy")
include(":core:audit")
include(":core:memory")
include(":core:a11y")
include(":core:voice")
include(":core:designsystem")
include(":core:testing")

include(":feature:chat")
include(":feature:assistant-overlay")
include(":feature:confirmation")
include(":feature:calendar")
include(":feature:tasks")
include(":feature:alarm")
include(":feature:kakao")
include(":feature:settings")
include(":feature:diagnostics")
