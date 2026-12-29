package io.github.composefluent.windows.toolkit.gradle

import org.gradle.testfixtures.ProjectBuilder
import org.gradle.testkit.runner.GradleRunner
import org.gradle.testkit.runner.TaskOutcome
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeNotNull
import org.junit.Test
import java.nio.file.Files
import java.nio.file.Path
import java.util.Base64
import java.util.concurrent.TimeUnit
import java.util.zip.ZipFile

class NamedWinAppsTest {
    @Test
    fun named_application_preserves_explicit_default_deployment_mode() {
        val project = ProjectBuilder.builder().withName("named-deployment").build()
        project.pluginManager.apply("java")
        project.pluginManager.apply(KotlinWindowsToolkitPlugin::class.java)
        val extension = project.extensions.getByType(WindowsExtension::class.java)

        extension.application { application ->
            application.selfContained()
            application.variants.create("desktop") {
                it.variant("jvm:main")
                it.mainClass.set("sample.Main")
            }
        }

        val host = project.tasks.getByName("buildWinAppHostDesktop") as BuildWinAppHostTask
        assertEquals(WindowsAppSdkDeployment.SelfContained, host.windowsAppSdkDeployment.get())
    }

    @Test
    fun sparse_and_debug_hosts_resolve_frameworks_through_their_registered_identity() {
        val project = ProjectBuilder.builder().withName("external-host").build()
        project.pluginManager.apply("java")
        project.pluginManager.apply(KotlinWindowsToolkitPlugin::class.java)
        project.extensions.getByType(WindowsExtension::class.java).application { app ->
            app.packageType.set(WindowsPackageType.None)
            app.frameworkDependent()
            app.variants.create("desktop") { it.variant("jvm:main") }
        }
        val debug = project.tasks.named("prepareWinAppDebugIdentityDesktop", PrepareWinAppDebugIdentityTask::class.java).get()
        val sparse = project.tasks.named("assembleWinAppSparseDesktop", AssembleWinAppSparseTask::class.java).get()
        for ((stageName, input) in listOf("stageWinAppDebugIdentityResourcesDesktop" to debug.applicationLayout,
                "stageWinAppSparseLayoutDesktop" to sparse.applicationLayout)) {
            val stage = project.tasks.named(stageName, StageWinAppPackageTask::class.java).get()
            assertEquals(stage.outputDirectory.get(), input.get())
            assertEquals(WindowsPackageType.Packaged.hostPackageIdentity(), stage.packageIdentity.get())
            assertTrue(stage.includeFrameworkPackageDependencies.get())
        }
    }

    @Test
    fun named_applications_inherit_defaults_and_bind_their_own_run_tasks() {
        val project = ProjectBuilder.builder().withName("named-apps").build()
        project.pluginManager.apply("java")
        project.pluginManager.apply(KotlinWindowsToolkitPlugin::class.java)
        val extension = project.extensions.getByType(WindowsExtension::class.java)
        extension.packageReferences.windowsSdk("10.0.26100.0")
        extension.application { application ->
            application.mainClass.set("sample.First")
            application.launcherIcon.set(project.layout.projectDirectory.file("shared.ico"))
            application.minWindowsVersion.set("10.0.19041.0")
            application.packagePayloadFiles.from(project.file("shared.txt"))
            application.variants.create("first") {
                it.variant("jvm:main")
                it.runTask("runFirst")
            }
            application.variants.create("second") {
                it.variant("jvm:main")
                it.mainClass.set("sample.Second")
                it.launcherIcon.set(project.layout.projectDirectory.file("second.ico"))
                it.minWindowsVersion.set("10.0.22000.0")
                it.maxVersionTested.set("10.0.28000.0")
                it.packagePayloadFiles.setFrom(project.file("second.txt"))
                it.runTask("runSecond")
            }
            application.console.set(true)
        }
        extension.application { application ->
            application.variants.getByName("second").runTask("runSecondAgain")
        }

        val first = project.tasks.getByName("buildWinAppHostFirst") as BuildWinAppHostTask
        val second = project.tasks.getByName("buildWinAppHostSecond") as BuildWinAppHostTask
        assertEquals("sample.First", first.mainClass.get())
        assertEquals("sample.Second", second.mainClass.get())
        assertTrue(first.console.get())
        assertTrue(second.console.get())
        val firstIcon = project.tasks.getByName("compileWinAppIconFirst") as CompileWinAppIconTask
        val secondIcon = project.tasks.getByName("compileWinAppIconSecond") as CompileWinAppIconTask
        assertEquals("shared.ico", firstIcon.launcherIcon.get().asFile.name)
        assertEquals("second.ico", secondIcon.launcherIcon.get().asFile.name)
        assertNotEquals(firstIcon.outputFile.get(), secondIcon.outputFile.get())
        val firstLauncher = project.tasks.getByName("compileWinAppLauncherFirst") as BuildWinAppHostTask
        assertEquals(firstIcon.outputFile.get(), firstLauncher.launcherIconResource.get())
        assertTrue(firstIcon in firstLauncher.taskDependencies.getDependencies(firstLauncher))
        assertNotEquals(first.outputDirectory.get(), second.outputDirectory.get())
        assertNotEquals(first.generatedSourceDirectory.get(), second.generatedSourceDirectory.get())
        val firstPackagedRun = project.tasks.getByName("runWinAppPackageFirst") as RunWinAppPackageTask
        val secondPackagedRun = project.tasks.getByName("runWinAppPackageSecond") as RunWinAppPackageTask
        val firstDevelopment = project.tasks.getByName("stageWinAppDevelopmentPackageFirst") as StageWinAppPackageTask
        val secondDevelopment = project.tasks.getByName("stageWinAppDevelopmentPackageSecond") as StageWinAppPackageTask
        listOf("First", "Second").forEach { suffix ->
            val stage = project.tasks.getByName("stageWinAppPackage$suffix") as StageWinAppPackageTask
            val dev = project.tasks.getByName("stageWinAppDevelopmentPackage$suffix") as StageWinAppPackageTask
            assertEquals(if (suffix == "First") "10.0.19041.0" else "10.0.22000.0", stage.minWindowsVersion.get())
            assertEquals(if (suffix == "First") "10.0.26100.0" else "10.0.28000.0", stage.maxVersionTested.get())
            assertEquals(stage.minWindowsVersion.get(), dev.minWindowsVersion.get())
            assertEquals(stage.maxVersionTested.get(), dev.maxVersionTested.get())
        }
        extension.packageReferences.windowsSdkVersion.set("10.0.22621.0")
        assertEquals("10.0.22621.0", firstDevelopment.maxVersionTested.get())
        assertEquals("10.0.28000.0", secondDevelopment.maxVersionTested.get())
        assertEquals(project.tasks.named("stageWindowsPackageRuntimeAssetsFirst", StageWindowsPackageRuntimeAssetsTask::class.java)
            .get().outputDirectory.get(), firstDevelopment.runtimeAssetsDirectory.get())
        assertEquals(project.tasks.named("stageWindowsPackageRuntimeAssetsSecond", StageWindowsPackageRuntimeAssetsTask::class.java)
            .get().outputDirectory.get(), secondDevelopment.runtimeAssetsDirectory.get())
        assertEquals(firstDevelopment.outputDirectory.get(), firstPackagedRun.packageDirectory.get())
        assertEquals(secondDevelopment.outputDirectory.get(), secondPackagedRun.packageDirectory.get())
        assertNotEquals(firstPackagedRun.deploymentDirectory.get(), secondPackagedRun.deploymentDirectory.get())
        assertFalse(first in firstDevelopment.taskDependencies.getDependencies(firstDevelopment))
        assertFalse(second in secondDevelopment.taskDependencies.getDependencies(secondDevelopment))
        assertTrue(firstLauncher in firstDevelopment.taskDependencies.getDependencies(firstDevelopment))
        assertEquals("shared.txt", extension.application.variants.getByName("first").packagePayloadFiles.singleFile.name)
        assertEquals("second.txt", extension.application.variants.getByName("second").packagePayloadFiles.singleFile.name)
        listOf("runFirst" to first, "runSecond" to second, "runSecondAgain" to second).forEach { (name, host) ->
            val run = project.tasks.getByName(name) as RunWinAppHostTask
            assertTrue(host in run.taskDependencies.getDependencies(run))
        }
        val aggregate = project.tasks.getByName("packageWinApp")
        assertEquals(
            setOf("packageWinAppFirst", "packageWinAppSecond"),
            aggregate.taskDependencies.getDependencies(aggregate).map { it.name }.toSet(),
        )
        val error = runCatching { project.registerWinAppHostRunTask("ambiguousRun") }.exceptionOrNull()
        assertTrue(error?.message.orEmpty().contains("select a host"))
    }

    @Test
    fun rejects_variant_task_suffix_collisions() {
        val project = ProjectBuilder.builder().build()
        project.pluginManager.apply("java")
        project.pluginManager.apply(KotlinWindowsToolkitPlugin::class.java)
        val error = runCatching {
            project.extensions.getByType(WindowsExtension::class.java).application { application ->
                application.variants.create("desk-top")
                application.variants.create("desk_top")
            }
        }.exceptionOrNull()
        assertTrue(error?.message.orEmpty(), error?.message.orEmpty().contains("collides"))
    }

    @Test
    fun two_jvm_variants_compile_only_their_classpaths_and_collect_only_their_resources() {
        val root = fixture("jvm-variants")
        writeGradleFile(root.resolve("settings.gradle"), "rootProject.name = 'jvm-variants'\ninclude 'firstLib', 'secondLib'")
        listOf("firstLib", "secondLib").forEach { name ->
            writeGradleFile(root.resolve("$name/build.gradle"), """
                plugins { id 'java-library'; id 'io.github.compose-fluent.windows-toolkit' }
                repositories { mavenCentral() }
            """.trimIndent())
            writeGradleFile(root.resolve("$name/src/main/appxResources/Assets/$name.txt"), name)
        }
        writeGradleFile(root.resolve("build.gradle"), """
            plugins { id 'org.jetbrains.kotlin.multiplatform'; id 'io.github.compose-fluent.windows-toolkit' }
            repositories { mavenCentral() }
            windows { application {
                mainClass = 'sample.FirstKt'
                minWindowsVersion = '10.0.19041.0'
                maxVersionTested = '10.0.26100.0'
                generateProjectPri = false
                enableDefaultProjectPriResources = false
                variants { create('first') { variantName = 'firstJvm:primary' } }
            } }
            // This fixture verifies JVM classpath/resource isolation without a WinUI SDK.
            tasks.named('generateWinAppConfiguration') { includeToolingPackages = false }
            tasks.named('restoreWinAppDependencies') { includeToolingPackages = false }
            kotlin {
                jvm('firstJvm') {
                    compilations.create('primary')
                    compilations.create('preview')
                }
                mingwX64('unselectedNative') { binaries { executable() } }
                sourceSets {
                    firstJvmPrimary.dependencies { implementation project(':firstLib') }
                    firstJvmPreview.dependencies { implementation project(':secondLib') }
                }
            }
            windows { application { variants { create('second') {
                variantName = 'firstJvm:preview'
                mainClass = 'sample.SecondKt'
            } } } }
            ['First', 'Second'].each { suffix ->
                tasks.register('inspect' + suffix) {
                    def host = tasks.named('buildWinAppHost' + suffix).get()
                    def stage = tasks.named('stageWinAppPackage' + suffix).get()
                    inputs.files(host.runtimeClasspath, stage.appxResourceArchives)
                    dependsOn(stage)
                    doLast {
                        def own = suffix.toLowerCase()
                        def other = own == 'first' ? 'second' : 'first'
                        def paths = host.runtimeClasspath.files.collect { it.name }
                        assert paths.contains(own + 'Lib.jar') : paths
                        assert !paths.contains(other + 'Lib.jar') : paths
                        def compilation = own == 'first' ? 'primary' : 'preview'
                        def otherCompilation = own == 'first' ? 'preview' : 'primary'
                        assert paths.contains('jvm-variants-firstJvm-' + compilation + '.jar') : paths
                        assert !paths.contains('jvm-variants-firstJvm-' + otherCompilation + '.jar') : paths
                        assert stage.appxResourceArchives.files*.name == [own + 'Lib-appx-resources.zip']
                        def resources = stage.outputDirectory.get().asFile.toPath()
                        assert java.nio.file.Files.readString(resources.resolve('Assets/' + own + 'Lib.txt')) == own + 'Lib'
                        assert !java.nio.file.Files.exists(resources.resolve('Assets/' + other + 'Lib.txt'))
                        def identity = configurations.getByName('kotlinWinRTIdentityApplication' + suffix)
                        assert identity.dependencies.findAll { it instanceof ProjectDependency }*.path == [':' + own + 'Lib']
                        assert host.mainClass.get() == 'sample.' + suffix + 'Kt'
                        assert host.outputDirectory.get().asFile.path.contains(own + '--')
                        assert tasks.named('generateWinAppIdentity' + suffix).get().outputFile.get().asFile.path.contains('variant-' + suffix)
                    }
                }
            }
        """.trimIndent())
        writeGradleFile(root.resolve("src/firstJvmPrimary/kotlin/sample/First.kt"), "package sample\nfun main() = println(\"first\")")
        writeGradleFile(root.resolve("src/firstJvmPreview/kotlin/sample/Second.kt"), "package sample\nfun main() = println(\"second\")")

        val result = runner(root, "inspectFirst", "inspectSecond").build()

        assertEquals(TaskOutcome.SUCCESS, result.task(":compilePrimaryKotlinFirstJvm")?.outcome)
        assertEquals(TaskOutcome.SUCCESS, result.task(":compilePreviewKotlinFirstJvm")?.outcome)
        assertEquals(TaskOutcome.SUCCESS, result.task(":firstLib:packageAppxResources")?.outcome)
        assertEquals(TaskOutcome.SUCCESS, result.task(":secondLib:packageAppxResources")?.outcome)
        assertFalse(result.tasks.any { it.path.startsWith(":link") })
        assertTrue(result.task(":compileKotlinUnselectedNative") == null)
        assertTrue(result.task(":compileKotlinFirstJvm") == null)
    }

    @Test
    fun native_packaging_formats_reuse_the_linked_executable_without_build_script_changes() {
        val makeAppx = findWindowsSdk()?.tool("makeappx.exe", "x64")
        assumeNotNull(makeAppx)
        val root = fixture("native-format-repack")
        writeRuntimeAbiFixture(root)
        val suffix = "DesktopMainAppDebugExecutable"
        val variantId = "desktop_main_appDebugExecutable"
        val script = """
            plugins { id 'org.jetbrains.kotlin.multiplatform'; id 'io.github.compose-fluent.windows-toolkit' }
            repositories { mavenCentral() }
            kotlin { mingwX64('desktop') { binaries {
                executable('app', [org.jetbrains.kotlin.gradle.plugin.mpp.NativeBuildType.DEBUG]) { entryPoint = 'sample.main' }
            } } }
            windows {
                packageReferences { restoreNuGetPackages = false }
                application {
                    packageType = io.github.composefluent.windows.toolkit.gradle.WindowsPackageType.None
                    console = true
                    minWindowsVersion = '10.0.17763.0'
                    maxVersionTested = '10.0.26100.0'
                    generateProjectPri = false
                    enableDefaultProjectPriResources = false
                    makeAppxExecutable = '${makeAppx.toString().replace("\\", "/")}'
                    appxManifest('payload/AppxManifest.xml')
                    packagePayload('payload/Logo.png', 'Assets/Logo.png')
                }
            }
            tasks.named('generateWinAppConfiguration') { includeToolingPackages = false }
            tasks.named('restoreWinAppDependencies') { includeToolingPackages = false }
        """.trimIndent()
        writeGradleFile(root.resolve("build.gradle"), script)
        writeGradleFile(root.resolve("src/commonMain/kotlin/sample/Main.kt"), "package sample\nfun main() = println(\"repack\")")
        writeGradleFile(root.resolve("payload/AppxManifest.xml"), manifest("Repack"))
        Files.write(root.resolve("payload/Logo.png"), Base64.getDecoder().decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+jRZkAAAAASUVORK5CYII=",
        ))
        prepareNativeCompiler(root)
        val initial = runner(root, "packageWinApp$suffix").build()
        assertEquals(TaskOutcome.SUCCESS, initial.task(":linkAppDebugExecutableDesktop")?.outcome)
        val work = root.resolve("build/kotlin-winrt")
        val originalExe = work.resolve("packages/$variantId/loose/default/native-format-repack.exe")
        val originalHash = java.security.MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(originalExe)).toList()
        for (format in WinAppPackagingFormat.entries) {
            val result = runner(root, "packageWinApp${format.name}$suffix").build()
            assertEquals(result.output, TaskOutcome.UP_TO_DATE, result.task(":compileKotlinDesktop")?.outcome)
            assertEquals(result.output, TaskOutcome.UP_TO_DATE, result.task(":linkAppDebugExecutableDesktop")?.outcome)
            val packageRoot = if (format.packageType == WindowsPackageType.Packaged) {
                work.resolve("intermediates/$variantId/${format.directoryName}/package")
            } else {
                work.resolve("packages/$variantId/loose/${format.directoryName}")
            }
            assertEquals(originalHash, java.security.MessageDigest.getInstance("SHA-256")
                .digest(Files.readAllBytes(packageRoot.resolve("native-format-repack.exe"))).toList())
            val configuration = Files.readString(packageRoot.resolve("kotlin-winrt-host.properties"))
            assertTrue(configuration.contains("packageIdentity=${format.packageType.hostPackageIdentity().name}"))
            assertTrue(configuration.contains("windowsAppSdkDeployment=${format.deployment.name}"))
            if (format.packageType == WindowsPackageType.Packaged) {
                val archive = root.resolve("build/kotlin-winrt/packages/native-format-repack-$variantId-${format.directoryName}.msix")
                ZipFile(archive.toFile()).use { zip ->
                    assertNotEquals(null, zip.getEntry("native-format-repack.exe"))
                    assertEquals(configuration, zip.getInputStream(zip.getEntry("kotlin-winrt-host.properties")).bufferedReader().readText())
                }
            }
        }
        assertEquals(script, Files.readString(root.resolve("build.gradle")))
        val repeated = runner(root, "packageWinAppUnpackagedSelfContained$suffix", "--info").build()
        assertEquals(repeated.output, TaskOutcome.UP_TO_DATE, repeated.task(":stageWinAppPackageUnpackagedSelfContained$suffix")?.outcome)
        assertEquals(repeated.output, TaskOutcome.UP_TO_DATE, repeated.task(":linkAppDebugExecutableDesktop")?.outcome)
    }

    @Test
    fun jvm_launcher_reads_staged_deployment_before_running_user_main() {
        val root = fixture("staged-jvm-host")
        // TestKit supplies the local runtime as a file dependency, without its published POM.
        val runtimeLibraries = listOf(
            kotlin.Unit::class.java,
            io.github.composefluent.winrt.runtime.Guid::class.java,
            kotlinx.io.files.Path::class.java,
            kotlinx.io.bytestring.ByteString::class.java,
            kotlinx.coroutines.Job::class.java,
        ).map { Path.of(it.protectionDomain.codeSource.location.toURI()).toString().replace("\\", "/") }
            .distinct().joinToString(", ") { "'${it.replace("'", "\\'")}'" }
        writeGradleFile(root.resolve("build.gradle"), """
            plugins { id 'java'; id 'io.github.compose-fluent.windows-toolkit' }
            repositories { mavenCentral() }
            dependencies { implementation files($runtimeLibraries) }
            windows {
                packageReferences { restoreNuGetPackages = false }
                application {
                    mainClass = 'sample.Main'
                    console = true
                    packageType = io.github.composefluent.windows.toolkit.gradle.WindowsPackageType.None
                    windowsAppSdkDeployment = io.github.composefluent.windows.toolkit.gradle.WindowsAppSdkDeployment.None
                    externalJvmRuntime('${System.getProperty("java.home").replace("\\", "/")}')
                    generateProjectPri = false
                    enableDefaultProjectPriResources = false
                }
            }
            tasks.named('generateWinAppConfiguration') { includeToolingPackages = false }
            tasks.named('restoreWinAppDependencies') { includeToolingPackages = false }
        """.trimIndent())
        writeGradleFile(root.resolve("src/main/java/sample/Main.java"), """
            package sample;
            public class Main {
                public static void main(String[] args) { System.out.println("staged-host-started"); }
            }
        """.trimIndent())
        val result = runner(root, "buildWinAppHostJvmMain").build()
        assertEquals(TaskOutcome.SUCCESS, result.task(":compileWinAppLauncherJvmMain")?.outcome)
        val packageRoot = root.resolve("build/kotlin-winrt/packages/jvm_main/loose/default")
        val outputFile = root.resolve("launcher.log").toFile()
        val process = ProcessBuilder(packageRoot.resolve("staged-jvm-host.exe").toString())
            .directory(packageRoot.toFile()).redirectErrorStream(true).redirectOutput(outputFile).start()
        try {
            val finished = process.waitFor(30, TimeUnit.SECONDS)
            assertTrue("Launcher timed out: ${outputFile.readText()}", finished)
            val output = outputFile.readText()
            assertEquals(output, 0, process.exitValue())
            assertTrue(output, output.contains("staged-host-started"))
        } finally {
            if (process.isAlive) process.destroyForcibly()
        }
    }

    @Test
    fun two_native_applications_share_compilation_but_link_and_package_distinct_entries() {
        val makeAppx = findWindowsSdk()?.tool("makeappx.exe", "x64")
        assumeNotNull(makeAppx)
        val root = fixture("native-variants")
        writeRuntimeAbiFixture(root)
        writeGradleFile(root.resolve("build.gradle"), nativeBuildScript + """
            windows { application {
                packageType = io.github.composefluent.windows.toolkit.gradle.WindowsPackageType.Packaged
                minWindowsVersion = '10.0.17763.0'
                maxVersionTested = '10.0.26100.0'
                console = true
                generateProjectPri = false
                enableDefaultProjectPriResources = false
                makeAppxExecutable = '${makeAppx.toString().replace("\\", "/")}'
                variants {
                    create('first') {
                        variantName = 'desktop:main:firstReleaseExecutable'
                        mainClass = 'sample.first'
                        executableBaseName = 'native-first'
                        appxManifest('payload/first.xml')
                        packagePayload('payload/Logo.png', 'Assets/Logo.png')
                    }
                    create('second') {
                        variantName = 'desktop:main:secondReleaseExecutable'
                        mainClass = 'sample.second'
                        executableBaseName = 'native-second'
                        appxManifest('payload/second.xml')
                        packagePayload('payload/Logo.png', 'Assets/Logo.png')
                    }
                }
            } }
        """.trimIndent())
        // The wrapper keeps the CsWinRT application-host scope contract. This fixture isolates
        // KGP compilation/link/packaging ownership from WinUI deployment and projection loading.
        writeGradleFile(root.resolve("src/commonMain/kotlin/io/github/composefluent/winrt/runtime/WindowsAppSdkBootstrap.kt"), """
            package io.github.composefluent.winrt.runtime
            enum class WinAppPackageIdentity { Packaged, Unpackaged }
            enum class WindowsAppSdkDeploymentMode { None, FrameworkDependent, SelfContained, ExternallyInitialized }
            data class WinAppHostConfiguration(
                val packageIdentity: WinAppPackageIdentity,
                val windowsAppSdkDeployment: WindowsAppSdkDeploymentMode,
            ) {
                companion object {
                    fun fromStagedRuntimeAssets(runtimeAssetsRoot: Any? = null) = WinAppHostConfiguration(WinAppPackageIdentity.Packaged, WindowsAppSdkDeploymentMode.None)
                }
            }
            object WinAppHostScope {
                fun initialize(configuration: WinAppHostConfiguration): AutoCloseable {
                    val unpackaged = configuration.packageIdentity == WinAppPackageIdentity.Unpackaged
                    println("bootstrap=${'$'}unpackaged")
                    return AutoCloseable { }
                }
            }
        """.trimIndent())
        listOf("First", "Second").forEach { name ->
            writeGradleFile(root.resolve("src/commonMain/kotlin/sample/$name.kt"), "package sample\nfun ${name.lowercase()}() = println(\"$name\")")
        }
        listOf("first", "second").forEach { name ->
            writeGradleFile(root.resolve("payload/$name.xml"), manifest(name))
        }
        Files.write(root.resolve("payload/Logo.png"), Base64.getDecoder().decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+jRZkAAAAASUVORK5CYII=",
        ))

        prepareNativeCompiler(root)
        val result = runner(root, "verifyWinAppPackage").build()
        listOf("First", "Second").forEach { name ->
            assertEquals(TaskOutcome.SUCCESS, result.task(":link${name}ReleaseExecutableDesktop")?.outcome)
            assertEquals(TaskOutcome.SUCCESS, result.task(":packageWinApp$name")?.outcome)
            assertEquals(TaskOutcome.SUCCESS, result.task(":verifyWinAppPackage$name")?.outcome)
            val id = "${name.lowercase()}--desktop_main_${name.lowercase()}ReleaseExecutable"
            val packageFile = root.resolve("build/kotlin-winrt/packages/native-variants-$id.msix")
            ZipFile(packageFile.toFile()).use { zip ->
                assertTrue(zip.getEntry("native-${name.lowercase()}.exe") != null)
                assertFalse(zip.getEntry("${name.lowercase()}.exe") != null)
                assertTrue(zip.getEntry("Assets/Logo.png") != null)
                assertFalse(zip.entries().asSequence().any { it.name.startsWith("appxResources/") })
            }
            val executable = root.resolve("build/kotlin-winrt/intermediates/$id/package/native-${name.lowercase()}.exe")
            val process = ProcessBuilder(executable.toString()).directory(root.toFile()).redirectErrorStream(true).start()
            try {
                assertTrue(process.waitFor(20, TimeUnit.SECONDS))
                val output = process.inputStream.bufferedReader().readText()
                assertEquals(output, 0, process.exitValue())
                assertTrue(output, output.contains("bootstrap=false"))
                assertTrue(output, output.lineSequence().any { it.trim() == name })
            } finally {
                if (process.isAlive) process.destroyForcibly()
            }
        }
        val repeated = runner(root, "verifyWinAppPackage", "--info").build()
        assertEquals(repeated.output, TaskOutcome.UP_TO_DATE, repeated.task(":packageWinAppFirst")?.outcome)
        assertEquals(repeated.output, TaskOutcome.UP_TO_DATE, repeated.task(":packageWinAppSecond")?.outcome)
    }

    @Test
    fun runtime_preparation_does_not_capture_application_models_in_configuration_cache() {
        val root = fixture("cached-runtime-preparation")
        writeGradleFile(root.resolve("build.gradle"), """
            plugins { id 'java'; id 'io.github.compose-fluent.windows-toolkit' }
            windows { application {
                mainClass = 'sample.Main'
                jvmRuntimeMode = io.github.composefluent.windows.toolkit.gradle.WinAppJvmRuntimeMode.External
                externalJvmHome = file('${System.getProperty("java.home").replace("\\", "/")}')
                variants {
                    create('first') { variantName = 'jvm:main' }
                    create('second') { variantName = 'jvm:main' }
                }
            } }
        """.trimIndent())
        val first = runner(root, "prepareWinAppJvmRuntimeImage", "--configuration-cache").build()
        assertTrue(first.output, first.output.contains("Configuration cache entry stored"))
        val second = runner(root, "prepareWinAppJvmRuntimeImage", "--configuration-cache").build()
        assertTrue(second.output, second.output.contains("Reusing configuration cache"))
        assertEquals(TaskOutcome.SKIPPED, second.task(":prepareWinAppJvmRuntimeImageFirst")?.outcome)
        assertEquals(TaskOutcome.SKIPPED, second.task(":prepareWinAppJvmRuntimeImageSecond")?.outcome)
    }

    @Test
    fun compatible_jvm_variants_share_runtime_and_authoring_producers_but_keep_materializers() {
        val root = fixture("shared-compatible-jvm-producers")
        val suppliedRuntimeImage = createRuntimeImage(root.resolve("supplied-runtime-image"))
        writeGradleFile(root.resolve("build.gradle"), """
            plugins { id 'java'; id 'io.github.compose-fluent.windows-toolkit' }
            windows { application {
                mainClass = 'sample.Main'
                jvmRuntimeMode = io.github.composefluent.windows.toolkit.gradle.WinAppJvmRuntimeMode.Bundled
                jvmRuntimeImage = file('${suppliedRuntimeImage.toString().replace("\\", "/")}')
                variants {
                    create('first') { variantName = 'jvm:main' }
                    create('second') { variantName = 'jvm:main' }
                }
            } }
            tasks.register('inspectSharedProducers') {
                doLast {
                    def materializers = ['First', 'Second'].collect {
                        tasks.named('prepareWinAppJvmRuntimeImage' + it).get()
                    }
                    def authoringMaterializers = ['First', 'Second'].collect {
                        tasks.named('buildWinRTAuthoringHost' + it).get()
                    }
                    def runtime = materializers.collectMany {
                        it.taskDependencies.getDependencies(it)
                    }.findAll { it.name.startsWith('prepareWinAppJvmRuntimeImageShared') }*.name.unique()
                    def authoring = authoringMaterializers.collectMany {
                        it.taskDependencies.getDependencies(it)
                    }.findAll { it.name.startsWith('buildWinRTAuthoringHostShared') }*.name.unique()
                    assert runtime.size() == 1 : runtime
                    assert authoring.size() == 1 : authoring
                    assert materializers*.outputDirectory*.get()*.asFile*.path.unique().size() == 2
                    assert authoringMaterializers*.outputDirectory*.get()*.asFile*.path.unique().size() == 2
                    ['First', 'Second'].each { suffix ->
                        def materializer = tasks.named('prepareWinAppJvmRuntimeImage' + suffix).get()
                        def authoringMaterializer = tasks.named('buildWinRTAuthoringHost' + suffix).get()
                        assert materializer.taskDependencies.getDependencies(materializer)*.name == runtime*.toString()
                        assert authoringMaterializer.taskDependencies.getDependencies(authoringMaterializer)*.name == authoring*.toString()
                    }
                    println('sharedRuntime=' + runtime)
                    println('sharedAuthoring=' + authoring)
                }
            }
        """.trimIndent())

        val result = runner(root, "inspectSharedProducers").build()

        assertTrue(result.output, result.output.contains("sharedRuntime=[prepareWinAppJvmRuntimeImageShared"))
        assertTrue(result.output, result.output.contains("sharedAuthoring=[buildWinRTAuthoringHostShared"))

        val firstExecution = runner(
            root,
            "prepareWinAppJvmRuntimeImageFirst",
            "prepareWinAppJvmRuntimeImageSecond",
            "buildWinRTAuthoringHostFirst",
            "buildWinRTAuthoringHostSecond",
        ).build()
        val sharedRuntimeTask = firstExecution.tasks.single {
            it.path.startsWith(":prepareWinAppJvmRuntimeImageShared")
        }
        val sharedAuthoringTask = firstExecution.tasks.single {
            it.path.startsWith(":buildWinRTAuthoringHostShared")
        }
        assertEquals(TaskOutcome.SUCCESS, sharedRuntimeTask.outcome)
        assertEquals(TaskOutcome.SUCCESS, sharedAuthoringTask.outcome)
        assertEquals(TaskOutcome.SUCCESS, firstExecution.task(":prepareWinAppJvmRuntimeImageFirst")?.outcome)
        assertEquals(TaskOutcome.SUCCESS, firstExecution.task(":prepareWinAppJvmRuntimeImageSecond")?.outcome)
        assertEquals(TaskOutcome.SUCCESS, firstExecution.task(":buildWinRTAuthoringHostFirst")?.outcome)
        assertEquals(TaskOutcome.SUCCESS, firstExecution.task(":buildWinRTAuthoringHostSecond")?.outcome)

        val repeatedExecution = runner(
            root,
            "prepareWinAppJvmRuntimeImageFirst",
            "prepareWinAppJvmRuntimeImageSecond",
            "buildWinRTAuthoringHostFirst",
            "buildWinRTAuthoringHostSecond",
        ).build()
        assertEquals(TaskOutcome.UP_TO_DATE, repeatedExecution.task(sharedRuntimeTask.path)?.outcome)
        assertEquals(TaskOutcome.UP_TO_DATE, repeatedExecution.task(sharedAuthoringTask.path)?.outcome)
        assertEquals(TaskOutcome.UP_TO_DATE, repeatedExecution.task(":prepareWinAppJvmRuntimeImageFirst")?.outcome)
        assertEquals(TaskOutcome.UP_TO_DATE, repeatedExecution.task(":prepareWinAppJvmRuntimeImageSecond")?.outcome)
        assertEquals(TaskOutcome.UP_TO_DATE, repeatedExecution.task(":buildWinRTAuthoringHostFirst")?.outcome)
        assertEquals(TaskOutcome.UP_TO_DATE, repeatedExecution.task(":buildWinRTAuthoringHostSecond")?.outcome)
    }

    @Test
    fun subproject_authoring_host_schedules_shared_producer_with_configure_on_demand() {
        val root = fixture("on-demand-authoring-host")
        writeGradleFile(root.resolve("settings.gradle"), "rootProject.name = 'on-demand-authoring-host'\ninclude 'app'")
        writeGradleFile(root.resolve("build.gradle"), "")
        writeGradleFile(root.resolve("app/build.gradle"), """
            plugins { id 'java'; id 'io.github.compose-fluent.windows-toolkit' }
            windows { application {
                mainClass = 'sample.Main'
                variants { create('first') { variantName = 'jvm:main' } }
            } }
        """.trimIndent())
        val arguments = arrayOf(":app:buildWinRTAuthoringHostFirst", "--configure-on-demand", "--configuration-cache")
        val first = runner(root, *arguments).build()
        val producer = first.tasks.single { it.path.startsWith(":app:buildWinRTAuthoringHostShared") }
        assertEquals(TaskOutcome.SUCCESS, producer.outcome)
        assertEquals(TaskOutcome.SUCCESS, first.task(":app:buildWinRTAuthoringHostFirst")?.outcome)
        val second = runner(root, *arguments).build()
        assertTrue(second.output, second.output.contains("Reusing configuration cache"))
        assertEquals(TaskOutcome.UP_TO_DATE, second.task(producer.path)?.outcome)
        assertEquals(TaskOutcome.UP_TO_DATE, second.task(":app:buildWinRTAuthoringHostFirst")?.outcome)
    }

    @Test
    fun incompatible_jvm_runtime_modules_keep_separate_runtime_producers() {
        val root = fixture("incompatible-jvm-runtime-producers")
        writeGradleFile(root.resolve("build.gradle"), """
            plugins { id 'java'; id 'io.github.compose-fluent.windows-toolkit' }
            windows { application {
                mainClass = 'sample.Main'
                variants {
                    create('first') {
                        variantName = 'jvm:main'
                        jvmRuntimeModules = ['java.base']
                    }
                    create('second') {
                        variantName = 'jvm:main'
                        jvmRuntimeModules = ['java.base', 'java.logging']
                    }
                }
            } }
            tasks.register('inspectIncompatibleProducers') {
                doLast {
                    def runtime = ['First', 'Second'].collectMany {
                        tasks.named('prepareWinAppJvmRuntimeImage' + it).get()
                            .taskDependencies.getDependencies(tasks.named('prepareWinAppJvmRuntimeImage' + it).get())
                    }.findAll { it.name.startsWith('prepareWinAppJvmRuntimeImageShared') }*.name.unique()
                    def authoring = ['First', 'Second'].collectMany {
                        tasks.named('buildWinRTAuthoringHost' + it).get()
                            .taskDependencies.getDependencies(tasks.named('buildWinRTAuthoringHost' + it).get())
                    }.findAll { it.name.startsWith('buildWinRTAuthoringHostShared') }*.name.unique()
                    assert runtime.size() == 2 : runtime
                    assert authoring.size() == 1 : authoring
                    println('incompatibleRuntime=' + runtime)
                    println('compatibleAuthoring=' + authoring)
                }
            }
        """.trimIndent())

        val result = runner(root, "inspectIncompatibleProducers").build()

        assertTrue(result.output, result.output.contains("incompatibleRuntime=[prepareWinAppJvmRuntimeImageShared"))
        assertTrue(result.output, result.output.contains("compatibleAuthoring=[buildWinRTAuthoringHostShared"))
    }

    @Test
    fun rejects_two_applications_owning_the_same_native_binary() {
        val root = fixture("duplicate-native")
        writeGradleFile(root.resolve("build.gradle"), nativeBuildScript + """
            windows { application {
                mainClass = 'sample.main'
                variants {
                    create('first') { variantName = 'desktop:main:firstReleaseExecutable' }
                    create('second') { variantName = 'desktop:main:firstReleaseExecutable' }
                }
            } }
        """.trimIndent())
        val result = runner(root, "help").buildAndFail()
        assertTrue(result.output, result.output.contains("select the same Native executable"))
    }

    @Test
    fun rejects_explicit_package_output_colliding_with_another_variants_default() {
        val root = fixture("output-conflict")
        writeGradleFile(root.resolve("build.gradle"), """
            plugins { id 'java'; id 'io.github.compose-fluent.windows-toolkit' }
            windows { application {
                mainClass = 'sample.Main'
                variants {
                    create('first') { variantName = 'jvm:main' }
                    create('second') {
                        variantName = 'jvm:main'
                        packageOutputFile = layout.buildDirectory.file('kotlin-winrt/packages/output-conflict-first--jvm_main.msix')
                    }
                }
            } }
        """.trimIndent())
        val result = runner(root, "help").buildAndFail()
        assertTrue(result.output, result.output.contains("share package output"))
    }

    private fun writeRuntimeAbiFixture(root: Path) {
        // These packaging fixtures intentionally replace the runtime with host stubs.
        // Preserve the compiler's resolved-runtime ABI contract in that test-only module.
        writeGradleFile(root.resolve("src/commonMain/kotlin/io/github/composefluent/winrt/runtime/RuntimeAbi.kt"), """
            package io.github.composefluent.winrt.runtime
            const val WINRT_PROJECTION_RUNTIME_ABI_VERSION: Int = ${io.github.composefluent.winrt.runtime.WINRT_PROJECTION_RUNTIME_ABI_VERSION}
            const val WINRT_RUNTIME_IMPLEMENTATION_ABI_VERSION: Int = ${io.github.composefluent.winrt.runtime.WINRT_PROJECTION_RUNTIME_ABI_VERSION}
        """.trimIndent())
    }

    private fun fixture(name: String): Path = Files.createTempDirectory("kotlin-winrt-$name-").also { root ->
        writeGradleFile(root.resolve("settings.gradle"), "rootProject.name = '$name'")
        writeGradleFile(root.resolve("gradle.properties"), """
            org.gradle.jvmargs=-Xmx512m -XX:CICompilerCount=1 -XX:TieredStopAtLevel=1 -Dfile.encoding=UTF-8
            org.gradle.workers.max=1
            kotlin.compiler.execution.strategy=in-process
        """.trimIndent())
    }

    private fun prepareNativeCompiler(root: Path) {
        // TestKit has its own cache. Resolve the consumer compiler and plugin dependencies
        // before packaging, since the offline flag is itself a package task input.
        if (!java.lang.Boolean.getBoolean("winrt.test.offline")) {
            testKit(root).withArguments("compileKotlinDesktop", "--stacktrace").build()
        }
    }

    private fun testKit(root: Path): GradleRunner =
        GradleRunner.create().withProjectDir(root.toFile()).withPluginClasspath()

    private fun runner(root: Path, vararg tasks: String): GradleRunner =
        testKit(root).withArguments(*tasks, "--offline", "--stacktrace")

    private fun writeGradleFile(path: Path, content: String) {
        Files.createDirectories(path.parent)
        Files.writeString(path, content)
    }

    private fun createRuntimeImage(output: Path): Path {
        val javaHome = Path.of(System.getProperty("java.home"))
        val jlink = javaHome.resolve("bin").resolve(if (isWindowsHost()) "jlink.exe" else "jlink")
        assertTrue("Test JVM must provide jlink: $jlink", Files.isRegularFile(jlink))
        val process = ProcessBuilder(
            jlink.toString(),
            "--add-modules",
            "java.base",
            "--strip-debug",
            "--no-header-files",
            "--no-man-pages",
            "--output",
            output.toString(),
        ).redirectErrorStream(true).start()
        val outputText = process.inputStream.bufferedReader().readText()
        assertEquals("jlink output:\n$outputText", 0, process.waitFor())
        return output
    }

    private val nativeBuildScript = """
        plugins { id 'org.jetbrains.kotlin.multiplatform'; id 'io.github.compose-fluent.windows-toolkit' }
        repositories { mavenCentral() }
        kotlin { mingwX64('desktop') { binaries {
            executable('first', [org.jetbrains.kotlin.gradle.plugin.mpp.NativeBuildType.RELEASE])
            executable('second', [org.jetbrains.kotlin.gradle.plugin.mpp.NativeBuildType.RELEASE])
        } } }

    """.trimIndent() + "\n"

    private fun manifest(name: String): String = """
        <Package xmlns="http://schemas.microsoft.com/appx/manifest/foundation/windows10"
                 xmlns:uap="http://schemas.microsoft.com/appx/manifest/uap/windows10"
                 xmlns:rescap="http://schemas.microsoft.com/appx/manifest/foundation/windows10/restrictedcapabilities"
                 IgnorableNamespaces="uap rescap">
          <Identity Name="KotlinWinRT.Test.$name" Publisher="CN=KotlinWinRT" Version="1.0.0.0" ProcessorArchitecture="x64" />
          <Properties><DisplayName>$name</DisplayName><PublisherDisplayName>KotlinWinRT</PublisherDisplayName><Logo>Assets/Logo.png</Logo></Properties>
          <Dependencies><TargetDeviceFamily Name="Windows.Desktop" MinVersion="10.0.17763.0" MaxVersionTested="10.0.26100.0" /></Dependencies>
          <Resources><Resource Language="en-US" /></Resources>
          <Applications><Application Id="App" Executable="$name.exe" EntryPoint="Windows.FullTrustApplication">
            <uap:VisualElements DisplayName="$name" Description="$name" BackgroundColor="transparent" Square150x150Logo="Assets/Logo.png" Square44x44Logo="Assets/Logo.png" />
          </Application></Applications>
          <Capabilities><rescap:Capability Name="runFullTrust" /></Capabilities>
        </Package>
    """.trimIndent()
}
