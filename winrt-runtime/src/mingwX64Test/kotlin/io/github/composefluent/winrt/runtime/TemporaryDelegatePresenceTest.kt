package io.github.composefluent.winrt.runtime

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

private fun interface PresenceCallback {
    fun invoke(value: Int)
}

private class PresenceSource(override val nativeObject: ComObjectReference) : IWinRTObject {
    var projectedReads = 0

    @get:WinRTDelegateResultGetter(6)
    val callback: PresenceCallback?
        get() {
            projectedReads++
            return null
        }
}

class TemporaryDelegatePresenceTest {
    @Test
    fun adjacent_single_use_locals_preserve_null_tests_and_escaping_references() {
        val iid = Guid("e44556b7-1e73-4b62-91eb-c242b2b4d865")
        var calls = 0
        var present = true
        WinRTInspectableComObject(listOf(WinRTInspectableInterfaceDefinition(iid, emptyList()))).use { target ->
            val getter = WinRTInspectableMethodDefinition(ComMethodSignatures.HResult_Ptr) { args ->
                calls++
                val owned = if (present) checkNotNull(target.tryCreateDetachedReference(iid)) else RawAddress.Null
                PlatformAbi.writePointer(args.single() as RawAddress, owned)
                KnownHResults.S_OK.value
            }
            WinRTInspectableComObject(listOf(WinRTInspectableInterfaceDefinition(iid, listOf(getter)))).use { publisher ->
                publisher.createPrimaryReference().use { reference ->
                    val source = PresenceSource(reference)
                    val initial = target.currentReferenceCount()
                    fun hasDelegate(): Boolean {
                        val callback = source.callback
                        val alias = callback
                        return null !== alias
                    }
                    fun isMissing(): Boolean {
                        val value = source.callback
                        return value == null
                    }
                    var observed: PresenceCallback? = null
                    fun escape(): Boolean {
                        val value = source.callback
                        observed = value
                        return value == null
                    }
                    var observedReads = -1
                    fun interleaved(): Boolean {
                        val value = source.callback
                        observedReads = source.projectedReads
                        return value == null
                    }
                    assertTrue(hasDelegate())
                    assertFalse(isMissing())
                    present = false
                    assertFalse(hasDelegate())
                    assertTrue(isMissing())
                    assertEquals(4, calls)
                    assertEquals(0, source.projectedReads)
                    assertEquals(initial, target.currentReferenceCount())
                    assertTrue(escape())
                    assertNull(observed)
                    assertTrue(interleaved())
                    assertEquals(2, observedReads)
                    assertEquals(2, source.projectedReads)
                    assertEquals(4, calls)
                }
            }
        }
    }

    @Test
    fun null_comparisons_and_discard_consume_one_getter_reference() {
        // C++/WinRT IUnknown::operator bool tests m_ptr; its temporary releases
        // on scope exit. The getter HRESULT still owns a partially written result.
        val iid = Guid("bd964bd4-9cf1-43ac-8113-04588456dbd3")
        var present = true
        var getHr = KnownHResults.S_OK.value
        var calls = 0
        WinRTInspectableComObject(listOf(WinRTInspectableInterfaceDefinition(iid, emptyList()))).use { target ->
            val getter = WinRTInspectableMethodDefinition(ComMethodSignatures.HResult_Ptr) { args ->
                calls++
                val owned = if (present) checkNotNull(target.tryCreateDetachedReference(iid)) else RawAddress.Null
                PlatformAbi.writePointer(args.single() as RawAddress, owned)
                getHr
            }
            WinRTInspectableComObject(listOf(WinRTInspectableInterfaceDefinition(iid, listOf(getter)))).use { publisher ->
                publisher.createPrimaryReference().use { reference ->
                    val source = PresenceSource(reference)
                    val initial = target.currentReferenceCount()
                    var receivers = 0
                    fun receiver(): PresenceSource { receivers++; return source }
                    fun discard() { receiver().callback }
                    assertTrue(receiver().callback != null)
                    assertFalse(null === receiver().callback)
                    discard()
                    present = false
                    assertTrue(receiver().callback === null)
                    assertFalse(null != receiver().callback)
                    assertEquals(5, receivers)
                    assertEquals(receivers, calls)
                    assertEquals(0, source.projectedReads)
                    assertEquals(initial, target.currentReferenceCount())

                    present = true
                    getHr = KnownHResults.E_FAIL.value
                    assertEquals(KnownHResults.E_FAIL, assertFailsWith<WinRTRuntimeException> { discard() }.hResult)
                    assertEquals(initial, target.currentReferenceCount())
                    val escaped = receiver().callback
                    assertNull(escaped)
                    assertEquals(1, source.projectedReads)
                    assertEquals(6, calls)
                }
            }
        }
    }
}
