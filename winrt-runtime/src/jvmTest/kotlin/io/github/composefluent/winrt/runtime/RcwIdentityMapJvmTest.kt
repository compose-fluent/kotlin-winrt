package io.github.composefluent.winrt.runtime

import java.lang.ref.Reference
import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class RcwIdentityMapJvmTest {
    @Test
    fun boundary_keys_and_colliding_slots_survive_removal_and_republication() {
        val map = RcwIdentityMap()
        val readers = RcwIdentityReaders()
        val collisions = generateSequence(1L) { it + 1 }.filter {
            val hash = rcwIdentityHash(it)
            hash ushr 60 == 0L && (hash ushr 28) and 15L == 0L
        }.take(8).toList()
        val keys = listOf(0L, -1L, Long.MIN_VALUE, Long.MAX_VALUE) + collisions
        val values = keys.associateWith { Any() }
        for ((key, value) in values) map.put(key, value)
        val old = requireNotNull(map.reference(0L))
        assertSame(values[0L], map.remove(0L))
        assertNull(map.reference(0L))
        for (key in keys.drop(1)) assertSame(values[key], map.readValue(key, readers))
        val replacement = Any()
        map.put(0L, replacement)
        old.reclaim()
        assertSame(replacement, map.reference(0L)?.get())
        assertEquals(keys.size, map.size)
        Reference.reachabilityFence(values)
    }

    @Test
    fun concurrent_platform_and_virtual_threads_agree_on_winners_during_growth_and_churn() {
        val map = RcwIdentityMap()
        val start = CountDownLatch(1)
        val readers = RcwIdentityReaders()
        val workers = List(32) { id ->
            FutureTask {
                start.await()
                val candidate = Any()
                val winners = Array(2048) { index ->
                    val key = index * 16L
                    val winner = map.compareAndPublish(key, null, candidate, readers) ?: candidate
                    assertSame(winner, map.reference(key)?.get())
                    assertSame(winner, map.lookupValue(key, readers))
                    val temporary = -(id * 2048L + index + 1)
                    map.put(temporary, candidate)
                    assertTrue(map.removeIfSame(temporary, candidate))
                    winner
                }
                winners
            }.also { task ->
                if (id < 8) Thread.ofPlatform().start(task) else Thread.ofVirtual().start(task)
            }
        }
        start.countDown()
        val results = workers.map { it.get(30, TimeUnit.SECONDS) }
        for (result in results) result.forEachIndexed { index, value -> assertSame(results.first()[index], value) }
        assertEquals(2048, map.size)
        Reference.reachabilityFence(results)
    }

    @Test
    fun queue_reclaims_idle_burst_and_releases_large_tables() {
        val map = RcwIdentityMap()
        val initial = map.capacity
        fun burst() {
            val target = Any()
            repeat(32768) { map.put(it.toLong(), target) }
            assertEquals(32768, map.size)
            assertTrue(map.capacity > 16 * 1024)
            Reference.reachabilityFence(target)
        }
        burst()
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (map.size != 0 && System.nanoTime() < deadline) {
            System.gc()
            Thread.sleep(50)
        }
        assertEquals(0, map.size)
        assertEquals(initial, map.capacity)
    }
}
