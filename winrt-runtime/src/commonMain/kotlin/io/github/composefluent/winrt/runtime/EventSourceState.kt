package io.github.composefluent.winrt.runtime

import windows.foundation.EventRegistrationToken

/**
 * Immutable handler state published at registration/removal time.
 *
 * The one-handler representation is deliberately separate from the ordered list used for
 * multicast dispatch. Generated and runtime-owned event invokes can therefore call the common
 * single-handler path without constructing an iterator on every callback.
 */
@PublishedApi
internal class EventSourceHandlerSnapshot<T : Any>(
    @PublishedApi
    internal val singleHandler: T? = null,
    @PublishedApi
    internal val manyHandlers: List<T>? = null,
)

// Older inlined callers read manyHandlers as a List. Store both immutable
// targets in that list itself so a pair does not require a backing array.
private class EventHandlerPair<T>(private val first: T, private val second: T) : AbstractList<T>(), RandomAccess {
    override val size: Int get() = 2

    override fun get(index: Int): T = when (index) {
        0 -> first
        1 -> second
        else -> throw IndexOutOfBoundsException("Index $index in an event handler pair")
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

    private val lock = PlatformLock()
    // The cache and the delegate's final Release identify the same registration.
    // Neither holds the state alive after the last handler is released.
    private val cacheEntry = CacheReference(PlatformAbi.pointerKey(thisPtr), index, this)
    private val cacheCleanupRegistration = if (delegateOwnsCacheCleanup) null else finalizationHook.create(cacheEntry::removeFromCache)
    private var disposed = false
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
            return lock.withLock {
                val latest = handlerStorage ?: return@withLock null
                if (latest is EventSourceHandlerSnapshot<*>) latest as EventSourceHandlerSnapshot<T>
                else EventSourceHandlerSnapshot(singleHandler = latest as T).also { handlerStorage = it }
            }
        }

    private var eventInvokeHost: ManagedComHostState? = null
    private var managedReferenceCount = 1u
    private var shutdownRegistration: AutoCloseable? = null

    internal var token: EventRegistrationToken = emptyToken
    internal var eventInvokeHandle: WinRTDelegateHandle? = null
    // CsWinRT stores the invoke delegate directly. Defer its factory until after derived
    // initialization, without allocating a Lazy instance and a bound initializer per state.
    private var cachedEventInvoke: T? = null
    internal val eventInvoke: T
        get() = cachedEventInvoke ?: createEventInvoke().also { cachedEventInvoke = it }

    protected abstract fun createEventInvoke(): T

    /**
     * Compatibility view for older hand-written subclasses. New generated/runtime-owned event
     * invokes use [forEachHandler] so the common one-handler branch remains iterator-free.
     */
    protected fun snapshotHandlers(): List<T> {
        val snapshot = handlerSnapshot ?: return emptyList()
        snapshot.manyHandlers?.let { return it }
        snapshot.singleHandler?.let { return listOf(it) }
        return emptyList()
    }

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
        val single = snapshot.singleHandler
        if (single != null) {
            action(single)
            return
        }
        val many = snapshot.manyHandlers ?: return
        var index = 0
        val count = many.size
        while (index < count) action(many[index++])
    }

    // T is unconstrained beyond Any, including a snapshot object passed as a handler.
    private fun storeSingle(handler: T): Any =
        if (handler is EventSourceHandlerSnapshot<*>) EventSourceHandlerSnapshot(singleHandler = handler) else handler

    @Suppress("UNCHECKED_CAST")
    internal fun addHandler(handler: T) {
        lock.withLock {
            val current = handlerStorage
            handlerStorage = when (current) {
                null -> storeSingle(handler)
                is EventSourceHandlerSnapshot<*> -> {
                    val snapshot = current as EventSourceHandlerSnapshot<T>
                    val many = snapshot.manyHandlers
                    EventSourceHandlerSnapshot(manyHandlers = if (many != null) many + handler else EventHandlerPair(checkNotNull(snapshot.singleHandler), handler))
                }
                else -> EventSourceHandlerSnapshot(manyHandlers = EventHandlerPair(current as T, handler))
            }
        }
    }

    @Suppress("UNCHECKED_CAST")
    internal fun removeHandler(handler: T): Boolean = lock.withLock {
        val current = handlerStorage ?: return@withLock false
        val snapshot = current as? EventSourceHandlerSnapshot<T>
        val many = snapshot?.manyHandlers
        if (many == null) {
            if ((snapshot?.singleHandler ?: current) != handler) return@withLock false
            handlerStorage = null
        } else {
            var index = many.lastIndex
            while (index >= 0 && many[index] != handler) index--
            if (index < 0) return@withLock false
            handlerStorage = if (many.size == 2) {
                storeSingle(many[1 - index])
            } else {
                EventSourceHandlerSnapshot(manyHandlers = buildList(many.size - 1) {
                    many.forEachIndexed { i, value -> if (i != index) add(value) }
                })
            }
        }
        true
    }

    internal fun hasHandlers(): Boolean = handlerStorage != null

    internal fun getWeakReferenceForCache(): CacheReference = cacheEntry

    internal fun installDelegateCleanup(handle: WinRTDelegateHandle) {
        handle.addCleanupAction(cacheEntry)
    }

    internal fun initializeReferenceTracking(pointer: RawAddress) {
        lock.withLock {
            eventInvokeHost = eventInvokeHandle?.observedCompactHost ?: WinRTInspectableComObject.findRegisteredInboundBinding(pointer)?.host
        }
    }

    internal fun transferDelegateToNativeOwnership() {
        val handle =
            lock.withLock {
                managedReferenceCount = 0u
                eventInvokeHandle
            } ?: return
        handle.releaseManagedReferenceForNativeOwnership()
    }

    internal fun installShutdownRegistration(registration: AutoCloseable) {
        val previous =
            lock.withLock {
                shutdownRegistration.also {
                    shutdownRegistration = registration
                }
            }
        previous?.close()
    }

    internal fun clearShutdownRegistration() {
        val previous =
            lock.withLock {
                shutdownRegistration.also {
                    shutdownRegistration = null
                }
            }
        previous?.close()
    }

    internal fun hasComReferences(): Boolean {
        var managedCount = 0u
        val host = lock.withLock {
            managedCount = managedReferenceCount
            eventInvokeHost
        } ?: return false
        // The registration already knows its host. Reading its two counts preserves
        // tracker-only subscriptions and remains valid after the ABI address is retired.
        return host.currentReferenceCount().toUInt() > managedCount || host.currentTrackerReferenceCount() > 0
    }

    override fun close() {
        var handle: WinRTDelegateHandle? = null
        val registration = lock.withLock {
            if (disposed) return
            disposed = true
            handlerStorage = null
            if (cacheCleanupRegistration == null) cacheEntry.removeFromCache() else cacheCleanupRegistration.close()
            eventInvokeHost = null
            handle = eventInvokeHandle
            eventInvokeHandle = null
            shutdownRegistration.also { shutdownRegistration = null }
        }
        registration?.close()
        handle?.close()
    }

    internal class CacheReference(
        private val objectPointerKey: Long,
        private val index: Int,
        state: EventSourceState<*>,
    ) : (Any?) -> Unit {
        private val target = ManagedWeakTarget.of(state)

        fun get(): EventSourceState<*>? = target.get()

        fun removeFromCache() {
            EventSourceCache.remove(objectPointerKey, index, this)
        }

        override fun invoke(target: Any?) {
            val state = if (target is EventSourceState<*> && target.cacheEntry === this) {
                target
            } else {
                get()
            }
            if (state != null) state.close() else removeFromCache()
        }
    }

    companion object {
        private val emptyToken = EventRegistrationToken()
        private val finalizationHook = FinalizationHook()
    }
}
