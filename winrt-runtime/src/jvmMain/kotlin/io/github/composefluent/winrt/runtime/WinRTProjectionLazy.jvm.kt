package io.github.composefluent.winrt.runtime

@InternalWinRTApi
actual fun <T> winRTProjectionLazy(initializer: () -> T): Lazy<T> =
    lazy(LazyThreadSafetyMode.PUBLICATION, initializer)
