package io.github.composefluent.winrt.runtime

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

// C++/WinRT produce<IEvents>::add: borrowed delegate bits, zeroed token and one HRESULT boundary.
// Use a data pointer (not IUnknown) so an accidental COM retain/unwrap is observable on both targets.
class WinRTBorrowedAddressInboundTest {
    @Test
    fun borrowed_address_preserves_bits_without_com_ownership_and_zeroes_failed_token() {
        val iid = Guid("1c024f31-e581-48d2-8183-d79170f474bc")
        val target = BorrowedAddressInboundTarget()
        WinRTInspectableComObject(
            interfaceDefinitions = listOf(WinRTInspectableInterfaceDefinition(
                interfaceId = iid,
                methods = listOf(WinRTInspectableMethodDefinition(
                    signature = ComMethodSignature.of(ComAbiValueKind.Pointer, ComAbiValueKind.Pointer),
                    abiEntryPoint = winRTProjectionInboundEntryPoint(::consumeBorrowedInboundAddress),
                )),
            )),
            defaultInterfaceId = iid,
            managedValue = target,
        ).use { host ->
            host.createPrimaryReference().use { receiver ->
                PlatformAbi.confinedScope().use { scope ->
                    val payload = PlatformAbi.allocateInt64Slot(scope)
                    val result = PlatformAbi.allocateInt64Slot(scope)
                    PlatformAbi.writeInt64(payload, 73L)
                    target.result = result
                    for (address in listOf(RawAddress.Null, payload)) {
                        PlatformAbi.writeInt64(result, -1L)
                        assertEquals(0, ComVtableInvoker.invokeArgs(receiver.pointer, 6, address, result))
                        assertEquals(address, target.received)
                        assertEquals(0L, target.resultBeforeCall)
                        assertEquals(Long.MIN_VALUE + 17, PlatformAbi.readInt64(result))
                        assertEquals(73L, PlatformAbi.readInt64(payload))
                    }
                    target.fail = true
                    PlatformAbi.writeInt64(result, -1L)
                    assertTrue(ComVtableInvoker.invokeArgs(receiver.pointer, 6, payload, result) < 0)
                    assertEquals(0L, PlatformAbi.readInt64(result))
                    assertEquals(73L, PlatformAbi.readInt64(payload))
                }
            }
        }
    }
}

private class BorrowedAddressInboundTarget {
    var received = RawAddress.Null
    var result = RawAddress.Null
    var resultBeforeCall = -1L
    var fail = false
    fun receive(address: RawAddress): Long {
        received = address
        resultBeforeCall = PlatformAbi.readInt64(result)
        check(!fail) { "Event subscription failed" }
        return Long.MIN_VALUE + 17
    }
}

@WinRTProjectionInboundCallSite(returnAbiType = "kotlin.Long")
private fun consumeBorrowedInboundAddress(
    target: BorrowedAddressInboundTarget,
    @WinRTProjectionParameter(abiType = "io.github.composefluent.winrt.runtime.RawAddress")
    address: RawAddress,
): Long = target.receive(address).also { TODO("Lowered while compiling the inbound address test") }
