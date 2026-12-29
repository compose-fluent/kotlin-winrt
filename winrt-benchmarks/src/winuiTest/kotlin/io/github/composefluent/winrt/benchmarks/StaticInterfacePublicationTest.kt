package io.github.composefluent.winrt.benchmarks

import io.github.composefluent.winrt.runtime.RuntimeScope
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import windows.system.power.PowerManager
import kotlin.test.Test
import kotlin.test.assertSame

class StaticInterfacePublicationTest {
    // Inspect the projection module's internal cache without exposing it as public API.
    @Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")
    @Test
    fun concurrent_static_calls_observe_the_same_published_owner() {
        RuntimeScope.initializeMultithreaded().use {
            runBlocking {
                val start = CompletableDeferred<Unit>()
                val ready = List(8) { CompletableDeferred<Unit>() }
                val readers = ready.map { signal ->
                    async(Dispatchers.Default) {
                        signal.complete(Unit)
                        start.await()
                        RuntimeScope.initializeMultithreaded().use {
                            val owner = PowerManager.Metadata.iPowerManagerStatics()
                            PowerManager.remainingChargePercent
                            assertSame(owner, PowerManager.Metadata.iPowerManagerStatics())
                            owner
                        }
                    }
                }
                ready.awaitAll()
                start.complete(Unit)
                val owners = readers.awaitAll()
                // The generated accessor shares this owner with subsequent callers.
                for (owner in owners) assertSame(owners.first(), owner)
            }
        }
    }
}
