@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package io.github.composefluent.winrt.runtime

import kotlinx.cinterop.COpaquePointer
import kotlinx.cinterop.staticCFunction

private typealias P = COpaquePointer?
private val callbacks = arrayOfNulls<(List<Any?>) -> Int>(FixedComCallback.entries.size)

private fun dispatch(entry: FixedComCallback, vararg args: P): Int = try {
    checkNotNull(callbacks[entry.ordinal])(args.map { it.asRawAddress() })
} catch (error: Throwable) {
    winRTProjectionInboundFailure(error)
}

internal actual fun fixedComCallback(
    entry: FixedComCallback,
    signature: ComMethodSignature,
    callback: (List<Any?>) -> Int,
): NativeCallbackHandle {
    val address: COpaquePointer = when (entry) {
        FixedComCallback.QueryInterface -> staticCFunction { s: P, a: P, b: P ->
            dispatch(FixedComCallback.QueryInterface, s, a, b)
        }
        FixedComCallback.AddRef -> staticCFunction { s: P ->
            dispatch(FixedComCallback.AddRef, s)
        }
        FixedComCallback.Release -> staticCFunction { s: P ->
            dispatch(FixedComCallback.Release, s)
        }
        FixedComCallback.GetGuid -> staticCFunction { s: P, a: P ->
            dispatch(FixedComCallback.GetGuid, s, a)
        }
        FixedComCallback.GetSource -> staticCFunction { s: P, a: P ->
            dispatch(FixedComCallback.GetSource, s, a)
        }
        FixedComCallback.GetDescription -> staticCFunction { s: P, a: P ->
            dispatch(FixedComCallback.GetDescription, s, a)
        }
        FixedComCallback.GetHelpFile -> staticCFunction { s: P, a: P ->
            dispatch(FixedComCallback.GetHelpFile, s, a)
        }
        FixedComCallback.GetHelpFileContent -> staticCFunction { s: P, a: P ->
            dispatch(FixedComCallback.GetHelpFileContent, s, a)
        }
        FixedComCallback.SupportsErrorInfo -> staticCFunction { s: P, a: P ->
            dispatch(FixedComCallback.SupportsErrorInfo, s, a)
        }
        FixedComCallback.RestrictedQueryInterface -> staticCFunction { s: P, a: P, b: P ->
            dispatch(FixedComCallback.RestrictedQueryInterface, s, a, b)
        }
        FixedComCallback.RestrictedAddRef -> staticCFunction { s: P ->
            dispatch(FixedComCallback.RestrictedAddRef, s)
        }
        FixedComCallback.RestrictedRelease -> staticCFunction { s: P ->
            dispatch(FixedComCallback.RestrictedRelease, s)
        }
        FixedComCallback.RestrictedGetErrorDetails -> staticCFunction { s: P, a: P, b: P, c: P, d: P ->
            dispatch(FixedComCallback.RestrictedGetErrorDetails, s, a, b, c, d)
        }
        FixedComCallback.RestrictedGetReference -> staticCFunction { s: P, a: P ->
            dispatch(FixedComCallback.RestrictedGetReference, s, a)
        }
        FixedComCallback.Resolve -> staticCFunction { s: P, a: P, b: P ->
            dispatch(FixedComCallback.Resolve, s, a, b)
        }
    }
    check(signature.explicitParameterKinds.all { it == ComAbiValueKind.Pointer })
    check(callbacks[entry.ordinal] == null)
    callbacks[entry.ordinal] = callback
    return NativeCallbackHandle(address.asRawAddress()) {}
}
