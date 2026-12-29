package io.github.composefluent.winrt.runtime

/**
 * Lazily publishes a managed projection value, including a generated event facade.
 *
 * Like CsWinRT's generated MakeEventSource/CompareExchange, initialization may race,
 * but every successful reader receives the winning value. Failed initialization can
 * be retried. Losing candidates must not require explicit ownership cleanup.
 */
@InternalWinRTApi
expect fun <T> winRTProjectionLazy(initializer: () -> T): Lazy<T>
