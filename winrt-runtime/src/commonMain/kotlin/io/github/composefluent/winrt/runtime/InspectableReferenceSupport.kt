package io.github.composefluent.winrt.runtime

internal object ActivationFactoryReferenceSupport {
    fun activateInstance(comPtr: ComPtr): IInspectableReference =
        wrapActivatedInstance(activateOwnedInspectable(comPtr), IID.IInspectable, WinRTObjectReferenceMarshalingType.Unknown)

    fun activateInstance(
        comPtr: ComPtr,
        interfaceId: Guid,
        marshalingType: WinRTObjectReferenceMarshalingType = WinRTObjectReferenceMarshalingType.Unknown,
    ): IInspectableReference {
        val activated = activateOwnedInspectable(comPtr)
        try {
            return withQueryInterfaceResult(activated, interfaceId) { hr, pointer ->
                if (hr < 0) throwOwnedInterfaceResultFailure(hr, pointer, "IUnknown.QueryInterface")
                wrapActivatedInstance(pointer, interfaceId, marshalingType)
            }
        } finally {
            WinRTPlatformApi.releaseRaw(activated)
        }
    }

    fun activateDefaultInstance(
        comPtr: ComPtr,
        defaultInterfaceId: Guid,
        marshalingType: WinRTObjectReferenceMarshalingType,
    ): IInspectableReference =
        // IInspectable and the default interface can have different vtables (e.g. WinUI TextBlock).
        activateInstance(comPtr, defaultInterfaceId, marshalingType)

    private fun activateOwnedInspectable(comPtr: ComPtr): RawAddress =
        comPtr.withCallPointer { factory ->
            withVtablePointerResult(factory, IActivationFactoryVftblSlots.ActivateInstance) { hr, pointer ->
                if (hr < 0) throwOwnedInterfaceResultFailure(hr, pointer, "IActivationFactory.ActivateInstance")
                pointer
            }
        }

    private fun wrapActivatedInstance(
        pointer: RawAddress,
        interfaceId: Guid,
        marshalingType: WinRTObjectReferenceMarshalingType,
    ): IInspectableReference {
        val raw = pointer.asRawComPtr()
        val agile = marshalingType === WinRTObjectReferenceMarshalingType.Agile && !PlatformAbi.isNull(raw)
        val owner = if (agile) {
            createProjectedResultOwner(raw, interfaceId, marshalingType)
        } else {
            ComPtr.createForOwnedAbi(raw, interfaceId, marshalingType)
        }
        return ComWrappersSupport.withProjectionFailureCleanup(owner) {
            val reference = InspectableReference(owner)
            if (agile) {
                try {
                    // The unpublished owner holds this default interface. A failed
                    // optional query needs neither call support nor a tracker source.
                    val tracker = tryQueryComInterface(pointer, IID.IReferenceTracker)
                    if (!PlatformAbi.isNull(tracker)) owner.consumeAgileActivationTracker(tracker)
                } finally {
                    winRTKeepAlive(owner)
                }
            } else owner.tryInitializeReferenceTracker()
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
