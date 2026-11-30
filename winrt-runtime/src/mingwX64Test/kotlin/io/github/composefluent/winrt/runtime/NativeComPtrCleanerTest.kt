@file:OptIn(
    kotlin.experimental.ExperimentalNativeApi::class,
    kotlin.native.concurrent.ObsoleteWorkersApi::class,
    kotlin.native.runtime.NativeRuntimeApi::class,
    kotlin.concurrent.atomics.ExperimentalAtomicApi::class,
)

package io.github.composefluent.winrt.runtime

import kotlin.concurrent.atomics.AtomicInt
import kotlin.native.concurrent.TransferMode
import kotlin.native.concurrent.Worker
import kotlin.native.ref.WeakReference
import kotlin.native.runtime.GC
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class NativeComPtrCleanerTest {
    // CsWinRT WindowsRuntimeObjectReference.Lifecycle owns one finalization
    // action. Native's stdlib Cleaner must keep the same ownership state alive,
    // then release its external root after dispatching that action once.
    @Test
    fun registration_keeps_state_alive_then_releases_its_action_root() {
        val released = AtomicInt(0)
        val slot = CleanerSlot()
        inFinishedWorker {
            val support = borrowedSupport { released.addAndFetch(1) }
            slot.state = WeakReference(support)
            slot.registration = createComPtrFinalizationRegistration(Any(), support)
        }
        try {
            repeat(3) { GC.collect() }
            assertEquals(0, released.load())
        } finally {
            slot.registration = null
        }
        repeat(5) { GC.collect() }
        assertEquals(1, released.load())
        assertNull(slot.state!!.get())
    }

    @Test
    fun failing_cleanup_is_contained_and_does_not_keep_the_state_rooted() {
        val released = AtomicInt(0)
        val slot = CleanerSlot()
        inFinishedWorker {
            val support = borrowedSupport {
                released.addAndFetch(1)
                error("Expected finalizer failure")
            }
            slot.state = WeakReference(support)
            slot.registration = createComPtrFinalizationRegistration(Any(), support)
        }
        slot.registration = null
        repeat(5) { GC.collect() }
        assertEquals(1, released.load())
        assertNull(slot.state!!.get())
    }

    private class CleanerSlot {
        var registration: Any? = null
        var state: WeakReference<RawComObjectReferenceSupport>? = null
    }

    private fun borrowedSupport(afterRelease: () -> Unit) = RawComObjectReferenceSupport.create(
        pointer = RawAddress(0x3100L).asRawComPtr(),
        interfaceIdLowBits = IID.IUnknown.abiLowBits,
        interfaceIdHighBits = IID.IUnknown.abiHighBits,
        knownInterfaceId = IID.IUnknown,
        preventReleaseOnDispose = true,
        trackContext = false,
        afterRelease = afterRelease,
    )

    private fun inFinishedWorker(action: () -> Unit) {
        // Destroy the creating stack before checking collection. Both standard
        // and direct Cleaners can otherwise stay live through temporary roots.
        val worker = Worker.start()
        try {
            worker.execute(TransferMode.SAFE, { action }) { it() }.result
        } finally {
            worker.requestTermination().result
        }
    }
}
