package io.github.composefluent.winrt.runtime

internal object WinUIResourceManagerRuntime {
    val resourceManagerRequestedEventArgsIid: Guid = guidOf("c35f4cf1-fcd6-5c6b-9be2-4cfaefb68b2a")

    fun resourceManagerRequestedHandlerIid(): Guid {
        val argsSignature = WinRTTypeSignature.runtimeClass(
            resourceManagerRequestedEventArgsClassName,
            WinRTTypeSignature.guid(resourceManagerRequestedEventArgsIid),
        )
        val signature = WinRTTypeSignature.parameterizedInterface(
            IID.TYPED_EVENT_HANDLER_GENERIC,
            WinRTTypeSignature.object_(),
            argsSignature,
        )
        return ParameterizedInterfaceId.createFromSignature(signature)
    }

    private const val resourceManagerRequestedEventArgsClassName =
        "Microsoft.UI.Xaml.ResourceManagerRequestedEventArgs"
}
