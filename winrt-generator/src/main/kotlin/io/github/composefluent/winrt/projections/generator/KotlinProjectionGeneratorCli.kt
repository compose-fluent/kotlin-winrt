package io.github.composefluent.winrt.projections.generator

import io.github.composefluent.winrt.metadata.WinRTMetadataSourceResolver
import io.github.composefluent.winrt.metadata.WinRTXmlDocumentation
import io.github.composefluent.winrt.metadata.WinRTMetadataProjectionContext
import io.github.composefluent.winrt.metadata.WinRTMetadataSource
import io.github.composefluent.winrt.metadata.WindowsSdkRootDiscovery
import io.github.composefluent.winrt.metadata.filterProjectionSurface
import io.github.composefluent.winrt.metadata.parseXamlFramework
import io.github.composefluent.winrt.runtime.XamlFramework
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile
import kotlin.io.path.name
import kotlin.streams.asSequence

fun main(args: Array<String>) {
    val options = KotlinProjectionGeneratorOptions.parse(args.toList())
    val metadataSources = options.metadataSources.ifEmpty { listOf(WinRTMetadataSource.windowsSdk()) }
    val cache = WinRTMetadataSourceResolver.resolve(metadataSources)
    val model = cache.load().filterProjectionSurface(
        namespaces = options.namespaces,
        types = options.types,
        excludedNamespaces = options.excludedNamespaces,
        excludedTypes = options.excludedTypes,
        additionalTypeReferences = ::redirectedWinUIXamlProjectionSurfaceTypeReferences,
    )
    val fileCount = KotlinProjectionGenerator(
        documentation = WinRTXmlDocumentation.load(cache.files),
        referenceProjection = options.referenceProjection,
        emitSupportFiles = true,
        projectionContext = WinRTMetadataProjectionContext(
            sources = metadataSources,
            include = options.namespaces + options.types,
            exclude = options.excludedNamespaces + options.excludedTypes,
            excludedTypes = options.excludedTypes,
            additionExclude = options.additionExcludes,
            xamlFramework = options.xamlFramework,
        ),
    ).generateTo(model, options.outputDirectory)

    println("Generated $fileCount Kotlin projection file(s) into ${options.outputDirectory}.")
}

internal data class KotlinProjectionGeneratorOptions(
    val outputDirectory: Path,
    val metadataSources: List<WinRTMetadataSource>,
    val namespaces: Set<String>,
    val types: Set<String>,
    val excludedNamespaces: Set<String>,
    val excludedTypes: Set<String>,
    val additionExcludes: Set<String>,
    val xamlFramework: XamlFramework = XamlFramework.WinUI,
    val referenceProjection: Boolean = false,
) {
    companion object {
        fun parse(args: List<String>): KotlinProjectionGeneratorOptions {
            var outputDirectory: Path? = null
            val metadataSources = mutableListOf<WinRTMetadataSource>()
            val namespaces = mutableSetOf<String>()
            val types = mutableSetOf<String>()
            val excludedNamespaces = mutableSetOf<String>()
            val excludedTypes = mutableSetOf<String>()
            val additionExcludes = mutableSetOf<String>()
            var xamlFramework = XamlFramework.WinUI
            var referenceProjection = false
            var index = 0
            while (index < args.size) {
                when (val arg = args[index]) {
                    "--output" -> outputDirectory = Path.of(args.valueAfter(index, arg)).also { index++ }
                    "--winmd", "--metadata" -> {
                        metadataSources.add(WinRTMetadataSource.parse(args.valueAfter(index, arg)))
                        index++
                    }
                    "--namespace" -> namespaces += args.valueAfter(index, arg).also { index++ }
                    "--type" -> types += args.valueAfter(index, arg).also { index++ }
                    "--exclude-namespace" -> excludedNamespaces += args.valueAfter(index, arg).also { index++ }
                    "--exclude-type" -> excludedTypes += args.valueAfter(index, arg).also { index++ }
                    "--addition-exclude" -> additionExcludes += args.valueAfter(index, arg).also { index++ }
                    "--xaml-framework" -> xamlFramework = parseXamlFramework(args.valueAfter(index, arg)).also { index++ }
                    "--reference" -> referenceProjection = true
                    "--help", "-h" -> printUsageAndExit()
                    else -> error("Unknown argument: $arg")
                }
                index++
            }

            return KotlinProjectionGeneratorOptions(
                outputDirectory = requireNotNull(outputDirectory) { "--output is required." },
                metadataSources = metadataSources,
                namespaces = namespaces,
                types = types,
                excludedNamespaces = excludedNamespaces,
                excludedTypes = excludedTypes,
                additionExcludes = additionExcludes,
                xamlFramework = xamlFramework,
                referenceProjection = referenceProjection,
            )
        }

        fun locateWindowsWinmd(): Path {
            System.getenv("KOTLIN_WINRT_WINDOWS_WINMD")
                ?.takeIf(String::isNotBlank)
                ?.let(Path::of)
                ?.takeIf { it.isRegularFile() }
                ?.let { return it }

            val windowsWinmd = WindowsSdkRootDiscovery.candidateRootsWithRegistry()
                .asSequence()
                .mapNotNull { root -> findWindowsWinmd(root.resolve("UnionMetadata")) }
                .firstOrNull()
            requireNotNull(windowsWinmd) {
                "Windows SDK Windows.winmd was not found. Pass --winmd, install Windows Kits 10, or set KOTLIN_WINRT_WINDOWS_WINMD."
            }
            return windowsWinmd
        }

        private fun findWindowsWinmd(unionMetadata: Path): Path? {
            if (!unionMetadata.isDirectory()) {
                return null
            }
            return runCatching {
                Files.walk(unionMetadata).use { stream ->
                    stream.asSequence()
                        .filter(Files::isRegularFile)
                        .filter { it.name.equals("Windows.winmd", ignoreCase = true) }
                        .filterNot { it.parent.name.equals("Facade", ignoreCase = true) }
                        .sortedBy { it.toString() }
                        .toList()
                        .lastOrNull()
                }
            }.getOrNull()
        }

        private fun printUsageAndExit(): Nothing {
            println(
                """
                Usage: winrt-generator --output <dir> [--reference] [--namespace <name>] [--type <full.name>] [--exclude-namespace <name>] [--exclude-type <full.name>] [--addition-exclude <prefix>] [--xaml-framework winui|uwp] [--winmd <path|sdk|sdk+|version[+]>...]

                If --winmd is omitted, the latest Windows SDK Platform.xml API-contract set is used.
                The XAML framework defaults to winui. Use uwp for Windows.UI.Xaml, including WinUI 2 controls.
                """.trimIndent(),
            )
            kotlin.system.exitProcess(0)
        }
    }
}

private fun List<String>.valueAfter(index: Int, name: String): String {
    require(index + 1 < size) { "$name requires a value." }
    return this[index + 1]
}
