@file:OptIn(io.github.composefluent.winrt.runtime.InternalWinRTApi::class)

package io.github.composefluent.winrt.ide.hotreload

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import io.github.composefluent.winrt.ide.ui.*
import io.github.composefluent.winrt.runtime.WinUIXamlHotReloadStep
import org.jetbrains.jewel.ui.component.*

internal fun WinUIXamlHotReloadState.canResetApplication(matchesLaunch: Boolean) =
    matchesLaunch && connected && !busy && !rebuildingCode

internal fun WinUIXamlHotReloadState.statusBadge() = when {
    rebuildingCode -> "Rebuilding…" to WinRTStatusKind.Info
    connected -> "Connected · ${roots.size} roots" to WinRTStatusKind.Success
    else -> "Disconnected" to WinRTStatusKind.Neutral
}

internal fun hotReloadMessageKind(message: String) = when {
    listOf("failed", "error", "cannot", "could not", "timed out").any { message.contains(it, true) } -> WinRTStatusKind.Error
    listOf("requires", "skipped", "outdated", "unavailable", "build is needed", "paused").any { message.contains(it, true) } -> WinRTStatusKind.Warning
    listOf("restored", "restarted", "applied").any { message.contains(it, true) } -> WinRTStatusKind.Success
    else -> WinRTStatusKind.Info
}
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
internal fun WinUIXamlHotReloadPanel(project: Project) {
    val service = project.service<WinUIXamlHotReloadService>()
    val state by service.state.collectAsState()
    val automatic by service.automatic.collectAsState()
    val module = selectedWinRTModule(project)
    var task by remember(module?.projectDirectory) { mutableStateOf<String?>(null) }
    val launches = module?.hotReloadLaunches.orEmpty().distinctBy { it.executable }
    val launch = launches.firstOrNull { it.taskName == task } ?: launches.firstOrNull()
    val reset: @Composable () -> Unit = {
        if (state.connected && module != null && launch != null) {
            Tooltip(tooltip = { Text("Restart without restoring local control state") }) {
                WinRTAction("Reload Application (Resets State)", "icons/preview/reset",
                    enabled = state.canResetApplication(service.usesLaunch(module, launch))) {
                    service.rebuild(module, launch, resetState = true)
                }
            }
        }
    }
    Column(Modifier.fillMaxSize()) {
        WinRTPanelHeader("XAML Hot Reload", "actions/restart", project, status = {
            val (label, kind) = state.statusBadge()
            WinRTStatusBadge(label, kind)
        })
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item {
                when {
                    module == null -> WinRTEmptyState("No synced modules", "Sync Gradle to load your WinUI application.")
                    launches.isEmpty() -> WinRTEmptyState("No development launches", "Select a WinUI application module and prepare XAML.")
                    else -> WinRTCard {
                        WinRTChoice("Launch", launches.map { it.taskName to it.taskName }, launch?.taskName) { task = it }
                    }
                }
            }
            if (state.message.isNotBlank()) item { WinRTStatusBanner(state.message, hotReloadMessageKind(state.message)) }
            if (state.connected && state.reloadSuggested) item {
                WinRTStatusBanner("This edit needs a rebuild. Reloading resets local page state.", WinRTStatusKind.Warning, action = reset)
            }
            if (state.projectCodeChanged && state.pid != null) item {
                WinRTStatusBanner("The application is still running the previous compiled code.", WinRTStatusKind.Warning)
            }
            state.restartOutcome?.let { outcome -> item {
                WinRTStatusBanner(outcome, hotReloadMessageKind(outcome), dismiss = service::dismissRestartOutcome)
            } }
            item {
                WinRTToolbar {
                    val idle = !state.busy && !state.rebuildingCode
                    if (state.connected) WinRTAction("Apply Changes", "icons/preview/apply", idle, primary = true) { service.apply() }
                    else if (module != null && launch != null) WinRTAction("Start Application", "actions/execute",
                        idle && state.pid == null, primary = true) { service.start(module, launch) }
                    if (module != null && launch != null) WinRTAction("Rebuild & Restart", "actions/restart", idle) {
                        service.rebuild(module, launch)
                    }
                    if (!state.reloadSuggested) reset()
                    if (state.pid != null) WinRTAction("Stop", "actions/stopRefresh") { service.stop() }
                }
                CheckboxRow("Apply changes automatically (rebuild when needed)", automatic, service::setAutomatic)
            }
            if (state.connected) item {
                WinRTCollapsibleSection("Loaded XAML Roots", state.roots.size, initiallyExpanded = true) {
                    state.roots.forEach { root ->
                        WinRTCard {
                            WinRTToolbar {
                                Text(root.className, style = WinRTUiTokens.sectionTitleStyle)
                                WinRTStatusBadge("v${root.version}")
                            }
                            WinRTKeyValueRow("Resource", root.resourcePath)
                            WinRTCollapsibleSection("Named elements", root.elements.size) { Text(root.elements.joinToString()) }
                        }
                    }
                }
            }
            if (state.values.isNotEmpty()) item {
                WinRTCollapsibleSection("Live Overrides", state.values.size) {
                    state.values.forEach { value ->
                        val path = value.path.joinToString("") { step -> when (step) {
                            is WinUIXamlHotReloadStep.Property -> ".${step.name}"
                            is WinUIXamlHotReloadStep.Key -> "[${step.name}]"
                            is WinUIXamlHotReloadStep.Index -> "[${step.index}]"
                        } }
                        WinRTKeyValueRow("${value.element.ifEmpty { "root" }}$path.${value.property}", value.value.toString())
                    }
                }
            }
            item {
                WinRTCollapsibleSection("Connection Controls") {
                    state.pid?.let { WinRTKeyValueRow("Process", it.toString()) }
                    WinRTToolbar {
                        WinRTAction("Reconnect", "actions/refresh", !state.busy) { service.reconnect() }
                        WinRTAction("Disconnect", "icons/preview/close") { service.disconnect() }
                    }
                }
            }
            item {
                WinRTCollapsibleSection("Supported Edits") {
                    Text("• Update properties, local resources, explicit styles and supported child collections live.")
                    Text("• Switch named-element events to compatible compiled handlers. Moving controls may change focus and load state.")
                    Text("• Rebuild for new handlers, names, bindings, templates, parent changes, theme expressions and external dictionaries.")
                    Text("• A failed build keeps the current app. Restart restores compatible named controls unless you reset state.")
                }
            }
        }
    }
}
