package io.github.composefluent.winrt.runtime

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import windows.foundation.EventRegistrationToken

@WinRTProjectionInboundCallSite
private fun invokeStaticEventSourceHandler(
    handler: windows.foundation.EventHandler<Int>,
    @WinRTProjectionParameter(abiType = "System.Object") sender: Any?,
    @WinRTProjectionParameter value: Int,
): Unit = handler(sender, value).also {
    TODO("Lowered while compiling the static event source test")
}

class EventRuntimeInfrastructureCommonTest {
    @Test
    fun prepared_event_handler_source_preserves_callbacks_and_registration_lifetime() {
        // CsWinRT's generated EventHandlerEventSource subclass selects its closed
        // delegate marshaler. Compare both legacy constructors and the static contract.
        for (mode in 0..2) {
            EventSourceCache.clearForTests()
            TestEventHost(retainHandler = true).use { host ->
                host.createReference().use { owner ->
                    val source = when (mode) {
                        0 -> EventHandlerEventSource<Int>(
                            owner, testEventInterfaceId, WinRTDelegateValueKind.INT32,
                            IInspectableVftblSlots.FirstCustom,
                        )
                        1 -> EventHandlerEventSource<Int>(
                            owner, testEventInterfaceId, WinRTDelegateValueKind.INT32,
                            IInspectableVftblSlots.FirstCustom,
                            winRTProjectionInboundEntryPoint(::invokeStaticEventSourceHandler),
                            testIntEventDescriptor,
                        )
                        else -> EventHandlerEventSource<Int>(
                            owner, WinRTDelegateValueKind.INT32,
                            IInspectableVftblSlots.FirstCustom, testIntEventDescriptor,
                            winRTProjectionInboundEntryPoint(::invokeStaticEventSourceHandler),
                        )
                    }
                    val received = mutableListOf<Int>()
                    val handler = windows.foundation.EventHandler<Int> { sender, value ->
                        assertNull(sender)
                        received += value
                    }
                    fun dispatch(value: Int) {
                        assertEquals(KnownHResults.S_OK.value, ComVtableInvoker.invokeGeneric(
                            instance = host.retainedHandler.asRawComPtr(),
                            slot = WinRTDelegateVftblSlots.Invoke,
                            signature = WinRTDelegateAbiMarshaller.functionSignature(testIntEventDescriptor),
                            args = longArrayOf(0L, value.toLong()),
                        ))
                    }
                    host.failNextAdd = true
                    assertTrue(runCatching { source.subscribe(handler) }.isFailure)
                    source.subscribe(handler)
                    if (mode != 0) {
                        // The C++/WinRT delegate retains its callable until the last native Release.
                        val installed = WinRTInspectableComObject.findManagedValue(host.retainedHandler) as EventSourceState<*>
                        assertSame(installed, installed.eventInvoke)
                    } else {
                        // The escaped raw CCW also exposes its boxed callable to Kotlin.
                        @Suppress("UNCHECKED_CAST")
                        val boxed = WinRTInspectableComObject.findManagedValue(host.retainedHandler) as (List<Any?>) -> Unit
                        boxed(listOf(null, -211))
                        assertEquals(listOf(-211), received)
                        received.clear()
                    }
                    source.subscribe(handler)
                    assertEquals(1, host.registrations)
                    dispatch(7)
                    source.unsubscribe(handler)
                    dispatch(9)
                    assertEquals(listOf(7, 7, 9), received)
                    source.unsubscribe(handler)
                    assertEquals(host.token, host.lastRemovedToken)
                    assertTrue(PlatformAbi.isNull(host.retainedHandler))
                }
            }
            EventSourceCache.clearForTests()
        }
    }

    @Test
    fun prepared_handler_retires_after_registration_without_a_native_owner() {
        // EventSource.Subscribe holds its own ABI reference through registration.
        // A publisher may accept an event token without keeping the delegate.
        TestEventHost(retainHandler = false).use { host ->
            host.createReference().use { owner ->
                val source = EventHandlerEventSource<Int>(
                    owner, WinRTDelegateValueKind.INT32, IInspectableVftblSlots.FirstCustom,
                    testIntEventDescriptor, winRTProjectionInboundEntryPoint(::invokeStaticEventSourceHandler),
                )
                val handler = windows.foundation.EventHandler<Int> { _, _ -> }
                repeat(2) {
                    source.subscribe(handler)
                    assertEquals(it + 1, host.registrations)
                    val pointer = RawAddress(assertNotNull(host.lastAddedHandlerPointerKey))
                    assertNull(WinRTInspectableComObject.tryProbeReferenceCount(pointer))
                }
                source.unsubscribe(handler)
            }
        }
    }

    @Test
    fun vtable_event_registration_preserves_native_ownership_and_recovers_after_failure() {
        // CsWinRT 3.0 EventSource<T>.Subscribe uses a scoped ABI reference; the
        // native event source must retain it beyond add and release it on remove.
        EventSourceCache.clearForTests()
        TestEventHost(retainHandler = true).use { host ->
            host.createReference().use { owner ->
                val source = object : EventSource<(Int) -> Unit>(owner, IInspectableVftblSlots.FirstCustom) {
                    override fun createMarshaler(handler: (Int) -> Unit): WinRTDelegateHandle =
                        WinRTDelegateBridge.createUnitDelegate(testEventInterfaceId, listOf(WinRTDelegateValueKind.INT32)) {
                            handler(it[0] as Int)
                        }
                    override fun createEventSourceState(): EventSourceState<(Int) -> Unit> =
                        object : EventSourceState<(Int) -> Unit>(owner.pointer.asRawAddress(), eventIndex) {
                            override fun createEventInvoke(): (Int) -> Unit = { value ->
                                forEachHandler { it(value) }
                            }
                        }
                }
                val values = mutableListOf<Int>()
                val first: (Int) -> Unit = { values += it }
                val second: (Int) -> Unit = { values += it * 10 }
                host.failNextAdd = true
                assertTrue(runCatching { source.subscribe(first) }.isFailure)
                assertEquals(0, host.registrations)
                try {
                    source.subscribe(first)
                    source.subscribe(second)
                    assertEquals(1, host.registrations)
                    host.dispatch(3)
                    assertEquals(listOf(3, 30), values)
                    source.unsubscribe(first)
                    host.dispatch(4)
                    assertEquals(listOf(3, 30, 40), values)
                    val pointer = host.retainedHandler
                    source.unsubscribe(second)
                    assertEquals(host.token, host.lastRemovedToken)
                    assertNull(WinRTInspectableComObject.tryProbeReferenceCount(pointer))
                } finally {
                    source.unsubscribe(first)
                    source.unsubscribe(second)
                }
            }
        }
        EventSourceCache.clearForTests()
    }

    @Test
    fun event_source_registers_once_and_dispatches_current_handlers() {
        EventSourceCache.clearForTests()

        val owner = WinRTInspectableComObject.inspectableBox("owner", "test.Owner").createPrimaryReference()
        var registrations = 0
        var removals = 0
        var activeDelegate: WinRTDelegateReference? = null
        val token = EventRegistrationToken(0x11223344_00000001)
        val received = mutableListOf<String>()
        val source =
            TestIntEventSource(
                owner = owner,
                addHandler = { _, handler ->
                    registrations += 1
                    activeDelegate?.close()
                    activeDelegate = WinRTDelegateReference.fromAbi(handler.acquireOwnedPointer().asRawAddress(), testIntEventDescriptor)
                    token
                },
                removeHandler = { _, removedToken ->
                    removals += 1
                    assertEquals(token, removedToken)
                    activeDelegate?.close()
                    activeDelegate = null
                },
            )

        val first: (Any?, Int) -> Unit = { _, value -> received += "first:$value" }
        val second: (Any?, Int) -> Unit = { _, value -> received += "second:$value" }

        try {
            source.subscribe(first)
            source.subscribe(second)

            assertEquals(1, registrations)
            activeDelegate!!.invoke(listOf("sender", 7))
            assertEquals(listOf("first:7", "second:7"), received)

            source.unsubscribe(first)
            assertEquals(0, removals)
            activeDelegate!!.invoke(listOf("sender", 9))
            assertEquals(listOf("first:7", "second:7", "second:9"), received)

            source.unsubscribe(second)
            assertEquals(1, removals)
            assertNull(activeDelegate)
        } finally {
            activeDelegate?.close()
            owner.close()
            EventSourceCache.clearForTests()
        }
    }

    @Test
    fun event_source_reregisters_when_cached_delegate_loses_native_references() {
        EventSourceCache.clearForTests()

        val owner = WinRTInspectableComObject.inspectableBox("owner", "test.Owner").createPrimaryReference()
        var registrations = 0
        var removals = 0
        var activeDelegate: WinRTDelegateReference? = null
        val received = mutableListOf<String>()
        val source =
            TestIntEventSource(
                owner = owner,
                addHandler = { _, handler ->
                    registrations += 1
                    activeDelegate?.close()
                    activeDelegate = WinRTDelegateReference.fromAbi(handler.acquireOwnedPointer().asRawAddress(), testIntEventDescriptor)
                    EventRegistrationToken(registrations.toLong())
                },
                removeHandler = { _, _ ->
                    removals += 1
                    activeDelegate?.close()
                    activeDelegate = null
                },
            )

        val first: (Any?, Int) -> Unit = { _, value -> received += "first:$value" }
        val second: (Any?, Int) -> Unit = { _, value -> received += "second:$value" }

        try {
            source.subscribe(first)
            assertEquals(1, registrations)
            activeDelegate!!.close()
            activeDelegate = null

            source.subscribe(second)
            assertEquals(2, registrations)
            assertEquals(0, removals)

            activeDelegate!!.invoke(listOf("sender", 11))
            assertEquals(listOf("second:11"), received)

            source.unsubscribe(second)
            assertEquals(1, removals)
        } finally {
            activeDelegate?.close()
            owner.close()
            EventSourceCache.clearForTests()
        }
    }

    @Test
    fun event_invoke_is_created_after_derived_initialization_and_cached_only_on_success() {
        // CsWinRT EventSourceState<T>.EventInvoke caches one delegate. Kotlin must wait
        // until derived initialization completes before calling its abstract factory.
        val state = object : EventSourceState<() -> Int>(PlatformAbi.nullPointer, 62) {
            private val initialized = true
            var attempts = 0
                private set

            override fun createEventInvoke(): () -> Int {
                check(initialized)
                attempts += 1
                check(attempts > 1)
                return { attempts }
            }
        }
        try {
            assertEquals(0, state.attempts)
            assertFailsWith<IllegalStateException> { state.eventInvoke }
            assertEquals(1, state.attempts)
            val invoke = state.eventInvoke
            assertSame(invoke, state.eventInvoke)
            assertEquals(2, invoke())
            state.close()
            assertSame(invoke, state.eventInvoke)
            assertEquals(2, state.attempts)
        } finally {
            state.close()
        }
    }

    @Test
    fun event_source_state_keeps_single_and_multicast_snapshots_stable() {
        val state = SnapshotTestEventState()
        val calls = mutableListOf<String>()
        lateinit var second: (Int) -> Unit
        val third: (Int) -> Unit = { value -> calls += "third:$value" }
        val first: (Int) -> Unit = { value ->
            calls += "first:$value"
            if (value == 2) {
                state.removeHandler(second)
                state.addHandler(third)
            }
        }
        second = { value -> calls += "second:$value" }

        try {
            state.dispatch(0)
            assertEquals(emptyList(), calls)
            assertFalse(state.hasHandlers())

            state.addHandler(first)
            state.dispatch(1)
            assertEquals(listOf("first:1"), calls)

            calls.clear()
            state.addHandler(second)
            state.dispatch(2)
            assertEquals(listOf("first:2", "second:2"), calls)

            calls.clear()
            state.dispatch(3)
            assertEquals(listOf("first:3", "third:3"), calls)

            state.addHandler(first)
            assertEquals(true, state.removeHandler(first))
            val afterDuplicateRemoval = state.currentHandlers()
            assertEquals(2, afterDuplicateRemoval.size)
            assertSame(first, afterDuplicateRemoval[0])
            assertSame(third, afterDuplicateRemoval[1])

            assertEquals(true, state.removeHandler(third))
            calls.clear()
            state.dispatch(4)
            assertEquals(listOf("first:4"), calls)

            assertEquals(true, state.removeHandler(first))
            assertFalse(state.hasHandlers())
            calls.clear()
            state.dispatch(5)
            assertEquals(emptyList(), calls)
        } finally {
            state.close()
        }
    }

    @Test
    fun single_handler_storage_keeps_the_legacy_snapshot_and_arbitrary_targets_distinct() {
        // An older generated subclass reads the published snapshot. Native dispatch keeps
        // the original target alive across a reentrant handler replacement, as in C++/WinRT.
        val state = object : EventSourceState<Any>(PlatformAbi.nullPointer, 62) {
            override fun createEventInvoke(): Any = this
            fun dispatched(): List<Any> = buildList { forEachHandler { add(it) } }
        }
        try {
            val first = listOf("a handler can also be a list")
            val second = EventSourceHandlerSnapshot(singleHandler = "a handler can also be a snapshot")
            state.addHandler(first)
            val previous = checkNotNull(state.handlerSnapshot)
            assertSame(previous, state.handlerSnapshot)
            assertSame(first, previous.singleHandler)
            state.addHandler(second)
            assertEquals(listOf<Any>(first, second), state.dispatched())
            assertTrue(state.removeHandler(first))
            assertSame(second, state.dispatched().single())
            assertSame(second, checkNotNull(state.handlerSnapshot).singleHandler)
            assertSame(first, previous.singleHandler)
            assertTrue(state.removeHandler(second))
            assertFalse(state.hasHandlers())
        } finally {
            state.close()
        }
    }

    @Test
    fun publisher_delegate_release_ends_subscription_without_native_remove() {
        EventSourceCache.clearForTests()
        EventSourceShutdownRegistry.clearForTests()

        val owner = WinRTInspectableComObject.inspectableBox("owner", "test.Owner").createPrimaryReference()
        var activeDelegate: WinRTDelegateReference? = null
        var removals = 0
        val source =
            TestIntEventSource(
                owner = owner,
                addHandler = { _, handler ->
                    activeDelegate =
                        WinRTDelegateReference.fromAbi(
                            handler.acquireOwnedPointer().asRawAddress(),
                            testIntEventDescriptor,
                        )
                    EventRegistrationToken(0x12345678_00000001)
                },
                removeHandler = { _, _ ->
                    removals += 1
                    activeDelegate?.close()
                    activeDelegate = null
                },
            )

        try {
            val retainedReference = subscribeCapturedHandler(source)

            activeDelegate!!.close()
            activeDelegate = null

            // Do not preflight this weak reference: Native can retain the resolved target for this caller frame.
            drainUntilCleared(retainedReference)
            EventSourceShutdownRegistry.closeAllForTests()

            assertEquals(0, removals)
        } finally {
            EventSourceShutdownRegistry.closeAllForTests()
            activeDelegate?.close()
            owner.close()
            EventSourceCache.clearForTests()
            EventSourceShutdownRegistry.clearForTests()
        }
    }

    @Test
    fun shutdown_registry_does_not_retain_abandoned_subscription_graph() {
        EventSourceShutdownRegistry.clearForTests()

        val host = WinRTInspectableComObject.inspectableBox("owner", "test.Owner")
        val owner = host.createPrimaryReference()
        val abandoned = abandonSubscription(owner)

        try {
            drainUntilCleared(abandoned.publisher)
            drainUntilCleared(abandoned.removalCapture)

            EventSourceShutdownRegistry.closeAllForTests()
            abandoned.nativeDelegate.invoke(listOf("sender", 19))

            assertEquals(emptyList(), abandoned.removals)
            assertEquals(emptyList(), abandoned.received)
        } finally {
            EventSourceShutdownRegistry.closeAllForTests()
            abandoned.nativeDelegate.close()
            owner.close()
            host.close()
            EventSourceShutdownRegistry.clearForTests()
        }
    }

    @Test
    fun event_handler_delegate_does_not_retain_event_source_or_publisher_wrapper() {
        EventSourceCache.clearForTests()
        EventSourceShutdownRegistry.clearForTests()

        val host = WinRTInspectableComObject.inspectableBox("owner", "test.Owner")
        val owner = host.createPrimaryReference()
        val abandoned = abandonEventHandlerSubscription(owner)
        var delegateClosed = false

        try {
            drainUntilCleared(abandoned.source)
            drainUntilCleared(abandoned.publisher)

            abandoned.nativeDelegate.invoke(listOf("sender", 23))
            assertEquals(listOf(23), abandoned.received)

            abandoned.nativeDelegate.close()
            delegateClosed = true
            drainUntilCleared(abandoned.handlerCapture)
            assertNull(EventSourceCache.getState(owner, eventHandlerLifetimeIndex))
        } finally {
            if (!delegateClosed) {
                abandoned.nativeDelegate.close()
            }
            owner.close()
            host.close()
            EventSourceCache.clearForTests()
            EventSourceShutdownRegistry.clearForTests()
        }
    }

    @Test
    fun event_source_shutdown_registry_removes_active_native_registration() {
        EventSourceCache.clearForTests()
        EventSourceShutdownRegistry.clearForTests()

        val owner = WinRTInspectableComObject.inspectableBox("owner", "test.Owner").createPrimaryReference()
        var removals = 0
        var activeDelegate: WinRTDelegateReference? = null
        val token = EventRegistrationToken(0x33445566_00000001)
        val source =
            TestIntEventSource(
                owner = owner,
                addHandler = { _, handler ->
                    activeDelegate?.close()
                    activeDelegate = WinRTDelegateReference.fromAbi(handler.acquireOwnedPointer().asRawAddress(), testIntEventDescriptor)
                    token
                },
                removeHandler = { _, removedToken ->
                    removals += 1
                    assertEquals(token, removedToken)
                    activeDelegate?.close()
                    activeDelegate = null
                },
            )

        try {
            source.subscribe { _, _ -> }

            assertNotNull(activeDelegate)

            EventSourceShutdownRegistry.closeAllForTests()

            assertEquals(1, removals)
            assertNull(activeDelegate)
        } finally {
            activeDelegate?.close()
            owner.close()
            EventSourceCache.clearForTests()
            EventSourceShutdownRegistry.clearForTests()
        }
    }

    @Test
    fun event_source_shutdown_registry_closes_state_when_native_removal_fails() {
        EventSourceCache.clearForTests()
        EventSourceShutdownRegistry.clearForTests()

        val owner = WinRTInspectableComObject.inspectableBox("owner", "test.Owner").createPrimaryReference()
        var activeDelegate: WinRTDelegateReference? = null
        val received = mutableListOf<Int>()
        val source =
            TestIntEventSource(
                owner = owner,
                addHandler = { _, handler ->
                    activeDelegate?.close()
                    activeDelegate = WinRTDelegateReference.fromAbi(handler.acquireOwnedPointer().asRawAddress(), testIntEventDescriptor)
                    EventRegistrationToken(0x77889900_00000001)
                },
                removeHandler = { _, _ ->
                    throw IllegalStateException("native event source is already shutting down")
                },
            )

        try {
            source.subscribe { _, value -> received += value }

            EventSourceShutdownRegistry.closeAllForTests()

            activeDelegate!!.invoke(listOf("sender", 17))
            assertEquals(emptyList(), received)
            assertNull(EventSourceCache.getState(owner, 41))
        } finally {
            activeDelegate?.close()
            owner.close()
            EventSourceCache.clearForTests()
            EventSourceShutdownRegistry.clearForTests()
        }
    }

    @Test
    fun dispatcher_queue_handler_uses_standard_delegate_failure_hresult_in_runtime() {
        val handle = WinRTDelegateBridge.createUnitDelegate(
            iid = IID.DispatcherQueueHandler,
            parameterKinds = emptyList(),
        ) {
            throw IllegalStateException("dispatcher callback failed")
        }

        handle.use {
            it.createReference().use { reference ->
                assertEquals(ExceptionHelpers.E_FAIL, reference.invokeAbi(emptyList()))
            }
        }
    }

    @Test
    fun non_dispatcher_delegate_failures_return_error_hresult() {
        val handle = WinRTDelegateBridge.createUnitDelegate(
            iid = testEventInterfaceId,
            parameterKinds = emptyList(),
        ) {
            throw IllegalStateException("delegate callback failed")
        }

        handle.use {
            it.createReference().use { reference ->
                assertEquals(ExceptionHelpers.E_FAIL, reference.invokeAbi(emptyList()))
            }
        }
    }

    @Test
    fun standard_delegates_round_trip_event_token_through_vtable_slots() {
        TestEventHost().use { host ->
            host.createReference().use { owner ->
                val handle = WinRTDelegateBridge.createUnitDelegate(testEventInterfaceId, listOf(WinRTDelegateValueKind.INT32)) { }
                handle.use {
                    it.createReference().use { handler ->
                        val token =
                            StandardDelegates.addEventHandler(
                                objectReference = owner,
                                addHandlerSlot = IInspectableVftblSlots.FirstCustom,
                                handler = handler,
                            )

                        assertEquals(host.token, token)
                        assertNotNull(host.lastAddedHandlerPointerKey)

                        StandardDelegates.removeEventHandler(
                            objectReference = owner,
                            removeHandlerSlot = IInspectableVftblSlots.FirstCustom + 1,
                            token = token,
                        )

                        assertEquals(host.token, host.lastRemovedToken)
                    }
                }
            }
        }
    }

    @Test
    fun generic_delegate_helper_caches_delegate_per_reference_and_slot() {
        val owner = WinRTInspectableComObject.inspectableBox("owner", "test.Owner").createPrimaryReference()
        try {
            val first = GenericDelegateHelper.createDelegate(owner, 6) { Any() }
            val second = GenericDelegateHelper.createDelegate(owner, 6) { Any() }
            val third = GenericDelegateHelper.createDelegate(owner, 7) { Any() }

            assertSame(first, second)
            assertNotNull(third)
        } finally {
            owner.close()
        }
    }

    @Test
    fun event_source_state_treats_reference_tracker_refs_as_native_refs() {
        val handle = WinRTDelegateBridge.createUnitDelegate(
            iid = testEventInterfaceId,
            parameterKinds = listOf(WinRTDelegateValueKind.OBJECT, WinRTDelegateValueKind.INT32),
        ) { }
        val state =
            object : EventSourceState<(Any?, Int) -> Unit>(PlatformAbi.nullPointer, 61) {
                override fun createEventInvoke(): (Any?, Int) -> Unit = { _, _ -> }
            }

        handle.use {
            it.createReference().use { reference ->
                state.initializeReferenceTracking(reference.pointer.asRawAddress())
                reference.queryInterface(IID.IReferenceTrackerTarget).getOrThrow().use { trackerTarget ->
                    val trackerPointer = trackerTarget.pointer
                    trackerTarget.close()
                    reference.close()

                    assertEquals(false, state.hasComReferences())
                    ComVtableInvoker.invoke(trackerPointer, ReferenceTrackerTargetVftblSlots.AddRefFromReferenceTracker)
                    assertEquals(true, state.hasComReferences())
                    ComVtableInvoker.invoke(trackerPointer, ReferenceTrackerTargetVftblSlots.ReleaseFromReferenceTracker)
                    assertEquals(false, state.hasComReferences())
                }
            }
        }
        // The managed state can outlive the published ABI storage.
        assertFalse(state.hasComReferences())
        state.close()
    }

    @Test
    fun event_source_state_does_not_probe_an_unmanaged_delegate_pointer() {
        FakeUnmanagedDelegateHost.create().use { host ->
            val state =
                object : EventSourceState<(Any?, Int) -> Unit>(PlatformAbi.nullPointer, 62) {
                    override fun createEventInvoke(): (Any?, Int) -> Unit = { _, _ -> }
                }

            try {
                state.initializeReferenceTracking(host.pointer)

                assertFalse(state.hasComReferences())
                assertEquals(0, host.addRefCalls)
                assertEquals(0, host.releaseCalls)
            } finally {
                state.close()
            }
        }
    }

    @Test
    fun event_source_cache_tracks_weak_reference_source_objects() {
        if (!PlatformRuntime.isWindows) {
            return
        }
        EventSourceCache.clearForTests()

        RuntimeScope.initializeMultithreaded().use {
            WinRTRuntime.activateInstance("Windows.Data.Json.JsonObject").getOrThrow().use { instance ->
                fun state() = object : EventSourceState<() -> Unit>(instance.pointer.asRawAddress(), 41) {
                    override fun createEventInvoke(): () -> Unit = {}
                }
                // CsWinRT EventSourceState<T>.OnDispose removes only the weak entry it published.
                state().use { original ->
                    EventSourceCache.create(instance, 41, original.getWeakReferenceForCache())
                    state().use { replacement ->
                        val entry = replacement.getWeakReferenceForCache()
                        EventSourceCache.create(instance, 41, entry)
                        original.close()
                        assertSame(entry, EventSourceCache.getState(instance, 41))
                    }
                    assertNull(EventSourceCache.getState(instance, 41))
                }
            }
        }
    }

    @Test
    fun direct_event_wrapper_preserves_duplicate_tokens_and_native_subscription_lifetime() {
        // CsWinRT EventSource/State share one native subscription for the multicast target.
        // Compare the existing facade and generated direct facade against the same ABI owner.
        for (direct in listOf(false, true)) {
            EventSourceCache.clearForTests()
            val owner = WinRTInspectableComObject.inspectableBox("owner", "test.Owner").createPrimaryReference()
            var registrations = 0
            var removals = 0
            var failNextAdd = true
            var activeDelegate: WinRTDelegateReference? = null
            val received = mutableListOf<Int>()
            val source = TestIntEventSource(
                owner = owner,
                addHandler = { _, handler ->
                    if (failNextAdd) {
                        failNextAdd = false
                        error("Expected registration failure")
                    }
                    registrations++
                    activeDelegate = WinRTDelegateReference.fromAbi(handler.acquireOwnedPointer().asRawAddress(), testIntEventDescriptor)
                    EventRegistrationToken(73)
                },
                removeHandler = { _, token ->
                    assertEquals(EventRegistrationToken(73), token)
                    removals++
                    activeDelegate?.close()
                    activeDelegate = null
                },
            )
            val event = if (direct) WinRTEvent.fromEventSource(source) else WinRTEvent(source)
            val handler: (Any?, Int) -> Unit = { _, value -> received += value }
            try {
                assertEquals(EventRegistrationToken(), event.add(null))
                assertFailsWith<IllegalStateException> { event.add(handler) }
                val first = event.add(handler)
                val second = event.add(handler)
                assertEquals(EventRegistrationToken(Long.MIN_VALUE), first)
                assertEquals(EventRegistrationToken(Long.MIN_VALUE + 1), second)
                assertEquals(1, registrations)
                activeDelegate!!.invoke(listOf(null, 3))
                assertEquals(listOf(3, 3), received)
                assertTrue(event.remove(handler))
                event.remove(EventRegistrationToken(999))
                assertEquals(0, removals)
                activeDelegate!!.invoke(listOf(null, 4))
                assertEquals(listOf(3, 3, 4), received)
                event.remove(first)
                event.remove(second)
                assertFalse(event.remove(handler))
                assertEquals(1, removals)
                assertNull(activeDelegate)
                val next = event.add(handler)
                assertEquals(EventRegistrationToken(Long.MIN_VALUE + 2), next)
                event.remove(next)
                assertEquals(2, registrations)
                assertEquals(2, removals)
            } finally {
                activeDelegate?.close()
                owner.close()
                EventSourceCache.clearForTests()
            }
        }
    }

    private class TestIntEventSource(
        owner: ComObjectReference,
        addHandler: (ComObjectReference, ComObjectReference) -> EventRegistrationToken,
        removeHandler: (ComObjectReference, EventRegistrationToken) -> Unit,
    ) : EventSource<(Any?, Int) -> Unit>(
            objectReference = owner,
            addHandler = addHandler,
            removeHandler = removeHandler,
            index = 41,
        ) {
        override fun createMarshaler(handler: (Any?, Int) -> Unit): WinRTDelegateHandle =
            WinRTDelegateBridge.createUnitDelegate(
                iid = testEventInterfaceId,
                parameterKinds = listOf(WinRTDelegateValueKind.OBJECT, WinRTDelegateValueKind.INT32),
            ) { args ->
                handler(args[0], args[1] as Int)
            }

        override fun createEventSourceState(): EventSourceState<(Any?, Int) -> Unit> =
            object : EventSourceState<(Any?, Int) -> Unit>(nativeObjectReference.pointer.asRawAddress(), eventIndex) {
                override fun createEventInvoke(): (Any?, Int) -> Unit =
                    { sender, value ->
                        forEachHandler { handler -> handler(sender, value) }
                    }
            }
    }

    private class SnapshotTestEventState : EventSourceState<(Int) -> Unit>(PlatformAbi.nullPointer, 63) {
        override fun createEventInvoke(): (Int) -> Unit =
            { value ->
                forEachHandler { handler -> handler(value) }
            }

        fun dispatch(value: Int) {
            eventInvoke(value)
        }

        fun currentHandlers(): List<(Int) -> Unit> = snapshotHandlers()
    }

    private fun subscribeCapturedHandler(
        source: TestIntEventSource,
    ): PlatformManagedWeakReference<HandlerCapture> {
        val retained = HandlerCapture()
        source.subscribe { _, value ->
            retained.lastValue = value
        }
        return PlatformManagedWeakReference(retained)
    }

    private fun abandonSubscription(owner: ComObjectReference): AbandonedSubscription {
        val borrowedPublisher =
            ComObjectReference(
                pointer = owner.pointer,
                interfaceId = owner.interfaceId,
                preventReleaseOnDispose = true,
            )
        val publisherReference = PlatformManagedWeakReference(borrowedPublisher)
        val removalCapture = RemovalCapture()
        val removalCaptureReference = PlatformManagedWeakReference(removalCapture)
        val removals = mutableListOf<EventRegistrationToken>()
        val received = mutableListOf<Int>()
        var nativeDelegate: WinRTDelegateReference? = null

        TestIntEventSource(
            owner = borrowedPublisher,
            addHandler = { _, handler ->
                nativeDelegate =
                    WinRTDelegateReference.fromAbi(
                        handler.acquireOwnedPointer().asRawAddress(),
                        testIntEventDescriptor,
                    )
                EventRegistrationToken(0x22334455_00000001)
            },
            removeHandler = { _, token ->
                removalCapture.calls += 1
                removals += token
            },
        ).subscribe { _, value -> received += value }

        return AbandonedSubscription(
            publisher = publisherReference,
            removalCapture = removalCaptureReference,
            nativeDelegate = nativeDelegate!!,
            removals = removals,
            received = received,
        )
    }

    private fun abandonEventHandlerSubscription(owner: ComObjectReference): AbandonedEventHandlerSubscription {
        val borrowedPublisher =
            ComObjectReference(
                pointer = owner.pointer,
                interfaceId = owner.interfaceId,
                preventReleaseOnDispose = true,
            )
        val publisherReference = PlatformManagedWeakReference(borrowedPublisher)
        var nativeDelegate: WinRTDelegateReference? = null
        val received = mutableListOf<Int>()
        val handlerCapture = HandlerCapture()
        val handlerCaptureReference = PlatformManagedWeakReference(handlerCapture)
        val source =
            EventHandlerEventSource<Int>(
                objectReference = borrowedPublisher,
                interfaceId = testEventInterfaceId,
                argsKind = WinRTDelegateValueKind.INT32,
                addHandler = { _, handler ->
                    nativeDelegate =
                        WinRTDelegateReference.fromAbi(
                            handler.acquireOwnedPointer().asRawAddress(),
                            testIntEventDescriptor,
                        )
                    EventRegistrationToken(0x22334455_00000002)
                },
                removeHandler = { _, _ -> },
                index = eventHandlerLifetimeIndex,
            )
        val sourceReference = PlatformManagedWeakReference(source)

        source.subscribe { _, value ->
            handlerCapture.lastValue = value
            received += value
        }

        return AbandonedEventHandlerSubscription(
            source = sourceReference,
            publisher = publisherReference,
            handlerCapture = handlerCaptureReference,
            nativeDelegate = nativeDelegate!!,
            received = received,
        )
    }

    private fun <T : Any> drainUntilCleared(reference: PlatformManagedWeakReference<T>) {
        repeat(10) {
            PlatformFinalization.drain()
            if (reference.get() == null) {
                return
            }
            val pressure = List(128) { ByteArray(1024) }
            assertEquals(128, pressure.size)
        }
        assertNull(reference.get())
    }

    private data class HandlerCapture(
        var lastValue: Int = 0,
    )

    private data class RemovalCapture(
        var calls: Int = 0,
    )

    private data class AbandonedSubscription(
        val publisher: PlatformManagedWeakReference<ComObjectReference>,
        val removalCapture: PlatformManagedWeakReference<RemovalCapture>,
        val nativeDelegate: WinRTDelegateReference,
        val removals: MutableList<EventRegistrationToken>,
        val received: MutableList<Int>,
    )

    private data class AbandonedEventHandlerSubscription(
        val source: PlatformManagedWeakReference<EventHandlerEventSource<Int>>,
        val publisher: PlatformManagedWeakReference<ComObjectReference>,
        val handlerCapture: PlatformManagedWeakReference<HandlerCapture>,
        val nativeDelegate: WinRTDelegateReference,
        val received: MutableList<Int>,
    )

    private class FakeUnmanagedDelegateHost private constructor(
        private val scope: NativeScope,
        private val callbacks: List<NativeCallbackHandle>,
        val pointer: RawAddress,
    ) : AutoCloseable {
        var addRefCalls: Int = 0
            private set
        var releaseCalls: Int = 0
            private set

        override fun close() {
            callbacks.asReversed().forEach(NativeCallbackHandle::close)
            scope.close()
        }

        private fun queryInterface(args: List<Any?>): Int {
            PlatformAbi.writePointer(args[2] as RawAddress, PlatformAbi.nullPointer)
            return KnownHResults.E_NOINTERFACE.value
        }

        private fun addRef(): Int {
            addRefCalls += 1
            return 1
        }

        private fun release(): Int {
            releaseCalls += 1
            return 0
        }

        companion object {
            fun create(): FakeUnmanagedDelegateHost {
                val scope = PlatformAbi.confinedScope()
                lateinit var host: FakeUnmanagedDelegateHost
                val queryInterfaceCallback =
                    ComAbiInteropBridge.createRawInt32Callback(
                        listOf(ComAbiValueKind.Pointer, ComAbiValueKind.Pointer, ComAbiValueKind.Pointer),
                    ) { args -> host.queryInterface(args) }
                val addRefCallback =
                    ComAbiInteropBridge.createRawInt32Callback(listOf(ComAbiValueKind.Pointer)) {
                        host.addRef()
                    }
                val releaseCallback =
                    ComAbiInteropBridge.createRawInt32Callback(listOf(ComAbiValueKind.Pointer)) {
                        host.release()
                    }
                val vtable = PlatformAbi.allocatePointerArray(scope, 3)
                PlatformAbi.writePointerAt(vtable, IUnknownVftblSlots.QueryInterface, queryInterfaceCallback.pointer)
                PlatformAbi.writePointerAt(vtable, IUnknownVftblSlots.AddRef, addRefCallback.pointer)
                PlatformAbi.writePointerAt(vtable, IUnknownVftblSlots.Release, releaseCallback.pointer)
                val objectMemory = PlatformAbi.allocatePointerSlot(scope)
                PlatformAbi.writePointer(objectMemory, vtable)

                host =
                    FakeUnmanagedDelegateHost(
                        scope = scope,
                        callbacks = listOf(queryInterfaceCallback, addRefCallback, releaseCallback),
                        pointer = objectMemory,
                    )
                return host
            }
        }
    }

    private class TestEventHost(private val retainHandler: Boolean = false) : AutoCloseable {
        var retainedHandler: RawAddress = PlatformAbi.nullPointer
            private set
        var failNextAdd = false
        var registrations = 0
            private set

        fun dispatch(value: Int) {
            WinRTPlatformApi.checkSucceededRaw(ComVtableInvoker.invokeArgs(retainedHandler.asRawComPtr(), 3, value))
        }

        private fun releaseHandler() {
            val pointer = retainedHandler
            retainedHandler = PlatformAbi.nullPointer
            disposeComAbi(pointer)
        }

        val token = EventRegistrationToken(0x55667788_00000002)
        var lastAddedHandlerPointerKey: Long? = null
        var lastRemovedToken: EventRegistrationToken? = null

        private val host =
            WinRTInspectableComObject(
                interfaceDefinitions =
                    listOf(
                        WinRTInspectableInterfaceDefinition(
                            interfaceId = testEventOwnerInterfaceId,
                            methods =
                                listOf(
                                    WinRTInspectableMethodDefinition(ComMethodSignatures.HResult_Ptr_Ptr) { args ->
                                        if (failNextAdd) {
                                            failNextAdd = false
                                            KnownHResults.E_FAIL.value
                                        } else {
                                            val pointer = args[0] as RawAddress
                                            if (retainHandler) {
                                                releaseHandler()
                                                WinRTPlatformApi.addRefRaw(pointer)
                                                retainedHandler = pointer
                                            }
                                            registrations += 1
                                            lastAddedHandlerPointerKey = PlatformAbi.pointerKey(pointer)
                                            EventRegistrationToken.copyTo(token, args[1] as RawAddress)
                                            KnownHResults.S_OK.value
                                        }
                                    },
                                    WinRTInspectableMethodDefinition(ComMethodSignatures.HResult_Int64) { args ->
                                        lastRemovedToken = EventRegistrationToken(args[0] as Long)
                                        releaseHandler()
                                        KnownHResults.S_OK.value
                                    },
                                ),
                        ),
                    ),
                runtimeClassName = "test.EventHost",
            )

        fun createReference(): ComObjectReference = host.createPrimaryReference()

        override fun close() {
            releaseHandler()
            host.close()
        }
    }

    companion object {
        private val testEventInterfaceId = Guid("0f0f0f0f-1111-2222-3333-444444444444")
        private val testEventOwnerInterfaceId = Guid("10101010-1111-2222-3333-555555555555")
        private const val eventHandlerLifetimeIndex = 73
        private val testIntEventDescriptor =
            WinRTDelegateDescriptor(
                interfaceId = testEventInterfaceId,
                parameterKinds = listOf(WinRTDelegateValueKind.OBJECT, WinRTDelegateValueKind.INT32),
            )
    }
}
