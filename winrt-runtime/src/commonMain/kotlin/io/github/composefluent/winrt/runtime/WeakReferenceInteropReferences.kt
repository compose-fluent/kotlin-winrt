package io.github.composefluent.winrt.runtime

internal object WeakReferenceSourceVftblSlots {
    const val GetWeakReference: Int = 3
}

/**
 * Shared ABI-facing weak-reference wrappers corresponding to the COM reference flow in
 * `.cswinrt/src/WinRT.Runtime/WeakReference.netstandard2.0.cs`.
 *
 * Managed weak-reference storage and object re-projection stay behind platform seams; the
 * raw `IWeakReferenceSource` / `IWeakReference` call shapes themselves are target-agnostic.
 */
internal fun ComObjectReference.tryGetWeakReference(): WeakReferenceReference? =
    tryGetWeakReference(::WeakReferenceReference)

internal inline fun <T : WeakReferenceReference> ComObjectReference.tryGetWeakReference(create: (ComPtr) -> T): T? {
    val pointer = readWeakReferencePointer()
    return if (PlatformAbi.isNull(pointer)) null else
        createReferenceForOwnedInterfaceResult(pointer, IID.IWeakReference, createReference = create)
}

// CsWinRT's IWeakReferenceSourceMethods.GetWeakReference projects the owned out pointer
// through MarshalInterface<IWeakReference>.FromAbi and the existing RCW identity cache.
// IWeakReference is IUnknown-based; this must not use the untyped IInspectable path.
private val projectedWeakReferenceType = WinRTTypeHandle(
    projectedTypeName = "WinRT.Interop.IWeakReference",
    interfaceId = IID.IWeakReference,
)

internal fun ComObjectReference.tryGetProjectedWeakReference(): IWinRTObject? =
    ComWrappersSupport.createRcwForOwnedComObject<IWinRTObject>(
        pointer = readWeakReferencePointer(),
        staticallyDeterminedType = projectedWeakReferenceType,
        factory = { reference, type -> SingleInterfaceOptimizedObject(type, reference) },
    )

private fun ComObjectReference.readWeakReferencePointer(): RawAddress =
    readQueriedOwnedInterfaceGetter(IID.IWeakReferenceSource, WeakReferenceSourceVftblSlots.GetWeakReference,
        "IWeakReferenceSource.GetWeakReference") { RawAddress.Null }

internal inline fun <T> IWinRTObject.withResolvedProjectedWeakReference(
    interfaceId: Guid,
    consumeOwned: (RawAddress) -> T,
): T =
    try {
        // A cached RCW may hold another primary interface. Retrieve its IWeakReference
        // reference before calling slot 3, as CsWinRT's typed interface method does.
        val weak = getObjectReferenceForType(projectedWeakReferenceType)
        weak.withResolvedWeakReference(interfaceId, weak.beginResolveCall(), consumeOwned)
    } finally {
        // Keep the shared RCW reachable through the ABI call, including cache reentrancy.
        winRTKeepAlive(this)
    }

internal open class WeakReferenceReference internal constructor(
    comPtr: ComPtr,
) : IUnknownReference(comPtr) {
    constructor(
        pointer: RawAddress,
        interfaceId: Guid = IID.IWeakReference,
    ) : this(ComPtr.create(pointer.asRawComPtr(), interfaceId))

    fun resolve(interfaceId: Guid): IUnknownReference? = resolve(interfaceId, beginResolveCall())

    fun resolve(interfaceId: Guid, lease: RawComObjectReferenceSupport?): IUnknownReference? =
        withResolvedWeakReference(interfaceId, lease) { pointer ->
            if (PlatformAbi.isNull(pointer)) null else {
                createReferenceForOwnedInterfaceResult(pointer, interfaceId) { IUnknownReference(it) }
            }
        }

    fun isTargetAlive(): Boolean = isTargetAlive(beginResolveCall())

    // No RCW or apartment context is needed to consume the probe's owned IUnknown.
    fun isTargetAlive(lease: RawComObjectReferenceSupport?): Boolean =
        withResolvedWeakReference(IID.IUnknown, lease) { pointer ->
            if (PlatformAbi.isNull(pointer)) false else {
                disposeComAbi(pointer)
                true
            }
        }
}

// consumeOwned must consume the successful owned output, including on exceptional paths.
internal inline fun <T> ComObjectReference.withResolvedWeakReference(
    interfaceId: Guid,
    lease: RawComObjectReferenceSupport?,
    consumeOwned: (RawAddress) -> T,
): T =
    try {
        consumeOwned(resolveReservedOwnedInterface(interfaceId, "IWeakReference.Resolve", lease))
    } finally {
        // This reference owns the COM pointer even when the shared RCW has another primary type.
        winRTKeepAlive(this)
    }
