package io.github.composefluent.winrt.runtime

/**
 * Shared event-source cache corresponding to `.cswinrt/src/WinRT.Runtime/Interop/EventSourceCache.cs`.
 *
 * The cache is keyed by the event owner's COM pointer and event index. As in `.cswinrt`,
 * entries are only created for objects that expose `IWeakReferenceSource`, so unsubscription
 * can survive wrapper churn without forcing a strong event-source lifetime.
 */
internal object EventSourceCache {
    private val lock = PlatformLock()
    private val caches = mutableMapOf<Long, CacheEntry>()

    fun create(
        obj: ComObjectReference,
        index: Int,
        state: EventSourceState.CacheReference,
        knownPublisher: CacheEntry? = null,
    ) {
        if (knownPublisher != null) {
            // Keep the current apartment's publisher alive through admission. A new
            // registration or a reused address has a different immutable cache entry.
            val reused = obj.comPtr.withCallPointer { pointer ->
                lock.withLock {
                    if (caches[PlatformAbi.pointerKey(pointer)] !== knownPublisher) return@withLock false
                    knownPublisher.setState(index, state)
                    true
                }
            }
            if (reused) return
        }
        val target = obj.tryGetWeakReference() ?: return
        val retired = ComWrappersSupport.withProjectionFailureCleanup<AutoCloseable?>(target) {
            val key = PlatformAbi.pointerKey(obj.pointer)
            withPublisher(key) { entry, alive ->
                if (entry != null && alive) {
                    entry.setState(index, state)
                    target
                } else {
                    val created = CacheEntry(target)
                    created.setState(index, state)
                    caches.put(key, created)
                }
            }
        }
        retired?.close()
    }

    inline fun getState(
        obj: ComObjectReference,
        index: Int,
        rememberPublisher: (CacheEntry) -> Unit = {},
    ): EventSourceState.CacheReference? {
        val key = PlatformAbi.pointerKey(obj.pointer)
        var stale: CacheEntry? = null
        val state = withPublisher(key) { entry, alive ->
            if (entry == null) null else if (alive) {
                rememberPublisher(entry)
                entry.getState(index)
            } else {
                stale = caches.remove(key)
                null
            }
        }
        stale?.close()
        return state
    }

    // Resolve and Release can reenter from COM while the registry lock is held.
    // Only retire the entry that was examined; release its weak owner outside the lock.
    private inline fun <T> withPublisher(key: Long, action: (CacheEntry?, Boolean) -> T): T =
        lock.withLock {
            var entry: CacheEntry
            var alive: Boolean
            do {
                entry = caches[key] ?: return@withLock action(null, false)
                alive = entry.isTargetAlive()
            } while (caches[key] !== entry)
            action(entry, alive)
        }

    /**
     * Resolves the cached publisher only when shutdown cleanup actually runs.
     *
     * Event registration already acquired and owns the publisher weak reference here. Keeping
     * shutdown bookkeeping keyed to this cache avoids repeating the weak-reference QI on every
     * subscription while preserving the ability to recover after the projected wrapper is gone.
     */
    fun resolveTarget(
        objectPointerKey: Long,
        interfaceId: Guid,
    ): ComObjectReference? =
        lock.withLock {
            caches[objectPointerKey]?.resolveTarget(interfaceId)
        }

    /**
     * Whether the cached publisher of [objectPointerKey] can be resolved, and released, on the
     * calling thread. A publisher without an entry needs no call at all.
     */
    fun isTargetCallableInCurrentContext(objectPointerKey: Long): Boolean =
        lock.withLock {
            caches[objectPointerKey]?.isTargetCallableInCurrentContext ?: true
        }

    fun remove(
        objectPointerKey: Long,
        index: Int,
        state: EventSourceState.CacheReference,
    ) {
        val staleTarget = lock.withLock {
            val entry = caches[objectPointerKey] ?: return@withLock null
            entry.removeState(index, state)
            if (entry.isEmpty) {
                caches.remove(objectPointerKey)
            } else {
                null
            }
        }
        staleTarget?.close()
    }

    internal fun clearForTests() {
        val entries = lock.withLock {
            val existing = caches.values.toList()
            caches.clear()
            existing
        }
        entries.forEach(CacheEntry::close)
    }

    internal class CacheEntry(
        private val target: WeakReferenceReference,
    ) : AutoCloseable {
        // Keep the common single-event owner as fixed fields, like C++/WinRT's
        // compact event owner. Kotlin still preserves shared weak state across
        // wrapper churn; a map is needed only for additional event indices.
        private var firstIndex = 0
        private var firstState: EventSourceState.CacheReference? = null
        private var additionalStates: MutableMap<Int, EventSourceState.CacheReference>? = null

        val isEmpty: Boolean
            get() = firstState == null && additionalStates == null

        fun getState(index: Int): EventSourceState.CacheReference? =
            if (index == firstIndex) firstState else additionalStates?.get(index)

        fun setState(
            index: Int,
            state: EventSourceState.CacheReference,
        ) {
            if (index == firstIndex) {
                firstState = state
            } else if (firstState == null && additionalStates == null) {
                firstIndex = index
                firstState = state
            } else {
                val additional = additionalStates
                if (additional != null) {
                    additional[index] = state
                } else {
                    val created = mutableMapOf<Int, EventSourceState.CacheReference>()
                    created[index] = state
                    additionalStates = created
                }
            }
        }

        fun removeState(
            index: Int,
            state: EventSourceState.CacheReference,
        ) {
            if (index == firstIndex) {
                if (firstState === state) firstState = null
                return
            }
            val additional = additionalStates ?: return
            if (additional[index] === state) {
                additional.remove(index)
                if (additional.isEmpty()) additionalStates = null
            }
        }

        val isTargetCallableInCurrentContext: Boolean
            get() = target.isCallableInCurrentContext

        fun isTargetAlive(): Boolean = target.isTargetAlive()

        fun resolveTarget(interfaceId: Guid): ComObjectReference? =
            runCatching { target.resolve(interfaceId) }.getOrNull()

        override fun close() {
            target.close()
        }
    }
}
