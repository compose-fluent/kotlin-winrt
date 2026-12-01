@file:OptIn(io.github.composefluent.winrt.runtime.InternalWinRTApi::class)

package io.github.composefluent.windows.toolkit.gradle

import io.github.composefluent.winrt.runtime.WinUIXamlHotReloadProtocol
import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputDirectory
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.Optional
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.api.tasks.options.Option
import org.gradle.process.ExecOperations
import org.gradle.work.DisableCachingByDefault
import javax.inject.Inject
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.ByteArrayOutputStream

/** Package-aware development launch, corresponding to CsWinRT's MsixPackage launch profiles. */
@DisableCachingByDefault(because = "Registers and launches a development package in the local Windows user profile.")
abstract class RunWinAppPackageTask @Inject constructor(
    private val execOperations: ExecOperations,
) : DefaultTask() {
    @get:Input abstract val applicationModel: Property<WindowsApplicationModel>
    @get:Input abstract val powerShellExecutable: Property<String>
    @get:InputFiles
    @get:Optional
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val dependencyPackageFiles: ConfigurableFileCollection

    @get:InputFiles
    @get:Optional
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val dependencyLockFiles: ConfigurableFileCollection

    /** Resolved Native libraries and compiler/toolkit artifacts, including external files. */
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.ABSOLUTE)
    abstract val previewBuildInputs: ConfigurableFileCollection

    @get:Input abstract val dependencyPackageSpecs: ListProperty<String>
    @get:Input abstract val runtimeIdentifier: Property<String>
    @get:InputDirectory
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val packageDirectory: DirectoryProperty

    @get:OutputDirectory
    abstract val deploymentDirectory: DirectoryProperty

    @get:Input
    abstract val packageType: Property<String>

    @get:Input
    abstract val selfContained: Property<Boolean>

    @get:Input
    abstract val applicationVariant: Property<String>

    /** Builds staging inputs without replacing the running deployment. */
    @get:Internal
    abstract val developmentBuildTask: Property<String>

    @get:Internal
    abstract val nativeCompilerHome: Property<String>

    @get:Internal
    val nativeDebugDirectory = project.providers.environmentVariable(NATIVE_DEBUG_DIRECTORY)

    @get:Input
    @get:Option(option = "args", description = "Windows command line to pass to the packaged application.")
    abstract val args: Property<String>

    @get:Input
    @get:Option(option = "detach", description = "Launch the packaged app and return without waiting for it to exit.")
    abstract val detach: Property<Boolean>

    @get:Input
    @get:Option(option = "debug-output", description = "Capture native debug output and exceptions through the package launcher.")
    abstract val debugOutput: Property<Boolean>

    @get:Input
    @get:Option(option = "unique-identity", description = "Give this development layout its own package identity.")
    abstract val uniqueIdentity: Property<Boolean>

    @get:Input
    @get:Option(option = "clean", description = "Clear this development package's application data before launch.")
    abstract val clean: Property<Boolean>

    @get:Input
    @get:Option(option = "unregister-on-exit", description = "Unregister the development package when the application exits.")
    abstract val unregisterOnExit: Property<Boolean>

    @get:Input
    @get:Option(option = "symbols", description = "Resolve native symbols during --debug-output capture.")
    abstract val symbols: Property<Boolean>

    @get:Input
    @get:Option(option = "json", description = "Request the WinApp CLI JSON launch result.")
    abstract val json: Property<Boolean>

    @get:Input
    @get:Option(option = "with-alias", description = "Launch through the package's execution alias.")
    abstract val withAlias: Property<Boolean>

    @get:Input
    @get:Option(option = "without-alias", description = "Launch through package activation.")
    abstract val withoutAlias: Property<Boolean>

    @get:Input
    @get:Option(option = "on", description = "Execution target (local or sandbox).")
    abstract val executionTarget: Property<String>

    @get:Input
    @get:Optional
    @get:Option(option = "expect-sandbox", description = "Use the specified running Windows Sandbox instance.")
    abstract val expectedSandbox: Property<String>

    @get:Input
    @get:Optional
    @get:Option(option = "profile-directory", description = "Record WinUI performance to an empty directory.")
    abstract val profileDirectory: Property<String>

    @get:Input
    @get:Optional
    @get:Option(option = "profile-mode", description = "WinUI recording mode (attach or elevated).")
    abstract val profileMode: Property<String>

    @get:Input
    @get:Optional
    @get:Option(option = "profile-duration-sec", description = "Limit the WinUI performance recording duration in seconds.")
    abstract val profileDurationSeconds: Property<Int>

    @get:Input
    @get:Optional
    @get:Option(option = "profile-max-size-mib", description = "Limit the raw WinUI performance trace size in MiB.")
    abstract val profileMaxSizeMiB: Property<Int>

    @get:Input
    abstract val devTools: Property<WinAppDevToolsMode>

    @Option(option = "devtools", description = "Enable WinApp DevTools for the launch: on, headless, or off.")
    fun selectDevTools(value: String) {
        devTools.set(parseWinAppDevToolsMode(value))
    }

    @get:Input
    @get:Option(option = "no-launch", description = "Register the development package without launching it.")
    abstract val noLaunch: Property<Boolean>

    @get:Input
    abstract val winAppCliExecutable: Property<String>

    @get:Input
    abstract val winAppCliVersion: Property<String>

    @get:Input
    abstract val winAppCliPackageSha512: Property<String>

    @get:Internal
    abstract val winAppCliCacheDirectory: DirectoryProperty

    @get:Internal
    abstract val winAppWorkspace: DirectoryProperty

    @get:Input
    abstract val offline: Property<Boolean>

    @get:Input
    @get:Optional
    @get:Option(option = "hot-reload-directory", description = "Absolute directory for the Kotlin XAML Hot Reload session.")
    abstract val developmentSessionDirectory: Property<String>

    @get:Internal
    abstract val supportsXamlHotReload: Property<Boolean>

    @get:Internal
    abstract val supportsXamlPreview: org.gradle.api.provider.Property<Boolean>

    @get:Internal abstract val sdkPreview: Property<Boolean>

    /** Configuration-only IDE hint; Auto deployment is resolved when the run executes. */
    @get:Internal
    abstract val supportsDevelopmentRun: Property<Boolean>

    @get:Internal
    abstract val designPreview: Property<Boolean>

    @get:Internal abstract val designPreviewTheme: Property<String>

    /** Actual deployed executable, rather than the pre-registration input layout. */
    @get:Internal
    abstract val hostExecutable: org.gradle.api.file.RegularFileProperty
    @get:Internal abstract val previewHostExecutable: org.gradle.api.file.RegularFileProperty

    private val projectDirectory = project.layout.projectDirectory.asFile

    init {
        applicationModel.convention(WindowsApplicationModel.Desktop)
        powerShellExecutable.convention("powershell.exe")
        dependencyPackageSpecs.convention(emptyList())
        runtimeIdentifier.convention(currentWindowsRuntimeIdentifier())
        packageType.convention(WindowsPackageType.Packaged.name)
        selfContained.convention(false)
        applicationVariant.convention("default")
        args.convention("")
        detach.convention(project.providers.environmentVariable("KOTLIN_WINRT_RELEASE_BUILD_LOCK")
            .map { it == "1" }.orElse(false))
        debugOutput.convention(false)
        uniqueIdentity.convention(false)
        clean.convention(false)
        unregisterOnExit.convention(false)
        symbols.convention(false)
        json.convention(false)
        withAlias.convention(false)
        withoutAlias.convention(false)
        executionTarget.convention("local")
        devTools.convention(WinAppDevToolsMode.Off)
        // Android Studio replaces BuildLauncher.forTasks after Gradle's task-option
        // setup. Carry registration intent through the session environment too.
        noLaunch.convention(project.providers.environmentVariable("KOTLIN_WINRT_REGISTER_ONLY")
            .map { it == "1" }.orElse(false))
        winAppCliExecutable.convention("winapp")
        winAppCliVersion.convention(WinAppCliDefaults.VERSION)
        winAppCliPackageSha512.convention(WinAppCliDefaults.PACKAGE_SHA512)
        offline.convention(false)
        developmentSessionDirectory.convention(project.providers.environmentVariable(WinUIXamlHotReloadProtocol.SESSION_DIRECTORY))
        supportsXamlHotReload.convention(false)
        supportsXamlPreview.convention(supportsXamlHotReload)
        sdkPreview.convention(false)
        supportsDevelopmentRun.convention(packageType.zip(selfContained) { type, bundled ->
            type == WindowsPackageType.Packaged.name && !bundled
        })
        designPreview.convention(project.providers.environmentVariable(WinUIXamlHotReloadProtocol.PREVIEW_ENVIRONMENT).map { it == "1" }.orElse(false))
        designPreviewTheme.convention(project.providers.environmentVariable(WinUIXamlHotReloadProtocol.PREVIEW_THEME_ENVIRONMENT)
            .map { theme -> require(theme in setOf("Default", "Light", "Dark")); theme }.orElse("Default"))
        previewHostExecutable.convention(hostExecutable)
        outputs.upToDateWhen { false }
    }

    private fun installedFrameworks(): List<AppxManifestPackageSupport.PackageDependency> {
        val output = ByteArrayOutputStream()
        execOperations.exec { spec ->
            spec.commandLine(powerShellExecutable.get(), "-NoProfile", "-Command", """
                ${'$'}ErrorActionPreference = 'Stop'
                [Console]::OutputEncoding = [Text.UTF8Encoding]::new(${'$'}false)
                Get-AppxPackage -PackageTypeFilter Framework | ForEach-Object {
                    @{ name=${'$'}_.Name; publisher=${'$'}_.Publisher;
                       version=${'$'}_.Version.ToString(); architecture=${'$'}_.Architecture.ToString() }
                } | ConvertTo-Json -Compress
            """.trimIndent())
            spec.standardOutput = output
        }
        val text = output.toString(Charsets.UTF_8).trim()
        if (text.isEmpty()) return emptyList()
        val json = Json.parseToJsonElement(text)
        val entries = if (json is JsonArray) json.toList() else listOf(json)
        return entries.map { entry ->
            val item = entry.jsonObject
            AppxManifestPackageSupport.PackageDependency(
                name = item.getValue("name").jsonPrimitive.content,
                version = item.getValue("version").jsonPrimitive.content,
                publisher = item.getValue("publisher").jsonPrimitive.content,
                processorArchitecture = item.getValue("architecture").jsonPrimitive.content,
            )
        }
    }

    @TaskAction
    fun run() {
        if (!isWindowsHost()) {
            throw GradleException("Packaged application development runs require Windows.")
        }
        if (packageType.get() != WindowsPackageType.Packaged.name) {
            throw GradleException(
                "Configure windows.application { packageType = WindowsPackageType.Packaged } " +
                    "before running a packaged application.",
            )
        }
        // WinApp CLI's packaged folder run uses framework dependencies.
        if (selfContained.get()) {
            throw GradleException(
                "WinApp CLI packaged development runs do not support self-contained Windows App SDK deployment. " +
                    "Use windows.application { windowsAppSdkDeployment = WindowsAppSdkDeployment.FrameworkDependent } " +
                    "for development runs, " +
                    "or install and activate the self-contained MSIX.",
            )
        }
        val desktop = applicationModel.get() == WindowsApplicationModel.Desktop
        val target = executionTarget.get().lowercase()
        require(target in setOf("local", "sandbox")) { "Choose local or sandbox for --on." }
        val sandbox = target == "sandbox"
        val profile = profileDirectory.orNull?.let { directory ->
            require(directory.isNotBlank()) { "--profile-directory requires a recording directory." }
            projectDirectory.resolve(directory).toPath().normalize()
        }
        val nativeDebug = nativeDebugDirectory.orNull?.takeIf { nativeCompilerHome.orNull?.isNotBlank() == true && !noLaunch.get() }
        val inspectorMode = devTools.get().takeUnless { noLaunch.get() || designPreview.get() }
            ?: WinAppDevToolsMode.Off
        require(desktop || inspectorMode == WinAppDevToolsMode.Off &&
            !sandbox && !uniqueIdentity.get() && !clean.get() && !unregisterOnExit.get() &&
            !symbols.get() && !json.get() && !withAlias.get() && !withoutAlias.get() && profile == null) {
            "These WinApp CLI launch options require a desktop packaged application."
        }
        require(!expectedSandbox.isPresent || sandbox) { "--expect-sandbox requires --on=sandbox." }
        require(!sandbox || !designPreview.get() && nativeDebug == null && inspectorMode == WinAppDevToolsMode.Off && profile == null) {
            "Packaged folder runs in Sandbox support UI Automation. Use a local launch for XAML preview, DevTools, Native IDE debugging, or profiling."
        }
        require(profile != null || !profileMode.isPresent && !profileDurationSeconds.isPresent && !profileMaxSizeMiB.isPresent) {
            "Set --profile-directory before selecting the recording mode, duration, or size."
        }
        require(profile == null || !noLaunch.get() && !designPreview.get() && nativeDebug == null && inspectorMode == WinAppDevToolsMode.Off) {
            "Use --profile-directory with an application launch and --devtools=off."
        }
        require(!unregisterOnExit.get() || !noLaunch.get() && nativeDebug == null && !detach.get()) {
            "--unregister-on-exit requires a launch that waits for the application to exit."
        }
        require(!symbols.get() || debugOutput.get() && !noLaunch.get() && nativeDebug == null) {
            "--symbols requires --debug-output on a WinApp launch."
        }
        require(!withAlias.get() && !withoutAlias.get() || !noLaunch.get() && nativeDebug == null) {
            "Execution alias options require a WinApp launch."
        }
        var input = packageDirectory.get().asFile.toPath().toAbsolutePath().normalize()
        val output = deploymentDirectory.get().asFile.toPath().toAbsolutePath().normalize()
        if (output.startsWith(input) || input.startsWith(output)) {
            throw GradleException("Packaged run deployment directory must be separate from its build input: $output and $input.")
        }
        if (desktop && !sandbox && nativeCompilerHome.orNull.isNullOrBlank() && supportsXamlHotReload.get()) {
            val developmentInput = temporaryDir.toPath().resolve("development-input")
            GradleFileOperations.cleanDirectory(developmentInput)
            Files.walk(input).use { files -> files.forEach { source ->
                val target = developmentInput.resolve(input.relativize(source))
                if (Files.isDirectory(source)) Files.createDirectories(target)
                else Files.copy(source, target, StandardCopyOption.REPLACE_EXISTING)
            } }
            stampWinUIXamlDevelopmentRuntime(developmentInput, true)
            input = developmentInput.toAbsolutePath().normalize()
        }
        val manifest = input.resolve("AppxManifest.xml")
        val errors = ProjectPriManifestSupport.validatePackageManifest(manifest) +
            ProjectPriManifestSupport.validatePackageManifestPayload(manifest, input)
        if (errors.isNotEmpty()) {
            throw GradleException("Cannot run packaged application from $input:\n${errors.joinToString("\n")}")
        }
        if (applicationModel.get() == WindowsApplicationModel.UWP) {
            require(!designPreview.get() || supportsXamlPreview.get() && supportsXamlHotReload.get()) {
                "UWP XAML preview requires a generated preview host with Hot Reload support."
            }
            require(!debugOutput.get() || nativeDebugDirectory.orNull.isNullOrBlank()) {
                "Choose either Native IDE debugging or --debug-output; Windows permits one debugger per process."
            }
            val restoredRoots = dependencyLockFiles.files.filter(java.io.File::isFile).let { lockFiles ->
                if (lockFiles.isEmpty()) emptyList() else readWinAppRestoredPackageRoots(
                    lockFiles = lockFiles, rootPackageSpecs = dependencyPackageSpecs.get(),
                )
            }
            val explicitDependencies = dependencyPackageFiles.files.map { it.toPath().toAbsolutePath().normalize() }
                .onEach { AppxManifestPackageSupport.validateFrameworkPackageArchive(it, runtimeIdentifier.get()) }
            val dependencyPaths = AppxManifestPackageSupport.selectFrameworkPackageArchivesForManifest(
                applicationManifest = manifest,
                candidateArchives = explicitDependencies + AppxManifestPackageSupport.discoverFrameworkPackageArchives(
                    restoredRoots, runtimeIdentifier.get(),
                ),
                runtimeIdentifier = runtimeIdentifier.get(),
                installedFrameworks = installedFrameworks(),
            )
            val script = temporaryDir.toPath().resolve("run-uwp.ps1")
            val configuration = temporaryDir.toPath().resolve("run-uwp.json")
            Files.writeString(script, uwpDevelopmentRunnerScript)
            execOperations.exec { spec ->
                spec.commandLine(
                    powerShellExecutable.get(), "-NoProfile", "-ExecutionPolicy", "Bypass",
                    "-File", script.toString(), "-Manifest", manifest.toString(),
                    "-Configuration", configuration.toString(), "-StopOnly",
                )
            }
            GradleFileOperations.cleanDirectory(output)
            Files.walk(input).use { files -> files.forEach { source ->
                val target = output.resolve(input.relativize(source))
                if (Files.isDirectory(source)) Files.createDirectories(target)
                else Files.copy(source, target, StandardCopyOption.REPLACE_EXISTING)
            } }
            if (designPreview.get() || supportsXamlHotReload.get() && !developmentSessionDirectory.orNull.isNullOrBlank()) AppxManifestPackageSupport.enableDesignerCapture(output.resolve("AppxManifest.xml"))
            // PowerShell -File reparses quoted and switch-shaped arguments. Pass application data
            // through UTF-8 JSON so ActivateApplication receives the original command-line string.
            Files.writeString(configuration, buildJsonObject {
                put("applicationArguments", args.get())
                put("designPreview", designPreview.get())
                put("designPreviewTheme", designPreviewTheme.get())
                put("nativeDebugDirectory", nativeDebugDirectory.orNull.takeIf { nativeCompilerHome.orNull?.isNotBlank() == true }.orEmpty())
                put("debugOutput", debugOutput.get())
                put("debugOutputFile", if (debugOutput.get()) temporaryDir.resolve("native-debug-output.log").absolutePath else "")
                put("developmentSessionDirectory", developmentSessionDirectory.orNull
                    .takeIf { supportsXamlHotReload.get() && !noLaunch.get() }.orEmpty())
                put("dependencyPackages", JsonArray(dependencyPaths.map { path ->
                    val identity = AppxManifestPackageSupport.validateFrameworkPackageArchive(path, runtimeIdentifier.get())
                    buildJsonObject {
                        put("path", path.toString())
                        put("name", identity.name)
                        put("publisher", identity.publisher)
                        put("version", identity.version)
                        put("architecture", identity.processorArchitecture)
                    }
                }))
            }.toString())
            execOperations.exec { spec ->
                spec.commandLine(buildList {
                    add(powerShellExecutable.get()); add("-NoProfile"); add("-ExecutionPolicy"); add("Bypass")
                    add("-File"); add(script.toString()); add("-Manifest"); add(output.resolve("AppxManifest.xml").toString())
                    add("-Configuration"); add(configuration.toString())
                    if (noLaunch.get()) add("-NoLaunch")
                    if (detach.get()) add("-Detach")
                })
            }
            return
        }
        val applicationArguments = winAppDevelopmentArguments(if (designPreview.get()) {
            check(supportsXamlPreview.get()) { "The XAML preview host requires a supported WinUI development launch." }
            WinUIXamlHotReloadProtocol.PREVIEW_ARGUMENT + " " + WinUIXamlHotReloadProtocol.PREVIEW_THEME_ARGUMENT + designPreviewTheme.get()
        } else args.get(),
            developmentSessionDirectory.orNull.takeIf { !sandbox && supportsXamlHotReload.get() && !noLaunch.get() })
        require(nativeDebug == null || !debugOutput.get()) {
            "Choose either Native IDE debugging or --debug-output; Windows permits one debugger per process."
        }
        val arguments = buildList {
            add("run")
            add(input.toString())
            add("--manifest")
            add(manifest.toString())
            add("--output-appx-directory")
            add(output.toString())
            if (uniqueIdentity.get()) add("--unique-identity")
            if (clean.get()) add("--clean")
            if (json.get()) add("--json")
            if (withAlias.get()) add("--with-alias")
            if (withoutAlias.get()) add("--without-alias")
            if (sandbox) {
                addAll(listOf("--on", target))
                expectedSandbox.orNull?.let { addAll(listOf("--expect-sandbox", it)) }
            }
            // Native debugging registers with WinApp, then owns the suspended
            // launch below. WinApp rejects launch options with --no-launch.
            if (!noLaunch.get() && nativeDebug == null) {
                if (detach.get()) add("--detach")
                if (debugOutput.get()) add("--debug-output")
                if (symbols.get()) add("--symbols")
                if (unregisterOnExit.get()) add("--unregister-on-exit")
                if (profile != null) {
                    addAll(listOf("--profile", profile.toString()))
                    profileMode.orNull?.let { addAll(listOf("--profile-mode", it)) }
                    profileDurationSeconds.orNull?.let { addAll(listOf("--profile-duration-sec", it.toString())) }
                    profileMaxSizeMiB.orNull?.let { addAll(listOf("--profile-max-size-mib", it.toString())) }
                }
                if (inspectorMode != WinAppDevToolsMode.Off) {
                    add("--devtools")
                    add(inspectorMode.name.lowercase())
                }
            }
            if (noLaunch.get() || nativeDebug != null) add("--no-launch")
            if (!noLaunch.get() && nativeDebug == null && applicationArguments.isNotEmpty()) {
                add(winAppRunArgumentsOption(applicationArguments))
            }
        }
        val cli = WinAppCliSupport(
            configuredExecutable = winAppCliExecutable.get(),
            cliVersion = winAppCliVersion.get(),
            packageSha512 = winAppCliPackageSha512.get(),
            cliCacheDirectory = winAppCliCacheDirectory.get().asFile.toPath(),
            offline = offline.get(),
            logger = logger,
        ).resolve(arguments)
        logger.lifecycle("Running packaged WinApp ${applicationVariant.get()}")
        if (inspectorMode != WinAppDevToolsMode.Off && nativeDebug == null) {
            logger.lifecycle("WinApp DevTools CLI: ${cli.command}")
        }
        // Gradle owns the CLI process so output is streamed and cancellation reaches the runner.
        val workspace = winAppWorkspace.get().asFile
        execOperations.exec { spec ->
            spec.commandLine(winAppCliCommandLine(cli.command, arguments))
            spec.workingDir = workspace
            spec.environment(winAppWorkspaceEnvironment(workspace.toPath()))
            spec.environment.remove(WinUIXamlHotReloadProtocol.SESSION_DIRECTORY)
        }
        if (nativeCompilerHome.orNull?.isNotBlank() == true && previewBuildInputs.files.isNotEmpty()) {
            io.github.composefluent.winrt.ide.model.WinRTPreviewBuildInputs.write(
                output.parent.resolve(io.github.composefluent.winrt.ide.model.WinRTPreviewBuildInputs.FILE_NAME),
                previewBuildInputs.files.map { it.toPath() })
        }
        if (nativeDebug != null) {
            val script = temporaryDir.toPath().resolve("native-debug.ps1")
            val configuration = temporaryDir.toPath().resolve("native-debug.json")
            Files.writeString(script, nativeDebugLauncherScript)
            Files.writeString(configuration, buildJsonObject {
                put("executable", hostExecutable.get().asFile.absolutePath)
                put("directory", output.toString())
                put("debugDirectory", nativeDebug)
                put("argumentString", applicationArguments)
                put("detach", detach.get())
            }.toString())
            execOperations.exec { spec ->
                spec.commandLine(powerShellExecutable.get(), "-NoProfile", "-ExecutionPolicy", "Bypass", "-File", script.toString(), "-Configuration", configuration.toString())
                spec.workingDir = output.toFile()
            }
        }
    }
}
