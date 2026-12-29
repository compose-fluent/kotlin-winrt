package io.github.composefluent.winrt.runtime

import java.io.DataInputStream
import kotlin.test.assertEquals
import kotlin.test.assertTrue

internal fun assertCodeLengths(className: String, limit: Int, vararg methods: String, overloads: Int = 1) {
    val resource = className.replace('.', '/') + ".class"
    val stream = checkNotNull(Thread.currentThread().contextClassLoader.getResourceAsStream(resource)) { resource }
    val lengths = DataInputStream(stream.buffered()).use { it.codeLengths() }
    for (name in methods) {
        val sizes = lengths[name].orEmpty()
        assertEquals(overloads, sizes.size, "$className.$name overloads with Code")
        for (size in sizes) {
            assertTrue(size in 1..limit, "$className.$name uses $size bytes (limit $limit)")
        }
    }
}

// JVMS 4.4 and 4.7.3. Only UTF-8 entries and the Code header are needed.
private fun DataInputStream.codeLengths(): Map<String, List<Int>> {
    check(readInt() == 0xCAFEBABE.toInt())
    skipNBytes(4)
    val pool = arrayOfNulls<String>(readUnsignedShort())
    var index = 1
    while (index < pool.size) {
        when (val tag = readUnsignedByte()) {
            1 -> pool[index] = readUTF()
            3, 4, 9, 10, 11, 12, 17, 18 -> skipNBytes(4)
            5, 6 -> {
                skipNBytes(8)
                index++ // long and double occupy two entries
            }
            7, 8, 16, 19, 20 -> skipNBytes(2)
            15 -> skipNBytes(3)
            else -> error("Unknown constant pool tag $tag")
        }
        index++
    }
    skipNBytes(6)
    skipNBytes(2L * readUnsignedShort())
    val lengths = mutableMapOf<String, MutableList<Int>>()
    fun readMembers(methods: Boolean) {
        repeat(readUnsignedShort()) {
            readUnsignedShort() // access flags
            val name = checkNotNull(pool[readUnsignedShort()])
            readUnsignedShort() // descriptor
            repeat(readUnsignedShort()) {
                val attribute = pool[readUnsignedShort()]
                val length = readInt().toLong()
                if (methods && attribute == "Code") {
                    skipNBytes(4) // max_stack, max_locals
                    lengths.getOrPut(name) { mutableListOf() }.add(readInt())
                    skipNBytes(length - 8)
                } else {
                    skipNBytes(length)
                }
            }
        }
    }
    readMembers(methods = false)
    readMembers(methods = true)
    return lengths
}
