package io.github.composefluent.winrt.compiler

import io.github.composefluent.winrt.compiler.platform.WindowsVersion
import io.github.composefluent.winrt.metadata.WinRTMetadataModel
import io.github.composefluent.winrt.runtime.WinRTSupportedOSPlatform
import io.github.composefluent.winrt.runtime.XamlFramework
import org.jetbrains.kotlin.cli.common.ExitCode
import org.jetbrains.kotlin.cli.jvm.K2JVMCompiler
import org.jetbrains.kotlin.config.KotlinCompilerVersion
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.PrintStream
import java.util.concurrent.TimeUnit
import java.util.zip.ZipFile

class WindowsPlatformCheckerTest {
    @get:Rule val temp = TemporaryFolder()
    private val plugin = System.getProperty("winrt.test.fullPluginJar")
    private val option = "plugin:io.github.composefluent.winrt.compiler:"
    private val minimum = "minWindowsVersion=windows10.0.19041.0"
    private val diagnostic = "WINRT_API_REQUIRES_HIGHER_WINDOWS_VERSION"

    private fun location(type: Class<*>) = File(type.protectionDomain.codeSource.location.toURI()).absolutePath

    private fun compile(
        source: String,
        options: List<String> = listOf(minimum),
        library: File? = null,
        output: File = temp.newFolder(),
        expected: ExitCode = ExitCode.OK,
        sourceRoot: File = temp.root,
    ): String {
        val input = File(sourceRoot, "Use.kt").apply { writeText(source.trimIndent()) }
        val classpath = listOfNotNull(location(Unit::class.java), location(WinRTSupportedOSPlatform::class.java),
            location(XamlFramework::class.java), library?.absolutePath).joinToString(File.pathSeparator)
        val args = listOf("-no-stdlib", "-no-reflect", "-jvm-target", "25", "-classpath", classpath,
            "-d", output.absolutePath, "-Xplugin=$plugin", "-Xrender-internal-diagnostic-names", input.absolutePath) +
            options.flatMap { listOf("-P", option + it) }
        val bytes = ByteArrayOutputStream()
        val result = PrintStream(bytes).use { K2JVMCompiler().exec(it, *args.toTypedArray()) }
        val text = bytes.toString(Charsets.UTF_8)
        assertEquals(text, expected, result)
        return text
    }

    @Test fun direct_mta_activation_checks_the_resolved_scope_and_nearest_lambda() {
        val output = compile("""
            package io.github.composefluent.winrt.runtime
            class RuntimeScope {
                companion object { fun initializeMultiThreaded(block: () -> Unit) = block() }
            }
            object Other { fun initializeMultiThreaded(block: () -> Unit) = block() }
            @WinRTThreading("STA") class View
            fun run() {
                RuntimeScope.initializeMultiThreaded {
                    View()
                    Other.initializeMultiThreaded { View() }
                }
                Other.initializeMultiThreaded { View() }
            }
        """, emptyList())
        assertEquals(output, 1, output.lines().count { "[WINRT_STA_ACTIVATION]" in it })
    }

    @Test fun binary_winmd_semantics_are_checked_without_requiring_a_minimum() {
        val library = temp.newFolder()
        compile("""
            package sample
            import io.github.composefluent.winrt.runtime.*
            @WinRTThreading("STA") class Window
            @WinRTThreading("Both") class Agile
            @WinRTContractVersion("Windows.Foundation.DesktopApiContract", 65536L) class Desktop
            @WinRTContractVersion("Windows.Foundation.DesktopApiContract", 65536L)
            @WinRTDualApiPartition class Dual
            @WinRTContractVersion("Windows.Foundation.UniversalApiContract", 983040L)
            @WinRTContractVersion("Windows.Foundation.FoundationContract", 65536L)
            @WinRTSupportedOSPlatform("Windows10.0.10240.0")
            class Migrated {
                @WinRTRange(-1, 4) var level = 0
                @WinRTFeature("Preview", "DisabledByDefault") fun preview() {}
                fun set(@WinRTRange(1, 5) count: Int) {}
            }
            @WinRTFeature("Retired", "AlwaysDisabled") class Retired
        """, output = library)
        val use = """
            import sample.*
            import io.github.composefluent.winrt.runtime.RuntimeScope
            const val LIMIT = 5
            fun run(dynamic: Int) {
                val item = Migrated()
                item.set(count = LIMIT + 1)
                item.set(1)
                item.set(dynamic)
                item.level = LIMIT
                item.level = -1
                item.preview()
                Retired()
                Desktop()
                Dual()
                Window()
                RuntimeScope.multiThreaded { Window() }
                RuntimeScope.initializeMultithreaded().use {
                    Window()
                    Agile()
                    listOf(1).forEach { Window() }
                }
            }
        """
        val output = compile(use, listOf("applicationModel=UWP"), library)
        fun count(id: String) = output.lines().count { "[$id]" in it }
        assertEquals(output, 2, count("WINRT_OUT_OF_RANGE"))
        assertEquals(output, 2, count("WINRT_DISABLED_FEATURE"))
        assertTrue(output, "Preview is DisabledByDefault" in output)
        assertTrue(output, "Retired is AlwaysDisabled" in output)
        assertEquals(output, 2, count("WINRT_STA_ACTIVATION"))
        assertEquals(output, 1, count("WINRT_DESKTOP_ONLY"))
        val desktop = compile(use, library = library)
        assertWarnings(desktop)
        assertFalse(desktop, "WINRT_DESKTOP_ONLY" in desktop)
    }

    @Test fun variantAndApartmentWarningsFromBinaryContracts() {
        val library = temp.newFolder()
        compile("""
            package kotlinx.coroutines
            import io.github.composefluent.winrt.runtime.*
            object Dispatchers { val IO = 1; val Default = 2; val Main = 3 }
            fun withContext(context: Int, block: () -> Unit) = block()
            fun launch(context: Int, block: () -> Unit) = block()
            @WinRTMarshalingBehavior("None") class Bound
            @WinRTMarshalingBehavior("Standard") class Standard
            @WinRTVariant var value: Any? = null
            fun put(@WinRTVariant item: Any?) {}
            @WinRTMetadataType("Demo.IView", WinRTMetadataType.Kind.Interface) interface View
        """, output = library)
        val output = compile("""
            import kotlinx.coroutines.*
            import kotlin.concurrent.thread
            class Plain
            class Projected : View
            fun run(arg: Bound, unknown: Any, standard: Standard) {
                val captured = Bound()
                Thread {
                    captured.toString()
                    val local = Bound()
                    local.toString()
                    standard.toString()
                }
                thread { arg.toString() }
                launch(Dispatchers.Default) { captured.toString() }
                withContext(Dispatchers.IO) { captured.toString() }
                withContext(Dispatchers.Main) { captured.toString() }
                listOf(1).forEach { captured.toString() }
                put(Plain())
                value = Plain()
                put(unknown)
                put(Projected())
                put(null)
                value = "hello"
                put(1u)
                put(arrayOf("ok"))
            }
        """, library = library)
        assertEquals(output, 2, output.lines().count { "[WINRT_UNSUPPORTED_VARIANT_VALUE]" in it })
        assertEquals(output, 4, output.lines().count { "[WINRT_NON_MARSHALABLE_THREAD_CROSSING]" in it })
    }

    private fun assertWarnings(text: String, vararg expected: String) {
        val warnings = text.lineSequence().filter { "[$diagnostic]" in it }.toList()
        assertEquals(text, expected.size, warnings.size)
        warnings.zip(expected.toList()).forEach { (line, message) ->
            assertTrue(text, "WinRT API $message" in line)
            assertTrue(text, "minimum configured Windows version is 10.0.19041.0" in line)
            assertTrue(text, "Guard with ApiInformation" in line)
        }
    }

    @Test fun projection_casts_from_binary_metadata_are_checked_independently_of_the_windows_minimum() {
        val library = temp.newFolder()
        compile("""
            package sample
            import io.github.composefluent.winrt.runtime.*
            @WinRTMetadataType("Sample.Element", WinRTMetadataType.Kind.RuntimeClass) open class Element
            @WinRTMetadataType("Sample.Button", WinRTMetadataType.Kind.RuntimeClass) class Button : Element()
            @WinRTMetadataType("Sample.IView", WinRTMetadataType.Kind.Interface) interface IView
            @WinRTMetadataType("Sample.Point", WinRTMetadataType.Kind.Struct) class Point
            @WinRTMetadataType("Sample.Mode", WinRTMetadataType.Kind.Enum) enum class Mode { A }
            @WinRTMetadataType("Sample.Callback", WinRTMetadataType.Kind.Delegate) fun interface Callback { fun run() }
        """, output = library)
        val use = """
            import sample.*
            typealias View = IView
            fun cast(x: Any) = x as Button
            fun safe(x: Any?) = x as? View
            fun check(x: Any) = x is Button
            fun negate(x: Any) = x !is IView
            fun up(x: Button) = x as Element
            fun nullableUp(x: Button?) = x is Element
            fun root(x: Button) = x as Any
            fun plain(x: Any) = x is String || x is Int || x is Point || x is Mode || x is Callback
            @Suppress("WINRT_UNSAFE_PROJECTION_CAST") fun suppressed(x: Any) = x as Button
        """.trimIndent()
        val diagnostic = "[WINRT_UNSAFE_PROJECTION_CAST]"
        val text = compile(use, emptyList(), library)
        val warnings = text.lines().filter { diagnostic in it }
        assertEquals(text, 4, warnings.size)
        listOf("as", "as?", "is", "!is").forEachIndexed { index, op ->
            assertTrue(text, "using '$op'" in warnings[index])
        }
        assertFalse(compile(use, listOf(minimum, "isolatedProjection=true"), library).contains(diagnostic))
        assertFalse(compile("@file:Suppress(\"KOTLIN_WINRT_GENERATED\")\n$use", library = library).contains(diagnostic))
        val generated = temp.newFolder("build", "generated", "kotlin-winrt", "xaml")
        assertFalse(compile(use, library = library, sourceRoot = generated).contains(diagnostic))
    }

    @Test fun versions_are_numeric_and_invalid_options_are_rejected() {
        assertEquals("10.0.19041.0", WindowsVersion.parse("Windows10.00.19041.0").toString())
        assertTrue(WindowsVersion.parse("10.0.9000.9")!! < WindowsVersion.parse("10.0.10000.0")!!)
        for (s in listOf("", "windows", "10.0.0", "10.0.-1.0", "10.0.1.0.0", "linux10.0.0.0", "10..0.0", "10.0.999999999999.0")) {
            assertNull(s, WindowsVersion.parse(s))
        }
        val error = compile("fun main() {}", listOf("minWindowsVersion=bad"), expected = ExitCode.COMPILATION_ERROR)
        assertTrue(error, "Invalid minWindowsVersion 'bad'" in error)
    }

    @Test fun binary_api_class_member_constructor_accessors_and_enum_have_one_warning_per_use() {
        val library = temp.newFolder()
        compile("""
            package api
            import io.github.composefluent.winrt.runtime.*
            @WinRTMetadataType("Windows.Example.Widget", WinRTMetadataType.Kind.RuntimeClass)
            @WinRTSupportedOSPlatform("Windows10.0.22000.0")
            class Widget @WinRTSupportedOSPlatform("windows10.0.22621.0") constructor() {
                fun inherited() {}
                @WinRTSupportedOSPlatform("windows10.0.26100.0") fun latest() {}
                @WinRTSupportedOSPlatform("10.0.18362.0") val old = 1
                companion object {
                    fun create() {}
                    @WinRTSupportedOSPlatform("10.0.26100.1") fun newer() {}
                }
            }
            enum class Mode { @WinRTSupportedOSPlatform("windows10.0.22000.0") Special }
            class Settings {
                @get:WinRTSupportedOSPlatform("10.0.22000.0")
                @set:WinRTSupportedOSPlatform("10.0.26100.0")
                var option = 0
                @WinRTSupportedOSPlatform("10.0.19041.0") fun current() {}
                @WinRTSupportedOSPlatform("10.0.18362.0") fun earlier() {}
            }
        """, options = emptyList(), output = library)
        val text = compile("""
            import api.*
            fun use(settings: Settings, other: Widget) {
                val item = Widget()
                item.inherited()
                item.latest()
                item.old
                Widget.create()
                Widget.newer()
                val reference = other::latest
                Mode.Special
                settings.option
                settings.option = 1
                settings.current()
                settings.earlier()
            }
        """, library = library)
        assertWarnings(text,
            "'Windows.Example.Widget' requires Windows 10.0.22000.0",
            "'Windows.Example.Widget' requires Windows 10.0.22621.0",
            "'Windows.Example.Widget.inherited' requires Windows 10.0.22000.0",
            "'Windows.Example.Widget.latest' requires Windows 10.0.26100.0",
            "'Windows.Example.Widget.old' requires Windows 10.0.22000.0",
            "'Windows.Example.Widget.create' requires Windows 10.0.22000.0",
            "'Windows.Example.Widget.newer' requires Windows 10.0.26100.1",
            "'Windows.Example.Widget.latest' requires Windows 10.0.26100.0",
            "'api.Mode.Special' requires Windows 10.0.22000.0",
            "'api.Settings.option' requires Windows 10.0.22000.0",
            "'api.Settings.option' requires Windows 10.0.26100.0",
        )
    }

    @Test fun explicit_types_and_qualified_references_use_the_written_source_once() {
        val text = compile("""
            import io.github.composefluent.winrt.runtime.*
            @WinRTSupportedOSPlatform("Windows10.0.22000.0")
            interface Modern { fun operation() }
            abstract class Derived : Modern
            fun use(input: Any) {
                val local: Modern? = null
                val check = input is Modern
                val type = Modern::class
                val unbound = Modern::operation
            }
        """)
        assertWarnings(text,
            "'Modern' requires Windows 10.0.22000.0",
            "'Modern' requires Windows 10.0.22000.0",
            "'Modern' requires Windows 10.0.22000.0",
            "'Modern' requires Windows 10.0.22000.0",
            "'Modern.operation' requires Windows 10.0.22000.0",
        )
    }

    private val api = """
        import io.github.composefluent.winrt.runtime.*
        @WinRTSupportedOSPlatform("windows10.0.22000.0") fun recent() = 1
    """.trimIndent()

    @Test fun propagation_and_suppression_apply_at_the_declaration_and_file() {
        val use = """
            $api
            @WinRTSupportedOSPlatform("10.0.22000.0") fun enough() = recent()
            @WinRTSupportedOSPlatform("10.0.26100.0") class Enclosing { fun ok() = recent() }
            @WinRTSupportedOSPlatform("10.0.22621.0") val prop = recent()
            @get:WinRTSupportedOSPlatform("10.0.22000.0") val read get() = recent()
            class EnclosingCtor @WinRTSupportedOSPlatform("10.0.22000.0") constructor() {
                @WinRTSupportedOSPlatform("10.0.22621.0") constructor(i: Int) : this() { recent() }
            }
            @Suppress("$diagnostic") fun suppressed() = recent()
            @WinRTSupportedOSPlatform("10.0.20348.0") fun insufficient() = recent()
        """
        assertWarnings(compile(use), "'recent' requires Windows 10.0.22000.0")
        assertWarnings(compile("@file:WinRTSupportedOSPlatform(\"10.0.22000.0\")\n$use"))
        assertWarnings(compile("@file:Suppress(\"KOTLIN_WINRT_GENERATED\")\n$use"))
    }

    @Test fun disabled_and_isolated_compilations_are_quiet_and_checking_preserves_bytecode() {
        val use = "$api\nfun usage() = recent()"
        val plain = temp.newFolder()
        val checked = temp.newFolder()
        assertWarnings(compile(use, emptyList(), output = plain))
        assertWarnings(compile(use, listOf(minimum, "isolatedProjection=true")))
        assertWarnings(compile(use, output = checked), "'recent' requires Windows 10.0.22000.0")
        assertArrayEquals(plain.resolve("UseKt.class").readBytes(), checked.resolve("UseKt.class").readBytes())
    }

    @Test fun projected_api_information_and_outer_class_contract_are_recognized() {
        val text = compile("""
            package io.github.composefluent.winrt.windows.foundation.metadata
            import io.github.composefluent.winrt.runtime.*
            object ApiInformation {
                fun isApiContractPresent(contract: String, major: Int) = true
                fun isTypePresent(type: String) = true
            }
            @WinRTSupportedOSPlatform("Windows10.0.22000.0")
            @WinRTMetadataType("Windows.Sample.Action", WinRTMetadataType.Kind.RuntimeClass)
            @WinRTContractVersion("Sample.Contract", 131072L)
            class Action { companion object { fun launch() {} } }
            fun run() {
                if (ApiInformation.isApiContractPresent("Sample.Contract", 2)) Action.launch()
                if (ApiInformation.isTypePresent("Windows.Sample.Action")) Action()
                if (ApiInformation.isApiContractPresent("Sample.Contract", 1)) Action.launch()
            }
        """)
        assertWarnings(text, "'Windows.Sample.Action.launch' requires Windows 10.0.22000.0")
    }

    @Test fun matching_probes_only_protect_control_flow_where_they_hold() {
        val source = """
            @file:OptIn(io.github.composefluent.winrt.runtime.InternalWinRTApi::class)
            package test
            import io.github.composefluent.winrt.runtime.*
            @WinRTMetadataType("Windows.Foundation.Metadata.ApiInformation", WinRTMetadataType.Kind.RuntimeClass)
            class Info {
                companion object {
                    fun isTypePresent(type: String) = true
                    fun isMethodPresent(type: String, name: String, count: UInt = 0u) = true
                    fun isPropertyPresent(type: String, name: String) = true
                    fun isReadOnlyPropertyPresent(type: String, name: String) = true
                    fun isWriteablePropertyPresent(type: String, name: String) = true
                    fun isEventPresent(type: String, name: String) = true
                    fun isEnumNamedValuePresent(type: String, name: String) = true
                    fun isApiContractPresent(contract: String, major: UShort, minor: UShort = 0u) = true
                }
            }
            object Imposter { fun isTypePresent(type: String) = true }
            const val TYPE = "Windows.Sample.Feature"
            @WinRTMetadataType(TYPE, WinRTMetadataType.Kind.RuntimeClass)
            object Feature {
                @WinRTSupportedOSPlatform("Windows10.0.22621.0")
                @WinRTContractVersion("Sample.FeatureContract", 196610L)
                fun start(value: Int) = true
                @WinRTSupportedOSPlatform("Windows10.0.22621.0") var enabled = true
                @WinRTSupportedOSPlatform("Windows10.0.22621.0") fun addChanged() {}
            }
            enum class Mode { @WinRTSupportedOSPlatform("Windows10.0.22000.0") New }
            @WinRTMetadataType("Windows.Sample.State", WinRTMetadataType.Kind.Enum)
            @JvmInline value class State(val abiValue: Int) {
                companion object {
                    @WinRTSupportedOSPlatform("Windows10.0.22000.0")
                    @get:WinRTEnumConstant(1L) val On get() = State(1)
                }
            }
            fun run(flag: Boolean) {
                if (Info.isTypePresent(TYPE)) Feature.start(1)
                if (Info.isTypePresent(TYPE) && Feature.start(1)) Unit
                if (flag && Info.isMethodPresent(TYPE, "Start")) { Feature.start(1) }
                if (Info.isMethodPresent(TYPE, "Start", 1u)) Feature.start(1)
                if (Info.isPropertyPresent(name = "Enabled", type = TYPE)) Feature.enabled
                if (Info.isReadOnlyPropertyPresent(TYPE, "Enabled")) Feature.enabled
                if (Info.isWriteablePropertyPresent(TYPE, "Enabled")) Feature.enabled = true
                if (Info.isEventPresent(TYPE, "Changed")) Feature.addChanged()
                if (Info.isEnumNamedValuePresent("Windows.Sample.State", "On")) State.On
                if (Info.isEnumNamedValuePresent("Windows.Sample.State", "Off")) State.On // warn
                when {
                    Info.isEnumNamedValuePresent("test.Mode", "New") -> Mode.New
                    else -> Mode.New // warn
                }
                if (Info.isApiContractPresent("Sample.FeatureContract", 4u)) Feature.start(1)
                if (Info.isApiContractPresent("Sample.FeatureContract", 3u, 2u)) Feature.start(1)
                if (Info.isApiContractPresent("Windows.Foundation.UniversalApiContract", 15u)) Feature.enabled
                if (Info.isApiContractPresent("Windows.Foundation.UniversalApiContract", 14u)) Feature.enabled // warn
                if (Info.isApiContractPresent("Sample.FeatureContract", 3u, 1u)) Feature.start(1) // warn
                if (Info.isApiContractPresent("Other", 5u)) Feature.start(1) // warn
                if (Info.isMethodPresent(TYPE, "Start", 2u)) Feature.start(1) // warn
                if (Info.isMethodPresent(TYPE, "Stop")) Feature.start(1) // warn
                if (Info.isPropertyPresent(TYPE, "Start")) Feature.start(1) // warn
                if (Info.isEventPresent(TYPE, "Other")) Feature.addChanged() // warn
                if (Info.isEnumNamedValuePresent("test.Mode", "Old")) Mode.New // warn
                if (Info.isTypePresent("Other")) Feature.start(1) // warn
                if (Imposter.isTypePresent(TYPE)) Feature.start(1) // warn
                if (flag || Info.isTypePresent(TYPE)) Feature.start(1) // warn
                if (!Info.isTypePresent(TYPE)) Feature.start(1) // warn
                if (Info.isTypePresent(TYPE)) Unit else Feature.start(1) // warn
                Feature.start(1) // warn
                if (!Info.isTypePresent(TYPE) || flag) return
                Feature.start(1)
            }
            fun early() {
                if (!Info.isMethodPresent(TYPE, "Start")) return
                Feature.start(1)
                Feature.enabled // warn
            }
            fun throwing() {
                if (!Info.isTypePresent(TYPE)) throw IllegalStateException()
                Feature.start(1)
            }
            fun incomplete(flag: Boolean) {
                if (!Info.isTypePresent(TYPE) && flag) return
                Feature.start(1) // warn
            }
        """.trimIndent()
        val text = compile(source)
        val expected = source.lines().mapIndexedNotNull { index, line -> if ("// warn" in line) index + 1 else null }
        val actual = text.lines().filter { "[$diagnostic]" in it }.map { it.substringAfter("Use.kt:").substringBefore(':').toInt() }
        assertEquals(text, expected, actual)
    }

    @Test fun mingw_k2_renders_the_diagnostic_and_honors_suppression() {
        val konan = File(System.getenv("KONAN_DATA_DIR") ?: "${System.getProperty("user.home")}/.konan",
            "kotlin-native-prebuilt-windows-x86_64-${KotlinCompilerVersion.VERSION}")
        val compiler = konan.resolve("konan/lib/kotlin-native-compiler-embeddable.jar")
        assumeTrue("Requires an installed Kotlin/Native Windows distribution", compiler.isFile)
        val source = temp.newFile("Native.kt").apply { writeText("""
            package io.github.composefluent.winrt.runtime
            @Retention(AnnotationRetention.BINARY) annotation class WinRTSupportedOSPlatform(val value: String)
            @WinRTSupportedOSPlatform("Windows10.0.22621.0") class NewApi
            fun unguarded() { NewApi() }
            @Suppress("$diagnostic") fun suppressed() { NewApi() }
        """.trimIndent()) }
        val plugins = listOf(plugin, location(WinRTMetadataModel::class.java), location(XamlFramework::class.java)) +
            System.getProperty("winrt.test.callsitePluginClasspath").split(File.pathSeparator)
        fun compileNative(check: Boolean): File {
            val directory = temp.newFolder()
            val log = directory.resolve("native.log")
            val klib = directory.resolve("sample.klib")
            val options = if (check) listOf("-P", option + minimum) else emptyList()
            val process = ProcessBuilder(listOf(File(System.getProperty("java.home"), "bin/java.exe").absolutePath,
                "-Dkonan.home=$konan", "-Xmx1g", "-XX:TieredStopAtLevel=1", "-cp", compiler.absolutePath,
                "org.jetbrains.kotlin.cli.utilities.MainKt", "konanc", "-produce", "library", "-target", "mingw_x64",
                "-Xplugin=${plugins.distinct().joinToString(",")}", "-Xrender-internal-diagnostic-names",
                "-o", klib.absolutePath, source.absolutePath) + options)
                .redirectErrorStream(true).redirectOutput(log).start()
            try {
                assertTrue("Kotlin/Native timed out", process.waitFor(120, TimeUnit.SECONDS))
                assertEquals(log.readText(), 0, process.exitValue())
                if (check) assertWarnings(log.readText(), "'io.github.composefluent.winrt.runtime.NewApi' requires Windows 10.0.22621.0")
                else assertWarnings(log.readText())
            } finally {
                if (process.isAlive) process.destroyForcibly()
            }
            return klib
        }
        // Compare the payload without ZIP entry timestamps.
        fun contents(file: File) = ZipFile(file).use { zip ->
            zip.entries().asSequence().associate { it.name to zip.getInputStream(it).use { stream -> stream.readBytes() } }
        }
        val plain = contents(compileNative(false))
        val checked = contents(compileNative(true))
        assertEquals(plain.keys, checked.keys)
        plain.forEach { (path, bytes) -> assertArrayEquals(path, bytes, checked.getValue(path)) }
    }
}
