package io.github.composefluent.winrt.runtime

import java.lang.foreign.Arena
import java.lang.foreign.FunctionDescriptor
import java.lang.foreign.Linker
import java.lang.foreign.SymbolLookup
import java.lang.foreign.ValueLayout.JAVA_INT
import java.lang.foreign.ValueLayout.JAVA_LONG
import java.util.concurrent.atomic.AtomicLongArray
import java.util.concurrent.atomic.AtomicReference

@Volatile private var hasPropertyTable = false
internal actual fun markPropertyTablePublished() { hasPropertyTable = true }

@Suppress("NOTHING_TO_INLINE")
internal actual inline fun readEmbeddedInterfacePointer(receiver: WinRTObjectBase<*>, bits: Long, slot: Int): RawAddress =
    try {
        withVtablePointerResult(RawComPtr(bits), slot) { hr, pointer ->
            if (hr < 0) throwOwnedInterfaceResultFailure(hr, pointer, "WinRT call")
            pointer
        }
    } catch (failure: Throwable) {
        finishFailedGetter(receiver, failure)
    }

internal actual fun pinExternalInspectableTable(table: Long): Boolean = PropertyTables.pinExternal(table)

private object PropertyTables {
    private val excluded by lazy {
        excludedInspectableModules.map { Arena.global().allocateFrom(it, Charsets.UTF_16LE) }
    }

    fun pinExternal(table: Long): Boolean = acquireNativeScalarScratchFrame().use { frame ->
        // FROM_ADDRESS | UNCHANGED_REFCOUNT for classification, then FROM_ADDRESS | PIN.
        if (fromAddress.invokeExact(6, table, frame.pointer.value) as Int == 0) return false
        val owner = frame.readInt64()
        if (owner == module.invokeExact(0L) as Long) return false
        if (PlatformValueBox.available) {
            if (fromAddress.invokeExact(6, PlatformValueBox.table(0), frame.pointer.value) as Int == 0 ||
                frame.readInt64() == owner) return false
        }
        for (name in excluded) {
            if (module.invokeExact(name.address()) as Long == owner) return ExcludedInspectablePage.reject(table)
        }
        fromAddress.invokeExact(5, table, frame.pointer.value) as Int != 0 && frame.readInt64() == owner
    }

    private val kernel = SymbolLookup.libraryLookup("kernel32", Arena.global())
    private val module = Linker.nativeLinker().downcallHandle(kernel.find("GetModuleHandleW").orElseThrow(),
        FunctionDescriptor.of(JAVA_LONG, JAVA_LONG))
    private val fromAddress = Linker.nativeLinker().downcallHandle(kernel.find("GetModuleHandleExW").orElseThrow(),
        FunctionDescriptor.of(JAVA_INT, JAVA_INT, JAVA_LONG, JAVA_LONG))
    private val name = Arena.ofAuto().allocateFrom("WinTypes.dll", Charsets.UTF_16LE)
    private val tables = AtomicLongArray(24)
    private val references = AtomicLongArray(24)

    private val imageInfo = Linker.nativeLinker().downcallHandle(kernel.find("K32GetModuleInformation").orElseThrow(),
        FunctionDescriptor.of(JAVA_INT, JAVA_LONG, JAVA_LONG, JAVA_LONG, JAVA_INT))
    private data class Entry(val table: Long, val match: Int)
    private val learned = AtomicReference(emptyArray<Entry>())

    @Volatile private var system = 0L
    @Volatile private var imageEnd = 0L

    fun inSystemImage(table: Long): Boolean = table < imageEnd && table >= system

    fun classify(table: Long): Int {
        val owner = acquireNativeScalarScratchFrame().use { frame ->
            if (fromAddress.invokeExact(6, table, frame.pointer.value) as Int == 0) return 0
            frame.readInt64()
        }
        val host = system.takeIf { it != 0L } ?: (module.invokeExact(name.address()) as Long)
        if (host != owner) return 2
        if (imageEnd == 0L) acquireNativeStructScratchFrame(24, 8).use { frame ->
            if (imageInfo.invokeExact(-1L, host, frame.pointer.value, 24) as Int != 0) {
                system = host
                imageEnd = host + frame.readPointerAt(8).value.toUInt().toLong()
            }
        }
        return 1
    }

    fun learn(table: Long, kind: Int, slot: Int) {
        if (kind !in 1..12 && kind !in 1025..1036) return
        if (slot == -6) {
            acquireNativeScalarScratchFrame().use { frame ->
                if (fromAddress.invokeExact(5, table, frame.pointer.value) as Int == 0) return
            }
        } else {
            if (classify(table) != 1) return
            val target = if (slot == -4) references else tables
            val index = if (kind > 1024) kind - 1013 else kind - 1
            if (!target.compareAndSet(index, 0L, table) && target.get(index) != table) return
        }
        val entry = Entry(table, if (slot == -2) kind else -kind)
        while (true) {
            val entries = learned.get()
            if (entries.size >= (if (slot == -6) 64 else 112) || entries.any { it.table == table }) return
            if (learned.compareAndSet(entries, entries + entry)) return
        }
    }

    // Negative codes select slot 6 of a verified reference.
    fun lookup(table: Long, canonical: Boolean = false): Int {
        for (entry in learned.get()) {
            if (entry.table != table) continue
            val code = entry.match
            if (!canonical) return code
            if (code < 0 || references.get(if (code > 1024) code - 1013 else code - 1) == 0L) return 0
            return code
        }
        return 0
    }
}

internal actual fun propertyRead(receiver: RawAddress, slot: Int, kind: Int, storage: RawAddress): Int {
    if (JvmNativeBridge.isAvailable) return JvmNativeBridge.propertyRead(receiver.value, slot, kind, storage.value)
    PlatformAbi.zeroBytes(storage, 16)
    val pointer = if (slot < 0) receiver else {
        val hr = ComVtableInvoker.invokeArgs(receiver.asRawComPtr(), slot, storage)
        if (hr < 0) return hr
        PlatformAbi.readPointer(storage)
    }
    if (pointer.value == 0L) return 0
    val table = PlatformAbi.readInt64(pointer)
    if (slot == -3) return PropertyTables.classify(table)
    if (slot == -2 || slot == -4 || slot == -6) {
        PropertyTables.learn(table, kind, slot)
        return 0
    }
    if (slot < 0) PlatformAbi.writePointer(storage, pointer)
    val found = PropertyTables.lookup(table)
    if (slot != -5 && found == 0 && PropertyTables.inSystemImage(table)) {
        return WinRTValueBoxing.withQueriedInterface(pointer, IID.IUnknown) { canonical ->
            val canonicalKind = PropertyTables.lookup(PlatformAbi.readInt64(canonical), canonical = true)
            readVerifiedProperty(pointer, canonical, kind, canonicalKind, storage)
        } ?: 0
    }
    return readVerifiedProperty(pointer, pointer, kind, found, storage)
}

private fun readVerifiedProperty(
    pointer: RawAddress, reader: RawAddress, kind: Int, match: Int, storage: RawAddress,
): Int {
    val found = kotlin.math.abs(match)
    if (found == 0 || (kind != 0 && found != kind)) return 0
    val getter = if (match < 0) 6 else PropertyType.fromCode(found).getterSlot
    PlatformAbi.writeInt64(storage, 0)
    val hr = if (found > 1024) {
        ComVtableInvoker.invokeArgs(reader.asRawComPtr(), getter, PlatformAbi.slice(storage, 8, 8), storage)
    } else ComVtableInvoker.invokeArgs(reader.asRawComPtr(), getter, storage)
    if (hr < 0) {
        PlatformAbi.writePointer(storage, pointer)
        return hr
    }
    WinRTPlatformApi.releaseRaw(pointer)
    return found
}

@PublishedApi
internal actual fun readOwnedInspectable(receiver: ComObjectReference, slot: Int): Any? =
    if (hasPropertyTable) readFusedProperty(receiver, slot)
    else ComWrappersSupport.projectOwnedInspectable(
        winRTReadOwnedInterfaceGetter(receiver, slot), tryUseCache = true, unwrapManaged = true,
    )

@PublishedApi
internal actual fun readOwnedInspectable(receiver: WinRTObjectBase<*>, slot: Int): Any? =
    if (hasPropertyTable) readFusedProperty(receiver, slot)
    else ComWrappersSupport.projectOwnedInspectable(
        winRTReadOwnedInterfaceGetter(receiver, slot), tryUseCache = true, unwrapManaged = true,
    )

private fun NativeStructScratchFrame.decodeProperty(code: Int): Any? {
    if (code == 4) return readInt32Carrier()
    if (code == 1028) return consumeOwnedInt32Array(readPointerAt(0), readPointerAt(8).value.toInt())
    val type = PropertyType.fromCode(code)
    if (code > 1024) {
        val adapter = checkNotNull(ValueBoxingInterop.adapterForPropertyTypeArray(type))
        return adapter.consumeOwnedArray(readPointerAt(8).value.toInt(), readPointerAt(0))
    }
    if (type == PropertyType.String) {
        val handle = readPointerAt(0)
        return try { NativeStringMarshaller.fromAbi(handle) } finally { NativeStringMarshaller.disposeAbi(handle) }
    }
    return checkNotNull(ValueBoxingInterop.adapterForPropertyType(type)).readValue(pointer)
}

internal actual inline fun tryConsumeSystemProperty(pointer: RawAddress, hit: (Any?) -> Nothing) {
    acquireNativeStructScratchFrame(16, 8, clear = false).use { frame ->
        val code = propertyRead(pointer, -1, 0, frame.pointer)
        if (code < 0) throwOwnedInterfaceResultFailure(code, pointer, "IPropertyValue")
        if (code > 0) hit(frame.decodeProperty(code))
    }
}

@Suppress("NOTHING_TO_INLINE")
private inline fun readFusedProperty(receiver: Any, slot: Int): Any? =
    acquireNativeStructScratchFrame(16, 8, clear = false).use { frame ->
        var code = 0
        val raw = receiver.readLeasedProperty(slot, 0, frame) { code = it }
        if (code > 0) frame.decodeProperty(code)
        else ComWrappersSupport.projectOwnedInspectableAfterPicMiss(raw, tryUseCache = true, unwrapManaged = true)
    }

private inline fun <T> readProperty(
    receiver: IWinRTObject, slot: Int, expected: Int, decode: (NativeStructScratchFrame, Int) -> T, cast: (Any?) -> T,
): T = acquireNativeStructScratchFrame(16, 8, clear = false).use { frame ->
    var code = 0
    val raw = (if (receiver is WinRTObjectBase<*>) receiver else receiver.nativeObject).readLeasedProperty(slot, expected, frame) { code = it }
    if (code > 0) decode(frame, code)
    else cast(ComWrappersSupport.projectOwnedInspectable(raw, tryUseCache = true, unwrapManaged = true))
}

private inline fun Any.readLeasedProperty(
    slot: Int, expected: Int, frame: NativeStructScratchFrame, crossinline report: (Int) -> Unit,
): RawAddress {
    var code = 0
    try {
        return readPropertyAddress({ owned, failure ->
            if (owned.value != 0L) ComWrappersSupport.failOwnedProjection(owned, failure)
            throw failure
        }) { active ->
            code = propertyRead(active.asRawAddress(), slot, expected, frame.pointer)
            report(code)
            if (code < 0) throwOwnedInterfaceResultFailure(code, frame.readPointerAt(0), "WinRT call")
            if (code == 0) frame.readPointerAt(0) else RawAddress.Null
        }
    } catch (failure: Throwable) {
        if (code == 12 || code > 1024) failure.attemptRelease { frame.decodeProperty(code) }
        throw failure
    }
}

@PublishedApi
internal actual fun readOwnedInspectableAsInt32(receiver: IWinRTObject, slot: Int): Int =
    readProperty(receiver, slot, 4, { frame, _ -> frame.readInt32Carrier() }, { it as Int })

@PublishedApi
internal actual fun readOwnedInspectableAsInt64(receiver: IWinRTObject, slot: Int): Long =
    readProperty(receiver, slot, 6, { frame, _ -> frame.readInt64Carrier() }, { it as Long })

@PublishedApi
internal actual fun readOwnedInspectableAsSingle(receiver: IWinRTObject, slot: Int): Float =
    readProperty(receiver, slot, 8, { frame, _ -> Float.fromBits(frame.readInt32Carrier()) }, { it as Float })

@PublishedApi
internal actual fun readOwnedInspectableAsDouble(receiver: IWinRTObject, slot: Int): Double =
    readProperty(receiver, slot, 9, { frame, _ -> Double.fromBits(frame.readInt64Carrier()) }, { it as Double })

@PublishedApi
internal actual fun readOwnedInspectableAsBoolean(receiver: IWinRTObject, slot: Int): Boolean =
    readProperty(receiver, slot, 11, { frame, _ -> frame.readInt8Carrier().toInt() != 0 }, { it as Boolean })

@PublishedApi
internal actual fun readOwnedInspectableAsString(receiver: IWinRTObject, slot: Int): String =
    readProperty(receiver, slot, 12, { frame, code -> frame.decodeProperty(code) as String }, { it as String })
