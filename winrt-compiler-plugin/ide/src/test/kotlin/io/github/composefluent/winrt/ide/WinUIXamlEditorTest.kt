package io.github.composefluent.winrt.ide

import com.intellij.codeInsight.completion.CompletionType
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.components.service
import com.intellij.openapi.util.io.FileUtil
import com.intellij.psi.PsiReferenceService
import com.intellij.psi.xml.XmlFile
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import io.github.composefluent.winrt.ide.gradle.WinRTModuleData
import io.github.composefluent.winrt.ide.gradle.WinUIXamlCompilationData
import io.github.composefluent.winrt.ide.project.WinRTProjectService
import io.github.composefluent.winrt.ide.xaml.*
import io.github.composefluent.winrt.metadata.*
import kotlinx.serialization.json.*
import org.jetbrains.kotlin.psi.KtClass
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.analysis.api.permissions.KaAllowAnalysisOnEdt
import org.jetbrains.kotlin.analysis.api.permissions.allowAnalysisOnEdt
import com.intellij.psi.search.searches.ReferencesSearch
import com.intellij.refactoring.rename.RenameProcessor
import java.nio.file.Files
import java.nio.file.Path

/** Uses the real XML completion/PSI pipeline and the existing WinMD writer/loader. */
@OptIn(KaAllowAnalysisOnEdt::class)
class WinUIXamlEditorTest : BasePlatformTestCase() {
    fun testConditionalNamespacePredicates() {
        for (query in listOf("IsApiContractPresent(A.B,1)", "IsApiContractNotPresent(A.B,2,0)",
            "IsTypePresent(A.B)", "IsTypeNotPresent(A.B)", "IsPropertyPresent(A.B,Value)",
            "IsEventPresent(A.B,Clicked)", "IsMethodPresent(A.B,Run,2)", "IsEnumNamedValuePresent(A.B,On)")) {
            assertNull(query, XamlCondition.problem(query))
            assertEquals(listOf("sample"), WinUIXamlCatalog.namespaces("using:sample?$query"))
        }
        for (query in listOf("IsUnknown(A)", "IsMethodPresent(A)", "IsApiContractPresent(A,x)", "IsTypePresent()"))
            assertNotNull(query, XamlCondition.problem(query))
        myFixture.configureByText("Conditional.xaml", """<Grid xmlns:local="using:sample?IsType<caret>"/>""")
        val variants = allowAnalysisOnEdt { myFixture.completeBasic().orEmpty().map { it.lookupString } }
        assertTrue(variants.toString(), variants.containsAll(listOf("IsTypePresent", "IsTypeNotPresent")))
    }

    fun testUidResourcesAcrossLanguages() {
        val resources = listOf("en-US", "fr-FR").map { language ->
            myFixture.addFileToProject("Strings/$language/Labels.resw",
                """<root><data name="Foo.Text"/><data name="Foo.ToolTip"/><data name="Food.Text"/></root>""")
        }
        myFixture.configureByText("Complete.xaml",
            """<Grid xmlns:x="http://schemas.microsoft.com/winfx/2006/xaml" x:Uid="Fo<caret>"/>""")
        val variants = allowAnalysisOnEdt { myFixture.completeBasic().orEmpty().map { it.lookupString } }
        assertTrue(variants.toString(), variants.containsAll(listOf("Foo", "Food")))
        val file = myFixture.configureByText("Uid.xaml",
            """<Grid xmlns:x="http://schemas.microsoft.com/winfx/2006/xaml" x:Uid="Foo"/>""") as XmlFile
        val uid = file.rootTag!!.getAttribute("x:Uid")!!.valueElement!!
        val refs = io.github.composefluent.winrt.ide.resources.WinRTResourceReferences
        assertEquals(4, refs.reference(uid)!!.multiResolve(false).size)
        assertEquals(setOf("Foo", "Food"), refs.uidEntries(file).map { it.value.substringBefore('.') }.toSet())
        allowAnalysisOnEdt { RenameProcessor(project, uid, "Heading", false, false).run() }
        assertTrue(file.text.contains("Heading"))
        for (resource in resources) {
            assertTrue(resource.text, resource.text.contains("Heading.Text") && resource.text.contains("Heading.ToolTip"))
            assertTrue(resource.text.contains("Food.Text"))
        }
    }

    private var root: Path? = null

    fun testSdkNamesAreNotRejectedBeforeMetadataButUnknownNamesRemainErrorsAfterLoading() {
        val waiting = myFixture.configureByText("Waiting.xaml", """
            <Grid xmlns="http://schemas.microsoft.com/winfx/2006/xaml/presentation" Width="42">
                <Grid.RowDefinitions/>
                <NotAnSdkControl/>
            </Grid>
        """.trimIndent()) as XmlFile
        assertNull(project.service<WinUIXamlCatalogService>().forFile(waiting.virtualFile.path))
        allowAnalysisOnEdt {
            val tag = waiting.rootTag!!
            assertNotNull(tag.descriptor!!.declaration)
            assertNotNull(tag.subTags.first().descriptor!!.declaration)
            assertNotNull(tag.descriptor!!.getAttributeDescriptor("Width", tag)!!.declaration)
        }
        val ready = configure("""
            <Grid xmlns="http://schemas.microsoft.com/winfx/2006/xaml/presentation" UnknownProperty="42">
                <Grid.RowDefinitions/>
                <NotAnSdkControl/>
            </Grid>
        """.trimIndent())
        allowAnalysisOnEdt {
            val tag = ready.rootTag!!
            assertNotNull(tag.subTags.first().descriptor!!.declaration)
            assertNull("Loaded metadata must still reject unknown SDK types", tag.subTags.last().descriptor!!.declaration)
            assertNull("Loaded metadata must still reject unknown properties",
                tag.descriptor!!.getAttributeDescriptor("UnknownProperty", tag)!!.declaration)
        }
    }

    private fun configure(markup: String, minimum: String? = null): XmlFile {
        myFixture.addFileToProject("Shell.kt", "package sample\nclass Shell { val reservedHandler = 0; fun legacy(sender: Any?, args: RoutedEventArgs?) {}; fun onClick(sender: Any, args: Any) {} }")
        myFixture.addFileToProject("Widget.kt", """
            package sample
            open class WidgetBase {
                var inherited: String = ""
                companion object { val inheritedProperty = microsoft.ui.xaml.DependencyProperty() }
            }
            class Widget : WidgetBase() {
                var Label: String = ""
                var frame: String = ""
                companion object {
                    val frameProperty = microsoft.ui.xaml.DependencyProperty.register()
                    val LabelProperty: String = "Not a dependency property"
                    val rowProperty = microsoft.ui.xaml.DependencyProperty()
                    fun GetRow(target: Any): Int = 0
                    fun SetRow(target: Any, value: Int) {}
                }
            }
        """.trimIndent())
        myFixture.addFileToProject("DependencyProperty.kt", "package microsoft.ui.xaml\nclass DependencyProperty { companion object { fun register() = DependencyProperty() } }")
        val file = myFixture.configureByText("Shell.xaml", markup) as XmlFile
        val directory = Files.createTempDirectory("winrt-ide-editor-").also { root = it }
        val metadata = directory.resolve("Controls.winmd")
        // Corresponds to cswinrt's normalized type/member view. No IDE-only
        // fake control registry is used to make XML completion pass.
        WinRTPortableExecutableMetadataWriter.writeXamlSchemaWinmd("Controls", listOf(
            WinUIXamlApplicationTypeDescriptor("Microsoft.UI.Xaml.Controls.Control"),
            WinUIXamlApplicationTypeDescriptor("Microsoft.UI.Xaml.Controls.Button", "Microsoft.UI.Xaml.Controls.Control"),
            WinUIXamlApplicationTypeDescriptor("Microsoft.UI.Xaml.Controls.Grid", "Microsoft.UI.Xaml.Controls.Control"),
            WinUIXamlApplicationTypeDescriptor("Microsoft.UI.Xaml.Window"),
            WinUIXamlApplicationTypeDescriptor("Microsoft.UI.Xaml.Media.SystemBackdrop"),
            WinUIXamlApplicationTypeDescriptor("Microsoft.UI.Xaml.Visibility", enumEntries = listOf("Visible", "Collapsed")),
        ), mapOf(
            "Microsoft.UI.Xaml.Controls.Control" to WinUIXamlApplicationTypeMembers(properties = listOf(
                WinUIXamlApplicationProperty("Width", WinRTTypeRef.named("Double")),
                WinUIXamlApplicationProperty("Visibility", WinRTTypeRef.named("Microsoft.UI.Xaml.Visibility")),
            )),
            "Microsoft.UI.Xaml.Controls.Button" to WinUIXamlApplicationTypeMembers(
                properties = listOf(WinUIXamlApplicationProperty("Content", WinRTTypeRef.named("String"))),
                events = listOf(WinUIXamlApplicationEvent("Click", WinRTTypeRef.named("Sample.ClickHandler"))),
            ),
            "Microsoft.UI.Xaml.Controls.Grid" to WinUIXamlApplicationTypeMembers(properties = listOf(
                WinUIXamlApplicationProperty("RowDefinitions", WinRTTypeRef.named("String")),
            )),
            "Microsoft.UI.Xaml.Window" to WinUIXamlApplicationTypeMembers(properties = listOf(
                WinUIXamlApplicationProperty("SystemBackdrop", WinRTTypeRef.named("Microsoft.UI.Xaml.Media.SystemBackdrop")),
                WinUIXamlApplicationProperty("Title", WinRTTypeRef.named("String")),
            )),
        ), metadata, mapOf("Sample.ClickHandler" to "Sample", "Windows.Foundation.EventRegistrationToken" to "Windows.Foundation.FoundationContract"))
        val input = directory.resolve("input.json")
        Files.writeString(input, buildJsonObject { put("ReferenceAssemblies", buildJsonArray {
            add(buildJsonObject { put("FullPath", metadata.toString()) })
        }) }.toString())
        val sourceRoot = file.originalFile.virtualFile.parent.path
        project.service<WinRTProjectService>().replaceBuildModels(directory.toString(), listOf(
            WinRTModuleData(":", directory.toString(), directory.resolve("build").toString(), "2.4.0", "",
                listOf(io.github.composefluent.winrt.ide.gradle.WinRTSourceSetData("main", listOf(sourceRoot),
                    emptyList(), emptyList(), compilerMinimumWindowsVersion = minimum)), emptyList(), emptyList(), emptyList(), listOf(
                    WinUIXamlCompilationData("analyzeWinRTXaml", listOf(sourceRoot), directory.resolve("declarations.json").toString(), input.toString(), "", ""),
                )),
        ))
        val catalogs = project.service<WinUIXamlCatalogService>()
        PlatformTestUtil.waitWithEventsDispatching("WinMD catalog", { catalogs.forFile(file.originalFile.virtualFile.path) != null }, 10)
        val resources = project.service<io.github.composefluent.winrt.ide.resources.WinRTResourceIndex>()
        PlatformTestUtil.waitWithEventsDispatching("Resource index initialized", {
            resources.forFile(file.originalFile.virtualFile.path)?.module?.projectDirectory == directory.toString()
        }, 10)
        val snapshots = project.service<io.github.composefluent.winrt.ide.analysis.WinUIXamlSnapshotService>()
        PlatformTestUtil.waitWithEventsDispatching("XAML analysis input initialized", {
            snapshots.currentText(directory.resolve("declarations.json").toString()) != null
        }, 10)
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
        return file
    }

    private fun contracts(content: String): XmlFile {
        val file = configure("""
            <ControlTemplate xmlns="${WinUIXamlCatalog.PRESENTATION}" xmlns:x="${WinUIXamlCatalog.XAML}"
                xmlns:local="using:Demo" TargetType="Button">$content</ControlTemplate>
        """.trimIndent())
        fun contract(name: String, vararg args: String) = WinRTCustomAttributeDefinition(
            "Microsoft.UI.Xaml.${name}Attribute", args.map { WinRTCustomAttributeValue.StringValue(it) })
        val ns = "Microsoft.UI.Xaml.Controls"
        val base = WinRTTypeDefinition(ns, "Control", WinRTTypeKind.RuntimeClass, customAttributes = listOf(
            contract("TemplatePart", "PART_Content", "$ns.Grid"),
            contract("TemplateVisualState", "Normal", "Common"),
            contract("TemplateVisualState", "Disabled", "Common"),
            contract("TemplateVisualState", "Focused", "Focus"),
            contract("StyleTypedProperty", "ItemContainerStyle", "$ns.Grid")))
        val button = WinRTTypeDefinition(ns, "Button", WinRTTypeKind.RuntimeClass, baseTypeName = base.qualifiedName,
            properties = listOf(WinRTPropertyDefinition("Content", "String", getterMethodName = "get_Content",
                setterMethodName = "put_Content")))
        val grid = WinRTTypeDefinition(ns, "Grid", WinRTTypeKind.RuntimeClass)
        val extension = WinRTTypeDefinition("Demo", "MakeExtension", WinRTTypeKind.RuntimeClass,
            customAttributes = listOf(contract("Markup.MarkupExtensionReturnType", "$ns.Grid")))
        val label = extension.copy(name = "LabelExtension", customAttributes = listOf(
            contract("Markup.MarkupExtensionReturnType", "System.String")))
        val model = WinRTMetadataModel(listOf(WinRTNamespace(ns, listOf(base, button, grid)),
            WinRTNamespace("Demo", listOf(extension, label))))
        Files.writeString(root!!.resolve("Controls.xml"), """
            <doc><members><member name="T:$ns.Button"><summary>Push &amp; release</summary></member>
            <member name="P:$ns.Button.Content"><summary>Button label</summary></member></members></doc>
        """.trimIndent())
        val catalog = WinUIXamlCatalog(model, WinRTXmlDocumentation.load(listOf(root!!.resolve("Controls.winmd"))))
        project.service<WinUIXamlCatalogService>().publish(mapOf(root!!.resolve("input.json").toString() to catalog))
        return file
    }

    fun testTemplateContractWarningsAndDocumentation() {
        val file = contracts("""
            <Button x:Name="PART_Content" Content="{local:Make}">
              <Button.ItemContainerStyle><Style TargetType="Button"/></Button.ItemContainerStyle>
            </Button>
        """.trimIndent())
        val button = file.rootTag!!.subTags.single()
        val provider = WinUIXamlDocumentationProvider()
        val catalog = WinUIXamlSymbols.catalog(file)!!
        val content = button.getAttribute("Content")!!
        assertEquals("LabelExtension", catalog.contractSuggestions(content, "{local:").single().first)
        val target = provider.getCustomDocumentationElement(myFixture.editor, file, content.valueElement, content.textOffset)
        assertEquals(content, target)
        val docs = provider.generateDoc(button.getAttribute("x:Name")!!, null).orEmpty()
        assertTrue(docs, "Push &amp; release" in docs && "PART_Content" in docs && "Focused" in docs && "ItemContainerStyle" in docs)
        assertTrue(provider.generateDoc(button.getAttribute("Content")!!, null).orEmpty().contains("Button label"))
        val messages = allowAnalysisOnEdt { myFixture.doHighlighting() }.mapNotNull { it.description }
        for (prefix in listOf("PART_Content requires", "Button requires", "{local:Make} requires"))
            assertTrue(messages.toString(), messages.any { it.startsWith(prefix) })
    }

    fun testStandardStatesAreFilteredByGroup() {
        contracts("""<VisualStateGroup x:Name="Common"><VisualState x:Name="<caret>"/></VisualStateGroup>""")
        allowAnalysisOnEdt { myFixture.complete(CompletionType.BASIC) }
        val names = myFixture.lookupElementStrings.orEmpty()
        assertTrue(names.toString(), "Normal" in names && "Disabled" in names && "Focused" !in names)
    }

    fun testTemplatePartAndSetterStyleSuggestions() {
        val file = contracts("""
            <Grid x:Name="PART_Content"/>
            <Style TargetType="Button"><Setter Property="ItemContainerStyle">
                <Setter.Value><Style TargetType="Grid"/></Setter.Value>
            </Setter></Style>
        """.trimIndent())
        val catalog = WinUIXamlSymbols.catalog(file)!!
        val part = file.rootTag!!.subTags.first().getAttribute("x:Name")!!
        val style = file.rootTag!!.subTags.last().subTags.single().subTags.single().subTags.single().getAttribute("TargetType")!!
        assertEquals("PART_Content", catalog.contractSuggestions(part, "").single().first)
        assertEquals("Grid", catalog.contractSuggestions(style, "").single().first)
        assertNull(catalog.contractWarning(part))
        assertNull(catalog.contractWarning(style))
    }

    private fun versioned(markup: String, minimum: String = "10.0.19041.0"): XmlFile {
        val file = configure(markup, minimum)
        val contract = WinRTCustomAttributeDefinition("Windows.Foundation.Metadata.ContractVersionAttribute",
            listOf(WinRTCustomAttributeValue.StringValue("Windows.Foundation.UniversalApiContract"),
                WinRTCustomAttributeValue.IntegralValue(14L shl 16)))
        val ns = "Microsoft.UI.Xaml.Controls"
        val button = WinRTTypeDefinition(ns, "Button", WinRTTypeKind.RuntimeClass,
            customAttributes = listOf(contract),
            properties = listOf(WinRTPropertyDefinition("Content", "String", customAttributes = listOf(contract))),
            events = listOf(WinRTEventDefinition("Click", "Sample.ClickHandler", customAttributes = listOf(contract))))
        val target = WinRTParameterDefinition("element", "Object")
        val grid = WinRTTypeDefinition(ns, "Grid", WinRTTypeKind.RuntimeClass, methods = listOf(
            WinRTMethodDefinition("GetRow", "Int32", listOf(target), isStatic = true),
            WinRTMethodDefinition("SetRow", "Void", listOf(target, WinRTParameterDefinition("value", "Int32")),
                isStatic = true, customAttributes = listOf(contract)),
        ))
        val catalog = WinUIXamlCatalog(WinRTMetadataModel(listOf(WinRTNamespace(ns, listOf(button, grid)))))
        project.service<WinUIXamlCatalogService>().publish(mapOf(root!!.resolve("input.json").toString() to catalog))
        return file
    }

    fun testAnimationFixAndPropertyMetadata() {
        val file = configure("""
            <Grid xmlns="${WinUIXamlCatalog.PRESENTATION}" xmlns:x="${WinUIXamlCatalog.XAML}">
              <Button x:Name="item" Opacity="0.5"/>
              <DoubleAnimation Storyboard.TargetName="item" Storyboard.TargetProperty="Width"/>
              <DoubleAnimation Storyboard.TargetName="item" Storyboard.TargetProperty="Opacity"/>
              <DoubleAnimation Storyboard.TargetName="missing" Storyboard.TargetProperty="Width"/>
              <DoubleAnimation Storyboard.TargetProperty="(Button.Width)" EnableDependentAnimation="True"/>
              <PointAnimation Storyboard.TargetProperty="(Button.Transform).(Button.X)"/>
              <ColorAnimation Storyboard.TargetProperty="(Unknown.Width)"/>
              <DoubleAnimationUsingKeyFrames Storyboard.TargetProperty="(Button.Width)"/>
            </Grid>
        """.trimIndent())
        val ns = "Microsoft.UI.Xaml.Controls"
        val animation = "Microsoft.UI.Xaml.Media.Animation"
        val button = WinRTTypeDefinition(ns, "Button", WinRTTypeKind.RuntimeClass,
            availability = WinRTAvailabilityMetadata(marshalingBehavior = 1L),
            methods = listOf(WinRTMethodDefinition("get_OpacityProperty", "DependencyProperty", isStatic = true,
                customAttributes = listOf(WinRTCustomAttributeDefinition("$animation.IndependentlyAnimatableAttribute")))),
            properties = listOf(
                WinRTPropertyDefinition("Opacity", "Double", setterMethodName = "put_Opacity", customAttributes = listOf(
                    WinRTCustomAttributeDefinition("Windows.Foundation.Metadata.VariantAttribute"),
                    WinRTCustomAttributeDefinition("Microsoft.UI.Xaml.CustomAttributes.MUXPropertyDefaultValueAttribute",
                        listOf(WinRTCustomAttributeValue.StringValue("1.0f"))))),
                WinRTPropertyDefinition("Width", "Double", setterMethodName = "put_Width"),
                WinRTPropertyDefinition("Transform", "Button"),
                WinRTPropertyDefinition("X", "Double", customAttributes = listOf(
                    WinRTCustomAttributeDefinition("$animation.ConditionallyIndependentlyAnimatableAttribute")))))
        val catalog = WinUIXamlCatalog(WinRTMetadataModel(listOf(WinRTNamespace(ns, listOf(button)))))
        project.service<WinUIXamlCatalogService>().publish(mapOf(root!!.resolve("input.json").toString() to catalog))
        val tags = file.rootTag!!.subTags
        val doc = WinUIXamlDocumentationProvider().generateDoc(tags.first().getAttribute("Opacity")!!, null).orEmpty()
        for (note in listOf("Independently animatable", "Default value", "1.0", "PropertyValue", "MarshalingBehavior.None"))
            assertTrue(doc, note in doc)
        val properties = io.github.composefluent.winrt.ide.preview.WinUIXamlDesignerEditing.properties(tags.first(), catalog)
        assertEquals("1.0", properties.single { it.name == "Opacity" }.defaultValue)
        myFixture.editor.caretModel.moveToOffset(tags[1].getAttribute("Storyboard.TargetProperty")!!.valueElement!!.textOffset + 1)
        allowAnalysisOnEdt {
            fun warnings() = myFixture.doHighlighting().count { it.description?.startsWith("This dependent animation") == true }
            assertEquals(2, warnings())
            myFixture.launchAction(myFixture.findSingleIntention("Set EnableDependentAnimation to True"))
            assertEquals("True", file.rootTag!!.subTags[1].getAttributeValue("EnableDependentAnimation"))
            assertEquals(1, warnings())
        }
    }

    fun testMigratedPropertyAndIntegerRange() {
        val ns = "Microsoft.UI.Xaml.Controls"
        configure("""<Button xmlns="${WinUIXamlCatalog.PRESENTATION}" Level="9" Limit="4" Dynamic="{Binding Level}"/>""",
            "10.0.19041.0")
        fun number(n: Long) = WinRTCustomAttributeValue.IntegralValue(n)
        fun contract(kind: String, name: String, major: Long) = WinRTCustomAttributeDefinition(
            "Windows.Foundation.Metadata.${kind}Attribute",
            listOf(WinRTCustomAttributeValue.StringValue("Windows.Foundation.$name"), number(major shl 16)))
        val attributes = listOf(contract("ContractVersion", "UniversalApiContract", 14),
            contract("PreviousContractVersion", "FoundationContract", 1),
            WinRTCustomAttributeDefinition("Windows.Foundation.Metadata.RangeAttribute", listOf(number(-1), number(4))))
        val button = WinRTTypeDefinition(ns, "Button", WinRTTypeKind.RuntimeClass,
            properties = listOf("Level", "Limit", "Dynamic").map {
                WinRTPropertyDefinition(it, "Int", setterMethodName = "put_$it", customAttributes = attributes)
            })
        val catalog = WinUIXamlCatalog(WinRTMetadataModel(listOf(WinRTNamespace(ns, listOf(button)))))
        project.service<WinUIXamlCatalogService>().publish(mapOf(root!!.resolve("input.json").toString() to catalog))
        assertEquals(0, versionWarnings().size)
        val warnings = allowAnalysisOnEdt { myFixture.doHighlighting() }.mapNotNull { it.description }
        assertEquals(warnings.toString(), 1, warnings.count { it.startsWith("WinRT value 9") })
    }

    private fun versionWarnings() = allowAnalysisOnEdt {
        myFixture.doHighlighting().filter { it.description?.startsWith("Requires Windows 10.0.22000.0") == true }
    }

    fun testConditionalPropertyFixAndElementWarning() {
        val file = versioned("""<Button xmlns="${WinUIXamlCatalog.PRESENTATION}" Con<caret>tent="next" Click="test"/>""")
        assertEquals(3, versionWarnings().size)
        val fix = allowAnalysisOnEdt { myFixture.findSingleIntention("Guard with IsApiContractPresent(Windows.Foundation.UniversalApiContract,14)") }
        myFixture.launchAction(fix)
        assertTrue(file.text, file.text.contains("contract:Content="))
        assertTrue(file.text, file.text.contains("mc:Ignorable=\"contract\""))
        assertEquals(2, versionWarnings().size)
    }

    fun testConditionalElementFixGuardsMembers() {
        val file = versioned("""<But<caret>ton xmlns="${WinUIXamlCatalog.PRESENTATION}" Content="next"></Button>""")
        assertEquals(2, versionWarnings().size)
        myFixture.launchAction(allowAnalysisOnEdt { myFixture.findSingleIntention("Guard with IsApiContractPresent(Windows.Foundation.UniversalApiContract,14)") })
        assertTrue(file.text, file.text.contains("</contract:Button>"))
        assertTrue(versionWarnings().isEmpty())
    }

    fun testSufficientMinimum() {
        versioned("""<Button xmlns="${WinUIXamlCatalog.PRESENTATION}" Content="next"/>""", "10.0.22000.0")
        assertTrue(versionWarnings().isEmpty())
    }

    fun testAttachedSetterAndWeakGuard() {
        val uri = WinUIXamlCatalog.PRESENTATION
        val file = versioned("""<Grid xmlns="$uri" xmlns:contract="$uri?IsApiContractPresent(Windows.Foundation.UniversalApiContract,10)" Grid.R<caret>ow="2"/>""")
        assertEquals(1, versionWarnings().size)
        myFixture.launchAction(allowAnalysisOnEdt { myFixture.findSingleIntention("Guard with IsApiContractPresent(Windows.Foundation.UniversalApiContract,14)") })
        assertTrue(file.text, "contract1:Grid.Row" in file.text)
        assertTrue(versionWarnings().isEmpty())
    }

    fun testAlreadyConditional() {
        val uri = WinUIXamlCatalog.PRESENTATION
        versioned("""<v:Button xmlns:v="$uri?IsTypePresent(Microsoft.UI.Xaml.Controls.Button)" xmlns:p="$uri?IsPropertyPresent(Microsoft.UI.Xaml.Controls.Button,Content)" p:Content="next"/>""")
        assertTrue(versionWarnings().isEmpty())
    }

    fun testEventArgsSignatureFix() {
        val file = configure("""<Button xmlns="${WinUIXamlCatalog.PRESENTATION}" xmlns:x="${WinUIXamlCatalog.XAML}" x:Class="sample.Shell" Click="leg<caret>acy"/>""")
        projectedClickDelegate()
        myFixture.launchAction(allowAnalysisOnEdt { myFixture.findSingleIntention("Make event arguments non-null") })
        val owner = WinUIXamlSymbols.ownerClass(file.rootTag!!)!!
        assertTrue(owner.text, owner.text.contains("legacy(sender: Any?, args: RoutedEventArgs)"))
        assertNull(allowAnalysisOnEdt { WinUIXamlEventAnalysis.forAttribute(file.rootTag!!.getAttribute("Click")!!)!!.problem("legacy") })
    }

    fun testRegisteredPropertyGutterResolvesOnlyItsUsages() {
        val file = configure("""<local:Widget xmlns:local="using:sample" Frame="a" Label="b"/>""")
        val frame = file.rootTag!!.getAttribute("Frame")!!
        allowAnalysisOnEdt {
            val dp = WinUIXamlAttributeAnalysis.forAttribute(frame)!!.dependencyProperty as org.jetbrains.kotlin.psi.KtProperty
            assertEquals(setOf(frame.nameElement), WinUIXamlRelatedMarker().propertyTargets(dp))
        }
    }

    fun testXmlHighlightingAndInheritedMembersComeFromWinmd() {
        val file = configure("""<Button xmlns="${WinUIXamlCatalog.PRESENTATION}" xmlns:x="${WinUIXamlCatalog.XAML}" <caret>/>""")
        assertEquals("WinRT XAML", com.intellij.openapi.fileTypes.FileTypeManager.getInstance().getFileTypeByExtension("xaml").name)
        val names = file.rootTag!!.descriptor!!.getAttributesDescriptors(file.rootTag).map { it.name }.toSet()
        assertTrue(names.toString(), names.containsAll(listOf("Content", "Width", "Click", "Visibility", "x:Name")))
        myFixture.complete(CompletionType.BASIC)
        val variants = myFixture.lookupElementStrings.orEmpty()
        assertTrue(variants.toString(), variants.containsAll(listOf("Content", "Width", "Click")))
    }

    fun testPropertyElementsCompleteFromPropertyNamesAndCamelWordSuffixes() {
        configure("""<Window xmlns="${WinUIXamlCatalog.PRESENTATION}"><Backdrop<caret></Window>""")
        val automatic = com.intellij.codeInsight.CodeInsightSettings.getInstance().AUTOCOMPLETE_ON_CODE_COMPLETION
        com.intellij.codeInsight.CodeInsightSettings.getInstance().AUTOCOMPLETE_ON_CODE_COMPLETION = false
        try {
            val items = allowAnalysisOnEdt { myFixture.complete(CompletionType.BASIC) }.orEmpty()
            val item = items.single { it.lookupString == "Window.SystemBackdrop" }
            myFixture.lookup.currentItem = item
            myFixture.finishLookup('>')
            assertTrue(myFixture.file.text, myFixture.file.text.contains("<Window.SystemBackdrop>"))
            assertTrue(myFixture.file.text, myFixture.file.text.contains("</Window.SystemBackdrop>"))
        } finally { com.intellij.codeInsight.CodeInsightSettings.getInstance().AUTOCOMPLETE_ON_CODE_COMPLETION = automatic }
    }

    fun testPropertyElementsIncludeAllParentTypesInheritedMembersAndCustomProperties() {
        val file = configure("""<Grid xmlns="${WinUIXamlCatalog.PRESENTATION}" xmlns:local="using:sample"><Definitions<caret>></Grid>""")
        val names = allowAnalysisOnEdt { file.rootTag!!.descriptor!!.getElementsDescriptors(file.rootTag).map { it.name } }
        assertTrue(names.toString(), names.containsAll(listOf("Grid.RowDefinitions", "Grid.Width", "Grid.Visibility")))
        assertFalse(names.toString(), "Button.Content" in names || "Grid.Click" in names)
        allowAnalysisOnEdt { myFixture.complete(CompletionType.BASIC) }
        assertTrue(myFixture.file.text, "Grid.RowDefinitions" in myFixture.lookupElementStrings.orEmpty() ||
            myFixture.file.text.contains("<Grid.RowDefinitions>"))
        myFixture.configureByText("Shell.xaml", """<Grid xmlns="${WinUIXamlCatalog.PRESENTATION}" xmlns:local="using:sample"><local:Widget><Inherited<caret>></local:Widget></Grid>""")
        val items = allowAnalysisOnEdt { myFixture.complete(CompletionType.BASIC) }.orEmpty()
        assertTrue(items.joinToString { it.lookupString }, items.any { it.lookupString == "local:Widget.Inherited" } ||
            myFixture.file.text.contains("<local:Widget.Inherited>"))
    }

    fun testQualifiedPropertySuffixesDisplayAndInsertTheFullPropertyElementName() {
        // These are SDK property names, using the same normalized member view
        // consumed by CsWinRT. Backdrop is a typing shortcut for SystemBackdrop.
        configure("""<Window xmlns="${WinUIXamlCatalog.PRESENTATION}"><Window.Backdrop<caret></Window>""")
        val automatic = com.intellij.codeInsight.CodeInsightSettings.getInstance().AUTOCOMPLETE_ON_CODE_COMPLETION
        com.intellij.codeInsight.CodeInsightSettings.getInstance().AUTOCOMPLETE_ON_CODE_COMPLETION = false
        try {
            listOf(
                Triple("Window", "Window.Backdrop", "Window.SystemBackdrop"),
                Triple("Window", "Window.Sys", "Window.SystemBackdrop"),
                Triple("Grid", "Grid.Definitions", "Grid.RowDefinitions"),
            ).forEach { (owner, entered, expected) ->
                myFixture.configureByText("Shell.xaml", """<$owner xmlns="${WinUIXamlCatalog.PRESENTATION}"><$entered<caret></$owner>""")
                val items = allowAnalysisOnEdt { myFixture.complete(CompletionType.BASIC) }.orEmpty()
                val item = items.single { it.lookupString == expected }
                val presentation = com.intellij.codeInsight.lookup.LookupElementPresentation()
                item.renderElement(presentation)
                assertEquals(expected, presentation.itemText)
                if (owner == "Window") assertEquals("SystemBackdrop", presentation.typeText)
                myFixture.lookup.currentItem = item
                myFixture.finishLookup('>')
                assertTrue(myFixture.file.text, myFixture.file.text.contains("<$expected>"))
                assertTrue(myFixture.file.text, myFixture.file.text.contains("</$expected>"))
                assertFalse(myFixture.file.text, myFixture.file.text.contains("<$owner.$expected"))
            }
        } finally { com.intellij.codeInsight.CodeInsightSettings.getInstance().AUTOCOMPLETE_ON_CODE_COMPLETION = automatic }
    }

    fun testProjectedEventValuesAreNotSuggestedAsPropertyElements() {
        // CsWinRT's normalized metadata distinguishes events from properties,
        // even when Kotlin exposes a projected event as a val.
        myFixture.addFileToProject("ProjectedButton.kt", """
            package microsoft.ui.xaml.controls
            class Button {
                val click: Any = Any()
                var customTitle: String = ""
            }
        """.trimIndent())
        val file = configure("""<Button xmlns="${WinUIXamlCatalog.PRESENTATION}"><caret></Button>""")
        val names = allowAnalysisOnEdt { file.rootTag!!.descriptor!!.getElementsDescriptors(file.rootTag).map { it.name } }
        assertTrue(names.toString(), names.containsAll(listOf("Button.Content", "Button.CustomTitle")))
        assertFalse(names.toString(), "Button.Click" in names)
    }

    fun testQualifiedPropertyCompletionAndRootWindowTypeRemainAvailable() {
        configure("""<Window xmlns="${WinUIXamlCatalog.PRESENTATION}"><Window.Sys<caret>></Window>""")
        allowAnalysisOnEdt { myFixture.complete(CompletionType.BASIC) }
        assertTrue(myFixture.file.text, "Window.SystemBackdrop" in myFixture.lookupElementStrings.orEmpty() ||
            myFixture.file.text.contains("<Window.SystemBackdrop>"))
        myFixture.configureByText("Shell.xaml", """<Win<caret> xmlns="${WinUIXamlCatalog.PRESENTATION}"/>""")
        allowAnalysisOnEdt { myFixture.complete(CompletionType.BASIC) }
        assertTrue(myFixture.file.text, "Window" in myFixture.lookupElementStrings.orEmpty() || myFixture.file.text.startsWith("<Window"))
    }

    fun testNativeXmlHighlightingAcceptsXamlNamespacesSdkTypesAndLanguageObjects() {
        configure("""<Button xmlns="${WinUIXamlCatalog.PRESENTATION}" xmlns:x="${WinUIXamlCatalog.XAML}" xmlns:local="using:sample"><local:Widget/><StaticResource x:Key="Alias" ResourceKey="Accent"/><x:String x:Key="Caption">Hello</x:String></Button>""")
        myFixture.enableInspections(com.intellij.codeInsight.daemon.impl.analysis.XmlUnresolvedReferenceInspection())
        val errors = allowAnalysisOnEdt { myFixture.doHighlighting() }.filter {
            it.severity == com.intellij.lang.annotation.HighlightSeverity.ERROR
        }
        assertEmpty(errors.map { it.description })
    }

    fun testUnknownXmlNamespaceAndSdkTagAreStillReported() {
        configure("""<Button xmlns="${WinUIXamlCatalog.PRESENTATION}" xmlns:foreign="urn:unknown-language"><DoesNotExist/><foreign:Missing/></Button>""")
        myFixture.enableInspections(com.intellij.codeInsight.daemon.impl.analysis.XmlUnresolvedReferenceInspection())
        val errors = allowAnalysisOnEdt { myFixture.doHighlighting() }.filter {
            it.severity == com.intellij.lang.annotation.HighlightSeverity.ERROR
        }
        assertTrue(errors.toString(), errors.any { it.description?.contains("DoesNotExist") == true })
        assertTrue(errors.toString(), errors.any { myFixture.file.text.substring(it.startOffset, it.endOffset) == "urn:unknown-language" })
    }

    fun testTagAndEnumCompletionAndCustomTypeNavigation() {
        val file = configure("""<Button xmlns="${WinUIXamlCatalog.PRESENTATION}" xmlns:local="using:sample" Visibility="<caret>"><local:Widget/></Button>""")
        assertEquals(listOf("Visible", "Collapsed"), file.rootTag!!.descriptor!!.getAttributeDescriptor("Visibility", file.rootTag)!!.enumeratedValues!!.toList())
        myFixture.complete(CompletionType.BASIC)
        assertTrue(myFixture.lookupElementStrings.toString(), myFixture.lookupElementStrings.orEmpty().containsAll(listOf("Visible", "Collapsed")))
        val child = file.rootTag!!.subTags.single()
        assertEquals("Widget", (child.descriptor!!.declaration as KtClass).name)
        val descriptors = file.rootTag!!.descriptor!!.getElementsDescriptors(file.rootTag).map { it.name }
        assertTrue(descriptors.toString(), descriptors.containsAll(listOf("Button", "local:Widget")))
    }

    fun testNativeAttributeNavigationAndSemanticColorsIncludeInheritedAndAttachedDependencyProperties() {
        val file = configure("""<Button xmlns="${WinUIXamlCatalog.PRESENTATION}" xmlns:local="using:sample" Content="Hello" Width="240"><local:Widget Label="Normal" Frame="DP" Inherited="Base" local:Widget.Row="1"><local:Widget.Label>Property element</local:Widget.Label></local:Widget></Button>""")
        myFixture.addFileToProject("SdkControls.kt", """
            package microsoft.ui.xaml.controls
            open class Control {
                var width: Double = 0.0
                companion object { val widthProperty = microsoft.ui.xaml.DependencyProperty() }
            }
            class Button : Control() { var content: String = "" }
        """.trimIndent())
        fun targets(attribute: com.intellij.psi.xml.XmlAttribute): List<String?> = allowAnalysisOnEdt {
            val source = attribute.nameElement!!
            WinUIXamlAttributeNavigation().getGotoDeclarationTargets(source, source.textRange.endOffset - 1, myFixture.editor)!!
                .map { (it as org.jetbrains.kotlin.psi.KtNamedDeclaration).name }
        }
        val button = file.rootTag!!
        val widget = button.subTags.single()
        assertEquals(listOf("content"), targets(button.getAttribute("Content")!!))
        assertEquals(listOf("width", "widthProperty"), targets(button.getAttribute("Width")!!))
        assertEquals(listOf("Label"), targets(widget.getAttribute("Label")!!)) // The suffix alone cannot identify a DP.
        assertEquals(listOf("frame", "frameProperty"), targets(widget.getAttribute("Frame")!!))
        assertEquals(listOf("inherited", "inheritedProperty"), targets(widget.getAttribute("Inherited")!!))
        assertEquals(listOf("GetRow", "rowProperty"), targets(widget.getAttribute("local:Widget.Row")!!))
        assertEquals("Label", allowAnalysisOnEdt { (widget.subTags.single().descriptor!!.declaration as org.jetbrains.kotlin.psi.KtProperty).name })
        val width = button.getAttribute("Width")!!
        assertEquals("width", allowAnalysisOnEdt { (width.descriptor!!.declaration as org.jetbrains.kotlin.psi.KtProperty).name })
        myFixture.editor.caretModel.moveToOffset(width.nameElement!!.textRange.startOffset + 2)
        val native = allowAnalysisOnEdt { com.intellij.codeInsight.TargetElementUtil.findTargetElement(myFixture.editor,
            com.intellij.codeInsight.TargetElementUtil.REFERENCED_ELEMENT_ACCEPTED) }
        assertEquals("width", (native as org.jetbrains.kotlin.psi.KtProperty).name)
        val highlights = allowAnalysisOnEdt { myFixture.doHighlighting() }
        fun colored(key: com.intellij.openapi.editor.colors.TextAttributesKey) = highlights.filter { it.forcedTextAttributesKey == key }
            .map { file.text.substring(it.startOffset, it.endOffset) }.toSet()
        assertEquals(setOf("Content", "Label"), colored(WinUIXamlMarkupColors.ATTRIBUTE))
        assertEquals(setOf("Width", "Frame", "Inherited", "Row"), colored(WinUIXamlMarkupColors.DEPENDENCY_PROPERTY))
    }

    fun testClassAndEventReferencesResolveAndParticipateInRename() {
        val file = configure("""<Button xmlns="${WinUIXamlCatalog.PRESENTATION}" xmlns:x="${WinUIXamlCatalog.XAML}" x:Class="sample.Shell" Click="onClick"/>""")
        val classValue = file.rootTag!!.getAttribute("Class", WinUIXamlCatalog.XAML)!!.valueElement!!
        val handlerValue = file.rootTag!!.getAttribute("Click")!!.valueElement!!
        val classReferences = PsiReferenceService.getService().getReferences(classValue, PsiReferenceService.Hints.NO_HINTS)
        assertTrue(classReferences.toString(), classReferences.any { (it.resolve() as? KtClass)?.name == "Shell" })
        val handler = PsiReferenceService.getService().getReferences(handlerValue, PsiReferenceService.Hints.NO_HINTS)
            .first { allowAnalysisOnEdt { it.resolve() } is KtNamedFunction }
        assertEquals("onClick", (allowAnalysisOnEdt { handler.resolve() } as KtNamedFunction).name)
        WriteCommandAction.runWriteCommandAction(project) { handler.handleElementRename("onPressed") }
        assertEquals("onPressed", handlerValue.value)
        assertTrue(file.text.contains("x:Class=\"sample.Shell\""))
    }

    fun testEventSignaturesUseTheClosedProjectedDelegateAndInheritedHandlers() {
        val file = configure("""<Button xmlns="${WinUIXamlCatalog.PRESENTATION}" xmlns:x="${WinUIXamlCatalog.XAML}" x:Class="sample.EventPage" Click="inherited"/>""")
        myFixture.addFileToProject("Events.kt", """
            package sample
            open class Args
            class SpecificArgs : Args()
            fun interface ClickHandler<T> { fun invoke(sender: Any?, args: T) }
            open class EventBase { fun inherited(sender: Any?, args: Args) {} }
            class EventPage : EventBase() {
                fun good(sender: Any?, args: SpecificArgs) {}
                fun nonNullableSender(sender: Any, args: Args) {}
                fun wrongArgs(sender: Any?, args: String) {}
                fun wrongCount(sender: Any?) {}
                fun wrongReturn(sender: Any?, args: Args): Int = 1
                suspend fun suspending(sender: Any?, args: Args) {}
                fun <T> generic(sender: Any?, args: Args) {}
                fun overloaded(sender: Any?, args: Args) {}
                fun overloaded(sender: Any?) {}
            }
        """.trimIndent())
        myFixture.addFileToProject("Button.kt", """
            package microsoft.ui.xaml.controls
            class Button { fun addClick(handler: sample.ClickHandler<sample.SpecificArgs>) {} }
        """.trimIndent())
        val result = allowAnalysisOnEdt { WinUIXamlEventAnalysis.forAttribute(file.rootTag!!.getAttribute("Click")!!) }!!
        assertTrue(result.delegateAvailable)
        assertNull(result.problem("inherited"))
        assertNull(result.problem("good"))
        assertEquals("inherited", (result.target("inherited") as KtNamedFunction).name)
        for (name in listOf("nonNullableSender", "wrongArgs", "wrongCount", "wrongReturn", "suspending", "generic", "overloaded", "missing"))
            assertNotNull(name, result.problem(name))
        val reference = PsiReferenceService.getService().getReferences(file.rootTag!!.getAttribute("Click")!!.valueElement!!, PsiReferenceService.Hints.NO_HINTS)
            .first { allowAnalysisOnEdt { it.resolve() } is KtNamedFunction }
        assertEquals("inherited", (allowAnalysisOnEdt { reference.resolve() } as KtNamedFunction).name)
    }

    fun testEventCompletionOmitsIncompatibleAndOverloadedMethods() {
        val file = configure("""<Button xmlns="${WinUIXamlCatalog.PRESENTATION}" xmlns:x="${WinUIXamlCatalog.XAML}" x:Class="sample.Page" Click="<caret>"/>""")
        myFixture.addFileToProject("Page.kt", """
            package sample
            fun interface ClickHandler { fun invoke(sender: Any?, args: String) }
            class Page {
                fun valid(sender: Any?, args: Any) {}
                fun invalid(sender: Any, args: String) {}
                fun overloaded(sender: Any?, args: String) {}
                fun overloaded(sender: Any?) {}
            }
        """.trimIndent())
        myFixture.addFileToProject("Button.kt", "package microsoft.ui.xaml.controls\nclass Button { fun addClick(handler: sample.ClickHandler) {} }")
        allowAnalysisOnEdt { myFixture.complete(CompletionType.BASIC) }
        val variants = myFixture.lookupElementStrings.orEmpty()
        // IntelliJ auto-inserts a sole candidate; both outcomes exercise native completion.
        assertTrue(variants.toString(), "valid" in variants || file.text.contains("Click=\"valid\""))
        assertFalse(variants.toString(), variants.any { it == "invalid" || it == "overloaded" })
    }

    fun testNativeHighlightingReportsTheEventContractAtTheAttributeValue() {
        val file = configure("""<Button xmlns="${WinUIXamlCatalog.PRESENTATION}" xmlns:x="${WinUIXamlCatalog.XAML}" x:Class="sample.BadPage" Click="bad"/>""")
        myFixture.addFileToProject("BadPage.kt", "package sample\nclass BadPage { fun bad(sender: Any?, args: Any?): Int = 1 }")
        val diagnostics = allowAnalysisOnEdt { myFixture.doHighlighting() }
            .filter { it.description?.contains("must return Unit") == true }
        assertEquals(diagnostics.toString(), 1, diagnostics.size)
        assertEquals(file.rootTag!!.getAttribute("Click")!!.valueElement!!.valueTextRange,
            com.intellij.openapi.util.TextRange(diagnostics.single().startOffset, diagnostics.single().endOffset))
    }

    fun testNativeHandlerAndClassRenameUpdateXamlAndItsRequiredFilePair() {
        val file = configure("""<Button xmlns="${WinUIXamlCatalog.PRESENTATION}" xmlns:x="${WinUIXamlCatalog.XAML}" x:Class="sample.Shell" Click="onClick"/>""")
        val handlerValue = file.rootTag!!.getAttribute("Click")!!.valueElement!!
        val handler = allowAnalysisOnEdt { WinUIXamlEventAnalysis.forAttribute(file.rootTag!!.getAttribute("Click")!!)!!.target("onClick") }!!
        val usages = allowAnalysisOnEdt { ReferencesSearch.search(handler).findAll() }
        assertTrue(usages.toString(), usages.any { it.element == handlerValue })
        allowAnalysisOnEdt { RenameProcessor(project, handler, "onPressed", false, false).run() }
        assertEquals("onPressed", file.rootTag!!.getAttributeValue("Click"))
        val owner = WinUIXamlSymbols.ownerClass(file.rootTag!!)!!
        allowAnalysisOnEdt { RenameProcessor(project, owner, "RenamedShell", false, false).run() }
        assertEquals("sample.RenamedShell", file.rootTag!!.getAttributeValue("Class", WinUIXamlCatalog.XAML))
        assertEquals("RenamedShell.kt", owner.containingFile.name)
        assertEquals("RenamedShell.xaml", file.name)
    }

    fun testPrivateXamlHandlersHaveNativeUsagesCodeVisionAndNoUnusedWarning() {
        val file = configure("""<Button xmlns="${WinUIXamlCatalog.PRESENTATION}" xmlns:x="${WinUIXamlCatalog.XAML}" x:Class="sample.PopupPage" Click="ShowPopupButton_Click"/>""")
        val kotlin = myFixture.addFileToProject("PopupPage.kt", "package sample\nclass PopupPage { private fun ShowPopupButton_Click(sender: Any?, args: Any?) {}\nprivate fun neverUsed() {} }")
        val handler = allowAnalysisOnEdt { WinUIXamlEventAnalysis.forAttribute(file.rootTag!!.getAttribute("Click")!!)!!.target("ShowPopupButton_Click") } as KtNamedFunction
        val references = allowAnalysisOnEdt { ReferencesSearch.search(handler).findAll() }
        assertTrue(references.toString(), references.any { it.element == file.rootTag!!.getAttribute("Click")!!.valueElement })
        val hint = com.intellij.util.concurrency.AppExecutorUtil.getAppExecutorService().submit(java.util.concurrent.Callable {
            com.intellij.openapi.application.ReadAction.compute<String?, RuntimeException> {
                org.jetbrains.kotlin.idea.k2.codeinsight.hints.KotlinReferencesCodeVisionProvider().getHint(handler, kotlin)
            }
        })
        PlatformTestUtil.waitWithEventsDispatching("Native Kotlin usage hint", { hint.isDone }, 10)
        assertEquals("1 Usage", hint.get())
        myFixture.configureFromExistingVirtualFile(kotlin.virtualFile)
        val unusedInspection = com.intellij.codeInspection.LocalInspectionEP.LOCAL_INSPECTION.extensionList.single {
            it.language == "kotlin" && it.implementationClass.endsWith(".UnusedSymbolInspection") &&
                !it.implementationClass.startsWith("org.jetbrains.kotlin.idea.inspections.") // K1 implementation
        }.instantiateTool()
        myFixture.enableInspections(unusedInspection)
        val unused = allowAnalysisOnEdt { myFixture.doHighlighting() }.filter { it.description?.contains("never used") == true }
        assertFalse(unused.toString(), unused.any { kotlin.text.substring(it.startOffset, it.endOffset) == "ShowPopupButton_Click" })
        assertTrue(unused.toString(), unused.any { kotlin.text.substring(it.startOffset, it.endOffset) == "neverUsed" })
        allowAnalysisOnEdt { RenameProcessor(project, handler, "onPopupClicked", false, false).run() }
        assertEquals("onPopupClicked", file.rootTag!!.getAttributeValue("Click"))
    }

    private fun projectedClickDelegate() {
        myFixture.addFileToProject("TypedHandler.kt", "package sample\nclass RoutedEventArgs\nclass TypedHandler<T, E> { operator fun invoke(sender: T, args: E) {} }")
        myFixture.addFileToProject("ProjectedButton.kt", "package microsoft.ui.xaml.controls\nclass Button { fun addClick(handler: sample.TypedHandler<Any?, sample.RoutedEventArgs>) {} }")
    }

    fun testMissingHandlerQuickFixCreatesTheClosedDelegateSignatureAndSupportsUndo() {
        val file = configure("""<Button xmlns="${WinUIXamlCatalog.PRESENTATION}" xmlns:x="${WinUIXamlCatalog.XAML}" x:Class="sample.Shell" Click="ShowPopupButton_Click"/>""")
        projectedClickDelegate()
        val action = allowAnalysisOnEdt { myFixture.findSingleIntention("Create event handler 'ShowPopupButton_Click'") }
        myFixture.launchAction(action)
        val owner = WinUIXamlSymbols.ownerClass(file.rootTag!!)!!
        val handler = owner.declarations.filterIsInstance<KtNamedFunction>().single { it.name == "ShowPopupButton_Click" }
        assertTrue(handler.text, handler.text.contains("private fun ShowPopupButton_Click(sender: Any?, args: RoutedEventArgs)"))
        assertNull(allowAnalysisOnEdt { WinUIXamlEventAnalysis.forAttribute(file.rootTag!!.getAttribute("Click")!!)!!.problem("ShowPopupButton_Click") })
        val editor = com.intellij.openapi.fileEditor.FileEditorManager.getInstance(project).selectedEditor
        // The platform asks to confirm a command initiated in another file.
        val previous = com.intellij.openapi.ui.TestDialogManager.setTestDialog(com.intellij.openapi.ui.TestDialog.OK)
        try {
            com.intellij.openapi.command.undo.UndoManager.getInstance(project).undo(editor)
            com.intellij.psi.PsiDocumentManager.getInstance(project).commitAllDocuments()
            val undone = WinUIXamlSymbols.ownerClass(file.rootTag!!)!!
            assertFalse(undone.text, undone.declarations.filterIsInstance<KtNamedFunction>().any { it.name == "ShowPopupButton_Click" })
            com.intellij.openapi.command.undo.UndoManager.getInstance(project).redo(editor)
            com.intellij.psi.PsiDocumentManager.getInstance(project).commitAllDocuments()
            val redone = WinUIXamlSymbols.ownerClass(file.rootTag!!)!!
            assertTrue(redone.text, redone.declarations.filterIsInstance<KtNamedFunction>().any { it.name == "ShowPopupButton_Click" })
        } finally { com.intellij.openapi.ui.TestDialogManager.setTestDialog(previous) }
        assertEquals("ShowPopupButton_Click", file.rootTag!!.getAttributeValue("Click"))
    }

    fun testEventCompletionOffersCreationUsingTheElementName() {
        val file = configure("""<Button xmlns="${WinUIXamlCatalog.PRESENTATION}" xmlns:x="${WinUIXamlCatalog.XAML}" x:Class="sample.Shell" x:Name="ShowPopupButton" Click="<caret>"/>""")
        projectedClickDelegate()
        val settings = com.intellij.codeInsight.CodeInsightSettings.getInstance()
        val automatic = settings.AUTOCOMPLETE_ON_CODE_COMPLETION
        settings.AUTOCOMPLETE_ON_CODE_COMPLETION = false
        try {
            val items = allowAnalysisOnEdt { myFixture.complete(CompletionType.BASIC) }!!
            val item = items.single { it.lookupString == "ShowPopupButton_Click" }
            val presentation = com.intellij.codeInsight.lookup.LookupElementPresentation()
            item.renderElement(presentation)
            assertTrue(presentation.tailText.orEmpty(), presentation.tailText.orEmpty().contains("Create event handler"))
            myFixture.lookup.currentItem = item
            myFixture.finishLookup('\n')
            assertEquals("ShowPopupButton_Click", file.rootTag!!.getAttributeValue("Click"))
            val owner = WinUIXamlSymbols.ownerClass(file.rootTag!!)!!
            assertTrue(owner.text, owner.declarations.filterIsInstance<KtNamedFunction>().single { it.name == "ShowPopupButton_Click" }
                .text.contains("sender: Any?, args: RoutedEventArgs"))
        } finally { settings.AUTOCOMPLETE_ON_CODE_COMPLETION = automatic }
    }

    fun testEventCompletionCreatesTheEnteredNameAndDoesNotDuplicateAnExistingMethod() {
        val file = configure("""<Button xmlns="${WinUIXamlCatalog.PRESENTATION}" xmlns:x="${WinUIXamlCatalog.XAML}" x:Class="sample.Shell" Click="openPopup<caret>"/>""")
        projectedClickDelegate()
        val settings = com.intellij.codeInsight.CodeInsightSettings.getInstance()
        val automatic = settings.AUTOCOMPLETE_ON_CODE_COMPLETION
        settings.AUTOCOMPLETE_ON_CODE_COMPLETION = false
        try {
            val item = allowAnalysisOnEdt { myFixture.complete(CompletionType.BASIC) }!!.single { it.lookupString == "openPopup" }
            myFixture.lookup.currentItem = item
            myFixture.finishLookup('\n')
            val owner = WinUIXamlSymbols.ownerClass(file.rootTag!!)!!
            val handler = owner.declarations.filterIsInstance<KtNamedFunction>().single { it.name == "openPopup" }
            assertTrue(handler.text, handler.text.contains("sender: Any?, args: RoutedEventArgs"))
            assertEquals("openPopup", file.rootTag!!.getAttributeValue("Click"))
            val event = allowAnalysisOnEdt { WinUIXamlEventAnalysis.forAttribute(file.rootTag!!.getAttribute("Click")!!) }!!
            assertNull(WinUIXamlEventCreation.proposal(file.rootTag!!.getAttribute("Click")!!, "openPopup", event))
            assertNull(WinUIXamlEventCreation.proposal(file.rootTag!!.getAttribute("Click")!!, "onClick", event))
            assertNull(WinUIXamlEventCreation.proposal(file.rootTag!!.getAttribute("Click")!!, "reservedHandler", event))
        } finally { settings.AUTOCOMPLETE_ON_CODE_COMPLETION = automatic }
    }

    override fun tearDown() {
        try {
            root?.let { directory ->
                project.service<WinRTProjectService>().replaceBuildModels(directory.toString(), emptyList())
                check(directory.toRealPath().parent == Path.of(System.getProperty("java.io.tmpdir")).toRealPath())
                check(directory.fileName.toString().startsWith("winrt-ide-editor-"))
                FileUtil.delete(directory.toFile())
            }
        } finally { super.tearDown() }
    }
}
