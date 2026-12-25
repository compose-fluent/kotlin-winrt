package io.github.composefluent.winrt.runtime

// One permanent vtable slot per runtime callback. Dynamic callbacks still
// use ComVtableInvoker and have independently disposable registrations.
internal enum class FixedComCallback {
    QueryInterface,
    AddRef,
    Release,
    GetGuid,
    GetSource,
    GetDescription,
    GetHelpFile,
    GetHelpFileContent,
    SupportsErrorInfo,
    RestrictedQueryInterface,
    RestrictedAddRef,
    RestrictedRelease,
    RestrictedGetErrorDetails,
    RestrictedGetReference,
    Resolve,
}

internal expect fun fixedComCallback(
    entry: FixedComCallback,
    signature: ComMethodSignature,
    callback: (List<Any?>) -> Int,
): NativeCallbackHandle
