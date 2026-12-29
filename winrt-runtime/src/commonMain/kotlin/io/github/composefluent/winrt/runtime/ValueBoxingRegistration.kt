package io.github.composefluent.winrt.runtime

import kotlin.reflect.KClass

private const val IREFERENCE_GENERIC_INTERFACE = "61C17706-2D65-11E0-9AE8-D48564015472"
private const val IREFERENCE_ARRAY_GENERIC_INTERFACE = "61C17707-2D65-11E0-9AE8-D48564015472"

/**
 * Registration entry used by generated WinRT structs to provide `IReference<T>`,
 * `IReferenceArray<T>`, and `IPropertyValue` support without making those structs
 * built-in runtime public model types.
 */
@InternalWinRTApi
object WinRTValueBoxingRegistration {
    private val delegateProjections = ConcurrentCacheMap<KClass<*>, WinRTDelegateBoxingProjection<*>>()
    private val delegateProjectionsByRuntimeClassName = ConcurrentCacheMap<String, WinRTDelegateBoxingProjection<*>>()

    fun <T : Any> registerStruct(
        type: KClass<T>,
        projectedTypeName: String,
        signature: String,
        adapter: NativeStructAdapter<T>,
        arrayType: KClass<*>? = null,
    ) = registerStruct(type, projectedTypeName, signature, adapter, arrayType, packed = false)

    /** Generated for immutable structs whose 1, 2, 4 or 8 ABI bytes are all value fields. */
    fun <T : Any> registerPackedStruct(
        type: KClass<T>,
        projectedTypeName: String,
        signature: String,
        adapter: NativeStructAdapter<T>,
        arrayType: KClass<*>,
    ) = registerStruct(type, projectedTypeName, signature, adapter, arrayType, packed = true)

    fun interface PackedWriter<T> {
        fun encode(value: T): Long
    }

    fun <T : Any> registerPackedStruct(
        type: KClass<T>, projectedTypeName: String, signature: String,
        adapter: NativeStructAdapter<T>, arrayType: KClass<*>, word: PackedWriter<T>,
    ) = registerStruct(type, projectedTypeName, signature, adapter, arrayType, packed = true, word = word)

    /** Generated only for fixed layouts with no transferred fields. */
    fun <T : Any> registerBlittableStruct(
        type: KClass<T>, projectedTypeName: String, signature: String,
        adapter: NativeStructAdapter<T>, arrayType: KClass<*>,
    ) = registerStruct(type, projectedTypeName, signature, adapter, arrayType, packed = false, blittable = true)

    /** Generated adapters own one HSTRING at each marked eight-byte slot and roll back partial writes. */
    fun <T : Any> registerHStringStruct(
        type: KClass<T>, projectedTypeName: String, signature: String,
        adapter: NativeStructAdapter<T>, arrayType: KClass<*>, hstringMask: Int,
    ) {
        val size = adapter.layout.sizeBytes
        require(size in 8L..32L && hstringMask in 1 until (1 shl (size / 8).toInt()))
        registerStruct(type, projectedTypeName, signature, adapter, arrayType, packed = false, hstringMask = hstringMask)
    }

    private fun <T : Any> registerStruct(
        type: KClass<T>,
        projectedTypeName: String,
        signature: String,
        adapter: NativeStructAdapter<T>,
        arrayType: KClass<*>?,
        packed: Boolean,
        blittable: Boolean = false,
        hstringMask: Int = 0,
        word: PackedWriter<T>? = null,
    ) {
        if (packed) {
            val width = adapter.layout.sizeBytes
            require(width in 1L..8L && width.countOneBits() == 1) { "Packed struct must fit one ABI word." }
        }
        val known = knownStructBoxingDescriptors[projectedTypeName]
        val nullableInterfaceId =
            known?.nullableInterfaceId ?: ParameterizedInterfaceId.createFromSignature(
                "pinterface({${IREFERENCE_GENERIC_INTERFACE.lowercase()}};$signature)",
            )
        val referenceArrayInterfaceId =
            known?.referenceArrayInterfaceId ?: ParameterizedInterfaceId.createFromSignature(
                "pinterface({${IREFERENCE_ARRAY_GENERIC_INTERFACE.lowercase()}};$signature)",
            )
        val metadata = WinRTValueTypeMetadata(
            projectedClass = type,
            nullableInterfaceId = nullableInterfaceId,
            referenceArrayInterfaceId = referenceArrayInterfaceId,
            propertyType = known?.propertyType,
            propertyTypeArray = known?.propertyTypeArray,
            projectedTypeName = projectedTypeName,
            isPackedStruct = packed,
            isBlittableStruct = blittable,
            hstringMask = hstringMask,
        )
        val valueAdapter = directValueAdapter(
            descriptor = metadata,
            abiLayout = adapter.layout.abiLayout,
            exactUnbox = { value ->
                if (!type.isInstance(value)) {
                    throw WinRTInvalidCastException(
                        "Expected projected value assignable to ${type.typeDisplayName()}.",
                        HResult(TYPE_E_TYPEMISMATCH),
                    )
                }
                @Suppress("UNCHECKED_CAST")
                value as T
            },
            readOwnedValue = adapter::read,
            argumentWordWriter = word?.let { WinRTArgumentWordWriter(it::encode) },
            writeTransferredValue = adapter::write,
            disposeTransferredValue = adapter::disposeAbi,
        )
        ValueBoxingInterop.registerAdapter(valueAdapter, registerMetadata = true)
        Projections.registerAbiMapping(
            type = type,
            projectedTypeName = projectedTypeName,
            helperType = type,
            signature = signature,
        )
        arrayType?.let { TypeNameSupport.registerReferenceArrayType(type, it) }
        // Publish invalidation after every descriptor/name/adapter update. A resolver
        // already in flight can finish, but cannot populate the next generation.
        WinRTValueBoxing.clearRuntimeClassProjectionPlans()
    }

    /**
     * Registers the generated projection used to decode an `IReference<TDelegate>` value.
     * The projector consumes the owned delegate pointer returned by `IReference<T>.Value`.
     */
    fun <T : Any> registerDelegate(
        type: KClass<T>,
        descriptor: WinRTDelegateDescriptor,
        fromAbi: (RawAddress) -> T?,
    ) {
        val projection = WinRTDelegateBoxingProjection(
            descriptor = descriptor,
            fromAbi = fromAbi,
        )
        val registered = delegateProjections.putIfAbsent(type, projection) ?: projection
        descriptor.runtimeClassName?.let { runtimeClassName ->
            delegateProjectionsByRuntimeClassName.putIfAbsent(runtimeClassName, registered)
        }
        WinRTValueBoxing.clearRuntimeClassProjectionPlans()
    }

    @Suppress("UNCHECKED_CAST")
    internal fun findDelegateProjection(type: KClass<*>): WinRTDelegateBoxingProjection<Any>? {
        projectionTypeDirectory?.ensureClass(type)
        return delegateProjections[type] as? WinRTDelegateBoxingProjection<Any>
    }

    @Suppress("UNCHECKED_CAST")
    internal fun findDelegateProjectionByRuntimeClassName(runtimeClassName: String): WinRTDelegateBoxingProjection<Any>? {
        projectionTypeDirectory?.ensureName(runtimeClassName)
        return delegateProjectionsByRuntimeClassName[runtimeClassName] as? WinRTDelegateBoxingProjection<Any>
    }

    internal fun clearDelegateProjectionsForTests() {
        delegateProjections.clear()
        delegateProjectionsByRuntimeClassName.clear()
    }
}

internal data class WinRTDelegateBoxingProjection<T : Any>(
    val descriptor: WinRTDelegateDescriptor,
    val fromAbi: (RawAddress) -> T?,
)

private data class KnownStructBoxingDescriptor(
    val nullableInterfaceId: Guid,
    val referenceArrayInterfaceId: Guid,
    val propertyType: PropertyType?,
    val propertyTypeArray: PropertyType?,
)

private val knownStructBoxingDescriptors: Map<String, KnownStructBoxingDescriptor> =
    mapOf(
        "Windows.Foundation.Point" to KnownStructBoxingDescriptor(IID.IReferenceOfPoint, IID.IReferenceArrayOfPoint, PropertyType.Point, PropertyType.PointArray),
        "Windows.Foundation.Size" to KnownStructBoxingDescriptor(IID.IReferenceOfSize, IID.IReferenceArrayOfSize, PropertyType.Size, PropertyType.SizeArray),
        "Windows.Foundation.Rect" to KnownStructBoxingDescriptor(IID.IReferenceOfRect, IID.IReferenceArrayOfRect, PropertyType.Rect, PropertyType.RectArray),
        "Windows.Foundation.Numerics.Matrix3x2" to KnownStructBoxingDescriptor(IID.IReferenceMatrix3x2, IID.IReferenceArrayOfMatrix3x2, null, null),
        "Windows.Foundation.Numerics.Matrix4x4" to KnownStructBoxingDescriptor(IID.IReferenceMatrix4x4, IID.IReferenceArrayOfMatrix4x4, null, null),
        "Windows.Foundation.Numerics.Plane" to KnownStructBoxingDescriptor(IID.IReferencePlane, IID.IReferenceArrayOfPlane, null, null),
        "Windows.Foundation.Numerics.Quaternion" to KnownStructBoxingDescriptor(IID.IReferenceQuaternion, IID.IReferenceArrayOfQuaternion, null, null),
        "Windows.Foundation.Numerics.Vector2" to KnownStructBoxingDescriptor(IID.IReferenceVector2, IID.IReferenceArrayOfVector2, null, null),
        "Windows.Foundation.Numerics.Vector3" to KnownStructBoxingDescriptor(IID.IReferenceVector3, IID.IReferenceArrayOfVector3, null, null),
        "Windows.Foundation.Numerics.Vector4" to KnownStructBoxingDescriptor(IID.IReferenceVector4, IID.IReferenceArrayOfVector4, null, null),
    )
