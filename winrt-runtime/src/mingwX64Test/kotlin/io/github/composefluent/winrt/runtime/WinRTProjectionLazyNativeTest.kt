@file:OptIn(
    kotlinx.cinterop.ExperimentalForeignApi::class,
    kotlin.experimental.ExperimentalNativeApi::class,
    kotlin.native.runtime.NativeRuntimeApi::class,
)
@file:Suppress("DEPRECATION")

package io.github.composefluent.winrt.runtime

import kotlinx.atomicfu.atomic
import kotlin.native.concurrent.TransferMode
import kotlin.native.concurrent.Worker
import kotlin.native.ref.WeakReference
import kotlin.native.runtime.GC
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import platform.windows.GetTickCount64
import platform.windows.Sleep

class WinRTProjectionLazyNativeTest {
    @Test
    fun concurrent_initializers_publish_one_value_and_allow_gc_progress() {
        // CsWinRT's generated event getter allows competing candidates; publication
        // must retain one winner without holding a lock while user initialization runs.
        val state = ConcurrentState()
        val workers = List(4) { Worker.start() }
        try {
            val results = workers.map { worker ->
                worker.execute(TransferMode.SAFE, { state }) { shared -> shared.value.value }
            }
            val started = GetTickCount64()
            while (state.arrived.value != workers.size) {
                assertTrue(GetTickCount64() - started < 10_000uL, "Initializers did not reach the gate")
                Sleep(1u)
            }
            assertFalse(state.value.isInitialized())
            repeat(3) { GC.collect() }
            state.release.value = true
            val winner = results.first().result
            assertEquals(42, winner.value)
            results.drop(1).forEach { assertSame(winner, it.result) }
            assertSame(winner, state.value.value)
            assertEquals(workers.size, state.arrived.value)
        } finally {
            state.release.value = true
            workers.forEach { it.requestTermination().result }
        }
    }

    @Test
    fun publication_releases_the_initializer_capture() {
        // Exit the creating thread before collecting, so temporary stack roots do
        // not mask whether the live lazy still retains its initializer's capture.
        val worker = Worker.start()
        val retained = try {
            worker.execute(TransferMode.SAFE, { Unit }) {
                val captured = capturedLazy()
                GC.collect()
                assertNotNull(captured.second.get())
                assertEquals(7, captured.first.value)
                captured
            }.result
        } finally {
            worker.requestTermination().result
        }
        repeat(3) { GC.collect() }
        assertEquals(7, retained.first.value)
        assertNull(retained.second.get())
    }

    private class Marker(val value: Int)

    private class ConcurrentState {
        val arrived = atomic(0)
        val release = atomic(false)
        val value = winRTProjectionLazy {
            arrived.incrementAndGet()
            while (!release.value) Sleep(1u)
            Marker(42)
        }
    }

    companion object {
        private fun capturedLazy(): Pair<Lazy<Int>, WeakReference<Marker>> {
            val payload = Marker(7)
            return winRTProjectionLazy { payload.value } to WeakReference(payload)
        }
    }
}
