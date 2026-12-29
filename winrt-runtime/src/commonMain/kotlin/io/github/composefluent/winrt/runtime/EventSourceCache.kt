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
    private val caches = EventPublisherTable()

    fun create(
        obj: Any,
        index: Int,
        state: EventSourceState.CacheReference,
        knownPublisher: CacheEntry? = null,
    ) {
        if (knownPublisher != null && reusePublisher(obj, index, state, knownPublisher)) return
        val weak = EventPublisher(obj).readWeakReference()
        if (PlatformAbi.isNull(weak)) return
        val raw = weak.asRawComPtr()
        val candidate = ComWrappersSupport.withProjectionFailureCleanup(weak) {
            if (ComThreadingSupport.isFreeThreaded(raw)) CacheEntry(raw) else null
        } ?: standardPublisher(raw)
        val retired = ComWrappersSupport.withProjectionFailureCleanup<CacheEntry?>(candidate) {
            val key = PlatformAbi.pointerKey(EventPublisher(obj).pointer)
            withPublisher(key) { entry, alive ->
                // Acquiring or resolving the weak reference can reenter unsubscribe.
                // Return the unused weak owner for release outside the cache lock.
                if (state.disposed) {
                    candidate
                } else if (entry != null && alive) {
                    entry.setState(index, state)
                    candidate
                } else {
                    candidate.setState(index, state)
                    caches.put(key, candidate)
                }
            }
        }
        retired?.close()
        caches.afterPublication()
    }

    // Only an existing publisher needs a second lease to verify its identity.
    @RetainNativeEntry @NoNativeInline
    private fun reusePublisher(
        obj: Any, index: Int, state: EventSourceState.CacheReference, knownPublisher: CacheEntry,
    ): Boolean = EventPublisher(obj).withPointer { pointer ->
        lock.withLock {
            if (state.disposed) return@withLock true
            if (caches[PlatformAbi.pointerKey(pointer)] !== knownPublisher) return@withLock false
            knownPublisher.setState(index, state)
            true
        }
    }

    @RetainNativeEntry @NoNativeInline
    private fun standardPublisher(raw: RawComPtr): CacheEntry {
        val owner = ComPtr.createForOwnedAbi(raw, IID.IWeakReference, WinRTObjectReferenceMarshalingType.Standard)
        return ComWrappersSupport.withProjectionFailureCleanup(owner) { CacheEntry(owner) }
    }

    // Only subscription needs the publisher hint. Share the ordinary lookup
    // across removal paths without allocating a callback on their cache hits.
    fun getState(obj: Any, index: Int): EventSourceState.CacheReference? =
        getState(obj, index) {}

    inline fun getState(
        obj: Any,
        index: Int,
        rememberPublisher: (CacheEntry) -> Unit,
    ): EventSourceState.CacheReference? {
        val key = PlatformAbi.pointerKey(EventPublisher(obj).pointer)
        var stale: CacheEntry? = null
        val state = withPublisher(key) { entry, alive ->
            if (entry == null) null else if (alive) {
                rememberPublisher(entry)
                entry.getState(index)
            } else {
                stale = removeStalePublisher(key)
                null
            }
        }
        stale?.close()
        return state
    }

    @RetainNativeEntry @NoNativeInline
    private fun removeStalePublisher(key: Long): CacheEntry? = caches.remove(key)

    // Reserve the existing COM call under the cache lock. Resolve, context
    // transitions and Release may wait for a concurrent removal or replace the
    // entire registration. Only commit a result against the exact entry probed.
    private inline fun <T> withPublisher(key: Long, action: (CacheEntry?, Boolean) -> T): T {
        while (true) {
            val entry: CacheEntry
            val lease: RawComObjectReferenceSupport?
            lock.enter()
            try {
                entry = caches[key] ?: return action(null, false)
                lease = entry.beginResolveCall()
            } finally {
                lock.exit()
            }
            val alive = entry.isTargetAlive(lease)
            lock.withLock {
                if (caches[key] === entry) return action(entry, alive)
            }
        }
    }

    // Check identity and apartment on the same entry before resolving its weak
    // reference. A missing target allows fallback to the original wrapper. A
    // foreign apartment must skip cleanup because it may no longer pump calls.
    inline fun resolveOwnedForShutdown(
        objectPointerKey: Long,
        state: EventSourceState.CacheReference,
        interfaceId: Guid,
        onForeignApartment: () -> Nothing,
    ): RawAddress {
        val entry: CacheEntry
        val lease: RawComObjectReferenceSupport?
        lock.enter()
        try {
            entry = caches[objectPointerKey] ?: return RawAddress.Null
            if (entry.identity !== state.publisherIdentity) return RawAddress.Null
            if (!entry.isCallableInCurrentContext) onForeignApartment()
            lease = entry.beginResolveCall()
        } finally {
            lock.exit()
        }
        // The lease belongs to the original weak interface even if its address
        // is republished. The caller claims the old token only if still active.
        return entry.resolveOwnedTarget(interfaceId, lease)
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
        val entries = lock.withLock { caches.drain() }
        closeAllAutoCloseables(entries)
    }

    // One weak interface per publisher. The entry itself owns the reference
    // and uses the same resolve lease and apartment checks as a standalone weak reference.
    internal class CacheEntry : WeakReferenceReference {
        constructor(owner: ComPtr) : super(owner)
        constructor(agileWeak: RawComPtr) : super(agileWeak)

        // The first admission supplies a detached marker. Keep it across all
        // state replacements, even after that original registration is gone.
        var identity: Any? = null
            private set

        // Keep the primary event in fixed fields. Additional storage is null, one
        // CacheReference whose cleanup index matches its published key, or our index map.
        private var firstIndex = 0
        private var firstState: EventSourceState.CacheReference? = null
        private var additionalStates: Any? = null

        val isEmpty: Boolean
            get() = firstState == null && additionalStates == null

        fun getState(index: Int): EventSourceState.CacheReference? =
            if (index == firstIndex) firstState else additionalStates?.let { getAdditionalState(it, index) }

        @RetainNativeEntry @NoNativeInline
        private fun getAdditionalState(additional: Any, index: Int): EventSourceState.CacheReference? =
            if (additional is EventSourceState.CacheReference) {
                if (additional.index == index) additional else null
            } else {
                indexMap(additional).stateAt(index)
            }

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
                setAdditionalState(index, state)
            }
            identity = state.bindPublisher(identity)
        }

        @RetainNativeEntry @NoNativeInline
        private fun setAdditionalState(index: Int, state: EventSourceState.CacheReference) {
            val previous = when (val additional = additionalStates) {
                null -> null
                is EventSourceState.CacheReference -> additional
                else -> {
                    indexMap(additional)[index] = state
                    return
                }
            }
            if (state.index == index && (previous == null || previous.index == index)) {
                additionalStates = state
                return
            }
            val entries = createEventIndex()
            if (previous != null && previous.index != index) entries[previous.index] = previous
            entries[index] = state
            additionalStates = entries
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
            removeAdditionalState(additional, index, state)
        }

        private fun removeAdditionalState(additional: Any, index: Int, state: EventSourceState.CacheReference) {
            if (additional is EventSourceState.CacheReference) {
                if (additional === state && additional.index == index) additionalStates = null
                return
            }
            val entries = indexMap(additional)
            if (entries.stateAt(index) === state && entries.removeAndIsEmpty(index)) {
                additionalStates = null
            }
        }

        @Suppress("UNCHECKED_CAST")
        private fun indexMap(additional: Any): EventIndexTable<EventSourceState.CacheReference> =
            additional as EventIndexTable<EventSourceState.CacheReference>

        fun resolveOwnedTarget(interfaceId: Guid, lease: RawComObjectReferenceSupport?): RawAddress =
            try {
                withResolvedWeakReference(interfaceId, lease) { it }
            } catch (_: Throwable) {
                RawAddress.Null
            }
    }
}
