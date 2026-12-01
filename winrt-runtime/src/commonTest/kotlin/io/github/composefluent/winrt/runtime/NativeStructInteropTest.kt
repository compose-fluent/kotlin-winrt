package io.github.composefluent.winrt.runtime

import kotlin.test.Test
import kotlin.test.assertEquals

class NativeStructInteropTest {
    @Test
    fun fixed_foundation_adapters_follow_the_sdk_field_order() {
        // C++/WinRT base.h and WindowsNumerics.h expose these as consecutive ABI floats.
        if (!PlatformRuntime.isWindows) return
        PlatformAbi.confinedScope().use { scope ->
            val buffer = PlatformAbi.allocateBytes(scope, 64, 8)
            fun <T> verify(adapter: NativeStructAdapter<T>, value: T, vararg words: Float) {
                assertEquals(words.size * 4L, adapter.layout.sizeBytes)
                adapter.write(value, buffer)
                words.forEachIndexed { i, expected ->
                    assertEquals(expected.toRawBits(), PlatformAbi.readInt32(PlatformAbi.slice(buffer, 4L * i, 4)))
                }
                assertEquals(value, adapter.read(buffer))
            }
            verify(Point.Metadata, Point(-0.0f, 2f), -0.0f, 2f)
            verify(Size.Metadata, Size(1f, 2f), 1f, 2f)
            verify(Rect.Metadata, Rect(1f, 2f, 3f, 4f), 1f, 2f, 3f, 4f)
            verify(Vector2.Metadata, Vector2(1f, 2f), 1f, 2f)
            verify(Vector3.Metadata, Vector3(1f, 2f, 3f), 1f, 2f, 3f)
            verify(Vector4.Metadata, Vector4(1f, 2f, 3f, 4f), 1f, 2f, 3f, 4f)
            verify(Quaternion.Metadata, Quaternion(1f, 2f, 3f, 4f), 1f, 2f, 3f, 4f)
            verify(Matrix3x2.Metadata, Matrix3x2(1f, 2f, 3f, 4f, 5f, 6f), 1f, 2f, 3f, 4f, 5f, 6f)
            verify(Matrix4x4.Metadata, Matrix4x4(
                1f, 2f, 3f, 4f, 5f, 6f, 7f, 8f, 9f, 10f, 11f, 12f, 13f, 14f, 15f, 16f,
            ), *FloatArray(16) { it + 1f })
            verify(Plane.Metadata, Plane(Vector3(1f, 2f, 3f), 4f), 1f, 2f, 3f, 4f)
            val token = windows.foundation.EventRegistrationToken(Long.MIN_VALUE + 29)
            windows.foundation.EventRegistrationToken.Metadata.write(token, buffer)
            assertEquals(token.value, PlatformAbi.readInt64(buffer))
            assertEquals(token, windows.foundation.EventRegistrationToken.Metadata.read(buffer))
        }
    }

    @Test
    fun ordinal_access_and_dynamic_lookup_preserve_padding_and_duplicate_names() {
        if (!PlatformRuntime.isWindows) return
        val layout = NativeStructLayout.fromMetadata(32, 8,
            NativeStructField("value", 0, 1), NativeStructField("value", 24, 8))
        PlatformAbi.confinedScope().use { scope ->
            val buffer = PlatformAbi.allocateBytes(scope, 32, 8)
            assertEquals(buffer, layout.slice(buffer, 0))
            assertEquals(PlatformAbi.slice(buffer, 24, 8), layout.slice(buffer, 1))
            assertEquals(layout.slice(buffer, 1), layout.slice(buffer, "value"))
        }
    }

    @Test
    fun guid_uses_windows_abi_alignment_in_sequential_layouts() {
        val layout = NativeStructLayout.sequential(
            NativeScalarFieldSpec("tag", NativeStructScalarKind.INT8),
            NativeScalarFieldSpec("id", NativeStructScalarKind.GUID),
        )

        assertEquals(4L, NativeAbiLayout.GUID.byteAlignment)
        assertEquals(4L, NativeStructScalarKind.GUID.alignmentBytes)
        assertEquals(4L, layout.field("id").offsetBytes)
        assertEquals(20L, layout.sizeBytes)
        assertEquals(4L, layout.alignmentBytes)
    }

    @Test
    fun sequential_layout_aligns_fields_and_struct_size_like_native_abi() {
        val layout = NativeStructLayout.sequential(
            NativeScalarFieldSpec("name", NativeStructScalarKind.ADDRESS),
            NativeScalarFieldSpec("kind", NativeStructScalarKind.INT32),
        )

        assertEquals(0L, layout.field("name").offsetBytes)
        assertEquals(8L, layout.field("kind").offsetBytes)
        assertEquals(16L, layout.sizeBytes)
        assertEquals(8L, layout.alignmentBytes)
        assertEquals(NativeAbiLayout(byteSize = 16, byteAlignment = 8), layout.abiLayout)
        assertEquals(layout.abiLayout, NativeAbiLayout.TYPE_NAME)
    }

    @Test
    fun sequential_layout_inserts_member_padding() {
        val layout = NativeStructLayout.sequential(
            NativeScalarFieldSpec("flag", NativeStructScalarKind.INT8),
            NativeScalarFieldSpec("value", NativeStructScalarKind.INT64),
        )

        assertEquals(0L, layout.field("flag").offsetBytes)
        assertEquals(8L, layout.field("value").offsetBytes)
        assertEquals(16L, layout.sizeBytes)
        assertEquals(8L, layout.alignmentBytes)
    }
}
