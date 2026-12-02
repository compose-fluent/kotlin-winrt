package io.github.composefluent.windows.toolkit.gradle

import org.gradle.api.GradleException
import org.gradle.api.internal.project.ProjectInternal
import org.gradle.testfixtures.ProjectBuilder
import org.gradle.testkit.runner.GradleRunner
import org.gradle.testkit.runner.TaskOutcome
import org.jetbrains.kotlin.gradle.dsl.KotlinMultiplatformExtension
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.nio.file.Files
import java.nio.file.Path

class RunWinAppPackageTaskTest {
    @Test
    fun each_packaged_run_builds_its_own_layout_without_msix_signing_or_installation() {
        val project = ProjectBuilder.builder().withName("packaged-run").build()
        project.pluginManager.apply("org.jetbrains.kotlin.multiplatform")
        project.pluginManager.apply(KotlinWindowsToolkitPlugin::class.java)
        project.extensions.getByType(WindowsExtension::class.java).application {
            it.mainClass.set("sample.MainKt")
            it.packageType.set(WindowsPackageType.Packaged)
        }
        project.extensions.getByType(KotlinMultiplatformExtension::class.java).apply {
            jvm("desktop")
            mingwX64("nativeDesktop") { binaries { executable() } }
        }
        (project as ProjectInternal).evaluate()

        val expectedLayouts = mapOf(
            "DesktopMain" to "stageWindowsPackageRuntimeAssetsDesktopMain",
            "NativeDesktopMainDebugExecutable" to "stageWinAppPackageNativeDesktopMainDebugExecutable",
            "NativeDesktopMainReleaseExecutable" to "stageWinAppPackageNativeDesktopMainReleaseExecutable",
        )
        val deploymentDirectories = expectedLayouts.map { (suffix, producer) ->
            val run = project.tasks.named("runWinAppPackage$suffix", RunWinAppPackageTask::class.java).get()
            val developmentStage = project.tasks.named(
                "stageWinAppDevelopmentPackage$suffix", StageWinAppPackageTask::class.java,
            ).get()
            assertEquals(
                // The resolved Native dependency receipt also consumes the toolchain's
                // standard libraries, so its producer must precede the run task.
                setOf("restoreWinAppDependencies", developmentStage.name) +
                    if (suffix == "DesktopMain") emptySet() else setOf("downloadKotlinNativeDistribution"),
                run.taskDependencies.getDependencies(run).map { it.name }.toSet(),
            )
            val pack = project.tasks.named("packageWinApp$suffix", PackageWinAppTask::class.java).get()
            if (suffix != "DesktopMain") assertEquals(pack.packageDirectory.get(), developmentStage.runtimeAssetsDirectory.get())
            else {
                val dependencies = developmentStage.taskDependencies.getDependencies(developmentStage).map { it.name }
                assertFalse("buildWinAppHostDesktopMain" in dependencies)
                assertFalse("stageWinAppPackageDesktopMain" in dependencies)
                assertTrue("compileWinAppLauncherDesktopMain" in dependencies)
                assertTrue(developmentStage.jvmRuntimeImageDirectory.isPresent)
            }
            assertEquals(developmentStage.outputDirectory.get(), run.packageDirectory.get())
            assertTrue(developmentStage.developmentIdentity.get())
            assertTrue(producer in developmentStage.taskDependencies.getDependencies(developmentStage).map { it.name })
            assertEquals(WindowsPackageType.Packaged.name, run.packageType.get())
            assertFalse(run.selfContained.get())
            val deployment = run.deploymentDirectory.get().asFile.toPath()
            assertFalse(deployment.startsWith(run.packageDirectory.get().asFile.toPath()))
            deployment
        }
        assertEquals(3, deploymentDirectories.toSet().size)
        assertFalse("runWinAppPackage" in project.tasks.names)
        project.extensions.getByType(WindowsExtension::class.java).application { it.selfContained() }
        expectedLayouts.keys.forEach { suffix ->
            val run = project.tasks.named("runWinAppPackage$suffix", RunWinAppPackageTask::class.java).get()
            assertTrue(run.selfContained.get())
        }
    }

    @Test
    fun direct_development_stage_keeps_launcher_and_collision_safe_runtime_jars() {
        // CsWinRT's copy-local packaging boundary stays separate from the launcher and
        // JVM adaptation; development staging consumes each producer directly.
        val root = Files.createTempDirectory("kotlin-winrt-direct-development-")
        val input = root.resolve("assets")
        write(input.resolve("AppxManifest.xml"), manifest)
        write(input.resolve("Assets/Logo.png"), "logo")
        write(input.resolve("Component.dll"), "component")
        val launcher = root.resolve("launcher/App.exe")
        write(launcher, "launcher")
        val first = root.resolve("first/library.jar")
        val second = root.resolve("second/library.jar")
        for ((jar, content) in listOf(first to "first library", second to "second library")) {
            Files.createDirectories(jar.parent)
            java.util.jar.JarOutputStream(Files.newOutputStream(jar)).use { output ->
                output.putNextEntry(java.util.jar.JarEntry("payload.txt"))
                output.write(content.toByteArray()); output.closeEntry()
            }
        }
        val project = ProjectBuilder.builder().withProjectDir(root.toFile()).build()
        val task = project.tasks.register("directDevelopment", StageWinAppPackageTask::class.java).get()
        task.runtimeAssetsDirectory.set(input.toFile())
        task.outputDirectory.set(root.resolve("development").toFile())
        task.jvmLauncherExecutable.set(launcher.toFile())
        task.jvmRuntimeClasspath.from(first, second)
        task.executableBaseName.set("App")
        task.developmentIdentity.set(true)
        task.generateProjectPri.set(false)
        task.runtimeIdentifier.set("win-x64")
        task.minWindowsVersion.set("10.0.19041.0")
        task.windowsSdkVersion.set("10.0.26100.0")
        task.stage()
        assertEquals("launcher", Files.readString(root.resolve("development/App.exe")))
        assertEquals("component", Files.readString(root.resolve("development/Component.dll")))
        assertTrue(Files.readString(root.resolve("development/AppxManifest.xml")).contains("KotlinWinRT.RunTest.dev"))
        Files.list(root.resolve("development/lib")).use { jars ->
            assertEquals(setOf("first library", "second library"), jars.map { path -> java.util.jar.JarFile(path.toFile()).use { jar ->
                jar.getInputStream(jar.getEntry("payload.txt")).bufferedReader().use { it.readText() }
            } }.toList().toSet())
        }
        write(input.resolve("lib/unexpected.jar"), "reserved")
        assertTrue(runCatching { task.stage() }.isFailure)
    }

    @Test
    fun direct_development_graph_reuses_configuration_cache_without_intermediate_layouts() {
        val root = Files.createTempDirectory("kotlin-winrt-development-cache-")
        write(root.resolve("settings.gradle"), "rootProject.name = 'development-cache'")
        write(root.resolve("gradle.properties"), "org.gradle.workers.max=1\norg.gradle.jvmargs=-Xmx384m -XX:+UseSerialGC")
        write(root.resolve("build.gradle"), """
            plugins { id 'java'; id 'io.github.compose-fluent.windows-toolkit' }
            repositories { mavenCentral() }
            windows { application { mainClass = 'sample.Main' } }
            tasks.configureEach { enabled = false }
        """.trimIndent())
        fun run() = GradleRunner.create().withProjectDir(root.toFile()).withPluginClasspath()
            .withArguments("stageWinAppDevelopmentPackageJvmMain", "--configuration-cache", "--offline", "--stacktrace").build()
        val first = run()
        assertEquals(TaskOutcome.SKIPPED, first.task(":stageWinAppDevelopmentPackageJvmMain")?.outcome)
        assertTrue(first.task(":compileWinAppLauncherJvmMain") != null)
        assertTrue(first.task(":buildWinAppHostJvmMain") == null)
        assertTrue(first.task(":stageWinAppPackageJvmMain") == null)
        assertTrue(first.task(":prepareWinAppJvmRuntimeImageJvmMain") == null)
        val reused = run()
        assertTrue(reused.output, reused.output.contains("Reusing configuration cache"))
    }

    @Test
    fun development_staging_changes_only_the_copied_identity_and_rejects_an_unrebuilt_pri() {
        val root = Files.createTempDirectory("kotlin-winrt-development-identity-")
        val input = root.resolve("input")
        write(input.resolve("AppxManifest.xml"), manifest.replace(
            "<DisplayName>RunTest</DisplayName>",
            "<DisplayName>ms-resource://KotlinWinRT.RunTest/Resources/AppName</DisplayName>",
        ))
        write(input.resolve("App.exe"), "test executable")
        write(input.resolve("Assets/Logo.png"), "test logo")
        val original = Files.readString(input.resolve("AppxManifest.xml"))
        val project = ProjectBuilder.builder().withProjectDir(root.toFile()).build()
        val task = project.tasks.register("developmentStage", StageWinAppPackageTask::class.java).get()
        task.runtimeAssetsDirectory.set(input.toFile())
        task.outputDirectory.set(root.resolve("output").toFile())
        task.runtimeIdentifier.set("win-x64")
        task.generateProjectPri.set(false)
        task.developmentIdentity.set(true)
        task.minWindowsVersion.set("10.0.19041.0")
        task.windowsSdkVersion.set("10.0.26100.0")
        listOf("dev", "preview", "preview").forEach { suffix ->
            task.developmentIdentitySuffix.set(suffix)
            task.stage()
            val staged = Files.readString(root.resolve("output/AppxManifest.xml"))
            assertTrue(staged, staged.contains("Name=\"KotlinWinRT.RunTest.$suffix\""))
            assertTrue(staged, staged.contains("ms-resource://KotlinWinRT.RunTest.$suffix/Resources/AppName"))
            assertTrue(staged, staged.contains("Id=\"App\""))
            assertEquals(original, Files.readString(input.resolve("AppxManifest.xml")))
        }
        write(input.resolve("resources.pri"), "precompiled PRI using the original identity")
        val error = runCatching { task.stage() }.exceptionOrNull()
        assertTrue(error is GradleException)
        assertTrue(error?.message.orEmpty().contains("must regenerate resources.pri"))
    }

    @Test
    fun rejects_unsupported_modes_and_overlapping_deployment_before_invoking_winapp() {
        assumeTrue(isWindowsHost())
        val project = ProjectBuilder.builder().build()
        val task = project.tasks.register("runFixture", RunWinAppPackageTask::class.java).get()
        task.packageType.set(WindowsPackageType.None.name)
        val modeError = runCatching { task.run() }.exceptionOrNull()
        assertTrue(modeError is GradleException)
        assertTrue(modeError?.message.orEmpty().contains("packageType"))

        task.packageType.set(WindowsPackageType.Packaged.name)
        task.selfContained.set(true)
        val deploymentModeError = runCatching { task.run() }.exceptionOrNull()
        assertTrue(deploymentModeError is GradleException)
        assertTrue(deploymentModeError?.message.orEmpty().contains("windowsAppSdkDeployment"))

        task.selfContained.set(false)
        task.packageDirectory.set(project.layout.projectDirectory)
        task.deploymentDirectory.set(project.layout.projectDirectory.dir("AppX"))
        val layoutError = runCatching { task.run() }.exceptionOrNull()
        assertTrue(layoutError is GradleException)
        assertTrue(layoutError?.message.orEmpty().contains("must be separate"))
    }

    @Test
    fun winapp_run_options_stream_output_repeat_with_configuration_cache_and_propagate_failures() {
        assumeTrue(isWindowsHost())
        val root = Files.createTempDirectory("kotlin-winrt-packaged-run-")
        write(root.resolve("settings.gradle"), "rootProject.name = 'packaged-run'")
        write(root.resolve("gradle.properties"), """
            org.gradle.jvmargs=-Xmx384m -XX:CICompilerCount=1 -XX:TieredStopAtLevel=1 -Dfile.encoding=UTF-8
            org.gradle.workers.max=1
        """.trimIndent())
        write(root.resolve("build.gradle"), """
            plugins { id 'io.github.compose-fluent.windows-toolkit' }
            def developmentStage = tasks.register('developmentStage', io.github.composefluent.windows.toolkit.gradle.StageWinAppPackageTask) {
                runtimeAssetsDirectory = layout.projectDirectory.dir('build output')
                outputDirectory = layout.buildDirectory.dir('development-input')
                runtimeIdentifier = 'win-x64'
                generateProjectPri = false
                developmentIdentity = true
                minWindowsVersion = providers.gradleProperty('minimum').orElse('10.0.19041.0')
                windowsSdkVersion = providers.gradleProperty('sdkApi').orElse('10.0.26100.0')
            }
            tasks.register('runFixture', io.github.composefluent.windows.toolkit.gradle.RunWinAppPackageTask) {
                packageDirectory = developmentStage.flatMap { it.outputDirectory }
                deploymentDirectory = layout.buildDirectory.dir('deployment')
                winAppCliExecutable = file('fake-winapp.cmd').absolutePath
                winAppCliCacheDirectory = layout.buildDirectory.dir('winapp-cache')
                winAppWorkspace = layout.projectDirectory
                supportsXamlHotReload = true
            }
        """.trimIndent())
        write(root.resolve("fake-winapp.cmd"), """
            @echo off
            if /I "%~1"=="--version" (
              echo ${WinAppCliDefaults.VERSION}
              exit /b 0
            )
            >>"%~dp0invocations.log" echo %*
            if not exist "%~6" mkdir "%~6"
            echo packaged-launch-output
            if exist "%~dp0fail.flag" exit /b 23
            exit /b 0
        """.trimIndent())
        write(root.resolve("build output/AppxManifest.xml"), manifest)
        write(root.resolve("build output/App.exe"), "test executable")
        write(root.resolve("build output/Assets/Logo.png"), "test logo")

        fun runner(options: List<String> = listOf("--detach", "--args=hello world"), session: String? = null, preview: Boolean = false, registerOnly: Boolean = false) =
            GradleRunner.create().withProjectDir(root.toFile()).withPluginClasspath()
                .withEnvironment(System.getenv().filterKeys { it !in setOf("KOTLIN_WINRT_HOT_RELOAD_DIRECTORY", "KOTLIN_WINRT_XAML_PREVIEW", "KOTLIN_WINRT_XAML_PREVIEW_THEME", "KOTLIN_WINRT_REGISTER_ONLY") } +
                    (session?.let { mapOf("KOTLIN_WINRT_HOT_RELOAD_DIRECTORY" to it) } ?: emptyMap()) +
                    (if (preview) mapOf("KOTLIN_WINRT_XAML_PREVIEW" to "1", "KOTLIN_WINRT_XAML_PREVIEW_THEME" to "Dark") else emptyMap()) +
                    if (registerOnly) mapOf("KOTLIN_WINRT_REGISTER_ONLY" to "1") else emptyMap())
                .withArguments(listOf("runFixture", "--configuration-cache", "--offline", "--stacktrace") + options)
        val first = runner().build()
        assertEquals(TaskOutcome.SUCCESS, first.task(":runFixture")?.outcome)
        assertTrue(first.output, first.output.contains("packaged-launch-output"))
        val second = runner().build()
        assertEquals(TaskOutcome.UP_TO_DATE, second.task(":developmentStage")?.outcome)
        assertEquals(TaskOutcome.SUCCESS, second.task(":runFixture")?.outcome)
        assertTrue(second.output, second.output.contains("Reusing configuration cache"))
        val invocations = Files.readAllLines(root.resolve("invocations.log"))
        assertEquals(2, invocations.size)
        invocations.forEach { command ->
            assertTrue(command, command.startsWith("run "))
            assertTrue(command, command.contains("development-input"))
            assertTrue(command, command.contains("--manifest"))
            assertTrue(command, command.contains("--output-appx-directory"))
            assertTrue(command, command.contains("--detach"))
            assertTrue(command, command.contains("--args=hello world"))
            assertFalse(command, command.contains("--clean"))
            assertFalse(command, command.contains("--debug-output"))
            assertFalse(command, command.contains("--devtools"))
        }
        runner(listOf("--debug-output", "--symbols", "--args=--detach")).build()
        val debugInvocation = Files.readAllLines(root.resolve("invocations.log")).last()
        assertTrue(debugInvocation, debugInvocation.contains("--debug-output"))
        assertTrue(debugInvocation, debugInvocation.contains("--symbols"))
        assertTrue(debugInvocation, debugInvocation.contains("--args=--detach"))
        runner(listOf("--no-launch", "--detach", "--debug-output", "--devtools=on")).build()
        val registerInvocation = Files.readAllLines(root.resolve("invocations.log")).last()
        assertTrue(registerInvocation, registerInvocation.contains("--no-launch"))
        assertFalse(registerInvocation, registerInvocation.contains("--args"))
        assertFalse(registerInvocation, registerInvocation.contains("--detach"))
        assertFalse(registerInvocation, registerInvocation.contains("--debug-output"))
        assertFalse(registerInvocation, registerInvocation.contains("--devtools"))
        val firstSession = root.resolve("sessions with spaces/first").toString()
        runner(listOf("--unique-identity", "--clean", "--unregister-on-exit", "--with-alias")).build()
        val isolated = Files.readAllLines(root.resolve("invocations.log")).last()
        for (flag in listOf("--unique-identity", "--clean", "--unregister-on-exit", "--with-alias")) {
            assertTrue(isolated, isolated.contains(flag))
        }
        val sandboxId = "9bf245d4-fe69-43f5-a6fe-0b5fcf882633"
        runner(listOf("--on=sandbox", "--expect-sandbox=$sandboxId", "--detach", "--json"), session = firstSession).build()
        val guest = Files.readAllLines(root.resolve("invocations.log")).last()
        assertTrue(guest, guest.contains("--on sandbox"))
        assertTrue(guest, guest.contains("--expect-sandbox $sandboxId"))
        assertTrue(guest, guest.contains("--json"))
        assertFalse(guest, guest.contains(WINAPP_HOT_RELOAD_ARGUMENT))
        assertFalse(guest, guest.contains(root.resolve("build/tmp/runFixture").toString()))
        runner(listOf("--profile-directory=trace output", "--profile-mode=attach", "--profile-duration-sec=3",
            "--profile-max-size-mib=4", "--detach", "--without-alias")).build()
        val profile = Files.readAllLines(root.resolve("invocations.log")).last()
        assertTrue(profile, profile.contains(root.resolve("trace output").toString()))
        assertTrue(profile, profile.contains("--profile-mode attach"))
        assertTrue(profile, profile.contains("--profile-duration-sec 3"))
        assertTrue(profile, profile.contains("--profile-max-size-mib 4"))
        assertTrue(profile, profile.contains("--without-alias"))
        runner(listOf("--detach", "--args=hello world", "--devtools=headless"), session = firstSession).build()
        val developmentInvocation = Files.readAllLines(root.resolve("invocations.log")).last()
        assertTrue(developmentInvocation, developmentInvocation.contains("$WINAPP_HOT_RELOAD_ARGUMENT$firstSession"))
        assertTrue(developmentInvocation, developmentInvocation.contains("hello world"))
        assertTrue(developmentInvocation, developmentInvocation.contains("--devtools headless"))
        val nextSession = root.resolve("sessions with spaces/next").toString()
        runner(listOf("--hot-reload-directory=$nextSession"), session = firstSession).build()
        val nextInvocation = Files.readAllLines(root.resolve("invocations.log")).last()
        assertTrue(nextInvocation, nextInvocation.contains(nextSession))
        assertFalse(nextInvocation, nextInvocation.contains(firstSession))
        runner(listOf("--devtools=on"), session = nextSession, preview = true).build()
        val previewInvocation = Files.readAllLines(root.resolve("invocations.log")).last()
        assertTrue(previewInvocation, previewInvocation.contains("--kotlin-winrt-xaml-preview"))
        assertTrue(previewInvocation, previewInvocation.contains("--kotlin-winrt-xaml-preview-theme=Dark"))
        assertTrue(previewInvocation, previewInvocation.contains(nextSession))
        assertFalse(previewInvocation, previewInvocation.contains("hello world"))
        assertFalse(previewInvocation, previewInvocation.contains("--devtools"))
        runner(listOf("--no-launch"), session = nextSession, preview = true).build()
        val previewRegistration = Files.readAllLines(root.resolve("invocations.log")).last()
        assertTrue(previewRegistration, previewRegistration.contains("--no-launch"))
        assertFalse(previewRegistration, previewRegistration.contains("--args"))
        runner(emptyList(), session = nextSession, preview = true, registerOnly = true).build()
        val ideRegistration = Files.readAllLines(root.resolve("invocations.log")).last()
        assertTrue(ideRegistration, ideRegistration.contains("--no-launch"))
        assertFalse(ideRegistration, ideRegistration.contains("--args"))
        runner(emptyList(), session = nextSession, preview = true, registerOnly = false).build()
        assertFalse(Files.readAllLines(root.resolve("invocations.log")).last().contains("--no-launch"))
        runner(listOf("--no-launch"), session = nextSession).build()
        assertFalse(Files.readAllLines(root.resolve("invocations.log")).last().contains(WINAPP_HOT_RELOAD_ARGUMENT))
        runner(listOf("--no-launch", "-PsdkApi=10.0.28000.0", "-Pminimum=10.0.22000.0")).build()
        val staged = Files.readString(root.resolve("build/development-input/AppxManifest.xml"))
        assertTrue(staged, staged.contains("MinVersion=\"10.0.22000.0\""))
        assertTrue(staged, staged.contains("MaxVersionTested=\"10.0.28000.0\""))
        assertTrue(staged, staged.contains("Name=\"KotlinWinRT.RunTest.dev\""))
        assertEquals(manifest, Files.readString(root.resolve("build output/AppxManifest.xml")))
        write(root.resolve("fail.flag"), "fail")
        val failure = runner().buildAndFail()
        assertTrue(failure.output, failure.output.contains("non-zero exit value 23"))
    }

    private fun write(path: Path, content: String) {
        Files.createDirectories(path.parent)
        Files.writeString(path, content)
    }

    @Test
    fun development_opt_in_preserves_user_arguments_and_requires_an_absolute_directory() {
        assertEquals("--user=\"value with spaces\"", winAppDevelopmentArguments("--user=\"value with spaces\"", null))
        val directory = Files.createTempDirectory("winrt session ").resolve("中文").toString()
        assertEquals("\"$WINAPP_HOT_RELOAD_ARGUMENT$directory\" --user=\"value with spaces\"",
            winAppDevelopmentArguments("--user=\"value with spaces\"", directory))
        assertTrue(runCatching { winAppDevelopmentArguments("", "relative/session") }.exceptionOrNull() is IllegalArgumentException)
    }

    @Test
    fun native_winapp_parser_accepts_embedded_crt_quotes_as_one_argument() {
        assumeTrue(isWindowsHost())
        val cache = System.getenv("GRADLE_USER_HOME") ?: return
        val cli = Path.of(cache, "caches/kotlin-winrt/winapp-cli", WinAppCliDefaults.VERSION,
            WinAppCliDefaults.PACKAGE_SHA512.take(16), "win-x64/winapp.exe")
        assumeTrue("Requires the cached native WinApp CLI", Files.isRegularFile(cli))
        // A nonexistent input guarantees no registration/launch side effects.
        val missing = Files.createTempDirectory("winrt-argument-parser-").resolve("missing input")
        val arguments = winAppDevelopmentArguments("\"visible argument\" \"trailing\\\\\"", missing.resolve("中文 session").toString())
        val process = ProcessBuilder(winAppCliCommandLine(cli.toString(), listOf("run", missing.toString(),
            winAppRunArgumentsOption(arguments), "--no-launch"))).redirectErrorStream(true).start()
        try {
            assertTrue(process.waitFor(20, java.util.concurrent.TimeUnit.SECONDS))
            val output = process.inputStream.bufferedReader().readText()
            assertFalse(output, output.contains("Unrecognized argument"))
            assertTrue(output, output.contains("not exist", true) || output.contains("not found", true))
            assertEquals(output, 1, process.exitValue())
        } finally { if (process.isAlive) process.destroyForcibly() }
    }

    private val manifest = """
        <Package xmlns="http://schemas.microsoft.com/appx/manifest/foundation/windows10"
                 xmlns:uap="http://schemas.microsoft.com/appx/manifest/uap/windows10">
          <Identity Name="KotlinWinRT.RunTest" Publisher="CN=KotlinWinRT" Version="1.0.0.0" ProcessorArchitecture="x64" />
          <Properties><DisplayName>RunTest</DisplayName><PublisherDisplayName>KotlinWinRT</PublisherDisplayName><Logo>Assets/Logo.png</Logo></Properties>
          <Applications><Application Id="App" Executable="App.exe" EntryPoint="Windows.FullTrustApplication">
            <uap:VisualElements DisplayName="RunTest" Description="RunTest" BackgroundColor="transparent"
                               Square150x150Logo="Assets/Logo.png" Square44x44Logo="Assets/Logo.png" />
          </Application></Applications>
        </Package>
    """.trimIndent()
}
