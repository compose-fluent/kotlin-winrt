package io.github.composefluent.winrt.runtime

import java.lang.foreign.Arena
import java.lang.foreign.FunctionDescriptor
import java.lang.foreign.Linker
import java.lang.foreign.MemoryLayout
import java.lang.foreign.MemorySegment
import java.lang.foreign.SymbolLookup
import java.lang.foreign.ValueLayout
import java.lang.foreign.ValueLayout.JAVA_INT
import java.lang.foreign.ValueLayout.JAVA_LONG
import java.lang.invoke.MethodHandle
import java.nio.ByteOrder
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.security.MessageDigest
import java.util.HexFormat

/** COM calls use ordinary downcalls, including calls that typically hit a cache. */
internal object JvmNativeBridge {
    private const val library = "kotlin_winrt_bridge.dll"
    private const val resource = "runtimes/win-x64/native/$library"

    private fun locate(): Path {
        System.getProperty("kotlin.winrt.runtimeAssetsRoot")?.takeIf { it.isNotBlank() }?.let {
            val root = Path.of(it)
            for (candidate in listOf(root.resolve(library), root.resolve(resource))) {
                if (Files.isRegularFile(candidate)) return candidate.toAbsolutePath()
            }
        }
        val bytes = checkNotNull(javaClass.getResourceAsStream("/$resource")).use { it.readBytes() }
        val hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes))
        val directory = Files.createDirectories(Path.of(System.getProperty("java.io.tmpdir"), "kotlin-winrt-bridge", hash))
        val target = directory.resolve(library)
        fun matches() = Files.isRegularFile(target) && Files.size(target) == bytes.size.toLong() &&
            Files.readAllBytes(target).contentEquals(bytes)
        if (!matches()) {
            val temp = Files.createTempFile(directory, "bridge-", ".tmp")
            try {
                Files.write(temp, bytes)
                try {
                    Files.move(temp, target, ATOMIC_MOVE)
                } catch (failure: java.io.IOException) {
                    if (!matches()) throw failure // Another JVM may have published it first.
                }
            } finally {
                Files.deleteIfExists(temp)
            }
        }
        return target
    }

    private object BridgeHandles {
        @JvmField val symbols = SymbolLookup.libraryLookup(locate(), Arena.ofAuto())
        private fun bind(name: String, result: MemoryLayout?, vararg args: MemoryLayout): MethodHandle {
            val descriptor = if (result == null) FunctionDescriptor.ofVoid(*args) else FunctionDescriptor.of(result, *args)
            val symbol = symbols.find("kw_$name").orElseThrow()
            val linker = Linker.nativeLinker()
            // Only fixed loads, address arithmetic and single interlocked operations.
            // In particular, probe takes an SRW lock and weak_result can enter COM.
            return when (name) {
                "value_box_table", "value_box_payload", "bump_rcw_invalidation_epoch",
                "weak_try_acquire_idle", "weak_publish" ->
                    linker.downcallHandle(symbol, descriptor, Linker.Option.critical(false))
                else -> linker.downcallHandle(symbol, descriptor)
            }
        }

        @JvmField val abiVersion = bind("bridge_abi_version", JAVA_INT).invokeExact() as Int
        init {
            check(abiVersion == 8)
        }

        @JvmField val supportsStringBoxes = symbols.find("kw_value_box_hstring_mask").isPresent
        @JvmField val boxType = bind("value_box_type_create", JAVA_LONG, JAVA_LONG, JAVA_LONG, JAVA_INT, JAVA_INT, JAVA_INT, JAVA_INT, JAVA_LONG)
        @JvmField val boxRelease = bind("value_box_type_release", null, JAVA_LONG)
        @JvmField val boxScalar = bind("value_box_create_scalar", JAVA_LONG, JAVA_LONG, JAVA_LONG)
        @JvmField val boxBytes = bind("value_box_create_bytes", JAVA_LONG, JAVA_LONG, JAVA_LONG)
        @JvmField val boxTable = bind("value_box_table", JAVA_LONG, JAVA_INT)
        @JvmField val boxPayload = bind("value_box_payload", JAVA_LONG, JAVA_LONG, JAVA_LONG)
        @JvmField val boxProbe = bind("value_box_probe", JAVA_INT, JAVA_LONG, JAVA_LONG)
        @JvmField val putTypeName = bind("put_type_name", JAVA_INT, JAVA_LONG, JAVA_INT, JAVA_LONG)
        @JvmField val readMatchingTypeName = bind("read_matching_type_name", null,
            JAVA_LONG, JAVA_INT, JAVA_LONG, JAVA_INT, JAVA_LONG, JAVA_INT, JAVA_LONG)
        @JvmField val asyncCall = bind("async_call_and_try_complete", JAVA_INT,
            JAVA_LONG, JAVA_INT, JAVA_INT, JAVA_INT, JAVA_INT, JAVA_INT, JAVA_LONG)
        @JvmField val asyncPut = bind("async_put_completed", JAVA_INT,
            JAVA_LONG, JAVA_LONG, JAVA_LONG, JAVA_LONG, JAVA_LONG, JAVA_INT)
        @JvmField val tryCompleted = bind("try_completed", JAVA_INT, JAVA_LONG, JAVA_INT, JAVA_INT, JAVA_LONG)
        @JvmField val activateInt32 = bind("activate_int32", JAVA_INT, JAVA_LONG, JAVA_LONG, JAVA_LONG, JAVA_INT, JAVA_INT, JAVA_INT, JAVA_LONG)
        @JvmField val propertyRead = bind("read_property", JAVA_INT, JAVA_LONG, JAVA_INT, JAVA_INT, JAVA_LONG)
        // Optional extension to ABI 6. Older DLLs still support the ordinary getter.
        @JvmField val ownedSize = if (symbols.find("kw_owned_size").isPresent)
            bind("owned_size", JAVA_LONG, JAVA_LONG, JAVA_INT) else null
        @JvmField val getString = bind("get_hstring_utf16", JAVA_LONG, JAVA_LONG, JAVA_INT, JAVA_LONG, JAVA_INT, JAVA_LONG)
        @JvmField val getIndexedString = bind("get_indexed_hstring_utf16", JAVA_LONG, JAVA_LONG, JAVA_INT, JAVA_INT, JAVA_LONG, JAVA_INT, JAVA_LONG)
        @JvmField val getPacked32 = bind("get_packed32", JAVA_LONG, JAVA_LONG, JAVA_INT)
        @JvmField val invokeVoid = bind("invoke_void", JAVA_INT, JAVA_LONG, JAVA_INT)
        @JvmField val invokeI32 = bind("invoke_i32", JAVA_INT, JAVA_LONG, JAVA_INT, JAVA_INT)
        @JvmField val invokeI64 = bind("invoke_i64", JAVA_INT, JAVA_LONG, JAVA_INT, JAVA_LONG)
        @JvmField val invokePtr = bind("invoke_ptr", JAVA_INT, JAVA_LONG, JAVA_INT, JAVA_LONG)
        @JvmField val getWord64 = bind("get_word64", JAVA_INT, JAVA_LONG, JAVA_INT, JAVA_LONG)
        @JvmField val getIndexedWord64 = bind("get_indexed_word64", JAVA_INT, JAVA_LONG, JAVA_INT, JAVA_INT, JAVA_LONG)
        @JvmField val optionalPacked32 = bind("optional_packed32", JAVA_LONG, JAVA_LONG, JAVA_LONG, JAVA_LONG, JAVA_INT)
        @JvmField val readQueried = bind("read_queried", JAVA_LONG, JAVA_LONG, JAVA_LONG, JAVA_LONG, JAVA_INT, JAVA_INT, JAVA_LONG)
        @JvmField val tryQiGetPacked32 = bind("try_qi_get_packed32", JAVA_LONG, JAVA_LONG, JAVA_LONG, JAVA_LONG, JAVA_INT)
        @JvmField val tryQiGetWord64 = bind("try_qi_get_word64", JAVA_INT, JAVA_LONG, JAVA_LONG, JAVA_LONG, JAVA_INT, JAVA_LONG)
        @JvmField val tryQiGetArray = bind("try_qi_get_array", JAVA_INT, JAVA_LONG, JAVA_LONG, JAVA_LONG, JAVA_INT, JAVA_LONG)
        @JvmField val getArrayResult = bind("get_array_result", JAVA_INT, JAVA_LONG, JAVA_INT, JAVA_LONG)
        @JvmField val queryIdentityAndAgility = bind("query_identity_and_agility", JAVA_INT, JAVA_LONG, JAVA_LONG)
        @JvmField val queryIdentity = bind("query_identity", JAVA_INT, JAVA_LONG, JAVA_LONG)
        @JvmField val queryIdentityAndClassName = bind("query_identity_and_class_name", JAVA_INT, JAVA_LONG, JAVA_LONG)
        @JvmField val activateAndQiDefault = bind("activate_and_qi_default", JAVA_INT, JAVA_LONG, JAVA_LONG, JAVA_LONG, JAVA_LONG, JAVA_LONG, JAVA_INT, JAVA_LONG)
        @JvmField val weakResult = bind("weak_result", JAVA_LONG, JAVA_LONG)
        @JvmField val getWeakReference = bind("get_weak_reference", JAVA_INT, JAVA_LONG, JAVA_LONG)
        @JvmField val bumpEpoch = bind("bump_rcw_invalidation_epoch", null)
        @JvmField val mapTryLookupHString = bind("map_try_lookup_hstring", JAVA_LONG, JAVA_LONG, JAVA_INT, JAVA_INT, JAVA_LONG, JAVA_LONG, JAVA_INT, JAVA_LONG)
        @JvmField val mapHasKeyHString = bind("map_has_key_hstring", JAVA_INT, JAVA_LONG, JAVA_INT, JAVA_LONG)
        @JvmField val vectorIndexOfHString = bind("vector_index_of_hstring", JAVA_LONG, JAVA_LONG, JAVA_INT, JAVA_LONG)
        @JvmField val weakInit = bind("weak_init", JAVA_INT, JAVA_LONG, JAVA_LONG, JAVA_LONG, JAVA_LONG, JAVA_LONG, JAVA_LONG)
        @JvmField val weakCreate = bind("weak_create", JAVA_LONG, JAVA_LONG, JAVA_INT)
        @JvmField val weakAcquire = bind("weak_try_acquire_idle", JAVA_INT, JAVA_LONG)
        @JvmField val weakRelease = bind("weak_release_cache_owner", null, JAVA_LONG)
        @JvmField val weakSource = bind("weak_source", JAVA_LONG, JAVA_LONG)
        @JvmField val weakPublish = bind("weak_publish", null, JAVA_LONG, JAVA_LONG)
        @JvmField val compactType = bind("compact_type", JAVA_LONG, JAVA_INT, JAVA_LONG, JAVA_INT, JAVA_LONG, JAVA_LONG)
        @JvmField val compactDestroy = bind("compact_destroy", null, JAVA_LONG)
        @JvmField val compactAllocate = bind("compact_allocate", JAVA_LONG, JAVA_LONG, JAVA_LONG, JAVA_LONG)
        @JvmField val compactRecycle = bind("compact_recycle", null, JAVA_LONG, JAVA_LONG)
        @JvmField val fullEntries = listOf("query", "add_ref", "release", "delegate_value", "base_trust").map {
            RawAddress(bind("full_ccw_${it}_entry", JAVA_LONG).invokeExact() as Long)
        }
        @JvmField val mapTryLookupUtf16 = bind("map_try_lookup_utf16", JAVA_LONG, JAVA_LONG, JAVA_INT, JAVA_INT, JAVA_LONG, JAVA_INT, JAVA_LONG, JAVA_INT, JAVA_LONG)
        @JvmField val mapHasKeyUtf16 = bind("map_has_key_utf16", JAVA_INT, JAVA_LONG, JAVA_INT, JAVA_LONG, JAVA_INT)
        @JvmField val vectorIndexOfUtf16 = bind("vector_index_of_utf16", JAVA_LONG, JAVA_LONG, JAVA_INT, JAVA_LONG, JAVA_INT)
        @JvmField val releaseBatch = bind("release_batch", null, JAVA_LONG, JAVA_INT)
    }

    val isAvailable = runCatching {
        if (System.getProperty("kotlin.winrt.jvmBridge")?.lowercase() in setOf("off", "false") ||
            !System.getProperty("os.name").startsWith("Windows") ||
            System.getProperty("os.arch").lowercase() !in setOf("amd64", "x86_64")
        ) null else BridgeHandles
    }.getOrNull() != null


    val supportsStringBoxes get() = BridgeHandles.supportsStringBoxes
    val weakPublish get() = BridgeHandles.weakPublish
    val weakInit get() = BridgeHandles.weakInit
    val weakCreate get() = BridgeHandles.weakCreate
    val weakAcquire get() = BridgeHandles.weakAcquire
    val weakRelease get() = BridgeHandles.weakRelease
    val weakSource get() = BridgeHandles.weakSource
    val weakResult get() = BridgeHandles.weakResult
    val boxType get() = BridgeHandles.boxType
    val boxRelease get() = BridgeHandles.boxRelease
    val boxScalar get() = BridgeHandles.boxScalar
    val boxBytes get() = BridgeHandles.boxBytes
    val boxTable get() = BridgeHandles.boxTable
    val boxPayload get() = BridgeHandles.boxPayload
    val boxProbe get() = BridgeHandles.boxProbe

    fun putTypeName(obj: Long, slot: Int, abi: Long): Int =
        BridgeHandles.putTypeName.invokeExact(obj, slot, abi) as Int

    fun readMatchingTypeName(obj: Long, slot: Int, first: Long, firstLength: Int,
                             second: Long, secondLength: Int, out: Long) {
        BridgeHandles.readMatchingTypeName.invokeExact(obj, slot, first, firstLength, second, secondLength, out)
    }

    fun asyncCall(receiver: Long, slot: Int, arg: Int, hasArg: Int, scalar: Int, allow: Int, storage: Long): Int =
        BridgeHandles.asyncCall.invokeExact(receiver, slot, arg, hasArg, scalar, allow, storage) as Int

    val abiVersion get() = BridgeHandles.abiVersion

    fun asyncPut(op: Long, iid: Guid, id: Long, callback: Long, mode: Int): Int =
        BridgeHandles.asyncPut.invokeExact(op, iid.abiLowBits, iid.abiHighBits, id, callback, mode) as Int

    fun tryCompleted(address: Long, slot: Int, scalar: Int, storage: Long): Int =
        BridgeHandles.tryCompleted.invokeExact(address, slot, scalar, storage) as Int

    fun activateInt32(address: Long, low: Long, high: Long, create: Int, base: Int, slot: Int, storage: Long): Int =
        BridgeHandles.activateInt32.invokeExact(address, low, high, create, base, slot, storage) as Int

    fun propertyRead(receiver: Long, slot: Int, kind: Int, storage: Long): Int =
        BridgeHandles.propertyRead.invokeExact(receiver, slot, kind, storage) as Int

    val ownedSize get() = BridgeHandles.ownedSize

    private val char16Layout = ValueLayout.JAVA_CHAR_UNALIGNED.withOrder(ByteOrder.LITTLE_ENDIAN)

    private class StringScratch {
        val storage = Arena.ofAuto().allocate(Long.SIZE_BYTES + stringCapacity.toLong() * Char.SIZE_BYTES, 8)
        val out = storage.address()
        val buffer = out + Long.SIZE_BYTES
        val chars = CharArray(stringCapacity)

        fun decode(result: Long): String {
            if (result == 0L) return ""
            val status = (result shr 32).toInt()
            if (status == 0) {
                val length = result.toInt()
                MemorySegment.copy(storage, char16Layout, Long.SIZE_BYTES.toLong(), chars, 0, length)
                return String(chars, 0, length)
            }
            return winRTConsumeOwnedHStringScalarResult(storage.get(JAVA_LONG, 0), status, checkHResult = true)
        }
    }

    // Reentrant getters finish before C writes the outer result. Capture the handle
    // before translating errors, which can itself call COM.
    private const val stringCapacity = 256
    private val strings = ThreadLocal.withInitial { StringScratch() }

    fun getString(obj: Long, slot: Int): String {
        val scratch = strings.get()
        return scratch.decode(BridgeHandles.getString.invokeExact(obj, slot, scratch.buffer, stringCapacity, scratch.out) as Long)
    }

    fun getIndexedString(obj: Long, slot: Int, index: Int): String {
        val scratch = strings.get()
        return scratch.decode(BridgeHandles.getIndexedString.invokeExact(obj, slot, index, scratch.buffer, stringCapacity, scratch.out) as Long)
    }

    fun getPacked32(obj: Long, slot: Int): Long =
        BridgeHandles.getPacked32.invokeExact(obj, slot) as Long

    fun invokeVoid(obj: Long, slot: Int): Int =
        BridgeHandles.invokeVoid.invokeExact(obj, slot) as Int

    fun invokeI32(obj: Long, slot: Int, arg32: Int): Int =
        BridgeHandles.invokeI32.invokeExact(obj, slot, arg32) as Int

    fun invokeI64(obj: Long, slot: Int, arg: Long): Int =
        BridgeHandles.invokeI64.invokeExact(obj, slot, arg) as Int

    fun invokePtr(obj: Long, slot: Int, arg: Long): Int =
        BridgeHandles.invokePtr.invokeExact(obj, slot, arg) as Int

    fun getWord64(obj: Long, slot: Int, out: Long): Int =
        BridgeHandles.getWord64.invokeExact(obj, slot, out) as Int

    fun getIndexedWord64(obj: Long, slot: Int, index: Int, out: Long): Int =
        BridgeHandles.getIndexedWord64.invokeExact(obj, slot, index, out) as Int

    fun optionalPacked32(obj: Long, low: Long, high: Long, slot: Int): Long =
        BridgeHandles.optionalPacked32.invokeExact(obj, low, high, slot) as Long

    fun readQueried(obj: Long, iid: Guid, slot: Int, array: Int, out: Long): Long =
        BridgeHandles.readQueried.invokeExact(obj, iid.abiLowBits, iid.abiHighBits, slot, array, out) as Long

    fun tryQiGetPacked32(obj: Long, low: Long, high: Long, slot: Int): Long =
        BridgeHandles.tryQiGetPacked32.invokeExact(obj, low, high, slot) as Long

    fun tryQiGetWord64(obj: Long, low: Long, high: Long, slot: Int, out: Long): Int =
        BridgeHandles.tryQiGetWord64.invokeExact(obj, low, high, slot, out) as Int

    fun tryQiGetArray(obj: Long, low: Long, high: Long, slot: Int, out: Long): Int =
        BridgeHandles.tryQiGetArray.invokeExact(obj, low, high, slot, out) as Int

    fun getArrayResult(obj: Long, slot: Int, out: Long): Int =
        BridgeHandles.getArrayResult.invokeExact(obj, slot, out) as Int

    fun queryIdentityAndAgility(obj: Long, out: Long): Int =
        BridgeHandles.queryIdentityAndAgility.invokeExact(obj, out) as Int

    fun queryIdentity(obj: Long, out: Long): Int =
        BridgeHandles.queryIdentity.invokeExact(obj, out) as Int

    fun queryIdentityAndClassName(obj: Long, out: Long): Int =
        BridgeHandles.queryIdentityAndClassName.invokeExact(obj, out) as Int

    fun activateAndQiDefault(factory: Long, low: Long, high: Long, trackerLow: Long, trackerHigh: Long, probe: Int, out: Long): Int =
        BridgeHandles.activateAndQiDefault.invokeExact(factory, low, high, trackerLow, trackerHigh, probe, out) as Int

    fun compactType(count: Int, tables: Long, size: Int, entries: Long, fallbacks: Long): Long =
        BridgeHandles.compactType.invokeExact(count, tables, size, entries, fallbacks) as Long

    fun compactAllocate(type: Long, handle: Long, initial: Long): Long =
        BridgeHandles.compactAllocate.invokeExact(type, handle, initial) as Long

    fun compactRecycle(type: Long, base: Long) {
        BridgeHandles.compactRecycle.invokeExact(type, base)
    }

    fun compactDestroy(type: Long) {
        BridgeHandles.compactDestroy.invokeExact(type)
    }

    fun fullEntry(index: Int): RawAddress = BridgeHandles.fullEntries[index]

    fun getWeakReference(obj: Long, out: Long): Int = BridgeHandles.getWeakReference.invokeExact(obj, out) as Int

    fun bumpEpoch() { BridgeHandles.bumpEpoch.invokeExact() }

    fun mapTryLookupHString(obj: Long, has: Int, lookup: Int, key: Long, out: Long, flags: Int, expected: Long): Long =
        BridgeHandles.mapTryLookupHString.invokeExact(obj, has, lookup, key, out, flags, expected) as Long

    fun mapHasKeyHString(obj: Long, slot: Int, key: Long): Int =
        BridgeHandles.mapHasKeyHString.invokeExact(obj, slot, key) as Int

    fun vectorIndexOfHString(obj: Long, slot: Int, key: Long): Long =
        BridgeHandles.vectorIndexOfHString.invokeExact(obj, slot, key) as Long

    fun mapTryLookupUtf16(obj: Long, has: Int, lookup: Int, chars: Long, length: Int, out: Long, flags: Int, expected: Long): Long =
        BridgeHandles.mapTryLookupUtf16.invokeExact(obj, has, lookup, chars, length, out, flags, expected) as Long

    fun mapHasKeyUtf16(obj: Long, slot: Int, chars: Long, length: Int): Int =
        BridgeHandles.mapHasKeyUtf16.invokeExact(obj, slot, chars, length) as Int

    fun vectorIndexOfUtf16(obj: Long, slot: Int, chars: Long, length: Int): Long =
        BridgeHandles.vectorIndexOfUtf16.invokeExact(obj, slot, chars, length) as Long

    fun releaseBatch(pointers: Long, count: Int) {
        BridgeHandles.releaseBatch.invokeExact(pointers, count)
    }
}

@PublishedApi
@InternalWinRTApi
internal fun winRTJvmGetString(instance: RawComPtr, slot: Int): String {
    if (JvmNativeBridge.isAvailable) return JvmNativeBridge.getString(instance.asRawAddress().value, slot)
    return withVtablePointerResult(instance, slot) { hr, handle ->
        winRTConsumeOwnedHStringScalarResult(handle.value, hr, checkHResult = true)
    }
}

internal actual fun projectedStringGetAt(instance: RawComPtr, slot: Int, index: UInt): String =
    winRTJvmGetIndexedString(instance, slot, index)

@InternalWinRTApi
internal fun winRTJvmGetIndexedString(instance: RawComPtr, slot: Int, index: UInt): String {
    if (JvmNativeBridge.isAvailable) return JvmNativeBridge.getIndexedString(instance.asRawAddress().value, slot, index.toInt())
    return withVtablePointerResult(instance, slot, index) { hr, handle ->
        winRTConsumeOwnedHStringScalarResult(handle.value, hr, checkHResult = true)
    }
}

// External inline projections can call this stable runtime seam without referencing bridge internals.
@PublishedApi
@InternalWinRTApi
internal fun winRTJvmPackedGetter(instance: RawComPtr, slot: Int): Long =
    winRTJvmPackedGetterBits(instance.value, slot)

@InternalWinRTApi
internal fun winRTJvmPackedGetterBits(bits: Long, slot: Int): Long {
    if (JvmNativeBridge.isAvailable) return JvmNativeBridge.getPacked32(bits, slot)
    return packedGetterFfm(RawComPtr(bits), slot)
}

private fun packedGetterFfm(instance: RawComPtr, slot: Int): Long {
    return acquireNativeScalarScratchFrame().use { frame ->
        val hr = ComVtableInvoker.invokeArgs(instance, slot, frame.pointer)
        (hr.toLong() shl 32) or (frame.readInt64() and 0xffffffffL)
    }
}

// The JVM scratch decoder has already checked the HRESULT and transferred its output.
@PublishedApi
internal fun winRTAdoptForPublication(
    pointer: RawComPtr, interfaceId: Guid, marshalingType: WinRTObjectReferenceMarshalingType,
): IInspectableReference = winRTAdoptForPublication(pointer.value, 0, interfaceId, marshalingType)

internal actual fun tryActivateDefaultInstance(
    factory: ActivationFactoryReference,
    interfaceId: Guid,
    marshalingType: WinRTObjectReferenceMarshalingType,
    unpublished: Boolean,
    target: WinRTObjectBase<*>?,
): IInspectableReference? {
    // The typed IInspectable overload promises a separate QI reference, even on equality.
    if (!JvmNativeBridge.isAvailable || interfaceId == IID.IInspectable) return null
    return acquireNativeStructScratchFrame(16, 8).use { frame ->
        val tracker = IID.IReferenceTracker
        frame.writePointerAt(8, RawAddress.Null)
        try {
            val result = factory.readOwnedAbiResult { active ->
                val hr = JvmNativeBridge.activateAndQiDefault(
                    active.asRawAddress().value, interfaceId.abiLowBits, interfaceId.abiHighBits,
                    tracker.abiLowBits, tracker.abiHighBits,
                    if (marshalingType === WinRTObjectReferenceMarshalingType.Unknown) 0 else 1,
                    frame.pointer.value,
                )
                WinRTPlatformApi.checkSucceededRaw(hr)
                frame.readPointerAt(0)
            }
            if (target != null && result.value != 0L && frame.readPointerAt(8).value == 0L) {
                target.initializeFusedOwner(result.value, false)
                return null
            }
            ActivationFactoryReferenceSupport.wrapActivatedInstance(result, interfaceId, marshalingType, frame, unpublished)
        } finally {
            // The factory lease or owner construction can fail before tracker adoption.
            val unclaimed = frame.readPointerAt(8)
            if (!PlatformAbi.isNull(unclaimed)) WinRTPlatformApi.releaseRaw(unclaimed)
        }
    }
}

internal actual fun ComObjectReference.readWeakReferencePointer(): RawAddress {
    if (!JvmNativeBridge.isAvailable) return readWeakReferenceViaQuery()
    if (!hasEmbeddedOwner && !comPtr.canUseScopedQueryInterfaceLease) return readWeakReferenceViaQuery()
    return readOwnedAbiResult(::bridgeWeakResult)
}

private fun bridgeWeakResult(pointer: RawComPtr): RawAddress {
    val result = JvmNativeBridge.weakResult.invokeExact(pointer.value) as Long
    if (result < 0L) WinRTPlatformApi.checkSucceededRaw(result.toInt())
    return RawAddress(result)
}

internal actual fun readAgileEventWeakReference(pointer: RawComPtr): RawAddress {
    if (JvmNativeBridge.isAvailable) return bridgeWeakResult(pointer)
    var owned = RawAddress.Null
    try {
        tryWithLeasedQueryInterface(pointer, IID.IWeakReferenceSource, { false }, { RawComPtr.Null }) { source ->
            withVtablePointerResult(source, WeakReferenceSourceVftblSlots.GetWeakReference) { hr, weak ->
                if (hr < 0) throwOwnedInterfaceResultFailure(hr, weak, "IWeakReferenceSource.GetWeakReference")
                owned = weak
            }
        }
        return owned
    } catch (failure: Throwable) {
        if (owned != RawAddress.Null) ComWrappersSupport.failOwnedProjection(owned, failure)
        throw failure
    }
}

internal actual object PlatformValueBox {
    actual val available get() = JvmNativeBridge.isAvailable

    // A descriptor may outlive its metadata owner. The stub is shared by every
    // descriptor loaded by this runtime and never captures a value or factory.
    private val callback by lazy {
        val signature = FunctionDescriptor.of(JAVA_INT, JAVA_LONG, JAVA_LONG, JAVA_INT, JAVA_LONG, JAVA_LONG, JAVA_LONG)
        val target = java.lang.invoke.MethodHandles.lookup().findStatic(
            PlatformValueBox::class.java, "dispatch", signature.toMethodType(),
        )
        Linker.nativeLinker().upcallStub(target, signature, Arena.ofAuto())
    }

    @JvmStatic
    private fun dispatch(type: Long, payload: Long, slot: Int, a: Long, b: Long, c: Long): Int =
        dispatchValueBox(type, payload, slot, a, b, c)

    actual fun prepare(ids: Long, name: Long, size: Int, property: Int, slot: Int, flags: Int): Long =
        if (flags and 0x78 != 0 && !JvmNativeBridge.supportsStringBoxes) 0L
        else JvmNativeBridge.boxType.invokeExact(ids, name, size, property, slot, flags, callback.address()) as Long

    actual fun release(type: Long) {
        JvmNativeBridge.boxRelease.invokeExact(type)
    }

    actual fun scalar(type: Long, bits: Long): Long = JvmNativeBridge.boxScalar.invokeExact(type, bits) as Long
    actual fun bytes(type: Long, payload: Long): Long = JvmNativeBridge.boxBytes.invokeExact(type, payload) as Long
    actual fun table(index: Int): Long = JvmNativeBridge.boxTable.invokeExact(index) as Long
    actual fun payload(candidate: Long, type: Long): Long = JvmNativeBridge.boxPayload.invokeExact(candidate, type) as Long
    actual fun probe(type: Long, candidate: Long): Int = JvmNativeBridge.boxProbe.invokeExact(type, candidate) as Int
}

@PublishedApi
@InternalWinRTApi
internal fun winRTJvmInvokeVoid(instance: RawComPtr, slot: Int): Int =
    winRTJvmInvokeVoidBits(instance.value, slot)

@InternalWinRTApi
internal fun winRTJvmInvokeVoidBits(bits: Long, slot: Int): Int =
    if (JvmNativeBridge.isAvailable) JvmNativeBridge.invokeVoid(bits, slot)
    else ComVtableInvoker.invoke(RawComPtr(bits), slot)

@PublishedApi
@InternalWinRTApi
internal fun winRTJvmInvokeI32(instance: RawComPtr, slot: Int, arg: Int): Int =
    winRTJvmInvokeI32Bits(instance.value, slot, arg)

@InternalWinRTApi
internal fun winRTJvmInvokeI32Bits(bits: Long, slot: Int, arg: Int): Int =
    if (JvmNativeBridge.isAvailable) JvmNativeBridge.invokeI32(bits, slot, arg)
    else ComVtableInvoker.invokeArgs(RawComPtr(bits), slot, arg)

@PublishedApi
@InternalWinRTApi
internal fun winRTJvmInvokeI64(instance: RawComPtr, slot: Int, arg: Long): Int =
    if (JvmNativeBridge.isAvailable) JvmNativeBridge.invokeI64(instance.value, slot, arg)
    else ComVtableInvoker.invokeArgs(instance, slot, arg)

@PublishedApi
@InternalWinRTApi
internal fun winRTJvmInvokePtr(instance: RawComPtr, slot: Int, arg: Long): Int =
    if (JvmNativeBridge.isAvailable) JvmNativeBridge.invokePtr(instance.value, slot, arg)
    else ComVtableInvoker.invokeArgs(instance, slot, RawAddress(arg))
