package io.github.composefluent.winrt.ide

import com.intellij.facet.FacetManager
import com.intellij.ide.plugins.PluginManagerCore
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.command.undo.UndoManager
import com.intellij.openapi.extensions.PluginId
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.projectRoots.JavaSdk
import com.intellij.psi.PsiDocumentManager
import com.intellij.testFramework.LightProjectDescriptor
import com.intellij.testFramework.PsiTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import io.github.composefluent.winrt.ide.analysis.analyze
import io.github.composefluent.winrt.ide.analysis.winRTFirAdapterJar
import org.jetbrains.kotlin.analysis.api.KaExperimentalApi
import org.jetbrains.kotlin.analysis.api.components.KaDiagnosticCheckerFilter
import org.jetbrains.kotlin.analysis.api.permissions.KaAllowAnalysisOnEdt
import org.jetbrains.kotlin.analysis.api.permissions.allowAnalysisOnEdt
import org.jetbrains.kotlin.cli.common.arguments.K2JVMCompilerArguments
import org.jetbrains.kotlin.idea.facet.KotlinFacet
import org.jetbrains.kotlin.idea.facet.KotlinFacetType
import org.jetbrains.kotlin.psi.KtFile

@OptIn(KaExperimentalApi::class, KaAllowAnalysisOnEdt::class)
class WinRTQuickFixTest : BasePlatformTestCase() {
    private lateinit var facet: KotlinFacet

    override fun getProjectDescriptor() = object : LightProjectDescriptor() {
        override fun getSdk() = JavaSdk.getInstance().createJdk("WinRT test JDK", System.getProperty("java.home"))
    }

    override fun setUp() {
        super.setUp()
        // The bare platform fixture has neither Java supertypes nor unsigned Kotlin literals.
        val kotlin = checkNotNull(PluginManagerCore.getPlugin(PluginId.getId("org.jetbrains.kotlin")))
        PsiTestUtil.addLibrary(testRootDisposable, module, "Kotlin stdlib",
            kotlin.pluginPath.resolve("kotlinc/lib").toString(), "kotlin-stdlib.jar")
        ApplicationManager.getApplication().runWriteAction {
            val manager = FacetManager.getInstance(module)
            facet = manager.createFacet(KotlinFacetType.INSTANCE, "Kotlin", null)
            facet.configuration.settings.useProjectSettings = false
            facet.configuration.settings.compilerArguments = K2JVMCompilerArguments().apply {
                pluginClasspaths = arrayOf(checkNotNull(winRTFirAdapterJar()).toString())
                pluginOptions = arrayOf("plugin:io.github.composefluent.winrt.compiler:minWindowsVersion=10.0.19041.0")
            }
            manager.createModifiableModel().apply { addFacet(facet); commit() }
        }
        myFixture.addFileToProject("Runtime.kt", """
            package io.github.composefluent.winrt.runtime
            annotation class WinRTSupportedOSPlatform(val value: String)
            annotation class WinRTContractVersion(val contract: String, val version: Long)
            annotation class WinRTMetadataType(val name: String, val kind: Kind) {
                enum class Kind { RuntimeClass, Interface, Enum, Struct }
            }
            class WinRTEvent<T>
            inline fun <reified T : Any> Any.asWinRT(): T = this as T
            inline fun <reified T : Any> Any.asWinRTOrNull(): T? = this as? T
            inline fun <reified T : Any> Any.isWinRT(): Boolean = this is T
        """.trimIndent())
        myFixture.addFileToProject("Token.kt", "package windows.foundation\nclass EventRegistrationToken")
        myFixture.addFileToProject("Projection.kt", """
            package sample
            import io.github.composefluent.winrt.runtime.*
            @WinRTMetadataType("Windows.Sample.Element", WinRTMetadataType.Kind.RuntimeClass) open class Element
            @WinRTMetadataType("Windows.Sample.Button", WinRTMetadataType.Kind.RuntimeClass) class Button : Element()
            @WinRTMetadataType("Windows.Sample.IView", WinRTMetadataType.Kind.Interface) interface IView
            @WinRTMetadataType("Windows.Sample.Point", WinRTMetadataType.Kind.Struct) class Point
            @WinRTMetadataType("Windows.Sample.Mode", WinRTMetadataType.Kind.Enum) enum class Mode { Off }
            @WinRTMetadataType("Windows.Sample.Feature", WinRTMetadataType.Kind.RuntimeClass)
            class Feature {
                companion object {
                    @WinRTSupportedOSPlatform("Windows10.0.22621.0")
                    @WinRTContractVersion("Sample.Contract", 196610L)
                    fun launch() {}
                    @WinRTSupportedOSPlatform("Windows10.0.22621.0")
                    @WinRTContractVersion("Sample.Contract", 131072L)
                    fun start() {}
                    @WinRTSupportedOSPlatform("Windows10.0.22621.0") fun stop() {}
                    @WinRTSupportedOSPlatform("Windows10.0.22621.0") var enabled = true
                    @WinRTSupportedOSPlatform("Windows10.0.22621.0") val changed = WinRTEvent<Any>()
                    @WinRTSupportedOSPlatform("Windows10.0.22621.0")
                    fun addChanged(handler: Any) = windows.foundation.EventRegistrationToken()
                }
            }
            @WinRTSupportedOSPlatform("Windows10.0.22621.0")
            @WinRTMetadataType("Windows.Sample.NewApi", WinRTMetadataType.Kind.RuntimeClass) class NewApi
        """.trimIndent())
    }

    override fun tearDown() {
        try {
            ApplicationManager.getApplication().runWriteAction {
                FacetManager.getInstance(module).createModifiableModel().apply { removeFacet(facet); commit() }
            }
        } finally {
            super.tearDown()
        }
    }

    private fun apiInformation() {
        myFixture.addFileToProject("ApiInformation.kt", """
            package windows.foundation.metadata
            object ApiInformation {
                fun isApiContractPresent(contract: String, major: UShort, minor: UShort = 0u) = true
                fun isMethodPresent(type: String, name: String) = true
                fun isPropertyPresent(type: String, name: String) = true
                fun isEventPresent(type: String, name: String) = true
                fun isTypePresent(type: String) = true
            }
        """.trimIndent())
    }

    private fun configure(source: String) = myFixture.configureByText("Use.kt", "package sample\n\n$source") as KtFile

    private fun diagnostics(file: KtFile) = allowAnalysisOnEdt {
        analyze(file) {
            file.collectDiagnostics(KaDiagnosticCheckerFilter.ONLY_COMMON_CHECKERS)
                .filter { it.factoryName.startsWith("WINRT_") || it.severity.name == "ERROR" }
                .map { it.factoryName }
        }
    }

    private fun applyFix(file: KtFile, warning: String, text: String, vararg expected: String) {
        val before = file.text
        assertEquals(before, listOf(warning), diagnostics(file))
        val action = allowAnalysisOnEdt { myFixture.findSingleIntention(text) }
        myFixture.launchAction(action)
        val after = file.text
        expected.forEach { assertTrue("Missing $it in\n$after", it in after) }
        assertEquals(after, emptyList<String>(), diagnostics(file))
        val editor = FileEditorManager.getInstance(project).selectedEditor
        val manager = UndoManager.getInstance(project)
        manager.undo(editor)
        PsiDocumentManager.getInstance(project).commitAllDocuments()
        assertEquals(before, file.text)
        assertEquals(listOf(warning), diagnostics(file))
        manager.redo(editor)
        PsiDocumentManager.getInstance(project).commitAllDocuments()
        assertEquals(after, file.text)
        assertEquals(emptyList<String>(), diagnostics(file))
    }

    private fun cast(op: String, helper: String, expected: String, receiver: String = "x",
                     target: String = "Button", type: String = "Any") {
        val file = configure("fun use(x: $type, flag: Boolean) = $receiver <caret>$op $target")
        applyFix(file, "WINRT_UNSAFE_PROJECTION_CAST", "Replace '$op' with '$helper'",
            "import io.github.composefluent.winrt.runtime.$helper", "= $expected")
    }

    fun testCast() = cast("as", "asWinRT", "x.asWinRT<Button>()")
    fun testSafeCast() = cast("as?", "asWinRTOrNull", "x.asWinRTOrNull<IView>()", target = "IView")
    fun testIs() = cast("is", "isWinRT", "x.isWinRT<Button>()")
    fun testNotIs() = cast("!is", "isWinRT", "!x.isWinRT<IView>()", target = "IView")
    fun testConditionalReceiver() = cast("as", "asWinRT", "(if (flag) x else flag).asWinRT<Button>()", "(if (flag) x else flag)")
    fun testNullableCast() = cast("as", "asWinRT", "x?.asWinRT<Button>()", target = "Button?", type = "Any?")
    fun testNullableReceiver() = cast("as", "asWinRT", "x!!.asWinRT<Button>()", type = "Any?")
    fun testNullableSafeCast() = cast("as?", "asWinRTOrNull", "x?.asWinRTOrNull<Button>()", type = "Any?")
    fun testNullableNotIs() = cast("!is", "isWinRT", "(x?.isWinRT<Button>() != true)", type = "Any?")
    fun testNullableIsNullable() = cast("is", "isWinRT", "(x?.isWinRT<Button>() != false)", target = "Button?", type = "Any?")

    fun testInfixReceiverAndAliasedImport() {
        val file = configure("""
            import io.github.composefluent.winrt.runtime.isWinRT as supports
            infix fun Any.pick(other: Any): Any = this
            fun use(x: Any, y: Any) = x pick y <caret>is IView
        """.trimIndent())
        applyFix(file, "WINRT_UNSAFE_PROJECTION_CAST", "Replace 'is' with 'isWinRT'", "(x pick y).supports<IView>()")
        assertEquals(1, file.importDirectives.size)
    }

    fun testUpcastsAndOrdinaryCastsAreIgnored() {
        val file = configure("""
            class Plain
            fun up(b: Button) = b as Element
            fun root(b: Button) = b as Any
            fun check(x: Any) = x is Point || x is Mode || x is Plain || x is Int || x is String
        """.trimIndent())
        assertEquals(emptyList<String>(), diagnostics(file))
    }

    fun testPropagate() {
        apiInformation()
        val file = configure("fun use() { Feature.<caret>launch() }")
        allowAnalysisOnEdt { myFixture.findSingleIntention(guard("isApiContractPresent")) }
        applyFix(file, WINDOWS, propagate("use"), "import $IMPORT", ANNOTATION, "fun use()")
    }

    fun testUpdateExistingPlatformOnProperty() {
        val file = configure("import $IMPORT\n\n@WinRTSupportedOSPlatform(value = \"windows10.0.19041.0\")\nval state = Feature.<caret>enabled")
        applyFix(file, WINDOWS, propagate("state"), "@WinRTSupportedOSPlatform(value = \"windows10.0.22621.0\")")
        assertEquals(1, Regex("@WinRTSupportedOSPlatform").findAll(file.text).count())
    }

    fun testConstructor() {
        val file = configure("class Owner { constructor(x: Int) { Feature.<caret>launch() } }")
        applyFix(file, WINDOWS, propagate("Owner"), "import $IMPORT", ANNOTATION, "constructor(x: Int)")
    }

    fun testLocalInitializerPropagatesToFunction() {
        val file = configure("fun use() { val flag = Feature.<caret>enabled }")
        applyFix(file, WINDOWS, propagate("use"), "import $IMPORT", ANNOTATION)
    }

    fun testClass() {
        val file = configure("class Owner { init { Feature.<caret>launch() } }")
        applyFix(file, WINDOWS, propagate("Owner"), "import $IMPORT", ANNOTATION, "class Owner")
    }

    fun testNoGuardWithoutDependency() {
        configure("fun use() { Feature.<caret>launch() }")
        allowAnalysisOnEdt {
            myFixture.findSingleIntention(propagate("use"))
            assertEmpty(myFixture.filterAvailableIntentions(guard("isApiContractPresent")))
        }
    }

    fun testKotlinProvidesSuppressionOnTheCompilerWarning() {
        val file = configure("fun use() { Feature.<caret>launch() }")
        assertEquals(listOf(WINDOWS), diagnostics(file))
        val action = allowAnalysisOnEdt {
            val use = file.findElementAt(myFixture.caretOffset)!!
            val highlights = myFixture.doHighlighting()
            highlights.firstNotNullOfOrNull { info ->
                info.findRegisteredQuickFix { descriptor, _ ->
                    descriptor.getOptions(use, myFixture.editor).firstOrNull { WINDOWS in it.text }
                }
            }
        }
        myFixture.launchAction(checkNotNull(action))
        assertTrue(file.text, "@Suppress(\"$WINDOWS\")" in file.text)
        assertEquals(file.text, emptyList<String>(), diagnostics(file))
    }

    fun testNoGuardForInitializer() {
        apiInformation()
        configure("fun use() { val flag = Feature.<caret>enabled }")
        allowAnalysisOnEdt { assertEmpty(myFixture.filterAvailableIntentions(guard("isPropertyPresent"))) }
    }

    private fun checkGuard(statement: String, method: String, arguments: String) {
        apiInformation()
        val file = configure("fun use() { $statement }")
        allowAnalysisOnEdt { myFixture.findSingleIntention(propagate("use")) }
        applyFix(file, WINDOWS, guard(method), "import windows.foundation.metadata.ApiInformation",
            "if (ApiInformation.$method($arguments))", statement.replace("<caret>", ""))
    }

    fun testContractMinor() = checkGuard("Feature.<caret>launch()", "isApiContractPresent", "\"Sample.Contract\", 3u, 2u")
    fun testContractMajor() = checkGuard("Feature.<caret>start()", "isApiContractPresent", "\"Sample.Contract\", 2u")
    fun testMethod() = checkGuard("Feature.<caret>stop()", "isMethodPresent", "\"Windows.Sample.Feature\", \"Stop\"")
    fun testPropertyWrite() = checkGuard("Feature.<caret>enabled = false", "isPropertyPresent", "\"Windows.Sample.Feature\", \"Enabled\"")
    fun testEvent() = checkGuard("Feature.<caret>changed", "isEventPresent", "\"Windows.Sample.Feature\", \"Changed\"")
    fun testEventAdd() = checkGuard("Feature.<caret>addChanged(1)", "isEventPresent", "\"Windows.Sample.Feature\", \"Changed\"")
    fun testType() = checkGuard("<caret>NewApi()", "isTypePresent", "\"Windows.Sample.NewApi\"")

    companion object {
        private const val WINDOWS = "WINRT_API_REQUIRES_HIGHER_WINDOWS_VERSION"
        private const val IMPORT = "io.github.composefluent.winrt.runtime.WinRTSupportedOSPlatform"
        private const val ANNOTATION = "@WinRTSupportedOSPlatform(\"windows10.0.22621.0\")"
        private fun propagate(name: String) = "Add '$ANNOTATION' to '$name'"
        private fun guard(method: String) = "Surround with 'if (ApiInformation.$method(...))' check"
    }
}
