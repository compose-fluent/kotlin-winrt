package io.github.composefluent.winrt.runtime

import platform.windows.GetCurrentThreadId

internal actual fun platformCurrentThreadToken(): Long =
    GetCurrentThreadId().toLong()

internal actual fun platformCurrentThreadIsVirtual(): Boolean = false

@kotlin.native.concurrent.ThreadLocal
internal actual var currentRuntimeApartment: RuntimeApartment? = null

@kotlin.native.concurrent.ThreadLocal
internal actual var currentWinRTLifetime: WinRTLifetime? = null
