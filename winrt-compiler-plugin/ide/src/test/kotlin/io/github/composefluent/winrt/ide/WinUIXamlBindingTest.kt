@file:OptIn(io.github.composefluent.winrt.runtime.InternalWinRTApi::class)

package io.github.composefluent.winrt.ide

import com.intellij.codeInsight.completion.CompletionType
import com.intellij.lang.annotation.HighlightSeverity
import com.intellij.openapi.editor.colors.EditorColorsManager
import com.intellij.openapi.editor.ex.EditorEx
import com.intellij.openapi.editor.impl.view.IterationState
import com.intellij.openapi.editor.markup.TextAttributes
import com.intellij.openapi.components.service
import com.intellij.openapi.util.io.FileUtil
import com.intellij.psi.PsiReferenceService
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.psi.xml.*
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import io.github.composefluent.winrt.ide.gradle.*
import io.github.composefluent.winrt.ide.project.WinRTProjectService
import io.github.composefluent.winrt.ide.resources.WinRTResourceIndex
import io.github.composefluent.winrt.ide.xaml.*
import io.github.composefluent.winrt.metadata.*
import kotlinx.serialization.json.*
import org.jetbrains.kotlin.analysis.api.permissions.KaAllowAnalysisOnEdt
import org.jetbrains.kotlin.analysis.api.permissions.allowAnalysisOnEdt
import org.jetbrains.kotlin.idea.base.psi.addModifierKeyword
import org.jetbrains.kotlin.psi.KtNamedDeclaration
import org.jetbrains.kotlin.psi.KtProperty
import com.intellij.psi.search.searches.ReferencesSearch
import com.intellij.refactoring.rename.RenameProcessor
import java.nio.file.Files
import java.nio.file.Path

/** BindingPath.g4 and XamlCompiledBindingBodies are the reference contracts.
 * Uses real XML references/completion, WinMD and substituted IDE types.
 */
@OptIn(KaAllowAnalysisOnEdt::class)
class WinUIXamlBindingTest : BasePlatformTestCase() {
    private var directory: Path? = null
    private fun configure(content: String): XmlFile {
        myFixture.addFileToProject("Models.kt", """
            package sample
            open class ModelBase { val inherited: String = "" }
            class Person : ModelBase() { val name: String = ""; val other: String = "" }
            class Box<T>(val item: T)
            class Page {
                val model: Box<Person> = Box(Person())
                val items: List<Person> = emptyList()
                fun format(person: Person): String = person.name
                fun decorate(text: String, count: Int): String = text
                fun pressed(sender: Any?, args: Any?) {}
            }
            class Tools { companion object { val selected: Person = Person(); fun GetLabel(target: Any): String = "" } }
        """.trimIndent())
        myFixture.addFileToProject("Controls.kt", "package microsoft.ui.xaml.controls\nclass Button { var content: String = \"\"; var width: Double = 0.0 }")
        val file = myFixture.configureByText("Page.xaml", """<Panel xmlns="${WinUIXamlCatalog.PRESENTATION}" xmlns:x="${WinUIXamlCatalog.XAML}" xmlns:local="using:sample" x:Class="sample.Page">$content</Panel>""") as XmlFile
        val root = Files.createTempDirectory("winrt-ide-bindings-").also { directory = it }
        val winmd = root.resolve("Controls.winmd")
        WinRTPortableExecutableMetadataWriter.writeXamlSchemaWinmd("Controls", listOf(
            WinUIXamlApplicationTypeDescriptor("Microsoft.UI.Xaml.Controls.Panel"),
            WinUIXamlApplicationTypeDescriptor("Microsoft.UI.Xaml.Controls.Button"),
            WinUIXamlApplicationTypeDescriptor("Microsoft.UI.Xaml.FrameworkTemplate"),
            WinUIXamlApplicationTypeDescriptor("Microsoft.UI.Xaml.DataTemplate", "Microsoft.UI.Xaml.FrameworkTemplate"),
            WinUIXamlApplicationTypeDescriptor("Microsoft.UI.Xaml.Controls.ControlTemplate", "Microsoft.UI.Xaml.FrameworkTemplate"),
        ), mapOf("Microsoft.UI.Xaml.Controls.Button" to WinUIXamlApplicationTypeMembers(properties = listOf(
            WinUIXamlApplicationProperty("Content", WinRTTypeRef.named("String")),
            WinUIXamlApplicationProperty("Width", WinRTTypeRef.named("Double")),
        ))), winmd, emptyMap())
        val input = root.resolve("input.json")
        Files.writeString(input, buildJsonObject { put("ReferenceAssemblies", buildJsonArray {
            add(buildJsonObject { put("FullPath", winmd.toString()) })
        }) }.toString())
        project.service<WinRTProjectService>().replaceBuildModels(root.toString(), listOf(
            WinRTModuleData(":", root.toString(), root.resolve("build").toString(), "2.4.0", "", emptyList(), emptyList(), emptyList(), emptyList(),
                listOf(WinUIXamlCompilationData("analyze", listOf(file.virtualFile.parent.path), root.resolve("declarations.json").toString(), input.toString(), "", ""))),
        ))
        val catalogs = project.service<WinUIXamlCatalogService>()
        PlatformTestUtil.waitWithEventsDispatching("WinMD", { catalogs.forFile(file.virtualFile.path) != null }, 10)
        val resources = project.service<WinRTResourceIndex>()
        PlatformTestUtil.waitWithEventsDispatching("Resource index", { resources.forFile(file.virtualFile.path)?.module?.projectDirectory == root.toString() }, 10)
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
        assertNotNull("Kotlin owner indexed in ${WinUIXamlSymbols.classNames(file)}", WinUIXamlSymbols.ownerClass(file.rootTag!!))
        return file
    }

    private fun value(file: XmlFile, attribute: String = "Content") =
        PsiTreeUtil.findChildrenOfType(file, XmlAttribute::class.java).first { it.localName == attribute }.valueElement!!
    private fun analysis(value: XmlAttributeValue) = allowAnalysisOnEdt { WinUIXamlBindingAnalysis.forValue(value) }!!

    fun testNestedGenericAndInheritedPathsResolveToKotlinDeclarations() {
        val file = configure("""<Button Content="{x:Bind model.item.inherited}"/>""")
        val result = analysis(value(file))
        assertTrue(result.sites.toString(), result.sites.all { it.problem == null })
        assertEquals(result.toString(), listOf("model", "item", "inherited"), result.sites.map { (it.target as? KtNamedDeclaration)?.name })
        val refs = PsiReferenceService.getService().getReferences(value(file), PsiReferenceService.Hints.NO_HINTS)
        assertEquals(setOf("model", "item", "inherited"), refs.mapNotNull { allowAnalysisOnEdt { it.resolve() } as? KtNamedDeclaration }.map { it.name }.toSet())
    }

    fun testCompletionTraversesTheReceiverAndKeepsTheExistingPath() {
        val file = configure("""<Button Content="{x:Bind model.item.<caret>}"/>""")
        allowAnalysisOnEdt { myFixture.complete(CompletionType.BASIC) }
        assertTrue("${myFixture.lookupElementStrings}: ${file.text}", myFixture.lookupElementStrings.orEmpty().containsAll(listOf("name", "other", "inherited")))
        assertTrue(file.text.contains("{x:Bind model.item."))
    }

    fun testOnlyCompiledPathsAreDiagnosedForUnknownMembers() {
        val file = configure("""<Button Content="{x:Bind model.item.missing}"/><Button Content="{Binding model.item.missing}"/>""")
        val values = PsiTreeUtil.findChildrenOfType(file, XmlAttribute::class.java).filter { it.localName == "Content" }.map { it.valueElement!! }
        assertTrue(analysis(values[0]).sites.any { it.problem == "Unresolved x:Bind member 'missing'." })
        assertTrue(analysis(values[1]).sites.all { it.problem == null && it.target == null })
    }

    fun testMarkupColorsOverrideXmlStringsAndKeepResolvedAndUnresolvedPathsDistinct() {
        val file = configure("""<Button Content="{x:Bind model.item.name, Mode=OneWay}"/><Button Content="{x:Bind model.item.missing}"/><Button Content="{Binding Path=Title}"/>""")
        val editor = myFixture.editor as EditorEx
        for (schemeName in listOf("Default", "Darcula")) {
            editor.colorsScheme = EditorColorsManager.getInstance().getScheme(schemeName)!!.clone() as com.intellij.openapi.editor.colors.EditorColorsScheme
            val highlights = allowAnalysisOnEdt { myFixture.doHighlighting() }
            fun at(token: String, key: com.intellij.openapi.editor.colors.TextAttributesKey) = highlights.any {
                it.forcedTextAttributesKey == key && file.text.substring(it.startOffset, it.endOffset) == token
            }
            assertTrue(highlights.toString(), at("x:Bind", WinUIXamlMarkupColors.EXTENSION))
            assertTrue(at("Mode", WinUIXamlMarkupColors.OPTION))
            assertTrue(at("name", WinUIXamlMarkupColors.MEMBER))
            assertFalse(at("missing", WinUIXamlMarkupColors.MEMBER))
            assertFalse(at("Title", WinUIXamlMarkupColors.MEMBER)) // Binding's DataContext is supplied at runtime.
            assertTrue(highlights.any { it.severity == HighlightSeverity.ERROR && it.description == "Unresolved x:Bind member 'missing'." })
            assertTrue(highlights.any { it.forcedTextAttributes === TextAttributes.ERASE_MARKER })
            fun foreground(offset: Int): java.awt.Color? {
                val state = IterationState(editor, offset, offset + 1, null, false, false, false, false)
                return state.mergedAttributes.foregroundColor
            }
            val path = file.text.indexOf("{Binding Path=Title}") + "{Binding Path=".length
            val keyword = file.text.indexOf("x:Bind model")
            assertEquals("$schemeName unresolved dynamic path must use editor text", editor.colorsScheme.defaultForeground, foreground(path))
            assertEquals("$schemeName extension must use its themed keyword color", editor.colorsScheme.getAttributes(WinUIXamlMarkupColors.EXTENSION).foregroundColor, foreground(keyword))
        }
    }

    fun testQuotedArgumentsAreStringsAndLiteralXmlValuesAreUnaffected() {
        val file = configure("""<Button Content="{x:Bind decorate(&quot;hello, Path=literal&quot;, 42), Mode=OneWay}"/><Button Content="{}literal {x:Bind missing}"/><Button Content="plain green text"/>""")
        val highlights = allowAnalysisOnEdt { myFixture.doHighlighting() }
        val syntax = highlights.filter { it.forcedTextAttributesKey?.externalName?.startsWith("WINRT_XAML_") == true }
        assertTrue(syntax.toString(), syntax.any { it.forcedTextAttributesKey == WinUIXamlMarkupColors.STRING && file.text.substring(it.startOffset, it.endOffset) == "&quot;hello, Path=literal&quot;" })
        assertTrue(syntax.any { it.forcedTextAttributesKey == WinUIXamlMarkupColors.NUMBER && file.text.substring(it.startOffset, it.endOffset) == "42" })
        assertTrue(syntax.any { it.forcedTextAttributesKey == WinUIXamlMarkupColors.METHOD && file.text.substring(it.startOffset, it.endOffset) == "decorate" })
        assertEquals(1, syntax.count { it.forcedTextAttributesKey == WinUIXamlMarkupColors.OPTION })
        assertTrue(syntax.filter { it.forcedTextAttributesKey != WinUIXamlMarkupColors.ATTRIBUTE }.all { it.endOffset < file.text.indexOf("{}literal") })
        val xml = myFixture.configureByText("Plain.xml", """<Button xmlns:x="${WinUIXamlCatalog.XAML}" Content="{x:Bind missing}"/>""")
        assertFalse(myFixture.doHighlighting().any { it.forcedTextAttributesKey?.externalName?.startsWith("WINRT_XAML_") == true })
        assertNotNull(xml)
    }

    fun testDesignContextResolvesDynamicBindingWithAliasedNamespaces() {
        val file = configure("""<Panel xmlns:blend="${XamlDesign.DESIGN}" xmlns:compat="${XamlDesign.COMPATIBILITY}"
            compat:Ignorable="blend" blend:DesignWidth="900" blend:DesignHeight="600" blend:IsHidden="False"
            blend:DataContext="{blend:DesignInstance Type=local:Person, IsDesignTimeCreatable=False}">
            <Button Content="{Binding name}"/></Panel>""")
        val panel = file.rootTag!!.subTags.single()
        val binding = analysis(panel.subTags.single().getAttribute("Content")!!.valueElement!!)
        assertEquals("name", (binding.sites.single().target as KtNamedDeclaration).name)
        assertTrue("name" in binding.sites.single().candidates)
        allowAnalysisOnEdt {
            val descriptors = panel.descriptor!!.getAttributesDescriptors(panel).map { it.name }
            for (attribute in panel.attributes.filter(XamlDesign::recognizes)) {
                assertTrue(attribute.name, attribute.name in descriptors)
                assertNotNull(attribute.descriptor?.declaration)
            }
        }
    }

    fun testTemplateDataTypeAndNamesDoNotLeakAcrossScopes() {
        val file = configure("""<Button x:Name="Outer"/>
            <DataTemplate x:DataType="local:Person"><Panel><Button x:Name="Same"/><Button Content="{x:Bind name}" Width="{Binding Path=width, ElementName=Same}"/></Panel></DataTemplate>
            <DataTemplate x:DataType="local:Person"><Panel><Button x:Name="Same"/><Button Content="{x:Bind name}"/></Panel></DataTemplate>""".trimIndent())
        val templates = file.rootTag!!.findSubTags("DataTemplate")
        val panel = templates[0].subTags.single()
        val names = WinUIXamlScopes.namedElements(panel.subTags[1])
        assertEquals(listOf("Same"), names.map { it.first })
        assertEquals(panel.subTags[0], (names.single().second.parent as XmlAttribute).parent)
        val result = analysis(panel.subTags[1].getAttribute("Content")!!.valueElement!!)
        assertEquals("name", (result.sites.single().target as KtNamedDeclaration).name)
        val binding = analysis(panel.subTags[1].getAttribute("Width")!!.valueElement!!)
        assertEquals(names.single().second, binding.sites.first { it.name == "Same" }.target)
        assertEquals("width", (binding.sites.first { it.name == "width" }.target as KtNamedDeclaration).name)
    }

    fun testFunctionArgumentsAndEscapedStringArgumentsPreserveReferenceSpans() {
        val file = configure("""<Button Content="{x:Bind format(model.item)}"/>""")
        val result = analysis(value(file))
        assertEquals(setOf("format", "model", "item"), result.sites.map { it.name }.toSet())
        assertTrue(result.sites.toString(), result.sites.all { it.target != null && it.problem == null })
        for (site in result.sites) assertEquals(site.name, value(file).text.substring(site.range.startOffset, site.range.endOffset))
        val syntaxFile = myFixture.addFileToProject("Arguments.xaml", """<Button xmlns:x="${WinUIXamlCatalog.XAML}" Content="{x:Bind format(&quot;literal,ElementName=Wrong&quot;, model.item), Mode=OneWay}"/>""") as XmlFile
        val syntax = WinUIXamlBindingSyntax.parse(value(syntaxFile))!!
        assertTrue(syntax.toString(), syntax.complete)
        assertNull(syntax.elementName)
        assertEquals(2, syntax.expression!!.arguments.size)
        assertEquals("item", syntax.expression.arguments[1].token!!.text)
    }

    fun testFindUsagesAndNativeKotlinRenameUpdateOnlyResolvedCompiledPaths() {
        val file = configure("""<Button Content="{x:Bind model.item.name}"/><Button Content="{Binding model.item.name}"/>""")
        val consumer = myFixture.addFileToProject("Consumer.kt", "package sample\nfun read(page: Page) = page.model.item.name")
        val target = analysis(value(file)).sites.first { it.name == "model" }.target as KtProperty
        val references = allowAnalysisOnEdt { ReferencesSearch.search(target).findAll() }
        assertTrue(references.toString(), references.any { it.element.containingFile == file })
        assertTrue(references.toString(), references.any { it.element.containingFile == consumer })
        allowAnalysisOnEdt { RenameProcessor(project, target, "viewModel", false, false).run() }
        assertTrue(file.text, file.text.contains("{x:Bind viewModel.item.name}"))
        assertTrue(file.text, file.text.contains("{Binding model.item.name}"))
        assertTrue(consumer.text, consumer.text.contains("page.viewModel.item.name"))
    }

    fun testPrivateProjectedPropertyUsagesAndRenameIncludeUppercaseXamlSpelling() {
        val file = configure("""<Button Content="{x:Bind Model.item.name}"/><Button Content="{Binding Model.item.name}"/>""")
        val target = analysis(value(file)).sites.first { it.name == "Model" }.target as KtProperty
        com.intellij.openapi.command.WriteCommandAction.runWriteCommandAction(project) {
            target.addModifierKeyword(org.jetbrains.kotlin.lexer.KtTokens.PRIVATE_KEYWORD)
        }
        val references = allowAnalysisOnEdt { ReferencesSearch.search(target).findAll() }
        assertEquals(references.toString(), 1, references.count { it.element.containingFile == file })
        val renames = linkedMapOf<com.intellij.psi.PsiElement, String>(target to "viewModel")
        // Native preparation is on EDT and must not invoke Kotlin analysis.
        WinUIXamlKotlinRenameProcessor().prepareRenaming(target, "viewModel", renames)
        assertEquals(2, renames.size)
        allowAnalysisOnEdt { RenameProcessor(project, target, "viewModel", false, false).run() }
        assertTrue(file.text, file.text.contains("{x:Bind ViewModel.item.name}"))
        assertTrue(file.text, file.text.contains("{Binding Model.item.name}"))
    }

    fun testStaticCastIndexerAttachedAndBindBackReferencesUseTheCompilerLookupShape() {
        val file = configure("""<Button Content="{x:Bind local:Tools.selected.name}"/><Button Content="{x:Bind items[0].name}"/>
            <Button Content="{x:Bind ((local:Person)model.item).name}"/><Button Content="{x:Bind model.item.(local:Tools.Label)}"/>
            <Button Content="{x:Bind model.item.name, BindBack=format}"/>""".trimIndent())
        val values = PsiTreeUtil.findChildrenOfType(file, XmlAttribute::class.java).filter { it.localName == "Content" }.map { it.valueElement!! }
        for (item in values) {
            val result = analysis(item)
            assertTrue(result.toString(), result.sites.all { it.target != null && it.problem == null })
            for (site in result.sites) assertEquals(site.name, item.text.substring(site.range.startOffset, site.range.endOffset))
        }
        assertEquals("GetLabel", (analysis(values[3]).sites.last().target as KtNamedDeclaration).name)
    }

    fun testTemplateNameRenameUsesNativeUsagesAndPreservesTheOtherTemplate() {
        val file = configure("""<DataTemplate x:DataType="local:Person"><Panel><Button x:Name="Same"/><Button Content="{Binding ElementName=Same}"/></Panel></DataTemplate>
            <DataTemplate x:DataType="local:Person"><Panel><Button x:Name="Same"/><Button Content="{Binding ElementName=Same}"/></Panel></DataTemplate>""".trimIndent())
        val first = file.rootTag!!.findSubTags("DataTemplate")[0]
        val definition = first.subTags[0].subTags[0].getAttribute("Name", WinUIXamlCatalog.XAML)!!.valueElement!!
        val refs = allowAnalysisOnEdt { ReferencesSearch.search(definition).findAll() }
        assertEquals(refs.toString(), 1, refs.size)
        allowAnalysisOnEdt { RenameProcessor(project, definition, "Renamed", false, false).run() }
        assertTrue(first.text, first.text.contains("x:Name=\"Renamed\"") && first.text.contains("ElementName=Renamed"))
        val second = file.rootTag!!.findSubTags("DataTemplate")[1]
        assertTrue(second.text, second.text.contains("x:Name=\"Same\"") && second.text.contains("ElementName=Same"))
    }

    fun testDesignerNameRenameUpdatesScopedReferencesAndRejectsReferencedReset() {
        val file = configure("""<Button x:Name="Greeting"/><Button Content="{Binding ElementName=Greeting}"/>""")
        val tag = file.rootTag!!.subTags.first()
        fun selection() = io.github.composefluent.winrt.ide.preview.DesignerSelection(
            com.intellij.psi.SmartPointerManager.createPointer(tag), tag.text,
            listOf(io.github.composefluent.winrt.ide.preview.DesignerProperty("Name", "String",
                tag.getAttributeValue("Name", WinUIXamlCatalog.XAML), emptyList(), true, false)),
            io.github.composefluent.winrt.runtime.WinUIXamlVisualBounds(0.0, 0.0, 100.0, 40.0), "Panel", emptyMap())
        allowAnalysisOnEdt {
            assertTrue(runCatching { io.github.composefluent.winrt.ide.preview.WinUIXamlDesignerEditing.apply(
                project, selection(), mapOf("Name" to null), "Reset Name") }.isFailure)
            io.github.composefluent.winrt.ide.preview.WinUIXamlDesignerEditing.apply(
                project, selection(), mapOf("Name" to "Renamed"), "Rename Name")
        }
        assertTrue(file.text, file.text.contains("x:Name=\"Renamed\""))
        assertTrue(file.text, file.text.contains("ElementName=Renamed"))
        assertNull(tag.getAttribute("Name"))
        val other = file.rootTag!!.subTags[1]
        val unnamed = selection().copy(pointer = com.intellij.psi.SmartPointerManager.createPointer(other),
            text = other.text, properties = selection().properties.map { it.copy(value = null) })
        allowAnalysisOnEdt {
            assertTrue(runCatching { io.github.composefluent.winrt.ide.preview.WinUIXamlDesignerEditing.apply(
                project, unnamed, mapOf("Name" to "Renamed"), "Name element") }.isFailure)
        }
        assertNull(other.getAttributeValue("Name", WinUIXamlCatalog.XAML))
    }

    fun testStateRenameUpdatesOnlyTransitionsInItsGroup() {
        val file = configure("""<VisualStateManager.VisualStateGroups>
          <VisualStateGroup x:Name="First"><VisualState x:Name="Normal"/><VisualState x:Name="Pressed"/>
            <VisualStateGroup.Transitions><VisualTransition From="Normal" To="Pressed"/><VisualTransition To="Normal"/></VisualStateGroup.Transitions>
          </VisualStateGroup>
          <VisualStateGroup x:Name="Second"><VisualState x:Name="Normal"/>
            <VisualStateGroup.Transitions><VisualTransition To="Normal"/></VisualStateGroup.Transitions>
          </VisualStateGroup>
        </VisualStateManager.VisualStateGroups>""")
        val groups = file.rootTag!!.subTags.single().subTags
        val definition = groups[0].subTags[0].getAttribute("Name", WinUIXamlCatalog.XAML)!!.valueElement!!
        val refs = allowAnalysisOnEdt { ReferencesSearch.search(definition).findAll() }
        assertEquals(refs.toString(), 2, refs.size)
        allowAnalysisOnEdt { RenameProcessor(project, definition, "Resting", false, false).run() }
        assertTrue(groups[0].text, groups[0].text.contains("From=\"Resting\"") && groups[0].text.contains("To=\"Resting\""))
        assertTrue(groups[1].text, groups[1].text.contains("x:Name=\"Normal\"") && groups[1].text.contains("To=\"Normal\""))
    }

    override fun tearDown() {
        try {
            directory?.let { root ->
                project.service<WinRTProjectService>().replaceBuildModels(root.toString(), emptyList())
                check(root.toRealPath().parent == Path.of(System.getProperty("java.io.tmpdir")).toRealPath())
                check(root.fileName.toString().startsWith("winrt-ide-bindings-"))
                FileUtil.delete(root.toFile())
            }
        } finally { super.tearDown() }
    }
}
