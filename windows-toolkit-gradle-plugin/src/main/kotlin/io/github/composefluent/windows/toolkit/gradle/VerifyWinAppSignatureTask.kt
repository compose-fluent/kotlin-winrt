package io.github.composefluent.windows.toolkit.gradle

import org.gradle.api.DefaultTask
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.*
import org.gradle.api.tasks.options.Option
import org.gradle.process.ExecOperations
import org.gradle.work.DisableCachingByDefault
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import javax.inject.Inject

@DisableCachingByDefault(because = "Validates package signatures with the current Windows trust policy.")
abstract class VerifyWinAppSignatureTask @Inject constructor(private val processes: ExecOperations) : DefaultTask() {
    @get:InputFile @get:PathSensitive(PathSensitivity.NONE) abstract val packageFile: RegularFileProperty
    @get:Input @get:Optional @get:Option(option = "expected-signer", description = "Expected signing certificate SHA-256 or SHA-1 fingerprint.")
    abstract val expectedSigner: Property<String>
    @get:Nested abstract val winAppCli: WinAppSdkTools

    @TaskAction
    fun verify() {
        val script = temporaryDir.toPath().resolve("Verify-WinAppSignature.ps1")
        checkNotNull(javaClass.getResourceAsStream("/Verify-WinAppSignature.ps1")).use {
            Files.copy(it, script, StandardCopyOption.REPLACE_EXISTING)
        }
        val cli = winAppCli.cliSupport(logger).nativeExecutable()
        val workspace = winAppCli.restoreLockFiles.files.singleOrNull { it.isFile }?.parentFile?.parentFile ?: temporaryDir
        processes.exec {
            it.workingDir(workspace)
            it.environment(winAppWorkspaceEnvironment(workspace.toPath()))
            it.commandLine("powershell.exe", "-NoProfile", "-NonInteractive", "-ExecutionPolicy", "Bypass", "-File", script,
                "-WinApp", cli, "-Package", packageFile.get().asFile.absolutePath)
            expectedSigner.orNull?.takeIf(String::isNotBlank)?.let { hash -> it.args("-ExpectedSigner", hash) }
        }
    }
}
