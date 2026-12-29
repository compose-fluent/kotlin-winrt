@file:OptIn(
    kotlinx.cinterop.ExperimentalForeignApi::class,
    kotlin.experimental.ExperimentalNativeApi::class,
    kotlin.native.concurrent.ObsoleteWorkersApi::class,
    kotlin.native.internal.InternalForKotlinNative::class,
    kotlin.native.runtime.NativeRuntimeApi::class,
)
@file:Suppress("DEPRECATION", "INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")

package io.github.composefluent.winrt.runtime

import io.github.composefluent.winrt.runtime.nativeapi.kotlin_winrt_managed_owner_target
import io.github.composefluent.winrt.runtime.nativeapi.kotlin_winrt_capture_binding
import io.github.composefluent.winrt.runtime.nativeapi.kotlin_winrt_managed_owner_is_instance
import io.github.composefluent.winrt.runtime.nativeapi.kotlin_winrt_managed_owner_baseline_released
import kotlin.native.concurrent.TransferMode
import kotlin.native.concurrent.Worker
import kotlin.native.concurrent.waitWorkerTermination
import kotlin.native.ref.WeakReference
import kotlin.native.runtime.GC
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

// Reference: C++/WinRT root_implements::subtract_reference/make_weak_ref.
// Kotlin's required deviation is a GC-aware weak/strong target handle. These
// tests cross the ABI and collect targets; a native-counter-only test cannot
// validate that GC contract or the unchanged identity after host adoption.
class CompactManagedCcwOwnerNativeTest {
    @Test
    fun borrowed_handlers_transfer_or_collect_each_agile_count_once() {
        val id = Guid("E902362B-904E-46DA-BFB1-080579F66594")
        val descriptor = WinRTDelegateDescriptor(id, emptyList())
        ComAbiInteropBridge.createRawWordComMethodCallback(descriptor.functionSignature) { _, _, _, _, _, _, _ ->
            KnownHResults.S_OK.value
        }.use { entry ->
            val owner = WinRTDelegateBridge.prepareDelegateStatic(descriptor, entry.pointer).createTransferredReference(Any())
            val pointer = owner.pointer.asRawAddress()
            // A stale close after churn must leave each replacement count intact.
            val stale = object : WinRTBorrowedDelegateReference(pointer, id) {}
            stale.close()
            val replacements = List(4) { object : WinRTBorrowedDelegateReference(pointer, id) {} }
            stale.close()
            assertEquals(6u, WinRTPlatformApi.addRefRaw(pointer))
            WinRTPlatformApi.releaseRaw(pointer)
            replacements.forEach { it.close() }
            val workers = List(3) { Worker.start() }
            try {
                val shared = List(128) { object : WinRTBorrowedDelegateReference(pointer, id) {} }
                val jobs = workers.mapIndexed { index, worker ->
                    worker.execute(TransferMode.SAFE, { Triple(index, shared, pointer to id) }) { (role, handlers, args) ->
                        val (raw, iid) = args
                        handlers.forEach { if (role == 0) it.close() else it.comPtr }
                        repeat(1536) { i ->
                            val handler = object : WinRTBorrowedDelegateReference(raw, iid) {}
                            when (i % 4) {
                                0 -> handler.close()
                                1 -> assertSame(handler.comPtr, handler.comPtr)
                                2 -> {
                                    handler.comPtr.close()
                                    handler.close()
                                }
                            }
                        }
                    }
                }
                repeat(4) { GC.collect() }
                jobs.forEach { it.result }
                shared.forEach { it.close() }
            } finally {
                workers.forEach { it.requestTermination().result; waitWorkerTermination(it) }
            }
            repeat(8) { PlatformFinalization.drain() }
            assertEquals(2u, WinRTPlatformApi.addRefRaw(pointer))
            owner.close()
            assertEquals(0u, WinRTPlatformApi.releaseRaw(pointer))
        }
    }

    @OptIn(kotlin.concurrent.atomics.ExperimentalAtomicApi::class)
    @Test
    fun compact_registration_races_explicit_release_clear_and_collection() {
        registerCompactOwner()
        val workers = List(3) { Worker.start() }
        try {
            val jobs = workers.map { worker ->
                worker.execute(TransferMode.SAFE, { Unit }) {
                    List(384) { index ->
                        val target = CompactOwnerTarget(index)
                        val layout = checkNotNull(CcwFactoryRegistry.findRegistration(target).augmentedStaticDefinition)
                        val owner = checkNotNull(createCompactManagedCcwOwner(target, layout, compactOwnerIid))
                        val count = kotlin.concurrent.atomics.AtomicInt(0)
                        val resource = object : ManagedProjectionCcwCleanup() {
                            override val compactLifetime = owner
                            override fun releaseCacheRoots() {
                                count.fetchAndAdd(1)
                                owner.releaseBaseline()
                            }
                        }
                        val registration = createManagedProjectionCcwFinalizationRegistration(target, resource)
                        ManagedProjectionCcwRegistry.register(resource, registration)
                        if (index % 2 == 0) ManagedProjectionCcwRegistry.release(resource)
                        if (index % 73 == 0) ManagedProjectionCcwRegistry.clear()
                        winRTKeepAlive(target)
                        resource to count
                    }
                }
            }
            repeat(5) { GC.collect() }
            val results = jobs.flatMap { it.result }
            ManagedProjectionCcwRegistry.clear()
            results.forEach { (resource, count) ->
                ManagedProjectionCcwRegistry.release(resource)
                assertEquals(1, count.load())
            }
        } finally {
            workers.forEach { it.requestTermination().result; waitWorkerTermination(it) }
            ComWrappersSupport.clearRegistriesForTests()
        }
    }

    @Test
    fun concurrent_borrowed_handlers_release_only_their_own_counts() {
        val id = Guid("E902362B-904E-46DA-BFB1-080579F66594")
        val descriptor = WinRTDelegateDescriptor(id, emptyList())
        ComAbiInteropBridge.createRawWordComMethodCallback(descriptor.functionSignature) { _, _, _, _, _, _, _ ->
            KnownHResults.S_OK.value
        }.use { entry ->
            val factory = WinRTDelegateBridge.prepareDelegateStatic(descriptor, entry.pointer)
            val owner = factory.createTransferredReference(Any())
            val pointer = owner.pointer.asRawAddress()
            val workers = List(3) { Worker.start() }
            try {
                val jobs = workers.map { worker ->
                    worker.execute(TransferMode.SAFE, { pointer to id }) { (raw, iid) ->
                        repeat(64) {
                            val handler = object : WinRTBorrowedDelegateReference(raw, iid) {}
                            handler.use {
                                assertTrue(it.hasEmbeddedOwner)
                                assertEquals(raw, it.pointer.asRawAddress())
                            }
                            handler.close()
                        }
                    }
                }
                jobs.forEach { it.result }
                assertEquals(2u, WinRTPlatformApi.addRefRaw(pointer))
            } finally {
                workers.forEach { it.requestTermination().result }
                owner.close()
            }
            assertEquals(0u, WinRTPlatformApi.releaseRaw(pointer))
        }
    }

    @Test
    fun scoped_query_and_strong_acquisition_share_the_unadopted_counter() {
        registerCompactOwner()
        val target = CompactOwnerTarget(73)
        try {
            val pointer = scopedCompactOwner(target).use { it.abi }
            val counter = PlatformAbi.readPointerAt(pointer, managedComReferenceCounterSlot)
            repeat(2) {
                val lease = checkNotNull(ComWrappersSupport.tryAcquireCachedCCWCallLease(target, compactOwnerIid))
                lease.use {
                    assertTrue(it is CompactCallLease)
                    assertEquals(pointer, tryQueryComInterface(it.abi, compactOwnerIid))
                    assertEquals(managedComBorrowReadyBaseline + 1, PlatformAbi.readInt64(counter))
                    ComWrappersSupport.createCCWForObject(target, compactOwnerIid).use {
                        assertEquals(3L, PlatformAbi.readInt64(counter))
                    }
                    assertEquals(0u, WinRTPlatformApi.releaseRaw(pointer))
                }
                assertEquals(managedComBorrowReadyBaseline, PlatformAbi.readInt64(counter))
                assertEquals(0L, kotlin_winrt_capture_binding(pointer.value))
            }
        } finally {
            ComWrappersSupport.clearRegistriesForTests()
            winRTKeepAlive(target)
        }
    }

    @Test
    fun transferred_managed_delegate_has_one_native_owner_before_and_after_host_adoption() {
        // C++/WinRT implements_delegate publishes one initial ABI owner. A
        // native witness must still call the original capture after typed close.
        val descriptor = WinRTDelegateDescriptor(Guid("4B32CC87-BF1B-4B13-9A24-8D27510BD508"), emptyList())
        ComAbiInteropBridge.createRawWordComMethodCallback(descriptor.functionSignature) { _, _, _, _, _, _, _ ->
            KnownHResults.S_OK.value
        }.use { entry ->
            val factory = WinRTDelegateBridge.prepareDelegateStatic(descriptor, entry.pointer)
            for (adopt in listOf(false, true)) {
                val weakAndPointer = Worker.start().let { worker ->
                    try {
                        worker.execute(TransferMode.SAFE, { factory to adopt }) { (factory, adopt) ->
                            val target = Any()
                            val weak = WeakReference(target)
                            factory.createTransferredReference(target).use { typed ->
                                val p = typed.pointer.asRawAddress()
                                assertEquals(1, kotlin_winrt_managed_owner_baseline_released(p.value))
                                assertEquals(2u, WinRTPlatformApi.addRefRaw(p))
                                try {
                                    if (adopt) assertSame(target, compactManagedOwnerInboundBinding(p.value)?.get())
                                    assertEquals(adopt, kotlin_winrt_capture_binding(p.value) != 0L)
                                    assertSame(target, knownCompactManagedOwnerValue(p.value))
                                    weak to p
                                } catch (e: Throwable) {
                                    WinRTPlatformApi.releaseRaw(p)
                                    throw e
                                }
                            }
                        }.result
                    } finally {
                        worker.requestTermination().result
                        waitWorkerTermination(worker)
                    }
                }
                val (weak, p) = weakAndPointer
                repeat(3) { GC.collect() }
                assertRetainedDelegateTarget(weak)
                try {
                    assertEquals(KnownHResults.S_OK.value, ComVtableInvoker.invoke(p.asRawComPtr(), 3))
                } finally {
                    assertEquals(0u, WinRTPlatformApi.releaseRaw(p))
                }
                repeat(8) { PlatformFinalization.drain() }
                assertNull(weak.get())
            }
        }
    }

    @kotlin.native.NoInline
    private fun assertRetainedDelegateTarget(weak: WeakReference<Any>) {
        assertTrue(weak.get() != null)
    }

    @Test
    fun first_delegate_exports_race_close_without_reopening_or_retiring_a_native_copy() {
        // C++/WinRT delegate copies share one identity and release it exactly
        // once. Race the first publication itself, including a close before
        // either export and a close with two independent references outstanding.
        val descriptor = WinRTDelegateDescriptor(Guid("50136F13-A760-40B5-9988-134EF03E40F6"), emptyList())
        ComAbiInteropBridge.createRawWordComMethodCallback(descriptor.functionSignature) { _, _, _, _, _, _, _ ->
            KnownHResults.S_OK.value
        }.use { entry ->
            val factory = WinRTDelegateBridge.prepareDelegateStatic(descriptor, entry.pointer)
            val workers = List(2) { Worker.start() }
            try {
                repeat(192) { round ->
                    val target = Any()
                    val handle = factory.create(target)
                    val first = workers[0].execute(TransferMode.SAFE, { handle }) { it.tryAcquireMarshalingReference() }
                    val second = workers[1].execute(TransferMode.SAFE, { handle }) { it.tryAcquireMarshalingReference() }
                    if (round % 3 == 0) handle.close()
                    val a = first.result
                    if (round % 3 == 1) handle.close()
                    val b = second.result
                    handle.close()
                    assertEquals(RawAddress.Null, handle.tryAcquireMarshalingReference())
                    val live = listOf(a, b).filter { it != RawAddress.Null }
                    if (round % 3 == 2) assertEquals(2, live.size)
                    live.forEach { pointer ->
                        assertEquals(live.first(), pointer)
                        assertSame(target, knownCompactManagedOwnerValue(pointer.value))
                        assertEquals(1, kotlin_winrt_managed_owner_baseline_released(pointer.value))
                    }
                    live.forEachIndexed { index, pointer ->
                        assertEquals((live.lastIndex - index).toUInt(), WinRTPlatformApi.releaseRaw(pointer))
                    }
                }
            } finally {
                workers.map { it.requestTermination() }.forEach { it.result }
                workers.forEach { waitWorkerTermination(it) }
            }
            repeat(4) { PlatformFinalization.drain() }
        }
    }

    @OptIn(kotlin.concurrent.atomics.ExperimentalAtomicApi::class)
    @Test
    fun collected_delegate_handle_retires_its_baseline_while_native_copies_remain_live() {
        // C++/WinRT drops its own reference when a delegate leaves scope. Native
        // callers keep independently owned copies, including across CCW adoption.
        val descriptor = WinRTDelegateDescriptor(Guid("0F748B5A-14A5-4C4D-9951-471F3398EC66"), emptyList())
        ComAbiInteropBridge.createRawWordComMethodCallback(descriptor.functionSignature) { _, _, _, _, _, _, _ ->
            KnownHResults.S_OK.value
        }.use { entry ->
            val factory = WinRTDelegateBridge.prepareDelegateStatic(descriptor, entry.pointer)
            for (adopt in listOf(false, true)) {
                val completions = kotlin.concurrent.atomics.AtomicInt(0)
                val worker = Worker.start()
                val (witness, handle, target) = try {
                    worker.execute(TransferMode.SAFE, { Triple(factory, adopt, completions) }) { (prepared, observeHost, count) ->
                        val value = Any()
                        val owner = prepared.create(value)
                        val pointer = MarshalDelegate.fromManaged(owner)
                        if (observeHost) owner.addCleanupAction { count.fetchAndAdd(1) }
                        Triple(pointer, WeakReference(owner), WeakReference(value))
                    }.result
                } finally {
                    worker.requestTermination().result
                    waitWorkerTermination(worker)
                }
                try {
                    repeat(4) { PlatformFinalization.drain() }
                    assertNull(handle.get())
                    if (adopt) assertNotEquals(0L, kotlin_winrt_capture_binding(witness.value))
                    else assertEquals(1, kotlin_winrt_managed_owner_baseline_released(witness.value))
                    assertEquals(0, completions.load())
                } finally {
                    assertEquals(0u, WinRTPlatformApi.releaseRaw(witness))
                }
                repeat(4) { PlatformFinalization.drain() }
                assertNull(target.get())
                assertEquals(if (adopt) 1 else 0, completions.load())
            }
        }
    }

    @Test
    fun overlapping_delegate_exports_keep_their_targets_across_record_reuse() {
        // C++/WinRT implements_delegate keeps a distinct capture alive for each live COM identity.
        val descriptor = WinRTDelegateDescriptor(Guid("2537809E-8CBB-48F4-A9B4-9AC6D7CE8B61"), emptyList())
        ComAbiInteropBridge.createRawWordComMethodCallback(descriptor.functionSignature) { _, _, _, _, _, _, _ ->
            KnownHResults.S_OK.value
        }.use { entry ->
            val factory = WinRTDelegateBridge.prepareDelegateStatic(descriptor, entry.pointer)
            fun export(target: Any): RawAddress = factory.create(target).use { MarshalDelegate.fromManaged(it) }
            val survivor = Any()
            val live = export(survivor)
            try {
                fun releaseGroup(): Set<Long> {
                    val targets = List(4) { Any() }
                    val group = targets.map(::export)
                    try {
                        val addresses = group.map { it.value }.toSet()
                        assertEquals(group.size, addresses.size)
                        assertTrue(live.value !in addresses)
                        group.forEachIndexed { index, pointer ->
                            assertSame(targets[index], knownCompactManagedOwnerValue(pointer.value))
                        }
                        return addresses
                    } finally {
                        group.asReversed().forEach { assertEquals(0u, WinRTPlatformApi.releaseRaw(it)) }
                    }
                }
                assertEquals(releaseGroup(), releaseGroup())
                assertSame(survivor, knownCompactManagedOwnerValue(live.value))
            } finally {
                assertEquals(0u, WinRTPlatformApi.releaseRaw(live))
            }
        }
    }

    @Test
    fun ordinary_delegate_transfers_raw_and_wrapped_interfaces_without_adopting_a_host() {
        // C++/WinRT implements_delegate gives every copy a strong reference to the same capture.
        val descriptor = WinRTDelegateDescriptor(Guid("E9CA47B5-28E0-4779-949E-6BFEFA69BC71"), listOf(WinRTDelegateValueKind.INT32))
        var observed = 0
        ComAbiInteropBridge.createRawWordComMethodCallback(descriptor.functionSignature) { _, value, _, _, _, _, _ ->
            observed = value.toInt()
            KnownHResults.S_OK.value
        }.use { entry ->
            val factory = WinRTDelegateBridge.prepareDelegateStatic(descriptor, entry.pointer)
            factory.create(Any()).use { handle ->
                val primary = MarshalDelegate.fromManaged(handle)
                try {
                    val inspectable = handle.tryAcquireInspectableMarshalingReference()
                    try {
                        checkNotNull(handle.tryCreateInterfaceReference(IID.IInspectable)).use { wrapped ->
                            assertEquals(inspectable, wrapped.pointer.asRawAddress())
                            wrapped.queryInterface(IID.IUnknown).getOrThrow().use { identity ->
                                assertEquals(primary, identity.pointer.asRawAddress())
                            }
                            assertEquals(0L, kotlin_winrt_capture_binding(primary.value))
                        }
                        handle.close()
                        IUnknownReference(primary.asRawComPtr(), descriptor.interfaceId, preventReleaseOnDispose = true).use {
                            WinRTProjectionIntrinsic.setInt32(it, 3, 47)
                        }
                        assertEquals(47, observed)
                    } finally { disposeComAbi(inspectable) }
                } finally { assertEquals(0u, WinRTPlatformApi.releaseRaw(primary)) }
            }
        }
    }

    @Test
    fun closing_an_exported_delegate_races_handoff_and_keeps_each_abi_owner() {
        // C++/WinRT delegate copies own the same capture independently. Race Kotlin's
        // optional handoff to a full CCW against closing the originating handle.
        val descriptor = WinRTDelegateDescriptor(
            Guid("398647D1-3203-412F-800A-FD8294455290"), listOf(WinRTDelegateValueKind.INT32),
        )
        var observed = 0
        ComAbiInteropBridge.createRawWordComMethodCallback(descriptor.functionSignature) { _, value, _, _, _, _, _ ->
            observed = value.toInt()
            KnownHResults.S_OK.value
        }.use { entry ->
            val factory = WinRTDelegateBridge.prepareDelegateStatic(descriptor, entry.pointer)
            val closer = Worker.start()
            val handoff = Worker.start()
            try {
                repeat(64) { index ->
                    factory.create(Any()).use { handle ->
                        val escaped = MarshalDelegate.fromManaged(handle)
                        try {
                            val first = closer.execute(TransferMode.SAFE, { handle }) { it.close() }
                            val second = handoff.execute(TransferMode.SAFE, { handle }) { it.releaseManagedReferenceForNativeOwnership() }
                            first.result
                            second.result
                            assertEquals(RawAddress.Null, handle.tryAcquireMarshalingReference())
                            IUnknownReference(escaped.asRawComPtr(), descriptor.interfaceId, preventReleaseOnDispose = true).use {
                                WinRTProjectionIntrinsic.setInt32(it, 3, index)
                            }
                            assertEquals(index, observed)
                        } finally {
                            assertEquals(0u, WinRTPlatformApi.releaseRaw(escaped))
                        }
                    }
                }
            } finally {
                closer.requestTermination().result
                handoff.requestTermination().result
                waitWorkerTermination(closer)
                waitWorkerTermination(handoff)
            }
        }
    }

    @OptIn(kotlin.concurrent.atomics.ExperimentalAtomicApi::class)
    @Test
    fun mixed_registry_retirement_preserves_the_compact_boundary_and_releases_each_resource_once() {
        registerCompactOwner()
        val releases = IntArray(5)
        fun ordinary(index: Int): ManagedProjectionCcwCleanup = object : ManagedProjectionCcwCleanup() {
            override fun releaseCacheRoots() { releases[index]++ }
        }.also { ManagedProjectionCcwRegistry.register(it) }
        val targets = List<Any>(3) { CompactOwnerTarget(it) }
        fun state(index: Int) = checkNotNull((targets[index] as WinRTManagedProjectionStateOwner).winRTManagedProjectionState())
        fun compact(index: Int): ManagedProjectionCcwCleanup {
            val state = state(index)
            scopedCompactOwner(targets[index]).use { lease ->
                assertEquals(index, readCompactOwner(lease.abi))
                assertEquals(lease.abi, state.tryBorrowAbi(compactOwnerIid))
            }
            return checkNotNull(state.snapshot()).cache as ManagedProjectionCcwCleanup
        }
        try {
            ordinary(0)
            val oldest = compact(0)
            val removed = ordinary(1)
            val middle = compact(1)
            ordinary(2)
            val newest = compact(2)
            ManagedProjectionCcwRegistry.release(oldest)
            ManagedProjectionCcwRegistry.release(removed)
            ordinary(3)
            ManagedProjectionCcwRegistry.release(middle)
            assertEquals(2, readCompactOwner(state(2).tryBorrowAbi(compactOwnerIid)))
            ManagedProjectionCcwRegistry.release(newest)
            ordinary(4)
            ManagedProjectionCcwRegistry.clear()
            ManagedProjectionCcwRegistry.release(removed)
            for (count in releases) assertEquals(1, count)
        } finally {
            ComWrappersSupport.clearRegistriesForTests()
        }
    }


    @Test
    fun direct_compact_binding_retires_after_target_collection() {
        registerCompactOwner()
        try {
            val worker = Worker.start()
            val abandoned = try {
                worker.execute(TransferMode.SAFE, { Unit }) {
                    val target: Any = CompactOwnerTarget(41)
                    val type = WinRTTypeHandle("test.Owner", compactOwnerIid)
                    val call = checkNotNull(beginManagedProjectionCall(target, type))
                    try {
                        assertEquals(41, readCompactOwner(call.abi))
                    } finally {
                        endManagedProjectionCall(call, target)
                    }
                    (call as CompactCallOwner) to WeakReference(target)
                }.result
            } finally {
                worker.requestTermination().result
                waitWorkerTermination(worker)
            }
            repeat(12) { PlatformFinalization.drain() }
            assertNull(abandoned.second.get())
            assertTrue(!abandoned.first.registered)
            assertNull(abandoned.first.beginCall(compactOwnerIid))
        } finally {
            ComWrappersSupport.clearRegistriesForTests()
        }
    }

    // C++/WinRT weak control outlives a dead target, including after QI.
    // A retained Kotlin state view can likewise outlive the source object's
    // baseline. Alternate unpromoted and adopted hosts in the same GC cycle.
    @Test
    @OptIn(kotlin.concurrent.atomics.ExperimentalAtomicApi::class)
    fun collection_retires_abandoned_compact_and_adopted_owners_with_retained_state() {
        registerCompactOwner()
        val retained = createRetainedCompactOwner(479)
        try {
            val worker = Worker.start()
            val abandoned = try {
                worker.execute(TransferMode.SAFE, { Unit }) {
                    List(257) { index ->
                        val target: Any = CompactOwnerTarget(index)
                        val state = checkNotNull((target as WinRTManagedProjectionStateOwner).winRTManagedProjectionState())
                        scopedCompactOwner(target).use { lease ->
                            assertEquals(index, readCompactOwner(lease.abi))
                            if (index % 2 == 0) {
                                // Exercise an adopted host as well as an untouched compact record.
                                checkNotNull(platformTryWinRTProjectionInboundBinding(lease.abi.value))
                                assertNotEquals(0L, kotlin_winrt_capture_binding(lease.abi.value))
                            }
                        }
                        state to WeakReference(target)
                    }
                }.result
            } finally {
                worker.requestTermination().result
                waitWorkerTermination(worker)
            }
            repeat(12) { PlatformFinalization.drain() }
            for ((state, weak) in abandoned) {
                assertNull(weak.get())
                assertNull(state.snapshot())
                assertEquals(RawAddress.Null, state.tryBorrowAbi(compactOwnerIid))
            }
            assertEquals(479, readCompactOwner(retained.pointer))
        } finally {
            WinRTPlatformApi.releaseRaw(retained.pointer)
            ComWrappersSupport.clearRegistriesForTests()
        }
    }

    @Test
    fun outstanding_weak_record_does_not_retain_its_managed_cache_owner() {
        registerCompactOwner()
        val worker = Worker.start()
        val observed = try {
            worker.execute(TransferMode.SAFE, { Unit }) {
                val target = CompactOwnerTarget(137)
                scopedCompactOwner(target).use { marshaler ->
                    borrowedCompactOwner(marshaler.abi).use { source ->
                        WeakReference<Any>(target) to checkNotNull(source.tryGetWeakReference())
                    }
                }
            }.result
        } finally {
            worker.requestTermination().result
            waitWorkerTermination(worker)
        }
        try {
            observed.second.use { outstanding ->
                repeat(16) { GC.collect() }
                assertNull(observed.first.get())
                assertNull(outstanding.resolve(compactOwnerIid))
            }
        } finally {
            ComWrappersSupport.clearRegistriesForTests()
        }
    }

    @Test
    fun reusing_compact_storage_preserves_an_outstanding_weak_reference_to_its_original_target() {
        registerCompactOwner()
        val worker = Worker.start()
        val previous = try {
            worker.execute(TransferMode.SAFE, { Unit }) {
                val target = CompactOwnerTarget(151)
                scopedCompactOwner(target).use { lease ->
                    borrowedCompactOwner(lease.abi).use { source ->
                        Triple(lease.abi.value, WeakReference<Any>(target), checkNotNull(source.tryGetWeakReference()))
                    }
                }
            }.result
        } finally {
            worker.requestTermination().result
            waitWorkerTermination(worker)
        }
        try {
            previous.third.use { oldWeak ->
                ManagedProjectionCcwRegistry.clear()
                repeat(4) { GC.collect() }
                assertNull(previous.second.get())
                val next = CompactOwnerTarget(227)
                scopedCompactOwner(next).use { lease ->
                    assertEquals(previous.first, lease.abi.value)
                    assertSame(next, WinRTObjectMarshaller.fromAbi(lease.abi))
                    assertNull(oldWeak.resolve(compactOwnerIid))
                    borrowedCompactOwner(lease.abi).use { source ->
                        checkNotNull(source.tryGetWeakReference()).use { weak ->
                            checkNotNull(weak.resolve(compactOwnerIid)).use { resolved ->
                                assertEquals(227, WinRTProjectionIntrinsic.getInt32(resolved, 6))
                            }
                        }
                    }
                }
                winRTKeepAlive(next)
            }
        } finally {
            ComWrappersSupport.clearRegistriesForTests()
        }
    }

    @Test
    fun the_cached_weak_reference_owns_the_target_handle_after_its_source_is_released() {
        fun createObserver(adopt: Boolean): Pair<WeakReference<Any>, WeakReferenceReference> {
            val target = CompactOwnerTarget(193)
            val witness = WeakReference<Any>(target)
            val observer = scopedCompactOwner(target).use { marshaler ->
                val address = marshaler.abi
                val handle = kotlin_winrt_managed_owner_target(address.value)
                if (adopt) checkNotNull(platformTryWinRTProjectionInboundBinding(address.value))
                borrowedCompactOwner(address).use { source ->
                    checkNotNull(source.tryGetWeakReference()).also { first ->
                        assertEquals(handle, managedWeakObjectTarget(first.pointer.asRawAddress().value))
                        checkNotNull(source.tryGetWeakReference()).use { overlap ->
                            assertNotEquals(handle, managedWeakObjectTarget(overlap.pointer.asRawAddress().value))
                        }
                    }
                }
            }
            // Retire the source allocation while Kotlin still owns its target.
            ComWrappersSupport.clearRegistriesForTests()
            checkNotNull(observer.resolve(IID.IUnknown)).close()
            winRTKeepAlive(target)
            return witness to observer
        }

        for (adopt in listOf(false, true)) {
            registerCompactOwner()
            try {
                val (witness, observer) = createObserver(adopt)
                observer.use {
                    repeat(16) { GC.collect() }
                    assertNull(witness.get())
                    assertNull(it.resolve(IID.IUnknown))
                }
            } finally {
                ComWrappersSupport.clearRegistriesForTests()
            }
        }
    }

    @Test
    fun released_weak_record_can_be_reused_while_overlapping_handles_stay_independent() {
        registerCompactOwner()
        val target = CompactOwnerTarget(137)
        try {
            scopedCompactOwner(target).use { marshaler ->
                borrowedCompactOwner(marshaler.abi).use { source ->
                    checkNotNull(source.tryGetWeakReference()).use { first ->
                        val firstPointer = first.pointer.asRawAddress()
                        checkNotNull(source.tryGetWeakReference()).use { second ->
                            assertNotEquals(firstPointer, second.pointer.asRawAddress())
                            first.close()
                            checkNotNull(source.tryGetWeakReference()).use { reused ->
                                assertEquals(firstPointer, reused.pointer.asRawAddress())
                                checkNotNull(second.resolve(compactOwnerIid)).use { reference ->
                                    assertEquals(137, WinRTProjectionIntrinsic.getInt32(reference, 6))
                                }
                                ComWrappersSupport.clearRegistriesForTests()
                                assertEquals(2u, WinRTPlatformApi.addRefRaw(firstPointer))
                                assertEquals(1u, WinRTPlatformApi.releaseRaw(firstPointer))
                            }
                        }
                    }
                }
            }
            winRTKeepAlive(target)
        } finally {
            ComWrappersSupport.clearRegistriesForTests()
        }
    }

    @Test
    fun first_weak_source_marshaler_and_primary_tear_off_share_one_native_count() {
        // C++/WinRT producer interfaces have distinct record addresses and the same controlling IUnknown.
        for (precreatePrimary in listOf(false, true)) {
            registerCompactOwner()
            val target = CompactOwnerTarget(37)
            val initial = if (precreatePrimary) ComWrappersSupport.createCCWForObject(target, compactOwnerIid) else null
            try {
                val first = ComWrappersSupport.createCCWForObjectForMarshaling(
                    target, IID.IWeakReferenceSource, declaredReferenceArrayElementType = null, callScoped = true,
                )
                first.use {
                    val canonical = tryQueryComInterface(first.abi, compactOwnerIid)
                    try {
                        check(!PlatformAbi.isNull(canonical))
                        assertNotEquals(canonical, first.abi)
                        assertEquals(2, nativeOwnerKind(first.abi.value))
                        first.close()
                        first.close()
                        assertEquals(37, readCompactOwner(canonical))
                        assertSame(target, WinRTInspectableComObject.findManagedValue(canonical))
                    } finally { disposeComAbi(canonical) }
                }
            } finally {
                initial?.close()
                ComWrappersSupport.clearRegistriesForTests()
                winRTKeepAlive(target)
            }
        }
    }

    @Test
    fun borrowing_static_interfaces_uses_the_published_records_until_the_owner_is_retired() {
        registerCompactOwner()
        val target: Any = CompactOwnerTarget(227)
        val state = checkNotNull((target as WinRTManagedProjectionStateOwner).winRTManagedProjectionState())
        try {
            scopedCompactOwner(target).use { lease ->
                val primary = lease.abi
                val weak = tryQueryComInterface(primary, IID.IWeakReferenceSource)
                try {
                    assertNotEquals(RawAddress.Null, weak)
                    assertEquals(primary, state.tryBorrowAbi(IID.IUnknown))
                    val inspectable = tryQueryComInterface(primary, IID.IInspectable)
                    try {
                        assertNotEquals(RawAddress.Null, inspectable)
                        assertEquals(inspectable, state.tryBorrowAbi(IID.IInspectable))
                    } finally {
                        disposeComAbi(inspectable)
                    }
                    assertEquals(weak, state.tryBorrowAbi(IID.IWeakReferenceSource))
                    assertEquals(primary, state.tryBorrowAbi(compactOwnerIid))
                    assertEquals(RawAddress.Null, state.tryBorrowAbi(Guid("D75820F2-4A24-4159-A56F-629908CB2304")))
                    assertEquals(227, readCompactOwner(primary))
                    assertEquals(0L, kotlin_winrt_capture_binding(primary.value))
                    ComWrappersSupport.clearRegistriesForTests()
                    assertEquals(RawAddress.Null, state.tryBorrowAbi(compactOwnerIid))
                    assertEquals(227, readCompactOwner(primary))
                } finally { disposeComAbi(weak) }
            }
        } finally {
            winRTKeepAlive(target)
            ComWrappersSupport.clearRegistriesForTests()
        }
    }

    @Test
    fun first_generated_callback_avoids_a_host_and_later_calls_preserve_identity() {
        registerCompactOwner()
        val target: Any = CompactOwnerTarget(173)
        assertTrue(target is WinRTManagedProjectionLifetimeOwner)
        val first = scopedCompactOwner(target)
        val pointer = first.abi
        try {
            assertEquals(0, nativeOwnerKind(0L))
            assertEquals(2, nativeOwnerKind(pointer.value))
            assertEquals(1, kotlin_winrt_managed_owner_is_instance(pointer.value))
            assertEquals(0L, kotlin_winrt_capture_binding(pointer.value))
            assertEquals(173, readCompactOwner(pointer))
            assertEquals(0L, kotlin_winrt_capture_binding(pointer.value))
            first.close()
            first.close() // The first owned marshaler is idempotent.
            repeat(2) { GC.collect() }
            val second = scopedCompactOwner(target)
            try {
                assertEquals(pointer, second.abi)
                val state = checkNotNull(target.winRTManagedProjectionState())
                repeat(8) {
                    scopedCompactOwner(target).use { assertEquals(pointer, it.abi) }
                    checkNotNull(state.tryAcquireCallLease(target, compactOwnerIid)).use {
                        assertEquals(pointer, it.abi)
                        assertEquals(pointer, state.tryBorrowAbi(compactOwnerIid))
                    }
                }
                assertEquals(0L, kotlin_winrt_capture_binding(pointer.value))
                borrowedCompactOwner(pointer).use { reference ->
                    reference.queryInterface(IID.IReferenceTrackerTarget).getOrThrow().use { tracker ->
                        checkNotNull(platformTryWinRTProjectionInboundBinding(tracker.pointer.value))
                    }
                }
                assertNotEquals(0L, kotlin_winrt_capture_binding(pointer.value))
                assertEquals(2, nativeOwnerKind(pointer.value)) // adoption preserves the vtable identity
                assertSame(target, WinRTInspectableComObject.findManagedValue(pointer))
                assertEquals(173, readCompactOwner(pointer))
                borrowedCompactOwner(pointer).use { reference ->
                    checkNotNull(reference.tryGetWeakReference()).use { weak ->
                        checkNotNull(weak.resolve(compactOwnerIid)).use { resolved ->
                            assertEquals(pointer, resolved.pointer.asRawAddress())
                            assertEquals(173, WinRTProjectionIntrinsic.getInt32(resolved, 6))
                        }
                    }
                }
            } finally { second.close() }
            winRTKeepAlive(target)
        } finally {
            first.close()
            ComWrappersSupport.clearRegistriesForTests()
        }
    }

    @Test
    fun native_owner_survives_cache_reset_and_foreign_thread_host_adoption() {
        registerCompactOwner()
        val worker = Worker.start()
        val retained = createRetainedCompactOwner(439)
        val weak = try {
            ComWrappersSupport.clearRegistriesForTests()
            repeat(4) { GC.collect() }
            assertEquals(439, readCompactOwner(retained.pointer))
            assertEquals(0L, kotlin_winrt_capture_binding(retained.pointer.value))
            val foreignWeak = worker.execute(TransferMode.SAFE, { retained.pointer }) { pointer ->
                borrowedCompactOwner(pointer).use { reference ->
                    val weak = checkNotNull(reference.tryGetWeakReference())
                    reference.queryInterface(IID.IReferenceTrackerTarget).getOrThrow().use { tracker ->
                        val host = checkNotNull(platformTryWinRTProjectionInboundBinding(tracker.pointer.value)).host
                        assertEquals(1, host.addTrackerReference())
                        assertEquals(0, host.releaseTrackerReference())
                    }
                    weak
                }
            }.result
            assertNotEquals(0L, kotlin_winrt_capture_binding(retained.pointer.value))
            foreignWeak
        } finally {
            worker.requestTermination().result
            waitWorkerTermination(worker)
            WinRTPlatformApi.releaseRaw(retained.pointer)
        }
        weak.use {
            repeat(16) { GC.collect() }
            assertNull(retained.weak.get())
            assertNull(weak.resolve(compactOwnerIid))
        }
    }

    @Test
    fun unobserved_target_and_static_type_template_do_not_form_a_root_cycle() {
        val worker = Worker.start()
        val abandoned = try {
            worker.execute(TransferMode.SAFE, { Unit }) {
                registerCompactOwner()
                val target = CompactOwnerTarget(71)
                val weak = WeakReference<Any>(target)
                scopedCompactOwner(target).use { assertEquals(71, readCompactOwner(it.abi)) }
                val definition = checkNotNull(CcwFactoryRegistry.findRegistration(target).augmentedStaticDefinition)
                val template = WeakReference(checkNotNull(definition.preparedCompactOwner))
                ComWrappersSupport.clearRegistriesForTests()
                weak to template
            }.result
        } finally { worker.requestTermination().result; waitWorkerTermination(worker) }
        repeat(16) { GC.collect() }
        assertNull(abandoned.first.get())
        assertNull(abandoned.second.get())
    }

    @Test
    fun concurrent_first_scopes_and_gc_share_one_native_identity() {
        registerCompactOwner()
        val target = CompactOwnerTarget(89)
        val workers = List(4) { Worker.start() }
        try {
            val jobs = workers.map { worker ->
                worker.execute(TransferMode.SAFE, { target }) { value ->
                    var identity = 0L
                    repeat(128) { index ->
                        scopedCompactOwner(value).use { marshaler ->
                            if (identity == 0L) identity = marshaler.abi.value
                            assertEquals(identity, marshaler.abi.value)
                            assertEquals(89, readCompactOwner(marshaler.abi))
                            WinRTPlatformApi.addRefRaw(marshaler.abi)
                            WinRTPlatformApi.releaseRaw(marshaler.abi)
                            if (index % 32 == 0) GC.collect()
                        }
                    }
                    identity
                }
            }
            val pointers = jobs.map { it.result }
            assertTrue(pointers.first() != 0L)
            pointers.forEach { assertEquals(pointers.first(), it) }
            winRTKeepAlive(target)
        } finally {
            workers.forEach { it.requestTermination().result; waitWorkerTermination(it) }
            ComWrappersSupport.clearRegistriesForTests()
        }
    }

    @Test
    fun weak_record_survives_host_adoption_and_overlapping_worker_requests() {
        registerCompactOwner()
        val target = CompactOwnerTarget(101)
        val workers = List(4) { Worker.start() }
        try {
            ComWrappersSupport.createCCWForObject(target, IID.IWeakReferenceSource).use { source ->
                val address = source.pointer.asRawAddress()
                val first = checkNotNull(source.tryGetWeakReference()).use { it.pointer.asRawAddress() }
                assertEquals(0L, kotlin_winrt_capture_binding(address.value))
                scopedCompactOwner(target).close()
                scopedCompactOwner(target).close()
                assertEquals(0L, kotlin_winrt_capture_binding(address.value))
                checkNotNull(platformTryWinRTProjectionInboundBinding(address.value))
                assertNotEquals(0L, kotlin_winrt_capture_binding(address.value))
                val jobs = workers.map { worker ->
                    worker.execute(TransferMode.SAFE, { address.value }) { word ->
                        borrowedCompactOwner(RawAddress(word)).use { checkNotNull(it.tryGetWeakReference()) }
                    }
                }
                val owned = jobs.map { it.result }
                try {
                    val pointers = owned.map { it.pointer.asRawAddress() }
                    assertEquals(workers.size, pointers.distinct().size)
                    assertTrue(first in pointers)
                    owned.forEach { weak ->
                        checkNotNull(weak.resolve(compactOwnerIid)).use { resolved ->
                            assertEquals(101, readCompactOwner(resolved.pointer.asRawAddress()))
                        }
                    }
                    ComWrappersSupport.clearRegistriesForTests()
                    owned.forEach { weak -> checkNotNull(weak.resolve(IID.IUnknown)).close() }
                } finally {
                    owned.forEach { it.close() }
                }
            }
            winRTKeepAlive(target)
        } finally {
            workers.forEach { it.requestTermination().result; waitWorkerTermination(it) }
            ComWrappersSupport.clearRegistriesForTests()
        }
    }

    @Test
    fun owned_references_share_prepared_records_and_survive_cache_retirement() {
        registerCompactOwner()
        val target = CompactOwnerTarget(103)
        try {
            ComWrappersSupport.createCCWForObject(target).use { first ->
                val address = first.pointer.asRawAddress()
                assertEquals(compactOwnerIid, first.interfaceId)
                assertEquals(2, nativeOwnerKind(address.value))
                ComWrappersSupport.createCCWForObject(target, IID.IUnknown).use { unknown ->
                    assertEquals(address, unknown.pointer.asRawAddress())
                }
                ComWrappersSupport.createCCWForObject(target, IID.IWeakReferenceSource).use { weakSource ->
                    assertNotEquals(address, weakSource.pointer.asRawAddress())
                    assertEquals(0L, kotlin_winrt_capture_binding(address.value))
                    ComWrappersSupport.clearRegistriesForTests()
                    assertEquals(103, readCompactOwner(address))
                }
            }
            winRTKeepAlive(target)
        } finally {
            ComWrappersSupport.clearRegistriesForTests()
        }
    }

    @Test
    fun scoped_inspectable_input_exposes_the_compact_identity_on_first_call() {
        registerCompactOwner()
        val target = CompactOwnerTarget(73)
        try {
            val retained = WinRTObjectMarshaller.createInputMarshaler(target).use { first ->
                assertEquals(2, nativeOwnerKind(first.abi.value))
                assertEquals(0L, kotlin_winrt_capture_binding(first.abi.value))
                IUnknownReference(first.abi.asRawComPtr(), IID.IInspectable, preventReleaseOnDispose = true).use { source ->
                    source.queryInterface(compactOwnerIid).getOrThrow()
                }
            }
            retained.use { reference ->
                assertEquals(73, WinRTProjectionIntrinsic.getInt32(reference, 6))
                WinRTObjectMarshaller.createInputMarshaler(target).use { second ->
                    IUnknownReference(second.abi.asRawComPtr(), IID.IInspectable, preventReleaseOnDispose = true).use {
                        assertTrue(reference.sameIdentity(it))
                    }
                }
            }
        } finally { ComWrappersSupport.clearRegistriesForTests() }
    }

    @Test
    fun weak_resolve_can_repin_a_live_target_then_clone_the_pin() {
        fun resolve(adopt: Boolean): IUnknownReference {
            val target = CompactOwnerTarget(317)
            val observer = scopedCompactOwner(target).use { input ->
                if (adopt) checkNotNull(platformTryWinRTProjectionInboundBinding(input.abi.value))
                borrowedCompactOwner(input.abi).use { checkNotNull(it.tryGetWeakReference()) }
            }
            return observer.use { weak ->
                checkNotNull(weak.resolve(compactOwnerIid)).use { first ->
                    checkNotNull(weak.resolve(compactOwnerIid)).also { second ->
                        assertEquals(first.pointer, second.pointer)
                        assertEquals(adopt, kotlin_winrt_capture_binding(second.pointer.value) != 0L)
                        winRTKeepAlive(target)
                    }
                }
            }
        }
        for (adopt in listOf(false, true)) {
            registerCompactOwner()
            try {
                resolve(adopt).use { last ->
                    ComWrappersSupport.clearRegistriesForTests()
                    repeat(4) { GC.collect() }
                    assertEquals(317, WinRTProjectionIntrinsic.getInt32(last, 6))
                }
            } finally { ComWrappersSupport.clearRegistriesForTests() }
        }
    }

    @Test
    fun cached_weak_resolution_follows_a_replaced_default_identity_while_the_old_source_is_still_live() {
        registerCompactOwner()
        val target = CompactOwnerTarget(359)
        try {
            scopedCompactOwner(target).use { original ->
                borrowedCompactOwner(original.abi).use { source ->
                    checkNotNull(source.tryGetWeakReference()).use { observer ->
                        checkNotNull(observer.resolve(compactOwnerIid)).use { first ->
                            assertEquals(original.abi, first.pointer.asRawAddress())
                        }
                        registerCompactOwner()
                        scopedCompactOwner(target).use { replacement ->
                            assertNotEquals(original.abi, replacement.abi)
                            checkNotNull(observer.resolve(compactOwnerIid)).use { current ->
                                assertEquals(replacement.abi, current.pointer.asRawAddress())
                                assertEquals(359, readCompactOwner(original.abi))
                            }
                        }
                    }
                }
            }
            winRTKeepAlive(target)
        } finally { ComWrappersSupport.clearRegistriesForTests() }
    }

    @OptIn(kotlin.concurrent.atomics.ExperimentalAtomicApi::class)
    @Test
    fun first_weak_observer_racing_baseline_retirement_follows_the_live_target() {
        registerCompactOwner()
        val worker = Worker.start()
        try {
            repeat(32) { value ->
                val target = CompactOwnerTarget(value)
                scopedCompactOwner(target).use { original ->
                    val ready = kotlin.concurrent.atomics.AtomicInt(0)
                    val job = worker.execute(TransferMode.SAFE, { original.abi.value to ready }) { (address, barrier) ->
                        borrowedCompactOwner(RawAddress(address)).use { source ->
                            barrier.store(1)
                            while (barrier.load() == 1) Worker.current.park(1L, false)
                            checkNotNull(source.tryGetWeakReference())
                        }
                    }
                    while (ready.load() == 0) Worker.current.park(1L, false)
                    ready.store(2)
                    registerCompactOwner()
                    job.result.use { observer ->
                        scopedCompactOwner(target).use { replacement ->
                            assertNotEquals(original.abi, replacement.abi)
                            checkNotNull(observer.resolve(compactOwnerIid)).use { resolved ->
                                assertEquals(replacement.abi, resolved.pointer.asRawAddress())
                                assertEquals(value, readCompactOwner(original.abi))
                            }
                        }
                    }
                }
            }
        } finally {
            worker.requestTermination().result
            waitWorkerTermination(worker)
            ComWrappersSupport.clearRegistriesForTests()
        }
    }

    @OptIn(kotlin.concurrent.atomics.ExperimentalAtomicApi::class)
    @Test
    fun concurrent_weak_resolution_preserves_identity_during_source_adoption() {
        registerCompactOwner()
        val workers = List(3) { Worker.start() }
        val started = kotlin.concurrent.atomics.AtomicInt(0)
        val adopted = kotlin.concurrent.atomics.AtomicInt(0)
        val target = CompactOwnerTarget(167)
        try {
            scopedCompactOwner(target).use { original ->
                borrowedCompactOwner(original.abi).use { source ->
                    checkNotNull(source.tryGetWeakReference()).use { observer ->
                        val jobs = workers.map { worker ->
                            worker.execute(TransferMode.SAFE, { Triple(observer, started, adopted) }) { (weak, ready, finish) ->
                                fun checkResolve() = checkNotNull(weak.resolve(compactOwnerIid)).use { resolved ->
                                    assertEquals(167, readCompactOwner(resolved.pointer.asRawAddress()))
                                    resolved.pointer.value
                                }
                                ready.addAndFetch(1)
                                val initial = checkResolve()
                                while (finish.load() == 0) assertEquals(initial, checkResolve())
                                repeat(32) { assertEquals(initial, checkResolve()) }
                                initial
                            }
                        }
                        try {
                            while (started.load() < workers.size) Worker.current.park(100L, false)
                            checkNotNull(platformTryWinRTProjectionInboundBinding(original.abi.value))
                        } finally { adopted.store(1) }
                        jobs.forEach { assertEquals(original.abi.value, it.result) }
                    }
                }
            }
        } finally {
            adopted.store(1)
            workers.forEach { it.requestTermination().result; waitWorkerTermination(it) }
            ComWrappersSupport.clearRegistriesForTests()
        }
    }

    @Test
    fun reacquiring_a_compact_baseline_keeps_its_target_rooted_until_the_final_release() {
        registerCompactOwner()
        try {
            fun export(): RetainedCompactOwner {
                val target = CompactOwnerTarget(197)
                val layout = checkNotNull(CcwFactoryRegistry.findRegistration(target).augmentedStaticDefinition)
                val owner = checkNotNull(createCompactManagedCcwOwner(target, layout, compactOwnerIid))
                try {
                    fun retain() = owner.tryAcquireOwnedAbi(compactOwnerIid.abiLowBits, compactOwnerIid.abiHighBits, target)
                    val pointer = retain()
                    assertTrue(!PlatformAbi.isNull(pointer))
                    assertEquals(0u, WinRTPlatformApi.releaseRaw(pointer))
                    GC.collect()
                    assertEquals(pointer, retain())
                    assertEquals(pointer, retain())
                    assertEquals(1u, WinRTPlatformApi.releaseRaw(pointer))
                    return RetainedCompactOwner(pointer, WeakReference<Any>(target))
                } finally {
                    owner.releaseBaseline()
                }
            }
            val exported = export()
            try {
                GC.collect()
                assertRetainedDelegateTarget(exported.weak)
                assertEquals(197, readCompactOwner(exported.pointer))
            } finally {
                assertEquals(0u, WinRTPlatformApi.releaseRaw(exported.pointer))
            }
            repeat(3) { GC.collect() }
            assertNull(exported.weak.get())
        } finally { ComWrappersSupport.clearRegistriesForTests() }
    }

    @Test
    fun weak_resolve_transfers_an_interface_without_adopting_the_source() {
        registerCompactOwner()
        fun resolve(): IUnknownReference {
            val target = CompactOwnerTarget(89)
            return scopedCompactOwner(target).use { input ->
                borrowedCompactOwner(input.abi).use { source ->
                    checkNotNull(source.tryGetWeakReference()).use { weak ->
                        for (iid in listOf(IID.IInspectable, IID.IWeakReferenceSource, IID.IUnknown)) {
                            source.queryInterface(iid).getOrThrow().use { expected ->
                                checkNotNull(weak.resolve(iid)).use { actual ->
                                    assertEquals(expected.pointer.value, actual.pointer.value)
                                }
                            }
                        }
                        checkNotNull(weak.resolve(compactOwnerIid)).also {
                            assertEquals(input.abi, it.pointer.asRawAddress())
                            val pointer = it.pointer.asRawAddress()
                            WinRTPlatformApi.addRefRaw(pointer)
                            assertSame(target, WinRTObjectMarshaller.fromOwnedAbi(pointer))
                            assertSame(target, WinRTObjectMarshaller.fromAbi(pointer))
                            assertEquals(0L, kotlin_winrt_capture_binding(input.abi.value))
                        }
                    }
                }
            }
        }
        try {
            resolve().use {
                ComWrappersSupport.clearRegistriesForTests()
                repeat(4) { GC.collect() }
                assertEquals(89, WinRTProjectionIntrinsic.getInt32(it, 6))
            }
        } finally { ComWrappersSupport.clearRegistriesForTests() }
    }

    @Test
    fun unregistered_closable_uses_a_shared_template_with_independent_targets() {
        ComWrappersSupport.clearRegistriesForTests()
        val first = UnregisteredCompactCloseable()
        val second = UnregisteredCompactCloseable()
        try {
            ComWrappersSupport.createCCWForObject(first, IID.IDisposable).use { a ->
                ComWrappersSupport.createCCWForObject(second, IID.IDisposable).use { b ->
                    val p = a.pointer.asRawAddress()
                    val q = b.pointer.asRawAddress()
                    assertNotEquals(p, q)
                    assertEquals(2, nativeOwnerKind(p.value))
                    assertEquals(PlatformAbi.readPointer(p), PlatformAbi.readPointer(q))
                    assertEquals(0, a.comPtr.withCallPointer { ComVtableInvoker.invoke(it, slot = 6) })
                    assertEquals(1, first.closes)
                    assertEquals(0, second.closes)
                    ComWrappersSupport.clearRegistriesForTests()
                    assertEquals(0, b.comPtr.withCallPointer { ComVtableInvoker.invoke(it, slot = 6) })
                    assertEquals(1, second.closes)
                }
            }
        } finally { ComWrappersSupport.clearRegistriesForTests() }
    }

    @Test
    fun instance_factory_definitions_keep_the_existing_host_path() {
        ComWrappersSupport.clearRegistriesForTests()
        ComWrappersSupport.registerCcwFactory(CompactOwnerTarget::class) { compactOwnerDefinition() }
        val target = CompactOwnerTarget(53)
        try {
            scopedCompactOwner(target).use {
                assertEquals(0, kotlin_winrt_managed_owner_is_instance(it.abi.value))
                assertEquals(53, readCompactOwner(it.abi))
            }
        } finally { ComWrappersSupport.clearRegistriesForTests() }
    }
}

private class UnregisteredCompactCloseable : CompactOwnerProjection, AutoCloseable {
    var closes = 0
    override fun close() { closes++ }
}

private val compactOwnerIid = Guid("3CFC31C5-9F3B-4F30-8530-16A2F218035B")

@WinRTProjectedInterface
private interface CompactOwnerProjection

private class CompactOwnerTarget(val value: Int) : CompactOwnerProjection

private fun compactOwnerDefinition() = WinRTCcwDefinition(
    interfaceDefinitions = listOf(WinRTInspectableInterfaceDefinition(compactOwnerIid, listOf(
        WinRTInspectableMethodDefinition(ComMethodSignature.of(ComAbiValueKind.Pointer),
            winRTProjectionInboundEntryPoint(::readCompactOwnerTarget)),
    ))),
    defaultInterfaceId = compactOwnerIid,
    runtimeClassName = "Tests.CompactOwnerTarget",
)

private fun registerCompactOwner() {
    ComWrappersSupport.clearRegistriesForTests()
    ComWrappersSupport.registerStaticCcwDefinition(CompactOwnerTarget::class, compactOwnerDefinition())
}

private fun scopedCompactOwner(value: Any) = ComWrappersSupport.createCCWForObjectForMarshaling(
    value, compactOwnerIid, declaredReferenceArrayElementType = null, callScoped = true,
)

private fun borrowedCompactOwner(pointer: RawAddress) =
    IUnknownReference(pointer.asRawComPtr(), compactOwnerIid, preventReleaseOnDispose = true)

private fun readCompactOwner(pointer: RawAddress): Int = borrowedCompactOwner(pointer).use {
    WinRTProjectionIntrinsic.getInt32(it, 6)
}

@WinRTProjectionInboundCallSite
private fun readCompactOwnerTarget(value: CompactOwnerTarget): Int = value.value.also {
    TODO("Lowered by the Native inbound call-site compiler")
}

private class RetainedCompactOwner(val pointer: RawAddress, val weak: WeakReference<Any>)

private fun createRetainedCompactOwner(value: Int): RetainedCompactOwner {
    val target = CompactOwnerTarget(value)
    scopedCompactOwner(target).use { marshaler ->
        WinRTPlatformApi.addRefRaw(marshaler.abi)
        return RetainedCompactOwner(marshaler.abi, WeakReference<Any>(target))
    }
}
