package io.github.composefluent.winrt.runtime

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlin.concurrent.atomics.AtomicInt
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

@OptIn(ExperimentalAtomicApi::class)
class ManagedComTrackerOwnershipTest {
    private val iid = Guid("3456f6d4-8e4f-4b58-8ed1-ddb02f14da8e")

    private fun AtomicInt.recordOnce() {
        check(fetchAndAdd(1) == 0)
    }

    @Test
    fun last_release_closes_the_delegate_after_tracker_addref_and_tracker_removal() {
        verifyDelegateRelease(queryDelegate = false, trackerFirst = true)
    }

    @Test
    fun queried_delegate_survives_tracker_removal_until_its_own_release() {
        verifyDelegateRelease(queryDelegate = true, trackerFirst = true)
    }

    @Test
    fun returning_the_com_owner_first_leaves_only_the_tracker_root() {
        verifyDelegateRelease(queryDelegate = true, trackerFirst = false)
    }

    private fun verifyDelegateRelease(queryDelegate: Boolean, trackerFirst: Boolean) {
        val cleaned = AtomicInt(0)
        val invoked = AtomicInt(0)
        WinRTDelegateBridge.createUnitDelegate(iid, emptyList()) { invoked.recordOnce() }.use { handle ->
            val host = handle.host
            handle.addCleanupAction { cleaned.recordOnce() }
            val first = handle.tryAcquireMarshalingReference()
            assertNotEquals(RawAddress.Null, first)
            val target = checkNotNull(host.peek())
            val tracker = WinRTPlatformApi.queryInterfaceRaw(first, IID.IReferenceTrackerTarget)
            assertTrue(tracker.isSuccess)
            fun call(slot: Int) = ComVtableInvoker.invoke(tracker.pointer.asRawComPtr(), slot)

            // Keep the ABI allocation alive solely through IReferenceTrackerTarget.
            assertEquals(1, call(ReferenceTrackerTargetVftblSlots.AddRefFromReferenceTracker))
            assertEquals(0, call(ReferenceTrackerTargetVftblSlots.Peg))
            handle.releaseManagedReferenceForNativeOwnership()
            WinRTPlatformApi.releaseRaw(tracker.pointer)
            WinRTPlatformApi.releaseRaw(first)
            assertEquals(0, host.currentReferenceCount())
            assertEquals(1, host.currentTrackerReferenceCount())
            assertNull(host.strongValue)
            assertFalse(host.needsTrackerCollection())
            assertEquals(0, call(ReferenceTrackerTargetVftblSlots.Unpeg))
            assertTrue(host.needsTrackerCollection())

            // Exercise the actual JVM stub or mingwX64 vtable. A managed acquisition
            // would pin the target itself and hide a missed ownership transition.
            val retained = if (queryDelegate) {
                val queried = WinRTPlatformApi.queryInterfaceRaw(tracker.pointer, iid)
                assertTrue(queried.isSuccess)
                assertEquals(first, queried.pointer)
                queried.pointer
            } else {
                assertTrue(WinRTPlatformApi.addRefRaw(tracker.pointer) > 0u)
                tracker.pointer
            }
            val root = host.strongValue
            assertFalse(host.needsTrackerCollection())
            try {
                if (trackerFirst) assertEquals(0, call(ReferenceTrackerTargetVftblSlots.ReleaseFromReferenceTracker))
                assertEquals(0, cleaned.load())
                assertEquals(1, host.currentReferenceCount())
                if (queryDelegate) {
                    assertEquals(0, ComVtableInvoker.invoke(retained.asRawComPtr(), WinRTDelegateVftblSlots.Invoke))
                    assertEquals(1, invoked.load())
                }
            } finally {
                WinRTPlatformApi.releaseRaw(retained)
                if (!trackerFirst) {
                    assertEquals(0, cleaned.load())
                    assertNull(host.strongValue)
                    assertTrue(host.needsTrackerCollection())
                    assertEquals(0, call(ReferenceTrackerTargetVftblSlots.ReleaseFromReferenceTracker))
                }
            }
            assertEquals(1, cleaned.load())
            assertFalse(host.tryBeginInboundCachePublication())
            assertFalse(host.needsTrackerCollection())
            assertSame(target, root)
            assertNull(host.strongValue)
            winRTKeepAlive(target)
        }
        assertEquals(1, cleaned.load())
    }

    @Test
    fun tracker_control_references_can_outlive_an_unpegged_target_without_reviving_it() {
        val cleaned = AtomicInt(0)
        val (host, tracker) = unpeggedTarget(cleaned)
        repeat(4) { PlatformFinalization.collectForReferenceTracking() }
        assertNull(host.peek())
        // Either QI or AddRef can be the first copy after the target dies.
        val first = WinRTPlatformApi.queryInterfaceRaw(tracker, IID.IUnknown)
        assertTrue(first.isSuccess)
        WinRTPlatformApi.releaseRaw(first.pointer)
        assertEquals(0, host.currentReferenceCount())
        assertEquals(0, cleaned.load())
        val added = WinRTPlatformApi.addRefRaw(tracker)
        val identity = WinRTPlatformApi.queryInterfaceRaw(tracker, IID.IUnknown)
        val control = WinRTPlatformApi.queryInterfaceRaw(tracker, IID.IReferenceTrackerTarget)
        try {
            assertTrue(added > 0u)
            assertTrue(identity.isSuccess)
            assertTrue(control.isSuccess)
            assertEquals(tracker, control.pointer)
            val expired = WinRTPlatformApi.queryInterfaceRaw(tracker, iid)
            if (expired.isSuccess) WinRTPlatformApi.releaseRaw(expired.pointer)
            assertFalse(expired.isSuccess)
            assertEquals(RawAddress.Null, expired.pointer)
            assertNull(host.tryAddReference())
            assertNull(host.tryAddReference(Any()))
            assertFalse(host.tryBeginBorrowedCall(Any()))
            assertNull(host.peek())
            assertEquals(3, host.currentReferenceCount())
        } finally {
            ComVtableInvoker.invoke(tracker.asRawComPtr(), ReferenceTrackerTargetVftblSlots.ReleaseFromReferenceTracker)
            if (control.isSuccess) WinRTPlatformApi.releaseRaw(control.pointer)
            if (identity.isSuccess) WinRTPlatformApi.releaseRaw(identity.pointer)
            if (added > 0u) WinRTPlatformApi.releaseRaw(tracker)
        }
        assertEquals(1, cleaned.load())
        assertFalse(host.tryBeginInboundCachePublication())
    }

    private fun unpeggedTarget(cleaned: AtomicInt): Pair<WinRTInspectableComObject, RawAddress> {
        val captured = Any()
        WinRTDelegateBridge.createUnitDelegate(iid, emptyList()) { winRTKeepAlive(captured) }.use { handle ->
            val host = handle.host
            handle.addCleanupAction { cleaned.recordOnce() }
            val first = handle.tryAcquireMarshalingReference()
            assertNotEquals(RawAddress.Null, first)
            val tracker = WinRTPlatformApi.queryInterfaceRaw(first, IID.IReferenceTrackerTarget)
            assertTrue(tracker.isSuccess)
            assertEquals(1, host.addTrackerReference())
            handle.releaseManagedReferenceForNativeOwnership()
            WinRTPlatformApi.releaseRaw(tracker.pointer)
            WinRTPlatformApi.releaseRaw(first)
            // Model the unpegged interval of a tracker walk without changing
            // global pegging for any other object in the test process.
            host.unpinTracker()
            return host to tracker.pointer
        }
    }

    @Test
    fun an_abi_reference_acquired_before_baseline_retirement_has_an_independent_root() {
        val roots = Roots()
        var cleaned = 0
        val host = ManagedComHostState.Standalone({ cleaned++ }, roots, borrowReady = true)
        assertEquals(1, host.addTrackerReference())
        assertEquals(2, host.addBorrowedReference())
        assertEquals(1, host.releaseBaselineReference())
        assertEquals(0, host.releaseTrackerReference())
        val pinned = roots.com
        assertEquals(0, cleaned)
        host.releaseReference()
        assertEquals(1, cleaned)
        assertTrue(pinned)
        assertFalse(roots.com)
    }

    @Test
    fun adopting_an_in_flight_borrow_keeps_the_escaped_reference_and_restores_fast_borrowing() {
        val roots = Roots()
        val host = ManagedComHostState.Standalone({}, roots, borrowReady = true)
        val target = Any()
        assertTrue(host.tryBeginBorrowedCall(target))
        assertEquals(2, host.addBorrowedReference())
        assertEquals(1, host.addTrackerReference())
        assertEquals(0, host.releaseTrackerReference())
        assertTrue(roots.com)
        host.endBorrowedCall(target)
        assertEquals(1, host.releaseReference())
        assertFalse(roots.com)
        assertTrue(host.tryBeginBorrowedCall(target))
        assertEquals(2, host.addBorrowedReference())
        assertFalse(roots.com)
        assertEquals(1, host.releaseReference())
        host.endBorrowedCall(target)
        assertEquals(0, host.releaseBaselineReference())
    }

    @Test
    fun releasing_an_adopted_borrow_before_its_scope_exits_cannot_close_the_host_twice() {
        val roots = Roots()
        var cleaned = 0
        lateinit var host: ManagedComHostState
        host = ManagedComHostState.Standalone({
            cleaned++
            assertNull(host.tryAddReference())
            assertEquals(0, host.releaseBaselineReference())
        }, roots, borrowReady = true)
        val target = Any()
        assertTrue(host.tryBeginBorrowedCall(target))
        assertEquals(2, host.addBorrowedReference())
        assertEquals(1, host.releaseBaselineReference())
        assertEquals(1, host.addTrackerReference())
        assertTrue(roots.com)
        assertEquals(0, host.releaseTrackerReference())
        assertEquals(0, host.releaseReference())
        assertEquals(1, cleaned)
        host.endBorrowedCall(target)
        assertEquals(1, cleaned)
        assertFalse(host.tryBeginInboundCachePublication())
    }

    @Test
    fun failed_promotion_leaves_the_existing_borrow_intact() {
        for (throwOnPin in listOf(false, true)) {
            val roots = Roots()
            val host = ManagedComHostState.Standalone({}, roots, borrowReady = true)
            val target = Any()
            assertTrue(host.tryBeginBorrowedCall(target))
            assertEquals(2, host.addBorrowedReference())
            roots.allowPin = false
            roots.throwOnPin = throwOnPin
            if (throwOnPin) {
                assertFailsWith<IllegalStateException> { host.addReference(target) }
                assertFailsWith<IllegalStateException> { host.addTrackerReference() }
            } else {
                assertEquals(0, host.addReference(target))
                assertEquals(0, host.addTrackerReference())
            }
            assertFalse(roots.tracker)
            assertFalse(roots.com)
            assertEquals(0, host.currentTrackerReferenceCount())
            assertEquals(2, host.currentReferenceCount())
            roots.allowPin = true
            roots.throwOnPin = false
            host.endBorrowedCall(target)
            assertTrue(roots.com)
            assertEquals(1, host.releaseReference())
            assertEquals(0, host.releaseBaselineReference())
        }
    }

    @Test
    fun only_the_last_tracker_can_restore_borrowing_on_a_live_managed_baseline() {
        val roots = Roots()
        val host = ManagedComHostState.Standalone({}, roots, borrowReady = true)
        assertEquals(1, host.addTrackerReference())
        assertEquals(2, host.addTrackerReference())
        repeat(2) {
            assertEquals(2, host.addBorrowedReference())
            assertTrue(roots.com)
            assertEquals(1, host.releaseReference())
            assertFalse(roots.com)
            assertEquals(1 - it, host.releaseTrackerReference())
        }
        val target = Any()
        assertTrue(host.tryBeginBorrowedCall(target))
        assertEquals(2, host.addBorrowedReference())
        assertFalse(roots.com)
        assertEquals(1, host.releaseReference())
        host.endBorrowedCall(target)
        assertEquals(0, host.releaseBaselineReference())
    }

    @Test
    fun an_expired_tracker_keeps_only_control_owners_until_the_last_copy_is_returned() {
        val roots = Roots()
        var cleaned = 0
        val host = ManagedComHostState.Standalone({ cleaned++ }, roots, borrowReady = true)
        assertEquals(1, host.addTrackerReference())
        assertEquals(0, host.releaseBaselineReference())
        roots.allowPin = false
        host.unpinTracker()
        assertEquals(KnownHResults.E_POINTER, host.queryInterface(iid) { "expired" }.hResult)
        assertEquals(KnownHResults.S_OK, host.queryInterface(IID.IUnknown) { "identity" }.hResult)
        assertEquals(0, host.releaseTrackerReference())
        assertEquals(2, host.addBorrowedReference())
        assertNull(host.tryAddReference())
        assertEquals(KnownHResults.E_POINTER, host.queryInterface(iid) { "expired" }.hResult)
        assertEquals(1, host.releaseReference())
        assertEquals(0, cleaned)
        assertEquals(0, host.releaseReference())
        assertEquals(1, cleaned)
        assertEquals(0, roots.comUnpins)
    }

    @Test
    fun concurrent_first_owners_share_one_com_root_after_the_tracker_leaves() = runBlocking {
        repeat(16) {
            val roots = Roots()
            val cleaned = AtomicInt(0)
            val host = ManagedComHostState.Standalone({ cleaned.recordOnce() }, roots, borrowReady = true)
            assertEquals(1, host.addTrackerReference())
            assertEquals(0, host.releaseBaselineReference())
            val start = CompletableDeferred<Unit>()
            val owners = List(4) {
                async(Dispatchers.Default) {
                    start.await()
                    host.addBorrowedReference()
                }
            }
            start.complete(Unit)
            assertEquals(listOf(1, 2, 3, 4), owners.map { it.await() }.sorted())
            assertEquals(0, host.releaseTrackerReference())
            assertTrue(roots.com)
            repeat(4) { remaining -> assertEquals(3 - remaining, host.releaseReference()) }
            assertEquals(1, roots.comUnpins)
            assertEquals(1, cleaned.load())
        }
    }

    @Test
    fun concurrent_final_com_and_tracker_releases_clean_up_exactly_once() = runBlocking {
        repeat(64) {
            val cleaned = AtomicInt(0)
            val host = ManagedComHostState.Standalone({ cleaned.recordOnce() }, Roots(), borrowReady = true)
            assertEquals(1, host.addTrackerReference())
            assertEquals(0, host.releaseBaselineReference())
            assertEquals(1, host.addBorrowedReference())
            val start = CompletableDeferred<Unit>()
            val com = async(Dispatchers.Default) {
                start.await()
                host.releaseReference()
            }
            val tracker = async(Dispatchers.Default) {
                start.await()
                host.releaseTrackerReference()
            }
            start.complete(Unit)
            assertEquals(0, com.await())
            assertEquals(0, tracker.await())
            assertEquals(1, cleaned.load())
            assertFalse(host.tryBeginInboundCachePublication())
        }
    }

    private class Roots : ManagedComRootReference {
        var com = false
        var comUnpins = 0
        var tracker = false
        var allowPin = true
        var throwOnPin = false

        override fun tryPin(knownManagedValue: Any?): Boolean {
            check(!throwOnPin)
            if (!allowPin) return false
            com = true
            return true
        }

        override fun unpin() {
            comUnpins++
            com = false
        }

        override fun tryPinTracker(): Boolean {
            tracker = true
            return true
        }
        override fun unpinTracker() { tracker = false }
    }
}
