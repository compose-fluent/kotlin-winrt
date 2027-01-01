package io.github.composefluent.winrt.runtime

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class WinRTBufferInteropTest {
    @Test
    fun copiesOnlyTheRequestedBytesAndReleasesTheTearOff() {
        val source = ByteArray(65539) { it.toByte() }
        PlatformAbi.confinedScope().use { scope ->
            val data = PlatformAbi.allocateBytes(scope, source.size.toLong())
            var output = data
            var status = KnownHResults.S_OK
            var calls = 0
            val method = WinRTInspectableMethodDefinition(ComMethodSignature.of(ComAbiValueKind.Pointer)) { args ->
                calls++
                PlatformAbi.writePointer(args.single() as RawAddress, output)
                status.value
            }
            val interfaces = listOf(
                WinRTInspectableInterfaceDefinition(IID.IBuffer, emptyList()),
                WinRTInspectableInterfaceDefinition(IID.IBufferByteAccess, listOf(method), WinRTComInterfaceBaseKind.IUnknown),
            )
            WinRTInspectableComObject(interfaces).use { host ->
                host.createReference(IID.IBuffer).use { reference ->
                    val buffer = object : IWinRTObject { override val nativeObject = reference }
                    val initial = host.state.currentReferenceCount()
                    val size = source.size.toUInt()
                    copyWinRTBufferFrom(buffer, size, source, 0, source.size)
                    assertContentEquals(source, readWinRTBuffer(buffer, size))
                    copyWinRTBufferFrom(buffer, size, source, 7, 5)
                    assertContentEquals(source.copyOfRange(7, 12), readWinRTBuffer(buffer, 5u))
                    val destination = ByteArray(6) { -1 }
                    copyWinRTBufferTo(buffer, 5u, destination, 2, 1, 3)
                    assertContentEquals(byteArrayOf(-1, -1, 8, 9, 10, -1), destination)
                    assertEquals(5, calls)
                    assertEquals(initial, host.state.currentReferenceCount())

                    output = RawAddress.Null
                    assertContentEquals(byteArrayOf(), readWinRTBuffer(buffer, 0u))
                    copyWinRTBufferTo(buffer, 0u, destination, destination.size, 0, 0)
                    copyWinRTBufferFrom(buffer, 0u, source, source.size, 0)
                    assertEquals(5, calls)
                    assertFailsWith<IllegalStateException> { readWinRTBuffer(buffer, 1u) }
                    assertEquals(initial, host.state.currentReferenceCount())
                    status = KnownHResults.E_FAIL
                    val failure = assertFailsWith<WinRTRuntimeException> { copyWinRTBufferFrom(buffer, size, source, 0, 1) }
                    assertEquals(status, failure.hResult)
                    assertEquals(initial, host.state.currentReferenceCount())
                }
            }
        }
    }

    @Test
    fun rejectsInvalidRangesBeforeTouchingNativeMemory() {
        val source = ByteArray(4)
        val buffer = Any()
        assertFailsWith<IllegalArgumentException> { readWinRTBuffer(buffer, UInt.MAX_VALUE) }
        for ((offset, count) in listOf(-1 to 0, 0 to -1, 5 to 0, 2 to 3, 1 to Int.MAX_VALUE, Int.MAX_VALUE to 1)) {
            assertFailsWith<IllegalArgumentException> { copyWinRTBufferFrom(buffer, 4u, source, offset, count) }
            assertFailsWith<IllegalArgumentException> { copyWinRTBufferTo(buffer, 4u, source, offset, 0, count) }
            assertFailsWith<IllegalArgumentException> { copyWinRTBufferTo(buffer, 4u, source, 0, offset, count) }
        }
        assertFailsWith<IllegalArgumentException> { copyWinRTBufferFrom(buffer, 1u, source, 0, 2) }
        assertFailsWith<IllegalArgumentException> { copyWinRTBufferTo(buffer, 1u, source, 0, 0, 2) }
    }

    @Test
    fun missingByteAccessNamesTheInterfaceAndKeepsTheOwnerAlive() {
        WinRTInspectableComObject(listOf(WinRTInspectableInterfaceDefinition(IID.IBuffer, emptyList()))).use { host ->
            host.createReference(IID.IBuffer).use { reference ->
                val initial = host.state.currentReferenceCount()
                val failure = assertFailsWith<WinRTUnsupportedOperationException> { readWinRTBuffer(reference, 1u) }
                assertTrue("IBufferByteAccess" in failure.message.orEmpty())
                assertEquals(KnownHResults.E_NOINTERFACE, failure.hResult)
                assertEquals(initial, host.state.currentReferenceCount())
            }
        }
    }
}
