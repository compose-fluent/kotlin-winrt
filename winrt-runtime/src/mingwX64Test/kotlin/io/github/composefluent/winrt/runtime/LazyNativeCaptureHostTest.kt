@file:OptIn(kotlin.experimental.ExperimentalNativeApi::class, kotlin.native.concurrent.ObsoleteWorkersApi::class, kotlin.native.runtime.NativeRuntimeApi::class, kotlin.native.internal.InternalForKotlinNative::class, kotlin.concurrent.atomics.ExperimentalAtomicApi::class, kotlinx.cinterop.ExperimentalForeignApi::class)
@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE", "DEPRECATION")

package io.github.composefluent.winrt.runtime

import io.github.composefluent.winrt.runtime.nativeapi.kotlin_winrt_capture_descriptor
import kotlinx.cinterop.COpaque
import kotlinx.cinterop.asStableRef
import kotlinx.cinterop.toCPointer
import kotlin.concurrent.atomics.AtomicBoolean
import io.github.composefluent.winrt.runtime.nativeapi.kotlin_winrt_capture_binding
import io.github.composefluent.winrt.runtime.nativeapi.kotlin_winrt_capture_is_instance
import kotlin.concurrent.atomics.AtomicInt
import kotlin.native.concurrent.TransferMode
import kotlin.native.concurrent.Worker
import kotlin.native.concurrent.waitWorkerTermination
import kotlin.native.ref.WeakReference
import kotlin.native.runtime.GC
import kotlin.test.*

// C++/WinRT base.h implements_delegate owns a concrete capture until final
// native Release. These tests cover Kotlin identity/GC semantics at adoption.
class LazyNativeCaptureHostTest {
    @Test
    fun a_fiber_reuses_retired_bytes_and_rebinds_them_after_a_type_generation_change() {
        val worker = Worker.start()
        try {
            worker.execute(TransferMode.SAFE, { Unit }) {
                ProjectedDelegateCcwCache.clearForTests()
                // Initialize the same pointer-Cleaner reservation as a real transferred delegate.
                WinRTDelegateReference.adoptPrimary(Fixture.acquire(11), Fixture.descriptor,
                    WinRTObjectReferenceMarshalingType.Agile).close()
                val retained = Fixture.acquire(19)
                try {
                    val group = List(8) { Fixture.acquire(100L + it) }
                    val addresses = group.toSet()
                    assertEquals(8, addresses.size)
                    group.forEach { assertEquals(0u, WinRTPlatformApi.releaseRaw(it)) }
                    ProjectedDelegateCcwCache.clearForTests()
                    val next = List(8) { Fixture.acquire(200L + it) }
                    try {
                        assertEquals(addresses, next.toSet())
                        assertTrue(retained !in next)
                        assertEquals(19L, Fixture.invoke(retained))
                        for ((i, pointer) in next.withIndex()) {
                            assertEquals(0L, kotlin_winrt_capture_binding(pointer.value))
                            assertEquals(200L + i, Fixture.invoke(pointer))
                        }
                    } finally { next.forEach { WinRTPlatformApi.releaseRaw(it) } }
                } finally { WinRTPlatformApi.releaseRaw(retained) }
            }.result
        } finally {
            worker.requestTermination().result
            waitWorkerTermination(worker)
        }
    }

    @Test
    fun a_type_with_only_externally_retired_blocks_releases_its_descriptor() {
        val (old, replacement, owner) = replaceGeneration()
        val descriptor = descriptorWeak(old)
        try {
            repeat(16) { GC.collect() }
            assertNull(owner.get())
            assertRetainedDescriptor(descriptor)
        } finally {
            assertEquals(0u, WinRTPlatformApi.releaseRaw(old))
            assertEquals(0u, WinRTPlatformApi.releaseRaw(replacement))
        }
        repeat(16) { GC.collect() }
        assertNull(descriptor.get())
    }

    @Test
    fun native_invoke_agile_and_identity_queries_do_not_create_a_host() {
        val pointer = Fixture.acquire(Long.MIN_VALUE + 173)
        try {
            assertEquals(1, kotlin_winrt_capture_is_instance(pointer.value))
            assertEquals(0L, kotlin_winrt_capture_binding(pointer.value))
            WinRTPlatformApi.addRefRaw(pointer)
            assertEquals(1u, WinRTPlatformApi.releaseRaw(pointer))
            assertEquals(Long.MIN_VALUE + 173, Fixture.invoke(pointer))
            Fixture.borrow(pointer).use { borrowed ->
                for (iid in listOf(IID.IUnknown, IID.IAgileObject, Fixture.descriptor.interfaceId)) {
                    borrowed.queryInterface(iid).getOrThrow().use { queried ->
                        if (iid != IID.IAgileObject) assertEquals(pointer, queried.pointer.asRawAddress())
                    }
                }
                assertNull(borrowed.tryQueryInterface(Guid("09f476ba-0dd2-4a26-ae15-d262d9c53663")))
            }
            assertEquals(0L, kotlin_winrt_capture_binding(pointer.value))
        } finally { WinRTPlatformApi.releaseRaw(pointer) }
    }

    @Test
    fun managed_round_trip_adopts_all_native_owners_and_preserves_identity() {
        val pointer = Fixture.acquire(-579)
        repeat(7) { WinRTPlatformApi.addRefRaw(pointer) }
        val target = checkNotNull(WinRTInspectableComObject.findManagedValue(pointer)) as Fixture.Capture
        val host = target.cachedDelegateCcw as WinRTInspectableComObject
        assertEquals(8, host.currentReferenceCount())
        assertSame(target, WinRTInspectableComObject.findManagedValue(pointer))
        val alias = MarshalDelegate.fromProjected(target)
        assertEquals(pointer, alias)
        repeat(8) { WinRTPlatformApi.releaseRaw(pointer) }
        try { assertEquals(-579L, Fixture.invoke(alias)) }
        finally { WinRTPlatformApi.releaseRaw(alias) }
        assertNull(target.cachedDelegateCcw)
        assertEquals(0, host.currentReferenceCount())
        val successor = MarshalDelegate.fromProjected(target)
        try { assertEquals(-579L, Fixture.invoke(successor)) }
        finally { WinRTPlatformApi.releaseRaw(successor) }
        assertNull(target.cachedDelegateCcw)
    }

    @Test
    fun concurrent_first_observation_and_native_reference_changes_preserve_one_identity() {
        val workers = List(4) { Worker.start() }
        try {
            repeat(32) { index ->
                val pointer = Fixture.acquire(index.toLong())
                try {
                    val ready = AtomicInt(0)
                    val jobs = workers.mapIndexed { role, worker ->
                        WinRTPlatformApi.addRefRaw(pointer)
                        worker.execute(TransferMode.SAFE, { Triple(pointer.value, ready, role) }) { (word, barrier, role) ->
                            val abi = RawAddress(word)
                            try {
                                barrier.fetchAndAdd(1)
                                while (barrier.load() != 4) Unit
                                if (role == 0) repeat(1024) {
                                    WinRTPlatformApi.addRefRaw(abi)
                                    WinRTPlatformApi.releaseRaw(abi)
                                }
                                checkNotNull(WinRTInspectableComObject.findManagedValue(abi))
                            } finally { WinRTPlatformApi.releaseRaw(abi) }
                        }
                    }
                    val targets = jobs.map { it.result }
                    targets.forEach { assertSame(targets.first(), it) }
                    val host = (targets.first() as Fixture.Capture).cachedDelegateCcw as WinRTInspectableComObject
                    assertEquals(1, host.currentReferenceCount())
                    assertEquals(index.toLong(), Fixture.invoke(pointer))
                } finally { WinRTPlatformApi.releaseRaw(pointer) }
            }
        } finally { workers.forEach { it.requestTermination().result; waitWorkerTermination(it) } }
    }

    @Test
    fun concurrent_cold_interface_queries_publish_complete_records() {
        val workers = List(5) { Worker.start() }
        try {
            repeat(16) { index ->
                val pointer = Fixture.acquire(index.toLong())
                try {
                    val ready = AtomicInt(0)
                    val jobs = workers.mapIndexed { role, worker ->
                        WinRTPlatformApi.addRefRaw(pointer)
                        worker.execute(TransferMode.SAFE, { Triple(pointer.value, ready, role) }) { (word, barrier, role) ->
                            val abi = RawAddress(word)
                            try {
                                val iid = listOf(IID.IAgileObject, IID.IInspectable, IID.IMarshal,
                                    IID.IWeakReferenceSource, IID.IReferenceTrackerTarget)[role]
                                barrier.fetchAndAdd(1)
                                while (barrier.load() != 5) Unit
                                repeat(32) {
                                    Fixture.borrow(abi).use { borrowed ->
                                        borrowed.queryInterface(iid).getOrThrow().use { queried ->
                                            queried.queryInterface(IID.IUnknown).getOrThrow().use { canonical ->
                                                check(canonical.pointer.asRawAddress() == abi)
                                            }
                                        }
                                    }
                                    check(Fixture.invoke(abi) is Long)
                                }
                            } finally { WinRTPlatformApi.releaseRaw(abi) }
                        }
                    }
                    jobs.forEach { it.result }
                    assertNotEquals(0L, kotlin_winrt_capture_binding(pointer.value))
                    assertEquals(index.toLong(), Fixture.invoke(pointer))
                    val host = checkNotNull(platformTryWinRTProjectionInboundBinding(pointer.value)).host
                    assertEquals(1, host.currentReferenceCount())
                } finally { releaseOwnedNativeCapture(pointer) }
            }
        } finally { workers.forEach { it.requestTermination().result; waitWorkerTermination(it) } }
    }

    @Test
    fun weak_reference_survives_host_retirement_without_resurrecting_the_target() {
        val worker = Worker.start()
        val weak = try {
            worker.execute(TransferMode.SAFE, { Unit }) {
                val pointer = Fixture.acquire(337)
                try {
                    Fixture.borrow(pointer).use { borrowed ->
                        val weak = checkNotNull(borrowed.tryGetWeakReference())
                        val target = checkNotNull(WinRTInspectableComObject.findManagedValue(pointer))
                        checkNotNull(weak.resolve(IID.IInspectable)).use { resolved ->
                            assertSame(target, WinRTInspectableComObject.findManagedValue(resolved.pointer.asRawAddress()))
                        }
                        weak
                    }
                } finally { WinRTPlatformApi.releaseRaw(pointer) }
            }.result
        } finally { worker.requestTermination().result; waitWorkerTermination(worker) }
        weak.use {
            repeat(16) { GC.collect() }
            assertNull(weak.resolve(IID.IInspectable))
        }
    }

    @Test
    fun tracker_and_cleanup_paths_keep_the_adopted_target_alive() {
        val pointer = Fixture.acquire(247)
        Fixture.borrow(pointer).use { borrowed ->
            borrowed.queryInterface(IID.IReferenceTrackerTarget).getOrThrow().use { tracker ->
                val host = checkNotNull(platformTryWinRTProjectionInboundBinding(tracker.pointer.asRawAddress().value)).host
                assertEquals(1, host.addTrackerReference())
                val target = checkNotNull(host.get()) as Fixture.Capture
                var cleaned = false
                host.addCleanupAction { value ->
                    assertSame(target, value)
                    assertNull(target.cachedDelegateCcw)
                    cleaned = true
                }
                WinRTPlatformApi.releaseRaw(pointer)
                repeat(2) { GC.collect() }
                assertSame(target, host.get())
                host.releaseTrackerReference()
                assertFalse(cleaned) // the tracker interface itself still owns a COM ref
                tracker.close()
                assertTrue(cleaned)
            }
        }
    }

    @Test
    fun retired_type_owner_is_collectable_while_old_native_instances_remain_alive() {
        val (old, replacement, owner) = replaceGeneration()
        try {
            repeat(16) { GC.collect() }
            assertNull(owner.get())
            assertEquals(173L, Fixture.invoke(old))
            assertEquals(739L, Fixture.invoke(replacement))
            val target = checkNotNull(WinRTInspectableComObject.findManagedValue(old)) as Fixture.Capture
            assertEquals(173L, target.bits)
        } finally {
            WinRTPlatformApi.releaseRaw(old)
            WinRTPlatformApi.releaseRaw(replacement)
        }
    }

    @Test
    fun local_release_preserves_other_native_owners_without_materializing() {
        repeat(64) { index ->
            val pointer = Fixture.acquire(index.toLong())
            WinRTPlatformApi.addRefRaw(pointer)
            releaseOwnedNativeCapture(pointer)
            assertEquals(0L, kotlin_winrt_capture_binding(pointer.value))
            assertEquals(index.toLong(), Fixture.invoke(pointer))
            releaseOwnedNativeCapture(pointer)
        }
    }

    @Test
    fun local_release_falls_back_for_managed_cleanup_and_dynamic_factories() {
        val pointer = Fixture.acquire(191)
        val target = checkNotNull(WinRTInspectableComObject.findManagedValue(pointer)) as Fixture.Capture
        val host = target.cachedDelegateCcw as WinRTInspectableComObject
        var cleaned = false
        host.addCleanupAction { value -> assertSame(target, value); cleaned = true }
        releaseOwnedNativeCapture(pointer)
        assertTrue(cleaned)
        assertNull(target.cachedDelegateCcw)
        assertEquals(0, host.currentReferenceCount())
        NativeCaptureFixture().use { fixture ->
            val ordinaryHost = fixture.acquire(917)
            val ordinaryPointer = ordinaryHost.initialPrimaryReference()
            assertEquals(0, kotlin_winrt_capture_is_instance(ordinaryPointer.value))
            releaseOwnedNativeCapture(ordinaryPointer)
            assertEquals(0, ordinaryHost.currentReferenceCount())
        }
    }

    @Test
    fun replacing_the_idle_slot_disposes_the_last_retired_type_root() {
        val (old, replacement, owner) = replaceGeneration()
        val descriptor = descriptorWeak(old)
        var replacementOwned = true
        try {
            repeat(16) { GC.collect() }
            assertNull(owner.get())
            releaseLastNativeOwner(old, descriptor)
            assertRetainedDescriptor(descriptor)
            // The single idle block owns its old type until a different block
            // replaces it. Replacement must dispose that last native root.
            releaseOwnedNativeCapture(replacement)
            replacementOwned = false
            repeat(16) { GC.collect() }
            assertNull(descriptor.get())
        } finally { if (replacementOwned) releaseOwnedNativeCapture(replacement) }
    }

    @Test
    fun nested_captures_reuse_only_the_last_retired_block() {
        val outer = Fixture.acquire(151)
        val inner = Fixture.acquire(353)
        assertNotEquals(outer, inner)
        releaseOwnedNativeCapture(inner)
        val next = Fixture.acquire(757)
        assertEquals(inner, next)
        try {
            assertEquals(151L, Fixture.invoke(outer))
            assertEquals(757L, Fixture.invoke(next))
            assertEquals(0L, kotlin_winrt_capture_binding(outer.value))
            assertEquals(0L, kotlin_winrt_capture_binding(next.value))
        } finally {
            releaseOwnedNativeCapture(next)
            releaseOwnedNativeCapture(outer)
        }
        val reused = Fixture.acquire(919)
        try {
            assertEquals(outer, reused)
            assertEquals(919L, Fixture.invoke(reused))
        } finally { releaseOwnedNativeCapture(reused) }
    }

    @Test
    fun an_external_owner_prevents_slot_reuse_and_can_release_on_another_thread() {
        val pointer = Fixture.acquire(239)
        WinRTPlatformApi.addRefRaw(pointer)
        releaseOwnedNativeCapture(pointer)
        val next = Fixture.acquire(937)
        val worker = Worker.start()
        try {
            assertNotEquals(pointer, next)
            val finalCount = worker.execute(TransferMode.SAFE, { pointer.value }) { address ->
                val retained = RawAddress(address)
                assertEquals(239L, Fixture.invoke(retained))
                assertEquals(0L, kotlin_winrt_capture_binding(address))
                WinRTPlatformApi.releaseRaw(retained)
            }.result
            assertEquals(0u, finalCount)
            assertEquals(937L, Fixture.invoke(next))
        } finally {
            releaseOwnedNativeCapture(next)
            worker.requestTermination().result
            waitWorkerTermination(worker)
        }
    }

    @Test
    fun thread_exit_reclaims_the_idle_blocks_retired_descriptor() {
        val worker = Worker.start()
        val descriptor = try {
            worker.execute(TransferMode.SAFE, { Unit }) {
                // Isolate this type from any idle block retained by the test
                // runner's own thread. Only this worker may own the old epoch.
                ProjectedDelegateCcwCache.clearForTests()
                val old = Fixture.acquire(331)
                val weak = WeakReference(
                    kotlin_winrt_capture_descriptor(old.value).toCPointer<COpaque>()!!.asStableRef<Any>().get(),
                )
                ProjectedDelegateCcwCache.clearForTests()
                val replacement = Fixture.acquire(733)
                releaseOwnedNativeCapture(old)
                // External COM Release does not park the new block in this slot.
                assertEquals(0u, WinRTPlatformApi.releaseRaw(replacement))
                assertNotNull(weak.get())
                weak
            }.result
        } finally { worker.requestTermination().result; waitWorkerTermination(worker) }
        repeat(16) { GC.collect() }
        assertNull(descriptor.get())
    }

    @kotlin.native.NoInline
    private fun assertRetainedDescriptor(descriptor: WeakReference<Any>) {
        repeat(2) { GC.collect() }
        assertNotNull(descriptor.get())
    }

    // A successful WeakReference.get can itself occupy a debug GC root slot.
    // End that frame before testing collection after the native owner retires.
    @kotlin.native.NoInline
    private fun releaseLastNativeOwner(pointer: RawAddress, descriptor: WeakReference<Any>) {
        try { assertNotNull(descriptor.get()) }
        finally { releaseOwnedNativeCapture(pointer) }
    }

    @kotlin.native.NoInline
    private fun descriptorWeak(pointer: RawAddress): WeakReference<Any> = WeakReference(
        kotlin_winrt_capture_descriptor(pointer.value).toCPointer<COpaque>()!!.asStableRef<Any>().get(),
    )

    @Test
    fun pure_native_create_and_release_cooperate_with_concurrent_gc() {
        val ready = AtomicBoolean(false)
        val stop = AtomicBoolean(false)
        val worker = Worker.start()
        try {
            val result = worker.execute(TransferMode.SAFE, { ready to stop }) { (ready, stop) ->
                var iterations = 0
                ready.store(true)
                while (!stop.load()) {
                    val pointer = Fixture.acquire(iterations.toLong())
                    releaseOwnedNativeCapture(pointer)
                    iterations++
                }
                iterations
            }
            while (!ready.load()) Unit
            repeat(8) { GC.collect() }
            stop.store(true)
            assertTrue(result.result > 0)
        } finally { stop.store(true); worker.requestTermination().result; waitWorkerTermination(worker) }
    }

    @Test
    fun marshal_query_promotes_storage_and_preserves_the_free_threaded_marshaler() {
        val pointer = Fixture.acquire(149)
        try {
            Fixture.borrow(pointer).use { borrowed ->
                borrowed.queryInterface(IID.IMarshal).getOrThrow().use { queried ->
                    MarshalInterfaceReference(queried.acquireOwnedPointer().asRawAddress(), IID.IMarshal).use { marshal ->
                        assertEquals(FreeThreadedMarshalerSupport.inProcFreeThreadedMarshalerIid(),
                            marshal.getUnmarshalClass(IID.IUnknown))
                    }
                }
            }
            assertNotEquals(0L, kotlin_winrt_capture_binding(pointer.value))
            assertEquals(149L, Fixture.invoke(pointer))
        } finally { WinRTPlatformApi.releaseRaw(pointer) }
    }

    @Test
    fun failed_materialization_preserves_native_payload_and_allows_retry() {
        val pointer = Fixture.acquire(451)
        try {
            Fixture.failMaterialization.store(1)
            assertFailsWith<IllegalStateException> { WinRTInspectableComObject.findManagedValue(pointer) }
            assertEquals(451L, Fixture.invoke(pointer))
            val target = checkNotNull(WinRTInspectableComObject.findManagedValue(pointer)) as Fixture.Capture
            assertEquals(451L, target.bits)
            val host = target.cachedDelegateCcw as WinRTInspectableComObject
            assertEquals(1, host.currentReferenceCount())
        } finally { Fixture.failMaterialization.store(0); WinRTPlatformApi.releaseRaw(pointer) }
    }

    @Test
    fun definition_generation_reset_replaces_the_native_template_without_invalidating_existing_objects() {
        val old = Fixture.acquire(317)
        val original = Fixture.factory.platformTemplate
        WinRTDelegateCcwTemplates.clearForTests()
        val replacement = Fixture.acquire(731)
        try {
            assertNotSame(original, Fixture.factory.platformTemplate)
            assertEquals(317L, Fixture.invoke(old))
            assertEquals(731L, Fixture.invoke(replacement))
        } finally {
            WinRTPlatformApi.releaseRaw(old)
            WinRTPlatformApi.releaseRaw(replacement)
        }
    }

    private fun replaceGeneration(): Triple<RawAddress, RawAddress, WeakReference<Any>> {
        val old = Fixture.acquire(173)
        val owner = WeakReference<Any>(checkNotNull(Fixture.factory.platformTemplate))
        ProjectedDelegateCcwCache.clearForTests()
        val replacement = Fixture.acquire(739)
        return Triple(old, replacement, owner)
    }

    private object Fixture {
        val descriptor = WinRTDelegateDescriptor(
            Guid("bacf3483-a53a-4480-a2ea-61c67d2d8cba"), emptyList(), WinRTDelegateValueKind.INT64,
        )
        private val ordinary = WinRTDelegateFactory(descriptor)
        private val entry = ComAbiInteropBridge.createRawWordComMethodCallback(descriptor.functionSignature) {
            thisWord, outputWord, _, _, _, _, _ ->
            PlatformAbi.writeInt64(RawAddress(outputWord), winRTProjectionInboundNativeCapture(thisWord))
            KnownHResults.S_OK.value
        }
        val failMaterialization = AtomicInt(0)
        val factory = WinRTNativeCaptureFactory(descriptor, entry.pointer, staticMaterializer = true) {
            check(failMaterialization.exchange(0) == 0) { "Injected materializer failure" }
            Capture(it)
        }
        fun acquire(bits: Long): RawAddress = acquireOwnedNativeCapture(factory, bits)
        fun invoke(pointer: RawAddress): Any? = MarshalDelegate.fromBorrowedAbi(pointer, descriptor)!!.use { it.invoke(emptyList()) }
        fun borrow(pointer: RawAddress) = IUnknownReference(pointer.asRawComPtr(), descriptor.interfaceId, preventReleaseOnDispose = true)

        class Capture(val bits: Long) : WinRTManagedDelegateStorage(), WinRTProjectedDelegate, (List<Any?>) -> Any? {
            override val delegateCcwFactory get() = ordinary
            override fun createWinRTDelegateHandle() = ordinary.create(this)
            override fun invoke(arguments: List<Any?>): Any? = bits
        }
    }
}
