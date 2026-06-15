pluginManagement {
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

@Suppress("UnstableApiUsage")
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        maven { url = uri("https://api.mapbox.com/downloads/v2/releases/maven") }
    }
}

rootProject.name = "GuideVoice"

include(":app")
include(":core:common")
include(":core:ui")
include(":core:database")
include(":core:network")
include(":core:ml")
include(":core:location")
include(":core:tts")
include(":feature:obstacles")
include(":feature:navigation")
include(":feature:ocr")
include(":feature:emergency")
include(":feature:sharing")
include(":feature:ai-vision")
include(":feature:settings")
include(":domain")
include(":data")
