package io.github.composefluent.winrt.runtime

// C++/WinRT root_implements keeps ordinary ABI ownership independent of its
// optional weak/control state. Native and the JVM bridge defer the managed CCW host
// until an operation needs its weak, tracker or metadata state.
internal interface CompactManagedCcwOwner : AutoCloseable {
    fun tryBorrowAbi(interfaceId: Guid): RawAddress
    fun tryAcquireOwnedAbi(iidLow: Long, iidHigh: Long, knownManagedValue: Any): RawAddress
    fun tryAcquireOwnedAbi(interfaceId: Guid?, knownManagedValue: Any): RawAddress
    fun tryCreateOwnedReference(interfaceId: Guid?, knownManagedValue: Any): ComObjectReference?
    fun tryCreateFirstMarshaler(interfaceId: Guid, knownManagedValue: Any): WinRTProjectionMarshaler?
    fun hostOrNull(): WinRTInspectableComObject?
    // Only the registry calls this while it still owns the native baseline.
    fun targetWasCollected(): Boolean
    fun releaseBaseline()
}

internal expect val useCompactManagedCcwOwner: Boolean

// The event lock keeps the publishing call's transferred reference alive.
internal expect fun compactEventHasOtherReferences(pointer: RawAddress): Boolean

internal expect fun createCompactManagedCcwOwner(
    value: Any,
    definition: WinRTCcwDefinition,
    firstInterfaceId: Guid?,
): CompactManagedCcwOwner?

internal interface WinRTDelegateHandleStorage {
    val delegateHost: WinRTInspectableComObject?
}

internal interface PreparedCompactDelegateLayout : WinRTDelegateHandleStorage {
    override val delegateHost: WinRTInspectableComObject? get() = null
    fun createTransferredReference(target: Any, type: WinRTDelegateDescriptor): WinRTDelegateReference
    fun createEventReference(target: Any): RawAddress
    fun tryCreatePrimaryReference(handle: WinRTDelegateHandle, target: Any): WinRTDelegateReference?
    fun tryAcquireMarshalingReference(handle: WinRTDelegateHandle, target: Any, inspectable: Boolean): RawAddress
    fun tryCreateInterfaceReference(handle: WinRTDelegateHandle, target: Any, interfaceId: Guid): ComObjectReference?
    fun hostOrNull(handle: WinRTDelegateHandle, target: Any?): WinRTInspectableComObject?
    fun transferBaseline(handle: WinRTDelegateHandle, target: Any?)
    fun close(handle: WinRTDelegateHandle)
}

internal expect fun preparedCompactDelegateLayout(definition: WinRTCcwDefinition): PreparedCompactDelegateLayout?

internal expect fun platformRawEventEntryPoint(signature: ComMethodSignature): RawAddress
