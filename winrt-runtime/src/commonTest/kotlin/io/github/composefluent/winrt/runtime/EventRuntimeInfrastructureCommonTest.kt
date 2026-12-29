package io.github.composefluent.winrt.runtime

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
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
    fun xaml_manual_removal_releases_the_publisher_before_lifetime_close() {
        if (!PlatformRuntime.isWindows) return
        RuntimeScope.initializeMultithreaded().use {
            TestEventHost(retainHandler = true).use { host ->
                host.createReference().use { owner ->
                    val source = preparedIntSource(owner)
                    val event = WinRTEvent.fromXamlEventSource(source)
                    val order = mutableListOf<Int>()
                    val lifetime = WinRTLifetime()
                    val handler = windows.foundation.EventHandler<Int> { _, _ -> order += 0 }
                    lifetime.use {
                        lifetime.capture {
                            onClose { order += 1 }
                            event.add(handler)
                            repeat(256) { i ->
                                val token = event.add(handler)
                                if (i % 2 == 0) event.remove(token) else assertTrue(event.remove(handler))
                                if (i == 127) onClose { order += 2 }
                            }
                            assertEquals(3, retainedResourceCount)
                            host.invokeStatic(5)
                            assertEquals(listOf(0), order)
                            assertTrue(event.remove(handler))
                            assertEquals(2, retainedResourceCount)
                            assertTrue(PlatformAbi.isNull(host.retainedHandler))
                            event.add(handler)
                        }
                    }
                    assertEquals(0, lifetime.retainedResourceCount)
                    assertEquals(listOf(0, 2, 1), order)
                    assertEquals(2, host.registrations)
                    assertTrue(PlatformAbi.isNull(host.retainedHandler))
                }
            }
        }
    }

    @Test
    fun xaml_lifetime_removes_only_its_own_tokens_from_a_shared_native_callback() {
        if (!PlatformRuntime.isWindows) return
        RuntimeScope.initializeMultithreaded().use {
            TestEventHost(retainHandler = true).use { host ->
                host.createReference().use { owner ->
                    val source = preparedIntSource(owner)
                    val event = WinRTEvent.fromXamlEventSource(source)
                    val shared = WinRTEvent.fromEventSource(source)
                    val calls = mutableListOf<Int>()
                    val first = WinRTLifetime()
                    val second = WinRTLifetime()
                    val handler = windows.foundation.EventHandler<Int> { _, _ -> calls += 1 }
                    val explicit = first.capture {
                        event.add(handler)
                        val early = event.add(handler)
                        event.remove(early)
                        event.addUnscoped { _, _ -> calls += 2 }
                    }
                    val independent = first.capture { shared.add { _, _ -> calls += 3 } }
                    second.capture { event.add(handler) }
                    host.invokeStatic(7)
                    assertEquals(listOf(1, 2, 3, 1), calls)
                    first.close()
                    calls.clear()
                    host.invokeStatic(7)
                    assertEquals(listOf(2, 3, 1), calls)
                    event.remove(explicit)
                    second.close()
                    calls.clear()
                    host.invokeStatic(7)
                    assertEquals(listOf(3), calls)
                    shared.remove(independent)
                    assertEquals(1, host.registrations)
                    assertEquals(host.token, host.lastRemovedToken)
                    assertTrue(PlatformAbi.isNull(host.retainedHandler))

                    val closing = WinRTLifetime()
                    host.afterTokenWrite = closing::close
                    closing.capture { event.add(handler) }
                    assertEquals(2, host.registrations)
                    assertFalse(event.remove(handler))
                    assertTrue(PlatformAbi.isNull(host.retainedHandler))
                }
            }
        }
    }

    @Test
    fun source_constructor_token_removes_the_original_callback_occurrence() =
        assertSourceTokenRemovesOriginalOccurrence(direct = false)

    @Test
    fun source_factory_token_removes_the_original_callback_occurrence() =
        assertSourceTokenRemovesOriginalOccurrence(direct = true)

    private fun assertSourceTokenRemovesOriginalOccurrence(direct: Boolean) {
        if (!PlatformRuntime.isWindows) return
        RuntimeScope.initializeMultithreaded().use {
            TestEventHost(retainHandler = true).use { host ->
                host.createReference().use { owner ->
                    val source = preparedIntSource(owner)
                    fun facade() = if (direct) WinRTEvent.fromEventSource(source) else WinRTEvent(source)
                    val first = facade()
                    val second = facade()
                    val calls = mutableListOf<Int>()
                    class EqualHandler(val id: Int) : windows.foundation.EventHandler<Int> {
                        override fun invoke(sender: Any?, args: Int) { calls += id }
                        override fun equals(other: Any?): Boolean = other is EqualHandler
                        override fun hashCode() = 3
                    }
                    val a = EqualHandler(1)
                    val b = EqualHandler(2)
                    fun dispatch(): List<Int> {
                        calls.clear()
                        host.invokeStatic(7)
                        return calls.toList()
                    }
                    val one = first.add(a)
                    val two = second.add(b)
                    val three = first.add(a)
                    assertEquals(one, two)
                    assertEquals(listOf(1, 2, 1), dispatch())
                    first.remove(windows.foundation.EventRegistrationToken(one.value))
                    assertEquals(listOf(2, 1), dispatch())
                    second.remove(two)
                    assertEquals(listOf(1), dispatch())
                    first.remove(three)
                    assertEquals(host.token, host.lastRemovedToken)
                    assertTrue(PlatformAbi.isNull(host.retainedHandler))

                    // Removing a raw subscription also shifts later tagged positions.
                    val raw = windows.foundation.EventHandler<Int> { _, _ -> calls += 0 }
                    source.subscribe(raw)
                    val aToken = first.add(a)
                    val bToken = second.add(b)
                    source.unsubscribe(raw)
                    first.remove(aToken)
                    assertEquals(listOf(2), dispatch())
                    second.remove(bToken)
                    assertTrue(PlatformAbi.isNull(host.retainedHandler))

                    val stale = first.add(a)
                    source.unsubscribe(a)
                    val replacement = first.add(a)
                    first.remove(stale)
                    assertEquals(listOf(1), dispatch())
                    first.remove(replacement)
                    assertTrue(PlatformAbi.isNull(host.retainedHandler))

                    val before = first.add(a)
                    source.subscribe(raw)
                    var comparing = true
                    val reentrant = object : windows.foundation.EventHandler<Int> {
                        override fun invoke(sender: Any?, args: Int) { calls += 3 }
                        override fun equals(other: Any?): Boolean {
                            if (comparing && other === raw) {
                                comparing = false
                                first.remove(before)
                            }
                            return this === other
                        }
                        override fun hashCode() = 7
                    }
                    val after = second.add(reentrant)
                    source.unsubscribe(raw)
                    assertTrue(!comparing)
                    assertEquals(listOf(3), dispatch())
                    second.remove(after)
                    assertTrue(PlatformAbi.isNull(host.retainedHandler))
                }
            }
        }
    }

    @Test
    fun source_event_discarded_tokens_remain_local_to_their_registration() {
        if (!PlatformRuntime.isWindows) return
        RuntimeScope.initializeMultithreaded().use {
            TestEventHost(retainHandler = true).use { host ->
                host.createReference().use { owner ->
                    val source = preparedIntSource(owner)
                    val first = WinRTEvent.fromEventSource(source)
                    val second = WinRTEvent.fromEventSource(source)
                    val observed = mutableListOf<Int>()
                    val handlers = List(4) { id ->
                        adaptWinRTEventHandler<Int>({ _: Any?, _: Int -> observed += id }, testIntEventDescriptor)
                    }
                    first += handlers[0]
                    second += handlers[1]
                    val a = first.add(handlers[2])
                    val b = second.add(handlers[3])
                    assertEquals(Long.MIN_VALUE + 1, a.value)
                    assertEquals(a, b)
                    assertTrue(a !== b)
                    first += handlers[0]
                    second += handlers[0]
                    first.remove(windows.foundation.EventRegistrationToken(Long.MIN_VALUE + 2))
                    first.remove(windows.foundation.EventRegistrationToken(Long.MIN_VALUE))
                    host.invokeStatic(7)
                    assertEquals(listOf(1, 2, 3, 0), observed)
                    assertTrue(second.remove(handlers[0]))
                    // Refill after removal, then promote five active registrations to the token index.
                    repeat(3) { second += handlers[3] }
                    repeat(3) { assertTrue(second.remove(handlers[3])) }
                    assertTrue(second.remove(handlers[1]))
                    first.remove(a)
                    second.remove(b)
                    assertEquals(host.token, host.lastRemovedToken)
                    assertTrue(PlatformAbi.isNull(host.retainedHandler))

                    val third = WinRTEvent.fromEventSource(source)
                    val fourth = WinRTEvent.fromEventSource(source)
                    val exposedA = third.add(handlers[0])
                    val exposedB = fourth.add(handlers[1])
                    assertEquals(Long.MIN_VALUE, exposedA.value)
                    assertEquals(exposedA, exposedB)
                    assertTrue(exposedA !== exposedB)
                    third.remove(exposedA)
                    fourth.remove(exposedB)
                    assertTrue(PlatformAbi.isNull(host.retainedHandler))
                }
            }
        }
    }

    @Test
    fun concurrent_source_subscriptions_keep_their_synthetic_tokens_and_handlers() {
        if (!PlatformRuntime.isWindows) return
        RuntimeScope.initializeMultithreaded().use {
            for (direct in listOf(false, true)) {
                TestEventHost(retainHandler = true).use { host ->
                    host.createReference().use { owner ->
                        val source = preparedIntSource(owner)
                        val event = if (direct) WinRTEvent.fromEventSource(source) else WinRTEvent(source)
                        val observed = mutableListOf<Int>()
                        val handlers = List(32) { id -> windows.foundation.EventHandler<Int> { _, _ -> observed += id } }
                        // Keep the native registration alive even if both removals
                        // arrive before the second subscription on the tested facade.
                        val peer = WinRTEvent.fromEventSource(source)
                        val anchor = peer.add(windows.foundation.EventHandler<Int> { _, _ -> })
                        val early = adaptWinRTEventHandler<Int>({ _: Any?, _: Int -> observed += -1 }, testIntEventDescriptor)
                        val first = event.add(early)
                        val registrations = runBlocking {
                            val start = CompletableDeferred<Unit>()
                            val workers = (0 until 4).map { worker ->
                                async(Dispatchers.Default) {
                                    start.await()
                                    RuntimeScope.initializeMultithreaded().use {
                                        if (worker == 0) event.remove(first)
                                        if (worker == 1) event.remove(early)
                                        (worker until handlers.size step 4).map { id -> id to event.add(handlers[id]) }
                                    }
                                }
                            }
                            start.complete(Unit)
                            workers.awaitAll().flatten()
                        }
                        peer.remove(anchor)
                        assertFalse(event.remove(early))
                        assertEquals(handlers.size, registrations.map { it.second }.toSet().size)
                        assertEquals(1, host.registrations)
                        registrations.filter { it.first % 2 == 0 }.forEach { event.remove(it.second) }
                        host.invokeStatic(7)
                        val remaining = (1 until handlers.size step 2).toList()
                        assertEquals(remaining, observed.sorted())
                        remaining.forEach { assertTrue(event.remove(handlers[it])) }
                        assertEquals(host.token, host.lastRemovedToken)
                        assertTrue(PlatformAbi.isNull(host.retainedHandler))
                    }
                }
            }
        }
    }


    @Test
    fun closing_state_during_event_add_releases_its_late_shutdown_registration() {
        if (!PlatformRuntime.isWindows) return
        RuntimeScope.initializeMultithreaded().use {
            EventSourceShutdownRegistry.clearForTests()
            try {
                WinRTInspectableComObject.inspectableBox("owner", "test.ReentrantAdd").use { host ->
                    host.createPrimaryReference().use { owner ->
                        drainUntilCleared(subscribeAndCloseDuringAdd(owner))
                    }
                }
            } finally {
                EventSourceShutdownRegistry.clearForTests()
                EventSourceCache.clearForTests()
            }
        }
    }

    private fun subscribeAndCloseDuringAdd(owner: ComObjectReference): PlatformManagedWeakReference<EventSourceState.CacheReference> {
        lateinit var state: EventSourceState<() -> Unit>
        val source = object : EventSource<() -> Unit>(
            owner,
            { _, _ ->
                state.close()
                EventRegistrationToken(1)
            },
            { _, _ -> },
            41,
        ) {
            override fun createMarshaler(handler: () -> Unit): WinRTDelegateHandle =
                WinRTDelegateBridge.createUnitDelegate(testEventInterfaceId, emptyList()) { handler() }

            override fun createEventSourceState(): EventSourceState<() -> Unit> =
                object : EventSourceState.Callback<() -> Unit>(owner.pointer.asRawAddress(), eventIndex) {
                    override fun createEventInvoke(): () -> Unit = { forEachHandler { it() } }
                }.also { state = it }
        }
        source.subscribe {}
        val entry = state.getWeakReferenceForCache()
        assertTrue(entry.disposed)
        return PlatformManagedWeakReference(entry)
    }

    @Test
    fun weak_reference_acquisition_cannot_republish_a_removed_event_over_its_replacement() =
        checkEventReplacementDuringWeakCall(duringResolve = false)

    @Test
    fun weak_reference_resolution_observes_the_new_registration_after_reentrant_replacement() =
        checkEventReplacementDuringWeakCall(duringResolve = true)

    private fun checkEventReplacementDuringWeakCall(duringResolve: Boolean) {
        if (!PlatformRuntime.isWindows) return
        RuntimeScope.initializeMultithreaded().use {
            EventSourceCache.clearForTests()
            var reenter: (() -> Unit)? = null
            fun replaceOnce() {
                val callback = reenter ?: return
                reenter = null
                callback()
            }
            var target: ManagedWeakTarget<ComObjectReference>? = null
            var weakReleases = 0
            val weak = WinRTInspectableComObject(
                interfaceDefinitions = listOf(
                    WinRTInspectableInterfaceDefinition(
                        interfaceId = IID.IWeakReference,
                        baseKind = WinRTComInterfaceBaseKind.IUnknown,
                        methods = listOf(WinRTInspectableMethodDefinition(ComMethodSignatures.HResult_Ptr_Ptr) { args ->
                            if (duringResolve) replaceOnce()
                            val iid = PlatformAbi.readGuid(args[0] as RawAddress)
                            val pointer = target?.get()?.queryInterface(iid)?.getOrNull()?.use {
                                it.acquireOwnedPointer().asRawAddress()
                            }
                            PlatformAbi.writePointer(args[1] as RawAddress, pointer ?: RawAddress.Null)
                            KnownHResults.S_OK.value
                        }),
                    ),
                ),
                defaultInterfaceId = IID.IWeakReference,
                cleanupAction = { weakReleases++ },
            )
            val publisher = WinRTInspectableComObject(
                interfaceDefinitions = listOf(
                    WinRTInspectableInterfaceDefinition(interfaceId = testEventOwnerInterfaceId, methods = emptyList()),
                    WinRTInspectableInterfaceDefinition(
                        interfaceId = IID.IWeakReferenceSource,
                        baseKind = WinRTComInterfaceBaseKind.IUnknown,
                        methods = listOf(WinRTInspectableMethodDefinition(ComMethodSignatures.HResult_Ptr) { args ->
                            if (!duringResolve) replaceOnce()
                            weak.createPrimaryReference().use {
                                PlatformAbi.writePointer(args[0] as RawAddress, it.acquireOwnedPointer().asRawAddress())
                            }
                            KnownHResults.S_OK.value
                        }),
                    ),
                ),
                runtimeClassName = "test.ReentrantWeakPublisher",
                )
            val delegates = mutableMapOf<Long, WinRTDelegateReference>()
            val removed = mutableListOf<Long>()
            try {
                publisher.createPrimaryReference().use { owner ->
                    target = ManagedWeakTarget.of(owner)
                    var next = 0L
                    fun source() = TestIntEventSource(owner, { _, reference ->
                        val token = ++next
                        delegates[token] = requireNotNull(
                            WinRTDelegateReference.fromAbi(reference.acquireOwnedPointer().asRawAddress(), testIntEventDescriptor),
                        )
                        EventRegistrationToken(token)
                    }, { _, token ->
                        removed += token.value
                        delegates.remove(token.value)?.close()
                    })
                    val first: (Any?, Int) -> Unit = { _, _ -> error("removed") }
                    val replacement: (Any?, Int) -> Unit = { _, _ -> }
                    val original = source()
                    // Resolve runs while an existing entry still owns the weak interface.
                    if (duringResolve) original.subscribe(first)
                    reenter = {
                        original.unsubscribe(first)
                        source().subscribe(replacement)
                    }
                    if (!duringResolve) {
                        original.subscribe(first)
                        assertEquals(listOf(1L), removed)
                    }
                    source().unsubscribe(replacement)
                    assertNull(reenter)
                    assertEquals(listOf(1L, 2L), removed)
                    assertTrue(delegates.isEmpty())
                    assertNull(EventSourceCache.getState(owner, 41))
                }
            } finally {
                reenter = null
                delegates.values.forEach { it.close() }
                EventSourceCache.clearForTests()
                EventSourceShutdownRegistry.clearForTests()
                publisher.close()
                weak.close()
            }
            assertEquals(1, weakReleases)
        }
    }


    @Test
    fun subscribe_during_native_remove_gets_a_new_token_before_delegate_release() =
        checkNativeRemovalReentry(releaseFirst = false)

    @Test
    fun subscribe_during_native_remove_keeps_the_new_token_after_delegate_release() =
        checkNativeRemovalReentry(releaseFirst = true)

    @Test
    fun another_source_can_subscribe_during_native_remove_on_the_same_publisher() {
        if (!PlatformRuntime.isWindows) return
        RuntimeScope.initializeMultithreaded().use {
            checkNativeRemovalReentry(releaseFirst = false, shared = true)
        }
    }

    @Test
    fun failed_native_remove_allows_reuse_of_the_live_token() =
        checkNativeRemovalReentry(releaseFirst = false, failFirst = true)

    @Test
    fun shutdown_during_explicit_remove_revokes_each_token_once() =
        checkNativeRemovalReentry(releaseFirst = false, shutdown = Shutdown.DURING_REMOVE)

    @Test
    fun subscription_from_shutdown_remove_survives_the_drain() =
        checkNativeRemovalReentry(releaseFirst = false, shutdown = Shutdown.INSTEAD_OF_REMOVE)

    private enum class Shutdown { DURING_REMOVE, INSTEAD_OF_REMOVE }

    private fun checkNativeRemovalReentry(
        releaseFirst: Boolean,
        shared: Boolean = false,
        failFirst: Boolean = false,
        shutdown: Shutdown? = null,
    ) {
        EventSourceShutdownRegistry.clearForTests()
        EventSourceCache.clearForTests()
        val host = if (shared) null else WinRTInspectableComObject.inspectableBox("owner", "test.Owner")
        val owner = host?.createPrimaryReference()
            ?: WinRTRuntime.activateInstance("Windows.Data.Json.JsonObject").getOrThrow()
        val delegates = mutableMapOf<Long, WinRTDelegateReference>()
        val removed = mutableListOf<Long>()
        val received = mutableListOf<Int>()
        var next = 0L
        val first: (Any?, Int) -> Unit = { _, _ -> error("removed handler") }
        val replacement: (Any?, Int) -> Unit = { _, value -> received += value }
        lateinit var subscriber: WinRTEvent<(Any?, Int) -> Unit>
        fun source() = TestIntEventSource(owner, { _, reference ->
            val token = ++next
            delegates[token] = requireNotNull(
                WinRTDelegateReference.fromAbi(reference.acquireOwnedPointer().asRawAddress(), testIntEventDescriptor),
            )
            EventRegistrationToken(token)
        }, { _, token ->
            removed += token.value
            if (shutdown == Shutdown.DURING_REMOVE && token.value == 1L) {
                if (removed.size > 1) return@TestIntEventSource
                EventSourceShutdownRegistry.closeAllForTests()
            }
            if (failFirst && removed.size == 1) error("native remove failed")
            val previous = delegates.getValue(token.value)
            if (releaseFirst) previous.close()
            if (!failFirst && token.value == 1L) subscriber.add(replacement)
            if (!releaseFirst) previous.close()
            delegates.remove(token.value)
        })
        try {
            val original = source()
            val event = WinRTEvent.fromEventSource(original)
            subscriber = if (shared) WinRTEvent.fromEventSource(source()) else event
            val token = event.add(first)
            if (failFirst) {
                kotlin.test.assertFailsWith<IllegalStateException> { event.remove(token) }
                event.add(replacement)
            } else if (shutdown == Shutdown.INSTEAD_OF_REMOVE) {
                EventSourceShutdownRegistry.closeAllForTests()
            } else {
                event.remove(token)
            }
            // A nested add can reuse the detached registration, never its public token.
            event.remove(token)
            val expectedToken = if (failFirst) 1L else 2L
            assertEquals(listOf(expectedToken), delegates.keys.toList())
            delegates.getValue(expectedToken).invoke(listOf("sender", 17))
            assertEquals(listOf(17), received)
            if (shared) original.unsubscribe(replacement) else assertTrue(event.remove(replacement))
            assertEquals(listOf(1L, expectedToken), removed)
            assertTrue(delegates.isEmpty())
        } finally {
            delegates.values.forEach { it.close() }
            owner.close()
            host?.close()
            EventSourceCache.clearForTests()
            EventSourceShutdownRegistry.clearForTests()
        }
    }

    private enum class Mutation { APPEND, REPLACE, MOVE }

    @Test
    fun unsubscribe_keeps_handler_added_during_equality() = checkReentrantRemoval(Mutation.APPEND)

    @Test
    fun unsubscribe_keeps_replacement_registration_created_during_equality() = checkReentrantRemoval(Mutation.REPLACE)

    @Test
    fun unsubscribe_removes_original_occurrence_after_indices_shift_during_equality() =
        checkReentrantRemoval(Mutation.MOVE)

    private fun checkReentrantRemoval(mutation: Mutation) {
        EventSourceCache.clearForTests()
        val owner = WinRTInspectableComObject.inspectableBox("owner", "test.Owner").createPrimaryReference()
        var active: WinRTDelegateReference? = null
        var adds = 0L
        val removed = mutableListOf<Long>()
        val calls = mutableListOf<String>()
        val source = TestIntEventSource(owner, { _, reference ->
            active = WinRTDelegateReference.fromAbi(reference.acquireOwnedPointer().asRawAddress(), testIntEventDescriptor)
            EventRegistrationToken(++adds)
        }, { _, token ->
            assertEquals(EventRegistrationToken(adds), token)
            removed += adds
            active?.close()
            active = null
        })
        val probe: (Any?, Int) -> Unit = { _, _ -> error("probe") }
        val additional: (Any?, Int) -> Unit = { _, _ -> calls += "additional" }
        var comparisons = 0
        val target = object : (Any?, Int) -> Unit {
            override fun invoke(sender: Any?, value: Int) { calls += "target" }
            override fun hashCode() = 0
            override fun equals(other: Any?): Boolean {
                if (other !== probe) return other === this
                check(++comparisons == 1)
                when (mutation) {
                    Mutation.APPEND -> source.subscribe(additional)
                    Mutation.REPLACE -> {
                        source.unsubscribe(this)
                        source.subscribe(additional)
                    }
                    Mutation.MOVE -> {
                        source.unsubscribe(additional)
                        source.subscribe(additional)
                        source.subscribe(this)
                    }
                }
                return true
            }
        }
        try {
            if (mutation == Mutation.MOVE) source.subscribe(additional)
            source.subscribe(target)
            source.unsubscribe(probe)
            assertEquals(1, comparisons)
            assertEquals(if (mutation == Mutation.REPLACE) listOf(1L) else emptyList(), removed)
            assertNotNull(active).invoke(listOf("sender", 1))
            assertEquals(if (mutation == Mutation.MOVE) listOf("additional", "target") else listOf("additional"), calls)
            source.unsubscribe(additional)
            if (mutation == Mutation.MOVE) source.unsubscribe(target)
            assertEquals(if (mutation == Mutation.REPLACE) listOf(1L, 2L) else listOf(1L), removed)
            assertNull(active)
        } finally {
            active?.close()
            owner.close()
            EventSourceCache.clearForTests()
        }
    }

    @Test
    fun raw_event_preserves_the_borrowed_sender_and_floating_point_bits() {
        if (!PlatformRuntime.isWindows) return
        val iid = ParameterizedInterfaceId.createFromParameterizedInterface(
            Guid(IID.EVENT_HANDLER_GENERIC), WinRTTypeSignature.float64(),
        )
        val kind = WinRTDelegateValueKind.DOUBLE
        val descriptor = WinRTDelegateDescriptor(iid, listOf(WinRTDelegateValueKind.OBJECT, kind))
        val sender = Any()
        val bits = 0xfff8_1234_89ab_cdefUL.toLong()
        TestEventHost(retainHandler = true).use { host ->
            host.createReference().use { owner ->
                val source = EventHandlerEventSource<Double>(
                    owner, iid, kind, IInspectableVftblSlots.FirstCustom, delegateDescriptor = descriptor,
                )
                var calls = 0
                val handler = windows.foundation.EventHandler<Double> { from, value ->
                    assertSame(sender, from)
                    assertEquals(bits, value.toRawBits())
                    calls++
                }
                source.subscribe(handler)
                WinRTInspectableComObject.inspectableBox(sender).use { box ->
                    val before = box.currentReferenceCount()
                    box.createPrimaryReference().use { reference ->
                        assertEquals(KnownHResults.S_OK.value, ComVtableInvoker.invokeGeneric(
                            host.retainedHandler.asRawComPtr(), WinRTDelegateVftblSlots.Invoke,
                            descriptor.functionSignature, longArrayOf(reference.pointer.asRawAddress().value, bits),
                        ))
                    }
                    assertEquals(before, box.currentReferenceCount())
                }
                assertEquals(1, calls)
                source.unsubscribe(handler)
                assertEquals(RawAddress.Null, host.retainedHandler)
            }
        }
    }

    @OptIn(InternalWinRTApi::class)
    @Test
    fun projected_source_lock_serializes_contenders_and_allows_recursive_entry() {
        TestEventHost().use { host ->
            host.createReference().use { owner ->
                val binding = WinRTEventHandlerBinding<Int>(WinRTDelegateValueKind.INT32, testIntEventDescriptor)
                val event = binding.createEvent(owner, IInspectableVftblSlots.FirstCustom, false) as WinRTEvent.Projected<*>
                var calls = 0
                withProjectedLock(event) { calls++ }
                assertNull(event.projectedLock())
                runBlocking {
                    List(4) {
                        async(Dispatchers.Default) {
                            repeat(500) {
                                withProjectedLock(event) {
                                    val before = calls
                                    withProjectedLock(event) { calls = before + 1 }
                                }
                            }
                        }
                    }.awaitAll()
                }
                assertEquals(2001, calls)
            }
        }
    }

    @OptIn(InternalWinRTApi::class)
    @Test
    fun fused_default_event_shares_one_callback_and_revokes_without_materialization() {
        val binding = WinRTEventHandlerBinding<Int>(
            WinRTDelegateValueKind.INT32, testIntEventDescriptor,
            winRTProjectionInboundEntryPoint(::invokeStaticEventSourceHandler),
        )
        TestEventHost(retainHandler = true, weakPublisher = true).use { host ->
            host.createReference().use { reference ->
                val owner = object : WinRTObjectBase<InspectableReference>(
                    null, WinRTTypeHandle("test.EventHost", reference.interfaceId),
                    reference.acquireOwnedPointer().value, false, null, false,
                ) {}
                try {
                    val slot = IInspectableVftblSlots.FirstCustom
                    val event = binding.createEvent(owner, slot, true)
                    val other = binding.createEvent(reference, slot, false)
                    val received = mutableListOf<Int>()
                    WinRTLifetime().use { lifetime ->
                        lifetime.capture { event.add { _, value -> received += value } }
                        val token = other.add { _, value -> received += value * 2 }
                        assertEquals(1, host.registrations)
                        host.invokeStatic(7)
                        other.remove(token)
                        assertEquals(listOf(7, 14), received)
                        assertFalse(owner.hasMaterializedNativeObject)
                    }
                    assertEquals(host.token, host.lastRemovedToken)
                    assertFalse(owner.hasMaterializedNativeObject)
                    host.lastRemovedToken = null
                    event.add { _, _ -> }
                    EventSourceShutdownRegistry.closeAllForTests()
                    assertEquals(host.token, host.lastRemovedToken)
                    assertFalse(owner.hasMaterializedNativeObject)
                } finally {
                    owner.nativeObject.close()
                }
            }
        }
    }

    @OptIn(InternalWinRTApi::class)
    @Test
    fun fused_event_releases_the_only_weak_owner_on_each_eviction_path() {
        val binding = WinRTEventHandlerBinding<Int>(
            WinRTDelegateValueKind.INT32, testIntEventDescriptor,
            winRTProjectionInboundEntryPoint(::invokeStaticEventSourceHandler),
        )
        for (path in listOf("unsubscribe", "publisher", "clear")) {
            var releases = 0
            val weak = WinRTInspectableComObject(
                interfaceDefinitions = listOf(WinRTInspectableInterfaceDefinition(
                    interfaceId = IID.IWeakReference,
                    baseKind = WinRTComInterfaceBaseKind.IUnknown,
                    methods = listOf(WinRTInspectableMethodDefinition(ComMethodSignatures.HResult_Ptr_Ptr) { args ->
                        PlatformAbi.writePointer(args[1] as RawAddress, RawAddress.Null)
                        KnownHResults.S_OK.value
                    }),
                )),
                defaultInterfaceId = IID.IWeakReference,
                cleanupAction = { releases++ },
            )
            try {
                TestEventHost(retainHandler = true, weakPublisher = true).use { host ->
                    host.weakResult = {
                        weak.createPrimaryReference().use { it.acquireOwnedPointer().asRawAddress() }
                    }
                    host.createReference().use { owner ->
                        val event = binding.createEvent(owner, IInspectableVftblSlots.FirstCustom, false)
                        val token = event.add { _, _ -> }
                        weak.close()
                        assertEquals(0, releases, path)
                        assertEquals(1, weak.currentReferenceCount(), path)
                        when (path) {
                            "unsubscribe" -> event.remove(token)
                            "publisher" -> {
                                owner.close()
                                host.close()
                            }
                            "clear" -> EventSourceCache.clearForTests()
                        }
                        assertEquals(1, releases, path)
                        if (path == "clear") event.remove(token)
                    }
                }
            } finally {
                weak.close()
                EventSourceCache.clearForTests()
                EventSourceShutdownRegistry.clearForTests()
            }
            assertEquals(1, releases, path)
        }
    }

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
                        else -> preparedIntSource(owner)
                    }
                    val received = mutableListOf<Int>()
                    val handler = windows.foundation.EventHandler<Int> { sender, value ->
                        assertNull(sender)
                        received += value
                    }
                    host.failNextAdd = true
                    assertTrue(runCatching { source.subscribe(handler) }.isFailure)
                    host.afterTokenWrite = { host.invokeStatic(-13) }
                    source.subscribe(handler)
                    host.afterTokenWrite = null
                    assertEquals(listOf(-13), received)
                    received.clear()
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
                    host.invokeStatic(7)
                    source.unsubscribe(handler)
                    host.invokeStatic(9)
                    assertEquals(listOf(7, 7, 9), received)
                    source.unsubscribe(handler)
                    assertEquals(host.token, host.lastRemovedToken)
                    assertTrue(PlatformAbi.isNull(host.retainedHandler))
                }
            }
            EventSourceCache.clearForTests()
        }
    }

    private fun preparedIntSource(owner: ComObjectReference) = EventHandlerEventSource<Int>(
        owner, WinRTDelegateValueKind.INT32, IInspectableVftblSlots.FirstCustom,
        testIntEventDescriptor, winRTProjectionInboundEntryPoint(::invokeStaticEventSourceHandler),
    )

    @Test
    fun generated_event_indexes_only_its_own_registrations_when_removal_starts() {
        if (!PlatformRuntime.isWindows) return
        TestEventHost(retainHandler = true).use { host ->
            host.createReference().use { owner ->
                val source = preparedIntSource(owner)
                val event = WinRTEvent.fromEventSource(source)
                val other = WinRTEvent.fromEventSource(source)
                val received = mutableListOf<Int>()
                fun handler(tag: Int) = adaptWinRTEventHandler<Int>(
                    { _: Any?, _: Int -> received += tag }, testIntEventDescriptor,
                )
                val first = handler(1)
                val token = event.add(first)
                val second = handler(2)
                val middle = event.add(second)
                event.add(first)
                event.add(second)
                assertEquals(token, other.add(handler(3)))
                val state = currentRegistration(host.retainedHandler)
                event.remove(middle)
                assertTrue(event.remove(first))
                event.remove(token)
                @Suppress("UNCHECKED_CAST")
                val invoke = state.eventInvoke as windows.foundation.EventHandler<Int>
                invoke(null, 0)
                assertEquals(listOf(2, 3), received)
                // Promote the partially drained buffer when an arbitrary handler
                // joins. Index construction must not bring back removed tokens.
                val custom = object : windows.foundation.EventHandler<Int> {
                    override fun invoke(sender: Any?, args: Int) { received += 4 }
                }
                event.add(custom)
                assertFalse(event.remove(first))
                assertTrue(event.remove(custom))
                assertTrue(event.remove(second))
                other.remove(token)
                assertRegistrationRetired(state)
                assertEquals(1, host.registrations)
                // The original facade can outlive the first native registration.
                // A stale token must not remove the same handler on a new one.
                val replacement = event.add(first)
                event.remove(token)
                val next = currentRegistration(host.retainedHandler)
                assertTrue(next.hasHandlers())
                event.remove(replacement)
                assertRegistrationRetired(next)
            }
        }
    }

    private fun currentRegistration(pointer: RawAddress): EventSourceState<*> =
        WinRTInspectableComObject.findManagedValue(pointer) as EventSourceState<*>

    private fun assertRegistrationRetired(state: EventSourceState<*>) {
        assertTrue(state.getWeakReferenceForCache().disposed)
        assertFalse(state.hasHandlers())
        assertFalse(state.hasComReferences())
    }

    @Test
    fun reentrant_subscribe_during_weak_publication_replaces_a_released_delegate() {
        if (!PlatformRuntime.isWindows) return
        RuntimeScope.initializeMultithreaded().use {
            for (prepared in listOf(false, true)) {
                TestEventHost(retainHandler = true, weakPublisher = true).use { host ->
                    host.createReference().use { owner ->
                        val source = if (prepared) preparedIntSource(owner) else rawIntSource(owner)
                        var received = 0
                        val replacement = windows.foundation.EventHandler<Int> { _, value -> received += value }
                        host.failWeakReference = {
                            host.failWeakReference = null
                            // Only the local reference guarding publication survives this Release.
                            host.releaseHandler()
                            host.token = EventRegistrationToken(8)
                            source.subscribe(replacement)
                        }
                        val failure = assertFailsWith<WinRTRuntimeException> { source.subscribe { _, _ -> received++ } }
                        assertEquals(KnownHResults.E_INVALIDARG, failure.hResult)
                        assertEquals(2, host.registrations, "prepared=$prepared")
                        assertFalse(PlatformAbi.isNull(host.retainedHandler))
                        host.invokeStatic(42)
                        assertEquals(42, received)
                        source.unsubscribe(replacement)
                        assertEquals(host.token, host.lastRemovedToken)
                        assertTrue(PlatformAbi.isNull(host.retainedHandler))
                    }
                }
            }
        }
    }

    @Test
    fun failed_event_publication_revokes_once_without_touching_a_reentrant_replacement() {
        if (!PlatformRuntime.isWindows) return
        RuntimeScope.initializeMultithreaded().use {
            TestEventHost(retainHandler = true, weakPublisher = true).use { host ->
                host.createReference().use { owner ->
                    val event = WinRTEvent.fromEventSource(preparedIntSource(owner))
                    val calls = mutableListOf<Int>()
                    val handler = windows.foundation.EventHandler<Int> { _, value -> calls += value }
                    host.token = EventRegistrationToken(0)
                    host.failWeakReference = {}
                    host.failRemove = true
                    val failure = assertFailsWith<WinRTRuntimeException> { event.add(handler) }
                    assertEquals(KnownHResults.E_INVALIDARG, failure.hResult)
                    assertEquals(host.token, host.lastRemovedToken)
                    assertTrue(PlatformAbi.isNull(host.retainedHandler))
                    assertEquals(KnownHResults.E_FAIL, (failure.suppressedExceptions.single() as WinRTRuntimeException).hResult)
                    assertFalse(event.remove(handler))

                    // Shutdown can claim the token while GetWeakReference is still on the stack.
                    host.failRemove = false
                    host.token = EventRegistrationToken(7)
                    var replacement: EventRegistrationToken? = null
                    host.failWeakReference = {
                        host.failWeakReference = null
                        EventSourceShutdownRegistry.closeAllForTests()
                        host.token = EventRegistrationToken(8)
                        replacement = event.add(handler)
                    }
                    assertFailsWith<WinRTRuntimeException> { event.add(handler) }
                    assertEquals(EventRegistrationToken(7), host.lastRemovedToken)
                    assertEquals(EventRegistrationToken(Long.MIN_VALUE), replacement)
                    assertFalse(PlatformAbi.isNull(host.retainedHandler))
                    host.invokeStatic(42)
                    assertEquals(listOf(42), calls)
                    event.remove(requireNotNull(replacement))
                    assertEquals(host.token, host.lastRemovedToken)
                    assertTrue(PlatformAbi.isNull(host.retainedHandler))
                }
            }
        }
    }

    @Test
    fun shutdown_releases_the_resolved_vtable_owner_when_removal_fails_after_the_original_wrapper_closed() {
        if (!PlatformRuntime.isWindows) return
        RuntimeScope.initializeMultithreaded().use {
            TestEventHost(retainHandler = true, weakPublisher = true).use { host ->
                // A native publisher can outlive the wrapper that installed the handler.
                host.createReference().use {
                    val count = host.referenceCount
                    val state = host.createReference().use { owner ->
                        preparedIntSource(owner).subscribe { _, _ -> }
                        currentRegistration(host.retainedHandler)
                    }
                    assertNotNull(state.getWeakReferenceForCache().publisherIdentity)
                    assertEquals(count, host.referenceCount)
                    host.failRemove = true
                    EventSourceShutdownRegistry.closeAllForTests()
                    assertEquals(host.token, host.lastRemovedToken)
                    assertRegistrationRetired(state)
                    assertEquals(count, host.referenceCount)
                }
            }
        }
    }

    @Test
    fun prepared_registration_handles_retained_failure_and_close_inside_add() {
        if (!PlatformRuntime.isWindows) return
        TestEventHost(retainHandler = true).use { host ->
            host.createReference().use { owner ->
                val source = preparedIntSource(owner)
                val calls = mutableListOf<Int>()
                val handler = windows.foundation.EventHandler<Int> { _, value -> calls += value }
                lateinit var installed: EventSourceState<*>
                host.failAfterRetaining = true
                host.afterTokenWrite = { installed = currentRegistration(host.retainedHandler) }
                assertTrue(runCatching { source.subscribe(handler) }.isFailure)
                assertRegistrationRetired(installed)
                host.invokeStatic(1)
                assertTrue(calls.isEmpty())
                host.releaseHandler()
                host.failAfterRetaining = false

                host.afterTokenWrite = {
                    installed = currentRegistration(host.retainedHandler)
                    host.invokeStatic(2)
                    installed.close()
                    host.invokeStatic(3)
                }
                source.subscribe(handler)
                assertRegistrationRetired(installed)
                assertEquals(listOf(2), calls)
                host.releaseHandler()

                host.afterTokenWrite = null
                source.subscribe(handler)
                host.invokeStatic(4)
                source.unsubscribe(handler)
                assertEquals(listOf(2, 4), calls)
                assertEquals(host.token, host.lastRemovedToken)
            }
        }
    }

    @Test
    fun registered_static_event_keeps_identity_and_observes_tracker_only_ownership() {
        if (!PlatformRuntime.isWindows) return
        TestEventHost(retainHandler = true).use { host ->
            host.createReference().use { owner ->
                val source = preparedIntSource(owner)
                val handler = windows.foundation.EventHandler<Int> { _, _ -> }
                var tracker = RawAddress.Null
                host.afterTokenWrite = {
                    val result = WinRTPlatformApi.queryInterfaceRaw(host.retainedHandler, IID.IReferenceTrackerTarget)
                    assertTrue(result.isSuccess)
                    tracker = result.pointer
                }
                source.subscribe(handler)
                val state = currentRegistration(host.retainedHandler)
                val tracking = tracker.asRawComPtr()
                try {
                    val first = WinRTPlatformApi.queryInterfaceRaw(host.retainedHandler, IID.IUnknown)
                    assertTrue(first.isSuccess)
                    try {
                        val second = WinRTPlatformApi.queryInterfaceRaw(tracker, IID.IUnknown)
                        assertTrue(second.isSuccess)
                        try {
                            assertEquals(first.pointer, second.pointer)
                        } finally {
                            disposeComAbi(second.pointer)
                        }
                    } finally {
                        disposeComAbi(first.pointer)
                    }
                    assertTrue(ComVtableInvoker.invoke(tracking, ReferenceTrackerTargetVftblSlots.AddRefFromReferenceTracker) > 0)
                } finally {
                    disposeComAbi(tracker)
                }
                try {
                    val unknown = WinRTPlatformApi.queryInterfaceRaw(host.retainedHandler, IID.IUnknown)
                    assertTrue(unknown.isSuccess)
                    val weak = IUnknownReference(unknown.pointer.asRawComPtr()).use { assertNotNull(it.tryGetWeakReference()) }
                    weak.use {
                        host.releaseHandler()
                        PlatformFinalization.drain()
                        assertNotNull(it.resolve(testIntEventDescriptor.interfaceId)).use { resolved ->
                            assertSame(state, currentRegistration(resolved.pointer.asRawAddress()))
                        }
                    }
                    assertTrue(state.hasComReferences())
                    source.subscribe(handler)
                    assertEquals(1, host.registrations)
                } finally {
                    ComVtableInvoker.invoke(tracking, ReferenceTrackerTargetVftblSlots.ReleaseFromReferenceTracker)
                }
                assertRegistrationRetired(state)
            }
        }
    }

    @Test
    fun static_event_weak_resolution_owns_the_registered_delegate_identity() =
        checkResolvedDelegateIdentity(::preparedIntSource)

    @Test
    fun raw_event_weak_resolution_owns_the_registered_delegate_identity() =
        checkResolvedDelegateIdentity(::rawIntSource)

    private fun rawIntSource(owner: ComObjectReference) = EventHandlerEventSource<Int>(
        owner, testIntEventDescriptor.interfaceId, WinRTDelegateValueKind.INT32, IInspectableVftblSlots.FirstCustom,
    )

    private fun checkWeakResolveArguments(weak: WeakReferenceReference) {
        val sentinel = weak.pointer.asRawAddress()
        for (missingIid in listOf(false, true)) {
            withIidResultScratch(IID.IWeakReference, { iid, out ->
                PlatformAbi.writePointer(out, sentinel)
                val requested = if (missingIid) RawAddress.Null else iid
                ComVtableInvoker.invokeArgs(weak.pointer, COM_RESOLVE_SLOT, requested, out)
            }) { hr, result ->
                assertEquals(RawAddress.Null, result)
                assertEquals(if (missingIid) KnownHResults.E_POINTER.value else KnownHResults.E_NOINTERFACE.value, hr)
            }
        }
        withIidResultScratch(IID.IUnknown, { iid, _ ->
            ComVtableInvoker.invokeArgs(weak.pointer, COM_RESOLVE_SLOT, iid, RawAddress.Null)
        }) { hr, _ -> assertEquals(KnownHResults.E_POINTER.value, hr) }
    }

    private fun checkResolvedDelegateIdentity(create: (ComObjectReference) -> EventHandlerEventSource<Int>) {
        if (!PlatformRuntime.isWindows) return
        TestEventHost(retainHandler = true).use { host ->
            host.createReference().use { owner ->
                val calls = mutableListOf<Int>()
                val source = create(owner)
                source.subscribe(windows.foundation.EventHandler<Int> { _, value -> calls += value })
                val unknown = WinRTPlatformApi.queryInterfaceRaw(host.retainedHandler, IID.IUnknown)
                assertTrue(unknown.isSuccess)
                val weak = IUnknownReference(unknown.pointer.asRawComPtr()).use { assertNotNull(it.tryGetWeakReference()) }
                weak.use {
                    checkWeakResolveArguments(it)
                    assertNotNull(it.resolve(IID.IUnknown)).use { resolved ->
                        assertEquals(unknown.pointer, resolved.pointer.asRawAddress())
                    }
                    assertNotNull(it.resolve(testIntEventDescriptor.interfaceId)).use { resolved ->
                        val same = WinRTPlatformApi.queryInterfaceRaw(resolved.pointer.asRawAddress(), IID.IUnknown)
                        assertTrue(same.isSuccess)
                        try {
                            assertEquals(unknown.pointer, same.pointer)
                        } finally {
                            disposeComAbi(same.pointer)
                        }
                        host.releaseHandler()
                        PlatformFinalization.drain()
                        assertEquals(KnownHResults.S_OK.value, ComVtableInvoker.invokeGeneric(
                            instance = resolved.pointer,
                            slot = WinRTDelegateVftblSlots.Invoke,
                            signature = WinRTDelegateAbiMarshaller.functionSignature(testIntEventDescriptor),
                            args = longArrayOf(0L, 19L),
                        ))
                        assertEquals(listOf(19), calls)
                    }
                }
            }
        }
    }

    @Test
    fun event_weak_resolve_cannot_revive_a_retired_registration_or_its_reused_storage() {
        if (!PlatformRuntime.isWindows) return
        RuntimeScope.initializeSingleThreaded().use {
            TestEventHost(retainHandler = true).use { host ->
                host.createReference().use { owner ->
                    val source = preparedIntSource(owner)
                    val handler = windows.foundation.EventHandler<Int> { _, _ -> }
                    source.subscribe(handler)
                    repeat(8) {
                        val delegate = host.retainedHandler
                        val retired = currentRegistration(delegate)
                        val agile = WinRTPlatformApi.queryInterfaceRaw(delegate, IID.IAgileObject)
                        assertTrue(agile.isSuccess)
                        // The first weak request and a foreign observer can both
                        // need a host. Both must adopt the registered identity.
                        val (binding, weak) = runBlocking {
                            val observed = async(Dispatchers.Default) {
                                RuntimeScope.initializeMultithreaded().use {
                                    assertNotNull(WinRTInspectableComObject.findRegisteredInboundBinding(delegate))
                                }
                            }
                            val reference = IUnknownReference(agile.pointer.asRawComPtr()).use { assertNotNull(it.tryGetWeakReference()) }
                            observed.await() to reference
                        }
                        weak.use {
                            assertSame(binding, WinRTInspectableComObject.findRegisteredInboundBinding(delegate))
                            assertTrue(weak.isTargetAlive())
                            runBlocking {
                                val release = async(Dispatchers.Default) {
                                    RuntimeScope.initializeMultithreaded().use { host.releaseHandler() }
                                }
                                repeat(32) { weak.isTargetAlive() }
                                release.await()
                            }
                            assertRegistrationRetired(retired)
                            assertNull(weak.resolve(IID.IUnknown))
                            source.subscribe(handler)
                            assertTrue(currentRegistration(host.retainedHandler).hasComReferences())
                            assertNull(weak.resolve(testIntEventDescriptor.interfaceId))
                            winRTKeepAlive(binding)
                            winRTKeepAlive(retired)
                        }
                    }
                    host.releaseHandler()
                }
            }
        }
    }

    @Test
    fun static_event_weak_reference_expires_after_the_last_owner() {
        if (!PlatformRuntime.isWindows) return
        TestEventHost(retainHandler = true).use { host ->
            host.createReference().use { owner ->
                val (weak, target) = observeWeakRegistration(host, owner)
                weak.use {
                    checkLiveEventRegistration(target, it)
                    host.releaseHandler()
                    drainUntilCleared(target)
                    assertFalse(it.isTargetAlive())
                }
            }
        }
    }

    // Keep the promoted Kotlin reference out of the frame that verifies GC expiry.
    private fun checkLiveEventRegistration(
        target: PlatformManagedWeakReference<EventSourceState<*>>,
        weak: WeakReferenceReference,
    ) {
        PlatformFinalization.drain()
        assertNotNull(target.get())
        assertTrue(weak.isTargetAlive())
    }

    private fun observeWeakRegistration(
        host: TestEventHost,
        owner: ComObjectReference,
    ): Pair<WeakReferenceReference, PlatformManagedWeakReference<EventSourceState<*>>> {
        val source = preparedIntSource(owner)
        source.subscribe(windows.foundation.EventHandler<Int> { _, _ -> })
        val target = PlatformManagedWeakReference(currentRegistration(host.retainedHandler))
        val unknown = WinRTPlatformApi.queryInterfaceRaw(host.retainedHandler, IID.IUnknown)
        assertTrue(unknown.isSuccess)
        val weak = IUnknownReference(unknown.pointer.asRawComPtr()).use { assertNotNull(it.tryGetWeakReference()) }
        return weak to target
    }

    @Test
    fun foreign_final_release_leaves_no_observable_registration_on_reuse() {
        if (!PlatformRuntime.isWindows) return
        RuntimeScope.initializeSingleThreaded().use {
            TestEventHost(retainHandler = true).use { host ->
                host.createReference().use { owner ->
                    val source = preparedIntSource(owner)
                    val handler = windows.foundation.EventHandler<Int> { _, _ -> }
                    var prior: EventSourceState<*>? = null
                    repeat(8) {
                        source.subscribe(handler)
                        val state = currentRegistration(host.retainedHandler)
                        prior?.let { old -> assertRegistrationRetired(old) }
                        assertTrue(state.hasComReferences())
                        val agile = WinRTPlatformApi.queryInterfaceRaw(host.retainedHandler, IID.IAgileObject)
                        assertTrue(agile.isSuccess)
                        disposeComAbi(agile.pointer)
                        runBlocking {
                            val done = async(Dispatchers.Default) {
                                RuntimeScope.initializeMultithreaded().use { host.releaseHandler() }
                            }
                            repeat(32) { state.hasComReferences() }
                            done.await()
                        }
                        assertRegistrationRetired(state)
                        prior = state
                    }
                    assertEquals(8, host.registrations)
                }
            }
        }
    }

    @Test
    fun prepared_handler_retires_after_registration_without_a_native_owner() {
        // EventSource.Subscribe holds its own ABI reference through registration.
        // A publisher may accept an event token without keeping the delegate.
        TestEventHost(retainHandler = false).use { host ->
            host.createReference().use { owner ->
                val source = preparedIntSource(owner)
                val handler = windows.foundation.EventHandler<Int> { _, _ -> }
                // Observe the state during the add call. The publisher owns no
                // pointer on return, and the allocator can already reuse it.
                lateinit var installed: EventSourceState<*>
                host.afterTokenWrite = {
                    installed = currentRegistration(RawAddress(assertNotNull(host.lastAddedHandlerPointerKey)))
                }
                repeat(2) {
                    source.subscribe(handler)
                    assertEquals(it + 1, host.registrations)
                    assertRegistrationRetired(installed)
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
    fun callback_returning_itself_runs_the_factory_once() {
        val state = object : EventSourceState.Callback<() -> Unit>(PlatformAbi.nullPointer, 62), () -> Unit {
            var creations = 0
            override fun invoke() = Unit
            override fun createEventInvoke(): () -> Unit = this.also { creations++ }
        }
        state.use { assertSame(state, state.eventInvoke) }
        assertSame(state, state.eventInvoke)
        assertEquals(1, state.creations)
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
            state.addHandler(second)
            val beforeRemoval = state.currentHandlers()
            assertTrue(state.removeHandler(first))
            assertEquals(listOf(first, third, second), state.currentHandlers())
            assertTrue(state.removeHandler(second))
            assertEquals(listOf(first, third, first, second), beforeRemoval)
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
    fun reentrant_close_preserves_event_add_error_details() {
        if (!PlatformRuntime.isWindows) return
        RuntimeScope.initializeMultithreaded().use {
            val status = HResult(0x80271202.toInt())
            fun report(origin: String) = ExceptionHelpers.setErrorInfo(
                WinRTRuntimeException(
                    origin, status, restrictedErrorInfo = WinRTRestrictedErrorInfo(origin, null, null, null),
                ),
            )

            lateinit var owner: ComObjectReference
            var releases = 0
            val add = WinRTInspectableMethodDefinition(ComMethodSignatures.HResult_Ptr_Ptr) {
                owner.close()
                report("add")
                status.value
            }
            WinRTInspectableComObject(
                interfaceDefinitions = listOf(
                    WinRTInspectableInterfaceDefinition(interfaceId = testEventOwnerInterfaceId, methods = listOf(add)),
                ),
                runtimeClassName = "test.ReentrantEventOwner",
            ).use { host ->
                host.addCleanupAction {
                    releases++
                    report("release")
                }
                owner = host.createPrimaryReference()
            }

            owner.use {
                val error = assertFailsWith<WinRTRuntimeException> {
                    StandardDelegates.addEventHandler(owner, IInspectableVftblSlots.FirstCustom, owner)
                }
                assertEquals(1, releases)
                assertEquals(status, error.hResult)
                assertEquals("add", error.restrictedErrorInfo?.description)
            }
        }
    }

    @Test
    fun reentrant_event_add_preserves_both_tokens_when_the_owner_closes() {
        TestEventHost().use { host ->
            host.createReference().use { owner ->
                WinRTDelegateBridge.createUnitDelegate(testEventInterfaceId, emptyList()) {}.use { handle ->
                    handle.createReference().use { handler ->
                        fun add() = StandardDelegates.addEventHandler(owner, IInspectableVftblSlots.FirstCustom, handler)

                        val outer = host.token
                        val inner = EventRegistrationToken(Long.MIN_VALUE + 7)
                        var nested: EventRegistrationToken? = null
                        host.afterTokenWrite = {
                            host.afterTokenWrite = null
                            host.token = inner
                            nested = add()
                            owner.close()
                        }
                        assertEquals(outer, add())
                        assertEquals(inner, nested)
                        assertFailsWith<WinRTObjectDisposedException> { add() }
                    }
                }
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

    @Test
    fun late_source_token_publication_after_failed_revoke_preserves_the_replacement() {
        SnapshotTestEventState().use { state ->
            val sequence = EventSourceTokenSequence()
            val calls = mutableListOf<Int>()
            val first: (Int) -> Unit = { calls += 1 }
            val replacement: (Int) -> Unit = { calls += 2 }
            val pending = sequence.firstRegistration()
            assertTrue(state.addHandler(first, pending))
            assertTrue(state.removeHandler(first, retireLast = true))
            state.cancelRemoval()
            val live = sequence.firstRegistration()
            assertTrue(state.addHandler(replacement, live))
            val liveToken = EventRegistrationToken(sequence.reserve())
            live.token = liveToken
            val lateToken = EventRegistrationToken(sequence.reserve())
            pending.token = lateToken
            assertFalse(state.removeRegistration(sequence, lateToken))
            state.dispatch(7)
            assertEquals(listOf(2), calls)
            assertTrue(state.removeRegistration(sequence, liveToken))
            assertFalse(state.hasHandlers())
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

    private class TestEventHost(
        private val retainHandler: Boolean = false,
        weakPublisher: Boolean = false,
    ) : AutoCloseable {
        var retainedHandler: RawAddress = PlatformAbi.nullPointer
            private set
        var failNextAdd = false
        var failAfterRetaining = false
        var failRemove = false
        var weakResult: (() -> RawAddress)? = null
        var failWeakReference: (() -> Unit)? = null
        val referenceCount: Int get() = host.currentReferenceCount()
        var registrations = 0
            private set

        fun dispatch(value: Int) {
            WinRTPlatformApi.checkSucceededRaw(ComVtableInvoker.invokeArgs(retainedHandler.asRawComPtr(), 3, value))
        }

        fun invokeStatic(value: Int) {
            assertEquals(KnownHResults.S_OK.value, ComVtableInvoker.invokeGeneric(
                instance = retainedHandler.asRawComPtr(),
                slot = WinRTDelegateVftblSlots.Invoke,
                signature = WinRTDelegateAbiMarshaller.functionSignature(testIntEventDescriptor),
                args = longArrayOf(0L, value.toLong()),
            ))
        }

        fun releaseHandler() {
            val pointer = retainedHandler
            retainedHandler = PlatformAbi.nullPointer
            disposeComAbi(pointer)
        }

        var token = EventRegistrationToken(0x55667788_00000002)
        var afterTokenWrite: (() -> Unit)? = null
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
                                            afterTokenWrite?.invoke()
                                            if (failAfterRetaining) KnownHResults.E_FAIL.value else KnownHResults.S_OK.value
                                        }
                                    },
                                    WinRTInspectableMethodDefinition(ComMethodSignatures.HResult_Int64) { args ->
                                        lastRemovedToken = EventRegistrationToken(args[0] as Long)
                                        releaseHandler()
                                        if (failRemove) KnownHResults.E_FAIL.value else KnownHResults.S_OK.value
                                    },
                                ),
                        ),
                    ),
                hiddenInterfaceDefinitions = if (weakPublisher) listOf(weakSource()) else emptyList(),
                runtimeClassName = "test.EventHost",
            )

        private fun weakSource(): WinRTInspectableInterfaceDefinition = WinRTInspectableInterfaceDefinition(
            interfaceId = IID.IWeakReferenceSource,
            baseKind = WinRTComInterfaceBaseKind.IUnknown,
            methods = listOf(
                WinRTInspectableMethodDefinition(ComMethodSignatures.HResult_Ptr) { args ->
                    val fail = failWeakReference
                    if (fail == null) {
                        PlatformAbi.writePointer(args[0] as RawAddress, weakResult?.invoke() ?: createManagedWeakReferencePointer(host))
                        KnownHResults.S_OK.value
                    } else {
                        PlatformAbi.writePointer(args[0] as RawAddress, RawAddress.Null)
                        fail()
                        KnownHResults.E_INVALIDARG.value
                    }
                },
            ),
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
