package io.github.composefluent.winrt.runtime

import kotlinx.atomicfu.atomic
import windows.foundation.EventRegistrationToken

/**
 * Weak, best-effort process-shutdown cleanup for native event subscriptions.
 * A publisher in another apartment must stay on its owning thread: calling it
 * from a shutdown hook could wait for a thread that has stopped pumping.
 */
internal object EventSourceShutdownRegistry {
    private val lock = PlatformLock()
    private var first: Registration? = null
    private var last: Registration? = null
    private val shutdownHook = PlatformProcessHooks.registerShutdownHook(::closeAll)

    fun registerCallback(
        objectReference: ComObjectReference,
        state: EventSourceState<*>,
        token: EventRegistrationToken,
        removeHandler: (ComObjectReference, EventRegistrationToken) -> Unit,
    ): AutoCloseable {
        state.prepareCallbackRemoval(token, removeHandler)
        return register(objectReference, state.getWeakReferenceForCache())
    }

    // A state is published at most once. Its weak cache record is also
    // the shutdown revoker, so the registry need not allocate a second node.
    fun registerVtable(
        objectReference: Any,
        state: EventSourceState.CacheReference,
        removeHandlerSlot: Int,
    ): AutoCloseable {
        state.removeHandlerSlot = removeHandlerSlot
        return register(objectReference, state)
    }

    private fun register(objectReference: Any, registration: Registration): AutoCloseable {
        registration.initialize(objectReference)
        lock.withLock {
            registration.previous = last
            if (last == null) first = registration else last!!.nextRegistration = registration
            last = registration
            registration.linked = true
        }
        return registration
    }

    internal fun closeAllActiveRegistrations() = closeAll()

    internal fun closeAllForTests() = closeAllActiveRegistrations()

    internal fun clearForTests() = drain { it.retire() }

    private fun unregister(registration: Registration) {
        lock.withLock {
            if (registration.linked) {
                val previous = registration.previous
                val nextRegistration = registration.nextRegistration
                if (previous == null) first = nextRegistration else previous.nextRegistration = nextRegistration
                if (nextRegistration == null) last = previous else nextRegistration.previous = previous
                registration.previous = null
                registration.nextRegistration = null
                registration.linked = false
            }
        }
        registration.retire()
    }

    private fun closeAll() = drain { it.closeForShutdown() }

    private inline fun drain(action: (Registration) -> Unit) {
        var remaining = lock.withLock {
            val snapshot = first
            first = null
            last = null
            var current = snapshot
            while (current != null) {
                current.linked = false
                current.previous = null
                current = current.nextRegistration
            }
            snapshot
        }
        // The detached chain belongs to this drain. A concurrent close only
        // claims its node; reentrant registrations join the new live chain.
        // Preserve insertion order and never invoke COM/user code under lock.
        while (remaining != null) {
            val current = remaining
            remaining = current.nextRegistration
            current.nextRegistration = null
            action(current)
        }
    }

    internal abstract class Registration(state: EventSourceState<*>, initialPhase: Byte) : EventStateReference(state), AutoCloseable {
        protected abstract val cacheRecord: EventSourceState.CacheReference
        // Close publishes this before cache eviction. Admission reads it under a different lock.
        @kotlin.concurrent.Volatile
        var phase = initialPhase

        private val closed = atomic(0)
        // Keep a fallback during reentrant cache admission. Only a weak handle
        // may remain after publication, and agile cached publishers need none.
        @kotlin.concurrent.Volatile
        private var publishing: Any? = null
        private var publisher = ManagedWeakTarget.of<Any>(null)
        private lateinit var interfaceId: Guid
        private var objectPointerKey = 0L

        fun initialize(reference: Any) {
            check(!::interfaceId.isInitialized)
            objectPointerKey = PlatformAbi.pointerKey(EventPublisher(reference).pointer)
            interfaceId = EventPublisher(reference).interfaceId
            if (cacheRecord.removeHandlerSlot != 0 &&
                (reference is WinRTObjectBase<*> || (reference as ComObjectReference).isAgileEventPublisher)
            ) publishing = reference else publisher = ManagedWeakTarget.of(reference)
        }

        fun finishAdmission() {
            val owner = publishing ?: return
            try {
                if (cacheRecord.publisherIdentity == null) publisher = ManagedWeakTarget.of(owner)
            } finally {
                publishing = null
            }
        }

        private fun fallback(): Any? = when (val owner = publishing ?: publisher.get()) {
            is WinRTObjectBase<*> -> owner.takeUnless { it.isObjectDisposed }
            is ComObjectReference -> owner.takeUnless { it.isDisposed }
            else -> null
        }

        var previous: Registration? = null
        var nextRegistration: Registration? = null
        var linked = false

        final override fun close() = unregister(this)

        fun retire() {
            closed.compareAndSet(0, 1)
        }

        fun closeForShutdown() {
            if (!closed.compareAndSet(0, 1)) return
            runCatching {
                val state = cacheRecord
                val resolvedState = state.get() ?: return@runCatching
                if ((fallback() as? ComObjectReference)?.isCallableInCurrentContext == false) return@runCatching
                val pointer = EventSourceCache.resolveOwnedForShutdown(objectPointerKey, state, interfaceId) {
                    return@runCatching
                }
                if (!PlatformAbi.isNull(pointer) && state.removeHandlerSlot != 0) {
                    // Resolve gave this apartment an owned pointer to the requested
                    // interface. No wrapper or agility query is needed for one call.
                    removeAndClose(resolvedState, release = { disposeComAbi(pointer) }) {
                        StandardDelegates.removeEventHandlerAbi(
                            pointer.asRawComPtr(), state.removeHandlerSlot, resolvedState.abiToken,
                        )
                    }
                } else {
                    // Custom callbacks may keep the reference or inspect its context.
                    val resolved = if (PlatformAbi.isNull(pointer)) null else runCatching {
                        createReferenceForOwnedInterfaceResult(pointer, interfaceId) { IUnknownReference(it) }
                    }.getOrNull()
                    removeAndClose(resolvedState, release = { resolved?.close() }) {
                        val target = resolved ?: fallback()
                        if (target != null) remove(target, resolvedState)
                    }
                }
            }
        }

        private inline fun removeAndClose(state: EventSourceState<*>, release: () -> Unit, remove: () -> Unit) {
            var claimed = false
            try {
                try {
                    claimed = state.beginShutdownRemoval()
                    if (claimed) remove()
                } finally {
                    // A concurrent removal can win while Resolve is running.
                    release()
                }
            } finally {
                if (claimed) state.close()
            }
        }

        protected abstract fun remove(objectReference: Any, resolvedState: EventSourceState<*>)
    }
}
