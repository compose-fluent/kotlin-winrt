package io.github.composefluent.winrt.runtime

internal expect fun tryActivateDefaultInstance(
    factory: ActivationFactoryReference,
    interfaceId: Guid,
    marshalingType: WinRTObjectReferenceMarshalingType,
    unpublished: Boolean = false,
    target: WinRTObjectBase<*>? = null,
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

// Only emitted for a statically agile sealed constructor. The public factory
// continues to return a normal owned InspectableReference.
@PublishedApi
internal fun winRTAdoptFusedAgile(
    pointerBits: Long, hr: Int, interfaceId: Guid, marshalingType: WinRTObjectReferenceMarshalingType,
): Long {
    if (hr < 0) throwOwnedInterfaceResultFailure(hr, RawAddress(pointerBits), "WinRT call")
    if (pointerBits == 0L) throwNullFactoryResult(interfaceId, marshalingType)
    return pointerBits
}

@NoNativeInline
private fun throwNullFactoryResult(
    interfaceId: Guid, marshalingType: WinRTObjectReferenceMarshalingType,
): Nothing = throw IllegalArgumentException("Null factory result for $interfaceId ($marshalingType)")

@PublishedApi
internal fun winRTAdoptFusedAgile(
    pointer: RawComPtr, interfaceId: Guid, marshalingType: WinRTObjectReferenceMarshalingType,
): Long = winRTAdoptFusedAgile(pointer.value, 0, interfaceId, marshalingType)

internal object ActivationFactoryReferenceSupport {
    fun activateInstance(factory: ActivationFactoryReference): IInspectableReference =
        wrapActivatedInstance(activateOwnedInspectable(factory), IID.IInspectable, WinRTObjectReferenceMarshalingType.Unknown)

    fun activateInstance(
        factory: ActivationFactoryReference,
        interfaceId: Guid,
        marshalingType: WinRTObjectReferenceMarshalingType,
        unpublished: Boolean = false,
    ): IInspectableReference = checkNotNull(activateInstance(factory, interfaceId, marshalingType, null, unpublished))

    fun activateInstance(
        factory: ActivationFactoryReference,
        interfaceId: Guid,
        marshalingType: WinRTObjectReferenceMarshalingType,
        target: WinRTObjectBase<*>?,
        unpublished: Boolean = true,
    ): IInspectableReference? {
        tryActivateDefaultInstance(factory, interfaceId, marshalingType, unpublished, target)?.let { return it }
        if (target?.hasInitializedNativeObject == true) return null
        return activateOtherInstance(factory, interfaceId, marshalingType, target, unpublished)
    }

    @RetainNativeEntry @NoNativeInline
    private fun activateOtherInstance(
        factory: ActivationFactoryReference, interfaceId: Guid, marshalingType: WinRTObjectReferenceMarshalingType,
        target: WinRTObjectBase<*>?, unpublished: Boolean,
    ): IInspectableReference? {
        val activated = activateOwnedInspectable(factory)
        try {
            return withQueryInterfaceResult(activated, interfaceId) { hr, pointer ->
                if (hr < 0) {
                    // A failed query may echo the borrowed activation pointer. The finally
                    // block already owns its release. Keep rollback for a distinct output.
                    val output = if (pointer == activated) RawAddress.Null else pointer
                    throwOwnedInterfaceResultFailure(hr, output, "IUnknown.QueryInterface")
                }
                if (target != null && pointer.value != 0L) {
                    val tracker = ComWrappersSupport.withProjectionFailureCleanup(pointer) {
                        tryQueryComInterface(pointer, IID.IReferenceTracker)
                    }
                    if (tracker.value == 0L) {
                        target.initializeFusedOwner(pointer.value, false)
                        return null
                    }
                    val reference = InspectableReference(pointer.asRawComPtr(), interfaceId, marshalingType, true)
                    return ComWrappersSupport.withProjectionFailureCleanup(reference) {
                        reference.comPtr.consumeActivationTracker(tracker)
                        reference
                    }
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
