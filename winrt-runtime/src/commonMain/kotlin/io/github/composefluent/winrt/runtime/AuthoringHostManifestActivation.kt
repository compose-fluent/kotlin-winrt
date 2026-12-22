package io.github.composefluent.winrt.runtime

import kotlinx.io.files.Path

internal object AuthoringHostManifestActivation {
    fun tryGet(runtimeClassName: String, interfaceId: Guid): ActivationResult {
        if (!PlatformRuntime.isWindows) {
            return failure()
        }

        for (targetDllName in targetDllNamesFor(runtimeClassName)) {
            val module = DllModule.tryLoad(targetDllName) ?: continue
            val activationFactoryResult = module.getActivationFactory(runtimeClassName)
            if (!activationFactoryResult.isSuccess) {
                if (!isActivationClassUnavailable(activationFactoryResult.hResult)) {
                    return activationFactoryResult
                }
                continue
            }

            if (interfaceId == IID.IActivationFactory) {
                return activationFactoryResult
            }

            return try {
                WinRTPlatformApi.queryInterfaceRaw(activationFactoryResult.pointer, interfaceId).toActivationResult()
            } finally {
                WinRTPlatformApi.releaseRaw(activationFactoryResult.pointer)
            }
        }

        return failure()
    }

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

    private fun failure(): ActivationResult =
        ActivationResult(KnownHResults.REGDB_E_CLASSNOTREG, PlatformAbi.nullPointer)

    private const val runtimeAssetsDirectoryName = "windows-package-runtime-assets"
}
