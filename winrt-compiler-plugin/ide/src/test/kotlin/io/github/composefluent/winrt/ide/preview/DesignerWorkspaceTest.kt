@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)

package io.github.composefluent.winrt.ide.preview

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import org.jetbrains.jewel.bridge.theme.SwingBridgeTheme

class DesignerWorkspaceTest : BasePlatformTestCase() {
    private fun render(content: @Composable () -> Unit, check: (List<SemanticsNode>) -> Unit) {
        val scene = ImageComposeScene(900, 740, Density(1f))
        try {
            scene.setContent { SwingBridgeTheme { content() } }
            repeat(4) {
                scene.render().close()
                PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
            }
            fun visit(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::visit)
            check(scene.semanticsOwners.flatMap { visit(it.unmergedRootSemanticsNode) })
        } finally {
            scene.close()
        }
    }

    private fun List<SemanticsNode>.named(label: String) = first {
        label in it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
    }

    private fun List<SemanticsNode>.labels() = flatMap { node ->
        node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }
    }

    fun testColorSwatch() {
        assertEquals(0x804080FF.toInt(), designerColor("#804080FF")?.rgb)
        assertEquals(0xFF4080FF.toInt(), designerColor("#4080FF")?.rgb)
        assertEquals(0, designerColor("Transparent")?.alpha)
        assertEquals(java.awt.Color.BLUE, designerColor("blue"))
        assertNull(designerColor("{ThemeResource Accent}"))
        assertNull(designerColor("#12345Z"))
        render({ DesignerSwatch("Red") }) { nodes ->
            assertEquals(14f, nodes.named("Color swatch: Red").boundsInWindow.width)
        }
    }

    fun testToolboxGroupsAndInsertionLabels() {
        val types = listOf("Grid", "TextBox", "TextBlock", "NavigationView", "Image", "Custom")
        assertEquals(ToolboxGroup.entries.toList(), types.map(::toolboxGroup))
        render({ DesignerToolbox(project, null, types, null, {}, {}, {}) }) { nodes ->
            assertContainsElements(nodes.labels(), *ToolboxGroup.entries.map { it.title }.toTypedArray())
            assertTrue(nodes.named("Insert Grid; drag to canvas").boundsInWindow.width > 0f)
        }
    }

    fun testTopToolbarAndPopup() {
        render({
            Column {
                PreviewToolbar(tools = { PreviewAction("Pan canvas", "hand") {} },
                    actions = { PreviewAction("Preview settings", "settings") {} })
                PreviewPopup("Preview settings", androidx.compose.ui.unit.Dp(280f), androidx.compose.ui.unit.Dp(300f), {}) {
                    DesignerButton("Cancel") {}
                }
            }
        }) { nodes ->
            assertTrue(nodes.named("Preview settings").boundsInWindow.bottom <= 36f)
            assertNotNull(nodes.named("Close Preview settings").config.getOrNull(SemanticsActions.OnClick))
            assertContainsElements(nodes.labels(), "Preview settings", "Cancel")
        }
    }

    fun testReferenceActionsAndDocumentation() {
        render({
            Column {
                ReferenceActions(false) {}
                ReferenceDocs(project, "Button\nhttps://learn.microsoft.com/\nExample")
            }
        }) { nodes ->
            assertContainsElements(nodes.labels(), "XAML Examples", "Learn & Samples", "SDK API", "Members", "Enums")
        }
    }
}
