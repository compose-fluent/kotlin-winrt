@file:OptIn(kotlin.concurrent.atomics.ExperimentalAtomicApi::class, kotlin.native.runtime.NativeRuntimeApi::class, kotlin.experimental.ExperimentalNativeApi::class)

package io.github.composefluent.winrt.runtime

import kotlin.native.runtime.GC
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

private fun interface CanonicalNumber {
    operator fun invoke(): Int

    companion object {
        val type = WinRTTypeHandle("Test.CanonicalNumber", Guid("cd20a180-ad32-4369-9de8-25cc85216b21"))
        private fun createRcw(owner: WinRTObjectReferenceOwner?): WinRTGeneratedDelegateReference =
            object : WinRTGeneratedDelegateReference(owner), CanonicalNumber {
                override val primaryTypeHandle get() = type
                override fun invoke() = WinRTProjectionIntrinsic.getInt32(nativeObject, WinRTDelegateVftblSlots.Invoke)
            }
        fun own(pointer: RawAddress): WinRTGeneratedDelegateReference =
            checkNotNull(ComWrappersSupport.createRcwForOwnedDelegateResult(pointer, type, ::createRcw))
    }
}

private class HeldProjectedArgument(owner: WinRTObjectReferenceOwner?) :
    WinRTGeneratedDelegateReference(owner), WinRTProjectedDelegate {
    override val primaryTypeHandle get() = CanonicalNumber.type
    override fun createWinRTDelegateHandle(): WinRTDelegateHandle = error("Native argument was not unwrapped")
}

@WinRTProjectionCallSite
private fun passHeldArgument(receiver: ComObjectReference, slot: Int, argument: WinRTProjectedDelegate?): Unit =
    TODO("Lowered to a scoped delegate argument")

class HeldDelegateInputTest {
    @Test
    fun embedded_delegate_survives_nested_call_promotion_and_close_until_native_return() {
        RuntimeScope.initializeSingleThreaded().use {
            for (otherThread in listOf(false, true)) for (fail in listOf(false, true)) {
                checkTransfer(otherThread, fail)
            }
        }
    }

    private fun checkTransfer(otherThread: Boolean, fail: Boolean) {
        val type = CanonicalNumber.type
        val interfaces = listOf(
            WinRTInspectableInterfaceDefinition(type.interfaceId, emptyList()),
            WinRTInspectableInterfaceDefinition(IID.IAgileObject, emptyList(), WinRTComInterfaceBaseKind.IUnknown),
        )
        WinRTInspectableComObject(interfaces, defaultInterfaceId = type.interfaceId).use { host ->
            val initial = host.currentReferenceCount()
            val pointer = checkNotNull(host.tryCreateDetachedReference(type.interfaceId))
            val delegate = constructGeneratedDelegate(pointer.asRawComPtr(), type.interfaceId, ::HeldProjectedArgument)
                as HeldProjectedArgument
            assertNull(delegate.directOwner)
            var depth = 0
            lateinit var receiver: ComObjectReference
            val method = WinRTInspectableMethodDefinition(ComMethodSignature.of(ComAbiValueKind.Pointer)) { args ->
                assertEquals(pointer, args.single() as RawAddress)
                assertEquals(initial + 1, host.currentReferenceCount())
                if (++depth == 1) {
                    passHeldArgument(receiver, 6, delegate)
                    assertTrue(delegate.isDisposed)
                    assertEquals(initial + 1, host.currentReferenceCount())
                    GC.collect()
                    // An independent owner may escape the original call, even on failure.
                    WinRTPlatformApi.addRefRaw(pointer)
                    if (fail) KnownHResults.E_FAIL.value else KnownHResults.S_OK.value
                } else {
                    fun promote() {
                        val shared = delegate.comPtr
                        delegate.close()
                        assertTrue(shared.isDisposed)
                    }
                    if (otherThread) runBlocking(Dispatchers.Default) {
                        RuntimeScope.initializeMultithreaded().use { promote() }
                    } else promote()
                    assertEquals(initial + 1, host.currentReferenceCount())
                    KnownHResults.S_OK.value
                }
            }
            WinRTInspectableComObject(listOf(WinRTInspectableInterfaceDefinition(IID.IInspectable, listOf(method)))).use { sink ->
                sink.createPrimaryReference().use {
                    receiver = it
                    if (fail) {
                        val failure = assertFailsWith<WinRTRuntimeException> { passHeldArgument(it, 6, delegate) }
                        assertEquals(KnownHResults.E_FAIL, failure.hResult)
                    } else passHeldArgument(receiver, 6, delegate)
                    try {
                        assertEquals(2, depth)
                        assertEquals(initial + 1, host.currentReferenceCount())
                        assertFailsWith<WinRTObjectDisposedException> { passHeldArgument(receiver, 6, delegate) }
                        assertEquals(2, depth)
                    } finally {
                        WinRTPlatformApi.releaseRaw(pointer)
                    }
                    assertEquals(initial, host.currentReferenceCount())
                }
            }
        }
    }

    @Test
    fun a_direct_borrowed_delegate_needs_a_distinct_owner_even_when_the_wrapper_is_generated() {
        val type = CanonicalNumber.type
        val iid = type.interfaceId
        WinRTInspectableComObject(
            listOf(WinRTInspectableInterfaceDefinition(iid, emptyList())), defaultInterfaceId = iid,
        ).use { host ->
            val initial = host.currentReferenceCount()
            host.createPrimaryReference().use { external ->
                val argument = HeldProjectedArgument(
                    IUnknownReference(external.pointer, iid, preventReleaseOnDispose = true).comPtr,
                )
                checkNotNull(argument.directOwner)
                var seen = false
                val method = WinRTInspectableMethodDefinition(ComMethodSignature.of(ComAbiValueKind.Pointer)) { args ->
                    assertEquals(external.pointer.asRawAddress(), args.single() as RawAddress)
                    assertEquals(initial + 2, host.currentReferenceCount())
                    argument.close()
                    external.close()
                    assertEquals(initial + 1, host.currentReferenceCount())
                    seen = true
                    KnownHResults.S_OK.value
                }
                WinRTInspectableComObject(listOf(WinRTInspectableInterfaceDefinition(IID.IInspectable, listOf(method)))).use { sink ->
                    sink.createPrimaryReference().use { passHeldArgument(it, 6, argument) }
                }
                assertTrue(seen)
                assertEquals(initial, host.currentReferenceCount())
            }
        }
    }
}

class CanonicalDelegateOwnershipTest {
    private val savedMinimum = GC.minHeapBytes
    private val savedTarget = GC.targetHeapBytes
    private val savedAutotune = GC.autotune

    @BeforeTest
    fun useMinimumHeapForOwnershipTests() {
        // Keep the collector at its configured minimum even if a preceding suite
        // left a large live graph. Restore the original thresholds after each test.
        GC.minHeapBytes = maxOf(savedMinimum, savedTarget, 64L * 1024 * 1024).coerceAtMost(GC.maxHeapBytes)
        GC.targetHeapBytes = GC.minHeapBytes
        GC.autotune = true
    }

    @AfterTest
    fun restoreCollectorSettings() {
        GC.minHeapBytes = savedMinimum
        GC.targetHeapBytes = savedTarget
        GC.autotune = savedAutotune
    }

    @Test
    fun grown_heap_keeps_table_ownership_until_cross_thread_promotion_and_close() {
        GC.minHeapBytes = savedMinimum
        GC.targetHeapBytes = maxOf(savedTarget, savedMinimum * 2 + 1)
        GC.autotune = true
        assertTrue(GC.targetHeapBytes > GC.minHeapBytes)
        val iid = CanonicalNumber.type.interfaceId
        WinRTInspectableComObject(listOf(
            WinRTInspectableInterfaceDefinition(iid, emptyList()),
            WinRTInspectableInterfaceDefinition(IID.IAgileObject, emptyList(), WinRTComInterfaceBaseKind.IUnknown),
        ), defaultInterfaceId = iid).use { host ->
            fun own() = CanonicalNumber.own(checkNotNull(host.tryCreateDetachedReference(iid)))
            val first = own()
            assertTrue(first.hasIdentityBinding())
            GC.collect()
            assertSame(first, own())
            first.beginDelegateCall()
            try {
                runBlocking(Dispatchers.Default) {
                    val promoted = first.comPtr
                    assertFalse(first.hasIdentityBinding())
                    first.close()
                    assertTrue(promoted.isDisposed)
                }
                assertEquals(2, host.currentReferenceCount())
            } finally {
                first.endDelegateCall()
            }
            first.close()
            assertEquals(1, host.currentReferenceCount())
        }
    }

    @kotlin.native.NoInline
    private fun escapeNativeReference(host: WinRTInspectableComObject): InspectableReference {
        val reference = InspectableReference(checkNotNull(host.tryCreateDetachedReference(IID.IInspectable)).asRawComPtr(),
            IID.IInspectable, WinRTObjectReferenceMarshalingType.Agile)
        val wrapper = object : WinRTObjectBase<InspectableReference>(reference, null) {}
        ComWrappersSupport.registerRuntimeClassWrapper(wrapper, reference)
        return wrapper.nativeObject
    }

    @Test
    fun escaped_native_reference_survives_wrapper_collection() {
        WinRTInspectableComObject(listOf(
            WinRTInspectableInterfaceDefinition(IID.IInspectable, emptyList()),
            WinRTInspectableInterfaceDefinition(IID.IAgileObject, emptyList(), WinRTComInterfaceBaseKind.IUnknown),
        )).use { host ->
            escapeNativeReference(host).use { escaped ->
                repeat(4) { GC.collect() }
                assertEquals(2, host.currentReferenceCount())
                assertEquals(escaped.pointer.value, queryComIdentityKey(escaped.pointer.asRawAddress()))
            }
            assertEquals(1, host.currentReferenceCount())
        }
    }

    @Test
    fun changing_the_heap_policy_preserves_existing_native_owners() {
        val iid = CanonicalNumber.type.interfaceId
        val interfaces = listOf(
            WinRTInspectableInterfaceDefinition(iid, emptyList()),
            WinRTInspectableInterfaceDefinition(IID.IAgileObject, emptyList(), baseKind = WinRTComInterfaceBaseKind.IUnknown),
        )
        WinRTInspectableComObject(interfaces, defaultInterfaceId = iid).use { first ->
            WinRTInspectableComObject(interfaces, defaultInterfaceId = iid).use { second ->
                val compact = CanonicalNumber.own(checkNotNull(first.tryCreateDetachedReference(iid)))
                assertTrue(compact.hasIdentityBinding())
                GC.autotune = false
                val independent = CanonicalNumber.own(checkNotNull(second.tryCreateDetachedReference(iid)))
                assertFalse(independent.hasIdentityBinding())
                assertSame(compact, CanonicalNumber.own(checkNotNull(first.tryCreateDetachedReference(iid))))
                GC.autotune = true
                assertSame(independent, CanonicalNumber.own(checkNotNull(second.tryCreateDetachedReference(iid))))
                compact.close()
                independent.close()
                assertEquals(1, first.currentReferenceCount())
                assertEquals(1, second.currentReferenceCount())
            }
        }
    }

    @kotlin.native.NoInline
    private fun dropCanonicalOwner(onRetired: () -> Unit) {
        val iid = CanonicalNumber.type.interfaceId
        val interfaces = listOf(
            WinRTInspectableInterfaceDefinition(iid, emptyList()),
            WinRTInspectableInterfaceDefinition(IID.IAgileObject, emptyList(), baseKind = WinRTComInterfaceBaseKind.IUnknown),
        )
        WinRTInspectableComObject(interfaces, defaultInterfaceId = iid).use { host ->
            host.addCleanupAction { onRetired() }
            val wrapper = CanonicalNumber.own(checkNotNull(host.tryCreateDetachedReference(iid)))
            assertTrue(wrapper.hasIdentityBinding())
            winRTKeepAlive(wrapper)
        }
    }

    @Test
    fun inspecting_and_borrowing_a_returned_delegate_keeps_its_canonical_owner() {
        val type = CanonicalNumber.type
        val interfaces = listOf(
            WinRTInspectableInterfaceDefinition(type.interfaceId, emptyList()),
            WinRTInspectableInterfaceDefinition(IID.IAgileObject, emptyList(), baseKind = WinRTComInterfaceBaseKind.IUnknown),
        )
        WinRTInspectableComObject(interfaces, defaultInterfaceId = type.interfaceId).use { host ->
            val initial = host.currentReferenceCount()
            val pointer = checkNotNull(host.tryCreateDetachedReference(type.interfaceId))
            val wrapper = CanonicalNumber.own(pointer)
            assertEquals(pointer, wrapper.pointer.asRawAddress())
            assertTrue(wrapper.hasIdentityBinding())
            assertFalse(wrapper.hasReferenceTracker)
            assertTrue(PlatformAbi.isNull(wrapper.referenceTrackerHandle))
            assertFalse(wrapper.isAggregated)
            assertTrue(wrapper.isCallableInCurrentContext)
            check(prepareProjectedInterfaceCall(wrapper, type, wrapper) == null)
            try {
                assertTrue(wrapper.hasIdentityBinding())
                assertEquals(pointer, wrapper.pointerForActiveCall().asRawAddress())
                wrapper.close()
                assertFailsWith<WinRTObjectDisposedException> { wrapper.pointer }
                assertEquals(initial + 1, host.currentReferenceCount())
            } finally {
                wrapper.endCall()
            }
            assertEquals(initial, host.currentReferenceCount())
            val closedOwner = wrapper.comPtr
            assertTrue(closedOwner.isDisposed)
            assertSame(closedOwner, wrapper.comPtr)
            closedOwner.close()
            wrapper.close()
            assertEquals(initial, host.currentReferenceCount())
        }
    }

    @Test
    fun comparing_live_interface_addresses_preserves_both_canonical_owners() {
        val iid = CanonicalNumber.type.interfaceId
        val interfaces = listOf(
            WinRTInspectableInterfaceDefinition(iid, emptyList()),
            WinRTInspectableInterfaceDefinition(IID.IAgileObject, emptyList(), baseKind = WinRTComInterfaceBaseKind.IUnknown),
        )
        WinRTInspectableComObject(interfaces, defaultInterfaceId = iid).use { first ->
            WinRTInspectableComObject(interfaces, defaultInterfaceId = iid).use { second ->
                val left = CanonicalNumber.own(checkNotNull(first.tryCreateDetachedReference(iid)))
                left.use {
                    val right = CanonicalNumber.own(checkNotNull(second.tryCreateDetachedReference(iid)))
                    right.use {
                        assertTrue(left.sameIdentity(left))
                        IUnknownReference(left.acquireOwnedPointer(), iid).use { alias ->
                            assertTrue(left.sameIdentity(alias))
                            assertTrue(alias.sameIdentity(left))
                        }
                        assertFalse(left.sameIdentity(right))
                        assertTrue(left.hasIdentityBinding())
                        assertTrue(right.hasIdentityBinding())
                    }
                    assertFailsWith<WinRTObjectDisposedException> { left.sameIdentity(right) }
                }
                assertEquals(1, first.currentReferenceCount())
                assertEquals(1, second.currentReferenceCount())
            }
        }
    }

    @Test
    fun closing_a_delegate_inside_its_factory_preserves_the_incoming_reference_rollback() {
        val type = CanonicalNumber.type
        val interfaces = listOf(
            WinRTInspectableInterfaceDefinition(type.interfaceId, emptyList()),
            WinRTInspectableInterfaceDefinition(IID.IAgileObject, emptyList(), baseKind = WinRTComInterfaceBaseKind.IUnknown),
        )
        WinRTInspectableComObject(interfaces, defaultInterfaceId = type.interfaceId).use { host ->
            host.createPrimaryReference().use { source ->
                val initial = host.currentReferenceCount()
                val closed = object : WinRTGeneratedDelegateReference(null) { override val primaryTypeHandle get() = type }
                assertFailsWith<IllegalStateException> {
                    ComWrappersSupport.createRcwForOwnedDelegateResult<WinRTGeneratedDelegateReference>(
                        source.acquireOwnedPointer().asRawAddress(), type,
                    ) {
                        assertFailsWith<WinRTObjectDisposedException> { closed.comPtr }
                        closed.close()
                        closed
                    }
                }
                assertFailsWith<WinRTObjectDisposedException> { closed.comPtr }
                assertFailsWith<WinRTObjectDisposedException> { closed.hasReferenceTracker }
                closed.close()
                assertEquals(initial, host.currentReferenceCount())
            }
        }
    }

    @Test
    fun reentrant_publication_releases_the_losing_owned_reference_immediately() {
        val type = CanonicalNumber.type
        val interfaces = listOf(
            WinRTInspectableInterfaceDefinition(type.interfaceId, emptyList()),
            WinRTInspectableInterfaceDefinition(IID.IAgileObject, emptyList(), baseKind = WinRTComInterfaceBaseKind.IUnknown),
        )
        WinRTInspectableComObject(interfaces, defaultInterfaceId = type.interfaceId).use { host ->
            host.createPrimaryReference().use { source ->
                val initial = host.currentReferenceCount()
                lateinit var winner: WinRTGeneratedDelegateReference
                fun compete(owner: WinRTObjectReferenceOwner?): WinRTGeneratedDelegateReference {
                    winner = CanonicalNumber.own(source.acquireOwnedPointer().asRawAddress())
                    return object : WinRTGeneratedDelegateReference(owner) { override val primaryTypeHandle get() = type }
                }

                fun checkWinner(result: Any?) {
                    assertSame(winner, result)
                    assertEquals(initial + 1, host.currentReferenceCount())
                    winner.close()
                    assertEquals(initial, host.currentReferenceCount())
                }

                checkWinner(ComWrappersSupport.createRcwForOwnedDelegateResult<WinRTGeneratedDelegateReference>(
                    source.acquireOwnedPointer().asRawAddress(), type, ::compete,
                ))
                // A reentrant publication also wins during an immediate invocation.
                val invocation = object : WinRTTemporaryDelegateInvocation(type, ::compete, reusable = true) {}
                val pointer = source.acquireOwnedPointer().value
                invocation.consumeAfterLookup(pointer, invocation.cachedCandidate(pointer), ::checkWinner)
            }
        }
    }

    @Test
    fun a_collected_identity_releases_com_outside_the_table_lock() {
        val retired = kotlin.concurrent.atomics.AtomicInt(0)
        dropCanonicalOwner {
            // The last COM Release may immediately reenter this nonrecursive table.
            ComWrappersSupport.clearRuntimeCache()
            retired.fetchAndAdd(1)
        }
        repeat(12) { kotlin.native.runtime.GC.collect() }
        assertEquals(1, retired.load())
    }

    @Test
    fun an_identity_owned_delegate_survives_cache_removal_and_releases_its_last_active_lease() {
        // C++/WinRT holds the returned reference until its owner retires. A Native
        // canonical weak entry can hold that reference while the wrapper is unobserved.
        val iid = CanonicalNumber.type.interfaceId
        val interfaces = listOf(
            WinRTInspectableInterfaceDefinition(iid, emptyList()),
            WinRTInspectableInterfaceDefinition(IID.IAgileObject, emptyList(), baseKind = WinRTComInterfaceBaseKind.IUnknown),
        )
        WinRTInspectableComObject(interfaces, defaultInterfaceId = iid).use { host ->
            host.createPrimaryReference().use { source ->
                val initial = host.currentReferenceCount()
                val raw = source.pointer.asRawAddress()
                fun acquire() = CanonicalNumber.own(source.acquireOwnedPointer().asRawAddress())
                val first = acquire()
                assertTrue(first.hasIdentityBinding())
                first.beginDelegateCall()
                WaitedFinalizerReleases.runAfter {
                    first.close()
                    assertEquals(initial + 1, host.currentReferenceCount())
                    assertSame(first, ComWrappersSupport.pendingTemporaryDelegate(raw.value))
                    first.endDelegateCall()
                    assertEquals(initial, host.currentReferenceCount())
                    assertNull(ComWrappersSupport.pendingTemporaryDelegate(raw.value))
                }
                assertTrue(first.comPtr.isDisposed)
                first.comPtr.close()
                assertEquals(initial, host.currentReferenceCount())

                val observed = acquire()
                assertTrue(observed.hasIdentityBinding())
                first.close()
                assertSame(observed, ComWrappersSupport.pendingTemporaryDelegate(raw.value))
                assertSame<Any?>(observed, ComWrappersSupport.findObject(raw, CanonicalNumber::class))
                repeat(4) {
                    assertSame<Any?>(observed, acquire())
                }
                assertTrue(observed.hasIdentityBinding())
                WaitedFinalizerReleases.runAfter {
                    observed.close()
                    assertEquals(initial, host.currentReferenceCount())
                }

                val independent = acquire()
                val shared = independent.comPtr
                assertFalse(independent.hasIdentityBinding())
                ComWrappersSupport.clearRuntimeCache()
                assertFalse(shared.isDisposed)
                shared.close()
                assertEquals(initial, host.currentReferenceCount())

                val displaced = acquire()
                assertTrue(displaced.hasIdentityBinding())
                ComWrappersSupport.clearRuntimeCache()
                assertFalse(displaced.hasIdentityBinding())
                displaced.close()
                assertEquals(initial, host.currentReferenceCount())
            }
        }
    }

}
