package io.github.composefluent.winrt.compiler.callsites.lowering

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class NativeInputHelpersTest {
    private val runtime = "io.github.composefluent.winrt.runtime"
    private val symbols = mapOf(
        "borrowManagedInspectableNative" to (listOf("kotlin.Any?") to "$runtime.RawAddress"),
        "isLiveRuntimeClassRcwCandidateNative" to (listOf("$runtime.WinRTObjectBase<*>") to "kotlin.Boolean"),
        "winRTNativeInvokeInspectableI32" to
            (listOf("$runtime.ComObjectReference", "kotlin.Int", "kotlin.Any?", "kotlin.Int") to "kotlin.Unit"),
        "winRTCheckedReferenceResultNoArgs" to (listOf("$runtime.RawComPtr", "kotlin.Int") to "kotlinx.cinterop.Vector128"),
        "winRTReleaseRawPointer" to (listOf("$runtime.RawAddress") to "kotlin.Unit"),
        "beginProjectedReferenceNative" to (listOf("kotlin.Any", "$runtime.WinRTTypeHandle") to "kotlin.Any"),
        "projectedReferencePointerNative" to (listOf("kotlin.Any?") to "$runtime.RawAddress"),
        "endProjectedInterfaceCallNative" to (listOf("kotlin.Any?", "$runtime.ManagedProjectionCall?", "kotlin.Any?") to "kotlin.Unit"),
    )

    @Test
    fun resolvesReleaseIndependentlyOfTheCompleteLeaseProtocol() {
        for (missing in symbols.keys + null) {
            val helpers = resolveNativeInputHelpers { name, args, result ->
                name.takeIf { it != missing && symbols[name] == (args to result) }
            }
            assertEquals("winRTReleaseRawPointer".takeUnless { it == missing }, helpers.release)
            assertEquals("winRTNativeInvokeInspectableI32".takeUnless { it == missing }, helpers.invokeInspectableI32)
            assertEquals("winRTCheckedReferenceResultNoArgs".takeUnless { it == missing }, helpers.checkedReference)
            assertEquals("borrowManagedInspectableNative".takeUnless { it == missing }, helpers.borrow)
            assertEquals("isLiveRuntimeClassRcwCandidateNative".takeUnless { it == missing }, helpers.live)
            if (missing !in setOf("beginProjectedReferenceNative", "projectedReferencePointerNative", "endProjectedInterfaceCallNative")) {
                assertEquals("beginProjectedReferenceNative", helpers.projected?.begin)
                assertEquals("projectedReferencePointerNative", helpers.projected?.pointer)
                assertEquals("endProjectedInterfaceCallNative", helpers.projected?.end)
            } else assertNull(helpers.projected)
        }
    }

    @Test
    fun olderRuntimeKeepsExpandedCalls() {
        val helpers = resolveNativeInputHelpers<String> { _, _, _ -> null }
        assertNull(helpers.release)
        assertNull(helpers.live)
        assertNull(helpers.checkedReference)
        assertNull(helpers.invokeInspectableI32)
        assertNull(helpers.borrow)
        assertNull(helpers.projected)
    }
}
