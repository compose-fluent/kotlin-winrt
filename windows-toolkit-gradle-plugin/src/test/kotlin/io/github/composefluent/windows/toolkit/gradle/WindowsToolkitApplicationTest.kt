@file:OptIn(io.github.composefluent.winrt.runtime.InternalWinRTApi::class)

package io.github.composefluent.windows.toolkit.gradle


import org.gradle.api.Project
import org.gradle.api.artifacts.ProjectDependency
import org.gradle.api.tasks.JavaExec
import org.gradle.api.tasks.PathSensitivity
import org.gradle.testfixtures.ProjectBuilder
import org.gradle.testkit.runner.GradleRunner
import org.gradle.testkit.runner.TaskOutcome
import org.jetbrains.kotlin.gradle.dsl.KotlinMultiplatformExtension
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import java.nio.file.Path
import java.util.Base64

class WindowsToolkitApplicationTest {
    @Test
    fun application_host_compiles_launcher_as_a_separate_incremental_task() {
        val project = ProjectBuilder.builder().withName("sample-app").build()

        project.pluginManager.apply("org.jetbrains.kotlin.multiplatform")
        project.extensions.getByType(KotlinMultiplatformExtension::class.java).jvm("winuiJvm")
        project.pluginManager.apply(KotlinWindowsToolkitPlugin::class.java)
        project.extensions.getByType(WindowsExtension::class.java).application { application ->
            application.mainClass.set("sample.MainKt")
        }

        val launcherTask = project.tasks.named(
            "compileWinAppLauncherWinuiJvmMain",
            BuildWinAppHostTask::class.java,
        ).get()
        val hostTask = project.tasks.named(
            "buildWinAppHostWinuiJvmMain",
            BuildWinAppHostTask::class.java,
        ).get()

        assertTrue(launcherTask.launcherOnly.get())
        val launcherOutput = launcherTask.outputDirectory.get().asFile.toPath().normalize()
        val hostOutput = hostTask.outputDirectory.get().asFile.toPath().normalize()
        // Cleaning either task's output must leave the other task's files intact.
        assertFalse(launcherOutput.startsWith(hostOutput) || hostOutput.startsWith(launcherOutput))
        assertTrue("launcher task must feed the aggregate host", "compileWinAppLauncherWinuiJvmMain" in taskDependencyNames(hostTask))
        assertEquals(
            launcherOutput.resolve("${launcherTask.executableBaseName.get()}.exe"),
            hostTask.launcherExecutable.get().asFile.toPath().normalize(),
        )
    }

    @Test
    fun run_host_is_first_class_typed_task() {
        val project = ProjectBuilder.builder().withName("sample-app").build()

        project.pluginManager.apply("java")
        project.pluginManager.apply(KotlinWindowsToolkitPlugin::class.java)
        project.extensions.getByType(WindowsExtension::class.java).application { application ->
            application.mainClass.set("sample.MainKt")
        }

        val runTask = project.tasks.named("runWinAppHostJvmMain").get()

        val runTaskType = runCatching {
            Class.forName("io.github.composefluent.windows.toolkit.gradle.RunWinAppHostTask")
        }.getOrNull()
        assertTrue("RunWinAppHostTask must be a public Gradle task type.", runTaskType != null)
        assertTrue(runTaskType!!.isInstance(runTask))
        listOf("getArgs", "getJvmArgs", "getEnvironmentVariables", "getWorkingDirectory", "getOutputLog").forEach { methodName ->
            assertTrue(
                "RunWinAppHostTask must expose $methodName.",
                runTaskType.methods.any { method -> method.name == methodName },
            )
        }
    }

    @Test
    fun application_dsl_registers_additional_typed_run_host_tasks() {
        val project = ProjectBuilder.builder().withName("sample-app").build()

        project.pluginManager.apply("java")
        project.pluginManager.apply(KotlinWindowsToolkitPlugin::class.java)
        project.extensions.getByType(WindowsExtension::class.java).application { application ->
            application.mainClass.set("sample.MainKt")
            application.runTask("runWinUISmoke") { task ->
                task.args.add("--smoke")
                task.jvmArgs.add("-Xmx256m")
                task.environmentVariables.put("SMOKE_MODE", "skiko")
                task.outputLog.set(project.layout.buildDirectory.file("reports/winui-smoke.log"))
            }
        }
        project.extensions.getByType(WindowsExtension::class.java).application { application ->
            application.runTask("runWinUIReplay") { task ->
                task.args.add("--replay")
            }
        }

        val smokeTask = project.tasks.named("runWinUISmoke", RunWinAppHostTask::class.java).get()
        val replayTask = project.tasks.named("runWinUIReplay", RunWinAppHostTask::class.java).get()
        val smokeDependencies = taskDependencyNames(smokeTask)

        assertEquals(listOf("--smoke"), smokeTask.args.get())
        assertEquals(listOf("-Xmx256m"), smokeTask.jvmArgs.get())
        assertEquals(mapOf("SMOKE_MODE" to "skiko"), smokeTask.environmentVariables.get())
        assertEquals("winui-smoke.log", smokeTask.outputLog.get().asFile.name)
        assertTrue("runWinUISmoke dependencies: $smokeDependencies", "buildWinAppHostJvmMain" in smokeDependencies)
        assertEquals(listOf("--replay"), replayTask.args.get())
        assertTrue(project.tasks.named("runWinAppHostJvmMain").get() is RunWinAppHostTask)
    }

    @Test
    fun run_host_launch_configuration_participates_in_gradle_task_state() {
        val runTaskType = RunWinAppHostTask::class.java

        listOf("getArgs", "getJvmArgs", "getEnvironmentVariables").forEach { methodName ->
            val method = runTaskType.methods.single { method -> method.name == methodName }
            assertTrue(
                "$methodName must be a Gradle input so different launch modes are not treated as the same run.",
                method.isAnnotationPresent(org.gradle.api.tasks.Input::class.java),
            )
        }
        assertTrue(
            "getHostExecutable must be a Gradle input file.",
            runTaskType.methods.single { method -> method.name == "getHostExecutable" }
                .isAnnotationPresent(org.gradle.api.tasks.InputFile::class.java),
        )
        val workingDirectory = runTaskType.methods.single { method -> method.name == "getWorkingDirectory" }
        assertTrue(
            "getWorkingDirectory must be a Gradle input directory because the host resolves runtime assets relative to it.",
            workingDirectory.isAnnotationPresent(org.gradle.api.tasks.InputDirectory::class.java),
        )
        assertEquals(
            PathSensitivity.RELATIVE,
            workingDirectory.getAnnotation(org.gradle.api.tasks.PathSensitive::class.java).value,
        )
        assertTrue(
            "getOutputLog must be a Gradle output file so each smoke task can own its validation log.",
            runTaskType.methods.single { method -> method.name == "getOutputLog" }
                .isAnnotationPresent(org.gradle.api.tasks.OutputFile::class.java),
        )
        assertTrue(
            "getOutputLog must remain optional for interactive/manual application runs.",
            runTaskType.methods.single { method -> method.name == "getOutputLog" }
                .isAnnotationPresent(org.gradle.api.tasks.Optional::class.java),
        )
    }

    @Test
    fun run_host_and_java_exec_own_runtime_assets_and_pri_lifecycle() {
        val project = ProjectBuilder.builder().withName("sample-app").build()

        project.pluginManager.apply("java")
        project.pluginManager.apply(KotlinWindowsToolkitPlugin::class.java)
        val javaRunTask = project.tasks.register("runSample", JavaExec::class.java).get()
        project.extensions.getByType(WindowsExtension::class.java).application {
            it.packageType.set(WindowsPackageType.None)
        }

        val runHostTask = project.tasks.named("runWinAppHostJvmMain").get()
        val runHostDependencies = taskDependencyNames(runHostTask)
        val javaRunDependencies = taskDependencyNames(javaRunTask)
        val developmentRun = runHostTask as RunWinAppHostTask
        assertEquals("buildWinAppHostJvmMain", developmentRun.developmentBuildTask.get())
        assertTrue(developmentRun.deploymentDirectory.get().asFile.invariantSeparatorsPath.endsWith("/deployments/jvm_main/run/Unpackaged"))
        assertTrue(developmentRun.previewHostExecutable.get().asFile.invariantSeparatorsPath.endsWith("/deployments/jvm_main/preview/Unpackaged/${developmentRun.hostExecutable.get().asFile.name}"))
        assertTrue(developmentRun.workingDirectory.get().asFile != developmentRun.deploymentDirectory.get().asFile)

        assertTrue("runWinAppHost dependencies: $runHostDependencies", "buildWinAppHostJvmMain" in runHostDependencies)
        assertTrue("runSample dependencies: $javaRunDependencies", "stageWinAppPackageJvmMain" in javaRunDependencies)
        assertTrue(
            javaRunTask.jvmArgumentProviders
                .any { provider -> provider.javaClass.name.contains("RuntimeAssetsRootJvmArgumentProvider") },
        )
    }

    @Test
    fun application_plugin_wires_unpacked_java_exec_for_manual_bootstrap() {
        val project = ProjectBuilder.builder().withName("sample-app").build()

        project.pluginManager.apply("java")
        project.pluginManager.apply(KotlinWindowsToolkitPlugin::class.java)
        val runTask = project.tasks.register("runSample", JavaExec::class.java).get()
        project.extensions.getByType(WindowsExtension::class.java).application {
            it.packageType.set(WindowsPackageType.None)
        }

        val stageTask = project.tasks.named("stageWinAppPackageJvmMain").get()

        assertTrue(runTask.taskDependencies.getDependencies(runTask).contains(stageTask))
        assertTrue(
            runTask.jvmArgumentProviders
                .any { provider -> provider.javaClass.name.contains("RuntimeAssetsRootJvmArgumentProvider") },
        )
    }

    @Test
    fun packaged_application_plugin_does_not_wire_java_exec_for_unpackaged_bootstrap() {
        val project = ProjectBuilder.builder().withName("sample-app").build()

        project.pluginManager.apply("java")
        project.pluginManager.apply(KotlinWindowsToolkitPlugin::class.java)
        val runTask = project.tasks.register("runSample", JavaExec::class.java).get()
        project.extensions.getByType(WindowsExtension::class.java).application { application ->
            application.packageType.set(WindowsPackageType.Packaged)
        }

        val dependencies = runTask.taskDependencies.getDependencies(runTask).map { it.name }

        assertFalse("stageWinAppPackageJvmMain" in dependencies)
        assertFalse(
            runTask.jvmArgumentProviders
                .any { provider -> provider.javaClass.name.contains("RuntimeAssetsRootJvmArgumentProvider") },
        )
    }

    @Test
    fun application_plugin_passes_runtime_assets_root_to_java_exec() {
        val projectDir = Files.createTempDirectory("kotlin-winrt-javaexec-assets-test-")
        writeMinimalGradleFixture(projectDir, "kotlin-winrt-javaexec-assets-test")
        writeGradleFile(
            projectDir.resolve("build.gradle"),
            """
            plugins {
                id "java"
                id "io.github.compose-fluent.windows-toolkit"
            }

            windows {
                application {
                    packageType.set io.github.composefluent.windows.toolkit.gradle.WindowsPackageType.None
                    generateProjectPri = false
                }
            }

            tasks.register("runSample", JavaExec) {
                classpath = sourceSets.main.runtimeClasspath
                mainClass.set "sample.Main"
            }
            """.trimIndent(),
        )
        val source = projectDir.resolve("src/main/java/sample/Main.java")
        Files.createDirectories(source.parent)
        Files.writeString(
            source,
            """
            package sample;

            public final class Main {
                public static void main(String[] args) {
                    System.out.println("runtimeAssetsRoot=" + System.getProperty("kotlin.winrt.runtimeAssetsRoot"));
                }
            }
            """.trimIndent(),
        )

        val result = GradleRunner.create()
            .withProjectDir(projectDir.toFile())
            .withPluginClasspath()
            .withArguments("runSample", "--stacktrace")
            .forwardOutput()
            .build()

        assertEquals(TaskOutcome.SUCCESS, result.task(":stageWinAppPackageJvmMain")?.outcome)
        assertEquals(TaskOutcome.SUCCESS, result.task(":runSample")?.outcome)
        val actualRuntimeAssetsRoot = result.output
            .lineSequence()
            .firstOrNull { it.startsWith("runtimeAssetsRoot=") }
            ?.substringAfter("runtimeAssetsRoot=")
            ?.let { Path.of(it).toAbsolutePath().normalize() }
        val expectedRuntimeAssetsRoot = projectDir
            .resolve("build/kotlin-winrt/intermediates/jvm_main/package")
            .toAbsolutePath()
            .normalize()
        assertTrue(
            result.output,
            actualRuntimeAssetsRoot != null,
        )
        assertEquals(expectedRuntimeAssetsRoot, actualRuntimeAssetsRoot)
    }

    @Test
    fun application_packaging_only_nuget_does_not_expand_projection_surface() {
        val projectDir = Files.createTempDirectory("kotlin-winrt-packaging-only-test-")
        val nugetRoot = projectDir.resolve("nuget")
        writeWindowsAppSdkPackage(
            nugetRoot = nugetRoot,
            packageId = "Microsoft.WindowsAppSDK",
            version = "1.8.260416003",
        )
        writeFixtureSettings(projectDir, "kotlin-winrt-packaging-only-test")
        writeGradleFile(
            projectDir.resolve("gradle.properties"),
            """
            org.gradle.jvmargs=-Xmx384m -XX:CICompilerCount=1 -XX:TieredStopAtLevel=1 -Dfile.encoding=UTF-8
            org.gradle.daemon=false
            org.gradle.workers.max=1
            """.trimIndent(),
        )
        writeGradleFile(
            projectDir.resolve("build.gradle"),
            """
            plugins {
                id "io.github.compose-fluent.windows-toolkit"
            }

            windows {
                winAppCliExecutable.set "${writeWinAppRestoreFixture(nugetRoot).toString().replace("\\", "/")}"
                packageReferences {
                    restoreNuGetPackages = true
                    nugetPackage "Microsoft.WindowsAppSDK", "1.8.260416003"
                }
                application { windowsAppSdkDeployment.set(io.github.composefluent.windows.toolkit.gradle.WindowsAppSdkDeployment.SelfContained) }
            }
            """.trimIndent(),
        )

        val result = GradleRunner.create()
            .withProjectDir(projectDir.toFile())
            .withPluginClasspath()
            .withArguments("generateWinRTProjections", "--stacktrace")
            .forwardOutput()
            .build()

        assertEquals(TaskOutcome.SUCCESS, result.task(":generateWinRTProjections")?.outcome)
        val outputRoot = projectDir.resolve("build/generated/kotlin-winrt/src/jvmMain/kotlin")
        assertFalse(Files.exists(outputRoot.resolve("microsoft")))
        assertTrue(Files.isRegularFile(outputRoot.resolve("kotlin-winrt-authoring/metadata-index.tsv")))
    }

    @Test
    fun application_plugin_snapshots_existing_nuget_package_content_roots_for_runtime_staging() {
        val project = ProjectBuilder.builder().build()
        val globalPackagesRoot = project.layout.buildDirectory.dir("nuget").get().asFile.toPath()
        val packageRoot = globalPackagesRoot.resolve("sample.package").resolve("1.0.0")
        Files.createDirectories(packageRoot)
        Files.writeString(
            packageRoot.resolve("Sample.Package.nuspec"),
            """
            <package>
              <metadata>
                <id>Sample.Package</id>
                <version>1.0.0</version>
              </metadata>
            </package>
            """.trimIndent(),
        )
        Files.writeString(packageRoot.resolve("Sample.Package.dll"), "dll")

        project.pluginManager.apply(KotlinWindowsToolkitPlugin::class.java)
        project.extensions.getByType(WindowsExtension::class.java).apply {
            application {}
            packageReferences { packageReferences ->
                packageReferences.nugetPackage("Sample.Package", "1.0.0")
            }
        }

        val restore = project.tasks.named("restoreWinAppDependencies", RestoreWinAppDependenciesTask::class.java).get()
        val lock = restore.winmdLockFile.get().asFile.toPath()
        Files.createDirectories(lock.parent)
        Files.writeString(lock, """
            {"schema":3,"nuget_cache_dir":"${globalPackagesRoot.toString().replace("\\", "/")}",
             "packages":[{"name":"Sample.Package","version":"1.0.0","winmds":[]}]}
        """.trimIndent())
        val task = project.tasks.named("stageWindowsPackageRuntimeAssetsJvmMain", StageWindowsPackageRuntimeAssetsTask::class.java).get()

        task.winAppRestoreLockFiles.setFrom(lock.toFile())
        assertTrue(
            task.restoredNuGetPackageContentFiles.files.any {
                it.toPath().toAbsolutePath().normalize() == packageRoot.toAbsolutePath().normalize()
            },
        )
    }

    @Test
    fun application_plugin_wires_runtime_nuget_resolution_manifest_into_runtime_staging() {
        val project = ProjectBuilder.builder().build()

        project.pluginManager.apply(KotlinWindowsToolkitPlugin::class.java)
        project.extensions.getByType(WindowsExtension::class.java).apply {
            application {}
            packageReferences { packageReferences -> packageReferences.nugetPackage("Sample.Package", "1.0.0") }
        }

        val resolveTask = project.tasks.named(
            "resolveWinRTRuntimeNuGetPackagesJvmMain",
            ResolveWinRTRuntimeNuGetPackagesTask::class.java,
        ).get()
        val stageTask = project.tasks.named("stageWindowsPackageRuntimeAssetsJvmMain", StageWindowsPackageRuntimeAssetsTask::class.java).get()

        assertTrue(
            stageTask.taskDependencies.getDependencies(stageTask).any { it.name == "resolveWinRTRuntimeNuGetPackagesJvmMain" },
        )
        assertTrue(stageTask.resolvedNuGetPackageManifestFiles.files.contains(resolveTask.outputFile.get().asFile))
    }

    @Test
    fun runtime_nuget_resolution_manifest_rejects_missing_package_roots() {
        val manifest = Files.createTempFile("kotlin-winrt-runtime-nuget-packages-", ".json")
        Files.writeString(
            manifest,
            """
            {
              "model": "winrt-runtime-nuget-packages"
            }
            """.trimIndent(),
        )

        val error = runCatching { readResolvedRuntimeNuGetPackageRoots(manifest.toFile()) }.exceptionOrNull()

        assertTrue(error is IllegalArgumentException)
        assertTrue(
            error!!.message.orEmpty(),
            error.message.orEmpty().contains("is missing packageRoots"),
        )
    }

    @Test
    fun plugin_registers_compiler_plugin_dependency_for_late_kmp_compiler_plugin_classpath_configurations() {
        val project = ProjectBuilder.builder().build()

        project.pluginManager.apply(KotlinWindowsToolkitPlugin::class.java)
        project.pluginManager.apply("org.jetbrains.kotlin.multiplatform")
        val targetConfiguration = project.configurations.create("kotlinCompilerPluginClasspathWinuiJvm")

        assertTrue(targetConfiguration.dependencies.isNotEmpty())
        assertHasKotlinWinRTClasspathDependency(targetConfiguration.dependencies, "callsite-contract")
        assertHasKotlinWinRTClasspathDependency(targetConfiguration.dependencies, "callsite-lowering")
        assertHasKotlinWinRTClasspathDependency(targetConfiguration.dependencies, "winrt-runtime-contracts")
        assertDoesNotHaveKotlinWinRTClasspathDependency(targetConfiguration.dependencies, "winrt-runtime")
        assertDoesNotHaveKotlinWinRTClasspathDependency(targetConfiguration.dependencies, "winrt-authoring")
        assertHasExternalDependency(
            targetConfiguration.dependencies,
            group = "org.jetbrains.kotlinx",
            name = "kotlinx-serialization-core-jvm",
            version = "1.9.0",
        )
        assertHasExternalDependency(
            targetConfiguration.dependencies,
            group = "org.jetbrains.kotlinx",
            name = "kotlinx-serialization-json-jvm",
            version = "1.9.0",
        )
    }

    @Test
    fun application_plugin_collects_only_dependencies_with_kotlin_winrt_identity_metadata() {
        val root = ProjectBuilder.builder().withName("root").build()
        val library = ProjectBuilder.builder().withName("library").withParent(root).build()
        val runtime = ProjectBuilder.builder().withName("runtime").withParent(root).build()
        val application = ProjectBuilder.builder().withName("application").withParent(root).build()

        library.pluginManager.apply(KotlinWindowsToolkitPlugin::class.java)
        runtime.pluginManager.apply("java")
        application.pluginManager.apply("java")
        application.pluginManager.apply(KotlinWindowsToolkitPlugin::class.java)
        application.extensions.getByType(WindowsExtension::class.java).application {}
        application.dependencies.add("implementation", application.dependencies.project(mapOf("path" to ":library")))
        application.dependencies.add("implementation", application.dependencies.project(mapOf("path" to ":runtime")))

        val identityConfiguration = application.configurations.getByName("${KOTLIN_WINRT_IDENTITY_CONFIGURATION}ApplicationJvmMain")
        assertEquals(
            listOf(":library"),
            identityConfiguration.dependencies.withType(ProjectDependency::class.java).map { dependency -> dependency.path },
        )
        val applicationIdentityTask = application.tasks.named(
            "generateWinAppIdentityJvmMain",
            GenerateWinAppIdentityTask::class.java,
        ).get()

        assertTrue(applicationIdentityTask.dependencyIdentityFiles.files.isNotEmpty())
    }

    @Test
    fun application_plugin_tracks_kmp_source_set_project_dependencies_before_identity_resolution() {
        val root = ProjectBuilder.builder().withName("root").build()
        val library = ProjectBuilder.builder().withName("library").withParent(root).build()
        val runtime = ProjectBuilder.builder().withName("runtime").withParent(root).build()
        val application = ProjectBuilder.builder().withName("application").withParent(root).build()

        library.pluginManager.apply("org.jetbrains.kotlin.multiplatform")
        library.pluginManager.apply(KotlinWindowsToolkitPlugin::class.java)
        application.pluginManager.apply("org.jetbrains.kotlin.multiplatform")
        application.pluginManager.apply(KotlinWindowsToolkitPlugin::class.java)
        application.extensions.getByType(WindowsExtension::class.java).application {}
        application.extensions.configure(
            org.jetbrains.kotlin.gradle.dsl.KotlinMultiplatformExtension::class.java,
        ) { kotlin ->
            kotlin.jvm("winuiJvm")
            kotlin.sourceSets.named("commonMain").configure { sourceSet ->
                sourceSet.dependencies {
                    implementation(project(mapOf("path" to ":library")))
                    implementation(project(mapOf("path" to ":runtime")))
                }
            }
        }

        val identityConfiguration = application.configurations.getByName("${KOTLIN_WINRT_IDENTITY_CONFIGURATION}ApplicationWinuiJvmMain")
        assertEquals(
            listOf(":library", ":runtime"),
            identityConfiguration.dependencies.withType(ProjectDependency::class.java).map { dependency -> dependency.path },
        )
        val applicationIdentityTask = application.tasks.named(
            "generateWinAppIdentityWinuiJvmMain",
            GenerateWinAppIdentityTask::class.java,
        ).get()

        assertTrue(applicationIdentityTask.dependencyIdentityFiles.files.isNotEmpty())
    }

    @Test
    fun application_identity_excludes_runtime_and_authoring_implementation_projects() {
        val root = ProjectBuilder.builder().withName("root").build()
        ProjectBuilder.builder().withName("winrt-runtime").withParent(root).build()
        ProjectBuilder.builder().withName("winrt-authoring").withParent(root).build()
        val library = ProjectBuilder.builder().withName("library").withParent(root).build()
        val application = ProjectBuilder.builder().withName("application").withParent(root).build()

        library.pluginManager.apply(KotlinWindowsToolkitPlugin::class.java)
        application.pluginManager.apply("org.jetbrains.kotlin.multiplatform")
        application.pluginManager.apply(KotlinWindowsToolkitPlugin::class.java)
        application.extensions.getByType(WindowsExtension::class.java).application {}
        application.extensions.configure(
            org.jetbrains.kotlin.gradle.dsl.KotlinMultiplatformExtension::class.java,
        ) { kotlin ->
            kotlin.jvm("winuiJvm")
            kotlin.sourceSets.named("commonMain").configure { sourceSet ->
                sourceSet.dependencies {
                    implementation(project(mapOf("path" to ":library")))
                    implementation(project(mapOf("path" to ":winrt-runtime")))
                    implementation(project(mapOf("path" to ":winrt-authoring")))
                }
            }
        }

        val identityConfiguration = application.configurations.getByName(
            "${KOTLIN_WINRT_IDENTITY_CONFIGURATION}ApplicationWinuiJvmMain",
        )
        assertEquals(
            listOf(":library"),
            identityConfiguration.dependencies.withType(ProjectDependency::class.java).map { dependency -> dependency.path },
        )
    }

    @Test
    fun application_plugin_wires_runtime_assets_into_java_resources() {
        val project = ProjectBuilder.builder().build()

        project.pluginManager.apply(KotlinWindowsToolkitPlugin::class.java)
        project.extensions.getByType(WindowsExtension::class.java).application {
            it.packageType.set(WindowsPackageType.None)
        }
        project.pluginManager.apply("java")

        val processResources = project.tasks.named("processResources").get()
        val dependencies = processResources.taskDependencies.getDependencies(processResources).map { it.name }
        assertTrue("stageWinAppPackageJvmMain" in dependencies)
    }

    @Test
    fun packaged_application_plugin_does_not_wire_appx_payload_into_java_resources() {
        val project = ProjectBuilder.builder().build()

        project.pluginManager.apply(KotlinWindowsToolkitPlugin::class.java)
        project.extensions.getByType(WindowsExtension::class.java).application { application ->
            application.packageType.set(WindowsPackageType.Packaged)
        }
        project.pluginManager.apply("java")

        val processResources = project.tasks.named("processResources").get()
        val dependencies = processResources.taskDependencies.getDependencies(processResources).map { it.name }
        assertFalse("stageWinAppPackageJvmMain" in dependencies)
    }

    @Test
    fun packaged_application_plugin_wires_the_configured_winapp_cli_through_restore_package_and_verify() {
        val project = ProjectBuilder.builder().build()

        project.pluginManager.apply(KotlinWindowsToolkitPlugin::class.java)
        val extension = project.extensions.getByType(WindowsExtension::class.java)
        extension.winAppCliExecutable.set("C:/tools/winapp.cmd")
        extension.application { application -> application.packageType.set(WindowsPackageType.Packaged) }
        project.pluginManager.apply("application")

        val configurationTask = project.tasks
            .named("generateWinAppConfiguration", GenerateWinAppConfigurationTask::class.java)
            .get()
        val restoreTask = project.tasks
            .named("restoreWinAppDependencies", RestoreWinAppDependenciesTask::class.java)
            .get()
        val packageTask = project.tasks
            .named("packageWinAppJvmMain", PackageWinAppTask::class.java)
            .get()
        val applicationHostTask = project.tasks
            .named("buildWinAppHostJvmMain", BuildWinAppHostTask::class.java)
            .get()
        val stagePackageTask = project.tasks
            .named("stageWinAppPackageJvmMain", StageWinAppPackageTask::class.java)
            .get()
        val verifyTask = project.tasks
            .named("verifyWinAppPackageJvmMain", VerifyWinAppPackageTask::class.java)
            .get()
        val signingTask = project.tasks
            .named("signWinAppPackageJvmMain", SignWinAppPackageTask::class.java)
            .get()

        assertTrue(configurationTask.includeToolingPackages.get())
        assertTrue(restoreTask.includeToolingPackages.get())
        assertEquals("C:/tools/winapp.cmd", restoreTask.winAppCliExecutable.get())
        assertEquals("C:/tools/winapp.cmd", packageTask.winAppCliExecutable.get())
        assertEquals("C:/tools/winapp.cmd", verifyTask.winAppCliExecutable.get())
        assertEquals("C:/tools/winapp.cmd", stagePackageTask.winAppSdkTools.executable.get())
        assertEquals("C:/tools/winapp.cmd", signingTask.winAppSdkTools.executable.get())
        assertFalse(
            project.tasks.named("stageWindowsPackageRuntimeAssetsJvmMain", StageWindowsPackageRuntimeAssetsTask::class.java)
                .get()
                .includeFrameworkRuntimeAssets.get(),
        )
        assertFalse(stagePackageTask.includeFrameworkPackageDependencies.get())
        assertEquals("", packageTask.makeAppxExecutable.get())
        assertEquals("", verifyTask.makeAppxExecutable.get())
        assertTrue("restoreWinAppDependencies" in taskDependencyNames(packageTask))
        assertEquals(applicationHostTask.outputDirectory.get(), packageTask.packageDirectory.get())
        assertTrue("buildWinAppHostJvmMain" in taskDependencyNames(packageTask))
        assertEquals(listOf("test.exe"), stagePackageTask.deferredManifestPayloadPaths.get())
    }

    @Test
    fun packaged_application_task_uses_its_mingw_layout_when_native_and_jvm_targets_exist() {
        val project = ProjectBuilder.builder().withName("sample-app").build()

        project.pluginManager.apply("org.jetbrains.kotlin.multiplatform")
        project.extensions.getByType(KotlinMultiplatformExtension::class.java).apply {
            jvm("winuiJvm")
            mingwX64("winuiMingw") {
                binaries {
                    executable()
                }
            }
        }
        project.pluginManager.apply(KotlinWindowsToolkitPlugin::class.java)
        project.extensions.getByType(WindowsExtension::class.java).application { application ->
            application.mainClass.set("sample.MainKt")
            application.packageType.set(WindowsPackageType.Packaged)
        }

        val packageTask = project.tasks
            .named("packageWinAppWinuiMingwMainReleaseExecutable", PackageWinAppTask::class.java)
            .get()
        val nativeLayoutTask = project.tasks
            .named("stageWinAppPackageWinuiMingwMainReleaseExecutable", StageWinAppPackageTask::class.java)
            .get()

        assertEquals(nativeLayoutTask.outputDirectory.get(), packageTask.packageDirectory.get())
        assertFalse("buildWinAppHost" in taskDependencyNames(packageTask))
        assertTrue(nativeLayoutTask.deferredManifestPayloadPaths.get().isEmpty())
        val assets = project.tasks.getByName("stageWindowsPackageRuntimeAssetsWinuiMingwMainReleaseExecutable")
        val owners = taskDependencyNames(assets)
        assertTrue(owners.toString(), "validateCompileKotlinWinuiMingwWinRTAuthoredCandidates" in owners)
        assertFalse(owners.toString(), "generateWinRTProjections" in owners)
        assertFalse(owners.toString(), "validateCompileKotlinWinuiJvmWinRTAuthoredCandidates" in owners)
    }

    @Test
    fun winapp_cli_packaged_framework_dependent_application_declares_framework_dependencies() {
        // Windows App SDK AppXReference.props declares the runtime framework;
        // switching packaging tools must not remove that deployment contract.
        val project = ProjectBuilder.builder().build()
        project.pluginManager.apply(KotlinWindowsToolkitPlugin::class.java)
        project.extensions.getByType(WindowsExtension::class.java).application { application ->
            application.packageType.set(WindowsPackageType.Packaged)
            application.frameworkDependent()
        }
        project.pluginManager.apply("application")
        val stage = project.tasks.named("stageWinAppPackageJvmMain", StageWinAppPackageTask::class.java).get()
        assertTrue(stage.includeFrameworkPackageDependencies.get())
    }

    @Test
    fun application_plugin_accepts_gradle_application_distribution_model() {
        val project = ProjectBuilder.builder().build()

        project.pluginManager.apply(KotlinWindowsToolkitPlugin::class.java)
        val packageOutput = project.layout.buildDirectory.file("custom/Contoso.msix")
        val signedPackageOutput = project.layout.buildDirectory.file("custom/Contoso-signed.msix")
        val signingCertificate = project.layout.buildDirectory.file("certificates/contoso.pfx")
        project.extensions.getByType(WindowsExtension::class.java).application { application ->
            application.packageType.set(WindowsPackageType.Packaged)
            application.frameworkDependent()
            application.packageOutputFile.set(packageOutput)
            application.makeAppxExecutable.set("C:/Windows Kits/10/bin/makeappx.exe")
            application.generatePackage.set(false)
            application.signedPackageOutputFile.set(signedPackageOutput)
            application.signPackage.set(true)
            application.signToolExecutable.set("C:/Windows Kits/10/bin/signtool.exe")
            application.signingCertificateThumbprint.set("ABCDEF")
            application.signingCertificateFile.set(signingCertificate)
            application.signingCertificatePassword.set("secret")
            application.signingTimestampUrl.set("http://timestamp.example.test")
            application.signingHashAlgorithm.set("SHA384")
            application.installPackage.set(true)
            application.installPowerShellExecutable.set("C:/Windows/System32/WindowsPowerShell/v1.0/powershell.exe")
            application.installForceApplicationShutdown.set(false)
            application.packagePayload("build/libs/app.jar", "App/app.jar")
        }
        project.pluginManager.apply("application")

        assertEquals(
            WindowsPackageType.Packaged,
            project.extensions.getByType(WindowsExtension::class.java).application.packageType.get(),
        )
        project.tasks.named("stageWindowsPackageRuntimeAssetsJvmMain", StageWindowsPackageRuntimeAssetsTask::class.java).get()
        project.tasks.named("stageWinAppPackageJvmMain", StageWinAppPackageTask::class.java).get()
        val packageTask = project.tasks.named("packageWinAppJvmMain", PackageWinAppTask::class.java).get()
        assertEquals(packageOutput.get().asFile, packageTask.outputFile.get().asFile)
        assertEquals("C:/Windows Kits/10/bin/makeappx.exe", packageTask.makeAppxExecutable.get())
        assertEquals(false, packageTask.generatePackage.get())
        val verifyTask = project.tasks.named("verifyWinAppPackageJvmMain", VerifyWinAppPackageTask::class.java).get()
        assertEquals(packageOutput.get().asFile, verifyTask.packageFile.get().asFile)
        assertEquals("C:/Windows Kits/10/bin/makeappx.exe", verifyTask.makeAppxExecutable.get())
        assertEquals(true, verifyTask.verifyPackage.get())
        val stagePackageTask =
            project.tasks.named("stageWinAppPackageJvmMain", StageWinAppPackageTask::class.java).get()
        assertTrue(stagePackageTask.includeFrameworkPackageDependencies.get())
        assertTrue(stagePackageTask.packagePayloadFiles.files.any { it.path.replace("\\", "/").endsWith("build/libs/app.jar") })
        assertTrue(stagePackageTask.projectPriTargetPaths.get().values.contains("App/app.jar"))
        val signTask = project.tasks.named("signWinAppPackageJvmMain", SignWinAppPackageTask::class.java).get()
        assertEquals(packageOutput.get().asFile, signTask.inputPackageFile.get().asFile)
        assertEquals(signedPackageOutput.get().asFile, signTask.outputFile.get().asFile)
        assertEquals(true, signTask.signPackage.get())
        assertEquals("C:/Windows Kits/10/bin/signtool.exe", signTask.signToolExecutable.get())
        assertEquals("ABCDEF", signTask.signingCertificateThumbprint.get())
        assertEquals(signingCertificate.get().asFile, signTask.signingCertificateFile.get().asFile)
        assertEquals("secret", signTask.signingCertificatePassword.get())
        assertEquals("http://timestamp.example.test", signTask.signingTimestampUrl.get())
        assertEquals("SHA384", signTask.signingHashAlgorithm.get())
        val installTask =
            project.tasks.named("installWinAppPackageJvmMain", InstallWinAppPackageTask::class.java).get()
        assertEquals(signedPackageOutput.get().asFile, installTask.packageFile.get().asFile)
        assertEquals(true, installTask.installPackage.get())
        assertEquals(
            "C:/Windows/System32/WindowsPowerShell/v1.0/powershell.exe",
            installTask.powerShellExecutable.get(),
        )
        assertEquals(false, installTask.forceApplicationShutdown.get())
        project.extensions.getByType(org.gradle.api.distribution.DistributionContainer::class.java).getByName("main")
    }

    @Test
    fun application_install_task_uses_unsigned_package_when_signing_is_disabled() {
        val project = ProjectBuilder.builder().build()

        project.pluginManager.apply(KotlinWindowsToolkitPlugin::class.java)
        val packageOutput = project.layout.buildDirectory.file("custom/UnsignedInstall.msix")
        val signedPackageOutput = project.layout.buildDirectory.file("custom/UnsignedInstall-signed.msix")
        project.extensions.getByType(WindowsExtension::class.java).application { application ->
            application.packageType.set(WindowsPackageType.Packaged)
            application.packageOutputFile.set(packageOutput)
            application.signedPackageOutputFile.set(signedPackageOutput)
            application.signPackage.set(false)
            application.installPackage.set(true)
        }
        project.pluginManager.apply("application")

        val signTask = project.tasks.named("signWinAppPackageJvmMain", SignWinAppPackageTask::class.java).get()
        val installTask =
            project.tasks.named("installWinAppPackageJvmMain", InstallWinAppPackageTask::class.java).get()

        assertEquals(false, signTask.signPackage.get())
        assertFalse(signTask.onlyIf.isSatisfiedBy(signTask))
        assertEquals(packageOutput.get().asFile, installTask.packageFile.get().asFile)
        assertEquals(true, installTask.installPackage.get())
        assertTrue(installTask.onlyIf.isSatisfiedBy(installTask))
    }

    @Test
    fun application_install_task_uses_explicit_install_package_file() {
        val project = ProjectBuilder.builder().build()

        project.pluginManager.apply(KotlinWindowsToolkitPlugin::class.java)
        val packageOutput = project.layout.buildDirectory.file("custom/Default.msix")
        val signedPackageOutput = project.layout.buildDirectory.file("custom/Default-signed.msix")
        val installPackageFile = project.layout.buildDirectory.file("custom/InstallOverride.msix")
        project.extensions.getByType(WindowsExtension::class.java).application { application ->
            application.packageType.set(WindowsPackageType.Packaged)
            application.packageOutputFile.set(packageOutput)
            application.signedPackageOutputFile.set(signedPackageOutput)
            application.installPackageFile.set(installPackageFile)
            application.signPackage.set(true)
            application.installPackage.set(true)
        }
        project.pluginManager.apply("application")

        val installTask =
            project.tasks.named("installWinAppPackageJvmMain", InstallWinAppPackageTask::class.java).get()

        assertEquals(installPackageFile.get().asFile, installTask.packageFile.get().asFile)
        assertEquals(true, installTask.installPackage.get())
        assertTrue(installTask.onlyIf.isSatisfiedBy(installTask))
    }

    @Test
    fun application_packaging_tasks_are_enabled_in_default_packaged_mode() {
        val project = ProjectBuilder.builder().build()

        project.pluginManager.apply(KotlinWindowsToolkitPlugin::class.java)
        project.extensions.getByType(WindowsExtension::class.java).application {
            it.signPackage.set(true)
            it.installPackage.set(true)
        }

        val packageTask = project.tasks.named("packageWinAppJvmMain", PackageWinAppTask::class.java).get()
        val verifyTask = project.tasks.named("verifyWinAppPackageJvmMain", VerifyWinAppPackageTask::class.java).get()
        val signTask = project.tasks.named("signWinAppPackageJvmMain", SignWinAppPackageTask::class.java).get()
        val installTask =
            project.tasks.named("installWinAppPackageJvmMain", InstallWinAppPackageTask::class.java).get()

        assertEquals(
            WindowsPackageType.Packaged,
            project.extensions.getByType(WindowsExtension::class.java).application.packageType.get(),
        )
        assertTrue(packageTask.onlyIf.isSatisfiedBy(packageTask))
        assertTrue(verifyTask.onlyIf.isSatisfiedBy(verifyTask))
        assertTrue(signTask.onlyIf.isSatisfiedBy(signTask))
        assertTrue(installTask.onlyIf.isSatisfiedBy(installTask))
    }

    @Test
    fun application_identity_task_writes_dependency_identity_paths() {
        val project = ProjectBuilder.builder().build()
        val dependencyIdentity = project.layout.buildDirectory.file("dependency/kotlin-winrt.json").get().asFile
        Files.createDirectories(dependencyIdentity.toPath().parent)
        Files.writeString(dependencyIdentity.toPath(), "{}")

        val task = project.tasks.register(
            "applicationIdentity",
            GenerateWinAppIdentityTask::class.java,
        ) { registeredTask ->
            registeredTask.outputFile.set(project.layout.buildDirectory.file("application/kotlin-winrt-application.json"))
            registeredTask.metadataInputs.set(listOf("sdk+"))
            registeredTask.includeNamespaces.set(listOf("Windows.Foundation"))
            registeredTask.includeTypes.set(listOf("Windows.Foundation.IStringable"))
            registeredTask.excludeNamespaces.set(emptyList())
            registeredTask.excludeTypes.set(emptyList())
            registeredTask.additionExcludeNamespaces.set(listOf("Microsoft.UI.Xaml"))
            registeredTask.includeWindowsSdkExtensions.set(false)
            registeredTask.nugetPackages.set(listOf("Microsoft.WindowsAppSDK.WinUI@1.8.251105000"))
            registeredTask.runtimeAssets.set(listOf("SimpleMathComponent.dll"))
            registeredTask.dependencyIdentityFiles.from(dependencyIdentity)
        }.get()
        task.generate()

        val json = Files.readString(task.outputFile.get().asFile.toPath())
        assertTrue(json.contains("\"model\": \"application\""))
        assertTrue(json.contains("\"metadataInputs\": [\"sdk+\"]"))
        assertTrue(json.contains("\"nugetPackages\": [\"Microsoft.WindowsAppSDK.WinUI@1.8.251105000\"]"))
        assertTrue(json.contains("\"runtimeAssets\": [\"SimpleMathComponent.dll\"]"))
        assertTrue(json.contains("\"additionExcludeNamespaces\": [\"Microsoft.UI.Xaml\"]"))
        assertTrue(json.contains(dependencyIdentity.absolutePath.replace("\\", "\\\\")))
    }

    @Test
    fun runtime_assets_task_stages_local_component_assets_from_application_and_dependency_identity() {
        val project = ProjectBuilder.builder().build()
        val appDll = project.layout.buildDirectory.file("component/AppComponent.dll").get().asFile.toPath()
        val appWinmd = project.layout.buildDirectory.file("component/AppComponent.winmd").get().asFile.toPath()
        val appHostManifest = project.layout.buildDirectory.file("component/AppComponent.host.json").get().asFile.toPath()
        val appJar = project.layout.buildDirectory.file("component/AppComponent.jar").get().asFile.toPath()
        val appHostDll = project.layout.buildDirectory.file("component/AppComponentHost.dll").get().asFile.toPath()
        val dependencyDll = project.layout.buildDirectory.file("dependency/DependencyComponent.dll").get().asFile.toPath()
        val dependencyWinmd = project.layout.buildDirectory.file("dependency/DependencyComponent.winmd").get().asFile.toPath()
        val dependencyHostManifest = project.layout.buildDirectory.file("dependency/DependencyComponent.host.json").get().asFile.toPath()
        val dependencyJar = project.layout.buildDirectory.file("dependency/DependencyComponent.jar").get().asFile.toPath()
        Files.createDirectories(appDll.parent)
        Files.createDirectories(appWinmd.parent)
        Files.createDirectories(appHostManifest.parent)
        Files.createDirectories(appJar.parent)
        Files.createDirectories(appHostDll.parent)
        Files.createDirectories(dependencyDll.parent)
        Files.createDirectories(dependencyWinmd.parent)
        Files.createDirectories(dependencyHostManifest.parent)
        Files.createDirectories(dependencyJar.parent)
        Files.writeString(appDll, "app")
        Files.writeString(appWinmd, "app-winmd")
        Files.writeString(
            appHostManifest,
            """{"assemblyName":"AppComponent","hostExportsClass":"io.github.composefluent.winrt.projections.support.WinRTAuthoringHostExports_AppComponent_jar","targetArtifact":"AppComponent.jar","activatableClasses":["sample.AppComponent"],"activatableClassTargets":{"sample.AppComponent":"AppComponent.jar"}}""",
        )
        Files.writeString(appJar, "app-jar")
        Files.writeString(appHostDll, "app-host-dll")
        Files.writeString(dependencyDll, "dependency")
        Files.writeString(dependencyWinmd, "winmd")
        Files.writeString(
            dependencyHostManifest,
            """{"assemblyName":"DependencyComponent","hostExportsClass":"io.github.composefluent.winrt.projections.support.WinRTAuthoringHostExports_DependencyComponent_jar","targetArtifact":"DependencyComponent.jar","activatableClasses":["sample.DependencyComponent"],"activatableClassTargets":{"sample.DependencyComponent":"DependencyComponent.jar"}}""",
        )
        Files.writeString(dependencyJar, "dependency-jar")
        val dependencyIdentity = project.layout.buildDirectory.file("dependency/kotlin-winrt.json").get().asFile
        Files.createDirectories(dependencyIdentity.toPath().parent)
        val dependencyDllContent = Base64.getEncoder().encodeToString(Files.readAllBytes(dependencyDll))
        val dependencyWinmdContent = Base64.getEncoder().encodeToString(Files.readAllBytes(dependencyWinmd))
        val dependencyJarContent = Base64.getEncoder().encodeToString(Files.readAllBytes(dependencyJar))
        Files.writeString(
            dependencyIdentity.toPath(),
            """{"runtimeAssetRecords":[{"fileName":"DependencyComponent.dll","contentBase64":"$dependencyDllContent"}],"authoredMetadataRecords":[{"fileName":"DependencyComponent.winmd","contentBase64":"$dependencyWinmdContent"}],"authoredHostManifestRecords":[{"assemblyName":"DependencyComponent","hostExportsClass":"io.github.composefluent.winrt.projections.support.WinRTAuthoringHostExports_DependencyComponent_jar","targetArtifact":"DependencyComponent.jar","activatableClasses":["sample.DependencyComponent"],"activatableClassTargets":{"sample.DependencyComponent":"DependencyComponent.jar"}}],"authoredTargetArtifactRecords":[{"fileName":"DependencyComponent.jar","contentBase64":"$dependencyJarContent"}]}""",
        )

        val task = project.tasks.register(
            "stageLocalComponentAssets",
            StageWindowsPackageRuntimeAssetsTask::class.java,
        ) { registeredTask ->
            registeredTask.outputDirectory.set(project.layout.buildDirectory.dir("runtime-assets"))
            registeredTask.nugetPackages.set(emptyList())
            registeredTask.runtimeAssets.set(listOf(appDll.toString()))
            registeredTask.runtimeAssetFiles.from(appDll)
            registeredTask.dependencyRuntimeAssetFiles.from(project.files())
            registeredTask.authoredMetadataFiles.from(appWinmd)
            registeredTask.authoredHostManifestFiles.from(appHostManifest)
            registeredTask.authoredTargetArtifactFiles.from(appJar)
            registeredTask.authoredHostDllFiles.from(appHostDll)
            registeredTask.runtimeIdentifier.set("win-x64")
            registeredTask.dependencyIdentityFiles.from(dependencyIdentity)
        }.get()
        Files.createDirectories(task.outputDirectory.get().asFile.toPath().resolve("registrations/stale"))
        Files.writeString(task.outputDirectory.get().asFile.toPath().resolve("resources.pri"), "stale")
        Files.writeString(
            task.outputDirectory.get().asFile.toPath().resolve("registrations/stale/LiftedWinRTClassRegistrations.xml"),
            "stale",
        )
        task.stage()

        val outputRoot = task.outputDirectory.get().asFile.toPath()
        assertTrue(Files.isRegularFile(outputRoot.resolve("AppComponent.dll")))
        assertTrue(Files.isRegularFile(outputRoot.resolve("AppComponent.winmd")))
        assertTrue(Files.isRegularFile(outputRoot.resolve("AppComponent.host.json")))
        assertTrue(Files.isRegularFile(outputRoot.resolve("AppComponent.jar")))
        assertTrue(Files.isRegularFile(outputRoot.resolve("AppComponentHost.dll")))
        assertTrue(Files.readString(outputRoot.resolve("AppComponent.runtimeconfig.json")).contains("\"sample.AppComponent\": \"AppComponent.jar\""))
        assertTrue(Files.isRegularFile(outputRoot.resolve("DependencyComponent.dll")))
        assertTrue(Files.isRegularFile(outputRoot.resolve("DependencyComponent.winmd")))
        assertTrue(Files.isRegularFile(outputRoot.resolve("DependencyComponent.host.json")))
        assertTrue(Files.isRegularFile(outputRoot.resolve("DependencyComponent.jar")))
        assertTrue(Files.readString(outputRoot.resolve("DependencyComponent.runtimeconfig.json")).contains("\"sample.DependencyComponent\": \"DependencyComponent.jar\""))
    }

    @Test
    fun runtime_assets_task_registers_dependency_jvm_authored_classes_in_application_manifest() {
        val project = ProjectBuilder.builder().build()
        val dependencyHostDll = project.layout.buildDirectory.file("dependency/ui.dll").get().asFile.toPath()
        Files.createDirectories(dependencyHostDll.parent)
        Files.writeString(dependencyHostDll, "dependency-host-dll")
        val dependencyJarContent = Base64.getEncoder().encodeToString("dependency-jar".toByteArray())
        val dependencyIdentity = project.layout.buildDirectory.file("dependency/kotlin-winrt.json").get().asFile
        Files.createDirectories(dependencyIdentity.toPath().parent)
        Files.writeString(
            dependencyIdentity.toPath(),
            """{"authoredHostManifestRecords":[{"assemblyName":"ui","hostExportsClass":"io.github.composefluent.winrt.projections.support.WinRTAuthoringHostExports_ui_jar","targetArtifact":"ui.jar","activatableClasses":["androidx.compose.ui.window.WinUIXamlApplication"],"activatableClassTargets":{}}],"authoredTargetArtifactRecords":[{"fileName":"ui.jar","contentBase64":"$dependencyJarContent"}]}""",
        )

        val task = project.runtimeAssetsTask("stageDependencyJvmAuthoredApplicationManifest").apply {
            authoredHostDllFiles.from(dependencyHostDll)
            dependencyIdentityFiles.from(dependencyIdentity)
            executableBaseName.set("sample-app")
        }

        task.stage()

        val outputRoot = task.outputDirectory.get().asFile.toPath()
        val manifest = Files.readString(outputRoot.resolve("sample-app.exe.manifest"))
        assertTrue(manifest.contains("<asmv3:file name='ui.dll'"))
        assertTrue(manifest.contains("<winrtv1:activatableClass name='androidx.compose.ui.window.WinUIXamlApplication' threadingModel='both'/>"))
        assertTrue(Files.readString(outputRoot.resolve("ui.runtimeconfig.json")).contains("\"androidx.compose.ui.window.WinUIXamlApplication\": \"ui.jar\""))
    }

    @Test
    fun runtime_assets_task_registers_dependency_native_authored_classes_without_jvm_runtimeconfig() {
        val project = ProjectBuilder.builder().build()
        val dependencyDllContent = Base64.getEncoder().encodeToString("dependency-native-dll".toByteArray())
        val dependencyIdentity = project.layout.buildDirectory.file("dependency/kotlin-winrt.json").get().asFile
        Files.createDirectories(dependencyIdentity.toPath().parent)
        Files.writeString(
            dependencyIdentity.toPath(),
            """{"authoredHostManifestRecords":[{"assemblyName":"winui-kmp-library","targetArtifact":"winui_kmp_library.dll","activatableClasses":["androidx.compose.ui.window.WinUIXamlApplication"],"activatableClassTargets":{"androidx.compose.ui.window.WinUIXamlApplication":"winui_kmp_library.dll"}}],"authoredTargetArtifactRecords":[{"fileName":"winui_kmp_library.dll","contentBase64":"$dependencyDllContent"}]}""",
        )

        val task = project.runtimeAssetsTask("stageDependencyNativeAuthoredApplicationManifest", "native-runtime-assets").apply {
            dependencyIdentityFiles.from(dependencyIdentity)
            executableBaseName.set("sample-app")
        }

        task.stage()

        val outputRoot = task.outputDirectory.get().asFile.toPath()
        val manifest = Files.readString(outputRoot.resolve("sample-app.exe.manifest"))
        assertTrue(manifest.contains("<asmv3:file name='winui_kmp_library.dll'"))
        assertTrue(manifest.contains("<winrtv1:activatableClass name='androidx.compose.ui.window.WinUIXamlApplication' threadingModel='both'/>"))
        assertFalse(Files.exists(outputRoot.resolve("winui-kmp-library.runtimeconfig.json")))
    }

    @Test
    fun runtime_assets_task_prefers_dependency_jvm_host_registration_over_native_duplicate() {
        val project = ProjectBuilder.builder().build()
        val dependencyHostDll = project.layout.buildDirectory.file("dependency/jvm/winui-kmp-library.dll").get().asFile.toPath()
        Files.createDirectories(dependencyHostDll.parent)
        Files.writeString(dependencyHostDll, "dependency-host-dll")
        val dependencyJarContent = Base64.getEncoder().encodeToString("dependency-jar".toByteArray())
        val dependencyNativeDllContent = Base64.getEncoder().encodeToString("dependency-native-dll".toByteArray())
        val dependencyIdentity = project.layout.buildDirectory.file("dependency/kotlin-winrt.json").get().asFile
        Files.createDirectories(dependencyIdentity.toPath().parent)
        Files.writeString(
            dependencyIdentity.toPath(),
            """{"authoredHostManifestRecords":[{"assemblyName":"winui-kmp-library","hostExportsClass":"io.github.composefluent.winrt.projections.support.WinRTAuthoringHostExports_winui_kmp_library_jar","targetArtifact":"winui-kmp-library.jar","activatableClasses":["androidx.compose.ui.window.WinUIXamlApplication"],"activatableClassTargets":{"androidx.compose.ui.window.WinUIXamlApplication":"winui-kmp-library.jar"}},{"assemblyName":"winui-kmp-library","hostExportsClass":"io.github.composefluent.winrt.projections.support.WinRTAuthoringHostExports_winui_kmp_library_dll","targetArtifact":"winui_kmp_library.dll","activatableClasses":["androidx.compose.ui.window.WinUIXamlApplication"],"activatableClassTargets":{"androidx.compose.ui.window.WinUIXamlApplication":"winui_kmp_library.dll"}}],"authoredTargetArtifactRecords":[{"fileName":"winui-kmp-library.jar","contentBase64":"$dependencyJarContent"},{"fileName":"winui_kmp_library.dll","contentBase64":"$dependencyNativeDllContent"}]}""",
        )

        val task = project.runtimeAssetsTask("stageDependencyMixedAuthoredApplicationManifest", "mixed-runtime-assets").apply {
            authoredHostDllFiles.from(dependencyHostDll)
            dependencyIdentityFiles.from(dependencyIdentity)
            executableBaseName.set("sample-app")
        }

        task.stage()

        val outputRoot = task.outputDirectory.get().asFile.toPath()
        val manifest = Files.readString(outputRoot.resolve("sample-app.exe.manifest"))
        assertTrue(manifest.contains("<asmv3:file name='winui-kmp-library.dll'"))
        assertTrue(manifest.contains("<winrtv1:activatableClass name='androidx.compose.ui.window.WinUIXamlApplication' threadingModel='both'/>"))
        assertTrue(manifest.contains("<asmv3:file name='winui_kmp_library.dll'"))
        assertFalse(Regex("""<asmv3:file name='winui_kmp_library\.dll'[\s\S]*?WinUIXamlApplication[\s\S]*?</asmv3:file>""").containsMatchIn(manifest))
        assertTrue(Files.readString(outputRoot.resolve("winui-kmp-library.runtimeconfig.json")).contains("\"androidx.compose.ui.window.WinUIXamlApplication\": \"winui-kmp-library.jar\""))
    }

    @Test
    fun authoring_host_build_consumes_only_dependency_jvm_host_records() {
        val project = ProjectBuilder.builder().build()
        val dependencyIdentity = project.layout.buildDirectory.file("dependency/kotlin-winrt.json").get().asFile
        Files.createDirectories(dependencyIdentity.toPath().parent)
        Files.writeString(
            dependencyIdentity.toPath(),
            """
            {
              "authoredHostManifestRecords": [
                {
                  "assemblyName": "winui-kmp-library",
                  "hostExportsClass": "io.github.composefluent.winrt.projections.support.WinRTAuthoringHostExports_winui_kmp_library_jar",
                  "targetArtifact": "winui-kmp-library.jar",
                  "activatableClasses": ["androidx.compose.ui.window.WinUIXamlApplication"],
                  "activatableClassTargets": {"androidx.compose.ui.window.WinUIXamlApplication":"winui-kmp-library.jar"}
                },
                {
                  "assemblyName": "winui-kmp-library",
                  "targetArtifact": "winui_kmp_library.dll",
                  "activatableClasses": ["androidx.compose.ui.window.WinUIXamlApplication"],
                  "activatableClassTargets": {"androidx.compose.ui.window.WinUIXamlApplication":"winui_kmp_library.dll"}
                }
              ]
            }
            """.trimIndent(),
        )
        val task = project.tasks.register(
            "buildDependencyJvmAuthoringHost",
            BuildWinRTAuthoringHostTask::class.java,
        ) { registeredTask ->
            registeredTask.outputDirectory.set(project.layout.buildDirectory.dir("authoring-host/bin"))
            registeredTask.generatedSourceDirectory.set(project.layout.buildDirectory.dir("authoring-host/src"))
            registeredTask.authoredHostManifestFiles.from(project.files())
            registeredTask.dependencyIdentityFiles.from(dependencyIdentity)
            registeredTask.javaHome.set(System.getProperty("java.home"))
            registeredTask.runtimeIdentifier.set("win-x64")
            registeredTask.commandWorkingDirectory.set(project.layout.projectDirectory)
        }.get()

        task.build()

        val source = Files.readString(
            task.generatedSourceDirectory.get().asFile.toPath()
                .resolve("winui_kmp_library_kotlin_winrt_authoring_host.c"),
        )
        assertTrue(source.contains("WinRTAuthoringHostExports_winui_kmp_library_jar"))
        assertFalse(source.contains("WinRTAuthoringHostExports_winui_kmp_library_dll"))
    }

    @Test
    fun runtime_assets_task_rejects_malformed_authoring_host_manifests() {
        val project = ProjectBuilder.builder().build()
        val manifest = project.layout.buildDirectory.file("component/AppComponent.host.json").get().asFile.toPath()
        Files.createDirectories(manifest.parent)
        Files.writeString(
            manifest,
            """{"assemblyName":"AppComponent","targetArtifact":"AppComponent.jar","activatableClasses":[],"activatableClassTargets":{}}""",
        )

        val task = project.runtimeAssetsTask("stageMalformedHostManifestAssets").apply {
            authoredHostManifestFiles.from(manifest)
        }

        val error = runCatching { task.stage() }.exceptionOrNull()

        assertTrue(error is IllegalArgumentException)
        assertTrue(
            error!!.message.orEmpty(),
            error.message.orEmpty().contains("does not declare any activatable class targets"),
        )
        assertFalse(Files.exists(task.outputDirectory.get().asFile.toPath().resolve("AppComponent.runtimeconfig.json")))
    }

    @Test
    fun runtime_assets_task_rejects_missing_declared_runtime_assets() {
        val project = ProjectBuilder.builder().build()
        val missingDll = project.layout.buildDirectory.file("component/MissingComponent.dll").get().asFile.toPath()

        val task = project.runtimeAssetsTask("stageMissingRuntimeAssets").apply {
            runtimeAssets.set(listOf(missingDll.toString()))
            runtimeAssetFiles.from(missingDll)
        }

        val error = runCatching { task.stage() }.exceptionOrNull()

        assertTrue(error is IllegalArgumentException)
        assertTrue(
            error!!.message.orEmpty(),
            error.message.orEmpty().contains("declared runtime asset file"),
        )
        assertTrue(error.message.orEmpty().contains(missingDll.toString()))
    }

    @Test
    fun runtime_assets_task_stages_dependency_runtime_asset_records_without_producer_paths() {
        val project = ProjectBuilder.builder().build()
        val dependencyIdentity = project.layout.buildDirectory.file("dependency/kotlin-winrt.json").get().asFile
        Files.createDirectories(dependencyIdentity.toPath().parent)
        val dependencyDllContent = Base64.getEncoder().encodeToString("dependency-runtime".toByteArray())
        Files.writeString(
            dependencyIdentity.toPath(),
            """{"runtimeAssets":["D:\\a\\skiko\\skiko\\missing\\DependencyRuntime.dll"],"runtimeAssetRecords":[{"fileName":"DependencyRuntime.dll","contentBase64":"$dependencyDllContent"}]}""",
        )

        val task = project.runtimeAssetsTask("stageDependencyRuntimeAssetRecords").apply {
            dependencyIdentityFiles.from(dependencyIdentity)
        }

        task.stage()

        val stagedDll = task.outputDirectory.get().asFile.toPath().resolve("DependencyRuntime.dll")
        assertTrue(Files.isRegularFile(stagedDll))
        assertEquals("dependency-runtime", Files.readString(stagedDll))
    }

    @Test
    fun runtime_assets_task_stages_nuget_packages_from_dependency_identity() {
        val project = ProjectBuilder.builder().build()
        val globalPackagesRoot = project.layout.buildDirectory.dir("nuget").get().asFile.toPath()
        val packageRoot = globalPackagesRoot.resolve("sample.runtime").resolve("1.0.0")
        Files.createDirectories(packageRoot)
        Files.writeString(
            packageRoot.resolve("Sample.Runtime.nuspec"),
            """
            <package>
              <metadata>
                <id>Sample.Runtime</id>
                <version>1.0.0</version>
              </metadata>
            </package>
            """.trimIndent(),
        )
        Files.writeString(packageRoot.resolve("Sample.Runtime.dll"), "runtime")
        val dependencyIdentity = project.layout.buildDirectory.file("dependency/kotlin-winrt.json").get().asFile
        Files.createDirectories(dependencyIdentity.toPath().parent)
        Files.writeString(dependencyIdentity.toPath(), """{"nugetPackages":["Sample.Runtime@1.0.0"]}""")

        val task = project.runtimeAssetsTask("stageDependencyWindowsAppSdkAssets").apply {
            resolvedNuGetPackageManifestFiles.from(writeRuntimePackageManifest(packageRoot))
            dependencyIdentityFiles.from(dependencyIdentity)
        }

        task.stage()

        assertTrue(Files.isRegularFile(task.outputDirectory.get().asFile.toPath().resolve("Sample.Runtime.dll")))
    }

    @Test
    fun runtime_assets_task_rejects_non_portable_dependency_authored_metadata_record_names() {
        val project = ProjectBuilder.builder().build()
        val dependencyIdentity = project.layout.buildDirectory.file("dependency/kotlin-winrt.json").get().asFile
        Files.createDirectories(dependencyIdentity.toPath().parent)
        Files.writeString(
            dependencyIdentity.toPath(),
            """{"authoredMetadataRecords":[{"fileName":"dependency/MissingComponent.winmd","contentBase64":"d2lubWQ="}],"authoredHostManifestRecords":[],"authoredTargetArtifactRecords":[]}""",
        )

        val task = project.runtimeAssetsTask("stageMissingDependencyAuthoredAssets").apply {
            dependencyIdentityFiles.from(dependencyIdentity)
        }

        val error = runCatching { task.stage() }.exceptionOrNull()

        assertTrue(error is IllegalArgumentException)
        assertTrue(
            error!!.message.orEmpty(),
            error.message.orEmpty().contains("dependency-authored metadata record"),
        )
        assertTrue(error.message.orEmpty().contains("portable file name"))
    }

    @Test
    fun authoring_host_task_generates_reference_style_native_exports() {
        val project = ProjectBuilder.builder().build()
        val manifest = project.layout.buildDirectory.file("component/SampleComponent.host.json").get().asFile.toPath()
        Files.createDirectories(manifest.parent)
        Files.writeString(
            manifest,
            """{"assemblyName":"SampleComponent","hostExportsClass":"io.github.composefluent.winrt.projections.support.WinRTAuthoringHostExports_SampleComponent_jar","targetArtifact":"SampleComponent.jar","activatableClasses":["sample.Component"],"activatableClassTargets":{"sample.Component":"SampleComponent.jar"}}""",
        )
        val task = project.tasks.register(
            "buildAuthoringHost",
            BuildWinRTAuthoringHostTask::class.java,
        ) { registeredTask ->
            registeredTask.outputDirectory.set(project.layout.buildDirectory.dir("authoring-host/bin"))
            registeredTask.generatedSourceDirectory.set(project.layout.buildDirectory.dir("authoring-host/src"))
            registeredTask.authoredHostManifestFiles.from(manifest)
            registeredTask.dependencyIdentityFiles.from(project.files())
            registeredTask.javaHome.set(System.getProperty("java.home"))
            registeredTask.runtimeIdentifier.set("win-x64")
        }.get()

        task.build()

        val sourceRoot = task.generatedSourceDirectory.get().asFile.toPath()
        val source = Files.readString(sourceRoot.resolve("SampleComponent_kotlin_winrt_authoring_host.c"))
        assertTrue(source.contains("DllGetActivationFactory"))
        assertTrue(source.contains("DllCanUnloadNow"))
        assertTrue(source.contains("JNI_GetCreatedJavaVMs"))
        assertTrue(source.contains("kotlin_winrt_append_classpath_jars(buffer, count, L\"*.jar\", L\"\")"))
        assertTrue(source.contains("kotlin_winrt_append_classpath_jars(buffer, count, L\"lib\\\\*.jar\", L\"lib\\\\\")"))
        assertTrue(source.contains("io/github/composefluent/winrt/projections/support/WinRTAuthoringHostExports_SampleComponent_jar"))
        assertTrue(Files.readString(sourceRoot.resolve("kotlin_winrt_authoring_host.def")).contains("DllGetActivationFactory"))
        if (System.getProperty("os.name").contains("Windows", ignoreCase = true)) {
            assertTrue(Files.isRegularFile(task.outputDirectory.get().asFile.toPath().resolve("SampleComponent.dll")))
        }
    }

    @Test
    fun application_host_task_generates_direct_jni_unpackage_launcher() {
        val project = ProjectBuilder.builder().withName("sample-app").build()
        val jar = project.layout.buildDirectory.file("libs/sample-app.jar").get().asFile.toPath()
        val assets = project.layout.buildDirectory.dir("application-package").get().asFile.toPath()
        Files.createDirectories(jar.parent)
        java.util.zip.ZipOutputStream(Files.newOutputStream(jar)).use { }
        Files.createDirectories(assets)
        Files.writeString(assets.resolve("sample-app.exe.manifest"), "manifest")
        val outputRoot = project.layout.buildDirectory.dir("application-layout/jvm").get().asFile.toPath()
        Files.createDirectories(outputRoot.resolve("lib"))
        Files.writeString(outputRoot.resolve("lib/stale-app.jar"), "stale")
        Files.writeString(outputRoot.resolve("stale-runtime.dll"), "stale")
        val task = project.tasks.register(
            "buildApplicationHost",
            BuildWinAppHostTask::class.java,
        ) { registeredTask ->
            registeredTask.outputDirectory.set(project.layout.buildDirectory.dir("application-layout/jvm"))
            registeredTask.generatedSourceDirectory.set(project.layout.buildDirectory.dir("application-host/src"))
            registeredTask.mainClass.set("sample.MainKt")
            registeredTask.executableBaseName.set("sample-app")
            registeredTask.runtimeClasspath.from(jar)
            registeredTask.runtimeAssetsDirectory.from(assets)
            registeredTask.packageType.set(WindowsPackageType.None.name)
            registeredTask.javaHome.set(System.getProperty("java.home"))
            registeredTask.windowsSdkVersion.set("")
            registeredTask.runtimeIdentifier.set("win-x64")
            registeredTask.commandWorkingDirectory.set(project.layout.projectDirectory)
        }.get()

        withSystemProperty("os.name", "Linux") {
            task.build()
        }

        val source = Files.readString(task.generatedSourceDirectory.get().asFile.toPath().resolve("kotlin_winrt_application_host.c"))
        assertTrue(source.contains("JNI_CreateJavaVM"))
        assertTrue(source.contains("FindClass(env, kotlin_winrt_preview_requested ?"))
        assertTrue(source.contains(": \"sample/MainKt\");"))
        assertTrue(source.contains("WinAppLauncherSupport"))
        assertTrue(source.contains("initializeApplicationHost\", \"(Ljava/lang/String;)Ljava/lang/AutoCloseable;\""))
        assertFalse(source.contains("NewStringUTF(env, \"Unpackaged\")"))
        assertFalse(source.contains("NewStringUTF(env, \"FrameworkDependent\")"))
        assertTrue(source.contains("NewStringUTF(env, host_directory_utf8)"))
        assertTrue(source.contains("CallStaticObjectMethod(env, support_class, initialize, runtime_assets_root)"))
        assertTrue(source.contains("KOTLIN_WINRT_JVM_OPTIONS"))
        // The launcher resolves the bundled image beside its executable at runtime; it must
        // not embed the build machine's JDK location in generated native source.
        assertFalse(source.contains(System.getProperty("java.home").replace("\\", "\\\\")))
        assertFalse(source.contains("java/lang/reflect"))
        assertTrue(Files.isRegularFile(outputRoot.resolve("lib").resolve(jar.fileName)))
        assertFalse(Files.exists(outputRoot.resolve("lib/stale-app.jar")))
        assertFalse(Files.exists(outputRoot.resolve("stale-runtime.dll")))
        assertTrue(Files.isRegularFile(outputRoot.resolve("sample-app.exe.manifest")))
    }

    @Test
    fun application_host_task_defaults_to_windows_subsystem_and_can_enable_console_subsystem() {
        if (!System.getProperty("os.name").contains("Windows", ignoreCase = true) || !commandExists("clang-cl.exe")) {
            return
        }
        val project = ProjectBuilder.builder().withName("sample-app").build()
        val jar = project.layout.buildDirectory.file("libs/sample-app.jar").get().asFile.toPath()
        Files.createDirectories(jar.parent)
        java.util.zip.ZipOutputStream(Files.newOutputStream(jar)).use { }
        val guiTask = project.tasks.register(
            "buildGuiApplicationHost",
            BuildWinAppHostTask::class.java,
        ) { registeredTask ->
            registeredTask.outputDirectory.set(project.layout.buildDirectory.dir("gui-application-host/bin"))
            registeredTask.generatedSourceDirectory.set(project.layout.buildDirectory.dir("gui-application-host/src"))
            registeredTask.mainClass.set("sample.MainKt")
            registeredTask.executableBaseName.set("sample-gui")
            registeredTask.runtimeClasspath.from(jar)
            registeredTask.packageType.set(WindowsPackageType.Packaged.name)
            registeredTask.javaHome.set(System.getProperty("java.home"))
            registeredTask.windowsSdkVersion.set("")
            registeredTask.runtimeIdentifier.set("win-x64")
            registeredTask.commandWorkingDirectory.set(project.layout.projectDirectory)
        }.get()
        val consoleTask = project.tasks.register(
            "buildConsoleApplicationHost",
            BuildWinAppHostTask::class.java,
        ) { registeredTask ->
            registeredTask.outputDirectory.set(project.layout.buildDirectory.dir("console-application-host/bin"))
            registeredTask.generatedSourceDirectory.set(project.layout.buildDirectory.dir("console-application-host/src"))
            registeredTask.mainClass.set("sample.MainKt")
            registeredTask.executableBaseName.set("sample-console")
            registeredTask.runtimeClasspath.from(jar)
            registeredTask.packageType.set(WindowsPackageType.Packaged.name)
            registeredTask.console.set(true)
            registeredTask.javaHome.set(System.getProperty("java.home"))
            registeredTask.windowsSdkVersion.set("")
            registeredTask.runtimeIdentifier.set("win-x64")
            registeredTask.commandWorkingDirectory.set(project.layout.projectDirectory)
        }.get()

        guiTask.build()
        consoleTask.build()

        assertEquals(
            2,
            readPeSubsystem(guiTask.outputDirectory.get().asFile.toPath().resolve("sample-gui.exe")),
        )
        assertEquals(
            3,
            readPeSubsystem(consoleTask.outputDirectory.get().asFile.toPath().resolve("sample-console.exe")),
        )
    }

    @Test
    fun application_host_task_initializes_runtime_scope_for_packaged_apps_without_unpackaged_deployment() {
        val project = ProjectBuilder.builder().withName("sample-app").build()
        val jar = project.layout.buildDirectory.file("libs/sample-app.jar").get().asFile.toPath()
        Files.createDirectories(jar.parent)
        java.util.zip.ZipOutputStream(Files.newOutputStream(jar)).use { }
        val task = project.tasks.register(
            "buildPackagedApplicationHost",
            BuildWinAppHostTask::class.java,
        ) { registeredTask ->
            registeredTask.outputDirectory.set(project.layout.buildDirectory.dir("packaged-application-host/bin"))
            registeredTask.generatedSourceDirectory.set(project.layout.buildDirectory.dir("packaged-application-host/src"))
            registeredTask.mainClass.set("sample.MainKt")
            registeredTask.executableBaseName.set("sample-app")
            registeredTask.runtimeClasspath.from(jar)
            registeredTask.packageType.set(WindowsPackageType.Packaged.name)
            registeredTask.javaHome.set(System.getProperty("java.home"))
            registeredTask.windowsSdkVersion.set("")
            registeredTask.runtimeIdentifier.set("win-x64")
            registeredTask.commandWorkingDirectory.set(project.layout.projectDirectory)
        }.get()

        withSystemProperty("os.name", "Linux") {
            task.build()
        }

        val source = Files.readString(task.generatedSourceDirectory.get().asFile.toPath().resolve("kotlin_winrt_application_host.c"))
        assertTrue(source.contains("WinAppLauncherSupport"))
        assertTrue(source.contains("initializeApplicationHost\", \"(Ljava/lang/String;)Ljava/lang/AutoCloseable;\""))
        assertFalse(source.contains("NewStringUTF(env, \"Packaged\")"))
        assertFalse(source.contains("NewStringUTF(env, \"FrameworkDependent\")"))
        assertTrue(source.contains("NewStringUTF(env, host_directory_utf8)"))
        assertTrue(source.contains("CallStaticObjectMethod(env, support_class, initialize, runtime_assets_root)"))
        assertFalse(source.contains("initializeForUnpackagedApp"))
        assertTrue(source.contains("FindClass(env, kotlin_winrt_preview_requested ?"))
        assertTrue(source.contains(": \"sample/MainKt\");"))
    }

    @Test
    fun mingw_application_entry_reads_packaging_from_the_staged_host_configuration() {
        val project = ProjectBuilder.builder().withName("sample-app").build()
        val unpackagedTask = project.tasks.register(
            "generateUnpackagedMingwEntry",
            GenerateWinAppMingwEntryTask::class.java,
        ) { registeredTask ->
            registeredTask.outputDirectory.set(project.layout.buildDirectory.dir("generated/unpackaged"))
            registeredTask.legacyOutputDirectories.from(project.files())
            registeredTask.mainClass.set("sample.MainKt")
            registeredTask.packageType.set(WindowsPackageType.None.name)
        }.get()
        val packagedTask = project.tasks.register(
            "generatePackagedMingwEntry",
            GenerateWinAppMingwEntryTask::class.java,
        ) { registeredTask ->
            registeredTask.outputDirectory.set(project.layout.buildDirectory.dir("generated/packaged"))
            registeredTask.legacyOutputDirectories.from(project.files())
            registeredTask.mainClass.set("sample.MainKt")
            registeredTask.packageType.set(WindowsPackageType.Packaged.name)
        }.get()

        unpackagedTask.generate()
        packagedTask.generate()

        val relativeSource = Path.of("io/github/composefluent/winrt/application/WinRTMingwApplicationEntry.kt")
        val unpackagedSource = Files.readString(unpackagedTask.outputDirectory.get().asFile.toPath().resolve(relativeSource))
        val packagedSource = Files.readString(packagedTask.outputDirectory.get().asFile.toPath().resolve(relativeSource))
        assertTrue(unpackagedSource.contains("WinAppHostScope.initialize(WinAppHostConfiguration.fromStagedRuntimeAssets("))
        assertFalse(unpackagedSource.contains("WinAppPackageIdentity."))
        assertFalse(unpackagedSource.contains("WindowsAppSdkDeployment"))
        assertTrue(packagedSource.contains("WinAppHostScope.initialize(WinAppHostConfiguration.fromStagedRuntimeAssets("))
        assertEquals(unpackagedSource, packagedSource)
        assertTrue(packagedSource.contains("WinAppHostConfiguration.fromStagedRuntimeAssets()"))
        assertFalse(unpackagedSource.contains("WindowsAppSdkBootstrap.initialize()"))
        assertFalse(packagedSource.contains("WindowsAppSdkBootstrap.initialize()"))
    }

    @Test
    fun mingw_preview_entry_selects_the_generated_host_before_user_main() {
        // CsWinRT WinUIDesktopSample/Program owns Application.Start. The generated
        // designer must choose its Application there, before user code can create one.
        val project = ProjectBuilder.builder().build()
        val task = project.tasks.create("generatePreviewEntry", GenerateWinAppMingwEntryTask::class.java)
        task.outputDirectory.set(project.layout.buildDirectory.dir("preview-entry"))
        task.mainClass.set("sample.MainKt")
        task.xamlPreviewHost.set(true)
        task.generate()
        val source = task.outputDirectory.file("io/github/composefluent/winrt/application/WinRTMingwApplicationEntry.kt").get().asFile.readText()
        assertTrue(source.contains("@OptIn(InternalWinRTApi::class)"))
        assertTrue(source.contains("if (isNativeWinUIXamlPreviewRequested())"))
        assertTrue(source.contains("KotlinWinUIXamlPreviewHost.main(emptyArray())"))
        assertTrue(source.contains("else {\n      userMain()"))
        task.xamlPreviewHost.set(false)
        task.generate()
        val ordinary = task.outputDirectory.file("io/github/composefluent/winrt/application/WinRTMingwApplicationEntry.kt").get().asFile.readText()
        assertFalse(ordinary.contains("KotlinWinUIXamlPreviewHost"))
        assertFalse(ordinary.contains("InternalWinRTApi"))
        assertTrue(ordinary.contains("userMain()"))
    }

    @Test
    fun authoring_host_task_rejects_malformed_host_manifests() {
        val project = ProjectBuilder.builder().build()
        val manifest = project.layout.buildDirectory.file("component/SampleComponent.host.json").get().asFile.toPath()
        Files.createDirectories(manifest.parent)
        Files.writeString(
            manifest,
            """{"assemblyName":"SampleComponent","targetArtifact":"SampleComponent.jar","activatableClasses":[],"activatableClassTargets":{}}""",
        )
        val task = project.tasks.register(
            "buildMalformedAuthoringHost",
            BuildWinRTAuthoringHostTask::class.java,
        ) { registeredTask ->
            registeredTask.outputDirectory.set(project.layout.buildDirectory.dir("authoring-host/bin"))
            registeredTask.generatedSourceDirectory.set(project.layout.buildDirectory.dir("authoring-host/src"))
            registeredTask.authoredHostManifestFiles.from(manifest)
            registeredTask.dependencyIdentityFiles.from(project.files())
            registeredTask.javaHome.set(System.getProperty("java.home"))
            registeredTask.runtimeIdentifier.set("win-x64")
        }.get()

        val error = runCatching { task.build() }.exceptionOrNull()

        assertTrue(error is IllegalArgumentException)
        assertTrue(
            error!!.message.orEmpty(),
            error.message.orEmpty().contains("does not declare any activatable classes"),
        )
        assertFalse(Files.exists(task.generatedSourceDirectory.get().asFile.toPath().resolve("SampleComponent_kotlin_winrt_authoring_host.c")))
    }

    @Test
    fun runtime_assets_task_stages_package_declared_framework_layout() {
        val project = ProjectBuilder.builder().build()
        val globalPackagesRoot = project.layout.buildDirectory.dir("nuget").get().asFile.toPath()
        val packageRoot = globalPackagesRoot.resolve("sample.package").resolve("1.0.0")
        Files.createDirectories(packageRoot)
        Files.writeString(
            packageRoot.resolve("Sample.Package.nuspec"),
            """
            <package>
              <metadata>
                <id>Sample.Package</id>
                <version>1.0.0</version>
              </metadata>
            </package>
            """.trimIndent(),
        )
        Files.writeString(packageRoot.resolve("Sample.Package.dll"), "dll")
        Files.createDirectories(packageRoot.resolve("runtimes/win-x64/native"))
        Files.writeString(packageRoot.resolve("runtimes/win-x64/native/Runtime.Native.dll"), "runtime")
        Files.createDirectories(packageRoot.resolve("runtimes-framework/win-x64/native/Microsoft.UI.Xaml"))
        Files.writeString(packageRoot.resolve("runtimes-framework/win-x64/native/Microsoft.UI.Xaml.Controls.pri"), "pri")
        Files.writeString(packageRoot.resolve("runtimes-framework/win-x64/native/Microsoft.UI.Xaml/Controls.pri"), "nested")
        Files.createDirectories(packageRoot.resolve("build/native"))
        Files.writeString(packageRoot.resolve("build/native/LiftedWinRTClassRegistrations.xml"), "<Registrations />")
        Files.createDirectories(packageRoot.resolve("include"))
        Files.writeString(packageRoot.resolve("include/WindowsAppSDK-VersionInfo.h"), "version")
        val dependencyIdentity = project.layout.buildDirectory.file("dependency/kotlin-winrt.json").get().asFile
        Files.createDirectories(dependencyIdentity.toPath().parent)
        Files.writeString(dependencyIdentity.toPath(), """{"nugetPackages":["Sample.Package@1.0.0"]}""")

        val task = project.tasks.register(
            "stageRuntimeAssets",
            StageWindowsPackageRuntimeAssetsTask::class.java,
        ) { registeredTask ->
            registeredTask.outputDirectory.set(project.layout.buildDirectory.dir("runtime-assets"))
            registeredTask.nugetPackages.set(emptyList())
            registeredTask.runtimeAssets.set(emptyList())
            registeredTask.resolvedNuGetPackageManifestFiles.from(writeRuntimePackageManifest(packageRoot))
            registeredTask.runtimeIdentifier.set("win-x64")
            registeredTask.dependencyIdentityFiles.from(dependencyIdentity)
        }.get()
        task.stage()

        val outputRoot = task.outputDirectory.get().asFile.toPath()
        assertTrue(Files.isRegularFile(outputRoot.resolve("Sample.Package.dll")))
        assertTrue(Files.isRegularFile(outputRoot.resolve("Runtime.Native.dll")))
        assertTrue(Files.isRegularFile(outputRoot.resolve("Microsoft.UI.Xaml.Controls.pri")))
        assertTrue(Files.isRegularFile(outputRoot.resolve("Microsoft.UI.Xaml/Controls.pri")))
        val applicationManifest = Files.readString(outputRoot.resolve("app.exe.manifest"))
        assertTrue(
            applicationManifest.contains(
                "<dpiAware xmlns='http://schemas.microsoft.com/SMI/2005/WindowsSettings'>true/PM</dpiAware>",
            ),
        )
        assertTrue(
            applicationManifest.contains(
                "<dpiAwareness xmlns='http://schemas.microsoft.com/SMI/2016/WindowsSettings'>PerMonitorV2, PerMonitor</dpiAwareness>",
            ),
        )
        assertFalse(Files.exists(outputRoot.resolve("resources.pri")))
        assertFalse(Files.exists(outputRoot.resolve("registrations/stale/LiftedWinRTClassRegistrations.xml")))
        assertTrue(
            Files.isRegularFile(
                outputRoot.resolve("registrations/Sample.Package/build/native/LiftedWinRTClassRegistrations.xml"),
            ),
        )
        assertFalse(Files.exists(outputRoot.resolve("include/WindowsAppSDK-VersionInfo.h")))

        task.includeFrameworkRuntimeAssets.set(false)
        task.stage()

        assertTrue(Files.isRegularFile(outputRoot.resolve("Runtime.Native.dll")))
        assertFalse(Files.exists(outputRoot.resolve("Microsoft.UI.Xaml.Controls.pri")))
        assertFalse(Files.exists(outputRoot.resolve("Microsoft.UI.Xaml/Controls.pri")))
    }

    private fun Project.runtimeAssetsTask(name: String, outputName: String = "runtime-assets") =
        tasks.register(name, StageWindowsPackageRuntimeAssetsTask::class.java) { task ->
            task.outputDirectory.set(layout.buildDirectory.dir(outputName))
            task.nugetPackages.set(emptyList())
            task.runtimeAssets.set(emptyList())
            task.defaultProjectPriResourceRoot.set(layout.buildDirectory.dir("default-pri"))
            task.runtimeIdentifier.set("win-x64")
            task.generateProjectPri.set(false)
        }.get()
}
