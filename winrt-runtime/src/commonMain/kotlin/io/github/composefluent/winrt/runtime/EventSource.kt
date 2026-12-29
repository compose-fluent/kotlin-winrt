@file:OptIn(io.github.composefluent.winrt.runtime.InternalWinRTApi::class)

package io.github.composefluent.winrt.runtime

import kotlin.jvm.JvmInline
import windows.foundation.EventRegistrationToken

/**
 * Common event-source owner corresponding to `.cswinrt/src/WinRT.Runtime/Interop/EventSource{TDelegate}.cs`.
 *
 * Kotlin keeps the same ownership split and cache/token behavior as `.cswinrt`, while the
 * CLR-specific function-pointer and multicast-delegate details are narrowed to explicit
 * Kotlin lambdas plus `WinRTDelegateHandle`.
 */
abstract class EventSource<T : Any> private constructor(
    internal val objectReference: ComObjectReference,
    internal val index: Int,
    internal val addHandler: ((ComObjectReference, ComObjectReference) -> EventRegistrationToken)?,
    internal val removeHandler: ((ComObjectReference, EventRegistrationToken) -> Unit)?,
) {
    internal val lock = EventLock()
    // Match CsWinRT's dormant EventSource shape: an unsubscribed source has no cache probe or
    // weak state yet. The first subscribe/unsubscribe lookup still consults the shared cache.
    internal var state: EventSourceState.CacheReference? = null

    protected constructor(
        objectReference: ComObjectReference,
        addHandler: (ComObjectReference, ComObjectReference) -> EventRegistrationToken,
        removeHandler: (ComObjectReference, EventRegistrationToken) -> Unit,
        index: Int = 0,
    ) : this(objectReference, index, addHandler, removeHandler)

    protected constructor(
        objectReference: ComObjectReference,
        vtableIndexForAddHandler: Int,
    ) : this(objectReference, vtableIndexForAddHandler, null, null)

    protected val nativeObjectReference: ComObjectReference
        get() = objectReference

    protected val eventIndex: Int
        get() = index

    protected abstract fun createMarshaler(handler: T): WinRTDelegateHandle

    // Static entries can use the callback itself as the COM target. Custom
    // marshalers continue to supply and own their handle.
    internal open fun createRegistrationHost(handler: T): WinRTInspectableComObject? = null
    internal open fun createCompactRegistration(handler: T): RawAddress = RawAddress.Null

    protected abstract fun createEventSourceState(): EventSourceState<T>

    fun subscribe(handler: T) {
        subscribe(handler, null)
    }

    internal fun subscribe(handler: T, issuer: EventSourceTokenIssuer?) =
        EventSubscription<T>(this).subscribe(handler, issuer)

    fun unsubscribe(handler: T) = EventSubscription<T>(this).unsubscribe(handler)

    internal fun unsubscribe(sequence: EventSourceTokenSequence, token: EventRegistrationToken) =
        EventSubscription<T>(this).unsubscribe(sequence, token)

    internal fun newState() = createEventSourceState()
    internal fun marshal(handler: T) = createMarshaler(handler)
}

// Both the public extensible source and a generated facade run this exact
// transaction. The view is erased and never retained by a callback or cache.
@JvmInline
@Suppress("UNCHECKED_CAST")
internal value class EventSubscription<T : Any>(private val source: Any) {
    private val custom get() = source as? EventSource<T>
    private val projected get() = source as WinRTEvent.Projected<T>
    private val objectReference get() = custom?.objectReference ?: projected.backend
    private val index get() = custom?.index ?: projected.index
    private val addHandler get() = custom?.addHandler
    private val removeHandler get() = custom?.removeHandler
    private var state: EventSourceState.CacheReference?
        get() = if (source is EventSource<*>) source.state else projected.state
        set(value) {
            if (source is EventSource<*>) source.state = value else projected.state = value
        }

    private inline fun <R> withLock(block: () -> R): R =
        if (source is EventSource<*>) source.lock.withLock(block) else withProjectedLock(projected, block)

    private fun createEventSourceState() = custom?.newState()
        ?: projected.binding.createEventSourceState(EventPublisher(objectReference).pointer.asRawAddress(), index)

    private fun createMarshaler(handler: T) = custom?.marshal(handler) ?: projected.binding.createMarshaler(handler)

    private fun createCompactRegistration(handler: T): RawAddress =
        if (source is EventSource<*>) (source as EventSource<T>).createCompactRegistration(handler)
        else projected.binding.createCompactRegistration(handler)

    private fun createRegistrationHost(handler: T): WinRTInspectableComObject? =
        if (source is EventSource<*>) (source as EventSource<T>).createRegistrationHost(handler)
        else projected.binding.createRegistrationHost(handler)

    internal fun subscribe(handler: T, issuer: EventSourceTokenIssuer?): EventSourceRegistration? =
        withLock { subscribeLocked(handler, issuer) }

    private fun subscribeLocked(handler: T, issuer: EventSourceTokenIssuer?): EventSourceRegistration? {
        // Allocate once under the source lock, before native add can reenter.
        // The state receives only the detached sequence, never the issuer.
        val sequence = issuer?.let { facade ->
            facade.sequence ?: EventSourceTokenSequence().also { facade.sequence = it }
        }
        var knownPublisher: EventSourceCache.CacheEntry? = null
        while (true) {
            val existing = getStateUnsafe { knownPublisher = it } ?: break
            if (!existing.hasComReferences()) {
                retireStaleState(existing)
                break
            }
            val registration = sequence?.let(::EventSourceRegistration)
            if (existing.addHandler(handler, registration)) return registration
            // Last removal won the state lock. Look up its replacement.
            knownPublisher = null
        }
        if (source is WinRTEvent.Projected<*>) source.binding.checkOpen()
        val state = createEventSourceState()
        val registration = if (state.hasHandlers()) sequence?.let(::EventSourceRegistration) else sequence?.firstRegistration()
        state.addHandler(handler, registration)
        val stateReference = state.getWeakReferenceForCache()
        try {
            val invoke = state.eventInvoke
            // A transferred callback alone can remove the cache entry on
            // final release without retaining another reference to the state.
            if (useCompactManagedCcwOwner && addHandler == null && state === invoke &&
                state is EventSourceState.Callback<*>
            ) {
                val pointer = createCompactRegistration(invoke)
                if (pointer != RawAddress.Null) {
                    try {
                        state.initializeCompactEvent(pointer)
                        registerPointer(state, pointer, knownPublisher)
                    } catch (error: Throwable) {
                        state.abortCompactPublication()
                        throw error
                    } finally {
                        disposeComAbi(pointer)
                    }
                    return registration
                }
            }

            subscribeNonCompact(state, stateReference, invoke, knownPublisher)
        } catch (error: Throwable) {
            failSubscription(state, stateReference, error)
        }
        return registration
    }

    @RetainNativeEntry @NoNativeInline
    private fun retireStaleState(existing: EventSourceState<T>) {
        if (!existing.retiring) existing.close()
    }

    @RetainNativeEntry @NoNativeInline
    private fun failSubscription(
        state: EventSourceState<T>, stateReference: EventSourceState.CacheReference, error: Throwable,
    ): Nothing {
        if (this.state === stateReference) this.state = null
        ComWrappersSupport.rethrowAfterProjectionCleanup(error) {
            state.use { it.eventInvokeHandle?.close() }
        }
    }

    @RetainNativeEntry @NoNativeInline
    private fun subscribeNonCompact(
        state: EventSourceState<T>, stateReference: EventSourceState.CacheReference,
        invoke: T, knownPublisher: EventSourceCache.CacheEntry?,
    ) {
        val host = if (addHandler == null) createRegistrationHost(invoke) else null
        if (host != null) {
            try {
                host.addCleanupAction(stateReference)
                val pointer = host.initialPrimaryReference()
                state.initializeReferenceTracking(pointer, host)
                registerPointer(state, pointer, knownPublisher)
            } finally {
                host.releaseKnownLocalReference()
            }
        } else {
            subscribeWithHandle(state, invoke)
            publishRegistration(state, knownPublisher)
        }
    }

    // Hold a local COM reference through publication. Add may release its
    // handler or reenter close before it returns the token.
    private fun registerPointer(state: EventSourceState<T>, pointer: RawAddress, publisher: EventSourceCache.CacheEntry?) {
        state.abiToken = StandardDelegates.addEventHandlerAbi(objectReference, index, pointer)
        publishRegistration(state, publisher)
    }

    @RetainNativeEntry @NoNativeInline
    private fun subscribeWithHandle(state: EventSourceState<T>, invoke: T) {
        val eventInvokeHandle = createMarshaler(invoke)
        state.eventInvokeHandle = eventInvokeHandle
        state.installDelegateCleanup(eventInvokeHandle)
        if (addHandler == null) {
            // CsWinRT 3.0 EventSource.Subscribe passes an ObjectReferenceValue
            // directly to the ABI. The owned temporary keeps the CCW alive
            // through registration without creating an RCW or Cleaner.
            val pointer = eventInvokeHandle.tryAcquireMarshalingReference()
            if (PlatformAbi.isNull(pointer)) {
                throw WinRTObjectDisposedException("Delegate handle is already closed.")
            }
            try {
                state.initializeReferenceTracking(pointer)
                state.abiToken = StandardDelegates.addEventHandlerAbi(objectReference, index, pointer)
            } finally {
                disposeComAbi(pointer)
                winRTKeepAlive(eventInvokeHandle)
            }
        } else {
            eventInvokeHandle.createReference().use { reference ->
                state.initializeReferenceTracking(reference.pointer.asRawAddress())
                state.token = checkNotNull(addHandler)(objectReference as ComObjectReference, reference)
            }
        }
    }

    private fun publishRegistration(
        state: EventSourceState<T>,
        knownPublisher: EventSourceCache.CacheEntry?,
    ) = ComWrappersSupport.withProjectionFailureCleanup(cleanup = {
        rollbackRegistration(state)
    }) {
        val stateReference = state.getWeakReferenceForCache()
        state.installShutdownRegistration(
            if (addHandler == null) {
                EventSourceShutdownRegistry.registerVtable(
                    objectReference = objectReference,
                    state = stateReference,
                    removeHandlerSlot = index + 1,
                )
            } else registerCallbackShutdown(state),
        )
        this.state = stateReference
        try {
            EventSourceCache.create(objectReference, index, stateReference, knownPublisher)
        } finally {
            stateReference.finishAdmission()
        }
        state.transferDelegateToNativeOwnership()
    }

    @RetainNativeEntry @NoNativeInline
    private fun rollbackRegistration(state: EventSourceState<T>) {
        // Even token zero needs removal unless shutdown or reentry already claimed it.
        if (state.beginShutdownRemoval()) removeNative(state)
    }

    @RetainNativeEntry @NoNativeInline
    private fun registerCallbackShutdown(state: EventSourceState<T>) =
        EventSourceShutdownRegistry.registerCallback(
            objectReference = objectReference as ComObjectReference,
            state = state,
            token = state.token,
            removeHandler = requireNotNull(removeHandler),
        )

    fun unsubscribe(handler: T) = unsubscribeIf { it.removeHandler(handler, retireLast = true) }

    internal fun unsubscribe(sequence: EventSourceTokenSequence, token: EventRegistrationToken) =
        unsubscribeIf { it.removeRegistration(sequence, token) }

    private inline fun unsubscribeIf(removeAndCheckEmpty: (EventSourceState<T>) -> Boolean) {
        withLock {
            val resolvedState = getStateUnsafe {} ?: return@withLock
            if (!removeAndCheckEmpty(resolvedState)) {
                // getStateUnsafe already cached the state. Equality may have replaced it.
                return@withLock
            }
            unregisterNative(resolvedState)
        }
    }

    @RetainNativeEntry @NoNativeInline
    private fun removeNative(state: EventSourceState<T>) {
        if (addHandler == null) {
            StandardDelegates.removeEventHandlerAbi(objectReference, index + 1, state.abiToken)
        } else {
            requireNotNull(removeHandler)(objectReference as ComObjectReference, state.token)
        }
    }

    private fun unregisterNative(resolvedState: EventSourceState<T>) {
        try {
            removeNative(resolvedState)
        } catch (error: Throwable) {
            resolvedState.cancelRemoval()
            throw error
        }
        resolvedState.close()
        if (this.state === resolvedState.getWeakReferenceForCache()) this.state = null
    }

    private inline fun getStateUnsafe(rememberPublisher: (EventSourceCache.CacheEntry?) -> Unit): EventSourceState<T>? {
        val local = state?.get() as? EventSourceState<T>
        if (local != null && !local.retiring) return local
        rememberPublisher(refreshState())
        return (state?.get() as? EventSourceState<T>)?.takeUnless { it.retiring }
    }

    // Both subscription and removal refresh the facade on a local miss. Keep
    // the weak state and publisher hint from the same cache transaction.
    private fun refreshState(): EventSourceCache.CacheEntry? {
        var publisher: EventSourceCache.CacheEntry? = null
        state = EventSourceCache.getState(objectReference, index) { publisher = it }
        return publisher
    }
}

// Each source and each shared callback state needs its own recursive lock.
// Keep only the platform storage in these frequently allocated owners.
@JvmInline
internal value class EventLock(private val storage: EventLockStorage = createEventLock()) {
    inline fun <R> withLock(block: () -> R): R = withEventLock(storage, block)
}

internal expect class EventLockStorage
internal expect fun createEventLock(): EventLockStorage
internal expect inline fun <R> withStateLock(
    state: EventSourceState<*>, record: EventSourceState.CacheReference, block: () -> R,
): R
internal expect inline fun <R> withEventLock(lock: EventLockStorage, block: () -> R): R

internal expect inline fun <R> withProjectedLock(event: WinRTEvent.Projected<*>, block: () -> R): R
