@file:OptIn(kotlin.experimental.ExperimentalNativeApi::class, kotlinx.cinterop.ExperimentalForeignApi::class)

package io.github.composefluent.winrt.consumer

import kotlin.native.CName
import kotlinx.cinterop.CFunction
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.invoke

@CName("winrt_probe_call_with_receiver")
fun probeCall(index: Int, receive: CPointer<CFunction<(Long, Long) -> Int>>): Int = try {
    call(index) { owned, identity ->
        // The host consumes the reference synchronously on this MTA thread, even on failure.
        check(receive(owned.value, identity) == 0) { "The host could not query the exported COM identity" }
    }
    0
} catch (failure: Throwable) {
    failure.printStackTrace()
    1
}
