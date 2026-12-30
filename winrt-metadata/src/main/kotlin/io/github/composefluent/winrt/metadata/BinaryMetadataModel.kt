@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package io.github.composefluent.winrt.metadata

import java.io.DataInputStream
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.SerializationStrategy
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.AbstractDecoder
import kotlinx.serialization.encoding.AbstractEncoder
import kotlinx.serialization.modules.EmptySerializersModule

// Positional, including defaults. Bump the version for field/order or enum changes.
// String id zero defines the next one-based id in traversal order.
private val magic = "Kotlin-winrt-normalized-model-bin-v2".encodeToByteArray()

internal fun writeBinaryModel(stream: OutputStream, model: WinRTMetadataModel) {
    stream.write(magic)
    val encoder = ModelEncoder(stream)
    WinRTMetadataModel.serializer().serialize(encoder, model)
    encoder.drain()
}

internal fun readBinaryModel(stream: InputStream): WinRTMetadataModel {
    require(stream.readNBytes(magic.size).contentEquals(magic)) { "Unsupported binary metadata model" }
    val model = WinRTMetadataModel.serializer().deserialize(ModelDecoder(DataInputStream(stream)))
    require(stream.read() == -1) { "Trailing binary metadata" }
    return model
}

private class ModelEncoder(private val output: OutputStream) : AbstractEncoder() {
    override val serializersModule = EmptySerializersModule()
    // Batch the many single-byte counts, flags and IDs without a stream call per byte.
    private val buffer = ByteBuffer.allocate(DEFAULT_BUFFER_SIZE)
    private val strings = HashMap<String, Int>()
    private val signatures = HashMap<WinRTTypeRef, Int>()
    private val attributes = HashMap<WinRTCustomAttributeDefinition, Int>()

    // Signatures and attributes recur across many owners. Zero introduces a value.
    // Assign its ID after its children so nested type references can be read in one pass.
    override fun <T> encodeSerializableValue(serializer: SerializationStrategy<T>, value: T) {
        when (serializer) {
            WinRTTypeRef.serializer() -> encodeShared(value as WinRTTypeRef, WinRTTypeRef.serializer(), signatures)
            WinRTCustomAttributeDefinition.serializer() ->
                encodeShared(value as WinRTCustomAttributeDefinition, WinRTCustomAttributeDefinition.serializer(), attributes)
            // All model lists start with a varint count. Skip iterator creation for empty lists.
            else -> if (value is List<*> && value.isEmpty()) unsigned(0) else serializer.serialize(this, value)
        }
    }

    private fun <T> encodeShared(value: T, serializer: SerializationStrategy<T>, ids: HashMap<T, Int>) {
        val id = ids[value]
        if (id != null) return unsigned(id)
        unsigned(0)
        serializer.serialize(this, value)
        ids[value] = ids.size + 1
    }

    fun drain() {
        output.write(buffer.array(), 0, buffer.position())
        buffer.clear()
    }

    private fun byte(value: Int) {
        if (!buffer.hasRemaining()) drain()
        buffer.put(value.toByte())
    }

    private fun unsigned(value: Int) {
        var bits = value
        while (bits and 127.inv() != 0) {
            byte(bits or 128)
            bits = bits ushr 7
        }
        byte(bits)
    }

    override fun beginCollection(descriptor: SerialDescriptor, collectionSize: Int): ModelEncoder {
        unsigned(collectionSize)
        return this
    }

    override fun encodeString(value: String) {
        val id = strings[value]
        if (id != null) return unsigned(id)
        strings[value] = strings.size + 1
        unsigned(0)
        val bytes = value.encodeToByteArray(throwOnInvalidSequence = true)
        unsigned(bytes.size)
        if (bytes.size > buffer.remaining()) drain()
        if (bytes.size > buffer.capacity()) output.write(bytes) else buffer.put(bytes)
    }

    override fun encodeNull() = byte(0)
    override fun encodeNotNullMark() = byte(1)
    override fun encodeBoolean(value: Boolean) = byte(if (value) 1 else 0)
    override fun encodeInt(value: Int) = unsigned((value shl 1) xor (value shr 31))
    override fun encodeLong(value: Long) {
        if (buffer.remaining() < Long.SIZE_BYTES) drain()
        buffer.putLong(value)
    }
    override fun encodeDouble(value: Double) = encodeLong(value.toBits())
    override fun encodeEnum(enumDescriptor: SerialDescriptor, index: Int) = unsigned(index)
}

private class ModelDecoder(private val input: DataInputStream) : AbstractDecoder() {
    override val serializersModule = EmptySerializersModule()
    private val strings = ArrayList<String>()
    private val signatures = ArrayList<WinRTTypeRef>()
    private val attributes = ArrayList<WinRTCustomAttributeDefinition>()

    @Suppress("UNCHECKED_CAST")
    override fun <T> decodeSerializableValue(deserializer: DeserializationStrategy<T>): T =
        when (deserializer) {
            WinRTTypeRef.serializer() -> decodeShared(WinRTTypeRef.serializer(), signatures) as T
            WinRTCustomAttributeDefinition.serializer() ->
                decodeShared(WinRTCustomAttributeDefinition.serializer(), attributes) as T
            else -> deserializer.deserialize(this)
        }

    private fun <T> decodeShared(deserializer: DeserializationStrategy<T>, values: ArrayList<T>): T {
        val id = unsigned()
        return if (id == 0) deserializer.deserialize(this).also(values::add) else values[id - 1]
    }

    private fun unsigned(): Int {
        var value = 0
        for (shift in 0..28 step 7) {
            val byte = input.readUnsignedByte()
            require(shift < 28 || byte < 16)
            value = value or ((byte and 127) shl shift)
            if (byte < 128) return value
        }
        error("Invalid metadata integer")
    }

    override fun decodeSequentially() = true
    override fun decodeElementIndex(descriptor: SerialDescriptor): Int = error("Expected sequential model")
    override fun decodeCollectionSize(descriptor: SerialDescriptor) = unsigned().also { require(it in 0..16_777_216) }

    override fun decodeString(): String {
        val id = unsigned()
        if (id != 0) return strings[id - 1]
        val length = unsigned()
        val bytes = input.readNBytes(length)
        require(bytes.size == length)
        return bytes.decodeToString(throwOnInvalidSequence = true).also(strings::add)
    }

    override fun decodeNotNullMark() = decodeBoolean()
    override fun decodeBoolean() = input.readUnsignedByte().also { require(it <= 1) } == 1
    override fun decodeInt() = unsigned().let { (it ushr 1) xor -(it and 1) }
    override fun decodeLong() = input.readLong()
    override fun decodeDouble() = input.readDouble()
    override fun decodeEnum(enumDescriptor: SerialDescriptor) = unsigned()
}
