package io.github.composefluent.winrt.runtime

/** Opaque ownership token passed only between the RCW runtime and generated projection factories. */
@InternalWinRTApi
sealed interface WinRTObjectReferenceOwner

// Acquire one owned count and determine its apartment policy before attaching it.
internal expect fun retainBorrowedDelegate(pointer: RawComPtr): WinRTObjectReferenceMarshalingType

/**
 * A generated callback adapter retains the non-null delegate pointer supplied by the caller.
 * Its callable Kotlin object owns the reference, including any apartment-specific state.
 */
@InternalWinRTApi
abstract class WinRTBorrowedDelegateReference protected constructor(pointer: RawAddress, interfaceId: Guid) :
    // The callback itself is the reference. An agile handler needs only its
    // embedded count and finalizer, while apartment-bound handlers keep a ComPtr.
    IUnknownReference(pointer.asRawComPtr(), interfaceId, retainBorrowedDelegate(pointer.asRawComPtr()), unpublished = false),
    IWinRTObject {
    final override val nativeObject: IUnknownReference get() = this
}

/**
 * CsWinRT's WindowsRuntimeDelegateMarshaller binds a native delegate to its object reference.
 * A Kotlin fun-interface implementation can also be that reference, avoiding a separate wrapper.
 * A generated agile delegate can own its ABI address and call count directly on Native.
 */
@InternalWinRTApi
abstract class WinRTProjectedReference internal constructor(
    owner: ComPtr?,
) : IUnknownReference(owner), IWinRTObject {
    constructor(owner: WinRTObjectReferenceOwner) : this(owner as ComPtr?)

    abstract override val primaryTypeHandle: WinRTTypeHandle

    final override val nativeObject: IUnknownReference
        get() = this
}

/** Projections whose closed type varies per instance keep its handle in the wrapper. */
@InternalWinRTApi
abstract class WinRTProjectedObjectReference(
    owner: WinRTObjectReferenceOwner,
    final override val primaryTypeHandle: WinRTTypeHandle,
) : WinRTProjectedReference(owner)

/** A generated fixed-signature delegate adopts one ABI result after its constructor succeeds. */
@InternalWinRTApi
expect abstract class WinRTGeneratedDelegateReference(owner: WinRTObjectReferenceOwner?) : WinRTProjectedReference {
    @PublishedApi internal fun materializeOwner(): ComPtr
    internal fun existingBindingOwner(): ComPtr?
    internal fun referenceForInterfaces(): ComObjectReference
    @PublishedApi internal fun borrowPointer(): RawComPtr
    @PublishedApi internal val leasedPointer: RawComPtr
    @PublishedApi internal fun beginDelegateCall()
    @PublishedApi internal fun endDelegateCall()
    internal fun ownsAgileDelegatePointer(pointer: Long): Boolean
    internal fun bindingIsDisposed(): Boolean
    internal fun closeBinding()
}

// The normal receiver reads its existing owner directly. Keep the generated
// delegate fallback primitive so an inlined class cache hit needs no extra GC root.
@PublishedApi internal expect fun generatedDelegateIsDisposed(reference: ComObjectReference): Boolean

internal fun constructGeneratedDelegate(
    pointer: RawComPtr, interfaceId: Guid,
    factory: (WinRTObjectReferenceOwner?) -> WinRTGeneratedDelegateReference,
): WinRTGeneratedDelegateReference =
    constructGeneratedDelegate(pointer, interfaceId, WinRTObjectReferenceMarshalingType.Unknown, factory)

/** The owned RCW lookup has already handled ABI null and existing projected identities. */
internal expect fun constructGeneratedDelegate(
    pointer: RawComPtr,
    interfaceId: Guid,
    policy: WinRTObjectReferenceMarshalingType,
    factory: (WinRTObjectReferenceOwner?) -> WinRTGeneratedDelegateReference,
): WinRTGeneratedDelegateReference

// With an invocation, an embedded Native result reserves one call before
// publication. Finish it on scoped exit or drop the reservation on fallback.
// Retained results omit the invocation and begin with no active calls.
internal expect fun constructUnpublishedGeneratedDelegate(
    pointer: RawComPtr,
    interfaceId: Guid,
    invocation: WinRTTemporaryDelegateInvocation? = null,
    policy: WinRTObjectReferenceMarshalingType = WinRTObjectReferenceMarshalingType.Unknown,
    factory: (WinRTObjectReferenceOwner?) -> WinRTGeneratedDelegateReference,
): WinRTGeneratedDelegateReference
internal expect fun WinRTGeneratedDelegateReference.persistUnpublishedOwnership()
internal expect fun WinRTGeneratedDelegateReference.finishScopedOwnership(removed: Boolean, invocation: WinRTTemporaryDelegateInvocation? = null)

internal inline fun constructDelegateWithOwner(
    owner: ComPtr,
    factory: (WinRTObjectReferenceOwner?) -> WinRTGeneratedDelegateReference,
): WinRTGeneratedDelegateReference = ComWrappersSupport.withProjectionFailureCleanup(owner) {
    factory(owner).also { check(it.directOwner === owner) { "Delegate constructor did not adopt the supplied owner." } }
}
