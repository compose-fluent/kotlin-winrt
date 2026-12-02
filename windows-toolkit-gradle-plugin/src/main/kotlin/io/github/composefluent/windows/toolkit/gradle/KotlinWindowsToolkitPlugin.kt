@file:OptIn(io.github.composefluent.winrt.runtime.InternalWinRTApi::class)

package io.github.composefluent.windows.toolkit.gradle

import io.github.composefluent.winrt.runtime.WinAppPackageIdentity
import io.github.composefluent.winrt.runtime.WindowsAppSdkDeploymentMode
import io.github.composefluent.winrt.metadata.WinRTMetadataSource
import io.github.composefluent.winrt.metadata.WindowsSdkRootDiscovery
import io.github.composefluent.winrt.projections.generator.KotlinProjectionGenerator
import io.github.composefluent.winrt.projections.generator.redirectedWinUIXamlProjectionSurfaceTypeReferences
import org.gradle.api.Action
import org.gradle.api.artifacts.Configuration
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.Task
import org.gradle.api.artifacts.ExternalModuleDependency
import org.gradle.api.artifacts.ComponentMetadataDetails
import org.gradle.api.artifacts.ProjectDependency
import org.gradle.api.artifacts.component.ModuleComponentIdentifier
import org.gradle.api.artifacts.component.ModuleComponentSelector
import org.gradle.api.artifacts.component.ProjectComponentIdentifier
import org.gradle.api.artifacts.component.ProjectComponentSelector
import org.gradle.api.artifacts.result.ResolvedComponentResult
import org.gradle.api.artifacts.result.ResolvedArtifactResult
import org.gradle.api.artifacts.result.ResolvedDependencyResult
import org.gradle.api.artifacts.result.UnresolvedDependencyResult
import org.gradle.api.attributes.Attribute
import org.gradle.api.attributes.Bundling
import org.gradle.api.attributes.Category
import org.gradle.api.attributes.LibraryElements
import org.gradle.api.attributes.Usage
import org.gradle.api.component.AdhocComponentWithVariants
import org.gradle.api.distribution.DistributionContainer
import org.gradle.api.file.CopySpec
import org.gradle.api.file.Directory
import org.gradle.api.plugins.JavaApplication
import org.gradle.api.file.RegularFile
import org.gradle.api.provider.Provider
import org.gradle.api.tasks.Copy
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.SourceSetContainer
import org.gradle.api.tasks.JavaExec
import org.gradle.api.tasks.testing.Test
import org.gradle.api.tasks.TaskProvider
import org.gradle.process.CommandLineArgumentProvider
import org.jetbrains.kotlin.gradle.dsl.KotlinMultiplatformExtension
import org.jetbrains.kotlin.gradle.dsl.KotlinProjectExtension
import org.jetbrains.kotlin.gradle.plugin.KotlinSourceSet
import org.jetbrains.kotlin.gradle.plugin.KotlinCompilation
import org.jetbrains.kotlin.gradle.plugin.KotlinApiPlugin
import org.jetbrains.kotlin.gradle.plugin.KotlinJvmFactory
import org.jetbrains.kotlin.gradle.plugin.getKotlinPluginVersion
import org.jetbrains.kotlin.gradle.plugin.mpp.KotlinNativeTarget
import org.jetbrains.kotlin.gradle.plugin.mpp.Executable
import org.jetbrains.kotlin.gradle.tasks.CInteropProcess
import org.jetbrains.kotlin.gradle.tasks.KotlinJvmCompile
import org.jetbrains.kotlin.gradle.tasks.KotlinNativeCompile
import java.io.File
import java.util.Properties
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.nio.file.Path
import java.nio.file.Files
import org.gradle.jvm.tasks.Jar
import org.gradle.jvm.toolchain.JavaLanguageVersion
import org.gradle.jvm.toolchain.JavaToolchainService
import org.gradle.jvm.toolchain.JavaToolchainSpec
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.targets.jvm.KotlinJvmTarget
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile
import kotlin.io.path.relativeTo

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
private val KOTLIN_WINRT_IDENTITY_PURPOSE_ATTRIBUTE: Attribute<String> =
    Attribute.of("io.github.composefluent.winrt.identity-purpose", String::class.java)
const val KOTLIN_APPX_RESOURCES_ELEMENTS_CONFIGURATION: String = "kotlinAppxResourcesElements"
const val KOTLIN_APPX_RESOURCES_CONFIGURATION: String = "kotlinAppxResources"
const val KOTLIN_APPX_RESOURCES_USAGE: String = "kotlin-appx-resources"
const val WINDOWS_PACKAGE_RUNTIME_ASSETS_DIRECTORY: String = "windows-package-runtime-assets"
internal val KOTLIN_APPX_RESOURCE_TARGET_ATTRIBUTE: Attribute<String> =
    Attribute.of("io.github.composefluent.winrt.appx-resource-target", String::class.java)
private const val KOTLIN_WINRT_COMPILER_PLUGIN_ID: String = "io.github.composefluent.winrt.compiler"
internal const val KOTLIN_WINRT_LIBRARY_DEPENDENCY_IDENTITY_CONFIGURATION: String = "kotlinWinRTLibraryDependencyIdentity"
// Projection and semantic intermediates do not own packaged application resources.
private val KOTLIN_WINRT_INTERNAL_COMPILATIONS = setOf(
    "winRTProjection", "winRTProjectionReference", "winRTXamlSemantic", "winRTXamlLibrarySemantic",
)

/** Resolves a complete JDK for JVM host generation instead of inheriting the daemon JVM. */
private fun configuredJvmToolchainHome(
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

private fun configureWinRTLibraryModel(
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
            task.projectionRegistrarFiles.from(
                project.layout.buildDirectory.file(
                    "generated/kotlin-winrt/src/jvmMain/kotlin/kotlin-winrt-support/projection-registrar.tsv",
                ),
                project.layout.buildDirectory.file(
                    "generated/kotlin-winrt/src/winuiMain/kotlin/kotlin-winrt-support/projection-registrar.tsv",
                ),
                project.layout.buildDirectory.file(
                    "generated/kotlin-winrt/src/commonMain/kotlin/kotlin-winrt-support/projection-registrar.tsv",
                ),
            )
            task.typeShapeDescriptorFiles.from(
                project.layout.buildDirectory.file(
                    "generated/kotlin-winrt/src/jvmMain/kotlin/kotlin-winrt-support/type-shape-descriptors.tsv",
                ),
                project.layout.buildDirectory.file(
                    "generated/kotlin-winrt/src/winuiMain/kotlin/kotlin-winrt-support/type-shape-descriptors.tsv",
                ),
                project.layout.buildDirectory.file(
                    "generated/kotlin-winrt/src/commonMain/kotlin/kotlin-winrt-support/type-shape-descriptors.tsv",
                ),
            )
            task.sourceAdditionManifestFiles.from(
                project.layout.buildDirectory.file(
                    "generated/kotlin-winrt/src/jvmMain/kotlin/kotlin-winrt-support/source-additions.tsv",
                ),
                project.layout.buildDirectory.file(
                    "generated/kotlin-winrt/src/winuiMain/kotlin/kotlin-winrt-support/source-additions.tsv",
                ),
                project.layout.buildDirectory.file(
                    "generated/kotlin-winrt/src/commonMain/kotlin/kotlin-winrt-support/source-additions.tsv",
                ),
            )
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
            task.authoringMetadataIndexFiles.from(
                project.layout.buildDirectory.file(
                    "generated/kotlin-winrt/src/jvmMain/kotlin/kotlin-winrt-authoring/metadata-index.tsv",
                ),
                project.layout.buildDirectory.file(
                    "generated/kotlin-winrt/src/winuiMain/kotlin/kotlin-winrt-authoring/metadata-index.tsv",
                ),
                project.layout.buildDirectory.file(
                    "generated/kotlin-winrt/src/commonMain/kotlin/kotlin-winrt-authoring/metadata-index.tsv",
                ),
            )
            task.authoredMetadataFiles.from(
                project.layout.buildDirectory.file("generated/kotlin-winrt/src/jvmMain/kotlin/kotlin-winrt-authoring/${project.name}.winmd"),
                project.layout.buildDirectory.file("generated/kotlin-winrt/src/winuiMain/kotlin/kotlin-winrt-authoring/${project.name}.winmd"),
                project.layout.buildDirectory.file("generated/kotlin-winrt/src/commonMain/kotlin/kotlin-winrt-authoring/${project.name}.winmd"),
            )
            task.authoredHostManifestFiles.from(
                project.layout.buildDirectory.file("generated/kotlin-winrt/src/jvmMain/kotlin/kotlin-winrt-authoring/${project.name}.host.json"),
                project.layout.buildDirectory.file("generated/kotlin-winrt/src/winuiMain/kotlin/kotlin-winrt-authoring/${project.name}.host.json"),
                project.layout.buildDirectory.file("generated/kotlin-winrt/src/commonMain/kotlin/kotlin-winrt-authoring/${project.name}.host.json"),
                project.fileTree(project.layout.buildDirectory.dir("generated/kotlin-winrt/src/jvmMain/kotlin/kotlin-winrt-authoring")) { spec ->
                    spec.include("*.host.json")
                },
                project.fileTree(project.layout.buildDirectory.dir("generated/kotlin-winrt/src/winuiMain/kotlin/kotlin-winrt-authoring")) { spec ->
                    spec.include("*.host.json")
                },
                project.fileTree(project.layout.buildDirectory.dir("generated/kotlin-winrt/src/commonMain/kotlin/kotlin-winrt-authoring")) { spec ->
                    spec.include("*.host.json")
                },
            )
            task.compilerSupportManifestFiles.from(
                project.layout.buildDirectory.file(
                    "generated/kotlin-winrt/src/jvmMain/kotlin/kotlin-winrt-support/compiler-support.tsv",
                ),
                project.layout.buildDirectory.file(
                    "generated/kotlin-winrt/src/winuiMain/kotlin/kotlin-winrt-support/compiler-support.tsv",
                ),
                project.layout.buildDirectory.file(
                    "generated/kotlin-winrt/src/commonMain/kotlin/kotlin-winrt-support/compiler-support.tsv",
                ),
            )
            if (name == "prepareWinRTIdentity" || project.plugins.hasPlugin("winrt.prebuilt-projection")) {
                val root = project.layout.buildDirectory.dir("generated/kotlin-winrt/reference/src")
                val assemblyName = project.name
                task.projectionRegistrarFiles.setFrom(root.map { it.file("kotlin-winrt-support/projection-registrar.tsv") })
                task.typeShapeDescriptorFiles.setFrom(root.map { it.file("kotlin-winrt-support/type-shape-descriptors.tsv") })
                task.sourceAdditionManifestFiles.setFrom(root.map { it.file("kotlin-winrt-support/source-additions.tsv") })
                task.authoringMetadataIndexFiles.setFrom(root.map { it.file("kotlin-winrt-authoring/metadata-index.tsv") })
                task.authoredMetadataFiles.setFrom(root.map { it.file("kotlin-winrt-authoring/$assemblyName.winmd") })
                task.authoredHostManifestFiles.setFrom(project.fileTree(root.map { it.dir("kotlin-winrt-authoring") }) {
                    it.include("*.host.json")
                })
                task.compilerSupportManifestFiles.setFrom(root.map { it.file("kotlin-winrt-support/compiler-support.tsv") })
                task.generationInputContractFiles.from(root.map { it.file("kotlin-winrt-support/projection-input-contract.tsv") })
                task.dependsOn("generateWinRTReferenceProjections")
            } else {
                task.generationInputContractFiles.from(project.fileTree(project.layout.buildDirectory.dir("generated/kotlin-winrt/src")) {
                    it.include("**/kotlin-winrt-support/projection-input-contract.tsv")
                })
                task.dependsOn("generateWinRTProjections")
            }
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

private fun configureWinAppModel(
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

private fun Project.registerWinAppHostRunTask(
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
            task.deploymentDirectory.set(layout.buildDirectory.dir(applicationHostTask.flatMap { it.applicationVariant }
                .zip(task.designPreview) { variant, preview ->
                    "kotlin-winrt/application-${if (preview) "preview" else "run"}/${variant.toSafeDirectoryName()}/Unpackaged"
                }))
            task.previewHostExecutable.set(layout.buildDirectory.dir(applicationHostTask.flatMap { it.applicationVariant }
                .map { "kotlin-winrt/application-preview/${it.toSafeDirectoryName()}/Unpackaged" })
                .zip(applicationHostExecutable) { directory, executable -> directory.file(executable.asFile.name) })
            task.supportsXamlHotReload.set(applicationHostTask.flatMap { it.packageType }.map { it == WindowsPackageType.None.name })
            task.dependsOn(applicationHostTask)
            task.onlyIf {
                System.getProperty("os.name").contains("Windows", ignoreCase = true)
            }
            configure.execute(task)
        },
    )
}

private fun configureWinAppTasks(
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
    val runtimeAssetsDirectory = project.layout.buildDirectory.dir(
        project.provider {
            "kotlin-winrt/application-layout/${selectedVariant.get().id.toSafeDirectoryName()}/runtime-assets"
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
            task.outputDirectory.set(if (format == null) runtimeAssetsDirectory else project.layout.buildDirectory.dir(
                selectedVariant.map { "kotlin-winrt/application-layout/${it.id.toSafeDirectoryName()}/${format.directoryName}/runtime-assets" },
            ))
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
            task.generateProjectPri.set(options.generateProjectPri)
            task.makePriExecutable.set(options.makePriExecutable)
            configureWinAppSdkTools(task.winAppSdkTools)
            task.projectPriIndexName.set(project.provider { options.projectPriIndexName.orNull.orEmpty() })
            task.projectPriFallbackIndexName.set(project.name)
            task.projectPriInitialPath.set(options.projectPriInitialPath)
            task.projectPriDefaultLanguage.set(options.projectPriDefaultLanguage)
            task.projectPriDefaultQualifiers.set(options.projectPriDefaultQualifiers)
            task.enableDefaultProjectPriResources.set(options.enableDefaultProjectPriResources)
            task.defaultProjectPriResourceRoot.set(project.layout.projectDirectory)
            task.defaultProjectPriResourceFiles.from(
                project.provider {
                    if (options.enableDefaultProjectPriResources.get()) {
                        project.fileTree(project.projectDir) { spec ->
                            spec.include("**/*.resw")
                            spec.exclude(".gradle/**")
                            spec.exclude("build/**")
                            spec.exclude("**/.gradle/**")
                            spec.exclude("**/build/**")
                            spec.exclude("**/appxResources/**")
                        }
                    } else {
                        project.files()
                    }
                },
            )
            task.defaultProjectPriLayoutFiles.from(
                project.provider {
                    if (options.enableDefaultProjectPriResources.get()) {
                        project.fileTree(project.projectDir) { spec ->
                            spec.include("**/*.xaml")
                            spec.include("**/*.xbf")
                            spec.exclude(".gradle/**")
                            spec.exclude("build/**")
                            spec.exclude("**/.gradle/**")
                            spec.exclude("**/build/**")
                            spec.exclude("**/appxResources/**")
                        }
                    } else {
                        project.files()
                    }
                },
            )
            task.defaultProjectPriContentFiles.from(
                project.provider {
                    if (options.enableDefaultProjectPriResources.get()) {
                        project.fileTree(project.projectDir) { spec ->
                            spec.include("**/*.png")
                            spec.include("**/*.bmp")
                            spec.include("**/*.jpg")
                            spec.include("**/*.dds")
                            spec.include("**/*.tif")
                            spec.include("**/*.tga")
                            spec.include("**/*.gif")
                            spec.exclude(".gradle/**")
                            spec.exclude("build/**")
                            spec.exclude("**/.gradle/**")
                            spec.exclude("**/build/**")
                            spec.exclude("**/appxResources/**")
                        }
                    } else {
                        project.files()
                    }
                },
            )
            task.appxManifestFiles.from(options.appxManifestFiles, defaultAppxManifestFiles)
            task.resolvedNuGetPackageManifestFiles.from(resolveRuntimeNuGetPackagesTask.flatMap { it.outputFile })
            task.winAppRestoreLockFiles.from(restoreWinAppDependenciesTask.flatMap { it.winmdLockFile })
            task.projectPriResourceFiles.from(options.projectPriResourceFiles)
            task.projectPriLayoutFiles.from(options.projectPriLayoutFiles)
            task.projectPriContentFiles.from(options.projectPriContentFiles)
            task.projectPriEmbedFiles.from(options.projectPriEmbedFiles)
            task.projectPriTargetPaths.set(options.projectPriTargetPaths)
            task.projectPriExcludedFromBuildPaths.set(options.projectPriExcludedFromBuildPaths)
            task.windowsSdkVersion.set(project.provider { extension.windowsSdkVersion.orNull.orEmpty() })
            task.windowsSdkRegistryRoots.set(windowsSdkRegistryRoots)
            task.executableBaseName.set(executableBaseName)
            task.dependencyIdentityFiles.from(dependencyIdentityFiles)
            task.authoredHostDllFiles.from(project.fileTree(buildAuthoringHostTask.flatMap { it.outputDirectory }) { spec ->
                spec.include("*.dll")
            })
            task.dependsOn("generateWinRTProjections")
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
            task.outputDirectory.set(
                project.provider {
                    project.layout.buildDirectory
                        .dir("kotlin-winrt/application-layout/${selectedVariant.get().id.toSafeDirectoryName()}/jvm-runtime")
                        .get()
                },
            )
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
    addGeneratedSourcesToSelectedKotlinMultiplatformMingwCompilation(
        project,
        mingwApplicationEntryTask,
        selectedVariant,
    )
    project.tasks.matching { task -> task.name == "generateWinRTProjections" }.configureEach(
        Action<Task> { task ->
            // Projection generation inspects KMP source roots, including the selected Native
            // compilation. Declare the entry generator dependency explicitly for Gradle validation.
            task.dependsOn(mingwApplicationEntryTask)
        },
    )
    project.tasks.withType(KotlinJvmCompile::class.java).configureEach(Action<KotlinJvmCompile> { task ->
        if (!taskNameOwnsStaticProjectionSupport(task.name)) {
            task.dependsOn(mingwApplicationEntryTask)
        }
    })
    val visualAssets = project.tasks.register(taskName("generateWinAppVisualAssets"), GenerateWinAppVisualAssetsTask::class.java) { task ->
        task.group = "windows-package"
        task.description = "Renders package images and a launcher icon from the application's artwork."
        task.sourceImage.set(options.visualAssetSource)
        task.lightImage.set(options.lightVisualAssetSource)
        task.manifests.from(options.appxManifestFiles, defaultAppxManifestFiles)
        configureWinAppSdkTools(task.winAppCli, lock = null)
        val base = project.layout.buildDirectory.dir(selectedVariant.map { "kotlin-winrt/visual-assets/${it.id.toSafeDirectoryName()}" })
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
            task.outputDirectory.set(
                project.provider {
                    project.layout.buildDirectory
                        .dir("kotlin-winrt/application-layout/${selectedVariant.get().id.toSafeDirectoryName()}/" +
                            (format?.let { "${it.directoryName}/package" } ?: "package"))
                        .get()
                },
            )
            task.applicationVariant.set(selectedVariant.map { it.id })
            task.resourceResolutionReport.set(
                project.provider {
                    project.layout.buildDirectory.file(
                        "kotlin-winrt/reports/${selectedVariant.get().id.toSafeDirectoryName()}/" +
                            (format?.let { "${it.directoryName}/" } ?: "") + "appx-resource-resolution.json",
                    ).get()
                },
            )
            task.generateProjectPri.set(options.generateProjectPri)
            task.minWindowsVersion.set(options.minWindowsVersion.orElse(""))
            task.maxVersionTested.set(options.maxVersionTested.orElse(""))
            task.projectPriIndexName.set(project.provider { options.projectPriIndexName.orNull.orEmpty() })
            task.projectPriFallbackIndexName.set(project.name)
            task.projectPriInitialPath.set(options.projectPriInitialPath)
            task.projectPriDefaultLanguage.set(options.projectPriDefaultLanguage)
            task.projectPriDefaultQualifiers.set(options.projectPriDefaultQualifiers)
            task.enableDefaultProjectPriResources.set(options.enableDefaultProjectPriResources)
            task.defaultProjectPriResourceRoot.set(project.layout.projectDirectory)
            task.defaultProjectPriResourceFiles.from(
                project.provider {
                    if (options.enableDefaultProjectPriResources.get()) {
                        project.fileTree(project.projectDir) { spec ->
                            spec.include("**/*.resw")
                            spec.exclude(".gradle/**")
                            spec.exclude("build/**")
                            spec.exclude("**/.gradle/**")
                            spec.exclude("**/build/**")
                            spec.exclude("**/appxResources/**")
                        }
                    } else {
                        project.files()
                    }
                },
            )
            task.defaultProjectPriLayoutFiles.from(
                project.provider {
                    if (options.enableDefaultProjectPriResources.get()) {
                        project.fileTree(project.projectDir) { spec ->
                            spec.include("**/*.xaml")
                            spec.include("**/*.xbf")
                            spec.exclude(".gradle/**")
                            spec.exclude("build/**")
                            spec.exclude("**/.gradle/**")
                            spec.exclude("**/build/**")
                            spec.exclude("**/appxResources/**")
                        }
                    } else {
                        project.files()
                    }
                },
            )
            task.defaultProjectPriContentFiles.from(
                project.provider {
                    if (options.enableDefaultProjectPriResources.get()) {
                        project.fileTree(project.projectDir) { spec ->
                            spec.include("**/*.png")
                            spec.include("**/*.bmp")
                            spec.include("**/*.jpg")
                            spec.include("**/*.dds")
                            spec.include("**/*.tif")
                            spec.include("**/*.tga")
                            spec.include("**/*.gif")
                            spec.exclude(".gradle/**")
                            spec.exclude("build/**")
                            spec.exclude("**/.gradle/**")
                            spec.exclude("**/build/**")
                            spec.exclude("**/appxResources/**")
                        }
                    } else {
                        project.files()
                    }
                },
            )
            task.appxManifestFiles.from(options.appxManifestFiles, defaultAppxManifestFiles)
            task.resolvedNuGetPackageManifestFiles.from(resolveRuntimeNuGetPackagesTask.flatMap { it.outputFile })
            task.projectPriResourceFiles.from(options.projectPriResourceFiles)
            task.projectPriLayoutFiles.from(options.projectPriLayoutFiles)
            task.projectPriContentFiles.from(options.projectPriContentFiles)
            task.projectPriEmbedFiles.from(options.projectPriEmbedFiles)
            task.packagePayloadFiles.from(options.packagePayloadFiles)
            task.defaultAppxResourceRoots.set(
                appxResourceRoots.map { roots -> roots.map(Path::toString) },
            )
            task.defaultAppxResourceRoots.addAll(generatedVisualAssets.map { listOf(it.asFile.absolutePath) }.orElse(emptyList()))
            task.defaultAppxResourceFiles.from(generatedVisualAssets.map { it.asFileTree }.orElse(project.files().asFileTree))
            task.defaultAppxResourceFiles.from(defaultAppxResourceFiles)
            task.appxResourceArchives.from(dependencyAppxResourceArchives)
            task.projectPriTargetPaths.set(options.projectPriTargetPaths)
            task.projectPriExcludedFromBuildPaths.set(options.projectPriExcludedFromBuildPaths)
            task.makePriExecutable.set(options.makePriExecutable)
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
            task.outputFile.set(project.layout.buildDirectory.file(
                selectedVariant.map { variant ->
                    "kotlin-winrt/application-icon/${variant.id.toSafeDirectoryName()}/launcher.res"
                },
            ))
        },
    )
    configureMingwApplicationEntry(
        project,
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
            task.outputDirectory.set(
                project.layout.buildDirectory.dir(
                    selectedVariant.map { variant ->
                        "kotlin-winrt/application-launcher/${variant.id.toSafeDirectoryName()}"
                    },
                ),
            )
            task.generatedSourceDirectory.set(
                project.layout.buildDirectory.dir(
                    selectedVariant.map { variant ->
                        "kotlin-winrt/application-launcher/${variant.id.toSafeDirectoryName()}/src"
                    },
                ),
            )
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
            task.outputDirectory.set(
                project.provider {
                    project.layout.buildDirectory
                        .dir("kotlin-winrt/application-layout/${selectedVariant.get().id.toSafeDirectoryName()}/jvm-host")
                        .get()
                },
            )
            task.applicationVariant.set(selectedVariant.map { it.id })
            task.generatedSourceDirectory.set(
                project.provider {
                    project.layout.buildDirectory.get()
                        .dir("kotlin-winrt/application-host/${selectedVariant.get().id.toSafeDirectoryName()}/src")
                },
            )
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
    val applicationPackageDirectory = project.provider {
        if (selectedVariant.get().kind == WinAppVariantKind.MingwX64) {
            stageApplicationPackageTask.get().outputDirectory.get()
        } else {
            applicationHostTask.get().outputDirectory.get()
        }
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
    developmentPackageTask.configure { task ->
        configureIdentityLayout(task)
        task.description = "Stages an isolated development identity and regenerates its application PRI."
        task.developmentIdentity.set(true)
        task.developmentIdentitySuffix.set(designPreview.map { if (it) "preview" else "dev" })
        task.outputDirectory.set(project.layout.buildDirectory.dir(
            selectedVariant.zip(designPreview) { variant, preview -> "kotlin-winrt/application-${if (preview) "preview" else "run"}/${variant.id.toSafeDirectoryName()}/input" },
        ))
        task.resourceResolutionReport.set(project.layout.buildDirectory.file(
            selectedVariant.map { "kotlin-winrt/reports/${it.id.toSafeDirectoryName()}/development-appx-resource-resolution.json" },
        ))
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
        task.deploymentDirectory.set(project.layout.buildDirectory.dir(selectedVariant.zip(task.designPreview) { variant, preview ->
            "kotlin-winrt/application-${if (preview) "preview" else "run"}/${variant.id.toSafeDirectoryName()}/Unpackaged"
        }))
        task.previewHostExecutable.set(project.layout.buildDirectory.dir(selectedVariant.map {
            "kotlin-winrt/application-preview/${it.id.toSafeDirectoryName()}/Unpackaged"
        }).flatMap { directory -> executableBaseName.map { directory.file("$it.exe") } })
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
            task.deploymentDirectory.set(
                project.layout.buildDirectory.dir(
                    selectedVariant.zip(designPreview) { variant, preview -> "kotlin-winrt/application-${if (preview) "preview" else "run"}/${variant.id.toSafeDirectoryName()}/AppX" },
                ),
            )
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
            task.previewHostExecutable.set(project.layout.buildDirectory.dir(
                selectedVariant.map { "kotlin-winrt/application-preview/${it.id.toSafeDirectoryName()}/AppX" }
            ).flatMap { directory -> applicationHostTask.flatMap { it.executableBaseName }.map { directory.file("$it.exe") } })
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
        val artifactName = selectedVariant.map { variant ->
            "${project.name}-${variant.id.toSafeDirectoryName()}" + (format?.let { "-${it.directoryName}" } ?: "")
        }
        val verificationPath = selectedVariant.map { variant ->
            "${variant.id.toSafeDirectoryName()}" + (format?.let { "/${it.directoryName}" } ?: "")
        }
        val packageApplicationTask = project.tasks.register(
            taskName("packageWinApp"),
            PackageWinAppTask::class.java,
            Action<PackageWinAppTask> { task ->
                task.group = "windows-package"
                task.description = "Packages the staged WinApp payload into an AppX/MSIX package."
                task.applicationVariant.set(selectedVariant.map { it.id })
                task.packageDirectory.set(packageDirectory)
                task.outputFile.set(
                    if (format == null) options.packageOutputFile.orElse(
                        project.layout.buildDirectory.file(artifactName.map { "kotlin-winrt/packages/$it.msix" }),
                    ) else project.layout.buildDirectory.file(artifactName.map { "kotlin-winrt/packages/$it.msix" }),
                )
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
                task.markerFile.set(
                    project.layout.buildDirectory.file(
                            artifactName.map { "kotlin-winrt/packages/$it.verify.marker" },
                    ),
                )
                task.unpackDirectory.set(
                    project.layout.buildDirectory.dir(
                            verificationPath.map { "kotlin-winrt/package-verification/${project.name}/$it" },
                    ),
                )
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
                task.outputFile.set(
                    if (format == null) options.signedPackageOutputFile.orElse(
                        project.layout.buildDirectory.file(artifactName.map { "kotlin-winrt/packages/$it-signed.msix" }),
                    ) else project.layout.buildDirectory.file(artifactName.map { "kotlin-winrt/packages/$it-signed.msix" }),
                )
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
    val debugOutput = project.layout.buildDirectory.dir(selectedVariant.map { "kotlin-winrt/debug-identity/${it.id.toSafeDirectoryName()}" })
    val debugResources = registerApplicationPackageStage("stageWinAppDebugIdentityResources")
    debugResources.configure { task ->
        configureIdentityLayout(task)
        task.developmentIdentity.set(true)
        task.developmentIdentitySuffix.set(debugOutput.map { directory ->
            val location = directory.asFile.absolutePath.lowercase(java.util.Locale.ROOT)
            "debug-" + java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(location.toByteArray())).take(10)
        })
        task.outputDirectory.set(debugOutput.map { it.dir("resources") })
        task.resourceResolutionReport.set(debugOutput.map { it.file("resource-resolution.json") })
    }
    val debugIdentity = project.tasks.register(taskName("prepareWinAppDebugIdentity"), PrepareWinAppDebugIdentityTask::class.java) { task ->
        task.group = "windows-package"
        task.description = "Prepares a private copy of the desktop launcher with a checkout-specific package identity."
        task.applicationModel.set(options.applicationModel)
        task.executableName.set(executableBaseName.map { "$it.exe" })
        task.applicationLayout.set(debugResources.flatMap { it.outputDirectory })
        task.outputDirectory.set(debugOutput.map { it.dir("prepared") })
        configureWinAppSdkTools(task.winAppCli)
    }
    project.tasks.register(taskName("registerWinAppDebugIdentity"), org.gradle.api.tasks.Exec::class.java) { task ->
        task.group = "windows-package"
        task.description = "Registers the prepared debug identity for this variant's external desktop launcher."
        task.dependsOn(debugIdentity)
        task.workingDir(debugOutput.get().dir("prepared").asFile)
        task.commandLine(options.installPowerShellExecutable.get(), "-NoProfile", "-NonInteractive", "-Command",
            "Add-AppxPackage -Register -Path (Resolve-Path '.winapp/debug/appxmanifest.xml') -ExternalLocation (Resolve-Path 'external') -ErrorAction Stop")
    }
    val registeredManifests = mapOf(
        "unregisterWinAppPackage" to selectedVariant.map { "kotlin-winrt/application-run/${it.id.toSafeDirectoryName()}/AppX/AppxManifest.xml" },
        "unregisterWinAppDebugIdentity" to selectedVariant.map { "kotlin-winrt/debug-identity/${it.id.toSafeDirectoryName()}/prepared/.winapp/debug/appxmanifest.xml" },
    )
    for ((action, relative) in registeredManifests) project.tasks.register(taskName(action), WinAppCliTask::class.java) { task ->
        task.group = "windows-package"
        task.description = "Unregisters this variant's local development layout."
        configureWinAppSdkTools(task.winAppCli, lock = null)
        task.arguments.set(project.layout.buildDirectory.file(relative).map { listOf("unregister", "--manifest", it.asFile.absolutePath, "--json") })
    }
    val sparseOutput = project.layout.buildDirectory.dir(selectedVariant.map { "kotlin-winrt/sparse/${it.id.toSafeDirectoryName()}" })
    val sparseLayout = registerApplicationPackageStage("stageWinAppSparseLayout")
    sparseLayout.configure { task ->
        configureIdentityLayout(task)
        task.outputDirectory.set(sparseOutput.map { it.dir("input") })
        task.resourceResolutionReport.set(sparseOutput.map { it.file("resource-resolution.json") })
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
    packageApplicationTask.configure { task ->
        task.dependsOn(
            project.provider {
                if (selectedVariant.get().kind == WinAppVariantKind.Jvm) {
                    listOf(applicationHostTask)
                } else {
                    emptyList<Any>()
                }
            },
        )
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

private class RuntimeAssetsRootJvmArgumentProvider(
    @get:Input
    private val runtimeAssetsRoot: Provider<String>,
) : CommandLineArgumentProvider {
    override fun asArguments(): Iterable<String> =
        listOf("-Dkotlin.winrt.runtimeAssetsRoot=${runtimeAssetsRoot.get()}")
}

private fun configureKmpJvmApplicationHostClasspath(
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

private fun configureMingwApplicationEntry(
    project: Project,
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
    val applicationLayoutDirectory = project.layout.buildDirectory.dir(
        selectedVariant.map { "kotlin-winrt/application-layout/${it.id.toSafeDirectoryName()}/package" },
    ).map { it.asFile }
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
            task.dependsOn(stageApplicationPackageTasks.first())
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
                stageApplicationPackageTasks.first().flatMap { it.outputDirectory }.get().asFile.absolutePath,
            )
        }
    }
}

private fun configureAppxResourceGeneration(
    project: Project,
    extension: WindowsExtension,
) {
    val marker = "kotlinAppxResourceGenerationConfigured"
    if (project.extensions.extraProperties.has(marker)) return
    project.extensions.extraProperties[marker] = true
    val generatedPackageName = extension.appxResourcePackageName
    val configuredSourceSets = linkedSetOf<String>()

    fun configureSourceSet(sourceSet: KotlinSourceSet) {
        if (!configuredSourceSets.add(sourceSet.name)) return
        val roots = project.provider { appxResourceRoots(project, listOf(sourceSet.name)) }
        val taskName = "generateAppxResources" + sourceSet.name.replaceFirstChar(Char::uppercaseChar)
        val task = project.tasks.register(taskName, GenerateAppxResourcesTask::class.java) { resourceTask ->
            resourceTask.group = "windows-package"
            resourceTask.description = "Generates AppX resource accessors for ${sourceSet.name}."
            resourceTask.outputDirectory.set(
                project.layout.buildDirectory.dir("generated/kotlin-winrt/appx-resources/${sourceSet.name}"),
            )
            resourceTask.packageName.set(
                generatedPackageName.map { packageName ->
                    appxResourceAccessorPackageName(packageName, sourceSet.name)
                },
            )
            resourceTask.targetSourceSet.set(sourceSet.name)
            resourceTask.resourceRoots.set(roots.map { resourceRoots -> resourceRoots.map(Path::toString) })
            resourceTask.resourceFiles.from(
                project.provider { appxResourceFiles(roots.get()).map { path -> path.toFile() } },
            )
        }
        sourceSet.kotlin.srcDir(task)
    }

    project.plugins.withId("org.jetbrains.kotlin.multiplatform") {
        val kotlin = project.extensions.getByType(KotlinMultiplatformExtension::class.java)
        configureSourceSet(kotlin.sourceSets.maybeCreate("winuiMain"))
        // Generate the shared accessor and one accessor namespace for every supported target
        // compilation. A target compilation includes winuiMain, so target-owned resources must
        // not be emitted under the same FQN as the shared accessor.
        kotlin.targets.withType(KotlinJvmTarget::class.java).configureEach { target ->
            target.compilations.configureEach { compilation ->
                if (!compilation.name.endsWith("Test", ignoreCase = true) &&
                    compilation.name !in KOTLIN_WINRT_INTERNAL_COMPILATIONS) {
                    configureSourceSet(compilation.defaultSourceSet)
                }
            }
        }
        kotlin.targets.withType(KotlinNativeTarget::class.java).configureEach { target ->
            if (!target.isMingwX64Target()) return@configureEach
            target.compilations.configureEach { compilation ->
                if (!compilation.name.endsWith("Test", ignoreCase = true) &&
                    compilation.name !in KOTLIN_WINRT_INTERNAL_COMPILATIONS) {
                    configureSourceSet(compilation.defaultSourceSet)
                }
            }
        }
    }
    project.plugins.withId("org.jetbrains.kotlin.jvm") {
        val kotlin = project.extensions.getByType(KotlinProjectExtension::class.java)
        kotlin.sourceSets.matching { it.name == "main" }.configureEach(::configureSourceSet)
    }
}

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

private fun validateAppxResourceRootConflicts(
    project: Project,
    sourceSetNames: List<String>,
    sourceSetsByName: Map<String, KotlinSourceSet>,
) {
    if (sourceSetsByName.isEmpty()) return
    val selectedByPath = linkedMapOf<String, Pair<String, Path>>()
    sourceSetNames.forEach { sourceSetName ->
        val root = project.projectDir.toPath().resolve("src").resolve(sourceSetName).resolve("appxResources")
        if (!root.isDirectory()) return@forEach
        Files.walk(root).use { stream ->
            stream
                .filter { path -> path.isRegularFile() }
                .sorted()
                .forEach { source ->
                    val relative = source.relativeTo(root)
                    val key = relative.toString().replace('\\', '/').lowercase()
                    val previous = selectedByPath[key]
                    if (previous != null &&
                        !sourceSetsAreRelated(previous.first, sourceSetName, sourceSetsByName)
                    ) {
                        throw org.gradle.api.GradleException(
                            "Conflicting AppX resources target '$key' from unrelated source sets " +
                                "'${previous.first}' (${previous.second}) and '$sourceSetName' ($source). " +
                                "Declare an explicit dependency between the source sets or choose an explicit payload.",
                        )
                    }
                    selectedByPath[key] = sourceSetName to source
                }
        }
    }
}

private fun sourceSetsAreRelated(
    first: String,
    second: String,
    sourceSetsByName: Map<String, KotlinSourceSet>,
): Boolean =
    first == second ||
        sourceSetDependsOn(first, second, sourceSetsByName) ||
        sourceSetDependsOn(second, first, sourceSetsByName)

private fun sourceSetDependsOn(
    sourceSetName: String,
    expectedAncestor: String,
    sourceSetsByName: Map<String, KotlinSourceSet>,
    visited: MutableSet<String> = linkedSetOf(),
): Boolean {
    if (!visited.add(sourceSetName)) return false
    val dependencies = sourceSetsByName[sourceSetName]?.dependsOn ?: return false
    return dependencies.any { dependency ->
        dependency.name == expectedAncestor ||
            sourceSetDependsOn(dependency.name, expectedAncestor, sourceSetsByName, visited)
    }
}

private fun appxResourceArtifactRoots(project: Project): List<Path> {
    val kotlin = project.extensions.findByType(KotlinMultiplatformExtension::class.java)
    return if (kotlin != null) {
        appxResourceRoots(project, listOf("winuiMain"))
    } else {
        appxResourceRoots(project, listOf("main"))
    }
}

private fun configureWinRTGeneration(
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
    val generatedMingwApplicationEntryRoot =
        project.layout.buildDirectory.dir("generated/kotlin-winrt-application-entry")
    val compilerPluginClasspath = kotlinWinRTCompilerPluginClasspath(project)
    val generatorWorkerClasspath = kotlinWinRTGeneratorWorkerClasspath(project)
    val authoringTargetArtifactName = kotlinWinRTAuthoringTargetArtifactName(project)
    val mergedCompilerSupportManifest = project.layout.buildDirectory.file(
        "generated/kotlin-winrt/compiler-support/merged/compiler-support.tsv",
    )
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
        val generatedRoots = listOf(
            generatedJvmSources,
            generatedKmpWinuiSources,
            generatedKmpCommonSources,
            generatedLegacyMainSources,
            generatedJvmAuthoringSources,
            generatedKmpWinuiAuthoringSources,
            generatedKmpCommonAuthoringSources,
            generatedLegacyMainAuthoringSources,
            generatedMingwApplicationEntryRoot,
            project.layout.buildDirectory.dir("generated/kotlin-winrt/appx-resources"),
        ).map { directory -> directory.get().asFile.toPath().toAbsolutePath().normalize() }
        filterPluginOwnedAuthoringSourceRoots(project, kotlinWinRTAuthoringSourceDirs(project), generatedRoots)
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
            listOf("-Xmx2048m", "-XX:+UseSerialGC", "-Dfile.encoding=UTF-8"),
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
    val referenceSources = project.layout.buildDirectory.dir("generated/kotlin-winrt/reference/src")
    val referenceAuthoringSources = project.layout.buildDirectory.dir("generated/kotlin-winrt/reference/authoring")
    val nativeBusinessRoot = project.layout.buildDirectory.dir(NATIVE_BUSINESS_PROJECTION_ROOT)
    val nativeAuthoringTask = project.tasks.register("generateWinRTNativeAuthoring", GenerateWinRTProjectionsTask::class.java) { task ->
        // CsWinRT SourceGenerator2 emits local exports independently of imported projection
        // implementations. Native needs these bodies, but never a full JVM SDK rendering.
        configureProjectionTask(task, nativeBusinessRoot.map { it.dir("src") },
            nativeBusinessRoot.map { it.dir("authoring") }, prepareMetadataOnly = false)
        task.description = "Generates local Native authoring bodies without imported projection implementations."
        task.emitProjectionSources.set(false)
        task.emitJvmAuthoringHostExports.set(false)
        task.authoringTargetArtifactName.set(kotlinWinRTNativeAuthoringTargetArtifactName(project))
        task.preparedMetadataManifest.set(prepareMetadataTask.flatMap {
            it.outputDirectory.file("kotlin-winrt-metadata/resolved-sources.tsv")
        })
        task.authoringCandidatesFile.set(authoringCandidatesTask.flatMap { it.outputFile })
    }
    val referenceTask = project.tasks.register(
        "generateWinRTReferenceProjections", GenerateWinRTProjectionsTask::class.java,
    ) { task ->
        configureProjectionTask(task, referenceSources, referenceAuthoringSources, prepareMetadataOnly = false)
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
            task.authoringTargetArtifactName.set(kotlinWinRTNativeAuthoringTargetArtifactName(project))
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
                filterPluginOwnedAuthoringSourceRoots(
                    project,
                    generateTask.get().sourceRoots.files,
                    emptyList(),
                )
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
    if (project.plugins.hasPlugin("winrt.prebuilt-projection")) {
        val overlays = project.tasks.register("generateWinRTSdkBusinessOverlays", GenerateWinRTSdkOverlaysTask::class.java) { task ->
            task.recipeDirectory.set(referenceTask.flatMap { it.outputDirectory.dir("kotlin-winrt-native-recipe") })
            task.outputDirectory.set(project.layout.buildDirectory.dir("generated/kotlin-winrt-sdk-overlays"))
        }
        val originalSources = project.layout.buildDirectory.dir("generated/kotlin-winrt/src").get().asFile.toPath().toAbsolutePath().normalize()
        val contractSources = referenceSources.get().asFile.toPath().toAbsolutePath().normalize()
        project.tasks.withType(KotlinJvmCompile::class.java).configureEach { task ->
            if (compileUsesSdkOverlaySources(project, task.name)) {
                task.exclude {
                    val path = it.file.toPath().toAbsolutePath().normalize()
                    path.startsWith(originalSources) || path.startsWith(contractSources)
                }
                task.source(overlays.flatMap { it.outputDirectory })
            }
        }
    }
    project.tasks.withType(GenerateWinRTCompilerAuthoredTypeDetailsTask::class.java).configureEach { task ->
        task.windowsSdkRegistryRoots.set(windowsSdkRegistryRoots)
        task.projectionRegistrarFiles.from(
            project.provider {
                if (kotlinWinRTLocalGenerationRequired(project).get()) {
                    listOf(
                        project.layout.buildDirectory
                            .file("generated/kotlin-winrt/compiler-support/merged/projection-registrar.tsv")
                            .get()
                            .asFile,
                    )
                } else {
                    emptyList()
                }
            },
        )
    }

    project.plugins.withId("org.jetbrains.kotlin.jvm") {
        val generatedSources = generatedJvmSources
        val generatedAuthoringSources = generatedJvmAuthoringSources
        generateTask.configure { task ->
            task.outputDirectory.set(generatedSources)
            task.authoringTypeDetailsOutputDirectory.set(generatedAuthoringSources)
            task.emitJvmAuthoringHostExports.set(true)
        }
        addGeneratedSourcesToKotlinMain(project,
            projectionBusinessSourceDirectory(project, generatedAuthoringSources, referenceAuthoringSources))
        addGeneratedSourcesToKotlinMain(project,
            projectionBusinessSourceDirectory(project, generatedSources, referenceSources).map { it.dir("authoring-support") })
        configureKotlinWinRTCompilerPluginClasspath(project)
        configureKotlinWinRTCompilerPluginOptions(
            project = project,
            metadataIndex = generatedSources.map { directory ->
                directory.file("kotlin-winrt-authoring/metadata-index.tsv")
            },
            authoringAssemblyName = project.provider { project.name },
            authoringTargetArtifactName = authoringTargetArtifactName,
            nativeAuthoringTargetArtifactName = kotlinWinRTNativeAuthoringTargetArtifactName(project),
            compilerSupportManifest = mergedCompilerSupportManifest,
            jvmToolchainVersion = extension.application.jvmToolchainVersion,
        )
        configureStandaloneWinRTJvmProjectionCompilation(
            project = project,
            generatedProjectionSources = generatedSources,
            mergedCompilerSupportSources = project.layout.buildDirectory.dir("generated/kotlin-winrt/compiler-support/merged"),
            compilerSupportManifest = mergedCompilerSupportManifest,
            projectionAuthoringTargetArtifactName = authoringTargetArtifactName,
            generateTask = generateTask,
            mergeCompilerSupportTask = mergeCompilerSupportTask,
            referenceSources = referenceSources,
            referenceGeneratorTask = referenceTask,
            referenceSupportTask = referenceSupportTask,
            compilerPluginClasspath = compilerPluginClasspath,
        )
        project.tasks.withType(KotlinJvmCompile::class.java).configureEach(Action<KotlinJvmCompile> { task ->
            if (task.name.startsWith("compileKotlinWinRTProjection") && task.name.endsWith("Reference")) return@Action
            if (compileUsesSdkOverlaySources(project, task.name)) {
                task.dependsOn(referenceTask, referenceSupportTask)
                return@Action
            }
            task.dependsOn(generateTask)
            task.dependsOn(mergeCompilerSupportTask)
        })
        project.tasks.withType(KotlinNativeCompile::class.java).configureEach(Action<KotlinNativeCompile> { task ->
            if (task.name.startsWith("compileWinRTProjectionReferenceKotlin")) return@Action
            if (compileUsesSdkOverlaySources(project, task.name)) {
                task.dependsOn(referenceTask, referenceSupportTask)
                return@Action
            }
            task.dependsOn(generateTask)
            task.dependsOn(mergeCompilerSupportTask)
        })
        configureWinRTAuthoredCandidateValidation(project, extension.packageReferences, generatedSources, generatedAuthoringSources)
    }

    project.plugins.withId("org.jetbrains.kotlin.multiplatform") {
        val generatedSources = generatedKmpWinuiSources
        val generatedAuthoringSources = generatedKmpWinuiAuthoringSources
        configureKotlinWinRTMultiplatformWinuiSourceSet(project)
        generateTask.configure { task ->
            task.outputDirectory.set(generatedSources)
            task.authoringTypeDetailsOutputDirectory.set(generatedAuthoringSources)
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
            task.authoringTargetArtifactName.set(kotlinWinRTNativeAuthoringTargetArtifactName(project))
            task.additionalAuthoringTargetArtifactNames.set(authoringTargetArtifactName.map(::listOf))
        }
        addGeneratedProjectionSourcesToKotlinMultiplatformWinuiMain(project,
            projectionBusinessSourceDirectory(project, generatedSources, referenceSources))
        addGeneratedSourcesToKotlinMultiplatformWinuiMain(project,
            projectionBusinessSourceDirectory(project, generatedSources, referenceSources).map { it.dir("authoring-support") })
        addGeneratedProjectionSourcesToKotlinMultiplatformWinuiMain(
            project,
            projectionBusinessSourceDirectory(project,
                project.layout.buildDirectory.dir("generated/kotlin-winrt/compiler-support/merged"),
                project.layout.buildDirectory.dir("generated/kotlin-winrt/reference/compiler-support")),
        )
        // The source scanner retains the original fragment on every candidate.
        // TypeDetails for a JVM-only class must remain in that JVM fragment.
        project.afterEvaluate {
            winRTMainSourceSets(project).forEach { sourceSet ->
                sourceSet.kotlin.srcDir(projectionBusinessSourceDirectory(project, generatedAuthoringSources,
                    referenceAuthoringSources).map { it.dir("sourceSets/${sourceSet.name}") })
            }
        }
        configureKotlinWinRTCompilerPluginClasspath(project)
        configureKotlinWinRTCompilerPluginOptions(
            project = project,
            metadataIndex = generatedSources.map { directory ->
                directory.file("kotlin-winrt-authoring/metadata-index.tsv")
            },
            authoringAssemblyName = project.provider { project.name },
            authoringTargetArtifactName = authoringTargetArtifactName,
            nativeAuthoringTargetArtifactName = kotlinWinRTNativeAuthoringTargetArtifactName(project),
            compilerSupportManifest = mergedCompilerSupportManifest,
            jvmToolchainVersion = extension.application.jvmToolchainVersion,
        )
        configureStandaloneWinRTJvmProjectionCompilation(
            project = project,
            generatedProjectionSources = generatedSources,
            mergedCompilerSupportSources = project.layout.buildDirectory.dir("generated/kotlin-winrt/compiler-support/merged"),
            compilerSupportManifest = mergedCompilerSupportManifest,
            projectionAuthoringTargetArtifactName = kotlinWinRTNativeAuthoringTargetArtifactName(project),
            generateTask = generateTask,
            mergeCompilerSupportTask = mergeCompilerSupportTask,
            referenceSources = referenceSources,
            referenceGeneratorTask = referenceTask,
            referenceSupportTask = referenceSupportTask,
            compilerPluginClasspath = compilerPluginClasspath,
        )
        project.tasks.withType(KotlinJvmCompile::class.java).configureEach(Action<KotlinJvmCompile> { task ->
            if (task.name.startsWith("compileKotlinWinRTProjection") && task.name.endsWith("Reference")) return@Action
            if (compileUsesSdkOverlaySources(project, task.name)) {
                task.dependsOn(referenceTask, referenceSupportTask)
                return@Action
            }
            task.dependsOn(generateTask)
            task.dependsOn(mergeCompilerSupportTask)
        })
        project.tasks.withType(KotlinNativeCompile::class.java).configureEach(Action<KotlinNativeCompile> { task ->
            if (task.name.startsWith("compileWinRTProjectionReferenceKotlin")) return@Action
            if (compileUsesSdkOverlaySources(project, task.name)) {
                task.dependsOn(referenceTask, referenceSupportTask)
                return@Action
            }
            if (taskNameOwnsStaticProjectionSupport(task.name)) {
                task.dependsOn(generateTask, mergeCompilerSupportTask)
            } else {
                task.dependsOn(nativeAuthoringTask, nativeSupportTask)
            }
        })
        configureStandaloneWinRTNativeProjectionCompilation(
            project, generatedSources,
            project.layout.buildDirectory.dir("generated/kotlin-winrt/compiler-support/merged"),
            generateTask, referenceSources, referenceTask, referenceSupportTask,
            generatedAuthoringSources, referenceAuthoringSources, nativeAuthoringTask, nativeSupportTask,
        )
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
        configureWinRTAuthoredCandidateValidation(project, extension.packageReferences, generatedSources, generatedAuthoringSources)
    }

    project.plugins.withId("java") {
        project.extensions.configure(SourceSetContainer::class.java, Action<SourceSetContainer> {
            it.getByName("main").java.srcDir(
                conditionalGeneratedProjectionSourceDirectory(project,
                    projectionBusinessSourceDirectory(project, generatedJvmSources, referenceSources)),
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

/**
 * Gives generated JVM projections their own Kotlin compilation boundary.
 *
 * The generated source tree remains visible to KMP source sets so Native and metadata
 * compilations can consume it. JVM business compilations filter that tree and instead use the
 * standalone task's classes directory as a library. This keeps a method-body edit in business
 * code from re-entering the fixed projection compiler invocation.
 */
private fun configureStandaloneWinRTJvmProjectionCompilation(
    project: Project,
    generatedProjectionSources: Provider<Directory>,
    mergedCompilerSupportSources: Provider<Directory>,
    compilerSupportManifest: Provider<org.gradle.api.file.RegularFile>,
    projectionAuthoringTargetArtifactName: Provider<String>,
    generateTask: TaskProvider<GenerateWinRTProjectionsTask>,
    mergeCompilerSupportTask: TaskProvider<MergeWinRTCompilerSupportTask>,
    referenceSources: Provider<Directory>,
    referenceGeneratorTask: TaskProvider<GenerateWinRTProjectionsTask>,
    referenceSupportTask: TaskProvider<MergeWinRTCompilerSupportTask>,
    compilerPluginClasspath: org.gradle.api.file.FileCollection,
) {
    project.pluginManager.apply(KotlinApiPlugin::class.java)
    val kotlinApi = project.plugins.getPlugin(KotlinApiPlugin::class.java) as KotlinJvmFactory
    val referenceSupportSources = project.layout.buildDirectory.dir("generated/kotlin-winrt/reference/compiler-support")
    // The JVM plugin callback can run before configureWinRTLibraryModel installs the
    // project-level provider. Resolve it at task execution so the standalone compiler sees the
    // final local/dependency-owned projection decision.
    val localGenerationRequired = project.provider {
        kotlinWinRTLocalGenerationRequired(project).get()
    }
    val isMultiplatformProject = project.extensions.findByType(KotlinMultiplatformExtension::class.java) != null

    fun configureBusinessTask(businessTask: KotlinJvmCompile) {
        if (businessTask.name.contains("Test", ignoreCase = true) ||
            isXamlSemanticTask(businessTask.name) ||
            taskNameOwnsStaticProjectionSupport(businessTask.name)
        ) {
            return
        }

        val projectionTaskName = "compileKotlinWinRTProjection${
            businessTask.name.removePrefix("compileKotlin")
        }"
        val projectionOutput = project.layout.buildDirectory.dir(
            "classes/kotlin-winrt/projection/${businessTask.name}",
        )
        fun registerProjectionCompilation(
            name: String,
            sources: Provider<Directory>,
            supportSources: Provider<Directory>,
            supportManifest: Provider<org.gradle.api.file.RegularFile>,
            output: Provider<Directory>,
            generator: TaskProvider<GenerateWinRTProjectionsTask>,
            support: TaskProvider<MergeWinRTCompilerSupportTask>,
        ): TaskProvider<out KotlinJvmCompile> {
            val projectionCompilerOptions = kotlinApi.createCompilerJvmOptions().apply {
                apiVersion.set(businessTask.compilerOptions.apiVersion)
                languageVersion.set(businessTask.compilerOptions.languageVersion)
                optIn.set(businessTask.compilerOptions.optIn)
                progressiveMode.set(businessTask.compilerOptions.progressiveMode)
                allWarningsAsErrors.set(businessTask.compilerOptions.allWarningsAsErrors)
                extraWarnings.set(businessTask.compilerOptions.extraWarnings)
                suppressWarnings.set(businessTask.compilerOptions.suppressWarnings)
                verbose.set(businessTask.compilerOptions.verbose)
                freeCompilerArgs.set(
                    businessTask.compilerOptions.freeCompilerArgs.map(::withoutKotlinWinRTCompilerPluginOptions),
                )
                javaParameters.set(businessTask.compilerOptions.javaParameters)
                jvmDefault.set(businessTask.compilerOptions.jvmDefault)
                jvmTarget.set(businessTask.compilerOptions.jvmTarget)
                noJdk.set(businessTask.compilerOptions.noJdk)
                moduleName.set(
                    // The projection is owned by its published artifact, independently
                    // of the importing application's root name (KGP's default prefix).
                    projectionAuthoringTargetArtifactName.map { artifactName ->
                        "${artifactName.removeSuffix(".jar")}-winrt-projection"
                    },
                )
            }
            val projectionTask = kotlinApi.registerKotlinJvmCompileTask(
                name,
                projectionCompilerOptions,
            )
            val projectionClasspath = configureWinRTJvmProjectionClasspath(
                project = project,
                taskName = name,
                businessCompilation = project.extensions.findByType(KotlinMultiplatformExtension::class.java)
                    ?.targets?.withType(KotlinJvmTarget::class.java)
                    ?.flatMap { target -> target.compilations }
                    ?.firstOrNull { compilation -> compilation.compileKotlinTaskName == businessTask.name },
            )
            projectionTask.configure(Action<KotlinJvmCompile> { task ->
                task.group = "kotlin-winrt"
                task.description = "Compiles generated WinRT projections independently from business sources."
                listOf(sources, supportSources).forEach { root ->
                    val directories = localGenerationRequired.zip(root) { required, directory ->
                        if (required) listOf(directory.asFile) else emptyList()
                    }
                    task.source(project.files(directories).asFileTree.matching { tree ->
                        tree.include { element -> element.isDirectory || isGeneratedWinRTProjectionSource(element.file) }
                    })
                }
                task.destinationDirectory.set(output)
                // The compiler plugin synthesizes module-wide registration and ABI helpers.
                // A partial IR module cannot replace those outputs coherently. Compile this fixed
                // projection boundary as a whole; unchanged tasks and business code stay incremental.
                (task as org.jetbrains.kotlin.gradle.tasks.KotlinCompile).incremental = false
                task.libraries.from(projectionClasspath)
                task.pluginClasspath.from(compilerPluginClasspath)
                val reference = configureJvmProjectionReferenceArtifact(project, task)
                task.pluginOptions.add(reference.map { directory ->
                    org.jetbrains.kotlin.gradle.plugin.CompilerPluginConfig().apply {
                        addPluginArgument(KOTLIN_WINRT_COMPILER_PLUGIN_ID,
                            org.jetbrains.kotlin.gradle.plugin.FilesSubpluginOption(
                                "compilerSupportReferenceOutputDirectory", listOf(directory.asFile),
                            ))
                    }
                })
                val projectionMetadataIndex = sources.map { directory ->
                    directory.file("kotlin-winrt-authoring/metadata-index.tsv")
                }
                // KGP's file options keep machine/project paths out of the scalar
                // compiler arguments. Track their content separately for relocatable
                // projection bytecode, like CsWinRT's metadata/tool inputs.
                task.inputs.file(projectionMetadataIndex).withPropertyName("winrtProjectionMetadata")
                    .withPathSensitivity(org.gradle.api.tasks.PathSensitivity.RELATIVE)
                task.inputs.files(supportManifest.map { it.asFile.parentFile })
                    .withPropertyName("winrtProjectionSupport")
                    .withPathSensitivity(org.gradle.api.tasks.PathSensitivity.RELATIVE)
                addWinRTCompilerPluginOptions(
                    project = project,
                    freeCompilerArgs = task.compilerOptions.freeCompilerArgs,
                    pluginOptions = task.pluginOptions,
                    taskName = task.name,
                    metadataIndex = projectionMetadataIndex,
                    outputs = compilerAuthoringOutputs(
                        outputDirectory = project.layout.dir(project.provider {
                            task.destinationDirectory.get().asFile
                        }),
                        projectName = project.name,
                    ),
                    authoringAssemblyName = project.provider { project.name },
                    authoringTargetArtifactName = projectionAuthoringTargetArtifactName,
                    projectionSupportOwnerArtifactName = projectionAuthoringTargetArtifactName,
                    compilerSupportManifest = supportManifest,
                )
                task.multiPlatformEnabled.set(false)
                task.dependsOn(generator)
                task.dependsOn(support)
                // Empty sources let Gradle clean previous compiler outputs (NO-SOURCE).
                // onlyIf would preserve classes from a formerly owned SDK projection.
            })

            return projectionTask
        }
        val projectionTask = registerProjectionCompilation(
            projectionTaskName, generatedProjectionSources, mergedCompilerSupportSources,
            compilerSupportManifest, projectionOutput, generateTask, mergeCompilerSupportTask,
        )
        val referenceTaskName = "${projectionTaskName}Reference"
        val referenceTask = registerProjectionCompilation(
            referenceTaskName, referenceSources,
            referenceSupportTask.flatMap { it.outputDirectory },
            referenceSupportTask.flatMap { it.outputDirectory.file("compiler-support.tsv") },
            project.layout.buildDirectory.dir("classes/kotlin-winrt/reference-compiler/${businessTask.name}"),
            referenceGeneratorTask, referenceSupportTask,
        )
        project.tasks.register("verify${projectionTaskName.removePrefix("compile")}ReferenceAbi", VerifyWinRTReferenceAbiTask::class.java) { task ->
            task.group = "verification"
            task.description = "Checks independently compiled WinRT reference declarations against the implementation ABI."
            task.implementationAbi.set(jvmProjectionReferenceArtifact(project, projectionTaskName))
            task.referenceAbi.set(jvmProjectionReferenceArtifact(project, referenceTaskName))
            task.reportFile.set(project.layout.buildDirectory.file("reports/kotlin-winrt/$projectionTaskName-abi.txt"))
            task.dependsOn(projectionTask, referenceTask)
        }

        businessTask.exclude { element ->
            val path = element.file.toPath().toAbsolutePath().normalize()
            (
                path.startsWith(generatedProjectionSources.get().asFile.toPath().toAbsolutePath().normalize()) ||
                    path.startsWith(referenceSources.get().asFile.toPath().toAbsolutePath().normalize()) ||
                    path.startsWith(referenceSupportSources.get().asFile.toPath().toAbsolutePath().normalize()) ||
                    path.startsWith(mergedCompilerSupportSources.get().asFile.toPath().toAbsolutePath().normalize())
                ) && isGeneratedWinRTProjectionSource(element.file)
        }
        val projectionClasses = winRTJvmProjectionOutputFiles(
            projectionTask.flatMap { it.destinationDirectory }, localGenerationRequired,
        )
        // Compile against the ABI artifact; implementation-only projection changes no longer
        // change the business compilation's classpath. Archives and execution still use classes.
        val referenceOutput = jvmProjectionReferenceArtifact(project, referenceTaskName)
        val projectionReference = project.files(referenceTask.map {
            if (localGenerationRequired.get()) listOf(referenceOutput.get().asFile)
            else emptyList<File>()
        })
        businessTask.libraries.from(projectionReference)
        businessTask.friendPaths.from(projectionReference)
        businessTask.dependsOn(referenceTask)

        val jarTaskNames = if (!isMultiplatformProject && businessTask.name == "compileKotlin") {
            listOf("jar")
        } else {
            // KGP publishes the target's main compilation. An auxiliary application
            // compilation must not replace that API artifact or register its tasks
            // again through the single-JVM-target fallback used for host lookup.
            project.extensions.findByType(KotlinMultiplatformExtension::class.java)
                ?.targets?.withType(KotlinJvmTarget::class.java)
                ?.filter { target -> target.compilations.findByName("main")?.compileKotlinTaskName == businessTask.name }
                ?.map { target -> "${target.name}Jar" }.orEmpty()
        }
        val businessReference = configureJvmIncrementalReferenceArtifact(project, businessTask)
        businessTask.pluginOptions.add(businessReference.map { directory ->
            org.jetbrains.kotlin.gradle.plugin.CompilerPluginConfig().apply {
                addPluginArgument(KOTLIN_WINRT_COMPILER_PLUGIN_ID,
                    org.jetbrains.kotlin.gradle.plugin.FilesSubpluginOption(
                        "compilerSupportReferenceOutputDirectory", listOf(directory.asFile),
                    ))
            }
        })
        configureJvmProjectionReferencePublication(project, businessTask, businessReference, projectionReference, jarTaskNames)
        project.tasks.withType(Jar::class.java)
            .matching { jar -> jar.name in jarTaskNames }
            .configureEach { jar ->
                // Authoring metadata and compiler indexes belong to the business compilation;
                // the projection compilation contributes only its fixed class files to the
                // published JVM artifact. Keeping these resource families out avoids duplicate
                // paths while preserving the static projection bytecode.
                jar.from(projectionClasses) { spec ->
                    spec.include("**/*.class")
                    spec.include("META-INF/*-winrt-projection.kotlin_module")
                }
                jar.dependsOn(projectionTask)
            }

        if (!isMultiplatformProject) {
            project.tasks.withType(Jar::class.java)
                .matching { jar -> jar.name.endsWith("SourcesJar") || jar.name == "sourcesJar" }
                .configureEach { jar ->
                    jar.from(generatedProjectionSources)
                    jar.from(mergedCompilerSupportSources)
                    jar.dependsOn(generateTask)
                    jar.dependsOn(mergeCompilerSupportTask)
                }
        }
    }
    // Kotlin target tasks are created while the Kotlin plugin configures its model. Registering a
    // task from a task collection callback is rejected by Gradle's mutation guard, so take a
    // stable snapshot after the model has been evaluated and then add the standalone tasks.
    project.afterEvaluate {
        val nonJvmTargetTasks = nonJvmTargetCompileTaskNames(project)
        val businessTasks = project.tasks.withType(KotlinJvmCompile::class.java)
            .toList()
            .filterNot { task ->
                task.name.contains("Test", ignoreCase = true) ||
                    taskNameOwnsStaticProjectionSupport(task.name) ||
                    task.name in nonJvmTargetTasks
            }
        businessTasks.forEach(::configureBusinessTask)

        // Test compilations do not inherit the custom `libraries` added to their corresponding
        // main compilation. Attach the fixed projection classes explicitly so tests can resolve
        // generated WinRT types without putting the generated sources back into the test compile.
        project.tasks.withType(KotlinJvmCompile::class.java)
            .filter { task -> task.isKotlinJvmTestCompileTask() }
            .forEach { testTask ->
                val projectionTaskName = testTask.kotlinWinRTProjectionTaskName()
                if (project.tasks.findByName(projectionTaskName) !is KotlinJvmCompile) {
                    return@forEach
                }
                val projectionTask = project.tasks.named(projectionTaskName, KotlinJvmCompile::class.java)
                val projectionClasses = winRTJvmProjectionOutputFiles(
                    projectionTask.flatMap { it.destinationDirectory }, localGenerationRequired,
                )
                testTask.libraries.from(projectionClasses)
                testTask.friendPaths.from(projectionClasses)
                testTask.dependsOn(projectionTask)
            }
        project.tasks.withType(Test::class.java)
            .forEach { testTask ->
                val projectionTaskName = testTask.kotlinWinRTProjectionTaskName()
                if (project.tasks.findByName(projectionTaskName) !is KotlinJvmCompile) {
                    return@forEach
                }
                val projectionTask = project.tasks.named(projectionTaskName, KotlinJvmCompile::class.java)
                testTask.setClasspath(
                    testTask.classpath.plus(
                        project.files(winRTJvmProjectionOutputFiles(
                            projectionTask.flatMap { it.destinationDirectory }, localGenerationRequired,
                        )),
                    ),
                )
                testTask.dependsOn(projectionTask)
            }
    }
}

/**
 * Resolves only the libraries that are part of the WinRT projection contract.
 *
 * The Kotlin compilation classpath is intentionally not used here: it contains arbitrary
 * business dependencies and often carries their producer tasks into the fixed projection
 * compiler. Project dependencies and external modules which publish the WinRT identity contract
 * remain available so imported projection types can be referenced without coupling this task to
 * ordinary libraries.
 */
private fun configureWinRTJvmProjectionClasspath(
    project: Project,
    taskName: String,
    businessCompilation: KotlinCompilation<*>?,
): org.gradle.api.artifacts.Configuration {
    val suffix = taskName.removePrefix("compileKotlinWinRTProjection")
    val configuration = project.configurations.maybeCreate(
        "kotlinWinRTProjection${suffix}CompileClasspath",
    ).apply {
        isCanBeConsumed = false
        isCanBeResolved = true
        attributes.attribute(
            org.jetbrains.kotlin.gradle.plugin.KotlinPlatformType.attribute,
            org.jetbrains.kotlin.gradle.plugin.KotlinPlatformType.jvm,
        )
        attributes.attribute(
            Usage.USAGE_ATTRIBUTE,
            project.objects.named(Usage::class.java, Usage.JAVA_API),
        )
        attributes.attribute(
            Category.CATEGORY_ATTRIBUTE,
            project.objects.named(Category::class.java, Category.LIBRARY),
        )
        attributes.attribute(
            LibraryElements.LIBRARY_ELEMENTS_ATTRIBUTE,
            project.objects.named(LibraryElements::class.java, LibraryElements.JAR),
        )
        attributes.attribute(
            Bundling.BUNDLING_ATTRIBUTE,
            project.objects.named(Bundling::class.java, Bundling.EXTERNAL),
        )
    }
    configuration.dependencies.add(
        project.dependencies.create("org.jetbrains.kotlin:kotlin-stdlib:${project.getKotlinPluginVersion()}"),
    )
    configuration.dependencies.add(
        project.dependencies.create(kotlinWinRTRuntimeClasspathDependency(project)),
    )
    configuration.dependencies.add(project.dependencies.create(kotlinWinRTContractsClasspathDependency(project)))
    configuration.dependencies.add(
        project.dependencies.create(kotlinWinRTAuthoringRuntimeClasspathDependency(project)),
    )

    val observed = linkedSetOf<String>()
    fun addWinRTProjectDependency(dependency: ProjectDependency) {
        if (!project.dependsOnWindowsToolkitProject(dependency)) return
        if (!observed.add("project:${dependency.path}")) return
        configuration.dependencies.add(dependency.copy())
    }
    val collectDependencies = {
        project.configurations
            .filter { it.name.isWinRTIdentityDependencySourceConfiguration() }
            .forEach { source ->
                source.dependencies.forEach { dependency ->
                    if (dependency is ProjectDependency) {
                        addWinRTProjectDependency(dependency)
                    }
                }
            }
        winRTProjectionExternalLibraryDependencies(project, businessCompilation).forEach { dependency ->
            configuration.dependencies.add(dependency.copy())
        }
    }
    // KGP finalizes source-set dependency declarations after afterEvaluate callbacks.
    configuration.withDependencies { collectDependencies() }
    return configuration
}

/**
 * Declared external modules of [compilation] which publish the WinRT identity contract.
 *
 * The generator leaves the types owned by such a module to that module, so generated sources
 * reference its projection instead of declaring the types again. The standalone projection
 * compilation therefore needs the module, exactly like a project dependency which applies this
 * plugin. Only the configurations of [compilation] are inspected: a library declared for another
 * target may publish no variant for this one.
 */
private fun winRTProjectionExternalLibraryDependencies(
    project: Project,
    compilation: KotlinCompilation<*>?,
): List<ExternalModuleDependency> {
    val declared = resourceDependencyConfigurationGraph(project, compilation)
        .filter { configuration -> configuration.name.isWinRTIdentityDependencySourceConfiguration() }
        .flatMap { configuration -> configuration.dependencies.toList() }
        .filterIsInstance<ExternalModuleDependency>()
        .filterNot { dependency -> dependency.isKotlinWinRTRuntimeOrAuthoringModule() }
    if (declared.isEmpty()) return emptyList()
    val identityDependencies = project.configurations
        .findByName(KOTLIN_WINRT_LIBRARY_DEPENDENCY_IDENTITY_CONFIGURATION) ?: return emptyList()
    val identityModules = kotlinWinRTIdentityModuleCoordinates(project, identityDependencies)
    val seen = linkedSetOf<String>()
    return declared.filter { dependency ->
        kotlinWinRTIdentityExternalModuleNames(dependency.name)
            .any { moduleName -> "${dependency.group}:$moduleName" in identityModules } &&
            seen.add(listOf(dependency.group, dependency.name, dependency.version).joinToString(":"))
    }
}

/** Native registration and declarations belong to one KLIB, as projection assemblies do in CsWinRT. */
@OptIn(org.jetbrains.kotlin.gradle.InternalKotlinGradlePluginApi::class)
private fun configureStandaloneWinRTNativeProjectionCompilation(
    project: Project,
    generatedSources: Provider<Directory>,
    supportSources: Provider<Directory>,
    generateTask: TaskProvider<GenerateWinRTProjectionsTask>,
    referenceSources: Provider<Directory>,
    referenceGeneratorTask: TaskProvider<GenerateWinRTProjectionsTask>,
    referenceSupportTask: TaskProvider<MergeWinRTCompilerSupportTask>,
    authoringSources: Provider<Directory>,
    referenceAuthoringSources: Provider<Directory>,
    nativeAuthoringTask: TaskProvider<GenerateWinRTProjectionsTask>,
    nativeSupportTask: TaskProvider<MergeWinRTCompilerSupportTask>,
) {
    val kotlin = project.extensions.getByType(KotlinMultiplatformExtension::class.java)
    val localGenerationRequired = project.provider { kotlinWinRTLocalGenerationRequired(project).get() }
    val referenceSupportSources = project.layout.buildDirectory.dir("generated/kotlin-winrt/reference/compiler-support")
    val nativeBusinessOverlays = project.tasks.register("generateWinRTNativeBusinessOverlays", GenerateWinRTSdkOverlaysTask::class.java) {
        it.group = "kotlin-winrt"
        it.description = "Generates Native business overlays from the public projection recipe."
        it.recipeDirectory.set(referenceGeneratorTask.flatMap { generator -> generator.outputDirectory.dir("kotlin-winrt-native-recipe") })
        it.outputDirectory.set(project.layout.buildDirectory.dir("$NATIVE_BUSINESS_PROJECTION_ROOT/overlays"))
    }
    kotlin.targets.withType(KotlinNativeTarget::class.java).all { target ->
        if (!target.isMingwX64Target()) return@all
        val sharedProjectionSources = kotlin.sourceSets.maybeCreate("winRTProjectionMain").apply {
            // During IDE import winuiMain owns the reference declarations. Assigning
            // the same roots to isolated compilations lets the IDE move SDK symbols
            // into a module the shared business source set cannot depend on.
            this.kotlin.setSrcDirs(if (projectionIdeImport(project).get()) emptyList<Any>()
                else listOf(generatedSources, supportSources))
            this.kotlin.include { element -> element.isDirectory || isGeneratedWinRTProjectionSource(element.file) }
        }
        // Register while KGP's model is open. No association with main: that would import
        // business sources/dependencies and reverse the artifact dependency direction.
        val projection = target.compilations.create("winRTProjection")
        val projectionReference = target.compilations.create("winRTProjectionReference")
        val sharedReferenceSources = kotlin.sourceSets.maybeCreate("winRTProjectionReferenceMain").apply {
            this.kotlin.setSrcDirs(if (projectionIdeImport(project).get()) emptyList<Any>() else listOf(
                referenceSources, project.layout.buildDirectory.dir("generated/kotlin-winrt/reference/compiler-support"),
            ))
            this.kotlin.include { element -> element.isDirectory || isGeneratedWinRTProjectionSource(element.file) }
        }
        projectionReference.defaultSourceSet.kotlin.setSrcDirs(emptyList<String>())
        projectionReference.defaultSourceSet.dependsOn(sharedReferenceSources)
        projectionReference.compileTaskProvider.configure { task ->
            task.legacyUnpackedKlib?.set(false)
            task.dependsOn(referenceGeneratorTask, referenceSupportTask)
            task.onlyIf { localGenerationRequired.get() }
            task.outputs.dir(nativeAuthoringOutputDirectory(project, task.name))
        }
        projection.defaultSourceSet.kotlin.setSrcDirs(emptyList<String>())
        projection.defaultSourceSet.dependsOn(sharedProjectionSources)
        projection.defaultSourceSet.dependencies {
            implementation(kotlinWinRTNativeLibraryDependency(project, ":winrt-runtime", "winrt-runtime"))
            implementation(kotlinWinRTNativeLibraryDependency(project, ":winrt-authoring", "winrt-authoring"))
        }
        projection.compileTaskProvider.configure { task ->
            val ideImport = projectionIdeImport(project)
            task.inputs.property("projectionIdeImport", ideImport)
            task.doFirst {
                check(!ideImport.get()) { "WinRT implementation compilation cannot run in IDE import mode; run the build without idea.sync.active." }
            }
            // Keep the existing 2.4 compile output path. Published headers are packed separately.
            task.legacyUnpackedKlib?.set(false)
            // Empty projection inputs legitimately produce no registrar. A file
            // tree tracks its appearance/removal without requiring a missing file.
            task.inputs.files(supportSources.map { directory ->
                directory.asFileTree.matching { it.include("projection-registrar.tsv") }
            })
                .withPropertyName("winRTProjectionRegistrar")
                .withPathSensitivity(org.gradle.api.tasks.PathSensitivity.RELATIVE)
            task.outputs.dir(nativeAuthoringOutputDirectory(project, task.name))
            task.dependsOn(generateTask)
            task.onlyIf { localGenerationRequired.get() }
        }
        project.afterEvaluate {
            // A reference KLIB and its implementation must have the same unique module name.
            // Capture the compiler INPUT, not a task-backed output provider: reference production
            // must never acquire an implicit dependency on the implementation compiler.
            val projectionModuleName = projection.compileTaskProvider.get().compilerOptions.moduleName.get()
            projectionReference.compileTaskProvider.configure { it.compilerOptions.moduleName.set(projectionModuleName) }
            project.configurations.getByName(projectionReference.compileDependencyConfigurationName)
                .extendsFrom(project.configurations.getByName(projection.compileDependencyConfigurationName))
            val compilerHome = project.kotlinNativeHome()
            project.tasks.register("verifyWinRTProjectionReferenceAbi${target.name.replaceFirstChar(Char::uppercase)}",
                VerifyWinRTNativeReferenceAbiTask::class.java) { task ->
                task.group = "verification"
                task.dependsOn(projection.compileTaskProvider, projectionReference.compileTaskProvider)
                task.implementationKlib.set(project.layout.file(projection.compileTaskProvider.flatMap { it.outputFile }))
                task.referenceKlib.set(project.layout.file(projectionReference.compileTaskProvider.flatMap { it.outputFile }))
                task.compilerClasspath.from(compilerHome.map { File(it, "konan/lib/kotlin-native-compiler-embeddable.jar") })
                task.javaLauncher.set(project.extensions.getByType(org.gradle.jvm.toolchain.JavaToolchainService::class.java)
                    .launcherFor { it.languageVersion.set(org.gradle.jvm.toolchain.JavaLanguageVersion.of(25)) })
                task.reportDirectory.set(project.layout.buildDirectory.dir("reports/kotlin-winrt/${target.name}-reference-abi"))
            }
            // Every compiler consumes dependency contracts, including projection producers.
            // Otherwise a layered SDK reference pulls the lower SDK's implementation build.
            // Only nativeDemandConfiguration selects recipes for implementation generation.
            if (!projectionIdeImport(project).get()) target.compilations.forEach { compilation ->
                project.configurations.getByName(compilation.compileDependencyConfigurationName)
                    .attributes.attribute(WINRT_NATIVE_PROJECTION_ARTIFACT, "reference")
            }
            // KGP maps project dependencies through its standard target variants.
            // Selecting our build-only header variant during sync loses that mapping
            // and drops the dependency project's source modules from IDE resolution.
            val hasProjection = kotlinWinRTLocalGenerationRequired(project).get() && generateTask.get().emitProjectionSources.get()
            // IDE fragments retain reference declarations. Build-only input replacement
            // must not hide those declarations from KGP's imported compilation model.
            if (!project.plugins.hasPlugin("winrt.prebuilt-projection") && !projectionIdeImport(project).get()) {
                val replacedRoots = listOf(generatedSources, supportSources, referenceSources,
                    referenceSupportSources, authoringSources, referenceAuthoringSources)
                    .map { it.get().asFile.toPath().toAbsolutePath().normalize() }
                target.compilations.filter { it != projection && it != projectionReference }.forEach { business ->
                    business.compileTaskProvider.configure { task ->
                        val fragmentAdditions = linkedMapOf<String, org.gradle.api.file.ConfigurableFileCollection>()
                        // KGP also snapshots empty common fragments exposing the JVM
                        // output directories. Excluding their files does not remove those
                        // directory inputs. Order the producers if a mixed/publication
                        // graph requests them, without adding a Native dependency on them.
                        task.mustRunAfter(generateTask, project.tasks.named("mergeWinRTCompilerSupport"))
                        task.exclude { element ->
                            val path = element.file.toPath().toAbsolutePath().normalize()
                            replacedRoots.any(path::startsWith)
                        }
                        // commonSources is also an input independently of K2 fragments.
                        // Do not invalidate Native when JVM regenerates SDK implementation files.
                        val originalCommonSources = project.files(task.commonSources.from.toList())
                        task.commonSources.setFrom(originalCommonSources.filter { source ->
                            val path = source.toPath().toAbsolutePath().normalize()
                            replacedRoots.none(path::startsWith)
                        })
                        // Keep target-only TypeDetails in their original source-set slice.
                        business.allKotlinSourceSets.map { it.name }.forEach { sourceSetName ->
                            val details = nativeAuthoringTask.flatMap {
                                it.authoringTypeDetailsOutputDirectory.dir("sourceSets/$sourceSetName")
                            }
                            task.source(details)
                            fragmentAdditions.getOrPut(sourceSetName) { project.files() }.from(details)
                            if (sourceSetName != business.defaultSourceSet.name) task.commonSources.from(details)
                        }
                        if (business.allKotlinSourceSets.any { it.name == "winuiMain" }) {
                            val authoringSupport = nativeAuthoringTask.flatMap { it.outputDirectory.dir("authoring-support") }
                            val support = nativeSupportTask.flatMap { it.outputDirectory }
                            task.source(authoringSupport, support)
                            // These files used to belong to winuiMain. Preserve common
                            // source semantics for OptionalExpectation JVM annotations.
                            task.commonSources.from(authoringSupport, support)
                            fragmentAdditions.getOrPut("winuiMain") { project.files() }.from(authoringSupport, support)
                            if (hasProjection) {
                                val overlays = nativeBusinessOverlays.flatMap { it.outputDirectory }
                                task.source(overlays)
                                task.commonSources.from(overlays)
                                fragmentAdditions.getValue("winuiMain").from(overlays)
                            }
                        }
                        // K2 uses fragment ownership rather than just -Xcommon-sources.
                        // Copy each task's fragment, preserving its refines/dependency graph.
                        task.multiplatformStructure.fragments.set(task.multiplatformStructure.fragments.get().map { fragment ->
                            fragment.copy(sources = project.files(fragment.sources.filter { source ->
                                val path = source.toPath().toAbsolutePath().normalize()
                                replacedRoots.none(path::startsWith)
                            }, fragmentAdditions[fragment.fragmentName]))
                        })
                    }
                }
            }
            if (hasProjection && project.plugins.hasPlugin("winrt.prebuilt-projection")) {
                val overlays = project.tasks.named("generateWinRTSdkBusinessOverlays", GenerateWinRTSdkOverlaysTask::class.java)
                val originalSources = generatedSources.get().asFile.toPath().toAbsolutePath().normalize()
                val originalSupport = supportSources.get().asFile.toPath().toAbsolutePath().normalize()
                val contractSources = referenceSources.get().asFile.toPath().toAbsolutePath().normalize()
                val contractSupport = referenceSupportSources.get().asFile.toPath().toAbsolutePath().normalize()
                target.compilations.filter { it != projection && it != projectionReference }.forEach { compilation ->
                    compilation.compileTaskProvider.configure { task ->
                        task.exclude { element ->
                            val path = element.file.toPath().toAbsolutePath().normalize()
                            path.startsWith(originalSources) || path.startsWith(originalSupport) ||
                                path.startsWith(contractSources) || path.startsWith(contractSupport)
                        }
                        task.source(overlays.flatMap { it.outputDirectory })
                    }
                }
            }
            target.binaries.configureEach { binary ->
                val implementations = nativeDemandConfiguration(project, binary.compilation)
                val mainOutput = binary.compilation.output.classesDirs
                // Test/custom compilations retain associated business code at the final link.
                // Reference projections remain compiler contracts, never implementation inputs.
                val localBusinessCompilations =
                    (binary.compilation.allAssociatedCompilations + binary.compilation)
                        .filter { it != projection && it != projectionReference }
                val localBusinessOutputs = project.files(localBusinessCompilations.map { it.output.classesDirs })
                val localReference = projectionReference.compileTaskProvider.flatMap { it.outputFile }
                val demand = project.tasks.register("${binary.name}WinRTDemandImplementation", BuildWinRTNativeDemandTask::class.java) { task ->
                    val reuse = project.gradle.sharedServices.registerIfAbsent(
                        // Sibling projects can load the toolkit in distinct plugin classloaders (for
                        // example, an app with KSP and its background-task library). A build-wide
                        // service instance cannot cross that type boundary. Share within the project;
                        // the locked persistent cache below still allows cross-project reuse.
                        "kotlinWinRTNativeProjectionCompilation:${project.path}", NativeProjectionCompilationService::class.java) { spec ->
                        spec.parameters.projectIdentity.set(project.rootProject.projectDir.canonicalPath)
                        spec.parameters.cacheDirectory.set(sharedWinRTCacheDirectory(project, "native-projection-compilations-v1").toFile())
                    }
                    task.compilationReuse.set(reuse)
                    task.usesService(reuse)
                    task.onlyIf { mainOutput.files.any(File::exists) }
                    task.demandArtifacts.from(implementations.filter {
                        it.extension == "winrt-recipe" || it.name.endsWith(".winrt-uses")
                    })
                    if (hasProjection) task.demandArtifacts.from(project.tasks.named("${target.name}WinRTNativeRecipe", PackWinRTNativeRecipeTask::class.java).flatMap { it.outputFile })
                    localBusinessCompilations.forEach { compilation ->
                        task.localUses.from(project.files(nativeAuthoringOutputDirectory(project, compilation.compileTaskProvider.name)
                            .map { it.file("kotlin-winrt/native-projection-uses.tsv") }).builtBy(compilation.compileTaskProvider))
                    }
                    task.referenceLibraries.from(binary.compilation.compileDependencyFiles)
                    if (hasProjection) task.referenceLibraries.from(project.files(localReference).builtBy(projectionReference.compileTaskProvider))
                    task.compilerClasspath.from(compilerHome.map { File(it, "konan/lib/kotlin-native-compiler-embeddable.jar") },
                        compilerHome.map { File(it, "konan/lib/trove4j.jar") })
                    // Native loads these builtins implicitly, outside explicit -library arguments.
                    task.compilerDistributionFiles.from(compilerHome.map { File(it, "klib/common") },
                        compilerHome.map { File(it, "klib/platform/mingw_x64") },
                        compilerHome.map { File(it, "konan/konan.properties") })
                    task.pluginClasspath.from(kotlinWinRTCompilerPluginClasspath(project, native = true))
                    task.javaLauncher.set(project.extensions.getByType(org.gradle.jvm.toolchain.JavaToolchainService::class.java)
                        .launcherFor { it.languageVersion.set(org.gradle.jvm.toolchain.JavaLanguageVersion.of(25)) })
                    task.compilerJvmArgs.set(project.providers.gradleProperty("kotlin.native.jvmArgs")
                        .map { it.split(Regex("\\s+")) }.orElse(listOf("-Xmx8192M", "-XX:+UseG1GC")))
                    task.outputDirectory.set(project.layout.buildDirectory.dir("kotlin-winrt/native-demand/${binary.name}"))
                }
                binary.linkTaskProvider.configure { task ->
                    task.libraries.setFrom(implementations.filter {
                        it != localReference.get() && it.exists() && (it.isDirectory || it.extension == "klib")
                    }, localBusinessOutputs, compilerHome.map { File(it, "klib/common/stdlib") },
                        demand.map { it.outputDirectory.get().asFileTree.matching { pattern -> pattern.include("*.klib") } })
                    task.dependsOn(demand)
                }
            }
            if (!hasProjection) {
                configureNativeDemandVariant(project, target, projectionReference, false)
                return@afterEvaluate
            }
            // Metadata-only model/resource libraries have no projection KLIB.
            // Keep their authoring/XAML pipeline, but do not publish or depend on
            // the nonexistent output of the NO-SOURCE projection compilation.
            if (!generateTask.get().emitProjectionSources.get()) return@afterEvaluate
            project.configurations.getByName(projection.defaultSourceSet.implementationConfigurationName)
                .withDependencies { dependencies ->
                    val seen = linkedSetOf<String>()
                    project.configurations.filter { it.name.isWinRTIdentityDependencySourceConfiguration() }
                        .flatMap { it.dependencies.toList() }
                        .filterIsInstance<ProjectDependency>()
                        .filter { dependency ->
                            project.dependsOnWindowsToolkitProject(dependency) && seen.add(dependency.path)
                        }.forEach { dependency -> dependencies.add(dependency.copy()) }
                    winRTProjectionExternalLibraryDependencies(project, target.compilations.getByName("main"))
                        .forEach { dependency -> dependencies.add(dependency.copy()) }
                }
            val referenceArtifact = projectionReference.compileTaskProvider.flatMap { it.outputFile }
            val compiledReference = project.files(referenceArtifact).builtBy(projectionReference.compileTaskProvider)
            // The local compiler sees the reference without asking IDE import to produce it.
            // Published variants provide the separate transitive dependency edge.
            val projectionLibraryReference = project.files(project.provider { referenceArtifact.get() })
            // The direct file reference above is intentionally not builtBy-linked: adding that
            // edge to a source-set dependency makes IDE metadata import compile the projection.
            // Metadata transforms still inspect the file during a regular build, so establish an
            // ordering edge without pulling the producer into sync-only task graphs.
            // The metadata transforms of the other projects inspect the KLIB as well, once it
            // reaches them through the published variant below; they need not apply this plugin.
            project.rootProject.allprojects { other ->
                other.tasks.matching { task -> isKotlinMetadataTransformTask(task.name) }.configureEach { task ->
                    task.mustRunAfter(projection.compileTaskProvider, projectionReference.compileTaskProvider)
                }
            }
            // cinterop passes the same business dependency files to its own compiler, so
            // Gradle rejects the undeclared read of the projection KLIB without this ordering.
            project.tasks.withType(CInteropProcess::class.java).configureEach { task ->
                if (task.konanTarget == target.konanTarget) {
                    task.mustRunAfter(projection.compileTaskProvider, projectionReference.compileTaskProvider)
                }
            }
            target.compilations.filter { it != projection && it != projectionReference }.forEach { business ->
                // KGP interprets associated compilations as test/friend modules in IDE
                // models. Import uses declarations in winuiMain, so keep build-only
                // friendship and reference artifacts out of that model.
                if (projectionIdeImport(project).get()) return@forEach
                // Business overlays retain access to internal helpers from their own projection
                // module. Friendship is one-way; the projection never sees business declarations.
                business.associateWith(projectionReference)
                // The reference is private to this compiler invocation. Putting it on a
                // source-set dependency exports it beside the implementation to Native users.
                project.dependencies.add(business.compileDependencyConfigurationName, projectionLibraryReference)
                business.compileTaskProvider.configure { task ->
                    // Keep the producer edge on the build classpath only. A source-set file
                    // dependency with builtBy makes IDE import compile during sync; the
                    // associated compilation already exposes projection sources to the IDE.
                    task.libraries.from(compiledReference)
                    task.exclude { element ->
                        val path = element.file.toPath().toAbsolutePath().normalize()
                        (path.startsWith(generatedSources.get().asFile.toPath().toAbsolutePath().normalize()) ||
                            path.startsWith(referenceSources.get().asFile.toPath().toAbsolutePath().normalize()) ||
                            path.startsWith(referenceSupportSources.get().asFile.toPath().toAbsolutePath().normalize()) ||
                            path.startsWith(supportSources.get().asFile.toPath().toAbsolutePath().normalize())) &&
                            isGeneratedWinRTProjectionSource(element.file)
                    }
                }
            }
            // Publish the official ABI header, like CsWinRT reference assemblies.
            // The local reference compiler output remains private to overlay compilation.
            project.configurations.getByName(target.apiElementsConfigurationName).outgoing.artifact(
                nativeProjectionReferenceArtifact(project, projectionReference)) {
                it.classifier = "winrt-projection-reference"
                it.extension = "klib"
                it.type = "klib"
                it.builtBy(projectionReference.compileTaskProvider)
            }
            configureNativeProjectionReferenceVariants(project, target, projectionReference)
            configureNativeDemandVariant(project, target, projectionReference, true)
        }
    }
}

internal fun isKotlinMetadataCompileTask(taskName: String): Boolean =
    taskName.startsWith("compile") && taskName.endsWith("KotlinMetadata")

internal fun isKotlinMetadataTransformTask(taskName: String): Boolean =
    taskName.startsWith("transform") && taskName.endsWith("DependenciesMetadata")

private fun configureWinRTAuthoredCandidateValidation(
    project: Project,
    extension: PackageReferencesConfiguration,
    generatedSources: org.gradle.api.provider.Provider<org.gradle.api.file.Directory>,
    generatedAuthoringSources: org.gradle.api.provider.Provider<org.gradle.api.file.Directory>,
) {
    val isMultiplatformProject = project.extensions.findByType(KotlinMultiplatformExtension::class.java) != null
    project.tasks.withType(KotlinJvmCompile::class.java).all { compileTask ->
        if (!compileTask.name.startsWith("compileKotlin") ||
            taskNameOwnsStaticProjectionSupport(compileTask.name) ||
            // A XAML semantic compilation gets no authoring options and writes no candidates.
            isXamlSemanticTask(compileTask.name) ||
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
            generatedSources = generatedSources,
            generatedAuthoringSources = generatedAuthoringSources,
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
        val outputDirectory = nativeAuthoringOutputDirectory(project, compileTask.name)
        compileTask.outputs.dir(outputDirectory)
        val outputs = compilerAuthoringOutputs(
            outputDirectory = outputDirectory,
            projectName = project.name,
        )
        registerWinRTAuthoredCandidateValidation(
            project = project,
            extension = extension,
            generatedSources = if (project.plugins.hasPlugin("winrt.prebuilt-projection")) generatedSources else
                project.layout.buildDirectory.dir("$NATIVE_BUSINESS_PROJECTION_ROOT/src"),
            generatedAuthoringSources = if (project.plugins.hasPlugin("winrt.prebuilt-projection")) generatedAuthoringSources else
                project.layout.buildDirectory.dir("$NATIVE_BUSINESS_PROJECTION_ROOT/authoring"),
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

/**
 * Whether the authored metadata of a Kotlin/JVM compilation is a resource of [project]. An
 * application stages that metadata into its package instead, and an unpackaged one copies the
 * package into the same resource directory. The package references passed along with a
 * compilation do not carry this; only the extension knows whether an application is declared.
 */
internal fun shipsAuthoredMetadataAsResource(project: Project): Boolean =
    project.extensions.findByType(WindowsExtension::class.java)?.applicationEnabled?.get() != true

private fun registerWinRTAuthoredCandidateValidation(
    project: Project,
    extension: PackageReferencesConfiguration,
    generatedSources: org.gradle.api.provider.Provider<org.gradle.api.file.Directory>,
    generatedAuthoringSources: org.gradle.api.provider.Provider<org.gradle.api.file.Directory>,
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
            task.scannerAuthoringTypeDetails.from(generatedAuthoringSources)
            task.compilerAuthoringTypeDetails.from(
                compilerAuthoringTypeDetailsOutputDirectory(project, compileTaskName),
            )
            task.outputFile.set(
                project.layout.buildDirectory.file("kotlin-winrt/validation/${compileTaskName}/authored-candidates.txt"),
            )
            task.dependsOn(if (artifactPublication == WinRTAuthoredArtifactPublication.Native &&
                !project.plugins.hasPlugin("winrt.prebuilt-projection")) "generateWinRTNativeAuthoring" else "generateWinRTProjections")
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
            task.metadataInputFiles.from(
                project.provider {
                    explicitMetadataInputFiles(extension.metadataInputs.get())
                },
            )
            task.projectionRegistrarFiles.from(
                generatedSources.map { directory ->
                    directory.file("kotlin-winrt-support/projection-registrar.tsv")
                },
            )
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

private data class CompilerAuthoringOutputs(
    val outputDirectory: Provider<Directory>,
    val typeIndex: Provider<RegularFile>,
    val authoredCandidates: Provider<RegularFile>,
    val authoredMetadata: Provider<RegularFile>,
    val authoredWinmd: Provider<RegularFile>,
    val authoredHostManifest: Provider<RegularFile>,
)

private fun nativeAuthoringOutputDirectory(
    project: Project,
    compileTaskName: String,
): Provider<Directory> =
    project.layout.buildDirectory.dir("kotlin-winrt/native-authoring/$compileTaskName")

private fun compilerAuthoringTypeDetailsOutputDirectory(
    project: Project,
    compileTaskName: String,
): Provider<Directory> =
    project.layout.buildDirectory.dir("generated/kotlin-winrt-compiler-authoring/$compileTaskName/src/commonMain/kotlin")

private fun compilerAuthoringOutputs(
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

private fun configureKotlinWinRTCompilerPluginClasspath(project: Project) {
    val configuredConfigurations = mutableSetOf<String>()
    project.configurations
        .matching { configuration ->
            configuration.name.contains("compilerPluginClasspath", ignoreCase = true)
        }
        .configureEach { configuration ->
            if (configuredConfigurations.add(configuration.name)) {
                addKotlinWinRTCompilerPluginDependencies(project, configuration)
            }
        }
}

private fun kotlinWinRTCompilerPluginClasspath(project: Project, native: Boolean = false): Configuration {
    val name = if (native) KOTLIN_WINRT_COMPILER_PLUGIN_CONFIGURATION + "Native" else KOTLIN_WINRT_COMPILER_PLUGIN_CONFIGURATION
    return project.configurations.findByName(name)
        ?: project.configurations.create(name).also { configuration ->
            configuration.isCanBeConsumed = false
            configuration.isCanBeResolved = true
            addKotlinWinRTCompilerPluginDependencies(project, configuration, native)
        }
}

private fun addKotlinWinRTCompilerPluginDependencies(project: Project, configuration: Configuration, native: Boolean = false) {
    // The toolkit may be applied before KGP. Select only when the classpath is requested,
    // after the consumer's Kotlin plugin is present, and retain project artifact build dependencies.
    configuration.dependencies.addAllLater(project.provider {
        val isNative = native || configuration.hierarchy.any { it.name == "kotlinNativeCompilerPluginClasspath" }
        val version = if (isNative) project.kotlinNativeCompilerVersion() else project.getKotlinPluginVersion()
        (listOf(kotlinWinRTCompilerPluginDependency(project, version)) + kotlinWinRTCompilerPluginRuntimeDependencies(project, version))
            .map(project.dependencies::create)
    })
}

private fun kotlinWinRTGeneratorWorkerClasspath(project: Project) =
    project.files(
        kotlinWinRTPluginClasspathLocation(project),
        project.configurations.findByName(KOTLIN_WINRT_GENERATOR_WORKER_CONFIGURATION)
            ?: project.configurations.create(KOTLIN_WINRT_GENERATOR_WORKER_CONFIGURATION).also { configuration ->
                configuration.isCanBeConsumed = false
                configuration.isCanBeResolved = true
                val version = kotlinWinRTPluginVersion()
                val includedBuildArtifacts = kotlinWinRTIncludedBuildArtifacts(project, "winrt-runtime-contracts", "winrt-runtime", "winrt-metadata", "winrt-generator")
                if (includedBuildArtifacts.isNotEmpty()) {
                    includedBuildArtifacts.forEach { artifact ->
                        project.dependencies.add(configuration.name, project.files(artifact))
                    }
                } else if (kotlinWinRTHasLocalGeneratorWorkerProjects(project)) {
                    project.dependencies.add(
                        configuration.name,
                        kotlinWinRTProjectOrModuleDependency(project, ":winrt-runtime", "winrt-runtime", version),
                    )
                    project.dependencies.add(
                        configuration.name,
                        kotlinWinRTProjectOrModuleDependency(project, ":winrt-metadata", "winrt-metadata", version),
                    )
                    project.dependencies.add(
                        configuration.name,
                        kotlinWinRTProjectOrModuleDependency(project, ":winrt-generator", "winrt-generator", version),
                    )
                } else {
                    (kotlinWinRTLocalGeneratorWorkerClasspath(project) ?: kotlinWinRTPluginMetadataGeneratorWorkerClasspath())
                        ?.let { files ->
                        project.dependencies.add(configuration.name, project.files(files))
                    } ?: run {
                        project.dependencies.add(
                            configuration.name,
                            kotlinWinRTProjectOrModuleDependency(project, ":winrt-runtime", "winrt-runtime", version),
                        )
                        project.dependencies.add(
                            configuration.name,
                            kotlinWinRTProjectOrModuleDependency(project, ":winrt-metadata", "winrt-metadata", version),
                        )
                        project.dependencies.add(
                            configuration.name,
                            kotlinWinRTProjectOrModuleDependency(project, ":winrt-generator", "winrt-generator", version),
                        )
                    }
                }
                project.dependencies.add(
                    configuration.name,
                    project.dependencies.create("com.squareup:kotlinpoet-jvm:1.18.1").also { dependency ->
                        (dependency as? ExternalModuleDependency)?.isTransitive = false
                    },
                )
            },
    )

private fun kotlinWinRTHasLocalGeneratorWorkerProjects(project: Project): Boolean =
    listOf(":winrt-runtime", ":winrt-metadata", ":winrt-generator").all { projectPath ->
        project.rootProject.findProject(projectPath) != null
    }

private fun kotlinWinRTProjectOrModuleDependency(
    project: Project,
    projectPath: String,
    moduleName: String,
    version: String,
): Any =
    if (project.rootProject.findProject(projectPath) != null) {
        project.dependencies.project(mapOf("path" to projectPath))
    } else {
        "io.github.compose-fluent:$moduleName:$version"
    }

private fun kotlinWinRTPluginClasspathLocation(project: Project): Any =
    runCatching {
        val location = GenerateWinRTProjectionsTask::class.java.protectionDomain?.codeSource?.location
        requireNotNull(location) { "kotlin-winrt Gradle plugin code source is unavailable." }
        project.files(File(location.toURI()))
    }.getOrElse {
        project.files()
    }

private fun kotlinWinRTCompilerPluginDependency(project: Project, kotlinVersion: String): Any {
    val moduleName = KotlinWinRTCompilerVersions.artifact("winrt-compiler-plugin", kotlinVersion)
    kotlinWinRTPluginMetadataArtifact(project, moduleName)?.let { artifact ->
        return artifact
    }
    val localCompilerPlugin = project.rootProject.findProject(
        KotlinWinRTCompilerVersions.projectPath(":winrt-compiler-plugin", kotlinVersion),
    )
    return if (localCompilerPlugin != null) {
        project.dependencies.project(mapOf("path" to localCompilerPlugin.path))
    } else {
        "io.github.compose-fluent:$moduleName:${kotlinWinRTPluginVersion()}"
    }
}

private fun kotlinWinRTRuntimeDependency(project: Project): Any {
    val dependency = kotlinWinRTLocalOrPluginUnderTestDependency(
        project = project,
        projectPath = ":winrt-runtime",
        moduleName = "winrt-runtime",
    ) ?: "io.github.compose-fluent:winrt-runtime:${kotlinWinRTPluginVersion()}"
    // Local/TestKit JARs have no POM to supply the split runtime contract transitively.
    return if (dependency is org.gradle.api.file.FileCollection) {
        project.files(dependency, kotlinWinRTPluginMetadataArtifact(project, "winrt-runtime-contracts"))
    } else dependency
}

private fun kotlinWinRTRuntimeClasspathDependency(project: Project): Any {
    return kotlinWinRTLocalOrPluginUnderTestDependency(
        project = project,
        projectPath = ":winrt-runtime",
        moduleName = "winrt-runtime",
    )
        ?: kotlinWinRTStandaloneArtifact(kotlinWinRTCodeSourceFile("io.github.composefluent.winrt.runtime.ComObjectReference"))?.let(project::files)
        ?: "io.github.compose-fluent:winrt-runtime:${kotlinWinRTPluginVersion()}"
}

private fun kotlinWinRTContractsClasspathDependency(project: Project): Any =
    kotlinWinRTPluginMetadataArtifact(project, "winrt-runtime-contracts")
        ?: project.rootProject.findProject(":winrt-runtime:contracts")?.let { contracts ->
            project.dependencies.project(mapOf("path" to contracts.path, "configuration" to "jvmRuntimeElements"))
        }
        ?: "io.github.compose-fluent:winrt-runtime-contracts-jvm:${kotlinWinRTPluginVersion()}"

private fun kotlinWinRTAuthoringDependency(project: Project): Any {
    return kotlinWinRTLocalOrPluginUnderTestDependency(
        project = project,
        projectPath = ":winrt-authoring",
        moduleName = "winrt-authoring",
    ) ?: "io.github.compose-fluent:winrt-authoring:${kotlinWinRTPluginVersion()}"
}

private fun kotlinWinRTAuthoringRuntimeClasspathDependency(project: Project): Any {
    return kotlinWinRTLocalOrPluginUnderTestDependency(
        project = project,
        projectPath = ":winrt-authoring",
        moduleName = "winrt-authoring",
    )
        ?: kotlinWinRTStandaloneArtifact(kotlinWinRTCodeSourceFile("io.github.composefluent.winrt.authoring.WinRTAuthoringHostExports"))?.let(project::files)
        ?: "io.github.compose-fluent:winrt-authoring:${kotlinWinRTPluginVersion()}"
}

/**
 * Native compilations consume KLIBs. The plugin's own classpath carries only the JVM JARs of
 * these modules, so outside the source build the multiplatform publication is the only usable
 * source: Gradle selects its mingwX64 variant through the compilation's attributes.
 */
private fun kotlinWinRTNativeLibraryDependency(
    project: Project,
    projectPath: String,
    moduleName: String,
): Any {
    val localProject = project.rootProject.findProject(projectPath)
    return if (localProject != null) {
        project.dependencies.project(mapOf("path" to localProject.path))
    } else {
        "io.github.compose-fluent:$moduleName:${kotlinWinRTPluginVersion()}"
    }
}

private fun kotlinWinRTLocalOrPluginUnderTestDependency(
    project: Project,
    projectPath: String,
    moduleName: String,
): Any? {
    val localProject = project.rootProject.findProject(projectPath)
    if (localProject != null) {
        return project.dependencies.project(mapOf("path" to localProject.path))
    }
    return kotlinWinRTPluginMetadataArtifact(project, moduleName)
}

private fun kotlinWinRTCompilerPluginRuntimeDependencies(project: Project, kotlinVersion: String): List<Any> {
    val runtimeDependencies = mutableListOf<Any>()
    runtimeDependencies += kotlinWinRTCompilerPluginSupportDependency(
        project = project,
        projectPath = ":winrt-compiler-plugin:callsite-contract",
        moduleName = "callsite-contract",
    )
    runtimeDependencies += kotlinWinRTCompilerPluginSupportDependency(
        project = project,
        projectPath = KotlinWinRTCompilerVersions.projectPath(":winrt-compiler-plugin:callsite-lowering", kotlinVersion),
        moduleName = KotlinWinRTCompilerVersions.artifact("callsite-lowering", kotlinVersion),
    )
    // Compiler plugins execute on the JVM even when producing a Native KLIB.
    // File-based included-build artifacts do not carry transitive dependencies.
    runtimeDependencies += kotlinWinRTContractsClasspathDependency(project)
    // The compiler-plugin artifact is loaded from plugin-under-test metadata in consuming
    // builds, so its implementation dependencies are not brought in transitively.
    runtimeDependencies.add("org.jetbrains.kotlinx:kotlinx-serialization-core-jvm:1.9.0")
    runtimeDependencies.add("org.jetbrains.kotlinx:kotlinx-serialization-json-jvm:1.9.0")
    kotlinWinRTPluginMetadataArtifact(project, "winrt-metadata")?.let { artifact ->
        runtimeDependencies += artifact
        return runtimeDependencies
    }
    val localMetadataProject = project.rootProject.findProject(":winrt-metadata")
    if (localMetadataProject != null) {
        runtimeDependencies += project.dependencies.project(mapOf("path" to localMetadataProject.path))
        return runtimeDependencies
    }
    runtimeDependencies += kotlinWinRTPluginMetadataArtifact(project, "winrt-metadata")
        ?: kotlinWinRTStandaloneArtifact(kotlinWinRTCodeSourceFile(WinRTMetadataSource::class.java))
            ?.let(project::files)
        ?: "io.github.compose-fluent:winrt-metadata:${kotlinWinRTPluginVersion()}"
    return runtimeDependencies
}

private fun kotlinWinRTCompilerPluginSupportDependency(
    project: Project,
    projectPath: String,
    moduleName: String,
): Any =
    kotlinWinRTLocalOrPluginUnderTestDependency(
        project = project,
        projectPath = projectPath,
        moduleName = moduleName,
    ) ?: "io.github.compose-fluent:$moduleName:${kotlinWinRTPluginVersion()}"

private fun kotlinWinRTLocalGeneratorWorkerClasspath(project: Project): List<File>? {
    val files = listOf(
        kotlinWinRTCodeSourceFile("io.github.composefluent.winrt.runtime.Guid"),
        kotlinWinRTCodeSourceFile("io.github.composefluent.winrt.runtime.ComObjectReference"),
        kotlinWinRTCodeSourceFile(WinRTMetadataSource::class.java),
        kotlinWinRTCodeSourceFile(KotlinProjectionGenerator::class.java),
    )
    if (files.any { file -> file == null || !file.exists() }) {
        return null
    }
    return files
        .filterNotNull()
        .distinctBy { file -> file.toPath().toAbsolutePath().normalize() }
}

private fun kotlinWinRTPluginMetadataGeneratorWorkerClasspath(): List<File>? {
    val metadataFile = kotlinWinRTPluginUnderTestMetadataFile() ?: return null
    val classpath = Properties().run {
        metadataFile.inputStream().use(::load)
        getProperty("implementation-classpath").orEmpty()
    }
    val files = classpath
        .split(File.pathSeparatorChar)
        .mapNotNull { path -> path.takeIf(String::isNotBlank)?.let(::File) }
        .filter { file ->
            val name = file.name
            (name.startsWith("winrt-runtime-jvm") || name.startsWith("winrt-runtime-contracts-jvm") ||
                name.startsWith("winrt-metadata") ||
                name.startsWith("winrt-generator")) &&
                name.endsWith(".jar") &&
                file.isFile
        }
        .distinctBy { file -> file.toPath().toAbsolutePath().normalize() }
    return files.takeIf { found ->
        found.any { it.name.startsWith("winrt-runtime-jvm") } &&
            found.any { it.name.startsWith("winrt-runtime-contracts-jvm") } &&
            found.any { it.name.startsWith("winrt-metadata") } &&
            found.any { it.name.startsWith("winrt-generator") }
    }
}

private fun kotlinWinRTPluginUnderTestMetadataFile(): File? {
    KotlinWindowsToolkitPlugin::class.java.classLoader
        .getResourceAsStream("kotlin-winrt-test-metadata.properties")?.use { stream ->
            val metadataFile = Properties().apply { load(stream) }.getProperty("metadata-file")?.let(::File)
            if (metadataFile?.isFile == true) return metadataFile
        }
    val codeSource = kotlinWinRTCodeSourceFile(KotlinWindowsToolkitPlugin::class.java) ?: return null
    val sourcePath = codeSource.canonicalFile.toPath()
    var current = sourcePath.toFile()
    if (current.isFile) {
        current = current.parentFile ?: return null
    }
    while (current != current.parentFile) {
        // Maven caches can live below a build directory (notably TestKit's work directory).
        // Only this producer's classes/libs outputs may consume its test metadata; otherwise
        // a published Native consumer would receive the producer's JVM-only runtime JARs.
        val outputKind = current.toPath().relativize(sourcePath).firstOrNull()?.toString()
        if (outputKind in setOf("classes", "libs", "resources")) {
            val metadataFile = current.resolve("pluginUnderTestMetadata/plugin-under-test-metadata.properties")
            if (metadataFile.isFile) return metadataFile
        }
        if (current.name == "build") {
            break
        }
        current = current.parentFile ?: break
    }
    return null
}

private fun kotlinWinRTPluginMetadataArtifact(project: Project, moduleName: String): Any? {
    kotlinWinRTIncludedBuildArtifacts(project, moduleName).firstOrNull()?.let { artifact ->
        return project.files(artifact)
    }
    val metadataFile = kotlinWinRTPluginUnderTestMetadataFile() ?: return null
    val classpath = Properties().run {
        metadataFile.inputStream().use(::load)
        getProperty("implementation-classpath").orEmpty()
    }
    return classpath
        .split(File.pathSeparatorChar)
        .mapNotNull { path -> path.takeIf(String::isNotBlank)?.let(::File) }
        .firstOrNull { file ->
            val name = file.name
            (name == "$moduleName.jar" || name.startsWith("$moduleName-")) && name.endsWith(".jar") &&
                !name.endsWith("-sources.jar") && !name.endsWith("-javadoc.jar") &&
                ("-kotlin-" in moduleName || !name.startsWith("$moduleName-kotlin-")) && file.isFile
        }
        ?.let(project::files)
}

private fun kotlinWinRTIncludedBuildArtifacts(project: Project, vararg moduleNames: String): List<File> {
    // The plugin's own source-development build must keep project dependencies so edits to a
    // tool module rebuild and feed the plugin on the next invocation. Only consuming builds use
    // the already-produced artifacts from the included plugin build.
    if (project.rootProject.name != "kotlin-winrt" || !project.rootProject.buildFile.isFile) {
        return emptyList()
    }
    val codeSource = kotlinWinRTCodeSourceFile(KotlinWindowsToolkitPlugin::class.java)?.toPath() ?: return emptyList()
    var current = codeSource.toAbsolutePath().normalize()
    if (Files.isRegularFile(current)) {
        current = current.parent ?: return emptyList()
    }
    val includedRoot = generateSequence(current) { path -> path.parent }
        .firstOrNull { path ->
            path.fileName?.toString()?.equals("included-projects", ignoreCase = true) == true &&
                path.parent?.fileName?.toString()?.equals("build", ignoreCase = true) == true &&
                path.parent?.parent?.fileName?.toString()?.equals("windows-toolkit-gradle-plugin", ignoreCase = true) == true
        }
        ?: return emptyList()
    return moduleNames
        .flatMap { moduleName ->
            val baseModuleName = moduleName.substringBefore("-kotlin-")
            val baseModuleRoot = when (baseModuleName) {
                "winrt-runtime-contracts" -> includedRoot.resolve("winrt-runtime").resolve("contracts")
                "callsite-contract", "callsite-lowering" ->
                    includedRoot.resolve("winrt-compiler-plugin").resolve(baseModuleName)
                else -> includedRoot.resolve(baseModuleName)
            }
            val moduleRoot = if (baseModuleName != moduleName) {
                val variant = if (baseModuleName == "callsite-lowering") "lowering" else "compiler"
                baseModuleRoot.resolve("$variant-kotlin-${moduleName.substringAfter("-kotlin-").replace('.', '-')}")
            } else baseModuleRoot
            val prefix = when (moduleName) {
                "winrt-runtime-contracts" -> "winrt-runtime-contracts-jvm-"
                "winrt-runtime" -> "winrt-runtime-jvm-"
                "winrt-authoring" -> "winrt-authoring-jvm-"
                else -> "$moduleName-"
            }
            val libs = moduleRoot.resolve("libs")
            if (!Files.isDirectory(libs)) {
                emptyList()
            } else {
                Files.list(libs).use { entries ->
                    entries
                        .filter { path ->
                            Files.isRegularFile(path) &&
                                path.fileName.toString().startsWith(prefix) &&
                                !path.fileName.toString().endsWith("-sources.jar") &&
                                !path.fileName.toString().endsWith("-javadoc.jar") &&
                                path.fileName.toString().endsWith(".jar", ignoreCase = true)
                        }
                        .sorted()
                        .map(Path::toFile)
                        .toList()
                }
            }
        }
        .distinctBy { file -> file.toPath().toAbsolutePath().normalize() }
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

private fun kotlinWinRTCachedCompilerEmbeddable(project: Project, kotlinCompilerVersion: String): File? {
    val versionDirectory = project.gradle.gradleUserHomeDir
        .resolve("caches/modules-2/files-2.1/org.jetbrains.kotlin/kotlin-compiler-embeddable/$kotlinCompilerVersion")
    if (!versionDirectory.isDirectory) {
        return null
    }
    return versionDirectory.walkTopDown()
        .firstOrNull { file ->
            file.isFile && file.name == "kotlin-compiler-embeddable-$kotlinCompilerVersion.jar"
        }
}

private fun kotlinWinRTCodeSourceFile(type: Class<*>): File? {
    val location = type.protectionDomain?.codeSource?.location ?: return null
    return runCatching { File(location.toURI()) }.getOrNull()
}

/** Bundled tools belong to the Gradle plugin, never to an application's library classpath. */
private fun kotlinWinRTStandaloneArtifact(codeSource: File?): File? = codeSource?.takeUnless { file ->
    file.canonicalFile == kotlinWinRTCodeSourceFile(KotlinWindowsToolkitPlugin::class.java)?.canonicalFile
}

private fun kotlinWinRTCodeSourceFile(typeName: String): File? =
    sequenceOf(
        KotlinWindowsToolkitPlugin::class.java.classLoader,
        Thread.currentThread().contextClassLoader,
        ClassLoader.getSystemClassLoader(),
    )
        .filterNotNull()
        .distinct()
        .mapNotNull { loader ->
            runCatching { Class.forName(typeName, false, loader) }
                .getOrNull()
                ?.let(::kotlinWinRTCodeSourceFile)
        }
        .firstOrNull()

private fun kotlinWinRTPluginVersion(): String =
    KotlinWindowsToolkitPlugin::class.java.`package`.implementationVersion
        ?: "0.1.0-SNAPSHOT"

private fun explicitMetadataInputFiles(inputs: List<String>): List<File> =
    inputs.mapNotNull { input ->
        when (val source = runCatching { WinRTMetadataSource.parse(input) }.getOrNull()) {
            is WinRTMetadataSource.PathSource -> source.path.toFile()
            is WinRTMetadataSource.NuGetPackage -> source.packagePath.toFile()
            else -> null
        }
    }.filter { it.exists() }

private fun allNuGetPackageSpecs(extension: PackageReferencesConfiguration): List<String> =
    (extension.nugetPackages.map { pkg ->
        "${pkg.packageId}@${pkg.version.get()}"
    } + metadataNuGetPackageSpecs(extension)).distinct()

private fun projectionNuGetPackageSpecs(extension: PackageReferencesConfiguration): List<String> =
    (extension.nugetPackages
        .filter { pkg -> pkg.generateProjection }
        .map { pkg -> "${pkg.packageId}@${pkg.version.get()}" } + metadataNuGetPackageSpecs(extension)).distinct()

private fun metadataNuGetPackageSpecs(extension: PackageReferencesConfiguration): List<String> =
    extension.metadataInputs.get().map(WinRTMetadataSource::parse)
        .filterIsInstance<WinRTMetadataSource.NuGetPackageReference>()
        .map { source -> "${source.packageId}@${source.version}" }

private fun kotlinWinRTLocalGenerationRequired(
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

@Suppress("UNCHECKED_CAST")
private fun kotlinWinRTLocalGenerationRequired(project: Project): Provider<Boolean> =
    project.extensions.extraProperties.properties["kotlinWinRTLocalGenerationRequired"] as? Provider<Boolean>
        ?: project.provider { false }

private fun windowsSdkRegistryRootsProvider(project: Project): Provider<List<String>> =
    project.providers.of(WindowsSdkRegistryRootsValueSource::class.java) {}

internal fun memoizedBooleanProvider(
    project: Project,
    compute: () -> Boolean,
): Provider<Boolean> =
    project.objects.property(Boolean::class.javaObjectType).apply {
        set(project.provider(compute))
        finalizeValueOnRead()
    }

private fun addGeneratedProjectionSourcesToKotlinMain(
    project: Project,
    generatedSources: org.gradle.api.provider.Provider<org.gradle.api.file.Directory>,
) {
    val kotlinExtension = project.extensions.findByType(KotlinProjectExtension::class.java) ?: return
    kotlinExtension.sourceSets.named("main").configure { sourceSet ->
        sourceSet.kotlin.srcDir(conditionalGeneratedProjectionSourceDirectory(project, generatedSources))
    }
}

private fun addGeneratedSourcesToKotlinMain(
    project: Project,
    generatedSources: org.gradle.api.provider.Provider<org.gradle.api.file.Directory>,
) {
    val kotlinExtension = project.extensions.findByType(KotlinProjectExtension::class.java) ?: return
    kotlinExtension.sourceSets.named("main").configure { sourceSet ->
        sourceSet.kotlin.srcDir(generatedSources)
    }
}

private fun configureWinRTIdentityProjectDependencies(
    project: Project,
    identityDependencies: org.gradle.api.artifacts.Configuration,
    includeExternalModules: Boolean,
    selectedVariant: Provider<WinAppVariant>? = null,
    observeSelectedVariantImmediately: Boolean = false,
) {
    val registeredProjectPaths = linkedSetOf<String>()
    val registeredExternalModules = linkedSetOf<String>()
    val observedConfigurations = linkedSetOf<org.gradle.api.artifacts.Configuration>()
    var resolutionStarted = false
    identityDependencies.incoming.beforeResolve { resolutionStarted = true }
    fun canRegisterIdentityDependency(): Boolean =
        !resolutionStarted && identityDependencies.state == org.gradle.api.artifacts.Configuration.State.UNRESOLVED

    fun registerKnownWinRTProjectDependency(dependency: ProjectDependency) {
        if (dependencyProjectIsKotlinWinRTRuntimeOrAuthoring(project, dependency)) {
            return
        }
        if (!canRegisterIdentityDependency() || !registeredProjectPaths.add(dependency.path)) {
            return
        }
        identityDependencies.dependencies.add(dependency.copy())
    }

    fun registerDependency(
        dependency: ProjectDependency,
        allowUnverifiedKmpProducer: Boolean,
    ) {
        val dependencyProject = project.findProject(dependency.path)
        if (allowUnverifiedKmpProducer || dependencyProject?.hasKotlinWinRTIdentityMetadata() == true) {
            registerKnownWinRTProjectDependency(dependency)
        }
        dependencyProject?.plugins?.withType(KotlinWindowsToolkitPlugin::class.java)?.all(
            Action {
                registerKnownWinRTProjectDependency(dependency)
            },
        )
    }
    fun registerDependency(dependency: ExternalModuleDependency) {
        if (dependency.isKotlinWinRTRuntimeOrAuthoringModule()) {
            return
        }
        if (!canRegisterIdentityDependency()) {
            return
        }
        kotlinWinRTIdentityExternalModuleNames(dependency.name).forEachIndexed { index, moduleName ->
            val key = listOf(dependency.group, moduleName, dependency.version).joinToString(":")
            if (!registeredExternalModules.add(key)) {
                return@forEachIndexed
            }
            val identityDependency = if (index == 0) {
                dependency.copy()
            } else {
                val group = dependency.group
                val version = dependency.version
                project.dependencies.create("$group:$moduleName:$version")
            }
            identityDependencies.dependencies.add(identityDependency)
        }
    }
    fun observeConfiguration(configuration: org.gradle.api.artifacts.Configuration) {
        if (!observedConfigurations.add(configuration)) {
            return
        }
        if (selectedVariant == null && !configuration.name.isWinRTIdentityDependencySourceConfiguration()) {
            return
        }
        configuration.dependencies.all { dependency ->
            when (dependency) {
                is ProjectDependency -> registerDependency(
                    dependency = dependency,
                    allowUnverifiedKmpProducer = identityDependencies.isCanBeResolved && includeExternalModules && configuration.name
                        .isKotlinMultiplatformWinRTIdentitySourceConfiguration(),
                )
                is ExternalModuleDependency -> if (includeExternalModules) registerDependency(dependency)
            }
        }
    }
    if (selectedVariant == null) {
        project.configurations.configureEach(::observeConfiguration)
        identityDependencies.withDependencies { resolutionStarted = true }
    } else {
        val observeSelectedVariant = {
            val selected = selectedVariant.get()
            val compilation = project.extensions.findByType(KotlinMultiplatformExtension::class.java)
                ?.targets?.getByName(selected.targetName)?.compilations?.getByName(selected.compilationName)
            resourceDependencyConfigurationGraph(project, compilation).forEach(::observeConfiguration)
        }
        if (observeSelectedVariantImmediately) {
            observeSelectedVariant()
        }
        identityDependencies.withDependencies {
            observeSelectedVariant()
            resolutionStarted = true
        }
        project.gradle.projectsEvaluated { observeSelectedVariant() }
    }
    // KGP can add default dependencies while resolving a compilation's classpath. Optional
    // identity configurations may already be observed for task dependencies at that point,
    // even while Configuration.state still reports UNRESOLVED. End mirroring with the DSL.
    project.gradle.projectsEvaluated { resolutionStarted = true }
}

/**
 * Publishes one optional resource artifact for each supported KMP target source set. Gradle's
 * target attribute keeps Native payloads out of JVM applications. KMP does not publish the
 * generic fallback, which would otherwise conceal an unsupported target.
 */
private fun configureKmpAppxResourceArtifactVariants(
    project: Project,
) {
    val configuredSourceSets = linkedSetOf<String>()
    val resourceDependencyCollectors = mutableListOf<() -> Unit>()

    fun configureCompilation(compilation: KotlinCompilation<*>, resourceTarget: String) {
        if (compilation.name in KOTLIN_WINRT_INTERNAL_COMPILATIONS) return
        val sourceSetName = compilation.defaultSourceSet.name
        if (!configuredSourceSets.add(sourceSetName)) {
            return
        }
        val suffix = sourceSetName.replaceFirstChar(Char::uppercaseChar)
        val task = project.tasks.register(
            "packageAppxResources$suffix",
            GenerateAppxResourcesArtifactTask::class.java,
        ) { resourceTask ->
            resourceTask.group = "windows-package"
            resourceTask.description = "Packages AppX resources for the $sourceSetName target compilation."
            resourceTask.outputFile.set(
                project.layout.buildDirectory.file(
                    "libs/${project.name}-${sourceSetName}-appx-resources.zip",
                ),
            )
            resourceTask.resourceRoots.set(
                project.provider {
                    appxResourceRoots(project, listOf(sourceSetName)).map(Path::toString)
                },
            )
            resourceTask.resourceInputs.from(
                project.provider {
                    appxResourceFiles(appxResourceRoots(project, listOf(sourceSetName))).map(Path::toFile)
                },
            )
        }
        val targetDependencies = project.configurations.maybeCreate(
            "${KOTLIN_APPX_RESOURCES_CONFIGURATION}${suffix}Dependencies",
        ).apply {
            isCanBeConsumed = false
            isCanBeResolved = false
            attributes.attribute(
                Usage.USAGE_ATTRIBUTE,
                project.objects.named(Usage::class.java, KOTLIN_APPX_RESOURCES_USAGE),
            )
        }
        val collectDependencies = appxResourceDependencyCollector(project, targetDependencies, compilation)
        resourceDependencyCollectors.add(collectDependencies)
        // Configuration on demand raises projectsEvaluated only after a consumer has resolved
        // this variant. Collect right before that first observation.
        targetDependencies.withDependencies { collectDependencies() }
        val elements = project.configurations.maybeCreate(
            "${KOTLIN_APPX_RESOURCES_ELEMENTS_CONFIGURATION}$suffix",
        ).apply {
            isCanBeConsumed = true
            isCanBeResolved = false
            attributes.attribute(
                Usage.USAGE_ATTRIBUTE,
                project.objects.named(Usage::class.java, KOTLIN_APPX_RESOURCES_USAGE),
            )
            attributes.attribute(KOTLIN_APPX_RESOURCE_TARGET_ATTRIBUTE, resourceTarget)
            extendsFrom(targetDependencies)
            outgoing.artifact(task.flatMap { it.outputFile }) { artifact ->
                artifact.builtBy(task)
                artifact.type = "zip"
                // Every target's archive is attached to the one root publication, where Maven
                // tells files apart by classifier and extension only.
                artifact.classifier = "$sourceSetName-appx-resources"
            }
        }
        project.plugins.withId("maven-publish") {
            project.components.withType(AdhocComponentWithVariants::class.java).configureEach { component ->
                component.addVariantsFromConfiguration(elements) { details -> details.mapToOptional() }
            }
        }
    }

    // Register one lifecycle callback before Kotlin target callbacks start materializing source
    // sets. Each target-specific resource configuration then receives only its own reachable
    // source dependency graph.
    project.gradle.projectsEvaluated {
        resourceDependencyCollectors.forEach { collectDependencies -> collectDependencies() }
    }

    project.plugins.withId("org.jetbrains.kotlin.multiplatform") {
        val kotlin = project.extensions.getByType(KotlinMultiplatformExtension::class.java)
        kotlin.targets.withType(KotlinJvmTarget::class.java).configureEach { target ->
            target.compilations.configureEach { compilation ->
                if (!compilation.name.endsWith("Test", ignoreCase = true)) {
                    configureCompilation(
                        compilation,
                        appxResourceTargetIdentity(WinAppVariantKind.Jvm, compilation.name),
                    )
                }
            }
        }
        kotlin.targets.withType(KotlinNativeTarget::class.java).configureEach { target ->
            if (!target.isMingwX64Target()) return@configureEach
            target.compilations.configureEach { compilation ->
                if (!compilation.name.endsWith("Test", ignoreCase = true)) {
                    configureCompilation(
                        compilation,
                        appxResourceTargetIdentity(WinAppVariantKind.MingwX64, compilation.name),
                    )
                }
            }
        }
    }
}

/**
 * Mirrors the normal source dependency graph into the AppX resource artifact configuration.
 *
 * Resource artifacts are an optional Gradle variant. Keeping the declarations in a separate
 * consumer configuration means ordinary JVM/Native compilation does not accidentally put zip
 * payloads on its runtime classpath. Non-WinRT dependencies remain optional because they do not
 * publish this capability; the target attribute above still prevents a matching WinRT artifact
 * from leaking across targets.
 */
private fun configureAppxResourceDependencies(
    project: Project,
    appxResourceDependencies: org.gradle.api.artifacts.Configuration,
    selectedVariant: Provider<WinAppVariant>?,
    applicationEnabled: Provider<Boolean>? = null,
) {
    val registeredProjectPaths = linkedSetOf<String>()
    val registeredExternalModules = linkedSetOf<String>()

    fun canRegister(): Boolean =
        appxResourceDependencies.state == org.gradle.api.artifacts.Configuration.State.UNRESOLVED

    fun registerProjectDependency(dependency: ProjectDependency) {
        if (!canRegister() || registeredProjectPaths.contains(dependency.path)) return
        if (project.dependsOnWindowsToolkitProject(dependency)) {
            registeredProjectPaths.add(dependency.path)
            appxResourceDependencies.dependencies.add(dependency.copy())
        }
    }

    fun registerExternalDependency(dependency: ExternalModuleDependency) {
        if (!canRegister()) return
        val key = listOf(dependency.group, dependency.name, dependency.version).joinToString(":")
        if (registeredExternalModules.add(key)) {
            appxResourceDependencies.dependencies.add(dependency.copy())
        }
    }

    fun observe(configuration: org.gradle.api.artifacts.Configuration) {
        configuration.dependencies.forEach { dependency ->
            when (dependency) {
                is ProjectDependency -> registerProjectDependency(dependency)
                is ExternalModuleDependency -> registerExternalDependency(dependency)
            }
        }
    }

    // Snapshot only the selected compilation's dependency graph after every project has been
    // evaluated. Listening to dependency additions during resolution can run after this optional
    // configuration has been observed by Kotlin/Native, which makes Gradle reject late mutation.
    val snapshot = snapshot@{
        // The library model is configured for every project, including applications. In an
        // application the selected-variant observer below owns this configuration; the generic
        // observer must stay dormant to avoid adding the same dependency graph twice. KMP
        // libraries likewise use target-specific observers registered by
        // configureKmpAppxResourceArtifactVariants.
        if (selectedVariant == null && (
                project.extensions.findByType(KotlinMultiplatformExtension::class.java) != null ||
                    applicationEnabled?.orNull == true
                )
        ) {
            return@snapshot
        }
        val variant = selectedVariant?.get()
        val configurations = resourceDependencyConfigurationGraph(
            project,
            variant?.let { selected ->
                project.extensions.findByType(KotlinMultiplatformExtension::class.java)
                    ?.targets?.getByName(selected.targetName)
                    ?.compilations?.getByName(selected.compilationName)
            },
        )
        configurations.forEach(::observe)
    }
    project.gradle.projectsEvaluated { snapshot() }
    // Configuration on demand raises projectsEvaluated only after the task graph has resolved
    // this configuration. Take the same snapshot right before that first resolution.
    appxResourceDependencies.withDependencies { snapshot() }
}

/**
 * Configuration on demand leaves a producer unconfigured, and its plugins unknown, until a
 * dependency on it is resolved. Nothing of this project is resolved while it is configured
 * (see [isBeingConfigured]), so a classpath that is collected right before its own resolution
 * can be the first to ask.
 */
private fun Project.dependsOnWindowsToolkitProject(dependency: ProjectDependency): Boolean {
    val dependencyProject = findProject(dependency.path) ?: return false
    if (gradle.startParameter.isConfigureOnDemand && !dependencyProject.state.executed) {
        evaluationDependsOn(dependency.path)
    }
    return dependencyProject.plugins.hasPlugin(KotlinWindowsToolkitPlugin::class.java)
}

/** The collector runs once, from whichever of its triggers observes the evaluated project first. */
private fun appxResourceDependencyCollector(
    project: Project,
    appxResourceDependencies: org.gradle.api.artifacts.Configuration,
    compilation: KotlinCompilation<*>,
): () -> Unit {
    val registeredProjectPaths = linkedSetOf<String>()
    val registeredExternalModules = linkedSetOf<String>()

    fun register(dependency: org.gradle.api.artifacts.Dependency) {
        when (dependency) {
            is ProjectDependency -> {
                if (!registeredProjectPaths.add(dependency.path)) return
                if (project.dependsOnWindowsToolkitProject(dependency)) {
                    appxResourceDependencies.dependencies.add(dependency.copy())
                }
            }
            is ExternalModuleDependency -> {
                val key = listOf(dependency.group, dependency.name, dependency.version).joinToString(":")
                if (registeredExternalModules.add(key)) {
                    appxResourceDependencies.dependencies.add(dependency.copy())
                }
            }
        }
    }

    var collected = false
    return collector@{
        if (collected || !project.state.executed) return@collector
        collected = true
        resourceDependencyConfigurationGraph(project, compilation)
            .forEach { configuration -> configuration.dependencies.forEach(::register) }
    }
}

@OptIn(org.jetbrains.kotlin.gradle.ExperimentalKotlinGradlePluginApi::class)
private fun resourceDependencyConfigurationGraph(
    project: Project,
    compilation: KotlinCompilation<*>?,
): Set<org.gradle.api.artifacts.Configuration> {
    val rootNames = if (compilation == null) {
        listOf("api", "implementation", "runtimeOnly")
    } else {
        (compilation.allAssociatedCompilations + compilation).flatMap { current ->
            val owners = current.allKotlinSourceSets + current
            owners.flatMap { owner ->
                listOf(owner.apiConfigurationName, owner.implementationConfigurationName, owner.runtimeOnlyConfigurationName)
            }
        }
    }
    val roots = rootNames.distinct().mapNotNull(project.configurations::findByName)
    val visited = linkedSetOf<org.gradle.api.artifacts.Configuration>()
    val pending = ArrayDeque(roots)
    while (pending.isNotEmpty()) {
        val configuration = pending.removeFirst()
        if (!visited.add(configuration)) continue
        pending.addAll(configuration.extendsFrom)
    }
    return visited
}

/**
 * Tracks external components that really publish the optional AppX resource capability.
 *
 * The consumer configuration also mirrors ordinary source dependencies so that a WinRT library
 * can be added without a second dependency declaration. Gradle cannot select the custom resource
 * usage for an ordinary Java/Kotlin module, so those modules are intentionally absent from the
 * artifact view. This registry lets the lenient view distinguish that expected absence from a
 * broken resource variant or a missing resource artifact in a module that advertised one.
 */
private class AppxResourceVariantRegistry {
    private val resourceModules = ConcurrentHashMap.newKeySet<String>()
    private val resourceProjects = ConcurrentHashMap.newKeySet<String>()

    fun observeModule(group: String, module: String) {
        resourceModules += moduleKey(group, module)
    }

    fun observe(component: ResolvedComponentResult) {
        val publishesResourceVariant = component.variants.any { variant ->
            val usage = variant.attributes.getAttribute(Usage.USAGE_ATTRIBUTE)?.name
            usage == KOTLIN_APPX_RESOURCES_USAGE || usage == KOTLIN_APPX_PUBLISHED_USAGE
        }
        if (!publishesResourceVariant) return
        when (val id = component.id) {
            is ModuleComponentIdentifier -> resourceModules += moduleKey(id.group, id.module)
            is ProjectComponentIdentifier -> resourceProjects += projectKey(id.build.buildPath, id.projectPath)
        }
    }

    fun observeProject(project: Project) {
        if (project.configurations.any { configuration ->
                configuration.isCanBeConsumed && configuration.attributes
                    .getAttribute(Usage.USAGE_ATTRIBUTE)
                    ?.name
                    ?.let(::isAppxResourceUsage) == true
            }
        ) {
            resourceProjects += projectKey(":", project.path)
        }
    }

    fun containsModule(group: String?, module: String?): Boolean =
        group != null && module != null && moduleKey(group, module) in resourceModules

    fun containsProject(buildPath: String?, projectPath: String?): Boolean =
        projectPath != null && (
            projectKey(buildPath ?: ":", projectPath) in resourceProjects ||
                resourceProjects.any { key -> key.endsWith(":$projectPath") }
            )

    fun containsComponent(id: org.gradle.api.artifacts.component.ComponentIdentifier): Boolean = when (id) {
        is ModuleComponentIdentifier -> containsModule(id.group, id.module)
        is ProjectComponentIdentifier -> containsProject(id.build.buildPath, id.projectPath)
        else -> false
    }
}

// Maven publication currently emits the optional AppX usage under this normalized name. Keep it
// as a read-side alias so published resources remain distinguishable from ordinary JVM modules.
private const val KOTLIN_APPX_PUBLISHED_USAGE: String = "kotlin-appx"

private fun discoverAppxResourceVariants(
    project: Project,
    sourceConfiguration: org.gradle.api.artifacts.Configuration,
    registry: AppxResourceVariantRegistry,
) {
    project.rootProject.allprojects.forEach(registry::observeProject)
    val discoveryConfiguration = project.configurations.detachedConfiguration(
        *sourceConfiguration.dependencies.toTypedArray(),
    )
    discoveryConfiguration.attributes.attribute(
        Usage.USAGE_ATTRIBUTE,
        project.objects.named(Usage::class.java, KOTLIN_APPX_RESOURCES_USAGE),
    )
    val components = discoveryConfiguration.incoming.resolutionResult.allComponents
    components.forEach { component ->
        registry.observe(component)
        (component.id as? ProjectComponentIdentifier)
            ?.let { identifier -> project.findProject(identifier.projectPath) }
            ?.let(registry::observeProject)
    }
}

private fun validateAppxResourceVariantResolution(
    configuration: org.gradle.api.artifacts.Configuration,
    failures: Collection<Throwable>,
    resolvedArtifacts: Collection<ResolvedArtifactResult>,
    requestedTarget: String,
    resourceVariantRegistry: AppxResourceVariantRegistry,
) {
    val unresolvedResourceDependencies = configuration.incoming.resolutionResult.allDependencies
        .asSequence()
        .filterIsInstance<UnresolvedDependencyResult>()
        .mapNotNull { dependency ->
            val selector = dependency.requested
            val coordinate = when (selector) {
                is ModuleComponentSelector -> {
                    if (!resourceVariantRegistry.containsModule(selector.group, selector.module)) return@mapNotNull null
                    listOf(selector.group, selector.module, selector.version).joinToString(":")
                }
                is ProjectComponentSelector -> {
                    if (!resourceVariantRegistry.containsProject(selector.buildPath, selector.projectPath)) return@mapNotNull null
                    "project(build=${selector.buildPath}, path=${selector.projectPath})"
                }
                else -> return@mapNotNull null
            }
            coordinate to dependency.failure
        }
        .toList()

    val resourceModuleKeys = unresolvedResourceDependencies
        .flatMapTo(linkedSetOf()) { (coordinate, _) ->
            if (coordinate.startsWith("project(")) {
                listOf(
                    coordinate,
                    coordinate.substringAfter("path=").removeSuffix(")"),
                )
            } else {
                listOf(coordinate.substringBeforeLast(":"))
            }
        }
    val artifactFailures = failures.filter { failure ->
        val message = failure.message.orEmpty()
        resourceModuleKeys.any { key -> message.contains(key) }
    }
    val resolvedResourceOwners = configuration.incoming.resolutionResult.allDependencies
        .asSequence()
        .filterIsInstance<ResolvedDependencyResult>()
        .map { dependency -> dependency.selected.id }
        .filter(resourceVariantRegistry::containsComponent)
        .toSet()
    val selectedVariantErrors = resolvedResourceOwners.flatMap { owner ->
        val ownerArtifacts = resolvedArtifacts.filter { artifact -> artifact.variant.owner == owner }
        if (ownerArtifacts.isEmpty()) {
            listOf("$owner did not produce a resolved AppX resource artifact for target '$requestedTarget'.")
        } else {
            ownerArtifacts.flatMap { artifact ->
                val usage = artifact.variant.attributes.getAttribute(Usage.USAGE_ATTRIBUTE)?.name
                val target = artifact.variant.attributes.getAttribute(KOTLIN_APPX_RESOURCE_TARGET_ATTRIBUTE)
                when {
                    !isAppxResourceUsage(usage) -> listOf(
                        "$owner resolved ${artifact.variant.displayName} instead of an AppX resource variant.",
                    )
                    target != null && target != requestedTarget -> listOf(
                        "$owner resolved AppX resource target '$target', requested '$requestedTarget'.",
                    )
                    else -> emptyList()
                }
            }
        }
    }
    if (unresolvedResourceDependencies.isEmpty() && artifactFailures.isEmpty() && selectedVariantErrors.isEmpty()) return

    val details = (unresolvedResourceDependencies.map { (coordinate, failure) ->
        "$coordinate: ${failure.message ?: failure::class.java.simpleName}"
    } + artifactFailures.map { failure -> failure.message ?: failure::class.java.simpleName } + selectedVariantErrors)
        .distinct()
    throw org.gradle.api.GradleException(
        "Failed to resolve Kotlin/WinRT AppX resource variants for ${configuration.name} (target '$requestedTarget'):\n" +
            details.joinToString(separator = "\n") { "- $it" },
    )
}

private fun moduleKey(group: String, module: String): String = "$group:$module"

private fun projectKey(buildPath: String, projectPath: String): String = "$buildPath:$projectPath"

private fun isAppxResourceUsage(usage: String?): Boolean =
    usage == KOTLIN_APPX_RESOURCES_USAGE || usage == KOTLIN_APPX_PUBLISHED_USAGE

private fun String.isWinRTIdentityDependencySourceConfiguration(): Boolean =
    this == "api" ||
        this == "implementation" ||
        isKotlinMultiplatformWinRTIdentitySourceConfiguration()

private fun String.isKotlinMultiplatformWinRTIdentitySourceConfiguration(): Boolean =
    "Main" in this && (
        endsWith("Api") ||
            endsWith("Implementation") ||
            endsWith("ApiMetadata") ||
            endsWith("ImplementationMetadata")
        )

internal fun kotlinWinRTIdentityExternalModuleNames(moduleName: String): List<String> {
    val rootModuleName = kotlinTargetModuleSuffixes.firstNotNullOfOrNull { suffix ->
        moduleName.removeSuffix("-$suffix").takeIf { candidate ->
            candidate != moduleName && candidate.isNotBlank()
        }
    }
    return if (rootModuleName == null) listOf(moduleName) else listOf(moduleName, rootModuleName)
}

private val kotlinTargetModuleSuffixes = listOf(
    "androidnativearm32",
    "androidnativearm64",
    "androidnativex64",
    "androidnativex86",
    "iossimulatorarm64",
    "watchossimulatorarm64",
    "tvossimulatorarm64",
    "linuxarm64",
    "linuxx64",
    "macosarm64",
    "macosx64",
    "mingwx64",
    "wasmwasi",
    "wasmjs",
    "iosarm64",
    "iosx64",
    "tvosarm64",
    "tvosx64",
    "watchosarm32",
    "watchosarm64",
    "watchosx64",
    "mingw",
    "jvm",
    "js",
)

private fun kotlinWinRTIdentityFiles(
    project: Project,
    identityDependencies: org.gradle.api.artifacts.Configuration,
): org.gradle.api.file.FileCollection =
    identityDependencies.incoming.artifactView { view ->
        view.isLenient = true
        view.attributes.attribute(
            Usage.USAGE_ATTRIBUTE,
            project.objects.named(Usage::class.java, KOTLIN_WINRT_IDENTITY_USAGE),
        )
    }.files

/**
 * Requested coordinates of the direct module dependencies whose selected component publishes the
 * WinRT identity contract. Requested coordinates identify the declaration even when substitution,
 * for example an included build, selects a component with another identifier.
 */
private fun kotlinWinRTIdentityModuleCoordinates(
    project: Project,
    identityDependencies: org.gradle.api.artifacts.Configuration,
): Set<String> {
    val identityComponents = identityDependencies.incoming.artifactView { view ->
        view.isLenient = true
        view.attributes.attribute(
            Usage.USAGE_ATTRIBUTE,
            project.objects.named(Usage::class.java, KOTLIN_WINRT_IDENTITY_USAGE),
        )
    }.artifacts.artifacts.mapTo(linkedSetOf()) { artifact -> artifact.id.componentIdentifier }
    if (identityComponents.isEmpty()) return emptySet()
    return identityDependencies.incoming.resolutionResult.root.dependencies
        .filterIsInstance<ResolvedDependencyResult>()
        .filter { dependency -> dependency.selected.id in identityComponents }
        .mapNotNullTo(linkedSetOf()) { dependency ->
            (dependency.requested as? ModuleComponentSelector)
                ?.let { selector -> "${selector.group}:${selector.module}" }
        }
}

private fun configureKotlinWinRTMultiplatformWinuiSourceSet(project: Project) {
    val kotlinExtension = project.extensions.findByType(KotlinMultiplatformExtension::class.java) ?: return
    val winuiMain = kotlinExtension.sourceSets.maybeCreate("winuiMain")
    val commonMain = kotlinExtension.sourceSets.maybeCreate("commonMain")
    winuiMain.dependsOnIfAbsent(commonMain)
    val winuiTest = kotlinExtension.sourceSets.maybeCreate("winuiTest")
    val commonTest = kotlinExtension.sourceSets.maybeCreate("commonTest")
    winuiTest.dependsOnIfAbsent(commonTest)
    kotlinExtension.targets.withType(KotlinJvmTarget::class.java).configureEach { target ->
        target.compilations.named("main").configure { compilation ->
            compilation.defaultSourceSet.dependsOnIfAbsent(winuiMain)
        }
        target.compilations.matching { compilation -> compilation.name == "test" }.configureEach { compilation ->
            compilation.defaultSourceSet.dependsOnIfAbsent(winuiTest)
        }
    }
    kotlinExtension.targets.withType(KotlinNativeTarget::class.java).configureEach { target ->
        if (!target.isMingwX64Target()) {
            return@configureEach
        }
        target.compilations.named("main").configure { compilation ->
            compilation.defaultSourceSet.dependsOnIfAbsent(winuiMain)
        }
        target.compilations.matching { compilation -> compilation.name == "test" }.configureEach { compilation ->
            compilation.defaultSourceSet.dependsOnIfAbsent(winuiTest)
        }
    }
}

private fun KotlinSourceSet.dependsOnIfAbsent(sourceSet: KotlinSourceSet) {
    if (!dependsOn.contains(sourceSet)) {
        dependsOn(sourceSet)
    }
}

private fun addGeneratedProjectionSourcesToKotlinMultiplatformWinuiMain(
    project: Project,
    generatedSources: org.gradle.api.provider.Provider<org.gradle.api.file.Directory>,
) {
    val kotlinExtension = project.extensions.findByType(KotlinMultiplatformExtension::class.java) ?: return
    kotlinExtension.sourceSets.matching { sourceSet -> sourceSet.name == "winuiMain" }.configureEach { sourceSet ->
        sourceSet.kotlin.srcDir(conditionalGeneratedProjectionSourceDirectory(project, generatedSources))
    }
}

private fun conditionalGeneratedProjectionSourceDirectory(
    project: Project,
    generatedSources: org.gradle.api.provider.Provider<org.gradle.api.file.Directory>,
): org.gradle.api.provider.Provider<File> =
    project.provider {
        if (kotlinWinRTLocalGenerationRequired(project).get()) {
            generatedSources.get().asFile
        } else {
            project.layout.buildDirectory.dir("generated/kotlin-winrt-disabled").get().asFile
        }
    }

private fun addGeneratedSourcesToKotlinMultiplatformWinuiMain(
    project: Project,
    generatedSources: org.gradle.api.provider.Provider<org.gradle.api.file.Directory>,
) {
    val kotlinExtension = project.extensions.findByType(KotlinMultiplatformExtension::class.java) ?: return
    kotlinExtension.sourceSets.matching { sourceSet -> sourceSet.name == "winuiMain" }.configureEach { sourceSet ->
        sourceSet.kotlin.srcDir(generatedSources)
    }
}

private fun addGeneratedSourcesToKotlinMultiplatformWinuiMain(
    project: Project,
    generatedSourcesTask: TaskProvider<out Task>,
) {
    val kotlinExtension = project.extensions.findByType(KotlinMultiplatformExtension::class.java) ?: return
    kotlinExtension.sourceSets.matching { sourceSet -> sourceSet.name == "winuiMain" }.configureEach { sourceSet ->
        sourceSet.kotlin.srcDir(generatedSourcesTask)
    }
}

private fun addGeneratedSourcesToSelectedKotlinMultiplatformMingwCompilation(
    project: Project,
    generatedSourcesTask: TaskProvider<out Task>,
    selectedVariant: Provider<WinAppVariant>,
) {
    val kotlinExtension = project.extensions.findByType(KotlinMultiplatformExtension::class.java) ?: return
    project.afterEvaluate {
        val variant = selectedVariant.get()
        if (variant.kind != WinAppVariantKind.MingwX64) return@afterEvaluate
        val target = kotlinExtension.targets
            .withType(KotlinNativeTarget::class.java)
            .singleOrNull { it.name.equals(variant.targetName, ignoreCase = true) }
            ?: throw org.gradle.api.GradleException(
                "Selected mingwX64 target '${variant.targetName}' is no longer available.",
            )
        val executable = target.binaries
            .withType(Executable::class.java)
            .singleOrNull { it.name.equals(variant.executableName, ignoreCase = true) }
            ?: throw org.gradle.api.GradleException(
                "Selected mingwX64 executable '${variant.executableName}' is no longer available on target '${target.name}'.",
            )
        val compilation = executable.compilation
        compilation.defaultSourceSet.kotlin.srcDir(generatedSourcesTask)
    }
}

internal fun KotlinNativeTarget.isMingwX64Target(): Boolean =
    konanTarget.name.equals("mingw_x64", ignoreCase = true)

private fun KotlinNativeCompile.isMingwX64CompileTask(): Boolean =
    target.equals("mingw_x64", ignoreCase = true) ||
        target.equals("mingwX64", ignoreCase = true) ||
        name.contains("mingw", ignoreCase = true)

private fun kotlinWinRTAuthoringTargetArtifactName(project: Project): Provider<String> =
    kotlinWinRTAuthoringTargetArtifactName(project, compileTaskName = null)

private fun kotlinWinRTAuthoringTargetArtifactName(
    project: Project,
    compileTaskName: String?,
): Provider<String> =
    project.provider {
        kotlinWinRTJvmTargetJarArchiveFileName(project, compileTaskName)
            ?: kotlinWinRTJavaJarArchiveFileName(project)
            ?: "${project.name}.jar"
    }

private fun kotlinWinRTJvmTargetJarArchiveFileName(
    project: Project,
    compileTaskName: String?,
): String? =
    kotlinWinRTJvmTargetJarTaskNames(project, compileTaskName)
        .asSequence()
        .mapNotNull { taskName -> project.tasks.findByName(taskName) as? Jar }
        .firstOrNull()
        ?.archiveFileName
        ?.get()

private fun kotlinWinRTJavaJarArchiveFileName(project: Project): String? =
    (project.tasks.findByName("jar") as? Jar)?.archiveFileName?.get()

private fun kotlinWinRTJvmTargetJarTask(
    project: Project,
    compileTaskName: String,
): TaskProvider<Jar>? =
    kotlinWinRTJvmTargetJarTaskNames(project, compileTaskName)
        .firstNotNullOfOrNull { taskName ->
            runCatching { project.tasks.named(taskName, Jar::class.java) }.getOrNull()
        }

private fun kotlinWinRTJvmTargetJarArchiveFilePathCollection(
    project: Project,
    compileTaskName: String,
): org.gradle.api.file.FileCollection =
    project.files(
        project.provider {
            kotlinWinRTJvmTargetJarTaskNames(project, compileTaskName)
                .asSequence()
                .mapNotNull { taskName -> project.tasks.findByName(taskName) as? Jar }
                .map { task -> task.archiveFile.get().asFile }
                .firstOrNull()
                ?.let(::listOf)
                .orEmpty()
        },
    )

private fun kotlinWinRTJvmTargetJarTaskNames(
    project: Project,
    compileTaskName: String?,
): List<String> {
    val compileTargetName = compileTaskName
        ?.takeIf { taskName -> taskName.startsWith("compileKotlin") && taskName != "compileKotlin" }
        ?.removePrefix("compileKotlin")
        ?.replaceFirstChar(Char::lowercaseChar)
    if (!compileTargetName.isNullOrBlank()) {
        return listOf("${compileTargetName}Jar")
    }
    val kotlinExtension = project.extensions.findByType(KotlinMultiplatformExtension::class.java) ?: return emptyList()
    val jvmTargets = kotlinExtension.targets.withType(KotlinJvmTarget::class.java).map { target -> target.name }
    return if (jvmTargets.size == 1) {
        listOf("${jvmTargets.single()}Jar")
    } else {
        emptyList()
    }
}

private fun kotlinWinRTNativeAuthoringTargetArtifactName(project: Project): Provider<String> =
    project.provider { "${kotlinNativeSharedLibraryFileStem(project.name)}.dll" }

private fun kotlinNativeSharedLibraryFileStem(name: String): String =
    name
        .map { char -> if (char.isLetterOrDigit() || char == '_') char else '_' }
        .joinToString("")
        .trim('_')
        .ifBlank { "winrt_component" }

private fun configureKotlinWinRTCompilerPluginOptions(
    project: Project,
    metadataIndex: org.gradle.api.provider.Provider<org.gradle.api.file.RegularFile>,
    authoringAssemblyName: org.gradle.api.provider.Provider<String>,
    authoringTargetArtifactName: org.gradle.api.provider.Provider<String>,
    nativeAuthoringTargetArtifactName: org.gradle.api.provider.Provider<String> = authoringTargetArtifactName,
    compilerSupportManifest: org.gradle.api.provider.Provider<org.gradle.api.file.RegularFile>,
    jvmToolchainVersion: Provider<Int>? = null,
) {
    val staticProjectionSupportOwnerArtifactName = if (
        project.extensions.findByType(KotlinMultiplatformExtension::class.java) != null
    ) {
        nativeAuthoringTargetArtifactName
    } else {
        authoringTargetArtifactName
    }
    project.tasks.withType(KotlinNativeCompile::class.java).configureEach(Action<KotlinNativeCompile> { task ->
        if (isXamlSemanticTask(task.name)) return@Action
        val referenceCompilation = task.name.startsWith("compileWinRTProjectionReferenceKotlin") ||
            compileUsesSdkOverlaySources(project, task.name)
        val nativeBusiness = !referenceCompilation && !taskNameOwnsStaticProjectionSupport(task.name)
        val freeCompilerArgs = task.compilerOptions.freeCompilerArgs
        addWinRTCompilerPluginOptions(
            project = project,
            freeCompilerArgs = freeCompilerArgs,
            taskName = task.name,
            metadataIndex = if (referenceCompilation) project.layout.buildDirectory.file(
                "generated/kotlin-winrt/reference/src/kotlin-winrt-authoring/metadata-index.tsv",
            ) else if (nativeBusiness) project.layout.buildDirectory.file(
                "$NATIVE_BUSINESS_PROJECTION_ROOT/src/kotlin-winrt-authoring/metadata-index.tsv",
            ) else metadataIndex,
            outputs = compilerAuthoringOutputs(
                outputDirectory = nativeAuthoringOutputDirectory(project, task.name),
                projectName = project.name,
            ),
            authoringAssemblyName = authoringAssemblyName,
            authoringTargetArtifactName = nativeAuthoringTargetArtifactName,
            projectionSupportOwnerArtifactName = staticProjectionSupportOwnerArtifactName,
            compilerSupportManifest = if (referenceCompilation) project.layout.buildDirectory.file(
                "generated/kotlin-winrt/reference/compiler-support/compiler-support.tsv",
            ) else if (nativeBusiness) project.layout.buildDirectory.file(
                "$NATIVE_BUSINESS_PROJECTION_ROOT/compiler-support/compiler-support.tsv",
            ) else compilerSupportManifest,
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
        task.outputs.file(outputs.authoredCandidates)
        task.outputs.file(outputs.authoredMetadata)
        task.outputs.file(outputs.authoredWinmd)
        task.outputs.file(outputs.authoredHostManifest)
        addWinRTCompilerPluginOptions(
            project = project,
            freeCompilerArgs = freeCompilerArgs,
            taskName = task.name,
            metadataIndex = if (compileUsesSdkOverlaySources(project, task.name)) project.layout.buildDirectory.file(
                "generated/kotlin-winrt/reference/src/kotlin-winrt-authoring/metadata-index.tsv",
            ) else metadataIndex,
            outputs = outputs,
            authoringAssemblyName = authoringAssemblyName,
            authoringTargetArtifactName = if (taskNameOwnsStaticProjectionSupport(task.name)) {
                staticProjectionSupportOwnerArtifactName
            } else {
                kotlinWinRTAuthoringTargetArtifactName(project, task.name)
            },
            projectionSupportOwnerArtifactName = staticProjectionSupportOwnerArtifactName,
            compilerSupportManifest = if (compileUsesSdkOverlaySources(project, task.name)) project.layout.buildDirectory.file(
                "generated/kotlin-winrt/reference/compiler-support/compiler-support.tsv",
            ) else compilerSupportManifest,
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

private fun addWinRTCompilerPluginOptions(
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
    val options = project.provider {
            val authoringOptions = listOf(
                "xamlFramework=${project.extensions.getByType(WindowsExtension::class.java).xaml.framework.get().name.lowercase()}",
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
            authoringOptions + projectionSupportOptions
    }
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

private fun kotlinWinRTAuthoringSourceDirs(project: Project): List<File> {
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

/**
 * Removes source roots owned by Kotlin/WinRT tasks from the scanner input. The compatibility
 * sourceRoots override is evaluated after the normal source-set collection, so this check must be
 * applied to both paths. Ownership is identified by the generated output family under this
 * project, rather than by a single output directory prefix; this covers per-variant entry roots
 * such as debug and release while retaining user generated source directories elsewhere.
 */
private fun filterPluginOwnedAuthoringSourceRoots(
    project: Project,
    sourceRoots: Iterable<File>,
    knownGeneratedRoots: Iterable<Path>,
): List<File> {
    return sourceRoots
        .map { sourceRoot -> sourceRoot.toPath().toAbsolutePath().normalize() to sourceRoot }
        .filterNot { (path, _) ->
            val isKnownGeneratedRoot = knownGeneratedRoots.any { generatedRoot ->
                path == generatedRoot || path.startsWith(generatedRoot)
            }
            isKnownGeneratedRoot || isKotlinWindowsToolkitPluginOwnedAuthoringSourceRoot(path)
        }
        .distinctBy { (path, _) -> path }
        .map { (_, sourceRoot) -> sourceRoot }
}

/** CsWinRT includes only the current projection's compile inputs; stale outputs have no ownership. */
internal fun winRTJvmProjectionOutputFiles(
    directory: Provider<Directory>,
    localGenerationRequired: Provider<Boolean>,
): Provider<List<File>> = directory.map { output ->
    if (localGenerationRequired.get()) listOf(output.asFile) else emptyList()
}

private fun localAuthoredHostManifestFiles(project: Project, manifestFile: Provider<RegularFile>) =
    project.files(manifestFile)
        .filter(::authoredHostManifestDeclaresActivatableClasses)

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

private fun taskNameOwnsStaticProjectionSupport(taskName: String): Boolean =
    taskName.startsWith("compileKotlinWinRTProjection", ignoreCase = true) ||
        taskName.startsWith("compileWinRTProjectionReferenceKotlin", ignoreCase = true) ||
        taskName.startsWith("compileWinRTProjectionKotlin", ignoreCase = true)

private fun KotlinJvmCompile.isKotlinJvmTestCompileTask(): Boolean =
    name.startsWith("compileTestKotlin", ignoreCase = true) ||
        name.startsWith("compileKotlin", ignoreCase = true) &&
        name.endsWith("Test", ignoreCase = true)

private fun KotlinJvmCompile.kotlinWinRTProjectionTaskName(): String {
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

private fun Test.kotlinWinRTProjectionTaskName(): String {
    val normalizedName = name.takeIf { it.isNotBlank() } ?: return "compileKotlinWinRTProjection"
    val suffix = normalizedName
        .removeSuffix("Test")
        .takeUnless { it.equals("test", ignoreCase = true) }
        ?.replaceFirstChar(Char::uppercaseChar)
        .orEmpty()
    return "compileKotlinWinRTProjection$suffix"
}

internal fun generatedWinRTProjectionSourceFiles(project: Project, directory: Directory): org.gradle.api.file.FileTree =
    // Generation can change shard names and ownership after Gradle configures
    // the compiler. Keep a live tree instead of freezing the previous output's
    // file set into the task inputs/configuration cache.
    project.fileTree(directory) { spec ->
        spec.include { element -> element.isDirectory || isGeneratedWinRTProjectionSource(element.file) }
    }

private fun configureWinAppRestoreInputFiles(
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

private fun Project.hasKotlinWinRTIdentityMetadata(): Boolean =
    configurations.findByName(KOTLIN_WINRT_IDENTITY_ELEMENTS_CONFIGURATION)?.isCanBeConsumed == true

private fun dependencyProjectIsKotlinWinRTRuntimeOrAuthoring(
    project: Project,
    dependency: ProjectDependency,
): Boolean {
    val dependencyProject = project.findProject(dependency.path) ?: return false
    return dependencyProject == project.rootProject.findProject(":winrt-runtime") ||
        dependencyProject == project.rootProject.findProject(":winrt-authoring")
}

private fun ExternalModuleDependency.isKotlinWinRTRuntimeOrAuthoringModule(): Boolean =
    group == "io.github.compose-fluent" && name in setOf("winrt-runtime", "winrt-authoring")

private fun registerSharedJvmRuntimeImageProducer(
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

private fun registerSharedAuthoringHostProducer(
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
