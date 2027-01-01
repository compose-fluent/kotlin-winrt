package io.github.composefluent.winrt.ide.preview

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.google.gson.JsonParser
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import io.github.composefluent.winrt.ide.gradle.WinRTModuleData
import io.github.composefluent.winrt.ide.project.WinAppClient
import io.github.composefluent.winrt.ide.ui.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.jetbrains.jewel.ui.component.CircularProgressIndicator
import org.jetbrains.jewel.ui.component.Text
import java.nio.file.Path
import java.util.UUID

@Composable
internal fun WinAppPerformancePanel(project: Project, module: WinRTModuleData, pid: Long, visible: Boolean = true) {
    val scope = rememberCoroutineScope()
    val client = project.service<WinAppClient>()
    var capture by remember { mutableStateOf<String?>(null) }
    var directory by remember { mutableStateOf<Path?>(null) }
    var phase by remember { mutableIntStateOf(0) }
    var view by remember { mutableStateOf("frames") }
    var report by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf<String?>(null) }
    fun work(action: suspend () -> String) {
        failure = null
        busy = true
        scope.launch {
            try { report = action() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) { failure = error.message ?: "Performance command failed." }
            finally { busy = false }
        }
    }
    // Keep the capture and its coroutine alive when the inspector switches tabs.
    if (!visible) return
    WinRTCard {
        Text("Performance recording", style = WinRTUiTokens.sectionTitleStyle)
        WinRTToolbar {
            if (capture != null) WinRTStatusBadge("Recording…", WinRTStatusKind.Error)
            else WinRTAction("Record", "icons/preview/timeline", primary = true, enabled = !busy && capture == null, onClick = { work {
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
            WinRTAction(if (phase == 0) "Mark Start" else "Mark End", "actions/stopWatch", enabled = !busy && capture != null && phase < 2, onClick = { work {
                val name = if (phase == 0) "interaction-start" else "interaction-end"
                client.run(module, listOf("perf", "mark", requireNotNull(capture), "--name", name, "--json"))
                phase++
                "Marked $name"
            } })
            WinRTAction("Stop", "actions/stopRefresh", enabled = !busy && capture != null, onClick = { work {
                client.run(module, listOf("perf", "stop", requireNotNull(capture), "--json"))
                capture = null
                "Recording saved to $directory"
            } })
        }
        WinRTComboBox("Performance report", listOf("frames" to "Frames", "parsing" to "XAML parsing",
            "resources" to "Resources", "elements" to "Elements"), view) { view = it }
        WinRTAction("Analyze", "icons/preview/inspector", enabled = !busy && directory != null && capture == null, onClick = { work {
            val markers = if (phase == 2) listOf("--from-marker", "interaction-start", "--to-marker", "interaction-end") else emptyList()
            client.run(module, listOf("perf", "analyze", requireNotNull(directory).toString(), "--view", view) + markers)
        } })
        if (busy) CircularProgressIndicator(Modifier.size(16.dp))
        failure?.let { WinRTStatusBanner(it, WinRTStatusKind.Error) }
        WinRTMonospaceOutput(report, 320.dp, "Record an interaction to see the report.")
    }
}
