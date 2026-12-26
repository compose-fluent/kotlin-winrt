@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package io.github.composefluent.winrt.runtime

import kotlinx.cinterop.*
import platform.posix.getenv
import platform.windows.GetModuleHandleW
import kotlin.test.Test
import kotlin.test.assertFalse

internal actual fun withDynamicProbe(test: ((Int, Long) -> Long) -> Unit) {
    val path = getenv("KOTLIN_WINRT_PIC_FIXTURE")?.toKString() ?: return
    val image = WinRTPlatformApi.tryLoadLibraryExWRaw(path, 0)
    check(image != RawAddress.Null)
    try {
        val call = WinRTPlatformApi.tryGetProcAddressRaw(image, "dynamic_probe").value
            .toCPointer<CFunction<(Int, Long) -> Long>>()!!
        test { op, outer -> call(op, outer) }
    } finally {
        WinRTPlatformApi.freeLibraryRaw(image)
    }
}

class MainImagePicTest {
    @Test
    fun executable_image_is_excluded() {
        assertFalse(pinExternalInspectableTable(GetModuleHandleW(null)!!.rawValue.toLong()))
    }
}
