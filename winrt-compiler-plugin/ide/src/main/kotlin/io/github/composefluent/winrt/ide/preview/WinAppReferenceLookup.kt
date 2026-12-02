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
import kotlinx.coroutines.launch
import org.jetbrains.jewel.ui.component.Link
import org.jetbrains.jewel.ui.component.Text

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
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Link("Find XAML examples", enabled = !busy, onClick = { fetch {
                val json = client.run(module, listOf("find-ui", query, "--max", "3", "--json"))
                scenarios = JsonParser.parseString(json).asJsonObject.getAsJsonArray("matches").flatMap { match ->
                    match.asJsonObject.getAsJsonArray("scenarios").map { item ->
                        val scenario = item.asJsonObject
                        scenario["id"].asString to scenario["header"].asString
                    }
                }
                if (scenarios.isEmpty()) "No XAML examples found." else ""
            } })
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
