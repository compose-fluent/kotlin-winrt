package io.github.composefluent.winrt.projections.generator

import io.github.composefluent.winrt.metadata.WinRTTypeDefinition
import io.github.composefluent.winrt.metadata.WinRTTypeKind
import io.github.composefluent.winrt.runtime.Guid
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class KotlinProjectionAbiTypesTest {
    @Test
    fun relative_names_and_nested_argument_nullability_survive_reuse() {
        val types = listOf("A", "B").map { namespace ->
            WinRTTypeDefinition(namespace = namespace, name = "IItem", kind = WinRTTypeKind.Interface)
        }.associateBy { it.qualifiedName }
        val abi = KotlinProjectionAbiTypes(types, false, null)
        val first = abi.classify("IItem", "A")
        assertSame(first, abi.classify("IItem", "A"))
        assertEquals("A.IItem", first.resolvedTypeName)
        assertEquals("B.IItem", abi.classify("IItem", "B").resolvedTypeName)
        val operation = "Windows.Foundation.IAsyncOperation"
        assertEquals("IItem?", abi.classify("$operation<IItem?>", "A").typeArguments.single().typeName)
        assertEquals("IItem", abi.classify("$operation<IItem>", "A").typeArguments.single().typeName)
    }

    @Test
    fun synthetic_event_invokes_use_the_generic_definition_id_until_closed_over_arguments() {
        val event = Guid("9DE1C535-6AE1-11E0-84E1-18A905BCC53F")
        val typed = Guid("9DE1C534-6AE1-11E0-84E1-18A905BCC53F")
        val abi = KotlinProjectionAbiTypes(emptyMap(), false, null)
        for ((name, expected) in listOf(
            "System.EventHandler" to Guid("C50898F6-C536-5F47-8583-8B2C2438A13B"),
            "Windows.Foundation.EventHandler<String>" to event,
            "System.EventHandler<Int32>" to event,
            "Windows.Foundation.TypedEventHandler<Object, String>" to typed,
        )) {
            assertEquals(expected, abi.classify(name, "").delegateInvokeShape?.interfaceId)
        }
    }

    @Test
    fun nested_delegate_and_standalone_invoke_are_independent_in_both_orders() {
        val name = "Windows.Foundation.EventHandler<String>"
        for (first in listOf(true, false)) {
            val abi = KotlinProjectionAbiTypes(emptyMap(), false, null)
            for (invoke in listOf(first, !first)) {
                val shape = abi.classify(name, "", includeDelegateInvokeShape = invoke).delegateInvokeShape
                if (invoke) assertNotNull(shape) else assertNull(shape)
            }
        }
    }

    @Test
    fun renderer_switches_model_when_a_redirect_target_becomes_available_or_changes_iid() {
        val source = "Windows.UI.Xaml.Input.ICommand"
        val target = WinRTTypeDefinition(
            namespace = "Microsoft.UI.Xaml.Input", name = "ICommand", kind = WinRTTypeKind.Interface,
            iid = Guid("00112233-4455-6677-8899-aabbccddeeff"),
        )
        val renderer = KotlinProjectionRenderer(useWinUIXamlTypeRedirects = true)
        assertEquals(source, renderer.renderAbiTypeBinding(source).resolvedTypeName)
        for (type in listOf(target, target.copy(iid = Guid("11112233-4455-6677-8899-aabbccddeeff")))) {
            val binding = renderer.renderAbiTypeBinding(source, mapOf(type.qualifiedName to type))
            assertEquals(type.qualifiedName, binding.resolvedTypeName)
            assertEquals(type.iid, binding.interfaceId)
        }
        assertEquals(source, renderer.renderAbiTypeBinding(source).resolvedTypeName)
    }
}
