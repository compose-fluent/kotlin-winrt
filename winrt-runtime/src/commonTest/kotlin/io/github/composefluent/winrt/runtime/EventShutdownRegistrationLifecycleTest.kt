package io.github.composefluent.winrt.runtime

import kotlin.test.Test
import kotlin.test.assertEquals
import windows.foundation.EventRegistrationToken

class EventShutdownRegistrationLifecycleTest {
    // C++/WinRT event_revoker owns the weak publisher, token and revoke method
    // together. The Kotlin process registry must also allow revoke/reentry after
    // a shutdown snapshot has detached its registrations from the live registry.
    @Test
    fun detached_shutdown_keeps_order_and_isolates_reentrant_registrations() {
        EventSourceCache.clearForTests()
        EventSourceShutdownRegistry.clearForTests()
        WinRTInspectableComObject.inspectableBox("owner", "test.EventShutdown").use { host ->
            host.createPrimaryReference().use { owner ->
                val states = List(5) { State(owner.pointer.asRawAddress(), 500 + it) }
                val registrations = mutableListOf<AutoCloseable>()
                val removed = mutableListOf<Long>()
                lateinit var remove: (ComObjectReference, EventRegistrationToken) -> Unit
                fun register(index: Int): AutoCloseable = EventSourceShutdownRegistry.registerCallback(
                    owner, states[index].getWeakReferenceForCache(), EventRegistrationToken((index + 1).toLong()), remove,
                )
                remove = { _, token ->
                    removed += token.value
                    if (token.value == 1L) {
                        registrations[0].close()
                        registrations[2].close()
                        registrations += register(3)
                    }
                }
                try {
                    registrations += register(0)
                    registrations += register(1)
                    registrations += register(2)
                    registrations += register(4)
                    registrations[1].close()
                    EventSourceShutdownRegistry.closeAllForTests()
                    assertEquals(listOf(1L, 5L), removed)
                    EventSourceShutdownRegistry.closeAllForTests()
                    EventSourceShutdownRegistry.closeAllForTests()
                    assertEquals(listOf(1L, 5L, 4L), removed)
                } finally {
                    registrations.forEach(AutoCloseable::close)
                    states.forEach(State::close)
                    EventSourceShutdownRegistry.clearForTests()
                    EventSourceCache.clearForTests()
                    winRTKeepAlive(remove)
                }
            }
        }
    }

    @Test
    fun clearing_retires_old_handles_without_revoking_or_unlinking_new_ones() {
        EventSourceCache.clearForTests()
        EventSourceShutdownRegistry.clearForTests()
        WinRTInspectableComObject.inspectableBox("owner", "test.EventShutdown").use { host ->
            host.createPrimaryReference().use { owner ->
                val oldState = State(owner.pointer.asRawAddress(), 600)
                val newState = State(owner.pointer.asRawAddress(), 601)
                val removed = mutableListOf<Long>()
                val remove: (ComObjectReference, EventRegistrationToken) -> Unit = { _, token -> removed += token.value }
                val old = EventSourceShutdownRegistry.registerCallback(
                    owner, oldState.getWeakReferenceForCache(), EventRegistrationToken(1), remove,
                )
                try {
                    EventSourceShutdownRegistry.clearForTests()
                    val current = EventSourceShutdownRegistry.registerCallback(
                        owner, newState.getWeakReferenceForCache(), EventRegistrationToken(2), remove,
                    )
                    try {
                        old.close()
                        old.close()
                        EventSourceShutdownRegistry.closeAllForTests()
                        assertEquals(listOf(2L), removed)
                    } finally {
                        current.close()
                    }
                } finally {
                    old.close()
                    oldState.close()
                    newState.close()
                    EventSourceShutdownRegistry.clearForTests()
                    EventSourceCache.clearForTests()
                    winRTKeepAlive(remove)
                }
            }
        }
    }

    private class State(pointer: RawAddress, index: Int) : EventSourceState<() -> Unit>(pointer, index) {
        override fun createEventInvoke(): () -> Unit = {}
    }
}
