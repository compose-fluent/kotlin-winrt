package io.github.composefluent.winrt.runtime

import kotlinx.atomicfu.atomic

@InternalWinRTApi
class WinRTDelegateHandle internal constructor(
    val descriptor: WinRTDelegateDescriptor,
    callback: ((List<Any?>) -> Any?)?,
    managedTarget: Any,
    abiEntryPoint: RawAddress? = null,
    rawWordCallback: ComRawWordCallback? = null,
    definitionTemplate: WinRTCcwDefinition? = null,
    initialNativeReference: Boolean = false,
    needsCleanupHost: Boolean = false,
) : AutoCloseable {
    // Native interface addresses are word-aligned. The low three bits hold the
    // ownership flags through publication, adoption and close. Compatibility
    // callbacks always use a full host and can reserve a distinct payload.
    private val lifecycle = atomic(
        (if (initialNativeReference) managedReferenceReleasedFlag or initialNativeReferencePendingFlag else 0L) or
            (if (callback != null) compatibilityCallbackPayload else 0L),
    )
    private var ownedTarget: Any? = managedTarget.takeUnless { initialNativeReference }
    // ComWrappers owns one host for the delegate. Keep its handle and callback
    // ownership here instead of allocating a second delegate COM wrapper.
    // Generated static entries recover their target from the CCW. A compatibility
    // callback normally is that same target, so its existing owner is sufficient.
    // Only a distinct callback or cache identity needs additional weak state.
    private val callbackOrCleanup = atomic<Any?>(callback?.takeUnless { it === managedTarget }?.let {
        CallbackState(it, initialNativeReference)
    })
    private val callbackState: CallbackState? get() = callbackOrCleanup.value as? CallbackState
    @kotlin.concurrent.Volatile
    private var storage = createStorage(
        managedTarget, callback, abiEntryPoint, rawWordCallback, definitionTemplate, initialNativeReference, needsCleanupHost,
    )

    internal val compactPrimary: Long get() = lifecycle.value and primaryMask

    internal fun installCompactPrimary(address: Long): Boolean {
        var state = lifecycle.value
        while (state and primaryMask == 0L) {
            if (lifecycle.compareAndSet(state, state or address)) return true
            state = lifecycle.value
        }
        return false
    }

    internal fun retireCompactPrimary(): Long {
        while (true) {
            val state = lifecycle.value
            if (lifecycle.compareAndSet(state, state or retiredCompactPrimary)) return state and primaryMask
        }
    }

    internal val observedCompactHost: WinRTInspectableComObject? get() = storage as? WinRTInspectableComObject
    internal fun retainObservedHost(host: WinRTInspectableComObject) { storage = host }

    // Only the winner of primary publication attaches a Cleaner. A closer may
    // release the baseline first. Its marker tells the publisher, which still
    // holds the Cleaner strongly, to cancel the action without touching the CCW.
    internal fun installCompactCleanup(cleanup: Any): Boolean {
        if (callbackOrCleanup.compareAndSet(null, cleanup)) return true
        val state = callbackOrCleanup.value
        return state is CallbackState && state.compactCleanup.compareAndSet(null, cleanup)
    }

    internal fun retireCompactCleanup(): Any? {
        while (true) {
            val state = callbackOrCleanup.value
            if (state is CallbackState) return state.compactCleanup.getAndSet(RetiredCompactCleanup)
            if (callbackOrCleanup.compareAndSet(state, RetiredCompactCleanup)) return state
        }
    }

    internal val host: WinRTInspectableComObject
        get() = hostOrNull() ?: throw WinRTObjectDisposedException("Delegate handle is already closed.")

    private fun hostOrNull(): WinRTInspectableComObject? {
        val current = storage
        return if (current is PreparedCompactDelegateLayout) current.hostOrNull(this, ownedTarget) else current.delegateHost
    }

    @Suppress("UNCHECKED_CAST")
    private fun callback(): (List<Any?>) -> Any? {
        val callbackState = callbackState
        callbackState?.ownedCallback?.let { return it }
        check(lifecycle.value and primaryMask == compatibilityCallbackPayload) {
            "Static delegate entry must invoke the compiler-generated ABI entry point."
        }
        return (if (callbackState == null || callbackState.callbackReference.handle == null) {
            (ownedTarget ?: host.managedValue) as? ((List<Any?>) -> Any?)
        } else callbackState.callbackReference.get()) ?: throw WinRTObjectDisposedException("Delegate target was collected.")
    }

    fun invokeForTesting(arguments: List<Any?>): Any? {
        check(lifecycle.value and closedFlag == 0L) { "Delegate handle is already closed." }
        require(arguments.size == descriptor.parameterKinds.size) {
            "Argument count ${arguments.size} must match delegate parameter count ${descriptor.parameterKinds.size}."
        }
        return callback()(arguments)
    }

    fun invokeAbiForTesting(arguments: List<Any?>): Any? {
        check(lifecycle.value and closedFlag == 0L) { "Delegate handle is already closed." }
        return callback()(
            WinRTDelegateAbiMarshaller.decodeArguments(
                descriptor = descriptor,
                abiArguments = arguments,
            ),
        )
    }

    fun createReference(): WinRTDelegateReference {
        return tryCreateReference()
            ?: throw WinRTObjectDisposedException("Delegate handle is already closed.")
    }

    internal fun tryCreateReference(): WinRTDelegateReference? {
        if (lifecycle.value and closedFlag != 0L) return null
        val current = storage
        if (current is PreparedCompactDelegateLayout) {
            val target = ownedTarget
            if (target != null) current.tryCreatePrimaryReference(this, target)?.let { return it }
        }
        // The delegate definition fixes the primary slot. Transfer that ownership
        // straight to the typed wrapper, including rollback if its construction fails.
        if (PlatformAbi.isNull(tryAcquireMarshalingReference())) return null
        return host.projectOwnedPrimary { WinRTDelegateReference(it, descriptor) }
    }

    internal fun tryCreateInterfaceReference(interfaceId: Guid): ComObjectReference? {
        val current = lifecycle.value
        if (current and closedFlag != 0L) return null
        val layout = storage
        val target = ownedTarget
        if (layout is PreparedCompactDelegateLayout && target != null) {
            layout.tryCreateInterfaceReference(this, target, interfaceId)?.let { return it }
        }
        val host = hostOrNull() ?: return null
        if (takeInitialNativeReference(current)) return host.createReferenceFromOwnedPrimary(interfaceId)
        return host.tryCreateReference(interfaceId, ownedTarget)
    }

    // Delegate factories fix the primary interface to the descriptor's IID.
    // Preserve that information across the handle instead of rediscovering it
    // in the general CCW interface map for each typed delegate argument.
    // CsWinRT's ObjectReferenceValue uses a zero pointer for an empty value.
    // Keep that carrier here too: nullable RawAddress boxes on Kotlin/Native.
    internal fun tryAcquireMarshalingReference(): RawAddress = acquireMarshalingReference(inspectable = false)

    internal fun tryAcquireInspectableMarshalingReference(): RawAddress = acquireMarshalingReference(inspectable = true)

    // A generated delegate's primary and inspectable slots share one COM count.
    // The ABI recipient can take it even before a Kotlin dispatch host exists.
    @Suppress("NOTHING_TO_INLINE")
    private inline fun acquireMarshalingReference(inspectable: Boolean): RawAddress {
        val current = lifecycle.value
        if (current and closedFlag != 0L) return RawAddress.Null
        val layout = storage
        val target = ownedTarget
        if (layout is PreparedCompactDelegateLayout && target != null) {
            val pointer = layout.tryAcquireMarshalingReference(this, target, inspectable)
            if (pointer != RawAddress.Null) return pointer
        }
        val host = hostOrNull() ?: return RawAddress.Null
        if (takeInitialNativeReference(current)) {
            return if (inspectable) host.initialInspectableReference() else host.initialPrimaryReference()
        }
        return if (inspectable) host.tryAcquireInspectableReference(ownedTarget) else host.tryAcquirePrimaryReference(ownedTarget)
    }

    internal fun releaseManagedReferenceForNativeOwnership() {
        if (!claim(managedReferenceReleasedFlag)) return
        val current = storage
        if (current is PreparedCompactDelegateLayout) {
            val target = ownedTarget
            try {
                current.transferBaseline(this, target)
            } finally {
                ownedTarget = null
                winRTKeepAlive(target)
            }
        } else releaseFullManagedReference()
    }

    private fun releaseFullManagedReference() {
        callbackState?.ownedCallback = null
        ownedTarget = null
        val full = host
        if (full.state.borrowReady) full.releaseInitialReference() else full.releaseManagedReference()
    }

    // The layout lock excludes acquisition and host adoption until the baseline is released.
    // A handoff that already claimed the baseline still needs its live address.
    private fun claimCompactBaselineForClose(): Long {
        while (true) {
            val state = lifecycle.value
            if (state and closedFlag != 0L) return retiredCompactPrimary
            val ownsBaseline = state and managedReferenceReleasedFlag == 0L
            val closed = if (ownsBaseline) closedCompactState else state or closedFlag
            if (lifecycle.compareAndSet(state, closed)) {
                return if (ownsBaseline) state and primaryMask else retiredCompactPrimary
            }
        }
    }

    internal inline fun closeCompactWhileLocked(release: (Long) -> Unit) {
        val address = claimCompactBaselineForClose()
        if (address == retiredCompactPrimary) return
        val target = ownedTarget
        try {
            if (address != 0L) release(address)
        } finally {
            ownedTarget = null
            winRTKeepAlive(target)
        }
    }

    internal fun addCleanupAction(action: (Any?) -> Unit) {
        host.addCleanupAction(action)
    }

    internal fun isCachedIn(generation: Any): Boolean = callbackState?.cacheGeneration === generation

    internal fun registerCacheCleanup(value: WinRTProjectedDelegate, generation: Any?) {
        // Generated adapters are the CCW target; only runtime adapters whose
        // callback is a distinct object need separate weak identity storage.
        if (ownedTarget === value || host.managedValue === value) {
            callbackState?.cachedIdentity = ManagedWeakTarget.of(null)
        } else {
            callbackStateForCache().cachedIdentity = ManagedWeakTarget.of(value)
        }
        // Generated adapters publish their host directly. Only a compatibility
        // handle in an adapter's own CCW slot needs this marker, initialized
        // before publishing that handle and never rewritten on final release.
        if (generation != null) callbackStateForCache().cacheGeneration = generation
        host.setCleanupState(this, cachedDelegateCleanup)
    }

    private fun callbackStateForCache(): CallbackState {
        while (true) {
            val current = callbackOrCleanup.value
            if (current is CallbackState) return current
            val state = CallbackState(null, true, current)
            if (callbackOrCleanup.compareAndSet(current, state)) return state
        }
    }

    private class CallbackState(
        callback: ((List<Any?>) -> Any?)?,
        initialNativeReference: Boolean,
        compactCleanup: Any? = null,
    ) {
        val compactCleanup = atomic(compactCleanup)
        var ownedCallback = callback.takeUnless { initialNativeReference }
        val callbackReference = ManagedWeakTarget.of(callback)
        var cachedIdentity = ManagedWeakTarget.of<WinRTProjectedDelegate>(null)
        var cacheGeneration: Any? = null
    }

    private fun takeInitialNativeReference(initialState: Long = lifecycle.value, allowClosed: Boolean = false): Boolean {
        var current = initialState
        while (true) {
            if (current and initialNativeReferencePendingFlag == 0L || !allowClosed && current and closedFlag != 0L) return false
            if (lifecycle.compareAndSet(current, current and initialNativeReferencePendingFlag.inv())) return true
            current = lifecycle.value
        }
    }

    private fun claim(flag: Long): Boolean {
        while (true) {
            val current = lifecycle.value
            if (current and flag != 0L) return false
            if (lifecycle.compareAndSet(current, current or flag)) return true
        }
    }

    private companion object {
        private object RetiredCompactCleanup
        const val closedFlag = 1L
        const val managedReferenceReleasedFlag = 2L
        const val initialNativeReferencePendingFlag = 4L
        const val closedCompactState = retiredCompactPrimary or closedFlag or managedReferenceReleasedFlag
        const val primaryMask = -8L
        const val compatibilityCallbackPayload = -16L

        // One type-level callback replaces a capturing closure for every handle.
        val cachedDelegateCleanup: (Any, Any?) -> Unit = { state, managedValue ->
            val handle = state as WinRTDelegateHandle
            handle.claim(closedFlag)
            val callbackState = handle.callbackState
            val value = callbackState?.let { it.cachedIdentity.get() } ?: managedValue as? WinRTProjectedDelegate
            callbackState?.cachedIdentity = ManagedWeakTarget.of(null)
            if (value != null) ProjectedDelegateCcwCache.remove(value, handle)
        }
    }

    override fun close() {
        if (useCompactManagedCcwOwner) {
            val layout = storage
            if (layout is PreparedCompactDelegateLayout) {
                val state = lifecycle.value
                if (state and closedFlag != 0L) return
                if (state == 0L && lifecycle.compareAndSet(0L, closedCompactState)) {
                    ownedTarget = null
                } else layout.close(this)
                return
            }
        }
        if (claim(closedFlag)) {
            if (takeInitialNativeReference(allowClosed = true)) host.releaseKnownLocalReference()
            if (claim(managedReferenceReleasedFlag)) releaseFullManagedReference()
        }
    }

    private fun invoke(rawArguments: List<Any?>): Int =
        WinRTDelegateInvocationSupport.invoke(descriptor, callback(), rawArguments)

    private fun createStorage(
        managedTarget: Any,
        callback: ((List<Any?>) -> Any?)?,
        abiEntryPoint: RawAddress?,
        rawWordCallback: ComRawWordCallback?,
        definitionTemplate: WinRTCcwDefinition?,
        initialNativeReference: Boolean,
        needsCleanupHost: Boolean,
    ): WinRTDelegateHandleStorage {
        // The final-release hook lives on the full host. An event source can select
        // it before publishing any interface address and keep its managed baseline
        // until native registration and cache publication have both finished.
        if (!needsCleanupHost && useCompactManagedCcwOwner && !initialNativeReference && definitionTemplate != null && callback == null) {
            preparedCompactDelegateLayout(definitionTemplate)?.let { return it }
        }
        val definition = definitionTemplate ?: InteropRuntimeHooks.augmentInspectableDefinition(
            definition = WinRTCcwDefinition(
                interfaceDefinitions = listOf(
                    WinRTInspectableInterfaceDefinition(
                        interfaceId = descriptor.interfaceId,
                        baseKind = WinRTComInterfaceBaseKind.IUnknown,
                        methods = listOf(
                            abiEntryPoint?.let { entryPoint ->
                                WinRTInspectableMethodDefinition(
                                    signature = descriptor.functionSignature,
                                    abiEntryPoint = entryPoint,
                                )
                            } ?: rawWordCallback?.let { rawCallback ->
                                WinRTInspectableMethodDefinition(
                                    signature = descriptor.functionSignature,
                                    handler = ::invoke,
                                    rawWordHandler = rawCallback,
                                )
                            } ?: WinRTInspectableMethodDefinition(descriptor.functionSignature, ::invoke),
                        ),
                    ),
                    createPropertyValueInterfaceDefinition(callback ?: managedTarget),
                    WinRTInspectableInterfaceDefinition(
                        interfaceId = descriptor.referenceInterfaceId,
                        methods = listOf(
                            WinRTInspectableMethodDefinition(
                                signature = ComMethodSignature.of(ComAbiValueKind.Pointer),
                            ) { args ->
                                val valueOut = args.singleOrNull() as? RawAddress
                                    ?: throw IllegalStateException("IReference<TDelegate>.get_Value requires one out-argument.")
                                val delegatePointer = host.tryAcquireReference(descriptor.interfaceId)
                                if (delegatePointer == RawAddress.Null) {
                                    throw WinRTObjectDisposedException("Delegate COM host is already closed.")
                                }
                                PlatformAbi.writePointer(valueOut, delegatePointer)
                                KnownHResults.S_OK.value
                            },
                        ),
                    ),
                    WinRTInspectableInterfaceDefinition(IID.IInspectable, emptyList()),
                ),
                defaultInterfaceId = descriptor.interfaceId,
            ),
        )
        return createPreparedDelegateCcwHost(descriptor, managedTarget, definition, initialNativeReference)
    }
}

// Outside the Windows user address space. OR preserves all three ownership flags.
internal const val retiredCompactPrimary = -8L
