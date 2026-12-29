package io.github.composefluent.winrt.runtime

@InternalWinRTApi
fun interface WinRTActivationFactory {
    /** Returns an owned reference to the runtime class's default interface. */
    fun activateInstance(): ComObjectReference
}

internal object WinRTActivationFactorySupport {
    fun createCcwDefinition(
        factory: WinRTActivationFactory,
        factoryInterfaces: List<WinRTInspectableInterfaceDefinition> = emptyList(),
    ): WinRTCcwDefinition =
        WinRTCcwDefinition(
            interfaceDefinitions = listOf(
                WinRTInspectableInterfaceDefinition(
                    interfaceId = IID.IActivationFactory,
                    methods = listOf(
                        WinRTInspectableMethodDefinition(ComMethodSignatures.HResult_Ptr) { args ->
                            factory.activateInstance().use { instance ->
                                PlatformAbi.writePointer(
                                    args[0] as RawAddress,
                                    instance.acquireOwnedPointer().asRawAddress(),
                                )
                            }
                            KnownHResults.S_OK.value
                        },
                    ),
                ),
            ) + factoryInterfaces,
            defaultInterfaceId = IID.IActivationFactory,
        )
}
