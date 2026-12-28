@file:OptIn(
    kotlin.concurrent.atomics.ExperimentalAtomicApi::class,
    kotlin.experimental.ExperimentalNativeApi::class,
)
@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")

package io.github.composefluent.winrt.runtime

import androidx.collection.MutableIntObjectMap
import androidx.collection.MutableLongObjectMap
import kotlin.concurrent.atomics.AtomicInt
import kotlin.concurrent.atomics.AtomicReference
import kotlin.native.ref.createCleaner
import kotlin.native.ref.WeakReferenceImpl
import kotlin.native.ref.getWeakReferenceImpl
import kotlin.native.runtime.GC
import kotlin.native.identityHashCode

private const val EVENT_PUBLISHER_BATCH = 1024
private const val NO_COLLECTION = 0
private const val FIRST_COLLECTION = 1
private const val BACKLOG_COLLECTION = 2

internal actual typealias EventIndexTable<V> = MutableIntObjectMap<V>

internal actual fun <V> EventIndexTable<V>.stateAt(index: Int): V? = this[index]

internal actual fun <V> EventIndexTable<V>.removeAndIsEmpty(index: Int): Boolean {
    remove(index)
    return isEmpty()
}

// The first event stays inline. Reserve the next seven so eight simultaneous
// indices don't require a second set of backing arrays.
internal actual fun createEventIndex(): EventIndexTable<EventSourceState.CacheReference> = EventIndexTable(7)

internal actual class EventPublisherTable actual constructor() {
    // The surrounding event cache serializes reads, writes and shutdown drains.
    private val entries = MutableLongObjectMap<EventSourceCache.CacheEntry>()

    actual operator fun get(key: Long): EventSourceCache.CacheEntry? = entries[key]

    // Native callback hosts can accumulate faster than the Kotlin heap grows.
    // Count new publications under the cache lock, including replacement of
    // retired publishers. The live population bounds the backlog.
    private var publications = 0
    private var firstBatch = true
    private val collectionPending = AtomicInt(NO_COLLECTION)

    actual fun put(key: Long, value: EventSourceCache.CacheEntry): EventSourceCache.CacheEntry? {
        val previous = entries.put(key, value)
        // Explicit removal also leaves the source's COM owner for its
        // cleaner. Bound the first burst even if the event table stays tiny.
        publications = if (firstBatch) publications + 1 else minOf(publications + 1, entries.size)
        // A retained population must at least double to request another GC.
        // With steady turnover the table need never shrink between batches.
        if (publications >= EVENT_PUBLISHER_BATCH && publications >= entries.size - publications) {
            publications = 0
            val startupOnly = firstBatch && entries.size < EVENT_PUBLISHER_BATCH
            firstBatch = false
            collectionPending.store(if (startupOnly) FIRST_COLLECTION else BACKLOG_COLLECTION)
        }
        return previous
    }

    @OptIn(ExperimentalStdlibApi::class, kotlin.native.runtime.NativeRuntimeApi::class)
    actual fun afterPublication() {
        // Coalesce requests outside the cache lock and respect a manually tuned heap.
        if (collectionPending.load() == NO_COLLECTION) return
        requestCollection()
    }

    @OptIn(ExperimentalStdlibApi::class, kotlin.native.runtime.NativeRuntimeApi::class)
    @RetainNativeEntry @NoNativeInline
    private fun requestCollection() {
        val request = collectionPending.exchange(NO_COLLECTION)
        if (request == NO_COLLECTION || !GC.autotune) return
        if (request == BACKLOG_COLLECTION || GC.lastGCInfo == null) GC.schedule()
    }

    actual fun remove(key: Long): EventSourceCache.CacheEntry? = entries.remove(key)

    actual fun drain(): List<EventSourceCache.CacheEntry> {
        val snapshot = buildList(entries.size) { entries.forEachValue { add(it) } }
        entries.clear()
        publications = 0
        collectionPending.store(NO_COLLECTION)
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

// Only current entries belong to a sweep. Walk backwards so a tail moved
// into a hole has already been visited or arrived after this snapshot.
private fun nextSweepIndex(cursor: Int, size: Int): Int =
    if (cursor == 0 || cursor > size) size - 1 else cursor - 1

private inline fun <E> ArrayList<E>.unlinkSweepSlot(index: Int, moved: (E) -> Unit) {
    val tail = removeAt(lastIndex)
    if (index != size) {
        this[index] = tail
        moved(tail)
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
            install(WeakValueCacheEntry(key, value), delegate[key])
        }

    internal actual fun publishIfAbsent(
        key: K, candidate: V, publication: AtomicReference<WeakValueCacheReference<K, V>?>,
    ): V? = lock.withLock {
        if (!gcReclamationEnabled) sweepOneEntry()
        val existing = delegate[key]
        existing?.get()?.let {
            publication.store(existing)
            return@withLock it
        }
        publication.store(install(WeakValueCacheEntry(key, candidate), existing))
        null
    }

    private fun install(
        entry: WeakValueCacheEntry<K, V>, existing: WeakValueCacheEntry<K, V>?,
    ): WeakValueCacheEntry<K, V> {
        // LinkedHashMap.put retains the first equal key. Release that
        // key when a different projection publishes a replacement.
        if (existing != null && existing.key !== entry.key) removeCurrent(existing)
        val previous = delegate.put(entry.key, entry)
        entry.index = previous?.index ?: entries.size
        if (previous == null) entries.add(entry) else entries[entry.index] = entry
        if (gcReclamationEnabled) armGcCleanup()
        return entry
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
        entries.unlinkSweepSlot(entry.index) { it.index = entry.index }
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
        sweepCursor = nextSweepIndex(sweepCursor, entries.size)
        val entry = entries[sweepCursor]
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
    private var entries = arrayListOf<NativeWeakKeyStateEntry<K, V>>()
    private var sweepCursor = 0
    private var gcReclamationEnabled = false
    private var gcCleanupArmed = false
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
                    it.index = entries.size
                    entries.add(it)
                    if (gcReclamationEnabled && !gcCleanupArmed) {
                        gcCleanupArmed = true
                        WeakCacheCleanup(
                            this@WeakKeyStateMap,
                            WeakKeyStateMap<K, V>::collectDeadEntriesAfterGc,
                        ).schedule()
                    }
                }
        },
    )

    internal actual fun enableGcReclamation() = lock.withLock {
        check(entries.isEmpty()) { "Configure GC reclamation before inserting identity entries." }
        gcReclamationEnabled = true
        cooperativeSweepRequest = kotlin.concurrent.atomics.AtomicInt(0)
    }

    private fun collectDeadEntriesAfterGc(action: NativePostGcAction) {
        if (!lock.tryEnter()) {
            postponeGcCleanup(action)
            return
        }
        var remaining = try {
            cooperativeSweepRequest?.store(0)
            cooperativeSweepRemaining = 0
            sweepCursor = entries.size
            sweepCursor
        } finally {
            lock.exit()
        }
        while (remaining > 0) {
            if (!lock.tryEnter()) {
                postponeGcCleanup(action)
                return
            }
            val pending = try {
                val count = minOf(remaining, 128, entries.size)
                repeat(count) { sweepOneEntry() }
                remaining -= count
                if (entries.isEmpty()) remaining = 0
                core.takeEvictions()
            } finally {
                lock.exit()
            }
            if (pending != null) {
                try {
                    releaseAfterCollection(pending)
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
            if (entries.isEmpty()) {
                entries = arrayListOf()
                sweepCursor = 0
                gcCleanupArmed = false
            } else {
                action.schedule()
            }
        } finally {
            lock.exit()
        }
    }

    private inline fun <T> mutate(action: () -> T): T {
        var evicted: WeakKeyStateEntry<K, V>? = null
        var primary: Throwable? = null
        try {
            return lock.withLock {
                try { action() } finally { evicted = core.takeEvictions() }
            }
        } catch (failure: Throwable) {
            primary = failure
            throw failure
        } finally {
            evicted?.releaseEvictedValues(onValueEvicted, primary)
        }
    }

    actual operator fun get(key: K): V? {
        assistGcCleanup()
        val hash = key.identityHashCode()
        return core.fastValue(key, hash) ?: slowValue(key, hash, null)
    }

    actual fun getOrPut(key: K, defaultValue: () -> V): V {
        assistGcCleanup()
        val hash = key.identityHashCode()
        return core.fastValue(key, hash) ?: slowValue(key, hash, defaultValue)!!
    }

    private fun slowValue(key: K, hash: Int, defaultValue: (() -> V)?): V? =
        mutate {
            if (!gcReclamationEnabled) sweepOneEntry()
            core.value(key, hash, defaultValue)
        }

    actual fun remove(key: K): V? = removeValue(key, null)

    actual fun remove(key: K, value: V): Boolean = removeValue(key, value) != null

    private fun removeValue(key: K, expected: V?): V? {
        assistGcCleanup()
        return mutate {
            if (!gcReclamationEnabled) sweepOneEntry()
            val entry = core.removeEntry(key, key.identityHashCode(), expected) ?: return@mutate null
            unlink(entry as NativeWeakKeyStateEntry<K, V>)
            entry.value
        }
    }

    actual fun clear() {
        mutate {
            core.clear()
            entries = arrayListOf()
            sweepCursor = 0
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
        val pending = try {
            if (core.isCreatingValue) return
            if (request.exchange(0) != 0) {
                sweepCursor = entries.size
                cooperativeSweepRemaining = sweepCursor
            }
            val count = minOf(16, cooperativeSweepRemaining, entries.size)
            repeat(count) { sweepOneEntry() }
            cooperativeSweepRemaining -= count
            if (entries.isEmpty()) cooperativeSweepRemaining = 0
            core.takeEvictions()
        } finally {
            lock.exit()
        }
        if (pending != null) releaseAfterCollection(pending)
    }

    private fun releaseAfterCollection(pending: WeakKeyStateEntry<K, V>) {
        // Never retain the cache itself in a deferred COM release.
        val callback = onValueEvicted
        if (!WaitedFinalizerReleases.deferForTrackingOrWait { pending.releaseEvictedValues(callback) }) {
            pending.releaseEvictedValues(callback)
        }
    }

    private fun unlink(entry: NativeWeakKeyStateEntry<K, V>) {
        entries.unlinkSweepSlot(entry.index) { it.index = entry.index }
    }

    private fun sweepOneEntry() {
        if (entries.isEmpty()) return
        sweepCursor = nextSweepIndex(sweepCursor, entries.size)
        val entry = entries[sweepCursor]
        if (!core.sweep(entry)) unlink(entry)
    }
}

private class NativeWeakKeyStateEntry<K : Any, V : Any>(
    key: K,
    override val value: V,
    override val identityHashCode: Int,
) : WeakKeyStateEntry<K, V> {
    private val key: WeakReferenceImpl = getWeakReferenceImpl(key)
    var index = 0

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

internal actual abstract class PlatformProjectionCleanup actual constructor(target: Any?)

// Native's dynamic value::class allocates a wrapper. Final implementations
// can supply a class literal, while open classes need the runtime type.
internal actual fun ccwImplementationType(value: Any): kotlin.reflect.KClass<*> =
    (value as? WinRTManagedProjectionTypeOwner)?.winRTManagedProjectionImplementationType() ?: value::class
