package io.github.composefluent.winrt.runtime

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

private class ProgressSource(override val nativeObject: ComObjectReference) : IWinRTObject {
    @WinRTAbiContract("progress", 6, progress = "u4")
    fun action(): WinRTAsyncActionWithProgressReference<UInt>? = error("expected immediate action")

    @WinRTAbiContract("progress", 6, output = "i4", progress = "u4")
    fun operation(): WinRTAsyncOperationWithProgressReference<Int, UInt>? = error("expected immediate operation")
}

class ProgressConsumptionTest {
    private suspend fun <T> consume(result: ComObjectReference, read: suspend (ProgressSource) -> T): T =
        result.use {
            val method = WinRTInspectableMethodDefinition(ComMethodSignatures.HResult_Ptr) { args ->
                PlatformAbi.writePointer(args.single() as RawAddress, result.acquireOwnedPointer().asRawAddress())
                KnownHResults.S_OK.value
            }
            val iid = Guid("dd02219d-ef95-41e0-a8e1-d6b2fffbd2a9")
            WinRTInspectableComObject(listOf(WinRTInspectableInterfaceDefinition(iid, listOf(method)))).use { host ->
                host.createReference(iid).use { read(ProgressSource(it)) }
            }
        }

    @Test
    fun immediately_awaited_progress_references_preserve_status_and_results() = runBlocking {
        val progress = WinRTTypeSignature.uint32()
        val kind = WinRTDelegateValueKind.UINT32
        val signature = WinRTTypeSignature.int32()
        val writer = WinRTAsyncResultWriter<Int> { value, out -> PlatformAbi.writeInt32(out, value) }
        suspend fun action(result: WinRTAsyncActionWithProgressReference<UInt>) =
            consume(result) { requireNotNull(it.action()).await() }
        suspend fun operation(result: WinRTAsyncOperationWithProgressReference<Int, UInt>) =
            consume(result) { requireNotNull(it.operation()).await() }
        action(AsyncInfo.completedActionWithProgress(progress, kind))
        action(AsyncInfo.runActionWithProgress(this, progress, kind) { _, _ -> yield() })
        assertFailsWith<CancellationException> { action(AsyncInfo.canceledActionWithProgress(progress, kind)) }
        assertFailsWith<WinRTRuntimeException> {
            action(AsyncInfo.actionWithProgressFromException(IllegalStateException(), progress, kind))
        }
        assertEquals(42, operation(AsyncInfo.fromResultWithProgress(42, signature, progress, kind, writer)))
        assertFailsWith<CancellationException> {
            operation(AsyncInfo.canceledOperationWithProgress(signature, progress, kind, writer))
        }
        assertFailsWith<WinRTRuntimeException> {
            operation(AsyncInfo.operationWithProgressFromException(IllegalStateException(), signature, progress, kind, writer))
        }
        Unit
    }
}
