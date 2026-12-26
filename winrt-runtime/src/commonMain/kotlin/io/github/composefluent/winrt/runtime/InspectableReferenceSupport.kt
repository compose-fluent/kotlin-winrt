package io.github.composefluent.winrt.runtime

internal expect fun tryActivateDefaultInstance(
    factory: ActivationFactoryReference,
    interfaceId: Guid,
    marshalingType: WinRTObjectReferenceMarshalingType,
    unpublished: Boolean = false,
): IInspectableReference?

// Only the generated constructor consumes these results. Direct factory calls and
// temporary getter activations can escape without an identity publication.
@PublishedApi
internal fun winRTActivateForPublication(
    factory: ActivationFactoryReference, interfaceId: Guid, marshalingType: WinRTObjectReferenceMarshalingType,
): IInspectableReference =
    ActivationFactoryReferenceSupport.activateInstance(
        factory, interfaceId, marshalingType, unpublished = useTableOwnedDelegateResults,
    )

@PublishedApi
internal fun winRTAdoptForPublication(
    pointerBits: Long, hr: Int, interfaceId: Guid, marshalingType: WinRTObjectReferenceMarshalingType,
): IInspectableReference {
    if (hr < 0) return winRTAdoptInspectableFactoryResult(pointerBits, hr, interfaceId, marshalingType)
    return InspectableReference(RawAddress(pointerBits).asRawComPtr(), interfaceId, marshalingType,
        unpublished = useTableOwnedDelegateResults)
}

internal object ActivationFactoryReferenceSupport {
    fun activateInstance(factory: ActivationFactoryReference): IInspectableReference =
        wrapActivatedInstance(activateOwnedInspectable(factory), IID.IInspectable, WinRTObjectReferenceMarshalingType.Unknown)

    fun activateInstance(
        factory: ActivationFactoryReference,
        interfaceId: Guid,
        marshalingType: WinRTObjectReferenceMarshalingType,
        unpublished: Boolean = false,
    ): IInspectableReference {
        tryActivateDefaultInstance(factory, interfaceId, marshalingType, unpublished)?.let { return it }
        val activated = activateOwnedInspectable(factory)
        try {
            return withQueryInterfaceResult(activated, interfaceId) { hr, pointer ->
                if (hr < 0) {
                    // A failed query may echo the borrowed activation pointer. The finally
                    // block already owns its release. Keep rollback for a distinct output.
                    val output = if (pointer == activated) RawAddress.Null else pointer
                    throwOwnedInterfaceResultFailure(hr, output, "IUnknown.QueryInterface")
                }
                wrapActivatedInstance(pointer, interfaceId, marshalingType, unpublished = unpublished)
            }
        } finally {
            WinRTPlatformApi.releaseRaw(activated)
        }
    }

    // A reentrant close can fail on the last lease after ActivateInstance succeeds.
    private fun activateOwnedInspectable(reference: ActivationFactoryReference): RawAddress =
        reference.readOwnedAbiResult { factory ->
            withVtablePointerResult(factory, IActivationFactoryVftblSlots.ActivateInstance) { hr, pointer ->
                if (hr < 0) throwOwnedInterfaceResultFailure(hr, pointer, "IActivationFactory.ActivateInstance")
                pointer
            }
        }

    internal fun wrapActivatedInstance(
        pointer: RawAddress,
        interfaceId: Guid,
        marshalingType: WinRTObjectReferenceMarshalingType,
        trackerResult: NativeStructScratchFrame? = null,
        unpublished: Boolean = false,
    ): IInspectableReference {
        val raw = pointer.asRawComPtr()
        val agile = marshalingType === WinRTObjectReferenceMarshalingType.Agile && !PlatformAbi.isNull(raw)
        val reference = if (agile) InspectableReference(raw, interfaceId, marshalingType, unpublished)
        else InspectableReference(ComPtr.createForOwnedAbi(raw, interfaceId, marshalingType))
        return ComWrappersSupport.withProjectionFailureCleanup(reference) {
            if (agile || trackerResult != null && marshalingType == WinRTObjectReferenceMarshalingType.Standard) {
                try {
                    // The unpublished owner holds this default interface. A failed
                    // optional query needs neither call support nor a tracker source.
                    val tracker = if (trackerResult == null) tryQueryComInterface(pointer, IID.IReferenceTracker)
                    else trackerResult.readPointerAt(8).also { trackerResult.writePointerAt(8, RawAddress.Null) }
                    if (!PlatformAbi.isNull(tracker)) reference.comPtr.consumeActivationTracker(tracker)
                } finally {
                    winRTKeepAlive(reference)
                }
            } else reference.tryInitializeReferenceTracker()
            reference
        }
    }
}

internal object InspectableReferenceSupport {
    inline fun getRuntimeClassName(
        noThrow: Boolean,
        invokeGetRuntimeClassName: (RawAddress) -> Int,
    ): String? =
        acquireNativeScalarScratchFrame().use { hStringOut ->
            val hResult = invokeGetRuntimeClassName(hStringOut.pointer)
            if (HResult(hResult).isFailure) {
                if (noThrow) {
                    return null
                }
                WinRTPlatformApi.checkSucceededRaw(hResult)
            }

            val handle = hStringOut.readPointer()
            if (PlatformAbi.isNull(handle)) {
                return null
            }
            // CsWinRT 3 CreateObject scopes the returned HSTRING to type resolution.
            // Reuse the owned-result consumer instead of allocating a temporary owner.
            return consumeOwnedHString(handle)
        }
}
