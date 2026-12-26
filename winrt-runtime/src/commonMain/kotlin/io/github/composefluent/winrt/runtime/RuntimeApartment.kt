package io.github.composefluent.winrt.runtime

import kotlinx.atomicfu.atomic

/** COM initialization first owned by this runtime on the current thread. */
internal class RuntimeApartment private constructor(val token: RawAddress, private val type: ApartmentType) {
    private var depth = 1
    private var callback: SharedContextCallback? = null
    private val pressure = if (type == ApartmentType.SingleThreaded) staReferencePressure() else null

    // CoGetObjectContext gives each caller an owning pointer to the same context.
    // Keep one COM owner for this token and lend its callback to captured references.
    // Only this thread creates leases. Final release of a lease can occur on another thread.
    fun acquireCallback(): ContextCallbackReference? {
        val shared = callback ?: Context.readContextCallback(true, ::SharedContextCallback)?.also { callback = it }
        if (shared != null) pressure?.observe(shared.captures)
        return shared?.retainCapture()
    }

    private class SharedContextCallback(pointer: RawAddress) : ContextCallbackReference(pointer) {
        private val leases = atomic(1) // one pin belongs to the initializing thread
        val captures: Int get() = leases.value - 1
        val hasCapturedReferences: Boolean get() = leases.value > 1

        fun retainCapture(): ContextCallbackReference {
            leases.incrementAndGet()
            return this
        }

        override fun releaseCapture() {
            if (leases.decrementAndGet() == 0) close()
        }
    }

    companion object {
        fun initialized(type: ApartmentType, result: HResult): HResult {
            if (result.value >= 0) {
                val apartment = currentRuntimeApartment
                if (apartment != null) apartment.depth++
                else if (result == KnownHResults.S_OK) {
                    WinRTPlatformApi.withContextTokenResult { hr, token ->
                        if (hr >= 0 && !PlatformAbi.isNull(token)) currentRuntimeApartment = RuntimeApartment(token, type)
                    }
                }
            }
            return result
        }

        fun beforeUninitialize() {
            val apartment = currentRuntimeApartment
            if (apartment == null || --apartment.depth != 0) {
                drainDeferredComReleasesForCurrentContext()
                return
            }
            currentRuntimeApartment = null
            val shared = apartment.callback
            try {
                drainDeferredComReleasesForCurrentContext()
            } finally {
                try {
                    // This STA can still execute a final Release. A cleaner that first sees
                    // an abandoned wrapper after CoUninitialize can no longer reach it.
                    if (apartment.type == ApartmentType.SingleThreaded && shared?.hasCapturedReferences == true &&
                        !ReferenceTrackerManager.isCollecting) {
                        PlatformFinalization.drain()
                    }
                } finally {
                    shared?.releaseCapture()
                }
            }
        }
    }
}

internal fun interface StaReferencePressure {
    fun observe(captures: Int)
}

internal expect fun staReferencePressure(): StaReferencePressure?
