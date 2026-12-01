package io.github.composefluent.winrt.runtime

import kotlin.reflect.KClass

internal enum class ValueHostShapeKind {
    REFERENCE,
    REFERENCE_ARRAY,
    PROPERTY_VALUE,
}

internal data class ValueHostShapeKey(
    val kind: ValueHostShapeKind,
    val defaultInterfaceId: Guid,
    val valueInterfaceId: Guid? = null,
    val propertyType: PropertyType? = null,
    val runtimeClassName: String? = null,
    val includePropertyValueInterface: Boolean = true,
    val payloadWidth: Int = 0,
    val hasPropertyPayload: Boolean = false,
)

private val valueHostShapeCache = ConcurrentCacheMap<ValueHostShapeKey, WinRTCcwDefinition>()

private class CachedReferenceHostDefinition(
    val metadata: WinRTValueTypeMetadata,
    val registeredType: WinRTTypeId<*>?,
    val definition: WinRTCcwDefinition,
    val payloadWriter: WinRTValueAdapter<*>?,
)

private val referenceHostDefinitions = ConcurrentCacheMap<Guid, CachedReferenceHostDefinition>()
private val referenceMarshalerHostDefinitions = ConcurrentCacheMap<Guid, CachedReferenceHostDefinition>()

/**
 * A generated closed IReference<T> input owns this factory as module metadata.
 * C++/WinRT reference<T> knows its box layout statically. Retain Kotlin registry
 * replacement, but resolve its IID/type/descriptor maps only after a change.
 */
class WinRTReferenceArgumentFactory<T : Any> @PublishedApi internal constructor(
    private val interfaceId: Guid,
    private val declaredType: KClass<T>,
) {
    @kotlin.concurrent.Volatile
    private var prepared: PreparedReferenceArgument? = null

    fun create(value: T?): WinRTReferenceProjection.StructArgument {
        if (value == null) return WinRTReferenceProjection.StructArgument(null)
        val descriptorGeneration = ValueBoxingMetadata.referenceArgumentGeneration
        val typeGeneration = WinRTTypeRegistry.referenceArgumentGeneration
        val cached = prepared
        val host = if (cached != null && cached.descriptorGeneration === descriptorGeneration &&
            cached.typeGeneration === typeGeneration
        ) {
            createValueHost(value, cached.entry.definition, payloadWriter = cached.entry.payloadWriter)
        } else {
            createAndPrepare(value, descriptorGeneration, typeGeneration)
        }
        return WinRTReferenceProjection.StructArgument(host)
    }

    private fun createAndPrepare(
        value: T,
        descriptorGeneration: Any,
        typeGeneration: Any,
    ): WinRTInspectableComObject {
        val host = createReferenceMarshalerHost(
            interfaceId, value, includePropertyValueInterface = true, declaredType = declaredType,
        )
        return ComWrappersSupport.withProjectionFailureCleanup(host) {
            val entry = referenceHostDefinitions[interfaceId]
            // Any is value-dependent (including arrays), rather than a closed value carrier.
            // The existing classifier remains the authority for all other descriptors.
            if (declaredType != Any::class && entry != null &&
                entry.metadata === ValueBoxingMetadata.invariantReferenceHostMetadata(interfaceId, value, declaredType) &&
                entry.registeredType === entry.metadata.projectedClass.registeredWinRTType() &&
                descriptorGeneration === ValueBoxingMetadata.referenceArgumentGeneration &&
                typeGeneration === WinRTTypeRegistry.referenceArgumentGeneration
            ) {
                prepared = PreparedReferenceArgument(descriptorGeneration, typeGeneration, entry)
            }
            host
        }
    }
}

private class PreparedReferenceArgument(
    val descriptorGeneration: Any,
    val typeGeneration: Any,
    val entry: CachedReferenceHostDefinition,
)

// The factory supplies privately owned, fixed interface lists. createValueHost can reuse
// their augmented vtables until the runtime configuration or registry generation changes.
internal fun cachedValueHostDefinition(
    key: ValueHostShapeKey,
    interfaceDefinitions: () -> List<WinRTInspectableInterfaceDefinition>,
): WinRTCcwDefinition =
    valueHostShapeCache.computeIfAbsent(key) {
        WinRTCcwDefinition(
            interfaceDefinitions = interfaceDefinitions(),
            defaultInterfaceId = key.defaultInterfaceId,
            runtimeClassName = key.runtimeClassName,
        )
    }

internal fun createValueHost(
    value: Any,
    baseDefinition: WinRTCcwDefinition,
    augmentRuntimeInterfaces: Boolean = true,
    payloadWriter: WinRTValueAdapter<*>? = null,
    initialNativeReference: Boolean = false,
): WinRTInspectableComObject {
    // Boxed value CCWs mirror CsWinRT's BoxedValueIReferenceImpl<T> for their closed
    // value interfaces, while retaining the standard CCW suffix exposed by
    // ComWrappersSupport (IStringable, IMarshal, tracker, and friends). The definition
    // is shape-cached, so those interfaces and their vtables are built once per closed
    // metadata shape rather than once per boxed value instance.
    val definition = if (augmentRuntimeInterfaces) {
        InteropRuntimeHooks.augmentFixedInterfaceDefinition(baseDefinition)
    } else {
        baseDefinition
    }
    val host = WinRTInspectableComObject(
        interfaceDefinitions = definition.interfaceDefinitions,
        hiddenInterfaceDefinitions = definition.hiddenInterfaceDefinitions,
        defaultInterfaceId = definition.defaultInterfaceId,
        runtimeClassName = definition.runtimeClassName,
        managedValue = value,
        shapeCacheKey = definition,
        reserveNumericPayload = payloadWriter != null,
        initialNativeReference = initialNativeReference,
    )
    if (payloadWriter != null) {
        try {
            // The selected writer has immutable, ownership-free ABI bytes. Write them
            // once, before publication; IPropertyValue and lifetime still use the same CCW.
            payloadWriter.writeValue(value, host.numericPayloadAddress())
        } catch (error: Throwable) {
            if (initialNativeReference) host.releaseKnownLocalReference() else host.close()
            throw error
        }
    }
    return host
}

internal fun createReferenceHost(
    interfaceId: Guid,
    value: Any,
): ManagedReferenceHost {
    return createReferenceHost(
        interfaceId = interfaceId,
        value = value,
        includePropertyValueInterface = true,
        augmentRuntimeInterfaces = true,
    )
}

/**
 * Creates the short-lived host used by an outbound IReference marshaler.
 *
 * Dependency-property callers request the complete boxed-value interface table because WinUI
 * queries IPropertyValue while validating the value. Ordinary closed-reference calls use the
 * narrower reference shape selected below.
 */
internal fun createReferenceMarshalerHost(
    interfaceId: Guid,
    value: Any,
    includePropertyValueInterface: Boolean = false,
    declaredType: KClass<*>? = null,
): WinRTInspectableComObject {
    // Ordinary IReference<T> calls only need the closed reference interface.  A
    // dependency-property setter opts into the complete boxed-value shape because
    // WinUI validates that argument through IPropertyValue before consuming it.
    return createReferenceHost(
        interfaceId = interfaceId,
        value = value,
        includePropertyValueInterface = includePropertyValueInterface,
        augmentRuntimeInterfaces = includePropertyValueInterface,
        declaredType = declaredType,
    )
}

private fun createReferenceHost(
    interfaceId: Guid,
    value: Any,
    includePropertyValueInterface: Boolean,
    augmentRuntimeInterfaces: Boolean,
    declaredType: KClass<*>? = null,
): WinRTInspectableComObject {
    // Cache each closed-value base shape independently. The common CCW augmentation owner
    // still selects standard interfaces for the current configuration; each value owns its host.
    val metadata = ValueBoxingMetadata.invariantReferenceHostMetadata(interfaceId, value, declaredType)
    val definitions = if (includePropertyValueInterface) {
        referenceHostDefinitions
    } else {
        referenceMarshalerHostDefinitions
    }
    val registeredType = metadata?.projectedClass?.registeredWinRTType()
    if (metadata != null) {
        definitions[interfaceId]?.let { cached ->
            if (cached.metadata === metadata && cached.registeredType === registeredType) {
                return createValueHost(value, cached.definition, augmentRuntimeInterfaces, cached.payloadWriter)
            }
        }
    }
    val immutable = if (metadata == null) null else ValueBoxingInterop.immutablePayloadAdapter(interfaceId, metadata)
    val entry = if (immutable == null) RawAddress.Null else platformNumericReferenceEntry(immutable.abiLayout.byteSize.toInt())
    val payloadWriter = if (PlatformAbi.isNull(entry)) null else immutable
    val propertyType =
        WinRTValueBoxing.propertyTypeForReferenceInterface(interfaceId)
            ?: if (WinRTValueBoxing.isPropertyValueCompatible(value)) {
                WinRTValueBoxing.propertyTypeOf(value)
            } else {
                null
            }
    // Only share immutable bits when both closed interfaces use exactly the same ABI writer.
    val propertyEntry = if (includePropertyValueInterface && payloadWriter != null && propertyType != null &&
        ValueBoxingInterop.exactNumericPropertyWriter(propertyType, value) === payloadWriter
    ) entry else RawAddress.Null
    val runtimeClassName =
        WinRTValueBoxing.boxedRuntimeClassNameForReferenceInterface(interfaceId)
            ?: WinRTValueBoxing.boxedRuntimeClassNameForValue(value)
    val definition = cachedValueHostDefinition(
        key = ValueHostShapeKey(
            kind = ValueHostShapeKind.REFERENCE,
            payloadWidth = payloadWriter?.abiLayout?.byteSize?.toInt() ?: 0,
            hasPropertyPayload = !PlatformAbi.isNull(propertyEntry),
            defaultInterfaceId = interfaceId,
            valueInterfaceId = interfaceId,
            propertyType = propertyType,
            runtimeClassName = runtimeClassName,
            includePropertyValueInterface = includePropertyValueInterface,
        ),
    ) {
        buildList {
            if (includePropertyValueInterface) {
                propertyType?.let { add(createHostPropertyValueInterfaceDefinition(it, propertyEntry)) }
            }
            add(ValueBoxingInterop.createHostReferenceInterfaceDefinition(interfaceId, entry))
        }
    }
    // Registration replaces these immutable records. Recheck the observed records before
    // publishing; a later replacement makes the next lookup miss the old entry.
    if (metadata != null &&
        metadata === ValueBoxingMetadata.invariantReferenceHostMetadata(interfaceId, value) &&
        registeredType === metadata.projectedClass.registeredWinRTType()
    ) {
        definitions[interfaceId] = CachedReferenceHostDefinition(metadata, registeredType, definition, payloadWriter)
    }
    return createValueHost(value, definition, augmentRuntimeInterfaces, payloadWriter)
}

internal fun createReferenceArrayHost(
    interfaceId: Guid,
    value: Any,
): ManagedReferenceHost {
    return createReferenceArrayHost(
        interfaceId = interfaceId,
        value = value,
        includePropertyValueInterface = true,
        augmentRuntimeInterfaces = true,
    )
}

internal fun createReferenceArrayMarshalerHost(
    interfaceId: Guid,
    value: Any,
): WinRTInspectableComObject =
    createReferenceArrayHost(
        interfaceId = interfaceId,
        value = value,
        // CsWinRT adds IPropertyValue to IReferenceArray<T> CCWs as well.  Keep the outbound
        // marshaler shape identical so WinUI collection/dependency-property validation can QI
        // the boxed value before consuming the pointer.
        includePropertyValueInterface = true,
        augmentRuntimeInterfaces = true,
    )

private fun createReferenceArrayHost(
    interfaceId: Guid,
    value: Any,
    includePropertyValueInterface: Boolean,
    augmentRuntimeInterfaces: Boolean,
): WinRTInspectableComObject {
    val propertyType = WinRTValueBoxing.propertyTypeForReferenceArrayInterface(interfaceId)
    val definition = cachedValueHostDefinition(
        key = ValueHostShapeKey(
            kind = ValueHostShapeKind.REFERENCE_ARRAY,
            defaultInterfaceId = interfaceId,
            valueInterfaceId = interfaceId,
            propertyType = propertyType,
            runtimeClassName = WinRTValueBoxing.boxedRuntimeClassNameForReferenceArrayInterface(interfaceId),
            includePropertyValueInterface = includePropertyValueInterface,
        ),
    ) {
        buildList {
            if (includePropertyValueInterface) {
                propertyType?.let { add(createHostPropertyValueInterfaceDefinition(it)) }
            }
            add(ValueBoxingInterop.createHostReferenceArrayInterfaceDefinition(interfaceId))
        }
    }
    return createValueHost(value, definition, augmentRuntimeInterfaces = augmentRuntimeInterfaces)
}
