import io.github.composefluent.winrt.build.projectionArtifactVersion

plugins {
    alias(libs.plugins.kotlinMultiplatform)
    id("winrt.prebuilt-projection")
    id("io.github.compose-fluent.windows-toolkit")
}

description = "Prebuilt Kotlin/WinRT projection for the Microsoft.WindowsAppSDK.Widgets metadata surface."

base {
    archivesName.set("winrt-projections-windows-app-sdk-widgets")
}

val projectionWindowsSdkVersion = providers.gradleProperty("kotlinWinRT.projections.windowsSdkVersion")
    .orElse("10.0.26100.0")
val projectionWindowsAppSdkWidgetsVersion = providers.gradleProperty("kotlinWinRT.projections.windowsAppSdkWidgetsVersion")
    .orElse("2.0.5")
val projectionWindowsAppSdkWidgetsArtifactVersion = providers.gradleProperty("kotlinWinRT.projections.windowsAppSdkWidgetsArtifactVersion")
    .orElse(providers.provider { projectionArtifactVersion(projectionWindowsAppSdkWidgetsVersion.get(), rootProject.version.toString()) })

version = projectionWindowsAppSdkWidgetsArtifactVersion.get()

mavenPublishing {
    coordinates(group.toString(), "winrt-projections-windows-app-sdk-widgets", version.toString())
}

kotlin {
    jvm()
    mingwX64()
}

dependencies {
    commonMainCompileOnly(project(":winrt-projections:windows-sdk"))
}

windows {
    packageReferences {
        windowsSdk(projectionWindowsSdkVersion.get(), includeExtensions = false, generateProjection = true)
        nugetPackage("Microsoft.WindowsAppSDK.Widgets", projectionWindowsAppSdkWidgetsVersion.get()) {
            generateProjection = true
        }
        excludeNamespace("Windows")
        namespace("Microsoft.Windows.Widgets")
    }
}
