package io.github.composefluent.winrt.runtime

import kotlin.test.Test
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame

class GeneratedDelegateRetirementTest {
    @Test
    fun cleanup_can_publish_a_successor_before_returning_or_throwing() {
        // C++/WinRT final Release may run capture destruction. Kotlin user
        // cleanup can likewise reenter projection; its dead cache entry must
        // already be retired before the callback requests a new native owner.
        val descriptor = WinRTDelegateDescriptor(Guid("e86566df-6dcc-4d53-90f4-fe7175dde77c"), emptyList())
        ComAbiInteropBridge.createRawWordComMethodCallback(descriptor.functionSignature) { _, _, _, _, _, _, _ ->
            KnownHResults.S_OK.value
        }.use { entry ->
            val factory = WinRTDelegateBridge.prepareDelegateStatic(descriptor, entry.pointer)
            for (throwAfterPublication in listOf(false, true)) {
                val target = object : WinRTManagedDelegateStorage(), WinRTProjectedDelegate {
                    override val delegateCcwFactory: WinRTDelegateFactory get() = factory
                    override fun createWinRTDelegateHandle(): WinRTDelegateHandle = factory.create(this)
                }
                val first = checkNotNull(MarshalDelegate.tryAcquireLocalCallReference(target))
                var successor: WinRTInspectableComObject? = null
                first.addCleanupAction {
                    successor = checkNotNull(MarshalDelegate.tryAcquireLocalCallReference(target))
                    if (throwAfterPublication) error("Cleanup failure after publishing a successor")
                }
                MarshalDelegate.disposeLocalCallReference(first)
                val next = checkNotNull(successor)
                try {
                    assertNotSame(first, next)
                    assertSame(target, next.managedValue)
                    assertSame(next, target.cachedDelegateCcw)
                    val again = checkNotNull(MarshalDelegate.tryAcquireLocalCallReference(target))
                    try {
                        assertSame(next, again)
                    } finally {
                        MarshalDelegate.disposeLocalCallReference(again)
                    }
                } finally {
                    MarshalDelegate.disposeLocalCallReference(next)
                }
                assertNull(target.cachedDelegateCcw)
            }
        }
    }
}
