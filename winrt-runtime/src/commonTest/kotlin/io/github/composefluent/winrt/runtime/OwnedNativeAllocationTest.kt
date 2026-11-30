package io.github.composefluent.winrt.runtime

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals

class OwnedNativeAllocationTest {
    // CsWinRT DispatcherQueueProxyHandler.Create/Release pairs NativeMemory.Alloc
    // with Free and initializes its ABI fields explicitly. Both Kotlin targets
    // retain that owned-allocation contract, including an adjusted aligned pointer.
    @Test
    fun owned_storage_is_aligned_zeroed_and_freed_by_its_original_base() {
        for (alignment in listOf(1L, 2L, 4L, 8L, 16L, 32L, 64L, 4096L)) {
            repeat(32) {
                PlatformAbi.allocateBytesOwned(24L, alignment).use { allocation ->
                    assertNotEquals(RawAddress.Null, allocation.pointer)
                    assertEquals(0L, allocation.pointer.value and (alignment - 1L))
                    repeat(3) { index ->
                        val slot = RawAddress(allocation.pointer.value + index * 8L)
                        assertEquals(0L, PlatformAbi.readInt64(slot))
                        PlatformAbi.writeInt64(slot, -1L)
                    }
                }
            }
        }
    }

    @Test
    fun empty_allocation_still_has_an_aligned_owned_address() {
        for (alignment in listOf(1L, 16L, 4096L)) {
            PlatformAbi.allocateBytesOwned(0L, alignment).use { allocation ->
                assertNotEquals(RawAddress.Null, allocation.pointer)
                assertEquals(0L, allocation.pointer.value and (alignment - 1L))
            }
        }
    }

    @Test
    fun uninitialized_storage_preserves_explicitly_written_abi_fields() {
        allocateUninitializedBytesOwned(24L, 64L).use { allocation ->
            assertEquals(0L, allocation.pointer.value and 63L)
            for ((index, value) in listOf(0L, Long.MIN_VALUE, -1L).withIndex()) {
                allocation.writeInt64(index * 8L, value)
                assertEquals(value, PlatformAbi.readInt64(RawAddress(allocation.pointer.value + index * 8L)))
            }
        }
    }

    @Test
    fun invalid_sizes_alignments_and_padding_overflow_are_rejected() {
        assertFailsWith<IllegalArgumentException> { PlatformAbi.allocateBytesOwned(-1L, 8L) }
        for (alignment in listOf(0L, -1L, 3L, Long.MIN_VALUE)) {
            assertFailsWith<IllegalArgumentException> { PlatformAbi.allocateBytesOwned(16L, alignment) }
        }
        assertFailsWith<ArithmeticException> { PlatformAbi.allocateBytesOwned(Long.MAX_VALUE, 4096L) }
        assertFailsWith<IllegalArgumentException> { allocateUninitializedBytesOwned(-1L, 8L) }
        assertFailsWith<IllegalArgumentException> { allocateUninitializedBytesOwned(16L, 3L) }
        assertFailsWith<ArithmeticException> { allocateUninitializedBytesOwned(Long.MAX_VALUE, 4096L) }
    }
}
