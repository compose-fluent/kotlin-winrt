package io.github.composefluent.windows.toolkit.gradle

import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.MapProperty
import org.gradle.api.provider.Property
import org.gradle.api.provider.SetProperty
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.Optional
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.isRegularFile
import kotlin.io.path.name
import kotlin.streams.asSequence

/** Managed inputs shared by runtime staging and final package staging. */
internal interface ProjectPriInputs {
    @get:Input
    val generateProjectPri: Property<Boolean>

    @get:Input
    val projectPriIndexName: Property<String>

    @get:Input
    val projectPriFallbackIndexName: Property<String>

    @get:Input
    val projectPriInitialPath: Property<String>

    @get:Input
    val projectPriDefaultLanguage: Property<String>

    @get:Input
    val projectPriDefaultQualifiers: ListProperty<String>

    @get:Input
    val enableDefaultProjectPriResources: Property<Boolean>

    @get:Input
    val makePriExecutable: Property<String>

    @get:Input
    val projectPriTargetPaths: MapProperty<String, String>

    @get:Input
    val projectPriExcludedFromBuildPaths: SetProperty<String>

    @get:InputFiles
    @get:Optional
    @get:PathSensitive(PathSensitivity.RELATIVE)
    val appxManifestFiles: ConfigurableFileCollection

    @get:InputFiles
    @get:Optional
    @get:PathSensitive(PathSensitivity.RELATIVE)
    val projectPriResourceFiles: ConfigurableFileCollection

    @get:InputFiles
    @get:Optional
    @get:PathSensitive(PathSensitivity.RELATIVE)
    val projectPriLayoutFiles: ConfigurableFileCollection

    @get:InputFiles
    @get:Optional
    @get:PathSensitive(PathSensitivity.RELATIVE)
    val projectPriContentFiles: ConfigurableFileCollection

    @get:InputFiles
    @get:Optional
    @get:PathSensitive(PathSensitivity.RELATIVE)
    val projectPriEmbedFiles: ConfigurableFileCollection

    @get:InputFiles
    @get:Optional
    @get:PathSensitive(PathSensitivity.RELATIVE)
    val defaultProjectPriResourceFiles: ConfigurableFileCollection

    @get:InputFiles
    @get:Optional
    @get:PathSensitive(PathSensitivity.RELATIVE)
    val defaultProjectPriLayoutFiles: ConfigurableFileCollection

    @get:InputFiles
    @get:Optional
    @get:PathSensitive(PathSensitivity.RELATIVE)
    val defaultProjectPriContentFiles: ConfigurableFileCollection

    @get:Internal
    val defaultProjectPriResourceRoot: DirectoryProperty

    @Input
    fun getDefaultProjectPriResourceRootPath(): String =
        defaultProjectPriResourceRoot.orNull
            ?.asFile
            ?.toPath()
            ?.toAbsolutePath()
            ?.normalize()
            ?.toString()
            .orEmpty()
}

internal fun ProjectPriInputs.applyProjectPriConventions() {
    generateProjectPri.convention(true)
    projectPriIndexName.convention("")
    projectPriFallbackIndexName.convention("Application")
    projectPriInitialPath.convention("")
    projectPriDefaultLanguage.convention("")
    projectPriDefaultQualifiers.convention(listOf("scale-200", "contrast-standard"))
    enableDefaultProjectPriResources.convention(true)
    makePriExecutable.convention("")
    projectPriTargetPaths.convention(emptyMap())
    projectPriExcludedFromBuildPaths.convention(emptySet())
}

internal fun ProjectPriInputs.projectPriIndexName(): String =
    ProjectPriManifestSupport.indexName(projectPriIndexName.get(), projectPriFallbackIndexName.get(), appxManifestFiles.files)

internal fun ProjectPriInputs.projectPriDefaultQualifierPairs(): List<Pair<String, String>> =
    ProjectPriManifestSupport.fullIndexDefaultQualifiers(
        ProjectPriManifestSupport.defaultLanguage(projectPriDefaultLanguage.get(), appxManifestFiles.files),
        projectPriDefaultQualifiers.get(),
    )

internal fun ProjectPriInputs.stageProjectPriInputs(
    outputRoot: Path,
    temporaryDir: Path,
    appxResourceFiles: Collection<AppxResourceInput> = emptyList(),
): StagedProjectPriInputs {
    val inputPris = Files.walk(outputRoot).use { stream ->
        stream.asSequence()
            .filter { it.isRegularFile() && it.name.endsWith(".pri", ignoreCase = true) }
            .filterNot { it.name.equals("resources.pri", ignoreCase = true) }
            .filterNot { it.name.startsWith("resources.language-", ignoreCase = true) }
            .sorted()
            .toList()
    }
    val priDirectory = temporaryDir.resolve("project-pri")
    GradleFileOperations.cleanDirectory(priDirectory)
    Files.createDirectories(priDirectory)
    return ProjectPriInputStager(
        projectPriRoot = priDirectory,
        projectPriInitialPath = projectPriInitialPath.get(),
        defaultProjectResourceRoot = defaultProjectPriResourceRoot.orNull?.asFile?.toPath(),
        targetPaths = projectPriTargetPaths.get(),
        excludedFromBuildPaths = projectPriExcludedFromBuildPaths.get(),
    ).stage(
        componentPriFiles = inputPris,
        componentPriBaseRoot = outputRoot,
        appxResourceFiles = appxResourceFiles,
        explicitResourceFiles = projectPriResourceFiles.files.map { it.toPath() },
        explicitLayoutFiles = projectPriLayoutFiles.files.map { it.toPath() },
        explicitContentFiles = projectPriContentFiles.files.map { it.toPath() },
        explicitEmbedFiles = projectPriEmbedFiles.files.map { it.toPath() },
        defaultResourceFiles = defaultProjectPriResourceFiles.files.map { it.toPath() },
        defaultLayoutFiles = defaultProjectPriLayoutFiles.files.map { it.toPath() },
        defaultContentFiles = defaultProjectPriContentFiles.files.map { it.toPath() },
        includeDefaultProjectResources = enableDefaultProjectPriResources.get(),
    )
}
