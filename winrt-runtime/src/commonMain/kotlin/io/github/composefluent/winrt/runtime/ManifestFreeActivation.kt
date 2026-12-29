package io.github.composefluent.winrt.runtime

internal object ManifestFreeActivation {
    fun tryGet(runtimeClassName: String, interfaceId: Guid): ActivationResult =
        tryActivateFromDlls(runtimeClassName, interfaceId) { manifestFreeActivationCandidateDllNames(runtimeClassName) }
}

internal inline fun tryActivateFromDlls(
    runtimeClassName: String,
    interfaceId: Guid,
    candidates: () -> List<String>,
): ActivationResult {
    if (!PlatformRuntime.isWindows) return activationUnavailable()

    for (dllName in candidates()) {
        val module = DllModule.tryLoad(dllName) ?: continue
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

    return activationUnavailable()
}

private fun activationUnavailable(): ActivationResult =
    ActivationResult(KnownHResults.REGDB_E_CLASSNOTREG, PlatformAbi.nullPointer)
