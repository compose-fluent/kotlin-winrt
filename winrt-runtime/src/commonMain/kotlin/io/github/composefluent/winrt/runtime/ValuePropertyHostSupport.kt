package io.github.composefluent.winrt.runtime

internal fun createPropertyValueHost(value: Any): WinRTInspectableComObject =
    checkNotNull(ValueBoxingMetadata.withPropertyMetadata(value, compatibleOnly = false) { type, array ->
        createPropertyValueHost(value, type, array, initialNativeReference = false)
    })

internal fun createOwnedPropertyValueHost(value: Any?): WinRTInspectableComObject? {
    if (value == null) return null
    return ValueBoxingMetadata.withPropertyMetadata(value, compatibleOnly = true) { type, array ->
        createPropertyValueHost(value, type, array, initialNativeReference = true)
    }
}

private fun createPropertyValueHost(
    value: Any,
    propertyType: PropertyType,
    array: WinRTValueTypeMetadata?,
    initialNativeReference: Boolean,
): WinRTInspectableComObject {
    if (array?.referenceArrayInterfaceId != null) {
        return createValueHost(
            value, ValueBoxingMetadata.arrayHostDefinition(array, propertyOnly = true),
            initialNativeReference = initialNativeReference,
        )
    }
    val writer = ValueBoxingInterop.exactNumericPropertyWriter(propertyType, value)
    val entry = writer?.let { platformNumericReferenceEntry(it.abiLayout.byteSize.toInt()) } ?: RawAddress.Null
    val hasPayload = !PlatformAbi.isNull(entry)
    val definition = cachedValueHostDefinition(
        key = ValueHostShapeKey(
            kind = ValueHostShapeKind.PROPERTY_VALUE,
            hasPropertyPayload = hasPayload,
            defaultInterfaceId = IID.IPropertyValue,
            propertyType = propertyType,
            runtimeClassName = ValueBoxingMetadata.boxedName(value, array),
        ),
    ) {
        listOf(createHostPropertyValueInterfaceDefinition(propertyType, entry))
    }
    return createValueHost(
        value, definition, augmentRuntimeInterfaces = true,
        payloadWriter = if (hasPayload) writer else null,
        initialNativeReference = initialNativeReference,
    )
}

internal fun createPropertyValueInterfaceDefinition(
    value: Any,
    propertyType: PropertyType = WinRTValueBoxing.propertyTypeOf(value),
): WinRTInspectableInterfaceDefinition =
    WinRTInspectableInterfaceDefinition(
        interfaceId = IID.IPropertyValue,
        methods = buildPropertyValueMethods(
            value = value,
            propertyType = propertyType,
        ),
    )

/**
 * Builds the closed delegate's IPropertyValue surface without capturing one delegate instance.
 * The value is supplied by [WinRTInspectableComObject] at dispatch time.
 */
internal fun createHostPropertyValueInterfaceDefinition(
    propertyType: PropertyType = PropertyType.OtherType,
    exactEntry: RawAddress = RawAddress.Null,
): WinRTInspectableInterfaceDefinition =
    WinRTInspectableInterfaceDefinition(
        interfaceId = IID.IPropertyValue,
        methods = buildPropertyValueMethods(
            value = null,
            propertyType = propertyType,
            exactEntry = exactEntry,
        ),
    )

private fun buildPropertyValueMethods(
    value: Any?,
    propertyType: PropertyType,
    exactEntry: RawAddress = RawAddress.Null,
): List<WinRTInspectableMethodDefinition> {
    return buildList {
        add(propertyValueScalarMethod(value) { _, resultOut ->
            PlatformAbi.writeInt32(resultOut, propertyType.code)
        })
        add(propertyValueScalarMethod(value) { target, resultOut ->
            PlatformAbi.writeInt8(resultOut, if (WinRTValueBoxing.isNumericScalar(requireNotNull(target))) 1 else 0)
        })
        PropertyType.scalarGetters.forEach { getterType ->
            add(
                if (getterType == propertyType && !PlatformAbi.isNull(exactEntry)) {
                    WinRTInspectableMethodDefinition(ComMethodSignatures.HResult_Ptr, abiEntryPoint = exactEntry)
                } else {
                    propertyValueScalarMethod(value) { managedValue, resultOut ->
                        ValueBoxingInterop.writePropertyValue(getterType, requireNotNull(managedValue), resultOut)
                    }
                },
            )
        }
        PropertyType.arrayGetters.forEach { getterType ->
            add(
                propertyValueArrayMethod(value) { managedValue, countOut, dataOut ->
                    ValueBoxingInterop.writePropertyValueArray(
                        getterType,
                        managedValue,
                        countOut,
                        dataOut,
                    )
                },
            )
        }
    }
}

// IPropertyValueImpl's ABI is fixed: scalar getters take one out pointer,
// array getters take two. Keep those words unboxed all the way to the writer.
private inline fun propertyValueScalarMethod(
    captured: Any?,
    crossinline write: (Any?, RawAddress) -> Unit,
): WinRTInspectableMethodDefinition = propertyValueMethod(
    captured, ComMethodSignature.of(ComAbiValueKind.Pointer),
    ManagedComRawWordCallback { target, out, _, _, _, _, _ ->
        if (out == 0L) KnownHResults.E_POINTER.value else {
            write(target, RawAddress(out))
            KnownHResults.S_OK.value
        }
    },
)

private inline fun propertyValueArrayMethod(
    captured: Any?,
    crossinline write: (Any, RawAddress, RawAddress) -> Unit,
): WinRTInspectableMethodDefinition = propertyValueMethod(
    captured, ComMethodSignature.of(ComAbiValueKind.Pointer, ComAbiValueKind.Pointer),
    ManagedComRawWordCallback { target, count, data, _, _, _, _ ->
        if (count == 0L || data == 0L) KnownHResults.E_POINTER.value else {
            write(requireNotNull(target), RawAddress(count), RawAddress(data))
            KnownHResults.S_OK.value
        }
    },
)

// Shared definitions take their target from the CCW. Per-instance compatibility
// definitions retain their captured value and must not advertise a weak target.
private fun propertyValueMethod(
    captured: Any?,
    signature: ComMethodSignature,
    handler: ManagedComRawWordCallback,
): WinRTInspectableMethodDefinition =
    if (captured == null) WinRTInspectableMethodDefinition(signature, handler)
    else WinRTInspectableMethodDefinition(signature, rawWordHandler = ComRawWordCallback { a, b, c, d, e, f, _ ->
        handler.invoke(captured, a, b, c, d, e, f)
    })
