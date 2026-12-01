@file:OptIn(
    kotlin.native.runtime.NativeRuntimeApi::class,
    kotlin.concurrent.atomics.ExperimentalAtomicApi::class,
    kotlin.experimental.ExperimentalNativeApi::class,
)

package io.github.composefluent.winrt.runtime

import kotlin.concurrent.atomics.AtomicInt
import kotlin.native.ref.WeakReference
import kotlin.native.runtime.GC
import kotlin.test.Test
import kotlin.test.assertEquals

class WeakKeyStateReclamationNativeTest {
    @Test
    fun cache_traffic_finishes_gc_cleanup_that_could_not_take_the_identity_lock() {
        // CLR ComWrappers reclaims its weak CCW identity state with the GC. The
        // Native adaptation must make progress when a factory waits for GC while
        // holding the cache lock, without requiring another collection per batch.
        val evicted = AtomicInt(0)
        val cache = WeakKeyStateMap<Any, Int> { evicted.fetchAndAdd(1) }
        cache.enableGcReclamation()
        fun abandonOwners() {
            repeat(128) { index -> cache.getOrPut(Any()) { index } }
        }
        abandonOwners()
        val live = Any()
        assertEquals(-1, cache.getOrPut(live) {
            GC.collect()
            -1
        })
        repeat(16) { assertEquals(-1, cache[live]) }
        assertEquals(128, evicted.load())
        winRTKeepAlive(live)
        winRTKeepAlive(cache)
    }

    @Test
    fun clearing_an_independent_weak_handle_preserves_permanent_cached_keys() {
        // CLR ComWrappers identity is weak independently of user weak handles.
        val evicted = AtomicInt(0)
        val cache = WeakKeyStateMap<Any, String> { evicted.fetchAndAdd(1) }
        cache.enableGcReclamation()
        val otherHandle = WeakReference(Unit)
        cache.getOrPut(Unit) { "permanent" }
        otherHandle.clear()
        repeat(3) { GC.collect() }
        assertEquals(0, evicted.load())
        assertEquals("permanent", cache[Unit])
        assertEquals("permanent", cache.remove(Unit))
        assertEquals(1, evicted.load())
        winRTKeepAlive(cache)
    }

    @Test
    fun collection_from_a_factory_does_not_wait_for_the_identity_lock() {
        // Native adapts the GC-owned CCW identity lifetime of CLR ComWrappers.
        // A factory can allocate/collect while holding the identity-cache lock.
        val evicted = AtomicInt(0)
        val cache = WeakKeyStateMap<Any, String> { evicted.fetchAndAdd(1) }
        cache.enableGcReclamation()
        fun abandonOwner() {
            cache.getOrPut(Any()) { "dead" }
        }
        abandonOwner()
        val live = Any()
        assertEquals("live", cache.getOrPut(live) {
            GC.collect()
            "live"
        })
        repeat(6) { GC.collect() }
        assertEquals(1, evicted.load())
        assertEquals("live", cache[live])
        winRTKeepAlive(cache)
        winRTKeepAlive(live)
    }
}
