package io.github.composefluent.windows.toolkit.gradle

import com.squareup.kotlinpoet.ClassName
import io.github.composefluent.winrt.compiler.KotlinWinRTProjectionRegistrarEntry
import io.github.composefluent.winrt.compiler.NativeProjectionEvidence
import io.github.composefluent.winrt.compiler.NativeProjectionIdentityLayout
import io.github.composefluent.winrt.compiler.ProjectionMemberId
import io.github.composefluent.winrt.compiler.ProjectionUsage
import io.github.composefluent.winrt.metadata.WinRTMetadataModel
import io.github.composefluent.winrt.metadata.WinRTMetadataProjectionContext
import io.github.composefluent.winrt.projections.generator.KotlinProjectionGenerator
import io.github.composefluent.winrt.projections.generator.KotlinProjectionInputContract
import io.github.composefluent.winrt.projections.generator.NativeProjectionRecipe
import io.github.composefluent.winrt.runtime.Guid
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.Base64
import java.util.jar.JarFile

private const val PREPARED_STATIC_HEADER = "kotlin-winrt-prepared-static-sources-v4"

/** CsWinRTGenerateProjection owns generation; configuration only wires its inputs and consumers. */
internal fun prepareProjectionSources(
    store: Path,
    key: String,
    output: Path,
    model: WinRTMetadataModel,
    generate: (Path) -> Unit,
): Path = withPreparedSourceStoreLock(store) {
    require(key.matches(Regex("[0-9a-f]{64}")))
    val entry = store.resolve(key)
    val sources = entry.resolve("sources")
    val inventory = validatedPreparedInventory(sources) ?: run {
        val temporary = Files.createTempDirectory(store, ".$key-")
        try {
            val destination = Files.createDirectories(temporary.resolve("sources"))
            generate(destination)
            val generated = preparedOutputInventory(destination)
            val manifest = temporary.resolve("manifest.tsv")
            writePreparedStaticManifest(manifest, emptyList(), model, generated)
            check(readPreparedInventory(manifest) == generated)
            if (Files.exists(entry)) GradleFileOperations.deleteDirectory(entry)
            try {
                Files.move(temporary, entry, StandardCopyOption.ATOMIC_MOVE)
            } catch (_: java.nio.file.AtomicMoveNotSupportedException) {
                Files.move(temporary, entry)
            }
            generated
        } finally {
            if (Files.exists(temporary)) GradleFileOperations.deleteDirectory(temporary)
        }
    }
    materializePreparedStaticSources(sources, output, inventory)
    retainRecentPreparedSources(store, entry)
    sources
}

internal fun preparedProjectionKey(
    model: WinRTMetadataModel,
    sourceModel: WinRTMetadataModel,
    context: WinRTMetadataProjectionContext,
    suppressedTypes: Set<String>,
    suppressedAdditions: Set<String>,
    owner: String,
    emitJvmHost: Boolean,
): String {
    val contract = KotlinProjectionInputContract.create(
        model, sourceModel, context, suppressedTypes, suppressedAdditions, owner, emitJvmHost,
    )
    return preparedProjectionKey(contract)
}

internal fun preparedProjectionKey(contract: KotlinProjectionInputContract, visibilityOnly: Boolean = false): String =
    preparedProjectionImplementationKey(contract.fingerprint, projectionGeneratorFingerprint(), visibilityOnly)

internal fun projectionGeneratorFingerprint(): String =
    preparedStaticImplementationFingerprint(preparedStaticImplementationRoots())

internal fun preparedProjectionImplementationKey(
    contractFingerprint: String,
    implementationFingerprint: String,
    visibilityOnly: Boolean = false,
): String {
    val digest = MessageDigest.getInstance("SHA-256")
    fun field(value: String) {
        val bytes = value.toByteArray(Charsets.UTF_8)
        digest.update(java.nio.ByteBuffer.allocate(4).putInt(bytes.size).array())
        digest.update(bytes)
    }
    field("task-projection-sources-v2")
    if (visibilityOnly) field("visibility-only-v1")
    field(contractFingerprint)
    field(implementationFingerprint)
    return java.util.HexFormat.of().formatHex(digest.digest())
}

// Keep the discovery roots and the class entries in sync for exploded builds
// and bundled plugins. A codec change can invalidate a generated sidecar alone.
private val projectionSourceContracts = listOf(
    KotlinWinRTProjectionRegistrarEntry::class.java, ProjectionMemberId::class.java, ProjectionUsage::class.java,
    NativeProjectionEvidence::class.java, NativeProjectionIdentityLayout::class.java,
)

private fun preparedStaticImplementationRoots(): List<Path> = (listOf(
    KotlinProjectionGenerator::class.java, WinRTMetadataModel::class.java,
    Guid::class.java, Class.forName("io.github.composefluent.winrt.runtime.ComObjectReference", false, KotlinProjectionGenerator::class.java.classLoader), ClassName::class.java,
    io.github.composefluent.winrt.compiler.callsites.WinRTProjectionCallSiteCatalog::class.java,
) + projectionSourceContracts).map { Path.of(it.protectionDomain.codeSource.location.toURI()) }.distinct()

// The plugin bundles several tools in one jar. Only projection implementation and its
// dependencies affect this cache; compiler diagnostics and Gradle configuration do not.
private val projectionImplementationPrefixes = listOf(
    "io/github/composefluent/winrt/projections/generator/",
    "io/github/composefluent/winrt/metadata/",
    "io/github/composefluent/winrt/runtime/",
    "io/github/composefluent/winrt/compiler/callsites/",
    "com/squareup/kotlinpoet/",
) + projectionSourceContracts.flatMap {
    val path = it.name.replace('.', '/')
    listOf("$path.class", "$path\$")
}

private fun projectionImplementationEntry(name: String): Boolean =
    !name.startsWith("io/github/composefluent/winrt/compiler/callsites/lowering/") &&
        projectionImplementationPrefixes.any(name::startsWith)

internal fun preparedStaticImplementationFingerprint(roots: Iterable<Path>): String {
    val reader = PreparedProjectionFileFingerprints.Reader()
    val entries = sortedSetOf<String>()
    fun record(name: String, bytes: ByteArray) {
        entries += name + ":" + java.util.HexFormat.of().formatHex(bytes)
    }
    roots.map { it.toAbsolutePath().normalize() }.distinct().forEach { root ->
        if (Files.isDirectory(root)) {
            Files.walk(root).use { paths ->
                paths.filter(Files::isRegularFile).forEach { path ->
                    val name = root.relativize(path).toString().replace('\\', '/')
                    if (projectionImplementationEntry(name)) record(name, reader.content(path))
                }
            }
        } else {
            JarFile(root.toFile()).use { jar ->
                jar.entries().asSequence().filter { !it.isDirectory && projectionImplementationEntry(it.name) }
                    .forEach { entry ->
                        jar.getInputStream(entry).use { record(entry.name, reader.content(it)) }
                    }
            }
        }
    }
    check(entries.isNotEmpty()) { "Projection implementation classes are unavailable" }
    val digest = MessageDigest.getInstance("SHA-256")
    entries.forEach { digest.update(it.toByteArray(Charsets.UTF_8)); digest.update(0) }
    return java.util.HexFormat.of().formatHex(digest.digest())
}

private fun preparedOutputInventory(root: Path): Map<String, String> = Files.walk(root).use { stream ->
    val reader = PreparedProjectionFileFingerprints.Reader()
    stream.filter(Files::isRegularFile).sorted().iterator().asSequence().associate { file ->
        root.relativize(file).toString().replace('\\', '/') to reader.hash(file)
    }
}

internal fun writePreparedStaticManifest(path: Path, files: List<Path>, model: WinRTMetadataModel) =
    writePreparedStaticManifest(path, files, model, preparedOutputInventory(path.parent.resolve("sources")))

private fun writePreparedStaticManifest(
    path: Path, files: List<Path>, model: WinRTMetadataModel, inventory: Map<String, String>,
) {
    val names = model.namespaces.flatMap { namespace -> namespace.types }.map { type -> type.qualifiedName }.sorted()
    val reader = PreparedProjectionFileFingerprints.Reader()
    val encodedFiles = files.sortedBy(Path::toString).joinToString("\n") { file ->
        val digestHex = reader.hash(file)
        "file\t${Base64.getUrlEncoder().withoutPadding().encodeToString(file.toString().toByteArray())}\t$digestHex"
    }
    val content = buildString {
        append(PREPARED_STATIC_HEADER).append('\n')
        append("types\t").append(names.joinToString(",")).append('\n')
        if (encodedFiles.isNotEmpty()) append(encodedFiles).append('\n')
        inventory.forEach { (relative, digest) ->
            val encoded = Base64.getUrlEncoder().withoutPadding().encodeToString(relative.toByteArray(Charsets.UTF_8))
            append("output\t").append(encoded).append('\t').append(digest).append('\n')
        }
    }
    GradleFileOperations.writeStringIfChanged(path, content)
}

private fun readPreparedInventory(manifest: Path): Map<String, String> {
    val lines = Files.readAllLines(manifest)
    require(lines.firstOrNull() == PREPARED_STATIC_HEADER)
    val expected = mutableMapOf<String, String>()
    for (line in lines.drop(1).filter { it.startsWith("output\t") }) {
        val fields = line.split('\t')
        require(fields.size == 3)
        val relative = String(Base64.getUrlDecoder().decode(fields[1]), Charsets.UTF_8)
        require(expected.put(relative, fields[2]) == null)
    }
    return expected
}

/** Only names enumerated from the actual source tree are ever used for copying. */
internal fun validatedPreparedInventory(sourceRoot: Path): Map<String, String>? = runCatching {
    val manifest = sourceRoot.parent.resolve("manifest.tsv")
    if (!Files.isDirectory(sourceRoot) || !Files.isRegularFile(manifest)) return null
    val expected = readPreparedInventory(manifest)
    preparedOutputInventory(sourceRoot).takeIf { it == expected }
}.getOrNull()

internal fun isPreparedStaticSourceValid(sourceRoot: Path): Boolean = validatedPreparedInventory(sourceRoot) != null

internal fun materializePreparedStaticSources(sourceRoot: Path, generatedRoot: Path) {
    if (Files.isDirectory(sourceRoot)) materializePreparedStaticSources(sourceRoot, generatedRoot, preparedOutputInventory(sourceRoot))
    else clearPreparedStaticSources(generatedRoot)
}

internal fun materializePreparedStaticSources(sourceRoot: Path, generatedRoot: Path, inventory: Map<String, String>) {
    val reader = PreparedProjectionFileFingerprints.Reader()
    inventory.forEach { (relative, hash) ->
        val target = generatedRoot.resolve(relative)
        if (!Files.isRegularFile(target) || reader.hash(target) != hash) {
            Files.createDirectories(target.parent)
            Files.copy(sourceRoot.resolve(relative), target, StandardCopyOption.REPLACE_EXISTING)
        }
    }
    updatePreparedOwnership(generatedRoot, inventory.keys)
}

/** Adopts generated declarations and support records even when no cache ownership manifest exists.
 * Authoring generation bypasses the source cache; disabling local projections must also retire
 * its old projection registrar and XAML support rows, before writing current authoring support.
 */
private fun markedGeneratedProjectionFiles(root: Path, knownFiles: Set<String> = emptySet()): Set<String> {
    if (!Files.isDirectory(root)) return emptySet()
    val overlays = root.resolve(NativeProjectionRecipe.BUSINESS_OVERLAYS_DIRECTORY)
    val marker = overlays.resolve(NativeProjectionRecipe.BUSINESS_OVERLAYS_MARKER)
    val hasOverlays = Files.isRegularFile(marker)
    return Files.walk(root).use { paths ->
        paths.filter { root.relativize(it).toString().replace('\\', '/') !in knownFiles }
            .filter {
                val relative = root.relativize(it).toString().replace('\\', '/')
                isGeneratedWinRTProjectionSource(it.toFile()) || Files.isRegularFile(it) &&
                    (relative.startsWith("kotlin-winrt-support/") ||
                        hasOverlays && (it == marker || it.startsWith(overlays) && relative.endsWith(".kt")) ||
                        relative == "kotlin-winrt-native-recipe/recipe.json" ||
                        relative == "kotlin-winrt-native-recipe/model.bin" ||
                        relative == "kotlin-winrt-native-recipe/model.json")
            }
            .map { root.relativize(it).toString().replace('\\', '/') }
            .toList().toSet()
    }
}

internal fun clearPreparedStaticSources(generatedRoot: Path) = updatePreparedOwnership(generatedRoot, emptySet())

private fun updatePreparedOwnership(generatedRoot: Path, retained: Set<String>) {
    val manifest = generatedRoot.resolve(".kotlin-winrt-prepared-static-files.tsv")
    val known = if (Files.isRegularFile(manifest)) Files.readAllLines(manifest).filter(String::isNotBlank).toSet() else emptySet()
    val previous = known + markedGeneratedProjectionFiles(generatedRoot, known + retained)
    if (previous.isEmpty() && retained.isEmpty()) return
    val normalizedRoot = generatedRoot.toAbsolutePath().normalize()
    (previous - retained).forEach { relative ->
        val target = normalizedRoot.resolve(relative).normalize()
        require(!Path.of(relative).isAbsolute && target.startsWith(normalizedRoot) && target != normalizedRoot) {
            "Prepared static manifest escapes its generated root: $relative"
        }
        Files.deleteIfExists(target)
    }
    GradleFileOperations.writeStringIfChanged(manifest,
        retained.sorted().joinToString("\n", postfix = if (retained.isEmpty()) "" else "\n"))
}
