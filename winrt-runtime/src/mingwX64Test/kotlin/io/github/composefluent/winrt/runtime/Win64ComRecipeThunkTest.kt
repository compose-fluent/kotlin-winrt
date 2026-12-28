@file:OptIn(
    kotlinx.cinterop.ExperimentalForeignApi::class,
    kotlin.ExperimentalUnsignedTypes::class,
    kotlin.native.concurrent.ObsoleteWorkersApi::class,
)

package io.github.composefluent.winrt.runtime

import kotlinx.cinterop.CFunction
import kotlinx.cinterop.COpaque
import kotlinx.cinterop.COpaquePointer
import kotlinx.cinterop.COpaquePointerVar
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.FloatVar
import kotlinx.cinterop.IntVar
import kotlinx.cinterop.LongVar
import kotlinx.cinterop.UShortVar
import kotlinx.cinterop.Vector128
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.get
import kotlinx.cinterop.invoke
import kotlinx.cinterop.nativeHeap
import kotlinx.cinterop.pointed
import kotlinx.cinterop.rawValue
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.set
import kotlinx.cinterop.staticCFunction
import kotlinx.cinterop.toCPointer
import kotlinx.cinterop.value
import kotlin.native.concurrent.ThreadLocal
import kotlin.native.concurrent.TransferMode
import kotlin.native.concurrent.Worker
import kotlin.native.concurrent.waitWorkerTermination
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals

private const val mixedHResult = 0x10203040
private const val packedHResult = 0x11223344
private const val innerHResult = 0x01020304
private const val outerHResult = 0x05060708
private const val innerValue = 0x1020_3040_5060_7080L
private const val outerValue = 0x1122_3344_5566_7788L
private const val hStringHResult = 0x21324354
private const val scalarHStringInputHResult = 0x31425364
private const val scalarHStringInputValue = 0x7766_5544_3322_1100L
private const val highArityHResult = 0x41526374

private typealias HResultRecipeThunk7 =
    CFunction<(Long, Long, Long, Long, Long, Long, Long, Long, Long) -> Int>
private typealias HResultRecipeThunk12 =
    CFunction<(
        Long, Long, Long, Long, Long, Long, Long,
        Long, Long, Long, Long, Long, Long, Long,
    ) -> Int>
private typealias PackedRecipeThunk1 = CFunction<(Long, Long, Long) -> Long>
private typealias ScalarRecipeThunk1 = CFunction<(Long, Long, Long, Long) -> Long>
private typealias WideScalarRecipeThunk1 = CFunction<(Long, Long, Long) -> Vector128>
private typealias PackedHStringRecipeThunk =
    CFunction<(Long, Long, Long, Long, Long, Long, Long, Long) -> Long>
private typealias PackedEmptyHStringRecipeThunk = CFunction<(Long, Long, Long, Long) -> Long>
private typealias ScalarHStringInputRecipeThunk = CFunction<(Long, Long, Long, Long, Long) -> Long>
private typealias WideScalarHStringInputRecipeThunk = CFunction<(Long, Long, Long, Long) -> Vector128>

@ThreadLocal
private var reentrantThunk: CPointer<ScalarRecipeThunk1>? = null

@ThreadLocal
private var reentrantInstance: Long = 0L

@ThreadLocal
private var reentrantWideThunk: CPointer<WideScalarRecipeThunk1>? = null

@ThreadLocal
private var reentrantWideInstance: Long = 0L

class Win64ComRecipeThunkTest {
    @Test
    fun directWordsPreservePointerBitsShortWritesAndFailureStatus() {
        withFakeComObject(
            staticCFunction(::registerStructWordTarget).reinterpret<COpaque>(),
            staticCFunction(::narrowWordTarget).reinterpret<COpaque>(),
            staticCFunction(::pointerWordTarget).reinterpret<COpaque>(),
        ) { instance ->
            assertEquals((outerValue xor (outerValue ushr 32)).toInt(),
                winRTNativeHResultWord(instance, 0, outerValue))
            val narrow = winRTNativeWideResultWord(instance, 1, -1)
            assertEquals(255L, narrow.getLongAt(0))
            assertEquals(packedHResult, narrow.getIntAt(2))
            val pointer = winRTNativeWideResultWord(instance, 2, instance.value)
            assertEquals(instance.value, pointer.getLongAt(0))
            assertEquals(KnownHResults.E_FAIL.value, pointer.getIntAt(2))
        }
    }

    @Test
    fun scopedStringFramesReuseDistinctOverflowSlotsInStackOrder() {
        fun acquire(): List<RawAddress> {
            val frames = mutableListOf<RawAddress>()
            try {
                repeat(19) { frames += acquireScopedNativeHStringFrame() }
                assertEquals(frames.size, frames.toSet().size)
                return frames
            } finally {
                frames.asReversed().forEach { releaseScopedNativeHStringFrame(it) }
            }
        }
        assertEquals(acquire(), acquire())
    }

    @Test
    fun inspectableInt32CallKeepsReceiverLeasedDuringFailedCallback() {
        val iid = Guid("dc4e04f9-466c-45bb-abd2-43f92c29f776")
        lateinit var receiver: ComObjectReference
        val seen = mutableListOf<Int>()
        val method = WinRTInspectableMethodDefinition(
            ComMethodSignature.of(ComAbiValueKind.Pointer, ComAbiValueKind.Int32),
        ) { args ->
            val value = args[1] as Int
            seen += value
            assertEquals(value == 0, PlatformAbi.isNull(args[0] as RawAddress))
            if (value == 0) KnownHResults.S_OK.value else {
                val pointer = receiver.pointer.asRawAddress()
                val before = WinRTInspectableComObject.tryProbeReferenceCount(pointer)
                receiver.close()
                assertEquals(before, WinRTInspectableComObject.tryProbeReferenceCount(pointer))
                KnownHResults.E_FAIL.value
            }
        }
        WinRTInspectableComObject(listOf(WinRTInspectableInterfaceDefinition(iid, listOf(method))), defaultInterfaceId = iid).use { host ->
            val baseline = host.state.currentReferenceCount()
            receiver = host.createPrimaryReference()
            try {
                winRTNativeInvokeInspectableI32(receiver, 6, null, 0)
                val failure = assertFailsWith<WinRTRuntimeException> {
                    winRTNativeInvokeInspectableI32(receiver, 6, 42, Int.MIN_VALUE)
                }
                assertEquals(KnownHResults.E_FAIL, failure.hResult)
                assertEquals(listOf(0, Int.MIN_VALUE), seen)
                assertEquals(baseline, host.state.currentReferenceCount())
            } finally {
                receiver.close()
            }
        }
    }

    @Test
    fun genericRegisterStructMaterializationPreservesTheCallersReusableAddressWords() {
        // Win64 passes an eight-byte value struct in a register, even though
        // the dynamic caller supplies its address. Reuse that same array after changing the value.
        val storage = nativeHeap.allocArray<LongVar>(1)
        try {
            withFakeComObject(staticCFunction(::registerStructWordTarget).reinterpret<COpaque>()) { instance ->
                val signature = ComMethodSignature.of(ComAbiValueKind.Struct(NativeAbiLayout(8)))
                val address = storage.rawValue.toLong()
                val words = longArrayOf(address)
                for (value in listOf(0x1_0000_0031L, 0x2_0000_0052L)) {
                    storage[0] = value
                    assertEquals((value xor (value ushr 32)).toInt(), ComVtableInvoker.invokeGeneric(instance, 0, signature, words))
                    assertEquals(address, words[0])
                }
            }
        } finally {
            nativeHeap.free(storage.rawValue)
        }
    }

    @Test
    fun integerWordVtableCallsPreserveRegisterAndStackArgumentsAndReturnTheHResult() {
        // Like CsWinRT's unmanaged vtable function pointers, these calls use the
        // target's native ABI. Arguments beyond the fourth position are on the stack.
        withFakeComObject(staticCFunction(::checkedWordArguments).reinterpret<COpaque>()) { instance ->
            val receiver = instance.asRawAddress()
            val first = RawAddress(0x1_0000_0001L)
            val last = RawAddress(0x2_0000_0002L)
            val expected = KnownHResults.E_BOUNDS.value
            assertEquals(expected, ComVtableInvoker.invokeArgs(instance, 0, first, receiver, -17, last, -31, receiver))
            val pointer = ComAbiValueKind.Pointer
            val int = ComAbiValueKind.Int32
            val signature = ComMethodSignature.of(pointer, pointer, int, pointer, int, pointer)
            val words = longArrayOf(first.value, receiver.value, -17L, last.value, -31L, receiver.value)
            assertEquals(expected, ComVtableInvoker.invokeGeneric(instance, 0, signature, words))
        }
    }

    @Test
    @Suppress("INVISIBLE_REFERENCE", "INVISIBLE_MEMBER")
    @OptIn(kotlin.native.internal.InternalForKotlinNative::class)
    fun scalarResultRecordIsStableAndIsolatedAcrossWorkers() {
        val mainRecord = winRTScalarResultRecord()
        assertEquals(mainRecord, winRTScalarResultRecord())

        val worker = Worker.start()
        try {
            val workerRecord = worker.execute(TransferMode.SAFE, { Unit }) {
                val first = winRTScalarResultRecord()
                check(first == winRTScalarResultRecord())
                first.value
            }.result
            assertNotEquals(mainRecord.value, workerRecord)
        } finally {
            worker.requestTermination().result
            // Unlike the completed job, joining the native thread includes FLS
            // destruction after Kotlin runtime teardown. No Kotlin callback may run here.
            waitWorkerTermination(worker)
        }
    }

    @Test
    fun forwardsSevenMixedCarriersToGprXmmAndStackPositions() {
        withFakeComObject(staticCFunction(::mixedCarrierTarget).reinterpret<COpaque>()) { instance ->
            val encodedKinds = encodeFloatingPointKinds(1, 2, 0, 1, 2, 0, 0)
            val address = winRTCreateHResultRecipeThunk(7, encodedKinds)
            val cachedAddress = winRTCreateHResultRecipeThunk(7, encodedKinds)
            assertEquals(address, cachedAddress)
            val thunk = requireNotNull(address.value.toCPointer<HResultRecipeThunk7>())

            val result = thunk.invoke(
                instance.value,
                0L,
                1.25f.toBits().toLong(),
                (-9.5).toBits(),
                0x1020_3040_5060_7080L,
                (-3.75f).toBits().toLong(),
                17.125.toBits(),
                -0x1020_3040_5060_708L,
                0x55667788L,
            )

            assertEquals(mixedHResult, result)
        }
    }

    @Test
    fun forwardsTwelveCarriersAcrossMultipleStackPositions() {
        withFakeComObject(staticCFunction(::highArityTarget).reinterpret<COpaque>()) { instance ->
            val address = winRTCreateHResultRecipeThunk(12, 0L)
            val thunk = requireNotNull(address.value.toCPointer<HResultRecipeThunk12>())

            val result = thunk.invoke(
                instance.value,
                0L,
                0x101L,
                0x202L,
                0x303L,
                0x404L,
                0x505L,
                0x606L,
                0x707L,
                0x808L,
                0x909L,
                0xA0AL,
                0xB0BL,
                0xC0CL,
            )

            assertEquals(highArityHResult, result)
        }
    }

    @Test
    fun packsHResultAndFourByteOutputAfterFloatingPointInput() {
        withFakeComObject(staticCFunction(::packedFloatTarget).reinterpret<COpaque>()) { instance ->
            val address = winRTCreatePackedScalarResultRecipeThunk(1, encodeFloatingPointKinds(2))
            val thunk = requireNotNull(address.value.toCPointer<PackedRecipeThunk1>())

            val packed = thunk.invoke(instance.value, 0L, 6.625.toBits())

            assertEquals(packedHResult, winRTPackedScalarResultHResult(packed))
            assertEquals(13.25f, winRTPackedScalarResultFloat32(packed))
        }
    }

    @Test
    fun noInputPackedGetterPreservesShortWritesAndBothSignBits() {
        withFakeComObject(
            staticCFunction(::byteResultGetter).reinterpret<COpaque>(),
            staticCFunction(::intResultGetter).reinterpret<COpaque>(),
            staticCFunction(::reentrantShortResultGetter).reinterpret<COpaque>(),
        ) { instance ->
            val byteResult = winRTPackedResultNoArgs(instance, 0)
            assertEquals(0xfe, winRTPackedScalarResultInt32(byteResult))
            assertEquals(innerHResult, winRTPackedScalarResultHResult(byteResult))
            val intResult = winRTPackedResultNoArgs(instance, 1)
            assertEquals(Int.MIN_VALUE, winRTPackedScalarResultInt32(intResult))
            assertEquals(KnownHResults.E_FAIL.value, winRTPackedScalarResultHResult(intResult))
            val shortResult = winRTPackedResultNoArgs(instance, 2)
            assertEquals(0xfedc, winRTPackedScalarResultInt32(shortResult))
            assertEquals(innerHResult, winRTPackedScalarResultHResult(shortResult))
        }
    }

    @Test
    fun noInputGetterKeepsItsOwnOutputAcrossReentryAndFailure() {
        withFakeComObject(
            staticCFunction(::nestedNoInputGetter).reinterpret<COpaque>(),
            staticCFunction(::innerNoInputGetter).reinterpret<COpaque>(),
        ) { instance ->
            val result = winRTWideResultNoArgs(instance, 0)
            assertEquals(KnownHResults.E_FAIL.value, result.getIntAt(2))
            assertEquals(outerValue, result.getLongAt(0))
        }
    }

    @Test
    fun wideResultRecordSurvivesSynchronousSameThreadReentry() {
        withFakeComObject(staticCFunction(::reentrantScalarTarget).reinterpret<COpaque>()) { instance ->
            val address = winRTCreateScalarResultRecipeThunk(1, 0L)
            val thunk = requireNotNull(address.value.toCPointer<ScalarRecipeThunk1>())
            reentrantThunk = thunk
            reentrantInstance = instance.value
            try {
                val record = winRTScalarResultRecord()
                val returnedRecord = thunk.invoke(instance.value, 0L, 1L, record.value)

                assertEquals(record.value, returnedRecord)
                assertEquals(outerHResult, winRTScalarResultHResult(record))
                assertEquals(outerValue, PlatformAbi.readInt64(winRTScalarResultValue(record)))
            } finally {
                reentrantThunk = null
                reentrantInstance = 0L
            }
        }
    }

    @Test
    fun wideScalarResultSurvivesSynchronousSameThreadReentry() {
        withFakeComObject(staticCFunction(::reentrantWideScalarTarget).reinterpret<COpaque>()) { instance ->
            val address = winRTCreateWideScalarResultRecipeThunk(1, 0L)
            assertEquals(address, winRTCreateWideScalarResultRecipeThunk(1, 0L))
            val thunk = requireNotNull(address.value.toCPointer<WideScalarRecipeThunk1>())
            reentrantWideThunk = thunk
            reentrantWideInstance = instance.value
            try {
                val result = thunk.invoke(instance.value, 0L, 1L)

                assertEquals(outerValue, result.getLongAt(0))
                assertEquals(outerHResult, result.getIntAt(2))
            } finally {
                reentrantWideThunk = null
                reentrantWideInstance = 0L
            }
        }
    }

    @Test
    fun scalarResultRecordUsesExpandedWordPositionForHStringInput() {
        val input = nativeHeap.allocArray<UShortVar>(4)
        input[0] = 0x0041u
        input[1] = 0u
        input[2] = 0x4E2Du
        input[3] = 0u
        try {
            withFakeComObject(staticCFunction(::scalarHStringInputTarget).reinterpret<COpaque>()) { instance ->
                val address = winRTCreateScalarResultRecipeThunk(1, encodeFloatingPointKinds(3))
                val thunk = requireNotNull(address.value.toCPointer<ScalarHStringInputRecipeThunk>())
                val record = winRTScalarResultRecord()

                val returnedRecord = thunk.invoke(
                    instance.value,
                    0L,
                    input.rawValue.toLong(),
                    3L,
                    record.value,
                )

                assertEquals(record.value, returnedRecord)
                assertEquals(scalarHStringInputHResult, winRTScalarResultHResult(record))
                assertEquals(
                    scalarHStringInputValue,
                    PlatformAbi.readInt64(winRTScalarResultValue(record)),
                )
            }
        } finally {
            nativeHeap.free(input.rawValue)
        }
    }

    @Test
    fun wideScalarResultUsesExpandedWordPositionForHStringInput() {
        val input = nativeHeap.allocArray<UShortVar>(4)
        input[0] = 0x0041u
        input[1] = 0u
        input[2] = 0x4E2Du
        input[3] = 0u
        try {
            withFakeComObject(staticCFunction(::scalarHStringInputTarget).reinterpret<COpaque>()) { instance ->
                val address = winRTCreateWideScalarResultRecipeThunk(1, encodeFloatingPointKinds(3))
                val thunk = requireNotNull(address.value.toCPointer<WideScalarHStringInputRecipeThunk>())

                val result = thunk.invoke(
                    instance.value,
                    0L,
                    input.rawValue.toLong(),
                    3L,
                )

                assertEquals(scalarHStringInputValue, result.getLongAt(0))
                assertEquals(scalarHStringInputHResult, result.getIntAt(2))
            }
        } finally {
            nativeHeap.free(input.rawValue)
        }
    }

    @Test
    fun wideScalarResultConsumesOwnedHStringAndChecksOriginalHResult() {
        val successful = HString.create("scalar-result")
        var successfulTransferred = false
        try {
            successfulTransferred = true
            assertEquals(
                "scalar-result",
                winRTConsumeOwnedHStringScalarResult(
                    successful.handle.value,
                    KnownHResults.S_OK.value,
                    checkHResult = true,
                ),
            )
        } finally {
            if (!successfulTransferred) successful.close()
        }

        val failed = HString.create("discarded")
        var failedTransferred = false
        try {
            failedTransferred = true
            val error = assertFailsWith<WinRTRuntimeException> {
                winRTConsumeOwnedHStringScalarResult(
                    failed.handle.value,
                    KnownHResults.E_FAIL.value,
                    checkHResult = true,
                )
            }
            assertEquals(KnownHResults.E_FAIL, error.hResult)
        } finally {
            if (!failedTransferred) failed.close()
        }
    }

    @Test
    fun buildsStackHStringHeadersFromComposedEntryWords() {
        val first = nativeHeap.allocArray<UShortVar>(4)
        val second = nativeHeap.allocArray<UShortVar>(3)
        first[0] = 0x0041u
        first[1] = 0u
        first[2] = 0x4E2Du
        // Supply unterminated slices. Both HSTRINGs must have independent trailing NULs.
        first[3] = 0xFFFFu
        second[0] = 0x03A9u
        second[1] = 0xD83Du
        second[2] = 0xFFFFu
        try {
            withFakeComObject(staticCFunction(::mixedHStringTarget).reinterpret<COpaque>()) { instance ->
                val kinds = encodeFloatingPointKinds(0, 3, 1, 3)
                val address = winRTCreatePackedScalarResultRecipeThunk(4, kinds)
                val thunk = requireNotNull(address.value.toCPointer<PackedHStringRecipeThunk>())

                val packed = thunk.invoke(
                    instance.value,
                    0L,
                    0x1020_3040_5060_7080L,
                    first.rawValue.toLong(),
                    3L,
                    6.625f.toBits().toLong(),
                    second.rawValue.toLong(),
                    2L,
                )

                assertEquals(hStringHResult, winRTPackedScalarResultHResult(packed))
                assertEquals(1, winRTPackedScalarResultInt8(packed).toInt())
            }
        } finally {
            nativeHeap.free(second.rawValue)
            nativeHeap.free(first.rawValue)
        }
    }

    @Test
    fun singleStringHResultAcceptsUnterminatedSpansAndPropagatesFailure() {
        // C++/WinRT consume passes the HSTRING to the setter and preserves its HRESULT.
        withFakeComObject(staticCFunction(::readSingleStringSpan).reinterpret<COpaque>()) { instance ->
            val address = winRTCreateHResultRecipeThunk(1, encodeFloatingPointKinds(3))
            val thunk = requireNotNull(address.value.toCPointer<CFunction<(Long, Long, Long, Long) -> Int>>())
            for (length in intArrayOf(0, 1, 63, 64, 65, 255, 256, 257, 4096)) {
                val units = CharArray(length) { "A\u0000中\uD83D\uDE42"[it % 5] }
                val buffer = nativeHeap.allocArray<UShortVar>(length + 1)
                try {
                    for (i in units.indices) buffer[i] = units[i].code.toUShort()
                    buffer[length] = 0xFFFFu
                    expectedSingleStringSpan = units.concatToString()
                    assertEquals(KnownHResults.E_FAIL.value, thunk.invoke(instance.value, 0L, buffer.rawValue.toLong(), length.toLong()))
                } finally {
                    expectedSingleStringSpan = null
                    nativeHeap.free(buffer.rawValue)
                }
            }
        }
    }

    @Test
    fun directStringInputsPreserveCodeUnitsAtCopyBoundaries() {
        // C++/WinRT param::hstring supplies a trailing NUL outside the logical length.
        withFakeComObject(staticCFunction(::checkRecipeStringTarget).reinterpret<COpaque>()) { instance ->
            try {
                for (length in listOf(0, 1, 7, 8, 9, 15, 16, 17, 62, 63, 64, 65)) {
                    val chars = CharArray(length) { index -> "A\u0000中\uD83D\uDE42"[index % 5] }
                    expectedRecipeUnits = UShortArray(length) { chars[it].code.toUShort() }
                    winRTDirectInvokeHStringPointerResult(instance, 0, chars.concatToString()) { hr, _ ->
                        assertEquals(KnownHResults.S_OK.value, hr, "UTF-16 length $length")
                    }
                }
            } finally {
                expectedRecipeUnits = null
            }
        }
    }

    @Test
    fun mapsEmptyHStringEntryToNullAbiHandle() {
        withFakeComObject(staticCFunction(::emptyHStringTarget).reinterpret<COpaque>()) { instance ->
            val address = winRTCreatePackedScalarResultRecipeThunk(1, encodeFloatingPointKinds(3))
            val thunk = requireNotNull(address.value.toCPointer<PackedEmptyHStringRecipeThunk>())

            val packed = thunk.invoke(instance.value, 0L, 0L, 0L)

            assertEquals(hStringHResult, winRTPackedScalarResultHResult(packed))
            assertEquals(1, winRTPackedScalarResultInt8(packed).toInt())
        }
    }
}

private fun narrowWordTarget(instance: COpaquePointer?, word: Byte, out: CPointer<ByteVar>?): Int {
    if (instance == null || out == null) return -1
    out.pointed.value = word
    return packedHResult
}

private fun pointerWordTarget(instance: COpaquePointer?, word: COpaquePointer?, out: CPointer<COpaquePointerVar>?): Int {
    if (instance == null || out == null) return -1
    out.pointed.value = word
    return KnownHResults.E_FAIL.value
}

private fun registerStructWordTarget(instance: COpaquePointer?, word: Long): Int =
    if (instance == null) KnownHResults.E_POINTER.value else (word xor (word ushr 32)).toInt()

private fun checkedWordArguments(
    instance: COpaquePointer?, first: COpaquePointer?, second: COpaquePointer?, third: Int,
    fourth: COpaquePointer?, fifth: Int, sixth: COpaquePointer?,
): Int = if (
    instance != null && first.rawValue.toLong() == 0x1_0000_0001L && second == instance && third == -17 &&
    fourth.rawValue.toLong() == 0x2_0000_0002L && fifth == -31 && sixth == instance
) KnownHResults.E_BOUNDS.value else KnownHResults.E_INVALIDARG.value

private fun mixedCarrierTarget(
    instance: COpaquePointer?,
    floatRegister: Float,
    doubleRegister: Double,
    integerRegister: Long,
    floatStack: Float,
    doubleStack: Double,
    longStack: Long,
    intStack: Int,
): Int = when {
    instance == null -> -1
    floatRegister.toBits() != 1.25f.toBits() -> -2
    doubleRegister.toBits() != (-9.5).toBits() -> -3
    integerRegister != 0x1020_3040_5060_7080L -> -4
    floatStack.toBits() != (-3.75f).toBits() -> -5
    doubleStack.toBits() != 17.125.toBits() -> -6
    longStack != -0x1020_3040_5060_708L -> -7
    intStack != 0x55667788 -> -8
    else -> mixedHResult
}

private fun highArityTarget(
    instance: COpaquePointer?,
    first: Long,
    second: Long,
    third: Long,
    fourth: Long,
    fifth: Long,
    sixth: Long,
    seventh: Long,
    eighth: Long,
    ninth: Long,
    tenth: Long,
    eleventh: Long,
    twelfth: Long,
): Int = when {
    instance == null -> -1
    first != 0x101L -> -2
    second != 0x202L -> -3
    third != 0x303L -> -4
    fourth != 0x404L -> -5
    fifth != 0x505L -> -6
    sixth != 0x606L -> -7
    seventh != 0x707L -> -8
    eighth != 0x808L -> -9
    ninth != 0x909L -> -10
    tenth != 0xA0AL -> -11
    eleventh != 0xB0BL -> -12
    twelfth != 0xC0CL -> -13
    else -> highArityHResult
}

private fun packedFloatTarget(
    instance: COpaquePointer?,
    value: Double,
    output: CPointer<FloatVar>?,
): Int {
    if (instance == null || value.toBits() != 6.625.toBits() || output == null) return -1
    output.pointed.value = 13.25f
    return packedHResult
}

private fun reentrantScalarTarget(
    instance: COpaquePointer?,
    depth: Long,
    output: CPointer<LongVar>?,
): Int {
    if (instance == null || output == null) return -1
    if (depth == 1L) {
        val thunk = reentrantThunk ?: return -2
        val innerRecord = winRTScalarResultRecord()
        val returnedRecord = thunk.invoke(reentrantInstance, 0L, 0L, innerRecord.value)
        if (returnedRecord != innerRecord.value) return -3
        if (winRTScalarResultHResult(innerRecord) != innerHResult) return -4
        if (PlatformAbi.readInt64(winRTScalarResultValue(innerRecord)) != innerValue) return -5
    }
    output.pointed.value = if (depth == 0L) innerValue else outerValue
    return if (depth == 0L) innerHResult else outerHResult
}

private fun byteResultGetter(instance: COpaquePointer?, out: CPointer<ByteVar>?): Int {
    if (instance == null || out == null) return -1
    out.pointed.value = 0xfe.toByte()
    return innerHResult
}

private fun intResultGetter(instance: COpaquePointer?, out: CPointer<IntVar>?): Int {
    if (instance == null || out == null) return -1
    out.pointed.value = Int.MIN_VALUE
    return KnownHResults.E_FAIL.value
}

private fun reentrantShortResultGetter(instance: COpaquePointer?, out: CPointer<UShortVar>?): Int {
    if (instance == null || out == null) return -1
    out.pointed.value = 0xfedcu
    val nested = winRTPackedResultNoArgs(RawComPtr(instance.rawValue.toLong()), 1)
    if (winRTPackedScalarResultHResult(nested) != KnownHResults.E_FAIL.value) return -2
    return innerHResult
}

private fun nestedNoInputGetter(instance: COpaquePointer?, out: CPointer<LongVar>?): Int {
    if (instance == null || out == null || out.pointed.value != 0L) return -1
    out.pointed.value = outerValue
    val inner = winRTWideResultNoArgs(RawComPtr(instance.rawValue.toLong()), 1)
    if (inner.getIntAt(2) != innerHResult || inner.getLongAt(0) != innerValue) return -2
    return KnownHResults.E_FAIL.value
}

private fun innerNoInputGetter(instance: COpaquePointer?, out: CPointer<LongVar>?): Int {
    if (instance == null || out == null || out.pointed.value != 0L) return -3
    out.pointed.value = innerValue
    return innerHResult
}

private fun reentrantWideScalarTarget(
    instance: COpaquePointer?,
    depth: Long,
    output: CPointer<LongVar>?,
): Int {
    if (instance == null || output == null) return -1
    if (depth == 1L) {
        val thunk = reentrantWideThunk ?: return -2
        val innerResult = thunk.invoke(reentrantWideInstance, 0L, 0L)
        if (innerResult.getIntAt(2) != innerHResult) return -3
        if (innerResult.getLongAt(0) != innerValue) return -4
    }
    output.pointed.value = if (depth == 0L) innerValue else outerValue
    return if (depth == 0L) innerHResult else outerHResult
}

private fun mixedHStringTarget(
    instance: COpaquePointer?,
    integer: Long,
    first: COpaquePointer?,
    floatValue: Float,
    second: COpaquePointer?,
    output: CPointer<ByteVar>?,
): Int {
    if (instance == null || integer != 0x1020_3040_5060_7080L || floatValue.toBits() != 6.625f.toBits()) {
        return -1
    }
    if (!matchesHString(first, ushortArrayOf(0x0041u, 0u, 0x4E2Du))) return -2
    if (!matchesHString(second, ushortArrayOf(0x03A9u, 0xD83Du))) return -3
    output?.pointed?.value = 1
    return if (output == null) -4 else hStringHResult
}

private fun emptyHStringTarget(
    instance: COpaquePointer?,
    value: COpaquePointer?,
    output: CPointer<ByteVar>?,
): Int {
    if (instance == null || value != null || output == null) return -1
    output.pointed.value = 1
    return hStringHResult
}

private fun scalarHStringInputTarget(
    instance: COpaquePointer?,
    value: COpaquePointer?,
    output: CPointer<LongVar>?,
): Int {
    if (instance == null || !matchesHString(value, ushortArrayOf(0x0041u, 0u, 0x4E2Du)) || output == null) {
        return -1
    }
    output.pointed.value = scalarHStringInputValue
    return scalarHStringInputHResult
}

@ThreadLocal
private var expectedSingleStringSpan: String? = null

private fun readSingleStringSpan(instance: COpaquePointer?, value: COpaquePointer?): Int {
    if (instance == null) return KnownHResults.E_POINTER.value
    val actual = nativeReadHString(RawAddress(value?.rawValue?.toLong() ?: 0L))
    return if (actual == expectedSingleStringSpan) KnownHResults.E_FAIL.value else KnownHResults.E_INVALIDARG.value
}

@ThreadLocal
private var expectedRecipeUnits: UShortArray? = null

private fun checkRecipeStringTarget(instance: COpaquePointer?, value: COpaquePointer?, output: CPointer<COpaquePointerVar>?): Int {
    val expected = expectedRecipeUnits ?: return KnownHResults.E_FAIL.value
    if (instance == null || output == null) return KnownHResults.E_POINTER.value
    output.pointed.value = null
    val matches = if (expected.isEmpty()) value == null else matchesHString(value, expected)
    return if (matches) KnownHResults.S_OK.value else KnownHResults.E_FAIL.value
}

private fun matchesHString(handle: COpaquePointer?, expected: UShortArray): Boolean {
    if (handle == null) return false
    val fields = handle.reinterpret<IntVar>()
    if (fields[0] != 1 || fields[1] != expected.size) return false
    val buffer = (handle.rawValue.toLong() + 16L)
        .toCPointer<COpaquePointerVar>()
        ?.pointed?.value
        ?.reinterpret<UShortVar>() ?: return false
    return expected.indices.all { index -> buffer[index] == expected[index] } && buffer[expected.size] == 0.toUShort()
}

private inline fun <T> withFakeComObject(
    vararg methods: COpaquePointer?,
    block: (RawComPtr) -> T,
): T {
    val vtable = nativeHeap.allocArray<COpaquePointerVar>(methods.size)
    val instance = nativeHeap.allocArray<COpaquePointerVar>(1)
    methods.forEachIndexed { index, method -> vtable[index] = method }
    instance[0] = vtable.reinterpret<COpaque>()
    return try {
        block(RawComPtr(instance.rawValue.toLong()))
    } finally {
        nativeHeap.free(instance.rawValue)
        nativeHeap.free(vtable.rawValue)
    }
}

private fun encodeFloatingPointKinds(vararg kinds: Int): Long =
    kinds.foldIndexed(0L) { index, encoded, kind -> encoded or (kind.toLong() shl (index * 2)) }
