package io.github.composefluent.winrt.runtime

internal actual fun fixedComCallback(
    entry: FixedComCallback,
    signature: ComMethodSignature,
    callback: (List<Any?>) -> Int,
): NativeCallbackHandle = ComAbiInteropBridge.createComMethodCallback(signature, callback)
