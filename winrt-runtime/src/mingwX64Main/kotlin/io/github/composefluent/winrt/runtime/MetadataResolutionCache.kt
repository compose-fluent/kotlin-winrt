package io.github.composefluent.winrt.runtime

import kotlin.concurrent.atomics.AtomicArray
import kotlinx.atomicfu.atomic
import kotlin.concurrent.atomics.ExperimentalAtomicApi

/**
 * C++/WinRT's call_factory reads published metadata without taking a map lock.
 * Dynamic Kotlin names still need lookup and late registration; keep that lookup
 * read-only within each generation instead of locking a mutable map on every hit.
 */
@OptIn(ExperimentalAtomicApi::class)
internal actual class MetadataResolutionCache<K, V : Any> actual constructor() {
    private val generation = atomic<Generation<K, V>?>(null)

    internal actual inline fun getOrResolve(key: K, resolve: () -> V?): V? =
        lookup(key, retryIfInvalidated = false) { resolve() ?: return null }

    internal actual inline fun getOrResolveCurrent(key: K, resolve: () -> V): V =
        lookup(key, retryIfInvalidated = true, resolve)

    private inline fun lookup(key: K, retryIfInvalidated: Boolean, resolve: () -> V): V {
        while (true) {
            val entries = currentGeneration()
            entries[key]?.let { return it }
            val resolved = entries.putIfAbsent(key, resolve())
            if (!retryIfInvalidated || isCurrent(entries)) return resolved
        }
    }

    private fun isCurrent(entries: Generation<K, V>): Boolean = generation.value === entries

    private fun currentGeneration(): Generation<K, V> {
        while (true) {
            generation.value?.let { return it }
            val candidate = Generation<K, V>()
            if (generation.compareAndSet(null, candidate)) return candidate
        }
    }

    actual fun invalidate() {
        generation.value = null
    }

    private class Entry<K, V>(val hash: Int, val key: K, val value: V)

    internal class Generation<K, V> {
        private val writer = PlatformLock()
        private val firstEntry = atomic<Entry<K, V>?>(null)
        private val table = atomic<AtomicArray<Entry<K, V>?>?>(null)
        private var count = 0 // Only accessed while holding writer.

        operator fun get(key: K): V? {
            val buckets = table.value ?: run {
                val first = firstEntry.value ?: return null
                return if (first.key === key || first.key == key) first.value else null
            }
            val hash = key.hashCode()
            var index = bucketIndex(hash, buckets.size)
            while (true) {
                val entry = buckets.loadAt(index) ?: return null
                if (entry.hash == hash && entry.key == key) return entry.value
                index = (index + 1) and (buckets.size - 1)
            }
        }

        fun putIfAbsent(key: K, value: V): V = writer.withLock {
            var buckets = table.value
            val hash = key.hashCode()
            if (buckets == null) {
                val first = firstEntry.value
                if (first == null) {
                    firstEntry.value = Entry(hash, key, value)
                    count = 1
                    return@withLock value
                }
                if (first.key == key) return@withLock first.value
                val initial = arrayOfNulls<Entry<K, V>>(16)
                initial[bucketIndex(first.hash, initial.size)] = first
                buckets = AtomicArray(initial)
                // Keep firstEntry available to readers that saw the single-entry generation.
                table.value = buckets
            }
            var index = bucketIndex(hash, buckets.size)
            while (true) {
                val entry = buckets.loadAt(index) ?: break
                if (entry.hash == hash && entry.key == key) return@withLock entry.value
                index = (index + 1) and (buckets.size - 1)
            }
            if (count >= buckets.size - buckets.size / 4) {
                buckets = grow(buckets)
                index = bucketIndex(hash, buckets.size)
                while (buckets.loadAt(index) != null) index = (index + 1) and (buckets.size - 1)
                table.value = buckets
            }
            // A slot is only written once. Readers retain the table; a resize
            // reuses immutable entries without changing an old reader's probes.
            buckets.storeAt(index, Entry(hash, key, value))
            count += 1
            value
        }

        // Multiplicative hashing uses the high bits, avoiding long clusters for
        // names with the same namespace prefix. Tables always have power-of-two sizes.
        private fun bucketIndex(hash: Int, capacity: Int): Int =
            (hash * -1640531527) ushr (capacity.countLeadingZeroBits() + 1)

        private fun grow(previous: AtomicArray<Entry<K, V>?>): AtomicArray<Entry<K, V>?> {
            val replacement = arrayOfNulls<Entry<K, V>>(previous.size * 2)
            for (index in 0 until previous.size) {
                val entry = previous.loadAt(index) ?: continue
                var bucket = bucketIndex(entry.hash, replacement.size)
                while (replacement[bucket] != null) bucket = (bucket + 1) and (replacement.size - 1)
                replacement[bucket] = entry
            }
            return AtomicArray(replacement)
        }
    }
}
