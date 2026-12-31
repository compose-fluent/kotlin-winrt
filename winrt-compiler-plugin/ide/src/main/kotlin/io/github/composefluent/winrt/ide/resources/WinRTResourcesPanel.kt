package io.github.composefluent.winrt.ide.resources

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.border
import androidx.compose.foundation.background
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.unit.dp
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.components.service
import com.intellij.openapi.fileChooser.FileChooser
import com.intellij.openapi.fileChooser.FileChooserDescriptor
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VfsUtil
import io.github.composefluent.winrt.ide.project.WinRTGradleTasks
import io.github.composefluent.winrt.ide.project.WinRTProjectService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.jewel.ui.component.*
import io.github.composefluent.winrt.ide.ui.*
import java.nio.file.Files
import java.nio.file.Path
import javax.imageio.ImageIO

@Composable
@OptIn(ExperimentalLayoutApi::class)
fun WinRTResourcesPanel(project: Project) {
    val service = project.service<WinRTProjectService>()
    val modules by service.modules.collectAsState()
    val fileRevision by project.service<WinRTResourceChanges>().revision.collectAsState()
    val module = selectedWinRTModule(project)
    val defaultSource = module?.sourceSets?.firstOrNull { it.appxResourceRoots.isNotEmpty() }
    var selection by remember(module?.projectDirectory) { mutableStateOf((defaultSource?.name ?: module?.packageLayouts?.firstOrNull()?.taskName).orEmpty()) }
    var revision by remember { mutableIntStateOf(0) }
    var inventory by remember(module?.projectDirectory, selection) { mutableStateOf<WinRTResourceInventory?>(null) }
    var selected by remember(module?.projectDirectory, selection) { mutableStateOf<String?>(null) }
    var error by remember(module?.projectDirectory, selection) { mutableStateOf<String?>(null) }
    var translationErrors by remember(module?.projectDirectory, selection) { mutableStateOf(emptyList<String>()) }
    val filter = remember { TextFieldState() }
    val sourceSet = module?.sourceSets?.firstOrNull { it.name == selection }
    val layout = module?.packageLayouts?.firstOrNull { it.taskName == selection }
    LaunchedEffect(module, selection, revision, fileRevision) {
        kotlinx.coroutines.delay(200)
        inventory = withContext(Dispatchers.IO) {
            when {
                module == null -> null
                layout != null -> WinRTResourceCatalog.staged(module, layout, modules)
                else -> sourceSet?.let { WinRTResourceCatalog.sourceSet(module, it) }
            }
        }
        translationErrors = withContext(Dispatchers.IO) { WinRTReswTranslations.inspect(project, inventory?.entries.orEmpty()) }
    }
    val choices = module?.let { current ->
        current.sourceSets.filter { it.appxResourceRoots.isNotEmpty() }.map { it.name to "Source files · ${it.name}" } +
            current.packageLayouts.map { it.taskName to "Staged package · ${it.variant}" }
    }.orEmpty()
    LaunchedEffect(choices) {
        if (choices.none { it.first == selection }) selection = choices.firstOrNull()?.first.orEmpty()
    }
    Column(Modifier.fillMaxSize()) {
        WinRTPanelHeader("Application Resources", "nodes/folder", project) {
            if (choices.isNotEmpty()) WinRTComboBox("Resource scope", choices, selection, Modifier.widthIn(max = 235.dp)) { selection = it }
            WinRTIconButton("Refresh", "actions/refresh") { error = null; revision++ }
        }
        if (module == null) {
            WinRTEmptyState("No synced modules", "Sync a Gradle module to browse application resources.")
            return@Column
        }
        WinRTToolbar(Modifier.padding(10.dp)) {
            module.manifestFiles.firstOrNull()?.let { manifest ->
                WinRTAction("Manifest Designer", "fileTypes/xml") { WinRTXmlFormEditorProvider.open(project, manifest) }
            }
            if (layout != null) WinRTAction("Stage Variant", "actions/compile") {
                WinRTGradleTasks.run(project, module, listOf(layout.taskName), "Stage ${layout.variant}") { revision++ }
            }
            sourceSet?.appxResourceRoots?.lastOrNull()?.let { root ->
                WinRTAction("Open Folder", "nodes/folder") { service.openFile(root) }
                WinRTAction("Import Files…", "actions/download", primary = true) {
                    error = null
                    val files = FileChooser.chooseFiles(FileChooserDescriptor(true, false, false, false, false, true), project, null)
                    runCatching {
                        WriteCommandAction.runWriteCommandAction(project, "Import AppX resources", null, Runnable {
                            val directory = requireNotNull(VfsUtil.createDirectoryIfMissing(root))
                            require(files.none { directory.findChild(it.name) != null }) { "A resource already exists with that name." }
                            require(files.map { it.name.lowercase() }.distinct().size == files.size) { "Select files with distinct resource names." }
                            files.forEach { VfsUtil.copyFile(this, it, directory) }
                        })
                    }.onFailure { error = it.message }
                    revision++
                }
            }
        }
        val warnings = listOfNotNull(error, inventory?.error) + translationErrors
        if (warnings.isNotEmpty()) Column(Modifier.heightIn(max = 95.dp).verticalScroll(rememberScrollState()).padding(horizontal = 10.dp)) {
            WinRTStatusBanner(warnings.joinToString("\n"), WinRTStatusKind.Warning)
        }
        val query = filter.text.toString()
        val entries = inventory?.entries.orEmpty()
        val rows = remember(entries, query) { resourceRows(entries, query) }
        val entry = entries.firstOrNull { it.target == selected }
        val master: @Composable () -> Unit = {
            Column(Modifier.fillMaxSize().padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                TextField(filter, placeholder = { Text("Search paths or resource families") }, modifier = Modifier.fillMaxWidth())
                WinRTSelectionList(rows, selected, Modifier.fillMaxSize(), footer = {
                    if (rows.isEmpty()) WinRTEmptyState("No resources", if (query.isBlank()) "Select a scope or import files." else "Try another search.", "nodes/folder")
                    val candidates = inventory?.candidates.orEmpty().filter { it.resourceUri.contains(query, true) || it.qualifiers.contains(query, true) }
                    if (candidates.isNotEmpty()) WinRTCollapsibleSection("PRI candidates", candidates.size) {
                        candidates.forEach { WinRTKeyValueRow(it.resourceUri, "${it.qualifiers} · ${it.value}") }
                    }
                }) { selected = it }
            }
        }
        val detail: @Composable () -> Unit = {
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (entry == null) WinRTEmptyState("Select a resource", "Choose a file to preview its contents and origin.", "fileTypes/image")
                else {
                    Text(entry.target, style = WinRTUiTokens.panelTitleStyle)
                    WinRTStatusBadge(entry.owner, WinRTStatusKind.Info)
                    key(entry.source, fileRevision, revision) { ResourcePreview(entry.source) }
                    WinRTToolbar {
                        WinRTAction("Open Source", "actions/edit") { service.openFile(entry.source) }
                        if (WinRTXmlFormEditorProvider.isManifest(Path.of(entry.source).fileName.toString()))
                            WinRTAction("Manifest Designer", "fileTypes/xml") { WinRTXmlFormEditorProvider.open(project, entry.source) }
                    }
                    WinRTCard {
                        WinRTKeyValueRow("Path", entry.source)
                        entry.sourceArchive?.let { WinRTKeyValueRow("Archive", it) }
                        if (entry.overrides.isNotEmpty()) WinRTKeyValueRow("Override chain", (entry.overrides + entry.source).joinToString(" → "))
                    }
                }
            }
        }
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            if (maxWidth >= 640.dp) HorizontalSplitLayout(first = master, second = detail, state = rememberSplitLayoutState(.48f),
                firstPaneMinWidth = 260.dp, secondPaneMinWidth = 280.dp, modifier = Modifier.fillMaxSize())
            else if (entry == null) master()
            else Column {
                WinRTAction("Resources", "actions/back") { selected = null }
                detail()
            }
        }
    }
}

internal fun resourceRows(entries: List<WinRTResourceEntry>, query: String): List<WinRTListRow> =
    entries.groupBy { WinRTResourceCatalog.family(it.target) }.toSortedMap().flatMap { (family, files) ->
        val visible = files.filter { it.target.contains(query, true) || family.contains(query, true) }
        if (visible.isEmpty()) emptyList() else listOf(WinRTListRow("family:$family", family, "nodes/folder", header = true)) +
            visible.map { file ->
                val icon = when (file.target.substringAfterLast('.').lowercase()) {
                    "png", "jpg", "jpeg", "gif", "bmp", "svg" -> "fileTypes/image"
                    "resw" -> "fileTypes/properties"
                    "xml", "xaml", "appxmanifest" -> "fileTypes/xml"
                    else -> "fileTypes/unknown"
                }
                WinRTListRow(file.target, file.target, icon, depth = 1)
            }
    }

@Composable
private fun ResourcePreview(path: String) {
    val bitmap by produceState<androidx.compose.ui.graphics.ImageBitmap?>(null, path) {
        value = withContext(Dispatchers.IO) { runCatching {
            val file = Path.of(path)
            if (!Files.isRegularFile(file) || Files.size(file) > 16 * 1024 * 1024) null else
                ImageIO.createImageInputStream(file.toFile()).use { stream ->
                    val reader = ImageIO.getImageReaders(stream).asSequence().firstOrNull() ?: return@use null
                    try {
                        reader.input = stream
                        if (reader.getWidth(0) > 4096 || reader.getHeight(0) > 4096) null else reader.read(0).toComposeImageBitmap()
                    } finally { reader.dispose() }
                }
        }.getOrNull() }
    }
    bitmap?.let {
        Column(Modifier.fillMaxWidth().background(WinRTUiTokens.surfaceCardBackground)
            .border(1.dp, WinRTUiTokens.subtleBorderColor).padding(12.dp),
            horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Image(it, "Resource image preview", Modifier.sizeIn(maxWidth = 240.dp, maxHeight = 160.dp))
            Text("${it.width} × ${it.height} px", color = WinRTUiTokens.secondaryTextColor)
        }
    }
}
