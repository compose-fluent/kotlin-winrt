package io.github.composefluent.windows.toolkit.gradle

import org.gradle.api.Project
import org.gradle.api.file.FileTree
import org.gradle.api.file.RegularFile
import org.gradle.api.provider.Provider
import org.gradle.api.tasks.TaskProvider
import org.jetbrains.kotlin.gradle.tasks.KotlinCompilationTask
import org.jetbrains.kotlin.gradle.tasks.KotlinCompile
import org.jetbrains.kotlin.gradle.tasks.KotlinCompileTool

/** Export inferred schema and compile typed accessors in the library's original module.
 * Only a stable registrar shell precedes type inference. No business source is recompiled.
 */
@OptIn(org.jetbrains.kotlin.gradle.InternalKotlinGradlePluginApi::class)
internal fun <T> configureWinUIXamlLibraryPipeline(
    project: Project,
    metadataManifest: Provider<RegularFile>,
    header: TaskProvider<GenerateWinUIXamlApplicationHeaderTask>,
    dependencySchemas: Provider<FileTree>,
    business: TaskProvider<T>,
    suffix: String,
    publishSchema: Boolean,
) where T : KotlinCompilationTask<*>, T : KotlinCompileTool {
    val root = project.layout.buildDirectory.dir("generated/kotlin-winrt/xaml/library/$suffix")
    val assembly = header.flatMap { it.assemblyName }
    val references = header.flatMap { it.sourceOutputDirectory.file("references.txt") }
    val registrar = project.tasks.register("generateWinRTXamlLibraryRegistrar$suffix", GenerateWinUIXamlLibraryRegistrarTask::class.java) { task ->
        task.assemblyName.set(assembly)
        task.outputDirectory.set(root.map { it.dir("registrar") })
    }
    val options = project.provider {
        listOf("xamlLibraryOutput=${root.get().asFile.absolutePath}", "xamlLibraryAssembly=${assembly.get()}",
            "xamlLibraryReferences=${references.get().asFile.absolutePath}", "xamlLibraryCompile=true")
            .flatMap { listOf("-P", "plugin:io.github.composefluent.winrt.compiler:$it") }
    }
    business.configure { task ->
        task.inputs.files(metadataManifest, references, project.providers.xamlReferenceInputs(references), dependencySchemas)
            .withPropertyName("winrtXamlLibraryInputs")
        task.outputs.file(root.map { it.file("KotlinXaml.winmd") })
        task.outputs.dir(root.map { it.dir("kotlin-winrt-support") })
        task.dependsOn(header, registrar)
        task.source(registrar.flatMap { it.outputDirectory })
        task.compilerOptions.freeCompilerArgs.addAll(options)
        // One registrar needs all local IrClass symbols until accessors compile independently.
        if (task is KotlinCompile) task.incremental = false
    }
    if (publishSchema) {
        project.tasks.withType(GenerateWinRTIdentityTask::class.java).matching {
            it.name == "generateWinRTIdentity"
        }.configureEach { task ->
            task.xamlSchemaFiles.from(business.map { root.get().file("KotlinXaml.winmd") })
            task.compilerSupportManifestFiles.from(business.map { root.get().file("kotlin-winrt-support/compiler-support.tsv") })
        }
    }
}
