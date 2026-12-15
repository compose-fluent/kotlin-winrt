package io.github.composefluent.winrt.runtime

import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

internal interface ActionMethodContract {
    fun start(): WinRTAsyncActionReference?
}

private suspend fun awaitContract(contract: ActionMethodContract) = requireNotNull(contract.start()).await()

internal class ActionMethodFixture(override val nativeObject: ComObjectReference) : IWinRTObject, ActionMethodContract {
    var ordinaryCalls = 0

    @WinRTAsyncActionResultMethod(slot = 6)
    override fun start(): WinRTAsyncActionReference? {
        ordinaryCalls++
        return null
    }
}

class ImmediateActionAwaitLoweringTest {
    @Test
    fun only_immediate_await_on_the_final_generated_receiver_uses_the_abi_method() = runBlocking {
        val sourceId = Guid("45e82563-5220-45a7-9047-2646d9894653")
        var abiCalls = 0
        val start = WinRTInspectableMethodDefinition(ComMethodSignatures.HResult_Ptr) { args ->
            abiCalls++
            PlatformAbi.writePointer(args.single() as RawAddress, RawAddress.Null)
            KnownHResults.S_OK.value
        }
        WinRTInspectableComObject(listOf(WinRTInspectableInterfaceDefinition(sourceId, listOf(start)))).use { source ->
            source.createReference(sourceId).use { owner ->
                val fixture = ActionMethodFixture(owner)
                var receiverEvaluations = 0
                fun receiver(): ActionMethodFixture {
                    receiverEvaluations++
                    return fixture
                }
                assertFailsWith<IllegalArgumentException> { requireNotNull(receiver().start()).await() }
                assertEquals(1, receiverEvaluations)
                assertEquals(1, abiCalls)
                assertEquals(0, fixture.ordinaryCalls)

                assertFailsWith<IllegalArgumentException> { awaitContract(fixture) }
                val held = fixture.start()
                assertFailsWith<IllegalArgumentException> { requireNotNull(held).await() }
                assertFailsWith<IllegalArgumentException> { requireNotNull(fixture.start()).use { it.await() } }
                val error = assertFailsWith<IllegalArgumentException> {
                    requireNotNull(fixture.start()) { "custom message" }.await()
                }
                assertEquals("custom message", error.message)
                assertFailsWith<IllegalArgumentException> { awaitShadowedActionMethod(fixture) }
                assertEquals(1, abiCalls)
                assertEquals(5, fixture.ordinaryCalls)
            }
        }
    }
}
