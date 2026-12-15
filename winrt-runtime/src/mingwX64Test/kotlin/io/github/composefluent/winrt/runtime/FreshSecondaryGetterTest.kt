package io.github.composefluent.winrt.runtime

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

private const val secondaryIid = "eed3818b-e135-4af5-b0b1-cd55b0712249"
private val getterId = Guid(secondaryIid)

private class SecondaryGetterFixture(override val nativeObject: ComObjectReference) : IWinRTObject {
    @get:WinRTSecondaryInt32Getter(secondaryIid, 7)
    val value: Int get() = 17
}

class FreshSecondaryGetterTest {
    // C++/WinRT consume shim: QI the declaring interface, invoke its own slot, then release.
    @Test
    fun only_fresh_receivers_scope_the_query_and_release_it_even_on_failure() {
        var calls = 0
        var value = Int.MIN_VALUE
        var getterHr = KnownHResults.S_OK
        val getter = WinRTInspectableMethodDefinition(ComMethodSignatures.HResult_Ptr) { args ->
            ++calls
            PlatformAbi.writeInt32(args.single() as RawAddress, value)
            getterHr.value
        }
        val unused = WinRTInspectableMethodDefinition(ComMethodSignatures.HResult_Ptr) { error("wrong slot") }
        WinRTInspectableComObject(
            interfaceDefinitions = listOf(
                WinRTInspectableInterfaceDefinition(getterId, listOf(unused, getter)),
                WinRTInspectableInterfaceDefinition(IID.IAgileObject, emptyList(), WinRTComInterfaceBaseKind.IUnknown),
            ),
        ).use { host ->
            host.createReference(getterId).use { local ->
                // The local CCW owner has its own release path. The ABI borrow probes agility.
                var evaluations = 0
                fun argument(): ComObjectReference {
                    evaluations++
                    return local
                }
                assertEquals(17, SecondaryGetterFixture(argument()).value)
                assertEquals(1, evaluations)
                checkNotNull(acquireBorrowedInterfaceReference(local.pointer.asRawAddress(), getterId)).use { owner ->
                    val held = SecondaryGetterFixture(owner)
                    val count = host.currentReferenceCount()
                    assertEquals(17, held.value)
                    assertEquals(Int.MIN_VALUE, SecondaryGetterFixture(owner).value)
                    assertEquals(count, host.currentReferenceCount())
                    getterHr = KnownHResults.E_NOINTERFACE
                    val thrown = assertFailsWith<WinRTRuntimeException> { SecondaryGetterFixture(owner).value }
                    assertEquals(KnownHResults.E_NOINTERFACE, thrown.hResult)
                    assertEquals(count, host.currentReferenceCount())
                    val absent = Guid("418d3fa5-4397-4cc7-b09c-2064e635c2b8")
                    val missing = assertFailsWith<WinRTUnsupportedOperationException> {
                        tryReadFreshSecondaryInt32(held, absent.abiLowBits, absent.abiHighBits, 7)
                    }
                    assertEquals(KnownHResults.E_NOINTERFACE, missing.hResult)
                    assertEquals(count, host.currentReferenceCount())
                    assertEquals(2, calls)
                    // A transferred agile result has no tracker or apartment to
                    // publish. C++/WinRT's consume shim uses just the queried pointer.
                    WinRTPlatformApi.addRefRaw(local.pointer.asRawAddress())
                    createProjectedResultOwner(local.pointer, getterId, WinRTObjectReferenceMarshalingType.Agile).use { compact ->
                        val fixture = SecondaryGetterFixture(IUnknownReference(compact))
                        assertNull(compact.installedSupport)
                        getterHr = KnownHResults.S_OK
                        assertEquals(Int.MIN_VALUE, compact.readOptionalQueriedInt32(getterId, 7))
                        assertNull(compact.readOptionalQueriedInt32(absent, 7))
                        assertEquals(Int.MIN_VALUE.toLong(), tryReadFreshSecondaryInt32(fixture, getterId.abiLowBits, getterId.abiHighBits, 7))
                        getterHr = KnownHResults.S_FALSE
                        for (bits in listOf(0, -1, Int.MAX_VALUE, Int.MIN_VALUE)) {
                            value = bits
                            assertEquals(bits, compact.readOptionalQueriedInt32(getterId, 7))
                            assertEquals(bits.toLong(), tryReadFreshSecondaryInt32(fixture, getterId.abiLowBits, getterId.abiHighBits, 7))
                            assertEquals(count + 1, host.currentReferenceCount())
                        }
                        getterHr = KnownHResults.E_NOINTERFACE
                        val getterFailure = assertFailsWith<WinRTRuntimeException> { compact.readOptionalQueriedInt32(getterId, 7) }
                        assertEquals(KnownHResults.E_NOINTERFACE, getterFailure.hResult)
                        assertNull(compact.installedSupport)
                        assertEquals(count + 1, host.currentReferenceCount())
                    }
                    assertEquals(count, host.currentReferenceCount())
                }
            }
        }
    }
}
