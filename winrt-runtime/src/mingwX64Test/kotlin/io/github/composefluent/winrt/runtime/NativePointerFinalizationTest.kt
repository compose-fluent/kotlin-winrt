@file:OptIn(
    kotlinx.cinterop.ExperimentalForeignApi::class,
    kotlin.concurrent.atomics.ExperimentalAtomicApi::class,
    kotlin.native.runtime.NativeRuntimeApi::class,
    kotlin.native.concurrent.ObsoleteWorkersApi::class,
    kotlin.native.internal.InternalForKotlinNative::class,
    kotlin.ExperimentalStdlibApi::class,
)
@file:Suppress("DEPRECATION", "INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")

package io.github.composefluent.winrt.runtime

import kotlin.concurrent.atomics.AtomicInt
import kotlin.native.concurrent.TransferMode
import kotlin.native.concurrent.Worker
import kotlin.native.concurrent.waitWorkerTermination
import kotlin.native.runtime.GC
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.cinterop.*
import platform.windows.GetCurrentThreadId

// C++/WinRT IUnknown owns one Release without a managed root. The Native
// adaptation must preserve that ownership through explicit close and GC.
class NativePointerFinalizationTest {
    @Test
    fun closed_vector_keeps_one_compact_owner_until_the_last_read_finishes() {
        val strings = WinRTReferenceValueAdapters.string
        val pointer = WinRTListProjection.fromManaged(mutableListOf(""), strings)
        val releases = AtomicInt(0)
        checkNotNull(WinRTInspectableComObject.findRegisteredInboundBinding(pointer)).host.addCleanupAction {
            releases.fetchAndAdd(1)
        }
        checkNotNull(WinRTListProjection.fromAbi(pointer, strings)).use { list ->
            val reference = list.nativeObject
            kotlin.test.assertNull(reference.comPtr.installedSupport)
            kotlin.test.assertSame(list, WinRTListProjection.fromBorrowedAbi(pointer, strings))
            list.add("second\u0000\uD83D\uDE03")
            assertEquals("", list[0])
            assertEquals("second\u0000\uD83D\uDE03", list[1])
            kotlin.test.assertNull(reference.comPtr.installedSupport)
            assertEquals(1u, WinRTInspectableComObject.tryProbeReferenceCount(pointer))
            val lease = reference.beginCallWithState()
            try {
                list.close()
                assertEquals(0, releases.load())
                assertEquals(pointer.asRawComPtr(), reference.pointerForCallState(lease))
            } finally {
                reference.endCallWithState(lease)
            }
        }
        assertEquals(1, releases.load())
    }

    @Test
    fun typed_factory_result_keeps_its_pointer_through_close_and_releases_a_failed_wrapper_once() = withPointer { pointer ->
        // C++/WinRT factory CreateInstance returns take_ownership_from_abi.
        // An active Kotlin call borrows that reference until its last lease ends.
        val agile = WinRTObjectReferenceMarshalingType.Agile
        val before = pointerReleases.load()
        val result = winRTAdoptInspectableFactoryResult(pointer.value, 0, IID.IInspectable, agile)
        val lease = result.beginCallWithState()
        try {
            check(result.comPtr.installedSupport == null)
            result.close()
            assertEquals(pointer.asRawComPtr(), result.pointerForCallState(lease))
            assertEquals(before, pointerReleases.load())
        } finally {
            result.endCallWithState(lease)
        }
        result.close()
        assertEquals(before + 1, pointerReleases.load())

        val expected = IllegalStateException("Wrapper construction failed")
        val failure = kotlin.test.assertFailsWith<IllegalStateException> {
            createReferenceForOwnedInterfaceResult<InspectableReference>(pointer, IID.IInspectable, agile) {
                throw expected
            }
        }
        kotlin.test.assertSame(expected, failure)
        assertEquals(before + 2, pointerReleases.load())
    }

    @Test
    fun generated_delegate_owns_projection_children_after_materialization() = withPointer { pointer ->
        val type = WinRTTypeHandle("test.DelegateWithChildren", IID.IUnknown)
        val delegate = object : WinRTGeneratedDelegateReference(null) {
            override val primaryTypeHandle get() = type
        }
        delegate.attachRegistration(createNativeAgilePointerRegistration(pointer), pointer.asRawComPtr())
        val child = IUnknownReference(createProjectedResultOwner(
            pointer.asRawComPtr(), IID.IUnknown, WinRTObjectReferenceMarshalingType.Agile,
        ))
        val before = pointerReleases.load()
        delegate.beginDelegateCall()
        delegate.ownInterfaceReference(child)
        val state = delegate.projectedObjectState
        delegate.close()
        assertTrue(child.isDisposed)
        assertEquals(before + 1, pointerReleases.load())
        kotlin.test.assertSame(state, delegate.projectedObjectState)
        delegate.endDelegateCall()
        delegate.close()
        assertEquals(before + 2, pointerReleases.load())
    }

    @Test
    fun generated_delegate_transfers_inflight_calls_and_final_release_to_a_shared_owner() = withPointer { pointer ->
        val type = WinRTTypeHandle("test.InlineDelegate", IID.IUnknown)
        val raw = pointer.asRawComPtr()
        val delegates = List(256) {
            object : WinRTGeneratedDelegateReference(null) {
                override val primaryTypeHandle get() = type
            }.also {
                it.attachRegistration(createNativeAgilePointerRegistration(pointer), raw)
                check(it.beginCallWithState() == null)
            }
        }
        val ready = AtomicInt(0)
        val go = AtomicInt(0)
        val workers = List(3) { Worker.start() }
        try {
            val jobs = workers.mapIndexed { role, worker ->
                worker.execute(TransferMode.SAFE, { Triple(role, delegates, ready to go) }) { (action, values, flags) ->
                    flags.first.fetchAndAdd(1)
                    while (flags.second.load() == 0) platform.windows.Sleep(0u)
                    for (value in values) {
                        when (action) {
                            0 -> value.comPtr.support
                            1 -> value.close()
                            else -> try {
                                val call = value.beginCallWithState()
                                try { check(value.pointerForCallState(call) == value.leasedPointer) }
                                finally { value.endCallWithState(call) }
                            } catch (_: WinRTObjectDisposedException) { }
                        }
                    }
                }
            }
            val deadline = platform.windows.GetTickCount64() + 10000uL
            while (ready.load() != 3 && platform.windows.GetTickCount64() < deadline) platform.windows.Sleep(1u)
            assertEquals(3, ready.load())
            go.store(1)
            jobs.forEach { it.result }
            assertEquals(0, pointerReleases.load())
            delegates.forEach {
                check(it.isDisposed && it.pointerForCallState(null) == raw)
                it.endCallWithState(null)
                it.close()
            }
            assertEquals(delegates.size, pointerReleases.load())
        } finally {
            go.store(1)
            workers.forEach { it.requestTermination().result; waitWorkerTermination(it) }
        }
    }

    @Test
    fun transferred_agile_pointer_keeps_nested_calls_alive_across_close_and_promotion() = withPointer { pointer ->
        val raw = pointer.asRawComPtr()
        for (promote in listOf(false, true)) {
            val owner = createProjectedResultOwner(raw, IID.IUnknown, WinRTObjectReferenceMarshalingType.Agile)
            val reference = IUnknownReference(owner)
            check(owner.installedSupport == null)
            val prior = pointerReleases.load()
            val lease = reference.beginCallWithState()
            try {
                owner.withCallPointer {
                    check(it == raw && reference.pointerForCallState(lease) == raw)
                    check(!reference.hasReferenceTracker && !reference.isAggregated && reference.isCallableInCurrentContext)
                    check(PlatformAbi.isNull(reference.referenceTrackerHandle))
                    check(owner.installedSupport == null)
                    if (promote) check(owner.support.loadLifetime() == 2)
                    owner.close()
                    check(owner.isDisposed && reference.pointerForCallState(lease) == raw)
                    kotlin.test.assertFailsWith<WinRTObjectDisposedException> { reference.beginCall() }
                    assertEquals(prior, pointerReleases.load())
                }
                assertEquals(prior, pointerReleases.load())
            } finally {
                reference.endCallWithState(lease)
            }
            owner.close()
            assertEquals(prior + 1, pointerReleases.load())
        }
    }

    @Test
    fun first_call_racing_close_releases_each_transferred_pointer_once() = withPointer { pointer ->
        val owners = List(256) { createProjectedResultOwner(pointer.asRawComPtr(), IID.IUnknown, WinRTObjectReferenceMarshalingType.Agile) }
        val workers = List(4) { Worker.start() }
        try {
            val jobs = workers.mapIndexed { i, worker ->
                worker.execute(TransferMode.SAFE, { owners to i }) { (shared, i) ->
                    for (owner in shared) {
                        if (i and 1 == 0) owner.close() else {
                            try {
                                owner.withCallPointer {
                                    if (i == 3) owner.support.throwIfDisposed()
                                    check(!PlatformAbi.isNull(it))
                                }
                            }
                            catch (_: WinRTObjectDisposedException) { }
                        }
                    }
                }
            }
            jobs.forEach { it.result }
            owners.forEach { it.close() }
            assertEquals(owners.size, pointerReleases.load())
        } finally {
            workers.forEach { it.requestTermination().result; waitWorkerTermination(it) }
        }
    }

    @Test
    fun held_agile_owners_do_not_add_external_gc_roots() = withPointer { pointer ->
        abandon(pointer, 1, close = true)
        drain()
        val roots = requireNotNull(GC.lastGCInfo).rootSet.stableReferences
        val held = List(1024) { owner(pointer) }
        drain()
        assertEquals(roots, requireNotNull(GC.lastGCInfo).rootSet.stableReferences)
        held.forEach { it.close() }
    }

    @Test
    fun explicit_context_close_drops_the_cleanup_roots_while_the_owners_are_still_held() = withPointer { pointer ->
        RuntimeScope.initializeMultithreaded().use {
            val held = List(64) {
                ComPtr.createForOwnedAbi(
                    pointer.asRawComPtr(), IID.IUnknown, marshalingType = WinRTObjectReferenceMarshalingType.Standard,
                )
            }
            drain()
            val open = requireNotNull(GC.lastGCInfo).rootSet.stableReferences
            held.forEach { it.close() }
            drain()
            val closed = requireNotNull(GC.lastGCInfo).rootSet.stableReferences
            winRTKeepAlive(held)
            assertTrue(open - closed >= held.size)
            assertEquals(held.size, pointerReleases.load())
        }
    }

    @Test
    fun repeated_abandoned_and_closed_owners_release_exactly_once() = withPointer { pointer ->
        repeat(8) {
            abandon(pointer, 4096, close = false)
            abandon(pointer, 4096, close = true)
            drain()
        }
        assertEquals(65536, pointerReleases.load())
    }

    @Test
    fun concurrent_close_keeps_the_native_record_alive_until_all_calls_finish() = withPointer { pointer ->
        val reference = owner(pointer)
        val workers = List(4) { Worker.start() }
        try {
            val jobs = workers.map { worker ->
                worker.execute(TransferMode.SAFE, { reference }) { shared ->
                    repeat(1024) { shared.close() }
                }
            }
            repeat(4) { GC.collect() }
            jobs.forEach { it.result }
            assertEquals(1, pointerReleases.load())
        } finally {
            workers.forEach { it.requestTermination().result; waitWorkerTermination(it) }
        }
    }

    @Test
    fun concurrent_promotion_and_close_transfer_the_cleanup_state_once() = withPointer { pointer ->
        val references = List(128) { owner(pointer) }
        val workers = List(4) { Worker.start() }
        try {
            val jobs = workers.mapIndexed { index, worker ->
                worker.execute(TransferMode.SAFE, { references to index }) { (shared, mode) ->
                    repeat(16) {
                        shared.forEach { reference ->
                            if (mode and 1 == 0) {
                                reference.support.retainFinalizerStateIfRequired(reference.support)
                            } else {
                                reference.close()
                            }
                        }
                    }
                }
            }
            repeat(4) { GC.collect() }
            jobs.forEach { it.result }
            references.forEach { it.close() }
            assertEquals(128, pointerReleases.load())
        } finally {
            workers.forEach { it.requestTermination().result; waitWorkerTermination(it) }
        }
    }

    @Test
    fun pointer_only_finalizer_hands_release_to_the_waiting_thread() = withPointer { pointer ->
        WaitedFinalizerReleases.runAfter {
            abandon(pointer, 1, close = false)
            repeat(4) { GC.collect() }
            assertEquals(0, pointerReleases.load())
        }
        assertEquals(1, pointerReleases.load())
        assertEquals(GetCurrentThreadId().toInt(), pointerReleaseThread.load())
    }

    @Test
    fun tracker_barrier_keeps_callbacks_and_agile_releases_ordered_across_reuse() = withPointer { pointer ->
        ReferenceTrackerInteropTest.FakeReferenceTrackerHost.create().use { host ->
            val reference = IInspectableReference(host.objectPointer.asRawComPtr(), IID.IInspectable)
            assertTrue(reference.tryInitializeReferenceTracker())
            val observed = mutableListOf<Int>()
            try {
                host.onReferenceTrackingStarted = {
                    check(ReferenceTrackerManager.deferFinalizerRelease { observed += pointerReleases.load() })
                    repeat(17) { WaitedFinalizerReleases.releaseAgilePointer(pointer) }
                    check(ReferenceTrackerManager.deferFinalizerRelease { observed += pointerReleases.load() })
                    repeat(2) { WaitedFinalizerReleases.releaseAgilePointer(pointer) }
                }
                repeat(2) { ReferenceTrackerManager.collect() }
                assertEquals(listOf(0, 17, 19, 36), observed)
                assertEquals(38, pointerReleases.load())
                assertEquals(GetCurrentThreadId().toInt(), pointerReleaseThread.load())
            } finally {
                reference.close()
                host.releaseDisconnectedReferenceSources()
            }
        }
    }

    @Test
    fun native_release_run_yields_when_a_waiter_starts_inside_release() = withPointer { pointer ->
        val phase = AtomicInt(0)
        val waiter = Worker.start()
        val result = waiter.execute(TransferMode.SAFE, { phase }) { state ->
            while (state.load() == 0) platform.windows.Sleep(1u)
            WaitedFinalizerReleases.runAfter {
                if (state.compareAndSet(1, 2)) {
                    while (state.load() == 2) platform.windows.Sleep(1u)
                }
            }
        }
        try {
            ComAbiInteropBridge.createRawInt32Callback(listOf(ComAbiValueKind.Pointer)) {
                phase.store(1)
                val deadline = platform.windows.GetTickCount64() + 5000uL
                while (phase.load() == 1 && platform.windows.GetTickCount64() < deadline) platform.windows.Sleep(1u)
                0
            }.use { release ->
                PlatformAbi.confinedScope().use { scope ->
                    val table = PlatformAbi.allocatePointerArray(scope, 3)
                    PlatformAbi.writePointerAt(table, 2, release.pointer)
                    val first = PlatformAbi.allocatePointerSlot(scope)
                    PlatformAbi.writePointer(first, table)
                    val words = longArrayOf(first.value, pointer.value, pointer.value)
                    assertEquals(1, PlatformFinalization.releaseAgilePointerRun(words, 0, words.size))
                    assertEquals(0, pointerReleases.load())
                    WaitedFinalizerReleases.releaseAgilePointer(pointer)
                    WaitedFinalizerReleases.releaseAgilePointer(pointer)
                    assertEquals(0, pointerReleases.load())
                }
            }
        } finally {
            phase.store(3)
            result.result
            waiter.requestTermination().result
            waitWorkerTermination(waiter)
        }
        assertEquals(2, pointerReleases.load())
    }

    // C++/WinRT's owner exchanges and releases its pointer once. The Native
    // runtime must preserve that release across a last-waiter handoff as well.
    @Test
    fun waiting_agile_releases_keep_order_across_callbacks_and_failures() = withPointer { pointer ->
        val first = IllegalStateException("first")
        val second = IllegalArgumentException("second")
        val observed = mutableListOf<Int>()
        val failure = kotlin.test.assertFailsWith<IllegalStateException> {
            WaitedFinalizerReleases.runAfter {
                repeat(35) { WaitedFinalizerReleases.releaseAgilePointer(pointer) }
                WaitedFinalizerReleases.defer {
                    observed += pointerReleases.load()
                    throw first
                }
                WaitedFinalizerReleases.runAfter {
                    repeat(43) { WaitedFinalizerReleases.releaseAgilePointer(pointer) }
                }
                WaitedFinalizerReleases.defer {
                    observed += pointerReleases.load()
                    throw second
                }
                WaitedFinalizerReleases.releaseAgilePointer(pointer)
                assertEquals(0, pointerReleases.load())
            }
        }
        kotlin.test.assertSame(first, failure)
        assertEquals(listOf(second), failure.suppressedExceptions)
        assertEquals(listOf(35, 78), observed)
        assertEquals(79, pointerReleases.load())
        assertEquals(GetCurrentThreadId().toInt(), pointerReleaseThread.load())
    }


    @Test
    fun borrowed_parameter_owns_one_reference_after_source_close() = withPointer { pointer ->
        val source = IUnknownReference(owner(pointer))
        val type = WinRTTypeHandle("test.ParameterOwner", IID.IUnknown)
        val parameter = winRTProjectionMarshaler(source, type)
        try {
            assertEquals(1, pointerAddRefs.load())
            source.close()
            assertEquals(pointer, parameter.abi)
            assertEquals(1, pointerReleases.load())
            val workers = List(2) { Worker.start() }
            try {
                workers.map { worker ->
                    worker.execute(TransferMode.SAFE, { parameter }) { shared -> repeat(64) { shared.close() } }
                }.forEach { it.result }
            } finally {
                workers.forEach { it.requestTermination().result }
            }
            assertEquals(2, pointerReleases.load())
        } finally {
            parameter.close()
            source.close()
        }
    }

    @Test
    fun scoped_input_defers_source_close_and_allows_the_callee_to_retain_it() = withPointer { pointer ->
        val source = IUnknownReference(owner(pointer))
        val type = WinRTTypeHandle("test.ScopedParameter", IID.IUnknown)
        val reference = checkNotNull(projectedInterfaceReference(source, type))
        check(prepareProjectedInterfaceCall(source, type, reference) == null)
        try {
            assertEquals(0, pointerAddRefs.load())
            source.close()
            assertEquals(0, pointerReleases.load())
            assertEquals(pointer, reference.pointerForActiveCall().asRawAddress())
            WinRTPlatformApi.addRefRaw(pointer)
        } finally {
            reference.endCall()
        }
        assertEquals(1, pointerAddRefs.load())
        assertEquals(1, pointerReleases.load())
        WinRTPlatformApi.releaseRaw(pointer)
        assertEquals(2, pointerReleases.load())
    }

    private fun owner(pointer: RawAddress) = ComPtr.create(
        pointer.asRawComPtr(), IID.IUnknown, knownFreeThreaded = true,
    )

    private fun abandon(pointer: RawAddress, count: Int, close: Boolean) {
        repeat(count) {
            val reference = owner(pointer)
            if (close) { reference.close(); reference.close() }
        }
    }

    private fun drain() {
        repeat(8) { PlatformFinalization.drain() }
    }

    private fun withPointer(block: (RawAddress) -> Unit) = memScoped {
        drain()
        pointerAddRefs.store(0)
        pointerReleases.store(0)
        pointerReleaseThread.store(0)
        val vtable = allocArray<COpaquePointerVar>(3)
        vtable[0] = staticCFunction(::queryAgilePointerInterface)
        vtable[1] = staticCFunction(::recordPointerAddRef)
        vtable[2] = staticCFunction(::recordPointerRelease)
        val instance = alloc<COpaquePointerVar>()
        instance.value = vtable
        try {
            block(RawAddress(instance.ptr.rawValue.toLong()))
        } finally {
            drain()
        }
    }
}

private val pointerAddRefs = AtomicInt(0)
private val pointerReleases = AtomicInt(0)

private fun queryAgilePointerInterface(
    pointer: COpaquePointer?,
    iid: COpaquePointer?,
    result: CPointer<COpaquePointerVar>?,
): Int {
    if (result == null) return KnownHResults.E_POINTER.value
    result.pointed.value = null
    if (pointer == null || iid == null) return KnownHResults.E_POINTER.value
    val requested = PlatformAbi.readGuid(RawAddress(iid.rawValue.toLong()))
    if (requested != IID.IUnknown && requested != IID.IAgileObject) return KnownHResults.E_NOINTERFACE.value
    result.pointed.value = pointer
    recordPointerAddRef(pointer)
    return KnownHResults.S_OK.value
}

private fun recordPointerAddRef(@Suppress("UNUSED_PARAMETER") pointer: COpaquePointer?): UInt {
    pointerAddRefs.fetchAndAdd(1)
    return 2u
}
private val pointerReleaseThread = AtomicInt(0)

private fun recordPointerRelease(@Suppress("UNUSED_PARAMETER") pointer: COpaquePointer?): UInt {
    pointerReleases.fetchAndAdd(1)
    pointerReleaseThread.store(GetCurrentThreadId().toInt())
    return 0u
}
