# Kotlin/WinRT usage reference

For installation and Gallery downloads, start with the [README](../README.md). To create a shared Native/JVM XAML application, follow the [WinUI quick start](QUICKSTART.md) or the source-tree [UWP guide](UWP.md). This reference covers projection selection, packaging and custom hosts.

## Targets

Current supported validation targets are:

- JVM: uses JDK 25 and the `java.lang.foreign` FFM API for the Win32/COM bridge.
- `mingwX64`: supports runtime calls, generated projections, native executables, and native authored WinRT component exports for the implemented surface.

WinUI validation runs through both the generated JVM application host and the `mingwX64` executable path.

For `mingwX64` desktop executables and Kotlin/Native test executables, the Windows
toolkit selects Windows thread-local storage at final linking. This removes the
compiler's emulated-TLS lookup from frequent runtime and callback paths without
changing GC or COM ownership. UWP application executables and standalone native
libraries retain the compiler's compatibility defaults. Set
`kotlinWinRT.mingw.nativeTls=false` in `gradle.properties` to retain those defaults
for desktop executables too. Shared KLIBs and JVM compilation are unaffected.

The application model, XAML framework, package identity and Windows App SDK deployment
are separate settings:

| Application | `applicationModel` | `windows.xaml.framework` | Package and deployment |
| --- | --- | --- | --- |
| WinUI 3 | `Desktop` (default) | `WinUI` (default) | Packaged or unpackaged; Windows App SDK deployment selected independently |
| UWP system XAML, including WinUI 2 controls | `UWP` | `UWP` (inferred from the application model) | `Packaged` and Windows App SDK deployment `None`; bundled JVM when targeting JVM |

WinUI 2's `Microsoft.UI.Xaml` namespace does not select WinUI 3: its controls extend
`Windows.UI.Xaml`. XAML libraries must set their framework explicitly because they
have no application model. UWP builds currently require a matching local compiler
package or an explicitly configured UWP compiler release and checksum; see the
[UWP guide](UWP.md#supply-the-uwp-compiler). UWP packaged execution remains under
integration validation, separate from the existing WinUI validation.

Kotlin **2.5.0** is the default for this checkout and new IDE projects. The Windows toolkit also supports **2.4.0** and **2.4.20**. It selects the JVM plugin for the project's Kotlin Gradle Plugin version and the `mingwX64` plugin for the configured Kotlin/Native compiler. Other compiler versions fail with a supported-version diagnostic before loading the IR plugin. The published Native runtime and cinterop libraries use the Kotlin/Native 2.4.0 ABI and can be linked by all three compilers.

Gradle builds running on JDK 21 can declare the Windows toolkit with `apply false`. Applying the plugin and compiling WinRT/WinUI still require Gradle to run on JDK 25 or newer; the plugin checks this before loading its WinRT tools.

## Consuming Kotlin archives

Use the root Maven coordinate and a repository that serves Gradle module metadata. The publication format is a producer setting. Consumers can mix legacy libraries and Kotlin archives with KGP 2.5.0.

| Consumer Kotlin Gradle plugin | Legacy KMP with Native 2.4.0 | Kotlin Archive (`.kar.xz`) |
| --- | --- | --- |
| 2.4.0 or 2.4.20 | JVM and MinGW | Use a legacy release for KMP and Native |
| 2.5.0 | JVM and MinGW | JVM and MinGW |

For example, in a KMP build with `jvm()` and `mingwX64()` targets, supply the chosen library version through `winrtVersion`.

```kotlin
val winrtVersion = providers.gradleProperty("winrtVersion").get()
kotlin {
    sourceSets.commonMain.dependencies {
        implementation("io.github.compose-fluent:winrt-runtime:$winrtVersion")
    }
}
```

KGP resolves JVM JARs and extracts the platform and cinterop KLIBs for Native. Avoid hardcoding a `-mingwx64` coordinate or passing archives to Native tools. Apply the Windows toolkit when using demand-sliced projection libraries. It selects ABI headers at compile time and generates the required implementations at link time. AppX resource ZIPs stay on separate packaging configurations. See [publishing options](RELEASING.md#kotlin-archive-publications).

For a YAML project, see [Kotlin Toolchain 0.15.0 on Windows](KOTLIN_TOOLCHAIN.md). The sample consumes the same runtime publications and generates the selected WinMD bindings for JVM and `mingwX64`.

### Kotlin Toolchain XAML resources

The [Toolchain sample](../winrt-samples/kotlin-toolchain-sample/) compiles
`shared/xaml/Palette.xaml` as a UWP resource dictionary. From the repository
root, run `.\winrt-samples\kotlin-toolchain-sample\Verify.ps1` in PowerShell 7.
It publishes local dependencies, prepares the installed SDK's Windows.winmd and
GenXbf tools, and runs the plugin and application checks. For an unpacked
compiler package, pass `-CompilerDirectory C:\tools\kotlin-xamlc-uwp`.

The local plugin reads the following settings in `shared/module.yaml`.

```yaml
plugins:
  winrt:
    enabled: true
    metadata: ../.kotlin/sdk/Windows.winmd
    types: [Windows.Foundation.Uri]
    xaml:
      sources: xaml
      genXbfDirectory: ../.kotlin/sdk/XamlCompiler
      hostArch: auto
```

The task uses the JVM host architecture by default. Set `hostArch` to
`win-arm64` or `win-x64` to select a specific host. Each framework and host
uses a checksum-pinned preview.8 archive. Set `compilerDirectory` for an
unpacked compiler. For WinUI set `winuiMetadata` to the NuGet package's
`Microsoft.UI.Xaml.winmd` and omit `genXbfDirectory` to use its sibling tools.

Run the CLI from the sample project root. After preparing the local repository
and SDK, `.\kotlin.bat task :shared:xaml@winrt` runs both compiler passes.
The plugin registers the declaration directory as a generated input to both
compilations and the XBF files and index as JVM resources. Amper 0.15.0
declares compiler options in module YAML. Keep the compiler plugin in the
common settings. For a module with XAML, add the JVM arguments below and
adjust the module path.

```yaml
settings@jvm:
  kotlin:
    freeCompilerArgs:
      - -P
      - plugin:io.github.composefluent.winrt.compiler:xamlDeclarations=shared/.kotlin/xaml/declarations.json
      - -P
      - plugin:io.github.composefluent.winrt.compiler:xamlImplementation=shared/.kotlin/xaml/implementation.json
```

The Native compiler starts in its installation directory. To pass the same
files to Native, use `settings@mingwX64` with absolute paths to both JSON
files. `Verify.ps1` adds those arguments to its temporary copy. The checked-in
module keeps the relative arguments JVM-only so it works across checkouts.
Leave out the XAML settings and both arguments for a projection-only module.
Resource dictionaries need no Kotlin code-behind. For `x:Class` supply
matching Kotlin semantic export files through `semanticSymbols` and
`localAssembly`. This sample does not generate an application schema from
Kotlin source, install a Windows host, stage Native resources, build PRI files
or package MSIX. Use the Gradle toolkit for the full application pipeline.

## Modules

- `winrt-runtime`: WinRT ABI, COM interop, activation, marshaling, object identity, WinUI bootstrap, and runtime helpers.
- `winrt-metadata`: WinMD loading and normalized metadata model construction.
- `winrt-generator`: Kotlin source generation for WinRT and WinUI projection bindings.
- `winrt-compiler-plugin`: compiler-visible projection and authoring support.
- `winrt-projections`: generated projection output and prebuilt Windows SDK / Windows.UI.Xaml / Windows App SDK projection artifacts.
- `winrt-authoring`: Kotlin-authored WinRT type, TypeDetails, host manifest, and native export support.
- `winrt-benchmarks`: projection-cost comparisons across Kotlin/JVM, Kotlin/Native, CsWinRT, and C++/WinRT.
- `winrt-samples`: validation applications and sample surfaces.

## Dependency setup

Follow the [repository configuration](QUICKSTART.md#1-resolve-the-gradle-plugin) in the quick start.

`type` and `namespace` are optional projection filters. An explicit local WinMD input
without either filter keeps its complete projection surface, including when other libraries
already own dependency types. Dependency and authoring roots expand an explicit filter;
they never turn an unfiltered input into a dependency-only selection. Start with the types your
project uses and share their generated declarations in one library. Generating the entire SDK
increases the cost of the first build.
With explicit filters, authored base types, interfaces, overrides and activation/static factories
are additional roots for both reference and implementation declarations. Their metadata signature
closure is retained. Types reached only through dynamic names must be included explicitly (or
provided by the shared SDK owner); this is type selection, not method-level trimming.
Task-graph selection reads only the declared projection inputs; dependency type subtraction
and WinMD analysis run inside generation tasks. XAML compiler-discovered roots augment an
existing local projection selection; they do not create a projection owner in a consumer of
precompiled SDK projections. Such consumers obtain the required XAML types from that SDK;
declare local metadata or enable SDK projection generation when producing missing bindings.
If an explicit selection is entirely provided
by dependencies, the existing module support anchor keeps the selected Native KLIB valid
without duplicating projected types. Consumers declaring no local projection inputs skip that module.
Their business compilations still merge authoring registrar and dependency support, so defining
authored WinRT classes does not require re-enabling local SDK projection generation.
The component's activation factories, CCW support, and host exports are generated separately
under `authoring-support` and compiled with its business declarations. Native components
therefore retain `DllGetActivationFactory` and `DllCanUnloadNow` even when dependencies own
all imported SDK projections; IDE import uses reference declarations for the same support.

The `winui-kmp-base-library` → `winui-kmp-library` → `winui-kmp-app` sample uses the
shared `windows-sdk` and `windows-app-sdk` projection modules without consumer `type` or
`namespace` lists. Its SDK versions follow `kotlinWinRT.projections.windowsSdkVersion` and
`kotlinWinRT.projections.windowsAppSdkVersion`, so metadata tools and projection owners agree.
Building these owners from source incurs their first-build cost; published consumers reuse
their contract and implementation artifacts.

WinRT dependency identities record three independent compatibility versions:
`projectionShapeVersion` for generated declaration/mapping policy,
`projectionRuntimeAbiVersion` for generated-code runtime symbols and ownership semantics,
and `projectionCompilerProtocolVersion` for compiler support descriptors. SDK and package
versions are separate. The toolkit rejects unsupported explicit versions before using a
dependency's type ownership or merging its compiler support; it cannot safely regenerate
types already defined by an incompatible library.

New projections require runtime ABI 2 for shared call cleanup, type registration and
dispatcher support. Use matching versions of the toolkit, runtime and runtime contracts
at compile time and at deployment. The ABI 2 toolkit accepts dependencies built for
runtime ABI 1 when the projection shape and compiler protocol still match. Replacing
the runtime with an older binary after compilation can fail during a COM call.

Ownership lists are read from top-level JSON arrays and malformed lists are rejected.
Identities declare `projectionOwner` (group and archive name) and `projectionOwnerVersion`.
Custom publication coordinates must keep this owner stable or configure the identity tasks'
owner explicitly. Identical identities resolved at multiple paths share that owner; conflicting
versions or contents for one owner fail. Compiler-support merging checks projection and
source-addition names in one ownership namespace, including when the consumer emits no local
projection. Different owners claiming the same type remain an error. The identity-content
fingerprint is not a Kotlin binary ABI fingerprint and does not permit merging duplicate JARs
or KLIBs: dependency resolution must still provide one implementation artifact per owner.

Identities also record the resolved projection dependency closure in `dependencyOwners`
(owner, version and identity-content fingerprint) and deterministic generation-input hashes
in `generationInputFingerprints`. These contain no machine-local source paths. Dependency
records use the design-time projection identities, so producing them does not link authored
hosts or build dependency implementation binaries.
The resolved graph must match those recorded owners. A library built against a different SDK
identity must be rebuilt against the selected SDK; a dependency resolver's version upgrade alone
does not prove projection compatibility. This is intentionally stricter than binary API matching.

Generated registrations also enforce one Kotlin type identity per WinRT metadata name in
each shared runtime. Repeating the same registration is supported, and an older registration
may omit an IID that a later registration supplies. Different classes, kinds, base types or
conflicting IIDs are rejected. On JVM, equal class names loaded by different ClassLoaders
remain different identities; share the projection and runtime through a common loader.
Separate runtime/ClassLoader universes are not an object-sharing mechanism. Native consumers
must link one owner KLIB for each projected type. Custom runtime aliases retain their own
mapping rules; they are not independently generated projection owners.

Every published identity must include the complete schema, projection shape, runtime ABI
and compiler protocol version tuple. Unversioned or partially versioned identities require
rebuilding with the current toolkit. A projection
compilation also reads ABI constants from the resolved contracts and runtime implementation
libraries, rejecting missing or incompatible markers. Overriding the runtime dependency
therefore cannot bypass validation by keeping a newer toolkit installed.
Kotlin compiler/KLIB compatibility and shared publication ownership are separate checks.

Local JVM builds compile the projection once. Even a compile-only request for business
code requires the implementation compilation on a cold build. In the same invocation,
the matching Kotlin compiler's `jvm-abi-gen` plugin emits a separate ABI directory.
Business compilation uses that directory for both its classpath and Kotlin friend paths.
It contains Kotlin metadata and required inline bodies. Ordinary method bodies stay in
the implementation classes used for packaging and execution. Reference classes are
compile-only and must never replace implementation classes on the runtime classpath.

`generateWinRTReferenceProjections` derives declarations from the same KotlinPoet tree as
the implementation. IDE import, prebuilt SDK projections and Native compilation still use
those declarations. `compileKotlinWinRTProjectionJvmReference` remains available to compile
them independently. This path plans the complete selected surface and retains inline bodies,
default expressions, constants, delegation metadata and inbound compiler recipes.
Support sources without a structured declaration tree retain their original bodies.
The CLI exposes the same generation mode as `--reference`.

`verifyKotlinWinRTProjectionJvmReferenceAbi` compares the two compiler-produced ABI inventories,
including Kotlin metadata and inline code, excluding debug locations and declaration-free file
facades. Run it when changing generator rules. Other JVM target names use the corresponding
task suffix.

JVM API variants publish a `winrt-reference` JAR containing the same projection ABI used by
the producer's business compilation plus its Kotlin overlays, metadata and inline code.
During incremental business compilation, unchanged reference files survive and deleted types
are pruned against the implementation output. Java overlays are included conservatively with
their bodies. Runtime variants keep the implementation JAR. Gradle Module Metadata preserves
this selection and transitive dependencies. Maven/POM-only consumers use the implementation
JAR for both compilation and runtime. Never place the `winrt-reference` classifier on a runtime
classpath. Project consumers selecting the classes variant receive the same complete surface.

IDE import (`prepareKotlinIdeaImport`, `ideaModule`, or `idea.sync.active=true`) exposes
the reference declaration roots. Import preparation runs `generateWinRTReferenceProjections`
and `mergeWinRTReferenceCompilerSupport`, without compiling or generating the implementation
projection. A cold import needs no preceding build. The same cacheable tasks repair deleted
outputs and replace declarations when WinMD inputs change. Normal builds use implementation
roots for generated authoring code; do not combine IDE import mode with Native implementation
compilation in one invocation.
Dependency `prepareWinRTIdentity` tasks also consume reference metadata, including authored
type and host declarations. A project diamond therefore does not reintroduce implementation
generation through its identity producers. Packaging identities still use implementation outputs.
Authoring TypeDetails and registrar declarations use the same reference pass as projections,
preserving source-set ownership and compiler inbound recipes. Their registration and CCW
construction bodies remain in the implementation output used by normal compilation.
Authored types exposing `IMap<K, V>` (including the required map of `IPropertySet`)
must implement Kotlin `MutableMap<K, V>`. TypeDetails adds the runtime's closed dictionary
and iterable ABI definitions to the authored object's existing CCW. Implementing similarly
named `lookup`/`insert` methods alone is insufficient for the mapped managed contract.
Likewise, authored `IClosable` uses the runtime mapping to `AutoCloseable`.

`compileWinRTProjectionReferenceKotlinMingwX64` produces an independent Native reference KLIB
with the implementation's module identity. `verifyWinRTProjectionReferenceAbiMingwX64` checks
manifest compatibility, declaration ABI and inlinable IR using the selected Kotlin/Native
compiler. Linking must select the implementation KLIB for that identity; reference KLIBs
contain throwing bodies and are never runtime libraries. Toolkit consumers select the
`io.github.composefluent.winrt.native-projection-artifact=reference` variant for compilation
and select the `demand` variant for binary linking. The reference variant
includes the main business module's official header KLIB (`winrt-main-reference`), retaining
defaults and inline bodies. The demand variant carries business KLIBs, semantic usage manifests
(`winrt-native-uses`) and portable normalized metadata recipes (`winrt-native-recipe`).
Project dependencies support KGP's unpacked KLIB variant as well.
Published Gradle Module Metadata carries this selection; Native consumers must retain it.
Consumers without the toolkit use the implementation variant for both stages. Do not add
the `winrt-projection-reference` or `winrt-main-reference` classifier as an ordinary transitive dependency.

Native header KLIBs can retain source offsets even when their semantic contract fingerprint
is unchanged. Ordinary business-library body edits can therefore still invalidate downstream
Native compilation; projection implementation isolation does not promise identical incremental
behavior for every business-library edit. Final Native release linking also processes the
implementation graph and can require substantially more time and heap than contract compilation.
Native registration follows typed uses in each compiled body, including concrete generic
arguments, base/interface types and literal WinRT type names. A referenced type initializes its
own metadata; there is no module initializer that roots every SDK type. Unreachable bodies
and their registration dependencies can be removed together. Registration expressions are emitted
directly at each use, avoiding both exported helper roots and cross-file private KLIB symbols. Libraries retain their canonical
projection owner, and consumers do not need `type`/`namespace` filters for this behavior.
Names constructed dynamically are not discoverable by this pass; their projected types must
also have a typed use. Before linking, `<binary>WinRTDemandImplementation` merges usage from
the application and its transitive business libraries, closes metadata dependencies, and generates
and compiles an implementation KLIB for each original projection module identity. SDK projection
declarations are shape inputs, not discovery roots. The IDE/reference contract remains complete.
SDK COM overlays are generated separately, so ordinary Native linking does not require full SDK
implementation source generation or compilation. Explicit full implementation publication and
`verifyWinRTProjectionReferenceAbiMingwX64` remain available and still compile the full implementation.

Executable and shared-library trimming differ. Kotlin/Native 2.4.0's
`DevirtualizationAnalysis.computeRootSet` treats public functions and virtual-call targets
as roots when there is no program entry point. An authoring DLL can therefore retain SDK
types that the executable removes, even without a global projection registration table.
Demand generation bounds that retention to the selected type closure before the optimizer runs.
Within that type closure, Native implementation generation omits unreferenced runtime-class
static methods, properties and events. Semantic calls and callable/property references from
all business libraries retain the canonical owner's member family: overloads, getter/setter
pairs and event add/remove entry points stay together. A literal runtime type name retains
that owner's static surface conservatively. This happens before compiling implementation sources;
the complete IDE/JVM/reference declarations are unaffected. Old Native usage manifests must be
rebuilt with the current compiler plugin, rather than silently interpreted as empty member demand.
Native instance calls and callable/property references also contribute semantic member demand.
The local implementation drops unused instance member families together from interface declarations,
RCW proxies and runtime-class forwarding, including Kotlin interface dispatch targets. Overloads,
accessor pairs, event entry points and authoring bridge aliases stay together within each type.
Demand propagates between a type and its base/interface member surfaces in both directions:
retained interface members keep their implementations, and retained overrides keep their base
declarations. Unrelated types no longer retain each other's homonymous members. The closure is
shared across projection owners, including inherited declarations absent from the derived metadata.
Overloads within one type remain a family; this is not overload-signature-level trimming.
Event helper subclasses follow that same instance demand closure, so unused events do not
leave helper implementations behind. Static events and required generic/authoring surfaces
keep their existing conservative retention rules.
Private interface projection caches are omitted when the type/inheritance demand closure
keeps no instance member on that interface. This removes unused lazy initializers before
Native compilation; retained dispatch, CCW obligations and original ABI slots are unaffected.
Native CCW input discovery follows retained instance bindings and converges with the
type/inheritance demand closure. A required CCW retains its complete interface and discovers
further parameter dependencies before emission. Unused instance signatures no longer root
CCW factories and marshaling bodies. Static paths and unknown bindings remain conservative.
After that analysis, the generator follows the remaining signatures a second time.
Types and closed generic helpers reachable only through omitted members can drop out of
the implementation KLIB. Declaration planning still uses every original signature to
preserve overload names, delegate shapes and vtable slots. In `demand-report.txt`,
`contract-types` counts the initial closure and `closure` counts the implementation
closure. Each owner's line counts only the types supplied by that owner.
Native usage manifests also distinguish construction from type references. Activation and
composable factories, their constructors and marshaling call sites are emitted only for
constructed types, exposed inheritance and name-based uses, including the required base chain.
The mandatory Native usage format is v4. Rebuild producers that predate its construction records.
Each current business producer pairs its `.winrt-uses` with an optional `.winrt-evidence` artifact.
Both belong to the same Gradle component. The evidence digest covers the canonical v4 data and
the evidence rows. A mismatched pair fails the build. Publication replaces resolved Kotlin call
signatures with a conservative `projected-call` marker so private receiver types stay local.

Only a final executable with complete evidence from every business compilation can omit
dynamic RCW factory registrations. It must have a projected class literal and no projected
values, calls, construction, external exposure or open boundary. This decision covers the
whole link. A v4 dependency with no evidence, even an empty one, keeps factories. Shared
libraries, components and incomplete compiler scans also retain them. Unused generated
window interop objects have no eager initializer. Referencing one opens the boundary again.
The implementation compiler checks any local `native-projection-identities.tsv` against its
producer, registrar and actual companions. Older sources keep their strict layout checks.
Business inheritance, ABI input interfaces, protected/overridable WinRT
callbacks, generic and mapped adapters retain their required complete surfaces automatically.
Type signatures still participate in the full metadata closure. ABI slots keep their original
numbers. Full reference contracts and published library identities remain unchanged. Only
the final local implementation KLIB is sliced after merging business demand. These private
KLIBs must not be published as substitutes for the complete reference contracts/recipes.
Implementation KLIBs compile in owner dependency order against the corresponding sliced dependency
KLIBs, so cross-owner interface obligations agree at compilation and linking. Business compilations
continue to use complete references. Registration bookkeeping is injected after demand collection,
so generated type-name literals do not accidentally retain an owner's entire member surface.
Within one Gradle build, consumers with identical generated sources, support manifests,
dependency contents, compiler/plugin inputs and compiler options reuse the successful implementation
compilation. Concurrent consumers wait for that result. Gradle build caching also permits
content-verified local reuse across builds, scoped to the project and owner. Both
`--no-build-cache` and `--rerun-tasks` disable that persistent reuse. A business-only change
with the same merged v4 demand and factory decision can reuse the generated sources.
Changing the selected members regenerates the implementation before linking. Stale usage manifests
fail with a rebuild diagnostic; they are never interpreted as an empty instance demand set.
An exclusive interface used only as a static factory's ABI retains its declarations, IID and
original slots, but does not need an object proxy or wrapper factory. Native demand generation
omits that proxy only when no business type/member reference, ordinary signature, inheritance
edge or non-static factory role requires the projected interface. The original metadata model
remains intact for static call planning and cross-library contract identity.
DLLs can still retain more of this bounded graph than executables.

To inspect the decision for a Release executable, run the diagnostic task for its binary.

```powershell
.\gradlew.bat :winui-gallery:explainReleaseExecutableWinRTDemand --configuration-cache
```

The task reads the same recipes and business evidence as the implementation task. It writes
to `build/kotlin-winrt/native-demand-reports/releaseExecutable` in the application module
and has no dependency on the final linker. Other binaries use their own name, for example
`explainReleaseSharedWinRTDemand` for a Release shared library.

| File | What to check |
| --- | --- |
| `summary.txt` | The aggregate counts also found in the implementation's `demand-report.txt`. |
| `types.tsv` | A row per retained type with producer, direct uses, shortest parent, root, RCW policy, construction and inbound requirements. A policy describes generation. [Compare it to KLIB references and linked symbols](../winrt-benchmarks/README.md#native-projection-retention). |
| `edges.tsv` | Every retained dependency, including links between roots. Generic arguments of a default interface have their own edges. |
| `slots.tsv` | Original interface slots, MethodDef rows and signatures. The final column indicates whether the dependency walk visits that member. |
| `roots.tsv` | Types attributed once to the first shortest path. A root's count includes the root itself. |
| `evidence.tsv` | Local call signatures, class literals, values, missing proofs and open boundaries. |
| `type-name-index.tsv` | Each local projected TypeName lookup, its source offset and the entry count shared by the compilation. Standalone compiler invocations without business outputs use the JDK debug logger `io.github.composefluent.winrt.compiler.TypeName` for module scans. |

The KMP WinUI sample links with `-Xpartial-linkage-loglevel=error` and checks both required
and unused runtime type names. Missing KLIB symbols must fail validation instead of producing
runtime traps that make an invalid executable appear smaller.

This repository runs the Native compiler in a separate JVM with an 8 GiB G1 heap
(`kotlin.native.disableCompilerDaemon` and `kotlin.native.jvmArgs`). Kotlin/JVM compilation
also uses an 8 GiB G1 compiler daemon (`kotlin.compiler.execution.strategy` and
`kotlin.daemon.jvmargs`) for the full SDK reference contract. Gradle retains its 4 GiB G1
heap for the build/IDE model. Release uses the standard Kotlin/Native optimization pipeline. These heap
settings are local build configuration; the toolkit does not override a consuming project's
JVM memory settings.

Projection generation records `kotlin-winrt-support/projection-input-contract.tsv` beside
its support descriptors. Its deterministic fingerprint covers normalized metadata,
declaration policy, suppressed dependency declarations, support ownership and protocol
versions. Source locations, output directories, diagnostics and implementation bytecode
are excluded. The source cache combines that fingerprint with a separate implementation
fingerprint. This is a conservative generation-input contract, not a published Kotlin ABI
hash: metadata row/slot details remain significant, and the support owner is not yet a
canonical Maven publication owner. Reference and implementation generation have distinct cache keys.

Compiled contracts have separate fingerprints. JVM reference JARs include
`META-INF/kotlin-winrt/binary-contract.json`, derived from the official ABI output including
Kotlin metadata and retained inline code. Java/ASM method bodies and debug locations are
excluded from that fingerprint. Native publications attach a `winrt-contract` JSON classifier,
derived from official header KLIB IR for both the projection and business overlays. This retains
default expressions and inline/reified code while excluding ordinary bodies and serialized
source offsets. Packed and unpacked headers are supported. Compiler, runtime ABI, compiler
protocol and projection-shape versions participate in the contract; the producer release version
is recorded separately. WinMD versions and generator implementation fingerprints remain distinct.

Use the complete [Maven Central plugin resolution example](../README.md#create-your-application) in the root README. While Gradle Plugin Portal approval is pending, map the plugin ID directly to the Maven Central implementation module with `useModule`. For snapshots, add the Sonatype snapshot repository to both plugin and dependency repositories and select `0.2.0-SNAPSHOT`.

The plugin adds `winrt-runtime` automatically to JVM and KMP main configurations. Only projects using the runtime directly need to declare it themselves.

```kotlin
dependencies {
    implementation("io.github.compose-fluent:winrt-runtime-jvm:0.2.0")
}
```

For KMP without the plugin:

```kotlin
kotlin {
    jvm()
    mingwX64()

    sourceSets {
        commonMain.dependencies {
            implementation("io.github.compose-fluent:winrt-runtime:0.2.0")
        }
    }
}
```

## Projecting WinRT APIs

Generate bindings locally with the toolkit and runtime from the same build. Supply the Windows SDK or other WinMD inputs and the matching native components. The SDK declaration defaults to `generateProjection = false`, so enable generation explicitly. Start with `type("Windows.Data.Json.JsonObject")` for a small surface or use `namespace("Windows.Data.Json")` to include the namespace. The generator follows signature dependencies in either case.

The following example targets both `mingwX64` and JVM.

```kotlin
plugins {
    kotlin("multiplatform")
    id("io.github.compose-fluent.windows-toolkit") version "0.2.0"
}

kotlin {
    jvm()
    mingwX64 {
        binaries {
            executable()
        }
    }
}

windows {
    packageReferences {
        windowsSdk(generateProjection = true)
        namespace("Windows.Data.Json")
    }
}
```

For a JVM-only project:

```kotlin
plugins {
    kotlin("jvm")
    id("io.github.compose-fluent.windows-toolkit") version "0.2.0"
}

windows {
    packageReferences {
        windowsSdk(generateProjection = true)
        namespace("Windows.Data.Json")
    }
}
```

Generated projection types can be used from ordinary Kotlin code. Non-XAML WinRT calls should run inside a runtime scope:

```kotlin
import io.github.composefluent.winrt.runtime.RuntimeScope
import windows.`data`.json.JsonArray
import windows.`data`.json.JsonObject

fun readProfile(json: String): String =
    RuntimeScope.initializeSingleThreaded().use {
        val profile = JsonObject.parse(json)
        val education = profile.getNamedArray("education", JsonArray())
        val firstSchool = education.getObjectAt(0u).getNamedObject("school")

        "${profile.getNamedString("name")} attended ${firstSchool.getNamedString("name")}"
    }
```

### Collection getters and event handlers

In WinUI, use `panel.children.add(child)`, `grid.rowDefinitions.add(row)` or `tabs.tabItems.add(item)`. A getter-only property can expose a mutable collection. The projection makes the outer reference non-null for vectors, maps, their views and observable variants, including types that implement these interfaces. Element and map value types keep their own nullability. For example, `tabItems` is a `MutableList<Any?>`.

The projection keeps a collection nullable when a related override supplies a setter, including a setter on a separate interface. This includes writable properties such as `resources`, `figures` and `segments`. Both WinUI families expose a setter for `GradientBrush.gradientStops`, so its Kotlin type also accepts null. It also preserves the optional results of `GattDeviceService.parentServices`, `MapRouteFinderResult.alternateRoutes` and the legacy `Windows.UI.Xaml.Controls` getters `ItemsControl.items`, `MenuFlyout.items` and `MenuFlyoutSubItem.items`. WinMD alone cannot guarantee a non-null COM pointer. An unexpected null from a required getter raises `IllegalStateException("WINRT_E_NULL_ABI_RETURN")`.

A method returning a WinRT async interface normally returns a required operation. Call `operation.await()` directly. The result of `await()` keeps its own nullability. Methods such as `tryRunAsync` still return an optional operation. Both dispatcher queues also support `queue.enqueueAsync { ... }`, which returns the block's result, propagates its exceptions and cancels the wait if the queue rejects the work.

Event senders can be null. Named handlers and closed `EventHandler` or `TypedEventHandler` events with concrete event arguments expose those arguments directly, including through `asFlow()` and `awaitOnce()`. Events that deliver null, including `Expander.expanding`, `Expander.collapsed` and `IVectorChangedEventArgs` notifications, retain nullable arguments. Object-valued arguments also stay nullable.

Import `register` and `registerAttached` from the projected XAML namespace to use `DependencyProperty.register<MyControl, String>("Title", "") { args -> updateTitle(args.newValue) }`. The callback receiver is the control for a regular property and the target dependency object for an attached property. Omitting both optional arguments passes null metadata. Registration, Composition factories, `CompositionObject.compositor` and `ElementCompositionPreview.getElementVisual` use the same required-result check as collection getters.

### Sharing one projection across libraries

Keep the SDK selection in one KMP module, for example `:bindings`. In each library that returns a generated type in its public API, use `api(project(":bindings"))` in `winuiMain`. Use `implementation` for private uses. The application can then depend on both libraries. This gives the Kotlin declarations, COM identity registration and Native implementation a single owner. The [consumer fixture](../windows-toolkit-gradle-plugin/local-projection-consumer-fixture) exercises this arrangement outside the source build.

To migrate, remove the old `winrt-projections-*` coordinates, including any brought in by another library. Move the corresponding `windowsSdk`, NuGet and type selections to the shared module, then rebuild every consumer with the matching toolkit and runtime. Check the final binary with `-Xpartial-linkage-loglevel=error` and run the generated calls. A successful compilation alone can miss references to runtime symbols used by an older KLIB.

If a library has no Kotlin types referenced by XAML, set `xaml { exportLibrarySchema = false }` inside its `windows` block. This avoids compiling dependencies for XAML schema export during a Native-only DLL build. Keep the export enabled for libraries that supply types to markup. In an entirely XAML-free build, the equivalent Gradle property is `kotlinWinRT.xaml.exportLibrarySchema=false`.

### Native bridge contracts in source builds

Read the binary `WinRTMetadataType` annotation from the generated declaration or a compiler symbol. Its `name` is the WinMD definition name, including the arity suffix on generic definitions. Its `kind` is `RuntimeClass`, `Interface`, `Delegate`, `Enum` or `Struct`. Use `WindowsRuntimeType.guidSignature` for IID composition. An interface signature can contain a GUID with no recoverable type name. Keep target language mappings in the bridge. For example, a .NET bridge can map `Windows.Foundation.Uri` to `System.Uri` and keep `Windows.Media.Core.MediaSource` unchanged.

`nativeObject.acquireOwnedPointer()` adds one reference to the current interface in the calling apartment. The receiver must release that reference once or transfer ownership. The exported reference survives closing the wrapper. The deprecated `getRefPointer()` forwards to the same operation. The `pointer` property is borrowed.

The stored IID can differ from the default IID. To export a specific interface, use `nativeObject.queryInterface(iid).getOrThrow().use { it.acquireOwnedPointer() }`. The temporary interface closes after the export. Calls on non-agile objects still need to respect apartment boundaries.

This branch selects compiler plugins for Kotlin 2.4.0, 2.4.20 and 2.5.0 exactly. A project consuming older libraries on 2.4.10 must select a supported compiler before enabling the current toolkit.

## Prebuilt Projections

Existing builds can opt into prebuilt projection artifacts. Select the Windows SDK coordinate independently, then choose either the UWP `Windows.UI.Xaml` family or the Windows App SDK / WinUI 3 family. Leave local generation disabled for APIs supplied by those dependencies.

The coordinates below illustrate the layout of older releases. Use them only with the corresponding toolchain and runtime. A Windows SDK version alone cannot establish binary compatibility. With Kotlin 2.5.0 and the runtime built from this branch, the published `winrt-projections-windows-sdk:10.0.19041.0` KLIB compiled but failed strict Native linking on missing call-site constructors, pointer conversions and event methods. The `10.0.26100.0` artifact failed earlier, during metadata validation, because its projection version information was incomplete. These are projection artifact versions. You can still [generate bindings from Windows SDK metadata](#sharing-one-projection-across-libraries) such as `windowsSdk("10.0.26100.0", generateProjection = true)`.

```kotlin
dependencies {
    implementation("io.github.compose-fluent:winrt-projections-windows-sdk:10.0.26100.0")
    implementation("io.github.compose-fluent:winrt-projections-windows-ui-xaml:10.0.26100.0")
}

windows {
    packageReferences {
        windowsSdk(includeExtensions = true)
    }
}
```

```kotlin
dependencies {
    implementation("io.github.compose-fluent:winrt-projections-windows-sdk:10.0.26100.0")
    implementation("io.github.compose-fluent:winrt-projections-windows-app-sdk:2.7.2")
}

windows {
    packageReferences {
        windowsSdk(includeExtensions = true)
        nugetPackage("Microsoft.WindowsAppSDK", "2.7.2") {
            generateProjection = false
        }
    }
}
```

Do not consume `winrt-projections-windows-ui-xaml` and `winrt-projections-windows-app-sdk` together. UWP applications and their projection modules also set `windows.xaml.framework` to `XamlFramework.UWP`; selecting a projection dependency alone does not configure the application model or compiler backend. The App SDK artifact exposes WebView2 Core transitively; add `winrt-projections-windows-webview2` directly only when using the standalone WebView2 projection without the App SDK family.

```kotlin
dependencies {
    implementation("io.github.compose-fluent:winrt-projections-windows-sdk:10.0.26100.0")
    implementation("io.github.compose-fluent:winrt-projections-windows-webview2:1.0.3719.77")
}
```

Projection artifact versions follow their metadata baseline. Snapshot projection builds append the kotlin-winrt snapshot suffix, for example `10.0.26100.0-kotlin-winrt-0.2.0-SNAPSHOT`.

The WebView2 Core projection is a separate artifact, matching the `Microsoft.Web.WebView2` NuGet boundary. The Windows App SDK projection depends on it publicly and owns the WinUI `Microsoft.UI.Xaml.Controls.WebView2` control, so applications using the App SDK coordinate receive both surfaces without duplicate generated classes.

Prebuilt projections are never selected implicitly from a Windows SDK or NuGet version declaration. Add the prebuilt projection artifact to `dependencies` when you want to use it. A `nugetPackage(...)` declaration defaults to local projection generation; set `generateProjection = false` only when the projection surface is supplied by an explicit dependency and the NuGet package is needed for runtime assets.

To generate a projection locally from a NuGet package, keep projection generation enabled.

```kotlin
windows {
    packageReferences {
        windowsSdk(includeExtensions = true, generateProjection = true)
        nugetPackage("Microsoft.WindowsAppSDK", "2.7.2") {
            generateProjection = true
        }

        type("Microsoft.UI.Xaml.Application")
        type("Microsoft.UI.Xaml.Window")
        type("Microsoft.UI.Xaml.Controls.Button")
    }
}
```

Reusable WinRT libraries may declare `packageReferences { nugetPackage(...) }` or `application { runtimeAsset(...) }`. Final application modules consume dependency WinRT identity metadata and stage the aggregated runtime assets, so downstream apps do not need to repeat every library declaration just to place payloads in the final layout.

Automatic native runtime staging omits PDB symbols and linker intermediates (`.lib`, `.exp`, `.obj`). Add a symbol file with `runtimeAsset(...)` when native debugging requires it; explicit NuGet copy-local payloads are also preserved.

Gradle modules keep the WinApp metadata inventory and select runtime payloads directly from the resolved NuGet cache. They discard WinApp's redundant copies of runtime architectures, C++ headers and import libraries. Custom CLI workflows can retain those assets in the Gradle build script.

```kotlin
import io.github.composefluent.windows.toolkit.gradle.RestoreWinAppDependenciesTask

tasks.named<RestoreWinAppDependenciesTask>("restoreWinAppDependencies") {
    includeRuntimeAssets = true
    includeNativeBuildFiles = true
}
```

JVM development runs assemble their launcher, dependency JARs, shared JVM image and runtime assets directly into the development package. They do not first materialize the ordinary package and standalone host directories; those outputs are still available through their own build/package tasks.

New IDE project templates enable Gradle's build cache and configuration cache. Existing projects can enable them in `gradle.properties`:

```properties
org.gradle.caching=true
org.gradle.configuration-cache=true
```

JVM SDK projection bytecode can be reused across project directories and root project names when the projection module's artifact name, SDK inputs, Kotlin compiler, JVM target, and compiler settings match. The first compilation of a new SDK/compiler combination still compiles the generated declarations; later projects can restore that task's output from the build cache. IDE import registers XAML analysis and generated projection source roots. The compiled SDK preview host is prepared when a preview is opened, and successful preview compilation removes its temporary class files.

XAML compilation retains verified native declarations and XBF per page, reusing unchanged pages when sources change. Reference metadata, compiler tools, and Kotlin semantic symbols are part of the cache context; missing or damaged entries are compiled again. Application resources and shared resource dictionaries retain full native batch compilation because the compiler protocol does not export their dependency graph. Projection sources are prepared by the generation task; a model-only Gradle sync does not run that task.

## WinApp CLI and NuGet Restore

The Gradle plugin translates project and dependency `packageReferences { nugetPackage(...) }` declarations into an internal `build/generated/kotlin-winrt/winapp/winapp.yaml`. Do not create or maintain that file manually. With the default `packageReferences { restoreNuGetPackages = true }`, `restoreWinAppDependencies` runs `winapp restore`, validates its schema-3 lockfile, and uses the resolved WinMD files for projection generation. The same lockfile's NuGet package roots drive DLL, PRI, asset, and manifest staging after compilation; explicit local `packageReferences { winmd(...) }` inputs remain part of the projection input set.

The plugin automatically provisions WinApp CLI **0.9.0**. It uses `winAppCliExecutable` (default `winapp`) when the executable reports that exact version. Otherwise it downloads `Microsoft.Windows.SDK.BuildTools.WinApp` from NuGet, verifies the pinned SHA-512 checksum, and caches the host tools below the Gradle user home. Set the property to select a specific executable.

```kotlin
windows {
    winAppCliExecutable = "C:/tools/winapp.exe"
}
```

The `winApp` task runs a command with the same pinned CLI from the Gradle module directory. This also works on a machine where `winapp` is absent from `PATH`. For example, search the Windows SDK metadata or the WinUI sample catalog:

```powershell
.\gradlew.bat -q :app:winApp '--args=find-api ContentDialog --project sdk --json'
.\gradlew.bat -q :app:winApp '--args=find-ui NavigationView --json'
```

The SDK search covers Windows APIs. WinApp 0.9.0 builds its project-specific API index from MSBuild restore data. The toolkit resolves Gradle-declared WinMD references for Kotlin projection generation. For paths or arguments containing spaces, use quotes inside `--args`, or configure `WinAppCliTask.arguments` as a list in the build script. Other CLI commands use the same entry point, including `manifest generate`, `manifest update-assets`, `cert generate`, `cert info` and `store`. Store commands use the Microsoft Store Developer CLI and its account configuration. [WinApp 0.9.0 command reference](https://github.com/microsoft/winappCli/blob/v0.9.0/docs/usage.md)

The plugin registers generated projection source roots during IDE import. Projection generation runs in the Gradle task graph, and its prepared sources are shared in the Gradle user home. Generation reuses unchanged content and repairs missing or modified files; a model-only import does not generate or repair sources.

WinApp CLI consumes the generated workspace and the application files staged by Gradle. JVM and `mingwX64` compilation use their normal JDK, Kotlin/Native, C/C++, and Windows SDK prerequisites.

JVM native EXE and authoring DLL hosts automatically discover installed Visual Studio or Build Tools C++ toolchains through `vswhere`, including custom installation locations. The plugin initializes the MSVC environment for the variant's architecture and the configured Windows SDK in a child process; builds work from an ordinary terminal or IDE without a Developer Command Prompt or system `PATH` changes. An already configured matching C++ environment and `clang-cl` on `PATH` remain supported. Missing C++ components must be installed through Visual Studio Installer; the plugin does not install MSVC or invoke MSBuild to compile these hosts.

Online restore runs WinApp CLI's normal C++/WinRT workspace setup and can provision Windows App SDK runtime packages. Gradle `--offline` requires a verified `.winapp` lockfile, package cache, and restore context for the pinned CLI version. Populate them with an online restore after upgrading the CLI version. Set `packageReferences { restoreNuGetPackages = false }` to select the legacy NuGet cache and SDK paths.

The plugin creates one package task graph per matching Kotlin target variant. `application.packageType` and `application.windowsAppSdkDeployment` select the default used by `packageWinApp<TargetVariant>`; the unsuffixed `packageWinApp` aggregates those default tasks. Applications are packaged by default. Desktop applications can set `application { packageType = WindowsPackageType.None }` for a default loose unpackaged layout; UWP requires packaged identity. A `mingwX64` executable remains its variant's package entry payload; JVM variants package the generated host, runtime classpath, and the same staged WinRT resources. `.msix` outputs use `winapp package`, while an explicitly configured `.appx` output uses `winapp tool makeappx pack`. Each concrete `verifyWinAppPackage<TargetVariant>` task unpacks its result through `winapp tool makeappx` and validates its manifest, payload, and resource-resolution report. Existing builds can keep an explicit Windows SDK MakeAppx path as a legacy override.

The Gradle tasks prepare the application PRI inputs and use `winapp tool makepri` to generate and dump the index with the project's restored BuildTools. The signing task uses `winapp sign` for compatible PFX settings and `winapp tool signtool` for options such as certificate-store selection or a separate digest requirement. In both tasks, an explicit `makePriExecutable` or `signToolExecutable` selects the local tool. Layouts without restored BuildTools use the installed SDK. Packaging produces the unsigned artifact and the signing task writes a separate signed copy.

To sign a variant with Azure Artifact Signing, set `signPackage` and supply the metadata JSON for your authenticated Azure account. The variant's usual `signWinAppPackage<TargetVariant>` task passes a copy of its package to `winapp az-sign`. Configure one signing identity per variant.

```kotlin
windows.application {
    signPackage = true
    azureSigningMetadataFile = layout.projectDirectory.file("signing/metadata.json")
}
```

For Azure Trusted Signing discovery, supply all four identifiers so the CLI can select a profile without asking. Authenticate the build agent with Azure first. Leave local certificate, thumbprint and password settings unset.

```kotlin
windows.application {
    signPackage = true
    azureSigning {
        subscription = providers.environmentVariable("AZURE_SUBSCRIPTION_ID")
        resourceGroup = "release-signing"
        account = "contoso"
        profile = "desktop"
    }
}
```

Alternatively, set only `metadataFile` inside `azureSigning`. It refers to the same file as `azureSigningMetadataFile` above.

To produce one unsigned MSIX bundle, pass `bundleWinAppPackages` a staged folder for each architecture. The folders must contain matching app identities and versions, architecture-specific executables, and the resources for each slice. The task writes `build/kotlin-winrt/packages/<project>.msixbundle`. It accepts layouts built elsewhere, including an ARM64 layout supplied to a Kotlin project that builds x64. Use `--self-contained` for self-contained Windows App SDK layouts. With signing enabled in `windows.application`, append `:app:signWinAppBundle` to the command to produce a separate `<project>-signed.msixbundle`.

```powershell
.\gradlew.bat :app:bundleWinAppPackages '--layouts=build/staged/x64 build/staged/arm64'
```

In a build script, set `PackageWinAppBundleTask.layoutDirectories.from(...)` to the output providers of the staging tasks to build the inputs automatically. For sparse identity on an externally installed desktop executable, the standalone task provides the CLI's manifest, identity-package and embedding operations. Run the commands on a staged copy of the desktop distribution because embedding updates the executable.

```powershell
.\gradlew.bat :app:winApp '--args=init --sparse --exe build/dist/App.exe --name Contoso.App --publisher CN=Contoso --output-dir build/sparse'
.\gradlew.bat :app:winApp '--args=pack build/sparse/appxmanifest.xml --output build/App.identity.msix --no-sign'
.\gradlew.bat :app:winApp '--args=embed-identity build/dist/App.exe --manifest build/sparse/appxmanifest.xml'
```

For a local debug identity the corresponding command is `create-debug-identity`. Pass `--no-install` to prepare it without registering it. [Sparse packaging guide](https://github.com/microsoft/winappCli/blob/v0.9.0/docs/guides/sparse.md)

Windows App SDK applications also expose four explicit packaging formats. Append the usual Kotlin target variant suffix, or a named application suffix, to any of these tasks:

| Task prefix | Output | Windows App SDK deployment |
| --- | --- | --- |
| `packageWinAppPackagedFrameworkDependent` | MSIX | Installed framework runtime |
| `packageWinAppPackagedSelfContained` | MSIX | Runtime included in the package |
| `packageWinAppUnpackagedFrameworkDependent` | Loose directory | Installed framework runtime and bootstrap |
| `packageWinAppUnpackagedSelfContained` | Loose directory | Runtime included beside the executable |

For example, repackage a release MinGW application without editing its build script:

```powershell
.\gradlew.bat :app:packageWinAppUnpackagedSelfContainedMingwX64MainReleaseExecutable
.\gradlew.bat :app:packageWinAppPackagedFrameworkDependentMingwX64MainReleaseExecutable
```

Each format has its own `stageWinAppPackage<Format><TargetVariant>` and runtime-assets stage. Packaged formats also have matching `verifyWinAppPackage`, `signWinAppPackage`, and `installWinAppPackage` tasks. Unsuffixed format tasks aggregate that format across the application's targets. Explicit format tasks create the requested artifact even when the default's `generatePackage` is false. They retain the application's manifest, resource, JVM, signing, and installation settings; explicit `packageOutputFile`, `signedPackageOutputFile`, and `installPackageFile` overrides apply only to the default tasks. Formats use separate automatic output paths.

All formats share the Kotlin compilation, Native executable link, JVM launcher, authored host DLLs, and JVM runtime image. Generated JVM and Native hosts read `kotlin-winrt-host.properties` from their staged directory, so switching formats changes deployment inputs without changing generated application source. Unchanged compilation and link tasks stay up-to-date. Updating from a plugin version that embedded the packaging mode requires one rebuild of the host/Native entry; subsequent format switches reuse that executable. Custom Native entry points remain responsible for their own bootstrap configuration.

The packaging tasks use these directories under the module's build directory.

| Location | Contents |
| --- | --- |
| `kotlin-winrt/packages/` | MSIX and MSIX bundles. Format-specific MSIX files include the format in the filename. |
| `kotlin-winrt/packages/<variant>/loose/` | The complete unpackaged distribution, under `default` for the DSL-selected layout or under the explicit format name. Framework-dependent distributions require the matching Windows App SDK runtime. |
| `kotlin-winrt/packages/<variant>/sparse/` | The sparse identity package and its external application files. |
| `kotlin-winrt/intermediates/<variant>/` | Packaging inputs, generated assets, resource reports and verification data. |
| `kotlin-winrt/deployments/<variant>/` | Local `run`, `preview` and `debug` deployments. |

In another Gradle task, use the producing task's output provider. For example, `tasks.named<SignWinAppPackageTask>("signWinAppPackageWinuiJvmMain").flatMap { it.outputFile }` follows a custom `signedPackageOutputFile` and carries the signing dependency.

Application package files live under the owning Kotlin source set at `src/<targetSourceSet>/appxResources/` (for example `src/winuiMain/appxResources/` or `src/main/appxResources/`). The plugin copies every file below that directory into the staged AppX root using its path relative to `appxResources/`; `AppxManifest.xml` is used automatically when no `application { appxManifest(...) }` is configured and is not copied as a second payload file. Source-set dependencies are merged from the least-specific source set to the selected target, so a target resource can override a shared resource. Explicit `appxManifest(...)` manifests take precedence. Explicit `packagePayload(...)` entries have the highest normal resource priority; same-level conflicts fail instead of being chosen by directory traversal order.

Windows version settings belong to Gradle, not a second copy in the source manifest:

```kotlin
windows {
    packageReferences {
        windowsSdk("10.0.26100.0")
    }
    application {
        minWindowsVersion = "10.0.19041.0"
        // maxVersionTested defaults to the selected SDK; override it only for a different tested OS.
    }
}
```

Keep `<TargetDeviceFamily Name="Windows.Desktop" />` in the source manifest without version attributes. Staging writes `MinVersion` and `MaxVersionTested` into the copied manifest; conflicting source attributes fail. When no target family is declared, staging adds `Windows.Desktop`. This applies to normal and `.dev` layouts, including manifests in unpackaged layouts, and never edits the source file. `minWindowsVersion` is required whenever an AppX manifest is staged and must not exceed `maxVersionTested`. Named applications inherit both settings and may override them independently.

`packageReferences { windowsSdk(version) }` selects the Windows API baseline and installed native SDK. When omitted, the plugin uses one shared, configuration-cache-tracked installed SDK selection for metadata, native tools, and the default `maxVersionTested`; pin the version for reproducible builds. `MaxVersionTested` is not an upper installation limit, and using a newer SDK does not make new APIs available on older Windows versions. Guard those calls when supporting an older `minWindowsVersion`.

The NuGet toolchain revision is separate: `windowsSdkToolsVersion = "10.0.26100.4654"` selects the exact `Microsoft.Windows.SDK.CPP` and `Microsoft.Windows.SDK.BuildTools` packages used by WinApp. Its default remains `10.0.26100.1742`. Changing this revision does not change the API baseline or manifest OS versions; the plugin does not invent a NuGet package version from an OS version. Explicit declarations of those tool packages must match the configured toolchain revision.

When a source set contains AppX resources, the plugin generates a KotlinPoet `AppxRes` accessor in that module's configured resource package. For example, `AppxRes.Assets.Square44x44LogoPng.path` is the package-root-relative path and `.uri` lazily creates the corresponding `ms-appx:///` `Windows.Foundation.Uri`; the accessor follows the shared Windows source-set visibility of the module.

Kotlin Multiplatform applications expose one task graph for each JVM main compilation and every declared MinGW executable build variant. For example, a `winuiJvm` main compilation plus the default MinGW executables creates `packageWinAppWinuiJvmMain`, `packageWinAppMingwX64MainDebugExecutable`, and `packageWinAppMingwX64MainReleaseExecutable`. The same suffix is used by staging, run, verification, signing, and installation tasks, and every variant has isolated layouts, package files, reports, and verification directories. The application DSL has no global target or build-type selectors; choose the artifact by invoking its concrete task.

JVM distribution and Windows App SDK deployment are independent settings. The default `bundledJvmRuntime()` creates or copies a runtime image beside the host; `externalJvmRuntime("C:/path/to/jdk")` requires that JVM on the target machine. `windowsAppSdkDeployment` is a `WindowsAppSdkDeployment` enum and defaults to `Auto`. Auto scans the application and its WinRT identity dependencies for a `Microsoft.WindowsAppSDK*` NuGet package, chooses `FrameworkDependent` when WinApp restore can provide its Bootstrap DLL, falls back to `SelfContained` when that condition is unavailable, and chooses `None` when no Windows App SDK package is present. Set `windowsAppSdkDeployment` explicitly when the deployment model is known; these settings do not change `packageType`.

NuGet source configuration follows NuGet's normal directory hierarchy. `windows { packageReferences { nugetConfig("path/to/NuGet.Config") } }` selects an explicit config, while `packageReferences.nugetConfigDirectory` can select the restore base directory. The plugin still generates `winapp.yaml`; users do not maintain that file or a second global cache. In offline mode, restore only reuses a verified lock/cache and fails clearly when a package or lock entry is missing.

NuGet archive signatures, extraction bookkeeping, and empty package directories do not invalidate restore or projection generation. WinMDs and package descriptors remain projection inputs; native payload changes invalidate restore and their owning runtime stages.

```kotlin
windows {
    application {
        packageType = WindowsPackageType.Packaged
        minWindowsVersion = "10.0.19041.0"
        makeAppxExecutable = "C:/Program Files (x86)/Windows Kits/10/bin/10.0.26100.0/x64/makeappx.exe"
    }
}
```

## WinUI Applications

This section describes desktop WinUI 3, including WinApp CLI development launches.
UWP uses package activation and a separate development runner; follow
[UWP build and activation](UWP.md#build-and-activate-each-target) for its manifest,
framework dependencies and launch options. UWP designer, Hot Reload and
`--debug-output` are not implemented.

Start with a `mingwX64` + JVM application and use the packaged AppX development runs (`runWinAppPackage...`) by default, as shown in the [Gallery quick start](../README.md#run-the-gallery). Direct host and executable commands below describe advanced launch options.

Enable the application model only in the final executable app module:

```kotlin
plugins {
    kotlin("multiplatform")
    id("io.github.compose-fluent.windows-toolkit") version "0.2.0"
}

kotlin {
    jvm("winuiJvm")
    mingwX64 {
        binaries {
            executable()
        }
    }
}

windows {
    application {
        mainClass = "sample.MainKt"
        minWindowsVersion = "10.0.19041.0"
        // console = true enables a console window for diagnostics.
        launcherIcon = layout.projectDirectory.file("src/winuiMain/appxResources/Assets/App.ico")
    }

    packageReferences {
        windowsSdk(includeExtensions = true)
        nugetPackage("Microsoft.WindowsAppSDK", "2.7.2")
    }
}
```

`application.launcherIcon` accepts a Win32 `.ico` file, matching C# `ApplicationIcon` and C++ `ICON` resources. The plugin compiles it with the selected Windows SDK's `rc.exe` and embeds it in both the JVM launcher and the `mingwX64` executable. Multi-size ICOs, including PNG-compressed images inside the ICO, are preserved; standalone PNG and SVG files must first be converted to ICO. Named applications inherit this property and may override it. To also use the icon with `AppWindow.setIcon`, include the ICO in `appxResources` and set the window icon separately; AppX logo settings remain independent.

Set `application { executableBaseName = "animeko-desktop" }` to choose the launcher's filename without `.exe`. By default, a build with one application module uses the root project name (`animeko.exe`). When multiple modules enable `windows.application`, each appends its module name (`animeko-app2.exe` for module `app2`). Libraries and additional target or named application variants in the same module do not increase the module count. Named applications inherit the setting and may override it. The name applies to JVM launchers and staged `mingwX64` executables, their run tasks, and their application manifests. The first AppX `Application` is the primary launcher; references to its original executable, including extension registrations, follow the configured name. Kotlin/Native's linked binary retains its own `baseName`.

With Gradle's configure-on-demand enabled, application naming evaluates the remaining modules to determine the full application module count.

The dual-target project exposes separate JVM and Native task graphs automatically. Run the JVM host with:

```text
./gradlew runWinAppHostWinuiJvmMain
```

Run a MinGW build through its Kotlin/Native executable task, for example:

```text
./gradlew runReleaseExecutableMingwX64
```

Use a concrete packaging task when building one artifact, or the unsuffixed aggregate to build all artifacts. For example, `packageWinAppMingwX64MainReleaseExecutable` builds only the release Native package, while `packageWinApp` builds the JVM, debug Native, and release Native packages. Targets and executable build types are declared once in the Kotlin DSL; packaging follows that model without separate selection properties.

To build several applications in one invocation, declare named variants in the first `application` block. Settings outside `variants` are shared defaults; each application can override them:

```kotlin
windows {
    application {
        mainClass = "sample.MainKt"
        packageType = WindowsPackageType.Packaged
        variants {
            create("desktop") {
                variantName = "winuiJvm:main"
                runTask("runDesktopDiagnostics") {
                    jvmArgs.add("-Xmx256m")
                }
            }
            create("native") {
                variantName = "mingwX64:main:releaseExecutable"
            }
        }
    }
}
```

This registers `packageWinAppDesktop` and `packageWinAppNative`, with matching suffixed staging, verification, signing, and installation tasks. Each named application requires a full `variantName` (`target:compilation` for JVM, `target:compilation:executable` for Native); this binding is only available inside named variants. The unsuffixed tasks aggregate all named applications. Layouts, identity files, PRI work directories, generated Native entries, packages, and verification reports are isolated per application. Native applications must bind different executable binaries, even when they share a compilation. Explicit package output paths must also be distinct.

For multiple JVM applications, use the same JVM target with different main classes or explicitly bind a custom compilation (`variantName = "winuiJvm:preview"`). Use one JVM target and separate compilations for this configuration.

Use `runWinAppHostDesktop` for a JVM variant's direct host launch and the selected Kotlin/Native executable's run task for Native. These direct launches do not activate a packaged application's identity; use the packaged development run tasks below or install and activate an MSIX for packaged startup verification. Named applications do not inject all their layouts into the global Java `processResources`, `JavaExec`, or distribution tasks. Register additional JVM runs inside the corresponding variant with `runTask`.

For packaged development, use the default `packageType = WindowsPackageType.Packaged` and invoke the concrete package run task:

```powershell
.\gradlew.bat runWinAppPackageWinuiJvmMain
.\gradlew.bat runWinAppPackageMingwX64MainDebugExecutable
```

These tasks build their own variant, stage a development manifest with `.dev` appended to `Identity.Name`, regenerate the application PRI with that development identity, and pass the layout to `winapp run` in folder mode. The source manifest and normal package outputs remain unchanged. WinApp creates a separate development AppX layout, registers it, and launches through package identity, so `ms-appx:///` resources use the registered layout. This does not require creating or signing an MSIX, setting `installPackage`, or invoking MSBuild. Windows Developer Mode must be enabled. WinApp preserves development application data across redeployments by default. Each variant has an isolated deployment directory; variants with the same source manifest identity replace the same `.dev` registration, so packaged run tasks have no unsuffixed aggregate.

The `.dev` identity coexists with the installed production application and has separate application data. The source identity must leave four characters available within Windows' 50-character identity-name limit. If the input already has `resources.pri`, development staging requires `generateProjectPri` and its resource inputs to rebuild it; the plugin will not reuse a PRI indexed under the production identity. WinApp still refuses to overwrite any non-development package already occupying the `.dev` identity. The plugin never removes installed production packages automatically.

Packaged development runs use WinApp CLI's framework-dependent folder mode. Auto selects `FrameworkDependent` when the restored Windows App SDK Bootstrap DLL is available. To test `SelfContained` deployment, install and activate the generated MSIX.

The task waits for the application to exit and streams WinApp output to Gradle. Use `--detach` to return after launch, `--args='--flag value'` to pass an application command line, `--debug-output` to capture native debug output and exceptions, or `--no-launch` to register without launching. Native debug capture occupies the process's debugger connection; leave it off when using another native debugger. Named applications expose the same task with their name, for example `runWinAppPackageDesktop`.

For Windows Sandbox, the module's `winAppSandbox` task resolves the same WinApp CLI as a packaged launch. Paths on the host are relative to the module. Guest paths are relative to WinApp's managed work area. Supply the same `--expect-sandbox` GUID as the launch to target an existing session.

```powershell
.\gradlew.bat :app:winAppSandbox --action=snapshot
.\gradlew.bat :app:winAppSandbox --action=push --local=fixtures --guest=tests/fixtures
.\gradlew.bat :app:winAppSandbox --action=pull --guest=tests/results --local=build/sandbox-results
.\gradlew.bat :app:winAppSandbox --action=record --seconds=10
```

`--action=screenshot` and `--action=record` write under `build/kotlin-winrt/sandbox` unless you specify `--local`.

Use `--unique-identity` for side-by-side desktop development runs from multiple worktrees or variants. WinApp derives an identity and execution aliases from the staged input path. Set `uniqueDevelopmentIdentity = true` in `windows.application` or a named application to enable this by default. WinApp supports a single full-trust application and compatible manifest extensions. Use `--clean` to clear that development identity's data before deployment, or `--unregister-on-exit` for a launch that waits and unregisters afterward. For a detached session, run the matching variant's unregister task. It uses the deployed manifest and also checks for a layout left in the previous build directory structure.

```powershell
.\gradlew.bat :app:runWinAppPackageWinuiJvmMain --unique-identity --detach --json
.\gradlew.bat :app:unregisterWinAppPackageWinuiJvmMain
```

`unregister --prune` removes stale development registrations. `--with-alias` and `--without-alias` select execution-alias or package activation for a launch. Add `--symbols` to `--debug-output` to resolve native symbols.

Record WinUI performance by passing an empty or new capture directory to `--profile-directory`. Gradle reserves `--profile` for its own build reports. The task resolves the directory from the Gradle module and passes it to WinApp's `--profile`. The default `attach` mode records after process launch. Choose `elevated` for startup recording with UAC approval. The duration range is 1–300 seconds and the maximum raw trace size is 1–1024 MiB. Use a separate launch for DevTools inspection. [Performance guide](https://github.com/microsoft/winappCli/blob/v0.9.0/docs/guides/winui-performance.md)

The launch result contains `Profile.CaptureId`. Use that value for `$captureId` to end the recording after exercising the app, or wait for its duration limit before analysis.

```powershell
.\gradlew.bat :app:runWinAppPackageWinuiJvmMain --profile-directory=build/traces/first --profile-mode=attach --profile-duration-sec=10 --detach --json
.\gradlew.bat -q :app:winApp "--args=perf stop $captureId --json"
.\gradlew.bat -q :app:winApp '--args=perf analyze build/traces/first --json'
```

With Windows Sandbox enabled, a packaged desktop run can deploy its staged folder to the guest. Read the provider GUID from `target snapshot sandbox` and pass `--expect-sandbox=<guid>` when a command must use that instance. Use UI Automation to inspect the guest process. The Kotlin IDE's XAML Hot Reload and native debugger sessions use a local launch. [Sandbox execution](https://github.com/microsoft/winappCli/blob/v0.9.0/docs/sandbox-execution.md) · [UI Automation](https://github.com/microsoft/winappCli/blob/v0.9.0/docs/ui-automation.md)

```powershell
.\gradlew.bat -q :app:winApp '--args=target snapshot sandbox --json'
.\gradlew.bat :app:runWinAppPackageWinuiJvmMain --on=sandbox --detach --json
.\gradlew.bat -q :app:winApp "--args=ui inspect --on sandbox --app $guestProcessId --depth 2 --json"
```

For a local Gallery run, add `-CaptureScreenshot` to [test-gallery-ui.ps1](../.github/scripts/test-gallery-ui.ps1) to save `all-controls.png` and the CLI response in the evidence directory after navigation, scrolling and any profiling finish. The script targets the launched process. Failure captures remain automatic. Use the guest PID with `ui inspect --on sandbox` above for a sandbox run.

For WinUI 3 development, pass `--devtools=headless` to enable live visual tree and property inspection from the CLI, or `--devtools=on` to also open the in-app DevTools overlay. Use `--devtools=off` to select the default mode. Use `--detach` to inspect the running application from the same terminal.

```powershell
.\gradlew.bat runWinAppPackageWinuiJvmMain --devtools=headless --detach
.\gradlew.bat -q winApp '--args=devtools list'
.\gradlew.bat -q winApp "--args=devtools inspect --app $appProcessId --depth 2"
```

Use the WinApp CLI 0.9.0 executable selected by Gradle for the inspection commands. The same DevTools options work with `runWinAppPackageMingwX64MainDebugExecutable`, `runWinAppHostWinuiJvmMain`, and `runWinAppNativeMingwX64MainDebugExecutable`. The direct run tasks attach to the process after it loads WinUI. Set `devTools = WinAppDevToolsMode.On` in `windows.application` or a named variant to enable the overlay on these tasks and IDE Run. Import `io.github.composefluent.windows.toolkit.gradle.WinAppDevToolsMode` in a Kotlin build script. The overlay needs the application's WinUI control resources. See the [WinApp CLI 0.9.0 DevTools guide](https://github.com/microsoft/winappCli/blob/v0.9.0/docs/guides/devtools.md).

The same running application can receive source XAML updates through [Kotlin WinRT IDE Hot Reload](../winrt-compiler-plugin/ide/README.md#xaml-hot-reload). The IDE creates the session automatically. A Gradle launch can also accept an existing Hot Reload client’s session directory with `--hot-reload-directory='C:\path\to\session'`. Kotlin source edits use the IDE's rebuild and restart flow.

Run the JVM application through the generated host:

```powershell
.\gradlew.bat runWinAppHostWinuiJvmMain
```

Run the native executable path:

```powershell
.\gradlew.bat runReleaseExecutableMingwX64
```

`runWinAppHostWinuiJvmMain` and `runReleaseExecutableMingwX64` depend on their variant-specific staging tasks automatically. They stage WinRT runtime assets, authored host DLLs, Windows App SDK payloads, and application layout files before launch. The unsuffixed WinApp tasks are aggregate entry points; use a suffixed task when operating on one target variant. Do not wire staging or host tasks manually for the normal run path.

A minimal WinUI entry point starts XAML directly:

```kotlin
import microsoft.ui.xaml.Application
import microsoft.ui.xaml.LaunchActivatedEventArgs
import microsoft.ui.xaml.Thickness
import microsoft.ui.xaml.Window
import microsoft.ui.xaml.controls.Button
import microsoft.ui.xaml.controls.StackPanel
import microsoft.ui.xaml.controls.TextBlock
import microsoft.ui.xaml.controls.XamlControlsResources

fun main() {
    Application.start {
        DemoApp()
    }
}

class DemoApp : Application() {
    private var window: Window? = null

    override fun onLaunched(args: LaunchActivatedEventArgs) {
        Application.current.resources.mergedDictionaries.add(XamlControlsResources())

        val root = StackPanel().apply {
            padding = Thickness(24.0, 24.0, 24.0, 24.0)
            spacing = 12.0
            children.add(TextBlock().apply {
                text = "Hello from Kotlin WinRT"
                fontSize = 24.0
            })
            children.add(Button().apply {
                content = "OK"
            })
        }

        window = Window().apply {
            title = "Kotlin WinRT"
            content = root
            activate()
        }
    }
}
```

### XAML attached properties and typed values

Use the XAML package for automation and typed value helpers, and its `controls` package for
layout, scrolling and tooltips. For UWP, replace `microsoft.ui.xaml` with `windows.ui.xaml`.

```kotlin
import microsoft.ui.xaml.automationName
import microsoft.ui.xaml.controls.Button
import microsoft.ui.xaml.controls.gridColumn
import microsoft.ui.xaml.controls.gridRow
import microsoft.ui.xaml.controls.toolTip
import microsoft.ui.xaml.getWinRTOrNull

fun configure(button: Button) {
    button.gridRow = 1
    button.gridColumn = 2
    button.automationName = "Save"
    button.toolTip = button.resources?.getWinRTOrNull<String>("SaveHint")
}
```

On a control with registered dependency properties, import `dependencyProperty` and
`nullableDependencyProperty` from the XAML package. The delegates read the current value
on every access and write through `setValue`. The fallback only affects reads.

```kotlin
var title: String by dependencyProperty(TitleProperty, "")
var subtitle: String? by nullableDependencyProperty(SubtitleProperty)
```

For individual reads, use `getValueOrNull<T>(property)` or `getValueOrDefault(property, default)`.
Both dictionary and dependency property reads accept Kotlin values and query projected
interfaces through `asWinRTOrNull`. A missing or incompatible value yields null or the supplied default.

### Runtime and application host scopes

`RuntimeScope` is the explicit apartment scope for ordinary WinRT calls. It owns one successful
`CoInitializeEx` on the creating thread, and its `close()` must run on that same thread:

```kotlin
RuntimeScope.multiThreaded {
    // Ordinary WinRT calls.
}
```

The generated `runWinAppHost<Target><Compilation>` tasks already create the application
host and its UI apartment before entering your main function. Keep `Application.start` as the
normal XAML entry point and do not create another `RuntimeScope` around it.

Use `WinAppHostScope.run { Application.start { DemoApp() } }` for a main function shared by
generated launchers and direct JVM execution. It reuses an active host or reads the staged host
configuration and closes the host it creates. For custom launchers with only SDK assets, pass
an explicit configuration. Packaged framework-dependent apps use the MSIX framework dependency
and need neither the bootstrap DLL nor SDK version properties.

```kotlin
import io.github.composefluent.winrt.runtime.WinAppHostScope
import io.github.composefluent.winrt.runtime.WinAppHostConfiguration
import io.github.composefluent.winrt.runtime.WinAppPackageIdentity
import io.github.composefluent.winrt.runtime.WindowsAppSdkDeploymentMode
import microsoft.ui.xaml.Application

fun main() {
    WinAppHostScope.run(
        WinAppHostConfiguration.fromStagedRuntimeAssets(
            packageIdentity = WinAppPackageIdentity.Unpackaged,
            windowsAppSdkDeployment = WindowsAppSdkDeploymentMode.FrameworkDependent,
        ),
    ) {
        Application.start {
            DemoApp()
        }
    }
}
```

Use `Packaged` for a packaged identity, `SelfContained` when the staged payload owns the Windows
App SDK runtime, `FrameworkDependent` when the installed framework supplies it, `None` for a
WinApp without Windows App SDK, or `ExternallyInitialized` when another host already prepared the SDK.
An application host is unique per process, and both the host and deployment owner must be closed
on their creating thread. Closing the host performs application cleanup before releasing its
apartment and deployment owner; ordinary `RuntimeScope.close()` does not perform that process
cleanup.

When `windows { application {} }` is enabled, the plugin wires unpackaged `JavaExec` tasks to the staged payload and passes `-Dkotlin.winrt.runtimeAssetsRoot=...`. Custom native launchers or external packaging tools still need to place the staged `windows-package-runtime-assets` directory beside the launcher or pass `-Dkotlin.winrt.runtimeAssetsRoot=<path>`.

### Package artwork, sparse deployment and signatures

Set `visualAssetSource` in `windows.application` to generate Windows scale and target-size assets from artwork. The generated resources join the variant's PRI and MSIX inputs. JVM and Native launchers use the generated multi-size ICO. An explicit `launcherIcon` takes precedence. The restored Windows SDK supplies the resource compiler.

```kotlin
windows.application {
    visualAssetSource = layout.projectDirectory.file("artwork/app.svg")
    lightVisualAssetSource = layout.projectDirectory.file("artwork/app-light.png")
}
```

Run `generateWinAppVisualAssetsWinuiJvmMain` to inspect the images under `build/kotlin-winrt/intermediates/<variant>/visual-assets`. With signing enabled, the following tasks check Windows Authenticode policy and optionally pin the leaf certificate by SHA-256 or SHA-1. A configured signing thumbprint supplies the default pin.

```powershell
.\gradlew.bat :app:verifyWinAppPackageSignatureWinuiJvmMain "--expected-signer=$fingerprint"
.\gradlew.bat :app:verifyWinAppBundleSignature "--expected-signer=$fingerprint"
```

For APIs that require package identity during loose desktop development, use `prepareWinAppDebugIdentity<Variant>`. It stages the launcher, runtime and registered-host configuration in `build/kotlin-winrt/deployments/<variant>/debug/external`. The copy gets a checkout- and variant-specific identity and the matching application PRI. Register the copy explicitly, run its executable, then unregister the development manifest when finished.

```powershell
.\gradlew.bat :app:registerWinAppDebugIdentityWinuiJvmMain
.\gradlew.bat :app:unregisterWinAppDebugIdentityWinuiJvmMain
```

Use `unregisterWinAppPackage<Variant>` to remove a detached packaged development run using its own deployed manifest.

For a desktop installer that supplies the application's external location, run `assembleWinAppSparseWinuiJvmMain` or `assembleWinAppSparseMingwX64MainReleaseExecutable`. Each produces `external/` and `identity.msix` under `build/kotlin-winrt/packages/<variant>/sparse/`. The task embeds the staged manifest's identity into the copied launcher and its side-by-side manifest. The external host uses the variant's deployment setting and resolves framework dependencies through its registered package identity. Set `sparseTrustedLaunch = true` to require Windows build 26100 and include an external executable catalog. Configure signing and run `signWinAppSparse<variant>` to produce `identity-signed.msix`. An installer registers the signed identity with the final external directory using `Add-AppxPackage -Path <identity-signed.msix> -ExternalLocation <external-directory>`. [Microsoft sparse packaging guide](https://github.com/microsoft/winappCli/blob/v0.9.0/docs/guides/sparse.md)

Trusted Launch signing uses WinApp with SDK BuildTools `10.0.28000.2705` in its own signing workspace. The signing task verifies the merged catalog's signature and checks that it contains every external catalog member before publishing the signed file. A custom `signToolExecutable` must also produce that catalog. Use `verifyWinAppSparseSignature<variant> --expected-signer=<fingerprint>` to check Windows trust and your expected publisher.

### Direct WinUI performance recordings

Both JVM and Kotlin/Native development launchers can start a bounded recording against the exact PID that Gradle launched. The run task prints the capture ID and resolves relative output paths from the module. Use a new directory for each run.

```powershell
.\gradlew.bat :app:runWinAppHostWinuiJvmMain --profile-directory=build/traces/navigation --profile-duration-sec=60 --profile-max-size-mib=32 --detach
.\gradlew.bat :app:winApp "--args=perf mark $captureId --name settings-open"
.\gradlew.bat :app:winApp "--args=perf stop $captureId"
.\gradlew.bat :app:winApp '--args=perf analyze build/traces/navigation --json'
```

Use `runWinAppNativeMingwX64MainDebugExecutable` for the Native host. A direct recording starts after WinUI loads. Packaged launches additionally support elevated startup recording. [WinUI performance guide](https://github.com/microsoft/winappCli/blob/v0.9.0/docs/guides/winui-performance.md)

## Validation

Use Windows for full build and runtime validation:

```powershell
.\gradlew.bat test
.\gradlew.bat validateWinRTMingwParity
.\gradlew.bat validateWinRTFullWindowsSdkProjectionGate
.\gradlew.bat validateWinRTSampleSmoke
```

The sample modules' normal `check` tasks stay focused on compilation and unit tests. `validateWinRTSampleSmoke` runs the machine-dependent JVM/native launches and generated-output audits.

Run the projection benchmark matrix on an x64 Windows machine with .NET 8 and the Visual Studio C++ build tools:

```powershell
.\gradlew.bat :winrt-benchmarks:benchmarkAll
```

The generated comparison report is written to `winrt-benchmarks/build/reports/benchmarks/benchmark-report.md`. See `winrt-benchmarks/README.md` for workload semantics, runner prerequisites, and tuning parameters.

Useful focused sample runs:

```powershell
.\gradlew.bat :winrt-samples:runWinAppHostWinuiJvmMain
.\gradlew.bat :winrt-samples:runReleaseExecutableMingwX64
.\gradlew.bat :winrt-samples:winui-kmp-app:runWinAppHostWinuiJvmMain
.\gradlew.bat :winrt-samples:winui-kmp-app:runReleaseExecutableMingwX64
```

Run the WebView2 sample with an installed Evergreen WebView2 Runtime:

```powershell
& .\gradlew.bat "-Dkotlin.winrt.samples.runWebView2Sample=true" "-Dkotlin.winrt.samples.autoExitWinUI=false" :winrt-samples:runWinAppHostWinuiJvmMain
& .\gradlew.bat "-Dkotlin.winrt.samples.runWebView2Sample=true" "-Dkotlin.winrt.samples.autoExitWinUI=false" :winrt-samples:runReleaseExecutableMingwX64
```

The sample starts with embedded offline HTML and accepts HTTP or HTTPS addresses from its navigation bar. Both launch paths stage `WebView2Loader.dll` and the Windows App SDK payload through the normal application layout tasks, and keep WebView2 user data under `winrt-samples/build/kotlin-winrt/webview2-user-data` instead of the tracked application layout.

Build and validate this repository on Windows.

## Projection References

`kotlin-winrt` does not define WinRT projection behavior from scratch. Runtime classes, default interfaces, implemented interfaces, delegates, generic interfaces, parameterized IIDs, activation, authoring, and WinUI behavior are aligned with the Microsoft projection model:

- [C++/WinRT](https://github.com/microsoft/cppwinrt)
- [CsWinRT](https://github.com/microsoft/CsWinRT)

When local behavior disagrees with those projections, the intent is to change `kotlin-winrt` to match the reference projection model instead of inventing project-specific rules.

## XAML development permissions in built artifacts

JVM IDE Run/Debug and Gradle `runWinAppHost...` / `runWinAppPackage...` enable
Preview/Hot Reload capability automatically in a separate development runtime copy.
Building the host/JAR or producing a package does **not** enable those capabilities.
Directly launching that production output cannot enable them through environment
variables, JVM properties or startup arguments. Use the development run tasks to
retain the normal editing workflow, and distribute the build/package output, not
the isolated run directory. Ordinary Run still opens your application; Preview is
an explicit designer launch.

Native Debug retains development support. Native Release permanently denies these
entry points for that binary, including attempts through packaged activation
arguments. See [runtime development security](../winrt-runtime/HOT_RELOAD.md#development-runs-versus-production-artifacts)
for the artifact boundary and authentication requirements.
