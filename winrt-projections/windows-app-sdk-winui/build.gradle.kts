import io.github.composefluent.winrt.build.projectionArtifactVersion

plugins {
    alias(libs.plugins.kotlinMultiplatform)
    id("winrt.prebuilt-projection")
    id("io.github.compose-fluent.windows-toolkit")
}

description = "Prebuilt Kotlin/WinRT projection for the Microsoft.WindowsAppSDK.WinUI metadata surface."

base {
    archivesName.set("winrt-projections-windows-app-sdk-winui")
}

val projectionWindowsSdkVersion = providers.gradleProperty("kotlinWinRT.projections.windowsSdkVersion")
    .orElse("10.0.26100.0")
val projectionWindowsAppSdkWinUiVersion = providers.gradleProperty("kotlinWinRT.projections.windowsAppSdkWinUiVersion")
    .orElse("2.3.9")
val projectionWindowsAppSdkWinUiArtifactVersion = providers.gradleProperty("kotlinWinRT.projections.windowsAppSdkWinUiArtifactVersion")
    .orElse(providers.provider { projectionArtifactVersion(projectionWindowsAppSdkWinUiVersion.get(), rootProject.version.toString()) })

version = projectionWindowsAppSdkWinUiArtifactVersion.get()

mavenPublishing {
    coordinates(group.toString(), "winrt-projections-windows-app-sdk-winui", version.toString())
}

kotlin {
    jvm()
    mingwX64()
    sourceSets.commonTest.dependencies {
        implementation(kotlin("test"))
        implementation(libs.kotlinx.io.core)
        implementation(project(":winrt-projections:windows-sdk"))
    }
}

dependencies {
    commonMainCompileOnly(project(":winrt-projections:windows-sdk"))
    commonMainApi(project(":winrt-projections:windows-app-sdk-foundation"))
    commonMainApi(project(":winrt-projections:windows-app-sdk-interactive-experiences"))
    commonMainApi(project(":winrt-projections:windows-webview2"))
}

windows {
    packageReferences {
        windowsSdk(projectionWindowsSdkVersion.get(), includeExtensions = false, generateProjection = true)
        nugetPackage("Microsoft.WindowsAppSDK.WinUI", projectionWindowsAppSdkWinUiVersion.get()) {
            generateProjection = true
        }
        excludeNamespace("Windows")
        excludeNamespace("Microsoft.Web.WebView2")
        namespace("Microsoft.UI.Text")
        namespace("Microsoft.UI.Xaml")
        type("Windows.UI.Xaml.Interop.Type")
        type("Windows.UI.Xaml.Interop.NotifyCollectionChangedAction")
        type("Windows.UI.Xaml.Markup.ContentPropertyAttribute")
        type("Windows.UI.Xaml.StyleTypedPropertyAttribute")
        type("Windows.UI.Xaml.TemplatePartAttribute")
        type("Windows.UI.Xaml.TemplateVisualStateAttribute")
        type("Windows.UI.Xaml.Data.BindableAttribute")
        type("Windows.UI.Xaml.Markup.FullXamlMetadataProviderAttribute")
        type("Windows.UI.Xaml.Markup.MarkupExtensionReturnTypeAttribute")
        type("Windows.UI.Xaml.Media.Animation.ConditionallyIndependentlyAnimatableAttribute")
        type("Windows.UI.Xaml.Media.Animation.IndependentlyAnimatableAttribute")
        // CsWinRT's standalone test projection consumes the official Microsoft.WinUI assembly for this
        // control. Kotlin owns its WinUI projection, so emit the control while keeping WebView2 Core in
        // the separately published windows-webview2 artifact.
        excludeType("Microsoft.UI.Xaml.Controls.IWebView")
        excludeType("Microsoft.UI.Xaml.Automation.Peers.IWebView")
        excludeType("Microsoft.UI.Xaml.Automation.Peers.WebView")
        excludeAdditionNamespace("Windows.UI.Xaml.Media.Animation")
    }
}
