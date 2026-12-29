package io.github.composefluent.winrt.runtime

import kotlin.reflect.KClass

@InternalWinRTApi
expect class NativeScope : AutoCloseable {
    override fun close()
}

@PublishedApi
internal expect class NativeScalarScratchFrame : AutoCloseable {
    val pointer: RawAddress

    fun consumeOwnedHString(): String

    fun readPointer(): RawAddress

    fun readInt8(): Byte

    fun readInt16(): Short

    fun readInt32(): Int

    fun readInt64(): Long

    fun readFloat(): Float

    fun readDouble(): Double

    override fun close()
}

@PublishedApi
internal expect fun acquireNativeScalarScratchFrame(clear: Boolean = true): NativeScalarScratchFrame

/**
 * Hot cache probe for an ABI-owned plain runtime-class result. A null result leaves ownership
 * with the caller so it can run the ordinary inspectable-wrapper path.
 */
@PublishedApi
internal expect inline fun tryConsumeOwnedRuntimeClassRcw(
    pointer: RawAddress,
    expectedType: KClass<*>,
): Any?

/** Owned-result lookup used only after the compiler proves a WinRTObjectBase return type. */
@PublishedApi
internal expect inline fun tryFindOwnedRuntimeClassRcwCandidate(pointer: RawAddress): Any?

// The generated is-test proves the concrete base contract. Its final accessor has
// no user callback; preserve the composable/uninitialized and closed states.
@PublishedApi
@Suppress("NOTHING_TO_INLINE")
internal inline fun isLiveRuntimeClassRcwCandidate(value: WinRTObjectBase<*>): Boolean {
    return value.hasInitializedNativeObject && !value.isObjectDisposed
}

@PublishedApi
internal expect class NativeStructScratchFrame : AutoCloseable {
    val pointer: RawAddress

    /** Writes the GUID at offset zero; callers acquire at least 16 bytes aligned to 8 bytes. */
    fun writeGuid(value: Guid)

    /** Reads an aligned pointer field within the acquired frame's storage. */
    fun readPointerAt(offsetBytes: Long): RawAddress

    /** Writes an aligned pointer field within the acquired frame's storage. */
    fun writePointerAt(offsetBytes: Long, value: RawAddress)

    fun readInt8Carrier(): Byte

    fun readInt16Carrier(): Short

    fun readInt32Carrier(): Int

    fun readInt64Carrier(): Long

    override fun close()
}

internal fun <T> NativeStructScratchFrame.read(adapter: NativeStructAdapter<T>): T =
    adapter.read(pointer)

internal fun <T> NativeStructScratchFrame.write(
    value: T,
    adapter: NativeStructAdapter<T>,
) {
    adapter.write(value, pointer)
}

internal fun NativeStructScratchFrame.disposeAbi(adapter: NativeStructAdapter<*>) {
    adapter.disposeAbi(pointer)
}

@PublishedApi
internal expect fun acquireNativeStructScratchFrame(
    sizeBytes: Long,
    alignmentBytes: Long,
    clear: Boolean = true,
): NativeStructScratchFrame

@PublishedApi
internal expect class NativeHStringReferenceFrame : AutoCloseable {
    var handle: RawAddress
    val utf16Chars: RawAddress
    val header: RawAddress
    val transientOut: RawAddress

    fun initializeReference(length: Int)

    override fun close()
}

internal expect fun acquireNativeHStringReferenceFrame(value: String): NativeHStringReferenceFrame

internal expect inline fun acquireScopedNativeHStringReferenceFrame(
    value: String,
    length: Int,
    copyToScratch: Boolean = false,
): RawAddress

internal expect inline fun scopedNativeHStringReferenceHandle(
    frame: RawAddress,
    length: Int,
): RawAddress

internal expect inline fun scopedNativeHStringReferenceOut(frame: RawAddress): RawAddress

/** A 16-byte, 8-byte-aligned ABI value sharing this HSTRING scope's lifetime. */
internal expect inline fun scopedNativeHStringReferenceScratch(frame: RawAddress): RawAddress

internal const val scopedHStringScratchWords = 2
internal const val scopedHStringScratchUnits = scopedHStringScratchWords * Long.SIZE_BYTES / Char.SIZE_BYTES

internal expect inline fun releaseScopedNativeHStringReferenceFrame(frame: RawAddress)

internal fun interface RawAddressPairAction<R> {
    fun invoke(first: RawAddress, second: RawAddress): R
}

/**
 * Borrows a Windows HSTRING reference and a pointer-sized output slot for a synchronous ABI operation.
 * Common code owns the call lifetime; targets only adapt storage, pinning, and raw addresses.
 */
internal inline fun <R> withNativeHStringReferenceAbi(
    value: String,
    // Inline the caller here. A capturing SAM boxes primitive results such as a vector index.
    action: (input: RawAddress, output: RawAddress) -> R,
): R {
    val length = winRTStringLength(value)
    val cached = cachedInputString(value)
    if (cached.value != 0L || length == 0) {
        return acquireNativeScalarScratchFrame().use { action(cached, it.pointer) }
    }
    // This operation exposes only the handle and the separate output word.
    // TypeName acquires its own frame and needs both scratch words for its ABI value.
    val copyToScratch = length in 1 until scopedHStringScratchUnits
    val pinnedValue = if (copyToScratch) value else winRTPinString(value, length)
    val frame = acquireScopedNativeHStringReferenceFrame(pinnedValue, length, copyToScratch)
    return try {
        action(
            scopedNativeHStringReferenceHandle(frame, length),
            scopedNativeHStringReferenceOut(frame),
        )
    } finally {
        winRTKeepAlive(pinnedValue)
        releaseScopedNativeHStringReferenceFrame(frame)
    }
}

/**
 * Low-level string views used by compiler-lowered direct HSTRING call sites. The returned
 * string is the lifetime owner for [winRTStringAddress]; lowering keeps it alive through the
 * native call with [winRTKeepAlive].
 */
@PublishedApi
internal expect inline fun winRTPinString(value: String, length: Int): String

/** Pins a UTF-16 span for a thunk that accepts length-delimited input at every length. */
@PublishedApi
internal expect inline fun winRTPinStringSpan(value: String, length: Int): String

/** A direct ABI thunk provides its own terminated storage for short string arguments. */
@PublishedApi
internal expect inline fun winRTPinRecipeString(value: String, length: Int): String

@PublishedApi
internal expect inline fun winRTStringAddress(value: String, length: Int): RawAddress

@PublishedApi
internal inline fun winRTStringLength(value: String): Int = value.length

/**
 * A native allocation whose backing memory is owned and can be freed by closing this handle.
 * This is used when transferring ownership of heap allocations (e.g. array marshalling).
 */
@InternalWinRTApi
expect class OwnedNativeAllocation : AutoCloseable {
    val pointer: RawAddress

    // CsWinRT writes private ABI records through their owned base pointer. Keep
    // the target's pointer/segment on this owner instead of allocating a second
    // managed view for each CCW. The public ABI address contract is unchanged.
    internal fun writePointer(offsetBytes: Long, value: RawAddress)

    internal fun writePointer(offsetBytes: Long, value: OwnedNativeAllocation)

    internal fun writeInt64(offsetBytes: Long, value: Long)

    override fun close()
}

/** Private ABI records must initialize every exposed field before reading or publishing them. */
internal expect fun allocateUninitializedBytesOwned(sizeBytes: Long, alignmentBytes: Long): OwnedNativeAllocation

/** Private CCW storage; the host must close its counter and binding before returning these bytes. */
internal expect fun allocateManagedComHostMemory(sizeBytes: Long): OwnedNativeAllocation

// ComputeVtables fixes these ABI words per type. A target may preserve them in
// returned storage; instance roots and reference counters are never preserved.
// A miss invalidates the previous layout before its first byte is overwritten.
internal expect fun tryReuseManagedComHostLayout(
    storage: OwnedNativeAllocation,
    shape: ManagedComQueryInterfaceTableShape,
    tableOffsetBytes: Long,
    rejectUnlistedIids: Boolean,
): Boolean

internal expect fun rememberManagedComHostLayout(
    storage: OwnedNativeAllocation,
    shape: ManagedComQueryInterfaceTableShape,
    tableOffsetBytes: Long,
    rejectUnlistedIids: Boolean,
)

internal expect fun invalidateManagedComHostLayout(storage: OwnedNativeAllocation)

@InternalWinRTApi
expect class NativeCallbackHandle : AutoCloseable {
    val pointer: RawAddress

    override fun close()
}

@PublishedApi
internal const val hStringHeaderOffsetBytes: Long = 8L

@PublishedApi
internal const val hStringHeaderSizeBytes: Long = 24L

@PublishedApi
internal const val hStringLengthOffsetBytes: Long = 4L

@PublishedApi
internal const val hStringBufferOffsetBytes: Long = 16L

@PublishedApi
internal const val hStringReferenceFlag: Int = 1

/** Native can read and append built-in strings through the vector owner itself. */
internal expect val preferDirectVectorSlots: Boolean
internal expect fun WinRTListProjection.FromAbiHelper<*>.appendProjectedString(value: String, literal: Boolean = false)

/** IReferenceArray<Int32> transfers the buffer even when the element count is zero. */
@Suppress("NOTHING_TO_INLINE")
internal inline fun consumeOwnedInt32Array(data: RawAddress, count: Int): Array<Any?>? {
    if (data == RawAddress.Null) return null
    return try {
        readBoxedInt32Array(data, count)
    } finally {
        WinRTPlatformApi.coTaskMemFreeRaw(data)
    }
}

/** Signed values share immutable boxes on Native. Each returned array is independent. */
internal expect fun readBoxedInt32Array(data: RawAddress, length: Int): Array<Any?>

/** Reads the contiguous ABI words of an Int32, UInt32, or Single array. */
internal expect inline fun readPackedInt32Array(
    data: RawAddress, length: Int, project: (Int) -> Any?,
): Array<Any?>

internal expect fun copyPackedArrayToAbi(values: ByteArray, destination: RawAddress)
internal expect fun copyPackedArrayToAbi(values: ShortArray, destination: RawAddress)
internal expect fun copyPackedArrayToAbi(values: IntArray, destination: RawAddress)
internal expect fun copyPackedArrayToAbi(values: LongArray, destination: RawAddress)
internal expect fun copyPackedArrayToAbi(values: FloatArray, destination: RawAddress)
internal expect fun copyPackedArrayToAbi(values: DoubleArray, destination: RawAddress)
internal expect fun copyPackedArrayToAbi(values: CharArray, destination: RawAddress)
internal expect fun copyPackedArrayToAbi(values: BooleanArray, destination: RawAddress)

@InternalWinRTApi
expect object PlatformAbi {
    val nullPointer: RawAddress
    val nullComPtr: RawComPtr

    fun confinedScope(): NativeScope

    fun sharedScope(): NativeScope

    fun isNull(pointer: RawAddress): Boolean
    fun isNull(pointer: RawComPtr): Boolean

    fun allocatePointerSlot(scope: NativeScope): RawAddress

    fun allocateInt8Slot(scope: NativeScope): RawAddress

    fun allocateInt32Slot(scope: NativeScope): RawAddress

    fun allocateInt64Slot(scope: NativeScope): RawAddress

    fun allocateDoubleSlot(scope: NativeScope): RawAddress

    fun allocateBytes(scope: NativeScope, sizeBytes: Long): RawAddress

    fun allocateBytes(scope: NativeScope, sizeBytes: Long, alignmentBytes: Long): RawAddress

    fun allocatePointerArray(scope: NativeScope, size: Int): RawAddress

    fun allocateUtf16(scope: NativeScope, value: String, nulTerminated: Boolean = false): RawAddress

    fun slice(pointer: RawAddress, offsetBytes: Long, sizeBytes: Long): RawAddress

    fun readPointer(slot: RawAddress): RawAddress

    fun readPointerAt(array: RawAddress, index: Int): RawAddress

    /** Copy a caller-validated contiguous byte range while its native owner is alive. */
    fun readBytes(address: RawAddress, size: Int): ByteArray

    fun readInt8(slot: RawAddress): Byte

    fun readInt16(slot: RawAddress): Short

    fun readInt32(slot: RawAddress): Int

    fun readInt64(slot: RawAddress): Long

    fun readDouble(slot: RawAddress): Double

    fun readFloat(slot: RawAddress): Float

    fun readChar16(slot: RawAddress): Char

    fun readUtf16(pointer: RawAddress, length: Int): String

    fun readHString(handle: RawAddress): String

    fun readGuid(pointer: RawAddress): Guid

    fun writePointer(slot: RawAddress, value: RawAddress)

    fun writePointer(slot: RawAddress, offsetBytes: Long, value: RawAddress)

    fun writeInt8(slot: RawAddress, value: Byte)

    fun writeInt16(slot: RawAddress, value: Short)

    fun writeInt32(slot: RawAddress, value: Int)

    fun writeInt32(slot: RawAddress, offsetBytes: Long, value: Int)

    fun writeInt64(slot: RawAddress, value: Long)

    fun writeDouble(slot: RawAddress, value: Double)

    fun writeFloat(slot: RawAddress, value: Float)

    fun writeChar16(slot: RawAddress, value: Char)

    fun writeGuid(pointer: RawAddress, value: Guid)

    fun writeGuid(pointer: RawAddress, offsetBytes: Long, value: Guid)

    fun writePointerAt(array: RawAddress, index: Int, value: RawAddress)

    /**
     * Allocates [sizeBytes] bytes of zeroed, cross-thread native memory.
     * Closing the returned owner frees the backing memory. Use this when ownership of a heap
     * allocation must outlive one confined ABI call (e.g. CCWs and array marshalling).
     */
    fun allocateBytesOwned(sizeBytes: Long, alignmentBytes: Long): OwnedNativeAllocation

    /** Fills [sizeBytes] bytes starting at [pointer] with zeros. */
    fun zeroBytes(pointer: RawAddress, sizeBytes: Long)
}

@Suppress("NOTHING_TO_INLINE")
@InternalWinRTApi
inline val PlatformAbi.hStringHeaderSizeBytes: Long
    get() = io.github.composefluent.winrt.runtime.hStringHeaderSizeBytes

@Suppress("NOTHING_TO_INLINE")
@InternalWinRTApi
inline fun PlatformAbi.samePointer(first: RawAddress, second: RawAddress): Boolean = first.value == second.value

@Suppress("NOTHING_TO_INLINE")
@InternalWinRTApi
inline fun PlatformAbi.samePointer(first: RawComPtr, second: RawComPtr): Boolean = first.value == second.value

@Suppress("NOTHING_TO_INLINE")
@InternalWinRTApi
inline fun PlatformAbi.pointerKey(pointer: RawAddress): Long = pointer.value

@Suppress("NOTHING_TO_INLINE")
@InternalWinRTApi
inline fun PlatformAbi.pointerKey(pointer: RawComPtr): Long = pointer.value

internal expect fun ComPtr.readOptionalQueriedInt32(interfaceId: Guid, slot: Int): Int?

internal fun ComPtr.readOptionalQueriedInt32WithLease(active: RawComPtr, interfaceId: Guid, slot: Int): Int? =
    tryWithQueryInterfacePointer(active, interfaceId) { queried ->
        RawAbiResultSupport.int32Result { out -> ComVtableInvoker.invokeArgs(queried, slot, out) }
    }

/** Queries a live COM pointer and releases the returned interface before returning. */
internal expect fun supportsComInterface(unknown: RawAddress, interfaceId: Guid): Boolean

internal expect fun createTypeNameInput(name: String, kind: Int): TypeNameInput

internal expect fun putBorrowedTypeNameForActiveCall(instance: RawComPtr, slot: Int, value: kotlin.reflect.KClass<*>?)

/** The caller holds the receiver's call lease. The getter transfers any written HSTRING. */
internal expect fun readOwnedTypeNameForActiveCall(instance: RawComPtr, slot: Int): kotlin.reflect.KClass<*>?

/** Classifies a live interface using IAgileObject and the in-process free-threaded marshaler. */
internal expect fun classifyComAgility(pointer: RawComPtr): Boolean

/**
 * Returns the owned result of an optional QI, or null for any failed HRESULT.
 * CsWinRT 3 WindowsRuntimeObjectReference.Initialization uses this contract for
 * IReferenceTracker discovery. Native keeps the IID and output on the C stack.
 */
internal expect fun tryQueryComInterface(unknown: RawAddress, interfaceId: Guid): RawAddress

private const val queryInterfaceScratchSizeBytes = Guid.BYTE_SIZE + Long.SIZE_BYTES

/**
 * CsWinRT's IUnknownVftbl.QueryInterfaceUnsafe exposes HRESULT and pointer
 * separately. Keep that ABI shape for runtime consumers that need no result
 * object. Platform temporary storage ends before the potentially reentrant consumer.
 */
internal expect inline fun <T> withQueryInterfaceResult(
    unknown: RawAddress,
    interfaceId: Guid,
    consume: (Int, RawAddress) -> T,
): T

/** IAgileReference and IWeakReference both resolve a REFIID into an owned pointer at slot 3. */
internal const val COM_RESOLVE_SLOT: Int = 3

internal expect inline fun <T> withResolvedInterfaceResult(
    instance: RawComPtr,
    interfaceId: Guid,
    consume: (Int, RawAddress) -> T,
): T

// Only the managed call count is acquired here. Resolve and any apartment
// transitions begin after the caller has released its identity table lock.
internal fun ComObjectReference.beginResolveCall(): RawComObjectReferenceSupport? = beginCallWithState()

internal fun ComObjectReference.resolveOwnedInterface(iid: Guid, operation: String): RawAddress =
    resolveReservedOwnedInterface(iid, operation, beginResolveCall())

internal fun ComObjectReference.resolveReservedOwnedInterface(
    iid: Guid,
    operation: String,
    lease: RawComObjectReferenceSupport?,
): RawAddress =
    readReservedOwnedAbiResult(lease) { instance ->
        withResolvedInterfaceResult(instance, iid) { hr, pointer ->
            if (hr < 0) throwOwnedInterfaceResultFailure(hr, pointer, operation)
            pointer
        }
    }

/**
 * Canonical IUnknown identity, as in CsWinRT WindowsRuntimeMarshal.NativeReferenceEquals.
 * The caller retains the input for this operation; the temporary QI owner is released.
 * Preserve the RCW cache's missing-interface/null-output fallback to the input identity.
 */
internal expect fun queryComIdentityKey(pointer: RawAddress): Long

@PublishedApi
internal expect inline fun probeIdentityAndAgility(pointer: RawAddress, classify: (WinRTObjectReferenceMarshalingType) -> Unit): Long

@PublishedApi
internal inline fun decodeIdentityAndAgility(
    key: Long, code: Int, classify: (WinRTObjectReferenceMarshalingType) -> Unit,
): Long {
    if (code < 0) {
        if (key != 0L) throwOwnedInterfaceResultFailure(code, RawAddress(key), "IMarshal.GetUnmarshalClass")
        HResult(code).requireSuccess()
    }
    classify(if (code == 1) WinRTObjectReferenceMarshalingType.Agile else WinRTObjectReferenceMarshalingType.Standard)
    return key
}

/**
 * CsWinRT CreateObject reads a stack HSTRING and falls back when the method fails.
 * The caller retains a valid, non-null IInspectable for this synchronous call.
 * A successful output is decoded and released; a failed call transfers no owner.
 */
internal expect fun tryReadRuntimeClassName(pointer: RawAddress): String?

// A cached tear-off can return its canonical Kotlin identity before asking COM
// for any class name. A direct IUnknown has no intervening cache lookup.
internal expect inline fun readInspectableClassNameAfterIdentity(pointer: RawAddress, onAlias: (Long) -> Unit): String?

internal inline fun readInspectableClassNameWithSeparateIdentity(pointer: RawAddress, onAlias: (Long) -> Unit): String? {
    val key = queryComIdentityKey(pointer)
    if (key != pointer.value) onAlias(key)
    return tryReadRuntimeClassName(pointer)
}

@PublishedApi
internal expect fun readReferenceScalarBits(pointer: RawAddress): Long

/** Reads a parameterless ABI getter whose prepared value codec fits in one aligned word. */
internal expect fun readScalarGetterBits(pointer: RawAddress, slot: Int): Long

internal expect fun readIndexedScalarBits(instance: RawComPtr, slot: Int, index: UInt): Long

internal expect fun readPlatformPropertyValue(pointer: RawAddress): Any?

internal expect fun tryReadQueriedScalarArray(
    pointer: RawAddress, interfaceId: Guid, adapter: WinRTValueAdapter<*>,
): Array<Any?>?

internal expect fun tryConsumeQueriedScalarArray(
    pointer: RawAddress, interfaceId: Guid, adapter: WinRTValueAdapter<*>,
): Array<Any?>?

/** Calls an ABI getter that transfers a count and a CoTaskMem buffer on success. */
internal expect inline fun <T> readVtableArrayResult(
    instance: RawComPtr,
    slot: Int,
    consume: (Int, RawAddress) -> T,
): T

/** Calls a vtable slot with one cleared pointer out. The caller interprets HRESULT and ownership. */
internal expect inline fun <T> withVtablePointerResult(
    instance: RawComPtr,
    slot: Int,
    consume: (Int, RawAddress) -> T,
): T

internal expect inline fun <T> withVtablePointerResult(
    instance: RawComPtr,
    slot: Int,
    index: UInt,
    consume: (Int, RawAddress) -> T,
): T

@PublishedApi
internal expect fun consumeReferenceScalarBits(pointer: RawAddress): Long

/** Consumes one owned interface after reading a scalar, including on HRESULT failure. */
internal expect fun consumeOwnedScalarBits(pointer: RawAddress, slot: Int): Long

internal const val QUERIED_REFERENCE_VALUE_PRESENT: Long = 1L shl 32

/**
 * Queries IReference<T>, invokes get_Value into caller-owned ABI storage, and releases
 * the temporary interface. Low 32 bits are HRESULT. [QUERIED_REFERENCE_VALUE_PRESENT]
 * is clear only for the existing optional-QI miss/null-result contract; a get_Value
 * failure remains present and must be propagated before reading the storage.
 * Native batches these calls in one ordinary, reentrant cinterop transition.
 */
internal expect fun readQueriedReferenceValue(
    unknown: RawAddress,
    interfaceId: Guid,
    valueOut: RawAddress,
): Long

/** Same optional QI contract; the closed scalar projection has no transferred value to dispose. */
internal expect fun <T : Any> tryReadQueriedReferenceScalar(
    unknown: RawAddress,
    interfaceId: Guid,
    reader: WinRTScalarValueReader<T>,
): T?

/** Consumes the incoming reference on success or failure. An optional QI miss leaves it owned. */
internal expect fun <T : Any> tryConsumeQueriedReferenceScalar(
    unknown: RawAddress,
    interfaceId: Guid,
    reader: WinRTScalarValueReader<T>,
): T?

/** JVM's reusable FFM storage for the same two-field ABI result. */
internal inline fun <T> withQueryInterfaceScratchResult(
    unknown: RawAddress,
    interfaceId: Guid,
    consume: (Int, RawAddress) -> T,
): T {
    if (PlatformAbi.isNull(unknown)) {
        return consume(KnownHResults.E_POINTER.value, PlatformAbi.nullPointer)
    }
    return withIidResultScratch(interfaceId, { iid, out ->
        ComVtableInvoker.invokeArgs(unknown.asRawComPtr(), IUnknownVftblSlots.QueryInterface, iid, out)
    }, consume)
}

internal inline fun <T> withIidResultScratch(
    interfaceId: Guid,
    invoke: (RawAddress, RawAddress) -> Int,
    consume: (Int, RawAddress) -> T,
): T {
    val scratch = acquireNativeStructScratchFrame(
        sizeBytes = queryInterfaceScratchSizeBytes.toLong(),
        alignmentBytes = Long.SIZE_BYTES.toLong(),
        clear = false,
    )
    val hResult: Int
    val result: RawAddress
    try {
        val interfaceIdPointer = scratch.pointer
        val resultOut = PlatformAbi.slice(
            pointer = interfaceIdPointer,
            offsetBytes = Guid.BYTE_SIZE.toLong(),
            sizeBytes = Long.SIZE_BYTES.toLong(),
        )
        // All GUID bytes are overwritten; only the out pointer needs clearing.
        scratch.writeGuid(interfaceId)
        scratch.writePointerAt(Guid.BYTE_SIZE.toLong(), RawAddress.Null)
        hResult = invoke(interfaceIdPointer, resultOut)
        result = scratch.readPointerAt(Guid.BYTE_SIZE.toLong())
    } finally {
        scratch.close()
    }
    return consume(hResult, result)
}

@InternalWinRTApi
expect object WinRTPlatformApi {
    fun roGetActivationFactoryRaw(runtimeClassId: RawAddress, interfaceId: Guid): NativePointerResult

    fun queryInterfaceRaw(unknown: RawAddress, interfaceId: Guid): NativePointerResult

    fun addRefRaw(unknown: RawAddress): UInt

    inline fun releaseRaw(unknown: RawAddress): UInt

    fun dllGetActivationFactoryRaw(getActivationFactoryProc: RawAddress, runtimeClassId: RawAddress): NativePointerResult

    fun coCreateInstanceRaw(classId: Guid, interfaceId: Guid, classContext: Int = 1): NativePointerResult

    fun coInitializeExRaw(apartmentType: ApartmentType): Int

    fun coUninitializeRaw()

    fun roInitializeRaw(apartmentType: ApartmentType): Int

    fun roUninitializeRaw()

    fun coIncrementMtaUsageRaw(): NativePointerResult

    fun coDecrementMtaUsageRaw(cookie: RawAddress): Int

    fun roGetAgileReferenceRaw(unknown: RawAddress, interfaceId: Guid = IID.IUnknown): NativePointerResult

    fun coGetContextTokenRaw(): NativePointerResult

    internal inline fun <T> withContextTokenResult(consume: (Int, RawAddress) -> T): T

    fun coGetObjectContextRaw(interfaceId: Guid): NativePointerResult
    internal inline fun <T> withObjectContextResult(interfaceId: Guid, consume: (Int, RawAddress) -> T): T

    fun setErrorInfoRaw(errorInfo: RawAddress): Int

    fun setRestrictedErrorInfoRaw(errorInfo: RawAddress): Int?

    fun borrowRestrictedErrorInfoRaw(): RawAddress?

    fun reportUnhandledErrorRaw(errorInfo: RawAddress): Int?

    fun sysAllocStringRaw(value: String?): RawAddress

    fun sysFreeStringRaw(value: RawAddress)

    fun readAndFreeBstrRaw(value: RawAddress): String

    fun coCreateFreeThreadedMarshalerRaw(outer: RawAddress = PlatformAbi.nullPointer): NativePointerResult

    fun coTaskMemAllocRaw(sizeBytes: Long): RawAddress

    fun coTaskMemFreeRaw(pointer: RawAddress)

    fun windowsCreateStringRaw(utf16Chars: RawAddress, length: Int, outHandle: RawAddress): Int

    fun windowsCreateStringReferenceRaw(
        utf16Chars: RawAddress,
        length: Int,
        header: RawAddress,
        outHandle: RawAddress,
    ): Int

    fun windowsDeleteStringRaw(handle: RawAddress)

    fun windowsGetStringRawBufferRaw(handle: RawAddress, lengthOut: RawAddress): RawAddress

    fun tryLoadLibraryExWRaw(absolutePath: String, flags: Int): RawAddress

    fun loadLibraryExWRaw(absolutePath: String, flags: Int): RawAddress

    fun tryGetProcAddressRaw(moduleHandle: RawAddress, procedureName: String): RawAddress

    fun getProcAddressRaw(moduleHandle: RawAddress, procedureName: String): RawAddress

    fun freeLibraryRaw(moduleHandle: RawAddress): Boolean

    fun tryGetModuleHandleExFromAddressRaw(address: RawAddress): RawAddress

    fun isReadableMemoryRaw(address: RawAddress, sizeBytes: Long): Boolean

    fun tryFormatMessageRaw(hResultValue: Int): String?

    fun lastErrorAsHResultRaw(): Int

    /**
     * Returns the physical installation directory for the current package identity, when one
     * exists. Unpackaged processes return null and must use the normal asset fallbacks.
     */
    fun currentPackagePathRaw(): String?

    fun resolveModulePathRaw(fileName: String): String
}

@Suppress("NOTHING_TO_INLINE")
@InternalWinRTApi
inline fun WinRTPlatformApi.checkSucceededRaw(result: Int) {
    HResult(result).requireSuccess()
}

internal expect fun projectWeakReferenceMiss(pointer: RawAddress, type: WinRTTypeHandle): IWinRTObject?

@PublishedApi
internal expect fun winRTReleaseRawPointer(pointer: RawAddress)

internal expect class PendingHotKeyCell() {
    inline fun get(): Long
    inline fun set(v: Long)
}
