# Changelog

## Unreleased

## [0.2.0]

### Breaking Changes

- **Runtime and hosting.** Initialize the current thread with `RuntimeScope.singleThreaded { … }` or `RuntimeScope.multiThreaded { … }`. An incompatible COM apartment now fails with `RPC_E_CHANGED_MODE`. Use `WinAppHostScope.run { … }` for application hosting. `WindowsAppSdkBootstrap` and `WindowsAppSdkLauncherSupport` were removed.
- **Runtime contracts.** Shared value contracts moved to `:winrt-runtime:contracts`. The JVM helper `WinAppLauncherSupport` and cross-module runtime, preview and Hot Reload bridges now require `@InternalWinRTApi` opt-in.
- **Gradle and source sets.** Replace `WinRTXamlConfiguration` with `WinUIXamlConfiguration` and `CompileWinRTXamlTask` with `CompileWinUIXamlTask`. The task name `generateWinRTXamlApplicationHeader` is unchanged. Use `XamlFramework.WinUI`, `XamlFramework.UWP` and `WindowsApplicationModel.UWP`. The Gallery moved its UWP sources and manifest from `src/winui2Main` to `src/uwpMain`.
- **Generated bindings.** Regenerate projections and check overrides, callbacks and XAML handlers. Reference nullability now follows WinRT type metadata across APIs, callbacks, XAML properties and collection elements. Selected collections, event arguments, async operations, `CompositionObject.compositor` and compositor factory results are now non-null. Eligible WinMD constants become Kotlin `const val` declarations.
- **Generated hosts.** Clean and rebuild existing JVM and Native hosts once when upgrading from 0.1.0. The new launchers read deployment settings from `kotlin-winrt-host.properties` in the staged directory ([#24](https://github.com/compose-fluent/kotlin-winrt/pull/24)).
- **Kotlin versions.** Source builds and new IDE projects default to **Kotlin 2.5.0**. Kotlin 2.4.0 and 2.4.20 remain supported. Match both the compiler plugin and call-site lowering artifacts to your compiler. Shared Native libraries and cinterops retain the 2.4.0 ABI ([#30](https://github.com/compose-fluent/kotlin-winrt/pull/30)).
- **IDE templates.** New projects resolve Kotlin/WinRT from Maven Central. The IDE no longer bundles `.kotlin-winrt/toolchain/repository`. Enable `mavenLocal()` under **Advanced** in the wizard to use local publications.
- **Compiler warnings.** WinMD `Deprecated` produces Kotlin deprecation warnings. K2 FIR checks `ContractVersion` and `PreviousContractVersion` against `minWindowsVersion` and flags unsafe WinRT casts, unsupported `Variant` arguments, constants outside `Range` and thread crossings forbidden by `MarshalingBehavior`. Review these diagnostics before building with `-Werror`.

### New Features

- **XAML compiler.** Kotlin/WinRT pins `kotlin-xamlc 0.1.0-preview.8`, synced with WinUI 3 2.7.2. Gradle selects and verifies the WinUI or UWP compiler and matching GenXbf tools for `win-x64` and `win-arm64` hosts. Protocol v4 carries `x:FieldModifier` and conditional XAML queries through to Kotlin. Generated code checks Windows `ApiInformation` before connecting elements, events and bindings.
- **XAML code-behind.** Events select a unique compatible overload and accept `suspend` handlers. Disconnecting a subscription cancels its running handlers. Use `WinUIXamlBindings.initialize()`, `update()`, `stopTracking()` and `setDataRoot()` to control compiled bindings. Custom `MarkupExtension` types participate in XAML metadata lookup. Utility libraries without XAML schema contributions skip schema export.
- **XAML editing.** The IDE resolves, completes and renames `x:Uid` across localized `.resw` files. It recognizes conditional namespaces and uses `d:*` and `mc:Ignorable` for design-time analysis and preview.
- **UWP and WinUI 2.** Build and package `Windows.UI.Xaml` applications with WinUI 2 controls, a pinned UWP XAML compiler and an AppContainer host that initializes WinRT in the multithreaded apartment. The wizard adds UWP/Native and UWP Control Library templates. The signed Kotlin/Native UWP Gallery MSIX demonstrates a Mica title bar, Windows notifications, scheduled tasks and out-of-process background activation.
- **Project-backed XAML Preview** ([#25](https://github.com/compose-fluent/kotlin-winrt/pull/25)). Editable preview returns for WinUI 3 on JVM and Kotlin/Native and for UWP on Kotlin/Native. Preview renders compiled project controls and resources. An SDK-only canvas can render while the project builds. Zoom, drag controls from the Toolbox, inspect the Visual Tree and write changes through the Properties Inspector. Edit Grid layouts, data templates, implicit styles, storyboards and visual states. Capture includes popups, flyouts, video and DirectX content.
- **Kotlin/Native Hot Reload** ([#25](https://github.com/compose-fluent/kotlin-winrt/pull/25)). Apply supported edits to a running app. For changes that require a restart, the IDE can rebuild incrementally, restore recoverable UI state and reconnect the Native debugger. A separate reload action explicitly resets application state.
- **Four Windows deployment formats** ([#24](https://github.com/compose-fluent/kotlin-winrt/pull/24)). Choose packaged or unpackaged output with either framework-dependent or self-contained deployment without editing Gradle settings. Each task graph produces its own layout and reports. The staged host properties let all four reuse compiled hosts, executables and JVM images.
- **Modular Windows App SDK** ([#37](https://github.com/compose-fluent/kotlin-winrt/pull/37)). Seven projection modules map one-to-one to the components of the official `Microsoft.WindowsAppSDK` 2.7.2 NuGet metapackage. Depend on individual components or keep `:winrt-projections:windows-app-sdk` as the compatible umbrella dependency.
- **R8 and ProGuard** ([#37](https://github.com/compose-fluent/kotlin-winrt/pull/37)). Opt into lazy registration so shrinkers can remove unused projections. The toolkit generates XAML `-keep` rules and ships narrow consumer rules for runtime and projected types.
- **Kotlin APIs.** Register `DependencyProperty` values with reified types, schedule work with `DispatcherQueue.enqueueAsync` and test flags with `in` (`contains`). Projected structs gain operators and presets. JVM and Native support `IBuffer` conversion to and from `ByteArray`, plus stream and XAML extensions.
- **WinMD semantics and documentation.** In addition to the metadata used for compiler warnings, projections now account for `Feature`, `Threading`, `DualApiPartition`, `GCPressure` and `Variant`/`HasVariant`. The designer uses XAML control contracts, `IndependentlyAnimatable` and `MUXPropertyDefaultValue` for editing and defaults. Companion WinMD XML feeds generated KDoc and IDE Quick Documentation. Alt+Enter offers fixes for unsafe casts, dependent animations and non-null event arguments.
- **Kotlin Archive and Kotlin Toolchain.** Opt into Kotlin Archive (KAR) publication and consumption with Kotlin Gradle Plugin 2.5.0. Kotlin Toolchain 0.15.0 gains a project wizard option and a JVM and `mingwX64` sample. Its local plugin generates WinMD projections and compiles XAML resources to XBF with a declaration index.
- **WinApp CLI and signing.** The toolkit upgraded through WinApp CLI 0.8 ([#29](https://github.com/compose-fluent/kotlin-winrt/pull/29)) to 0.9.0. Gradle supports Azure Trusted Signing. The IDE integrates DevTools, `ask` lookup and certificate inspection.

### Improvements

The [#37](https://github.com/compose-fluent/kotlin-winrt/pull/37) benchmarks compared 113 matched scenarios. Each ratio is the median of the per-scenario Kotlin times divided by their respective reference times. Lower is faster.

| Target | Reference | Median time ratio | Scenarios faster than reference |
| --- | --- | ---: | ---: |
| Kotlin/JVM | CsWinRT 2.2.0 | 0.24× (4.17× faster) | 106 of 113 |
| Kotlin/Native (`mingwX64`) | C++/WinRT 3.0.260818.1 | 1.83× | 20 of 113 |

- **JVM calls.** 62 scenarios measured zero allocation. The runtime adds a native C bridge (ABI 8), hoists FFM handles, caches `PropertyValue` dispatch with a polymorphic inline cache, compacts COM callable wrapper (CCW) ownership and uses an open-addressed runtime callable wrapper (RCW) identity table.
- **Native calls** ([#27](https://github.com/compose-fluent/kotlin-winrt/pull/27), [#36](https://github.com/compose-fluent/kotlin-winrt/pull/36), [#37](https://github.com/compose-fluent/kotlin-winrt/pull/37)). The compiler can fuse direct `.await()` calls on non-null operations. For an immediately awaited, already-completed `IAsyncAction`, the fast path saved 212–225 ns/op and three allocations per operation in two paired runs against the preceding Kotlin build ([#36](https://github.com/compose-fluent/kotlin-winrt/pull/36)). Removing obsolete single-word thunks and hot-path `memset` calls reduced the combined size of 22 audited Native symbols by 76.1%. Automated tests check JVM bytecode and Native LLVM disassembly for regressions.
- **COM lifetime.** Call leases keep references alive through reentrant disposal. Owners hold cleanup tokens, stale RCW and CCW weak identities are reclaimed, and JVM reclamation is sharded without extra cleaner threads. Single event subscriptions avoid lookup maps. Cross-apartment caches are allocated on first use. JVM deployment calls capture `GetLastError` at the FFM call boundary.
- **Projection builds.** Gradle caches shared generation, generates Kotlin/Native implementations on demand and compiles XAML applications and their schema in one Kotlin pass. Extracting `:winrt-runtime:contracts` lets tooling use value types independently of the COM runtime. Measured JVM and Native projection artifacts shrank by 38%–46% while retaining `kotlin-reflect` metadata and stack-trace line numbers ([#37](https://github.com/compose-fluent/kotlin-winrt/pull/37)). The runtime defers optional IIDs, Native builds select less unused code and `Color` formatting no longer pulls in `HexFormat`.
- **IDE compatibility.** Plugin builds target IntelliJ IDEA 2026.3, Android Studio Rabbit 3 (2026.2) and Android Studio Stingray 2 Canary 2 (2026.3). The `until-build` limit is open-ended.
- **IDE and wizard.** Core panels, the XAML Preview workspace, Toolbox and native color picker share a Jewel-based design. The wizard looks up versions on Maven Central with 0.2.0 as its minimum and offline fallback. With the Gradle wrapper bundled and the local repository removed, IDE ZIPs measure about 10.9 MiB. The [0.1.0 release](https://github.com/compose-fluent/kotlin-winrt/releases/tag/v0.1.0) ZIPs were 27.9 MiB and an intermediate snapshot reached 45.8 MiB (48.1 MB).
- **SDK selection.** Newer Windows SDK and Windows App SDK versions are supported when a matching `GenXbf` is available.

### Bug and Issue Fixes

- [#33](https://github.com/compose-fluent/kotlin-winrt/issues/33) — Concurrent first WinRT calls could corrupt `WinRTTypeRegistry`. Registry and projection bootstrap now synchronize registration, and a case-folded name/IID index provides average O(1) lookup ([#35](https://github.com/compose-fluent/kotlin-winrt/pull/35), [#37](https://github.com/compose-fluent/kotlin-winrt/pull/37)).
- [#31](https://github.com/compose-fluent/kotlin-winrt/issues/31) — `IVector<ChainValidationResult>.add` on `HttpBaseProtocolFilter.ignorableServerCertificateErrors` no longer fails with `E_INVALIDARG`. Enum `valueType` adapters pass raw ABI integer values ([#34](https://github.com/compose-fluent/kotlin-winrt/pull/34), [#37](https://github.com/compose-fluent/kotlin-winrt/pull/37)).
- [#26](https://github.com/compose-fluent/kotlin-winrt/issues/26) — `generateWinRTXamlApplicationHeader` now passes WinMD paths in a response file via `--reference-list`, avoiding the Windows command-line limit caused by one `--reference` argument per file ([#28](https://github.com/compose-fluent/kotlin-winrt/pull/28)).
- **Windows deployment** ([#24](https://github.com/compose-fluent/kotlin-winrt/pull/24)). Fixed self-contained and unpackaged Windows App SDK staging, merging of `package.appxfragment` registrations and discovery of staged assets by `WinAppHostScope`. Missing runtime DLLs can be supplied from the matching framework MSIX.
- **Packaged preview.** The generated C launcher propagates `KOTLIN_WINRT_XAML_PREVIEW` so preview hosts stay isolated. Idle hosts now shut down. Fixed preview toolbar layout and contrast.
- **COM and collections.** Fixed composable reference disposal and Fast ABI ownership during reentrant `QueryInterface` calls. Removing an event subscription by token releases its handler. Collection adapters retain interface results and preserve null elements.
- **Metadata and builds.** Corrected `AssemblyRef` row-width parsing before generic tables, preserved generated filenames after case-only authoring renames and fixed default Kotlin Multiplatform hierarchy template warnings. IDE version lookup now follows NuGet HTTP 302 redirects.
- **Gallery.** Shimmer animations now stop before the WinUI compositor shuts down. Fixed UWP startup theme selection and camera source binding.

### Downloads and Requirements

- Download the signed x64 WinUI 3 Gallery (JVM or Native), UWP Gallery (Native), matching IDE ZIP, signing certificate and `SHA256SUMS.txt`. Install only one WinUI 3 Gallery at a time because both share a package identity. Framework-dependent WinUI 3 packages need the matching Windows App Runtime.
- Use `0.2.0` for core libraries and the Windows toolkit on Maven Central. Prebuilt projections retain their metadata versions. Source builds require Windows x64, JDK 25, the Windows SDK and MSVC C++ tools.

### Release Boundaries

WinRT support covers the implemented JVM and `mingwX64` APIs. UWP applications target Native because JVM startup remains blocked in AppContainer. XAML Preview and Native Hot Reload are enabled for development. Native Release and JVM production builds disable the development transports. Some edits still require a rebuild and restart.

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
