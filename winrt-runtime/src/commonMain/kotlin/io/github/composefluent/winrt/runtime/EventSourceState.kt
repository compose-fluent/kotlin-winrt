package io.github.composefluent.winrt.runtime

import kotlinx.atomicfu.atomic
import windows.foundation.EventRegistrationToken

// A registration may outlive its facade. A new source can use the sequence
// itself as its first occurrence. It is always the tail, so a facade never
// retains registrations from a different facade or a previous subscription.
internal class EventSourceTokenSequence : EventSourceRegistration(null) {
    private val nextToken = atomic(Long.MIN_VALUE)
    private var claimed = false

    // Called under this facade's source lock, before a native add can reenter.
    fun firstRegistration(): EventSourceRegistration {
        if (claimed) return EventSourceRegistration(this)
        claimed = true
        return this
    }

    // Only token removal can prove the subscribing call has published this occurrence.
    // Run under the same source lock, after unlinking it, before native remove can reenter.
    fun recycleRegistration() {
        token = null
        claimed = false
    }

    fun reserve(): Long = nextToken.getAndIncrement()
}

internal open class EventSourceRegistration(private val owner: EventSourceTokenSequence?) {
    fun belongsTo(sequence: EventSourceTokenSequence): Boolean = this === sequence || owner === sequence

    // Subscribe may reenter. Assign the facade token only after native subscription succeeds.
    @kotlin.concurrent.Volatile
    var token: EventRegistrationToken? = null

    // Only the owning state's lock protects positions and links.
    var position = 0
    var next: EventSourceRegistration? = null
}

/**
 * Immutable handler state published at registration/removal time.
 *
 * The one-handler representation is deliberately separate from the ordered list used for
 * multicast dispatch. Generated and runtime-owned event invokes can therefore call the common
 * single-handler path without constructing an iterator on every callback.
 */
@PublishedApi
internal class EventSourceHandlerSnapshot<T : Any> private constructor(
    @PublishedApi internal val singleHandler: T?,
    private val elements: Array<Any?>?,
) : AbstractList<T>(), RandomAccess {
    // Older binaries use this constructor and read both accessors. The
    // multicast snapshot itself is the read-only list seen by those callers.
    @PublishedApi
    internal constructor(singleHandler: T? = null, manyHandlers: List<T>? = null) :
        this(singleHandler, manyHandlers?.toTypedArray<Any?>())

    // The previous all-default primary constructor also emitted a JVM no-arg access point.
    internal constructor() : this(singleHandler = null)

    @PublishedApi
    internal val manyHandlers: List<T>? get() = if (elements == null) null else this

    internal constructor(first: T, second: T) : this(null, arrayOf<Any?>(first, second))

    override val size: Int get() = elements?.size ?: if (singleHandler == null) 0 else 1

    @Suppress("UNCHECKED_CAST")
    override fun get(index: Int): T {
        if (elements != null) return elements[index] as T
        if (index == 0 && singleHandler != null) return singleHandler
        throw IndexOutOfBoundsException(index.toString())
    }

    fun append(handler: T): EventSourceHandlerSnapshot<T> {
        val items = elements ?: return EventSourceHandlerSnapshot(checkNotNull(singleHandler), handler)
        val next = items.copyOf(items.size + 1)
        next[items.size] = handler
        return EventSourceHandlerSnapshot(null, next)
    }

    fun without(index: Int): EventSourceHandlerSnapshot<T> {
        val items = checkNotNull(elements)
        val next = arrayOfNulls<Any>(items.size - 1)
        items.copyInto(next, endIndex = index)
        items.copyInto(next, destinationOffset = index, startIndex = index + 1)
        return EventSourceHandlerSnapshot(null, next)
    }
}

/**
 * Kotlin event-state owner corresponding to CsWinRT 3's InteropServices/Events/EventSourceState<T>.
 *
 * `.cswinrt` stores a combined CLR multicast delegate. Kotlin does not have a matching
 * `MulticastDelegate` abstraction, so this owner keeps an ordered immutable handler list
 * and lets subclasses expose an event-invoke delegate that iterates over snapshots.
 */
abstract class EventSourceState<T : Any> private constructor(
    thisPtr: RawAddress,
    index: Int,
    delegateOwnsCacheCleanup: Boolean,
) : AutoCloseable {
    protected constructor(thisPtr: RawAddress, index: Int) : this(thisPtr, index, false)

    /**
     * The exported delegate implements its own state and returns itself from [createEventInvoke].
     * Its final COM release owns cache removal, including when only the weak key survives.
     */
    abstract class Callback<T : Any> protected constructor(thisPtr: RawAddress, index: Int) :
        EventSourceState<T>(thisPtr, index, true)

    // The cache and the delegate's final Release identify the same registration.
    // Neither holds the state alive after the last handler is released.
    private val cacheEntry = CacheReference(PlatformAbi.pointerKey(thisPtr), index, this)
    private val stateLockSlot = atomic<Any?>(null)
    internal fun stateLock(): Any? = stateLockSlot.value
    internal fun changeStateLock(expected: Any?, update: Any?) = stateLockSlot.compareAndSet(expected, update)
    private inline fun <R> withLock(block: () -> R): R = withStateLock(this, cacheEntry, block)
    // A generated callback dispatches through itself and owns cache removal.
    // Only a separately marshaled delegate needs these managed objects.
    private class ManagedInvocation<T : Any>(val cleanup: AutoCloseable? = null) {
        var callback: T? = null
        var handle: WinRTDelegateHandle? = null
        var token = emptyToken
        var revoke = ManagedWeakTarget.of<(ComObjectReference, EventRegistrationToken) -> Unit>(null)
    }

    private var invocation = if (delegateOwnsCacheCleanup) null else ManagedInvocation<T>(finalizationHook.create(cacheEntry))
    private fun managedInvocation(): ManagedInvocation<T> =
        invocation ?: ManagedInvocation<T>().also { invocation = it }

    // A native remove can synchronously subscribe through any wrapper for this publisher.
    internal val retiring: Boolean get() = cacheEntry.phase != ACTIVE

    internal fun cancelRemoval() {
        withLock {
            if (cacheEntry.phase == REMOVING) cacheEntry.phase = ACTIVE
        }
    }

    // Shutdown and last-handler removal must claim the same token before calling
    // native code. Either callback can reenter the other path through another wrapper.
    internal fun beginShutdownRemoval(): Boolean = withLock {
        if (retiring) return@withLock false
        cacheEntry.phase = REMOVING
        true
    }
    // Publish the single target directly. Multicast dispatch and older inlined callers
    // use an immutable snapshot so callbacks can change subscriptions during traversal.
    @PublishedApi
    @kotlin.concurrent.Volatile
    internal var handlerStorage: Any? = null
        private set

    /** Older projection binaries inline a read of this property and then inspect its fields. */
    @PublishedApi
    @Suppress("UNCHECKED_CAST")
    internal val handlerSnapshot: EventSourceHandlerSnapshot<T>?
        get() {
            val current = handlerStorage ?: return null
            if (current is EventSourceHandlerSnapshot<*>) return current as EventSourceHandlerSnapshot<T>
            return withLock {
                val latest = handlerStorage ?: return@withLock null
                if (latest is EventSourceHandlerSnapshot<*>) latest as EventSourceHandlerSnapshot<T>
                else EventSourceHandlerSnapshot(singleHandler = latest as T).also { handlerStorage = it }
            }
        }

    private var eventInvokeHost: ManagedComHostState? = null
    private var ownsRegistrationReference = true
    private var compactEvent = false
    private var publishingPointer = RawAddress.Null
    private var shutdownRegistration: AutoCloseable? = null

    // A vtable subscription only passes the token back to COM. Custom
    // callbacks get their original Kotlin token object back on removal.
    internal var abiToken: Long = 0
    internal var token: EventRegistrationToken
        get() = invocation?.token ?: emptyToken
        set(value) { managedInvocation().token = value }
    internal var eventInvokeHandle: WinRTDelegateHandle?
        get() = invocation?.handle
        set(value) { managedInvocation().handle = value }

    // Run the factory after derived initialization. A failed factory can be
    // retried, but a successful callback must retain identity even after close.
    private var invokesSelf = false
    @Suppress("UNCHECKED_CAST")
    internal val eventInvoke: T
        get() {
            if (invokesSelf) return this as T
            return invocation?.callback ?: createEventInvoke().also {
                if (it === this) invokesSelf = true else managedInvocation().callback = it
            }
        }

    protected abstract fun createEventInvoke(): T

    /**
     * Compatibility view for older hand-written subclasses. New generated/runtime-owned event
     * invokes use [forEachHandler] so the common one-handler branch remains iterator-free.
     */
    protected fun snapshotHandlers(): List<T> = handlerSnapshot ?: emptyList()

    /**
     * Traverses one immutable event snapshot. The inline body is intentionally shared by
     * generated intrinsic and runtime-owned call sites so their hot dispatch shape stays equal.
     */
    @Suppress("UNCHECKED_CAST")
    protected inline fun forEachHandler(action: (T) -> Unit) {
        val current = handlerStorage ?: return
        if (current !is EventSourceHandlerSnapshot<*>) {
            action(current as T)
            return
        }
        val snapshot = current as EventSourceHandlerSnapshot<T>
        var index = 0
        val count = snapshot.size
        while (index < count) action(snapshot[index++])
    }

    // T is unconstrained beyond Any, including a snapshot object passed as a handler.
    private fun storeSingle(handler: T): Any =
        if (handler is EventSourceHandlerSnapshot<*>) EventSourceHandlerSnapshot(singleHandler = handler) else handler

    @Suppress("UNCHECKED_CAST")
    internal fun addHandler(handler: T): Boolean = addHandler(handler, null)

    private var registrations: EventSourceRegistration? = null

    @Suppress("UNCHECKED_CAST")
    internal fun addHandler(handler: T, registration: EventSourceRegistration?): Boolean {
        withLock {
            if (retiring) return false
            val current = handlerStorage
            handlerStorage = when (current) {
                null -> storeSingle(handler)
                is EventSourceHandlerSnapshot<*> -> (current as EventSourceHandlerSnapshot<T>).append(handler)
                else -> EventSourceHandlerSnapshot(current as T, handler)
            }
            if (registration != null) {
                registration.position = when (current) {
                    null -> 0
                    is EventSourceHandlerSnapshot<*> -> current.size
                    else -> 1
                }
                registration.next = registrations
                registrations = registration
            }
            return true
        }
    }

    internal fun removeRegistration(sequence: EventSourceTokenSequence, token: EventRegistrationToken): Boolean = withLock {
        if (retiring) return@withLock false
        var entry = registrations
        while (entry != null) {
            if (entry.belongsTo(sequence) && entry.token == token) {
                val last = removeAt(entry.position, retireLast = true, recordNested = nestedRemovals != null)
                if (entry === sequence) sequence.recycleRegistration()
                return@withLock last
            }
            entry = entry.next
        }
        false
    }

    private fun forgetPosition(position: Int) {
        var entry = registrations
        var previous: EventSourceRegistration? = null
        while (entry != null && entry.position >= position) {
            if (entry.position == position) {
                if (previous == null) registrations = entry.next else previous.next = entry.next
                entry.next = null
                return
            }
            entry.position--
            previous = entry
            entry = entry.next
        }
    }

    // Equality can recursively change subscriptions under the same lock. Adds append,
    // so only nested removals shift an earlier snapshot's indices. Track those shifts
    // until the outer comparison returns, even if the same handler is registered again.
    private var nestedRemovals: List<Int>? = null

    @Suppress("UNCHECKED_CAST")
    internal fun removeHandler(handler: T, retireLast: Boolean = false): Boolean = withLock {
        val current = handlerStorage ?: return@withLock false
        val snapshot = current as? EventSourceHandlerSnapshot<T>
        val outer = nestedRemovals
        val start = outer?.size ?: 0
        if (outer == null) nestedRemovals = emptyList()
        try {
            var index = snapshot?.lastIndex ?: 0
            if (snapshot == null) {
                if (current != handler) return@withLock false
            } else {
                while (index >= 0 && snapshot[index] != handler) index--
                if (index < 0) return@withLock false
            }

            val removed = checkNotNull(nestedRemovals)
            for (i in start until removed.size) {
                val previous = removed[i]
                if (previous == index) return@withLock false
                if (previous < index) index--
            }
            // Equality can itself drain the shutdown registry.
            if (retireLast && retiring) return@withLock false
            removeAt(index, retireLast, recordNested = outer != null)
        } finally {
            if (outer == null) nestedRemovals = null
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun removeAt(index: Int, retireLast: Boolean, recordNested: Boolean): Boolean {
        val latest = handlerStorage ?: return false
        val snapshot = latest as? EventSourceHandlerSnapshot<T>
        val next = when {
            snapshot == null || snapshot.size == 1 -> null
            snapshot.size == 2 -> storeSingle(snapshot[1 - index])
            else -> snapshot.without(index)
        }
        if (recordNested) nestedRemovals = checkNotNull(nestedRemovals) + index
        forgetPosition(index)
        handlerStorage = next
        if (retireLast && next == null) cacheEntry.phase = REMOVING
        return !retireLast || next == null
    }

    internal fun hasHandlers(): Boolean = handlerStorage != null

    internal fun getWeakReferenceForCache(): CacheReference = cacheEntry

    internal fun installDelegateCleanup(handle: WinRTDelegateHandle) {
        handle.addCleanupAction(cacheEntry)
    }

    // GetWeakReference can release the publisher's delegate and subscribe again
    // while registerPointer still owns its temporary reference.
    internal fun initializeCompactEvent(pointer: RawAddress) {
        compactEvent = true
        publishingPointer = pointer
    }

    @RetainNativeEntry @NoNativeInline
    internal fun abortCompactPublication() {
        withLock {
            publishingPointer = RawAddress.Null
            compactEvent = false
        }
    }

    internal fun adoptEventHost(host: ManagedComHostState) {
        withLock {
            if (!cacheEntry.disposed) eventInvokeHost = host
        }
    }

    internal fun initializeReferenceTracking(pointer: RawAddress, host: ManagedComHostState? = null) {
        withLock {
            eventInvokeHost = host ?: eventInvokeHandle?.observedCompactHost
                ?: WinRTInspectableComObject.findRegisteredInboundBinding(pointer)?.host
        }
    }

    internal fun transferDelegateToNativeOwnership() {
        val handle =
            withLock {
                publishingPointer = RawAddress.Null
                ownsRegistrationReference = false
                eventInvokeHandle
            } ?: return
        handle.releaseManagedReferenceForNativeOwnership()
    }

    // The registry owns only the cache record, which is weak to this state.
    // Keep custom tokens and callbacks off the generated vtable path.
    internal fun prepareCallbackRemoval(
        token: EventRegistrationToken, remove: (ComObjectReference, EventRegistrationToken) -> Unit,
    ) {
        val managed = managedInvocation()
        managed.token = token
        managed.revoke = ManagedWeakTarget.of(remove)
    }

    internal fun installShutdownRegistration(registration: AutoCloseable) {
        val toClose = withLock {
            // The publisher can reenter close() before its add method returns a token.
            if (cacheEntry.disposed) registration
            else shutdownRegistration.also { shutdownRegistration = registration }
        }
        toClose?.close()
    }

    internal fun hasComReferences(): Boolean = withLock {
        val host = eventInvokeHost
        if (host == null && publishingPointer == RawAddress.Null) compactEvent
        else hasReferencesDuringPublicationOrOnHost(host)
    }

    // A reentrant add can still see a publishing pointer. A managed host
    // counts the temporary registration reference until ownership transfers.
    @RetainNativeEntry @NoNativeInline
    private fun hasReferencesDuringPublicationOrOnHost(host: ManagedComHostState?): Boolean =
        if (host == null) compactEventHasOtherReferences(publishingPointer)
        else host.hasEventReferences(ownsRegistrationReference)

    override fun close() {
        var handle: WinRTDelegateHandle? = null
        val registration = withLock {
            if (cacheEntry.disposed) return
            cacheEntry.phase = CLOSED
            registrations = null
            handlerStorage = null
            eventInvokeHost = null
            publishingPointer = RawAddress.Null
            compactEvent = false
            handle = eventInvokeHandle
            invocation?.handle = null
            shutdownRegistration.also { shutdownRegistration = null }
        }
        // Detach before the last weak Release can reenter from another thread.
        // Close the registration and handle in order even when removal fails.
        handle.use {
            registration.use {
                val cleanup = invocation?.cleanup
                if (cleanup == null) cacheEntry.removeFromCache() else cleanup.close()
            }
        }
    }

    internal class CacheReference(
        private val objectPointerKey: Long,
        val index: Int,
        state: EventSourceState<*>,
    ) : EventSourceShutdownRegistry.Registration(state, ACTIVE), () -> Unit, (Any?) -> Unit {
        override val cacheRecord: CacheReference get() = this
        internal var removeHandlerSlot = 0

        override fun remove(objectReference: Any, resolvedState: EventSourceState<*>) {
            if (removeHandlerSlot != 0) {
                StandardDelegates.removeEventHandlerAbi(objectReference, removeHandlerSlot, resolvedState.abiToken)
            } else {
                val managed = resolvedState.invocation ?: return
                managed.revoke.get()?.invoke(objectReference as ComObjectReference, managed.token)
            }
        }

        // Read and written only under the event source cache lock.
        var publisherIdentity: Any? = null
            private set

        fun bindPublisher(existing: Any?): Any {
            // A state has one cache record. The weak record can identify the
            // first publisher without keeping either object alive. Never use it
            // twice if a detached record is admitted at a reused address.
            val marker = existing ?: if (publisherIdentity == null) this else Any()
            publisherIdentity = marker
            return marker
        }

        val disposed: Boolean get() = phase == CLOSED

        fun removeFromCache() {
            // Finalization can also evict a reference after the state itself is gone.
            if (!disposed) phase = CLOSED
            EventSourceCache.remove(objectPointerKey, index, this)
        }

        // FinalizationHook needs a no-argument callback, without a second
        // bound reference object retaining this same cache record.
        override fun invoke() = removeFromCache()

        override fun invoke(target: Any?) {
            val state = if (target is EventSourceState<*> && target.cacheEntry === this) {
                target
            } else {
                get()
            }
            if (state != null) state.close() else {
                // The native callback can outlive its weak Kotlin state.
                close()
                removeFromCache()
            }
        }
    }

    companion object {
        private const val ACTIVE: Byte = 0
        private const val REMOVING: Byte = 1
        private const val CLOSED: Byte = 2

        private val emptyToken = EventRegistrationToken()
        private val finalizationHook = FinalizationHook()
    }
}
