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

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        maven { url = java.net.URI("https://jitpack.io") }
        maven { url = uri("${rootDir}/local-repo") }
    }
}

rootProject.name = "CORE"

include(":app")
include(":core:model")
include(":core:parser-api")
include(":feature:parser-docx")
include(":feature:parser-pdf")
include(":feature:parser-spreadsheet")
include(":feature:viewer")
