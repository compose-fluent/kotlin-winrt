package io.github.composefluent.winrt.runtime

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame

class NativeCaptureReturnEntryTest {
    @Test
    fun exact_capture_returns_preserve_bits_and_only_write_their_abi_width() {
        // C++/WinRT delegate<T,H> returns the concrete capture through its typed
        // ABI out parameter. Guard bytes catch overruns for every native leaf.
        for ((width, kind) in listOf(
            1 to WinRTDelegateValueKind.INT8, 2 to WinRTDelegateValueKind.INT16,
            4 to WinRTDelegateValueKind.INT32, 8 to WinRTDelegateValueKind.INT64,
        )) {
            val descriptor = WinRTDelegateDescriptor(
                Guid("ef0dcd32-c462-467c-bacc-55772272963d"), emptyList(), kind,
            )
            ComAbiInteropBridge.createRawWordComMethodCallback(descriptor.functionSignature) {
                self, output, _, _, _, _, _ ->
                val bits = winRTProjectionInboundNativeCapture(self)
                repeat(width) { index ->
                    PlatformAbi.writeInt8(RawAddress(output + index), (bits ushr (8 * index)).toByte())
                }
                KnownHResults.S_OK.value
            }.use { callback ->
                val factory = WinRTNativeCaptureFactory(
                    descriptor, callback.pointer, returnCaptureByteWidth = width,
                ) { error("Native Invoke must not materialize its capture") }
                // Includes sign bits, negative zero and noncanonical NaN payloads.
                for (bits in listOf(0L, -1L, Long.MIN_VALUE, 0x7ff8000012345678L, 0x7fc12345L)) {
                    val host = MarshalDelegate.acquireNativeCaptureCallReference(factory, bits)
                    try {
                        val pointer = MarshalDelegate.localCallReferenceAbi(host)
                        PlatformAbi.allocateBytesOwned(24, 8).use { output ->
                            repeat(24) { PlatformAbi.writeInt8(RawAddress(output.pointer.value + it), 0x5a) }
                            val result = RawAddress(output.pointer.value + 8)
                            assertEquals(KnownHResults.S_OK.value,
                                ComVtableInvoker.invokeArgs(pointer.asRawComPtr(), 3, result))
                            repeat(24) { index ->
                                val expected = if (index in 8 until 8 + width)
                                    (bits ushr (8 * (index - 8))).toByte() else 0x5a.toByte()
                                assertEquals(expected, PlatformAbi.readInt8(RawAddress(output.pointer.value + index)))
                            }
                        }
                        assertNull(host.peek())
                    } finally {
                        MarshalDelegate.disposeNativeCaptureCallReference(host)
                    }
                }
            }
        }
    }

    @Test
    fun native_capture_return_keeps_retained_ownership_and_later_managed_identity() {
        NativeCaptureFixture(returnCaptureByteWidth = 8).use { fixture ->
            val bits = Long.MIN_VALUE + 791
            val host = fixture.acquire(bits)
            val pointer = MarshalDelegate.localCallReferenceAbi(host)
            WinRTPlatformApi.addRefRaw(pointer)
            MarshalDelegate.disposeNativeCaptureCallReference(host)
            try {
                assertEquals(bits, fixture.invoke(pointer))
                assertNull(host.peek())
                val target = checkNotNull(host.get()) as NativeCaptureFixture.Capture
                assertSame(target, host.get())
                assertEquals(bits, target(emptyList()))
                assertEquals(bits, fixture.invoke(pointer))
                assertEquals(1, fixture.materializations.value)
            } finally {
                MarshalDelegate.disposeAbi(pointer, fixture.descriptor)
            }
            assertNull(host.get())
        }
    }
}
