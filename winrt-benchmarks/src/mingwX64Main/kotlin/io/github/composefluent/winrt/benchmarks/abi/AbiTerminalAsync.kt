@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package io.github.composefluent.winrt.benchmarks.abi

import benchmarkcomponent.ClassWithAsync
import io.github.composefluent.winrt.benchmarks.BenchmarkScenario
import io.github.composefluent.winrt.benchmarks.PreparedBenchmarkScenario
import io.github.composefluent.winrt.runtime.ComVtableInvoker
import io.github.composefluent.winrt.runtime.RawAddress
import io.github.composefluent.winrt.runtime.RawComPtr
import io.github.composefluent.winrt.runtime.WinRTAsyncInterfaceIds
import io.github.composefluent.winrt.runtime.WinRTPlatformApi
import io.github.composefluent.winrt.runtime.nativeapi.kotlin_winrt_indexed_pointer_result
import io.github.composefluent.winrt.runtime.nativeapi.kotlin_winrt_packed_result_no_args
import io.github.composefluent.winrt.runtime.nativeapi.kotlin_winrt_pointer_result
import io.github.composefluent.winrt.runtime.nativeapi.kotlin_winrt_queried_int32_getter
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runBlocking

internal fun terminalAsyncControl(returnsValue: Boolean): BenchmarkScenario {
    val name = if (returnsValue) "AsyncPerf.Return" else "AsyncPerf.Complete"
    return BenchmarkScenario(name, if (returnsValue) null else 1) {
        val owner = ClassWithAsync().nativeObject
        val receiver = owner.pointer.value.toULong()
        PreparedBenchmarkScenario(
            runBatch = { iterations ->
                runBlocking {
                    var checksum = 0L
                    repeat(iterations) { checksum += readCompleted(receiver, returnsValue) }
                    checksum
                }
            },
            cleanup = { owner.close() },
        )
    }
}

// Only the pinned component's synchronously completed operations are eligible.
// A pending operation would require the public continuation and cancellation path.
private suspend fun readCompleted(receiver: ULong, returnsValue: Boolean): Int {
    val created = if (returnsValue) {
        kotlin_winrt_indexed_pointer_result(receiver, 8, 5u)
    } else {
        kotlin_winrt_pointer_result(receiver, 6)
    }
    val operation = created.checkedOwnedPointer()
    check(operation != 0L)
    try {
        currentCoroutineContext().ensureActive()
        val iid = WinRTAsyncInterfaceIds.IAsyncInfo
        val status = kotlin_winrt_queried_int32_getter(
            operation.toULong(), iid.abiLowBits.toULong(), iid.abiHighBits.toULong(), 7,
        )
        if (status.getIntAt(2) < 0) status.checkedOwnedPointer()
        check(status.getIntAt(0) == 1) { "Expected AsyncStatus.Completed" }
        val value = if (returnsValue) {
            val result = kotlin_winrt_packed_result_no_args(operation.toULong(), 8)
            checkHr((result shr 32).toInt())
            result.toInt()
        } else {
            checkHr(ComVtableInvoker.invoke(RawComPtr(operation), 8))
            1
        }
        currentCoroutineContext().ensureActive()
        return value
    } finally {
        WinRTPlatformApi.releaseRaw(RawAddress(operation))
    }
}
