@file:OptIn(ExperimentalUnsignedTypes::class)

package io.github.composefluent.winrt.runtime

import kotlin.concurrent.Volatile
import kotlin.reflect.KClass

// ---------------------------------------------------------------------------
// WinRTValueAdapter — per-type ABI read/write/array marshalling adapter.
// ---------------------------------------------------------------------------

/**
 * CsWinRT's nullable value readers use typed ABI parameters. Like [RawAddressPairAction],
 * retain that address carrier here instead of erasing it through Function1.invoke.
 * The caller still owns the ABI storage and its existing value cleanup.
 */
internal fun interface WinRTValueReader<T : Any> {
    fun read(source: RawAddress): T

    fun readArray(length: Int, data: RawAddress, stride: Long): Array<Any?> =
        readValueArray(length, data, stride, ::read)
}

private inline fun readValueArray(
    length: Int, data: RawAddress, stride: Long, read: (RawAddress) -> Any?,
): Array<Any?> = Array(length) { index -> read(PlatformAbi.slice(data, index.toLong() * stride, stride)) }

/** Keep the ABI destination unboxed when a scalar or array element is written back to native code. */
internal fun interface WinRTValueWriter<T : Any> {
    fun write(value: T, destination: RawAddress)
}

/** Encodes an ownership-free input in the register word used by a Win64 ABI call. */
internal fun interface WinRTArgumentWordWriter<T : Any> {
    fun encode(value: T): Long
}

/** A closed, ownership-free scalar can also be projected directly from its ABI bits. */
internal interface WinRTScalarValueReader<T : Any> : WinRTValueReader<T> {
    fun fromBits(bits: Long): T
    fun fromArgument(argument: Any?): T
}

private inline fun <T : Any> scalarReader(
    crossinline readWord: (RawAddress) -> Long,
    crossinline argumentWord: (Any?) -> Long,
    crossinline project: (Long) -> T,
): WinRTScalarValueReader<T> = object : WinRTScalarValueReader<T> {
    override fun read(source: RawAddress): T = project(readWord(source))
    override fun fromBits(bits: Long): T = project(bits)
    override fun fromArgument(argument: Any?): T = project(argumentWord(argument))
    // The complete slab uses the same closed scalar ABI. Dispatch the reader
    // once and keep its concrete load and Kotlin projection in the loop.
    override fun readArray(length: Int, data: RawAddress, stride: Long): Array<Any?> =
        readValueArray(length, data, stride) { source -> project(readWord(source)) }
}

private inline fun <T : Any> int8Reader(crossinline project: (Byte) -> T) =
    scalarReader({ PlatformAbi.readInt8(it).toLong() }, { (it as Byte).toLong() }) { project(it.toByte()) }

// T is erased here so the scalar and array paths both return the same immutable
// boxes. A concrete UByte getter would unbox and then rebox at the generic boundary.
internal class IndexedByteReader<T : Any>(private val table: () -> Array<T>) : WinRTScalarValueReader<T> {
    override fun fromBits(bits: Long): T = table()[bits.toInt() and 0xff]
    override fun fromArgument(argument: Any?): T = fromBits((argument as Byte).toLong())
    override fun read(source: RawAddress): T = fromBits(PlatformAbi.readInt8(source).toLong())

    override fun readArray(length: Int, data: RawAddress, stride: Long): Array<Any?> =
        arrayOfNulls<Any>(length).also { readInto(it, data, stride) }

    fun readInto(destination: Array<in T>, data: RawAddress, stride: Long) {
        if (destination.isEmpty()) return
        val values = table()
        for (index in destination.indices) {
            val element = PlatformAbi.slice(data, index.toLong() * stride, stride)
            destination[index] = values[PlatformAbi.readInt8(element).toInt() and 0xff]
        }
    }
}

private object BoxedUnsignedBytes {
    val values = Array(256) { it.toUByte() }
}

private inline fun <T : Any> int16Reader(crossinline project: (Short) -> T) =
    scalarReader({ PlatformAbi.readInt16(it).toLong() }, { (it as Short).toLong() }) { project(it.toShort()) }

private inline fun <T : Any> int32Reader(
    crossinline argumentBits: (Any?) -> Int = { it as Int },
    crossinline project: (Int) -> T,
) = object : WinRTScalarValueReader<T> {
    override fun read(source: RawAddress): T = project(PlatformAbi.readInt32(source))
    override fun fromBits(bits: Long): T = project(bits.toInt())
    override fun fromArgument(argument: Any?): T = project(argumentBits(argument))

    override fun readArray(length: Int, data: RawAddress, stride: Long): Array<Any?> =
        if (stride == Int.SIZE_BYTES.toLong()) {
            readPackedInt32Array(data, length) { project(it) }
        } else {
            super.readArray(length, data, stride)
        }
}

private inline fun <T : Any> int64Reader(
    crossinline argumentBits: (Any?) -> Long = { it as Long },
    crossinline project: (Long) -> T,
) = scalarReader(PlatformAbi::readInt64, argumentBits, project)

// Each closed primitive uses the same ABI projection for boxed values and delegate results.
internal object WinRTScalarReaders {
    val boolean = int8Reader { it.toInt() != 0 }
    val int8 = int8Reader { it }
    val uint8 = IndexedByteReader { BoxedUnsignedBytes.values }
    val int16 = int16Reader { it }
    val uint16 = int16Reader { it.toUShort() }
    val int32 = int32Reader { it }
    val uint32 = int32Reader { it.toUInt() }
    val int64 = int64Reader { it }
    val uint64 = int64Reader { it.toULong() }
    val float32 = int32Reader({ (it as Float).toRawBits() }, Float::fromBits)
    val float64 = int64Reader({ (it as Double).toRawBits() }, Double::fromBits)
    val char16 = int16Reader { it.toInt().toChar() }
}

internal fun interface WinRTValueDisposer {
    fun dispose(source: RawAddress)
}

private fun allocateTransferredArrayBuffer(sizeBytes: Long): RawAddress {
    // An empty array also transfers a non-null buffer. The ABI caller frees it with CoTaskMemFree.
    val data = WinRTPlatformApi.coTaskMemAllocRaw(maxOf(sizeBytes, 1L))
    if (PlatformAbi.isNull(data)) throw WinRTOutOfMemoryException(
        "Unable to allocate WinRT array ABI buffer.", KnownHResults.E_OUTOFMEMORY,
    )
    return data
}

internal abstract class WinRTPackedArrayWriter {
    abstract fun snapshot(value: Any): Any?
    protected abstract fun sizeIfCompatible(value: Any): Int
    protected abstract fun copyTo(value: Any, data: RawAddress)

    fun write(value: Any, width: Long, countOut: RawAddress, dataOut: RawAddress): Boolean {
        val count = sizeIfCompatible(value)
        if (count < 0) return false
        val data = allocateTransferredArrayBuffer(count.toLong() * width)
        try {
            if (count != 0) copyTo(value, data)
            PlatformAbi.writeInt32(countOut, count)
            PlatformAbi.writePointer(dataOut, data)
        } catch (failure: Throwable) {
            WinRTPlatformApi.coTaskMemFreeRaw(data)
            throw failure
        }
        return true
    }
}

private inline fun <reified A : Any> packedArrayWriter(
    crossinline size: (A) -> Int,
    crossinline copyOf: (A) -> A,
    crossinline copy: (A, RawAddress) -> Unit,
): WinRTPackedArrayWriter = object : WinRTPackedArrayWriter() {
    override fun snapshot(value: Any): Any? = if (value is A) copyOf(value) else null
    override fun sizeIfCompatible(value: Any): Int = if (value is A) size(value) else -1
    override fun copyTo(value: Any, data: RawAddress) = copy(value as A, data)
}

internal class WinRTValueAdapter<T : Any>(
    val projectedClass: KClass<*>,
    val nullableInterfaceId: Guid?,
    val referenceArrayInterfaceId: Guid?,
    val propertyType: PropertyType?,
    val propertyTypeArray: PropertyType?,
    val abiLayout: NativeAbiLayout,
    val abiKind: ComAbiValueKind = ComAbiValueKind.Struct(abiLayout),
    val isNumericScalar: Boolean = false,
    private val writeExact: WinRTValueWriter<Any>,
    private val writeCoerced: WinRTValueWriter<Any>,
    private val readOwnedValue: WinRTValueReader<T>,
    private val disposeTransferredValue: WinRTValueDisposer? = null,
    val packedArrayWriter: WinRTPackedArrayWriter? = null,
    val argumentWordWriter: WinRTArgumentWordWriter<Any>? = null,
) {
    val collectionCalls by lazy { CollectionArgumentCalls(abiKind) }

    fun tryWritePackedArray(value: Any, countOut: RawAddress, dataOut: RawAddress): Boolean =
        packedArrayWriter?.write(value, abiLayout.byteSize, countOut, dataOut) == true

    // The adapter's ABI shape and ownership are fixed at registration.
    val queriedScalarReader: WinRTScalarValueReader<T>? =
        if (disposeTransferredValue == null) readOwnedValue as? WinRTScalarValueReader<T> else null

    fun writeValue(value: Any, destination: RawAddress) {
        writeExact.write(value, PlatformAbi.slice(destination, 0, abiLayout.byteSize))
    }

    fun writeCoercedPropertyValue(value: Any, destination: RawAddress) {
        writeCoerced.write(value, PlatformAbi.slice(destination, 0, abiLayout.byteSize))
    }

    fun readValue(source: RawAddress): T = readOwnedValue.read(source)

    fun disposeValue(source: RawAddress) {
        disposeTransferredValue?.dispose(source)
    }

    fun createTransferredArray(elements: Array<*>): RawAddress = createTransferredArray(elements, writeExact)

    fun createCoercedArray(elements: Array<*>): RawAddress = createTransferredArray(elements, writeCoerced)

    private fun createTransferredArray(elements: Array<*>, writer: WinRTValueWriter<Any>): RawAddress {
        // WinRT array out parameters transfer a COM task-allocator buffer to the caller.
        // A private allocation registry cannot be consulted by a C++/CsWinRT consumer.
        val sizeBytes = abiLayout.byteSize * elements.size.toLong()
        val data = allocateTransferredArrayBuffer(sizeBytes)
        PlatformAbi.zeroBytes(data, sizeBytes)
        return try {
            elements.forEachIndexed { index, element ->
                if (element != null) {
                    val slice = PlatformAbi.slice(data, index.toLong() * abiLayout.byteSize, abiLayout.byteSize)
                    writer.write(element, slice)
                }
            }
            data
        } catch (error: Throwable) {
            try {
                disposeOwnedArray(elements.size, data)
            } catch (cleanupError: Throwable) {
                error.addSuppressed(cleanupError)
            }
            throw error
        }
    }

    fun readOwnedArray(length: Int, data: RawAddress): Array<Any?>? {
        if (PlatformAbi.isNull(data)) return null
        return readOwnedValue.readArray(length, data, abiLayout.byteSize)
    }

    fun consumeOwnedArray(length: Int, data: RawAddress): Array<Any?>? =
        try {
            readOwnedArray(length, data)
        } finally {
            disposeOwnedArray(length, data)
        }

    fun disposeOwnedArray(length: Int, data: RawAddress) {
        if (PlatformAbi.isNull(data)) return
        // Mirrors CsWinRT Marshalers.DisposeAbiArray: release elements, then the buffer,
        // including buffers originating from external WinRT components.
        try {
            // CsWinRT WindowsRuntimeBlittableValueTypeArrayMarshaller.Free releases
            // only the buffer. Absence of element ownership is an adapter fact, not
            // a reason to visit every element and invoke a boxed no-op callback.
            val disposeElement = disposeTransferredValue
            if (disposeElement != null) {
                repeat(length) { index ->
                    val slice = PlatformAbi.slice(data, index.toLong() * abiLayout.byteSize, abiLayout.byteSize)
                    disposeElement.dispose(slice)
                }
            }
        } finally {
            WinRTPlatformApi.coTaskMemFreeRaw(data)
        }
    }
}

internal inline fun <T : Any> directValueAdapter(
    projectedClass: KClass<*>,
    nullableInterfaceId: Guid?,
    referenceArrayInterfaceId: Guid?,
    propertyType: PropertyType?,
    propertyTypeArray: PropertyType?,
    abiLayout: NativeAbiLayout,
    abiKind: ComAbiValueKind = ComAbiValueKind.Struct(abiLayout),
    isNumericScalar: Boolean = false,
    crossinline exactUnbox: (Any) -> T,
    readOwnedValue: WinRTValueReader<T>,
    crossinline writeTransferredValue: (T, RawAddress) -> Unit,
    disposeTransferredValue: WinRTValueDisposer? = null,
    packedArrayWriter: WinRTPackedArrayWriter? = null,
    argumentWordWriter: WinRTArgumentWordWriter<T>? = null,
): WinRTValueAdapter<T> = directValueAdapter(
    projectedClass, nullableInterfaceId, referenceArrayInterfaceId, propertyType, propertyTypeArray,
    abiLayout, abiKind, isNumericScalar, exactUnbox, exactUnbox, readOwnedValue, writeTransferredValue,
    disposeTransferredValue, packedArrayWriter, argumentWordWriter,
)

internal inline fun <T : Any> directValueAdapter(
    projectedClass: KClass<*>,
    nullableInterfaceId: Guid?,
    referenceArrayInterfaceId: Guid?,
    propertyType: PropertyType?,
    propertyTypeArray: PropertyType?,
    abiLayout: NativeAbiLayout,
    abiKind: ComAbiValueKind = ComAbiValueKind.Struct(abiLayout),
    isNumericScalar: Boolean = false,
    crossinline exactUnbox: (Any) -> T,
    crossinline propertyValueCoerce: (Any) -> T,
    readOwnedValue: WinRTValueReader<T>,
    crossinline writeTransferredValue: (T, RawAddress) -> Unit,
    disposeTransferredValue: WinRTValueDisposer? = null,
    packedArrayWriter: WinRTPackedArrayWriter? = null,
    argumentWordWriter: WinRTArgumentWordWriter<T>? = null,
): WinRTValueAdapter<T> =
    WinRTValueAdapter(
        projectedClass = projectedClass,
        nullableInterfaceId = nullableInterfaceId,
        referenceArrayInterfaceId = referenceArrayInterfaceId,
        propertyType = propertyType,
        propertyTypeArray = propertyTypeArray,
        abiLayout = abiLayout,
        abiKind = abiKind,
        isNumericScalar = isNumericScalar,
        // Keep the concrete value between the cast and the ABI store. Returning it
        // through Function1<Any, T> first would rebox an already boxed scalar on Native.
        writeExact = { value, destination -> writeTransferredValue(exactUnbox(value), destination) },
        writeCoerced = { value, destination -> writeTransferredValue(propertyValueCoerce(value), destination) },
        readOwnedValue = readOwnedValue,
        disposeTransferredValue = disposeTransferredValue,
        packedArrayWriter = packedArrayWriter,
        argumentWordWriter = argumentWordWriter?.let { writer ->
            WinRTArgumentWordWriter { value -> writer.encode(exactUnbox(value)) }
        },
    )

internal fun <T : Any> pointerValueAdapter(
    projectedClass: KClass<*>,
    nullableInterfaceId: Guid?,
    referenceArrayInterfaceId: Guid?,
    propertyType: PropertyType?,
    propertyTypeArray: PropertyType?,
    exactUnbox: (Any) -> T,
    propertyValueCoerce: (Any) -> T = exactUnbox,
    createPointer: (T) -> RawAddress,
    readOwnedPointer: (RawAddress) -> T,
    disposeOwnedPointer: (RawAddress) -> Unit,
): WinRTValueAdapter<T> =
    directValueAdapter(
        projectedClass = projectedClass,
        nullableInterfaceId = nullableInterfaceId,
        referenceArrayInterfaceId = referenceArrayInterfaceId,
        propertyType = propertyType,
        propertyTypeArray = propertyTypeArray,
        abiLayout = NativeAbiLayout.ADDRESS,
        abiKind = ComAbiValueKind.Pointer,
        exactUnbox = exactUnbox,
        propertyValueCoerce = propertyValueCoerce,
        readOwnedValue = { source -> readOwnedPointer(PlatformAbi.readPointer(source)) },
        writeTransferredValue = { value, destination ->
            PlatformAbi.writePointer(destination, createPointer(value))
        },
        disposeTransferredValue = { source ->
            val pointer = PlatformAbi.readPointer(source)
            if (!PlatformAbi.isNull(pointer)) disposeOwnedPointer(pointer)
        },
    )

// ---------------------------------------------------------------------------
// ValueBoxingInterop — adapter registry and IReference/IPropertyValue I/O.
// ---------------------------------------------------------------------------

internal object ValueBoxingInterop {
    private val stringAdapter =
        pointerValueAdapter(
            projectedClass = String::class,
            nullableInterfaceId = IID.NullableString,
            referenceArrayInterfaceId = IID.IReferenceArrayOfString,
            propertyType = PropertyType.String,
            propertyTypeArray = PropertyType.StringArray,
            exactUnbox = { it as String },
            propertyValueCoerce = ::coerceString,
            createPointer = ::createOwnedHString,
            readOwnedPointer = { pointer -> NativeStringMarshaller.fromAbi(pointer) },
            disposeOwnedPointer = { pointer -> NativeStringMarshaller.disposeAbi(pointer) },
        )

    private val objectAdapter =
        pointerValueAdapter(
            projectedClass = Any::class,
            nullableInterfaceId = IID.NullableObject,
            referenceArrayInterfaceId = IID.IReferenceArrayOfObject,
            propertyType = null,
            propertyTypeArray = PropertyType.InspectableArray,
            exactUnbox = { it },
            createPointer = { value -> ComWrappersSupport.acquireOwnedCcwForObject(value, IID.IInspectable) },
            readOwnedPointer = ::unboxInspectablePointer,
            disposeOwnedPointer = ::disposeComAbi,
        )

    private val classAdapter =
        directValueAdapter<KClass<*>>(
            projectedClass = KClass::class,
            nullableInterfaceId = IID.NullableType,
            referenceArrayInterfaceId = IID.IReferenceArrayOfType,
            propertyType = null,
            propertyTypeArray = null,
            abiLayout = NativeAbiLayout.TYPE_NAME,
            exactUnbox = { it as KClass<*> },
            readOwnedValue = { source ->
                TypeProjection.fromAbi(source)
                    ?: throw WinRTInvalidCastException("Expected non-null projected KClass value.", HResult(TYPE_E_TYPEMISMATCH))
            },
            writeTransferredValue = TypeProjection::copyTo,
            disposeTransferredValue = TypeProjection::disposeAbi,
        )

    private val exceptionAdapter =
        directValueAdapter(
            projectedClass = Exception::class,
            nullableInterfaceId = IID.NullableException,
            referenceArrayInterfaceId = IID.IReferenceArrayOfException,
            propertyType = null,
            propertyTypeArray = null,
            abiLayout = NativeAbiLayout.INT32,
            abiKind = ComAbiValueKind.Int32,
            exactUnbox = { it as Exception },
            argumentWordWriter = { ExceptionProjection.toAbi(it).toLong() },
            readOwnedValue = int32Reader(project = ExceptionProjection::fromAbi),
            writeTransferredValue = { value, destination -> PlatformAbi.writeInt32(destination, ExceptionProjection.toAbi(value)) },
        )

    // Only registration needs the previous class owner. Access under writerLock.
    private val dynamicAdaptersByClass = mutableMapOf<KClass<*>, WinRTValueAdapter<*>>()
    private val dynamicAdaptersByNullableIid = ConcurrentCacheMap<Guid, WinRTValueAdapter<*>>()

    // Invalidate before changing the registry. A retained callback can finish with
    // a writer it already acquired, then resolve subsequent calls through the registry.
    private class ReferenceWriter(@Volatile var adapter: WinRTValueAdapter<*>?)

    private val writerLock = PlatformLock()
    private val referenceWriters = mutableMapOf<Guid, ReferenceWriter>()

    private fun referenceWriter(interfaceId: Guid): ReferenceWriter? {
        if (builtInAdaptersByNullableIid.containsKey(interfaceId)) return null
        return writerLock.withLock {
            val adapter = dynamicAdaptersByNullableIid[interfaceId] ?: return@withLock null
            referenceWriters.getOrPut(interfaceId) { ReferenceWriter(adapter) }
        }
    }

    private val dynamicAdaptersByReferenceArrayIid = ConcurrentCacheMap<Guid, WinRTValueAdapter<*>>()
    private val dynamicAdaptersByPropertyType = ConcurrentCacheMap<PropertyType, WinRTValueAdapter<*>>()
    private val dynamicAdaptersByPropertyTypeArray = ConcurrentCacheMap<PropertyType, WinRTValueAdapter<*>>()

    private val builtInAdapters: List<WinRTValueAdapter<*>> =
        listOf<WinRTValueAdapter<*>>(
            directValueAdapter(
                projectedClass = Byte::class,
                nullableInterfaceId = IID.NullableSByte,
                referenceArrayInterfaceId = IID.IReferenceArrayOfSByte,
                propertyType = null,
                propertyTypeArray = null,
                abiLayout = NativeAbiLayout.INT8,
                abiKind = ComAbiValueKind.Int8,
                exactUnbox = { it as Byte },
                argumentWordWriter = ComAbiWord::int8,
                readOwnedValue = WinRTScalarReaders.int8,
                packedArrayWriter = packedArrayWriter<ByteArray>({ it.size }, { it.copyOf() }, ::copyPackedArrayToAbi),
                writeTransferredValue = { value, destination -> PlatformAbi.writeInt8(destination, value) },
            ),
            directValueAdapter(
                projectedClass = UByte::class,
                nullableInterfaceId = IID.NullableByte,
                referenceArrayInterfaceId = IID.IReferenceArrayOfByte,
                propertyType = PropertyType.UInt8,
                propertyTypeArray = PropertyType.UInt8Array,
                abiLayout = NativeAbiLayout.INT8,
                abiKind = ComAbiValueKind.Int8,
                isNumericScalar = true,
                exactUnbox = { it as UByte },
                argumentWordWriter = { ComAbiWord.int8(it.toByte()) },
                propertyValueCoerce = ::coerceUByte,
                readOwnedValue = WinRTScalarReaders.uint8,
                packedArrayWriter = packedArrayWriter<UByteArray>({ it.size }, { it.copyOf() },
                    { values, destination -> copyPackedArrayToAbi(values.asByteArray(), destination) }),
                writeTransferredValue = { value, destination -> PlatformAbi.writeInt8(destination, value.toByte()) },
            ),
            directValueAdapter(
                projectedClass = Short::class,
                nullableInterfaceId = IID.NullableShort,
                referenceArrayInterfaceId = IID.IReferenceArrayOfInt16,
                propertyType = PropertyType.Int16,
                propertyTypeArray = PropertyType.Int16Array,
                abiLayout = NativeAbiLayout.INT16,
                abiKind = ComAbiValueKind.Int16,
                isNumericScalar = true,
                exactUnbox = { it as Short },
                argumentWordWriter = ComAbiWord::int16,
                propertyValueCoerce = ::coerceShort,
                readOwnedValue = WinRTScalarReaders.int16,
                packedArrayWriter = packedArrayWriter<ShortArray>({ it.size }, { it.copyOf() }, ::copyPackedArrayToAbi),
                writeTransferredValue = { value, destination -> PlatformAbi.writeInt16(destination, value) },
            ),
            directValueAdapter(
                projectedClass = UShort::class,
                nullableInterfaceId = IID.NullableUShort,
                referenceArrayInterfaceId = IID.IReferenceArrayOfUInt16,
                propertyType = PropertyType.UInt16,
                propertyTypeArray = PropertyType.UInt16Array,
                abiLayout = NativeAbiLayout.INT16,
                abiKind = ComAbiValueKind.Int16,
                isNumericScalar = true,
                exactUnbox = { it as UShort },
                argumentWordWriter = { ComAbiWord.int16(it.toShort()) },
                propertyValueCoerce = ::coerceUShort,
                readOwnedValue = WinRTScalarReaders.uint16,
                packedArrayWriter = packedArrayWriter<UShortArray>({ it.size }, { it.copyOf() },
                    { values, destination -> copyPackedArrayToAbi(values.asShortArray(), destination) }),
                writeTransferredValue = { value, destination -> PlatformAbi.writeInt16(destination, value.toShort()) },
            ),
            directValueAdapter(
                projectedClass = Int::class,
                nullableInterfaceId = IID.NullableInt,
                referenceArrayInterfaceId = IID.IReferenceArrayOfInt32,
                propertyType = PropertyType.Int32,
                propertyTypeArray = PropertyType.Int32Array,
                abiLayout = NativeAbiLayout.INT32,
                abiKind = ComAbiValueKind.Int32,
                isNumericScalar = true,
                exactUnbox = { it as Int },
                argumentWordWriter = ComAbiWord::int32,
                propertyValueCoerce = ::coerceInt,
                readOwnedValue = WinRTScalarReaders.int32,
                packedArrayWriter = packedArrayWriter<IntArray>({ it.size }, { it.copyOf() }, ::copyPackedArrayToAbi),
                writeTransferredValue = { value, destination -> PlatformAbi.writeInt32(destination, value) },
            ),
            directValueAdapter(
                projectedClass = UInt::class,
                nullableInterfaceId = IID.NullableUInt,
                referenceArrayInterfaceId = IID.IReferenceArrayOfUInt32,
                propertyType = PropertyType.UInt32,
                propertyTypeArray = PropertyType.UInt32Array,
                abiLayout = NativeAbiLayout.INT32,
                abiKind = ComAbiValueKind.Int32,
                isNumericScalar = true,
                exactUnbox = { it as UInt },
                argumentWordWriter = ComAbiWord::uint32,
                propertyValueCoerce = ::coerceUInt,
                readOwnedValue = WinRTScalarReaders.uint32,
                packedArrayWriter = packedArrayWriter<UIntArray>({ it.size }, { it.copyOf() },
                    { values, destination -> copyPackedArrayToAbi(values.asIntArray(), destination) }),
                writeTransferredValue = { value, destination -> PlatformAbi.writeInt32(destination, value.toInt()) },
            ),
            directValueAdapter(
                projectedClass = Long::class,
                nullableInterfaceId = IID.NullableLong,
                referenceArrayInterfaceId = IID.IReferenceArrayOfInt64,
                propertyType = PropertyType.Int64,
                propertyTypeArray = PropertyType.Int64Array,
                abiLayout = NativeAbiLayout.INT64,
                abiKind = ComAbiValueKind.Int64,
                isNumericScalar = true,
                exactUnbox = { it as Long },
                argumentWordWriter = ComAbiWord::int64,
                propertyValueCoerce = ::coerceLong,
                readOwnedValue = WinRTScalarReaders.int64,
                packedArrayWriter = packedArrayWriter<LongArray>({ it.size }, { it.copyOf() }, ::copyPackedArrayToAbi),
                writeTransferredValue = { value, destination -> PlatformAbi.writeInt64(destination, value) },
            ),
            directValueAdapter(
                projectedClass = ULong::class,
                nullableInterfaceId = IID.NullableULong,
                referenceArrayInterfaceId = IID.IReferenceArrayOfUInt64,
                propertyType = PropertyType.UInt64,
                propertyTypeArray = PropertyType.UInt64Array,
                abiLayout = NativeAbiLayout.INT64,
                abiKind = ComAbiValueKind.Int64,
                isNumericScalar = true,
                exactUnbox = { it as ULong },
                argumentWordWriter = { it.toLong() },
                propertyValueCoerce = ::coerceULong,
                readOwnedValue = WinRTScalarReaders.uint64,
                packedArrayWriter = packedArrayWriter<ULongArray>({ it.size }, { it.copyOf() },
                    { values, destination -> copyPackedArrayToAbi(values.asLongArray(), destination) }),
                writeTransferredValue = { value, destination -> PlatformAbi.writeInt64(destination, value.toLong()) },
            ),
            directValueAdapter(
                projectedClass = Float::class,
                nullableInterfaceId = IID.NullableFloat,
                referenceArrayInterfaceId = IID.IReferenceArrayOfSingle,
                propertyType = PropertyType.Single,
                propertyTypeArray = PropertyType.SingleArray,
                abiLayout = NativeAbiLayout.FLOAT32,
                abiKind = ComAbiValueKind.Float,
                isNumericScalar = true,
                exactUnbox = { it as Float },
                argumentWordWriter = ComAbiWord::float,
                propertyValueCoerce = ::coerceFloat,
                readOwnedValue = WinRTScalarReaders.float32,
                packedArrayWriter = packedArrayWriter<FloatArray>({ it.size }, { it.copyOf() }, ::copyPackedArrayToAbi),
                writeTransferredValue = { value, destination -> PlatformAbi.writeFloat(destination, value) },
            ),
            directValueAdapter(
                projectedClass = Double::class,
                nullableInterfaceId = IID.NullableDouble,
                referenceArrayInterfaceId = IID.IReferenceArrayOfDouble,
                propertyType = PropertyType.Double,
                propertyTypeArray = PropertyType.DoubleArray,
                abiLayout = NativeAbiLayout.FLOAT64,
                abiKind = ComAbiValueKind.Double,
                isNumericScalar = true,
                exactUnbox = { it as Double },
                argumentWordWriter = ComAbiWord::double,
                propertyValueCoerce = ::coerceDouble,
                readOwnedValue = WinRTScalarReaders.float64,
                packedArrayWriter = packedArrayWriter<DoubleArray>({ it.size }, { it.copyOf() }, ::copyPackedArrayToAbi),
                writeTransferredValue = { value, destination -> PlatformAbi.writeDouble(destination, value) },
            ),
            directValueAdapter(
                projectedClass = Char::class,
                nullableInterfaceId = IID.NullableChar,
                referenceArrayInterfaceId = IID.IReferenceArrayOfChar,
                propertyType = PropertyType.Char16,
                propertyTypeArray = PropertyType.Char16Array,
                abiLayout = NativeAbiLayout.CHAR16,
                abiKind = ComAbiValueKind.Int16,
                exactUnbox = { it as Char },
                argumentWordWriter = { it.code.toLong() },
                propertyValueCoerce = ::coerceChar,
                readOwnedValue = WinRTScalarReaders.char16,
                packedArrayWriter = packedArrayWriter<CharArray>({ it.size }, { it.copyOf() }, ::copyPackedArrayToAbi),
                writeTransferredValue = { value, destination -> PlatformAbi.writeChar16(destination, value) },
            ),
            directValueAdapter(
                projectedClass = Boolean::class,
                nullableInterfaceId = IID.NullableBool,
                referenceArrayInterfaceId = IID.IReferenceArrayOfBoolean,
                propertyType = PropertyType.Boolean,
                propertyTypeArray = PropertyType.BooleanArray,
                abiLayout = NativeAbiLayout.INT8,
                abiKind = ComAbiValueKind.Int8,
                exactUnbox = { it as Boolean },
                argumentWordWriter = { if (it) 1L else 0L },
                propertyValueCoerce = ::coerceBoolean,
                readOwnedValue = WinRTScalarReaders.boolean,
                packedArrayWriter = packedArrayWriter<BooleanArray>({ it.size }, { it.copyOf() }, ::copyPackedArrayToAbi),
                writeTransferredValue = { value, destination -> PlatformAbi.writeInt8(destination, if (value) 1 else 0) },
            ),
            stringAdapter,
            directValueAdapter(
                projectedClass = Guid::class,
                nullableInterfaceId = IID.NullableGuid,
                referenceArrayInterfaceId = IID.IReferenceArrayOfGuid,
                propertyType = PropertyType.Guid,
                propertyTypeArray = PropertyType.GuidArray,
                abiLayout = NativeAbiLayout.GUID,
                exactUnbox = { it as Guid },
                propertyValueCoerce = ::coerceGuid,
                readOwnedValue = GuidMarshaller::readFrom,
                writeTransferredValue = GuidMarshaller::copyTo,
            ),
            directValueAdapter(
                projectedClass = kotlin.time.Instant::class,
                nullableInterfaceId = IID.NullableDateTimeOffset,
                referenceArrayInterfaceId = IID.IReferenceArrayOfDateTimeOffset,
                propertyType = PropertyType.DateTime,
                propertyTypeArray = PropertyType.DateTimeArray,
                abiLayout = NativeAbiLayout.INT64,
                abiKind = ComAbiValueKind.Int64,
                exactUnbox = { it as kotlin.time.Instant },
                argumentWordWriter = DateTimeProjection::toAbi,
                readOwnedValue = int64Reader(project = DateTimeProjection::fromAbi),
                writeTransferredValue = { value, destination -> PlatformAbi.writeInt64(destination, DateTimeProjection.toAbi(value)) },
            ),
            directValueAdapter(
                projectedClass = kotlin.time.Duration::class,
                nullableInterfaceId = IID.NullableTimeSpan,
                referenceArrayInterfaceId = IID.IReferenceArrayOfTimeSpan,
                propertyType = PropertyType.TimeSpan,
                propertyTypeArray = PropertyType.TimeSpanArray,
                abiLayout = NativeAbiLayout.INT64,
                abiKind = ComAbiValueKind.Int64,
                exactUnbox = { it as kotlin.time.Duration },
                argumentWordWriter = TimeSpanProjection::toAbi,
                readOwnedValue = int64Reader(project = TimeSpanProjection::fromAbi),
                writeTransferredValue = { value, destination -> PlatformAbi.writeInt64(destination, TimeSpanProjection.toAbi(value)) },
            ),
            classAdapter,
            exceptionAdapter,
            objectAdapter,
        )

    private val builtInAdaptersByNullableIid =
        builtInAdapters.mapNotNull { adapter -> adapter.nullableInterfaceId?.let { it to adapter } }.toMap()
    private val builtInAdaptersByReferenceArrayIid =
        builtInAdapters.mapNotNull { adapter -> adapter.referenceArrayInterfaceId?.let { it to adapter } }.toMap()
    private fun indexPropertyAdapters(type: (WinRTValueAdapter<*>) -> PropertyType?): Array<WinRTValueAdapter<*>?> =
        arrayOfNulls<WinRTValueAdapter<*>>(PropertyType.entries.size).also { slots ->
            for (adapter in builtInAdapters) type(adapter)?.let { slots[it.ordinal] = adapter }
        }

    private val builtInAdaptersByPropertyType = indexPropertyAdapters { it.propertyType }
    private val builtInAdaptersByPropertyTypeArray = indexPropertyAdapters { it.propertyTypeArray }

    internal fun registerAdapter(adapter: WinRTValueAdapter<*>, metadata: WinRTValueTypeMetadata? = null) {
        writerLock.withLock {
            val previous = dynamicAdaptersByClass.put(adapter.projectedClass, adapter)
            previous?.nullableInterfaceId?.let { id ->
                if (referenceWriters[id]?.adapter === previous) referenceWriters.remove(id)?.adapter = null
            }
            adapter.nullableInterfaceId?.let { referenceWriters.remove(it)?.adapter = null }
            dynamicAdaptersByNullableIid.replaceBoxingIndex(
                previous, previous?.nullableInterfaceId, adapter, adapter.nullableInterfaceId,
            )
            dynamicAdaptersByReferenceArrayIid.replaceBoxingIndex(
                previous, previous?.referenceArrayInterfaceId, adapter, adapter.referenceArrayInterfaceId,
            )
            dynamicAdaptersByPropertyType.replaceBoxingIndex(
                previous, previous?.propertyType, adapter, adapter.propertyType,
            )
            dynamicAdaptersByPropertyTypeArray.replaceBoxingIndex(
                previous, previous?.propertyTypeArray, adapter, adapter.propertyTypeArray,
            )
            // Serialize publication of both sets of indexes. No adapter or COM
            // callback is invoked under this lock.
            if (metadata != null) ValueBoxingMetadata.registerDescriptor(metadata)
        }
    }

    internal fun clearDynamicAdaptersForTests() {
        writerLock.withLock {
            dynamicAdaptersByClass.clear()
            referenceWriters.values.forEach { it.adapter = null }
            referenceWriters.clear()
            dynamicAdaptersByNullableIid.clear()
            dynamicAdaptersByReferenceArrayIid.clear()
            dynamicAdaptersByPropertyType.clear()
            dynamicAdaptersByPropertyTypeArray.clear()
        }
    }

    // Do not pair a shared entry with a superseded writer's width or ownership rules.
    internal fun immutablePayloadAdapter(interfaceId: Guid, metadata: WinRTValueTypeMetadata): WinRTValueAdapter<*>? {
        val adapter = adapterForReferenceInterface(interfaceId) ?: return null
        if (adapter.projectedClass != metadata.projectedClass) return null
        return adapter.takeIf {
            it === metadata.packedStructWriter || (it.isNumericScalar && it.queriedScalarReader != null)
        }
    }

    internal fun adapterForReferenceInterface(interfaceId: Guid): WinRTValueAdapter<*>? =
        builtInAdaptersByNullableIid[interfaceId] ?: dynamicAdaptersByNullableIid[interfaceId]

    /** The same typed ABI descriptor serves nullable values and generic collection elements. */
    internal fun requireValueAdapter(type: KClass<*>): WinRTValueAdapter<*> {
        Projections.isTypeWindowsRuntimeType(type)
        ValueBoxingMetadata.enumMetadataForClass(type)?.let { descriptor ->
            return adapterForReferenceInterface(descriptor.nullableInterfaceId) ?: directValueAdapter(
                projectedClass = type,
                nullableInterfaceId = descriptor.nullableInterfaceId,
                referenceArrayInterfaceId = null,
                propertyType = null,
                propertyTypeArray = null,
                abiLayout = NativeAbiLayout.INT32,
                abiKind = ComAbiValueKind.Int32,
                exactUnbox = { it },
                readOwnedValue = int32Reader(project = descriptor.fromAbiBits),
                argumentWordWriter = { descriptor.toAbiBits(it).toLong() },
                writeTransferredValue = { value, destination ->
                    PlatformAbi.writeInt32(destination, descriptor.toAbiBits(value))
                },
            ).also(::registerAdapter)
        }
        val descriptor = requireNotNull(ValueBoxingMetadata.descriptorForClass(type)) {
            "Unregistered WinRT value type: $type"
        }
        return requireNotNull(descriptor.nullableInterfaceId?.let(::adapterForReferenceInterface)) {
            "WinRT value type has no ABI adapter: $type"
        }
    }

    internal fun adapterForReferenceArrayInterface(interfaceId: Guid): WinRTValueAdapter<*>? =
        builtInAdaptersByReferenceArrayIid[interfaceId] ?: dynamicAdaptersByReferenceArrayIid[interfaceId]

    // A standalone IPropertyValue box can use the same inline ABI word as IReference<T>.
    // Only the immutable built-in scalar with its exact Kotlin carrier uses that storage.
    internal fun exactNumericPropertyWriter(propertyType: PropertyType, value: Any): WinRTValueAdapter<*>? =
        builtInAdaptersByPropertyType[propertyType.ordinal]?.takeIf {
            it.isNumericScalar && it.queriedScalarReader != null && it.projectedClass == value::class
        }

    internal fun fixedPropertyScalarReader(type: PropertyType): WinRTScalarValueReader<*>? =
        builtInAdaptersByPropertyType[type.ordinal]?.queriedScalarReader

    internal fun adapterForPropertyType(propertyType: PropertyType): WinRTValueAdapter<*>? =
        builtInAdaptersByPropertyType[propertyType.ordinal] ?: dynamicAdaptersByPropertyType[propertyType]

    internal fun adapterForPropertyTypeArray(propertyType: PropertyType): WinRTValueAdapter<*>? =
        builtInAdaptersByPropertyTypeArray[propertyType.ordinal] ?: dynamicAdaptersByPropertyTypeArray[propertyType]

    internal fun inspectableArrayAdapter(): WinRTValueAdapter<Any> = objectAdapter

    internal fun writePropertyValue(expectedType: PropertyType, value: Any, destination: RawAddress) {
        val enumDescriptor = ValueBoxingMetadata.enumMetadataForClass(value::class)
        if (enumDescriptor != null && enumDescriptor.propertyType == expectedType) {
            PlatformAbi.writeInt32(destination, enumDescriptor.toAbiBits(value))
            return
        }
        val adapter = adapterForPropertyType(expectedType)
            ?: throw WinRTInvalidCastException("Unsupported property value getter: $expectedType", HResult(TYPE_E_TYPEMISMATCH))
        adapter.writeCoercedPropertyValue(value, destination)
    }

    fun writePropertyValueArray(
        expectedType: PropertyType,
        value: Any,
        countOut: RawAddress,
        dataOut: RawAddress,
    ) {
        val adapter =
            when (expectedType) {
                PropertyType.InspectableArray -> objectAdapter
                else -> adapterForPropertyTypeArray(expectedType)
            }
        if (adapter?.tryWritePackedArray(value, countOut, dataOut) == true) return
        val boxedElements = ValueBoxingMetadata.normalizedManagedArrayElements(value)
            ?: throw WinRTInvalidCastException("Value is not an array for $expectedType", HResult(TYPE_E_TYPEMISMATCH))
        if (adapter == null) throw WinRTInvalidCastException(
            "Unsupported property value array getter: $expectedType",
            HResult(TYPE_E_TYPEMISMATCH),
        )
        val data = adapter.createCoercedArray(boxedElements)
        PlatformAbi.writeInt32(countOut, boxedElements.size)
        PlatformAbi.writePointer(dataOut, data)
    }

    fun readReferenceValue(interfaceId: Guid, pointer: RawAddress): Any? {
        val adapter = adapterForReferenceInterface(interfaceId)
            ?: throw WinRTInvalidCastException("Unsupported IReference interface id: $interfaceId", HResult(TYPE_E_TYPEMISMATCH))
        return WinRTReferenceProjection.readValue(
            pointer = pointer,
            sizeBytes = adapter.abiLayout.byteSize,
            alignmentBytes = adapter.abiLayout.byteAlignment,
            readValue = { adapter.readValue(it) },
            disposeValue = { adapter.disposeValue(it) },
        )
    }

    fun readReferenceArrayValue(interfaceId: Guid, pointer: RawAddress): Array<Any?>? {
        val adapter = adapterForReferenceArrayInterface(interfaceId)
            ?: throw WinRTInvalidCastException("Unsupported IReferenceArray interface id: $interfaceId", HResult(TYPE_E_TYPEMISMATCH))
        return readReferenceArrayValue(adapter, pointer)
    }

    internal fun readReferenceArrayValue(adapter: WinRTValueAdapter<*>, pointer: RawAddress): Array<Any?>? =
        readTransferredArray(pointer, 6, adapter)

    private fun readTransferredArray(pointer: RawAddress, slot: Int, adapter: WinRTValueAdapter<*>): Array<Any?>? =
        readVtableArrayResult(pointer.asRawComPtr(), slot) { length, data ->
            adapter.consumeOwnedArray(length, data)
        }

    internal fun readReferenceValue(interfaceId: Guid, reference: WinRTReferenceReference): Any? {
        val adapter = adapterForReferenceInterface(interfaceId)
            ?: throw WinRTInvalidCastException("Unsupported IReference interface id: $interfaceId", HResult(TYPE_E_TYPEMISMATCH))
        return reference.readValue(
            sizeBytes = adapter.abiLayout.byteSize,
            alignmentBytes = adapter.abiLayout.byteAlignment,
            readValue = adapter::readValue,
            disposeValue = adapter::disposeValue,
        )
    }

    internal fun readReferenceArrayValue(interfaceId: Guid, reference: WinRTReferenceArrayReference): Array<Any?>? {
        val adapter = adapterForReferenceArrayInterface(interfaceId)
            ?: throw WinRTInvalidCastException("Unsupported IReferenceArray interface id: $interfaceId", HResult(TYPE_E_TYPEMISMATCH))
        return reference.readValue(
            readArray = adapter::readOwnedArray,
            disposeArray = adapter::disposeOwnedArray,
        )
    }

    fun createReferenceInterfaceDefinition(interfaceId: Guid, value: Any): WinRTInspectableInterfaceDefinition {
        val adapter = adapterForReferenceInterface(interfaceId)
        val enumDescriptor = ValueBoxingMetadata.enumMetadataForClass(value::class)
        if (adapter == null && (enumDescriptor == null || enumDescriptor.nullableInterfaceId != interfaceId)) {
            throw WinRTInvalidCastException("Unsupported IReference interface id: $interfaceId", HResult(TYPE_E_TYPEMISMATCH))
        }
        return WinRTInspectableInterfaceDefinition(
            interfaceId = interfaceId,
            methods = listOf(
                WinRTInspectableMethodDefinition(
                    signature = ComMethodSignature.of(ComAbiValueKind.Pointer),
                ) { rawArgs ->
                    val destination = rawArgs.singleOrNull() as? RawAddress
                        ?: throw IllegalStateException("IReference host requires one out-argument.")
                    if (adapter != null) {
                        adapter.writeValue(value, destination)
                    } else {
                        PlatformAbi.writeInt32(destination, requireNotNull(enumDescriptor).toAbiBits(value))
                    }
                    KnownHResults.S_OK.value
                },
            ),
        )
    }

    /**
     * Builds the closed IReference<T> vtable shape without capturing one managed value.
     *
     * The shape is reusable for every host of the same WinMD interface.  The current value is
     * supplied by [WinRTInspectableComObject] at dispatch time, which is the same separation as
     * CsWinRT's static ABI vtable plus per-instance CCW state.
     */
    internal fun createHostReferenceInterfaceDefinition(
        interfaceId: Guid,
        numericEntry: RawAddress = RawAddress.Null,
    ): WinRTInspectableInterfaceDefinition {
        val signature = ComMethodSignatures.HResult_Ptr
        val getValue = if (!PlatformAbi.isNull(numericEntry)) {
            WinRTInspectableMethodDefinition(signature, abiEntryPoint = numericEntry)
        } else {
            val writer = referenceWriter(interfaceId)
            WinRTInspectableMethodDefinition(
                signature,
                managedRawWordHandler = ManagedComRawWordCallback { managedValue, destination, _, _, _, _, _ ->
                    if (destination == 0L) {
                        KnownHResults.E_POINTER.value
                    } else {
                        val value = requireNotNull(managedValue)
                        val adapter = writer?.adapter
                        if (adapter == null) {
                            writeReferenceValue(interfaceId, value, RawAddress(destination))
                        } else {
                            adapter.writeValue(value, RawAddress(destination))
                        }
                        KnownHResults.S_OK.value
                    }
                },
            )
        }
        return WinRTInspectableInterfaceDefinition(interfaceId, methods = listOf(getValue))
    }

    internal fun writeReferenceValue(
        interfaceId: Guid,
        value: Any,
        destination: RawAddress,
    ) {
        val adapter = adapterForReferenceInterface(interfaceId)
        if (adapter != null) {
            adapter.writeValue(value, destination)
            return
        }
        val enumDescriptor = ValueBoxingMetadata.enumMetadataForClass(value::class)
        if (enumDescriptor?.nullableInterfaceId == interfaceId) {
            PlatformAbi.writeInt32(destination, enumDescriptor.toAbiBits(value))
            return
        }
        throw WinRTInvalidCastException(
            "Unsupported IReference interface id: $interfaceId",
            HResult(TYPE_E_TYPEMISMATCH),
        )
    }

    fun createReferenceArrayInterfaceDefinition(interfaceId: Guid, value: Any): WinRTInspectableInterfaceDefinition {
        val adapter = adapterForReferenceArrayInterface(interfaceId)
            ?: throw WinRTInvalidCastException("Unsupported IReferenceArray interface id: $interfaceId", HResult(TYPE_E_TYPEMISMATCH))
        val snapshot = adapter.packedArrayWriter?.snapshot(value) ?: ValueBoxingMetadata.normalizedManagedArrayElements(value)
            ?: throw WinRTInvalidCastException("IReferenceArray host requires an array value.", HResult(TYPE_E_TYPEMISMATCH))
        return WinRTInspectableInterfaceDefinition(
            interfaceId = interfaceId,
            methods = listOf(
                WinRTInspectableMethodDefinition(
                    signature = ComMethodSignature.of(ComAbiValueKind.Pointer, ComAbiValueKind.Pointer),
                ) { rawArgs ->
                    if (rawArgs.size != 2) {
                        throw IllegalStateException("IReferenceArray host requires count and data out-arguments.")
                    }
                    writeReferenceArrayValue(adapter, snapshot, rawArgs[0] as RawAddress, rawArgs[1] as RawAddress)
                    KnownHResults.S_OK.value
                },
            ),
        )
    }

    /** Builds the value-independent IReferenceArray<T> vtable shape. */
    internal fun createHostReferenceArrayInterfaceDefinition(interfaceId: Guid): WinRTInspectableInterfaceDefinition =
        WinRTInspectableInterfaceDefinition(
            interfaceId = interfaceId,
            methods = listOf(
                WinRTInspectableMethodDefinition(
                    signature = ComMethodSignature.of(ComAbiValueKind.Pointer, ComAbiValueKind.Pointer),
                    managedRawWordHandler = ManagedComRawWordCallback { managedValue, count, data, _, _, _, _ ->
                        if (count == 0L || data == 0L) {
                            KnownHResults.E_POINTER.value
                        } else {
                            writeReferenceArrayValue(
                                interfaceId = interfaceId,
                                value = requireNotNull(managedValue),
                                countOut = RawAddress(count),
                                dataOut = RawAddress(data),
                            )
                            KnownHResults.S_OK.value
                        }
                    },
                ),
            ),
        )

    internal fun writeReferenceArrayValue(
        interfaceId: Guid,
        value: Any,
        countOut: RawAddress,
        dataOut: RawAddress,
    ) {
        val adapter = adapterForReferenceArrayInterface(interfaceId)
            ?: throw WinRTInvalidCastException("Unsupported IReferenceArray interface id: $interfaceId", HResult(TYPE_E_TYPEMISMATCH))
        writeReferenceArrayValue(adapter, value, countOut, dataOut)
    }

    private fun writeReferenceArrayValue(
        adapter: WinRTValueAdapter<*>, value: Any, countOut: RawAddress, dataOut: RawAddress,
    ) {
        if (adapter.tryWritePackedArray(value, countOut, dataOut)) return
        val boxedElements = ValueBoxingMetadata.normalizedManagedArrayElements(value)
            ?: throw WinRTInvalidCastException("IReferenceArray host requires an array value.", HResult(TYPE_E_TYPEMISMATCH))
        val data = adapter.createTransferredArray(boxedElements)
        PlatformAbi.writeInt32(countOut, boxedElements.size)
        PlatformAbi.writePointer(dataOut, data)
    }
    fun referenceTypeHandle(value: Any, interfaceId: Guid): WinRTTypeHandle =
        WinRTTypeHandle(value::class.typeDisplayName(), interfaceId)

    internal fun readPropertyType(pointer: RawComPtr): PropertyType =
        PropertyType.fromCode(readScalarGetterBits(pointer.asRawAddress(), 6).toInt())

    // The caller owns the queried interface or holds its call lease for both ABI methods.
    internal fun readPropertyValue(pointer: RawAddress): Any? =
        readPlatformPropertyValue(pointer)

    internal fun readPropertyValue(pointer: RawAddress, propertyType: PropertyType): Any? {
        val slot = propertyType.getterSlot
        if (slot < 0) return null
        if (propertyType.code >= PropertyType.UInt8Array.code) {
            val adapter = if (propertyType == PropertyType.InspectableArray) inspectableArrayAdapter()
                else adapterForPropertyTypeArray(propertyType) ?: return null
            return readTransferredArray(pointer, slot, adapter)
        }
        val adapter = adapterForPropertyType(propertyType) ?: return null
        adapter.queriedScalarReader?.let { return it.fromBits(readScalarGetterBits(pointer, slot)) }
        val layout = adapter.abiLayout
        return acquireNativeStructScratchFrame(layout.byteSize, layout.byteAlignment).use { frame ->
            val out = frame.pointer
            WinRTPlatformApi.checkSucceededRaw(ComVtableInvoker.invokeArgs(pointer.asRawComPtr(), slot, out))
            try {
                adapter.readValue(out)
            } finally {
                adapter.disposeValue(out)
            }
        }
    }

    fun readOwnedPropertyValue(pointer: RawAddress): Any? = try {
        // QueryInterface has supplied one reference in the calling apartment; it never escapes this read.
        readPropertyValue(pointer)
    } finally {
        WinRTPlatformApi.releaseRaw(pointer)
    }

    fun tryProjectBorrowedPropertyValue(pointer: RawAddress): Any? =
        withQueryInterfaceResult(pointer, IID.IPropertyValue) { hr, property ->
            if (hr < 0 || PlatformAbi.isNull(property)) null else readOwnedPropertyValue(property)
        }
}

// A null entry keeps the normal managed IReference<T>.get_Value implementation.
internal expect fun platformNumericReferenceEntry(width: Int): RawAddress
