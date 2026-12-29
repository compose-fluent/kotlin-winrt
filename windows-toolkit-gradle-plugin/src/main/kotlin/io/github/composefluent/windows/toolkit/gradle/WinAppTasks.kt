@file:OptIn(io.github.composefluent.winrt.runtime.InternalWinRTApi::class)

package io.github.composefluent.windows.toolkit.gradle

import io.github.composefluent.winrt.runtime.WinAppPackageIdentity
import io.github.composefluent.winrt.runtime.WindowsAppSdkDeploymentMode
import org.gradle.api.Action
import org.gradle.api.Project
import org.gradle.api.Task
import org.gradle.api.artifacts.ComponentMetadataDetails
import org.gradle.api.attributes.Attribute
import org.gradle.api.attributes.Usage
import org.gradle.api.distribution.DistributionContainer
import org.gradle.api.file.CopySpec
import org.gradle.api.file.Directory
import org.gradle.api.plugins.JavaApplication
import org.gradle.api.file.RegularFile
import org.gradle.api.provider.Provider
import org.gradle.api.tasks.Copy
import org.gradle.api.tasks.SourceSetContainer
import org.gradle.api.tasks.JavaExec
import org.gradle.api.tasks.TaskProvider
import org.jetbrains.kotlin.gradle.dsl.KotlinMultiplatformExtension
import org.jetbrains.kotlin.gradle.plugin.mpp.KotlinNativeTarget
import java.io.File
import java.util.Locale
import java.nio.file.Path
import org.gradle.jvm.tasks.Jar

internal fun configureWinAppTasks(
    project: Project,
    extension: WindowsExtension,
    windowsSdkRegistryRoots: Provider<List<String>>,
    options: WinAppOptions,
    selectedVariant: Provider<WinAppVariant>,
    taskSuffix: String,
    sharedArtifactRegistry: WinAppSharedArtifactRegistry,
    integrateDefaultJvmLifecycle: Boolean = false,
    bindRunTasks: Boolean,
    eagerJvmSelection: Boolean,
    observeVariantDependenciesImmediately: Boolean,
) {
    fun taskName(base: String): String = base + taskSuffix
    val executableBaseName = options.executableBaseName.map(::validateWinAppExecutableBaseName)
    val namedOutputPath = "/variant-$taskSuffix"
    val configurationSuffix = "Application$taskSuffix"
    val identityConfigurationName = KOTLIN_WINRT_IDENTITY_CONFIGURATION + configurationSuffix
    val resourceConfigurationName = KOTLIN_APPX_RESOURCES_CONFIGURATION + configurationSuffix
    if (project.configurations.findByName(identityConfigurationName) != null) {
        return
    }
    val unpackagedMode = options.packageType.map { it == WindowsPackageType.None }
    val variantName = selectedVariant.map { it.id.toSafeDirectoryName() }
    val packages = project.layout.buildDirectory.dir("kotlin-winrt/packages")
    val loosePackages = packages.zip(variantName) { root, variant -> root.dir("$variant/loose") }
    val deployments = project.winAppDeployments(selectedVariant.map { it.id })
    val intermediates = project.layout.buildDirectory.dir(variantName.map { "kotlin-winrt/intermediates/$it" })
    fun formatIntermediates(format: WinAppPackagingFormat?) =
        if (format == null) intermediates else intermediates.map { it.dir(format.directoryName) }
    val identityDependencies = project.configurations.create(
        identityConfigurationName,
        Action { configuration ->
            configuration.isCanBeConsumed = false
            configuration.isCanBeResolved = true
            configuration.attributes.attribute(KOTLIN_WINRT_IDENTITY_PURPOSE_ATTRIBUTE, "packaging")
            configuration.attributes.attribute(
                Usage.USAGE_ATTRIBUTE,
                project.objects.named(Usage::class.java, KOTLIN_WINRT_IDENTITY_USAGE),
            )
        },
    )
    val dependencyIdentityFiles = kotlinWinRTIdentityFiles(project, identityDependencies)
    val projectionIdentityDependencies = project.configurations.create("${identityConfigurationName}Projection") {
        it.isCanBeConsumed = false
        it.isCanBeResolved = true
        it.attributes.attribute(Usage.USAGE_ATTRIBUTE, project.objects.named(Usage::class.java, KOTLIN_WINRT_IDENTITY_USAGE))
        it.attributes.attribute(KOTLIN_WINRT_IDENTITY_PURPOSE_ATTRIBUTE, "projection")
    }
    val projectionIdentityFiles = kotlinWinRTIdentityFiles(project, projectionIdentityDependencies)
    val dependencyAppxResources = project.configurations.maybeCreate(resourceConfigurationName).apply {
        isCanBeConsumed = false
        isCanBeResolved = true
        attributes.attribute(Usage.USAGE_ATTRIBUTE, project.objects.named(Usage::class.java, KOTLIN_APPX_RESOURCES_USAGE))
    }
    listOf(identityDependencies, projectionIdentityDependencies).forEach { configuration ->
        configureWinRTIdentityProjectDependencies(
            project, configuration, includeExternalModules = true,
            selectedVariant = selectedVariant.takeIf {
                project.extensions.findByType(KotlinMultiplatformExtension::class.java) != null
            },
            observeSelectedVariantImmediately = observeVariantDependenciesImmediately,
        )
    }
    configureAppxResourceDependencies(project, dependencyAppxResources, selectedVariant)
    val appxResourceVariantRegistry = AppxResourceVariantRegistry()
    project.dependencies.components.all(Action<ComponentMetadataDetails> { metadata ->
        metadata.allVariants { variant ->
            variant.attributes { attributes ->
                if (isAppxResourceUsage(attributes.getAttribute(Usage.USAGE_ATTRIBUTE)?.name)) {
                    appxResourceVariantRegistry.observeModule(metadata.id.group, metadata.id.name)
                }
            }
        }
    })
    val dependencyAppxResourceView = project.configurations
        .getByName(resourceConfigurationName)
        .incoming
        .artifactView { view ->
            // Ordinary source dependencies do not publish this optional capability. The view is
            // lenient only so those dependencies can remain absent; the provider below turns any
            // failure for a component that actually publishes a WinRT resource variant into a
            // hard error before the files reach package staging.
            view.isLenient = true
            view.attributes.attribute(
                Usage.USAGE_ATTRIBUTE,
                project.objects.named(Usage::class.java, KOTLIN_APPX_RESOURCES_USAGE),
            )
            view.attributes.attributeProvider(
                KOTLIN_APPX_RESOURCE_TARGET_ATTRIBUTE,
                selectedVariant.map { variant -> variant.appxResourceTargetIdentity() },
            )
        }
    val dependencyAppxResourceArchives = project.configurations
        .getByName(resourceConfigurationName)
        .let {
            project.files(project.provider {
                discoverAppxResourceVariants(project, it, appxResourceVariantRegistry)
                val artifacts = dependencyAppxResourceView.artifacts
                validateAppxResourceVariantResolution(
                    configuration = it,
                    failures = artifacts.failures,
                    resolvedArtifacts = artifacts.artifacts,
                    requestedTarget = selectedVariant.get().appxResourceTargetIdentity(),
                    resourceVariantRegistry = appxResourceVariantRegistry,
                )
                artifacts.artifactFiles.files
            })
        }
    dependencyAppxResourceArchives.builtBy(dependencyAppxResourceView.files)
    // Attribute the optional resource graph only after the final application variant is known.
    // KMP producers only expose target-specific artifacts. A generic artifact is reserved for
    // a genuinely target-independent Java/JVM producer.
    project.afterEvaluate {
        dependencyAppxResources.attributes.attribute(
            KOTLIN_APPX_RESOURCE_TARGET_ATTRIBUTE,
            selectedVariant.get().appxResourceTargetIdentity(),
        )
    }
    val hasMingwReleaseExecutable = selectedVariant.map { variant ->
        variant.kind == WinAppVariantKind.MingwX64
    }
    val appxResourceTargetSourceSetNames = project.provider {
        listOf(selectedVariant.get().sourceSetName)
    }
    val appxResourceRoots = project.provider {
        appxResourceRoots(project, appxResourceTargetSourceSetNames.get())
    }
    val defaultAppxManifestFiles = project.provider {
        if (options.appxManifestFiles.files.isNotEmpty()) {
            emptyList<File>()
        } else {
            findAppxManifest(collectAppxResourceInputs(appxResourceRoots.get()))
                ?.let(::listOf)
                .orEmpty()
        }
    }
    val defaultAppxResourceFiles = project.provider {
        appxResourceFiles(appxResourceRoots.get()).map { path -> path.toFile() }
    }
    val restoreWinAppDependenciesTask = project.tasks.named(
        "restoreWinAppDependencies",
        RestoreWinAppDependenciesTask::class.java,
    )
    val winAppCliCacheDirectory = project.layout.dir(project.provider {
        project.gradle.gradleUserHomeDir.resolve("caches/kotlin-winrt/winapp-cli")
    })
    val sdkLock = restoreWinAppDependenciesTask.flatMap { it.winmdLockFile }
    fun configureWinAppSdkTools(tools: WinAppSdkTools, lock: Provider<RegularFile>? = sdkLock) {
        tools.executable.set(extension.winAppCliExecutable)
        if (lock != null) tools.restoreLockFiles.from(lock)
        tools.cliCacheDirectory.set(winAppCliCacheDirectory)
        tools.offline.set(project.gradle.startParameter.isOffline)
    }
    fun defaultProjectPriFiles(vararg patterns: String) = project.provider {
        if (options.enableDefaultProjectPriResources.get()) {
            project.fileTree(project.projectDir) { spec ->
                spec.include(*patterns)
                spec.exclude(".gradle/**", "build/**", "**/.gradle/**", "**/build/**", "**/appxResources/**")
            }
        } else {
            project.files()
        }
    }
    fun configureProjectPri(task: ProjectPriInputs) {
        task.generateProjectPri.set(options.generateProjectPri)
        task.makePriExecutable.set(options.makePriExecutable)
        task.projectPriIndexName.set(options.projectPriIndexName.orElse(""))
        task.projectPriFallbackIndexName.set(project.name)
        task.projectPriInitialPath.set(options.projectPriInitialPath)
        task.projectPriDefaultLanguage.set(options.projectPriDefaultLanguage)
        task.projectPriDefaultQualifiers.set(options.projectPriDefaultQualifiers)
        task.enableDefaultProjectPriResources.set(options.enableDefaultProjectPriResources)
        task.defaultProjectPriResourceRoot.set(project.layout.projectDirectory)
        task.defaultProjectPriResourceFiles.from(defaultProjectPriFiles("**/*.resw"))
        task.defaultProjectPriLayoutFiles.from(defaultProjectPriFiles("**/*.xaml", "**/*.xbf"))
        task.defaultProjectPriContentFiles.from(
            defaultProjectPriFiles("**/*.png", "**/*.bmp", "**/*.jpg", "**/*.dds", "**/*.tif", "**/*.tga", "**/*.gif"),
        )
        task.appxManifestFiles.from(options.appxManifestFiles, defaultAppxManifestFiles)
        task.projectPriResourceFiles.from(options.projectPriResourceFiles)
        task.projectPriLayoutFiles.from(options.projectPriLayoutFiles)
        task.projectPriContentFiles.from(options.projectPriContentFiles)
        task.projectPriEmbedFiles.from(options.projectPriEmbedFiles)
        task.projectPriTargetPaths.set(options.projectPriTargetPaths)
        task.projectPriExcludedFromBuildPaths.set(options.projectPriExcludedFromBuildPaths)
    }
    fun configureWinAppHostDevTools(task: RunWinAppHostTask) {
        task.devTools.convention(options.devTools)
        task.winAppCliExecutable.set(extension.winAppCliExecutable)
        task.winAppCliCacheDirectory.set(winAppCliCacheDirectory)
        task.winAppCliOffline.set(project.gradle.startParameter.isOffline)
    }
    val resolvedWindowsAppSdkDeployment = project.provider {
        val packageSpecs = allNuGetPackageSpecs(extension.packageReferences) +
            dependencyIdentityFiles.files.flatMap(::readNuGetPackages)
        val deployment = resolveWindowsAppSdkDeployment(
            requested = options.windowsAppSdkDeployment.get(),
            packageSpecs = packageSpecs,
            frameworkDependentAvailable = frameworkDependentDeploymentAvailable(
                restoreEnabled = extension.restoreNuGetPackages.get(),
                explicitRuntimeAssets = extension.runtimeAssets.get().map { project.file(it).toPath() },
            ),
        )
        validateWindowsApplicationModel(options.applicationModel.get(), options.packageType.get(),
            deployment, extension.xaml.framework.get(), options.jvmRuntimeMode.get())
        deployment
    }
    project.tasks.named("generateWinAppConfiguration", GenerateWinAppConfigurationTask::class.java).configure { task ->
        task.dependencyIdentityFiles.from(projectionIdentityFiles)
    }
    restoreWinAppDependenciesTask.configure { task ->
        task.dependencyIdentityFiles.from(projectionIdentityFiles)
        configureWinAppRestoreInputFiles(project, task, extension.packageReferences)
    }
    project.tasks.named("prepareWinRTProjectionMetadata", GenerateWinRTProjectionsTask::class.java).configure { task ->
        task.dependencyIdentityFiles.from(projectionIdentityFiles)
    }
    project.tasks.named("generateWinRTProjections", GenerateWinRTProjectionsTask::class.java).configure { task ->
        task.dependencyIdentityFiles.from(projectionIdentityFiles)
    }
    project.tasks.named("generateWinRTNativeAuthoring", GenerateWinRTProjectionsTask::class.java).configure {
        it.dependencyIdentityFiles.from(projectionIdentityFiles)
    }
    project.tasks.named("mergeWinRTCompilerSupport", MergeWinRTCompilerSupportTask::class.java).configure { task ->
        task.dependencyIdentityFiles.from(projectionIdentityFiles)
    }
    project.tasks.named("mergeWinRTNativeCompilerSupport", MergeWinRTCompilerSupportTask::class.java).configure {
        it.dependencyIdentityFiles.from(projectionIdentityFiles)
    }
    project.tasks.withType(GenerateWinRTCompilerAuthoredTypeDetailsTask::class.java).configureEach { task ->
        task.dependencyIdentityFiles.from(projectionIdentityFiles)
    }
    val applicationIdentityTask = project.tasks.register(
        taskName("generateWinAppIdentity"),
        GenerateWinAppIdentityTask::class.java,
        Action<GenerateWinAppIdentityTask> { task ->
            task.group = "windows-package"
            task.description = "Aggregates WinRT projection and NuGet identity metadata for downstream application packaging."
            task.outputFile.set(project.layout.buildDirectory.file("generated/kotlin-winrt/identity$namedOutputPath/kotlin-winrt-application.json"))
            task.metadataInputs.set(extension.metadataInputs)
            task.includeNamespaces.set(extension.includeNamespaces)
            task.includeTypes.set(extension.includeTypes)
            task.excludeNamespaces.set(extension.excludeNamespaces)
            task.excludeTypes.set(extension.excludeTypes)
            task.additionExcludeNamespaces.set(extension.additionExcludeNamespaces)
            task.windowsSdkVersion.set(extension.windowsSdkVersion)
            task.includeWindowsSdkExtensions.set(extension.includeWindowsSdkExtensions)
            task.nugetPackages.set(
                project.provider {
                    allNuGetPackageSpecs(extension.packageReferences)
                },
            )
            task.runtimeAssets.set(extension.runtimeAssets)
            task.dependencyIdentityFiles.from(dependencyIdentityFiles)
        },
    )
    val buildAuthoringHostTask = project.tasks.register(
        taskName("buildWinRTAuthoringHost"),
        BuildWinRTAuthoringHostTask::class.java,
        Action<BuildWinRTAuthoringHostTask> { task ->
            task.group = "kotlin-winrt"
            task.applicationCompilationTasks.set(selectedVariant.map { it.compilationTaskNames(project) })
            task.description = "Builds reference-aligned native JVM host DLLs for authored WinRT activation."
            task.outputDirectory.set(
                project.layout.buildDirectory.dir(
                    project.provider {
                        "kotlin-winrt/authoring-host/${selectedVariant.get().id.toSafeDirectoryName()}/bin"
                    },
                ),
            )
            task.generatedSourceDirectory.set(
                project.layout.buildDirectory.dir(
                    project.provider {
                        "kotlin-winrt/authoring-host/${selectedVariant.get().id.toSafeDirectoryName()}/src"
                    },
                ),
            )
            task.runtimeIdentifier.set(selectedVariant.map { variant -> variant.runtimeIdentifier })
            task.javaHome.set(configuredJvmToolchainHome(project, options))
            task.windowsSdkVersion.set(extension.windowsSdkVersion.orElse(""))
            task.windowsSdkRegistryRoots.set(windowsSdkRegistryRoots)
            task.commandWorkingDirectory.set(project.layout.projectDirectory)
            task.dependencyIdentityFiles.from(dependencyIdentityFiles)
            task.onlyIf {
                // A release mingw executable is self-contained native output; building the JVM
                // authoring host would require MSVC/clang-cl and would only pollute its package.
                !hasMingwReleaseExecutable.get()
            }
        },
    )
    // With configure-on-demand Gradle can traverse this project's task graph
    // before the build-wide projectsEvaluated event. Wire the producer when
    // this project finishes evaluation, before its materializer is scheduled.
    project.afterEvaluate {
        if (selectedVariant.get().kind != WinAppVariantKind.Jvm) return@afterEvaluate
        val variantHostTask = buildAuthoringHostTask.get()
        val sharedProducer = registerSharedAuthoringHostProducer(
            project = project,
            sourceTask = variantHostTask,
            selectedVariant = selectedVariant.get(),
            identityDependencies = identityDependencies,
            registry = sharedArtifactRegistry,
        )
        buildAuthoringHostTask.configure { task ->
            task.materializeOnly.set(true)
            task.sourceDirectory.set(sharedProducer.flatMap { it.outputDirectory })
            task.sourceGeneratedDirectory.set(sharedProducer.flatMap { it.generatedSourceDirectory })
            task.dependsOn(sharedProducer)
        }
    }
    val resolveRuntimeNuGetPackagesTask = project.tasks.register(
        taskName("resolveWinRTRuntimeNuGetPackages"),
        ResolveWinRTRuntimeNuGetPackagesTask::class.java,
        Action<ResolveWinRTRuntimeNuGetPackagesTask> { task ->
            task.group = "kotlin-winrt"
            task.description = "Resolves WinRT NuGet runtime package roots for application asset staging."
            task.outputFile.set(
                project.layout.buildDirectory.file(
                    "generated/kotlin-winrt/runtime-nuget-packages$namedOutputPath/kotlin-winrt-runtime-nuget-packages.json",
                ),
            )
            task.nugetPackages.set(
                project.provider {
                    allNuGetPackageSpecs(extension.packageReferences)
                },
            )
            task.dependencyIdentityFiles.from(dependencyIdentityFiles)
            task.winAppRestoreLockFiles.from(restoreWinAppDependenciesTask.flatMap { it.winmdLockFile })
        },
    )
    fun registerRuntimeAssets(format: WinAppPackagingFormat? = null) = project.tasks.register(
        taskName("stageWindowsPackageRuntimeAssets" + format?.name.orEmpty()),
        StageWindowsPackageRuntimeAssetsTask::class.java,
        Action<StageWindowsPackageRuntimeAssetsTask> { task ->
            task.xamlFramework.set(extension.xaml.framework)
            task.group = "windows-package"
            task.applicationCompilationTasks.set(selectedVariant.map { it.compilationTaskNames(project) })
            task.description = "Stages WinRT NuGet runtime and resource assets for application execution."
            task.outputDirectory.set(formatIntermediates(format).map { it.dir("runtime-assets") })
            task.nugetPackages.set(
                project.provider {
                    allNuGetPackageSpecs(extension.packageReferences)
                },
            )
            task.runtimeAssets.set(extension.runtimeAssets)
            task.runtimeAssetFiles.from(extension.runtimeAssets)
            task.resolvedNuGetPackageManifestFiles.from(resolveRuntimeNuGetPackagesTask.flatMap { it.outputFile })
            task.winAppRuntimeAssetDirectories.from(
                restoreWinAppDependenciesTask.flatMap { restore -> restore.winAppDirectory }.map { directory ->
                    directory.dir("bin")
                },
            )
            task.winAppRestoreLockFiles.from(restoreWinAppDependenciesTask.flatMap { restore -> restore.winmdLockFile })
            task.includeFrameworkRuntimeAssets.set(project.provider {
                if (format != null) return@provider format.deployment == WindowsAppSdkDeployment.SelfContained
                if (options.applicationModel.get() == WindowsApplicationModel.Desktop) {
                    // The SDK BootstrapCommon/UndockedRegFreeWinRTCommon targets choose
                    // the package graph OR app-local framework DLLs. Mixing both loads
                    // CoreMessaging twice, or shadows framework activation with local
                    // DLL registrations in a JVM host's executable manifest.
                    val requested = options.windowsAppSdkDeployment.get()
                    val deployment = if (requested == WindowsAppSdkDeployment.Auto) resolvedWindowsAppSdkDeployment.get() else requested
                    return@provider deployment == WindowsAppSdkDeployment.SelfContained
                }
                val outputFile = options.packageOutputFile.orNull?.asFile
                resolvedWindowsAppSdkDeployment.get() == WindowsAppSdkDeployment.SelfContained ||
                    options.packageType.get() != WindowsPackageType.Packaged ||
                    !options.generatePackage.get() ||
                    options.makeAppxExecutable.get().isNotBlank() ||
                    outputFile?.name?.endsWith(".appx", ignoreCase = true) == true
            })
            task.includeJvmAuthoringArtifacts.set(hasMingwReleaseExecutable.map { hasNativeExecutable -> !hasNativeExecutable })
            task.runtimeIdentifier.set(selectedVariant.map { variant -> variant.runtimeIdentifier })
            configureProjectPri(task)
            configureWinAppSdkTools(task.winAppSdkTools)
            task.resolvedNuGetPackageManifestFiles.from(resolveRuntimeNuGetPackagesTask.flatMap { it.outputFile })
            task.winAppRestoreLockFiles.from(restoreWinAppDependenciesTask.flatMap { it.winmdLockFile })
            task.windowsSdkVersion.set(project.provider { extension.windowsSdkVersion.orNull.orEmpty() })
            task.windowsSdkRegistryRoots.set(windowsSdkRegistryRoots)
            task.executableBaseName.set(executableBaseName)
            task.dependencyIdentityFiles.from(dependencyIdentityFiles)
            task.authoredHostDllFiles.from(project.fileTree(buildAuthoringHostTask.flatMap { it.outputDirectory }) { spec ->
                spec.include("*.dll")
            })
            // Native staging gets its local metadata from the selected compilation's
            // validation task. Rendering the JVM projection adds no package inputs.
            task.dependsOn(hasMingwReleaseExecutable.map { native ->
                if (native) emptyList() else listOf("generateWinRTProjections")
            })
            task.dependsOn(buildAuthoringHostTask)
            task.dependsOn(resolveRuntimeNuGetPackagesTask)
            task.dependsOn(restoreWinAppDependenciesTask)
        },
    )
    val stageRuntimeAssetsTask = registerRuntimeAssets()
    val prepareJvmRuntimeImageTask = project.tasks.register(
        taskName("prepareWinAppJvmRuntimeImage"),
        PrepareWinAppJvmRuntimeImageTask::class.java,
        Action<PrepareWinAppJvmRuntimeImageTask> { task ->
            task.group = "windows-package"
            task.description = "Prepares the bundled JVM runtime image for the selected WinApp variant."
            task.runtimeMode.set(options.jvmRuntimeMode.map { it.name })
            task.javaHome.set(configuredJvmToolchainHome(project, options))
            task.expectedJavaMajor.set(options.jvmToolchainVersion)
            task.runtimeIdentifier.set(selectedVariant.map { variant -> variant.runtimeIdentifier })
            task.sourceImage.set(options.jvmRuntimeImage)
            task.modules.set(options.jvmRuntimeModules)
            task.outputDirectory.set(intermediates.map { it.dir("jvm-runtime") })
            task.onlyIf {
                selectedVariant.get().kind == WinAppVariantKind.Jvm &&
                    task.runtimeMode.get() == WinAppJvmRuntimeMode.Bundled.name
            }
        },
    )
    val sharedJvmRuntimeImageProducer = registerSharedJvmRuntimeImageProducer(
        project = project,
        options = options,
        runtimeIdentifier = currentWindowsRuntimeIdentifier(),
        registry = sharedArtifactRegistry,
    )
    prepareJvmRuntimeImageTask.configure { task ->
        task.sourceImage.set(sharedJvmRuntimeImageProducer.flatMap { it.outputDirectory })
        task.dependsOn(sharedJvmRuntimeImageProducer)
    }
    val mingwApplicationEntryTask = project.tasks.register(
        taskName("generateWinAppMingwEntry"),
        GenerateWinAppMingwEntryTask::class.java,
        Action<GenerateWinAppMingwEntryTask> { task ->
            task.group = "windows-package"
            task.description = "Generates the Kotlin/Native mingw application entry wrapper with WinUI bootstrap."
            task.outputDirectory.set(
                project.provider {
                    project.layout.buildDirectory.dir(
                        "generated/kotlin-winrt-application-entry/${selectedVariant.get().id.toSafeDirectoryName()}/src/kotlin",
                    ).get()
                },
            )
            task.entryPointFunctionName.set("main$taskSuffix")
            task.mainClass.set(options.mainClass)
            task.xamlPreviewHost.set(project.provider {
                val header = project.tasks.named("generateWinRTXamlApplicationHeader", GenerateWinUIXamlApplicationHeaderTask::class.java).get()
                header.previewHost.get() && header.emitSources.get()
            })
        },
    )
    val visualAssets = project.tasks.register(taskName("generateWinAppVisualAssets"), GenerateWinAppVisualAssetsTask::class.java) { task ->
        task.group = "windows-package"
        task.description = "Renders package images and a launcher icon from the application's artwork."
        task.sourceImage.set(options.visualAssetSource)
        task.lightImage.set(options.lightVisualAssetSource)
        task.manifests.from(options.appxManifestFiles, defaultAppxManifestFiles)
        configureWinAppSdkTools(task.winAppCli, lock = null)
        val base = intermediates.map { it.dir("visual-assets") }
        task.outputDirectory.set(base.map { it.dir("payload") })
        task.launcherIconFile.set(base.map { it.file("launcher.ico") })
    }
    val generatedVisualAssets = options.visualAssetSource.flatMap { visualAssets.flatMap { it.outputDirectory } }
    val effectiveLauncherIcon = options.launcherIcon.orElse(options.visualAssetSource.flatMap { visualAssets.flatMap { it.launcherIconFile } })
    fun registerApplicationPackageStage(
        baseName: String,
        format: WinAppPackagingFormat? = null,
        runtimeAssets: TaskProvider<StageWindowsPackageRuntimeAssetsTask> = stageRuntimeAssetsTask,
    ) = project.tasks.register(
        taskName(baseName),
        StageWinAppPackageTask::class.java,
        Action<StageWinAppPackageTask> { task ->
            task.group = "windows-package"
            task.description = "Stages WinApp package resources and generates the application PRI."
            task.runtimeAssetsDirectory.set(runtimeAssets.flatMap { it.outputDirectory })
            task.packageIdentity.set(project.provider {
                (format?.packageType ?: options.packageType.get()).hostPackageIdentity()
            })
            task.windowsAppSdkDeployment.set(project.provider {
                WindowsAppSdkDeploymentMode.valueOf((format?.deployment ?: resolvedWindowsAppSdkDeployment.get()).name)
            })
            task.applicationModel.set(options.applicationModel)
            task.xamlFramework.set(extension.xaml.framework)
            val packageInput = formatIntermediates(format).map { it.dir("package") }
            task.outputDirectory.set(when (format?.packageType) {
                WindowsPackageType.None -> loosePackages.map { it.dir(format.directoryName) }
                WindowsPackageType.Packaged -> packageInput
                null -> selectedVariant.zip(unpackagedMode) { variant, loose -> loose && variant.kind == WinAppVariantKind.MingwX64 }
                    .flatMap { loose -> if (loose) loosePackages.map { it.dir("default") } else packageInput }
            })
            task.applicationVariant.set(selectedVariant.map { it.id })
            task.resourceResolutionReport.set(formatIntermediates(format).map { it.file("appx-resource-resolution.json") })
            configureProjectPri(task)
            task.minWindowsVersion.set(options.minWindowsVersion.orElse(""))
            task.maxVersionTested.set(options.maxVersionTested.orElse(""))
            task.resolvedNuGetPackageManifestFiles.from(resolveRuntimeNuGetPackagesTask.flatMap { it.outputFile })
            task.packagePayloadFiles.from(options.packagePayloadFiles)
            task.defaultAppxResourceRoots.set(
                appxResourceRoots.map { roots -> roots.map(Path::toString) },
            )
            task.defaultAppxResourceRoots.addAll(generatedVisualAssets.map { listOf(it.asFile.absolutePath) }.orElse(emptyList()))
            task.defaultAppxResourceFiles.from(generatedVisualAssets.map { it.asFileTree }.orElse(project.files().asFileTree))
            task.defaultAppxResourceFiles.from(defaultAppxResourceFiles)
            task.appxResourceArchives.from(dependencyAppxResourceArchives)
            configureWinAppSdkTools(task.winAppSdkTools)
            task.windowsSdkVersion.set(project.provider { extension.windowsSdkVersion.orNull.orEmpty() })
            task.windowsSdkRegistryRoots.set(windowsSdkRegistryRoots)
            task.runtimeIdentifier.set(selectedVariant.map { variant -> variant.runtimeIdentifier })
            task.includeFrameworkPackageDependencies.set(project.provider {
                // UWP component frameworks (for example WinUI 2's Microsoft.UI.Xaml.2.8)
                // belong to the AppX package graph even though UWP uses no Windows App SDK.
                // Desktop Windows App SDK frameworks still follow its deployment selection.
                (format?.packageType ?: options.packageType.get()) == WindowsPackageType.Packaged &&
                    (options.applicationModel.get() == WindowsApplicationModel.UWP ||
                        (format?.deployment ?: resolvedWindowsAppSdkDeployment.get()) == WindowsAppSdkDeployment.FrameworkDependent)
            })
            task.executableBaseName.set(executableBaseName)
            task.rewriteApplicationExecutable.set(true)
            task.deferredManifestPayloadPaths.set(
                hasMingwReleaseExecutable.zip(executableBaseName) { hasNativeExecutable, name ->
                    if (hasNativeExecutable) emptyList() else listOf("$name.exe")
                },
            )
            task.reservedPackageFiles.set(
                hasMingwReleaseExecutable.zip(executableBaseName) { native, name ->
                    if (native) emptyList() else listOf("$name.exe")
                },
            )
            task.reservedPackageDirectories.set(
                hasMingwReleaseExecutable.map { native -> if (native) emptyList() else listOf("runtime", "lib") },
            )
            task.dependsOn(runtimeAssets)
        },
    )
    val stageApplicationPackageTask = registerApplicationPackageStage("stageWinAppPackage")
    val formatStages = WinAppPackagingFormat.entries.associateWith { format ->
        registerApplicationPackageStage("stageWinAppPackage" + format.name, format, registerRuntimeAssets(format))
    }
    val launcherIconTask = project.tasks.register(
        taskName("compileWinAppIcon"),
        CompileWinAppIconTask::class.java,
        Action<CompileWinAppIconTask> { task ->
            task.group = "windows-package"
            task.description = "Compiles the launcher ICO into Win32 resources for JVM and Native executables."
            task.launcherIcon.set(effectiveLauncherIcon)
            configureWinAppSdkTools(task.winAppSdkTools, effectiveLauncherIcon.flatMap { sdkLock })
            task.windowsSdkVersion.set(project.provider { extension.windowsSdkVersion.orNull.orEmpty() })
            task.windowsSdkRegistryRoots.set(windowsSdkRegistryRoots)
            task.outputFile.set(intermediates.map { it.file("launcher/launcher.res") })
        },
    )
    configureMingwApplicationEntry(
        project,
        extension,
        mingwApplicationEntryTask,
        stageRuntimeAssetsTask,
        listOf(stageApplicationPackageTask) + formatStages.values,
        selectedVariant,
        options.console,
        launcherIconTask,
        executableBaseName,
        options.applicationModel,
    )
    val launcherCompileTask = project.tasks.register(
        taskName("compileWinAppLauncher"),
        BuildWinAppHostTask::class.java,
        Action<BuildWinAppHostTask> { task ->
            task.group = "windows-package"
            task.description = "Compiles the native Kotlin/WinRT JVM application launcher independently from staging."
            task.launcherOnly.set(true)
            task.applicationModel.set(options.applicationModel)
            task.xamlFramework.set(extension.xaml.framework)
            // The compiled JNI launcher reads deployment from staged metadata.
            // Packaging modes must not invalidate this shared executable.
            task.packageType.set(WindowsPackageType.Packaged.name)
            task.windowsAppSdkDeployment.set(WindowsAppSdkDeployment.None)
            task.launcherIconResource.set(effectiveLauncherIcon.flatMap {
                launcherIconTask.flatMap { icon -> icon.outputFile }
            })
            task.outputDirectory.set(intermediates.map { it.dir("launcher/bin") })
            task.generatedSourceDirectory.set(intermediates.map { it.dir("launcher/src") })
            task.applicationVariant.set(selectedVariant.map { it.id })
            task.console.set(options.console)
            task.executableBaseName.set(executableBaseName)
            task.javaHome.set(configuredJvmToolchainHome(project, options))
            task.expectedJavaMajor.set(options.jvmToolchainVersion)
            task.jvmRuntimeMode.set(options.jvmRuntimeMode.map { it.name })
            task.externalJvmHome.set(
                project.provider { options.externalJvmHome.orNull?.asFile?.absolutePath.orEmpty() },
            )
            task.windowsSdkVersion.set(project.provider { extension.windowsSdkVersion.orNull.orEmpty() })
            task.windowsSdkRegistryRoots.set(windowsSdkRegistryRoots)
            task.runtimeIdentifier.set(selectedVariant.map { variant -> variant.runtimeIdentifier })
            // The application DSL may configure mainClass after this launcher task is registered.
            // Keep the provider connection so Gradle validation sees a value at execution time.
            task.mainClass.convention(options.mainClass)
            task.onlyIf { selectedVariant.get().kind == WinAppVariantKind.Jvm }
        },
    )
    val jvmApplicationClasspath = project.files()
    formatStages.values.forEach { stage ->
        stage.configure { task ->
            task.jvmLauncherExecutable.set(selectedVariant.flatMap { variant ->
                if (variant.kind == WinAppVariantKind.Jvm) launcherCompileTask.flatMap { launcher ->
                    launcher.outputDirectory.file(executableBaseName.map { "$it.exe" })
                } else project.providers.provider { null }
            })
            task.jvmRuntimeClasspath.from(selectedVariant.map { variant ->
                if (variant.kind == WinAppVariantKind.Jvm) jvmApplicationClasspath else emptyList<File>()
            })
            task.jvmRuntimeImageDirectory.set(selectedVariant.zip(options.jvmRuntimeMode) { variant, mode ->
                variant.kind == WinAppVariantKind.Jvm && mode == WinAppJvmRuntimeMode.Bundled
            }.flatMap { bundled ->
                if (bundled) sharedJvmRuntimeImageProducer.flatMap { it.outputDirectory }
                else project.providers.provider { null }
            })
            task.jvmRuntimeJavaMajor.set(options.jvmToolchainVersion)
        }
    }
    val applicationHostTask = project.tasks.register(
        taskName("buildWinAppHost"),
        BuildWinAppHostTask::class.java,
        Action<BuildWinAppHostTask> { task ->
            task.group = "windows-package"
            task.description = "Builds the native Kotlin/WinRT JVM application host with Windows App SDK deployment initialization."
            task.outputDirectory.set(unpackagedMode.flatMap { loose ->
                if (loose) loosePackages.map { it.dir("default") } else intermediates.map { it.dir("jvm-host") }
            })
            task.applicationVariant.set(selectedVariant.map { it.id })
            task.generatedSourceDirectory.set(intermediates.map { it.dir("jvm-host-source") })
            task.packageType.set(project.provider { options.packageType.get().name })
            task.windowsAppSdkDeployment.set(resolvedWindowsAppSdkDeployment)
            task.applicationModel.set(options.applicationModel)
            task.xamlFramework.set(extension.xaml.framework)
            task.console.set(options.console)
            task.executableBaseName.set(executableBaseName)
            task.javaHome.set(configuredJvmToolchainHome(project, options))
            task.expectedJavaMajor.set(options.jvmToolchainVersion)
            task.windowsSdkVersion.set(project.provider { extension.windowsSdkVersion.orNull.orEmpty() })
            task.windowsSdkRegistryRoots.set(windowsSdkRegistryRoots)
            task.runtimeIdentifier.set(selectedVariant.map { variant -> variant.runtimeIdentifier })
            task.commandWorkingDirectory.set(project.layout.projectDirectory)
            task.runtimeAssetsDirectory.from(stageApplicationPackageTask.flatMap { it.outputDirectory })
            task.runtimeClasspath.from(jvmApplicationClasspath)
            task.jvmRuntimeMode.set(options.jvmRuntimeMode.map { it.name })
            task.runtimeImageDirectory.set(task.jvmRuntimeMode.flatMap { mode ->
                if (mode == WinAppJvmRuntimeMode.Bundled.name) prepareJvmRuntimeImageTask.flatMap { it.outputDirectory }
                else project.providers.provider { null }
            })
            task.launcherExecutable.set(
                launcherCompileTask.flatMap { launcher ->
                    launcher.outputDirectory.file(executableBaseName.map { "$it.exe" })
                },
            )
            task.externalJvmHome.set(
                project.provider {
                    options.externalJvmHome.orNull?.asFile?.absolutePath.orEmpty()
                },
            )
            task.onlyIf { selectedVariant.get().kind == WinAppVariantKind.Jvm }
            task.dependsOn("generateWinRTProjections")
            task.dependsOn("mergeWinRTCompilerSupport")
            task.dependsOn(stageRuntimeAssetsTask)
            task.dependsOn(stageApplicationPackageTask)
            task.dependsOn(buildAuthoringHostTask)
            task.dependsOn(prepareJvmRuntimeImageTask)
            task.dependsOn(launcherCompileTask)
        },
    )
    val runApplicationHostTask = project.registerWinAppHostRunTask(
        taskName("runWinAppHost"),
        applicationHostTask,
        Action {},
    )
    runApplicationHostTask.configure { task ->
        configureWinAppHostDevTools(task)
        task.onlyIf { selectedVariant.get().kind == WinAppVariantKind.Jvm }
        task.supportsXamlHotReload.set(options.packageType.zip(selectedVariant) { packageType, variant ->
            packageType == WindowsPackageType.None && variant.kind == WinAppVariantKind.Jvm
        })
    }
    if (bindRunTasks) {
        options.bindRunTasks { registration ->
            project.registerWinAppHostRunTask(
                registration.name,
                applicationHostTask,
                registration.action,
            ).configure { task ->
                configureWinAppHostDevTools(task)
                task.supportsXamlHotReload.set(options.packageType.zip(selectedVariant) { packageType, variant ->
                    packageType == WindowsPackageType.None && variant.kind == WinAppVariantKind.Jvm
                })
            }
        }
    }
    val applicationPackageDirectory = selectedVariant.flatMap { variant ->
        if (variant.kind == WinAppVariantKind.MingwX64) stageApplicationPackageTask.flatMap { it.outputDirectory }
        else applicationHostTask.flatMap { it.outputDirectory }
    }
    fun configureIdentityLayout(task: StageWinAppPackageTask) {
        task.packageIdentity.set(WinAppPackageIdentity.Packaged)
        task.includeFrameworkPackageDependencies.set(options.applicationModel.zip(resolvedWindowsAppSdkDeployment) { model, deployment ->
            model == WindowsApplicationModel.UWP || deployment == WindowsAppSdkDeployment.FrameworkDependent
        })
        task.runtimeAssetsDirectory.set(selectedVariant.flatMap { variant ->
            if (variant.kind == WinAppVariantKind.Jvm) stageRuntimeAssetsTask.flatMap { it.outputDirectory }
            else stageApplicationPackageTask.flatMap { it.outputDirectory }
        })
        task.jvmLauncherExecutable.set(selectedVariant.flatMap { variant ->
            if (variant.kind == WinAppVariantKind.Jvm) launcherCompileTask.flatMap { launcher ->
                launcher.outputDirectory.file(executableBaseName.map { "$it.exe" })
            } else project.providers.provider { null }
        })
        task.jvmRuntimeClasspath.from(selectedVariant.map { variant ->
            if (variant.kind == WinAppVariantKind.Jvm) jvmApplicationClasspath else emptyList<java.io.File>()
        })
        task.jvmRuntimeImageDirectory.set(selectedVariant.zip(options.jvmRuntimeMode) { variant, mode ->
            variant.kind == WinAppVariantKind.Jvm && mode == WinAppJvmRuntimeMode.Bundled
        }.flatMap { bundled ->
            if (bundled) sharedJvmRuntimeImageProducer.flatMap { it.outputDirectory }
            else project.providers.provider { null }
        })
        task.jvmRuntimeJavaMajor.set(options.jvmToolchainVersion)
        task.dependsOn(project.provider {
            if (selectedVariant.get().kind == WinAppVariantKind.Jvm) {
                stageRuntimeAssetsTask
            } else {
                stageApplicationPackageTask
            }
        })
    }
    val developmentPackageTask = registerApplicationPackageStage("stageWinAppDevelopmentPackage")
    val designPreview = project.providers.environmentVariable(io.github.composefluent.winrt.runtime.WinUIXamlHotReloadProtocol.PREVIEW_ENVIRONMENT)
        .map { it == "1" }.orElse(false)
    val developmentMode = designPreview.map { if (it) "preview" else "run" }
    developmentPackageTask.configure { task ->
        configureIdentityLayout(task)
        task.description = "Stages an isolated development identity and regenerates its application PRI."
        task.developmentIdentity.set(true)
        task.developmentIdentitySuffix.set(designPreview.map { if (it) "preview" else "dev" })
        task.outputDirectory.set(intermediates.zip(developmentMode) { root, mode -> root.dir("development/$mode/package") })
        task.resourceResolutionReport.set(intermediates.zip(developmentMode) { root, mode ->
            root.file("development/$mode/resource-resolution.json")
        })
    }
    // Launch tasks are concrete-only: variants can share a package identity and cannot be
    // registered concurrently by an aggregate run task.
    val nativeProjectPreview = mingwApplicationEntryTask.flatMap { it.xamlPreviewHost }
        .zip(options.mainClass.orElse("")) { generated, main -> generated && main.isNotBlank() }
    val nativeCompilerHome = selectedVariant.flatMap { variant ->
        if (variant.kind == WinAppVariantKind.MingwX64) project.kotlinNativeHome() else project.provider { "" }
    }
    project.tasks.register(taskName("runWinAppNative"), RunWinAppHostTask::class.java) { task ->
        task.group = "windows-package"
        task.description = "Runs the staged Kotlin/Native application with XAML development session support."
        configureWinAppHostDevTools(task)
        task.supportsXamlPreview.set(nativeProjectPreview.zip(selectedVariant) { enabled, variant -> enabled && variant.supportsXamlDevelopment })
        task.nativeCompilerHome.set(nativeCompilerHome)
        task.onlyIf { selectedVariant.get().kind == WinAppVariantKind.MingwX64 }
        task.supportsXamlHotReload.set(options.packageType.zip(selectedVariant) { packageType, variant ->
            packageType == WindowsPackageType.None && variant.kind == WinAppVariantKind.MingwX64 && variant.supportsXamlDevelopment
        }.zip(options.applicationModel) { enabled, model -> enabled && model == WindowsApplicationModel.Desktop })
        task.hostExecutable.set(stageApplicationPackageTask.flatMap { stage ->
            stage.outputDirectory.file(executableBaseName.map { "$it.exe" })
        })
        task.workingDirectory.set(stageApplicationPackageTask.flatMap { it.outputDirectory })
        task.developmentBuildTask.set(stageApplicationPackageTask.name)
        task.previewBuildInputs.from(selectedVariant.map { variant ->
            if (variant.kind != WinAppVariantKind.MingwX64) emptyList<java.io.File>() else {
                val target = project.extensions.getByType(KotlinMultiplatformExtension::class.java)
                    .targets.getByName(variant.targetName) as KotlinNativeTarget
                project.files(target.compilations.getByName(variant.compilationName).compileDependencyFiles,
                    kotlinWinRTCompilerPluginClasspath(project, native = true), kotlinWinRTGeneratorWorkerClasspath(project))
            }
        })
        task.deploymentDirectory.set(deployments.zip(task.designPreview) { root, preview ->
            root.dir(if (preview) "preview/Unpackaged" else "run/Unpackaged")
        })
        task.previewHostExecutable.set(deployments.zip(executableBaseName) { root, exe ->
            root.file("preview/Unpackaged/$exe.exe")
        })
        task.environmentVariables.put("KOTLIN_WINRT_RUNTIME_ASSETS_ROOT",
            stageApplicationPackageTask.flatMap { it.outputDirectory }.map { it.asFile.absolutePath })
        task.dependsOn(stageApplicationPackageTask)
    }
    val runApplicationPackageTask = project.tasks.register(
        taskName("runWinAppPackage"),
        RunWinAppPackageTask::class.java,
        Action<RunWinAppPackageTask> { task ->
            task.group = "windows-package"
            task.description = "Registers and runs this variant as a packaged development application through WinApp CLI."
            task.devTools.convention(options.devTools)
            task.uniqueIdentity.convention(options.uniqueDevelopmentIdentity)
            task.applicationModel.set(options.applicationModel)
            task.powerShellExecutable.set(options.installPowerShellExecutable)
            task.dependencyPackageFiles.from(options.dependencyPackageFiles)
            task.dependencyLockFiles.from(restoreWinAppDependenciesTask.flatMap { it.winmdLockFile })
            task.dependencyPackageSpecs.set(project.provider { allNuGetPackageSpecs(extension.packageReferences) })
            task.runtimeIdentifier.set(selectedVariant.map { variant -> variant.runtimeIdentifier })
            task.developmentBuildTask.set(developmentPackageTask.name)
            task.packageDirectory.set(developmentPackageTask.flatMap { it.outputDirectory })
            task.deploymentDirectory.set(deployments.zip(developmentMode) { root, mode -> root.dir("$mode/AppX") })
            task.packageType.set(options.packageType.map { it.name })
            task.selfContained.set(resolvedWindowsAppSdkDeployment.map {
                it == WindowsAppSdkDeployment.SelfContained
            })
            task.applicationVariant.set(selectedVariant.map { it.id })
            task.nativeCompilerHome.set(nativeCompilerHome)
            task.previewBuildInputs.from(selectedVariant.map { variant ->
                if (variant.kind != WinAppVariantKind.MingwX64) emptyList<java.io.File>() else {
                    val target = project.extensions.getByType(KotlinMultiplatformExtension::class.java)
                        .targets.getByName(variant.targetName) as KotlinNativeTarget
                    project.files(target.compilations.getByName(variant.compilationName).compileDependencyFiles,
                        kotlinWinRTCompilerPluginClasspath(project, native = true), kotlinWinRTGeneratorWorkerClasspath(project))
                }
            })
            task.supportsDevelopmentRun.set(options.packageType.zip(options.windowsAppSdkDeployment) { packageType, deployment ->
                packageType == WindowsPackageType.Packaged && deployment != WindowsAppSdkDeployment.SelfContained
            })
            task.supportsXamlHotReload.set(options.packageType.zip(selectedVariant) { packageType, variant ->
                packageType == WindowsPackageType.Packaged && variant.supportsXamlDevelopment
            }.zip(options.windowsAppSdkDeployment) { developmentPackage, deployment ->
                developmentPackage && deployment != WindowsAppSdkDeployment.SelfContained
            }.zip(options.applicationModel.zip(selectedVariant) { model, variant ->
                model == WindowsApplicationModel.Desktop || variant.kind == WinAppVariantKind.MingwX64
            }) { enabled, supportedModel -> enabled && supportedModel })
            task.hostExecutable.set(task.deploymentDirectory.file(applicationHostTask.flatMap { it.executableBaseName }.map { "$it.exe" }))
            task.supportsXamlPreview.set(selectedVariant.zip(nativeProjectPreview) { variant, nativePreview ->
                variant.supportsXamlDevelopment && (variant.kind == WinAppVariantKind.Jvm || nativePreview)
            })
            task.previewHostExecutable.set(deployments.zip(executableBaseName) { root, exe -> root.file("preview/AppX/$exe.exe") })
            task.winAppCliExecutable.set(extension.winAppCliExecutable)
            task.winAppCliCacheDirectory.set(
                project.layout.dir(project.provider {
                    project.gradle.gradleUserHomeDir.resolve("caches/kotlin-winrt/winapp-cli")
                }),
            )
            task.winAppWorkspace.set(
                project.layout.dir(
                    restoreWinAppDependenciesTask.flatMap { it.configurationFile }
                        .map { it.asFile.parentFile },
                ),
            )
            task.offline.set(project.provider { project.gradle.startParameter.isOffline })
            task.dependsOn(restoreWinAppDependenciesTask)
            task.dependsOn(developmentPackageTask)
        },
    )
    fun registerPackagedTasks(
        format: WinAppPackagingFormat?,
        packageStage: TaskProvider<StageWinAppPackageTask>,
        packageDirectory: Provider<Directory>,
    ): Map<String, TaskProvider<out Task>> {
        fun taskName(base: String): String = base + format?.name.orEmpty() + taskSuffix
        val packageType = project.provider { format?.packageType ?: options.packageType.get() }
        val deployment = project.provider { format?.deployment ?: resolvedWindowsAppSdkDeployment.get() }
        val generatePackage = project.provider { format != null || options.generatePackage.get() }
        val projectName = project.name
        val artifactName = variantName.map { variant ->
            "$projectName-$variant" + (format?.let { "-${it.directoryName}" } ?: "")
        }
        val verification = formatIntermediates(format).map { it.dir("verification") }
        val unsignedOutput = packages.zip(artifactName) { root, name -> root.file("$name.msix") }
        val signedOutput = packages.zip(artifactName) { root, name -> root.file("$name-signed.msix") }
        val packageApplicationTask = project.tasks.register(
            taskName("packageWinApp"),
            PackageWinAppTask::class.java,
            Action<PackageWinAppTask> { task ->
                task.group = "windows-package"
                task.description = "Packages the staged WinApp payload into an AppX/MSIX package."
                task.applicationVariant.set(selectedVariant.map { it.id })
                task.packageDirectory.set(packageDirectory)
                task.outputFile.set(if (format == null) options.packageOutputFile.orElse(unsignedOutput) else unsignedOutput)
                task.generatePackage.set(generatePackage)
                task.packageType.set(packageType.map { it.name })
                task.selfContained.set(deployment.map {
                    it == WindowsAppSdkDeployment.SelfContained
                })
                task.makeAppxExecutable.set(options.makeAppxExecutable)
                task.winAppCliExecutable.set(extension.winAppCliExecutable)
                task.winAppCliVersion.set(WinAppCliDefaults.VERSION)
                task.winAppCliPackageSha512.set(WinAppCliDefaults.PACKAGE_SHA512)
                task.winAppCliCacheDirectory.set(
                    project.layout.dir(
                        project.provider {
                            project.gradle.gradleUserHomeDir.resolve("caches/kotlin-winrt/winapp-cli")
                        },
                    ),
                )
                task.winAppWorkspace.set(
                    project.layout.dir(
                        restoreWinAppDependenciesTask.flatMap { restore -> restore.configurationFile }
                            .map { configuration -> configuration.asFile.parentFile },
                    ),
                )
                task.offline.set(project.provider { project.gradle.startParameter.isOffline })
                task.windowsSdkVersion.set(project.provider { extension.windowsSdkVersion.orNull.orEmpty() })
                task.windowsSdkRegistryRoots.set(windowsSdkRegistryRoots)
                task.runtimeIdentifier.set(selectedVariant.map { variant -> variant.runtimeIdentifier })
                task.onlyIf { task.packageType.get() == WindowsPackageType.Packaged.name }
                task.dependsOn(packageStage)
                task.dependsOn(restoreWinAppDependenciesTask)
            },
        )
        val verifyPackageTask = project.tasks.register(
            taskName("verifyWinAppPackage"),
            VerifyWinAppPackageTask::class.java,
            Action<VerifyWinAppPackageTask> { task ->
                task.group = "windows-package"
                task.description = "Verifies the WinApp AppX/MSIX package layout with WinApp CLI."
                task.applicationVariant.set(selectedVariant.map { it.id })
                task.packageFile.set(packageApplicationTask.flatMap { it.outputFile })
                task.resourceResolutionReport.set(packageStage.flatMap { it.resourceResolutionReport })
                task.markerFile.set(verification.map { it.file("verified.marker") })
                task.unpackDirectory.set(verification.map { it.dir("unpacked") })
                task.verifyPackage.set(options.verifyPackage)
                task.packageType.set(packageType.map { it.name })
                task.generatePackage.set(generatePackage)
                task.makeAppxExecutable.set(options.makeAppxExecutable)
                task.winAppCliExecutable.set(extension.winAppCliExecutable)
                task.winAppCliVersion.set(WinAppCliDefaults.VERSION)
                task.winAppCliPackageSha512.set(WinAppCliDefaults.PACKAGE_SHA512)
                task.winAppCliCacheDirectory.set(
                    project.layout.dir(
                        project.provider {
                            project.gradle.gradleUserHomeDir.resolve("caches/kotlin-winrt/winapp-cli")
                        },
                    ),
                )
                task.winAppWorkspace.set(
                    project.layout.dir(
                        restoreWinAppDependenciesTask.flatMap { restore -> restore.configurationFile }
                            .map { configuration -> configuration.asFile.parentFile },
                    ),
                )
                task.offline.set(project.provider { project.gradle.startParameter.isOffline })
                task.windowsSdkVersion.set(project.provider { extension.windowsSdkVersion.orNull.orEmpty() })
                task.windowsSdkRegistryRoots.set(windowsSdkRegistryRoots)
                task.runtimeIdentifier.set(selectedVariant.map { variant -> variant.runtimeIdentifier })
                task.onlyIf {
                    task.packageType.get() == WindowsPackageType.Packaged.name &&
                        task.verifyPackage.get() &&
                        task.generatePackage.get()
                }
                task.dependsOn(packageApplicationTask)
            },
        )
        val signPackageTask = project.tasks.register(
            taskName("signWinAppPackage"),
            SignWinAppPackageTask::class.java,
            Action<SignWinAppPackageTask> { task ->
                task.group = "windows-package"
                task.description = "Signs the WinApp AppX/MSIX package."
                task.inputPackageFile.set(packageApplicationTask.flatMap { it.outputFile })
                task.outputFile.set(if (format == null) options.signedPackageOutputFile.orElse(signedOutput) else signedOutput)
                task.configureSigning(options)
                task.packageType.set(packageType.map { it.name })
                configureWinAppSdkTools(task.winAppSdkTools)
                task.windowsSdkVersion.set(project.provider { extension.windowsSdkVersion.orNull.orEmpty() })
                task.windowsSdkRegistryRoots.set(windowsSdkRegistryRoots)
                task.runtimeIdentifier.set(selectedVariant.map { variant -> variant.runtimeIdentifier })
                task.onlyIf {
                    task.packageType.get() == WindowsPackageType.Packaged.name &&
                        task.signPackage.get()
                }
                task.dependsOn(packageApplicationTask)
                task.dependsOn(verifyPackageTask)
            },
        )
        project.tasks.register(taskName("verifyWinAppPackageSignature"), VerifyWinAppSignatureTask::class.java) { task ->
            task.group = "windows-package"
            task.packageFile.set(signPackageTask.flatMap { it.outputFile })
            task.expectedSigner.convention(options.signingCertificateThumbprint)
            configureWinAppSdkTools(task.winAppCli)
        }
        val installPackageTask = project.tasks.register(
            taskName("installWinAppPackage"),
            InstallWinAppPackageTask::class.java,
            Action<InstallWinAppPackageTask> { task ->
                task.group = "windows-package"
                task.description = "Installs the WinApp AppX/MSIX package for local test runs."
                val defaultInstallPackageFile = options.signPackage.flatMap { signPackage ->
                    if (signPackage) {
                        signPackageTask.flatMap { it.outputFile }
                    } else {
                        packageApplicationTask.flatMap { it.outputFile }
                    }
                }
                task.packageFile.set(
                    if (format == null) options.installPackageFile.orElse(defaultInstallPackageFile) else defaultInstallPackageFile,
                )
                task.dependencyPackageFiles.from(options.dependencyPackageFiles)
                task.dependencyLockFiles.from(restoreWinAppDependenciesTask.flatMap { it.winmdLockFile })
                task.dependencyPackageSpecs.set(project.provider { allNuGetPackageSpecs(extension.packageReferences) })
                task.runtimeIdentifier.set(selectedVariant.map { variant -> variant.runtimeIdentifier })
                task.installPackage.set(options.installPackage)
                task.packageType.set(packageType.map { it.name })
                task.includeRestoredFrameworkDependencies.set(project.provider {
                    options.applicationModel.get() == WindowsApplicationModel.UWP ||
                        deployment.get() == WindowsAppSdkDeployment.FrameworkDependent
                })
                task.powerShellExecutable.set(options.installPowerShellExecutable)
                task.forceApplicationShutdown.set(options.installForceApplicationShutdown)
                task.onlyIf {
                    task.packageType.get() == WindowsPackageType.Packaged.name &&
                        task.installPackage.get()
                }
                task.dependsOn(packageApplicationTask)
                task.dependsOn(verifyPackageTask)
                task.dependsOn(signPackageTask)
            },
        )
        return mapOf(
            "packageWinApp" to packageApplicationTask,
            "verifyWinAppPackage" to verifyPackageTask,
            "signWinAppPackage" to signPackageTask,
            "installWinAppPackage" to installPackageTask,
        )
    }
    val defaultPackageTasks = registerPackagedTasks(null, stageApplicationPackageTask, applicationPackageDirectory)
    val debugOutput = deployments.map { it.dir("debug") }
    val debugInputs = intermediates.map { it.dir("debug") }
    val debugResources = registerApplicationPackageStage("stageWinAppDebugIdentityResources")
    debugResources.configure { task ->
        configureIdentityLayout(task)
        task.developmentIdentity.set(true)
        task.developmentIdentitySuffix.set(debugOutput.map { directory ->
            val location = directory.asFile.absolutePath.lowercase(java.util.Locale.ROOT)
            "debug-" + java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(location.toByteArray())).take(10)
        })
        task.outputDirectory.set(debugInputs.map { it.dir("package") })
        task.resourceResolutionReport.set(debugInputs.map { it.file("resource-resolution.json") })
    }
    val debugIdentity = project.tasks.register(taskName("prepareWinAppDebugIdentity"), PrepareWinAppDebugIdentityTask::class.java) { task ->
        task.group = "windows-package"
        task.description = "Prepares a private copy of the desktop launcher with a checkout-specific package identity."
        task.applicationModel.set(options.applicationModel)
        task.executableName.set(executableBaseName.map { "$it.exe" })
        task.applicationLayout.set(debugResources.flatMap { it.outputDirectory })
        task.outputDirectory.set(debugOutput)
        configureWinAppSdkTools(task.winAppCli)
    }
    project.tasks.register(taskName("registerWinAppDebugIdentity"), org.gradle.api.tasks.Exec::class.java) { task ->
        task.group = "windows-package"
        task.description = "Registers the prepared debug identity for this variant's external desktop launcher."
        task.dependsOn(debugIdentity)
        task.workingDir(debugIdentity.get().outputDirectory.get().asFile)
        task.commandLine(options.installPowerShellExecutable.get(), "-NoProfile", "-NonInteractive", "-Command",
            "Add-AppxPackage -Register -Path (Resolve-Path '.winapp/debug/appxmanifest.xml') -ExternalLocation (Resolve-Path 'external') -ErrorAction Stop")
    }
    fun registerUnregisterTask(name: String, manifest: Provider<RegularFile>, previousManifest: Provider<String>) {
        project.tasks.register(taskName(name), UnregisterWinAppDevelopmentTask::class.java) { task ->
            task.group = "windows-package"
            task.description = "Unregisters this variant's local development layout."
            task.stagedManifests.from(manifest, project.layout.buildDirectory.file(previousManifest))
            configureWinAppSdkTools(task.winAppCli, lock = null)
        }
    }
    registerUnregisterTask(
        "unregisterWinAppPackage",
        runApplicationPackageTask.flatMap { it.deploymentDirectory.file("AppxManifest.xml") },
        variantName.zip(developmentMode) { variant, mode -> "kotlin-winrt/application-$mode/$variant/AppX/AppxManifest.xml" },
    )
    registerUnregisterTask(
        "unregisterWinAppDebugIdentity",
        debugIdentity.flatMap { it.registrationManifest },
        variantName.map { "kotlin-winrt/debug-identity/$it/prepared/${PrepareWinAppDebugIdentityTask.REGISTRATION_MANIFEST}" },
    )
    val sparseOutput = packages.zip(variantName) { root, variant -> root.dir("$variant/sparse") }
    val sparseInputs = intermediates.map { it.dir("sparse") }
    val sparseLayout = registerApplicationPackageStage("stageWinAppSparseLayout")
    sparseLayout.configure { task ->
        configureIdentityLayout(task)
        task.outputDirectory.set(sparseInputs.map { it.dir("package") })
        task.resourceResolutionReport.set(sparseInputs.map { it.file("resource-resolution.json") })
    }
    val sparse = project.tasks.register(taskName("assembleWinAppSparse"), AssembleWinAppSparseTask::class.java) { task ->
        task.group = "windows-package"
        task.description = "Assembles an external desktop runtime and its identity-only MSIX."
        task.applicationLayout.set(sparseLayout.flatMap { it.outputDirectory })
        task.applicationModel.set(options.applicationModel)
        task.executableName.set(executableBaseName.map { "$it.exe" })
        task.trustedLaunch.set(options.sparseTrustedLaunch)
        configureWinAppSdkTools(task.winAppCli)
        task.externalDirectory.set(sparseOutput.map { it.dir("external") })
        task.identityPackage.set(sparseOutput.map { it.file("identity.msix") })
    }
    val signedSparse = project.tasks.register(taskName("signWinAppSparse"), SignWinAppPackageTask::class.java) { task ->
        task.group = "windows-package"
        task.description = "Signs this variant's external-location identity package."
        task.inputPackageFile.set(sparse.flatMap { it.identityPackage })
        task.outputFile.set(sparseOutput.map { it.file("identity-signed.msix") })
        task.trustedLaunch.set(sparse.flatMap { it.trustedLaunch })
        task.configureSigning(options)
        configureWinAppSdkTools(task.winAppSdkTools)
        task.windowsSdkVersion.set(extension.windowsSdkVersion.orElse(""))
        task.windowsSdkRegistryRoots.set(windowsSdkRegistryRoots)
        task.runtimeIdentifier.set(selectedVariant.map { it.runtimeIdentifier })
        task.onlyIf { task.signPackage.get() }
    }
    project.tasks.register(taskName("verifyWinAppSparseSignature"), VerifyWinAppSignatureTask::class.java) { task ->
        task.group = "windows-package"
        task.description = "Verifies the external-location identity package's Windows signature and expected signer."
        task.packageFile.set(signedSparse.flatMap { it.outputFile })
        task.expectedSigner.convention(options.signingCertificateThumbprint)
        configureWinAppSdkTools(task.winAppCli)
    }
    val packageApplicationTask = defaultPackageTasks.getValue("packageWinApp")
    val verifyPackageTask = defaultPackageTasks.getValue("verifyWinAppPackage")
    val signPackageTask = defaultPackageTasks.getValue("signWinAppPackage")
    val installPackageTask = defaultPackageTasks.getValue("installWinAppPackage")
    formatStages.forEach { (format, stage) ->
        if (format.packageType == WindowsPackageType.Packaged) {
            registerPackagedTasks(format, stage, stage.flatMap { it.outputDirectory })
        } else {
            project.tasks.register(taskName("packageWinApp" + format.name)) { task ->
                task.group = "windows-package"
                task.description = "Assembles a loose ${format.deployment.name} application using the shared compiled executable."
                task.dependsOn(stage)
            }
        }
    }
    project.plugins.withId("java") {
        project.extensions.configure(SourceSetContainer::class.java, Action<SourceSetContainer> { sourceSets ->
            jvmApplicationClasspath.from(sourceSets.getByName("main").runtimeClasspath)
        })
        project.tasks.named("jar", Jar::class.java).let { jar ->
            jvmApplicationClasspath.from(jar.flatMap { it.archiveFile })
        }
        project.tasks.matching { it.name == "processResources" }.configureEach(Action<Task> { task ->
            if (integrateDefaultJvmLifecycle && unpackagedMode.get()) {
                task.dependsOn(stageApplicationPackageTask)
            }
            if (task is Copy) {
                if (integrateDefaultJvmLifecycle && unpackagedMode.get()) {
                    task.from(stageApplicationPackageTask.flatMap { it.outputDirectory }, Action<CopySpec> { spec ->
                        spec.into(WINDOWS_PACKAGE_RUNTIME_ASSETS_DIRECTORY)
                    })
                }
            }
        })
        project.tasks.withType(JavaExec::class.java).configureEach(Action<JavaExec> { task ->
            if (integrateDefaultJvmLifecycle && unpackagedMode.get()) {
                task.dependsOn(stageApplicationPackageTask)
                task.jvmArgumentProviders.add(
                    RuntimeAssetsRootJvmArgumentProvider(
                        stageApplicationPackageTask.flatMap { it.outputDirectory }.map { it.asFile.absolutePath },
                    ),
                )
            }
        })
    }
    configureKmpJvmApplicationHostClasspath(project, jvmApplicationClasspath, selectedVariant, eagerSelection = eagerJvmSelection)
    project.afterEvaluate {
        if (selectedVariant.get().kind == WinAppVariantKind.Jvm &&
            options.jvmRuntimeMode.get() == WinAppJvmRuntimeMode.External &&
            options.externalJvmHome.orNull == null
        ) {
            throw org.gradle.api.GradleException(
                "External JVM runtime mode was selected for ${selectedVariant.get().id}, but " +
                    "application.externalJvmHome was not configured.",
            )
        }
    }
    project.plugins.withId("application") {
        project.extensions.configure(JavaApplication::class.java, Action<JavaApplication> { application ->
            // Both compilation and staging consume the same late-bound entrypoint.
            // The standard application plugin may be the only mainClass owner.
            listOf(launcherCompileTask, applicationHostTask).forEach { hostTask ->
                hostTask.configure { task ->
                    task.mainClass.set(options.mainClass.orElse(application.mainClass))
                }
            }
        })
        if (integrateDefaultJvmLifecycle && unpackagedMode.get()) {
            project.extensions.configure(DistributionContainer::class.java, Action<DistributionContainer> { distributions ->
                distributions.getByName("main").contents(Action<CopySpec> { contents ->
                    contents.into(WINDOWS_PACKAGE_RUNTIME_ASSETS_DIRECTORY, Action<CopySpec> { spec ->
                        spec.from(stageApplicationPackageTask.flatMap { it.outputDirectory })
                    })
                    contents.into("kotlin-winrt-application-host", Action<CopySpec> { spec ->
                        spec.from(applicationHostTask.flatMap { it.outputDirectory })
                    })
                })
            })
        }
    }
    applicationHostTask.configure { task ->
        task.mainClass.convention(options.mainClass)
    }
    project.extensions.extraProperties["kotlinWinRTIdentity" + taskSuffix] = identityDependencies.name
    project.extensions.extraProperties["kotlinWinAppIdentityTask" + taskSuffix] = applicationIdentityTask.name
    project.extensions.extraProperties["kotlinWinRTRuntimeNuGetPackagesTask" + taskSuffix] = resolveRuntimeNuGetPackagesTask.name
    project.extensions.extraProperties["kotlinWindowsPackageRuntimeAssetsTask" + taskSuffix] = stageRuntimeAssetsTask.name
    project.extensions.extraProperties["kotlinWinAppPackageTask" + taskSuffix] = stageApplicationPackageTask.name
    project.extensions.extraProperties["kotlinWinAppHostTask" + taskSuffix] = applicationHostTask.name
    project.extensions.extraProperties["kotlinWinAppRunHostTask" + taskSuffix] = runApplicationHostTask.name
    project.extensions.extraProperties["kotlinWinAppRunPackageTask" + taskSuffix] = runApplicationPackageTask.name
    project.extensions.extraProperties["kotlinWindowsPackageTask" + taskSuffix] = packageApplicationTask.name
    project.extensions.extraProperties["kotlinWindowsPackageVerifyTask" + taskSuffix] = verifyPackageTask.name
    project.extensions.extraProperties["kotlinWindowsPackageSignTask" + taskSuffix] = signPackageTask.name
    project.extensions.extraProperties["kotlinWindowsPackageInstallTask" + taskSuffix] = installPackageTask.name
}
