# Kotlin XAML compilation

The same pipeline serves WinUI 3 (`XamlFramework.WinUI`) and the Windows SDK's
UWP XAML (`XamlFramework.UWP`). Setting `applicationModel` to
`WindowsApplicationModel.UWP` selects UWP for the application. XAML libraries and
projection modules select their framework explicitly in `build.gradle.kts`.

```kotlin
import io.github.composefluent.winrt.runtime.XamlFramework

windows {
    xaml { framework = XamlFramework.UWP }
}
```

The existing `winuiMain` source-set and `WinUIXaml` task names remain compatible and
do not select the framework. WinUI 2 controls also use the UWP framework, even
though their namespace is `Microsoft.UI.Xaml`. See the [UWP guide](../docs/UWP.md)
for complete application configuration and current runtime-validation limits.

The Windows toolkit discovers XAML beside Kotlin source files. A class-bearing
`views/MainPage.xaml` must have a sibling `views/MainPage.kt`; `x:Class` names the
Kotlin class, and its direct projected base must match the XAML root. No page
annotation or per-file Gradle registration is required.

```kotlin
class MainPage : Page() {
    override fun initializeComponent() {
        super.initializeComponent()
        // Named controls are now connected.
    }
    private fun onClick(sender: Any?, args: RoutedEventArgs) {
        output.text = "Clicked"
    }
}
```

The compiler plugin calls `initializeComponent()` after complete construction,
including secondary constructor bodies and constructor references. Consuming
Kotlin modules must enable the plugin as well. Named elements are generated
read-only instance properties. Access before connection fails explicitly. The
generated base initialization guards repeated and reentrant calls; a failed load
cannot be retried on the same instance. Ordinary
private event handlers are checked against the actual WinRT delegate signature.
An `x:Name` that conflicts with an existing property produces a source diagnostic;
it is never silently renamed.

Aggregated XAML pages use the WinRT composition and reference-tracking lifetime
contract on both targets. External COM references retain the Kotlin page, and
borrowed interface wrappers keep the native object alive until those wrappers
are released.

The build first analyzes declarations, then compiles isolated Kotlin semantic
symbols, generates XBF, and finally compiles application classes. Semantic
classes are never placed on the application's runtime classpath. XBF enters the
existing PRI staging pipeline with its relative resource path preserved.

The toolkit downloads [kotlin-xamlc 0.1.0-preview.8](https://github.com/compose-fluent/microsoft-ui-xaml/releases/tag/kotlin-xamlc-v0.1.0-preview.8)
(protocol 4, WinUI 3 2.7.2) into the Gradle user-home cache. The host follows
the Gradle JVM architecture. Override it with `windows.xaml.hostArch = "win-arm64"`
or `-PkotlinWinRT.xaml.hostArch=win-x64`. The host is independent of the app target.
Gradle verifies these SHA-256 digests before extraction and checks the manifest
and file checksums on local packages too. Custom packages can use protocol 3 or 4.

| Archive suffix | SHA-256 |
| --- | --- |
| `win-x64.zip` | `f4fbd1eb41a651fdc091c53167034d81f0c4143f7e22c6ba268dbdb9164ba177` |
| `uwp-win-x64.zip` | `964d67b6db8fb2b489b0e74ddfeeb879798ddf5cdd6bd44a9b1c796a39699845` |
| `win-arm64.zip` | `b6b29be988aa915255fd3e8d84e33217b0ca7b13d50cd12b1d96c9d1812d97ed` |
| `uwp-win-arm64.zip` | `1b3d3bdf1ee85b579a60423b43eabff4a56ed7b9aa319d4ec769134c3e2f11c3` |

WinUI uses the matching NuGet package's `tools/<arch>/GenXbf.dll`. UWP searches
the Windows SDK under `bin/<version>/XamlCompiler/<arch>` and `bin/<version>/<arch>`.
Here `<arch>` is `x64` or `arm64`.

With protocol 4, `x:FieldModifier` controls named Kotlin property visibility
(default public). Conditional namespaces guard connections, events and bindings.
Event overloads must have one compatible signature. A suspend handler starts on
the invoking thread and is cancelled on disconnect. After suspension, switch to
the UI dispatcher explicitly before accessing controls if needed.

For fork development, `-PkotlinWinRT.xaml.compilerDirectory=<directory>` selects
an unpacked compiler and `-PkotlinWinRT.xaml.genXbfDirectory=<tools-directory>`
overrides GenXbf discovery. This directory contains `<arch>/GenXbf.dll`. A custom release requires both
`kotlinWinRT.xaml.version` and `kotlinWinRT.xaml.sha256`. The `windows.xaml` DSL
also exposes these settings and `archiveUrl` for a custom distribution endpoint.
Local `compilerDirectory` overrides do not need download version/checksum settings.
Compiler inputs, declaration indexes and cache contexts carry the selected
framework; mismatched compiler/declaration frameworks are rejected.

JVM and `mingwX64` use the same declaration and implementation contracts, with
separate semantic compilations and final outputs. The backend supports compiled
bindings, template scopes, phased bindings, converters, notifications and deferred
loading. Unsupported forms fail at build time; there is no runtime string-XAML
fallback for pages. Target-specific execution and real UI acceptance are tracked separately
in `winui-gallery/XAML_MIGRATION.md` for WinUI and the
[UWP sample](../winrt-samples/uwp-app/README.md) for UWP. Current WinUI IDE features
are described in the [IDE guide](../winrt-compiler-plugin/ide/README.md). [Native UWP](../docs/UWP.md)
supports preview, Hot Reload and packaged `--debug-output`. JVM UWP remains
blocked by OpenJDK's AppContainer limitations.

## Library inputs and resources

Ordinary Kotlin model libraries publish a XAML schema and compiled typed
accessors through the existing Kotlin/WinRT library identity. Inferred public
property types and accessors are exported during the library compilation. These models
do not have to be authored Windows Runtime components. Consumer compilations
receive the schema and runtime registrar for both JVM and Native.
Declarations with Kotlin `DeprecationLevel.ERROR` or `HIDDEN` are omitted,
including unavailable accessors, constructors and enum entries. Warning-level
declarations remain available.

For libraries without XAML, the toolkit scans Kotlin sources before configuring
schema export. Function-only libraries and simple private or internal declarations
can skip export. Ambiguous declarations retain it so the Kotlin compiler can
determine visibility and inferred types. To disable export explicitly, use `windows { xaml { exportLibrarySchema = false } }` or
`-PkotlinWinRT.xaml.exportLibrarySchema=false`.

Classless XAML dictionaries can live in a library's resource source sets. They
compile to XBF and enter the existing AppX resource variants without generating
SDK projections or synthetic page connectors. Their relative resource paths are
preserved, so existing `ms-appx:///` dictionary URIs continue to resolve. NuGet
metadata remains a compiler input when projection generation is disabled.
Renaming or removing the last XAML input removes only this pipeline's stale
generated code and intermediate files; model-library schemas are preserved.

## Properties declared in XAML

`x:Properties` generates ordinary Kotlin properties on the page class, following
the upstream C# backend. Reference properties are nullable until initialized;
value properties begin with their zero value. An inherited or named-element
collision is reported rather than renamed.

```xml
<x:Properties>
    <x:Property Name="Heading" Type="x:String" DefaultValue="Welcome" />
    <x:Property Name="Count" Type="x:Int32" IsReadOnly="True" DefaultValue="2" />
</x:Properties>
```

Writable properties notify only when their value changes. Subscribe with
`addHeadingChanged(handler)` and remove with `removeHeadingChanged(handler)`,
using the mapped `PropertyChangedEventHandler`. `ChangedHandler` overrides the
event name; OneWay and TwoWay compiled bindings subscribe to that event.
`IsReadOnly="True"` generates a `val` without a change event.

Default values are assigned inside the guarded `initializeComponent()` load,
before loading XBF. Like the upstream `InitializeXProperties`, this initializes
backing fields without raising change events. Repeated initialization preserves
the property's current value. Literals use registered application enum and
`CreateFromString` factories or the existing SDK conversion. Explicit complex defaults use the upstream
`XamlReader.Load` fragment path with the page's namespaces preserved.
