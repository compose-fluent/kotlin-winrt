package io.github.composefluent.winrt.projections.generator

import io.github.composefluent.winrt.metadata.WinRTMetadataModel
import io.github.composefluent.winrt.metadata.WinRTMethodDefinition
import io.github.composefluent.winrt.metadata.WinRTNamespace
import io.github.composefluent.winrt.metadata.WinRTParameterDefinition
import io.github.composefluent.winrt.metadata.WinRTTypeDefinition
import io.github.composefluent.winrt.metadata.WinRTTypeKind
import io.github.composefluent.winrt.runtime.Guid
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class KotlinCustomPropertyOwnershipTest {
    @Test
    fun custom_property_interfaces_keep_runtime_ownership_and_use_runtime_marshaling() {
        // CsWinRT 3: WindowsRuntimeComWrappersMarshallerAttribute fundamental CCW
        // interfaces and CustomPropertyProviderGenerator.Emit's binding contract.
        // Kotlin already owns the shared interfaces/factories in winrt-runtime.
        for (namespace in listOf("Microsoft.UI.Xaml.Data", "Windows.UI.Xaml.Data")) {
            val model = WinRTMetadataModel(namespaces = listOf(
                WinRTNamespace(namespace, listOf(
                    WinRTTypeDefinition(namespace, "ICustomProperty", WinRTTypeKind.Interface,
                        iid = Guid("30DA92C0-23E8-42A0-AE7C-734A0E5D2782")),
                    WinRTTypeDefinition(namespace, "ICustomPropertyProvider", WinRTTypeKind.Interface,
                        iid = Guid("7C925755-3E48-42B4-8677-76372267033F")),
                )),
                WinRTNamespace("Sample.Binding", listOf(
                    WinRTTypeDefinition("Sample.Binding", "IBindingSource", WinRTTypeKind.Interface,
                        iid = Guid("11111111-2222-3333-4444-555555555563"),
                        methods = listOf(
                            WinRTMethodDefinition(name = "GetProperty", returnTypeName = "$namespace.ICustomProperty", methodRowId = 1),
                            WinRTMethodDefinition(name = "GetProvider", returnTypeName = "$namespace.ICustomPropertyProvider", methodRowId = 2),
                        )),
                    WinRTTypeDefinition("Sample.Binding", "Lookup", WinRTTypeKind.Delegate,
                        iid = Guid("11111111-2222-3333-4444-555555555564"),
                        methods = listOf(WinRTMethodDefinition("Invoke", "$namespace.ICustomProperty", listOf(
                            WinRTParameterDefinition("source", "$namespace.ICustomPropertyProvider"),
                            WinRTParameterDefinition("args", "$namespace.DataErrorsChangedEventArgs"),
                        )))),
                )),
            ))
            val files = KotlinProjectionGenerator(emitSupportFiles = true).generate(model)
            val source = files.joinToString("\n") { it.contents }
            assertFalse(namespace, files.any { it.relativePath.substringAfterLast('/') in
                setOf("ICustomProperty.kt", "ICustomPropertyProvider.kt") })
            val callback = files.single { it.relativePath.endsWith("Lookup.kt") }.contents
            assertTrue(callback, callback.contains("WinRTSystemProjectionMarshalers.objectFromAbi"))
            assertTrue(callback, callback.contains("WinRTDelegateBridge.borrowedInterfaceAbi(__args[1])"))
            assertTrue(callback, callback.contains("ComWrappersSupport.detachCCWForObject"))
            assertFalse(callback, callback.contains("acquireOwnedPointer"))
            assertFalse(callback, callback.contains("WinRTDelegateValueKind.IINSPECTABLE"))
            assertTrue(source, source.contains("WinRTSystemProjectionMarshalers.objectFromOwnedAbi"))
            assertFalse(source, source.contains("ICustomProperty.Metadata.wrap"))
            assertFalse(source, source.contains("ICustomPropertyProvider.Metadata.wrap"))
        }
    }
}
