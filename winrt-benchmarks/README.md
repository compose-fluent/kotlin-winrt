# WinRT Projection Benchmarks

`winrt-benchmarks` compares the cost of the same WinRT ABI operations through four projections:

- Kotlin/JVM through `kotlin-winrt`
- Kotlin/Native `mingwX64` through `kotlin-winrt`
- .NET 8 through CsWinRT 2.2.0
- Native C++ through C++/WinRT 3.0.260818.1

The module belongs to the validation layer. It does not define runtime contracts or generator policy.

The opt-in `kotlin-native-abi` control uses the release Kotlin/Native executable, the same producer and the same Kotlin timing loop. Its timed calls use the raw Win64 getter, invoke, query and release entry points. Getter controls create their receiver during setup. The retained-delegate case acquires the next reference before releasing the previous one and invokes the last delegate during cleanup. The boxed-value cases query the specified closed interface and read the scalar or sum every array element. The ordinary getter checks presence and releases immediately, matching the C++ consumer. The projected Kotlin object sink keeps its last managed result until replacement.

For `ProjectionValuePerf.TryGetExistingDictionaryValue`, the ABI control acquires the dictionary during setup. Each timed lookup constructs the HSTRING for the same literal key, calls `HasKey` and then `Lookup` on a hit, checks for a non-null result and releases it. The projected Kotlin runner also constructs or recovers the returned object's wrapper.

```powershell
.\winrt-benchmarks\scripts\Measure-BenchmarkSnapshot.ps1 -Runners kotlin-native,kotlin-native-abi,cppwinrt -Scenarios ReflectionPerf.GetNewIntDelegate,ProjectionDelegatePerf.RetainFreshResult -FixedWork -MinimumIterations 32768
```

The two non-agile object controls run the same STA worker, Win32 events and COM-dispatching wait as the projected runner. Both construct a fresh Windows PopupMenu and read its Commands size on the STA. The cross-apartment control also prepares a typed agile reference on the STA, resolves it on the calling thread and reads the size there, following the C++/WinRT runner. The projected runtime prepares its agile reference on demand. The raw control acquires an activation factory for each construction and releases all of its owned interfaces.

The `QueryInterfacePerf` first-call ABI controls cache the activation factory during setup. Each timed call activates a fresh object, queries its default interface, releases the activation reference, reads an integer property and releases the default interface. `ConstructAndQueryNonDefaultInterfaceFirstCall` queries `IIntProperties` on that default interface, reads `IntProperty` at slot 6 and releases the queried interface before the default interface. The Fast ABI case borrows the base interface only while its derived owner is alive. The stock C++ runner reaches the same getter without using that base slot. The public Kotlin projection also publishes wrapper identity and can defer release until collection.

The `EventPerf.AddIntEventToNewEventSource` and `EventPerf.AddAndRemoveIntEventOnNewEventSource` ABI controls use the same fixture and handler capture as the projection. Both return the new publisher to the result consumer. The ABI control removes by the token returned from slot 32, as C++/WinRT does. The projected operation removes by handler, so the difference includes the work to find that subscription.

The two `ProjectionEventPerf` ABI controls activate a fresh projected source and create Kotlin delegate handles inside each timed operation. They register and raise through the component vtable, check the same callback sums and close the source before returning. The triple control registers three native handlers. The public Kotlin event can dispatch all three through one native registration and tracks removal tokens. The controls use the compatibility delegate entry and a temporary projected delegate reference. The public events use generated static callbacks. Timing differences therefore include callback marshaling, registration and cleanup.

The `ReflectionPerf.CreateAndIterateList` ABI control creates a fresh vector, marshals each input string, reads Size once and concatenates the returned strings in Kotlin. It releases the vector before returning. The public Kotlin projection uses managed lifetime. The original C++ loop checks Size on every iteration, including the final check. Account for these differences when comparing timings.

The `AsyncPerf.Complete` and `AsyncPerf.Return` ABI controls use the component's synchronously completed operations. Both check coroutine cancellation, read status through `IAsyncInfo`, call `GetResults` and release the operation before returning. The public projection can defer release. These controls do not cover suspension or cancellation of pending operations.

Use `winrt-benchmarks.exe --native-abi-control --list-scenarios` for the control catalog. The public projection catalog keeps its original workloads.

For synchronous completion with explicit cleanup, pass `--scoped-async-controls` as the first argument to either `winrt-benchmarks.exe` or `cppwinrt-benchmark.exe`. Use `--list-scenarios` to list the two controls. `AsyncPerf.CompleteAndClose` awaits an action and `AsyncPerf.ReturnAndClose` reads an integer result. Each operation closes its exclusively owned WinRT result within the measured batch and releases the projection's reference.

For the same two apartment scenarios, add `kotlin-native-prepared` to `-Runners` to measure an explicit handoff with the full Kotlin projection. On a requested transfer the sender calls `menu.nativeObject.prepareForCrossApartmentAccess()` before signaling the receiving thread. Compare this arm to `kotlin-native` to measure the cost of registering on first foreign use. Both arms read the same property on both apartments and use the same projected proxy and ownership rules.

`ProjectionStressPerf.ReadAlternatingExistingObjects` reads two distinct, already-live objects through `DefaultObjectProperty` on every operation. Setup retains both identities outside measurement. Kotlin and CsWinRT verify managed reference identity; C++ verifies the returned interface pointers. The checksum is two. Alternation exercises ordinary RCW identity-map lookups instead of repeatedly hitting one most-recent entry, while preserving the same two ABI reads on all four runners.

The C++ runner's component and Windows SDK projection headers are generated together with the pinned C++/WinRT version. The shared `BenchmarkComponent.dll` retains the original TestWinRT producer, keeping its ABI workload identical across runners. Snapshots record the consumer version in `projectionVersions.cppwinrt`. Earlier 2.x snapshots remain historical baselines and must not be labeled as 3.0 results.

## Reference Mapping

The workload source of truth is the pinned CsWinRT `src/Benchmarks` copy in [`reference`](reference/README.md). The module mirrors all 97 benchmark methods from its six benchmark families without substituting another WinRT workload:

| Reference family | Scenarios |
| --- | ---: |
| `QueryInterfacePerf` | 27 |
| `EventPerf` | 14 |
| `ReflectionPerf` | 39 |
| `GuidPerf` | 11 |
| `AsyncPerf` | 4 |
| `NonAgileObjectPerf` | 2 |

All four runners use the `BenchmarkComponent` built from TestWinRT commit `aa4edcd52542cfe036473d008d3f66c8a220d59d`. Scenario names, setup and cleanup, timed operations, async completion, and checksums follow the corresponding C# benchmark methods. A shared serialized harness gives Kotlin/JVM, Kotlin/Native, CsWinRT, and C++/WinRT the same warmup and measurement protocol. JSONL is only the result transport format.

Kotlin's synchronous scenario factories inline the operation and checksum into each batch loop, matching the C++ runner's template specialization. This avoids measuring generic lambda dispatch and primitive boxing on every iteration. Comparisons with older Kotlin runners that used generic loops include a harness change and must not be reported as runtime improvements. Async scenarios retain their existing coroutine execution model.

Matching scenarios and checksums do not imply identical projection work. In `ReflectionPerf.ExecuteMarshalingForExistingArray` and `ExecuteMarshalingForExistingNullable`, the C++ runner returns an `IInspectable`; Kotlin and CsWinRT project the type-erased result into a managed value, including unboxing and, for arrays, copying the contents. Inspect these paths alongside the CsWinRT results before treating their C++ ratios as ABI-call overhead. Preserve the managed projection semantics when optimizing them.

`GuidPerf` also needs separate interpretation: C++/WinRT's `guid_of<T>()` is `constexpr`, so the compiler can fold known GUIDs and their loop computations. Sub-nanosecond results are not measurements of runtime parameterized-IID hashing. Object and delegate creation additionally exercise the managed runners' wrapper identity, allocation, and eventual GC cleanup; use the GC diagnostics and independent process forks below to distinguish those costs from steady-state calls.

Every scenario validates a deterministic single-operation checksum before warmup. Each runner then calibrates that scenario toward an approximately 5 ms batch, capped at 100,000 operations. Warmup treats `warmupRounds` as a shared minimum and continues until it has covered at least 100,000 operations and 500 ms, or one second for a slow scenario, followed by five settling batches. This reduces startup effects but does not guarantee JIT stabilization: cold calibration can select a tiny batch and hit the time cap before enough operations execute. Results record the actual warmup rounds and operations; check these when assessing regressions. The report generator refuses to compare runners when their scenario sets, shared protocol parameters, or normalized checksums differ.

For lifecycle CPU, allocation, or process peak-memory comparisons, pass `--fixed-work` directly to each runner (or `-FixedWork -MinimumIterations N` to `scripts/Measure-BenchmarkSnapshot.ps1`). This executes one correctness operation, exactly the requested warmup rounds, and exactly the requested measurement rounds, each with the requested positive iteration count. It skips both calibration passes and adaptive warmup; the adaptive 100,000-operation cap does not apply. Choose enough work for stable measurements and apply identical parameters to both snapshots. A faster implementation can otherwise execute more calibration or warmup work, confounding whole-process metrics.

Result schema 4 records `fixedWork`, `validationOperations`, `calibrationOperations`, `warmupOperations`, and `measurementOperations`. These count calls through the scenario batch function; scenario preparation and cleanup are outside those counts, and optional memory diagnostics report their additional batch separately as `memory.operations`. Lifecycle wrappers must also use fixed work for any startup prelude and preserve its result. Reports accept schema 3 as historical adaptive results, reject mixed modes and invalid fixed-work counts, and keep adaptive throughput comparisons separate from fixed-work lifecycle comparisons.

The `benchmarkCatalogParity` gate derives the authoritative catalog directly from the `[MemoryDiagnoser]` classes and `[Benchmark]` methods in `reference`, then compares it with the catalogs exported by all four built runners. It also checks the explicitly listed supplemental scenarios. A renamed, missing, unexpected, or duplicated scenario fails the gate.

Gradle finishes the Kotlin build prerequisites before timing and serializes the four runner processes. This keeps project-parallel builds or another benchmark runner from competing with the active measurement.

## Prerequisites

- Windows x64
- JDK 25
- .NET 8 SDK or newer with the .NET 8 targeting pack
- Visual Studio or Build Tools with `Desktop development with C++` and an x64 MSVC toolset
- Windows SDK 10.0.26100.0 with C++/WinRT headers

The Gradle wrapper downloads the Kotlin and Kotlin/Native dependencies. The C++ runner discovers Windows Kits from the installed-kits registry first, then `KOTLIN_WINRT_WINDOWS_SDK_ROOT`, and finally the default location. It reports the exact missing Visual Studio or Windows SDK component instead of silently skipping it.

TestWinRT declares `BenchmarkComponent` as a Windows Store project even though it targets the desktop API family and CRT. The build overrides that application type and produces a desktop DLL with the same compiler options, so the Universal Windows Platform build tools are not required.

## Run

Run the complete matrix and generate Markdown plus JSON reports:

```powershell
.\gradlew.bat :winrt-benchmarks:benchmarkAll
```

Focused runners are also available:

```powershell
.\gradlew.bat :winrt-benchmarks:benchmarkKotlinJvm
.\gradlew.bat :winrt-benchmarks:benchmarkKotlinNative
.\gradlew.bat :winrt-benchmarks:benchmarkCsWinRT
.\gradlew.bat :winrt-benchmarks:benchmarkCppWinRT
.\gradlew.bat :winrt-benchmarks:benchmarkCatalogParity
```

Use Gradle properties to tune a run without changing the shared protocol. `warmupRounds` and `iterations` are minimums, not fixed counts:

```powershell
.\gradlew.bat `
  '--project-prop=kotlinWinRT.benchmarks.warmupRounds=8' `
  '--project-prop=kotlinWinRT.benchmarks.measurementRounds=25' `
  '--project-prop=kotlinWinRT.benchmarks.iterations=1' `
  '--project-prop=kotlinWinRT.benchmarks.filter=QueryInterfacePerf.QueryDefaultInterface,ReflectionPerf.ExecuteMarshalingForString' `
  :winrt-benchmarks:benchmarkAll
```

Results are written under `winrt-benchmarks/build/results/benchmarks`; the comparison report is written under `winrt-benchmarks/build/reports/benchmarks`.

For stable numbers, close unrelated workloads, use a fixed power mode, and compare repeated full runs. The benchmark reports ratios but intentionally does not enforce a pass/fail threshold until a repository baseline and accepted noise budget are established.

## Saved binaries, independent forks, and memory

For Kotlin/Native performance work, measure the MinGW and C++/WinRT binaries in their normal build directories. Run from the repository root with PowerShell 7:

```powershell
.\gradlew.bat :winrt-benchmarks:benchmarkNativeInPlace --no-configuration-cache
& ./winrt-benchmarks/scripts/Measure-BenchmarkSnapshot.ps1 -Scenarios 'ReflectionPerf.GetNewIntDelegate' -FixedWork -MinimumIterations 32768
```

Results default to `winrt-benchmarks/build/perf-active/timing`. Once you have retained the measurements, empty this directory to reuse it. Pass `-OutputDirectory` to keep a separate comparison.

When linking a separate Kotlin/Native consumer for a comparison, record the final link options for both executables. The [desktop link configuration](../windows-toolkit-gradle-plugin/src/main/kotlin/io/github/composefluent/windows/toolkit/gradle/MingwThreadLocalStorage.kt) normally selects Windows native TLS and sets `preCodegenInlineThreshold=20` for optimized desktop executables. Running `konanc -opt` alone can leave emulated TLS calls in the timed loop even with identical runtime KLIBs. Match the effective Gradle options before attributing a difference to projection or object lifetime. Keep the target's TLS requirements when testing UWP or libraries with an unknown host.

For interleaved trials, move the measured executable and its manifest into the fixed comparison slot before rebuilding. The move checks the input hashes and preserves an occupied slot. If interrupted between the two file moves, rerun the command to finish it. Run these commands after the initial `benchmarkNativeInPlace` build.

```powershell
$slot = 'winrt-benchmarks/build/perf-active'
$previous = & ./winrt-benchmarks/scripts/Move-BenchmarkNativeBaseline.ps1
# Apply the change and rebuild in the same working tree.
.\gradlew.bat :winrt-benchmarks:benchmarkNativeInPlace --no-configuration-cache
& ./winrt-benchmarks/scripts/Measure-BenchmarkSnapshot.ps1 -PreviousNativeManifest $previous -OutputDirectory "$slot/comparison" -Scenarios 'ReflectionPerf.GetNewIntDelegate' -Forks 6 -FixedWork -MinimumIterations 32768
```

The script rotates the previous Kotlin, current Kotlin and C++ runners against the same component and catalog. It verifies the input hashes before and after measurement. Retain the measurement data you need, then clear the completed result directories and the two previous-build files so the slot can be reused. A Kotlin runtime change uses the existing Gradle caches, generated sources and C++ build.

Add `-RepeatRunner kotlin-native-previous` to include an independent timing control for the baseline. The script runs the same executable again in each fork and records the second result as `kotlin-native-previous-repeat`. To measure variation in the current build alone, use `-Runners kotlin-native -RepeatRunner kotlin-native` with the live manifest.

To measure all four projections against the current checkout, generate the four-runner manifest in place. It points to the existing JVM classpath, .NET assemblies and native executables. The measurement script verifies their hashes before and after the run.

```powershell
.\gradlew.bat :winrt-benchmarks:benchmarkAllInPlace --no-configuration-cache
& ./winrt-benchmarks/scripts/Measure-BenchmarkSnapshot.ps1 -Snapshot winrt-benchmarks/build/benchmark-live-all -OutputDirectory winrt-benchmarks/build/perf-active/all -Scenarios 'ProjectionDelegatePerf.RetainFreshResult' -FixedWork -MinimumIterations 32768
```

To retain a runnable copy of all four projections after their build outputs change, request a snapshot explicitly:

```powershell
.\gradlew.bat :winrt-benchmarks:benchmarkSnapshot '-PkotlinWinRT.benchmarks.snapshot=E:/bench-results/before'
pwsh -File winrt-benchmarks/scripts/Measure-BenchmarkSnapshot.ps1 -Snapshot E:/bench-results/before -OutputDirectory E:/bench-results/before-timing
pwsh -File winrt-benchmarks/scripts/Measure-BenchmarkSnapshot.ps1 -Snapshot E:/bench-results/before -OutputDirectory E:/bench-results/before-memory -Memory
```

The script runs all 97 reference scenarios and the supplemental scenarios on all four runners, with three fresh process forks per scenario by default. Builds finish before measurement. Each fork uses eight minimum warmup rounds and 25 timing samples. Runner order rotates each fork and reverses after every full rotation; use twice the runner count in forks (eight for four runners) to balance positions and pair order completely. A timeout fails the run instead of silently omitting a scenario. `-Runners`, `-Scenarios`, and `-Forks` narrow diagnostic runs; use the unfiltered matrix for validation. Snapshots record revision, tracked working-tree changes, launch arguments, binaries, reference assets, and catalogs. Keep the snapshot at its original absolute path, and retain the configured JVM/.NET installations.

Both in-place runs and saved snapshots write each fork's result, process measurements and affinity to `measurements.jsonl`. Distinct console diagnostics and failed-fork files stay in the results directory. Pass `-KeepForkFiles` when a diagnostic tool needs separate per-fork files.

Timing processes use `Normal` priority by default. `-ProcessPriority AboveNormal` applies the same higher priority to every runner without changing system-wide settings. Keep priority identical across comparisons; the run manifest records it along with the order policy. Even balanced runs can be noisy: inspect individual forks and use an identical-binary control when a small change appears to affect unrelated scenarios.

Compare completed runs with `Compare-BenchmarkSnapshots.ps1 -Before <before-results> -After <after-results> -OutputPath <comparison.json>`. It rejects incomplete matrices, duplicate forks, protocol/checksum mismatches, and mixing timing with memory mode. Comparison schema 2 reports each fork's mean ns/op (total measured batch time divided by measured operations), the median of those independent fork means, and their ratio. The four-runner report uses the same mean in report schema 4; raw runner schema 3 is unchanged. Individual fork values and batch median/p95 diagnostics remain available.

Each raw sample averages a whole batch. Its median and p95 are **not individual-call latency percentiles**: changing batch size can reverse their comparison when GC work moves between batches, even with identical total work. Since batches within a fork have equal operation counts, their arithmetic mean includes every measured operation and is invariant to regrouping the same measured work. It still excludes deferred cleanup after measurement. Evaluate allocation/lifetime changes with fixed-work CPU, memory and completed-cleanup measurements as well as throughput. Report batch diagnostics separately, inspect all forks, and use independent repeats to resolve uncertainty; do not silently drop a failed metric or select a favorable batch size.

Run `pwsh -File winrt-benchmarks/scripts/Test-BenchmarkStatistics.ps1` to validate aggregation, sample rejection and both report formats.

For very short operations, use more samples, for example `-MeasurementRounds 1000` (up to 10,000). The runners cap calibrated batches at 100,000 operations, including an `iterations` request above that limit; check the recorded `iterations` rather than assuming a larger request lengthened the measurement. Use identical sample counts on both snapshots, and keep extended diagnostic runs separate from the standard matrix.

For JVM regression checks affected by cold calibration, specify both `-WarmupRounds 200 -MinimumIterations 5000`. This guarantees at least one million warmup operations before timing, while allowing calibration to increase the batch. Apply the same parameters to both snapshots and inspect the sample distribution across fresh forks. `-MinimumIterations` overrides the snapshot's iteration argument only when supplied; otherwise its launch arguments remain in effect. The run manifest records the requested warmup rounds, measurement rounds, and iteration override.

`measurements.jsonl` records timings and both kernel memory peaks for each process. After the runner exits, the launcher reads `processPeakWorkingSetBytes` and `processPeakCommitBytes` from its retained process handle. These cover startup through teardown, including processes that exit between the 50 ms working-set and private-byte samples. The comparison reports kernel peaks when every fork on that side recorded them. Earlier records still provide their sampled measurements. [Windows process memory counters](https://learn.microsoft.com/en-us/windows/win32/api/psapi/ns-psapi-process_memory_counters)

In `-Memory` mode a separate, checksum-validated batch after timing records:

* JVM and CsWinRT: current-thread managed allocated bytes and operation count. Divide to obtain B/op; worker-thread and native allocations are excluded.
* JVM, Native and CsWinRT also report `heapAfterScenarioCloseBytes` after scenario cleanup, clearing the result sink and collecting again. This process-wide reading includes the benchmark result and shared caches. Taking it adds zero scenario operations.
* JVM, Native and CsWinRT: managed heap occupancy before and after that batch, with two collection requests and the result sink cleared. Scenario setup stays alive. Deltas may be negative and are not proof of a leak or a per-operation allocation count.
* Native: cumulative allocated bytes are explicitly `null`/`unavailable`; the public `GC.lastGCInfo` API provides occupancy, not a cumulative allocation counter. C++ has no managed heap metrics. Both still have process memory samples.

Run memory diagnostics separately from timing comparisons because forced collections change subsequent execution. Per-scenario process isolation prevents previous scenarios from retaining objects or filling caches. Native collections are synchronous; JVM collection requests rely on the standard JVM configuration (do not disable explicit GC). Native memory excludes COM/native heaps; use the process measurements alongside it.

The comparison includes managed-memory medians and individual allocation samples where available. Allocation batches run immediately after collection: weak-reference cleanup and cache repopulation can contribute to their allocation counts, so these are post-collection diagnostics, not guaranteed steady-state B/op. Large differences between forks require investigation rather than averaging them away.

The 97 scenarios match reference *operations*, not necessarily equal projection work. For example, `ExecuteMarshalingForExistingArray` and `ExecuteMarshalingForExistingNullable` return `IInspectable` in C++, whereas CsWinRT/Kotlin project boxed values into language values. These ratios include unboxing/projection costs and must not be described as pure ABI-call overhead. Keep the original catalog unchanged for continuity.

`NonAgileObjectPerf.ConstructAndQueryNonAgileObject` version 3 creates an `agile_ref` on the C++ STA worker and resolves it on the calling thread before querying `Commands`. CsWinRT/Kotlin provide that apartment resolution through their object references. The older C++ scenario accessed the worker's raw interface from the caller, so version 2 timings do not represent the same cross-apartment work. The construction-only scenario remains version 2 and does not create an agile reference. Each worker continues to dispatch COM calls while waiting.

`ProjectionStressPerf.SetMixedNullableValues` supplements the reference catalog. One measured operation writes `Int32(4)`, `BlittableStruct(2)`, and `TimeSpan(100 ticks)` in that order on the same component instance. This alternates three boxed types with warm per-type caches and exposes allocation costs hidden by single-type hot caches. All four runners execute those same three setters; reported time and allocation are per three-write operation. It is not part of the original 97-scenario aggregate.

`ProjectionValuePerf.ReadExistingNullable` and `ProjectionValuePerf.SumExistingArray` supplement the catalog with equivalent observable value consumption. All four runners read the boxed `Int32` value (checksum `123`), or unbox and sum every element of the boxed `Int32` array `{0, 42, 1729, -1}` (checksum `1770`). C++ explicitly queries and reads the value; Kotlin and CsWinRT use their automatic object projection. Dynamic type resolution, array representation, and lifetime management remain implementation costs. Compare these scenarios alongside the historical object-return cases; adding the value reads is a comparison correction, not a runtime speedup.

`ProjectionValuePerf.TryGetExistingDictionaryValue` reads the same existing key from a cached map and returns the projected object (checksum `1`). Kotlin uses `Map.get`, CsWinRT uses `TryGetValue`, and C++ calls `HasKey` before `Lookup`. All three paths allow a key to disappear between the two calls. Compare this with `ReflectionPerf.ExistingDictionaryLookup2`, where C++ uses only `Lookup` and C# uses the throwing indexer.

`ProjectionValuePerf.CountExistingDictionaryHits100` and `ProjectionValuePerf.RetainExistingDictionaryValues1000` fetch the map once inside each timed operation. The first counts non-null hits for 100 reads of `"a"` (checksum 100). The second holds each value until the next lookup returns and compares their identities. The first non-null read and each matching non-null successor contribute one (checksum 1000). Kotlin uses `Map.get`, CsWinRT uses `TryGetValue`, and C++ and the Native ABI control perform `HasKey` followed by `Lookup`, treating `E_BOUNDS` from lookup as a miss. All return an integer and keep the previous value local to that operation. Timing is in ns per entire 100- or 1000-lookup operation.

`ProjectionDelegatePerf.PassFreshCapture` passes a newly created delegate that captures a changing integer; the component must store that exact integer on every call. `ProjectionDelegatePerf.PassHeldNative` passes an existing native delegate acquired once during setup; reading the component property must return 4. Both perform one `CallForInt` and one property read per operation on all four runners. They isolate the effect of a fresh callback versus reuse without changing the 97 pinned workloads. The catalog has sixteen supplemental scenarios.

The optional `kotlin-native-abi` control for these two inputs calls slots 38 (`CallForInt`) and 30 (`IntProperty`) directly. Both controls hold a native delegate obtained during setup until cleanup. For a fresh capture the control creates a generated delegate handle and owns its interface through the call, matching the event controls. This includes Kotlin callback conversion. Compiler specialization of scalar captures in the full projection can avoid that work. The held case passes the same borrowed pointer on each iteration.

The historical `ReflectionPerf.GetNewIntDelegate` stores the result in a Kotlin result slot, while C++ observes the delegate and releases its local reference on return. For matched workloads, all four runners use `ProjectionDelegatePerf.ObserveFreshResult` to test only for a non-null result. In `ProjectionDelegatePerf.RetainFreshResult` each runner holds the previous result while fetching the next, checks that the fresh delegate is non-null and distinct, and replaces the retained reference. Teardown invokes the last delegate and checks that it returns 4. `ProjectionDelegatePerf.InvokeFreshResult` calls the fresh delegate immediately and includes its return value of 4 in the checksum. Timing measures the projected operations. GC-driven release can finish after the timed loop.

The two supplemental ProjectionGuidPerf workloads read the unsigned Data1 field of the class’s default IID and the closed string-to-class dictionary IID. CsWinRT 2.2.0 uses the generated default interface here because GetIID on the managed class returns a different CLR GUID. Each iteration XORs that field with a volatile zero and adds it to the batch checksum. This permits compile-time IID calculation and requires a scalar read in every iteration. The expected words are 0x2b0a2c7e and 0x2ef50ef9.

The ProjectionEventPerf workloads set a fresh component’s integer property to one before registering handlers. RegisterAndRaiseIntAndDouble raises once per event type and weights the two observed values by 1 and 16. RaiseThreeIntHandlers raises once and weights its three handlers by 1, 16 and 256. They return 17 and 273 respectively. Every runner keeps the subscriptions on the source and ends the operation after the callbacks, retaining only the scalar result. Physical COM release timing can differ and requires separate lifetime measurements.

For these two scenarios, select `-Runners kotlin-native,kotlin-native-closed,kotlin-native-abi` and pass the scenario names to `-Scenarios`. The optional `kotlin-native-closed` control runs the same projected handler code and closes the publisher's native reference after the callbacks, inside the timed operation. This matches the thin ABI publisher lifetime. Compare it with the regular Kotlin/Native runner to separate deferred release costs from registration and dispatch. The three-handler projection still shares one native registration. Use a separate `-NativeGcDiagnostics` run for collection counts and live roots.

## Compilation performance

Measure compilation independently, without runtime benchmarks competing for CPU:

```powershell
pwsh -File winrt-benchmarks/scripts/Measure-Compilation.ps1 `
  -BuildTask :winrt-runtime:compileKotlinMingwX64 -CleanTask :winrt-runtime:clean `
  -ProbeFile E:/repo/kotlin-winrt/winrt-runtime/src/commonMain/kotlin/CompilationBenchmarkProbe.kt `
  -OutputDirectory E:/bench-results/native-compile
```

Use `:winrt-runtime:compileKotlinJvm` for JVM, or specify a sample's build/link and clean tasks to measure the full projection/application pipeline. The probe must be a new `.kt` file in a compiled source set. The script preserves existing files, changes the probe's function body, and removes it in `finally`. Three rounds measure selected-module clean builds, unchanged builds, and single-file body edits; cleaning is outside the timed build. Build cache and configuration cache are disabled, dependency caches are retained, and Gradle daemon startup can affect the first round. Each result includes task outcomes and a Gradle profile for inspecting compile/link costs. Compare identical tasks, toolchain, arguments, and machine conditions; this is not a cold dependency-download benchmark. `-GradleArguments` passes machine-specific settings or init scripts without changing repository configuration.

### Native projection retention

Use the same build for the [demand explanation](../docs/USAGE.md), implementation and final symbols. This example reads a Release executable before stripping. Run from the repository root with PowerShell 7.2 or later, LLVM and the matching Kotlin/Native distribution on PATH.

```powershell
.\gradlew.bat :winui-gallery:explainReleaseExecutableWinRTDemand :winui-gallery:linkReleaseExecutableMingwX64
$build = 'winui-gallery/build'
llvm-nm --numeric-sort "$build/bin/mingwX64/releaseExecutable/winui-gallery.exe" > "$build/gallery.nm"
klib.bat dump-ir "$build/classes/kotlin/mingwX64/main/klib/winui-gallery" > "$build/gallery.ir"
& .\winrt-benchmarks\scripts\Get-NativeProjectionLinkReport.ps1 `
    -DemandDirectory "$build/kotlin-winrt/native-demand/releaseExecutable" `
    -Symbols "$build/gallery.nm" -IrDump "$build/gallery.ir" | Export-Csv "$build/retention.csv"
```

Compare rows by `Type` across runs. `MetadataReads` counts static object reads in the supplied consumer IR dumps. Omit `-IrDump` to leave that column empty. `ClassLinked`, `MetadataLinked`, `IdentityInitializer` and `InternalConstructor` report exact symbols in the final image. A closed descriptor can keep a metadata class without its wrapper constructor. Inlining can remove a symbol while retaining its code. Measure initialization and first-use costs separately. Types with no local registrar have blank observations.

### Native GC diagnostics

Use `Measure-BenchmarkSnapshot.ps1 -NativeGcDiagnostics -Runners kotlin-native` (or
the Native executable's `--native-gc-diagnostics`) to investigate allocation-heavy
slow batches. `nativeGcSnapshots[0]` is the observation before timing begins;
entry `i + 1` is observed after timing sample `i`. A null observation means no GC
has completed yet. Each observation describes only the latest completed GC:
repeated epochs refer to the same collection, and epoch gaps mean intermediate
collections were not captured. These are not cumulative allocation statistics.

The snapshots report GC duration, total stop-the-world pause duration, heap bytes
before/after collection, stable-reference roots, marked objects, and post-GC
cleanup duration. A null cleanup duration means reclamation is still pending.
Snapshots are read outside the timed interval without forcing a GC or waiting
for cleanup. Reading them allocates and can perturb subsequent samples, so the
run is marked `native-gc-diagnostic` and cannot be compared with ordinary timing
or heap-retention runs. Confirm any optimization using diagnostics disabled.

### Snapshot retention

Keep only the baseline and candidate needed by the active comparison. Once a comparison is complete, retain its measurements and version metadata, then remove superseded executables and dependencies. Snapshots contain runtime assets only; reference source checkouts, headers, and compiler tools are not copied.

For experiments saved under the repository's root `build` directory, preview and apply cleanup with the exact directory names to retain:

```powershell
& ./winrt-benchmarks/scripts/Remove-BenchmarkArtifacts.ps1 -KeepSnapshotNames @('perf-before', 'perf-after')
& ./winrt-benchmarks/scripts/Remove-BenchmarkArtifacts.ps1 -KeepSnapshotNames @('perf-before', 'perf-after') -Apply
```

For completed runs produced by earlier benchmark scripts, use Python 3.9 or later
to preview duplicate fork files in a results directory. Add `--apply` to remove
files whose results already appear in the complete measurement stream, along
with empty process logs. Distinct stdout, stderr and affinity diagnostics stay
available at their original paths.

```powershell
python winrt-benchmarks/scripts/Compact-BenchmarkResults.py winrt-benchmarks/build/reports/benchmarks
```

Call the script directly from PowerShell when passing an array: `& ./winrt-benchmarks/scripts/Remove-BenchmarkArtifacts.ps1 -KeepSnapshotNames @('perf-before', 'perf-after') -Apply`. Do not clean a snapshot while its runners are executing. Cleanup preserves measurement files, catalogs and snapshot manifests; removed snapshots can still be compared through their saved results but must be rebuilt to run again. It also removes old standalone test binaries and profiling dumps in performance experiment directories. Source trees, module build outputs and dependency caches are outside its scope. The command defaults to a preview and rejects paths outside the repository build tree or paths containing directory links.
