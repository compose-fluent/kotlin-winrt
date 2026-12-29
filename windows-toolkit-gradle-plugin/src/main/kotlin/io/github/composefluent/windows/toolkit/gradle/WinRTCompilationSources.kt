package io.github.composefluent.windows.toolkit.gradle

import org.gradle.api.Project
import org.jetbrains.kotlin.gradle.tasks.KotlinCompile

/** A change in membership invalidates aggregate compiler outputs even on a deletion-only build.
 * Source body edits still use Kotlin IC. The state directory stays outside classes and jars.
 */
@OptIn(org.jetbrains.kotlin.gradle.InternalKotlinGradlePluginApi::class)
internal fun configureWinRTCompilationSources(project: Project, task: KotlinCompile) {
    val root = project.projectDir
    val work = project.layout.buildDirectory.dir("intermediates/kotlin-winrt/contributions/${task.name}")
    val inventory = work.map { it.file("sources.txt") }
    val state = work.map { it.dir("state") }
    val identities = task.sources.elements.map { files ->
        files.asSequence().map { it.asFile }.filter { it.extension == "kt" || it.extension == "kts" }
            .map { it.absoluteFile.normalize().relativeToOrSelf(root).invariantSeparatorsPath }
            .distinct().sorted().toList()
    }
    task.inputs.property("winrtCompilationSourceNames", identities)
    task.outputs.dir(state).withPropertyName("winrtCompilationContributions")
    task.compilerOptions.freeCompilerArgs.addAll(inventory.map {
        listOf("-P", "plugin:io.github.composefluent.winrt.compiler:compilationSources=${it.asFile.absolutePath}")
    })
    task.doFirst {
        val lines = listOf(root.absolutePath, state.get().asFile.absolutePath) + identities.get()
        GradleFileOperations.writeStringIfChanged(inventory.get().asFile.toPath(), lines.joinToString("\n", postfix = "\n"))
    }
}
