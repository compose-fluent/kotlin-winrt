package io.github.composefluent.windows.toolkit.gradle

import io.github.composefluent.winrt.metadata.WinRTMetadataCache
import io.github.composefluent.winrt.metadata.WinRTMetadataModel
import io.github.composefluent.winrt.metadata.WinRTMetadataSourceKind
import org.gradle.api.GradleException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.charset.StandardCharsets
import java.util.Base64

private const val PREPARED_METADATA_MANIFEST_HEADER = "kotlin-winrt-prepared-metadata-v1"

/** Bound to one worker invocation. WinMD merge order and SDK contracts both affect the model. */
internal class PreparedMetadataSnapshot(cache: WinRTMetadataCache, modelCacheDirectory: Path) {
    private val files = cache.files.toList()
    val model = cache.load(modelCacheDirectory)

    fun load(request: WinRTMetadataCache): WinRTMetadataModel =
        if (request.files == files && request.windowsSdkSelections == model.windowsSdkSelections) model
        else request.load()
}

internal fun readPreparedMetadataCache(path: Path): WinRTMetadataCache {
    val lines = Files.readAllLines(path)
    require(lines.firstOrNull() == PREPARED_METADATA_MANIFEST_HEADER) {
        "Prepared WinRT metadata manifest $path has an unexpected header."
    }
    val resolvedFiles = mutableListOf<io.github.composefluent.winrt.metadata.WinRTResolvedMetadataFile>()
    val sdkSelections = mutableListOf<io.github.composefluent.winrt.metadata.WinRTWindowsSdkSelection>()
    lines.drop(1).filter(String::isNotBlank).forEachIndexed { index, line ->
        val parts = line.split('\t')
        when (parts.firstOrNull()) {
            "file" -> {
                require(parts.size == 4) {
                    "Prepared WinRT metadata manifest $path has malformed file row ${index + 2}."
                }
                val sourceKind = runCatching { WinRTMetadataSourceKind.valueOf(parts[1]) }.getOrElse {
                    throw GradleException("Prepared WinRT metadata manifest $path has unknown source kind '${parts[1]}'.")
                }
                val sourceDescription = decodePreparedMetadataField(parts[2])
                val location = decodePreparedMetadataField(parts[3])
                val file = path.toAbsolutePath().parent.resolve(location).normalize()
                require(Files.isRegularFile(file)) {
                    "Prepared WinRT metadata manifest $path references missing metadata file $file."
                }
                resolvedFiles += io.github.composefluent.winrt.metadata.WinRTResolvedMetadataFile(
                    file = file,
                    sourceKind = sourceKind,
                    sourceDescription = if (sourceDescription == location) file.toString() else sourceDescription,
                )
            }
            "sdk" -> {
                require(parts.size == 3) {
                    "Prepared WinRT metadata manifest $path has malformed SDK row ${index + 2}."
                }
                val contracts = if (parts[2].isBlank()) {
                    emptyList()
                } else {
                    parts[2].split(';').map { encodedContract ->
                        val separator = encodedContract.indexOf('=')
                        require(separator > 0 && separator < encodedContract.lastIndex) {
                            "Prepared WinRT metadata manifest $path has malformed SDK contract row ${index + 2}."
                        }
                        io.github.composefluent.winrt.metadata.WinRTWindowsSdkContract(
                            name = decodePreparedMetadataField(encodedContract.substring(0, separator)),
                            version = decodePreparedMetadataField(encodedContract.substring(separator + 1)),
                        )
                    }
                }
                sdkSelections += io.github.composefluent.winrt.metadata.WinRTWindowsSdkSelection(
                    version = parts[1],
                    contracts = contracts,
                ).normalized()
            }
            else -> throw GradleException(
                "Prepared WinRT metadata manifest $path has unknown row kind '${parts.firstOrNull()}'.",
            )
        }
    }
    val files = resolvedFiles.map { it.file }
    return WinRTMetadataCache(
        files = files,
        resolvedFiles = resolvedFiles,
        windowsSdkSelections = sdkSelections,
    )
}

internal fun writePreparedMetadataCache(path: Path, cache: WinRTMetadataCache) {
    val manifestDirectory = path.toAbsolutePath().normalize().parent
    Files.createDirectories(manifestDirectory)
    val lines = buildList {
        add(PREPARED_METADATA_MANIFEST_HEADER)
        cache.resolvedFiles
            .sortedBy { resolved -> resolved.file.toString().lowercase() }
            .forEach { resolved ->
                val file = resolved.file.toAbsolutePath().normalize()
                val location = if (file.startsWith(manifestDirectory)) {
                    manifestDirectory.relativize(file).joinToString("/")
                } else file.toString()
                val description = if (resolved.sourceDescription == file.toString()) location else resolved.sourceDescription
                add(
                    listOf(
                        "file",
                        resolved.sourceKind.name,
                        encodePreparedMetadataValue(description),
                        encodePreparedMetadataValue(location),
                    ).joinToString("\t"),
                )
            }
        cache.windowsSdkSelections
            .sortedBy { selection -> selection.version }
            .forEach { selection ->
                val contracts = selection.contracts
                    .sortedWith(compareBy({ it.name }, { it.version }))
                    .joinToString(";") { contract ->
                        "${encodePreparedMetadataValue(contract.name)}=${encodePreparedMetadataValue(contract.version)}"
                    }
                add(
                    listOf("sdk", selection.version, contracts).joinToString("\t"),
                )
            }
    }
    GradleFileOperations.writeStringIfChanged(path, lines.joinToString(separator = "\n", postfix = "\n"))
}

private fun encodePreparedMetadataValue(value: String): String =
    Base64.getUrlEncoder().withoutPadding().encodeToString(value.toByteArray(StandardCharsets.UTF_8))

private fun decodePreparedMetadataField(value: String): String =
    String(Base64.getUrlDecoder().decode(value), StandardCharsets.UTF_8)
