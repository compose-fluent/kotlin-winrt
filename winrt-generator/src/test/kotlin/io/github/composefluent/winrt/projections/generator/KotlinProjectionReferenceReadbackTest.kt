package io.github.composefluent.winrt.projections.generator

import com.squareup.kotlinpoet.ClassName
import com.squareup.kotlinpoet.CodeBlock
import io.github.composefluent.winrt.metadata.WinRTIntegralType
import io.github.composefluent.winrt.metadata.WinRTFieldDefinition
import io.github.composefluent.winrt.metadata.WinRTTypeDefinition
import io.github.composefluent.winrt.metadata.WinRTTypeKind
import io.github.composefluent.winrt.runtime.Guid
import org.junit.Assert.assertFalse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class KotlinProjectionReferenceReadbackTest {
    private fun reference(element: KotlinProjectionAbiTypeBinding) = KotlinProjectionAbiTypeBinding(
        kind = KotlinProjectionAbiValueKind.Reference,
        typeName = "Windows.Foundation.IReference<${element.typeName}>",
        interfaceId = Guid("61C17706-2D65-11E0-9AE8-D48564015472"),
        typeArguments = listOf(element),
    )

    @Test
    fun known_value_outputs_consume_the_box_but_callback_arguments_borrow_it() {
        // C++/WinRT IReference<T>::Value uses the declared T's ABI shape;
        // only erased values need dynamic projection discovery.
        val renderer = KotlinProjectionRenderer()
        val binding = reference(KotlinProjectionAbiTypeBinding(KotlinProjectionAbiValueKind.Int32, "Int"))
        val codec = renderer.buildCallSiteRecipe(binding, category = null).outputCodecs.values.single()
        val source = codec.body.toString()
        assertTrue(source, source.contains("fromOwnedScalarAbi(__abi)"))
        assertTrue(source, source.contains("__bits.toInt()"))
        assertFalse(source, source.contains("releaseRaw(__abi)"))
        assertFalse(source, source.contains("disposeValue"))
        val callback = renderer.referenceReadbackExpression(binding, WINRT_REFERENCE_PROJECTION_CLASS_NAME, "output").toString()
        assertTrue(callback, callback.contains("fromScalarAbi("))
        assertTrue(callback, callback.contains("readPointer(output)"))
        assertFalse(callback, callback.contains("fromOwnedScalarAbi"))
        assertFalse(callback, callback.contains("releaseRaw"))
    }

    @Test
    fun typed_value_layouts_and_cleanup_come_from_existing_storage_recipes() {
        val renderer = KotlinProjectionRenderer()
        fun expression(value: KotlinProjectionAbiTypeBinding): String = requireNotNull(
            renderer.typedReferenceReadbackExpression(reference(value), CodeBlock.of("pointer")),
        ).toString()
        val guid = expression(KotlinProjectionAbiTypeBinding(KotlinProjectionAbiValueKind.GuidValue, "Guid"))
        assertTrue(guid, guid.contains("alignmentBytes = 4L"))
        assertTrue(guid, guid.contains("readGuid(__valueOut)"))
        val enum = expression(KotlinProjectionAbiTypeBinding(
            KotlinProjectionAbiValueKind.Enum, "Sample.UnsignedEnum", enumUnderlyingType = WinRTIntegralType.UInt32,
        ))
        assertTrue(enum, enum.contains("Metadata.fromAbi(__bits.toInt().toUInt())"))
        val scalar = expression(KotlinProjectionAbiTypeBinding(KotlinProjectionAbiValueKind.Struct, "Windows.Foundation.TimeSpan"))
        assertTrue(scalar, scalar.contains("fromScalarAbi(pointer)"))
        assertTrue(scalar, scalar.contains("timeSpanFromAbiValue(__bits)"))
        assertFalse(scalar, scalar.contains("disposeValue"))
        val nonBlittable = expression(KotlinProjectionAbiTypeBinding(
            KotlinProjectionAbiValueKind.Struct, "Sample.StringValue", abiSize = 8, abiAlignment = 8,
            structFieldBindings = listOf(KotlinProjectionAbiTypeBinding(KotlinProjectionAbiValueKind.String, "String")),
            structFieldOffsets = listOf(0),
        ))
        assertTrue(nonBlittable, nonBlittable.contains("Metadata.fromAbi(__valueOut)"))
        assertTrue(nonBlittable, nonBlittable.contains("Metadata.disposeAbi(__valueOut)"))
        val typeName = expression(KotlinProjectionAbiTypeBinding(
            KotlinProjectionAbiValueKind.Struct, "Windows.UI.Xaml.Interop.TypeName",
        ))
        assertTrue(typeName, typeName.contains("fromAbi<kotlin.reflect.KClass<*>?>"))
        assertTrue(typeName, typeName.contains("disposeTypeNameAbi(__valueOut)"))
    }

    @Test
    fun fused_reference_values_require_a_proven_ownership_free_scalar_layout() {
        val support = KotlinModulePlatformAbiCallSupport(ClassName("sample", "ModulePlatformAbi"))
        val renderer = KotlinProjectionRenderer(modulePlatformAbiCalls = support)
        val scalar = KotlinProjectionAbiTypeBinding(KotlinProjectionAbiValueKind.Int32, "Int")
        val binding = reference(scalar)
        renderer.composeTypedProjectionCallSite(
            renderer.requireAbiCallPlan("sample.get", binding, emptyList()), support,
        )
        val generated = support.renderFiles(KotlinProjectionGenerationLayout.SingleSourceSet)
            .joinToString("\n") { it.contents }
        assertTrue(generated, generated.contains("role = WinRTProjectionAbiCodecRole.FROM_REFERENCE_VALUE"))
        assertTrue(generated, generated.contains("__bits: Long"))
        for (value in listOf(
            scalar,
            KotlinProjectionAbiTypeBinding(KotlinProjectionAbiValueKind.Enum, "Sample.UnsignedEnum",
                enumUnderlyingType = WinRTIntegralType.UInt32),
            KotlinProjectionAbiTypeBinding(KotlinProjectionAbiValueKind.Struct, "Windows.Foundation.TimeSpan"),
        )) {
            assertNotNull(renderer.buildCallSiteRecipe(reference(value), category = null).outputCodecs.values.single().scalarReferenceBody)
        }
        for (value in listOf(
            KotlinProjectionAbiTypeBinding(KotlinProjectionAbiValueKind.String, "String"),
            KotlinProjectionAbiTypeBinding(KotlinProjectionAbiValueKind.GuidValue, "Guid"),
            KotlinProjectionAbiTypeBinding(KotlinProjectionAbiValueKind.Struct, "Windows.Foundation.Point"),
            KotlinProjectionAbiTypeBinding(KotlinProjectionAbiValueKind.Struct, "Sample.StringValue",
                abiSize = 8, abiAlignment = 8,
                structFieldBindings = listOf(KotlinProjectionAbiTypeBinding(KotlinProjectionAbiValueKind.String, "String")),
                structFieldOffsets = listOf(0)),
        )) {
            assertNull(renderer.buildCallSiteRecipe(reference(value), category = null).outputCodecs.values.single().scalarReferenceBody)
        }
    }

    @Test
    fun projected_struct_reference_uses_winmd_field_offsets_in_the_return_word() {
        // C++/WinRT IReference<T>::Value writes T into caller-owned storage. The generated
        // Kotlin constructor decodes that word only for layouts shared with packed boxing.
        val high = WinRTFieldDefinition("High", "Single", offset = 4, abiSize = 4, abiAlignment = 4)
        val low = WinRTFieldDefinition("Low", "UInt32", offset = 0, abiSize = 4, abiAlignment = 4)
        val definition = WinRTTypeDefinition("Sample", "PairValue", WinRTTypeKind.Struct,
            fields = listOf(high, low), abiSize = 8, abiAlignment = 4, isBlittable = true)
        assertEquals(StructFieldLayout.PackedWord, definition.structFieldLayout(definition.fields))
        assertEquals(StructFieldLayout.AlignedFields, definition.structFieldLayout(listOf(high)))
        assertEquals(StructFieldLayout.Adapter, definition.structFieldLayout(listOf(high, low.copy(offset = 4))))
        assertEquals(StructFieldLayout.AlignedFields, definition.structFieldLayout(listOf(high, low.copy(typeName = "String"))))
        // A nested value with a known extent has a direct address and retains its own field codec.
        assertEquals(StructFieldLayout.AlignedFields, definition.structFieldLayout(listOf(high, low.copy(typeName = "Sample.Nested"))))
        val value = KotlinProjectionAbiTypeBinding(KotlinProjectionAbiValueKind.Struct, "Sample.PairValue",
            abiSize = 8, abiAlignment = 4, sourceTypeKind = WinRTTypeKind.Struct, packedStructWord = true,
            structFieldBindings = listOf(KotlinProjectionAbiTypeBinding(KotlinProjectionAbiValueKind.Float, "Single"),
                KotlinProjectionAbiTypeBinding(KotlinProjectionAbiValueKind.UInt32, "UInt32")),
            structFieldOffsets = listOf(4, 0))
        val codec = KotlinProjectionRenderer().buildCallSiteRecipe(reference(value), category = null).outputCodecs.values.single()
        val bits = requireNotNull(codec.scalarReferenceBody).toString()
        assertTrue(bits, bits.contains("Float.fromBits((__bits ushr 32).toInt()), __bits.toInt().toUInt()"))
        assertTrue(bits, bits.contains("PairValue.Metadata.run"))
        val fallback = codec.body.toString()
        assertTrue(fallback, fallback.contains("fromOwnedScalarAbi(__abi)"))
        assertFalse(fallback, fallback.contains("disposeAbi"))
    }

    @Test
    fun unknown_value_shapes_keep_the_dynamic_adapter_path() {
        val renderer = KotlinProjectionRenderer()
        assertNull(renderer.typedReferenceReadbackExpression(
            reference(KotlinProjectionAbiTypeBinding(KotlinProjectionAbiValueKind.GenericParameter, "T")),
            CodeBlock.of("pointer"),
        ))
        assertNull(renderer.typedReferenceReadbackExpression(
            reference(KotlinProjectionAbiTypeBinding(KotlinProjectionAbiValueKind.Struct, "Windows.Foundation.Point")),
            CodeBlock.of("pointer"),
        ))
        val referenceArray = KotlinProjectionAbiTypeBinding(
            KotlinProjectionAbiValueKind.ReferenceArray, "Windows.Foundation.IReferenceArray<Int>",
            interfaceId = Guid("61C17707-2D65-11E0-9AE8-D48564015472"),
            typeArguments = listOf(KotlinProjectionAbiTypeBinding(KotlinProjectionAbiValueKind.Int32, "Int")),
        )
        assertNull(renderer.typedReferenceReadbackExpression(referenceArray, CodeBlock.of("pointer")))
        assertNotNull(renderer.referenceReadbackExpression(referenceArray, WINRT_REFERENCE_ARRAY_PROJECTION_CLASS_NAME, "output"))
    }
}
