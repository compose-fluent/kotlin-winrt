package io.github.composefluent.winrt.runtime

/**
 * A call or callable reference to this entry point can be the first projection use in
 * a JVM application. The compiler installs the caller's module before the expression.
 * Keep the marker on inline and forwarding APIs as well as the final registry lookup.
 */
@Target(AnnotationTarget.FUNCTION)
@Retention(AnnotationRetention.BINARY)
@InternalWinRTApi
annotation class WinRTProjectionLookup
