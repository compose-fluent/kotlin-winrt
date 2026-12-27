package io.github.composefluent.winrt.runtime

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(InternalWinRTApi::class)
class ManagedProjectionCcwLifetimeTest {
    @Test
    fun state_promotion_racing_first_publication_preserves_the_winning_owner() {
        if (!useCompactManagedCcwOwner) return
        ComWrappersSupport.clearRegistriesForTests()
        try {
            ComWrappersSupport.registerStaticCcwDefinition(Owner::class, compactDefinition())
            val type = WinRTTypeHandle("test.Owner", interfaceId)
            val targets = Array<Any>(64) { Owner() }
            val calls = arrayOfNulls<ManagedProjectionCall>(targets.size)
            val states = arrayOfNulls<WinRTManagedProjectionState>(targets.size)
            runReferenceContentionWorkers(2) { worker ->
                targets.forEachIndexed { index, target ->
                    if (worker == 0) states[index] = (target as WinRTManagedProjectionLifetimeOwner).winRTManagedProjectionState()
                    else calls[index] = assertNotNull(beginManagedProjectionCall(target, type))
                }
            }
            targets.forEachIndexed { index, target ->
                val owner = target as WinRTManagedProjectionLifetimeOwner
                val state = assertNotNull(states[index])
                val call = assertNotNull(calls[index])
                try {
                    assertTrue(owner.winRTReadManagedProjectionBinding() === state)
                    assertEquals(call.abi, state.tryBorrowAbi(interfaceId))
                    assertTrue(!owner.winRTCompareAndSetManagedProjectionBinding(null, call))
                } finally {
                    endManagedProjectionCall(call, target)
                }
            }
        } finally {
            ComWrappersSupport.clearRegistriesForTests()
        }
    }

    @Test
    fun direct_slot_publishes_one_identity_and_rejects_retired_readers() {
        if (!useCompactManagedCcwOwner) return
        ComWrappersSupport.clearRegistriesForTests()
        val target: Any = Owner()
        val owner = target as WinRTManagedProjectionLifetimeOwner
        val type = WinRTTypeHandle("test.Owner", interfaceId)
        try {
            assertNull(owner.winRTReadManagedProjectionBinding())
            var retired: CompactCallOwner? = null
            repeat(2) {
                ComWrappersSupport.registerStaticCcwDefinition(Owner::class, compactDefinition())
                val calls = arrayOfNulls<ManagedProjectionCall>(4)
                runReferenceContentionWorkers(calls.size) { worker ->
                    calls[worker] = assertNotNull(beginManagedProjectionCall(target, type))
                }
                val current = owner.winRTReadManagedProjectionBinding() as CompactCallOwner
                assertTrue(current !== retired)
                assertTrue(calls.all { it === current })
                val other = assertNotNull(current.beginCall(IID.IInspectable))
                try {
                    assertEquals(other.abi, tryBorrowWinRTManagedInspectableAbi(target))
                } finally {
                    endManagedProjectionCall(other, target)
                    calls.forEach { endManagedProjectionCall(assertNotNull(it), target) }
                }
                ComWrappersSupport.clearRegistriesForTests()
                assertNull(current.beginCall(interfaceId))
                assertEquals(RawAddress.Null, tryBorrowWinRTManagedInspectableAbi(target))
                assertEquals(RawAddress.Null, tryBorrowWinRTManagedProjectionAbi(target, type))
                retired = current
            }
        } finally {
            ComWrappersSupport.clearRegistriesForTests()
            winRTKeepAlive(target)
        }
    }

    @Test
    fun concurrent_compact_publication_and_reset_keep_one_identity() {
        if (!useCompactManagedCcwOwner) return
        ComWrappersSupport.clearRegistriesForTests()
        val value: Any = Owner()
        val state = (value as WinRTManagedProjectionLifetimeOwner).winRTManagedProjectionState()!!
        ComWrappersSupport.registerStaticCcwDefinition(Owner::class, compactDefinition())
        try {
            repeat(3) {
                val pointers = LongArray(4)
                runReferenceContentionWorkers(pointers.size) { index ->
                    ComWrappersSupport.createCCWForObjectForMarshaling(value, interfaceId, null, callScoped = true)
                        .use { pointers[index] = it.abi.value }
                }
                assertTrue(pointers.all { it != 0L && it == pointers[0] })
                assertEquals(pointers[0], state.tryBorrowAbi(interfaceId).value)
                ManagedProjectionCcwRegistry.clear()
                assertEquals(RawAddress.Null, state.tryBorrowAbi(interfaceId))
                ComWrappersSupport.clearRegistriesForTests()
                ComWrappersSupport.registerStaticCcwDefinition(Owner::class, compactDefinition())
            }
        } finally {
            ComWrappersSupport.clearRegistriesForTests()
            winRTKeepAlive(value)
        }
    }

    @Test
    fun first_call_close_is_idempotent_across_adoption_and_weak_resolution() {
        if (!useCompactManagedCcwOwner) return
        ComWrappersSupport.clearRegistriesForTests()
        val target: Any = Owner()
        ComWrappersSupport.registerStaticCcwDefinition(Owner::class, compactDefinition())
        try {
            val first = ComWrappersSupport.createCCWForObjectForMarshaling(target, interfaceId, null, callScoped = true)
            val pointer = first.abi
            var cleanups = 0
            first.use {
                val unknown = assertNotNull(tryQueryComInterface(pointer, IID.IUnknown))
                IUnknownReference(unknown.asRawComPtr()).use { reference ->
                    assertNotNull(reference.tryGetWeakReference()).use { weak ->
                        assertNotNull(weak.resolve(interfaceId)).use { resolved ->
                            assertEquals(pointer, resolved.pointer.asRawAddress())
                        }
                    }
                }
                val state = (target as WinRTManagedProjectionLifetimeOwner).winRTManagedProjectionState()!!
                assertNotNull(state.ownedBinding)
                assertEquals(pointer, state.tryBorrowAbi(interfaceId))
                val owner = state.ownedBinding!!.cache as CompactCallOwner
                val host = assertNotNull(owner.hostOrNull())
                assertTrue(host.get() === target)
                host.addCleanupAction { cleanups++ }
            }
            first.close()
            assertNotNull(ComWrappersSupport.tryAcquireCachedCCWCallLease(target, interfaceId)).use {
                assertEquals(pointer, it.abi)
                ManagedProjectionCcwRegistry.clear()
                assertEquals(0, cleanups)
            }
            assertEquals(1, cleanups)
        } finally {
            ComWrappersSupport.clearRegistriesForTests()
            winRTKeepAlive(target)
        }
    }

    @Test
    fun compact_calls_keep_the_baseline_until_the_last_overlapping_call_exits() {
        if (!useCompactManagedCcwOwner) return
        ComWrappersSupport.clearRegistriesForTests()
        val target: Any = Owner()
        ComWrappersSupport.registerStaticCcwDefinition(Owner::class, compactDefinition())
        val state = (target as WinRTManagedProjectionLifetimeOwner).winRTManagedProjectionState()!!
        try {
            fun scoped() = ComWrappersSupport.createCCWForObjectForMarshaling(
                target, interfaceId, declaredReferenceArrayElementType = null, callScoped = true,
            )
            val pointer = scoped().use { it.abi }
            repeat(4) {
                scoped().use { assertEquals(pointer, it.abi) }
                assertNotNull(ComWrappersSupport.tryAcquireCachedCCWCallLease(target, interfaceId)).use {
                    assertTrue(it is CompactCallLease)
                    assertEquals(pointer, it.abi)
                }
                assertEquals(pointer, state.tryBorrowAbi(interfaceId))
            }
            val first = assertNotNull(state.tryAcquireCallLease(target, interfaceId))
            assertTrue(first is CompactCallLease)
            first.use {
                val nested = assertNotNull(state.tryAcquireCallLease(target, interfaceId))
                nested.use {
                    assertTrue(first === nested)
                    runReferenceContentionWorkers(3) { worker ->
                        if (worker == 0) ManagedProjectionCcwRegistry.clear()
                        else repeat(128) {
                            state.tryAcquireCallLease(target, interfaceId)?.use { assertEquals(pointer, it.abi) }
                            state.tryBorrowAbi(IID.IInspectable)
                        }
                    }
                    assertNull(state.tryAcquireCallLease(target, interfaceId))
                    assertEquals(RawAddress.Null, state.tryBorrowAbi(interfaceId))
                    assertTrue(!first.acquire())
                }
                WinRTPlatformApi.addRefRaw(pointer)
            }
            assertEquals(0u, WinRTPlatformApi.releaseRaw(pointer))
        } finally {
            ComWrappersSupport.clearRegistriesForTests()
        }
    }

    @Test
    fun compact_query_returns_to_borrow_ready_after_each_escape() {
        if (!useCompactManagedCcwOwner) return
        val target = Owner()
        val owner = compactOwner(target)
        try {
            val pointer = owner.tryBorrowAbi(interfaceId)
            val counter = PlatformAbi.readPointerAt(pointer, managedComReferenceCounterSlot)
            for (escape in listOf(false, true, false)) {
                val lease = assertNotNull(owner.tryAcquireCallLease(interfaceId, target))
                assertTrue(lease is CompactCallLease)
                lease.use {
                    assertEquals(managedComBorrowReadyBaseline, PlatformAbi.readInt64(counter))
                    assertEquals(pointer, tryQueryComInterface(it.abi, interfaceId))
                    assertEquals(managedComBorrowReadyBaseline + 1, PlatformAbi.readInt64(counter))
                    if (!escape) assertEquals(0u, WinRTPlatformApi.releaseRaw(pointer))
                }
                if (escape) {
                    assertEquals(2L, PlatformAbi.readInt64(counter))
                    assertEquals(0u, WinRTPlatformApi.releaseRaw(pointer))
                }
                assertEquals(managedComBorrowReadyBaseline, PlatformAbi.readInt64(counter))
            }
        } finally {
            owner.releaseBaseline()
            ComWrappersSupport.clearRegistriesForTests()
            winRTKeepAlive(target)
        }
    }

    @Test
    fun compact_adoption_during_a_call_preserves_borrowed_and_escaped_counts() {
        if (!useCompactManagedCcwOwner) return
        for (escape in listOf(false, true)) {
            val target = Owner()
            val owner = compactOwner(target)
            val pointer = owner.tryBorrowAbi(interfaceId)
            val counter = PlatformAbi.readPointerAt(pointer, managedComReferenceCounterSlot)
            var cleanups = 0
            try {
                assertNotNull(owner.tryAcquireCallLease(interfaceId, target)).use {
                    if (escape) assertEquals(1u, WinRTPlatformApi.addRefRaw(pointer))
                    assertEquals(managedComBorrowReadyBaseline + (if (escape) 1 else 0), PlatformAbi.readInt64(counter))
                    val host = assertNotNull(owner.hostOrNull())
                    host.addCleanupAction { cleanups++ }
                    assertTrue(target === host.get())
                    assertEquals(pointer, tryQueryComInterface(it.abi, interfaceId))
                    assertEquals(if (escape) 1u else 0u, WinRTPlatformApi.releaseRaw(pointer))
                }
                if (escape) {
                    assertEquals(2L, PlatformAbi.readInt64(counter))
                    WinRTPlatformApi.releaseRaw(pointer)
                }
                assertEquals(managedComBorrowReadyBaseline, PlatformAbi.readInt64(counter))
                assertEquals(0, cleanups)
            } finally {
                owner.releaseBaseline()
                ComWrappersSupport.clearRegistriesForTests()
                winRTKeepAlive(target)
            }
            assertEquals(1, cleanups)
        }
    }

    @Test
    fun compact_call_escape_pins_only_until_final_release_even_during_reset() {
        if (!useCompactManagedCcwOwner) return
        try {
            for (reset in listOf(false, true)) {
                val (snapshot, pointer) = compactSnapshot(escape = true, reset)
                try {
                    repeat(3) { PlatformFinalization.drain() }
                    assertAlive(snapshot)
                } finally {
                    assertEquals(0u, WinRTPlatformApi.releaseRaw(pointer))
                }
                drainUntilRetired(snapshot)
            }
            drainUntilRetired(compactSnapshot(escape = false, reset = true).first)
        } finally {
            ComWrappersSupport.clearRegistriesForTests()
        }
    }

    private fun assertAlive(snapshot: Snapshot) {
        assertNotNull(snapshot.owner.get())
    }

    private fun compactOwner(target: Owner): CompactManagedCcwOwner {
        ComWrappersSupport.clearRegistriesForTests()
        ComWrappersSupport.registerStaticCcwDefinition(Owner::class, compactDefinition())
        val layout = checkNotNull(CcwFactoryRegistry.findRegistration(target).augmentedStaticDefinition)
        return checkNotNull(createCompactManagedCcwOwner(target, layout, interfaceId))
    }

    private fun compactDefinition() = WinRTCcwDefinition(
        interfaceDefinitions = listOf(WinRTInspectableInterfaceDefinition(interfaceId, emptyList())),
        defaultInterfaceId = interfaceId,
    )

    private fun compactSnapshot(escape: Boolean, reset: Boolean): Pair<Snapshot, RawAddress> {
        ComWrappersSupport.clearRegistriesForTests()
        ComWrappersSupport.registerStaticCcwDefinition(Owner::class, compactDefinition())
        val target: Any = Owner()
        val state = (target as WinRTManagedProjectionLifetimeOwner).winRTManagedProjectionState()!!
        val pointer = ComWrappersSupport.createCCWForObjectForMarshaling(
            target, interfaceId, declaredReferenceArrayElementType = null, callScoped = true,
        ).use { it.abi }
        assertNotNull(state.tryAcquireCallLease(target, interfaceId)).use {
            assertTrue(it is CompactCallLease)
            assertEquals(pointer, tryQueryComInterface(it.abi, interfaceId))
            if (!escape) assertEquals(0u, WinRTPlatformApi.releaseRaw(pointer))
            if (reset) runReferenceContentionWorkers(2) { worker ->
                if (worker == 0) ManagedProjectionCcwRegistry.clear()
                else state.tryAcquireCallLease(target, interfaceId)?.close()
            }
        }
        return Snapshot(state, PlatformManagedWeakReference(target), null) to pointer
    }

    // CsWinRT 3 WindowsRuntimeComWrappers associates CCW identity with the
    // managed instance. A separately retained projection-state view is not that
    // instance and must not keep its cache root alive.
    @Test
    fun retained_state_does_not_prevent_owner_reclamation() {
        val snapshot = createOwner(retainNativeReference = false)
        try {
            drainUntilRetired(snapshot)
        } finally {
            ComWrappersSupport.clearRegistriesForTests()
        }
    }

    @Test
    fun inherited_registration_follows_the_concrete_owner_lifetime() {
        val snapshot = createOwner(retainNativeReference = false, derived = true)
        try {
            drainUntilRetired(snapshot)
        } finally {
            ComWrappersSupport.clearRegistriesForTests()
        }
    }

    @Test
    fun native_reference_keeps_owner_alive_then_allows_cleanup_with_retained_state() {
        val snapshot = createOwner(retainNativeReference = true)
        try {
            repeat(3) { PlatformFinalization.drain() }
            assertOwnerRetained(snapshot)
            snapshot.nativeReference!!.close()
            drainUntilRetired(snapshot)
        } finally {
            snapshot.nativeReference?.close()
            ComWrappersSupport.clearRegistriesForTests()
        }
    }

    @Test
    fun explicit_reset_and_later_finalization_release_each_resource_once() {
        val first = Cleanup()
        val second = Cleanup()
        ManagedProjectionCcwRegistry.register(first)
        ManagedProjectionCcwRegistry.register(second)
        ManagedProjectionCcwRegistry.release(first)
        ManagedProjectionCcwRegistry.clear()
        finalizeManagedProjectionCcw(first)
        finalizeManagedProjectionCcw(second)
        assertEquals(1, first.releases)
        assertEquals(1, second.releases)
    }

    @Test
    fun ccw_finalization_runs_after_the_last_nested_waiter() {
        val cleanup = Cleanup()
        ManagedProjectionCcwRegistry.register(cleanup)
        WaitedFinalizerReleases.runAfter {
            WaitedFinalizerReleases.runAfter { finalizeManagedProjectionCcw(cleanup) }
            assertEquals(0, cleanup.releases)
        }
        assertEquals(1, cleanup.releases)
    }

    private fun createOwner(retainNativeReference: Boolean, derived: Boolean = false): Snapshot {
        ComWrappersSupport.clearRegistriesForTests()
        val value: Any = if (derived) DerivedOwner() else Owner()
        ComWrappersSupport.registerCcwFactory(value::class) {
            WinRTCcwDefinition(
                interfaceDefinitions = listOf(WinRTInspectableInterfaceDefinition(interfaceId, emptyList())),
                defaultInterfaceId = interfaceId,
            )
        }
        assertTrue(value is WinRTManagedProjectionLifetimeOwner)
        val state = (value as WinRTManagedProjectionLifetimeOwner).winRTManagedProjectionState()!!
        val reference = ComWrappersSupport.createCCWForObject(value, interfaceId)
        assertTrue(!PlatformAbi.isNull(state.tryBorrowAbi(interfaceId)))
        val snapshot = Snapshot(state, PlatformManagedWeakReference(value), reference.takeIf { retainNativeReference })
        if (!retainNativeReference) reference.close()
        winRTKeepAlive(value)
        return snapshot
    }

    private fun drainUntilRetired(snapshot: Snapshot) {
        repeat(12) {
            PlatformFinalization.drain()
            if (isRetired(snapshot)) return
        }
        assertNull(snapshot.owner.get())
        assertTrue(PlatformAbi.isNull(snapshot.state.tryBorrowAbi(interfaceId)))
    }

    // Do not keep the result of the weak read in the collecting test's Native
    // debug frame. Its temporary root must leave scope before testing release.
    private fun assertOwnerRetained(snapshot: Snapshot) {
        assertNotNull(snapshot.owner.get())
        assertTrue(!PlatformAbi.isNull(snapshot.state.tryBorrowAbi(interfaceId)))
    }

    private fun isRetired(snapshot: Snapshot): Boolean =
        snapshot.owner.get() == null && PlatformAbi.isNull(snapshot.state.tryBorrowAbi(interfaceId))

    private class Cleanup : ManagedProjectionCcwCleanup() {
        var releases = 0
        override fun releaseCacheRoots() { releases++ }
    }

    private class Snapshot(
        val state: WinRTManagedProjectionState,
        val owner: PlatformManagedWeakReference<Any>,
        val nativeReference: ComObjectReference?,
    )

    @WinRTProjectedInterface
    private interface Projected

    private open class Owner : Projected

    private class DerivedOwner : Owner()

    private companion object {
        val interfaceId = Guid("47AC1048-65D9-4A65-9A31-3F7E626B2C43")
    }
}
