package io.github.composefluent.winrt.runtime

internal enum class ComOwnershipMode {
    Owned,
    Borrowed,
}

/** The first close owns the return, even if a lease, tracker walk or STA delays execution. */
internal enum class ComReleaseOrigin {
    Explicit,
    Finalizer,
}

/** Releases an owned ABI reference in the caller's COM context. A null pointer represents an empty field. */
@InternalWinRTApi
fun disposeComAbi(pointer: RawAddress) {
    if (!PlatformAbi.isNull(pointer)) {
        WinRTPlatformApi.releaseRaw(pointer)
    }
}

@PublishedApi
internal sealed class ComPtr private constructor(
    referenceTrackerPointer: RawComPtr,
    initialSupport: RawComObjectReferenceSupport?,
    registration: Any? = null,
) : ComPtrRegistrationOwner(initialSupport, registration), WinRTObjectReferenceOwner, AutoCloseable {
    init {
        if (!PlatformAbi.isNull(referenceTrackerPointer)) {
            attachTracker(referenceTrackerPointer, TrackerObjectReference.Inherit)
        }
    }

    @kotlin.concurrent.Volatile
    @PublishedApi internal var preferHasKey = false

    private fun attachTracker(tracker: RawComPtr, objectReference: TrackerObjectReference) {
        support.attachReferenceTracker(
            trackerPointer = tracker,
            trackerSource = getOrCreateTrackerSourceReference(),
            objectReference = objectReference,
            retainTrackerPointer = ::invokeIUnknownAddRefOnPointer,
            addRefFromTrackerSourceCallback = ::invokeReferenceTrackerAddRefOnPointer,
        )
    }

    // A typed reference shares its generated Guid. Closed callback inputs keep
    // the two ABI words directly until a caller actually asks for a Guid.
    abstract val interfaceId: Guid

    @PublishedApi
    internal val support: RawComObjectReferenceSupport
        get() = eagerSupport ?: (this as AgilePointerOwner).establishCallSupport()

    // A transferred agile result owns its original interface pointer for every call.
    // Promotion moves its leases and may attach apartment-specific tracker cleanup.
    // Its call address, ownership and aggregation flags are fixed at construction.
    @PublishedApi
    internal abstract class AgilePointerOwner(
        final override val interfaceId: Guid,
        @PublishedApi internal val ownedPointer: RawComPtr,
        registration: Any,
    ) : ComPtr(PlatformAbi.nullComPtr, null, registration) {
        @PublishedApi internal abstract fun beginPointerCall()
        @PublishedApi internal abstract fun endPointerCall()
        internal abstract fun establishCallSupport(): RawComObjectReferenceSupport
    }

    // Only called when eagerSupport is null. The counter lives on the registration,
    // so the uncontended path needs no owner downcast. Nested calls, promotion and
    // close use the full lease protocol on the agile owner.
    @PublishedApi internal fun beginCompactCall() {
        if (!changeCompactLeases(0, 1)) (this as AgilePointerOwner).beginPointerCall()
    }

    @PublishedApi internal fun endCompactCall() {
        if (!changeCompactLeases(1, 0)) (this as AgilePointerOwner).endPointerCall()
    }

    private class Typed(
        override val interfaceId: Guid,
        tracker: RawComPtr,
        support: RawComObjectReferenceSupport,
    ) : ComPtr(tracker, support)

    private class AbiWords(
        private val low: Long,
        private val high: Long,
        tracker: RawComPtr,
        support: RawComObjectReferenceSupport,
    ) : ComPtr(tracker, support) {
        override val interfaceId: Guid get() = Guid.fromAbiWords(low, high)
    }

    /** Checks lifetime and resolves a borrowed interface address in the current COM context. */
    @Suppress("NOTHING_TO_INLINE")
    @PublishedApi
    internal inline fun resolvePointer(): RawComPtr {
        // A foreign proxy may be published while resolving this borrowed address. Keep the
        // context alive through publication, just as for a call through the interface.
        val state = eagerSupport
        if (state == null) {
            val owner = this as AgilePointerOwner
            if (owner.ownerIsDisposed) throwDisposedObjectReference()
            return owner.ownedPointer
        }
        if (state.objectContext != null) return resolveContextPointer()
        if (state.isDisposed) throwDisposedObjectReference()
        return state.pointer
    }

    @PublishedApi
    internal fun resolveContextPointer(): RawComPtr = withCallPointer { it }

    val isDisposed: Boolean get() = ownerIsDisposed

    @PublishedApi
    @Suppress("NOTHING_TO_INLINE")
    internal inline fun pointerForActiveCall(): RawComPtr {
        val state = eagerSupport
        return if (state != null) state.pointerForCurrentContext() else (this as AgilePointerOwner).ownedPointer
    }

    internal inline fun <T> withCallPointer(block: (RawComPtr) -> T): T =
        withReservedCallPointer(block)

    // Also used from inlined Native callers. Keep withCallPointer's existing JVM name.
    @PublishedApi
    internal inline fun <T> withReservedCallPointer(block: (RawComPtr) -> T): T {
        val state = eagerSupport
        try {
            if (state != null) state.beginCall() else beginCompactCall()
            try {
                return block(pointerForActiveCall())
            } finally {
                if (state != null) state.endCall() else endCompactCall()
            }
        } finally {
            winRTKeepAlive(this)
        }
    }

    // The compact owner is agile and untracked. Tracker attachment publishes
    // full support before installing tracker obligations on this pointer.
    internal val canUseScopedQueryInterfaceLease: Boolean
        get() {
            val state = installedSupport ?: return true
            return state.canUseScopedQueryInterfaceLease
        }

    internal val isCallableInCurrentContext: Boolean
        get() {
            val state = eagerSupport ?: return true
            return state.isCallableInCurrentContext
        }

    val hasReferenceTracker: Boolean
        get() {
            val state = installedSupport ?: return false
            return state.hasReferenceTracker
        }

    val isAggregated: Boolean
        get() {
            val state = eagerSupport ?: return false
            return state.isAggregated
        }

    internal val referenceTrackerHandle: RawComPtr
        get() {
            val state = installedSupport
            return if (state != null) state.referenceTrackerHandle else PlatformAbi.nullComPtr
        }

    @PublishedApi
    internal val preventReleaseOnDispose: Boolean
        inline get() {
            val state = eagerSupport ?: return false
            return state.preventReleaseOnDispose
        }

    internal val canFinalizeOwnedPointer: Boolean
        get() {
            val state = installedSupport ?: return true
            return state.canFinalizeOwnedPointer
        }

    internal val callsAreFreeThreaded: Boolean
        get() {
            val state = installedSupport ?: return true
            return state.callsAreFreeThreaded
        }

    fun acquireOwnedPointer(): RawComPtr = withCallPointer { pointer ->
        WinRTPlatformApi.addRefRaw(pointer.asRawAddress())
        pointer
    }

    /** Mirrors CsWinRT's IObjectReference.AsKnownPtr ownership transfer. */
    internal fun attachKnownPointer(
        pointer: RawComPtr,
        interfaceId: Guid = IID.IUnknown,
    ): ComPtr = withCallPointer { activePointer ->
        attachKnownPointerForActiveCall(pointer, activePointer, interfaceId)
    }

    /** Caller holds one uninterrupted lease from pointer acquisition through ownership transfer. */
    internal fun attachKnownPointerForActiveCall(
        pointer: RawComPtr,
        activePointer: RawComPtr,
        interfaceId: Guid = IID.IUnknown,
    ): ComPtr {
        require(!PlatformAbi.isNull(pointer)) {
            "Known COM object reference cannot wrap a null pointer."
        }

        // Aggregated aliases borrow the inner through its shared native lifetime.
        // Retaining the delegating pointer here would root the outer indefinitely.
        val borrowed = isAggregated
        if (!borrowed) WinRTPlatformApi.addRefRaw(activePointer.asRawAddress())
        return consumeDerivedInterface(pointer, interfaceId, referenceTrackerHandle, borrowed)
    }

    fun tryQueryInterface(requestedInterfaceId: Guid): ComPtr? =
        try {
            support.tryQueryInterface(requestedInterfaceId, ::consumeDerivedInterface)
        } finally {
            winRTKeepAlive(this)
        }

    internal fun queryInterfaceReference(iid: Guid): IUnknownReference =
        try {
            val state = support
            state.queryInterface(iid) { pointer, id, tracker, aggregated ->
                // Decide under the QI lease, after any reentrant tracker attachment.
                if (!aggregated && PlatformAbi.isNull(tracker) && state.canFinalizeOwnedPointer &&
                    state.nativeObjectLifetime == null
                ) IUnknownReference(id, pointer)
                else IUnknownReference(consumeDerivedInterface(pointer, id, tracker, aggregated))
            }.getOrThrow()
        } finally {
            winRTKeepAlive(this)
        }

    fun queryInterface(requestedInterfaceId: Guid): Result<ComPtr> =
        try {
            support.queryInterface(requestedInterfaceId, ::consumeDerivedInterface)
        } finally {
            winRTKeepAlive(this)
        }

    /**
     * Scoped counterpart of CsWinRT IObjectReference.AsValue(Guid)/ObjectReferenceValue.Dispose.
     * The pointer is valid only during [block], in the caller's current COM context. Keep the
     * parent (and its tracker registration) alive instead of registering a temporary RCW.
     * Like EventSourceCache.Create's TryAs in CsWinRT, a failed optional QI returns null;
     * exceptions from the caller's block still propagate after releasing the reference.
     */
    internal inline fun <T> tryWithQueryInterfacePointer(interfaceId: Guid, block: (RawComPtr) -> T): T? =
        withCallPointer { active -> tryWithQueryInterfacePointer(active, interfaceId, block) }

    internal inline fun <T> tryWithQueryInterfacePointer(
        activePointer: RawComPtr, interfaceId: Guid, block: (RawComPtr) -> T,
    ): T? =
        tryWithLeasedQueryInterface(activePointer, interfaceId, { isAggregated }, { referenceTrackerHandle }, block)

    /**
     * CsWinRT CreateMarshaler2/AsValue(Guid) for an explicitly free-threaded, untracked parent.
     * Keep a single GC registration for public marshalers that are abandoned without close.
     * Non-agile, tracked, aggregated, or context-unclassified references keep their ComPtr path.
     */
    internal fun tryAcquireScopedQueryInterfaceLease(interfaceId: Guid): AbiReferenceLease<AutoCloseable>? {
        if (eagerSupport != null) return acquireExternalScopedLease(interfaceId)
        try {
            beginCompactCall()
            try {
                return acquireActiveScopedLease(pointerForActiveCall(), interfaceId)
            } finally {
                endCompactCall()
            }
        } finally {
            winRTKeepAlive(this)
        }
    }

    @RetainNativeEntry @NoNativeInline
    private fun acquireExternalScopedLease(interfaceId: Guid): AbiReferenceLease<AutoCloseable>? =
        withCallPointer { acquireActiveScopedLease(it, interfaceId) }

    private fun acquireActiveScopedLease(activePointer: RawComPtr, interfaceId: Guid): AbiReferenceLease<AutoCloseable>? {
        if (!canUseScopedQueryInterfaceLease) return null
        val scopedPointer = queryScopedInterfaceAbi(activePointer, interfaceId)
        var cleanup: ScopedComReferenceCleanup? = null
        var transferred = false
        try {
            val releaseState = ScopedComReferenceCleanup(scopedPointer)
            cleanup = releaseState
            var registration: AutoCloseable? = null
            val lease = AbiReferenceLeaseSupport.create<AutoCloseable>(
                abi = scopedPointer,
                cleanup = {
                    try {
                        registration?.close() ?: releaseState.close()
                    } finally {
                        winRTKeepAlive(this)
                    }
                },
            )
            // The Cleaner action owns only releaseState, never its lease target/registration.
            registration = scopedReferenceFinalizationHook.create(releaseState::close)
            transferred = true
            return lease
        } finally {
            if (!transferred) {
                cleanup?.close() ?: WinRTPlatformApi.releaseRaw(scopedPointer)
            }
        }
    }

    /** Caller-scoped QI ownership, matching WindowsRuntimeObjectReferenceValue.Dispose. */
    internal fun tryAcquireScopedQueryInterfaceAbi(interfaceId: Guid): RawAddress =
        withCallPointer { activePointer ->
            if (canUseScopedQueryInterfaceLease) {
                queryScopedInterfaceAbi(activePointer, interfaceId)
            } else {
                PlatformAbi.nullPointer
            }
        }

    private fun queryScopedInterfaceAbi(activePointer: RawComPtr, interfaceId: Guid): RawAddress =
        tryQueryOwnedInterface(activePointer.asRawAddress(), interfaceId).also {
            if (PlatformAbi.isNull(it)) throwNoInterface(interfaceId)
        }

    // A successful optional query transfers one tracker reference. Only this
    // branch needs the full owner and a source for the reference graph.
    internal fun consumeActivationTracker(tracker: RawAddress) {
        try {
            attachTracker(tracker.asRawComPtr(), TrackerObjectReference.Register)
        } finally {
            WinRTPlatformApi.releaseRaw(tracker)
        }
    }

    fun tryInitializeReferenceTracker(addRefFromTrackerSource: Boolean = true): Boolean =
        try {
            // CsWinRT ComWrappersHelper.Init creates tracker state only after the tracker QI
            // succeeds. Passing this owner temporarily preserves its Kotlin graph source.
            support.tryInitializeReferenceTracker(
                trackerSourceOwner = this,
                addRefFromTrackerSource = addRefFromTrackerSource,
                retainTrackerPointer = ::invokeIUnknownAddRefOnPointer,
                addRefFromTrackerSourceCallback = ::invokeReferenceTrackerAddRefOnPointer,
            )
        } finally {
            winRTKeepAlive(this)
        }

    fun sameIdentity(other: ComPtr): Boolean =
        withCallPointer { left -> other.withCallPointer { right -> sameComIdentity(left, right) } }

    fun invokeGeneric(
        slot: Int,
        signature: ComMethodSignature,
        args: LongArray,
    ): Int {
        return this.withCallPointer { activePointer -> ComVtableInvoker.invokeGeneric(activePointer, slot, signature, args) }
    }

    @Suppress("NOTHING_TO_INLINE")
    inline fun throwIfDisposed() {
        if (isDisposed) {
            throwDisposedObjectReference()
        }
    }

    override fun close() {
        bumpRcwInvalidationEpoch()
        closeRegistration(support)
    }

    // QI and fast ABI transfer the same obligation. Install the cleanup owner before
    // reporting either reference to XAML. A failed reconnect can then close the owner
    // once, even when the platform already registered a cleaner for the new wrapper.
    internal fun consumeDerivedInterface(
        pointer: RawComPtr,
        interfaceId: Guid,
        tracker: RawComPtr,
        aggregated: Boolean,
    ): ComPtr = withNewSupport(
        raw = pointer,
        interfaceIdLowBits = interfaceId.abiLowBits,
        interfaceIdHighBits = interfaceId.abiHighBits,
        knownInterfaceId = interfaceId,
        ownershipMode = if (aggregated) ComOwnershipMode.Borrowed else ComOwnershipMode.Owned,
        isAggregated = aggregated,
        trackContext = true,
        managedCcwReleaseIdentity = RawAddress.Null,
        nativeObjectLifetime = installedSupport?.nativeObjectLifetime,
        consumeOnFailure = true,
        knownFreeThreaded = callsAreFreeThreaded,
    ) { support ->
        val result: ComPtr = Typed(interfaceId, PlatformAbi.nullComPtr, support)
        if (!PlatformAbi.isNull(tracker)) result.attachTracker(tracker, TrackerObjectReference.Register)
        result
    }

    companion object {
        // FinalizationHook owns a JVM Cleaner; share it across all scoped ABI leases.
        private val scopedReferenceFinalizationHook = FinalizationHook()

        fun create(
            raw: RawComPtr,
            interfaceId: Guid,
            ownershipMode: ComOwnershipMode = ComOwnershipMode.Owned,
            referenceTrackerPointer: RawComPtr = PlatformAbi.nullComPtr,
            isAggregated: Boolean = false,
            trackContext: Boolean = true,
            managedCcwReleaseIdentity: RawAddress = RawAddress.Null,
            nativeObjectLifetime: WinRTNativeObjectLifetime? = null,
            knownFreeThreaded: Boolean = false,
        ): ComPtr = withNewSupport(
            raw = raw,
            interfaceIdLowBits = interfaceId.abiLowBits,
            interfaceIdHighBits = interfaceId.abiHighBits,
            knownInterfaceId = interfaceId,
            ownershipMode = ownershipMode,
            isAggregated = isAggregated,
            trackContext = trackContext,
            managedCcwReleaseIdentity = managedCcwReleaseIdentity,
            nativeObjectLifetime = nativeObjectLifetime,
            knownFreeThreaded = knownFreeThreaded,
        ) { support -> Typed(interfaceId, referenceTrackerPointer, support) }

        internal fun create(
            raw: RawComPtr,
            interfaceIdLowBits: Long,
            interfaceIdHighBits: Long,
            ownershipMode: ComOwnershipMode = ComOwnershipMode.Owned,
            referenceTrackerPointer: RawComPtr = PlatformAbi.nullComPtr,
            isAggregated: Boolean = false,
            trackContext: Boolean = true,
            managedCcwReleaseIdentity: RawAddress = RawAddress.Null,
            nativeObjectLifetime: WinRTNativeObjectLifetime? = null,
        ): ComPtr = withNewSupport(
            raw = raw,
            interfaceIdLowBits = interfaceIdLowBits,
            interfaceIdHighBits = interfaceIdHighBits,
            knownInterfaceId = null,
            ownershipMode = ownershipMode,
            isAggregated = isAggregated,
            trackContext = trackContext,
            managedCcwReleaseIdentity = managedCcwReleaseIdentity,
            nativeObjectLifetime = nativeObjectLifetime,
        ) { support -> AbiWords(interfaceIdLowBits, interfaceIdHighBits, referenceTrackerPointer, support) }

        /**
         * Consumes one owned ABI reference on success or construction failure.
         * Unlike create(), callers must not release the input again after an exception.
         * This is the runtime's explicit counterpart of CsWinRT Attach plus caller cleanup.
         */
        @PublishedApi
        internal fun createForOwnedAbi(
            raw: RawComPtr,
            interfaceId: Guid,
            marshalingType: WinRTObjectReferenceMarshalingType = WinRTObjectReferenceMarshalingType.Unknown,
        ): ComPtr = createForOwnedAbi(raw, interfaceId, true, RawAddress.Null, marshalingType)

        internal fun createForOwnedAbi(
            raw: RawComPtr,
            interfaceId: Guid,
            trackContext: Boolean,
            managedCcwReleaseIdentity: RawAddress,
            marshalingType: WinRTObjectReferenceMarshalingType = WinRTObjectReferenceMarshalingType.Unknown,
        ): ComPtr = withNewSupport(
            raw = raw,
            interfaceIdLowBits = interfaceId.abiLowBits,
            interfaceIdHighBits = interfaceId.abiHighBits,
            knownInterfaceId = interfaceId,
            ownershipMode = ComOwnershipMode.Owned,
            isAggregated = false,
            trackContext = trackContext,
            managedCcwReleaseIdentity = managedCcwReleaseIdentity,
            nativeObjectLifetime = null,
            consumeOnFailure = true,
            marshalingType = marshalingType,
        ) { support -> Typed(interfaceId, PlatformAbi.nullComPtr, support) }

        private inline fun withNewSupport(
            raw: RawComPtr,
            interfaceIdLowBits: Long,
            interfaceIdHighBits: Long,
            knownInterfaceId: Guid?,
            ownershipMode: ComOwnershipMode,
            isAggregated: Boolean,
            trackContext: Boolean,
            managedCcwReleaseIdentity: RawAddress,
            nativeObjectLifetime: WinRTNativeObjectLifetime?,
            consumeOnFailure: Boolean = false,
            knownFreeThreaded: Boolean = false,
            marshalingType: WinRTObjectReferenceMarshalingType = WinRTObjectReferenceMarshalingType.Unknown,
            wrap: (RawComObjectReferenceSupport) -> ComPtr,
        ): ComPtr {
            require(!PlatformAbi.isNull(raw)) {
                "COM object reference cannot wrap a null pointer."
            }
            var createdSupport: RawComObjectReferenceSupport? = null
            try {
                val support = RawComObjectReferenceSupport.create(
                    pointer = raw,
                    interfaceIdLowBits = interfaceIdLowBits,
                    interfaceIdHighBits = interfaceIdHighBits,
                    knownInterfaceId = knownInterfaceId,
                    preventReleaseOnDispose = ownershipMode == ComOwnershipMode.Borrowed,
                    isAggregated = isAggregated,
                    trackContext = trackContext,
                    managedCcwReleaseIdentity = managedCcwReleaseIdentity,
                    nativeObjectLifetime = nativeObjectLifetime,
                    knownFreeThreaded = knownFreeThreaded,
                    marshalingType = marshalingType,
                )
                createdSupport = support
                return wrap(support)
            } catch (error: Throwable) {
                if (consumeOnFailure || nativeObjectLifetime != null) {
                    try {
                        val support = createdSupport
                        if (support == null) {
                            // Construction has not published a support/cleaner owner yet.
                            if (consumeOnFailure && ownershipMode == ComOwnershipMode.Owned) {
                                WinRTPlatformApi.releaseRaw(raw.asRawAddress())
                            }
                        } else {
                            // The constructor may already have registered its cleaner. Both
                            // paths share support's dispose-once guard, so do not raw-Release.
                            closeComPtrSupport(support)
                        }
                    } catch (cleanupError: Throwable) {
                        error.addSuppressed(cleanupError)
                    }
                }
                throw error
            }
        }
    }
}

internal object ComPtrTrackerSourceInitialization {
    val lock = PlatformLock()
}

/** Cleaner state holds only its owned ABI pointer, never the parent RCW or a managed source. */
@OptIn(kotlin.concurrent.atomics.ExperimentalAtomicApi::class)
private class ScopedComReferenceCleanup(
    private val pointer: RawAddress,
) : AutoCloseable, FinalizerRelease {
    private val closed = kotlin.concurrent.atomics.AtomicInt(0)

    override fun close() {
        // Also guards a register() failure after a Cleaner was already created.
        if (!closed.compareAndSet(0, 1)) return
        // The owned QI +1 alone keeps the native object alive until this release runs.
        if (!ReferenceTrackerManager.deferFinalizerRelease(this)) releaseAfterBarrier()
    }

    override fun releaseAfterBarrier() {
        WinRTPlatformApi.releaseRaw(pointer)
    }
}

internal fun closeComPtrSupport(support: RawComObjectReferenceSupport) {
    support.close()
}

internal fun closeComPtrSupportFromFinalizer(support: RawComObjectReferenceSupport) {
    if (ReferenceTrackerManager.deferFinalizerRelease(support)) return
    // A context-bound support already posts its release to the owner. Holding it
    // for the last global GC waiter could strand it past a different STA's exit.
    if (support.objectContext == null && WaitedFinalizerReleases.defer(support)) return
    support.close(ComReleaseOrigin.Finalizer)
}

private fun invokeIUnknownAddRefOnPointer(targetPointer: RawComPtr): UInt =
    ComVtableInvoker.invoke(
        instance = targetPointer,
        slot = IUnknownVftblSlots.AddRef,
    ).toUInt()

internal fun retainBorrowedComPointer(targetPointer: RawComPtr): RawComPtr {
    invokeIUnknownAddRefOnPointer(targetPointer)
    return targetPointer
}

internal fun invokeIUnknownReleaseOnPointer(targetPointer: RawComPtr): UInt =
    ComVtableInvoker.invoke(
        instance = targetPointer,
        slot = IUnknownVftblSlots.Release,
    ).toUInt()

// The caller holds the parent lease. Read tracker state after QI, which can reenter.
internal inline fun <T> tryWithLeasedQueryInterface(
    activePointer: RawComPtr,
    interfaceId: Guid,
    isAggregated: () -> Boolean,
    referenceTrackerHandle: () -> RawComPtr,
    block: (RawComPtr) -> T,
): T? =
    withQueryInterfaceResult(activePointer.asRawAddress(), interfaceId) { hResult, pointer ->
        if (hResult != KnownHResults.S_OK.value || PlatformAbi.isNull(pointer)) return null
        // A distinct tear-off may disappear on Release. Only the parent's own
        // pointer is protected by its active call for the entire callback.
        val borrowed = isAggregated() && pointer == activePointer.asRawAddress()
        if (borrowed) WinRTPlatformApi.releaseRaw(pointer)
        val tracker = referenceTrackerHandle()
        var trackerSourceAdded = false
        try {
            if (!PlatformAbi.isNull(tracker)) {
                invokeReferenceTrackerAddRefOnPointer(tracker)
                trackerSourceAdded = true
            }
            block(pointer.asRawComPtr())
        } finally {
            try {
                if (trackerSourceAdded) invokeReferenceTrackerReleaseOnPointer(tracker)
            } finally {
                if (!borrowed) WinRTPlatformApi.releaseRaw(pointer)
            }
        }
    }

private fun invokeReferenceTrackerAddRefOnPointer(targetPointer: RawComPtr): UInt =
    ComVtableInvoker.invoke(
        instance = targetPointer,
        slot = ReferenceTrackerVftblSlots.AddRefFromTrackerSource,
    ).toUInt()

internal fun invokeReferenceTrackerReleaseOnPointer(targetPointer: RawComPtr): UInt =
    ComVtableInvoker.invoke(
        instance = targetPointer,
        slot = ReferenceTrackerVftblSlots.ReleaseFromTrackerSource,
    ).toUInt()
