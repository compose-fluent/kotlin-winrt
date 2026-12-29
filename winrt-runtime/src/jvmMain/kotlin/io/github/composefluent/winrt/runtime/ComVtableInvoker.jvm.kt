package io.github.composefluent.winrt.runtime

import java.lang.foreign.Arena
import java.lang.foreign.FunctionDescriptor
import java.lang.foreign.Linker
import java.lang.foreign.MemoryLayout
import java.lang.foreign.MemorySegment
import java.lang.foreign.ValueLayout
import java.lang.invoke.MethodHandle
import java.lang.invoke.MethodHandles
import java.lang.invoke.MethodType
import kotlin.concurrent.atomics.AtomicLong
import kotlin.concurrent.atomics.ExperimentalAtomicApi

@InternalWinRTApi
actual object ComVtableInvoker {
    private object PointerResult {
        val handle = Linker.nativeLinker().downcallHandle(FunctionDescriptor.of(ValueLayout.ADDRESS, ValueLayout.ADDRESS))
    }

    actual fun invokePointer(
        instance: RawComPtr,
        slot: Int,
    ): RawAddress {
        val instanceSegment = asSegment(instance)
        return (PointerResult.handle.invokeExact(vtableEntry(instanceSegment, slot), instanceSegment) as MemorySegment)
            .asRawAddress()
    }

    // Fixed HRESULT signatures use the same raw-word calls as generated projections.
    // Kotlin adapters normalize aliases. Callers retain ownership of borrowed pointers.
    @WinRTAbiCallSite
    actual fun invoke(instance: RawComPtr, slot: Int): Int =
        TODO("Lowered while building winrt-runtime")

    @WinRTAbiCallSite
    actual fun invokeArgs(instance: RawComPtr, slot: Int, arg0: RawAddress): Int =
        TODO("Lowered while building winrt-runtime")

    internal actual fun invokeArgs(instance: RawComPtr, slot: Int, arg0: NativeScalarScratchFrame): Int =
        try {
            invokeArgs(instance, slot, arg0.pointer)
        } finally {
            winRTKeepAlive(arg0)
        }

    actual fun invokeArgs(instance: RawComPtr, slot: Int, arg0: RawComPtr): Int =
        invokeArgs(instance, slot, arg0.asRawAddress())

    @WinRTAbiCallSite
    actual fun invokeArgs(instance: RawComPtr, slot: Int, arg0: Int): Int =
        TODO("Lowered while building winrt-runtime")

    actual fun invokeArgs(instance: RawComPtr, slot: Int, arg0: UInt): Int =
        invokeArgs(instance, slot, arg0.toInt())

    @WinRTAbiCallSite
    actual fun invokeArgs(instance: RawComPtr, slot: Int, arg0: Long): Int =
        TODO("Lowered while building winrt-runtime")

    @WinRTAbiCallSite
    actual fun invokeArgs(instance: RawComPtr, slot: Int, arg0: RawAddress, arg1: RawAddress): Int =
        TODO("Lowered while building winrt-runtime")

    actual fun invokeArgs(instance: RawComPtr, slot: Int, arg0: RawComPtr, arg1: RawAddress): Int =
        invokeArgs(instance, slot, arg0.asRawAddress(), arg1)

    @WinRTAbiCallSite
    internal actual fun invokeArgs(instance: RawComPtr, slot: Int, arg0: RawAddress, arg1: Int): Int =
        TODO("Lowered while building winrt-runtime")

    @WinRTAbiCallSite
    actual fun invokeArgs(instance: RawComPtr, slot: Int, arg0: Int, arg1: RawAddress): Int =
        TODO("Lowered while building winrt-runtime")

    actual fun invokeArgs(instance: RawComPtr, slot: Int, arg0: Int, arg1: RawComPtr, arg2: RawAddress): Int =
        invokeArgs(instance, slot, arg0, arg1.asRawAddress(), arg2)

    actual fun invokeArgs(instance: RawComPtr, slot: Int, arg0: UInt, arg1: RawAddress): Int =
        invokeArgs(instance, slot, arg0.toInt(), arg1)

    @WinRTAbiCallSite
    actual fun invokeArgs(instance: RawComPtr, slot: Int, arg0: Int, arg1: Int): Int =
        TODO("Lowered while building winrt-runtime")

    @WinRTAbiCallSite
    actual fun invokeArgs(instance: RawComPtr, slot: Int, arg0: RawAddress, arg1: RawAddress, arg2: RawAddress): Int =
        TODO("Lowered while building winrt-runtime")

    @WinRTAbiCallSite
    actual fun invokeArgs(instance: RawComPtr, slot: Int, arg0: Int, arg1: RawAddress, arg2: RawAddress): Int =
        TODO("Lowered while building winrt-runtime")

    @WinRTAbiCallSite
    actual fun invokeArgs(instance: RawComPtr, slot: Int, arg0: RawAddress, arg1: Int, arg2: RawAddress): Int =
        TODO("Lowered while building winrt-runtime")

    actual fun invokeArgs(instance: RawComPtr, slot: Int, arg0: UInt, arg1: RawAddress, arg2: RawAddress): Int =
        invokeArgs(instance, slot, arg0.toInt(), arg1, arg2)

    @WinRTAbiCallSite
    actual fun invokeArgs(
        instance: RawComPtr, slot: Int,
        arg0: Int, arg1: Int, arg2: RawAddress, arg3: RawAddress,
    ): Int =
        TODO("Lowered while building winrt-runtime")

    actual fun invokeArgs(
        instance: RawComPtr, slot: Int,
        arg0: UInt, arg1: Int, arg2: RawAddress, arg3: RawAddress,
    ): Int =
        invokeArgs(instance, slot, arg0.toInt(), arg1, arg2, arg3)

    actual fun invokeArgs(
        instance: RawComPtr, slot: Int,
        arg0: UInt, arg1: UInt, arg2: RawAddress, arg3: RawAddress,
    ): Int =
        invokeArgs(instance, slot, arg0.toInt(), arg1.toInt(), arg2, arg3)

    @WinRTAbiCallSite
    actual fun invokeArgs(
        instance: RawComPtr, slot: Int,
        arg0: RawAddress, arg1: RawAddress, arg2: Int, arg3: RawAddress,
    ): Int =
        TODO("Lowered while building winrt-runtime")

    @WinRTAbiCallSite
    actual fun invokeArgs(
        instance: RawComPtr, slot: Int,
        arg0: RawAddress, arg1: RawAddress, arg2: RawAddress, arg3: RawAddress,
    ): Int =
        TODO("Lowered while building winrt-runtime")

    @WinRTAbiCallSite
    actual fun invokeArgs(
        instance: RawComPtr, slot: Int,
        arg0: RawAddress, arg1: RawAddress, arg2: RawAddress, arg3: Int, arg4: RawAddress,
    ): Int =
        TODO("Lowered while building winrt-runtime")

    @WinRTAbiCallSite
    actual fun invokeArgs(
        instance: RawComPtr, slot: Int,
        arg0: RawAddress, arg1: RawAddress, arg2: Int, arg3: RawAddress, arg4: Int, arg5: RawAddress,
    ): Int =
        TODO("Lowered while building winrt-runtime")

    @WinRTAbiCallSite
    actual fun invokeArgs(
        instance: RawComPtr, slot: Int,
        arg0: RawAddress, arg1: RawAddress, arg2: RawAddress, arg3: Int, arg4: RawAddress, arg5: Int,
    ): Int =
        TODO("Lowered while building winrt-runtime")

    internal actual fun invokeGeneric(
        instance: RawComPtr,
        slot: Int,
        signature: ComMethodSignature,
        args: LongArray,
    ): Int = GenericDowncalls.invoke(instance, slot, signature, args)

    internal actual fun createComMethodCallback(
        signature: ComMethodSignature,
        callback: (List<Any?>) -> Int,
    ): NativeCallbackHandle {
        val callbackKinds = signature.callbackParameterKinds()
        return ComCallbacks.createCallback(
            key = CallbackSignature(signature.resultKind, callbackKinds),
            callback = callback,
        )
    }

    internal actual fun createRawWordComMethodCallback(
        signature: ComMethodSignature,
        callback: ComRawWordCallback,
    ): NativeCallbackHandle =
        ComCallbacks.createRawWordCallback(
            key = CallbackSignature(
                resultKind = signature.resultKind,
                parameterKinds = signature.callbackParameterKinds(),
            ),
            callback = callback,
        )

    internal actual fun createRawInt32Callback(
        parameterKinds: List<ComAbiValueKind>,
        callback: (List<Any?>) -> Int,
    ): NativeCallbackHandle =
        ComCallbacks.createCallback(
            key = CallbackSignature(ComAbiValueKind.Int32, parameterKinds),
            callback = callback,
        )
}

private object GenericDowncalls {
    private val linker = Linker.nativeLinker()
    private val genericDowncallHandles = ConcurrentCacheMap<ComMethodSignature, MethodHandle>()

    fun invoke(
        instance: RawComPtr,
        slot: Int,
        signature: ComMethodSignature,
        words: LongArray,
    ): Int {
        require(signature.resultKind == ComAbiValueKind.Int32) {
            "ComVtableInvoker currently supports HRESULT/int32 COM methods only."
        }
        require(words.size == signature.explicitParameterKinds.size) {
            "Argument word count ${words.size} must match COM signature arity ${signature.explicitParameterKinds.size}."
        }

        val instanceSegment = asSegment(instance)
        val function = vtableEntry(instanceSegment, slot)
        val handle = genericDowncallHandles.computeIfAbsent(signature) {
            linker.downcallHandle(it.asFunctionDescriptorWithThis())
        }

        return when (words.size) {
            0 -> handle.invokeWithArguments(function, instanceSegment) as Int
            1 -> {
                val arg0 = toCarrier(signature.explicitParameterKinds[0], words[0])
                handle.invokeWithArguments(function, instanceSegment, arg0) as Int
            }

            2 -> {
                val arg0 = toCarrier(signature.explicitParameterKinds[0], words[0])
                val arg1 = toCarrier(signature.explicitParameterKinds[1], words[1])
                handle.invokeWithArguments(function, instanceSegment, arg0, arg1) as Int
            }

            3 -> {
                val arg0 = toCarrier(signature.explicitParameterKinds[0], words[0])
                val arg1 = toCarrier(signature.explicitParameterKinds[1], words[1])
                val arg2 = toCarrier(signature.explicitParameterKinds[2], words[2])
                handle.invokeWithArguments(function, instanceSegment, arg0, arg1, arg2) as Int
            }

            4 -> {
                val arg0 = toCarrier(signature.explicitParameterKinds[0], words[0])
                val arg1 = toCarrier(signature.explicitParameterKinds[1], words[1])
                val arg2 = toCarrier(signature.explicitParameterKinds[2], words[2])
                val arg3 = toCarrier(signature.explicitParameterKinds[3], words[3])
                handle.invokeWithArguments(function, instanceSegment, arg0, arg1, arg2, arg3) as Int
            }

            else -> {
                val convertedArgs =
                    buildList(words.size + 2) {
                        add(function)
                        add(instanceSegment)
                        words.indices.forEach { index ->
                            add(toCarrier(signature.explicitParameterKinds[index], words[index]))
                        }
                    }
                handle.invokeWithArguments(convertedArgs) as Int
            }
        }
    }
}

@OptIn(ExperimentalAtomicApi::class)
private object ComCallbacks {
    private val linker = Linker.nativeLinker()
    private val lookup = MethodHandles.lookup()
    private val sharedArena = Arena.global()
    private val callbackEntries = ConcurrentCacheMap<Long, RegisteredCallback>()
    private val nextCallbackId = AtomicLong(1)

    private const val RAW_WORD_COUNT = 7

    private object CallbackBridge {
        val handle = lookup.findStatic(
            ComCallbacks::class.java, "invokeCallbackBridge",
            MethodType.methodType(Int::class.javaPrimitiveType, Long::class.javaPrimitiveType, Array<Any?>::class.java),
        )
    }

    private object WordBridge {
        val handle = lookup.findStatic(
            ComCallbacks::class.java, "invokeRawWordCallbackDirect",
            MethodType.methodType(
                Int::class.javaPrimitiveType, ComRawWordCallback::class.java,
                *Array(RAW_WORD_COUNT) { Long::class.javaPrimitiveType!! },
            ),
        )
    }

    private val wordFilters = HashMap<ComAbiValueKind, MethodHandle>(10)

    fun createCallback(
        key: CallbackSignature,
        callback: (List<Any?>) -> Int,
    ): NativeCallbackHandle {
        require(key.resultKind == ComAbiValueKind.Int32) {
            "Only int32-return callbacks are supported."
        }

        val callbackId = nextCallbackId()
        val boundHandle = MethodHandles.insertArguments(CallbackBridge.handle, 0, callbackId)
        val collectedHandle = boundHandle.asCollector(Array<Any?>::class.java, key.parameterKinds.size)
        val exactHandle =
            collectedHandle.asType(
                MethodType.methodType(
                    Int::class.javaPrimitiveType,
                    key.parameterKinds.map(::carrierClass),
                ),
            )
        val stub = linker.upcallStub(exactHandle, key.asFunctionDescriptor(), sharedArena)
        callbackEntries[callbackId] = RegisteredCallback(key, callback)
        return NativeCallbackHandle(
            pointer = stub.asRawAddress(),
            onClose = { callbackEntries.remove(callbackId) },
        )
    }

    fun createRawWordCallback(
        key: CallbackSignature,
        callback: ComRawWordCallback,
    ): NativeCallbackHandle {
        require(key.resultKind == ComAbiValueKind.Int32) {
            "Only int32-return callbacks are supported."
        }
        require(key.parameterKinds.size <= RAW_WORD_COUNT) {
            "Raw-word COM callbacks support at most seven carriers, got ${key.parameterKinds}."
        }
        require(key.parameterKinds.none { it is ComAbiValueKind.Struct }) {
            "Raw-word callbacks do not materialize by-value struct carriers: ${key.parameterKinds}."
        }

        // callbackParameterKinds() owns the list. Each filter already has the exact FFM carrier type.
        val count = key.parameterKinds.size
        var target = WordBridge.handle.bindTo(callback)
        if (count < RAW_WORD_COUNT) {
            target = MethodHandles.insertArguments(target, count, *Array(RAW_WORD_COUNT - count) { 0L })
        }
        val exactHandle = MethodHandles.filterArguments(
            target,
            0,
            *Array(count) { rawWordFilter(key.parameterKinds[it]) },
        )
        val callbackArena = Arena.ofShared()
        return try {
            val stub = linker.upcallStub(exactHandle, key.asFunctionDescriptor(), callbackArena)
            NativeCallbackHandle(
                pointer = stub.asRawAddress(),
                onClose = callbackArena::close,
            )
        } catch (failure: Throwable) {
            callbackArena.close()
            throw failure
        }
    }

    private fun nextCallbackId(): Long {
        while (true) {
            val current = nextCallbackId.load()
            val updated = current + 1
            if (nextCallbackId.compareAndSet(current, updated)) {
                return current
            }
        }
    }

    @JvmStatic
    private fun invokeCallbackBridge(
        callbackId: Long,
        rawArguments: Array<Any?>,
    ): Int {
        val registered = callbackEntries[callbackId] ?: return KnownHResults.E_POINTER.value
        return try {
            val kinds = registered.signature.parameterKinds
            val count = minOf(kinds.size, rawArguments.size)
            val callback = registered.callback
            if (callback is ManagedComMethodCallback && count > 0) {
                invokeManagedMethod(callback, kinds, rawArguments, count)
            } else {
                callback(List(count) { fromCarrier(kinds[it], rawArguments[it]) })
            }
        } catch (error: Throwable) {
            platformSetErrorInfo(error)
            platformHResultFromThrowable(error).value
        }
    }

    private fun invokeManagedMethod(
        callback: ManagedComMethodCallback,
        kinds: List<ComAbiValueKind>,
        rawArguments: Array<Any?>,
        count: Int,
    ): Int {
        val receiver = fromCarrier(kinds[0], rawArguments[0]) as RawAddress
        return callback.dispatch(receiver, count) { fromCarrier(kinds[it], rawArguments[it]) }
    }

    @JvmStatic
    private fun invokeRawWordCallbackDirect(
        callback: ComRawWordCallback,
        arg0: Long,
        arg1: Long,
        arg2: Long,
        arg3: Long,
        arg4: Long,
        arg5: Long,
        arg6: Long,
    ): Int {
        return try {
            callback.invoke(arg0, arg1, arg2, arg3, arg4, arg5, arg6)
        } catch (error: Throwable) {
            platformSetErrorInfo(error)
            platformHResultFromThrowable(error).value
        }
    }

    // Only unbound filters for the seven primitive carriers enter this map.
    @Synchronized
    private fun rawWordFilter(kind: ComAbiValueKind): MethodHandle =
        wordFilters.getOrPut(kind) {
            when (kind) {
                ComAbiValueKind.Pointer -> rawWordFilter("rawPointerWord", kind)
                ComAbiValueKind.Int8 -> rawWordFilter("rawInt8Word", kind)
                ComAbiValueKind.Int16 -> rawWordFilter("rawInt16Word", kind)
                ComAbiValueKind.Int32 -> rawWordFilter("rawInt32Word", kind)
                ComAbiValueKind.Int64 -> MethodHandles.identity(Long::class.javaPrimitiveType!!)
                ComAbiValueKind.Float -> rawWordFilter("rawFloatWord", kind)
                ComAbiValueKind.Double -> rawWordFilter("rawDoubleWord", kind)
                is ComAbiValueKind.Struct -> error("Struct callbacks use the compatibility callback path.")
            }
        }

    private fun rawWordFilter(name: String, kind: ComAbiValueKind): MethodHandle =
        lookup.findStatic(
            ComCallbacks::class.java,
            name,
            MethodType.methodType(Long::class.javaPrimitiveType, carrierClass(kind)),
        )

    @JvmStatic
    private fun rawPointerWord(value: MemorySegment): Long = value.address()

    @JvmStatic
    private fun rawInt8Word(value: Byte): Long = value.toLong()

    @JvmStatic
    private fun rawInt16Word(value: Short): Long = value.toLong()

    @JvmStatic
    private fun rawInt32Word(value: Int): Long = value.toLong()

    @JvmStatic
    private fun rawFloatWord(value: Float): Long = value.toRawBits().toLong()

    @JvmStatic
    private fun rawDoubleWord(value: Double): Long = value.toRawBits()
}

@PublishedApi
internal actual inline fun winRTDirectInvokeHResultAddress(
    instance: RawComPtr,
    slot: Int,
    arg0: RawAddress,
): Int = ComVtableInvoker.invokeArgs(instance, slot, arg0)

@PublishedApi
internal actual inline fun winRTDirectInvokeHResultAddressAddress(
    instance: RawComPtr,
    slot: Int,
    arg0: RawAddress,
    arg1: RawAddress,
): Int = ComVtableInvoker.invokeArgs(instance, slot, arg0, arg1)

@PublishedApi
internal actual inline fun winRTDirectInvokeHResultUInt32Address(
    instance: RawComPtr,
    slot: Int,
    arg0: UInt,
    arg1: RawAddress,
): Int = ComVtableInvoker.invokeArgs(instance, slot, arg0, arg1)

@PublishedApi
internal actual inline fun winRTDirectInvokeHResultInt32Address(
    instance: RawComPtr,
    slot: Int,
    arg0: Int,
    arg1: RawAddress,
): Int = ComVtableInvoker.invokeArgs(instance, slot, arg0, arg1)

@PublishedApi
internal actual inline fun <T> readStringMapWithFlags(
    owner: ComPtr, key: String, values: WinRTReferenceValueAdapter<*>,
    flags: Int, expectedPointer: Long, project: (RawAddress, Boolean) -> T,
): T? = readStringMapWithHandle(owner, key, values, RawAddress.Null, flags, expectedPointer, project)

@PublishedApi
internal actual inline fun <T> readStringMapWithHandle(
    owner: ComPtr, key: String, values: WinRTReferenceValueAdapter<*>,
    keyHandle: RawAddress, flags: Int, expectedPointer: Long, project: (RawAddress, Boolean) -> T,
): T? = acquireNativeScalarScratchFrame().use { frame ->
    val bits = readStringMapEntryWithHandle(owner, key, values, frame.pointer, flags, expectedPointer, keyHandle)
    if (bits and MAP_FOUND != 0) project(frame.readPointer(), bits and MAP_MATCHED != 0) else null
}

@PublishedApi
internal fun readStringMapEntry(
    owner: ComPtr, key: String, values: WinRTReferenceValueAdapter<*>, out: RawAddress,
    flags: Int, expected: Long,
): Int = readStringMapEntryWithHandle(owner, key, values, out, flags, expected, RawAddress.Null)

@PublishedApi
internal fun readStringMapEntryWithHandle(
    owner: ComPtr, key: String, values: WinRTReferenceValueAdapter<*>, out: RawAddress,
    flags: Int, expected: Long, keyHandle: RawAddress,
): Int {
    fun lookup(input: RawAddress): Int {
        var bits = 0
        owner.tryReadMapValue(values, { PlatformAbi.readPointer(out) }) { instance ->
            val mode = if (owner.preferHasKey) flags or MAP_PREFER_HAS_KEY else flags
            val status = invokeMapTryLookup(instance, WinRTCollectionSlots.MapHasKey, WinRTCollectionSlots.MapLookup,
                input, out, mode, expected)
            bits = (status ushr 32).toInt()
            status
        }
        return bits
    }
    if (keyHandle.value != 0L) return lookup(keyHandle)
    val cached = cachedInputString(key)
    return if (cached.value != 0L || key.isEmpty()) lookup(cached) else withWinRTHStringReference(key) { lookup(it) }
}

internal actual fun ComPtr.hasStringMapKey(key: String): Boolean =
    if (!JvmNativeBridge.isAvailable) withNativeHStringReferenceAbi(key, this::invokeHasKey)
    else acquireNativeHStringReferenceFrame(key).use { frame ->
        frame.initializeReference(key.length)
        withCallPointer { instance ->
            val result = JvmNativeBridge.mapHasKeyHString(
                instance.asRawAddress().value, WinRTCollectionSlots.MapHasKey, frame.handle.value,
            )
            WinRTPlatformApi.checkSucceededRaw(result)
            result != 0
        }
    }

// Keep the lease separate for HotSpot, but check errors before a reentrant close
// can issue the final Release and replace the thread's error info.
private fun ComPtr.invokeHasKey(input: RawAddress, result: RawAddress): Boolean =
    withCallPointer {
        WinRTPlatformApi.checkSucceededRaw(ComVtableInvoker.invokeArgs(it, WinRTCollectionSlots.MapHasKey, input, result))
        PlatformAbi.readInt8(result).toInt() != 0
    }

// The HSTRING scope's output word holds both IndexOf outputs.
internal actual fun ComPtr.projectedStringIndexOf(value: String, slot: Int, operation: String): Int =
    if (JvmNativeBridge.isAvailable) acquireNativeHStringReferenceFrame(value).use { frame ->
        frame.initializeReference(value.length)
        withCallPointer { instance ->
            val packed = JvmNativeBridge.vectorIndexOfHString(
                instance.asRawAddress().value, slot, frame.handle.value,
            )
            val hr = winRTPackedScalarResultHResult(packed)
            WinRTPlatformApi.checkSucceededRaw(hr)
            if (hr == 0) packed.toUInt().toIntChecked(operation) else -1
        }
    } else withNativeHStringReferenceAbi(value) { input, output ->
        // A reentrant close may release the last reference and replace the thread's error info.
        val found = withCallPointer { instance ->
            RawObjectAbiSupport.invokeIndexOf(output) { indexOut, foundOut ->
                ComVtableInvoker.invokeArgs(instance, slot, input, indexOut, foundOut)
            }
        }
        if (found) PlatformAbi.readInt32(output).toUInt().toIntChecked(operation) else -1
    }

internal actual fun <V> stringMapLookup(
    reference: WinRTCollectionReferenceBase,
    values: WinRTReferenceValueAdapter<V>,
): (String) -> V? {
    val owner = reference.comPtr
    return { key -> readProjectedStringMap(owner, key, values) { values.projectOwnedAbi(it) } }
}

internal actual fun invokeMapTryLookup(
    instance: RawComPtr, hasKeySlot: Int, lookupSlot: Int, key: RawAddress, resultOut: RawAddress,
    flags: Int, expected: Long,
): Long {
    if (JvmNativeBridge.isAvailable) return JvmNativeBridge.mapTryLookupHString(
        instance.value, hasKeySlot, lookupSlot, key.value, resultOut.value, flags, expected,
    )
    val preflight = flags and MAP_PREFER_HAS_KEY != 0
    val release = flags and MAP_RELEASE_EXPECTED != 0
    val epoch = if (release) fallbackEpoch.get() else 0L
    if (preflight) {
        PlatformAbi.writeInt8(resultOut, 0)
        val hr = ComVtableInvoker.invokeArgs(instance, hasKeySlot, key, resultOut)
        if (hr < 0 || PlatformAbi.readInt8(resultOut) == 0.toByte()) return hr.toUInt().toLong()
    }
    PlatformAbi.writePointer(resultOut, RawAddress.Null)
    var hr = ComVtableInvoker.invokeArgs(instance, lookupSlot, key, resultOut)
    var bits = MAP_ATTEMPTED
    if (hr >= 0) {
        val value = PlatformAbi.readPointer(resultOut)
        bits = bits or MAP_FOUND
        if (flags and MAP_CHECK_NON_NULL != 0 || release && value.value == expected && epoch == fallbackEpoch.get()) {
            if (value.value == 0L) return 0
            if (flags and MAP_CHECK_NON_NULL == 0) bits = bits or MAP_MATCHED
            PlatformAbi.writePointer(resultOut, RawAddress.Null)
            WinRTPlatformApi.releaseRaw(value)
        }
    } else if (!preflight && (hr == KnownHResults.E_FAIL.value || hr == 0x80070002.toInt())) {
        acquireNativeScalarScratchFrame(clear = true).use { check ->
            if (ComVtableInvoker.invokeArgs(instance, hasKeySlot, key, check.pointer) >= 0 &&
                PlatformAbi.readInt8(check.pointer) == 0.toByte()) {
                hr = KnownHResults.E_BOUNDS.value
                bits = bits or MAP_ADAPT
            }
        }
    }
    return (bits.toLong() shl 32) or hr.toUInt().toLong()
}

private val fallbackEpoch = java.util.concurrent.atomic.AtomicLong()

internal actual fun bumpRcwInvalidationEpoch() {
    if (JvmNativeBridge.isAvailable) JvmNativeBridge.bumpEpoch() else fallbackEpoch.incrementAndGet()
}

internal actual inline fun <R> winRTDirectInvokeHStringPointerResult(
    instance: RawComPtr,
    slot: Int,
    value: String,
    crossinline consume: (hResult: Int, result: RawAddress) -> R,
): R = withNativeHStringReferenceAbi(value) { inputAbi, resultOut ->
    val hResult = ComVtableInvoker.invokeArgs(instance, slot, inputAbi, resultOut)
    consume(hResult, PlatformAbi.readPointer(resultOut))
}

@PublishedApi
internal actual fun winRTCreateHResultRecipeThunk(
    inputCount: Int,
    floatingPointKinds: Long,
): RawAddress = error("Native recipe thunks are only available on mingwX64.")

@PublishedApi
internal actual fun winRTCreatePackedScalarResultRecipeThunk(
    inputCount: Int,
    floatingPointKinds: Long,
): RawAddress = error("Native recipe thunks are only available on mingwX64.")

@PublishedApi
internal actual fun winRTCreateScalarResultRecipeThunk(
    inputCount: Int,
    floatingPointKinds: Long,
): RawAddress = error("Native recipe thunks are only available on mingwX64.")

@PublishedApi
internal actual fun winRTCreateWideScalarResultRecipeThunk(
    inputCount: Int,
    floatingPointKinds: Long,
): RawAddress = error("Native recipe thunks are only available on mingwX64.")

@PublishedApi
internal actual fun winRTCreateReferenceScalarResultRecipeThunk(
    inputCount: Int,
    floatingPointKinds: Long,
): RawAddress = error("Native recipe thunks are only available on mingwX64.")

@PublishedApi
internal actual fun winRTScalarResultRecord(): RawAddress =
    error("Scalar native-result transport is only available on mingwX64.")

@PublishedApi
internal actual inline fun winRTScalarResultHResult(record: RawAddress): Int =
    error("Scalar native-result transport is only available on mingwX64.")

@PublishedApi
internal actual inline fun winRTScalarResultValue(record: RawAddress): RawAddress =
    error("Scalar native-result transport is only available on mingwX64.")

private data class CallbackSignature(
    val resultKind: ComAbiValueKind,
    val parameterKinds: List<ComAbiValueKind>,
)

private data class RegisteredCallback(
    val signature: CallbackSignature,
    val callback: (List<Any?>) -> Int,
)

private fun CallbackSignature.asFunctionDescriptor(): FunctionDescriptor =
    FunctionDescriptor.of(
        toJavaLayout(resultKind),
        *parameterKinds.map(::toJavaLayout).toTypedArray(),
    )

private fun ComMethodSignature.asFunctionDescriptorWithThis(): FunctionDescriptor =
    FunctionDescriptor.of(
        toJavaLayout(resultKind),
        ValueLayout.ADDRESS,
        *explicitParameterKinds.map(::toJavaLayout).toTypedArray(),
    )

private fun toJavaLayout(kind: ComAbiValueKind) =
    when (kind) {
        ComAbiValueKind.Pointer -> ValueLayout.ADDRESS
        ComAbiValueKind.Int8 -> ValueLayout.JAVA_BYTE
        ComAbiValueKind.Int16 -> ValueLayout.JAVA_SHORT
        ComAbiValueKind.Int32 -> ValueLayout.JAVA_INT
        ComAbiValueKind.Int64 -> ValueLayout.JAVA_LONG
        ComAbiValueKind.Float -> ValueLayout.JAVA_FLOAT
        ComAbiValueKind.Double -> ValueLayout.JAVA_DOUBLE
        is ComAbiValueKind.Struct -> opaqueStructLayout(kind.layout)
    }

private fun opaqueStructLayout(layout: NativeAbiLayout): MemoryLayout {
    require(layout.byteSize > 0) {
        "Struct ABI layout size must be positive."
    }
    val elementLayout = when (layout.byteAlignment) {
        8L -> ValueLayout.JAVA_LONG
        4L -> ValueLayout.JAVA_INT
        2L -> ValueLayout.JAVA_SHORT
        1L -> ValueLayout.JAVA_BYTE
        else -> error("Unsupported struct ABI alignment: ${layout.byteAlignment}.")
    }
    require(layout.byteSize % layout.byteAlignment == 0L) {
        "Struct ABI size ${layout.byteSize} must be a multiple of alignment ${layout.byteAlignment}."
    }
    return MemoryLayout.structLayout(
        *Array((layout.byteSize / layout.byteAlignment).toInt()) { elementLayout },
    )
}

private fun carrierClass(kind: ComAbiValueKind): Class<*> =
    when (kind) {
        ComAbiValueKind.Pointer -> MemorySegment::class.java
        ComAbiValueKind.Int8 -> Byte::class.javaPrimitiveType!!
        ComAbiValueKind.Int16 -> Short::class.javaPrimitiveType!!
        ComAbiValueKind.Int32 -> Int::class.javaPrimitiveType!!
        ComAbiValueKind.Int64 -> Long::class.javaPrimitiveType!!
        ComAbiValueKind.Float -> Float::class.javaPrimitiveType!!
        ComAbiValueKind.Double -> Double::class.javaPrimitiveType!!
        is ComAbiValueKind.Struct -> MemorySegment::class.java
    }

private fun toCarrier(
    kind: ComAbiValueKind,
    word: Long,
): Any =
    when (kind) {
        ComAbiValueKind.Pointer -> asSegment(RawComPtr(word))
        ComAbiValueKind.Int8 -> word.toByte()
        ComAbiValueKind.Int16 -> word.toShort()
        ComAbiValueKind.Int32 -> word.toInt()
        ComAbiValueKind.Int64 -> word
        ComAbiValueKind.Float -> Float.fromBits(word.toInt())
        ComAbiValueKind.Double -> Double.fromBits(word)
        is ComAbiValueKind.Struct -> asSegment(RawAddress(word)).reinterpret(kind.layout.byteSize)
    }

private fun fromCarrier(
    kind: ComAbiValueKind,
    value: Any?,
): Any? =
    when (kind) {
        ComAbiValueKind.Pointer -> (value as MemorySegment).reinterpret(Long.MAX_VALUE).asRawAddress()
        ComAbiValueKind.Int8,
        ComAbiValueKind.Int16,
        ComAbiValueKind.Int32,
        ComAbiValueKind.Int64,
        ComAbiValueKind.Float,
        ComAbiValueKind.Double,
        -> value
        is ComAbiValueKind.Struct -> (value as MemorySegment).reinterpret(kind.layout.byteSize).asRawAddress()
    }

private fun asSegment(pointer: RawComPtr): MemorySegment =
    if (pointer.value == 0L) {
        MemorySegment.NULL
    } else {
        MemorySegment.ofAddress(pointer.value)
    }

private fun asSegment(pointer: RawAddress): MemorySegment =
    if (pointer.value == 0L) {
        MemorySegment.NULL
    } else {
        MemorySegment.ofAddress(pointer.value)
    }

internal actual fun prepareComMethodCall(signature: ComMethodSignature): PreparedComMethodCall =
    PreparedComMethodCall { instance, slot, words -> ComVtableInvoker.invokeGeneric(instance, slot, signature, words) }
