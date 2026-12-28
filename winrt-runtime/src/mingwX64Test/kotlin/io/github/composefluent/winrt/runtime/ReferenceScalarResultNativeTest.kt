@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class, kotlin.native.runtime.NativeRuntimeApi::class)

package io.github.composefluent.winrt.runtime

import kotlinx.cinterop.*
import kotlin.native.runtime.GC
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import platform.windows.MEM_COMMIT
import platform.windows.MEM_RELEASE
import platform.windows.MEM_RESERVE
import platform.windows.PAGE_READWRITE
import platform.windows.VirtualAlloc
import platform.windows.VirtualFree

private typealias ReferenceResultThunk = CFunction<(Long, Long) -> Vector128>
private typealias MixedReferenceResultThunk = CFunction<(Long, Long, Long, Long, Long, Long, Long) -> Vector128>

/** C++/WinRT IReference<T>::Value reads a native local and releases the temporary on every exit. */
class ReferenceScalarResultNativeTest {
    @Test
    fun checkedGetterPreservesPresenceAndReleasesExactlyOnceOnBothFailures() {
        ReferenceResultFixture().use { fixture ->
            fun read() = winRTCheckedReferenceResultNoArgs(RawComPtr(fixture.producer.rawValue.toLong()), 0)
            fixture.box[1] = Long.MIN_VALUE
            val result = read()
            assertEquals(Long.MIN_VALUE, result.getLongAt(0))
            assertEquals(17, result.getIntAt(2))
            assertEquals(1, result.getIntAt(3))
            assertEquals(1L, fixture.box[3])
            fixture.box[2] = KnownHResults.E_BOUNDS.value.toLong()
            assertEquals(KnownHResults.E_BOUNDS, assertFailsWith<WinRTRuntimeException> { read() }.hResult)
            assertEquals(2L, fixture.box[3])
            fixture.producer[2] = KnownHResults.E_FAIL.value.toLong()
            assertEquals(KnownHResults.E_FAIL, assertFailsWith<WinRTRuntimeException> { read() }.hResult)
            assertEquals(3L, fixture.box[3])
            fixture.producer[1] = 0L
            fixture.producer[2] = 11L
            assertEquals(0, read().getIntAt(3))
            assertEquals(3L, fixture.box[3])
        }
    }

    @Test
    fun consumesBoxWhenOnlyTheUpperAddressBitsAreSet() {
        val box = allocateAlignedReferenceBox()
        try {
            ReferenceResultFixture().use { fixture ->
                val address = box.rawValue.toLong()
                check(address != 0L && address.toInt() == 0)
                repeat(7) { box[it] = fixture.box[it] }
                fixture.producer[1] = address

                val result = fixture.invoke()
                assertEquals(1, result.getIntAt(3))
                assertEquals(17, result.getIntAt(2))
                assertEquals(123L, result.getLongAt(0))
                assertEquals(1L, box[3])

                box[2] = KnownHResults.E_BOUNDS.value.toLong()
                val failure = fixture.invoke()
                assertEquals(0, failure.getIntAt(3))
                assertEquals(address, failure.getLongAt(0))
                assertEquals(1L, box[3])
                val error = assertFailsWith<WinRTRuntimeException> {
                    winRTCheckReferenceScalarResultFailure(failure.getLongAt(0), failure.getIntAt(2))
                }
                assertEquals(KnownHResults.E_BOUNDS, error.hResult)
                assertEquals(2L, box[3])
            }
        } finally {
            check(VirtualFree(box, 0u, MEM_RELEASE.toUInt()) != 0)
        }
    }

    @Test
    fun preservesFullScalarBitsAndDistinguishesZeroFromNull() {
        ReferenceResultFixture().use { fixture ->
            for (value in listOf(0L, Long.MIN_VALUE, 0x1234_5678_9ABC_DEF0L)) {
                fixture.box[1] = value
                val releases = fixture.box[3]
                val result = fixture.invoke()
                assertEquals(value, result.getLongAt(0))
                assertEquals(17, result.getIntAt(2))
                assertEquals(1, result.getIntAt(3))
                assertEquals(releases + 1, fixture.box[3])
            }
            fixture.producer[1] = 0L
            val result = fixture.invoke()
            assertEquals(0L, result.getLongAt(0))
            assertEquals(11, result.getIntAt(2))
            assertEquals(0, result.getIntAt(3))
            assertEquals(3L, fixture.box[3])
        }
    }

    @Test
    fun failuresRetainExactlyOneBoxUntilErrorTranslation() {
        ReferenceResultFixture().use { fixture ->
            for (producerFailure in listOf(true, false)) {
                fixture.producer[2] = if (producerFailure) KnownHResults.E_FAIL.value.toLong() else 0L
                fixture.box[2] = if (producerFailure) 0L else KnownHResults.E_BOUNDS.value.toLong()
                val releases = fixture.box[3]
                val result = fixture.invoke()
                assertEquals(fixture.box.rawValue.toLong(), result.getLongAt(0))
                assertEquals(0, result.getIntAt(3))
                assertEquals(releases, fixture.box[3])
                val expected = if (producerFailure) KnownHResults.E_FAIL else KnownHResults.E_BOUNDS
                val error = assertFailsWith<WinRTRuntimeException> {
                    winRTCheckReferenceScalarResultFailure(result.getLongAt(0), result.getIntAt(2))
                }
                assertEquals(expected, error.hResult)
                assertEquals(releases + 1, fixture.box[3])
            }
            fixture.producer[1] = 0L
            fixture.producer[2] = KnownHResults.E_FAIL.value.toLong()
            val result = fixture.invoke()
            assertEquals(0L, result.getLongAt(0))
            assertFailsWith<WinRTRuntimeException> {
                winRTCheckReferenceScalarResultFailure(result.getLongAt(0), result.getIntAt(2))
            }
            assertEquals(2L, fixture.box[3])
        }
    }

    @Test
    fun preservesOuterValueAcrossGetterReentryAndReleaseGc() {
        ReferenceResultFixture().use { outer ->
            ReferenceResultFixture().use { inner ->
                outer.box[1] = 0x1234_5678_9000_0000L
                inner.box[1] = 31L
                outer.box[4] = inner.producer.rawValue.toLong()
                outer.box[5] = winRTCreateReferenceScalarResultRecipeThunk(0, 0).value
                outer.box[6] = 1L
                val result = outer.invoke()
                assertEquals(0x1234_5678_9000_001FL, result.getLongAt(0))
                assertEquals(1, result.getIntAt(3))
                assertEquals(1L, outer.box[3])
                assertEquals(1L, inner.box[3])
            }
        }
    }

    @Test
    fun forwardsMixedRegisterAndStackArgumentsBeforeConsumingTheReference() {
        ReferenceResultFixture(mixed = true).use { fixture ->
            val thunk = requireNotNull(winRTCreateReferenceScalarResultRecipeThunk(5, 1L or (2L shl 2))
                .value.toCPointer<MixedReferenceResultThunk>())
            val result = thunk(fixture.producer.rawValue.toLong(), 0L,
                1.25f.toRawBits().toLong(), (-2.5).toRawBits(), Long.MIN_VALUE, -19L, 0x1234_5678_9ABC_DEF0L)
            assertEquals(123L, result.getLongAt(0))
            assertEquals(17, result.getIntAt(2))
            assertEquals(1, result.getIntAt(3))
            assertEquals(1L, fixture.box[3])
        }
    }
}

private fun allocateAlignedReferenceBox(): CPointer<LongVar> {
    // Only the data page needs a special address. Try another 4 GiB boundary
    // if this region of the test process is already in use.
    for (page in 1L..128L) {
        val address = page shl 32
        val storage = VirtualAlloc(
            address.toCPointer<COpaque>(),
            (7 * Long.SIZE_BYTES).convert(),
            MEM_RESERVE.toUInt() or MEM_COMMIT.toUInt(),
            PAGE_READWRITE.toUInt(),
        ) ?: continue
        if (storage.rawValue.toLong() == address) return storage.reinterpret()
        check(VirtualFree(storage, 0u, MEM_RELEASE.toUInt()) != 0)
    }
    error("Could not reserve a test box with the low 32 address bits clear")
}

private class ReferenceResultFixture(mixed: Boolean = false) : AutoCloseable {
    private val boxVtable = nativeHeap.allocArray<COpaquePointerVar>(7)
    private val producerVtable = nativeHeap.allocArray<COpaquePointerVar>(1)
    val box = nativeHeap.allocArray<LongVar>(7)
    val producer = nativeHeap.allocArray<LongVar>(3)

    init {
        repeat(7) { boxVtable[it] = null; box[it] = 0L }
        boxVtable[2] = staticCFunction(::referenceResultRelease).reinterpret()
        boxVtable[6] = staticCFunction(::referenceResultGetValue).reinterpret()
        box[0] = boxVtable.rawValue.toLong()
        box[1] = 123L
        box[2] = 17L
        producerVtable[0] = if (mixed) staticCFunction(::referenceResultMixedProducer).reinterpret()
            else staticCFunction(::referenceResultProducer).reinterpret()
        producer[0] = producerVtable.rawValue.toLong()
        producer[1] = box.rawValue.toLong()
        producer[2] = 11L
    }

    fun invoke(): Vector128 {
        val thunk = requireNotNull(winRTCreateReferenceScalarResultRecipeThunk(0, 0).value.toCPointer<ReferenceResultThunk>())
        return thunk(producer.rawValue.toLong(), 0L)
    }

    override fun close() {
        nativeHeap.free(producer.rawValue)
        nativeHeap.free(box.rawValue)
        nativeHeap.free(producerVtable.rawValue)
        nativeHeap.free(boxVtable.rawValue)
    }
}

private fun referenceResultProducer(self: COpaquePointer?, out: CPointer<COpaquePointerVar>?): Int {
    val state = requireNotNull(self).reinterpret<LongVar>()
    requireNotNull(out).pointed.value = state[1].toCPointer<COpaque>()
    return state[2].toInt()
}

private fun referenceResultMixedProducer(
    self: COpaquePointer?, a: Float, b: Double, c: Long, d: Int, e: Long,
    out: CPointer<COpaquePointerVar>?,
): Int {
    if (a != 1.25f || b != -2.5 || c != Long.MIN_VALUE || d != -19 || e != 0x1234_5678_9ABC_DEF0L)
        return KnownHResults.E_INVALIDARG.value
    return referenceResultProducer(self, out)
}

private fun referenceResultGetValue(self: COpaquePointer?, out: CPointer<LongVar>?): Int {
    val state = requireNotNull(self).reinterpret<LongVar>()
    var value = state[1]
    if (state[4] != 0L) {
        val nested = requireNotNull(state[5].toCPointer<ReferenceResultThunk>())(state[4], 0L)
        if (nested.getIntAt(3) != 1) return KnownHResults.E_FAIL.value
        value += nested.getLongAt(0)
    }
    requireNotNull(out).pointed.value = value
    return state[2].toInt()
}

private fun referenceResultRelease(self: COpaquePointer?): UInt {
    val state = requireNotNull(self).reinterpret<LongVar>()
    state[3] = state[3] + 1
    if (state[6] != 0L) GC.collect()
    return 0u
}
