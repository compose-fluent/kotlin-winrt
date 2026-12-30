package io.github.composefluent.winrt.metadata

import io.github.composefluent.winrt.runtime.Guid
import java.nio.file.AccessDeniedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.security.MessageDigest
import java.util.UUID
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.Json
import kotlinx.serialization.Serializable
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.decodeFromStream
import kotlinx.serialization.json.encodeToStream

private const val MODEL_CACHE_HEADER = "kotlin-winrt-normalized-model-v1"
private const val MODEL_CACHE_SCHEMA = 1

@Serializable
private data class ModelCacheDocument(
    val header: String,
    val schema: Int,
    val model: WinRTMetadataModel? = null,
)

/** Stable serialization for the complete normalized metadata model. */
@OptIn(ExperimentalSerializationApi::class)
object WinRTMetadataModelCodec {
    private val json = Json {
        classDiscriminator = "kind"
        encodeDefaults = true
        explicitNulls = true
    }
    private val compactJson = Json(json) { encodeDefaults = false }

    fun read(path: Path): WinRTMetadataModel {
        val document = runCatching {
            Files.newInputStream(path).buffered().use { input ->
                input.mark(1)
                val binary = input.read() == 'K'.code
                input.reset()
                if (binary) return readBinaryModel(input).normalized()
                json.decodeFromStream<ModelCacheDocument>(input)
            }
        }.getOrElse { error ->
            throw SerializationException("Cannot read WinRT metadata model cache $path: ${error.message}", error)
        }
        require(document.header == MODEL_CACHE_HEADER) {
            "WinRT metadata model cache $path has an incompatible header."
        }
        require(document.schema == MODEL_CACHE_SCHEMA) {
            "WinRT metadata model cache $path has an incompatible schema."
        }
        return (document.model
            ?: throw SerializationException("WinRT metadata model cache $path is missing its model payload.")).normalized()
    }

    fun writeAtomic(path: Path, model: WinRTMetadataModel) = writeAtomic(path, model, json)

    fun writeBinaryAtomic(path: Path, model: WinRTMetadataModel) = writeAtomic(path, model, null)

    /** Legacy compact JSON representation. */
    fun writeCompactAtomic(path: Path, model: WinRTMetadataModel) = writeAtomic(path, model, compactJson)

    private fun writeAtomic(path: Path, model: WinRTMetadataModel, format: Json?) {
        val normalized = model.normalized()
        // The metadata owner corresponds to cswinrt/main.cpp's input cache. Stream the
        // Kotlin persistent representation without an additional JSON tree or full text copy.
        path.parent?.let { Files.createDirectories(it) }
        val temporary = path.resolveSibling(".${path.fileName}.tmp-${UUID.randomUUID()}")
        try {
            if (format == null) {
                Files.newOutputStream(temporary).use { writeBinaryModel(it, normalized) }
            } else {
                val document = ModelCacheDocument(MODEL_CACHE_HEADER, MODEL_CACHE_SCHEMA, normalized)
                Files.newOutputStream(temporary).buffered().use { format.encodeToStream(document, it) }
            }
            try {
                replaceFile(temporary, path)
            } catch (denied: AccessDeniedException) {
                // Windows can deny replacement while a reader holds another writer's result.
                if (!Files.isRegularFile(path) || Files.mismatch(temporary, path) != -1L) throw denied
            }
        } finally {
            Files.deleteIfExists(temporary)
        }
    }

    private fun replaceFile(source: Path, target: Path) {
        try {
            Files.move(source, target, ATOMIC_MOVE, REPLACE_EXISTING)
        } catch (_: java.nio.file.AtomicMoveNotSupportedException) {
            Files.move(source, target, REPLACE_EXISTING)
        }
    }

    /** Content identity of the normalized model, independent of its input file locations. */
    fun fingerprint(model: WinRTMetadataModel): String {
        val digest = MessageDigest.getInstance("SHA-256")
        java.security.DigestOutputStream(java.io.OutputStream.nullOutputStream(), digest).use { output ->
            writeBinaryModel(output, model.normalized())
        }
        return java.util.HexFormat.of().formatHex(digest.digest())
    }

    fun cacheKey(files: List<Path>): String {
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update("kotlin-winrt-normalized-model-v1|cli-reader-v2|ordered-content-v1".toByteArray(Charsets.UTF_8))
        val fileDigest = MessageDigest.getInstance("SHA-256")
        // Match loadDiscoveredFiles' merge order and delimit inputs with fixed-width hashes.
        for (file in files) {
            java.security.DigestInputStream(Files.newInputStream(file), fileDigest).use { input ->
                input.copyTo(java.io.OutputStream.nullOutputStream())
            }
            digest.update(fileDigest.digest())
        }
        return java.util.HexFormat.of().formatHex(digest.digest())
    }
}

object WinRTGuidAsStringSerializer : KSerializer<Guid> {
    override val descriptor: SerialDescriptor = PrimitiveSerialDescriptor("WinRTGuid", PrimitiveKind.STRING)

    override fun serialize(encoder: Encoder, value: Guid) = encoder.encodeString(value.value)

    override fun deserialize(decoder: Decoder): Guid = Guid(decoder.decodeString())
}
