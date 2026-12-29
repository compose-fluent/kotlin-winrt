@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package io.github.composefluent.winrt.runtime

import kotlinx.cinterop.COpaque
import kotlinx.cinterop.COpaquePointer
import kotlinx.cinterop.rawValue
import kotlinx.cinterop.staticCFunction
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class NativePointerMemoryTest {
    @Test
    fun address_conversion_preserves_bits_without_dereferencing_them() {
        // CsWinRT native pointer casts preserve the complete unmanaged word.
        for (word in listOf(0L, 1L, -1L, Long.MIN_VALUE, Long.MAX_VALUE, 0x123456789abcdefL)) {
            assertEquals(word, nativeAddressBits(word).toLong())
            val pointer = word.toNativeCPointer<COpaque>()
            if (word == 0L) assertNull(pointer)
            else assertEquals(word, pointer!!.rawValue.toLong())
        }
    }

    @Test
    fun null_memory_and_vtable_destinations_remain_checked() {
        assertFailsWith<IllegalStateException> { PlatformAbi.readInt64(RawAddress.Null) }
        assertFailsWith<IllegalStateException> { PlatformAbi.writeInt32(RawAddress.Null, 42) }
        assertFailsWith<IllegalStateException> {
            ComVtableInvoker.invokeArgs(RawComPtr.Null, 0, RawAddress.Null)
        }
        PlatformAbi.allocateBytesOwned(16, 8).use { allocation ->
            PlatformAbi.writePointer(allocation.pointer, RawAddress.Null)
            assertFailsWith<IllegalStateException> {
                ComVtableInvoker.invokeArgs(allocation.pointer.asRawComPtr(), 0, RawAddress.Null)
            }
            val emptyVtable = RawAddress(allocation.pointer.value + 8)
            PlatformAbi.writePointer(allocation.pointer, emptyVtable)
            PlatformAbi.writePointer(emptyVtable, RawAddress.Null)
            assertFailsWith<IllegalStateException> {
                ComVtableInvoker.invokeArgs(allocation.pointer.asRawComPtr(), 0, RawAddress.Null, RawAddress.Null)
            }
        }
    }

    @Test
    fun pointer_slots_preserve_all_bits_and_neighboring_memory() {
        // CsWinRT's unmanaged CCW interface records store pointer bits directly. A null
        // pointer value is valid; a null destination remains an invalid dereference.
        PlatformAbi.allocateBytesOwned(24, 8).use { allocation ->
            val before = 0x123456789abcdef0L
            val after = 0x76543210fedcba98L
            allocation.writeInt64(0, before)
            allocation.writeInt64(16, after)
            for (word in listOf(0L, 1L, Long.MIN_VALUE, -1L, allocation.pointer.value)) {
                allocation.writePointer(8, RawAddress(word))
                assertEquals(word, PlatformAbi.readPointerAt(allocation.pointer, 1).value)
                assertEquals(word, PlatformAbi.readInt64(RawAddress(allocation.pointer.value + 8)))
                assertEquals(before, PlatformAbi.readInt64(allocation.pointer))
                assertEquals(after, PlatformAbi.readInt64(RawAddress(allocation.pointer.value + 16)))
            }
        }
    }

    @Test
    fun unknown_reference_count_calls_preserve_the_instance_and_unsigned_result() {
        // CsWinRT IUnknownVftbl AddRefUnsafe/ReleaseUnsafe share the void* -> uint ABI.
        val countMethod = staticCFunction { instance: COpaquePointer? ->
            if (instance == null) 0u
            else PlatformAbi.readInt32(RawAddress(instance.rawValue.toLong() + 8)).toUInt()
        }
        PlatformAbi.allocateBytesOwned(40, 8).use { allocation ->
            val vtable = RawAddress(allocation.pointer.value + 16)
            allocation.writePointer(0, vtable)
            allocation.writePointer(16, RawAddress.Null)
            allocation.writePointer(24, RawAddress(countMethod.rawValue.toLong()))
            allocation.writePointer(32, RawAddress(countMethod.rawValue.toLong()))
            PlatformAbi.writeInt32(RawAddress(allocation.pointer.value + 8), -1)
            assertEquals(UInt.MAX_VALUE, WinRTPlatformApi.addRefRaw(allocation.pointer))
            PlatformAbi.writeInt32(RawAddress(allocation.pointer.value + 8), Int.MIN_VALUE)
            assertEquals(0x80000000u, WinRTPlatformApi.releaseRaw(allocation.pointer))
        }
    }

    @Test
    fun string_map_membership_checks_the_slot_and_reads_the_low_byte() {
        val hasKey = staticCFunction { _: COpaquePointer?, input: COpaquePointer?, out: COpaquePointer? ->
            val value = if (input == null) 0.toByte() else Byte.MIN_VALUE
            PlatformAbi.writeInt8(RawAddress(checkNotNull(out).rawValue.toLong()), value)
            1 // S_FALSE is still success. HasKey returns its Boolean through out.
        }
        withCollectionSlot(WinRTCollectionSlots.MapHasKey) { map, install ->
            assertFailsWith<IllegalStateException> { map.hasProjectedStringKey("a") }
            install(RawAddress(hasKey.rawValue.toLong()))
            assertEquals(true, map.hasProjectedStringKey("a\u0000b"))
            assertEquals(false, map.hasProjectedStringKey(""))
        }
    }

    @Test
    fun string_vector_search_distinguishes_miss_large_index_and_failure() {
        val indexOf = staticCFunction { _: COpaquePointer?, input: COpaquePointer?, index: COpaquePointer?, found: COpaquePointer? ->
            val length = if (input == null) 0 else NativeStringMarshaller.fromAbi(RawAddress(input.rawValue.toLong())).length
            val value = when (length) {
                1 -> 0
                2 -> Int.MAX_VALUE
                else -> -1
            }
            PlatformAbi.writeInt32(RawAddress(checkNotNull(index).rawValue.toLong()), value)
            PlatformAbi.writeInt8(RawAddress(checkNotNull(found).rawValue.toLong()), if (length == 0) 0 else Byte.MIN_VALUE)
            if (length == 256) KnownHResults.E_BOUNDS.value else 1
        }
        val slot = WinRTCollectionSlots.VectorIndexOf
        withCollectionSlot(slot) { vector, install ->
            fun search(value: String) = vector.comPtr.projectedStringIndexOf(value, slot, "IVector.IndexOf")
            assertFailsWith<IllegalStateException> { search("a") }
            install(RawAddress(indexOf.rawValue.toLong()))
            assertEquals(-1, search(""))
            assertEquals(0, search("a"))
            assertEquals(Int.MAX_VALUE, search("ab"))
            assertFailsWith<IllegalStateException> { search("abc") }
            val failure = assertFailsWith<WinRTRuntimeException> { search("x".repeat(256)) }
            assertEquals(KnownHResults.E_BOUNDS, failure.hResult)
        }
    }

    private fun withCollectionSlot(slot: Int, test: (WinRTCollectionReferenceBase, (RawAddress) -> Unit) -> Unit) {
        PlatformAbi.allocateBytesOwned((slot + 2) * 8L, 8).use { storage ->
            storage.writePointer(0, RawAddress(storage.pointer.value + 8))
            storage.writePointer((slot + 1) * 8L, RawAddress.Null)
            val owner = ComPtr.create(
                storage.pointer.asRawComPtr(), IID.IUnknown, ComOwnershipMode.Borrowed,
                trackContext = false, knownFreeThreaded = true,
            )
            WinRTCollectionReferenceBase(owner).use { reference ->
                test(reference) { entry -> storage.writePointer((slot + 1) * 8L, entry) }
            }
        }
    }

    @Test
    fun unknown_reference_count_calls_reject_null_object_vtable_and_slot() {
        for (slot in listOf(IUnknownVftblSlots.AddRef, IUnknownVftblSlots.Release)) {
            assertFailsWith<IllegalStateException> {
                invokeUnknownRefCountMethod(RawAddress.Null, slot)
            }
            PlatformAbi.allocateBytesOwned(32, 8).use { allocation ->
                allocation.writePointer(0, RawAddress.Null)
                assertFailsWith<IllegalStateException> {
                    invokeUnknownRefCountMethod(allocation.pointer, slot)
                }
                val emptyVtable = RawAddress(allocation.pointer.value + 8)
                allocation.writePointer(0, emptyVtable)
                allocation.writePointer(8 + slot * 8L, RawAddress.Null)
                assertFailsWith<IllegalStateException> {
                    invokeUnknownRefCountMethod(allocation.pointer, slot)
                }
            }
        }
    }
}
