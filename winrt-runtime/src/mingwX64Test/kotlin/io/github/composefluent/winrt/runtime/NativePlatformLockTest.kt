@file:OptIn(
    kotlinx.cinterop.ExperimentalForeignApi::class,
    kotlin.experimental.ExperimentalNativeApi::class,
    kotlin.concurrent.atomics.ExperimentalAtomicApi::class,
    kotlin.native.runtime.NativeRuntimeApi::class,
)
@file:Suppress("DEPRECATION")

package io.github.composefluent.winrt.runtime

import kotlin.concurrent.atomics.AtomicInt
import kotlin.native.concurrent.TransferMode
import kotlin.native.concurrent.Worker
import kotlin.native.runtime.GC
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import platform.windows.Sleep

class NativePlatformLockTest {
    @Test
    fun recursive_lock_and_contended_wait_preserve_gc_progress() {
        // CsWinRT EventSourceCache uses recursive monitors. A Native contender
        // must leave runnable state while blocked, so GC can still finish.
        val state = State()
        val worker = Worker.start()
        try {
            val result = state.lock.withLock {
                assertTrue(state.lock.tryEnter())
                state.lock.exit()
                worker.execute(TransferMode.SAFE, { state }) { shared ->
                    assertFalse(shared.lock.tryEnter())
                    shared.ready.store(1)
                    shared.lock.withLock { ++shared.value }
                }.also {
                    while (state.ready.load() == 0) Sleep(1u)
                    repeat(4) { GC.collect() }
                    assertEquals(0, state.value)
                }
            }
            assertEquals(1, result.result)
        } finally {
            worker.requestTermination().result
        }
    }

    @Test
    fun concurrent_critical_sections_preserve_mutual_exclusion() {
        val state = State()
        val workers = List(3) { Worker.start() }
        try {
            val results = workers.map { worker ->
                worker.execute(TransferMode.SAFE, { state }) { shared ->
                    repeat(10_000) { shared.lock.withLock { shared.value++ } }
                }
            }
            results.forEach { it.result }
            assertEquals(30_000, state.value)
        } finally {
            workers.forEach { it.requestTermination().result }
        }
    }

    private class State {
        val lock = PlatformLock()
        val ready = AtomicInt(0)
        var value = 0
    }
}
