@file:OptIn(io.github.composefluent.winrt.runtime.InternalWinRTApi::class)

package io.github.composefluent.windows.toolkit.gradle

import org.gradle.api.Action
import org.gradle.api.Project
import org.gradle.api.Task
import org.gradle.api.file.RegularFile
import org.gradle.api.provider.Provider
import org.gradle.api.tasks.PathSensitivity
import org.jetbrains.kotlin.gradle.dsl.KotlinMultiplatformExtension
import org.jetbrains.kotlin.gradle.dsl.KotlinProjectExtension
import org.jetbrains.kotlin.gradle.plugin.KotlinSourceSet
import org.jetbrains.kotlin.gradle.plugin.mpp.KotlinNativeTarget
import org.jetbrains.kotlin.gradle.tasks.KotlinJvmCompile
import org.jetbrains.kotlin.gradle.tasks.KotlinNativeCompile
import java.io.File
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.targets.jvm.KotlinJvmTarget

internal fun configureKotlinWinRTCompilerPluginOptions(
    project: Project,
    authoringAssemblyName: Provider<String>,
    staticProjectionSupportOwnerArtifactName: Provider<String>,
    jvmToolchainVersion: Provider<Int>? = null,
    producers: (Task) -> ProjectionProducer,
) {
    fun compilerInputs(task: Task): ProjectionProducer {
        val producer = producers(task)
        task.dependsOn(producer.generator, producer.merger)
        // Registrar changes affect file-local installation calls. A change to the scanned
        // inheritance graph can also add/remove constructor lowering in an unchanged base.
        task.inputs.files(producer.metadataIndex,
            producer.metadataIndex.map { it.asFile.resolveSibling("authored-candidates.tsv") }, producer.supportSources)
            .withPropertyName("winrtBusinessProjectionSupport")
            .withPathSensitivity(org.gradle.api.tasks.PathSensitivity.RELATIVE)
        return producer
    }
    project.tasks.withType(KotlinNativeCompile::class.java).configureEach(Action<KotlinNativeCompile> { task ->
        if (isXamlSemanticTask(task.name) || !task.isMingwX64CompileTask()) return@Action
        val producer = compilerInputs(task)
        // Cache the usage manifest with its KLIB, including test and custom compilations.
        val outputDirectory = nativeAuthoringOutputDirectory(project, task.name)
        task.outputs.dir(outputDirectory).withPropertyName("winrtNativeAuthoring")
        val freeCompilerArgs = task.compilerOptions.freeCompilerArgs
        addWinRTCompilerPluginOptions(
            project = project,
            freeCompilerArgs = freeCompilerArgs,
            taskName = task.name,
            metadataIndex = producer.metadataIndex,
            outputs = compilerAuthoringOutputs(
                outputDirectory = outputDirectory,
                projectName = project.name,
            ),
            authoringAssemblyName = authoringAssemblyName,
            authoringTargetArtifactName = staticProjectionSupportOwnerArtifactName,
            projectionSupportOwnerArtifactName = staticProjectionSupportOwnerArtifactName,
            compilerSupportManifest = producer.supportManifest,
            projectionSupportMode = if (taskNameOwnsStaticProjectionSupport(task.name)) "embedded" else "external",
        )
    })
    project.tasks.withType(KotlinJvmCompile::class.java).configureEach(Action<KotlinJvmCompile> { task ->
        if (taskNameOwnsStaticProjectionSupport(task.name) || isXamlSemanticTask(task.name) ||
            // A compilation of another target has no projection to resolve the registrar from.
            task.name in nonJvmTargetCompileTaskNames(project)
        ) {
            return@Action
        }
        jvmToolchainVersion?.let { version ->
            task.compilerOptions.jvmTarget.set(version.map(::jvmTargetForToolchain))
            task.compilerOptions.freeCompilerArgs.addAll(version.map { value -> listOf("-Xjdk-release=$value") })
        }
        val freeCompilerArgs = task.compilerOptions.freeCompilerArgs
        val outputs = compilerAuthoringOutputs(
            outputDirectory = project.layout.dir(project.provider {
                task.destinationDirectory.get().asFile
            }),
            projectName = project.name,
        )
        task.outputs.file(outputs.typeIndex)
        task.outputs.file(outputs.outputDirectory.map { it.file("kotlin-winrt/projection-uses.tsv") })
        val producer = compilerInputs(task)
        configureWinRTCompilationSources(project, task as org.jetbrains.kotlin.gradle.tasks.KotlinCompile)
        task.outputs.file(outputs.authoredCandidates)
        task.outputs.file(outputs.authoredMetadata)
        task.outputs.file(outputs.authoredWinmd)
        task.outputs.file(outputs.authoredHostManifest)
        addWinRTCompilerPluginOptions(
            project = project,
            freeCompilerArgs = freeCompilerArgs,
            taskName = task.name,
            metadataIndex = producer.metadataIndex,
            outputs = outputs,
            authoringAssemblyName = authoringAssemblyName,
            authoringTargetArtifactName = kotlinWinRTAuthoringTargetArtifactName(project, task.name),
            projectionSupportOwnerArtifactName = staticProjectionSupportOwnerArtifactName,
            compilerSupportManifest = producer.supportManifest,
        )
    })
}

private fun jvmTargetForToolchain(version: Int): JvmTarget =
    runCatching { JvmTarget.fromTarget(version.toString()) }.getOrElse {
        throw org.gradle.api.GradleException(
            "WinApp application.jvmToolchain($version) is not supported by the installed Kotlin " +
                "Gradle plugin; choose a supported JVM target.",
            it,
        )
    }

internal fun addWinRTCompilerPluginOptions(
    project: Project,
    freeCompilerArgs: org.gradle.api.provider.ListProperty<String>,
    taskName: String,
    metadataIndex: org.gradle.api.provider.Provider<org.gradle.api.file.RegularFile>,
    outputs: CompilerAuthoringOutputs,
    authoringAssemblyName: org.gradle.api.provider.Provider<String>,
    authoringTargetArtifactName: org.gradle.api.provider.Provider<String>,
    projectionSupportOwnerArtifactName: org.gradle.api.provider.Provider<String>,
    compilerSupportManifest: org.gradle.api.provider.Provider<org.gradle.api.file.RegularFile>,
    projectionSupportMode: String? = null,
    pluginOptions: org.gradle.api.provider.ListProperty<org.jetbrains.kotlin.gradle.plugin.CompilerPluginConfig>? = null,
) {
    val windows = project.extensions.getByType(WindowsExtension::class.java)
    // Isolated tasks own only marker-filtered projection sources. User compilations,
    // including consumers of prebuilt projections, share the project's effective minimum.
    val platformOption = if (taskNameOwnsStaticProjectionSupport(taskName)) {
        project.provider { "isolatedProjection=true" }
    } else {
        windows.compilerMinimumWindowsVersion.map { "minWindowsVersion=$it" }
    }
    val options = project.provider {
            val authoringOptions = listOf(
                "projectionRegistrationMode=${windows.shrink.registrationMode.get()}",
                "xamlFramework=${windows.xaml.framework.get().name.lowercase()}",
                "metadataIndex=${metadataIndex.get().asFile.absolutePath}",
                "typeIndexOutput=${outputs.typeIndex.get().asFile.absolutePath}",
                "authoredCandidatesOutput=${outputs.authoredCandidates.get().asFile.absolutePath}",
                "authoredMetadataOutput=${outputs.authoredMetadata.get().asFile.absolutePath}",
                "authoredWinmdOutput=${outputs.authoredWinmd.get().asFile.absolutePath}",
                "authoredHostManifestOutput=${outputs.authoredHostManifest.get().asFile.absolutePath}",
                "authoringAssemblyName=${authoringAssemblyName.get()}",
                "authoringTargetArtifactName=${authoringTargetArtifactName.get()}",
            )
            val projectionSupportOptions = if (kotlinWinRTLocalGenerationRequired(project).get()) {
                val supportMode = projectionSupportMode ?: if (taskNameOwnsStaticProjectionSupport(taskName)) {
                    "embedded"
                } else {
                    "external"
                }
                listOf(
                    "compilerSupportManifest=${compilerSupportManifest.get().asFile.absolutePath}",
                    "compilerSupportClassOutputDirectory=${outputs.outputDirectory.get().asFile.absolutePath}",
                    "projectionSupportOwnerArtifactName=${projectionSupportOwnerArtifactName.get()}",
                    "projectionSupportMode=$supportMode",
                )
            } else {
                // Consumers of prebuilt projections can still own authored classes. Their
                // registrars and dependency support belong to the merged manifest
                // even when SDK projection emission is owned by another module.
                listOf(
                    "compilerSupportManifest=${compilerSupportManifest.get().asFile.absolutePath}",
                    "projectionSupportMode=external",
                )
            }
            val modelOptions = if (!taskNameOwnsStaticProjectionSupport(taskName) &&
                windows.application.applicationModel.get() == WindowsApplicationModel.UWP
            ) listOf("applicationModel=UWP") else emptyList()
            authoringOptions + projectionSupportOptions + modelOptions
    }.zip(platformOption) { entries, platform -> entries + platform }
    if (pluginOptions == null) {
        freeCompilerArgs.addAll(options.map { entries -> entries.flatMap { option ->
            listOf("-P", "plugin:$KOTLIN_WINRT_COMPILER_PLUGIN_ID:$option")
        } })
    } else {
        pluginOptions.add(options.map { entries ->
            org.jetbrains.kotlin.gradle.plugin.CompilerPluginConfig().apply {
                entries.forEach { entry ->
                    val key = entry.substringBefore('=')
                    val value = entry.substringAfter('=')
                    val fileOption = key == "metadataIndex" || key == "compilerSupportManifest" ||
                        key.endsWith("Output") || key == "compilerSupportClassOutputDirectory"
                    val option = if (fileOption) org.jetbrains.kotlin.gradle.plugin.FilesSubpluginOption(key, listOf(File(value)))
                        else org.jetbrains.kotlin.gradle.plugin.SubpluginOption(key, value)
                    addPluginArgument(KOTLIN_WINRT_COMPILER_PLUGIN_ID, option)
                }
            }
        })
    }
}

internal fun kotlinWinRTAuthoringSourceDirs(project: Project): List<File> {
    project.extensions.findByType(KotlinMultiplatformExtension::class.java)?.let { kotlinExtension ->
        val sourceSets = linkedSetOf<KotlinSourceSet>()
        fun collectSourceSet(sourceSet: KotlinSourceSet) {
            if (!sourceSets.add(sourceSet)) {
                return
            }
            sourceSet.dependsOn.forEach(::collectSourceSet)
        }
        kotlinExtension.targets.withType(KotlinJvmTarget::class.java).forEach { target ->
            collectSourceSet(target.compilations.getByName("main").defaultSourceSet)
        }
        kotlinExtension.targets.withType(KotlinNativeTarget::class.java)
            .filter(KotlinNativeTarget::isMingwX64Target)
            .forEach { target ->
                collectSourceSet(target.compilations.getByName("main").defaultSourceSet)
            }
        return sourceSets
            .flatMap { sourceSet -> sourceSet.kotlin.srcDirs }
            .distinctBy { sourceDir -> sourceDir.toPath().toAbsolutePath().normalize() }
    }
    val kotlinExtension = project.extensions.findByType(KotlinProjectExtension::class.java) ?: return emptyList()
    return kotlinExtension.sourceSets.findByName("main")
        ?.kotlin
        ?.srcDirs
        .orEmpty()
        .toList()
}
