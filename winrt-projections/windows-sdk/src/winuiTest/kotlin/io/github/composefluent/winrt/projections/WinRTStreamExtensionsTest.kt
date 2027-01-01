package io.github.composefluent.winrt.projections

import io.github.composefluent.winrt.runtime.RuntimeScope
import kotlinx.coroutines.runBlocking
import windows.storage.streams.IInputStream
import windows.storage.streams.IOutputStream
import windows.storage.streams.IRandomAccessStream
import windows.storage.streams.readAllBytes
import windows.storage.streams.toRandomAccessStream
import windows.storage.streams.writeBytes
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class WinRTStreamExtensionsTest {
    @Test
    fun emptySmallAndMultiChunkBinaryRoundTrips() {
        RuntimeScope.initializeMultithreaded().use {
            runBlocking {
                for (bytes in listOf(byteArrayOf(), byteArrayOf(-128, 0, -1, 127), ByteArray(150_013) { it.toByte() })) {
                    val stream = bytes.toRandomAccessStream()
                    stream.nativeObject.use {
                        stream.use {
                            assertEquals(0uL, stream.position)
                            assertEquals(bytes.size.toULong(), stream.size)
                            val input: IInputStream = stream
                            assertContentEquals(bytes, input.readAllBytes())
                            assertEquals(bytes.size.toULong(), stream.position)
                            assertContentEquals(byteArrayOf(), stream.readAllBytes())
                            stream.seek(0uL)
                            assertContentEquals(bytes, stream.readAllBytes(4093))
                        }
                    }
                }
            }
        }
    }

    @Test
    fun randomAccessUsesCurrentPositionAndLeavesTheStreamOpen() {
        RuntimeScope.initializeMultithreaded().use {
            runBlocking {
                val stream = byteArrayOf(1, 2).toRandomAccessStream()
                stream.nativeObject.use {
                    stream.use {
                        val random: IRandomAccessStream = stream
                        assertFailsWith<IllegalArgumentException> { random.readAllBytes(0) }
                        assertFailsWith<IllegalArgumentException> { random.readAllBytes(-1) }
                        random.seek(2uL)
                        val output: IOutputStream = random
                        output.writeBytes(byteArrayOf(-1, 0, 127), flush = false)
                        random.writeBytes(byteArrayOf())
                        assertEquals(5uL, random.position)
                        random.seek(1uL)
                        assertContentEquals(byteArrayOf(2, -1, 0, 127), random.readAllBytes(1))
                    }
                }
            }
        }
    }
}
