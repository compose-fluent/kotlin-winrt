package io.github.composefluent.winrt.ide.templates

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.intellij.icons.AllIcons
import com.intellij.ide.util.PropertiesComponent
import com.intellij.ide.util.projectWizard.WizardContext
import com.intellij.ide.wizard.AbstractNewProjectWizardStep
import com.intellij.ide.wizard.GeneratorNewProjectWizard
import com.intellij.ide.wizard.NewProjectWizardBaseStep
import com.intellij.ide.wizard.NewProjectWizardChainStep
import com.intellij.ide.wizard.NewProjectWizardStep
import com.intellij.ide.wizard.RootNewProjectWizardStep
import com.intellij.execution.RunManager
import com.intellij.openapi.components.service
import com.intellij.openapi.externalSystem.model.execution.ExternalSystemTaskExecutionSettings
import com.intellij.openapi.externalSystem.importing.ImportSpecBuilder
import com.intellij.openapi.externalSystem.service.execution.ProgressExecutionMode
import com.intellij.openapi.externalSystem.util.ExternalSystemUtil
import com.intellij.openapi.fileChooser.FileChooser
import com.intellij.openapi.fileChooser.FileChooserDescriptorFactory
import com.intellij.openapi.project.Project
import com.intellij.openapi.projectRoots.JavaSdk
import com.intellij.openapi.projectRoots.ProjectJdkTable
import com.intellij.openapi.roots.ProjectRootManager
import com.intellij.openapi.ui.ValidationInfo
import com.intellij.ui.dsl.builder.Align
import com.intellij.ui.dsl.builder.Panel
import io.github.composefluent.winrt.ide.project.WinRTProjectService
import io.github.composefluent.winrt.ide.run.WinRTApplicationConfigurationType
import io.github.composefluent.winrt.ide.ui.WinRTChoice
import io.github.composefluent.winrt.ide.ui.WinRTDetails
import io.github.composefluent.winrt.ide.nuget.WinRTNuGetBrowser
import io.github.composefluent.winrt.ide.nuget.WinRTNuGetSources
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.jewel.bridge.compose
import org.jetbrains.jewel.ui.component.CheckboxRow
import org.jetbrains.jewel.ui.component.DefaultButton
import org.jetbrains.jewel.ui.component.RadioButtonRow
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.component.TextField
import org.jetbrains.plugins.gradle.settings.DistributionType
import org.jetbrains.plugins.gradle.settings.GradleProjectSettings
import org.jetbrains.plugins.gradle.settings.GradleSettings
import org.jetbrains.plugins.gradle.util.GradleConstants
import java.nio.file.Path
import javax.swing.Icon

class WinRTProjectWizard : GeneratorNewProjectWizard {
    override val id = "kotlin.winrt"
    override val name = "Kotlin WinRT"
    override val icon: Icon = AllIcons.Nodes.Module
    override fun createStep(context: WizardContext): NewProjectWizardStep =
        NewProjectWizardChainStep(RootNewProjectWizardStep(context))
            .nextStep(::NewProjectWizardBaseStep)
            .nextStep { WinRTWizardStep(it) }
}

internal class WinRTWizardStep(private val base: NewProjectWizardBaseStep,
    initialKind: WinRTTemplateKind = WinRTTemplateKind.WinUIApplication) : AbstractNewProjectWizardStep(base) {
    private val checkout = TextFieldState(PropertiesComponent.getInstance().getValue("kotlin.winrt.toolchain.checkout", ""))
    private val packageName = TextFieldState("io.github.composefluent.winrt.app")
    private val installedSdks = service<WinRTInstalledSdks>()
    private val sdk = TextFieldState()
    private val jdk = TextFieldState(PropertiesComponent.getInstance().getValue("kotlin.winrt.jdk",
        System.getenv("JAVA_HOME") ?: System.getProperty("java.home")))
    private val manifestCli = TextFieldState()
    private val appSdk = TextFieldState("2.5.1")
    private var appSdkVersions by mutableStateOf(listOf("2.5.1"))
    private var appSdkLoading by mutableStateOf(false)
    private var appSdkError by mutableStateOf<String?>(null)
    private var sdkRefresh by mutableStateOf(0)
    private var appSdkPrerelease by mutableStateOf(false)
    private val dependencies = TextFieldState()
    private val projections = TextFieldState(":winrt-projections")
    private val buildRoot = TextFieldState(context.project?.let { GradleSettings.getInstance(it).linkedProjectsSettings.firstOrNull()?.externalProjectPath }.orEmpty())
    private var kind by mutableStateOf(initialKind)
    private var jvm by mutableStateOf(true)
    private var mingwX64 by mutableStateOf(true)
    private var packaged by mutableStateOf(true)
    private var kar by mutableStateOf(false)
    private var cliProject by mutableStateOf(false)
    private var prepare by mutableStateOf(true)
    private var useSourceToolchain by mutableStateOf(false)
    private var includeWinUI by mutableStateOf(true)
    private var validate: () -> Unit = {}
    var validationChanged: () -> Unit = {}
    fun validationMessage(): String? = error()
    fun targetDirectory(): Path = target()

    private fun options() = WinRTTemplateOptions(base.name, packageName.text.toString().trim(), kind,
        sdk.text.toString().trim(), appSdk.text.toString().trim(), packaged,
        dependencies.text.toString().split(',').map(String::trim).filter(String::isNotEmpty),
        projectionModule = projections.text.toString().trim(), includeWinUI = includeWinUI, jvm = jvm, mingwX64 = mingwX64, kar = kar && mingwX64 && !kind.application)

    private fun manifestExecutable(): Path? = manifestCli.text.toString().trim()
        .takeIf { kind.application && it.isNotEmpty() }?.let { Path.of(it).toAbsolutePath() }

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
            else require(WinRTBundledToolchain.available()) { "The bundled Kotlin WinRT toolchain is missing. Reinstall the IDE plugin." }
        }
        else {
            val root = Path.of(buildRoot.text.toString().trim()).toAbsolutePath().normalize()
            require(java.nio.file.Files.isRegularFile(root.resolve("settings.gradle.kts"))) { "Select the existing Gradle build root." }
            require(target().parent == root) { "Set Location to the selected Gradle build root." }
        }
    }.exceptionOrNull()?.message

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
                    appSdkVersions = (available + appSdk.text.toString()).distinct()
                } catch (error: kotlinx.coroutines.CancellationException) { throw error }
                catch (error: Exception) { appSdkError = "Cannot refresh Windows App SDK versions: ${error.message}. The template default remains available." }
                finally { appSdkLoading = false }
            }
            LaunchedEffect(Unit) {
                snapshotFlow { listOf(checkout.text, packageName.text, jdk.text, sdk.text, appSdk.text, dependencies.text, buildRoot.text, projections.text, kind, packaged, includeWinUI, useSourceToolchain, jvm, mingwX64, cliProject, kar) }
                    .collect { validate(); validationChanged() }
            }
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Template")
                WinRTTemplateKind.entries.forEach { template ->
                    RadioButtonRow(template.title, selected = !cliProject && kind == template, onClick = { cliProject = false; kind = template })
                }
                if (context.isCreatingNewProject) RadioButtonRow("Kotlin Toolchain 0.15.0 (experimental)",
                    selected = cliProject, onClick = { cliProject = true })
                if (cliProject) {
                    Text("Kotlin 2.5.0 preview for JVM and mingwX64. Requires JDK 25, local KAR publications and Windows.winmd. See the generated README.")
                    return@Column
                }
                if (!kind.application && mingwX64) CheckboxRow("Publish Kotlin Archive (KAR)", kar, { kar = it })
                Text("Targets")
                Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    CheckboxRow("JVM", checked = jvm, onCheckedChange = { jvm = it })
                    CheckboxRow("mingwX64", checked = mingwX64, onCheckedChange = { mingwX64 = it })
                }
                Text("Kotlin package")
                TextField(packageName, modifier = Modifier.fillMaxWidth().semantics { contentDescription = "Kotlin package" })
                Text("JDK 25 installation")
                TextField(jdk, modifier = Modifier.fillMaxWidth().semantics { contentDescription = "JDK 25 installation" })
                WinRTChoice("Windows SDK version", installed.sdks.map { it.version to "${it.version} · installed" }, sdk.text.toString()) {
                    sdk.edit { replace(0, length, it) }
                }
                Text("The selected Windows SDK must be installed on this machine, including headers, libraries, WinRT metadata and packaging tools.")
                if (installed.loading) Text("Detecting installed Windows SDKs…")
                else if (installed.sdks.isEmpty()) Text("No complete Windows SDK was found. Install a Windows SDK and refresh this list.")
                DefaultButton(onClick = { installedSdks.refresh() }) { Text("Refresh installed SDKs") }
                if (kind == WinRTTemplateKind.ProjectionLibrary) {
                    CheckboxRow("Include WinUI projections", checked = includeWinUI, onCheckedChange = { includeWinUI = it })
                }
                if (kind.xaml || (kind == WinRTTemplateKind.ProjectionLibrary && includeWinUI)) {
                    WinRTChoice("Windows App SDK version", appSdkVersions.map { it to it }, appSdk.text.toString()) {
                        appSdk.edit { replace(0, length, it) }
                    }
                    Text("Windows App SDK is restored from NuGet. The Windows SDK selected above must be installed locally.")
                    CheckboxRow("Include prerelease SDK versions", appSdkPrerelease, { appSdkPrerelease = it })
                    DefaultButton(enabled = !appSdkLoading, onClick = { sdkRefresh++ }) { Text("Refresh Windows App SDK versions") }
                    if (appSdkLoading) Text("Loading Windows App SDK versions…")
                    appSdkError?.let { Text(it) }
                }
                if (context.isCreatingNewProject) {
                    WinRTDetails("Advanced") {
                    CheckboxRow("Use a local toolchain checkout (advanced)", useSourceToolchain, { useSourceToolchain = it })
                    if (useSourceToolchain) {
                    Text("Kotlin WinRT toolchain checkout")
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextField(checkout, modifier = Modifier.weight(1f).semantics { contentDescription = "Kotlin WinRT toolchain checkout" })
                        DefaultButton(onClick = {
                            FileChooser.chooseFile(FileChooserDescriptorFactory.createSingleFolderDescriptor(), context.project, null)?.let { folder ->
                                checkout.edit { replace(0, length, folder.path) }
                            }
                        }) { Text("Browse…") }
                    }
                    }
                    }
                } else {
                    Text("Existing Gradle build root")
                    TextField(buildRoot, modifier = Modifier.fillMaxWidth().semantics { contentDescription = "Existing Gradle build root" })
                }
                if (!context.isCreatingNewProject) {
                    if (kind != WinRTTemplateKind.ProjectionLibrary && kind != WinRTTemplateKind.AuthoredComponent) {
                        Text("Shared SDK projection module")
                        TextField(projections, modifier = Modifier.fillMaxWidth().semantics { contentDescription = "Shared SDK projection module" })
                    }
                    Text("Module dependencies (comma-separated project paths)")
                    TextField(dependencies, modifier = Modifier.fillMaxWidth().semantics { contentDescription = "Module dependencies" })
                }
                if (kind.application) {
                    CheckboxRow("MSIX package identity", checked = packaged, onCheckedChange = { packaged = it })
                    Text("WinApp CLI executable for manifest generation (optional)")
                    TextField(manifestCli, modifier = Modifier.fillMaxWidth())
                    Text("Leave empty to use the bundled WinApp ${WinAppWizardManifest.version} manifest and project artwork.")
                }
                CheckboxRow("Prepare projections and XAML after Gradle sync", checked = prepare, onCheckedChange = { prepare = it })
            }
        }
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
