package io.github.composefluent.winrt.ide.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.service
import com.intellij.openapi.externalSystem.importing.ImportSpecBuilder
import com.intellij.openapi.externalSystem.service.execution.ProgressExecutionMode
import com.intellij.openapi.externalSystem.util.ExternalSystemUtil
import com.intellij.openapi.util.io.FileUtil
import org.jetbrains.plugins.gradle.util.GradleConstants
import com.intellij.openapi.project.Project
import com.intellij.openapi.wm.ToolWindow
import com.intellij.openapi.wm.ToolWindowFactory
import io.github.composefluent.winrt.ide.project.WinRTProjectService
import io.github.composefluent.winrt.ide.project.WinRTGradleTasks
import io.github.composefluent.winrt.ide.analysis.WinUIXamlSnapshotService
import org.jetbrains.jewel.bridge.addComposeTab
import org.jetbrains.jewel.ui.component.*

class WinRTToolWindowFactory : ToolWindowFactory {
    override fun createToolWindowContent(project: Project, toolWindow: ToolWindow) {
        project.service<WinRTProjectService>().refreshFromGradleCache()
        toolWindow.addComposeTab("Overview", focusOnClickInside = true) { WinRTOverviewPanel(project) }
        toolWindow.addComposeTab("Hot Reload", focusOnClickInside = true) {
            io.github.composefluent.winrt.ide.hotreload.WinUIXamlHotReloadPanel(project)
        }
        toolWindow.addComposeTab("Preview", focusOnClickInside = true) {
            io.github.composefluent.winrt.ide.preview.WinUIXamlPreviewPanel(project)
        }
        toolWindow.addComposeTab("Visual Tree", focusOnClickInside = true) {
            io.github.composefluent.winrt.ide.preview.WinUIXamlPreviewPanel(project, treeOnly = true)
        }
        toolWindow.addComposeTab("Running Apps", focusOnClickInside = true) {
            io.github.composefluent.winrt.ide.preview.WinAppRunningAppsPanel(project)
        }
        toolWindow.addComposeTab("NuGet", focusOnClickInside = true) {
            io.github.composefluent.winrt.ide.nuget.WinRTNuGetPanel(project)
        }
        toolWindow.addComposeTab("Resources", focusOnClickInside = true) {
            io.github.composefluent.winrt.ide.resources.WinRTResourcesPanel(project)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun WinRTOverviewPanel(project: Project) {
    val service = project.service<WinRTProjectService>()
    val snapshots by project.service<WinUIXamlSnapshotService>().state.collectAsState()
    val module = selectedWinRTModule(project)
    Column(Modifier.fillMaxSize()) {
        WinRTPanelHeader("Kotlin WinRT", "nodes/project", project) {
            WinRTIconButton("Sync Gradle", "actions/refresh") {
                ApplicationManager.getApplication().invokeLater {
                    if (project.isDisposed) return@invokeLater
                    val spec = ImportSpecBuilder(project, GradleConstants.SYSTEM_ID).use(ProgressExecutionMode.IN_BACKGROUND_ASYNC)
                    if (module == null) ExternalSystemUtil.refreshProjects(spec)
                    else ExternalSystemUtil.refreshProject(FileUtil.toSystemIndependentName(
                        service.buildRootFor(module) ?: module.projectDirectory), spec)
                }
            }
        }
        if (module == null) {
            WinRTEmptyState("No synced modules", "Sync Gradle to load your Kotlin WinRT modules.")
            return@Column
        }
        val hasXaml = module.xamlCompilations.isNotEmpty()
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item {
                WinRTCard {
                    Text("Module summary", style = WinRTUiTokens.sectionTitleStyle)
                    WinRTToolbar { module.targets.forEach { WinRTStatusBadge(it.name, WinRTStatusKind.Info) } }
                    WinRTKeyValueRow("Kotlin", module.kotlinVersion)
                    WinRTKeyValueRow("Windows SDK", module.windowsSdkVersion.ifEmpty { "Not selected" })
                    if (hasXaml) {
                        val states = module.xamlCompilations.mapNotNull { snapshots[WinUIXamlSnapshotService.key(it.declarationsFile)] }
                        val errors = states.mapNotNull { it.error }.distinct()
                        when {
                            errors.isNotEmpty() -> WinRTStatusBanner(errors.joinToString("\n"), WinRTStatusKind.Error)
                            states.size < module.xamlCompilations.size -> WinRTStatusBanner(
                                "Prepare XAML to enable generated members in the editor.", WinRTStatusKind.Warning)
                            else -> WinRTStatusBadge("Ready · ${states.flatMap { it.declarations.pages }.distinctBy { it.className }.size} XAML classes",
                                WinRTStatusKind.Success)
                        }
                    }
                }
            }
            item {
                WinRTToolbar {
                    if (hasXaml) WinRTAction("Prepare XAML", "actions/compile", primary = true) { WinRTGradleTasks.prepareXaml(project, module) }
                    module.manifestFiles.firstOrNull()?.let { manifest ->
                        WinRTAction("Manifest Designer", "fileTypes/xml", primary = !hasXaml) {
                            io.github.composefluent.winrt.ide.resources.WinRTXmlFormEditorProvider.open(project, manifest)
                        }
                    }
                    WinRTAction("Open build.gradle.kts", "actions/edit") { service.openFile("${module.projectDirectory}/build.gradle.kts") }
                }
            }
            item {
                WinRTCollapsibleSection("Project Details") {
                    WinRTKeyValueRow("Project path", module.projectDirectory)
                    Text("Source sets", style = WinRTUiTokens.sectionTitleStyle)
                    module.sourceSets.forEach { WinRTKeyValueRow(it.name, it.dependsOn.joinToString().ifEmpty { "No dependencies" }) }
                    if (module.packages.isNotEmpty()) Text("NuGet packages", style = WinRTUiTokens.sectionTitleStyle)
                    module.packages.forEach {
                        Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                            Text(it.id, Modifier.weight(1f))
                            WinRTStatusBadge(it.version)
                        }
                    }
                }
            }
        }
    }
}
