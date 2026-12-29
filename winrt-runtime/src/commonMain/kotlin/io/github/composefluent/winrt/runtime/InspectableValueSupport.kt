package io.github.composefluent.winrt.runtime

import kotlin.reflect.KClass

internal fun createSyntheticValueCcwDefinition(
    value: Any,
    declaredReferenceArrayElementType: KClass<*>? = null,
    implementationType: KClass<*> = value::class,
): WinRTCcwDefinition? =
    ValueBoxingMetadata.valueHostDefinition(value, implementationType, declaredReferenceArrayElementType)

// These hosts share an element name, but not necessarily a default interface.
internal class PreparedReferenceArrayHost(val elementName: String) {
    val runtimeClassName = WinRTReferenceTypeNames.boxedReferenceArray(elementName)

    @kotlin.concurrent.Volatile
    var reference: WinRTCcwDefinition? = null
    @kotlin.concurrent.Volatile
    var property: WinRTCcwDefinition? = null
    @kotlin.concurrent.Volatile
    var explicit: WinRTCcwDefinition? = null
}

internal fun syntheticValueHostDefinition(
    kind: ValueHostShapeKind,
    iid: Guid?,
    propertyType: PropertyType?,
    runtimeClassName: String?,
    defaultInterfaceId: Guid = if (propertyType != null) IID.IPropertyValue else requireNotNull(iid),
): WinRTCcwDefinition {
    val shape = ValueHostShapeKey(
        kind = kind,
        defaultInterfaceId = defaultInterfaceId,
        valueInterfaceId = iid,
        propertyType = propertyType,
        runtimeClassName = runtimeClassName,
        includePropertyValueInterface = propertyType != null,
    )
    return cachedValueHostDefinition(shape) {
        buildList {
            shape.propertyType?.let { add(createHostPropertyValueInterfaceDefinition(it)) }
            shape.valueInterfaceId?.let { iid ->
                add(if (shape.kind == ValueHostShapeKind.REFERENCE_ARRAY) {
                    ValueBoxingInterop.createHostReferenceArrayInterfaceDefinition(iid)
                } else {
                    ValueBoxingInterop.createHostReferenceInterfaceDefinition(iid)
                })
            }
        }
    }
}

internal fun createSyntheticInspectableCcwDefinition(
    value: Any,
    declaredReferenceArrayElementType: KClass<*>? = null,
    registration: CcwRegistrationResolution,
): WinRTCcwDefinition? =
    createSyntheticValueCcwDefinition(value, declaredReferenceArrayElementType, registration.implementationType)
        ?: registration.unregisteredInterfaceLayoutFor(value)

/** CsWinRT GetInterfaceTableEntries includes projected interfaces alongside authored ones.
 * Keep interface adaptation separate from value boxing so notification registrations
 * cannot suppress IEnumerable/IBindableIterable on the same managed object. */
internal fun syntheticInterfaceDefinitions(value: Any): List<WinRTInspectableInterfaceDefinition> {
    val iterable = value is Iterable<*>
    val indexed = value is MutableList<*>
    val closeable = value is AutoCloseable
    val interfaceCount = (if (iterable) 1 else 0) +
        (if (indexed) 1 else 0) + (if (closeable) 1 else 0)
    if (interfaceCount == 0) return emptyList()
    return buildList(interfaceCount) {
        // CsWinRT Projections/Bindable.net5.cs exposes IEnumerable as IBindableIterable
        // even when the caller's declared ABI type is only IInspectable (ItemsSource).
        if (iterable) add(bindableIterableDefinition())
        // IList and its notification interfaces must share the original CCW. WinUI's
        // ItemsSourceView snapshots an iterable that has no indexed vector interface.
        if (indexed) add(bindableVectorDefinition())
        if (closeable) add(ClosableCcw.definition)
    }
}

internal fun syntheticInterfaceCcwDefinition(
    interfaces: List<WinRTInspectableInterfaceDefinition>,
    runtimeClassName: String?,
): WinRTCcwDefinition =
    WinRTCcwDefinition(
        interfaceDefinitions = interfaces,
        defaultInterfaceId = interfaces.first().interfaceId,
        runtimeClassName = runtimeClassName,
    )

internal fun defaultInspectableRuntimeClassNameFor(value: Any): String? {
    WinRTValueBoxing.boxedRuntimeClassNameForValue(value)?.let { return it }
    if (value is AutoCloseable) {
        return TypeNameSupport.getNameForType(AutoCloseable::class).takeIf(String::isNotBlank)
    }
    val lookupName =
        TypeNameSupport.getNameForType(
            value::class,
            setOf(TypeNameGenerationFlag.ForGetRuntimeClassName),
        )
    return lookupName.takeIf(String::isNotBlank)
}

private object ClosableCcw {
    val definition = WinRTInspectableInterfaceDefinition(
        interfaceId = IID.IDisposable,
        methods = listOf(
            WinRTInspectableMethodDefinition(
                signature = ComMethodSignature.of(),
                abiEntryPoint = winRTProjectionInboundEntryPoint(::invokeClosableClose),
            ),
        ),
    )
}

// IClosable::Close has one receiver and no ABI arguments or result. Compile the
// same typed entry stub used by generated interfaces for this built-in mapping.
@WinRTProjectionInboundCallSite(returnAbiType = "kotlin.Unit")
private fun invokeClosableClose(target: AutoCloseable) {
    target.close()
    TODO("Lowered while compiling the WinRT inbound CallSite")
}

internal fun tryProjectInspectableValue(
    inspectable: IInspectableReference,
    runtimeClassName: String? = inspectable.tryGetRuntimeClassName(),
    runtimeClassProjectionAttempted: Boolean = false,
): Any? {
    if (!runtimeClassName.isNullOrBlank()) {
        // CsWinRT's MarshalInspectable<object> only attempts value unboxing when the
        // runtime class name identifies a boxed WinRT value.  A generic inspectable
        // such as IKeyValuePair<String, Object> must stay an RCW.  The exact closed
        // projection plan is cached by runtime class name; only an unknown boxed name
        // reaches the compatibility QI ladder below.
        if (!WinRTValueBoxing.isBoxedRuntimeClassName(runtimeClassName)) {
            return null
        }

        if (!runtimeClassProjectionAttempted) {
            WinRTValueBoxing.tryProjectInspectableForRuntimeClassName(inspectable, runtimeClassName)?.let { return it }
        }
    }

    return projectUnknownInspectableValue(inspectable)
}

@RetainNativeEntry @NoNativeInline
private fun projectUnknownInspectableValue(inspectable: IInspectableReference): Any? {
    WinRTPropertyValueProjection.tryFromBorrowedAbi(inspectable.pointer.asRawAddress())?.let { return it }
    WinRTValueBoxing.tryProjectInspectableReference(inspectable)?.let { return it }
    WinRTValueBoxing.tryProjectInspectableReferenceArray(inspectable)?.let { return it }
    return null
}

internal fun tryProjectBorrowedInspectableValue(pointer: RawAddress): Any? {
    val inspectable = try {
        acquireBorrowedInspectableReference(pointer)
    } catch (_: Throwable) {
        return null
    }
    return inspectable?.use { tryProjectInspectableValue(it) }
}
