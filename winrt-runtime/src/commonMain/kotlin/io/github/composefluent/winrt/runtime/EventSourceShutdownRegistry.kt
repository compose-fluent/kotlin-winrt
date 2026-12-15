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
        state: EventSourceState.CacheReference,
        token: EventRegistrationToken,
        removeHandler: (ComObjectReference, EventRegistrationToken) -> Unit,
    ): AutoCloseable = register(CallbackRegistration(objectReference, state, token, removeHandler))

    fun registerVtable(
        objectReference: ComObjectReference,
        state: EventSourceState.CacheReference,
        token: EventRegistrationToken,
        removeHandlerSlot: Int,
    ): AutoCloseable = register(VtableRegistration(objectReference, state, token, removeHandlerSlot))

    private fun register(registration: Registration): AutoCloseable {
        // C++/WinRT event_revoker keeps the weak publisher, method and token in
        // one owner. The Kotlin shutdown registry also links that same owner;
        // no numeric identity, dictionary entry or bound close callback is needed.
        lock.withLock {
            registration.previous = last
            if (last == null) first = registration else last!!.next = registration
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
                val next = registration.next
                if (previous == null) first = next else previous.next = next
                if (next == null) last = previous else next.previous = previous
                registration.previous = null
                registration.next = null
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
                current = current.next
            }
            snapshot
        }
        // The detached chain belongs to this drain. A concurrent close only
        // claims its node; reentrant registrations join the new live chain.
        // Preserve insertion order and never invoke COM/user code under lock.
        while (remaining != null) {
            val current = remaining
            remaining = current.next
            current.next = null
            action(current)
        }
    }

    private abstract class Registration(
        objectReference: ComObjectReference,
        private val state: EventSourceState.CacheReference,
        protected val token: EventRegistrationToken,
    ) : AutoCloseable {
        private val closed = atomic(0)
        // The registry only reads these weak targets. Native can use each target's
        // GC weak handle directly, just as the projected WeakReference does.
        private val publisher = ManagedWeakTarget.of(objectReference)
        private val objectPointerKey = PlatformAbi.pointerKey(objectReference.pointer)
        private val interfaceId = objectReference.interfaceId
        var previous: Registration? = null
        var next: Registration? = null
        var linked = false

        final override fun close() = unregister(this)

        fun retire() {
            closed.compareAndSet(0, 1)
        }

        fun closeForShutdown() {
            if (!closed.compareAndSet(0, 1)) return
            runCatching {
                val resolvedState = state.get() ?: return@runCatching
                if (publisher.get()?.takeUnless { it.isDisposed }?.isCallableInCurrentContext == false) return@runCatching
                val resolved = EventSourceCache.resolveForShutdown(objectPointerKey, state, interfaceId) {
                    return@runCatching
                }
                if (!resolvedState.beginShutdownRemoval()) {
                    resolved?.close()
                    return@runCatching
                }
                try {
                    if (resolved != null) {
                        resolved.use { remove(it) }
                    } else {
                        publisher.get()?.takeUnless { it.isDisposed }?.let { remove(it) }
                    }
                } finally {
                    resolvedState.close()
                }
            }
        }

        protected abstract fun remove(objectReference: ComObjectReference)
    }

    private class CallbackRegistration(
        objectReference: ComObjectReference,
        state: EventSourceState.CacheReference,
        token: EventRegistrationToken,
        removeHandler: (ComObjectReference, EventRegistrationToken) -> Unit,
    ) : Registration(objectReference, state, token) {
        private val removeHandler = ManagedWeakTarget.of(removeHandler)

        override fun remove(objectReference: ComObjectReference) {
            removeHandler.get()?.invoke(objectReference, token)
        }
    }

    private class VtableRegistration(
        objectReference: ComObjectReference,
        state: EventSourceState.CacheReference,
        token: EventRegistrationToken,
        private val removeHandlerSlot: Int,
    ) : Registration(objectReference, state, token) {
        override fun remove(objectReference: ComObjectReference) {
            StandardDelegates.removeEventHandler(objectReference, removeHandlerSlot, token)
        }
    }
}
