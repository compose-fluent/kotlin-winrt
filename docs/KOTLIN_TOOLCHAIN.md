# Kotlin Toolchain 0.15.0 on Windows

The [console sample](../winrt-samples/kotlin-toolchain-sample/) calls Windows from shared Kotlin on JVM and Kotlin/Native x64. The [JetBrains 0.15.0 release](https://github.com/JetBrains/kotlin-toolchain/releases/tag/v0.15.0) includes KAR resolution and defaults to Kotlin 2.5.0. The [Windows wrapper](../winrt-samples/kotlin-toolchain-sample/kotlin.bat) comes from [JetBrains' release repository](https://packages.jetbrains.team/maven/p/amper/amper/org/jetbrains/kotlin/kotlin-cli/0.15.0/kotlin-cli-0.15.0-wrapper.bat) and pins the distribution SHA-256. The wrapper in the tagged upstream source tree points to a development build.

## Verify from a checkout

Use Windows x64, PowerShell 7.3 or later, JDK 25 with `JAVA_HOME` set, and the [Windows build prerequisites](../README.md), including the 10.0.26100.0 SDK. Allow downloads on the first run. From the repository root run

```powershell
.\winrt-samples\kotlin-toolchain-sample\Verify.ps1
```

The [script](../winrt-samples/kotlin-toolchain-sample/Verify.ps1) uses the Gradle wrapper only to publish local dependencies. It runs `publishAllPublicationsToIdeToolchainRepository` on the runtime, contracts, authoring, compiler plugin and both call-site modules, metadata, generator and Windows SDK with these properties.

```powershell
"-Pkotlin.publicationFormat=KOTLIN_ARCHIVE"
"-Pwinrt.releaseTag=v0.1.0-b16"
"-Pwinrt.ide.repository=<absolute path to the local Maven repository>"
```

`0.1.0-b16` is a local verification version. The SDK coordinate follows the metadata version. Use a dedicated repository, separate from legacy publications. The script checks the four root archives and their Gradle module metadata, copies the sample and SDK union WinMD into a temporary workspace, then builds, tests and runs each target. It removes the workspace on exit. To keep the publications for another run, pass `-Repository <path>`, then reuse that directory with `-SkipPublication -Repository <path>`. Use `-WinMD <path>` to select another installed copy of `Windows.winmd`.

## Run the CLI directly

To work in the sample directory, first publish to an explicit local repository. The Windows wrapper honors `KOTLIN_CLI_JAVA_HOME` for the CLI. The `jdk` setting in the module controls compilation. `mavenLocal` reads the path in `maven.repo.local`. Use forward slashes inside the launcher's JVM options.

```powershell
$repo = Join-Path $env:TEMP 'winrt-kar'
.\winrt-samples\kotlin-toolchain-sample\Verify.ps1 -Repository $repo
Set-Location winrt-samples\kotlin-toolchain-sample
$kits = (Get-ItemProperty 'HKLM:\SOFTWARE\WOW6432Node\Microsoft\Windows Kits\Installed Roots').KitsRoot10
New-Item -ItemType Directory -Force .kotlin\sdk | Out-Null
Copy-Item "$kits\UnionMetadata\10.0.26100.0\Windows.winmd" .kotlin\sdk\Windows.winmd
Copy-Item "$kits\bin\10.0.26100.0\XamlCompiler" .kotlin\sdk -Recurse
$env:KOTLIN_CLI_JAVA_HOME = $env:JAVA_HOME
$env:KOTLIN_CLI_JAVA_OPTIONS = '"-Dmaven.repo.local=' + $repo.Replace('\', '/') + '"'
.\kotlin.bat --version
.\kotlin.bat build -m jvm-app -p jvm
.\kotlin.bat test -m shared -p jvm
.\kotlin.bat run -m jvm-app --jvm-args=--enable-native-access=ALL-UNNAMED
.\kotlin.bat build -m windows-app -p mingwX64
.\kotlin.bat test -m shared -p mingwX64
.\kotlin.bat run -m windows-app
```

`build`, `test` and `run` take `--project-dir` and `--build-dir`. Use a fresh build directory after republishing changed metadata at the same version. During validation, reusing an earlier project cache kept a previous resolution failure.

### Observed output

```text
Kotlin Toolchain version 0.15.0 (cfb9126, 2026-12-09)
JVM example.org WinRT #FF336699 length=5.0 bytes=4
mingwX64 example.org WinRT #FF336699 length=5.0 bytes=4
```

[WindowsSmoke.kt](../winrt-samples/kotlin-toolchain-sample/shared/src/WindowsSmoke.kt) opens a multithreaded runtime scope, reads the URI host and JSON fields, and checks the buffer and asynchronous memory-stream round trips. The projected `JsonObject.parse` returns `JsonObject?`, so the sample checks it with `checkNotNull`. The [shared test](../winrt-samples/kotlin-toolchain-sample/shared/test/WindowsSmokeTest.kt) also checks the color and vector result. The JVM and Native test runners each passed `roundTrip`.

## Configure a project

Use the [project file](../winrt-samples/kotlin-toolchain-sample/project.yaml) to register the included plugin module. Version 0.15.0 supports [local plugin modules](https://github.com/JetBrains/kotlin-toolchain/blob/v0.15.0/docs/src/reference/project.md#plugins). Copy the `winrt` directory into another project to reuse it.

```yaml
modules:
  - jvm-app
  - shared
  - windows-app
  - winrt

plugins:
  - ./winrt
```

The [shared module](../winrt-samples/kotlin-toolchain-sample/shared/module.yaml) selects six roots from the SDK and applies the Kotlin compiler plugin to the compilation containing the generated declarations.

```yaml
product:
  type: kmp/lib
  platforms: [jvm, mingwX64]

repositories:
  - mavenLocal

dependencies:
  - io.github.compose-fluent:winrt-runtime:0.1.0-b16
  - io.github.compose-fluent:winrt-authoring:0.1.0-b16
  - org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2

plugins:
  winrt:
    enabled: true
    metadata: ../.kotlin/sdk/Windows.winmd
    types:
      - Windows.Foundation.Uri
      - Windows.Data.Json.JsonObject
      - Windows.Foundation.Numerics.Vector2
      - Windows.UI.Color
      - Windows.Storage.Streams.Buffer
      - Windows.Storage.Streams.InMemoryRandomAccessStream

settings:
  kotlin:
    compilerPlugins:
      - id: io.github.composefluent.winrt.compiler
        dependency: io.github.compose-fluent:winrt-compiler-plugin:0.1.0-b16
        options:
          minWindowsVersion: 10.0.19041.0

  jvm:
    jdk:
      version: 25
    test:
      freeJvmArgs: ["--enable-native-access=ALL-UNNAMED"]
```

The [JVM app](../winrt-samples/kotlin-toolchain-sample/jvm-app/module.yaml) uses `product: jvm/app`. The [Native app](../winrt-samples/kotlin-toolchain-sample/windows-app/module.yaml) uses `product: windows/app` with `settings.native.entryPoint` set to the fully qualified Kotlin main function. Both depend on `../shared` and declare `mavenLocal` for transitive resolution.

### WinMD generation and compiler checks

The [plugin module](../winrt-samples/kotlin-toolchain-sample/winrt/module.yaml) uses `product: jvm/amper-plugin`, `pluginInfo.settingsClass` and the published `winrt-generator` JVM dependency. The [Kotlin action](../winrt-samples/kotlin-toolchain-sample/winrt/src/Projection.kt) uses `@Configurable`, `@TaskAction`, `@Input` and `@Output` from `org.jetbrains.amper.plugins`. It calls the existing generator with `--winmd`, `--output` and one `--type` per selection. The [plugin declaration](../winrt-samples/kotlin-toolchain-sample/winrt/plugin.yaml) contributes that output directly to compilation.

```yaml
tasks:
  projectWinMD:
    action: !io.github.composefluent.winrt.toolchain.projectWinMD
      metadata: ${pluginSettings.metadata}
      types: ${pluginSettings.types}
      sources: ${taskOutputDir}

generated:
  sources:
    - language: kotlin
      directory: ${tasks.projectWinMD.action.sources}
```

With SDK 10.0.26100.0, `:shared:projectWinMD@winrt` wrote 65 Kotlin sources and three support tables. Both compilers received `io.github.composefluent.winrt.compiler` and its dependencies. JVM bytecode for `Uri.getHost()` called `winRTJvmGetString` at slot 11. The verification script adds an uncalled method marked `@WinRTSupportedOSPlatform("windows10.0.22621.0")` and an unguarded caller only in the temporary copy. It requires the FIR warning for the configured minimum 10.0.19041.0 on both targets.

## Archive resolution and limits

Keep the root `.module` files, classified files and platform JARs alongside the KARs. Gradle's default publication format remains unchanged. KGP 2.5.0 packed this checkout's compatible Kotlin/Native 2.4.0 KLIBs. The CLI used the 2.5.0 compiler and the corresponding base compiler-plugin coordinate.

- JVM follows the root metadata to the JVM JARs. Native extracts platform KLIBs for `winrt-runtime`, `winrt-runtime-contracts` and `winrt-authoring`, including the runtime's `winrtCom` and `winrtString` cinterops.
- The [0.15.0 resolver](https://github.com/JetBrains/kotlin-toolchain/blob/v0.15.0/sources/dependency-resolution/src/org/jetbrains/amper/dependency/resolution/maven.kt) recognizes a KAR replacement capability derived from the root Maven coordinate. The publication convention aligns the MinGW capability with that coordinate when KGP falls back to the Gradle project name. For example, `contracts-mingwx64` caused KTC-5532 and `winrt-runtime-contracts-mingwx64` resolved.

### Prebuilt Windows SDK probe

To reproduce the separate probe in a copy of the sample, keep only `modules: [jvm-app, shared, windows-app]` in `project.yaml`. Remove the `plugins` section from `shared/module.yaml` and add `- io.github.compose-fluent:winrt-projections-windows-sdk:10.0.26100.0` to its dependencies. Keep the runtime, authoring, coroutines and compiler settings except for the XAML arguments in `settings@jvm`. With the same local repository, run

```powershell
.\kotlin.bat run --build-dir build/final -m jvm-app --jvm-args=--enable-native-access=ALL-UNNAMED
.\kotlin.bat run --build-dir build/final -m windows-app
```

The CLI warned about three matching MinGW variants (API, default and demand) while resolving the multiplatform module. The JVM probe used the prebuilt reference and implementation JARs and printed the same output as the generated version.

On Native, the SDK KAR supplies the overlay KLIB. The compiler command included that KLIB but omitted the separate `winrt-projection-reference.klib` requested through a Gradle capability. The header contains the JSON and URI declarations. Compilation failed in `:shared:compileMingwX64Debug` with unresolved imports for `Uri` and `windows.data.json`. The sample generates its selected bindings from WinMD on both targets, so it needs no SDK header or link-time projection generation.

The local plugin also [compiles XAML resources](USAGE.md#kotlin-toolchain-xaml-resources). Use the Windows toolkit Gradle plugin for prebuilt Native demand slicing, automatic page schema generation, component hosting, AppX resources and MSIX packaging. The sample is outside the Gradle project graph.

The sample includes the Kotlin Toolchain Windows wrapper, copyright JetBrains s.r.o. and contributors, under the [Apache License 2.0](../winui-gallery/licenses/JetBrains-Apache-2.0.txt).
