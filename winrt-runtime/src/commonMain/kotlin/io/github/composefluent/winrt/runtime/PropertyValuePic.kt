package io.github.composefluent.winrt.runtime

// Getter slots read an owned result. -1 consumes an existing owned result.
// For these reads a positive code consumes ownership, zero returns it, and
// failure leaves the raw pointer in word zero for cleanup after translation.
// -2/-4 publish canonical/reference tables. -3 classifies a borrowed table
// as heap (0), WinTypes (1) or another loaded image (2).
// -5 consumes like -1 but stops before the IUnknown fallback.
internal expect fun propertyRead(receiver: RawAddress, slot: Int, kind: Int, storage: RawAddress): Int

// JVM can use the ordinary owned getter until its first table publication.
// Native checks the shared C table directly inside the getter.
internal expect fun markPropertyTablePublished()

// -6 pins the module of an exact primary reference before publishing its table.
@RetainNativeEntry @NoNativeInline
internal fun learnPropertyTable(pointer: RawAddress, identity: Long, referenceCode: Int = 0) {
    acquireNativeStructScratchFrame(16, 8).use { frame ->
        val source = propertyRead(pointer, -3, 0, frame.pointer)
        if (source == 0) return
        if (source == 2) {
            // Compact Kotlin boxes share a PE table across unrelated payload layouts.
            if (PlatformValueBox.available && PlatformAbi.readInt64(pointer) == PlatformValueBox.table(0)) return
            if (referenceCode !in 1..12 && referenceCode !in 1025..1036) return
            val iid = propertyReferenceIid(referenceCode) ?: return
            WinRTValueBoxing.withQueriedInterface(pointer, iid) { reference ->
                if (reference == pointer) {
                    propertyRead(pointer, -6, referenceCode, frame.pointer)
                    markPropertyTablePublished()
                }
            }
            return
        }
        WinRTValueBoxing.withQueriedInterface(pointer, IID.IPropertyValue) { property ->
            if (property.value != identity || queryComIdentityKey(property) != property.value) return@withQueriedInterface
            if (ComVtableInvoker.invokeArgs(property.asRawComPtr(), 6, frame.pointer) < 0) return@withQueriedInterface
            val code = frame.readInt32Carrier()
            if (code !in 1..12 && code !in 1025..1036) return@withQueriedInterface
            propertyRead(property, -2, code, frame.pointer)
            markPropertyTablePublished()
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

internal expect inline fun tryConsumeSystemProperty(pointer: RawAddress, hit: (Any?) -> Nothing)

@PublishedApi
internal expect fun readOwnedInspectable(receiver: ComObjectReference, slot: Int): Any?

@PublishedApi
internal expect fun readOwnedInspectable(receiver: WinRTObjectBase<*>, slot: Int): Any?

// Only the two generated receiver types enter this path. Finish the lease before
// decoding a result that may reenter COM. Roll back even when ending the call fails.
internal inline fun Any.readPropertyAddress(
    discard: (RawAddress, Throwable) -> Nothing,
    crossinline read: (RawComPtr) -> RawAddress,
): RawAddress {
    if (this is ComObjectReference) return readLeasedAddress(beginCallWithState(), discard, read)
    this as WinRTObjectBase<*>
    if (embeddedPointerBits == 0L) {
        val external = nativeObject
        return external.readLeasedAddress(external.beginCallWithState(), discard, read)
    }
    beginFusedEmbeddedCall()
    val result = try {
        read(RawComPtr(embeddedPointerBits))
    } catch (failure: Throwable) {
        ComWrappersSupport.rethrowAfterProjectionCleanup(failure) { endObjectCallWithState(null) }
    }
    try {
        endObjectCallWithState(null)
    } catch (failure: Throwable) {
        discard(result, failure)
    }
    return result
}

@PublishedApi
internal fun winRTReadOwnedInterfaceGetter(receiver: WinRTObjectBase<*>, slot: Int): RawAddress {
    val bits = receiver.embeddedPointerBits
    if (bits == 0L) return readOwnedInterfaceGetterSlow(receiver, slot)
    receiver.beginFusedEmbeddedCall()
    val pointer = readEmbeddedInterfacePointer(receiver, bits, slot)
    if (!receiver.tryEndFusedEmbeddedCall()) finishNestedInterfaceGetter(receiver, pointer)
    winRTKeepAlive(receiver)
    return pointer
}

// The JVM downcall itself can throw. Native returns every COM failure as an HRESULT.
internal expect inline fun readEmbeddedInterfacePointer(receiver: WinRTObjectBase<*>, bits: Long, slot: Int): RawAddress

@NoNativeInline
internal fun finishFailedGetter(receiver: WinRTObjectBase<*>, failure: Throwable): Nothing =
    ComWrappersSupport.rethrowAfterProjectionCleanup(failure) {
        receiver.endFusedEmbeddedCall()
        winRTKeepAlive(receiver)
    }

@NoNativeInline
private fun readOwnedInterfaceGetterSlow(receiver: WinRTObjectBase<*>, slot: Int): RawAddress =
    winRTReadOwnedInterfaceGetter(receiver.nativeObject, slot)

@RetainNativeEntry @NoNativeInline
internal fun finishNestedInterfaceGetter(receiver: WinRTObjectBase<*>, pointer: RawAddress) {
    try {
        receiver.endFusedEmbeddedCall()
    } catch (failure: Throwable) {
        discardOwnedInterfaceGetter(pointer, failure)
    } finally {
        winRTKeepAlive(receiver)
    }
}

@NoNativeInline
private fun discardOwnedInterfaceGetter(pointer: RawAddress, failure: Throwable): Nothing {
    if (pointer.value != 0L) ComWrappersSupport.failOwnedProjection(pointer, failure)
    throw failure
}

@PublishedApi
internal expect fun readOwnedInspectableAsInt32(receiver: IWinRTObject, slot: Int): Int

@PublishedApi
internal expect fun readOwnedInspectableAsInt64(receiver: IWinRTObject, slot: Int): Long

@PublishedApi
internal expect fun readOwnedInspectableAsSingle(receiver: IWinRTObject, slot: Int): Float

@PublishedApi
internal expect fun readOwnedInspectableAsDouble(receiver: IWinRTObject, slot: Int): Double

@PublishedApi
internal expect fun readOwnedInspectableAsBoolean(receiver: IWinRTObject, slot: Int): Boolean

@PublishedApi
internal expect fun readOwnedInspectableAsString(receiver: IWinRTObject, slot: Int): String

@PublishedApi
internal fun readOwnedInspectableAsArray(receiver: IWinRTObject, slot: Int): Array<*> =
    (if (receiver is WinRTObjectBase<*>) readOwnedInspectable(receiver, slot) else readOwnedInspectable(receiver.nativeObject, slot)) as Array<*>
