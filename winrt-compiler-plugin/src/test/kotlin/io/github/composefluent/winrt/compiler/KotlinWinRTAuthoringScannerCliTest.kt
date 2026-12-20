package io.github.composefluent.winrt.compiler

import io.github.composefluent.winrt.compiler.authoring.KotlinWinRTAuthoredTypeCandidate
import io.github.composefluent.winrt.compiler.authoring.KotlinWinRTAuthoringCandidateFile
import io.github.composefluent.winrt.compiler.authoring.readAuthoringMetadataIndex
import io.github.composefluent.winrt.metadata.WinRTMetadataLoader
import io.github.composefluent.winrt.metadata.WinRTAuthoredRuntimeClassDescriptor
import io.github.composefluent.winrt.metadata.WinRTPortableExecutableInterfaceDescriptor
import io.github.composefluent.winrt.metadata.WinRTPortableExecutableMetadataWriter
import io.github.composefluent.winrt.runtime.XamlFramework
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.readText
import kotlin.io.path.writeText

class KotlinWinRTAuthoringScannerCliTest {
    @get:Rule
    val temporary = TemporaryFolder.builder().assureDeletion().build()

    @Test
    fun xaml_application_items_follow_resolved_sdk_inheritance_for_both_frameworks() {
        // XAMLC SourceFileManager sets IsApplication from XamlApplications. The Kotlin
        // header scanner supplies that MSBuild item classification, including local bases.
        for ((framework, namespace) in listOf("uwp" to "Windows.UI.Xaml", "winui" to "Microsoft.UI.Xaml")) {
            val root = Files.createTempDirectory(temporary.root.toPath(), "kotlin-winrt-$framework-application-items-")
            val kotlinNamespace = namespace.lowercase()
            root.resolve("ApplicationBase.kt").writeText("package sample\nopen class ApplicationBase : $kotlinNamespace.Application()")
            root.resolve("CustomApplication.kt").writeText("package sample\nclass CustomApplication : ApplicationBase()")
            root.resolve("App.kt").writeText("package sample\nclass App : $kotlinNamespace.controls.Page()")
            root.resolve("ProgrammaticApplication.kt").writeText("package sample\nclass ProgrammaticApplication : $kotlinNamespace.Application()")
            for ((name, type) in listOf("CustomApplication" to "Application", "App" to "Page")) {
                root.resolve("$name.xaml").writeText("""<$type xmlns="http://schemas.microsoft.com/winfx/2006/xaml/presentation" xmlns:x="http://schemas.microsoft.com/winfx/2006/xaml" x:Class="sample.$name"/>""")
            }
            val index = root.resolve("index.tsv")
            index.writeText("$namespace.Application\tRuntimeClass\t$namespace.IApplicationOverrides\n" +
                "$namespace.IApplicationOverrides\tInterface\t\n" +
                "$namespace.Controls.Page\tRuntimeClass\t$namespace.Controls.IPageOverrides\n" +
                "$namespace.Controls.IPageOverrides\tInterface\t\n")
            val sdk = root.resolve("XamlFramework.winmd")
            // Header generation resolves declaring assemblies from WinMD references,
            // independently of the compact authoring index used to find SDK bases.
            val interfaces = listOf("IApplicationOverrides", "Controls.IPageOverrides", "Markup.IComponentConnector") +
                if (framework == "uwp") listOf("Markup.IComponentConnector2") else emptyList()
            WinRTPortableExecutableMetadataWriter.writeProjectionFixtureWinmd("XamlFramework",
                interfaces = interfaces.map { relative ->
                    val name = "$namespace.$relative"
                    WinRTPortableExecutableInterfaceDescriptor(name, java.util.UUID.nameUUIDFromBytes(name.toByteArray()).toString())
                }, runtimeClasses = listOf("Application" to "IApplicationOverrides", "Controls.Page" to "Controls.IPageOverrides").map { (type, contract) ->
                    WinRTAuthoredRuntimeClassDescriptor("$namespace.$type", interfaceNames = listOf("$namespace.$contract"))
                }, outputFile = sdk)
            val output = root.resolve("KotlinXaml.winmd")
            val items = root.resolve("applications.txt")
            val references = root.resolve("references.txt")
            references.writeText("$sdk\n")
            val args = arrayOf("--xaml-header", "--xaml-framework", framework,
                "--metadata-index", index.toString(), "--source-root", root.toString(),
                "--output", output.toString(), "--xaml-application-items", items.toString())
            KotlinWinRTAuthoringScannerCli.main(args + arrayOf("--reference-list", references.toString()))
            assertEquals(listOf(root.resolve("CustomApplication.xaml").toString()), Files.readAllLines(items))
            Files.delete(root.resolve("CustomApplication.xaml"))
            KotlinWinRTAuthoringScannerCli.main(args + arrayOf("--reference", sdk.toString()))
            assertEquals("", items.readText())
        }
    }

    @Test
    fun uwp_xaml_pages_export_both_versioned_component_connector_interfaces() {
        // Windows SDK markup.h owns IComponentConnector.Connect and IComponentConnector2.GetBindingConnector.
        val root = Files.createTempDirectory(temporary.root.toPath(), "kotlin-winrt-uwp-authoring-")
        root.resolve("MainPage.kt").writeText("package sample\nclass MainPage : windows.ui.xaml.controls.Page()")
        val index = root.resolve("index.tsv")
        index.writeText("Windows.UI.Xaml.Controls.Page\tRuntimeClass\tWindows.UI.Xaml.Controls.IPageOverrides\n" +
            "Windows.UI.Xaml.Controls.IPageOverrides\tInterface\t\n" +
            "Windows.UI.Xaml.Markup.IComponentConnector\tInterface\t\n" +
            "Windows.UI.Xaml.Markup.IComponentConnector2\tInterface\t\n")
        val declarations = root.resolve("declarations.json")
        declarations.writeText("""{"SchemaVersion":1,"Pages":[{"ClassName":"sample.MainPage","ResourcePath":"MainPage.xaml","BaseTypeName":"Windows.UI.Xaml.Controls.Page","IsApplication":false,"Features":[],"Connections":[]}],"Resources":[],"Framework":"uwp"}""")
        val output = root.resolve("candidates.tsv")
        KotlinWinRTAuthoringScannerCli.main(arrayOf("--metadata-index", index.toString(), "--source-root", root.toString(),
            "--output", output.toString(), "--xaml-declarations", declarations.toString(), "--xaml-framework", "uwp"))
        val candidate = KotlinWinRTAuthoringCandidateFile.read(output).single()
        assertTrue("Windows.UI.Xaml.Markup.IComponentConnector" in candidate.winRTInterfaceNames)
        assertTrue("Windows.UI.Xaml.Markup.IComponentConnector2" in candidate.winRTInterfaceNames)
        assertTrue(candidate.winRTInterfaceNames.none { it.startsWith("Microsoft.UI.Xaml") })
    }

    @Test
    fun only_isolated_design_hosts_prioritize_inspection_dispatch() {
        // Microsoft.UI/Windows.System DispatcherQueue overloads share the SDK's
        // High/Normal priority contract; user applications retain normal dispatch.
        for ((framework, namespace) in listOf(XamlFramework.WinUI to "microsoft.ui.dispatching", XamlFramework.UWP to "windows.system")) {
            val source = io.github.composefluent.winrt.compiler.xaml.xamlDevelopmentConfigurationSource("inspector", framework)
            assertTrue(source.startsWith("if (io.github.composefluent.winrt.runtime.isWinUIXamlDevelopmentBuild()) {"))
            assertTrue(source.trimEnd().endsWith("}"))
            assertTrue(source.contains("isWinUIXamlPreviewHost()"))
            assertTrue(source.contains("stateAdapter = inspectorState()"))
            assertTrue(source.contains("XamlReader.loadWithInitialTemplateValidation(markup)"))
            assertFalse(source.substringAfter("loadElement =").substringBefore("inspector =").contains("asWinRT"))
            assertTrue(source.contains("$namespace.DispatcherQueuePriority.High else $namespace.DispatcherQueuePriority.Normal"))
            assertTrue(source.contains("queue.tryEnqueue(priority, $namespace.DispatcherQueueHandler"))
        }
    }

    @Test
    fun restart_state_uses_projection_casts_and_respects_binding_ownership() {
        // CsWinRT wrapper adaptation uses WinRT identity/QI, not CLR/Kotlin class identity.
        for (framework in XamlFramework.entries) {
            val root = Files.createTempDirectory("xaml-state-")
            io.github.composefluent.winrt.compiler.xaml.writeXamlStateAdapterSource(root, "Probe", framework)
            val source = root.resolve("io/github/composefluent/winrt/generated/xaml/ProbeState.kt").readText()
            assertTrue(source.contains("runCatching { value.asWinRT<TextBox>() }.getOrNull()"))
            assertTrue(source.contains("value.asWinRT<TextBox>()"))
            assertFalse(source.contains("is TextBox"))
            assertTrue(source.contains("target.getBindingExpression(property) == null"))
            assertTrue(source.contains("frame.getNavigationState()"))
            assertTrue(source.contains("value.asWinRT<Frame>().setNavigationState(it)"))
            assertTrue(source.contains("AutomationProperties.getAutomationId(item)"))
            // Both SDKs separate Window.Closed from FrameworkElement.Unloaded:
            // replacing Window.Content must not detach the registered Window.
            val lifetime = source.substringAfter("observeLifetime =")
            assertTrue(lifetime.contains("window.closed.add { _, _ -> attached(false) }"))
            assertFalse(lifetime.contains(".content"))
            assertTrue(lifetime.contains("element.unloaded.add(::changed)"))
            assertTrue(source.contains("context is WinUIXamlRestartParticipant"))
            assertTrue(source.contains("filterValues { it.size == 1 }"))
            assertFalse(source.contains("Password"))
        }
    }

    @Test
    fun isolated_project_preview_does_not_override_application_control_resources() {
        // CsWinRT's WinUI3CppApp/App.xaml owns the opt-in, not the hosting runtime.
        val root = Files.createTempDirectory("kotlin-winrt-preview-theme-")
        io.github.composefluent.winrt.compiler.xaml.writeXamlVisualInspectorSource(root, "preview", true, emptyList(), XamlFramework.WinUI)
        val host = root.resolve("io/github/composefluent/winrt/generated/xaml/KotlinWinUIXamlPreviewHost.kt").readText()
        assertFalse(host.contains("XamlControlsResources"))
    }

    @Test
    fun uwp_development_sources_use_core_window_and_the_system_dispatcher() {
        val root = Files.createTempDirectory(temporary.root.toPath(), "kotlin-winrt-uwp-inspector-")
        io.github.composefluent.winrt.compiler.xaml.writeXamlVisualInspectorSource(root, "preview", true, emptyList(), XamlFramework.UWP)
        val host = root.resolve("io/github/composefluent/winrt/generated/xaml/KotlinWinUIXamlPreviewHost.kt").readText()
        val inspector = root.resolve("io/github/composefluent/winrt/generated/xaml/KotlinXamlVisualInspector_preview.kt").readText()
        assertTrue(host.contains("requireNotNull(Window.current)"))
        assertTrue(host.contains("XamlRuntime.initialize(XamlFramework.UWP)"))
        assertTrue(host.contains("windows.applicationmodel.activation.LaunchActivatedEventArgs"))
        assertTrue(inspector.contains("windows.system.DispatcherQueue.getForCurrentThread()"))
        assertTrue(inspector.contains("val layoutSize = item.renderSize"))
        assertTrue(inspector.contains("layoutSize.width, layoutSize.height"))
        assertTrue(inspector.contains("windows.ui.viewmanagement.ApplicationView.getForCurrentView()"))
        assertTrue(!inspector.contains("element.rasterizationScale"))
        assertTrue(inspector.contains("bitmap.renderAsync(captureElement, width, height)"))
        // UWP owns a CompositionVisualSurface instead of an SDK-owned visual.
        assertTrue(inspector.contains("compositor.createVisualSurface()"))
        assertTrue(!inspector.contains("winUIXamlCapturePopupWindows(main)"))
        assertTrue(!inspector.substringAfter("suspend fun captureComposition(").substringBefore("fun captureFrame(").contains("resizeClient"))

        assertTrue((host + inspector).let { !it.contains("microsoft.ui.") && !it.contains("XamlControlsResources") && !it.contains("window.appWindow") })
    }

    @Test
    fun generated_preview_application_participates_in_application_override_authoring() {
        // Like CsWinRT's Application subclass, the generated design host needs
        // an authored IApplicationOverrides so native OnLaunched reaches Kotlin.
        val root = Files.createTempDirectory(temporary.root.toPath(), "kotlin-winrt-preview-authoring-")
        io.github.composefluent.winrt.compiler.xaml.writeXamlVisualInspectorSource(root, "preview", true, emptyList())
        // WinUI UIElement.RasterizationScale affects subtree rasterization, not
        // layout. Preserve the authored value across successful and failed capture.
        val inspector = root.resolve("io/github/composefluent/winrt/generated/xaml/KotlinXamlVisualInspector_preview.kt").readText()
        // WinUI captures main/Popup HWNDs without resizing live content.
        assertTrue(inspector.contains("winUIXamlCapturePopupWindows(main)"))
        assertTrue(inspector.contains("winUIXamlCaptureWindowFromId"))
        assertFalse(inspector.substringAfter("suspend fun captureComposition(").substringBefore("fun captureFrame(").contains("resizeClient"))
        val capture = inspector.substringAfter("fun captureFrame(").substringBefore("return WinUIXamlVisualInspector(")
        assertTrue(capture.contains("val previousRasterizationScale = captureElement.rasterizationScale"))
        assertTrue(capture.contains("maxOf(previousRasterizationScale, width / region.width, height / region.height)"))
        assertTrue(capture.contains("finally { captureElement.rasterizationScale = previousRasterizationScale }"))
        assertTrue(!capture.contains("element.width =") && !capture.contains("element.height =") && !capture.contains("renderTransform"))
        val index = root.resolve("index.tsv")
        index.writeText("Microsoft.UI.Xaml.Application\tRuntimeClass\tMicrosoft.UI.Xaml.IApplicationOverrides\n" +
            "Microsoft.UI.Xaml.IApplicationOverrides\tInterface\t\n")
        val output = root.resolve("candidates.tsv")
        KotlinWinRTAuthoringScannerCli.main(arrayOf("--metadata-index", index.toString(),
            "--source-root", root.toString(), "--output", output.toString()))
        val candidate = KotlinWinRTAuthoringCandidateFile.read(output).single()
        assertEquals("io.github.composefluent.winrt.generated.xaml.KotlinWinUIXamlPreviewApplication", candidate.sourceTypeName)
        assertEquals(listOf("Microsoft.UI.Xaml.IApplicationOverrides"), candidate.overridableInterfaceNames)
        assertTrue(!candidate.isPublic)
    }

    @Test
    fun xaml_pages_share_the_authored_candidate_and_validate_the_declared_base() {
        // XamlCompiler's generated C# partial adds IComponentConnector to the page itself;
        // the source scanner must predict the same interface as our FIR extension.
        val root = Files.createTempDirectory(temporary.root.toPath(), "kotlin-winrt-xaml-authoring-")
        root.resolve("MainPage.kt").writeText("package sample\nclass MainPage : microsoft.ui.xaml.controls.Page()")
        root.resolve("OtherPage.kt").writeText("package sample\nclass OtherPage : microsoft.ui.xaml.controls.Page()")
        val index = root.resolve("index.tsv")
        index.writeText("Microsoft.UI.Xaml.Controls.Page\tRuntimeClass\tMicrosoft.UI.Xaml.Controls.IPageOverrides\nMicrosoft.UI.Xaml.Controls.IPageOverrides\tInterface\t\nMicrosoft.UI.Xaml.Markup.IComponentConnector\tInterface\t\n")
        val declarations = root.resolve("declarations.json")
        val declarationText = """{"SchemaVersion":1,"Pages":[{"ClassName":"sample.MainPage","ResourcePath":"MainPage.xaml","BaseTypeName":"Microsoft.UI.Xaml.Controls.Page","IsApplication":false,"Features":[],"Connections":[]}],"Resources":[]}"""
        declarations.writeText(declarationText)
        val output = root.resolve("candidates.tsv")
        val args = arrayOf("--metadata-index", index.toString(), "--source-root", root.toString(),
            "--output", output.toString(), "--xaml-declarations", declarations.toString())
        KotlinWinRTAuthoringScannerCli.main(args)
        val rows = output.readText().lines().filter { it.isNotBlank() }
        assertEquals(2, rows.size)
        assertTrue(rows[0].contains("IComponentConnector"))
        assertTrue(!rows[1].contains("IComponentConnector"))
        val otherTarget = root.resolve("other-target.json")
        val both = args + arrayOf("--xaml-declarations", otherTarget.toString())
        otherTarget.writeText(declarationText)
        KotlinWinRTAuthoringScannerCli.main(both)
        assertEquals(rows, output.readText().lines().filter { it.isNotBlank() })
        otherTarget.writeText(declarationText.replace("Microsoft.UI.Xaml.Controls.Page", "sample.OtherPage"))
        KotlinWinRTAuthoringScannerCli.main(both)
        otherTarget.writeText(declarationText.replace("Controls.Page", "Controls.Button"))
        assertTrue(runCatching { KotlinWinRTAuthoringScannerCli.main(both) }.exceptionOrNull()
            ?.message.orEmpty().contains("requires base"))
        declarations.writeText(declarationText.replace("Controls.Page", "Controls.Button"))
        assertTrue(runCatching { KotlinWinRTAuthoringScannerCli.main(args) }.exceptionOrNull()
            ?.message.orEmpty().contains("requires base"))
        declarations.writeText(declarationText.replace("sample.MainPage", "sample.MissingPage"))
        assertTrue(runCatching { KotlinWinRTAuthoringScannerCli.main(args) }.exceptionOrNull()
            ?.message.orEmpty().contains("must resolve"))
    }

    @Test
    fun xaml_header_ignores_object_expressions_outside_classes() {
        // An object expression is an unnamed OBJECT_DECLARATION node. Inside a class it is skipped
        // as a nested declaration; in a top-level property or function it is not nested.
        val root = Files.createTempDirectory(temporary.root.toPath(), "kotlin-winrt-xaml-header-object-expression-")
        root.resolve("Model.kt").writeText(
            """
            package sample

            val runner: Runnable = object : Runnable { override fun run() {} }

            fun createRunner(): Runnable = object : Runnable { override fun run() {} }

            class Model { var title: String = "" }
            """.trimIndent(),
        )
        root.resolve("Dictionary.xaml").writeText(
            """
            <ResourceDictionary xmlns="http://schemas.microsoft.com/winfx/2006/xaml/presentation"
                xmlns:x="http://schemas.microsoft.com/winfx/2006/xaml" xmlns:local="using:sample">
                <local:Model x:Key="model"/>
            </ResourceDictionary>
            """.trimIndent(),
        )
        val index = root.resolve("index.tsv")
        index.writeText("Windows.Foundation.IStringable\tInterface\t\n")
        val output = root.resolve("KotlinXaml.winmd")

        val args = arrayOf("--xaml-header", "--metadata-index", index.toString(),
            "--source-root", root.toString(), "--output", output.toString())
        KotlinWinRTAuthoringScannerCli.main(args)

        val types = WinRTMetadataLoader.load(output).namespaces.flatMap { it.types }.map { it.qualifiedName }
        assertEquals(listOf("sample.Model"), types)

        // Even a file without a named declaration binds adjacent markup to its expected class.
        root.resolve("Dictionary.kt").writeText("package sample\nval value = object {}")
        val failure = runCatching { KotlinWinRTAuthoringScannerCli.main(args) }.exceptionOrNull()
        assertTrue(failure?.message.orEmpty().contains("requires one top-level Kotlin class sample.Dictionary"))
    }

    @Test
    fun rejects_missing_authoring_metadata_index() {
        val missingIndex = Files.createTempDirectory(temporary.root.toPath(), "kotlin-winrt-missing-authoring-index-")
            .resolve("metadata-index.tsv")

        val error = runCatching { readAuthoringMetadataIndex(missingIndex) }.exceptionOrNull()

        assertNotNull(error)
        assertTrue(error is IllegalArgumentException)
        assertTrue(
            error!!.message.orEmpty(),
            error.message.orEmpty().contains("kotlin-winrt authoring metadata index"),
        )
    }

    @Test
    fun rejects_malformed_authoring_metadata_index_rows() {
        val metadataIndex = Files.createTempFile(temporary.root.toPath(), "kotlin-winrt-malformed-metadata-index-", ".tsv")
        metadataIndex.writeText("Microsoft.UI.Xaml.Application\n")

        val error = runCatching { readAuthoringMetadataIndex(metadataIndex) }.exceptionOrNull()

        assertNotNull(error)
        assertTrue(error is IllegalArgumentException)
        assertTrue(
            error!!.message.orEmpty(),
            error.message.orEmpty().contains("authoring metadata index row 1"),
        )
    }

    @Test
    fun rejects_duplicate_authoring_metadata_index_rows() {
        val metadataIndex = Files.createTempFile(temporary.root.toPath(), "kotlin-winrt-duplicate-metadata-index-", ".tsv")
        metadataIndex.writeText(
            """
            Windows.Foundation.IStringable	Interface
            Windows.Foundation.IStringable	RuntimeClass
            """.trimIndent(),
        )

        val error = runCatching { readAuthoringMetadataIndex(metadataIndex) }.exceptionOrNull()

        assertNotNull(error)
        assertTrue(error is IllegalArgumentException)
        assertTrue(
            error!!.message.orEmpty(),
            error.message.orEmpty().contains("duplicates type Windows.Foundation.IStringable"),
        )
    }

    @Test
    fun rejects_blank_authoring_metadata_index_list_elements() {
        val metadataIndex = Files.createTempFile(temporary.root.toPath(), "kotlin-winrt-blank-list-metadata-index-", ".tsv")
        metadataIndex.writeText(
            "Microsoft.UI.Xaml.Application\tRuntimeClass\tMicrosoft.UI.Xaml.IApplicationOverrides;;Microsoft.UI.Xaml.IApplicationOverrides2\n",
        )

        val error = runCatching { readAuthoringMetadataIndex(metadataIndex) }.exceptionOrNull()

        assertNotNull(error)
        assertTrue(error is IllegalArgumentException)
        assertTrue(
            error!!.message.orEmpty(),
            error.message.orEmpty().contains("authoring metadata index row 1"),
        )
    }

    @Test
    fun rejects_unknown_authoring_metadata_index_kinds() {
        val metadataIndex = Files.createTempFile(temporary.root.toPath(), "kotlin-winrt-unknown-kind-metadata-index-", ".tsv")
        metadataIndex.writeText("Windows.Foundation.IStringable\tNotAWinRTKind\n")

        val error = runCatching { readAuthoringMetadataIndex(metadataIndex) }.exceptionOrNull()

        assertNotNull(error)
        assertTrue(error is IllegalArgumentException)
        assertTrue(
            error!!.message.orEmpty(),
            error.message.orEmpty().contains("authoring metadata index row 1"),
        )
    }

    @Test
    fun rejects_authoring_metadata_index_rows_with_extra_columns() {
        val metadataIndex = Files.createTempFile(temporary.root.toPath(), "kotlin-winrt-extra-column-metadata-index-", ".tsv")
        metadataIndex.writeText("Windows.Foundation.IStringable\tInterface\t\t\t11111111-1111-1111-1111-111111111111\textra\n")

        val error = runCatching { readAuthoringMetadataIndex(metadataIndex) }.exceptionOrNull()

        assertNotNull(error)
        assertTrue(error is IllegalArgumentException)
        assertTrue(
            error!!.message.orEmpty(),
            error.message.orEmpty().contains("authoring metadata index row 1"),
        )
    }

    @Test
    fun reads_authoring_metadata_index_interface_iid_column() {
        val metadataIndex = Files.createTempFile(temporary.root.toPath(), "kotlin-winrt-iid-metadata-index-", ".tsv")
        metadataIndex.writeText("Windows.Foundation.IStringable\tInterface\t\t\t96369F54-8EB6-48F0-ABCE-C1B211E627C3\n")

        val type = readAuthoringMetadataIndex(metadataIndex).getValue("Windows.Foundation.IStringable")

        assertEquals("96369F54-8EB6-48F0-ABCE-C1B211E627C3", type.iid.toString())
    }

    @Test
    fun rejects_missing_authoring_source_roots() {
        val root = Files.createTempDirectory(temporary.root.toPath(), "kotlin-winrt-authoring-missing-root-")
        val missingSourceRoot = root.resolve("missing")
        val metadataIndex = Files.createTempFile(temporary.root.toPath(), "kotlin-winrt-metadata-index-", ".tsv")
        val output = Files.createTempFile(temporary.root.toPath(), "kotlin-winrt-authoring-candidates-", ".tsv")
        metadataIndex.writeText("Windows.Foundation.IStringable\tInterface\n")

        val error = runCatching {
            KotlinWinRTAuthoringScannerCli.main(
                arrayOf(
                    "--metadata-index",
                    metadataIndex.toString(),
                    "--output",
                    output.toString(),
                    "--source-root",
                    missingSourceRoot.toString(),
                ),
            )
        }.exceptionOrNull()

        assertNotNull(error)
        assertTrue(error is IllegalArgumentException)
        assertTrue(
            error!!.message.orEmpty(),
            error.message.orEmpty().contains("authoring scanner source root"),
        )
    }

    @Test
    fun rejects_authoring_scanner_arguments_without_values() {
        val error = runCatching {
            KotlinWinRTAuthoringScannerCli.main(arrayOf("--source-root"))
        }.exceptionOrNull()

        assertNotNull(error)
        assertTrue(error is IllegalArgumentException)
        assertTrue(
            error!!.message.orEmpty(),
            error.message.orEmpty().contains("--source-root requires a path value"),
        )
    }

    @Test
    fun scans_public_runtime_class_candidates() {
        val root = Files.createTempDirectory(temporary.root.toPath(), "kotlin-winrt-authoring-scan-")
        val metadataIndex = Files.createTempFile(temporary.root.toPath(), "kotlin-winrt-metadata-index-", ".tsv")
        val output = Files.createTempFile(temporary.root.toPath(), "kotlin-winrt-authoring-candidates-", ".tsv")
        root.resolve("Sample.kt").writeText(
            """
            package sample

            import microsoft.ui.xaml.Application
            import windows.foundation.IStringable

            class App : Application()

            class StringableThing : IStringable

            internal class InternalStringableThing : IStringable

            private class PrivateStringableThing : IStringable

            private class PrivateContainer {
                class NestedStringableThing : IStringable
            }
            """.trimIndent(),
        )
        metadataIndex.writeText(
            """
            Microsoft.UI.Xaml.Application	RuntimeClass	Microsoft.UI.Xaml.IApplicationOverrides
            Microsoft.UI.Xaml.Controls.ContentControl	RuntimeClass	Microsoft.UI.Xaml.Controls.IContentControlOverrides
            Microsoft.UI.Xaml.IApplicationOverrides	Interface	
            Microsoft.UI.Xaml.Controls.IContentControlOverrides	Interface
            Windows.Foundation.IStringable	Interface	
            """.trimIndent(),
        )

        KotlinWinRTAuthoringScannerCli.main(
            arrayOf(
                "--metadata-index",
                metadataIndex.toString(),
                "--output",
                output.toString(),
                "--source-root",
                root.toString(),
            ),
        )

        assertEquals(
            listOf(
                "sample\tApp\tsample.App\tMicrosoft.UI.Xaml.Application\tMicrosoft.UI.Xaml.IApplicationOverrides\tMicrosoft.UI.Xaml.IApplicationOverrides\ttrue\t\t",
                "sample\tInternalStringableThing\tsample.InternalStringableThing\t\tWindows.Foundation.IStringable\t\tfalse\t\t",
                "sample\tStringableThing\tsample.StringableThing\t\tWindows.Foundation.IStringable\t\ttrue",
            ).joinToString("\n"),
            output.readText().trimEnd(),
        )
    }

    @Test
    fun resolves_projection_packages_against_winmd_namespace_casing() {
        val root = Files.createTempDirectory(temporary.root.toPath(), "kotlin-winrt-authoring-case-scan-")
        val metadataIndex = Files.createTempFile(temporary.root.toPath(), "kotlin-winrt-case-metadata-index-", ".tsv")
        val output = Files.createTempFile(temporary.root.toPath(), "kotlin-winrt-case-candidates-", ".tsv")
        root.resolve("Managed.kt").writeText(
            """
            package sample

            import benchmarkcomponent.IBoolProperties
            import benchmarkcomponent.IIntProperties

            internal class Managed : IIntProperties, IBoolProperties
            """.trimIndent(),
        )
        metadataIndex.writeText(
            """
            BenchmarkComponent.IBoolProperties	Interface
            BenchmarkComponent.IIntProperties	Interface
            """.trimIndent(),
        )

        KotlinWinRTAuthoringScannerCli.main(
            arrayOf(
                "--metadata-index",
                metadataIndex.toString(),
                "--output",
                output.toString(),
                "--source-root",
                root.toString(),
            ),
        )

        assertEquals(
            "sample\tManaged\tsample.Managed\t\tBenchmarkComponent.IBoolProperties;BenchmarkComponent.IIntProperties\t\tfalse",
            output.readText().trimEnd(),
        )
    }

    @Test
    fun scans_leaf_runtime_class_candidates_through_source_application_base() {
        val root = Files.createTempDirectory(temporary.root.toPath(), "kotlin-winrt-authoring-indirect-application-scan-")
        val metadataIndex = Files.createTempFile(temporary.root.toPath(), "kotlin-winrt-metadata-index-", ".tsv")
        val output = Files.createTempFile(temporary.root.toPath(), "kotlin-winrt-authoring-candidates-", ".tsv")
        root.resolve("Base.kt").writeText(
            """
            package sample

            import microsoft.ui.xaml.Application

            internal open class ComposeApplicationBase : Application()
            """.trimIndent(),
        )
        root.resolve("App.kt").writeText(
            """
            package sample

            internal class WinUIXamlApplication : ComposeApplicationBase()
            """.trimIndent(),
        )
        metadataIndex.writeText(
            """
            Microsoft.UI.Xaml.Application	RuntimeClass	Microsoft.UI.Xaml.IApplicationOverrides
            Microsoft.UI.Xaml.IApplicationOverrides	Interface
            """.trimIndent(),
        )

        KotlinWinRTAuthoringScannerCli.main(
            arrayOf(
                "--metadata-index",
                metadataIndex.toString(),
                "--output",
                output.toString(),
                "--source-root",
                root.toString(),
            ),
        )

        assertEquals(
            "sample\tWinUIXamlApplication\tsample.WinUIXamlApplication\tMicrosoft.UI.Xaml.Application\tMicrosoft.UI.Xaml.IApplicationOverrides\tMicrosoft.UI.Xaml.IApplicationOverrides\tfalse",
            output.readText().trimEnd(),
        )
    }

    @Test
    fun rejects_nested_authored_runtime_class_candidates() {
        val root = Files.createTempDirectory(temporary.root.toPath(), "kotlin-winrt-authoring-nested-scan-")
        val metadataIndex = Files.createTempFile(temporary.root.toPath(), "kotlin-winrt-metadata-index-", ".tsv")
        val output = Files.createTempFile(temporary.root.toPath(), "kotlin-winrt-authoring-candidates-", ".tsv")
        root.resolve("Sample.kt").writeText(
            """
            package sample

            import windows.foundation.IStringable

            class Container {
                class NestedStringableThing : IStringable
            }
            """.trimIndent(),
        )
        metadataIndex.writeText("Windows.Foundation.IStringable\tInterface\n")

        val error = runCatching {
            KotlinWinRTAuthoringScannerCli.main(
                arrayOf(
                    "--metadata-index",
                    metadataIndex.toString(),
                    "--output",
                    output.toString(),
                    "--source-root",
                    root.toString(),
                ),
            )
        }.exceptionOrNull()

        assertNotNull(error)
        assertTrue(error is IllegalArgumentException)
        assertTrue(
            error!!.message.orEmpty(),
            error.message.orEmpty().contains("nested authored runtime classes are not supported"),
        )
    }

    @Test
    fun skips_existing_projection_metadata_types() {
        val root = Files.createTempDirectory(temporary.root.toPath(), "kotlin-winrt-authoring-projection-scan-")
        val metadataIndex = Files.createTempFile(temporary.root.toPath(), "kotlin-winrt-metadata-index-", ".tsv")
        val output = Files.createTempFile(temporary.root.toPath(), "kotlin-winrt-authoring-candidates-", ".tsv")
        root.resolve("Sample.kt").writeText(
            """
            package windows.foundation

            import sample.IShape

            class IStringable : IShape
            """.trimIndent(),
        )
        metadataIndex.writeText(
            """
            Windows.Foundation.IStringable	Interface
            Sample.IShape	Interface
            """.trimIndent(),
        )

        KotlinWinRTAuthoringScannerCli.main(
            arrayOf(
                "--metadata-index",
                metadataIndex.toString(),
                "--output",
                output.toString(),
                "--source-root",
                root.toString(),
            ),
        )

        assertEquals("", output.readText())
    }

    @Test
    fun keeps_source_authored_type_when_metadata_index_already_contains_same_runtime_class() {
        val root = Files.createTempDirectory(temporary.root.toPath(), "kotlin-winrt-authoring-source-runtime-scan-")
        val metadataIndex = Files.createTempFile(temporary.root.toPath(), "kotlin-winrt-metadata-index-", ".tsv")
        val output = Files.createTempFile(temporary.root.toPath(), "kotlin-winrt-authoring-candidates-", ".tsv")
        root.resolve("Sample.kt").writeText(
            """
            package Sample

            import microsoft.ui.xaml.Application

            class App : Application()
            """.trimIndent(),
        )
        metadataIndex.writeText(
            """
            Microsoft.UI.Xaml.Application	RuntimeClass	Microsoft.UI.Xaml.IApplicationOverrides	System.Object
            Microsoft.UI.Xaml.IApplicationOverrides	Interface
            Sample.App	RuntimeClass	Microsoft.UI.Xaml.IApplicationOverrides	Microsoft.UI.Xaml.Application
            """.trimIndent(),
        )

        KotlinWinRTAuthoringScannerCli.main(
            arrayOf(
                "--metadata-index",
                metadataIndex.toString(),
                "--output",
                output.toString(),
                "--source-root",
                root.toString(),
            ),
        )

        assertEquals(
            "Sample\tApp\tSample.App\tMicrosoft.UI.Xaml.Application\tMicrosoft.UI.Xaml.IApplicationOverrides\tMicrosoft.UI.Xaml.IApplicationOverrides\ttrue\t\t\n",
            output.readText(),
        )
    }

    @Test
    fun rejects_generic_authored_runtime_class_candidates() {
        val root = Files.createTempDirectory(temporary.root.toPath(), "kotlin-winrt-authoring-generic-scan-")
        val metadataIndex = Files.createTempFile(temporary.root.toPath(), "kotlin-winrt-metadata-index-", ".tsv")
        val output = Files.createTempFile(temporary.root.toPath(), "kotlin-winrt-authoring-candidates-", ".tsv")
        root.resolve("Sample.kt").writeText(
            """
            package sample

            import windows.foundation.IStringable

            class GenericStringableThing<T> : IStringable
            """.trimIndent(),
        )
        metadataIndex.writeText("Windows.Foundation.IStringable\tInterface\n")

        val error = runCatching {
            KotlinWinRTAuthoringScannerCli.main(
                arrayOf(
                    "--metadata-index",
                    metadataIndex.toString(),
                    "--output",
                    output.toString(),
                    "--source-root",
                    root.toString(),
                ),
            )
        }.exceptionOrNull()

        assertNotNull(error)
        assertTrue(error is IllegalArgumentException)
        assertTrue(
            error!!.message.orEmpty(),
            error.message.orEmpty().contains("must not be generic"),
        )
    }

    @Test
    fun rejects_non_class_authored_runtime_class_candidates() {
        val root = Files.createTempDirectory(temporary.root.toPath(), "kotlin-winrt-authoring-interface-scan-")
        val metadataIndex = Files.createTempFile(temporary.root.toPath(), "kotlin-winrt-metadata-index-", ".tsv")
        val output = Files.createTempFile(temporary.root.toPath(), "kotlin-winrt-authoring-candidates-", ".tsv")
        root.resolve("Sample.kt").writeText(
            """
            package sample

            import windows.foundation.IStringable

            interface StringableContract : IStringable
            """.trimIndent(),
        )
        metadataIndex.writeText("Windows.Foundation.IStringable\tInterface\n")

        val error = runCatching {
            KotlinWinRTAuthoringScannerCli.main(
                arrayOf(
                    "--metadata-index",
                    metadataIndex.toString(),
                    "--output",
                    output.toString(),
                    "--source-root",
                    root.toString(),
                ),
            )
        }.exceptionOrNull()

        assertNotNull(error)
        assertTrue(error is IllegalArgumentException)
        assertTrue(
            error!!.message.orEmpty(),
            error.message.orEmpty().contains("must be a concrete Kotlin class"),
        )
    }

    @Test
    fun rejects_value_class_authored_runtime_class_candidates() {
        val root = Files.createTempDirectory(temporary.root.toPath(), "kotlin-winrt-authoring-value-class-scan-")
        val metadataIndex = Files.createTempFile(temporary.root.toPath(), "kotlin-winrt-metadata-index-", ".tsv")
        val output = Files.createTempFile(temporary.root.toPath(), "kotlin-winrt-authoring-candidates-", ".tsv")
        root.resolve("Sample.kt").writeText(
            """
            package sample

            import windows.foundation.IStringable

            @JvmInline
            value class ValueStringableThing(val value: String) : IStringable
            """.trimIndent(),
        )
        metadataIndex.writeText("Windows.Foundation.IStringable\tInterface\n")

        val error = runCatching {
            KotlinWinRTAuthoringScannerCli.main(
                arrayOf(
                    "--metadata-index",
                    metadataIndex.toString(),
                    "--output",
                    output.toString(),
                    "--source-root",
                    root.toString(),
                ),
            )
        }.exceptionOrNull()

        assertNotNull(error)
        assertTrue(error is IllegalArgumentException)
        assertTrue(
            error!!.message.orEmpty(),
            error.message.orEmpty().contains("must not be a Kotlin value class"),
        )
    }

    @Test
    fun rejects_unsealed_authored_runtime_class_candidates() {
        val root = Files.createTempDirectory(temporary.root.toPath(), "kotlin-winrt-authoring-unsealed-scan-")
        val metadataIndex = Files.createTempFile(temporary.root.toPath(), "kotlin-winrt-metadata-index-", ".tsv")
        val output = Files.createTempFile(temporary.root.toPath(), "kotlin-winrt-authoring-candidates-", ".tsv")
        root.resolve("Sample.kt").writeText(
            """
            package sample

            import windows.foundation.IStringable

            open class OpenStringableThing : IStringable
            """.trimIndent(),
        )
        metadataIndex.writeText("Windows.Foundation.IStringable\tInterface\n")

        val error = runCatching {
            KotlinWinRTAuthoringScannerCli.main(
                arrayOf(
                    "--metadata-index",
                    metadataIndex.toString(),
                    "--output",
                    output.toString(),
                    "--source-root",
                    root.toString(),
                ),
            )
        }.exceptionOrNull()

        assertNotNull(error)
        assertTrue(error is IllegalArgumentException)
        assertTrue(
            error!!.message.orEmpty(),
            error.message.orEmpty().contains("must be final"),
        )
    }

    @Test
    fun rejects_public_authored_runtime_class_candidates_without_default_constructor() {
        val root = Files.createTempDirectory(temporary.root.toPath(), "kotlin-winrt-authoring-constructor-scan-")
        val metadataIndex = Files.createTempFile(temporary.root.toPath(), "kotlin-winrt-metadata-index-", ".tsv")
        val output = Files.createTempFile(temporary.root.toPath(), "kotlin-winrt-authoring-candidates-", ".tsv")
        root.resolve("Sample.kt").writeText(
            """
            package sample

            import windows.foundation.IStringable

            class StringableThing(private val value: String) : IStringable
            """.trimIndent(),
        )
        metadataIndex.writeText("Windows.Foundation.IStringable\tInterface\n")

        val error = runCatching {
            KotlinWinRTAuthoringScannerCli.main(
                arrayOf(
                    "--metadata-index",
                    metadataIndex.toString(),
                    "--output",
                    output.toString(),
                    "--source-root",
                    root.toString(),
                ),
            )
        }.exceptionOrNull()

        assertNotNull(error)
        assertTrue(error is IllegalArgumentException)
        assertTrue(
            error!!.message.orEmpty(),
            error.message.orEmpty().contains("must declare an accessible zero-argument constructor for default activation"),
        )
    }

    @Test
    fun rejects_duplicate_authored_type_candidates() {
        val root = Files.createTempDirectory(temporary.root.toPath(), "kotlin-winrt-authoring-duplicate-scan-")
        val sourceRootA = root.resolve("a")
        val sourceRootB = root.resolve("b")
        Files.createDirectories(sourceRootA)
        Files.createDirectories(sourceRootB)
        val metadataIndex = Files.createTempFile(temporary.root.toPath(), "kotlin-winrt-metadata-index-", ".tsv")
        val output = Files.createTempFile(temporary.root.toPath(), "kotlin-winrt-authoring-candidates-", ".tsv")
        val source = """
            package sample

            import windows.foundation.IStringable

            class StringableThing : IStringable
        """.trimIndent()
        sourceRootA.resolve("Sample.kt").writeText(source)
        sourceRootB.resolve("Sample.kt").writeText(source)
        metadataIndex.writeText("Windows.Foundation.IStringable\tInterface\n")

        val error = runCatching {
            KotlinWinRTAuthoringScannerCli.main(
                arrayOf(
                    "--metadata-index",
                    metadataIndex.toString(),
                    "--output",
                    output.toString(),
                    "--source-root",
                    sourceRootA.toString(),
                    "--source-root",
                    sourceRootB.toString(),
                ),
            )
        }.exceptionOrNull()

        assertNotNull(error)
        assertTrue(error is IllegalArgumentException)
        assertTrue(
            error!!.message.orEmpty(),
            error.message.orEmpty().contains("duplicate authored type candidates: sample.StringableThing"),
        )
    }

    @Test
    fun scans_internal_winui_runtime_class_for_local_type_details() {
        val root = Files.createTempDirectory(temporary.root.toPath(), "kotlin-winrt-authoring-scan-internal-")
        val metadataIndex = Files.createTempFile(temporary.root.toPath(), "kotlin-winrt-metadata-index-", ".tsv")
        val output = Files.createTempFile(temporary.root.toPath(), "kotlin-winrt-authoring-candidates-", ".tsv")
        root.resolve("Sample.kt").writeText(
            """
            package sample

            import microsoft.ui.xaml.controls.ContentControl

            internal class RootContentControl : ContentControl()

            private class PrivateContentControl : ContentControl()
            """.trimIndent(),
        )
        metadataIndex.writeText(
            """
            Microsoft.UI.Xaml.Controls.ContentControl	RuntimeClass	Microsoft.UI.Xaml.Controls.IContentControlOverrides
            Microsoft.UI.Xaml.Controls.IContentControlOverrides	Interface
            """.trimIndent(),
        )

        KotlinWinRTAuthoringScannerCli.main(
            arrayOf(
                "--metadata-index",
                metadataIndex.toString(),
                "--output",
                output.toString(),
                "--source-root",
                root.toString(),
            ),
        )

        assertEquals(
            "sample\tRootContentControl\tsample.RootContentControl\tMicrosoft.UI.Xaml.Controls.ContentControl\tMicrosoft.UI.Xaml.Controls.IContentControlOverrides\tMicrosoft.UI.Xaml.Controls.IContentControlOverrides\tfalse",
            output.readText().trimEnd(),
        )
    }

    @Test
    fun scans_authored_runtime_class_annotation_metadata_without_runtime_reflection() {
        val root = Files.createTempDirectory(temporary.root.toPath(), "kotlin-winrt-authoring-annotation-scan-")
        val metadataIndex = Files.createTempFile(temporary.root.toPath(), "kotlin-winrt-metadata-index-", ".tsv")
        val output = Files.createTempFile(temporary.root.toPath(), "kotlin-winrt-authoring-candidates-", ".tsv")
        root.resolve("Sample.kt").writeText(
            """
            package sample

            import io.github.composefluent.winrt.runtime.WinRTAuthoredRuntimeClass

            @WinRTAuthoredRuntimeClass(
                baseClassName = "Microsoft.UI.Xaml.Controls.ContentControl",
                interfaceNames = ["Windows.Foundation.IStringable"],
                overridableInterfaceNames = ["Microsoft.UI.Xaml.Controls.IContentControlOverrides"],
                activatableFactoryInterfaceName = "Sample.IWidgetFactory",
                staticFactoryInterfaceNames = ["Sample.IWidgetStatics"],
            )
            class LocalContentControl
            """.trimIndent(),
        )
        metadataIndex.writeText(
            """
            Microsoft.UI.Xaml.Controls.ContentControl	RuntimeClass	Microsoft.UI.Xaml.Controls.IContentControlOverrides
            Microsoft.UI.Xaml.Controls.IContentControlOverrides	Interface
            Sample.IWidgetFactory	Interface
            Sample.IWidgetStatics	Interface
            Windows.Foundation.IStringable	Interface
            """.trimIndent(),
        )

        KotlinWinRTAuthoringScannerCli.main(
            arrayOf(
                "--metadata-index",
                metadataIndex.toString(),
                "--output",
                output.toString(),
                "--source-root",
                root.toString(),
            ),
        )

        assertEquals(
            "sample\tLocalContentControl\tsample.LocalContentControl\tMicrosoft.UI.Xaml.Controls.ContentControl\tMicrosoft.UI.Xaml.Controls.IContentControlOverrides;Windows.Foundation.IStringable\tMicrosoft.UI.Xaml.Controls.IContentControlOverrides\ttrue\tSample.IWidgetFactory\tSample.IWidgetStatics",
            output.readText().trimEnd(),
        )
    }

    @Test
    fun scans_multiple_authored_runtime_class_annotations_with_projection_style_metadata_names() {
        val root = Files.createTempDirectory(temporary.root.toPath(), "kotlin-winrt-authoring-multiple-annotation-scan-")
        val metadataIndex = Files.createTempFile(temporary.root.toPath(), "kotlin-winrt-metadata-index-", ".tsv")
        val output = Files.createTempFile(temporary.root.toPath(), "kotlin-winrt-authoring-candidates-", ".tsv")
        root.resolve("Sample.kt").writeText(
            """
            package sample

            import io.github.composefluent.winrt.runtime.WinRTAuthoredRuntimeClass

            @WinRTAuthoredRuntimeClass(interfaceNames = ["windows.foundation.IClosable"])
            class NativeClosableThing

            @WinRTAuthoredRuntimeClass(interfaceNames = ["windows.foundation.IStringable"])
            class NativeStringableThing

            @WinRTAuthoredRuntimeClass(
                interfaceNames = ["windows.data.json.IJsonValue"],
                staticFactoryInterfaceNames = ["windows.data.json.IJsonValueStatics"],
            )
            class NativeJsonValueThing
            """.trimIndent(),
        )
        metadataIndex.writeText(
            """
            Windows.Data.Json.IJsonValue	Interface
            Windows.Data.Json.IJsonValueStatics	Interface
            Windows.Foundation.IClosable	Interface
            Windows.Foundation.IStringable	Interface
            """.trimIndent(),
        )

        KotlinWinRTAuthoringScannerCli.main(
            arrayOf(
                "--metadata-index",
                metadataIndex.toString(),
                "--output",
                output.toString(),
                "--source-root",
                root.toString(),
            ),
        )

        assertEquals(
            listOf(
                KotlinWinRTAuthoredTypeCandidate(
                    packageName = "sample",
                    className = "NativeClosableThing",
                    sourceTypeName = "sample.NativeClosableThing",
                    winRTBaseClassName = null,
                    winRTInterfaceNames = listOf("Windows.Foundation.IClosable"),
                    overridableInterfaceNames = emptyList(),
                ),
                KotlinWinRTAuthoredTypeCandidate(
                    packageName = "sample",
                    className = "NativeJsonValueThing",
                    sourceTypeName = "sample.NativeJsonValueThing",
                    winRTBaseClassName = null,
                    winRTInterfaceNames = listOf("Windows.Data.Json.IJsonValue"),
                    overridableInterfaceNames = emptyList(),
                    staticFactoryInterfaceNames = listOf("Windows.Data.Json.IJsonValueStatics"),
                ),
                KotlinWinRTAuthoredTypeCandidate(
                    packageName = "sample",
                    className = "NativeStringableThing",
                    sourceTypeName = "sample.NativeStringableThing",
                    winRTBaseClassName = null,
                    winRTInterfaceNames = listOf("Windows.Foundation.IStringable"),
                    overridableInterfaceNames = emptyList(),
                ),
            ),
            KotlinWinRTAuthoringCandidateFile.read(output),
        )
    }

    @Test
    fun scans_fixture_shaped_authored_runtime_class_annotations() {
        val root = Files.createTempDirectory(temporary.root.toPath(), "kotlin-winrt-authoring-fixture-shaped-annotation-scan-")
        val metadataIndex = Files.createTempFile(temporary.root.toPath(), "kotlin-winrt-metadata-index-", ".tsv")
        val output = Files.createTempFile(temporary.root.toPath(), "kotlin-winrt-authoring-candidates-", ".tsv")
        root.resolve("Sample.kt").writeText(
            """
            package sample

            import io.github.composefluent.winrt.runtime.WinRTAuthoredRuntimeClass
            import io.github.composefluent.winrt.runtime.AsyncInfo
            import io.github.composefluent.winrt.runtime.EventRegistrationToken
            import io.github.composefluent.winrt.runtime.EventRegistrationTokenTable
            import io.github.composefluent.winrt.runtime.PlatformAbi
            import io.github.composefluent.winrt.runtime.WinRTAsyncOperationReference
            import io.github.composefluent.winrt.runtime.WinRTAsyncResultWriter
            import io.github.composefluent.winrt.runtime.WinRTTypeSignature
            import windows.data.json.JsonArray
            import windows.data.json.JsonObject
            import windows.data.json.JsonValue
            import windows.data.json.JsonValueType
            import windows.foundation.collections.MapChangedEventHandler
            import windows.storage.streams.ByteOrder
            import windows.storage.streams.IBuffer
            import windows.storage.streams.IInputStream
            import windows.storage.streams.InputStreamOptions
            import windows.storage.streams.UnicodeEncoding
            import kotlin.time.Duration
            import kotlin.time.Instant

            @WinRTAuthoredRuntimeClass(interfaceNames = ["windows.foundation.IClosable"])
            class NativeClosableThing {
                fun close() = Unit
            }

            @WinRTAuthoredRuntimeClass(interfaceNames = ["windows.foundation.IStringable"])
            class NativeStringableThing {
                override fun toString(): String = "NativeStringableThing"
            }

            @WinRTAuthoredRuntimeClass(
                interfaceNames = ["windows.data.json.IJsonValue"],
                staticFactoryInterfaceNames = ["windows.data.json.IJsonValueStatics"],
            )
            class NativeJsonValueThing private constructor(
                private val value: String,
            ) {
                constructor() : this("NativeJsonValueThing")
                val valueType: JsonValueType
                    get() = JsonValueType.String

                fun stringify(): String = "\"${'$'}value\""

                fun getString(): String = value

                companion object {
                    fun parse(input: String): NativeJsonValueThing = NativeJsonValueThing(input)
                }
            }
            """.trimIndent(),
        )
        metadataIndex.writeText(
            """
            Windows.Data.Json.IJsonValue	Interface
            Windows.Data.Json.IJsonValueStatics	Interface
            Windows.Foundation.IClosable	Interface
            Windows.Foundation.IStringable	Interface
            """.trimIndent(),
        )

        KotlinWinRTAuthoringScannerCli.main(
            arrayOf(
                "--metadata-index",
                metadataIndex.toString(),
                "--output",
                output.toString(),
                "--source-root",
                root.toString(),
            ),
        )

        assertEquals(
            listOf(
                "sample.NativeClosableThing",
                "sample.NativeJsonValueThing",
                "sample.NativeStringableThing",
            ),
            KotlinWinRTAuthoringCandidateFile.read(output).map { candidate -> candidate.sourceTypeName },
        )
    }

    @Test
    fun scans_fixture_shaped_annotations_next_to_inherited_winui_authored_class() {
        val root = Files.createTempDirectory(temporary.root.toPath(), "kotlin-winrt-authoring-fixture-source-root-scan-")
        val metadataIndex = Files.createTempFile(temporary.root.toPath(), "kotlin-winrt-metadata-index-", ".tsv")
        val output = Files.createTempFile(temporary.root.toPath(), "kotlin-winrt-authoring-candidates-", ".tsv")
        root.resolve("NativeClosableThing.kt").writeText(
            """
            package sample

            import io.github.composefluent.winrt.runtime.WinRTAuthoredRuntimeClass
            import io.github.composefluent.winrt.runtime.AsyncInfo
            import io.github.composefluent.winrt.runtime.EventRegistrationToken
            import io.github.composefluent.winrt.runtime.EventRegistrationTokenTable
            import io.github.composefluent.winrt.runtime.PlatformAbi
            import io.github.composefluent.winrt.runtime.WinRTAsyncOperationReference
            import io.github.composefluent.winrt.runtime.WinRTAsyncResultWriter
            import io.github.composefluent.winrt.runtime.WinRTOut
            import io.github.composefluent.winrt.runtime.WinRTTypeSignature
            import windows.data.json.JsonArray
            import windows.data.json.JsonObject
            import windows.data.json.JsonValue
            import windows.data.json.JsonValueType
            import windows.foundation.collections.MapChangedEventHandler
            import windows.storage.streams.ByteOrder
            import windows.storage.streams.IBuffer
            import windows.storage.streams.IInputStream
            import windows.storage.streams.InputStreamOptions
            import windows.storage.streams.UnicodeEncoding
            import kotlin.time.Duration
            import kotlin.time.Instant

            @WinRTAuthoredRuntimeClass(interfaceNames = ["windows.foundation.IClosable"])
            class NativeClosableThing {
                fun close() = Unit
            }

            @WinRTAuthoredRuntimeClass(interfaceNames = ["windows.foundation.IStringable"])
            class NativeStringableThing {
                override fun toString(): String = "NativeStringableThing"
            }

            @WinRTAuthoredRuntimeClass(
                interfaceNames = ["windows.data.json.IJsonValue"],
                staticFactoryInterfaceNames = ["windows.data.json.IJsonValueStatics"],
            )
            class NativeJsonValueThing private constructor(
                private val value: String,
            ) {
                constructor() : this("NativeJsonValueThing")
                val valueType: JsonValueType
                    get() = JsonValueType.String

                fun stringify(): String = "\"${'$'}value\""

                fun getString(): String = value

                fun getNumber(): Double = 42.5

                fun getBoolean(): Boolean = true

                fun getArray(): JsonArray = JsonArray()

                fun getObject(): JsonObject = JsonObject()

                companion object {
                    fun parse(input: String): NativeJsonValueThing = NativeJsonValueThing(input)

                    fun tryParse(input: String, result: WinRTOut<JsonValue>): Boolean {
                        if (input.isEmpty()) return false
                        result.value = JsonValue.createStringValue(input)
                        return true
                    }

                    fun createBooleanValue(input: Boolean): NativeJsonValueThing = NativeJsonValueThing(input.toString())

                    fun createNumberValue(input: Double): NativeJsonValueThing = NativeJsonValueThing(input.toString())

                    fun createStringValue(input: String): NativeJsonValueThing = NativeJsonValueThing(input)
                }
            }

            @WinRTAuthoredRuntimeClass(interfaceNames = ["windows.storage.streams.IDataReader"])
            class NativeDataReaderThing {
                val unconsumedBufferLength: UInt
                    get() = 4u

                var unicodeEncoding: UnicodeEncoding = UnicodeEncoding.Utf8

                var byteOrder: ByteOrder = ByteOrder.LittleEndian

                var inputStreamOptions: InputStreamOptions = InputStreamOptions.Metadata.None

                fun readByte(): UByte = 0x41u

                fun readBytes(value: Array<UByte>) {
                    val bytes = arrayOf(0x57u, 0x69u, 0x6Eu, 0x52u).map { it.toUByte() }
                    value.indices.forEach { index ->
                        value[index] = bytes.getOrElse(index) { 0u.toUByte() }
                    }
                }

                fun readBuffer(length: UInt): IBuffer {
                    throw UnsupportedOperationException("NativeDataReaderThing does not expose readBuffer.")
                }

                fun readBoolean(): Boolean = true

                fun readGuid() = io.github.composefluent.winrt.runtime.Guid("11111111-2222-3333-4444-555555555555")

                fun readInt16(): Short = 16

                fun readInt32(): Int = 32

                fun readInt64(): Long = 64

                fun readUInt16(): UShort = 16u

                fun readUInt32(): UInt = 32u

                fun readUInt64(): ULong = 64u

                fun readSingle(): Float = 1.25f

                fun readDouble(): Double = 2.5

                fun readString(codeUnitCount: UInt): String = "WinR".take(codeUnitCount.toInt())

                fun readDateTime(): Instant =
                    Instant.fromEpochSeconds(1_700_000_000L, 123_456_700)

                fun readTimeSpan(): Duration =
                    Duration.parse("PT1H2M3.4567S")

                fun loadAsync(count: UInt): WinRTAsyncOperationReference<UInt> =
                    AsyncInfo.fromResult(
                        result = count.coerceAtMost(unconsumedBufferLength),
                        resultSignature = WinRTTypeSignature.uint32(),
                        resultWriter = WinRTAsyncResultWriter { value, resultOut ->
                            PlatformAbi.writeInt32(resultOut, value.toInt())
                        },
                    )

                fun detachBuffer(): IBuffer {
                    throw UnsupportedOperationException("NativeDataReaderThing does not expose detachBuffer.")
                }

                fun detachStream(): IInputStream {
                    throw UnsupportedOperationException("NativeDataReaderThing does not expose detachStream.")
                }
            }

            @WinRTAuthoredRuntimeClass(interfaceNames = ["windows.foundation.collections.IPropertySet"])
            class NativePropertySetThing {
                private val values = linkedMapOf<String, Any?>("existing" to "value")
                private val mapChangedHandlers =
                    EventRegistrationTokenTable.create<MapChangedEventHandler<String, Any?>>()

                val size: UInt
                    get() = values.size.toUInt()

                fun lookup(key: String): Any? = values.getValue(key)

                fun hasKey(key: String): Boolean = values.containsKey(key)

                fun getView(): Map<String, Any?> = values.toMap()

                fun iterator(): Iterator<Map.Entry<String, Any?>> =
                    values.entries.map { entry -> object : Map.Entry<String, Any?> {
                        override val key: String = entry.key
                        override val value: Any? = entry.value
                    } }.iterator()

                fun insert(key: String, value: Any?): Boolean {
                    val replaced = values.containsKey(key)
                    values[key] = value
                    return replaced
                }

                fun remove(key: String) {
                    values.remove(key)
                }

                fun clear() {
                    values.clear()
                }

                fun addMapChanged(handler: MapChangedEventHandler<String, Any?>): EventRegistrationToken =
                    mapChangedHandlers.addEventHandler(handler)

                fun removeMapChanged(token: EventRegistrationToken) {
                    mapChangedHandlers.removeEventHandler(token)
                }
            }
            """.trimIndent(),
        )
        root.resolve("NativeContentControlThing.kt").writeText(
            """
            package sample

            import microsoft.ui.xaml.controls.ContentControl

            class NativeContentControlThing : ContentControl() {
                init {
                    content = "NativeContentControlThing"
                }
            }
            """.trimIndent(),
        )
        metadataIndex.writeText(
            """
            Microsoft.UI.Xaml.Controls.ContentControl	RuntimeClass	Microsoft.UI.Xaml.Controls.IContentControlOverrides	Microsoft.UI.Xaml.Controls.Control
            Microsoft.UI.Xaml.Controls.Control	RuntimeClass	Microsoft.UI.Xaml.Controls.IControlOverrides	Microsoft.UI.Xaml.FrameworkElement
            Microsoft.UI.Xaml.FrameworkElement	RuntimeClass	Microsoft.UI.Xaml.IFrameworkElementOverrides	Microsoft.UI.Xaml.UIElement
            Microsoft.UI.Xaml.UIElement	RuntimeClass	Microsoft.UI.Xaml.IUIElementOverrides	Object
            Microsoft.UI.Xaml.Controls.IContentControlOverrides	Interface
            Microsoft.UI.Xaml.Controls.IControlOverrides	Interface
            Microsoft.UI.Xaml.IFrameworkElementOverrides	Interface
            Microsoft.UI.Xaml.IUIElementOverrides	Interface
            Object	RuntimeClass
            Windows.Data.Json.IJsonValue	Interface
            Windows.Data.Json.IJsonValueStatics	Interface
            Windows.Foundation.Collections.IPropertySet	Interface
            Windows.Foundation.IClosable	Interface
            Windows.Foundation.IStringable	Interface
            Windows.Storage.Streams.IDataReader	Interface
            sample.NativeContentControlThing	RuntimeClass	Microsoft.UI.Xaml.Controls.IContentControlOverrides;Microsoft.UI.Xaml.Controls.IControlOverrides;Microsoft.UI.Xaml.IFrameworkElementOverrides;Microsoft.UI.Xaml.IUIElementOverrides	Microsoft.UI.Xaml.Controls.ContentControl
            """.trimIndent(),
        )

        KotlinWinRTAuthoringScannerCli.main(
            arrayOf(
                "--metadata-index",
                metadataIndex.toString(),
                "--output",
                output.toString(),
                "--source-root",
                root.toString(),
            ),
        )

        assertEquals(
            listOf(
                "sample.NativeClosableThing",
                "sample.NativeContentControlThing",
                "sample.NativeDataReaderThing",
                "sample.NativeJsonValueThing",
                "sample.NativePropertySetThing",
                "sample.NativeStringableThing",
            ),
            KotlinWinRTAuthoringCandidateFile.read(output).map { candidate -> candidate.sourceTypeName },
        )
    }

    @Test
    fun scans_native_component_fixture_authored_runtime_class_annotations() {
        val root = Path.of("..", "winrt-authoring", "native-component-fixture", "src", "winuiMain", "kotlin")
            .toAbsolutePath()
            .normalize()
        val metadataIndex = Files.createTempFile(temporary.root.toPath(), "kotlin-winrt-metadata-index-", ".tsv")
        val output = Files.createTempFile(temporary.root.toPath(), "kotlin-winrt-authoring-candidates-", ".tsv")
        metadataIndex.writeText(
            """
            Microsoft.UI.Xaml.Controls.ContentControl	RuntimeClass	Microsoft.UI.Xaml.Controls.IContentControlOverrides	Microsoft.UI.Xaml.Controls.Control
            Microsoft.UI.Xaml.Controls.Control	RuntimeClass	Microsoft.UI.Xaml.Controls.IControlOverrides	Microsoft.UI.Xaml.FrameworkElement
            Microsoft.UI.Xaml.FrameworkElement	RuntimeClass	Microsoft.UI.Xaml.IFrameworkElementOverrides	Microsoft.UI.Xaml.UIElement
            Microsoft.UI.Xaml.UIElement	RuntimeClass	Microsoft.UI.Xaml.IUIElementOverrides	Object
            Microsoft.UI.Xaml.Controls.IContentControlOverrides	Interface
            Microsoft.UI.Xaml.Controls.IControlOverrides	Interface
            Microsoft.UI.Xaml.IFrameworkElementOverrides	Interface
            Microsoft.UI.Xaml.IUIElementOverrides	Interface
            Object	RuntimeClass
            Windows.Data.Json.IJsonValue	Interface
            Windows.Data.Json.IJsonValueStatics	Interface
            Windows.Foundation.Collections.IPropertySet	Interface
            Windows.Foundation.IClosable	Interface
            Windows.Foundation.IStringable	Interface
            Windows.Storage.Streams.IDataReader	Interface
            sample.NativeContentControlThing	RuntimeClass	Microsoft.UI.Xaml.Controls.IContentControlOverrides;Microsoft.UI.Xaml.Controls.IControlOverrides;Microsoft.UI.Xaml.IFrameworkElementOverrides;Microsoft.UI.Xaml.IUIElementOverrides	Microsoft.UI.Xaml.Controls.ContentControl
            """.trimIndent(),
        )

        KotlinWinRTAuthoringScannerCli.main(
            arrayOf(
                "--metadata-index",
                metadataIndex.toString(),
                "--output",
                output.toString(),
                "--source-root",
                root.toString(),
            ),
        )

        assertEquals(
            listOf(
                "sample.NativeClosableThing",
                "sample.NativeContentControlThing",
                "sample.NativeDataReaderThing",
                "sample.NativeJsonValueThing",
                "sample.NativePropertySetThing",
                "sample.NativeStringableThing",
            ),
            KotlinWinRTAuthoringCandidateFile.read(output).map { candidate -> candidate.sourceTypeName },
        )
    }

    @Test
    fun scans_authored_runtime_class_annotation_positional_metadata() {
        val root = Files.createTempDirectory(temporary.root.toPath(), "kotlin-winrt-authoring-annotation-positional-scan-")
        val metadataIndex = Files.createTempFile(temporary.root.toPath(), "kotlin-winrt-metadata-index-", ".tsv")
        val output = Files.createTempFile(temporary.root.toPath(), "kotlin-winrt-authoring-candidates-", ".tsv")
        root.resolve("Sample.kt").writeText(
            """
            package sample

            import io.github.composefluent.winrt.runtime.WinRTAuthoredRuntimeClass

            @WinRTAuthoredRuntimeClass(
                "Microsoft.UI.Xaml.Controls.ContentControl",
                ["Windows.Foundation.IStringable"],
                ["Microsoft.UI.Xaml.Controls.IContentControlOverrides"],
            )
            class LocalContentControl
            """.trimIndent(),
        )
        metadataIndex.writeText(
            """
            Microsoft.UI.Xaml.Controls.ContentControl	RuntimeClass	Microsoft.UI.Xaml.Controls.IContentControlOverrides
            Microsoft.UI.Xaml.Controls.IContentControlOverrides	Interface
            Windows.Foundation.IStringable	Interface
            """.trimIndent(),
        )

        KotlinWinRTAuthoringScannerCli.main(
            arrayOf(
                "--metadata-index",
                metadataIndex.toString(),
                "--output",
                output.toString(),
                "--source-root",
                root.toString(),
            ),
        )

        assertEquals(
            "sample\tLocalContentControl\tsample.LocalContentControl\tMicrosoft.UI.Xaml.Controls.ContentControl\tMicrosoft.UI.Xaml.Controls.IContentControlOverrides;Windows.Foundation.IStringable\tMicrosoft.UI.Xaml.Controls.IContentControlOverrides\ttrue",
            output.readText().trimEnd(),
        )
    }

    @Test
    fun ignores_unresolved_local_authored_runtime_class_annotation_names() {
        val root = Files.createTempDirectory(temporary.root.toPath(), "kotlin-winrt-authoring-local-annotation-scan-")
        val metadataIndex = Files.createTempFile(temporary.root.toPath(), "kotlin-winrt-metadata-index-", ".tsv")
        val output = Files.createTempFile(temporary.root.toPath(), "kotlin-winrt-authoring-candidates-", ".tsv")
        root.resolve("Sample.kt").writeText(
            """
            package sample

            annotation class WinRTAuthoredRuntimeClass(
                val interfaceNames: Array<String> = [],
            )

            @WinRTAuthoredRuntimeClass(interfaceNames = ["Windows.Foundation.IStringable"])
            class LocalShape
            """.trimIndent(),
        )
        metadataIndex.writeText("Windows.Foundation.IStringable\tInterface\n")

        KotlinWinRTAuthoringScannerCli.main(
            arrayOf(
                "--metadata-index",
                metadataIndex.toString(),
                "--output",
                output.toString(),
                "--source-root",
                root.toString(),
            ),
        )

        assertEquals("", output.readText())
    }

    @Test
    fun rejects_authored_runtime_class_annotation_unknown_metadata_type() {
        val root = Files.createTempDirectory(temporary.root.toPath(), "kotlin-winrt-authoring-annotation-missing-scan-")
        val metadataIndex = Files.createTempFile(temporary.root.toPath(), "kotlin-winrt-metadata-index-", ".tsv")
        val output = Files.createTempFile(temporary.root.toPath(), "kotlin-winrt-authoring-candidates-", ".tsv")
        root.resolve("Sample.kt").writeText(
            """
            package sample

            @io.github.composefluent.winrt.runtime.WinRTAuthoredRuntimeClass(
                interfaceNames = ["Sample.MissingInterface"],
            )
            class LocalShape
            """.trimIndent(),
        )
        metadataIndex.writeText("Sample.IShapeOverrides\tInterface\n")

        val error = runCatching {
            KotlinWinRTAuthoringScannerCli.main(
                arrayOf(
                    "--metadata-index",
                    metadataIndex.toString(),
                    "--output",
                    output.toString(),
                    "--source-root",
                    root.toString(),
                ),
            )
        }.exceptionOrNull()

        assertNotNull(error)
        assertTrue(error is IllegalArgumentException)
        assertTrue(
            error!!.message.orEmpty(),
            error.message.orEmpty().contains("annotation references unknown WinRT metadata type Sample.MissingInterface"),
        )
    }

    @Test
    fun rejects_authored_runtime_class_annotation_metadata_kind_mismatches() {
        val root = Files.createTempDirectory(temporary.root.toPath(), "kotlin-winrt-authoring-annotation-kind-scan-")
        val metadataIndex = Files.createTempFile(temporary.root.toPath(), "kotlin-winrt-metadata-index-", ".tsv")
        val output = Files.createTempFile(temporary.root.toPath(), "kotlin-winrt-authoring-candidates-", ".tsv")
        root.resolve("Sample.kt").writeText(
            """
            package sample

            @io.github.composefluent.winrt.runtime.WinRTAuthoredRuntimeClass(
                interfaceNames = ["Microsoft.UI.Xaml.Application"],
            )
            class LocalShape
            """.trimIndent(),
        )
        metadataIndex.writeText(
            """
            Microsoft.UI.Xaml.Application	RuntimeClass	Microsoft.UI.Xaml.IApplicationOverrides
            Microsoft.UI.Xaml.IApplicationOverrides	Interface
            """.trimIndent(),
        )

        val error = runCatching {
            KotlinWinRTAuthoringScannerCli.main(
                arrayOf(
                    "--metadata-index",
                    metadataIndex.toString(),
                    "--output",
                    output.toString(),
                    "--source-root",
                    root.toString(),
                ),
            )
        }.exceptionOrNull()

        assertNotNull(error)
        assertTrue(error is IllegalArgumentException)
        assertTrue(
            error!!.message.orEmpty(),
            error.message.orEmpty().contains("annotation interfaceNames must reference WinRT interfaces"),
        )
    }

    @Test
    fun rejects_authored_runtime_class_annotation_metadata_resolved_only_by_source_imports() {
        val root = Files.createTempDirectory(temporary.root.toPath(), "kotlin-winrt-authoring-annotation-import-only-scan-")
        val metadataIndex = Files.createTempFile(temporary.root.toPath(), "kotlin-winrt-metadata-index-", ".tsv")
        val output = Files.createTempFile(temporary.root.toPath(), "kotlin-winrt-authoring-candidates-", ".tsv")
        root.resolve("Sample.kt").writeText(
            """
            package sample

            import io.github.composefluent.winrt.projections.windows.foundation.IStringable
            import io.github.composefluent.winrt.runtime.WinRTAuthoredRuntimeClass

            @WinRTAuthoredRuntimeClass(interfaceNames = ["IStringable"])
            class LocalShape
            """.trimIndent(),
        )
        metadataIndex.writeText("Windows.Foundation.IStringable\tInterface\n")

        val error = runCatching {
            KotlinWinRTAuthoringScannerCli.main(
                arrayOf(
                    "--metadata-index",
                    metadataIndex.toString(),
                    "--output",
                    output.toString(),
                    "--source-root",
                    root.toString(),
                ),
            )
        }.exceptionOrNull()

        assertNotNull(error)
        assertTrue(error is IllegalArgumentException)
        assertTrue(
            error!!.message.orEmpty(),
            error.message.orEmpty().contains("annotation references unknown WinRT metadata type IStringable"),
        )
    }

    @Test
    fun rejects_blank_authored_runtime_class_annotation_metadata_elements() {
        val root = Files.createTempDirectory(temporary.root.toPath(), "kotlin-winrt-authoring-annotation-blank-scan-")
        val metadataIndex = Files.createTempFile(temporary.root.toPath(), "kotlin-winrt-metadata-index-", ".tsv")
        val output = Files.createTempFile(temporary.root.toPath(), "kotlin-winrt-authoring-candidates-", ".tsv")
        root.resolve("Sample.kt").writeText(
            """
            package sample

            import io.github.composefluent.winrt.runtime.WinRTAuthoredRuntimeClass

            @WinRTAuthoredRuntimeClass(interfaceNames = [""])
            class LocalShape
            """.trimIndent(),
        )
        metadataIndex.writeText("Windows.Foundation.IStringable\tInterface\n")

        val error = runCatching {
            KotlinWinRTAuthoringScannerCli.main(
                arrayOf(
                    "--metadata-index",
                    metadataIndex.toString(),
                    "--output",
                    output.toString(),
                    "--source-root",
                    root.toString(),
                ),
            )
        }.exceptionOrNull()

        assertNotNull(error)
        assertTrue(error is IllegalArgumentException)
        assertTrue(
            error!!.message.orEmpty(),
            error.message.orEmpty().contains("annotation references unknown WinRT metadata type "),
        )
    }

    @Test
    fun scans_inherited_winui_overridable_interfaces_for_grid_subclass() {
        val root = Files.createTempDirectory(temporary.root.toPath(), "kotlin-winrt-authoring-scan-grid-")
        val metadataIndex = Files.createTempFile(temporary.root.toPath(), "kotlin-winrt-metadata-index-", ".tsv")
        val output = Files.createTempFile(temporary.root.toPath(), "kotlin-winrt-authoring-candidates-", ".tsv")
        root.resolve("Sample.kt").writeText(
            """
            package sample

            import microsoft.ui.xaml.automation.peers.AutomationPeer
            import microsoft.ui.xaml.controls.Grid

            class SampleHostPanel : Grid() {
                override fun onCreateAutomationPeer(): AutomationPeer =
                    SampleAutomationPeer()
            }

            class SampleAutomationPeer : AutomationPeer()
            """.trimIndent(),
        )
        metadataIndex.writeText(
            """
            Microsoft.UI.Xaml.Controls.Grid	RuntimeClass		Microsoft.UI.Xaml.Controls.Panel
            Microsoft.UI.Xaml.Controls.Panel	RuntimeClass		Microsoft.UI.Xaml.FrameworkElement
            Microsoft.UI.Xaml.FrameworkElement	RuntimeClass	Microsoft.UI.Xaml.IFrameworkElementOverrides	Microsoft.UI.Xaml.UIElement
            Microsoft.UI.Xaml.UIElement	RuntimeClass	Microsoft.UI.Xaml.IUIElementOverrides	Object
            Microsoft.UI.Xaml.Automation.Peers.AutomationPeer	RuntimeClass	Microsoft.UI.Xaml.Automation.Peers.IAutomationPeerOverrides	Object
            Object	RuntimeClass	Sample.IObjectOverrides
            Microsoft.UI.Xaml.IFrameworkElementOverrides	Interface
            Microsoft.UI.Xaml.IUIElementOverrides	Interface
            Microsoft.UI.Xaml.Automation.Peers.IAutomationPeerOverrides	Interface
            Sample.IObjectOverrides	Interface
            """.trimIndent(),
        )

        KotlinWinRTAuthoringScannerCli.main(
            arrayOf(
                "--metadata-index",
                metadataIndex.toString(),
                "--output",
                output.toString(),
                "--source-root",
                root.toString(),
            ),
        )

        assertEquals(
            listOf(
                "sample\tSampleAutomationPeer\tsample.SampleAutomationPeer\tMicrosoft.UI.Xaml.Automation.Peers.AutomationPeer\tMicrosoft.UI.Xaml.Automation.Peers.IAutomationPeerOverrides\tMicrosoft.UI.Xaml.Automation.Peers.IAutomationPeerOverrides\ttrue\t\t",
                "sample\tSampleHostPanel\tsample.SampleHostPanel\tMicrosoft.UI.Xaml.Controls.Grid\tMicrosoft.UI.Xaml.IFrameworkElementOverrides;Microsoft.UI.Xaml.IUIElementOverrides\tMicrosoft.UI.Xaml.IFrameworkElementOverrides;Microsoft.UI.Xaml.IUIElementOverrides\ttrue",
            ).joinToString("\n"),
            output.readText().trimEnd(),
        )
    }

    @Test
    fun rejects_authoring_metadata_index_missing_inherited_base_type() {
        val root = Files.createTempDirectory(temporary.root.toPath(), "kotlin-winrt-authoring-missing-base-scan-")
        val metadataIndex = Files.createTempFile(temporary.root.toPath(), "kotlin-winrt-metadata-index-", ".tsv")
        val output = Files.createTempFile(temporary.root.toPath(), "kotlin-winrt-authoring-candidates-", ".tsv")
        root.resolve("Sample.kt").writeText(
            """
            package sample

            import microsoft.ui.xaml.controls.Grid

            class SampleHostPanel : Grid()
            """.trimIndent(),
        )
        metadataIndex.writeText(
            """
            Microsoft.UI.Xaml.Controls.Grid	RuntimeClass		Microsoft.UI.Xaml.Controls.Panel
            """.trimIndent(),
        )

        val error = runCatching {
            KotlinWinRTAuthoringScannerCli.main(
                arrayOf(
                    "--metadata-index",
                    metadataIndex.toString(),
                    "--output",
                    output.toString(),
                    "--source-root",
                    root.toString(),
                ),
            )
        }.exceptionOrNull()

        assertNotNull(error)
        assertTrue(error is IllegalArgumentException)
        assertTrue(
            error!!.message.orEmpty(),
            error.message.orEmpty().contains(
                "references missing base type Microsoft.UI.Xaml.Controls.Panel",
            ),
        )
    }
}
