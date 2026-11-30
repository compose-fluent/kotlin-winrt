package io.github.composefluent.winrt.runtime

import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame

class GeneratedDelegatePublicationTest {
    @Test
    fun simultaneous_publishers_share_one_live_native_identity() {
        // C++/WinRT capture ownership plus Kotlin's existing managed adapter
        // identity contract: each concurrent owner must see the same live CCW.
        val descriptor = WinRTDelegateDescriptor(Guid("07b32904-cb22-435a-a63b-7f3631e8bcc9"), emptyList())
        ComAbiInteropBridge.createRawWordComMethodCallback(descriptor.functionSignature) { _, _, _, _, _, _, _ ->
            KnownHResults.S_OK.value
        }.use { entry ->
            val factory = WinRTDelegateBridge.prepareDelegateStatic(descriptor, entry.pointer)
            val targets = List(128) {
                object : WinRTManagedDelegateStorage(), WinRTProjectedDelegate {
                    override val delegateCcwFactory: WinRTDelegateFactory get() = factory
                    override fun createWinRTDelegateHandle(): WinRTDelegateHandle = factory.create(this)
                }
            }
            val addresses = LongArray(targets.size * 4)
            val barrier = CyclicBarrier(4)
            val pool = Executors.newFixedThreadPool(4)
            try {
                val jobs = (0 until 4).map { role ->
                    pool.submit {
                        targets.forEachIndexed { round, target ->
                            val owner = checkNotNull(MarshalDelegate.tryAcquireLocalCallReference(target))
                            try {
                                addresses[round * 4 + role] = owner.initialPrimaryReference().value
                                barrier.await(10, TimeUnit.SECONDS)
                                repeat(4) { peer -> assertEquals(addresses[round * 4], addresses[round * 4 + peer]) }
                                assertSame(target, owner.managedValue)
                            } finally {
                                MarshalDelegate.disposeLocalCallReference(owner)
                            }
                        }
                    }
                }
                jobs.forEach { it.get(60, TimeUnit.SECONDS) }
                targets.forEach { assertNull(it.cachedDelegateCcw) }
            } finally {
                pool.shutdownNow()
                check(pool.awaitTermination(15, TimeUnit.SECONDS))
            }
        }
    }
}
