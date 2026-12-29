@file:OptIn(io.github.composefluent.winrt.runtime.InternalWinRTApi::class)

package io.github.composefluent.windows.toolkit.gradle

import io.github.composefluent.winrt.compiler.callsites.WINRT_PROJECTION_COMPILER_PROTOCOL_VERSION

import io.github.composefluent.winrt.compiler.authoring.KotlinWinRTAuthoredTypeCandidate
import io.github.composefluent.winrt.compiler.authoring.KotlinWinRTAuthoringCandidateFile
import io.github.composefluent.winrt.compiler.authoring.KotlinWinRTAuthoringTypeDetailsRenderer
import io.github.composefluent.winrt.metadata.WinRTMetadataLoader
import io.github.composefluent.winrt.metadata.WinRTMetadataModel
import io.github.composefluent.winrt.metadata.WinRTMetadataSource
import io.github.composefluent.winrt.metadata.WinRTNamespace
import io.github.composefluent.winrt.metadata.WinRTComInteropAdapters
import io.github.composefluent.winrt.metadata.WinRTMethodDefinition
import io.github.composefluent.winrt.metadata.WinRTPortableExecutableMetadataWriter
import io.github.composefluent.winrt.metadata.WinRTPortableExecutableInterfaceDescriptor
import io.github.composefluent.winrt.metadata.WinRTMetadataProjectionContext
import io.github.composefluent.winrt.metadata.WinRTTypeDefinition
import io.github.composefluent.winrt.metadata.WinRTTypeKind
import io.github.composefluent.winrt.projections.generator.KotlinProjectionGenerator
import org.gradle.api.GradleException
import org.gradle.api.artifacts.Dependency
import org.gradle.api.plugins.BasePluginExtension
import org.gradle.testfixtures.ProjectBuilder
import org.gradle.testkit.runner.GradleRunner
import org.gradle.testkit.runner.TaskOutcome
import org.jetbrains.kotlin.gradle.dsl.KotlinMultiplatformExtension
import org.jetbrains.kotlin.gradle.tasks.KotlinJvmCompile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import java.nio.file.Path
import java.util.Base64
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively

class WindowsToolkitAuthoringTest {
    @Test
    fun plugin_injects_compiler_plugin_options_into_multiplatform_jvm_compilation() {
        val projectDir = Files.createTempDirectory("kotlin-winrt-kmp-plugin-test-")
        val runtimeJar = runtimeJarPath().toString().replace("\\", "/")
        writeMinimalGradleFixture(projectDir, "kotlin-winrt-kmp-plugin-test")
        writeGradleFile(
            projectDir.resolve("build.gradle"),
            """
            plugins {
                id "org.jetbrains.kotlin.multiplatform" version "${KotlinWinRTCompilerVersions.default}"
                id "io.github.compose-fluent.windows-toolkit"
            }

            kotlin {
                jvm("winuiJvm")
                sourceSets {
                    commonMain {
                        dependencies {
                            implementation files("$runtimeJar", "${runtimeContractsJarPath()}")
                        }
                    }
                }
            }

            tasks.named("winuiJvmJar") {
                archiveFileName = "ui-winuijvm-9999.0.0-SNAPSHOT.jar"
            }

            windows {
                packageReferences {
                    windowsSdk(null, false, true)
                    type "Windows.Foundation.IStringable"
                }
            }

            tasks.register("printWinuiJvmCompilerArgs") {
                dependsOn("generateWinRTProjections")
                doLast {
                    def compileTask = tasks.named("compileKotlinWinuiJvm").get()
                    def compilerOptions = compileTask.class.methods
                        .find { it.name == "getCompilerOptions" && it.parameterCount == 0 }
                        .invoke(compileTask)
                    def freeCompilerArgs = compilerOptions.class.methods
                        .find { it.name == "getFreeCompilerArgs" && it.parameterCount == 0 }
                        .invoke(compilerOptions)
                    def args = freeCompilerArgs.class.methods
                        .find { it.name == "get" && it.parameterCount == 0 }
                        .invoke(freeCompilerArgs)
                    println("WINUI_JVM_ARGS=" + args)
                    println("COMMON_MAIN_SOURCES=" + kotlin.sourceSets.named("commonMain").get().kotlin.srcDirs)
                }
            }

            def writeAuthoredCandidateProbe = tasks.register("writeAuthoredCandidateProbe") {
                def outputFile = layout.projectDirectory.file(
                    "src/commonMain/kotlin/sample/InternalStringableThing.kt",
                )
                outputs.file(outputFile)
                doLast {
                    def target = outputFile.asFile
                    target.parentFile.mkdirs()
                    target.text = ${"'''"}
                    package sample

                    import io.github.composefluent.winrt.runtime.WinRTAuthoredRuntimeClass

                    @WinRTAuthoredRuntimeClass(interfaceNames = ["windows.foundation.IStringable"])
                    internal class InternalStringableThing

                    @WinRTAuthoredRuntimeClass(interfaceNames = ["windows.foundation.IStringable"])
                    class PublicStringableThing
                    ${"'''"}.stripIndent().trim()
                }
            }

            tasks.named("generateWinRTAuthoringCandidates") {
                dependsOn writeAuthoredCandidateProbe
            }

            tasks.register("verifyWinuiJvmCompilerSupportOutput") {
                dependsOn("compileKotlinWinuiJvm")
                doLast {
                    def supportRoot = layout.buildDirectory.dir(
                        "classes/kotlin-winrt/projection/compileKotlinWinuiJvm/io/github/composefluent/winrt/projections/support",
                    ).get().asFile
                    def hasCompilerManifest = false
                    supportRoot.eachFileRecurse(groovy.io.FileType.FILES) {
                        if (it.name.startsWith("WinRTCompilerSupportManifest_") && it.name.endsWith(".class")) {
                            hasCompilerManifest = true
                        }
                    }
                    if (!hasCompilerManifest) {
                        throw new GradleException("Expected owner-scoped compiler support manifest under: " + supportRoot)
                    }
                    def hasProjectionSupportInitializer = false
                    supportRoot.eachFileRecurse(groovy.io.FileType.FILES) {
                        if (it.name.startsWith("WinRTProjectionSupport_") && it.name.endsWith(".class")) {
                            hasProjectionSupportInitializer = true
                        }
                    }
                    if (!hasProjectionSupportInitializer) {
                        throw new GradleException("Expected compiler-generated projection support initializer under: " + supportRoot)
                    }
                    def generatedCompilerSupportRoot = layout.buildDirectory.dir(
                        "generated/kotlin-winrt/src/winuiMain/kotlin/kotlin-winrt-support",
                    ).get().asFile
                    def generatedCompilerSupportManifest = new File(generatedCompilerSupportRoot, "compiler-support.tsv")
                    if (!generatedCompilerSupportManifest.text.contains(
                        "authoring-type-details-registrar\t" +
                            "io.github.composefluent.winrt.projections.support.WinRTAuthoringTypeDetailsRegistrar_kotlin_winrt_kmp_plugin_test_commonMain\t" +
                            "authoring-type-details-registrars.tsv\t1",
                    )) {
                        throw new GradleException("Expected generated compiler support to publish authoring TypeDetails registrar: " +
                            generatedCompilerSupportManifest.text)
                    }
                    def legacyInterfaceRegistry = new File(supportRoot, "WinRTInterfaceProjectionRegistry.class")
                    if (legacyInterfaceRegistry.exists()) {
                        throw new GradleException("Legacy interface projection registry must not be generated: " + legacyInterfaceRegistry)
                    }
                    def authoredCandidates = layout.buildDirectory.file(
                        "classes/kotlin/winuiJvm/main/kotlin-winrt/authored-candidates.tsv",
                    ).get().asFile
                    if (!authoredCandidates.isFile()) {
                        throw new GradleException("Expected compiler-authored candidates output: " + authoredCandidates)
                    }
                    def authoredCandidateRows = authoredCandidates.readLines()
                    if (!authoredCandidateRows.contains(
                        "sample\tInternalStringableThing\tsample.InternalStringableThing\t\tWindows.Foundation.IStringable\t\tfalse\t\t",
                    )) {
                        throw new GradleException("Expected internal authored candidate with non-public visibility in: " + authoredCandidateRows)
                    }
                    if (!authoredCandidateRows.contains(
                        "sample\tPublicStringableThing\tsample.PublicStringableThing\t\tWindows.Foundation.IStringable\t\ttrue\t\t",
                    )) {
                        throw new GradleException("Expected public authored candidate with public visibility in: " + authoredCandidateRows)
                    }
                    def authoredOutputRoot = layout.buildDirectory.dir(
                        "classes/kotlin/winuiJvm/main/kotlin-winrt-authoring",
                    ).get().asFile
                    def authoredMetadata = new File(authoredOutputRoot, "authored-metadata.tsv")
                    if (!authoredMetadata.isFile()) {
                        throw new GradleException("Expected compiler-authored metadata descriptor output: " + authoredMetadata)
                    }
                    if (!authoredMetadata.text.contains("sample.PublicStringableThing")) {
                        throw new GradleException("Expected public compiler-authored metadata descriptor row in: " + authoredMetadata.text)
                    }
                    if (authoredMetadata.text.contains("sample.InternalStringableThing")) {
                        throw new GradleException("Internal authored types must not be exported in compiler-authored metadata descriptor: " +
                            authoredMetadata.text)
                    }
                    def authoredWinmd = new File(authoredOutputRoot, "kotlin-winrt-kmp-plugin-test.winmd")
                    if (!authoredWinmd.isFile()) {
                        throw new GradleException("Expected compiler-authored WinMD output: " + authoredWinmd)
                    }
                    def authoredHostManifest = new File(authoredOutputRoot, "kotlin-winrt-kmp-plugin-test.host.json")
                    if (!authoredHostManifest.isFile()) {
                        throw new GradleException("Expected compiler-authored host manifest output: " + authoredHostManifest)
                    }
                    def authoredHostManifestText = authoredHostManifest.text
                    if (!authoredHostManifestText.contains("sample.PublicStringableThing")) {
                        throw new GradleException("Expected public compiler-authored host manifest entry in: " + authoredHostManifestText)
                    }
                    if (!authoredHostManifestText.contains("WinRTAuthoringHostExports_ui_winuijvm_9999_0_0_SNAPSHOT_jar")) {
                        throw new GradleException("Expected artifact-scoped host exports class in compiler-authored host manifest: " +
                            authoredHostManifestText)
                    }
                    if (!authoredHostManifestText.contains('"targetArtifact": "ui-winuijvm-9999.0.0-SNAPSHOT.jar"')) {
                        throw new GradleException("Expected compiler-authored host manifest to target the WinUI JVM jar: " +
                            authoredHostManifestText)
                    }
                    if (authoredHostManifestText.contains("sample.InternalStringableThing")) {
                        throw new GradleException("Internal authored types must not be exported in compiler-authored host manifest: " +
                            authoredHostManifestText)
                    }
                }
            }
            """.trimIndent(),
        )
        writeGradleFile(
            projectDir.resolve("src/commonMain/kotlin/sample/PlainSource.kt"),
            """
            package sample

            internal object PlainSource
            """.trimIndent(),
        )

        val result = GradleRunner.create()
            .withProjectDir(projectDir.toFile())
            .withPluginClasspath()
            .withArguments(
                "printWinuiJvmCompilerArgs",
                "verifyWinuiJvmCompilerSupportOutput",
                "--stacktrace",
            )
            .forwardOutput()
            .build()

        assertEquals(TaskOutcome.SUCCESS, result.task(":generateWinRTProjections")?.outcome)
        assertEquals(TaskOutcome.SUCCESS, result.task(":compileKotlinWinRTProjectionWinuiJvm")?.outcome)
        assertTrue(result.task(":compileKotlinWinRTProjectionWinuiJvmReference") == null)
        assertTrue(result.task(":generateWinRTReferenceProjections") == null)
        assertTrue(result.output.contains("plugin:io.github.composefluent.winrt.compiler:metadataIndex="))
        assertTrue(result.output.contains("plugin:io.github.composefluent.winrt.compiler:typeIndexOutput="))
        assertTrue(result.output.contains("plugin:io.github.composefluent.winrt.compiler:authoredCandidatesOutput="))
        assertTrue(result.output.contains("plugin:io.github.composefluent.winrt.compiler:authoredMetadataOutput="))
        assertTrue(result.output.contains("plugin:io.github.composefluent.winrt.compiler:authoredWinmdOutput="))
        assertTrue(result.output.contains("plugin:io.github.composefluent.winrt.compiler:authoredHostManifestOutput="))
        assertTrue(result.output.contains("plugin:io.github.composefluent.winrt.compiler:authoringAssemblyName=kotlin-winrt-kmp-plugin-test"))
        assertTrue(result.output.contains("plugin:io.github.composefluent.winrt.compiler:authoringTargetArtifactName=ui-winuijvm-9999.0.0-SNAPSHOT.jar"))
        assertTrue(result.output.contains("plugin:io.github.composefluent.winrt.compiler:compilerSupportManifest="))
        assertTrue(result.output.contains("plugin:io.github.composefluent.winrt.compiler:compilerSupportClassOutputDirectory="))
        assertTrue(result.output.replace("\\", "/").contains("build/generated/kotlin-winrt/src/winuiMain/kotlin"))
    }

    @Test
    fun authoring_only_jvm_library_keeps_discovery_and_validation_without_local_projection_output() {
        val projectDir = Files.createTempDirectory("kotlin-winrt-authoring-only-plugin-test-")
        val runtimeJar = runtimeJarPath().toString().replace("\\", "/")
        val contractsJar = Path.of(io.github.composefluent.winrt.runtime.Guid::class.java.protectionDomain.codeSource.location.toURI())
            .toString().replace("\\", "/")
        val authoringJar = authoringJarPath().toString().replace("\\", "/")
        writeFixtureSettings(projectDir, "kotlin-winrt-authoring-only-plugin-test")
        writeGradleFile(
            projectDir.resolve("gradle.properties"),
            """
            org.gradle.jvmargs=-Xmx1024m -XX:CICompilerCount=1 -XX:TieredStopAtLevel=1 -Dfile.encoding=UTF-8
            org.gradle.daemon=false
            org.gradle.workers.max=1
            kotlin.compiler.execution.strategy=in-process
            """.trimIndent(),
        )
        writeGradleFile(
            projectDir.resolve("build.gradle"),
            """
            plugins {
                id "org.jetbrains.kotlin.jvm" version "${KotlinWinRTCompilerVersions.default}"
                id "io.github.compose-fluent.windows-toolkit"
            }

            configurations.configureEach {
                exclude group: "io.github.compose-fluent", module: "winrt-runtime"
                exclude group: "io.github.compose-fluent", module: "winrt-authoring"
            }

            dependencies {
                implementation files("$runtimeJar", "$contractsJar", "$authoringJar")
                add("kotlinWinRTLibraryDependencyIdentity", files("dependency-identity.json"))
            }

            windows {
                packageReferences {
                    windowsSdk("10.0.26100.0", false, false)
                }
            }

            tasks.register("printAuthoringOnlyCompilerArgs") {
                doLast {
                    def localGenerationRequired = project.extensions.extraProperties
                        .get("kotlinWinRTLocalGenerationRequired")
                        .get()
                    def mainSourceDirs = kotlin.sourceSets.named("main").get().kotlin.srcDirs
                    println("AUTHORING_ONLY_LOCAL_GENERATION=" + localGenerationRequired)
                    println("AUTHORING_ONLY_MAIN_SOURCES=" + mainSourceDirs)
                    if (localGenerationRequired) {
                        throw new GradleException("Authoring-only fixture unexpectedly requires local projection generation")
                    }
                    if (mainSourceDirs.any { it.path.replace('\\', '/').endsWith('/generated/kotlin-winrt/src/jvmMain/kotlin') }) {
                        throw new GradleException("Authoring-only fixture includes generated projection sources: " + mainSourceDirs)
                    }
                    def compileTask = tasks.named("compileKotlin").get()
                    def compilerOptions = compileTask.class.methods
                        .find { it.name == "getCompilerOptions" && it.parameterCount == 0 }
                        .invoke(compileTask)
                    def freeCompilerArgs = compilerOptions.class.methods
                        .find { it.name == "getFreeCompilerArgs" && it.parameterCount == 0 }
                        .invoke(compilerOptions)
                    def args = freeCompilerArgs.class.methods
                        .find { it.name == "get" && it.parameterCount == 0 }
                        .invoke(freeCompilerArgs)
                    println("AUTHORING_ONLY_ARGS=" + args)
                }
            }
            """.trimIndent(),
        )
        writeGradleFile(
            projectDir.resolve("dependency-identity.json"),
            """
            {
              "projectionOwner": "test:fixture-11", "projectionOwnerVersion": "1.0",
              "schemaVersion": 1,
              "projectionShapeVersion": 1,
              "projectionRuntimeAbiVersion": 1,
              "projectionCompilerProtocolVersion": ${WINRT_PROJECTION_COMPILER_PROTOCOL_VERSION},
              "projectedTypes": ["Windows.Foundation.IStringable"],
              "authoringMetadataIndexRows": ["Windows.Foundation.IStringable\tInterface\t\t\t"]
            }
            """.trimIndent(),
        )
        writeGradleFile(
            projectDir.resolve("src/main/kotlin/sample/PublicAuthoredThing.kt"),
            """
            package sample

            import io.github.composefluent.winrt.runtime.WinRTAuthoredRuntimeClass

            @WinRTAuthoredRuntimeClass(interfaceNames = ["windows.foundation.IStringable"])
            class PublicAuthoredThing
            """.trimIndent(),
        )

        val result = GradleRunner.create()
            .withProjectDir(projectDir.toFile())
            .withPluginClasspath()
            .withArguments(
                "printAuthoringOnlyCompilerArgs",
                "check",
                "jar",
                "--stacktrace",
                "--rerun-tasks",
                "--max-workers=1",
            )
            .forwardOutput()
            .build()

        assertEquals(TaskOutcome.SUCCESS, result.task(":generateWinRTProjections")?.outcome)
        assertEquals(TaskOutcome.SUCCESS, result.task(":compileKotlin")?.outcome)
        assertEquals(TaskOutcome.SUCCESS, result.task(":validateCompileKotlinWinRTAuthoredCandidates")?.outcome)
        assertEquals(TaskOutcome.SUCCESS, result.task(":check")?.outcome)
        assertEquals(TaskOutcome.SUCCESS, result.task(":jar")?.outcome)
        assertTrue(result.output.contains("plugin:io.github.composefluent.winrt.compiler:metadataIndex="))
        assertTrue(result.output.contains("plugin:io.github.composefluent.winrt.compiler:authoredCandidatesOutput="))
        assertTrue(result.output.contains("plugin:io.github.composefluent.winrt.compiler:authoredWinmdOutput="))
        assertTrue(result.output.contains("plugin:io.github.composefluent.winrt.compiler:authoredHostManifestOutput="))
        assertTrue(result.output.contains("plugin:io.github.composefluent.winrt.compiler:authoringAssemblyName=kotlin-winrt-authoring-only-plugin-test"))
        assertTrue(result.output.contains("plugin:io.github.composefluent.winrt.compiler:compilerSupportManifest="))
        assertFalse(result.output.contains("plugin:io.github.composefluent.winrt.compiler:compilerSupportClassOutputDirectory="))
        assertEquals(TaskOutcome.SUCCESS, result.task(":mergeWinRTCompilerSupport")?.outcome)

        val generatedProjectionRoot = projectDir.resolve("build/generated/kotlin-winrt/src/jvmMain/kotlin")
        val generatedProjectionKotlinFiles = Files.walk(generatedProjectionRoot).use { paths ->
            paths.filter { path -> Files.isRegularFile(path) && path.fileName.toString().endsWith(".kt") }
                .toList()
        }
        assertTrue(
            "Authoring-only generation must emit only component support: $generatedProjectionKotlinFiles",
            generatedProjectionKotlinFiles.isNotEmpty() && generatedProjectionKotlinFiles.all {
                it.startsWith(generatedProjectionRoot.resolve("authoring-support"))
            },
        )
        val hostExportsSource = generatedProjectionKotlinFiles.single { it.fileName.toString().startsWith("WinRTAuthoringHostExports") }
        assertTrue(Files.readString(hostExportsSource).contains("dllGetActivationFactoryAddress"))
        listOf(
            "projection-registrar.tsv",
            "type-shape-descriptors.tsv",
            "source-additions.tsv",
            "generic-instantiations.tsv",
        ).forEach { projectionSupportFile ->
            assertFalse(
                "Authoring-only generation must not emit $projectionSupportFile",
                Files.exists(generatedProjectionRoot.resolve("kotlin-winrt-support/$projectionSupportFile")),
            )
        }
        val generatedAuthoringRoot = projectDir.resolve("build/generated/kotlin-winrt-authoring/src/jvmMain/kotlin")
        assertTrue(
            "Authoring-only generation must retain generated TypeDetails sources under $generatedAuthoringRoot",
            Files.walk(generatedAuthoringRoot).use { paths ->
                paths.anyMatch { path -> Files.isRegularFile(path) && path.fileName.toString().endsWith(".kt") }
            },
        )

        val compilerOutputRoot = projectDir.resolve("build/classes/kotlin/main")
        assertTrue(Files.isRegularFile(compilerOutputRoot.resolve(
            "io/github/composefluent/winrt/projections/support/" +
                hostExportsSource.fileName.toString().removeSuffix(".kt") + ".class",
        )))
        assertTrue(Files.isRegularFile(compilerOutputRoot.resolve("kotlin-winrt/authored-candidates.tsv")))
        assertTrue(
            Files.readString(compilerOutputRoot.resolve("kotlin-winrt/authored-candidates.tsv"))
                .contains("sample.PublicAuthoredThing"),
        )
        assertTrue(
            Files.isRegularFile(
                compilerOutputRoot.resolve("kotlin-winrt-authoring/kotlin-winrt-authoring-only-plugin-test.winmd"),
            ),
        )
        assertTrue(
            Files.isRegularFile(
                compilerOutputRoot.resolve("kotlin-winrt-authoring/kotlin-winrt-authoring-only-plugin-test.host.json"),
            ),
        )
    }

    @Test
    fun sample_mode_defaults_to_winui_and_explicit_disable_selects_no_winui_without_app_sdk_packages() {
        val projectDir = Files.createTempDirectory("kotlin-winrt-sample-mode-plugin-test-")
        writeGradleFile(
            projectDir.resolve("settings.gradle.kts"),
            """
            pluginManagement {
                repositories {
                    gradlePluginPortal()
                    mavenCentral()
                }
            }
            rootProject.name = "kotlin-winrt-sample-mode-plugin-test"
            """.trimIndent(),
        )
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
                id "org.jetbrains.kotlin.multiplatform" version "${KotlinWinRTCompilerVersions.default}"
                id "io.github.compose-fluent.windows-toolkit"
            }

            def winuiEnabled = providers.gradleProperty("kotlinWinRT.samples.enableWinUI")
                .map { it.toBoolean() }
                .orElse(true)
            def windowsAppSdkVersion = providers.gradleProperty("kotlinWinRT.samples.windowsAppSdkVersion")
                .orElse("2.5.1")

            kotlin {
                jvm("winuiJvm")
                mingwX64()
                sourceSets {
                    winuiMain.kotlin.srcDir("src/winuiMain/kotlin")
                    if (!winuiEnabled.get()) {
                        winuiMain.kotlin.setSrcDirs([])
                        noWinuiMain {
                            dependsOn(commonMain)
                        }
                        winuiJvmMain.dependsOn(noWinuiMain)
                        mingwX64Main.dependsOn(noWinuiMain)
                    }
                }
            }

            windows {
                if (winuiEnabled.get()) {
                    packageReferences {
                        nugetPackage("Microsoft.WindowsAppSDK", windowsAppSdkVersion.get()) {
                            generateProjection = false
                        }
                        nugetPackage("WinUIEssential.WinUI3", "1.6.7") {
                            generateProjection = false
                        }
                    }
                }
            }

            tasks.register("printSampleMode") {
                doLast {
                    def noWinuiMain = kotlin.sourceSets.findByName("noWinuiMain")
                    def winuiMain = kotlin.sourceSets.getByName("winuiMain")
                    def winuiJvmMain = kotlin.sourceSets.getByName("winuiJvmMain")
                    def mingwX64Main = kotlin.sourceSets.getByName("mingwX64Main")
                    def packageIds = windows.packageReferences.nugetPackages.collect { it.packageId }
                    println("SAMPLE_MODE=" + (winuiEnabled.get() ? "winui" : "no-winui"))
                    println("NO_WINUI_SOURCE_SET=" + (noWinuiMain != null))
                    println("JVM_USES_NO_WINUI=" + (noWinuiMain != null && winuiJvmMain.dependsOn.contains(noWinuiMain)))
                    println("MINGW_USES_NO_WINUI=" + (noWinuiMain != null && mingwX64Main.dependsOn.contains(noWinuiMain)))
                    println("WINUI_USER_SOURCES=" + winuiMain.kotlin.srcDirs.findAll {
                        it.path.replace('\\', '/').endsWith('src/winuiMain/kotlin')
                    })
                    println("SAMPLE_NUGET_PACKAGES=" + packageIds)
                }
            }
            """.trimIndent(),
        )

        val defaultResult = GradleRunner.create()
            .withProjectDir(projectDir.toFile())
            .withPluginClasspath()
            .withArguments("printSampleMode", "--stacktrace")
            .build()
        assertTrue(defaultResult.output.contains("SAMPLE_MODE=winui"))
        assertTrue(defaultResult.output.contains("NO_WINUI_SOURCE_SET=false"))
        assertFalse(defaultResult.output.contains("WINUI_USER_SOURCES=[]"))
        assertTrue(
            defaultResult.output.contains(
                "SAMPLE_NUGET_PACKAGES=[Microsoft.WindowsAppSDK, WinUIEssential.WinUI3]",
            ),
        )

        val disabledResult = GradleRunner.create()
            .withProjectDir(projectDir.toFile())
            .withPluginClasspath()
            .withArguments("printSampleMode", "-PkotlinWinRT.samples.enableWinUI=false", "--stacktrace")
            .build()
        assertTrue(disabledResult.output.contains("SAMPLE_MODE=no-winui"))
        assertTrue(disabledResult.output.contains("NO_WINUI_SOURCE_SET=true"))
        assertTrue(disabledResult.output.contains("JVM_USES_NO_WINUI=true"))
        assertTrue(disabledResult.output.contains("MINGW_USES_NO_WINUI=true"))
        assertTrue(disabledResult.output.contains("WINUI_USER_SOURCES=[]"))
        assertTrue(disabledResult.output.contains("SAMPLE_NUGET_PACKAGES=[]"))
    }

    @Test
    fun multiplatform_jvm_authoring_identity_uses_target_jar_archive_file_name() {
        val projectDir = Files.createTempDirectory("kotlin-winrt-kmp-identity-artifact-test-")
        val runtimeJar = runtimeJarPath().toString().replace("\\", "/")
        val authoringJar = authoringJarPath().toString().replace("\\", "/")
        writeMinimalGradleFixture(projectDir, "kotlin-winrt-kmp-identity-artifact-test")
        writeGradleFile(
            projectDir.resolve("build.gradle"),
            """
            plugins {
                id "org.jetbrains.kotlin.multiplatform" version "${KotlinWinRTCompilerVersions.default}"
                id "io.github.compose-fluent.windows-toolkit"
            }

            configurations.configureEach {
                exclude group: "io.github.compose-fluent", module: "winrt-runtime"
                exclude group: "io.github.compose-fluent", module: "winrt-authoring"
            }

            kotlin {
                jvm("winuiJvm")
                sourceSets {
                    winuiMain {
                        dependencies {
                            implementation files("$runtimeJar", "${runtimeContractsJarPath()}")
                            implementation files("$authoringJar")
                        }
                    }
                    commonMain {
                        dependencies {
                            implementation files("$runtimeJar", "${runtimeContractsJarPath()}")
                            implementation files("$authoringJar")
                        }
                    }
                    winuiJvmMain {
                        dependencies {
                            implementation files("$runtimeJar", "${runtimeContractsJarPath()}")
                            implementation files("$authoringJar")
                        }
                    }
                }
            }

            tasks.named("winuiJvmJar") {
                archiveFileName = "ui-winuijvm-9999.0.0-SNAPSHOT.jar"
            }

            windows {
                packageReferences {
                    windowsSdk(null, false, true)
                    type "Windows.Foundation.IStringable"
                }
            }
            """.trimIndent(),
        )
        writeGradleFile(
            projectDir.resolve("src/commonMain/kotlin/sample/PublicStringableThing.kt"),
            """
            package sample

            import io.github.composefluent.winrt.runtime.WinRTAuthoredRuntimeClass

            @WinRTAuthoredRuntimeClass(interfaceNames = ["windows.foundation.IStringable"])
            class PublicStringableThing
            """.trimIndent(),
        )
        val targetJar = projectDir.resolve("build/libs/ui-winuijvm-9999.0.0-SNAPSHOT.jar")
        Files.createDirectories(targetJar.parent)
        Files.writeString(targetJar, "jar")

        val result = GradleRunner.create()
            .withProjectDir(projectDir.toFile())
            .withPluginClasspath()
            .withArguments("generateWinRTIdentity", "--stacktrace")
            .forwardOutput()
            .build()

        assertEquals(TaskOutcome.SUCCESS, result.task(":generateWinRTIdentity")?.outcome)
        val identity = projectDir.resolve("build/generated/kotlin-winrt/identity/kotlin-winrt.json").toFile().readText()
        assertTrue(identity, identity.contains("\"targetArtifact\":\"ui-winuijvm-9999.0.0-SNAPSHOT.jar\""))
        assertTrue(identity, identity.contains("\"fileName\":\"ui-winuijvm-9999.0.0-SNAPSHOT.jar\""))
    }

    @Test
    fun dependency_identity_uses_include_and_projected_types_for_downstream_suppression() {
        val project = ProjectBuilder.builder().build()
        val dependencyIdentity = project.layout.buildDirectory.file("dependency/kotlin-winrt.json").get().asFile
        Files.createDirectories(dependencyIdentity.toPath().parent)
        Files.writeString(
            dependencyIdentity.toPath(),
            """
            {
              "projectionOwner": "test:fixture-12", "projectionOwnerVersion": "1.0",
              "schemaVersion": 1,
              "projectionRuntimeAbiVersion": 1,
              "projectionCompilerProtocolVersion": ${WINRT_PROJECTION_COMPILER_PROTOCOL_VERSION},
              "includeNamespaces": [],
              "includeTypes": ["Microsoft.UI.Dispatching.DispatcherQueue"],
              "projectionShapeVersion": 1,
              "projectedTypes": ["Microsoft.UI.Dispatching.IDispatcherQueue"],
              "excludeNamespaces": [],
              "excludeTypes": []
            }
            """.trimIndent(),
        )
        val model = WinRTMetadataModel(
            listOf(
                WinRTNamespace(
                    "Microsoft.UI.Dispatching",
                    listOf(
                        WinRTTypeDefinition(
                            namespace = "Microsoft.UI.Dispatching",
                            name = "DispatcherQueue",
                            kind = WinRTTypeKind.RuntimeClass,
                        ),
                        WinRTTypeDefinition(
                            namespace = "Microsoft.UI.Dispatching",
                            name = "IDispatcherQueue",
                            kind = WinRTTypeKind.Interface,
                        ),
                    ),
                ),
            ),
        )

        assertEquals(
            listOf(
                "Microsoft.UI.Dispatching.DispatcherQueue",
                "Microsoft.UI.Dispatching.IDispatcherQueue",
            ),
            dependencyProjectedTypeNames(model, listOf(dependencyIdentity)).toList(),
        )
    }

    @Test
    fun source_addition_identity_matches_fixture_selected_sdk_uac_inventory() {
        windowsComInteropSourceAdditionTypeNamesByUac.forEach { (uac, expectedTypeNames) ->
            val fixture = writeGradleWindowsSdkFixture(uac)
            val generatedRoot = Files.createTempDirectory("kotlin-winrt-gradle-uac-$uac-generated-")
            val source = WinRTMetadataSource.windowsSdk(
                version = fixture.version,
                sdkRoot = fixture.root,
            )
            KotlinProjectionGenerator(
                emitSupportFiles = true,
                groupProjectionFilesByPackageOnWrite = true,
                projectionContext = WinRTMetadataProjectionContext(
                    sources = listOf(source),
                    include = setOf("Windows"),
                ),
            ).generateTo(WinRTMetadataLoader.loadSources(listOf(source)), generatedRoot)

            val manifest = generatedRoot.resolve("kotlin-winrt-support/source-additions.tsv")
            val manifestTypeNames = readGeneratedSourceAdditionTypeNames(listOf(manifest.toFile()))
            val identityFile = writeIdentityFromSourceAdditionManifest(manifest)
            val identityTypeNames = readProjectionSurfaceIdentity(identityFile).sourceAdditions

            assertEquals("Unexpected generated helper inventory for UAC $uac", expectedTypeNames.sorted(), manifestTypeNames)
            assertEquals("Published identity diverged from source-additions.tsv for UAC $uac", manifestTypeNames, identityTypeNames)
        }
    }

    @Test
    fun windows_winmd_path_without_declared_sdk_emits_no_uac_source_additions_or_identity() {
        val fixture = writeGradleWindowsSdkFixture(15)
        val projectDir = Files.createTempDirectory("kotlin-winrt-path-without-sdk-source-additions-")
        writeMinimalGradleFixture(projectDir, "kotlin-winrt-path-without-sdk-source-additions")
        writeGradleFile(
            projectDir.resolve("build.gradle"),
            """
            plugins {
                id "io.github.compose-fluent.windows-toolkit"
            }

            windows {
                packageReferences {
                    winmd "${fixture.winmd.toString().replace("\\", "/")}"
                    namespace "Windows"
                }
            }
            """.trimIndent(),
        )

        val result = GradleRunner.create()
            .withProjectDir(projectDir.toFile())
            .withPluginClasspath()
            .withEnvironment(windowsSdkFixtureEnvironment(fixture.root))
            .withArguments("generateWinRTIdentity", "--stacktrace", "--max-workers=1")
            .forwardOutput()
            .build()

        assertEquals(TaskOutcome.SUCCESS, result.task(":generateWinRTProjections")?.outcome)
        assertEquals(TaskOutcome.SUCCESS, result.task(":generateWinRTIdentity")?.outcome)
        val manifest = projectDir.resolve(
            "build/generated/kotlin-winrt/src/jvmMain/kotlin/kotlin-winrt-support/source-additions.tsv",
        )
        val manifestTypeNames = readGeneratedSourceAdditionTypeNames(listOf(manifest.toFile()))
        val identity = readProjectionSurfaceIdentity(
            projectDir.resolve("build/generated/kotlin-winrt/identity/kotlin-winrt.json").toFile(),
        )
        assertEquals(emptyList<String>(), manifestTypeNames)
        assertEquals(emptyList<String>(), identity.sourceAdditions)
    }

    @Test
    fun zero_argument_windows_sdk_call_is_an_explicit_source_addition_declaration() {
        val project = ProjectBuilder.builder().build()
        project.pluginManager.apply("org.jetbrains.kotlin.jvm")
        project.pluginManager.apply(KotlinWindowsToolkitPlugin::class.java)
        val extension = project.extensions.getByType(WindowsExtension::class.java)
        extension.packageReferences.windowsSdk()

        val generationTask = project.tasks.named(
            "generateWinRTProjections",
            GenerateWinRTProjectionsTask::class.java,
        ).get()
        val identityTask = project.tasks.named(
            "generateWinRTIdentity",
            GenerateWinRTIdentityTask::class.java,
        ).get()
        val compilerAuthoredTypeDetailsTask = project.tasks
            .withType(GenerateWinRTCompilerAuthoredTypeDetailsTask::class.java)
            .single()

        assertTrue("PackageReferencesConfiguration must retain an explicit windowsSdk() declaration signal", extension.packageReferences.windowsSdkDeclared.get())
        assertTrue("GenerateWinRTProjectionsTask must receive the declaration", generationTask.windowsSdkDeclared.get())
        assertTrue("GenerateWinRTIdentityTask must receive the declaration", identityTask.windowsSdkDeclared.get())
        assertTrue(
            "GenerateWinRTCompilerAuthoredTypeDetailsTask must receive the declaration",
            compilerAuthoredTypeDetailsTask.windowsSdkDeclared.get(),
        )
    }

    @Test
    fun producer_owned_uac15_source_additions_are_absent_from_consumer_files_and_identity() {
        val fixture = writeGradleWindowsSdkFixture(15)
        val projectDir = Files.createTempDirectory("kotlin-winrt-uac15-producer-consumer-")
        writeMinimalGradleFixture(projectDir, "kotlin-winrt-uac15-producer-consumer")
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
            rootProject.name = "kotlin-winrt-uac15-producer-consumer"
            include("producer", "consumer")
            """.trimIndent(),
        )
        val producerOwnedTypeNames = windowsComInteropSourceAdditionTypeNamesByUac.getValue(15)
        assertEquals(17, producerOwnedTypeNames.size)
        writeGradleFile(
            projectDir.resolve("producer/source-additions.tsv"),
            (listOf("generatedTypeName") + producerOwnedTypeNames.sorted()).joinToString("\n"),
        )
        writeGradleFile(
            projectDir.resolve("producer/projection-registrar.tsv"),
            "kotlinClassName\tprojectedTypeName\tkind\tbaseTypeName\tmetadataClassName\tinterfaceIid",
        )
        writeGradleFile(
            projectDir.resolve("producer/build.gradle"),
            """
            plugins {
                id "io.github.compose-fluent.windows-toolkit"
            }

            tasks.named("prepareWinRTIdentity") {
                sourceAdditionManifestFiles.setFrom(file("source-additions.tsv"))
                projectionRegistrarFiles.setFrom(file("projection-registrar.tsv"))
            }
            tasks.named("generateWinRTProjections") {
                generatorWorkerJvmArgs.set(["-Xmx128m", "-XX:+UseSerialGC", "-Dfile.encoding=UTF-8"])
            }
            """.trimIndent(),
        )
        val consumerNamespaces = WinRTComInteropAdapters.all
            .map { adapter -> adapter.namespace }
            .distinct()
            .sorted()
        writeGradleFile(
            projectDir.resolve("consumer/build.gradle"),
            """
            plugins {
                id "io.github.compose-fluent.windows-toolkit"
            }

            windows {
                packageReferences {
                    windowsSdk(null, false, false)
                    ${consumerNamespaces.joinToString("\n                    ") { namespace -> "namespace \"$namespace\"" }}
                }
            }

            dependencies {
                add(
                    "kotlinWinRTLibraryDependencyIdentity",
                    project(path: ":producer"),
                )
            }
            tasks.named("generateWinRTProjections") {
                // This fixture projects every COM-adapter namespace in the full SDK.
                generatorWorkerJvmArgs.set(["-Xmx768m", "-XX:+UseSerialGC", "-Dfile.encoding=UTF-8"])
            }
            """.trimIndent(),
        )

        val result = GradleRunner.create()
            .withProjectDir(projectDir.toFile())
            .withPluginClasspath()
            .withEnvironment(windowsSdkFixtureEnvironment(fixture.root))
            .withArguments(":consumer:generateWinRTIdentity", "--stacktrace", "--max-workers=1")
            .forwardOutput()
            .build()

        assertEquals(TaskOutcome.SUCCESS, result.task(":producer:prepareWinRTIdentity")?.outcome)
        assertEquals(TaskOutcome.SUCCESS, result.task(":consumer:generateWinRTIdentity")?.outcome)
        val producerIdentity = projectDir.resolve(
            "producer/build/generated/kotlin-winrt/identity/projection.json",
        ).toFile()
        assertEquals(producerOwnedTypeNames, readProjectionSurfaceIdentity(producerIdentity).sourceAdditions.toSet())
        val consumerRoot = projectDir.resolve("consumer/build/generated/kotlin-winrt/src/jvmMain/kotlin")
        producerOwnedTypeNames.forEach { typeName ->
            assertFalse(
                "Consumer regenerated producer-owned helper $typeName",
                Files.exists(consumerRoot.resolve("${typeName.replace('.', '/')}.kt")),
            )
        }
        val consumerManifest = consumerRoot.resolve("kotlin-winrt-support/source-additions.tsv")
        assertEquals(emptyList<String>(), readGeneratedSourceAdditionTypeNames(listOf(consumerManifest.toFile())))
        val consumerIdentity = projectDir.resolve(
            "consumer/build/generated/kotlin-winrt/identity/kotlin-winrt.json",
        ).toFile()
        assertEquals(emptyList<String>(), readProjectionSurfaceIdentity(consumerIdentity).sourceAdditions)
    }

    @Test
    fun exact_type_windows_com_interop_gradle_generation_publishes_and_suppresses_dependency_owned_helper() {
        val windowsSdkVersion = "10.0.26100.0"
        val projectDir = Files.createTempDirectory("kotlin-winrt-exact-com-interop-producer-consumer-")
        writeMinimalGradleFixture(projectDir, "kotlin-winrt-exact-com-interop-producer-consumer")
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
            rootProject.name = "kotlin-winrt-exact-com-interop-producer-consumer"
            include("producer", "consumer")
            """.trimIndent(),
        )
        val exactType = "Windows.Graphics.Display.DisplayInformation"
        writeGradleFile(
            projectDir.resolve("producer/build.gradle"),
            """
            plugins {
                id "io.github.compose-fluent.windows-toolkit"
            }

            windows {
                packageReferences {
                    windowsSdk("$windowsSdkVersion", false, false)
                    type "$exactType"
                }
            }

            tasks.named("generateWinRTProjections") {
                generatorWorkerJvmArgs.set(["-Xmx512m", "-XX:+UseSerialGC", "-Dfile.encoding=UTF-8"])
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
                    windowsSdk("$windowsSdkVersion", false, false)
                    type "$exactType"
                }
            }

            dependencies {
                add(
                    "kotlinWinRTLibraryDependencyIdentity",
                    project(path: ":producer"),
                )
            }

            tasks.named("generateWinRTProjections") {
                generatorWorkerJvmArgs.set(["-Xmx512m", "-XX:+UseSerialGC", "-Dfile.encoding=UTF-8"])
            }
            """.trimIndent(),
        )

        val result = GradleRunner.create()
            .withProjectDir(projectDir.toFile())
            .withPluginClasspath()
            .withArguments(":consumer:generateWinRTIdentity", "--stacktrace", "--max-workers=1")
            .forwardOutput()
            .build()

        assertEquals(TaskOutcome.SUCCESS, result.task(":producer:generateWinRTReferenceProjections")?.outcome)
        assertEquals(TaskOutcome.SUCCESS, result.task(":producer:prepareWinRTIdentity")?.outcome)
        assertEquals(TaskOutcome.SUCCESS, result.task(":consumer:generateWinRTProjections")?.outcome)
        assertEquals(TaskOutcome.SUCCESS, result.task(":consumer:generateWinRTIdentity")?.outcome)

        val producerRoot = projectDir.resolve("producer/build/generated/kotlin-winrt/reference/src")
        val helperPath = producerRoot.resolve("windows/graphics/display/DisplayInformationInterop.kt")
        assertTrue("Producer must generate the exact-type COM helper", Files.exists(helperPath))
        val producerManifest = producerRoot.resolve("kotlin-winrt-support/source-additions.tsv")
        val producerManifestNames = readGeneratedSourceAdditionTypeNames(listOf(producerManifest.toFile())).toSet()
        assertTrue("Producer manifest must publish DisplayInformationInterop", "windows.graphics.display.DisplayInformationInterop" in producerManifestNames)
        val producerIdentity = projectDir.resolve(
            "producer/build/generated/kotlin-winrt/identity/projection.json",
        ).toFile()
        assertEquals(producerManifestNames, readProjectionSurfaceIdentity(producerIdentity).sourceAdditions.toSet())

        val consumerRoot = projectDir.resolve("consumer/build/generated/kotlin-winrt/src/jvmMain/kotlin")
        assertFalse(
            "Consumer must suppress the dependency-owned exact-type COM helper",
            Files.exists(consumerRoot.resolve("windows/graphics/display/DisplayInformationInterop.kt")),
        )
        val consumerManifest = consumerRoot.resolve("kotlin-winrt-support/source-additions.tsv")
        assertEquals(emptyList<String>(), readGeneratedSourceAdditionTypeNames(listOf(consumerManifest.toFile())))
        val consumerIdentity = projectDir.resolve(
            "consumer/build/generated/kotlin-winrt/identity/kotlin-winrt.json",
        ).toFile()
        assertEquals(emptyList<String>(), readProjectionSurfaceIdentity(consumerIdentity).sourceAdditions)
    }

    @Test
    fun in_task_generation_selects_windows_sdk_source_additions_that_no_dependency_owns() {
        // Task-side generation must retain SDK selection and dependency helper ownership,
        // including when its static implementation is restored from the prepared cache.
        val windowsSdkVersion = "10.0.26100.0"
        val projectDir = Files.createTempDirectory("kotlin-winrt-in-task-com-interop-")
        writeMinimalGradleFixture(projectDir, "kotlin-winrt-in-task-com-interop")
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
            rootProject.name = "kotlin-winrt-in-task-com-interop"
            include("producer", "consumer")
            """.trimIndent(),
        )
        writeGradleFile(
            projectDir.resolve("producer/build.gradle"),
            """
            plugins {
                id "io.github.compose-fluent.windows-toolkit"
            }

            windows {
                packageReferences {
                    windowsSdk("$windowsSdkVersion", false, false)
                    type "Windows.Graphics.Display.DisplayInformation"
                }
            }

            tasks.named("generateWinRTProjections") {
                generatorWorkerJvmArgs.set(["-Xmx512m", "-XX:+UseSerialGC", "-Dfile.encoding=UTF-8"])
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
                    windowsSdk("$windowsSdkVersion", false, false)
                    type "Windows.UI.ViewManagement.InputPane"
                }
            }

            dependencies {
                add(
                    "kotlinWinRTLibraryDependencyIdentity",
                    project(path: ":producer"),
                )
            }

            tasks.named("generateWinRTProjections") {
                generatorWorkerJvmArgs.set(["-Xmx512m", "-XX:+UseSerialGC", "-Dfile.encoding=UTF-8"])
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

        val consumerRoot = projectDir.resolve("consumer/build/generated/kotlin-winrt/src/jvmMain/kotlin")

        assertTrue(
            "The generation task must generate the COM helper of a type it projects",
            Files.exists(consumerRoot.resolve("windows/ui/viewmanagement/InputPaneInterop.kt")),
        )
        assertFalse(
            "The consumer must not regenerate the WinRT.Interop helpers that the producer owns",
            Files.exists(consumerRoot.resolve("winrt/interop/WindowNative.kt")),
        )
        val consumerManifest = consumerRoot.resolve("kotlin-winrt-support/source-additions.tsv")
        assertEquals(
            listOf("windows.ui.viewmanagement.InputPaneInterop"),
            readGeneratedSourceAdditionTypeNames(listOf(consumerManifest.toFile())),
        )
    }

    @Test
    fun source_addition_identity_reads_generated_manifest() {
        val project = ProjectBuilder.builder().build()
        val manifest = project.layout.buildDirectory.file("generated-source-additions/source-additions.tsv").get().asFile
        Files.createDirectories(manifest.toPath().parent)
        Files.writeString(
            manifest.toPath(),
            """
            generatedTypeName
            winrt.interop.WindowNative
            microsoft.ui.Win32Interop
            winrt.interop.InitializeWithWindow
            microsoft.ui.Win32Interop
            """.trimIndent(),
        )

        assertEquals(
            listOf("microsoft.ui.Win32Interop", "winrt.interop.InitializeWithWindow", "winrt.interop.WindowNative"),
            readGeneratedSourceAdditionTypeNames(listOf(manifest)),
        )
    }

    @Test
    fun dependency_identity_source_additions_suppress_downstream_generation() {
        val project = ProjectBuilder.builder().build()
        val dependencyIdentity = project.layout.buildDirectory.file("dependency-source-additions/kotlin-winrt.json").get().asFile
        Files.createDirectories(dependencyIdentity.toPath().parent)
        Files.writeString(
            dependencyIdentity.toPath(),
            """
            {
              "projectionOwner": "test:fixture-13", "projectionOwnerVersion": "1.0",
              "schemaVersion": 1,
              "projectionRuntimeAbiVersion": 1,
              "projectionCompilerProtocolVersion": ${WINRT_PROJECTION_COMPILER_PROTOCOL_VERSION},
              "includeNamespaces": ["Microsoft.UI"],
              "includeTypes": [],
              "projectionShapeVersion": 1,
              "projectedTypes": [],
              "sourceAdditions": ["microsoft.ui.Win32Interop"],
              "excludeNamespaces": [],
              "excludeTypes": []
            }
            """.trimIndent(),
        )

        assertEquals(
            setOf("microsoft.ui.Win32Interop"),
            dependencySourceAdditionTypeNames(listOf(dependencyIdentity)),
        )
        assertEquals(
            listOf("microsoft.ui.Win32Interop"),
            readProjectionSurfaceIdentity(dependencyIdentity).sourceAdditions,
        )
    }

    @Test
    fun duplicate_dependency_source_addition_owners_fail_closed() {
        val project = ProjectBuilder.builder().build()
        val first = project.layout.buildDirectory.file("dependency-source-additions-a/kotlin-winrt.json").get().asFile
        val second = project.layout.buildDirectory.file("dependency-source-additions-b/kotlin-winrt.json").get().asFile
        listOf(first, second).forEach { identity ->
            Files.createDirectories(identity.toPath().parent)
            Files.writeString(
                identity.toPath(),
                """
                {
                  "schemaVersion":1,"projectionShapeVersion":1,
                  "projectionRuntimeAbiVersion":1,"projectionCompilerProtocolVersion":${WINRT_PROJECTION_COMPILER_PROTOCOL_VERSION},
                  "projectionOwner":"test:${identity.parentFile.name}","projectionOwnerVersion":"1.0",
                  "sourceAdditions": ["microsoft.ui.Win32Interop"]
                }
                """.trimIndent(),
            )
        }

        val failure = runCatching {
            dependencySourceAdditionTypeNames(listOf(first, second))
        }.exceptionOrNull()

        assertTrue(failure is IllegalStateException)
        assertTrue(failure?.message.orEmpty().contains("microsoft.ui.Win32Interop"))
        assertTrue(failure?.message.orEmpty().contains("multiple WinRT projection owners"))
    }

    @Test
    fun dependency_projection_identity_rejects_conflicting_projected_type_owners() {
        val project = ProjectBuilder.builder().build()
        val firstIdentity = project.layout.buildDirectory.file("dependency-identities-a/kotlin-winrt.json").get().asFile
        val secondIdentity = project.layout.buildDirectory.file("dependency-identities-b/kotlin-winrt.json").get().asFile
        val disjointIdentity = project.layout.buildDirectory.file("dependency-identities-c/kotlin-winrt.json").get().asFile
        listOf(
            firstIdentity to "Windows.UI.Xaml.Data.BindableAttribute",
            secondIdentity to "Windows.UI.Xaml.Data.BindableAttribute",
            disjointIdentity to "Windows.UI.Xaml.Markup.ContentPropertyAttribute",
        ).forEach { (identityFile, projectedType) ->
            Files.createDirectories(identityFile.toPath().parent)
            Files.writeString(
                identityFile.toPath(),
                """
                {
              "projectionOwner": "test:${identityFile.parentFile.name}", "projectionOwnerVersion": "1.0",
              "schemaVersion": 1,
              "projectionRuntimeAbiVersion": 1,
              "projectionCompilerProtocolVersion": ${WINRT_PROJECTION_COMPILER_PROTOCOL_VERSION},
                  "projectionShapeVersion": 1,
                  "projectedTypes": ["$projectedType"]
                }
                """.trimIndent(),
            )
        }

        val failure = runCatching {
            validateDependencyProjectionIdentityOwnership(listOf(firstIdentity, secondIdentity))
        }.exceptionOrNull()

        assertTrue(failure is IllegalStateException)
        assertTrue(failure?.message.orEmpty().contains("Windows.UI.Xaml.Data.BindableAttribute"))
        assertTrue(failure?.message.orEmpty().contains(firstIdentity.absolutePath))
        assertTrue(failure?.message.orEmpty().contains(secondIdentity.absolutePath))
        validateDependencyProjectionIdentityOwnership(listOf(firstIdentity, disjointIdentity))
    }

    @Test
    fun validates_scanner_and_compiler_authored_candidates_after_jvm_compile() {
        val projectDir = Files.createTempDirectory("kotlin-winrt-authored-candidate-validation-test-")
        val runtimeJar = runtimeJarPath().toString().replace("\\", "/")
        writeMinimalGradleFixture(projectDir, "kotlin-winrt-authored-candidate-validation-test")
        writeGradleFile(
            projectDir.resolve("build.gradle"),
            """
            plugins {
                id "org.jetbrains.kotlin.jvm" version "${KotlinWinRTCompilerVersions.default}"
                id "io.github.compose-fluent.windows-toolkit"
            }

            dependencies {
                implementation files("$runtimeJar", "${runtimeContractsJarPath()}")
            }

            windows {
                packageReferences {
                    windowsSdk(null, false, true)
                    type "Windows.Foundation.IStringable"
                }
            }

            tasks.register("verifyAuthoredCandidateArtifacts") {
                dependsOn("validateCompileKotlinWinRTAuthoredCandidates")
                doLast {
                    def scannerCandidates = layout.buildDirectory.file(
                        "generated/kotlin-winrt/src/jvmMain/kotlin/kotlin-winrt-authoring/authored-candidates.tsv",
                    ).get().asFile
                    def compilerCandidates = layout.buildDirectory.file(
                        "classes/kotlin/main/kotlin-winrt/authored-candidates.tsv",
                    ).get().asFile
                    if (scannerCandidates.text != compilerCandidates.text) {
                        throw new GradleException("Expected scanner and compiler authored candidates to match")
                    }
                    if (!scannerCandidates.text.isEmpty()) {
                        throw new GradleException("Expected no authored candidates in scanner artifact: " + scannerCandidates.text)
                    }
                    def scannerAuthoredOutputRoot = layout.buildDirectory.dir(
                        "generated/kotlin-winrt/src/jvmMain/kotlin/kotlin-winrt-authoring",
                    ).get().asFile
                    def compilerAuthoredOutputRoot = layout.buildDirectory.dir(
                        "classes/kotlin/main/kotlin-winrt-authoring",
                    ).get().asFile
                    ["authored-metadata.tsv", "${'$'}{project.name}.winmd", "${'$'}{project.name}.host.json"].each { name ->
                        def scannerArtifact = new File(scannerAuthoredOutputRoot, name)
                        def compilerArtifact = new File(compilerAuthoredOutputRoot, name)
                        if (!scannerArtifact.isFile()) {
                            throw new GradleException("Expected scanner-authored support artifact: " + scannerArtifact)
                        }
                        if (!compilerArtifact.isFile()) {
                            throw new GradleException("Expected compiler-authored support artifact: " + compilerArtifact)
                        }
                        if (scannerArtifact.bytes != compilerArtifact.bytes) {
                            throw new GradleException(
                                "Expected scanner and compiler authored support artifacts to match for " + name,
                            )
                        }
                    }
                }
            }

            """.trimIndent(),
        )
        writeGradleFile(
            projectDir.resolve("src/main/kotlin/sample/PlainSource.kt"),
            """
            package sample

            internal object PlainSource
            """.trimIndent(),
        )

        val result = GradleRunner.create()
            .withProjectDir(projectDir.toFile())
            .withPluginClasspath()
            .withArguments("verifyAuthoredCandidateArtifacts", "--stacktrace")
            .forwardOutput()
            .build()

        assertEquals(TaskOutcome.SUCCESS, result.task(":generateWinRTProjections")?.outcome)
        assertEquals(TaskOutcome.SUCCESS, result.task(":compileKotlin")?.outcome)
        assertEquals(TaskOutcome.SUCCESS, result.task(":validateCompileKotlinWinRTAuthoredCandidates")?.outcome)
        assertEquals(TaskOutcome.SUCCESS, result.task(":verifyAuthoredCandidateArtifacts")?.outcome)

        val compilerAuthoredOutputRoot = projectDir.resolve("build/classes/kotlin/main/kotlin-winrt-authoring")
        listOf(
            "authored-metadata.tsv",
            "kotlin-winrt-authored-candidate-validation-test.winmd",
            "kotlin-winrt-authored-candidate-validation-test.host.json",
        ).forEach { name ->
            Files.deleteIfExists(compilerAuthoredOutputRoot.resolve(name))
        }

        val rerunResult = GradleRunner.create()
            .withProjectDir(projectDir.toFile())
            .withPluginClasspath()
            .withArguments("validateCompileKotlinWinRTAuthoredCandidates", "--stacktrace")
            .forwardOutput()
            .build()

        assertEquals(TaskOutcome.SUCCESS, rerunResult.task(":compileKotlin")?.outcome)
        listOf(
            "authored-metadata.tsv",
            "kotlin-winrt-authored-candidate-validation-test.winmd",
            "kotlin-winrt-authored-candidate-validation-test.host.json",
        ).forEach { name ->
            assertTrue(
                "Expected compiler-authored support artifact to be restored: $name",
                Files.isRegularFile(compilerAuthoredOutputRoot.resolve(name)),
            )
        }
    }

    @Test
    fun authored_candidate_validation_gates_jvm_artifact_lifecycle_tasks_without_identity_cycle() {
        val project = ProjectBuilder.builder().build()

        project.pluginManager.apply("org.jetbrains.kotlin.jvm")
        project.pluginManager.apply(KotlinWindowsToolkitPlugin::class.java)

        val validationTaskName = "validateCompileKotlinWinRTAuthoredCandidates"
        listOf(
            "classes",
            "jar",
            "assemble",
            "processResources",
            "check",
        ).forEach { taskName ->
            val task = project.tasks.named(taskName).get()
            val dependencies = task.taskDependencies.getDependencies(task).map { it.name }
            assertTrue(
                "$taskName must depend on $validationTaskName",
                validationTaskName in dependencies,
            )
        }
        val identityTask = project.tasks.named("generateWinRTIdentity").get()
        val identityDependencies = declaredTaskDependencyNames(identityTask)
        assertFalse(
            "generateWinRTIdentity must not depend on authored validation or it can create library forwarding cycles: $identityDependencies",
            validationTaskName in identityDependencies,
        )
    }

    @Test
    fun compiler_authored_type_details_load_dependency_authored_metadata_records() {
        val project = ProjectBuilder.builder().build()
        val root = project.layout.buildDirectory.dir("compiler-authored-details").get().asFile.toPath()
        val dependencyWinmd = root.resolve("DependencyComponent.winmd")
        WinRTPortableExecutableMetadataWriter.writeProjectionFixtureWinmd(
            assemblyName = "DependencyComponent",
            interfaces = listOf(
                WinRTPortableExecutableInterfaceDescriptor(
                    interfaceName = "Dependency.Component.IWidget",
                    iid = "22222222-3333-4444-5555-666666666666",
                ),
            ),
            outputFile = dependencyWinmd,
        )
        val dependencyIdentity = root.resolve("dependency/kotlin-winrt.json")
        Files.createDirectories(dependencyIdentity.parent)
        Files.writeString(
            dependencyIdentity,
            """{"schemaVersion":1,"projectionShapeVersion":$CURRENT_PROJECTION_SHAPE_VERSION,"projectionRuntimeAbiVersion":${io.github.composefluent.winrt.runtime.WINRT_PROJECTION_RUNTIME_ABI_VERSION},"projectionCompilerProtocolVersion":$WINRT_PROJECTION_COMPILER_PROTOCOL_VERSION,"projectionOwner":"test:dependency","projectionOwnerVersion":"1.0","authoredMetadataRecords":[{"fileName":"DependencyComponent.winmd","contentBase64":"${Base64.getEncoder().encodeToString(Files.readAllBytes(dependencyWinmd))}"}]}""",
        )
        val candidates = root.resolve("compiler-candidates.tsv")
        KotlinWinRTAuthoringCandidateFile.write(
            candidates,
            listOf(
                KotlinWinRTAuthoredTypeCandidate(
                    packageName = "sample",
                    className = "AuthoredWidget",
                    sourceTypeName = "sample.AuthoredWidget",
                    winRTBaseClassName = null,
                    winRTInterfaceNames = listOf("Dependency.Component.IWidget"),
                    overridableInterfaceNames = emptyList(),
                    isPublic = true,
                ),
            ),
        )

        val task = project.tasks.register(
            "generateCompilerAuthoredTypeDetailsUnderTest",
            GenerateWinRTCompilerAuthoredTypeDetailsTask::class.java,
        ) { registeredTask ->
            registeredTask.outputDirectory.set(project.layout.buildDirectory.dir("compiler-authored-details-output"))
            registeredTask.legacyOutputDirectories.from(project.files())
            registeredTask.compilerCandidates.from(candidates)
            registeredTask.metadataInputs.set(emptyList())
            registeredTask.metadataInputFiles.from(project.files())
            registeredTask.dependencyIdentityFiles.from(dependencyIdentity.toFile())
            registeredTask.includeNamespaces.set(emptyList())
            registeredTask.includeTypes.set(emptyList())
            registeredTask.excludeNamespaces.set(emptyList())
            registeredTask.excludeTypes.set(emptyList())
            registeredTask.windowsSdkDeclared.set(false)
            registeredTask.includeWindowsSdkExtensions.set(false)
            registeredTask.generateWindowsSdkProjection.set(false)
            registeredTask.nugetPackages.set(emptyList())
            registeredTask.authoringAssemblyName.set("Sample")
        }.get()

        task.generate()

        val details = task.outputDirectory.get().asFile.toPath()
            .resolve("sample/WinRT_AuthoredWidget_TypeDetails.kt")
        assertTrue(Files.isRegularFile(details))
        assertTrue(Files.readString(details).contains("22222222-3333-4444-5555-666666666666"))
    }

    @Test
    fun compiler_authored_type_details_uses_projection_registrar_interface_iid() {
        val root = Files.createTempDirectory("kotlin-winrt-compiler-authored-details-registrar-iid-")
        val registrar = root.resolve("projection-registrar.tsv")
        Files.writeString(
            registrar,
            """
            kotlinClassName	projectedTypeName	kind	baseTypeName	metadataClassName	interfaceIid	guidSignature
            sample.IWidget	Sample.IWidget	Interface			33333333-4444-5555-6666-777777777777	{33333333-4444-5555-6666-777777777777}
            """.trimIndent() + "\n",
        )
        val candidate = KotlinWinRTAuthoredTypeCandidate(
            packageName = "sample",
            className = "AuthoredWidget",
            sourceTypeName = "sample.AuthoredWidget",
            winRTBaseClassName = null,
            winRTInterfaceNames = listOf("Sample.IWidget"),
            overridableInterfaceNames = emptyList(),
            isPublic = true,
        )
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample",
                            name = "IWidget",
                            kind = WinRTTypeKind.Interface,
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "GetName",
                                    returnTypeName = "String",
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        ).withProjectionRegistrarInterfaceIids(
            readProjectionRegistrarInterfaceIids(listOf(registrar.toFile())),
        )
        val output = root.resolve("details")

        KotlinWinRTAuthoringTypeDetailsRenderer.renderTo(
            candidates = listOf(candidate),
            metadataModel = model,
            outputDirectory = output,
            assemblyName = "Sample",
        )

        val details = output.resolve("sample/WinRT_AuthoredWidget_TypeDetails.kt")
        assertTrue(Files.isRegularFile(details))
        assertTrue(Files.readString(details).contains("33333333-4444-5555-6666-777777777777"))
    }

    @Test
    fun authored_candidate_validation_is_registered_only_for_winui_native_targets() {
        val project = ProjectBuilder.builder().build()

        project.pluginManager.apply("org.jetbrains.kotlin.multiplatform")
        project.pluginManager.apply(KotlinWindowsToolkitPlugin::class.java)
        project.extensions.configure(KotlinMultiplatformExtension::class.java) { kotlin ->
            kotlin.mingwX64("winuiMingw")
            kotlin.linuxX64("linux")
        }

        val taskNames = project.tasks.names
        assertTrue("validateCompileKotlinWinuiMingwWinRTAuthoredCandidates" in taskNames)
        assertTrue("validateCompileKotlinWinuiMingwWinRTNativeAuthoringExports" in taskNames)
        assertFalse("validateCompileKotlinLinuxWinRTAuthoredCandidates" in taskNames)
        assertFalse("validateCompileKotlinLinuxWinRTNativeAuthoringExports" in taskNames)
    }

    @Test
    fun authoring_target_artifact_name_uses_configured_jar_archive_name_consistently() {
        val project = ProjectBuilder.builder().build()

        project.pluginManager.apply("org.jetbrains.kotlin.jvm")
        project.pluginManager.apply(KotlinWindowsToolkitPlugin::class.java)
        project.extensions.getByType(BasePluginExtension::class.java).archivesName.set("custom-projection")

        val generateTask = project.tasks.named(
            "generateWinRTProjections",
            GenerateWinRTProjectionsTask::class.java,
        ).get()
        val compileTask = project.tasks.named("compileKotlin", KotlinJvmCompile::class.java).get()
        val compilerArgs = compileTask.compilerOptions.freeCompilerArgs.get()

        assertEquals("custom-projection.jar", generateTask.authoringTargetArtifactName.get())
        assertTrue(
            compilerArgs.joinToString(separator = "\n"),
            compilerArgs.any { arg ->
                arg == "plugin:io.github.composefluent.winrt.compiler:" +
                    "authoringTargetArtifactName=custom-projection.jar"
            },
        )
    }

    @Test
    fun authored_candidate_validation_allows_generated_authored_candidates_without_interfaces() {
        val projectDir = Files.createTempDirectory("kotlin-winrt-authored-candidate-mismatch-test-")
        val runtimeJar = runtimeJarPath().toString().replace("\\", "/")
        writeMinimalGradleFixture(projectDir, "kotlin-winrt-authored-candidate-mismatch-test")
        writeGradleFile(
            projectDir.resolve("build.gradle"),
            """
            plugins {
                id "org.jetbrains.kotlin.jvm" version "${KotlinWinRTCompilerVersions.default}"
                id "io.github.compose-fluent.windows-toolkit"
            }

            dependencies {
                implementation files("$runtimeJar", "${runtimeContractsJarPath()}")
            }

            windows {
                packageReferences {
                    windowsSdk(null, false, true)
                    type "Windows.Foundation.IStringable"
                }
            }

            def writeGeneratedAuthoredCandidate = tasks.register("writeGeneratedAuthoredCandidate") {
                dependsOn("generateWinRTProjections")
                def outputFile = layout.projectDirectory.file(
                    "src/main/kotlin/sample/LateStringableThing.kt",
                )
                outputs.file(outputFile)
                doLast {
                    def target = outputFile.asFile
                    target.parentFile.mkdirs()
                    target.text = ${"'''"}
                    package sample

                    import io.github.composefluent.winrt.runtime.WinRTAuthoredRuntimeClass

                    @WinRTAuthoredRuntimeClass
                    internal class LateStringableThing
                    ${"'''"}.stripIndent().trim()
                }
            }

            tasks.named("compileKotlin") {
                dependsOn writeGeneratedAuthoredCandidate
            }
            """.trimIndent(),
        )
        writeGradleFile(
            projectDir.resolve("src/main/kotlin/sample/PlainSource.kt"),
            """
            package sample

            internal object PlainSource
            """.trimIndent(),
        )

        val result = GradleRunner.create()
            .withProjectDir(projectDir.toFile())
            .withPluginClasspath()
            .withArguments("validateCompileKotlinWinRTAuthoredCandidates", "--stacktrace")
            .forwardOutput()
            .build()

        assertEquals(TaskOutcome.SUCCESS, result.task(":generateWinRTProjections")?.outcome)
        assertEquals(TaskOutcome.SUCCESS, result.task(":compileKotlin")?.outcome)
        assertEquals(TaskOutcome.SUCCESS, result.task(":validateCompileKotlinWinRTAuthoredCandidates")?.outcome)
    }

    @Test
    fun authored_candidate_validation_allows_no_source_jvm_compile() {
        val projectDir = Files.createTempDirectory("kotlin-winrt-authored-candidate-no-source-test-")
        writeMinimalGradleFixture(projectDir, "kotlin-winrt-authored-candidate-no-source-test")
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
            .withArguments("check", "--stacktrace")
            .forwardOutput()
            .build()

        assertEquals(TaskOutcome.SUCCESS, result.task(":generateWinRTProjections")?.outcome)
        assertEquals(TaskOutcome.SUCCESS, result.task(":compileKotlin")?.outcome)
        assertEquals(TaskOutcome.SUCCESS, result.task(":validateCompileKotlinWinRTAuthoredCandidates")?.outcome)
        val compilerCandidates = projectDir.resolve("build/classes/kotlin/main/kotlin-winrt/authored-candidates.tsv")
        assertTrue(Files.isRegularFile(compilerCandidates))
        assertEquals("", Files.readString(compilerCandidates))
        assertEquals(null, result.task(":validateCompileTestKotlinWinRTAuthoredCandidates"))
        assertEquals(TaskOutcome.SUCCESS, result.task(":check")?.outcome)
    }

    @Test
    fun compiler_plugin_rejects_nested_authored_runtime_classes() {
        assertCompilerPluginRejectsGeneratedAuthoredSource(
            sourceFile = "src/commonMain/kotlin/sample/Container.kt",
            sourceText = """
                package sample

                import io.github.composefluent.winrt.runtime.WinRTAuthoredRuntimeClass

                class Container {
                    @WinRTAuthoredRuntimeClass(interfaceNames = ["windows.foundation.IStringable"])
                    class NestedStringableThing
                }
            """.trimIndent(),
            expectedDiagnostic = "nested authored runtime classes are not supported",
        )
    }

    @Test
    fun compiler_plugin_rejects_generic_authored_runtime_classes() {
        assertCompilerPluginRejectsGeneratedAuthoredSource(
            sourceFile = "src/commonMain/kotlin/sample/GenericStringableThing.kt",
            sourceText = """
                package sample

                import io.github.composefluent.winrt.runtime.WinRTAuthoredRuntimeClass

                @WinRTAuthoredRuntimeClass(interfaceNames = ["windows.foundation.IStringable"])
                class GenericStringableThing<T>
            """.trimIndent(),
            expectedDiagnostic = "must not be generic",
        )
    }

    @Test
    fun compiler_plugin_rejects_non_class_authored_runtime_classes() {
        assertCompilerPluginRejectsGeneratedAuthoredSource(
            sourceFile = "src/commonMain/kotlin/sample/StringableContract.kt",
            sourceText = """
                package sample

                import io.github.composefluent.winrt.runtime.WinRTAuthoredRuntimeClass

                @WinRTAuthoredRuntimeClass(interfaceNames = ["windows.foundation.IStringable"])
                interface StringableContract
            """.trimIndent(),
            expectedDiagnostic = "must be a concrete Kotlin class",
        )
    }

    @Test
    fun compiler_plugin_rejects_authored_annotation_metadata_kind_mismatches() {
        assertCompilerPluginRejectsGeneratedAuthoredSource(
            sourceFile = "src/commonMain/kotlin/sample/StringableThing.kt",
            sourceText = """
                package sample

                import io.github.composefluent.winrt.runtime.WinRTAuthoredRuntimeClass

                @WinRTAuthoredRuntimeClass(
                    baseClassName = "windows.foundation.IStringable",
                    interfaceNames = ["windows.foundation.IStringable"],
                )
                class StringableThing
            """.trimIndent(),
            expectedDiagnostic = "annotation baseClassName must reference a WinRT runtime class",
        )
    }

    @Test
    fun compiler_plugin_rejects_public_authored_runtime_classes_without_default_constructor() {
        assertCompilerPluginRejectsGeneratedAuthoredSource(
            sourceFile = "src/commonMain/kotlin/sample/StringableThing.kt",
            sourceText = """
                package sample

                import io.github.composefluent.winrt.runtime.WinRTAuthoredRuntimeClass

                @WinRTAuthoredRuntimeClass(interfaceNames = ["windows.foundation.IStringable"])
                class StringableThing(private val value: String)
            """.trimIndent(),
            expectedDiagnostic = "must declare an accessible zero-argument constructor for default activation",
        )
    }

    @Test
    fun compiler_plugin_rejects_authored_runtime_constructors_with_same_arity() {
        assertCompilerPluginRejectsGeneratedAuthoredSource(
            sourceFile = "src/commonMain/kotlin/sample/AmbiguousConstructorThing.kt",
            sourceText = """
                package sample

                import io.github.composefluent.winrt.runtime.WinRTAuthoredRuntimeClass

                @WinRTAuthoredRuntimeClass(interfaceNames = ["windows.foundation.IStringable"])
                class AmbiguousConstructorThing {
                    constructor()
                    constructor(value: String)
                    constructor(value: Int)
                }
            """.trimIndent(),
            expectedDiagnostic = "must not declare multiple public constructors with 1 parameter",
        )
    }

    @Test
    fun compiler_plugin_rejects_unsealed_authored_runtime_classes() {
        assertCompilerPluginRejectsGeneratedAuthoredSource(
            sourceFile = "src/commonMain/kotlin/sample/OpenStringableThing.kt",
            sourceText = """
                package sample

                import io.github.composefluent.winrt.runtime.WinRTAuthoredRuntimeClass

                @WinRTAuthoredRuntimeClass(interfaceNames = ["windows.foundation.IStringable"])
                open class OpenStringableThing
            """.trimIndent(),
            expectedDiagnostic = "must be final",
        )
    }

    @Test
    fun compiler_plugin_rejects_jagged_array_authored_runtime_members() {
        assertCompilerPluginRejectsGeneratedAuthoredSource(
            sourceFile = "src/commonMain/kotlin/sample/JaggedArrayThing.kt",
            sourceText = """
                package sample

                import io.github.composefluent.winrt.runtime.WinRTAuthoredRuntimeClass

                @WinRTAuthoredRuntimeClass(interfaceNames = ["windows.foundation.IStringable"])
                class JaggedArrayThing {
                    fun values(): Array<Array<String>> = emptyArray()
                }
            """.trimIndent(),
            expectedDiagnostic = "must not expose jagged arrays",
        )
    }

    @Test
    fun compiler_plugin_rejects_exception_authored_runtime_members() {
        assertCompilerPluginRejectsGeneratedAuthoredSource(
            sourceFile = "src/commonMain/kotlin/sample/ExceptionThing.kt",
            sourceText = """
                package sample

                import io.github.composefluent.winrt.runtime.WinRTAuthoredRuntimeClass

                @WinRTAuthoredRuntimeClass(interfaceNames = ["windows.foundation.IStringable"])
                class ExceptionThing {
                    fun lastFailure(): Throwable = RuntimeException("failed")
                }
            """.trimIndent(),
            expectedDiagnostic = "must not expose unsupported type kotlin.Throwable",
        )
    }

    @Test
    fun compiler_plugin_rejects_nothing_authored_runtime_members() {
        assertCompilerPluginRejectsGeneratedAuthoredSource(
            sourceFile = "src/commonMain/kotlin/sample/NothingThing.kt",
            sourceText = """
                package sample

                import io.github.composefluent.winrt.runtime.WinRTAuthoredRuntimeClass

                @WinRTAuthoredRuntimeClass(interfaceNames = ["windows.foundation.IStringable"])
                class NothingThing {
                    fun impossible(): Nothing = error("no value")
                }
            """.trimIndent(),
            expectedDiagnostic = "must not expose unsupported type kotlin.Nothing",
        )
    }

    @Test
    fun compiler_plugin_rejects_unit_authored_runtime_parameters() {
        assertCompilerPluginRejectsGeneratedAuthoredSource(
            sourceFile = "src/commonMain/kotlin/sample/UnitParameterThing.kt",
            sourceText = """
                package sample

                import io.github.composefluent.winrt.runtime.WinRTAuthoredRuntimeClass

                @WinRTAuthoredRuntimeClass(interfaceNames = ["windows.foundation.IStringable"])
                class UnitParameterThing {
                    fun accept(value: Unit) = Unit
                }
            """.trimIndent(),
            expectedDiagnostic = "Unit is only valid as a void return",
        )
    }

    @Test
    fun compiler_plugin_rejects_suspend_authored_runtime_members() {
        assertCompilerPluginRejectsGeneratedAuthoredSource(
            sourceFile = "src/commonMain/kotlin/sample/SuspendThing.kt",
            sourceText = """
                package sample

                import io.github.composefluent.winrt.runtime.WinRTAuthoredRuntimeClass

                @WinRTAuthoredRuntimeClass(interfaceNames = ["windows.foundation.IStringable"])
                class SuspendThing {
                    suspend fun load(): String = "value"
                }
            """.trimIndent(),
            expectedDiagnostic = "must not be suspend",
        )
    }

    @Test
    fun compiler_plugin_rejects_authored_runtime_member_retval_parameters() {
        assertCompilerPluginRejectsGeneratedAuthoredSource(
            sourceFile = "src/commonMain/kotlin/sample/RetvalThing.kt",
            sourceText = """
                package sample

                import io.github.composefluent.winrt.runtime.WinRTAuthoredRuntimeClass

                @WinRTAuthoredRuntimeClass(interfaceNames = ["windows.foundation.IStringable"])
                class RetvalThing {
                    fun load(__retval: String): String = __retval
                }
            """.trimIndent(),
            expectedDiagnostic = "must not use the generated return-value parameter name",
        )
    }

    @Test
    fun compiler_plugin_rejects_authored_runtime_operator_members() {
        assertCompilerPluginRejectsGeneratedAuthoredSource(
            sourceFile = "src/commonMain/kotlin/sample/OperatorThing.kt",
            sourceText = """
                package sample

                import io.github.composefluent.winrt.runtime.WinRTAuthoredRuntimeClass

                @WinRTAuthoredRuntimeClass(interfaceNames = ["windows.foundation.IStringable"])
                class OperatorThing {
                    operator fun plus(value: String): String = value
                }
            """.trimIndent(),
            expectedDiagnostic = "must not overload Kotlin operators",
        )
    }

    @Test
    fun compiler_plugin_rejects_authored_runtime_overloaded_members() {
        assertCompilerPluginRejectsGeneratedAuthoredSource(
            sourceFile = "src/commonMain/kotlin/sample/OverloadedThing.kt",
            sourceText = """
                package sample

                import io.github.composefluent.winrt.runtime.WinRTAuthoredRuntimeClass

                @WinRTAuthoredRuntimeClass(interfaceNames = ["windows.foundation.IStringable"])
                class OverloadedThing {
                    fun load(value: String): String = value
                    fun load(value: Int): String = value.toString()
                }
            """.trimIndent(),
            expectedDiagnostic = "must not be overloaded until DefaultOverload metadata is supported",
        )
    }

    @Test
    fun compiler_plugin_rejects_generic_authored_runtime_members() {
        assertCompilerPluginRejectsGeneratedAuthoredSource(
            sourceFile = "src/commonMain/kotlin/sample/GenericMemberThing.kt",
            sourceText = """
                package sample

                import io.github.composefluent.winrt.runtime.WinRTAuthoredRuntimeClass

                @WinRTAuthoredRuntimeClass(interfaceNames = ["windows.foundation.IStringable"])
                class GenericMemberThing {
                    fun <T> echo(value: T): T = value
                }
            """.trimIndent(),
            expectedDiagnostic = "sample.GenericMemberThing.echo must not be generic",
        )
    }

    @Test
    fun compiler_plugin_rejects_vararg_authored_runtime_parameters() {
        assertCompilerPluginRejectsGeneratedAuthoredSource(
            sourceFile = "src/commonMain/kotlin/sample/VarargThing.kt",
            sourceText = """
                package sample

                import io.github.composefluent.winrt.runtime.WinRTAuthoredRuntimeClass

                @WinRTAuthoredRuntimeClass(interfaceNames = ["windows.foundation.IStringable"])
                class VarargThing {
                    fun join(vararg values: String): String = values.joinToString()
                }
            """.trimIndent(),
            expectedDiagnostic = "parameter 'values' must not be vararg",
        )
    }

    @Test
    fun compiler_plugin_rejects_default_value_authored_runtime_parameters() {
        assertCompilerPluginRejectsGeneratedAuthoredSource(
            sourceFile = "src/commonMain/kotlin/sample/DefaultParameterThing.kt",
            sourceText = """
                package sample

                import io.github.composefluent.winrt.runtime.WinRTAuthoredRuntimeClass

                @WinRTAuthoredRuntimeClass(interfaceNames = ["windows.foundation.IStringable"])
                class DefaultParameterThing {
                    fun greet(value: String = "hello"): String = value
                }
            """.trimIndent(),
            expectedDiagnostic = "parameter 'value' must not declare a Kotlin default value",
        )
    }

    @Test
    fun compiler_plugin_rejects_function_type_authored_runtime_members() {
        assertCompilerPluginRejectsGeneratedAuthoredSource(
            sourceFile = "src/commonMain/kotlin/sample/FunctionTypeThing.kt",
            sourceText = """
                package sample

                import io.github.composefluent.winrt.runtime.WinRTAuthoredRuntimeClass

                @WinRTAuthoredRuntimeClass(interfaceNames = ["windows.foundation.IStringable"])
                class FunctionTypeThing {
                    fun register(callback: (String) -> Unit) = callback("value")
                }
            """.trimIndent(),
            expectedDiagnostic = "must not expose Kotlin function type kotlin.Function1",
        )
    }

    @Test
    fun compiler_plugin_rejects_unsupported_generic_argument_authored_runtime_members() {
        assertCompilerPluginRejectsGeneratedAuthoredSource(
            sourceFile = "src/commonMain/kotlin/sample/GenericArgumentThing.kt",
            sourceText = """
                package sample

                import io.github.composefluent.winrt.runtime.WinRTAuthoredRuntimeClass

                @WinRTAuthoredRuntimeClass(interfaceNames = ["windows.foundation.IStringable"])
                class GenericArgumentThing {
                    fun failures(): List<Throwable> = emptyList()
                }
            """.trimIndent(),
            expectedDiagnostic = "return type generic argument must not expose unsupported type kotlin.Throwable",
        )
    }

    @Test
    fun compiler_plugin_warns_on_authored_runtime_class_casts() {
        val projectDir = Files.createTempDirectory("kotlin-winrt-kmp-runtime-class-cast-test-")
        val runtimeJar = runtimeJarPath().toString().replace("\\", "/")
        writeMinimalGradleFixture(projectDir, "kotlin-winrt-kmp-runtime-class-cast-test")
        writeGradleFile(
            projectDir.resolve("build.gradle"),
            """
            plugins {
                id "org.jetbrains.kotlin.multiplatform" version "${KotlinWinRTCompilerVersions.default}"
                id "io.github.compose-fluent.windows-toolkit"
            }

            kotlin {
                jvm("winuiJvm")
                sourceSets {
                    commonMain {
                        dependencies {
                            implementation files("$runtimeJar", "${runtimeContractsJarPath()}")
                        }
                    }
                }
            }

            windows {
                packageReferences {
                    windowsSdk(null, false, true)
                    type "Windows.Foundation.IStringable"
                }
            }

            def writeRuntimeClassCastProbe = tasks.register("writeRuntimeClassCastProbe") {
                def outputFile = layout.projectDirectory.file("src/commonMain/kotlin/sample/StringableThing.kt")
                outputs.file(outputFile)
                doLast {
                    def target = outputFile.asFile
                    target.parentFile.mkdirs()
                    target.text = ${"'''"}
                    package sample

                    import io.github.composefluent.winrt.runtime.WinRTAuthoredRuntimeClass

                    @WinRTAuthoredRuntimeClass(interfaceNames = ["windows.foundation.IStringable"])
                    class StringableThing

                    fun castStringableThing(value: Any): StringableThing = value as StringableThing
                    ${"'''"}.stripIndent().trim()
                }
            }

            tasks.named("generateWinRTAuthoringCandidates") {
                dependsOn writeRuntimeClassCastProbe
            }
            """.trimIndent(),
        )

        val result = GradleRunner.create()
            .withProjectDir(projectDir.toFile())
            .withPluginClasspath()
            .withArguments("compileKotlinWinuiJvm", "--stacktrace")
            .forwardOutput()
            .build()

        assertEquals(TaskOutcome.SUCCESS, result.task(":generateWinRTProjections")?.outcome)
        assertEquals(TaskOutcome.SUCCESS, result.task(":compileKotlinWinuiJvm")?.outcome)
        assertTrue(result.output.contains("WinRT runtime class cast to sample.StringableThing is not projection-safe"))
    }

    @Test
    fun compiler_plugin_rejects_projection_call_sites_without_a_slot() {
        assertCompilerPluginRejectsGeneratedAuthoredSource(
            sourceFile = "src/commonMain/kotlin/sample/MalformedProjectionCallSite.kt",
            sourceText = """
                package sample
                import io.github.composefluent.winrt.runtime.*
                @WinRTProjectionCallSite
                fun malformedProjectionCallSite(reference: ComObjectReference): Int = TODO()
            """.trimIndent(),
            expectedDiagnostic = "must declare a receiver and vtable slot",
            includeWindowsSdkProjection = false,
        )
    }

    @Test
    fun compiler_plugin_rejects_projection_call_site_signature_mismatches() {
        assertCompilerPluginRejectsGeneratedAuthoredSource(
            sourceFile = "src/commonMain/kotlin/sample/MismatchedProjectionCallSite.kt",
            sourceText = """
                package sample
                import io.github.composefluent.winrt.runtime.*
                @WinRTProjectionCallSite
                fun mismatchedProjectionCallSite(reference: ComObjectReference, slot: String): Int = TODO()
            """.trimIndent(),
            expectedDiagnostic = "must use Int as its vtable-slot parameter",
            includeWindowsSdkProjection = false,
        )
    }

    @Test
    fun compiler_plugin_rejects_caller_owned_results_without_a_declared_contract() {
        assertCompilerPluginRejectsGeneratedAuthoredSource(
            sourceFile = "src/commonMain/kotlin/sample/MissingResultContractProjectionCallSite.kt",
            sourceText = """
                package sample
                import io.github.composefluent.winrt.runtime.*
                data class UndeclaredResult(val value: Int)
                @WinRTProjectionCallSite(result = WinRTCallSiteResultKind.CALLER_OWNED)
                fun missingResultContractProjectionCallSite(reference: ComObjectReference, slot: Int): UndeclaredResult = TODO()
            """.trimIndent(),
            expectedDiagnostic = "caller-owned result sample.UndeclaredResult is not marked",
            includeWindowsSdkProjection = false,
        )
    }

    @Test
    fun compiler_plugin_rejects_struct_call_sites_without_abi_codecs() {
        assertCompilerPluginRejectsGeneratedAuthoredSource(
            sourceFile = "src/commonMain/kotlin/sample/MissingStructCodecProjectionCallSite.kt",
            sourceText = """
                package sample
                import io.github.composefluent.winrt.runtime.*
                @WinRTProjectionAbiType(name = "sample.SampleStruct", kind = WinRTProjectionAbiTypeKind.STRUCT, size = 16, alignment = 8)
                data class SampleStruct(val first: Long, val second: Long)
                @WinRTProjectionCallSite
                fun missingStructCodecProjectionCallSite(reference: ComObjectReference, slot: Int): SampleStruct = TODO()
            """.trimIndent(),
            expectedDiagnostic = "sample.SampleStruct has no typed ABI codecs",
            includeWindowsSdkProjection = false,
        )
    }

    @Test
    fun plugin_lowers_projection_intrinsics_in_multiplatform_jvm_common_sources() {
        val projectDir = Files.createTempDirectory("kotlin-winrt-kmp-intrinsic-lowering-test-")
        val runtimeJar = runtimeJarPath().toString().replace("\\", "/")
        writeMinimalGradleFixture(projectDir, "kotlin-winrt-kmp-intrinsic-lowering-test")
        writeGradleFile(
            projectDir.resolve("build.gradle"),
            """
            plugins {
                id "org.jetbrains.kotlin.multiplatform" version "${KotlinWinRTCompilerVersions.default}"
            }

            apply plugin: "io.github.compose-fluent.windows-toolkit"

            kotlin {
                jvm("winuiJvm")
                sourceSets {
                    commonMain {
                        dependencies {
                            implementation files("$runtimeJar", "${runtimeContractsJarPath()}")
                        }
                    }
                }
            }

            windows {
                packageReferences {
                    windowsSdk(null, false, true)
                    type "Windows.Foundation.IStringable"
                    type "Windows.Foundation.Point"
                    type "Windows.Foundation.Rect"
                }
            }

            def writeIntrinsicProbe = tasks.register("writeIntrinsicProbe") {
                dependsOn("generateWinRTProjections")
                def outputFile = layout.buildDirectory.file("generated/kotlin-winrt/src/winuiMain/kotlin/sample/IntrinsicProbe.kt")
                outputs.file(outputFile)
                doLast {
                    def target = outputFile.get().asFile
                    target.parentFile.mkdirs()
                    target.text = ${"'''"}
                    package sample

                    import io.github.composefluent.winrt.runtime.ComObjectReference
                    import io.github.composefluent.winrt.runtime.RawAddress
                    import io.github.composefluent.winrt.runtime.WinRTProjectionCallSite
                    import io.github.composefluent.winrt.runtime.WinRTProjectionParameter
                    import io.github.composefluent.winrt.runtime.WinRTProjectionIntrinsic
                    import io.github.composefluent.winrt.runtime.WinRTProjectionSupportIntrinsic
                    import windows.foundation.Point
                    import windows.foundation.Rect

                    object IntrinsicProbe {
                        @WinRTProjectionCallSite
                        fun call(reference: ComObjectReference, slot: Int, value: RawAddress) {
                            TODO()
                        }

                        @WinRTProjectionCallSite
                        fun scalarWithStruct(reference: ComObjectReference, slot: Int, value: Point): Int =
                            TODO()

                        @WinRTProjectionCallSite
                        fun rawAddressScalar(reference: ComObjectReference, slot: Int): RawAddress =
                            TODO()

                        @WinRTProjectionCallSite
                        fun int16Scalar(reference: ComObjectReference, slot: Int): Short =
                            TODO()

                        @WinRTProjectionCallSite
                        fun stringScalar(reference: ComObjectReference, slot: Int): String =
                            TODO()

                        @WinRTProjectionCallSite
                        fun scalarWithUInt32(
                            reference: ComObjectReference,
                            slot: Int,
                            @WinRTProjectionParameter(abiType = "kotlin.UInt") value: UInt,
                        ): Double =
                            TODO()

                        @WinRTProjectionCallSite
                        fun stringWithString(reference: ComObjectReference, slot: Int, value: String): String =
                            TODO()

                        @WinRTProjectionCallSite
                        fun booleanWithStruct(reference: ComObjectReference, slot: Int, value: Point): Boolean =
                            TODO()

                        @WinRTProjectionCallSite
                        fun unitWithLargeStruct(reference: ComObjectReference, slot: Int, value: Rect) {
                            TODO()
                        }

                        fun support() {
                            WinRTProjectionSupportIntrinsic.ensureInitialized()
                        }
                    }

                    object RuntimeOwnedIntrinsicProbe {
                        fun getInt32(reference: ComObjectReference): Int =
                            WinRTProjectionIntrinsic.getInt32(reference, 16)
                    }
                    ${"'''"}.stripIndent().trim()
                }
            }

            tasks.named("compileKotlinWinuiJvm") {
                dependsOn writeIntrinsicProbe
            }

            tasks.register("verifyLoweredIntrinsic") {
                dependsOn("compileKotlinWinuiJvm")
                doLast {
                    def classRoot = layout.buildDirectory.dir("classes/kotlin/winuiJvm/main").get().asFile
                    def classFile = new File(classRoot, "sample/IntrinsicProbe.class")
                    def contents = new String(classFile.bytes, "ISO-8859-1")
                    if (contents.contains("WinRTProjectionIntrinsic")) {
                        throw new GradleException("KMP JVM class still contains WinRTProjectionIntrinsic fallback")
                    }
                    if (contents.contains("WinRTProjectionSupportIntrinsic")) {
                        throw new GradleException("KMP JVM class still contains WinRTProjectionSupportIntrinsic fallback")
                    }
                    if (!contents.contains("kotlinWinRTProjectionSupportInitialize_")) {
                        throw new GradleException("KMP JVM class did not lower projection support marker to compiler-generated initializer")
                    }
                    def classContents = []
                    classRoot.eachFileRecurse(groovy.io.FileType.FILES) {
                        if (it.name.endsWith(".class")) {
                            classContents << new String(it.bytes, "ISO-8859-1")
                        }
                    }
                    def allContents = classContents.join("\u0000")
                    if (!allContents.contains("WinRTJvmFfmDowncallHandles")) {
                        throw new GradleException("KMP JVM class did not lower projection intrinsic to JVM FFM")
                    }
                    if (!allContents.contains("kotlinWinRTExactHResultHandle_int32_address")) {
                        throw new GradleException("KMP JVM UInt32,Object intrinsic did not use an exact shared FFM handle")
                    }
                    if (!allContents.contains("kotlinWinRTExactHResultHandle_address_address")) {
                        throw new GradleException("KMP JVM String,Object intrinsic did not use an exact shared FFM handle")
                    }
                    if (!contents.contains("acquireNativeScalarScratchFrame")) {
                        throw new GradleException("KMP JVM scalar intrinsic did not acquire the reusable result frame")
                    }
                    if (!contents.contains("getPointer")) {
                        throw new GradleException("KMP JVM scalar intrinsic did not pass the result frame's native carrier directly")
                    }
                    if (!contents.contains("readInt16")) {
                        throw new GradleException("KMP JVM scalar intrinsic did not read the result through the typed frame carrier")
                    }
                    if (!contents.contains("readPointer")) {
                        throw new GradleException("KMP JVM HSTRING intrinsic did not read the result through the reusable frame")
                    }
                    if (!contents.contains("Point")) {
                        throw new GradleException("KMP JVM class did not preserve the compiled Point ABI shape")
                    }
                    if (!contents.contains("Rect")) {
                        throw new GradleException("KMP JVM class did not preserve the compiled Rect ABI shape")
                    }
                    if (allContents.contains("([Ljava/lang/Object;)Ljava/lang/Object;")) {
                        throw new GradleException("KMP JVM class lowered MethodHandle.invoke as a single Object[] vararg call")
                    }
                    if (!allContents.contains("invokeExact")) {
                        throw new GradleException("KMP JVM class did not lower the call site through an exact FFM invocation")
                    }
                    def runtimeOwnedClassFile = new File(classRoot, "sample/RuntimeOwnedIntrinsicProbe.class")
                    def runtimeOwnedContents = new String(runtimeOwnedClassFile.bytes, "ISO-8859-1")
                    // Runtime intrinsics publish their compiled inline ABI body. Kotlin's
                    // inliner must retain that implementation in a consuming compilation.
                    if (!runtimeOwnedContents.contains("kotlinWinRTAbiInvoke_") ||
                        !runtimeOwnedContents.contains("acquireNativeScalarScratchFrame")) {
                        throw new GradleException("KMP JVM runtime-owned call lost its compiled inline ABI body")
                    }
                    def hasSupportFallback = false
                    classRoot.eachFileRecurse(groovy.io.FileType.FILES) {
                        if (it.name.endsWith(".class") && new String(it.bytes, "ISO-8859-1").contains("WinRTProjectionSupportIntrinsic")) {
                            hasSupportFallback = true
                        }
                    }
                    if (hasSupportFallback) {
                        throw new GradleException("Compiled KMP JVM output still contains WinRTProjectionSupportIntrinsic fallback")
                    }
                }
            }
            """.trimIndent(),
        )

        val result = GradleRunner.create()
            .withProjectDir(projectDir.toFile())
            .withPluginClasspath()
            .withArguments("verifyLoweredIntrinsic", "--stacktrace")
            .forwardOutput()
            .build()

        assertEquals(TaskOutcome.SUCCESS, result.task(":compileKotlinWinuiJvm")?.outcome)
        assertEquals(TaskOutcome.SUCCESS, result.task(":verifyLoweredIntrinsic")?.outcome)
    }

    @Test
    fun plugin_validates_multiplatform_winrt_library_consumed_by_multiplatform_winapp_application() {
        val projectDir = Files.createTempDirectory("kotlin-winrt-kmp-library-app-test-")
        val nugetRoot = projectDir.resolve("nuget")
        writeWindowsAppSdkPackage(
            nugetRoot = nugetRoot,
            packageId = "Microsoft.WindowsAppSDK",
            version = "1.8.260416003",
            includeWinUIWinmd = true,
        )
        val runtimeJar = runtimeJarPath().toString().replace("\\", "/")
        val generatorWorkerSetup = """
            apply plugin: "io.github.compose-fluent.windows-toolkit"
        """.trimIndent()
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
            rootProject.name = "kotlin-winrt-kmp-library-app-test"
            include(":winrt-base-library")
            include(":winrt-library")
            include(":winrt-app")
            """.trimIndent(),
        )
        writeGradleFile(
            projectDir.resolve("gradle.properties"),
            """
            org.gradle.jvmargs=-Xmx512m -XX:CICompilerCount=1 -XX:TieredStopAtLevel=1 -Dfile.encoding=UTF-8
            org.gradle.daemon=false
            org.gradle.workers.max=1
            kotlin.compiler.execution.strategy=in-process
            """.trimIndent(),
        )
        writeGradleFile(
            projectDir.resolve("winrt-base-library/build.gradle"),
            """
            plugins {
                id "org.jetbrains.kotlin.multiplatform" version "${KotlinWinRTCompilerVersions.default}"
            }

            $generatorWorkerSetup

            windows {
                winAppCliExecutable.set "${writeWinAppRestoreFixture(nugetRoot).toString().replace("\\", "/")}"
                packageReferences {
                    restoreNuGetPackages.set true
                }
            }

            kotlin {
                jvm("winuiJvm")
                sourceSets {
                    commonMain {
                        dependencies {
                            implementation files("$runtimeJar", "${runtimeContractsJarPath()}")
                        }
                    }
                }
            }

            windows {
                winAppCliExecutable.set "${writeWinAppRestoreFixture(nugetRoot).toString().replace("\\", "/")}"
                packageReferences {
                    windowsSdk(null, false, true)
                    type "Windows.Foundation.IClosable"
                }
            }
            """.trimIndent(),
        )
        writeGradleFile(
            projectDir.resolve("winrt-library/build.gradle"),
            """
            plugins {
                id "org.jetbrains.kotlin.multiplatform" version "${KotlinWinRTCompilerVersions.default}"
            }

            $generatorWorkerSetup

            windows {
                winAppCliExecutable.set "${writeWinAppRestoreFixture(nugetRoot).toString().replace("\\", "/")}"
                packageReferences {
                    restoreNuGetPackages.set true
                }
            }

            kotlin {
                jvm("winuiJvm")
                sourceSets {
                    commonMain {
                        dependencies {
                            implementation files("$runtimeJar", "${runtimeContractsJarPath()}")
                            api project(":winrt-base-library")
                        }
                    }
                }
            }

            windows {
                winAppCliExecutable.set "${writeWinAppRestoreFixture(nugetRoot).toString().replace("\\", "/")}"
                packageReferences {
                    windowsSdk(null, false, true)
                    type "Windows.Foundation.Uri"
                }
            }

            tasks.named("generateWinRTReferenceProjections") {
                doLast {
                    def supportRoot = layout.buildDirectory.dir("generated/kotlin-winrt/reference/src/kotlin-winrt-support").get().asFile
                    new File(supportRoot, "xaml-component-resources.tsv").text = "runtimeClassName\nWinUI3Package.Shimmer_Resource\n"
                    new File(supportRoot, "compiler-support.tsv").append(
                        "xaml-component-resource\tio.github.composefluent.winrt.projections.support.WinUIXamlComponentResources\txaml-component-resources.tsv\t1\n"
                    )
                }
            }
            """.trimIndent(),
        )
        writeGradleFile(
            projectDir.resolve("winrt-app/build.gradle"),
            """
            plugins {
                id "org.jetbrains.kotlin.multiplatform" version "${KotlinWinRTCompilerVersions.default}"
            }

            $generatorWorkerSetup

            windows {
                winAppCliExecutable.set "${writeWinAppRestoreFixture(nugetRoot).toString().replace("\\", "/")}"
                packageReferences {
                    restoreNuGetPackages.set true
                }
            }

            kotlin {
                jvm("winuiJvm")
                sourceSets {
                    commonMain {
                        dependencies {
                            implementation files("$runtimeJar", "${runtimeContractsJarPath()}")
                            implementation project(":winrt-library")
                        }
                    }
                }
            }

            windows {
                winAppCliExecutable.set "${writeWinAppRestoreFixture(nugetRoot).toString().replace("\\", "/")}"
                application {
                    mainClass.set "app.MainKt"
                }
                packageReferences {
                    windowsSdk(null, false, true)
                    type "Windows.Foundation.IAsyncAction"
                    type "Microsoft.UI.Xaml.ResourceDictionary"
                    nugetPackage("Microsoft.WindowsAppSDK", "1.8.260416003") {
                        generateProjection = true
                    }
                }
            }

            def writeTransitiveSupportProbe = tasks.register("writeTransitiveSupportProbe") {
                dependsOn("generateWinRTProjections")
                def outputFile = layout.buildDirectory.file("generated/kotlin-winrt/src/winuiMain/kotlin/app/TransitiveSupportProbe.kt")
                outputs.file(outputFile)
                doLast {
                    def target = outputFile.get().asFile
                    target.parentFile.mkdirs()
                    target.text = ${"'''"}
                    package app

                    import io.github.composefluent.winrt.runtime.WinRTProjectionSupportIntrinsic

                    object TransitiveSupportProbe {
                        fun support() {
                            WinRTProjectionSupportIntrinsic.ensureInitialized()
                        }
                    }
                    ${"'''"}.stripIndent().trim()
                }
            }

            tasks.named("compileKotlinWinuiJvm") {
                dependsOn writeTransitiveSupportProbe
            }

            tasks.matching { it.name == "compileKotlinWinRTProjectionWinuiJvm" }.configureEach {
                source("projection-probe")
            }

            tasks.register("printApplicationIdentity") {
                dependsOn("generateWinAppIdentityWinuiJvmMain")
                doLast {
                    println(layout.buildDirectory.file(
                        "generated/kotlin-winrt/identity/variant-WinuiJvmMain/kotlin-winrt-application.json",
                    ).get().asFile.text)
                }
            }

            tasks.register("verifyTransitiveCompilerSupport") {
                // Business compilation only requires reference bytecode. This check also
                // inspects the packaged implementation and its incremental cleanup.
                dependsOn("compileKotlinWinuiJvm", "compileKotlinWinRTProjectionWinuiJvm")
                doLast {
                    def mergedProjectionRegistrar = layout.buildDirectory.file(
                        "generated/kotlin-winrt/compiler-support/merged/projection-registrar.tsv",
                    ).get().asFile.text
                    def mergedXamlResources = layout.buildDirectory.file(
                        "generated/kotlin-winrt/compiler-support/merged/xaml-component-resources.tsv",
                    ).get().asFile.text
                    def mergedXamlBootstrap = layout.buildDirectory.file(
                        "generated/kotlin-winrt/compiler-support/merged/io/github/composefluent/winrt/projections/support/WinUIXamlComponentResources.kt",
                    ).get().asFile.text
                    [
                        "Windows.Foundation.IClosable",
                        "Windows.Foundation.IUriRuntimeClass",
                        "Windows.Foundation.IAsyncAction",
                    ].each { typeName ->
                        if (!mergedProjectionRegistrar.contains(typeName)) {
                            throw new GradleException("Merged app compiler support is missing " + typeName)
                        }
                    }
                    if (!mergedXamlResources.contains("WinUI3Package.Shimmer_Resource")) {
                        throw new GradleException("Merged app compiler support is missing dependency XAML component resources.")
                    }
                    if (!mergedXamlBootstrap.contains("ActivationFactory.activateInstance(\"WinUI3Package.Shimmer_Resource\")")) {
                        throw new GradleException("Merged app compiler support did not generate dependency XAML component resource bootstrap.")
                    }

                    def classRoot = layout.buildDirectory.dir("classes/kotlin/winuiJvm/main").get().asFile
                    def classContents = [:]
                    classRoot.eachFileRecurse(groovy.io.FileType.FILES) { compiledClass ->
                        if (compiledClass.name.endsWith(".class")) {
                            classContents[compiledClass] = new String(compiledClass.bytes, "ISO-8859-1")
                        }
                    }
                    def probe = new File(classRoot, "app/TransitiveSupportProbe.class")
                    def probeContents = classContents[probe]
                    if (probeContents == null || probeContents.contains("WinRTProjectionSupportIntrinsic")) {
                        throw new GradleException("Transitive app probe still contains WinRTProjectionSupportIntrinsic fallback")
                    }
                    if (!probeContents.contains("kotlinWinRTProjectionSupportInitialize_")) {
                        throw new GradleException("Transitive app probe did not call the compiler-generated support initializer")
                    }
                    if (classContents.values().any { it.contains("WinRTProjectionSupportIntrinsic") }) {
                        throw new GradleException("Transitive app bytecode still contains WinRTProjectionSupportIntrinsic fallback")
                    }

                    def businessGeneratedInitializers = classContents.values().findAll { contents ->
                        contents.contains("kotlinWinRTProjectionSupportInitialize_") &&
                            contents.contains("registerGeneratedProjectionTypeIndex")
                    }
                    if (!businessGeneratedInitializers.isEmpty()) {
                        throw new GradleException("Business output must not embed the full projection support initializer")
                    }

                    def projectionClassRoot = layout.buildDirectory.dir(
                        "classes/kotlin-winrt/projection/compileKotlinWinuiJvm",
                    ).get().asFile
                    def projectionClassContents = [:]
                    projectionClassRoot.eachFileRecurse(groovy.io.FileType.FILES) { compiledClass ->
                        if (compiledClass.name.endsWith(".class")) {
                            projectionClassContents[compiledClass] = new String(compiledClass.bytes, "ISO-8859-1")
                        }
                    }
                    def generatedInitializers = projectionClassContents.values().findAll { contents ->
                        contents.contains("kotlinWinRTProjectionSupportInitialize_") &&
                            contents.contains("registerGeneratedProjectionTypeIndex")
                    }
                    if (generatedInitializers.size() != 1) {
                        throw new GradleException("Expected one compiler-generated projection support initializer method in the projection output")
                    }
                    def generatedInitializer = generatedInitializers[0]
                    [
                        "Windows.Foundation.IClosable",
                        "Windows.Foundation.IUriRuntimeClass",
                        "Windows.Foundation.IAsyncAction",
                    ].each { typeName ->
                        if (!generatedInitializer.contains(typeName)) {
                            throw new GradleException("Compiler-generated initializer did not include " + typeName)
                        }
                    }

                    def supportRoot = new File(
                        projectionClassRoot,
                        "io/github/composefluent/winrt/projections/support",
                    )
                    def projectionSupportArtifacts = []
                    supportRoot.eachFileRecurse(groovy.io.FileType.FILES) {
                        if (it.name.startsWith("WinRTProjectionSupport_") && it.name.endsWith(".class")) {
                            projectionSupportArtifacts.add(it)
                        }
                    }
                    if (projectionSupportArtifacts.isEmpty()) {
                        throw new GradleException("Expected at least one content-addressed projection support artifact, found " +
                            projectionSupportArtifacts.size())
                    }
                    if (new File(supportRoot, "WinRTProjectionSupport.class").exists()) {
                        throw new GradleException("Fixed projection support artifact must not be generated")
                    }
                    if (new File(supportRoot, "WinRTInterfaceProjectionRegistry.class").exists()) {
                        throw new GradleException("Legacy interface projection registry must not be generated")
                    }
                }
            }
            """.trimIndent(),
        )
        writeGradleFile(
            projectDir.resolve("winrt-app/src/commonMain/kotlin/app/Main.kt"),
            """
            package app

            fun main() {
            }
            """.trimIndent(),
        )
        // Like .cswinrt/src/Projections/Windows.UI.Xaml/Windows.UI.Xaml.csproj,
        // projection declarations and their module registration compile together.
        val projectionProbe = projectDir.resolve("winrt-app/projection-probe/ProjectionProbe.kt")
        writeGradleFile(
            projectionProbe,
            """
            package incrementalprobe

            import microsoft.ui.xaml.ResourceDictionary

            class ProjectionProbe {
                fun create() = ResourceDictionary()
            }
            """.trimIndent(),
        )
        val result = GradleRunner.create()
            .withProjectDir(projectDir.toFile())
            .withPluginClasspath()
            .withArguments(
                ":winrt-base-library:compileKotlinWinuiJvm",
                ":winrt-library:compileKotlinWinuiJvm",
                ":winrt-app:verifyTransitiveCompilerSupport",
                ":winrt-app:printApplicationIdentity",
                "--stacktrace",
            )
            .forwardOutput()
            .build()

        assertEquals(TaskOutcome.SUCCESS, result.task(":winrt-base-library:generateWinRTIdentity")?.outcome)
        assertEquals(TaskOutcome.SUCCESS, result.task(":winrt-base-library:compileKotlinWinuiJvm")?.outcome)
        assertEquals(TaskOutcome.SUCCESS, result.task(":winrt-library:generateWinRTIdentity")?.outcome)
        assertTrue(
            result.task(":winrt-library:compileKotlinWinuiJvm")?.outcome in
                setOf(TaskOutcome.SUCCESS, TaskOutcome.NO_SOURCE),
        )
        assertEquals(
            TaskOutcome.SUCCESS,
            result.task(":winrt-app:generateWinAppIdentityWinuiJvmMain")?.outcome,
        )
        assertTrue(
            result.task(":winrt-app:compileKotlinWinuiJvm")?.outcome in
                setOf(TaskOutcome.SUCCESS, TaskOutcome.NO_SOURCE),
        )
        assertTrue(result.output.contains("winrt-base-library"))
        assertTrue(result.output.contains("winrt-library"))
        val baseWindowsFoundationProjection = Files.readString(
            projectDir.resolve(
                "winrt-base-library/build/generated/kotlin-winrt/src/winuiMain/kotlin/windows/foundation/windows_foundation.kt",
            ),
        )
        val libraryWindowsFoundationProjection = Files.readString(
            projectDir.resolve(
                "winrt-library/build/generated/kotlin-winrt/src/winuiMain/kotlin/windows/foundation/windows_foundation.kt",
            ),
        )
        val appWindowsFoundationProjection = Files.readString(
            projectDir.resolve(
                "winrt-app/build/generated/kotlin-winrt/src/winuiMain/kotlin/windows/foundation/windows_foundation.kt",
            ),
        )
        assertTrue(baseWindowsFoundationProjection.contains("IClosable"))
        assertTrue(libraryWindowsFoundationProjection.contains("IUriRuntimeClass"))
        assertTrue(appWindowsFoundationProjection.contains("IAsyncAction"))
        assertFalse(libraryWindowsFoundationProjection.contains("IClosable"))
        assertEquals(TaskOutcome.SUCCESS, result.task(":winrt-app:verifyTransitiveCompilerSupport")?.outcome)

        Files.writeString(
            projectionProbe,
            Files.readString(projectionProbe).replace(
                "fun create() = ResourceDictionary()",
                "fun create() = ResourceDictionary()\n    fun createTwice() = listOf(create(), create())",
            ),
        )
        val incremental = GradleRunner.create()
            .withProjectDir(projectDir.toFile())
            .withPluginClasspath()
            .withArguments(":winrt-app:verifyTransitiveCompilerSupport", "--stacktrace")
            .forwardOutput()
            .build()
        assertEquals(TaskOutcome.SUCCESS, incremental.task(":winrt-app:compileKotlinWinRTProjectionWinuiJvm")?.outcome)
        assertEquals(TaskOutcome.SUCCESS, incremental.task(":winrt-app:verifyTransitiveCompilerSupport")?.outcome)

        // Moving a source into the business compilation must remove its old projection class
        // without erasing the unchanged projections needed by the remaining sources.
        val businessProbe = projectDir.resolve("winrt-app/src/commonMain/kotlin/incrementalprobe/ProjectionProbe.kt")
        Files.createDirectories(businessProbe.parent)
        Files.move(projectionProbe, businessProbe)
        val moved = GradleRunner.create()
            .withProjectDir(projectDir.toFile())
            .withPluginClasspath()
            .withArguments(":winrt-app:verifyTransitiveCompilerSupport", "--stacktrace")
            .forwardOutput()
            .build()
        assertEquals(TaskOutcome.SUCCESS, moved.task(":winrt-app:verifyTransitiveCompilerSupport")?.outcome)
        assertFalse(Files.exists(projectDir.resolve(
            "winrt-app/build/classes/kotlin-winrt/projection/compileKotlinWinuiJvm/incrementalprobe/ProjectionProbe.class",
        )))
        assertTrue(Files.exists(projectDir.resolve(
            "winrt-app/build/classes/kotlin/winuiJvm/main/incrementalprobe/ProjectionProbe.class",
        )))
    }

    @Test
    fun application_distribution_contains_windowsappsdk_framework_runtime_resources() {
        val projectDir = Files.createTempDirectory("kotlin-winrt-app-dist-test-")
        val nugetRoot = projectDir.resolve("nuget")
        val runtimeJar = runtimeJarPath().toString().replace("\\", "/")
        writeWindowsAppSdkPackage(
            nugetRoot = nugetRoot,
            packageId = "Microsoft.WindowsAppSDK",
            version = "1.8.260416003",
            dependencies = listOf(
                "Microsoft.WindowsAppSDK.Foundation" to "1.8.260415000",
                "Microsoft.WindowsAppSDK.InteractiveExperiences" to "1.8.260415001",
                "Microsoft.WindowsAppSDK.Runtime" to "1.8.260416003",
                "Microsoft.WindowsAppSDK.WinUI" to "1.8.260415005",
            ),
        )
        writeWindowsAppSdkPackage(
            nugetRoot = nugetRoot,
            packageId = "Microsoft.WindowsAppSDK.Foundation",
            version = "1.8.260415000",
        )
        writeWindowsAppSdkPackage(
            nugetRoot = nugetRoot,
            packageId = "Microsoft.WindowsAppSDK.InteractiveExperiences",
            version = "1.8.260415001",
        )
        writeWindowsAppSdkPackage(
            nugetRoot = nugetRoot,
            packageId = "Microsoft.WindowsAppSDK.Runtime",
            version = "1.8.260416003",
        )
        val runtimeVersionInfo = nugetRoot
            .resolve("microsoft.windowsappsdk.runtime")
            .resolve("1.8.260416003")
            .resolve("include/WindowsAppSDK-VersionInfo.h")
        Files.createDirectories(runtimeVersionInfo.parent)
        Files.writeString(
            runtimeVersionInfo,
            """
            #define WINDOWSAPPSDK_RELEASE_MAJORMINOR 0x00010008
            #define WINDOWSAPPSDK_RELEASE_VERSION_TAG_W L"preview.7"
            #define WINDOWSAPPSDK_RUNTIME_VERSION_UINT64 0x0001000800000000u
            """.trimIndent(),
        )
        writeWindowsAppSdkPackage(
            nugetRoot = nugetRoot,
            packageId = "Microsoft.WindowsAppSDK.WinUI",
            version = "1.8.260415005",
            includeWinUIFrameworkAssets = true,
            includeLiftedRegistrations = true,
        )
        val makePriLog = projectDir.resolve("makepri.log")
        val makePri = writeFakeMakePri(projectDir.resolve("fake-makepri.cmd"), makePriLog)
        writeFixtureSettings(projectDir, "kotlin-winrt-application-test")
        writeGradleFile(
            projectDir.resolve("gradle.properties"),
            """
            org.gradle.jvmargs=-Xmx384m -XX:CICompilerCount=1 -XX:TieredStopAtLevel=1 -Dfile.encoding=UTF-8
            org.gradle.daemon=false
            org.gradle.workers.max=1
            """.trimIndent(),
        )
        writeGradleFile(
            projectDir.resolve("src/main/java/sample/Main.java"),
            """
            package sample;

            public final class Main {
                public static void main(String[] args) {
                }
            }
            """.trimIndent(),
        )
        writeGradleFile(
            projectDir.resolve("build.gradle"),
            """
            plugins {
                id "application"
                id "io.github.compose-fluent.windows-toolkit"
            }

            application {
                mainClass.set "sample.Main"
            }

            windows {
                winAppCliExecutable.set "${writeWinAppRestoreFixture(nugetRoot).toString().replace("\\", "/")}"
                packageReferences {
                    restoreNuGetPackages.set true
                    nugetPackage "Microsoft.WindowsAppSDK", "1.8.260416003"
                }
                application {
                    packageType.set io.github.composefluent.windows.toolkit.gradle.WindowsPackageType.None
                    windowsAppSdkDeployment.set io.github.composefluent.windows.toolkit.gradle.WindowsAppSdkDeployment.SelfContained
                    makePriExecutable.set "${makePri.toString().replace("\\", "\\\\")}"
                }
            }
            """.trimIndent(),
        )
        val result = GradleRunner.create()
            .withProjectDir(projectDir.toFile())
            .withPluginClasspath()
            .withArguments("installDist", "--stacktrace")
            .forwardOutput()
            .build()

        assertEquals(TaskOutcome.SUCCESS, result.task(":stageWindowsPackageRuntimeAssetsJvmMain")?.outcome)
        assertEquals(TaskOutcome.SUCCESS, result.task(":stageWinAppPackageJvmMain")?.outcome)
        assertEquals(TaskOutcome.SUCCESS, result.task(":installDist")?.outcome)
        val assetsRoot = projectDir.resolve("build/install/kotlin-winrt-application-test/$WINDOWS_PACKAGE_RUNTIME_ASSETS_DIRECTORY")
        assertTrue(Files.isRegularFile(assetsRoot.resolve("Microsoft.UI.Xaml.Controls.pri")))
        assertTrue(Files.isRegularFile(assetsRoot.resolve("Microsoft.UI.Xaml/Controls.pri")))
        assertTrue(Files.isRegularFile(assetsRoot.resolve("resources.pri")))
        assertTrue(
            Files.isRegularFile(
                assetsRoot.resolve(
                    "registrations/Microsoft.WindowsAppSDK.WinUI/build/native/LiftedWinRTClassRegistrations.xml",
                ),
            ),
        )
        assertTrue(Files.isRegularFile(assetsRoot.resolve("include/WindowsAppSDK-VersionInfo.h")))
        assertEquals(
            listOf(
                "schemaVersion=1",
                "majorMinorVersion=65544",
                "versionTag=preview.7",
                "minVersion=281509336449024",
            ),
            Files.readAllLines(assetsRoot.resolve("windows-app-sdk.properties")),
        )
    }

    @Test
    fun packaged_application_uses_framework_dependencies_for_legacy_appx_output() {
        val project = ProjectBuilder.builder().build()

        project.pluginManager.apply(KotlinWindowsToolkitPlugin::class.java)
        project.extensions.getByType(WindowsExtension::class.java).application { application ->
            application.packageType.set(WindowsPackageType.Packaged)
            application.packageOutputFile.set(project.layout.buildDirectory.file("packages/sample.appx"))
        }

        val task = project.tasks.named("stageWindowsPackageRuntimeAssetsJvmMain", StageWindowsPackageRuntimeAssetsTask::class.java).get()

        assertFalse(task.includeFrameworkRuntimeAssets.get())
    }

    @Test
    fun packaged_application_uses_framework_dependencies_when_legacy_makeappx_is_configured() {
        val project = ProjectBuilder.builder().build()

        project.pluginManager.apply(KotlinWindowsToolkitPlugin::class.java)
        project.extensions.getByType(WindowsExtension::class.java).application { application ->
            application.packageType.set(WindowsPackageType.Packaged)
            application.makeAppxExecutable.set("C:/Windows Kits/10/bin/makeappx.exe")
        }

        val task = project.tasks.named("stageWindowsPackageRuntimeAssetsJvmMain", StageWindowsPackageRuntimeAssetsTask::class.java).get()

        assertFalse(task.includeFrameworkRuntimeAssets.get())
    }

    @Test
    @OptIn(ExperimentalPathApi::class)
    fun multiplatform_mingw_application_package_stages_release_executable_at_root() {
        val fixtureRoot = repositoryRoot().resolve("windows-toolkit-gradle-plugin/build/test-fixtures")
        Files.createDirectories(fixtureRoot)
        val projectDir = Files.createTempDirectory(fixtureRoot, "kotlin-winrt-mingw-package-test-")
        AutoCloseable { projectDir.deleteRecursively() }.use {
            verifyMingwApplicationPackageLayout(projectDir)
        }
    }

    private fun assertCompilerPluginRejectsGeneratedAuthoredSource(
        sourceFile: String,
        sourceText: String,
        expectedDiagnostic: String,
        includeWindowsSdkProjection: Boolean = true,
    ) {
        val projectDir = Files.createTempDirectory("kotlin-winrt-kmp-authoring-validation-test-")
        val runtimeJar = runtimeJarPath().toString().replace("\\", "/")
        val winRTConfiguration = if (includeWindowsSdkProjection) {
            """
            windows {
                packageReferences {
                    windowsSdk(null, false, true)
                    type "Windows.Foundation.IStringable"
                }
            }
            """.trimIndent()
        } else {
            ""
        }
        writeMinimalGradleFixture(projectDir, "kotlin-winrt-kmp-nested-authoring-test")
        writeGradleFile(
            projectDir.resolve("build.gradle"),
            """
            plugins {
                id "org.jetbrains.kotlin.multiplatform" version "${KotlinWinRTCompilerVersions.default}"
                id "io.github.compose-fluent.windows-toolkit"
            }

            kotlin {
                jvm("winuiJvm")
                sourceSets {
                    commonMain {
                        dependencies {
                            implementation files("$runtimeJar", "${runtimeContractsJarPath()}", "${authoringJarPath().toString().replace("\\", "/")}")
                        }
                    }
                }
            }

            $winRTConfiguration

            def writeNestedAuthoredProbe = tasks.register("writeNestedAuthoredProbe") {
                dependsOn "generateWinRTProjections"
                def outputFile = layout.projectDirectory.file(
                    "$sourceFile",
                )
                outputs.file outputFile
                doLast {
                    def target = outputFile.asFile
                    target.parentFile.mkdirs()
                    target.text = ${"'''"}
                    $sourceText
                    ${"'''"}.stripIndent().trim()
                }
            }

            tasks.named("compileKotlinWinuiJvm") {
                dependsOn writeNestedAuthoredProbe
            }
            """.trimIndent(),
        )

        val result = GradleRunner.create()
            .withProjectDir(projectDir.toFile())
            .withPluginClasspath()
            .withArguments("compileKotlinWinuiJvm", "--stacktrace")
            .forwardOutput()
            .buildAndFail()

        assertEquals(TaskOutcome.SUCCESS, result.task(":generateWinRTProjections")?.outcome)
        assertEquals(TaskOutcome.FAILED, result.task(":compileKotlinWinuiJvm")?.outcome)
        assertTrue(result.output.contains(expectedDiagnostic))
    }

    private fun verifyMingwApplicationPackageLayout(projectDir: Path) {
        val runtimeClasspath = requireNotNull(System.getProperty("winrt.test.mingwRuntime"))
        writeFixtureSettings(projectDir, "kotlin-winrt-mingw-package-test")
        writeGradleFile(
            projectDir.resolve("gradle.properties"),
            """
            org.gradle.jvmargs=-Xmx384m -XX:CICompilerCount=1 -XX:TieredStopAtLevel=1 -Dfile.encoding=UTF-8
            org.gradle.daemon=false
            org.gradle.workers.max=1
            kotlin.compiler.execution.strategy=in-process
            kotlin.native.disableCompilerDaemon=true
            kotlin.native.jvmArgs=-Xmx3g
            """.trimIndent(),
        )
        writeGradleFile(
            projectDir.resolve("build.gradle"),
            """
            plugins {
                id "org.jetbrains.kotlin.multiplatform" version "${KotlinWinRTCompilerVersions.default}"
                id "io.github.compose-fluent.windows-toolkit"
            }

            kotlin {
                mingwX64 {
                    binaries {
                        executable()
                    }
                }
                sourceSets {
                    commonMain {
                        dependencies {
                            implementation files(providers.gradleProperty("packageRuntime").get().split(File.pathSeparator))
                        }
                    }
                }
            }

            windows {
                application {
                    mainClass.set "sample.MainKt"
                    generateProjectPri.set false
                }
            }

            tasks.register("verifyMingwApplicationPackageLayout") {
                dependsOn("stageWinAppPackageMingwX64MainReleaseExecutable")
                doLast {
                    def packageRoot = layout.buildDirectory.dir("kotlin-winrt/intermediates/mingwX64_main_releaseExecutable/package").get().asFile
                    def executable = new File(packageRoot, "kotlin-winrt-mingw-package-test.exe")
                    if (!executable.isFile()) {
                        throw new GradleException("Expected staged release executable at package root: " + executable)
                    }
                    if (new File(packageRoot, "bin/mingwX64/releaseExecutable/kotlin-winrt-mingw-package-test.exe").exists()) {
                        throw new GradleException("Release executable must not be staged under the raw Kotlin/Native build output path.")
                    }
                }
            }
            """.trimIndent(),
        )
        writeGradleFile(
            projectDir.resolve("src/commonMain/kotlin/sample/Main.kt"),
            """
            package sample

            fun main() {
            }
            """.trimIndent(),
        )
        val result = GradleRunner.create()
            .withProjectDir(projectDir.toFile())
            .withPluginClasspath()
            // The TestKit daemon can retain project-cache handles after the build returns on Windows.
            .withArguments("verifyMingwApplicationPackageLayout", "-PpackageRuntime=$runtimeClasspath",
                "--project-cache-dir", projectDir.resolveSibling("mingw-package-gradle-cache").toString(), "--stacktrace")
            .forwardOutput()
            .build()

        assertEquals(TaskOutcome.SUCCESS, result.task(":linkReleaseExecutableMingwX64")?.outcome)
        assertEquals(TaskOutcome.SUCCESS, result.task(":stageWinAppPackageMingwX64MainReleaseExecutable")?.outcome)
        assertEquals(TaskOutcome.SUCCESS, result.task(":verifyMingwApplicationPackageLayout")?.outcome)
        assertEquals(
            2,
            readPeSubsystem(projectDir.resolve("build/kotlin-winrt/intermediates/mingwX64_main_releaseExecutable/package/kotlin-winrt-mingw-package-test.exe")),
        )
    }
}
