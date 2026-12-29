package io.github.composefluent.windows.toolkit.gradle

import org.gradle.api.Project
import org.gradle.api.provider.Provider
import org.gradle.api.tasks.TaskProvider
import java.io.File

internal fun configureWinUIXamlPackageResources(
    project: Project,
    sourceRoots: Provider<List<File>>,
    implementation: TaskProvider<CompileWinUIXamlTask>,
    compilationTaskName: String,
    kind: WinAppVariantKind,
    sourceSetName: String? = null,
) {
    // Library variants publish the same compiled XAML payload consumed by the
    // application's existing AppX resource dependency graph and makepri stage.
    val artifactTaskName = sourceSetName?.let { "packageAppxResources" + it.replaceFirstChar(Char::uppercaseChar) }
        ?: "packageAppxResources"
    project.tasks.withType(GenerateAppxResourcesArtifactTask::class.java).matching { it.name == artifactTaskName }.configureEach { task ->
        val compiled = implementation.flatMap { it.packageResourcesDirectory }
        task.resourceRoots.add(compiled.map { it.asFile.absolutePath })
        task.resourceInputs.from(compiled)
        task.excludedSourcePaths.addAll(implementation.map { it.inputXamlFiles.files.map { source -> source.absolutePath } })
        task.dependsOn(implementation)
    }
    val applicationVariants = discoverWinAppVariants(project).filter {
        it.kind == kind && compilationTaskName in it.compilationTaskNames(project)
    }.map { it.id }.toSet()
    project.tasks.withType(StageWinAppPackageTask::class.java).configureEach { task ->
        if (task.applicationVariant.get() in applicationVariants) {
            task.projectPriLayoutFiles.from(implementation.flatMap { it.packageResourcesDirectory })
            task.projectPriTargetPaths.putAll(implementation.flatMap { it.packageResourcesDirectory }
                .map { mapOf(it.asFile.absolutePath to "") })
            task.projectPriExcludedFromBuildPaths.addAll(sourceRoots.map { roots ->
                roots.filter(File::isDirectory).flatMap { root ->
                    root.walkTopDown().filter { it.isFile && it.extension.equals("xaml", true) }
                        .map { it.absolutePath }.toList()
                }
            })
            task.dependsOn(implementation)
        }
    }
}
