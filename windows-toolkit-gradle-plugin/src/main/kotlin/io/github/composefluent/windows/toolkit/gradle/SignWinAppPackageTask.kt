package io.github.composefluent.windows.toolkit.gradle

import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.Nested
import org.gradle.api.tasks.Optional
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.work.DisableCachingByDefault
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption

@DisableCachingByDefault(because = "Authenticode signatures are time- and certificate-store-dependent.")
abstract class SignWinAppPackageTask : DefaultTask() {
    @get:InputFile
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val inputPackageFile: RegularFileProperty

    @get:OutputFile
    abstract val outputFile: RegularFileProperty

    @get:Input
    abstract val signPackage: Property<Boolean>

    @get:Input
    abstract val trustedLaunch: Property<Boolean>

    @get:Input
    abstract val packageType: Property<String>

    @get:Input
    abstract val signToolExecutable: Property<String>

    @get:Nested
    abstract val winAppSdkTools: WinAppSdkTools

    @get:Input
    abstract val windowsSdkVersion: Property<String>

    @get:Input
    @get:Optional
    abstract val windowsSdkRegistryRoots: ListProperty<String>

    @get:Input
    abstract val runtimeIdentifier: Property<String>

    @get:Input
    abstract val signingCertificateThumbprint: Property<String>

    @get:InputFile
    @get:Optional
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val signingCertificateFile: RegularFileProperty

    @get:Input
    abstract val signingCertificatePassword: Property<String>

    @get:Input
    abstract val signingTimestampUrl: Property<String>

    @get:Input
    abstract val signingHashAlgorithm: Property<String>

    @get:InputFile
    @get:Optional
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val azureSigningMetadataFile: RegularFileProperty

    @get:Input
    abstract val azureConfigured: Property<Boolean>

    @get:Input
    @get:Optional
    abstract val azureSubscription: Property<String>

    @get:Input
    @get:Optional
    abstract val azureResourceGroup: Property<String>

    @get:Input
    @get:Optional
    abstract val azureAccount: Property<String>

    @get:Input
    @get:Optional
    abstract val azureProfile: Property<String>

    init {
        azureConfigured.convention(false)
        signPackage.convention(false)
        trustedLaunch.convention(false)
        packageType.convention(WindowsPackageType.Packaged.name)
        signToolExecutable.convention("")
        windowsSdkVersion.convention("")
        windowsSdkRegistryRoots.convention(emptyList())
        signingCertificateThumbprint.convention("")
        signingCertificatePassword.convention("")
        signingTimestampUrl.convention("")
        signingHashAlgorithm.convention("SHA256")
    }

    @TaskAction
    fun sign() {
        if (!signPackage.get() || !isWindowsHost()) {
            return
        }
        val source = inputPackageFile.get().asFile.toPath()
        val target = outputFile.get().asFile.toPath().toAbsolutePath().normalize()
        if (!Files.isRegularFile(source)) {
            throw GradleException("Cannot sign appx/msix package because package file does not exist: $source.")
        }
        AppPackageFileSupport.validatePackageExtension(source, "sign", allowBundle = true)
        AppPackageFileSupport.validatePackageExtension(target, "sign", allowBundle = true)
        require(source.fileName.toString().endsWith("bundle", ignoreCase = true) ==
            target.fileName.toString().endsWith("bundle", ignoreCase = true)) {
            "Choose a signed output of the same package or bundle format as the input."
        }
        if (source.toAbsolutePath().normalize() == target.toAbsolutePath().normalize()) {
            throw GradleException("Cannot sign appx/msix package because signed output file must be different from input package file: $target.")
        }
        val azureArgs = azureSigningArguments()
        writeWinAppArtifact(target) { staged ->
            Files.copy(source, staged)
            val trustedSdk = if (trustedLaunch.get() && (azureArgs != null || signToolExecutable.get().isBlank())) {
                winAppSdkTools.trustedLaunchSigner(temporaryDir.toPath().resolve("trusted-launch-sdk"), logger)
            } else null
            if (azureArgs == null) {
                signWithLocalCertificate(staged, trustedSdk)
            } else {
                val args = listOf("az-sign", staged.toString()) + azureArgs
                val description = "sign package $target with Azure"
                if (trustedSdk != null) trustedSdk.run(args, description)
                else winAppSdkTools.cliSupport(logger).run(arguments = args, description = description)
            }
            if (trustedLaunch.get()) {
                verifyExternalCatalog(staged)
            }
        }
    }

    internal fun azureSigningArguments(): List<String>? {
        val metadata = azureSigningMetadataFile.orNull
        val discovery = linkedMapOf(
            "--subscription" to azureSubscription.orNull,
            "--resource-group" to azureResourceGroup.orNull,
            "--account" to azureAccount.orNull,
            "--profile" to azureProfile.orNull,
        )
        val hasDiscovery = discovery.values.any { it != null }
        if (!azureConfigured.get() && metadata == null && !hasDiscovery) return null
        require(!signingCertificateFile.isPresent && signingCertificateThumbprint.get().isBlank() &&
            signingCertificatePassword.get().isEmpty()) {
            "Choose Azure signing or a local certificate and password, never both."
        }
        if (metadata != null) {
            require(!hasDiscovery) { "Choose either Azure metadataFile or subscription, resourceGroup, account and profile." }
            return listOf("--metadata-file", metadata.asFile.absolutePath)
        }
        return discovery.flatMap { (flag, value) ->
            require(!value.isNullOrBlank() && !value.startsWith("-")) {
                "azureSigning requires a nonblank $flag for unattended discovery or a metadataFile."
            }
            listOf(flag, value)
        }
    }

    private fun verifyExternalCatalog(signed: Path) {
        val script = temporaryDir.toPath().resolve("Verify-WinAppExternalCatalog.ps1")
        checkNotNull(javaClass.getResourceAsStream("/Verify-WinAppExternalCatalog.ps1")).use {
            Files.copy(it, script, StandardCopyOption.REPLACE_EXISTING)
        }
        val result = runWindowsNativeProcess(
            listOf("powershell.exe", "-NoProfile", "-NonInteractive", "-ExecutionPolicy", "Bypass", "-File", script.toString(), signed.toString()),
            System.getenv(), temporaryDir.toPath(),
        )
        check(result.exitCode == 0) { "Trusted Launch catalog verification failed.\n${result.output}" }
        logger.info(result.output)
    }

    private fun signWithLocalCertificate(target: Path, trustedSdk: RestoredWinAppSdkTools?) {
        val certificateFile = signingCertificateFile.orNull?.asFile?.toPath()
        if (certificateFile != null && !Files.isRegularFile(certificateFile)) {
            throw GradleException("Cannot sign appx/msix package because signing certificate file does not exist: $certificateFile.")
        }
        val password = signingCertificatePassword.get()
        val timestamp = signingTimestampUrl.get()
        val algorithm = signingHashAlgorithm.get().ifBlank { "SHA256" }
        val arguments = SignToolRunner.arguments(
            target, signingCertificateThumbprint.get(), certificateFile, password, timestamp, algorithm,
        )
        // A batch shim can expand a password or a path before it reaches winapp.
        val canPassBatchArguments = !isWinAppBatchScript(winAppSdkTools.executable.get()) ||
            arguments.none { value -> value.any { it in "%!^&|<>()\"\t\r\n" } }
        val winApp = if (signToolExecutable.get().isBlank() && canPassBatchArguments) {
            trustedSdk ?: winAppSdkTools.resolve("signtool", logger)
        } else {
            null
        }
        // The high-level command substitutes its default password when the PFX password is empty.
        val useWinAppSign = winApp != null && certificateFile != null && password.isNotBlank() &&
            certificateFile.toFile().extension.lowercase() in setOf("pfx", "p12") &&
            AppPackageFileSupport.blockMapHashAlgorithm(target).equals(algorithm, ignoreCase = true) &&
            (timestamp.isBlank() || algorithm.equals("SHA256", ignoreCase = true))
        // WinApp's generic tool command re-quotes its arguments. Use the
        // direct SDK path for values that cannot round-trip through that parser.
        val useWinAppTool = winApp != null && arguments.all { argument ->
            argument.none { it in "\"\t\r\n" } && !argument.startsWith('-') &&
                !argument.startsWith('@') && !(argument.endsWith('\\') && ' ' in argument)
        }
        val directSignTool = if (useWinAppSign || useWinAppTool) null else
            trustedSdk?.toolExecutable ?: winApp?.toolExecutable ?: discoverSignToolExecutable()
                ?: throw GradleException("Cannot sign appx/msix package because signtool.exe was not found.")

        when {
            useWinAppSign -> {
                val signArguments = buildList {
                    add("sign")
                    add(target.toString())
                    add(checkNotNull(certificateFile).toString())
                    add("--password=$password")
                    if (timestamp.isNotBlank()) addAll(listOf("--timestamp", timestamp))
                }
                checkNotNull(winApp).run(signArguments, "sign appx/msix package at $target", password)
            }
            useWinAppTool -> checkNotNull(winApp).run(
                listOf("tool", "signtool") + arguments, "sign appx/msix package at $target", password,
            )
            else -> if (!SignToolRunner.sign(checkNotNull(directSignTool), target, arguments, logger)) {
                throw GradleException("Failed to sign appx/msix package at $target.")
            }
        }
    }

    private fun discoverSignToolExecutable(): Path? =
        ProjectPriToolResolver.signToolExecutable(
            signToolExecutable.get(),
            windowsSdkVersion.get(),
            runtimeIdentifier.get(),
            windowsSdkRegistryRoots.get().orNullIfEmpty(),
        )
}

internal fun SignWinAppPackageTask.configureSigning(options: WinAppOptions) {
    signPackage.set(options.signPackage)
    signToolExecutable.set(options.signToolExecutable)
    signingCertificateThumbprint.set(options.signingCertificateThumbprint)
    signingCertificateFile.set(options.signingCertificateFile)
    azureSigningMetadataFile.set(options.azureSigningMetadataFile)
    azureConfigured.set(options.azureConfigured)
    azureSubscription.set(options.azure.subscription)
    azureResourceGroup.set(options.azure.resourceGroup)
    azureAccount.set(options.azure.account)
    azureProfile.set(options.azure.profile)
    signingCertificatePassword.set(options.signingCertificatePassword)
    signingTimestampUrl.set(options.signingTimestampUrl)
    signingHashAlgorithm.set(options.signingHashAlgorithm)
}
