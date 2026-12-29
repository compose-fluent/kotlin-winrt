package io.github.composefluent.windows.toolkit.gradle

import io.github.composefluent.winrt.metadata.xamlKotlinTypeName
import io.github.composefluent.winrt.runtime.XamlFramework
import kotlinx.serialization.json.JsonObject
import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.Optional
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.name

@CacheableTask
abstract class MergeWinRTCompilerSupportTask : DefaultTask() {
    init {
        emitXamlComponentResourceSources.convention(false)
        xamlFramework.convention(XamlFramework.WinUI)
    }

    @get:InputFiles
    @get:Optional
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val localCompilerSupportManifest: RegularFileProperty

    /** Local authoring is emitted independently from the imported reference projection. */
    @get:InputFiles @get:Optional @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val additionalLocalCompilerSupportManifests: ConfigurableFileCollection

    @get:InputFiles @get:Optional @get:PathSensitive(PathSensitivity.RELATIVE)
    val localCompilerSupportTableFiles get() = localCompilerSupportManifest.map { compilerSupportTables(it.asFile) }

    @get:InputFiles @get:PathSensitive(PathSensitivity.RELATIVE)
    val additionalLocalCompilerSupportTableFiles get() = additionalLocalCompilerSupportManifests.compilerSupportTables()

    @get:InputFiles
    @get:Optional
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val dependencyIdentityFiles: ConfigurableFileCollection

    @get:OutputDirectory
    abstract val outputDirectory: DirectoryProperty

    @get:Input
    abstract val emitXamlComponentResourceSources: Property<Boolean>

    @get:Input
    abstract val xamlFramework: Property<XamlFramework>

    @TaskAction
    fun merge() {
        // Validate before consuming dependency compiler tables, including when no local
        // projection is emitted. A newer protocol must not be interpreted as today's rows.
        val dependencyRecords = readValidatedCompilerSupportRecords(dependencyIdentityFiles.files)
        val outputRoot = outputDirectory.get().asFile.toPath()
        Files.createDirectories(outputRoot)
        val previousManifest = outputRoot.resolve("compiler-support.tsv")
        val previousSourceFiles = if (Files.isRegularFile(previousManifest)) {
            runCatching { readCompilerSupportRows(previousManifest.toFile()) }
                .getOrDefault(emptyList())
                .map(CompilerSupportManifestRow::sourceFile)
                .toSet()
        } else {
            emptySet()
        }
        val sourceRows = linkedMapOf<CompilerSupportSourceKey, MutableList<String>>()
        val sourceFileRows = linkedMapOf<String, MutableList<String>>()
        fun mergeRows(manifest: File, manifestLines: List<String>, sourceLines: (Path) -> List<String>?) {
            val manifestRoot = manifest.toPath().parent ?: return
            readCompilerSupportRows(manifest, manifestLines).forEach { row ->
                row.rejectRetiredRuntimeDiscoveryKind(manifest)
                val source = manifestRoot.resolve(row.sourceFile)
                val lines = sourceLines(source)
                if (lines.isNullOrEmpty()) return@forEach
                val key = CompilerSupportSourceKey(row.kind, row.className, source.name, row.owner)
                val targetRows = sourceRows.getOrPut(key) { mutableListOf(lines.first()) }
                targetRows += lines.asSequence().drop(1).filter(String::isNotBlank)
                val mergedRows = sourceFileRows.getOrPut(source.name) { mutableListOf(lines.first()) }
                mergedRows += lines.asSequence().drop(1).filter(String::isNotBlank)
            }
        }
        val localManifests = listOfNotNull(localCompilerSupportManifest.orNull?.asFile) +
            additionalLocalCompilerSupportManifests.files.sortedBy { it.invariantSeparatorsPath }
        localManifests.filter(File::isFile).distinctBy { it.absolutePath }.forEach { manifest ->
            mergeRows(manifest, manifest.readLines()) { source ->
                if (Files.isRegularFile(source)) Files.readAllLines(source) else null
            }
        }
        // Older plugin versions extracted every embedded table here for each merge task.
        val dependencyRoot = temporaryDir.toPath().resolve("dependency-compiler-support")
        GradleFileOperations.deleteDirectory(dependencyRoot)
        val dependencyFiles = dependencyRecords
            .distinctBy { it.group.lowercase() to it.fileName.lowercase() }
            .associate { record ->
                val group = requirePortableDependencyFileName(record.group, "dependency compiler support")
                val name = requirePortableDependencyFileName(record.fileName, "dependency compiler support")
                dependencyRoot.resolve(group).resolve(name) to record.content
            }
        dependencyFiles.forEach { (path, content) ->
            if (path.name.equals("compiler-support.tsv", ignoreCase = true)) {
                mergeRows(path.toFile(), content.reader().readLines()) { source ->
                    dependencyFiles[source.normalize()]?.reader()?.readLines()
                }
            }
        }
        // Keep the conventional merged table for non-compiler consumers. Give
        // the compiler distinct manifest inputs so ownership survives the merge.
        val registrars = sourceRows.keys.filter { it.kind == "projection-registrar" }
        val registrarFiles = mutableMapOf<CompilerSupportSourceKey, String>()
        if (registrars.map { it.owner }.distinct().size > 1) {
            registrars.sortedWith(compareBy({ it.owner }, { it.sourceFile }, { it.className }))
                .forEachIndexed { index, key ->
                    val file = "projection-registrar-$index.tsv"
                    registrarFiles[key] = file
                    sourceFileRows[file] = sourceRows.getValue(key)
                }
        }
        val sourceFileEntryCounts = sourceFileRows.mapValues { (_, lines) ->
            lines.drop(1).distinct().size
        }
        val manifestRows = mutableListOf(COMPILER_SUPPORT_MANIFEST_HEADER_WITH_OWNER)
        sourceRows.toSortedMap(compareBy<CompilerSupportSourceKey> { it.kind }.thenBy { it.className }.thenBy { it.sourceFile }.thenBy { it.owner })
            .forEach { (key, lines) ->
                val source = registrarFiles[key] ?: key.sourceFile
                manifestRows += listOf(
                    key.kind,
                    key.className,
                    source,
                    sourceFileEntryCounts.getValue(source).toString(),
                    key.owner,
                ).joinToString("\t")
            }
        val expectedSourceFiles = sourceFileRows.keys.toSet()
        (previousSourceFiles - expectedSourceFiles).forEach { sourceFile ->
            Files.deleteIfExists(outputRoot.resolve(sourceFile))
        }
        sourceFileRows.toSortedMap()
            .forEach { (sourceFile, lines) ->
                val distinctLines = lines.take(1) + lines.drop(1).distinct()
                GradleFileOperations.writeStringIfChanged(
                    outputRoot.resolve(sourceFile),
                    distinctLines.joinToString(separator = "\n", postfix = "\n"),
                )
            }
        GradleFileOperations.writeStringIfChanged(
            outputRoot.resolve("compiler-support.tsv"),
            manifestRows.joinToString(separator = "\n", postfix = "\n"),
        )
        if (emitXamlComponentResourceSources.get()) {
            val hasXamlResourceRows = sourceRows.any { (key, lines) ->
                key.kind == "xaml-component-resource" &&
                    key.sourceFile == "xaml-component-resources.tsv" &&
                    lines.drop(1).any(String::isNotBlank)
            }
            if (hasXamlResourceRows) {
                writeWinUIXamlComponentResourcesSource(outputRoot, sourceRows, xamlFramework.get())
            } else {
                Files.deleteIfExists(
                    outputRoot.resolve("io/github/composefluent/winrt/projections/support/WinUIXamlComponentResources.kt"),
                )
            }
        } else {
            Files.deleteIfExists(
                outputRoot.resolve("io/github/composefluent/winrt/projections/support/WinUIXamlComponentResources.kt"),
            )
        }
    }
}

private fun writeWinUIXamlComponentResourcesSource(
    outputRoot: Path,
    sourceRows: Map<CompilerSupportSourceKey, List<String>>,
    framework: XamlFramework,
) {
    val runtimeClassNames = sourceRows
        .filterKeys { key -> key.kind == "xaml-component-resource" && key.sourceFile == "xaml-component-resources.tsv" }
        .values
        .asSequence()
        .flatMap { lines -> lines.asSequence().drop(1) }
        .filter(String::isNotBlank)
        .distinct()
        .sorted()
        .toList()
    if (runtimeClassNames.isEmpty()) {
        return
    }
    val target = outputRoot.resolve("io/github/composefluent/winrt/projections/support/WinUIXamlComponentResources.kt")
        Files.createDirectories(target.parent)
        GradleFileOperations.writeStringIfChanged(
            target,
            buildString {
                appendLine("@file:Suppress(\"KOTLIN_WINRT_GENERATED\")")
                appendLine()
                appendLine("// Deterministic merged component XAML resource bootstrap.")
                appendLine("package io.github.composefluent.winrt.projections.support")
                appendLine()
                appendLine("import io.github.composefluent.winrt.runtime.ActivationFactory")
                appendLine("import ${framework.xamlKotlinTypeName("ResourceDictionary")}")
                appendLine()
                appendLine("public object WinUIXamlComponentResources {")
                appendLine("    public fun installInto(mergedDictionaries: MutableList<ResourceDictionary>) {")
                runtimeClassNames.forEach { runtimeClassName ->
                    append("        mergedDictionaries.add(ResourceDictionary.Metadata.wrap(ActivationFactory.activateInstance(")
                    append(runtimeClassName.kotlinStringLiteral())
                    appendLine(")))")
                }
                appendLine("    }")
                appendLine("}")
            },
        )
}

private fun String.kotlinStringLiteral(): String =
    buildString {
        append('"')
        this@kotlinStringLiteral.forEach { char ->
            when (char) {
                '\\' -> append("\\\\")
                '"' -> append("\\\"")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> append(char)
            }
        }
        append('"')
    }

private data class CompilerSupportManifestRow(
    val kind: String,
    val className: String,
    val sourceFile: String,
    val owner: String,
)

private data class CompilerSupportSourceKey(
    val kind: String,
    val className: String,
    val sourceFile: String,
    val owner: String,
)

private val RETIRED_RUNTIME_DISCOVERY_COMPILER_SUPPORT_KINDS = setOf(
    "event-source",
    "event-source-mapping",
    "interface-native",
    "interface-native-projection",
    "interface-native-projections",
)

private fun CompilerSupportManifestRow.rejectRetiredRuntimeDiscoveryKind(manifest: File) {
    if (kind !in RETIRED_RUNTIME_DISCOVERY_COMPILER_SUPPORT_KINDS) {
        return
    }
    throw GradleException(
        "Compiler support manifest ${manifest.absolutePath} contains retired runtime-discovery support kind '$kind'. " +
            "Regenerate WinRT projections with the current generator/compiler plugin so support is emitted as " +
            "compile-time marker facts instead of classpath resource or fixed-registry runtime discovery.",
    )
}

private fun readCompilerSupportRows(
    manifest: File,
    manifestLines: List<String> = manifest.readLines(),
): List<CompilerSupportManifestRow> =
    manifestLines
        .also { lines ->
            if (lines.firstOrNull() !in COMPILER_SUPPORT_MANIFEST_HEADERS) {
                throw GradleException(
                    "Compiler support manifest ${manifest.absolutePath} has unexpected header.",
                )
            }
        }
        .asSequence()
        .drop(1)
        .filter(String::isNotBlank)
        .mapIndexed { index, line ->
            val parts = line.split('\t')
            if (parts.size !in 4..5 || parts[0].isBlank() || parts[1].isBlank() || parts[2].isBlank()) {
                throw GradleException(
                    "Compiler support manifest ${manifest.absolutePath} has malformed row ${index + 2}.",
                )
            }
            CompilerSupportManifestRow(parts[0], parts[1], parts[2], parts.getOrNull(4).orEmpty())
        }
        .toList()

private const val COMPILER_SUPPORT_MANIFEST_HEADER: String =
    "kind\tclassName\tsourceFile\tentries"

private const val COMPILER_SUPPORT_MANIFEST_HEADER_WITH_OWNER: String =
    "kind\tclassName\tsourceFile\tentries\towner"

private val COMPILER_SUPPORT_MANIFEST_HEADERS: Set<String> =
    setOf(COMPILER_SUPPORT_MANIFEST_HEADER, COMPILER_SUPPORT_MANIFEST_HEADER_WITH_OWNER)

private fun readValidatedCompilerSupportRecords(identityFiles: Iterable<File>): List<CompilerSupportFileRecord> {
    val tables = linkedMapOf<File, List<JsonObject>>()
    ProjectionDependencyInputs(identityFiles) { file ->
        readProjectionIdentityDocument(file).also { tables[file] = it.identityRecords("compilerSupportFileRecords") }
    }.validateOwnership()
    return tables.entries.filter { it.key.isFile }.sortedBy { it.key.absolutePath.lowercase() }
        .flatMapIndexed { index, (_, rows) ->
            rows.mapNotNull { row -> readDependencyCompilerSupportFileRecord(row, "dependency-$index-") }
        }
}

private fun readDependencyCompilerSupportFileRecord(record: JsonObject, prefix: String = ""): CompilerSupportFileRecord? {
    val group = record.identityString("group")?.takeIf(String::isNotBlank) ?: return null
    val fileName = record.identityString("fileName")?.takeIf(String::isNotBlank) ?: return null
    val content = record.identityString("content") ?: return null
    return CompilerSupportFileRecord(group = prefix + group, fileName = fileName, content = content)
}

internal fun readDependencyXamlInputs(
    identityFiles: Iterable<File>,
    preview: Boolean,
): Pair<List<AuthoredMetadataRecord>, List<String>> {
    val schemas = mutableListOf<AuthoredMetadataRecord>()
    val registrars = sortedSetOf<String>()
    for (file in identityFiles) {
        val identity = readProjectionIdentityDocument(file)
        identity.identityRecords("xamlSchemaRecords").mapNotNullTo(schemas, ::readDependencyAuthoredMetadataRecord)
        if (!preview) continue
        for (row in identity.identityRecords("compilerSupportFileRecords")) {
            val record = readDependencyCompilerSupportFileRecord(row) ?: continue
            if (record.fileName == "xaml-type-registrars.tsv") {
                record.content.lineSequence().drop(1).filterTo(registrars, String::isNotBlank)
            }
        }
    }
    for (name in registrars) {
        require(name.matches(Regex("[A-Za-z_][A-Za-z0-9_]*(\\.[A-Za-z_][A-Za-z0-9_]*)+"))) { "Invalid dependency XAML registrar: $name" }
    }
    return schemas to registrars.toList()
}
