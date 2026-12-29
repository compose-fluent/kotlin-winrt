@file:OptIn(io.github.composefluent.winrt.runtime.InternalWinRTApi::class)

package io.github.composefluent.windows.toolkit.gradle

import org.gradle.api.artifacts.Configuration
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.artifacts.ExternalModuleDependency
import org.gradle.api.artifacts.ProjectDependency
import org.gradle.api.provider.Provider
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskProvider
import org.gradle.process.CommandLineArgumentProvider
import org.jetbrains.kotlin.gradle.dsl.KotlinMultiplatformExtension
import org.jetbrains.kotlin.gradle.plugin.mpp.KotlinNativeTarget
import org.jetbrains.kotlin.gradle.plugin.mpp.Executable
import org.gradle.jvm.tasks.Jar
import org.jetbrains.kotlin.gradle.targets.jvm.KotlinJvmTarget

internal class RuntimeAssetsRootJvmArgumentProvider(
    @get:Input
    private val runtimeAssetsRoot: Provider<String>,
) : CommandLineArgumentProvider {
    override fun asArguments(): Iterable<String> =
        listOf("-Dkotlin.winrt.runtimeAssetsRoot=${runtimeAssetsRoot.get()}")
}

internal fun configureKmpJvmApplicationHostClasspath(
    project: Project,
    selectedJvmClasspath: org.gradle.api.file.ConfigurableFileCollection,
    selectedVariant: Provider<WinAppVariant>,
    eagerSelection: Boolean,
) {
    project.plugins.withId("org.jetbrains.kotlin.multiplatform") {
        val extension = project.extensions.getByType(WindowsExtension::class.java)
        // Keep the selected KMP target in a separate file collection. The application host may
        // be configured before all targets exist; wiring every target as it appears leaks jars
        // from unrelated JVM targets into the eventual application classpath.

        var selectedTargetAttached = false

        // Kotlin MPP targets may be declared either before or after the application block.
        // The application callback handles the normal ProjectBuilder/configuration path, while
        // the afterEvaluate retry handles targets declared later in the build script.
        fun attachSelectedTarget(failIfUnavailable: Boolean) {
            if (selectedTargetAttached) return
            val variant = runCatching { selectedVariant.get() }
                .getOrElse { error ->
                    if (failIfUnavailable) throw error
                    return
                }
            if (variant.kind != WinAppVariantKind.Jvm) {
                selectedTargetAttached = true
                return
            }
            val target = project.extensions
                .getByType(KotlinMultiplatformExtension::class.java)
                .targets
                .withType(KotlinJvmTarget::class.java)
                .singleOrNull { candidate -> candidate.name.equals(variant.targetName, ignoreCase = true) }
                ?: if (failIfUnavailable) {
                    throw org.gradle.api.GradleException(
                        "Selected JVM target '${variant.targetName}' is no longer available.",
                    )
                } else {
                    return
                }
            val compilation = target.compilations.findByName(variant.compilationName)
                ?: if (failIfUnavailable) {
                    throw org.gradle.api.GradleException(
                        "Selected JVM target '${variant.targetName}' has no '${variant.compilationName}' compilation.",
                    )
                } else {
                    return
                }
            val jvmCompilation = compilation
            val archiveTaskName = jvmCompilation.archiveTaskName
            val jar = if (archiveTaskName != null) {
                project.tasks.findByName(archiveTaskName) as? Jar
                    ?: if (failIfUnavailable) {
                        throw org.gradle.api.GradleException(
                            "Selected JVM target '${variant.targetName}' compilation '${variant.compilationName}' " +
                                "has no $archiveTaskName archive task.",
                        )
                    } else {
                        return
                    }
                project.tasks.named(archiveTaskName, Jar::class.java)
            } else {
                // Kotlin Gradle Plugin does not create archives for custom compilations unless an
                // internal opt-in is enabled. The application host still needs one stable Jar so
                // that its classpath matches the selected compilation rather than main.
                val fallbackTaskName =
                    "${variant.targetName}${variant.compilationName.replaceFirstChar(Char::uppercaseChar)}Jar"
                val existingFallbackTask = project.tasks.findByName(fallbackTaskName)
                if (existingFallbackTask != null && existingFallbackTask !is Jar) {
                    throw org.gradle.api.GradleException(
                        "Selected JVM compilation '${variant.targetName}:${variant.compilationName}' " +
                            "needs a Jar task named '$fallbackTaskName', but that task is " +
                            "${existingFallbackTask::class.java.name}.",
                    )
                }
                val fallbackJar = existingFallbackTask?.let {
                    project.tasks.named(fallbackTaskName, Jar::class.java)
                } ?: project.tasks.register(fallbackTaskName, Jar::class.java) { task ->
                    task.archiveAppendix.convention("${variant.targetName}-${variant.compilationName}")
                }
                fallbackJar.configure { task ->
                    task.from(jvmCompilation.output.allOutputs)
                    task.dependsOn(jvmCompilation.compileTaskProvider)
                    project.tasks.findByName(jvmCompilation.processResourcesTaskName)?.let(task::dependsOn)
                }
                fallbackJar
            }
            selectedJvmClasspath.setFrom(emptyList<Any>())
            selectedJvmClasspath.from(jvmCompilation.runtimeDependencyFiles, jar.flatMap { it.archiveFile })
            selectedTargetAttached = true
        }

        if (eagerSelection) {
            extension.whenApplicationConfigured { attachSelectedTarget(failIfUnavailable = false) }
        }
        project.afterEvaluate { attachSelectedTarget(failIfUnavailable = true) }
    }
}

internal fun configureMingwApplicationEntry(
    project: Project,
    extension: WindowsExtension,
    entryTask: TaskProvider<GenerateWinAppMingwEntryTask>,
    stageRuntimeAssetsTask: TaskProvider<StageWindowsPackageRuntimeAssetsTask>,
    stageApplicationPackageTasks: List<TaskProvider<StageWinAppPackageTask>>,
    selectedVariant: Provider<WinAppVariant>,
    console: Provider<Boolean>,
    launcherIconTask: TaskProvider<CompileWinAppIconTask>,
    executableBaseName: Provider<String>,
    applicationModel: Provider<WindowsApplicationModel>,
) {
    val kotlinExtension = project.extensions.findByType(KotlinMultiplatformExtension::class.java) ?: return
    val primaryStage = stageApplicationPackageTasks.first()
    val applicationLayoutDirectory = project.provider { primaryStage.get().outputDirectory.get().asFile }
    project.afterEvaluate {
        val variant = selectedVariant.get()
        if (variant.kind != WinAppVariantKind.MingwX64) return@afterEvaluate
        val target = kotlinExtension.targets
            .withType(KotlinNativeTarget::class.java)
            .singleOrNull { it.name.equals(variant.targetName, ignoreCase = true) }
            ?: throw org.gradle.api.GradleException("Selected mingwX64 target '${variant.targetName}' is no longer available.")
        val executable = target.binaries.withType(Executable::class.java)
            .singleOrNull { it.name.equals(variant.executableName, ignoreCase = true) }
            ?: throw org.gradle.api.GradleException(
                "Selected mingwX64 executable '${variant.executableName}' is no longer available on target '${target.name}'.",
            )
        // Only the selected compilation consumes the entry. Scanners need the output
        // location to exclude redirected wrappers, never a dependency on their producer.
        extension.generatedSourceRoots.add(entryTask.flatMap { it.outputDirectory.locationOnly }
            .map { it.asFile.toPath().toAbsolutePath().normalize() })
        executable.compilation.defaultSourceSet.kotlin.srcDir(entryTask)
        // Runtime assets alone do not opt an executable into the generated application host.
        // Keep its own entry (including main(args)) when no user main was supplied for a wrapper.
        if (!entryTask.flatMap { it.mainClass }.orNull.isNullOrBlank()) {
            executable.entryPoint = entryTask.flatMap { it.entryPoint }.get()
        }
        if (executable.buildType == org.jetbrains.kotlin.gradle.plugin.mpp.NativeBuildType.DEBUG &&
            executable.freeCompilerArgs.none { it == "-Xbackend-threads" || it.startsWith("-Xbackend-threads=") }) {
            // K/N's supported per-file codegen threads retain debug information and
            // avoid the unsupported mingw compiler-cache path. Respect explicit flags.
            val threads = project.providers.gradleProperty("kotlinWinRT.native.backendThreads").map { value ->
                value.toIntOrNull()?.takeIf { it in 1..64 }
                    ?: throw org.gradle.api.GradleException("kotlinWinRT.native.backendThreads must be between 1 and 64.")
            }.orElse(project.gradle.startParameter.maxWorkerCount.coerceIn(1, 4)).get()
            executable.freeCompilerArgs += "-Xbackend-threads=$threads"
        }
        executable.linkerOpts(if (console.get()) "-Wl,/SUBSYSTEM:CONSOLE" else "-Wl,/SUBSYSTEM:WINDOWS")
        if (applicationModel.get() == WindowsApplicationModel.UWP) executable.linkerOpts("-Wl,/APPCONTAINER")
        if (launcherIconTask.get().launcherIcon.isPresent) {
            val resource = launcherIconTask.flatMap { it.outputFile }
            executable.linkerOpts(resource.get().asFile.absolutePath)
            executable.linkTaskProvider.configure { task ->
                task.dependsOn(launcherIconTask)
                task.inputs.file(resource).withPathSensitivity(PathSensitivity.NONE)
            }
        }
        // The linked Kotlin/Native binary keeps its own baseName. The application model owns
        // the staged launcher name, just as it does for JVM, without renaming the binary model.
        val executableOutputFile = project.provider { executable.outputFile }
        val executableOutputName = executableBaseName.map { "$it.exe" }
        executable.linkTaskProvider.configure { task -> task.dependsOn(entryTask) }
        stageApplicationPackageTasks.forEach { stage ->
            stage.configure { task ->
                task.dependsOn(executable.linkTaskProvider)
                task.rootPackagePayloadFiles.from(executableOutputFile)
                task.projectPriTargetPaths.putAll(executableOutputFile.zip(executableOutputName) { file, name ->
                    mapOf(file.toPath().toAbsolutePath().normalize().toString() to name)
                })
            }
        }
        executable.runTaskProvider?.configure { task ->
            task.dependsOn(stageRuntimeAssetsTask)
            task.dependsOn(primaryStage)
            task.workingDir(applicationLayoutDirectory.get())
            task.executable(applicationLayoutDirectory.get().resolve(executableOutputName.get()).absolutePath)
            val launcherPath = applicationLayoutDirectory.zip(executableOutputName) { directory, name ->
                directory.resolve(name).absolutePath
            }
            // ExecSpec stores a String executable, so refresh it after all app modules have
            // registered, including when this run task was realized during configuration.
            task.inputs.property("winAppLauncherPath", launcherPath)
            task.doFirst { run -> (run as org.gradle.api.tasks.Exec).executable(launcherPath.get()) }
            task.environment(
                "KOTLIN_WINRT_RUNTIME_ASSETS_ROOT",
                applicationLayoutDirectory.get().absolutePath,
            )
        }
    }
}

internal fun registerSharedJvmRuntimeImageProducer(
    project: Project,
    options: WinAppOptions,
    runtimeIdentifier: String,
    registry: WinAppSharedArtifactRegistry,
): TaskProvider<PrepareWinAppJvmRuntimeImageTask> {
    val runtimeMode = options.jvmRuntimeMode.orNull?.name ?: WinAppJvmRuntimeMode.Bundled.name
    val sourceImage = options.jvmRuntimeImage.orNull?.asFile?.toPath()?.toAbsolutePath()?.normalize()?.toString().orEmpty()
    val modules = options.jvmRuntimeModules.orNull.orEmpty().map(String::trim).filter(String::isNotBlank).distinct()
    val javaMajor = options.jvmToolchainVersion.orNull ?: 25
    val key = winAppSharedArtifactKey(
        "jvm-runtime",
        listOf(
            "mode=$runtimeMode",
            "sourceImage=${normalizedWinAppTaskIdentity(sourceImage)}",
            "runtimeIdentifier=${normalizedWinAppTaskIdentity(runtimeIdentifier)}",
            "javaMajor=$javaMajor",
            "modules=${modules.joinToString(",")}",
        ),
    )
    return registry.runtimeImageProducers.getOrPut(key) {
        val safeKey = key.replaceFirstChar(Char::uppercaseChar)
        project.tasks.register(
            "prepareWinAppJvmRuntimeImageShared$safeKey",
            PrepareWinAppJvmRuntimeImageTask::class.java,
        ) { task ->
            task.group = "kotlin-winrt"
            task.description = "Prepares one shared JVM runtime image for compatible WinApp variants."
            task.runtimeMode.set(options.jvmRuntimeMode.map { it.name })
            task.javaHome.set(configuredJvmToolchainHome(project, options))
            task.expectedJavaMajor.set(options.jvmToolchainVersion)
            task.runtimeIdentifier.set(runtimeIdentifier)
            task.sourceImage.set(options.jvmRuntimeImage)
            task.modules.set(options.jvmRuntimeModules)
            task.outputDirectory.set(
                project.layout.buildDirectory.dir("kotlin-winrt/shared-artifacts/jvm-runtime/$key"),
            )
            task.onlyIf { task.runtimeMode.get() == WinAppJvmRuntimeMode.Bundled.name }
        }
    }
}

internal fun registerSharedAuthoringHostProducer(
    project: Project,
    sourceTask: BuildWinRTAuthoringHostTask,
    selectedVariant: WinAppVariant,
    identityDependencies: org.gradle.api.artifacts.Configuration,
    registry: WinAppSharedArtifactRegistry,
): TaskProvider<BuildWinRTAuthoringHostTask> {
    val dependencyShape = identityDependencies.dependencies
        .map { dependency ->
            when (dependency) {
                is ProjectDependency -> "project:${dependency.path}:${dependency.targetConfiguration.orEmpty()}"
                is ExternalModuleDependency -> "module:${dependency.group}:${dependency.name}:${dependency.version.orEmpty()}"
                else -> dependency.toString()
            }
        }
        .sorted()
    val toolchainHome = runCatching { sourceTask.javaHome.orNull.orEmpty() }.getOrDefault("")
    val key = winAppSharedArtifactKey(
        "authoring-host",
        listOf(
            "target=${normalizedWinAppTaskIdentity(selectedVariant.targetName)}",
            "compilation=${normalizedWinAppTaskIdentity(selectedVariant.compilationName)}",
            "runtimeIdentifier=${normalizedWinAppTaskIdentity(selectedVariant.runtimeIdentifier)}",
            "javaHome=${normalizedWinAppTaskIdentity(toolchainHome)}",
            "windowsSdk=${normalizedWinAppTaskIdentity(sourceTask.windowsSdkVersion.orNull.orEmpty())}",
            "dependencies=${dependencyShape.joinToString("|")}",
            "compilationTasks=${sourceTask.applicationCompilationTasks.get().sorted().joinToString(",")}",
        ),
    )
    return registry.authoringHostProducers.getOrPut(key) {
        val safeKey = key.replaceFirstChar(Char::uppercaseChar)
        project.tasks.register(
            "buildWinRTAuthoringHostShared$safeKey",
            BuildWinRTAuthoringHostTask::class.java,
        ) { task ->
            task.group = "kotlin-winrt"
            task.description = "Builds one shared authoring host for compatible WinApp variants."
            task.applicationCompilationTasks.set(sourceTask.applicationCompilationTasks)
            task.outputDirectory.set(
                project.layout.buildDirectory.dir("kotlin-winrt/shared-artifacts/authoring-host/$key/bin"),
            )
            task.generatedSourceDirectory.set(
                project.layout.buildDirectory.dir("kotlin-winrt/shared-artifacts/authoring-host/$key/src"),
            )
            task.authoredHostManifestFiles.from(sourceTask.authoredHostManifestFiles)
            task.dependencyIdentityFiles.from(sourceTask.dependencyIdentityFiles)
            task.javaHome.set(sourceTask.javaHome)
            task.runtimeIdentifier.set(sourceTask.runtimeIdentifier)
            task.windowsSdkVersion.set(sourceTask.windowsSdkVersion)
            task.windowsSdkRegistryRoots.set(sourceTask.windowsSdkRegistryRoots)
            task.materializeOnly.set(false)
        }
    }
}
