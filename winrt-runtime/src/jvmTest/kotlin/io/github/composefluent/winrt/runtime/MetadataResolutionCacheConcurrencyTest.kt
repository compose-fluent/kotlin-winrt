package io.github.composefluent.winrt.runtime

import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class MetadataResolutionCacheConcurrencyTest {
    @Test
    fun registration_retires_a_generation_while_its_resolver_is_in_flight() {
        val cache = MetadataResolutionCache<String, String>()
        val started = CountDownLatch(1)
        val resume = CountDownLatch(1)
        val executor = Executors.newSingleThreadExecutor()
        try {
            val old = executor.submit<String?> {
                cache.getOrResolve("type") {
                    started.countDown()
                    check(resume.await(10, TimeUnit.SECONDS))
                    "old"
                }
            }
            assertTrue(started.await(10, TimeUnit.SECONDS))
            cache.invalidate()
            assertEquals("current", cache.getOrResolve("type") { "current" })
            resume.countDown()
            assertEquals("old", old.get(10, TimeUnit.SECONDS))
            assertEquals("current", cache.getOrResolve("type") { error("Stale generation was published") })
        } finally {
            resume.countDown()
            executor.shutdownNow()
        }
    }
}
