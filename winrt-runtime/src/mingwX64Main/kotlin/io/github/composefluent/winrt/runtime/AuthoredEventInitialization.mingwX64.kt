package io.github.composefluent.winrt.runtime

@PublishedApi
internal inline fun <T> withWinRTAuthoredEventInitialization(owner: Any, action: () -> T): T {
    val lock = enterWinRTAuthoredEventInitialization(owner)
    try {
        return action()
    } finally {
        exitWinRTAuthoredEventInitialization(lock)
    }
}

@PublishedApi
internal fun enterWinRTAuthoredEventInitialization(owner: Any): PlatformLock =
    ObjectReferenceLocks.forOwner(owner).also { it.enter() }

@PublishedApi
internal fun exitWinRTAuthoredEventInitialization(lock: PlatformLock) = lock.exit()
