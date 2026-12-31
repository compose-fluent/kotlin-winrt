package io.github.composefluent.winrt.ide.resources

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Alignment
import io.github.composefluent.winrt.ide.ui.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.editor.event.DocumentEvent
import com.intellij.openapi.editor.event.DocumentListener
import com.intellij.openapi.fileEditor.*
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.UserDataHolderBase
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiManager
import com.intellij.psi.xml.XmlFile
import io.github.composefluent.winrt.ide.project.WinRTProjectService
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.components.service
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import io.github.composefluent.winrt.ide.templates.WinRTInstalledSdks
import org.jetbrains.jewel.bridge.compose
import org.jetbrains.jewel.ui.component.*
import java.beans.PropertyChangeListener
import java.beans.PropertyChangeSupport
import javax.swing.JComponent

class WinRTXmlFormEditorProvider : FileEditorProvider, com.intellij.openapi.project.DumbAware {
    override fun accept(project: Project, file: VirtualFile): Boolean = !file.isDirectory &&
        (isManifest(file.name) || file.extension.equals("resw", true))
    override fun createEditor(project: Project, file: VirtualFile): FileEditor = WinRTXmlFormEditor(project, file)
    override fun getEditorTypeId() = EDITOR_ID
    override fun getPolicy() = FileEditorPolicy.PLACE_BEFORE_DEFAULT_EDITOR
    companion object {
        const val EDITOR_ID = "kotlin-winrt-xml-form"
        fun isManifest(name: String) = name.equals("AppxManifest.xml", true) || name.endsWith(".appxmanifest", true)
        fun open(project: Project, path: String) {
            ApplicationManager.getApplication().invokeLater {
                if (!project.isDisposed) com.intellij.openapi.vfs.LocalFileSystem.getInstance()
                    .refreshAndFindFileByPath(path.replace('\\', '/'))?.let { file ->
                        FileEditorManager.getInstance(project).apply { openFile(file, true); setSelectedEditor(file, EDITOR_ID) }
                    }
            }
        }
    }
}

private class WinRTXmlFormEditor(private val project: Project, private val virtualFile: VirtualFile) : UserDataHolderBase(), FileEditor {
    private val changes = PropertyChangeSupport(this)
    private val document = requireNotNull(FileDocumentManager.getInstance().getDocument(virtualFile))
    private val state = MutableStateFlow(WinRTXmlSnapshot(emptyList(), emptyList()))
    private var disposed = false
    private val resw = virtualFile.extension.equals("resw", true)
    private val component = compose(focusOnClickInside = true) { Form() }

    init {
        document.addDocumentListener(object : DocumentListener {
            override fun documentChanged(event: DocumentEvent) {
                changes.firePropertyChange(FileEditor.getPropModified(), false, true)
                refresh()
            }
        }, this)
        refresh()
    }

    private fun refresh() = ApplicationManager.getApplication().invokeLater {
        if (!disposed && !project.isDisposed && virtualFile.isValid) {
            PsiDocumentManager.getInstance(project).commitDocument(document)
            state.value = ReadAction.compute<WinRTXmlSnapshot, RuntimeException> {
                (PsiManager.getInstance(project).findFile(virtualFile) as? XmlFile)?.let(WinRTXmlForms::snapshot)
                    ?: WinRTXmlSnapshot(emptyList(), listOf("Open this file with the XML file type."))
            }
        }
    }

    @Composable
    private fun Form() {
        val snapshot by state.collectAsState()
        var failure by remember { mutableStateOf<String?>(null) }
        fun command(action: () -> Unit) {
            ApplicationManager.getApplication().invokeLater {
                if (!project.isDisposed && virtualFile.isValid) { failure = null; runCatching(action).onFailure { failure = it.message }; refresh() }
            }
        }
        if (resw) {
            ReswTable(snapshot, failure,
                onEdit = { field, text -> command { WinRTXmlForms.set(project, virtualFile, field, text) } },
                onDelete = { field -> command { WinRTXmlForms.removeEntry(project, virtualFile, field) } },
                onAdd = { key, value, done -> command { WinRTXmlForms.addResw(project, virtualFile, key, value); done() } })
            return
        }
        val modules by project.service<WinRTProjectService>().modules.collectAsState()
        val module = modules.filter { virtualFile.path.startsWith(it.projectDirectory.replace('\\', '/') + "/") }.maxByOrNull { it.projectDirectory.length }
        val scope = rememberCoroutineScope()
        val installed by service<WinRTInstalledSdks>().state.collectAsState()
        var catalog by remember { mutableStateOf(AppxManifestCatalog.Empty) }
        var generating by remember { mutableStateOf(false) }
        var certificateInfo by remember { mutableStateOf("") }
        LaunchedEffect(installed.sdks, module?.windowsSdkVersion) {
            catalog = withContext(Dispatchers.IO) {
                val sdk = if (module?.windowsSdkVersion?.isNotBlank() == true) installed.sdks.firstOrNull { it.version == module.windowsSdkVersion } else installed.sdks.firstOrNull()
                runCatching { sdk?.let { AppxManifestCatalog.read(it.schemas) } ?: AppxManifestCatalog.Empty }.getOrDefault(AppxManifestCatalog.Empty)
            }
        }
        AppxManifestDesigner(
            snapshot = snapshot,
            errors = snapshot.errors + listOfNotNull(failure),
            windowsVersions = module?.packageLayouts?.distinctBy { it.variant }?.map { "${it.variant}: Windows ${it.minWindowsVersion} · tested ${it.maxVersionTested}" }.orEmpty(),
            windowsVersionsFromGradle = module?.packageLayouts?.isNotEmpty() == true,
            onEdit = { field, text -> command { WinRTXmlForms.set(project, virtualFile, field, text) } },
            onRemove = { field -> command { WinRTXmlForms.removeEntry(project, virtualFile, field) } },
            onCapability = { text, restricted, device -> command { WinRTXmlForms.addCapability(project, virtualFile, text, restricted, device) } },
            onExtension = { application, text, extension -> command { WinRTXmlForms.addExtension(project, virtualFile, application, text, extension) } },
            onContentUri = { application, match, type -> command { WinRTXmlForms.addContentUriRule(project, virtualFile, application, match, type) } },
            onGradle = { module?.let { project.service<WinRTProjectService>().openFile("${it.projectDirectory}/build.gradle.kts") } },
            onBrowse = { field -> AppxManifestAssets.choose(project, virtualFile) { asset ->
                command { val relative = AppxManifestAssets.import(project, virtualFile, asset); WinRTXmlForms.set(project, virtualFile, field, relative) }
            } },
            assetPath = { text -> AppxManifestAssets.resolve(virtualFile.toNioPath().parent, text) },
            catalog = catalog,
            onCatalogCapability = { capability -> command { WinRTXmlForms.addCapability(project, virtualFile, capability) } },
            onDeclaration = { application, declaration -> command { WinRTXmlForms.addDeclaration(project, virtualFile, application, declaration) } },
            onAddNode = { node, child -> command { WinRTXmlForms.addNode(project, virtualFile, node, child.namespace, child.name) } },
            onRemoveNode = { node -> command { WinRTXmlForms.removeNode(project, virtualFile, node) } },
            onSelection = { application, rotation, selection, checked -> command { WinRTXmlForms.setSelection(project, virtualFile, application, rotation, selection, checked) } },
            onCertificate = { field -> WindowsPackageIdentity.chooseCertificate(project, virtualFile,
                { subject -> command { WinRTXmlForms.set(project, virtualFile, field, subject) } }, { failure = it }) },
            onGenerateAssets = { request -> if (!generating) {
                generating = true
                val originalManifest = document.immutableCharSequence.toString()
                val fields = AppxManifestAssetKind.entries.mapNotNull { kind -> kind.field(snapshot, request.application)?.let { kind to it } }.toMap()
                scope.launch {
                    val result = withContext(Dispatchers.IO) { runCatching {
                        if (request.useWinApp) AppxManifestAssets.renderWinApp(project,
                            requireNotNull(module) { "Import the Gradle module to use WinApp CLI." }, originalManifest, request) to emptyMap()
                        else AppxManifestAssets.generate(virtualFile.toNioPath().parent, request, fields)
                    } }
                    generating = false
                    result.fold({ (files, edits) -> command {
                        com.intellij.openapi.command.WriteCommandAction.runWriteCommandAction(project, "Generate manifest assets", null, Runnable {
                            PsiDocumentManager.getInstance(project).commitDocument(document)
                            val xml = PsiManager.getInstance(project).findFile(virtualFile) as? XmlFile ?: error("No editable manifest.")
                            val current = WinRTXmlForms.snapshot(xml).fields.associateBy { it.id }
                            require(!request.useWinApp || document.immutableCharSequence.toString() == originalManifest) { "The manifest changed while generating. Try again." }
                            require(edits.keys.all { current[it.id]?.value == it.value }) { "The asset paths changed while generating. Try again." }
                            AppxManifestAssets.write(project, virtualFile, files, request.overwrite)
                            edits.forEach { (field, text) -> WinRTXmlForms.set(project, virtualFile, field, text) }
                        })
                    } }, { failure = it.message })
                }
            } },
            onBrowseAssetVariant = { field, scale -> AppxManifestAssets.choose(project, virtualFile) { asset -> command {
                val base = AppxManifestAssets.importVariant(project, virtualFile, asset, field, scale)
                if (base != field.value) WinRTXmlForms.set(project, virtualFile, field, base)
            } } },
            onRemoveAssetVariant = { field, scale -> command { AppxManifestAssets.removeVariant(project, virtualFile, field, scale) } },
            onChooseAssetSource = { chosen -> AppxManifestAssets.choose(project, virtualFile, artwork = true) { chosen(it.path) } },
            generatingAssets = generating,
            onWinAppAlias = module?.let { selected -> { appId, alias ->
                val original = document.text
                scope.launch {
                    generating = true
                    try {
                        val updated = WinAppManifestActions.addAlias(project, selected, original, appId, alias)
                        command {
                            WriteCommandAction.runWriteCommandAction(project, "Add execution alias", null, Runnable {
                                check(document.text == original) { "The manifest changed while adding the alias. Try again." }
                                document.setText(updated)
                            })
                        }
                    } catch (error: CancellationException) { throw error }
                    catch (error: Exception) { failure = error.message }
                    finally { generating = false }
                }
            } },
            onDevelopmentCertificate = module?.let { selected -> { create ->
                val publisher = snapshot.fields.firstOrNull { it.path.last().name == "Identity" && it.attribute == "Publisher" }?.value.orEmpty()
                val original = document.text
                scope.launch {
                    generating = true
                    try {
                        certificateInfo = WinAppManifestActions.certificate(project, selected, original, publisher, create)
                        failure = null
                    } catch (error: CancellationException) { throw error }
                    catch (error: Exception) { failure = error.message }
                    finally { generating = false }
                }
            } },
            certificateInfo = certificateInfo,
        )
    }

    override fun getComponent(): JComponent = component
    override fun getPreferredFocusedComponent(): JComponent = component
    override fun getName() = if (resw) "Resources" else "Manifest Designer"
    override fun getFile() = virtualFile
    override fun setState(state: FileEditorState) = Unit
    override fun isModified() = FileDocumentManager.getInstance().isFileModified(virtualFile)
    override fun isValid() = !disposed && virtualFile.isValid
    override fun addPropertyChangeListener(listener: PropertyChangeListener) = changes.addPropertyChangeListener(listener)
    override fun removePropertyChangeListener(listener: PropertyChangeListener) = changes.removePropertyChangeListener(listener)
    override fun dispose() { disposed = true }
}

internal data class ReswEntry(val key: WinRTXmlField, val fields: List<WinRTXmlField>) {
    fun matches(query: String) = key.value.contains(query, true) || fields.any { it.value.contains(query, true) }
}

internal fun reswEntries(snapshot: WinRTXmlSnapshot): List<ReswEntry> {
    val children = snapshot.fields.filter { it.attribute == null }.groupBy { it.path.dropLast(1) }
    return snapshot.fields.filter { it.attribute == "name" && it.path.last().name == "data" }
        .map { ReswEntry(it, children[it.path].orEmpty()) }
}

@Composable
private fun ReswTable(snapshot: WinRTXmlSnapshot, failure: String?, onEdit: (WinRTXmlField, String) -> Unit,
    onDelete: (WinRTXmlField) -> Unit, onAdd: (String, String, () -> Unit) -> Unit) {
    val entries = remember(snapshot) { reswEntries(snapshot) }
    val query = remember { TextFieldState() }
    var adding by remember { mutableStateOf(false) }
    val name = remember { TextFieldState() }
    val value = remember { TextFieldState() }
    // Keep pending edits when a row scrolls out of composition or is filtered out.
    val buffers = remember { mutableMapOf<Pair<String, WinRTXmlField>, TextFieldState>() }
    LaunchedEffect(entries) {
        buffers.keys.retainAll(entries.flatMap { entry -> (entry.fields + entry.key).map { entry.key.value to it } }.toSet())
    }
    Column(Modifier.fillMaxSize()) {
        WinRTPanelHeader(".resw String Resources", "fileTypes/properties", status = { WinRTStatusBadge("${entries.size} entries") }) {
            WinRTAction(if (adding) "Cancel" else "Add Entry", if (adding) "icons/preview/close" else "general/add") { adding = !adding }
        }
        Column(Modifier.fillMaxSize().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            TextField(query, placeholder = { Text("Search keys, values or comments") }, modifier = Modifier.fillMaxWidth())
            val errors = snapshot.errors + listOfNotNull(failure)
            if (errors.isNotEmpty()) Column(Modifier.heightIn(max = 110.dp).verticalScroll(rememberScrollState())) {
                WinRTStatusBanner(errors.joinToString("\n"), WinRTStatusKind.Error)
            }
            val list = rememberLazyListState()
            LaunchedEffect(adding, query.text) { list.scrollToItem(0) }
            Box(Modifier.weight(1f)) {
                LazyColumn(Modifier.fillMaxSize().padding(end = 12.dp), state = list, verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    if (adding) item {
                        WinRTCard {
                            Text("Add Resource Entry", style = WinRTUiTokens.sectionTitleStyle)
                            TextField(name, placeholder = { Text("Key") }, modifier = Modifier.fillMaxWidth().semantics { contentDescription = "Resource key" })
                            TextField(value, placeholder = { Text("Value") }, modifier = Modifier.fillMaxWidth().semantics { contentDescription = "Resource value" })
                            WinRTAction("Add Key", "general/add", name.text.isNotBlank(), primary = true) {
                                onAdd(name.text.toString(), value.text.toString()) {
                                    name.edit { replace(0, length, "") }
                                    value.edit { replace(0, length, "") }
                                    adding = false
                                }
                            }
                        }
                    }
                    item {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text("Key", Modifier.weight(.38f), style = WinRTUiTokens.sectionTitleStyle)
                            Text("Value", Modifier.weight(.62f), style = WinRTUiTokens.sectionTitleStyle)
                            Spacer(Modifier.width(28.dp))
                        }
                    }
                    val visible = entries.filter { it.matches(query.text.toString()) }
                    if (visible.isEmpty()) item { WinRTEmptyState("No matching entries", "Add a key or change the search.", "fileTypes/properties") }
                    items(visible, key = { it.key.id }) { entry ->
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            ReswCell(entry.key, buffers.getOrPut(entry.key.value to entry.key) { TextFieldState(entry.key.value) },
                                Modifier.weight(.38f), onEdit)
                            Column(Modifier.weight(.62f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                entry.fields.forEach { field ->
                                    if (field.path.last().name == "comment") Text("Translator comment", color = WinRTUiTokens.secondaryTextColor)
                                    ReswCell(field, buffers.getOrPut(entry.key.value to field) { TextFieldState(field.value) },
                                        Modifier.fillMaxWidth(), onEdit)
                                }
                            }
                            WinRTIconButton("Delete ${entry.key.value}", "general/remove") { onDelete(entry.key) }
                        }
                    }
                }
                androidx.compose.foundation.VerticalScrollbar(rememberScrollbarAdapter(list), Modifier.align(Alignment.CenterEnd).fillMaxHeight())
            }
        }
    }
}

@Composable
private fun ReswCell(field: WinRTXmlField, buffer: TextFieldState, modifier: Modifier, onEdit: (WinRTXmlField, String) -> Unit) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        TextField(buffer, modifier = Modifier.weight(1f).semantics { contentDescription = field.label })
        val text = buffer.text.toString()
        if (text != field.value) WinRTIconButton("Save ${field.label}", "general/greenCheckmark",
            field.attribute == null || text.isNotBlank()) { onEdit(field, text) }
    }
}
