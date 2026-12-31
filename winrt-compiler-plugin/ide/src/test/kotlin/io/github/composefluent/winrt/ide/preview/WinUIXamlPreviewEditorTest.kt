@file:OptIn(io.github.composefluent.winrt.runtime.InternalWinRTApi::class)

package io.github.composefluent.winrt.ide.preview

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import com.intellij.openapi.actionSystem.*
import com.intellij.openapi.actionSystem.impl.SimpleDataContext
import com.intellij.ide.util.PropertiesComponent
import com.intellij.openapi.components.service
import com.intellij.openapi.fileEditor.*
import com.intellij.openapi.fileEditor.TextEditorWithPreview.Layout
import com.intellij.openapi.fileEditor.ex.FileEditorProviderManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.intellij.util.ui.UIUtil
import io.github.composefluent.winrt.ide.hotreload.WinUIXamlHotReloadService
import io.github.composefluent.winrt.ide.hotreload.WinRTStaticPreviewService
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.jdom.Element
import org.jetbrains.jewel.bridge.theme.SwingBridgeTheme

/** Editor integration follows the platform's TextEditorWithPreview contract;
 * the actual WinUI renderer is exercised separately by WinRTPreviewRuntimeTest. */
class WinUIXamlPreviewEditorTest : BasePlatformTestCase() {
    fun testLastHiddenPreviewSchedulesStopAndReopeningCancelsIt() = runBlocking {
        var stops = 0
        val visibility = PreviewVisibility(this, graceMillis = 0) { stops++ }
        visibility.changed(true)
        visibility.changed(true)
        visibility.changed(false)
        yield()
        assertEquals(0, stops)
        visibility.changed(false)
        visibility.changed(true)
        yield()
        assertEquals(0, stops)
        visibility.changed(false)
        yield()
        assertEquals(1, stops)
    }

    fun testWindowBackdropNoteForPropertyAndAttribute() {
        val window = """<Window xmlns="http://schemas.microsoft.com/winfx/2006/xaml/presentation""""
        for (body in listOf("><Window.SystemBackdrop><MicaBackdrop/></Window.SystemBackdrop>", """ SystemBackdrop="{StaticResource Glass}">""", ">")) {
            val document = WinUIXamlDesignDocument.prepare("$window$body<Grid/></Window>")
            assertEquals(body != ">", document.notes.any { it.startsWith("Window.SystemBackdrop") })
        }
    }

    fun testNonvisualResourceContainersUseTheXmlEditor() {
        val provider = WinUIXamlPreviewEditorProvider()
        listOf("Application", "ResourceDictionary").forEach { root ->
            val file = myFixture.addFileToProject("$root.xaml", "<$root xmlns=\"http://schemas.microsoft.com/winfx/2006/xaml/presentation\"/>").virtualFile
            assertFalse("$root must not start an independent preview host", provider.accept(project, file))
            assertFalse(FileEditorProviderManager.getInstance().getProviders(project, file).any { it is WinUIXamlPreviewEditorProvider })
        }
        val page = myFixture.addFileToProject("Visual.xaml", "<Page xmlns=\"http://schemas.microsoft.com/winfx/2006/xaml/presentation\"/>").virtualFile
        assertTrue(provider.accept(project, page))
        val authored = myFixture.addFileToProject("Custom.xaml", "<local:Application xmlns:local=\"using:sample\"/>").virtualFile
        assertTrue("Names alone cannot classify project controls", provider.accept(project, authored))
    }

    private var previousLayout: String? = null
    override fun setUp() {
        super.setUp()
        previousLayout = PropertiesComponent.getInstance().getValue("Kotlin WinRT XAMLLayout")
        PropertiesComponent.getInstance().unsetValue("Kotlin WinRT XAMLLayout")
    }
    override fun tearDown() {
        try { PropertiesComponent.getInstance().setValue("Kotlin WinRT XAMLLayout", previousLayout) }
        finally { super.tearDown() }
    }
    private val markup = """<Page xmlns="http://schemas.microsoft.com/winfx/2006/xaml/presentation"><TextBlock Text="Preview"/></Page>"""

    fun testPreviewIsRegisteredForXaml() {
        val file = myFixture.addFileToProject("Preview.xaml", markup).virtualFile
        assertTrue(FileEditorProviderManager.getInstance().getProviders(project, file).any { it is WinUIXamlPreviewEditorProvider })
    }

    fun testNativeEditorHasPersistentTopRightModeActionsAndKeepsItsXmlDocument() {
        val file = myFixture.addFileToProject("Page.xaml", markup).virtualFile
        // LightFileEditorManager deliberately bypasses editor providers. Use
        // the actual registered provider and its native split-editor factory.
        val provider = WinUIXamlPreviewEditorProvider()
        val editor = provider.createEditor(project, file) as TextEditorWithPreview
        editor.selectNotify()
        try {
            editor.awaitTextEditor()
            assertEquals("New XAML documents open beside their automatic designer", Layout.SHOW_EDITOR_AND_PREVIEW, editor.getLayout())
            assertSame(FileDocumentManager.getInstance().getDocument(file), editor.editor.document)
            assertSame(editor, TextEditorWithPreview.getParentSplitEditor(editor.textEditor))
            assertSame(editor, TextEditorWithPreview.getParentSplitEditor(editor.previewEditor))

            val toolbars = UIUtil.uiTraverser(editor.component).filter(ActionToolbar::class.java).toList()
            val modes = listOf("EditorOnly", "EditorAndPreview", "PreviewOnly").map {
                ActionManager.getInstance().getAction("TextEditorWithPreview.Layout.$it")
            }
            assertTrue("All three native mode actions must be visible in the editor toolbar", toolbars.any { toolbar ->
                toolbar.component.isVisible && toolbar.actionGroup.getChildren(null).toList().containsAll(modes)
            })
            val context = SimpleDataContext.builder().add(CommonDataKeys.PROJECT, project)
                .add(PlatformDataKeys.FILE_EDITOR, editor).build()
            fun choose(index: Int) = modes[index].actionPerformed(AnActionEvent.createFromAnAction(
                modes[index], null, ActionPlaces.TEXT_EDITOR_WITH_PREVIEW, context))
            choose(0)
            assertEquals(Layout.SHOW_EDITOR, editor.getLayout())
            assertTrue(editor.textEditor.component.isVisible)
            assertFalse(editor.previewEditor.component.isVisible)
            choose(1)
            assertEquals(Layout.SHOW_EDITOR_AND_PREVIEW, editor.getLayout())
            assertTrue(editor.textEditor.component.isVisible && editor.previewEditor.component.isVisible)
            choose(2)
            assertEquals(Layout.SHOW_PREVIEW, editor.getLayout())
            assertFalse(editor.textEditor.component.isVisible)
            assertTrue(editor.previewEditor.component.isVisible)
            choose(0)
            assertSame(editor.textEditor.preferredFocusedComponent, editor.preferredFocusedComponent)
        } finally { editor.deselectNotify(); provider.disposeEditor(editor) }
    }

    fun testNativeStateRoundTripRestoresPreviewModeAndCaret() {
        val file = myFixture.addFileToProject("Window.xaml", markup).virtualFile
        val provider = WinUIXamlPreviewEditorProvider()
        assertEquals(FileEditorPolicy.HIDE_DEFAULT_EDITOR, provider.policy)
        val first = provider.createEditor(project, file) as TextEditorWithPreview
        val saved = Element("state")
        try {
            first.awaitTextEditor()
            first.editor.caretModel.moveToOffset(markup.indexOf("TextBlock"))
            first.setLayout(Layout.SHOW_EDITOR_AND_PREVIEW)
            provider.writeState(first.getState(FileEditorStateLevel.FULL), project, saved)
        } finally { provider.disposeEditor(first) }
        val reopened = provider.createEditor(project, file) as TextEditorWithPreview
        try {
            reopened.setState(provider.readState(saved, project, lazyOf(file)))
            reopened.awaitTextEditor()
            assertEquals(Layout.SHOW_EDITOR_AND_PREVIEW, reopened.getLayout())
            assertTrue(reopened.textEditor.component.isVisible && reopened.previewEditor.component.isVisible)
            assertEquals(markup.indexOf("TextBlock"), reopened.editor.caretModel.offset)
            reopened.setLayout(Layout.SHOW_EDITOR)
        } finally { provider.disposeEditor(reopened) }
    }

    private fun TextEditorWithPreview.awaitTextEditor() {
        component
        // Finish asynchronous markup initialization while the editor still owns its document.
        PlatformTestUtil.waitWithEventsDispatching("Loading the XML editor", { textEditor.isEditorLoaded }, 10)
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
    }

    // 263 overrides the lazy overload and returns an empty state from the old one.
    // Only 262 needs this fallback. Kotlin resolves a matching member first.
    @Suppress("EXTENSION_SHADOWED_BY_MEMBER", "DEPRECATION")
    private fun FileEditorProvider.readState(state: Element, project: Project, file: Lazy<VirtualFile>) =
        readState(state, project, file.value)

    fun testFitZoomUsesViewportAndDisplayDensity() {
        assertEquals(.5f, previewScale(800, 600, 800.0, 600.0, 2f, null))
        assertEquals(.25f, previewScale(400, 600, 800.0, 600.0, 2f, null))
        assertEquals(1f, previewScale(400, 600, 800.0, 600.0, 2f, 1f))
    }

    fun testDesignerZoomNavigationAndSelectionCentering() {
        // Microsoft XAML Designer: 12.5%–800%, Fit all and Fit selection.
        assertEquals(1f, previewZoomStep(.79f, true))
        assertEquals(.75f, previewZoomStep(.79f, false))
        assertEquals(8f, previewZoomStep(8f, true))
        assertEquals(.125f, previewZoomStep(.125f, false))
        assertEquals("12.5%", previewZoomLabel(.125f))
        assertEquals(.375f, parsePreviewZoom(" 37.5% "))
        assertNull(parsePreviewZoom("NaN"))
        assertNull(parsePreviewZoom("801"))
        assertNull(parsePreviewZoom("0"))
        val target = io.github.composefluent.winrt.runtime.WinUIXamlVisualBounds(100.0, 50.0, 200.0, 100.0)
        val factor = previewScale(800, 600, target.width, target.height, 2f, null) * 2f
        val origin = previewOrigin(800f, 600f, target, factor)
        assertEquals(0f, origin.x + target.x.toFloat() * factor)
        assertEquals(100f, origin.y + target.y.toFloat() * factor)
    }

    fun testBothNativePreviewServicesInitializeAndRemainIndependent() {
        // Regression for the packaged UI's NoSuchFieldError during composition.
        val live = project.service<WinUIXamlHotReloadService>()
        val design = project.service<WinRTStaticPreviewService>()
        assertFalse(live.state.value.connected)
        assertFalse(design.state.value.connected)
        assertNotSame(live.state, design.state)
        assertFalse(design.automatic.value)
    }

    @OptIn(ExperimentalComposeUiApi::class)
    fun testPreviewOptionsRemainReachableAtDoubleScale() {
        val file = myFixture.addFileToProject("Scaled.xaml", markup).virtualFile
        val scene = ImageComposeScene(600, 500, Density(2f))
        try {
            scene.setContent { SwingBridgeTheme { WinUIXamlPreviewPanel(project, staticFile = file.path) } }
            var frameTime = System.nanoTime()
            fun settleFrames() = repeat(30) {
                frameTime += 20_000_000L
                scene.render(frameTime).close()
                PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
            }
            fun nodes(): List<SemanticsNode> {
                fun visit(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::visit)
                return scene.semanticsOwners.flatMap { visit(it.unmergedRootSemanticsNode) }
            }
            fun labels(node: SemanticsNode): List<String> = node.config.getOrNull(SemanticsProperties.Text)
                .orEmpty().map { it.text } + node.children.flatMap(::labels)
            scene.render().close()
            assertFalse("Dimensions stay out of the default canvas workspace", nodes().any { "Preview width in DIP" in it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() })
            val workspaceBefore = nodes().first { "Preview workspace" in it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() }.boundsInWindow
            val expand = nodes().first { "Preview settings" in it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() && it.config.getOrNull(SemanticsActions.OnClick) != null }
            assertTrue("Settings must stay visible without scrolling the canvas tools: ${expand.boundsInWindow}",
                expand.boundsInWindow.width > 0f && expand.boundsInWindow.left >= 0f && expand.boundsInWindow.right <= 600f)
            scene.sendPointerEvent(androidx.compose.ui.input.pointer.PointerEventType.Press, expand.boundsInWindow.center, button = androidx.compose.ui.input.pointer.PointerButton.Primary)
            scene.sendPointerEvent(androidx.compose.ui.input.pointer.PointerEventType.Release, expand.boundsInWindow.center, button = androidx.compose.ui.input.pointer.PointerButton.Primary)
            settleFrames()
            assertEquals("Opening settings must not resize or move the artboard", workspaceBefore,
                nodes().first { "Preview workspace" in it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() }.boundsInWindow)
            val scroll = nodes().filter { it.config.getOrNull(SemanticsProperties.VerticalScrollAxisRange) != null }
                .maxBy { it.config[SemanticsProperties.VerticalScrollAxisRange].maxValue() }
            assertTrue("Expanded options must scroll in a small high-DPI viewport", scroll.config[SemanticsProperties.VerticalScrollAxisRange].maxValue() > 0f)
            assertTrue(scroll.config[SemanticsActions.ScrollBy].action!!.invoke(0f, scroll.config[SemanticsProperties.VerticalScrollAxisRange].maxValue()))
            // Accessibility scrolling and focus bring-into-view use frame-clock
            // animations. Advance the offscreen clock as well as the UI queue.
            settleFrames()
            val lastOption = nodes().first { it.config.getOrNull(SemanticsProperties.Text).orEmpty().any { text -> text.text.startsWith("With canvas focus:") } }
            val axis = scroll.config[SemanticsProperties.VerticalScrollAxisRange]
            assertTrue("The final option must be visible after scrolling: bounds=${lastOption.boundsInWindow}, scroll=${axis.value()}/${axis.maxValue()}", lastOption.boundsInWindow.height > 0f && lastOption.boundsInWindow.bottom <= 500f)
            assertTrue(nodes().any { "Preview width in DIP" in it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() })
            assertTrue(nodes().any { "Preview height in DIP" in it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() })
        } finally { scene.close() }
    }

    @OptIn(ExperimentalComposeUiApi::class)
    fun testActualPreviewCompositionRendersItsRetryActionAndMissingModuleGuidance() {
        val file = myFixture.addFileToProject("Design.xaml", markup).virtualFile
        // Render this plugin's own UI offscreen; do not capture a user desktop.
        val scene = ImageComposeScene(800, 600, Density(1f))
        try {
            scene.setContent { SwingBridgeTheme { WinUIXamlPreviewPanel(project, staticFile = file.path) } }
            scene.render().use { image -> assertEquals(800, image.width); assertEquals(600, image.height) }
            fun text(node: SemanticsNode): List<String> = node.config.getOrNull(SemanticsProperties.Text)
                .orEmpty().map { it.text } + node.children.flatMap(::text)
            val labels = scene.semanticsOwners.flatMap { text(it.unmergedRootSemanticsNode) }
            assertContainsElements(labels, "Retry preview", "Design.xaml")
            assertEquals(1, labels.count { it == "Retry preview" })
            assertFalse(labels.contains("Build & Refresh"))
            assertTrue(labels.toString(), labels.any { it.startsWith("Synchronize a Kotlin WinRT module") })
        } finally { scene.close() }
    }
}
