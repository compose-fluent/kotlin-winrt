@file:OptIn(
    kotlin.experimental.ExperimentalNativeApi::class,
    kotlinx.cinterop.ExperimentalForeignApi::class,
    kotlin.native.internal.InternalForKotlinNative::class,
)
@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")

package io.github.composefluent.winrt.runtime

import io.github.composefluent.winrt.runtime.nativeapi.kotlin_winrt_create_scalar_result_fls_index
import io.github.composefluent.winrt.runtime.nativeapi.kotlin_winrt_map_try_lookup
import io.github.composefluent.winrt.runtime.nativeapi.kotlin_winrt_owned_string_input_entry
import io.github.composefluent.winrt.runtime.nativeapi.kotlin_winrt_hstring_map_has_key
import io.github.composefluent.winrt.runtime.nativeapi.kotlin_winrt_hstring_map_try_lookup
import io.github.composefluent.winrt.runtime.nativeapi.kotlin_winrt_hstring_vector_index_of
import io.github.composefluent.winrt.runtime.nativeapi.kotlin_winrt_wide_result_no_args
import io.github.composefluent.winrt.runtime.nativeapi.kotlin_winrt_packed_result_no_args
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.CFunction
import kotlinx.cinterop.COpaque
import kotlinx.cinterop.COpaquePointer
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.CPointed
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.IntVar
import kotlinx.cinterop.UIntVar
import kotlinx.cinterop.Vector128
import kotlinx.cinterop.alloc
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.get
import kotlinx.cinterop.invoke
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.nativeHeap
import kotlinx.cinterop.pointed
import kotlinx.cinterop.ptr
import kotlinx.cinterop.rawValue
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.set
import kotlinx.cinterop.StableRef
import kotlinx.cinterop.staticCFunction
import kotlinx.cinterop.asStableRef
import kotlinx.cinterop.toCPointer
import kotlinx.cinterop.value
import platform.posix.free
import platform.posix.malloc
import platform.windows.FlsSetValue
import platform.windows.FlushInstructionCache
import platform.windows.GetCurrentProcess
import platform.windows.GetProcAddress
import platform.windows.LoadLibraryExW
import platform.windows.MEM_COMMIT
import platform.windows.MEM_RELEASE
import platform.windows.MEM_RESERVE
import platform.windows.PAGE_EXECUTE_READ
import platform.windows.PAGE_READWRITE
import platform.windows.VirtualFree
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.native.internal.GCUnsafeCall

internal actual fun allocateWin64ExecutableCode(
    code: ByteArray,
    description: String,
): RawAddress {
    val memory = Win64ExecutableMemory.allocate(
        null,
        code.size.toULong(),
        MEM_COMMIT.toUInt() or MEM_RESERVE.toUInt(),
        PAGE_READWRITE.toUInt(),
    ) ?: error("VirtualAllocFromApp failed for $description.")
    try {
        val bytes = memory.reinterpret<ByteVar>()
        code.forEachIndexed { index, value -> bytes[index] = value }
        memScoped {
            val oldProtect = alloc<UIntVar>()
            check(Win64ExecutableMemory.protect(memory, code.size.toULong(), PAGE_EXECUTE_READ.toUInt(), oldProtect.ptr) != 0) {
                "VirtualProtectFromApp failed for $description. AppContainer hosts require the codeGeneration capability."
            }
            check(FlushInstructionCache(GetCurrentProcess(), memory, code.size.toULong()) != 0) {
                "FlushInstructionCache failed for $description."
            }
        }
    } catch (failure: Throwable) {
        VirtualFree(memory, 0u, MEM_RELEASE.toUInt())
        throw failure
    }
    return memory.asRawAddress()
}

private object Win64ExecutableMemory {
    // WindowsApp.lib imports these functions from this API set, not kernel32's exports.
    // FromApp also supports desktop; AppContainer RX requires the codeGeneration capability.
    private val appMemory = checkNotNull(LoadLibraryExW("api-ms-win-core-memory-l1-1-3.dll", null, 0u))
    val allocate: CPointer<CFunction<(COpaquePointer?, ULong, UInt, UInt) -> COpaquePointer?>> =
        checkNotNull(GetProcAddress(appMemory, "VirtualAllocFromApp")).reinterpret()
    val protect: CPointer<CFunction<(COpaquePointer, ULong, UInt, CPointer<UIntVar>) -> Int>> =
        checkNotNull(GetProcAddress(appMemory, "VirtualProtectFromApp")).reinterpret()
}

actual object ComVtableInvoker {
    actual fun invokePointer(
        instance: RawComPtr,
        slot: Int,
    ): RawAddress =
        instance.vtableMethod<PointerResult0>(slot).invoke(instance.toOpaquePointer()).asRawAddress()

    actual fun invoke(
        instance: RawComPtr,
        slot: Int,
    ): Int =
        instance.vtableMethod<HResult0>(slot).invoke(instance.toOpaquePointer())

    actual fun invokeArgs(
        instance: RawComPtr,
        slot: Int,
        arg0: RawAddress,
    ): Int =
        nativeInvokeHResultPointer1(instance, slot, arg0.toOpaquePointer())

    internal actual fun invokeArgs(
        instance: RawComPtr,
        slot: Int,
        arg0: NativeScalarScratchFrame,
    ): Int =
        nativeInvokeHResultPointer1(instance, slot, arg0.storage.reinterpret<COpaque>())

    actual fun invokeArgs(
        instance: RawComPtr,
        slot: Int,
        arg0: RawComPtr,
    ): Int =
        nativeInvokeHResultPointer1(instance, slot, arg0.toOpaquePointer())

    actual fun invokeArgs(
        instance: RawComPtr,
        slot: Int,
        arg0: Int,
    ): Int =
        instance.vtableMethod<HResultInt32>(slot).invoke(instance.toOpaquePointer(), arg0)

    actual fun invokeArgs(
        instance: RawComPtr,
        slot: Int,
        arg0: UInt,
    ): Int =
        instance.vtableMethod<HResultUInt32>(slot).invoke(instance.toOpaquePointer(), arg0)

    actual fun invokeArgs(
        instance: RawComPtr,
        slot: Int,
        arg0: Long,
    ): Int =
        instance.vtableMethod<HResultInt64>(slot).invoke(instance.toOpaquePointer(), arg0)

    actual fun invokeArgs(
        instance: RawComPtr,
        slot: Int,
        arg0: RawAddress,
        arg1: RawAddress,
    ): Int =
        nativeInvokeHResultPointer2(instance, slot, arg0.toOpaquePointer(), arg1.toOpaquePointer())

    actual fun invokeArgs(
        instance: RawComPtr,
        slot: Int,
        arg0: RawComPtr,
        arg1: RawAddress,
    ): Int =
        nativeInvokeHResultPointer2(instance, slot, arg0.toOpaquePointer(), arg1.toOpaquePointer())

    internal actual fun invokeArgs(
        instance: RawComPtr,
        slot: Int,
        arg0: RawAddress,
        arg1: Int,
    ): Int = invokeHResultWords(instance, slot, arg0.value, arg1.toLong())

    actual fun invokeArgs(
        instance: RawComPtr,
        slot: Int,
        arg0: Int,
        arg1: RawAddress,
    ): Int =
        nativeInvokeHResultInt32Pointer2(instance, slot, arg0, arg1.toOpaquePointer())

    actual fun invokeArgs(
        instance: RawComPtr,
        slot: Int,
        arg0: Int,
        arg1: RawComPtr,
        arg2: RawAddress,
    ): Int =
        invokeHResultWords(instance, slot, arg0.toLong(), arg1.value, arg2.value)

    actual fun invokeArgs(
        instance: RawComPtr,
        slot: Int,
        arg0: UInt,
        arg1: RawAddress,
    ): Int =
        nativeInvokeHResultUInt32Pointer2(instance, slot, arg0, arg1.toOpaquePointer())

    actual fun invokeArgs(
        instance: RawComPtr,
        slot: Int,
        arg0: Int,
        arg1: Int,
    ): Int =
        invokeHResultWords(instance, slot, arg0.toLong(), arg1.toLong())

    actual fun invokeArgs(
        instance: RawComPtr,
        slot: Int,
        arg0: RawAddress,
        arg1: RawAddress,
        arg2: RawAddress,
    ): Int =
        invokeHResultWords(instance, slot, arg0.value, arg1.value, arg2.value)

    actual fun invokeArgs(
        instance: RawComPtr,
        slot: Int,
        arg0: Int,
        arg1: RawAddress,
        arg2: RawAddress,
    ): Int =
        invokeHResultWords(instance, slot, arg0.toLong(), arg1.value, arg2.value)

    actual fun invokeArgs(
        instance: RawComPtr,
        slot: Int,
        arg0: RawAddress,
        arg1: Int,
        arg2: RawAddress,
    ): Int =
        invokeHResultWords(instance, slot, arg0.value, arg1.toLong(), arg2.value)

    actual fun invokeArgs(
        instance: RawComPtr,
        slot: Int,
        arg0: UInt,
        arg1: RawAddress,
        arg2: RawAddress,
    ): Int =
        invokeHResultWords(instance, slot, arg0.toLong(), arg1.value, arg2.value)

    actual fun invokeArgs(
        instance: RawComPtr,
        slot: Int,
        arg0: Int,
        arg1: Int,
        arg2: RawAddress,
        arg3: RawAddress,
    ): Int =
        invokeHResultWords(instance, slot, arg0.toLong(), arg1.toLong(), arg2.value, arg3.value)

    actual fun invokeArgs(
        instance: RawComPtr,
        slot: Int,
        arg0: UInt,
        arg1: Int,
        arg2: RawAddress,
        arg3: RawAddress,
    ): Int =
        invokeHResultWords(instance, slot, arg0.toLong(), arg1.toLong(), arg2.value, arg3.value)

    actual fun invokeArgs(
        instance: RawComPtr,
        slot: Int,
        arg0: UInt,
        arg1: UInt,
        arg2: RawAddress,
        arg3: RawAddress,
    ): Int =
        invokeHResultWords(instance, slot, arg0.toLong(), arg1.toLong(), arg2.value, arg3.value)

    actual fun invokeArgs(
        instance: RawComPtr,
        slot: Int,
        arg0: RawAddress,
        arg1: RawAddress,
        arg2: Int,
        arg3: RawAddress,
    ): Int =
        invokeHResultWords(instance, slot, arg0.value, arg1.value, arg2.toLong(), arg3.value)

    actual fun invokeArgs(
        instance: RawComPtr,
        slot: Int,
        arg0: RawAddress,
        arg1: RawAddress,
        arg2: RawAddress,
        arg3: RawAddress,
    ): Int =
        invokeHResultWords(instance, slot, arg0.value, arg1.value, arg2.value, arg3.value)

    actual fun invokeArgs(
        instance: RawComPtr,
        slot: Int,
        arg0: RawAddress,
        arg1: RawAddress,
        arg2: RawAddress,
        arg3: Int,
        arg4: RawAddress,
    ): Int =
        invokeHResultWords(instance, slot, arg0.value, arg1.value, arg2.value, arg3.toLong(), arg4.value)

    actual fun invokeArgs(
        instance: RawComPtr,
        slot: Int,
        arg0: RawAddress,
        arg1: RawAddress,
        arg2: Int,
        arg3: RawAddress,
        arg4: Int,
        arg5: RawAddress,
    ): Int =
        invokeHResultWords(instance, slot, arg0.value, arg1.value, arg2.toLong(), arg3.value, arg4.toLong(), arg5.value)

    actual fun invokeArgs(
        instance: RawComPtr,
        slot: Int,
        arg0: RawAddress,
        arg1: RawAddress,
        arg2: RawAddress,
        arg3: Int,
        arg4: RawAddress,
        arg5: Int,
    ): Int =
        invokeHResultWords(instance, slot, arg0.value, arg1.value, arg2.value, arg3.toLong(), arg4.value, arg5.toLong())

    internal actual fun invokeGeneric(
        instance: RawComPtr,
        slot: Int,
        signature: ComMethodSignature,
        args: LongArray,
    ): Int {
        require(signature.resultKind == ComAbiValueKind.Int32) {
            "ComVtableInvoker currently supports HRESULT/int32 COM methods only."
        }
        require(args.size == signature.explicitParameterKinds.size) {
            "Argument word count ${args.size} must match COM signature arity ${signature.explicitParameterKinds.size}."
        }
        require(args.size <= maxHResultArgumentWordCount)
        var words = args
        val floatingPointKinds = classifyHResultRegisters(signature) { index, size ->
            if (words === args) words = args.copyOf()
            words[index] = readHResultStructWord(args[index], size)
        }
        if (floatingPointKinds == 0L) return invokeHResultWordArray(instance, slot, words)
        return invokeFloatingHResult(instance, slot, words, winRTCreateHResultRecipeThunk(words.size, floatingPointKinds))
    }

    internal actual fun createComMethodCallback(
        signature: ComMethodSignature,
        callback: (List<Any?>) -> Int,
    ): NativeCallbackHandle =
        NativeCallbackRegistry.register(
            parameterKinds = signature.callbackParameterKinds(),
            callback = callback,
            privateKinds = true,
        )

    internal actual fun createRawWordComMethodCallback(
        signature: ComMethodSignature,
        callback: ComRawWordCallback,
    ): NativeCallbackHandle =
        NativeCallbackRegistry.registerRaw(
            parameterKinds = signature.callbackParameterKinds(),
            callback = callback,
        )

    internal actual fun createRawInt32Callback(
        parameterKinds: List<ComAbiValueKind>,
        callback: (List<Any?>) -> Int,
    ): NativeCallbackHandle =
        NativeCallbackRegistry.register(parameterKinds, callback)
}

private object NativeCallbackRegistry {
    private val lock = PlatformLock()
    private val callbacks = ConcurrentCacheMap<Int, RegisteredNativeCallback>()
    private var nextId = 1

    fun register(
        parameterKinds: List<ComAbiValueKind>,
        callback: (List<Any?>) -> Int,
        privateKinds: Boolean = false,
    ): NativeCallbackHandle {
        require(parameterKinds.size in 1..maxCallbackWordCount) {
            "mingw COM callback ABI supports at most $maxCallbackWordCount raw words, got $parameterKinds."
        }
        val id = lock.withLock {
            nextId.also { nextId += 1 }
        }
        val trampoline = Win64ComCallbackTrampoline.allocate(
            callbackContext = id.toLong(),
            parameterKinds = parameterKinds,
            callbackAddress = Win64ComCallbackTrampoline.registeredCallbackAddress(),
            privateKinds = privateKinds,
        )
        callbacks[id] = RegisteredNativeCallback(parameterKinds, callback, privateKinds)
        return NativeCallbackHandle(
            pointer = trampoline.pointer,
            onClose = {
                callbacks.remove(id)
                trampoline.close()
            },
        )
    }

    fun registerRaw(
        parameterKinds: List<ComAbiValueKind>,
        callback: ComRawWordCallback,
    ): NativeCallbackHandle {
        require(parameterKinds.size in 1..maxCallbackWordCount) {
            "mingw COM callback ABI supports at most $maxCallbackWordCount raw words, got $parameterKinds."
        }
        require(parameterKinds.none { it is ComAbiValueKind.Struct }) {
            "Raw-word callbacks do not materialize by-value struct carriers: $parameterKinds."
        }
        val callbackReference = StableRef.create(callback)
        val trampoline = try {
            Win64ComCallbackTrampoline.allocate(
                callbackContext = callbackReference.asCPointer().rawValue.toLong(),
                parameterKinds = parameterKinds,
                callbackAddress = Win64ComCallbackTrampoline.directRawWordCallbackAddress(),
                privateKinds = true,
            )
        } catch (failure: Throwable) {
            callbackReference.dispose()
            throw failure
        }
        return NativeCallbackHandle(
            pointer = trampoline.pointer,
            onClose = {
                trampoline.close()
                callbackReference.dispose()
            },
        )
    }

    fun invokeRaw(
        id: Int,
        arg0: Long,
        arg1: Long,
        arg2: Long,
        arg3: Long,
        arg4: Long,
        arg5: Long,
        arg6: Long,
    ): Int {
        val registered = callbacks[id] ?: return KnownHResults.E_POINTER.value
        var storage: NativeScope? = null
        try {
            return registered.invoke(arg0) { index, kind ->
                val word = rawWordAt(index, arg0, arg1, arg2, arg3, arg4, arg5, arg6)
                directCallbackValue(kind, word) ?: run {
                    val scope = storage ?: PlatformAbi.confinedScope().also { storage = it }
                    materializeCallbackStruct(scope, (kind as ComAbiValueKind.Struct).layout, word)
                }
            }
        } catch (error: Throwable) {
            platformSetErrorInfo(error)
            return platformHResultFromThrowable(error).value
        } finally {
            storage?.close()
        }
    }

    private fun rawWordAt(
        index: Int,
        arg0: Long,
        arg1: Long,
        arg2: Long,
        arg3: Long,
        arg4: Long,
        arg5: Long,
        arg6: Long,
    ): Long = when (index) {
        0 -> arg0
        1 -> arg1
        2 -> arg2
        3 -> arg3
        4 -> arg4
        5 -> arg5
        6 -> arg6
        else -> error("Native callback word index $index exceeds the supported arity.")
    }

    // Even a null pointer has a RawAddress carrier. Only register structs require temporary storage.
    private fun directCallbackValue(kind: ComAbiValueKind, word: Long): Any? =
        when (kind) {
            ComAbiValueKind.Pointer -> RawAddress(word)
            ComAbiValueKind.Int8 -> word.toByte()
            ComAbiValueKind.Int16 -> word.toShort()
            ComAbiValueKind.Int32 -> word.toInt()
            ComAbiValueKind.Int64 -> word
            ComAbiValueKind.Float -> Float.fromBits(word.toInt())
            ComAbiValueKind.Double -> Double.fromBits(word)
            is ComAbiValueKind.Struct -> if (kind.layout.isWin64RegisterStruct()) null else RawAddress(word)
        }

    private fun materializeCallbackStruct(scope: NativeScope, layout: NativeAbiLayout, word: Long): RawAddress {
        val pointer = PlatformAbi.allocateBytes(scope, layout.byteSize, layout.byteAlignment)
        writeLittleEndianWord(pointer, layout.byteSize, word)
        return pointer
    }

    private fun writeLittleEndianWord(pointer: RawAddress, byteSize: Long, word: Long) {
        val bytes = pointer.toOpaquePointer()?.reinterpret<ByteVar>()
            ?: error("Cannot materialize a callback struct into a null native pointer.")
        repeat(byteSize.toInt()) { index ->
            bytes[index] = ((word ushr (index * 8)) and 0xFF).toByte()
        }
    }
}

// CsWinRT emits typed struct parameters (write_abi_parameter); its native call ABI
// handles this distinction. Keep the equivalent Kotlin/Native rule at this boundary:
// only 1, 2, 4 and 8 byte aggregates occupy an integer register directly.
private fun NativeAbiLayout.isWin64RegisterStruct(): Boolean =
    byteSize in 1L..8L && (byteSize and (byteSize - 1L)) == 0L

internal actual fun platformIndirectStructDelegateEntry(signature: ComMethodSignature): RawAddress {
    val kinds = signature.explicitParameterKinds
    if (signature.resultKind != ComAbiValueKind.Int32 || kinds.size != 2 ||
        kinds[0] != ComAbiValueKind.Pointer
    ) return RawAddress.Null
    val layout = (kinds[1] as? ComAbiValueKind.Struct)?.layout ?: return RawAddress.Null
    if (layout.isWin64RegisterStruct()) return RawAddress.Null
    // Invoke is the first custom IUnknown slot. Only its physical Win64 carriers are pointers.
    return platformManagedComPointerMethodEntry(0, ComMethodSignatures.HResult_Ptr_Ptr)
}

private class RegisteredNativeCallback(
    val parameterKinds: List<ComAbiValueKind>,
    val callback: (List<Any?>) -> Int,
    private val privateKinds: Boolean,
) {
    // Only COM signatures have a private copy. Raw lists retain their iterator semantics.
    inline fun invoke(firstWord: Long, crossinline read: (Int, ComAbiValueKind) -> Any): Int {
        if (!privateKinds) return callback(parameterKinds.mapIndexed(read))
        if (callback is ManagedComMethodCallback) {
            return callback.dispatch(RawAddress(firstWord), parameterKinds.size) { read(it, parameterKinds[it]) }
        }
        return callback(List(parameterKinds.size) { read(it, parameterKinds[it]) })
    }
}

private class Win64ComCallbackTrampoline private constructor(
    val pointer: RawAddress,
) : AutoCloseable {
    override fun close() {
        VirtualFree(pointer.toOpaquePointer(), 0u, MEM_RELEASE.toUInt())
    }

    companion object {
        fun allocate(
            callbackContext: Long,
            parameterKinds: List<ComAbiValueKind>,
            callbackAddress: Long,
            privateKinds: Boolean,
        ): Win64ComCallbackTrampoline {
            return Win64ComCallbackTrampoline(allocateWin64ExecutableCode(
                buildCode(callbackContext, parameterKinds, callbackAddress, privateKinds),
                "mingw COM callback trampoline",
            ))
        }

        private fun buildCode(
            callbackContext: Long,
            parameterKinds: List<ComAbiValueKind>,
            callbackAddress: Long,
            privateKinds: Boolean,
        ): ByteArray {
            // Windows x64 ABI only: ARM64 must provide its own trampoline in an ARM64 source set.
            val code = Win64CodeBuffer()
            val wordCount = parameterKinds.size
            // CsWinRT's typed unmanaged entry points receive floating arguments in XMMn.
            // Our generic word callback must copy those bits before shifting GPRs for context.
            // Keep take's size, get and iterator behavior for caller-supplied raw lists.
            val registers = if (privateKinds) parameterKinds else parameterKinds.take(4)
            val registerCount = if (privateKinds) minOf(4, wordCount) else registers.size
            for (position in 0 until registerCount) {
                val kind = registers[position]
                if (kind == ComAbiValueKind.Float || kind == ComAbiValueKind.Double) {
                    val destination = position.gprRegisterCode()
                    val rex = 0x40 or (if (kind == ComAbiValueKind.Double) 0x08 else 0) or
                        (if (destination >= 8) 0x01 else 0)
                    code.emit(0x66, rex, 0x0F, 0x7E, 0xC0 or (position shl 3) or (destination and 7))
                }
            }
            val stackSize = 0x68
            code.emit(0x48, 0x83, 0xEC, stackSize)

            if (wordCount > 3) {
                code.emit(0x4C, 0x89, 0x4C, 0x24, 0x20)
            } else {
                code.emitZeroStackWord(0x20)
            }
            for (wordIndex in 4 until maxCallbackWordCount) {
                val destination = 0x20 + (wordIndex - 3) * 8
                if (wordCount > wordIndex) {
                    val source = stackSize + 0x28 + (wordIndex - 4) * 8
                    code.emit(0x48, 0x8B, 0x84, 0x24)
                    code.emitInt32(source)
                    code.emit(0x48, 0x89, 0x44, 0x24, destination)
                } else {
                    code.emitZeroStackWord(destination)
                }
            }

            code.emit(0x4D, 0x89, 0xC1)
            code.emit(0x49, 0x89, 0xD0)
            code.emit(0x48, 0x89, 0xCA)
            code.emit(0x48, 0xB9)
            code.emitInt64(callbackContext)
            code.emit(0x48, 0xB8)
            code.emitInt64(callbackAddress)
            code.emit(0xFF, 0xD0)
            code.emit(0x48, 0x83, 0xC4, stackSize)
            code.emit(0xC3)
            return code.toByteArray()
        }

        fun registeredCallbackAddress(): Long =
            staticCFunction(::invokeNativeCallbackRaw).rawValue.toLong()

        fun directRawWordCallbackAddress(): Long =
            staticCFunction(::invokeDirectRawWordCallback).rawValue.toLong()
    }
}

private const val maxCallbackWordCount = 7

@PublishedApi
internal inline fun nativeInvokeHResultPointer1(
    instance: RawComPtr,
    slot: Int,
    arg0: COpaquePointer?,
): Int {
    val function = nativeVtableEntryWord(instance, slot)
        .toNativeCPointer<CFunction<(COpaquePointer?, COpaquePointer?) -> Int>>()!!
    return function.invoke(instance.value.toNativeCPointer<COpaque>(), arg0)
}

@PublishedApi
internal actual inline fun winRTDirectInvokeHResultAddress(
    instance: RawComPtr,
    slot: Int,
    arg0: RawAddress,
): Int = nativeInvokeHResultPointer1(instance, slot, winRTDirectRawAddressToOpaquePointer(arg0))

@PublishedApi
internal actual inline fun winRTDirectInvokeHResultAddressAddress(
    instance: RawComPtr,
    slot: Int,
    arg0: RawAddress,
    arg1: RawAddress,
): Int = nativeInvokeHResultPointer2(
    instance,
    slot,
    winRTDirectRawAddressToOpaquePointer(arg0),
    winRTDirectRawAddressToOpaquePointer(arg1),
)

@PublishedApi
internal actual inline fun winRTDirectInvokeHResultUInt32Address(
    instance: RawComPtr,
    slot: Int,
    arg0: UInt,
    arg1: RawAddress,
): Int = nativeInvokeHResultUInt32Pointer2(
    instance,
    slot,
    arg0,
    winRTDirectRawAddressToOpaquePointer(arg1),
)

@PublishedApi
internal actual inline fun winRTDirectInvokeHResultInt32Address(
    instance: RawComPtr,
    slot: Int,
    arg0: Int,
    arg1: RawAddress,
): Int = nativeInvokeHResultInt32Pointer2(
    instance,
    slot,
    arg0,
    winRTDirectRawAddressToOpaquePointer(arg1),
)

// Decode failures inside the lease, before a possible final Release can replace the error info.
private inline fun <R> ComPtr.withStringEntry(
    slot: Int, value: String, invoke: (ULong, ULong, ULong, UInt) -> R,
): R = withCallPointer { instance ->
    val entry = nativeVtableEntryWord(instance, slot)
    val length = value.length
    val pinned = winRTPinStringSpan(value, length)
    try {
        invoke(
            instance.value.toULong(), entry.toULong(),
            winRTStringAddress(pinned, length).value.toULong(), length.toUInt(),
        )
    } finally {
        winRTKeepAlive(pinned)
    }
}

internal actual fun ComPtr.hasStringMapKey(key: String): Boolean =
    withStringEntry(WinRTCollectionSlots.MapHasKey, key) { instance, entry, chars, length ->
        val answer = kotlin_winrt_hstring_map_has_key(instance, entry, chars, length)
        if (answer < 0) WinRTPlatformApi.checkSucceededRaw(answer)
        answer != 0
    }

internal actual fun ComPtr.projectedStringIndexOf(value: String, slot: Int, operation: String): Int =
    withStringEntry(slot, value) { instance, entry, chars, length ->
        val result = kotlin_winrt_hstring_vector_index_of(instance, entry, chars, length)
        if (result < 0) WinRTPlatformApi.checkSucceededRaw(result.toInt())
        if (result == 0L) -1 else (result - 1L).toUInt().toIntChecked(operation)
    }

internal actual fun <V> stringMapLookup(
    reference: WinRTCollectionReferenceBase,
    values: WinRTReferenceValueAdapter<V>,
): (String) -> V? {
    val owner = reference.comPtr
    val expected = if (values.supportsPreviousRuntimeClass) selectPreviousMapType(values) else null
    return { key -> projectTypedStringMapResult(owner, key, values, expected) }
}

// Projections compiled against the original pair of published helpers pass
// the packed result on to projectStringMapResult. New callers supply the value
// adapter before the call so a failed disconnect can release the result.
@PublishedApi
@Suppress("NOTHING_TO_INLINE")
internal inline fun readStringMapResult(owner: ComPtr, key: String): Vector128 =
    owner.withReservedCallPointer { lookupStringMapWords(it, key) }

@PublishedApi
@Suppress("NOTHING_TO_INLINE")
internal inline fun lookupStringMapWords(instance: RawComPtr, key: String): Vector128 {
    val length = key.length
    val pinned = key.toNativePinnable()
    return try {
        kotlin_winrt_hstring_map_try_lookup(
            instance.value.toULong(), WinRTCollectionSlots.MapHasKey, WinRTCollectionSlots.MapLookup,
            winRTStringAddress(pinned, length).value.toULong(), length.toUInt(),
        )
    } finally {
        winRTKeepAlive(pinned)
    }
}

@PublishedApi
internal inline fun <T> readProjectedStringMap(
    owner: ComPtr, key: String, values: WinRTReferenceValueAdapter<*>, project: (RawAddress) -> T,
): T? {
    // Split the two words immediately. Capturing a mutable Vector128 boxes it.
    var value = 0L
    val found = owner.tryReadMapValue(values, { RawAddress(value) }) { instance ->
        val result = lookupStringMapWords(instance, key)
        value = result.getLongAt(0)
        result.getLongAt(1)
    }
    return if (found) project(RawAddress(value)) else null
}

// Bind only final fields of our own projections. A string reference lookup
// already captures these references at construction. No ABI calls, pointer
// resolution, ownership changes or value projection take place here.
@PublishedApi
internal fun selectWinRTMapValues(map: Any?): WinRTReferenceValueAdapter<*>? = when (map) {
    is WinRTDictionaryProjection.FromAbiHelper<*, *> -> map.previousStringMapValues
    is WinRTReadOnlyDictionaryProjection.FromAbiHelper<*, *> -> map.previousStringMapValues
    else -> null
}

@PublishedApi
internal fun selectWinRTMapOwner(map: Any?, values: WinRTReferenceValueAdapter<*>?): ComPtr? =
    if (values == null) null else (map as IWinRTObject).nativeObject.comPtr

// Select the same generated class as projectOwnedAbi. Never retain a result
// or consume the ABI pointer twice if the primary cache misses.
@PublishedApi
@Suppress("NOTHING_TO_INLINE")
internal inline fun <K, V> readTypedWinRTMap(
    map: Map<K, V>,
    key: K,
    values: WinRTReferenceValueAdapter<*>?,
    owner: ComPtr?,
    expected: kotlin.reflect.KClass<*>?,
): V? {
    if (values == null || owner == null || key !is String) return map[key]
    return projectTypedStringMapResult(owner, key, values, expected)
}

@PublishedApi
@Suppress("NOTHING_TO_INLINE")
internal inline fun <V> projectStringMapResult(
    result: Vector128,
    values: WinRTReferenceValueAdapter<*>,
    expected: kotlin.reflect.KClass<*>?,
): V? = projectMapLookupResult(result.getLongAt(1), { RawAddress(result.getLongAt(0)) }) { pointer ->
    values.projectStringMapValue<V>(pointer, expected)
}

@PublishedApi
@Suppress("NOTHING_TO_INLINE")
internal inline fun <V> projectTypedStringMapResult(
    owner: ComPtr,
    key: String,
    values: WinRTReferenceValueAdapter<*>,
    expected: kotlin.reflect.KClass<*>?,
): V? = readProjectedStringMap(owner, key, values) { pointer ->
    values.projectStringMapValue<V>(pointer, expected)
}

@PublishedApi
@Suppress("NOTHING_TO_INLINE", "UNCHECKED_CAST")
internal inline fun <V> WinRTReferenceValueAdapter<*>.projectStringMapValue(
    pointer: RawAddress, expected: kotlin.reflect.KClass<*>?,
): V? =
    if (expected == null) projectOwnedAbi(pointer) as V?
    else (ComWrappersSupport.tryConsumeCachedRcwForOwnedRuntimeClass(pointer, expected)
        ?: projectMapCacheMiss(this, pointer)) as V?

@PublishedApi
internal fun projectMapCacheMiss(values: WinRTReferenceValueAdapter<*>, pointer: RawAddress): Any? =
    values.projectAfterMapCacheMiss(pointer)

// Only a generated adapter with the compiler's own class implementation
// has a side-effect-free type test. A supplied KClass can reenter or throw.
@PublishedApi
internal fun selectPreviousMapType(values: WinRTReferenceValueAdapter<*>?): kotlin.reflect.KClass<*>? {
    val type = values?.let(WinRTReferenceValueAdapters::generatedMapValueType) ?: return null
    return if (type::class == (Any::class)::class) type else null
}

@PublishedApi
internal fun WinRTMapResultWitness.startSelectedRead(): Boolean {
    if (inUse) return false
    inUse = true
    return true
}

@PublishedApi
internal fun WinRTMapResultWitness.finishSelectedRead(projected: Boolean) {
    if (!projected) entry = null
    inUse = false
}

@PublishedApi
internal fun WinRTMapResultWitness.matchesPreviousResult(pointer: RawAddress, previous: WinRTObjectBase<*>): Boolean {
    val prior = entry ?: return false
    return prior.key == PlatformAbi.pointerKey(pointer) && prior.getHotValueWithPrevious(previous) != null &&
        isLiveRuntimeClassRcwCandidate(previous)
}

@PublishedApi
internal fun WinRTMapResultWitness.projectSelectedResult(
    values: WinRTReferenceValueAdapter<*>, pointer: RawAddress, previous: Any?,
): Any? {
    val prior = entry
    entry = null
    return values.projectOwnedAbiWithPrevious(pointer, previous, prior, this)
}

@PublishedApi
@Suppress("NOTHING_TO_INLINE", "UNCHECKED_CAST")
internal inline fun <K, V> readSelectedMapWithPrevious(
    map: Map<K, V>,
    key: K,
    previous: V?,
    witness: WinRTMapResultWitness,
    values: WinRTReferenceValueAdapter<*>?,
    owner: ComPtr?,
    expected: kotlin.reflect.KClass<*>?,
): V? {
    if (values == null || owner == null || expected == null || key !is String || !witness.startSelectedRead()) {
        return readWinRTMapWithPrevious(map, key, previous, witness)
    }
    var projected = false
    try {
        return readProjectedStringMap(owner, key, values) { pointer ->
            // Only the preceding successful projection can populate this
            // caller's slot. Check for retirement after both reentrant calls.
            if (previous is WinRTObjectBase<*> && !PlatformAbi.isNull(pointer) &&
                ComWrappersSupport.withProjectionFailureCleanup(pointer) {
                    witness.matchesPreviousResult(pointer, previous) && expected.isInstance(previous)
                }
            ) {
                WinRTPlatformApi.releaseRaw(pointer)
                projected = true
                previous
            } else {
                witness.projectSelectedResult(values, pointer, previous).also { projected = true }
            }
        } as V?
    } finally {
        witness.finishSelectedRead(projected)
    }
}

@PublishedApi
@Suppress("UNCHECKED_CAST")
internal actual fun <K, V> readWinRTMapWithPrevious(
    map: Map<K, V>, key: K, previous: V?, witness: WinRTMapResultWitness,
): V? {
    if (witness.inUse) return map[key]
    val priorEntry = witness.entry
    witness.entry = null
    witness.inUse = true
    try {
        if (key !is String) return map[key]
        val values = when (map) {
            is WinRTDictionaryProjection.FromAbiHelper<*, *> -> map.previousStringMapValues
            is WinRTReadOnlyDictionaryProjection.FromAbiHelper<*, *> -> map.previousStringMapValues
            else -> null
        } ?: return map[key]
        return readProjectedStringMap((map as IWinRTObject).nativeObject.comPtr, key, values) { pointer ->
            values.projectOwnedAbiWithPrevious(pointer, previous, priorEntry, witness)
        } as V?
    } finally {
        witness.inUse = false
    }
}

internal actual fun invokeMapTryLookup(
    instance: RawComPtr, hasKeySlot: Int, lookupSlot: Int, key: RawAddress, resultOut: RawAddress,
): Long = kotlin_winrt_map_try_lookup(
    instance.value.toULong(), hasKeySlot, lookupSlot, key.value.toULong(), resultOut.value.toULong(),
).toLong()

internal actual inline fun <R> winRTDirectInvokeHStringPointerResult(
    instance: RawComPtr,
    slot: Int,
    value: String,
    crossinline consume: (hResult: Int, result: RawAddress) -> R,
): R {
    val length = winRTStringLength(value)
    val pinnedValue = winRTPinRecipeString(value, length)
    return try {
        val result = WinRTHStringPointerResultThunk.function.invoke(
            instance.value,
            slot.toLong(),
            winRTStringAddress(pinnedValue, length).value,
            length.toLong(),
        )
        consume(result.getIntAt(2), RawAddress(result.getLongAt(0)))
    } finally {
        winRTKeepAlive(pinnedValue)
    }
}

internal typealias HStringPointerResultRecipeThunk =
    CFunction<(Long, Long, Long, Long) -> Vector128>

internal object WinRTHStringPointerResultThunk {
    val function: CPointer<HStringPointerResultRecipeThunk> =
        winRTCreateWideScalarResultRecipeThunk(inputCount = 1, floatingPointKinds = 3L)
            .value
            .toCPointer<HStringPointerResultRecipeThunk>()
            ?: error("mingw HSTRING pointer-result recipe thunk is null.")
}

@PublishedApi
internal actual fun winRTCreateHResultRecipeThunk(
    inputCount: Int,
    floatingPointKinds: Long,
): RawAddress = Win64ComRecipeThunkCache.getOrCreate(
    transport = Win64ComRecipeThunkTransport.HRESULT,
    inputCount = inputCount,
    floatingPointKinds = floatingPointKinds,
)

@PublishedApi
internal actual fun winRTCreatePackedScalarResultRecipeThunk(
    inputCount: Int,
    floatingPointKinds: Long,
): RawAddress = Win64ComRecipeThunkCache.getOrCreate(
    transport = Win64ComRecipeThunkTransport.PACKED_SCALAR_RESULT,
    inputCount = inputCount,
    floatingPointKinds = floatingPointKinds,
)

@PublishedApi
internal actual fun winRTCreateScalarResultRecipeThunk(
    inputCount: Int,
    floatingPointKinds: Long,
): RawAddress = Win64ComRecipeThunkCache.getOrCreate(
    transport = Win64ComRecipeThunkTransport.SCALAR_RESULT_RECORD,
    inputCount = inputCount,
    floatingPointKinds = floatingPointKinds,
)

@PublishedApi
@Suppress("NOTHING_TO_INLINE")
internal inline fun winRTWideResultNoArgs(instance: RawComPtr, slot: Int): Vector128 =
    kotlin_winrt_wide_result_no_args(instance.value.toULong(), slot)

@PublishedApi
@Suppress("NOTHING_TO_INLINE")
internal inline fun winRTPackedResultNoArgs(instance: RawComPtr, slot: Int): Long =
    kotlin_winrt_packed_result_no_args(instance.value.toULong(), slot).toLong()

@PublishedApi
internal actual fun winRTCreateWideScalarResultRecipeThunk(
    inputCount: Int,
    floatingPointKinds: Long,
): RawAddress = Win64ComRecipeThunkCache.getOrCreate(
    transport = Win64ComRecipeThunkTransport.WIDE_SCALAR_RESULT,
    inputCount = inputCount,
    floatingPointKinds = floatingPointKinds,
)

@PublishedApi
internal actual fun winRTCreateReferenceScalarResultRecipeThunk(
    inputCount: Int,
    floatingPointKinds: Long,
): RawAddress = Win64ComRecipeThunkCache.getOrCreate(
    transport = Win64ComRecipeThunkTransport.REFERENCE_SCALAR_RESULT,
    inputCount = inputCount,
    floatingPointKinds = floatingPointKinds,
)

@PublishedApi
internal actual fun winRTScalarResultRecord(): RawAddress {
    val index = Win64ComScalarResultRecords.index
    val current = winRTFlsGetValue(index)
    return if (current != 0L) RawAddress(current) else createWinRTScalarResultRecord(index)
}

@GCUnsafeCall("FlsGetValue")
private external fun winRTFlsGetValue(index: UInt): Long

private fun createWinRTScalarResultRecord(index: UInt): RawAddress {
    val storage = malloc((2 * Long.SIZE_BYTES).toULong())
        ?: throw OutOfMemoryError("Unable to allocate a mingw COM scalar-result record.")
    if (FlsSetValue(index, storage) == 0) {
        free(storage)
        error("FlsSetValue failed for a mingw COM scalar-result record.")
    }
    return RawAddress(storage.rawValue.toLong())
}

@PublishedApi
internal actual inline fun winRTScalarResultHResult(record: RawAddress): Int =
    checkNotNull(record.value.toCPointer<IntVar>()).pointed.value

@PublishedApi
internal actual inline fun winRTScalarResultValue(record: RawAddress): RawAddress =
    RawAddress(record.value + Long.SIZE_BYTES)

@PublishedApi
internal inline fun nativeInvokeHResultUInt32Pointer2(
    instance: RawComPtr,
    slot: Int,
    arg0: UInt,
    arg1: COpaquePointer?,
): Int {
    val function = nativeVtableEntryWord(instance, slot)
        .toNativeCPointer<CFunction<(COpaquePointer?, UInt, COpaquePointer?) -> Int>>()!!
    return function.invoke(instance.value.toNativeCPointer<COpaque>(), arg0, arg1)
}

@PublishedApi
internal inline fun nativeInvokeHResultInt32Pointer2(
    instance: RawComPtr,
    slot: Int,
    arg0: Int,
    arg1: COpaquePointer?,
): Int {
    val function = nativeVtableEntryWord(instance, slot)
        .toNativeCPointer<CFunction<(COpaquePointer?, Int, COpaquePointer?) -> Int>>()!!
    return function.invoke(instance.value.toNativeCPointer<COpaque>(), arg0, arg1)
}

@PublishedApi
internal inline fun nativeInvokeHResultPointer2(
    instance: RawComPtr,
    slot: Int,
    arg0: COpaquePointer?,
    arg1: COpaquePointer?,
): Int {
    val function = nativeVtableEntryWord(instance, slot)
        .toNativeCPointer<CFunction<(COpaquePointer?, COpaquePointer?, COpaquePointer?) -> Int>>()!!
    return function.invoke(instance.value.toNativeCPointer<COpaque>(), arg0, arg1)
}

// Keep exception construction out of the GC frames of inlined vtable calls.
@PublishedApi
@kotlin.native.NoInline
internal fun nativeNullComObjectPointer(): Nothing =
    error("Cannot call a null COM object pointer.")

@PublishedApi
@kotlin.native.NoInline
internal fun nativeNullComVtable(): Nothing =
    error("COM object has a null vtable.")

@PublishedApi
@kotlin.native.NoInline
internal fun nativeNullComVtableSlot(slot: Int): Nothing =
    error("COM vtable slot $slot is null.")

private fun invokeNativeCallbackRaw(
    callbackId: Int,
    arg0: Long,
    arg1: Long,
    arg2: Long,
    arg3: Long,
    arg4: Long,
    arg5: Long,
    arg6: Long,
): Int =
    NativeCallbackRegistry.invokeRaw(callbackId, arg0, arg1, arg2, arg3, arg4, arg5, arg6)

private fun invokeDirectRawWordCallback(
    callbackContext: Long,
    arg0: Long,
    arg1: Long,
    arg2: Long,
    arg3: Long,
    arg4: Long,
    arg5: Long,
    arg6: Long,
): Int =
    try {
        val callback = callbackContext
            .toCPointer<COpaque>()
            ?.asStableRef<ComRawWordCallback>()
            ?.get()
            ?: return KnownHResults.E_POINTER.value
        callback.invoke(arg0, arg1, arg2, arg3, arg4, arg5, arg6)
    } catch (error: Throwable) {
        platformSetErrorInfo(error)
        platformHResultFromThrowable(error).value
    }

private class Win64CodeBuffer {
    // The longest callback fits in 84 bytes plus four five-byte XMM moves. Recipes can grow.
    private var bytes = ByteArray(104)
    var size = 0
        private set
    val lastIndex: Int get() = size - 1

    fun add(value: Byte) {
        if (size == bytes.size) bytes = bytes.copyOf(size * 2)
        bytes[size++] = value
    }

    // Avoid a vararg array for every callback emit. Longer recipes use the vararg extension.
    fun emit(a: Int) = add(a.toByte())

    fun emit(a: Int, b: Int) {
        emit(a)
        emit(b)
    }

    fun emit(a: Int, b: Int, c: Int) {
        emit(a, b)
        emit(c)
    }

    fun emit(a: Int, b: Int, c: Int, d: Int) {
        emit(a, b)
        emit(c, d)
    }

    fun emit(a: Int, b: Int, c: Int, d: Int, e: Int) {
        emit(a, b, c)
        emit(d, e)
    }

    operator fun set(index: Int, value: Byte) {
        if (index !in 0 until size) throw IndexOutOfBoundsException()
        bytes[index] = value
    }

    fun toByteArray(): ByteArray = bytes.copyOf(size)
}

private fun Win64CodeBuffer.emit(vararg values: Int) {
    values.forEach { value -> add(value.toByte()) }
}

private fun Win64CodeBuffer.emitInt32(value: Int) {
    repeat(Int.SIZE_BYTES) { shift -> add((value ushr (shift * Byte.SIZE_BITS)).toByte()) }
}

private fun Win64CodeBuffer.emitInt64(value: Long) {
    repeat(Long.SIZE_BYTES) { shift -> add((value ushr (shift * Byte.SIZE_BITS)).toByte()) }
}

private fun Win64CodeBuffer.emitZeroStackWord(stackOffset: Int) {
    emit(0x48, 0x31, 0xC0)
    emit(0x48, 0x89, 0x44, 0x24, stackOffset)
}

private typealias PointerResult0 = CFunction<(COpaquePointer?) -> COpaquePointer?>
private typealias HResult0 = CFunction<(COpaquePointer?) -> Int>
private typealias HResultPointer1 = CFunction<(COpaquePointer?, COpaquePointer?) -> Int>
private typealias HResultPointer2 = CFunction<(COpaquePointer?, COpaquePointer?, COpaquePointer?) -> Int>
private typealias HResultInt32 = CFunction<(COpaquePointer?, Int) -> Int>
private typealias HResultUInt32 = CFunction<(COpaquePointer?, UInt) -> Int>
private typealias HResultInt64 = CFunction<(COpaquePointer?, Long) -> Int>

// Win64 passes integer, pointer and register-sized struct words in the same ABI slots.
// Call the vtable directly; floating-point arguments use the separate typed recipe path.
private fun invokeHResultWords(
    instance: RawComPtr, slot: Int,
    arg0: Long, arg1: Long,
): Int = instance.vtableMethod<CFunction<(Long, Long, Long) -> Int>>(slot)
    .invoke(instance.value, arg0, arg1)

private fun invokeHResultWords(
    instance: RawComPtr, slot: Int,
    arg0: Long, arg1: Long, arg2: Long,
): Int = instance.vtableMethod<CFunction<(Long, Long, Long, Long) -> Int>>(slot)
    .invoke(instance.value, arg0, arg1, arg2)

private fun invokeHResultWords(
    instance: RawComPtr, slot: Int,
    arg0: Long, arg1: Long, arg2: Long, arg3: Long,
): Int = instance.vtableMethod<CFunction<(Long, Long, Long, Long, Long) -> Int>>(slot)
    .invoke(instance.value, arg0, arg1, arg2, arg3)

private fun invokeHResultWords(
    instance: RawComPtr, slot: Int,
    arg0: Long, arg1: Long, arg2: Long, arg3: Long, arg4: Long,
): Int = instance.vtableMethod<CFunction<(Long, Long, Long, Long, Long, Long) -> Int>>(slot)
    .invoke(instance.value, arg0, arg1, arg2, arg3, arg4)

private fun invokeHResultWords(
    instance: RawComPtr, slot: Int,
    arg0: Long, arg1: Long, arg2: Long, arg3: Long, arg4: Long, arg5: Long,
): Int = instance.vtableMethod<CFunction<(Long, Long, Long, Long, Long, Long, Long) -> Int>>(slot)
    .invoke(instance.value, arg0, arg1, arg2, arg3, arg4, arg5)

private inline fun classifyHResultRegisters(signature: ComMethodSignature, registerStruct: (Int, Long) -> Unit): Long {
    var floating = 0L
    for (index in signature.explicitParameterKinds.indices) {
        when (val kind = signature.explicitParameterKinds[index]) {
            ComAbiValueKind.Float -> floating = floating or (1L shl (index * 2))
            ComAbiValueKind.Double -> floating = floating or (2L shl (index * 2))
            is ComAbiValueKind.Struct -> if (kind.layout.isWin64RegisterStruct()) registerStruct(index, kind.layout.byteSize)
            else -> Unit
        }
    }
    return floating
}

private fun readHResultStructWord(word: Long, size: Long): Long {
    val address = RawAddress(word)
    return when (size) {
        1L -> PlatformAbi.readInt8(address).toLong()
        2L -> PlatformAbi.readInt16(address).toLong()
        4L -> PlatformAbi.readInt32(address).toLong()
        8L -> PlatformAbi.readInt64(address)
        else -> error("Invalid Win64 register struct size")
    }
}

private fun invokeFloatingHResult(instance: RawComPtr, slot: Int, words: LongArray, address: RawAddress): Int {
    val thunk = address.value.toCPointer<CFunction<(Long, Long, Long, Long, Long, Long, Long, Long) -> Int>>()!!
    return thunk(instance.value, slot.toLong(), words.getOrElse(0) { 0L }, words.getOrElse(1) { 0L },
        words.getOrElse(2) { 0L }, words.getOrElse(3) { 0L }, words.getOrElse(4) { 0L }, words.getOrElse(5) { 0L })
}

private val integerHResultCall = PreparedComMethodCall(::invokeHResultWordArray)

internal actual fun prepareComMethodCall(signature: ComMethodSignature): PreparedComMethodCall {
    val count = signature.explicitParameterKinds.size
    if (count > maxHResultArgumentWordCount || signature.resultKind != ComAbiValueKind.Int32) {
        // A descriptor can also be used exclusively for inbound calls.
        return PreparedComMethodCall { instance, slot, words -> ComVtableInvoker.invokeGeneric(instance, slot, signature, words) }
    }
    var widths: ByteArray? = null
    val floating = classifyHResultRegisters(signature) { index, size ->
        val sizes = widths ?: ByteArray(count).also { widths = it }
        sizes[index] = size.toByte()
    }
    val sizes = widths
    if (sizes == null && floating == 0L) return integerHResultCall
    // Resolve executable code only if a caller actually invokes this outgoing floating-point signature.
    val thunk = if (floating == 0L) null else lazy(LazyThreadSafetyMode.PUBLICATION) {
        winRTCreateHResultRecipeThunk(count, floating)
    }
    return PreparedComMethodCall { instance, slot, words ->
        if (sizes != null) for (index in sizes.indices) {
            val size = sizes[index].toLong()
            if (size != 0L) words[index] = readHResultStructWord(words[index], size)
        }
        if (thunk == null) invokeHResultWordArray(instance, slot, words)
        else invokeFloatingHResult(instance, slot, words, thunk.value)
    }
}

private fun invokeHResultWordArray(instance: RawComPtr, slot: Int, args: LongArray): Int =
    when (args.size) {
        0 -> ComVtableInvoker.invoke(instance, slot)
        1 -> ComVtableInvoker.invokeArgs(instance, slot, args[0])
        2 -> invokeHResultWords(instance, slot, args[0], args[1])
        3 -> invokeHResultWords(instance, slot, args[0], args[1], args[2])
        4 -> invokeHResultWords(instance, slot, args[0], args[1], args[2], args[3])
        5 -> invokeHResultWords(instance, slot, args[0], args[1], args[2], args[3], args[4])
        6 -> invokeHResultWords(instance, slot, args[0], args[1], args[2], args[3], args[4], args[5])
        else -> error("mingw COM HRESULT ABI supports at most $maxHResultArgumentWordCount explicit words, got ${args.size}.")
    }

private const val maxHResultArgumentWordCount = 6

private const val maxRecipeThunkInputCount = 20

private enum class Win64ComRecipeThunkTransport {
    HRESULT,
    PACKED_SCALAR_RESULT,
    SCALAR_RESULT_RECORD,
    WIDE_SCALAR_RESULT,
    REFERENCE_SCALAR_RESULT,
}

private enum class Win64ComRecipeFloatingPointKind(
    val bits: Int,
) {
    INTEGER_OR_ADDRESS(0),
    FLOAT32(1),
    FLOAT64(2),
    HSTRING(3),
}

private data class Win64ComRecipeThunkKey(
    val transport: Win64ComRecipeThunkTransport,
    val inputCount: Int,
    val floatingPointKinds: Long,
)

private data class Win64ComRecipeThunkEntry(
    val key: Win64ComRecipeThunkKey,
    val address: RawAddress,
)

@OptIn(ExperimentalAtomicApi::class)
private object Win64ComRecipeThunkCache {
    private val entries = AtomicReference<List<Win64ComRecipeThunkEntry>>(emptyList())

    fun getOrCreate(
        transport: Win64ComRecipeThunkTransport,
        inputCount: Int,
        floatingPointKinds: Long,
    ): RawAddress {
        val kinds = decodeFloatingPointKinds(inputCount, floatingPointKinds)
        val key = Win64ComRecipeThunkKey(transport, inputCount, floatingPointKinds)
        while (true) {
            val current = entries.load()
            current.firstOrNull { entry -> entry.key == key }?.let { entry -> return entry.address }

            val allocated = allocateWin64ExecutableCode(
                code = buildCode(transport, kinds),
                description = "a mingw COM recipe thunk",
            )
            val updated = current + Win64ComRecipeThunkEntry(key, allocated)
            if (entries.compareAndSet(current, updated)) return allocated

            VirtualFree(allocated.toOpaquePointer(), 0u, MEM_RELEASE.toUInt())
        }
    }

    private fun rawWordAt(
        index: Int,
        arg0: Long,
        arg1: Long,
        arg2: Long,
        arg3: Long,
        arg4: Long,
        arg5: Long,
        arg6: Long,
    ): Long = when (index) {
        0 -> arg0
        1 -> arg1
        2 -> arg2
        3 -> arg3
        4 -> arg4
        5 -> arg5
        6 -> arg6
        else -> error("Native callback word index $index exceeds the supported arity.")
    }

    private fun decodeFloatingPointKinds(
        inputCount: Int,
        encoded: Long,
    ): List<Win64ComRecipeFloatingPointKind> {
        require(inputCount in 0..maxRecipeThunkInputCount) {
            "mingw COM recipe thunks support at most $maxRecipeThunkInputCount input carriers, got $inputCount."
        }
        val usedBitCount = inputCount * 2
        val usedMask = if (usedBitCount == 0) 0L else (1L shl usedBitCount) - 1L
        require(encoded and usedMask.inv() == 0L) {
            "mingw COM recipe thunk has floating-point bits outside its $inputCount input carriers."
        }
        return List(inputCount) { index ->
            val bits = ((encoded ushr (index * 2)) and 0x3L).toInt()
            Win64ComRecipeFloatingPointKind.entries.singleOrNull { kind -> kind.bits == bits }
                ?: error("mingw COM recipe thunk input $index has invalid floating-point kind $bits.")
        }
    }

    private fun buildCode(
        transport: Win64ComRecipeThunkTransport,
        kinds: List<Win64ComRecipeFloatingPointKind>,
    ): ByteArray = when (transport) {
        Win64ComRecipeThunkTransport.HRESULT -> buildHResultCode(kinds)
        Win64ComRecipeThunkTransport.PACKED_SCALAR_RESULT -> buildPackedScalarResultCode(kinds)
        Win64ComRecipeThunkTransport.SCALAR_RESULT_RECORD -> buildScalarResultRecordCode(kinds)
        Win64ComRecipeThunkTransport.WIDE_SCALAR_RESULT -> buildWideScalarResultCode(kinds)
        Win64ComRecipeThunkTransport.REFERENCE_SCALAR_RESULT -> buildWideScalarResultCode(kinds, consumeReference = true)
    }

    private fun buildHResultCode(kinds: List<Win64ComRecipeFloatingPointKind>): ByteArray {
        if (Win64ComRecipeFloatingPointKind.HSTRING !in kinds) {
            val code = Win64CodeBuffer()
            code.emitLoadVtableEntryFromInstanceAndSlot()
            kinds.forEachIndexed { index, kind ->
                code.emitTailRecipeArgument(index, kind)
            }
            code.emit(0xFF, 0xE0) // jmp rax
            return code.toByteArray()
        }

        val targetArgumentCount = kinds.size + 1
        val headerStart = outgoingStackEnd(targetArgumentCount)
        val singleString = kinds.size == 1
        val stringStorage = if (singleString) recipeHStringHeaderSizeBytes + singleStringBufferUnits * Char.SIZE_BYTES
            else kinds.hStringCount() * recipeHStringFrameSizeBytes
        val frameSize = alignedCallFrameSize(headerStart + stringStorage)
        val code = Win64CodeBuffer()
        if (singleString) {
            // The caller supplies (this, slot, UTF-16 address, length). Tail-call the
            // owned-string helper before changing registers or reserving a stack frame.
            code.emit(0x41, 0x81, 0xF9) // cmp r9d, first long length
            code.emitInt32(singleStringBufferUnits)
            code.emit(0x72, 0) // jb short input
            val shortInput = code.lastIndex
            code.emit(0x48, 0xB8) // mov rax, helper
            code.emitInt64(kotlin_winrt_owned_string_input_entry())
            code.emit(0xFF, 0xE0) // jmp rax
            code.patchShortJump(shortInput)
        }
        code.emitSubRsp(frameSize)
        code.emitLoadVtableEntryFromInstanceAndSlot()
        code.emitRecipeHStringHeaders(kinds, headerStart, frameSize, bounded = singleString)
        kinds.forEachIndexed { index, kind ->
            code.emitCallRecipeArgument(index, kind, frameSize, headerStart, kinds)
        }
        code.emit(0xFF, 0xD0) // call rax
        code.emitAddRsp(frameSize)
        code.emit(0xC3) // ret
        return code.toByteArray()
    }

    private fun buildPackedScalarResultCode(kinds: List<Win64ComRecipeFloatingPointKind>): ByteArray {
        val targetArgumentCount = kinds.size + 2
        val headerStart = outgoingStackEnd(targetArgumentCount)
        val outputLocal = headerStart + kinds.hStringCount() * recipeHStringFrameSizeBytes
        val frameSize = alignedCallFrameSize(outputLocal + Long.SIZE_BYTES)
        val code = Win64CodeBuffer()

        code.emitSubRsp(frameSize)
        code.emitZeroQwordRsp(outputLocal)
        code.emitLoadVtableEntryFromInstanceAndSlot()
        code.emitRecipeHStringHeaders(kinds, headerStart, frameSize)
        kinds.forEachIndexed { index, kind ->
            code.emitCallRecipeArgument(index, kind, frameSize, headerStart, kinds)
        }
        code.emitOutputArgument(kinds.size + 1, outputLocal)
        code.emit(0xFF, 0xD0) // call rax
        code.emitLoadDwordRspToRegister(registerCodeR10, outputLocal)
        code.emit(0x48, 0xC1, 0xE0, Int.SIZE_BITS) // shl rax, 32
        code.emit(0x4C, 0x09, 0xD0) // or rax, r10
        code.emitAddRsp(frameSize)
        code.emit(0xC3) // ret
        return code.toByteArray()
    }

    private fun buildScalarResultRecordCode(kinds: List<Win64ComRecipeFloatingPointKind>): ByteArray {
        val targetArgumentCount = kinds.size + 2
        val recordLocal = outgoingStackEnd(targetArgumentCount)
        val outputLocal = recordLocal + Long.SIZE_BYTES
        val headerStart = outputLocal + Long.SIZE_BYTES
        val frameSize = alignedCallFrameSize(headerStart + kinds.hStringCount() * recipeHStringFrameSizeBytes)
        val code = Win64CodeBuffer()

        code.emitSubRsp(frameSize)
        // The thunk caller expands each HSTRING into address + length words, while the target
        // COM call still receives one header pointer. Locate the record in the caller layout
        // using the expanded entry-word count, not the target parameter count.
        code.emitLoadEntryArgumentToRegister(kinds.entryWordStart(kinds.size) + 2, frameSize, registerCodeR11)
        code.emitStoreRspFromRegister(recordLocal, registerCodeR11)
        code.emitZeroQwordRsp(outputLocal)
        code.emitLoadVtableEntryFromInstanceAndSlot()
        code.emitRecipeHStringHeaders(kinds, headerStart, frameSize)
        kinds.forEachIndexed { index, kind ->
            code.emitCallRecipeArgument(index, kind, frameSize, headerStart, kinds)
        }
        code.emitOutputArgument(kinds.size + 1, outputLocal)
        code.emit(0xFF, 0xD0) // call rax

        code.emitLoadRspToRegister(registerCodeR10, recordLocal)
        code.emitStoreDwordFromEax(registerCodeR10, 0)
        code.emitLoadRspToRegister(registerCodeR11, outputLocal)
        code.emitStoreQwordFromRegister(registerCodeR10, Long.SIZE_BYTES, registerCodeR11)
        code.emitMoveRegister(registerCodeRaX, registerCodeR10)
        code.emitAddRsp(frameSize)
        code.emit(0xC3) // ret
        return code.toByteArray()
    }

    private fun buildWideScalarResultCode(
        kinds: List<Win64ComRecipeFloatingPointKind>,
        consumeReference: Boolean = false,
    ): ByteArray {
        val targetArgumentCount = kinds.size + 2
        val outputLocal = outgoingStackEnd(targetArgumentCount)
        val headerStart = outputLocal + (if (consumeReference) 3 else 1) * Long.SIZE_BYTES
        val frameSize = alignedCallFrameSize(headerStart + kinds.hStringCount() * recipeHStringFrameSizeBytes)
        val code = Win64CodeBuffer()

        code.emitSubRsp(frameSize)
        code.emitZeroQwordRsp(outputLocal)
        code.emitLoadVtableEntryFromInstanceAndSlot()
        code.emitRecipeHStringHeaders(kinds, headerStart, frameSize)
        kinds.forEachIndexed { index, kind ->
            code.emitCallRecipeArgument(index, kind, frameSize, headerStart, kinds)
        }
        code.emitOutputArgument(kinds.size + 1, outputLocal)
        code.emit(0xFF, 0xD0) // call rax

        // Return both lanes in XMM0 through an ordinary cinterop transition.
        if (consumeReference) {
            code.emitReferenceScalarResult(outputLocal)
        } else {
            code.emitLoadQwordRspToXmm0(outputLocal)
            code.emit(0x66, 0x0F, 0x6E, 0xC8) // movd xmm1, eax
            code.emit(0x66, 0x0F, 0x6C, 0xC1) // punpcklqdq xmm0, xmm1
        }
        code.emitAddRsp(frameSize)
        code.emit(0xC3) // ret
        return code.toByteArray()
    }

}

/** C++/WinRT's known IReference<T>::Value and temporary Release, in the producer's Native call.
 * Failures retain the box in lane zero so Kotlin can capture error info before releasing it.
 * Success uses lane zero for the value, and bit 32 of lane one for non-null presence.
 */
private fun Win64CodeBuffer.emitReferenceScalarResult(boxLocal: Int) {
    val valueLocal = boxLocal + Long.SIZE_BYTES
    val hResultLocal = valueLocal + Long.SIZE_BYTES
    fun branch(condition: Int): Int {
        emit(0x0F, condition, 0, 0, 0, 0)
        return size - 4
    }
    fun patch(displacement: Int, target: Int) {
        val delta = target - displacement - Int.SIZE_BYTES
        repeat(Int.SIZE_BYTES) { index -> this[displacement + index] = (delta ushr (index * 8)).toByte() }
    }

    emit(0x85, 0xC0) // test eax, eax (producer HRESULT)
    val producerFailed = branch(0x88) // js failure
    emitLoadRspToRegister(registerCodeRcX, boxLocal)
    // An IReference pointer can be non-null even when its low 32 bits are zero.
    emitTestRegister(registerCodeRcX, qword = true)
    val nullBox = branch(0x84) // jz failure/null transport
    emitZeroQwordRsp(valueLocal)
    emitLoadEffectiveAddressRsp(registerCodeRdX, valueLocal)
    emit(0x48, 0x8B, 0x01, 0xFF, 0x50, 0x30) // mov rax, [rcx]; call [rax + 6 * 8]
    emit(0x85, 0xC0) // test eax, eax (get_Value HRESULT)
    val valueFailed = branch(0x88)
    emitStoreRspFromRegister(hResultLocal, registerCodeRaX)
    emitLoadRspToRegister(registerCodeRcX, boxLocal)
    emit(0x48, 0x8B, 0x01, 0xFF, 0x50, 0x10) // mov rax, [rcx]; call [rax + 2 * 8]
    emitLoadQwordRspToXmm0(valueLocal)
    emitLoadDwordRspToRegister(registerCodeRaX, hResultLocal)
    emit(0x49, 0xBA, 0, 0, 0, 0, 1, 0, 0, 0) // mov r10, 1 << 32
    emit(0x4C, 0x09, 0xD0) // or rax, r10
    emit(0x66, 0x48, 0x0F, 0x6E, 0xC8) // movq xmm1, rax
    emit(0x66, 0x0F, 0x6C, 0xC1) // punpcklqdq xmm0, xmm1
    emit(0xE9, 0, 0, 0, 0)
    val completed = size - 4

    val failure = size
    emitLoadQwordRspToXmm0(boxLocal)
    emit(0x66, 0x0F, 0x6E, 0xC8) // movd xmm1, eax (no presence bit)
    emit(0x66, 0x0F, 0x6C, 0xC1)
    patch(producerFailed, failure)
    patch(nullBox, failure)
    patch(valueFailed, failure)
    patch(completed, size)
}

private fun outgoingStackEnd(argumentCount: Int): Int =
    0x20 + (argumentCount - 4).coerceAtLeast(0) * Long.SIZE_BYTES

private const val recipeHStringHeaderSizeBytes = 24
private const val recipeHStringFrameSizeBytes = recipeHStringHeaderSizeBytes + recipeHStringBufferUnits * Char.SIZE_BYTES
// A one-input call needs only one buffer. Keeping it below a Windows stack
// page also lets read-only callees borrow medium strings without a heap owner.
private const val singleStringBufferUnits = 256

private fun List<Win64ComRecipeFloatingPointKind>.hStringCount(): Int =
    count { kind -> kind == Win64ComRecipeFloatingPointKind.HSTRING }

private fun List<Win64ComRecipeFloatingPointKind>.entryWordStart(targetIndex: Int): Int =
    take(targetIndex).sumOf { kind ->
        if (kind == Win64ComRecipeFloatingPointKind.HSTRING) 2 else 1
    }

private fun alignedCallFrameSize(minimumSize: Int): Int {
    val alignedToWord = (minimumSize + Long.SIZE_BYTES - 1) and -Long.SIZE_BYTES
    return if (alignedToWord and 0xF == 0x8) alignedToWord else alignedToWord + Long.SIZE_BYTES
}

/** Owns one native record per Windows fiber without a Kotlin managed-TLS lookup on hot calls. */
private object Win64ComScalarResultRecords {
    val index: UInt = kotlin_winrt_create_scalar_result_fls_index().also { value ->
        check(value != UInt.MAX_VALUE) { "FlsAlloc failed for mingw COM scalar-result records." }
    }
}

private const val registerCodeRaX = 0
private const val registerCodeRcX = 1
private const val registerCodeRdX = 2
private const val registerCodeR8 = 8
private const val registerCodeR9 = 9
private const val registerCodeR10 = 10
private const val registerCodeR11 = 11

private fun Win64CodeBuffer.emitTailRecipeArgument(
    index: Int,
    kind: Win64ComRecipeFloatingPointKind,
) {
    val targetPosition = index + 1
    if (targetPosition < 4) {
        val source = when (index) {
            0 -> registerCodeR8
            1 -> registerCodeR9
            else -> {
                emitLoadRspToRegister(registerCodeR10, 0x28 + (index - 2) * Long.SIZE_BYTES)
                registerCodeR10
            }
        }
        emitRecipeRegisterArgument(targetPosition, kind, source)
    } else {
        // The target has one fewer leading argument than the thunk (the slot). Shift its
        // stack carriers down in place before tail-jumping to preserve the caller's return path.
        emitLoadRspToRegister(registerCodeR10, 0x28 + (index - 2) * Long.SIZE_BYTES)
        emitStoreRspFromRegister(0x28 + (index - 3) * Long.SIZE_BYTES, registerCodeR10)
    }
}

private fun Win64CodeBuffer.emitRecipeHStringHeaders(
    kinds: List<Win64ComRecipeFloatingPointKind>,
    headerStart: Int,
    frameSize: Int,
    bounded: Boolean = false,
) {
    var headerIndex = 0
    kinds.forEachIndexed { index, kind ->
        if (kind == Win64ComRecipeFloatingPointKind.HSTRING) {
            val entryStart = kinds.entryWordStart(index)
            val pointerPosition = entryStart + 2
            val lengthPosition = pointerPosition + 1
            emitLoadEntryArgumentToRegister(lengthPosition, frameSize, registerCodeR11)

            val headerOffset = headerStart + headerIndex * recipeHStringFrameSizeBytes
            emitMoveRegister(registerCodeRdX, registerCodeR11)
            emitShiftLeftImmediate(registerCodeRdX, Int.SIZE_BITS)
            emitOrRegisterImmediate(registerCodeRdX, 1)
            emitStoreRspFromRegister(headerOffset, registerCodeRdX)
            // Argument placement uses the length to pass a null handle for an empty string.
            emitTestRegister(registerCodeR11, qword = false)
            emit(0x74, 0) // jz next header
            val empty = lastIndex
            emitLoadEntryArgumentToRegister(pointerPosition, frameSize, registerCodeR10)
            emitTerminatedRecipeString(headerOffset + recipeHStringHeaderSizeBytes, bounded)
            emitStoreRspFromRegister(headerOffset + 16, registerCodeR10)
            emitZeroRegister(registerCodeR11)
            emitStoreRspFromRegister(headerOffset + 8, registerCodeR11)
            patchShortJump(empty)
            headerIndex += 1
        }
    }
}

// r10 holds the pinned input, r11 its UTF-16 length. The vtable slot is already in rax,
// so edx is free until argument placement. Each short input gets a distinct stack buffer
// for the whole call, including reentry. Other recipes supply a terminated buffer for long inputs.
private fun Win64CodeBuffer.emitTerminatedRecipeString(bufferOffset: Int, bounded: Boolean) {
    val skip = if (bounded) null else {
        emit(0x41, 0x83, 0xFB, recipeHStringBufferUnits - 1) // cmp r11d, maximum short length
        emit(0x77, 0) // ja done
        lastIndex
    }
    emit(0x66, 0x42, 0xC7, 0x84, 0x5C) // mov word [rsp+r11*2+bufferOffset], 0
    emitInt32(bufferOffset)
    emit(0, 0)
    emit(0x41, 0x83, 0xFB, 8) // cmp r11d, 8 UTF-16 units
    emit(0x72, 0) // jb individual code units
    val small = lastIndex
    // Entry arguments are integer words. XMM0 is free until the target returns.
    // A final first block covers any prefix left by the backward 16-byte copies.
    val blocks = size
    emit(0x41, 0x83, 0xEB, 8) // sub r11d, 8
    emit(0xF3, 0x43, 0x0F, 0x6F, 0x04, 0x5A) // movdqu xmm0, [r10+r11*2]
    emit(0xF3, 0x42, 0x0F, 0x7F, 0x84, 0x5C) // movdqu [rsp+r11*2+bufferOffset], xmm0
    emitInt32(bufferOffset)
    emit(0x41, 0x83, 0xFB, 8, 0x73, blocks - (size + 6)) // cmp r11d, 8; jae blocks
    emit(0xF3, 0x41, 0x0F, 0x6F, 0x02) // movdqu xmm0, [r10]
    emit(0xF3, 0x0F, 0x7F, 0x84, 0x24) // movdqu [rsp+bufferOffset], xmm0
    emitInt32(bufferOffset)
    emit(0xEB, 0) // jmp copied
    val copied = lastIndex
    patchShortJump(small)
    val loop = size
    emit(0x41, 0xFF, 0xCB) // dec r11d
    emit(0x43, 0x0F, 0xB7, 0x14, 0x5A) // movzx edx, word [r10+r11*2]
    emit(0x66, 0x42, 0x89, 0x94, 0x5C) // mov word [rsp+r11*2+bufferOffset], dx
    emitInt32(bufferOffset)
    emit(0x75, loop - (size + 2)) // jnz loop
    patchShortJump(copied)
    emitLoadEffectiveAddressRsp(registerCodeR10, bufferOffset)
    if (skip != null) patchShortJump(skip)
}

private fun Win64CodeBuffer.patchShortJump(displacement: Int) {
    val distance = size - displacement - 1
    require(distance <= Byte.MAX_VALUE) { "Win64 short branch exceeds its displacement range." }
    this[displacement] = distance.toByte()
}

private fun Win64CodeBuffer.emitCallRecipeArgument(
    index: Int,
    kind: Win64ComRecipeFloatingPointKind,
    frameSize: Int,
    headerStart: Int,
    kinds: List<Win64ComRecipeFloatingPointKind>,
) {
    val targetPosition = index + 1
    if (kind == Win64ComRecipeFloatingPointKind.HSTRING) {
        val headerIndex = kinds.take(index).count { value ->
            value == Win64ComRecipeFloatingPointKind.HSTRING
        }
        val headerOffset = headerStart + headerIndex * recipeHStringFrameSizeBytes
        emitLoadEffectiveAddressRsp(registerCodeR10, headerOffset)
        emitLoadDwordRspToRegister(registerCodeR11, headerOffset + 4)
        emitTestRegister(registerCodeR11, qword = false)
        emitConditionalMoveZero(registerCodeR10, registerCodeR11)
        if (targetPosition < 4) {
            emitMoveRegister(targetPosition.gprRegisterCode(), registerCodeR10)
        } else {
            emitStoreRspFromRegister(0x20 + (targetPosition - 4) * Long.SIZE_BYTES, registerCodeR10)
        }
        return
    }

    val entryPosition = kinds.entryWordStart(index) + 2
    val source = when (entryPosition) {
        2 -> registerCodeR8
        3 -> registerCodeR9
        else -> {
            emitLoadRspToRegister(
                registerCodeR10,
                frameSize + 0x28 + (entryPosition - 4) * Long.SIZE_BYTES,
            )
            registerCodeR10
        }
    }
    if (targetPosition < 4) {
        emitRecipeRegisterArgument(targetPosition, kind, source)
    } else {
        emitStoreRspFromRegister(0x20 + (targetPosition - 4) * Long.SIZE_BYTES, source)
    }
}

private fun Win64CodeBuffer.emitRecipeRegisterArgument(
    targetPosition: Int,
    kind: Win64ComRecipeFloatingPointKind,
    sourceRegister: Int,
) {
    when (kind) {
        Win64ComRecipeFloatingPointKind.INTEGER_OR_ADDRESS ->
            emitMoveRegister(targetPosition.gprRegisterCode(), sourceRegister)
        Win64ComRecipeFloatingPointKind.FLOAT32 ->
            emitMoveRegisterToXmm(targetPosition, sourceRegister, isDouble = false)
        Win64ComRecipeFloatingPointKind.FLOAT64 ->
            emitMoveRegisterToXmm(targetPosition, sourceRegister, isDouble = true)
        Win64ComRecipeFloatingPointKind.HSTRING ->
            error("HSTRING recipe inputs must be lowered through a stack header.")
    }
}

private fun Win64CodeBuffer.emitOutputArgument(
    targetPosition: Int,
    outputLocal: Int,
) {
    if (targetPosition < 4) {
        emitLoadEffectiveAddressRsp(targetPosition.gprRegisterCode(), outputLocal)
    } else {
        emitLoadEffectiveAddressRsp(registerCodeR10, outputLocal)
        emitStoreRspFromRegister(0x20 + (targetPosition - 4) * Long.SIZE_BYTES, registerCodeR10)
    }
}

private fun Win64CodeBuffer.emitLoadEntryArgumentToRegister(
    position: Int,
    frameSize: Int,
    destinationRegister: Int,
) {
    when (position) {
        0 -> emitMoveRegister(destinationRegister, registerCodeRcX)
        1 -> emitMoveRegister(destinationRegister, registerCodeRdX)
        2 -> emitMoveRegister(destinationRegister, registerCodeR8)
        3 -> emitMoveRegister(destinationRegister, registerCodeR9)
        else -> emitLoadRspToRegister(
            destinationRegister,
            frameSize + 0x28 + (position - 4) * Long.SIZE_BYTES,
        )
    }
}

private fun Int.gprRegisterCode(): Int = when (this) {
    0 -> registerCodeRcX
    1 -> registerCodeRdX
    2 -> registerCodeR8
    3 -> registerCodeR9
    else -> error("Unsupported Windows x64 integer register position $this.")
}

private fun Win64CodeBuffer.emitMoveRegisterToXmm(
    xmmRegister: Int,
    sourceRegister: Int,
    isDouble: Boolean,
) {
    require(xmmRegister in 0..15) { "Unsupported Windows x64 XMM register $xmmRegister." }
    val rex = 0x40 or
        (if (isDouble) 0x08 else 0) or
        (if (sourceRegister >= 8) 0x01 else 0) or
        (if (xmmRegister >= 8) 0x04 else 0)
    emit(0x66, rex, 0x0F, 0x6E, 0xC0 or ((xmmRegister and 7) shl 3) or (sourceRegister and 7))
}

private fun Win64CodeBuffer.emitZeroQwordRsp(offset: Int) {
    emit(0x45, 0x31, 0xD2) // xor r10d, r10d
    emitStoreRspFromRegister(offset, registerCodeR10)
}

private fun Win64CodeBuffer.emitLoadVtableEntryFromInstanceAndSlot() {
    emit(0x48, 0x8B, 0x01) // mov rax, [rcx]
    emit(0x48, 0x8B, 0x04, 0xD0) // mov rax, [rax + rdx * 8]
}

private fun Win64CodeBuffer.emitSubRsp(value: Int) {
    if (value <= Byte.MAX_VALUE) {
        emit(0x48, 0x83, 0xEC, value)
    } else {
        emit(0x48, 0x81, 0xEC)
        emitInt32(value)
    }
}

private fun Win64CodeBuffer.emitAddRsp(value: Int) {
    if (value <= Byte.MAX_VALUE) {
        emit(0x48, 0x83, 0xC4, value)
    } else {
        emit(0x48, 0x81, 0xC4)
        emitInt32(value)
    }
}

private fun Win64CodeBuffer.emitStoreRspFromRegister(offset: Int, register: Int) {
    val rex = 0x48 or if (register >= 8) 0x04 else 0
    if (offset in -128..127) {
        emit(rex, 0x89, 0x44 or ((register and 7) shl 3), 0x24, offset)
    } else {
        emit(rex, 0x89, 0x84 or ((register and 7) shl 3), 0x24)
        emitInt32(offset)
    }
}

private fun Win64CodeBuffer.emitLoadRspToRegister(register: Int, offset: Int) {
    val rex = 0x48 or if (register >= 8) 0x04 else 0
    if (offset in -128..127) {
        emit(rex, 0x8B, 0x44 or ((register and 7) shl 3), 0x24, offset)
    } else {
        emit(rex, 0x8B, 0x84 or ((register and 7) shl 3), 0x24)
        emitInt32(offset)
    }
}

private fun Win64CodeBuffer.emitLoadDwordRspToRegister(register: Int, offset: Int) {
    val rex = 0x40 or if (register >= 8) 0x04 else 0
    if (offset in -128..127) {
        emit(rex, 0x8B, 0x44 or ((register and 7) shl 3), 0x24, offset)
    } else {
        emit(rex, 0x8B, 0x84 or ((register and 7) shl 3), 0x24)
        emitInt32(offset)
    }
}

private fun Win64CodeBuffer.emitLoadQwordRspToXmm0(offset: Int) {
    require(offset in 0..Byte.MAX_VALUE) { "Unsupported x64 XMM stack offset $offset." }
    emit(0xF3, 0x0F, 0x7E, 0x44, 0x24, offset)
}

private fun Win64CodeBuffer.emitShiftLeftImmediate(register: Int, bits: Int) {
    require(bits in 0..255) { "Unsupported x64 shift amount $bits." }
    val rex = 0x48 or if (register >= 8) 0x01 else 0
    emit(rex, 0xC1, 0xE0 or (register and 7), bits)
}

private fun Win64CodeBuffer.emitOrRegisterImmediate(register: Int, value: Int) {
    require(value in Byte.MIN_VALUE..Byte.MAX_VALUE) { "Unsupported x64 immediate $value." }
    val rex = 0x48 or if (register >= 8) 0x01 else 0
    emit(rex, 0x83, 0xC8 or (register and 7), value)
}

private fun Win64CodeBuffer.emitZeroRegister(register: Int) {
    val rex = 0x40 or if (register >= 8) 0x05 else 0
    emit(rex, 0x31, 0xC0 or ((register and 7) shl 3) or (register and 7))
}

private fun Win64CodeBuffer.emitTestRegister(register: Int, qword: Boolean) {
    val rex = (if (qword) 0x48 else 0x40) or if (register >= 8) 0x05 else 0
    emit(rex, 0x85, 0xC0 or ((register and 7) shl 3) or (register and 7))
}

private fun Win64CodeBuffer.emitConditionalMoveZero(destination: Int, source: Int) {
    val rex = 0x48 or
        (if (destination >= 8) 0x04 else 0) or
        (if (source >= 8) 0x01 else 0)
    emit(rex, 0x0F, 0x44, 0xC0 or ((destination and 7) shl 3) or (source and 7))
}

private fun Win64CodeBuffer.emitLoadEffectiveAddressRsp(register: Int, offset: Int) {
    val rex = 0x48 or if (register >= 8) 0x04 else 0
    if (offset in -128..127) {
        emit(rex, 0x8D, 0x44 or ((register and 7) shl 3), 0x24, offset)
    } else {
        emit(rex, 0x8D, 0x84 or ((register and 7) shl 3), 0x24)
        emitInt32(offset)
    }
}

private fun Win64CodeBuffer.emitStoreDwordFromEax(baseRegister: Int, offset: Int) {
    require(baseRegister >= 8) { "The scalar-result record base must use an extended register." }
    val rex = 0x40 or 0x01
    if (offset == 0) {
        emit(rex, 0x89, 0x02 or ((baseRegister and 7) shl 0))
    } else {
        emit(rex, 0x89, 0x42 or ((baseRegister and 7) shl 0), offset)
    }
}

private fun Win64CodeBuffer.emitStoreQwordFromRegister(baseRegister: Int, offset: Int, sourceRegister: Int) {
    require(baseRegister >= 8) { "The scalar-result record base must use an extended register." }
    val rex = 0x48 or 0x01 or if (sourceRegister >= 8) 0x04 else 0
    if (offset in -128..127) {
        emit(rex, 0x89, 0x40 or ((sourceRegister and 7) shl 3) or (baseRegister and 7), offset)
    } else {
        emit(rex, 0x89, 0x80 or ((sourceRegister and 7) shl 3) or (baseRegister and 7))
        emitInt32(offset)
    }
}

private fun Win64CodeBuffer.emitMoveRegister(destination: Int, source: Int) {
    val rex = 0x48 or
        (if (source >= 8) 0x04 else 0) or
        (if (destination >= 8) 0x01 else 0)
    emit(rex, 0x89, 0xC0 or ((source and 7) shl 3) or (destination and 7))
}

private inline fun <reified T : CPointed> RawComPtr.vtableMethod(
    slot: Int,
): CPointer<T> =
    nativeVtableEntryWord(this, slot).toNativeCPointer<T>()!!

@PublishedApi
internal fun vtableEntry(instance: RawComPtr, slot: Int): COpaquePointer =
    nativeVtableEntryWord(instance, slot).toNativeCPointer<COpaque>()!!

@PublishedApi
internal inline fun nativeVtableEntryWord(instance: RawComPtr, slot: Int): Long {
    if (instance.value == 0L) nativeNullComObjectPointer()
    val vtable = readNativeWord(instance.value)
    if (vtable == 0L) nativeNullComVtable()
    val entry = checkedNativeWord(vtable + slot.toLong() * Long.SIZE_BYTES)
    if (entry == 0L) nativeNullComVtableSlot(slot)
    return entry
}

private fun RawComPtr.toOpaquePointer(): COpaquePointer? =
    if (value == 0L) null else value.toNativeCPointer<COpaque>()

private fun RawAddress.toOpaquePointer(): COpaquePointer? =
    if (value == 0L) null else value.toNativeCPointer<COpaque>()

@PublishedApi
internal fun winRTDirectRawAddressToOpaquePointer(value: RawAddress): COpaquePointer? =
    if (value.value == 0L) null else value.value.toNativeCPointer<COpaque>()
