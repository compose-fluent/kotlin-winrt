package io.github.composefluent.winrt.projections

import io.github.composefluent.winrt.runtime.RuntimeScope
import io.github.composefluent.winrt.runtime.WinRTUnsupportedOperationException
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import windows.storage.streams.IBuffer
import windows.storage.streams.copyFrom
import windows.storage.streams.copyTo
import windows.storage.streams.toByteArray
import windows.storage.streams.toWinRTBuffer

class WinRTBufferExtensionsTest {
    @Test
    fun realBufferRoundTripsSlicesAndUpdatesLength() {
        RuntimeScope.initializeMultithreaded().use {
            val source = byteArrayOf(1, -128, 0, 127, -1, 6)
            val buffer = source.toWinRTBuffer(offset = 1, count = 4)
            buffer.nativeObject.use {
                val view: IBuffer = buffer
                assertEquals(4u, view.capacity)
                assertEquals(4u, view.length)
                source[1] = 42
                assertContentEquals(byteArrayOf(-128, 0, 127, -1), view.toByteArray())
                val destination = ByteArray(6) { 7 }
                view.copyTo(destination, destinationOffset = 2, sourceOffset = 1)
                assertContentEquals(byteArrayOf(7, 7, 0, 127, -1, 7), destination)
                view.copyFrom(source, sourceOffset = 4)
                assertEquals(2u, view.length)
                assertContentEquals(byteArrayOf(-1, 6), view.toByteArray())
                assertFailsWith<IllegalArgumentException> { view.copyFrom(source) }
                assertFailsWith<IllegalArgumentException> { view.copyTo(destination, count = 3) }
                assertFailsWith<IllegalArgumentException> { view.copyTo(destination, destinationOffset = 5) }
                assertFailsWith<IllegalArgumentException> { view.copyTo(destination, sourceOffset = -1) }
                assertFailsWith<IllegalArgumentException> { view.copyFrom(source, 2, Int.MAX_VALUE) }
                assertContentEquals(byteArrayOf(-1, 6), view.toByteArray())
                view.copyFrom(byteArrayOf())
                assertEquals(0u, view.length)
                assertContentEquals(byteArrayOf(), view.toByteArray())
                view.copyTo(destination, destination.size)
            }
        }
    }

    @Test
    fun emptyAndInvalidConstructionRanges() {
        RuntimeScope.initializeMultithreaded().use {
            val empty = byteArrayOf().toWinRTBuffer()
            empty.nativeObject.use {
                assertEquals(0u, empty.length)
                assertEquals(0u, empty.capacity)
                assertContentEquals(byteArrayOf(), empty.toByteArray())
            }
            val source = byteArrayOf(1)
            assertFailsWith<IllegalArgumentException> { source.toWinRTBuffer(-1) }
            assertFailsWith<IllegalArgumentException> { source.toWinRTBuffer(1, Int.MAX_VALUE) }
            assertFailsWith<IllegalArgumentException> { source.toWinRTBuffer(0, -1) }
        }
    }

    @Test
    fun unsupportedReceiverCannotPublishALengthForAnUnsuccessfulCopy() {
        val buffer = object : IBuffer {
            override val capacity = 1u
            override var length = 0u
        }
        assertFailsWith<WinRTUnsupportedOperationException> { buffer.copyFrom(byteArrayOf(42)) }
        assertEquals(0u, buffer.length)
    }
}
