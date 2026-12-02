package io.github.composefluent.windows.toolkit.gradle

import org.apache.tools.ant.types.Commandline
import org.gradle.api.DefaultTask
import org.gradle.api.Project
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.Nested
import org.gradle.api.tasks.TaskAction
import org.gradle.api.tasks.options.Option
import org.gradle.process.ExecOperations
import org.gradle.work.DisableCachingByDefault
import java.io.File
import javax.inject.Inject

@DisableCachingByDefault(because = "Runs an explicitly selected WinApp CLI command.")
abstract class WinAppCliTask @Inject constructor(
    private val execOperations: ExecOperations,
) : DefaultTask() {
    @get:Nested
    abstract val winAppCli: WinAppSdkTools

    @get:Input
    abstract val arguments: ListProperty<String>

    @get:Internal
    abstract val workingDirectory: DirectoryProperty

    init {
        arguments.convention(listOf("--help"))
        workingDirectory.convention(project.layout.projectDirectory)
    }

    @Option(option = "args", description = "WinApp subcommand and arguments.")
    fun commandLine(value: String) {
        arguments.set(Commandline.translateCommandline(value).toList())
    }

    @TaskAction
    fun run() = runCommands()

    protected open fun runCommands() = runCommand(arguments.get(), workingDirectory.get().asFile)

    protected fun runCommand(commandArguments: List<String>, workspace: File) {
        val cli = winAppCli.cliSupport(logger).resolve(commandArguments)
        execOperations.exec { spec ->
            spec.commandLine(winAppCliCommandLine(cli.command, commandArguments))
            spec.workingDir = workspace
            spec.environment(winAppWorkspaceEnvironment(workspace.toPath()))
            spec.standardInput = System.`in`
        }
    }
}

@DisableCachingByDefault(because = "Resolves the CLI executable on the current machine.")
abstract class ResolveWinAppCliTask : DefaultTask() {
    @get:Nested abstract val winAppCli: WinAppSdkTools
    @get:org.gradle.api.tasks.OutputFile abstract val receipt: org.gradle.api.file.RegularFileProperty

    init { outputs.upToDateWhen { false } }

    @TaskAction
    fun resolve() {
        val executable = winAppCli.cliSupport(logger).nativeExecutable()
        val output = receipt.get().asFile
        output.parentFile.mkdirs()
        output.writeText(executable.toString())
    }
}

internal fun configureWinAppCommands(project: Project, extension: WindowsExtension) {
    val cacheDirectory = project.gradle.gradleUserHomeDir.resolve("caches/kotlin-winrt/winapp-cli")
    fun configureCli(cli: WinAppSdkTools) {
        cli.executable.set(extension.winAppCliExecutable)
        cli.cliCacheDirectory.fileValue(cacheDirectory)
        cli.offline.set(project.gradle.startParameter.isOffline)
    }
    project.tasks.register("resolveWinAppCli", ResolveWinAppCliTask::class.java) { task ->
        task.group = "windows-package"
        configureCli(task.winAppCli)
        task.receipt.set(project.layout.buildDirectory.file("kotlin-winrt/tools/winapp-cli.txt"))
    }
    project.tasks.register("winApp", WinAppCliTask::class.java) { task ->
        task.group = "windows-package"
        task.description = "Runs a command using the project's pinned WinApp CLI."
        configureCli(task.winAppCli)
    }
    project.tasks.register("winAppSandbox", WinAppSandboxTask::class.java) { task ->
        task.group = "windows-package"
        task.description = "Transfers project files and captures evidence in Windows Sandbox."
        task.moduleDirectory.set(project.layout.projectDirectory)
        task.evidenceDirectory.set(project.layout.buildDirectory.dir("kotlin-winrt/sandbox"))
        configureCli(task.winAppCli)
    }
    val restoreLock = project.layout.buildDirectory.file("generated/kotlin-winrt/winapp/.winapp/winmds.lock.json")
    val bundle = project.tasks.register("bundleWinAppPackages", PackageWinAppBundleTask::class.java) { task ->
        task.group = "windows-package"
        task.description = "Packages staged layouts for different architectures as an unsigned MSIX bundle."
        configureCli(task.winAppCli)
        task.winAppCli.restoreLockFiles.from(restoreLock)
        task.outputFile.convention(project.layout.buildDirectory.file("kotlin-winrt/packages/${project.name}.msixbundle"))
    }
    val signedBundle = project.tasks.register("signWinAppBundle", SignWinAppPackageTask::class.java) { task ->
        task.group = "windows-package"
        task.description = "Signs the project's multi-architecture MSIX bundle."
        task.inputPackageFile.set(bundle.flatMap { it.outputFile })
        task.outputFile.convention(project.layout.buildDirectory.file("kotlin-winrt/packages/${project.name}-signed.msixbundle"))
        task.configureSigning(extension.application)
        configureCli(task.winAppSdkTools)
        task.winAppSdkTools.restoreLockFiles.from(restoreLock)
        task.windowsSdkVersion.set(extension.windowsSdkVersion.orElse(""))
        task.runtimeIdentifier.set(currentWindowsRuntimeIdentifier())
        task.onlyIf { task.signPackage.get() }
    }
    project.tasks.register("verifyWinAppBundleSignature", VerifyWinAppSignatureTask::class.java) { task ->
        task.group = "windows-package"
        task.packageFile.set(signedBundle.flatMap { it.outputFile })
        task.expectedSigner.convention(extension.application.signingCertificateThumbprint)
        configureCli(task.winAppCli)
        task.winAppCli.restoreLockFiles.from(restoreLock)
    }
}
