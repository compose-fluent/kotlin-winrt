package io.github.composefluent.winrt.ide.ui

import org.jetbrains.jewel.foundation.lazy.SingleSelectionLazyColumn
import org.jetbrains.jewel.foundation.lazy.rememberSingleSelectionLazyListState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import com.intellij.icons.AllIcons
import com.intellij.openapi.ide.CopyPasteManager
import com.intellij.ui.JBColor
import org.jetbrains.jewel.ui.Orientation
import org.jetbrains.jewel.ui.icon.PathIconKey
import java.awt.datatransfer.StringSelection
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import io.github.composefluent.winrt.ide.gradle.WinRTModuleData
import io.github.composefluent.winrt.ide.project.WinRTProjectService
import org.jetbrains.jewel.foundation.ExperimentalJewelApi
import org.jetbrains.jewel.ui.component.*
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.theme.defaultTabStyle
import androidx.compose.ui.Alignment

@Composable
internal fun selectedWinRTModule(project: Project): WinRTModuleData? {
    val service = project.service<WinRTProjectService>()
    val modules by service.modules.collectAsState()
    val selected by service.selectedModuleDirectory.collectAsState()
    return modules.firstOrNull { it.projectDirectory == selected }
        ?: modules.firstOrNull { it.hotReloadLaunches.isNotEmpty() }
        ?: modules.firstOrNull { it.xamlCompilations.isNotEmpty() }
        ?: modules.firstOrNull()
}

@Composable
internal fun WinRTModulePicker(project: Project, modifier: Modifier = Modifier, compact: Boolean = false) {
    val service = project.service<WinRTProjectService>()
    val modules by service.modules.collectAsState()
    val selected = selectedWinRTModule(project)
    val choices = modules.map { it.projectDirectory to it.projectPath }
    if (compact && choices.size == 1) {
        Text(choices.single().second, modifier, color = WinRTUiTokens.secondaryTextColor, maxLines = 1, overflow = TextOverflow.Ellipsis)
    } else if (compact && choices.isEmpty()) return
    else if (compact) Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        WinRTComboBox("Module", choices, selected?.projectDirectory, Modifier.weight(1f)) {
            service.selectedModuleDirectory.value = it
        }
    } else Column(modifier) {
        WinRTChoice("Module", choices, selected?.projectDirectory) {
            service.selectedModuleDirectory.value = it
        }
    }
}

@Composable
@OptIn(ExperimentalJewelApi::class)
internal fun WinRTChoice(label: String, choices: List<Pair<String, String>>, selected: String?, onSelect: (String) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(label, color = WinRTUiTokens.secondaryTextColor)
        WinRTComboBox(label, choices, selected, Modifier.fillMaxWidth(), onSelect)
    }
}

@Composable
@OptIn(ExperimentalJewelApi::class)
internal fun WinRTComboBox(label: String, choices: List<Pair<String, String>>, selected: String?, modifier: Modifier = Modifier, onSelect: (String) -> Unit) {
    ListComboBox(
            items = choices.map { it.second },
            selectedIndex = choices.indexOfFirst { it.first == selected },
            onSelectedItemChange = { index -> choices.getOrNull(index)?.let { onSelect(it.first) } },
            itemKeys = { index, _ -> choices[index].first },
            modifier = modifier.semantics { contentDescription = label },
            enabled = choices.isNotEmpty(),
    )
}

@Composable
internal fun WinRTTabs(titles: List<String>, selected: String, modifier: Modifier = Modifier, onSelect: (String) -> Unit) {
    TabStrip(
        tabs = titles.map { title -> TabData.Default(selected = title == selected, closable = false, onClick = { onSelect(title) }, content = { Text(title) }) },
        style = JewelTheme.defaultTabStyle,
        modifier = modifier,
    )
}

@Composable
internal fun WinRTDetails(label: String = "Details", content: @Composable () -> Unit) {
    WinRTCollapsibleSection(label, content = content)
}

internal enum class WinRTStatusKind(val icon: String) {
    Info("general/information"), Success("general/greenCheckmark"), Warning("general/warning"),
    Error("general/error"), Neutral("general/information")
}

internal object WinRTUiTokens {
    val sectionTitleStyle @Composable get() = JewelTheme.defaultTextStyle.copy(fontWeight = FontWeight.SemiBold)
    val panelTitleStyle @Composable get() = sectionTitleStyle.copy(fontSize = JewelTheme.defaultTextStyle.fontSize * 1.12f)
    val monospaceStyle @Composable get() = JewelTheme.defaultTextStyle.copy(fontFamily = FontFamily.Monospace)
    val secondaryTextColor @Composable get() = JewelTheme.globalColors.text.info
    val subtleBorderColor @Composable get() = JewelTheme.globalColors.borders.normal
    val surfaceCardBackground @Composable get() = JewelTheme.contentColor.copy(alpha = .035f)
        .compositeOver(JewelTheme.globalColors.panelBackground)

    @Composable
    fun accent(kind: WinRTStatusKind): Color = when (kind) {
        WinRTStatusKind.Info -> JewelTheme.globalColors.outlines.focused
        WinRTStatusKind.Success -> Color(JBColor.namedColor("Component.successFocusColor", JBColor.GREEN).rgb)
        WinRTStatusKind.Warning -> if (JewelTheme.isDark) Color(0xFFF5B942) else JewelTheme.globalColors.outlines.warning
        WinRTStatusKind.Error -> if (JewelTheme.isDark) Color(0xFFFF6B68) else JewelTheme.globalColors.outlines.error
        WinRTStatusKind.Neutral -> secondaryTextColor
    }
}

internal fun winRTIcon(path: String) = PathIconKey("$path.svg",
    if (path.startsWith("icons/")) WinRTUiTokens::class.java else AllIcons::class.java)

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
internal fun WinRTIconButton(label: String, icon: String, enabled: Boolean = true, onClick: () -> Unit) {
    Tooltip(tooltip = { Text(label) }) {
        IconButton(onClick = onClick, enabled = enabled, modifier = Modifier.size(28.dp).semantics { contentDescription = label }) {
            Icon(winRTIcon(icon), null, Modifier.size(16.dp).alpha(if (enabled) 1f else .45f))
        }
    }
}

@Composable
internal fun WinRTAction(label: String, icon: String, enabled: Boolean = true, primary: Boolean = false, onClick: () -> Unit) {
    val body: @Composable () -> Unit = {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            Icon(winRTIcon(icon), null, Modifier.size(16.dp))
            Text(label)
        }
    }
    if (primary) DefaultButton(onClick = onClick, enabled = enabled) { body() }
    else OutlinedButton(onClick = onClick, enabled = enabled) { body() }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun WinRTToolbar(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    FlowRow(modifier, horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) { content() }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun WinRTPanelHeader(title: String, icon: String? = null, project: Project? = null,
    status: @Composable () -> Unit = {}, actions: @Composable () -> Unit = {}) {
    FlowRow(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.heightIn(min = 28.dp).padding(end = 8.dp)) {
            icon?.let { Icon(winRTIcon(it), null, Modifier.size(16.dp)) }
            Text(title, style = WinRTUiTokens.panelTitleStyle)
            status()
        }
        Row(Modifier.heightIn(min = 28.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            if (project != null) WinRTModulePicker(project, Modifier.widthIn(max = 180.dp), compact = true)
            actions()
        }
    }
    Divider(Orientation.Horizontal)
}

@Composable
private fun Modifier.statusSurface(kind: WinRTStatusKind, radius: Dp): Modifier {
    val color = WinRTUiTokens.accent(kind)
    val shape = RoundedCornerShape(radius)
    return background(color.copy(alpha = .09f), shape).border(1.dp, color.copy(alpha = .5f), shape)
}

@Composable
internal fun WinRTStatusBadge(label: String, kind: WinRTStatusKind = WinRTStatusKind.Neutral) {
    Row(Modifier.statusSurface(kind, 10.dp).padding(horizontal = 8.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        Box(Modifier.size(7.dp).background(WinRTUiTokens.accent(kind), RoundedCornerShape(50)))
        Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
internal fun WinRTStatusBanner(message: String, kind: WinRTStatusKind = WinRTStatusKind.Info,
    dismiss: (() -> Unit)? = null, action: (@Composable () -> Unit)? = null) {
    Column(Modifier.fillMaxWidth().statusSurface(kind, 6.dp).padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(winRTIcon(kind.icon), kind.name, Modifier.size(16.dp))
            SelectionContainer(Modifier.weight(1f)) { Text(message) }
            dismiss?.let { WinRTIconButton("Dismiss", "icons/preview/close", onClick = it) }
        }
        action?.invoke()
    }
}

@Composable
internal fun WinRTCard(content: @Composable ColumnScope.() -> Unit) {
    val shape = RoundedCornerShape(6.dp)
    Column(Modifier.fillMaxWidth().background(WinRTUiTokens.surfaceCardBackground, shape)
        .border(1.dp, WinRTUiTokens.subtleBorderColor, shape).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp), content = content)
}

@Composable
internal fun WinRTCollapsibleSection(title: String, count: Int? = null, initiallyExpanded: Boolean = false,
    content: @Composable () -> Unit) {
    var expanded by remember { mutableStateOf(initiallyExpanded) }
    val source = remember { MutableInteractionSource() }
    val hovered by source.collectIsHoveredAsState()
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(Modifier.fillMaxWidth().hoverable(source).background(if (hovered) WinRTUiTokens.surfaceCardBackground else Color.Transparent)
            .semantics { stateDescription = if (expanded) "Expanded" else "Collapsed" }
            .clickable(role = Role.Button) { expanded = !expanded }.padding(vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(if (expanded) "▾" else "▸")
            Text(title, style = WinRTUiTokens.sectionTitleStyle)
            count?.let { WinRTStatusBadge(it.toString()) }
        }
        if (expanded) content()
    }
}

@Composable
internal fun WinRTEmptyState(title: String, description: String, icon: String = "nodes/project",
    action: (@Composable () -> Unit)? = null) {
    Column(Modifier.fillMaxWidth().padding(20.dp), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Icon(winRTIcon(icon), null, Modifier.size(28.dp))
        Text(title, style = WinRTUiTokens.sectionTitleStyle)
        Text(description, color = WinRTUiTokens.secondaryTextColor)
        action?.invoke()
    }
}

@Composable
internal fun WinRTKeyValueRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(label, Modifier.weight(.35f), color = WinRTUiTokens.secondaryTextColor)
        SelectionContainer(Modifier.weight(.65f)) { Text(value) }
    }
}

@Composable
internal fun WinRTMonospaceOutput(text: String, maxHeight: Dp = 220.dp, placeholder: String = "No output yet.") {
    WinRTMonospaceOutput(AnnotatedString(text), maxHeight, placeholder)
}

@Composable
internal fun WinRTMonospaceOutput(text: AnnotatedString, maxHeight: Dp = 220.dp, placeholder: String = "No output yet.") {
    val scroll = rememberScrollState()
    LaunchedEffect(text) { scroll.scrollTo(0) }
    Box(Modifier.fillMaxWidth().heightIn(min = 40.dp, max = maxHeight)
        .border(1.dp, WinRTUiTokens.subtleBorderColor, RoundedCornerShape(6.dp)).padding(4.dp)) {
        SelectionContainer(Modifier.fillMaxWidth().verticalScroll(scroll).padding(start = 6.dp, top = 5.dp, end = 42.dp, bottom = 5.dp)) {
            Text(if (text.isBlank()) AnnotatedString(placeholder) else text, style = WinRTUiTokens.monospaceStyle,
                color = if (text.isBlank()) WinRTUiTokens.secondaryTextColor else JewelTheme.contentColor)
        }
        Box(Modifier.align(Alignment.TopEnd).padding(end = 12.dp)) {
            WinRTIconButton("Copy", "actions/copy", text.isNotEmpty()) {
                CopyPasteManager.getInstance().setContents(StringSelection(text.text))
            }
        }
        androidx.compose.foundation.VerticalScrollbar(rememberScrollbarAdapter(scroll), Modifier.align(Alignment.CenterEnd).matchParentSize().wrapContentWidth(Alignment.End))
    }
}

internal data class WinRTListRow(val id: String, val label: String, val icon: String, val depth: Int = 0, val header: Boolean = false)

@OptIn(ExperimentalJewelApi::class)
@Composable
internal fun WinRTSelectionList(rows: List<WinRTListRow>, selected: String?, modifier: Modifier,
    footer: @Composable () -> Unit = {}, onSelect: (String) -> Unit) {
    val state = rememberSingleSelectionLazyListState()
    LaunchedEffect(rows, selected) {
        state.selectedKeys = rows.firstOrNull { !it.header && it.id == selected }?.let { setOf(it.id) }.orEmpty()
    }
    Box(modifier) {
        SingleSelectionLazyColumn(Modifier.fillMaxSize().padding(end = 10.dp), state = state,
            onSelectedIndexesChange = { indices ->
                indices.firstOrNull()?.let(rows::getOrNull)?.takeUnless { it.header || it.id == selected }?.let { onSelect(it.id) }
            }) {
            items(rows.size, key = { rows[it].id }, selectable = { !rows[it].header }) { index ->
                val row = rows[index]
                if (row.header) Row(Modifier.padding(8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Icon(winRTIcon(row.icon), null, Modifier.size(16.dp))
                    Text(row.label, style = WinRTUiTokens.sectionTitleStyle)
                } else SimpleListItem(selected = isSelected, active = isActive, modifier = Modifier.fillMaxWidth()
                    .padding(start = (row.depth * 12).dp), icon = winRTIcon(row.icon), iconContentDescription = null) {
                    Text(row.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            // Row IDs are strings, so the footer cannot collide with a user-supplied resource key.
            item(key = -1, selectable = false) { footer() }
        }
        androidx.compose.foundation.VerticalScrollbar(rememberScrollbarAdapter(state.lazyListState), Modifier.align(Alignment.CenterEnd).fillMaxHeight())
    }
}
