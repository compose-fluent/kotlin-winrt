package io.github.composefluent.winrt.ide.preview

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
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
import io.github.composefluent.winrt.ide.ui.WinRTComboBox
import io.github.composefluent.winrt.ide.ui.WinRTModulePicker
import io.github.composefluent.winrt.ide.ui.selectedWinRTModule
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.jewel.ui.component.*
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

internal fun layoutReport(layout: JsonObject, properties: JsonObject): String = buildList {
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
        add("$label · $details")
    }
    for (item in properties.getAsJsonArray("properties")) {
        val row = item.asJsonObject
        val name = row.field("name")
        if (name == "Margin" || name == "Padding") add("$name · ${row.field("value")}")
    }
}.joinToString("\n").ifEmpty { "No layout metrics available." }

internal fun resourceReport(response: JsonObject): String = with(response.details()) {
    val keys = getAsJsonArray("keys")?.map { it.asString }
    if (keys != null) buildString {
        append("${field("prop")} · ${field("valueType")}")
        if (get("partial")?.asBoolean == true) append(" (partial scan)")
        append("\n" + keys.joinToString("\n").ifEmpty { "No compatible keys." })
    } else entrySet().filter { it.key !in listOf("ok", "processId") }
        .joinToString("\n") { "${it.key} · ${field(it.key)}" }
}

internal fun logReport(response: JsonObject): String = with(response.details()) {
    val entries = getAsJsonArray("entries") ?: return field("reason") ?: "No Reactor logs available."
    val lines = entries.toList().takeLast(80).map { entry ->
        val row = entry.asJsonObject
        listOf("time", "level", "kind", "component", "message", "exception", "detail")
            .mapNotNull(row::field).joinToString(" · ").ifBlank { row.toString() }
    }
    (listOfNotNull(field("reason")) + lines).joinToString("\n").ifEmpty { "No Reactor log entries." }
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
    Column(Modifier.fillMaxSize().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        WinRTModulePicker(project)
        if (module == null) { Text("Sync a Windows Gradle module to resolve WinApp."); return@Column }
        key(module.projectDirectory) {
            val scope = rememberCoroutineScope()
            var apps by remember { mutableStateOf(emptyList<Pair<String, String>>()) }
            var selected by remember { mutableStateOf<String?>(null) }
            var status by remember { mutableStateOf("") }
            var loading by remember { mutableStateOf(false) }
            Link("Find running WinUI 3 apps", enabled = !loading, onClick = {
                loading = true
                scope.launch {
                    try {
                        val json = project.service<WinAppClient>().run(module, listOf("devtools", "list", "--include-available", "--json"))
                        apps = JsonParser.parseString(json).asJsonObject.getAsJsonArray("apps").map {
                            val app = it.asJsonObject
                            val id = app["processId"].asString
                            val name = (app["windowTitle"] ?: app["processName"]).asString
                            id to "$name · PID $id"
                        }
                        selected = selected?.takeIf { id -> apps.any { it.first == id } }
                        status = if (apps.isEmpty()) "No running WinUI 3 apps found." else ""
                    } catch (error: CancellationException) { throw error }
                    catch (error: Exception) { status = error.message.orEmpty() }
                    finally { loading = false }
                }
            })
            if (status.isNotEmpty()) Text(status)
            if (apps.isNotEmpty()) WinRTComboBox("Application", apps, selected, Modifier.fillMaxWidth()) { selected = it }
            selected?.toLongOrNull()?.let { pid -> key(pid) {
                WinAppPerformancePanel(project, module, pid)
                WinAppInspector(project, module, pid, "", standalone = true)
            } }
        }
    }
}

@Composable
internal fun WinAppInspector(project: Project, module: WinRTModuleData, pid: Long, elementName: String, standalone: Boolean = false) {
    var expanded by remember { mutableStateOf(standalone) }
    Link(if (expanded) "Hide WinApp DevTools" else "WinApp DevTools", onClick = { expanded = !expanded })
    if (!expanded) return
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
    var report by remember { mutableStateOf("") }
    val root = Path.of(module.projectDirectory)
    val client = project.service<WinAppClient>()
    fun action(block: suspend () -> String) {
        busy = true
        scope.launch {
            try { report = block() }
            catch (error: CancellationException) { throw error }
            catch (error: Exception) { report = error.message ?: "WinApp command failed." }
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
    Column(Modifier.fillMaxWidth().heightIn(max = if (standalone) 900.dp else 390.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Link("Attach DevTools to PID $pid", enabled = !busy, onClick = { action {
            client.run(module, listOf("devtools", "attach", "--pid", pid.toString(), "--source-root", root.toString()))
            "Attached to PID $pid."
        } })
        Link("Open in-app inspector toolbar", enabled = !busy, onClick = { action {
            openToolbar()
            "Toolbar attached to PID $pid."
        } })
        Link("Refresh windows and visual tree", enabled = !busy, onClick = { action {
            val surfaces = native("Surface.list").getAsJsonObject("result").getAsJsonArray("surfaces")
            windows = surfaces.map { it.asJsonObject }.map { surface ->
                val id = surface["rootHandle"].asString
                id to ((surface["name"]?.asString ?: "Window") + " · " + surface["window"].asString)
            }
            if (windowRoot != null && windows.none { it.first == windowRoot }) { windowRoot = null; pick("") }
            val currentRoot = windowRoot?.let { arrayOf("--root", it) } ?: emptyArray()
            tree = winAppTreeElements(command("inspect", "--depth", "4", "--all", *currentRoot).getAsJsonArray("elements"))
            "${tree.size} elements"
        } })
        if (windows.isNotEmpty()) WinRTComboBox("Window", listOf("" to "All windows") + windows, windowRoot.orEmpty(), Modifier.fillMaxWidth()) { id ->
            windowRoot = id.ifEmpty { null }
            pick("")
            tree = emptyList()
            action {
                val args = id.takeIf(String::isNotEmpty)?.let { arrayOf("--root", it) } ?: emptyArray()
                tree = winAppTreeElements(command("inspect", "--depth", "4", "--all", *args).getAsJsonArray("elements"))
                "${tree.size} elements"
            }
        }
        if (tree.isNotEmpty()) Column(Modifier.heightIn(max = 155.dp).verticalScroll(rememberScrollState())) {
            tree.forEach { node -> Link(node.label, modifier = Modifier.padding(start = (node.depth * 8).dp),
                onClick = { pick(node.handle) }) }
        }
        Text("Element name, AutomationId or DevTools handle")
        TextField(selector, modifier = Modifier.fillMaxWidth())
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Link("Children", enabled = canInspect, onClick = { action {
                tree = winAppTreeElements(command("inspect", target, "--all", "--depth", "3", *scopeArgs).getAsJsonArray("elements"))
                "${tree.size} elements"
            } })
            Link("Layout", enabled = canInspect, onClick = { action {
                val layout = command("get-layout", target, *scopeArgs)
                val values = command("get-property", layout["handle"].asString, "--all", *scopeArgs)
                withContext(Dispatchers.Default) { layoutReport(layout, values) }
            } })
            Link("Highlight", enabled = canInspect, onClick = { action {
                if (!toolbarOpen) openToolbar()
                native("Overlay.highlight", "handle=" + handle())
                "Highlighted $target."
            } })
            Link("Select in app", enabled = canInspect, onClick = { action {
                if (!toolbarOpen) openToolbar()
                native("Selection.select", "handle=" + handle())["result"].toString()
            } })
        }
        Link("Open runtime XAML declaration", enabled = canInspect, onClick = { action {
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
        } })
        Text("Dependency property")
        TextField(property, modifier = Modifier.fillMaxWidth())
        Link("Diagnose binding", enabled = canInspect && property.text.isNotBlank(), onClick = { action {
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
        } })
        Link("List compatible resource keys", enabled = canInspect && propertyName.isNotEmpty(), onClick = { action {
            val result = native("Resource.list", "handle=" + handle(), "prop=$propertyName", *scopeArgs)
            withContext(Dispatchers.Default) { resourceReport(result) }
        } })
        Text("Resource key (.NET lookup)")
        TextField(resourceKey, modifier = Modifier.fillMaxWidth())
        Link(if (target.isEmpty()) "Resolve from window root" else "Resolve from element",
            enabled = !busy && resourceKey.text.isNotBlank(), onClick = { action {
                val result = command(*resourceArgs(resourceKey.text.toString(), target, *scopeArgs))
                withContext(Dispatchers.Default) { resourceReport(result) }
            } })
        WinRTComboBox("Live value", listOf("literal" to "Literal", "theme" to "ThemeResource",
            "static" to "StaticResource"), valueMode, Modifier.fillMaxWidth()) { valueMode = it }
        Text(if (valueMode == "literal") "Live value" else "Resource key to apply")
        TextField(newValue, modifier = Modifier.fillMaxWidth())
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Link("Apply value", enabled = canInspect && propertyName.isNotEmpty(), onClick = { action {
                val args = livePropertyArgs(target, propertyName, newValue.text.toString(), valueMode)
                val result = command(*args, *scopeArgs)
                propertyReport(result)
            } })
            Link("Clear local value", enabled = canInspect && propertyName.isNotEmpty(), onClick = { action {
                native("HotReload.clearProperty", "handle=" + handle(), "prop=$propertyName")
                command("get-property", target, propertyName, *scopeArgs).toString()
            } })
        }
        Link("Refresh Reactor logs", enabled = !busy, onClick = { action {
            val logs = command("logs")
            withContext(Dispatchers.Default) { logReport(logs) }
        } })
        Text("Review comment")
        TextField(comment, modifier = Modifier.fillMaxWidth())
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Link("Save comment", enabled = canInspect && comment.text.isNotBlank(), onClick = { action {
                command("comments", "add", target, "--source-root", root.toString(), "--text", comment.text.toString())
                comment.edit { replace(0, length, "") }
                "Comment saved for $target."
            } })
            Link("Project comments", enabled = !busy, onClick = { action {
                val result = command("comments", "list", "--source-root", root.toString(), "--project", root.toString())
                result.getAsJsonArray("comments").joinToString("\n") { item ->
                    val row = item.asJsonObject
                    val name = row.getAsJsonObject("anchor")?.getAsJsonObject("identity")?.get("name")
                    listOf(name, row["status"], row["text"]).filterNotNull().filter { it.isJsonPrimitive }
                        .joinToString(" · ") { it.asString }
                }.ifEmpty { "No project comments." }
            } })
        }
        if (busy) Text("Waiting for WinApp…") else if (report.isNotBlank()) SelectionContainer { Text(report.take(8000)) }
    }
}
