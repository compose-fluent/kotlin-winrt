@file:OptIn(
    kotlin.experimental.ExperimentalNativeApi::class,
    kotlin.native.internal.InternalForKotlinNative::class,
    kotlin.native.concurrent.ObsoleteWorkersApi::class,
    kotlin.concurrent.atomics.ExperimentalAtomicApi::class,
    kotlin.native.runtime.NativeRuntimeApi::class,
    kotlinx.cinterop.ExperimentalForeignApi::class,
)
@file:Suppress("DEPRECATION", "INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")

package io.github.composefluent.winrt.runtime

import kotlin.concurrent.atomics.AtomicInt
import kotlin.native.concurrent.TransferMode
import kotlin.native.concurrent.Worker
import kotlin.native.concurrent.waitWorkerTermination
import kotlin.native.ref.WeakReference
import kotlin.native.runtime.GC
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import platform.windows.Sleep

// C++/WinRT base.h slim_mutex/event: nonrecursive update locking, no destructor.
// Native additionally requires GC progress while a thread waits on managed storage.
class NativeEventRegistrationLockTest {
    @Test
    fun contended_wait_preserves_gc_progress_and_pinned_storage() {
        val state = State()
        val worker = Worker.start()
        try {
            state.lock.enter()
            val result = try {
                worker.execute(TransferMode.SAFE, { state }) { shared ->
                    assertFalse(shared.lock.tryEnter())
                    shared.ready.store(1)
                    shared.lock.enter()
                    try { ++shared.value } finally { shared.lock.exit() }
                }.also {
                    while (state.ready.load() == 0) Sleep(1u)
                    repeat(4) { GC.collect() }
                    assertEquals(0, state.value)
                }
            } finally { state.lock.exit() }
            assertEquals(1, result.result)
        } finally { worker.requestTermination().result; waitWorkerTermination(worker) }
    }

    @Test
    fun concurrent_updates_preserve_mutual_exclusion() {
        val state = State()
        val workers = List(3) { Worker.start() }
        try {
            val jobs = workers.map { worker ->
                worker.execute(TransferMode.SAFE, { state }) { shared ->
                    repeat(10_000) {
                        shared.lock.enter()
                        try { shared.value++ } finally { shared.lock.exit() }
                    }
                }
            }
            jobs.forEach { it.result }
            assertEquals(30_000, state.value)
        } finally {
            workers.forEach { it.requestTermination().result; waitWorkerTermination(it) }
        }
    }

    @Test
    fun abandoned_lock_has_no_external_gc_root() {
        val worker = Worker.start()
        val weak = try {
            worker.execute(TransferMode.SAFE, { Unit }) {
                val lock = EventRegistrationLock()
                assertTrue(lock.tryEnter())
                lock.exit()
                WeakReference(lock)
            }.result
        } finally { worker.requestTermination().result; waitWorkerTermination(worker) }
        repeat(8) { GC.collect() }
        assertNull(weak.get())
    }

    @OptIn(InternalWinRTApi::class)
    @Test
    fun projected_and_state_locks_return_idle_storage_and_pin_it_for_waiters() {
        val binding = object : WinRTEventBinding<Any>() {
            override fun createEventSourceState(pointer: RawAddress, eventIndex: Int) = error("unused")
            override fun createMarshaler(handler: Any) = error("unused")
        }
        for (projected in listOf(false, true)) {
            var event = WinRTEvent.Projected(Any(), 6, binding, false)
            fun newState() = object : EventSourceState<Any>(RawAddress(1L), 6) {
                override fun createEventInvoke() = Any()
            }
            var state = newState()
            val slot = { if (projected) event.projectedLock() else state.stateLock() }
            val locked: (() -> Unit) -> Unit = { block ->
                if (projected) withProjectedLock(event, block)
                else withStateLock(state, state.getWeakReferenceForCache(), block)
            }
            locked { assertTrue(slot() is EventLockStorage) }
            assertNull(slot())
            locked {
                val storage = slot()
                locked { assertTrue((slot() as SharedSourceLock).storage === storage) }
            }
            assertTrue(slot() is SharedSourceLock)

            event = WinRTEvent.Projected(Any(), 6, binding, false)
            state = newState()
            val worker = Worker.start()
            val entered = AtomicInt(0)
            try {
                val job = worker.execute(TransferMode.SAFE, { locked to entered }) { (lock, flag) ->
                    while (flag.load() == 0) Sleep(1u)
                    lock { flag.store(2) }
                }
                locked {
                    val storage = slot()
                    entered.store(1)
                    var remaining = 5000
                    while (slot() !is SharedSourceLock && remaining-- > 0) Sleep(1u)
                    assertTrue((slot() as SharedSourceLock).storage === storage)
                    locked { assertEquals(1, entered.load()) }
                }
                job.result
                assertEquals(2, entered.load())
                assertTrue(slot() is SharedSourceLock)
            } finally {
                if (entered.load() == 0) entered.store(1)
                worker.requestTermination().result
                waitWorkerTermination(worker)
            }
        }
    }

    private class State {
        val lock = EventRegistrationLock()
        val ready = AtomicInt(0)
        var value = 0
    }
}
