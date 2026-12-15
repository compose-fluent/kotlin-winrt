package io.github.composefluent.windows.toolkit.gradle

import org.gradle.api.GradleException
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile
import kotlin.io.path.name
import kotlin.io.path.relativeTo
import kotlin.streams.asSequence

internal data class StagedProjectPriInputs(val root: Path, val items: Set<ApplicationPackageItem>)

internal class ProjectPriInputStager(
    private val projectPriRoot: Path,
    projectPriInitialPath: String,
    defaultProjectResourceRoot: Path?,
    private val targetPaths: Map<String, String>,
    private val excludedFromBuildPaths: Set<String>,
) {
    private val initialPath = projectPriInitialPath.toSafeRelativePath("projectPriInitialPath")
    private val projectResourceRoot = defaultProjectResourceRoot?.toAbsolutePath()?.normalize()
    private val normalizedTargetPaths = targetPaths.entries.associate { (source, target) ->
        Path.of(source).toNormalizedInputPathKey() to target
    }
    private val normalizedExcludedFromBuildPaths = excludedFromBuildPaths
        .map { Path.of(it).toNormalizedInputPathKey() }
        .toSet()

    fun stage(
        componentPriFiles: Collection<Path>,
        componentPriBaseRoot: Path,
        appxResourceFiles: Collection<AppxResourceInput>,
        explicitResourceFiles: Collection<Path>,
        explicitLayoutFiles: Collection<Path>,
        explicitContentFiles: Collection<Path>,
        explicitEmbedFiles: Collection<Path>,
        defaultResourceFiles: Collection<Path>,
        defaultLayoutFiles: Collection<Path>,
        defaultContentFiles: Collection<Path>,
        includeDefaultProjectResources: Boolean,
    ): StagedProjectPriInputs {
        val inputs = SelectedInputs()
        stageComponentPris(componentPriFiles, componentPriBaseRoot, inputs)
        stageAppxResources(appxResourceFiles, inputs)
        stageExplicitResources(explicitResourceFiles, inputs)
        stageExplicitLayoutResources(explicitLayoutFiles, inputs)
        stageExplicitContentResources(explicitContentFiles, inputs)
        stageExplicitEmbedFiles(explicitEmbedFiles, inputs)
        if (includeDefaultProjectResources) {
            stageDefaultResources(defaultResourceFiles, inputs)
            stageDefaultLayoutResources(defaultLayoutFiles, inputs)
            stageDefaultContentResources(defaultContentFiles, inputs)
        }
        return inputs.stage(projectPriRoot)
    }

    private fun stageAppxResources(
        sources: Collection<AppxResourceInput>,
        inputs: SelectedInputs,
    ) {
        sources.asSequence()
            .filterNot { input ->
                input.relativePath.parent == null && input.relativePath.name.equals("AppxManifest.xml", ignoreCase = true)
            }
            .filter { input -> input.source.isRegularFile() }
            .filter { input -> input.source.name.endsWith(".resw", ignoreCase = true) }
            .sortedBy { it.relativePathString.lowercase() }
            .forEach { input ->
                inputs.add(
                    ApplicationPackageItemKind.PriResource,
                    input.source,
                    projectPriRoot.resolve(input.relativePath),
                    APPX_RESOURCE_PRIORITY,
                )
            }
        val layoutInputs = sources.asSequence()
            .filterNot { input ->
                input.relativePath.parent == null && input.relativePath.name.equals("AppxManifest.xml", ignoreCase = true)
            }
            .filter { input -> input.source.isRegularFile() && isProjectPriLayoutFile(input.source) }
            .sortedBy { it.relativePathString.lowercase() }
            .map { input ->
                ProjectPriLayoutInput(
                    input.source,
                    projectPriRoot.resolve(input.relativePath),
                )
            }
            .toList()
        stageFilteredLayoutInputs(layoutInputs, inputs, APPX_RESOURCE_PRIORITY)
        sources.asSequence()
            .filterNot { input ->
                input.relativePath.parent == null && input.relativePath.name.equals("AppxManifest.xml", ignoreCase = true)
            }
            .filter { input -> input.source.isRegularFile() && isProjectPriContentFile(input.source) }
            .sortedBy { it.relativePathString.lowercase() }
            .forEach { input ->
                inputs.add(
                    ApplicationPackageItemKind.Content,
                    input.source,
                    projectPriRoot.resolve(input.relativePath),
                    APPX_RESOURCE_PRIORITY,
                )
            }
    }

    private fun stageComponentPris(
        sources: Collection<Path>,
        baseRoot: Path,
        inputs: SelectedInputs,
    ) {
        val normalizedBaseRoot = baseRoot.toAbsolutePath().normalize()
        sources.asSequence()
            .filter { it.isRegularFile() }
            .sorted()
            .forEach { source ->
                val normalizedSource = source.toAbsolutePath().normalize()
                val relativeTarget = if (normalizedSource.startsWith(normalizedBaseRoot)) normalizedSource.relativeTo(normalizedBaseRoot) else source.fileName
                inputs.add(
                    ApplicationPackageItemKind.ComponentPri,
                    source,
                    projectPriRoot.resolve(relativeTarget),
                    COMPONENT_PRI_PRIORITY,
                )
            }
    }

    private fun stageExplicitResources(
        sources: Collection<Path>,
        inputs: SelectedInputs,
    ) {
        stageExplicitFileTree(sources, ApplicationPackageItemKind.PriResource, projectPriRoot, inputs)
    }

    private fun stageExplicitLayoutResources(
        sources: Collection<Path>,
        inputs: SelectedInputs,
    ) {
        val layouts = explicitFileTree(sources, ::isProjectPriLayoutFile)
            .map { ProjectPriLayoutInput(it.source, projectPriRoot.resolve(initialPath).resolve(it.relativeTarget)) }
            .toList()
        stageFilteredLayoutInputs(layouts, inputs, EXPLICIT_RESOURCE_PRIORITY)
    }

    private fun stageExplicitContentResources(
        sources: Collection<Path>,
        inputs: SelectedInputs,
    ) {
        stageExplicitFileTree(sources, ApplicationPackageItemKind.Content, projectPriRoot, inputs)
    }

    private fun stageExplicitEmbedFiles(
        sources: Collection<Path>,
        inputs: SelectedInputs,
    ) {
        stageExplicitFileTree(sources, ApplicationPackageItemKind.Embed, projectPriRoot.resolve("embed"), inputs)
    }

    private fun stageDefaultResources(
        sources: Collection<Path>,
        inputs: SelectedInputs,
    ) {
        val root = projectResourceRoot ?: return
        sources.asSequence()
            .filter { it.isRegularFile() && it.name.endsWith(".resw", ignoreCase = true) }
            .filterNot { it.isExcludedFromBuild() }
            .sortedBy { it.toAbsolutePath().normalize().toString().lowercase() }
            .forEach { source ->
                val normalizedSource = source.toAbsolutePath().normalize()
                if (normalizedSource.startsWith(root)) {
                    inputs.add(
                        ApplicationPackageItemKind.PriResource,
                        source,
                        projectPriRoot.resolve(initialPath).resolve(normalizedSource.relativeTo(root)),
                        DEFAULT_RESOURCE_PRIORITY,
                    )
                }
            }
    }

    private fun stageDefaultLayoutResources(
        sources: Collection<Path>,
        inputs: SelectedInputs,
    ) {
        val root = projectResourceRoot ?: return
        val layouts = sources.asSequence()
            .filter { it.isRegularFile() && isProjectPriLayoutFile(it) }
            .filterNot { it.isExcludedFromBuild() }
            .sortedBy { it.toAbsolutePath().normalize().toString().lowercase() }
            .mapNotNull { source ->
                val normalizedSource = source.toAbsolutePath().normalize()
                if (normalizedSource.startsWith(root)) ProjectPriLayoutInput(source, projectPriRoot.resolve(initialPath).resolve(normalizedSource.relativeTo(root))) else null
            }
            .toList()
        stageFilteredLayoutInputs(layouts, inputs, DEFAULT_RESOURCE_PRIORITY)
    }

    private fun stageDefaultContentResources(
        sources: Collection<Path>,
        inputs: SelectedInputs,
    ) {
        val root = projectResourceRoot ?: return
        sources.asSequence()
            .filter { it.isRegularFile() && isProjectPriContentFile(it) }
            .filterNot { it.isExcludedFromBuild() }
            .sortedBy { it.toAbsolutePath().normalize().toString().lowercase() }
            .forEach { source ->
                val normalizedSource = source.toAbsolutePath().normalize()
                if (normalizedSource.startsWith(root)) {
                    inputs.add(
                        ApplicationPackageItemKind.Content,
                        source,
                        projectPriRoot.resolve(initialPath).resolve(normalizedSource.relativeTo(root)),
                        DEFAULT_RESOURCE_PRIORITY,
                    )
                }
            }
    }

    private fun stageExplicitFileTree(
        sources: Collection<Path>,
        kind: ApplicationPackageItemKind,
        targetRoot: Path,
        inputs: SelectedInputs,
    ) {
        explicitFileTree(sources) { true }
            .forEach { input ->
                inputs.add(
                    kind,
                    input.source,
                    targetRoot.resolve(initialPath).resolve(input.relativeTarget),
                    EXPLICIT_RESOURCE_PRIORITY,
                )
            }
    }

    private fun explicitFileTree(
        sources: Collection<Path>,
        includeFile: (Path) -> Boolean = { true },
    ): Sequence<ProjectPriFileInput> =
        sources.asSequence()
            .sortedBy { it.toAbsolutePath().normalize().toString().lowercase() }
            .flatMap { source ->
                if (source.isExcludedFromBuild()) {
                    emptySequence()
                } else if (!Files.exists(source)) {
                    throw GradleException("Declared project PRI input does not exist: ${source.toAbsolutePath().normalize()}")
                } else if (source.isDirectory()) {
                    val explicitRootTarget = source.explicitTargetPath()
                    Files.walk(source).use { stream ->
                        stream.asSequence()
                            .filter { it.isRegularFile() && includeFile(it) }
                            .filterNot { it.isExcludedFromBuild() }
                            .sorted()
                            .map { child -> ProjectPriFileInput(child, child.toProjectPriRelativePath(source, explicitRootTarget)) }
                            .toList()
                            .asSequence()
                    }
                } else if (source.isRegularFile() && includeFile(source)) {
                    sequenceOf(ProjectPriFileInput(source, source.toSingleFileRelativeTarget()))
                } else {
                    emptySequence()
                }
            }

    private fun stageFilteredLayoutInputs(
        layouts: List<ProjectPriLayoutInput>,
        inputs: SelectedInputs,
        priority: Int,
    ) {
        val xbfTargets = layouts.asSequence()
            .filter { it.source.name.endsWith(".xbf", ignoreCase = true) }
            .map { it.target.toNormalizedPackagePathKey() }
            .toSet()
        val embedRoot = projectPriRoot.resolve("embed")
        layouts.forEach { input ->
            if (input.source.name.endsWith(".xaml", ignoreCase = true) && input.target.toXbfTargetKey() in xbfTargets) {
                inputs.add(ApplicationPackageItemKind.ExcludedLayout, input.source, input.target, priority)
                return@forEach
            }
            if (input.source.name.endsWith(".xbf", ignoreCase = true)) {
                val embedTarget = embedRoot.resolve(input.target.relativeTo(embedRoot.parent))
                inputs.add(ApplicationPackageItemKind.Embed, input.source, embedTarget, priority)
                return@forEach
            }
            inputs.add(ApplicationPackageItemKind.Layout, input.source, input.target, priority)
        }
    }

    private class SelectedInputs {
        private data class Entry(val item: ApplicationPackageItem, val priority: Int)
        private val entries = linkedMapOf<String, Entry>()

        fun add(kind: ApplicationPackageItemKind, source: Path, target: Path, priority: Int) {
            val item = applicationPackageItem(kind, source, target)
            val existing = entries[item.targetKey]
            if (existing != null) {
                if (priority < existing.priority) return
                if (priority == existing.priority) {
                    if (kind == ApplicationPackageItemKind.ExcludedLayout) return
                    if (existing.item.source != item.source) {
                        throw GradleException(
                            "Conflicting project PRI inputs target the same package path " +
                                "${item.target}: ${existing.item.source} and ${item.source}.",
                        )
                    }
                }
                entries.remove(item.targetKey)
            }
            entries[item.targetKey] = Entry(item, priority)
        }

        fun stage(root: Path): StagedProjectPriInputs {
            val stagingRoot = makePriRoot(root)
            val items = entries.values.mapTo(linkedSetOf()) { (item) ->
                val staged = if (root == stagingRoot) item else {
                    applicationPackageItem(item.kind, item.source, stagingRoot.resolve(item.target.relativeTo(root)))
                }
                if (staged.kind != ApplicationPackageItemKind.ExcludedLayout) {
                    GradleFileOperations.copyFile(staged.source, staged.target)
                }
                staged
            }
            return StagedProjectPriInputs(stagingRoot, items)
        }

        private fun makePriRoot(root: Path): Path {
            // MakePri in SDKs 26100 and 28000 fails with PRI252 at exactly MAX_PATH.
            // It handles longer inputs. Check the entire set before copying, since
            // shifting one XBF away from the boundary can put a sibling on it.
            val lengths = entries.values.asSequence()
                .map { it.item }
                .filter { it.kind != ApplicationPackageItemKind.ExcludedLayout && !it.kind.isPackagePayload }
                .map { it.target.toString().length }
                .toSet()
            var candidate = root
            while (MAX_PATH - (candidate.toString().length - root.toString().length) in lengths) {
                candidate = candidate.resolve("inputs")
            }
            return candidate
        }
    }

    private fun Path.explicitTargetPath(): Path? {
        val configured = normalizedTargetPaths[toNormalizedInputPathKey()] ?: return null
        return configured.toSafeRelativePath("projectPriTargetPaths")
    }

    private fun Path.isExcludedFromBuild(): Boolean =
        toNormalizedInputPathKey() in normalizedExcludedFromBuildPaths

    private fun Path.toSingleFileRelativeTarget(): Path {
        val normalizedSource = toAbsolutePath().normalize()
        val explicitTarget = explicitTargetPath()
        return explicitTarget ?: if (projectResourceRoot != null && normalizedSource.startsWith(projectResourceRoot)) {
            normalizedSource.relativeTo(projectResourceRoot)
        } else {
            Path.of(name)
        }
    }

    private fun Path.toProjectPriRelativePath(fallbackRoot: Path, explicitRootTarget: Path?): Path {
        val normalizedSource = toAbsolutePath().normalize()
        if (explicitRootTarget != null) return explicitRootTarget.resolve(relativeTo(fallbackRoot))
        return if (projectResourceRoot != null && normalizedSource.startsWith(projectResourceRoot)) normalizedSource.relativeTo(projectResourceRoot) else relativeTo(fallbackRoot)
    }

    private fun Path.toXbfTargetKey(): String {
        val xbfFileName = fileName.toString().replaceAfterLast('.', "xbf")
        return parent.resolve(xbfFileName).toNormalizedPackagePathKey()
    }

    private data class ProjectPriFileInput(val source: Path, val relativeTarget: Path)

    private data class ProjectPriLayoutInput(val source: Path, val target: Path)
}

private const val MAX_PATH = 260
private const val DEFAULT_RESOURCE_PRIORITY = 10
private const val APPX_RESOURCE_PRIORITY = 20
private const val EXPLICIT_RESOURCE_PRIORITY = 30
private const val COMPONENT_PRI_PRIORITY = 100

private fun isProjectPriLayoutFile(path: Path): Boolean =
    path.name.endsWith(".xaml", ignoreCase = true) || path.name.endsWith(".xbf", ignoreCase = true)

private fun isProjectPriContentFile(path: Path): Boolean {
    val fileName = path.name
    return listOf(".png", ".bmp", ".jpg", ".dds", ".tif", ".tga", ".gif")
        .any { extension -> fileName.endsWith(extension, ignoreCase = true) }
}
