package io.github.composefluent.winrt.runtime

internal actual fun createManagedWeakReferencePointer(target: Any): RawAddress =
    InteropRuntimeHooks.createHostedWeakReferencePointer(target)

private val getWeakReferenceCallback by lazy {
    ComAbiInteropBridge.createRawWordComMethodCallback(ComMethodSignatures.HResult_Ptr) { receiver, out, _, _, _, _, _ ->
        getManagedWeakReferenceAtAbi(receiver, out)
    }
}

internal actual val managedWeakReferenceSourceEntryPoint: RawAddress
    get() = getWeakReferenceCallback.pointer
