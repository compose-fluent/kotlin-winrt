package io.github.composefluent.winrt.runtime

import kotlinx.atomicfu.atomic

@PublishedApi
internal open class RawComObjectReferenceSupport(
    @PublishedApi internal val pointer: RawComPtr,
    interfaceIdLowBits: Long,
    interfaceIdHighBits: Long,
    knownInterfaceId: Guid?,
    @PublishedApi internal val preventReleaseOnDispose: Boolean,
    val isAggregated: Boolean,
    trackContext: Boolean,
    knownFreeThreaded: Boolean,
    marshalingType: WinRTObjectReferenceMarshalingType,
) : ComFinalizationOwner(), () -> Unit {
    // The full Native Cleaner retains this action, never its owning ComPtr.
    // Pointer-only ownership keeps a separate registration, detached on promotion.
    // Match createCleanerImpl's exception policy at the finalizer boundary.
    override fun invoke() {
        try {
            closeComPtrSupportFromFinalizer(this)
        } catch (_: Throwable) {
        }
    }

    // CsWinRT 3 WindowsRuntimeObjectReference.Lifecycle: close bit + active calls.
    // The next bit records who closed the owner. It does not describe the executing thread.
    private val lifetime = atomic(0)

    // Keep the atomic container private so AtomicFU can lower it to a field.
    // Published inline call leases expose only primitive operations across modules.
    @PublishedApi
    internal fun loadLifetime(): Int = lifetime.value

    @PublishedApi
    internal fun compareAndSetLifetime(expected: Int, updated: Int): Boolean = lifetime.compareAndSet(expected, updated)

    @PublishedApi
    internal fun decrementLifetime(): Int = lifetime.addAndGet(-1)

    /** Seeds an unpublished agile support before existing call leases transfer to it. */
    internal fun initializeUnpublishedCallCount(count: Int) {
        lifetime.value = count
    }

    private var trackerRegistration: ReferenceTrackerRegistration? = null
    // Retain the existing agility/FTM probe result; a null context alone does not prove agility.
    // CsWinRT 3.0 FreeThreadedObjectReference.DerivedTryAsNative preserves agility
    // across QI on the same object. Initialization uses known class metadata first;
    // unknown ABI pointers must still be probed.
    internal val callsAreFreeThreaded = trackContext &&
        (knownFreeThreaded || when (marshalingType) {
            WinRTObjectReferenceMarshalingType.Agile -> true
            WinRTObjectReferenceMarshalingType.Standard -> false
            WinRTObjectReferenceMarshalingType.Unknown -> ComThreadingSupport.isFreeThreaded(pointer)
        })
    @PublishedApi
    internal var objectContext =
        if (trackContext) {
            ObjectReferenceContext.capture(
                pointer = pointer,
                interfaceIdLowBits = interfaceIdLowBits,
                interfaceIdHighBits = interfaceIdHighBits,
                knownInterfaceId = knownInterfaceId,
                callsAreFreeThreaded = callsAreFreeThreaded,
            )
        } else {
            null
        }

    internal open val managedCcwReleaseIdentity: RawAddress get() = RawAddress.Null
    internal open val nativeObjectLifetime: WinRTNativeObjectLifetime? get() = null
    protected open fun afterRelease() {}


    internal val canUseScopedQueryInterfaceLease: Boolean
        get() = callsAreFreeThreaded && objectContext == null && !hasReferenceTracker && !isAggregated

    // C++/WinRT-style pointer ownership is sufficient only while cleanup has
    // no managed/context/tracker obligations. Native promotes before attaching a tracker.
    internal open val canFinalizeOwnedPointer: Boolean
        get() = callsAreFreeThreaded && objectContext == null && !hasReferenceTracker &&
            !preventReleaseOnDispose && !isAggregated

    internal open val canRegisterPointerCleaner: Boolean get() = canFinalizeOwnedPointer

    val isDisposed: Boolean
        get() = lifetime.value < 0

    val hasReferenceTracker: Boolean
        get() = trackerRegistration != null

    val referenceTrackerHandle: RawComPtr
        get() = trackerRegistration?.pointer ?: PlatformAbi.nullComPtr

    // CsWinRT GetThisPtrUnsafe inlines the no-context case. Keep the nullable
    // context branch explicit so the RawComPtr result never needs boxing.
    @Suppress("NOTHING_TO_INLINE")
    inline fun pointerForCurrentContext(): RawComPtr {
        val context = objectContext
        return if (context == null) pointer else context.pointerForCurrentContext()
    }

    /** See [ObjectReferenceContext.isCallableInCurrentContext]. */
    val isCallableInCurrentContext: Boolean
        get() = objectContext?.isCallableInCurrentContext() ?: true

    fun attachReferenceTracker(
        trackerPointer: RawComPtr,
        trackerSource: PlatformManagedWeakReference<ReferenceTrackerSource>,
        addRefForObjectReference: Boolean,
        releaseTrackerSourceOnDispose: Boolean,
        retainTrackerPointer: (RawComPtr) -> Unit,
        addRefFromTrackerSourceCallback: (RawComPtr) -> Unit,
        ownsTrackerPointer: Boolean = true,
    ) {
        if (hasReferenceTracker) {
            return
        }
        retainFinalizerStateIfRequired(this)
        if (objectContext == null) {
            objectContext = ObjectReferenceContext.captureForReferenceTrackerRelease(pointer)
        }
        val registration = ReferenceTrackerRegistration(trackerPointer, trackerSource, ownsTrackerPointer)
        ReferenceTrackerManager.attach(registration)
        trackerRegistration = registration
        retainTrackerPointer(trackerPointer)
        addRefFromTrackerSourceCallback(trackerPointer)
        if (addRefForObjectReference) {
            addRefFromTrackerSourceCallback(trackerPointer)
        }
        registration.releaseSourceOnDispose = releaseTrackerSourceOnDispose
    }

    fun <T> tryQueryInterface(
        requestedInterfaceId: Guid,
        addRefFromTrackerSourceCallback: (RawComPtr) -> Unit,
        wrapReference: (RawComPtr, Guid, RawComPtr, Boolean, Boolean) -> T,
    ): T? {
        return withCall { activePointer ->
            withQueryInterfaceResult(activePointer.asRawAddress(), requestedInterfaceId) { hResult, pointer ->
                val queriedPointer = pointer.asRawComPtr()
                if (hResult == KnownHResults.E_NOINTERFACE.value || PlatformAbi.isNull(queriedPointer)) {
                    return null
                }
                WinRTPlatformApi.checkSucceededRaw(hResult)
                if (isAggregated) {
                    WinRTPlatformApi.releaseRaw(pointer)
                }
                addRefFromTrackerSource(addRefFromTrackerSourceCallback)
                return wrapReference(
                    queriedPointer,
                    requestedInterfaceId,
                    referenceTrackerHandle,
                    isAggregated,
                    isAggregated,
                )
            }
        }
    }

    fun <T> queryInterface(
        requestedInterfaceId: Guid,
        addRefFromTrackerSourceCallback: (RawComPtr) -> Unit,
        wrapReference: (RawComPtr, Guid, RawComPtr, Boolean, Boolean) -> T,
    ): Result<T> =
        runCatching {
            tryQueryInterface(requestedInterfaceId, addRefFromTrackerSourceCallback, wrapReference)
                ?: throw WinRTUnsupportedOperationException(
                    "QueryInterface failed for $requestedInterfaceId with ${KnownHResults.E_NOINTERFACE}",
                    KnownHResults.E_NOINTERFACE,
                )
        }

    fun tryInitializeReferenceTracker(
        trackerSourceOwner: ComPtr,
        addRefFromTrackerSource: Boolean,
        retainTrackerPointer: (RawComPtr) -> Unit,
        addRefFromTrackerSourceCallback: (RawComPtr) -> Unit,
        ownsTrackerPointer: Boolean = true,
    ): Boolean {
        return withCall { activePointer ->
            if (hasReferenceTracker) {
                return true
            }

            val trackerPointer = tryQueryComInterface(
                activePointer.asRawAddress(),
                IID.IReferenceTracker,
            ).asRawComPtr()
            if (PlatformAbi.isNull(trackerPointer)) {
                return false
            }
            try {
                attachReferenceTracker(
                    trackerPointer = trackerPointer,
                    trackerSource = trackerSourceOwner.getOrCreateTrackerSourceReference(),
                    addRefForObjectReference = addRefFromTrackerSource,
                    releaseTrackerSourceOnDispose = addRefFromTrackerSource,
                    retainTrackerPointer = retainTrackerPointer,
                    addRefFromTrackerSourceCallback = addRefFromTrackerSourceCallback,
                    ownsTrackerPointer = ownsTrackerPointer,
                )
            } finally {
                WinRTPlatformApi.releaseRaw(trackerPointer.asRawAddress())
            }
            return true
        }
    }

    // CsWinRT marks AddRefUnsafe/TryAddRefUnsafe aggressively inline. Keep the
    // hot state transition in the caller instead of adding Native managed frames.
    @Suppress("NOTHING_TO_INLINE")
    inline fun beginCall() {
        while (true) {
            val current = loadLifetime()
            if (current < 0) throwDisposedObjectReference()
            if (current >= CALL_COUNT_MASK) throwComCallLeaseOverflow()
            if (compareAndSetLifetime(current, current + 1)) return
        }
    }

    @Suppress("NOTHING_TO_INLINE")
    inline fun endCall() {
        val remaining = decrementLifetime()
        if (remaining < 0 && remaining and CALL_COUNT_MASK == 0) {
            disposeNativeResources(remaining and FINALIZER_CLOSE != 0)
        }
    }

    inline fun <T> withCall(block: (RawComPtr) -> T): T {
        beginCall()
        try {
            return block(pointerForCurrentContext())
        } finally {
            endCall()
        }
    }

    fun close(origin: ComReleaseOrigin = ComReleaseOrigin.Explicit) {
        val closing = if (origin == ComReleaseOrigin.Finalizer) Int.MIN_VALUE or FINALIZER_CLOSE else Int.MIN_VALUE
        while (true) {
            val current = lifetime.value
            if (current < 0) return
            if (lifetime.compareAndSet(current, current or closing)) {
                if (current == 0) requestRelease(origin)
                return
            }
        }
    }

    // Keep the Boolean entry point used by already compiled inline call leases.
    @PublishedApi
    internal fun disposeNativeResources(fromFinalizer: Boolean) {
        requestRelease(if (fromFinalizer) ComReleaseOrigin.Finalizer else ComReleaseOrigin.Explicit)
    }

    private fun requestRelease(origin: ComReleaseOrigin) {
        if (!ReferenceTrackerManager.deferOwnerRelease(this, origin)) releaseInContext(origin)
    }

    // Context-free owners do not allocate a callback. A cleaner must never synchronously
    // enter an STA that might itself be waiting for Native GC.
    internal fun releaseInContext(origin: ComReleaseOrigin) {
        val context = objectContext
        when {
            context == null -> disconnectAndRelease(origin)
            origin == ComReleaseOrigin.Finalizer -> context.deferToOriginalContext { disconnectAndRelease(origin) }
            else -> context.callInOriginalContext({ disconnectAndRelease(origin) })
        }
    }

    private fun disconnectAndRelease(origin: ComReleaseOrigin) {
        val registration = trackerRegistration
        if (registration != null && ReferenceTrackerManager.detach(registration, this, origin)) return
        // We are already executing in the owning context (or its shutdown fallback).
        releaseReferencesAndContext(origin)
    }

    /** A host flush may run in a different apartment from the original disconnect. */
    internal fun completeDisconnectedRelease() {
        val origin = if (lifetime.value and FINALIZER_CLOSE != 0) ComReleaseOrigin.Finalizer else ComReleaseOrigin.Explicit
        val context = objectContext
        if (context == null) releaseReferencesAndContext(origin)
        else context.callInOriginalContext({ releaseReferencesAndContext(origin) })
    }

    private fun releaseReferencesAndContext(origin: ComReleaseOrigin) {
        try {
            releaseReferences()
        } finally {
            try {
                nativeObjectLifetime?.release(origin == ComReleaseOrigin.Finalizer)
            } finally {
                try {
                    objectContext?.close()
                } finally {
                    afterRelease()
                }
            }
        }
    }

    private fun releaseReferences() {
        if (!preventReleaseOnDispose) {
            releaseFromTrackerSource(::invokeReferenceTrackerReleaseOnPointer)
            releaseOwnedPointer()
        }
        releaseReferenceTracker(::invokeReferenceTrackerReleaseOnPointer, ::invokeIUnknownReleaseOnPointer)
    }

    protected open fun releaseOwnedPointer() = releaseFinalizerOwnedPointer(pointer.asRawAddress())

    // The local agile CCW vtable owns its target until Release. Its Cleaner can
    // hold just that pointer until attaching a tracker promotes the registration.
    internal class AgileLocal(
        pointer: RawComPtr,
        interfaceIdLowBits: Long,
        interfaceIdHighBits: Long,
        knownInterfaceId: Guid?,
        override val managedCcwReleaseIdentity: RawAddress,
    ) : RawComObjectReferenceSupport(
        pointer, interfaceIdLowBits, interfaceIdHighBits, knownInterfaceId,
        preventReleaseOnDispose = false, isAggregated = false, trackContext = false,
        knownFreeThreaded = false, marshalingType = WinRTObjectReferenceMarshalingType.Agile,
    ) {
        override val canRegisterPointerCleaner: Boolean get() = objectContext == null && !hasReferenceTracker

        override fun releaseOwnedPointer() =
            releaseFinalizerOwnedLocalPointer(pointer.asRawAddress(), managedCcwReleaseIdentity)
    }

    // Native composable and locally authored references carry their extra release obligations
    // in the owner itself. Ordinary external references need only the IUnknown release above.
    internal class WithReleaseState(
        pointer: RawComPtr,
        interfaceIdLowBits: Long,
        interfaceIdHighBits: Long,
        knownInterfaceId: Guid?,
        preventReleaseOnDispose: Boolean,
        isAggregated: Boolean,
        trackContext: Boolean,
        knownFreeThreaded: Boolean,
        marshalingType: WinRTObjectReferenceMarshalingType,
        override val managedCcwReleaseIdentity: RawAddress,
        nativeLifetime: WinRTNativeObjectLifetime?,
        private val onReleased: (() -> Unit)?,
    ) : RawComObjectReferenceSupport(
        pointer, interfaceIdLowBits, interfaceIdHighBits, knownInterfaceId, preventReleaseOnDispose,
        isAggregated, trackContext, knownFreeThreaded, marshalingType,
    ) {
        override val nativeObjectLifetime = nativeLifetime?.let {
            try {
                it.retain()
            } catch (failure: Throwable) {
                objectContext?.close()
                throw failure
            }
        }
        override val canFinalizeOwnedPointer: Boolean get() = false

        override fun releaseOwnedPointer() {
            if (!tryReleaseManagedCcwReference(managedCcwReleaseIdentity)) super.releaseOwnedPointer()
        }

        override fun afterRelease() { onReleased?.invoke() }
    }

    @PublishedApi
    internal companion object {
        @Suppress("NOTHING_TO_INLINE")
        internal inline fun create(
            pointer: RawComPtr,
            interfaceIdLowBits: Long,
            interfaceIdHighBits: Long,
            knownInterfaceId: Guid?,
            preventReleaseOnDispose: Boolean = false,
            isAggregated: Boolean = false,
            trackContext: Boolean = true,
            managedCcwReleaseIdentity: RawAddress = RawAddress.Null,
            nativeObjectLifetime: WinRTNativeObjectLifetime? = null,
            noinline afterRelease: (() -> Unit)? = null,
            knownFreeThreaded: Boolean = false,
            marshalingType: WinRTObjectReferenceMarshalingType = WinRTObjectReferenceMarshalingType.Unknown,
        ): RawComObjectReferenceSupport {
            if (nativeObjectLifetime == null && afterRelease == null) {
                if (PlatformAbi.isNull(managedCcwReleaseIdentity)) {
                    return RawComObjectReferenceSupport(
                        pointer, interfaceIdLowBits, interfaceIdHighBits, knownInterfaceId, preventReleaseOnDispose,
                        isAggregated, trackContext, knownFreeThreaded, marshalingType,
                    )
                }
                // Only a known local interface of a host advertising IAgileObject
                // supplies a release identity and skips context capture here.
                if (!trackContext && !preventReleaseOnDispose && !isAggregated) {
                    return AgileLocal(pointer, interfaceIdLowBits, interfaceIdHighBits, knownInterfaceId, managedCcwReleaseIdentity)
                }
            }
            return WithReleaseState(
                pointer, interfaceIdLowBits, interfaceIdHighBits, knownInterfaceId, preventReleaseOnDispose,
                isAggregated, trackContext, knownFreeThreaded, marshalingType,
                managedCcwReleaseIdentity, nativeObjectLifetime, afterRelease,
            )
        }

        const val CALL_COUNT_MASK = 0x3fffffff
        const val FINALIZER_CLOSE = 0x40000000
    }

    fun throwIfDisposed() {
        if (isDisposed) {
            throwDisposedObjectReference()
        }
    }

    private fun addRefFromTrackerSource(addRefFromTrackerSourceCallback: (RawComPtr) -> Unit) {
        trackerRegistration?.let { addRefFromTrackerSourceCallback(it.pointer) }
    }

    private fun releaseFromTrackerSource(releaseFromTrackerSourceCallback: (RawComPtr) -> Unit) {
        trackerRegistration?.let { releaseFromTrackerSourceCallback(it.pointer) }
    }

    private fun releaseReferenceTracker(
        releaseFromTrackerSourceCallback: (RawComPtr) -> Unit,
        releaseTrackerPointer: (RawComPtr) -> Unit,
    ) {
        val registration = trackerRegistration ?: return
        if (registration.releaseSourceOnDispose) releaseFromTrackerSourceCallback(registration.pointer)
        if (registration.ownsPointer) releaseTrackerPointer(registration.pointer)
        trackerRegistration = null
    }

}

// Both addresses are leased in the calling apartment. Like C++/WinRT's
// IUnknown::operator==, only distinct interface addresses need canonicalization.
internal fun sameComIdentity(left: RawComPtr, right: RawComPtr): Boolean {
    if (PlatformAbi.samePointer(left, right)) return true
    val leftIdentity = tryQueryIUnknown(left)
    if (PlatformAbi.isNull(leftIdentity)) return false
    try {
        val rightIdentity = tryQueryIUnknown(right)
        if (PlatformAbi.isNull(rightIdentity)) return false
        try {
            return PlatformAbi.samePointer(leftIdentity, rightIdentity)
        } finally {
            WinRTPlatformApi.releaseRaw(rightIdentity.asRawAddress())
        }
    } finally {
        WinRTPlatformApi.releaseRaw(leftIdentity.asRawAddress())
    }
}

private fun tryQueryIUnknown(target: RawComPtr): RawComPtr =
    withQueryInterfaceResult(target.asRawAddress(), IID.IUnknown) { hResult, pointer ->
        val unknownPointer = pointer.asRawComPtr()
        if (hResult == KnownHResults.E_NOINTERFACE.value || PlatformAbi.isNull(unknownPointer)) {
            return@withQueryInterfaceResult PlatformAbi.nullComPtr
        }
        WinRTPlatformApi.checkSucceededRaw(hResult)
        unknownPointer
    }

// Keep exception allocation outside inline ABI callers, as with CsWinRT's
// ObjectDisposedException.ThrowIf, while preserving the checked lease contract.
@PublishedApi
internal fun throwDisposedObjectReference(): Nothing =
    throw WinRTObjectDisposedException("Object reference is disposed.")

@PublishedApi
internal fun throwComCallLeaseOverflow(): Nothing =
    error("COM call lease count overflowed.")
