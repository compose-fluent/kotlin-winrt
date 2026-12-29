package io.github.composefluent.winrt.build

import org.gradle.testfixtures.ProjectBuilder
import org.junit.Assert.*
import org.junit.Test
import org.objectweb.asm.*

class StripPrebuiltProjectionBytecodeTaskTest {
    private fun fixture(name: String, access: Int = 0, published: Boolean = false): ByteArray {
        val writer = ClassWriter(0)
        writer.visit(Opcodes.V17, access, name, null, "java/lang/Object", null)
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
        val module = input.resolve("META-INF/sample-winrt-projection.kotlin_module")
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
