package io.github.composefluent.winrt.ide.preview

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.composefluent.winrt.ide.ui.*
import org.jetbrains.jewel.ui.component.*

@Composable
internal fun DesignerStructurePanel(selection: DesignerSelection?, definition: (String, Int, String?) -> Unit,
    reorder: (Boolean) -> Unit, reparent: (DesignerContainer) -> Unit) {
    val structure = selection?.structure ?: return
    if (structure.previous || structure.next) WinRTToolbar {
        DesignerButton("Move earlier", enabled = structure.previous, onClick = { reorder(false) })
        DesignerButton("Move later", enabled = structure.next, onClick = { reorder(true) })
    }
    if (structure.containers.isNotEmpty()) Dropdown(menuContent = {
        structure.containers.forEach { container -> selectableItem(selected = false, onClick = { reparent(container) }) { Text(container.label) } }
    }) { Text("Move into container…") }
    listOf("Row" to structure.rows, "Column" to structure.columns).forEach { (axis, sizes) ->
        if (sizes != null) {
            WinRTCollapsibleSection("Grid ${axis.lowercase()}s", sizes.size) {
                Text("Auto, pixels or * (for example 2*)")
                sizes.forEachIndexed { index, value ->
                    val input = remember(selection.text, axis, index) { TextFieldState(value) }
                    val valid = DesignerStructureEditing.validLength(input.text.toString())
                    Column {
                        WinRTToolbar {
                            Text("$axis $index")
                            PreviewAction("Apply $axis $index", "apply", enabled = valid && input.text.toString() != value) {
                                definition(axis, index, input.text.toString())
                            }
                        }
                        TextField(input, modifier = Modifier.fillMaxWidth().semantics { contentDescription = "$axis $index size" })
                        if (!valid) Text("Enter Auto, a non-negative size, or a star size.", color = WinRTUiTokens.accent(WinRTStatusKind.Error))
                    }
                }
                WinRTToolbar {
                    DesignerButton("Add ${axis.lowercase()}", onClick = { definition(axis, sizes.size, "*") })
                    DesignerButton("Remove last", enabled = sizes.isNotEmpty(), onClick = { definition(axis, sizes.lastIndex, null) })
                }
            }
        }
    }
}
