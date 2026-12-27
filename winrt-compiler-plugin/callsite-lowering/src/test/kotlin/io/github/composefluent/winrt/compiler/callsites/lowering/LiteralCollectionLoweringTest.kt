package io.github.composefluent.winrt.compiler.callsites.lowering

import io.github.composefluent.winrt.compiler.callsites.WinRTProjectionCallSiteAbiCarrier
import org.jetbrains.kotlin.cli.common.ExitCode
import org.jetbrains.kotlin.cli.jvm.K2JVMCompiler
import org.jetbrains.org.objectweb.asm.ClassReader
import org.jetbrains.org.objectweb.asm.tree.ClassNode
import org.jetbrains.org.objectweb.asm.tree.JumpInsnNode
import org.jetbrains.org.objectweb.asm.tree.MethodInsnNode
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.PrintStream
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class LiteralCollectionLoweringTest {
    @Test
    fun literal_handles_precede_repeat_and_old_runtimes_keep_original_calls() {
        val root = Files.createTempDirectory("literal-collections").toFile()
        try {
            val service = "META-INF/services/org.jetbrains.kotlin.compiler.plugin.CompilerPluginRegistrar"
            File(root, service).apply {
                parentFile.mkdirs()
                writeText(WinRTProjectionCallSiteCompilerPluginRegistrar::class.java.name)
            }
            fun path(type: Class<*>) = File(type.protectionDomain.codeSource.location.toURI()).absolutePath
            val plugin = listOf(root.absolutePath, path(WinRTProjectionCallSiteCompilerPluginRegistrar::class.java),
                path(WinRTProjectionCallSiteAbiCarrier::class.java)).joinToString(",")
            val source = File(root, "Reads.kt")
            for (modern in listOf(true, false)) {
                source.writeText(runtime + (if (modern) literals else "") + client)
                val output = File(root, "classes-$modern")
                val messages = ByteArrayOutputStream()
                val exit = PrintStream(messages).use {
                    K2JVMCompiler().exec(it, "-no-stdlib", "-no-reflect", "-classpath", path(Unit::class.java),
                        "-Xplugin=$plugin", "-d", output.absolutePath, source.absolutePath)
                }
                assertEquals(ExitCode.OK, exit, messages.toString())
                val node = ClassNode()
                ClassReader(File(output, "io/github/composefluent/winrt/runtime/ReadsKt.class").readBytes()).accept(node, 0)
                fun instructions(name: String) = node.methods.single { it.name == name }.instructions.toArray().toList()
                fun calls(name: String) = instructions(name).filterIsInstance<MethodInsnNode>().map { it.name }
                assertTrue("selectPreviousMapType" !in calls("hits"))
                assertTrue("acquireWinRTMapResultWitness" in calls("retain"))
                assertTrue(calls("retain").count { it == "releaseWinRTMapResultWitness" } >= 2)
                assertTrue(node.methods.single { it.name == "retain" }.tryCatchBlocks.any { it.type == null })
                for (name in listOf("hits", "retain", "parameter")) {
                    val code = instructions(name)
                    val loop = code.filterIsInstance<JumpInsnNode>().single { code.indexOf(it.label) < code.indexOf(it) }
                    val loads = code.filterIsInstance<MethodInsnNode>().filter { it.name == "cachedLiteralHString" }
                    assertEquals(if (modern) 1 else 0, loads.size, name)
                    if (modern) assertTrue(code.indexOf(loads.single()) < code.indexOf(loop.label))
                }
                assertTrue((if (modern) "literalCheck" else "oldCheck") in calls("direct"))
                assertTrue((if (modern) "literalRead" else "get") in calls("plain"))
                assertTrue((if (modern) "appendLiteralHString" else "add") in calls("append"))
                assertTrue("get" in calls("dynamic"))
                assertTrue("get" in calls("empty"))
                assertTrue("cachedLiteralHString" !in calls("dynamic"))
            }
        } finally {
            root.deleteRecursively()
        }
    }

    private val runtime = """
        package io.github.composefluent.winrt.runtime
        annotation class WindowsRuntimeType(val signature: String)
        @WindowsRuntimeType("rc(Test)") class Item
        class WinRTMapResultWitness
        fun acquireWinRTMapResultWitness() = WinRTMapResultWitness()
        fun releaseWinRTMapResultWitness(w: WinRTMapResultWitness) {}
        class ComPtr
        class WinRTReferenceValueAdapter<T>
        typealias Values = WinRTReferenceValueAdapter<*>?
        typealias Type = kotlin.reflect.KClass<*>?
        fun selectWinRTMapValues(m: Any?): Values = null
        fun selectWinRTMapOwner(m: Any?, v: Values): ComPtr? = null
        fun selectPreviousMapType(v: Values): Type = null
        fun oldCheck() = false
        fun <K,V> readWinRTMapWithPrevious(m: Map<K,V>, k: K, p: V?, w: WinRTMapResultWitness): V? = p
        inline fun <K,V> readSelectedMapWithPrevious(m: Map<K,V>, k: K, p: V?, w: WinRTMapResultWitness,
            v: Values, o: ComPtr?, t: Type): V? = p
        inline fun <K,V> readTypedWinRTMap(m: Map<K,V>, k: K, v: Values, o: ComPtr?, t: Type): V? = m[k]
        inline fun <K,V> hasNonNullTypedWinRTMapValue(m: Map<K,V>, k: K, v: Values, o: ComPtr?) = oldCheck()
    """
    private val literals = """
        class RawAddress
        fun cachedLiteralHString(o: ComPtr?, s: String) = RawAddress()
        fun literalCheck(h: RawAddress) = true
        fun <V> literalRead(h: RawAddress): V? = null
        fun appendLiteralHString(l: MutableList<String>, s: String) = true
        inline fun <K,V> hasLiteralWinRTMapValue(m: Map<K,V>, k: K, v: Values, o: ComPtr?, h: RawAddress) = literalCheck(h)
        inline fun <K,V> readLiteralWinRTMap(m: Map<K,V>, k: K, v: Values, o: ComPtr?, t: Type, h: RawAddress): V? = literalRead(h)
        inline fun <K,V> readLiteralMapWithPrevious(m: Map<K,V>, k: K, p: V?, w: WinRTMapResultWitness,
            v: Values, o: ComPtr?, t: Type, h: RawAddress): V? = literalRead(h)
    """
    private val client = """
        fun hits(input: Map<String, Item>): Int {
            val m = input
            var n = 0
            repeat(100) { if (m["a"] != null) n++ }
            return n
        }
        fun parameter(m: Map<String, Item>): Int {
            var n = 0
            repeat(100) { if (m["a"] != null) n++ }
            return n
        }
        fun retain(input: Map<String, Item>): Item? {
            val m = input
            var result: Item? = null
            repeat(1000) { result = m["a"] }
            return result
        }
        fun direct(m: Map<String, Item>) = m["a"] != null
        fun plain(m: Map<String, Item>) = m["a"]
        fun dynamic(m: Map<String, Item>, key: String) = m[key]
        fun empty(m: Map<String, Item>) = m[""]
        fun append(list: MutableList<String>) = list.add("How")
    """
}
