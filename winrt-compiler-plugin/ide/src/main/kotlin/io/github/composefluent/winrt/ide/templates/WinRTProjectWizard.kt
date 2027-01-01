package io.github.composefluent.winrt.ide.templates

import androidx.compose.foundation.VerticalScrollbar
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.intellij.execution.RunManager
import com.intellij.ide.util.PropertiesComponent
import com.intellij.ide.util.projectWizard.WizardContext
import com.intellij.ide.wizard.*
import com.intellij.openapi.components.service
import com.intellij.openapi.externalSystem.importing.ImportSpecBuilder
import com.intellij.openapi.externalSystem.model.execution.ExternalSystemTaskExecutionSettings
import com.intellij.openapi.externalSystem.service.execution.ProgressExecutionMode
import com.intellij.openapi.externalSystem.util.ExternalSystemUtil
import com.intellij.openapi.fileChooser.FileChooser
import com.intellij.openapi.fileChooser.FileChooserDescriptorFactory
import com.intellij.openapi.project.Project
import com.intellij.openapi.projectRoots.JavaSdk
import com.intellij.openapi.projectRoots.ProjectJdkTable
import com.intellij.openapi.roots.ProjectRootManager
import com.intellij.openapi.ui.ValidationInfo
import com.intellij.openapi.util.IconLoader
import com.intellij.ui.dsl.builder.Align
import com.intellij.ui.dsl.builder.Panel
import io.github.composefluent.winrt.ide.nuget.WinRTNuGetBrowser
import io.github.composefluent.winrt.ide.nuget.WinRTNuGetSources
import io.github.composefluent.winrt.ide.project.WinRTProjectService
import io.github.composefluent.winrt.ide.run.WinRTApplicationConfigurationType
import io.github.composefluent.winrt.ide.ui.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.jewel.bridge.compose
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.component.*
import org.jetbrains.plugins.gradle.settings.DistributionType
import org.jetbrains.plugins.gradle.settings.GradleProjectSettings
import org.jetbrains.plugins.gradle.settings.GradleSettings
import org.jetbrains.plugins.gradle.util.GradleConstants
import java.nio.file.Path
import javax.swing.Icon

internal val WinRTWizardIcon: Icon = IconLoader.getIcon("/icons/toolWindowWinRT.svg", WinRTProjectWizard::class.java)

class WinRTProjectWizard : GeneratorNewProjectWizard {
    override val id = "kotlin.winrt"
    override val name = "Kotlin WinRT"
    override val icon: Icon = WinRTWizardIcon
    override fun createStep(context: WizardContext): NewProjectWizardStep =
        NewProjectWizardChainStep(RootNewProjectWizardStep(context))
            .nextStep(::NewProjectWizardBaseStep)
            .nextStep { WinRTWizardStep(it) }
}

@Composable
internal fun WinRTTemplateCardGrid(
    selectedKind: WinRTTemplateKind,
    columns: Int = 2,
    onSelectKind: (WinRTTemplateKind) -> Unit,
) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        WinRTTemplateKind.entries.chunked(columns.coerceAtLeast(1)).forEach { rowItems ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                rowItems.forEach { template ->
                    val isSelected = selectedKind == template
                    val interaction = remember { MutableInteractionSource() }
                    val hovered by interaction.collectIsHoveredAsState()
                    val shape = RoundedCornerShape(6.dp)
                    val accent = JewelTheme.globalColors.outlines.focused
                    val bg = when {
                        isSelected -> accent.copy(alpha = .11f)
                        hovered -> JewelTheme.contentColor.copy(alpha = .05f)
                        else -> WinRTUiTokens.surfaceCardBackground
                    }
                    val borderColor = if (isSelected) accent else WinRTUiTokens.subtleBorderColor
                    val badgeKind = when {
                        !template.defaultJvm -> WinRTStatusKind.Success
                        template.xaml -> WinRTStatusKind.Info
                        else -> WinRTStatusKind.Neutral
                    }
                    Column(
                        Modifier.weight(1f).heightIn(min = 74.dp)
                            .background(bg, shape)
                            .border(if (isSelected) 1.5.dp else 1.dp, borderColor, shape)
                            .hoverable(interaction)
                            .clickable(interactionSource = interaction, indication = null, role = Role.RadioButton) { onSelectKind(template) }
                            .semantics { selected = isSelected; contentDescription = template.title }
                            .padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Icon(winRTIcon(template.iconPath), null, Modifier.size(15.dp))
                            Text(template.title, Modifier.weight(1f), style = WinRTUiTokens.sectionTitleStyle, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            if (template.badge.isNotEmpty()) WinRTStatusBadge(template.badge, badgeKind)
                        }
                        if (template.description.isNotEmpty()) {
                            Text(template.description, color = WinRTUiTokens.secondaryTextColor, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
                if (rowItems.size < columns) Spacer(Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun WinRTBuildSystemCard(
    title: String,
    badge: String,
    badgeKind: WinRTStatusKind,
    description: String,
    isSelected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val shape = RoundedCornerShape(6.dp)
    val accent = JewelTheme.globalColors.outlines.focused
    val bg = when {
        isSelected -> accent.copy(alpha = .11f)
        hovered -> JewelTheme.contentColor.copy(alpha = .05f)
        else -> WinRTUiTokens.surfaceCardBackground
    }
    Column(
        modifier
            .background(bg, shape)
            .border(if (isSelected) 1.5.dp else 1.dp, if (isSelected) accent else WinRTUiTokens.subtleBorderColor, shape)
            .hoverable(interaction)
            .clickable(interactionSource = interaction, indication = null, role = Role.RadioButton, onClick = onClick)
            .semantics { selected = isSelected; contentDescription = title }
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(title, Modifier.weight(1f), style = WinRTUiTokens.sectionTitleStyle, maxLines = 1, overflow = TextOverflow.Ellipsis)
            WinRTStatusBadge(badge, badgeKind)
        }
        Text(description, color = WinRTUiTokens.secondaryTextColor, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

internal class WinRTWizardStep(
    private val base: NewProjectWizardBaseStep,
    initialKind: WinRTTemplateKind = WinRTTemplateKind.WinUIApplication,
    private val compactTemplatePicker: Boolean = false,
) : AbstractNewProjectWizardStep(base) {
    private val checkout = TextFieldState(PropertiesComponent.getInstance().getValue("kotlin.winrt.toolchain.checkout", ""))
    private val packageName = TextFieldState("io.github.composefluent.winrt.app")
    private val installedSdks = service<WinRTInstalledSdks>()
    private val sdk = TextFieldState()
    private val jdk = TextFieldState(PropertiesComponent.getInstance().getValue("kotlin.winrt.jdk",
        System.getenv("JAVA_HOME") ?: System.getProperty("java.home")))
    private val manifestCli = TextFieldState()
    private val appSdk = TextFieldState("2.7.2")
    private var appSdkVersions by mutableStateOf(listOf("2.7.2"))
    private var appSdkLoading by mutableStateOf(false)
    private var appSdkError by mutableStateOf<String?>(null)
    private var sdkRefresh by mutableStateOf(0)
    private var appSdkPrerelease by mutableStateOf(false)
    private val dependencies = TextFieldState()
    private val projections = TextFieldState(":winrt-projections")
    private val buildRoot = TextFieldState(context.project?.let { GradleSettings.getInstance(it).linkedProjectsSettings.firstOrNull()?.externalProjectPath }.orEmpty())
    private var kind by mutableStateOf(initialKind)
    private var jvm by mutableStateOf(initialKind.defaultJvm)
    private var mingwX64 by mutableStateOf(true)
    private var packaged by mutableStateOf(true)
    private var kar by mutableStateOf(false)
    private var cliProject by mutableStateOf(false)
    private var prepare by mutableStateOf(true)
    private var toolkitVersion by mutableStateOf(WinRTBundledToolchain.VERSION)
    private var toolkitVersions by mutableStateOf(listOf(toolkitVersion))
    private var toolkitLoading by mutableStateOf(false)
    private var toolkitRefresh by mutableStateOf(0)
    private var useMavenLocal by mutableStateOf(false)
    private var useSourceToolchain by mutableStateOf(false)
    private var includeWinUI by mutableStateOf(true)
    private var validate: () -> Unit = {}
    var validationChanged: () -> Unit = {}
    fun validationMessage(): String? = error()
    fun targetDirectory(): Path = target()

    private fun options() = WinRTTemplateOptions(base.name, packageName.text.toString().trim(), kind,
        sdk.text.toString().trim(), appSdk.text.toString().trim(), packaged || kind.uwp,
        dependencies.text.toString().split(',').map(String::trim).filter(String::isNotEmpty),
        projectionModule = projections.text.toString().trim(), includeWinUI = includeWinUI && !kind.uwp,
        jvm = jvm, mingwX64 = mingwX64, kar = kar && mingwX64 && !kind.application, includeUwp = kind.uwp,
        toolkitVersion = toolkitVersion, useMavenLocal = useMavenLocal)

    private fun manifestExecutable(): Path? = manifestCli.text.toString().trim()
        .takeIf { kind.application && !kind.uwp && it.isNotEmpty() }?.let { Path.of(it).toAbsolutePath() }

    private fun error(): String? = runCatching {
        if (cliProject) return null
        require(!installedSdks.state.value.loading) { "Detecting locally installed Windows SDK versions…" }
        require(installedSdks.state.value.sdks.any { it.version == sdk.text.toString() }) {
            "Install the selected Windows SDK on this machine, then refresh the SDK list. NuGet metadata alone is insufficient."
        }
        options().validate()
        manifestExecutable()?.let { require(java.nio.file.Files.isRegularFile(it)) { "Select an existing WinApp CLI executable." } }
        val jdkPath = Path.of(jdk.text.toString().trim())
        require(java.nio.file.Files.isRegularFile(jdkPath.resolve("include/jni.h")) &&
            java.nio.file.Files.readString(jdkPath.resolve("release")).contains(Regex("JAVA_VERSION=\"25(?:[.\"]|-)"))) {
            "Select a full JDK 25 installation, including JNI headers for the Windows launcher."
        }
        if (context.isCreatingNewProject) {
            if (useSourceToolchain) WinRTTemplates.validateToolchain(Path.of(checkout.text.toString().trim()))
            else require(WinRTBundledToolchain.available()) { "The bundled Gradle wrapper is missing. Reinstall the IDE plugin." }
        } else {
            val root = Path.of(buildRoot.text.toString().trim()).toAbsolutePath().normalize()
            require(java.nio.file.Files.isRegularFile(root.resolve("settings.gradle.kts"))) { "Select the existing Gradle build root." }
            require(target().parent == root) { "Set Location to the selected Gradle build root." }
        }
    }.exceptionOrNull()?.message

    private fun browseFolder(field: TextFieldState) {
        FileChooser.chooseFile(FileChooserDescriptorFactory.createSingleFolderDescriptor(), context.project, null)?.let { folder ->
            field.edit { replace(0, length, folder.path) }
        }
    }

    private fun browseFile(field: TextFieldState) {
        FileChooser.chooseFile(FileChooserDescriptorFactory.createSingleFileNoJarsDescriptor(), context.project, null)?.let { file ->
            field.edit { replace(0, length, file.path) }
        }
    }

    override fun setupUI(builder: Panel) {
        val component = compose(focusOnClickInside = true) {
            val installed by installedSdks.state.collectAsState()
            LaunchedEffect(Unit) {
                val cli = withContext(Dispatchers.IO) {
                    com.intellij.execution.configurations.PathEnvironmentVariableUtil.findInPath("winapp.exe")?.toPath()
                        ?.takeIf { runCatching { WinAppWizardManifest.supports(it) }.getOrDefault(false) }
                }
                if (cli != null && manifestCli.text.isEmpty()) manifestCli.edit { replace(0, length, cli.toString()) }
            }
            LaunchedEffect(installed) {
                if (installed.sdks.none { it.version == sdk.text.toString() })
                    sdk.edit { replace(0, length, installed.sdks.firstOrNull()?.version.orEmpty()) }
                validate(); validationChanged()
            }
            LaunchedEffect(checkout.text, useSourceToolchain, appSdkPrerelease, sdkRefresh) {
                kotlinx.coroutines.delay(300)
                appSdkLoading = true; appSdkError = null
                try {
                    val available = withContext(Dispatchers.IO) {
                        val basePath = checkout.text.toString().takeIf { useSourceToolchain && it.isNotBlank() }?.let(Path::of) ?: Path.of(base.path)
                        val feed = WinRTNuGetSources.read(basePath).firstOrNull { it.address.startsWith("https://") }
                            ?: error("No HTTPS NuGet source is configured. Choose a cached Windows App SDK version.")
                        WinRTNuGetBrowser(feed).versions("Microsoft.WindowsAppSDK", appSdkPrerelease)
                    }
                    appSdkVersions = (available + appSdk.text.toString()).filter(String::isNotBlank).distinct()
                } catch (error: kotlinx.coroutines.CancellationException) { throw error }
                catch (error: Exception) { appSdkError = "Cannot refresh Windows App SDK versions: ${error.message}. The template default remains available." }
                finally { appSdkLoading = false }
            }
            LaunchedEffect(Unit) {
                snapshotFlow { listOf(checkout.text, packageName.text, jdk.text, sdk.text, appSdk.text, dependencies.text, buildRoot.text, projections.text, kind, packaged, includeWinUI, useSourceToolchain, toolkitVersion, useMavenLocal, jvm, mingwX64, cliProject, kar) }
                    .collect { validate(); validationChanged() }
            }
            val scrollState = rememberScrollState()
            var showAllTemplates by remember { mutableStateOf(!compactTemplatePicker) }
            val selectTemplate: (WinRTTemplateKind) -> Unit = { next ->
                kind = next
                jvm = next.defaultJvm
                mingwX64 = true
                if (next.uwp) packaged = true
                if (compactTemplatePicker) showAllTemplates = false
            }
            Box(Modifier.fillMaxSize()) {
                Column(
                    Modifier.fillMaxSize().verticalScroll(scrollState).padding(top = 8.dp, bottom = 12.dp, end = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    if (compactTemplatePicker && !showAllTemplates) {
                        WinRTCard {
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Icon(winRTIcon(kind.iconPath), null, Modifier.size(16.dp))
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        Text(kind.title, style = WinRTUiTokens.sectionTitleStyle, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        if (kind.badge.isNotEmpty()) {
                                            val badgeKind = when {
                                                !kind.defaultJvm -> WinRTStatusKind.Success
                                                kind.xaml -> WinRTStatusKind.Info
                                                else -> WinRTStatusKind.Neutral
                                            }
                                            WinRTStatusBadge(kind.badge, badgeKind)
                                        }
                                    }
                                    if (kind.description.isNotEmpty()) {
                                        Text(kind.description, color = WinRTUiTokens.secondaryTextColor, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
                                }
                                OutlinedButton(onClick = { showAllTemplates = true }) { Text("Change…") }
                            }
                        }
                    } else {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                            Text("Template", style = WinRTUiTokens.sectionTitleStyle)
                            if (compactTemplatePicker) OutlinedButton(onClick = { showAllTemplates = false }) { Text("Done") }
                        }
                        WinRTTemplateCardGrid(selectedKind = kind, onSelectKind = selectTemplate)
                    }
                    if (context.isCreatingNewProject) {
                        WinRTCard {
                            Text("Build System", style = WinRTUiTokens.sectionTitleStyle)
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                WinRTBuildSystemCard(
                                    title = "Gradle (Kotlin DSL)",
                                    badge = "Recommended",
                                    badgeKind = WinRTStatusKind.Info,
                                    description = "Full support for WinUI 3, Native, UWP, XAML, MSIX packaging, and KAR publishing.",
                                    isSelected = !cliProject,
                                    modifier = Modifier.weight(1f),
                                    onClick = { cliProject = false },
                                )
                                WinRTBuildSystemCard(
                                    title = "Kotlin Toolchain 0.15.0",
                                    badge = "Experimental",
                                    badgeKind = WinRTStatusKind.Warning,
                                    description = "Declarative project.yaml / module.yaml preview for JVM & mingwX64 using KAR.",
                                    isSelected = cliProject,
                                    modifier = Modifier.weight(1f),
                                    onClick = { cliProject = true },
                                )
                            }
                        }
                    }
                    if (cliProject) {
                        WinRTStatusBanner(
                            if (kind.xaml || kind.uwp)
                                "XAML and UWP packaging are currently Gradle-only. Creating with Kotlin Toolchain 0.15.0 generates the declarative multiplatform WinRT starter (JVM + mingwX64 + KAR)."
                            else
                                "Kotlin 2.5.0 declarative toolchain preview for JVM and mingwX64. Requires JDK 25, local KAR publications, and Windows.winmd.",
                            if (kind.xaml || kind.uwp) WinRTStatusKind.Warning else WinRTStatusKind.Info,
                        )
                        WinRTCard {
                            Text("Starter Highlights", style = WinRTUiTokens.sectionTitleStyle)
                            WinRTKeyValueRow("Build files", "project.yaml · shared/module.yaml · jvm-app · windows-app")
                            WinRTKeyValueRow("Targets", "JVM & mingwX64 with KAR WinRT runtime dependencies")
                            WinRTKeyValueRow("Next steps", "Follow the generated README.md to publish local KAR artifacts and run .\\kotlin.bat build.")
                        }
                        return@Column
                    }

                    WinRTCard {
                        Text("Targets & Identity", style = WinRTUiTokens.sectionTitleStyle)
                        Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
                            CheckboxRow("JVM", checked = jvm, onCheckedChange = { jvm = it })
                            CheckboxRow("mingwX64 (Native)", checked = mingwX64, onCheckedChange = { mingwX64 = it })
                            if (!kind.application && mingwX64) {
                                CheckboxRow("Publish Kotlin Archive (KAR)", kar, { kar = it })
                            }
                        }
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text("Kotlin package", color = WinRTUiTokens.secondaryTextColor)
                            TextField(
                                packageName,
                                placeholder = { Text("io.github.composefluent.winrt.app") },
                                modifier = Modifier.fillMaxWidth().semantics { contentDescription = "Kotlin package" },
                            )
                        }
                    }

                    WinRTCard {
                        Text("SDKs & Toolchain", style = WinRTUiTokens.sectionTitleStyle)
                        if (context.isCreatingNewProject && !useSourceToolchain) {
                            LaunchedEffect(toolkitRefresh) {
                                toolkitLoading = true
                                try {
                                    val versions = withContext(Dispatchers.IO) { WinRTPluginVersionResolver.fetchVersions() }
                                    toolkitVersions = WinRTPluginVersionResolver.selectableVersions(versions)
                                    toolkitVersion = WinRTPluginVersionResolver.resolveDefault(versions)
                                } finally {
                                    toolkitLoading = false
                                }
                            }
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text("Kotlin WinRT version", Modifier.weight(1f), color = WinRTUiTokens.secondaryTextColor)
                                    if (toolkitLoading) CircularProgressIndicator(Modifier.size(14.dp))
                                    WinRTIconButton("Refresh Kotlin WinRT versions", "actions/refresh", enabled = !toolkitLoading) { toolkitRefresh++ }
                                }
                                WinRTComboBox("Kotlin WinRT version", toolkitVersions.map { it to it }, toolkitVersion, Modifier.fillMaxWidth()) {
                                    toolkitVersion = it
                                }
                            }
                        }
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text("JDK 25 installation", color = WinRTUiTokens.secondaryTextColor)
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                TextField(
                                    jdk,
                                    placeholder = { Text("Path to full JDK 25 home") },
                                    modifier = Modifier.weight(1f).semantics { contentDescription = "JDK 25 installation" },
                                )
                                OutlinedButton(onClick = { browseFolder(jdk) }) { Text("Browse…") }
                            }
                        }
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text("Windows SDK version", Modifier.weight(1f), color = WinRTUiTokens.secondaryTextColor)
                                if (installed.loading) CircularProgressIndicator(Modifier.size(14.dp))
                                WinRTIconButton("Refresh installed SDKs", "actions/refresh", enabled = !installed.loading) { installedSdks.refresh() }
                            }
                            WinRTComboBox("Windows SDK version", installed.sdks.map { it.version to "${it.version} · installed" }, sdk.text.toString(), Modifier.fillMaxWidth()) {
                                sdk.edit { replace(0, length, it) }
                            }
                            Text("Requires a locally installed Windows SDK (headers, libraries, WinMD metadata, and packaging tools).", color = WinRTUiTokens.secondaryTextColor)
                            if (!installed.loading && installed.sdks.isEmpty()) {
                                WinRTStatusBanner("No complete Windows SDK was found. Install a Windows SDK and click Refresh.", WinRTStatusKind.Warning)
                            }
                        }
                        if (kind == WinRTTemplateKind.ProjectionLibrary) {
                            CheckboxRow("Include WinUI projections", checked = includeWinUI, onCheckedChange = { includeWinUI = it })
                        }
                        if (kind.uwp) {
                            Text("Uses Windows.UI.Xaml and WinUI 2 (Microsoft.UI.Xaml 2.8.7) inside a UWP AppContainer.", color = WinRTUiTokens.secondaryTextColor)
                        } else if (kind.xaml || (kind == WinRTTemplateKind.ProjectionLibrary && includeWinUI)) {
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text("Windows App SDK version", Modifier.weight(1f), color = WinRTUiTokens.secondaryTextColor)
                                    if (appSdkLoading) CircularProgressIndicator(Modifier.size(14.dp))
                                    WinRTIconButton("Refresh Windows App SDK versions", "actions/refresh", enabled = !appSdkLoading) { sdkRefresh++ }
                                }
                                WinRTComboBox("Windows App SDK version", appSdkVersions.map { it to it }, appSdk.text.toString(), Modifier.fillMaxWidth()) {
                                    appSdk.edit { replace(0, length, it) }
                                }
                                CheckboxRow("Include prerelease Windows App SDK versions", appSdkPrerelease, { appSdkPrerelease = it })
                                appSdkError?.let { WinRTStatusBanner(it, WinRTStatusKind.Warning) }
                            }
                        }
                    }

                    WinRTCard {
                        Text(if (kind.application) "Packaging & Sync" else "Module & Sync", style = WinRTUiTokens.sectionTitleStyle)
                        if (!context.isCreatingNewProject) {
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text("Existing Gradle build root", color = WinRTUiTokens.secondaryTextColor)
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                    TextField(buildRoot, modifier = Modifier.weight(1f).semantics { contentDescription = "Existing Gradle build root" })
                                    OutlinedButton(onClick = { browseFolder(buildRoot) }) { Text("Browse…") }
                                }
                            }
                            if (kind != WinRTTemplateKind.ProjectionLibrary && kind != WinRTTemplateKind.AuthoredComponent) {
                                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text("Shared SDK projection module", color = WinRTUiTokens.secondaryTextColor)
                                    TextField(projections, placeholder = { Text(":winrt-projections") }, modifier = Modifier.fillMaxWidth().semantics { contentDescription = "Shared SDK projection module" })
                                }
                            }
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text("Module dependencies (comma-separated project paths)", color = WinRTUiTokens.secondaryTextColor)
                                TextField(dependencies, placeholder = { Text(":controls, :resources") }, modifier = Modifier.fillMaxWidth().semantics { contentDescription = "Module dependencies" })
                            }
                        }
                        if (kind.application) {
                            if (kind.uwp) {
                                CheckboxRow("MSIX AppContainer package (required for UWP)", checked = true, onCheckedChange = {}, enabled = false)
                            } else {
                                CheckboxRow("MSIX package identity", checked = packaged, onCheckedChange = { packaged = it })
                                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text("WinApp CLI executable for manifest generation (optional)", color = WinRTUiTokens.secondaryTextColor)
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                        TextField(
                                            manifestCli,
                                            placeholder = { Text("Bundled WinApp ${WinAppWizardManifest.version} manifest") },
                                            modifier = Modifier.weight(1f).semantics { contentDescription = "WinApp CLI executable" },
                                        )
                                        OutlinedButton(onClick = { browseFile(manifestCli) }) { Text("Browse…") }
                                    }
                                    Text("Leave empty to use the bundled WinApp ${WinAppWizardManifest.version} manifest and project artwork.", color = WinRTUiTokens.secondaryTextColor)
                                }
                            }
                        }
                        CheckboxRow("Prepare projections and XAML after Gradle sync", checked = prepare, onCheckedChange = { prepare = it })
                    }

                    if (context.isCreatingNewProject) {
                        WinRTCollapsibleSection("Advanced") {
                            CheckboxRow("Use a local toolchain checkout (advanced)", useSourceToolchain, { useSourceToolchain = it })
                            CheckboxRow("Include mavenLocal() repository (for local builds)", useMavenLocal,
                                { useMavenLocal = it }, enabled = !useSourceToolchain)
                            if (useSourceToolchain) {
                                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text("Kotlin WinRT toolchain checkout", color = WinRTUiTokens.secondaryTextColor)
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                        TextField(checkout, modifier = Modifier.weight(1f).semantics { contentDescription = "Kotlin WinRT toolchain checkout" })
                                        OutlinedButton(onClick = { browseFolder(checkout) }) { Text("Browse…") }
                                    }
                                }
                            }
                        }
                    }
                }
                VerticalScrollbar(rememberScrollbarAdapter(scrollState), Modifier.align(Alignment.CenterEnd).fillMaxHeight())
            }
        }
        component.preferredSize = java.awt.Dimension(740, 560)
        component.minimumSize = java.awt.Dimension(480, 320)
        builder.row {
            cell(component).align(Align.FILL).resizableColumn()
                .validationRequestor { request -> validate = { request(); context.requestWizardButtonsUpdate() } }
                .validationOnInput { error()?.let { ValidationInfo(it, component) } }
                .validationOnApply { error()?.let { ValidationInfo(it, component) } }
        }.resizableRow()
    }

    override fun setupProject(project: Project) {
        error()?.let { error(it) }
        if (cliProject) {
            WinRTTemplateWriter.create(project, target(), WinRTTemplates.toolchainProject())
            return
        }
        val selected = options()
        val newProject = context.isCreatingNewProject
        val target = target()
        val root = if (newProject) target else Path.of(buildRoot.text.toString().trim()).toAbsolutePath().normalize()
        val moduleName = if (newProject) WinRTTemplates.primaryModule(kind) else selected.name
        val cli = manifestExecutable()
        val files = if (newProject) {
            val source = if (useSourceToolchain) Path.of(checkout.text.toString().trim()) else null
            WinRTTemplates.project(selected, source, cli)
        } else WinRTTemplates.module(selected, cli)
        WinRTTemplateWriter.create(project, target, files, if (newProject) null else root)
        if (newProject && useSourceToolchain) PropertiesComponent.getInstance().setValue("kotlin.winrt.toolchain.checkout", checkout.text.toString().trim())
        val jdkHome = jdk.text.toString().trim()
        val jdks = ProjectJdkTable.getInstance().allJdks
        val javaSdk = jdks.firstOrNull { com.intellij.openapi.util.io.FileUtil.pathsEqual(it.homePath, jdkHome) }
            ?: JavaSdk.getInstance().createJdk(generateSequence(1) { it + 1 }
                .map { if (it == 1) "Kotlin WinRT JDK 25" else "Kotlin WinRT JDK 25 ($it)" }
                .first { candidate -> jdks.none { it.name == candidate } }, jdkHome, false).also {
                com.intellij.openapi.application.ApplicationManager.getApplication().runWriteAction { ProjectJdkTable.getInstance().addJdk(it) }
            }
        if (newProject) com.intellij.openapi.application.ApplicationManager.getApplication().runWriteAction {
            ProjectRootManager.getInstance(project).projectSdk = javaSdk
        }
        PropertiesComponent.getInstance().setValue("kotlin.winrt.jdk", jdkHome)
        if (kind.application) {
            val execution = ExternalSystemTaskExecutionSettings().apply {
                externalProjectPath = com.intellij.openapi.util.io.FileUtil.toSystemIndependentName(root.toString())
                externalSystemIdString = GradleConstants.SYSTEM_ID.id
                executionName = io.github.composefluent.winrt.ide.project.WinRTRunConfigurationNames.displayName(moduleName,
                    if (selected.jvm) "jvm" else "mingwX64", selected.packaged)
                val task = if (selected.jvm) {
                    if (selected.packaged) "runWinAppPackage" else "runWindows"
                } else {
                    if (selected.packaged) "runWinAppPackageMingwX64MainDebugExecutable" else "runDebugExecutableMingwX64"
                }
                taskNames = listOf(":$moduleName:$task")
            }
            WinRTApplicationConfigurationType.create(project, execution).let {
                RunManager.getInstance(project).addConfiguration(it)
                RunManager.getInstance(project).selectedConfiguration = it
            }
        }
        // Shared source documents participate in the IDE command/undo stack before Gradle sees them.
        if (!newProject) {
            val documents = com.intellij.openapi.fileEditor.FileDocumentManager.getInstance()
            com.intellij.openapi.vfs.LocalFileSystem.getInstance().findFileByNioFile(root.resolve("settings.gradle.kts"))
                ?.let(documents::getDocument)?.let(documents::saveDocument)
        }
        val externalRoot = com.intellij.openapi.util.io.FileUtil.toSystemIndependentName(root.toString())
        val linked = GradleProjectSettings().apply {
            externalProjectPath = externalRoot
            distributionType = DistributionType.DEFAULT_WRAPPED
            gradleJvm = javaSdk.name
        }
        if (prepare) project.service<WinRTProjectService>().prepareAfterImport(root.resolve(moduleName).toString())
        if (GradleSettings.getInstance(project).getLinkedProjectSettings(externalRoot) == null) {
            ExternalSystemUtil.linkExternalProject(linked, ImportSpecBuilder(project, GradleConstants.SYSTEM_ID).use(ProgressExecutionMode.IN_BACKGROUND_ASYNC))
        } else {
            ExternalSystemUtil.refreshProject(externalRoot, ImportSpecBuilder(project, GradleConstants.SYSTEM_ID).use(ProgressExecutionMode.IN_BACKGROUND_ASYNC))
        }
    }

    private fun target(): Path = Path.of(base.path).resolve(base.name).toAbsolutePath().normalize()
}
