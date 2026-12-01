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

    fun subscribe(handler: T) {
        lock.withLock {
            var knownPublisher: EventSourceCache.CacheEntry? = null
            var state = getStateUnsafe { knownPublisher = it }
            val shouldRegister = state == null || !state.hasComReferences()
            if (shouldRegister) {
                state?.close()
                state = createEventSourceState()
            }
            state.addHandler(handler)
            if (!shouldRegister) {
                this.state = state.getWeakReferenceForCache()
                return@withLock
            }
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
                this.state = null
                throw error
            }
        }
    }

    fun unsubscribe(handler: T) {
        lock.withLock {
            val resolvedState = getStateUnsafe() ?: return@withLock
            if (!resolvedState.removeHandler(handler) || resolvedState.hasHandlers()) {
                this.state = resolvedState.getWeakReferenceForCache()
                return@withLock
            }
            if (shutdownRemoveHandlerSlot != null) {
                StandardDelegates.removeEventHandler(objectReference, shutdownRemoveHandlerSlot, resolvedState.token)
            } else {
                requireNotNull(removeHandler)(objectReference, resolvedState.token)
            }
            resolvedState.clearShutdownRegistration()
            resolvedState.close()
            this.state = null
        }
    }

    @Suppress("UNCHECKED_CAST")
    private inline fun getStateUnsafe(rememberPublisher: (EventSourceCache.CacheEntry) -> Unit = {}): EventSourceState<T>? {
        val local = state?.get() as? EventSourceState<T>
        if (local != null) {
            return local
        }
        val cached = EventSourceCache.getState(objectReference, index, rememberPublisher)
        state = cached
        return cached?.get() as? EventSourceState<T>
    }
}
