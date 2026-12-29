package io.github.composefluent.winrt.runtime

@PublishedApi
internal sealed interface ManagedProjectionCall {
    val abi: RawAddress
    fun endCall(target: Any)
}

// Only plain managed owners can publish compact slots. Admission on the
// original owner also protects an in-flight call across registry retirement.
@PublishedApi
@OptIn(InternalWinRTApi::class)
internal inline fun beginManagedProjectionCall(value: Any, type: WinRTTypeHandle): ManagedProjectionCall? {
    if (value is WinRTManagedProjectionLifetimeOwner) {
        val slot = value.winRTReadManagedProjectionBinding()
        if (slot is CompactCallOwner) {
            slot.beginCall(type.interfaceId)?.let { return it }
        }
        return beginOtherOwnedCall(value, slot, type)
    }
    return beginNonOwnerManagedProjectionCall(value, type)
}

@PublishedApi
@NoNativeInline
internal fun beginNonOwnerManagedProjectionCall(value: Any, type: WinRTTypeHandle): ManagedProjectionCall? =
    tryAcquireWinRTManagedProjectionCallLease(value, type)

@PublishedApi
@NoNativeInline
internal fun tryBorrowManagedProjectionAbiCold(value: Any, type: WinRTTypeHandle): RawAddress =
    tryBorrowWinRTManagedProjectionAbi(value, type)

@PublishedApi @NoNativeInline
internal fun beginOtherOwnedCall(
    value: WinRTManagedProjectionLifetimeOwner,
    slot: Any?,
    type: WinRTTypeHandle,
): ManagedProjectionCall? {
    if (value is IWinRTObject || value is WinRTComposableObject || value is ComObjectReference ||
        value is WinRTProjectedDelegate
    ) return null
    return ComWrappersSupport.beginOwnedCall(value, slot, type.interfaceId)
}

@PublishedApi
internal fun endManagedProjectionCall(call: ManagedProjectionCall, target: Any) = call.endCall(target)

@InternalWinRTApi
sealed class WinRTProjectionMarshaler private constructor(final override val abi: RawAddress) : AutoCloseable, ManagedProjectionCall {

    final override fun endCall(target: Any) = releaseManagedCall(target)

    // Only cached calls retain a host and use the original argument on release.
    @PublishedApi
    internal open val managedCallHost: WinRTInspectableComObject? get() = null

    abstract override fun close()

    internal abstract class PlatformOwned(abi: RawAddress) : WinRTProjectionMarshaler(abi)

    private object Empty : WinRTProjectionMarshaler(RawAddress.Null) {
        override fun close() = Unit
    }

    private class CallLease(
        abi: RawAddress,
        override val managedCallHost: WinRTInspectableComObject,
    ) : WinRTProjectionMarshaler(abi) {
        override fun close() = managedCallHost.endProjectedCallLease(null)
    }

    private class Owned(abi: RawAddress, private val owner: AutoCloseable) : WinRTProjectionMarshaler(abi) {
        override fun close() = owner.close()
    }

    private class Managed(abi: RawAddress, private val host: ManagedReferenceHost) : WinRTProjectionMarshaler(abi) {
        override fun close() = host.releaseManagedReference()
    }

    private class Guarded(
        private val lease: WinRTProjectionMarshaler,
        private val value: Any,
    ) : WinRTProjectionMarshaler(lease.abi) {
        override fun close() = lease.releaseManagedCall(value)
    }

    companion object {
        internal fun empty(): WinRTProjectionMarshaler = Empty

        internal fun owned(abi: RawAddress, owner: AutoCloseable): WinRTProjectionMarshaler = Owned(abi, owner)

        internal fun borrowed(
            reference: ComObjectReference,
        ): WinRTProjectionMarshaler =
            owned(cloneComReference(reference))

        internal fun hosted(
            host: WinRTInspectableComObject,
            interfaceId: Guid,
        ): WinRTProjectionMarshaler =
            host.transferInitialReference(interfaceId) { pointer -> owned(pointer, host) }

        internal fun managed(
            abi: RawAddress,
            host: ManagedReferenceHost,
        ): WinRTProjectionMarshaler =
            Managed(abi, host)

        internal fun cachedCallLease(
            abi: RawAddress,
            host: WinRTInspectableComObject,
        ): WinRTProjectionMarshaler =
            CallLease(abi, host)

        internal fun guardedCallLease(
            lease: WinRTProjectionMarshaler,
            managedValue: Any,
        ): WinRTProjectionMarshaler =
            Guarded(lease, managedValue)

        internal fun owned(
            reference: ComObjectReference,
        ): WinRTProjectionMarshaler =
            Owned(reference.pointer.asRawAddress(), reference)

        internal fun objectMarshaler(
            marshaler: WinRTObjectMarshaler,
        ): WinRTProjectionMarshaler =
            Owned(marshaler.abi, marshaler)
    }

    @PublishedApi
    internal inline fun releaseManagedCall(knownManagedValue: Any?) {
        if (this is CompactCallLease) {
            release(knownManagedValue)
            winRTKeepAlive(knownManagedValue)
            return
        }
        val host = managedCallHost
            ?: error("WinRT projection marshaler is not a managed call lease.")
        host.endProjectedCallLease(knownManagedValue)
    }

}

// Only for a fresh, strong host with one ordinary baseline. A scoped input
// closes it once via host.close(). For an output, the caller owns the Release.
internal fun WinRTInspectableComObject.detachInitialReference(interfaceId: Guid): RawAddress =
    transferInitialReference(interfaceId) { it }

private inline fun <R> WinRTInspectableComObject.transferInitialReference(
    interfaceId: Guid,
    accept: (RawAddress) -> R,
): R = try {
    // A runtime-supplied IID can occupy another slot after augmentation.
    val pointer =
        if (interfaceId == primaryInterfaceId) initialPrimaryReference() else borrowCachedInterfacePointer(interfaceId)
    accept(pointer)
} catch (failure: Throwable) {
    ComWrappersSupport.rethrowAfterProjectionCleanup(failure) { close() }
}

/** Transfers one native reference to an ABI output, like CsWinRT ObjectReferenceValue.GetThisPtr. */
internal inline fun acquireProjectedAbiOr(
    value: Any,
    typeHandle: WinRTTypeHandle,
    create: () -> RawAddress,
): RawAddress = acquireProjectedAbiOr(value, typeHandle.interfaceId, { typeHandle }, create)

internal inline fun acquireProjectedAbiOr(
    value: Any,
    interfaceId: Guid,
    projectedType: () -> WinRTTypeHandle,
    create: () -> RawAddress,
): RawAddress {
    val reference = WinRTBorrowedReferenceSupport.tryGetReference(value, interfaceId, projectedType) ?: return create()
    return reference.acquireOwnedPointer().asRawAddress()
}

internal fun borrowedProjectionMarshaler(
    value: Any,
    typeHandle: WinRTTypeHandle,
): WinRTProjectionMarshaler? =
    projectedInterfaceReference(value, typeHandle)?.let(::marshalBorrowedProjectionReference)

@PublishedApi @NoNativeInline
internal fun projectedInterfaceReference(value: Any, typeHandle: WinRTTypeHandle): ComObjectReference? =
    WinRTBorrowedReferenceSupport.tryGetReference(value, typeHandle)

/**
 * Null means [reference] has acquired a call lease. The compiler saves that reference before
 * resolving its address and ends the lease in the same finally block as the ABI invocation.
 * C++/WinRT passes an interface input by const reference. Other ownership modes preserve their
 * own cleanup obligations, including the managed CCW when there is no native reference.
 */
@PublishedApi @NoNativeInline
internal fun prepareProjectedInterfaceCall(
    value: Any,
    typeHandle: WinRTTypeHandle,
    reference: ComObjectReference?,
): WinRTProjectionMarshaler? {
    if (reference == null) return managedProjectionMarshaler(value, typeHandle, callScoped = true)
    if (!reference.canFinalizeOwnedPointer) return marshalBorrowedProjectionReference(reference)
    reference.beginCall()
    return null
}

@InternalWinRTApi
fun winRTProjectionMarshaler(
    value: Any?,
    projectedTypeName: String,
    interfaceId: Guid,
): WinRTProjectionMarshaler =
    winRTProjectionMarshaler(value, WinRTTypeHandle(projectedTypeName, interfaceId))

@InternalWinRTApi
fun winRTProjectionMarshaler(
    value: Any?,
    typeHandle: WinRTTypeHandle,
): WinRTProjectionMarshaler = projectionMarshaler(value, typeHandle, callScoped = false)

/**
 * Compiler-scoped interface input, following CsWinRT WindowsRuntimeInterfaceMarshaller<T>.
 * The caller retains [value] through the ABI call and must use
 * [releaseWinRTProjectionCallMarshaler] in its finally block. A managed CCW can therefore
 * return its cached lease without allocating a second object to retain the same input.
 */
@InternalWinRTApi
fun winRTProjectionCallMarshaler(
    value: Any?,
    typeHandle: WinRTTypeHandle,
): WinRTProjectionMarshaler = projectionMarshaler(value, typeHandle, callScoped = true)

private fun projectionMarshaler(
    value: Any?,
    typeHandle: WinRTTypeHandle,
    callScoped: Boolean,
): WinRTProjectionMarshaler {
    if (value == null) {
        return WinRTProjectionMarshaler.empty()
    }
    borrowedProjectionMarshaler(value, typeHandle)?.let { return it }
    if (callScoped) tryAcquireWinRTManagedProjectionCallLease(value, typeHandle)?.let { return it }
    return managedProjectionMarshaler(value, typeHandle, callScoped)
}

private fun managedProjectionMarshaler(
    value: Any,
    typeHandle: WinRTTypeHandle,
    callScoped: Boolean,
): WinRTProjectionMarshaler = ComWrappersSupport.createCCWForObjectForMarshaling(
    value,
    typeHandle.interfaceId,
    declaredReferenceArrayElementType = null,
    callScoped = callScoped,
)

/** Releases a compiler-scoped input while its original managed value is still reachable. */
@InternalWinRTApi
public inline fun releaseWinRTProjectionCallMarshaler(
    marshaler: WinRTProjectionMarshaler,
    value: Any?,
) {
    if (marshaler is CompactCallLease) {
        marshaler.release(value)
        winRTKeepAlive(value)
        return
    }
    val host = marshaler.managedCallHost
    if (host != null) host.endProjectedCallLease(value) else {
        marshaler.close()
        winRTKeepAlive(value)
    }
}

@InternalWinRTApi
fun acquireBorrowedInterfaceReference(
    pointer: RawAddress,
    interfaceId: Guid,
): IUnknownReference? {
    if (PlatformAbi.isNull(pointer)) return null
    return IUnknownReference(
        retainBorrowedComPointer(pointer.asRawComPtr()),
        interfaceId,
    )
}

@PublishedApi
internal fun acquireBorrowedInterfaceReference(
    pointer: RawAddress,
    interfaceIdLowBits: Long,
    interfaceIdHighBits: Long,
): IUnknownReference? {
    if (PlatformAbi.isNull(pointer)) return null
    return IUnknownReference(
        ComPtr.create(
            raw = retainBorrowedComPointer(pointer.asRawComPtr()),
            interfaceIdLowBits = interfaceIdLowBits,
            interfaceIdHighBits = interfaceIdHighBits,
        ),
    )
}

@InternalWinRTApi
fun acquireBorrowedInspectableReference(pointer: RawAddress): IInspectableReference? {
    if (PlatformAbi.isNull(pointer)) return null
    val result = tryQueryOwnedInterface(pointer, IID.IInspectable)
    if (PlatformAbi.isNull(result)) return null
    return createReferenceForOwnedInterfaceResult(result, IID.IInspectable, createReference = ::InspectableReference)
}

@InternalWinRTApi
public inline fun winRTManagedProjectionMarshalerOrNull(
    value: Any?,
    typeHandle: WinRTTypeHandle,
): WinRTProjectionMarshaler? =
    if (value == null || (value as? IWinRTObject)?.hasUnwrappableNativeObject == true) {
        null
    } else {
        ComWrappersSupport.createCCWForObjectForMarshaling(value, typeHandle.interfaceId)
    }

/**
 * Acquires the cached common-runtime scope used by compiler-expanded projected-interface calls.
 * Composable objects keep their existing raw outer-ABI path; native wrappers and cold CCWs return
 * null so the caller can use the normal projection marshaler.
 */
@InternalWinRTApi
public inline fun tryAcquireWinRTManagedProjectionCallLease(
    value: Any?,
    typeHandle: WinRTTypeHandle,
): WinRTProjectionMarshaler? {
    if (value == null) return null

    // Derived composable wrappers carry the native base identity in their
    // composable reference.  A managed CCW lease would expose the outer host
    // instead, which is only valid for authored override interfaces.
    if (value is WinRTComposableObject) return null

    if (value is WinRTManagedProjectionLifetimeOwner) return ComWrappersSupport.tryAcquireCachedCCWCallLease(value, typeHandle.interfaceId)
    val stateOwner = value as? WinRTManagedProjectionStateAccess
    if (stateOwner != null) {
        stateOwner.winRTManagedProjectionState()?.let { state ->
            return state.tryAcquireCallLease(value, typeHandle.interfaceId)
        }
    }

    return tryAcquireWinRTManagedProjectionCallLease(value, null, typeHandle)
}

/** Uses statically dispatched projected-interface state without classifying [knownManagedValue]. */
@InternalWinRTApi
public inline fun tryAcquireWinRTManagedProjectionCallLease(
    knownManagedValue: Any,
    managedState: WinRTManagedProjectionState?,
    typeHandle: WinRTTypeHandle,
): WinRTProjectionMarshaler? {
    if (knownManagedValue is WinRTComposableObject) return null

    if (managedState != null) {
        return managedState.tryAcquireCallLease(knownManagedValue, typeHandle.interfaceId)
    }

    if ((knownManagedValue as? IWinRTObject)?.hasUnwrappableNativeObject == true) return null
    return ComWrappersSupport.tryAcquireCachedCCWCallLease(knownManagedValue, typeHandle.interfaceId)
}

@InternalWinRTApi
public inline fun releaseWinRTManagedProjectionCallLease(
    lease: WinRTProjectionMarshaler,
    knownManagedValue: Any,
) {
    lease.releaseManagedCall(knownManagedValue)
}

/**
 * Borrows a CCW pointer for one projected call while [value] remains strongly reachable.
 * A null pointer means the caller must use the normal owned-marshaler or RCW path.
 */
@InternalWinRTApi
public inline fun tryBorrowWinRTManagedProjectionAbi(
    value: Any?,
    typeHandle: WinRTTypeHandle,
): RawAddress {
    if (value == null) {
        return PlatformAbi.nullPointer
    }

    // A composable wrapper's managed state belongs to the outer authored CCW.
    // Use it only when the call explicitly targets that authored interface; for
    // public base interfaces fall through to an owned QI on the composed native
    // identity instead of borrowing the outer host pointer.
    if (value is WinRTComposableObject) {
        return value.winRTComposableObjectReference
            ?.tryBorrowStaticCallAbi(typeHandle.interfaceId)
            ?: PlatformAbi.nullPointer
    }

    if ((value as? IWinRTObject)?.hasUnwrappableNativeObject == true) {
        return PlatformAbi.nullPointer
    }

    if (value is WinRTManagedProjectionLifetimeOwner) return ComWrappersSupport.tryBorrowCachedCCWForObjectForMarshaling(value, typeHandle.interfaceId)
    val stateOwner = value as? WinRTManagedProjectionStateAccess
    if (stateOwner != null) {
        stateOwner.winRTManagedProjectionState()?.let { state ->
            return state.tryBorrowAbi(typeHandle.interfaceId)
        }
    }

    return ComWrappersSupport.tryBorrowCachedCCWForObjectForMarshaling(value, typeHandle.interfaceId)
}

/** Uses statically dispatched projected-interface state without classifying [knownManagedValue]. */
@InternalWinRTApi
public inline fun tryBorrowWinRTManagedProjectionAbi(
    knownManagedValue: Any,
    managedState: WinRTManagedProjectionState?,
    typeHandle: WinRTTypeHandle,
): RawAddress {
    if (knownManagedValue is WinRTComposableObject) {
        return knownManagedValue.winRTComposableObjectReference
            ?.tryBorrowStaticCallAbi(typeHandle.interfaceId)
            ?: PlatformAbi.nullPointer
    }

    if ((knownManagedValue as? IWinRTObject)?.hasUnwrappableNativeObject == true) {
        return PlatformAbi.nullPointer
    }

    if (managedState != null) {
        return managedState.tryBorrowAbi(typeHandle.interfaceId)
    }

    return ComWrappersSupport.tryBorrowCachedCCWForObjectForMarshaling(
        knownManagedValue,
        typeHandle.interfaceId,
    )
}

/**
 * Borrows the inspectable pointer used by a metadata-described `System.Object` input.
 *
 * This is intentionally narrower than [tryBorrowWinRTManagedProjectionAbi]: object marshaling
 * has identity rules for projected wrappers, delegates, and raw COM carriers that must remain on
 * [WinRTObjectMarshaller]'s owned path.  Ordinary managed values can use the CCW pointer already
 * retained by the common cache while the caller keeps [value] strongly reachable.  A null pointer
 * means that the caller must use its owned marshaler fallback.
 */
@InternalWinRTApi
public inline fun tryBorrowWinRTManagedInspectableAbi(value: Any?): RawAddress {
    if (value == null) {
        return PlatformAbi.nullPointer
    }

    if (value is WinRTManagedProjectionLifetimeOwner) {
        return borrowOwnedInspectable(value)
    }
    if (value is WinRTManagedProjectionStateAccess) {
        value.winRTManagedProjectionState()?.let { return it.tryBorrowInspectableAbi() }
    }

    if (
        value is WinRTProjectedDelegate ||
        value is IWinRTObject ||
        value is WinRTComposableObject ||
        value is RawAddress ||
        value is RawComPtr ||
        value is ComObjectReference
    ) {
        return PlatformAbi.nullPointer
    }

    return ComWrappersSupport.tryBorrowCachedCCWForObjectForMarshaling(value, IID.IInspectable)
}

internal fun cloneComReference(reference: ComObjectReference): ComObjectReference =
    copyComReference(reference, reference.interfaceId)

internal fun copyComReference(reference: ComObjectReference, iid: Guid): ComObjectReference {
    val kind = if (reference.interfaceId == iid) reference.wrapperKind
        else ComReferenceWrapperSupport.kindForInterfaceId(iid)
    val threading = reference.copyMarshalingType()
    return createReferenceForOwnedInterfaceResult(reference.acquireOwnedInterfaceAbi(iid), iid, threading) { result ->
        ComReferenceWrapperSupport.wrap(kind, result)
    }
}

private fun ComObjectReference.copyMarshalingType(): WinRTObjectReferenceMarshalingType {
    val owner = directOwner
    // Preserve established agility across QI. Do not materialize an embedded delegate.
    return if (owner != null && owner.eagerSupport?.callsAreFreeThreaded != false) {
        WinRTObjectReferenceMarshalingType.Agile
    } else WinRTObjectReferenceMarshalingType.Unknown
}

// A synchronous copy needs the same independent +1, apartment and tracking
// barrier as copyComReference. Its caller must close it. No Cleaner is installed.
internal fun ComObjectReference.copyScopedInspectableInput(): RawComObjectReferenceSupport {
    val threading = copyMarshalingType()
    return adoptScopedInspectableInput(acquireOwnedInterfaceAbi(IID.IInspectable), threading)
}

private fun adoptScopedInspectableInput(
    owned: RawAddress, threading: WinRTObjectReferenceMarshalingType,
): RawComObjectReferenceSupport = ComWrappersSupport.withProjectionFailureCleanup(owned) {
    val iid = IID.IInspectable
    RawComObjectReferenceSupport.create(
        pointer = owned.asRawComPtr(),
        interfaceIdLowBits = iid.abiLowBits,
        interfaceIdHighBits = iid.abiHighBits,
        knownInterfaceId = iid,
        marshalingType = threading,
    )
}

internal inline fun <R> ComObjectReference.withScopedInspectableInput(crossinline action: (RawAddress) -> R): R {
    val threading = copyMarshalingType()
    val iid = IID.IInspectable
    val owned = acquireOwnedInterfaceAbi(iid)
    // This private copy has no call leases, Cleaner or tracker of its own. Keep
    // the normal agility probe and apartment on the acquired interface.
    val context = if (threading === WinRTObjectReferenceMarshalingType.Agile) null else
        ComWrappersSupport.withProjectionFailureCleanup(owned) {
            val raw = owned.asRawComPtr()
            ObjectReferenceContext.capture(raw, iid.abiLowBits, iid.abiHighBits, iid, ComThreadingSupport.isFreeThreaded(raw))
        }
    val result = ComWrappersSupport.withProjectionFailureCleanup(cleanup = { releaseScopedInput(owned, context) }) {
        action(if (context == null) owned else context.pointerForCurrentContext().asRawAddress())
    }
    releaseScopedInput(owned, context)
    return result
}

private fun releaseScopedInput(owned: RawAddress, context: ObjectReferenceContext?) = releaseAfterTracking {
    // Keep the unsigned Release count out of a common result with Unit.
    if (context != null) return@releaseAfterTracking context.releaseScopedInput()
    WinRTPlatformApi.releaseRaw(owned)
}

internal fun <T : ComObjectReference> T.useAndGetRef(): RawAddress = use { it.acquireOwnedPointer().asRawAddress() }

internal expect fun marshalBorrowedProjectionReference(reference: ComObjectReference): WinRTProjectionMarshaler
