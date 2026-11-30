package io.github.composefluent.winrt.runtime

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class CollectionCallLifetimeTest {
    @Test
    fun fixed_carrier_calls_keep_the_pointer_alive_during_reentrant_close() {
        // CsWinRT ObjectReference.Lifecycle acquires a disposal-checked lease
        // before calling the ABI and delays native release until it returns.
        val iid = Guid("E2B185D8-CB1E-418F-A6C5-5BD87C3F3713")
        val signatures = listOf(
            ComMethodSignature.of(ComAbiValueKind.Pointer),
            ComMethodSignature.of(ComAbiValueKind.Pointer, ComAbiValueKind.Pointer),
            ComMethodSignature.of(ComAbiValueKind.Int32, ComAbiValueKind.Pointer),
            ComMethodSignature.of(ComAbiValueKind.Int32, ComAbiValueKind.Pointer),
        )
        for (shape in signatures.indices) {
            lateinit var reference: CollectionCallProbe
            var pointer = RawAddress.Null
            var calls = 0
            var countBeforeClose = 0u
            val methods = signatures.mapIndexed { index, signature ->
                WinRTInspectableMethodDefinition(signature) { arguments ->
                    assertEquals(shape, index)
                    when (index) {
                        1 -> assertEquals(RawAddress(0x12345678L), arguments[0])
                        2 -> assertEquals(Int.MIN_VALUE, arguments[0])
                        3 -> assertEquals(UInt.MAX_VALUE, (arguments[0] as Int).toUInt())
                    }
                    calls++
                    countBeforeClose = WinRTInspectableComObject.tryProbeReferenceCount(pointer)!!
                    reference.close()
                    assertEquals(countBeforeClose, WinRTInspectableComObject.tryProbeReferenceCount(pointer))
                    PlatformAbi.writeInt32(arguments.last() as RawAddress, 42)
                    KnownHResults.S_OK.value
                }
            }
            WinRTInspectableComObject(
                listOf(WinRTInspectableInterfaceDefinition(iid, methods)), defaultInterfaceId = iid,
            ).use { host ->
                reference = CollectionCallProbe(host.acquireReference(iid), iid)
                pointer = reference.pointer.asRawAddress()
                try {
                    PlatformAbi.allocateBytesOwned(Long.SIZE_BYTES.toLong(), Long.SIZE_BYTES.toLong()).use { output ->
                        assertEquals(KnownHResults.S_OK.value, reference.call(shape, output.pointer))
                        assertEquals(42, PlatformAbi.readInt32(output.pointer))
                        assertEquals(countBeforeClose - 1u, WinRTInspectableComObject.tryProbeReferenceCount(pointer))
                        for (closedShape in signatures.indices) {
                            assertFailsWith<WinRTObjectDisposedException> {
                                reference.call(closedShape, output.pointer)
                            }
                        }
                        assertEquals(1, calls)
                    }
                } finally {
                    reference.close()
                }
            }
        }
    }
}

private class CollectionCallProbe(pointer: RawAddress, iid: Guid) : WinRTCollectionReferenceBase(pointer, iid) {
    fun call(shape: Int, output: RawAddress): Int = when (shape) {
        0 -> invokeSlot(6, output)
        1 -> invokeSlot(7, RawAddress(0x12345678L), output)
        2 -> invokeSlot(8, Int.MIN_VALUE, output)
        3 -> invokeSlot(9, UInt.MAX_VALUE, output)
        else -> error("Unknown test call shape")
    }
}
