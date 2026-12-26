package io.github.composefluent.winrt.runtime

// The event and its table may initialize recursively on the same owner.
@PublishedApi
internal inline fun <T> withWinRTAuthoredEventInitialization(owner: Any, action: () -> T): T =
    synchronized(owner, action)
