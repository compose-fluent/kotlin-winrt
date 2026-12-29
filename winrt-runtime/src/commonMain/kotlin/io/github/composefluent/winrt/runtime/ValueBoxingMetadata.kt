@file:OptIn(ExperimentalUnsignedTypes::class)

package io.github.composefluent.winrt.runtime

import kotlin.reflect.KClass
import kotlin.time.Duration
import kotlin.time.Instant

private const val IREFERENCE_GENERIC_INTERFACE = "61C17706-2D65-11E0-9AE8-D48564015472"
private val enumSignaturePattern = Regex("^enum\\((.+);(i4|u4)\\)$")

internal data class WinRTValueTypeMetadata(
    val projectedClass: KClass<*>,
    val nullableInterfaceId: Guid?,
    val referenceArrayInterfaceId: Guid?,
    val propertyType: PropertyType?,
    val propertyTypeArray: PropertyType?,
    val isNumericScalar: Boolean = false,
    /**
     * The WinMD projected name, when the descriptor was registered from generated metadata.
     * Keeping this fact beside the descriptor lets runtime-name based unboxing resolve a closed
     * value shape without scanning every registered descriptor.
     */
    val projectedTypeName: String? = null,
    // A generated immutable struct with no padding or owned fields can snapshot its ABI value.
    val isPackedStruct: Boolean = false,
    val isBlittableStruct: Boolean = false,
    val hstringMask: Int = 0,
) {
    // Populated only for built-ins, once a caller needs the type's ABI codec.
    @kotlin.concurrent.Volatile
    internal var builtInAdapter: WinRTValueAdapter<*>? = null
    // CsWinRT 3 WindowsRuntimeMarshallingInfo retains exact per-type facts.
    // Classify lazily to avoid initializing the intrinsic registry while its
    // metadata is being built. Concurrent initializers compute the same result.
    @kotlin.concurrent.Volatile
    private var primitiveArrayClassification: Int = -1

    @kotlin.concurrent.Volatile
    internal var preparedArrayHost: PreparedReferenceArrayHost? = null

    // One descriptor generation owns both closed host shapes. Late publishers
    // can only populate their own generation, never a replacement's cache.
    @kotlin.concurrent.Volatile
    internal var referenceHost: CachedReferenceHostDefinition? = null

    @kotlin.concurrent.Volatile
    internal var compactBox: CompactValueBox? = null

    @kotlin.concurrent.Volatile
    internal var referenceMarshalerHost: CachedReferenceHostDefinition? = null

    internal val isPrimitiveArrayType: Boolean
        get() {
            val cached = primitiveArrayClassification
            if (cached >= 0) return cached != 0
            val result = WinRTTypeClassifier.primitiveArrayElementType(projectedClass) != null
            primitiveArrayClassification = if (result) 1 else 0
            return result
        }
}

internal data class WinRTEnumBoxingMetadata(
    val projectedTypeName: String,
    val propertyType: PropertyType,
    val nullableInterfaceId: Guid,
    val toAbiBits: (Any) -> Int,
    val fromAbiBits: (Int) -> Any,
)

// Two Kotlin classes can share a WinRT identity. Retiring one class must not
// remove an index now owned by the other, or expose a gap for an unchanged key.
internal fun <K : Any, V : Any> ConcurrentCacheMap<K, V>.replaceBoxingIndex(
    previous: V?, oldKey: K?, replacement: V, newKey: K?,
) {
    if (oldKey != null && oldKey != newKey) {
        compute(oldKey) { _, current -> current.takeUnless { it === previous } }
    }
    if (newKey != null) this[newKey] = replacement
}

// Metadata lookup never initializes ABI codecs or the replaceable registration tables.
internal object BuiltInValueTypes {
    val objectMetadata =
        WinRTValueTypeMetadata(
            projectedClass = Any::class,
            nullableInterfaceId = IID.NullableObject,
            referenceArrayInterfaceId = IID.IReferenceArrayOfObject,
            propertyType = null,
            propertyTypeArray = PropertyType.InspectableArray,
        )

    val exceptionMetadata =
        WinRTValueTypeMetadata(
            projectedClass = Exception::class,
            nullableInterfaceId = IID.NullableException,
            referenceArrayInterfaceId = IID.IReferenceArrayOfException,
            propertyType = null,
            propertyTypeArray = null,
        )

    val descriptors =
        listOf(
            WinRTValueTypeMetadata(Byte::class, IID.NullableSByte, IID.IReferenceArrayOfSByte, null, null),
            WinRTValueTypeMetadata(UByte::class, IID.NullableByte, IID.IReferenceArrayOfByte, PropertyType.UInt8, PropertyType.UInt8Array, isNumericScalar = true),
            WinRTValueTypeMetadata(Short::class, IID.NullableShort, IID.IReferenceArrayOfInt16, PropertyType.Int16, PropertyType.Int16Array, isNumericScalar = true),
            WinRTValueTypeMetadata(UShort::class, IID.NullableUShort, IID.IReferenceArrayOfUInt16, PropertyType.UInt16, PropertyType.UInt16Array, isNumericScalar = true),
            WinRTValueTypeMetadata(Int::class, IID.NullableInt, IID.IReferenceArrayOfInt32, PropertyType.Int32, PropertyType.Int32Array, isNumericScalar = true),
            WinRTValueTypeMetadata(UInt::class, IID.NullableUInt, IID.IReferenceArrayOfUInt32, PropertyType.UInt32, PropertyType.UInt32Array, isNumericScalar = true),
            WinRTValueTypeMetadata(Long::class, IID.NullableLong, IID.IReferenceArrayOfInt64, PropertyType.Int64, PropertyType.Int64Array, isNumericScalar = true),
            WinRTValueTypeMetadata(ULong::class, IID.NullableULong, IID.IReferenceArrayOfUInt64, PropertyType.UInt64, PropertyType.UInt64Array, isNumericScalar = true),
            WinRTValueTypeMetadata(Float::class, IID.NullableFloat, IID.IReferenceArrayOfSingle, PropertyType.Single, PropertyType.SingleArray, isNumericScalar = true),
            WinRTValueTypeMetadata(Double::class, IID.NullableDouble, IID.IReferenceArrayOfDouble, PropertyType.Double, PropertyType.DoubleArray, isNumericScalar = true),
            WinRTValueTypeMetadata(Char::class, IID.NullableChar, IID.IReferenceArrayOfChar, PropertyType.Char16, PropertyType.Char16Array),
            WinRTValueTypeMetadata(Boolean::class, IID.NullableBool, IID.IReferenceArrayOfBoolean, PropertyType.Boolean, PropertyType.BooleanArray),
            WinRTValueTypeMetadata(String::class, IID.NullableString, IID.IReferenceArrayOfString, PropertyType.String, PropertyType.StringArray),
            WinRTValueTypeMetadata(Guid::class, IID.NullableGuid, IID.IReferenceArrayOfGuid, PropertyType.Guid, PropertyType.GuidArray),
            WinRTValueTypeMetadata(Instant::class, IID.NullableDateTimeOffset, IID.IReferenceArrayOfDateTimeOffset, PropertyType.DateTime, PropertyType.DateTimeArray),
            WinRTValueTypeMetadata(Duration::class, IID.NullableTimeSpan, IID.IReferenceArrayOfTimeSpan, PropertyType.TimeSpan, PropertyType.TimeSpanArray),
            WinRTValueTypeMetadata(KClass::class, IID.NullableType, IID.IReferenceArrayOfType, null, null),
            exceptionMetadata,
            objectMetadata,
        )

    val byClass = descriptors.associateBy(WinRTValueTypeMetadata::projectedClass)
    val byNullableIid = descriptors.associateBy { checkNotNull(it.nullableInterfaceId) }
    val byArrayIid = descriptors.associateBy { checkNotNull(it.referenceArrayInterfaceId) }

    private object Properties {
        val scalar = arrayOfNulls<WinRTValueTypeMetadata>(PropertyType.entries.size)
        val array = arrayOfNulls<WinRTValueTypeMetadata>(PropertyType.entries.size)

        init {
            for (descriptor in descriptors) {
                descriptor.propertyType?.let { scalar[it.ordinal] = descriptor }
                descriptor.propertyTypeArray?.let { array[it.ordinal] = descriptor }
            }
        }
    }

    fun scalarProperty(type: PropertyType): WinRTValueTypeMetadata? = Properties.scalar[type.ordinal]
    fun arrayProperty(type: PropertyType): WinRTValueTypeMetadata? = Properties.array[type.ordinal]
}

internal object ValueBoxingMetadata {
    private val dynamicDescriptorsByClass = ConcurrentCacheMap<KClass<*>, WinRTValueTypeMetadata>()
    private val dynamicDescriptorsByProjectedName = ConcurrentCacheMap<String, WinRTValueTypeMetadata>()
    private val dynamicDescriptorsByNullableInterfaceId = ConcurrentCacheMap<Guid, WinRTValueTypeMetadata>()
    private val dynamicDescriptorsByReferenceArrayInterfaceId = ConcurrentCacheMap<Guid, WinRTValueTypeMetadata>()

    @kotlin.concurrent.Volatile
    internal var referenceArgumentGeneration: Any = Any()
        private set

    fun registerDescriptor(descriptor: WinRTValueTypeMetadata) {
        val previous = dynamicDescriptorsByClass[descriptor.projectedClass]
        dynamicDescriptorsByClass[descriptor.projectedClass] = descriptor
        dynamicDescriptorsByNullableInterfaceId.replaceBoxingIndex(
            previous, previous?.nullableInterfaceId, descriptor, descriptor.nullableInterfaceId,
        )
        dynamicDescriptorsByReferenceArrayInterfaceId.replaceBoxingIndex(
            previous, previous?.referenceArrayInterfaceId, descriptor, descriptor.referenceArrayInterfaceId,
        )
        dynamicDescriptorsByProjectedName.replaceBoxingIndex(
            previous, previous?.projectedTypeName, descriptor, descriptor.projectedTypeName,
        )
        referenceArgumentGeneration = Any()
    }

    fun boxedRuntimeClassNameForType(type: KClass<*>): String? {
        enumMetadataForClass(type)?.let { descriptor ->
            return WinRTReferenceTypeNames.boxedReference(descriptor.projectedTypeName)
        }
        WinRTTypeClassifier.primitiveArrayElementType(type)?.let { elementType ->
            val descriptor = descriptorForClass(elementType) ?: return null
            val interfaceId = descriptor.referenceArrayInterfaceId ?: return null
            return boxedReferenceArrayRuntimeClassName(interfaceId, descriptor)
        }
        TypeNameSupport.registeredReferenceArrayElementType(type)?.let { elementType ->
            val descriptor = descriptorForClass(elementType) ?: return null
            val interfaceId = descriptor.referenceArrayInterfaceId ?: return null
            return boxedReferenceArrayRuntimeClassName(interfaceId, descriptor)
        }
        val descriptor = descriptorForClass(type) ?: return null
        val interfaceId = descriptor.nullableInterfaceId ?: return null
        return boxedReferenceRuntimeClassName(interfaceId, descriptor)
    }

    fun boxedRuntimeClassNameForValue(
        value: Any,
        declaredElementType: KClass<*>? = null,
    ): String? = boxedName(value, arrayDescriptor(value, declaredElementType))

    fun boxedName(value: Any, array: WinRTValueTypeMetadata?): String? =
        array?.let { descriptor ->
            descriptor.referenceArrayInterfaceId?.let { interfaceId ->
                boxedReferenceArrayRuntimeClassName(interfaceId, descriptor)
            }
        } ?: descriptorForValue(value)?.let { descriptor ->
            descriptor.nullableInterfaceId?.let { boxedReferenceRuntimeClassName(it, descriptor) }
        } ?: boxedRuntimeClassNameForType(value::class)

    fun boxedRuntimeClassNameForReferenceArrayInterface(interfaceId: Guid): String? =
        descriptorForReferenceArrayInterface(interfaceId)?.let { descriptor ->
            boxedReferenceArrayRuntimeClassName(interfaceId, descriptor)
        }

    fun boxedRuntimeClassNameForReferenceArrayElementType(elementType: KClass<*>): String? {
        val descriptor = descriptorForClass(elementType) ?: return null
        val interfaceId = descriptor.referenceArrayInterfaceId ?: return null
        return boxedReferenceArrayRuntimeClassName(interfaceId, descriptor)
    }

    fun isPropertyValueCompatible(
        value: Any,
        declaredElementType: KClass<*>? = null,
    ): Boolean =
        compatiblePropertyType(value, declaredElementType) != null

    fun compatiblePropertyType(value: Any, declaredElementType: KClass<*>? = null): PropertyType? =
        propertyTypeOf(value, declaredElementType).asCompatiblePropertyType()

    private fun PropertyType.asCompatiblePropertyType(): PropertyType? =
        takeUnless { it == PropertyType.OtherType || it == PropertyType.OtherTypeArray }

    fun propertyTypeOf(
        value: Any,
        declaredElementType: KClass<*>? = null,
    ): PropertyType = propertyType(value, arrayDescriptor(value, declaredElementType))

    // An erased array can change between calls. Its type and name on one
    // IPropertyValue must come from the same scan of the elements.
    inline fun <T> withPropertyMetadata(
        value: Any, compatibleOnly: Boolean, create: (PropertyType, WinRTValueTypeMetadata?) -> T,
    ): T? {
        val array = arrayDescriptor(value)
        val type = propertyType(value, array)
        if (compatibleOnly && type.asCompatiblePropertyType() == null) return null
        return create(type, array)
    }

    private fun propertyType(value: Any, array: WinRTValueTypeMetadata?): PropertyType {
        if (array != null) return array.propertyTypeArray ?: PropertyType.OtherTypeArray
        if (isSupportedArrayValue(value)) {
            return PropertyType.OtherTypeArray
        }
        enumMetadataForClass(value::class)?.let { return it.propertyType }
        return classifyPropertyValue(value)?.propertyType ?: PropertyType.OtherType
    }

    fun isNumericScalar(value: Any): Boolean =
        !isSupportedArrayValue(value) &&
            (classifyPropertyValue(value)?.isNumericScalar == true || enumMetadataForClass(value::class) != null)

    fun referenceInterfaceIdForValue(value: Any): Guid? =
        descriptorForValue(value)?.nullableInterfaceId ?: enumMetadataForClass(value::class)?.nullableInterfaceId

    fun referenceArrayInterfaceIdForValue(
        value: Any,
        declaredElementType: KClass<*>? = null,
    ): Guid? =
        arrayDescriptor(value, declaredElementType)?.referenceArrayInterfaceId

    // Only the payload writer needs boxed elements. Metadata lookup never copies a primitive array.
    fun normalizedManagedArrayElements(value: Any): Array<*>? =
        value as? Array<*> ?: WinRTTypeClassifier.boxPrimitiveArray(value)

    private fun preparedArrayHost(array: WinRTValueTypeMetadata): PreparedReferenceArrayHost {
        // A name can be remapped independently of the descriptor. A late writer
        // can populate only the record for the name it observed.
        val name = TypeNameSupport.getNameForType(array.projectedClass)
        return array.preparedArrayHost?.takeIf { it.elementName == name }
            ?: PreparedReferenceArrayHost(name).also { array.preparedArrayHost = it }
    }

    fun explicitArrayHostDefinition(interfaceId: Guid): WinRTCcwDefinition {
        val array = descriptorForReferenceArrayInterface(interfaceId)
        val prepared = array?.let {
            check(it.referenceArrayInterfaceId == interfaceId)
            preparedArrayHost(it)
        }
        return prepared?.explicit ?: syntheticValueHostDefinition(
            ValueHostShapeKind.REFERENCE_ARRAY, interfaceId, array?.propertyTypeArray, prepared?.runtimeClassName,
            defaultInterfaceId = interfaceId,
        ).also { prepared?.explicit = it }
    }

    fun arrayHostDefinition(array: WinRTValueTypeMetadata, propertyOnly: Boolean): WinRTCcwDefinition {
        val prepared = preparedArrayHost(array)
        if (propertyOnly) {
            return prepared.property ?: syntheticValueHostDefinition(
                ValueHostShapeKind.PROPERTY_VALUE, null, array.propertyTypeArray ?: PropertyType.OtherTypeArray,
                prepared.runtimeClassName,
            ).also { prepared.property = it }
        }
        return prepared.reference ?: syntheticValueHostDefinition(
            ValueHostShapeKind.REFERENCE_ARRAY, array.referenceArrayInterfaceId,
            array.propertyTypeArray?.asCompatiblePropertyType(), prepared.runtimeClassName,
        ).also { prepared.reference = it }
    }

    fun valueHostDefinition(value: Any, type: KClass<*>, declaredElementType: KClass<*>?): WinRTCcwDefinition? {
        val array = arrayDescriptor(value, declaredElementType, type)
        if (array?.referenceArrayInterfaceId != null) return arrayHostDefinition(array, propertyOnly = false)
        val scalar = descriptorForValue(value, type)
        val enum = if (array == null) enumMetadataForClass(type) else null
        val propertyType = (if (array != null) array.propertyTypeArray else enum?.propertyType ?: scalar?.propertyType)
            ?.asCompatiblePropertyType()
        val iid = scalar?.nullableInterfaceId ?: enum?.nullableInterfaceId
        if (iid == null && propertyType == null) return null
        val kind = if (iid != null) ValueHostShapeKind.REFERENCE else ValueHostShapeKind.PROPERTY_VALUE
        val name = scalar?.nullableInterfaceId?.let { boxedReferenceRuntimeClassName(it, scalar) }
            ?: boxedRuntimeClassNameForType(type)
        return syntheticValueHostDefinition(kind, iid, propertyType, name)
    }

    fun descriptorForPropertyType(propertyType: PropertyType): WinRTValueTypeMetadata? =
        dynamicDescriptorsByClass.values.firstOrNull { it.propertyType == propertyType }
            ?: BuiltInValueTypes.scalarProperty(propertyType)

    fun descriptorForPropertyTypeArray(propertyType: PropertyType): WinRTValueTypeMetadata? =
        dynamicDescriptorsByClass.values.firstOrNull { it.propertyTypeArray == propertyType }
            ?: BuiltInValueTypes.arrayProperty(propertyType)

    fun propertyTypeForReferenceArrayInterface(interfaceId: Guid): PropertyType? =
        descriptorForReferenceArrayInterface(interfaceId)?.propertyTypeArray

    fun propertyTypeForReferenceInterface(interfaceId: Guid): PropertyType? =
        descriptorForReferenceInterface(interfaceId)?.propertyType

    fun boxedRuntimeClassNameForReferenceInterface(interfaceId: Guid): String? =
        descriptorForReferenceInterface(interfaceId)?.let { descriptor ->
            boxedReferenceRuntimeClassName(interfaceId, descriptor)
        }

    /**
     * An exact closed scalar/struct descriptor selects one boxed host shape, like CsWinRT's
     * type-level InspectableInfo. Keep array and value-dependent fallback classification here.
     */
    fun invariantReferenceHostMetadata(
        interfaceId: Guid,
        value: Any,
        declaredType: KClass<*>? = null,
    ): WinRTValueTypeMetadata? {
        // Preserve the bootstrap performed by TypeNameSupport before reusing a cached name.
        ensureProjectionMappingsRegistered()
        val descriptor = descriptorForReferenceInterface(interfaceId) ?: return null
        val valueClass = declaredType ?: value::class
        return descriptor.takeIf {
            it.projectedClass == valueClass &&
                value !is Array<*> && !it.isPrimitiveArrayType &&
                descriptorForClass(valueClass) === it
        }
    }

    fun inspectableArrayMetadata(): WinRTValueTypeMetadata = BuiltInValueTypes.objectMetadata

    fun descriptorForClass(type: KClass<*>): WinRTValueTypeMetadata? {
        dynamicDescriptorsByClass[type]?.let { return it }
        BuiltInValueTypes.byClass[type]?.let { return it }
        projectionTypeDirectory?.let { directory ->
            directory.ensureClass(type)
            dynamicDescriptorsByClass[type]?.let { return it }
        }
        return if (isAssignableFrom(Exception::class, type)) BuiltInValueTypes.exceptionMetadata else null
    }

    /**
     * Resolves a descriptor from the closed WinRT element name.  Generated descriptors are
     * indexed directly; intrinsic names still flow through the shared type-name registry so the
     * runtime does not grow a second primitive/type enumeration.
     */
    fun descriptorForProjectedTypeName(projectedTypeName: String): WinRTValueTypeMetadata? =
        dynamicDescriptorsByProjectedName[projectedTypeName]
            ?: TypeNameSupport.findKClassByNameCached(projectedTypeName)?.let(::descriptorForClass)

    fun referenceTypeDescriptors(): List<WinRTValueTypeMetadata> =
        BuiltInValueTypes.descriptors + dynamicDescriptorsByClass.values

    fun clearDynamicDescriptorsForTests() {
        dynamicDescriptorsByClass.clear()
        dynamicDescriptorsByProjectedName.clear()
        dynamicDescriptorsByNullableInterfaceId.clear()
        dynamicDescriptorsByReferenceArrayInterfaceId.clear()
        referenceArgumentGeneration = Any()
    }

    fun enumMetadataForClass(type: KClass<*>): WinRTEnumBoxingMetadata? {
        if (!isEnumType(type)) {
            return null
        }
        val registeredType = type.registeredWinRTType() ?: return null
        val signature = runCatching { GuidGenerator.getSignature(type) }.getOrNull() ?: return null
        val match = enumSignaturePattern.matchEntire(signature) ?: return null
        val projectedTypeName = match.groupValues[1]
        val underlyingSignature = match.groupValues[2]
        val enumAbiValue = registeredType.enumAbiValue as? (Any) -> Int ?: return null
        val constants = enumConstants(type) ?: return null

        fun readBits(enumValue: Any): Int = enumAbiValue(enumValue)

        return when (underlyingSignature) {
            "i4" ->
                WinRTEnumBoxingMetadata(
                    projectedTypeName = projectedTypeName,
                    propertyType = PropertyType.Int32,
                    nullableInterfaceId = ParameterizedInterfaceId.createFromSignature("pinterface({${IREFERENCE_GENERIC_INTERFACE.lowercase()}};$signature)"),
                    toAbiBits = ::readBits,
                    fromAbiBits = { abiValue ->
                        constants.firstOrNull { readBits(it) == abiValue }
                            ?: throw WinRTInvalidCastException(
                                "Unknown enum value $abiValue for ${type.typeDisplayName()}.",
                                HResult(TYPE_E_TYPEMISMATCH),
                            )
                    },
                )

            "u4" ->
                WinRTEnumBoxingMetadata(
                    projectedTypeName = projectedTypeName,
                    propertyType = PropertyType.UInt32,
                    nullableInterfaceId = ParameterizedInterfaceId.createFromSignature("pinterface({${IREFERENCE_GENERIC_INTERFACE.lowercase()}};$signature)"),
                    toAbiBits = ::readBits,
                    fromAbiBits = { abiValue ->
                        constants.firstOrNull { readBits(it) == abiValue }
                            ?: throw WinRTInvalidCastException(
                                "Unknown enum value ${abiValue.toUInt()} for ${type.typeDisplayName()}.",
                                HResult(TYPE_E_TYPEMISMATCH),
                            )
                    },
                )

            else -> null
        }
    }

    private fun descriptorForValue(value: Any, type: KClass<*>? = null): WinRTValueTypeMetadata? =
        // CsWinRT TypeExtensions.IsTypeOfType includes concrete reflection
        // implementations. Use a value check so both Kotlin targets normalize
        // KClass implementations without depending on JVM reflection.
        when (value) {
            is KClass<*> -> BuiltInValueTypes.byClass[KClass::class]
            is Exception -> BuiltInValueTypes.exceptionMetadata
            else -> descriptorForClass(type ?: value::class)
        }

    private fun classifyPropertyValue(value: Any): WinRTValueTypeMetadata? =
        descriptorForValue(value)?.takeIf { it.propertyType != null }

    private fun arrayDescriptor(
        value: Any,
        declaredElementType: KClass<*>? = null,
        type: KClass<*>? = null,
    ): WinRTValueTypeMetadata? =
        if (value is Array<*>) classifyReferenceArray(value, declaredElementType)
        else WinRTTypeClassifier.primitiveArrayElementType(type ?: value::class)?.let(::descriptorForClass)

    fun classifyReferenceArray(
        value: Array<*>,
        declaredElementType: KClass<*>? = null,
    ): WinRTValueTypeMetadata {
        declaredElementType?.let { return descriptorForClass(it) ?: BuiltInValueTypes.objectMetadata }
        var inferredDescriptor: WinRTValueTypeMetadata? = null
        val generation = referenceArgumentGeneration
        var intrinsic: KClass<*>? = null
        value.forEach { element ->
            if (element == null) {
                return@forEach
            }
            // Reuse only an exact class within this scan. A registration can
            // change the descriptor even when the next class is unchanged.
            val previous = inferredDescriptor
            var actual: KClass<*>? = null
            if (previous != null && generation === referenceArgumentGeneration) {
                // All built-in scalars are final. Custom types need an exact
                // match to keep a subclass's own ABI descriptor.
                val known = intrinsic
                if (known != null) {
                    if (known.isInstance(element)) return@forEach
                } else {
                    actual = element::class
                    if (previous.projectedClass == actual) return@forEach
                }
            }
            val descriptor = descriptorForValue(element, actual) ?: return BuiltInValueTypes.objectMetadata
            if (previous == null && descriptor.propertyType?.let(BuiltInValueTypes::scalarProperty) === descriptor) {
                intrinsic = descriptor.projectedClass
            }
            if (previous != null && previous != descriptor) {
                return BuiltInValueTypes.objectMetadata
            }
            inferredDescriptor = descriptor
        }
        return inferredDescriptor ?: BuiltInValueTypes.objectMetadata
    }

    private fun descriptorForReferenceArrayInterface(interfaceId: Guid): WinRTValueTypeMetadata? =
        BuiltInValueTypes.byArrayIid[interfaceId]
            ?: dynamicDescriptorsByReferenceArrayInterfaceId[interfaceId]

    private fun descriptorForReferenceInterface(interfaceId: Guid): WinRTValueTypeMetadata? =
        BuiltInValueTypes.byNullableIid[interfaceId]
            ?: dynamicDescriptorsByNullableInterfaceId[interfaceId]

    private fun isSupportedArrayValue(
        value: Any,
        valueClass: KClass<*> = value::class,
    ): Boolean =
        WinRTTypeClassifier.primitiveArrayElementType(valueClass) != null || value is Array<*>

    private fun boxedReferenceRuntimeClassName(
        interfaceId: Guid,
        descriptor: WinRTValueTypeMetadata,
    ): String {
        check(descriptor.nullableInterfaceId == interfaceId)
        return WinRTReferenceTypeNames.boxedReference(TypeNameSupport.getNameForType(descriptor.projectedClass))
    }

    private fun boxedReferenceArrayRuntimeClassName(
        interfaceId: Guid,
        descriptor: WinRTValueTypeMetadata,
    ): String {
        check(descriptor.referenceArrayInterfaceId == interfaceId)
        return WinRTReferenceTypeNames.boxedReferenceArray(TypeNameSupport.getNameForType(descriptor.projectedClass))
    }

}
