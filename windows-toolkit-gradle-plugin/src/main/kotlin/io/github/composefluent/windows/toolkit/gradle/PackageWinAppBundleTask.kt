package io.github.composefluent.windows.toolkit.gradle

import org.apache.tools.ant.types.Commandline
import org.gradle.api.DefaultTask
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.Nested
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.api.tasks.options.Option
import org.gradle.work.DisableCachingByDefault
import java.nio.file.Files
import java.nio.file.Path

@DisableCachingByDefault(because = "Uses the WinApp CLI and the local Windows SDK to package architecture layouts.")
abstract class PackageWinAppBundleTask : DefaultTask() {
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val layoutDirectories: ConfigurableFileCollection

    @get:OutputFile
    abstract val outputFile: RegularFileProperty

    @get:Input
    @get:Option(option = "self-contained", description = "Use self-contained Windows App SDK layouts.")
    abstract val selfContained: Property<Boolean>

    @get:Nested
    abstract val winAppCli: WinAppSdkTools

    @get:Internal
    abstract val workingDirectory: DirectoryProperty

    private val projectDirectory = project.layout.projectDirectory.asFile

    init {
        selfContained.convention(false)
        workingDirectory.convention(project.layout.projectDirectory)
    }

    @Option(option = "layouts", description = "Staged architecture layout directories. Quote each path with spaces.")
    fun selectLayouts(value: String) {
        layoutDirectories.setFrom(Commandline.translateCommandline(value).map(projectDirectory::resolve))
    }

    @TaskAction
    fun pack() {
        val layouts = layoutDirectories.files.map { it.toPath().toAbsolutePath().normalize() }.distinct()
        require(layouts.size >= 2 && layouts.all { Files.isDirectory(it) }) {
            "Select at least two staged architecture directories for bundleWinAppPackages."
        }
        val output = outputFile.get().asFile.toPath().toAbsolutePath().normalize()
        require(output.fileName.toString().endsWith(".msixbundle", ignoreCase = true)) {
            "The bundle output must have the .msixbundle extension."
        }
        require(layouts.none { output.startsWith(it) }) { "Write the bundle outside its input layouts." }
        val workspace = workingDirectory.get().asFile.toPath()
        writeWinAppArtifact(output) { staged ->
            val arguments = buildList {
                add("pack")
                addAll(layouts.map(Path::toString))
                addAll(listOf("--output", staged.toString(), "--skip-pri", "--no-sign"))
                if (selfContained.get()) add("--self-contained")
            }
            val description = "create MSIX bundle $output"
            val sdk = winAppCli.resolve("makeappx", logger)
            if (sdk != null) {
                sdk.run(arguments, description)
            } else {
                winAppCli.cliSupport(logger).run(
                    arguments = arguments,
                    workingDirectory = workspace,
                    environment = winAppWorkspaceEnvironment(workspace),
                    description = description,
                )
            }
        }
    }
}
