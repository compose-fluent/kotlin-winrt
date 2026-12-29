rootProject.name = "kotlin-winrt"

enableFeaturePreview("TYPESAFE_PROJECT_ACCESSORS")

pluginManagement {
    includeBuild("kotlin-winrt-build-convention")
    includeBuild("windows-toolkit-gradle-plugin")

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
}

plugins {
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}

apply(from = "gradle/native-publications.settings.gradle.kts")

include(
    ":winrt-runtime",
    ":winrt-runtime:contracts",
    ":winrt-metadata",
    ":winrt-generator",
    ":winrt-authoring",
    ":winrt-authoring:native-component-fixture",
    ":winrt-authoring:native-consumer-fixture",
    ":winrt-compiler-plugin",
    ":winrt-compiler-plugin:callsite-contract",
    ":winrt-compiler-plugin:callsite-lowering",
    ":winrt-projections",
    ":winrt-projections:windows-sdk",
    ":winrt-projections:windows-webview2",
    ":winrt-projections:windows-ui-xaml",
    ":winrt-projections:windows-app-sdk-interactive-experiences",
    ":winrt-projections:windows-app-sdk-foundation",
    ":winrt-projections:windows-app-sdk-winui",
    ":winrt-projections:windows-app-sdk-widgets",
    ":winrt-projections:windows-app-sdk-ai",
    ":winrt-projections:windows-app-sdk-ml",
    ":winrt-projections:windows-app-sdk-search",
    ":winrt-projections:windows-app-sdk",
    ":winrt-benchmarks",
    ":winrt-samples",
    ":winrt-samples:winui-kmp-base-library",
    ":winrt-samples:winui-kmp-library",
    ":winrt-samples:winui-kmp-app",
    ":winrt-samples:uwp-app",
    ":winrt-samples:uwp-background-task",
    ":winui-gallery",
    ":winui-gallery:processor",
    ":winui-gallery:code-document",
    ":winui-gallery:models",
    ":winui-gallery:resources",
)

apply(from = "gradle/compiler-variants.settings.gradle.kts")
