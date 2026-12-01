@file:OptIn(
    kotlin.native.concurrent.ObsoleteWorkersApi::class,
    kotlin.concurrent.atomics.ExperimentalAtomicApi::class,
    kotlinx.cinterop.ExperimentalForeignApi::class,
)
@file:Suppress("DEPRECATION")

package io.github.composefluent.winrt.runtime

import kotlin.concurrent.atomics.AtomicInt
import kotlin.native.concurrent.TransferMode
import kotlin.native.concurrent.Worker
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame
import platform.windows.Sleep

// C++/WinRT publishes metadata before lock-free readers use it. This Native
// adaptation also resizes hashed dynamic metadata and retires whole generations.
class NativeMetadataResolutionCacheTest {
    @Test
    fun a_null_first_key_survives_promotion_with_a_colliding_key() {
        val cache = MetadataResolutionCache<CollisionKey?, Any>()
        val first = Any()
        val second = Any()
        assertSame(first, cache.getOrResolve(null) { first })
        assertSame(first, cache.getOrResolve(null) { error("Lost single entry") })
        assertSame(second, cache.getOrResolve(CollisionKey(0)) { second })
        assertSame(first, cache.getOrResolve(null) { error("Lost null key during promotion") })
        assertSame(second, cache.getOrResolve(CollisionKey(0)) { error("Lost equal key") })
    }

    @Test
    fun colliding_entries_remain_visible_while_writers_grow_the_table() {
        val cache = MetadataResolutionCache<CollisionKey, Int>()
        repeat(64) { cache.getOrResolve(CollisionKey(it)) { it } }
        val ready = AtomicInt(0)
        val workers = List(4) { Worker.start() }
        try {
            val futures = workers.mapIndexed { workerIndex, worker ->
                worker.execute(TransferMode.SAFE, { Triple(cache, ready, workerIndex) }) { (shared, gate, index) ->
                    gate.fetchAndAdd(1)
                    awaitValue(gate, 4)
                    val winner = shared.getOrResolve(CollisionKey(-1)) { index }
                    repeat(2048) { offset ->
                        val key = 64 + index * 2048 + offset
                        assertEquals(key, shared.getOrResolve(CollisionKey(key)) { key })
                        val existing = offset and 63
                        assertEquals(existing, shared.getOrResolve(CollisionKey(existing)) { error("Lost old entry") })
                    }
                    winner
                }
            }
            val winners = futures.map { it.result }
            winners.forEach { assertEquals(winners.first(), it) }
            repeat(64 + 4 * 2048) { key ->
                assertEquals(key, cache.getOrResolve(CollisionKey(key)) { error("Lost published entry") })
            }
        } finally {
            workers.forEach { it.requestTermination().result }
        }
    }

    @Test
    fun an_old_inflight_resolver_cannot_publish_into_the_new_generation() {
        val cache = MetadataResolutionCache<String, Any>()
        val gate = AtomicInt(0)
        val old = Any()
        val current = Any()
        val worker = Worker.start()
        try {
            val result = worker.execute(TransferMode.SAFE, { Triple(cache, gate, old) }) { (shared, signal, value) ->
                shared.getOrResolve("type") {
                    signal.store(1)
                    awaitValue(signal, 2)
                    value
                }
            }
            awaitValue(gate, 1)
            cache.invalidate()
            assertSame(current, cache.getOrResolve("type") { current })
            gate.store(2)
            assertSame(old, result.result)
            assertSame(current, cache.getOrResolve("type") { error("Retired generation was published") })
        } finally {
            gate.store(2)
            worker.requestTermination().result
        }
    }
}

private data class CollisionKey(val id: Int) {
    override fun hashCode(): Int = id and 127
}

private fun awaitValue(signal: AtomicInt, expected: Int) {
    repeat(10000) {
        if (signal.load() == expected) return
        Sleep(1u)
    }
    error("Metadata cache concurrency test timed out")
}
