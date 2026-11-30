package io.github.composefluent.winrt.runtime

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class NativeManagedComReferenceCounterTest {
    @Test
    fun owned_counter_preserves_all_count_bits_and_becomes_inert_after_close() {
        // CsWinRT obtains the CCW IUnknown count from ComWrappers; this tests the
        // Native backing cell beneath ManagedComHostState's equivalent contract.
        var cleaned = 0
        lateinit var state: ManagedComHostState
        state = ManagedComHostState.Standalone {
            // The owner must already be detached when cleanup can reenter it.
            assertEquals(0L, state.referenceCount.load())
            cleaned++
        }
        try {
            state.referenceCount.store(5)
            assertEquals(5L, state.referenceCount.load())
            assertFalse(state.referenceCount.compareAndSet(4, 9))
            assertTrue(state.referenceCount.compareAndSet(5, Long.MIN_VALUE))
            assertEquals(Long.MIN_VALUE, state.referenceCount.load())
            state.referenceCount.store(Long.MAX_VALUE)
            assertEquals(Long.MAX_VALUE, state.referenceCount.load())
            PlatformAbi.allocateBytesOwned(managedComInterfaceObjectSizeBytes, 8).use { record ->
                state.attachReferenceCounter(record.pointer, record, 0)
                val cell = PlatformAbi.readPointerAt(record.pointer, managedComReferenceCounterSlot)
                assertNotEquals(RawAddress.Null, cell)
                assertEquals(Long.MAX_VALUE, PlatformAbi.readInt64(cell))
            }
            state.referenceCount.store(1)
            assertEquals(0, state.releaseBaselineReference())
            assertEquals(1, cleaned)
            assertEquals(0L, state.referenceCount.load())
            assertFalse(state.referenceCount.compareAndSet(0, 1))
            state.referenceCount.store(7)
            assertEquals(0L, state.referenceCount.load())
            assertEquals(0, state.releaseBaselineReference())
            assertEquals(1, cleaned)
        } finally {
            state.referenceCount.store(1)
            state.releaseBaselineReference()
        }
    }

    @Test
    fun embedded_counter_uses_the_published_cell_without_freeing_its_owner() {
        // COM interface records and their count share one Native CCW allocation.
        // Closing the counter must detach it before the host releases that block.
        val offset = managedComInterfaceObjectSizeBytes
        PlatformAbi.allocateBytesOwned(offset + 16, 8).use { allocation ->
            val cell = RawAddress(allocation.pointer.value + offset)
            val neighbor = 0x123456789abcdefL
            allocation.writeInt64(offset + 8, neighbor)
            var cleaned = 0
            lateinit var state: ManagedComHostState
            state = ManagedComHostState.Standalone(
                cleanup = {
                    assertEquals(0L, state.referenceCount.load())
                    cleaned++
                },
                rootReference = object : ManagedComRootReference {
                    override fun tryPin(knownManagedValue: Any?): Boolean = true
                    override fun unpin() = Unit
                },
                referenceCounterStorage = cell,
                referenceCounterStorageView = allocation,
                referenceCounterStorageOffsetBytes = offset,
            )
            try {
                state.referenceCount.store(Long.MIN_VALUE)
                state.attachReferenceCounter(allocation.pointer, allocation, 0)
                assertEquals(cell, PlatformAbi.readPointerAt(allocation.pointer, managedComReferenceCounterSlot))
                assertEquals(Long.MIN_VALUE, state.referenceCount.load())
                assertTrue(state.referenceCount.compareAndSet(Long.MIN_VALUE, Long.MAX_VALUE))
                assertEquals(Long.MAX_VALUE, PlatformAbi.readInt64(cell))
                PlatformAbi.writeInt64(cell, 42)
                assertEquals(42L, state.referenceCount.load())
                state.referenceCount.store(1)
                assertEquals(0, state.releaseBaselineReference())
                assertEquals(1, cleaned)
                state.referenceCount.store(99)
                assertEquals(0L, state.referenceCount.load())
                assertFalse(state.referenceCount.compareAndSet(0, 99))
                assertEquals(0L, PlatformAbi.readInt64(cell))
                assertEquals(neighbor, PlatformAbi.readInt64(RawAddress(cell.value + 8)))
                assertEquals(0, state.releaseBaselineReference())
                assertEquals(1, cleaned)
            } finally {
                state.referenceCount.store(1)
                state.releaseBaselineReference()
            }
        }
    }
}
