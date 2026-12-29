package io.github.composefluent.winrt.runtime

internal actual fun platformCurrentThreadToken(): Long =
    Thread.currentThread().threadId()

internal actual fun platformCurrentThreadIsVirtual(): Boolean =
    Thread.currentThread().isVirtual

private val runtimeApartment = ThreadLocal<RuntimeApartment>()
internal actual var currentRuntimeApartment: RuntimeApartment?
    get() = runtimeApartment.get()
    set(value) {
        if (value == null) runtimeApartment.remove() else runtimeApartment.set(value)
    }

private val activeLifetime = ThreadLocal<WinRTLifetime>()
internal actual var currentWinRTLifetime: WinRTLifetime?
    get() = activeLifetime.get()
    set(value) {
        if (value == null) activeLifetime.remove() else activeLifetime.set(value)
    }
