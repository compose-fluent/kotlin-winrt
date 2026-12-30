import io.github.composefluent.winrt.build.projectionArtifactVersion

plugins {
    alias(libs.plugins.kotlinMultiplatform)
    id("winrt.prebuilt-projection")
    id("io.github.compose-fluent.windows-toolkit")
}

description = "Prebuilt Kotlin/WinRT projection for the Microsoft.WindowsAppSDK.InteractiveExperiences metadata surface."

base {
    archivesName.set("winrt-projections-windows-app-sdk-interactive-experiences")
}

val projectionWindowsSdkVersion = providers.gradleProperty("kotlinWinRT.projections.windowsSdkVersion")
    .orElse("10.0.26100.0")
val projectionWindowsAppSdkInteractiveExperiencesVersion = providers.gradleProperty("kotlinWinRT.projections.windowsAppSdkInteractiveExperiencesVersion")
    .orElse("2.1.9")
val projectionWindowsAppSdkInteractiveExperiencesArtifactVersion = providers.gradleProperty("kotlinWinRT.projections.windowsAppSdkInteractiveExperiencesArtifactVersion")
    .orElse(providers.provider { projectionArtifactVersion(projectionWindowsAppSdkInteractiveExperiencesVersion.get(), rootProject.version.toString()) })

version = projectionWindowsAppSdkInteractiveExperiencesArtifactVersion.get()

mavenPublishing {
    coordinates(group.toString(), "winrt-projections-windows-app-sdk-interactive-experiences", version.toString())
}

kotlin {
    jvm()
    mingwX64()
    sourceSets.commonTest.dependencies {
        implementation(kotlin("test"))
        // The test binary supplies the SDK that owns WindowsAppSDKContract's ApiContractAttribute.
        implementation(project(":winrt-projections:windows-sdk"))
    }
}

dependencies {
    commonMainCompileOnly(project(":winrt-projections:windows-sdk"))
}

windows {
    packageReferences {
        windowsSdk(projectionWindowsSdkVersion.get(), includeExtensions = false, generateProjection = true)
        nugetPackage("Microsoft.WindowsAppSDK.InteractiveExperiences", projectionWindowsAppSdkInteractiveExperiencesVersion.get()) {
            generateProjection = true
        }
        excludeNamespace("Windows")
        excludeNamespace("Microsoft.UI.Composition.SystemBackdrops")
        namespace("Microsoft.Foundation")
        namespace("Microsoft.Graphics")
        namespace("Microsoft.UI")
    }
}
