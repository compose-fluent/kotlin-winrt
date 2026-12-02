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
import io.github.composefluent.winrt.ide.ui.WinRTComboBox
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.jetbrains.jewel.ui.component.Link
import org.jetbrains.jewel.ui.component.Text
import java.nio.file.Path
import java.util.UUID

@Composable
internal fun WinAppPerformancePanel(project: Project, module: WinRTModuleData, pid: Long) {
    var expanded by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val client = project.service<WinAppClient>()
    var capture by remember { mutableStateOf<String?>(null) }
    var directory by remember { mutableStateOf<Path?>(null) }
    var phase by remember { mutableIntStateOf(0) }
    var view by remember { mutableStateOf("frames") }
    var report by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    fun work(action: suspend () -> String) {
        busy = true
        scope.launch {
            try { report = action() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) { report = error.message.orEmpty() }
            finally { busy = false }
        }
    }
    Link(if (expanded) "Hide performance recording" else "Performance recording", onClick = { expanded = !expanded })
    if (!expanded) return
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Link("Record", enabled = !busy && capture == null, onClick = { work {
                val dest = Path.of(module.buildDirectory, "kotlin-winrt", "performance", "$pid-${UUID.randomUUID()}")
                val raw = client.run(module, listOf("perf", "start", "--app", pid.toString(), "--output", dest.toString(),
                    "--duration-sec", "120", "--max-size-mib", "48", "--json"))
                val result = JsonParser.parseString(raw).asJsonObject
                check(result.getAsJsonObject("target")["pid"].asLong == pid) { "Unexpected capture target." }
                capture = result["id"].asString
                directory = dest
                phase = 0
                "Capture $capture · $dest"
            } })
            Link(if (phase == 0) "Mark start" else "Mark end", enabled = !busy && capture != null && phase < 2, onClick = { work {
                val name = if (phase == 0) "interaction-start" else "interaction-end"
                client.run(module, listOf("perf", "mark", requireNotNull(capture), "--name", name, "--json"))
                phase++
                "Marked $name"
            } })
            Link("Stop", enabled = !busy && capture != null, onClick = { work {
                client.run(module, listOf("perf", "stop", requireNotNull(capture), "--json"))
                capture = null
                "Recording saved to $directory"
            } })
        }
        WinRTComboBox("Performance report", listOf("frames" to "Frames", "parsing" to "XAML parsing",
            "resources" to "Resources", "elements" to "Elements"), view) { view = it }
        Link("Analyze recording", enabled = !busy && directory != null, onClick = { work {
            val markers = if (phase == 2) listOf("--from-marker", "interaction-start", "--to-marker", "interaction-end") else emptyList()
            client.run(module, listOf("perf", "analyze", requireNotNull(directory).toString(), "--view", view) + markers)
        } })
        if (busy) Text("Waiting for WinApp…")
        if (report.isNotEmpty()) SelectionContainer {
            Text(report.take(16000), modifier = Modifier.heightIn(max = 160.dp).verticalScroll(rememberScrollState()))
        }
    }
}
