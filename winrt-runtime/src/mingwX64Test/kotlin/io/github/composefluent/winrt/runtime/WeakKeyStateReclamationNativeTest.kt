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
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class WeakKeyStateReclamationNativeTest {
    @Test
    fun explicitly_removed_values_are_collectible_without_cache_traffic() {
        val cache = WeakKeyStateMap<Any, Any>()
        val keys = List(257) { Any() }
        fun discardValues(): List<WeakReference<Any>> {
            val values = keys.map { key -> cache.getOrPut(key) { Any() } }
            for (index in keys.indices step 2) assertSame(values[index], cache.remove(keys[index]))
            for (index in 1 until keys.size step 2) assertTrue(cache.remove(keys[index], values[index]))
            return values.map { WeakReference(it) }
        }

        val retired = discardValues()
        // Neither a post-GC notification nor a subsequent cache operation can
        // unlink a stale sweep entry for this ordinary, now idle map.
        repeat(4) { GC.collect() }
        retired.forEach { assertNull(it.get()) }
        winRTKeepAlive(cache)
        winRTKeepAlive(keys)
    }

    @Test
    fun only_collection_releases_are_deferred_while_waiting() {
        val releases = AtomicInt(0)
        val cache = WeakKeyStateMap<Any, Int> { releases.fetchAndAdd(it) }
        cache.enableGcReclamation()
        val live = Any()
        cache.getOrPut(live) { 1 }
        fun abandonOwners() {
            repeat(257) { cache.getOrPut(Any()) { 2 } }
        }

        WaitedFinalizerReleases.runAfter {
            abandonOwners()
            repeat(3) { GC.collect() }
            assertEquals(0, releases.load())
            assertEquals(1, cache.remove(live))
            assertEquals(1, releases.load())
        }
        assertEquals(1 + 257 * 2, releases.load())
        winRTKeepAlive(cache)
        winRTKeepAlive(live)
    }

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
