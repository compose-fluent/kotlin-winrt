package io.github.composefluent.winrt.compiler

import io.github.composefluent.winrt.runtime.Guid
import io.github.composefluent.winrt.runtime.WinRTEvent
import org.jetbrains.kotlin.cli.common.ExitCode
import org.jetbrains.kotlin.cli.jvm.K2JVMCompiler
import org.jetbrains.org.objectweb.asm.ClassReader
import org.jetbrains.org.objectweb.asm.Opcodes
import org.jetbrains.org.objectweb.asm.tree.ClassNode
import org.jetbrains.org.objectweb.asm.tree.MethodInsnNode
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.PrintStream
import java.net.URLClassLoader
import java.nio.file.Files

class AuthoredEventInitializationLoweringTest {
    @Test
    fun empty_authored_events_defer_only_proven_pure_initializers() {
        // C++/WinRT base.h event starts empty. CsWinRT token-table compatibility
        // still requires duplicate registrations and stable per-owner identity.
        val root = Files.createTempDirectory("winrt-authored-event-init").toFile()
        try {
            val source = File(root, "Events.kt").apply { writeText("""
                package events
                import io.github.composefluent.winrt.runtime.*
                @WinRTProjectedInterface interface Events { val event: WinRTEvent<String> }
                private class Empty : Events {
                    private val table = EventRegistrationTokenTable.create<String>()
                    override val event = WinRTEvent<String>(table::addEventHandler, { table.removeEventHandler(it) })
                    fun addDirect(value: String) = event.add(value)
                    fun removeDirect(token: windows.foundation.EventRegistrationToken) = event.remove(token)
                    fun roundTrip() = event.remove(event.add("temporary"))
                    fun values(): String { var text = ""; table.forEachHandler { text += it }; return text }
                    fun effectfulEmpty() = table.forEachHandler(action())
                }
                private class Mutable : Events {
                    private var table = EventRegistrationTokenTable.create<String>()
                    override val event = WinRTEvent<String>(table::addEventHandler, { table.removeEventHandler(it) })
                }
                private class Different : Events {
                    private val first = EventRegistrationTokenTable.create<String>()
                    private val second = EventRegistrationTokenTable.create<String>()
                    override val event = WinRTEvent<String>(first::addEventHandler, { second.removeEventHandler(it) })
                }
                private class Effect : Events {
                    private val table = EventRegistrationTokenTable.create<String>()
                    init { effects++ }
                    override val event = WinRTEvent<String>(table::addEventHandler, { table.removeEventHandler(it) })
                }
                private class CallbackEffect : Events {
                    private val table = EventRegistrationTokenTable.create<String>()
                    override val event = WinRTEvent<String>(table::addEventHandler, { effects++; table.removeEventHandler(it) })
                }
                private class Getter : Events {
                    private val storage = EventRegistrationTokenTable.create<String>()
                    private val table get() = storage
                    override val event = WinRTEvent<String>(table::addEventHandler, { table.removeEventHandler(it) })
                }
                private class Custom : Events {
                    private val table = EventRegistrationTokenTable.create<String>()
                    override val event = WinRTEvent<String>(table::addEventHandler, { table.removeEventHandler(it) }, {})
                }
                private class Parameter(unused: Int) : Events {
                    private val table = EventRegistrationTokenTable.create<String>()
                    override val event = WinRTEvent<String>(table::addEventHandler, { table.removeEventHandler(it) })
                }
                private class Ordinary {
                    private val table = EventRegistrationTokenTable.create<String>()
                    val event = WinRTEvent<String>(table::addEventHandler, { table.removeEventHandler(it) })
                }
                private fun action(): (String) -> Unit { effects++; return {} }
                var effects = 0
                fun exercise(): Boolean {
                    val untouched = Empty()
                    val tableField = untouched.javaClass.getDeclaredField("table").apply { isAccessible = true }
                    check(tableField.get(untouched) == null)
                    check(untouched.values().isEmpty())
                    check(tableField.get(untouched) == null)
                    val direct = Empty()
                    val facade = direct.javaClass.getDeclaredField("event").apply { isAccessible = true }
                    direct.removeDirect(windows.foundation.EventRegistrationToken())
                    check(tableField.get(direct) == null && facade.get(direct) == null)
                    direct.roundTrip()
                    check(direct.values().isEmpty())
                    val token = direct.addDirect("a")
                    direct.addDirect("b")
                    check(facade.get(direct) == null && direct.values() == "ab")
                    direct.event -= "b"
                    direct.event.remove(token)
                    check(direct.values().isEmpty())
                    untouched.effectfulEmpty(); check(effects == 1); effects = 0
                    val owner = Empty()
                    check(owner.values().isEmpty())
                    val event = owner.event
                    check(owner.event === event && Empty().event !== event)
                    val first = event.add("a")
                    val second = event.add("a")
                    check(first != second && owner.values() == "aa")
                    event.remove(first)
                    check(owner.values() == "a")
                    check(event.remove("a"))
                    check(owner.values().isEmpty())
                    val concurrent = Empty()
                    val barrier = java.util.concurrent.CountDownLatch(1)
                    val events = arrayOfNulls<Any>(8)
                    val threads = List(8) { index -> Thread {
                        barrier.await()
                        val published = concurrent.event
                        events[index] = published
                        published.add(index.toString())
                    } }
                    threads.forEach { it.start() }; barrier.countDown(); threads.forEach { it.join() }
                    check(events.all { it === concurrent.event })
                    check(concurrent.values().toList().sorted().joinToString("") == "01234567")
                    Effect(); check(effects == 1)
                    return true
                }
            """.trimIndent()) }
            val output = File(root, "classes")
            val classpath = listOf(Guid::class.java, WinRTEvent::class.java, Unit::class.java).map {
                File(it.protectionDomain.codeSource.location.toURI()).absolutePath
            }.distinct().joinToString(File.pathSeparator)
            val plugins = System.getProperty("winrt.test.callsitePluginClasspath").split(File.pathSeparator)
            val messages = ByteArrayOutputStream()
            val exit = PrintStream(messages).use {
                K2JVMCompiler().exec(it, "-no-stdlib", "-no-reflect", "-jvm-target", "25",
                    "-classpath", classpath,
                    "-Xplugin=${plugins.joinToString(",")}",
                    "-d", output.absolutePath, source.absolutePath)
            }
            assertEquals(messages.toString(), ExitCode.OK, exit)
            for (name in listOf("Empty", "Mutable", "Different", "Effect", "CallbackEffect", "Getter", "Custom", "Parameter", "Ordinary")) {
                val node = ClassNode().apply {
                    ClassReader(File(output, "events/$name.class").readBytes()).accept(this, 0)
                }
                val calls = node.methods.single { it.name == "<init>" }.instructions.toArray().filterIsInstance<MethodInsnNode>()
                assertEquals(name, if (name == "Empty") 0 else 1,
                    calls.count { it.owner.endsWith("/WinRTEvent") && it.name == "<init>" })
                if (name == "Empty") {
                    assertTrue(calls.none { it.owner.contains("EventRegistrationTokenTable") && it.name == "create" })
                    assertTrue(node.methods.single { it.name == "values" }.instructions.toArray()
                        .filterIsInstance<MethodInsnNode>().none { it.name == "getTable" })
                    for ((method, target) in listOf("addDirect" to "addEventHandler", "removeDirect" to "removeEventHandler")) {
                        val invoked = node.methods.single { it.name == method }.instructions.toArray()
                            .filterIsInstance<MethodInsnNode>()
                        assertTrue(invoked.any { it.name == target })
                        assertFalse(invoked.any { it.name == "getEvent" || method == "removeDirect" && it.name == "getTable" })
                    }
                    assertTrue(node.fields.filter { it.name == "table" || it.name == "event" }
                        .all { it.access and Opcodes.ACC_VOLATILE != 0 })
                }
            }
            URLClassLoader(arrayOf(output.toURI().toURL()), javaClass.classLoader).use {
                assertEquals(true, it.loadClass("events.EventsKt").getMethod("exercise").invoke(null))
            }
        } finally {
            root.deleteRecursively()
        }
    }
}
