@file:OptIn(io.github.composefluent.winrt.runtime.InternalWinRTApi::class, androidx.compose.foundation.ExperimentalFoundationApi::class)

package io.github.composefluent.winrt.ide.preview

import androidx.compose.foundation.horizontalScroll
import org.jetbrains.jewel.ui.icon.PathIconKey
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.ui.Alignment
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.Orientation
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.composefluent.winrt.ide.ui.*
import org.jetbrains.jewel.ui.component.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.unit.Dp

internal val previewPresets = listOf("360×640", "800×600", "1280×720", "1920×1080")
internal val previewThemes = listOf("Default", "Light", "Dark")

internal fun setViewport(width: TextFieldState, height: TextFieldState, preset: String) {
    val (w, h) = preset.split('×')
    width.setTextAndPlaceCursorAtEnd(w)
    height.setTextAndPlaceCursorAtEnd(h)
}

@Composable
internal fun PreviewToolbar(tools: @Composable RowScope.() -> Unit, actions: @Composable RowScope.() -> Unit) {
    Row(Modifier.fillMaxWidth().height(36.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp), content = tools)
        Divider(Orientation.Vertical, Modifier.padding(horizontal = 6.dp).height(20.dp))
        actions()
    }
    Divider(Orientation.Horizontal)
}

@Composable
internal fun PreviewViewport(width: TextFieldState, height: TextFieldState, theme: String,
    onPreset: () -> Unit, custom: () -> Unit, changeTheme: (String) -> Unit) {
    val dimensions = "${width.text}×${height.text}"
    Dropdown(modifier = Modifier.width(116.dp).semantics { contentDescription = "Viewport preset" }, menuContent = {
        previewPresets.forEach { preset ->
            selectableItem(selected = preset == dimensions, onClick = { onPreset(); setViewport(width, height, preset) }) { Text(preset) }
        }
        selectableItem(selected = false, onClick = { onPreset(); setViewport(width, height, "${height.text}×${width.text}") }) { Text("Swap W/H") }
        selectableItem(selected = false, onClick = custom) { Text("Custom…") }
    }) { Text(dimensions, maxLines = 1) }
    Tooltip(tooltip = { Text("Preview theme · $theme") }) {
        Dropdown(modifier = Modifier.width(96.dp).semantics { contentDescription = "Preview theme" }, menuContent = {
            previewThemes.forEach { option ->
                selectableItem(selected = option == theme, onClick = { changeTheme(option) }) { Text(option) }
            }
        }) { Text(theme) }
    }
}

@Composable
internal fun PreviewZoomTools(available: Boolean, canFitSelection: Boolean, zoom: Float?, actualZoom: Float,
    fitSelection: Boolean, change: (Float?, Boolean) -> Unit, custom: () -> Unit) {
    PreviewAction("Zoom out", "zoomOut", available && actualZoom > .125f) {
        change(previewZoomStep(actualZoom, false), false)
    }
    val percent = previewZoomLabel(actualZoom)
    Dropdown(modifier = Modifier.width(112.dp).semantics { contentDescription = "Preview zoom" },
        enabled = available, menuContent = {
            selectableItem(selected = zoom == null && !fitSelection, onClick = {
                change(null, false)
            }) { Text("Fit all") }
            selectableItem(selected = zoom == null && fitSelection,
                enabled = canFitSelection,
                onClick = { change(null, true) }) { Text("Fit selection") }
            selectableItem(selected = false, onClick = custom) { Text("Custom zoom…") }
            previewZoomLevels.forEach { level ->
                selectableItem(selected = zoom == level, onClick = { change(level, false) }) {
                    Text(previewZoomLabel(level))
                }
            }
        }) { Text(if (zoom == null) (if (fitSelection) "Sel " else "Fit ") + percent else percent) }
    PreviewAction("Zoom in", "zoomIn", available && actualZoom < 8f) {
        change(previewZoomStep(actualZoom, true), false)
    }
    PreviewAction("Fit all", "fit", available, selected = available && zoom == null && !fitSelection) {
        change(null, false)
    }
}

@Composable
internal fun PreviewAction(label: String, icon: String, enabled: Boolean = true, selected: Boolean? = null, action: () -> Unit) {
    Tooltip(tooltip = { Text(label) }) {
        // Some IDE themes use the panel background for selected icon buttons.
        // A theme-derived outline keeps persistent selection visible separately
        // from the transient hover background (including High Contrast).
        var focused by remember { mutableStateOf(false) }
        val modifier = Modifier.size(28.dp).onFocusChanged { focused = it.isFocused }
            .then(if (focused || selected == true) Modifier.border(
            if (focused) 2.dp else 1.dp, JewelTheme.globalColors.outlines.focused,
            androidx.compose.foundation.shape.RoundedCornerShape(4.dp)) else Modifier)
            .semantics { contentDescription = label }
        val key = PathIconKey("icons/preview/$icon.svg", WinUIXamlPreviewEditorProvider::class.java)
        if (selected == null) IconButton(onClick = action, enabled = enabled, modifier = modifier) {
            Icon(key, null, Modifier.size(16.dp).then(if (enabled) Modifier else Modifier.alpha(.4f)))
        } else SelectableIconButton(selected = selected, onClick = action, enabled = enabled, modifier = modifier) {
            Icon(key, null, Modifier.size(16.dp).then(if (enabled) Modifier else Modifier.alpha(.4f)))
        }
    }
}

@Composable
internal fun PreviewPopup(title: String, width: Dp, maxHeight: Dp,
    close: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    Popup(alignment = Alignment.Center, onDismissRequest = close, properties = PopupProperties(focusable = true)) {
        val shape = RoundedCornerShape(8.dp)
        Column(Modifier.padding(8.dp).width(width).heightIn(max = maxHeight).shadow(8.dp, shape)
            .background(JewelTheme.globalColors.panelBackground, shape)
            .border(1.dp, WinRTUiTokens.subtleBorderColor, shape)) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(title, Modifier.weight(1f), style = WinRTUiTokens.sectionTitleStyle)
                PreviewAction("Close $title", "close", action = close)
            }
            Divider(Orientation.Horizontal)
            Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp), content = content)
        }
    }
}

@Composable
internal fun DesignerButton(label: String, enabled: Boolean = true, onClick: () -> Unit) {
    OutlinedButton(onClick = onClick, enabled = enabled) { Text(label) }
}
