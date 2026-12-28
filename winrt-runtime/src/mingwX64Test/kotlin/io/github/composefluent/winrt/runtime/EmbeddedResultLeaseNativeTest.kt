package io.github.composefluent.winrt.runtime

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame
import kotlin.test.assertTrue

class EmbeddedResultLeaseNativeTest {
    private val iid = Guid("376ade4d-5ed2-4bb3-87ab-e26471dab22b")

    @Test
    fun inline_array_survives_nested_read_failure_and_reentrant_close() {
        RuntimeScope.initializeMultithreaded().use {
            WinRTRuntime.getActivationFactory("Windows.Foundation.PropertyValue",
                Guid("629bdbc8-d932-4ff4-96b9-8d96c5c1e858")).getOrThrow().use { factory ->
                acquireNativeStructScratchFrame(16, 8).use { frame ->
                    val data = PlatformAbi.slice(frame.pointer, 8, 8)
                    PlatformAbi.writeInt32(data, 42)
                    WinRTPlatformApi.checkSucceededRaw(ComVtableInvoker.invokeArgs(factory.pointer, 29, 1u, data, frame.pointer))
                    val box = frame.readPointerAt(0)
                    try {
                        learnPropertyTable(box, queryComIdentityKey(box))
                        checkGetter(box, weak = false)
                    } finally {
                        WinRTPlatformApi.releaseRaw(box)
                    }
                }
            }
        }
    }

    @Test
    fun failed_inline_copy_consumes_only_its_nested_lease() {
        RuntimeScope.initializeMultithreaded().use {
            val definition = WinRTInspectableInterfaceDefinition(iid, emptyList())
            WinRTInspectableComObject(listOf(definition), defaultInterfaceId = iid).use { host ->
                val initial = host.currentReferenceCount()
                val owned = checkNotNull(host.tryCreateDetachedReference(iid))
                IUnknownReference(iid, owned.asRawComPtr()).use { receiver ->
                    receiver.withLeasedPointer {
                        val failure = IllegalStateException("array copy")
                        receiver.beginEmbeddedCall()
                        receiver.close()
                        assertSame(failure, assertFailsWith<IllegalStateException> {
                            copyInlineArrayOrEndLease(receiver) { throw failure }
                        })
                        assertEquals(initial + 1, host.currentReferenceCount())
                    }
                    assertEquals(initial, host.currentReferenceCount())
                }
            }
        }
    }

    @Test
    fun weak_getter_balances_owned_output_on_failure_and_reentrant_close() {
        RuntimeScope.initializeMultithreaded().use {
            val definition = WinRTInspectableInterfaceDefinition(
                IID.IWeakReference, emptyList(), WinRTComInterfaceBaseKind.IUnknown,
            )
            WinRTInspectableComObject(listOf(definition), defaultInterfaceId = IID.IWeakReference).use { host ->
                val initial = host.currentReferenceCount()
                host.createPrimaryReference().use { checkGetter(it.pointer.asRawAddress(), weak = true) }
                assertEquals(initial, host.currentReferenceCount())
            }
        }
    }

    private fun checkGetter(result: RawAddress, weak: Boolean) {
        lateinit var receiver: IUnknownReference
        var close = false
        var fail = false
        val getter = WinRTInspectableMethodDefinition(ComMethodSignatures.HResult_Ptr) { args ->
            WinRTPlatformApi.addRefRaw(result)
            PlatformAbi.writePointer(args.single() as RawAddress, result)
            if (close) receiver.close()
            if (fail) KnownHResults.E_FAIL.value else KnownHResults.S_OK.value
        }
        val interfaces = if (weak) listOf(
            WinRTInspectableInterfaceDefinition(iid, emptyList()),
            WinRTInspectableInterfaceDefinition(IID.IWeakReferenceSource, listOf(getter), WinRTComInterfaceBaseKind.IUnknown),
        ) else listOf(WinRTInspectableInterfaceDefinition(iid, listOf(getter)))
        WinRTInspectableComObject(interfaces, defaultInterfaceId = iid).use { source ->
            val initial = source.currentReferenceCount()
            fun read() {
                if (weak) {
                    val owned = receiver.readWeakReferencePointer()
                    try { assertEquals(result, owned) } finally { disposeComAbi(owned) }
                } else {
                    assertEquals(listOf(42), (readOwnedInspectable(receiver, 6) as Array<*>).toList())
                }
            }
            for (failOnClose in listOf(false, true)) {
                receiver = IUnknownReference(iid, checkNotNull(source.tryCreateDetachedReference(iid)).asRawComPtr())
                receiver.use {
                    close = false
                    fail = false
                    read()
                    receiver.withLeasedPointer {
                        read()
                        fail = true
                        assertEquals(KnownHResults.E_FAIL, assertFailsWith<WinRTRuntimeException> { read() }.hResult)
                    }
                    close = true
                    fail = failOnClose
                    if (fail) assertEquals(KnownHResults.E_FAIL, assertFailsWith<WinRTRuntimeException> { read() }.hResult)
                    else read()
                    assertTrue(receiver.isDisposed)
                }
                assertEquals(initial, source.currentReferenceCount())
            }
        }
    }
}
