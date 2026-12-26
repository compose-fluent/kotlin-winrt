package io.github.composefluent.winrt.runtime

import java.util.concurrent.Callable
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class JvmWeakReferenceConcurrencyTest {
    @Test
    fun overlappingWeakObserversOwnIndependentCounts() {
        if (!PlatformRuntime.isWindows) return
        val target = Any()
        val bridge = JvmNativeBridge.isAvailable
        val before = if (bridge) CompactWeakHandles.live else 0
        val slot = if (bridge) JvmWeakReferenceSlot(target) else null
        val ready = CyclicBarrier(4)
        val acquired = CyclicBarrier(4)
        val executor = Executors.newFixedThreadPool(4)
        try {
            val jobs = List(4) {
                executor.submit(Callable {
                    ready.await(10, TimeUnit.SECONDS)
                    val pointer = slot?.tryAcquire()?.takeUnless { it == RawAddress.Null }
                        ?: createManagedWeakReferencePointer(target)
                    try {
                        acquired.await(10, TimeUnit.SECONDS)
                        assertEquals(pointer, tryQueryComInterface(pointer, IID.IWeakReference))
                        disposeComAbi(pointer)
                        pointer
                    } finally {
                        disposeComAbi(pointer)
                    }
                })
            }
            val pointers = jobs.map { it.get(30, TimeUnit.SECONDS) }
            assertEquals(4, pointers.distinct().size)
            if (slot != null) {
                val reused = slot.tryAcquire()
                assertTrue(reused in pointers)
                assertEquals(0u, WinRTPlatformApi.releaseRaw(reused))
            }
        } finally {
            executor.shutdownNow()
            slot?.close()
            java.lang.ref.Reference.reachabilityFence(target)
        }
        if (bridge) assertTrue(CompactWeakHandles.live <= before)
    }

    @Test
    fun concurrent_first_use_of_weak_reference_lock_is_mutually_exclusive() {
        // Same platform-weak-storage and atomic owner-retargeting contract as Native;
        // both targets serialize concurrent mutation and allow reentry.
        val reference = WeakReference<Any>()
        val targets = Array(4) { Any() }
        val ready = CyclicBarrier(4)
        val active = AtomicInteger()
        val executor = Executors.newFixedThreadPool(4)
        try {
            val jobs = targets.map { target ->
                executor.submit(Callable {
                    ready.await(10, TimeUnit.SECONDS)
                    repeat(1_000) { iteration ->
                        // Check mutual exclusion explicitly; concurrent weak reads alone
                        // would not detect accidentally publishing multiple owner locks.
                        reference.withTargetAccess {
                            val previouslyActive = active.getAndIncrement()
                            try {
                                assertEquals(0, previouslyActive)
                                Thread.yield()
                            } finally {
                                active.decrementAndGet()
                            }
                        }
                        reference.setTarget(if (iteration % 4 == 0) null else target)
                        val resolved = reference.tryGetTarget()
                        assertTrue(resolved == null || targets.any { it === resolved })
                    }
                })
            }
            jobs.forEach { it.get(30, TimeUnit.SECONDS) }
            reference.setTarget(null)
            assertNull(reference.tryGetTarget())
        } finally {
            executor.shutdownNow()
        }
    }
}
