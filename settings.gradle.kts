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

plugins {
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        maven { url = uri("https://jitpack.io") }
    }
}

rootProject.name = "PocketForge"

include(":app")
include(":core:common")
include(":core:llm-gateway")
include(":core:memory")
include(":core:agent-runtime")
include(":capabilities:apk-builder")
include(":capabilities:github-vcs")
include(":capabilities:doc-research")
include(":capabilities:media-studio")
include(":capabilities:gui-automator")
