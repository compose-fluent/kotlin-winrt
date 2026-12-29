package io.github.composefluent.winrt.runtime

import java.lang.foreign.Arena
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertSame

class NativeOwnedAllocationJvmTest {
    @Test
    fun pointerSlotsPreserveAllBitsAndCheckTheDestination() {
        PlatformAbi.allocateBytesOwned(sizeBytes = 24L, alignmentBytes = 8L).use { memory ->
            val word = RawAddress(Long.MIN_VALUE + 7L)
            PlatformAbi.writePointer(memory.pointer, 8L, word)
            assertEquals(word, PlatformAbi.readPointerAt(memory.pointer, 1))
            PlatformAbi.writePointerAt(memory.pointer, 2, RawAddress(-1L))
            assertEquals(-1L, PlatformAbi.readInt64(PlatformAbi.slice(memory.pointer, 16L, 8L)))
            PlatformAbi.writePointer(memory.pointer, RawAddress.Null)
            assertEquals(RawAddress.Null, PlatformAbi.readPointer(memory.pointer))
            assertEquals(word.value, PlatformAbi.readInt64(RawAddress(memory.pointer.value + 8)))
            assertFailsWith<IndexOutOfBoundsException> { PlatformAbi.readPointerAt(memory.pointer, -1) }
        }
        assertFailsWith<IndexOutOfBoundsException> { PlatformAbi.writePointer(RawAddress.Null, RawAddress.Null) }
        assertFailsWith<IndexOutOfBoundsException> { PlatformAbi.slice(RawAddress.Null, -1L, 8L) }
        assertFailsWith<IllegalArgumentException> { PlatformAbi.slice(RawAddress.Null, Long.MAX_VALUE, 1L) }
    }

    @Test
    fun ownedAllocationUsesGlobalViewAndCanBeFreedFromAnotherThread() {
        val allocation = PlatformAbi.allocateBytesOwned(sizeBytes = 64L, alignmentBytes = 32L)
        assertEquals(0L, allocation.pointer.value % 32L)
        assertEquals(0L, PlatformAbi.readInt64(allocation.pointer))
        assertSame(Arena.global().scope(), allocation.segment.scope())

        allocation.writeInt64(offsetBytes = 8L, value = 0x1020304050607080L)
        assertEquals(
            0x1020304050607080L,
            PlatformAbi.readInt64(RawAddress(allocation.pointer.value + 8L)),
        )

        val closeFailure = AtomicReference<Throwable?>()
        val closeThread = Thread {
            closeFailure.set(runCatching(allocation::close).exceptionOrNull())
        }
        closeThread.start()
        closeThread.join()
        assertNull(closeFailure.get())
    }
}
