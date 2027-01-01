package io.github.composefluent.winrt.ide.preview

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.intellij.openapi.components.service
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.LocalFileSystem
import io.github.composefluent.windows.toolkit.gradle.toSafeRelativePath
import io.github.composefluent.winrt.ide.gradle.WinRTModuleData
import io.github.composefluent.winrt.ide.project.WinAppClient
import io.github.composefluent.winrt.ide.ui.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.jewel.ui.component.*
import org.jetbrains.jewel.foundation.theme.JewelTheme
import java.nio.file.Files
import java.nio.file.Path

internal fun devToolsArgs(pid: Long, vararg args: String): List<String> =
    listOf("devtools") + args + listOf("--app", pid.toString(), "--json")

internal fun resourceArgs(key: String, target: String, vararg scope: String): Array<String> =
    arrayOf("get-resource", key.trim(), *listOf(target).filter(String::isNotEmpty).toTypedArray(), *scope)

internal fun livePropertyArgs(target: String, property: String, value: String, mode: String): Array<String> {
    require(listOf(target, property, value).none { '|' in it }) { "WinApp does not allow | in live property edits." }
    require(mode in listOf("literal", "theme", "static"))
    require(mode == "literal" || value.isNotBlank()) { "Enter a resource key." }
    return if (mode == "literal") arrayOf("set-property", target, property, value)
    else arrayOf("set-property", target, property, "--resource", mode, value)
}

private fun JsonObject.details(): JsonObject = get("result")?.takeIf { it.isJsonObject }?.asJsonObject ?: this

private fun JsonObject.field(name: String): String? =
    get(name)?.takeUnless { it.isJsonNull }?.let { if (it.isJsonPrimitive) it.asString else it.toString() }

internal fun propertyReport(result: JsonObject): String = buildList {
    for (key in listOf("property", "resourceKind", "resourceKey", "requested", "before", "after", "valueSource", "matchesRequested")) {
        result.field(key)?.let { add("$key · $it") }
    }
}.joinToString("\n").ifEmpty { result.toString() }

internal data class WinAppLayoutMetrics(val fields: Map<String, String>) {
    val bounds get() = fields["Screen bounds"] ?: fields["actual"]
    val margin get() = fields["Margin"]
    val padding get() = fields["Padding"]
    fun report() = fields.entries.joinToString("\n") { "${it.key} · ${it.value}" }.ifEmpty { "No layout metrics available." }
}

internal fun layoutReport(layout: JsonObject, properties: JsonObject): String = layoutMetrics(layout, properties).report()

internal fun layoutMetrics(layout: JsonObject, properties: JsonObject) = WinAppLayoutMetrics(buildMap {
    val box = layout.details()
    for (name in listOf("screen", "actual", "desired", "render", "offset", "inParent", "grid", "parent")) {
        val item = box[name]?.takeIf { it.isJsonObject }?.asJsonObject ?: continue
        val position = if (item.has("x")) "(${item.field("x")}, ${item.field("y")})" else ""
        val size = if (item.has("w")) "${item.field("w")} × ${item.field("h")}" else ""
        val metrics = listOf(position, size).filter(String::isNotEmpty).joinToString(" ")
        val label = if (name == "screen") "Screen bounds" else name
        val details = if (name == "parent" || metrics.isEmpty()) {
            item.entrySet().joinToString(", ") { "${it.key} = ${item.field(it.key)}" }
        } else metrics
        put(label, details)
    }
    for (item in properties.details().getAsJsonArray("properties") ?: JsonArray()) {
        val row = item.asJsonObject
        val name = row.field("name")
        if (name == "Margin" || name == "Padding") put(name, row.field("value") ?: "—")
    }
})

internal fun compatibleKeys(response: JsonObject) = response.details().getAsJsonArray("keys")?.map { it.asString }

internal fun resourceReport(response: JsonObject): String = with(response.details()) {
    val keys = compatibleKeys(response)
    if (keys != null) buildString {
        append("${field("prop")} · ${field("valueType")}")
        if (get("partial")?.asBoolean == true) append(" (partial scan)")
        append("\n" + keys.joinToString("\n").ifEmpty { "No compatible keys." })
    } else entrySet().filter { it.key !in listOf("ok", "processId") }
        .joinToString("\n") { "${it.key} · ${field(it.key)}" }
}

internal data class WinAppLogEntry(val level: String, val line: String) {
    fun matches(filter: String) = filter == "All" || level.equals(filter, true) ||
        (filter == "Warning" && level.equals("warn", true)) || (filter == "Info" && level.equals("information", true))
}

internal fun logEntries(response: JsonObject) = response.details().getAsJsonArray("entries")?.toList()?.takeLast(80)?.map { entry ->
    val row = entry.asJsonObject
    WinAppLogEntry(row.field("level").orEmpty(),
        listOf("time", "level", "kind", "component", "message", "exception", "detail")
            .mapNotNull(row::field).joinToString(" · ").ifBlank { row.toString() })
}

internal fun logReport(response: JsonObject): String = with(response.details()) {
    val entries = logEntries(response) ?: return field("reason") ?: "No Reactor logs available."
    (listOfNotNull(field("reason")) + entries.map { it.line }).joinToString("\n").ifEmpty { "No Reactor log entries." }
}

internal data class WinAppSource(val path: Path, val line: Int, val column: Int)

internal fun winAppXamlSourceRoot(file: String, moduleRoot: Path, sourceRoots: List<String>): Path? {
    val relative = runCatching { file.toSafeRelativePath("WinApp XAML source") }.getOrNull() ?: return null
    if (relative.root != null || !file.endsWith(".xaml", true)) return null
    val module = moduleRoot.toRealPath()
    return sourceRoots.mapNotNull { root -> runCatching {
        val directory = Path.of(root).toRealPath()
        val source = directory.resolve(relative).toRealPath()
        directory.takeIf { it.startsWith(module) && source.startsWith(it) && Files.isRegularFile(source) }
    }.getOrNull() }.distinct().singleOrNull()
}

internal fun winAppSource(result: JsonObject, moduleRoot: Path, pid: Long): WinAppSource? {
    if (result["ok"]?.asBoolean != true || result["processId"]?.asLong != pid ||
        result["provenance"]?.asString != "disk-matched") return null
    val line = result["line"]?.asInt ?: return null
    val column = result["column"]?.asInt ?: return null
    val reported = (result["path"] ?: result["file"])?.asString ?: return null
    val root = moduleRoot.toRealPath()
    val path = runCatching { root.resolve(reported).toRealPath() }.getOrNull() ?: return null
    return if (line > 0 && column > 0 && path.startsWith(root) && Files.isRegularFile(path) &&
        path.fileName.toString().endsWith(".xaml", true)) WinAppSource(path, line - 1, column - 1) else null
}

internal data class WinAppTreeElement(val handle: String, val label: String, val depth: Int)

internal fun winAppTreeElements(elements: JsonArray): List<WinAppTreeElement> = buildList {
    fun visit(nodes: JsonArray, depth: Int) {
        for (entry in nodes) {
            val node = entry.asJsonObject
            val handle = node["handle"]?.asString ?: continue
            val type = node["type"]?.asString?.substringAfterLast('.').orEmpty()
            val preview = node["preview"]
            val name = node.field("name")?.takeIf(String::isNotBlank) ?: when {
                preview?.isJsonArray == true -> preview.asJsonArray.firstNotNullOfOrNull {
                    it.asJsonObject.field("value")?.takeIf(String::isNotBlank)
                }.orEmpty()
                preview?.isJsonPrimitive == true -> preview.asString
                else -> ""
            }
            add(WinAppTreeElement(handle, listOf(type, name.take(55)).filter(String::isNotBlank).joinToString(" · "), depth))
            node["children"]?.takeIf { it.isJsonArray }?.let { visit(it.asJsonArray, depth + 1) }
        }
    }
    visit(elements, 0)
}

@Composable
internal fun WinAppRunningAppsPanel(project: Project) {
    val module = selectedWinRTModule(project)
    key(module?.projectDirectory) {
        var apps by remember { mutableStateOf(emptyList<Pair<String, String>>()) }
        var selected by remember { mutableStateOf<String?>(null) }
        var failure by remember { mutableStateOf<String?>(null) }
        var loading by remember { mutableStateOf(module != null) }
        var scan by remember { mutableIntStateOf(0) }
        LaunchedEffect(module?.projectDirectory, scan) {
            if (module == null) return@LaunchedEffect
            loading = true
            failure = null
            try {
                val json = project.service<WinAppClient>().run(module, listOf("devtools", "list", "--include-available", "--json"))
                apps = JsonParser.parseString(json).asJsonObject.getAsJsonArray("apps").map {
                    val app = it.asJsonObject
                    val id = app["processId"].asString
                    val name = app.field("windowTitle")?.takeIf(String::isNotBlank) ?: app.field("processName") ?: "Application"
                    id to "$name · PID $id"
                }.distinctBy { it.first }
                selected = selected?.takeIf { id -> apps.any { it.first == id } } ?: apps.firstOrNull()?.first
            } catch (error: CancellationException) { throw error }
            catch (error: Exception) { failure = error.message ?: "Could not scan running apps." }
            finally { loading = false }
        }
        Column(Modifier.fillMaxSize()) {
            WinRTPanelHeader("Running WinUI 3 Apps", "toolwindows/toolWindowRun", project) {
                if (loading) CircularProgressIndicator(Modifier.size(16.dp))
                WinRTIconButton("Refresh", "actions/refresh", module != null && !loading) { scan++ }
            }
            Column(Modifier.fillMaxSize().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                failure?.let { WinRTStatusBanner(it, WinRTStatusKind.Error) }
                when {
                    module == null -> WinRTEmptyState("No synced modules", "Sync a Windows Gradle module to resolve WinApp.")
                    apps.isEmpty() && !loading -> WinRTEmptyState("No running WinUI 3 apps detected",
                        "Start a WinUI application and scan again.", "toolwindows/toolWindowRun") {
                        WinRTAction("Scan Again", "actions/refresh", primary = true) { scan++ }
                    }
                    apps.isNotEmpty() -> {
                        WinRTChoice("Application", apps, selected) { selected = it }
                        selected?.toLongOrNull()?.let { pid -> key(pid) {
                            WinAppInspector(project, module, pid, "", standalone = true)
                        } }
                    }
                }
            }
        }
    }
}

@Composable
internal fun WinAppInspector(project: Project, module: WinRTModuleData, pid: Long, elementName: String, standalone: Boolean = false) {
    if (standalone) InspectorContent(project, module, pid, elementName, true)
    else WinRTCollapsibleSection("WinApp DevTools") { InspectorContent(project, module, pid, elementName, false) }
}

@Composable
private fun InspectorContent(project: Project, module: WinRTModuleData, pid: Long, elementName: String, standalone: Boolean) {
    val scope = rememberCoroutineScope()
    val selector = remember { TextFieldState(elementName) }
    val property = remember { TextFieldState("Text") }
    val comment = remember { TextFieldState() }
    val resourceKey = remember { TextFieldState() }
    var valueMode by remember { mutableStateOf("literal") }
    val newValue = remember { TextFieldState() }
    var windows by remember { mutableStateOf(emptyList<Pair<String, String>>()) }
    var windowRoot by remember { mutableStateOf<String?>(null) }
    var tree by remember { mutableStateOf(emptyList<WinAppTreeElement>()) }
    var toolbarOpen by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    val tabs = listOf("Tree & Layout", "Properties & Resources", "Logs & Reviews") + if (standalone) listOf("Performance") else emptyList()
    var tab by remember { mutableStateOf(tabs.first()) }
    val reports = remember { mutableStateMapOf<String, String>() }
    val failures = remember { mutableStateMapOf<String, String>() }
    var metrics by remember { mutableStateOf<WinAppLayoutMetrics?>(null) }
    var keys by remember { mutableStateOf(emptyList<String>()) }
    var logs by remember { mutableStateOf(emptyList<WinAppLogEntry>()) }
    var filter by remember { mutableStateOf("All") }
    var comments by remember { mutableStateOf(emptyList<Pair<String, String>>()) }
    val root = Path.of(module.projectDirectory)
    val client = project.service<WinAppClient>()
    fun action(block: suspend () -> String) {
        val destination = tab
        busy = true
        failures.remove(destination)
        scope.launch {
            try { reports[destination] = block() }
            catch (error: CancellationException) { throw error }
            catch (error: Exception) { failures[destination] = error.message ?: "WinApp command failed." }
            finally { busy = false }
        }
    }
    suspend fun command(vararg args: String, acceptedError: String? = null): JsonObject {
        val output = client.run(module, devToolsArgs(pid, *args),
            acceptedJsonError = acceptedError)
        val result = withContext(Dispatchers.Default) { JsonParser.parseString(output).asJsonObject }
        check(result["processId"]?.asLong == pid) { "The selected process has changed. Refresh running apps." }
        return result
    }
    val target = selector.text.toString().trim()
    val canInspect = !busy && target.isNotEmpty()
    val propertyName = property.text.toString().trim()
    val scopeArgs = windowRoot?.let { arrayOf("--root", it) } ?: emptyArray()
    suspend fun methods(): Set<String> {
        val peer = command("call", "DevTools.negotiate").getAsJsonObject("result")
        if (peer["protocolVersion"]?.asString != "0") return emptySet()
        return peer.getAsJsonArray("methods").map { it.asString }.toSet()
    }
    suspend fun handle(): String = command("get-layout", target, *scopeArgs)["handle"].asString
    suspend fun native(method: String, vararg params: String): JsonObject {
        check(method in methods()) { "This WinApp engine does not advertise $method." }
        return command("call", method, *params)
    }
    suspend fun openToolbar() {
        client.run(module, listOf("devtools", "attach", "--overlay", "--pid", pid.toString(), "--source-root", root.toString()))
        toolbarOpen = true
    }
    fun pick(value: String) { selector.edit { replace(0, length, value) } }
    LaunchedEffect(target, windowRoot) {
        metrics = null
        keys = emptyList()
    }
    LaunchedEffect(propertyName) { keys = emptyList() }
    val scroll = key(tab) { rememberScrollState() }
    val bounds = if (standalone) Modifier.fillMaxSize() else Modifier.fillMaxWidth().heightIn(max = 520.dp).fillMaxHeight(.55f)
    Box(bounds) {
      Column(Modifier.fillMaxWidth().verticalScroll(scroll).padding(end = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        WinRTToolbar {
            WinRTAction("Attach", "toolwindows/toolWindowRun", !busy) { action {
                client.run(module, listOf("devtools", "attach", "--pid", pid.toString(), "--source-root", root.toString()))
                "Attached to PID $pid."
            } }
            WinRTIconButton("Overlay Toolbar", "icons/preview/inspector", !busy) { action {
                openToolbar()
                "Toolbar attached to PID $pid."
            } }
            WinRTAction("Refresh Tree", "actions/refresh", !busy) { action {
                val surfaces = native("Surface.list").getAsJsonObject("result").getAsJsonArray("surfaces")
                windows = surfaces.map { it.asJsonObject }.map { surface ->
                    val id = surface["rootHandle"].asString
                    id to ((surface["name"]?.asString ?: "Window") + " · " + surface["window"].asString)
                }
                if (windowRoot != null && windows.none { it.first == windowRoot }) { windowRoot = null; pick("") }
                val currentRoot = windowRoot?.let { arrayOf("--root", it) } ?: emptyArray()
                tree = winAppTreeElements(command("inspect", "--depth", "4", "--all", *currentRoot).getAsJsonArray("elements"))
                "${tree.size} elements"
            } }
            WinRTIconButton("Highlight", "icons/preview/fit", canInspect) { action {
                if (!toolbarOpen) openToolbar()
                native("Overlay.highlight", "handle=" + handle())
                "Highlighted $target."
            } }
            WinRTIconButton("Select in App", "icons/preview/select", canInspect) { action {
                if (!toolbarOpen) openToolbar()
                native("Selection.select", "handle=" + handle())["result"].toString()
            } }
            WinRTIconButton("Open XAML", "fileTypes/xml", canInspect) { action {
                var result = command("get-source", target, *scopeArgs)
                if (result["processId"]?.asLong == pid && result["authoredState"]?.asString == "noFile") {
                    val roots = module.xamlCompilations.flatMap { it.sourceRoots } +
                        module.sourceSets.flatMap { it.kotlinRoots + it.appxResourceRoots }
                    val filesRoot = withContext(Dispatchers.IO) {
                        result["file"]?.asString?.let { winAppXamlSourceRoot(it, root, roots) }
                    }
                    if (filesRoot != null) {
                        client.run(module, listOf("devtools", "attach", "--pid", pid.toString(), "--source-root", filesRoot.toString()))
                        result = command("get-source", target, *scopeArgs)
                    }
                }
                val source = withContext(Dispatchers.IO) { winAppSource(result, root, pid) }
                    ?: return@action "WinApp has no confirmed declaration in this module."
                val file = LocalFileSystem.getInstance().findFileByNioFile(source.path)
                val documents = FileDocumentManager.getInstance()
                val doc = file?.let(documents::getDocument)
                if (doc != null && documents.isDocumentUnsaved(doc))
                    return@action "The editor has unsaved changes. Save and refresh the running view to confirm its declaration."
                if (file == null || doc == null || source.line >= doc.lineCount ||
                    source.column > doc.getLineEndOffset(source.line) - doc.getLineStartOffset(source.line))
                    return@action "The reported coordinates are outside the current document."
                OpenFileDescriptor(project, file, source.line, source.column).navigate(true)
                "${root.relativize(source.path)} · line ${source.line + 1}"
            } }
        }
        if (windows.size > 1 || windowRoot != null) WinRTComboBox("Window", listOf("" to "All windows") + windows, windowRoot.orEmpty(), Modifier.fillMaxWidth()) { id ->
            if (busy) return@WinRTComboBox
            windowRoot = id.ifEmpty { null }
            pick("")
            tree = emptyList()
            action {
                val args = id.takeIf(String::isNotEmpty)?.let { arrayOf("--root", it) } ?: emptyArray()
                tree = winAppTreeElements(command("inspect", "--depth", "4", "--all", *args).getAsJsonArray("elements"))
                "${tree.size} elements"
            }
        }

        Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            TextField(selector, enabled = !busy, modifier = Modifier.weight(1f),
                placeholder = { Text("Name, AutomationId, or DevTools handle") })
            WinRTIconButton("Clear target", "icons/preview/close", canInspect) { pick("") }
        }
        WinRTTabs(tabs, tab, Modifier.fillMaxWidth()) { tab = it }
        if (standalone) WinAppPerformancePanel(project, module, pid, visible = tab == "Performance")
        when (tab) {
            "Tree & Layout" -> {
                WinRTCard {
                    Text("Visual Tree", style = WinRTUiTokens.sectionTitleStyle)
                    if (tree.isEmpty()) WinRTEmptyState("No elements loaded", "Attach to the application and refresh the tree.", "icons/preview/inspector")
                    else WinRTSelectionList(remember(tree) {
                        tree.distinctBy { it.handle }.map { WinRTListRow(it.handle, it.label, "nodes/class", it.depth) }
                    }, target, Modifier.fillMaxWidth().height(220.dp)) { if (!busy) pick(it) }
                    WinRTToolbar {
                        WinRTAction("Children", "nodes/folder", canInspect) { action {
                            tree = winAppTreeElements(command("inspect", target, "--all", "--depth", "3", *scopeArgs).getAsJsonArray("elements"))
                            "${tree.size} elements"
                        } }
                        WinRTAction("Layout", "icons/preview/fit", canInspect) { action {
                            val layout = command("get-layout", target, *scopeArgs)
                            val values = command("get-property", layout["handle"].asString, "--all", *scopeArgs)
                            val result = withContext(Dispatchers.Default) { layoutMetrics(layout, values) }
                            metrics = result
                            result.report()
                        } }
                    }
                }
                metrics?.let { LayoutBox(it) }
            }
            "Properties & Resources" -> {
                val editable = canInspect && propertyName.isNotEmpty()
                WinRTCard {
                    Text("Dependency property", style = WinRTUiTokens.sectionTitleStyle)
                    TextField(property, enabled = !busy, modifier = Modifier.fillMaxWidth())
                    WinRTComboBox("Mode", listOf("literal" to "Literal", "theme" to "ThemeResource",
                        "static" to "StaticResource"), valueMode, Modifier.fillMaxWidth()) { valueMode = it }
                    TextField(newValue, modifier = Modifier.fillMaxWidth(),
                        placeholder = { Text(if (valueMode == "literal") "Value" else "Resource key") })
                    WinRTToolbar {
                        WinRTAction("Apply", "icons/preview/apply", editable, primary = true) { action {
                            val args = livePropertyArgs(target, propertyName, newValue.text.toString(), valueMode)
                            val result = command(*args, *scopeArgs)
                            propertyReport(result)
                        } }
                        WinRTAction("Clear", "icons/preview/reset", editable) { action {
                            native("HotReload.clearProperty", "handle=" + handle(), "prop=$propertyName")
                            command("get-property", target, propertyName, *scopeArgs).toString()
                        } }
                        WinRTAction("Diagnose Binding", "icons/preview/inspector", editable) { action {
                            val name = property.text.toString().trim()
                            val result = command("diagnose-binding", target, name, *scopeArgs, acceptedError = "binding-unavailable")
                            if (result["ok"]?.asBoolean == false && result["processId"]?.asLong == pid) {
                                val live = command("get-property", target, name, *scopeArgs)
                                val item = live.getAsJsonArray("properties")?.map { it.asJsonObject }
                                    ?.singleOrNull { it["name"]?.asString == name } ?: return@action "WinApp did not return $name."
                                val value = item["value"]?.takeIf { it.isJsonPrimitive }?.asString ?: item["value"].toString()
                                val origin = item["valueSource"]?.asString.orEmpty()
                                val summary = "$name = $value ($origin)"
                                if ("Binding.walk" !in methods()) return@action "$summary\nNative path inspection is unavailable."
                                val walk = command("call", "Binding.walk", "handle=" + live["handle"].asString, "prop=$name").getAsJsonObject("result")
                                return@action (listOf(summary) + listOf("state", "path", "reason", "segments").mapNotNull { field ->
                                    walk[field]?.let { "$field · $it" }
                                }).joinToString("\n")
                            }
                            val details = result["result"]?.takeIf { it.isJsonObject }?.asJsonObject ?: result
                            listOf("state", "path", "reason", "error").mapNotNull { field -> details[field]?.let { "$field · $it" } }
                                .joinToString("\n").ifEmpty { details.toString().take(4000) }
                        } }
                    }
                }
                WinRTCard {
                    Text("Resource Lookup", style = WinRTUiTokens.sectionTitleStyle)
                    WinRTAction("List Compatible Keys", "fileTypes/properties", editable) { action {
                        val result = native("Resource.list", "handle=" + handle(), "prop=$propertyName", *scopeArgs)
                        keys = compatibleKeys(result).orEmpty().distinct()
                        resourceReport(result)
                    } }
                    if (keys.isNotEmpty()) WinRTSelectionList(keys.map { WinRTListRow(it, it, "fileTypes/properties") },
                        newValue.text.toString().takeUnless { valueMode == "literal" }, Modifier.fillMaxWidth().height(145.dp)) { selected ->
                        if (valueMode == "literal") valueMode = "theme"
                        newValue.edit { replace(0, length, selected) }
                        resourceKey.edit { replace(0, length, selected) }
                    }
                    Text(".NET Resource Lookup", style = WinRTUiTokens.sectionTitleStyle)
                    TextField(resourceKey, modifier = Modifier.fillMaxWidth(), placeholder = { Text("Resource key") })
                    WinRTAction(if (target.isEmpty()) "Resolve from window root" else "Resolve from element",
                        "icons/preview/inspector", !busy && resourceKey.text.isNotBlank()) { action {
                        val result = command(*resourceArgs(resourceKey.text.toString(), target, *scopeArgs))
                        withContext(Dispatchers.Default) { resourceReport(result) }
                    } }
                }
            }
            "Logs & Reviews" -> {
                WinRTCard {
                    Text("Reactor Logs", style = WinRTUiTokens.sectionTitleStyle)
                    WinRTAction("Refresh Logs", "actions/refresh", !busy) { action {
                        val response = command("logs")
                        logs = logEntries(response).orEmpty()
                        response.details().field("reason") ?: if (logs.isEmpty()) logReport(response) else "${logs.size} log entries"
                    } }
                    WinRTTabs(listOf("All", "Error", "Warning", "Info"), filter, Modifier.fillMaxWidth()) { filter = it }
                    val colors = JewelTheme.globalColors.text
                    val output = buildAnnotatedString {
                        for (entry in logs) {
                            if (!entry.matches(filter)) continue
                            if (length > 0) append('\n')
                            val color = when {
                                entry.matches("Warning") -> colors.warning
                                entry.matches("Error") -> colors.error
                                else -> colors.normal
                            }
                            withStyle(SpanStyle(color = color)) { append(entry.line) }
                        }
                    }
                    WinRTMonospaceOutput(output, placeholder = "No matching log entries.")
                }
                WinRTCard {
                    Text("Review Comments", style = WinRTUiTokens.sectionTitleStyle)
                    TextField(comment, enabled = !busy, modifier = Modifier.fillMaxWidth(), placeholder = { Text("Review comment") })
                    WinRTToolbar {
                        WinRTAction("Save Comment", "actions/edit", canInspect && comment.text.isNotBlank()) { action {
                            command("comments", "add", target, "--source-root", root.toString(), "--text", comment.text.toString())
                            comment.edit { replace(0, length, "") }
                            "Comment saved for $target."
                        } }
                        WinRTAction("Load Project Comments", "nodes/project", !busy) { action {
                            val result = command("comments", "list", "--source-root", root.toString(), "--project", root.toString())
                            comments = result.getAsJsonArray("comments").map { item ->
                                val row = item.asJsonObject
                                val name = row.getAsJsonObject("anchor")?.getAsJsonObject("identity")?.field("name")
                                listOfNotNull(name, row.field("status")).joinToString(" · ").ifEmpty { "Project" } to row.field("text").orEmpty()
                            }
                            comments.joinToString("\n") { "${it.first} · ${it.second}" }.ifEmpty { "No project comments." }
                        } }
                    }
                    comments.forEach { (anchor, text) -> WinRTKeyValueRow(anchor, text) }
                }
            }
        }
        if (tab != "Performance" || reports.containsKey(tab) || failures.containsKey(tab) || busy) WinRTCard {
            Text("Output", style = WinRTUiTokens.sectionTitleStyle)
            if (busy) CircularProgressIndicator(Modifier.size(16.dp))
            failures[tab]?.let { WinRTStatusBanner(it, WinRTStatusKind.Error) }
            WinRTMonospaceOutput(failures[tab] ?: reports[tab].orEmpty())
        }
      }
      androidx.compose.foundation.VerticalScrollbar(rememberScrollbarAdapter(scroll),
          Modifier.align(androidx.compose.ui.Alignment.CenterEnd).matchParentSize().wrapContentWidth(androidx.compose.ui.Alignment.End))
    }
}

@Composable
private fun LayoutBox(metrics: WinAppLayoutMetrics) {
    WinRTCard {
        WinRTKeyValueRow("Margin", metrics.margin ?: "—")
        WinRTCard {
            WinRTKeyValueRow("Bounds", metrics.bounds ?: "—")
            WinRTCard { WinRTKeyValueRow("Padding", metrics.padding ?: "—") }
        }
        for ((name, value) in metrics.fields) {
            if (name !in listOf("Margin", "Padding", "Screen bounds")) WinRTKeyValueRow(name.replaceFirstChar { it.uppercase() }, value)
        }
    }
}
