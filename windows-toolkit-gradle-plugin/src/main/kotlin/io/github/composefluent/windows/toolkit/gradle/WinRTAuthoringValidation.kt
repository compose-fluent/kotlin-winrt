@file:OptIn(io.github.composefluent.winrt.runtime.InternalWinRTApi::class)

package io.github.composefluent.windows.toolkit.gradle

import org.gradle.api.Action
import org.gradle.api.Project
import org.gradle.api.Task
import org.gradle.api.file.CopySpec
import org.gradle.api.file.Directory
import org.gradle.api.file.RegularFile
import org.gradle.api.provider.Provider
import org.gradle.api.tasks.Copy
import org.gradle.api.tasks.testing.Test
import org.gradle.api.tasks.TaskProvider
import org.jetbrains.kotlin.gradle.dsl.KotlinMultiplatformExtension
import org.jetbrains.kotlin.gradle.tasks.KotlinJvmCompile
import org.jetbrains.kotlin.gradle.tasks.KotlinNativeCompile

internal fun configureWinRTAuthoredCandidateValidation(
    project: Project,
    extension: PackageReferencesConfiguration,
    implementation: ProjectionProducer,
    nativeAuthoring: ProjectionProducer,
) {
    val isMultiplatformProject = project.extensions.findByType(KotlinMultiplatformExtension::class.java) != null
    project.tasks.withType(KotlinJvmCompile::class.java).all { compileTask ->
        if (!compileTask.name.startsWith("compileKotlin") ||
            taskNameOwnsStaticProjectionSupport(compileTask.name) ||
            // A XAML semantic compilation gets no authoring options and writes no candidates.
            isXamlSemanticTask(compileTask.name) ||
            compileTask.name in nonJvmTargetCompileTaskNames(project) ||
            compileTask.name.contains("Test", ignoreCase = true)
        ) {
            return@all
        }
        val outputs = compilerAuthoringOutputs(
            outputDirectory = compileTask.destinationDirectory,
            projectName = project.name,
        )
        registerWinRTAuthoredCandidateValidation(
            project = project,
            extension = extension,
            producer = implementation,
            compileTaskName = compileTask.name,
            compileTaskProvider = project.tasks.named(compileTask.name),
            outputs = outputs,
            artifactPublication = WinRTAuthoredArtifactPublication.Jvm,
            allowTargetSpecificHostManifest = isMultiplatformProject,
        )
    }
    project.tasks.withType(KotlinNativeCompile::class.java).all { compileTask ->
        if (!compileTask.name.startsWith("compileKotlin")) {
            return@all
        }
        if (!compileTask.isMingwX64CompileTask()) {
            return@all
        }
        val outputs = compilerAuthoringOutputs(
            outputDirectory = nativeAuthoringOutputDirectory(project, compileTask.name),
            projectName = project.name,
        )
        registerWinRTAuthoredCandidateValidation(
            project = project,
            extension = extension,
            producer = if (project.plugins.hasPlugin("winrt.prebuilt-projection")) implementation else nativeAuthoring,
            compileTaskName = compileTask.name,
            compileTaskProvider = project.tasks.named(compileTask.name),
            outputs = outputs,
            artifactPublication = WinRTAuthoredArtifactPublication.Native,
            allowTargetSpecificHostManifest = true,
        )
        registerWinRTNativeAuthoringExportValidation(
            project = project,
            compileTaskName = compileTask.name,
            outputs = outputs,
        )
    }
}

private enum class WinRTAuthoredArtifactPublication {
    Jvm,
    Native,
}

private fun registerWinRTAuthoredCandidateValidation(
    project: Project,
    extension: PackageReferencesConfiguration,
    producer: ProjectionProducer,
    compileTaskName: String,
    compileTaskProvider: TaskProvider<out Task>,
    outputs: CompilerAuthoringOutputs,
    artifactPublication: WinRTAuthoredArtifactPublication,
    allowTargetSpecificHostManifest: Boolean,
) {
    val projectName = project.name
    val validationTaskName = "validate${compileTaskName.replaceFirstChar(Char::uppercaseChar)}WinRTAuthoredCandidates"
    if (project.tasks.names.contains(validationTaskName)) {
        return
    }
    val generatedSources = producer.sources
    val validationTask = project.tasks.register(
        validationTaskName,
        ValidateWinRTAuthoredCandidatesTask::class.java,
        Action<ValidateWinRTAuthoredCandidatesTask> { task ->
            task.group = "kotlin-winrt"
            task.description = "Validates source-scanned authored candidates against compiler IR authored candidates."
            task.scannerCandidates.from(
                generatedSources.map { directory ->
                    directory.file("kotlin-winrt-authoring/authored-candidates.tsv")
                },
            )
            task.compilerCandidates.from(
                outputs.authoredCandidates,
            )
            task.scannerAuthoredMetadata.from(
                generatedSources.map { directory ->
                    directory.file("kotlin-winrt-authoring/authored-metadata.tsv")
                },
            )
            task.compilerAuthoredMetadata.from(
                outputs.authoredMetadata,
            )
            task.scannerAuthoredWinmd.from(
                generatedSources.map { directory ->
                    directory.file("kotlin-winrt-authoring/${projectName}.winmd")
                },
            )
            task.compilerAuthoredWinmd.from(
                outputs.authoredWinmd,
            )
            task.scannerAuthoredHostManifest.from(
                generatedSources.map { directory ->
                    directory.file("kotlin-winrt-authoring/${projectName}.host.json")
                },
            )
            task.compilerAuthoredHostManifest.from(
                outputs.authoredHostManifest,
            )
            task.allowTargetSpecificHostManifest.set(allowTargetSpecificHostManifest)
            task.scannerAuthoringTypeDetails.from(producer.authoringSources)
            task.compilerAuthoringTypeDetails.from(
                compilerAuthoringTypeDetailsOutputDirectory(project, compileTaskName),
            )
            task.outputFile.set(
                project.layout.buildDirectory.file("kotlin-winrt/validation/${compileTaskName}/authored-candidates.txt"),
            )
            task.dependsOn(producer.generator)
            task.dependsOn(compileTaskProvider)
        },
    )
    val compilerTypeDetailsTask = project.tasks.register(
        "generate${compileTaskName.replaceFirstChar(Char::uppercaseChar)}WinRTCompilerAuthoredTypeDetails",
        GenerateWinRTCompilerAuthoredTypeDetailsTask::class.java,
        Action<GenerateWinRTCompilerAuthoredTypeDetailsTask> { task ->
            task.group = "kotlin-winrt"
            task.description = "Regenerates authored TypeDetails from compiler IR authored candidates for validation."
            task.sourceCandidates.from(generatedSources.map { directory ->
                directory.file("kotlin-winrt-authoring/authored-candidates.tsv")
            })
            task.outputDirectory.set(
                compilerAuthoringTypeDetailsOutputDirectory(project, compileTaskName),
            )
            task.compilerCandidates.from(
                outputs.authoredCandidates,
            )
            task.metadataInputs.set(extension.metadataInputs)
            task.metadataModelCacheDirectory.set(sharedWinRTCacheDirectory(project, "metadata-models").toFile())
            task.metadataInputFiles.from(
                project.provider {
                    explicitMetadataInputFiles(extension.metadataInputs.get())
                },
            )
            // Use the registrar merged for the same compilation. A JVM output left by
            // an earlier build may describe an unrelated selection of interfaces.
            task.projectionRegistrarFiles.from(project.provider {
                if (kotlinWinRTLocalGenerationRequired(project).get())
                    listOf(producer.supportSources.get().file("projection-registrar.tsv").asFile)
                else emptyList()
            })
            task.projectionRegistrarFiles.from(generatedSources.map { it.file("kotlin-winrt-support/projection-registrar.tsv") })
            task.includeNamespaces.set(extension.includeNamespaces)
            task.includeTypes.set(
                (extension as? PackageReferencesConfigurationSupport)?.effectiveIncludeTypes ?: extension.includeTypes,
            )
            task.excludeNamespaces.set(extension.excludeNamespaces)
            task.excludeTypes.set(extension.excludeTypes)
            task.windowsSdkDeclared.set(extension.windowsSdkDeclared)
            task.windowsSdkVersion.set(extension.windowsSdkVersion)
            task.includeWindowsSdkExtensions.set(extension.includeWindowsSdkExtensions)
            task.generateWindowsSdkProjection.set(extension.generateWindowsSdkProjection)
            task.nugetPackages.set(
                project.provider {
                    projectionNuGetPackageSpecs(extension)
                },
            )
            task.winAppRestoreLockFiles.from(
                project.tasks.named("restoreWinAppDependencies", RestoreWinAppDependenciesTask::class.java)
                    .flatMap { restore -> restore.winmdLockFile },
            )
            task.authoringAssemblyName.set(projectName)
            task.dependsOn(compileTaskProvider)
        },
    )
    validationTask.configure { task ->
        task.dependsOn(compilerTypeDetailsTask)
    }
    val compilerAuthoredHostManifestFiles = localAuthoredHostManifestFiles(project, outputs.authoredHostManifest)
    if (artifactPublication == WinRTAuthoredArtifactPublication.Jvm) {
        project.tasks.withType(GenerateWinRTIdentityTask::class.java).matching { task ->
            task.name == "generateWinRTIdentity"
        }.configureEach { task ->
            task.authoredTargetArtifactFiles.from(
                kotlinWinRTJvmTargetJarArchiveFilePathCollection(project, compileTaskName),
            )
            kotlinWinRTJvmTargetJarTask(project, compileTaskName)?.let { jarTask ->
                task.mustRunAfter(jarTask)
            }
        }
    }
    if (artifactPublication == WinRTAuthoredArtifactPublication.Jvm) {
        project.tasks.matching { task -> task.name == "processResources" }.configureEach(Action<Task> { task ->
            if (task is Copy) {
                task.from(
                    project.provider {
                        if (shipsAuthoredMetadataAsResource(project)) {
                            project.files(outputs.authoredWinmd, outputs.authoredHostManifest)
                        } else {
                            project.files()
                        }
                    },
                    Action<CopySpec> { spec ->
                        spec.into(WINDOWS_PACKAGE_RUNTIME_ASSETS_DIRECTORY)
                    },
                )
            }
        })
    }
    project.tasks.withType(StageWindowsPackageRuntimeAssetsTask::class.java).configureEach { task ->
        val ownsCompilation = task.applicationCompilationTasks.map { names ->
            names.isEmpty() || compileTaskName in names
        }
        if (artifactPublication == WinRTAuthoredArtifactPublication.Jvm) {
            task.authoredMetadataFiles.from(project.provider {
                if (ownsCompilation.get()) listOf(outputs.authoredWinmd) else emptyList()
            })
            task.authoredHostManifestFiles.from(project.provider {
                if (ownsCompilation.get()) compilerAuthoredHostManifestFiles else project.files()
            })
        }
        task.dependsOn(ownsCompilation.map { owns -> if (owns) listOf(validationTask) else emptyList() })
    }
    if (artifactPublication == WinRTAuthoredArtifactPublication.Jvm) {
        project.tasks.withType(BuildWinRTAuthoringHostTask::class.java).configureEach { task ->
            val ownsCompilation = task.applicationCompilationTasks.map { names ->
                names.isEmpty() || compileTaskName in names
            }
            task.authoredHostManifestFiles.from(project.provider {
                if (ownsCompilation.get()) compilerAuthoredHostManifestFiles else project.files()
            })
            task.dependsOn(ownsCompilation.map { owns -> if (owns) listOf(validationTask) else emptyList() })
        }
    }
    project.tasks.matching { task -> task.name == "check" }.configureEach(Action<Task> { task ->
        task.dependsOn(validationTask)
    })
    project.tasks.matching { task ->
        task.name == "classes" ||
            task.name == "jar" ||
            task.name == "assemble" ||
            task.name == "processResources"
    }.configureEach(Action<Task> { task ->
        task.dependsOn(validationTask)
    })
}

private fun registerWinRTNativeAuthoringExportValidation(
    project: Project,
    compileTaskName: String,
    outputs: CompilerAuthoringOutputs,
) {
    val targetName = compileTaskName
        .removePrefix("compileKotlin")
        .replaceFirstChar(Char::lowercaseChar)
    if (!targetName.contains("mingw", ignoreCase = true)) {
        return
    }
    val targetDirectoryName = targetName
    val linkTaskName = "linkReleaseShared${targetDirectoryName.replaceFirstChar(Char::uppercaseChar)}"
    val nativeSharedLibrary = project.layout.buildDirectory.file(
        "bin/$targetDirectoryName/releaseShared/${kotlinNativeSharedLibraryFileStem(project.name)}.dll",
    )
    val exportValidationTaskName =
        "validate${compileTaskName.replaceFirstChar(Char::uppercaseChar)}WinRTNativeAuthoringExports"
    if (exportValidationTaskName in project.tasks.names) {
        return
    }
    val exportValidationTask = project.tasks.register(
        exportValidationTaskName,
        ValidateWinRTNativeAuthoringExportsTask::class.java,
        Action<ValidateWinRTNativeAuthoringExportsTask> { task ->
            task.group = "kotlin-winrt"
            task.description = "Validates that the linked mingwX64 authored DLL exports WinRT activation entry points."
            task.authoredHostManifestFiles.from(outputs.authoredHostManifest)
            task.nativeSharedLibraryFiles.from(nativeSharedLibrary)
        },
    )
    project.afterEvaluate {
        if (linkTaskName !in project.tasks.names) {
            return@afterEvaluate
        }
        exportValidationTask.configure { task ->
            task.dependsOn(project.tasks.named(linkTaskName))
        }
        project.tasks.withType(GenerateWinRTIdentityTask::class.java).matching { task ->
            task.name == "generateWinRTIdentity"
        }.configureEach { task ->
            task.authoredTargetArtifactFiles.from(nativeSharedLibrary)
            task.dependsOn(project.tasks.named(linkTaskName))
        }
        project.tasks.withType(StageWindowsPackageRuntimeAssetsTask::class.java).configureEach { task ->
            task.dependsOn(task.applicationCompilationTasks.map { names ->
                if (names.isEmpty() || compileTaskName in names) listOf(exportValidationTask) else emptyList()
            })
        }
        project.tasks.withType(StageWinAppPackageTask::class.java).configureEach { task ->
            task.dependsOn(exportValidationTask)
        }
    }
}

internal data class CompilerAuthoringOutputs(
    val outputDirectory: Provider<Directory>,
    val typeIndex: Provider<RegularFile>,
    val authoredCandidates: Provider<RegularFile>,
    val authoredMetadata: Provider<RegularFile>,
    val authoredWinmd: Provider<RegularFile>,
    val authoredHostManifest: Provider<RegularFile>,
)

internal fun nativeAuthoringOutputDirectory(
    project: Project,
    compileTaskName: String,
): Provider<Directory> =
    project.layout.buildDirectory.dir("kotlin-winrt/native-authoring/$compileTaskName")

internal fun nativeProjectionDiagnostic(project: Project, compileTask: TaskProvider<*>, file: String): org.gradle.api.file.FileCollection =
    project.files(nativeAuthoringOutputDirectory(project, compileTask.name)).builtBy(compileTask).asFileTree.matching {
        it.include("kotlin-winrt/$file")
    }

private fun compilerAuthoringTypeDetailsOutputDirectory(
    project: Project,
    compileTaskName: String,
): Provider<Directory> =
    project.layout.buildDirectory.dir("generated/kotlin-winrt-compiler-authoring/$compileTaskName/src/commonMain/kotlin")

internal fun compilerAuthoringOutputs(
    outputDirectory: Provider<Directory>,
    projectName: String,
): CompilerAuthoringOutputs =
    CompilerAuthoringOutputs(
        outputDirectory = outputDirectory,
        typeIndex = outputDirectory.map { directory ->
            directory.file("kotlin-winrt/type-index.tsv")
        },
        authoredCandidates = outputDirectory.map { directory ->
            directory.file("kotlin-winrt/authored-candidates.tsv")
        },
        authoredMetadata = outputDirectory.map { directory ->
            directory.file("kotlin-winrt-authoring/authored-metadata.tsv")
        },
        authoredWinmd = outputDirectory.map { directory ->
            directory.file("kotlin-winrt-authoring/${projectName}.winmd")
        },
        authoredHostManifest = outputDirectory.map { directory ->
            directory.file("kotlin-winrt-authoring/${projectName}.host.json")
        },
    )
