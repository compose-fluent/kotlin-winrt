package io.github.composefluent.windows.toolkit.gradle

import org.gradle.api.DefaultTask
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.FileSystemOperations
import org.gradle.api.provider.Property
import org.gradle.api.tasks.*
import org.gradle.work.DisableCachingByDefault
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import javax.inject.Inject

@DisableCachingByDefault(because = "The development identity belongs to this checkout and variant.")
abstract class PrepareWinAppDebugIdentityTask @Inject constructor(private val files: FileSystemOperations) : DefaultTask() {
    @get:InputDirectory @get:PathSensitive(PathSensitivity.RELATIVE) abstract val runtimeLayout: DirectoryProperty
    @get:InputDirectory @get:PathSensitive(PathSensitivity.RELATIVE) abstract val identityLayout: DirectoryProperty
    @get:Input abstract val executableName: Property<String>
    @get:Input abstract val applicationModel: Property<WindowsApplicationModel>
    @get:Nested abstract val winAppCli: WinAppSdkTools
    @get:OutputDirectory abstract val outputDirectory: DirectoryProperty

    @TaskAction fun prepare() {
        require(applicationModel.get() == WindowsApplicationModel.Desktop) { "A debug identity requires a desktop launcher." }
        val output = outputDirectory.get().asFile.toPath().toAbsolutePath().normalize()
        val runtime = runtimeLayout.get().asFile.toPath().toAbsolutePath().normalize()
        val identity = identityLayout.get().asFile.toPath().toAbsolutePath().normalize()
        for (source in listOf(runtime, identity)) require(!source.startsWith(output) && !output.startsWith(source))
        val exe = executableName.get()
        require(java.nio.file.Path.of(exe).fileName.toString() == exe && Files.isRegularFile(runtime.resolve(exe)))
        val work = Files.createTempDirectory(Files.createDirectories(output.parent), ".winapp-debug-")
        val next = Files.createDirectory(work.resolve("prepared"))
        val previous = work.resolve("previous")
        try {
            val external = next.resolve("external")
            files.copy { it.from(runtime); it.into(external) }
            val manifest = Files.copy(identity.resolve("AppxManifest.xml"), external.resolve("AppxManifest.xml"), StandardCopyOption.REPLACE_EXISTING)
            // Isolate WinApp's .winapp/debug cleanup from the module's restore workspace.
            val local = Files.createDirectory(next.resolve(".winapp"))
            val lock = winAppCli.restoreLockFiles.files.singleOrNull { it.isFile }?.toPath()
            if (lock != null) Files.copy(lock, local.resolve("winmds.lock.json"))
            val cli = winAppCli.cliSupport(logger)
            val env = winAppWorkspaceEnvironment(next)
            cli.run(listOf("create-debug-identity", external.resolve(exe).toString(), "--manifest", manifest.toString(),
                "--no-install", "--keep-identity"), next, env, "prepare the desktop debug identity")
            val sparse = local.resolve("debug/appxmanifest.xml")
            check(Files.isRegularFile(sparse)) { "WinApp did not generate the debug registration manifest." }
            val sidecar = external.resolve("$exe.manifest")
            if (Files.isRegularFile(sidecar)) cli.run(listOf("embed-identity", sidecar.toString(), "--manifest", sparse.toString()),
                next, env, "embed the debug identity in the launcher sidecar")
            // WinApp indexes only manifest images. Restore the variant's full, identity-matched XAML and string index.
            val pri = identity.resolve("resources.pri")
            if (Files.isRegularFile(pri)) Files.copy(pri, external.resolve("resources.pri"), StandardCopyOption.REPLACE_EXISTING)
            if (Files.exists(output)) Files.move(output, previous)
            try { Files.move(next, output) }
            catch (failure: Exception) {
                if (Files.exists(previous)) Files.move(previous, output)
                throw failure
            }
            logger.lifecycle("Debug launcher: ${output.resolve("external").resolve(exe)}")
        } finally {
            if (Files.exists(output) || !Files.exists(previous)) GradleFileOperations.deleteDirectory(work)
        }
    }
}
