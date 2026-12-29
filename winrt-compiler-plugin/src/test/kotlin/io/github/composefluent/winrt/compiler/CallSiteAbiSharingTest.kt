package io.github.composefluent.winrt.compiler

import io.github.composefluent.winrt.runtime.ComObjectReference
import io.github.composefluent.winrt.runtime.Guid
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.PrintStream
import java.nio.file.Files
import org.jetbrains.kotlin.cli.common.ExitCode
import org.jetbrains.kotlin.cli.jvm.K2JVMCompiler
import org.jetbrains.org.objectweb.asm.ClassReader
import org.jetbrains.org.objectweb.asm.Opcodes
import org.jetbrains.org.objectweb.asm.tree.ClassNode
import org.jetbrains.org.objectweb.asm.tree.FieldInsnNode
import org.jetbrains.org.objectweb.asm.tree.MethodInsnNode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CallSiteAbiSharingTest {
    @Test
    fun physical_signatures_share_invocations_across_files_without_sharing_typed_bodies() {
        // Files with the same ABI and linkage share one physical call. An incremental compile
        // of an ordinary caller must never replace the target already linked by an inline body.
        val directory = Files.createTempDirectory("winrt-abi-sharing").toFile()
        try {
            val published = setOf("First", "Fifth")
            val sources = listOf("First", "Second", "Third", "Fourth", "Fifth")
                .map { name ->
                    val carrier = if (name == "Third") "Long" else "RawAddress"
                    File(directory, "$name.kt").apply {
                        writeText("""
                            package test.${name.lowercase()}
                            import io.github.composefluent.winrt.runtime.*
                            @WinRTAbiCallSite
                            ${if (name in published) "inline " else ""}fun invoke$name(receiver: RawComPtr, slot: Int, value: $carrier): Int = TODO("ABI")
                        """.trimIndent())
                    }
                }
            val classpath = listOf(Guid::class.java, ComObjectReference::class.java, Unit::class.java).map {
                File(it.protectionDomain.codeSource.location.toURI()).absolutePath
            }.distinct().joinToString(File.pathSeparator)
            val pluginPaths = System.getProperty("winrt.test.callsitePluginClasspath")
                .split(File.pathSeparator).joinToString(",")
            val legacyHandles = File(directory, "LegacyHandles.kt").apply {
                writeText("""
                    package io.github.composefluent.winrt.runtime
                    object WinRTJvmFfmDowncallHandles {
                        object Words {
                            fun createExactHResultWordHandle(vararg layouts: java.lang.foreign.MemoryLayout):
                                java.lang.invoke.MethodHandle = TODO()
                        }
                    }
                """.trimIndent())
            }
            fun compile(index: Int, ordered: List<File>, legacy: Boolean = false): Map<String, String> {
                val destination = File(directory, "classes$index")
                val output = ByteArrayOutputStream()
                val exit = PrintStream(output).use { stream ->
                    K2JVMCompiler().exec(stream,
                        "-no-stdlib", "-no-reflect", "-jvm-target", "17",
                        "-opt-in=io.github.composefluent.winrt.runtime.InternalWinRTApi",
                        "-classpath", classpath, "-Xplugin=$pluginPaths",
                        "-module-name", "sharing-test", "-d", destination.absolutePath,
                        *(if (legacy) ordered + legacyHandles else ordered).map(File::getAbsolutePath).toTypedArray(),
                    )
                }
                assertEquals(output.toString(), ExitCode.OK, exit)
                val classes = destination.walkTopDown().filter { it.extension == "class" }.map {
                    ClassNode().apply { ClassReader(it.readBytes()).accept(this, 0) }
                }.toList()
                val owners = classes.filter { owner -> owner.fields.any { it.desc == "Ljava/lang/invoke/MethodHandle;" } }
                owners.forEach { owner ->
                    assertTrue(owner.name.startsWith("io/github/composefluent/winrt/generated/abi/"))
                    assertEquals(1, owner.fields.count { it.desc == "Ljava/lang/invoke/MethodHandle;" })
                    assertTrue(owner.fields.single().access and Opcodes.ACC_FINAL != 0)
                    assertTrue(owner.fields.single().access and Opcodes.ACC_PRIVATE != 0)
                    val factory = owner.methods.single { it.name == "<clinit>" }.instructions.toArray()
                        .filterIsInstance<MethodInsnNode>().single { it.name == "createExactHResultWordHandle" }
                    assertEquals("io/github/composefluent/winrt/runtime/WinRTJvmFfmDowncallHandles\$Words", factory.owner)
                }
                val calls = classes.flatMap { it.methods }.filter { it.name.startsWith("invoke") }
                assertEquals(ordered.size, calls.size)
                val physicalCalls = owners.associate { owner ->
                    val method = owner.methods.single { it.name.contains("kotlinWinRTAbiInvoke_") }
                    assertTrue(method.access and Opcodes.ACC_PUBLIC != 0)
                    assertEquals(1, method.instructions.toArray().filterIsInstance<MethodInsnNode>()
                        .count { it.owner == "java/lang/invoke/MethodHandle" && it.name == "invokeExact" })
                    val instructions = method.instructions.toArray()
                    val segments = instructions.filterIsInstance<MethodInsnNode>()
                        .filter { it.owner == "java/lang/foreign/MemorySegment" }
                    assertEquals(if (legacy) 0 else 2, instructions.filterIsInstance<FieldInsnNode>()
                        .count { it.opcode == Opcodes.GETSTATIC && it.name == "ALL_MEMORY" })
                    assertEquals(if (legacy) 2 else 0, segments.count { it.name == "reinterpret" })
                    assertEquals(if (legacy) 1 else 0, segments.count { it.name == "getAtIndex" })
                    assertEquals(if (legacy) 0 else 2, segments.count { it.name == "get" && it.desc.endsWith(")J") })
                    assertEquals(1, segments.count { it.name == "ofAddress" })
                    owner.name to method
                }
                val reads = calls.associate { method ->
                    assertEquals(0, method.instructions.toArray().filterIsInstance<MethodInsnNode>()
                        .count { it.owner == "java/lang/invoke/MethodHandle" })
                    val call = method.instructions.toArray().filterIsInstance<MethodInsnNode>()
                        .single { it.name.contains("kotlinWinRTAbiInvoke_") }
                    val target = physicalCalls.getValue(call.owner)
                    assertEquals(call.name, target.name)
                    assertEquals(call.desc, target.desc)
                    val caller = method.name.removePrefix("invoke").substringBefore('-')
                    val implementationOnly = caller !in published
                    assertEquals(implementationOnly, target.access and Opcodes.ACC_SYNTHETIC != 0)
                    if (implementationOnly) {
                        assertEquals("access\$kotlinWinRTAbiInvoke_", call.name)
                    } else {
                        // A consumer compiled before synthetic accessors were introduced links this exact pair.
                        assertEquals("KotlinWinRTAbi_140e5087830d5b49cb4d2fb5cc8e6cfcKt", call.owner.substringAfterLast('/'))
                        assertEquals("kotlinWinRTAbiInvoke_f85ee832c845a7706cd1afef6d87a584-a1IvkLU", call.name)
                    }
                    caller to call.owner
                }
                assertEquals(ordered.map { it.nameWithoutExtension }.toSet(), reads.keys)
                assertEquals(physicalCalls.keys, reads.values.toSet())
                return reads
            }
            val mixed = compile(0, sources)
            assertEquals(mixed.getValue("First"), mixed.getValue("Fifth"))
            assertEquals(mixed.getValue("Second"), mixed.getValue("Fourth"))
            assertEquals("KotlinWinRTAbi_c3bd36469ff8a5fea9c9a8ad16eae9ebKt", mixed.getValue("Third").substringAfterLast('/'))
            assertEquals("Ordinary pointers and Long use one JAVA_LONG word", mixed.getValue("Second"), mixed.getValue("Third"))
            assertEquals("Inline linkage stays separate", 2, mixed.values.toSet().size)
            assertEquals("Source order", mixed, compile(1, sources.reversed()))
            assertEquals("Legacy runtime linkage", mixed, compile(5, sources, legacy = true))
            val (inlineFiles, ordinaryFiles) = sources.partition { it.nameWithoutExtension in published }
            val (longFiles, addressFiles) = ordinaryFiles.partition { it.nameWithoutExtension == "Third" }
            val separate = compile(2, inlineFiles) + compile(3, addressFiles) + compile(4, longFiles)
            assertEquals("Separate incremental rounds", mixed, separate)
        } finally {
            directory.deleteRecursively()
        }
    }
}
