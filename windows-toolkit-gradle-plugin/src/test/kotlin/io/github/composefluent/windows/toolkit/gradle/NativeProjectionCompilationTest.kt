package io.github.composefluent.windows.toolkit.gradle

import org.gradle.testkit.runner.GradleRunner
import org.gradle.testkit.runner.TaskOutcome
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

class NativeProjectionCompilationTest {
    private var fixtureDirectory: TemporaryFolder? = null

    private fun createFixture(parent: Path? = null): Path {
        val folder = TemporaryFolder.builder()
            .parentFolder(parent?.let { Files.createDirectories(it).toFile() })
            .assureDeletion()
            .build()
        folder.create()
        fixtureDirectory = folder
        return folder.root.toPath()
    }

    @After
    fun deleteFixture() {
        fixtureDirectory?.delete()
    }

    @Test
    fun native_projection_is_reused_and_published_for_a_separate_consumer() {
        assumeTrue(System.getProperty("os.name").startsWith("Windows"))
        val root = generateSequence(Path.of("").toAbsolutePath()) { it.parent }
            .first { Files.exists(it.resolve("settings.gradle.kts")) && Files.isDirectory(it.resolve("winrt-runtime")) }
        val fixture = createFixture(root.resolve(".agent_tmp"))
        fun write(relative: String, content: String) {
            val path = fixture.resolve(relative)
            Files.createDirectories(path.parent)
            Files.writeString(path, content.trimIndent())
        }
        val fixturePath = fixture.toString().replace('\\', '/')
        write("fixture.init.gradle", """
            gradle.settingsEvaluated { settings ->
                if (settings.rootProject.name == 'kotlin-winrt') {
                    settings.include ':w9Base', ':w9Producer', ':w9Consumer'
                    settings.project(':w9Base').projectDir = new File('$fixturePath/base')
                    settings.project(':w9Producer').projectDir = new File('$fixturePath/producer')
                    settings.project(':w9Consumer').projectDir = new File('$fixturePath/consumer')
                }
            }
        """)
        write("base/build.gradle", """
            plugins {
                id 'org.jetbrains.kotlin.multiplatform'
                id 'io.github.compose-fluent.windows-toolkit'
                id 'maven-publish'
            }
            group = 'test.winrt.w9'
            version = '1.0'
            kotlin { mingwX64() }
            windows { packageReferences { windowsSdk(null, false, true); type 'Windows.Foundation.IClosable' } }
            publishing.repositories.maven { name = 'W9'; url = uri('$fixturePath/repository') }
        """)
        write("producer/build.gradle", """
            plugins {
                id 'org.jetbrains.kotlin.multiplatform'
                id 'io.github.compose-fluent.windows-toolkit'
                id 'maven-publish'
            }
            group = 'test.winrt.w9'
            version = '1.0'
            kotlin {
                mingwX64()
                sourceSets.commonMain.dependencies { api project(':w9Base') }
            }
            windows {
                packageReferences {
                    windowsSdk(null, false, true)
                    type 'Windows.Foundation.Uri'
                    type 'Windows.Foundation.IStringable'
                }
            }
            publishing.repositories.maven { name = 'W9'; url = uri('$fixturePath/repository') }
        """)
        val businessSource = """
            @file:OptIn(io.github.composefluent.winrt.runtime.InternalWinRTApi::class)

            package sample
            import windows.foundation.IStringable
            import windows.foundation.Uri
            import io.github.composefluent.winrt.runtime.WinRTProjectionSupportIntrinsic
            import io.github.composefluent.winrt.runtime.WinRTAuthoredRuntimeClass
            @WinRTAuthoredRuntimeClass(interfaceNames = ["windows.foundation.IStringable"])
            class StringableThing : IStringable { override fun toString(): String = "authored" }
            fun bodyValue(): String = "before"
            fun projectedUri(): String = Uri("https://example.invalid/w9").absoluteUri
            fun initializeProjection() { WinRTProjectionSupportIntrinsic.ensureInitialized() }
        """.trimIndent()
        write("producer/src/winuiMain/kotlin/sample/Library.kt", businessSource)
        write("consumer/build.gradle", """
            plugins {
                id 'org.jetbrains.kotlin.multiplatform'
                id 'io.github.compose-fluent.windows-toolkit'
            }
            repositories { maven { url = uri('$fixturePath/repository') }; mavenCentral() }
            configurations.configureEach {
                resolutionStrategy.dependencySubstitution {
                    substitute module('io.github.compose-fluent:winrt-runtime') using project(':winrt-runtime')
                    substitute module('io.github.compose-fluent:winrt-authoring') using project(':winrt-authoring')
                }
            }
            kotlin {
                mingwX64 { binaries { executable { entryPoint = 'sample.main' } } }
                sourceSets.mingwX64Main.dependencies {
                    implementation(providers.gradleProperty('w9.published').isPresent()
                        ? 'test.winrt.w9:w9Producer:1.0' : project(':w9Producer'))
                }
            }
        """)
        write("consumer/src/mingwX64Main/kotlin/sample/Main.kt", """
            @file:OptIn(io.github.composefluent.winrt.runtime.InternalWinRTApi::class)

            package sample
            import io.github.composefluent.winrt.runtime.RuntimeScope
            import io.github.composefluent.winrt.runtime.ComWrappersSupport
            import io.github.composefluent.winrt.runtime.IID
            import windows.foundation.Uri
            fun main() {
                RuntimeScope.initializeMultithreaded().use {
                    repeat(2) { initializeProjection() }
                    check(projectedUri() == "https://example.invalid/w9")
                    check(Uri("https://example.invalid/consumer").absoluteUri == "https://example.invalid/consumer")
                    check(StringableThing().toString() == "authored")
                    ComWrappersSupport.createCCWForObject(StringableThing(), IID.IStringable).use {
                        check(it.interfaceId == IID.IStringable)
                    }
                    println("W9_NATIVE_OK:" + bodyValue())
                }
            }
        """)
        val compileTask = ":w9Producer:compileWinRTProjectionReferenceKotlinMingwX64"
        val referenceTask = ":w9Producer:mingwX64WinRTProjectionReferenceKlib"
        // The assertions distinguish local recompilation from up-to-date outputs after an edit.
        val arguments = listOf(
            ":w9Consumer:linkDebugExecutableMingwX64", ":w9Consumer:linkReleaseExecutableMingwX64",
            "--init-script", fixture.resolve("fixture.init.gradle").toString(),
            "--console=plain", "--max-workers=1", "--configuration-cache", "--configure-on-demand", "--no-build-cache",
        )
        fun build(label: String, extra: List<String> = emptyList()) =
            Files.newBufferedWriter(fixture.resolve("$label.log")).use { output ->
                GradleRunner.create().withProjectDir(root.toFile()).withArguments(arguments + extra)
                    .forwardStdOutput(output).forwardStdError(output).build()
            }
        fun runBinary(mode: String, expected: String) {
            val binary = fixture.resolve("consumer/build/bin/mingwX64/${mode}Executable/w9Consumer.exe")
            val output = fixture.resolve("$mode-runtime.log").toFile()
            val process = ProcessBuilder(binary.toString()).redirectErrorStream(true).redirectOutput(output).start()
            if (!process.waitFor(60, TimeUnit.SECONDS)) {
                process.destroyForcibly().waitFor()
                error("Native fixture timed out: $binary")
            }
            assertEquals(output.readText(), 0, process.exitValue())
            assertTrue(output.readText(), output.readText().contains("W9_NATIVE_OK:$expected"))
        }
        // CsWinRT owns registration in the projection assembly. Both Native links must retain
        // the same initializer through KLIB serialization and release dead stripping.
        val first = build("first")
        assertEquals(TaskOutcome.SUCCESS, first.task(compileTask)?.outcome)
        assertEquals(TaskOutcome.SUCCESS, first.task(referenceTask)?.outcome)
        assertEquals(TaskOutcome.SUCCESS, first.task(":w9Consumer:generateWinRTNativeAuthoring")?.outcome)
        assertTrue("Native business compilation must not render the JVM SDK implementation",
            first.tasks.none { it.path == ":w9Consumer:generateWinRTProjections" })
        runBinary("debug", "before")
        runBinary("release", "before")
        // The consumer receives the packed header. Compiler-private output can be an unpacked directory.
        val artifact = fixture.resolve("producer/build/libs/mingwX64-winrt-projection-reference.klib")
        fun digest() = MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(artifact)).toList()
        val originalDigest = digest()
        val noop = build("noop")
        assertEquals(TaskOutcome.UP_TO_DATE, noop.task(compileTask)?.outcome)
        assertEquals(TaskOutcome.UP_TO_DATE, noop.task(referenceTask)?.outcome)
        assertEquals(originalDigest, digest())
        write("producer/src/winuiMain/kotlin/sample/Library.kt", businessSource.replace("\"before\"", "\"after\""))
        val edited = build("body-edit")
        assertEquals(TaskOutcome.UP_TO_DATE, edited.task(compileTask)?.outcome)
        assertEquals(TaskOutcome.UP_TO_DATE, edited.task(referenceTask)?.outcome)
        assertEquals(TaskOutcome.SUCCESS, edited.task(":w9Producer:compileKotlinMingwX64")?.outcome)
        assertEquals(originalDigest, digest())
        runBinary("debug", "after")
        runBinary("release", "after")
        build("publish", listOf(
            ":w9Base:publishAllPublicationsToW9Repository",
            ":w9Producer:publishAllPublicationsToW9Repository",
        ))
        val published = build("published-consumer", listOf("-Pw9.published=true"))
        assertTrue(published.tasks.none { it.path.startsWith(":w9Producer:") || it.path.startsWith(":w9Base:") })
        runBinary("debug", "after")
        runBinary("release", "after")
    }

    @Test
    fun consumer_projection_compiles_against_types_owned_by_a_published_library() =
        verifyPublishedLibrary(archive = false)

    @Test
    fun kotlin_archive_library_supplies_projections_resources_and_sliced_native_binaries() =
        verifyPublishedLibrary(archive = true)

    private fun verifyPublishedLibrary(archive: Boolean) {
        assumeTrue(System.getProperty("os.name").startsWith("Windows"))
        val root = generateSequence(Path.of("").toAbsolutePath()) { it.parent }
            .first { Files.exists(it.resolve("settings.gradle.kts")) && Files.isDirectory(it.resolve("winrt-runtime")) }
        val fixture = createFixture(root.resolve(".agent_tmp"))
        fun write(relative: String, content: String) {
            val path = fixture.resolve(relative)
            Files.createDirectories(path.parent)
            Files.writeString(path, content.trimIndent())
        }
        val fixturePath = fixture.toString().replace('\\', '/')
        write("fixture.init.gradle", """
            gradle.settingsEvaluated { settings ->
                if (settings.rootProject.name == 'kotlin-winrt') {
                    settings.include ':externalLibrary', ':externalConsumer', ':plainConsumer'
                    settings.project(':externalLibrary').projectDir = new File('$fixturePath/library')
                    settings.project(':externalConsumer').projectDir = new File('$fixturePath/consumer')
                    settings.project(':plainConsumer').projectDir = new File('$fixturePath/plain')
                }
            }
        """)
        write("library/build.gradle", """
            plugins {
                id 'org.jetbrains.kotlin.multiplatform'
                id 'io.github.compose-fluent.windows-toolkit'
                id 'maven-publish'
            }
            group = 'test.winrt.external'
            version = '1.0'
            kotlin { jvm(); mingwX64() }
            windows { packageReferences { windowsSdk(null, false, true); type 'Windows.Foundation.Uri' } }
            publishing.repositories.maven { name = 'External'; url = uri('$fixturePath/repository') }
        """)
        write("library/src/winuiMain/kotlin/sample/Library.kt", """
            package sample
            fun libraryUri() = windows.foundation.Uri("https://example.invalid/external")
        """)
        write("library/src/mingwX64Main/appxResources/Assets/Native.txt", "native")
        write("library/src/jvmMain/appxResources/Assets/Jvm.txt", "jvm")
        write("plain/build.gradle", """
            plugins { id 'org.jetbrains.kotlin.multiplatform' }
            repositories { maven { url = uri('$fixturePath/repository') }; mavenCentral() }
            kotlin { jvm(); mingwX64() }
            dependencies {
                commonMainImplementation('test.winrt.external:externalLibrary:1.0') {
                    exclude group: 'io.github.compose-fluent'
                }
            }
            tasks.register('verifyNativeArtifacts') {
                def libraries = configurations.mingwX64CompileKlibraries
                inputs.files(libraries)
                doLast {
                    def owned = libraries.files.findAll { it.name.startsWith('externalLibrary') }
                    assert owned.size() == 2
                    assert owned.every { it.name.endsWith('.klib') }
                    assert owned.count { it.name.endsWith('-winrt-projection-reference.klib') } == 1
                }
            }
        """)
        write("consumer/build.gradle", """
            plugins {
                id 'org.jetbrains.kotlin.multiplatform'
                id 'io.github.compose-fluent.windows-toolkit'
            }
            repositories { maven { url = uri('$fixturePath/repository') }; mavenCentral() }
            configurations.configureEach {
                resolutionStrategy.dependencySubstitution {
                    substitute module('io.github.compose-fluent:winrt-runtime') using project(':winrt-runtime')
                    substitute module('io.github.compose-fluent:winrt-authoring') using project(':winrt-authoring')
                }
            }
            kotlin {
                jvm()
                mingwX64 { binaries { executable { entryPoint = 'sample.main' } } }
                sourceSets.commonMain.dependencies { implementation 'test.winrt.external:externalLibrary:1.0' }
            }
            tasks.register('verifyPublishedResources') {
                def archives = tasks.named('stageWinAppPackageMingwX64MainReleaseExecutable').get().appxResourceArchives
                inputs.files(archives)
                doLast {
                    new java.util.zip.ZipFile(archives.singleFile).withCloseable { zip ->
                        assert zip.getEntry('Assets/Native.txt') != null
                        assert zip.getEntry('Assets/Jvm.txt') == null
                    }
                }
            }
            windows {
                // Select the staging variant but keep the executable's own console entry.
                application { console = true }
                packageReferences {
                    windowsSdk(null, false, true)
                    // ContactWebsite.Uri is a Windows.Foundation.Uri, which the library owns.
                    type 'Windows.ApplicationModel.Contacts.ContactWebsite'
                }
            }
        """)
        write("consumer/src/winuiMain/kotlin/sample/Website.kt", """
            package sample
            import windows.applicationmodel.contacts.ContactWebsite
            import windows.foundation.Uri
            fun websiteUri(): String {
                val website = ContactWebsite()
                website.uri = libraryUri()
                val uri: Uri? = website.uri
                return uri?.absoluteUri.orEmpty()
            }
        """)
        write("consumer/src/mingwX64Main/kotlin/sample/Main.kt", """
            package sample
            import io.github.composefluent.winrt.runtime.RuntimeScope
            fun main() {
                RuntimeScope.initializeMultithreaded().use {
                    check(websiteUri() == "https://example.invalid/external")
                    println("EXTERNAL_LIBRARY_OK")
                }
            }
        """)
        fun build(label: String, vararg tasks: String) =
            Files.newBufferedWriter(fixture.resolve("$label.log")).use { output ->
                GradleRunner.create().withProjectDir(root.toFile()).withArguments(
                    *tasks,
                    "--init-script", fixture.resolve("fixture.init.gradle").toString(),
                    // Exercise both compilers against this publication even after a previous test run.
                    "--console=plain", "--max-workers=1", "--configuration-cache", "--configure-on-demand", "--no-build-cache",
                ).forwardStdOutput(output).forwardStdError(output).build()
            }
        val format = if (archive) listOf("-Pkotlin.publicationFormat=KOTLIN_ARCHIVE") else emptyList()
        build("publish", ":externalLibrary:publishAllPublicationsToExternalRepository", *format.toTypedArray())
        val repository = fixture.resolve("repository/test/winrt/external")
        val rootPublication = repository.resolve("externalLibrary/1.0")
        val native = repository.resolve("externalLibrary-mingwx64/1.0")
        assertTrue(Files.isRegularFile(repository.resolve("externalLibrary-jvm/1.0/externalLibrary-jvm-1.0.jar")))
        assertEquals(!archive, Files.isDirectory(native))
        assertEquals(archive, Files.isRegularFile(rootPublication.resolve("externalLibrary-1.0.kar.xz")))
        val metadata = Files.readString(rootPublication.resolve("externalLibrary-1.0.module"))
        assertTrue(metadata, "kotlinWinRTProjectionIdentityElements" in metadata)
        assertTrue(metadata, "mingw_x64:main" in metadata && "jvm:main" in metadata)
        val platform = if (archive) metadata else Files.readString(native.resolve("externalLibrary-mingwx64-1.0.module"))
        for (suffix in listOf("winrt-recipe", "winrt-uses", "winrt-evidence", "winrt-projection-reference.klib")) {
            assertTrue(platform, suffix in platform)
        }
        if (archive) assertTrue(platform, "org.jetbrains.kotlin.kar.compression.method" in platform)

        val consumer = build(
            "consumer",
            ":plainConsumer:verifyNativeArtifacts",
            ":externalConsumer:compileKotlinJvm",
            ":externalConsumer:verifyPublishedResources",
            ":externalConsumer:linkDebugExecutableMingwX64",
            ":externalConsumer:linkReleaseExecutableMingwX64",
        )

        assertTrue(consumer.tasks.none { it.path.startsWith(":externalLibrary:") })
        // The generator leaves Uri to the library that owns it. Both projection compilers
        // must see that module. The JVM compiler emits its compile-only ABI in the same pass.
        val generated = fixture.resolve("consumer/build/generated/kotlin-winrt/src/winuiMain/kotlin/windows")
        assertTrue(Files.isDirectory(generated.resolve("applicationmodel/contacts")))
        assertTrue(Files.notExists(generated.resolve("foundation")))
        assertEquals(
            TaskOutcome.SUCCESS,
            consumer.task(":externalConsumer:compileKotlinWinRTProjectionJvm")?.outcome,
        )
        assertTrue(consumer.task(":externalConsumer:compileKotlinWinRTProjectionJvmReference") == null)
        assertEquals(
            TaskOutcome.SUCCESS,
            consumer.task(":externalConsumer:compileWinRTProjectionReferenceKotlinMingwX64")?.outcome,
        )
        for (mode in listOf("debug", "release")) {
            val runtimeLog = fixture.resolve("$mode-runtime.log").toFile()
            val process = ProcessBuilder(
                fixture.resolve("consumer/build/bin/mingwX64/${mode}Executable/externalConsumer.exe").toString(),
            ).redirectErrorStream(true).redirectOutput(runtimeLog).start()
            if (!process.waitFor(60, TimeUnit.SECONDS)) {
                process.destroyForcibly().waitFor()
                error("Native fixture timed out")
            }
            assertEquals(runtimeLog.readText(), 0, process.exitValue())
            assertTrue(runtimeLog.readText(), runtimeLog.readText().contains("EXTERNAL_LIBRARY_OK"))
        }
    }

    @Test
    fun native_projection_declares_klib_modules_outside_the_source_build() {
        val root = createFixture()
        Files.writeString(root.resolve("settings.gradle"), "rootProject.name = 'native-projection-dependencies'\n")
        Files.writeString(root.resolve("build.gradle"), """
            plugins {
                id 'org.jetbrains.kotlin.multiplatform'
                id 'io.github.compose-fluent.windows-toolkit'
            }
            repositories { mavenCentral() }
            kotlin { mingwX64() }
            tasks.register('inspectProjectionDependencies') {
                def declared = configurations.mingwX64WinRTProjectionImplementation.dependencies.collect { dependency ->
                    dependency instanceof ExternalModuleDependency
                        ? "module:${'$'}{dependency.group}:${'$'}{dependency.name}" : 'files'
                }.sort().join(',')
                doLast { println 'projectionDependencies=' + declared }
            }
        """.trimIndent())

        val result = GradleRunner.create().withProjectDir(root.toFile()).withPluginClasspath()
            .withArguments("inspectProjectionDependencies", "--offline", "--stacktrace").build()

        // The plugin's own classpath carries only the JVM JARs of the runtime modules. A Native
        // compilation must resolve their multiplatform publications to receive KLIBs.
        assertTrue(result.output, result.output.contains(
            "projectionDependencies=module:io.github.compose-fluent:winrt-authoring," +
                "module:io.github.compose-fluent:winrt-runtime",
        ))
    }

    @Test
    fun cinterop_is_ordered_after_the_native_projection_compilation() {
        assumeTrue(System.getProperty("os.name").startsWith("Windows"))
        val root = createFixture()
        Files.writeString(root.resolve("settings.gradle"), "rootProject.name = 'native-projection-cinterop'\n")
        Files.writeString(root.resolve("sample.def"), "package = sample.cinterop\n")
        Files.writeString(root.resolve("build.gradle"), """
            plugins {
                id 'org.jetbrains.kotlin.multiplatform'
                id 'io.github.compose-fluent.windows-toolkit'
            }
            repositories { mavenCentral() }
            kotlin { mingwX64 { compilations.main.cinterops { sample { defFile project.file('sample.def') } } } }
            windows { packageReferences { windowsSdk(null, false, true); type 'Windows.Foundation.IClosable' } }
            tasks.register('inspectCinteropOrdering') {
                def cinterop = tasks.named('cinteropSampleMingwX64').get()
                def predecessors = cinterop.mustRunAfter.getDependencies(cinterop).collect { it.name }.sort().join(',')
                doLast { println 'cinteropMustRunAfter=' + predecessors }
            }
        """.trimIndent())

        val result = GradleRunner.create().withProjectDir(root.toFile()).withPluginClasspath()
            .withArguments("inspectCinteropOrdering", "--offline", "--stacktrace").build()

        // The business compilation's dependency files include the projection KLIB, and cinterop
        // reads them as libraries. Gradle fails the build when that read has no declared order.
        val predecessors = Regex("cinteropMustRunAfter=([^\\r\\n]*)").find(result.output)
            ?.groupValues?.get(1).orEmpty().split(',')
        assertTrue(result.output, "compileWinRTProjectionReferenceKotlinMingwX64" in predecessors)
    }
}
