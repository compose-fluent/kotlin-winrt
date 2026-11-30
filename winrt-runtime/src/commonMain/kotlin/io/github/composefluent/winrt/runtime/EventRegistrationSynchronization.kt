package io.github.composefluent.winrt.runtime

// Mutation never invokes handlers or user equality/hash code. Native can use
// C++/WinRT event's nonrecursive slim_mutex; JVM keeps its table monitor.
internal expect class EventRegistrationLock() {
    fun enter()
    fun exit()
}

// The platform boundary owns locking, not token assignment or handler snapshots.
internal expect inline fun <R> withEventRegistrationLock(
    table: EventRegistrationTokenTable<*>,
    action: () -> R,
): R
