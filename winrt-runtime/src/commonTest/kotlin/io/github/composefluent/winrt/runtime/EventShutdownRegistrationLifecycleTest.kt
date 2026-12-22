package io.github.composefluent.winrt.runtime

import kotlin.test.Test
import kotlin.test.assertEquals
import windows.foundation.EventRegistrationToken

class EventShutdownRegistrationLifecycleTest {
    @Test
    fun shutdown_does_not_send_a_retired_publishers_token_to_a_reused_address() =
        checkPublisherReplacement(retirePublisher = true)

    @Test
    fun shutdown_can_still_resolve_the_same_publisher_after_state_replacement() =
        checkPublisherReplacement(retirePublisher = false)

    private fun checkPublisherReplacement(retirePublisher: Boolean) {
        if (!PlatformRuntime.isWindows) return
        EventSourceCache.clearForTests()
        EventSourceShutdownRegistry.clearForTests()
        RuntimeScope.initializeMultithreaded().use {
            WinRTRuntime.activateInstance("Windows.Data.Json.JsonObject").getOrThrow().use { owner ->
                val pointer = owner.pointer.asRawAddress()
                val old = State(pointer, 41)
                val current = State(pointer, 41)
                val removed = mutableListOf<Long>()
                val remove: (ComObjectReference, EventRegistrationToken) -> Unit = { _, token -> removed += token.value }
                try {
                    owner.queryInterface(owner.interfaceId).getOrThrow().use { original ->
                        assertEquals(pointer, original.pointer.asRawAddress())
                        // Reuse the very first record at the new publisher too. Its
                        // identity must not authorize the displaced registration.
                        if (retirePublisher) EventSourceCache.create(original, 41, current.getWeakReferenceForCache())
                        EventSourceCache.create(original, 41, old.getWeakReferenceForCache())
                        EventSourceShutdownRegistry.registerCallback(
                            original, old.getWeakReferenceForCache(), EventRegistrationToken(1), remove,
                        )
                    }
                    // Force the same address and index without relying on allocator reuse.
                    // Only the retired case installs a different publisher cache entry.
                    if (retirePublisher) EventSourceCache.clearForTests()
                    EventSourceCache.create(owner, 41, current.getWeakReferenceForCache())
                    assertEquals(current.getWeakReferenceForCache(), EventSourceCache.getState(owner, 41))
                    EventSourceShutdownRegistry.closeAllForTests()
                    assertEquals(if (retirePublisher) emptyList() else listOf(1L), removed)
                    assertEquals(current.getWeakReferenceForCache(), EventSourceCache.getState(owner, 41))
                } finally {
                    old.close()
                    current.close()
                    EventSourceShutdownRegistry.clearForTests()
                    EventSourceCache.clearForTests()
                    winRTKeepAlive(remove)
                }
            }
        }
    }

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
