package io.github.composefluent.winrt.runtime

@InternalWinRTApi
interface ActivationFactoryProvider {
    fun getActivationFactory(runtimeClassId: RuntimeClassId, interfaceId: Guid): ComObjectReference?
}
