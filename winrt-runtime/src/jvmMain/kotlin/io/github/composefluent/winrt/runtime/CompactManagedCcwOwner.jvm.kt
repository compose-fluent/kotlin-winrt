package io.github.composefluent.winrt.runtime

internal actual val useCompactManagedCcwOwner: Boolean = false

internal actual fun createCompactManagedCcwOwner(
    value: Any,
    definition: WinRTCcwDefinition,
    firstInterfaceId: Guid?,
): CompactManagedCcwOwner? = null

internal actual fun preparedCompactDelegateLayout(definition: WinRTCcwDefinition): PreparedCompactDelegateLayout? = null
