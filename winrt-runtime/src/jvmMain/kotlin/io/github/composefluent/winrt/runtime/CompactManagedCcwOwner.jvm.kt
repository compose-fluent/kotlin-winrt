package io.github.composefluent.winrt.runtime

internal actual val useCompactManagedCcwOwner: Boolean = false

internal actual fun compactEventHasOtherReferences(pointer: RawAddress): Boolean =
    error("The JVM does not allocate compact event owners.")

internal actual fun createCompactManagedCcwOwner(
    value: Any,
    definition: WinRTCcwDefinition,
    firstInterfaceId: Guid?,
): CompactManagedCcwOwner? = null

internal actual fun preparedCompactDelegateLayout(definition: WinRTCcwDefinition): PreparedCompactDelegateLayout? = null

internal actual fun platformRawEventEntryPoint(signature: ComMethodSignature): RawAddress = RawAddress.Null
