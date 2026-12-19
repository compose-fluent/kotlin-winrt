@file:OptIn(
    kotlin.concurrent.atomics.ExperimentalAtomicApi::class,
    kotlin.experimental.ExperimentalNativeApi::class,
)
@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")

package io.github.composefluent.winrt.runtime

import kotlin.concurrent.atomics.AtomicReference
import kotlin.native.ref.createCleaner
import kotlin.native.ref.WeakReferenceImpl
import kotlin.native.ref.getWeakReferenceImpl
import kotlin.native.identityHashCode

internal actual class EventPublisherTable actual constructor() {
    // Under sustained registration the boxed table had a lower peak working set on Native.
    private val entries = mutableMapOf<Long, EventSourceCache.CacheEntry>()

    actual operator fun get(key: Long): EventSourceCache.CacheEntry? = entries[key]

    actual fun put(key: Long, value: EventSourceCache.CacheEntry): EventSourceCache.CacheEntry? =
        entries.put(key, value)

    actual fun remove(key: Long): EventSourceCache.CacheEntry? = entries.remove(key)

    actual fun drain(): List<EventSourceCache.CacheEntry> {
        val snapshot = entries.values.toList()
        entries.clear()
        return snapshot
    }
}

actual class ConcurrentCacheMap<K, V> {
    private val lock = PlatformLock()
    private val delegate: LinkedHashMap<K, V>

    actual constructor() {
        delegate = linkedMapOf()
    }

    internal actual constructor(initialCapacity: Int) {
        delegate = LinkedHashMap(initialCapacity)
    }

    actual operator fun get(key: K): V? =
        lock.withLock {
            delegate[key]
        }

    actual operator fun set(
        key: K,
        value: V,
    ) {
        lock.withLock {
            delegate[key] = value
        }
    }

    actual fun putIfAbsent(
        key: K,
        value: V,
    ): V? {
        return lock.withLock {
            val existing = delegate[key]
            if (existing == null) {
                delegate[key] = value
            }
            existing
        }
    }

    actual fun remove(key: K): V? =
        lock.withLock {
            delegate.remove(key)
        }

    actual fun containsKey(key: K): Boolean =
        lock.withLock {
            delegate.containsKey(key)
        }

    actual fun computeIfAbsent(
        key: K,
        defaultValue: (K) -> V,
    ): V =
        lock.withLock {
            delegate[key] ?: defaultValue(key).also { value -> delegate[key] = value }
        }

    actual fun compute(
        key: K,
        remapping: (K, V?) -> V?,
    ): V? {
        return lock.withLock {
            val value = remapping(key, delegate[key])
            if (value == null) {
                delegate.remove(key)
            } else {
                delegate[key] = value
            }
            value
        }
    }

    actual fun clear() {
        lock.withLock {
            delegate.clear()
        }
    }

    actual val size: Int
        get() =
            lock.withLock {
                delegate.size
            }

    actual val values: Collection<V>
        get() =
            lock.withLock {
                delegate.values.toList()
            }

    actual val entries: Set<Map.Entry<K, V>>
        get() =
            lock.withLock {
                delegate.toMap().entries
            }
}

actual class ConcurrentCacheSet<T> actual constructor() {
    private val lock = PlatformLock()
    private val delegate = linkedSetOf<T>()

    actual fun add(value: T): Boolean =
        lock.withLock {
            delegate.add(value)
        }

    actual operator fun contains(value: T): Boolean =
        lock.withLock {
            delegate.contains(value)
        }

    actual fun clear() {
        lock.withLock {
            delegate.clear()
        }
    }
}

// An unbound collection method lets a discarded cache die while a notification
// is still queued. Subsequent notifications reuse this action and its GC record.
private class WeakCacheCleanup<T : Any>(
    target: T,
    private val collect: (T, NativePostGcAction) -> Unit,
) : NativePostGcAction() {
    private val targetRef = getWeakReferenceImpl(target)

    @Suppress("UNCHECKED_CAST")
    override fun afterCollection() {
        val target = targetRef.get() as T? ?: return
        collect(target, this)
    }
}

actual class WeakValueCache<K, V : Any> actual constructor() {
    private val lock = PlatformLock()
    private var delegate = linkedMapOf<K, WeakValueCacheEntry<K, V>>()
    // Exactly one slot per current key. A published weak reference stores only
    // its own index, so it cannot keep other keys or the cache itself alive.
    private var entries = arrayListOf<WeakValueCacheEntry<K, V>>()
    private var sweepCursor = 0
    private var gcReclamationEnabled = false
    private var gcCleanupArmed = false

    internal actual fun enableGcReclamation() {
        lock.withLock {
            check(delegate.isEmpty()) { "Configure GC reclamation before inserting identity entries." }
            gcReclamationEnabled = true
        }
    }

    actual operator fun get(key: K): V? = readEntry(key) { _, value -> value }

    internal actual fun reference(key: K): WeakValueCacheReference<K, V>? = readEntry(key) { entry, _ -> entry }

    internal actual fun readValue(key: K, publication: AtomicReference<WeakValueCacheReference<K, V>?>): V? =
        readEntry(key) { entry, value ->
            publication.store(entry)
            value
        }

    private inline fun <R : Any> readEntry(key: K, live: (WeakValueCacheEntry<K, V>, V) -> R): R? =
        lock.withLock {
            val entry = delegate[key] ?: return@withLock null
            val value = entry.get()
            if (value == null) {
                removeCurrent(entry)
                null
            } else {
                live(entry, value)
            }
        }

    actual operator fun set(
        key: K,
        value: V,
    ) {
        put(key, value)
    }

    internal actual fun put(
        key: K,
        value: V,
    ): WeakValueCacheReference<K, V> =
        lock.withLock {
            if (!gcReclamationEnabled) sweepOneEntry()
            WeakValueCacheEntry(key, value).also { entry ->
                // LinkedHashMap.put retains the first equal key. Release that
                // key when a different projection publishes a replacement.
                val existing = delegate[key]
                if (existing != null && existing.key !== key) removeCurrent(existing)
                val previous = delegate.put(key, entry)
                entry.index = previous?.index ?: entries.size
                if (previous == null) entries.add(entry) else entries[entry.index] = entry
                if (gcReclamationEnabled) armGcCleanup()
            }
        }

    internal actual fun removeIfSame(key: K, expected: V): Boolean = lock.withLock {
        val entry = delegate[key] ?: return@withLock false
        entry.get() === expected && removeCurrent(entry)
    }

    actual fun remove(key: K): V? =
        lock.withLock {
            if (!gcReclamationEnabled) sweepOneEntry()
            delegate.remove(key)?.also { unlink(it) }?.get()
        }

    private fun removeCurrent(entry: WeakValueCacheEntry<K, V>): Boolean {
        if (delegate[entry.key] !== entry) return false
        val removed = delegate.remove(entry.key) ?: return false
        if (removed !== entry) {
            // A caller-owned key can reenter during remove's hash lookup.
            delegate[removed.key] = removed
            return false
        }
        unlink(entry)
        return true
    }

    private fun unlink(entry: WeakValueCacheEntry<K, V>) {
        val last = entries.removeAt(entries.lastIndex)
        if (last !== entry) {
            last.index = entry.index
            entries[last.index] = last
        }
    }

    actual fun clear() = lock.withLock { reset() }

    private fun reset() {
        delegate = linkedMapOf()
        entries = arrayListOf()
        sweepCursor = 0
    }

    internal actual val size: Int
        get() =
            lock.withLock {
                sweepCursor = entries.size
                repeat(sweepCursor) { sweepOneEntry() }
                delegate.size
            }

    private fun sweepOneEntry() {
        if (entries.isEmpty()) return
        // Walk backwards. A tail moved into a hole has already been visited
        // or belongs to a later insertion, outside this sweep's snapshot.
        if (sweepCursor == 0 || sweepCursor > entries.size) sweepCursor = entries.size
        val entry = entries[--sweepCursor]
        if (entry.get() == null) removeCurrent(entry)
    }

    // CsWinRT 3 delegates RCW identity to CLR ComWrappers; JVM receives cleared
    // references through ReferenceQueue. Native needs a GC notification instead.
    // Only the runtime's immutable pointer/IID keys opt in: removing hash buckets
    // can hash keys, so arbitrary user keys retain caller-thread maintenance.
    private fun armGcCleanup() {
        if (gcCleanupArmed) return
        gcCleanupArmed = true
        WeakCacheCleanup(this, WeakValueCache<K, V>::collectDeadEntriesAfterGc).schedule()
    }

    private fun collectDeadEntriesAfterGc(action: NativePostGcAction) {
        // A mutator may be waiting for this cleaner while owning the cache lock.
        // Never wait, and never hold the lock across a full identity-cache scan.
        var remaining = -1
        while (lock.tryEnter()) {
            try {
                if (remaining < 0) remaining = entries.size
                val count = minOf(remaining, 128, entries.size)
                repeat(count) { sweepOneEntry() }
                remaining -= count
                if (entries.isEmpty()) {
                    reset()
                    gcCleanupArmed = false
                    return
                }
                if (remaining == 0) break
            } finally {
                lock.exit()
            }
        }
        action.schedule()
    }

}

internal class WeakValueCacheEntry<K, V : Any>(
    override val key: K,
    value: V,
) : WeakValueCacheReference<K, V> {
    // Mutated only by the cache under its lock. Readers never consult this.
    var index = 0
    // Kotlin 2.4 WeakReference wraps a GC-owned WeakReferenceImpl solely to
    // support clear(). Cache entries never retarget or clear individual handles;
    // retain that same GC record directly, saving one wrapper per entry. Keep
    // this toolchain-specific adaptation here; GC resolution/finalization and
    // permanent-object handling still belong to kotlin.native.ref.
    val value: WeakReferenceImpl = getWeakReferenceImpl(value)

    @Suppress("UNCHECKED_CAST")
    override fun get(): V? = value.get() as V?
}

@Suppress("UNCHECKED_CAST")
internal actual inline fun <K, V : Any> WeakValueCacheReference<K, V>.getHotValue(): V? =
    (this as WeakValueCacheEntry<*, V>).value.get() as V?

actual class WeakKeyStateMap<K : Any, V : Any> actual constructor(
    private val onValueEvicted: (V) -> Unit,
) {
    private val lock = PlatformLock()
    private var sweepQueue = ArrayDeque<WeakKeyStateEntry<K, V>>()
    private var gcReclamationEnabled = false
    private var gcCleanupArmed = false
    private var finalizerEvictions: MutableList<V>? = null
    private var collectingFinalizerEvictions = false
    private var cooperativeSweepRequest: kotlin.concurrent.atomics.AtomicInt? = null
    @kotlin.concurrent.Volatile
    private var cooperativeSweepRemaining = 0
    private val core = WeakKeyStateMapCore<K, V>(
        entryFactory = object : WeakKeyStateEntryFactory<K, V> {
            override fun create(
                key: K,
                value: V,
                identityHashCode: Int,
            ): WeakKeyStateEntry<K, V> =
                NativeWeakKeyStateEntry(key, value, identityHashCode).also {
                    sweepQueue.addLast(it)
                    if (gcReclamationEnabled && !gcCleanupArmed) {
                        gcCleanupArmed = true
                        WeakCacheCleanup(
                            this@WeakKeyStateMap,
                            WeakKeyStateMap<K, V>::collectDeadEntriesAfterGc,
                        ).schedule()
                    }
                }
        },
        onValueEvicted = { value ->
            if (collectingFinalizerEvictions) {
                (finalizerEvictions ?: mutableListOf<V>().also { finalizerEvictions = it }).add(value)
            } else {
                onValueEvicted(value)
            }
        },
    )

    internal actual fun enableGcReclamation() = lock.withLock {
        check(sweepQueue.isEmpty()) { "Configure GC reclamation before inserting identity entries." }
        gcReclamationEnabled = true
        cooperativeSweepRequest = kotlin.concurrent.atomics.AtomicInt(0)
    }

    private fun collectDeadEntriesAfterGc(action: NativePostGcAction) {
        if (!lock.tryEnter()) {
            postponeGcCleanup(action)
            return
        }
        var remaining = try { sweepQueue.size } finally { lock.exit() }
        while (remaining > 0) {
            if (!lock.tryEnter()) {
                postponeGcCleanup(action)
                return
            }
            var evicted: List<V>? = null
            try {
                collectingFinalizerEvictions = true
                val count = minOf(remaining, 128, sweepQueue.size)
                repeat(count) { sweepOneEntry() }
                remaining -= count
                if (sweepQueue.isEmpty()) remaining = 0
            } finally {
                evicted = finalizerEvictions
                finalizerEvictions = null
                collectingFinalizerEvictions = false
                lock.exit()
            }
            // Releasing a CCW can enter other runtime locks. Do it outside the
            // identity map lock and after any explicitly waited collection.
            val pending = evicted
            if (pending != null) {
                val release = { releaseEvictedCacheValues(pending, onValueEvicted) }
                try {
                    if (!ReferenceTrackerManager.deferFinalizerRelease(release) &&
                        !WaitedFinalizerReleases.defer(release)) release()
                } catch (failure: Throwable) {
                    action.schedule()
                    throw failure
                }
            }
        }
        if (!lock.tryEnter()) {
            postponeGcCleanup(action)
            return
        }
        try {
            if (sweepQueue.isEmpty()) {
                sweepQueue = ArrayDeque()
                gcCleanupArmed = false
            } else {
                action.schedule()
            }
        } finally {
            lock.exit()
        }
    }

    actual operator fun get(key: K): V? {
        assistGcCleanup()
        val identityHashCode = key.identityHashCode()
        core.fastValue(key, identityHashCode)?.let { return it }
        return lock.withLock {
            // GC-owned identity caches already scan after collection, including
            // bounded cooperation above when the cleaner could not take this lock.
            // A normal lookup must not resolve an unrelated live weak key again.
            if (!gcReclamationEnabled) sweepOneEntry()
            core.value(key, identityHashCode)
        }
    }

    actual fun getOrPut(
        key: K,
        defaultValue: () -> V,
    ): V {
        assistGcCleanup()
        val identityHashCode = key.identityHashCode()
        core.fastValue(key, identityHashCode)?.let { return it }
        return lock.withLock {
            if (!gcReclamationEnabled) sweepOneEntry()
            core.getOrPut(key, identityHashCode, defaultValue)
        }
    }

    actual fun remove(key: K): V? =
        lock.withLock {
            sweepOneEntry()
            val identityHashCode = key.identityHashCode()
            core.remove(key, identityHashCode)
        }

    actual fun remove(
        key: K,
        value: V,
    ): Boolean =
        lock.withLock {
            sweepOneEntry()
            val identityHashCode = key.identityHashCode()
            core.remove(key, identityHashCode, value) != null
        }

    actual fun clear() {
        lock.withLock {
            core.clear()
            sweepQueue.clear()
            cooperativeSweepRequest?.store(0)
            cooperativeSweepRemaining = 0
        }
    }

    private fun postponeGcCleanup(action: NativePostGcAction) {
        // CLR owns CsWinRT's weak CCW identity cleanup. Native cleaners cannot
        // wait for a cache lock held by a thread waiting for that same GC. Let
        // later cache traffic finish a bounded snapshot instead of retaining all
        // abandoned CCW baselines until another collection happens to win the lock.
        cooperativeSweepRequest?.store(1)
        action.schedule()
    }

    private fun assistGcCleanup() {
        val request = cooperativeSweepRequest ?: return
        if (request.load() == 0 && cooperativeSweepRemaining == 0) return
        if (!lock.tryEnter()) return
        var evicted: List<V>? = null
        try {
            if (request.exchange(0) != 0) cooperativeSweepRemaining = sweepQueue.size
            collectingFinalizerEvictions = true
            val count = minOf(16, cooperativeSweepRemaining, sweepQueue.size)
            repeat(count) { sweepOneEntry() }
            cooperativeSweepRemaining -= count
            if (sweepQueue.isEmpty()) cooperativeSweepRemaining = 0
        } finally {
            evicted = finalizerEvictions
            finalizerEvictions = null
            collectingFinalizerEvictions = false
            lock.exit()
        }
        // As on the cleaner thread, COM release must happen outside the map lock.
        val pending = evicted ?: return
        val release = { releaseEvictedCacheValues(pending, onValueEvicted) }
        if (!ReferenceTrackerManager.deferFinalizerRelease(release) &&
            !WaitedFinalizerReleases.defer(release)) release()
    }

    private fun sweepOneEntry() {
        if (sweepQueue.isEmpty()) {
            return
        }
        val entry = sweepQueue.removeFirst()
        if (core.sweep(entry)) {
            sweepQueue.addLast(entry)
        }
    }
}

private class NativeWeakKeyStateEntry<K : Any, V : Any>(
    key: K,
    override val value: V,
    override val identityHashCode: Int,
) : WeakKeyStateEntry<K, V> {
    private val key: WeakReferenceImpl = getWeakReferenceImpl(key)

    override var bucketNext: WeakKeyStateEntry<K, V>? = null

    @Suppress("UNCHECKED_CAST")
    override fun keyOrNull(): K? = key.get() as K?
}

actual class FinalizationHook actual constructor() {
    actual fun create(
        cleanup: () -> Unit,
    ): AutoCloseable = NativeFinalizationRegistration(cleanup)
}

internal actual fun createComPtrFinalizationRegistration(
    @Suppress("UNUSED_PARAMETER") target: Any,
    support: RawComObjectReferenceSupport,
): Any = createNativeComPtrCleaner(support)

internal actual fun closeComPtrFinalizationRegistration(
    @Suppress("UNUSED_PARAMETER") registration: Any,
    support: RawComObjectReferenceSupport,
) {
    closeComPtrSupport(support)
}

private class NativeFinalizationRegistration(
    cleanup: () -> Unit,
) : AutoCloseable {
    private val state = NativeFinalizationState(cleanup)

    @Suppress("unused")
    private val cleaner = createCleaner(state) { it.runOnce() }

    override fun close() {
        state.runOnce()
    }
}

private class NativeFinalizationState(
    cleanup: () -> Unit,
) {
    private val cleanup = kotlin.concurrent.atomics.AtomicReference<(() -> Unit)?>(cleanup)

    fun runOnce() {
        while (true) {
            val action = cleanup.load() ?: return
            if (cleanup.compareAndSet(action, null)) {
                action()
                return
            }
        }
    }
}
