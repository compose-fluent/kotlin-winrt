package io.github.composefluent.winrt.runtime

import kotlinx.io.files.Path

internal object AuthoringHostManifestActivation {
    fun tryGet(runtimeClassName: String, interfaceId: Guid): ActivationResult =
        tryActivateFromDlls(runtimeClassName, interfaceId) { targetDllNamesFor(runtimeClassName) }

    @OptIn(InternalWinRTApi::class)
    internal fun targetDllNamesFor(runtimeClassName: String): List<String> =
        hostManifestFiles()
            .asSequence()
            .mapNotNull { path ->
                runCatching { AuthoredHostManifestRecord.parse(path.readText()) }.getOrNull()
                    ?.declaredTargets()?.get(runtimeClassName)
            }
            .filter { target -> target.endsWith(".dll", ignoreCase = true) }
            .distinct()
            .toList()

    private fun hostManifestFiles(): List<Path> =
        runtimeAssetsRootCandidates()
            .flatMap { root -> Path(root).walkFiles() }
            .filter { path -> path.fileName.endsWith(".host.json", ignoreCase = true) }
            .distinctBy { path -> path.canonicalString() }

    private fun runtimeAssetsRootCandidates(): List<String> =
        listOf(
            runtimeAssetsDirectoryName,
            "build/$runtimeAssetsDirectoryName",
        )

    private const val runtimeAssetsDirectoryName = "windows-package-runtime-assets"
}
