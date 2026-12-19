package io.github.composefluent.winrt.projections.generator

import io.github.composefluent.winrt.metadata.*
import io.github.composefluent.winrt.runtime.Guid
import io.github.composefluent.winrt.runtime.WinRTCollectionInterfaceIds
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class KotlinProjectionSignatureMetadataTest {
    @Test
    fun static_interface_matching_ignores_projection_nullability_but_preserves_winmd_direction() {
        val input = WinRTParameterDefinition("item", "Sample.Item?")
        val method = WinRTMethodDefinition("Convert", "String?", listOf(input))
        val projected = method.copy(returnTypeName = "String", isStatic = true,
            parameters = listOf(input.copy(name = "value", typeName = "Sample.Item")))
        assertTrue(method.matchesMethodSignature(projected))
        assertFalse(method.matchesMethodSignature(projected.copy(parameters = emptyList())))
        assertFalse(method.matchesMethodSignature(projected.copy(returnTypeName = "Int32")))
        for (direction in listOf(WinRTParameterDirection.Ref, WinRTParameterDirection.Out)) {
            val other = method.copy(parameters = listOf(input.copy(direction = direction)))
            assertFalse(other.matchesMethodSignature(projected))
        }
    }

    @Test
    fun vector_of_object_uses_the_same_signature_after_generic_substitution() {
        val iid = WinRTCollectionInterfaceIds.iVector
        val element = KotlinProjectionAbiTypeBinding(KotlinProjectionAbiValueKind.Object, "System.Object?")
        val signature = "cinterface(IInspectable)"
        val expected = "pinterface({913337e9-11a1-4345-a3a2-4e7f956e222d};$signature)"
        assertEquals(expected, closedVectorSignature(iid, element.copy(guidSignature = signature)))
        assertEquals(expected, closedVectorSignature(iid, element))
    }

    @Test
    fun runtime_class_declaration_carries_its_closed_winmd_signature() {
        // CsWinRT GuidGenerator.GetSignature uses the declared runtime class and default IID
        // when constructing a closed generic delegate IID. This fact must travel with the type.
        val iid = "11111111-2222-3333-4444-555555555555"
        val model = WinRTMetadataModel(namespaces = listOf(WinRTNamespace("Sample", listOf(
            WinRTTypeDefinition(namespace = "Sample", name = "IWidget", kind = WinRTTypeKind.Interface,
                iid = Guid(iid)),
            WinRTTypeDefinition(namespace = "Sample", name = "Widget", kind = WinRTTypeKind.RuntimeClass,
                defaultInterfaceName = "Sample.IWidget",
                implementedInterfaces = listOf(WinRTInterfaceImplementationDefinition("Sample.IWidget", isDefault = true))),
        ))))
        val files = KotlinProjectionGenerator().generate(model).associateBy { it.relativePath.substringAfterLast('/') }
        val source = files.getValue("Widget.kt").contents
        assertTrue(source, source.contains("@WindowsRuntimeType(guidSignature ="))
        assertTrue(source, source.contains("\"rc(Sample.Widget;{$iid})\""))
    }
}
