package io.github.composefluent.winrt.runtime

import kotlin.reflect.KClass

enum class WinRTAbiCategory {
    BLITTABLE,
    VALUE,
    STRING,
    INTERFACE,
    INSPECTABLE,
    DELEGATE,
}

class WinRTAbiArray internal constructor(
    val length: Int,
    val data: RawAddress,
    private var cleanup: AutoCloseable? = null,
) : AutoCloseable {
    override fun close() {
        val owner = cleanup ?: return
        cleanup = null
        owner.close()
    }

    /** Copies a WinMD fill-array back into the caller's existing array. */
    fun copyUInt8To(destination: Array<in UByte>) {
        if (PlatformAbi.isNull(data)) return
        require(destination.size <= length)
        WinRTScalarReaders.uint8.readInto(destination, data, 1L)
    }

    companion object {
        /** Pass/fill-array storage for a statically typed UInt8 signature. */
        fun fromUInt8Array(values: Array<out UByte?>?): WinRTAbiArray? {
            if (values == null) return null
            val array = allocateInput(values.size, 1, 1)
            return try {
                values.forEachIndexed { index, value ->
                    PlatformAbi.writeInt8(PlatformAbi.slice(array.data, index.toLong(), 1L), value?.toByte() ?: 0)
                }
                array
            } catch (failure: Throwable) {
                array.close()
                throw failure
            }
        }

        /** Copies borrowed UInt8 elements into an independently mutable projected array. */
        fun readUInt8Array(length: Int, data: RawAddress): Array<UByte> {
            val values = arrayOfNulls<UByte>(length)
            WinRTScalarReaders.uint8.readInto(values, data, 1L)
            @Suppress("UNCHECKED_CAST")
            return values as Array<UByte>
        }

        /** Allocates the contiguous caller-owned storage used by pass/fill-array ABI calls. */
        fun allocateInput(
            length: Int,
            elementSizeBytes: Int,
            elementAlignmentBytes: Int,
        ): WinRTAbiArray {
            require(length >= 0) { "WinRT ABI array length cannot be negative." }
            require(elementSizeBytes > 0) { "WinRT ABI array elements require a positive size." }
            require(elementAlignmentBytes > 0) { "WinRT ABI array elements require a positive alignment." }
            if (length == 0) return WinRTAbiArray(0, PlatformAbi.nullPointer)

            val scope = PlatformAbi.confinedScope()
            return try {
                val data = PlatformAbi.allocateBytes(
                    scope = scope,
                    sizeBytes = elementSizeBytes.toLong() * length.toLong(),
                    alignmentBytes = elementAlignmentBytes.toLong(),
                )
                WinRTAbiArray(length, data, scope)
            } catch (error: Throwable) {
                scope.close()
                throw error
            }
        }
    }
}

class Marshaler<T> internal constructor(
    val abiCategory: WinRTAbiCategory,
    private val createMarshalerImpl: (T?) -> Any?,
    private val getAbiImpl: (Any?) -> Any?,
    private val fromAbiImpl: (Any?) -> T?,
    private val fromManagedImpl: (T?) -> Any?,
    private val copyAbiImpl: (Any?, RawAddress) -> Unit,
    private val copyManagedImpl: (T?, RawAddress) -> Unit,
    private val disposeMarshalerImpl: (Any?) -> Unit,
    private val disposeAbiImpl: (Any?) -> Unit,
    private val createMarshalerArrayImpl: (Array<out T?>?) -> WinRTAbiArray?,
    private val fromAbiArrayImpl: (Int, RawAddress) -> List<T?>?,
    private val fromManagedArrayImpl: (Array<out T?>?) -> WinRTAbiArray?,
    private val copyManagedArrayImpl: (Array<out T?>?, RawAddress) -> Unit,
    private val disposeMarshalerArrayImpl: (WinRTAbiArray?) -> Unit,
    private val disposeAbiArrayImpl: (Int, RawAddress) -> Unit,
) {
    fun createMarshaler(value: T?): Any? = createMarshalerImpl(value)

    fun getAbi(value: Any?): Any? = getAbiImpl(value)

    fun fromAbi(value: Any?): T? = fromAbiImpl(value)

    fun fromManaged(value: T?): Any? = fromManagedImpl(value)

    fun copyAbi(value: Any?, destination: RawAddress) {
        copyAbiImpl(value, destination)
    }

    fun copyManaged(value: T?, destination: RawAddress) {
        copyManagedImpl(value, destination)
    }

    fun disposeMarshaler(value: Any?) {
        disposeMarshalerImpl(value)
    }

    fun disposeAbi(value: Any?) {
        disposeAbiImpl(value)
    }

    fun createMarshalerArray(values: Array<out T?>?): WinRTAbiArray? = createMarshalerArrayImpl(values)

    fun fromAbiArray(length: Int, data: RawAddress): List<T?>? = fromAbiArrayImpl(length, data)

    fun fromManagedArray(values: Array<out T?>?): WinRTAbiArray? = fromManagedArrayImpl(values)

    fun copyManagedArray(values: Array<out T?>?, destination: RawAddress) {
        copyManagedArrayImpl(values, destination)
    }

    fun disposeMarshalerArray(array: WinRTAbiArray?) {
        disposeMarshalerArrayImpl(array)
    }

    fun disposeAbiArray(length: Int, data: RawAddress) {
        disposeAbiArrayImpl(length, data)
    }

    companion object {
        fun int8(): Marshaler<Byte> = MarshalBlittable.int8()

        fun uint8(): Marshaler<UByte> = MarshalBlittable.uint8()

        fun int16(): Marshaler<Short> = MarshalBlittable.int16()

        fun uint16(): Marshaler<UShort> = MarshalBlittable.uint16()

        fun boolean(): Marshaler<Boolean> = MarshalBlittable.boolean()

        fun char16(): Marshaler<Char> = MarshalBlittable.char16()

        fun int32(): Marshaler<Int> = MarshalBlittable.int32()

        fun uint32(): Marshaler<UInt> = MarshalBlittable.uint32()

        fun int64(): Marshaler<Long> = MarshalBlittable.int64()

        fun uint64(): Marshaler<ULong> = MarshalBlittable.uint64()

        fun float32(): Marshaler<Float> = MarshalBlittable.float32()

        fun float64(): Marshaler<Double> = MarshalBlittable.float64()

        fun guid(): Marshaler<Guid> = MarshalBlittable.guid()

        fun string(): Marshaler<String> = MarshalString.marshaler()

        fun <T : Any> interfaceType(
            typeHandle: WinRTTypeHandle,
            expectedType: KClass<T>,
            projector: (Any?) -> T = { expectedType.castProjected(it) },
        ): Marshaler<T> = MarshalInterface.of(typeHandle, expectedType, projector)

        fun <T : Any> inspectable(
            expectedType: KClass<T>,
            projector: (Any?) -> T = { expectedType.castProjected(it) },
        ): Marshaler<T> = MarshalInspectable.of(expectedType, projector)

        fun inspectableAny(): Marshaler<Any?> = MarshalInspectable.any()

        fun inspectableArray(elementType: KClass<*>): Marshaler<Any?> =
            MarshalInspectable.array(elementType)

        inline fun <reified T> inspectableArray(): Marshaler<Any?> =
            inspectableArray(T::class)

        fun <T> genericParameter(): Marshaler<T> = MarshalGenericParameter.of()

        fun <T> referenceValueAdapter(adapter: WinRTReferenceValueAdapter<T>): Marshaler<T> =
            MarshalReferenceValueAdapter.of(adapter)
    }
}

object MarshalBlittable {
    fun int8(): Marshaler<Byte> = Int8Descriptor.value

    private object Int8Descriptor {
        val value: Marshaler<Byte> = scalar(
            category = WinRTAbiCategory.BLITTABLE,
            abiKind = NativeStructScalarKind.INT8,
            toAbi = { it },
            fromAbi = { abi ->
                when (abi) {
                    is Byte -> abi
                    is UByte -> abi.toByte()
                    is RawAddress -> PlatformAbi.readInt8(abi)
                    else -> error("Expected ABI Int8, got '${abiTypeName(abi)}'.")
                }
            },
            copyManaged = { value, destination -> PlatformAbi.writeInt8(destination, value ?: 0) },
        )
    }

    fun uint8(): Marshaler<UByte> = Uint8Descriptor.value

    private object Uint8Descriptor {
        val value: Marshaler<UByte> = scalar(
            category = WinRTAbiCategory.BLITTABLE,
            abiKind = NativeStructScalarKind.INT8,
            toAbi = { it.toByte() },
            fromAbi = { abi ->
                when (abi) {
                    is Byte -> abi.toUByte()
                    is UByte -> abi
                    is RawAddress -> PlatformAbi.readInt8(abi).toUByte()
                    else -> error("Expected ABI UInt8, got '${abiTypeName(abi)}'.")
                }
            },
            copyManaged = { value, destination -> PlatformAbi.writeInt8(destination, value?.toByte() ?: 0) },
        )
    }

    fun int16(): Marshaler<Short> = Int16Descriptor.value

    private object Int16Descriptor {
        val value: Marshaler<Short> = scalar(
            category = WinRTAbiCategory.BLITTABLE,
            abiKind = NativeStructScalarKind.INT16,
            toAbi = { it },
            fromAbi = { abi ->
                when (abi) {
                    is Short -> abi
                    is UShort -> abi.toShort()
                    is RawAddress -> PlatformAbi.readInt16(abi)
                    else -> error("Expected ABI Int16, got '${abiTypeName(abi)}'.")
                }
            },
            copyManaged = { value, destination -> PlatformAbi.writeInt16(destination, value ?: 0) },
        )
    }

    fun uint16(): Marshaler<UShort> = Uint16Descriptor.value

    private object Uint16Descriptor {
        val value: Marshaler<UShort> = scalar(
            category = WinRTAbiCategory.BLITTABLE,
            abiKind = NativeStructScalarKind.INT16,
            toAbi = { it.toShort() },
            fromAbi = { abi ->
                when (abi) {
                    is Short -> abi.toUShort()
                    is UShort -> abi
                    is RawAddress -> PlatformAbi.readInt16(abi).toUShort()
                    else -> error("Expected ABI UInt16, got '${abiTypeName(abi)}'.")
                }
            },
            copyManaged = { value, destination -> PlatformAbi.writeInt16(destination, value?.toShort() ?: 0) },
        )
    }

    fun boolean(): Marshaler<Boolean> = BooleanDescriptor.value

    private object BooleanDescriptor {
        val value: Marshaler<Boolean> = scalar(
            category = WinRTAbiCategory.BLITTABLE,
            abiKind = NativeStructScalarKind.INT8,
            toAbi = BooleanMarshaller::toAbi,
            fromAbi = { abi ->
                when (abi) {
                    is Byte -> BooleanMarshaller.fromAbi(abi)
                    is RawAddress -> BooleanMarshaller.readFrom(abi)
                    else -> error("Expected ABI Boolean byte, got '${abiTypeName(abi)}'.")
                }
            },
            copyManaged = { value, destination -> BooleanMarshaller.copyTo(value ?: false, destination) },
        )
    }

    fun char16(): Marshaler<Char> = Char16Descriptor.value

    private object Char16Descriptor {
        val value: Marshaler<Char> = scalar(
            category = WinRTAbiCategory.BLITTABLE,
            abiKind = NativeStructScalarKind.CHAR16,
            toAbi = CharMarshaller::toAbi,
            fromAbi = { abi ->
                when (abi) {
                    is Short -> CharMarshaller.fromAbi(abi)
                    is Char -> abi
                    is RawAddress -> CharMarshaller.readFrom(abi)
                    else -> error("Expected ABI char16, got '${abiTypeName(abi)}'.")
                }
            },
            copyManaged = { value, destination -> CharMarshaller.copyTo(value ?: '\u0000', destination) },
        )
    }

    fun int32(): Marshaler<Int> = Int32Descriptor.value

    private object Int32Descriptor {
        val value: Marshaler<Int> = scalar(
            category = WinRTAbiCategory.BLITTABLE,
            abiKind = NativeStructScalarKind.INT32,
            toAbi = { it },
            fromAbi = { abi ->
                when (abi) {
                    is Int -> abi
                    is UInt -> abi.toInt()
                    is RawAddress -> PlatformAbi.readInt32(abi)
                    else -> error("Expected ABI Int32, got '${abiTypeName(abi)}'.")
                }
            },
            copyManaged = { value, destination -> PlatformAbi.writeInt32(destination, value ?: 0) },
        )
    }

    fun uint32(): Marshaler<UInt> = Uint32Descriptor.value

    private object Uint32Descriptor {
        val value: Marshaler<UInt> = scalar(
            category = WinRTAbiCategory.BLITTABLE,
            abiKind = NativeStructScalarKind.INT32,
            toAbi = { it.toInt() },
            fromAbi = { abi ->
                when (abi) {
                    is Int -> abi.toUInt()
                    is UInt -> abi
                    is RawAddress -> PlatformAbi.readInt32(abi).toUInt()
                    else -> error("Expected ABI UInt32, got '${abiTypeName(abi)}'.")
                }
            },
            copyManaged = { value, destination -> PlatformAbi.writeInt32(destination, value?.toInt() ?: 0) },
        )
    }

    fun int64(): Marshaler<Long> = Int64Descriptor.value

    private object Int64Descriptor {
        val value: Marshaler<Long> = scalar(
            category = WinRTAbiCategory.BLITTABLE,
            abiKind = NativeStructScalarKind.INT64,
            toAbi = { it },
            fromAbi = { abi ->
                when (abi) {
                    is Long -> abi
                    is ULong -> abi.toLong()
                    is RawAddress -> PlatformAbi.readInt64(abi)
                    else -> error("Expected ABI Int64, got '${abiTypeName(abi)}'.")
                }
            },
            copyManaged = { value, destination -> PlatformAbi.writeInt64(destination, value ?: 0L) },
        )
    }

    fun uint64(): Marshaler<ULong> = Uint64Descriptor.value

    private object Uint64Descriptor {
        val value: Marshaler<ULong> = scalar(
            category = WinRTAbiCategory.BLITTABLE,
            abiKind = NativeStructScalarKind.INT64,
            toAbi = { it.toLong() },
            fromAbi = { abi ->
                when (abi) {
                    is Long -> abi.toULong()
                    is ULong -> abi
                    is RawAddress -> PlatformAbi.readInt64(abi).toULong()
                    else -> error("Expected ABI UInt64, got '${abiTypeName(abi)}'.")
                }
            },
            copyManaged = { value, destination -> PlatformAbi.writeInt64(destination, value?.toLong() ?: 0L) },
        )
    }

    fun float32(): Marshaler<Float> = Float32Descriptor.value

    private object Float32Descriptor {
        val value: Marshaler<Float> = scalar(
            category = WinRTAbiCategory.BLITTABLE,
            abiKind = NativeStructScalarKind.FLOAT32,
            toAbi = { it },
            fromAbi = { abi ->
                when (abi) {
                    is Float -> abi
                    is RawAddress -> PlatformAbi.readFloat(abi)
                    else -> error("Expected ABI Float32, got '${abiTypeName(abi)}'.")
                }
            },
            copyManaged = { value, destination -> PlatformAbi.writeFloat(destination, value ?: 0f) },
        )
    }

    fun float64(): Marshaler<Double> = Float64Descriptor.value

    private object Float64Descriptor {
        val value: Marshaler<Double> = scalar(
            category = WinRTAbiCategory.BLITTABLE,
            abiKind = NativeStructScalarKind.DOUBLE,
            toAbi = { it },
            fromAbi = { abi ->
                when (abi) {
                    is Double -> abi
                    is RawAddress -> PlatformAbi.readDouble(abi)
                    else -> error("Expected ABI Float64, got '${abiTypeName(abi)}'.")
                }
            },
            copyManaged = { value, destination -> PlatformAbi.writeDouble(destination, value ?: 0.0) },
        )
    }

    fun guid(): Marshaler<Guid> = GuidDescriptor.value

    private object GuidDescriptor {
        private val zero = Guid.fromLittleEndianBytes(ByteArray(Guid.BYTE_SIZE))
        val value: Marshaler<Guid> = scalar(
            category = WinRTAbiCategory.BLITTABLE,
            abiKind = NativeStructScalarKind.GUID,
            toAbi = { it },
            fromAbi = { abi ->
                when (abi) {
                    is Guid -> abi
                    is RawAddress -> GuidMarshaller.readFrom(abi)
                    else -> error("Expected ABI GUID, got '${abiTypeName(abi)}'.")
                }
            },
            copyManaged = { value, destination -> GuidMarshaller.copyTo(value ?: zero, destination) },
        )
    }

    // Both array constructors own only one buffer. Keep the destination unboxed when
    // entering the typed loop from the shared allocator, including on Kotlin/Native.
    private fun interface ArrayCopy<T> : (Array<out T?>?, RawAddress) -> Unit {
        override fun invoke(values: Array<out T?>?, destination: RawAddress)
    }

    private fun <T> arrayCreator(
        kind: NativeStructScalarKind,
        copy: ArrayCopy<T>,
    ): (Array<out T?>?) -> WinRTAbiArray? = { values ->
        if (values == null) null else {
            val array = WinRTAbiArray.allocateInput(values.size, kind.sizeBytes.toInt(), kind.alignmentBytes.toInt())
            try {
                copy(values, array.data)
                array
            } catch (failure: Throwable) {
                failure.attemptRelease { array.close() }
                throw failure
            }
        }
    }

    @Suppress("UNCHECKED_CAST")
    private inline fun <T, ABI : Any> scalar(
        category: WinRTAbiCategory,
        abiKind: NativeStructScalarKind,
        crossinline toAbi: (T) -> ABI,
        crossinline fromAbi: (Any?) -> T,
        crossinline copyManaged: (T?, RawAddress) -> Unit,
    ): Marshaler<T> {
        // Specialize the element store once per type. No callbacks or type dispatch
        // inside the loop, whether filling an existing destination or creating a copy.
        val copyArray = ArrayCopy<T> { values, destination ->
            if (values != null) {
                val stride = abiKind.sizeBytes
                var offset = 0L
                for (value in values) {
                    copyManaged(value, PlatformAbi.slice(destination, offset, stride))
                    offset += stride
                }
            }
        }
        val createArray = arrayCreator(abiKind, copyArray)
        return Marshaler(
            abiCategory = category,
            createMarshalerImpl = { it },
            getAbiImpl = { value ->
                when (value) {
                    null -> null
                    is RawAddress -> fromAbi(value).let(toAbi)
                    else -> toAbi(value as T)
                }
            },
            fromAbiImpl = { abi -> abi?.let(fromAbi) },
            fromManagedImpl = { value -> value?.let(toAbi) },
            copyAbiImpl = { abi, destination -> copyManaged(abi?.let(fromAbi), destination) },
            copyManagedImpl = { value, destination -> copyManaged(value, destination) },
            disposeMarshalerImpl = {},
            disposeAbiImpl = {},
            createMarshalerArrayImpl = createArray,
            fromAbiArrayImpl = { length, data ->
                decodeBlittableArray(length, data, abiKind, fromAbi)
            },
            fromManagedArrayImpl = createArray,
            copyManagedArrayImpl = copyArray,
            disposeMarshalerArrayImpl = { array -> array?.close() },
            disposeAbiArrayImpl = { _, _ -> },
        )
    }
}

object MarshalString {
    fun marshaler(): Marshaler<String> = descriptor

    private val descriptor: Marshaler<String> =
        pointerMarshaler(
            category = WinRTAbiCategory.STRING,
            nullFromAbi = { NativeStringMarshaller.fromAbi(PlatformAbi.nullPointer) },
            createMarshaler = NativeStringMarshaller::createMarshaler,
            getAbiPointer = { value ->
                when (value) {
                    null -> PlatformAbi.nullPointer
                    is ReferencedHString -> NativeStringMarshaller.getAbi(value)
                    is HString -> NativeStringMarshaller.getAbi(value)
                    is RawAddress -> value
                    else -> error("Expected HSTRING marshaler, got '${abiTypeName(value)}'.")
                }
            },
            fromAbiPointer = NativeStringMarshaller::fromAbi,
            fromManagedPointer = { value -> value?.let(::createOwnedHString) ?: PlatformAbi.nullPointer },
            disposeMarshaler = { value ->
                when (value) {
                    null -> Unit
                    is ReferencedHString -> NativeStringMarshaller.disposeMarshaler(value)
                    is HString -> value.close()
                    else -> error("Expected HSTRING marshaler, got '${abiTypeName(value)}'.")
                }
            },
            disposeAbiPointer = NativeStringMarshaller::disposeAbi,
        )
}

object MarshalInterface {
    fun <T : Any> of(
        typeHandle: WinRTTypeHandle,
        expectedType: KClass<T>,
        projector: (Any?) -> T = { expectedType.castProjected(it) },
    ): Marshaler<T> =
        pointerMarshaler(
            category = WinRTAbiCategory.INTERFACE,
            createMarshaler = { value ->
                when (value) {
                    null -> null
                    else ->
                        ComWrappersSupport.tryUnwrapObject(value, typeHandle)
                            ?: ComWrappersSupport.createCCWForObject(value, typeHandle.interfaceId)
                }
            },
            getAbiPointer = { value ->
                when (value) {
                    null -> PlatformAbi.nullPointer
                    is ComObjectReference -> value.pointer.asRawAddress()
                    is RawAddress -> value
                    else -> error("Expected COM object reference marshaler, got '${abiTypeName(value)}'.")
                }
            },
            fromAbiPointer = { pointer ->
                ComWrappersSupport.findObject(pointer, expectedType)
                    ?: projector(ComWrappersSupport.createRcwForComObject(pointer, typeHandle))
            },
            fromManagedPointer = { value ->
                when (value) {
                    null -> PlatformAbi.nullPointer
                    else -> ComWrappersSupport.acquireOwnedCcwForObject(value, typeHandle.interfaceId)
                }
            },
            disposeMarshaler = { value -> (value as? ComObjectReference)?.close() },
            disposeAbiPointer = ::disposeComAbi,
        )
}

object MarshalInspectable {
    fun <T : Any> of(
        expectedType: KClass<T>,
        projector: (Any?) -> T = { expectedType.castProjected(it) },
    ): Marshaler<T> =
        pointerMarshaler(
            category = WinRTAbiCategory.INSPECTABLE,
            createMarshaler = { value ->
                when (value) {
                    null -> null
                    else ->
                        ComWrappersSupport.tryUnwrapObject(value)
                            ?: ComWrappersSupport.createCCWForObject(value, IID.IInspectable)
                }
            },
            getAbiPointer = { value ->
                when (value) {
                    null -> PlatformAbi.nullPointer
                    is ComObjectReference -> value.pointer.asRawAddress()
                    is RawAddress -> value
                    else -> error("Expected inspectable marshaler, got '${abiTypeName(value)}'.")
                }
            },
            fromAbiPointer = { pointer ->
                ComWrappersSupport.findObject(pointer, expectedType)
                    ?: projector(ComWrappersSupport.createRcwForComObject(pointer))
            },
            fromManagedPointer = { value ->
                when (value) {
                    null -> PlatformAbi.nullPointer
                    else -> ComWrappersSupport.acquireOwnedCcwForObject(value, IID.IInspectable)
                }
            },
            disposeMarshaler = { value -> (value as? ComObjectReference)?.close() },
            disposeAbiPointer = ::disposeComAbi,
        )

    fun any(): Marshaler<Any?> = AnyDescriptor.value

    private object AnyDescriptor {
        val value: Marshaler<Any?> =
            pointerMarshaler(
                category = WinRTAbiCategory.INSPECTABLE,
                createMarshaler = WinRTObjectMarshaller::createMarshaler,
                getAbiPointer = { value ->
                    when (value) {
                        null -> PlatformAbi.nullPointer
                        is WinRTObjectMarshaler -> value.abi
                        is ComObjectReference -> value.pointer.asRawAddress()
                        is RawAddress -> value
                        else -> error("Expected inspectable marshaler, got '${abiTypeName(value)}'.")
                    }
                },
                fromAbiPointer = WinRTObjectMarshaller::fromAbi,
                fromManagedPointer = WinRTObjectMarshaller::fromManaged,
                disposeMarshaler = { value -> (value as? AutoCloseable)?.close() },
                disposeAbiPointer = ::disposeComAbi,
            )
    }

    fun array(elementType: KClass<*>): Marshaler<Any?> =
        pointerMarshaler(
            category = WinRTAbiCategory.INSPECTABLE,
            createMarshaler = { value -> WinRTObjectMarshaller.createMarshaler(value, elementType) },
            getAbiPointer = { value ->
                when (value) {
                    null -> PlatformAbi.nullPointer
                    is WinRTObjectMarshaler -> value.abi
                    is ComObjectReference -> value.pointer.asRawAddress()
                    is RawAddress -> value
                    else -> error("Expected inspectable marshaler, got '${abiTypeName(value)}'.")
                }
            },
            fromAbiPointer = WinRTObjectMarshaller::fromAbi,
            fromManagedPointer = { value -> WinRTObjectMarshaller.fromManaged(value, elementType) },
            disposeMarshaler = { value -> (value as? AutoCloseable)?.close() },
            disposeAbiPointer = ::disposeComAbi,
        )
}

object MarshalGenericParameter {
    // The ABI operations project the runtime value. The descriptor itself stores no T.
    @Suppress("UNCHECKED_CAST")
    fun <T> of(): Marshaler<T> = descriptor as Marshaler<T>

    private val descriptor: Marshaler<Any?> =
        pointerMarshaler(
            category = WinRTAbiCategory.INSPECTABLE,
            createMarshaler = WinRTObjectMarshaller::createMarshaler,
            getAbiPointer = { value ->
                when (value) {
                    null -> PlatformAbi.nullPointer
                    is WinRTObjectMarshaler -> value.abi
                    is ComObjectReference -> value.pointer.asRawAddress()
                    is RawAddress -> value
                    else -> error("Expected generic parameter marshaler, got '${abiTypeName(value)}'.")
                }
            },
            fromAbiPointer = { pointer -> WinRTGenericParameterProjection.fromAbi(pointer) },
            fromManagedPointer = { value -> WinRTGenericParameterProjection.fromManaged(value) },
            disposeMarshaler = { value -> (value as? AutoCloseable)?.close() },
            disposeAbiPointer = ::disposeComAbi,
        )
}

object MarshalReferenceValueAdapter {
    fun <T> of(adapter: WinRTReferenceValueAdapter<T>): Marshaler<T> =
        if (adapter.valueAbi != null) valueElementMarshaler(adapter) else pointerMarshaler(
            category = WinRTAbiCategory.INTERFACE,
            nullFromAbi = { adapter.projector(null) },
            // CsWinRT Marshaler<T>.CreateMarshaler2 owns only a scoped input; FromManaged
            // below independently detaches the reference transferred to an ABI caller.
            createMarshaler = { value -> value?.let(adapter::createInputMarshaler) },
            getAbiPointer = { value ->
                when (value) {
                    null -> PlatformAbi.nullPointer
                    is WinRTObjectMarshaler -> value.abi
                    is ComObjectReference -> value.pointer.asRawAddress()
                    is RawAddress -> value
                    else -> error("Expected reference-value adapter marshaler, got '${abiTypeName(value)}'.")
                }
            },
            fromAbiPointer = { pointer ->
                adapter.projector(IUnknownReference(pointer.asRawComPtr(), preventReleaseOnDispose = true))
            },
            fromManagedPointer = { value ->
                value?.let { adapter.createOutputMarshaler(it).use { marshaler -> marshaler.abi } }
                    ?: PlatformAbi.nullPointer
            },
            disposeMarshaler = { value -> (value as? AutoCloseable)?.close() },
            disposeAbiPointer = ::disposeComAbi,
        )
}

object MarshalDelegate {
    fun createMarshaler(value: WinRTDelegateReference?): WinRTDelegateReference? =
        value?.let { WinRTDelegateReference.fromAbi(it.acquireOwnedPointer().asRawAddress(), it.descriptor) }

    fun getAbi(value: WinRTDelegateReference?): RawAddress = value?.pointer?.asRawAddress() ?: PlatformAbi.nullPointer

    fun fromAbi(pointer: RawAddress, descriptor: WinRTDelegateDescriptor): WinRTDelegateReference? =
        fromBorrowedAbi(pointer, descriptor)

    fun fromBorrowedAbi(pointer: RawAddress, descriptor: WinRTDelegateDescriptor): WinRTDelegateReference? {
        if (PlatformAbi.isNull(pointer)) return null
        return WinRTDelegateReference.fromAbi(
            retainBorrowedComPointer(pointer.asRawComPtr()).asRawAddress(),
            descriptor,
        )
    }

    fun fromManaged(value: WinRTDelegateHandle?): RawAddress {
        if (value == null) return PlatformAbi.nullPointer
        // CsWinRT 3 WindowsRuntimeDelegateMarshaller + ObjectReferenceValue.DetachThisPtrUnsafe:
        // transfer the owned CCW reference without registering a temporary object wrapper.
        val pointer = value.tryAcquireMarshalingReference()
        if (PlatformAbi.isNull(pointer)) throw WinRTObjectDisposedException("Delegate handle is already closed.")
        return pointer
    }

    fun fromProjected(value: WinRTProjectedDelegate?): RawAddress {
        if (value == null) return PlatformAbi.nullPointer
        // CsWinRT WindowsRuntimeDelegateMarshaller accesses the existing reference
        // directly. Retain exactly one ABI owner without a temporary RCW clone.
        nativeCallReference(value)?.let { reference ->
            return reference.acquireOwnedPointer().asRawAddress()
        }
        return ProjectedDelegateCcwCache.acquireMarshalingReference(value)
    }

    // CsWinRT WindowsRuntimeDelegateMarshaller.ConvertToUnmanaged keeps an AsValue
    // lease on a native RCW's exact interface. Non-owning Kotlin references need
    // a separate COM reference: their external owner can disappear during the call.
    @PublishedApi
    internal fun nativeCallReference(value: WinRTProjectedDelegate?): ComObjectReference? =
        WinRTBorrowedReferenceSupport.tryGetReference(value, interfaceType = null)

    @PublishedApi
    internal fun acquireFallbackCallAbi(value: WinRTProjectedDelegate?, native: ComObjectReference?): RawAddress {
        if (native == null) return if (value == null) RawAddress.Null else ProjectedDelegateCcwCache.acquireMarshalingReference(value)
        if (native.borrowsNativePointer) return native.acquireOwnedPointer().asRawAddress()
        val state = native.beginCallWithState()
        // Compact owners have a fixed agile address for the whole call lease.
        if (state == null) return native.pointerForCallState(null).asRawAddress()
        try {
            return state.pointerForCurrentContext().asRawAddress()
        } catch (failure: Throwable) {
            native.endCallWithState(state)
            throw failure
        }
    }

    @PublishedApi
    @Suppress("NOTHING_TO_INLINE")
    internal inline fun releaseFallbackCallAbi(native: ComObjectReference?, abi: RawAddress) {
        if (native != null && !native.borrowsNativePointer) native.endCall()
        else disposeComAbi(abi)
    }

    // A Kotlin local carries CsWinRT ObjectReferenceValue ownership without a heap wrapper.
    // A non-null token owns one reference to the host's immutable primary interface.
    @PublishedApi
    internal fun tryAcquireLocalCallReference(value: WinRTProjectedDelegate?): WinRTInspectableComObject? {
        if (value !is WinRTManagedDelegateStorage) return null
        if (nativeCallReference(value) != null) return null
        return ProjectedDelegateCcwCache.acquireCallReference(value)
    }

    /** Only emitted for a fresh generated adapter with no alias before this ABI call. */
    @PublishedApi
    internal fun acquireFreshCallReference(value: WinRTProjectedDelegate): WinRTInspectableComObject =
        ProjectedDelegateCcwCache.acquireFreshCallReference(value)

    @PublishedApi
    internal fun acquireNativeCaptureCallReference(
        factory: WinRTNativeCaptureFactory,
        bits: Long,
    ): WinRTInspectableComObject = ProjectedDelegateCcwCache.acquireNativeCaptureCallReference(factory, bits)

    /** Generated scalar captures transfer one native owner without a managed host token. */
    @PublishedApi
    internal fun acquireOwnedNativeCaptureCallReference(
        factory: WinRTNativeCaptureFactory, bits: Long,
    ): RawAddress = acquireOwnedNativeCapture(factory, bits)

    @PublishedApi
    internal fun disposeOwnedNativeCaptureCallReference(pointer: RawAddress) {
        releaseOwnedNativeCapture(pointer)
    }

    @PublishedApi
    internal fun localCallReferenceAbi(owner: WinRTInspectableComObject): RawAddress = owner.initialPrimaryReference()

    @PublishedApi
    internal fun disposeLocalCallReference(owner: WinRTInspectableComObject) {
        owner.releaseCallReference()
    }

    /** Paired only with compiler-generated immutable native capture ownership. */
    @PublishedApi
    internal fun disposeNativeCaptureCallReference(owner: WinRTInspectableComObject) {
        owner.releaseNativeCaptureCallReference()
    }

    fun disposeMarshaler(value: WinRTDelegateReference?) {
        value?.close()
    }

    @Suppress("UNUSED_PARAMETER")
    fun disposeAbi(pointer: RawAddress, descriptor: WinRTDelegateDescriptor) {
        disposeComAbi(pointer)
    }

    fun createMarshalerArray(values: Array<out WinRTDelegateReference?>?): WinRTAbiArray? =
        createPointerArrayFromMarshallers(
            values = values,
            createMarshaler = ::createMarshaler,
            getAbiPointer = { value -> getAbi(value as? WinRTDelegateReference) },
            disposeMarshaler = { value -> disposeMarshaler(value as? WinRTDelegateReference) },
        )

    fun fromManagedArray(values: Array<out WinRTDelegateHandle?>?): WinRTAbiArray? =
        writeManagedPointers(
            values = values,
            fromManagedPointer = ::fromManaged,
            disposeAbiPointer = ::disposeComAbi,
        )

    fun fromAbiArray(
        length: Int,
        data: RawAddress,
        descriptor: WinRTDelegateDescriptor,
    ): List<WinRTDelegateReference?>? =
        decodePointerArray(
            length = length,
            data = data,
            fromAbiPointer = { pointer -> fromAbi(pointer, descriptor) },
        )

    fun disposeAbiArray(
        length: Int,
        data: RawAddress,
        descriptor: WinRTDelegateDescriptor,
    ) {
        disposePointerArray(length, data) { pointer ->
            disposeAbi(pointer, descriptor)
        }
    }
}

private fun <T> pointerMarshaler(
    category: WinRTAbiCategory,
    nullFromAbi: () -> T? = { null },
    createMarshaler: (T?) -> Any?,
    getAbiPointer: (Any?) -> RawAddress,
    fromAbiPointer: (RawAddress) -> T?,
    fromManagedPointer: (T?) -> RawAddress,
    disposeMarshaler: (Any?) -> Unit,
    disposeAbiPointer: (RawAddress) -> Unit,
): Marshaler<T> =
    Marshaler(
        abiCategory = category,
        createMarshalerImpl = createMarshaler,
        getAbiImpl = { value -> getAbiPointer(value) },
        fromAbiImpl = { abi ->
            val pointer = abiPointer(abi)
            if (PlatformAbi.isNull(pointer)) {
                nullFromAbi()
            } else {
                fromAbiPointer(pointer)
            }
        },
        fromManagedImpl = { value -> fromManagedPointer(value) },
        copyAbiImpl = { abi, destination ->
            PlatformAbi.writePointer(destination, abiPointer(abi))
        },
        copyManagedImpl = { value, destination ->
            PlatformAbi.writePointer(destination, fromManagedPointer(value))
        },
        disposeMarshalerImpl = disposeMarshaler,
        disposeAbiImpl = { abi -> disposeAbiPointer(abiPointer(abi)) },
        createMarshalerArrayImpl = { values ->
            if (category == WinRTAbiCategory.STRING && PlatformRuntime.isWindows && !values.isNullOrEmpty()) {
                createHStringInputArray(values)
            } else {
                createPointerArrayFromMarshallers(values, createMarshaler, getAbiPointer, disposeMarshaler)
            }
        },
        fromAbiArrayImpl = { length, data ->
            decodePointerArray(length, data, fromAbiPointer, nullFromAbi)
        },
        fromManagedArrayImpl = { values ->
            writeManagedPointers(values, fromManagedPointer, disposeAbiPointer)
        },
        copyManagedArrayImpl = { values, destination ->
            writeManagedPointers(values, fromManagedPointer, disposeAbiPointer, destination)
        },
        disposeMarshalerArrayImpl = { array -> array?.close() },
        disposeAbiArrayImpl = { length, data ->
            disposePointerArray(length, data, disposeAbiPointer)
        },
    )

private inline fun <T> decodeBlittableArray(
    length: Int,
    data: RawAddress,
    abiKind: NativeStructScalarKind,
    fromAbi: (Any?) -> T,
): List<T?>? {
    if (PlatformAbi.isNull(data)) {
        return null
    }
    val stride = abiKind.sizeBytes
    return List(length) { index ->
        fromAbi(data.elementSlice(index, stride))
    }
}

private inline fun releasePointerElements(
    count: Int,
    cause: Throwable?,
    releaseBuffer: () -> Unit = {},
    release: (Int) -> Unit,
) {
    var failure = cause
    repeat(count) { index -> failure = failure.attemptRelease { release(index) } }
    failure = failure.attemptRelease(releaseBuffer)
    if (cause == null) failure?.let { throw it }
}

private fun <T> createPointerArrayFromMarshallers(
    values: Array<out T?>?,
    createMarshaler: (T?) -> Any?,
    getAbiPointer: (Any?) -> RawAddress,
    disposeMarshaler: (Any?) -> Unit,
): WinRTAbiArray? {
    if (values == null) return null
    val owners = arrayOfNulls<Any>(values.size)
    val scope = PlatformAbi.confinedScope()
    fun release(count: Int, cause: Throwable?) =
        releasePointerElements(count, cause, { scope.close() }) { disposeMarshaler(owners[it]) }
    var initialized = 0
    return try {
        val data = PlatformAbi.allocatePointerArray(scope, values.size)
        values.forEachIndexed { index, value ->
            val marshaler = createMarshaler(value)
            owners[initialized++] = marshaler
            PlatformAbi.writePointerAt(data, index, getAbiPointer(marshaler))
        }
        WinRTAbiArray(values.size, data, AutoCloseable { release(owners.size, null) })
    } catch (failure: Throwable) {
        release(initialized, failure)
        throw failure
    }
}

private fun <T> writeManagedPointers(
    values: Array<out T?>?,
    fromManagedPointer: (T?) -> RawAddress,
    disposeAbiPointer: (RawAddress) -> Unit,
    destination: RawAddress? = null,
): WinRTAbiArray? {
    if (values == null) return null
    // The ABI can overwrite the slots. Dispose each original reference, including aliases.
    val owned = LongArray(values.size)
    // Authored methods hand the table to a caller that uses CoTaskMemFree.
    // A non-Windows JVM can still marshal locally without a COM allocator.
    val local = if (destination == null && !PlatformRuntime.isWindows) PlatformAbi.confinedScope() else null
    fun release(count: Int, buffer: RawAddress, cause: Throwable?) =
        releasePointerElements(count, cause, {
            if (local != null) local.close()
            else if (!PlatformAbi.isNull(buffer)) WinRTPlatformApi.coTaskMemFreeRaw(buffer)
        }) { disposeAbiPointer(RawAddress(owned[it])) }
    var allocated = PlatformAbi.nullPointer
    var initialized = 0
    return try {
        if (destination != null) {
            disposePointerArray(values.size, destination, disposeAbiPointer)
        } else {
            allocated = if (local != null) PlatformAbi.allocatePointerArray(local, values.size)
            else allocateTransferredArrayBuffer(values.size * NativeAbiLayout.ADDRESS.byteSize)
        }
        val data = destination ?: allocated
        for (index in values.indices) {
            val pointer = fromManagedPointer(values[index])
            owned[initialized++] = pointer.value
            PlatformAbi.writePointerAt(data, index, pointer)
        }
        // A successful copy transfers ownership to the caller's buffer.
        if (destination != null) null else WinRTAbiArray(values.size, data, AutoCloseable { release(owned.size, data, null) })
    } catch (failure: Throwable) {
        if (destination != null) repeat(values.size) { index ->
            failure.attemptRelease { PlatformAbi.writePointerAt(destination, index, PlatformAbi.nullPointer) }
        }
        release(initialized, allocated, failure)
        throw failure
    }
}

private fun <T> decodePointerArray(
    length: Int,
    data: RawAddress,
    fromAbiPointer: (RawAddress) -> T?,
    nullFromAbi: () -> T? = { null },
): List<T?>? {
    if (PlatformAbi.isNull(data)) {
        return null
    }
    return List(length) { index ->
        val pointer = PlatformAbi.readPointerAt(data, index)
        if (PlatformAbi.isNull(pointer)) {
            nullFromAbi()
        } else {
            fromAbiPointer(pointer)
        }
    }
}

private fun disposePointerArray(
    length: Int,
    data: RawAddress,
    disposeAbiPointer: (RawAddress) -> Unit,
) {
    if (PlatformAbi.isNull(data)) {
        return
    }

    releasePointerElements(length, cause = null) { index ->
        val pointer = PlatformAbi.readPointerAt(data, index)
        if (!PlatformAbi.isNull(pointer)) {
            disposeAbiPointer(pointer)
        }
    }
}

private fun RawAddress.elementSlice(index: Int, elementSize: Long): RawAddress =
    PlatformAbi.slice(this, index.toLong() * elementSize, elementSize)

private fun abiPointer(value: Any?): RawAddress =
    when (value) {
        null -> PlatformAbi.nullPointer
        is RawAddress -> value
        is RawComPtr -> value.asRawAddress()
        is ReferencedHString -> value.handle
        is HString -> value.handle
        is ComObjectReference -> value.pointer.asRawAddress()
        is WinRTObjectMarshaler -> value.abi
        else -> error("Expected pointer-backed ABI value, got '${abiTypeName(value)}'.")
    }

private fun abiTypeName(value: Any?): String = value?.let { it::class.typeDisplayName() } ?: "null"

private fun <T : Any> KClass<T>.castProjected(value: Any?): T {
    if (value != null && isInstance(value)) {
        @Suppress("UNCHECKED_CAST")
        return value as T
    }
    throw IllegalStateException("Expected projected value assignable to ${typeDisplayName()}, got ${abiTypeName(value)}.")
}
