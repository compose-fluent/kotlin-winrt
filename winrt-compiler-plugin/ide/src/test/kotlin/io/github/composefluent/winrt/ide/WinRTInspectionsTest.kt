package io.github.composefluent.winrt.ide

import com.intellij.ide.plugins.PluginManagerCore
import com.intellij.openapi.extensions.PluginId
import com.intellij.testFramework.PsiTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import io.github.composefluent.winrt.ide.analysis.WinRTModernizationInspection
import io.github.composefluent.winrt.ide.analysis.WinRTUnclosedResourceInspection
import org.jetbrains.kotlin.analysis.api.permissions.KaAllowAnalysisOnEdt
import org.jetbrains.kotlin.analysis.api.permissions.allowAnalysisOnEdt

@OptIn(KaAllowAnalysisOnEdt::class)
class WinRTInspectionsTest : BasePlatformTestCase() {
    override fun setUp() {
        super.setUp()
        val kotlin = checkNotNull(PluginManagerCore.getPlugin(PluginId.getId("org.jetbrains.kotlin")))
        PsiTestUtil.addLibrary(testRootDisposable, module, "Kotlin stdlib",
            kotlin.pluginPath.resolve("kotlinc/lib").toString(), "kotlin-stdlib.jar")
        myFixture.enableInspections(WinRTModernizationInspection(), WinRTUnclosedResourceInspection())
        myFixture.addFileToProject("Runtime.kt", """
            package io.github.composefluent.winrt.runtime
            annotation class WinRTGCPressure(val amount: String)
            @WinRTGCPressure("High") class Surface : AutoCloseable { override fun close() {} }
            @WinRTGCPressure("Medium") class Buffer : windows.foundation.IClosable { override fun close() {} }
            @WinRTGCPressure("Low") class Small : AutoCloseable { override fun close() {} }
            class RuntimeScope : AutoCloseable {
                override fun close() {}
                companion object { fun initializeMultithreaded() = RuntimeScope() }
            }
            class WinRTEvent<T> { fun add(handler: T?) {} }
            fun <T> WinRTEvent<T>.subscribe(handler: T): AutoCloseable = RuntimeScope()
            interface WinRTUInt32EnumValue
        """.trimIndent())
        myFixture.addFileToProject("Stream.kt", """
            package windows.storage.streams
            fun ByteArray.toRandomAccessStream(): AutoCloseable = io.github.composefluent.winrt.runtime.RuntimeScope()
        """.trimIndent())
        myFixture.addFileToProject("Xaml.kt", """
            package microsoft.ui.xaml
            fun interface RoutedEventHandler { fun invoke(sender: Any?, args: Any) }
            class PropertyMetadata(val value: Any)
            open class FrameworkElement
            class DependencyProperty {
                companion object Metadata {
                    fun register(name: String, type: Any, owner: Any, metadata: Any?) = DependencyProperty()
                    fun registerAttached(name: String, type: Any, owner: Any, metadata: Any?) = DependencyProperty()
                }
            }
            inline fun <reified O, reified T> DependencyProperty.Metadata.register(name: String, defaultValue: T? = null) = DependencyProperty()
            inline fun <reified O, reified T> DependencyProperty.Metadata.registerAttached(name: String) = DependencyProperty()
        """.trimIndent())
        myFixture.addFileToProject("Grid.kt", """
            package microsoft.ui.xaml.controls
            import microsoft.ui.xaml.FrameworkElement
            class Grid {
                companion object Metadata {
                    fun setColumn(el: FrameworkElement, v: Int) {}
                    fun getColumn(el: FrameworkElement) = 0
                }
            }
            var FrameworkElement.gridColumn: Int
                get() = 0
                set(v) {}
        """.trimIndent())
    }

    private fun source(code: String) {
        myFixture.configureByText("Use.kt", """
            import io.github.composefluent.winrt.runtime.*
            import microsoft.ui.xaml.*
            import microsoft.ui.xaml.controls.Grid
            import windows.storage.streams.toRandomAccessStream
            $code
        """.trimIndent())
    }

    private fun fix(label: String, expected: String) {
        val action = allowAnalysisOnEdt { myFixture.findSingleIntention(label) }
        myFixture.launchAction(action)
        assertTrue(myFixture.file.text, expected in myFixture.file.text)
    }

    fun testDiscardedPressureResources() {
        // This light project has the Kotlin stdlib but no JDK behind its AutoCloseable typealias.
        myFixture.addFileToProject("java/lang/AutoCloseable.java",
            "package java.lang; public interface AutoCloseable { void close(); }")
        myFixture.addFileToProject("Closable.kt",
            "package windows.foundation\ninterface IClosable : java.lang.AutoCloseable")
        source("""
            fun run() {
                Surface()
                Buffer()
                Small()
                Surface().use { }
                val held = Buffer()
                held.close()
            }
        """)
        val messages = allowAnalysisOnEdt { myFixture.doHighlighting() }.mapNotNull { it.description }
        val warnings = messages.filter { "unmanaged memory/GPU pressure" in it }
        assertEquals(messages.toString(), 2, warnings.size)
        assertTrue(warnings.all { ".use { }" in it })
    }

    fun testDiscardedCallsAndUsedResults() {
        source("""
            fun run(bytes: ByteArray, event: WinRTEvent<Int>) {
                RuntimeScope.init<caret>ializeMultithreaded()
                bytes.toRandomAccessStream()
                event.subscribe(1)
                val held = event.subscribe(2)
                println(bytes.toRandomAccessStream())
                RuntimeScope.initializeMultithreaded().use { }
            }
            fun returned() = RuntimeScope.initializeMultithreaded()
            fun other() : AutoCloseable { return RuntimeScope.initializeMultithreaded() }
        """)
        val warnings = allowAnalysisOnEdt { myFixture.doHighlighting() }.filter { it.description?.startsWith("Discarded WinRT") == true }
        assertEquals(warnings.toString(), 3, warnings.size)
        fix("Wrap WinRT resource in use", "RuntimeScope.initializeMultithreaded().use {")
    }

    fun testDirectLambda() {
        source("fun run(e: WinRTEvent<RoutedEventHandler>) { e.ad<caret>d(RoutedEventHandler { _, _ -> }) }")
        fix("Use direct WinRT event lambda", "e.add { _, _ -> }")
    }

    fun testNominalSubscribeOverload() {
        myFixture.addFileToProject("EventHandler.kt", """
            package windows.foundation
            fun interface EventHandler<T> { fun invoke(sender: Any?, args: T) }
        """.trimIndent())
        myFixture.addFileToProject("Overload.kt", """
            package io.github.composefluent.winrt.runtime
            import windows.foundation.EventHandler
            fun <T> WinRTEvent<EventHandler<T>>.subscribe(handler: EventHandler<T>): AutoCloseable = RuntimeScope()
        """.trimIndent())
        source("""import windows.foundation.EventHandler
            fun run(e: WinRTEvent<EventHandler<Int>>) = e.sub<caret>scribe(EventHandler { _, _ -> })""")
        fix("Use direct WinRT event lambda", "e.subscribe { _, _ -> }")
    }

    fun testSubscriptionUseFix() {
        source("fun run(e: WinRTEvent<Int>) { e.sub<caret>scribe(1) }")
        fix("Wrap WinRT resource in use", "e.subscribe(1).use {")
    }

    fun testStreamUseFix() {
        source("fun run(data: ByteArray) { data.toRan<caret>domAccessStream() }")
        fix("Wrap WinRT resource in use", "data.toRandomAccessStream().use {")
    }

    fun testReifiedRegistration() {
        source("""class Page : FrameworkElement()
            val dp = DependencyProperty.reg<caret>ister("Name", String::class, Page::class, null)""")
        fix("Use reified DependencyProperty.register", """DependencyProperty.register<Page, String>("Name")""")
    }

    fun testReifiedDefaultValue() {
        source("""class Page : FrameworkElement()
            val dp = DependencyProperty.reg<caret>ister("Name", String::class, Page::class, PropertyMetadata("initial"))""")
        fix("Use reified DependencyProperty.register", """DependencyProperty.register<Page, String>("Name", "initial")""")
    }

    fun testAttachedRegistration() {
        source("""val dp = DependencyProperty.reg<caret>isterAttached("Name", String::class, Any::class, null)""")
        fix("Use reified DependencyProperty.registerAttached", """DependencyProperty.registerAttached<Any, String>("Name")""")
    }

    fun testAttachedSetter() {
        source("fun run(el: FrameworkElement) { Grid.set<caret>Column(el, 2) }")
        fix("Use gridColumn attached property", "el.gridColumn = 2")
        assertTrue("import microsoft.ui.xaml.controls.gridColumn" in myFixture.file.text)
    }

    fun testAttachedGetter() {
        source("fun run(el: FrameworkElement) = Grid.get<caret>Column(el)")
        fix("Use gridColumn attached property", "el.gridColumn")
    }

    fun testFlag() {
        source("""class Flags : WinRTUInt32EnumValue {
            fun hasFlag(flag: Flags) = true
            operator fun contains(flag: Flags) = true
        }
        fun run(a: Flags, b: Flags) = a.has<caret>Flag(b)""")
        fix("Use in for WinRT flags", "b in a")
    }

    fun testUnrelatedLookalikesAndUnavailableOverloads() {
        source("""
            class Other {
                fun initializeMultithreaded() = this
                fun toRandomAccessStream() = this
                fun subscribe(v: Int) = this
                fun hasFlag(v: Other) = true
                operator fun contains(v: Other) = true
                fun setColumn(a: Other, i: Int) {}
                fun add(h: RoutedEventHandler) {}
            }
            fun run(x: Other, e: WinRTEvent<RoutedEventHandler>) {
                x.initializeMultithreaded()
                x.toRandomAccessStream()
                x.subscribe(1)
                x.hasFlag(x)
                x.setColumn(x, 1)
                x.add(RoutedEventHandler { _, _ -> })
                val held = e.subscribe(RoutedEventHandler { _, _ -> })
                DependencyProperty.register("X", String::class, Other::class, x)
            }
        """)
        val problems = allowAnalysisOnEdt { myFixture.doHighlighting() }.mapNotNull { it.description }
            .filter { "Discarded WinRT" in it || it.startsWith("Use ") && ("WinRT" in it || "attached property" in it || "reified" in it) }
        assertTrue(problems.toString(), problems.isEmpty())
    }
}
