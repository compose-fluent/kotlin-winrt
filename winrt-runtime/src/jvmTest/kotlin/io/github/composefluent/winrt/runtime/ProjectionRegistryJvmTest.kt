package io.github.composefluent.winrt.runtime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class ProjectionRegistryJvmTest {
    @Test
    fun delayed_miss_cannot_overwrite_a_concurrent_registration() {
        val resolving = CountDownLatch(1)
        val resume = CountDownLatch(1)
        val cache = TypeNameLookupCache {
            if (resolving.count == 0L) String::class else {
                resolving.countDown()
                assertTrue(resume.await(5, TimeUnit.SECONDS))
                null
            }
        }
        val first = CompletableFuture.supplyAsync { cache.get("Contoso.Delayed") }
        try {
            assertTrue(resolving.await(5, TimeUnit.SECONDS))
            cache.clear()
            assertEquals(String::class, cache.get("Contoso.Delayed"))
        } finally {
            resume.countDown()
        }
        assertEquals(String::class, first.get(5, TimeUnit.SECONDS))
        assertEquals(String::class, cache.get("Contoso.Delayed"))
    }

    @Test
    fun generic_array_class_literal_uses_jvm_component_metadata() {
        assertEquals(
            "Windows.Foundation.IReferenceArray`1<String>",
            TypeNameSupport.getNameForType(Array<String>::class, setOf(TypeNameGenerationFlag.GenerateBoxedName)),
        )
    }
}
