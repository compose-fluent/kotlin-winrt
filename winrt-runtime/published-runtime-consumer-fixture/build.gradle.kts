import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.Properties
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream
import org.tukaani.xz.XZInputStream
import org.gradle.api.artifacts.Configuration
import org.gradle.api.artifacts.component.ModuleComponentIdentifier
import org.gradle.api.artifacts.component.ProjectComponentIdentifier
import org.jetbrains.kotlin.gradle.tasks.KotlinJvmCompile
import org.jetbrains.kotlin.gradle.tasks.KotlinNativeCompile

buildscript {
    repositories { mavenCentral() }
    dependencies { classpath("org.tukaani:xz:1.9") }
}

plugins {
    kotlin("multiplatform") version "2.5.0"
}

val runtimeCoordinate = providers.gradleProperty("kotlinWinRT.test.coordinate").get()
val publicationRepository = file(providers.gradleProperty("kotlinWinRT.test.repository").get()).canonicalFile
val archivePublication = providers.gradleProperty("kotlinWinRT.test.archive").orNull.toBoolean()

configurations.configureEach {
    resolutionStrategy.useGlobalDependencySubstitutionRules = false
    resolutionStrategy.cacheChangingModulesFor(0, "seconds")
}

kotlin {
    // This fixture inspects the runtime's own ABI helpers from both source sets.
    compilerOptions.optIn.add("io.github.composefluent.winrt.runtime.InternalWinRTApi")
    jvm()
    mingwX64 {
        binaries.executable {
            entryPoint = "io.github.composefluent.winrt.runtime.consumer.main"
        }
    }

    sourceSets {
        commonMain.dependencies {
            implementation(runtimeCoordinate)
        }
    }
}

fun ByteArray.containsSequence(sequence: ByteArray): Boolean {
    if (sequence.isEmpty()) return true
    if (size < sequence.size) return false
    for (start in 0..size - sequence.size) {
        var matches = true
        for (offset in sequence.indices) {
            if (this[start + offset] != sequence[offset]) {
                matches = false
                break
            }
        }
        if (matches) return true
    }
    return false
}

fun File.sha256(): String = MessageDigest.getInstance("SHA-256")
    .digest(readBytes())
    .joinToString("") { byte -> "%02x".format(byte) }

fun File.binaryEntries(): Sequence<Pair<String, ByteArray>> = sequence {
    if (isDirectory) {
        walkTopDown()
            .filter(File::isFile)
            .sortedBy { file -> file.relativeTo(this@binaryEntries).invariantSeparatorsPath }
            .forEach { file ->
                yield(file.relativeTo(this@binaryEntries).invariantSeparatorsPath to file.readBytes())
            }
    } else if (extension == "jar" || extension == "klib") {
        ZipFile(this@binaryEntries).use { archive ->
            val entries = buildList {
                val enumeration = archive.entries()
                while (enumeration.hasMoreElements()) {
                    add(enumeration.nextElement())
                }
            }.sortedBy { entry -> entry.name }
            for (entry in entries) {
                if (!entry.isDirectory) {
                    yield(entry.name to archive.getInputStream(entry).use { it.readBytes() })
                }
            }
        }
    } else {
        yield(name to readBytes())
    }
}

fun File.assertMarkersAbsent(description: String, markers: Set<String>, entryFilter: (String) -> Boolean = { true }) {
    val markerBytes = markers.associateWith(String::encodeToByteArray)
    val match = binaryEntries()
        .filter { (entryName, _) -> entryFilter(entryName) }
        .firstNotNullOfOrNull { (entryName, bytes) ->
            markerBytes.entries.firstOrNull { (_, marker) -> bytes.containsSequence(marker) }
                ?.let { (marker, _) -> entryName to marker }
        }
    check(match == null) {
        "Forbidden marker '${match!!.second}' escaped into $description at ${absolutePath}!/${match.first}."
    }
}

private val winrtPluginMarkers = setOf(
    "io.github.composefluent.winrt.compiler",
    "io.github.composefluent.winrt.compiler.callsites",
    "KotlinWinRTCompilerPlugin",
    "WinRTProjectionCallSiteCompilerPlugin",
    "winrt-compiler-plugin",
    "callsite-lowering",
)

private fun String.containsWinRTPluginMarker(): Boolean =
    winrtPluginMarkers.any { marker -> contains(marker, ignoreCase = true) }

fun Configuration.artifactEvidence(): List<String> = incoming.artifacts.artifacts
    .map { artifact -> "${artifact.id.componentIdentifier}|${artifact.file.name}" }
    .sorted()

fun Configuration.assertNoWinRTPluginArtifacts(): List<String> = artifactEvidence().also { evidence ->
    check(evidence.none(String::containsWinRTPluginMarker)) {
        "A WinRT compiler/Gradle plugin artifact escaped into $name: $evidence"
    }
}

// Gradle may use the variant name (e.g. mingwX64Cinterop-winrtStringMain) in its
// cache even though Maven published a -cinterop-winrtString classifier.
fun File.hasRuntimeKlibIdentity(interop: String? = null): Boolean = ZipFile(this).use { archive ->
    val manifest = checkNotNull(archive.getEntry("default/manifest")) { "Missing KLIB manifest in $name." }
    val properties = Properties()
    archive.getInputStream(manifest).use { properties.load(it) }
    val suffix = interop?.let { "-cinterop-$it" }.orEmpty()
    properties.getProperty("unique_name") == "io.github.compose-fluent:winrt-runtime$suffix" &&
        properties.getProperty("interop", "false").toBooleanStrict() == (interop != null)
}

fun Configuration.runtimeArtifact(extension: String): Pair<ModuleComponentIdentifier, File> {
    val candidates = incoming.artifacts.artifacts.mapNotNull { artifact ->
        val component = artifact.id.componentIdentifier as? ModuleComponentIdentifier ?: return@mapNotNull null
        if (
            component.group == "io.github.compose-fluent" &&
            component.module.startsWith("winrt-runtime") &&
            !component.module.startsWith("winrt-runtime-contracts") &&
            artifact.file.extension.equals(extension, ignoreCase = true)
        ) {
            component to artifact.file
        } else {
            null
        }
    }.filter { (_, file) -> extension != "klib" || file.hasRuntimeKlibIdentity() }
    check(candidates.size == 1) {
        "Expected one published primary $extension runtime artifact in $name, found ${candidates.map { it.second.name }}."
    }
    return candidates.single()
}

fun Configuration.runtimeCInteropArtifact(cinteropName: String): Pair<ModuleComponentIdentifier, File> {
    val candidates = incoming.artifacts.artifacts.mapNotNull { artifact ->
        val component = artifact.id.componentIdentifier as? ModuleComponentIdentifier ?: return@mapNotNull null
        if (
            component.group == "io.github.compose-fluent" &&
            component.module.startsWith("winrt-runtime") &&
            artifact.file.extension.equals("klib", ignoreCase = true) &&
            artifact.file.hasRuntimeKlibIdentity(cinteropName)
        ) {
            component to artifact.file
        } else {
            null
        }
    }
    check(candidates.size == 1) {
        "Expected one published $cinteropName cinterop KLIB in $name, found ${candidates.map { it.second.name }}."
    }
    return candidates.single()
}

fun Configuration.assertPublishedRuntimeGraph() {
    val components = incoming.resolutionResult.allComponents.map { it.id }
    val projectComponents = components.filterIsInstance<ProjectComponentIdentifier>()
    check(projectComponents.all { component ->
        component.projectPath == project.path && component.projectName == project.name
    }) {
        "Project dependency or composite substitution escaped into $name: $projectComponents"
    }
    val modules = components.filterIsInstance<ModuleComponentIdentifier>()
    check(modules.any { it.group == "io.github.compose-fluent" && it.module.startsWith("winrt-runtime") }) {
        "Published runtime module is absent from $name: $modules"
    }
    check(modules.any { it.group == "io.github.compose-fluent" && it.module.startsWith("winrt-runtime-contracts") }) {
        "Published runtime value contracts are absent from $name: $modules"
    }
    check(modules.none { component ->
        component.group == "io.github.compose-fluent" &&
            (component.module.contains("compiler-plugin") || component.module.contains("gradle-plugin") || component.module.contains("callsite-lowering"))
    }) {
        "A WinRT plugin dependency escaped into $name: $modules"
    }
}

fun File.assertMatchesPublicationRepository(description: String): File {
    if (archivePublication && extension == "klib") {
        // KGP reconstructs a ZIP for each KLIB. Compare every entry with the
        // isolated Maven archive, independently of ZIP order and timestamps.
        val archive = publicationRepository.walkTopDown().single {
            it.name.endsWith(".kar.xz") && it.parentFile.parentFile.name == "winrt-runtime"
        }
        val entries = binaryEntries().toMap()
        val manifest = Properties().apply { entries.getValue("default/manifest").inputStream().use(::load) }
        val module = manifest.getProperty("unique_name").substringAfter(':')
        val prefix = if (manifest.getProperty("interop").toBoolean())
            "cinterop/mingwX64/$module/" else "platform/mingwX64/"
        val matched = mutableSetOf<String>()
        ZipInputStream(XZInputStream(archive.inputStream().buffered())).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                if (entry.isDirectory || !entry.name.startsWith(prefix)) continue
                val path = entry.name.removePrefix(prefix)
                check(matched.add(path) && zip.readBytes().contentEquals(entries[path])) {
                    "$description differs from $archive!/${entry.name}"
                }
            }
        }
        check(matched == entries.keys) { "$description has unexpected entries: ${entries.keys - matched}" }
        return archive
    }
    val hash = sha256()
    val publicationMatch = publicationRepository.walkTopDown()
        .filter(File::isFile)
        .firstOrNull { candidate -> candidate.extension == extension && candidate.sha256() == hash }
    check(publicationMatch != null) {
        "$description ${absolutePath} does not match any artifact in isolated repository ${publicationRepository.absolutePath}."
    }
    return publicationMatch
}

fun runProcess(vararg command: String): String {
    val output = ByteArrayOutputStream()
    val errors = ByteArrayOutputStream()
    val process = ProcessBuilder(*command).redirectErrorStream(false).start()
    process.inputStream.copyTo(output)
    process.errorStream.copyTo(errors)
    check(process.waitFor() == 0) {
        "Command failed (${command.joinToString(" ")}): ${errors.toString(Charsets.UTF_8)}"
    }
    return output.toString(Charsets.UTF_8)
}

fun javap(classpath: String, vararg arguments: String): String {
    val executable = File(System.getProperty("java.home"), "bin/javap.exe")
    check(executable.isFile) { "Missing javap at ${executable.absolutePath}." }
    return runProcess(executable.absolutePath, "-classpath", classpath, *arguments)
}

val nativeKlibTool = file(extra["konanHome"] as String).resolve("bin/klib.bat")

fun dumpKlibIr(executable: File, klib: File): String {
    check(executable.isFile) { "Missing Kotlin/Native klib tool at ${executable.absolutePath}." }
    return runProcess("cmd", "/c", executable.absolutePath, "dump-ir", klib.absolutePath)
}

// Both fixed scalar routes inline a call to the published packed-read helper.
// Pin the enclosing functions as well as the number of calls so moving a call
// into unrelated consumer code cannot satisfy this boundary check.
fun verifyPublishedNativeScalars(ir: String, localMarkers: Set<String>) {
    val runtime = "io.github.composefluent.winrt.runtime"
    val packed = "CALL '$runtime/winRTNativeReadPacked32|winRTNativeReadPacked32($runtime.ComObjectReference;kotlin.Int){}[0]'"
    val lines = ir.lines()
    check(lines.count { packed in it } == 2)
    for ((getter, owner) in mapOf("getInt32" to "consumePublishedInlineInt32", "getBoolean" to "consumeRuntimeOwnedWrappers")) {
        val signature = "$runtime/WinRTProjectionIntrinsic.$getter|$getter($runtime.ComObjectReference;kotlin.Int){}[0]"
        check("CALL '$signature'" !in ir)
        val start = lines.indices.single { lines[it].trim() == "inlinedFunctionSymbol: $signature" }
        check("FUN name:$owner " in lines.take(start).last { it.trimStart().startsWith("FUN name:") })
        val indent = lines[start].takeWhile(Char::isWhitespace)
        val body = lines.drop(start).takeWhile { it.isBlank() || it.startsWith(indent) }
        check(body.count { packed in it } == 1) { "Missing runtime packed read inside $getter." }
    }
    check(localMarkers.none(ir::contains)) { "A consumer-local ABI implementation escaped into Native IR." }
    check("CALL '$runtime/ManagedComHostState.completeBorrowedCallStateTransition|" in ir)
}

val verifyPublishedRuntimeBoundary by tasks.registering {
    group = "verification"
    description = "Inspects the isolated published runtime and plugin-free JVM/mingwX64 consumer boundary."
    dependsOn("compileKotlinJvm", "linkReleaseExecutableMingwX64")

    doLast {
        check(!pluginManager.hasPlugin("io.github.compose-fluent.windows-toolkit"))
        check(!pluginManager.hasPlugin("io.github.composefluent.winrt"))

        val compilerArguments = buildList {
            tasks.withType<KotlinJvmCompile>().forEach { task -> addAll(task.compilerOptions.freeCompilerArgs.get()) }
            tasks.withType<KotlinNativeCompile>().forEach { task -> addAll(task.compilerOptions.freeCompilerArgs.get()) }
        }
        check(compilerArguments.none(String::containsWinRTPluginMarker)) {
            "WinRT compiler-plugin arguments escaped into the consumer: $compilerArguments"
        }

        val jvmConfiguration = configurations.getByName("jvmCompileClasspath")
        val jvmRuntimeConfiguration = configurations.getByName("jvmRuntimeClasspath")
        val nativeConfiguration = configurations.getByName("mingwX64CompileKlibraries")
        for (configuration in listOf(jvmConfiguration, jvmRuntimeConfiguration, nativeConfiguration)) {
            configuration.assertPublishedRuntimeGraph()
            val unexpected = configuration.artifactEvidence().filter {
                it.startsWith("androidx.collection:") || it.startsWith("androidx.annotation:")
            }
            check(unexpected.isEmpty()) { "Unexpected dependencies in ${configuration.name}: $unexpected" }
        }
        val jvmGraph = jvmRuntimeConfiguration.artifactEvidence()
        val nativeGraph = nativeConfiguration.artifactEvidence()

        val compilerPluginConfigurations = configurations
            .filter { configuration ->
                configuration.isCanBeResolved &&
                    configuration.name.contains("compilerPluginClasspath", ignoreCase = true)
            }
        check(compilerPluginConfigurations.isNotEmpty()) {
            "No Kotlin compiler-plugin classpath was available for inspection."
        }
        val compilerPluginClasspathEvidence = compilerPluginConfigurations.associate { configuration ->
            configuration.name to configuration.assertNoWinRTPluginArtifacts()
        }
        val buildscriptClasspathEvidence = buildscript.configurations
            .getByName("classpath")
            .assertNoWinRTPluginArtifacts()

        val (jvmComponent, runtimeJar) = jvmConfiguration.runtimeArtifact("jar")
        val (nativeComponent, runtimeKlib) = nativeConfiguration.runtimeArtifact("klib")
        val (nativeStringInteropComponent, nativeStringInteropKlib) =
            nativeConfiguration.runtimeCInteropArtifact("winrtString")
        val (nativeComInteropComponent, nativeComInteropKlib) = nativeConfiguration.runtimeCInteropArtifact("winrtCom")
        check(nativeComponent == nativeComInteropComponent && nativeComponent == nativeStringInteropComponent)
        val publishedNativeComInteropKlib = nativeComInteropKlib.assertMatchesPublicationRepository(
            "Resolved Native WinRT COM cinterop KLIB",
        )
        val publishedJar = runtimeJar.assertMatchesPublicationRepository("Resolved JVM runtime JAR")
        val publishedKlib = runtimeKlib.assertMatchesPublicationRepository("Resolved Native runtime KLIB")
        val publishedNativeStringInteropKlib = nativeStringInteropKlib.assertMatchesPublicationRepository(
            "Resolved Native WinRT string cinterop KLIB",
        )
        val nativeStringInteropManifest = nativeStringInteropKlib.binaryEntries()
            .single { (entryName, _) -> entryName == "default/manifest" }
            .second
            .decodeToString()
        check(nativeStringInteropManifest.lineSequence().any { it == "linkerOpts=-lruntimeobject" }) {
            "Published Native WinRT string cinterop does not propagate -lruntimeobject."
        }

        val runtimePlaceholderMarkers = setOf(
            "Lowered while building winrt-runtime",
            "TODO()",
        )
        val ownerPlaceholderMarkers = runtimePlaceholderMarkers + "NotImplementedError"
        runtimeJar.assertMarkersAbsent(
            "published JVM runtime call-site owner",
            ownerPlaceholderMarkers,
        ) { entry -> entry.endsWith("/WinRTProjectionIntrinsic.class") }
        runtimeKlib.assertMarkersAbsent("published Native runtime KLIB", runtimePlaceholderMarkers)

        val consumerClassDirectory = layout.buildDirectory.dir("classes/kotlin/jvm/main").get().asFile
        val consumerClass = consumerClassDirectory.resolve(
            "io/github/composefluent/winrt/runtime/consumer/PublishedRuntimeConsumerKt.class",
        )
        check(consumerClass.isFile) { "Missing JVM consumer bytecode at ${consumerClass.absolutePath}." }
        consumerClass.assertMarkersAbsent("JVM consumer bytecode", ownerPlaceholderMarkers + setOf(
            "KotlinWinRTCompilerPlugin",
            "WinRTProjectionCallSiteCompilerPlugin",
        ))

        val consumerBytecode = javap(
            "${consumerClassDirectory.absolutePath}${File.pathSeparator}${runtimeJar.absolutePath}",
            "-c",
            "-p",
            "io.github.composefluent.winrt.runtime.consumer.PublishedRuntimeConsumerKt",
        )
        listOf(
            "WinRTProjectionIntrinsic.setString:(Lio/github/composefluent/winrt/runtime/ComObjectReference;ILjava/lang/String;)V",
            "WinRTProjectionIntrinsic.getString:(Lio/github/composefluent/winrt/runtime/ComObjectReference;I)Ljava/lang/String;",
            "WinRTManagedProjectionStateAccess.winRTManagedProjectionState",
            "WinRTManagedProjectionState.tryAcquireCallLease",
            "CompactCallLease.release:",
            "WinRTInspectableComObject.endStaticCallLease:",
        ).forEach { expectedCall ->
            check(consumerBytecode.contains(expectedCall)) {
                "JVM consumer bytecode does not contain the ordinary published-runtime call $expectedCall."
            }
        }
        val localLoweringMarkers = setOf(
            "WinRTJvmFfmDowncallHandles",
            "MethodHandle.invokeExact:",
            "acquireNativeScalarScratchFrame",
            "NativeScalarScratchFrame",
            "NativeHStringReferenceFrame",
            "acquireInitializedNativeHStringReferenceFrame",
            "ComVtableInvoker",
            "confinedScope",
            "allocateBytes",
        )
        check(localLoweringMarkers.none(consumerBytecode::contains)) {
            "A consumer-local ABI backend escaped into JVM bytecode."
        }
        val consumerMethods = consumerBytecode.split(Regex("(?m)^  public static final "))
        val packedOwner = "io/github/composefluent/winrt/runtime/ComCallLifetime_jvmKt"
        val packedCall = "$packedOwner.winRTJvmReadPacked32:(Lio/github/composefluent/winrt/runtime/ComObjectReference;I)I"
        for (method in listOf("consumePublishedInlineInt32", "consumeRuntimeOwnedWrappers")) {
            val body = consumerMethods.single { it.substringBefore('(').endsWith(" $method") }
            check(body.lineSequence().count { packedCall in it } == 1) { "Missing runtime packed read in $method." }
        }
        check("WinRTProjectionIntrinsic.getInt32:" !in consumerBytecode)
        check("WinRTProjectionIntrinsic.getBoolean:" !in consumerBytecode)
        ZipFile(runtimeJar).use { check(it.getEntry("$packedOwner.class") != null) }
        check(!consumerClassDirectory.resolve("$packedOwner.class").exists())
        check("releaseWinRTManagedProjectionCallLease" !in consumerBytecode &&
            "releaseManagedCall" !in consumerBytecode) {
            "The published managed call-lease release wrapper was not fully inlined into the JVM consumer."
        }

        val runtimeOwnerBytecode = javap(
            runtimeJar.absolutePath,
            "-v",
            "-p",
            "io.github.composefluent.winrt.runtime.WinRTProjectionIntrinsic",
        )
        // JVM omits binary annotation instances whose arguments are all defaults after IR lowering.
        // The compiled owner still has exactly one public method per fixed runtime-owned route.
        val catalogCount = runtimeOwnerBytecode.lineSequence().count { line ->
            line.startsWith("  public final ") && line.endsWith(';')
        }
        check(catalogCount == 18) { "Published runtime-owned catalog count is $catalogCount, expected 18." }
        check("descriptor=" !in runtimeOwnerBytecode && "v4|" !in runtimeOwnerBytecode) {
            "Published runtime-owned CallSites still contain the obsolete serialized descriptor payload."
        }

        val consumerKlib = layout.buildDirectory.dir(
            "classes/kotlin/mingwX64/main/klib/${project.name}",
        ).get().asFile
        check(consumerKlib.isDirectory) { "Missing compiled Native consumer KLIB at ${consumerKlib.absolutePath}." }
        consumerKlib.assertMarkersAbsent(
            "compiled Native consumer KLIB",
            ownerPlaceholderMarkers + winrtPluginMarkers + (localLoweringMarkers - "ComVtableInvoker"),
        )
        consumerKlib.assertMarkersAbsent("compiled Native consumer KLIB", setOf("ComVtableInvoker")) {
            it != "default/ir/strings.knt"
        }
        val nativeConsumerIr = dumpKlibIr(nativeKlibTool, consumerKlib)
        listOf(
            "CALL 'io.github.composefluent.winrt.runtime/WinRTProjectionIntrinsic.setString|setString(io.github.composefluent.winrt.runtime.ComObjectReference;kotlin.Int;kotlin.String){}[0]'",
            "CALL 'io.github.composefluent.winrt.runtime/WinRTProjectionIntrinsic.getString|getString(io.github.composefluent.winrt.runtime.ComObjectReference;kotlin.Int){}[0]'",
            "CALL 'io.github.composefluent.winrt.runtime.consumer/consumeRuntimeOwnedWrappers|consumeRuntimeOwnedWrappers(io.github.composefluent.winrt.runtime.ComObjectReference;kotlin.Int){}[0]'",
            "CALL 'io.github.composefluent.winrt.runtime.consumer/consumePublishedManagedCallLease|consumePublishedManagedCallLease(kotlin.Any){}[0]'",
        ).forEach { expectedCall ->
            check(nativeConsumerIr.contains(expectedCall)) {
                "Native consumer IR does not contain the ordinary published-runtime call $expectedCall."
            }
        }
        verifyPublishedNativeScalars(nativeConsumerIr, localLoweringMarkers)

        val nativeExecutable = layout.buildDirectory.dir("bin/mingwX64/releaseExecutable").get().asFile
            .walkTopDown()
            .filter(File::isFile)
            .singleOrNull { it.extension.equals("exe", ignoreCase = true) }
        check(nativeExecutable != null) { "Missing linked mingwX64 consumer executable." }
        nativeExecutable.assertMarkersAbsent(
            "linked mingwX64 consumer executable",
            runtimePlaceholderMarkers + setOf(
                "KotlinWinRTCompilerPlugin",
                "WinRTProjectionCallSiteCompilerPlugin",
                "winrt-compiler-plugin",
            ),
        )
        val nativeBytes = nativeExecutable.readBytes()
        check(nativeBytes.size >= 2 && nativeBytes[0] == 'M'.code.toByte() && nativeBytes[1] == 'Z'.code.toByte()) {
            "Native final artifact is not a PE executable."
        }
        check(nativeBytes.containsSequence("published-runtime-only-consumer".toByteArray(Charsets.UTF_16LE))) {
            "Native final artifact does not retain the statically referenced consumer boundary."
        }
        check(nativeBytes.containsSequence("WindowsDeleteString".encodeToByteArray())) {
            "Native final artifact does not retain the direct WindowsDeleteString import."
        }
        check(nativeBytes.containsSequence("ManagedComHostState#completeBorrowedCallStateTransition".encodeToByteArray())) {
            "Native final artifact does not retain the managed call-lease lifetime state machine."
        }
        listOf(
            "releaseWinRTManagedProjectionCallLease",
            "releaseManagedCall",
            "endStaticCallLease",
            "ManagedComHostState#endBorrowedCall(",
        ).forEach { wrapper ->
            check(!nativeBytes.containsSequence(wrapper.encodeToByteArray())) {
                "The published managed call-lease wrapper '$wrapper' survived Native final linking."
            }
        }

        val reportDirectory = layout.buildDirectory.dir("reports/optimization-19.8").get().asFile
        reportDirectory.mkdirs()
        reportDirectory.resolve("jvm-bytecode.txt").writeText(consumerBytecode)
        reportDirectory.resolve("native-consumer-ir.txt").writeText(nativeConsumerIr)
        reportDirectory.resolve("runtime-owner-bytecode.txt").writeText(runtimeOwnerBytecode)
        reportDirectory.resolve("artifact-evidence.txt").writeText(
            buildString {
                appendLine("coordinate=$runtimeCoordinate")
                appendLine("repository=${publicationRepository.absolutePath}")
                appendLine("jvmComponent=$jvmComponent")
                appendLine("jvmResolved=${runtimeJar.absolutePath}")
                appendLine("jvmPublished=${publishedJar.absolutePath}")
                appendLine("jvmSha256=${runtimeJar.sha256()}")
                appendLine("nativeComponent=$nativeComponent")
                appendLine("nativeResolved=${runtimeKlib.absolutePath}")
                appendLine("nativePublished=${publishedKlib.absolutePath}")
                appendLine("nativeSha256=${runtimeKlib.sha256()}")
                appendLine("nativeStringInteropComponent=$nativeStringInteropComponent")
                appendLine("nativeStringInteropResolved=${nativeStringInteropKlib.absolutePath}")
                appendLine("nativeStringInteropPublished=${publishedNativeStringInteropKlib.absolutePath}")
                appendLine("nativeStringInteropSha256=${nativeStringInteropKlib.sha256()}")
                appendLine("nativeComInteropPublished=${publishedNativeComInteropKlib.absolutePath}")
                appendLine("nativeComInteropSha256=${nativeComInteropKlib.sha256()}")
                appendLine("nativeExecutable=${nativeExecutable.absolutePath}")
                appendLine("nativeExecutableSha256=${nativeExecutable.sha256()}")
                appendLine("catalogCount=$catalogCount")
                appendLine("compilerArguments=$compilerArguments")
                appendLine("compilerPluginClasspaths=$compilerPluginClasspathEvidence")
                appendLine("buildscriptClasspath=$buildscriptClasspathEvidence")
                appendLine("jvmRuntimeGraph=$jvmGraph")
                appendLine("nativeGraph=$nativeGraph")
                appendLine("runtimePlaceholderMarkers=$runtimePlaceholderMarkers")
                appendLine("ownerAndConsumerPlaceholderMarkers=$ownerPlaceholderMarkers")
            },
        )
    }
}
