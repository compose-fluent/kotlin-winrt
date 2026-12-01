@file:OptIn(
    kotlin.experimental.ExperimentalNativeApi::class,
    kotlin.native.runtime.NativeRuntimeApi::class,
    kotlin.native.concurrent.ObsoleteWorkersApi::class,
    kotlin.concurrent.atomics.ExperimentalAtomicApi::class,
    kotlin.native.internal.InternalForKotlinNative::class,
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
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame

// C++/WinRT base.h implements_delegate destroys the capture only at final
// Release. Recycling its Kotlin bridge must preserve that ownership contract,
// including escaped references, and must not resurrect an old managed identity.
class ScopedDelegateHostReuseNativeTest {
    @Test
    fun stale_cache_reader_cannot_acquire_a_host_reused_for_another_target() = withFactory { factory ->
        val first = Target(factory)
        val old = acquire(first)
        release(old)
        assertNull(first.cachedDelegateCcw)
        assertEquals(0, old.currentReferenceCount())
        val second = Target(factory)
        val reused = acquire(second)
        try {
            assertSame(old, reused)
            assertEquals(RawAddress.Null, old.tryAcquirePrimaryReference(first))
            assertSame(second, winRTProjectionInboundManagedValue(reused.initialPrimaryReference().value))
            assertEquals(1, reused.currentReferenceCount())
        } finally {
            release(reused)
        }
    }

    @Test
    fun escaped_native_reference_keeps_its_original_target_and_excludes_reuse() = withFactory { factory ->
        val first = Target(factory)
        val owned = acquire(first)
        val pointer = owned.initialPrimaryReference()
        WinRTPlatformApi.addRefRaw(pointer)
        release(owned)
        val another = acquire(Target(factory))
        try {
            assertNotSame(owned, another)
            repeat(3) { GC.collect() }
            assertSame(first, winRTProjectionInboundManagedValue(pointer.value))
        } finally {
            release(another)
            WinRTPlatformApi.releaseRaw(pointer)
        }
        assertNull(first.cachedDelegateCcw)
        assertEquals(0, owned.currentReferenceCount())
    }

    @Test
    fun tracker_ownership_after_reuse_rejects_old_target_even_after_native_unpin() = withFactory { factory ->
        val original = Target(factory)
        val old = acquire(original)
        release(old)
        val current = Target(factory)
        val reused = acquire(current)
        assertSame(old, reused)
        assertEquals(1, reused.addTrackerReference())
        reused.setTrackerPeg(true)
        release(reused)
        val other = acquire(Target(factory))
        try {
            assertNotSame(reused, other)
            repeat(3) { GC.collect() }
            assertEquals(RawAddress.Null, old.tryAcquirePrimaryReference(original))
            val retained = reused.tryAcquirePrimaryReference(current)
            assertEquals(reused.initialPrimaryReference(), retained)
            assertSame(current, winRTProjectionInboundManagedValue(retained.value))
            WinRTPlatformApi.releaseRaw(retained)
        } finally {
            release(other)
            reused.setTrackerPeg(false)
            assertEquals(0, reused.releaseTrackerReference())
        }
        assertNull(current.cachedDelegateCcw)
    }

    @Test
    fun managed_weak_reference_resolves_original_target_after_bridge_reuse() = withFactory { factory ->
        val original = Target(factory)
        val old = acquire(original)
        WeakReferenceReference(createManagedWeakReferencePointer(original)).use { weak ->
            release(old)
            val replacement = Target(factory)
            val reused = acquire(replacement)
            try {
                assertSame(old, reused)
                repeat(3) { GC.collect() }
                assertNotNull(weak.resolve(IID.IUnknown)).use { resolved ->
                    assertSame(original, winRTProjectionInboundManagedValue(resolved.pointer.asRawAddress().value))
                }
                assertSame(replacement, reused.managedValue)
            } finally {
                release(reused)
            }
        }
    }

    @Test
    fun idle_thread_roots_no_capture_and_thread_termination_releases_the_bridge() = withFactory { factory ->
        val worker = Worker.start()
        val weak = worker.execute(TransferMode.SAFE, { factory }) { prepared ->
            releaseOnWorker(prepared)
        }.result
        try {
            repeat(8) { GC.collect() }
            assertNull(weak.second.get())
            assertWeaklyAlive(weak.first)
        } finally {
            worker.requestTermination().result
            waitWorkerTermination(worker)
        }
        repeat(16) { GC.collect() }
        assertNull(weak.first.get())
    }

    @Test
    fun simultaneous_calls_and_gc_preserve_each_acquired_target() = withFactory { factory ->
        val targets = List(2) { Target(factory) }
        val ready = AtomicInt(0)
        val workers = List(4) { Worker.start() }
        try {
            val jobs = workers.mapIndexed { index, worker ->
                worker.execute(TransferMode.SAFE, { Triple(targets, ready, index) }) { (shared, barrier, role) ->
                    barrier.fetchAndAdd(1)
                    while (barrier.load() != 4) Unit
                    repeat(4096) { iteration ->
                        val target = shared[(iteration + role) % shared.size]
                        val token = acquire(target)
                        try {
                            assertSame(target, winRTProjectionInboundManagedValue(token.initialPrimaryReference().value))
                            if (role == 0 && iteration % 512 == 0) GC.collect()
                        } finally {
                            release(token)
                        }
                    }
                }
            }
            jobs.forEach { it.result }
            targets.forEach { assertNull(it.cachedDelegateCcw) }
        } finally {
            workers.forEach { it.requestTermination().result; waitWorkerTermination(it) }
        }
    }

    @Test
    fun simultaneous_publishers_share_one_live_native_identity() = withFactory { factory ->
        // C++/WinRT owns each capture until final Release. Kotlin also promises
        // one live CCW per managed adapter; losing publishers must release their
        // independent candidate without retiring the winning cache entry.
        val targets = List(128) { Target(factory) }
        val addresses = LongArray(targets.size * 4)
        val acquired = AtomicInt(0)
        val failed = AtomicInt(0)
        val workers = List(4) { Worker.start() }
        try {
            val jobs = workers.mapIndexed { role, worker ->
                worker.execute(TransferMode.SAFE, { PublicationRace(targets, addresses, acquired, failed, role) }) { race ->
                    try {
                        race.targets.forEachIndexed { round, target ->
                            val owner = acquire(target)
                            try {
                                race.addresses[round * 4 + race.role] = owner.initialPrimaryReference().value
                                race.acquired.fetchAndAdd(1)
                                while (race.acquired.load() < (round + 1) * 4) check(race.failed.load() == 0)
                                repeat(4) { peer ->
                                    assertEquals(race.addresses[round * 4], race.addresses[round * 4 + peer])
                                }
                                assertSame(target, owner.managedValue)
                                if (race.role == 0 && round % 16 == 0) GC.collect()
                            } finally {
                                release(owner)
                            }
                        }
                    } catch (failure: Throwable) {
                        race.failed.store(1)
                        throw failure
                    }
                }
            }
            jobs.forEach { it.result }
            targets.forEach { assertNull(it.cachedDelegateCcw) }
        } finally {
            workers.forEach { it.requestTermination().result; waitWorkerTermination(it) }
        }
    }

    private class PublicationRace(
        val targets: List<Target>,
        val addresses: LongArray,
        val acquired: AtomicInt,
        val failed: AtomicInt,
        val role: Int,
    )

    @Test
    fun reentrant_calls_and_definition_resets_keep_independent_live_owners() = withFactory { factory ->
        val outerTarget = Target(factory)
        val outer = acquire(outerTarget)
        val inner = acquire(Target(factory))
        assertNotSame(outer, inner)
        release(inner)
        val same = acquire(outerTarget)
        assertSame(outer, same)
        release(same)
        assertSame(outerTarget, outer.managedValue)
        release(outer)
        WinRTDelegateCcwTemplates.clearForTests()
        val afterReset = acquire(Target(factory))
        try {
            assertNotSame(outer, afterReset)
        } finally {
            release(afterReset)
        }
    }

    private class Target(private val factory: WinRTDelegateFactory) : WinRTManagedDelegateStorage(), WinRTProjectedDelegate {
        override val delegateCcwFactory: WinRTDelegateFactory get() = factory
        override fun createWinRTDelegateHandle(): WinRTDelegateHandle = factory.create(this)
    }

    private companion object {
        // Keep the temporary strong result off the frame that subsequently
        // tests collection; Native debug root slots can live until frame exit.
        fun assertWeaklyAlive(reference: WeakReference<*>) {
            assertNotNull(reference.get())
        }

        fun acquire(target: WinRTProjectedDelegate): WinRTInspectableComObject =
            checkNotNull(MarshalDelegate.tryAcquireLocalCallReference(target))

        fun release(host: WinRTInspectableComObject) = MarshalDelegate.disposeLocalCallReference(host)

        fun releaseOnWorker(factory: WinRTDelegateFactory): Pair<WeakReference<WinRTInspectableComObject>, WeakReference<Target>> {
            val target = Target(factory)
            val host = acquire(target)
            release(host)
            return WeakReference(host) to WeakReference(target)
        }

        fun withFactory(body: (WinRTDelegateFactory) -> Unit) {
            val descriptor = WinRTDelegateDescriptor(Guid("5c906a12-e753-4838-a5de-a27521799508"), emptyList())
            ComAbiInteropBridge.createRawWordComMethodCallback(descriptor.functionSignature) { _, _, _, _, _, _, _ ->
                KnownHResults.S_OK.value
            }.use { entry ->
                try {
                    body(WinRTDelegateBridge.prepareDelegateStatic(descriptor, entry.pointer))
                } finally {
                    WinRTDelegateCcwTemplates.clearForTests()
                }
            }
        }
    }
}
