package io.github.composefluent.winrt.runtime

/** A final generated primary-interface method returning an ABI-owned IAsyncAction with checked HRESULT. */
@Target(AnnotationTarget.FUNCTION)
@Retention(AnnotationRetention.BINARY)
@InternalWinRTApi
annotation class WinRTAsyncActionResultMethod(val slot: Int)

/** Identifies the library await implementation when a consumer declares a matching extension. */
@Target(AnnotationTarget.FUNCTION)
@Retention(AnnotationRetention.BINARY)
internal annotation class WinRTImmediateActionAwait

/** Empty input denotes a parameterless method. Empty output denotes IAsyncAction.
 * Other entries are the exact primitive WinRT signatures of the argument and GetResults. */
@Target(AnnotationTarget.FUNCTION)
@Retention(AnnotationRetention.BINARY)
@InternalWinRTApi
annotation class WinRTOwnedAsyncResult(val slot: Int, val input: String, val output: String)

@Target(AnnotationTarget.FUNCTION)
@Retention(AnnotationRetention.BINARY)
internal annotation class WinRTImmediateOperationAwait
