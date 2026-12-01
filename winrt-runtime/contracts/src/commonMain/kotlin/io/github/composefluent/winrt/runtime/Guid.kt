package io.github.composefluent.winrt.runtime

// The projection compiler supplies both ABI words and the verified canonical
// spelling for metadata constants. Dynamic text uses the validating constructor.
class Guid @PublishedApi internal constructor(
    val abiLowBits: Long,
    val abiHighBits: Long,
    private val canonicalValue: String?,
) {
    constructor(value: String) : this(parseGuid(value))

    // Only ABI words enter this path. Expose construction to the inline reader so
    // Native can keep a non-escaping GUID off the heap.
    @PublishedApi
    internal constructor(abiLowBits: Long, abiHighBits: Long) : this(abiLowBits, abiHighBits, null)

    private constructor(parsed: ParsedGuid) : this(
        abiLowBits = parsed.abiLowBits,
        abiHighBits = parsed.abiHighBits,
        canonicalValue = parsed.canonicalValue,
    )

    val value: String
        get() = canonicalValue ?: formatCanonicalValue(abiLowBits, abiHighBits)

    override fun toString(): String = value

    override fun equals(other: Any?): Boolean =
        other is Guid && abiLowBits == other.abiLowBits && abiHighBits == other.abiHighBits

    override fun hashCode(): Int = 31 * abiLowBits.hashCode() + abiHighBits.hashCode()

    fun toNetworkBytes(): ByteArray {
        val littleEndianBytes = toLittleEndianBytes()
        return byteArrayOf(
            littleEndianBytes[3],
            littleEndianBytes[2],
            littleEndianBytes[1],
            littleEndianBytes[0],
            littleEndianBytes[5],
            littleEndianBytes[4],
            littleEndianBytes[7],
            littleEndianBytes[6],
            littleEndianBytes[8],
            littleEndianBytes[9],
            littleEndianBytes[10],
            littleEndianBytes[11],
            littleEndianBytes[12],
            littleEndianBytes[13],
            littleEndianBytes[14],
            littleEndianBytes[15],
        )
    }

    fun toLittleEndianBytes(): ByteArray =
        ByteArray(BYTE_SIZE).also { bytes ->
            unpackAbiWord(abiLowBits, bytes, 0)
            unpackAbiWord(abiHighBits, bytes, Long.SIZE_BYTES)
        }

    companion object {
        const val BYTE_SIZE: Int = 16

        /**
         * Rehydrates a GUID that was already read in its native ABI layout.
         * The two words are in little-endian WinRT memory order.
         */
        @Suppress("NOTHING_TO_INLINE")
        inline fun fromAbiWords(
            abiLowBits: Long,
            abiHighBits: Long,
        ): Guid = Guid(abiLowBits, abiHighBits)

        fun fromNetworkBytes(bytes: ByteArray): Guid {
            require(bytes.size == BYTE_SIZE) { "GUID bytes must be exactly $BYTE_SIZE bytes long." }
            return fromNetworkBytesPrefix(bytes)
        }

        fun fromNetworkBytesPrefix(bytes: ByteArray): Guid {
            require(bytes.size >= BYTE_SIZE) { "GUID bytes must contain at least $BYTE_SIZE bytes." }
            return Guid(
                abiLowBits = packAbiWord(
                    bytes[3],
                    bytes[2],
                    bytes[1],
                    bytes[0],
                    bytes[5],
                    bytes[4],
                    bytes[7],
                    bytes[6],
                ),
                abiHighBits = packAbiWord(
                    bytes[8],
                    bytes[9],
                    bytes[10],
                    bytes[11],
                    bytes[12],
                    bytes[13],
                    bytes[14],
                    bytes[15],
                ),
                canonicalValue = null,
            )
        }

        fun fromLittleEndianBytes(bytes: ByteArray): Guid {
            require(bytes.size == BYTE_SIZE) { "GUID bytes must be exactly $BYTE_SIZE bytes long." }
            return Guid(
                abiLowBits = packAbiWord(bytes, 0),
                abiHighBits = packAbiWord(bytes, Long.SIZE_BYTES),
                canonicalValue = null,
            )
        }
    }
}

private data class ParsedGuid(
    val abiLowBits: Long,
    val abiHighBits: Long,
    val canonicalValue: String,
)

private fun parseGuid(value: String): ParsedGuid {
    val canonicalValue = canonicalGuidText(value)
    // CsWinRT passes GUID text to System.Guid. For our canonical D representation,
    // validate the separators once and validate the hex digits while decoding the ABI bytes.
    if (canonicalValue.length != 36 || canonicalValue[8] != '-' || canonicalValue[13] != '-' ||
        canonicalValue[18] != '-' || canonicalValue[23] != '-'
    ) throw IllegalArgumentException("Invalid GUID: $value")
    fun byteAt(index: Int): Byte {
        val high = hexDigit(canonicalValue[index])
        val low = hexDigit(canonicalValue[index + 1])
        if ((high or low) < 0) throw IllegalArgumentException("Invalid GUID: $value")
        return ((high shl 4) or low).toByte()
    }
    return ParsedGuid(
        abiLowBits = packAbiWord(
            byteAt(6),
            byteAt(4),
            byteAt(2),
            byteAt(0),
            byteAt(11),
            byteAt(9),
            byteAt(16),
            byteAt(14),
        ),
        abiHighBits = packAbiWord(
            byteAt(19),
            byteAt(21),
            byteAt(24),
            byteAt(26),
            byteAt(28),
            byteAt(30),
            byteAt(32),
            byteAt(34),
        ),
        canonicalValue = canonicalValue,
    )
}

// GUID digits are ASCII. Keep the full case mapping only for non-ASCII input:
// it can change the length before D-format validation (for example U+FB00 -> FF).
private fun canonicalGuidText(value: String): String {
    for (index in value.indices) {
        val char = value[index]
        if (char.code > 0x7F) return value.uppercase()
        if (char in 'a'..'f') {
            val chars = value.toCharArray()
            for (i in index until chars.size) {
                val digit = chars[i]
                if (digit.code > 0x7F) return value.uppercase()
                if (digit in 'a'..'f') chars[i] = digit - ('a' - 'A')
            }
            return chars.concatToString()
        }
    }
    return value
}

private fun hexDigit(char: Char): Int = when (char) {
    in '0'..'9' -> char - '0'
    in 'A'..'F' -> char - 'A' + 10
    else -> -1
}

private fun packAbiWord(
    byte0: Byte,
    byte1: Byte,
    byte2: Byte,
    byte3: Byte,
    byte4: Byte,
    byte5: Byte,
    byte6: Byte,
    byte7: Byte,
): Long =
    byte0.toUByte().toLong() or
        (byte1.toUByte().toLong() shl 8) or
        (byte2.toUByte().toLong() shl 16) or
        (byte3.toUByte().toLong() shl 24) or
        (byte4.toUByte().toLong() shl 32) or
        (byte5.toUByte().toLong() shl 40) or
        (byte6.toUByte().toLong() shl 48) or
        (byte7.toUByte().toLong() shl 56)

private fun packAbiWord(
    bytes: ByteArray,
    offset: Int,
): Long =
    packAbiWord(
        bytes[offset],
        bytes[offset + 1],
        bytes[offset + 2],
        bytes[offset + 3],
        bytes[offset + 4],
        bytes[offset + 5],
        bytes[offset + 6],
        bytes[offset + 7],
    )

private fun unpackAbiWord(
    word: Long,
    destination: ByteArray,
    offset: Int,
) {
    repeat(Long.SIZE_BYTES) { index ->
        destination[offset + index] = (word ushr (index * Byte.SIZE_BITS)).toByte()
    }
}

private fun formatCanonicalValue(
    abiLowBits: Long,
    abiHighBits: Long,
): String {
    val bytes = ByteArray(Guid.BYTE_SIZE)
    unpackAbiWord(abiLowBits, bytes, 0)
    unpackAbiWord(abiHighBits, bytes, Long.SIZE_BYTES)
    return buildString(36) {
        appendHexByte(bytes[3])
        appendHexByte(bytes[2])
        appendHexByte(bytes[1])
        appendHexByte(bytes[0])
        append('-')
        appendHexByte(bytes[5])
        appendHexByte(bytes[4])
        append('-')
        appendHexByte(bytes[7])
        appendHexByte(bytes[6])
        append('-')
        appendHexByte(bytes[8])
        appendHexByte(bytes[9])
        append('-')
        for (index in 10 until Guid.BYTE_SIZE) {
            appendHexByte(bytes[index])
        }
    }
}

private fun StringBuilder.appendHexByte(value: Byte) {
    val unsigned = value.toInt() and 0xFF
    append(HEX_DIGITS[unsigned ushr 4])
    append(HEX_DIGITS[unsigned and 0x0F])
}

private const val HEX_DIGITS = "0123456789ABCDEF"

fun guidOf(value: String): Guid = Guid(value)

