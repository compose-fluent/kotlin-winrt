rootProject.name = "windows-toolkit-gradle-plugin"

// This build is included by the main build and reuses the same physical module
// directories. Keep its Gradle/Kotlin state exclusive to the included build so
// the two producers cannot invalidate each other's local state or outputs.
gradle.beforeProject {
    val projectSegments = project.path
        .trimStart(':')
        .split(':')
        .filter(String::isNotEmpty)
    val outputPath = listOf("build", "included-projects") + projectSegments
    layout.buildDirectory.set(rootDir.resolve(outputPath.joinToString("/")))
}

enableFeaturePreview("TYPESAFE_PROJECT_ACCESSORS")

pluginManagement {
    includeBuild("../kotlin-winrt-build-convention")
    repositories {
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositories {
        google {
            content {
                includeGroup("androidx.collection")
                includeGroup("androidx.annotation")
            }
        }
        mavenCentral()
    }
    versionCatalogs {
        create("libs") {
            from(files("../gradle/libs.versions.toml"))
        }
    }
}

apply(from = "../gradle/native-publications.settings.gradle.kts")

include(
    ":ide-model",
    ":winrt-runtime",
    ":winrt-runtime:contracts",
    ":winrt-metadata",
    ":winrt-authoring",
    ":winrt-generator",
    ":winrt-compiler-plugin",
    ":winrt-compiler-plugin:callsite-contract",
    ":winrt-compiler-plugin:callsite-lowering",
    ":winrt-compiler-plugin:compiler-kotlin-2-4-20",
    ":winrt-compiler-plugin:compiler-kotlin-2-4-0",
    ":winrt-compiler-plugin:callsite-lowering:lowering-kotlin-2-4-20",
    ":winrt-compiler-plugin:callsite-lowering:lowering-kotlin-2-4-0",
)

project(":winrt-runtime").projectDir = file("../winrt-runtime")
project(":winrt-runtime:contracts").projectDir = file("../winrt-runtime/contracts")
project(":winrt-metadata").projectDir = file("../winrt-metadata")
project(":winrt-authoring").projectDir = file("../winrt-authoring")
project(":winrt-generator").projectDir = file("../winrt-generator")
project(":winrt-compiler-plugin").projectDir = file("../winrt-compiler-plugin")
project(":winrt-compiler-plugin:callsite-contract").projectDir = file("../winrt-compiler-plugin/callsite-contract")
project(":winrt-compiler-plugin:callsite-lowering").projectDir = file("../winrt-compiler-plugin/callsite-lowering")
project(":winrt-compiler-plugin:compiler-kotlin-2-4-20").projectDir = file("../winrt-compiler-plugin/kotlin-2.4.20")
project(":winrt-compiler-plugin:compiler-kotlin-2-4-0").projectDir = file("../winrt-compiler-plugin/kotlin-2.4.0")
project(":winrt-compiler-plugin:callsite-lowering:lowering-kotlin-2-4-20").projectDir = file("../winrt-compiler-plugin/callsite-lowering/kotlin-2.4.20")
project(":winrt-compiler-plugin:callsite-lowering:lowering-kotlin-2-4-0").projectDir = file("../winrt-compiler-plugin/callsite-lowering/kotlin-2.4.0")
