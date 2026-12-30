@file:OptIn(io.github.composefluent.winrt.runtime.InternalWinRTApi::class)

package io.github.composefluent.windows.toolkit.gradle

import io.github.composefluent.winrt.metadata.WinRTMetadataSource
import io.github.composefluent.winrt.metadata.WindowsSdkRootDiscovery
import org.gradle.api.Action
import org.gradle.api.Project
import org.gradle.api.Task
import org.gradle.api.attributes.Attribute
import org.gradle.api.attributes.Usage
import org.gradle.api.file.Directory
import org.gradle.api.file.RegularFile
import org.gradle.api.provider.Provider
import org.gradle.api.tasks.SourceSetContainer
import org.gradle.api.tasks.testing.Test
import org.jetbrains.kotlin.gradle.dsl.KotlinMultiplatformExtension
import org.jetbrains.kotlin.gradle.plugin.getKotlinPluginVersion
import org.jetbrains.kotlin.gradle.plugin.mpp.KotlinNativeTarget
import org.jetbrains.kotlin.gradle.tasks.KotlinJvmCompile
import org.jetbrains.kotlin.gradle.tasks.KotlinNativeCompile
import java.io.File
import java.nio.file.Path
import org.gradle.jvm.tasks.Jar

internal fun configureWinRTGeneration(
    project: Project,
    extension: WindowsExtension,
    windowsSdkRegistryRoots: Provider<List<String>>,
) {
    val generatedJvmSources = project.layout.buildDirectory.dir("generated/kotlin-winrt/src/jvmMain/kotlin")
    val generatedKmpWinuiSources = project.layout.buildDirectory.dir("generated/kotlin-winrt/src/winuiMain/kotlin")
    val generatedKmpCommonSources = project.layout.buildDirectory.dir("generated/kotlin-winrt/src/commonMain/kotlin")
    val generatedLegacyMainSources = project.layout.buildDirectory.dir("generated/kotlin-winrt/src/main/kotlin")
    val generatedJvmAuthoringSources = project.layout.buildDirectory.dir("generated/kotlin-winrt-authoring/src/jvmMain/kotlin")
    val generatedKmpWinuiAuthoringSources =
        project.layout.buildDirectory.dir("generated/kotlin-winrt-authoring/src/winuiMain/kotlin")
    val generatedKmpCommonAuthoringSources =
        project.layout.buildDirectory.dir("generated/kotlin-winrt-authoring/src/commonMain/kotlin")
    val generatedLegacyMainAuthoringSources =
        project.layout.buildDirectory.dir("generated/kotlin-winrt-authoring/src/main/kotlin")
    val compilerPluginClasspath = kotlinWinRTCompilerPluginClasspath(project)
    val generatorWorkerClasspath = kotlinWinRTGeneratorWorkerClasspath(project)
    val authoringTargetArtifactName = kotlinWinRTAuthoringTargetArtifactName(project)
    val nativeAuthoringTargetArtifactName = kotlinWinRTNativeAuthoringTargetArtifactName(project)
    val winAppWorkspace = project.layout.buildDirectory.dir("generated/kotlin-winrt/winapp")
    val includeWinAppToolingPackages = project.provider {
        if (!extension.applicationEnabled.get()) {
            false
        } else {
            val applications = if (extension.application.variants.isEmpty()) {
                listOf(extension.application)
            } else {
                extension.application.variants.toList()
            }
            applications.any { application ->
                val needsMakeAppx = application.packageType.get() == WindowsPackageType.Packaged &&
                    application.generatePackage.get() && application.makeAppxExecutable.get().isBlank()
                val needsMakePri = application.generateProjectPri.get() && application.makePriExecutable.get().isBlank()
                val needsSignTool = application.signPackage.get() && application.signToolExecutable.get().isBlank()
                needsMakeAppx || (extension.restoreNuGetPackages.get() && (needsMakePri || needsSignTool))
            }
        }
    }
    val generateWinAppConfigurationTask = project.tasks.register(
        "generateWinAppConfiguration",
        GenerateWinAppConfigurationTask::class.java,
        Action<GenerateWinAppConfigurationTask> { task ->
            task.group = "kotlin-winrt"
            task.description = "Generates the internal WinApp CLI configuration from Kotlin/WinRT NuGet declarations."
            task.nugetPackages.set(project.provider { allNuGetPackageSpecs(extension.packageReferences) })
            task.includeToolingPackages.set(includeWinAppToolingPackages)
            task.windowsSdkToolsVersion.set(extension.windowsSdkToolsVersion)
            task.outputFile.set(winAppWorkspace.map { workspace -> workspace.file("winapp.yaml") })
        },
    )
    val restoreWinAppDependenciesTask = project.tasks.register(
        "restoreWinAppDependencies",
        RestoreWinAppDependenciesTask::class.java,
        Action<RestoreWinAppDependenciesTask> { task ->
            task.group = "kotlin-winrt"
            task.description = "Restores Kotlin/WinRT NuGet dependencies and WinMD inventory with WinApp CLI."
            task.configurationFile.set(generateWinAppConfigurationTask.flatMap { it.outputFile })
            task.winAppDirectory.set(winAppWorkspace.map { workspace -> workspace.dir(".winapp") })
            task.winmdLockFile.set(task.winAppDirectory.file("winmds.lock.json"))
            task.restoreBaseDirectory.set(
                project.layout.dir(project.provider {
                    extension.nugetConfigDirectory.orNull?.asFile
                        ?: extension.nugetConfigFile.orNull?.asFile?.parentFile
                        ?: project.projectDir
                }),
            )
            task.nugetConfigFile.set(extension.nugetConfigFile)
            task.nugetPackages.set(project.provider { allNuGetPackageSpecs(extension.packageReferences) })
            task.restoreEnabled.set(extension.restoreNuGetPackages)
            task.includeToolingPackages.set(includeWinAppToolingPackages)
            // Runtime/native inputs are selected from the lock's NuGet roots by their
            // owning Gradle tasks. WinApp's multi-architecture C++ workspace is redundant.
            task.includeRuntimeAssets.set(false)
            task.includeNativeBuildFiles.set(false)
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
            task.offline.set(project.provider { project.gradle.startParameter.isOffline })
            task.dependsOn(generateWinAppConfigurationTask)
        },
    )
    val authoringSourceRoots = project.provider {
        filterPluginOwnedAuthoringSourceRoots(kotlinWinRTAuthoringSourceDirs(project), extension.generatedSourceRoots.get())
    }
    val preparedMetadataSources = project.layout.buildDirectory.dir("generated/kotlin-winrt/prepared")
    val preparedMetadataAuthoringSources = project.layout.buildDirectory.dir("generated/kotlin-winrt/prepared-authoring")

    fun configureProjectionTask(
        task: GenerateWinRTProjectionsTask,
        outputDirectory: Provider<Directory>,
        authoringTypeDetailsOutputDirectory: Provider<Directory>,
        prepareMetadataOnly: Boolean,
    ) {
        task.group = "kotlin-winrt"
        task.description = if (prepareMetadataOnly) {
            "Prepares the WinRT metadata index used by source authoring discovery."
        } else {
            "Generates Kotlin WinRT projections from Windows SDK and NuGet WinMD metadata."
        }
        task.outputDirectory.set(outputDirectory)
        task.authoringTypeDetailsOutputDirectory.set(authoringTypeDetailsOutputDirectory)
        task.metadataInputs.set(extension.metadataInputs)
        task.metadataInputFiles.from(project.provider { explicitMetadataInputFiles(extension.metadataInputs.get()) })
        task.xamlFramework.set(extension.xaml.framework)
        task.windowsSdkRootEnvironment.set(
            project.providers.environmentVariable(WindowsSdkRootDiscovery.environmentVariable),
        )
        task.includeNamespaces.set(extension.includeNamespaces)
        task.includeTypes.set(extension.includeTypes)
        task.excludeNamespaces.set(extension.excludeNamespaces)
        task.excludeTypes.set(extension.excludeTypes)
        task.additionExcludeNamespaces.set(extension.additionExcludeNamespaces)
        task.windowsSdkDeclared.set(extension.windowsSdkDeclared)
        task.windowsSdkRegistryRoots.set(windowsSdkRegistryRoots)
        task.windowsSdkVersion.set(extension.windowsSdkVersion)
        task.includeWindowsSdkExtensions.set(extension.includeWindowsSdkExtensions)
        task.generateWindowsSdkProjection.set(extension.generateWindowsSdkProjection)
        task.nugetPackages.set(project.provider { projectionNuGetPackageSpecs(extension.packageReferences) })
        task.winAppRestoreLockFiles.from(restoreWinAppDependenciesTask.flatMap { it.winmdLockFile })
        task.projectModel.set(
            project.provider {
                if (extension.applicationEnabled.get()) "application" else "library"
            },
        )
        task.authoringAssemblyName.set(project.name)
        task.authoringTargetArtifactName.set(authoringTargetArtifactName)
        task.emitJvmAuthoringHostExports.convention(true)
        task.authoringScannerJvmArgs.convention(
            listOf("-Xmx128m", "-Xss512k", "-XX:+UseSerialGC", "-XX:ReservedCodeCacheSize=32m"),
        )
        task.generatorWorkerJvmArgs.convention(
            listOf("-Xmx2048m", "-XX:+UseParallelGC", "-Dfile.encoding=UTF-8"),
        )
        task.generatorWorkerClasspath.from(generatorWorkerClasspath)
        task.authoringScannerClasspath.from(compilerPluginClasspath)
        task.authoringScannerClasspath.from(kotlinWinRTAuthoringScannerRuntimeClasspath(project))
        task.sourceRoots.from(authoringSourceRoots)
        task.prepareMetadataOnly.set(prepareMetadataOnly)
        task.metadataModelCacheDirectory.set(sharedWinRTCacheDirectory(project, "metadata-models").toFile())
        task.projectionSourceCacheDirectory.set(sharedWinRTCacheDirectory(project, "prepared-imports").toFile())
    }

    val prepareMetadataTask = project.tasks.register(
        "prepareWinRTProjectionMetadata",
        GenerateWinRTProjectionsTask::class.java,
        Action<GenerateWinRTProjectionsTask> { task ->
            configureProjectionTask(task, preparedMetadataSources, preparedMetadataAuthoringSources, prepareMetadataOnly = true)
            task.emitProjectionSources.set(false)
        },
    )
    val authoringCandidatesTask = project.tasks.register(
        "generateWinRTAuthoringCandidates",
        GenerateWinRTAuthoringCandidatesTask::class.java,
        Action<GenerateWinRTAuthoringCandidatesTask> { task ->
            task.group = "kotlin-winrt"
            task.description = "Scans Kotlin declarations for WinRT authored runtime classes."
            task.xamlFramework.set(extension.xaml.framework)
            task.metadataIndex.set(
                prepareMetadataTask.flatMap { prepared ->
                    prepared.outputDirectory.file("kotlin-winrt-authoring/metadata-index.tsv")
                },
            )
            task.sourceRoots.from(authoringSourceRoots)
            task.sourceRootOwners.set(project.provider { winRTSourceRootOwners(project) })
            task.scannerClasspath.from(compilerPluginClasspath)
            task.scannerClasspath.from(kotlinWinRTAuthoringScannerRuntimeClasspath(project))
            task.scannerJvmArgs.set(
                listOf("-Xmx128m", "-Xss512k", "-XX:+UseSerialGC", "-XX:ReservedCodeCacheSize=32m"),
            )
            task.outputFile.set(
                project.layout.buildDirectory.file("generated/kotlin-winrt/authoring-scanner/authored-candidates.tsv"),
            )
            task.dependsOn(prepareMetadataTask)
        },
    )
    val generateTask = project.tasks.register(
        "generateWinRTProjections",
        GenerateWinRTProjectionsTask::class.java,
        Action<GenerateWinRTProjectionsTask> { task ->
            configureProjectionTask(task, generatedJvmSources, generatedJvmAuthoringSources, prepareMetadataOnly = false)
            task.preparedMetadataManifest.set(
                prepareMetadataTask.flatMap { prepared ->
                    prepared.outputDirectory.file("kotlin-winrt-metadata/resolved-sources.tsv")
                },
            )
            task.authoringCandidatesFile.set(authoringCandidatesTask.flatMap { it.outputFile })
            task.dependsOn(authoringCandidatesTask)
        },
    )
    val nativeBusinessRoot = project.layout.buildDirectory.dir(NATIVE_BUSINESS_PROJECTION_ROOT)
    val nativeAuthoringTask = project.tasks.register("generateWinRTNativeAuthoring", GenerateWinRTProjectionsTask::class.java) { task ->
        // CsWinRT SourceGenerator2 emits local exports independently of imported projection
        // implementations. Native needs these bodies, but never a full JVM SDK rendering.
        configureProjectionTask(task, nativeBusinessRoot.map { it.dir("src") },
            nativeBusinessRoot.map { it.dir("authoring") }, prepareMetadataOnly = false)
        task.description = "Generates local Native authoring bodies without imported projection implementations."
        task.emitProjectionSources.set(false)
        task.emitJvmAuthoringHostExports.set(false)
        task.authoringTargetArtifactName.set(nativeAuthoringTargetArtifactName)
        task.preparedMetadataManifest.set(prepareMetadataTask.flatMap {
            it.outputDirectory.file("kotlin-winrt-metadata/resolved-sources.tsv")
        })
        task.authoringCandidatesFile.set(authoringCandidatesTask.flatMap { it.outputFile })
    }
    val referenceTask = project.tasks.register(
        "generateWinRTReferenceProjections", GenerateWinRTProjectionsTask::class.java,
    ) { task ->
        configureProjectionTask(task, project.layout.buildDirectory.dir("generated/kotlin-winrt/reference/src"),
            project.layout.buildDirectory.dir("generated/kotlin-winrt/reference/authoring"), prepareMetadataOnly = false)
        task.description = "Generates WinRT compilation declarations independently of implementation generation."
        task.referenceProjection.set(true)
        task.preparedMetadataManifest.set(prepareMetadataTask.flatMap {
            it.outputDirectory.file("kotlin-winrt-metadata/resolved-sources.tsv")
        })
        task.authoringCandidatesFile.set(authoringCandidatesTask.flatMap { it.outputFile })
        task.dependsOn(authoringCandidatesTask)
    }
    project.plugins.withId("org.jetbrains.kotlin.multiplatform") {
        referenceTask.configure { task ->
            task.emitJvmAuthoringHostExports.set(false)
            task.authoringTargetArtifactName.set(nativeAuthoringTargetArtifactName)
            task.additionalAuthoringTargetArtifactNames.set(authoringTargetArtifactName.map(::listOf))
        }
    }
    // The metadata preparation task feeds the generation task's prepared manifest. Keep all
    // NuGet inputs on that edge aligned so a task-level override cannot make preparation resolve
    // a different package set than the consumer that uses its manifest.
    prepareMetadataTask.configure { task ->
        task.nugetPackages.set(generateTask.flatMap { it.nugetPackages })
    }
    val previewSources = project.layout.buildDirectory.dir("generated/kotlin-winrt/xaml-sdk-preview/projections")
    val previewPackages = project.provider {
        allNuGetPackageSpecs(extension.packageReferences).filter {
            val id = it.substringBefore('@')
            if (extension.xaml.framework.get() == io.github.composefluent.winrt.runtime.XamlFramework.UWP) id.equals("Microsoft.UI.Xaml", true)
            else id.startsWith("Microsoft.WindowsAppSDK", true)
        }
    }
    val previewProjection = project.tasks.register("generateWinRTXamlSdkPreviewProjections", GenerateWinRTProjectionsTask::class.java) { task ->
        configureProjectionTask(task, previewSources,
            project.layout.buildDirectory.dir("generated/kotlin-winrt/xaml-sdk-preview/authoring"), prepareMetadataOnly = false)
        task.sourceRoots.setFrom(emptyList<Any>())
        task.metadataInputs.set(extension.metadataInputs.map { inputs -> inputs.filter {
            WinRTMetadataSource.parse(it) is WinRTMetadataSource.WindowsSdk
        } })
        task.metadataInputFiles.setFrom(emptyList<Any>())
        task.includeNamespaces.set(extension.xaml.framework.map { framework ->
            if (framework == io.github.composefluent.winrt.runtime.XamlFramework.UWP) listOf("Windows.UI.Xaml", "Microsoft.UI.Xaml") else listOf("Microsoft.UI.Xaml")
        })
        task.includeTypes.set(extension.xaml.framework.map { framework ->
            // The isolated inspector emits the same capture/hosting calls as project previews.
            io.github.composefluent.winrt.compiler.xaml.xamlCompilerSupportTypeNames(framework, previewHost = true)
        })
        // Maps is outside the presentation namespace and the inspector's typed
        // member table. The native XamlReader can still instantiate map controls;
        // the host does not need their Kotlin projection to traverse UIElement.
        task.excludeNamespaces.set(extension.xaml.framework.map { framework ->
            if (framework == io.github.composefluent.winrt.runtime.XamlFramework.UWP) listOf("Windows.UI.Xaml.Controls.Maps") else emptyList()
        })
        task.excludeTypes.set(emptyList())
        task.additionExcludeNamespaces.set(emptyList())
        task.generateWindowsSdkProjection.set(true)
        task.projectModel.set("application")
        task.authoringAssemblyName.set("KotlinWinUIXamlSdkPreview")
        task.authoringTargetArtifactName.set(extension.xaml.framework.map {
            if (it == io.github.composefluent.winrt.runtime.XamlFramework.UWP) "KotlinWinUIXamlPreview.exe" else "KotlinWinUIXamlSdkPreview.jar"
        })
        task.emitJvmAuthoringHostExports.set(extension.xaml.framework.map { it != io.github.composefluent.winrt.runtime.XamlFramework.UWP })
        task.generateSdkPreviewSources.set(true)
        task.nugetPackages.set(previewPackages)
    }
    val previewRuntime = project.configurations.create("kotlinWinRTXamlSdkPreviewRuntimeClasspath") { configuration ->
        configuration.isCanBeConsumed = false
        configuration.isCanBeResolved = true
        configuration.attributes.attribute(org.jetbrains.kotlin.gradle.plugin.KotlinPlatformType.attribute,
            org.jetbrains.kotlin.gradle.plugin.KotlinPlatformType.jvm)
        configuration.attributes.attribute(Usage.USAGE_ATTRIBUTE, project.objects.named(Usage::class.java, Usage.JAVA_RUNTIME))
        configuration.dependencies.add(project.dependencies.create(kotlinWinRTRuntimeClasspathDependency(project)))
        configuration.dependencies.add(project.dependencies.create(kotlinWinRTContractsClasspathDependency(project)))
        configuration.dependencies.add(project.dependencies.create(kotlinWinRTAuthoringRuntimeClasspathDependency(project)))
        configuration.dependencies.add(project.dependencies.create("org.jetbrains.kotlin:kotlin-stdlib:${project.getKotlinPluginVersion()}"))
        // Local/plugin-under-test runtime artifacts are file dependencies, so
        // their published transitive dependencies are not resolved by Gradle.
        // Use the exact libraries loaded by this toolkit's runtime dependency.
        listOf("kotlinx.coroutines.CoroutineScope", "kotlinx.io.files.Path", "kotlinx.io.bytestring.ByteString").forEach { type ->
            val library = requireNotNull(kotlinWinRTCodeSourceFile(type)) { "The toolkit runtime is missing $type" }
            configuration.dependencies.add(project.dependencies.create(project.files(library)))
        }
    }
    val previewCompiler = project.configurations.create("kotlinWinRTXamlSdkPreviewCompilerClasspath") { configuration ->
        configuration.isCanBeConsumed = false
        configuration.isCanBeResolved = true
        configuration.dependencies.add(project.dependencies.create("org.jetbrains.kotlin:kotlin-compiler-embeddable:${project.getKotlinPluginVersion()}"))
        configuration.dependencies.add(project.dependencies.create("org.jetbrains:annotations:13.0"))
    }
    previewProjection.configure { task -> task.generatorWorkerClasspath.from(previewCompiler) }
    val nativePreviewLibraries = project.configurations.create("kotlinWinRTXamlSdkPreviewNativeLibraries") { configuration ->
        configuration.isCanBeConsumed = false
        configuration.isCanBeResolved = true
        configuration.attributes.attribute(org.jetbrains.kotlin.gradle.plugin.KotlinPlatformType.attribute,
            org.jetbrains.kotlin.gradle.plugin.KotlinPlatformType.native)
        configuration.attributes.attribute(Usage.USAGE_ATTRIBUTE, project.objects.named(Usage::class.java, "kotlin-api"))
        configuration.attributes.attribute(org.gradle.api.attributes.Attribute.of("org.jetbrains.kotlin.native.target", String::class.java), "mingw_x64")
        configuration.attributes.attribute(KAR_STATE, KAR_PLATFORM_ARTIFACTS)
        configuration.dependencies.add(project.dependencies.create(kotlinWinRTNativeLibraryDependency(project, ":winrt-runtime", "winrt-runtime")))
        configuration.dependencies.add(project.dependencies.create(kotlinWinRTNativeLibraryDependency(project, ":winrt-authoring", "winrt-authoring")))
    }
    val previewNativeHome = project.provider {
        project.extensions.findByType(KotlinMultiplatformExtension::class.java)?.targets?.withType(KotlinNativeTarget::class.java)
            ?.firstOrNull { it.isMingwX64Target() }?.let { project.kotlinNativeHome().get() }
            ?: project.providers.gradleProperty("kotlin.native.home").orNull.orEmpty()
    }
    configureWinUIXamlSdkPreview(project, extension, previewProjection,
        previewCompiler, compilerPluginClasspath, previewRuntime,
        nativePreviewLibraries, previewNativeHome,
        previewPackages, windowsSdkRegistryRoots,
        configuredJvmToolchainHome(project, extension.application), currentWindowsRuntimeIdentifier())
    // A build script may narrow the legacy generateWinRTProjections.sourceRoots
    // collection after plugin application. Resolve that collection lazily from the
    // scanner task so the compatibility DSL still controls the source scan without
    // making the projection task itself source-sensitive.
    authoringCandidatesTask.configure { task ->
        task.sourceRoots.setFrom(
            project.provider {
                filterPluginOwnedAuthoringSourceRoots(generateTask.get().sourceRoots.files, extension.generatedSourceRoots.get())
            },
        )
    }
    val mergeCompilerSupportTask = project.tasks.register(
        "mergeWinRTCompilerSupport",
        MergeWinRTCompilerSupportTask::class.java,
        Action<MergeWinRTCompilerSupportTask> { task ->
            task.xamlFramework.set(extension.xaml.framework)
            task.group = "kotlin-winrt"
            task.description = "Merges Kotlin WinRT compiler support tables from this project and WinRT dependencies."
            task.localCompilerSupportManifest.set(
                generateTask.flatMap { generator ->
                    generator.outputDirectory.file("kotlin-winrt-support/compiler-support.tsv")
                },
            )
            task.outputDirectory.set(project.layout.buildDirectory.dir("generated/kotlin-winrt/compiler-support/merged"))
            task.emitXamlComponentResourceSources.set(
                extension.applicationEnabled,
            )
            task.dependsOn(generateTask)
        },
    )
    val referenceSupportTask = project.tasks.register(
        "mergeWinRTReferenceCompilerSupport", MergeWinRTCompilerSupportTask::class.java,
    ) { task ->
        task.group = "kotlin-winrt"
        task.description = "Merges compiler contracts without generating projection implementations."
        task.xamlFramework.set(extension.xaml.framework)
        task.localCompilerSupportManifest.set(referenceTask.flatMap {
            it.outputDirectory.file("kotlin-winrt-support/compiler-support.tsv")
        })
        task.outputDirectory.set(project.layout.buildDirectory.dir("generated/kotlin-winrt/reference/compiler-support"))
        task.emitXamlComponentResourceSources.set(extension.applicationEnabled)
    }
    val nativeSupportTask = project.tasks.register("mergeWinRTNativeCompilerSupport", MergeWinRTCompilerSupportTask::class.java) { task ->
        task.group = "kotlin-winrt"
        task.description = "Merges imported compiler contracts with local Native authoring support."
        task.xamlFramework.set(extension.xaml.framework)
        task.localCompilerSupportManifest.set(referenceTask.flatMap {
            it.outputDirectory.file("kotlin-winrt-support/compiler-support.tsv")
        })
        task.additionalLocalCompilerSupportManifests.from(nativeAuthoringTask.flatMap {
            it.outputDirectory.file("kotlin-winrt-support/compiler-support.tsv")
        })
        task.outputDirectory.set(nativeBusinessRoot.map { it.dir("compiler-support") })
        task.emitXamlComponentResourceSources.set(extension.applicationEnabled)
    }
    val implementation = ProjectionProducer(generateTask, mergeCompilerSupportTask)
    val reference = ProjectionProducer(referenceTask, referenceSupportTask)
    val nativeAuthoring = ProjectionProducer(nativeAuthoringTask, nativeSupportTask)
    // Redirected producer outputs can be outside the reserved generated/kotlin-winrt tree.
    // KGP also copies source roots through Java and target-specific source sets.
    // Filter by physical origin so user resources in the same archive survive.
    val generatedRoots = ProjectionSourceRoots(project, *listOf(implementation, reference, nativeAuthoring)
        .flatMap { listOf(it.sources, it.authoringSources, it.supportSources) }.toTypedArray())
    project.tasks.withType(Jar::class.java)
        .matching { it.name.endsWith("SourcesJar") || it.name == "sourcesJar" }
        .configureEach { jar ->
            jar.exclude { entry ->
                !entry.isDirectory && entry.file.extension !in setOf("kt", "java") && entry.file in generatedRoots
            }
        }
    for (producer in listOf(implementation, reference)) {
        for (root in listOf(producer.sources, producer.authoringSources, producer.supportSources)) {
            extension.generatedSourceRoots.add(root.map { it.asFile.toPath().toAbsolutePath().normalize() })
        }
    }
    if (project.plugins.hasPlugin("winrt.prebuilt-projection")) {
        val overlays = project.tasks.register("generateWinRTSdkBusinessOverlays", GenerateWinRTSdkOverlaysTask::class.java) { task ->
            task.bindReference(referenceTask.flatMap { it.outputDirectory })
            task.outputDirectory.set(project.layout.buildDirectory.dir("generated/kotlin-winrt-sdk-overlays"))
        }
        val replacedRoots = ProjectionSourceRoots(project, project.layout.buildDirectory.dir("generated/kotlin-winrt/src"),
            implementation.sources, reference.sources)
        project.tasks.withType(KotlinJvmCompile::class.java).configureEach { task ->
            if (compileUsesSdkOverlaySources(project, task.name) && task.name !in nonJvmTargetCompileTaskNames(project)) {
                task.exclude { it.file in replacedRoots }
                task.source(overlays.flatMap { it.outputDirectory })
            }
        }
    }
    project.tasks.withType(GenerateWinRTCompilerAuthoredTypeDetailsTask::class.java).configureEach { task ->
        task.windowsSdkRegistryRoots.set(windowsSdkRegistryRoots)
    }

    // The reference producer supplies both declarations and support. Business compilers
    // must not choose one from each output tree, or pull JVM bodies into Native compilation.
    fun configureProjectionCompilers(multiplatform: Boolean) {
        // The initializer name includes the registrar owner. KMP shares the generated
        // projection across targets, even when the JVM host has a custom JAR name.
        val projectionOwner = if (multiplatform) nativeAuthoringTargetArtifactName else authoringTargetArtifactName
        configureKotlinWinRTCompilerPluginClasspath(project)
        configureKotlinWinRTCompilerPluginOptions(
            project = project,
            authoringAssemblyName = project.provider { project.name },
            staticProjectionSupportOwnerArtifactName = projectionOwner,
            jvmToolchainVersion = extension.application.jvmToolchainVersion,
        ) { task ->
            when {
                task.name.startsWith("compileWinRTProjectionReferenceKotlin") ||
                    compileUsesSdkOverlaySources(project, task.name) -> reference
                task is KotlinNativeCompile && !taskNameOwnsStaticProjectionSupport(task.name) -> nativeAuthoring
                else -> implementation
            }
        }
        configureStandaloneWinRTJvmProjectionCompilation(
            project = project,
            implementation = implementation,
            reference = reference,
            projectionAuthoringTargetArtifactName = authoringTargetArtifactName,
            projectionSupportOwnerArtifactName = projectionOwner,
            compilerPluginClasspath = compilerPluginClasspath,
        )
    }

    project.plugins.withId("org.jetbrains.kotlin.jvm") {
        generateTask.configure { task ->
            task.outputDirectory.set(generatedJvmSources)
            task.authoringTypeDetailsOutputDirectory.set(generatedJvmAuthoringSources)
            task.emitJvmAuthoringHostExports.set(true)
        }
        addGeneratedSourcesToKotlinMain(project,
            projectionBusinessSourceDirectory(project, implementation.authoringSources, reference.authoringSources))
        addGeneratedSourcesToKotlinMain(project,
            projectionBusinessSourceDirectory(project, implementation.sources, reference.sources).map { it.dir("authoring-support") })
        configureProjectionCompilers(multiplatform = false)
        configureWinRTAuthoredCandidateValidation(project, extension.packageReferences, implementation, nativeAuthoring)
    }

    project.plugins.withId("org.jetbrains.kotlin.multiplatform") {
        configureKotlinWinRTMultiplatformWinuiSourceSet(project)
        generateTask.configure { task ->
            task.outputDirectory.set(generatedKmpWinuiSources)
            task.authoringTypeDetailsOutputDirectory.set(generatedKmpWinuiAuthoringSources)
            task.legacyOutputDirectories.from(
                generatedJvmSources,
                generatedKmpCommonSources,
                generatedLegacyMainSources,
                generatedJvmAuthoringSources,
                generatedKmpCommonAuthoringSources,
                generatedLegacyMainAuthoringSources,
                project.layout.buildDirectory.dir("generated/kotlin-winrt-native-authoring-host"),
            )
            task.emitJvmAuthoringHostExports.set(false)
            task.authoringTargetArtifactName.set(nativeAuthoringTargetArtifactName)
            task.additionalAuthoringTargetArtifactNames.set(authoringTargetArtifactName.map(::listOf))
        }
        val businessSources = projectionBusinessSourceDirectory(project, implementation.sources, reference.sources)
        addGeneratedProjectionSourcesToKotlinMultiplatformWinuiMain(project, businessSources)
        addGeneratedSourcesToKotlinMultiplatformWinuiMain(project, businessSources.map { it.dir("authoring-support") })
        addGeneratedProjectionSourcesToKotlinMultiplatformWinuiMain(project,
            projectionBusinessSourceDirectory(project, implementation.supportSources, reference.supportSources))
        // The source scanner retains the original fragment on every candidate.
        // TypeDetails for a JVM-only class must remain in that JVM fragment.
        project.afterEvaluate {
            val authoredSourceSets = winRTMainSourceSets(project)
            authoredSourceSets.forEach { sourceSet ->
                sourceSet.kotlin.srcDir(projectionBusinessSourceDirectory(project, implementation.authoringSources,
                    reference.authoringSources).map { it.dir("sourceSets/${sourceSet.name}") })
            }
            // Other targets can share a fragment such as commonMain. Its TypeDetails
            // are the only generated sources they read, independently of compiler support.
            val authoringProducer = if (project.plugins.hasPlugin("winrt.prebuilt-projection") ||
                projectionIdeImport(project).get()) referenceTask else generateTask
            project.extensions.getByType(KotlinMultiplatformExtension::class.java).targets
                .filterNot { it.isWinRTTarget() }.forEach { target ->
                    target.compilations.filter { it.allKotlinSourceSets.any(authoredSourceSets::contains) }
                        .forEach { compilation ->
                            compilation.compileTaskProvider.configure { task ->
                                if (task is KotlinJvmCompile || task is KotlinNativeCompile) task.dependsOn(authoringProducer)
                            }
                        }
                }
        }
        configureProjectionCompilers(multiplatform = true)
        configureStandaloneWinRTNativeProjectionCompilation(project, implementation, reference, nativeAuthoring)
        // The generated authoring sources are added to every main source set of the WinRT
        // targets, so the metadata compilation of each shared one reads them as well.
        project.tasks.matching { task -> isKotlinMetadataCompileTask(task.name) }.configureEach(Action<Task> { task ->
            if (project.plugins.hasPlugin("winrt.prebuilt-projection")) {
                task.dependsOn(referenceTask, referenceSupportTask)
            } else {
                task.dependsOn(generateTask, mergeCompilerSupportTask)
            }
        })
        project.tasks.withType(Jar::class.java)
            .matching { task -> task.name.endsWith("SourcesJar") || task.name == "sourcesJar" }
            .configureEach(Action<Jar> { task ->
                if (project.plugins.hasPlugin("winrt.prebuilt-projection")) {
                    task.dependsOn(referenceTask, referenceSupportTask)
                } else {
                    task.dependsOn(generateTask, mergeCompilerSupportTask)
                }
            })
        configureWinRTAuthoredCandidateValidation(project, extension.packageReferences, implementation, nativeAuthoring)
    }

    project.plugins.withId("java") {
        project.extensions.configure(SourceSetContainer::class.java, Action<SourceSetContainer> {
            it.getByName("main").java.srcDir(
                conditionalGeneratedProjectionSourceDirectory(project,
                    projectionBusinessSourceDirectory(project, implementation.sources, reference.sources)),
            )
        })
        project.tasks.matching { task -> task.name == "compileJava" }.configureEach(Action<Task> { task ->
            task.dependsOn(generateTask)
        })
    }

    configureWinUIXamlPipeline(
        project, extension, authoringSourceRoots,
        prepareMetadataTask.flatMap { it.outputDirectory.file("kotlin-winrt-metadata/resolved-sources.tsv") },
        prepareMetadataTask.flatMap { it.outputDirectory.file("kotlin-winrt-authoring/metadata-index.tsv") },
        authoringCandidatesTask, compilerPluginClasspath,
    )

    // KGP requests prepareKotlinIdeaImport during IDE import. Task-backed metadata must be
    // prepared through Gradle's dependency graph, never by invoking producer actions here.
    project.tasks.matching { it.name == "prepareKotlinIdeaImport" || it.name == "ideaModule" }
        .configureEach { it.dependsOn(referenceTask, referenceSupportTask) }

}

internal fun explicitMetadataInputFiles(inputs: List<String>): List<File> =
    inputs.mapNotNull { input ->
        when (val source = runCatching { WinRTMetadataSource.parse(input) }.getOrNull()) {
            is WinRTMetadataSource.PathSource -> source.path.toFile()
            is WinRTMetadataSource.NuGetPackage -> source.packagePath.toFile()
            else -> null
        }
    }.filter { it.exists() }

internal fun allNuGetPackageSpecs(extension: PackageReferencesConfiguration): List<String> =
    (extension.nugetPackages.map { pkg ->
        "${pkg.packageId}@${pkg.version.get()}"
    } + metadataNuGetPackageSpecs(extension)).distinct()

internal fun projectionNuGetPackageSpecs(extension: PackageReferencesConfiguration): List<String> =
    (extension.nugetPackages
        .filter { pkg -> pkg.generateProjection }
        .map { pkg -> "${pkg.packageId}@${pkg.version.get()}" } + metadataNuGetPackageSpecs(extension)).distinct()

private fun metadataNuGetPackageSpecs(extension: PackageReferencesConfiguration): List<String> =
    extension.metadataInputs.get().map(WinRTMetadataSource::parse)
        .filterIsInstance<WinRTMetadataSource.NuGetPackageReference>()
        .map { source -> "${source.packageId}@${source.version}" }

internal fun kotlinWinRTLocalGenerationRequired(
    project: Project,
    extension: PackageReferencesConfiguration,
): Provider<Boolean> {
    // Decide task edges from the DSL only. WinMD loading and dependency-surface subtraction
    // belong to generation, not configuration or task-graph calculation. An explicitly
    // selected projection retains its existing owner-scoped support anchor when dependencies
    // own every projected type, so Native still produces the declared module artifact.
    fun declaredSelection(): Boolean =
        extension.metadataInputs.get().isNotEmpty() ||
            extension.includeNamespaces.get().isNotEmpty() ||
            extension.includeTypes.get().isNotEmpty() ||
            extension.generateWindowsSdkProjection.get() ||
            projectionNuGetPackageSpecs(extension).isNotEmpty()
    val decided = memoizedBooleanProvider(project, ::declaredSelection)
    return project.provider {
        if (project.isBeingConfigured()) declaredSelection() else decided.get()
    }
}

@Suppress("UNCHECKED_CAST")
internal fun kotlinWinRTLocalGenerationRequired(project: Project): Provider<Boolean> =
    project.extensions.extraProperties.properties["kotlinWinRTLocalGenerationRequired"] as? Provider<Boolean>
        ?: project.provider { false }

internal fun windowsSdkRegistryRootsProvider(project: Project): Provider<List<String>> =
    project.providers.of(WindowsSdkRegistryRootsValueSource::class.java) {}

internal fun localAuthoredHostManifestFiles(project: Project, manifestFile: Provider<RegularFile>) =
    project.files(manifestFile)
        .filter(::authoredHostManifestDeclaresActivatableClasses)

internal fun taskNameOwnsStaticProjectionSupport(taskName: String): Boolean =
    taskName.startsWith("compileKotlinWinRTProjection", ignoreCase = true) ||
        taskName.startsWith("compileWinRTProjectionReferenceKotlin", ignoreCase = true) ||
        taskName.startsWith("compileWinRTProjectionKotlin", ignoreCase = true)

internal fun KotlinJvmCompile.isKotlinJvmTestCompileTask(): Boolean =
    name.startsWith("compileTestKotlin", ignoreCase = true) ||
        name.startsWith("compileKotlin", ignoreCase = true) &&
        name.endsWith("Test", ignoreCase = true)

internal fun KotlinJvmCompile.kotlinWinRTProjectionTaskName(): String {
    val suffix = when {
        name.startsWith("compileTestKotlin", ignoreCase = true) ->
            name.substring("compileTestKotlin".length)
        name.startsWith("compileKotlin", ignoreCase = true) &&
            name.endsWith("Test", ignoreCase = true) ->
            name.substring("compileKotlin".length, name.length - "Test".length)
        else -> error("Not a Kotlin JVM test compilation: $name")
    }
    return "compileKotlinWinRTProjection$suffix"
}

internal fun Test.kotlinWinRTProjectionTaskName(): String {
    val normalizedName = name.takeIf { it.isNotBlank() } ?: return "compileKotlinWinRTProjection"
    val suffix = normalizedName
        .removeSuffix("Test")
        .takeUnless { it.equals("test", ignoreCase = true) }
        ?.replaceFirstChar(Char::uppercaseChar)
        .orEmpty()
    return "compileKotlinWinRTProjection$suffix"
}

internal fun configureWinAppRestoreInputFiles(
    project: Project,
    task: RestoreWinAppDependenciesTask,
    extension: PackageReferencesConfiguration,
) {
    task.nugetConfigHierarchyFiles.from(
        project.providers.of(NuGetConfigHierarchyValueSource::class.java) {
            it.parameters.baseDirectory.set(
                extension.nugetConfigDirectory.map { directory -> directory.asFile.absolutePath }
                    .orElse(extension.nugetConfigFile.map { file -> file.asFile.parentFile.absolutePath })
                    .orElse(project.projectDir.absolutePath),
            )
            it.parameters.userConfigFile.set(
                project.providers.environmentVariable("APPDATA").filter(String::isNotBlank).map { appData ->
                    File(appData, "NuGet/NuGet.Config").absolutePath
                },
            )
        },
    )
}
