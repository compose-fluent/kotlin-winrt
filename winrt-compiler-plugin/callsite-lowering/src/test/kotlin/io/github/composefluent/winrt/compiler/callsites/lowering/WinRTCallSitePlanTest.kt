package io.github.composefluent.winrt.compiler.callsites.lowering

import io.github.composefluent.winrt.compiler.callsites.WinRTProjectionCallSiteAbiCarrier.ADDRESS
import io.github.composefluent.winrt.compiler.callsites.WinRTProjectionCallSiteAbiCarrier.INT32
import io.github.composefluent.winrt.compiler.callsites.WinRTProjectionCallSiteOwnership.BORROWED
import io.github.composefluent.winrt.compiler.callsites.WinRTProjectionCallSiteOwnership.NONE
import io.github.composefluent.winrt.compiler.callsites.WinRTProjectionCallSiteOwnership.OWNED
import io.github.composefluent.winrt.compiler.callsites.WinRTProjectionCallSiteRecipeKind as Kind
import io.github.composefluent.winrt.compiler.callsites.WinRTProjectionCallSiteSlotDirection as Direction
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class WinRTCallSitePlanTest {
    @Test
    fun owned_getters_require_exact_shapes_and_available_runtime_symbols() {
        val type = "Windows.UI.Xaml.Interop.TypeName"
        val result = "kotlin.reflect.KClass<*>?"
        assertEquals("winRTNativeReadOwnedString", resolveNativeOwnedGetter(Kind.HSTRING, "kotlin.String", null) { it })
        assertEquals("winRTNativeReadOwnedTypeName", resolveNativeOwnedGetter(Kind.STRUCT, result, type) { it })
        assertEquals(null, resolveNativeOwnedGetter<String>(Kind.HSTRING, "kotlin.String", null) { null })
        assertEquals(null, resolveNativeOwnedGetter<String>(Kind.STRUCT, result, type) { null })
        assertEquals(null, resolveNativeOwnedGetter(Kind.STRUCT, result, "Other.Type") { it })
        assertEquals(null, resolveNativeOwnedGetter(Kind.HSTRING, "kotlin.String?", null) { it })
    }

    private val int = WinRTProjectionCallSiteRecipe(Kind.VALUE, listOf(INT32), INT32, typeSignature = "Int32")
    private val text = WinRTProjectionCallSiteRecipe(Kind.HSTRING, listOf(ADDRESS), ADDRESS, typeSignature = "String")
    private val array = WinRTProjectionCallSiteRecipe(
        Kind.ARRAY, listOf(INT32, ADDRESS), children = listOf(int), typeSignature = "Array(kotlin.IntArray|Int32)",
    )
    private val fill = WinRTProjectionCallSiteRecipe(
        Kind.PROJECTION, listOf(INT32, ADDRESS), children = listOf(array),
        callables = WinRTProjectionCallSiteCallables(
            ownerFqName = "sample.Array", createMarshaler = "create", copyFromAbi = "copyBack",
            carrierProperty = "size", extraCarrierProperties = listOf("data"),
        ),
        typeSignature = "Projection(kotlin.IntArray|Int32)",
    )

    @Test
    fun physical_slots_kotlin_parameters_and_ownership_have_independent_expectations() {
        fun expect(
            direction: Direction,
            recipe: WinRTProjectionCallSiteRecipe,
            ownership: WinRTProjectionCallSiteOwnership,
            parameters: Int,
            vararg carriers: WinRTProjectionCallSiteAbiCarrier,
        ) {
            val slot = WinRTProjectionCallSiteSlot(direction = direction, ownership = ownership, recipe = recipe)
            assertEquals(parameters, slot.functionParameterCount)
            assertEquals(carriers.toList(), slot.abiCarriers)
            for (wrong in WinRTProjectionCallSiteOwnership.entries - ownership) {
                val failure = assertFailsWith<IllegalArgumentException> { slot.copy(ownership = wrong) }
                assertTrue(failure.message.orEmpty().contains("ownership"))
            }
        }

        expect(Direction.IN, int, NONE, 1, INT32)
        expect(Direction.IN, text, BORROWED, 1, ADDRESS)
        expect(Direction.REF, int, NONE, 1, ADDRESS)
        expect(Direction.REF, text, OWNED, 1, ADDRESS)
        expect(Direction.OUT, text, OWNED, 1, ADDRESS)
        expect(Direction.CALLER_OUT, int, NONE, 0, ADDRESS)
        expect(Direction.CALLER_OUT, text, OWNED, 0, ADDRESS)
        expect(Direction.PASS_ARRAY, array, BORROWED, 1, INT32, ADDRESS)
        expect(Direction.FILL_ARRAY, fill, OWNED, 1, INT32, ADDRESS)
        expect(Direction.RECEIVE_ARRAY, array, OWNED, 0, ADDRESS, ADDRESS)
        expect(Direction.OUT, array, OWNED, 1, ADDRESS, ADDRESS)
        expect(Direction.RETURN, int, NONE, 0, ADDRESS)
        expect(Direction.RETURN, text, OWNED, 0, ADDRESS)
    }

    @Test
    fun nested_fields_disposal_and_projection_storage_participate_in_ownership() {
        val codec = WinRTProjectionCallSiteCallables("sample.Metadata", toAbi = "toAbi", fromAbi = "fromAbi")
        val enum = WinRTProjectionCallSiteRecipe(
            Kind.ENUM, listOf(INT32), callables = codec, children = listOf(int), typeSignature = "Enum(sample.Mode|Int32)",
        )
        val reference = WinRTProjectionCallSiteRecipe(
            Kind.COM_REFERENCE, listOf(ADDRESS), ADDRESS,
            referenceAccess = WinRTProjectionCallSiteReferenceAccess.INSPECTABLE_REFERENCE, typeSignature = "IInspectable",
        )
        val struct = WinRTProjectionCallSiteRecipe(
            Kind.STRUCT, listOf(ADDRESS), ADDRESS, sizeBytes = 16, alignmentBytes = 8, callables = codec,
            fields = listOf(WinRTProjectionCallSiteStructField(0, enum)), typeSignature = "Struct(sample.Item|Mode)",
        )
        val projected = WinRTProjectionCallSiteRecipe(
            Kind.PROJECTION, listOf(ADDRESS), callables = codec, children = listOf(reference),
            typeSignature = "Projection(sample.View|IInspectable)",
        )
        assertFalse(struct.requiresNativeOwnership)
        assertTrue(struct.copy(callables = codec.copy(disposeAbi = "dispose")).requiresNativeOwnership)
        assertTrue(struct.copy(fields = listOf(WinRTProjectionCallSiteStructField(8, projected))).requiresNativeOwnership)
        assertTrue(projected.copy(children = listOf(text)).requiresNativeOwnership)
        assertFalse(projected.copy(children = listOf(struct)).requiresNativeOwnership)
        assertFalse(text.copy(kind = Kind.GUID, sizeBytes = 16, alignmentBytes = 4).requiresNativeOwnership)
    }

    @Test
    fun only_consuming_array_codecs_claim_the_buffer_before_decode() {
        val codec = WinRTProjectionCallSiteCallables(
            ownerFqName = "sample.Array", fromAbi = "read", disposeAbi = "dispose",
            fromAbiConsumesOwnedReference = true,
        )
        val result = WinRTProjectionCallSiteSlot(
            direction = Direction.RECEIVE_ARRAY, recipe = array.copy(callables = codec), ownership = OWNED,
        ).requireLowerable()
        assertTrue(result.decoderConsumesOwnedOutput)
        assertFalse(result.copy(recipe = array).decoderConsumesOwnedOutput)
        assertFalse(result.copy(recipe = array.copy(callables = codec.copy(fromAbiConsumesOwnedReference = false)))
            .decoderConsumesOwnedOutput)
    }

    @Test
    fun malformed_array_carriers_directions_and_output_positions_are_rejected() {
        assertFailsWith<IllegalArgumentException> { array.copy(abiCarriers = listOf(ADDRESS)) }
        assertFailsWith<IllegalArgumentException> { fill.copy(abiCarriers = listOf(ADDRESS, INT32)) }
        assertFailsWith<IllegalArgumentException> {
            WinRTProjectionCallSiteSlot(direction = Direction.FILL_ARRAY, recipe = array, ownership = OWNED).requireLowerable()
        }
        val result = WinRTProjectionCallSiteSlot(direction = Direction.RETURN, recipe = text, ownership = OWNED)
        assertFailsWith<IllegalArgumentException> { WinRTProjectionCallSiteDescriptor(slots = listOf(result, result)) }
        assertFailsWith<IllegalArgumentException> {
            WinRTProjectionCallSiteDescriptor(slots = listOf(result, result.copy(direction = Direction.OUT)))
        }
    }
}
