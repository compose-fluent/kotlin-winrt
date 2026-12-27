package io.github.composefluent.winrt.benchmarks

import java.lang.classfile.ClassFile
import java.lang.classfile.Attributes
import java.lang.classfile.instruction.InvokeInstruction
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ProjectionContractJvmTest {
    @Test
    fun binary_contract_and_consumers_survive_separate_projection_compilation() {
        fun model(name: String) = ClassFile.of().parse(
            checkNotNull(javaClass.getResourceAsStream("$name.class")).use { it.readBytes() },
        )
        val getter = model("/benchmarkcomponent/ClassWithMarshalingRoutines").methods()
            .single { it.methodName().stringValue() == "getExistingTypeErasedNullableObject" }
        val annotations = getter.findAttribute(Attributes.runtimeInvisibleAnnotations()).orElseThrow().annotations()
        val contract = annotations.single { it.className().stringValue().endsWith("/WinRTAbiContract;") }
        assertTrue(contract.elements().map { it.name().stringValue() }.containsAll(listOf("kind", "version", "slot")))

        fun calls(owner: String, method: String) = model(owner).methods().single {
            it.methodName().stringValue() == method
        }.code().orElseThrow().elementStream().toList().filterIsInstance<InvokeInstruction>()
            .map { it.name().stringValue() }

        for ((owner, method, activation) in listOf(
            Triple("ReflectionPerf", "setUri", "__winrtActivateRaw_createUri"),
            Triple("QueryInterfacePerf", "defaultObjectParameters", "winRTActivateRawInspectable"),
        )) {
            val invoked = calls(owner, method)
            assertTrue(invoked.any { it.startsWith(activation) }, invoked.toString())
            assertTrue(invoked.any { it.startsWith("winRTInvokeObjectRawPointerSetter") })
            assertTrue(invoked.count { it.startsWith("winRTReleaseActivation") } == 2)
            assertFalse(invoked.any { it == "<init>" || it.contains("registerFused") })
        }

        // Only delegating constructors can rely on immediate identity registration.
        fun checkPublication(owner: String, factoryMethod: String, helper: String) {
            val factory = "$owner\$ActivationFactory"
            val specialized = "__winrtPublish_$factoryMethod"
            assertTrue(model(owner).methods().filter { it.methodName().stringValue() == "<init>" }.any {
                it.code().orElseThrow().elementStream().toList().filterIsInstance<InvokeInstruction>()
                    .any { call -> call.name().stringValue().contains(specialized) }
            }, owner)
            assertTrue(calls(factory, specialized).any { it.startsWith(helper) }, factory)
        }
        val constructors = model("/benchmarkcomponent/ClassWithMultipleInterfaces").methods()
            .filter { it.methodName().stringValue() == "<init>" }
            .flatMap { it.code().orElseThrow().elementStream().toList().filterIsInstance<InvokeInstruction>() }
            .map { it.name().stringValue() }
        assertTrue("registerFusedRuntimeClassWrapper" in constructors)
        assertFalse("getNativeObject" in constructors)
        checkPublication("/benchmarkcomponent/EventOperations", "createInstance", "winRTAdoptFusedAgile")
        checkPublication("/windows/foundation/Uri", "createUri", "winRTAdoptFusedAgile")

        assertTrue("readOwnedInspectable" in calls("/benchmarkcomponent/ClassWithMarshalingRoutines",
            "getExistingTypeErasedNullableObject"))

        val scalar = calls("ReflectionPerf", "readExistingNullable")
        assertTrue("readOwnedInspectableAsInt32" in scalar)
        assertFalse("valueOf" in scalar)
        assertTrue("readOwnedInspectableAsArray" in calls("ReflectionPerf", "sumExistingArray"))
        assertTrue("getExistingTypeErasedNullableObject" in calls("ReflectionPerf", "executeMarshalingForExistingNullable"))
        assertTrue("__winrtInvokeTemporary" in calls("DelegateResultPerf", "invokeFresh"))
        assertTrue("getNewIntDelegate" in calls("DelegateResultPerf", "retainFresh"))
        for (method in listOf("complete", "yieldComplete", "returnValue", "yieldReturn")) {
            assertTrue(calls("AsyncPerf", method).any { it.startsWith("awaitTemporaryAsync") }, method)
        }
        for (method in model("QueryInterfacePerf").methods()) {
            val name = method.methodName().stringValue()
            if (!name.startsWith("constructAndQuery") || !name.endsWith("FirstCall")) continue
            val invoked = calls("QueryInterfacePerf", name)
            assertTrue("activateAndReadInt32" in invoked, name)
            assertFalse("<init>" in invoked, name)
        }
    }
}
