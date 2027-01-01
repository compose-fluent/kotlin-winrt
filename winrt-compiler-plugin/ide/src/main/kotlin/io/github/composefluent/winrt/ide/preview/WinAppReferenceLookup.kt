package io.github.composefluent.winrt.ide.preview

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import com.intellij.ide.BrowserUtil
import io.github.composefluent.winrt.ide.ui.*
import org.jetbrains.jewel.intui.markdown.bridge.ProvideMarkdownStyling
import org.jetbrains.jewel.markdown.Markdown
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.google.gson.JsonParser
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import io.github.composefluent.winrt.ide.gradle.WinRTModuleData
import io.github.composefluent.winrt.ide.project.WinAppClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.jewel.ui.component.*

internal fun askArguments(query: String) = listOf("ask", query.trim(), "--json")

internal data class ReferenceResults(val scenarios: List<Pair<String, String>>, val report: String)

internal fun referenceResults(json: String): ReferenceResults {
    val data = JsonParser.parseString(json).asJsonObject
    val scenarios = data.getAsJsonArray("matches").flatMap { match ->
        match.asJsonObject.getAsJsonArray("scenarios").map { item ->
            val scenario = item.asJsonObject
            scenario["id"].asString to scenario["header"].asString
        }
    }
    val report = buildList {
        data.getAsJsonArray("docs")?.forEach { doc ->
            add(listOf("title", "url", "excerpt").mapNotNull { key ->
                doc.asJsonObject[key]?.takeIf { it.isJsonPrimitive }?.asString
            }.joinToString("\n"))
        }
        for (key in listOf("docsError", "samplesError")) {
            data[key]?.takeIf { it.isJsonPrimitive }?.let { add(it.asString) }
        }
        if (isEmpty() && scenarios.isEmpty()) add("No results found.")
    }
    return ReferenceResults(scenarios, report.joinToString("\n\n"))
}

@Composable
internal fun WinAppReferenceLookup(project: Project, module: WinRTModuleData, query: String) {
    if (query.isBlank()) return
    key(module.projectDirectory, query) {
        val scope = rememberCoroutineScope()
        val client = project.service<WinAppClient>()
        var scenarios by remember { mutableStateOf(emptyList<Pair<String, String>>()) }
        var output by remember { mutableStateOf("") }
        var docs by remember { mutableStateOf(false) }
        var busy by remember { mutableStateOf(false) }
        fun fetch(action: suspend () -> String) {
            busy = true
            docs = false
            output = ""
            scope.launch {
                try { output = action() }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (error: Exception) { output = error.message.orEmpty() }
                finally { busy = false }
            }
        }
        fun lookup(args: List<String>) {
            scenarios = emptyList()
            fetch {
                val json = client.run(module, args)
                val results = withContext(Dispatchers.Default) { referenceResults(json) }
                scenarios = results.scenarios
                docs = true
                results.report
            }
        }
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            ReferenceActions(busy) { action ->
                when (action) {
                    ReferenceAction.Examples -> lookup(listOf("find-ui", query, "--max", "3", "--json"))
                    ReferenceAction.Learn -> lookup(askArguments(query))
                    else -> fetch {
                        scenarios = emptyList()
                        client.run(module, listOf("find-api") + listOfNotNull(action.verb) +
                            listOf(query.trim(), "--project", "sdk"))
                    }
                }
            }
            if (scenarios.isNotEmpty()) {
                Column(Modifier.fillMaxWidth().heightIn(max = 96.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    for ((id, title) in scenarios) OutlinedButton(enabled = !busy, modifier = Modifier.fillMaxWidth(),
                        onClick = { fetch {
                            val json = client.run(module, listOf("find-ui", "--id", id, "--json"))
                            JsonParser.parseString(json).asJsonObject.getAsJsonArray("results").firstOrNull()
                                ?.asJsonObject?.get("content")?.asString ?: "Sample unavailable."
                        } }) { Text(title) }
                }
            }
            if (output.isNotEmpty()) {
                if (docs) ReferenceDocs(project, output)
                else WinRTMonospaceOutput(output, maxHeight = 160.dp)
            }
        }
    }
}

internal enum class ReferenceAction(val label: String, val verb: String? = null) {
    Examples("XAML Examples"), Learn("Learn & Samples"), Api("SDK API"), Members("Members", "members"), Enums("Enums", "enums")
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
internal fun ReferenceActions(busy: Boolean, select: (ReferenceAction) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        if (busy) CircularProgressIndicator(Modifier.size(16.dp))
        Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            ReferenceAction.entries.forEach { action ->
                if (action == ReferenceAction.Learn) Tooltip(tooltip = { Text("Sends query to Microsoft Learn") }) {
                    DesignerButton(action.label, !busy) { select(action) }
                } else DesignerButton(action.label, !busy) { select(action) }
            }
        }
    }
}

@Composable
internal fun ReferenceDocs(project: Project, report: String) {
    val content = remember(report) {
        report.take(16000).lines().joinToString("\n") { line ->
            if (line.startsWith("https://") && line.none { it.isWhitespace() }) "<$line>" else line
        }
    }
    WinRTCard {
        Column(Modifier.fillMaxWidth().heightIn(max = 160.dp).verticalScroll(rememberScrollState())) {
            ProvideMarkdownStyling(project) {
                Markdown(content, onUrlClick = { url ->
                    if (url.startsWith("https://")) BrowserUtil.browse(url)
                })
            }
        }
    }
}
