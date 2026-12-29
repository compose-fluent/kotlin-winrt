@file:OptIn(io.github.composefluent.winrt.runtime.InternalWinRTApi::class)

package io.github.composefluent.windows.toolkit.gradle

import org.gradle.api.Action
import org.gradle.api.Project
import org.gradle.api.Task
import org.gradle.api.file.Directory
import org.gradle.api.provider.Provider
import org.gradle.api.tasks.TaskProvider
import org.jetbrains.kotlin.gradle.dsl.KotlinMultiplatformExtension
import org.jetbrains.kotlin.gradle.plugin.mpp.KotlinNativeTarget
import org.jetbrains.kotlin.gradle.plugin.mpp.Executable
import java.util.Locale
import java.nio.file.Path
import org.jetbrains.kotlin.gradle.targets.jvm.KotlinJvmTarget

internal fun configureWinAppModel(
    project: Project,
    extension: WindowsExtension,
    windowsSdkRegistryRoots: Provider<List<String>>,
) {
    var configured = false
    extension.whenApplicationConfigured {
        if (configured) return@whenApplicationConfigured
        configured = true
        val application = extension.application
        val sharedArtifactRegistry = WinAppSharedArtifactRegistry()
        if (application.variants.isEmpty()) {
            configureDefaultWinAppVariants(
                project = project,
                extension = extension,
                windowsSdkRegistryRoots = windowsSdkRegistryRoots,
                sharedArtifactRegistry = sharedArtifactRegistry,
            )
        } else {
            application.bindRunTasks {
                throw org.gradle.api.GradleException("Configure runTask inside an application variant when declaring named applications.")
            }
            val aggregates = registerWinAppAggregateTasks(project, "named WinApp instances")
            val taskSuffixes = linkedSetOf<String>()
            application.variants.all { options ->
                val suffix = winAppTaskSuffix(options.name)
                require(taskSuffixes.add(suffix.lowercase(Locale.ROOT))) {
                    "Application variant '${options.name}' has a task name that collides with another variant."
                }
                val selectedVariant = project.provider {
                    resolveWinAppVariant(project, options).let { selected ->
                        selected.copy(id = "${options.name}--${selected.id}")
                    }
                }
                configureWinAppTasks(
                    project = project,
                    extension = extension,
                    windowsSdkRegistryRoots = windowsSdkRegistryRoots,
                    options = options,
                    selectedVariant = selectedVariant,
                    taskSuffix = suffix,
                    sharedArtifactRegistry = sharedArtifactRegistry,
                    bindRunTasks = true,
                    eagerJvmSelection = false,
                    observeVariantDependenciesImmediately = false,
                )
                aggregates.forEach { (name, aggregate) ->
                    aggregate.configure { it.dependsOn(project.tasks.named(name + suffix)) }
                }
            }
            project.afterEvaluate {
                val nativeOwners = linkedMapOf<String, String>()
                application.variants.forEach { options ->
                    val selected = resolveWinAppVariant(project, options)
                    if (selected.kind == WinAppVariantKind.MingwX64) {
                        val previous = nativeOwners.putIfAbsent(selected.id, options.name)
                        require(previous == null) {
                            "Application variants '$previous' and '${options.name}' select the same Native executable '${selected.id}'. " +
                                "Declare a separate executable for each application."
                        }
                    }
                }
                validateWinAppPackageOutputs(
                    project,
                    application.variants.map { options -> options.name to winAppTaskSuffix(options.name) },
                )
            }
        }
    }

}

private fun configureDefaultWinAppVariants(
    project: Project,
    extension: WindowsExtension,
    windowsSdkRegistryRoots: Provider<List<String>>,
    sharedArtifactRegistry: WinAppSharedArtifactRegistry,
) {
    val application = extension.application
    application.variants.whenObjectAdded {
        throw org.gradle.api.GradleException("Declare named applications in the first windows.application block.")
    }
    val aggregates = registerWinAppAggregateTasks(project, "Kotlin target variants")
    val registeredVariants = linkedMapOf<String, Pair<String, String>>()
    val taskSuffixOwners = linkedMapOf<String, String>()

    fun registerVariant(variant: WinAppVariant, eagerJvmSelection: Boolean) {
        if (!variant.isDefaultApplicationVariant) return
        val variantKey = variant.id.lowercase(Locale.ROOT)
        if (variantKey in registeredVariants) return
        val suffix = winAppTaskSuffix(variant)
        val previous = taskSuffixOwners.putIfAbsent(suffix.lowercase(Locale.ROOT), variant.id)
        require(previous == null) {
            "Kotlin application variants '$previous' and '${variant.id}' produce the same task suffix '$suffix'."
        }
        registeredVariants[variantKey] = variant.id to suffix
        configureWinAppTasks(
            project = project,
            extension = extension,
            windowsSdkRegistryRoots = windowsSdkRegistryRoots,
            options = application,
            selectedVariant = project.provider { variant },
            taskSuffix = suffix,
            sharedArtifactRegistry = sharedArtifactRegistry,
            integrateDefaultJvmLifecycle =
                project.extensions.findByType(KotlinMultiplatformExtension::class.java) == null,
            bindRunTasks = false,
            eagerJvmSelection = eagerJvmSelection,
            observeVariantDependenciesImmediately = true,
        )
        aggregates.forEach { (name, aggregate) ->
            aggregate.configure { it.dependsOn(project.tasks.named(name + suffix)) }
        }
    }

    fun registerDiscoveredVariants() {
        defaultWinAppVariants(project).forEach { variant ->
            registerVariant(variant, eagerJvmSelection = true)
        }
    }

    registerDiscoveredVariants()
    project.plugins.withId("org.jetbrains.kotlin.multiplatform") {
        val kotlin = project.extensions.getByType(KotlinMultiplatformExtension::class.java)
        kotlin.targets.withType(KotlinJvmTarget::class.java).all { target ->
            target.compilations.all { compilation ->
                registerVariant(
                    jvmWinAppVariant(target, compilation),
                    eagerJvmSelection = false,
                )
            }
        }
        kotlin.targets.withType(KotlinNativeTarget::class.java).all { target ->
            if (target.isMingwX64Target()) {
                target.binaries.withType(Executable::class.java).all { executable ->
                    registerVariant(
                        mingwWinAppVariant(target, executable),
                        eagerJvmSelection = false,
                    )
                }
            }
        }
    }
    application.bindRunTasks { registration ->
        registerDiscoveredVariants()
        val jvmVariants = defaultWinAppVariants(project)
            .filter { variant -> variant.kind == WinAppVariantKind.Jvm }
        require(jvmVariants.size == 1) {
            "A custom JVM run task requires exactly one matching JVM target variant. " +
                "Use a named application or run the generated runWinAppHost<Target><Compilation> task."
        }
        val hostTask = project.tasks.named(
            "buildWinAppHost${winAppTaskSuffix(jvmVariants.single())}",
            BuildWinAppHostTask::class.java,
        )
        project.registerWinAppHostRunTask(registration.name, hostTask, registration.action)
    }
    project.afterEvaluate {
        require(registeredVariants.isNotEmpty()) {
            "No supported Kotlin/WinApp variant was found. " +
                "Declare a Kotlin/JVM target or a mingwX64 executable before configuring windows.application."
        }
        validateWinAppPackageOutputs(
            project,
            registeredVariants.values,
        )
    }
}

private fun registerWinAppAggregateTasks(
    project: Project,
    scope: String,
): Map<String, TaskProvider<Task>> =
    WIN_APP_TASK_NAMES.associateWith { name ->
        project.tasks.register(name) { task ->
            task.group = winAppTaskGroup(name)
            task.description = "Runs $name for all $scope."
        }
    }

private fun winAppTaskGroup(name: String): String = when (name) {
    "generateWinAppIdentity",
    "buildWinRTAuthoringHost",
    "resolveWinRTRuntimeNuGetPackages",
    -> "kotlin-winrt"
    else -> "windows-package"
}

private fun validateWinAppPackageOutputs(
    project: Project,
    taskOwners: Iterable<Pair<String, String>>,
) {
    val outputOwners = linkedMapOf<Path, String>()
    taskOwners.forEach { (owner, suffix) ->
        val outputs = listOf(
            project.tasks.named("packageWinApp$suffix", PackageWinAppTask::class.java).get().outputFile,
            project.tasks.named("signWinAppPackage$suffix", SignWinAppPackageTask::class.java).get().outputFile,
        )
        outputs.forEach { output ->
            output.orNull?.asFile?.toPath()?.toAbsolutePath()?.normalize()?.let { path ->
                val key = Path.of(path.toString().lowercase(Locale.ROOT))
                val previous = outputOwners.putIfAbsent(key, owner)
                require(previous == null) {
                    "Application variants '$previous' and '$owner' share package output $path."
                }
            }
        }
    }
}

private val WIN_APP_TASK_NAMES = listOf(
    "generateWinAppIdentity",
    "buildWinRTAuthoringHost",
    "resolveWinRTRuntimeNuGetPackages",
    "stageWindowsPackageRuntimeAssets",
    "prepareWinAppJvmRuntimeImage",
    "generateWinAppMingwEntry",
    "stageWinAppPackage",
    "buildWinAppHost",
    "runWinAppHost",
    "packageWinApp",
    "verifyWinAppPackage",
    "signWinAppPackage",
    "installWinAppPackage",
) + WinAppPackagingFormat.entries.flatMap { format ->
    (if (format.packageType == WindowsPackageType.Packaged) {
        listOf("packageWinApp", "verifyWinAppPackage", "signWinAppPackage", "installWinAppPackage")
    } else {
        listOf("packageWinApp")
    }).map { it + format.name }
}

internal fun Project.winAppDeployments(variant: Provider<String>): Provider<Directory> =
    layout.buildDirectory.dir(variant.map { "kotlin-winrt/deployments/${it.toSafeDirectoryName()}" })

internal fun Project.registerWinAppHostRunTask(
    name: String,
    applicationHostTask: TaskProvider<BuildWinAppHostTask>,
    configure: Action<in RunWinAppHostTask>,
): TaskProvider<RunWinAppHostTask> {
    val applicationHostExecutable = applicationHostTask.flatMap { task ->
        task.outputDirectory.file(task.executableBaseName.map { executableBaseName -> "$executableBaseName.exe" })
    }
    return tasks.register(
        name,
        RunWinAppHostTask::class.java,
        Action<RunWinAppHostTask> { task ->
            task.group = "application"
            task.description = "Runs the native Kotlin/WinRT JVM application host."
            task.hostExecutable.set(applicationHostExecutable)
            task.workingDirectory.set(applicationHostTask.flatMap { it.outputDirectory })
            task.developmentBuildTask.set(applicationHostTask.name)
            val deployments = winAppDeployments(applicationHostTask.flatMap { it.applicationVariant })
            task.deploymentDirectory.set(deployments.zip(task.designPreview) { root, preview ->
                root.dir(if (preview) "preview/Unpackaged" else "run/Unpackaged")
            })
            task.previewHostExecutable.set(deployments.zip(applicationHostExecutable) { root, executable ->
                root.file("preview/Unpackaged/${executable.asFile.name}")
            })
            task.supportsXamlHotReload.set(applicationHostTask.flatMap { it.packageType }.map { it == WindowsPackageType.None.name })
            task.dependsOn(applicationHostTask)
            task.onlyIf {
                System.getProperty("os.name").contains("Windows", ignoreCase = true)
            }
            configure.execute(task)
        },
    )
}
