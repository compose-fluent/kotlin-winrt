package io.github.composefluent.winrt.runtime

/** A final generated primary-interface method returning an ABI-owned IAsyncAction with checked HRESULT. */
@Target(AnnotationTarget.FUNCTION)
@Retention(AnnotationRetention.BINARY)
annotation class WinRTAsyncActionResultMethod(val slot: Int)

/** Identifies the library await implementation when a consumer declares a matching extension. */
@Target(AnnotationTarget.FUNCTION)
@Retention(AnnotationRetention.BINARY)
internal annotation class WinRTImmediateActionAwait
