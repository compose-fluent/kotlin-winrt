@file:OptIn(io.github.composefluent.winrt.runtime.InternalWinRTApi::class)

package io.github.composefluent.windows.toolkit.gradle

import io.github.composefluent.winrt.runtime.WinUIXamlHotReloadProtocol
import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.MapProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputDirectory
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.Optional
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.api.tasks.options.Option
import org.gradle.work.DisableCachingByDefault
import org.gradle.process.ExecOperations
import java.io.File
import java.io.FileOutputStream
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import io.github.composefluent.winrt.ide.model.WinRTPreparedLaunch
import javax.inject.Inject

@DisableCachingByDefault(because = "Runs an application against the local Windows environment")
abstract class RunWinAppHostTask @Inject constructor(
    private val execOperations: ExecOperations,
    private val fileSystem: org.gradle.api.file.FileSystemOperations,
) : DefaultTask() {
    @get:Internal
    val deployedExecutable = project.layout.file(
        deploymentDirectory.zip(restartSlot) { directory, slot ->
            WinRTPreparedLaunch.deployment(directory.asFile.toPath(), slot).toFile()
        }.zip(hostExecutable) { directory, executable -> directory.resolve(executable.asFile.name) },
    ).orElse(hostExecutable)

    init {
        restartSlot.convention(project.providers.environmentVariable(WinRTPreparedLaunch.SLOT_ENVIRONMENT).orElse(""))
        args.convention(emptyList())
        jvmArgs.convention(emptyList())
        environmentVariables.convention(emptyMap())
        devTools.convention(WinAppDevToolsMode.Off)
        winAppCliExecutable.convention("winapp")
        winAppCliOffline.convention(false)
        devToolsSourceRoot.convention(project.layout.projectDirectory)
        supportsXamlHotReload.convention(false)
        supportsXamlPreview.convention(supportsXamlHotReload)
        sdkPreview.convention(false)
        detach.convention(project.providers.environmentVariable("KOTLIN_WINRT_RELEASE_BUILD_LOCK").map { it == "1" }.orElse(false))
        noLaunch.convention(project.providers.environmentVariable("KOTLIN_WINRT_REGISTER_ONLY").map { it == "1" }.orElse(false))
        previewHostExecutable.convention(deployedExecutable)
        // Launching is a side effect, just like RunWinAppPackageTask. An unchanged
        // executable (or an existing output log) must never suppress a new run.
        outputs.upToDateWhen { false }
        designPreview.convention(project.providers.environmentVariable(io.github.composefluent.winrt.runtime.WinUIXamlHotReloadProtocol.PREVIEW_ENVIRONMENT).map { it == "1" }.orElse(false))
    }

    @get:Input abstract val restartSlot: org.gradle.api.provider.Property<String>

    @get:InputFile
    @get:PathSensitive(PathSensitivity.ABSOLUTE)
    abstract val hostExecutable: RegularFileProperty

    @get:InputDirectory
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val workingDirectory: DirectoryProperty

    @get:Input
    abstract val args: ListProperty<String>

    @Option(option = "args", description = "Application arguments")
    fun applicationArgs(value: String) {
        args.set(org.apache.tools.ant.types.Commandline.translateCommandline(value).toList())
    }

    @get:Input
    abstract val jvmArgs: ListProperty<String>

    @get:Input
    abstract val environmentVariables: MapProperty<String, String>

    @get:Input
    abstract val devTools: Property<WinAppDevToolsMode>

    @Option(option = "devtools", description = "Attach WinApp DevTools to the host: on, headless, or off.")
    fun selectDevTools(value: String) {
        devTools.set(parseWinAppDevToolsMode(value))
    }

    @get:Input @get:Optional
    @get:Option(option = "profile-directory", description = "Record WinUI performance for the launched PID to an empty directory.")
    abstract val profileDirectory: Property<String>

    @get:Input @get:Optional
    @get:Option(option = "profile-duration-sec", description = "Recording duration in seconds (1–300).")
    abstract val profileDurationSeconds: Property<Int>

    @get:Input @get:Optional
    @get:Option(option = "profile-max-size-mib", description = "Maximum trace size in MiB (1–1024).")
    abstract val profileMaxSizeMiB: Property<Int>

    @get:Input abstract val winAppCliExecutable: Property<String>
    @get:Input abstract val winAppCliOffline: Property<Boolean>
    @get:Internal abstract val winAppCliCacheDirectory: DirectoryProperty
    @get:Internal abstract val devToolsSourceRoot: DirectoryProperty

    @get:Input
    @get:Optional
    @get:Option(option = "hot-reload-directory", description = "Absolute directory for the Kotlin XAML Hot Reload session.")
    abstract val developmentSessionDirectory: Property<String>

    /** Configuration fact exported to the IDE; the runtime still requires an explicit development session. */
    @get:Internal
    abstract val supportsXamlHotReload: org.gradle.api.provider.Property<Boolean>

    @get:Internal
    abstract val supportsXamlPreview: org.gradle.api.provider.Property<Boolean>

    @get:Internal
    abstract val nativeCompilerHome: org.gradle.api.provider.Property<String>

    @get:Internal
    val nativeDebugDirectory = project.providers.environmentVariable(NATIVE_DEBUG_DIRECTORY)

    @get:Internal
    abstract val sdkPreview: org.gradle.api.provider.Property<Boolean>

    @get:Internal
    abstract val designPreview: org.gradle.api.provider.Property<Boolean>

    /** Separate the running Native payload from linker/staging outputs. Rebuilds
     * may update staging while the previous development process remains alive. */
    @get:Internal abstract val deploymentDirectory: DirectoryProperty
    @get:Internal abstract val previewBuildInputs: org.gradle.api.file.ConfigurableFileCollection
    @get:Internal abstract val developmentBuildTask: org.gradle.api.provider.Property<String>
    @get:Internal abstract val previewHostExecutable: RegularFileProperty
    @get:Input
    @get:Option(option = "detach", description = "Launch the application and return without waiting for it to exit.")
    abstract val detach: Property<Boolean>
    @get:Input
    @get:Option(option = "no-launch", description = "Prepare the isolated development payload without launching it")
    abstract val noLaunch: org.gradle.api.provider.Property<Boolean>

    @get:Optional
    @get:OutputFile
    abstract val outputLog: RegularFileProperty

    @TaskAction
    fun run() {
        deploymentDirectory.orNull?.asFile?.let { destination ->
            val source = workingDirectory.get().asFile.toPath().toAbsolutePath().normalize()
            val target = WinRTPreparedLaunch.deployment(destination.toPath(), restartSlot.get())
            require(restartSlot.get().isEmpty() || noLaunch.get() && nativeCompilerHome.orNull?.isNotBlank() == true) {
                "Prepared restart payloads require an isolated Native no-launch task."
            }
            require(!target.startsWith(source) && !source.startsWith(target)) {
                "The development deployment must be separate from the staging directory."
            }
            fileSystem.sync { it.from(source); it.into(target) }
            if (nativeCompilerHome.orNull?.isNotBlank() == true && previewBuildInputs.files.isNotEmpty()) {
                io.github.composefluent.winrt.ide.model.WinRTPreviewBuildInputs.write(
                    target.parent.resolve(io.github.composefluent.winrt.ide.model.WinRTPreviewBuildInputs.FILE_NAME),
                    previewBuildInputs.files.map { it.toPath() })
            }
        }
        if (nativeCompilerHome.orNull.isNullOrBlank() && supportsXamlHotReload.get()) {
            check(deploymentDirectory.isPresent) { "JVM development requires an isolated runtime deployment." }
            stampWinUIXamlDevelopmentRuntime(runtimeDirectory().toPath(), true)
        }
        if (nativeCompilerHome.orNull?.isNotBlank() == true && deploymentDirectory.isPresent) {
            // Keep the exact resolved launch contract for a failed-replacement rollback.
            val environment = mutableMapOf<String, String>().also(::configureEnvironment)
            WinRTPreparedLaunch(deployedExecutable.get().asFile.absolutePath, applicationArguments(), environment)
                .write(runtimeDirectory().toPath().resolve(WinRTPreparedLaunch.FILE_NAME))
        }
        val inspectorMode = devTools.get()
        val nativeDebug = !nativeCompilerHome.orNull.isNullOrBlank() && !nativeDebugDirectory.orNull.isNullOrBlank()
        val recording = profileDirectory.orNull?.let {
            require(it.isNotBlank()) { "Specify a directory for the recording." }
            devToolsSourceRoot.get().asFile.toPath().resolve(it).normalize()
        }
        require(recording != null || !profileDurationSeconds.isPresent && !profileMaxSizeMiB.isPresent) {
            "Set --profile-directory before selecting a recording duration or size."
        }
        require(recording == null || !noLaunch.get() && !designPreview.get() && !nativeDebug && inspectorMode == WinAppDevToolsMode.Off) {
            "A performance recording requires an application launch with --devtools=off."
        }
        require(profileDurationSeconds.orNull?.let { it in 1..300 } != false) { "Recording duration must be 1–300 seconds." }
        require(profileMaxSizeMiB.orNull?.let { it in 1..1024 } != false) { "Trace size must be 1–1024 MiB." }
        if (noLaunch.get()) return
        if (recording != null || inspectorMode != WinAppDevToolsMode.Off && !designPreview.get() && !nativeDebug) {
            launchWithWinApp(inspectorMode, recording)
            return
        }
        if (detach.get() && nativeDebugDirectory.orNull.isNullOrBlank()) {
            val log = outputLog.orNull?.asFile ?: temporaryDir.resolve("application.log")
            startHost(log).outputStream.close()
            logger.lifecycle("Development application started; output: ${log.absolutePath}")
            return
        }
        val logFile = outputLog.orNull?.asFile
        if (logFile != null) {
            logFile.parentFile.mkdirs()
            FileOutputStream(logFile).use { output ->
                execHost {
                    standardOutput = output
                    errorOutput = output
                }
            }
        } else {
            execHost()
        }
    }

    private fun runtimeDirectory() = deploymentDirectory.orNull?.asFile?.let {
        WinRTPreparedLaunch.deployment(it.toPath(), restartSlot.get()).toFile()
    } ?: workingDirectory.get().asFile

    private fun applicationArguments(): List<String> {
        val applicationArguments = args.get().toMutableList()
        if (designPreview.get()) {
            check(supportsXamlPreview.get()) { "The XAML preview host requires a supported WinUI development launch." }
            applicationArguments += WinUIXamlHotReloadProtocol.PREVIEW_ARGUMENT
        }
        return applicationArguments
    }

    private fun configureEnvironment(environment: MutableMap<String, String>) {
        val configured = environmentVariables.get()
        environment.putAll(configured)
        if (devTools.get() != WinAppDevToolsMode.Off) {
            // XAML records source locations while it creates controls, before the CLI can attach.
            environment["ENABLE_XAML_DIAGNOSTICS_SOURCE_INFO"] = "1"
            environment["WINAPP_DEVTOOLS_SOURCE_ROOT"] = devToolsSourceRoot.get().asFile.absolutePath
        }
        if (supportsXamlHotReload.get() && !noLaunch.get()) {
            developmentSessionDirectory.orNull?.takeIf(String::isNotBlank)?.let { directory ->
                environment[WinUIXamlHotReloadProtocol.SESSION_DIRECTORY] = normalizeWinAppHotReloadDirectory(directory)
            }
        }
        if (deploymentDirectory.isPresent) environment["KOTLIN_WINRT_RUNTIME_ASSETS_ROOT"] = runtimeDirectory().absolutePath
        val options = jvmArgs.get()
        if (options.isNotEmpty()) environment["KOTLIN_WINRT_JVM_OPTIONS"] = options.joinToString(";")
        else if (!configured.containsKey("KOTLIN_WINRT_JVM_OPTIONS")) environment.remove("KOTLIN_WINRT_JVM_OPTIONS")
    }

    private fun startHost(log: File?): Process =
        ProcessBuilder(listOf(deployedExecutable.get().asFile.absolutePath) + applicationArguments())
            .directory(runtimeDirectory()).redirectErrorStream(true)
            .apply {
                configureEnvironment(environment())
                if (log != null) {
                    log.parentFile.mkdirs()
                    redirectOutput(log)
                }
            }.start()

    private fun launchWithWinApp(mode: WinAppDevToolsMode, recording: java.nio.file.Path?) {
        val cli = WinAppCliSupport(
            configuredExecutable = winAppCliExecutable.get(),
            cliVersion = WinAppCliDefaults.VERSION,
            packageSha512 = WinAppCliDefaults.PACKAGE_SHA512,
            cliCacheDirectory = winAppCliCacheDirectory.get().asFile.toPath(),
            offline = winAppCliOffline.get(),
            logger = logger,
        )
        val resolved = cli.resolve()
        val log = outputLog.orNull?.asFile ?: if (detach.get()) temporaryDir.resolve("application.log") else null
        val process = startHost(log)
        try {
            process.outputStream.close()
            if (log != null) logger.lifecycle("Development application output: ${log.absolutePath}")
            val outputReader = if (log == null) Thread.ofVirtual().start {
                process.inputStream.bufferedReader().useLines { lines -> lines.forEach { logger.lifecycle(it) } }
            } else null
            val sourceRoot = devToolsSourceRoot.get().asFile.toPath()
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(45)
            val pid = process.pid()
            while (process.isAlive) {
                val candidates = cli.run(
                    arguments = listOf("devtools", "list", "--include-available", "--json"),
                    workingDirectory = sourceRoot,
                    description = "find the launched WinUI application",
                    logOutput = false,
                ).output
                if (Json.parseToJsonElement(candidates).jsonObject.getValue("apps").jsonArray.any {
                    it.jsonObject["processId"]?.jsonPrimitive?.longOrNull == pid
                }) break
                if (System.nanoTime() >= deadline) {
                    throw GradleException("DevTools did not find a WinUI 3 application in PID $pid.")
                }
                process.waitFor(300, TimeUnit.MILLISECONDS)
            }
            if (!process.isAlive) {
                throw GradleException("The application exited with code ${process.exitValue()} before DevTools could attach.")
            }
            if (recording != null) {
                val arguments = buildList {
                    addAll(listOf("perf", "start", "--app", pid.toString(), "--output", recording.toString(), "--json"))
                    profileDurationSeconds.orNull?.let { addAll(listOf("--duration-sec", it.toString())) }
                    profileMaxSizeMiB.orNull?.let { addAll(listOf("--max-size-mib", it.toString())) }
                }
                val capture = cli.run(arguments, workingDirectory = sourceRoot, description = "record WinUI PID $pid")
                logger.lifecycle(capture.output.trim())
            } else {
                val attachArguments = listOf("devtools", "attach", "--pid", pid.toString(), "--source-root", sourceRoot.toString())
                cli.run(
                    arguments = if (mode == WinAppDevToolsMode.On) attachArguments + "--overlay" else attachArguments,
                    workingDirectory = sourceRoot,
                    description = "attach DevTools to PID $pid",
                )
                logger.lifecycle("WinApp DevTools attached to PID $pid. CLI: ${resolved.command}")
            }
            if (!detach.get()) {
                val exitCode = process.waitFor()
                outputReader?.join(TimeUnit.SECONDS.toMillis(1))
                if (exitCode != 0) throw GradleException("The application exited with code $exitCode.")
            }
        } catch (error: Exception) {
            process.destroyForcibly()
            throw error
        }
    }

    private fun execHost(configureOutput: org.gradle.process.ExecSpec.() -> Unit = {}) {
        val applicationArguments = applicationArguments()
        val debugDirectory = nativeDebugDirectory.orNull?.takeIf { nativeCompilerHome.orNull?.isNotBlank() == true }
        val debugScript = if (debugDirectory == null) null else temporaryDir.toPath().resolve("native-debug.ps1").also { script ->
            Files.writeString(script, nativeDebugLauncherScript)
            Files.writeString(temporaryDir.toPath().resolve("native-debug.json"), buildJsonObject {
                put("executable", deployedExecutable.get().asFile.absolutePath)
                put("directory", runtimeDirectory().absolutePath)
                put("debugDirectory", debugDirectory)
                put("arguments", JsonArray(applicationArguments.map(::JsonPrimitive)))
            }.toString())
        }
        execOperations.exec { spec ->
            spec.executable = if (debugScript == null) deployedExecutable.get().asFile.absolutePath else "powershell.exe"
            spec.workingDir = runtimeDirectory()
            if (debugScript == null) spec.args(applicationArguments)
            else spec.args("-NoProfile", "-ExecutionPolicy", "Bypass", "-File", debugScript.toString(),
                "-Configuration", temporaryDir.toPath().resolve("native-debug.json").toString())
            val environment = spec.environment.mapValues { it.value.toString() }.toMutableMap()
            configureEnvironment(environment)
            spec.setEnvironment(environment)
            spec.configureOutput()
        }
    }
}
