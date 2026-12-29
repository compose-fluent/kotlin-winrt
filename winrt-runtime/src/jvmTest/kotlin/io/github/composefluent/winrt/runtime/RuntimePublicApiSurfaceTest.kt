package io.github.composefluent.winrt.runtime

import java.lang.classfile.AttributedElement
import java.lang.classfile.Attributes
import java.lang.classfile.ClassFile
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class RuntimePublicApiSurfaceTest {
    // BINARY retention puts the marker in RuntimeInvisibleAnnotations.
    private fun model(name: String) = ClassFile.of().parse(
        checkNotNull(javaClass.getResourceAsStream("$name.class")) { name }.use { it.readBytes() },
    )

    private fun AttributedElement.hasMarker() =
        findAttribute(Attributes.runtimeInvisibleAnnotations()).orElse(null)?.annotations()?.any {
            it.className().equalsString("Lio/github/composefluent/winrt/runtime/InternalWinRTApi;")
        } == true

    @Test
    fun infrastructureRequiresOptIn() {
        for (name in listOf(
            "ComVtableInvoker", "PlatformAbi", "WinRTJvmFfmDowncallHandles", "WinRTNativeExportInvoker",
            "WinRTJvmProjectionInboundScope", "ComWrappersSupport", "MarshalBlittable", "MarshalString",
            "MarshalInterface", "MarshalInspectable", "MarshalGenericParameter", "MarshalDelegate",
            "MarshalReferenceValueAdapter", "BooleanMarshaller", "CharMarshaller", "GuidMarshaller",
            "ReferenceTrackerVftblSlots", "ComAbiValueKind", "ComMethodSignature", "SingleInterfaceOptimizedObject",
            "FusedRuntimeClassConstructor", "WinRTNativeProjectionInput", "WinRTAuthoringSupportIntrinsic",
            "ActivationFactoryProvider", "WinRTAbiContract", "JvmProjectionIndex",
        )) {
            assertTrue(model(name).hasMarker(), name)
        }
    }

    @Test
    fun infrastructureFunctionsRequireOptIn() {
        fun checkMethods(owner: String, prefix: String, expected: Int) {
            val methods = model(owner).methods().filter { it.methodName().stringValue().startsWith(prefix) }
            assertEquals(expected, methods.size, "$owner.$prefix")
            for (method in methods) assertTrue(method.hasMarker(), method.methodName().stringValue())
        }
        checkMethods("ComCoreKt", "disposeComAbi", 1)
        checkMethods("ComObjectReferenceKt", "acquireInterfaceReference", 1)
        checkMethods("ComObjectReferenceKt", "castOwnedInspectableReference", 1)
        checkMethods("ComObjectReferenceKt", "trackOwnedXamlReference", 1)
        checkMethods("ComCallLifetime_jvmKt", "winRTJvm", 8)
        checkMethods("JvmNativeBridge_jvmKt", "winRTJvm", 10)
        checkMethods("WinRTProjectionInboundEntryPoint_jvmKt", "winRTJvm", 2)
    }

    @Test
    fun applicationTypesRemainPublicWithoutOptIn() {
        for (name in listOf(
            "Guid", "HResult", "WinRTObjectBase", "IWinRTObject", "ComObjectReference", "AgileReference",
            "WinRTEvent", "KnownHResults", "IUnknownReference", "InspectableReference", "WinRTRuntime",
        )) {
            assertEquals(false, model(name).hasMarker(), name)
        }
    }
}
