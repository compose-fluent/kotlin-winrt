@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package io.github.composefluent.winrt.runtime

import kotlinx.cinterop.*
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class AsyncInfoCloseTest {
    @Test
    fun close_during_first_info_query_retires_the_late_reference() =
        checkLateReference { it.close() }

    @Test
    fun another_thread_can_close_during_first_info_query() =
        checkLateReference { action ->
            runReferenceContentionWorkers(1) {
                RuntimeScope.initializeMultithreaded().use { action.close() }
            }
        }

    private fun checkLateReference(close: (WinRTAsyncActionReference) -> Unit) = memScoped<Unit> {
        val table = allocArray<COpaquePointerVar>(11)
        table[0] = staticCFunction(::queryInfo)
        table[1] = staticCFunction(::retainInfo)
        table[2] = staticCFunction(::releaseInfo)
        table[WinRTAsyncInfoVftblSlots.Id] = staticCFunction(::readId)
        table[WinRTAsyncInfoVftblSlots.Close] = staticCFunction(::closeInfo)
        val instance = allocArray<COpaquePointerVar>(2)
        instance[0] = table
        val info = allocArray<COpaquePointerVar>(2)
        info[0] = table
        val state = InfoState(instance, info, close)
        val root = StableRef.create(state)
        instance[1] = root.asCPointer()
        info[1] = root.asCPointer()
        val action = WinRTAsyncActionReference(RawAddress(instance.rawValue.toLong()))
        state.action = action
        try {
            assertFailsWith<WinRTObjectDisposedException> { action.id() }
            state.failure?.let { throw it }
            assertTrue(action.isDisposed)
            assertEquals(1, state.closes)
            assertEquals(0u, state.references)
            assertFailsWith<WinRTObjectDisposedException> { action.id() }
            assertEquals(0, state.reads)
        } finally {
            action.releaseAsyncInfoReference()
            action.close()
            root.dispose()
        }
    }
}

private class InfoState(
    val primary: COpaquePointer,
    val info: COpaquePointer,
    val close: (WinRTAsyncActionReference) -> Unit,
) {
    lateinit var action: WinRTAsyncActionReference
    var references = 1u
    var querying = false
    var closes = 0
    var reads = 0
    var failure: Throwable? = null
}

private fun state(self: COpaquePointer?) =
    self!!.reinterpret<COpaquePointerVar>()[1]!!.asStableRef<InfoState>().get()

private fun retainInfo(self: COpaquePointer?): UInt = ++state(self).references
private fun releaseInfo(self: COpaquePointer?): UInt = --state(self).references

private fun queryInfo(self: COpaquePointer?, iid: COpaquePointer?, out: CPointer<COpaquePointerVar>?): Int {
    out!!.pointed.value = null
    val id = PlatformAbi.readGuid(RawAddress(iid!!.rawValue.toLong()))
    if (id != IID.IUnknown && id != IID.IAgileObject && id != WinRTAsyncInterfaceIds.IAsyncInfo &&
        id != WinRTAsyncInterfaceIds.IAsyncAction
    ) return KnownHResults.E_NOINTERFACE.value
    val s = state(self)
    if (id == WinRTAsyncInterfaceIds.IAsyncInfo) {
        if (!s.querying) {
            s.querying = true
            s.failure = runCatching { s.close(s.action) }.exceptionOrNull()
        }
    }
    retainInfo(self)
    out.pointed.value = if (id == WinRTAsyncInterfaceIds.IAsyncInfo) s.info else s.primary
    return 0
}

private fun readId(self: COpaquePointer?, out: CPointer<UIntVar>?): Int {
    state(self).reads++
    out!!.pointed.value = 7u
    return 0
}

private fun closeInfo(self: COpaquePointer?): Int {
    state(self).closes++
    return 0
}
