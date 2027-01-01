# Releasing Kotlin/WinRT

The [Release workflow](../.github/workflows/release.yml) runs when a stable `vX.Y.Z` tag is pushed. It checks the tag, `winrt.baseVersion` and `CHANGELOG.md`, builds signed JVM/Native Gallery packages and all three IDE variants, validates Maven publications locally and automatically publishes to Maven Central. After Central succeeds, separate jobs submit the Gradle plugin to Gradle Plugin Portal and create one GitHub Release with the changelog entry and checked assets.

## Credentials

Make these repository or organization secrets available to this repository's Actions runs:

- `MAVEN_CENTRAL_USERNAME`, `MAVEN_CENTRAL_PASSWORD`: Central Portal user-token credentials for the verified `io.github.compose-fluent` namespace.
- `MAVEN_GPG_KEY_ID`, `MAVEN_GPG_KEY_ARMOR`, `MAVEN_GPG_KEY_PASSWORD`: ASCII-armored signing key and credentials. Its public key must be discoverable by Central.
- `WINUI_GALLERY_SIGNING_PFX_BASE64`, `WINUI_GALLERY_SIGNING_PFX_PASSWORD`: unexpired signing PFX whose subject exactly matches `CN=ComposeFluent` in the Gallery manifest.
- `GRADLE_PUBLISH_KEY`, `GRADLE_PUBLISH_SECRET`: Gradle Plugin Portal API credentials, used by the `gradle-portal` job after Maven Central publication.

Environment-scoped credentials require the corresponding workflow jobs to select that environment before tagging. Organization secrets must grant this repository access. The workflow checks availability without logging values. Only the public certificate is attached to the release; private signing material is removed from the runner after packaging.

`io.github.compose-fluent.windows-toolkit` is approved and live on the [Gradle Plugin Portal](https://plugins.gradle.org/plugin/io.github.compose-fluent.windows-toolkit), so consumers can resolve stable releases directly from `gradlePluginPortal()` without a `resolutionStrategy` mapping.

## Prepare and tag

1. Review the preparation branch, base version, changelog, README examples and compatibility notes.
2. Validate on Windows with JDK 25, MSVC and the 22621 and 26100 Windows SDKs. The workflow checks both runtime targets, the three supported compiler versions, IDE tests, locally generated bindings and core publications. Gallery packaging builds and signs all three Gallery variants.
3. Merge the reviewed preparation into `master`, then tag the intended commit:

```powershell
git switch master
git pull --ff-only origin master
git tag -a v0.2.0 -m "Kotlin/WinRT 0.2.0"
git push origin v0.2.0
```

A local tag alone does not trigger GitHub Actions. Do not move a tag after publication.

Use the same core checks as the tag workflow to validate locally without uploading to Central.

```powershell
./.github/scripts/publish-release.ps1 -Tag v0.2.0 -Mode Verify -Artifacts Core
```

`Core` is the default. It runs `:winrt-projections:verifyLocalProjectionAbi` before publication. This checks generated sources, JVM bytecode, Native KLIBs and runtime accessors. It then builds the runtime, generator, compiler plugins, authoring libraries and Gradle plugin. `-DryRun` inspects task graphs without producing or uploading publications. `Verify` writes to Maven Local. Use a disposable environment for isolation.

### Optional prebuilt projections

Run this separate check only for a planned publication of prebuilt bindings. Install all configured SDK baselines and make the matching core artifacts available first.

```powershell
./.github/scripts/publish-release.ps1 -Tag v0.2.0 -Mode Verify -Artifacts Prebuilt
```

The tag workflow leaves this matrix out. `-Artifacts Prebuilt` selects the Windows SDK, Windows.UI.Xaml, WebView2 and Windows App SDK projections. The `windows-app-sdk` aggregate depends on `windows-webview2` and seven separately published `windows-app-sdk-*` modules (`interactive-experiences`, `foundation`, `widgets`, `ai`, `ml`, `search` and `winui`).

Projection versions follow the metadata baselines in [gradle.properties](../gradle.properties). Check for existing coordinates before using `-Mode Publish`. A newer core tag can still select an already published projection version.

## Kotlin Archive publications

The default is `LEGACY_MULTIPLE_PUBLICATIONS`. Keep this format for releases that support Kotlin 2.4.x. For a separate KGP 2.5.0 publication, opt in with the Gradle property. These commands use local verification repositories.

```powershell
.\gradlew.bat :publishProjectReviewRemediationArtifacts "-Pkotlin.publicationFormat=KOTLIN_ARCHIVE"
.\gradlew.bat :validatePublishedRuntimeOnlyConsumer "-Pkotlin.publicationFormat=KOTLIN_ARCHIVE"
.\gradlew.bat :validatePublishedWindowsWebView2Consumer "-Pkotlin.publicationFormat=KOTLIN_ARCHIVE"
```

A KMP library can also select the format in its own `build.gradle.kts` with KGP 2.5.0.

```kotlin
import org.jetbrains.kotlin.gradle.ExperimentalKotlinGradlePluginApi
import org.jetbrains.kotlin.gradle.plugin.KotlinPublicationFormat

kotlin {
    @OptIn(ExperimentalKotlinGradlePluginApi::class)
    publishing {
        publicationFormat = KotlinPublicationFormat.KOTLIN_ARCHIVE
    }
}
```

Publish all publications for the chosen Maven repository. With KAR, `kotlinMultiplatform` owns the compressed `.kar.xz` containing metadata, Native KLIBs and cinterops. JVM still publishes a separate JAR. The root Gradle module metadata selects the WinRT reference, demand and AppX variants. Preserve the `.module` files and classified artifacts. Use distinct versions or repositories for the two formats to avoid stale Maven metadata or Native artifacts.

KGP and the Native compiler have separate roles. KGP 2.5.0 can assemble and extract KAR with `kotlin.native.version=2.4.0`, including when the repository's publication settings select that version automatically. KGP warns about the mismatch. An explicit `-Pkotlin.native.version=2.5.0` selects the newer ABI. Neither setting makes a KAR readable by KGP 2.4.x. Leave `kotlin.allowIncompleteKotlinArchivePublication` at its default of `false` so missing targets fail publication. See the [consumer matrix](USAGE.md#consuming-kotlin-archives).

## Outputs

The compiler and bootstrap lowering each publish one artifact per supported Kotlin version. The default Kotlin 2.5.0 artifacts use their base names. Public `mingwX64` KLIBs and cinterops use the 2.4.0 Native ABI so applications on all three Kotlin versions can link them. The root `publish*` tasks select this compiler automatically. For a custom task that packages the same Native publications, pass `-PkotlinWinRT.nativePublication=true`. Core libraries and tools use the version selected by the release tag. Project releases use the release version as the IDE wizard fallback. Standalone `ide-v*` releases use the built-in default. The wizard selects a newer stable release when Maven Central lists one.

The `gradle-portal` job submits `io.github.compose-fluent.windows-toolkit:0.2.0` for tag `v0.2.0`. It checks the implementation JAR and marker versions, runs `publishPlugins --validate-only`, then runs `publishPlugins` with the same tag version. Its JARs, POMs and validation reports are retained as an Actions artifact.

GitHub assets are the two `Kotlin-WinUI-Gallery-0.2.0-{jvm,mingwX64}.msix` packages, `Kotlin-UWP-Gallery-0.2.0-mingwX64.msix`, three `kotlin-winrt-ide-0.2.0-{idea-263,as-262,as-canary-263}.zip` packages, `winui-gallery-signing.cer` and `SHA256SUMS.txt`.

The Gallery manifest uses `0.2.0.0` and the production identity; snapshots retain their `.snapshot` identity. The two WinUI 3 targets share `ComposeFluent.KotlinWinUIGallery` and are alternative installations. Native UWP uses `ComposeFluent.KotlinWinUI2Gallery`. Snapshot and standalone IDE workflows remain available separately.

## Failure recovery

Maven Central and GitHub Releases are separate services, not an atomic transaction. All application builds and local Maven checks finish before the first Central upload. The pipeline uses [`publishAndReleaseToMavenCentral`](https://vanniktech.github.io/gradle-maven-publish-plugin/central/#uploading-with-automatic-publishing) to automatically release uploads rather than leave them waiting for a manual Portal action. Central indexing can lag behind publication.

Gradle Plugin Portal submission runs independently of GitHub Release creation. A Portal failure marks its job as failed without blocking the GitHub Release or undoing Maven Central publication. Check whether the version was already submitted, fix the cause, and run [Publish Gradle Plugin Portal](../.github/workflows/publish-gradle-plugin-portal.yml) manually for the existing release tag without moving the tag or republishing Maven Central and GitHub Release artifacts.

For failures before upload, fix the cause and rerun failed jobs for the same tag. After partial Central publication, inspect deployment status and already-published coordinates before retrying: released coordinates cannot be overwritten. Do not blindly rerun every publication, particularly metadata-versioned projections. Complete only missing publications through a reviewed recovery change. If only GitHub Release creation fails, rerun that job with existing artifacts; do not republish Maven artifacts. If a release already exists, inspect its assets instead of creating another release.
