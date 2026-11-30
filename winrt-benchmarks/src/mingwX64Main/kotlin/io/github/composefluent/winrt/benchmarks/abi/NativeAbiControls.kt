@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package io.github.composefluent.winrt.benchmarks.abi

import benchmarkcomponent.ClassWithMarshalingRoutines
import io.github.composefluent.winrt.benchmarks.main as projectedMain
import io.github.composefluent.winrt.benchmarks.NativeNonAgileObjectPerf
import io.github.composefluent.winrt.benchmarks.createPreparedNonAgileObjectPerf
import io.github.composefluent.winrt.benchmarks.nonAgileObjectScenarios
import io.github.composefluent.winrt.benchmarks.referenceValueScenario
import io.github.composefluent.winrt.benchmarks.runBenchmarkSuite
import io.github.composefluent.winrt.runtime.IID
import io.github.composefluent.winrt.runtime.KnownHResults
import io.github.composefluent.winrt.runtime.RuntimeScope
import io.github.composefluent.winrt.runtime.WinRTProjectionSupportIntrinsic
import io.github.composefluent.winrt.runtime.RawAddress
import io.github.composefluent.winrt.runtime.WinRTPlatformApi
import io.github.composefluent.winrt.runtime.nativeapi.kotlin_winrt_consume_pointer_result
import io.github.composefluent.winrt.runtime.nativeapi.kotlin_winrt_consume_queried_reference_scalar
import io.github.composefluent.winrt.runtime.nativeapi.kotlin_winrt_hstring_map_try_lookup
import io.github.composefluent.winrt.runtime.nativeapi.kotlin_winrt_owned_int32_at_slot
import io.github.composefluent.winrt.runtime.nativeapi.kotlin_winrt_packed_result_no_args
import io.github.composefluent.winrt.runtime.nativeapi.kotlin_winrt_pointer_result
import io.github.composefluent.winrt.runtime.nativeapi.kotlin_winrt_queried_scalar_array
import io.github.composefluent.winrt.runtime.nativeapi.kotlin_winrt_release_scalar_array_result
import kotlinx.cinterop.IntVar
import kotlinx.cinterop.Pinned
import kotlinx.cinterop.Vector128
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.get
import kotlinx.cinterop.pin
import kotlinx.cinterop.rawValue
import kotlinx.cinterop.toCPointer

fun main(args: Array<String>) {
    if ("--prepared-transfer-control" in args) {
        RuntimeScope.initializeMultithreaded().use {
            WinRTProjectionSupportIntrinsic.ensureInitialized()
            runBenchmarkSuite(args.filterNot { it == "--prepared-transfer-control" }.toTypedArray(),
                nonAgileObjectScenarios(::createPreparedNonAgileObjectPerf), runner = "kotlin-native-prepared")
        }
        return
    }
    if ("--native-abi-control" !in args) return projectedMain(args)
    RuntimeScope.initializeMultithreaded().use {
        WinRTProjectionSupportIntrinsic.ensureInitialized()
        runBenchmarkSuite(args.filterNot { it == "--native-abi-control" }.toTypedArray(), listOf(
            control("ReflectionPerf.GetNewIntDelegate", 1) { observe(NEW_DELEGATE) },
            control("ReflectionPerf.GetExistingIntDelegate", 1) { observe(EXISTING_DELEGATE) },
            control("ProjectionDelegatePerf.ObserveFreshResult", 1) { observe(NEW_DELEGATE) },
            control("ProjectionDelegatePerf.InvokeFreshResult", 4) { invokeFresh() },
            control("ProjectionDelegatePerf.RetainFreshResult", 1, retained = true) { retainFresh() },
            control("ProjectionValuePerf.ReadExistingNullable", 123) { readNullable() },
            control("ProjectionValuePerf.SumExistingArray", 1770) { sumArray() },
            referenceValueScenario(
                "ProjectionValuePerf.TryGetExistingDictionaryValue", ::AbiDictionary,
                setup = AbiDictionary::prepare, invoke = AbiDictionary::lookup, checksum = Int::toLong,
                cleanup = AbiDictionary::close, expectedSingleChecksum = 1L,
            ),
        ) + nonAgileObjectScenarios { NativeNonAgileObjectPerf(AbiPopupMenu()) }, runner = "kotlin-native-abi")
    }
}

private inline fun control(name: String, expected: Long, retained: Boolean = false, crossinline op: AbiCalls.() -> Int) =
    referenceValueScenario(name, ::AbiCalls, invoke = { it.op() }, checksum = Int::toLong,
        cleanup = { it.close(retained) }, expectedSingleChecksum = expected)

// IClassWithMarshalingRoutines, pinned BenchmarkComponent.0.h, following IInspectable's six slots.
private const val EXISTING_NULLABLE = 16
private const val EXISTING_ARRAY = 18

// The C++ consumer holds the map across iterations. Only the literal's UTF-16
// storage is prepared here. Each operation still constructs its input HSTRING.
private class AbiDictionary {
    private val owner = ClassWithMarshalingRoutines().nativeObject
    private var map = 0L
    private var key: Pinned<CharArray>? = null
    private var characters = 0uL

    fun prepare() {
        try {
            // IClassWithMarshalingRoutines::get_ExistingDictionary in the pinned component.
            map = kotlin_winrt_pointer_result(owner.pointer.value.toULong(), 39).checkedOwnedPointer()
            check(map != 0L)
            val pinned = charArrayOf('a').pin()
            key = pinned
            characters = pinned.addressOf(0).rawValue.toLong().toULong()
        } catch (failure: Throwable) {
            close()
            throw failure
        }
    }

    fun lookup(): Int {
        // IMap::HasKey (8) precedes IMap::Lookup (6). Only E_BOUNDS from Lookup
        // means the key disappeared between these calls.
        val result = kotlin_winrt_hstring_map_try_lookup(map.toULong(), 8, 6, characters, 1u)
        val value = result.getLongAt(0)
        val hr = result.getIntAt(2)
        if (hr < 0) {
            if (value != 0L) WinRTPlatformApi.releaseRaw(RawAddress(value))
            if (result.getIntAt(3) != 0 && hr == KnownHResults.E_BOUNDS.value) return 0
            checkHr(hr)
        }
        if (value == 0L) return 0
        WinRTPlatformApi.releaseRaw(RawAddress(value))
        return 1
    }

    fun close() {
        try {
            if (map != 0L) WinRTPlatformApi.releaseRaw(RawAddress(map))
        } finally {
            key?.unpin()
            owner.close()
        }
    }
}
private const val NEW_DELEGATE = 51
private const val EXISTING_DELEGATE = 52

private fun checkHr(hr: Int) {
    check(hr >= 0) { "Control ABI call failed with HRESULT ${hr.toUInt().toString(16)}" }
}

internal fun Vector128.checkedOwnedPointer(): Long {
    val value = getLongAt(0)
    val hr = getIntAt(2)
    if (hr < 0) {
        if (value != 0L) WinRTPlatformApi.releaseRaw(RawAddress(value))
        checkHr(hr)
    }
    return value
}

private class AbiCalls {
    // Only setup uses the generated receiver. Keep its default interface open through cleanup.
    private val owner = ClassWithMarshalingRoutines().nativeObject
    private val receiver = owner.pointer.value.toULong()
    private var previous = 0L

    private fun get(slot: Int): Long = kotlin_winrt_pointer_result(receiver, slot).checkedOwnedPointer()

    fun observe(slot: Int): Int {
        val pointer = kotlin_winrt_consume_pointer_result(receiver, slot).checkedOwnedPointer()
        return if (pointer == 0L) 0 else 1
    }

    fun invokeFresh(): Int {
        val pointer = get(NEW_DELEGATE)
        check(pointer != 0L)
        val result = kotlin_winrt_owned_int32_at_slot(pointer.toULong(), 3)
        if (result.getIntAt(2) < 0) result.checkedOwnedPointer()
        return result.getIntAt(0)
    }

    fun retainFresh(): Int {
        val fresh = get(NEW_DELEGATE)
        val distinct = fresh != 0L && fresh != previous
        if (previous != 0L) WinRTPlatformApi.releaseRaw(RawAddress(previous))
        previous = fresh
        return if (distinct) 1 else 0
    }

    fun readNullable(): Int {
        val box = get(EXISTING_NULLABLE)
        check(box != 0L)
        val iid = IID.NullableInt
        val result = kotlin_winrt_consume_queried_reference_scalar(box.toULong(), iid.abiLowBits.toULong(), iid.abiHighBits.toULong())
        if (result.getIntAt(2) < 0 || result.getIntAt(3) == 0) {
            WinRTPlatformApi.releaseRaw(RawAddress(box))
            checkHr(result.getIntAt(2))
            error("Expected IReference<Int32>")
        }
        return result.getIntAt(0)
    }

    fun sumArray(): Int {
        val box = get(EXISTING_ARRAY)
        check(box != 0L)
        val iid = IID.IReferenceArrayOfInt32
        val result = kotlin_winrt_queried_scalar_array(box.toULong(), iid.abiLowBits.toULong(), iid.abiHighBits.toULong())
        var data = 0L
        try {
            data = result.checkedOwnedPointer()
            val values = data.toCPointer<IntVar>()
            var sum = 0
            for (i in 0 until result.getIntAt(3)) sum += values!![i]
            return sum
        } finally {
            kotlin_winrt_release_scalar_array_result(data.toULong(), box.toULong())
        }
    }

    fun close(retained: Boolean) {
        try {
            if (retained) {
                check(previous != 0L)
                val value = kotlin_winrt_packed_result_no_args(previous.toULong(), 3)
                checkHr((value shr 32).toInt())
                check(value.toInt() == 4)
            }
        } finally {
            if (previous != 0L) WinRTPlatformApi.releaseRaw(RawAddress(previous))
            owner.close()
        }
    }
}
