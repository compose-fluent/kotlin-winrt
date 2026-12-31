package io.github.composefluent.winrt.toolchain

import io.github.composefluent.winrt.metadata.WinUIXamlDeclarations
import kotlinx.serialization.json.*
import org.jetbrains.amper.plugins.Configurable
import org.jetbrains.amper.plugins.Input
import org.jetbrains.amper.plugins.Output
import org.jetbrains.amper.plugins.TaskAction
import java.net.URI
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat
import java.util.zip.ZipInputStream
import kotlin.io.path.*

@Configurable
interface XamlSettings {
    val sources: Path?
    val compilerDirectory: Path?
    val genXbfDirectory: Path?
    val hostArch: String get() = "auto"
    /** Supply Microsoft.UI.Xaml.winmd for WinUI. Otherwise use the Windows SDK UWP schema. */
    val winuiMetadata: Path?
    val semanticSymbols: Path?
    val localAssembly: Path?
}

private val checksums = mapOf(
    "win-x64" to "f4fbd1eb41a651fdc091c53167034d81f0c4143f7e22c6ba268dbdb9164ba177",
    "uwp-win-x64" to "964d67b6db8fb2b489b0e74ddfeeb879798ddf5cdd6bd44a9b1c796a39699845",
    "win-arm64" to "b6b29be988aa915255fd3e8d84e33217b0ca7b13d50cd12b1d96c9d1812d97ed",
    "uwp-win-arm64" to "1b3d3bdf1ee85b579a60423b43eabff4a56ed7b9aa319d4ec769134c3e2f11c3",
)

private fun Path.sha256() = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(readBytes()))

private fun compiler(work: Path, local: Path?, host: String, framework: String): Path {
    val root = local ?: work.resolve("compiler").createDirectories().also { directory ->
        val suffix = if (framework == "uwp") "uwp-$host" else host
        val version = "0.1.0-preview.8"
        val url = "https://github.com/compose-fluent/microsoft-ui-xaml/releases/download/" +
            "kotlin-xamlc-v$version/kotlin-xamlc-$version-$suffix.zip"
        val archive = work.resolve("compiler.zip")
        val connection = URI(url).toURL().openConnection().apply {
            connectTimeout = 30_000
            readTimeout = 60_000
        }
        connection.getInputStream().use { Files.copy(it, archive) }
        check(archive.sha256() == checksums.getValue(suffix)) { "XAML compiler checksum mismatch" }
        ZipInputStream(archive.inputStream()).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                val target = directory.resolve(entry.name).normalize()
                require(target.startsWith(directory))
                if (!entry.isDirectory) {
                    target.parent.createDirectories()
                    Files.copy(zip, target)
                }
            }
        }
    }
    val manifest = Json.parseToJsonElement(root.resolve("kotlin-xamlc.json").readText().removePrefix("\uFEFF")).jsonObject
    val compatibility = manifest.getValue("compatibility").jsonObject
    val frameworks = compatibility["frameworks"]?.jsonArray ?: JsonArray(listOf(JsonPrimitive("winui")))
    require(manifest.getValue("protocolVersion").jsonPrimitive.int in 3..4 &&
        manifest.getValue("host").jsonPrimitive.content == host &&
        compatibility.getValue("genXbfHost").jsonPrimitive.content == host &&
        JsonPrimitive(framework) in frameworks)
    val files = manifest.getValue("files").jsonObject
    require("XamlCompiler.exe" in files)
    for ((name, hash) in files) {
        val file = root.resolve(name).normalize()
        require(file.startsWith(root) && file.sha256() == hash.jsonPrimitive.content) { "Invalid compiler file $name" }
    }
    return root.resolve("XamlCompiler.exe")
}

internal fun resolveHost(hostArch: String, jvmArch: String = System.getProperty("os.arch")): String =
    when (hostArch) {
        "auto" -> if (jvmArch.lowercase() in setOf("arm64", "aarch64")) "win-arm64" else "win-x64"
        "win-x64", "win-arm64" -> hostArch
        else -> error("Unsupported XAML host $hostArch")
    }

@TaskAction
@OptIn(ExperimentalPathApi::class)
fun compileXaml(
    @Input metadata: Path, @Input sources: Path?, @Input compilerDirectory: Path?,
    @Input genXbfDirectory: Path?, hostArch: String, @Input winuiMetadata: Path?,
    @Input semanticSymbols: Path?, @Input localAssembly: Path?,
    @Output resources: Path, @Output plans: Path,
) {
    resources.deleteRecursively()
    resources.createDirectories()
    plans.createDirectories()
    plans.resolve("declarations.json").deleteIfExists()
    plans.resolve("implementation.json").deleteIfExists()
    if (sources == null) return
    require(sources.isDirectory()) { "Missing XAML source directory $sources" }
    val files = sources.walk().filter { it.isRegularFile() && it.extension.equals("xaml", true) }.sorted().toList()
    if (files.isEmpty()) return
    val host = resolveHost(hostArch)
    val framework = if (winuiMetadata == null) "uwp" else "winui"
    val tools = genXbfDirectory ?: requireNotNull(winuiMetadata) {
        "Set xaml.genXbfDirectory to the Windows SDK XamlCompiler directory"
    }.parent.parent.resolve("tools")
    require(tools.resolve(host.removePrefix("win-")).resolve("GenXbf.dll").isRegularFile()) { "Missing GenXbf for $host in $tools" }
    val work = Files.createTempDirectory("kotlin-xaml-")
    try {
        val exe = compiler(work, compilerDirectory, host, framework)
        val refs = listOfNotNull(metadata, winuiMetadata)
        fun item(file: Path, link: String? = null) = buildJsonObject {
            put("ItemSpec", file.toString())
            put("FullPath", file.toString())
            if (link != null) {
                put("MSBuild_Link", link)
                put("MSBuild_TargetPath", link)
            }
        }
        val compiled = work.resolve("compiled")
        fun invoke(symbols: JsonObject?): JsonObject {
            val input = buildJsonObject {
                put("ProjectPath", work.resolve("Sample.proj").toString())
                put("ProjectName", "Sample")
                put("RootNamespace", "Sample")
                put("Language", "Kotlin")
                put("LanguageSourceExtension", ".kt")
                put("OutputType", "WinExe")
                put("XamlFramework", framework)
                put("IsPass1", symbols == null)
                put("OutputPath", compiled.toString())
                put("TargetPlatformMinVersion", "10.0.19041.0")
                put("GenXbfPath", tools.toString())
                put("SavedStateFile", work.resolve("state.xml").toString())
                put("ReferenceAssemblies", JsonArray(refs.map { item(it) }))
                val net = Path.of(System.getenv("WINDIR"), "Microsoft.NET/Framework64/v4.0.30319")
                put("ReferenceAssemblyPaths", JsonArray((refs.map { it.parent } + listOf(net)).map { item(it) }))
                put("XamlApplications", JsonArray(emptyList()))
                put("XamlPages", JsonArray(files.map { item(it, it.relativeTo(sources).invariantSeparatorsPathString) }))
                localAssembly?.let { put("LocalAssembly", JsonArray(listOf(item(it)))) }
                symbols?.let { put("KotlinSymbols", it) }
            }
            work.resolve("input.json").writeText(input.toString())
            val output = work.resolve("output.json")
            output.deleteIfExists()
            val status = ProcessBuilder(exe.toString(), "input.json", "output.json")
                .directory(work.toFile()).inheritIO().start().waitFor()
            val result = WinUIXamlDeclarations.readCompilerResult(output)
            check(status == 0) { "XAML compiler exited with $status" }
            return result.document
        }
        val index = WinUIXamlDeclarations.parse(invoke(null).getValue("KotlinDeclarations"))
        require(index.framework.name.equals(framework, ignoreCase = true))
        require(index.pages.isEmpty() || localAssembly != null && semanticSymbols != null) {
            "x:Class requires semanticSymbols and localAssembly from Kotlin semantic export"
        }
        val canonical = WinUIXamlDeclarations.canonicalText(index)
        val fingerprint = WinUIXamlDeclarations.canonicalFingerprint(canonical)
        val symbols = semanticSymbols?.let { Json.parseToJsonElement(it.readText()).jsonObject } ?: buildJsonObject {
            put("SchemaVersion", index.schemaVersion)
            put("Declarations", Json.parseToJsonElement(canonical))
            put("DeclarationFingerprint", fingerprint)
            put("Pages", JsonArray(emptyList()))
        }
        require(symbols.getValue("DeclarationFingerprint").jsonPrimitive.content == fingerprint) {
            "Kotlin semantic symbols do not match the XAML declarations"
        }
        val result = invoke(symbols)
        val implementation = result.getValue("KotlinImplementation").jsonObject
        check(implementation.getValue("DeclarationFingerprint").jsonPrimitive.content == fingerprint)
        for (source in files) {
            val relative = source.relativeTo(sources).invariantSeparatorsPathString.substringBeforeLast('.') + ".xbf"
            val target = resources.resolve(relative)
            target.parent.createDirectories()
            compiled.resolve(relative).copyTo(target)
        }
        // The native compiler also returns logs and absolute paths into the temporary workspace.
        plans.resolve("implementation.json").writeText(buildJsonObject {
            put("KotlinDeclarations", result.getValue("KotlinDeclarations"))
            put("KotlinImplementation", implementation)
        }.toString())
        plans.resolve("declarations.json").writeText(canonical)
        resources.resolve("declarations.json").writeText(canonical)
    } finally {
        work.deleteRecursively()
    }
}
