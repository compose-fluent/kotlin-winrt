package io.github.composefluent.winrt.ide.preview

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.jewel.ui.component.*
import java.nio.file.Files
import java.nio.file.Path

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

@Composable
internal fun WinAppInspector(project: Project, module: WinRTModuleData, pid: Long, elementName: String) {
    var expanded by remember { mutableStateOf(false) }
    Link(if (expanded) "Hide WinApp DevTools" else "WinApp DevTools", onClick = { expanded = !expanded })
    if (!expanded) return
    val scope = rememberCoroutineScope()
    val selector = remember { TextFieldState(elementName) }
    val property = remember { TextFieldState("Text") }
    val comment = remember { TextFieldState() }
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
        val output = client.run(module, listOf("devtools") + args + listOf("--app", pid.toString(), "--json"),
            acceptedJsonError = acceptedError)
        return JsonParser.parseString(output).asJsonObject
    }
    val target = selector.text.toString().trim()
    val canInspect = !busy && target.isNotEmpty()
    Column(Modifier.fillMaxWidth().heightIn(max = 255.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Link("Attach DevTools to PID $pid", enabled = !busy, onClick = { action {
            client.run(module, listOf("devtools", "attach", "--pid", pid.toString(), "--source-root", root.toString()))
            "Attached to PID $pid."
        } })
        Text("Element name, AutomationId or DevTools handle")
        TextField(selector, modifier = Modifier.fillMaxWidth())
        Link("Open runtime XAML declaration", enabled = canInspect, onClick = { action {
            var result = command("get-source", target)
            if (result["processId"]?.asLong == pid && result["authoredState"]?.asString == "noFile") {
                val roots = module.xamlCompilations.flatMap { it.sourceRoots } +
                    module.sourceSets.flatMap { it.kotlinRoots + it.appxResourceRoots }
                val filesRoot = withContext(Dispatchers.IO) {
                    result["file"]?.asString?.let { winAppXamlSourceRoot(it, root, roots) }
                }
                if (filesRoot != null) {
                    client.run(module, listOf("devtools", "attach", "--pid", pid.toString(), "--source-root", filesRoot.toString()))
                    result = command("get-source", target)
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
        Text("Binding property")
        TextField(property, modifier = Modifier.fillMaxWidth())
        Link("Diagnose binding", enabled = canInspect && property.text.isNotBlank(), onClick = { action {
            val name = property.text.toString().trim()
            val result = command("diagnose-binding", target, name, acceptedError = "binding-unavailable")
            if (result["ok"]?.asBoolean == false && result["processId"]?.asLong == pid) {
                val live = command("get-property", target, name)
                val item = live.getAsJsonArray("properties")?.map { it.asJsonObject }
                    ?.singleOrNull { it["name"]?.asString == name } ?: return@action "WinApp did not return $name."
                val value = item["value"]?.asString.orEmpty()
                val origin = item["valueSource"]?.asString.orEmpty()
                return@action "$name = $value ($origin)\nWinApp's binding trace requires a .NET runtime."
            }
            val details = result["result"]?.takeIf { it.isJsonObject }?.asJsonObject ?: result
            listOf("state", "path", "reason", "error").mapNotNull { field -> details[field]?.let { "$field · $it" } }
                .joinToString("\n").ifEmpty { details.toString().take(4000) }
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
