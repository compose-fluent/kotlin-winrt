package io.github.composefluent.winrt.runtime

internal actual typealias EventRegistrationLock = PlatformLock

internal actual inline fun <R> withEventRegistrationLock(
    table: EventRegistrationTokenTable<*>,
    action: () -> R,
): R = synchronized(table, action)
