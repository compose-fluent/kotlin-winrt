package io.github.composefluent.windows.toolkit.gradle

import java.nio.file.Path
import java.io.File
import org.gradle.api.Project
import org.jetbrains.kotlin.gradle.dsl.KotlinMultiplatformExtension
import org.jetbrains.kotlin.gradle.plugin.KotlinCompilation
import org.jetbrains.kotlin.gradle.plugin.KotlinSourceSet
import org.jetbrains.kotlin.gradle.plugin.KotlinTarget
import org.jetbrains.kotlin.gradle.plugin.mpp.KotlinNativeTarget
import org.jetbrains.kotlin.gradle.targets.jvm.KotlinJvmTarget

private val KOTLIN_WINRT_PLUGIN_GENERATED_SOURCE_OWNERS = setOf(
    "kotlin-winrt",
    "kotlin-winrt-authoring",
    "kotlin-winrt-application-entry",
    "kotlin-winrt-native-authoring-host",
)

/** Identifies plugin-owned generated source families independent of their per-variant suffix. */
internal fun isKotlinWindowsToolkitPluginOwnedAuthoringSourceRoot(path: Path): Boolean {
    val components = path.toAbsolutePath().normalize().iterator().asSequence().toList()
    return components.zipWithNext().any { (parent, child) ->
        parent.toString().equals("generated", ignoreCase = true) &&
            KOTLIN_WINRT_PLUGIN_GENERATED_SOURCE_OWNERS.any { owner ->
                child.toString().equals(owner, ignoreCase = true)
            }
    }
}

internal fun KotlinTarget.isWinRTTarget(): Boolean =
    this is KotlinJvmTarget || this is KotlinNativeTarget && isMingwX64Target()

internal fun winRTMainSourceSets(project: Project): Set<KotlinSourceSet> {
    val kotlin = project.extensions.findByType(KotlinMultiplatformExtension::class.java) ?: return emptySet()
    return kotlin.targets.filter { it.isWinRTTarget() }
        .flatMap { it.compilations.filter { compilation -> compilation.name == "main" }.flatMap { compilation -> compilation.allKotlinSourceSets } }
        .toSet()
}

/**
 * Compile tasks of the multiplatform targets that are not JVM targets. Kotlin compiles an Android
 * target with a KotlinJvmCompile task as well, but such a compilation is not a WinRT consumer: it
 * has neither the WinRT runtime nor the projections of its dependencies on its class path, so it
 * gets no projection or XAML compilation of its own.
 *
 * The Android library target of the Android Gradle plugin reports the `jvm` platform type, so
 * the target class decides, as it does for [winRTMainSourceSets].
 */
internal fun nonJvmTargetCompileTaskNames(project: Project): Set<String> {
    val kotlin = project.extensions.findByType(KotlinMultiplatformExtension::class.java) ?: return emptySet()
    return kotlin.targets.filter { target -> target !is KotlinJvmTarget }
        .flatMap { target -> target.compilations.map { compilation -> compilation.compileTaskProvider.name } }
        .toSet()
}

private fun Project.generatedWinRTSourceRoots(): List<Path> =
    extensions.findByType(WindowsExtension::class.java)?.generatedSourceRoots?.get().orEmpty()

/** Apply the same ownership rules to source-set roots, legacy sourceRoots overrides and XAML.
 * The actual producer locations also cover outputs outside the reserved generated directories. */
internal fun filterPluginOwnedAuthoringSourceRoots(roots: Iterable<File>, generatedRoots: List<Path>): List<File> =
    buildMap<Path, File> {
        for (root in roots) {
            val path = root.toPath().toAbsolutePath().normalize()
            if (generatedRoots.none(path::startsWith) && !isKotlinWindowsToolkitPluginOwnedAuthoringSourceRoot(path)) {
                putIfAbsent(path, root)
            }
        }
    }.values.toList()

internal fun winRTSourceRootOwners(project: Project): Map<String, String> = buildMap {
    val generatedRoots = project.generatedWinRTSourceRoots()
    winRTMainSourceSets(project).sortedBy { it.name }.forEach { sourceSet ->
        filterPluginOwnedAuthoringSourceRoots(sourceSet.kotlin.srcDirs, generatedRoots).forEach { root ->
            val path = root.toPath().toAbsolutePath().normalize().toString()
            val previous = put(path, sourceSet.name)
            require(previous == null || previous == sourceSet.name) { "Kotlin source root $path belongs to both $previous and ${sourceSet.name}" }
        }
    }
}

internal fun winUIXamlCompilationSourceRoots(project: Project, compilation: KotlinCompilation<*>): List<File> =
    filterPluginOwnedAuthoringSourceRoots(
        compilation.allKotlinSourceSets.flatMap { it.kotlin.srcDirs + it.resources.srcDirs } +
            appxResourceRoots(project, listOf(compilation.defaultSourceSet.name)).map(Path::toFile),
        project.generatedWinRTSourceRoots(),
    )
