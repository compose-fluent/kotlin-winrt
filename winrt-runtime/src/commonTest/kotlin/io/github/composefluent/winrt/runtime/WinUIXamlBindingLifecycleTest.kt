package io.github.composefluent.winrt.runtime

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** CSharpPagePass2 Connect/Initialize/ProcessBindings/Recycle/ReleaseAllListeners;
 * delegate/token ownership remains in CsWinRT's EventSource and the runtime event bridge.
 */
class WinUIXamlBindingLifecycleTest {
    @OptIn(InternalWinRTApi::class)
    @Test
    fun page_handle_pauses_and_restarts_change_notifications() {
        val state = WinUIXamlBindingState()
        val listeners = mutableSetOf<() -> Unit>()
        var updates = 0
        var token = 0L
        fun evaluate(initial: Boolean) {
            updates++
            val listener = { state.update(::evaluate) }
            listeners += listener
            state.trackEvent(this, listener) { _, handler -> listeners.remove(handler) }
            state.trackProperty(this, "Text", ++token) { _, _, id -> assertEquals(token, id) }
        }
        val handle = winUIXamlPageBindings(state, ::evaluate)
        handle.initialize()
        listeners.single()()
        assertEquals(2, updates)
        handle.stopTracking()
        assertTrue(listeners.isEmpty())
        handle.update()
        listeners.single()()
        assertEquals(4, updates)
        handle.stopTracking()
        handle.initialize()
        handle.setDataRoot(null)
        assertEquals(6, updates)
        state.close()
        handle.update()
        assertTrue(listeners.isEmpty())
        assertEquals(6, updates)
    }

    @OptIn(InternalWinRTApi::class)
    @Test
    fun delayed_updates_and_deferred_assignments_belong_to_the_original_mount() {
        val mounted = WinRTLifetime()
        val other = WinRTLifetime()
        val bindings = WinUIXamlBindingState()
        val releases = mutableListOf<String>()
        mounted.capture { registerWinUIXamlComponent(WinUIXamlConnectionState(), bindings) }
        other.capture {
            bindings.initialize {
                assertSame(mounted, WinRTLifetime.current)
                checkNotNull(WinRTLifetime.current).onClose { releases += "update" }
                bindings.defer(1, "Text") {
                    assertSame(mounted, WinRTLifetime.current)
                    checkNotNull(WinRTLifetime.current).onClose { releases += "assignment" }
                }
            }
            assertSame(other, WinRTLifetime.current)
            assertTrue(bindings.connected(1))
            assertSame(other, WinRTLifetime.current)
        }
        other.close()
        bindings.stopTracking()
        assertTrue(releases.isEmpty())
        mounted.close()
        bindings.updateAll { error("A retired binding must not be activated") }
        assertEquals(listOf("assignment", "update"), releases)
    }

    @OptIn(InternalWinRTApi::class)
    @Test
    fun copied_listeners_cannot_write_to_a_new_binding_activation() {
        val state = WinUIXamlBindingState()
        val data = mutableListOf<Int>()
        fun listener(): (Int, Any?) -> Unit = weakTrackedXamlBindingCallback(state, data) { target, value, _ ->
            target.add(value)
        }
        state.initialize {}
        val first = listener()
        first(1, null)
        state.trackEvent(Unit, first) { _, copied -> copied(2, null) }
        state.stopTracking()
        state.initialize {}
        val second = listener()
        first(3, null)
        second(4, null)
        state.close()
        second(5, null)
        assertEquals(listOf(1, 4), data)
    }

    @OptIn(InternalWinRTApi::class)
    @Test
    fun refresh_revokes_the_selected_phase_before_removing_its_first_listener() {
        val state = WinUIXamlBindingState()
        val writes = mutableListOf<Int>()
        fun listen(phase: Int): (Int, Any?) -> Unit {
            state.trackPhase(phase)
            return weakTrackedXamlBindingCallback(state, writes) { target, value, _ ->
                target.add(value)
            }
        }
        state.initialize {}
        val early = listen(0)
        val late = listen(2)
        state.trackEvent(Unit, late) { _, _ -> late(1, null) }
        state.trackProperty(Unit, Unit, 42L) { _, _, _ ->
            late(2, null)
            early(3, null)
        }
        lateinit var renewed: (Int, Any?) -> Unit
        state.updatePhase(2) { renewed = listen(2) }
        late(4, null)
        early(5, null)
        renewed(6, null)
        state.update { }
        early(7, null)
        renewed(8, null)
        listen(0)(9, null)
        state.close()
        assertEquals(listOf(3, 5, 6, 9), writes)
    }

    @OptIn(InternalWinRTApi::class)
    @Test
    fun failed_listener_removal_cannot_reactivate_a_previous_write_back() {
        val state = WinUIXamlBindingState()
        val writes = mutableListOf<Int>()
        state.initialize {}
        val old: (Int, Unit) -> Unit = weakTrackedXamlBindingCallback(state, writes) { target, value, _ ->
            target.add(value)
        }
        val failure = IllegalStateException("listener removal")
        state.trackEvent(Unit, old) { _, copied ->
            copied(1, Unit)
            throw failure
        }
        assertSame(failure, assertFailsWith<IllegalStateException> { state.updateAll {} })
        state.initialize {}
        old(2, Unit)
        assertTrue(writes.isEmpty())
        state.close()
    }

    @OptIn(InternalWinRTApi::class)
    @Test
    fun template_instances_isolate_late_work_and_reject_write_back_after_recycling() {
        val writes = mutableListOf<Any?>()
        val releases = mutableListOf<Int>()
        val page = WinRTLifetime()
        val parent = WinUIXamlConnectionState()
        page.capture { registerWinUIXamlComponent(parent, null) }
        val receiver = object : WinUIXamlBindingScopeOwner {
            override fun _kotlinXamlConnectScope(scope: WinUIXamlBindingScope, connectionId: Int, target: Any?) {
                val current = checkNotNull(WinRTLifetime.current)
                assertTrue(page !== current)
                current.onClose { releases += connectionId }
            }
            override fun _kotlinXamlUpdateScope(scope: WinUIXamlBindingScope, initial: Boolean) {}
            override fun _kotlinXamlWriteBackScope(scope: WinUIXamlBindingScope, bindingId: Int) {
                writes += scope.dataRoot
            }
            override fun _kotlinXamlCreateScopeConnector(connectionId: Int, target: Any?): Any? = null
        }
        fun realize(id: Int) = WinUIXamlBindingScope(receiver, 1).also {
            assertTrue(it.attachTemplate(parent, Any()))
            it.connect(id, Any())
            it.initialize("first")
        }
        val a = realize(1)
        val b = realize(2)
        val stale = weakXamlBindingScopeWriteBack(a, 1)
        stale(null, null)
        // The write-back refreshed the same item and removed the old listener.
        stale(null, null)
        a.recycle()
        a.initialize("second")
        stale(null, null)
        weakXamlBindingScopeWriteBack(a, 1)(null, null)
        assertEquals(listOf<Any?>("first", "second"), writes)
        assertTrue(releases.isEmpty())
        a.close()
        assertEquals(listOf(1), releases)
        assertEquals("first", b.dataRoot)
        page.close()
        assertEquals(listOf(1, 2), releases)
        winRTKeepAlive(receiver)
    }

    @OptIn(InternalWinRTApi::class)
    @Test
    fun template_realized_after_load_keeps_the_root_until_permanent_exit_only() {
        val parent = WinUIXamlConnectionState()
        val lifetime = WinRTLifetime()
        lifetime.capture { registerWinUIXamlComponent(parent, null) }
        val owner = object : WinUIXamlBindingScopeOwner {
            override fun _kotlinXamlConnectScope(scope: WinUIXamlBindingScope, connectionId: Int, target: Any?) {}
            override fun _kotlinXamlUpdateScope(scope: WinUIXamlBindingScope, initial: Boolean) {}
            override fun _kotlinXamlWriteBackScope(scope: WinUIXamlBindingScope, bindingId: Int) {}
            override fun _kotlinXamlCreateScopeConnector(connectionId: Int, target: Any?): Any? = null
        }
        val root = Any()
        val child = WinUIXamlBindingScope(owner, 1)
        assertTrue(child.attachTemplate(parent, root))
        var listeners = 0
        child.trackDataContext({
            // ProcessBindings can take over while add is still producing the token.
            child.disconnectDataContext()
            listeners++
        }, { listeners-- })
        assertEquals(0, listeners)
        child.trackDataContext({ listeners++ }, { listeners-- })
        child.connect(2, Any())
        child.initialize(Any())
        child.recycle()
        assertSame(root, child.templateRoot)
        assertNull(child.dataRoot)
        child.initialize(Any())
        lifetime.close()
        assertEquals(0, listeners)
        assertNull(child.templateRoot)
        assertNull(child.dataRoot)
        assertNull(child.targetOrNull(2))
        assertEquals(-1, child.processBindings(Any(), 0))
        child.connect(2, Any())
        assertNull(child.targetOrNull(2))
        val late = WinUIXamlBindingScope(owner, 1)
        assertFalse(late.attachTemplate(parent, root))
        assertNull(late.templateRoot)
    }

    @Test
    fun reconnect_cannot_publish_a_target_after_its_previous_listener_closes_the_template() {
        var connections = 0
        val owner = object : WinUIXamlBindingScopeOwner {
            override fun _kotlinXamlConnectScope(scope: WinUIXamlBindingScope, connectionId: Int, target: Any?) {
                connections++
                scope.state.eventConnections.trackEvent(connectionId, requireNotNull(target), 1) { _, _ -> scope.close() }
            }
            override fun _kotlinXamlUpdateScope(scope: WinUIXamlBindingScope, initial: Boolean) {}
            override fun _kotlinXamlWriteBackScope(scope: WinUIXamlBindingScope, bindingId: Int) {}
            override fun _kotlinXamlCreateScopeConnector(connectionId: Int, target: Any?): Any? = null
        }
        val scope = WinUIXamlBindingScope(owner, 1)
        scope.connect(2, Any())
        scope.connect(2, Any())
        scope.registerPhase(2, 3)
        assertEquals(1, connections)
        assertNull(scope.targetOrNull(2))
        assertEquals(0, scope.phaseOf(2))
        assertEquals(-1, scope.processBindings(Any(), 0))
    }

    @Test
    fun compiled_event_slots_are_isolated_per_template_and_survive_recycling() {
        // CSharpPagePass2 separates StopTracking from DisconnectUnloadedObject.
        val removed = mutableListOf<Any>()
        val owner = object : WinUIXamlBindingScopeOwner {
            override fun _kotlinXamlConnectScope(scope: WinUIXamlBindingScope, connectionId: Int, target: Any?) {
                scope.state.eventConnections.trackEvent(connectionId, requireNotNull(target), 7) { source, token ->
                    assertEquals(7, token)
                    removed += source
                }
            }
            override fun _kotlinXamlUpdateScope(scope: WinUIXamlBindingScope, initial: Boolean) { }
            override fun _kotlinXamlWriteBackScope(scope: WinUIXamlBindingScope, bindingId: Int) { }
            override fun _kotlinXamlCreateScopeConnector(connectionId: Int, target: Any?): Any? = null
        }
        val first = WinUIXamlBindingScope(owner, 1)
        val second = WinUIXamlBindingScope(owner, 1)
        val old = Any()
        val replacement = Any()
        val other = Any()
        first.connect(2, old)
        second.connect(2, other)
        first.recycle()
        assertTrue(removed.isEmpty())
        first.connect(2, replacement)
        assertEquals(listOf(old), removed)
        first.disconnect(2)
        assertNull(first.targetOrNull(2))
        assertSame(other, second.target(2))
        assertEquals(listOf(old, replacement), removed)
        second.disconnect(2)
        assertEquals(listOf(old, replacement, other), removed)
    }

    @Test
    fun initialization_is_per_instance_and_reloading_installs_one_subscription() {
        val first = WinUIXamlBindingState()
        val second = WinUIXamlBindingState()
        var listeners = 0
        val firstUpdates = mutableListOf<Boolean>()
        val secondUpdates = mutableListOf<Boolean>()
        fun update(state: WinUIXamlBindingState, calls: MutableList<Boolean>, initial: Boolean) {
            calls += initial
            listeners++
            state.trackEvent(Unit, Unit) { _, _ -> listeners-- }
        }
        val updateFirst: (Boolean) -> Unit = { update(first, firstUpdates, it) }
        val updateSecond: (Boolean) -> Unit = { update(second, secondUpdates, it) }
        first.initialize(updateFirst)
        first.initialize(updateFirst)
        second.initialize(updateSecond)
        assertEquals(2, listeners)
        first.update(updateFirst)
        assertEquals(listOf(true, false), firstUpdates)
        assertEquals(listOf(true), secondUpdates)
        first.stopTracking()
        first.update(updateFirst)
        assertEquals(1, listeners)
        first.initialize(updateFirst)
        first.updateAll(updateFirst)
        assertEquals(listOf(true, false, true, true), firstUpdates)
        assertEquals(2, listeners)
        first.stopTracking()
        second.stopTracking()
        assertEquals(0, listeners)
    }

    @Test
    fun deferred_values_are_latest_per_member_and_never_write_back_during_connection() {
        val state = WinUIXamlBindingState()
        state.initialize { }
        var text = ""
        var writes = 0
        var updates = 0
        state.defer(1, "Text") { text = "old" }
        state.defer(1, "Text") {
            text = "latest"
            state.changeTarget({ writes++ }, { updates++ })
        }
        state.defer(2, "Text") { text = "other" }
        assertTrue(state.connected(1))
        assertEquals("latest", text)
        assertEquals(0, writes)
        assertEquals(0, updates)
        assertFalse(state.connected(1))
        state.changeTarget({ writes++ }, { updates++ })
        assertEquals(1, writes)
        assertEquals(1, updates)
        assertTrue(state.connected(2))
        assertEquals("other", text)
        state.stopTracking()
    }

    @Test
    fun a_failed_deferred_setter_clears_all_work_and_drains_failing_removals() {
        val state = WinUIXamlBindingState()
        val failure = IllegalArgumentException("setter")
        val cleanup = IllegalStateException("remove")
        val removed = mutableListOf<Int>()
        state.initialize {
            for (id in 1..3) state.trackEvent(Unit, id) { _, token ->
                removed += token
                if (token == 3) throw failure
                if (token == 2) throw cleanup
            }
        }
        state.defer(1, "Text") { throw failure }
        state.defer(2, "Text") { error("failed work must be discarded") }
        assertSame(failure, assertFailsWith<IllegalArgumentException> { state.connected(1) })
        assertEquals(listOf(3, 2, 1), removed)
        assertSame(cleanup, failure.suppressedExceptions.single())
        assertFalse(state.connected(2))
        state.update { error("failed bindings must be inactive") }
        state.stopTracking()
        assertEquals(listOf(3, 2, 1), removed)
    }

    @Test
    fun a_failed_two_way_setter_stops_tracking_before_it_propagates() {
        val state = WinUIXamlBindingState()
        val failure = IllegalArgumentException("ConvertBack")
        var removed = 0
        state.initialize { state.trackProperty(Unit, Unit, 7L) { _, _, token ->
            assertEquals(7L, token)
            removed++
        } }
        state.defer(1, "Text") { error("failed work must be discarded") }
        assertSame(failure, assertFailsWith<IllegalArgumentException> {
            state.changeTarget({ throw failure }, { error("must not refresh after failure") })
        })
        assertEquals(1, removed)
        assertFalse(state.connected(1))
        state.changeTarget({ error("must remain inactive") }, { error("must remain inactive") })
        state.initialize { }
        var writes = 0
        state.changeTarget({ writes++ }, { })
        assertEquals(1, writes)
        state.stopTracking()
    }

    @Test
    fun template_phases_keep_earlier_listeners_and_recycling_releases_the_old_item() {
        val active = mutableMapOf<WinUIXamlBindingScope, MutableSet<Int>>()
        val calls = mutableListOf<Pair<Any, Boolean>>()
        val owner = object : WinUIXamlBindingScopeOwner {
            override fun _kotlinXamlUpdateScope(scope: WinUIXamlBindingScope, initial: Boolean) {
                calls += requireNotNull(scope.dataRoot) to initial
                for (phase in listOf(0, 2)) if (scope.isPhaseActive(phase)) {
                    scope.state.trackPhase(phase)
                    check(active.getOrPut(scope) { mutableSetOf() }.add(phase))
                    scope.state.trackEvent(scope, phase) { source, token -> active.getValue(source).remove(token) }
                }
            }
            override fun _kotlinXamlConnectScope(scope: WinUIXamlBindingScope, connectionId: Int, target: Any?) { }
            override fun _kotlinXamlWriteBackScope(scope: WinUIXamlBindingScope, bindingId: Int) { }
            override fun _kotlinXamlCreateScopeConnector(connectionId: Int, target: Any?): Any? = null
        }
        val first = WinUIXamlBindingScope(owner, 1)
        val second = WinUIXamlBindingScope(owner, 1)
        for (scope in listOf(first, second)) { scope.registerPhase(1, 0); scope.registerPhase(2, 2) }
        val item = Any()
        val other = Any()
        first.setDataRoot(item)
        assertSame(item, first.dataRoot)
        assertTrue(calls.isEmpty())
        first.changed(null, null)
        assertTrue(calls.isEmpty())
        assertEquals(2, first.processBindings(item, 0))
        assertEquals(-1, first.processBindings(item, 2))
        assertEquals(setOf(0, 2), active.getValue(first).toSet())
        assertEquals(2, second.processBindings(other, 0))
        first.changed(null, null)
        assertEquals(setOf(0, 2), active.getValue(first).toSet())
        assertEquals(setOf(0), active.getValue(second).toSet())
        first.recycle()
        assertNull(first.dataRoot)
        assertTrue(active.getValue(first).isEmpty())
        first.changed(null, null)
        val before = calls.size
        assertEquals(2, first.processBindings(other, 0))
        assertEquals(before + 1, calls.size)
        assertSame(other, first.dataRoot)
        assertEquals(setOf(0), active.getValue(first).toSet())
        // Repeated phase zero refreshes OneTime values even for the same item.
        first.processBindings(other, 0)
        assertTrue(calls.last().second)
        first.recycle()
        second.recycle()
        assertTrue(active.values.all { it.isEmpty() })
    }
}
