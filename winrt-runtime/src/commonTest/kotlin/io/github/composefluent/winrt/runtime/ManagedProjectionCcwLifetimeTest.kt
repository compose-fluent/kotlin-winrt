package io.github.composefluent.winrt.runtime

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ManagedProjectionCcwLifetimeTest {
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
