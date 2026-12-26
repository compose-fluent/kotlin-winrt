package io.github.composefluent.winrt.runtime

// Getter slots read an owned result. -1 consumes an existing owned result.
// For these reads a positive code consumes ownership, zero returns it, and
// failure leaves the raw pointer in word zero for cleanup after translation.
// -2/-4 publish canonical/reference tables, -3 checks module ownership (borrowed).
// -5 consumes like -1 but stops before the IUnknown fallback.
internal expect fun propertyRead(receiver: RawAddress, slot: Int, kind: Int, storage: RawAddress): Int

// Inspect the OS module before invoking any additional COM methods. In
// particular a custom IReference must see exactly its ordinary projection.
internal fun learnPropertyTable(pointer: RawAddress, identity: Long) {
    acquireNativeStructScratchFrame(16, 8).use { frame ->
        if (propertyRead(pointer, -3, 0, frame.pointer) != 1) return
        WinRTValueBoxing.withQueriedInterface(pointer, IID.IPropertyValue) { property ->
            if (property.value != identity || queryComIdentityKey(property) != property.value) return@withQueriedInterface
            if (ComVtableInvoker.invokeArgs(property.asRawComPtr(), 6, frame.pointer) < 0) return@withQueriedInterface
            val code = frame.readInt32Carrier()
            if (code !in 1..12 && code !in 1025..1036) return@withQueriedInterface
            propertyRead(property, -2, code, frame.pointer)
            if (pointer == property) return@withQueriedInterface
            val iid = propertyReferenceIid(code) ?: return@withQueriedInterface
            WinRTValueBoxing.withQueriedInterface(pointer, iid) { reference ->
                if (reference == pointer) propertyRead(pointer, -4, code, frame.pointer)
            }
        }
    }
}

internal fun propertyReferenceIid(code: Int): Guid? {
    val type = PropertyType.fromCode(code)
    return if (code > 1024) BuiltInValueTypes.arrayProperty(type)?.referenceArrayInterfaceId
    else BuiltInValueTypes.scalarProperty(type)?.nullableInterfaceId
}

private fun NativeStructScratchFrame.decodeProperty(code: Int): Any? {
    val type = PropertyType.fromCode(code)
    if (code > 1024) {
        val adapter = checkNotNull(ValueBoxingInterop.adapterForPropertyTypeArray(type))
        return adapter.consumeOwnedArray(readPointerAt(8).value.toInt(), readPointerAt(0))
    }
    if (type == PropertyType.String) {
        val handle = readPointerAt(0)
        return try { NativeStringMarshaller.fromAbi(handle) } finally { NativeStringMarshaller.disposeAbi(handle) }
    }
    return checkNotNull(ValueBoxingInterop.adapterForPropertyType(type)).readValue(pointer)
}

internal inline fun tryConsumeSystemProperty(pointer: RawAddress, hit: (Any?) -> Nothing) {
    acquireNativeStructScratchFrame(16, 8, clear = false).use { frame ->
        val code = propertyRead(pointer, -1, 0, frame.pointer)
        if (code < 0) throwOwnedInterfaceResultFailure(code, pointer, "IPropertyValue")
        if (code > 0) hit(frame.decodeProperty(code))
    }
}

private inline fun <T> readProperty(
    receiver: IWinRTObject, slot: Int, expected: Int, decode: (NativeStructScratchFrame, Int) -> T, cast: (Any?) -> T,
): T = acquireNativeStructScratchFrame(16, 8, clear = false).use { frame ->
    var code = 0
    val raw = receiver.nativeObject.readLeasedProperty(slot, expected, frame) { code = it }
    if (code > 0) decode(frame, code)
    else cast(ComWrappersSupport.projectOwnedInspectable(raw, tryUseCache = true, unwrapManaged = true))
}

private inline fun ComObjectReference.readLeasedProperty(
    slot: Int, expected: Int, frame: NativeStructScratchFrame, crossinline report: (Int) -> Unit,
): RawAddress {
    var code = 0
    try {
        return readOwnedAbiResult { active ->
            code = propertyRead(active.asRawAddress(), slot, expected, frame.pointer)
            report(code)
            if (code < 0) throwOwnedInterfaceResultFailure(code, frame.readPointerAt(0), "WinRT call")
            if (code == 0) frame.readPointerAt(0) else RawAddress.Null
        }
    } catch (failure: Throwable) {
        if (code == 12 || code > 1024) failure.attemptRelease { frame.decodeProperty(code) }
        throw failure
    }
}

@PublishedApi
internal fun readOwnedInspectableAsInt32(receiver: IWinRTObject, slot: Int): Int =
    readProperty(receiver, slot, 4, { frame, _ -> frame.readInt32Carrier() }, { it as Int })

@PublishedApi
internal fun readOwnedInspectableAsInt64(receiver: IWinRTObject, slot: Int): Long =
    readProperty(receiver, slot, 6, { frame, _ -> frame.readInt64Carrier() }, { it as Long })

@PublishedApi
internal fun readOwnedInspectableAsSingle(receiver: IWinRTObject, slot: Int): Float =
    readProperty(receiver, slot, 8, { frame, _ -> Float.fromBits(frame.readInt32Carrier()) }, { it as Float })

@PublishedApi
internal fun readOwnedInspectableAsDouble(receiver: IWinRTObject, slot: Int): Double =
    readProperty(receiver, slot, 9, { frame, _ -> Double.fromBits(frame.readInt64Carrier()) }, { it as Double })

@PublishedApi
internal fun readOwnedInspectableAsBoolean(receiver: IWinRTObject, slot: Int): Boolean =
    readProperty(receiver, slot, 11, { frame, _ -> frame.readInt8Carrier().toInt() != 0 }, { it as Boolean })

@PublishedApi
internal fun readOwnedInspectableAsString(receiver: IWinRTObject, slot: Int): String =
    readProperty(receiver, slot, 12, { frame, code -> frame.decodeProperty(code) as String }, { it as String })

@PublishedApi
internal fun readOwnedInspectableAsArray(receiver: IWinRTObject, slot: Int): Array<*> =
    readProperty(receiver, slot, 0, { frame, code -> frame.decodeProperty(code) as Array<*> }, { it as Array<*> })
