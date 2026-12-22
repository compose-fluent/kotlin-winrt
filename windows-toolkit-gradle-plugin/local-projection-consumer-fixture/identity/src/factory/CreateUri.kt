@file:OptIn(io.github.composefluent.winrt.runtime.InternalWinRTApi::class)

package io.github.composefluent.winrt.consumer.identity

import io.github.composefluent.winrt.runtime.*

// IUriRuntimeClassFactory.CreateUri is the first slot after IInspectable.
// A raw ABI producer lets both probes start without calling a projected constructor.
internal fun createUri(name: String): RawAddress {
    val iid = Guid("44A9796F-723E-4FDF-A218-033E75B0C084")
    return WinRTRuntime.getActivationFactory(name, iid).getOrThrow().use { factory ->
        withWinRTAbiReference(factory) { receiver ->
            withWinRTHStringReference("https://example.org/first") { text ->
                withWinRTScalarResult { slot ->
                    WinRTPlatformApi.checkSucceededRaw(ComVtableInvoker.invokeArgs(receiver, 6, text, slot))
                    PlatformAbi.readPointer(slot).also { check(!PlatformAbi.isNull(it)) }
                }
            }
        }
    }
}
