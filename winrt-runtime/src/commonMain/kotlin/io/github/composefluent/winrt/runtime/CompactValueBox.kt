@file:OptIn(kotlin.concurrent.atomics.ExperimentalAtomicApi::class)

package io.github.composefluent.winrt.runtime

import kotlin.concurrent.atomics.AtomicLong
import kotlin.reflect.KClass

internal expect object PlatformValueBox {
    val available: Boolean
    fun prepare(ids: Long, name: Long, size: Int, property: Int, slot: Int, flags: Int): Long
    fun release(type: Long)
    fun scalar(type: Long, bits: Long): Long
    fun bytes(type: Long, payload: Long): Long
    fun table(index: Int): Long
    fun payload(candidate: Long, type: Long): Long
    fun probe(type: Long, candidate: Long): Int
}

// Each closed type retains only its decoder for cold calls. Retaining the adapter here
// would root the descriptor, its cleanup token and the native pool indefinitely.
private val readerLock = PlatformLock()
private val readers = mutableMapOf<Long, WinRTValueReader<*>>()

@kotlin.concurrent.Volatile private var boxTables: LongArray? = null

// Only the first word is public on a foreign COM object. Match an immutable
// table before asking C to adjust a secondary pointer and expose its decoder.
internal fun readValueBox(pointer: RawAddress): Any? {
    val tables = boxTables ?: return null
    if (pointer == RawAddress.Null || PlatformAbi.readPointer(pointer).value !in tables) return null
    val type = PlatformValueBox.payload(pointer.value, 0)
    val reader = readerLock.withLock { readers[type] } ?: return null
    val payload = PlatformValueBox.payload(pointer.value, type)
    return if (payload == 0L) null else reader.read(RawAddress(payload))
}

internal fun probeValueBox(pointer: RawAddress): UInt? = readerLock.withLock {
    for (type in readers.keys) {
        val count = PlatformValueBox.probe(type, pointer.value)
        if (count > 0) return count.toUInt()
    }
    null
}

internal fun dispatchValueBox(type: Long, payload: Long, slot: Int, a: Long, b: Long, c: Long): Int = try {
    if (slot == -1) {
        readerLock.withLock { readers.remove(type) }
        0
    } else {
        val reader = readerLock.withLock { checkNotNull(readers[type]) }
        val value = reader.read(RawAddress(payload))
        when (slot) {
            0 -> {
                PlatformAbi.writePointer(RawAddress(a), NativeStringMarshaller.toOwnedAbi(value.toString()))
                0
            }
            in 1..4 -> createValueHost(value, createCustomPropertyProviderDefinition()).use { host ->
                val p = host.initialPrimaryReference().asRawComPtr()
                when (slot) {
                    1 -> ComVtableInvoker.invokeArgs(p, 6, RawAddress(a), RawAddress(b))
                    2 -> ComVtableInvoker.invokeArgs(p, 7, RawAddress(a), RawAddress(b), RawAddress(c))
                    else -> ComVtableInvoker.invokeArgs(p, slot + 5, RawAddress(a))
                }
            }
            else -> {
                ValueBoxingInterop.writePropertyValue(PropertyType.scalarGetters[slot - 8], value, RawAddress(a))
                0
            }
        }
    }
} catch (error: Throwable) {
    try { ExceptionHelpers.hResultFromException(error).value } catch (_: Throwable) { KnownHResults.E_FAIL.value }
}

private fun boxCleanup(address: Long) = FinalizationHook().create { PlatformValueBox.release(address) }

internal class CompactValueBox private constructor(
    private val address: Long,
    private val adapter: WinRTValueAdapter<*>,
    private val descriptorGeneration: Any,
    private val typeGeneration: Any,
    private val custom: Boolean,
) {
    private val cleanup = boxCleanup(address)
    private val word = adapter.argumentWordWriter

    fun create(value: Any): RawAddress {
        val raw = try {
            if (word != null) PlatformValueBox.scalar(address, word.encode(value))
            else createBytes(value)
        } finally {
            winRTKeepAlive(cleanup)
        }
        check(raw != 0L) { "Unable to allocate IReference" }
        return RawAddress(raw)
    }

    private fun createBytes(value: Any): Long {
        val layout = adapter.abiLayout
        val ownsStrings = adapter.descriptor.hstringMask != 0
        // A generated owning writer zeroes its layout and rolls back partial writes.
        return acquireNativeStructScratchFrame(layout.byteSize, layout.byteAlignment, clear = !ownsStrings).use {
            val pointer = it.pointer
            adapter.writeValue(value, pointer)
            var box = 0L
            try {
                box = PlatformValueBox.bytes(address, pointer.value)
                box
            } finally {
                if (box == 0L && ownsStrings) adapter.disposeValue(pointer)
            }
        }
    }

    companion object {
        private fun customEnabled() = FeatureSwitches.enableDefaultCustomTypeMappings &&
            FeatureSwitches.enableICustomPropertyProviderSupport

        fun resolve(iid: Guid, value: Any, declared: KClass<*>? = null): CompactValueBox? {
            if (!PlatformValueBox.available || FeatureSwitches.traceCcw) return null
            val descriptorGeneration = ValueBoxingMetadata.referenceArgumentGeneration
            val typeGeneration = WinRTTypeRegistry.referenceArgumentGeneration
            val cachedCodec = ValueBoxingInterop.adapterForReferenceInterface(iid)
            // A prior invariant lookup already checked the class and IID indexes.
            // Revalidate both registries before reusing that exact codec.
            cachedCodec?.descriptor?.compactBox?.let {
                if (it.adapter === cachedCodec && it.descriptorGeneration === descriptorGeneration &&
                    it.typeGeneration === typeGeneration && it.custom == customEnabled() &&
                    cachedCodec.projectedClass == (declared ?: value::class) && value !is Array<*>
                ) return it
            }
            val metadata = ValueBoxingMetadata.invariantReferenceHostMetadata(iid, value, declared)
            val adapter = if (metadata != null) {
                val codec = cachedCodec ?: ValueBoxingInterop.adapterForReferenceInterface(iid) ?: return null
                if (codec.descriptor !== metadata) return null
                if (!metadata.isPackedStruct && !metadata.isBlittableStruct && metadata.hstringMask == 0 &&
                    !(BuiltInValueTypes.byNullableIid[iid] === metadata &&
                        (codec.argumentWordWriter != null || metadata.projectedClass == Guid::class))) return null
                codec
            } else {
                val enum = ValueBoxingMetadata.enumMetadataForClass(value::class) ?: return null
                if (enum.nullableInterfaceId != iid) return null
                ValueBoxingInterop.requireValueAdapter(value::class).takeIf {
                    it.projectedClass == value::class && it.argumentWordWriter != null && it.queriedScalarReader != null
                } ?: return null
            }
            val size = adapter.abiLayout.byteSize
            if (size !in 1L..32L || adapter.abiLayout.byteAlignment > 8) return null
            val custom = customEnabled()
            val property = WinRTValueBoxing.propertyTypeForReferenceInterface(iid)
                ?: if (WinRTValueBoxing.isPropertyValueCompatible(value)) WinRTValueBoxing.propertyTypeOf(value) else null
            val name = WinRTValueBoxing.boxedRuntimeClassNameForReferenceInterface(iid)
                ?: WinRTValueBoxing.boxedRuntimeClassNameForValue(value)
            val flags = (adapter.descriptor.hstringMask shl 3) or (if (property != null) 1 else 0) or
                (if (WinRTValueBoxing.isNumericScalar(value)) 2 else 0) or (if (custom) 4 else 0)
            // Keep in sync with VB_* in kotlin_winrt_value_box.h.
            val ids = arrayOf(IID.IPropertyValue, iid, IID.IStringable, IID.ICustomPropertyProvider,
                IID.IWeakReferenceSource, IID.IMarshal, IID.IAgileObject, IID.IInspectable, IID.IUnknown,
                IID.IReferenceTrackerTarget, IID.IReferenceTrackerExtension, IID.IWeakReference)
            val address = PlatformAbi.confinedScope().use { scope ->
                val data = PlatformAbi.allocateBytes(scope, 16L * ids.size, 8)
                ids.forEachIndexed { index, id -> id.writeTo(PlatformAbi.slice(data, 16L * index, 16)) }
                val hstring = name?.let { NativeStringMarshaller.toOwnedAbi(it) } ?: RawAddress.Null
                try {
                    PlatformValueBox.prepare(data.value, hstring.value, size.toInt(), property?.code ?: 0,
                        property?.getterSlot ?: -1, flags)
                } finally {
                    NativeStringMarshaller.disposeAbi(hstring)
                }
            }
            if (address == 0L) return null
            val result = try {
                readerLock.withLock {
                    if (boxTables == null) boxTables = LongArray(6) { PlatformValueBox.table(it) }
                    readers[address] = adapter.readOwnedValue
                }
                CompactValueBox(address, adapter, descriptorGeneration, typeGeneration, custom)
            } catch (failure: Throwable) {
                PlatformValueBox.release(address)
                throw failure
            }
            adapter.descriptor.compactBox = result
            return result
        }
    }
}

// A value-class copy must not consume another owner's AddRef, even after a pooled
// address is reused. Tokens identify a slot and its generation, never just an address.
// Only simultaneous outstanding scopes require additional storage.
internal object ReferenceArguments {
    private const val STEP = 1L shl 24
    private class Slot {
        val generation = AtomicLong(0)
        var pointer = RawAddress.Null
        var host: WinRTInspectableComObject? = null
    }

    private val growth = PlatformLock()
    @kotlin.concurrent.Volatile private var slots = Array(16) { Slot() }

    fun own(pointer: RawAddress, host: WinRTInspectableComObject? = null): WinRTReferenceProjection.StructArgument {
        try {
            while (true) {
                val current = slots
                for (index in current.indices) {
                    val slot = current[index]
                    val free = slot.generation.load()
                    if (free and 1L != 0L || free < 0L) continue
                    val token = free + STEP + (index.toLong() shl 1) + 1
                    if (!slot.generation.compareAndSet(free, token)) continue
                    slot.host = host
                    slot.pointer = pointer
                    return WinRTReferenceProjection.StructArgument(token)
                }
                growth.withLock {
                    if (current === slots) {
                        check(current.size < STEP / 2)
                        slots = Array(current.size * 2) { current.getOrNull(it) ?: Slot() }
                    }
                }
            }
        } catch (failure: Throwable) {
            if (host != null) host.close() else WinRTPlatformApi.releaseRaw(pointer)
            throw failure
        }
    }

    private fun slot(token: Long) = slots[((token and (STEP - 1)) ushr 1).toInt()]

    fun pointer(token: Long): RawAddress {
        if (token == 0L) return RawAddress.Null
        val slot = slot(token)
        val pointer = slot.pointer
        check(slot.generation.load() == token)
        return pointer
    }

    fun close(token: Long) {
        if (token == 0L) return
        val slot = slot(token)
        if (!slot.generation.compareAndSet(token, -1)) return
        val host = slot.host
        val pointer = slot.pointer
        slot.host = null
        slot.generation.store(token and -STEP)
        if (host != null) host.close() else WinRTPlatformApi.releaseRaw(pointer)
    }
}
