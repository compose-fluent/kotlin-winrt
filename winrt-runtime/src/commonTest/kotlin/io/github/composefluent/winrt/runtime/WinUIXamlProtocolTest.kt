@file:OptIn(InternalWinRTApi::class)

package io.github.composefluent.winrt.runtime

import kotlinx.coroutines.awaitCancellation
import kotlin.test.Test
import kotlin.test.assertEquals

class WinUIXamlProtocolTest {
    @Test
    fun conditionsUseWindowsMetadata() {
        RuntimeScope.multiThreaded {
            fun checkQuery(expected: Boolean, member: String, vararg args: String) {
                val name = member + args.joinToString()
                for (inverse in listOf(false, true)) {
                    assertEquals(expected != inverse, WinUIXamlApiInformation.evaluate(member, name, inverse, arrayOf(*args)), name)
                }
            }
            val type = "Windows.Foundation.Uri"
            val contract = "Windows.Foundation.UniversalApiContract"
            checkQuery(true, "IsTypePresent", type)
            checkQuery(false, "IsTypePresent", "Windows.Foundation.MissingType")
            checkQuery(true, "IsMethodPresent", type, "CombineUri")
            checkQuery(true, "IsMethodPresent", type, "CombineUri", "1")
            checkQuery(false, "IsMethodPresent", type, "CombineUri", "2")
            checkQuery(true, "IsEventPresent", "Windows.ApplicationModel.Core.CoreApplication", "Suspending")
            checkQuery(true, "IsPropertyPresent", type, "Host")
            checkQuery(true, "IsReadOnlyPropertyPresent", type, "Host")
            checkQuery(false, "IsWriteablePropertyPresent", type, "Host")
            checkQuery(true, "IsEnumNamedValuePresent", "Windows.Foundation.AsyncStatus", "Started")
            checkQuery(true, "IsApiContractPresent", contract, "1")
            checkQuery(true, "IsApiContractPresent", contract, "1", "0")
        }
    }

    @Test
    fun handlerStartsImmediatelyAndCancelsOnDisconnectAndClose() {
        val state = WinUIXamlConnectionState()
        var running = 0
        for (id in 1..2) {
            state.subscribeEvent(id, Any(), Any(), false, false, { _, _: Unit -> }) { _, _, target ->
                target.launchHandler {
                    running++
                    try { awaitCancellation() } finally { running-- }
                }
            }
        }
        assertEquals(2, running)
        state.disconnect(1)
        assertEquals(1, running)
        state.close()
        assertEquals(0, running)
    }
}
