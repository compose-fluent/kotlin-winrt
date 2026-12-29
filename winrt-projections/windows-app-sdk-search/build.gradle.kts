import io.github.composefluent.winrt.build.projectionArtifactVersion

plugins {
    alias(libs.plugins.kotlinMultiplatform)
    id("winrt.prebuilt-projection")
    id("io.github.compose-fluent.windows-toolkit")
}

description = "Prebuilt Kotlin/WinRT projection for the Microsoft.WindowsAppSDK.Search metadata surface."

base {
    archivesName.set("winrt-projections-windows-app-sdk-search")
}

val projectionWindowsSdkVersion = providers.gradleProperty("kotlinWinRT.projections.windowsSdkVersion")
    .orElse("10.0.26100.0")
val projectionWindowsAppSdkSearchVersion = providers.gradleProperty("kotlinWinRT.projections.windowsAppSdkSearchVersion")
    .orElse("2.5.5")
val projectionWindowsAppSdkSearchArtifactVersion = providers.gradleProperty("kotlinWinRT.projections.windowsAppSdkSearchArtifactVersion")
    .orElse(providers.provider { projectionArtifactVersion(projectionWindowsAppSdkSearchVersion.get(), rootProject.version.toString()) })

version = projectionWindowsAppSdkSearchArtifactVersion.get()

mavenPublishing {
    coordinates(group.toString(), "winrt-projections-windows-app-sdk-search", version.toString())
}

kotlin {
    jvm()
    mingwX64()
}

dependencies {
    commonMainCompileOnly(project(":winrt-projections:windows-sdk"))
    commonMainApi(project(":winrt-projections:windows-app-sdk-foundation"))
    commonMainApi(project(":winrt-projections:windows-app-sdk-ai"))
}

windows {
    packageReferences {
        windowsSdk(projectionWindowsSdkVersion.get(), includeExtensions = false, generateProjection = true)
        nugetPackage("Microsoft.WindowsAppSDK.Search", projectionWindowsAppSdkSearchVersion.get()) {
            generateProjection = true
        }
        excludeNamespace("Windows")
        namespace("Microsoft.Windows.Search")
    }
}
