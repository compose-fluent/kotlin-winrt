package io.github.composefluent.winrt.runtime

import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi

/**
 * CsWinRT's type-name/marshalling-info caches assume registered metadata is stable.
 * Kotlin also supports later registration: retire the map so an in-flight resolver
 * cannot publish an older descriptor into the generation used by subsequent calls.
 * Allocate lazily, since registration may invalidate many times before any lookup.
 */
@OptIn(ExperimentalAtomicApi::class)
internal actual class MetadataResolutionCache<K, V : Any> actual constructor() {
    private val generation = AtomicReference<ConcurrentCacheMap<K, V>?>(null)

    internal actual inline fun getOrResolve(key: K, resolve: () -> V?): V? =
        lookup(key, retryIfInvalidated = false) { resolve() ?: return null }

    internal actual inline fun getOrResolveCurrent(key: K, resolve: () -> V): V =
        lookup(key, retryIfInvalidated = true, resolve)

    private inline fun lookup(key: K, retryIfInvalidated: Boolean, resolve: () -> V): V {
        while (true) {
            val entries = currentGeneration()
            entries[key]?.let { return it }
            val candidate = resolve()
            val resolved = entries.putIfAbsent(key, candidate) ?: candidate
            if (!retryIfInvalidated || generation.load() === entries) return resolved
        }
    }

    private fun currentGeneration(): ConcurrentCacheMap<K, V> {
        while (true) {
            generation.load()?.let { return it }
            val candidate = ConcurrentCacheMap<K, V>()
            if (generation.compareAndSet(null, candidate)) return candidate
        }
    }

    actual fun invalidate() {
        generation.store(null)
    }
}
