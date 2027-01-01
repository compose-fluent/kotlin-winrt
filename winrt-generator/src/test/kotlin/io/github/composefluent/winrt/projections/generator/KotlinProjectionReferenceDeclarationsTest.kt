package io.github.composefluent.winrt.projections.generator

import com.squareup.kotlinpoet.*
import io.github.composefluent.winrt.metadata.*
import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Files

class KotlinProjectionReferenceDeclarationsTest {
    @Test fun type_only_references_may_regroup_unless_inline_ir_needs_the_original_paths() {
        fun file(type: TypeSpec): KotlinProjectionFile {
            val name = requireNotNull(type.name)
            return KotlinProjectionFile("probe/$name.kt", "probe", "",
                FileSpec.builder("probe", name).addType(type).build())
        }
        val payload = file(TypeSpec.classBuilder("Payload").addFunction(
            FunSpec.builder("body").addCode("/* %L */", "x".repeat(221_000)).build()
        ).build())
        val plain = listOf(payload, file(TypeSpec.classBuilder("Widget").build()))
        assertEquals(2, plain.groupByPackage().size)
        val reference = plain.groupByPackage(PackageLayout.Reference).single()
        assertTrue(reference.contents, "class Payload" in reference.contents && "class Widget" in reference.contents)
        assertFalse("xxx" in reference.contents)

        val nestedFunction = TypeSpec.companionObjectBuilder().addFunction(
            FunSpec.builder("version").addModifiers(KModifier.INLINE).returns(INT).addStatement("return 1").build()
        ).build()
        val nestedGetter = TypeSpec.companionObjectBuilder().addProperty(
            PropertySpec.builder("version", INT).getter(
                FunSpec.getterBuilder().addModifiers(KModifier.INLINE).addStatement("return 1").build()
            ).build()
        ).build()
        for (companion in listOf(nestedFunction, nestedGetter)) {
            val files = listOf(payload, file(TypeSpec.classBuilder("Widget").addType(companion).build()))
            val full = files.groupByPackage()
            val references = files.reversed().groupByPackage(PackageLayout.Reference)
            assertEquals(full.map { it.relativePath }, references.map { it.relativePath })
            assertEquals(full.single { "class Widget" in it.contents }, references.single { "class Widget" in it.contents })
        }
    }

    @Test fun dense_type_groups_split_early_only_when_no_facade_or_inline_path_is_published() {
        val methods = List(500) { FunSpec.builder("m$it").addModifiers(KModifier.ABSTRACT).build() }
        val types = listOf("First", "Second").map { name ->
            FileSpec.builder("probe", name)
                .addType(TypeSpec.interfaceBuilder(name).addFunctions(methods).build())
                .build().projectionFile()
        }
        val facade = FileSpec.builder("probe", "Adapter")
            .addFunction(FunSpec.builder("adapt").build()).build().projectionFile()
        val inline = FileSpec.builder("probe", "Api").addType(
            TypeSpec.classBuilder("Api").addFunction(
                FunSpec.builder("version").addModifiers(KModifier.INLINE).returns(INT).addStatement("return 1").build()
            ).build()
        ).build().projectionFile()
        for (layout in listOf(PackageLayout.Implementation, PackageLayout.Reference)) {
            val split = types.groupByPackage(layout)
            assertEquals(2, split.size)
            assertEquals(split, types.reversed().groupByPackage(layout))
            for (fixed in listOf(facade, inline)) {
                assertEquals("probe/probe.kt", (types + fixed).groupByPackage(layout).single().relativePath)
            }
        }
    }

    @Test fun repeated_reference_bodies_share_one_private_stub_unless_a_member_shadows_it() {
        fun file(count: Int, shadow: Boolean = false): FileSpec {
            val type = TypeSpec.classBuilder("Api")
            repeat(count) { n ->
                type.addFunction(FunSpec.builder("entry$n").returns(INT).addStatement("return 42").build())
            }
            if (shadow) type.addFunction(FunSpec.builder("__winrtStub").returns(INT).addStatement("return 7").build())
            return FileSpec.builder("probe", "Api").addType(type.build()).build()
        }
        val reference = file(4).referenceDeclarations()
        val text = reference.toString()
        assertEquals(1, text.split("WinRT reference projection").size - 1)
        assertTrue(text, "private fun __winrtStub()" in text)
        assertEquals(text, reference.referenceDeclarations().toString())
        assertFalse("__winrtStub" in file(1).referenceDeclarations().toString())
        val shadow = file(4, shadow = true).referenceDeclarations().toString()
        assertFalse(shadow, "private fun __winrtStub()" in shadow)
        assertEquals(5, shadow.split("WinRT reference projection").size - 1)
    }

    @Test fun constructor_promotion_preserves_keyword_parameter_initializers() {
        val type = TypeSpec.classBuilder("Entry").addModifiers(KModifier.DATA)
            .primaryConstructor(FunSpec.constructorBuilder().addParameter("value", INT).build())
            .addProperty(PropertySpec.builder("value", INT).initializer("value").build()).build()
        val reference = FileSpec.builder("probe", "Entry").addType(type).build().referenceDeclarations().toString()
        assertTrue(reference, reference.contains("val `value`: Int"))
        assertFalse(reference, reference.contains("WinRT reference projection"))
    }

    @Test fun reference_uses_the_same_signatures_and_preserves_inline_defaults_and_constructor_properties() {
        val type = TypeSpec.classBuilder("Value").addModifiers(KModifier.DATA)
            .primaryConstructor(FunSpec.constructorBuilder().addParameter(
                ParameterSpec.builder("number", INT).defaultValue("42").build()).build())
            .addProperty(PropertySpec.builder("number", INT).initializer("number").build())
            .addFunction(FunSpec.builder("normal").returns(INT).addStatement("return number + 17").build())
            .addFunction(FunSpec.builder("inlined").addModifiers(KModifier.INLINE).returns(INT)
                .addStatement("return normal() + 1").build())
            .addInitializerBlock(CodeBlock.of("println(%S)", "implementation initializer"))
            .build()
        val reference = FileSpec.builder("probe", "Value").addType(type).build().referenceDeclarations().toString()
        assertTrue(reference, reference.contains("val number: Int = 42"))
        assertTrue(reference, reference.contains("normal() + 1"))
        assertFalse(reference, reference.contains("number + 17"))
        assertFalse(reference, reference.contains("implementation initializer"))
    }

    @Test fun reference_keeps_the_jvm_facade_when_removing_large_method_bodies() {
        fun file(name: String, function: FunSpec) = KotlinProjectionFile(
            "probe/$name.kt", "probe", "", FileSpec.builder("probe", name).addFunction(function).build(),
        )
        val files = listOf(
            file("Body", FunSpec.builder("body").addCode("/* %L */", "x".repeat(221_000)).build()),
            file("Adapter", FunSpec.builder("adapter").addAnnotation(PublishedApi::class)
                .addModifiers(KModifier.INTERNAL, KModifier.INLINE).addStatement("body()").build()),
        )
        val implementation = files.groupByPackage()
        val reference = files.reversed().groupByPackage(PackageLayout.Reference)
        assertEquals(2, implementation.size)
        assertEquals(implementation.map { it.relativePath }, reference.map { it.relativePath })
        assertEquals(implementation.single { "adapter()" in it.contents }, reference.single { "adapter()" in it.contents })
        assertFalse(reference.any { "xxx" in it.contents })
    }

    private val model = WinRTMetadataModel(listOf(WinRTNamespace("ReferenceFixture", listOf(
        WinRTTypeDefinition(namespace = "ReferenceFixture", name = "Point", kind = WinRTTypeKind.Struct,
            fields = listOf(WinRTFieldDefinition("X", "Int32"), WinRTFieldDefinition("Y", "Int32"))),
    ))))

    @Test fun grouped_reference_strips_struct_bodies_before_writing_the_package() {
        val root = Files.createTempDirectory("winrt-reference")
        try {
            val generator = KotlinProjectionGenerator(groupProjectionFilesByPackageOnWrite = true, referenceProjection = true)
            generator.generateTo(model, root)
            val file = root.toFile().walkTopDown().single { it.name == "referencefixture.kt" }
            val source = file.readText()
            assertTrue(source, source.contains("public data class Point("))
            assertTrue(source, source.contains("WinRT reference projection"))
            assertEquals(0, generator.generateTo(model, root).writtenFiles)
        } finally {
            root.toFile().deleteRecursively()
        }
    }

    @Test fun real_struct_declarations_keep_their_shape_without_runtime_method_bodies() {
        val implementation = KotlinProjectionGenerator().generate(model).first { it.relativePath.endsWith("/Point.kt") }
        val reference = KotlinProjectionGenerator(referenceProjection = true).generate(model)
            .first { it.relativePath.endsWith("/Point.kt") }
        assertTrue(reference.contents, reference.contents.contains("public data class Point("))
        assertTrue(implementation.contents, implementation.contents.contains("public data class Point("))
        assertFalse(reference.contents, reference.contents.contains("import java."))
        assertTrue(reference.contents, reference.contents.contains("WinRT reference projection"))
        assertNotEquals(implementation.contents, reference.contents)
        assertEquals(implementation.relativePath, reference.relativePath)
    }
}
