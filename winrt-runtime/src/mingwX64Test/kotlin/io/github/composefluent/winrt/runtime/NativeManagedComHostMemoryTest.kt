@file:OptIn(
    kotlin.experimental.ExperimentalNativeApi::class,
    kotlin.native.runtime.NativeRuntimeApi::class,
    kotlin.native.concurrent.ObsoleteWorkersApi::class,
    kotlin.concurrent.atomics.ExperimentalAtomicApi::class,
)
@file:Suppress("DEPRECATION")

package io.github.composefluent.winrt.runtime

import kotlin.native.concurrent.TransferMode
import kotlin.native.concurrent.Worker
import kotlin.native.ref.WeakReference
import kotlin.native.runtime.GC
import kotlin.concurrent.atomics.AtomicInt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class NativeManagedComHostMemoryTest {
    @Test
    fun managed_baseline_release_and_tracker_snapshots_do_not_read_recycled_storage() {
        // CsWinRT's lifecycle gate protects managed operations which do not
        // already own a native reference. Race those operations with the last
        // native owner and reuse its storage on the releasing thread.
        val interfaceId = Guid("c9e4391f-f9d0-4503-b894-850f46e97104")
        val cleaned = AtomicInt(0)
        val hosts = List(2048) {
            host(interfaceId, Any()).also { current ->
                assertEquals(2, current.state.addReference())
                current.addCleanupAction {
                    cleaned.fetchAndAdd(1)
                    host(interfaceId, Any()).use { replacement ->
                        assertEquals(0, current.state.currentReferenceCount())
                        current.state.updateTrackerRoot()
                        assertEquals(0, current.state.releaseBaselineReference())
                        assertEquals(1, replacement.state.currentReferenceCount())
                    }
                }
            }
        }
        val ready = AtomicInt(0)
        val workers = List(4) { Worker.start() }
        try {
            val jobs = workers.mapIndexed { index, worker ->
                worker.execute(TransferMode.SAFE, { Triple(hosts, ready, index) }) { (shared, barrier, role) ->
                    barrier.fetchAndAdd(1)
                    while (barrier.load() != 4) Unit
                    for (current in shared) {
                        when (role) {
                            0 -> current.close()
                            1 -> current.state.releaseReference()
                            else -> repeat(4) {
                                assertTrue(current.state.currentReferenceCount() in 0..2)
                                current.state.updateTrackerRoot()
                            }
                        }
                    }
                }
            }
            jobs.forEach { it.result }
            assertEquals(hosts.size, cleaned.load())
            hosts.forEach { assertEquals(0, it.state.currentReferenceCount()) }
        } finally {
            workers.forEach { it.requestTermination().result }
        }
    }

    @Test
    fun concurrent_delegate_acquisition_and_final_release_preserve_the_target_during_reuse() {
        val descriptor = WinRTDelegateDescriptor(
            Guid("c9e4391f-f9d0-4503-b894-850f46e97103"),
            emptyList(),
        )
        ComAbiInteropBridge.createRawWordComMethodCallback(descriptor.functionSignature) { _, _, _, _, _, _, _ ->
            KnownHResults.S_OK.value
        }.use { entry ->
            val factory = WinRTDelegateBridge.prepareDelegateStatic(descriptor, entry.pointer)
            val targets = List(2) { PreparedDelegate(factory) }
            val ready = AtomicInt(0)
            val workers = List(4) { Worker.start() }
            try {
                val jobs = workers.mapIndexed { index, worker ->
                    worker.execute(TransferMode.SAFE, { Triple(targets, ready, index) }) { (shared, barrier, index) ->
                        barrier.fetchAndAdd(1)
                        while (barrier.load() != 4) Unit
                        repeat(4096) { iteration ->
                            val target = shared[(iteration + index) % shared.size]
                            val pointer = MarshalDelegate.fromProjected(target)
                            try {
                                assertSame(target, winRTProjectionInboundManagedValue(pointer.value))
                                if (index == 0 && iteration % 1024 == 0) GC.collect()
                            } finally {
                                WinRTPlatformApi.releaseRaw(pointer)
                            }
                        }
                    }
                }
                jobs.forEach { it.result }
                targets.forEach { assertNull(it.cachedDelegateCcw) }
            } finally {
                workers.forEach { it.requestTermination().result }
                WinRTDelegateCcwTemplates.clearForTests()
            }
        }
    }

    @Test
    fun reuses_only_returned_storage_with_capacity_for_the_requested_layout() {
        val cache = NativeManagedComHostMemoryCache()
        val first = cache.acquire(64L)
        cache.release(first)
        val reused = cache.acquire(64L)
        assertSame(first, reused)
        val simultaneous = cache.acquire(64L)
        assertNotSame(reused, simultaneous)
        assertNotEquals(reused.pointer, simultaneous.pointer)
        cache.release(reused)
        val differentSize = cache.acquire(128L)
        assertNotEquals(reused.pointer, differentSize.pointer)
        cache.release(differentSize)
        assertFailsWith<IllegalArgumentException> { cache.acquire(-1L) }
        val smaller = cache.acquire(32L)
        assertSame(differentSize, smaller)
        smaller.writeInt64(24L, 1729L)
        assertEquals(1729L, PlatformAbi.readInt64(RawAddress(smaller.pointer.value + 24L)))
        cache.release(smaller)
        cache.release(simultaneous)
        val retained = cache.acquire(64L)
        assertSame(simultaneous, retained)
        cache.release(retained)
    }

    @Test
    fun oversized_storage_does_not_remain_in_the_cache() {
        val cache = NativeManagedComHostMemoryCache()
        val abandoned = releaseLargeAllocation(cache)
        repeat(8) { GC.collect() }
        assertNull(abandoned.get())
        // Keep the cache live across collection; its capacity must remain bounded.
        cache.release(cache.acquire(64L))
    }

    @Test
    fun collecting_a_cache_releases_its_idle_allocation_descriptor() {
        val abandoned = abandonCache()
        repeat(8) { GC.collect() }
        abandoned.forEach { assertNull(it.get()) }
    }

    @Test
    fun thread_exit_releases_actual_thread_local_idle_storage() {
        val worker = Worker.start()
        val abandoned = try {
            worker.execute(TransferMode.SAFE, { Unit }) {
                val allocation = allocateManagedComHostMemory(64L)
                val weak = WeakReference(allocation)
                allocation.close()
                weak
            }.result
        } finally {
            worker.requestTermination().result
        }
        repeat(8) { GC.collect() }
        assertNull(abandoned.get())
    }

    @Test
    fun checked_out_storage_survives_creator_thread_exit() {
        val worker = Worker.start()
        val allocation = try {
            worker.execute(TransferMode.SAFE, { Unit }) {
                allocateManagedComHostMemory(64L).also { it.writeInt64(0L, 42L) }
            }.result
        } finally {
            worker.requestTermination().result
        }
        allocation.use {
            repeat(3) { GC.collect() }
            assertEquals(42L, PlatformAbi.readInt64(it.pointer))
        }
    }

    @Test
    fun reused_host_storage_replaces_interface_identity_and_keeps_old_state_closed() {
        // CsWinRT owns native records until final release. Reusing their storage
        // must not revive an earlier host or preserve its type's QI table/root.
        val worker = Worker.start()
        try {
            worker.execute(TransferMode.SAFE, { Unit }) {
                val firstId = Guid("c9e4391f-f9d0-4503-b894-850f46e97101")
                val secondId = Guid("c9e4391f-f9d0-4503-b894-850f46e97102")
                repeat(128) {
                    val first = host(firstId, Any())
                    val firstPointer = first.borrowCachedInterfacePointer(firstId)
                    first.close()
                    val target = Any()
                    host(secondId, target).use { second ->
                        val secondPointer = second.borrowCachedInterfacePointer(secondId)
                        assertEquals(firstPointer, secondPointer)
                        assertEquals(0, first.state.currentReferenceCount())
                        assertEquals(RawAddress.Null, first.tryAcquireReference(firstId))
                        assertSame(target, winRTProjectionInboundManagedValue(secondPointer.value))
                        second.createReference(secondId).use { reference ->
                            assertNull(reference.tryQueryInterface(firstId))
                            reference.queryInterface(secondId).getOrThrow().close()
                        }
                    }
                }
            }.result
        } finally {
            worker.requestTermination().result
        }
    }

    private fun releaseLargeAllocation(cache: NativeManagedComHostMemoryCache): WeakReference<NativeManagedComHostMemory> {
        val allocation = cache.acquire(8192L)
        val weak = WeakReference(allocation)
        cache.release(allocation)
        return weak
    }

    private fun abandonCache(): List<WeakReference<Any>> {
        val cache = NativeManagedComHostMemoryCache()
        val allocation = cache.acquire(64L)
        cache.release(allocation)
        return listOf(WeakReference<Any>(cache), WeakReference<Any>(allocation))
    }

    private class PreparedDelegate(
        private val factory: WinRTDelegateFactory,
    ) : WinRTManagedDelegateStorage(), WinRTProjectedDelegate {
        override val delegateCcwFactory: WinRTDelegateFactory get() = factory
        override fun createWinRTDelegateHandle(): WinRTDelegateHandle = factory.create(this)
    }
}

private fun host(interfaceId: Guid, target: Any): WinRTInspectableComObject = WinRTInspectableComObject(
    interfaceDefinitions = listOf(
        WinRTInspectableInterfaceDefinition(interfaceId, emptyList()),
        WinRTInspectableInterfaceDefinition(IID.IInspectable, emptyList()),
    ),
    defaultInterfaceId = interfaceId,
    managedValue = target,
)
