package io.github.composefluent.winrt.runtime

internal object ActivationFactoryReferenceSupport {
    fun activateInstance(factory: ActivationFactoryReference): IInspectableReference =
        wrapActivatedInstance(activateOwnedInspectable(factory), IID.IInspectable, WinRTObjectReferenceMarshalingType.Unknown)

    fun activateInstance(
        factory: ActivationFactoryReference,
        interfaceId: Guid,
        marshalingType: WinRTObjectReferenceMarshalingType,
    ): IInspectableReference {
        val activated = activateOwnedInspectable(factory)
        try {
            return withQueryInterfaceResult(activated, interfaceId) { hr, pointer ->
                if (hr < 0) {
                    // A failed query may echo the borrowed activation pointer. The finally
                    // block already owns its release. Keep rollback for a distinct output.
                    val output = if (pointer == activated) RawAddress.Null else pointer
                    throwOwnedInterfaceResultFailure(hr, output, "IUnknown.QueryInterface")
                }
                wrapActivatedInstance(pointer, interfaceId, marshalingType)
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
