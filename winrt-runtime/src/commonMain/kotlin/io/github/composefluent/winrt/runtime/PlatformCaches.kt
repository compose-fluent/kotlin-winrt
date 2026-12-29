package io.github.composefluent.winrt.runtime

import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.reflect.KClass

// Only publishers with more than two events or an explicit key need a table.
internal expect class EventIndexTable<V : Any> {
    operator fun set(key: Int, value: V)
}

internal expect fun <V : Any> EventIndexTable<V>.stateAt(index: Int): V?

internal expect fun <V : Any> EventIndexTable<V>.removeAndIsEmpty(index: Int): Boolean

internal expect fun createEventIndex(): EventIndexTable<EventSourceState.CacheReference>

/** Caller holds the event cache lock. Entries retired by an update are closed after unlocking. */
internal expect class EventPublisherTable() {
    operator fun get(key: Long): EventSourceCache.CacheEntry?
    fun put(key: Long, value: EventSourceCache.CacheEntry): EventSourceCache.CacheEntry?
    // Called after the cache lock is released. Must not touch the mutable table.
    fun afterPublication()
    fun remove(key: Long): EventSourceCache.CacheEntry?
    fun drain(): List<EventSourceCache.CacheEntry>
}

/** One resolution cache for managed names and the borrowed UTF-16 view of an ABI TypeName. */
internal expect class TypeNameLookupCache(resolve: (String) -> KClass<*>?) {
    fun get(name: String): KClass<*>?
    fun getAbiName(handle: RawAddress): KClass<*>?
    fun clear()
}

expect class ConcurrentCacheMap<K, V>() {
    internal constructor(initialCapacity: Int)

    operator fun get(key: K): V?

    operator fun set(
        key: K,
        value: V,
    )

    fun putIfAbsent(
        key: K,
        value: V,
    ): V?

    fun remove(key: K): V?

    fun containsKey(key: K): Boolean

    fun computeIfAbsent(
        key: K,
        defaultValue: (K) -> V,
    ): V

    fun compute(
        key: K,
        remapping: (K, V?) -> V?,
    ): V?

    fun clear()

    val size: Int
    val values: Collection<V>
    val entries: Set<Map.Entry<K, V>>
}

expect class ConcurrentCacheSet<T>() {
    fun add(value: T): Boolean

    operator fun contains(value: T): Boolean

    fun clear()
}

/**
 * Weak-value storage with lookup-local reads. Targets reclaim stale entries through
 * GC notifications or mutations; a read only validates and removes its requested key.
 */
internal interface WeakValueCacheReference<out K, out V : Any> {
    val key: K

    fun get(): V?
}

/** Reads a cache-owned weak reference at a target hot path without changing its lifetime semantics. */
internal expect inline fun <K, V : Any> WeakValueCacheReference<K, V>.getHotValue(): V?

expect class WeakValueCache<K, V : Any>() {
    /**
     * Enables collection-driven maintenance for runtime-owned immutable identity keys.
     * Configure before insertion; key hashing/equality must be safe on the finalizer thread.
     */
    internal fun enableGcReclamation()

    operator fun get(key: K): V?

    @OptIn(ExperimentalAtomicApi::class)
    internal fun readValue(key: K, publication: AtomicReference<WeakValueCacheReference<K, V>?>): V?

    /** Installs a candidate for an immutable identity key, or returns the
     * current live value for validation after the cache lock has been released. */
    @OptIn(ExperimentalAtomicApi::class)
    internal fun publishIfAbsent(key: K, candidate: V, publication: AtomicReference<WeakValueCacheReference<K, V>?>): V?

    internal fun removeIfSame(key: K, expected: V): Boolean

    internal fun reference(key: K): WeakValueCacheReference<K, V>?

    operator fun set(
        key: K,
        value: V,
    )

    internal fun put(
        key: K,
        value: V,
    ): WeakValueCacheReference<K, V>

    fun remove(key: K): V?

    fun clear()

    internal val size: Int
}

internal interface WeakKeyStateEntry<K : Any, V : Any> {
    val value: V

    val identityHashCode: Int

    var bucketNext: WeakKeyStateEntry<K, V>?

    fun keyOrNull(): K?
}

internal interface WeakKeyStateEntryFactory<K : Any, V : Any> {
    fun create(
        key: K,
        value: V,
        identityHashCode: Int,
    ): WeakKeyStateEntry<K, V>
}

/**
 * Shared weak-identity bucket storage. Targets own only weak-reference notification and locking.
 */
@OptIn(ExperimentalAtomicApi::class)
internal class WeakKeyStateMapCore<K : Any, V : Any>(
    private val entryFactory: WeakKeyStateEntryFactory<K, V>,
) {
    private var buckets = weakKeyStateBuckets<K, V>(weakKeyStateInitialCapacity)
    private var entryCount = 0
    private val lastEntry = AtomicReference<WeakKeyStateEntry<K, V>?>(null)
    private var firstEviction: WeakKeyStateEntry<K, V>? = null
    private var lastEviction: WeakKeyStateEntry<K, V>? = null
    private var factoryDepth = 0
    val isCreatingValue: Boolean get() = factoryDepth != 0

    // Only detached entries use their links for pending releases. This keeps
    // removal allocation-free and preserves the order of a clear or GC batch.
    private fun retire(entry: WeakKeyStateEntry<K, V>) {
        entry.bucketNext = null
        val tail = lastEviction
        if (tail == null) firstEviction = entry else tail.bucketNext = entry
        lastEviction = entry
    }

    // Called under the table lock. A reentrant factory still owns the outer
    // lock and must take its nested releases when the factory unwinds.
    fun takeEvictions(): WeakKeyStateEntry<K, V>? {
        val first = firstEviction ?: return null
        if (factoryDepth != 0) return null
        firstEviction = null
        lastEviction = null
        return first
    }

    fun fastValue(
        key: K,
        identityHashCode: Int,
    ): V? {
        val entry = lastEntry.load() ?: return null
        return if (entry.matches(key, identityHashCode)) entry.value else null
    }

    fun value(
        key: K,
        identityHashCode: Int,
        defaultValue: (() -> V)?,
    ): V? {
        findEntry(key, identityHashCode)?.let { entry ->
            lastEntry.store(entry)
            return entry.value
        }

        if (defaultValue == null) return null
        factoryDepth++
        val value = try { defaultValue() } finally { factoryDepth-- }
        ensureInsertCapacity()
        val entry = entryFactory.create(key, value, identityHashCode)
        val bucketIndex = bucketIndex(identityHashCode, buckets.size)
        entry.bucketNext = buckets[bucketIndex]
        buckets[bucketIndex] = entry
        entryCount += 1
        lastEntry.store(entry)
        return value
    }

    fun removeEntry(
        key: K,
        identityHashCode: Int,
        expectedValue: V?,
    ): WeakKeyStateEntry<K, V>? {
        val bucketIndex = bucketIndex(identityHashCode, buckets.size)
        var previous: WeakKeyStateEntry<K, V>? = null
        var entry = buckets[bucketIndex]
        while (entry != null) {
            if (
                entry.matches(key, identityHashCode) &&
                (expectedValue == null || entry.value === expectedValue)
            ) {
                unlink(bucketIndex, previous, entry)
                return entry
            }
            previous = entry
            entry = entry.bucketNext
        }
        return null
    }

    /** Returns true only when [entry] is still present and its key is live. */
    fun sweep(entry: WeakKeyStateEntry<K, V>): Boolean {
        val bucketIndex = bucketIndex(entry.identityHashCode, buckets.size)
        var previous: WeakKeyStateEntry<K, V>? = null
        var candidate = buckets[bucketIndex]
        while (candidate != null) {
            if (candidate === entry) {
                if (candidate.keyOrNull() != null) {
                    return true
                }
                unlink(bucketIndex, previous, candidate)
                return false
            }
            previous = candidate
            candidate = candidate.bucketNext
        }
        return false
    }

    fun clear() {
        lastEntry.store(null)
        buckets.forEachIndexed { index, first ->
            var entry = first
            while (entry != null) {
                val next = entry.bucketNext
                retire(entry)
                entry = next
            }
            buckets[index] = null
        }
        entryCount = 0
        if (buckets.size > weakKeyStateInitialCapacity) {
            buckets = weakKeyStateBuckets(weakKeyStateInitialCapacity)
        }
    }

    private fun findEntry(
        key: K,
        identityHashCode: Int,
    ): WeakKeyStateEntry<K, V>? {
        var entry = buckets[bucketIndex(identityHashCode, buckets.size)]
        while (entry != null) {
            if (entry.matches(key, identityHashCode)) {
                return entry
            }
            entry = entry.bucketNext
        }
        return null
    }

    private fun unlink(
        bucketIndex: Int,
        previous: WeakKeyStateEntry<K, V>?,
        entry: WeakKeyStateEntry<K, V>,
    ) {
        val next = entry.bucketNext
        if (previous == null) {
            buckets[bucketIndex] = next
        } else {
            previous.bucketNext = next
        }
        retire(entry)
        entryCount -= 1
        lastEntry.compareAndSet(entry, null)
        if (entryCount == 0 && buckets.size > weakKeyStateInitialCapacity) {
            buckets = weakKeyStateBuckets(weakKeyStateInitialCapacity)
        } else if (buckets.size > weakKeyStateInitialCapacity && entryCount <= buckets.size / 8) {
            // CLR owns the identity table behind CsWinRT's ComWrappers. Our table must
            // release peak storage even when a few long-lived identities remain. Shrink
            // far below the 3/4 growth threshold to amortize rehashing without oscillation.
            resizeBuckets(buckets.size / 2)
        }
    }

    private fun ensureInsertCapacity() {
        if (
            (entryCount + 1L) * weakKeyStateLoadDenominator <=
            buckets.size.toLong() * weakKeyStateLoadNumerator ||
            buckets.size >= weakKeyStateMaximumCapacity
        ) {
            return
        }

        resizeBuckets(buckets.size shl 1)
    }

    private fun resizeBuckets(capacity: Int) {
        val resized = weakKeyStateBuckets<K, V>(capacity)
        buckets.forEach { first ->
            var entry = first
            while (entry != null) {
                val next = entry.bucketNext
                val bucketIndex = bucketIndex(entry.identityHashCode, resized.size)
                entry.bucketNext = resized[bucketIndex]
                resized[bucketIndex] = entry
                entry = next
            }
        }
        buckets = resized
    }
}

private fun <K : Any, V : Any> WeakKeyStateEntry<K, V>.matches(
    key: K,
    identityHashCode: Int,
): Boolean = this.identityHashCode == identityHashCode && keyOrNull() === key

private fun bucketIndex(
    identityHashCode: Int,
    capacity: Int,
): Int = (identityHashCode xor (identityHashCode ushr 16)) and (capacity - 1)

@Suppress("UNCHECKED_CAST")
private fun <K : Any, V : Any> weakKeyStateBuckets(
    capacity: Int,
): Array<WeakKeyStateEntry<K, V>?> =
    arrayOfNulls<WeakKeyStateEntry<*, *>>(capacity) as Array<WeakKeyStateEntry<K, V>?>

private const val weakKeyStateInitialCapacity = 16
private const val weakKeyStateMaximumCapacity = 1 shl 30
private const val weakKeyStateLoadNumerator = 3
private const val weakKeyStateLoadDenominator = 4

expect class WeakKeyStateMap<K : Any, V : Any>(
    onValueEvicted: (V) -> Unit = {},
) {
    /** Enables idle reclamation for runtime state whose eviction callback is finalizer-safe. */
    internal fun enableGcReclamation()

    operator fun get(key: K): V?

    fun getOrPut(
        key: K,
        defaultValue: () -> V,
    ): V

    fun remove(key: K): V?

    fun remove(
        key: K,
        value: V,
    ): Boolean

    fun clear()
}

internal fun <K : Any, V : Any> WeakKeyStateEntry<K, V>.releaseEvictedValues(
    release: (V) -> Unit, primary: Throwable? = null,
) {
    var failure = primary
    var entry: WeakKeyStateEntry<K, V>? = this
    while (entry != null) {
        val next = entry.bucketNext
        entry.bucketNext = null
        try {
            release(entry.value)
        } catch (error: Throwable) {
            if (failure == null) failure = error else if (failure !== error) failure.addSuppressed(error)
        }
        entry = next
    }
    if (primary == null && failure != null) throw failure
}

class SnapshotList<T> {
    private val lock = PlatformLock()
    private val delegate = mutableListOf<T>()

    fun add(value: T) {
        lock.withLock {
            delegate += value
        }
    }

    fun remove(value: T): Boolean =
        lock.withLock {
            delegate.remove(value)
        }

    fun clear() {
        lock.withLock {
            delegate.clear()
        }
    }

    fun <R : Any> firstNotNullOfOrNull(transform: (T) -> R?): R? =
        toList().firstNotNullOfOrNull(transform)

    fun toList(): List<T> =
        lock.withLock {
            delegate.toList()
        }
}

operator fun <T> SnapshotList<T>.plusAssign(value: T) {
    add(value)
}

/**
 * Creates owner-held cleanup tokens, the Kotlin counterpart of a native-resource finalizer.
 * Keep the token reachable for as long as the resource is in use. Cleanup runs once when
 * the token is closed or collected. The cleanup action must not capture its owner/token.
 * Native cannot attach a finalizer to an arbitrary object; both targets use this contract.
 */
expect class FinalizationHook() {
    fun create(
        cleanup: () -> Unit,
    ): AutoCloseable
}

internal expect fun createComPtrFinalizationRegistration(
    target: Any,
    support: RawComObjectReferenceSupport,
): Any

internal expect fun closeComPtrFinalizationRegistration(
    registration: Any,
    support: RawComObjectReferenceSupport,
)
