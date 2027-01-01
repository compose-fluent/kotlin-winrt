package io.github.composefluent.winrt.projections.generator

import com.squareup.kotlinpoet.CodeBlock
import java.io.File
import io.github.composefluent.winrt.metadata.WinRTCustomAttributeDefinition
import io.github.composefluent.winrt.metadata.WinRTEnumMemberDefinition
import io.github.composefluent.winrt.metadata.WinRTFieldDefinition
import io.github.composefluent.winrt.metadata.WinRTIntegralType
import io.github.composefluent.winrt.metadata.WinRTMetadataParameterCategory
import io.github.composefluent.winrt.metadata.WinRTMethodDefinition
import io.github.composefluent.winrt.metadata.WinRTParameterDefinition
import io.github.composefluent.winrt.metadata.WinRTTypeDefinition
import io.github.composefluent.winrt.metadata.WinRTTypeKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class KotlinScalarCallSiteSourceTest {
    @Test
    fun module_scalar_body_is_a_typed_ir_placeholder() {
        val support = KotlinModulePlatformAbiCallSupport(
            com.squareup.kotlinpoet.ClassName("sample", "ModulePlatformAbi"),
        )
        val renderer = KotlinProjectionRenderer(modulePlatformAbiCalls = support)
        val invocation = renderer.composeTypedProjectionCallSite(renderer.requireAbiCallPlan(
            bindingName = "sample.GetShort",
            returnBinding = KotlinProjectionAbiTypeBinding(KotlinProjectionAbiValueKind.Int16, "Short"),
            parameterBindings = emptyList(),
        ))
        support.typedInvocation("receiver", CodeBlock.of("slot"), invocation)
        val text = support.renderFiles(KotlinProjectionGenerationLayout.SingleSourceSet)
            .joinToString("\n") { it.contents }
        assertTrue(text, text.contains("TODO("))
        assertFalse(text, Regex("kotlin\\.run\\s*\\n\\s*\\{").containsMatchIn(text))
    }

    @Test
    fun scalar_conversions_and_storage_are_lowered_from_generated_markers() {
        // code_writers.h write_fundamental_marshal_to_abi/from_abi and abi_marshaler.
        val cases = listOf(
            Case(KotlinProjectionAbiValueKind.Boolean, "Boolean", "Int8", "1.toByte()", "true"),
            Case(KotlinProjectionAbiValueKind.Int8, "Byte", "Int8", "(-7).toByte()", "(-7).toByte()"),
            Case(KotlinProjectionAbiValueKind.UInt8, "UByte", "Int8", "(-1).toByte()", "255.toUByte()"),
            Case(KotlinProjectionAbiValueKind.Int16, "Short", "Int16", "(-1234).toShort()", "(-1234).toShort()"),
            Case(KotlinProjectionAbiValueKind.UInt16, "UShort", "Int16", "(-1).toShort()", "65535.toUShort()"),
            Case(KotlinProjectionAbiValueKind.Char16, "Char", "Int16", "0xf123.toShort()", "'\\uf123'"),
            Case(KotlinProjectionAbiValueKind.Int32, "Int", "Int32", "-123456", "-123456"),
            Case(KotlinProjectionAbiValueKind.UInt32, "UInt", "Int32", "-1", "UInt.MAX_VALUE"),
            Case(KotlinProjectionAbiValueKind.Int64, "Long", "Int64", "-1234567890123L", "-1234567890123L"),
            Case(KotlinProjectionAbiValueKind.UInt64, "ULong", "Int64", "-1L", "ULong.MAX_VALUE"),
            Case(KotlinProjectionAbiValueKind.Float, "Float", "Float", "123.25f", "123.25f"),
            Case(KotlinProjectionAbiValueKind.Double, "Double", "Double", "456.125", "456.125"),
            Case(KotlinProjectionAbiValueKind.Enum, "GeneratedSourceEnum", "Int32", "-1", "GeneratedSourceEnum(UInt.MAX_VALUE)"),
        )
        val support = KotlinModulePlatformAbiCallSupport(
            com.squareup.kotlinpoet.ClassName("io.github.composefluent.winrt.runtime", "ScalarAbiSupport"),
        )
        val renderer = KotlinProjectionRenderer(modulePlatformAbiCalls = support)
        val functions = cases.map { case ->
            val binding = KotlinProjectionAbiTypeBinding(
                case.kind, case.type,
                resolvedTypeName = if (case.kind == KotlinProjectionAbiValueKind.Enum)
                    "io.github.composefluent.winrt.runtime.GeneratedSourceEnum" else case.type,
                enumUnderlyingType = if (case.kind == KotlinProjectionAbiValueKind.Enum) WinRTIntegralType.UInt32 else null,
            )
            val invocation = renderer.composeTypedProjectionCallSite(renderer.requireAbiCallPlan(
                bindingName = "sample.read${case.type}",
                returnBinding = binding,
                parameterBindings = listOf(KotlinProjectionAbiParameterBinding("value", binding)),
            ))
            val source = support.inlineInvocation(invocation.plan,
                listOf(CodeBlock.of("instance"), CodeBlock.of("slot")) + invocation.arguments)
            assertNotNull(case.type, source)
            val text = source.toString()
            assertTrue(text, text.contains("winRTProjectionCallSiteArguments"))
            assertFalse(text, text.contains("withWinRTScalarResult"))
            assertFalse(text, text.contains("requireSuccess()"))
            assertFalse(text, text.contains("Lowered while compiling the generated WinRT module"))
            "private fun generated${case.type}(instance: ComObjectReference, slot: Int, value: ${case.type}): ${case.type} = $text"
        }
        // Export the actual generated source for Windows JVM/Native integration validation.
        // This is a build artifact, never a hand-maintained projection fixture.
        val outputDirectory = System.getProperty("winrt.callsite.integration.output") ?: return
        support.renderFiles(KotlinProjectionGenerationLayout.SingleSourceSet).forEach { file ->
            File(outputDirectory, file.relativePath).apply { parentFile.mkdirs(); writeText(file.contents) }
        }
        File(outputDirectory, "GeneratedScalarSourceIntegrationTest.kt").apply {
            parentFile.mkdirs()
            writeText(buildString {
                appendLine("package io.github.composefluent.winrt.runtime")
                appendLine("import kotlin.test.*")
                appendLine("private data class GeneratedSourceEnum(val abiValue: UInt) { companion object Metadata {")
                appendLine("fun toAbi(value: GeneratedSourceEnum): UInt = value.abiValue")
                appendLine("fun fromAbi(value: UInt): GeneratedSourceEnum = GeneratedSourceEnum(value)")
                appendLine("} }")
                functions.forEach(::appendLine)
                appendLine("@WinRTProjectionCallSite private fun recipeInt(instance: ComObjectReference, slot: Int, value: Int): Int = TODO(\"comparison fixture\")")
                appendLine("@WinRTProjectionCallSite private fun recipeDouble(instance: ComObjectReference, slot: Int, value: Double): Double = TODO(\"comparison fixture\")")
                appendLine("class GeneratedScalarSourceIntegrationTest {")
                appendLine("@Test fun generated_scalar_getters_round_trip_through_abi() {")
                appendLine("val iid = Guid(\"fc05fd27-44c9-4fdd-92fd-8b8737eb58f4\")")
                appendLine("var fail = false")
                appendLine("val methods = listOf(")
                cases.forEach { case ->
                    appendLine("WinRTInspectableMethodDefinition(ComMethodSignature.of(ComAbiValueKind.${case.writer}, ComAbiValueKind.Pointer), handler = { args ->")
                    appendLine("assertEquals(${case.abi}, args[0])")
                    appendLine("PlatformAbi.write${case.writer}(args[1] as RawAddress, ${case.abi})")
                    appendLine("if (fail) KnownHResults.E_FAIL.value else 0 }),")
                }
                appendLine(")")
                appendLine("WinRTInspectableComObject(listOf(WinRTInspectableInterfaceDefinition(iid, methods)), defaultInterfaceId = iid).use { host ->")
                appendLine("host.createPrimaryReference().use { receiver ->")
                cases.forEachIndexed { index, case ->
                    appendLine("assertEquals(${case.expected}, generated${case.type}(receiver, ${index + 6}, ${case.expected}))")
                }
                appendLine("fail = true")
                appendLine("assertFailsWith<WinRTRuntimeException> { generatedInt(receiver, 12, -123456) }")
                appendLine("fail = false")
                appendLine("assertEquals(-123456, generatedInt(receiver, 12, -123456))")
                appendLine("assertEquals(-123456, recipeInt(receiver, 12, -123456))")
                appendLine("assertEquals(456.125, recipeDouble(receiver, 17, 456.125))")
                if (System.getProperty("winrt.callsite.benchmark") == "true") {
                    // Opt-in paired measurement; never assert a timing threshold in CI.
                    appendLine("fun sample(source: Boolean, wide: Boolean): Long {")
                    appendLine("var sum = 0.0")
                    appendLine("val elapsed = kotlin.time.measureTime { repeat(20000) {")
                    appendLine("sum += if (wide) { if (source) generatedDouble(receiver, 17, 456.125) else recipeDouble(receiver, 17, 456.125) }")
                    appendLine("else { (if (source) generatedInt(receiver, 12, -123456) else recipeInt(receiver, 12, -123456)).toDouble() }")
                    appendLine("} }")
                    appendLine("assertEquals((if (wide) 456.125 else -123456.0) * 20000, sum)")
                    appendLine("return elapsed.inWholeNanoseconds }")
                    appendLine("for (wide in listOf(false, true)) {")
                    appendLine("repeat(3) { sample(true, wide); sample(false, wide) }")
                    appendLine("repeat(9) { round ->")
                    appendLine("val first = sample(round % 2 == 0, wide); val second = sample(round % 2 != 0, wide)")
                    appendLine("println(\"CALLSITE_PAIR wide=\" + wide + \" sourceNs=\" + (if (round % 2 == 0) first else second) + \" recipeNs=\" + (if (round % 2 == 0) second else first))")
                    appendLine("} }")
                }
                appendLine("} } } }")
            })
        }
    }

    @Test
    fun reference_cells_round_trip_through_generated_outbound_and_ccw_code() {
        val namespace = "Sample.Storage"
        val point = WinRTTypeDefinition(namespace, "Position", WinRTTypeKind.Struct,
            abiSize = 8, abiAlignment = 4, isBlittable = true,
            fields = listOf("X", "Y").mapIndexed { index, name ->
                WinRTFieldDefinition(name, "Float", offset = index * 4, abiSize = 4, abiAlignment = 4)
            })
        val flags = WinRTTypeDefinition(namespace, "Options", WinRTTypeKind.Enum,
            customAttributes = listOf(WinRTCustomAttributeDefinition("System.FlagsAttribute")),
            enumUnderlyingType = WinRTIntegralType.UInt32,
            enumMembers = listOf(WinRTEnumMemberDefinition("First", 1UL), WinRTEnumMemberDefinition("Second", 2UL)))
        val mode = WinRTTypeDefinition(namespace, "Mode", WinRTTypeKind.Enum, enumUnderlyingType = WinRTIntegralType.Int32,
            enumMembers = listOf(WinRTEnumMemberDefinition("One", 1UL), WinRTEnumMemberDefinition("Alias", 1UL),
                WinRTEnumMemberDefinition("AnAliasLongEnoughToWrapAtTheReturnKeyword", 1UL)))
        val model = modelIn(namespace, point, flags, mode)
        val files = KotlinProjectionGenerator().generate(model)
        val support = KotlinModulePlatformAbiCallSupport(com.squareup.kotlinpoet.ClassName("sample.storage", "StorageAbi"))
        val renderer = KotlinProjectionRenderer(modulePlatformAbiCalls = support)
        val parameters = listOf(
            "count" to KotlinProjectionAbiTypeBinding(KotlinProjectionAbiValueKind.Int32, "Int"),
            "position" to KotlinProjectionAbiTypes(mapOf(point.qualifiedName to point), false, null)
                .classify(point.qualifiedName, namespace),
            "label" to KotlinProjectionAbiTypeBinding(KotlinProjectionAbiValueKind.String, "String"),
            "item" to KotlinProjectionAbiTypeBinding(KotlinProjectionAbiValueKind.Object, "Object"),
        ).map { (name, binding) -> KotlinProjectionAbiParameterBinding(name, binding, WinRTMetadataParameterCategory.Ref) }
        val method = WinRTMethodDefinition("Change", "Unit", parameters.map {
            WinRTParameterDefinition(it.name, it.typeBinding.typeName, typeIsByRef = true)
        })
        assertEquals(parameters.map { "io.github.composefluent.winrt.runtime.WinRTRef<" + it.typeBinding.typeName + ">" },
            method.projectedKotlinParameters().map { it.typeName })
        val plan = renderer.requireAbiCallPlan("Change", KotlinProjectionAbiTypeBinding(KotlinProjectionAbiValueKind.Unit, "Unit"), parameters)
        val invocation = renderer.composeTypedProjectionCallSite(plan)
        val call = support.inlineInvocation(invocation.plan, listOf(CodeBlock.of("receiver"), CodeBlock.of("6")) + invocation.arguments).toString()
        call.assertContainsAll("WinRTRef<kotlin.Int>", "WinRTRef<sample.storage.Position>", "WinRTRef<kotlin.String>", "WinRTCallSiteParameterDirection.REF")
        val ccw = KotlinProjectionSupportRenderer()
        val reads = parameters.mapIndexed { index, parameter ->
            "val " + parameter.name + " = " + ccw.authoringCcwDecodeArgumentCode(parameter, index)
        }.joinToString("\n")
        val writes = parameters.mapIndexed { index, parameter ->
            requireNotNull(ccw.authoringCcwPostInvocationParameterCode(parameter, index, parameter.name)).toString()
        }.joinToString("\n")
        reads.assertContainsAll("PlatformAbi.readInt32(rawArgs[0]", "Position.Metadata.fromAbi(rawArgs[1]", "PlatformAbi.readPointer(rawArgs[2]")
        writes.assertContainsAll("count.value", "position.value", "label.value", "disposeAbi(previous)")
        val codecs = support.renderFiles(KotlinProjectionGenerationLayout.SingleSourceSet).single().contents
        codecs.assertContainsAll("WinRTObjectMarshaller.createInputMarshaler(", "WinRTObjectMarshaller.fromOwnedAbi(")
        val output = System.getProperty("winrt.callsite.integration.output") ?: return
        // The runtime test module already supplies System.Object via BorrowedObjectCodec.
        // A module can have only one ABI descriptor and codec set for that identity.
        for (file in files) {
            File(output, file.relativePath).apply { parentFile.mkdirs(); writeText(file.contents) }
        }
        File(output, "GeneratedRefIntegrationTest.kt").writeText("""
            package sample.storage

            import io.github.composefluent.winrt.runtime.*
            import kotlin.test.*

            class GeneratedRefIntegrationTest {
                @Test fun valuesAndFlags() {
                    val p = Position(-0f, 4f)
                    val (x, y) = p
                    assertEquals(-0f, x)
                    assertEquals(4f, y)
                    assertEquals(p, p.copy(x = 0f))
                    assertEquals(p.hashCode(), p.copy(x = 0f).hashCode())
                    assertEquals("Position(x=2.0, y=4.0)", p.copy(x = 2f).toString())
                    assertEquals(listOf(Options.First, Options.Second), Options.entries)
                    assertEquals(Options.Second, Options.valueOfOrNull("Second"))
                    assertNull(Options.valueOfOrNull("First, Second"))
                    assertEquals(Mode.One, Mode.valueOfOrNull("Alias"))
                    assertEquals(Mode.One, Mode.valueOfOrNull("AnAliasLongEnoughToWrapAtTheReturnKeyword"))
                    assertEquals(3, Mode.entries.size)
                    assertNull(Mode.valueOfOrNull("one"))
                    val both = Options.First + Options.Second
                    assertEquals(Options.First, both - Options.Second)
                    assertEquals(Options.Second, both xor Options.First)
                    assertTrue((both and both.inv()).isEmpty)
                }

                private fun invoke(receiver: ComObjectReference, count: WinRTRef<Int>, position: WinRTRef<Position>, label: WinRTRef<String>, item: WinRTRef<Any?>) {
                    $call
                }

                @Test fun writeBackOnlyOnSuccess() {
                    val iid = Guid("45ec8b39-ecf1-4fee-bfba-ee900b4ee066")
                    var fail = true
                    val pointer = ComAbiValueKind.Pointer
                    val method = WinRTInspectableMethodDefinition(ComMethodSignature.of(pointer, pointer, pointer, pointer), handler = { rawArgs ->
                        $reads
                        count.value += 1
                        position.value = position.value.copy(x = position.value.x + 3f)
                        label.value += "!"
                        item.value = (item.value as Int?)?.takeIf { it < 42 }?.plus(2)
                        $writes
                        if (fail) KnownHResults.E_FAIL.value else 0
                    })
                    WinRTInspectableComObject(listOf(WinRTInspectableInterfaceDefinition(iid, listOf(method))), defaultInterfaceId = iid).use { host ->
                        host.createPrimaryReference().use { receiver ->
                            val number = WinRTRef(41)
                            val point = WinRTRef(Position(2f, 8f))
                            val text = WinRTRef("hello")
                            val item = WinRTRef<Any?>(40)
                            assertFailsWith<WinRTRuntimeException> { invoke(receiver, number, point, text, item) }
                            assertEquals(41, number.value)
                            assertEquals(Position(2f, 8f), point.value)
                            assertEquals("hello", text.value)
                            assertEquals(40, item.value)
                            fail = false
                            invoke(receiver, number, point, text, item)
                            assertEquals(42, number.value)
                            assertEquals(Position(5f, 8f), point.value)
                            assertEquals("hello!", text.value)
                            assertEquals(42, item.value)
                            invoke(receiver, number, point, text, item)
                            assertNull(item.value)
                            invoke(receiver, number, point, text, item)
                            assertNull(item.value)
                        }
                    }
                }
            }
        """.trimIndent())
    }

    private data class Case(val kind: KotlinProjectionAbiValueKind, val type: String, val writer: String, val abi: String, val expected: String)
}
