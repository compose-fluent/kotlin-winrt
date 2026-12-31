package io.github.composefluent.winrt.ide.preview

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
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
import org.jetbrains.jewel.ui.component.Link
import org.jetbrains.jewel.ui.component.Text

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
        var busy by remember { mutableStateOf(false) }
        fun fetch(action: suspend () -> String) {
            busy = true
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
                results.report
            }
        }
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Link("Find XAML examples", enabled = !busy, onClick = {
                lookup(listOf("find-ui", query, "--max", "3", "--json"))
            })
            Link("Learn / Samples (sends query to Microsoft Learn)", enabled = !busy, onClick = {
                lookup(askArguments(query))
            })
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for ((label, verb) in listOf("SDK search" to "", "Members" to "members", "Enum values" to "enums")) {
                    Link(label, enabled = !busy, onClick = { fetch {
                        scenarios = emptyList()
                        client.run(module, listOf("find-api") + listOf(verb).filter(String::isNotEmpty) +
                            listOf(query.trim(), "--project", "sdk"))
                    } })
                }
            }
            if (scenarios.isNotEmpty() || output.isNotEmpty()) Column(Modifier.heightIn(max = 190.dp).verticalScroll(rememberScrollState())) {
                for ((id, title) in scenarios) Link(title, enabled = !busy, onClick = { fetch {
                    val json = client.run(module, listOf("find-ui", "--id", id, "--json"))
                    JsonParser.parseString(json).asJsonObject.getAsJsonArray("results").firstOrNull()
                        ?.asJsonObject?.get("content")?.asString ?: "Sample unavailable."
                } })
                if (output.isNotEmpty()) SelectionContainer { Text(output.take(16000)) }
            }
            if (busy) Text("Looking up $query…")
        }
    }
}
