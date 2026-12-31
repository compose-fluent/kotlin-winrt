# Changelog

## Unreleased

## [0.2.0]

### Breaking Changes

- **Runtime and hosting.** Use `RuntimeScope.singleThreaded { … }` or `RuntimeScope.multiThreaded { … }` for the current thread and `WinAppHostScope.run { … }` for application hosting. Initialization now fails if COM reports an incompatible apartment mode (`RPC_E_CHANGED_MODE`). `WindowsAppSdkBootstrap` and `WindowsAppSdkLauncherSupport` were removed. The JVM helper `WinAppLauncherSupport` is marked `@InternalWinRTApi`.
- **WinUI and UWP names.** Update references to the 0.1.0 Gradle types `WinRTXamlConfiguration` and `CompileWinRTXamlTask` to `WinUIXamlConfiguration` and `CompileWinUIXamlTask`. The task name `generateWinRTXamlApplicationHeader` is unchanged. Code using interim `WinUi` or `Uwp` spellings should use `XamlFramework.WinUI`, `XamlFramework.UWP` and `WindowsApplicationModel.UWP`. The Gallery moved its UWP sources and manifest from `src/winui2Main` to `src/uwpMain`.
- **Generated declarations.** Review overrides and callbacks after regenerating bindings. Selected collections, event arguments, async operations, `CompositionObject.compositor` and compositor factory results are now non-null. Other WinRT references, including collection elements that can contain null, now preserve nullability. Eligible WinMD constant fields are emitted as Kotlin `const val` declarations.
- **Kotlin versions.** Builds and new IDE projects default to Kotlin 2.5.0. Kotlin 2.4.0 and 2.4.20 remain supported through version-specific compiler plugin and call-site lowering artifacts. Match both artifacts to your compiler if you select them manually.
- **IDE templates.** New projects resolve Kotlin/WinRT from Maven Central. IDE ZIPs no longer bundle `.kotlin-winrt/toolchain/repository`. For locally published builds, enable `mavenLocal()` under Advanced in the project wizard.
- **Compiler diagnostics.** WinMD `Deprecated` now produces Kotlin deprecation warnings. K2 FIR compares `ContractVersion` and `PreviousContractVersion` with `minWindowsVersion` and warns about unsafe WinRT casts, unsupported `Variant` arguments, constants outside the declared `Range` and thread crossings prohibited by `MarshalingBehavior`. Previously unchecked calls can fail builds that treat warnings as errors.

### New Features

- Build and package native UWP apps with `Windows.UI.Xaml` and WinUI 2 controls. The project wizard includes UWP/Native and UWP Control Library templates. The UWP Gallery demonstrates activation, notifications and background tasks.
- Register dependency properties with reified types, dispatch work with `DispatcherQueue.enqueueAsync` and test flags with Kotlin’s `in` operator. Projected structs gain operators and presets.
- Convert between `IBuffer` and byte arrays on JVM and Native. New stream and XAML extensions simplify I/O and UI code.
- Publish and consume Kotlin Archives (KAR) with Kotlin Gradle Plugin 2.5.0 on an opt-in basis. A Kotlin Toolchain 0.15.0 plugin and sample generate WinMD bindings for JVM and `mingwX64`.
- The Windows toolkit adds Azure Trusted Signing. The IDE adds unsafe-cast quick-fixes and an explicit Hot Reload action that restarts the application with fresh state.

### Improvements

- The compiler can fuse direct `.await()` calls on non-null WinRT operations. The runtime defers optional interface IDs, Native builds include less unused projection code and narrower R8 rules allow more unused value types and flags to be removed.
- Companion WinMD XML documentation feeds generated KDoc and IDE Quick Documentation. The IDE refreshes the XAML workspace and Toolbox and uses metadata for designer defaults and animation checks.
- The toolkit upgrades WinApp CLI to 0.9.0 and supports newer Windows SDK and Windows App SDK versions with a matching `GenXbf`.

### Bug and Issue Fixes

- [#33](https://github.com/compose-fluent/kotlin-winrt/issues/33) — Concurrent first WinRT calls could corrupt `WinRTTypeRegistry`. Registry and projection bootstrap now synchronize registration, and a case-folded name/IID index provides average O(1) lookup ([#35](https://github.com/compose-fluent/kotlin-winrt/pull/35), [#37](https://github.com/compose-fluent/kotlin-winrt/pull/37)).
- [#31](https://github.com/compose-fluent/kotlin-winrt/issues/31) — `IVector<ChainValidationResult>.add` on `HttpBaseProtocolFilter.ignorableServerCertificateErrors` no longer fails with `E_INVALIDARG`. Enum `valueType` adapters pass raw ABI integer values ([#34](https://github.com/compose-fluent/kotlin-winrt/pull/34), [#37](https://github.com/compose-fluent/kotlin-winrt/pull/37)).
- [#26](https://github.com/compose-fluent/kotlin-winrt/issues/26) — `generateWinRTXamlApplicationHeader` now passes WinMD paths in a response file via `--reference-list`, avoiding the Windows command-line limit caused by one `--reference` argument per file ([#28](https://github.com/compose-fluent/kotlin-winrt/pull/28)).
- Fixed Windows App SDK staging for self-contained deployments and corrected host environment propagation and idle session cleanup in packaged XAML Preview.

### Downloads and Requirements

- Download the signed x64 WinUI 3 Gallery (JVM or Native), UWP Gallery (Native), matching IDE ZIP, signing certificate and `SHA256SUMS.txt`. The WinUI 3 packages share an identity, so install one at a time. Framework-dependent packages need the matching Windows App Runtime.
- Use `0.2.0` for core libraries and the Windows toolkit on Maven Central. Prebuilt projections retain their metadata versions. Source builds require Windows x64, JDK 25, the Windows SDK and MSVC C++ tools.

### Release Boundaries

WinRT support covers the implemented JVM and `mingwX64` APIs. UWP uses a dedicated XAML compiler and targets Native because JVM startup remains blocked in AppContainer. XAML Preview and Hot Reload are development tools. Some edits require a rebuild and restart.

## [0.1.0]

The first Kotlin/WinRT release introduces a Kotlin language projection for Windows Runtime and WinUI 3. Build Windows applications with native controls using Kotlin/JVM or Kotlin/Native `mingwX64`, with runtime and projection behavior guided by Microsoft's CsWinRT and C++/WinRT implementations.

### What is included

- **WinRT runtime:** ABI calls, COM object identity and lifetime, activation, HRESULT/GUID/HSTRING handling, marshaling, generic interface signatures, delegates, collections, async bridges and Windows App SDK hosting for the implemented projection surface.
- **Metadata and generated APIs:** real WinMD ingestion, normalized metadata and Kotlin source generation for Windows SDK and NuGet components. Prebuilt Windows SDK, Windows.UI.Xaml, WebView2 and Windows App SDK projections retain their metadata baseline versions.
- **Kotlin authoring and compiler integration:** authored WinRT types, interface implementations, generated call sites, component hosting and native exports, with compiler artifacts for Kotlin 2.4.0 and 2.4.20.
- **WinUI XAML with Kotlin code-behind:** adjacent XAML/Kotlin files, typed named elements, event handlers, compiled bindings, styles, templates, resources, custom Kotlin types and XAML-declared properties. The pinned Kotlin-aware compiler produces XBF, with PRI and package staging handled by the toolkit.
- **Windows toolkit Gradle plugin:** automatic WinApp CLI provisioning, NuGet restore, projection generation, native payload staging, JVM launchers, Native executables, application resources, packaged development runs and MSIX packaging/signing. Release tags submit the matching plugin version to Gradle Plugin Portal. While Portal approval is pending, resolve `0.1.0` from Maven Central using the plugin ID mapping in the README.
- **IDE plugins:** separate packages for IntelliJ IDEA 2026.2.2, Android Studio Quail 4 and Android Studio Rabbit 2 Canary 2. Includes project/module templates, a bundled toolchain, Kotlin/XAML analysis and navigation, Gradle integration, JVM run/debug and development Hot Reload.
- **Kotlin WinUI Gallery:** shared JVM/Native application sources, 122 routes, 355 example documents, interactive controls, navigation/search and a selectable XAML/Kotlin source viewer. Layouts and assets are ported from the official WinUI Gallery with attribution; the application uses Windows App SDK 2.5.1.

### Downloads and requirements

Release assets contain signed JVM and Native Gallery MSIX packages, three IDE plugin ZIPs, the public Gallery signing certificate and `SHA256SUMS.txt`. Install one Gallery variant at a time; JVM and Native packages share one application identity. Install the matching Windows App Runtime for the framework-dependent packages and trust the verified signing certificate if it is not already trusted.

Core libraries and the Windows toolkit are published as `0.1.0` under `io.github.compose-fluent` on Maven Central. Prebuilt projection versions retain their SDK/metadata version, with dependencies on the `0.1.0` runtime. Gradle builds require JDK 25, a supported Kotlin compiler, Windows SDK and Windows C++ build tools. See the README for setup and examples.

### Initial-release boundaries

This release does not claim complete parity with every WinRT API or IDE distribution. Runtime and application sources support JVM and `mingwX64` for the implemented surface; IDE development transport and Hot Reload currently target JVM. XAML Preview is temporarily disabled. Hot Reload supports a bounded set of edits; other XAML changes and Kotlin code changes require rebuilding and restarting. Prebuilt projections, the Gallery and IDE templates use Windows App SDK 2.5.1.

[Source, usage instructions and third-party notices](https://github.com/compose-fluent/kotlin-winrt/tree/v0.1.0).
