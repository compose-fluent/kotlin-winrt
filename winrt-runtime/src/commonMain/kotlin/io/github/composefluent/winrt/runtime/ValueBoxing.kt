package io.github.composefluent.winrt.runtime

import kotlin.reflect.KClass

internal const val WINRT_PROPERTY_VALUE_RUNTIME_CLASS_NAME = "Windows.Foundation.PropertyValue"

/** Return the incoming ABI ownership to the caller only when a projection misses. */
internal inline fun <T : Any> consumeIfProjected(pointer: RawAddress, project: () -> T?): T? {
    val value = try {
        project()
    } catch (failure: Throwable) {
        WinRTPlatformApi.releaseRaw(pointer)
        throw failure
    } ?: return null
    WinRTPlatformApi.releaseRaw(pointer)
    return value
}

internal object WinRTValueBoxing {
    internal sealed interface RuntimeClassProjectionPlan {
        val referenceCode: Int get() = 0
        val referenceIid: Guid? get() = null

        fun projectDirectPrimary(pointer: RawAddress): Any? = null

        fun projectOwnedDirectPrimaryOrReturnOnMiss(pointer: RawAddress): Any? =
            consumeIfProjected(pointer) { projectDirectPrimary(pointer) }

        fun project(inspectablePointer: RawAddress): Any?

        fun projectOwnedOrReturnOnMiss(pointer: RawAddress): Any? =
            consumeIfProjected(pointer) { project(pointer) }
    }

    private object PropertyValuePlan : RuntimeClassProjectionPlan {
        override fun project(inspectablePointer: RawAddress): Any? =
            WinRTPropertyValueProjection.tryFromBorrowedAbi(inspectablePointer)
    }

    private class ScalarReferencePlan(
        val interfaceId: Guid,
        val reader: WinRTScalarValueReader<*>,
    ) : RuntimeClassProjectionPlan {
        override val referenceIid get() = interfaceId
        override fun projectDirectPrimary(pointer: RawAddress): Any? =
            reader.fromBits(readReferenceScalarBits(pointer))

        override val referenceCode = BuiltInValueTypes.byNullableIid[interfaceId]?.propertyType?.code ?: 0

        override fun project(inspectablePointer: RawAddress): Any? =
            tryReadQueriedReferenceScalar(inspectablePointer, interfaceId, reader)

        override fun projectOwnedOrReturnOnMiss(pointer: RawAddress): Any? =
            tryConsumeQueriedReferenceScalar(pointer, interfaceId, reader)
    }

    private data class ReferencePlan(
        val interfaceId: Guid,
        val adapter: WinRTValueAdapter<*>?,
    ) : RuntimeClassProjectionPlan {
        override val referenceIid get() = interfaceId
        override fun projectDirectPrimary(pointer: RawAddress): Any? {
            val codec = adapter ?: return ValueBoxingInterop.readReferenceValue(interfaceId, pointer)
            return WinRTReferenceProjection.readValue(
                pointer, codec.abiLayout.byteSize, codec.abiLayout.byteAlignment,
                readValue = { codec.readValue(it) }, disposeValue = { codec.disposeValue(it) },
            )
        }

        override val referenceCode = if (interfaceId == propertyReferenceIid(12)) 12 else 0

        override fun project(inspectablePointer: RawAddress): Any? {
            val adapter = adapter
                // Keep the optional QI probe ahead of the unsupported-adapter error.
                ?: return withQueriedInterface(inspectablePointer, interfaceId) {
                    ValueBoxingInterop.readReferenceValue(interfaceId, it)
                }
            return WinRTReferenceProjection.tryReadQueriedValue(
                pointer = inspectablePointer,
                interfaceId = interfaceId,
                sizeBytes = adapter.abiLayout.byteSize,
                alignmentBytes = adapter.abiLayout.byteAlignment,
                readValue = { adapter.readValue(it) },
                disposeValue = { adapter.disposeValue(it) },
            )
        }
    }

    // CsWinRT selects distinct closed value/enum/delegate marshalers. Resolve that
    // distinction once here, so Native does not inline every ABI path and reserve
    // their GC roots together on each ordinary value read.
    private data class EnumReferencePlan(
        val metadata: WinRTEnumBoxingMetadata,
    ) : RuntimeClassProjectionPlan {
        override val referenceIid get() = metadata.nullableInterfaceId
        override fun projectDirectPrimary(pointer: RawAddress): Any? =
            readEnumReferenceValue(pointer, metadata)

        override fun project(inspectablePointer: RawAddress): Any? =
            withQueriedInterface(inspectablePointer, metadata.nullableInterfaceId) {
                readEnumReferenceValue(it, metadata)
            }
    }

    private data class DelegateReferencePlan(
        val projection: WinRTDelegateBoxingProjection<Any>,
    ) : RuntimeClassProjectionPlan {
        override val referenceIid get() = projection.descriptor.referenceInterfaceId
        override fun projectDirectPrimary(pointer: RawAddress): Any? =
            readDelegateReferenceValue(pointer, projection)

        override fun project(inspectablePointer: RawAddress): Any? =
            withQueriedInterface(inspectablePointer, projection.descriptor.referenceInterfaceId) {
                readDelegateReferenceValue(it, projection)
            }
    }

    private class ScalarReferenceArrayPlan(
        val interfaceId: Guid,
        val adapter: WinRTValueAdapter<*>,
    ) : RuntimeClassProjectionPlan {
        override val referenceIid get() = interfaceId
        override fun projectDirectPrimary(pointer: RawAddress): Any? =
            ValueBoxingInterop.readReferenceArrayValue(adapter, pointer)

        override val referenceCode = BuiltInValueTypes.byArrayIid[interfaceId]?.propertyTypeArray?.code ?: 0

        override fun project(inspectablePointer: RawAddress): Any? =
            tryReadQueriedScalarArray(inspectablePointer, interfaceId, adapter)

        override fun projectOwnedOrReturnOnMiss(pointer: RawAddress): Any? =
            tryConsumeQueriedScalarArray(pointer, interfaceId, adapter)
    }

    private data class ReferenceArrayPlan(
        val interfaceId: Guid,
        val adapter: WinRTValueAdapter<*>?,
    ) : RuntimeClassProjectionPlan {
        override val referenceIid get() = interfaceId
        override fun projectDirectPrimary(pointer: RawAddress): Any? =
            if (adapter == null) ValueBoxingInterop.readReferenceArrayValue(interfaceId, pointer)
            else ValueBoxingInterop.readReferenceArrayValue(adapter, pointer)

        override val referenceCode = if (interfaceId == propertyReferenceIid(1036)) 1036 else 0

        override fun project(inspectablePointer: RawAddress): Any? =
            withQueriedInterface(inspectablePointer, interfaceId) { projectDirectPrimary(it) }
    }

    /**
     * The runtime class name is the closed WinRT metadata key for a boxed value.  Cache the
     * resulting ABI plan once so steady-state unboxing does not repeat type-name resolution,
     * enum/delegate classification, or descriptor scans.
     */
    private val runtimeClassProjectionPlans = MetadataResolutionCache<String, RuntimeClassProjectionPlan>()

    fun boxedRuntimeClassNameForType(type: KClass<*>): String? =
        ValueBoxingMetadata.boxedRuntimeClassNameForType(type)

    fun boxedRuntimeClassNameForValue(
        value: Any,
        declaredElementType: KClass<*>? = null,
    ): String? = ValueBoxingMetadata.boxedRuntimeClassNameForValue(value, declaredElementType)

    fun boxedRuntimeClassNameForReferenceArrayInterface(interfaceId: Guid): String? =
        ValueBoxingMetadata.boxedRuntimeClassNameForReferenceArrayInterface(interfaceId)

    fun boxedRuntimeClassNameForReferenceArrayElementType(elementType: KClass<*>): String? =
        ValueBoxingMetadata.boxedRuntimeClassNameForReferenceArrayElementType(elementType)

    internal fun isBoxedRuntimeClassName(runtimeClassName: String): Boolean =
        runtimeClassName == WINRT_PROPERTY_VALUE_RUNTIME_CLASS_NAME ||
            WinRTReferenceTypeNames.parseReferenceElement(runtimeClassName) != null ||
            WinRTReferenceTypeNames.parseReferenceArrayElement(runtimeClassName) != null

    /**
     * Attempts the exact closed-value projection selected by [runtimeClassName].  A null plan is
     * intentionally not cached: generated metadata may be registered after an early miss.
     */
    internal fun tryProjectInspectableForRuntimeClassName(
        inspectable: IInspectableReference,
        runtimeClassName: String,
    ): Any? = try {
        tryProjectInspectableForRuntimeClassName(inspectable.pointer.asRawAddress(), runtimeClassName)
    } finally {
        winRTKeepAlive(inspectable)
    }

    internal fun tryProjectInspectableForRuntimeClassName(
        inspectablePointer: RawAddress,
        runtimeClassName: String,
    ): Any? = resolveRuntimeClassProjectionPlan(runtimeClassName)?.project(inspectablePointer)

    internal fun resolveRuntimeClassProjectionPlan(runtimeClassName: String): RuntimeClassProjectionPlan? =
        runtimeClassProjectionPlans.getOrResolve(runtimeClassName) { buildRuntimeClassProjectionPlan(runtimeClassName) }

    internal fun clearRuntimeClassProjectionPlans() {
        runtimeClassProjectionPlans.invalidate()
        RcwProjectionFactoryRegistry.invalidateDynamicProjectionPlans()
    }

    fun isPropertyValueCompatible(
        value: Any,
        declaredElementType: KClass<*>? = null,
    ): Boolean = ValueBoxingMetadata.isPropertyValueCompatible(value, declaredElementType)

    fun propertyTypeOf(
        value: Any,
        declaredElementType: KClass<*>? = null,
    ): PropertyType = ValueBoxingMetadata.propertyTypeOf(value, declaredElementType)

    fun isNumericScalar(value: Any): Boolean =
        ValueBoxingMetadata.isNumericScalar(value)

    fun createReferenceInterfaceDefinition(value: Any): WinRTInspectableInterfaceDefinition? =
        ValueBoxingMetadata.referenceInterfaceIdForValue(value)?.let { interfaceId ->
            ValueBoxingInterop.createReferenceInterfaceDefinition(interfaceId, value)
        }

    fun createReferenceArrayInterfaceDefinition(
        value: Any,
        declaredElementType: KClass<*>? = null,
    ): WinRTInspectableInterfaceDefinition? =
        ValueBoxingMetadata.referenceArrayInterfaceIdForValue(value, declaredElementType)?.let { interfaceId ->
            ValueBoxingInterop.createReferenceArrayInterfaceDefinition(interfaceId, value)
        }

    fun createReferenceArrayInterfaceDefinition(
        value: Any,
        interfaceId: Guid,
    ): WinRTInspectableInterfaceDefinition =
        ValueBoxingInterop.createReferenceArrayInterfaceDefinition(interfaceId, value)

    fun propertyTypeForReferenceArrayInterface(interfaceId: Guid): PropertyType? =
        ValueBoxingMetadata.propertyTypeForReferenceArrayInterface(interfaceId)

    fun propertyTypeForReferenceInterface(interfaceId: Guid): PropertyType? =
        ValueBoxingMetadata.propertyTypeForReferenceInterface(interfaceId)

    fun boxedRuntimeClassNameForReferenceInterface(interfaceId: Guid): String? =
        ValueBoxingMetadata.boxedRuntimeClassNameForReferenceInterface(interfaceId)

    fun isDirectReferenceValue(
        value: Any,
        interfaceId: Guid,
    ): Boolean =
        ValueBoxingInterop.adapterForReferenceInterface(interfaceId)
            ?.projectedClass == value::class

    fun readReferenceValue(interfaceId: Guid, pointer: RawAddress): Any? =
        ValueBoxingInterop.readReferenceValue(interfaceId, pointer)

    fun readReferenceArrayValue(interfaceId: Guid, pointer: RawAddress): Array<Any?>? =
        ValueBoxingInterop.readReferenceArrayValue(interfaceId, pointer)

    fun writePropertyValue(expectedType: PropertyType, value: Any, destination: RawAddress) {
        ValueBoxingInterop.writePropertyValue(expectedType, value, destination)
    }

    fun writePropertyValueArray(expectedType: PropertyType, value: Any, countOut: RawAddress, dataOut: RawAddress) {
        ValueBoxingInterop.writePropertyValueArray(expectedType, value, countOut, dataOut)
    }

    fun tryProjectInspectableAsType(inspectable: IInspectableReference, projectedType: KClass<*>): Any? {
        WinRTValueBoxingRegistration.findDelegateProjection(projectedType)?.let { projection ->
            return withInspectableReference(inspectable, projection.descriptor.referenceInterfaceId) { reference ->
                readDelegateReferenceValue(reference, projection)
            }
        }

        ValueBoxingMetadata.enumMetadataForClass(projectedType)?.let { descriptor ->
            return withInspectableReference(inspectable, descriptor.nullableInterfaceId) { reference ->
                readEnumReferenceValue(reference, descriptor)
            }
        }

        val arrayElementType = WinRTTypeClassifier.primitiveArrayElementType(projectedType)
            ?: TypeNameSupport.registeredReferenceArrayElementType(projectedType)
        if (arrayElementType != null) {
            val elementType = arrayElementType
            val descriptor = ValueBoxingMetadata.descriptorForClass(elementType) ?: return null
            val interfaceId = descriptor.referenceArrayInterfaceId ?: return null
            return withInspectableReference(inspectable, interfaceId) { reference ->
                ValueBoxingInterop.readReferenceArrayValue(interfaceId, reference)
            }
        }

        val descriptor = ValueBoxingMetadata.descriptorForClass(projectedType) ?: return null
        val interfaceId = descriptor.nullableInterfaceId ?: return null
        return withInspectableReference(inspectable, interfaceId) { reference ->
            ValueBoxingInterop.readReferenceValue(interfaceId, reference)
        }
    }

    fun tryProjectInspectableReference(inspectable: IInspectableReference): Any? =
        ValueBoxingMetadata.referenceTypeDescriptors().firstNotNullOfOrNull { descriptor ->
            val interfaceId = descriptor.nullableInterfaceId ?: return@firstNotNullOfOrNull null
            withInspectableReference(inspectable, interfaceId) { reference ->
                ValueBoxingInterop.readReferenceValue(interfaceId, reference)
            }
        }

    fun tryProjectInspectableReferenceArray(inspectable: IInspectableReference): Any? =
        ValueBoxingMetadata.referenceTypeDescriptors().firstNotNullOfOrNull { descriptor ->
            val interfaceId = descriptor.referenceArrayInterfaceId ?: return@firstNotNullOfOrNull null
            withInspectableReference(inspectable, interfaceId) { reference ->
                ValueBoxingInterop.readReferenceArrayValue(interfaceId, reference)
            }
        }

    private fun buildRuntimeClassProjectionPlan(runtimeClassName: String): RuntimeClassProjectionPlan? {
        if (runtimeClassName == WINRT_PROPERTY_VALUE_RUNTIME_CLASS_NAME) {
            return PropertyValuePlan
        }

        WinRTReferenceTypeNames.parseReferenceElement(runtimeClassName)?.let { elementTypeName ->
            WinRTValueBoxingRegistration.findDelegateProjectionByRuntimeClassName(elementTypeName)?.let { projection ->
                return DelegateReferencePlan(projection)
            }

            val enumType = TypeNameSupport.findKClassByNameCached(elementTypeName)
            enumType?.let { type ->
                ValueBoxingMetadata.enumMetadataForClass(type)?.let { descriptor ->
                    return EnumReferencePlan(descriptor)
                }
            }

            ValueBoxingMetadata.descriptorForProjectedTypeName(elementTypeName)?.nullableInterfaceId?.let { interfaceId ->
                val adapter = ValueBoxingInterop.adapterForReferenceInterface(interfaceId)
                adapter?.queriedScalarReader?.let { return ScalarReferencePlan(interfaceId, it) }
                return ReferencePlan(interfaceId, adapter)
            }
            return null
        }

        WinRTReferenceTypeNames.parseReferenceArrayElement(runtimeClassName)?.let { elementTypeName ->
            ValueBoxingMetadata.descriptorForProjectedTypeName(elementTypeName)?.referenceArrayInterfaceId?.let { interfaceId ->
                val adapter = ValueBoxingInterop.adapterForReferenceArrayInterface(interfaceId)
                return if (adapter?.queriedScalarReader != null) ScalarReferenceArrayPlan(interfaceId, adapter)
                else ReferenceArrayPlan(interfaceId, adapter)
            }
            return null
        }

        return null
    }

    internal inline fun <T> withQueriedInterface(
        inspectablePointer: RawAddress,
        interfaceId: Guid,
        action: (RawAddress) -> T,
    ): T? = withQueryInterfaceResult(inspectablePointer, interfaceId) { status, referencePointer ->
        if (status == KnownHResults.E_NOINTERFACE.value || PlatformAbi.isNull(referencePointer)) {
            return@withQueryInterfaceResult null
        }
        WinRTPlatformApi.checkSucceededRaw(status)
        try {
            action(referencePointer)
        } finally {
            WinRTPlatformApi.releaseRaw(referencePointer)
        }
    }

    // C++/WinRT's as<IReference<T>> temporary owns the interface only through
    // Value(). Apartment, tracker and aggregation policies still belong to ComPtr.
    private inline fun <T> withInspectableReference(
        inspectable: IInspectableReference,
        interfaceId: Guid,
        read: (RawAddress) -> T,
    ): T? {
        val owner = inspectable.comPtr
        owner.withCallPointer { active ->
            if (owner.canUseScopedQueryInterfaceLease) {
                return withQueriedInterface(active.asRawAddress(), interfaceId, read)
            }
        }
        return inspectable.tryQueryInterface(interfaceId)?.use { read(it.pointer.asRawAddress()) }
    }

    private fun readEnumReferenceValue(
        referencePointer: RawAddress,
        descriptor: WinRTEnumBoxingMetadata,
    ): Any =
        descriptor.fromAbiBits(readReferenceScalarBits(referencePointer).toInt())

    private fun readDelegateReferenceValue(
        referencePointer: RawAddress,
        projection: WinRTDelegateBoxingProjection<Any>,
    ): Any? =
        withVtablePointerResult(referencePointer.asRawComPtr(), 6) { hr, owned ->
            if (hr < 0) throwOwnedInterfaceResultFailure(hr, owned, "IReference.Value")
            projection.fromAbi(owned)
        }
}
