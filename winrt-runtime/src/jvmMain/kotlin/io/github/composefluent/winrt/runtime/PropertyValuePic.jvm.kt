package io.github.composefluent.winrt.runtime

import java.lang.foreign.Arena
import java.lang.foreign.FunctionDescriptor
import java.lang.foreign.Linker
import java.lang.foreign.SymbolLookup
import java.lang.foreign.ValueLayout.JAVA_INT
import java.lang.foreign.ValueLayout.JAVA_LONG
import java.util.concurrent.atomic.AtomicLongArray

private object PropertyTables {
    private val kernel = SymbolLookup.libraryLookup("kernel32", Arena.global())
    private val module = Linker.nativeLinker().downcallHandle(kernel.find("GetModuleHandleW").orElseThrow(),
        FunctionDescriptor.of(JAVA_LONG, JAVA_LONG))
    private val fromAddress = Linker.nativeLinker().downcallHandle(kernel.find("GetModuleHandleExW").orElseThrow(),
        FunctionDescriptor.of(JAVA_INT, JAVA_INT, JAVA_LONG, JAVA_LONG))
    private val name = Arena.ofAuto().allocateFrom("WinTypes.dll", Charsets.UTF_16LE)
    private val tables = AtomicLongArray(24)
    private val references = AtomicLongArray(24)

    @Volatile private var system = 0L

    fun isSystem(table: Long): Boolean {
        val host = system.takeIf { it != 0L } ?: (module.invokeExact(name.address()) as Long).also { system = it }
        if (host == 0L) return false
        return acquireNativeScalarScratchFrame().use { frame ->
            fromAddress.invokeExact(6, table, frame.pointer.value) as Int != 0 && frame.readInt64() == host
        }
    }

    fun learn(table: Long, kind: Int, reference: Boolean) {
        if (kind !in 1..12 && kind !in 1025..1036) return
        val target = if (reference) references else tables
        if (isSystem(table)) target.compareAndSet(if (kind > 1024) kind - 1013 else kind - 1, 0L, table)
    }

    // Negative codes select slot 6 of a verified reference.
    fun lookup(table: Long, canonical: Boolean = false): Int {
        for (i in 0 until 24) {
            val code = if (i < 12) i + 1 else i + 1013
            if (tables.get(i) == table) return if (canonical && references.get(i) == 0L) 0 else code
            if (!canonical && references.get(i) == table) return -code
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
    if (slot == -3) return if (PropertyTables.isSystem(table)) 1 else 0
    if (slot == -2 || slot == -4) {
        PropertyTables.learn(table, kind, slot == -4)
        return 0
    }
    val found = PropertyTables.lookup(table)
    if (slot != -5 && found == 0 && PropertyTables.isSystem(table)) {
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
