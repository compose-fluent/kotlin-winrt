package io.github.composefluent.windows.toolkit.gradle

import org.gradle.api.DefaultTask
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.FileCollection
import org.gradle.api.file.RegularFile
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.model.ObjectFactory
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.Provider
import org.gradle.api.provider.ProviderFactory
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.work.DisableCachingByDefault
import java.io.File

private fun File.xamlReferences() = readLines().filter(String::isNotBlank).map(::File)

// Rebuild the collection on demand. Configuration-cache serialization may otherwise
// read the manifests before their producers have run.
internal fun ObjectFactory.xamlReferenceFiles(
    prepared: Provider<RegularFile>,
    references: FileCollection,
    manifests: FileCollection,
) = fileCollection().from(
    prepared.map { readPreparedMetadataCache(it.asFile.toPath()).files }, references,
    manifests.elements.map { files -> files.flatMap { it.asFile.xamlReferences() } },
)

// Keep the manifest itself as a task input for its producer. fileContents defers the read
// until the producer has run, including builds restored from the configuration cache.
internal fun ProviderFactory.xamlReferenceInputs(manifest: Provider<RegularFile>): Provider<List<File>> =
    fileContents(manifest).asText.map { lines -> lines.lineSequence().filter(String::isNotBlank).map(::File).toList() }

/** Like CsWinRT's ResolveReferences boundary, resolve only after package restore. */
@DisableCachingByDefault(because = "The reference manifest contains absolute NuGet cache paths")
abstract class ResolveWinUIXamlReferencesTask : DefaultTask() {
    @get:Input abstract val nugetPackages: ListProperty<String>
    @get:InputFiles @get:PathSensitive(PathSensitivity.NONE)
    abstract val restoreLockFiles: ConfigurableFileCollection
    @get:OutputFile abstract val outputFile: RegularFileProperty

    @TaskAction
    fun resolve() {
        val packages = nugetPackages.get()
        val references = if (packages.isEmpty()) emptyList() else
            readWinAppProjectionWinmdFiles(restoreLockFiles.files, packages)
        GradleFileOperations.writeStringIfChanged(outputFile.get().asFile.toPath(),
            references.map { it.toAbsolutePath().normalize().toString() }.distinct().sorted()
                .joinToString("\n", postfix = "\n"))
    }
}
