package io.github.composefluent.winrt.runtime

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame

class ManagedComHostCleanupTest {
    @Test
    fun cleanup_can_reuse_counter_storage_without_reviving_the_retired_host() {
        // The storage owner may recycle its bytes from cleanup. Keep the actual
        // allocation alive here so reuse is deterministic and never reads freed
        // memory, while exercising both platforms' real native counter access.
        PlatformAbi.allocateBytesOwned(Long.SIZE_BYTES.toLong(), Long.SIZE_BYTES.toLong()).use { storage ->
            val root = object : ManagedComRootReference {
                override fun tryPin(knownManagedValue: Any?): Boolean = true
                override fun unpin() = Unit
            }
            lateinit var retired: ManagedComHostState
            retired = ManagedComHostState.Standalone(
                rootReference = root,
                referenceCounterStorage = storage.pointer,
                referenceCounterStorageView = storage,
                cleanup = {
                    val replacement = ManagedComHostState.Standalone(
                        cleanup = {},
                        rootReference = root,
                        referenceCounterStorage = storage.pointer,
                        referenceCounterStorageView = storage,
                        initialNativeReference = true,
                    )
                    try {
                        assertEquals(0, retired.currentReferenceCount())
                        assertNull(retired.tryAddReference())
                        assertEquals(1, replacement.currentReferenceCount())
                    } finally {
                        replacement.releaseReference()
                    }
                },
            )
            assertEquals(0, retired.releaseBaselineReference())
            assertEquals(0, retired.currentReferenceCount())
        }
    }

    @Test
    fun cleanup_callbacks_observe_a_closed_host_after_embedded_storage_is_released() {
        // CsWinRT ObjectReference.Lifecycle invalidates managed access before
        // NativeDisposeUnsafe. Kotlin's surviving CCW state must likewise stop
        // exposing its embedded counter before the host frees ABI storage.
        for (published in listOf(false, true)) {
            val host = createHost(published)
            var cleanupCalls = 0
            host.addCleanupAction {
                cleanupCalls++
                assertEquals(0, host.state.currentReferenceCount())
                assertNull(host.state.tryAddReference())
                assertEquals(0, host.state.addTrackerReference())
                host.close()
            }
            host.close()
            host.close()
            assertEquals(1, cleanupCalls)
            assertEquals(0, host.state.currentReferenceCount())
        }
    }

    @Test
    fun throwing_cleanup_does_not_leave_managed_access_to_released_storage() {
        for (published in listOf(false, true)) {
            val host = createHost(published)
            val failure = CleanupFailure()
            host.addCleanupAction {
                assertEquals(0, host.state.currentReferenceCount())
                throw failure
            }
            assertSame(failure, assertFailsWith<CleanupFailure> { host.close() })
            assertEquals(0, host.state.currentReferenceCount())
            assertNull(host.state.tryAddReference())
            host.close()
        }
    }

    private fun createHost(published: Boolean): WinRTInspectableComObject {
        val host = WinRTInspectableComObject(
            interfaceDefinitions = listOf(WinRTInspectableInterfaceDefinition(IID.IInspectable, emptyList())),
            managedValue = Any(),
        )
        if (published) {
            assertNotNull(winRTProjectionInboundBinding(host.borrowCachedInterfacePointer(IID.IInspectable).value))
        }
        return host
    }

    private class CleanupFailure : RuntimeException("Expected cleanup failure")
}
