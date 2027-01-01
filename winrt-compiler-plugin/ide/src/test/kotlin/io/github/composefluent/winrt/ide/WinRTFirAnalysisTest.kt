package io.github.composefluent.winrt.ide

import com.intellij.facet.FacetManager
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.impl.SimpleDataContext
import com.intellij.openapi.components.service
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.psi.PsiManager
import com.intellij.psi.search.searches.ReferencesSearch
import com.intellij.refactoring.rename.RenameProcessor
import com.intellij.refactoring.rename.RenameHandlerRegistry
import com.intellij.testFramework.PsiTestUtil
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.psi.xml.XmlAttributeValue
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import io.github.composefluent.winrt.ide.analysis.WinUIXamlSnapshotService
import io.github.composefluent.winrt.ide.gradle.WinRTModuleData
import io.github.composefluent.winrt.ide.gradle.WinRTSourceSetData
import io.github.composefluent.winrt.ide.gradle.WinRTTargetData
import io.github.composefluent.winrt.ide.gradle.WinUIXamlCompilationData
import io.github.composefluent.winrt.ide.project.WinRTProjectService
import io.github.composefluent.winrt.ide.project.withinSourceRoot
import io.github.composefluent.winrt.ide.xaml.WinUIXamlGeneratedNavigation
import io.github.composefluent.winrt.ide.xaml.WinUIXamlNameRenameHandler
import org.jetbrains.kotlin.analysis.api.KaExperimentalApi
import io.github.composefluent.winrt.ide.analysis.analyze
import org.jetbrains.kotlin.analysis.api.permissions.allowAnalysisOnEdt
import org.jetbrains.kotlin.analysis.api.permissions.KaAllowAnalysisOnEdt
import org.jetbrains.kotlin.analysis.api.symbols.markers.KaNamedSymbol
import org.jetbrains.kotlin.analysis.api.components.KaDiagnosticCheckerFilter
import org.jetbrains.kotlin.cli.common.arguments.K2JVMCompilerArguments
import org.jetbrains.kotlin.cli.common.arguments.K2MetadataCompilerArguments
import org.jetbrains.kotlin.platform.CommonPlatforms
import io.github.composefluent.winrt.ide.analysis.WinRTFirModuleConfiguration
import org.jetbrains.kotlin.idea.facet.KotlinFacetType
import org.jetbrains.kotlin.idea.facet.KotlinFacet
import org.jetbrains.kotlin.psi.KtClass
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import java.nio.file.Files
import java.nio.file.Path
import java.util.jar.JarOutputStream

/** Uses the actual IDE plugin loader and Analysis API, not a generated Kotlin substitute. */
@OptIn(KaExperimentalApi::class, KaAllowAnalysisOnEdt::class)
class WinRTFirAnalysisTest : BasePlatformTestCase() {
    private var fixtureDirectory: Path? = null
    private var fixtureFacet: KotlinFacet? = null

    fun testWindowsMinimumOnSharedFacetWithoutXaml() {
        val file = sharedFacet("10.0.19041.0", "fun use() { NewApi() }")
        val warnings = allowAnalysisOnEdt { analyze(file) {
            file.collectDiagnostics(KaDiagnosticCheckerFilter.ONLY_COMMON_CHECKERS)
                .map { it.defaultMessage }.filter { "requires Windows" in it }
        } }
        assertTrue(warnings.toString(), warnings.single().contains("10.0.22621.0"))
    }

    fun testProjectionCastOnSharedFacetWithoutMinimumOrXaml() {
        val file = sharedFacet(null, "fun use(value: Any) = value as NewApi")
        val warnings = allowAnalysisOnEdt { analyze(file) {
            file.collectDiagnostics(KaDiagnosticCheckerFilter.ONLY_COMMON_CHECKERS)
                .map { it.factoryName }.filter { it.startsWith("WINRT_") }
        } }
        assertEquals(listOf("WINRT_UNSAFE_PROJECTION_CAST"), warnings)
    }

    private fun sharedFacet(minimum: String?, consumer: String): KtFile {
        ApplicationManager.getApplication().runWriteAction {
            val manager = FacetManager.getInstance(module)
            val facet = manager.createFacet(KotlinFacetType.INSTANCE, "Kotlin", null).also { fixtureFacet = it }
            facet.configuration.settings.apply {
                useProjectSettings = false
                targetPlatform = CommonPlatforms.defaultCommonPlatform
                sourceSetNames = listOf("commonMain")
                isHmppEnabled = true
                compilerArguments = K2MetadataCompilerArguments()
            }
            manager.createModifiableModel().apply { addFacet(facet); commit() }
        }
        myFixture.addFileToProject("Platform.kt", """
            package io.github.composefluent.winrt.runtime
            annotation class WinRTSupportedOSPlatform(val value: String)
            annotation class ProjectedRuntimeClass
            @ProjectedRuntimeClass @WinRTSupportedOSPlatform("Windows10.0.22621.0") class NewApi
        """.trimIndent())
        val file = myFixture.configureByText("Consumer.kt", """
            import io.github.composefluent.winrt.runtime.NewApi
            $consumer
        """.trimIndent()) as KtFile
        val root = file.originalFile.virtualFile.parent.path
        val model = WinRTModuleData(":app", root, "$root/build", "2.5.0", "",
            listOf(WinRTSourceSetData("commonMain", listOf(root), emptyList(), emptyList(),
                compilerMinimumWindowsVersion = minimum)),
            listOf(WinRTTargetData("jvm", "jvm", listOf("commonMain"))), emptyList(), emptyList())
        ApplicationManager.getApplication().runWriteAction { WinRTFirModuleConfiguration.configure(project, listOf(model)) }
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
        return file
    }

    fun testSharedWinuiMainFacetReceivesFirAndResolvesInitializeComponentOverride() {
        val root = Files.createTempDirectory("winrt-ide-fir-").also { fixtureDirectory = it }
        val declarations = root.resolve("declarations.json")
        Files.writeString(declarations, declaration("Open"))
        ApplicationManager.getApplication().runWriteAction {
            val manager = FacetManager.getInstance(module)
            val facet = manager.createFacet(KotlinFacetType.INSTANCE, "Kotlin", null).also { fixtureFacet = it }
            facet.configuration.settings.apply {
                useProjectSettings = false
                targetPlatform = CommonPlatforms.defaultCommonPlatform
                sourceSetNames = listOf("winuiMain")
                isHmppEnabled = true
                compilerArguments = K2MetadataCompilerArguments().apply {
                    optIn = arrayOf("kotlin.ExperimentalStdlibApi")
                    // Real Native imports carry build options into the shared-source facet.
                    // The frontend must accept them without invoking output-producing passes.
                    pluginOptions = arrayOf(
                        "plugin:io.github.composefluent.winrt.compiler:xamlFramework=winui",
                        "plugin:io.github.composefluent.winrt.compiler:xamlCompile=true",
                        "plugin:io.github.composefluent.winrt.compiler:xamlLibraryCompile=true",
                        "plugin:io.github.composefluent.winrt.compiler:compilerSupportReferenceOutputDirectory=${root.resolve("unused-output")}",
                    )
                }
            }
            manager.createModifiableModel().apply { addFacet(facet); commit() }
        }
        myFixture.addFileToProject("Button.kt", "package microsoft.ui.xaml.controls\nclass Button")
        myFixture.addFileToProject("Page.kt", "package microsoft.ui.xaml.controls\nopen class Page")
        myFixture.addFileToProject("Connector.kt", "package microsoft.ui.xaml.markup\ninterface IComponentConnector")
        myFixture.addFileToProject("Component.kt", """
            package io.github.composefluent.winrt.runtime
            interface WinUIXamlComponent { fun initializeComponent() { _kotlinXamlInitialize() }; fun _kotlinXamlInitialize(); fun _kotlinXamlCompleteConstruction() }
            class WinUIXamlLoadState
        """.trimIndent())
        val file = myFixture.configureByText("Shell.kt", """
            package sample
            class Shell : microsoft.ui.xaml.controls.Page() {
                override fun initializeComponent() { super.initializeComponent(); consume(Open) }
                private fun consume(button: microsoft.ui.xaml.controls.Button) {}
            }
        """.trimIndent()) as KtFile
        val models = listOf(WinRTModuleData(":gallery", root.toString(), root.resolve("build").toString(), "2.4.0", "",
            emptyList(), emptyList(), emptyList(), emptyList(), listOf(WinUIXamlCompilationData("analyzeWinRTXamlWinuiJvmMain",
                listOf(file.originalFile.virtualFile.parent.path), declarations.toString(), "", "", ""))))
        ApplicationManager.getApplication().runWriteAction { WinRTFirModuleConfiguration.configure(project, models) }
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
        val arguments = fixtureFacet!!.configuration.settings.compilerArguments!!
        assertTrue(arguments is K2MetadataCompilerArguments)
        assertEquals(listOf("kotlin.ExperimentalStdlibApi"), arguments.optIn!!.toList())
        assertTrue(arguments.pluginClasspaths.toString(), arguments.pluginClasspaths!!.single().endsWith("kotlin-winrt-ide-fir.jar"))
        assertTrue(memberNames(file).contains("Open"))
        val errors = allowAnalysisOnEdt { analyze(file) {
            file.collectDiagnostics(KaDiagnosticCheckerFilter.ONLY_COMMON_CHECKERS)
                .filter { it.severity == org.jetbrains.kotlin.analysis.api.diagnostics.KaSeverity.ERROR }.map { it.defaultMessage }
        } }
        assertEmpty(errors)
        assertFalse(Files.exists(root.resolve("unused-output")))
        ApplicationManager.getApplication().runWriteAction { WinRTFirModuleConfiguration.configure(project, models) }
        assertEquals(1, fixtureFacet!!.configuration.settings.compilerArguments!!.pluginClasspaths!!.size)
    }

    fun testXamlSnapshotMatchesCanonicalEditorPathsEvenForMissingOutputs() {
        // On Windows the imported temp root may contain an 8.3 user directory.
        val imported = Files.createTempDirectory("winrt-ide-fir-").also { fixtureDirectory = it }
        val markup = Files.createFile(imported.resolve("Shell.xaml"))
        val editor = markup.toRealPath()
        assertTrue(withinSourceRoot(editor.toString(), imported.toString()))
        assertEquals(WinUIXamlSnapshotService.key(editor.toString()), WinUIXamlSnapshotService.key(markup.toString()))
        Files.delete(markup)
        assertTrue(withinSourceRoot(editor.toString(), imported.toString()))
        val output = "build/xaml/declarations.json"
        assertEquals(WinUIXamlSnapshotService.key(editor.parent.resolve(output).toString()),
            WinUIXamlSnapshotService.key(imported.resolve(output).toString()))
        assertFalse(withinSourceRoot(editor.resolveSibling("other.xaml").toString(), imported.resolve("src").toString()))
    }

    fun testGeneratedNamesAndSupertypesUpdateAfterDeclarationSnapshotChanges() {
        val root = Files.createTempDirectory("winrt-ide-fir-").also { fixtureDirectory = it }
        val declarations = root.resolve("declarations.json")
        Files.writeString(declarations, declaration("Launch"))
        val originalPlugin = root.resolve("winrt-compiler-plugin.jar")
        JarOutputStream(Files.newOutputStream(originalPlugin)).close()
        ApplicationManager.getApplication().runWriteAction {
            val manager = FacetManager.getInstance(module)
            val facet = manager.createFacet(KotlinFacetType.INSTANCE, "Kotlin", null).also { fixtureFacet = it }
            facet.configuration.settings.useProjectSettings = false
            facet.configuration.settings.compilerArguments = K2JVMCompilerArguments().apply {
                pluginClasspaths = arrayOf(originalPlugin.toString())
                pluginOptions = arrayOf("plugin:io.github.composefluent.winrt.compiler:xamlDeclarations=$declarations")
            }
            manager.createModifiableModel().apply { addFacet(facet); commit() }
        }
        myFixture.addFileToProject("Button.kt", "package microsoft.ui.xaml.controls\nclass Button")
        myFixture.addFileToProject("Page.kt", "package microsoft.ui.xaml.controls\nopen class Page { val Launch: Button? = null }")
        myFixture.addFileToProject("Connector.kt", "package microsoft.ui.xaml.markup\ninterface IComponentConnector")
        myFixture.addFileToProject("Component.kt", "package io.github.composefluent.winrt.runtime\ninterface WinUIXamlComponent\nclass WinUIXamlLoadState")
        val file = myFixture.configureByText("Shell.kt", "package sample\nclass Shell : microsoft.ui.xaml.controls.Page() { fun element() = Open; fun parameter(Open: Int) = Open; fun local(): Int { val Open = 2; return Open } }") as KtFile
        val markup = root.resolve("Shell.xaml")
        Files.writeString(markup, """<Page xmlns="http://schemas.microsoft.com/winfx/2006/xaml/presentation" xmlns:x="http://schemas.microsoft.com/winfx/2006/xaml" x:Class="sample.Shell"><Button x:Name="Open"/><Button Content="{Binding ElementName=Open}"/></Page>""")
        val markupFile = LocalFileSystem.getInstance().refreshAndFindFileByIoFile(markup.toFile())!!
        PsiTestUtil.addContentRoot(module, markupFile.parent)
        project.service<WinRTProjectService>().replaceBuildModels(root.toString(), listOf(
            WinRTModuleData(":", root.toString(), root.resolve("build").toString(), "2.4.0", "",
                emptyList(), emptyList(), emptyList(), emptyList(), listOf(
                    WinUIXamlCompilationData("analyzeWinRTXamlMain", listOf(root.toString()), declarations.toString(), "", "", ""),
                )),
        ))
        val snapshots = project.service<WinUIXamlSnapshotService>()
        PlatformTestUtil.waitWithEventsDispatching("XAML snapshot", { snapshots.currentText(declarations.toString()) != null }, 10)
        assertTrue(memberNames(file).contains("Launch"))
        assertTrue(supertypeNames(file).any { it.contains("IComponentConnector") })
        assertTrue(nameConflictDiagnostics(file).any { it.contains("x:Name 'Launch'") })
        snapshots.publish(declarations.toString(), declaration("Open"))
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
        val updated = memberNames(file)
        assertFalse(updated.contains("Launch"))
        assertTrue(updated.contains("Open"))
        assertTrue(nameConflictDiagnostics(file).isEmpty())
        val reference = PsiTreeUtil.findChildrenOfType(file, KtNameReferenceExpression::class.java).first { it.getReferencedName() == "Open" }
        val target = allowAnalysisOnEdt {
            WinUIXamlGeneratedNavigation().getGotoDeclarationTargets(reference, reference.textOffset, myFixture.editor)
        }!!.single() as XmlAttributeValue
        assertEquals("Open", target.value)
        val usages = allowAnalysisOnEdt { ReferencesSearch.search(target).findAll() }
        assertTrue(usages.toString(), usages.any { it.element.containingFile == file })
        assertTrue(usages.toString(), usages.any { it.element.containingFile.virtualFile == markupFile })
        val shadowed = PsiTreeUtil.findChildrenOfType(file, KtNameReferenceExpression::class.java)
            .filter { it.getReferencedName() == "Open" && it != reference }
        assertEquals(2, shadowed.size)
        shadowed.forEach { shadow ->
            assertTrue(allowAnalysisOnEdt { WinUIXamlGeneratedNavigation.targets(shadow) }.isEmpty())
            myFixture.editor.caretModel.moveToOffset(shadow.textOffset)
            val context = SimpleDataContext.builder().add(CommonDataKeys.PROJECT, project)
                .add(CommonDataKeys.PSI_FILE, file).add(CommonDataKeys.EDITOR, myFixture.editor).add(CommonDataKeys.PSI_ELEMENT, shadow).build()
            val handler = WinUIXamlNameRenameHandler()
            // The quick availability check cannot resolve Kotlin scope. Its
            // off-thread FIR result must return control to native rename.
            assertTrue(handler.isAvailableOnDataContext(context))
            val native = WinUIXamlNameRenameHandler.nativeContext(context)
            assertFalse(handler.isAvailableOnDataContext(native))
            val handlers = allowAnalysisOnEdt { RenameHandlerRegistry.getInstance().getRenameHandlers(native) }
            assertTrue(handlers.toString(), handlers.isNotEmpty())
            assertFalse(handlers.any { it is WinUIXamlNameRenameHandler })
            assertFalse(usages.any { it.element == shadow })
        }
        allowAnalysisOnEdt { RenameProcessor(project, target, "Run", false, false).run() }
        assertTrue(file.text, file.text.contains("element() = Run"))
        assertTrue(file.text, file.text.contains("parameter(Open: Int) = Open"))
        assertTrue(file.text, file.text.contains("val Open = 2; return Open"))
        val renamedMarkup = PsiManager.getInstance(project).findFile(markupFile)!!
        assertTrue(renamedMarkup.text, renamedMarkup.text.contains("x:Name=\"Run\""))
        assertTrue(renamedMarkup.text, renamedMarkup.text.contains("ElementName=Run"))
        snapshots.refresh() // A saved-index refresh must not discard the pending rename.
        // Rename queues a document harvest. This fixture has no XAMLC input, so
        // wait for its empty result before publishing the next compiler snapshot.
        val key = WinUIXamlSnapshotService.key(declarations.toString())
        PlatformTestUtil.waitWithEventsDispatching("XAML rename harvest", {
            snapshots.state.value[key]?.error != null
        }, 10)
        snapshots.publish(declarations.toString(), declaration("Run"))
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
        assertFalse(memberNames(file).contains("Open"))
        assertTrue(memberNames(file).contains("Run"))
        snapshots.publish(declarations.toString(), WinUIXamlSnapshotService.EMPTY_DECLARATIONS)
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
        assertFalse(memberNames(file).contains("Open"))
        assertFalse(memberNames(file).contains("Run"))
    }

    private fun memberNames(file: KtFile): Set<String> = allowAnalysisOnEdt {
        analyze(file) { (file.declarations.single() as KtClass).namedClassSymbol!!.declaredMemberScope.callables
            .mapNotNull { (it as? KaNamedSymbol)?.name?.asString() }.toSet() }
    }

    private fun supertypeNames(file: KtFile): List<String> = allowAnalysisOnEdt {
        analyze(file) { (file.declarations.single() as KtClass).namedClassSymbol!!.superTypes.map { it.toString() } }
    }

    private fun nameConflictDiagnostics(file: KtFile): List<String> = allowAnalysisOnEdt {
        analyze(file) { file.collectDiagnostics(KaDiagnosticCheckerFilter.ONLY_COMMON_CHECKERS)
            .map { it.defaultMessage }.filter { it.contains("XAML x:Name") } }
    }

    // This fixture publishes compiler snapshots explicitly. A missing source hash would
    // start background harvesting and race those deliberate declaration transitions.
    private fun declaration(name: String) = """{
      "SchemaVersion":3,"Resources":[],"Pages":[{
        "ClassName":"sample.Shell","ResourcePath":"Shell.xaml","BaseTypeName":"Microsoft.UI.Xaml.Controls.Page",
        "SourceHash":"${io.github.composefluent.winrt.metadata.WinUIXamlDeclarations.sourceFingerprint(name)}","IsApplication":false,"Features":["named-elements"],"Connections":[{
          "Id":1,"TypeName":"Microsoft.UI.Xaml.Controls.Button","FieldName":"$name",
          "Location":{"Line":2,"Column":3},"Events":[]
        }]
      }]
    }"""

    override fun tearDown() {
        try {
            // Light fixtures reuse their project/module between test classes.
            // Remove only this fixture's facet before deleting its plugin/index.
            fixtureFacet?.let { facet -> ApplicationManager.getApplication().runWriteAction {
                val manager = FacetManager.getInstance(module)
                if (manager.allFacets.any { it === facet }) manager.createModifiableModel().apply { removeFacet(facet); commit() }
            } }
            fixtureDirectory?.let { path ->
                project.service<WinRTProjectService>().replaceBuildModels(path.toString(), emptyList())
                LocalFileSystem.getInstance().findFileByNioFile(path)?.takeIf { file ->
                    com.intellij.openapi.roots.ModuleRootManager.getInstance(module).contentRoots.any { it == file }
                }?.let { PsiTestUtil.removeContentEntry(module, it) }
                check(path.toRealPath().parent == Path.of(System.getProperty("java.io.tmpdir")).toRealPath())
                check(path.fileName.toString().startsWith("winrt-ide-fir-"))
                FileUtil.delete(path.toFile())
            }
        } finally {
            super.tearDown()
        }
    }
}
