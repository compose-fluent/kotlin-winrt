package io.github.composefluent.winrt.runtime

/** JVM compiler entry for a direct nullable delegate comparison. The getter transfers one reference. */
@PublishedApi
internal fun isTemporaryDelegateResultNull(receiver: WinRTNativeProjectionInput, slot: Int): Boolean {
    val result = winRTReadOwnedInterfaceGetter(receiver.nativeObject, slot)
    if (PlatformAbi.isNull(result)) return true
    WinRTPlatformApi.releaseRaw(result)
    return false
}
