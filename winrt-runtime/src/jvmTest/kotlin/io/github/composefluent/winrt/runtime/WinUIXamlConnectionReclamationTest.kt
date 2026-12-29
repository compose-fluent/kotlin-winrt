package io.github.composefluent.winrt.runtime

import java.lang.ref.Reference
import java.lang.ref.WeakReference as JavaWeakReference
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertSame
import kotlin.test.assertTrue

class WinUIXamlConnectionReclamationTest {
    private class RemovalFailure(val publisher: Any) : IllegalStateException()

    private fun failDisconnect(state: WinUIXamlConnectionState): JavaWeakReference<Any> {
        val publisher = Any()
        state.trackEvent(1, publisher, 7) { source, _ -> throw RemovalFailure(source) }
        val failure = assertFailsWith<RemovalFailure> { state.disconnect(1) }
        assertSame(failure, assertFailsWith<IllegalStateException> { state.disconnect(1) }.cause)
        return JavaWeakReference(publisher)
    }

    @Test
    fun permanent_close_releases_the_publisher_held_by_a_previous_cleanup_error() {
        val state = WinUIXamlConnectionState()
        val publisher = failDisconnect(state)
        state.close()
        try {
            repeat(40) {
                System.gc()
                if (publisher.refersTo(null)) return
                Thread.sleep(25)
            }
            assertTrue(publisher.refersTo(null), "Closed connection still holds the failed publisher")
        } finally {
            Reference.reachabilityFence(state)
        }
    }
}
