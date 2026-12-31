import java.security.MessageDigest
import java.util.HexFormat
import org.jetbrains.intellij.platform.gradle.TestFrameworkType
import org.jetbrains.intellij.platform.gradle.tasks.ComposedJarTask
import org.jetbrains.intellij.platform.gradle.tasks.PatchPluginXmlTask
import org.jetbrains.intellij.platform.gradle.tasks.PrepareSandboxTask
import java.util.zip.ZipOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream
import org.jetbrains.kotlin.gradle.tasks.KotlinCompile

plugins {
    alias(libs.plugins.kotlinJvm)
    alias(libs.plugins.kotlinCompose)
    id("org.jetbrains.intellij.platform") version "2.20.1"
}

group = "io.github.composefluent.winrt"
version = providers.gradleProperty("kotlinWinRT.ide.version").orElse("0.1.0-SNAPSHOT").get()
require(version.toString().matches(Regex("\\d+\\.\\d+\\.\\d+(?:-[0-9A-Za-z][0-9A-Za-z.-]*)?"))) {
    "Use a three-part IDE plugin version, optionally followed by a prerelease suffix."
}

// Each distribution recompiles its FIR/UI adapters and owns its test caches.
// Keep the baseline package intact while validating another installed SDK.
val ideVariant = providers.gradleProperty("kotlinWinRT.ide.variant").orNull
val androidStudioSdk = ideVariant?.startsWith("as-") == true
val ideBuildLine = providers.provider {
    intellijPlatform.productInfo.buildNumber.substringBefore('.').also {
        val major = it.toIntOrNull()
        require(major != null && major >= 262) { "This adapter requires IntelliJ Platform 262 or newer (found $it)." }
    }
}
// Starting with 263 the platform exposes JNA through a separate bundled module.
val separateJna = ideBuildLine.map { it.toInt() >= 263 }

repositories {
    mavenCentral()
    intellijPlatform { defaultRepositories() }
}

dependencies {
    implementation(project(":ide-model"))
    // The isolated FIR jar already owns the metadata/runtime model classes.
    // UI code must consume that same bytecode: recompiling it with Compose
    // adds $stable fields that the non-Compose copy does not have.
    implementation(project(":fir-adapter")) { isTransitive = false }
    intellijPlatform {
        val localIde = providers.gradleProperty("kotlinWinRT.ide.path")
        val sdkVersion = providers.gradleProperty("kotlinWinRT.ide.sdkVersion")
        when {
            localIde.isPresent -> local(localIde.get())
            androidStudioSdk -> androidStudio(sdkVersion.get())
            else -> intellijIdea(sdkVersion.orElse("2026.3.2").get())
        }
        bundledPlugins("com.intellij.java", "org.jetbrains.kotlin", "com.intellij.gradle")
        if (androidStudioSdk) bundledPlugin("org.jetbrains.android")
        composeUI()
        bundledModules(separateJna.map { if (it) listOf("intellij.libraries.jna") else emptyList() })
        bundledModules("intellij.platform.jewel.markdown.core", "intellij.platform.jewel.markdown.ideLafBridgeStyling")
        testFramework(TestFrameworkType.Platform)
    }
    testImplementation("junit:junit:4.13.2")
}

kotlin {
    jvmToolchain(25)
    sourceSets.named("main") {
        if (androidStudioSdk) kotlin.srcDir("src/androidStudio/kotlin")
        // Compile the packaging owner's pure Kotlin sources, as with the FIR adapter.
        // Selection, package-path checks and manifest validation have one source of truth.
        kotlin.srcDir("../callsite-contract/src/main/kotlin")
        kotlin.srcDir("../../windows-toolkit-gradle-plugin/src/main/kotlin")
        kotlin.include("io/github/composefluent/winrt/ide/**",
            "io/github/composefluent/winrt/compiler/XamlAttachedProperty.kt",
            "io/github/composefluent/windows/toolkit/gradle/AppxResourceLayout.kt",
            "io/github/composefluent/windows/toolkit/gradle/PackageResourcePaths.kt",
            "io/github/composefluent/windows/toolkit/gradle/ProjectPriManifestSupport.kt",
            "io/github/composefluent/windows/toolkit/gradle/WinAppRestoreLockfileModel.kt",
            "io/github/composefluent/windows/toolkit/gradle/WinRTNuGetMsBuildPayloadResolver.kt")
    }
    if (androidStudioSdk) sourceSets.named("test") { kotlin.srcDir("src/androidStudioTest/kotlin") }
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_25)
    }
}

// Unit-test classpaths can hide a duplicate class by loading the UI output
// first. Verify the installed artifact, whose jar ordering is IDE-owned.
val verifyPluginClassOwnership by tasks.registering {
    val archive = tasks.named<Zip>("buildPlugin").flatMap { it.archiveFile }
    dependsOn("buildPlugin")
    inputs.file(archive)
    doLast {
        val owners = mutableMapOf<String, String>()
        val duplicates = mutableListOf<String>()
        val idePackages = listOf("androidx/compose/", "org/jetbrains/jewel/", "org/jetbrains/kotlin/", "com/sun/jna/")
        ZipFile(archive.get().asFile).use { plugin ->
            plugin.entries().asSequence().filter { it.name.endsWith(".jar") && "/lib/" in it.name }.forEach { jar ->
                ZipInputStream(plugin.getInputStream(jar)).use { classes ->
                    var entry = classes.nextEntry
                    while (entry != null) {
                        val name = entry.name
                        if (name.endsWith(".class")) {
                            check(idePackages.none { name.startsWith(it) }) { "IDE class $name bundled in ${jar.name}" }
                            if (name.startsWith("io/github/composefluent/")) {
                                owners.put(name, jar.name)?.let { previous ->
                                    duplicates += "$name: $previous and ${jar.name}"
                                }
                            }
                        }
                        entry = classes.nextEntry
                    }
                }
            }
        }
        check(owners.isNotEmpty()) { "The plugin archive contains no Kotlin WinRT classes." }
        check(duplicates.isEmpty()) { "Classes must have a single owner in the plugin archive:\n${duplicates.joinToString("\n")}" }
    }
}
tasks.check { dependsOn(verifyPluginClassOwnership) }

tasks.named<KotlinCompile>("compileTestKotlin") {
    // The controlled development peer uses the runtime's real internal wire
    // reader. Keep it internal and grant friendship only to this test compiler.
    val models = project(":fir-adapter").tasks.named<Jar>("jar").flatMap { it.archiveFile }
    compilerOptions.freeCompilerArgs.add(models.map {
        "-Xfriend-paths=${layout.buildDirectory.dir("classes/kotlin/main").get().asFile.absolutePath},${it.asFile.absolutePath}"
    })
}

// IntelliJ replaces the source descriptor with patchPluginXml's output during
// processResources. Select distribution-specific dependencies before patching.
val preparePluginDescriptor by tasks.registering(Copy::class) {
    from("src/main/resources/META-INF/plugin.xml")
    into(layout.buildDirectory.dir("generated-plugin-descriptor"))
    inputs.property("androidStudioSdk", androidStudioSdk)
    inputs.property("separateJna", separateJna)
    filter { line ->
        when {
            line.contains("<!-- ANDROID_STUDIO_EXTENSION -->") ->
                if (androidStudioSdk) "    <depends optional=\"true\" config-file=\"kotlin-winrt-android-studio.xml\">org.jetbrains.android</depends>" else ""
            line.contains("intellij.libraries.jna") && !separateJna.get() -> null
            else -> line
        }
    }
}

tasks.named<PatchPluginXmlTask>("patchPluginXml") {
    dependsOn(preparePluginDescriptor)
    inputFile.set(layout.buildDirectory.file("generated-plugin-descriptor/plugin.xml"))
}

tasks.processResources {
    from("../../windows-toolkit-gradle-plugin/src/main/resources/winapp-cli.properties")
    if (!androidStudioSdk) exclude("META-INF/kotlin-winrt-android-studio.xml")
}

val toolchainDirectory = if (providers.gradleProperty("kotlin.publicationFormat").orNull == "KOTLIN_ARCHIVE")
    "repository-kar" else "repository"
val toolchainRepository = providers.gradleProperty("winrt.ide.repository").map { file(it) }
    .orElse(layout.projectDirectory.dir("../../.gradle/ide-toolchain/$toolchainDirectory").asFile)
val bundledToolchainVersion = providers.gradleProperty("kotlinWinRT.ide.toolchainVersion").orElse("0.1.0-SNAPSHOT")
val prepareToolchainVersion by tasks.registering {
    val output = layout.buildDirectory.dir("toolchain-version")
    inputs.property("version", bundledToolchainVersion)
    outputs.dir(output)
    doLast {
        output.get().file("templates/toolchain-version.txt").asFile.apply {
            parentFile.mkdirs()
            writeText(bundledToolchainVersion.get())
        }
    }
}
tasks.processResources {
    from(prepareToolchainVersion)
    from("../compiler-versions.properties") { into("templates") }
}
val bundleWinRTToolchain by tasks.registering(Zip::class) {
    val producer = gradle.includedBuild("winrt-toolchain")
    dependsOn(producer.task(":publishPluginMavenPublicationToIdeToolchainRepository"),
        producer.task(":publishKotlinWindowsToolkitPluginMarkerMavenPublicationToIdeToolchainRepository"))
    listOf("winrt-runtime:contracts", "winrt-runtime", "winrt-authoring").forEach { module ->
        dependsOn(producer.task(":$module:publishAllPublicationsToIdeToolchainRepository"))
    }
    dependsOn(producer.task(":publishToolchainLibrariesToIdeToolchainRepository"))
    archiveFileName.set("toolchain.zip")
    destinationDirectory.set(layout.buildDirectory.dir("bundled-toolchain/templates"))
    from(toolchainRepository) {
        into("repository")
        // Do not leak old local snapshot/release publications into a new ZIP.
        include("**/${bundledToolchainVersion.get()}/**")
    }
    from(layout.projectDirectory.dir("../..")) {
        include("gradlew", "gradlew.bat", "gradle/wrapper/gradle-wrapper.jar", "gradle/wrapper/gradle-wrapper.properties")
    }
    // Keep just the most recently published timestamp for each SNAPSHOT, so
    // rebuilding distributions does not accumulate old toolchains in the ZIP.
    eachFile {
        if (relativePath.segments.firstOrNull() == "repository" && name.matches(Regex(".*-\\d{8}\\.\\d{6}-\\d+.*"))) {
            val metadata = file.parentFile.resolve("maven-metadata.xml")
            if (metadata.isFile) {
                val current = Regex("<value>([^<]+)</value>").find(metadata.readText())?.groupValues?.get(1)
                if (current != null && current !in name) exclude()
            }
        }
    }
}
// The tooling publisher also builds this physical model module. Finish its
// output cleanup before the IDE variant's producer checks/reuses its classes.
project(":ide-model").tasks.configureEach { mustRunAfter(bundleWinRTToolchain) }
tasks.processResources { from(bundleWinRTToolchain.map { it.destinationDirectory.dir("..") }) }

// Maven publication timestamps and ZIP headers do not change the compiler/runtime.
// Keep the exact archive checksum separately; reuse keys cover every payload and
// dependency descriptor, excluding only publication routing/checksum metadata.
fun toolchainContentIdentity(archive: java.io.File): String {
    val entries = sortedMapOf<String, String>()
    ZipFile(archive).use { zip ->
        zip.entries().asSequence().filterNot { it.isDirectory }.forEach { entry ->
            val name = entry.name.substringAfterLast('/')
            if (name.startsWith("maven-metadata") || name.endsWith(".sha1") ||
                name.endsWith(".sha256") || name.endsWith(".sha512") || name.endsWith(".md5")) return@forEach
            val path = entry.name.replace(Regex("-\\d{8}\\.\\d{6}-\\d+(?=[.-])"), "-SNAPSHOT")
            val hash = MessageDigest.getInstance("SHA-256")
            zip.getInputStream(entry).use { stream ->
                val buffer = ByteArray(65536)
                while (true) {
                    val count = stream.read(buffer)
                    if (count < 0) break
                    hash.update(buffer, 0, count)
                }
            }
            check(entries.put(path, HexFormat.of().formatHex(hash.digest())) == null) {
                "Ambiguous toolchain publication: $path"
            }
        }
    }
    val hash = MessageDigest.getInstance("SHA-256")
    hash.update("toolchain-content-v1\n".toByteArray())
    entries.forEach { (path, digest) -> hash.update("$path\u0000$digest\n".toByteArray()) }
    return HexFormat.of().formatHex(hash.digest())
}

val verifyToolchainContentIdentity by tasks.registering {
    doLast {
        val directory = temporaryDir
        fun archive(name: String, stamp: String, payload: String = "compiler", pom: String = "dependencies",
                    kar: String = "native") =
            directory.resolve(name).also { file ->
                ZipOutputStream(file.outputStream()).use { zip ->
                    mapOf("repository/a/1-SNAPSHOT/a-1-$stamp.jar" to payload,
                        "repository/a/1-SNAPSHOT/a-1-$stamp.kar.xz" to kar,
                        "repository/a/1-SNAPSHOT/a-1-$stamp.kar.xz.sha256" to stamp,
                        "repository/a/1-SNAPSHOT/a-1-$stamp.pom" to pom,
                        "repository/a/1-SNAPSHOT/maven-metadata.xml" to stamp,
                        "repository/a/1-SNAPSHOT/a-1-$stamp.jar.sha1" to stamp).forEach { (path, text) ->
                        zip.putNextEntry(ZipEntry(path)); zip.write(text.toByteArray()); zip.closeEntry()
                    }
                }
            }
        val baseline = toolchainContentIdentity(archive("first.zip", "20261025.120000-1"))
        check(baseline == toolchainContentIdentity(archive("republished.zip", "20261026.130000-2")))
        check(baseline != toolchainContentIdentity(archive("compiler-changed.zip", "20261026.130000-2", payload = "new compiler")))
        check(baseline != toolchainContentIdentity(archive("native-changed.zip", "20261026.130000-2", kar = "new native")))
        check(baseline != toolchainContentIdentity(archive("dependencies-changed.zip", "20261026.130000-2", pom = "new dependency")))
    }
}

tasks.check { dependsOn(verifyToolchainContentIdentity) }

// The bundle is immutable inside a plugin distribution. Compute its identity at
// packaging time, rather than inflating and hashing it during every IDE startup.
val prepareToolchainIdentity by tasks.registering {
    val archive = bundleWinRTToolchain.flatMap { it.archiveFile }
    val output = layout.buildDirectory.dir("toolchain-identity")
    inputs.file(archive)
    outputs.dir(output)
    doLast {
        val hash = MessageDigest.getInstance("SHA-256")
        archive.get().asFile.inputStream().use { stream ->
            val buffer = ByteArray(65536)
            while (true) {
                val count = stream.read(buffer)
                if (count < 0) break
                hash.update(buffer, 0, count)
            }
        }
        output.get().file("templates/toolchain-sha256.txt").asFile.apply {
            parentFile.mkdirs()
            writeText(HexFormat.of().formatHex(hash.digest()))
        }
        output.get().file("templates/toolchain-content-sha256.txt").asFile.writeText(toolchainContentIdentity(archive.get().asFile))
    }
}
tasks.processResources {
    from(prepareToolchainIdentity)
    // Ship the verified CLI starter verbatim, without caches or local SDK files.
    from("../../winrt-samples/kotlin-toolchain-sample") {
        include("project.yaml", "kotlin.bat", "*/module.yaml", "winrt/plugin.yaml", "*/src/*.kt", "shared/test/*.kt")
        into("templates/toolchain")
    }
}


tasks.named<PrepareSandboxTask>("prepareTestSandbox") {
    // The installed unified IDEA also bundles commercial startup services.
    // Platform tests exercise only this plugin and its declared dependencies.
    disabledPlugins.add("com.intellij.modules.ultimate")
}

tasks.withType<Test>().configureEach {
    val pluginJar = tasks.named<ComposedJarTask>("composedJar")
    dependsOn(pluginJar)
    systemProperty("winrt.ide.pluginJar", pluginJar.flatMap { it.archiveFile }.get().asFile.absolutePath)
    // Native import indexes the real SDK and included toolchain alongside the
    // distribution's own plugins; a light fixture's 2 GiB budget is insufficient.
    if (providers.gradleProperty("winrt.ide.importProject").isPresent || providers.gradleProperty("winrt.ide.sdkPreviewProject").isPresent || providers.gradleProperty("winrt.ide.restartProject").isPresent || providers.gradleProperty("winrt.ide.nativeRestartProject").isPresent) maxHeapSize = "4g"
    // BasePlatformTestCase is JUnit 3; its runner reports JUnit 4 assumptions
    // as failures. Keep optional real-toolchain fixtures out until configured.
    if (!providers.gradleProperty("winrt.ide.importProject").isPresent) exclude("**/WinRTGradleImportTest.class")
    if (!providers.gradleProperty("winrt.ide.sdkPreviewProject").isPresent) exclude("**/WinRTPreviewLaunchIntegrationTest.class")
    if (!providers.gradleProperty("winrt.ide.restartProject").isPresent) exclude("**/WinRTApplicationRestartIntegrationTest.class")
    if (!providers.gradleProperty("winrt.ide.nativeRestartProject").isPresent) exclude("**/WinRTNativeRestartIntegrationTest.class")
    providers.gradleProperty("winrt.ide.nativeRestartProject").orNull?.let { systemProperty("winrt.ide.nativeRestartProject", it) }
    providers.gradleProperty("winrt.ide.restartProject").orNull?.let { systemProperty("winrt.ide.restartProject", it) }
    if (!providers.gradleProperty("winrt.ide.templateOutput").isPresent) exclude("**/WinRTTemplateGenerationTest.class")
    if (!providers.gradleProperty("winrt.ide.xamlInput").isPresent || !providers.gradleProperty("winrt.ide.xamlCompiler").isPresent)
        exclude("**/WinUIXamlDocumentCompilerTest.class")
    if (!providers.gradleProperty("winrt.ide.xamlInput").isPresent) exclude("**/WinUIXamlSdkSemanticsTest.class")
    systemProperty("winrt.ide.toolchain", rootProject.projectDir.resolve("../..").canonicalPath)
    providers.gradleProperty("winrt.ide.templateOutput").orNull?.let { systemProperty("winrt.ide.templateOutput", it) }
    providers.gradleProperty("winrt.ide.xamlInput").orNull?.let { systemProperty("winrt.ide.xamlInput", it) }
    providers.gradleProperty("winrt.ide.xamlCompiler").orNull?.let { systemProperty("winrt.ide.xamlCompiler", it) }
    providers.gradleProperty("winrt.ide.hotReloadSession").orNull?.let { systemProperty("winrt.ide.hotReloadSession", it) }
    providers.gradleProperty("winrt.ide.previewSession").orNull?.let { systemProperty("winrt.ide.previewSession", it) }
    providers.gradleProperty("winrt.ide.uwpPreviewSession").orNull?.let { systemProperty("winrt.ide.uwpPreviewSession", it) }
    providers.gradleProperty("winrt.ide.liveCompositionSession").orNull?.let { systemProperty("winrt.ide.liveCompositionSession", it) }
    providers.gradleProperty("winrt.ide.uwpCompositionSession").orNull?.let { systemProperty("winrt.ide.uwpCompositionSession", it) }
    providers.gradleProperty("winrt.ide.uwpSdkPreviewSession").orNull?.let { systemProperty("winrt.ide.uwpSdkPreviewSession", it) }
    listOf("winrt.ide.nativeDebugLldb", "winrt.ide.nativeDebugKonanHome").forEach { name ->
        providers.gradleProperty(name).orNull?.let { systemProperty(name, it) }
    }
    systemProperty("winrt.ide.nativeDebugHeader", file("../../winrt-runtime/src/nativeInterop/cinterop/kotlin_winrt_debug.h").absolutePath)
    providers.gradleProperty("winrt.ide.uwpHotReloadSession").orNull?.let { systemProperty("winrt.ide.uwpHotReloadSession", it) }
    providers.gradleProperty("winrt.ide.sdkPreviewSession").orNull?.let { systemProperty("winrt.ide.sdkPreviewSession", it) }
    providers.gradleProperty("winrt.ide.sdkPreviewProject").orNull?.let { systemProperty("winrt.ide.sdkPreviewProject", it) }
    providers.gradleProperty("winrt.ide.previewOutput").orNull?.let { systemProperty("winrt.ide.previewOutput", it) }
    providers.gradleProperty("winrt.ide.uiScreenshotDirectory").orNull?.let { systemProperty("winrt.ide.uiScreenshotDirectory", it) }
    providers.gradleProperty("winrt.ide.hotReloadResourcesSession").orNull?.let { systemProperty("winrt.ide.hotReloadResourcesSession", it) }
    providers.gradleProperty("winrt.ide.hotReloadResourcesSource").orNull?.let { systemProperty("winrt.ide.hotReloadResourcesSource", it) }
    providers.gradleProperty("winrt.ide.hotReloadAttachedSession").orNull?.let { systemProperty("winrt.ide.hotReloadAttachedSession", it) }
    providers.gradleProperty("winrt.ide.hotReloadGraphSession").orNull?.let { systemProperty("winrt.ide.hotReloadGraphSession", it) }
    providers.gradleProperty("winrt.ide.hotReloadGraphSource").orNull?.let { systemProperty("winrt.ide.hotReloadGraphSource", it) }
    providers.gradleProperty("winrt.ide.importProject").orNull?.let { systemProperty("winrt.ide.importProject", it) }
    providers.gradleProperty("winrt.ide.importPhase").orNull?.let { systemProperty("winrt.ide.importPhase", it) }
    providers.gradleProperty("winrt.ide.recoveredHotReloadSession").orNull?.let { systemProperty("winrt.ide.recoveredHotReloadSession", it) }
}

intellijPlatform {
    if (ideVariant != null) sandboxContainer.set(layout.projectDirectory.dir(".intellijPlatform/sandbox/$ideVariant"))
    // Compose owns the UI; there are no IntelliJ .form files or Java classes.
    instrumentCode = false
    pluginConfiguration {
        id = "io.github.composefluent.winrt.ide"
        name = "Kotlin WinRT"
        ideaVersion {
            sinceBuild.set(ideBuildLine)
            // Leave until-build open-ended per JetBrains guidance so IDE updates
            // do not immediately block the plugin as incompatible.
            untilBuild.set(provider { null })
        }
    }
}
