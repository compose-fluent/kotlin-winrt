@file:OptIn(
    kotlin.experimental.ExperimentalNativeApi::class,
    kotlin.concurrent.atomics.ExperimentalAtomicApi::class,
    kotlinx.cinterop.ExperimentalForeignApi::class,
    kotlin.native.internal.InternalForKotlinNative::class,
)
@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")

package io.github.composefluent.winrt.runtime

import io.github.composefluent.winrt.runtime.nativeapi.kotlin_winrt_co_task_mem_free
import io.github.composefluent.winrt.runtime.nativeapi.kw_async_call_and_try_complete
import io.github.composefluent.winrt.runtime.nativeapi.kw_async_put_completed
import io.github.composefluent.winrt.runtime.nativeapi.kotlin_winrt_get_weak_reference
import io.github.composefluent.winrt.runtime.nativeapi.kotlin_winrt_activate_qi_and_identity_wide
import io.github.composefluent.winrt.runtime.nativeapi.kotlin_winrt_release_fast
import io.github.composefluent.winrt.runtime.nativeapi.kotlin_winrt_unknown_ref_count
import io.github.composefluent.winrt.runtime.nativeapi.kotlin_winrt_borrowed_base_int32
import io.github.composefluent.winrt.runtime.nativeapi.kotlin_winrt_classify_agility
import io.github.composefluent.winrt.runtime.nativeapi.kotlin_winrt_retain_delegate
import io.github.composefluent.winrt.runtime.nativeapi.kotlin_winrt_supports_interface
import io.github.composefluent.winrt.runtime.nativeapi.kotlin_winrt_try_query_interface
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import platform.posix.memcpy
import io.github.composefluent.winrt.runtime.nativeapi.kotlin_winrt_current_context_token
import io.github.composefluent.winrt.runtime.nativeapi.kotlin_winrt_current_object_context
import io.github.composefluent.winrt.runtime.nativeapi.kotlin_winrt_put_type_name_abi
import io.github.composefluent.winrt.runtime.nativeapi.kotlin_winrt_query_interface_result
import io.github.composefluent.winrt.runtime.nativeapi.kotlin_winrt_interface_result_at_slot
import io.github.composefluent.winrt.runtime.nativeapi.kotlin_winrt_read_queried_reference_scalar
import io.github.composefluent.winrt.runtime.nativeapi.kotlin_winrt_consume_queried_reference_scalar
import io.github.composefluent.winrt.runtime.nativeapi.kotlin_winrt_read_queried_reference_value
import io.github.composefluent.winrt.runtime.nativeapi.KOTLIN_WINRT_ASYNC_RESULTS_CALLED
import io.github.composefluent.winrt.runtime.nativeapi.kotlin_winrt_optional_queried_int32
import io.github.composefluent.winrt.runtime.nativeapi.kotlin_winrt_try_complete_async
import io.github.composefluent.winrt.runtime.nativeapi.kotlin_winrt_queried_int32_getter
import io.github.composefluent.winrt.runtime.nativeapi.kotlin_winrt_array_result
import io.github.composefluent.winrt.runtime.nativeapi.kotlin_winrt_append_string
import io.github.composefluent.winrt.runtime.nativeapi.kotlin_winrt_queried_scalar_array
import io.github.composefluent.winrt.runtime.nativeapi.kotlin_winrt_release_scalar_array_result
import io.github.composefluent.winrt.runtime.nativeapi.kotlin_winrt_indexed_pointer_result
import io.github.composefluent.winrt.runtime.nativeapi.kotlin_winrt_indexed_word_result
import io.github.composefluent.winrt.runtime.nativeapi.kotlin_winrt_property_type_and_scalar
import io.github.composefluent.winrt.runtime.nativeapi.kotlin_winrt_pointer_result
import io.github.composefluent.winrt.runtime.nativeapi.kotlin_winrt_owned_string_result
import io.github.composefluent.winrt.runtime.nativeapi.kotlin_winrt_consume_pointer_result
import io.github.composefluent.winrt.runtime.nativeapi.kotlin_winrt_owned_reference_scalar_result
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.CPointed
import kotlinx.cinterop.COpaque
import kotlinx.cinterop.COpaquePointer
import kotlinx.cinterop.COpaquePointerVar
import kotlinx.cinterop.CFunction
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.DoubleVar
import kotlinx.cinterop.FloatVar
import kotlinx.cinterop.IntVar
import kotlinx.cinterop.LongVar
import kotlinx.cinterop.ShortVar
import kotlinx.cinterop.UIntVar
import kotlinx.cinterop.Vector128
import kotlinx.cinterop.UShortVar
import kotlinx.cinterop.alloc
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.get
import kotlinx.cinterop.invoke
import kotlinx.cinterop.interpretPointed
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.nativeHeap
import kotlinx.cinterop.pointed
import kotlinx.cinterop.ptr
import kotlinx.cinterop.rawValue
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.set
import kotlinx.cinterop.sizeOf
import kotlinx.cinterop.staticCFunction
import io.github.composefluent.winrt.runtime.nativeapi.kw_value_box_type_create
import io.github.composefluent.winrt.runtime.nativeapi.kw_value_box_type_release
import io.github.composefluent.winrt.runtime.nativeapi.kw_value_box_create_scalar
import io.github.composefluent.winrt.runtime.nativeapi.kw_value_box_create_bytes
import io.github.composefluent.winrt.runtime.nativeapi.kw_value_box_probe
import kotlinx.cinterop.toCPointer
import kotlinx.cinterop.toKString
import kotlinx.cinterop.value
import kotlinx.io.files.Path
import kotlin.native.concurrent.ThreadLocal
import kotlin.native.ref.createCleaner
import kotlin.concurrent.Volatile
import kotlin.native.internal.GCUnsafeCall
import kotlin.native.internal.NativePtr
import kotlin.reflect.KClass
import platform.posix.free
import platform.posix.getenv
import platform.posix.malloc
import platform.posix.memset
import platform.windows.FreeLibrary
import platform.windows.FormatMessageW
import platform.windows.FlsAlloc
import platform.windows.FlsSetValue
import platform.windows.GetLastError
import platform.windows.GetProcAddress
import platform.windows.HINSTANCE__
import platform.windows.LoadLibraryA
import platform.windows.LoadLibraryExW
import platform.windows.MEMORY_BASIC_INFORMATION
import platform.windows.MEM_COMMIT
import platform.windows.PAGE_GUARD
import platform.windows.PAGE_NOACCESS
import platform.windows.VirtualQuery

private const val readablePageMask = 0x0Eu
private const val getModuleHandleExFlagFromAddress = 0x00000004u

// Same Win64 Vector128 carrier as the existing wide scalar result recipes:
// low word = pointer, high word = HRESULT. Ordinary interop is required because
// QueryInterface can call back into Kotlin. No managed scratch/result object.
internal actual inline fun <T> withQueryInterfaceResult(
    unknown: RawAddress,
    interfaceId: Guid,
    consume: (Int, RawAddress) -> T,
): T {
    val result = kotlin_winrt_query_interface_result(
        unknown.value.toULong(), interfaceId.abiLowBits.toULong(), interfaceId.abiHighBits.toULong(),
    )
    return consume(result.getIntAt(2), RawAddress(result.getLongAt(0)))
}

internal actual inline fun <T> withResolvedInterfaceResult(
    instance: RawComPtr,
    interfaceId: Guid,
    consume: (Int, RawAddress) -> T,
): T {
    val result = kotlin_winrt_interface_result_at_slot(
        instance.value.toULong(), COM_RESOLVE_SLOT.toUInt(),
        interfaceId.abiLowBits.toULong(), interfaceId.abiHighBits.toULong(),
    )
    return consume(result.getIntAt(2), RawAddress(result.getLongAt(0)))
}

internal actual fun retainBorrowedDelegate(pointer: RawComPtr): WinRTObjectReferenceMarshalingType {
    val result = kotlin_winrt_retain_delegate(pointer.value.toULong())
    val code = result.getIntAt(2)
    if (code < 0) {
        val marshal = RawAddress(result.getLongAt(0))
        if (marshal == RawAddress.Null) throwNullNativePointer() // No AddRef was possible.
        ComWrappersSupport.withProjectionFailureCleanup(pointer.asRawAddress()) {
            throwOwnedInterfaceResultFailure(code, marshal, "IMarshal.GetUnmarshalClass")
        }
    }
    return if (code != 0) WinRTObjectReferenceMarshalingType.Agile else WinRTObjectReferenceMarshalingType.Standard
}

internal actual fun classifyComAgility(pointer: RawComPtr): Boolean {
    if (pointer.value == 0L) throwNullNativePointer()
    val result = kotlin_winrt_classify_agility(pointer.value.toULong())
    val code = result.getIntAt(2)
    if (code < 0) {
        throwOwnedInterfaceResultFailure(code, RawAddress(result.getLongAt(0)), "IMarshal.GetUnmarshalClass")
    }
    return code != 0
}

internal actual fun createTypeNameInput(name: String, kind: Int): TypeNameInput {
    val block = PlatformAbi.allocateBytesOwned(typeNameCharsOffset + (name.length + 1L) * 2, 8)
    try {
        block.writeTerminatedUtf16(typeNameCharsOffset, name)
        initializeTypeNameInput(block.pointer, name.length, kind)
    } catch (failure: Throwable) {
        block.close()
        throw failure
    }
    return TypeNameInput(block.pointer, createCleaner(block) { it.close() })
}

internal actual fun putBorrowedTypeNameForActiveCall(instance: RawComPtr, slot: Int, value: kotlin.reflect.KClass<*>?) {
    val name = TypeProjection.resolveManagedTypeName(value)
    val hr = try {
        kotlin_winrt_put_type_name_abi(instance.value.toULong(), slot, name.input.abi.value.toULong())
    } finally {
        winRTKeepAlive(name)
    }
    WinRTPlatformApi.checkSucceededRaw(hr)
}

internal actual fun readOwnedTypeNameForActiveCall(instance: RawComPtr, slot: Int): kotlin.reflect.KClass<*>? =
    TypeNameSupport.typeNameCache.readOwnedTypeName(instance, slot)

internal actual fun tryReadQueriedScalarArray(
    pointer: RawAddress, interfaceId: Guid, adapter: WinRTValueAdapter<*>,
): Array<Any?>? {
    val result = queriedScalarArrayResult(pointer, interfaceId)
    return adapter.consumeOwnedArray(result.getIntAt(3), RawAddress(result.getLongAt(0)))
}

internal actual fun tryConsumeQueriedScalarArray(
    pointer: RawAddress, interfaceId: Guid, adapter: WinRTValueAdapter<*>,
): Array<Any?>? {
    val result = ComWrappersSupport.withProjectionFailureCleanup(pointer) {
        queriedScalarArrayResult(pointer, interfaceId)
    }
    val data = RawAddress(result.getLongAt(0))
    if (PlatformAbi.isNull(data)) return null
    try {
        return adapter.readOwnedArray(result.getIntAt(3), data)
    } finally {
        kotlin_winrt_release_scalar_array_result(data.value.toULong(), pointer.value.toULong())
    }
}

internal actual fun <T> singleValueList(value: T): List<T> = SingleValueList(value)

internal actual fun decodedValueList(values: Array<Any?>): List<Any?> = values.asList()

internal actual inline fun scalarCallbackValues(count: Int, read: (Int) -> Any?): List<Any?> =
    when (count) {
        2 -> WinRTDelegateAbiMarshaller.ArgumentPair(read(0), read(1))
        else -> Array(count) { read(it) }.asList()
    }

// Kotlin/Native's listOf(element) builds two arrays and an iterator. A decoded
// element is already independent of the ABI buffer.
private class SingleValueList<T>(private val value: T) : AbstractList<T>(), RandomAccess {
    override val size: Int get() = 1

    override fun get(index: Int): T {
        if (index != 0) throw IndexOutOfBoundsException(index.toString())
        return value
    }
}

private fun queriedScalarArrayResult(pointer: RawAddress, interfaceId: Guid): Vector128 {
    val result = kotlin_winrt_queried_scalar_array(
        pointer.value.toULong(), interfaceId.abiLowBits.toULong(), interfaceId.abiHighBits.toULong(),
    )
    val hr = result.getIntAt(2)
    if (hr < 0) throwQueriedGetterFailure(hr, RawAddress(result.getLongAt(0)))
    return result
}

internal actual inline fun <T> readVtableArrayResult(
    instance: RawComPtr,
    slot: Int,
    consume: (Int, RawAddress) -> T,
): T {
    val result = kotlin_winrt_array_result(instance.value.toULong(), slot)
    WinRTPlatformApi.checkSucceededRaw(result.getIntAt(2))
    return consume(result.getIntAt(3), RawAddress(result.getLongAt(0)))
}

internal actual inline fun <T> withVtablePointerResult(
    instance: RawComPtr,
    slot: Int,
    consume: (Int, RawAddress) -> T,
): T {
    val result = kotlin_winrt_pointer_result(instance.value.toULong(), slot)
    return consume(result.getIntAt(2), RawAddress(result.getLongAt(0)))
}

internal actual inline fun <T> withVtablePointerResult(
    instance: RawComPtr,
    slot: Int,
    index: UInt,
    consume: (Int, RawAddress) -> T,
): T {
    val result = kotlin_winrt_indexed_pointer_result(instance.value.toULong(), slot, index)
    return consume(result.getIntAt(2), RawAddress(result.getLongAt(0)))
}

@PublishedApi
internal actual fun readReferenceScalarBits(pointer: RawAddress): Long = readScalarGetterBits(pointer, 6)

// Two words carry the prepared getter slots for the single-word PropertyType codes.
// Only immutable built-in adapters can enter the table. Dynamic registrations
// and values with transferred ownership use the normal reader for the reported type.
private object NativePropertyScalarReaders {
    val readers = Array(16) { code ->
        val type = PropertyType.fromCode(code)
        if (type.getterSlot < 0) null else ValueBoxingInterop.fixedPropertyScalarReader(type)
    }
    val lowSlots = packSlots(0)
    val highSlots = packSlots(8)

    private fun packSlots(first: Int): ULong {
        var slots = 0uL
        for (index in 0 until 8) {
            val code = first + index
            if (readers[code] != null) {
                val slot = PropertyType.fromCode(code).getterSlot
                slots = slots or (slot.toULong() shl (index * 8))
            }
        }
        return slots
    }
}

internal actual fun readPlatformPropertyValue(pointer: RawAddress): Any? {
    val table = NativePropertyScalarReaders
    val result = kotlin_winrt_property_type_and_scalar(pointer.value.toULong(), table.lowSlots, table.highSlots)
    WinRTPlatformApi.checkSucceededRaw(result.getIntAt(2))
    val code = result.getIntAt(3)
    if (code != 0) return table.readers[code]!!.fromBits(result.getLongAt(0))
    return ValueBoxingInterop.readPropertyValue(pointer, PropertyType.fromCode(result.getIntAt(0)))
}

internal actual fun readScalarGetterBits(pointer: RawAddress, slot: Int): Long {
    val result = winRTWideResultNoArgs(pointer.asRawComPtr(), slot)
    WinRTPlatformApi.checkSucceededRaw(result.getIntAt(2))
    return result.getLongAt(0)
}

internal actual fun readIndexedScalarBits(instance: RawComPtr, slot: Int, index: UInt): Long {
    val result = kotlin_winrt_indexed_word_result(instance.value.toULong(), slot, index)
    WinRTPlatformApi.checkSucceededRaw(result.getIntAt(2))
    return result.getLongAt(0)
}

@PublishedApi
internal actual fun consumeReferenceScalarBits(pointer: RawAddress): Long = consumeOwnedScalarBits(pointer, 6)

internal actual fun consumeOwnedScalarBits(pointer: RawAddress, slot: Int): Long {
    // Release can reenter Kotlin. Keep it in the same ordinary cinterop call as
    // the scalar call on success. Translate a failure before releasing its interface.
    val result = try {
        val objectPointer = pointer.asRawComPtr()
        val getter = nativeVtableEntryWord(objectPointer, slot)
        val release = nativeVtableEntryWord(objectPointer, IUnknownVftblSlots.Release)
        val value = kotlin_winrt_owned_reference_scalar_result(pointer.value.toULong(), getter.toULong(), release.toULong())
        WinRTPlatformApi.checkSucceededRaw(value.getIntAt(2))
        value
    } catch (error: Throwable) {
        WinRTPlatformApi.releaseRaw(pointer)
        throw error
    }
    return result.getLongAt(0)
}

internal actual fun <T : Any> tryReadQueriedReferenceScalar(
    unknown: RawAddress,
    interfaceId: Guid,
    reader: WinRTScalarValueReader<T>,
): T? {
    val result = kotlin_winrt_read_queried_reference_scalar(
        unknown.value.toULong(), interfaceId.abiLowBits.toULong(), interfaceId.abiHighBits.toULong(),
    )
    val status = result.getLongAt(1)
    if (status and QUERIED_REFERENCE_VALUE_PRESENT == 0L) return null
    WinRTPlatformApi.checkSucceededRaw(status.toInt())
    return reader.fromBits(result.getLongAt(0))
}

internal actual fun <T : Any> tryConsumeQueriedReferenceScalar(
    unknown: RawAddress,
    interfaceId: Guid,
    reader: WinRTScalarValueReader<T>,
): T? {
    val result = try {
        val value = kotlin_winrt_consume_queried_reference_scalar(
            unknown.value.toULong(), interfaceId.abiLowBits.toULong(), interfaceId.abiHighBits.toULong(),
        )
        val status = value.getLongAt(1)
        if (status and QUERIED_REFERENCE_VALUE_PRESENT == 0L) return null
        WinRTPlatformApi.checkSucceededRaw(status.toInt())
        value
    } catch (failure: Throwable) {
        WinRTPlatformApi.releaseRaw(unknown)
        throw failure
    }
    // The native call consumed the successful input even if conversion throws.
    // Box a built-in Int32 in this frame. A custom reader for the same IID must still run.
    @Suppress("UNCHECKED_CAST")
    if (reader === WinRTScalarReaders.int32) return result.getIntAt(0) as T
    return reader.fromBits(result.getLongAt(0))
}

internal actual fun ComPtr.readOptionalQueriedInt32(interfaceId: Guid, slot: Int): Int? = withCallPointer { active ->
    if (!canUseScopedQueryInterfaceLease) return@withCallPointer readOptionalQueriedInt32WithLease(active, interfaceId, slot)
    val result = kotlin_winrt_optional_queried_int32(
        active.value.toULong(), interfaceId.abiLowBits.toULong(), interfaceId.abiHighBits.toULong(), slot,
    )
    decodeOptionalQueriedInt32(result) { it }
}

internal actual inline fun callTemporaryAsync(
    receiver: RawComPtr, slot: Int, arg: UInt, hasArg: Boolean, scalar: Boolean, allow: Boolean,
    consume: (Long, Int, Int) -> RawAddress,
): RawAddress {
    val result = kw_async_call_and_try_complete(receiver.value.toULong(), slot, arg, if (hasArg) 1 else 0,
        if (scalar) 1 else 0, if (allow) 1 else 0)
    return consume(result.getLongAt(0), result.getIntAt(2), result.getIntAt(3))
}

internal actual fun putDirectHandler(raw: RawComPtr, iid: Guid, id: Long, mode: Int) {
    WinRTPlatformApi.checkSucceededRaw(kw_async_put_completed(raw.value.toULong(), iid.abiLowBits.toULong(),
        iid.abiHighBits.toULong(), id, staticCFunction(::dispatchAsyncHandler).rawValue.toLong().toULong(), mode))
}

// Only GetResults (including its decoding) is subject to the second cancellation
// check. A failed Status must still be translated before releasing IAsyncInfo.
internal actual inline fun <T : Any> consumeAgileAsyncIfCompleted(
    active: RawComPtr,
    scalar: Boolean,
    resultsSlot: Int,
    checkCancellation: () -> Unit,
    decode: (Long) -> T,
    fallback: (RawComPtr) -> T,
    incomplete: (WinRTAsyncStatus?) -> Unit,
): T? {
    val iid = WinRTAsyncInterfaceIds.IAsyncInfo
    val result = kotlin_winrt_try_complete_async(
        active.value.toULong(), iid.abiLowBits.toULong(), iid.abiHighBits.toULong(),
        WinRTAsyncInfoVftblSlots.Status, WinRTAsyncStatus.Completed.abiValue,
        resultsSlot,
        if (scalar) 1 else 0,
    )
    if (result.getIntAt(3) == KOTLIN_WINRT_ASYNC_RESULTS_CALLED) {
        return consumeCompletedAsync(checkCancellation) {
            WinRTPlatformApi.checkSucceededRaw(result.getIntAt(2))
            decode(result.getLongAt(0))
        }
    }
    val status = decodeOptionalQueriedInt32(result) { WinRTAsyncStatus.fromAbi(it) }
    if (status == WinRTAsyncStatus.Completed) return consumeCompletedAsync(checkCancellation) { fallback(active) }
    incomplete(status)
    return null
}

private inline fun <T : Any> decodeOptionalQueriedInt32(result: Vector128, decode: (Int) -> T): T? {
    if (result.getIntAt(3) != 0) return null
    val hr = result.getIntAt(2)
    if (hr < 0) throwQueriedGetterFailure(hr, RawAddress(result.getLongAt(0)))
    return decode(result.getIntAt(0))
}

// Only a failed getter transfers a query reference. Keep this Unit boundary
// to avoid extra GC roots in callers that inline the successful read.
@kotlin.native.NoInline
private fun throwQueriedGetterFailure(hr: Int, queried: RawAddress) {
    throwOwnedInterfaceResultFailure(hr, queried, "WinRT call")
}

internal actual fun readOwnedVectorSize(pointer: RawAddress): UInt =
    ComWrappersSupport.withProjectionFailureCleanup(pointer) {
        val vector = pointer.asRawComPtr()
        val size = nativeVtableEntryWord(vector, WinRTCollectionSlots.VectorSize)
        val release = nativeVtableEntryWord(vector, IUnknownVftblSlots.Release)
        val value = kotlin_winrt_owned_reference_scalar_result(pointer.value.toULong(), size.toULong(), release.toULong())
        WinRTPlatformApi.checkSucceededRaw(value.getIntAt(2))
        value.getIntAt(0).toUInt()
    }

// Like C++/WinRT IUnknown::operator bool, testing a nullable delegate only
// observes the address. Its getter and terminal Release can both reenter Kotlin.
@PublishedApi
@Suppress("NOTHING_TO_INLINE")
internal inline fun isTemporaryDelegateResultNull(receiver: IWinRTObject, slot: Int): Boolean {
    val reference = receiver.nativeObject
    val state = reference.beginCallWithState()
    try {
        val result = kotlin_winrt_consume_pointer_result(reference.pointerForCallState(state).value.toULong(), slot)
        val hr = result.getIntAt(2)
        if (hr < 0) throwOwnedInterfaceResultFailure(hr, RawAddress(result.getLongAt(0)), "WinRT call")
        return result.getLongAt(0) == 0L
    } finally {
        reference.endCallWithState(state)
    }
}

/** The caller consumes the scalar in this expression. Neither the base nor a view escapes. */
@PublishedApi
internal fun tryReadFreshFastAbiInt32(receiver: IWinRTObject, baseSlot: Int, getterSlot: Int): Long {
    val owner = receiver.nativeObject.comPtr
    return owner.withCallPointer { pointer ->
        if (!owner.canUseScopedQueryInterfaceLease) return Long.MIN_VALUE
        val result = kotlin_winrt_borrowed_base_int32(
            pointer.value.toULong(), nativeVtableEntryWord(pointer, baseSlot).toULong(), getterSlot,
        )
        if (result.getIntAt(3) != 0) throwNullFastAbiBase(baseSlot)
        WinRTPlatformApi.checkSucceededRaw(result.getIntAt(2))
        result.getIntAt(0).toLong()
    }
}

/** Native compiler entry. Long.MIN_VALUE requests the original ownership-aware getter. */
@PublishedApi
internal fun tryReadFreshSecondaryInt32(receiver: IWinRTObject, iidLow: Long, iidHigh: Long, slot: Int): Long {
    val owner = receiver.nativeObject.comPtr
    return owner.withCallPointer { pointer ->
        if (!owner.canUseScopedQueryInterfaceLease) return Long.MIN_VALUE
        val result = kotlin_winrt_queried_int32_getter(pointer.value.toULong(), iidLow.toULong(), iidHigh.toULong(), slot)
        val hr = result.getIntAt(2)
        if (hr < 0) {
            val owned = result.getLongAt(0)
            if (owned == 0L && hr == KnownHResults.E_NOINTERFACE.value) {
                val iid = Guid.fromAbiWords(iidLow, iidHigh)
                throw WinRTUnsupportedOperationException("QueryInterface failed for $iid with ${KnownHResults.E_NOINTERFACE}", KnownHResults.E_NOINTERFACE)
            }
            throwQueriedGetterFailure(hr, RawAddress(owned))
        }
        result.getIntAt(0).toLong()
    }
}

internal actual fun readQueriedReferenceValue(
    unknown: RawAddress,
    interfaceId: Guid,
    valueOut: RawAddress,
): Long = kotlin_winrt_read_queried_reference_value(
    unknown.value.toULong(), interfaceId.abiLowBits.toULong(), interfaceId.abiHighBits.toULong(),
    valueOut.value.toULong(),
).toLong()

@PublishedApi
internal actual inline fun tryConsumeOwnedRuntimeClassRcw(
    pointer: RawAddress,
    expectedType: KClass<*>,
): Any? = ComWrappersSupport.tryConsumeCachedRcwForOwnedRuntimeClass(pointer, expectedType)

@PublishedApi
internal actual inline fun tryFindOwnedRuntimeClassRcwCandidate(pointer: RawAddress): Any? =
    ComWrappersSupport.findRcwCandidateForOwnedRuntimeClass(pointer)

@InternalWinRTApi
actual class NativeScope internal constructor(
    private val ownsAllocations: Boolean,
) : AutoCloseable {
    // Scalar out slots need no allocation-record collection. Shared scopes do not
    // own allocations, so they never need one either.
    private var firstAllocation: COpaquePointer? = null
    private var additionalAllocations: MutableList<COpaquePointer>? = null

    internal fun allocate(sizeBytes: Long): RawAddress {
        require(sizeBytes >= 0) { "Native allocation size must be non-negative." }
        val pointer = nativeHeap.allocArray<ByteVar>(sizeBytes.toInt()).reinterpret<COpaque>()
        if (ownsAllocations) {
            if (firstAllocation == null) {
                firstAllocation = pointer
            } else {
                val additional = additionalAllocations
                    ?: mutableListOf<COpaquePointer>().also { additionalAllocations = it }
                additional += pointer
            }
        }
        return pointer.asRawAddress()
    }

    actual override fun close() {
        if (!ownsAllocations) {
            return
        }
        additionalAllocations?.let { allocations ->
            var index = allocations.lastIndex
            while (index >= 0) {
                nativeHeap.free(allocations[index].rawValue)
                index--
            }
            allocations.clear()
        }
        firstAllocation?.let { nativeHeap.free(it.rawValue) }
        firstAllocation = null
    }
}

@InternalWinRTApi
actual open class OwnedNativeAllocation internal constructor(
    private val allocationPointer: COpaquePointer,
    private val basePointer: NativePtr,
) : AutoCloseable {
    // CsWinRT writes its unmanaged CCW records through a typed base pointer. Keep the
    // allocation's base converted once: Long.toCPointer otherwise reloads NativePtr.NULL
    // and adds a managed frame/TLS lookup to each field store on Kotlin/Native 2.4.
    actual val pointer: RawAddress
        get() = RawAddress(basePointer.toLong())

    internal actual fun writePointer(offsetBytes: Long, value: RawAddress) {
        writeInt64(offsetBytes, value.value)
    }

    internal actual fun writePointer(offsetBytes: Long, value: OwnedNativeAllocation) {
        writeInt64(offsetBytes, value.basePointer.toLong())
    }

    internal actual fun writeInt64(offsetBytes: Long, value: Long) {
        val address = basePointer + offsetBytes
        if (address.toLong() == 0L) throwNullNativePointer()
        interpretPointed<LongVar>(address).value = value
    }

    actual override fun close() {
        free(allocationPointer)
    }
}

/** Owns only native bytes, never the frame or its thread-local pool. */
internal class NativeScratchAllocation(initialAddress: Long = 0L) {
    @Volatile
    var address: Long = initialAddress
        private set

    fun allocate(sizeBytes: Long): COpaquePointer {
        require(sizeBytes in 1..Int.MAX_VALUE.toLong()) { "Native scratch allocation size is out of range." }
        val replacement = nativeHeap.allocArray<ByteVar>(sizeBytes.toInt()).reinterpret<COpaque>()
        release()
        address = replacement.rawValue.toLong()
        return replacement
    }

    fun release() {
        val pointer = address.toCPointer<ByteVar>() ?: return
        address = 0L
        nativeHeap.free(pointer.rawValue)
    }
}

/** Cleanup state contains allocation records only; frames keep their owning pool alive. */
internal class NativeScratchAllocations {
    private val allocations = mutableListOf<NativeScratchAllocation>()

    @Suppress("unused")
    private val cleaner = createCleaner(allocations) { records ->
        records.forEach { it.release() }
    }

    fun allocate(sizeBytes: Long, previous: COpaquePointer? = null): COpaquePointer {
        val allocation = if (previous == null) NativeScratchAllocation() else owner(previous.asRawAddress())
        val pointer = allocation.allocate(sizeBytes)
        if (previous == null) allocations += allocation
        return pointer
    }

    fun owner(pointer: RawAddress): NativeScratchAllocation =
        allocations.first { it.address == pointer.value }
}

@PublishedApi
internal actual class NativeScalarScratchFrame internal constructor(
    @PublishedApi internal val storage: CPointer<LongVar>,
    private val owner: MingwNativeScalarScratchFramePool,
) : AutoCloseable {
    internal val allocationOwner: NativeScratchAllocation
        get() = owner.allocationOwner(pointer)

    actual val pointer: RawAddress = storage.reinterpret<COpaque>().asRawAddress()

    private var active: Boolean = false

    internal fun acquire(clear: Boolean): NativeScalarScratchFrame {
        check(!active) { "Native scalar scratch frame is already active." }
        if (clear) {
            storage.pointed.value = 0L
        }
        active = true
        return this
    }

    actual fun consumeOwnedHString(): String {
        val handle = storage.reinterpret<COpaquePointerVar>().pointed.value.asRawAddress()
        if (PlatformAbi.isNull(handle)) {
            return ""
        }
        try {
            return nativeReadHString(handle)
        } finally {
            try {
                WinRTPlatformApi.windowsDeleteStringRaw(handle)
            } finally {
                storage.pointed.value = 0L
            }
        }
    }

    actual fun readPointer(): RawAddress =
        storage.reinterpret<COpaquePointerVar>().pointed.value.asRawAddress()

    actual fun readInt8(): Byte =
        storage.reinterpret<ByteVar>().pointed.value

    actual fun readInt16(): Short =
        storage.reinterpret<ShortVar>().pointed.value

    actual fun readInt32(): Int =
        storage.reinterpret<IntVar>().pointed.value

    actual fun readInt64(): Long =
        storage.pointed.value

    actual fun readFloat(): Float =
        storage.reinterpret<FloatVar>().pointed.value

    actual fun readDouble(): Double =
        storage.reinterpret<DoubleVar>().pointed.value

    actual override fun close() {
        if (active) {
            owner.release(this)
            active = false
        }
    }
}

internal class MingwNativeScalarScratchFramePool : NativeScratchFrameStack<NativeScalarScratchFrame>("scalar scratch") {
    private val allocations = NativeScratchAllocations()

    fun acquire(clear: Boolean): NativeScalarScratchFrame = acquireFrame { it.acquire(clear) }

    override fun createFrame(): NativeScalarScratchFrame =
        NativeScalarScratchFrame(
            storage = allocations.allocate(Long.SIZE_BYTES.toLong()).reinterpret<LongVar>(),
            owner = this,
        )

    internal fun allocationOwner(pointer: RawAddress): NativeScratchAllocation = allocations.owner(pointer)
}

@ThreadLocal
private object NativeScalarScratchFrames {
    val pool = MingwNativeScalarScratchFramePool()
}

@PublishedApi
internal actual fun acquireNativeScalarScratchFrame(clear: Boolean): NativeScalarScratchFrame =
    NativeScalarScratchFrames.pool.acquire(clear)

@PublishedApi
internal actual class NativeStructScratchFrame internal constructor(
    private val owner: MingwNativeStructScratchFramePool,
) : AutoCloseable {
    internal val allocationOwner: NativeScratchAllocation
        get() = owner.allocationOwner(pointer)

    private var allocation: COpaquePointer? = null
    private var capacityBytes: Long = 0L
    private var active: Boolean = false

    actual val pointer: RawAddress
        get() = checkNotNull(allocation) { "Native struct scratch frame has no active allocation." }.asRawAddress()

    internal fun acquire(
        sizeBytes: Long,
        alignmentBytes: Long,
        clear: Boolean,
    ): NativeStructScratchFrame {
        check(!active) { "Native struct scratch frame is already active." }
        require(sizeBytes > 0L) { "Native struct scratch size must be positive." }
        require(alignmentBytes > 0L) { "Native struct scratch alignment must be positive." }
        require(alignmentBytes <= 16L) {
            "Native struct scratch alignment $alignmentBytes exceeds the Windows x64 heap alignment."
        }
        if (capacityBytes < sizeBytes) {
            allocation = owner.allocate(sizeBytes, allocation)
            capacityBytes = sizeBytes
        }
        if (clear) {
            memset(checkNotNull(allocation), 0, sizeBytes.toULong())
        }
        active = true
        return this
    }

    actual fun readInt8Carrier(): Byte =
        checkNotNull(allocation).reinterpret<ByteVar>().pointed.value

    actual fun writeGuid(value: Guid) {
        val words = checkNotNull(allocation).reinterpret<LongVar>()
        words[0] = value.abiLowBits
        words[1] = value.abiHighBits
    }

    actual fun readPointerAt(offsetBytes: Long): RawAddress =
        RawAddress(interpretPointed<LongVar>(checkNotNull(allocation).rawValue + offsetBytes).value)

    actual fun writePointerAt(offsetBytes: Long, value: RawAddress) {
        interpretPointed<LongVar>(checkNotNull(allocation).rawValue + offsetBytes).value = value.value
    }

    actual fun readInt16Carrier(): Short =
        checkNotNull(allocation).reinterpret<ShortVar>().pointed.value

    actual fun readInt32Carrier(): Int =
        checkNotNull(allocation).reinterpret<IntVar>().pointed.value

    actual fun readInt64Carrier(): Long =
        checkNotNull(allocation).reinterpret<LongVar>().pointed.value

    actual override fun close() {
        if (active) {
            owner.release(this)
            active = false
        }
    }
}

internal class MingwNativeStructScratchFramePool : NativeScratchFrameStack<NativeStructScratchFrame>("struct scratch") {
    private val allocations = NativeScratchAllocations()

    fun acquire(sizeBytes: Long, alignmentBytes: Long, clear: Boolean): NativeStructScratchFrame =
        acquireFrame { it.acquire(sizeBytes, alignmentBytes, clear) }

    override fun createFrame(): NativeStructScratchFrame = NativeStructScratchFrame(owner = this)

    internal fun allocationOwner(pointer: RawAddress): NativeScratchAllocation = allocations.owner(pointer)

    internal fun allocate(sizeBytes: Long, previous: COpaquePointer?): COpaquePointer =
        allocations.allocate(sizeBytes, previous)
}

@ThreadLocal
private object NativeStructScratchFrames {
    val pool = MingwNativeStructScratchFramePool()
}

@PublishedApi
internal actual fun acquireNativeStructScratchFrame(
    sizeBytes: Long,
    alignmentBytes: Long,
    clear: Boolean,
): NativeStructScratchFrame =
    NativeStructScratchFrames.pool.acquire(sizeBytes, alignmentBytes, clear)

@PublishedApi
internal actual class NativeHStringReferenceFrame internal constructor(
    private val owner: MingwNativeHStringReferenceFramePool,
) : AutoCloseable {
    internal val allocationOwner: NativeScratchAllocation
        get() = owner.allocationOwner(pointer = base)

    private var allocation: COpaquePointer? = null
    private var base: RawAddress = RawAddress.Null
    private var capacityBytes: Long = 0L
    private var pinnedValue: String? = null
    private var active: Boolean = false

    actual var handle: RawAddress = RawAddress.Null

    actual val utf16Chars: RawAddress
        get() = pinnedValue?.nativeAddressOf(0).asRawAddress()

    actual val header: RawAddress
        get() = RawAddress(base.value + hStringHeaderOffsetBytes)

    actual val transientOut: RawAddress
        get() = base

    internal fun acquire(value: String): NativeHStringReferenceFrame {
        check(!active) { "Native HSTRING reference frame is already active." }
        handle = RawAddress.Null
        ensureCapacity(hStringFrameSizeBytes)
        // Use the same terminated backing storage as the scoped fast-pass path.
        pinnedValue = if (value.isEmpty()) null else winRTPinString(value, value.length)
        active = true
        return this
    }

    actual fun initializeReference(length: Int) {
        check(active) { "Native HSTRING reference frame is not active." }
        require(length >= 0) { "HSTRING length must be non-negative." }
        if (length == 0) {
            handle = RawAddress.Null
        } else {
            // Matches the fast-pass HSTRING header used by Windows SDK C++/WinRT base.h.
            val headerFields = header.asCPointer<IntVar>()
            headerFields[0] = hStringReferenceFlag
            headerFields[1] = length
            RawAddress(header.value + hStringBufferOffsetBytes)
                .asCPointer<COpaquePointerVar>()
                .pointed.value = utf16Chars.toOpaquePointer()
            handle = header
        }
        base.asNativePointed<COpaquePointerVar>().value = null
    }

    actual override fun close() {
        if (active) {
            owner.release(this)
            pinnedValue = null
            active = false
        }
    }

    private fun ensureCapacity(requiredBytes: Long) {
        if (capacityBytes >= requiredBytes) {
            return
        }
        require(requiredBytes <= Int.MAX_VALUE.toLong()) {
            "Native HSTRING reference frame exceeds the supported allocation size."
        }
        var newCapacity = maxOf(hStringInitialFrameSizeBytes, capacityBytes)
        while (newCapacity < requiredBytes) {
            newCapacity = minOf(newCapacity * 2L, Int.MAX_VALUE.toLong())
        }
        allocation = owner.allocate(newCapacity, allocation)
        base = requireNotNull(allocation).asRawAddress()
        capacityBytes = newCapacity
        memset(base.toOpaquePointer(), 0, capacityBytes.toULong())
    }
}

internal class MingwNativeHStringReferenceFramePool : NativeScratchFrameStack<NativeHStringReferenceFrame>("HSTRING reference") {
    private val allocations = NativeScratchAllocations()

    fun acquire(value: String): NativeHStringReferenceFrame = acquireFrame { it.acquire(value) }

    override fun createFrame(): NativeHStringReferenceFrame = NativeHStringReferenceFrame(owner = this)

    internal fun allocationOwner(pointer: RawAddress): NativeScratchAllocation = allocations.owner(pointer)

    internal fun allocate(sizeBytes: Long, previous: COpaquePointer?): COpaquePointer =
        allocations.allocate(sizeBytes, previous)
}

@ThreadLocal
private object NativeHStringReferenceFrames {
    val pool = MingwNativeHStringReferenceFramePool()
}

internal actual fun acquireNativeHStringReferenceFrame(value: String): NativeHStringReferenceFrame =
    NativeHStringReferenceFrames.pool.acquire(value)

internal actual inline fun acquireScopedNativeHStringReferenceFrame(
    value: String,
    length: Int,
    copyToScratch: Boolean,
): RawAddress {
    val frame = acquireScopedNativeHStringFrame()
    return try {
        val chars = if (copyToScratch) {
            check(length in 1 until scopedHStringScratchUnits)
            val scratch = scopedNativeHStringReferenceScratch(frame)
            val text = scratch.asCPointer<UShortVar>()
            for (i in 0 until length) text[i] = value[i].code.toUShort()
            text[length] = 0u
            scratch
        } else {
            winRTStringAddress(value, length)
        }
        initializeScopedNativeHStringFrame(frame, chars, length)
        frame
    } catch (error: Throwable) {
        releaseScopedNativeHStringFrame(frame)
        throw error
    }
}

internal actual inline fun scopedNativeHStringReferenceHandle(
    frame: RawAddress,
    length: Int,
): RawAddress =
    if (length == 0) RawAddress.Null else RawAddress(frame.value + scopedNativeHStringHeaderOffsetBytes)

internal actual inline fun scopedNativeHStringReferenceOut(frame: RawAddress): RawAddress =
    RawAddress(frame.value + scopedNativeHStringResultOffsetBytes)

internal actual inline fun scopedNativeHStringReferenceScratch(frame: RawAddress): RawAddress =
    RawAddress(frame.value + scopedNativeHStringHeaderOffsetBytes + hStringHeaderSizeBytes)

internal actual inline fun releaseScopedNativeHStringReferenceFrame(frame: RawAddress) {
    releaseScopedNativeHStringFrame(frame)
}

@PublishedApi
internal fun acquireScopedNativeHStringFrame(): RawAddress {
    val index = ScopedNativeHStringFrames.index
    val pool = scopedNativeHStringFlsGetValue(index).toCPointer<LongVar>() ?: createScopedNativeHStringPool(index)
    val depth = pool[scopedNativeHStringPoolDepthWord].toInt()
    val frame = if (depth < scopedNativeHStringEmbeddedFrameCount) {
        RawAddress(
            pool.rawValue.toLong() +
                (scopedNativeHStringEmbeddedFramesWord + depth * scopedNativeHStringFrameWordCount) *
                Long.SIZE_BYTES,
        )
    } else {
        acquireScopedNativeHStringOverflowFrame(pool, depth)
    }
    pool[scopedNativeHStringPoolDepthWord] = (depth + 1).toLong()
    return frame
}

@RetainNativeEntry @NoNativeInline
private fun acquireScopedNativeHStringOverflowFrame(pool: CPointer<LongVar>, depth: Int): RawAddress {
    val overflowIndex = depth - scopedNativeHStringEmbeddedFrameCount
    val frames = ensureScopedNativeHStringOverflowCapacity(pool, overflowIndex)
    val overflowFrame = frames[overflowIndex]
        ?: nativeHeap.allocArray<LongVar>(scopedNativeHStringFrameWordCount).also { created ->
            memset(created, 0, scopedNativeHStringFrameSizeBytes.toULong())
            created[scopedNativeHStringFrameOwnerWord] = pool.rawValue.toLong()
            frames[overflowIndex] = created.reinterpret<COpaque>()
        }.reinterpret<COpaque>()
    return RawAddress(overflowFrame.rawValue.toLong())
}

@PublishedApi
internal fun initializeScopedNativeHStringFrame(
    frame: RawAddress,
    chars: RawAddress,
    length: Int,
): RawAddress {
    val frameWords = frame.value.toCPointer<LongVar>()
        ?: error("Native HSTRING scope has no frame storage.")
    frameWords[scopedNativeHStringFrameResultWord] = 0L
    if (length == 0) {
        return RawAddress.Null
    }
    frameWords[scopedNativeHStringFrameHeaderWord] =
        (length.toLong() shl Int.SIZE_BITS) or hStringReferenceFlag.toLong()
    frameWords[scopedNativeHStringFrameHeaderWord + 1] = 0L
    frameWords[scopedNativeHStringFrameHeaderWord + 2] = chars.value
    return RawAddress(frame.value + scopedNativeHStringHeaderOffsetBytes)
}

@PublishedApi
internal fun releaseScopedNativeHStringFrame(frame: RawAddress) {
    val frameWords = frame.value.toCPointer<LongVar>()
        ?: error("Native HSTRING scope has no frame storage.")
    val pool = frameWords[scopedNativeHStringFrameOwnerWord].toCPointer<LongVar>()
        ?: error("Native HSTRING scope has no owning pool.")
    val depth = pool[scopedNativeHStringPoolDepthWord].toInt()
    check(depth > 0) { "Native HSTRING scope depth is invalid." }
    val expectedFrame = if (depth <= scopedNativeHStringEmbeddedFrameCount) {
        pool.rawValue.toLong() +
            (scopedNativeHStringEmbeddedFramesWord + (depth - 1) * scopedNativeHStringFrameWordCount) *
            Long.SIZE_BYTES
    } else {
        val frames = pool[scopedNativeHStringPoolOverflowFramesWord]
            .toCPointer<COpaquePointerVar>()
            ?: error("Native HSTRING scope has no overflow frame index.")
        frames[depth - 1 - scopedNativeHStringEmbeddedFrameCount].asRawAddress().value
    }
    check(expectedFrame == frame.value) {
        "Native HSTRING scopes must close in reverse acquisition order."
    }
    pool[scopedNativeHStringPoolDepthWord] = (depth - 1).toLong()
}

@GCUnsafeCall("FlsGetValue")
private external fun scopedNativeHStringFlsGetValue(index: UInt): Long

@RetainNativeEntry @NoNativeInline
private fun createScopedNativeHStringPool(index: UInt): CPointer<LongVar> {
    val pool = nativeHeap.allocArray<LongVar>(scopedNativeHStringPoolWordCount)
    memset(pool, 0, scopedNativeHStringPoolSizeBytes.toULong())
    repeat(scopedNativeHStringEmbeddedFrameCount) { frameIndex ->
        pool[
            scopedNativeHStringEmbeddedFramesWord +
                frameIndex * scopedNativeHStringFrameWordCount +
                scopedNativeHStringFrameOwnerWord
        ] = pool.rawValue.toLong()
    }
    if (FlsSetValue(index, pool.reinterpret<COpaque>()) == 0) {
        nativeHeap.free(pool.rawValue)
        error("FlsSetValue failed for a Native HSTRING scope pool.")
    }
    return pool
}

private fun ensureScopedNativeHStringOverflowCapacity(
    pool: CPointer<LongVar>,
    requiredIndex: Int,
): CPointer<COpaquePointerVar> {
    val currentCapacity = pool[scopedNativeHStringPoolOverflowCapacityWord].toInt()
    val currentFrames = pool[scopedNativeHStringPoolOverflowFramesWord]
        .toCPointer<COpaquePointerVar>()
    if (requiredIndex < currentCapacity) {
        return currentFrames ?: error("Native HSTRING scope has no overflow frame index.")
    }
    var newCapacity = maxOf(currentCapacity, scopedNativeHStringInitialOverflowCapacity)
    while (requiredIndex >= newCapacity) {
        check(newCapacity <= Int.MAX_VALUE / 2) { "Native HSTRING scope nesting is too deep." }
        newCapacity *= 2
    }
    val newFrames = nativeHeap.allocArray<COpaquePointerVar>(newCapacity)
    memset(newFrames, 0, (newCapacity * Long.SIZE_BYTES).toULong())
    if (currentFrames != null) {
        repeat(currentCapacity) { index -> newFrames[index] = currentFrames[index] }
        nativeHeap.free(currentFrames.rawValue)
    }
    pool[scopedNativeHStringPoolOverflowCapacityWord] = newCapacity.toLong()
    pool[scopedNativeHStringPoolOverflowFramesWord] = newFrames.rawValue.toLong()
    return newFrames
}

private fun releaseScopedNativeHStringPool(storage: COpaquePointer?) {
    val pool = storage?.reinterpret<LongVar>() ?: return
    val capacity = pool[scopedNativeHStringPoolOverflowCapacityWord].toInt()
    val frames = pool[scopedNativeHStringPoolOverflowFramesWord].toCPointer<COpaquePointerVar>()
    if (frames != null) {
        repeat(capacity) { index ->
            frames[index]?.let { frame -> nativeHeap.free(frame.rawValue) }
        }
        nativeHeap.free(frames.rawValue)
    }
    nativeHeap.free(pool.rawValue)
}

private object ScopedNativeHStringFrames {
    val index: UInt = FlsAlloc(staticCFunction(::releaseScopedNativeHStringPool)).also { value ->
        check(value != UInt.MAX_VALUE) { "FlsAlloc failed for Native HSTRING scope pools." }
    }
}

@PublishedApi
internal actual inline fun winRTPinString(value: String, length: Int): String =
    // CsWinRT MarshalString.Pinnable borrows a NUL-terminated .NET string.
    // Kotlin/Native's pinned UTF-16 storage does not promise that terminator;
    // WindowsCreateStringReference requires it even though the header carries
    // the original length. Keep the extra NUL outside that logical length.
    if (length == 0) value else (value + '\u0000').toNativePinnable()

@PublishedApi
internal const val recipeHStringBufferUnits = 64

@PublishedApi
internal actual inline fun winRTPinStringSpan(value: String, length: Int): String =
    if (length == 0) value else value.toNativePinnable()

@PublishedApi
internal actual inline fun winRTPinRecipeString(value: String, length: Int): String =
    when {
        length == 0 -> value
        length < recipeHStringBufferUnits -> value.toNativePinnable()
        else -> winRTPinString(value, length)
    }

@PublishedApi
internal actual inline fun winRTStringAddress(value: String, length: Int): RawAddress =
    if (length == 0) {
        RawAddress.Null
    } else {
        RawAddress(value.nativeAddressOf(0).rawValue.toLong())
    }

private const val hStringFrameSizeBytes: Long = hStringHeaderOffsetBytes + hStringHeaderSizeBytes
private const val hStringInitialFrameSizeBytes: Long = hStringFrameSizeBytes
private const val scopedNativeHStringPoolDepthWord: Int = 0
private const val scopedNativeHStringPoolOverflowCapacityWord: Int = 1
private const val scopedNativeHStringPoolOverflowFramesWord: Int = 2
private const val scopedNativeHStringEmbeddedFramesWord: Int = 3
private const val scopedNativeHStringEmbeddedFrameCount: Int = 4
private const val scopedNativeHStringInitialOverflowCapacity: Int = 4
private const val scopedNativeHStringFrameOwnerWord: Int = 0
private const val scopedNativeHStringFrameResultWord: Int = 1
private const val scopedNativeHStringFrameHeaderWord: Int = 2
// Owner, transient output, three HSTRING_HEADER words, and two ABI scratch words.
private const val scopedNativeHStringFrameWordCount: Int = 5 + scopedHStringScratchWords
private const val scopedNativeHStringFrameSizeBytes: Int = scopedNativeHStringFrameWordCount * Long.SIZE_BYTES
private const val scopedNativeHStringPoolWordCount: Int =
    scopedNativeHStringEmbeddedFramesWord +
        scopedNativeHStringEmbeddedFrameCount * scopedNativeHStringFrameWordCount
private const val scopedNativeHStringPoolSizeBytes: Int = scopedNativeHStringPoolWordCount * Long.SIZE_BYTES
private const val scopedNativeHStringResultOffsetBytes: Long = 8L
private const val scopedNativeHStringHeaderOffsetBytes: Long = 16L

@OptIn(kotlin.concurrent.atomics.ExperimentalAtomicApi::class)
@InternalWinRTApi
actual class NativeCallbackHandle internal constructor(
    actual val pointer: RawAddress,
    private val onClose: () -> Unit,
) : AutoCloseable {
    // Match the JVM handle and CsWinRT's atomic disposal claim: cleanup runs outside
    // the state transition and may reenter close. No recursive OS lock is needed.
    private val closed = kotlin.concurrent.atomics.AtomicInt(0)

    actual override fun close() {
        if (closed.compareAndSet(0, 1)) {
            onClose()
        }
    }
}

// Keep the entry used by already-compiled inline GUID readers.
@PublishedApi
@Suppress("NOTHING_TO_INLINE")
internal inline fun readGuidWord(address: Long): Long = readNativeWord(address)

@GCUnsafeCall("kotlin_winrt_bump_rcw_invalidation_epoch")
internal actual external fun bumpRcwInvalidationEpoch()

@GCUnsafeCall("kotlin_winrt_write_guid_words")
private external fun writeGuidWords(address: Long, low: Long, high: Long)

internal actual inline val preferDirectVectorSlots: Boolean get() = true

internal actual fun WinRTListProjection.FromAbiHelper<*>.appendProjectedString(value: String, literal: Boolean) {
    val cached = cachedInputString(value, literal)
    val bits = embeddedPointerBits
    if (bits != 0L && (cached.value != 0L || value.isEmpty())) {
        if (!changeLeases(0, 1)) beginNestedVectorCall()
        try {
            invokeLiteralHString(bits, WinRTCollectionSlots.VectorAppend, cached.value)
        } finally {
            if (!changeLeases(1, 0)) endNestedVectorCall()
            winRTKeepAlive(this)
        }
        return
    }
    appendProjectedStringSlow(value, cached)
}

internal actual fun invokeLiteralHString(bits: Long, slot: Int, input: Long) {
    val hr = winRTDirectInvokeHResultAddress(RawComPtr(bits), slot, RawAddress(input))
    if (hr < 0) throwLiteralCallFailure(hr)
}

@NoNativeInline
private fun throwLiteralCallFailure(hr: Int): Nothing = throwHResultFailure(HResult(hr), "WinRT call")

@RetainNativeEntry @NoNativeInline
private fun WinRTListProjection.FromAbiHelper<*>.appendProjectedStringSlow(value: String, cached: RawAddress) {
    if (cached.value != 0L || value.isEmpty()) return withVectorPointer { active ->
        WinRTPlatformApi.checkSucceededRaw(winRTDirectInvokeHResultAddress(active, WinRTCollectionSlots.VectorAppend, cached))
    }
    val length = value.length
    val pinned = winRTPinStringSpan(value, length)
    try {
        withVectorPointer { instance ->
            val hr = kotlin_winrt_append_string(
                instance.value.toULong(), WinRTCollectionSlots.VectorAppend,
                winRTStringAddress(pinned, length).value.toULong(), length.toUInt(),
            )
            if (hr < 0) throwHResultFailure(HResult(hr), "WinRT call")
        }
    } finally {
        winRTKeepAlive(pinned)
    }
}

internal actual inline fun readPackedInt32Array(
    data: RawAddress, length: Int, project: (Int) -> Any?,
): Array<Any?> {
    val result = arrayOfNulls<Any?>(length)
    if (length == 0) return result
    val source = data.asCPointer<IntVar>()
    for (index in result.indices) result[index] = project(source[index])
    return result
}

private fun copyPackedArrayBytes(source: CPointer<*>, destination: RawAddress, size: Int, width: Int) {
    platform.posix.memcpy(destination.asCPointer<ByteVar>(), source, size.toULong() * width.toULong())
}

internal actual fun copyPackedArrayToAbi(values: ByteArray, destination: RawAddress) {
    values.usePinned { copyPackedArrayBytes(it.addressOf(0), destination, values.size, Byte.SIZE_BYTES) }
}

internal actual fun copyPackedArrayToAbi(values: ShortArray, destination: RawAddress) {
    values.usePinned { copyPackedArrayBytes(it.addressOf(0), destination, values.size, Short.SIZE_BYTES) }
}

internal actual fun copyPackedArrayToAbi(values: IntArray, destination: RawAddress) {
    values.usePinned { copyPackedArrayBytes(it.addressOf(0), destination, values.size, Int.SIZE_BYTES) }
}

internal actual fun copyPackedArrayToAbi(values: LongArray, destination: RawAddress) {
    values.usePinned { copyPackedArrayBytes(it.addressOf(0), destination, values.size, Long.SIZE_BYTES) }
}

internal actual fun copyPackedArrayToAbi(values: FloatArray, destination: RawAddress) {
    values.usePinned { copyPackedArrayBytes(it.addressOf(0), destination, values.size, Float.SIZE_BYTES) }
}

internal actual fun copyPackedArrayToAbi(values: DoubleArray, destination: RawAddress) {
    values.usePinned { copyPackedArrayBytes(it.addressOf(0), destination, values.size, Double.SIZE_BYTES) }
}

internal actual fun copyPackedArrayToAbi(values: CharArray, destination: RawAddress) {
    values.usePinned { copyPackedArrayBytes(it.addressOf(0), destination, values.size, Char.SIZE_BYTES) }
}

internal actual fun copyPackedArrayToAbi(values: BooleanArray, destination: RawAddress) {
    val target = destination.asCPointer<ByteVar>()
    for (index in values.indices) target[index] = if (values[index]) 1 else 0
}

@Suppress("NOTHING_TO_INLINE")
@InternalWinRTApi
actual object PlatformAbi {
    actual val nullPointer: RawAddress get() = RawAddress.Null
    actual val nullComPtr: RawComPtr get() = RawComPtr.Null

    actual fun confinedScope(): NativeScope = NativeScope(ownsAllocations = true)

    actual fun sharedScope(): NativeScope = NativeScope(ownsAllocations = false)

    actual fun isNull(pointer: RawAddress): Boolean = pointer.value == 0L

    actual fun isNull(pointer: RawComPtr): Boolean = pointer.value == 0L

    actual fun allocatePointerSlot(scope: NativeScope): RawAddress =
        allocateBytes(scope, sizeOf<COpaquePointerVar>())

    actual fun allocateInt8Slot(scope: NativeScope): RawAddress =
        allocateBytes(scope, sizeOf<ByteVar>())

    actual fun allocateInt32Slot(scope: NativeScope): RawAddress =
        allocateBytes(scope, sizeOf<IntVar>())

    actual fun allocateInt64Slot(scope: NativeScope): RawAddress =
        allocateBytes(scope, sizeOf<LongVar>())

    actual fun allocateDoubleSlot(scope: NativeScope): RawAddress =
        allocateBytes(scope, sizeOf<DoubleVar>())

    actual fun allocateBytes(scope: NativeScope, sizeBytes: Long): RawAddress =
        scope.allocate(sizeBytes).also { zeroBytes(it, sizeBytes) }

    actual fun allocateBytes(scope: NativeScope, sizeBytes: Long, alignmentBytes: Long): RawAddress =
        allocateBytes(scope, sizeBytes)

    actual fun allocatePointerArray(scope: NativeScope, size: Int): RawAddress =
        allocateBytes(scope, size.toLong() * sizeOf<COpaquePointerVar>())

    actual fun allocateUtf16(scope: NativeScope, value: String, nulTerminated: Boolean): RawAddress {
        val length = value.length + if (nulTerminated) 1 else 0
        val pointer = allocateBytes(scope, length.toLong() * sizeOf<UShortVar>())
        val chars = pointer.asCPointer<UShortVar>()
        var index = 0
        while (index < value.length) {
            chars[index] = value[index].code.toUShort()
            index += 1
        }
        if (nulTerminated) {
            chars[value.length] = 0u
        }
        return pointer
    }

    actual inline fun slice(pointer: RawAddress, offsetBytes: Long, sizeBytes: Long): RawAddress =
        RawAddress(pointer.value + offsetBytes)

    actual fun readPointer(slot: RawAddress): RawAddress =
        RawAddress(checkedNativeWord(slot.value))

    actual fun readPointerAt(array: RawAddress, index: Int): RawAddress =
        array.asCPointer<COpaquePointerVar>()[index].asRawAddress()

    actual fun readBytes(address: RawAddress, size: Int): ByteArray {
        require(size >= 0)
        if (size == 0) return byteArrayOf()
        val source = address.asCPointer<ByteVar>()
        return ByteArray(size).also { bytes ->
            bytes.usePinned { memcpy(it.addressOf(0), source, size.toULong()) }
        }
    }

    actual inline fun readInt8(slot: RawAddress): Byte =
        slot.asNativePointed<ByteVar>().value

    actual inline fun readInt16(slot: RawAddress): Short =
        slot.asNativePointed<ShortVar>().value

    actual inline fun readInt32(slot: RawAddress): Int =
        slot.asNativePointed<IntVar>().value

    actual inline fun readInt64(slot: RawAddress): Long = checkedNativeWord(slot.value)

    actual inline fun readDouble(slot: RawAddress): Double =
        slot.asNativePointed<DoubleVar>().value

    actual inline fun readFloat(slot: RawAddress): Float =
        slot.asNativePointed<FloatVar>().value

    actual inline fun readChar16(slot: RawAddress): Char =
        slot.asNativePointed<UShortVar>().value.toInt().toChar()

    actual fun readUtf16(pointer: RawAddress, length: Int): String {
        if (length == 0) {
            return ""
        }
        return pointer.asCPointer<UShortVar>().toLengthAwareKString(length)
    }

    actual fun readHString(handle: RawAddress): String {
        return nativeReadHString(handle)
    }

    actual inline fun readGuid(pointer: RawAddress): Guid {
        val address = pointer.value
        if (address == 0L) throwNullNativePointer()
        return Guid.fromAbiWords(readGuidWord(address), readGuidWord(address + Long.SIZE_BYTES))
    }

    actual fun writePointer(slot: RawAddress, value: RawAddress) {
        slot.asNativePointed<LongVar>().value = value.value
    }

    actual fun writePointer(slot: RawAddress, offsetBytes: Long, value: RawAddress) {
        writePointer(slice(slot, offsetBytes, sizeOf<COpaquePointerVar>()), value)
    }

    actual inline fun writeInt8(slot: RawAddress, value: Byte) {
        slot.asNativePointed<ByteVar>().value = value
    }

    actual inline fun writeInt16(slot: RawAddress, value: Short) {
        slot.asNativePointed<ShortVar>().value = value
    }

    actual inline fun writeInt32(slot: RawAddress, value: Int) {
        slot.asNativePointed<IntVar>().value = value
    }

    actual inline fun writeInt32(slot: RawAddress, offsetBytes: Long, value: Int) {
        writeInt32(slice(slot, offsetBytes, sizeOf<IntVar>()), value)
    }

    actual inline fun writeInt64(slot: RawAddress, value: Long) {
        slot.asNativePointed<LongVar>().value = value
    }

    actual inline fun writeDouble(slot: RawAddress, value: Double) {
        slot.asNativePointed<DoubleVar>().value = value
    }

    actual inline fun writeFloat(slot: RawAddress, value: Float) {
        slot.asNativePointed<FloatVar>().value = value
    }

    actual inline fun writeChar16(slot: RawAddress, value: Char) {
        slot.asNativePointed<UShortVar>().value = value.code.toUShort()
    }

    actual fun writeGuid(pointer: RawAddress, value: Guid) {
        val address = pointer.value
        if (address == 0L) throwNullNativePointer()
        writeGuidWords(address, value.abiLowBits, value.abiHighBits)
    }

    actual fun writeGuid(pointer: RawAddress, offsetBytes: Long, value: Guid) {
        writeGuid(slice(pointer, offsetBytes, Guid.BYTE_SIZE.toLong()), value)
    }

    actual fun writePointerAt(array: RawAddress, index: Int, value: RawAddress) {
        array.asCPointer<COpaquePointerVar>()[index] = value.toOpaquePointer()
    }

    actual fun allocateBytesOwned(sizeBytes: Long, alignmentBytes: Long): OwnedNativeAllocation {
        val allocation = allocateUninitializedBytesOwned(sizeBytes, alignmentBytes)
        zeroBytes(allocation.pointer, sizeBytes)
        return allocation
    }

    actual fun zeroBytes(pointer: RawAddress, sizeBytes: Long) {
        memset(pointer.toOpaquePointer(), 0, sizeBytes.toULong())
    }
}

internal actual fun allocateUninitializedBytesOwned(
    sizeBytes: Long,
    alignmentBytes: Long,
): OwnedNativeAllocation = allocateUninitializedBytesOwned(sizeBytes, alignmentBytes, ::OwnedNativeAllocation)

internal inline fun <T : OwnedNativeAllocation> allocateUninitializedBytesOwned(
    sizeBytes: Long,
    alignmentBytes: Long,
    createOwner: (COpaquePointer, NativePtr) -> T,
): T {
    require(sizeBytes >= 0L) { "Owned native allocation size cannot be negative: $sizeBytes." }
    require(alignmentBytes > 0L && alignmentBytes and (alignmentBytes - 1L) == 0L) {
        "Owned native allocation alignment must be a positive power of two: $alignmentBytes."
    }

    // CsWinRT's DispatcherQueueProxyHandler uses NativeMemory.Alloc and initializes
    // its ABI fields before publication. nativeHeap.allocArray also clears storage,
    // even for this uninitialized contract, and adds _aligned_malloc bookkeeping.
    // Win64 malloc already guarantees 16-byte alignment; retain the original base
    // only when a caller needs stricter alignment. Pair it with free, not nativeHeap.
    val visibleSizeBytes = maxOf(sizeBytes, 1L)
    val paddingBytes = if (alignmentBytes <= 16L) 0L else alignmentBytes - 1L
    if (visibleSizeBytes > Long.MAX_VALUE - paddingBytes) throw ArithmeticException("long overflow")
    val allocationSizeBytes = visibleSizeBytes + paddingBytes
    val allocation = malloc(allocationSizeBytes.toULong())
        ?: throw OutOfMemoryError("Unable to allocate $allocationSizeBytes bytes of native memory.")
    val allocationAddress = allocation.rawValue.toLong()
    val alignedAddress = (allocationAddress + paddingBytes) and -alignmentBytes
    try {
        return createOwner(allocation, allocation.rawValue + (alignedAddress - allocationAddress))
    } catch (failure: Throwable) {
        // The new owner may need to allocate a stable GC root before it can accept the native bytes.
        free(allocation)
        throw failure
    }
}

@PublishedApi
internal inline fun nativeReadHString(handle: RawAddress): String =
    withHStringChars(handle, "") { chars, length -> chars.toLengthAwareKString(length) }

@PublishedApi
internal inline fun <T> withHStringChars(handle: RawAddress, empty: T, decode: (CPointer<UShortVar>, Int) -> T): T {
    if (handle.value == 0L) {
        return empty
    }
    val length = RawAddress(handle.value + hStringLengthOffsetBytes)
        .asCPointer<IntVar>()
        .pointed.value
    require(length >= 0) { "HSTRING length exceeds the supported Kotlin String size." }
    if (length == 0) {
        return empty
    }
    val utf16 = RawAddress(handle.value + hStringBufferOffsetBytes)
        .asCPointer<COpaquePointerVar>()
        .pointed.value
        ?.reinterpret<UShortVar>()
        ?: error("Non-empty HSTRING has a null UTF-16 buffer.")
    return decode(utf16, length)
}

internal actual fun OwnedNativeAllocation.writeTerminatedUtf16(offset: Long, value: String) {
    val target = RawAddress(pointer.value + offset)
    val bytes = value.length.toLong() * Char.SIZE_BYTES
    if (bytes != 0L) {
        val pinned = winRTPinStringSpan(value, value.length)
        try {
            memcpy(target.toOpaquePointer(), winRTStringAddress(pinned, value.length).toOpaquePointer(), bytes.toULong())
        } finally {
            winRTKeepAlive(pinned)
        }
    }
    PlatformAbi.writeChar16(RawAddress(target.value + bytes), '\u0000')
}

@Suppress("NOTHING_TO_INLINE")
internal actual inline fun writeOwnedHString(slot: RawAddress, value: String) {
    // Resolve the pointer before acquiring the HSTRING. Only the Win64 store follows.
    val output = slot.asNativePointed<LongVar>()
    output.value = createOwnedHString(value).value
}

internal actual fun createOwnedHString(value: String): RawAddress {
    if (value.isEmpty()) return RawAddress.Null
    // CsWinRT HStringMarshaller.ConvertToUnmanaged pins UTF-16 only for
    // WindowsCreateString. Unlike a fast-pass reference, this API does not
    // need a trailing NUL, and the returned HSTRING owns a separate copy.
    val pinnedValue = value.toNativePinnable()
    try {
        return WinRTPlatformApi.createOwnedString(winRTStringAddress(pinnedValue, value.length), value.length)
    } finally {
        winRTKeepAlive(pinnedValue)
    }
}

@PublishedApi
internal actual fun consumeOwnedHString(handle: RawAddress): String {
    if (handle.value == 0L) {
        return ""
    }
    try {
        return nativeReadHString(handle)
    } finally {
        WinRTPlatformApi.windowsDeleteStringRaw(handle)
    }
}

@PublishedApi
internal actual inline fun winRTConsumeOwnedHStringScalarResult(
    handleBits: Long,
    hResult: Int,
    checkHResult: Boolean,
): String {
    val handle = RawAddress(handleBits)
    if (checkHResult && hResult < 0) {
        if (handle.value != 0L) {
            windowsDeleteStringDirect(handleBits)
        }
        HResult(hResult).requireSuccess("WinRT call")
    }
    if (handleBits == 0L) {
        return ""
    }
    try {
        return nativeReadHString(handle)
    } finally {
        windowsDeleteStringDirect(handleBits)
    }
}

@GCUnsafeCall("CreateStringFromUtf16")
@PublishedApi
internal external fun CPointer<UShortVar>.toLengthAwareKString(length: Int): String

@GCUnsafeCall("WindowsDeleteString")
@PublishedApi
internal external fun windowsDeleteStringDirect(handle: Long): Int

@GCUnsafeCall("Kotlin_Interop_pinnable")
@PublishedApi
internal external fun <T> T.toNativePinnable(): T

@GCUnsafeCall("Kotlin_Arrays_getStringAddressOfElement")
@PublishedApi
internal external fun String.nativeAddressOf(index: Int): CPointer<COpaque>

private fun RawAddress.toOpaquePointer(): COpaquePointer? =
    if (value == 0L) {
        null
    } else {
        value.toNativeCPointer<COpaque>()
    }

@PublishedApi
internal inline fun <reified T : CPointed> RawAddress.asCPointer(): CPointer<T> =
    value.toNativeCPointer<T>() ?: throwNullNativePointer()

@PublishedApi
@kotlin.native.NoInline
internal fun throwNullNativePointer(): Nothing =
    error("Cannot dereference a null native pointer.")

@InternalWinRTApi
actual object WinRTPlatformApi {
    init {
        if (kotlin.native.Platform.isDebugBinary) {
            io.github.composefluent.winrt.runtime.nativeapi.kotlin_winrt_retain_debug_api()
        }
    }

    private val combaseModule by lazy {
        LoadLibraryA("combase.dll")
    }

    private val ole32Module by lazy {
        LoadLibraryA("ole32.dll")
    }

    private val oleaut32Module by lazy {
        LoadLibraryA("oleaut32.dll")
    }

    private val kernel32Module by lazy {
        LoadLibraryA("kernel32.dll")
    }

    private val coInitializeExProc: CPointer<CFunction<(COpaquePointer?, UInt) -> Int>>? by lazy {
        GetProcAddress(ole32Module, "CoInitializeEx")?.reinterpret()
    }

    private val coUninitializeProc: CPointer<CFunction<() -> Unit>>? by lazy {
        GetProcAddress(ole32Module, "CoUninitialize")?.reinterpret()
    }

    private val coIncrementMtaUsageProc: CPointer<CFunction<(COpaquePointer?) -> Int>>? by lazy {
        GetProcAddress(ole32Module, "CoIncrementMTAUsage")?.reinterpret()
            ?: GetProcAddress(combaseModule, "CoIncrementMTAUsage")?.reinterpret()
    }

    private val coDecrementMtaUsageProc: CPointer<CFunction<(COpaquePointer?) -> Int>>? by lazy {
        GetProcAddress(ole32Module, "CoDecrementMTAUsage")?.reinterpret()
            ?: GetProcAddress(combaseModule, "CoDecrementMTAUsage")?.reinterpret()
    }

    private val coCreateFreeThreadedMarshalerProc: CPointer<CFunction<(COpaquePointer?, COpaquePointer?) -> Int>>? by lazy {
        GetProcAddress(ole32Module, "CoCreateFreeThreadedMarshaler")?.reinterpret()
            ?: GetProcAddress(combaseModule, "CoCreateFreeThreadedMarshaler")?.reinterpret()
    }

    private val coCreateInstanceProc:
        CPointer<CFunction<(COpaquePointer?, COpaquePointer?, UInt, COpaquePointer?, COpaquePointer?) -> Int>>? by lazy {
            GetProcAddress(ole32Module, "CoCreateInstance")?.reinterpret()
                ?: GetProcAddress(combaseModule, "CoCreateInstance")?.reinterpret()
        }

    private val setErrorInfoProc: CPointer<CFunction<(UInt, COpaquePointer?) -> Int>>? by lazy {
        GetProcAddress(oleaut32Module, "SetErrorInfo")?.reinterpret()
    }

    private val sysAllocStringLenProc: CPointer<CFunction<(COpaquePointer?, UInt) -> COpaquePointer?>>? by lazy {
        GetProcAddress(oleaut32Module, "SysAllocStringLen")?.reinterpret()
    }

    private val sysFreeStringProc: CPointer<CFunction<(COpaquePointer?) -> Unit>>? by lazy {
        GetProcAddress(oleaut32Module, "SysFreeString")?.reinterpret()
    }

    private val sysStringLenProc: CPointer<CFunction<(COpaquePointer?) -> UInt>>? by lazy {
        GetProcAddress(oleaut32Module, "SysStringLen")?.reinterpret()
    }

    private val winRTErrorModule by lazy {
        sequenceOf(
            "api-ms-win-core-winrt-error-l1-1-1.dll",
            "api-ms-win-core-winrt-error-l1-1-0.dll",
        ).mapNotNull { moduleName -> LoadLibraryA(moduleName) }
            .firstOrNull()
    }

    private val getRestrictedErrorInfoProc: CPointer<CFunction<(COpaquePointer?) -> Int>>? by lazy {
        GetProcAddress(winRTErrorModule, "GetRestrictedErrorInfo")?.reinterpret()
            ?: GetProcAddress(combaseModule, "GetRestrictedErrorInfo")?.reinterpret()
    }

    private val setRestrictedErrorInfoProc: CPointer<CFunction<(COpaquePointer?) -> Int>>? by lazy {
        GetProcAddress(winRTErrorModule, "SetRestrictedErrorInfo")?.reinterpret()
            ?: GetProcAddress(combaseModule, "SetRestrictedErrorInfo")?.reinterpret()
    }

    private val roReportUnhandledErrorProc: CPointer<CFunction<(COpaquePointer?) -> Int>>? by lazy {
        GetProcAddress(winRTErrorModule, "RoReportUnhandledError")?.reinterpret()
            ?: GetProcAddress(combaseModule, "RoReportUnhandledError")?.reinterpret()
    }

    private val roInitializeProc: CPointer<CFunction<(Int) -> Int>>? by lazy {
        GetProcAddress(combaseModule, "RoInitialize")?.reinterpret()
    }

    private val roUninitializeProc: CPointer<CFunction<() -> Unit>>? by lazy {
        GetProcAddress(combaseModule, "RoUninitialize")?.reinterpret()
    }

    private val roGetActivationFactoryProc: CPointer<CFunction<(COpaquePointer?, COpaquePointer?, COpaquePointer?) -> Int>>? by lazy {
        GetProcAddress(combaseModule, "RoGetActivationFactory")?.reinterpret()
    }

    private val roGetAgileReferenceProc:
        CPointer<CFunction<(Int, COpaquePointer?, COpaquePointer?, COpaquePointer?) -> Int>>? by lazy {
            GetProcAddress(combaseModule, "RoGetAgileReference")?.reinterpret()
        }

    private val coTaskMemAllocProc: CPointer<CFunction<(ULong) -> COpaquePointer?>>? by lazy {
        GetProcAddress(ole32Module, "CoTaskMemAlloc")?.reinterpret()
    }

    private val getModuleHandleExWProc: CPointer<CFunction<(UInt, COpaquePointer?, COpaquePointer?) -> Int>>? by lazy {
        GetProcAddress(kernel32Module, "GetModuleHandleExW")?.reinterpret()
    }

    private val windowsCreateStringProc: CPointer<CFunction<(COpaquePointer?, UInt, COpaquePointer?) -> Int>>? by lazy {
        GetProcAddress(combaseModule, "WindowsCreateString")?.reinterpret()
    }

    private val windowsCreateStringReferenceProc:
        CPointer<CFunction<(COpaquePointer?, UInt, COpaquePointer?, COpaquePointer?) -> Int>>? by lazy {
            GetProcAddress(combaseModule, "WindowsCreateStringReference")?.reinterpret()
        }

    private val windowsGetStringRawBufferProc:
        CPointer<CFunction<(COpaquePointer?, COpaquePointer?) -> COpaquePointer?>>? by lazy {
            GetProcAddress(combaseModule, "WindowsGetStringRawBuffer")?.reinterpret()
        }

    actual fun roGetActivationFactoryRaw(runtimeClassId: RawAddress, interfaceId: Guid): NativePointerResult =
        PlatformAbi.confinedScope().use { scope ->
            val interfaceIdPointer = PlatformAbi.allocateBytes(scope, Guid.BYTE_SIZE.toLong())
            val resultOut = PlatformAbi.allocatePointerSlot(scope)
            PlatformAbi.writeGuid(interfaceIdPointer, interfaceId)
            val hResult = roGetActivationFactoryProc?.invoke(
                runtimeClassId.toOpaquePointer(),
                interfaceIdPointer.toOpaquePointer(),
                resultOut.toOpaquePointer(),
            ) ?: KnownHResults.E_NOTIMPL.value
            NativePointerResult(hResult, PlatformAbi.readPointer(resultOut))
        }

    actual fun queryInterfaceRaw(unknown: RawAddress, interfaceId: Guid): NativePointerResult =
        withQueryInterfaceResult(unknown, interfaceId, ::NativePointerResult)

    actual fun addRefRaw(unknown: RawAddress): UInt =
        invokeUnknownRefCountMethod(unknown, IUnknownVftblSlots.AddRef)

    actual inline fun releaseRaw(unknown: RawAddress): UInt {
        if (unknown.value == 0L) nativeNullComObjectPointer()
        // Ordinary cinterop transition: final Release can reenter Kotlin.
        val count = kotlin_winrt_release_fast(unknown.value.toULong())
        if (count < 0) {
            if (count == -1L) nativeNullComVtable()
            nativeNullComVtableSlot(IUnknownVftblSlots.Release)
        }
        return count.toUInt()
    }

    actual fun dllGetActivationFactoryRaw(
        getActivationFactoryProc: RawAddress,
        runtimeClassId: RawAddress,
    ): NativePointerResult =
        PlatformAbi.confinedScope().use { scope ->
            val resultOut = PlatformAbi.allocatePointerSlot(scope)
            val proc = getActivationFactoryProc.asCFunction<(COpaquePointer?, COpaquePointer?) -> Int>()
            val hResult = proc.invoke(runtimeClassId.toOpaquePointer(), resultOut.toOpaquePointer())
            NativePointerResult(hResult, PlatformAbi.readPointer(resultOut))
        }

    actual fun coCreateInstanceRaw(classId: Guid, interfaceId: Guid, classContext: Int): NativePointerResult =
        PlatformAbi.confinedScope().use { scope ->
            val classIdPointer = PlatformAbi.allocateBytes(scope, Guid.BYTE_SIZE.toLong())
            val interfaceIdPointer = PlatformAbi.allocateBytes(scope, Guid.BYTE_SIZE.toLong())
            val resultOut = PlatformAbi.allocatePointerSlot(scope)
            PlatformAbi.writeGuid(classIdPointer, classId)
            PlatformAbi.writeGuid(interfaceIdPointer, interfaceId)
            val hResult = coCreateInstanceProc?.invoke(
                classIdPointer.toOpaquePointer(),
                null,
                classContext.toUInt(),
                interfaceIdPointer.toOpaquePointer(),
                resultOut.toOpaquePointer(),
            ) ?: KnownHResults.E_NOTIMPL.value
            NativePointerResult(hResult, PlatformAbi.readPointer(resultOut))
        }

    actual fun coInitializeExRaw(apartmentType: ApartmentType): Int {
        return coInitializeExProc?.invoke(null, apartmentType.coInitializeFlags.toUInt())
            ?: KnownHResults.E_NOTIMPL.value
    }

    actual fun coUninitializeRaw() {
        coUninitializeProc?.invoke()
    }

    actual fun roInitializeRaw(apartmentType: ApartmentType): Int {
        return roInitializeProc?.invoke(apartmentType.roInitializeType) ?: KnownHResults.E_NOTIMPL.value
    }

    actual fun roUninitializeRaw() {
        roUninitializeProc?.invoke()
    }

    actual fun coIncrementMtaUsageRaw(): NativePointerResult =
        PlatformAbi.confinedScope().use { scope ->
            val cookieOut = PlatformAbi.allocatePointerSlot(scope)
            val hResult = coIncrementMtaUsageProc?.invoke(cookieOut.toOpaquePointer())
                ?: KnownHResults.E_NOTIMPL.value
            NativePointerResult(hResult, PlatformAbi.readPointer(cookieOut))
        }

    actual fun coDecrementMtaUsageRaw(cookie: RawAddress): Int =
        coDecrementMtaUsageProc?.invoke(cookie.toOpaquePointer()) ?: KnownHResults.E_NOTIMPL.value

    actual fun roGetAgileReferenceRaw(unknown: RawAddress, interfaceId: Guid): NativePointerResult =
        PlatformAbi.confinedScope().use { scope ->
            val interfaceIdPointer = PlatformAbi.allocateBytes(scope, Guid.BYTE_SIZE.toLong())
            val resultOut = PlatformAbi.allocatePointerSlot(scope)
            PlatformAbi.writeGuid(interfaceIdPointer, interfaceId)
            val hResult = roGetAgileReferenceProc?.invoke(
                0,
                interfaceIdPointer.toOpaquePointer(),
                unknown.toOpaquePointer(),
                resultOut.toOpaquePointer(),
            ) ?: KnownHResults.E_NOTIMPL.value
            NativePointerResult(hResult, PlatformAbi.readPointer(resultOut))
        }

    actual fun coGetContextTokenRaw(): NativePointerResult = withContextTokenResult(::NativePointerResult)

    internal actual inline fun <T> withContextTokenResult(consume: (Int, RawAddress) -> T): T {
        val result = kotlin_winrt_current_context_token()
        return consume(result.getIntAt(2), RawAddress(result.getLongAt(0)))
    }

    actual fun coGetObjectContextRaw(interfaceId: Guid): NativePointerResult =
        withObjectContextResult(interfaceId, ::NativePointerResult)

    internal actual inline fun <T> withObjectContextResult(interfaceId: Guid, consume: (Int, RawAddress) -> T): T {
        val result = kotlin_winrt_current_object_context(interfaceId.abiLowBits.toULong(), interfaceId.abiHighBits.toULong())
        return consume(result.getIntAt(2), RawAddress(result.getLongAt(0)))
    }

    actual fun setErrorInfoRaw(errorInfo: RawAddress): Int =
        setErrorInfoProc?.invoke(0u, errorInfo.toOpaquePointer()) ?: KnownHResults.E_NOTIMPL.value

    actual fun setRestrictedErrorInfoRaw(errorInfo: RawAddress): Int? =
        setRestrictedErrorInfoProc?.invoke(errorInfo.toOpaquePointer())

    actual fun borrowRestrictedErrorInfoRaw(): RawAddress? {
        val getErrorInfo = getRestrictedErrorInfoProc ?: return null
        return PlatformAbi.confinedScope().use { scope ->
            val resultOut = PlatformAbi.allocatePointerSlot(scope)
            val hResult = getErrorInfo.invoke(resultOut.toOpaquePointer())
            HResult(hResult).requireSuccess("GetRestrictedErrorInfo")
            val errorInfo = PlatformAbi.readPointer(resultOut)
            if (PlatformAbi.isNull(errorInfo)) {
                null
            } else {
                setRestrictedErrorInfoProc?.invoke(errorInfo.toOpaquePointer())
                errorInfo
            }
        }
    }

    actual fun reportUnhandledErrorRaw(errorInfo: RawAddress): Int? =
        roReportUnhandledErrorProc?.invoke(errorInfo.toOpaquePointer())

    actual fun sysAllocStringRaw(value: String?): RawAddress {
        val allocator = sysAllocStringLenProc ?: return PlatformAbi.nullPointer
        if (value.isNullOrEmpty()) {
            return allocator.invoke(null, 0u).asRawAddress()
        }
        return PlatformAbi.confinedScope().use { scope ->
            val utf16 = PlatformAbi.allocateUtf16(scope, value, nulTerminated = true)
            allocator.invoke(utf16.toOpaquePointer(), value.length.toUInt()).asRawAddress()
        }
    }

    actual fun sysFreeStringRaw(value: RawAddress) {
        if (!PlatformAbi.isNull(value)) {
            sysFreeStringProc?.invoke(value.toOpaquePointer())
        }
    }

    actual fun readAndFreeBstrRaw(value: RawAddress): String {
        if (PlatformAbi.isNull(value)) {
            return ""
        }
        return try {
            val charCount = sysStringLenProc?.invoke(value.toOpaquePointer())?.toInt() ?: 0
            PlatformAbi.readUtf16(value, charCount)
        } finally {
            sysFreeStringRaw(value)
        }
    }

    actual fun coCreateFreeThreadedMarshalerRaw(outer: RawAddress): NativePointerResult =
        PlatformAbi.confinedScope().use { scope ->
            val resultOut = PlatformAbi.allocatePointerSlot(scope)
            val hResult = coCreateFreeThreadedMarshalerProc?.invoke(
                outer.toOpaquePointer(),
                resultOut.toOpaquePointer(),
            ) ?: KnownHResults.E_NOTIMPL.value
            NativePointerResult(hResult, PlatformAbi.readPointer(resultOut))
        }

    actual fun coTaskMemAllocRaw(sizeBytes: Long): RawAddress =
        coTaskMemAllocProc?.invoke(sizeBytes.toULong()).asRawAddress()

    actual fun coTaskMemFreeRaw(pointer: RawAddress) {
        kotlin_winrt_co_task_mem_free(pointer.value.toULong())
    }

    internal fun createOwnedString(characters: RawAddress, length: Int): RawAddress {
        val result = kotlin_winrt_owned_string_result(
            windowsCreateStringProc.rawValue.toLong().toULong(), characters.value.toULong(), length.toUInt(),
        )
        checkSucceededRaw(result.getIntAt(2))
        return RawAddress(result.getLongAt(0))
    }

    actual fun windowsCreateStringRaw(utf16Chars: RawAddress, length: Int, outHandle: RawAddress): Int =
        windowsCreateStringProc?.invoke(
            utf16Chars.toOpaquePointer(),
            length.toUInt(),
            outHandle.toOpaquePointer(),
        ) ?: KnownHResults.E_NOTIMPL.value

    actual fun windowsCreateStringReferenceRaw(
        utf16Chars: RawAddress,
        length: Int,
        header: RawAddress,
        outHandle: RawAddress,
    ): Int =
        windowsCreateStringReferenceProc?.invoke(
            utf16Chars.toOpaquePointer(),
            length.toUInt(),
            header.toOpaquePointer(),
            outHandle.toOpaquePointer(),
        ) ?: KnownHResults.E_NOTIMPL.value

    actual fun windowsDeleteStringRaw(handle: RawAddress) {
        windowsDeleteStringDirect(handle.value)
    }

    actual fun windowsGetStringRawBufferRaw(handle: RawAddress, lengthOut: RawAddress): RawAddress =
        windowsGetStringRawBufferProc?.invoke(handle.toOpaquePointer(), lengthOut.toOpaquePointer()).asRawAddress()

    actual fun tryLoadLibraryExWRaw(absolutePath: String, flags: Int): RawAddress =
        LoadLibraryExW(absolutePath, null, flags.toUInt()).asRawAddress()

    actual fun loadLibraryExWRaw(absolutePath: String, flags: Int): RawAddress =
        tryLoadLibraryExWRaw(absolutePath, flags).also { handle ->
            if (PlatformAbi.isNull(handle)) {
                checkSucceededRaw(lastErrorAsHResultRaw())
            }
        }

    actual fun tryGetProcAddressRaw(moduleHandle: RawAddress, procedureName: String): RawAddress =
        GetProcAddress(moduleHandle.asModuleHandle(), procedureName).asRawAddress()

    actual fun getProcAddressRaw(moduleHandle: RawAddress, procedureName: String): RawAddress =
        tryGetProcAddressRaw(moduleHandle, procedureName).also { address ->
            if (PlatformAbi.isNull(address)) {
                checkSucceededRaw(lastErrorAsHResultRaw())
            }
        }

    actual fun freeLibraryRaw(moduleHandle: RawAddress): Boolean =
        FreeLibrary(moduleHandle.asModuleHandle()) != 0

    actual fun tryGetModuleHandleExFromAddressRaw(address: RawAddress): RawAddress {
        if (PlatformAbi.isNull(address)) {
            return RawAddress.Null
        }
        val proc = getModuleHandleExWProc ?: return RawAddress.Null
        return memScoped {
            val moduleOut = alloc<COpaquePointerVar>()
            val ok = proc.invoke(
                getModuleHandleExFlagFromAddress,
                address.toOpaquePointer(),
                moduleOut.ptr.reinterpret(),
            )
            if (ok == 0) {
                RawAddress.Null
            } else {
                moduleOut.value.asRawAddress()
            }
        }
    }

    actual fun isReadableMemoryRaw(address: RawAddress, sizeBytes: Long): Boolean {
        if (PlatformAbi.isNull(address) || sizeBytes <= 0L) {
            return false
        }
        return memScoped {
            val info = alloc<MEMORY_BASIC_INFORMATION>()
            val bytes = VirtualQuery(
                address.toOpaquePointer(),
                info.ptr,
                sizeOf<MEMORY_BASIC_INFORMATION>().toULong(),
            )
            if (bytes == 0uL) {
                false
            } else {
                val protect = info.Protect
                info.State == MEM_COMMIT.toUInt() &&
                    protect and PAGE_NOACCESS.toUInt() == 0u &&
                    protect and PAGE_GUARD.toUInt() == 0u &&
                    protect and readablePageMask != 0u &&
                    info.RegionSize.toLong() >= sizeBytes
            }
        }
    }

    actual fun tryFormatMessageRaw(hResultValue: Int): String? {
        val capacity = 2048
        val buffer = nativeHeap.allocArray<UShortVar>(capacity)
        return try {
            val charCount = FormatMessageW(
                0x12FFu,
                null,
                hResultValue.toUInt(),
                0u,
                buffer,
                capacity.toUInt(),
                null,
            ).toInt()
            if (charCount <= 0) {
                null
            } else {
                PlatformAbi.readUtf16(buffer.asRawAddress(), charCount)
            }
        } finally {
            nativeHeap.free(buffer.rawValue)
        }
    }

    actual fun lastErrorAsHResultRaw(): Int =
        ExceptionHelpers.hResultFromWin32(GetLastError().toInt()).value

    actual fun currentPackagePathRaw(): String? =
        NativePackagePaths.installLocation

    actual fun resolveModulePathRaw(fileName: String): String =
        nativeRuntimeAssetCandidates(fileName)
            .firstOrNull { candidate -> Path(candidate).isRegularFile() }
            ?.let(::absolutePath)
            ?: fileName
}

internal actual fun supportsComInterface(unknown: RawAddress, interfaceId: Guid): Boolean =
    kotlin_winrt_supports_interface(
        unknown.value.toULong(),
        interfaceId.abiLowBits.toULong(),
        interfaceId.abiHighBits.toULong(),
    ) != 0

internal actual fun tryQueryComInterface(unknown: RawAddress, interfaceId: Guid): RawAddress =
    RawAddress(
        kotlin_winrt_try_query_interface(
            unknown.value.toULong(),
            interfaceId.abiLowBits.toULong(),
            interfaceId.abiHighBits.toULong(),
        ).toLong(),
    )

@Suppress("NOTHING_TO_INLINE")
@PublishedApi
internal inline fun invokeUnknownRefCountMethod(
    unknown: RawAddress,
    slot: Int,
): UInt {
    // Keep an ordinary cinterop transition because final Release can reenter Kotlin.
    val result = kotlin_winrt_unknown_ref_count(unknown.value.toULong(), slot)
    if (result > UInt.MAX_VALUE.toULong()) {
        when (result shr 32) {
            1uL -> nativeNullComObjectPointer()
            2uL -> nativeNullComVtable()
            else -> nativeNullComVtableSlot(slot)
        }
    }
    return result.toUInt()
}

private const val runtimeAssetsDirectoryName = "windows-package-runtime-assets"
private const val runtimeAssetsRootEnvironmentVariableName = "KOTLIN_WINRT_RUNTIME_ASSETS_ROOT"
private const val errorSuccess = 0
private const val errorInsufficientBuffer = 122
private const val maxPackagePathCapacity = 32768

// Keep package discovery state out of ABI calls that never resolve a module path.
private object NativePackagePaths {
    private val kernel32Module by lazy { LoadLibraryA("kernel32.dll") }
    val getCurrentPackagePath:
        CPointer<CFunction<(CPointer<UIntVar>?, CPointer<UShortVar>?) -> Int>>? by lazy {
            GetProcAddress(kernel32Module, "GetCurrentPackagePath")?.reinterpret()
        }
    val getModuleFileName:
        CPointer<CFunction<(COpaquePointer?, CPointer<UShortVar>?, UInt) -> UInt>>? by lazy {
            GetProcAddress(kernel32Module, "GetModuleFileNameW")?.reinterpret()
        }

    val installLocation: String? by lazy(::resolveNativePackageInstallLocation)
    val moduleDirectory: String? by lazy(::resolveNativeModuleDirectory)
}

private fun resolveNativePackageInstallLocation(): String? {
    val getCurrentPackagePath = NativePackagePaths.getCurrentPackagePath ?: return null
    val pathLength = nativeHeap.alloc<UIntVar>()
    try {
        pathLength.value = 0u
        val queryResult = getCurrentPackagePath(pathLength.ptr, null)
        if (queryResult != errorInsufficientBuffer && queryResult != errorSuccess) {
            return null
        }

        var capacity = pathLength.value.toInt()
        if (capacity <= 0) {
            return null
        }
        while (capacity <= maxPackagePathCapacity) {
            val buffer = nativeHeap.allocArray<UShortVar>(capacity)
            try {
                pathLength.value = capacity.toUInt()
                val result = getCurrentPackagePath(pathLength.ptr, buffer)
                if (result == errorInsufficientBuffer) {
                    val requiredCapacity = pathLength.value.toInt()
                    if (requiredCapacity <= capacity) {
                        return null
                    }
                    capacity = requiredCapacity
                    continue
                }
                if (result != errorSuccess) {
                    return null
                }
                val length = pathLength.value.toInt().coerceAtMost(capacity)
                return buffer.toLengthAwareKString(length)
                    .trimEnd('\u0000')
                    .takeIf { it.isNotBlank() }
            } finally {
                nativeHeap.free(buffer.rawValue)
            }
        }
    } finally {
        nativeHeap.free(pathLength.ptr.rawValue)
    }
    return null
}

private fun resolveNativeModuleDirectory(): String? {
    val getModuleFileName = NativePackagePaths.getModuleFileName ?: return null
    var capacity = 512
    while (capacity <= 32768) {
        val buffer = nativeHeap.allocArray<UShortVar>(capacity)
        try {
            val length = getModuleFileName(null, buffer, capacity.toUInt()).toInt()
            if (length <= 0) {
                return null
            }
            if (length >= capacity) {
                capacity *= 2
                continue
            }
            val modulePath = buffer.toLengthAwareKString(length)
            val separator = maxOf(modulePath.lastIndexOf('\\'), modulePath.lastIndexOf('/'))
            return if (separator >= 0) modulePath.substring(0, separator) else null
        } finally {
            nativeHeap.free(buffer.rawValue)
        }
    }
    return null
}

private fun nativeRuntimeAssetCandidates(fileName: String): Sequence<String> = sequence {
    NativePackagePaths.installLocation?.let { directory ->
        yield("$directory\\$fileName")
    }
    getenv(runtimeAssetsRootEnvironmentVariableName)?.toKString()?.takeIf { it.isNotBlank() }?.let { root ->
        yield("$root/$fileName")
    }
    NativePackagePaths.moduleDirectory?.let { directory ->
        yield("$directory\\$fileName")
    }
    yield(fileName)
    yield("$runtimeAssetsDirectoryName/$fileName")
    yield("build/$runtimeAssetsDirectoryName/$fileName")
}

private fun <T : Function<Int>> RawAddress.asCFunction(): CPointer<CFunction<T>> =
    value.toCPointer<CFunction<T>>() ?: error("Cannot call a null native function pointer.")

private fun RawAddress.asModuleHandle(): CPointer<HINSTANCE__>? =
    if (value == 0L) null else value.toCPointer()

// A failed QI may leave both the instance and a distinct out pointer. The
// callback is the last action before returning and we drain the spill before
// translating the error or performing any potentially reentrant cleanup.
@kotlin.native.concurrent.ThreadLocal
private var failedActivationOutput = 0L

private fun spillActivationOutput(output: ULong) {
    failedActivationOutput = output.toLong()
}

internal actual fun tryActivateDefaultInstance(
    factory: ActivationFactoryReference,
    interfaceId: Guid,
    marshalingType: WinRTObjectReferenceMarshalingType,
    unpublished: Boolean,
    target: WinRTObjectBase<*>?,
): IInspectableReference? {
    if (marshalingType === WinRTObjectReferenceMarshalingType.Unknown || interfaceId == IID.IInspectable) return null
    val agile = marshalingType === WinRTObjectReferenceMarshalingType.Agile
    val tracker = IID.IReferenceTracker
    var status = 0L
    var unclaimed = RawAddress.Null
    try {
        val result = factory.readOwnedAbiResult { active ->
            val pair = kotlin_winrt_activate_qi_and_identity_wide(
                active.value.toULong(), interfaceId.abiLowBits.toULong(), interfaceId.abiHighBits.toULong(),
                tracker.abiLowBits.toULong(), tracker.abiHighBits.toULong(),
                if (agile && unpublished) 1 else 0, staticCFunction(::spillActivationOutput),
            )
            val output = RawAddress(pair.getLongAt(0))
            status = pair.getLongAt(1)
            if (status != 0L) {
                if (status and 1L != 0L) {
                    if (status and 2L != 0L) unclaimed = output
                    throwActivationFailure(status, output)
                }
                if (status and 2L != 0L) unclaimed = RawAddress(status and 2L.inv())
            }
            output
        }
        if (target != null && result.value != 0L && unclaimed.value == 0L) {
            target.initializeFusedOwner(result.value, status == 0L)
            return null
        }
        val pendingTracker = unclaimed
        unclaimed = RawAddress.Null
        return materializeActivation(result, interfaceId, marshalingType, unpublished,
            status == 0L && agile && unpublished, pendingTracker)
    } finally {
        if (unclaimed.value != 0L) releaseUnclaimedActivation(unclaimed)
    }
}

@RetainNativeEntry @NoNativeInline
private fun throwActivationFailure(status: Long, output: RawAddress): Nothing {
    val hr = (status shr 32).toInt()
    if (status and 2L == 0L) throwOwnedInterfaceResultFailure(hr, output, "IActivationFactory.ActivateInstance")
    val distinct = if (status and 4L == 0L) RawAddress.Null else {
        RawAddress(failedActivationOutput).also { failedActivationOutput = 0L }
    }
    throwOwnedInterfaceResultFailure(hr, distinct, "IUnknown.QueryInterface")
}

@RetainNativeEntry @NoNativeInline
private fun releaseUnclaimedActivation(pointer: RawAddress) {
    WinRTPlatformApi.releaseRaw(pointer)
}

// The ordinary fused result has neither an independent wrapper nor a tracker.
@RetainNativeEntry @NoNativeInline
private fun materializeActivation(
    result: RawAddress, interfaceId: Guid, marshalingType: WinRTObjectReferenceMarshalingType,
    unpublished: Boolean, canonical: Boolean, tracker: RawAddress,
): IInspectableReference {
    var unclaimed = tracker
    try {
        val reference = InspectableReference(result.asRawComPtr(), interfaceId, marshalingType, unpublished,
            canonicalIdentity = canonical)
        if (unclaimed.value == 0L) return reference
        return ComWrappersSupport.withProjectionFailureCleanup(reference) {
            val owner = reference.comPtr
            val owned = unclaimed
            unclaimed = RawAddress.Null
            owner.consumeActivationTracker(owned)
            reference
        }
    } finally {
        if (unclaimed.value != 0L) WinRTPlatformApi.releaseRaw(unclaimed)
    }
}

@GCUnsafeCall("kotlin_winrt_try_box_scalar")
private external fun tryBoxScalar(type: Long, bits: Long): Long

@GCUnsafeCall("kotlin_winrt_try_box_bytes")
private external fun tryBoxBytes(type: Long, payload: Long): Long

internal actual object PlatformValueBox {
    actual val available get() = true

    actual fun prepare(ids: Long, name: Long, size: Int, property: Int, slot: Int, flags: Int): Long =
        kw_value_box_type_create(ids, name, size, property, slot, flags, staticCFunction(::dispatchValueBox).rawValue.toLong())

    actual fun release(type: Long) = kw_value_box_type_release(type)
    actual fun scalar(type: Long, bits: Long) = tryBoxScalar(type, bits).let {
        if (it != 0L) it else kw_value_box_create_scalar(type, bits)
    }
    actual fun bytes(type: Long, payload: Long) = tryBoxBytes(type, payload).let {
        if (it != 0L) it else kw_value_box_create_bytes(type, payload)
    }
    actual fun table(index: Int) = io.github.composefluent.winrt.runtime.nativeapi.kw_value_box_table(index)
    actual fun payload(candidate: Long, type: Long) = io.github.composefluent.winrt.runtime.nativeapi.kw_value_box_payload(candidate, type)
    actual fun probe(type: Long, candidate: Long) = kw_value_box_probe(type, candidate)
}

internal actual fun readAgileEventWeakReference(pointer: RawComPtr): RawAddress {
    val result = kotlin_winrt_get_weak_reference(pointer.value.toULong())
    val hr = result.getIntAt(2)
    val weak = RawAddress(result.getLongAt(0))
    if (hr < 0) throwOwnedInterfaceResultFailure(hr, weak, "IWeakReferenceSource.GetWeakReference")
    return weak
}

@PublishedApi
@NoNativeInline
internal actual fun winRTReleaseRawPointer(pointer: RawAddress) {
    if (pointer.value == 0L) nativeNullComObjectPointer()
    // Final release can reenter Kotlin. Keep the ordinary cinterop transition.
    val count = kotlin_winrt_release_fast(pointer.value.toULong())
    if (count < 0) throwInvalidReleaseFast(count)
}

@RetainNativeEntry @NoNativeInline
private fun throwInvalidReleaseFast(count: Long): Nothing {
    if (count == -1L) nativeNullComVtable()
    nativeNullComVtableSlot(IUnknownVftblSlots.Release)
}

@PublishedApi
@NoNativeInline
internal fun beginProjectedReferenceNative(value: Any, type: WinRTTypeHandle): Any {
    val reference = projectedInterfaceReference(value, type)
    if (reference == null) return prepareManagedReference(value, type)
    if (!reference.canFinalizeOwnedPointer) return marshalBorrowedProjectionReference(reference)
    reference.beginCall()
    return reference
}

@RetainNativeEntry @NoNativeInline
private fun prepareManagedReference(value: Any, type: WinRTTypeHandle): WinRTProjectionMarshaler {
    return checkNotNull(prepareProjectedInterfaceCall(value, type, null))
}

// The caller saves the resource before resolving a possibly apartment-specific pointer.
@PublishedApi
@NoNativeInline
internal fun projectedReferencePointerNative(resource: Any?): RawAddress =
    if (resource is ComObjectReference) resource.pointerForActiveCall().asRawAddress()
    else (resource as WinRTProjectionMarshaler).abi

@PublishedApi
@NoNativeInline
internal fun endProjectedInterfaceCallNative(value: Any?, lease: ManagedProjectionCall?, resource: Any?) {
    when {
        lease != null -> endManagedProjectionCall(lease, value as Any)
        resource is ComObjectReference -> resource.endCall()
        resource is WinRTProjectionMarshaler -> releaseWinRTProjectionCallMarshaler(resource, value)
    }
}

@PublishedApi
@RetainNativeEntry @NoNativeInline
internal fun borrowManagedInspectableNative(value: Any?): RawAddress = tryBorrowWinRTManagedInspectableAbi(value)

// Keep JVM projection bytecode stable, including inline source maps.
@PublishedApi
internal fun isLiveRuntimeClassRcwCandidateNative(value: WinRTObjectBase<*>): Boolean =
    value.isLiveFusedOrMaterialized()
