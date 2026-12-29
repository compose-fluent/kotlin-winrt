@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package io.github.composefluent.winrt.metadata

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.InputStream
import java.io.OutputStream
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.AbstractDecoder
import kotlinx.serialization.encoding.AbstractEncoder
import kotlinx.serialization.modules.EmptySerializersModule

// Positional, including defaults. Bump the version for field/order or enum changes.
// String id zero defines the next one-based id in traversal order.
private val magic = "Kotlin-winrt-normalized-model-bin-v1".encodeToByteArray()

internal fun writeBinaryModel(stream: OutputStream, model: WinRTMetadataModel) {
    stream.write(magic)
    WinRTMetadataModel.serializer().serialize(ModelEncoder(DataOutputStream(stream)), model)
}

internal fun readBinaryModel(stream: InputStream): WinRTMetadataModel {
    require(stream.readNBytes(magic.size).contentEquals(magic)) { "Unsupported binary metadata model" }
    val model = WinRTMetadataModel.serializer().deserialize(ModelDecoder(DataInputStream(stream)))
    require(stream.read() == -1) { "Trailing binary metadata" }
    return model
}

private class ModelEncoder(private val output: DataOutputStream) : AbstractEncoder() {
    override val serializersModule = EmptySerializersModule()
    private val strings = HashMap<String, Int>()

    private fun unsigned(value: Int) {
        var bits = value
        while (bits and 127.inv() != 0) {
            output.writeByte(bits or 128)
            bits = bits ushr 7
        }
        output.writeByte(bits)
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
        output.write(bytes)
    }

    override fun encodeNull() = output.writeByte(0)
    override fun encodeNotNullMark() = output.writeByte(1)
    override fun encodeBoolean(value: Boolean) = output.writeBoolean(value)
    override fun encodeInt(value: Int) = unsigned((value shl 1) xor (value shr 31))
    override fun encodeLong(value: Long) = output.writeLong(value)
    override fun encodeDouble(value: Double) = output.writeDouble(value)
    override fun encodeEnum(enumDescriptor: SerialDescriptor, index: Int) = unsigned(index)
}

private class ModelDecoder(private val input: DataInputStream) : AbstractDecoder() {
    override val serializersModule = EmptySerializersModule()
    private val strings = ArrayList<String>()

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
