@file:OptIn(io.github.composefluent.winrt.runtime.InternalWinRTApi::class)

package io.github.composefluent.windows.toolkit.gradle

import io.github.composefluent.winrt.compiler.callsites.WINRT_PROJECTION_COMPILER_PROTOCOL_VERSION

import io.github.composefluent.winrt.compiler.authoring.KotlinWinRTAuthoredTypeCandidate
import io.github.composefluent.winrt.metadata.WinRTMetadataModel
import io.github.composefluent.winrt.metadata.WinRTNamespace
import io.github.composefluent.winrt.metadata.WinRTMethodDefinition
import io.github.composefluent.winrt.metadata.WinRTPortableExecutableMetadataWriter
import io.github.composefluent.winrt.metadata.WinRTPortableExecutableInterfaceDescriptor
import io.github.composefluent.winrt.metadata.WinRTParameterDefinition
import io.github.composefluent.winrt.metadata.WinRTTypeDefinition
import io.github.composefluent.winrt.metadata.WinRTTypeKind
import io.github.composefluent.winrt.metadata.WinRTTypeRef
import io.github.composefluent.winrt.projections.generator.KotlinProjectionGenerator
import org.gradle.api.GradleException
import org.gradle.api.artifacts.FileCollectionDependency
import org.gradle.api.artifacts.ProjectDependency
import org.gradle.api.attributes.Usage
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.bundling.Jar
import org.gradle.testfixtures.ProjectBuilder
import org.gradle.testkit.runner.GradleRunner
import org.gradle.testkit.runner.TaskOutcome
import org.jetbrains.kotlin.gradle.dsl.KotlinMultiplatformExtension
import org.jetbrains.kotlin.gradle.tasks.KotlinCompile
import org.jetbrains.kotlin.gradle.tasks.KotlinJvmCompile
import org.jetbrains.kotlin.gradle.tasks.KotlinNativeCompile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.deleteRecursively

class WindowsToolkitPluginTest {
    @Test
    fun memoized_provider_computes_its_value_once() {
        val project = ProjectBuilder.builder().build()
        var computations = 0

        val provider = memoizedBooleanProvider(project) {
            computations += 1
            true
        }

        assertTrue(provider.get())
        assertTrue(provider.get())
        assertEquals(1, computations)
    }

    @Test
    fun plugin_does_not_project_default_sdk_when_no_projection_inputs_are_declared() {
        val projectDir = Files.createTempDirectory("kotlin-winrt-empty-input-test-")
        writeMinimalGradleFixture(projectDir, "kotlin-winrt-empty-input-test")
        writeGradleFile(
            projectDir.resolve("build.gradle"),
            """
            plugins {
                id "org.jetbrains.kotlin.jvm" version "${KotlinWinRTCompilerVersions.default}"
                id "io.github.compose-fluent.windows-toolkit"
            }
            """.trimIndent(),
        )

        val result = GradleRunner.create()
            .withProjectDir(projectDir.toFile())
            .withPluginClasspath()
            .withArguments("generateWinRTIdentity", "--stacktrace")
            .forwardOutput()
            .build()

        assertEquals(TaskOutcome.SUCCESS, result.task(":generateWinRTProjections")?.outcome)
        assertEquals(TaskOutcome.SUCCESS, result.task(":generateWinRTIdentity")?.outcome)
        assertFalse(
            Files.exists(projectDir.resolve("build/generated/kotlin-winrt/src/jvmMain/kotlin/windows")),
        )
        val identity = projectDir.resolve("build/generated/kotlin-winrt/identity/kotlin-winrt.json").toFile().readText()
        assertTrue(identity.contains("\"includeTypes\": []"))
        assertTrue(identity.contains("\"projectedTypes\": []"))
        assertTrue(identity.contains("\"sourceAdditions\": []"))
        assertTrue(identity.contains("\"projectionShapeVersion\": 1"))
    }

    @Test
    fun unresolved_windows_sdk_references_are_detected_without_source_injection() {
        val model = WinRTMetadataModel(
            listOf(
                WinRTNamespace(
                    "Sample",
                    listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample",
                            name = "Widget",
                            kind = WinRTTypeKind.RuntimeClass,
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "measure",
                                    returnTypeName = "Windows.Foundation.Size",
                                    returnTypeSignature = WinRTTypeRef.unknown(),
                                    parameters = listOf(
                                        WinRTParameterDefinition(
                                            name = "availableSize",
                                            typeName = "Windows.Foundation.Size",
                                            typeSignature = WinRTTypeRef.unknown(),
                                        ),
                                    ),
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )

        assertTrue(model.unresolvedWindowsSdkTypeReferences().contains("Windows.Foundation.Size"))

        assertEquals(setOf("Windows.Foundation.Size"), model.unresolvedWindowsSdkTypeReferences())
    }

    @Test
    fun authoring_metadata_roots_include_internal_type_details_candidates() {
        val roots = authoringCandidateMetadataRootNames(
            listOf(
                KotlinWinRTAuthoredTypeCandidate(
                    packageName = "sample",
                    className = "InternalControl",
                    sourceTypeName = "sample.InternalControl",
                    winRTBaseClassName = "Microsoft.UI.Xaml.Controls.ContentControl",
                    winRTInterfaceNames = listOf(
                        "Microsoft.UI.Xaml.Controls.IContentControlOverrides",
                        "Microsoft.UI.Xaml.IFrameworkElementOverrides",
                    ),
                    overridableInterfaceNames = listOf(
                        "Microsoft.UI.Xaml.Controls.IContentControlOverrides",
                        "Microsoft.UI.Xaml.IFrameworkElementOverrides",
                    ),
                    isPublic = false,
                ),
            ),
        )

        assertTrue("Microsoft.UI.Xaml.Controls.ContentControl" in roots)
        assertTrue("Microsoft.UI.Xaml.IFrameworkElementOverrides" in roots)
    }

    @Test
    fun generation_worker_uses_isolated_kotlinpoet_when_buildscript_classpath_contains_older_kotlinpoet() {
        val projectDir = Files.createTempDirectory("kotlin-winrt-generator-isolation-test-")
        writeFixtureSettings(projectDir, "kotlin-winrt-generator-isolation-test")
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
            buildscript {
                repositories {
                    mavenCentral()
                }
                dependencies {
                    classpath "com.squareup:kotlinpoet:1.3.0"
                }
            }

            plugins {
                id "io.github.compose-fluent.windows-toolkit"
            }

            windows {
                packageReferences {
                    windowsSdk(null, false, true)
                    type "Windows.Foundation.Uri"
                }
            }
            """.trimIndent(),
        )

        // Import/configuration must not load or generate the SDK model in its small daemon.
        // Generation belongs to the isolated task worker, even with an older buildscript KotlinPoet.
        val sync = GradleRunner.create()
            .withProjectDir(projectDir.toFile())
            .withPluginClasspath()
            .withArguments("help", "--stacktrace")
            .build()
        assertEquals(TaskOutcome.SUCCESS, sync.task(":help")?.outcome)
        assertEquals(null, sync.task(":generateWinRTProjections"))
        val sources = projectDir.resolve("build/generated/kotlin-winrt/src/jvmMain/kotlin")
        assertFalse(Files.exists(sources))


        val result = GradleRunner.create()
            .withProjectDir(projectDir.toFile())
            .withPluginClasspath()
            .withArguments("generateWinRTProjections", "--stacktrace")
            .forwardOutput()
            .build()

        assertEquals(TaskOutcome.SUCCESS, result.task(":generateWinRTProjections")?.outcome)
        assertTrue(Files.walk(sources).use { paths ->
            paths.filter { Files.isRegularFile(it) && it.toString().endsWith(".kt") }
                .anyMatch { Files.readString(it).contains("class Uri") }
        })
        assertTrue(result.output.contains("kotlin-winrt generator worker runtime: KotlinPoet="))
        assertTrue(result.output.contains("1.18.1"))
        assertFalse(result.output.contains("kotlinpoet/1.3.0"))
    }

    @Test
    fun winapp_restore_forwards_environment_and_supplies_generation_worker() {
        assumeTrue(System.getProperty("os.name").contains("Windows", ignoreCase = true))
        val projectDir = Files.createTempDirectory("kotlin-winrt-generator-worker-environment-test-")
        val packageId = "Kotlin.WinRT.Worker.Environment.Probe"
        val packageVersion = "1.0.0"
        val cacheRoot = projectDir.resolve("global-packages")
        val probeValue = "from-owning-gradle-process"
        val fixtureWinmd = cacheRoot.resolve(packageId.lowercase()).resolve(packageVersion).resolve("metadata/Sample.winmd")
        Files.createDirectories(fixtureWinmd.parent)
        WinRTPortableExecutableMetadataWriter.writeProjectionFixtureWinmd(
            assemblyName = "Sample",
            interfaces = listOf(
                WinRTPortableExecutableInterfaceDescriptor(
                    interfaceName = "Sample.IProbe",
                    iid = "00000000-0000-0000-0000-000000000001",
                ),
            ),
            runtimeClasses = emptyList(),
            outputFile = fixtureWinmd,
        )
        writeMinimalGradleFixture(projectDir, "kotlin-winrt-generator-worker-environment-test")
        val logFile = projectDir.resolve("worker-environment.txt")
        val lockFixture = projectDir.resolve("fixture-lock.json")
        Files.writeString(lockFixture, """
            {"schema":3,"nuget_cache_dir":${("\"" + cacheRoot.toString().replace("\\", "/") + "\"")},"packages":[
              {"name":"$packageId","version":"$packageVersion","winmds":[${("\"" + fixtureWinmd.toString().replace("\\", "/") + "\"")}]}
            ]}
        """.trimIndent())
        writeGradleFile(projectDir.resolve("winapp.cmd"), """
            @echo off
            if /I "%~1"=="--version" (
              echo ${WinAppCliDefaults.VERSION}
              exit /b 0
            )
            >>"$logFile" echo KOTLIN_WINRT_WORKER_ENV_PROBE=%KOTLIN_WINRT_WORKER_ENV_PROBE%
            >>"$logFile" echo NUGET_PACKAGES=%NUGET_PACKAGES%
            mkdir .winapp\bin 2>nul
            copy /Y "$lockFixture" .winapp\winmds.lock.json >nul
            exit /b %ERRORLEVEL%
        """.trimIndent())
        writeGradleFile(projectDir.resolve("build.gradle"), """
            plugins { id "io.github.compose-fluent.windows-toolkit" }
            windows {
                winAppCliExecutable.set(file("winapp.cmd").absolutePath)
                packageReferences {
                    namespace "Sample"
                    nugetPackage "$packageId", "$packageVersion"
                }
            }
            tasks.withType(io.github.composefluent.windows.toolkit.gradle.GenerateWinRTProjectionsTask).configureEach {
                generatorWorkerJvmArgs.set(["-Xmx256m", "-XX:+UseSerialGC", "-Dfile.encoding=UTF-8"])
            }
        """.trimIndent())
        val environment = System.getenv().toMutableMap().apply {
            put("KOTLIN_WINRT_WORKER_ENV_PROBE", probeValue)
            put("NUGET_PACKAGES", projectDir.resolve("global-packages").toString())
        }
        val result = GradleRunner.create()
            .withProjectDir(projectDir.toFile())
            .withPluginClasspath()
            .withEnvironment(environment)
            .withArguments("generateWinRTProjections", "--configuration-cache", "--stacktrace", "--max-workers=1")
            .forwardOutput()
            .build()

        assertEquals(TaskOutcome.SUCCESS, result.task(":generateWinRTProjections")?.outcome)
        val invocation = Files.readAllLines(logFile)
        assertTrue(
            invocation.contains("KOTLIN_WINRT_WORKER_ENV_PROBE=$probeValue"),
        )
        assertTrue(
            invocation.contains(
                "NUGET_PACKAGES=${projectDir.resolve("global-packages")}",
            ),
        )
        assertTrue(
            Files.isRegularFile(
                projectDir.resolve("build/generated/kotlin-winrt/src/jvmMain/kotlin/sample/sample.kt"),
            ),
        )
        // The first restore must not freeze an empty package inventory into configuration.
        val repeated = GradleRunner.create()
            .withProjectDir(projectDir.toFile()).withPluginClasspath().withEnvironment(environment)
            .withArguments("generateWinRTProjections", "--configuration-cache", "--stacktrace", "--max-workers=1")
            .build()
        assertTrue(repeated.output, repeated.output.contains("Reusing configuration cache"))
        assertEquals(invocation, Files.readAllLines(logFile))
        WinRTPortableExecutableMetadataWriter.writeProjectionFixtureWinmd(
            assemblyName = "Sample",
            interfaces = listOf(WinRTPortableExecutableInterfaceDescriptor(
                interfaceName = "Sample.IChanged", iid = "00000000-0000-0000-0000-000000000001")),
            runtimeClasses = emptyList(), outputFile = fixtureWinmd,
        )
        val changed = GradleRunner.create()
            .withProjectDir(projectDir.toFile()).withPluginClasspath().withEnvironment(environment)
            .withArguments("generateWinRTProjections", "--configuration-cache", "--stacktrace", "--max-workers=1")
            .build()
        assertTrue(changed.output, changed.output.contains("Reusing configuration cache"))
        assertEquals(TaskOutcome.SUCCESS, changed.task(":restoreWinAppDependencies")?.outcome)
        assertEquals(TaskOutcome.SUCCESS, changed.task(":generateWinRTProjections")?.outcome)
        assertTrue(Files.readString(projectDir.resolve(
            "build/generated/kotlin-winrt/src/jvmMain/kotlin/sample/sample.kt")).contains("interface IChanged"))
    }

    @Test
    fun plugin_wires_extension_inputs_to_generation_task() {
        val project = ProjectBuilder.builder().build()
        project.repositories.mavenCentral()
        val nugetPackageRoot = project.projectDir
            .toPath()
            .resolve("nuget-cache/microsoft.windowsappsdk/1.8.260416003")
        Files.createDirectories(nugetPackageRoot.resolve("lib/net8.0"))
        Files.writeString(nugetPackageRoot.resolve("lib/net8.0/Microsoft.UI.Xaml.winmd"), "metadata")

        project.pluginManager.apply(KotlinWindowsToolkitPlugin::class.java)
        val extension = project.extensions.getByType(WindowsExtension::class.java)
        extension.packageReferences.namespace("Windows.Foundation")
        extension.packageReferences.type("Windows.Foundation.IStringable")
        extension.packageReferences.excludeNamespace("Sample.Hidden")
        extension.packageReferences.excludeType("Microsoft.UI.Xaml.Controls.WebView2")
        extension.packageReferences.excludeAdditionNamespace("Microsoft.UI.Xaml.Media.Animation")
        extension.packageReferences.winmd("sdk+")
        extension.packageReferences.windowsSdk("10.0.26100.0", includeExtensions = true, generateProjection = true)
        extension.packageReferences.restoreNuGetPackages.set(false)
        extension.application.runtimeAsset(project.layout.projectDirectory.file("SimpleMathComponent.dll").asFile.absolutePath)
        extension.packageReferences.nugetPackage("Microsoft.WindowsAppSDK", "1.8.260416003") { pkg ->
            pkg.generateProjection = true
        }
        extension.packageReferences.namespace("Microsoft")
        extension.packageReferences.type("Windows.UI.Xaml.Interop.Type")
        extension.packageReferences.excludeNamespace("Windows")

        val task = project.tasks.named("generateWinRTProjections", GenerateWinRTProjectionsTask::class.java).get()

        assertEquals(listOf("Windows.Foundation", "Microsoft"), task.includeNamespaces.get())
        assertTrue("Windows.Foundation.IStringable" in task.includeTypes.get())
        assertTrue("Windows.UI.Xaml.Interop.Type" in task.includeTypes.get())
        assertEquals(
            listOf("Sample.Hidden", "Windows"),
            task.excludeNamespaces.get(),
        )
        assertTrue("Microsoft.UI.Xaml.Controls.WebView2" in task.excludeTypes.get())
        assertEquals(listOf("Microsoft.UI.Xaml.Media.Animation"), task.additionExcludeNamespaces.get())
        assertEquals(listOf("sdk+"), task.metadataInputs.get())
        assertEquals("10.0.26100.0", task.windowsSdkVersion.get())
        assertTrue(task.includeWindowsSdkExtensions.get())
        assertTrue(task.generateWindowsSdkProjection.get())
        assertEquals(
            emptyMap<String, String>(),
            task.workerEnvironment.get(),
        )
        assertEquals(
            listOf(project.layout.projectDirectory.file("SimpleMathComponent.dll").asFile.absolutePath),
            project.extensions.getByType(WindowsExtension::class.java).runtimeAssets.get(),
        )
        assertEquals(
            listOf("Microsoft.WindowsAppSDK@1.8.260416003"),
            task.nugetPackages.get(),
        )
        assertFalse("Windows.UI.Composition" in task.excludeTypes.get())
        // ProjectBuilder does not execute the producing restore task.
        task.winAppRestoreLockFiles.setFrom(emptyList<java.io.File>())
        assertEquals(
            emptySet<java.io.File>(),
            task.restoredNuGetPackageContentFiles.files,
        )
        assertEquals(
            listOf(
                "-Xmx128m",
                "-Xss512k",
                "-XX:+UseSerialGC",
                "-XX:ReservedCodeCacheSize=32m",
            ),
            task.authoringScannerJvmArgs.get(),
        )
        assertEquals(
            listOf(
                "-Xmx2048m",
                "-XX:+UseSerialGC",
                "-Dfile.encoding=UTF-8",
            ),
            task.generatorWorkerJvmArgs.get(),
        )
        val generatorWorkerConfiguration = project.configurations.getByName(KOTLIN_WINRT_GENERATOR_WORKER_CONFIGURATION)
        assertTrue(generatorWorkerConfiguration.isCanBeResolved)
        assertFalse(generatorWorkerConfiguration.isCanBeConsumed)
        val generatorWorkerDependencyNames = generatorWorkerConfiguration.dependencies.mapTo(mutableSetOf()) { it.name }
        assertTrue("kotlinpoet-jvm" in generatorWorkerDependencyNames)
        val publishedWorkerDependencyNames = setOf("winrt-runtime", "winrt-metadata", "winrt-generator")
        if (generatorWorkerDependencyNames.any { it in publishedWorkerDependencyNames }) {
            assertEquals(publishedWorkerDependencyNames + "kotlinpoet-jvm", generatorWorkerDependencyNames)
        } else {
            val generatorCodeSource = KotlinProjectionGenerator::class.java.protectionDomain.codeSource.location
                .toURI()
                .let(Path::of)
                .toAbsolutePath()
                .normalize()
            assertTrue(
                task.generatorWorkerClasspath.files.any { file ->
                    file.toPath().toAbsolutePath().normalize() == generatorCodeSource
                },
            )
        }
        assertEquals(project.name, task.authoringAssemblyName.get())
        assertEquals("${project.name}.jar", task.authoringTargetArtifactName.get())
    }

    @Test
    fun included_tools_require_a_complete_current_version_and_never_reuse_unbuilt_compiler_variants() {
        val root = Files.createTempDirectory("winrt-included-tools")
        try {
            fun jar(path: String) = root.resolve("$path.jar").toFile().apply { parentFile.mkdirs(); createNewFile() }
            val modules = listOf("winrt-runtime-contracts", "winrt-runtime", "winrt-metadata", "winrt-generator")
            val contracts = jar("winrt-runtime/contracts/libs/winrt-runtime-contracts-jvm-1.0")
            val runtime = jar("winrt-runtime/libs/winrt-runtime-jvm-1.0")
            val metadata = jar("winrt-metadata/libs/winrt-metadata-1.0")
            jar("winrt-generator/libs/winrt-generator-0.9")
            jar("winrt-generator/libs/winrt-generator-1.0-sources")
            assertTrue(includedWinRTToolArtifacts(root, "1.0", modules).isEmpty())
            val generator = jar("winrt-generator/libs/winrt-generator-1.0")
            assertEquals(listOf(contracts, runtime, metadata, generator), includedWinRTToolArtifacts(root, "1.0", modules))
            val variant = "winrt-compiler-plugin-kotlin-2.4.0"
            jar("winrt-compiler-plugin/compiler-kotlin-2-4-0/libs/$variant-1.0")
            assertTrue(includedWinRTToolArtifacts(root, "1.0", listOf(variant)).isEmpty())
        } finally { root.toFile().deleteRecursively() }
    }

    @Test
    fun generator_worker_prefers_local_project_dependencies_when_available() {
        val root = ProjectBuilder.builder().withName("root").build()
        ProjectBuilder.builder().withParent(root).withName("winrt-runtime").build()
        ProjectBuilder.builder().withParent(root).withName("winrt-metadata").build()
        ProjectBuilder.builder().withParent(root).withName("winrt-generator").build()
        val project = ProjectBuilder.builder().withParent(root).withName("app").build()

        project.pluginManager.apply(KotlinWindowsToolkitPlugin::class.java)

        val generatorWorkerConfiguration = project.configurations.getByName(KOTLIN_WINRT_GENERATOR_WORKER_CONFIGURATION)
        val projectDependencyPaths = generatorWorkerConfiguration.dependencies
            .filterIsInstance<ProjectDependency>()
            .mapTo(mutableSetOf()) { dependency -> dependency.path }

        assertEquals(
            setOf(":winrt-runtime", ":winrt-metadata", ":winrt-generator"),
            projectDependencyPaths,
        )
    }

    @Test
    fun microsoft_nuget_packages_default_to_local_projection_generation() {
        val project = ProjectBuilder.builder().build()

        project.pluginManager.apply(KotlinWindowsToolkitPlugin::class.java)
        val extension = project.extensions.getByType(WindowsExtension::class.java)
        extension.packageReferences.nugetPackage("Microsoft.WindowsAppSDK", "1.8.260416003")
        extension.packageReferences.nugetPackage("Microsoft.Windows.SDK.NET.Ref", "10.0.26100.0")

        val generationTask = project.tasks.named("generateWinRTProjections", GenerateWinRTProjectionsTask::class.java).get()
        val identityTask = project.tasks.named("generateWinRTIdentity", GenerateWinRTIdentityTask::class.java).get()

        assertEquals(
            setOf("Microsoft.WindowsAppSDK@1.8.260416003", "Microsoft.Windows.SDK.NET.Ref@10.0.26100.0"),
            generationTask.nugetPackages.get().toSet(),
        )
        assertEquals(
            setOf("Microsoft.WindowsAppSDK@1.8.260416003", "Microsoft.Windows.SDK.NET.Ref@10.0.26100.0"),
            identityTask.nugetPackages.get().toSet(),
        )
    }

    @Test
    fun ordinary_nuget_package_defaults_to_projection_generation() {
        val project = ProjectBuilder.builder().build()

        project.pluginManager.apply(KotlinWindowsToolkitPlugin::class.java)
        val extension = project.extensions.getByType(WindowsExtension::class.java)
        extension.packageReferences.nugetPackage("Sample.Package", "1.0.0")

        val generationTask = project.tasks.named("generateWinRTProjections", GenerateWinRTProjectionsTask::class.java).get()
        val identityTask = project.tasks.named("generateWinRTIdentity", GenerateWinRTIdentityTask::class.java).get()

        assertEquals(listOf("Sample.Package@1.0.0"), generationTask.nugetPackages.get())
        assertEquals(listOf("Sample.Package@1.0.0"), identityTask.nugetPackages.get())
    }

    @Test
    fun application_without_windows_app_sdk_dependency_keeps_auto_configuration() {
        val project = ProjectBuilder.builder().withName("pure-winrt-app").build()
        project.pluginManager.apply(KotlinWindowsToolkitPlugin::class.java)
        val extension = project.extensions.getByType(WindowsExtension::class.java)

        extension.application { application ->
            application.mainClass.set("sample.MainKt")
        }

        assertEquals(
            WindowsAppSdkDeployment.Auto,
            extension.application.windowsAppSdkDeployment.get(),
        )

        val host = project.tasks.named(
            "buildWinAppHostJvmMain",
            BuildWinAppHostTask::class.java,
        ).get()
        assertEquals(WindowsAppSdkDeployment.None, host.windowsAppSdkDeployment.get())
    }

    @Test
    fun auto_deployment_selects_framework_dependent_for_windows_app_sdk_packages() {
        val project = ProjectBuilder.builder().withName("winui-app").build()
        project.pluginManager.apply("java")
        project.pluginManager.apply(KotlinWindowsToolkitPlugin::class.java)
        val extension = project.extensions.getByType(WindowsExtension::class.java)
        extension.packageReferences.nugetPackage("Microsoft.WindowsAppSDK", "2.2.0")
        extension.application { application ->
            application.mainClass.set("sample.MainKt")
        }

        val host = project.tasks.named(
            "buildWinAppHostJvmMain",
            BuildWinAppHostTask::class.java,
        ).get()
        assertEquals(WindowsAppSdkDeployment.Auto, extension.application.windowsAppSdkDeployment.get())
        assertEquals(WindowsAppSdkDeployment.FrameworkDependent, host.windowsAppSdkDeployment.get())
    }

    @Test
    fun auto_deployment_selects_framework_dependent_for_windows_app_sdk_winui_split_package() {
        val project = ProjectBuilder.builder().withName("winui-split-package-app").build()
        project.pluginManager.apply("java")
        project.pluginManager.apply(KotlinWindowsToolkitPlugin::class.java)
        val extension = project.extensions.getByType(WindowsExtension::class.java)
        extension.packageReferences.nugetPackage("Microsoft.WindowsAppSDK.WinUI", "2.2.0")
        extension.application { application ->
            application.mainClass.set("sample.MainKt")
        }

        val host = project.tasks.named(
            "buildWinAppHostJvmMain",
            BuildWinAppHostTask::class.java,
        ).get()
        assertEquals(WindowsAppSdkDeployment.FrameworkDependent, host.windowsAppSdkDeployment.get())
    }

    @Test
    fun auto_deployment_falls_back_to_self_contained_when_restore_cannot_supply_framework_bootstrap() {
        val project = ProjectBuilder.builder().withName("winui-self-contained-fallback").build()
        project.pluginManager.apply("java")
        project.pluginManager.apply(KotlinWindowsToolkitPlugin::class.java)
        val extension = project.extensions.getByType(WindowsExtension::class.java)
        extension.packageReferences.restoreNuGetPackages.set(false)
        extension.packageReferences.nugetPackage("Microsoft.WindowsAppSDK", "2.2.0")
        extension.application { application ->
            application.mainClass.set("sample.MainKt")
        }

        val host = project.tasks.named(
            "buildWinAppHostJvmMain",
            BuildWinAppHostTask::class.java,
        ).get()
        assertEquals(WindowsAppSdkDeployment.SelfContained, host.windowsAppSdkDeployment.get())
    }

    @Test
    fun auto_deployment_uses_explicit_framework_bootstrap_when_restore_is_disabled() {
        val project = ProjectBuilder.builder().withName("winui-explicit-bootstrap").build()
        project.pluginManager.apply("java")
        project.pluginManager.apply(KotlinWindowsToolkitPlugin::class.java)
        val extension = project.extensions.getByType(WindowsExtension::class.java)
        val bootstrap = project.layout.buildDirectory
            .file("runtime-assets/Microsoft.WindowsAppRuntime.Bootstrap.dll")
            .get()
            .asFile
            .toPath()
        Files.createDirectories(bootstrap.parent)
        Files.writeString(bootstrap, "bootstrap")
        extension.packageReferences.restoreNuGetPackages.set(false)
        extension.application.runtimeAsset(bootstrap)
        extension.packageReferences.nugetPackage("Microsoft.WindowsAppSDK", "2.2.0")
        extension.application { application ->
            application.mainClass.set("sample.MainKt")
        }

        val host = project.tasks.named(
            "buildWinAppHostJvmMain",
            BuildWinAppHostTask::class.java,
        ).get()
        assertEquals(WindowsAppSdkDeployment.FrameworkDependent, host.windowsAppSdkDeployment.get())
    }

    @Test
    fun prebuilt_nuget_package_can_opt_out_of_local_projection_generation() {
        val project = ProjectBuilder.builder().build()

        project.pluginManager.apply(KotlinWindowsToolkitPlugin::class.java)
        val extension = project.extensions.getByType(WindowsExtension::class.java)
        extension.packageReferences.nugetPackage("Microsoft.WindowsAppSDK", "1.8.260416003") { pkg ->
            pkg.generateProjection = false
        }

        val generationTask = project.tasks.named("generateWinRTProjections", GenerateWinRTProjectionsTask::class.java).get()
        val identityTask = project.tasks.named("generateWinRTIdentity", GenerateWinRTIdentityTask::class.java).get()

        assertEquals(emptyList<String>(), generationTask.nugetPackages.get())
        assertEquals(listOf("Microsoft.WindowsAppSDK@1.8.260416003"), identityTask.nugetPackages.get())
    }

    @Test
    fun projection_inputs_keep_third_party_winmd_nuget_identity_and_local_generation_opt_in() {
        val root = ProjectBuilder.builder().withName("root").build()
        val dependency = ProjectBuilder.builder().withName("dependency").withParent(root).build()
        val app = ProjectBuilder.builder().withName("app").withParent(root).build()
        Files.createDirectories(app.projectDir.toPath())
        val winmd = app.projectDir.toPath().resolve("Sample.Component.winmd")
        Files.writeString(winmd, "metadata")
        val thirdPartyPackageRoot = app.projectDir.toPath().resolve("nuget-cache/sample.package/1.0.0")
        val preprojectedPackageRoot = app.projectDir.toPath().resolve("nuget-cache/microsoft.windowsappsdk/1.8.260416003")
        Files.createDirectories(thirdPartyPackageRoot.resolve("lib/net8.0"))
        Files.createDirectories(preprojectedPackageRoot.resolve("lib/net8.0"))
        Files.writeString(thirdPartyPackageRoot.resolve("lib/net8.0/Sample.Package.winmd"), "metadata")
        Files.writeString(preprojectedPackageRoot.resolve("lib/net8.0/Microsoft.UI.Xaml.winmd"), "metadata")

        dependency.pluginManager.apply(KotlinWindowsToolkitPlugin::class.java)
        app.pluginManager.apply("java")
        app.pluginManager.apply(KotlinWindowsToolkitPlugin::class.java)
        app.dependencies.add("implementation", dependency)
        val extension = app.extensions.getByType(WindowsExtension::class.java)
        extension.packageReferences.winmd(winmd)
        extension.packageReferences.restoreNuGetPackages.set(false)
        extension.packageReferences.nugetPackage("Sample.Package", "1.0.0")
        extension.packageReferences.nugetPackage("Microsoft.WindowsAppSDK", "1.8.260416003") { pkg ->
            pkg.generateProjection = true
        }

        // Package content comes from WinApp's authoritative lock, not a cache scan.
        listOf(thirdPartyPackageRoot, preprojectedPackageRoot).forEach { packageRoot ->
            Files.writeString(packageRoot.resolve("fixture.nuspec"), "<package />")
        }
        writeWinAppRestoreFixture(app.projectDir.toPath().resolve("nuget-cache"))
        val lock = app.tasks.named("restoreWinAppDependencies", RestoreWinAppDependenciesTask::class.java)
            .get().winmdLockFile.get().asFile.toPath()
        Files.createDirectories(lock.parent)
        Files.copy(app.projectDir.toPath().resolve("nuget-cache/fixture-lock.json"), lock)

        val generationTask = app.tasks.named("generateWinRTProjections", GenerateWinRTProjectionsTask::class.java).get()
        val mergeTask = app.tasks.named("mergeWinRTCompilerSupport", MergeWinRTCompilerSupportTask::class.java).get()

        assertEquals(listOf(winmd.toString()), generationTask.metadataInputs.get())
        assertEquals(
            setOf("Sample.Package@1.0.0", "Microsoft.WindowsAppSDK@1.8.260416003"),
            generationTask.nugetPackages.get().toSet(),
        )
        generationTask.winAppRestoreLockFiles.setFrom(lock.toFile())
        assertEquals(
            listOf(thirdPartyPackageRoot, preprojectedPackageRoot).flatMap { root ->
                root.toFile().walkTopDown().filter { it.isFile &&
                    (it.extension.equals("winmd", true) || it.extension.equals("nuspec", true)) }.toList()
            }.toSet(),
            generationTask.restoredNuGetPackageContentFiles.files,
        )
        assertTrue(generationTask.dependencyIdentityFiles.files.isNotEmpty())
        assertTrue(mergeTask.dependencyIdentityFiles.files.isNotEmpty())
    }

    @Test
    fun windows_sdk_defaults_to_no_projection_generation() {
        val project = ProjectBuilder.builder().build()

        project.pluginManager.apply(KotlinWindowsToolkitPlugin::class.java)
        val extension = project.extensions.getByType(WindowsExtension::class.java)
        extension.packageReferences.windowsSdk("10.0.26100.0", includeExtensions = true)

        val generationTask = project.tasks.named("generateWinRTProjections", GenerateWinRTProjectionsTask::class.java).get()
        val identityTask = project.tasks.named("generateWinRTIdentity", GenerateWinRTIdentityTask::class.java).get()

        assertEquals("10.0.26100.0", generationTask.windowsSdkVersion.get())
        assertTrue(generationTask.includeWindowsSdkExtensions.get())
        assertFalse(generationTask.generateWindowsSdkProjection.get())
        assertEquals("10.0.26100.0", identityTask.windowsSdkVersion.get())
        assertTrue(identityTask.includeWindowsSdkExtensions.get())
    }

    @Test
    fun plugin_adds_runtime_dependency_to_jvm_projects() {
        val project = ProjectBuilder.builder().build()

        project.pluginManager.apply("org.jetbrains.kotlin.jvm")
        project.pluginManager.apply(KotlinWindowsToolkitPlugin::class.java)

        val implementationDependencies = project.configurations.getByName("implementation").dependencies
        assertHasKotlinWinRTRuntimeDependency(implementationDependencies)
        assertHasKotlinWinRTAuthoringDependency(implementationDependencies)
    }

    @Test
    fun plugin_adds_runtime_dependency_to_kmp_winui_main_not_common_main() {
        val project = ProjectBuilder.builder().build()

        project.pluginManager.apply("org.jetbrains.kotlin.multiplatform")
        project.pluginManager.apply(KotlinWindowsToolkitPlugin::class.java)

        assertDoesNotHaveKotlinWinRTRuntimeDependency(
            project.configurations.getByName("commonMainImplementation").dependencies,
        )
        assertHasKotlinWinRTRuntimeDependency(
            project.configurations.getByName("winuiMainImplementation").dependencies,
        )
        assertHasKotlinWinRTAuthoringDependency(
            project.configurations.getByName("winuiMainImplementation").dependencies,
        )
    }

    @Test
    fun plugin_under_test_runtime_dependencies_use_local_artifacts_for_winui_main() {
        val project = ProjectBuilder.builder().build()

        project.pluginManager.apply("org.jetbrains.kotlin.multiplatform")
        project.pluginManager.apply(KotlinWindowsToolkitPlugin::class.java)

        val implementationDependencies = project.configurations.getByName("winuiMainImplementation").dependencies
        assertHasKotlinWinRTRuntimeDependency(implementationDependencies)
        assertHasKotlinWinRTAuthoringDependency(implementationDependencies)
        assertDoesNotHaveExternalKotlinWinRTModuleDependency(implementationDependencies, "winrt-runtime")
        assertDoesNotHaveExternalKotlinWinRTModuleDependency(implementationDependencies, "winrt-authoring")
    }

    @Test
    fun plugin_adds_authoring_dependency_to_kmp_winui_main() {
        val project = ProjectBuilder.builder().build()

        project.pluginManager.apply("org.jetbrains.kotlin.multiplatform")
        project.pluginManager.apply(KotlinWindowsToolkitPlugin::class.java)

        val implementationDependencies = project.configurations.getByName("winuiMainImplementation").dependencies
        assertHasKotlinWinRTAuthoringDependency(implementationDependencies)
    }

    @Test
    fun plugin_adds_authoring_dependency_to_kmp_jvm_main() {
        val project = ProjectBuilder.builder().build()

        project.pluginManager.apply("org.jetbrains.kotlin.multiplatform")
        project.extensions.getByType(KotlinMultiplatformExtension::class.java).jvm("winuiJvm")
        project.pluginManager.apply(KotlinWindowsToolkitPlugin::class.java)

        val implementationDependencies = project.configurations.getByName("winuiJvmMainImplementation").dependencies
        assertHasKotlinWinRTAuthoringDependency(implementationDependencies)
    }

    @Test
    fun jvm_compilation_declares_compiler_authored_handoff_outputs() {
        val project = ProjectBuilder.builder().build()

        project.pluginManager.apply("org.jetbrains.kotlin.jvm")
        project.pluginManager.apply(KotlinWindowsToolkitPlugin::class.java)

        val compileTask = project.tasks.named("compileKotlin", KotlinJvmCompile::class.java).get()
        val outputPaths = compileTask.outputs.files.files
            .map { file -> file.toPath().toString().replace("\\", "/") }
            .toSet()

        listOf(
            "build/classes/kotlin/main/kotlin-winrt/type-index.tsv",
            "build/classes/kotlin/main/kotlin-winrt/authored-candidates.tsv",
            "build/classes/kotlin/main/kotlin-winrt-authoring/authored-metadata.tsv",
            "build/classes/kotlin/main/kotlin-winrt-authoring/test.winmd",
            "build/classes/kotlin/main/kotlin-winrt-authoring/test.host.json",
        ).forEach { expectedSuffix ->
            assertTrue(
                "compileKotlin must declare JVM compiler-authored handoff output $expectedSuffix in:\n" +
                    outputPaths.sorted().joinToString("\n"),
                outputPaths.any { path -> path.endsWith(expectedSuffix) },
            )
        }
    }

    @Test
    fun jvm_compiler_target_follows_application_toolchain_configuration() {
        val project = ProjectBuilder.builder().build()

        project.pluginManager.apply("org.jetbrains.kotlin.jvm")
        project.pluginManager.apply(KotlinWindowsToolkitPlugin::class.java)
        project.extensions.getByType(WindowsExtension::class.java).application { application ->
            application.jvmToolchain(21)
        }

        val compileTask = project.tasks.named("compileKotlin", KotlinJvmCompile::class.java).get()
        assertEquals("21", compileTask.compilerOptions.jvmTarget.get().target)
        assertTrue(compileTask.compilerOptions.freeCompilerArgs.get().contains("-Xjdk-release=21"))
    }

    @Test
    fun projection_compilations_follow_relocated_producers_without_importing_jvm_tasks_into_native() {
        val project = ProjectBuilder.builder().build()
        project.pluginManager.apply("org.jetbrains.kotlin.multiplatform")
        val kotlin = project.extensions.getByType(KotlinMultiplatformExtension::class.java)
        val jvm = kotlin.jvm("desktop")
        val native = kotlin.mingwX64()
        project.pluginManager.apply(KotlinWindowsToolkitPlugin::class.java)
        project.extensions.getByType(WindowsExtension::class.java).packageReferences.type("Windows.Foundation.Uri")
        fun probe(path: String) = project.file("build/$path/Probe.kt").apply {
            parentFile.mkdirs()
            writeText("@file:Suppress(\"KOTLIN_WINRT_GENERATED\")\nclass Probe")
        }
        val stale = probe("generated/kotlin-winrt/src/winuiMain/kotlin")
        val inputs = listOf("", "Reference").associateWith { kind ->
            val source = probe("custom/$kind/src")
            val support = probe("custom/$kind/support")
            project.afterEvaluate {
                project.tasks.named("generateWinRT${kind}Projections", GenerateWinRTProjectionsTask::class.java)
                    .get().outputDirectory.set(source.parentFile)
                project.tasks.named("mergeWinRT${kind}CompilerSupport", MergeWinRTCompilerSupportTask::class.java)
                    .get().outputDirectory.set(support.parentFile)
            }
            setOf(source, support)
        }
        (project as org.gradle.api.internal.project.ProjectInternal).evaluate()
        inputs.forEach { (kind, files) ->
            val projection = project.tasks.named("compileKotlinWinRTProjectionDesktop$kind", KotlinCompile::class.java).get()
            assertEquals(files, projection.sources.files)
            val klib = native.compilations.getByName("winRTProjection$kind").compileTaskProvider.get()
            assertEquals(files, klib.sources.files)
        }
        val scanner = project.tasks.named("generateWinRTAuthoringCandidates", GenerateWinRTAuthoringCandidatesTask::class.java).get()
        assertFalse(scanner.sourceRoots.files.any { it.toPath().startsWith(project.file("build/custom").toPath()) })
        val business = jvm.compilations.getByName("main").compileTaskProvider.get() as KotlinCompile
        assertFalse(business.sources.files.any { it == stale || it in inputs.getValue("") })
        val nativeDependencies = taskDependencyNames(native.compilations.getByName("main").compileTaskProvider.get())
        assertFalse("generateWinRTProjections" in nativeDependencies)
        assertFalse("mergeWinRTCompilerSupport" in nativeDependencies)
    }

    @Test
    fun native_projection_compilers_select_dependency_contracts_and_link_selects_demand() {
        val project = ProjectBuilder.builder().withName("native-contract-selection").build()
        project.pluginManager.apply("org.jetbrains.kotlin.multiplatform")
        val kotlin = project.extensions.getByType(KotlinMultiplatformExtension::class.java)
        val target = kotlin.mingwX64()
        target.compilations.create("custom")
        target.binaries.executable()
        project.pluginManager.apply(KotlinWindowsToolkitPlugin::class.java)
        (project as org.gradle.api.internal.project.ProjectInternal).evaluate()
        target.compilations.forEach { compilation ->
            val task = compilation.compileTaskProvider.get()
            val root = project.layout.buildDirectory.dir("kotlin-winrt/native-authoring/${task.name}").get().asFile
            assertTrue("${task.name} must cache its WinRT compiler outputs", root in task.outputs.files.files)
        }
        listOf("main", "winRTProjection", "winRTProjectionReference").forEach { name ->
            val compilation = target.compilations.getByName(name)
            assertEquals(name, "reference", project.configurations.getByName(compilation.compileDependencyConfigurationName)
                .attributes.getAttribute(WINRT_NATIVE_PROJECTION_ARTIFACT))
        }
        assertEquals("demand", project.configurations.getByName("mingwX64MainWinRTLink")
            .attributes.getAttribute(WINRT_NATIVE_PROJECTION_ARTIFACT))
        assertTrue(project.tasks.getByName("releaseExecutableWinRTDemandImplementation") is BuildWinRTNativeDemandTask)
        val testDemand = project.tasks.getByName("debugTestWinRTDemandImplementation") as BuildWinRTNativeDemandTask
        val localUses = testDemand.localUses.files.map { it.invariantSeparatorsPath }
        assertTrue(localUses.any { it.contains("/compileKotlinMingwX64/") })
        assertTrue(localUses.any { it.contains("/compileTestKotlinMingwX64/") })
        assertFalse(localUses.any { it.contains("/compileWinRTProjectionReferenceKotlinMingwX64/") })
    }

    @Test
    @OptIn(org.jetbrains.kotlin.gradle.InternalKotlinGradlePluginApi::class)
    fun native_projection_compilation_keeps_local_reference_and_publishes_header() {
        // CsWinRT's public reference assembly excludes ordinary implementation bodies;
        // the producer may retain its private compiler output for overlay friendship.
        val project = ProjectBuilder.builder().withName("native-projection-owner").build()
        project.pluginManager.apply("org.jetbrains.kotlin.multiplatform")
        val kotlin = project.extensions.getByType(KotlinMultiplatformExtension::class.java)
        val target = kotlin.mingwX64()
        project.pluginManager.apply(KotlinWindowsToolkitPlugin::class.java)
        val winmd = project.file("Sample.winmd").toPath()
        WinRTPortableExecutableMetadataWriter.writeProjectionFixtureWinmd(
            assemblyName = "Sample",
            interfaces = listOf(WinRTPortableExecutableInterfaceDescriptor(
                interfaceName = "Sample.IProbe",
                iid = "00000000-0000-0000-0000-000000000001",
            )),
            runtimeClasses = emptyList(),
            outputFile = winmd,
        )
        project.extensions.getByType(WindowsExtension::class.java).packageReferences.apply {
            metadataInputs.set(listOf(winmd.toString()))
            type("Sample.IProbe")
        }
        val legacyGenerated = project.file("build/generated/kotlin-winrt/src/winuiMain/kotlin/Projection.kt")
        legacyGenerated.parentFile.mkdirs()
        legacyGenerated.writeText("@file:Suppress(\"KOTLIN_WINRT_GENERATED\")\nclass Projection")
        val overlay = legacyGenerated.resolveSibling("Overlay.kt")
        overlay.writeText("// KOTLIN_WINRT_BUSINESS_OVERLAY\n@file:Suppress(\"KOTLIN_WINRT_GENERATED\")\nclass Overlay")
        val nativeOverlay = project.file("build/$NATIVE_BUSINESS_PROJECTION_ROOT/overlays/Overlay.kt")
        nativeOverlay.parentFile.mkdirs()
        nativeOverlay.writeText(overlay.readText())
        val nativeDetails = project.file("build/$NATIVE_BUSINESS_PROJECTION_ROOT/authoring/sourceSets/winuiMain/Details.kt")
        nativeDetails.parentFile.mkdirs()
        nativeDetails.writeText("class Details")
        val jvmOnlyDetails = project.file("build/$NATIVE_BUSINESS_PROJECTION_ROOT/authoring/sourceSets/winuiJvmMain/JvmDetails.kt")
        jvmOnlyDetails.parentFile.mkdirs()
        jvmOnlyDetails.writeText("class JvmDetails")
        val business = project.file("src/winuiMain/kotlin/Business.kt")
        business.parentFile.mkdirs()
        business.writeText("class Business")
        project.dependencies.add("winuiMainImplementation", "example:business-only:1.0")
        val metadataTransform = project.tasks.register(
            "transformCommonMainDependenciesMetadata",
            org.gradle.api.DefaultTask::class.java,
        )
        (project as org.gradle.api.internal.project.ProjectInternal).evaluate()

        // Generation is deferred to the producer task; configuration only assigns ownership.
        assertTrue(legacyGenerated.isFile)
        val generated = legacyGenerated
        assertFalse(project.file("build/generated/kotlin-winrt/src/winuiMain/kotlin/sample/sample.kt").exists())
        assertTrue(overlay.isFile)
        val projection = target.compilations.getByName("winRTProjection")
        val producer = projection.compileTaskProvider.get()
        val reference = target.compilations.getByName("winRTProjectionReference")
        val referenceCompiler = reference.compileTaskProvider.get()
        val header = project.tasks.named("mingwX64WinRTProjectionReferenceKlib", PackWinRTNativeHeaderTask::class.java).get()
        fun relativeRoots(task: KotlinNativeCompile) = task.compilerOptions.freeCompilerArgs.get()
            .filter { it.startsWith("-Xklib-relative-path-base=") }
            .map { project.file(it.substringAfter('=')).relativeTo(project.file("build/generated/kotlin-winrt")).invariantSeparatorsPath }
        assertEquals(listOf("src/winuiMain/kotlin", "compiler-support/merged"), relativeRoots(producer))
        assertEquals(listOf("reference/src", "reference/compiler-support"), relativeRoots(referenceCompiler))
        val consumer = target.compilations.getByName("main").compileTaskProvider.get()
        val extra = project.file("build/generated/kotlin-winrt/reference/src-other/ThirdParty.kt")
        extra.parentFile.mkdirs()
        extra.writeText(generated.readText())
        consumer.source(extra.parentFile)
        assertTrue(consumer.sources.files.contains(extra))
        val metadataTransformTask = metadataTransform.get()
        assertTrue(producer.sources.files.contains(generated))
        assertFalse(producer.sources.files.contains(business))
        assertFalse(consumer.sources.files.contains(generated))
        assertFalse(consumer.commonSources.asFileTree.files.contains(generated))
        assertTrue(consumer.sources.files.contains(business))
        assertFalse(consumer.sources.files.contains(overlay))
        assertTrue(consumer.sources.files.contains(nativeOverlay))
        assertTrue(consumer.sources.files.contains(nativeDetails))
        assertTrue(consumer.commonSources.asFileTree.files.contains(nativeDetails))
        assertTrue(consumer.multiplatformStructure.fragments.get().single { it.fragmentName == "winuiMain" }
            .sources.asFileTree.files.contains(nativeDetails))
        assertFalse(consumer.sources.files.contains(jvmOnlyDetails))
        val nativeDependencies = taskDependencyNames(consumer)
        assertTrue("generateWinRTNativeAuthoring" in nativeDependencies)
        assertTrue("mergeWinRTNativeCompilerSupport" in nativeDependencies)
        assertFalse("generateWinRTProjections" in nativeDependencies)
        val details = project.tasks.named("generateCompileKotlinMingwX64WinRTCompilerAuthoredTypeDetails",
            GenerateWinRTCompilerAuthoredTypeDetailsTask::class.java).get()
        val registrars = details.projectionRegistrarFiles.files
        assertTrue(project.file("build/$NATIVE_BUSINESS_PROJECTION_ROOT/compiler-support/projection-registrar.tsv") in registrars)
        assertFalse(project.file("build/generated/kotlin-winrt/compiler-support/merged/projection-registrar.tsv") in registrars)
        assertFalse(producer.sources.files.contains(overlay))
        assertTrue(projection.associatedCompilations.isEmpty())
        assertFalse(projection.allKotlinSourceSets.any { it.name == "winuiMain" || it.name == "commonMain" })
        assertFalse(project.configurations.getByName(projection.compileDependencyConfigurationName)
            .allDependencies.any { it.name == "business-only" })
        assertTrue(producer.compilerOptions.freeCompilerArgs.get().any { it.endsWith("projectionSupportMode=embedded") })
        assertTrue(consumer.compilerOptions.freeCompilerArgs.get().any { it.endsWith("projectionSupportMode=external") })
        assertFalse(project.tasks.names.contains("generateAppxResourcesMingwX64WinRTProjection"))
        assertFalse(project.tasks.names.contains("packageAppxResourcesMingwX64WinRTProjection"))
        val published = project.configurations.getByName(target.apiElementsConfigurationName)
            .outgoing.artifacts.single { it.classifier == "winrt-projection-reference" }
        assertEquals(header.outputFile.get().asFile, published.file)
        assertTrue(published.buildDependencies.getDependencies(null).contains(header))
        assertFalse(published.buildDependencies.getDependencies(null).contains(producer))
        val localLibraries = project.configurations.getByName(
            target.compilations.getByName("main").compileDependencyConfigurationName,
        ).dependencies.withType(org.gradle.api.artifacts.FileCollectionDependency::class.java)
        assertFalse(localLibraries.any { producer in it.files.buildDependencies.getDependencies(null) })
        assertTrue(localLibraries.any { referenceCompiler.outputFile.get() in it.files.files })
        assertTrue(consumer.libraries.buildDependencies.getDependencies(consumer).contains(referenceCompiler))
        assertTrue(target.compilations.getByName("main").associatedCompilations.contains(reference))
        assertFalse(target.compilations.getByName("main").associatedCompilations.contains(projection))
        assertTrue(producer in metadataTransformTask.mustRunAfter.getDependencies(metadataTransformTask))
    }

    @Test
    fun generated_xaml_registers_compilation_before_sources_exist() {
        // XAML generation is a build producer, like the reference MSBuild Page pipeline;
        // configuration must not require its output to exist on a clean checkout.
        val root = Files.createTempDirectory("kotlin-winrt-generated-xaml-")
        val project = ProjectBuilder.builder().withProjectDir(root.toFile()).build()
        project.pluginManager.apply("org.jetbrains.kotlin.multiplatform")
        project.extensions.getByType(KotlinMultiplatformExtension::class.java).apply {
            jvm("winuiJvm")
            mingwX64()
        }
        project.pluginManager.apply(KotlinWindowsToolkitPlugin::class.java)
        project.extensions.getByType(WindowsExtension::class.java).xaml.enabled.set(true)
        (project as org.gradle.api.internal.project.ProjectInternal).evaluate()
        assertTrue(project.tasks.names.contains("compileWinRTXamlWinuiJvm"))
        assertTrue(project.tasks.names.contains("compileWinRTXamlMingwX64"))
        assertEquals(true, (project.extensions.extraProperties.get("kotlinWinRTXamlSourcesPresent") as org.gradle.api.provider.Provider<*>).get())
    }

    @Test
    fun metadata_only_xaml_compilation_reads_fragment_and_dependency_registrars() {
        val root = Files.createTempDirectory("kotlin-winrt-xaml-consumer-")
        val page = root.resolve("src/winuiMain/kotlin/sample/Page.xaml")
        Files.createDirectories(page.parent)
        Files.writeString(page, """<Page xmlns="http://schemas.microsoft.com/winfx/2006/xaml/presentation" xmlns:x="http://schemas.microsoft.com/winfx/2006/xaml" x:Class="sample.Page"/>""")
        Files.writeString(page.resolveSibling("Page.kt"), "package sample\nclass Page : microsoft.ui.xaml.controls.Page()")
        val project = ProjectBuilder.builder().withProjectDir(root.toFile()).build()
        project.pluginManager.apply("org.jetbrains.kotlin.multiplatform")
        project.extensions.getByType(KotlinMultiplatformExtension::class.java).apply {
            jvm("winuiJvm")
            mingwX64("winuiMingw")
        }
        project.pluginManager.apply(KotlinWindowsToolkitPlugin::class.java)
        // The toolkit attaches winuiMain and XAML sources after evaluation, just
        // as a consumer build does before resolving its compiler arguments.
        (project as org.gradle.api.internal.project.ProjectInternal).evaluate()
        assertEquals(false, (project.extensions.extraProperties.get("kotlinWinRTLocalGenerationRequired") as org.gradle.api.provider.Provider<*>).get())
        assertEquals(winRTSourceRootOwners(project).toString(), true,
            (project.extensions.extraProperties.get("kotlinWinRTXamlSourcesPresent") as org.gradle.api.provider.Provider<*>).get())
        listOf("compileKotlinWinuiJvm", "compileKotlinWinuiMingw").forEach { name ->
            val compile = project.tasks.named(name).get()
            val args = when (compile) {
                is KotlinJvmCompile -> compile.compilerOptions.freeCompilerArgs.get()
                is KotlinNativeCompile -> compile.compilerOptions.freeCompilerArgs.get()
                else -> error("Unexpected compiler task")
            }
            assertTrue(args.toString(), args.any { it.contains(":compilerSupportManifest=") })
            assertTrue(args.toString(), args.any { it.endsWith("projectionSupportMode=external") })
            assertFalse(args.toString(), args.any { it.contains(":compilerSupportClassOutputDirectory=") })
            val mergeTask = if (compile is KotlinNativeCompile) "mergeWinRTNativeCompilerSupport" else "mergeWinRTCompilerSupport"
            assertTrue(taskDependencyNames(compile).toString(), mergeTask in taskDependencyNames(compile))
        }
        assertFalse(project.tasks.named("generateWinRTProjections", GenerateWinRTProjectionsTask::class.java).get().emitProjectionSources.get())
    }

    @Test
    fun metadata_tasks_follow_the_projection_outputs_of_this_and_the_dependency_projects() {
        // KGP's metadata compilations read the generated authoring sources of every WinRT source
        // set, and its metadata transforms inspect the projection KLIBs, including those that the
        // dependency projects publish, whether or not the consumer applies this plugin. Neither
        // declares the producer, so the plugin wires them.
        val root = ProjectBuilder.builder().withName("consumer").build()
        val library = ProjectBuilder.builder().withName("library").withParent(root).build()
        val plainConsumer = ProjectBuilder.builder().withName("plain-consumer").withParent(root).build()
        val plainTransform = plainConsumer.tasks.register(
            "transformCommonMainDependenciesMetadata",
            org.gradle.api.DefaultTask::class.java,
        )
        for (project in listOf(library, root)) {
            project.pluginManager.apply("org.jetbrains.kotlin.multiplatform")
            project.extensions.getByType(KotlinMultiplatformExtension::class.java).mingwX64()
            project.pluginManager.apply(KotlinWindowsToolkitPlugin::class.java)
            val winmd = project.file("Sample.winmd").toPath()
            WinRTPortableExecutableMetadataWriter.writeProjectionFixtureWinmd(
                assemblyName = "Sample",
                interfaces = listOf(WinRTPortableExecutableInterfaceDescriptor(
                    interfaceName = "Sample.IProbe",
                    iid = "00000000-0000-0000-0000-000000000001",
                )),
                runtimeClasses = emptyList(),
                outputFile = winmd,
            )
            project.extensions.getByType(WindowsExtension::class.java).packageReferences.apply {
                metadataInputs.set(listOf(winmd.toString()))
                type("Sample.IProbe")
            }
        }
        root.dependencies.add("commonMainImplementation", library)
        val metadataCompile = root.tasks.register("compileCommonMainKotlinMetadata", org.gradle.api.DefaultTask::class.java)
        val metadataTransform = root.tasks.register("transformCommonMainDependenciesMetadata", org.gradle.api.DefaultTask::class.java)
        val cinteropTransform = root.tasks.register(
            "transformCommonMainCInteropDependenciesMetadata",
            org.gradle.api.DefaultTask::class.java,
        )
        (library as org.gradle.api.internal.project.ProjectInternal).evaluate()
        (root as org.gradle.api.internal.project.ProjectInternal).evaluate()

        val generate = root.tasks.getByName("generateWinRTProjections")
        val ownProjection = root.tasks.getByName("compileWinRTProjectionKotlinMingwX64")
        val libraryProjection = library.tasks.getByName("compileWinRTProjectionKotlinMingwX64")
        val compileTask = metadataCompile.get()
        assertTrue(generate in compileTask.taskDependencies.getDependencies(compileTask))
        for (transform in listOf(metadataTransform.get(), cinteropTransform.get())) {
            val predecessors = transform.mustRunAfter.getDependencies(transform)
            assertTrue(transform.name, ownProjection in predecessors)
            assertTrue(transform.name, libraryProjection in predecessors)
        }
        val plainTask = plainTransform.get()
        assertTrue(libraryProjection in plainTask.mustRunAfter.getDependencies(plainTask))
    }

    @Test
    fun runtime_only_multiplatform_native_compilation_keeps_authoring_support_without_projection_output() {
        val project = ProjectBuilder.builder().build()

        project.pluginManager.apply("org.jetbrains.kotlin.multiplatform")
        project.extensions.getByType(KotlinMultiplatformExtension::class.java).mingwX64("winuiMingw")
        project.pluginManager.apply(KotlinWindowsToolkitPlugin::class.java)

        val compileTask = project.tasks.named("compileKotlinWinuiMingw").get() as KotlinNativeCompile
        val compilerArgs = compileTask.compilerOptions.freeCompilerArgs.get()
        val joinedArgs = compilerArgs.joinToString(separator = "\n")

        assertTrue(joinedArgs, compilerArgs.any { it.contains(":authoredCandidatesOutput=") })
        assertTrue(joinedArgs, compilerArgs.any { it.contains(":authoredWinmdOutput=") })
        assertTrue(joinedArgs, compilerArgs.any { it.contains(":compilerSupportManifest=") })
        assertFalse(joinedArgs, compilerArgs.any { it.contains(":compilerSupportClassOutputDirectory=") })
    }

    @Test
    fun native_authoring_shared_library_registers_export_validation_and_identity_artifact() {
        val project = ProjectBuilder.builder().build()

        project.pluginManager.apply("org.jetbrains.kotlin.multiplatform")
        val kotlin = project.extensions.getByType(KotlinMultiplatformExtension::class.java)
        kotlin.mingwX64("winuiMingw") {
            binaries {
                sharedLib()
            }
        }
        project.pluginManager.apply(KotlinWindowsToolkitPlugin::class.java)

        val sourceSet = kotlin.targets.getByName("winuiMingw").compilations.getByName("main").defaultSourceSet
        assertTrue(
            "Native authoring host generated Kotlin source must not be scoped to a target source set:\n" +
                sourceSet.kotlin.srcDirs.joinToString("\n") { it.invariantSeparatorsPath },
            sourceSet.kotlin.srcDirs.none {
                it.invariantSeparatorsPath.endsWith("build/generated/kotlin-winrt-native-authoring-host/src/main/kotlin")
            },
        )
        val compileTask = project.tasks.named("compileKotlinWinuiMingw").get() as KotlinNativeCompile
        val compilerArgs = compileTask.compilerOptions.freeCompilerArgs.get()
        val joinedCompilerArgs = compilerArgs.joinToString("\n")
        assertTrue(joinedCompilerArgs, compilerArgs.any { it.contains(":authoredCandidatesOutput=") })
        assertTrue(joinedCompilerArgs, compilerArgs.any { it.contains(":compilerSupportManifest=") })
        val validationTaskName = "validateCompileKotlinWinuiMingwWinRTAuthoredCandidates"
        val validationTask = project.tasks.named(validationTaskName, ValidateWinRTAuthoredCandidatesTask::class.java).get()
        assertTrue(validationTask.allowTargetSpecificHostManifest.get())
        kotlin.jvm("winuiJvm")
        val jvmValidationTask = project.tasks.named(
            "validateCompileKotlinWinuiJvmWinRTAuthoredCandidates",
            ValidateWinRTAuthoredCandidatesTask::class.java,
        ).get()
        assertTrue(jvmValidationTask.allowTargetSpecificHostManifest.get())
        val validationDependencies = validationTask.taskDependencies.getDependencies(validationTask).map { it.name }
        assertTrue(
            "$validationTaskName must depend on native compile",
            "compileKotlinWinuiMingw" in validationDependencies,
        )
        assertTrue(
            "$validationTaskName must depend on scanner-generated authored artifacts",
            "generateWinRTNativeAuthoring" in validationDependencies,
        )
        val exportValidationTaskName = "validateCompileKotlinWinuiMingwWinRTNativeAuthoringExports"
        assertTrue(project.tasks.names.contains("linkReleaseSharedWinuiMingw"))
        val exportValidationTask = project.tasks.named(
            exportValidationTaskName,
            ValidateWinRTNativeAuthoringExportsTask::class.java,
        ).get()
        val checkTask = project.tasks.named("check").get()
        val checkDependencies = checkTask.taskDependencies.getDependencies(checkTask).map { it.name }
        assertTrue(
            "check must depend on native authored candidate validation",
            validationTaskName in checkDependencies,
        )
        assertFalse(
            "check should not force native DLL linking; fixture/staging or the explicit export task owns that gate",
            exportValidationTaskName in checkDependencies,
        )
        val lifecycleTaskNames = listOf(
            "classes",
            "jar",
            "assemble",
            "processResources",
            "stageWindowsPackageRuntimeAssets",
            "stageWinAppPackage",
        )
        lifecycleTaskNames
            .filter { taskName -> taskName in project.tasks.names }
            .forEach { taskName ->
                val task = project.tasks.named(taskName).get()
                val dependencies = task.taskDependencies.getDependencies(task).map { it.name }
                assertTrue(
                    "$taskName must validate native authored artifacts",
                    validationTaskName in dependencies,
                )
                assertFalse(
                    "$taskName should not force native DLL linking in the unevaluated ProjectBuilder model",
                    exportValidationTaskName in dependencies,
                )
            }
        val identityTask = project.tasks.named("generateWinRTIdentity").get()
        val identityDependencies = identityTask.taskDependencies.getDependencies(identityTask).map { it.name }
        assertFalse(
            "generateWinRTIdentity must not depend on authored validation; identity remains a forwarding surface",
            validationTaskName in identityDependencies,
        )
        val processResources = project.tasks.findByName("processResources")
        if (processResources != null) {
            val dependencies = processResources.taskDependencies.getDependencies(processResources).map { it.name }
            assertFalse(
                "native authoring must not route through JVM host DLL build",
                "buildWinRTAuthoringHost" in dependencies,
            )
        }
    }

    @Test
    fun generation_task_includes_component_xaml_resource_dictionaries_when_resource_dictionary_is_projected() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Microsoft.UI.Xaml",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Microsoft.UI.Xaml",
                            name = "ResourceDictionary",
                            kind = WinRTTypeKind.RuntimeClass,
                        ),
                    ),
                ),
                WinRTNamespace(
                    name = "WinUI3Package",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "WinUI3Package",
                            name = "Shimmer",
                            kind = WinRTTypeKind.RuntimeClass,
                        ),
                        WinRTTypeDefinition(
                            namespace = "WinUI3Package",
                            name = "Shimmer_Resource",
                            kind = WinRTTypeKind.RuntimeClass,
                            baseTypeName = "Microsoft.UI.Xaml.ResourceDictionary",
                        ),
                    ),
                ),
            ),
        )

        assertEquals(
            listOf("WinUI3Package.Shimmer_Resource"),
            automaticXamlComponentResourceDictionaryTypes(
                model,
                setOf("Microsoft.UI.Xaml.ResourceDictionary", "WinUI3Package.Shimmer"),
            ),
        )
        assertEquals(
            emptyList<String>(),
            automaticXamlComponentResourceDictionaryTypes(model, setOf("WinUI3Package.Shimmer")),
        )
    }

    @Test
    fun generation_task_uses_gradle_jar_archive_name_for_authoring_target_artifact() {
        val project = ProjectBuilder.builder().withName("mapped-component").build()
        project.version = "1.2.3"
        project.pluginManager.apply("java")
        project.pluginManager.apply(KotlinWindowsToolkitPlugin::class.java)

        val task = project.tasks.named("generateWinRTProjections", GenerateWinRTProjectionsTask::class.java).get()

        assertEquals("mapped-component-1.2.3.jar", task.authoringTargetArtifactName.get())
    }

    @Test
    fun windows_extension_defaults_to_library_and_application_block_selects_application_model() {
        val libraryProject = ProjectBuilder.builder().build()
        libraryProject.pluginManager.apply(KotlinWindowsToolkitPlugin::class.java)
        assertFalse(libraryProject.extensions.getByType(WindowsExtension::class.java).applicationEnabled.get())
        assertEquals(
            KOTLIN_WINRT_IDENTITY_ELEMENTS_CONFIGURATION,
            libraryProject.extensions.extraProperties["kotlinWinRTIdentityElements"],
        )

        val applicationProject = ProjectBuilder.builder().build()
        applicationProject.pluginManager.apply(KotlinWindowsToolkitPlugin::class.java)
        applicationProject.extensions.getByType(WindowsExtension::class.java).application {}
        assertTrue(applicationProject.extensions.getByType(WindowsExtension::class.java).applicationEnabled.get())
        assertFalse(
            applicationProject.configurations.getByName(KOTLIN_WINRT_IDENTITY_ELEMENTS_CONFIGURATION).isCanBeConsumed,
        )
        assertEquals(
            "${KOTLIN_WINRT_IDENTITY_CONFIGURATION}ApplicationJvmMain",
            applicationProject.extensions.extraProperties["kotlinWinRTIdentityJvmMain"],
        )
        assertEquals(
            "generateWinAppIdentityJvmMain",
            applicationProject.extensions.extraProperties["kotlinWinAppIdentityTaskJvmMain"],
        )
        assertEquals(
            "resolveWinRTRuntimeNuGetPackagesJvmMain",
            applicationProject.extensions.extraProperties["kotlinWinRTRuntimeNuGetPackagesTaskJvmMain"],
        )
        assertEquals(
            "stageWindowsPackageRuntimeAssetsJvmMain",
            applicationProject.extensions.extraProperties["kotlinWindowsPackageRuntimeAssetsTaskJvmMain"],
        )
        assertEquals(
            "stageWinAppPackageJvmMain",
            applicationProject.extensions.extraProperties["kotlinWinAppPackageTaskJvmMain"],
        )
        assertEquals(
            "packageWinAppJvmMain",
            applicationProject.extensions.extraProperties["kotlinWindowsPackageTaskJvmMain"],
        )
        assertEquals(
            "signWinAppPackageJvmMain",
            applicationProject.extensions.extraProperties["kotlinWindowsPackageSignTaskJvmMain"],
        )
        assertEquals(
            "installWinAppPackageJvmMain",
            applicationProject.extensions.extraProperties["kotlinWindowsPackageInstallTaskJvmMain"],
        )
    }

    @Test
    fun library_plugin_publishes_identity_variant() {
        val project = ProjectBuilder.builder().build()

        project.pluginManager.apply(KotlinWindowsToolkitPlugin::class.java)

        val identityElements = project.configurations.getByName(KOTLIN_WINRT_IDENTITY_ELEMENTS_CONFIGURATION)
        assertTrue(identityElements.isCanBeConsumed)
        assertFalse(identityElements.isCanBeResolved)
        assertEquals(
            KOTLIN_WINRT_IDENTITY_USAGE,
            identityElements.attributes.getAttribute(org.gradle.api.attributes.Usage.USAGE_ATTRIBUTE)?.name,
        )
        assertEquals(1, identityElements.outgoing.artifacts.files.files.size)
        project.tasks.named("generateWinRTIdentity", GenerateWinRTIdentityTask::class.java).get()
    }

    @Test
    fun library_identity_variant_publishes_transitive_winrt_identity_project_dependencies() {
        val root = ProjectBuilder.builder().withName("root").build()
        val libA = ProjectBuilder.builder().withName("liba").withParent(root).build()
        val libB = ProjectBuilder.builder().withName("libb").withParent(root).build()
        val runtime = ProjectBuilder.builder().withName("runtime").withParent(root).build()

        libA.pluginManager.apply(KotlinWindowsToolkitPlugin::class.java)
        runtime.pluginManager.apply("java")
        libB.pluginManager.apply("java")
        libB.pluginManager.apply(KotlinWindowsToolkitPlugin::class.java)
        libB.dependencies.add("implementation", libB.dependencies.project(mapOf("path" to ":liba")))
        libB.dependencies.add("implementation", libB.dependencies.project(mapOf("path" to ":runtime")))

        val identityElements = libB.configurations.getByName(KOTLIN_WINRT_IDENTITY_ELEMENTS_CONFIGURATION)
        val dependencyProjectPaths = identityElements.dependencies
            .filterIsInstance<ProjectDependency>()
            .map { it.path }

        assertEquals(listOf(":liba"), dependencyProjectPaths)
    }

    @Test
    fun identity_resolution_tracks_project_dependency_before_producer_plugin_evaluation() {
        val root = ProjectBuilder.builder().withName("root").build()
        ProjectBuilder.builder().withName("projectionOwner").withParent(root).build()
        val consumer = ProjectBuilder.builder().withName("consumer").withParent(root).build()

        consumer.pluginManager.apply("org.jetbrains.kotlin.multiplatform")
        consumer.pluginManager.apply(KotlinWindowsToolkitPlugin::class.java)
        consumer.dependencies.add(
            "commonMainApi",
            consumer.dependencies.project(mapOf("path" to ":projectionOwner")),
        )

        val identityDependencies = consumer.configurations
            .getByName("kotlinWinRTLibraryDependencyIdentity")
            .dependencies
            .filterIsInstance<ProjectDependency>()
            .map { it.path }

        assertEquals(listOf(":projectionOwner"), identityDependencies)
    }

    @Test
    fun identity_elements_follow_kmp_producer_plugin_applied_after_dependency_declaration() {
        val root = ProjectBuilder.builder().withName("root").build()
        val producer = ProjectBuilder.builder().withName("producer").withParent(root).build()
        val consumer = ProjectBuilder.builder().withName("consumer").withParent(root).build()

        consumer.pluginManager.apply("org.jetbrains.kotlin.multiplatform")
        consumer.pluginManager.apply(KotlinWindowsToolkitPlugin::class.java)
        consumer.dependencies.add(
            "commonMainApi",
            consumer.dependencies.project(mapOf("path" to ":producer")),
        )

        val identityElements = consumer.configurations
            .getByName(KOTLIN_WINRT_IDENTITY_ELEMENTS_CONFIGURATION)
        assertTrue(identityElements.dependencies.isEmpty())

        producer.pluginManager.apply(KotlinWindowsToolkitPlugin::class.java)

        assertEquals(
            listOf(":producer"),
            identityElements.dependencies.filterIsInstance<ProjectDependency>().map { it.path },
        )
    }

    @Test
    fun identity_elements_exclude_unverified_kmp_runtime_project_dependency() {
        val root = ProjectBuilder.builder().withName("root").build()
        ProjectBuilder.builder().withName("runtime").withParent(root).build()
        val consumer = ProjectBuilder.builder().withName("consumer").withParent(root).build()

        consumer.pluginManager.apply("org.jetbrains.kotlin.multiplatform")
        consumer.pluginManager.apply(KotlinWindowsToolkitPlugin::class.java)
        consumer.dependencies.add(
            "commonMainApi",
            consumer.dependencies.project(mapOf("path" to ":runtime")),
        )

        val identityElements = consumer.configurations
            .getByName(KOTLIN_WINRT_IDENTITY_ELEMENTS_CONFIGURATION)
            .dependencies
            .filterIsInstance<ProjectDependency>()
            .map { it.path }
        val identityDependencies = consumer.configurations
            .getByName("kotlinWinRTLibraryDependencyIdentity")
            .dependencies
            .filterIsInstance<ProjectDependency>()
            .map { it.path }

        assertTrue(identityElements.isEmpty())
        assertEquals(listOf(":runtime"), identityDependencies)
    }

    @Test
    fun forwarding_library_identity_forwards_dependencies_without_authored_validation_cycle() {
        val root = ProjectBuilder.builder().withName("root").build()
        val producer = ProjectBuilder.builder().withName("producer").withParent(root).build()
        val forwardingLibrary = ProjectBuilder.builder().withName("forwarding").withParent(root).build()

        producer.pluginManager.apply(KotlinWindowsToolkitPlugin::class.java)
        forwardingLibrary.pluginManager.apply("org.jetbrains.kotlin.multiplatform")
        forwardingLibrary.extensions.getByType(KotlinMultiplatformExtension::class.java).jvm("winuiJvm")
        forwardingLibrary.pluginManager.apply(KotlinWindowsToolkitPlugin::class.java)
        forwardingLibrary.dependencies.add(
            "winuiMainImplementation",
            forwardingLibrary.dependencies.project(mapOf("path" to ":producer")),
        )

        val identityElements = forwardingLibrary.configurations.getByName(KOTLIN_WINRT_IDENTITY_ELEMENTS_CONFIGURATION)
        val dependencyProjectPaths = identityElements.dependencies
            .filterIsInstance<ProjectDependency>()
            .map { it.path }
        val compileTask = forwardingLibrary.tasks.named("compileKotlinWinuiJvm", KotlinJvmCompile::class.java).get()
        val compileDependencies = declaredTaskDependencyNames(compileTask)
        val identityTask = forwardingLibrary.tasks.named("generateWinRTIdentity", GenerateWinRTIdentityTask::class.java).get()
        val identityDependencies = declaredTaskDependencyNames(identityTask)

        assertTrue(identityElements.isCanBeConsumed)
        assertEquals(listOf(":producer"), dependencyProjectPaths)
        assertTrue(
            "forwarding library compile must retain authoring preparation: $compileDependencies",
            "generateWinRTProjections" in compileDependencies,
        )
        assertTrue(
            "forwarding library identity must retain authoring metadata preparation: $identityDependencies",
            "generateWinRTProjections" in identityDependencies,
        )
        assertFalse(
            "forwarding library identity dependencies: $identityDependencies",
            identityDependencies.any { it.startsWith("validateCompileKotlin") && it.endsWith("WinRTAuthoredCandidates") },
        )
        assertFalse(
            "forwarding library identity must not build the target jar or it can cycle through validation/compile: $identityDependencies",
            "winuiJvmJar" in identityDependencies,
        )
    }

    @Test
    fun runtime_only_winui_library_keeps_authoring_preparation_without_local_projection_output() {
        val root = ProjectBuilder.builder().withName("root").build()
        val projectionOwner = ProjectBuilder.builder().withName("projectionOwner").withParent(root).build()
        val runtimeConsumer = ProjectBuilder.builder().withName("runtimeConsumer").withParent(root).build()

        projectionOwner.pluginManager.apply("org.jetbrains.kotlin.multiplatform")
        projectionOwner.extensions.getByType(KotlinMultiplatformExtension::class.java).jvm("winuiJvm")
        projectionOwner.pluginManager.apply(KotlinWindowsToolkitPlugin::class.java)
        runtimeConsumer.pluginManager.apply("org.jetbrains.kotlin.multiplatform")
        runtimeConsumer.extensions.getByType(KotlinMultiplatformExtension::class.java).jvm("winuiJvm")
        runtimeConsumer.pluginManager.apply(KotlinWindowsToolkitPlugin::class.java)
        runtimeConsumer.dependencies.add(
            "winuiMainImplementation",
            runtimeConsumer.dependencies.project(mapOf("path" to ":projectionOwner")),
        )

        val implementationDependencies = runtimeConsumer.configurations.getByName("winuiMainImplementation").dependencies
        val compileTask = runtimeConsumer.tasks.named("compileKotlinWinuiJvm", KotlinJvmCompile::class.java).get()
        val compileDependencies = taskDependencyNames(compileTask)
        val compilerArguments = compileTask.compilerOptions.freeCompilerArgs.get()
        val identityTask = runtimeConsumer.tasks.named("generateWinRTIdentity", GenerateWinRTIdentityTask::class.java).get()
        val identityDependencies = taskDependencyNames(identityTask)
        val generateTask = runtimeConsumer.tasks.named(
            "generateWinRTProjections",
            GenerateWinRTProjectionsTask::class.java,
        ).get()

        assertHasKotlinWinRTRuntimeDependency(implementationDependencies)
        assertHasKotlinWinRTAuthoringDependency(implementationDependencies)
        assertTrue(
            "runtime-only WinUI library compile must retain authoring preparation: $compileDependencies",
            "generateWinRTProjections" in compileDependencies,
        )
        assertFalse(generateTask.emitProjectionSources.get())
        assertTrue(
            "runtime-only WinUI library compile must retain authoring compiler support: $compileDependencies",
            "mergeWinRTCompilerSupport" in compileDependencies,
        )
        assertTrue(
            "runtime-only WinUI library identity must retain authoring metadata preparation: $identityDependencies",
            "generateWinRTProjections" in identityDependencies,
        )
        assertTrue(compilerArguments.any { argument -> argument.contains(":authoredCandidatesOutput=") })
        assertTrue(compilerArguments.any { argument -> argument.contains(":compilerSupportManifest=") })
    }

    @Test
    fun runtime_only_winui_library_does_not_fail_open_on_unrelated_identity_resolution() {
        val project = ProjectBuilder.builder().build()

        project.configurations.configureEach { configuration ->
            if (configuration.name == "kotlinWinRTLibraryDependencyIdentity") {
                configuration.incoming.beforeResolve {
                    throw GradleException("Runtime-only local projection gating must not resolve dependency identities.")
                }
            }
        }
        project.pluginManager.apply("org.jetbrains.kotlin.multiplatform")
        project.extensions.getByType(KotlinMultiplatformExtension::class.java).jvm("winuiJvm")
        project.pluginManager.apply(KotlinWindowsToolkitPlugin::class.java)

        val localGenerationProvider =
            project.extensions.extraProperties.properties["kotlinWinRTLocalGenerationRequired"] as org.gradle.api.provider.Provider<*>
        val generateTask = project.tasks.named(
            "generateWinRTProjections",
            GenerateWinRTProjectionsTask::class.java,
        ).get()

        assertEquals(false, localGenerationProvider.get())
        assertFalse(generateTask.emitProjectionSources.get())
    }

    @Test
    fun explicit_projection_selection_keeps_compiler_roots_out_of_task_edges() {
        val project = ProjectBuilder.builder().build()
        project.pluginManager.apply("org.jetbrains.kotlin.multiplatform")
        project.extensions.getByType(KotlinMultiplatformExtension::class.java).jvm("winuiJvm")
        project.pluginManager.apply(KotlinWindowsToolkitPlugin::class.java)
        val references = project.extensions.getByType(WindowsExtension::class.java).packageReferences
        references.compilerRequiredTypes.set(project.provider {
            error("Compiler roots must not be evaluated to select task edges")
        })
        val generation = project.tasks.named("generateWinRTProjections", GenerateWinRTProjectionsTask::class.java).get()
        assertFalse(generation.emitProjectionSources.get())
        references.type("Sample.IType")
        references.compilerRequiredTypes.set(listOf("Sample.IHelper"))
        assertEquals(listOf("Sample.IType", "Sample.IHelper"), generation.includeTypes.get())
    }

    @Test
    fun explicit_projection_task_edges_do_not_resolve_dependency_identities() {
        val project = ProjectBuilder.builder().build()
        var attemptedResolution = false
        project.configurations.configureEach { configuration ->
            if (configuration.name == "kotlinWinRTLibraryDependencyIdentity") {
                configuration.incoming.beforeResolve {
                    attemptedResolution = true
                    throw GradleException("Projection selection must be evaluated by the generation task.")
                }
            }
        }
        project.pluginManager.apply("org.jetbrains.kotlin.multiplatform")
        project.extensions.getByType(KotlinMultiplatformExtension::class.java).jvm("winuiJvm")
        project.pluginManager.apply(KotlinWindowsToolkitPlugin::class.java)
        project.extensions.getByType(WindowsExtension::class.java).packageReferences.type("Sample.IType")
        val generation = project.tasks.named("generateWinRTProjections", GenerateWinRTProjectionsTask::class.java).get()
        assertTrue(generation.emitProjectionSources.get())
        assertFalse("Task-edge selection attempted dependency resolution", attemptedResolution)
    }

    @Test
    fun multiplatform_authoring_scanner_follows_only_winui_main_compilation_sources() {
        val projectDir = Files.createTempDirectory("kotlin-winrt-winui-authoring-source-roots-")
        val project = ProjectBuilder.builder().withProjectDir(projectDir.toFile()).build()

        project.pluginManager.apply("org.jetbrains.kotlin.multiplatform")
        project.pluginManager.apply(KotlinWindowsToolkitPlugin::class.java)
        val kotlin = project.extensions.getByType(KotlinMultiplatformExtension::class.java)
        kotlin.jvm("winuiJvm")
        val commonMain = kotlin.sourceSets.getByName("commonMain")
        val skikoMain = kotlin.sourceSets.maybeCreate("skikoMain").apply { dependsOn(commonMain) }
        kotlin.sourceSets.getByName("winuiMain").dependsOn(skikoMain)
        listOf(
            "commonMain",
            "skikoMain",
            "winuiMain",
            "winuiJvmMain",
            "desktopMain",
            "androidDeviceTest",
            "commonTest",
            "winuiTest",
        ).forEach { sourceSetName ->
            val source = projectDir.resolve("src/$sourceSetName/kotlin/sample/$sourceSetName.kt")
            Files.createDirectories(source.parent)
            Files.writeString(source, "package sample\ninternal object ${sourceSetName.replaceFirstChar(Char::uppercase)}\n")
            kotlin.sourceSets.maybeCreate(sourceSetName)
        }

        val sourceRoots = project.tasks.named(
            "generateWinRTProjections",
            GenerateWinRTProjectionsTask::class.java,
        ).get().sourceRoots.files.mapTo(linkedSetOf()) { file -> file.toPath().toAbsolutePath().normalize() }

        listOf("commonMain", "skikoMain", "winuiMain", "winuiJvmMain").forEach { sourceSetName ->
            assertTrue(
                "Expected $sourceSetName in WinUI authoring scanner roots: $sourceRoots",
                projectDir.resolve("src/$sourceSetName/kotlin").toAbsolutePath().normalize() in sourceRoots,
            )
        }
        listOf("desktopMain", "androidDeviceTest", "commonTest", "winuiTest").forEach { sourceSetName ->
            assertFalse(
                "Did not expect $sourceSetName in WinUI authoring scanner roots: $sourceRoots",
                projectDir.resolve("src/$sourceSetName/kotlin").toAbsolutePath().normalize() in sourceRoots,
            )
        }
    }

    @Test
    fun authoring_scanner_only_qualifies_kotlin_paths_when_sources_have_owners() {
        val project = ProjectBuilder.builder().build()
        val scanner = GenerateWinRTAuthoringCandidatesTask::class.java
        fun sensitivity(type: Class<*>, getter: String) =
            type.getMethod(getter).getAnnotation(org.gradle.api.tasks.PathSensitive::class.java).value
        assertEquals(PathSensitivity.RELATIVE, sensitivity(scanner, "getUnownedKotlinFiles"))
        assertEquals(PathSensitivity.ABSOLUTE, sensitivity(scanner, "getOwnedKotlinFiles"))
        assertEquals(PathSensitivity.ABSOLUTE, sensitivity(GenerateWinUIXamlApplicationHeaderTask::class.java, "getInputKotlinFiles"))
        assertEquals(PathSensitivity.ABSOLUTE, sensitivity(CompileWinUIXamlTask::class.java, "getInputXamlFiles"))
        val producer = project.tasks.register("writer")
        val scan = project.tasks.register("scan", scanner).get()
        val source = project.file("src/shared/sample/Button.kt").apply {
            parentFile.mkdirs()
            writeText("package sample\nclass Button")
        }
        val shared = project.file("src/shared")
        val platform = project.file("src/platform")
        scan.sourceRoots.from(project.files(shared, platform).builtBy(producer))
        assertEquals(setOf(source), scan.unownedKotlinFiles.files)
        assertTrue(scan.ownedKotlinFiles.isEmpty)
        scan.sourceRootOwners.set(mapOf(shared.absolutePath to "winuiMain", platform.absolutePath to "winuiJvmMain"))
        assertEquals(setOf(source), scan.ownedKotlinFiles.files)
        assertTrue(scan.unownedKotlinFiles.isEmpty)
        assertTrue(producer.get() in scan.ownedKotlinFiles.buildDependencies.getDependencies(scan))
        val moved = platform.resolve("sample/Button.kt").apply { parentFile.mkdirs() }
        Files.move(source.toPath(), moved.toPath())
        assertEquals(setOf(moved), scan.ownedKotlinFiles.files)
    }

    @Test
    fun authoring_scanner_excludes_debug_and_release_application_entry_roots_after_source_override() {
        val projectDir = Files.createTempDirectory("kotlin-winrt-authoring-entry-roots-")
        val project = ProjectBuilder.builder().withProjectDir(projectDir.toFile()).build()

        project.pluginManager.apply("org.jetbrains.kotlin.multiplatform")
        val kotlin = project.extensions.getByType(KotlinMultiplatformExtension::class.java)
        val jvm = kotlin.jvm("winuiJvm")
        val native = kotlin.mingwX64()
        native.binaries.executable()
        project.pluginManager.apply(KotlinWindowsToolkitPlugin::class.java)
        project.extensions.getByType(WindowsExtension::class.java).application { it.mainClass.set("sample.MainKt") }

        val entry = "generateWinAppMingwEntryMingwX64MainDebugExecutable"
        val redirected = projectDir.resolve("build/custom-entry")
        project.afterEvaluate {
            project.tasks.named(entry, GenerateWinAppMingwEntryTask::class.java).get().outputDirectory.set(redirected.toFile())
        }
        (project as org.gradle.api.internal.project.ProjectInternal).evaluate()

        val userRoot = projectDir.resolve("src/winuiMain/kotlin")
        val debugEntryRoot = projectDir.resolve(
            "build/generated/kotlin-winrt-application-entry/mingwX64_main_debugExecutable/src/kotlin",
        )
        val releaseEntryRoot = projectDir.resolve(
            "build/generated/kotlin-winrt-application-entry/mingwX64_main_releaseExecutable/src/kotlin",
        )
        val roots = listOf(userRoot, debugEntryRoot, releaseEntryRoot, redirected)
        roots.forEach { root ->
            Files.createDirectories(root.resolve("sample"))
            Files.writeString(root.resolve("sample/Root.kt"), "package sample\nobject Root\n")
        }

        val generateTask = project.tasks.named(
            "generateWinRTProjections",
            GenerateWinRTProjectionsTask::class.java,
        )
        generateTask.get().sourceRoots.setFrom(roots)
        val scannerTask = project.tasks.named(
            "generateWinRTAuthoringCandidates",
            GenerateWinRTAuthoringCandidatesTask::class.java,
        ).get()
        val scannerRoots = scannerTask.sourceRoots.files
            .map { file -> file.toPath().toAbsolutePath().normalize() }

        assertTrue(userRoot.toAbsolutePath().normalize() in scannerRoots)
        assertFalse(debugEntryRoot.toAbsolutePath().normalize() in scannerRoots)
        assertFalse(releaseEntryRoot.toAbsolutePath().normalize() in scannerRoots)
        assertFalse(redirected.toAbsolutePath().normalize() in scannerRoots)
        val compilation = native.compilations.getByName("main")
        assertTrue(redirected.toFile() in compilation.defaultSourceSet.kotlin.srcDirs)
        assertFalse(redirected.toFile() in winUIXamlCompilationSourceRoots(project, compilation))
        assertTrue(entry in taskDependencyNames(compilation.compileTaskProvider.get()))
        listOf(generateTask.get(), scannerTask, jvm.compilations.getByName("main").compileTaskProvider.get()).forEach { task ->
            assertFalse(task.name, taskDependencyNames(task).any { it.startsWith("generateWinAppMingwEntry") })
        }
    }

    @Test
    fun prebuilt_projection_consumer_does_not_regenerate_dependency_nuget_surface_without_local_requests() {
        val root = ProjectBuilder.builder().withName("root").build()
        val projectionOwner = ProjectBuilder.builder().withName("projectionOwner").withParent(root).build()
        val consumer = ProjectBuilder.builder().withName("consumer").withParent(root).build()

        projectionOwner.pluginManager.apply("org.jetbrains.kotlin.multiplatform")
        projectionOwner.extensions.getByType(KotlinMultiplatformExtension::class.java).jvm("winuiJvm")
        projectionOwner.pluginManager.apply(KotlinWindowsToolkitPlugin::class.java)
        val dependencyIdentity = projectionOwner.layout.buildDirectory
            .file("generated/kotlin-winrt/identity/kotlin-winrt.json")
            .get()
            .asFile
        Files.createDirectories(dependencyIdentity.toPath().parent)
        Files.writeString(
            dependencyIdentity.toPath(),
            """
            {
              "projectionOwner": "test:fixture-1", "projectionOwnerVersion": "1.0",
              "schemaVersion": 1,
              "projectionRuntimeAbiVersion": 1,
              "projectionCompilerProtocolVersion": ${WINRT_PROJECTION_COMPILER_PROTOCOL_VERSION},
              "includeNamespaces": ["Microsoft"],
              "includeTypes": [],
              "projectionShapeVersion": 1,
              "projectedTypes": ["Microsoft.UI.Xaml.Controls.IWebView22"],
              "sourceAdditions": [],
              "excludeNamespaces": [],
              "excludeTypes": ["Microsoft.UI.Xaml.Controls.WebView2"],
              "nugetPackages": ["Microsoft.WindowsAppSDK@2.2.0"]
            }
            """.trimIndent(),
        )

        consumer.pluginManager.apply("org.jetbrains.kotlin.multiplatform")
        consumer.extensions.getByType(KotlinMultiplatformExtension::class.java).jvm("winuiJvm")
        consumer.pluginManager.apply(KotlinWindowsToolkitPlugin::class.java)
        consumer.dependencies.add(
            "winuiMainImplementation",
            consumer.dependencies.project(mapOf("path" to ":projectionOwner")),
        )
        consumer.dependencies.add(
            "kotlinWinRTLibraryDependencyIdentity",
            consumer.dependencies.project(mapOf("path" to ":projectionOwner")),
        )

        val localGenerationProvider =
            consumer.extensions.extraProperties.properties["kotlinWinRTLocalGenerationRequired"] as org.gradle.api.provider.Provider<*>
        val compileTask = consumer.tasks.named("compileKotlinWinuiJvm", KotlinJvmCompile::class.java).get()
        val compileDependencies = taskDependencyNames(compileTask)
        val generateTask = consumer.tasks.named(
            "generateWinRTProjections",
            GenerateWinRTProjectionsTask::class.java,
        ).get()

        assertEquals(false, localGenerationProvider.get())
        assertTrue(
            "prebuilt projection consumer compile must retain authoring preparation: $compileDependencies",
            "generateWinRTProjections" in compileDependencies,
        )
        assertFalse(generateTask.emitProjectionSources.get())
        // Consumers need the owner's descriptors for call-site lowering and Native type uses,
        // even though the projection declarations remain owned by that dependency.
        assertTrue(
            "prebuilt projection consumer compile must merge dependency compiler support: $compileDependencies",
            "mergeWinRTCompilerSupport" in compileDependencies,
        )
    }

    @Test
    fun kmp_sources_jar_depends_on_local_projection_generation_when_winrt_types_are_requested() {
        val project = ProjectBuilder.builder().build()

        project.pluginManager.apply("org.jetbrains.kotlin.multiplatform")
        project.extensions.getByType(KotlinMultiplatformExtension::class.java).jvm("winuiJvm")
        project.pluginManager.apply(KotlinWindowsToolkitPlugin::class.java)
        project.extensions.extraProperties["kotlinWinRTLocalGenerationRequired"] = project.provider { true }
        val sourcesJar = project.tasks.findByName("sourcesJar")
            ?: project.tasks.register("sourcesJar", Jar::class.java).get()

        val dependencies = taskDependencyNames(sourcesJar)

        assertTrue("sourcesJar dependencies: $dependencies", "generateWinRTProjections" in dependencies)
        assertTrue("sourcesJar dependencies: $dependencies", "mergeWinRTCompilerSupport" in dependencies)
    }

    @Test
    fun kmp_target_sources_jars_depend_on_local_projection_generation() {
        val project = ProjectBuilder.builder().build()

        project.pluginManager.apply("org.jetbrains.kotlin.multiplatform")
        project.extensions.getByType(KotlinMultiplatformExtension::class.java).apply {
            jvm("winuiJvm")
            mingwX64()
        }
        project.pluginManager.apply(KotlinWindowsToolkitPlugin::class.java)
        project.extensions.extraProperties["kotlinWinRTLocalGenerationRequired"] = project.provider { true }

        listOf("jvmSourcesJar", "mingwX64SourcesJar").forEach { taskName ->
            val sourcesJar = project.tasks.findByName(taskName)
                ?: project.tasks.register(taskName, Jar::class.java).get()
            val dependencies = taskDependencyNames(sourcesJar)

            assertTrue("$taskName dependencies: $dependencies", "generateWinRTProjections" in dependencies)
            assertTrue("$taskName dependencies: $dependencies", "mergeWinRTCompilerSupport" in dependencies)
        }
    }

    @Test
    fun kmp_sources_jar_keeps_authoring_preparation_without_local_projection_output() {
        val project = ProjectBuilder.builder().build()

        project.pluginManager.apply("org.jetbrains.kotlin.multiplatform")
        project.extensions.getByType(KotlinMultiplatformExtension::class.java).jvm("winuiJvm")
        project.pluginManager.apply(KotlinWindowsToolkitPlugin::class.java)
        val sourcesJar = project.tasks.findByName("sourcesJar")
            ?: project.tasks.register("sourcesJar", Jar::class.java).get()

        val dependencies = taskDependencyNames(sourcesJar)
        val generateTask = project.tasks.named(
            "generateWinRTProjections",
            GenerateWinRTProjectionsTask::class.java,
        ).get()

        assertTrue("sourcesJar dependencies: $dependencies", "generateWinRTProjections" in dependencies)
        assertTrue("sourcesJar dependencies: $dependencies", "mergeWinRTCompilerSupport" in dependencies)
        assertFalse(generateTask.emitProjectionSources.get())
    }

    @Test
    fun explicit_projection_selection_defers_dependency_subtraction_to_generation() {
        val root = ProjectBuilder.builder().withName("root").build()
        val dependencyOwner = ProjectBuilder.builder().withName("dependencyOwner").withParent(root).build()
        val consumer = ProjectBuilder.builder().withName("consumer").withParent(root).build()
        val dependencyIdentity = dependencyOwner.layout.buildDirectory.file("generated/kotlin-winrt/identity/kotlin-winrt.json")
            .get()
            .asFile
        Files.createDirectories(dependencyIdentity.toPath().parent)
        Files.writeString(
            dependencyIdentity.toPath(),
            """
            {
              "projectionOwner": "test:fixture-2", "projectionOwnerVersion": "1.0",
              "schemaVersion": 1,
              "projectionRuntimeAbiVersion": 1,
              "projectionCompilerProtocolVersion": ${WINRT_PROJECTION_COMPILER_PROTOCOL_VERSION},
              "includeNamespaces": [],
              "includeTypes": ["Windows.Foundation.IStringable"],
              "projectionShapeVersion": 1,
              "projectedTypes": ["Windows.Foundation.IStringable"],
              "sourceAdditions": ["winrt.interop.InitializeWithWindow", "winrt.interop.WindowNative"],
              "excludeNamespaces": [],
              "excludeTypes": []
            }
            """.trimIndent(),
        )

        dependencyOwner.pluginManager.apply("org.jetbrains.kotlin.multiplatform")
        dependencyOwner.extensions.getByType(KotlinMultiplatformExtension::class.java).jvm("winuiJvm")
        dependencyOwner.pluginManager.apply(KotlinWindowsToolkitPlugin::class.java)
        consumer.pluginManager.apply("org.jetbrains.kotlin.multiplatform")
        consumer.extensions.getByType(KotlinMultiplatformExtension::class.java).jvm("winuiJvm")
        consumer.pluginManager.apply(KotlinWindowsToolkitPlugin::class.java)
        consumer.extensions.getByType(WindowsExtension::class.java).packageReferences.type("Windows.Foundation.IStringable")
        consumer.dependencies.add(
            "winuiMainImplementation",
            consumer.dependencies.project(mapOf("path" to ":dependencyOwner")),
        )

        val compileTask = consumer.tasks.named("compileKotlinWinuiJvm", KotlinJvmCompile::class.java).get()
        val localGenerationProvider =
            consumer.extensions.extraProperties.properties["kotlinWinRTLocalGenerationRequired"] as org.gradle.api.provider.Provider<*>
        val compileDependencies = taskDependencyNames(compileTask)
        val compilerArguments = compileTask.compilerOptions.freeCompilerArgs.get()
        val identityTask = consumer.tasks.named("generateWinRTIdentity", GenerateWinRTIdentityTask::class.java).get()
        val identityDependencies = taskDependencyNames(identityTask)
        val generateTask = consumer.tasks.named(
            "generateWinRTProjections",
            GenerateWinRTProjectionsTask::class.java,
        ).get()

        assertEquals(true, localGenerationProvider.get())
        assertTrue(
            "dependency-owned explicit type request compile must retain authoring preparation: $compileDependencies",
            "generateWinRTProjections" in compileDependencies,
        )
        assertTrue(generateTask.emitProjectionSources.get())
        assertFalse(generateTask.windowsSdkDeclared.get())
        assertTrue(
            "dependency-owned explicit type request must prepare compiler support at execution: $compileDependencies",
            "mergeWinRTCompilerSupport" in compileDependencies,
        )
        assertTrue(
            "dependency-owned explicit type request identity must retain authoring metadata preparation: $identityDependencies",
            "generateWinRTProjections" in identityDependencies,
        )
        assertTrue(compilerArguments.any { argument -> argument.contains(":authoredCandidatesOutput=") })
        assertTrue(compilerArguments.any { argument -> argument.contains(":compilerSupportManifest=") })
    }

    @Test
    fun explicit_projection_selection_does_not_implicitly_declare_windows_sdk() {
        val root = ProjectBuilder.builder().withName("root").build()
        val dependencyOwner = ProjectBuilder.builder().withName("dependencyOwner").withParent(root).build()
        val consumer = ProjectBuilder.builder().withName("consumer").withParent(root).build()
        val dependencyIdentity = dependencyOwner.layout.buildDirectory.file("generated/kotlin-winrt/identity/kotlin-winrt.json")
            .get()
            .asFile
        Files.createDirectories(dependencyIdentity.toPath().parent)
        Files.writeString(
            dependencyIdentity.toPath(),
            """
            {
              "projectionOwner": "test:fixture-3", "projectionOwnerVersion": "1.0",
              "schemaVersion": 1,
              "projectionRuntimeAbiVersion": 1,
              "projectionCompilerProtocolVersion": ${WINRT_PROJECTION_COMPILER_PROTOCOL_VERSION},
              "includeNamespaces": [],
              "includeTypes": ["Windows.Foundation.IStringable"],
              "projectionShapeVersion": 1,
              "projectedTypes": ["Windows.Foundation.IStringable"],
              "sourceAdditions": [],
              "excludeNamespaces": [],
              "excludeTypes": []
            }
            """.trimIndent(),
        )

        dependencyOwner.pluginManager.apply("org.jetbrains.kotlin.multiplatform")
        dependencyOwner.extensions.getByType(KotlinMultiplatformExtension::class.java).jvm("winuiJvm")
        dependencyOwner.pluginManager.apply(KotlinWindowsToolkitPlugin::class.java)
        consumer.pluginManager.apply("org.jetbrains.kotlin.multiplatform")
        consumer.extensions.getByType(KotlinMultiplatformExtension::class.java).jvm("winuiJvm")
        consumer.pluginManager.apply(KotlinWindowsToolkitPlugin::class.java)
        consumer.extensions.getByType(WindowsExtension::class.java).packageReferences.type("Windows.Foundation.IStringable")
        consumer.dependencies.add(
            "winuiMainImplementation",
            consumer.dependencies.project(mapOf("path" to ":dependencyOwner")),
        )

        val localGenerationProvider =
            consumer.extensions.extraProperties.properties["kotlinWinRTLocalGenerationRequired"] as org.gradle.api.provider.Provider<*>
        val compileTask = consumer.tasks.named("compileKotlinWinuiJvm", KotlinJvmCompile::class.java).get()
        val compileDependencies = taskDependencyNames(compileTask)
        val generateTask = consumer.tasks.named(
            "generateWinRTProjections",
            GenerateWinRTProjectionsTask::class.java,
        ).get()

        assertEquals(true, localGenerationProvider.get())
        assertTrue(generateTask.emitProjectionSources.get())
        assertTrue(
            "Explicit selection retains generation support: $compileDependencies",
            "mergeWinRTCompilerSupport" in compileDependencies,
        )
    }

    @Test
    fun dependency_owned_microsoft_ui_windowing_type_still_generates_unowned_win32interop_addition() {
        val projectDir = Files.createTempDirectory("kotlin-winrt-microsoft-ui-windowing-addition-")
        writeMinimalGradleFixture(projectDir, "kotlin-winrt-microsoft-ui-windowing-addition")
        writeGradleFile(
            projectDir.resolve("settings.gradle.kts"),
            """
            pluginManagement {
                repositories {
                    gradlePluginPortal()
                    mavenCentral()
                }
            }
            dependencyResolutionManagement {
                repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
                repositories {
                    mavenCentral()
                }
            }
            rootProject.name = "kotlin-winrt-microsoft-ui-windowing-addition"
            include("producer", "consumer")
            """.trimIndent(),
        )
        writeGradleFile(
            projectDir.resolve("producer/kotlin-winrt.json"),
            """
            {
              "projectionOwner": "test:fixture-4", "projectionOwnerVersion": "1.0",
              "schemaVersion": 1,
              "projectionRuntimeAbiVersion": 1,
              "projectionCompilerProtocolVersion": ${WINRT_PROJECTION_COMPILER_PROTOCOL_VERSION},
              "includeNamespaces": [],
              "includeTypes": ["Microsoft.UI.Windowing.AppWindow"],
              "projectionShapeVersion": 1,
              "projectedTypes": ["Microsoft.UI.Windowing.AppWindow"],
              "sourceAdditions": [],
              "excludeNamespaces": [],
              "excludeTypes": []
            }
            """.trimIndent(),
        )
        writeGradleFile(
            projectDir.resolve("producer/build.gradle"),
            """
            plugins {
                id "base"
            }

            configurations.create("kotlinWinRTIdentityElements") {
                canBeConsumed = true
                canBeResolved = false
                attributes {
                    attribute(Usage.USAGE_ATTRIBUTE, objects.named(Usage, "kotlin-winrt-identity"))
                }
            }

            artifacts {
                add("kotlinWinRTIdentityElements", file("kotlin-winrt.json"))
            }
            """.trimIndent(),
        )
        writeGradleFile(
            projectDir.resolve("consumer/build.gradle"),
            """
            plugins {
                id "io.github.compose-fluent.windows-toolkit"
            }

            windows {
                packageReferences {
                    type "Microsoft.UI.Windowing.AppWindow"
                }
            }

            dependencies {
                add(
                    "kotlinWinRTLibraryDependencyIdentity",
                    project(path: ":producer", configuration: "kotlinWinRTIdentityElements"),
                )
            }

            tasks.named("generateWinRTProjections") {
                generatorWorkerJvmArgs.set(["-Xmx128m", "-XX:+UseSerialGC", "-Dfile.encoding=UTF-8"])
            }
            """.trimIndent(),
        )

        val result = GradleRunner.create()
            .withProjectDir(projectDir.toFile())
            .withPluginClasspath()
            .withArguments(":consumer:generateWinRTIdentity", "--stacktrace", "--max-workers=1")
            .forwardOutput()
            .build()

        assertEquals(TaskOutcome.SUCCESS, result.task(":consumer:generateWinRTProjections")?.outcome)
        assertEquals(TaskOutcome.SUCCESS, result.task(":consumer:generateWinRTIdentity")?.outcome)
        val generatedRoot = projectDir.resolve("consumer/build/generated/kotlin-winrt/src/jvmMain/kotlin")
        assertTrue(
            "Consumer must generate the unowned Microsoft.UI addition",
            Files.isRegularFile(generatedRoot.resolve("microsoft/ui/Win32Interop.kt")),
        )
        val manifestTypeNames = readGeneratedSourceAdditionTypeNames(
            listOf(generatedRoot.resolve("kotlin-winrt-support/source-additions.tsv").toFile()),
        )
        assertEquals(listOf("microsoft.ui.Win32Interop"), manifestTypeNames)
        assertFalse(Files.exists(generatedRoot.resolve("winrt/interop/WindowNative.kt")))
        assertFalse(Files.exists(generatedRoot.resolve("winrt/interop/InitializeWithWindow.kt")))
        val identity = readProjectionSurfaceIdentity(
            projectDir.resolve("consumer/build/generated/kotlin-winrt/identity/kotlin-winrt.json").toFile(),
        )
        assertEquals(listOf("microsoft.ui.Win32Interop"), identity.sourceAdditions)
    }

    @Test
    fun dependency_owned_projection_request_does_not_reuse_identity_for_explicit_sdk_shape() {
        val root = ProjectBuilder.builder().withName("root").build()
        val dependencyOwner = ProjectBuilder.builder().withName("dependencyOwner").withParent(root).build()
        val consumer = ProjectBuilder.builder().withName("consumer").withParent(root).build()
        val dependencyIdentity = dependencyOwner.layout.buildDirectory.file("generated/kotlin-winrt/identity/kotlin-winrt.json")
            .get()
            .asFile
        Files.createDirectories(dependencyIdentity.toPath().parent)
        Files.writeString(
            dependencyIdentity.toPath(),
            """
            {
              "projectionOwner": "test:fixture-5", "projectionOwnerVersion": "1.0",
              "schemaVersion": 1,
              "projectionRuntimeAbiVersion": 1,
              "projectionCompilerProtocolVersion": ${WINRT_PROJECTION_COMPILER_PROTOCOL_VERSION},
              "includeNamespaces": [],
              "includeTypes": ["Windows.Foundation.IStringable"],
              "projectionShapeVersion": 1,
              "projectedTypes": ["Windows.Foundation.IStringable"],
              "sourceAdditions": ["winrt.interop.InitializeWithWindow", "winrt.interop.WindowNative"],
              "excludeNamespaces": [],
              "excludeTypes": []
            }
            """.trimIndent(),
        )

        dependencyOwner.pluginManager.apply("org.jetbrains.kotlin.multiplatform")
        dependencyOwner.extensions.getByType(KotlinMultiplatformExtension::class.java).jvm("winuiJvm")
        dependencyOwner.pluginManager.apply(KotlinWindowsToolkitPlugin::class.java)
        consumer.pluginManager.apply("org.jetbrains.kotlin.multiplatform")
        consumer.extensions.getByType(KotlinMultiplatformExtension::class.java).jvm("winuiJvm")
        consumer.pluginManager.apply(KotlinWindowsToolkitPlugin::class.java)
        consumer.extensions.getByType(WindowsExtension::class.java).packageReferences.apply {
            type("Windows.Foundation.IStringable")
            windowsSdk("0.0.0.0", includeExtensions = true)
        }
        consumer.dependencies.add(
            "winuiMainImplementation",
            consumer.dependencies.project(mapOf("path" to ":dependencyOwner")),
        )

        val localGenerationProvider =
            consumer.extensions.extraProperties.properties["kotlinWinRTLocalGenerationRequired"] as org.gradle.api.provider.Provider<*>

        assertEquals(true, localGenerationProvider.get())
    }

    @Test
    fun multiplatform_common_main_external_dependencies_are_mirrored_before_identity_resolution() {
        val projectDir = Files.createTempDirectory("kotlin-winrt-kmp-external-identity-test-")

        writeGradleFile(
            projectDir.resolve("settings.gradle.kts"),
            """
            pluginManagement {
                repositories {
                    gradlePluginPortal()
                    mavenCentral()
                }
            }
            rootProject.name = "consumer"
            """.trimIndent(),
        )
        writeFixtureProperties(projectDir)
        writeGradleFile(
            projectDir.resolve("build.gradle.kts"),
            """
            plugins {
                kotlin("multiplatform") version "${KotlinWinRTCompilerVersions.default}"
                id("io.github.compose-fluent.windows-toolkit")
            }

            kotlin {
                jvm()
            }

            dependencies {
                commonMainImplementation("test.winrt:windows-sdk:1.0")
                commonMainImplementation("test.winrt:windows-ui-xaml:1.0")
            }

            tasks.register("printIdentityDependencies") {
                doLast {
                    val identityDependencies = configurations
                        .getByName("kotlinWinRTLibraryDependencyIdentity")
                        .dependencies
                        .map { dependency -> "${'$'}{dependency.group}:${'$'}{dependency.name}:${'$'}{dependency.version}" }
                        .sorted()
                    println("identity-dependencies=${'$'}{identityDependencies.joinToString(",")}")
                }
            }
            """.trimIndent(),
        )

        val result = GradleRunner.create()
            .withProjectDir(projectDir.toFile())
            .withPluginClasspath()
            .withArguments("printIdentityDependencies", "--stacktrace")
            .forwardOutput()
            .build()

        assertTrue(
            result.output,
            result.output.contains(
                "identity-dependencies=test.winrt:windows-sdk:1.0,test.winrt:windows-ui-xaml:1.0",
            ),
        )
    }

    @Test
    fun application_consumes_external_maven_winrt_identity_variant() {
        val root = Files.createTempDirectory("kotlin-winrt-external-identity-test-")
        val repository = root.resolve("repo")
        val producer = root.resolve("producer")
        val consumer = root.resolve("consumer")

        writeGradleFile(
            producer.resolve("settings.gradle.kts"),
            """
            pluginManagement {
                repositories {
                    gradlePluginPortal()
                    mavenCentral()
                }
            }
            dependencyResolutionManagement {
                repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
                repositories {
                    mavenCentral()
                }
            }
            rootProject.name = "producer"
            """.trimIndent(),
        )
        writeGradleFile(
            producer.resolve("gradle.properties"),
            """
            org.gradle.jvmargs=-Xmx384m -XX:CICompilerCount=1 -XX:TieredStopAtLevel=1 -Dfile.encoding=UTF-8
            org.gradle.daemon=false
            org.gradle.workers.max=1
            kotlin.compiler.execution.strategy=in-process
            """.trimIndent(),
        )
        Files.createDirectories(producer)
        Files.writeString(producer.resolve("UpstreamComponent.dll"), "upstream-runtime")
        writeGradleFile(
            producer.resolve("build.gradle"),
            """
            plugins {
                id "org.jetbrains.kotlin.jvm" version "${KotlinWinRTCompilerVersions.default}"
                id "maven-publish"
                id "io.github.compose-fluent.windows-toolkit"
            }

            group = "test.winrt"
            version = "1.0"

            kotlin {
                jvmToolchain(25)
            }

            tasks.named("compileKotlin") {
                enabled = false
            }
            tasks.matching { it.name == "validateCompileKotlinWinRTAuthoredCandidates" }.configureEach {
                enabled = false
            }

            windows {
                // The producer exports library identity; enabling application mode
                // intentionally skips that library packaging identity.
                application.runtimeAsset("UpstreamComponent.dll")
            }

            publishing {
                publications {
                    maven(MavenPublication) {
                        from components.java
                    }
                }
                repositories {
                    maven {
                        url = uri("${repository.toUri()}")
                    }
                }
            }
            """.trimIndent(),
        )

        val publishResult = GradleRunner.create()
            .withProjectDir(producer.toFile())
            .withPluginClasspath()
            .withArguments("publishMavenPublicationToMavenRepository", "--stacktrace")
            .forwardOutput()
            .build()

        assertEquals(TaskOutcome.SUCCESS, publishResult.task(":generateWinRTIdentity")?.outcome)
        assertTrue(
            Files.isRegularFile(
                repository.resolve("test/winrt/producer/1.0/producer-1.0.module"),
            ),
        )
        val moduleMetadata = Files.readString(repository.resolve("test/winrt/producer/1.0/producer-1.0.module"))
        assertTrue(moduleMetadata.contains(KOTLIN_WINRT_IDENTITY_USAGE))
        val producerIdentity = Files.readString(repository.resolve("test/winrt/producer/1.0/producer-1.0.json"))
        assertTrue(producerIdentity.contains("\"runtimeAssetRecords\""))
        assertTrue(producerIdentity.contains("\"fileName\":\"UpstreamComponent.dll\""))
        assertFalse(producerIdentity.contains("\"runtimeAssets\""))
        val targetModule = repository.resolve("test/winrt/producer-mingw/1.0")
        Files.createDirectories(targetModule)
        Files.writeString(
            targetModule.resolve("producer-mingw-1.0.pom"),
            """
            <project>
              <modelVersion>4.0.0</modelVersion>
              <groupId>test.winrt</groupId>
              <artifactId>producer-mingw</artifactId>
              <version>1.0</version>
              <packaging>klib</packaging>
            </project>
            """.trimIndent(),
        )
        Files.writeString(
            targetModule.resolve("producer-mingw-1.0.module"),
            """
            {
              "formatVersion": "1.1",
              "component": {
                "url": "../../producer/1.0/producer-1.0.module",
                "group": "test.winrt",
                "module": "producer",
                "version": "1.0",
                "attributes": { "org.gradle.status": "release" }
              },
              "variants": []
            }
            """.trimIndent(),
        )

        writeGradleFile(
            consumer.resolve("settings.gradle.kts"),
            """
            pluginManagement {
                repositories {
                    gradlePluginPortal()
                    mavenCentral()
                }
            }
            dependencyResolutionManagement {
                repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
                repositories {
                    maven {
                        url = uri("${repository.toUri()}")
                    }
                    mavenCentral()
                }
            }
            rootProject.name = "consumer"
            """.trimIndent(),
        )
        writeGradleFile(
            consumer.resolve("gradle.properties"),
            """
            org.gradle.jvmargs=-Xmx384m -XX:CICompilerCount=1 -XX:TieredStopAtLevel=1 -Dfile.encoding=UTF-8
            org.gradle.daemon=false
            org.gradle.workers.max=1
            kotlin.compiler.execution.strategy=in-process
            """.trimIndent(),
        )
        writeGradleFile(
            consumer.resolve("build.gradle"),
            """
            plugins {
                id "org.jetbrains.kotlin.jvm" version "${KotlinWinRTCompilerVersions.default}"
                id "io.github.compose-fluent.windows-toolkit"
            }

            kotlin {
                jvmToolchain(25)
            }

            dependencies {
                implementation "test.winrt:producer-mingw:1.0"
            }

            windows {
                application { }
            }
            """.trimIndent(),
        )

        val consumeResult = GradleRunner.create()
            .withProjectDir(consumer.toFile())
            .withPluginClasspath()
            .withArguments("generateWinAppIdentity", "--stacktrace")
            .forwardOutput()
            .build()

        assertEquals(TaskOutcome.SUCCESS, consumeResult.task(":generateWinAppIdentity")?.outcome)
        val applicationIdentity = Files.readString(
            consumer.resolve("build/generated/kotlin-winrt/identity/variant-JvmMain/kotlin-winrt-application.json"),
        )
        assertTrue(applicationIdentity.contains("producer-1.0.json"))
        assertTrue(applicationIdentity.contains("dependencyIdentityFiles"))
    }

    @Test
    fun plugin_adds_kmp_generated_sources_to_winui_main_when_non_winui_targets_exist() {
        val projectDir = Files.createTempDirectory("kotlin-winrt-kmp-generated-common-test-")
        val runtimeJar = runtimeJarPath().toString().replace("\\", "/")
        writeMinimalGradleFixture(projectDir, "kotlin-winrt-kmp-generated-common-test")
        Files.createDirectories(projectDir.resolve("src/winuiMain/kotlin/sample"))
        writeGradleFile(
            projectDir.resolve("build.gradle"),
            """
            plugins {
                id "org.jetbrains.kotlin.multiplatform" version "${KotlinWinRTCompilerVersions.default}"
                id "io.github.compose-fluent.windows-toolkit"
            }

            kotlin {
                jvm("winuiJvm")
                mingwX64 {
                    binaries {
                        executable()
                    }
                }
                linuxX64()
                sourceSets {
                    commonMain {
                        dependencies {
                            implementation files("$runtimeJar", "${runtimeContractsJarPath()}")
                        }
                    }
                }
            }

            windows {
                application {
                    mainClass.set "sample.MainKt"
                }
                packageReferences {
                    windowsSdk(null, false, true)
                    type "Windows.Foundation.IStringable"
                }
            }

            tasks.named("generateWinRTProjections") {
                sourceRoots.setFrom project.file("src/winuiMain/kotlin")
            }

            tasks.register("verifyGeneratedSourceSetOwnership") {
                dependsOn("generateWinRTProjections")
                doLast {
                    def normalizedSourcePaths = { sourceSetName ->
                        kotlin.sourceSets.named(sourceSetName).get().kotlin.srcDirs
                            .collect { it.toPath().toAbsolutePath().normalize().toString().replace("\\", "/") }
                            .toSet()
                    }

                    def buildRoot = layout.buildDirectory.get().asFile.toPath().toAbsolutePath().normalize()
                    def generatedProjection = buildRoot.resolve("generated/kotlin-winrt/src/winuiMain/kotlin")
                        .toString()
                        .replace("\\", "/")
                    def legacyGeneratedProjection = buildRoot.resolve("generated/kotlin-winrt/src/main/kotlin")
                    def generatedCompilerSupport = buildRoot.resolve("generated/kotlin-winrt/compiler-support/merged")
                        .toString()
                        .replace("\\", "/")
                    def generatedAuthoring = buildRoot.resolve("generated/kotlin-winrt-authoring/src/winuiMain/kotlin/sourceSets/winuiMain")
                        .toString()
                        .replace("\\", "/")
                    def legacyGeneratedAuthoring = buildRoot.resolve("generated/kotlin-winrt-authoring/src/main/kotlin")
                    def generatedHostExports = buildRoot.resolve("generated/kotlin-winrt-native-authoring-host")
                    def generatedApplicationEntry = buildRoot.resolve(
                        "generated/kotlin-winrt-application-entry/mingwX64_main_releaseExecutable/src/kotlin",
                    )
                        .toString()
                        .replace("\\", "/")
                    def legacyGeneratedApplicationEntry = buildRoot.resolve("generated/kotlin-winrt-application-entry/src/commonMain/kotlin")
                    def commonSources = normalizedSourcePaths("commonMain")
                    def winuiSources = normalizedSourcePaths("winuiMain")
                    def winuiJvmMain = kotlin.sourceSets.named("winuiJvmMain").get()
                    def mingwX64Main = kotlin.sourceSets.named("mingwX64Main").get()
                    def linuxX64Main = kotlin.sourceSets.named("linuxX64Main").get()
                    def mingwSources = normalizedSourcePaths("mingwX64Main")
                    println("COMMON_MAIN_SOURCES=" + commonSources)
                    println("WINUI_MAIN_SOURCES=" + winuiSources)
                    println("MINGW_X64_MAIN_SOURCES=" + mingwSources)
                    if (commonSources.contains(generatedProjection)) {
                        throw new GradleException("Generated projection source must not be owned by commonMain: " + commonSources)
                    }
                    if (legacyGeneratedProjection.toFile().exists()) {
                        throw new GradleException("KMP generated projection source must not remain under src/main/kotlin: " +
                            legacyGeneratedProjection.toString().replace("\\", "/"))
                    }
                    if (commonSources.contains(generatedCompilerSupport)) {
                        throw new GradleException("Generated compiler support source must not be owned by commonMain: " + commonSources)
                    }
                    if (commonSources.contains(generatedAuthoring)) {
                        throw new GradleException("Generated authoring support source must not be owned by commonMain: " + commonSources)
                    }
                    if (legacyGeneratedAuthoring.toFile().exists()) {
                        throw new GradleException("KMP generated authoring support source must not remain under src/main/kotlin: " +
                            legacyGeneratedAuthoring.toString().replace("\\", "/"))
                    }
                    if (commonSources.contains(generatedApplicationEntry)) {
                        throw new GradleException("Generated application entry source must not be owned by commonMain: " + commonSources)
                    }
                    if (legacyGeneratedApplicationEntry.toFile().exists()) {
                        throw new GradleException("KMP generated application entry source must not remain under src/commonMain/kotlin: " +
                            legacyGeneratedApplicationEntry.toString().replace("\\", "/"))
                    }
                    if (!winuiSources.contains(generatedProjection)) {
                        throw new GradleException("Generated projection source must be scoped to winuiMain: " + winuiSources)
                    }
                    if (!winuiSources.contains(generatedCompilerSupport)) {
                        throw new GradleException("Generated compiler support source must be scoped to winuiMain: " + winuiSources)
                    }
                    if (!winuiSources.contains(generatedAuthoring)) {
                        throw new GradleException("Generated authoring support source must be scoped to winuiMain: " + winuiSources)
                    }
                    if (!winuiJvmMain.dependsOn.contains(kotlin.sourceSets.named("winuiMain").get())) {
                        throw new GradleException("winuiJvmMain must depend on winuiMain through the plugin WinUI source-set edge.")
                    }
                    if (!mingwX64Main.dependsOn.contains(kotlin.sourceSets.named("winuiMain").get())) {
                        throw new GradleException("mingwX64Main must depend on winuiMain through the plugin WinUI source-set edge.")
                    }
                    if (linuxX64Main.dependsOn.contains(kotlin.sourceSets.named("winuiMain").get())) {
                        throw new GradleException("linuxX64Main must not depend on winuiMain.")
                    }
                    if (generatedHostExports.toFile().exists()) {
                        throw new GradleException("Native authoring host exports must not be generated as target-local Kotlin source: " +
                            generatedHostExports.toString().replace("\\", "/"))
                    }
                    if (mingwSources.contains(generatedHostExports.resolve("src/main/kotlin").toString().replace("\\", "/"))) {
                        throw new GradleException("Generated native authoring host source must not be scoped to mingwX64Main: " + mingwSources)
                    }
                    if (!mingwSources.contains(generatedApplicationEntry)) {
                        throw new GradleException("Generated application entry source must be scoped to mingwX64Main: " + mingwSources)
                    }
                }
            }
            """.trimIndent(),
        )

        val result = GradleRunner.create()
            .withProjectDir(projectDir.toFile())
            .withPluginClasspath()
            .withArguments("verifyGeneratedSourceSetOwnership", "--stacktrace")
            .forwardOutput()
            .build()

        assertEquals(TaskOutcome.SUCCESS, result.task(":generateWinRTProjections")?.outcome)
        assertEquals(TaskOutcome.SUCCESS, result.task(":verifyGeneratedSourceSetOwnership")?.outcome)
    }

    @Test
    fun plugin_exposes_winui_main_kotlin_dsl_source_set_accessor() {
        val projectDir = Files.createTempDirectory("kotlin-winrt-kmp-winui-source-set-accessor-test-")
        writeMinimalGradleFixture(projectDir, "kotlin-winrt-kmp-winui-source-set-accessor-test")
        writeGradleFile(
            projectDir.resolve("build.gradle.kts"),
            """
            plugins {
                kotlin("multiplatform") version "${KotlinWinRTCompilerVersions.default}"
                id("io.github.compose-fluent.windows-toolkit")
            }

            kotlin {
                jvm("winuiJvm")
                mingwX64()
                linuxX64()
                sourceSets {
                    winuiMain {
                        kotlin.srcDir("src/winuiMain/kotlin")
                    }
                }
            }

            tasks.register("verifyWinuiMainKotlinDslAccessor") {
                doLast {
                    val sourceSet = kotlin.sourceSets.named("winuiMain").get()
                    check(sourceSet.kotlin.srcDirs.any { it.path.replace("\\", "/").endsWith("src/winuiMain/kotlin") }) {
                        "Expected the Kotlin DSL winuiMain accessor to configure src/winuiMain/kotlin: ${'$'}{sourceSet.kotlin.srcDirs}"
                    }
                    check(kotlin.sourceSets.named("winuiJvmMain").get().dependsOn.contains(sourceSet)) {
                        "winuiJvmMain must depend on winuiMain through the plugin WinUI source-set edge."
                    }
                    check(kotlin.sourceSets.named("mingwX64Main").get().dependsOn.contains(sourceSet)) {
                        "mingwX64Main must depend on winuiMain through the plugin WinUI source-set edge."
                    }
                    check(!kotlin.sourceSets.named("linuxX64Main").get().dependsOn.contains(sourceSet)) {
                        "linuxX64Main must not depend on winuiMain."
                    }
                }
            }
            """.trimIndent(),
        )

        val result = GradleRunner.create()
            .withProjectDir(projectDir.toFile())
            .withPluginClasspath()
            .withArguments("verifyWinuiMainKotlinDslAccessor", "--stacktrace")
            .forwardOutput()
            .build()

        assertEquals(TaskOutcome.SUCCESS, result.task(":verifyWinuiMainKotlinDslAccessor")?.outcome)
    }

    @Test
    fun plugin_exposes_winui_test_kotlin_dsl_source_set_accessor() {
        val projectDir = Files.createTempDirectory("kotlin-winrt-kmp-winui-test-source-set-accessor-test-")
        writeMinimalGradleFixture(projectDir, "kotlin-winrt-kmp-winui-test-source-set-accessor-test")
        writeGradleFile(
            projectDir.resolve("build.gradle.kts"),
            """
            plugins {
                kotlin("multiplatform") version "${KotlinWinRTCompilerVersions.default}"
                id("io.github.compose-fluent.windows-toolkit")
            }

            kotlin {
                jvm("winuiJvm")
                mingwX64()
                linuxX64()
                sourceSets {
                    winuiTest {
                        kotlin.srcDir("src/winuiTest/kotlin")
                    }
                }
            }

            tasks.register("verifyWinuiTestKotlinDslAccessor") {
                doLast {
                    val sourceSet = kotlin.sourceSets.named("winuiTest").get()
                    check(sourceSet.kotlin.srcDirs.any { it.path.replace("\\", "/").endsWith("src/winuiTest/kotlin") }) {
                        "Expected the Kotlin DSL winuiTest accessor to configure src/winuiTest/kotlin: ${'$'}{sourceSet.kotlin.srcDirs}"
                    }
                    check(kotlin.sourceSets.named("winuiJvmTest").get().dependsOn.contains(sourceSet)) {
                        "winuiJvmTest must depend on winuiTest through the plugin WinUI source-set edge."
                    }
                    check(kotlin.sourceSets.named("mingwX64Test").get().dependsOn.contains(sourceSet)) {
                        "mingwX64Test must depend on winuiTest through the plugin WinUI source-set edge."
                    }
                    check(!kotlin.sourceSets.named("linuxX64Test").get().dependsOn.contains(sourceSet)) {
                        "linuxX64Test must not depend on winuiTest."
                    }
                }
            }
            """.trimIndent(),
        )

        val result = GradleRunner.create()
            .withProjectDir(projectDir.toFile())
            .withPluginClasspath()
            .withArguments("verifyWinuiTestKotlinDslAccessor", "--stacktrace")
            .forwardOutput()
            .build()

        assertEquals(TaskOutcome.SUCCESS, result.task(":verifyWinuiTestKotlinDslAccessor")?.outcome)
    }

    @Test
    fun plugin_preserves_user_hierarchy_when_exposing_winui_main_accessor() {
        val projectDir = Files.createTempDirectory("kotlin-winrt-kmp-user-hierarchy-test-")
        writeMinimalGradleFixture(projectDir, "kotlin-winrt-kmp-user-hierarchy-test")
        writeGradleFile(
            projectDir.resolve("build.gradle.kts"),
            """
            @file:OptIn(org.jetbrains.kotlin.gradle.ExperimentalKotlinGradlePluginApi::class)

            plugins {
                kotlin("multiplatform") version "${KotlinWinRTCompilerVersions.default}"
                id("io.github.compose-fluent.windows-toolkit")
            }

            kotlin {
                jvm("winuiJvm")
                mingwX64()
                linuxX64()
                applyHierarchyTemplate {
                    common {
                        group("posix") {
                            withLinux()
                        }
                    }
                }
                sourceSets {
                    winuiMain {
                        kotlin.srcDir("src/winuiMain/kotlin")
                    }
                }
            }

            tasks.register("verifyUserHierarchy") {
                doLast {
                    val winuiMain = kotlin.sourceSets.named("winuiMain").get()
                    val posixMain = kotlin.sourceSets.named("posixMain").get()
                    val winuiTest = kotlin.sourceSets.named("winuiTest").get()
                    val posixTest = kotlin.sourceSets.named("posixTest").get()
                    val winuiJvmMain = kotlin.sourceSets.named("winuiJvmMain").get()
                    val mingwX64Main = kotlin.sourceSets.named("mingwX64Main").get()
                    val linuxX64Main = kotlin.sourceSets.named("linuxX64Main").get()
                    val winuiJvmTest = kotlin.sourceSets.named("winuiJvmTest").get()
                    val mingwX64Test = kotlin.sourceSets.named("mingwX64Test").get()
                    val linuxX64Test = kotlin.sourceSets.named("linuxX64Test").get()
                    check(winuiJvmMain.dependsOn.contains(winuiMain)) {
                        "winuiJvmMain must keep the plugin WinUI source-set edge."
                    }
                    check(mingwX64Main.dependsOn.contains(winuiMain)) {
                        "mingwX64Main must keep the plugin WinUI source-set edge."
                    }
                    check(linuxX64Main.dependsOn.contains(posixMain)) {
                        "linuxX64Main must keep the user-defined hierarchy source-set edge."
                    }
                    check(!linuxX64Main.dependsOn.contains(winuiMain)) {
                        "linuxX64Main must not inherit the plugin WinUI source set."
                    }
                    check(winuiJvmTest.dependsOn.contains(winuiTest)) {
                        "winuiJvmTest must keep the plugin WinUI test source-set edge."
                    }
                    check(mingwX64Test.dependsOn.contains(winuiTest)) {
                        "mingwX64Test must keep the plugin WinUI test source-set edge."
                    }
                    check(linuxX64Test.dependsOn.contains(posixTest)) {
                        "linuxX64Test must keep the user-defined test hierarchy source-set edge."
                    }
                    check(!linuxX64Test.dependsOn.contains(winuiTest)) {
                        "linuxX64Test must not inherit the plugin WinUI test source set."
                    }
                }
            }
            """.trimIndent(),
        )

        val result = GradleRunner.create()
            .withProjectDir(projectDir.toFile())
            .withPluginClasspath()
            .withArguments("verifyUserHierarchy", "--stacktrace")
            .forwardOutput()
            .build()

        assertEquals(TaskOutcome.SUCCESS, result.task(":verifyUserHierarchy")?.outcome)
    }

    @Test
    fun winui_hierarchy_template_extension_groups_jvm_and_mingw_targets() {
        val projectDir = Files.createTempDirectory("kotlin-winrt-kmp-winui-hierarchy-extension-test-")
        writeMinimalGradleFixture(projectDir, "kotlin-winrt-kmp-winui-hierarchy-extension-test")
        writeGradleFile(
            projectDir.resolve("build.gradle.kts"),
            """
            @file:OptIn(org.jetbrains.kotlin.gradle.ExperimentalKotlinGradlePluginApi::class)

            import io.github.composefluent.windows.toolkit.gradle.winui

            plugins {
                kotlin("multiplatform") version "${KotlinWinRTCompilerVersions.default}"
                id("io.github.compose-fluent.windows-toolkit")
            }

            kotlin {
                jvm("winuiJvm")
                mingwX64()
                linuxX64()
                applyHierarchyTemplate {
                    common {
                        winui()
                    }
                }
            }

            tasks.register("verifyWinuiHierarchyExtension") {
                doLast {
                    val winuiMain = kotlin.sourceSets.named("winuiMain").get()
                    val winuiTest = kotlin.sourceSets.named("winuiTest").get()
                    check(kotlin.sourceSets.named("winuiJvmMain").get().dependsOn.contains(winuiMain)) {
                        "winuiJvmMain must inherit the winuiMain hierarchy group."
                    }
                    check(kotlin.sourceSets.named("mingwX64Main").get().dependsOn.contains(winuiMain)) {
                        "mingwX64Main must inherit the winuiMain hierarchy group."
                    }
                    check(!kotlin.sourceSets.named("linuxX64Main").get().dependsOn.contains(winuiMain)) {
                        "linuxX64Main must not inherit the winuiMain hierarchy group."
                    }
                    check(kotlin.sourceSets.named("winuiJvmTest").get().dependsOn.contains(winuiTest)) {
                        "winuiJvmTest must inherit the winuiTest hierarchy group."
                    }
                    check(kotlin.sourceSets.named("mingwX64Test").get().dependsOn.contains(winuiTest)) {
                        "mingwX64Test must inherit the winuiTest hierarchy group."
                    }
                    check(!kotlin.sourceSets.named("linuxX64Test").get().dependsOn.contains(winuiTest)) {
                        "linuxX64Test must not inherit the winuiTest hierarchy group."
                    }
                }
            }
            """.trimIndent(),
        )

        val result = GradleRunner.create()
            .withProjectDir(projectDir.toFile())
            .withPluginClasspath()
            .withArguments("verifyWinuiHierarchyExtension", "--stacktrace")
            .forwardOutput()
            .build()

        assertEquals(TaskOutcome.SUCCESS, result.task(":verifyWinuiHierarchyExtension")?.outcome)
    }

    @Test
    fun mingw_application_entry_can_call_main_from_custom_intermediate_source_set() {
        val projectDir = Files.createTempDirectory("kotlin-winrt-kmp-application-entry-source-set-test-")
        writeGradleFile(
            projectDir.resolve("settings.gradle.kts"),
            """
            pluginManagement {
                repositories {
                    gradlePluginPortal()
                    mavenCentral()
                }
            }
            dependencyResolutionManagement {
                repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
                repositories {
                    mavenCentral()
                }
            }
            rootProject.name = "kotlin-winrt-kmp-application-entry-source-set-test"
            include(":runtimeStub")
            """.trimIndent(),
        )
        writeFixtureProperties(projectDir)
        writeGradleFile(
            projectDir.resolve("build.gradle"),
            """
            plugins {
                id "org.jetbrains.kotlin.multiplatform" version "${KotlinWinRTCompilerVersions.default}"
                id "io.github.compose-fluent.windows-toolkit"
            }

            kotlin {
                jvm("winuiJvm")
                mingwX64 {
                    binaries {
                        executable()
                    }
                }
                sourceSets {
                    winuiMain {
                        dependsOn commonMain
                        dependencies { implementation project(":runtimeStub") }
                    }
                    mingwX64Main {
                        dependsOn winuiMain
                    }
                }
            }

            windows {
                application {
                    mainClass.set "sample.MainKt"
                    windowsAppSdkDeployment.set io.github.composefluent.windows.toolkit.gradle.WindowsAppSdkDeployment.None
                }
            }
            """.trimIndent(),
        )
        writeGradleFile(
            projectDir.resolve("src/winuiMain/kotlin/sample/Main.kt"),
            """
            package sample

            fun main() = Unit
            """.trimIndent(),
        )
        // The compiler validates the resolved runtime library, as CsWinRT does its
        // runtime assembly. A same-compilation source stub is not a resolved dependency.
        writeGradleFile(projectDir.resolve("runtimeStub/build.gradle"), """
            plugins { id "org.jetbrains.kotlin.multiplatform" }
            kotlin { jvm(); mingwX64() }
        """.trimIndent())
        // JVM receives the plugin-under-test implementation JAR. Only Native
        // needs an implementation ABI marker in the fixture KLIB.
        writeGradleFile(projectDir.resolve("runtimeStub/src/mingwX64Main/kotlin/Abi.kt"), """
            package io.github.composefluent.winrt.runtime
            const val WINRT_RUNTIME_IMPLEMENTATION_ABI_VERSION = ${io.github.composefluent.winrt.runtime.WINRT_PROJECTION_RUNTIME_ABI_VERSION}
        """.trimIndent())
        writeGradleFile(
            projectDir.resolve("runtimeStub/src/mingwX64Main/kotlin/io/github/composefluent/winrt/runtime/WindowsAppSdkBootstrap.kt"),
            """
            package io.github.composefluent.winrt.runtime

            const val WINRT_PROJECTION_RUNTIME_ABI_VERSION = ${io.github.composefluent.winrt.runtime.WINRT_PROJECTION_RUNTIME_ABI_VERSION}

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
                fun initialize(configuration: WinAppHostConfiguration): AutoCloseable =
                    AutoCloseable {
                    }
            }
            """.trimIndent(),
        )
        val staleProjection = projectDir.resolve("build/generated/kotlin-winrt/src/main/kotlin/sample/StaleProjection.kt")
        Files.createDirectories(staleProjection.parent)
        Files.writeString(staleProjection, "package sample\ninternal class StaleProjection\n")
        val staleAuthoring = projectDir.resolve("build/generated/kotlin-winrt-authoring/src/main/kotlin/sample/StaleAuthoring.kt")
        Files.createDirectories(staleAuthoring.parent)
        Files.writeString(staleAuthoring, "package sample\ninternal class StaleAuthoring\n")

        val result = GradleRunner.create()
            .withProjectDir(projectDir.toFile())
            .withPluginClasspath()
            .withArguments("compileKotlinWinuiJvm", "compileKotlinMingwX64", "--stacktrace")
            .forwardOutput()
            .build()

        assertEquals(
            TaskOutcome.SUCCESS,
            result.task(":generateWinAppMingwEntryMingwX64MainReleaseExecutable")?.outcome,
        )
        assertEquals(TaskOutcome.SUCCESS, result.task(":compileKotlinWinuiJvm")?.outcome)
        assertEquals(TaskOutcome.SUCCESS, result.task(":compileKotlinMingwX64")?.outcome)
        val generatedEntry = projectDir.resolve(
            "build/generated/kotlin-winrt-application-entry/mingwX64_main_releaseExecutable/src/kotlin/" +
                "io/github/composefluent/winrt/application/" +
                "WinRTMingwApplicationEntry_mainMingwX64MainReleaseExecutable.kt",
        )
        assertTrue(Files.isRegularFile(generatedEntry))
        assertFalse(
            Files.exists(
                projectDir.resolve("build/generated/kotlin-winrt-application-entry/src/mingwX64Main/kotlin"),
            ),
        )
    }

    @Test
    fun mingw_application_entry_isolated_between_two_named_executables() {
        val projectDir = Files.createTempDirectory("kotlin-winrt-kmp-two-mingw-targets-entry-test-")
        writeMinimalGradleFixture(projectDir, "kotlin-winrt-kmp-two-mingw-targets-entry-test")
        writeGradleFile(
            projectDir.resolve("build.gradle"),
            """
            plugins {
                id "org.jetbrains.kotlin.multiplatform" version "${KotlinWinRTCompilerVersions.default}"
                id "io.github.compose-fluent.windows-toolkit"
            }

            kotlin {
                mingwX64("customMingw") {
                    binaries {
                        executable("firstExecutable")
                        executable("secondExecutable")
                    }
                }
            }

            def mingwTarget = kotlin.targets.getByName("customMingw")

            windows {
                application {
                    mainClass.set "sample.MainKt"
                }
            }

            mingwTarget.binaries.withType(org.jetbrains.kotlin.gradle.plugin.mpp.Executable).all { executable ->
                def suffix = "CustomMingwMain" + executable.name.capitalize()
                tasks.register("verifyEntryOwnership" + suffix) {
                dependsOn("generateWinAppMingwEntry" + suffix)
                    doLast {
                        def normalized = { file -> file.toPath().toAbsolutePath().normalize().toString().replace("\\\\", "/") }
                        def sourceDirs = executable.compilation.defaultSourceSet.kotlin.srcDirs.collect(normalized)
                        def buildRoot = layout.buildDirectory.get().asFile.toPath().toAbsolutePath().normalize()
                        def entry = buildRoot.resolve(
                            "generated/kotlin-winrt-application-entry/customMingw_main_${'$'}{executable.name}/src/kotlin",
                        ).toString().replace("\\\\", "/")
                        assert sourceDirs.contains(entry) : sourceDirs
                    }
                }
            }
            """.trimIndent(),
        )

        val firstResult = GradleRunner.create()
            .withProjectDir(projectDir.toFile())
            .withPluginClasspath()
            .withArguments("verifyEntryOwnershipCustomMingwMainFirstExecutableReleaseExecutable", "--stacktrace")
            .forwardOutput()
            .build()

        assertEquals(
            TaskOutcome.SUCCESS,
            firstResult.task(":verifyEntryOwnershipCustomMingwMainFirstExecutableReleaseExecutable")?.outcome,
        )
        assertEquals(
            listOf(":generateWinAppMingwEntryCustomMingwMainFirstExecutableReleaseExecutable"),
            firstResult.tasks.filter { it.path.startsWith(":generateWinAppMingwEntry") }.map { it.path },
        )
        val firstEntry = projectDir.resolve(
            "build/generated/kotlin-winrt-application-entry/customMingw_main_firstExecutableReleaseExecutable/src/kotlin/" +
                "io/github/composefluent/winrt/application/" +
                "WinRTMingwApplicationEntry_mainCustomMingwMainFirstExecutableReleaseExecutable.kt",
        )
        assertTrue(Files.isRegularFile(firstEntry))

        val secondResult = GradleRunner.create()
            .withProjectDir(projectDir.toFile())
            .withPluginClasspath()
            .withArguments("verifyEntryOwnershipCustomMingwMainSecondExecutableReleaseExecutable", "--stacktrace")
            .forwardOutput()
            .build()

        assertEquals(
            TaskOutcome.SUCCESS,
            secondResult.task(":verifyEntryOwnershipCustomMingwMainSecondExecutableReleaseExecutable")?.outcome,
        )
        assertEquals(
            listOf(":generateWinAppMingwEntryCustomMingwMainSecondExecutableReleaseExecutable"),
            secondResult.tasks.filter { it.path.startsWith(":generateWinAppMingwEntry") }.map { it.path },
        )
        assertTrue(
            Files.isRegularFile(
                projectDir.resolve(
                    "build/generated/kotlin-winrt-application-entry/customMingw_main_secondExecutableReleaseExecutable/src/kotlin/" +
                        "io/github/composefluent/winrt/application/" +
                        "WinRTMingwApplicationEntry_mainCustomMingwMainSecondExecutableReleaseExecutable.kt",
                ),
            ),
        )
        assertTrue("Building another variant must not clean the first entry output", Files.isRegularFile(firstEntry))
    }
}
