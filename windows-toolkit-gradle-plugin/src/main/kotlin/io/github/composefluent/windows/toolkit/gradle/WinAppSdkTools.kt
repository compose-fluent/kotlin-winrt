package io.github.composefluent.windows.toolkit.gradle

import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.logging.Logger
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile

/** The WinApp restore workspace and CLI used to execute its pinned SDK tools. */
abstract class WinAppSdkTools {
    @get:Input
    abstract val executable: Property<String>

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val restoreLockFiles: ConfigurableFileCollection

    @get:Internal
    abstract val cliCacheDirectory: DirectoryProperty

    @get:Input
    abstract val offline: Property<Boolean>

    init {
        executable.convention("winapp")
        offline.convention(false)
    }

    internal fun resolve(toolName: String, logger: Logger): RestoredWinAppSdkTools? {
        val lockPath = restoreLockFiles.files.singleOrNull { it.isFile }?.toPath() ?: return null
        val workspace = lockPath.parent.parent
        if (!workspace.resolve("winapp.yaml").isRegularFile()) return null

        val lock = WinAppRestoreLockfileReader.read(lockPath)
        val buildTools = lock.packages.singleOrNull { it.name.equals("Microsoft.Windows.SDK.BuildTools", ignoreCase = true) }
            ?: return null
        val packageRoot = lock.packageRoot(lockPath, buildTools)
        // A missing tool would make winapp attempt acquisition. The installed SDK
        // path also supports builds that predate the WinApp tooling restore.
        val tool = findSdkTool(packageRoot, toolName) ?: return null

        if (!cliCacheDirectory.isPresent) return null
        return RestoredWinAppSdkTools(
            cli = cliSupport(logger),
            workspace = workspace,
            nugetCacheDirectory = checkNotNull(lock.nugetCacheDirectory),
            toolExecutable = tool,
        )
    }

    internal fun trustedLaunchSigner(workspace: Path, logger: Logger): RestoredWinAppSdkTools {
        // Earlier SignTool versions return success without merging CodeIntegrityExternal.cat.
        val lock = restoreLockFiles.files.singleOrNull { it.isFile }?.let { WinAppRestoreLockfileReader.read(it.toPath()) }
        val cache = lock?.nugetCacheDirectory ?: System.getenv("NUGET_PACKAGES")?.takeIf(String::isNotBlank)?.let(Path::of)
            ?: Path.of(System.getProperty("user.home"), ".nuget", "packages")
        val pin = WinAppPackagePin("Microsoft.Windows.SDK.BuildTools", "10.0.28000.2705")
        val tool = findSdkTool(cache.resolve(pin.name.lowercase()).resolve(pin.version), "signtool")
        require(tool != null || !offline.get()) {
            "Trusted Launch signing requires ${pin.name} ${pin.version} in $cache. Run once without --offline or configure signToolExecutable."
        }
        Files.createDirectories(workspace)
        GradleFileOperations.writeStringIfChanged(workspace.resolve("winapp.yaml"), renderWinAppConfiguration(listOf(pin)))
        return RestoredWinAppSdkTools(cliSupport(logger), workspace, cache, tool)
    }

    private fun findSdkTool(packageRoot: Path, name: String): Path? {
        val bin = packageRoot.resolve("bin")
        if (!bin.isDirectory()) return null
        val architecture = winAppCliHostRuntimeIdentifier().removePrefix("win-")
        return Files.list(bin).use { versions ->
            versions.sorted(Comparator.reverseOrder()).map { it.resolve(architecture).resolve("$name.exe") }
                .filter { it.isRegularFile() }.findFirst().orElse(null)
        }
    }

    internal fun cliSupport(logger: Logger): WinAppCliSupport = WinAppCliSupport(
        configuredExecutable = executable.get(),
        cliVersion = WinAppCliDefaults.VERSION,
        packageSha512 = WinAppCliDefaults.PACKAGE_SHA512,
        cliCacheDirectory = cliCacheDirectory.get().asFile.toPath(),
        offline = offline.get(),
        logger = logger,
    )
}

internal class RestoredWinAppSdkTools(
    private val cli: WinAppCliSupport,
    private val workspace: Path,
    private val nugetCacheDirectory: Path,
    val toolExecutable: Path?,
) {
    fun run(arguments: List<String>, description: String, sensitiveValue: String = "") {
        cli.run(
            arguments = arguments + "--quiet",
            workingDirectory = workspace,
            environment = mapOf("NUGET_PACKAGES" to nugetCacheDirectory.toString()),
            description = description,
            sensitiveValue = sensitiveValue,
        )
    }
}
