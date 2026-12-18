package io.github.composefluent.winrt.runtime

internal expect fun platformCurrentThreadToken(): Long

internal expect fun platformCurrentThreadIsVirtual(): Boolean

internal expect var currentRuntimeApartment: RuntimeApartment?

internal expect var currentWinRTLifetime: WinRTLifetime?
