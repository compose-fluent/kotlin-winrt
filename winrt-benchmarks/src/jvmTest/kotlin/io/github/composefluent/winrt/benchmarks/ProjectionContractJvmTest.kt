package io.github.composefluent.winrt.benchmarks

import java.lang.classfile.ClassFile
import java.lang.classfile.Attributes
import java.lang.classfile.instruction.InvokeInstruction
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ProjectionContractJvmTest {
    @Test
    fun windowsSdkProjectionIsOnTheTestRuntimeClasspath() {
        Class.forName("windows.ui.core.ICoreWindow", false, javaClass.classLoader)
    }

    @Test
    fun foldedFactoriesUseVolatileFieldsAndColdInitializers() {
        val type = Class.forName("windows.foundation.Uri", false, javaClass.classLoader)
        val metadata = type.declaredClasses.single { it.simpleName == "Metadata" }
        assertFalse(type.declaredClasses.any { it.simpleName in setOf("ActivationFactory", "StaticInterfaces") })
        val methods = listOf(type, metadata).flatMap { owner ->
            val resource = owner.name.substringAfterLast('.') + ".class"
            ClassFile.of().parse(checkNotNull(owner.getResourceAsStream(resource)).use { it.readBytes() }).methods()
        }
        for (property in listOf("_activationFactory", "_factoryInterface", "_iUriEscapeStatics")) {
            val flags = type.getDeclaredField(property + "Cache").modifiers
            assertTrue(java.lang.reflect.Modifier.isStatic(flags) && java.lang.reflect.Modifier.isVolatile(flags))
            val getter = methods.single { it.methodName().stringValue().substringBefore('$') == "get$property" }
            val instructions = getter.code().orElseThrow().elementStream().toList()
            assertFalse(instructions.any { it is java.lang.classfile.instruction.InvokeDynamicInstruction ||
                it is java.lang.classfile.instruction.NewObjectInstruction })
            assertTrue(instructions.filterIsInstance<InvokeInstruction>().any { it.name().stringValue() == property + "Make" })
        }
        for (method in methods.filter { it.methodName().stringValue() == "<clinit>" }) {
            val calls = method.code().orElseThrow().elementStream().toList().filterIsInstance<InvokeInstruction>()
            assertFalse(calls.any { it.owner().asInternalName().endsWith("/ActivationFactory") ||
                it.name().stringValue().endsWith("Make") })
        }
    }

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

        for (method in listOf("setPrimitiveType", "setWinRTType", "setNonWinRTType")) {
            val setter = calls("ReflectionPerf", method)
            assertTrue("winRTInvokeObjectJavaTypeNameSetter" in setter, setter.toString())
            assertFalse("getOrCreateKotlinClass" in setter)
        }

        val managed = model("ManagedEvents")
        val slot = managed.fields().single { it.fieldName().stringValue() == "__kotlinWinRTManagedProjectionBinding" }
        assertTrue(slot.flags().has(java.lang.reflect.AccessFlag.VOLATILE))
        val handle = managed.fields().single { it.fieldName().stringValue() == "__kotlinWinRTManagedBindingHandle" }
        assertTrue(handle.flags().has(java.lang.reflect.AccessFlag.STATIC))
        assertTrue("winRTCompareManagedBinding" in calls("ManagedEvents", "winRTCompareAndSetManagedProjectionBinding"))
        assertFalse(managed.fields().any { it.fieldType().stringValue().contains("WinRTManagedProjectionState") })
        assertTrue(calls("ManagedEvents", "<init>") == listOf("<init>"))
        val activation = model("/benchmarkcomponent/EventOperations\$Metadata").methods()
            .single { it.methodName().stringValue().startsWith("__winrtActivateRaw_createInstance") }
        val operations = calls("/benchmarkcomponent/EventOperations\$Metadata", activation.methodName().stringValue())
        assertTrue("winRTReadManagedProjectionBinding" in operations)
        assertFalse("winRTManagedProjectionState" in operations.takeWhile { it != "winRTReadManagedProjectionBinding" })

        val make = model("/benchmarkcomponent/ClassWithMarshalingRoutines").methods().single {
            it.methodName().stringValue() == "__winrtEventIntPropertyChangedMake"
        }.code().orElseThrow().elementStream().toList().filterIsInstance<InvokeInstruction>()
        assertFalse(make.any { it.name().stringValue() in setOf("getNativeObject", "get_defaultInterface", "fromEventSource") })
        val factory = make.single { it.name().stringValue().startsWith("createEvent_") }
        val helper = "/" + factory.owner().asInternalName()
        val creation = calls(helper, factory.name().stringValue())
        assertTrue("createEvent" in creation)
        assertFalse(creation.any { it == "lookup" || it.contains("InboundEntryPoint") || it == "<init>" })
        val initialization = calls(helper, "<clinit>")
        assertTrue(initialization.count { it.startsWith("winRTJvmProjectionInboundEntryPoint") } == 1, initialization.toString())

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
            val factory = "$owner\$Metadata"
            val specialized = "__winrtPublish___winrtFactory_$factoryMethod"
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
        // Exercise both direct .await() and existing requireNotNull(...).await() consumers.
        for (method in listOf("complete", "yieldComplete", "returnValue", "yieldReturn")) {
            assertTrue(calls("AsyncPerf", method).any { it.startsWith("awaitTemporaryAsyncRequired") }, method)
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
