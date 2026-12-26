package io.github.composefluent.winrt.runtime

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class CompactProjectionCleanupJvmTest {
    @WinRTProjectedInterface
    private interface Projected

    private open class Owner : Projected

    private class ResurrectingOwner : Owner() {
        protected fun finalize() {
            resurrected = this
        }
    }

    private companion object {
        @Volatile var resurrected: Owner? = null
        val iid = Guid("25A51A60-D76F-4F10-A738-DA4DA4D3E315")
    }

    private fun publish(owner: Any): WinRTManagedProjectionState {
        ComWrappersSupport.registerStaticCcwDefinition(owner::class, WinRTCcwDefinition(
            listOf(WinRTInspectableInterfaceDefinition(iid, emptyList())), iid,
        ))
        ComWrappersSupport.createCCWForObjectForMarshaling(owner, iid, null, callScoped = true).close()
        val state = (owner as WinRTManagedProjectionLifetimeOwner).winRTManagedProjectionState()!!
        assertTrue(state.ownedBinding?.cache is CompactCallOwner)
        winRTKeepAlive(owner)
        return state
    }

    private fun await(condition: () -> Boolean) {
        repeat(50) {
            PlatformFinalization.drain()
            if (condition()) return
            Thread.sleep(10)
        }
        assertTrue(condition())
    }

    @Test
    fun compactCleanupWaitsForResurrectedSubclass() {
        if (!useCompactManagedCcwOwner) return
        ComWrappersSupport.clearRegistriesForTests()
        val initial = liveJvmCompactOwners
        try {
            val ordinary = publish(Owner())
            await { ordinary.tryBorrowAbi(iid) == RawAddress.Null && liveJvmCompactOwners <= initial }
            val state = publish(ResurrectingOwner())
            val address = state.tryBorrowAbi(iid)
            assertTrue(address != RawAddress.Null)
            await { resurrected != null }
            PlatformFinalization.drain()
            assertEquals(address, state.tryBorrowAbi(iid))
            resurrected = null
            await { state.tryBorrowAbi(iid) == RawAddress.Null && liveJvmCompactOwners <= initial }
        } finally {
            resurrected = null
            ComWrappersSupport.clearRegistriesForTests()
        }
    }
}
