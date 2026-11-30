package io.github.composefluent.winrt.runtime

internal actual fun platformCreateDelegateReferenceValueCallback(): NativeCallbackHandle =
    ComAbiInteropBridge.createRawWordComMethodCallback(ComMethodSignature.of(ComAbiValueKind.Pointer)) {
            thisWord, resultWord, _, _, _, _, _ ->
        invokeDelegateReferenceValueCallback(RawAddress(thisWord), RawAddress(resultWord))
    }
