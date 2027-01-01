package io.github.composefluent.winrt.runtime

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

private const val intVectorIid = "b939af5b-b45d-5489-9149-61442c1905fe"

internal object IntVectorFixtureMetadata {
    private val descriptor = WinRTListProjection.descriptor(
        WinRTReferenceValueAdapters.valueType(Int::class, "Int32", WinRTTypeSignature.int32()),
    )
    val reader: () -> WinRTListProjection.Descriptor<Int> = { descriptor }

    val viewElement = WinRTReferenceValueAdapters.valueType(Int::class, "Int32", WinRTTypeSignature.int32())
    val viewId = WinRTCollectionInterfaceIds.vectorView(viewElement.typeSignature)
    private val viewDescriptor = WinRTReadOnlyListProjection.ownedReader(viewElement, viewId)
    val viewReader: () -> WinRTClosedCollectionReader<List<Int>> = { viewDescriptor }
}

private class VectorGetterFixture(override val nativeObject: ComObjectReference) : IWinRTObject {
    @get:WinRTMappedVectorResultGetter(slot = 6, view = false,
        readerProvider = "io.github.composefluent.winrt.runtime.IntVectorFixtureMetadata.reader")
    val items: MutableList<Int>? get() = mutableListOf(17)

    @get:WinRTMappedVectorResultGetter(slot = 6, view = false,
        readerProvider = "io.github.composefluent.winrt.runtime.IntVectorFixtureMetadata.reader")
    val requiredItems: MutableList<Int> get() = mutableListOf(17)

    @get:WinRTMappedVectorResultGetter(slot = 6, view = true,
        readerProvider = "io.github.composefluent.winrt.runtime.IntVectorFixtureMetadata.viewReader")
    val view: List<Int>? get() = listOf(17)

    @get:WinRTMappedVectorResultGetter(slot = 6, view = true,
        readerProvider = "io.github.composefluent.winrt.runtime.IntVectorFixtureMetadata.viewReader")
    val requiredView: List<Int> get() = listOf(17)

    @get:WinRTVectorResultGetter(slot = 6, iid = intVectorIid, view = false)
    val legacyItems: MutableList<Int>? get() = mutableListOf(17)
}

class TemporaryVectorSizeTest {
    private val sourceId = Guid("43a55209-46e9-44af-88bd-65706e03f380")

    private fun viewDefinition(onRead: () -> Unit): WinRTInspectableInterfaceDefinition {
        val unused = WinRTInspectableMethodDefinition(ComMethodSignatures.HResult_Int32_Ptr) { error("wrong slot") }
        val size = WinRTInspectableMethodDefinition(ComMethodSignatures.HResult_Ptr) { args ->
            onRead()
            PlatformAbi.writeInt32(args.single() as RawAddress, 12)
            KnownHResults.S_OK.value
        }
        return WinRTInspectableInterfaceDefinition(IntVectorFixtureMetadata.viewId, listOf(unused, size))
    }

    @Test
    fun failed_disconnect_after_vector_getter_releases_the_unread_view() {
        var reads = 0
        val view = viewDefinition { reads++ }
        checkOwnedResultOnDisconnect(sourceId, { IUnknownReference(it.asRawComPtr(), sourceId) }, result = view) {
            requireNotNull(VectorGetterFixture(it).view).size
        }
        assertEquals(0, reads)
    }

    @Test
    fun read_only_size_uses_the_same_cached_owner_as_the_generated_reader() {
        var releasedResults = 0
        var releasedSources = 0
        val viewId = IntVectorFixtureMetadata.viewId
        var observe: () -> Unit = {}
        WinRTInspectableComObject(listOf(viewDefinition { observe() })).use { view ->
            view.addCleanupAction { releasedResults++ }
            val get = WinRTInspectableMethodDefinition(ComMethodSignatures.HResult_Ptr) { args ->
                PlatformAbi.writePointer(args.single() as RawAddress, checkNotNull(view.tryCreateDetachedReference(viewId)))
                KnownHResults.S_OK.value
            }
            WinRTInspectableComObject(listOf(WinRTInspectableInterfaceDefinition(sourceId, listOf(get)))).use { source ->
                source.addCleanupAction { releasedSources++ }
                source.createReference(sourceId).use { owner ->
                    val initial = view.currentReferenceCount()
                    val cached = checkNotNull(WinRTReadOnlyListProjection.fromAbi(
                        checkNotNull(view.tryCreateDetachedReference(viewId)), IntVectorFixtureMetadata.viewElement, viewId))
                    cached.use {
                        var inside = -1
                        observe = { inside = view.currentReferenceCount() }
                        assertEquals(12, cached.size)
                        val expected = inside
                        inside = -1
                        assertEquals(12, requireNotNull(VectorGetterFixture(owner).view).size)
                        assertEquals(expected, inside)
                        inside = -1
                        assertEquals(12, VectorGetterFixture(owner).requiredView.size)
                        assertEquals(expected, inside)
                    }
                    assertEquals(initial, view.currentReferenceCount())
                }
            }
        }
        assertEquals(1, releasedSources)
        assertEquals(1, releasedResults)
    }

    // C++/WinRT consume_general returns an owned IVector. IListMethods.Count also checks
    // the projected Int bound. Exercise both errors with an outstanding COM reference.
    @Test
    fun reads_the_temporary_and_preserves_null_overflow_hresult_and_escaping_behavior() {
        var releasedResults = 0
        var releasedSources = 0
        val iid = Guid(intVectorIid)
        var count = 8
        var hasVector = true
        var getHr = KnownHResults.S_OK.value
        var sizeHr = KnownHResults.S_OK.value
        var observeSize: () -> Unit = {}
        var sizeCalls = 0
        var getCalls = 0
        val unused = WinRTInspectableMethodDefinition(ComMethodSignatures.HResult_Ptr) { error("wrong slot") }
        val size = WinRTInspectableMethodDefinition(ComMethodSignatures.HResult_Ptr) { arguments ->
            observeSize()
            ++sizeCalls
            PlatformAbi.writeInt32(arguments.single() as RawAddress, count)
            sizeHr
        }
        WinRTInspectableComObject(listOf(WinRTInspectableInterfaceDefinition(iid, listOf(unused, size)))).use { vector ->
            vector.addCleanupAction { releasedResults++ }
            val get = WinRTInspectableMethodDefinition(ComMethodSignatures.HResult_Ptr) { arguments ->
                ++getCalls
                val value = if (hasVector) checkNotNull(vector.tryCreateDetachedReference(iid)) else PlatformAbi.nullPointer
                PlatformAbi.writePointer(arguments.single() as RawAddress, value)
                getHr
            }
            WinRTInspectableComObject(listOf(WinRTInspectableInterfaceDefinition(sourceId, listOf(get)))).use { source ->
                source.addCleanupAction { releasedSources++ }
                source.createReference(sourceId).use { owner ->
                    val fixture = VectorGetterFixture(owner)
                    val initial = vector.currentReferenceCount()
                    assertEquals(8, requireNotNull(fixture.items).size)
                    assertEquals(8, checkNotNull(fixture.items).size)
                    assertEquals(1, requireNotNull(fixture.legacyItems).size)
                    assertEquals(1, fixture.items!!.size)
                    assertEquals(1, fixture.items?.size)
                    assertEquals(1, checkNotNull(fixture.items) { "custom message" }.size)
                    val escaped = fixture.items
                    assertEquals(1, requireNotNull(escaped).size)
                    assertEquals(1, requireNotNull(fixture.items) { "custom message" }.size)
                    assertEquals(2, getCalls)
                    assertEquals(2, sizeCalls)
                    assertEquals(initial, vector.currentReferenceCount())
                    assertEquals(8, fixture.requiredItems.size)
                    assertEquals(3, getCalls)
                    assertEquals(3, sizeCalls)
                    assertEquals(initial, vector.currentReferenceCount())

                    hasVector = false
                    assertFailsWith<IllegalArgumentException> { requireNotNull(fixture.items).size }
                    assertFailsWith<IllegalStateException> { checkNotNull(fixture.items).size }
                    assertEquals("WINRT_E_NULL_ABI_RETURN",
                        assertFailsWith<IllegalStateException> { fixture.requiredItems.size }.message)
                    assertEquals(3, sizeCalls)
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
                    val other = WinRTReferenceValueAdapters.valueType(Int::class, "Other Int32", WinRTTypeSignature.int32())
                    checkNotNull(WinRTListProjection.fromAbi(
                        checkNotNull(vector.tryCreateDetachedReference(iid)), other)).use { otherView ->
                        var duringSize = -1
                        observeSize = { duringSize = vector.currentReferenceCount() }
                        assertEquals(12, otherView.size)
                        val otherCount = duringSize
                        duringSize = -1
                        assertEquals(12, requireNotNull(fixture.items).size)
                        assertEquals(otherCount + 1, duringSize, "A different mapping must retain its own getter result")
                    }
                    val cached = checkNotNull(WinRTListProjection.fromAbi(
                        checkNotNull(vector.tryCreateDetachedReference(iid)), adapter))
                    cached.use {
                        val held = vector.currentReferenceCount()
                        var duringSize = -1
                        observeSize = { duringSize = vector.currentReferenceCount() }
                        assertEquals(12, cached.size)
                        val ordinaryCount = duringSize
                        duringSize = -1
                        assertEquals(12, requireNotNull(fixture.items).size)
                        assertEquals(ordinaryCount, duringSize, "Cached Size must release the getter result before reentry")
                        assertEquals(held, vector.currentReferenceCount())
                    }
                    assertEquals(initial, vector.currentReferenceCount())
                }
            }
        }
        assertEquals(1, releasedSources)
        assertEquals(1, releasedResults)
    }
}
