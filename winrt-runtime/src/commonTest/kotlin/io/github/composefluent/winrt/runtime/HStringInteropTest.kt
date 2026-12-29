package io.github.composefluent.winrt.runtime

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class HStringInteropTest {
    @Test
    fun referenced_hstring_round_trips() {
        HString.createReference("kotlin-winrt").use { referenced ->
            assertEquals("kotlin-winrt", referenced.toKString())
        }
    }

    @Test
    fun referenced_empty_hstring_round_trips() {
        HString.createReference("").use { referenced ->
            assertEquals("", referenced.toKString())
        }
    }

    @Test
    fun hstring_reference_frames_preserve_utf16_code_units_and_terminator() {
        val values = listOf(
            "ascii",
            "\u6c49\u5b57",
            "\ud83d\ude80",
            "left\u0000right",
        )

        values.forEach { value ->
            acquireNativeHStringReferenceFrame(value).use { frame ->
                assertEquals(value, PlatformAbi.readUtf16(frame.utf16Chars, value.length))
                val terminator = PlatformAbi.slice(
                    frame.utf16Chars,
                    value.length.toLong() * Char.SIZE_BYTES,
                    Char.SIZE_BYTES.toLong(),
                )
                assertEquals('\u0000', PlatformAbi.readChar16(terminator))
            }

            HString.createReference(value).use { referenced ->
                assertEquals(value, referenced.toKString())
            }
        }
    }

    @Test
    fun owned_hstring_consumers_read_headers_and_preserve_utf16_code_units() {
        val values = listOf(
            "",
            "ascii",
            "\u6c49\u5b57",
            "\ud83d\ude80",
            "left\u0000right",
        )

        values.forEach { value ->
            acquireNativeScalarScratchFrame(clear = false).use { frame ->
                val owned = HString.create(value)
                PlatformAbi.writePointer(frame.pointer, owned.handle)
                assertEquals(value, frame.consumeOwnedHString())
            }

            val owned = HString.create(value)
            assertEquals(value, consumeOwnedHString(owned.handle))
        }
    }

    @Test
    fun owned_hstring_handles_outlive_reused_conversion_storage() {
        // CsWinRT's owned HSTRING marshaller returns independent copies, even
        // when its pinned input or temporary output storage is reused later.
        val values = listOf("", "first", "汉字", "\ud83d\ude80", "left\u0000right", "\ud800", "x".repeat(100_000))
        val handles = mutableListOf<RawAddress>()
        try {
            acquireNativeScalarScratchFrame().use { outer ->
                PlatformAbi.writeInt64(outer.pointer, 0x1122334455667788L)
                values.forEach { handles += createOwnedHString(it) }
                assertEquals(0x1122334455667788L, outer.readInt64())
            }
            assertTrue(PlatformAbi.isNull(handles.first()))
            values.zip(handles).forEach { (expected, handle) ->
                assertEquals(expected, NativeStringMarshaller.fromAbi(handle))
            }
        } finally {
            handles.forEach(NativeStringMarshaller::disposeAbi)
        }
    }

    @Test
    fun owned_hstring_frame_consumption_transfers_and_clears_state_once() {
        acquireNativeScalarScratchFrame(clear = false).use { frame ->
            val transferredHandle = HString.create("owned-once").handle
            PlatformAbi.writePointer(frame.pointer, transferredHandle)

            assertEquals("owned-once", frame.consumeOwnedHString())
            assertTrue(PlatformAbi.isNull(frame.readPointer()))
            assertEquals("", frame.consumeOwnedHString())
        }
    }

    @Test
    fun initialized_hstring_reference_frame_reuses_top_level_storage_and_resets_transient_output() {
        val firstFrameAddress = acquireNativeHStringReferenceFrame("first").use { frame ->
            PlatformAbi.writePointer(frame.transientOut, frame.utf16Chars)
            PlatformAbi.writeInt64(frame.header, 0x1122334455667788L)
            PlatformAbi.pointerKey(frame.transientOut)
        }

        acquireInitializedNativeHStringReferenceFrame("second").use { frame ->
            assertEquals(firstFrameAddress, PlatformAbi.pointerKey(frame.transientOut))
            assertEquals(0L, PlatformAbi.pointerKey(PlatformAbi.readPointer(frame.transientOut)))
            assertEquals(1, PlatformAbi.readInt32(frame.header))
            assertEquals(
                "second".length,
                PlatformAbi.readInt32(PlatformAbi.slice(frame.header, 4L, Int.SIZE_BYTES.toLong())),
            )
            assertEquals(
                PlatformAbi.pointerKey(frame.utf16Chars),
                PlatformAbi.pointerKey(
                    PlatformAbi.readPointer(PlatformAbi.slice(frame.header, 16L, Long.SIZE_BYTES.toLong())),
                ),
            )
            assertEquals(0, PlatformAbi.readInt32(PlatformAbi.slice(frame.header, 8L, Int.SIZE_BYTES.toLong())))
            assertEquals(0, PlatformAbi.readInt32(PlatformAbi.slice(frame.header, 12L, Int.SIZE_BYTES.toLong())))
            assertEquals("second", PlatformAbi.readUtf16(frame.utf16Chars, "second".length))
            assertEquals("second", NativeStringMarshaller.fromAbi(frame.handle))
        }
    }

    @Test
    fun initialized_empty_hstring_reference_uses_the_null_handle() {
        acquireInitializedNativeHStringReferenceFrame("").use { frame ->
            assertEquals(0L, PlatformAbi.pointerKey(frame.handle))
            assertEquals(0L, PlatformAbi.pointerKey(PlatformAbi.readPointer(frame.transientOut)))
        }
    }

    @Test
    fun scoped_hstring_reference_abi_reuses_cleared_storage_and_preserves_nested_inputs() {
        val firstOut = withNativeHStringReferenceAbi("first") { handle, pointerOut ->
            assertEquals("first", NativeStringMarshaller.fromAbi(handle))
            assertEquals(0L, PlatformAbi.pointerKey(PlatformAbi.readPointer(pointerOut)))
            PlatformAbi.writePointer(pointerOut, handle)
            PlatformAbi.pointerKey(pointerOut)
        }

        withNativeHStringReferenceAbi("outer") { outerHandle, outerOut ->
            assertEquals(firstOut, PlatformAbi.pointerKey(outerOut))
            assertEquals(0L, PlatformAbi.pointerKey(PlatformAbi.readPointer(outerOut)))
            withNativeHStringReferenceAbi("inner") { innerHandle, innerOut ->
                assertNotEquals(PlatformAbi.pointerKey(outerOut), PlatformAbi.pointerKey(innerOut))
                assertEquals("outer", NativeStringMarshaller.fromAbi(outerHandle))
                assertEquals("inner", NativeStringMarshaller.fromAbi(innerHandle))
            }
            assertEquals("outer", NativeStringMarshaller.fromAbi(outerHandle))
        }

        withNativeHStringReferenceAbi("") { handle, pointerOut ->
            assertTrue(PlatformAbi.isNull(handle))
            assertTrue(PlatformAbi.isNull(PlatformAbi.readPointer(pointerOut)))
        }
    }

    @Test
    fun scoped_hstring_reference_abi_releases_and_clears_storage_when_action_throws() {
        var failedOut = 0L
        assertFailsWith<IllegalStateException> {
            withNativeHStringReferenceAbi("failed") { handle, pointerOut ->
                failedOut = PlatformAbi.pointerKey(pointerOut)
                PlatformAbi.writePointer(pointerOut, handle)
                error("expected failure")
            }
        }

        // Keep the retry within the failed input's capacity. A larger JVM frame can move.
        withNativeHStringReferenceAbi("retry") { handle, pointerOut ->
            assertEquals(failedOut, PlatformAbi.pointerKey(pointerOut))
            assertEquals(0L, PlatformAbi.pointerKey(PlatformAbi.readPointer(pointerOut)))
            assertEquals("retry", NativeStringMarshaller.fromAbi(handle))
        }
    }

    @Test
    fun scoped_hstring_reference_abi_preserves_inputs_beyond_embedded_frame_depth() {
        val activeHandles = mutableSetOf<Long>()
        val activeOutputs = mutableSetOf<Long>()

        fun verifyDepth(depth: Int) {
            if (depth == 0) {
                return
            }
            // Seven code units and a terminator fill the Native scratch area.
            val value = if (depth % 2 == 0) "a\u0000\uD83D\uDE03bc$depth" else "depth-0$depth"
            withNativeHStringReferenceAbi(value) { handle, pointerOut ->
                val handleKey = PlatformAbi.pointerKey(handle)
                val outputKey = PlatformAbi.pointerKey(pointerOut)
                assertTrue(activeHandles.add(handleKey))
                assertTrue(activeOutputs.add(outputKey))
                assertEquals(0L, PlatformAbi.pointerKey(PlatformAbi.readPointer(pointerOut)))
                assertEquals(value, NativeStringMarshaller.fromAbi(handle))

                verifyDepth(depth - 1)

                assertEquals(value, NativeStringMarshaller.fromAbi(handle))
                val buffer = WinRTPlatformApi.windowsGetStringRawBufferRaw(handle, pointerOut)
                assertEquals(value.length, PlatformAbi.readInt32(pointerOut))
                val terminator = PlatformAbi.slice(buffer, value.length.toLong() * Char.SIZE_BYTES, Char.SIZE_BYTES.toLong())
                assertEquals('\u0000', PlatformAbi.readChar16(terminator))
                assertTrue(activeHandles.remove(handleKey))
                assertTrue(activeOutputs.remove(outputKey))
            }
        }

        verifyDepth(6)
        assertTrue(activeHandles.isEmpty())
        assertTrue(activeOutputs.isEmpty())
    }

    @Test
    fun nested_hstring_reference_frames_preserve_outer_storage() {
        acquireNativeHStringReferenceFrame("outer").use { outer ->
            acquireNativeHStringReferenceFrame("inner").use { inner ->
                assertNotEquals(
                    PlatformAbi.pointerKey(outer.transientOut),
                    PlatformAbi.pointerKey(inner.transientOut),
                )
                assertEquals("outer", PlatformAbi.readUtf16(outer.utf16Chars, "outer".length))
                assertEquals("inner", PlatformAbi.readUtf16(inner.utf16Chars, "inner".length))
            }

            assertEquals("outer", PlatformAbi.readUtf16(outer.utf16Chars, "outer".length))
        }
    }

    @Test
    fun rejects_non_lifo_hstring_reference_frame_close() {
        val outer = acquireNativeHStringReferenceFrame("outer")
        val inner = acquireNativeHStringReferenceFrame("inner")
        try {
            assertFailsWith<IllegalStateException> { outer.close() }
        } finally {
            inner.close()
            outer.close()
        }
    }

    @Test
    fun nested_referenced_hstrings_preserve_outer_windows_reference() {
        HString.createReference("outer").use { outer ->
            HString.createReference("inner").use { inner ->
                assertEquals("outer", outer.toKString())
                assertEquals("inner", inner.toKString())
            }

            assertEquals("outer", outer.toKString())
        }
    }

    @Test
    fun initialized_hstring_reference_frames_expose_abi_handles_without_wrappers() {
        acquireInitializedNativeHStringReferenceFrame("outer").use { outer ->
            assertEquals("outer", NativeStringMarshaller.fromAbi(outer.handle))
            assertEquals(0L, PlatformAbi.pointerKey(PlatformAbi.readPointer(outer.transientOut)))

            acquireInitializedNativeHStringReferenceFrame("inner").use { inner ->
                assertEquals("outer", NativeStringMarshaller.fromAbi(outer.handle))
                assertEquals("inner", NativeStringMarshaller.fromAbi(inner.handle))
            }

            assertEquals("outer", NativeStringMarshaller.fromAbi(outer.handle))
        }
    }

    @Test
    fun string_marshaler_matches_reference_empty_and_non_empty_rules() {
        assertNull(NativeStringMarshaller.createMarshaler(null))
        assertNull(NativeStringMarshaller.createMarshaler(""))

        val marshaler = NativeStringMarshaller.createMarshaler("kotlin-winrt")
        try {
            val abi = NativeStringMarshaller.getAbi(marshaler)
            assertEquals("kotlin-winrt", NativeStringMarshaller.fromAbi(abi))
        } finally {
            NativeStringMarshaller.disposeMarshaler(marshaler)
        }
    }

    @Test
    fun string_marshaler_can_round_trip_owned_hstring_handles() {
        val handle = NativeStringMarshaller.fromManaged("projection-runtime")
        try {
            assertEquals("projection-runtime", NativeStringMarshaller.fromAbi(NativeStringMarshaller.getAbi(handle)))
        } finally {
            handle?.close()
        }
    }

    @Test
    fun string_marshaler_reads_null_hstring_as_empty_string() {
        assertEquals("", NativeStringMarshaller.fromAbi(PlatformAbi.nullPointer))
    }
}
