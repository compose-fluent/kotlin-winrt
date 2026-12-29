package io.github.composefluent.windows.toolkit.gradle

import io.github.composefluent.winrt.metadata.WinRTMetadataCache
import io.github.composefluent.winrt.metadata.WinRTMetadataSource
import io.github.composefluent.winrt.metadata.WinRTMetadataSourceResolver
import java.io.File
import java.nio.file.Path

/** Each task resolves its own declarations. Only normalized metadata can be shared by content. */
internal class ProjectionMetadataSources(
    registryRoots: List<String>?,
    sdkDeclared: Boolean,
    sdkVersion: String?,
    includeExtensions: Boolean,
) {
    private val roots = registryRoots?.orNullIfEmpty()?.map(Path::of)
    val sdkSources = if (sdkDeclared) {
        listOf(WinRTMetadataSource.windowsSdk(sdkVersion, includeExtensions, registryRoots = roots))
    } else emptyList()

    fun resolve(
        metadataInputs: List<String>,
        nugetPackages: List<String>,
        lockFiles: Iterable<File>,
        dependencies: ProjectionDependencyInputs,
        outputRoot: Path,
    ): WinRTMetadataCache {
        val explicit = metadataInputs.map { WinRTMetadataSource.parse(it).withWindowsSdkRegistryRoots(roots) }
        val packages = (nugetPackages + dependencies.nugetPackages).distinct().sorted()
        // The preparation manifest owns its extracted files. Standalone tasks use their own temporary directory.
        val directory = outputRoot.resolve("dependency-authored-metadata")
        GradleFileOperations.cleanDirectory(directory)
        val authored = writeDependencyAuthoredMetadataRecords(dependencies.authoredMetadata, directory)
            // Dependency identities are an unordered Gradle file input.
            .sortedBy { it.fileName.toString().lowercase() }
            .map(WinRTMetadataSource::path)
        return WinRTMetadataSourceResolver.resolve(
            resolveWinAppProjectionSources(explicit, packages, lockFiles) + sdkSources + authored,
        )
    }
}
