package io.github.composefluent.winrt.runtime

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

private const val intVectorIid = "b939af5b-b45d-5489-9149-61442c1905fe"

private class VectorGetterFixture(override val nativeObject: ComObjectReference) : IWinRTObject {
    @get:WinRTVectorResultGetter(slot = 6, iid = intVectorIid, view = false)
    val items: MutableList<Int>? get() = mutableListOf(17)
}

class TemporaryVectorSizeTest {
    // C++/WinRT consume_general returns an owned IVector. IListMethods.Count also checks
    // the projected Int bound. Exercise both errors with an outstanding COM reference.
    @Test
    fun reads_the_temporary_and_preserves_null_overflow_hresult_and_escaping_behavior() {
        val iid = Guid(intVectorIid)
        val sourceIid = Guid("43a55209-46e9-44af-88bd-65706e03f380")
        var count = 8
        var hasVector = true
        var getHr = KnownHResults.S_OK.value
        var sizeHr = KnownHResults.S_OK.value
        var sizeCalls = 0
        var getCalls = 0
        val unused = WinRTInspectableMethodDefinition(ComMethodSignatures.HResult_Ptr) { error("wrong slot") }
        val size = WinRTInspectableMethodDefinition(ComMethodSignatures.HResult_Ptr) { arguments ->
            ++sizeCalls
            PlatformAbi.writeInt32(arguments.single() as RawAddress, count)
            sizeHr
        }
        WinRTInspectableComObject(listOf(WinRTInspectableInterfaceDefinition(iid, listOf(unused, size)))).use { vector ->
            val get = WinRTInspectableMethodDefinition(ComMethodSignatures.HResult_Ptr) { arguments ->
                ++getCalls
                val value = if (hasVector) checkNotNull(vector.tryCreateDetachedReference(iid)) else PlatformAbi.nullPointer
                PlatformAbi.writePointer(arguments.single() as RawAddress, value)
                getHr
            }
            WinRTInspectableComObject(listOf(WinRTInspectableInterfaceDefinition(sourceIid, listOf(get)))).use { source ->
                source.createReference(sourceIid).use { owner ->
                    val fixture = VectorGetterFixture(owner)
                    val initial = vector.currentReferenceCount()
                    assertEquals(8, requireNotNull(fixture.items).size)
                    assertEquals(8, checkNotNull(fixture.items).size)
                    val escaped = fixture.items
                    assertEquals(1, requireNotNull(escaped).size)
                    assertEquals(1, requireNotNull(fixture.items) { "custom message" }.size)
                    assertEquals(2, getCalls)
                    assertEquals(2, sizeCalls)
                    assertEquals(initial, vector.currentReferenceCount())

                    hasVector = false
                    assertFailsWith<IllegalArgumentException> { requireNotNull(fixture.items).size }
                    assertFailsWith<IllegalStateException> { checkNotNull(fixture.items).size }
                    assertEquals(2, sizeCalls)
                    hasVector = true
                    count = -1
                    assertEquals("IVector.Size exceeded Int.MAX_VALUE.",
                        assertFailsWith<IllegalStateException> { requireNotNull(fixture.items).size }.message)
                    getHr = KnownHResults.E_FAIL.value
                    assertEquals(KnownHResults.E_FAIL, assertFailsWith<WinRTRuntimeException> {
                        requireNotNull(fixture.items).size
                    }.hResult)
                    getHr = KnownHResults.S_OK.value
                    sizeHr = KnownHResults.E_FAIL.value
                    assertEquals(KnownHResults.E_FAIL, assertFailsWith<WinRTRuntimeException> {
                        requireNotNull(fixture.items).size
                    }.hResult)
                    assertEquals(initial, vector.currentReferenceCount())
                    sizeHr = KnownHResults.S_OK.value
                    count = 12
                    val adapter = WinRTReferenceValueAdapters.valueType(Int::class, "Int32", WinRTTypeSignature.int32())
                    assertEquals(iid, WinRTCollectionInterfaceIds.vector(adapter.typeSignature))
                    val cached = checkNotNull(WinRTListProjection.fromAbi(
                        checkNotNull(vector.tryCreateDetachedReference(iid)), adapter))
                    cached.use {
                        val held = vector.currentReferenceCount()
                        assertEquals(12, requireNotNull(fixture.items).size)
                        assertEquals(held, vector.currentReferenceCount())
                    }
                    assertEquals(initial, vector.currentReferenceCount())
                }
            }
        }
    }
}
