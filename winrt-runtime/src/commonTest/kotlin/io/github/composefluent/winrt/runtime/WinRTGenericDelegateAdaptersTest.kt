package io.github.composefluent.winrt.runtime

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import windows.foundation.EventHandler
import windows.foundation.TypedEventHandler

class WinRTGenericDelegateAdaptersTest {
    @Test
    fun event_adapters_preserve_identity_and_native_ownership() {
        val descriptor = WinRTDelegateDescriptor(
            interfaceId = ParameterizedInterfaceId.createFromParameterizedInterface(
                Guid("9de1c535-6ae1-11e0-84e1-18a905bcc53f"), WinRTTypeSignature.int32(),
            ),
            parameterKinds = listOf(WinRTDelegateValueKind.OBJECT, WinRTDelegateValueKind.INT32),
        )
        var observed = 0
        val function: (Any?, Int) -> Unit = { _, value -> observed = value }
        val nominal = object : EventHandler<Int> {
            override fun invoke(sender: Any?, args: Int) { observed = args }
        }
        for (callback in listOf(function, nominal)) {
            val adapter = adaptWinRTEventHandler<Int>(callback, descriptor)
            verifyRetainedTarget(adapter, descriptor, listOf(null, 37)) { assertEquals(37, observed) }
        }
    }

    @Test
    fun typed_event_adapters_preserve_closed_argument_decoding() {
        val descriptor = WinRTDelegateDescriptor(
            interfaceId = ParameterizedInterfaceId.createFromParameterizedInterface(
                Guid("9de1c534-6ae1-11e0-84e1-18a905bcc53f"),
                WinRTTypeSignature.string(), WinRTTypeSignature.int32(),
            ),
            parameterKinds = listOf(WinRTDelegateValueKind.HSTRING, WinRTDelegateValueKind.INT32),
        )
        var observed: Pair<String, Int>? = null
        val function: (String, Int) -> Unit = { sender, value -> observed = sender to value }
        val nominal = object : TypedEventHandler<String, Int> {
            override fun invoke(sender: String, args: Int) { observed = sender to args }
        }
        assertFalse(hasIdentityEventHandlerEquality(nominal))
        for (callback in listOf(function, nominal)) {
            val adapter = adaptWinRTTypedEventHandler<String, Int>(callback, descriptor)
            assertTrue(hasIdentityEventHandlerEquality(adapter))
            assertNotEquals(adapter, adaptWinRTTypedEventHandler<String, Int>(callback, descriptor))
            verifyRetainedTarget(adapter, descriptor, listOf("sender", 41)) {
                assertEquals("sender" to 41, observed)
            }
        }
    }

    private fun verifyRetainedTarget(
        adapter: WinRTProjectedDelegate,
        descriptor: WinRTDelegateDescriptor,
        arguments: List<Any?>,
        verifyInvocation: () -> Unit,
    ) {
        // CsWinRT WindowsRuntimeDelegateMarshaller marshals the delegate itself;
        // ComInterfaceDispatch must return that same object, not a callback wrapper.
        adapter.createWinRTDelegateHandle().use { handle ->
            handle.invokeForTesting(arguments)
            verifyInvocation()
            handle.createReference().use { reference ->
                reference.invoke(arguments)
                verifyInvocation()
            }
        }
        // The descriptor's factory survives configuration reset and must refresh
        // its shared definition before publishing another host.
        WinRTDelegateCcwTemplates.clearForTests()
        var cleanupCount = 0
        val ownedPointer = WinRTObjectMarshaller.createInputMarshaler(adapter).use { marshaler ->
            assertSame(adapter, WinRTObjectMarshaller.fromAbi(marshaler.abi))
            val host = requireNotNull(winRTProjectionInboundBinding(marshaler.abi.value)).host
            host.addCleanupAction { target ->
                assertSame(adapter, target)
                cleanupCount++
            }
            ProjectedDelegateCcwCache.acquireMarshalingReference(adapter)
        }
        assertEquals(0, cleanupCount)
        WinRTDelegateReference(ownedPointer, descriptor).use { retained ->
            retained.invoke(arguments)
            verifyInvocation()
            assertSame(adapter, WinRTObjectMarshaller.fromAbi(ownedPointer))
        }
        assertEquals(1, cleanupCount)
        assertNull((adapter as WinRTManagedDelegateStorage).cachedDelegateCcw)
    }
}
