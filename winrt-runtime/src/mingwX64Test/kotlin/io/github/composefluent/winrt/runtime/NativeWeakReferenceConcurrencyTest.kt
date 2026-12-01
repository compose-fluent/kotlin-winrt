@file:OptIn(
    kotlin.experimental.ExperimentalNativeApi::class,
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
import kotlin.test.assertNull
import kotlin.test.assertTrue
import platform.windows.SwitchToThread

class NativeWeakReferenceConcurrencyTest {
    @Test
    fun weak_com_reference_balances_concurrent_abi_owners_in_the_mta() {
        // The generated CsWinRT weak COM object has a single thread-safe IUnknown count.
        RuntimeScope.initializeMultithreaded().use {
            val target = Any()
            ComWrappersSupport.createCCWForObject(target, IID.IInspectable).use { owner ->
                checkNotNull(owner.tryGetWeakReference()).use { weak ->
                    val address = weak.pointer.asRawAddress().value
                    val workers = List(4) { Worker.start() }
                    try {
                        val jobs = workers.map { worker ->
                            worker.execute(TransferMode.SAFE, { address }) { bits ->
                                RuntimeScope.initializeMultithreaded().use {
                                    val pointer = RawAddress(bits)
                                    repeat(1_000) { index ->
                                        assertTrue(WinRTPlatformApi.addRefRaw(pointer) >= 2u)
                                        try {
                                            if (index % 8 == 0) SwitchToThread()
                                        } finally {
                                            assertTrue(WinRTPlatformApi.releaseRaw(pointer) >= 1u)
                                        }
                                    }
                                }
                            }
                        }
                        jobs.forEach { it.result }
                        val finalCount = WinRTPlatformApi.addRefRaw(weak.pointer.asRawAddress())
                        WinRTPlatformApi.releaseRaw(weak.pointer.asRawAddress())
                        assertEquals(2u, finalCount)
                    } finally {
                        workers.forEach { it.requestTermination().result }
                    }
                    winRTKeepAlive(target)
                }
            }
        }
    }

    @Test
    fun concurrent_first_use_of_weak_reference_lock_is_mutually_exclusive() {
        // CsWinRT 3 uses platform weak storage. Kotlin's native fallback requires
        // serialized retargeting, including simultaneous first use of the owner lock.
        val reference = WeakReference<Any>()
        val targets = Array(4) { Any() }
        val ready = AtomicInt(0)
        val active = AtomicInt(0)
        val workers = List(4) { Worker.start() }
        try {
            val jobs = workers.mapIndexed { index, worker ->
                worker.execute(TransferMode.SAFE, { StressState(reference, targets, ready, index, active) }) { shared ->
                    shared.ready.fetchAndAdd(1)
                    while (shared.ready.load() != shared.targets.size) SwitchToThread()
                    repeat(1_000) { iteration ->
                        // Weak storage alone is thread-safe, so also verify that first-use
                        // publication cannot give different workers independent owner locks.
                        shared.reference.withTargetAccess {
                            val previouslyActive = shared.active.fetchAndAdd(1)
                            try {
                                assertEquals(0, previouslyActive)
                                SwitchToThread()
                            } finally {
                                shared.active.fetchAndAdd(-1)
                            }
                        }
                        shared.reference.setTarget(if (iteration % 4 == 0) null else shared.targets[shared.index])
                        val resolved = shared.reference.tryGetTarget()
                        assertTrue(resolved == null || shared.targets.any { it === resolved })
                    }
                }
            }
            jobs.forEach { it.result }
            reference.setTarget(null)
            assertNull(reference.tryGetTarget())
        } finally {
            workers.forEach { it.requestTermination().result }
        }
    }

    @Test
    fun reentrant_weak_owner_keeps_its_gate_independent_of_the_next_owner() {
        // Resolve may synchronously reenter setTarget. The recursive gate then
        // belongs to this weak owner even after its original caller has left.
        val first = WeakReference<Any>()
        first.withTargetAccess { first.withTargetAccess { first.setTarget(null) } }
        val second = WeakReference<Any>()
        val acquired = AtomicInt(0)
        val worker = Worker.start()
        try {
            second.withTargetAccess {
                val job = worker.execute(TransferMode.SAFE, { first to acquired }) { (owner, flag) ->
                    owner.withTargetAccess { flag.store(1) }
                }
                val start = kotlin.time.TimeSource.Monotonic.markNow()
                while (acquired.load() == 0 && start.elapsedNow().inWholeSeconds < 10) SwitchToThread()
                assertEquals(1, acquired.load())
                job.result
            }
        } finally {
            worker.requestTermination().result
        }
    }

    private class StressState(
        val reference: WeakReference<Any>,
        val targets: Array<Any>,
        val ready: AtomicInt,
        val index: Int,
        val active: AtomicInt,
    )
}
