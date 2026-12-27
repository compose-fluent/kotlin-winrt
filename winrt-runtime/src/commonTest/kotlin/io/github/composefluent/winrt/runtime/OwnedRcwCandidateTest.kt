package io.github.composefluent.winrt.runtime

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

private class CandidateBase(reference: ComObjectReference?) : WinRTObjectBase<ComObjectReference>(reference, null)

class OwnedRcwCandidateTest {
    @Test
    fun owned_inspectable_reads_the_table_then_hot_reader_and_evicts_a_closed_wrapper() {
        val payload = Any()
        WinRTInspectableComObject.inspectableBox(payload).use { host ->
            val reference = host.createReference(IID.IInspectable)
            val pointer = reference.pointer.asRawAddress()
            val wrapper = CandidateBase(reference)
            fun project(): Any? = ComWrappersSupport.projectOwnedInspectable(
                checkNotNull(host.tryCreateDetachedReference(IID.IInspectable)), tryUseCache = true, unwrapManaged = true,
            )
            reference.use {
                ComWrappersSupport.registerRuntimeClassWrapper(wrapper, reference)
                repeat(5) {
                    assertSame(wrapper, project())
                    assertEquals(2, host.state.currentReferenceCount())
                }
                assertSame(wrapper, ComWrappersSupport.findHotCachedRcwForComObject(pointer))
            }
            assertSame(payload, project())
            assertNull(ComWrappersSupport.findRcwCandidateForOwnedRuntimeClass(pointer))
            assertEquals(1, host.state.currentReferenceCount())
        }
    }

    @Test
    fun candidate_lookup_preserves_owned_reference_and_defers_liveness_validation() {
        // C++/WinRT adopts typed ABI results directly. Kotlin retains ComWrappers-style
        // identity, while the generated caller owns the type/liveness proof and commit.
        ComWrappersSupport.clearRegistriesForTests()
        WinRTInspectableComObject(listOf(WinRTInspectableInterfaceDefinition(IID.IInspectable, emptyList()))).use { host ->
            val reference = host.createReference(IID.IInspectable)
            val wrapper = CandidateBase(reference)
            ComWrappersSupport.registerRuntimeClassWrapper(wrapper, reference)
            val owned = checkNotNull(host.tryCreateDetachedReference(IID.IInspectable))
            try {
                assertSame(wrapper, ComWrappersSupport.findRcwCandidateForOwnedRuntimeClass(owned))
                assertTrue(isLiveRuntimeClassRcwCandidate(wrapper))
                assertEquals(3, host.state.currentReferenceCount())
                reference.close()
                assertSame(wrapper, ComWrappersSupport.findRcwCandidateForOwnedRuntimeClass(owned))
                assertFalse(isLiveRuntimeClassRcwCandidate(wrapper))
                assertEquals(2, host.state.currentReferenceCount())
                // The ordinary fallback remains responsible for invalidation.
                assertNull(ComWrappersSupport.tryConsumeCachedRcwForOwnedRuntimeClass(owned, CandidateBase::class))
                assertEquals(2, host.state.currentReferenceCount())
                assertNull(ComWrappersSupport.findRcwCandidateForOwnedRuntimeClass(owned))
            } finally {
                reference.close()
                WinRTPlatformApi.releaseRaw(owned)
            }
            assertEquals(1, host.state.currentReferenceCount())
        }
        assertNull(ComWrappersSupport.findRcwCandidateForOwnedRuntimeClass(RawAddress.Null))
        ComWrappersSupport.clearRegistriesForTests()
    }

    @Test
    fun uninitialized_base_is_an_unconsumed_candidate_not_a_live_wrapper() {
        ComWrappersSupport.clearRegistriesForTests()
        WinRTInspectableComObject(listOf(WinRTInspectableInterfaceDefinition(IID.IInspectable, emptyList()))).use { host ->
            host.createReference(IID.IInspectable).use { reference ->
                val wrapper = CandidateBase(null)
                ComWrappersSupport.registerRuntimeClassWrapper(wrapper, reference)
                val owned = checkNotNull(host.tryCreateDetachedReference(IID.IInspectable))
                try {
                    assertSame(wrapper, ComWrappersSupport.findRcwCandidateForOwnedRuntimeClass(owned))
                    assertFalse(isLiveRuntimeClassRcwCandidate(wrapper))
                    assertEquals(3, host.state.currentReferenceCount())
                } finally { WinRTPlatformApi.releaseRaw(owned) }
            }
            assertEquals(1, host.state.currentReferenceCount())
        }
        ComWrappersSupport.clearRegistriesForTests()
    }
}
