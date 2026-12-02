# kotlin-winrt

This repository projects WinRT and WinUI to Kotlin/JVM and Kotlin/Native (`mingwX64`). Optimize for the affected Kotlin runtime while preserving the WinRT ABI, the public Kotlin API, COM identity, ownership, lifetime and concurrency guarantees.

## Working on a change

- When locating code in a checkout with a `.codegraph/` index, start with `codegraph_explore` or `codegraph explore "<symbol or file>"`. Use ordinary source search in unindexed checkouts.
- Use the C#/WinRT (`.cswinrt/`) and C++/WinRT (`.cppwinrt/`) sources only to clarify observable behavior or analyze a bug. The source mappings in `PLAN.md` are lookup aids for that purpose. Linked worktrees can use the copies in the main checkout. Resolve differences against WinMD metadata, the WinRT ABI and the public Kotlin contract.
- Write Gradle configuration in documentation, sample projects and generated build scripts using Kotlin DSL. Use property assignment such as `signPackage = true` for both literal values and providers.
- Proceed with in-scope local edits, builds, tests and requested benchmarks. Fix regressions introduced by the change and rerun the affected checks. Preserve unrelated changes, including staged files.

## Module ownership and dependency order

For work that crosses modules, start at the earliest missing prerequisite and follow its affected callers. Keep local fixes in the owning module. A broader redesign needs a concrete behavioral requirement or a measured cost.

1. `winrt-runtime` owns ABI interop and object lifetime. Build on ABI primitives, initialization, object identity and activation before generic IID support, delegates, collections and async.
2. `winrt-metadata` loads WinMD and normalizes types, interfaces and member signatures into the model consumed by the generator.
3. `winrt-generator` emits declarations and then members, activation and specialized projections. `winrt-compiler-plugin` owns compiler lowering. Give each type or ABI-shape classification one owner and specialize from metadata when it is known at generation time.
4. `winrt-projections` contains deterministic generated bindings. Fix the emitting rule and regenerate the affected output. Limit handwritten bindings to narrow smoke coverage.
5. `winrt-authoring` owns hosting, activation factories and the lifetime of authored objects at the ABI boundary.
6. `winrt-samples` exercises supported behavior end to end. Put missing runtime or generator functionality in its owning module.

Keep tests and target-specific submodules under their owning modules. Use `io.github.composefluent.winrt` as the package root and document exceptions required by external APIs. Establish new shared features on JVM first. Keep shared contracts in common code and FFI mechanics in target-specific source sets. Record any unsupported behavior with the affected target.

## Windows validation

Use PowerShell and `.\gradlew.bat` on Windows. From WSL, invoke Windows Gradle through `./.agent_scripts/run_windows_gradle.sh`.

- **Documentation** — For a prose-only change, review the diff, run `git diff --check` and verify any links or commands you changed.
- **Code** — Start with the affected module and target. For a bug fix, verify the failing case through its normal entry point under the relevant ownership or threading conditions. Exercise both JVM and `mingwX64` consumers of shared changes. For the runtime, the test tasks are `:winrt-runtime:jvmTest` and `:winrt-runtime:mingwX64Test`. Broaden checks when a caller or failure warrants it.
- **Completion** — Report the observed result, the checks that ran and any unresolved failure. For a measured change, include the comparison and where to find the evidence.

## Native performance work

Use the previous Kotlin build as the baseline for deciding whether the change helped. The [benchmark README](winrt-benchmarks/README.md) gives the runner commands and explains the measurements.

1. Build in the current checkout with `:winrt-benchmarks:benchmarkNativeInPlace --no-configuration-cache`. Before rebuilding a candidate, move the previous executable and manifest into `winrt-benchmarks/build/perf-active` with [Move-BenchmarkNativeBaseline.ps1](winrt-benchmarks/scripts/Move-BenchmarkNativeBaseline.ps1). Reuse the component, C++ runner, build outputs, reference sources and tool caches. Use a portable snapshot when it needs to run outside the checkout.
2. Where equivalent cases exist, compare the full Kotlin/Native projection, thin Kotlin ABI and C++/WinRT against the same component and fixed workload across independent forks. Record the C++/WinRT version. For lifetime changes, measure allocations and verify that final releases have completed.
3. Report the before/after difference with units and run-to-run uncertainty. If the measurements cannot distinguish a gain from noise, report that result. Use the controls to distinguish projection overhead, Kotlin/Native runtime and GC costs, and native toolchain effects. Check the JVM control for regressions when shared code changes.
4. Keep the Git revision, any uncommitted diff, input hashes, build settings, measurements and unique probes needed to reproduce the result. Once the evidence is saved, remove the batch's temporary files, verify the comparison slot is empty and check the space reclaimed.

## Plans and commits

- Use [PLAN.md](PLAN.md) for approved scope, dependency order and current status. Update existing items' status directly. Adding, removing, rewording, reordering or otherwise changing the scope or structure of items requires explicit user approval.
- Use `- [ ]` for pending, `- [ ] doing:` for active, `- [ ] skipped:` for intentionally skipped and `- [x]` for completed work. Keep proposals and missing prerequisites in task or module notes, and logs and measurements with the experiment.
- Use Superpowers only when the user requests it for the current task. Keep temporary workflow notes out of commits unless requested as project documentation.
- Commit with explicit user authorization. Once authorized, commit each verified feature or fix separately, stage only its files and name the changed behavior in the commit message.
