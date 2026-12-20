package io.github.composefluent.winrt.runtime

import kotlin.test.*

class WinUIXamlLoadStateTest {
    @OptIn(InternalWinRTApi::class)
    @Test
    fun construction_reentry_and_hook_failure_do_not_poison_a_successful_markup_load() {
        val state = WinUIXamlLoadState()
        val cause = IllegalArgumentException("hook failed")
        var hooks = 0
        var loads = 0
        val page = object : WinUIXamlComponent {
            override fun _kotlinXamlCompleteConstruction() = state.completeConstruction(this)
            override fun _kotlinXamlInitialize() = state.loadMarkup { loads++ }
            override fun initializeComponent() {
                hooks++
                _kotlinXamlCompleteConstruction()
                super.initializeComponent()
                super.initializeComponent()
                throw cause
            }
        }
        assertSame(cause, assertFailsWith<IllegalArgumentException> { initializeWinUIXamlComponent(page) })
        assertSame(cause, assertFailsWith<IllegalStateException> { initializeWinUIXamlComponent(page) }.cause)
        page._kotlinXamlInitialize()
        assertEquals(1, hooks)
        assertEquals(1, loads)
    }

    @OptIn(InternalWinRTApi::class)
    @Test
    fun caught_markup_failure_remains_sticky_after_successful_construction() {
        val state = WinUIXamlLoadState()
        val cause = IllegalArgumentException("markup failed")
        val page = object : WinUIXamlComponent {
            override fun _kotlinXamlCompleteConstruction() = state.completeConstruction(this)
            override fun _kotlinXamlInitialize() = state.loadMarkup { throw cause }
            override fun initializeComponent() {
                assertSame(cause, assertFailsWith<IllegalArgumentException> { _kotlinXamlInitialize() })
            }
        }
        repeat(2) { initializeWinUIXamlComponent(page) }
        assertSame(cause, assertFailsWith<IllegalStateException> { state.load { error("retried") } }.cause)
    }

    @Test
    fun reentry_and_repeat_do_not_duplicate_connections_but_instances_are_independent() {
        // XamlCompiler CSharpPagePass1.tt sets _contentLoaded before LoadComponent.
        val first = WinUIXamlLoadState()
        val second = WinUIXamlLoadState()
        var loads = 0
        first.load { loads++; first.load { error("reentrant load") } }
        first.load { error("duplicate load") }
        second.load { loads++ }
        assertEquals(2, loads)
    }

    @Test
    fun failure_preserves_original_cause_and_does_not_retry_partial_subscriptions() {
        val state = WinUIXamlLoadState()
        val cause = IllegalArgumentException("connection failed")
        assertSame(cause, assertFailsWith<IllegalArgumentException> { state.load { throw cause } })
        assertSame(cause, assertFailsWith<IllegalStateException> { state.load { error("must not retry") } }.cause)
        assertTrue(assertFailsWith<IllegalArgumentException> {
            requireXamlNamedElement<Any>(null, "Page", "myButton")
        }.message!!.contains("myButton"))
        val value = Any()
        assertSame(value, requireXamlNamedElement(value, "Page", "myButton"))
    }
}
