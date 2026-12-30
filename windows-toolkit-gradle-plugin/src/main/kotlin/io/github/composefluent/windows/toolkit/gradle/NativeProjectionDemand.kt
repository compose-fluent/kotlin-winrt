package io.github.composefluent.windows.toolkit.gradle

import io.github.composefluent.winrt.projections.generator.NativeProjectionRecipe
import io.github.composefluent.winrt.compiler.ProjectionUsage
import io.github.composefluent.winrt.compiler.NativeProjectionEvidence
import io.github.composefluent.winrt.projections.generator.ProjectionImplementationPlan
import kotlinx.serialization.json.*
import org.gradle.api.DefaultTask
import org.gradle.api.Project
import org.gradle.api.artifacts.Configuration
import org.gradle.api.artifacts.result.ResolvedArtifactResult
import org.gradle.api.file.*
import org.gradle.api.provider.*
import org.gradle.api.tasks.*
import org.gradle.jvm.toolchain.JavaLauncher
import org.gradle.process.ExecOperations
import org.jetbrains.kotlin.gradle.plugin.mpp.KotlinNativeCompilation
import org.jetbrains.kotlin.gradle.plugin.mpp.KotlinNativeTarget
import java.io.File
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import javax.inject.Inject

internal const val NATIVE_BUSINESS_PROJECTION_ROOT = "generated/kotlin-winrt/native-business"

internal fun compileUsesSdkOverlaySources(project: Project, taskName: String): Boolean =
    project.plugins.hasPlugin("winrt.prebuilt-projection") &&
        !taskName.startsWith("compileWinRTProjection") && !taskName.startsWith("compileKotlinWinRTProjection")

internal fun readNativeSemanticDemand(lines: List<String>): ProjectionUsage = ProjectionUsage.decode(lines, native = true)

// Gradle stores Maven artifacts in separate content-addressed directories.
// Pair them by resolved component even when unrelated libraries have identical v4 rows.
internal data class NativeDependencyEvidence(
    @get:InputFile @get:PathSensitive(PathSensitivity.NONE) val usage: File,
    @get:InputFile @get:PathSensitive(PathSensitivity.NONE) val proof: File,
)

internal fun nativeDependencyEvidence(artifacts: Set<ResolvedArtifactResult>): List<NativeDependencyEvidence> =
    artifacts.filter { it.file.extension == "winrt-uses" || it.file.extension == "winrt-evidence" }
        .groupBy { it.id.componentIdentifier }.entries.sortedBy { it.key.displayName }
        .mapNotNull { (component, files) ->
            val proofs = files.filter { it.file.extension == "winrt-evidence" }
            if (proofs.isEmpty()) return@mapNotNull null
            val uses = files.filter { it.file.extension == "winrt-uses" }
            require(uses.size == 1 && proofs.size == 1) {
                "Ambiguous Native projection evidence for ${component.displayName}. Rebuild the producer."
            }
            NativeDependencyEvidence(uses.single().file, proofs.single().file)
        }

/** Only a final executable with evidence from every consumer is a closed world.
 * Even an empty legacy v4 manifest may hide an erased object result. */
internal fun nativeLinkEvidence(
    executable: Boolean, manifests: Map<File, ProjectionUsage>, proofs: Set<File>,
    dependencies: List<NativeDependencyEvidence> = emptyList(),
): NativeProjectionEvidence {
    // Keep the available facts for diagnostics, but make incomplete evidence
    // incapable of authorizing factory removal, even with an empty legacy v4.
    val boundaries = sortedSetOf<String>()
    if (!executable) boundaries += "non-executable"
    if (manifests.isEmpty()) boundaries += "no-business-manifest"
    val published = dependencies.associate { it.usage to it.proof }
    require(published.size == dependencies.size && manifests.keys.containsAll(published.keys)) {
        "Duplicate or unidentified Native projection usage producer."
    }
    val remaining = proofs.toMutableSet()
    val inputs = manifests.mapNotNull { (manifest, usage) ->
        val local = manifest.name == "native-projection-uses.tsv"
        val proof = if (local) manifest.resolveSibling(NativeProjectionEvidence.FILE_NAME)
            .takeIf { remaining.remove(it) && it.isFile } else published[manifest]
        if (proof == null) {
            boundaries += if (local) "missing-local-evidence" else "legacy-dependency"
            return@mapNotNull null
        }
        try {
            NativeProjectionEvidence.decode(proof.readText(), usage)
        } catch (error: IllegalArgumentException) {
            throw IllegalArgumentException("$proof: ${error.message}", error)
        }
    }
    if (remaining.isNotEmpty()) boundaries += "unpaired-evidence"
    val facts = NativeProjectionEvidence.merge(inputs)
    return if (boundaries.isEmpty()) facts else facts.copy(openBoundaries = facts.openBoundaries + boundaries)
}

/** A source snapshot belongs to the entire demand graph. A new root may change an inherited
 * member in another owner. KLIB reuse separately checks the actual tool and dependency bytes. */
internal fun nativeDemandSourceKey(recipes: List<File>, uses: List<ProjectionUsage>, generator: String,
    evidence: NativeProjectionEvidence? = null): String =
    projectionContractDigest(buildString {
        appendLine("native-demand-sources-v2")
        appendLine(generator)
        recipes.map(::nativeCompilationFileDigest).sorted().forEach { appendLine(it) }
        val usage = ProjectionUsage.merge(uses)
        // Changes to diagnostic-only signatures must not force projection regeneration.
        appendLine(evidence?.provesIdentityOnly(usage) == true)
        append(usage.encode(native = true))
    })

internal data class NativeDemandSourceSnapshot(val sizes: List<Pair<Int, Int>>, val statistics: List<String>) {
    fun save(file: File, key: String, sources: File, inputs: NativeCompilationInputs = NativeCompilationInputs()) {
        val body = buildString {
            appendLine(key)
            appendLine(inputs[sources])
            sizes.forEach { (selected, owned) -> appendLine("$selected\t$owned") }
            statistics.forEach { appendLine(it) }
        }
        GradleFileOperations.writeStringIfChanged(file.toPath(), projectionContractDigest(body) + "\n" + body)
    }

    companion object {
        fun load(file: File, key: String, sources: File, count: Int,
                 inputs: NativeCompilationInputs = NativeCompilationInputs()): NativeDemandSourceSnapshot? = runCatching {
            if (!file.isFile || !sources.isDirectory) return null
            val text = file.readText()
            val body = text.substringAfter('\n')
            val lines = body.lines()
            if (lines[0] != key || text.substringBefore('\n') != projectionContractDigest(body) ||
                lines[1] != inputs[sources]) return null
            val sizes = List(count) { index ->
                val (selected, owned) = lines[index + 2].split('\t').map(String::toInt)
                require(selected in 0..owned)
                selected to owned
            }
            NativeDemandSourceSnapshot(sizes, lines.drop(count + 2).filter(String::isNotBlank))
        }.getOrNull()
    }
}

/** Implementation owners must see the same sliced interface surface as their dependencies.
 * Full reference contracts remain the inputs to business compilation only. */
internal fun nativeProjectionOwnerOrder(owners: List<String>, dependencies: Map<String, List<String>>): List<String> =
    nativeProjectionOwnerGraph(owners.toSet(), dependencies).keys.toList()

internal fun nativeProjectionOwnerGraph(owners: Set<String>, dependencies: Map<String, List<String>>): Map<String, Set<String>> {
    val reachable = linkedMapOf<String, Set<String>>()
    val visiting = mutableSetOf<String>()
    fun visit(owner: String) {
        if (owner in reachable) return
        check(visiting.add(owner)) { "Cyclic Native projection owner dependency: $owner" }
        val direct = dependencies[owner].orEmpty()
        direct.sorted().forEach(::visit)
        // Build owners deterministically but preserve KLIB manifest order on the classpath.
        reachable[owner] = buildSet {
            for (child in direct) {
                add(child)
                addAll(reachable.getValue(child))
            }
        }
        visiting.remove(owner)
    }
    owners.sorted().forEach(::visit)
    return reachable.filterKeys(owners::contains)
}

@CacheableTask
abstract class GenerateWinRTSdkOverlaysTask : DefaultTask() {
    @get:Internal abstract val recipeDirectory: DirectoryProperty
    @get:Internal protected abstract val referenceDirectory: DirectoryProperty
    @get:Inject protected abstract val files: FileSystemOperations
    @get:OutputDirectory abstract val outputDirectory: DirectoryProperty

    internal fun bindReference(root: Provider<Directory>) {
        referenceDirectory.set(root)
        recipeDirectory.convention(root.map { it.dir("kotlin-winrt-native-recipe") })
    }

    // An empty inventory is meaningful. Old recipes and caller-selected directories
    // must still generate their own overlays, even if a sibling happens to exist.
    @get:InputDirectory @get:PathSensitive(PathSensitivity.RELATIVE)
    val overlayInputs: Provider<Directory>
        get() {
            val reference = referenceDirectory
            return recipeDirectory.map { recipe ->
                val root = reference.orNull ?: return@map recipe
                if (root.dir("kotlin-winrt-native-recipe").asFile != recipe.asFile) return@map recipe
                val prepared = root.dir(NativeProjectionRecipe.BUSINESS_OVERLAYS_DIRECTORY)
                if (prepared.file(NativeProjectionRecipe.BUSINESS_OVERLAYS_MARKER).asFile.isFile) prepared else recipe
            }
        }

    @TaskAction fun generate() {
        val input = overlayInputs.get().asFile
        if (input == recipeDirectory.get().asFile) {
            NativeProjectionRecipe.read(input.toPath()).generateBusinessOverlays(outputDirectory.get().asFile.toPath())
        } else {
            files.sync { spec ->
                spec.from(input)
                spec.into(outputDirectory)
                spec.include("**/*.kt")
                spec.preserve { it.exclude("**/*.kt") }
            }
        }
    }
}

@CacheableTask
abstract class PackWinRTNativeUsesTask : DefaultTask() {
    @get:InputFiles @get:PathSensitive(PathSensitivity.NONE)
    abstract val compilationOutputs: ConfigurableFileCollection
    @get:InputFiles @get:PathSensitive(PathSensitivity.NONE)
    abstract val semanticUses: ConfigurableFileCollection
    @get:InputFiles @get:PathSensitive(PathSensitivity.NONE)
    abstract val semanticEvidence: ConfigurableFileCollection
    @get:OutputFile abstract val outputFile: RegularFileProperty
    @get:OutputFile abstract val evidenceFile: RegularFileProperty

    @TaskAction fun pack() {
        val uses = semanticUses.files.singleOrNull { it.isFile }
        check(uses != null || compilationOutputs.files.none { it.exists() }) {
            "Native business KLIB is missing its semantic usage manifest; rebuild its producer."
        }
        val text = uses?.readText() ?: "${ProjectionUsage.NATIVE_HEADER}\n"
        val usage = readNativeSemanticDemand(text.lines())
        val proof = semanticEvidence.files.filter(File::isFile)
        require(proof.size <= 1) { "Expected at most one Native projection evidence file." }
        // A legacy compiler or an empty compilation cannot attest to a complete scan.
        val facts = if (uses == null || proof.isEmpty()) NativeProjectionEvidence(openBoundaries = setOf("incomplete"))
            else NativeProjectionEvidence.decode(proof.single().readText(), usage).forPublication()
        GradleFileOperations.writeStringIfChanged(outputFile.get().asFile.toPath(), text)
        GradleFileOperations.writeStringIfChanged(evidenceFile.get().asFile.toPath(), facts.encode(usage))
    }
}

@CacheableTask
abstract class PackWinRTNativeRecipeTask : DefaultTask() {
    @get:InputDirectory @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val recipeDirectory: DirectoryProperty
    @get:Input abstract val moduleName: Property<String>
    @get:OutputFile abstract val outputFile: RegularFileProperty

    @TaskAction fun pack() {
        val output = outputFile.get().asFile
        output.parentFile.mkdirs()
        ZipOutputStream(output.outputStream().buffered()).use { zip ->
            // Preserve the canonical entry order without buffering the entire SDK model.
            val model = NativeProjectionRecipe.modelPath(recipeDirectory.get().asFile.toPath())
            for (name in listOf(model.fileName.toString(), "module-name.txt", "recipe.json")) {
                zip.putNextEntry(ZipEntry(name).apply { time = 0 })
                if (name == "module-name.txt") zip.write(moduleName.get().toByteArray())
                else recipeDirectory.file(name).get().asFile.inputStream().use { it.copyTo(zip) }
                zip.closeEntry()
            }
        }
    }
}

internal data class NativeDemandModule(val index: Int, val artifactName: String, val classpath: Set<String>)

private inline fun <T> readNativeRecipes(
    recipes: List<File>, read: (String, Path) -> T,
): Map<String, T> {
    val owners = sortedMapOf<String, T>()
    for (artifact in recipes) FileSystems.newFileSystem(artifact.toPath(), emptyMap<String, Any>()).use { zip ->
        val directory = zip.getPath("/")
        for (name in listOf("recipe.json", NativeProjectionRecipe.modelPath(directory).fileName.toString(), "module-name.txt")) {
            require(Files.isRegularFile(directory.resolve(name))) { "Incomplete Native recipe $artifact: $name" }
        }
        val module = Files.readString(directory.resolve("module-name.txt"))
        check(module !in owners) { "Duplicate Native projection module owners" }
        owners[module] = read(module, directory)
    }
    return owners
}

/** Release models and declaration plans before launching any external Native compiler. */
internal fun prepareNativeDemandSources(
    recipes: List<File>, uses: List<ProjectionUsage>, sourceRoot: Path,
    dependencies: Map<String, List<String>>, cached: NativeDemandSourceSnapshot?,
    evidence: NativeProjectionEvidence? = null,
): Pair<NativeDemandSourceSnapshot, Map<String, NativeDemandModule>> {
    val models = mutableMapOf<String, NativeProjectionRecipe.Recipe>()
    val owners = readNativeRecipes(recipes) { module, directory ->
        if (cached == null) NativeProjectionRecipe.read(directory).also { models[module] = it }.owner
        else Json.parseToJsonElement(Files.readString(directory.resolve("recipe.json")))
            .jsonObject.getValue("owner").jsonPrimitive.content
    }
    // Snapshot indices use module-name order. Generation and linking use dependency order.
    val indices = owners.keys.withIndex().associate { it.value to it.index }
    val modules = nativeProjectionOwnerGraph(owners.keys, dependencies).mapValues { (module, classpath) ->
        check(module in dependencies) { "Missing reference contract for Native projection owner $module" }
        NativeDemandModule(indices.getValue(module), owners.getValue(module), classpath)
    }
    if (cached != null) return cached to modules
    val ordered = owners.keys.map(models::getValue)
    val plan = ProjectionImplementationPlan(ordered, uses, evidence)
    val sizes = ordered.map { plan.selectedTypes(it).size to it.ownedTypes.size }
    for ((index) in modules.values) if (sizes[index].first != 0) {
        plan.generate(ordered[index], sourceRoot.resolve(index.toString()))
    }
    return NativeDemandSourceSnapshot(sizes, plan.statistics().map { (label, count) -> "$label=$count" }) to modules
}

internal data class NativeDemandInputs(
    val recipes: List<File>, val uses: List<ProjectionUsage>, val evidence: NativeProjectionEvidence,
)

/** Both tasks consume the same complete business demand, independently of implementation KLIBs. */
@CacheableTask
abstract class WinRTNativeDemandTask : DefaultTask() {
    @get:InputFiles @get:PathSensitive(PathSensitivity.NONE)
    abstract val demandArtifacts: ConfigurableFileCollection
    @get:InputFiles @get:PathSensitive(PathSensitivity.NONE)
    abstract val localUses: ConfigurableFileCollection
    @get:InputFiles @get:PathSensitive(PathSensitivity.NONE)
    abstract val localEvidence: ConfigurableFileCollection
    @get:Nested internal abstract val dependencyEvidence: ListProperty<NativeDependencyEvidence>
    @get:Input abstract val finalExecutable: Property<Boolean>
    @get:OutputDirectory abstract val outputDirectory: DirectoryProperty

    init {
        // Standalone and legacy task registrations do not identify a final link.
        finalExecutable.convention(false)
        dependencyEvidence.convention(emptyList())
    }

    internal fun readInputs(): NativeDemandInputs {
        val artifacts = demandArtifacts.files
        val recipes = artifacts.filter { it.extension == "winrt-recipe" }.sortedBy { it.name }
        val manifests = (localUses.files + artifacts.filter { it.name.endsWith(".winrt-uses") }).associateWith { file ->
            check(file.isFile) { "Missing semantic Native usage manifest: $file. Rebuild its producer with the current compiler plugin." }
            try { readNativeSemanticDemand(file.readLines()) }
            catch (error: IllegalArgumentException) { throw IllegalArgumentException("$file: ${error.message}", error) }
        }
        val evidence = nativeLinkEvidence(finalExecutable.get(), manifests, localEvidence.files, dependencyEvidence.get())
        return NativeDemandInputs(recipes, manifests.values.toList(), evidence)
    }
}

@CacheableTask
abstract class ExplainWinRTNativeDemandTask : WinRTNativeDemandTask() {
    @get:InputFiles @get:PathSensitive(PathSensitivity.NONE)
    abstract val typeNameTraces: ConfigurableFileCollection

    @TaskAction fun explain() {
        val (artifacts, uses, evidence) = readInputs()
        val recipes = readNativeRecipes(artifacts) { _, directory -> NativeProjectionRecipe.read(directory) }
        val plan = ProjectionImplementationPlan(recipes.values.toList(), uses, evidence)
        val output = outputDirectory.get().asFile
        plan.writeRetentionReport(output.toPath())
        val traces = typeNameTraces.files.flatMap { file ->
            val lines = file.readLines()
            require(lines.firstOrNull() == NativeProjectionEvidence.INDEX_TRACE_HEADER) {
                "Unsupported Native TypeName index trace: $file"
            }
            lines.drop(1)
        }.sorted()
        GradleFileOperations.writeStringIfChanged(output.resolve("type-name-index.tsv").toPath(), buildString {
            appendLine(NativeProjectionEvidence.INDEX_TRACE_HEADER)
            traces.forEach { appendLine(it) }
        })
        logger.lifecycle("Native projection retention report: {}", output)
    }
}

@CacheableTask
abstract class BuildWinRTNativeDemandTask : WinRTNativeDemandTask() {
    @get:Inject protected abstract val executionStartParameter: org.gradle.StartParameter
    // A cached configuration must not freeze a previous invocation's --build-cache/--rerun-tasks.
    @get:Internal val persistentCompilationReuseAllowed: Boolean
        get() = executionStartParameter.isBuildCacheEnabled && !executionStartParameter.isRerunTasks
    @get:InputFiles @get:PathSensitive(PathSensitivity.NONE)
    abstract val referenceLibraries: ConfigurableFileCollection
    @get:Classpath abstract val compilerClasspath: ConfigurableFileCollection
    @get:Classpath abstract val pluginClasspath: ConfigurableFileCollection
    @get:InputFiles @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val compilerDistributionFiles: ConfigurableFileCollection
    @get:Nested abstract val javaLauncher: Property<JavaLauncher>
    @get:Input abstract val compilerJvmArgs: ListProperty<String>
    @get:Internal abstract val compilationReuse: Property<NativeProjectionCompilationService>
    @get:Inject protected abstract val execOperations: ExecOperations

    @TaskAction fun build() {
        val (recipes, manifestsWithUses, evidence) = readInputs()
        val output = outputDirectory.get().asFile.apply { mkdirs() }
        val sourceRoot = output.resolve("sources").toPath()
        Files.createDirectories(sourceRoot)
        val snapshotFile = output.resolve("source-snapshot.tsv")
        val sourceKey = nativeDemandSourceKey(recipes, manifestsWithUses, projectionGeneratorFingerprint(), evidence)
        val previous = NativeCompilationInputs()
        val cached = if (executionStartParameter.isRerunTasks) null else
            NativeDemandSourceSnapshot.load(snapshotFile, sourceKey, sourceRoot.toFile(), recipes.size, previous)
        val inputs = if (cached == null) NativeCompilationInputs() else previous
        val retained = mutableSetOf<String>()
        val launcher = javaLauncher.get()
        val toolFiles = (compilerClasspath.files + pluginClasspath.files + compilerDistributionFiles.files +
            listOf(launcher.executablePath.asFile, launcher.metadata.installationPath.file("release").asFile)).distinct()
        val tool = NativeKlibContractReader(execOperations, launcher, compilerClasspath)
        val references = mutableMapOf<String, File>()
        val dependencies = mutableMapOf<String, List<String>>()
        referenceLibraries.files.filter { it.isNativeLibrary() }.forEach { file ->
            val manifest = tool.manifest(file)
            val name = requireNotNull(manifest.getProperty("unique_name")) { "Missing Native KLIB name in $file" }
            references[name] = file
            dependencies[name] = manifest.getProperty("depends").orEmpty().split(' ').filter(String::isNotBlank)
        }
        val (snapshot, modules) = prepareNativeDemandSources(recipes, manifestsWithUses, sourceRoot, dependencies, cached, evidence)
        val compiledOwners = mutableMapOf<String, File>()
        val report = snapshot.statistics.toMutableList()
        modules.forEach { (module, owner) ->
            val i = owner.index
            val (selected, owned) = snapshot.sizes[i]
            report += "$module: $selected/$owned types"
            logger.lifecycle("Native demand implementation {}: {}/{} types", module, selected, owned)
            val source = sourceRoot.resolve(i.toString())
            if (selected == 0) {
                // Keep the dependency's unique_name resolvable even when its implementation
                // is empty: business KLIB manifests still list their compile-time modules.
                val empty = source.resolve("Empty.kt")
                if (!Files.isRegularFile(empty) || source.toFile().listFiles().orEmpty().any { it.name != "Empty.kt" }) {
                    GradleFileOperations.cleanDirectory(source)
                }
                GradleFileOperations.writeStringIfChanged(empty, "package io.github.composefluent.winrt.projections.empty\n")
            }
            val library = output.resolve("projection-$i.klib")
            retained += library.name
            val sources = source.toFile().walkTopDown().filter { it.isFile && it.extension == "kt" }
                .filter { selected == 0 || isGeneratedWinRTProjectionSource(it) }
                .sortedBy { it.invariantSeparatorsPath }.toList()
            val implementationDependencies = owner.classpath.mapNotNull { dependency ->
                if (dependency in modules) compiledOwners.getValue(dependency) else references[dependency]
            }
            val support = source.resolve("kotlin-winrt-support/compiler-support.tsv")
            val arguments = buildList {
                addAll(listOf("-produce", "library", "-target", "mingw_x64", "-module-name", module,
                    "-o", library.absolutePath, "-Xpartial-linkage-loglevel=error",
                    "-Xklib-relative-path-base=${source.toAbsolutePath()}"))
                // Projection declarations are shared sources, just as in the producer's
                // KMP compilation (including optional JVM annotations on value classes).
                add("-Xmulti-platform")
                add("-Xcommon-sources=${sources.joinToString(",") { it.absolutePath }}")
                // Match the owner's dependency direction. Feeding higher SDK/business
                // headers here would introduce a circular dependency on this very module.
                implementationDependencies.forEach { dependency ->
                    addAll(listOf("-library", dependency.absolutePath))
                }
                add("-Xplugin=${pluginClasspath.files.joinToString(",") { it.absolutePath }}")
                (if (selected == 0) emptyList() else listOf("compilerSupportManifest=$support", "projectionSupportMode=embedded",
                    "projectionSupportOwnerArtifactName=${owner.artifactName}")).forEach {
                    addAll(listOf("-P", "plugin:io.github.composefluent.winrt.compiler:$it"))
                }
                sources.forEach { add(it.absolutePath) }
            }
            val response = temporaryDir.resolve("compile-$i.args")
            response.writeText(arguments.joinToString("\n") { "\"${it.replace("\\", "\\\\").replace("\"", "\\\"")}\"" })
            val key = nativeCompilationKey(source.toFile(), sources,
                // A changed registrar can keep the same manifest path and row count.
                if (selected == 0) emptyList() else support.parent.toFile().walkTopDown().filter { it.isFile }.toList(),
                library,
                implementationDependencies, toolFiles,
                "${launcher.executablePath}:${launcher.metadata.javaRuntimeVersion}", compilerJvmArgs.get(), arguments, inputs)
            fun verifyOwner() = check(tool.manifest(library).getProperty("unique_name") == module) {
                "Native implementation owner changed: $module"
            }
            val reused = compilationReuse.get().copyOrCompile(key, library, module, persistentCompilationReuseAllowed) {
                execOperations.javaexec { spec ->
                    spec.executable = launcher.executablePath.asFile.absolutePath
                    spec.classpath = compilerClasspath
                    spec.mainClass.set("org.jetbrains.kotlin.cli.utilities.MainKt")
                    spec.jvmArgs(compilerJvmArgs.get())
                    spec.args("konanc", "@${response.absolutePath}")
                }.assertNormalExitValue()
                verifyOwner()
            }
            if (reused) {
                verifyOwner()
                logger.lifecycle("Reusing identical Native implementation {}", module)
            }
            compiledOwners[module] = library
        }
        output.listFiles().orEmpty().filter { it.extension == "klib" && it.name !in retained }.forEach { it.delete() }
        // The generator already removes stale files for live owners and preserves equal contents.
        sourceRoot.toFile().listFiles().orEmpty().filter { directory ->
            directory.isDirectory && directory.name.toIntOrNull()?.let { it !in recipes.indices } == true
        }.forEach { GradleFileOperations.deleteDirectory(it.toPath()) }
        if (cached == null) snapshot.save(snapshotFile, sourceKey, sourceRoot.toFile(), inputs)
        GradleFileOperations.writeStringIfChanged(output.resolve("demand-report.txt").toPath(), report.joinToString("\n", postfix = "\n"))
    }
}

internal fun nativeDemandConfiguration(project: Project, compilation: KotlinNativeCompilation): Configuration {
    val compile = project.configurations.getByName(compilation.compileDependencyConfigurationName)
    return project.configurations.maybeCreate("${compilation.target.name}${compilation.name.replaceFirstChar(Char::uppercaseChar)}WinRTLink").apply {
        isCanBeConsumed = false
        isCanBeResolved = true
        extendsFrom(compile)
        compile.attributes.keySet().forEach { key ->
            @Suppress("UNCHECKED_CAST") val typed = key as org.gradle.api.attributes.Attribute<Any>
            attributes.attribute(typed, compile.attributes.getAttribute(typed)!!)
        }
        attributes.attribute(WINRT_NATIVE_PROJECTION_ARTIFACT, "demand")
    }
}

internal fun configureNativeDemandVariant(
    project: Project,
    target: KotlinNativeTarget,
    reference: KotlinNativeCompilation,
    hasProjection: Boolean,
) {
    val api = project.configurations.getByName(target.apiElementsConfigurationName)
    val business = target.compilations.getByName("main")
    // KGP's packed business artifact can have a different path from the compilation
    // output. Use the same ownership test as the reference variant, not path equality
    // with the business output (which silently drops SDK COM overlays).
    val projectionFile = if (hasProjection) nativeProjectionReferenceArtifact(project, reference) else null
    val hasBusiness = !hasProjection || api.outgoing.artifacts.any { it.file != projectionFile?.get()?.asFile }
    val usageFileName = "${target.name}.winrt-uses"
    val usageOutput = project.layout.buildDirectory.file("kotlin-winrt/native-demand-uses/$usageFileName")
    val evidenceOutput = project.layout.buildDirectory.file("kotlin-winrt/native-demand-uses/${target.name}.winrt-evidence")
    val usage = if (hasBusiness) project.tasks.register("${target.name}WinRTNativeUses", PackWinRTNativeUsesTask::class.java) {
        it.semanticUses.from(nativeProjectionUses(project, business.compileTaskProvider))
        it.semanticEvidence.from(nativeProjectionEvidence(project, business.compileTaskProvider))
        it.compilationOutputs.from(business.compileTaskProvider.flatMap { compile -> compile.outputFile })
        it.outputFile.set(usageOutput)
        it.evidenceFile.set(evidenceOutput)
    } else null
    val recipe = if (hasProjection) project.tasks.register("${target.name}WinRTNativeRecipe", PackWinRTNativeRecipeTask::class.java) {
        // A custom reference producer can still publish the conventional recipe path.
        val defaultRecipe = project.layout.buildDirectory.dir("generated/kotlin-winrt/reference/src/kotlin-winrt-native-recipe")
        it.recipeDirectory.set(project.tasks.named("generateWinRTReferenceProjections").map { producer ->
            if (producer is GenerateWinRTProjectionsTask) producer.outputDirectory.get().dir("kotlin-winrt-native-recipe")
            else defaultRecipe.get()
        })
        it.moduleName.set(reference.compileTaskProvider.get().compilerOptions.moduleName.get())
        it.outputFile.set(project.layout.buildDirectory.file("libs/${target.name}.winrt-recipe"))
    } else null
    project.configurations.create("${target.name}WinRTDemandElements") { demand ->
        demand.isCanBeResolved = false
        demand.isCanBeConsumed = true
        demand.extendsFrom(*api.extendsFrom.toTypedArray())
        demand.withDependencies { dependencies -> api.dependencies.forEach { dependencies.add(it.copy()) } }
        api.dependencyConstraints.forEach { demand.dependencyConstraints.add(it) }
        api.attributes.keySet().forEach { key ->
            @Suppress("UNCHECKED_CAST") val typed = key as org.gradle.api.attributes.Attribute<Any>
            demand.attributes.attribute(typed, api.attributes.getAttribute(typed)!!)
        }
        demand.attributes.attribute(WINRT_NATIVE_PROJECTION_ARTIFACT, "demand")
        recipe?.let { demand.outgoing.artifact(it.flatMap { task -> task.outputFile }) }
        // Prebuilt owners contain only the SDK projection; all other libraries carry
        // business code and its semantic usage manifest to downstream final links.
        if (hasBusiness) {
            demand.outgoing.artifact(business.compileTaskProvider.flatMap { it.outputFile })
            demand.outgoing.artifact(usageOutput) {
                it.builtBy(requireNotNull(usage))
            }
            demand.outgoing.artifact(evidenceOutput) { it.builtBy(requireNotNull(usage)) }
        }
    }
    project.pluginManager.withPlugin("maven-publish") {
        val publicationName = project.nativePublicationName(target)
        project.extensions.getByType(org.gradle.api.publish.PublishingExtension::class.java).publications
            .withType(org.gradle.api.publish.maven.MavenPublication::class.java).matching { it.name == publicationName }
            .configureEach { publication ->
                val recipeFile = recipe?.flatMap { it.outputFile }
                recipeFile?.let { file -> publication.artifact(file) {
                    it.classifier = "winrt-native-recipe"; it.extension = "winrt-recipe"
                } }
                usage?.let { task ->
                    publication.artifact(usageOutput) {
                        it.classifier = "winrt-native-uses"; it.extension = "winrt-uses"; it.builtBy(task)
                    }
                    publication.artifact(evidenceOutput) {
                        it.classifier = "winrt-native-evidence"; it.extension = "winrt-evidence"; it.builtBy(task)
                    }
                }
                project.tasks.withType(org.gradle.api.publish.tasks.GenerateModuleMetadata::class.java)
                    .matching { it.name == "generateMetadataFileFor${publication.name.replaceFirstChar(Char::uppercaseChar)}Publication" }
                    .configureEach { task ->
                        // KMP publication coordinates can be renamed after the publication is created.
                        // Match the final API artifact URL when retaining the business KLIB.
                        val base = "${publication.artifactId}-${publication.version}"
                        task.inputs.property("nativeDemandArtifactBase", base)
                        val output = task.outputFile
                        recipeFile?.let { task.inputs.file(it).withPropertyName("nativeDemandRecipe") }
                        usage?.let { producer ->
                            task.inputs.file(producer.flatMap { it.outputFile }).withPropertyName("nativeDemandUses")
                            task.inputs.file(producer.flatMap { it.evidenceFile }).withPropertyName("nativeDemandEvidence")
                        }
                        task.doLast {
                            val artifacts = buildList {
                                recipeFile?.let { add(it.get().asFile to "$base-winrt-native-recipe.winrt-recipe") }
                                if (hasBusiness) {
                                    add(usageOutput.get().asFile to "$base-winrt-native-uses.winrt-uses")
                                    add(evidenceOutput.get().asFile to "$base-winrt-native-evidence.winrt-evidence")
                                }
                            }
                            addNativeDemandMetadataVariant(output.get().asFile, artifacts, if (hasBusiness) "$base.klib" else null)
                        }
                    }
            }
    }
}

internal fun addNativeDemandMetadataVariant(metadata: File, artifacts: List<Pair<File, String>>, businessName: String?) {
    val document = Json.parseToJsonElement(metadata.readText()).jsonObject
    val api = document.mingwApi()
    // The ordinary API may have gained a projection header capability. The
    // executable needs only the original dependencies and the business code.
    val reference = document.getValue("variants").jsonArray.firstOrNull {
        it.jsonObject.getValue("name").jsonPrimitive.content == api.getValue("name").jsonPrimitive.content + "-winrt-reference"
    }?.jsonObject
    val original = if (reference == null) api else JsonObject(api + ("dependencies" to
        (reference["dependencies"] ?: JsonArray(emptyList()))))
    val sidecars = artifacts.map { (file, fileName) -> nativeModuleArtifact(file, fileName) }
    val variants = if (original.isKotlinArchive() && businessName != null) {
        val demand = JsonObject(original + mapOf(
            "name" to JsonPrimitive(original.getValue("name").jsonPrimitive.content + "-winrt-demand"),
            "attributes" to JsonObject(original.getValue("attributes").jsonObject +
                (WINRT_NATIVE_PROJECTION_ARTIFACT.name to JsonPrimitive("demand"))),
        ))
        document.archiveWithSupplement(demand, "demand", sidecars)
    } else {
        val business = original.getValue("files").jsonArray.filter { it.moduleFileName() == businessName }
        listOf(original.withNativeFiles("demand", business + sidecars))
    }
    document.writeNativeVariants(metadata, variants)
}
