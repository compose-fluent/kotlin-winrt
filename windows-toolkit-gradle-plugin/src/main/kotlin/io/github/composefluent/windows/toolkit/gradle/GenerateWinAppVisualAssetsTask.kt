package io.github.composefluent.windows.toolkit.gradle

import org.gradle.api.DefaultTask
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.tasks.*
import org.gradle.work.DisableCachingByDefault
import java.nio.file.Files

@DisableCachingByDefault(because = "Uses the pinned WinApp image renderer")
abstract class GenerateWinAppVisualAssetsTask : DefaultTask() {
    @get:InputFile @get:PathSensitive(PathSensitivity.NONE)
    abstract val sourceImage: RegularFileProperty
    @get:Optional @get:InputFile @get:PathSensitive(PathSensitivity.NONE)
    abstract val lightImage: RegularFileProperty
    @get:InputFiles @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val manifests: ConfigurableFileCollection
    @get:Nested abstract val winAppCli: WinAppSdkTools
    @get:OutputDirectory abstract val outputDirectory: DirectoryProperty
    @get:OutputFile abstract val launcherIconFile: RegularFileProperty

    @TaskAction
    fun generate() {
        val manifest = manifests.files.filter { it.isFile }.sorted().firstOrNull()
            ?: error("Visual asset generation requires an AppX manifest.")
        val errors = ProjectPriManifestSupport.validatePackageManifest(manifest.toPath())
        require(errors.isEmpty()) { errors.joinToString("\n") }
        val work = temporaryDir.toPath().resolve("render")
        GradleFileOperations.cleanDirectory(work)
        Files.createDirectories(work)
        val stagedManifest = Files.copy(manifest.toPath(), work.resolve("AppxManifest.xml"))
        ProjectPriManifestSupport.requireSafeVisualAssetPaths(stagedManifest)
        val args = mutableListOf("manifest", "update-assets", sourceImage.get().asFile.absolutePath, "--manifest", stagedManifest.toString())
        lightImage.orNull?.asFile?.let { args.addAll(listOf("--light-image", it.absolutePath)) }
        winAppCli.cliSupport(logger).run(args, workingDirectory = work, description = "generate MSIX visual assets")
        Files.delete(stagedManifest)
        val files = collectAppxResourceInputs(listOf(work))
        val icon = files.singleOrNull { it.source.toFile().extension.equals("ico", true) }
            ?: error("WinApp did not generate a unique launcher ICO.")
        val output = outputDirectory.get().asFile.toPath()
        GradleFileOperations.cleanDirectory(output)
        files.forEach { GradleFileOperations.copyFile(it.source, output.resolve(it.relativePath)) }
        GradleFileOperations.copyFile(icon.source, launcherIconFile.get().asFile.toPath())
    }
}
