package io.github.composefluent.winrt.runtime

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(InternalWinRTApi::class)
class DispatcherQueueSupportTest {
    @Test
    fun scheduled_posts_share_a_wakeup_and_drain_in_fifo_order_across_reentry() {
        val queue = WinRTDispatcherQueueSupport()
        val log = mutableListOf<Int>()
        val unexpected = { error("Already scheduled") }
        var reentered = false
        assertTrue(queue.post({
            log += 1
            reentered = queue.post({ log += 3 }, unexpected)
            queue.drain()
            log += 4
        }) { true })
        assertTrue(queue.post({ log += 2 }, unexpected))
        queue.drain()
        assertTrue(reentered)
        assertEquals(listOf(1, 4, 2, 3), log)
        assertTrue(queue.post({ log += 5 }) {
            queue.drain()
            true
        })
        assertFalse(queue.post({ log += 6 }) { false })
        queue.drain()
        assertEquals(listOf(1, 4, 2, 3, 5), log)
    }

    @Test
    fun rejected_or_throwing_enqueue_never_strands_a_later_post() {
        val queue = WinRTDispatcherQueueSupport()
        val log = mutableListOf<Int>()
        val action: () -> Unit = { log += 1 }
        assertFalse(queue.post(action) {
            assertFalse(queue.post(action) { false })
            assertTrue(queue.post({ log += 2 }) { true })
            false
        })
        queue.drain()
        assertEquals(listOf(2), log)
        assertFailsWith<IllegalStateException> { queue.post(action) { error("closed") } }
        assertTrue(queue.post({ log += 3 }) { true })
        queue.drain()
        assertEquals(listOf(2, 3), log)
    }
}
