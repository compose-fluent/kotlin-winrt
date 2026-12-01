package io.github.composefluent.winrt.runtime

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertEquals
import kotlin.test.assertNotSame

class GuidTest {
    @Test
    fun literal_guid_construction_preserves_abi_words_text_and_instance_identity() {
        // C++/WinRT guid's constexpr parser writes the first three fields in
        // Win32 byte order. Kotlin construction still returns a distinct object.
        fun literal() = Guid("FEDCBA98-7654-3210-0123-456789ABCDEF")
        val first = literal()
        assertNotSame(first, literal())
        assertEquals(first, guidOf("FEDCBA98-7654-3210-0123-456789ABCDEF"))
        assertEquals(0x32107654FEDCBA98L, first.abiLowBits)
        assertEquals(0xEFCDAB8967452301uL.toLong(), first.abiHighBits)
        assertEquals("FEDCBA98-7654-3210-0123-456789ABCDEF", first.value)
        assertEquals(first, Guid(first.value.lowercase()))
        assertFailsWith<IllegalArgumentException> { Guid("1-2-3-4-5") }
        assertFailsWith<IllegalArgumentException> { GuidGenerator.createIID(Guid("1-2-3-4-5"), String::class) }
    }

    @Test
    fun guid_native_reads_and_writes_preserve_abi_bytes_at_unaligned_offsets() {
        // WinRT.Runtime2/InteropServices/Vtables/IWeakReferenceVftbl.cs passes the
        // caller's GUID by address. Its ABI layout does not require 8-byte alignment.
        val expected = Guid("00112233-4455-8677-8899-AABBCCDDEEFF")
        val bytes = expected.toLittleEndianBytes()
        PlatformAbi.confinedScope().use { scope ->
            val storage = PlatformAbi.allocateBytes(scope, 32, 8)
            fun byteAt(i: Int) = PlatformAbi.slice(storage, i.toLong(), 1)
            for (offset in listOf(1, 4, 8)) {
                for (i in 0 until 32) PlatformAbi.writeInt8(byteAt(i), 0x5A)
                for (i in bytes.indices) PlatformAbi.writeInt8(byteAt(offset + i), bytes[i])
                val slot = PlatformAbi.slice(storage, offset.toLong(), Guid.BYTE_SIZE.toLong())
                val read = PlatformAbi.readGuid(slot)
                assertEquals(expected, read)
                val other = Guid.fromAbiWords(read.abiHighBits, read.abiLowBits)
                PlatformAbi.writeGuid(slot, other)
                val swapped = other.toLittleEndianBytes()
                for (i in 0 until 32) {
                    assertEquals(swapped.getOrElse(i - offset) { 0x5A }, PlatformAbi.readInt8(byteAt(i)))
                }
                assertEquals(expected, read)
            }
        }
    }

    @Test
    fun guid_text_decodes_mixed_case_and_rejects_malformed_hex() {
        val text = "f0E1d2C3-b4A5-9687-7869-5a4b3C2d1E0F"
        val guid = Guid(text)
        assertEquals(0x9687B4A5F0E1D2C3UL.toLong(), guid.abiLowBits)
        assertEquals(0x0F1E2D3C4B5A6978L, guid.abiHighBits)
        assertEquals(text.uppercase(), guid.value)
        // The existing whole-string uppercase contract accepts a ligature that expands to FF.
        val expanded = "00112233-4455-6677-8899-aabbccddee\uFB00"
        assertEquals(Guid("00112233-4455-6677-8899-AABBCCDDEEFF"), Guid(expanded))
        for (invalid in listOf(text.dropLast(1), "{$text}", text.replaceFirst('-', '0'), text.dropLast(1) + "G", "\uFF11" + text.drop(1))) {
            assertFailsWith<IllegalArgumentException>(invalid) { Guid(invalid) }
        }
    }

    @Test
    fun guid_round_trips_little_endian_abi_bytes() {
        val guid = Guid("00112233-4455-6677-8899-AABBCCDDEEFF")

        val littleEndian =
            byteArrayOf(
                0x33.toByte(),
                0x22.toByte(),
                0x11.toByte(),
                0x00.toByte(),
                0x55.toByte(),
                0x44.toByte(),
                0x77.toByte(),
                0x66.toByte(),
                0x88.toByte(),
                0x99.toByte(),
                0xAA.toByte(),
                0xBB.toByte(),
                0xCC.toByte(),
                0xDD.toByte(),
                0xEE.toByte(),
                0xFF.toByte(),
            )

        assertContentEquals(littleEndian, guid.toLittleEndianBytes())
        assertEquals(guid, Guid.fromLittleEndianBytes(littleEndian))
    }

    @Test
    fun guid_abi_byte_results_do_not_expose_cached_storage() {
        val guid = Guid("00112233-4455-6677-8899-AABBCCDDEEFF")
        val first = guid.toLittleEndianBytes()

        first.fill(0)

        assertContentEquals(
            byteArrayOf(
                0x33,
                0x22,
                0x11,
                0x00,
                0x55,
                0x44,
                0x77,
                0x66,
                0x88.toByte(),
                0x99.toByte(),
                0xAA.toByte(),
                0xBB.toByte(),
                0xCC.toByte(),
                0xDD.toByte(),
                0xEE.toByte(),
                0xFF.toByte(),
            ),
            guid.toLittleEndianBytes(),
        )
    }

    @Test
    fun network_bytes_construct_the_canonical_guid_without_string_round_trip() {
        val guid = Guid("00112233-4455-6677-8899-AABBCCDDEEFF")

        val fromNetworkBytes = Guid.fromNetworkBytes(guid.toNetworkBytes())

        assertEquals(guid, fromNetworkBytes)
        assertEquals(guid.hashCode(), fromNetworkBytes.hashCode())
        assertEquals("00112233-4455-6677-8899-AABBCCDDEEFF", fromNetworkBytes.value)
    }
}
