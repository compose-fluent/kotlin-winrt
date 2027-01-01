<h1><img src="docs/Assets/icon.svg" alt="kotlin-winrt logo" height="48" valign="middle"> Kotlin/WinRT</h1>

[![Release](https://github.com/compose-fluent/kotlin-winrt/actions/workflows/release.yml/badge.svg)](https://github.com/compose-fluent/kotlin-winrt/actions/workflows/release.yml)
[![Gradle Plugin Portal](https://img.shields.io/gradle-plugin-portal/v/io.github.compose-fluent.windows-toolkit)](https://plugins.gradle.org/plugin/io.github.compose-fluent.windows-toolkit)
[![Snapshot](https://github.com/compose-fluent/kotlin-winrt/actions/workflows/publish-snapshot.yml/badge.svg?branch=master)](https://github.com/compose-fluent/kotlin-winrt/actions/workflows/publish-snapshot.yml)
[![Native](https://img.shields.io/badge/Kotlin%2FNative-mingwX64-blue)](#requirements)
[![JVM](https://img.shields.io/badge/JVM-JDK%2025-blue)](#requirements)

**Build Windows apps with Kotlin, XAML and native WinUI 3 controls.**

Kotlin/WinRT projects Windows Runtime APIs into Kotlin. Share application code and XAML between **Kotlin/Native `mingwX64` and Kotlin/JVM**, and use Gradle to generate API bindings, compile XAML and package your app. The project uses **Windows App SDK 2.7.2**.

Kotlin/WinRT also includes a [UWP `Windows.UI.Xaml` application path](docs/UWP.md) with AppContainer hosting, Windows SDK XAML compilation (via the published UWP `kotlin-xamlc` archive) and WinUI 2 support. Native UWP runs in AppContainer, where JVM startup remains blocked.

![Kotlin WinUI Gallery home running on Windows](docs/Assets/winui-gallery.jpg)

*The Kotlin WinUI Gallery runs the same Kotlin/XAML application on both targets. [See examples and downloads](#gallery-and-downloads).*

## Quick start

### Requirements

- **Windows x64**, with **JDK 25** and the Gradle **9.4.0** wrapper.
- Visual Studio / Build Tools with **Desktop development with C++** and **Windows SDK 10.0.26100.0**.
- **Windows Developer Mode** for AppX development runs.
- Kotlin **2.5.0** is the default for source builds and new IDE projects. The toolkit also supports **2.4.0** and **2.4.20**.

The Gradle toolkit provisions WinApp CLI and the Kotlin-aware XAML compiler, restores NuGet packages and stages the native runtime files. Build from an ordinary terminal; the toolkit discovers the installed C++ build tools.

### Run the Gallery

Clone the repository and launch the Native application with AppX identity:

```powershell
git clone --recursive https://github.com/compose-fluent/kotlin-winrt.git
cd kotlin-winrt
.\gradlew.bat :winui-gallery:runWinAppPackageMingwX64MainDebugExecutable --args=Home --detach
```

To run the JVM target instead:

```powershell
.\gradlew.bat :winui-gallery:runWinAppPackageWinuiJvmMain --args=Home --detach
```

Run one target at a time. AppX development tasks register a `.dev` package and launch the application with package identity, including `ms-appx:///` resource access. They do not require signing an MSIX. Use these `runWinAppPackage...` tasks as the default development entry point.

### Create your application

Use a Kotlin Multiplatform project with **both `mingwX64` and JVM targets**:

```text
hello-winrt/
  settings.gradle.kts
  app/                 # Shared Kotlin/XAML sources, manifest and icons
  winrt-projections/   # Shared generated Windows SDK and WinUI APIs
```

Configure `settings.gradle.kts` to resolve plugins from the [Gradle Plugin Portal](https://plugins.gradle.org/plugin/io.github.compose-fluent.windows-toolkit) and runtime libraries from Maven Central:

```kotlin
pluginManagement {
    repositories {
        gradlePluginPortal()
        mavenCentral()
    }
}

dependencyResolutionManagement {
    repositories {
        mavenCentral()
    }
}

rootProject.name = "hello-winrt"
include(":app", ":winrt-projections")
```

Follow the [WinUI quick start](docs/QUICKSTART.md) for the complete Gradle files, manifest setup and `Application.start` entry point. It uses toolkit **0.2.0** (`id("io.github.compose-fluent.windows-toolkit") version "0.2.0"`) from the Gradle Plugin Portal, runtime libraries from Maven Central, Windows App SDK **2.7.2**, and a shared `winuiMain` source set.

Place `MainWindow.xaml` beside `MainWindow.kt` under `app/src/winuiMain/kotlin/sample/hello/`:

```xml
<Window x:Class="sample.hello.MainWindow"
        xmlns="http://schemas.microsoft.com/winfx/2006/xaml/presentation"
        xmlns:x="http://schemas.microsoft.com/winfx/2006/xaml"
        Title="Hello Kotlin">
    <StackPanel Spacing="12" Padding="24">
        <TextBlock x:Name="Greeting" Text="Hello from Kotlin WinRT" />
        <Button Content="Say hello" Click="onHelloClick" />
    </StackPanel>
</Window>
```

```kotlin
package sample.hello

import microsoft.ui.xaml.RoutedEventArgs
import microsoft.ui.xaml.Window

class MainWindow : Window() {
    private fun onHelloClick(sender: Any?, args: RoutedEventArgs) {
        Greeting.text = "Hello from Kotlin code-behind"
    }
}
```

The compiler generates typed named-element access and initializes the XAML component after construction. Gradle compiles the shared sources for both targets.

Once the [application setup](docs/QUICKSTART.md) is complete, run either target with AppX identity:

```powershell
.\gradlew.bat :app:runWinAppPackageMingwX64MainDebugExecutable --detach
.\gradlew.bat :app:runWinAppPackageJvmMain --detach
```

## What you can build

- Call WinRT APIs through Kotlin-idiomatic generated bindings, including activation, delegates, `suspend` async bridges, collections, metadata diagnostics (`@Deprecated`, `@RequiresWindowsSdk`) and WinMD KDoc.
- Run the [Kotlin Toolchain 0.15.0 sample](docs/KOTLIN_TOOLCHAIN.md) on JVM and Windows x64 with Kotlin Archives and a local WinMD generation plugin.
- Write WinUI 3 and UWP XAML layouts with Kotlin code-behind, named controls, events, compiled bindings, Conditional XAML, `MarkupExtension`, resources and templates.
- [Generate the APIs you need](docs/USAGE.md#projecting-winrt-apis) from Windows SDK, NuGet or local WinMD files. Share the generated module between libraries. Existing projects can still select [prebuilt projections](docs/USAGE.md#prebuilt-projections) explicitly.
- Build JVM launchers and Native executables, author WinRT components, and create/sign MSIX packages through Gradle.

The implementation follows Microsoft's [CsWinRT](https://github.com/microsoft/CsWinRT) and [C++/WinRT](https://github.com/microsoft/cppwinrt) projection model. See [CHANGELOG.md](CHANGELOG.md) for release notes and changes.

## Gallery and downloads

The **Kotlin WinUI Gallery** contains 122 routes and 355 example documents, with interactive controls and a XAML/Kotlin source viewer. Layouts and assets are ported from the official WinUI Gallery with [third-party attribution](winui-gallery/THIRD-PARTY-NOTICES.md).

Download from the [0.2.0 release](https://github.com/compose-fluent/kotlin-winrt/releases/tag/v0.2.0):

| Asset | Purpose |
| --- | --- |
| `Kotlin-WinUI-Gallery-0.2.0-mingwX64.msix` | Native Gallery |
| `Kotlin-WinUI-Gallery-0.2.0-jvm.msix` | Gallery with a bundled JVM runtime |
| `Kotlin-UWP-Gallery-0.2.0-mingwX64.msix` | Native UWP Gallery |
| `kotlin-winrt-ide-0.2.0-<variant>.zip` | IDE plugin |
| `winui-gallery-signing.cer` | Public package signing certificate |
| `SHA256SUMS.txt` | Download checksums |

Install one WinUI 3 Gallery variant at a time because the JVM and Native packages share an identity. The UWP Gallery has a separate identity. Framework-dependent WinUI 3 packages require the matching Windows App Runtime. If the signer is not already trusted, verify and trust the supplied public certificate before installing. See the [Gallery guide](winui-gallery/README.md) for source builds and packaging.

## Optional IDE plugin

The IDE plugin adds completion, navigation, diagnostics, project templates and run/debug integration. Install the matching ZIP with **Settings → Plugins → Install Plugin from Disk**. Its project wizard covers WinUI 3, Native WinUI, UWP XAML, WinUI/UWP Control Library, Console, Authored Component, AppX Resource Library and Shared Projection templates, supports choosing **Gradle (Kotlin DSL)** or **Kotlin Toolchain 0.15.0**, and resolves the latest published Kotlin/WinRT version by default (falling back to the plugin's bundled release version).

| ZIP variant | IDE SDK used to build and validate it |
| --- | --- |
| `idea-263` | IntelliJ IDEA 2026.3.2 |
| `as-262` | Android Studio Rabbit 3 / 2026.2.3.6 |
| `as-canary-263` | Android Studio Stingray 2 Canary 2 / 2026.3.2.2 |

Development builds offer XAML Preview (SDK-only and project-code) and Hot Reload for WinUI 3 and Kotlin/Native UWP, plus Native LLDB debugging and packaged `--debug-output`. JVM UWP AppContainer startup remains blocked. See [IDE setup](winrt-compiler-plugin/ide/README.md), [UWP applications](docs/UWP.md) and [Hot Reload](winrt-runtime/HOT_RELOAD.md) for supported edits and current limitations.

## Further reading

[WinUI quick start](docs/QUICKSTART.md) · [UWP applications](docs/UWP.md) · [Usage and packaging](docs/USAGE.md) · [Gallery](winui-gallery/README.md) · [Compiler](winrt-compiler-plugin/README.md) · [Release procedure](docs/RELEASING.md) · [Benchmarks](winrt-benchmarks/README.md)
