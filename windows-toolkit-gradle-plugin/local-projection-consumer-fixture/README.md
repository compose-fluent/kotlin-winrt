# Local projection consumer

Run this Windows x64 fixture from the repository root with JDK 25, the .NET 10 SDK, the Windows 10.0.26100.0 SDK and the normal Kotlin/Native toolchain.

```powershell
$verify = './windows-toolkit-gradle-plugin/local-projection-consumer-fixture/verify.ps1'
& $verify -CompilerVersion '2.5.0' -Processes 100 -FreshCache -ProjectedReceiver
& $verify -CompilerVersion '2.4.0','2.4.20','2.5.0' -Processes 100
& $verify -CompilerVersion '2.5.0' -SelectNamespaces
& $verify -CompilerVersion '2.5.0','2.4.20','2.4.0' -CheckIdentity
```

The script publishes the toolkit and its dependencies to a new local Maven directory. It builds a separate consumer in the system temporary directory for each Kotlin version. The consumer restricts the toolkit group to that repository and rejects requests for `winrt-projections-*`, including transitive dependencies. `-FreshCache` gives each consumer an empty Gradle user home. The installed SDK, Kotlin/Native toolchain and local component caches can still be reused. The script prints the temporary directory and leaves it available for inspecting Gradle profiles and the linked DLL.

- `:bindings` generates four selected SDK types and their dependencies from WinMD. `-SelectNamespaces` selects the corresponding namespaces for the same calls.
- `:producer` and `:reader` both export that one module. `:app` depends only on the two libraries. The JVM runner reads the binary WinMD identity and maps `Windows.Foundation.Uri` to `System.Uri` in the example bridge.
- Both targets exercise enum vector reads and writes on an unconnected filter and create a media source from a file URI. The JVM checks an exported reference after closing the original wrapper. The Native DLL transfers a reference to a .NET callback on the same MTA thread after closing both Kotlin wrappers. The callback queries IInspectable and IUnknown, checks the original COM identity and releases every owned reference. Each child must complete two transfers. The fixture sends no HTTP requests and starts no playback.
- `-ProjectedReceiver` uses the Windows target of .NET 10. It can restore `Microsoft.Windows.SDK.NET.Ref` from NuGet. The callback also projects the pointer to `Windows.Media.Core.MediaSource`, compares its `System.Uri` with the original file URI, and queries the C#/WinRT wrapper for the same COM identity. Omit this switch to use the plain .NET 10 host and its COM checks offline.
- The Release DLL treats partial linkage diagnostics as errors. Each host child process races the first call on two threads and then exchanges the two workloads, so it cannot inherit a successful registration from an earlier run.
- `-CheckIdentity` publishes the bindings into a private file repository. Four separate Release builds of `:identity` consume that publication. They check activation, a typed `combineUri` result, an erased COM result and finally a pure identity lookup. Each run checks the factory decision, generated registrations and a second lookup or call. The typed and erased probes use the SDK factory through the ABI to avoid projected constructors. The final build removes the last value use and resolves Uri and its internal default interface twice. Inspect `identity/build/kotlin-winrt/native-demand-reports/releaseExecutable` for the dependency paths. Rebuild a single case with `-PidentityProbe=construct`, `typed`, `erased` or `identity`.

For the Native-only build cost, use the consumer directory and Maven repository printed by the script. From the source repository, run `.\gradlew.bat -p $consumer "-PwinrtRepository=$repository" :app:linkReleaseSharedMingwX64 --no-build-cache --no-configuration-cache --profile`. Repeat without editing the sources and check that generation, demand compilation and linking are up to date. The demand report is under `app/build/kotlin-winrt/native-demand/releaseShared`. Its implementation type count excludes declarations provided by the runtime.
