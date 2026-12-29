import io.github.composefluent.winrt.build.projectionArtifactVersion

plugins {
    alias(libs.plugins.kotlinMultiplatform)
    id("winrt.prebuilt-projection")
    id("io.github.compose-fluent.windows-toolkit")
}

description = "Prebuilt Kotlin/WinRT projection for the Microsoft.WindowsAppSDK.Foundation metadata surface."

base {
    archivesName.set("winrt-projections-windows-app-sdk-foundation")
}

val projectionWindowsSdkVersion = providers.gradleProperty("kotlinWinRT.projections.windowsSdkVersion")
    .orElse("10.0.26100.0")
val projectionWindowsAppSdkFoundationVersion = providers.gradleProperty("kotlinWinRT.projections.windowsAppSdkFoundationVersion")
    .orElse("2.3.12")
val projectionWindowsAppSdkFoundationArtifactVersion = providers.gradleProperty("kotlinWinRT.projections.windowsAppSdkFoundationArtifactVersion")
    .orElse(providers.provider { projectionArtifactVersion(projectionWindowsAppSdkFoundationVersion.get(), rootProject.version.toString()) })

version = projectionWindowsAppSdkFoundationArtifactVersion.get()

mavenPublishing {
    coordinates(group.toString(), "winrt-projections-windows-app-sdk-foundation", version.toString())
}

kotlin {
    jvm()
    mingwX64()
}

dependencies {
    commonMainCompileOnly(project(":winrt-projections:windows-sdk"))
    commonMainApi(project(":winrt-projections:windows-app-sdk-interactive-experiences"))
}

windows {
    packageReferences {
        windowsSdk(projectionWindowsSdkVersion.get(), includeExtensions = false, generateProjection = true)
        nugetPackage("Microsoft.WindowsAppSDK.Foundation", projectionWindowsAppSdkFoundationVersion.get()) {
            generateProjection = true
        }
        excludeNamespace("Windows")
        excludeNamespace("Microsoft.Foundation")
        excludeNamespace("Microsoft.Graphics")
        excludeNamespace("Microsoft.UI")
        excludeNamespace("Microsoft.Windows.Management.Deployment")
        excludeNamespace("Microsoft.Windows.Internal")
        namespace("Microsoft.Security")
        namespace("Microsoft.Windows")
    }
}
