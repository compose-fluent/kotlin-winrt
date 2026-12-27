package io.github.composefluent.winrt.runtime

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame

class TemporaryDelegateShellJvmTest {
    private interface NumberDelegate

    @Test
    fun reuseEndsAtObservationOrReentrantClose() {
        val type = WinRTTypeHandle("Test.NumberDelegate", Guid("cd20a180-ad32-4369-9de8-25cc85216b21"))
        var created = 0
        val invocation = object : WinRTTemporaryDelegateInvocation(type, { owner ->
            created++
            object : WinRTGeneratedDelegateReference(owner), NumberDelegate {
                override val primaryTypeHandle get() = type
            }
        }, reusable = true) {}
        val interfaces = listOf(
            WinRTInspectableInterfaceDefinition(type.interfaceId, emptyList()),
            WinRTInspectableInterfaceDefinition(IID.IAgileObject, emptyList(), WinRTComInterfaceBaseKind.IUnknown),
        )
        WinRTInspectableComObject(interfaces, defaultInterfaceId = type.interfaceId).use { host ->
            host.createPrimaryReference().use { source ->
                val baseline = host.currentReferenceCount()
                fun call(observe: Boolean) {
                    val raw = source.acquireOwnedPointer().asRawAddress()
                    invocation.consumeAfterLookup(raw.value, invocation.cachedCandidate(raw.value)) { target ->
                        if (observe) {
                            assertSame<Any?>(target, ComWrappersSupport.findObject(raw, NumberDelegate::class))
                            (target as WinRTGeneratedDelegateReference).close()
                        }
                    }
                    assertEquals(baseline, host.currentReferenceCount())
                }
                repeat(3) { call(false) }
                call(true)
                assertEquals(1, created)
                repeat(3) { call(false) }
                assertEquals(2, created)
            }
        }
    }
}
