package io.github.composefluent.windows.toolkit.gradle

import io.github.composefluent.winrt.metadata.WinUIXamlDeclarationIndex
import io.github.composefluent.winrt.metadata.WinUIXamlDeclarations
import io.github.composefluent.winrt.metadata.WinUIXamlDeclarations.CompilerOutput
import io.github.composefluent.winrt.metadata.WinUIXamlPageDeclaration
import kotlinx.serialization.json.*
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

/**
 * XAMLC's KotlinXamlDeclarationWriter owns one XAML file per class. Cache that complete native
 * result, including XBF, and submit changed resources to the same DOM/harvester and validator.
 * No Kotlin interpretation of XAML syntax or binding expressions is involved.
 */
internal class WinUIXamlPageCache(private val root: Path) {
    data class Page(val result: CompilerOutput, val directory: Path, val files: Map<String, String>)

    fun keys(
        input: JsonObject,
        sources: Map<String, File>,
        hashes: Map<String, String>,
        files: () -> Collection<File>,
    ): Map<String, String> {
        // Application resources affect every page, including when an application is added
        // to a previously isolated batch. Skip walking and hashing the toolchain as well.
        if (sources.isEmpty() || input.getValue("XamlApplications").jsonArray.isNotEmpty()) return emptyMap()
        val context = context(input, files())
        return sources.mapValues { (resource, source) ->
            val hash = hashes.getValue(resource)
            textHash(listOf(context, resource, source.absolutePath, hash, fileHash(source.toPath())).joinToString("\u0000"))
        }
    }

    fun read(key: String, resource: String): Page? = runCatching {
        val directory = root.resolve(key)
        val manifest = Json.parseToJsonElement(Files.readString(directory.resolve("manifest.json"))).jsonObject
        val outputFile = directory.resolve("output.json")
        require(fileHash(outputFile) == manifest.getValue("outputHash").jsonPrimitive.content)
        val result = WinUIXamlDeclarations.readCompilerResult(outputFile)
        val (output, plan) = result
        require(plan.resources.isEmpty() && plan.pages.single().resourcePath == resource)
        require(canIsolate(plan))
        output["KotlinImplementation"]?.takeIf { it != JsonNull }?.jsonObject?.let {
            require(it.getValue("DeclarationFingerprint").jsonPrimitive.content == WinUIXamlDeclarations.fingerprint(plan))
        }
        val files = manifest.getValue("files").jsonObject.mapValues { it.value.jsonPrimitive.content }
        require((output.paths("GeneratedXamlFiles") + output.paths("GeneratedXbfFiles")).all {
            val relative = directory.resolve("compiled").toAbsolutePath().normalize()
                .relativize(Path.of(it).toAbsolutePath().normalize()).portable()
            require(payloadFile(directory, relative) == Path.of(it).toAbsolutePath().normalize())
            relative in setOf(resource, resource.substringBeforeLast('.') + ".xbf") &&
                (output["KotlinImplementation"] == JsonNull || relative in files)
        })
        files.forEach { (relative, hash) -> require(fileHash(payloadFile(directory, relative)) == hash) }
        val payload = directory.resolve("compiled")
        if (Files.isDirectory(payload)) Files.walk(payload).use { paths ->
            require(paths.filter(Files::isRegularFile).allMatch { payload.relativize(it).portable() in files })
        }
        Page(result, directory, files)
    }.getOrNull()

    fun write(key: String, page: WinUIXamlPageDeclaration, result: CompilerOutput, compiled: Path) {
        val resource = page.resourcePath
        val output = result.document
        val selected = result.index.copy(pages = listOf(page))
        val names = setOf(resource, resource.substringBeforeLast('.') + ".xbf")
        // Unexpected shared code/payload needs a full native invocation, not an incomplete cache hit.
        if (output.paths("GeneratedCodeFiles").isNotEmpty()) return
        val files = (output.paths("GeneratedXamlFiles") + output.paths("GeneratedXbfFiles"))
            .map(Path::of).map { compiled.relativize(it.toAbsolutePath().normalize()).portable() }
            .filter { it in names && Files.isRegularFile(compiled.resolve(it)) }.distinct()
        // Pass 1 advertises planned XAML/XBF paths but only emits declarations.
        if (!canIsolate(selected) || (output["KotlinImplementation"] != JsonNull && !files.containsAll(names))) return
        val directory = root.resolve(key)
        if (Files.exists(directory)) GradleFileOperations.deleteDirectory(directory)
        Files.createDirectories(directory)
        val hashes = files.associateWith { relative ->
            val source = compiled.resolve(relative)
            val target = payloadFile(directory, relative)
            Files.createDirectories(target.parent)
            Files.copy(source, target, StandardCopyOption.REPLACE_EXISTING)
            fileHash(target)
        }
        val canonical = WinUIXamlDeclarations.canonicalText(selected)
        val declarations = Json.parseToJsonElement(canonical)
        val partial = JsonObject(output + buildMap {
            put("KotlinDeclarations", declarations)
            output["KotlinImplementation"]?.takeIf { it != JsonNull }?.jsonObject?.let { implementation ->
                put("KotlinImplementation", JsonObject(implementation + mapOf(
                    "DeclarationFingerprint" to JsonPrimitive(WinUIXamlDeclarations.canonicalFingerprint(canonical)),
                    "Declarations" to declarations,
                )))
            }
            for (field in listOf("GeneratedXamlFiles", "GeneratedXbfFiles")) {
                put(field, JsonArray(output.paths(field).filter { path ->
                    compiled.relativize(Path.of(path).toAbsolutePath().normalize()).portable() in names
                }.map { path -> JsonPrimitive(payloadFile(directory,
                    compiled.relativize(Path.of(path).toAbsolutePath().normalize()).portable()).toString()) }))
            }
            put("GeneratedXamlPagesFiles", JsonArray(output.paths("GeneratedXamlPagesFiles")
                .filter { it.replace('\\', '/').endsWith(resource) }.map(::JsonPrimitive)))
        })
        Files.writeString(directory.resolve("output.json"), partial.toString())
        Files.writeString(directory.resolve("manifest.json"), buildJsonObject {
            put("outputHash", fileHash(directory.resolve("output.json")))
            put("files", JsonObject(hashes.mapValues { JsonPrimitive(it.value) }))
        }.toString())
    }

    fun materialize(page: Page, compiled: Path): CompilerOutput {
        page.files.forEach { (relative, hash) ->
            val target = payloadFile(compiled.parent, relative, compiled.fileName.toString())
            Files.createDirectories(target.parent)
            if (!Files.isRegularFile(target) || fileHash(target) != hash) {
                Files.copy(payloadFile(page.directory, relative), target, StandardCopyOption.REPLACE_EXISTING)
            }
        }
        val output = page.result.document
        return page.result.copy(document = JsonObject(output + listOf("GeneratedXamlFiles", "GeneratedXbfFiles").associateWith { field ->
            JsonArray(output.paths(field).map { path -> JsonPrimitive(compiled.resolve(
                page.directory.resolve("compiled").toAbsolutePath().normalize()
                    .relativize(Path.of(path).toAbsolutePath().normalize())).toString()) })
        }))
    }

    fun retain(keys: Set<String>) {
        if (!Files.isDirectory(root)) return
        Files.list(root).use { entries -> entries.filter { it.fileName.toString().matches(Regex("[0-9a-f]{64}")) }
            .filter { it.fileName.toString() !in keys }
            .forEach(GradleFileOperations::deleteDirectory) }
    }

    companion object {
        // The native protocol has no resource-dictionary dependency graph. Keep its full batch
        // behavior when application/shared resources could influence another page's output.
        fun canIsolate(index: WinUIXamlDeclarationIndex): Boolean =
            index.resources.isEmpty() &&
                index.pages.none { it.isApplication || it.baseTypeName.endsWith(".ResourceDictionary") }

        private fun Path.portable() = toString().replace('\\', '/')
        private fun payloadFile(directory: Path, relative: String, child: String = "compiled"): Path {
            val payload = directory.resolve(child).toAbsolutePath().normalize()
            val path = payload.resolve(relative).normalize()
            require(!Path.of(relative).isAbsolute && path.startsWith(payload) && path != payload)
            return path
        }

        fun context(input: JsonObject, files: Collection<File>): String {
            val digest = MessageDigest.getInstance("SHA-256")
            digest.update("kotlin-xaml-page-cache-v1\u0000".toByteArray())
            digest.update(JsonObject(input - "XamlPages").toString().toByteArray())
            digest.update(JsonArray(input.getValue("XamlPages").jsonArray.map {
                it.jsonObject.getValue("FullPath")
            }).toString().toByteArray())
            files.filter(File::isFile).distinctBy { it.absolutePath }.sortedBy { it.absolutePath }.forEach { file ->
                digest.update(file.absolutePath.toByteArray()); digest.update(0)
                // Metadata is content-addressed even if a producer preserves its timestamps.
                if (file.extension.equals("winmd", true)) digest.update(fileHash(file.toPath()).toByteArray())
                else digest.update(PreparedProjectionFileFingerprints.content(file.toPath()))
                digest.update(0)
            }
            return java.util.HexFormat.of().formatHex(digest.digest())
        }

        fun symbolsForResources(symbols: JsonObject, index: WinUIXamlDeclarationIndex, resources: Set<String>): JsonObject {
            val selected = select(index, resources)
            val canonical = WinUIXamlDeclarations.canonicalText(selected)
            val classes = selected.pages.map { it.className }.toSet()
            return JsonObject(symbols + mapOf(
                "Declarations" to Json.parseToJsonElement(canonical),
                "DeclarationFingerprint" to JsonPrimitive(WinUIXamlDeclarations.canonicalFingerprint(canonical)),
                "Pages" to JsonArray(symbols.getValue("Pages").jsonArray.filter {
                    it.jsonObject.getValue("ClassName").jsonPrimitive.content in classes
                }),
            ))
        }

        fun merge(outputs: List<CompilerOutput>, symbols: JsonObject?): CompilerOutput {
            require(outputs.isNotEmpty())
            val indexes = outputs.map { it.index }
            require(indexes.map { it.schemaVersion }.distinct().size == 1)
            require(indexes.map { it.framework }.distinct().size == 1) { "Cannot merge XAML resources from different UI frameworks." }
            val plan = indexes.first().copy(resources = indexes.flatMap { it.resources }.distinct().sorted(),
                pages = indexes.flatMap { it.pages }.sortedBy { it.className })
            val declarations = Json.parseToJsonElement(WinUIXamlDeclarations.canonicalText(plan))
            val document = JsonObject(outputs.first().document + buildMap {
                put("KotlinDeclarations", declarations)
                if (symbols != null) put("KotlinImplementation", buildJsonObject {
                    put("SchemaVersion", plan.schemaVersion)
                    // The caller checks the merged native plan against the ORIGINAL semantic contract.
                    put("DeclarationFingerprint", symbols.getValue("DeclarationFingerprint"))
                    put("Declarations", declarations)
                })
                for (field in listOf("GeneratedXamlFiles", "GeneratedXbfFiles", "GeneratedCodeFiles", "GeneratedXamlPagesFiles", "MSBuildLogEntries"))
                    put(field, JsonArray(outputs.flatMap { (it.document[field] as? JsonArray).orEmpty() }.distinct()))
            })
            return CompilerOutput(document, plan)
        }

        private fun select(index: WinUIXamlDeclarationIndex, resources: Set<String>) = index.copy(
            resources = index.resources.filter { it in resources }.sorted(),
            pages = index.pages.filter { it.resourcePath in resources },
        )
        private fun JsonObject.paths(field: String) = (get(field) as? JsonArray).orEmpty().map { it.jsonPrimitive.content }
        private fun textHash(text: String) = projectionContractDigest(text)
        private fun fileHash(path: Path) = PreparedProjectionFileFingerprints.hash(path)
    }
}
