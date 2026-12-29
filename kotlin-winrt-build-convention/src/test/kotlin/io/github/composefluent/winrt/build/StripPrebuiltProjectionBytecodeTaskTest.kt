package io.github.composefluent.winrt.build

import org.gradle.testfixtures.ProjectBuilder
import org.junit.Assert.*
import org.junit.Test
import org.objectweb.asm.*
import kotlin.reflect.full.functions
import kotlin.reflect.full.memberProperties

@Target(AnnotationTarget.PROPERTY)
annotation class ReflectionMarker

class ReflectionSample(@ReflectionMarker val label: String?) {
    fun echo(input: String): String = input
}

class StripPrebuiltProjectionBytecodeTaskTest {
    @Test fun preservesKotlinReflection() {
        val original = ReflectionSample::class.java
        val raw = original.getResourceAsStream("/" + original.name.replace('.', '/') + ".class")!!.use { it.readBytes() }
        val bytes = stripProjectionClass(ClassReader(raw))
        val stripped = object : ClassLoader(original.classLoader) {
            fun load() = defineClass(original.name, bytes, 0, bytes.size)
        }.load()
        for (type in listOf(original.kotlin, stripped.kotlin)) {
            val property = type.memberProperties.single { it.name == "label" }
            assertTrue(property.returnType.isMarkedNullable)
            assertEquals(ReflectionMarker::class, property.annotations.single().annotationClass)
            val instance = type.constructors.single().call(null)
            assertNull(property.call(instance))
            val echo = type.functions.single { it.name == "echo" }
            assertFalse(echo.returnType.isMarkedNullable)
            assertEquals("ok", echo.call(instance, "ok"))
        }
    }

    @Test fun stripsOnlyCompileTimeAnnotationsAndEmptySyntheticCarriers() {
        val runtime = "Lio/github/composefluent/winrt/runtime/"
        val writer = ClassWriter(0)
        writer.visit(Opcodes.V17, Opcodes.ACC_PUBLIC, "Example", null, "java/lang/Object", null)
        writer.visitAnnotation("${runtime}WinRTProjectedInterface;", false).visitEnd()
        writer.visitField(0, "label", "Ljava/lang/String;", null, null).apply {
            visitAnnotation("Lorg/jetbrains/annotations/Nullable;", false).visitEnd()
            visitEnd()
        }
        writer.visitMethod(Opcodes.ACC_ABSTRACT, "compute", "(I)V", null, null).apply {
            visitAnnotation("${runtime}WinRTProjectionCallSite;", false).visitEnd()
            visitParameterAnnotation(0, "${runtime}WinRTProjectionParameter;", false).visitEnd()
            visitParameterAnnotation(0, "Lorg/jetbrains/annotations/NotNull;", false).visitEnd()
            visitEnd()
        }
        fun carrier(name: String, annotation: String? = null, synthetic: Boolean = true, code: Boolean = false) {
            val flags = Opcodes.ACC_STATIC or (if (synthetic) Opcodes.ACC_SYNTHETIC else 0)
            writer.visitMethod(flags, "$name\$annotations", "()V", null, null).apply {
                visitAnnotation("Lkotlin/PublishedApi;", false).visitEnd()
                visitAnnotation("${runtime}InternalWinRTApi;", false).visitEnd()
                if (annotation != null) visitAnnotation(annotation, true).visitEnd()
                visitCode()
                visitInsn(Opcodes.NOP)
                if (code) {
                    visitInsn(Opcodes.ICONST_0)
                    visitInsn(Opcodes.POP)
                }
                visitInsn(Opcodes.RETURN)
                visitMaxs(1, 0)
                visitEnd()
            }
        }
        carrier("getEmpty")
        carrier("getVersion", "${runtime}WinRTContractVersion;")
        carrier("getLegacy", "Lkotlin/Deprecated;")
        carrier("real", synthetic = false)
        carrier("body", code = true)
        writer.visitEnd()
        val text = stripProjectionClass(ClassReader(writer.toByteArray())).toString(Charsets.ISO_8859_1)
        for (removed in listOf("Nullable;", "NotNull;", "WinRTProjectedInterface;", "WinRTProjectionCallSite;",
            "WinRTProjectionParameter;", "InternalWinRTApi;", "PublishedApi;", "getEmpty\$annotations")) {
            assertFalse(removed, removed in text)
        }
        for (kept in listOf("WinRTContractVersion;", "Deprecated;", "getVersion\$annotations",
            "getLegacy\$annotations", "real\$annotations", "body\$annotations")) assertTrue(kept, kept in text)
    }

    private fun fixture(name: String, access: Int = 0, published: Boolean = false): ByteArray {
        val writer = ClassWriter(0)
        writer.visit(Opcodes.V17, access, name, null, "java/lang/Object", null)
        if (name.endsWith("\$1")) writer.visitInnerClass(name, null, null, access)
        writer.visitSource("Sample.kt", "SMAP\nSample.kt\nKotlin\n*E\n")
        writer.visitAnnotation("Lkotlin/Metadata;", true).visitEnd()
        if (published) writer.visitAnnotation("Lkotlin/PublishedApi;", false).visitEnd()
        writer.visitMethod(Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC, "abs", "(I)I", null, null).apply {
            visitParameter("value", 0)
            visitCode()
            val start = Label()
            val positive = Label()
            val end = Label()
            visitLabel(start)
            visitLineNumber(17, start)
            visitVarInsn(Opcodes.ILOAD, 0)
            visitJumpInsn(Opcodes.IFGE, positive)
            visitVarInsn(Opcodes.ILOAD, 0)
            visitInsn(Opcodes.INEG)
            visitInsn(Opcodes.IRETURN)
            visitLabel(positive)
            visitFrame(Opcodes.F_SAME, 0, null, 0, null)
            visitVarInsn(Opcodes.ILOAD, 0)
            visitInsn(Opcodes.IRETURN)
            visitLabel(end)
            visitLocalVariable("deadLocalName", "I", null, start, end, 0)
            visitMaxs(2, 2)
            visitEnd()
        }
        writer.visitMethod(Opcodes.ACC_STATIC, "consume", "(Ljava/util/List;)V", null, null).apply {
            val start = Label()
            val end = Label()
            visitCode()
            visitLabel(start)
            visitInsn(Opcodes.RETURN)
            visitLabel(end)
            visitLocalVariable("items", "Ljava/util/List;", "Ljava/util/List<Ljava/lang/String;>;", start, end, 0)
            visitMaxs(0, 1)
            visitEnd()
        }
        writer.visitEnd()
        return writer.toByteArray()
    }

    @Test fun stripsDebugDataAndRetainsExecutableCode() {
        val project = ProjectBuilder.builder().build()
        val task = project.tasks.register("strip", StripPrebuiltProjectionBytecodeTask::class.java).get()
        val input = project.file("input").apply { mkdirs() }
        val output = project.file("output").apply { mkdirs() }
        task.inputDirectory.set(input)
        task.outputDirectory.set(output)
        val raw = fixture("Sample", Opcodes.ACC_PUBLIC)
        input.resolve("Sample.class").writeBytes(raw)
        val module = input.resolve("META-INF/winrt_0123456789ab.kotlin_module")
        module.parentFile.mkdirs()
        module.writeBytes(byteArrayOf(0, -1, 42))
        output.resolve("stale.class").createNewFile()
        task.strip()
        assertFalse(output.resolve("stale.class").exists())
        assertArrayEquals(module.readBytes(), output.resolve(module.relativeTo(input)).readBytes())
        val bytes = output.resolve("Sample.class").readBytes()
        val text = bytes.toString(Charsets.ISO_8859_1)
        for (removed in listOf("SourceDebugExtension", "SMAP", "LocalVariableTable", "LocalVariableTypeTable",
            "Ljava/util/List<Ljava/lang/String;>;", "deadLocalName")) {
            assertTrue(removed, removed in raw.toString(Charsets.ISO_8859_1))
            assertFalse(removed, removed in text)
        }
        for (kept in listOf("SourceFile", "Sample.kt", "LineNumberTable", "MethodParameters", "StackMapTable")) {
            assertTrue(kept, kept in text)
        }
        // Code header (max_stack, max_locals, length) and exact opcodes, including branch offset.
        val code = byteArrayOf(0, 2, 0, 2, 0, 0, 0, 9, 26, -100, 0, 6, 26, 116, -84, 26, -84)
        for (data in listOf(raw, bytes)) {
            assertTrue(data.toString(Charsets.ISO_8859_1).contains(code.toString(Charsets.ISO_8859_1)))
        }
        val loaded = object : ClassLoader(javaClass.classLoader) {
            fun load() = defineClass("Sample", bytes, 0, bytes.size)
        }.load()
        val abs = loaded.getMethod("abs", Int::class.javaPrimitiveType)
        assertEquals("value", abs.parameters.single().name)
        assertEquals(42, abs.invoke(null, -42))
        assertEquals(7, abs.invoke(null, 7))
    }

    @Test fun metadataIsRemovedOnlyForImplementationClasses() {
        fun retained(name: String, access: Int = 0, published: Boolean = false): Boolean {
            val bytes = stripProjectionClass(ClassReader(fixture(name, access, published)))
            return "Lkotlin/Metadata;" in bytes.toString(Charsets.ISO_8859_1)
        }
        val support = "io/github/composefluent/winrt/projections/support/"
        for (helper in listOf("WinRTClosedProjection_X", "WinRTEventProjectionHelper_X",
            "WinRTEventProjectionHelpers_X", "_EventSource_X", "CcwHolder_X",
            "ProjectedInterfaceCcwDefinitionHolder_X", "WinRTProjectionIndex_X",
            "WinRTModulePlatformAbiCall_X\$Metadata_0", "Sample\$NativeProjection", "Sample\$EntrySnapshot")) {
            assertFalse(helper, retained(support + helper, Opcodes.ACC_PUBLIC))
            assertTrue(helper, retained(support + helper + "\$Metadata", Opcodes.ACC_PUBLIC))
        }
        assertFalse(retained("Sample\$Metadata\$1", Opcodes.ACC_PUBLIC))
        assertTrue(retained("Sample\$Metadata", Opcodes.ACC_PUBLIC))
        assertTrue(retained("example/WinRTClosedProjection_X", Opcodes.ACC_PUBLIC))
        assertTrue(retained("Public", Opcodes.ACC_PUBLIC))
        assertTrue(retained("Public_EventSource_Foo", Opcodes.ACC_PUBLIC))
        assertTrue(retained("Sample\$Metadata"))
        assertTrue(retained("Sample\$NativeProjection", published = true))
        assertTrue(retained("WinRTModulePlatformAbiCall_X_Abi_1"))
        assertTrue(retained("WinRTProjectionSupportAnchor_X"))
        assertTrue(retained("WinRTProjectedInterfaceCcwFactories_X"))
        assertFalse(retained("Sample\$NativeProjection"))
        assertFalse(retained("Sample\$createEventSourceState\$1"))
        assertFalse(retained("PackagePrivate"))
    }
}
