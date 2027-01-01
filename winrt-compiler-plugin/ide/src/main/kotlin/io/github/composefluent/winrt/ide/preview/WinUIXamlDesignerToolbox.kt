package io.github.composefluent.winrt.ide.preview

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.VerticalScrollbar
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import io.github.composefluent.winrt.ide.ui.*
import org.jetbrains.jewel.ui.Orientation
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.intellij.openapi.project.Project
import io.github.composefluent.winrt.ide.gradle.WinRTModuleData
import org.jetbrains.jewel.ui.component.*

internal data class DesignerToolDrop(val type: String, val point: Offset, val serial: Long = System.nanoTime())

internal enum class ToolboxGroup(val title: String, val icon: String) {
    Layout("Layout", "nodes/package"),
    Input("Input & Selection", "nodes/property"),
    Display("Text & Display", "fileTypes/text"),
    Navigation("Navigation & Menus", "nodes/project"),
    Media("Media & Shapes", "fileTypes/image"),
    Other("Other", "nodes/class")
}

internal fun toolboxGroup(type: String): ToolboxGroup {
    val name = type.substringAfterLast('.')
    return when {
        name.startsWith("Navigation") || name.startsWith("Menu") || name.startsWith("AppBar") ||
            name in setOf("Frame", "CommandBar", "TabView", "Pivot") -> ToolboxGroup.Navigation
        name.endsWith("Panel") || name in setOf("Border", "Canvas", "Grid", "Viewbox", "ScrollViewer", "RelativePanel") -> ToolboxGroup.Layout
        name.endsWith("Button") || name.endsWith("Box") || name.endsWith("Picker") ||
            name in setOf("Slider", "ToggleSwitch", "ListView", "GridView", "TreeView", "RatingControl") -> ToolboxGroup.Input
        name.startsWith("Text") || name.startsWith("Progress") || name in setOf("RichTextBlock", "InfoBar") -> ToolboxGroup.Display
        name.startsWith("Media") || name.endsWith("Icon") ||
            name in setOf("Image", "Rectangle", "Path", "Ellipse", "Line", "Polygon", "Polyline") -> ToolboxGroup.Media
        else -> ToolboxGroup.Other
    }
}

@Composable
internal fun DesignerToolbox(project: Project, module: WinRTModuleData?, types: List<String>, armed: String?, choose: (String?) -> Unit,
    drop: (DesignerToolDrop) -> Unit, close: () -> Unit) {
    val search = remember { TextFieldState() }
    val query = search.text.toString().trim()
    val visible = remember(types, query) { types.filter { it.contains(query, ignoreCase = true) } }
    val groups = remember(visible) { visible.groupBy(::toolboxGroup).toSortedMap() }
    val state = rememberLazyListState()
    LaunchedEffect(query) { state.scrollToItem(0) }
    Column(Modifier.fillMaxSize().padding(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            Text("Toolbox", style = WinRTUiTokens.sectionTitleStyle)
            WinRTStatusBadge(visible.size.toString())
            Spacer(Modifier.weight(1f))
            WinRTIconButton("Close toolbox", "icons/preview/close", onClick = close)
        }
        Divider(Orientation.Horizontal)
        TextField(search, placeholder = { Text("Search controls…") },
            modifier = Modifier.fillMaxWidth().semantics { contentDescription = "Search toolbox" })
        Text("Drag onto the canvas, or select a control then click its container. Escape cancels.",
            color = WinRTUiTokens.secondaryTextColor)
        if (module != null) WinAppReferenceLookup(project, module, armed ?: query)
        if (types.isEmpty()) Text("Loading SDK controls…")
        else if (visible.isEmpty()) Text("No matching controls")
        Box(Modifier.fillMaxWidth().weight(1f)) {
            LazyColumn(Modifier.fillMaxSize().padding(end = 12.dp), state = state) {
                if (query.isNotEmpty()) items(visible, key = { it }) { type ->
                    ToolboxItem(type, armed == type, choose, drop)
                } else groups.forEach { (group, controls) ->
                    item { Text(group.title, Modifier.padding(vertical = 6.dp), style = WinRTUiTokens.sectionTitleStyle) }
                    items(controls, key = { it }) { type -> ToolboxItem(type, armed == type, choose, drop) }
                }
            }
            VerticalScrollbar(rememberScrollbarAdapter(state), Modifier.align(Alignment.CenterEnd).fillMaxHeight())
        }
    }
}

@Composable
private fun ToolboxItem(type: String, armed: Boolean, choose: (String?) -> Unit, drop: (DesignerToolDrop) -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val background = when {
        armed -> WinRTUiTokens.accent(WinRTStatusKind.Info).copy(alpha = .18f)
        hovered -> WinRTUiTokens.surfaceCardBackground
        else -> Color.Transparent
    }
    var origin by remember { mutableStateOf(Offset.Zero) }
    var point by remember { mutableStateOf(Offset.Zero) }
    val latestDrop by rememberUpdatedState(drop)
    val latestChoose by rememberUpdatedState(choose)
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(5.dp)).hoverable(interaction).background(background)
        .onGloballyPositioned { origin = it.positionInRoot() }
        .clickable { choose(if (armed) null else type) }
        .pointerInput(type) { detectDragGestures(
            onDragStart = { point = origin + it; latestChoose(type) },
            // onDragStart already includes the slop-triggering movement. Absolute
            // pointer coordinates avoid counting that first movement twice.
            onDrag = { change, _ -> point = origin + change.position; change.consume() },
            onDragEnd = { latestDrop(DesignerToolDrop(type, point)); latestChoose(null) },
            onDragCancel = { latestChoose(null) }) }
        .semantics { contentDescription = "Insert $type; drag to canvas" }.padding(horizontal = 8.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Icon(winRTIcon(toolboxGroup(type).icon), null, Modifier.size(16.dp))
        Text(type, maxLines = 1)
    }
}
