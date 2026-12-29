import io.github.composefluent.winrt.build.projectionArtifactVersion

plugins {
    alias(libs.plugins.kotlinMultiplatform)
    id("winrt.prebuilt-projection")
    id("io.github.compose-fluent.windows-toolkit")
}

description = "Prebuilt Kotlin/WinRT projection for the Microsoft.WindowsAppSDK.AI metadata surface."

base {
    archivesName.set("winrt-projections-windows-app-sdk-ai")
}

val projectionWindowsSdkVersion = providers.gradleProperty("kotlinWinRT.projections.windowsSdkVersion")
    .orElse("10.0.26100.0")
val projectionWindowsAppSdkAiVersion = providers.gradleProperty("kotlinWinRT.projections.windowsAppSdkAiVersion")
    .orElse("2.5.5")
val projectionWindowsAppSdkAiArtifactVersion = providers.gradleProperty("kotlinWinRT.projections.windowsAppSdkAiArtifactVersion")
    .orElse(providers.provider { projectionArtifactVersion(projectionWindowsAppSdkAiVersion.get(), rootProject.version.toString()) })

version = projectionWindowsAppSdkAiArtifactVersion.get()

mavenPublishing {
    coordinates(group.toString(), "winrt-projections-windows-app-sdk-ai", version.toString())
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
        nugetPackage("Microsoft.WindowsAppSDK.AI", projectionWindowsAppSdkAiVersion.get()) {
            generateProjection = true
        }
        excludeNamespace("Windows")
        excludeNamespace("Microsoft.Foundation")
        excludeNamespace("Microsoft.Security")
        excludeNamespace("Microsoft.UI")
        excludeNamespace("Microsoft.Graphics.DirectX")
        excludeNamespace("Microsoft.Graphics.Display")
        excludeNamespace("Microsoft.Graphics.ImagingInternal")
        excludeNamespace("Microsoft.Graphics.Internal.Imaging")
        excludeNamespace("Microsoft.Windows.Internal")
        excludeNamespace("Microsoft.Windows.AI.GenerativeInternal")
        excludeNamespace("Microsoft.Windows.Management.Deployment")
        namespace("Microsoft.Graphics.Imaging")
        namespace("Microsoft.Windows.AI")
        namespace("Microsoft.Windows.Vision")
        namespace("Microsoft.Windows.VisionInternal")
        namespace("Microsoft.Windows.ImageCreationInternal")
        namespace("Microsoft.Windows.SemanticSearch")
        namespace("Microsoft.Windows.SemanticSearchInternal")
        namespace("Microsoft.Windows.Workloads")
        namespace("Microsoft.Windows.Private")
        namespace("Microsoft.Windows.PrivateCommon")
    }
}
