@file:OptIn(io.github.composefluent.winrt.runtime.InternalWinRTApi::class)

package io.github.composefluent.windows.toolkit.gradle

import io.github.composefluent.winrt.metadata.WinRTMetadataSource
import io.github.composefluent.winrt.metadata.WindowsSdkRootDiscovery
import org.gradle.api.Action
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.Task
import org.gradle.api.attributes.Attribute
import org.gradle.api.attributes.Usage
import org.gradle.api.component.AdhocComponentWithVariants
import org.gradle.api.file.Directory
import org.gradle.api.provider.Provider
import org.gradle.api.tasks.TaskProvider
import org.jetbrains.kotlin.gradle.dsl.KotlinMultiplatformExtension
import org.jetbrains.kotlin.gradle.plugin.getKotlinPluginVersion
import org.jetbrains.kotlin.gradle.plugin.mpp.KotlinNativeTarget
import java.io.File
import java.nio.file.Path
import java.nio.file.Files
import org.gradle.jvm.toolchain.JavaLanguageVersion
import org.gradle.jvm.toolchain.JavaToolchainService
import org.gradle.jvm.toolchain.JavaToolchainSpec
import org.jetbrains.kotlin.gradle.targets.jvm.KotlinJvmTarget
import kotlin.io.path.isDirectory

abstract class KotlinWindowsToolkitPlugin : Plugin<Project> {
    @get:javax.inject.Inject
    abstract val toolingModelRegistry: org.gradle.tooling.provider.model.ToolingModelBuilderRegistry

    override fun apply(project: Project) {
        toolingModelRegistry.register(WinRTIdeModelBuilder())
        listOf("org.jetbrains.kotlin.jvm", "org.jetbrains.kotlin.multiplatform").forEach { kotlinPlugin ->
            project.pluginManager.withPlugin(kotlinPlugin) {
                KotlinWinRTCompilerVersions.validate(project.getKotlinPluginVersion())
            }
        }
        val extension = project.extensions.create("windows", WindowsExtension::class.java, project)
        configureWinAppCommands(project, extension)
        configureMingwDesktopLinkOptions(project, extension)
        val windowsSdkRegistryRoots = windowsSdkRegistryRootsProvider(project)
        extension.windowsSdkVersion.convention(project.providers.of(WindowsSdkVersionValueSource::class.java) {
            it.parameters.registryRoots.set(windowsSdkRegistryRoots)
        })
        extension.application.maxVersionTested.convention(extension.windowsSdkVersion)
        configureWinRTRuntimeDependency(project)
        configureWinRTGeneration(project, extension, windowsSdkRegistryRoots)
        configureWinRTLibraryModel(project, extension, windowsSdkRegistryRoots)
        configureWinAppModel(project, extension, windowsSdkRegistryRoots)
        configureAppxResourceGeneration(project, extension)
    }
}

const val KOTLIN_WINRT_IDENTITY_CONFIGURATION: String = "kotlinWinRTIdentity"

const val KOTLIN_WINRT_IDENTITY_ELEMENTS_CONFIGURATION: String = "kotlinWinRTIdentityElements"

const val KOTLIN_WINRT_COMPILER_PLUGIN_CONFIGURATION: String = "kotlinWinRTCompilerPlugin"

const val KOTLIN_WINRT_GENERATOR_WORKER_CONFIGURATION: String = "kotlinWinRTGeneratorWorker"

private const val KOTLIN_WINRT_AUTHORING_SCANNER_CONFIGURATION: String = "kotlinWinRTAuthoringScanner"

const val KOTLIN_WINRT_IDENTITY_USAGE: String = "kotlin-winrt-identity"

internal val KOTLIN_WINRT_IDENTITY_PURPOSE_ATTRIBUTE: Attribute<String> =
    Attribute.of("io.github.composefluent.winrt.identity-purpose", String::class.java)

const val KOTLIN_APPX_RESOURCES_ELEMENTS_CONFIGURATION: String = "kotlinAppxResourcesElements"

const val KOTLIN_APPX_RESOURCES_CONFIGURATION: String = "kotlinAppxResources"

const val KOTLIN_APPX_RESOURCES_USAGE: String = "kotlin-appx-resources"

const val WINDOWS_PACKAGE_RUNTIME_ASSETS_DIRECTORY: String = "windows-package-runtime-assets"

internal val KOTLIN_APPX_RESOURCE_TARGET_ATTRIBUTE: Attribute<String> =
    Attribute.of("io.github.composefluent.winrt.appx-resource-target", String::class.java)

internal const val KOTLIN_WINRT_COMPILER_PLUGIN_ID: String = "io.github.composefluent.winrt.compiler"

internal const val KOTLIN_WINRT_LIBRARY_DEPENDENCY_IDENTITY_CONFIGURATION: String = "kotlinWinRTLibraryDependencyIdentity"

// Projection and semantic intermediates do not own packaged application resources.
internal val KOTLIN_WINRT_INTERNAL_COMPILATIONS = setOf(
    "winRTProjection", "winRTProjectionReference", "winRTXamlSemantic", "winRTXamlLibrarySemantic",
)

/** Resolves a complete JDK for JVM host generation instead of inheriting the daemon JVM. */
internal fun configuredJvmToolchainHome(
    project: Project,
    options: WinAppOptions,
): Provider<String> {
    // Android Studio can run Gradle on JBR even when its local build JDK is configured.
    // Track the file through Gradle so a JDK change also invalidates configuration cache.
    val localJavaProperties = project.providers.fileContents(
        project.rootProject.layout.projectDirectory.file(".gradle/config.properties"),
    ).asText.orElse("")
    return project.provider {
        val service = project.extensions.findByType(JavaToolchainService::class.java)
            ?: throw org.gradle.api.GradleException(
                "Gradle Java toolchain service is unavailable; cannot build the Kotlin/WinRT JVM host. " +
                    "Apply a Kotlin/JVM or Java plugin with toolchain support.",
            )
        val launcher = service.launcherFor(Action<JavaToolchainSpec> { spec ->
            spec.languageVersion.set(JavaLanguageVersion.of(options.jvmToolchainVersion.get()))
        }).get()
        resolveJvmDevelopmentKitHome(
            selectedHome = launcher.metadata.installationPath.asFile.toPath(),
            expectedJavaMajor = options.jvmToolchainVersion.get(),
            fallbackHomes = jvmDevelopmentKitFallbackHomes(localProperties = localJavaProperties.get()),
        ).toString()
    }
}

fun Project.registerWinAppHostRunTask(
    name: String,
): TaskProvider<RunWinAppHostTask> =
    registerWinAppHostRunTask(name, Action {})

fun Project.registerWinAppHostRunTask(
    name: String,
    configure: Action<in RunWinAppHostTask>,
): TaskProvider<RunWinAppHostTask> {
    val application = extensions.getByType(WindowsExtension::class.java).application
    require(application.variants.isEmpty()) {
        "Named applications require application.variants.named(\"name\") { runTask(...) } to select a host."
    }
    val jvmVariants = defaultWinAppVariants(this)
        .filter { variant -> variant.kind == WinAppVariantKind.Jvm }
    require(jvmVariants.size == 1) {
        "A custom JVM run task requires exactly one matching JVM target variant. " +
            "Use a named application or run the generated runWinAppHost<Target><Compilation> task."
    }
    val applicationHostTask = tasks.named(
        "buildWinAppHost${winAppTaskSuffix(jvmVariants.single())}",
        BuildWinAppHostTask::class.java,
    )
    return registerWinAppHostRunTask(name, applicationHostTask, configure)
}

private fun configureWinRTRuntimeDependency(
    project: Project,
    includeAuthoring: Boolean = true,
) {
    val configuredRuntimeConfigurations = mutableSetOf<String>()
    val configuredAuthoringConfigurations = mutableSetOf<String>()
    fun addRuntimeDependency(configurationName: String) {
        if (configuredRuntimeConfigurations.add(configurationName)) {
            project.dependencies.add(
                configurationName,
                kotlinWinRTRuntimeDependency(project),
            )
        }
    }
    fun addAuthoringDependency(configurationName: String) {
        if (configuredAuthoringConfigurations.add(configurationName)) {
            project.dependencies.add(
                configurationName,
                kotlinWinRTAuthoringDependency(project),
            )
        }
    }
    project.configurations
        .matching { configuration -> configuration.name == "implementation" }
        .configureEach { configuration ->
            addRuntimeDependency(configuration.name)
            if (includeAuthoring) {
                addAuthoringDependency(configuration.name)
            }
        }
    project.plugins.withId("org.jetbrains.kotlin.multiplatform") {
        project.extensions.configure(KotlinMultiplatformExtension::class.java) { kotlin ->
            kotlin.sourceSets.matching { sourceSet -> sourceSet.name == "winuiMain" }.configureEach { sourceSet ->
                addRuntimeDependency(sourceSet.implementationConfigurationName)
                if (includeAuthoring) {
                    addAuthoringDependency(sourceSet.implementationConfigurationName)
                }
            }
            kotlin.targets.withType(KotlinJvmTarget::class.java).configureEach { target ->
                target.compilations.configureEach { compilation ->
                    // Named applications may select standalone auxiliary compilations
                    // which do not inherit the main source set's runtime dependencies.
                    val sourceSet = compilation.defaultSourceSet
                    addRuntimeDependency(sourceSet.implementationConfigurationName)
                    if (includeAuthoring) {
                        addAuthoringDependency(sourceSet.implementationConfigurationName)
                    }
                }
            }
        }
    }
}

internal fun configureWinRTLibraryModel(
    project: Project,
    extension: WindowsExtension,
    windowsSdkRegistryRoots: Provider<List<String>>,
) {
    project.extensions.extraProperties["kotlinWinRTModel"] = project.provider {
        if (extension.applicationEnabled.get()) "application" else "library"
    }
    fun registerIdentityTask(name: String) = project.tasks.register(
        name,
        GenerateWinRTIdentityTask::class.java,
        Action<GenerateWinRTIdentityTask> { task ->
            task.group = "kotlin-winrt"
            task.description = "Writes Kotlin WinRT projection identity metadata for downstream application packaging."
            task.outputFile.set(project.layout.buildDirectory.file("generated/kotlin-winrt/identity/kotlin-winrt.json"))
            task.metadataInputs.set(extension.metadataInputs)
            task.includeNamespaces.set(extension.includeNamespaces)
            task.includeTypes.set(extension.includeTypes)
            task.excludeNamespaces.set(extension.excludeNamespaces)
            task.excludeTypes.set(extension.excludeTypes)
            task.additionExcludeNamespaces.set(extension.additionExcludeNamespaces)
            task.windowsSdkDeclared.set(extension.windowsSdkDeclared)
            task.windowsSdkVersion.set(extension.windowsSdkVersion)
            task.includeWindowsSdkExtensions.set(extension.includeWindowsSdkExtensions)
            task.nugetPackages.set(
                project.provider {
                    allNuGetPackageSpecs(extension.packageReferences)
                },
            )
            task.runtimeAssets.set(extension.runtimeAssets)
            task.runtimeAssetFiles.from(extension.runtimeAssets)

            val projection = project.tasks.named(
                if (name == "prepareWinRTIdentity" || project.plugins.hasPlugin("winrt.prebuilt-projection"))
                    "generateWinRTReferenceProjections" else "generateWinRTProjections",
                GenerateWinRTProjectionsTask::class.java,
            )
            // A different source set, assembly name or JAR version may still exist under build/.
            // Only the selected producer defines this publication. Explicit user inputs remain additive.
            fun output(relative: String) = projection.flatMap { it.outputDirectory.file(relative) }
            task.projectionRegistrarFiles.from(output("kotlin-winrt-support/projection-registrar.tsv"))
            task.typeShapeDescriptorFiles.from(output("kotlin-winrt-support/type-shape-descriptors.tsv"))
            task.sourceAdditionManifestFiles.from(output("kotlin-winrt-support/source-additions.tsv"))
            task.compilerSupportManifestFiles.from(output("kotlin-winrt-support/compiler-support.tsv"))
            task.generationInputContractFiles.from(output("kotlin-winrt-support/projection-input-contract.tsv"))
            task.authoringMetadataIndexFiles.from(output("kotlin-winrt-authoring/metadata-index.tsv"))
            task.authoredMetadataFiles.from(projection.map { producer ->
                producer.outputDirectory.get().file("kotlin-winrt-authoring/${producer.authoringAssemblyName.get()}.winmd")
            })
            task.authoredHostManifestFiles.from(projection.map { producer ->
                val root = producer.outputDirectory.get().dir("kotlin-winrt-authoring")
                authoringHostManifestNames(
                    producer.authoringAssemblyName.get(), producer.authoringTargetArtifactName.get(),
                    producer.additionalAuthoringTargetArtifactNames.get(),
                ).values.map(root::file)
            })
            task.dependsOn(projection)
        },
    )

    val identityTask = registerIdentityTask("generateWinRTIdentity")
    // CsWinRTIncludeProjection consumes metadata before compilation. Keep that boundary
    // separate from packaging identities, which can embed linked authored DLLs.
    val projectionIdentityTask = registerIdentityTask("prepareWinRTIdentity").apply {
        configure { task ->
            task.description = "Prepares WinRT identity metadata for projection generation and IDE import."
            task.outputFile.set(project.layout.buildDirectory.file("generated/kotlin-winrt/identity/projection.json"))
        }
    }

    val projectionIdentityElements = project.configurations.create("kotlinWinRTProjectionIdentityElements") {
        it.isCanBeConsumed = true
        it.isCanBeResolved = false
        it.attributes.attribute(Usage.USAGE_ATTRIBUTE, project.objects.named(Usage::class.java, KOTLIN_WINRT_IDENTITY_USAGE))
        it.attributes.attribute(KOTLIN_WINRT_IDENTITY_PURPOSE_ATTRIBUTE, "projection")
        it.outgoing.artifact(projectionIdentityTask.flatMap { task -> task.outputFile }) { artifact ->
            artifact.type = "json"
            artifact.extension = "json"
            artifact.classifier = "winrt-projection-identity"
        }
    }

    val identityElements = project.configurations.create(
        KOTLIN_WINRT_IDENTITY_ELEMENTS_CONFIGURATION,
        Action { configuration ->
            configuration.isCanBeConsumed = true
            configuration.isCanBeResolved = false
            configuration.attributes.attribute(
                Usage.USAGE_ATTRIBUTE,
                project.objects.named(Usage::class.java, KOTLIN_WINRT_IDENTITY_USAGE),
            )
            configuration.outgoing.artifact(identityTask.flatMap { it.outputFile }, Action { artifact ->
                artifact.builtBy(identityTask)
                artifact.type = "json"
            })
        },
    )
    val appxResourceArtifactTask = project.tasks.register(
        "packageAppxResources",
        GenerateAppxResourcesArtifactTask::class.java,
        Action<GenerateAppxResourcesArtifactTask> { task ->
            task.group = "windows-package"
            task.description = "Packages this module's AppX resources for downstream WinApp consumers."
            task.outputFile.set(project.layout.buildDirectory.file("libs/${project.name}-appx-resources.zip"))
            task.resourceRoots.set(project.provider { appxResourceArtifactRoots(project).map(Path::toString) })
            task.resourceInputs.from(
                project.provider { appxResourceFiles(appxResourceArtifactRoots(project)).map(Path::toFile) },
            )
        },
    )
    val appxResourceElements = project.configurations.create(
        KOTLIN_APPX_RESOURCES_ELEMENTS_CONFIGURATION,
        Action { configuration ->
            configuration.isCanBeConsumed = true
            configuration.isCanBeResolved = false
            configuration.attributes.attribute(
                Usage.USAGE_ATTRIBUTE,
                project.objects.named(Usage::class.java, KOTLIN_APPX_RESOURCES_USAGE),
            )
            configuration.outgoing.artifact(appxResourceArtifactTask.flatMap { it.outputFile }, Action { artifact ->
                artifact.builtBy(appxResourceArtifactTask)
                artifact.type = "zip"
            })
        },
    )
    val dependencyAppxResources = project.configurations.create(
        KOTLIN_APPX_RESOURCES_CONFIGURATION,
        Action { configuration ->
            configuration.isCanBeConsumed = false
            configuration.isCanBeResolved = true
            configuration.attributes.attribute(
                Usage.USAGE_ATTRIBUTE,
                project.objects.named(Usage::class.java, KOTLIN_APPX_RESOURCES_USAGE),
            )
        },
    )
    project.plugins.withId("maven-publish") {
        project.components.withType(AdhocComponentWithVariants::class.java).configureEach { component ->
            component.addVariantsFromConfiguration(appxResourceElements) { details ->
                if (project.plugins.hasPlugin("org.jetbrains.kotlin.multiplatform")) details.skip() else details.mapToOptional()
            }
        }
    }
    project.plugins.withId("org.jetbrains.kotlin.multiplatform") {
        appxResourceElements.isCanBeConsumed = false
    }
    project.plugins.withId("maven-publish") {
        project.components.withType(AdhocComponentWithVariants::class.java).configureEach { component ->
            // Maven consumers need the same pre-compilation contract as project
            // references. Packaging identity can gain XAML/authoring payloads later.
            component.addVariantsFromConfiguration(projectionIdentityElements) { details ->
                details.mapToOptional()
            }
            component.addVariantsFromConfiguration(identityElements) { details ->
                details.mapToOptional()
            }
        }
    }
    val dependencyIdentities = project.configurations.create(
        KOTLIN_WINRT_LIBRARY_DEPENDENCY_IDENTITY_CONFIGURATION,
        Action { configuration ->
            configuration.isCanBeConsumed = false
            configuration.isCanBeResolved = true
            configuration.attributes.attribute(KOTLIN_WINRT_IDENTITY_PURPOSE_ATTRIBUTE, "projection")
            configuration.attributes.attribute(
                Usage.USAGE_ATTRIBUTE,
                project.objects.named(Usage::class.java, KOTLIN_WINRT_IDENTITY_USAGE),
            )
        },
    )
    // CsWinRT passes the transitive ReferencePathWithRefAssemblies to discovery.
    // Forward SDK identities through intermediate libraries too, so their recorded
    // dependency owners resolve without repeating SDK declarations downstream.
    configureWinRTIdentityProjectDependencies(project, identityElements, includeExternalModules = true)
    configureWinRTIdentityProjectDependencies(project, projectionIdentityElements, includeExternalModules = true)
    configureWinRTIdentityProjectDependencies(project, dependencyIdentities, includeExternalModules = true)
    // A plain Java/Kotlin library has one generic resource variant rather than target-specific
    // KMP variants. Mirror its ordinary source dependencies into that optional variant so Maven
    // metadata keeps the transitive AppX resource graph (for example library -> base).
    configureAppxResourceDependencies(
        project = project,
        appxResourceDependencies = dependencyAppxResources,
        selectedVariant = null,
        applicationEnabled = extension.applicationEnabled,
    )
    // Keep the optional resource variant's dependency graph separate from JVM/Native runtime
    // classpaths while still publishing WinRT resource artifacts of transitive modules.
    appxResourceElements.extendsFrom(dependencyAppxResources)
    configureKmpAppxResourceArtifactVariants(project)
    val dependencyIdentityFiles = kotlinWinRTIdentityFiles(project, dependencyIdentities)
    // Inferred XAML library schemas are compiler outputs, like CsWinRT authoring artifacts.
    // Consume them for XAML compilation, never through the design-time projection identity.
    val xamlDependencyIdentities = project.configurations.create("kotlinWinRTXamlDependencyIdentity") {
        it.isCanBeConsumed = false
        it.isCanBeResolved = true
        it.extendsFrom(dependencyIdentities)
        it.attributes.attribute(Usage.USAGE_ATTRIBUTE, project.objects.named(Usage::class.java, KOTLIN_WINRT_IDENTITY_USAGE))
        it.attributes.attribute(KOTLIN_WINRT_IDENTITY_PURPOSE_ATTRIBUTE, "packaging")
    }
    val xamlDependencyIdentityFiles = kotlinWinRTIdentityFiles(project, xamlDependencyIdentities)
    project.tasks.withType(GenerateWinUIXamlApplicationHeaderTask::class.java).configureEach {
        it.dependencyIdentityFiles.from(xamlDependencyIdentityFiles)
    }
    project.tasks.withType(GenerateWinRTIdentityTask::class.java).configureEach {
        it.dependencyIdentityFiles.from(dependencyIdentityFiles)
    }
    val localGenerationRequired = kotlinWinRTLocalGenerationRequired(
        project = project,
        extension = extension.packageReferences,
    )
    project.extensions.extraProperties["kotlinWinRTLocalGenerationRequired"] = localGenerationRequired
    project.tasks.named("prepareWinRTProjectionMetadata", GenerateWinRTProjectionsTask::class.java).configure { task ->
        task.dependencyIdentityFiles.from(dependencyIdentityFiles)
    }
    project.tasks.named("generateWinRTProjections", GenerateWinRTProjectionsTask::class.java).configure { task ->
        task.dependencyIdentityFiles.from(dependencyIdentityFiles)
        task.emitProjectionSources.set(localGenerationRequired)
    }
    project.tasks.named("generateWinRTReferenceProjections", GenerateWinRTProjectionsTask::class.java).configure { task ->
        task.dependencyIdentityFiles.from(dependencyIdentityFiles)
        task.emitProjectionSources.set(localGenerationRequired)
    }
    project.tasks.named("generateWinRTNativeAuthoring", GenerateWinRTProjectionsTask::class.java).configure {
        it.dependencyIdentityFiles.from(dependencyIdentityFiles)
    }
    project.tasks.named("generateWinAppConfiguration", GenerateWinAppConfigurationTask::class.java).configure { task ->
        task.dependencyIdentityFiles.from(dependencyIdentityFiles)
    }
    project.tasks.named("restoreWinAppDependencies", RestoreWinAppDependenciesTask::class.java).configure { task ->
        task.dependencyIdentityFiles.from(dependencyIdentityFiles)
        configureWinAppRestoreInputFiles(project, task, extension.packageReferences)
    }
    project.tasks.named("mergeWinRTCompilerSupport", MergeWinRTCompilerSupportTask::class.java).configure { task ->
        task.dependencyIdentityFiles.from(dependencyIdentityFiles)
    }
    project.tasks.named("mergeWinRTReferenceCompilerSupport", MergeWinRTCompilerSupportTask::class.java).configure { task ->
        task.dependencyIdentityFiles.from(dependencyIdentityFiles)
    }
    project.tasks.named("mergeWinRTNativeCompilerSupport", MergeWinRTCompilerSupportTask::class.java).configure {
        it.dependencyIdentityFiles.from(dependencyIdentityFiles)
    }
    project.tasks.withType(GenerateWinRTCompilerAuthoredTypeDetailsTask::class.java).configureEach { task ->
        task.dependencyIdentityFiles.from(dependencyIdentityFiles)
    }
    project.extensions.extraProperties["kotlinWinRTIdentityElements"] = identityElements.name
    project.extensions.extraProperties["kotlinAppxResourcesElements"] = appxResourceElements.name
    project.extensions.extraProperties["kotlinAppxResources"] = dependencyAppxResources.name
    extension.whenApplicationConfigured {
        identityTask.configure { task ->
            task.enabled = false
        }
        identityElements.isCanBeConsumed = false
        projectionIdentityElements.isCanBeConsumed = false
    }
    project.plugins.withId("java") {
        project.tasks.matching { it.name == "processResources" }.configureEach(Action<Task> { task ->
            task.dependsOn("generateWinRTProjections")
        })
    }
}

internal fun winAppTaskSuffix(name: String): String {
    require(name.matches(Regex("[A-Za-z][A-Za-z0-9_-]*"))) {
        "Application variant '$name' must start with a letter and contain only letters, digits, '-' or '_'."
    }
    return name.split('-', '_').joinToString("") { it.replaceFirstChar(Char::uppercaseChar) }
}

internal fun winAppTaskSuffix(variant: WinAppVariant): String =
    winAppTaskSuffix(
        listOfNotNull(variant.targetName, variant.compilationName, variant.executableName).joinToString("-"),
    )

internal fun appxGeneratedPackageName(mainClass: String): String {
    val normalized = mainClass.trim()
    if (normalized.isBlank()) return "io.github.composefluent.winrt.appx"
    val packageName = if (normalized.endsWith(".MainKt")) {
        normalized.removeSuffix(".MainKt")
    } else {
        normalized.substringBeforeLast('.', missingDelimiterValue = "")
    }
    return packageName.takeIf(String::isNotBlank) ?: "io.github.composefluent.winrt.appx"
}

internal fun appxResourceRoots(project: Project, targetSourceSetNames: Iterable<String>): List<Path> {
    val kotlin = project.extensions.findByType(KotlinMultiplatformExtension::class.java)
    val sourceSetsByName = kotlin?.sourceSets?.associateBy { sourceSet -> sourceSet.name }.orEmpty()
    val visited = linkedSetOf<String>()
    val orderedSourceSetNames = mutableListOf<String>()

    fun collect(name: String) {
        if (!visited.add(name)) return
        sourceSetsByName[name]
            ?.dependsOn
            ?.sortedBy { sourceSet -> sourceSet.name }
            ?.forEach { sourceSet -> collect(sourceSet.name) }
        orderedSourceSetNames += name
    }

    targetSourceSetNames.forEach(::collect)
    validateAppxResourceRootConflicts(project, orderedSourceSetNames, sourceSetsByName)
    return orderedSourceSetNames.map { sourceSetName ->
        project.projectDir.toPath().resolve("src").resolve(sourceSetName).resolve("appxResources")
    }
}

internal fun isKotlinMetadataCompileTask(taskName: String): Boolean =
    taskName.startsWith("compile") && taskName.endsWith("KotlinMetadata")

internal fun isKotlinMetadataTransformTask(taskName: String): Boolean =
    taskName.startsWith("transform") && taskName.endsWith("DependenciesMetadata")

/**
 * Whether the authored metadata of a Kotlin/JVM compilation is a resource of [project]. An
 * application stages that metadata into its package instead, and an unpackaged one copies the
 * package into the same resource directory. The package references passed along with a
 * compilation do not carry this; only the extension knows whether an application is declared.
 */
internal fun shipsAuthoredMetadataAsResource(project: Project): Boolean =
    project.extensions.findByType(WindowsExtension::class.java)?.applicationEnabled?.get() != true

internal fun nativeProjectionUses(project: Project, compileTask: TaskProvider<*>): org.gradle.api.file.FileCollection =
    project.files(nativeAuthoringOutputDirectory(project, compileTask.name)
        .map { it.file("kotlin-winrt/native-projection-uses.tsv") }).builtBy(compileTask)

internal fun nativeProjectionEvidence(project: Project, compileTask: TaskProvider<*>): org.gradle.api.file.FileCollection =
    nativeProjectionDiagnostic(project, compileTask, io.github.composefluent.winrt.compiler.NativeProjectionEvidence.FILE_NAME)

internal fun includedWinRTToolArtifacts(root: Path, version: String, modules: List<String>): List<File> =
    modules.distinct().map { module ->
        // embeddedTools builds only the default compiler. Other Kotlin variants must retain
        // their project dependency even if a previous compatibility run left a matching JAR.
        val project = when (module) {
            "winrt-runtime-contracts" -> "winrt-runtime/contracts"
            "callsite-contract", "callsite-lowering" -> "winrt-compiler-plugin/$module"
            "winrt-runtime", "winrt-authoring", "winrt-generator", "winrt-metadata", "winrt-compiler-plugin" -> module
            else -> return emptyList()
        }
        root.resolve("$project/libs").resolve(winRTToolJarName(module, version)).toFile()
            .takeIf(File::isFile) ?: return emptyList()
    }

internal fun kotlinWinRTAuthoringScannerRuntimeClasspath(project: Project): Any {
    val kotlinCompilerVersion = project.getKotlinPluginVersion()
    val compilerRuntime = listOf(
        "org.jetbrains.kotlin.cli.jvm.compiler.KotlinCoreEnvironment",
        "org.jetbrains.kotlin.com.intellij.core.JavaCoreApplicationEnvironment",
    )
        .mapNotNull(::kotlinWinRTCodeSourceFile)
        .filter { file -> file.name == "kotlin-compiler-embeddable-$kotlinCompilerVersion.jar" }
        .ifEmpty { listOfNotNull(kotlinWinRTCachedCompilerEmbeddable(project, kotlinCompilerVersion)) }
        .distinctBy { file -> file.toPath().toAbsolutePath().normalize() }
    val compilerClasspath = if (compilerRuntime.isNotEmpty()) {
        project.files(compilerRuntime)
    } else {
        val compilerConfiguration = project.configurations.findByName(KOTLIN_WINRT_AUTHORING_SCANNER_CONFIGURATION)
            ?: project.configurations.create(KOTLIN_WINRT_AUTHORING_SCANNER_CONFIGURATION).also { configuration ->
                configuration.isCanBeConsumed = false
                configuration.isCanBeResolved = true
                project.dependencies.add(
                    configuration.name,
                    "org.jetbrains.kotlin:kotlin-compiler-embeddable:$kotlinCompilerVersion",
                )
            }
        compilerConfiguration
    }
    val runtimeClasses = listOf(
        "kotlin.Unit",
        "kotlinx.coroutines.CoroutineScope",
        "org.jetbrains.kotlin.cli.jvm.compiler.KotlinCoreEnvironment",
        "org.jetbrains.kotlin.psi.KtFile",
    )
        .mapNotNull(::kotlinWinRTCodeSourceFile)
        .distinctBy { file -> file.toPath().toAbsolutePath().normalize() }
    return project.files(compilerClasspath, runtimeClasses)
}

/**
 * Whether the project is still being configured, its `afterEvaluate` callbacks included.
 *
 * The first resolution of any configuration of a project makes Gradle observe every consumable
 * configuration of that project as a variant, with the attributes and artifacts it has at that
 * moment. The Kotlin plugin completes its configurations over several `afterEvaluate` stages,
 * so a resolution during the configuration of the project leaves it with unfinished variants:
 * the C interop elements of two Native targets are then identical, and no project can depend on
 * this one. The toolkit therefore resolves nothing before the project is configured.
 *
 * [org.gradle.api.ProjectState.getExecuted] is already true inside `afterEvaluate`, so the
 * public state cannot tell the two apart.
 */
internal fun Project.isBeingConfigured(): Boolean =
    (state as? org.gradle.api.internal.project.ProjectStateInternal)?.isConfiguring ?: !state.executed

internal fun memoizedBooleanProvider(
    project: Project,
    compute: () -> Boolean,
): Provider<Boolean> =
    project.objects.property(Boolean::class.javaObjectType).apply {
        set(project.provider(compute))
        finalizeValueOnRead()
    }

internal fun kotlinWinRTIdentityExternalModuleNames(moduleName: String): List<String> {
    val rootModuleName = kotlinTargetModuleSuffixes.firstNotNullOfOrNull { suffix ->
        moduleName.removeSuffix("-$suffix").takeIf { candidate ->
            candidate != moduleName && candidate.isNotBlank()
        }
    }
    return if (rootModuleName == null) listOf(moduleName) else listOf(moduleName, rootModuleName)
}

internal fun KotlinNativeTarget.isMingwX64Target(): Boolean =
    konanTarget.name.equals("mingw_x64", ignoreCase = true)

internal fun withoutKotlinWinRTCompilerPluginOptions(args: List<String>): List<String> {
    val filtered = ArrayList<String>(args.size)
    var index = 0
    while (index < args.size) {
        val option = args[index]
        val value = args.getOrNull(index + 1)
        if (option == "-P" && value?.startsWith("plugin:$KOTLIN_WINRT_COMPILER_PLUGIN_ID:") == true) {
            index += 2
        } else {
            filtered += option
            index += 1
        }
    }
    return filtered
}

/** CsWinRT includes only the current projection's compile inputs; stale outputs have no ownership. */
internal fun winRTJvmProjectionOutputFiles(
    directory: Provider<Directory>,
    localGenerationRequired: Provider<Boolean>,
): Provider<List<File>> = directory.map { output ->
    if (localGenerationRequired.get()) listOf(output.asFile) else emptyList()
}

internal fun existingWinAppPackageContentRoots(lockFiles: List<File>): List<File> =
    lockFiles.filter(File::isFile).flatMap { lock ->
        // A stale restore must reach the restore task so it can repair its output.
        // Consumers validate the resulting lock strictly before using package inputs.
        runCatching { readWinAppRestoredPackageRoots(listOf(lock)).map(Path::toFile) }
            .getOrDefault(emptyList())
    }.distinct()

internal fun windowsSdkMetadataInputFiles(
    windowsSdkDeclared: Boolean,
    metadataInputs: List<String>,
    registryRoots: List<String>,
    customSdkRoot: String?,
): List<File> {
    val hasWindowsSdkSource = windowsSdkDeclared ||
        metadataInputs
            .asSequence()
            .map(WinRTMetadataSource::parse)
            .any { source -> source is WinRTMetadataSource.WindowsSdk }
    if (!hasWindowsSdkSource) {
        return emptyList()
    }
    val environment = if (customSdkRoot.isNullOrBlank()) {
        emptyMap()
    } else {
        mapOf(WindowsSdkRootDiscovery.environmentVariable to customSdkRoot)
    }
    val roots = WindowsSdkRootDiscovery.candidateRoots(
        environment = environment,
        registryRoots = registryRoots,
    )
    return roots
        .filter(Files::isDirectory)
        .flatMap(::windowsSdkMetadataFiles)
        .distinctBy { file -> file.toPath().toAbsolutePath().normalize().toString().lowercase() }
        .sortedBy { file -> file.toPath().toAbsolutePath().normalize().toString().lowercase() }
}

internal fun generatedWinRTProjectionSourceFiles(project: Project, directory: Directory): org.gradle.api.file.FileTree =
    // Generation can change shard names and ownership after Gradle configures
    // the compiler. Keep a live tree instead of freezing the previous output's
    // file set into the task inputs/configuration cache.
    project.fileTree(directory) { spec ->
        spec.include { element -> element.isDirectory || isGeneratedWinRTProjectionSource(element.file) }
    }
