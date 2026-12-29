import io.github.composefluent.winrt.build.projectionArtifactVersion

plugins {
    alias(libs.plugins.kotlinMultiplatform)
    id("winrt.prebuilt-projection")
    id("io.github.compose-fluent.windows-toolkit")
}

description = "Prebuilt Kotlin/WinRT projection for the Microsoft.WindowsAppSDK.ML metadata surface."

base {
    archivesName.set("winrt-projections-windows-app-sdk-ml")
}

val projectionWindowsSdkVersion = providers.gradleProperty("kotlinWinRT.projections.windowsSdkVersion")
    .orElse("10.0.26100.0")
val projectionWindowsAppSdkMlVersion = providers.gradleProperty("kotlinWinRT.projections.windowsAppSdkMlVersion")
    .orElse("2.1.94")
val projectionWindowsAppSdkMlArtifactVersion = providers.gradleProperty("kotlinWinRT.projections.windowsAppSdkMlArtifactVersion")
    .orElse(providers.provider { projectionArtifactVersion(projectionWindowsAppSdkMlVersion.get(), rootProject.version.toString()) })

version = projectionWindowsAppSdkMlArtifactVersion.get()

mavenPublishing {
    coordinates(group.toString(), "winrt-projections-windows-app-sdk-ml", version.toString())
}

kotlin {
    jvm()
    mingwX64()
}

dependencies {
    commonMainCompileOnly(project(":winrt-projections:windows-sdk"))
    commonMainApi(project(":winrt-projections:windows-app-sdk-foundation"))
}

windows {
    packageReferences {
        windowsSdk(projectionWindowsSdkVersion.get(), includeExtensions = false, generateProjection = true)
        nugetPackage("Microsoft.WindowsAppSDK.ML", projectionWindowsAppSdkMlVersion.get()) {
            generateProjection = true
        }
        excludeNamespace("Windows")
        namespace("Microsoft.Windows.AI.MachineLearning")
    }
}
