package io.github.composefluent.windows.toolkit.gradle

import io.github.composefluent.winrt.compiler.authoring.KotlinWinRTAuthoringCandidateFile
import io.github.composefluent.winrt.compiler.authoring.KotlinWinRTAuthoringMetadataModel
import io.github.composefluent.winrt.compiler.authoring.KotlinWinRTAuthoringTypeDetailsRenderer
import io.github.composefluent.winrt.metadata.WinRTMetadataModel
import io.github.composefluent.winrt.metadata.WinRTNamespace
import io.github.composefluent.winrt.metadata.WinRTTypeKind
import io.github.composefluent.winrt.metadata.filterProjectionSurface
import io.github.composefluent.winrt.projections.generator.redirectedWinUIXamlProjectionSurfaceTypeReferences
import io.github.composefluent.winrt.runtime.Guid
import org.gradle.api.DefaultTask
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.Optional
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import javax.inject.Inject

@CacheableTask
abstract class GenerateWinRTCompilerAuthoredTypeDetailsTask @Inject constructor() : DefaultTask() {
    init {
        windowsSdkDeclared.convention(false)
    }

    @get:OutputDirectory
    abstract val outputDirectory: DirectoryProperty

    @get:Internal
    abstract val legacyOutputDirectories: ConfigurableFileCollection

    @get:InputFiles
    @get:Optional
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val compilerCandidates: ConfigurableFileCollection

    @get:InputFiles
    @get:Optional
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val sourceCandidates: ConfigurableFileCollection

    @get:Input
    abstract val metadataInputs: ListProperty<String>

    @get:InputFiles
    @get:Optional
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val metadataInputFiles: ConfigurableFileCollection

    @get:Internal
    abstract val metadataModelCacheDirectory: DirectoryProperty

    @get:InputFiles
    @get:Optional
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val dependencyIdentityFiles: ConfigurableFileCollection

    @get:InputFiles
    @get:Optional
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val winAppRestoreLockFiles: ConfigurableFileCollection

    @get:InputFiles
    @get:Optional
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val projectionRegistrarFiles: ConfigurableFileCollection

    @get:Input
    abstract val includeNamespaces: ListProperty<String>

    @get:Input
    abstract val includeTypes: ListProperty<String>

    @get:Input
    abstract val excludeNamespaces: ListProperty<String>

    @get:Input
    abstract val excludeTypes: ListProperty<String>

    @get:Input
    abstract val windowsSdkDeclared: Property<Boolean>

    @get:Input
    @get:Optional
    abstract val windowsSdkRegistryRoots: ListProperty<String>

    @get:Input
    @get:Optional
    abstract val windowsSdkVersion: Property<String>

    @get:Input
    abstract val includeWindowsSdkExtensions: Property<Boolean>

    @get:Input
    abstract val generateWindowsSdkProjection: Property<Boolean>

    @get:Input
    abstract val nugetPackages: ListProperty<String>

    @get:Input
    abstract val authoringAssemblyName: Property<String>

    @TaskAction
    fun generate() {
        val outputRoot = outputDirectory.get().asFile.toPath().toAbsolutePath().normalize()
        legacyOutputDirectories.files
            .map { it.toPath().toAbsolutePath().normalize() }
            .filterNot(outputRoot::equals)
            .forEach(GradleFileOperations::deleteDirectory)
        val irCandidates = compilerCandidates.files
            .singleOrNull()
            ?.takeIf { file -> file.isFile }
            ?.toPath()
            ?.let(KotlinWinRTAuthoringCandidateFile::read)
            .orEmpty()
        // Empty IR still owns a registrar and must remove stale per-type and per-fragment sources.
        if (irCandidates.isEmpty()) {
            KotlinWinRTAuthoringTypeDetailsRenderer.renderTo(
                emptyList(), WinRTMetadataModel(emptyList()), outputRoot, authoringAssemblyName.get(),
            )
            return
        }
        // ABI shapes come exclusively from IR. Gradle's source provenance is
        // only used to reproduce the same fragment-owned output layout.
        val sourceOwners = sourceCandidates.files.filter { it.isFile }
            .flatMap { KotlinWinRTAuthoringCandidateFile.read(it.toPath()) }
            .associate { it.sourceTypeName to it.sourceSetName }
        val candidates = irCandidates.map { it.copy(sourceSetName = sourceOwners[it.sourceTypeName]) }
        val dependencies = ProjectionDependencyInputs(dependencyIdentityFiles.files)
        val metadata = ProjectionMetadataSources(
            windowsSdkRegistryRoots.orNull, windowsSdkDeclared.get(), windowsSdkVersion.orNull, includeWindowsSdkExtensions.get(),
        ).resolve(
            metadataInputs.get(), nugetPackages.get(), winAppRestoreLockFiles.files, dependencies, temporaryDir.toPath(),
        )
        val unfilteredModel = metadataModelCacheDirectory.orNull?.let { metadata.load(it.asFile.toPath()) } ?: metadata.load()
        val exportedCandidates = candidates.filter { candidate -> candidate.isPublic }
        val authoringCandidateMetadataRoots = authoringCandidateMetadataRootNames(candidates)
        val baseModel = unfilteredModel.filterProjectionSurface(
            namespaces = includeNamespaces.get().toSet(),
            types = (includeTypes.get() + dependencies.surfaceTypes + authoringCandidateMetadataRoots).toSet(),
            excludedNamespaces = excludeNamespaces.get().toSet(),
            excludedTypes = excludeTypes.get().toSet(),
            additionalTypeReferences = ::redirectedWinUIXamlProjectionSurfaceTypeReferences,
        )
        val projectionRegistrarInputFiles = projectionRegistrarFiles.files
        val projectionRegistrarInterfaceIids = readProjectionRegistrarInterfaceIids(projectionRegistrarInputFiles)
        val model = KotlinWinRTAuthoringMetadataModel.mergeAuthoredRuntimeClasses(
            baseModel,
            exportedCandidates,
        ).withProjectionRegistrarInterfaceIids(
            projectionRegistrarInterfaceIids,
        )
        try {
            KotlinWinRTAuthoringTypeDetailsRenderer.renderTo(
                candidates = candidates,
                metadataModel = model,
                outputDirectory = outputRoot,
                assemblyName = authoringAssemblyName.get(),
            )
        } catch (error: IllegalArgumentException) {
            if (error.message.orEmpty().contains("without metadata IID")) {
                throw IllegalArgumentException(
                    error.message.orEmpty() +
                        " Projection registrar IID inputs: files=${projectionRegistrarInputFiles.joinToString { it.absolutePath }}, " +
                        "interfaceIidCount=${projectionRegistrarInterfaceIids.size}.",
                    error,
                )
            }
            throw error
        }
    }
}

internal fun WinRTMetadataModel.withProjectionRegistrarInterfaceIids(
    interfaceIids: Map<String, Guid>,
): WinRTMetadataModel {
    if (interfaceIids.isEmpty()) {
        return this
    }
    return WinRTMetadataModel(
        namespaces = namespaces.map { namespace ->
            WinRTNamespace(
                name = namespace.name,
                types = namespace.types.map { type ->
                    val registrarIid = interfaceIids[type.qualifiedName]
                    when {
                        registrarIid == null -> type
                        type.kind != WinRTTypeKind.Interface -> type
                        type.iid == null -> type.copy(iid = registrarIid)
                        type.iid == registrarIid -> type
                        else -> throw IllegalArgumentException(
                            "WinRT interface '${type.qualifiedName}' metadata IID ${type.iid} conflicts with projection registrar IID $registrarIid.",
                        )
                    }
                },
            )
        },
    )
}
