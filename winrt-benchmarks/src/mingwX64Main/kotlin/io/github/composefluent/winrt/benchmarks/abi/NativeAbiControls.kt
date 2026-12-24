@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package io.github.composefluent.winrt.benchmarks.abi

import benchmarkcomponent.ClassWithMarshalingRoutines
import benchmarkcomponent.ProvideInt
import io.github.composefluent.winrt.benchmarks.main as projectedMain
import io.github.composefluent.winrt.benchmarks.NativeNonAgileObjectPerf
import io.github.composefluent.winrt.benchmarks.closedPublisherEventScenarios
import io.github.composefluent.winrt.benchmarks.createPreparedNonAgileObjectPerf
import io.github.composefluent.winrt.benchmarks.newIntEventScenario
import io.github.composefluent.winrt.benchmarks.nonAgileObjectScenarios
import io.github.composefluent.winrt.benchmarks.referenceValueScenario
import io.github.composefluent.winrt.benchmarks.runBenchmarkSuite
import io.github.composefluent.winrt.runtime.ActivationFactory
import io.github.composefluent.winrt.runtime.IID
import io.github.composefluent.winrt.runtime.KnownHResults
import io.github.composefluent.winrt.runtime.NativeStringMarshaller
import io.github.composefluent.winrt.runtime.RuntimeScope
import io.github.composefluent.winrt.runtime.WinRTProjectionSupportIntrinsic
import io.github.composefluent.winrt.runtime.RawAddress
import io.github.composefluent.winrt.runtime.WinRTPlatformApi
import io.github.composefluent.winrt.runtime.guidOf
import io.github.composefluent.winrt.runtime.nativeapi.kotlin_winrt_interface_result_at_slot
import io.github.composefluent.winrt.runtime.nativeapi.kotlin_winrt_consume_pointer_result
import io.github.composefluent.winrt.runtime.nativeapi.kotlin_winrt_consume_queried_reference_scalar
import io.github.composefluent.winrt.runtime.nativeapi.kotlin_winrt_hstring_map_try_lookup
import io.github.composefluent.winrt.runtime.nativeapi.kotlin_winrt_owned_int32_at_slot
import io.github.composefluent.winrt.runtime.nativeapi.kotlin_winrt_packed_result_no_args
import io.github.composefluent.winrt.runtime.nativeapi.kotlin_winrt_pointer_result
import io.github.composefluent.winrt.runtime.nativeapi.kotlin_winrt_queried_int32_getter
import io.github.composefluent.winrt.runtime.nativeapi.kotlin_winrt_queried_scalar_array
import io.github.composefluent.winrt.runtime.nativeapi.kotlin_winrt_release_scalar_array_result
import kotlinx.cinterop.CFunction
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.IntVar
import kotlinx.cinterop.LongVar
import kotlinx.cinterop.Pinned
import kotlinx.cinterop.Vector128
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.get
import kotlinx.cinterop.invoke
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.pin
import kotlinx.cinterop.ptr
import kotlinx.cinterop.rawValue
import kotlinx.cinterop.set
import kotlinx.cinterop.toCPointer
import kotlinx.cinterop.value
import windows.foundation.EventHandler

fun main(args: Array<String>) {
    val control = args.firstOrNull { it == "--prepared-transfer-control" || it == "--closed-publisher-control" }
    if (control != null) {
        RuntimeScope.initializeMultithreaded().use {
            WinRTProjectionSupportIntrinsic.ensureInitialized()
            val options = args.filterNot { it == control }.toTypedArray()
            if (control == "--closed-publisher-control") {
                runBenchmarkSuite(options, closedPublisherEventScenarios(), runner = "kotlin-native-closed")
            } else {
                runBenchmarkSuite(options, nonAgileObjectScenarios(::createPreparedNonAgileObjectPerf), runner = "kotlin-native-prepared")
            }
        }
        return
    }
    if ("--native-abi-control" !in args) return projectedMain(args)
    RuntimeScope.initializeMultithreaded().use {
        WinRTProjectionSupportIntrinsic.ensureInitialized()
        runBenchmarkSuite(args.filterNot { it == "--native-abi-control" }.toTypedArray(), listOf(
            terminalAsyncControl(returnsValue = false),
            terminalAsyncControl(returnsValue = true),
            referenceValueScenario(
                "QueryInterfacePerf.ConstructAndQueryDefaultInterfaceFirstCall", { AbiFirstCall(false) },
                invoke = AbiFirstCall::read, checksum = Int::toLong, cleanup = AbiFirstCall::close, expectedSingleChecksum = 1L,
            ),
            referenceValueScenario(
                "QueryInterfacePerf.ConstructAndQueryNonDefaultInterfaceFirstCall", { AbiFirstCall(false) },
                invoke = AbiFirstCall::readSecondary, checksum = Int::toLong, cleanup = AbiFirstCall::close, expectedSingleChecksum = 1L,
            ),
            referenceValueScenario(
                "QueryInterfacePerf.ConstructAndQueryFastAbiDerivedBaseDefaultInterfaceFirstCall", { AbiFirstCall(true) },
                invoke = AbiFirstCall::read, checksum = Int::toLong, cleanup = AbiFirstCall::close, expectedSingleChecksum = 1L,
            ),
            referenceValueScenario(
                "ProjectionEventPerf.RegisterAndRaiseIntAndDouble", { Unit },
                invoke = { registerAndRaise(false) }, checksum = Int::toLong, expectedSingleChecksum = 17L,
            ),
            referenceValueScenario(
                "ProjectionEventPerf.RaiseThreeIntHandlers", { Unit },
                invoke = { registerAndRaise(true) }, checksum = Int::toLong, expectedSingleChecksum = 273L,
            ),
            newIntEventScenario("AddIntEventToNewEventSource") { instance, handler ->
                withRegistration(instance.nativeObject.pointer.value, 32, handler) {}
            },
            newIntEventScenario("AddAndRemoveIntEventOnNewEventSource") { instance, handler ->
                val receiver = instance.nativeObject.pointer.value
                withRegistration(receiver, 32, handler) { token ->
                    val table = receiver.toCPointer<LongVar>()!![0].toCPointer<LongVar>()!!
                    checkHr(table[33].toCPointer<CFunction<(Long, Long) -> Int>>()!!(receiver, token))
                }
            },
            control("ReflectionPerf.GetNewIntDelegate", 1) { observe(NEW_DELEGATE) },
            control("ReflectionPerf.GetExistingIntDelegate", 1) { observe(EXISTING_DELEGATE) },
            delegateInput("PassFreshCapture", 1) { passFreshCapture() },
            delegateInput("PassHeldNative", 4) { passHeldNative() },
            control("ProjectionDelegatePerf.ObserveFreshResult", 1) { observe(NEW_DELEGATE) },
            control("ProjectionDelegatePerf.InvokeFreshResult", 4) { invokeFresh() },
            control("ProjectionDelegatePerf.RetainFreshResult", 1, retained = true) { retainFresh() },
            control("ProjectionValuePerf.ReadExistingNullable", 123) { readNullable() },
            control("ProjectionValuePerf.SumExistingArray", 1770) { sumArray() },
            referenceValueScenario(
                "ReflectionPerf.CreateAndIterateList", ::AbiCalls,
                invoke = { it.createAndIterateList() }, checksum = { it.length.toLong() },
                cleanup = { it.close(false) }, expectedSingleChecksum = 9,
            ),
            referenceValueScenario(
                "ProjectionValuePerf.TryGetExistingDictionaryValue", ::AbiDictionary,
                setup = { it.prepare(cacheMap = true) }, invoke = AbiDictionary::lookup, checksum = Int::toLong,
                cleanup = AbiDictionary::close, expectedSingleChecksum = 1L,
            ),
            referenceValueScenario(
                "ProjectionValuePerf.CountExistingDictionaryHits100", ::AbiDictionary,
                setup = { it.prepare(cacheMap = false) }, invoke = AbiDictionary::countHits100, checksum = Int::toLong,
                cleanup = AbiDictionary::close, expectedSingleChecksum = 100L,
            ),
            referenceValueScenario(
                "ProjectionValuePerf.RetainExistingDictionaryValues1000", ::AbiDictionary,
                setup = { it.prepare(cacheMap = false) }, invoke = AbiDictionary::retainValues1000, checksum = Int::toLong,
                cleanup = AbiDictionary::close, expectedSingleChecksum = 1000L,
            ),
        ) + nonAgileObjectScenarios { NativeNonAgileObjectPerf(AbiPopupMenu()) }, runner = "kotlin-native-abi")
    }
}

private inline fun control(name: String, expected: Long, retained: Boolean = false, crossinline op: AbiCalls.() -> Int) =
    referenceValueScenario(name, ::AbiCalls, invoke = { it.op() }, checksum = Int::toLong,
        cleanup = { it.close(retained) }, expectedSingleChecksum = expected)

private inline fun delegateInput(name: String, expected: Long, crossinline op: AbiCalls.() -> Int) =
    referenceValueScenario("ProjectionDelegatePerf.$name", ::AbiCalls, setup = { it.prepareDelegateInput() },
        invoke = { it.op() }, checksum = Int::toLong, cleanup = { it.close(retained = false) },
        expectedSingleChecksum = expected)

// IClassWithMarshalingRoutines, pinned BenchmarkComponent.0.h, following IInspectable's six slots.
private const val EXISTING_NULLABLE = 16
private const val EXISTING_ARRAY = 18

// The single-lookup scenario holds its map across operations. Each bulk scenario
// obtains the map once per operation. All prepare only the key's UTF-16 storage.
private class AbiDictionary {
    private val owner = ClassWithMarshalingRoutines().nativeObject
    private var map = 0L
    private var key: Pinned<CharArray>? = null
    private var characters = 0uL

    fun prepare(cacheMap: Boolean) {
        try {
            if (cacheMap) map = acquireMap()
            val pinned = charArrayOf('a').pin()
            key = pinned
            characters = pinned.addressOf(0).rawValue.toLong().toULong()
        } catch (failure: Throwable) {
            close()
            throw failure
        }
    }

    private fun acquireMap(): Long {
        // IClassWithMarshalingRoutines::get_ExistingDictionary in the pinned component.
        val result = kotlin_winrt_pointer_result(owner.pointer.value.toULong(), 39).checkedOwnedPointer()
        check(result != 0L)
        return result
    }

    private fun lookupOwned(dictionary: Long): Long {
        // IMap::HasKey (8) precedes IMap::Lookup (6). Only E_BOUNDS from Lookup
        // means the key disappeared between these calls.
        val result = kotlin_winrt_hstring_map_try_lookup(dictionary.toULong(), 8, 6, characters, 1u)
        val value = result.getLongAt(0)
        val hr = result.getIntAt(2)
        if (hr < 0) {
            if (value != 0L) WinRTPlatformApi.releaseRaw(RawAddress(value))
            if (result.getIntAt(3) != 0 && hr == KnownHResults.E_BOUNDS.value) return 0
            checkHr(hr)
        }
        return value
    }

    private fun observe(dictionary: Long): Int {
        val value = lookupOwned(dictionary)
        if (value == 0L) return 0
        WinRTPlatformApi.releaseRaw(RawAddress(value))
        return 1
    }

    fun lookup(): Int = observe(map)

    fun countHits100(): Int {
        val dictionary = acquireMap()
        try {
            var count = 0
            repeat(100) { count += observe(dictionary) }
            return count
        } finally {
            WinRTPlatformApi.releaseRaw(RawAddress(dictionary))
        }
    }

    fun retainValues1000(): Int {
        val dictionary = acquireMap()
        var previous = 0L
        try {
            var count = 0
            repeat(1000) { index ->
                val current = lookupOwned(dictionary)
                if (current != 0L && (index == 0 || current == previous)) count++
                if (previous != 0L) WinRTPlatformApi.releaseRaw(RawAddress(previous))
                previous = current
            }
            return count
        } finally {
            if (previous != 0L) WinRTPlatformApi.releaseRaw(RawAddress(previous))
            WinRTPlatformApi.releaseRaw(RawAddress(dictionary))
        }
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

internal fun checkHr(hr: Int) {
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
    private var heldDelegate = 0L
    private var next = 0

    private fun get(slot: Int): Long = kotlin_winrt_pointer_result(receiver, slot).checkedOwnedPointer()

    // IClassWithMarshalingRoutines.NewList returns an owned IVector<String>.
    // Match Kotlin list.indices by reading Size once after all three appends.
    fun createAndIterateList(): String {
        val vector = get(40)
        check(vector != 0L)
        try {
            val table = vector.toCPointer<LongVar>()!![0].toCPointer<LongVar>()!!
            val append = table[13].toCPointer<CFunction<(Long, Long) -> Int>>()!!
            fun add(value: String) {
                val input = NativeStringMarshaller.createMarshaler(value)
                try {
                    checkHr(append(vector, NativeStringMarshaller.getAbi(input).value))
                } finally {
                    NativeStringMarshaller.disposeMarshaler(input)
                }
            }
            add("How")
            add("Are")
            add("You")
            val size = kotlin_winrt_packed_result_no_args(vector.toULong(), 7)
            checkHr((size shr 32).toInt())
            val count = size.toInt()
            check(count >= 0)
            val getAt = table[6].toCPointer<CFunction<(Long, UInt, CPointer<LongVar>) -> Int>>()!!
            return memScoped {
                val out = alloc<LongVar>().ptr
                var sentence = ""
                repeat(count) { index ->
                    out[0] = 0L
                    val hr = getAt(vector, index.toUInt(), out)
                    val value = RawAddress(out[0])
                    try {
                        checkHr(hr)
                        sentence += NativeStringMarshaller.fromAbi(value)
                    } finally {
                        NativeStringMarshaller.disposeAbi(value)
                    }
                }
                sentence
            }
        } finally {
            WinRTPlatformApi.releaseRaw(RawAddress(vector))
        }
    }

    // Match DelegateInputPerf. Both controls own one NewIntDelegate through
    // the loop. CallForInt borrows its argument only through the call.
    fun prepareDelegateInput() {
        try {
            heldDelegate = get(NEW_DELEGATE)
            check(heldDelegate != 0L)
        } catch (failure: Throwable) {
            owner.close()
            throw failure
        }
    }

    fun passFreshCapture(): Int {
        next = (next + 1) and 255
        val value = 1000 + next
        ProvideInt { value }.createWinRTDelegateHandle().use { handle ->
            handle.createReference().use { callForInt(it.pointer.value) }
        }
        check(readIntProperty() == value)
        return 1
    }

    fun passHeldNative(): Int {
        callForInt(heldDelegate)
        return readIntProperty()
    }

    private fun callForInt(pointer: Long) {
        val address = receiver.toLong()
        val table = address.toCPointer<LongVar>()!![0].toCPointer<LongVar>()!!
        checkHr(table[38].toCPointer<CFunction<(Long, Long) -> Int>>()!!(address, pointer))
    }

    private fun readIntProperty(): Int {
        val value = kotlin_winrt_packed_result_no_args(receiver, 30)
        checkHr((value shr 32).toInt())
        return value.toInt()
    }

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
        val distinct = fresh != 0L && fresh != heldDelegate
        if (heldDelegate != 0L) WinRTPlatformApi.releaseRaw(RawAddress(heldDelegate))
        heldDelegate = fresh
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
                check(heldDelegate != 0L)
                val value = kotlin_winrt_packed_result_no_args(heldDelegate.toULong(), 3)
                checkHr((value shr 32).toInt())
                check(value.toInt() == 4)
            }
        } finally {
            if (heldDelegate != 0L) WinRTPlatformApi.releaseRaw(RawAddress(heldDelegate))
            owner.close()
        }
    }
}

// IClassWithMarshalingRoutines slots in the pinned BenchmarkComponent.0.h.
// Keep each delegate alive through dispatch, including failure unwinding.
private inline fun <T, R> withRegistration(
    receiver: Long,
    slot: Int,
    handler: EventHandler<T>,
    block: (token: Long) -> R,
): R = handler.createWinRTDelegateHandle().use { handle ->
    val token = handle.createReference().use { reference ->
        val table = receiver.toCPointer<LongVar>()!![0].toCPointer<LongVar>()!!
        val add = table[slot].toCPointer<CFunction<(Long, Long, CPointer<LongVar>) -> Int>>()!!
        memScoped {
            val result = alloc<LongVar>()
            checkHr(add(receiver, reference.pointer.value, result.ptr))
            result.value
        }
    }
    block(token)
}

private fun registerAndRaise(triple: Boolean): Int =
    ClassWithMarshalingRoutines().nativeObject.use { owner ->
        val receiver = owner.pointer.value
        val table = receiver.toCPointer<LongVar>()!![0].toCPointer<LongVar>()!!
        checkHr(table[31].toCPointer<CFunction<(Long, Int) -> Int>>()!!(receiver, 1))
        val raiseInt = table[36].toCPointer<CFunction<(Long) -> Int>>()!!
        var observed = 0
        withRegistration(receiver, 32, EventHandler<Int> { _, value -> observed += value }) {
            if (triple) {
                withRegistration(receiver, 32, EventHandler<Int> { _, value -> observed += 16 * value }) {
                    withRegistration(receiver, 32, EventHandler<Int> { _, value -> observed += 256 * value }) {
                        checkHr(raiseInt(receiver))
                        observed
                    }
                }
            } else {
                withRegistration(receiver, 34, EventHandler<Double> { _, value -> observed += 16 * value.toInt() }) {
                    checkHr(raiseInt(receiver))
                    checkHr(table[37].toCPointer<CFunction<(Long) -> Int>>()!!(receiver))
                    observed
                }
            }
        }
    }

private val intPropertiesIid = guidOf("B2E7A9D3-F8A4-5E8B-B14B-5762921E1593")

// Keep the factory on the benchmark thread and release each fresh object there.
private class AbiFirstCall(private val derived: Boolean) : AutoCloseable {
    private val iid = guidOf(
        if (derived) "73B78A2B-D6CE-524C-A5FA-0D7D37827198" else "98161E2C-2FEE-5299-9FE4-F1DD5AA1125D",
    )
    private val factory = ActivationFactory.get(
        if (derived) "BenchmarkComponent.ClassWithFastAbiDerived" else "BenchmarkComponent.ClassWithMultipleInterfaces",
    )

    fun read(): Int = withInstance { instance ->
        // ClassWithFastAbiDerived.g.h returns get_abi of its base at slot 7.
        // The borrowed pointer stays inside the derived owner's lifetime.
        val receiver = if (derived) {
            val table = instance.toCPointer<LongVar>()!![0].toCPointer<LongVar>()!!
            table[7].toCPointer<CFunction<(Long) -> Long>>()!!(instance).also { check(it != 0L) }
        } else instance
        val result = kotlin_winrt_packed_result_no_args(receiver.toULong(), 6)
        checkHr((result shr 32).toInt())
        result.toInt()
    }

    fun readSecondary(): Int = withInstance { instance ->
        // IIntProperties::get_IntProperty. Successful reads release the queried interface in the thunk.
        val secondary = intPropertiesIid
        val result = kotlin_winrt_queried_int32_getter(
            instance.toULong(), secondary.abiLowBits.toULong(), secondary.abiHighBits.toULong(), 6,
        )
        if (result.getIntAt(2) < 0) result.checkedOwnedPointer()
        result.getIntAt(0)
    }

    private inline fun withInstance(block: (Long) -> Int): Int {
        val inspectable = kotlin_winrt_pointer_result(factory.pointer.value.toULong(), 6).checkedOwnedPointer()
        check(inspectable != 0L)
        val instance = try {
            val query = kotlin_winrt_interface_result_at_slot(
                inspectable.toULong(), 0u, iid.abiLowBits.toULong(), iid.abiHighBits.toULong(),
            )
            // A failed QueryInterface never transfers its out pointer.
            checkHr(query.getIntAt(2))
            query.getLongAt(0)
        } finally {
            WinRTPlatformApi.releaseRaw(RawAddress(inspectable))
        }
        check(instance != 0L)
        return try {
            block(instance)
        } finally {
            WinRTPlatformApi.releaseRaw(RawAddress(instance))
        }
    }

    override fun close() = factory.close()
}
