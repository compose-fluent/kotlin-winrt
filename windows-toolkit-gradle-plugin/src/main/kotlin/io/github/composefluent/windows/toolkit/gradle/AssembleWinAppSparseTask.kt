package io.github.composefluent.windows.toolkit.gradle

import org.gradle.api.DefaultTask
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.FileSystemOperations
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.*
import org.gradle.api.tasks.options.Option
import org.gradle.work.DisableCachingByDefault
import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.ZipFile
import javax.inject.Inject

@DisableCachingByDefault(because = "Embeds a Windows PE manifest and generates a Windows code integrity catalog.")
abstract class AssembleWinAppSparseTask @Inject constructor(private val files: FileSystemOperations) : DefaultTask() {
    @get:InputDirectory @get:PathSensitive(PathSensitivity.RELATIVE) abstract val applicationLayout: DirectoryProperty
    @get:Input abstract val executableName: Property<String>
    @get:Input abstract val applicationModel: Property<WindowsApplicationModel>
    @get:Input @get:Option(option = "trusted-launch", description = "Include a Trusted Launch catalog for the external executables.")
    abstract val trustedLaunch: Property<Boolean>
    @get:Nested abstract val winAppCli: WinAppSdkTools
    @get:OutputDirectory abstract val externalDirectory: DirectoryProperty
    @get:OutputFile abstract val identityPackage: RegularFileProperty

    @TaskAction
    fun assemble() {
        require(applicationModel.get() == WindowsApplicationModel.Desktop) { "Sparse publishing requires a desktop application." }
        val layout = applicationLayout.get().asFile.toPath().toAbsolutePath().normalize()
        val name = executableName.get()
        require(name == java.nio.file.Path.of(name).fileName.toString() && Files.isRegularFile(layout.resolve(name))) {
            "Missing external application executable: $name in $layout"
        }
        val work = temporaryDir.toPath().resolve("identity")
        GradleFileOperations.cleanDirectory(work)
        Files.createDirectories(work)
        val manifest = work.resolve("AppxManifest.xml")
        AppxManifestPackageSupport.writeSparseManifest(layout.resolve("AppxManifest.xml"), manifest, name, trustedLaunch.get())
        val external = externalDirectory.get().asFile.toPath().toAbsolutePath().normalize()
        val target = identityPackage.get().asFile.toPath().toAbsolutePath().normalize()
        require(!external.startsWith(layout) && !layout.startsWith(external) && !target.startsWith(external) && !target.startsWith(layout)) {
            "Use separate directories for sparse inputs, the external layout and the identity MSIX."
        }
        Files.createDirectories(external.parent)
        val staging = Files.createTempDirectory(external.parent, ".sparse-")
        val next = staging.resolve("external")
        val previous = staging.resolve("previous")
        var installed = false
        var committed = false
        try {
            files.sync { it.from(layout.toFile()); it.into(next.toFile()); it.exclude("AppxManifest.xml") }
            val packed = packageExternal(next, name, manifest, work)
            writeWinAppArtifact(target) { output ->
                Files.copy(packed, output)
                if (Files.exists(external)) Files.move(external, previous)
                Files.move(next, external)
                installed = true
            }
            committed = true
        } catch (failure: Exception) {
            if (installed) Files.move(external, next)
            if (Files.exists(previous)) Files.move(previous, external)
            throw failure
        } finally {
            // Retain the previous directory if Windows prevents rollback (for example, an open executable).
            if (committed || !Files.exists(previous)) GradleFileOperations.deleteDirectory(staging)
        }
    }

    private fun packageExternal(external: Path, name: String, manifest: Path, work: Path): Path {
        val workspace = winAppCli.restoreLockFiles.files.singleOrNull { it.isFile }?.parentFile?.parentFile?.toPath() ?: work
        val cli = winAppCli.cliSupport(logger)
        fun run(arguments: List<String>, action: String) {
            cli.run(arguments, workspace, winAppWorkspaceEnvironment(workspace), action)
        }
        val exe = external.resolve(name)
        val sidecar = external.resolve("$name.manifest")
        for (file in listOfNotNull(sidecar.takeIf(Files::isRegularFile), exe)) {
            run(listOf("embed-identity", file.toString(), "--manifest", manifest.toString()), "embed sparse identity in ${file.fileName}")
        }
        val packed = work.resolve("identity.msix")
        run(listOf("pack", manifest.toString(), "--output", packed.toString()), "pack the sparse identity manifest")
        return if (trustedLaunch.get()) {
            // Packing a manifest file intentionally excludes every other file. Repack its
            // normalized manifest with just the external catalog used by the MSIX signer.
            val payload = Files.createDirectories(work.resolve("catalog-package"))
            ZipFile(packed.toFile()).use { zip ->
                zip.getInputStream(zip.getEntry("AppxManifest.xml")).use { Files.copy(it, payload.resolve("AppxManifest.xml")) }
            }
            val catalog = payload.resolve("CodeIntegrityExternal.cat")
            run(listOf("create-external-catalog", external.toString(), "--recursive", "--output", catalog.toString()),
                "catalog the external runtime")
            require(Files.size(catalog) > 0) { "WinApp generated an empty external catalog." }
            work.resolve("trusted.msix").also { output ->
                run(listOf("tool", "makeappx", "pack", "/o", "/nv", "/d", payload.toString(), "/p", output.toString()),
                    "package the sparse identity and external catalog")
            }
        } else packed
    }
}
