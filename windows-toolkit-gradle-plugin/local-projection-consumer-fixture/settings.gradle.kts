pluginManagement {
    repositories {
        exclusiveContent {
            forRepository { maven { url = uri(providers.gradleProperty("winrtRepository").get()) } }
            filter { includeGroupByRegex("io[.]github[.]compose-fluent([.].*)?") }
        }
        mavenCentral()
        gradlePluginPortal()
    }
    plugins {
        id("org.jetbrains.kotlin.multiplatform") version providers.gradleProperty("compilerVersion").get()
        id("io.github.compose-fluent.windows-toolkit") version providers.gradleProperty("toolkitVersion").get()
    }
}

dependencyResolutionManagement {
    repositoriesMode = RepositoriesMode.PREFER_SETTINGS
    repositories {
        exclusiveContent {
            forRepository { maven { url = uri(rootDir.resolve("build/fixture-maven")) } }
            filter { includeGroup("io.github.composefluent.winrt.consumer") }
        }
        exclusiveContent {
            forRepository { maven { url = uri(providers.gradleProperty("winrtRepository").get()) } }
            filter { includeGroupByRegex("io[.]github[.]compose-fluent([.].*)?") }
        }
        google {
            content {
                includeGroup("androidx.collection")
                includeGroup("androidx.annotation")
            }
        }
        mavenCentral()
    }
}

rootProject.name = "local-projection-consumer"
include(":bindings", ":producer", ":reader", ":app", ":identity")
