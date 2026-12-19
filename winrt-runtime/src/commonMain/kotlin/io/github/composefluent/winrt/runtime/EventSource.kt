package io.github.composefluent.winrt.runtime

import windows.foundation.EventRegistrationToken

/**
 * Common event-source owner corresponding to `.cswinrt/src/WinRT.Runtime/Interop/EventSource{TDelegate}.cs`.
 *
 * Kotlin keeps the same ownership split and cache/token behavior as `.cswinrt`, while the
 * CLR-specific function-pointer and multicast-delegate details are narrowed to explicit
 * Kotlin lambdas plus `WinRTDelegateHandle`.
 */
abstract class EventSource<T : Any> private constructor(
    private val objectReference: ComObjectReference,
    private val addHandler: ((ComObjectReference, ComObjectReference) -> EventRegistrationToken)?,
    private val removeHandler: ((ComObjectReference, EventRegistrationToken) -> Unit)?,
    private val index: Int,
    private val shutdownRemoveHandlerSlot: Int?,
) {
    private val lock = PlatformLock()
    // Match CsWinRT's dormant EventSource shape: an unsubscribed source has no cache probe or
    // weak state yet. The first subscribe/unsubscribe lookup still consults the shared cache.
    private var state: EventSourceState.CacheReference? = null

    protected constructor(
        objectReference: ComObjectReference,
        addHandler: (ComObjectReference, ComObjectReference) -> EventRegistrationToken,
        removeHandler: (ComObjectReference, EventRegistrationToken) -> Unit,
        index: Int = 0,
    ) : this(
        objectReference = objectReference,
        addHandler = addHandler,
        removeHandler = removeHandler,
        index = index,
        shutdownRemoveHandlerSlot = null,
    )

    protected constructor(
        objectReference: ComObjectReference,
        vtableIndexForAddHandler: Int,
    ) : this(
        objectReference = objectReference,
        addHandler = null,
        removeHandler = null,
        index = vtableIndexForAddHandler,
        shutdownRemoveHandlerSlot = vtableIndexForAddHandler + 1,
    )

    protected val nativeObjectReference: ComObjectReference
        get() = objectReference

    protected val eventIndex: Int
        get() = index

    protected abstract fun createMarshaler(handler: T): WinRTDelegateHandle

    protected abstract fun createEventSourceState(): EventSourceState<T>

    fun subscribe(handler: T) = subscribe(handler, null)

    internal fun subscribe(handler: T, registration: EventSourceRegistration?) {
        lock.withLock {
            var knownPublisher: EventSourceCache.CacheEntry? = null
            while (true) {
                val existing = getStateUnsafe {
                    EventSourceCache.getState(objectReference, index) { knownPublisher = it }
                } ?: break
                if (!existing.hasComReferences()) {
                    if (!existing.retiring) existing.close()
                    break
                }
                if (existing.addHandler(handler, registration)) return@withLock
                // Last removal won the state lock. Look up its replacement.
                knownPublisher = null
            }
            val state = createEventSourceState()
            state.addHandler(handler, registration)
            val stateReference = state.getWeakReferenceForCache()
            val eventInvokeHandle = createMarshaler(state.eventInvoke)
            state.eventInvokeHandle = eventInvokeHandle
            state.installDelegateCleanup(eventInvokeHandle)
            try {
                if (shutdownRemoveHandlerSlot != null) {
                    // CsWinRT 3.0 EventSource.Subscribe passes an ObjectReferenceValue
                    // directly to the ABI. The owned temporary keeps the CCW alive
                    // through registration without creating an RCW or Cleaner.
                    val pointer = eventInvokeHandle.tryAcquireMarshalingReference()
                    if (PlatformAbi.isNull(pointer)) {
                        throw WinRTObjectDisposedException("Delegate handle is already closed.")
                    }
                    try {
                        state.initializeReferenceTracking(pointer)
                        state.token = StandardDelegates.addEventHandler(objectReference, index, pointer)
                    } finally {
                        disposeComAbi(pointer)
                        winRTKeepAlive(eventInvokeHandle)
                    }
                } else {
                    eventInvokeHandle.createReference().use { reference ->
                        state.initializeReferenceTracking(reference.pointer.asRawAddress())
                        state.token = requireNotNull(addHandler)(objectReference, reference)
                    }
                }
                state.installShutdownRegistration(
                    shutdownRemoveHandlerSlot?.let { removeHandlerSlot ->
                        EventSourceShutdownRegistry.registerVtable(
                            objectReference = objectReference,
                            state = stateReference,
                            token = state.token,
                            removeHandlerSlot = removeHandlerSlot,
                        )
                    } ?: EventSourceShutdownRegistry.registerCallback(
                        objectReference = objectReference,
                        state = stateReference,
                        token = state.token,
                        removeHandler = requireNotNull(removeHandler),
                    ),
                )
                this.state = stateReference
                EventSourceCache.create(objectReference, index, stateReference, knownPublisher)
                state.transferDelegateToNativeOwnership()
            } catch (error: Throwable) {
                eventInvokeHandle.close()
                state.close()
                if (this.state === stateReference) this.state = null
                throw error
            }
        }
    }

    fun unsubscribe(handler: T) = unsubscribeIf { it.removeHandler(handler, retireLast = true) }

    internal fun unsubscribe(sequence: EventSourceTokenSequence, token: EventRegistrationToken) =
        unsubscribeIf { it.removeRegistration(sequence, token) }

    private inline fun unsubscribeIf(removeAndCheckEmpty: (EventSourceState<T>) -> Boolean) {
        lock.withLock {
            val resolvedState = getStateUnsafe { EventSourceCache.getState(objectReference, index) } ?: return@withLock
            if (!removeAndCheckEmpty(resolvedState)) {
                // getStateUnsafe already cached the state. Equality may have replaced it.
                return@withLock
            }
            unregisterNative(resolvedState)
        }
    }

    private fun unregisterNative(resolvedState: EventSourceState<T>) {
        try {
            if (shutdownRemoveHandlerSlot != null) {
                StandardDelegates.removeEventHandler(objectReference, shutdownRemoveHandlerSlot, resolvedState.token)
            } else {
                requireNotNull(removeHandler)(objectReference, resolvedState.token)
            }
        } catch (error: Throwable) {
            resolvedState.cancelRemoval()
            throw error
        }
        resolvedState.close()
        if (this.state === resolvedState.getWeakReferenceForCache()) this.state = null
    }

    @Suppress("UNCHECKED_CAST")
    private inline fun getStateUnsafe(lookup: () -> EventSourceState.CacheReference?): EventSourceState<T>? {
        val local = state?.get() as? EventSourceState<T>
        if (local != null && !local.retiring) {
            return local
        }
        val cached = lookup()
        state = cached
        return (cached?.get() as? EventSourceState<T>)?.takeUnless { it.retiring }
    }
}
