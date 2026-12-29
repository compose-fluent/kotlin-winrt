@file:OptIn(io.github.composefluent.winrt.runtime.InternalWinRTApi::class)

package io.github.composefluent.windows.toolkit.gradle

import org.gradle.api.Action
import org.gradle.api.artifacts.Configuration
import org.gradle.api.Project
import org.gradle.api.artifacts.ExternalModuleDependency
import org.gradle.api.artifacts.ProjectDependency
import org.gradle.api.artifacts.component.ModuleComponentSelector
import org.gradle.api.artifacts.result.ResolvedDependencyResult
import org.gradle.api.attributes.Usage
import org.gradle.api.provider.Provider
import org.jetbrains.kotlin.gradle.dsl.KotlinMultiplatformExtension

internal fun configureWinRTIdentityProjectDependencies(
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

internal fun String.isWinRTIdentityDependencySourceConfiguration(): Boolean =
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

internal val kotlinTargetModuleSuffixes = listOf(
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

internal fun kotlinWinRTIdentityFiles(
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
internal fun kotlinWinRTIdentityModuleCoordinates(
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

internal fun ExternalModuleDependency.isKotlinWinRTRuntimeOrAuthoringModule(): Boolean =
    group == "io.github.compose-fluent" && name in setOf("winrt-runtime", "winrt-authoring")
