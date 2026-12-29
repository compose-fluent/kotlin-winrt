package io.github.composefluent.winrt.runtime

/**
 * JVM projection index wire format shared by both compiler back ends and the runtime.
 * Each row is a signed hash (two UTF-16 code units), block, resolver slot and text offset.
 * Segments fit one CONSTANT_Utf8 even if every code unit needs three modified UTF-8 bytes.
 * Equal hashes stay in producer order. Callers must compare full keys before dispatch.
 */
@InternalWinRTApi
class JvmProjectionIndex(val segments: Array<String>) {
    val size = if (segments.isEmpty()) 0 else segments.lastIndex * ROWS + segments.last().length / WIDTH

    private fun word(index: Int, field: Int): Int =
        segments[index / ROWS][index % ROWS * WIDTH + field].code

    fun hash(index: Int): Int = (word(index, 0) shl 16) or word(index, 1)
    fun block(index: Int): Int = word(index, 2)
    fun slot(index: Int): Int = word(index, 3)
    fun offset(index: Int): Int = word(index, 4)

    inline fun candidates(hash: Int, visit: (Int) -> Unit) {
        var low = 0
        var high = size
        while (low < high) {
            val mid = (low + high) ushr 1
            if (this.hash(mid) < hash) low = mid + 1 else high = mid
        }
        while (low < size && this.hash(low) == hash) visit(low++)
    }

    class Tables(val names: JvmProjectionIndex, val classes: JvmProjectionIndex, val interfaces: JvmProjectionIndex)

    companion object {
        private const val WIDTH = 5
        private const val ROWS = 4096

        // Keep this independent of changes to Guid.hashCode() in a future runtime.
        fun interfaceHash(iid: Guid): Int = 31 * iid.abiLowBits.hashCode() + iid.abiHighBits.hashCode()

        /** Only run in the producer, or as the compatibility adapter for old embedded blocks. */
        fun encode(records: List<String>): Tables {
            data class Entry(val hash: Int, val block: Int, val slot: Int, val offset: Int)
            fun table(entries: MutableList<Entry>): JvmProjectionIndex {
                entries.sortBy { it.hash }
                val segments = entries.chunked(ROWS) { rows ->
                    buildString(rows.size * WIDTH) {
                        for (row in rows) {
                            append((row.hash ushr 16).toChar())
                            append(row.hash.toChar())
                            append(row.block.toChar())
                            append(row.slot.toChar())
                            append(row.offset.toChar())
                        }
                    }
                }
                return JvmProjectionIndex(segments.toTypedArray())
            }
            val names = mutableListOf<Entry>()
            val classes = mutableListOf<Entry>()
            val interfaces = mutableListOf<Entry>()
            val seen = hashSetOf<String>()
            require(records.size <= Char.MAX_VALUE.code)
            records.forEachIndexed { block, text ->
                require(text.length <= Char.MAX_VALUE.code)
                var offset = 0
                var slot = 0
                while (offset < text.length) {
                    val end = text.indexOf('\n', offset).let { if (it < 0) text.length else it }
                    val fields = text.substring(offset, end).split('\t')
                    require(fields.size == 5 && fields[0].isNotEmpty() && fields[1].isNotEmpty()) {
                        "Invalid projection block $block at row $slot"
                    }
                    require(seen.add(fields[1])) { "Duplicate generated WinRT projection '${fields[1]}'" }
                    names += Entry(fields[1].hashCode(), block, slot, offset)
                    classes += Entry(fields[0].hashCode(), block, slot, offset)
                    if (fields[4].isNotEmpty()) {
                        interfaces += Entry(interfaceHash(Guid(fields[4])), block, slot, offset)
                    }
                    offset = end + 1
                    slot++
                }
            }
            return Tables(table(names), table(classes), table(interfaces))
        }
    }
}
