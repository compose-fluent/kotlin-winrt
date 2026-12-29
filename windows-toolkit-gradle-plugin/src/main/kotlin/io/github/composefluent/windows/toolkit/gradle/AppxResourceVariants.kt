@file:OptIn(io.github.composefluent.winrt.runtime.InternalWinRTApi::class)

package io.github.composefluent.windows.toolkit.gradle

import org.gradle.api.artifacts.Configuration
import org.gradle.api.Project
import org.gradle.api.artifacts.ExternalModuleDependency
import org.gradle.api.artifacts.ProjectDependency
import org.gradle.api.artifacts.component.ModuleComponentIdentifier
import org.gradle.api.artifacts.component.ModuleComponentSelector
import org.gradle.api.artifacts.component.ProjectComponentIdentifier
import org.gradle.api.artifacts.component.ProjectComponentSelector
import org.gradle.api.artifacts.result.ResolvedComponentResult
import org.gradle.api.artifacts.result.ResolvedArtifactResult
import org.gradle.api.artifacts.result.ResolvedDependencyResult
import org.gradle.api.artifacts.result.UnresolvedDependencyResult
import org.gradle.api.attributes.Usage
import org.gradle.api.component.AdhocComponentWithVariants
import org.gradle.api.provider.Provider
import org.gradle.api.tasks.testing.Test
import org.jetbrains.kotlin.gradle.dsl.KotlinMultiplatformExtension
import org.jetbrains.kotlin.gradle.dsl.KotlinProjectExtension
import org.jetbrains.kotlin.gradle.plugin.KotlinSourceSet
import org.jetbrains.kotlin.gradle.plugin.KotlinCompilation
import org.jetbrains.kotlin.gradle.plugin.mpp.KotlinNativeTarget
import java.util.concurrent.ConcurrentHashMap
import java.nio.file.Path
import java.nio.file.Files
import org.jetbrains.kotlin.gradle.targets.jvm.KotlinJvmTarget
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile
import kotlin.io.path.relativeTo

internal fun configureAppxResourceGeneration(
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

internal fun validateAppxResourceRootConflicts(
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

internal fun appxResourceArtifactRoots(project: Project): List<Path> {
    val kotlin = project.extensions.findByType(KotlinMultiplatformExtension::class.java)
    return if (kotlin != null) {
        appxResourceRoots(project, listOf("winuiMain"))
    } else {
        appxResourceRoots(project, listOf("main"))
    }
}

/**
 * Publishes one optional resource artifact for each supported KMP target source set. Gradle's
 * target attribute keeps Native payloads out of JVM applications. KMP does not publish the
 * generic fallback, which would otherwise conceal an unsupported target.
 */
internal fun configureKmpAppxResourceArtifactVariants(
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
internal fun configureAppxResourceDependencies(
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
internal fun Project.dependsOnWindowsToolkitProject(dependency: ProjectDependency): Boolean {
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
internal fun resourceDependencyConfigurationGraph(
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
internal class AppxResourceVariantRegistry {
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

internal fun discoverAppxResourceVariants(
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

internal fun validateAppxResourceVariantResolution(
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

internal fun isAppxResourceUsage(usage: String?): Boolean =
    usage == KOTLIN_APPX_RESOURCES_USAGE || usage == KOTLIN_APPX_PUBLISHED_USAGE
