package io.github.composefluent.winrt.runtime

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import windows.foundation.TypedEventHandler

@OptIn(InternalWinRTApi::class)
class TypedEventBindingJvmTest {
    @Test
    fun typedStateDispatchesDirectlyAndUsesDefaultRegistration() {
        val descriptor = WinRTDelegateDescriptor(
            interfaceId = Guid("11111111-2222-3333-4444-555555555555"),
            parameterKinds = listOf(WinRTDelegateValueKind.OBJECT, WinRTDelegateValueKind.INT32),
            returnKind = WinRTDelegateValueKind.UNIT,
        )
        val binding = WinRTTypedEventHandlerBinding<Any?, Int>(descriptor, RawAddress.Null)
        val state = binding.createEventSourceState(RawAddress.Null, 6)
        val callback = state.eventInvoke
        assertSame<Any>(state, callback)
        assertEquals(RawAddress.Null, binding.createCompactRegistration(callback))
        assertNull(binding.createRegistrationHost(callback))
        val values = mutableListOf<Int>()
        val handler = object : TypedEventHandler<Any?, Int> {
            override fun invoke(sender: Any?, args: Int) {
                assertNull(sender)
                values.add(args)
            }
        }
        assertTrue(state.addHandler(handler))
        assertTrue(state.addHandler(handler))
        callback(null, 42)
        assertEquals(listOf(42, 42), values)
    }
}
