package io.github.composefluent.winrt.runtime

import kotlin.test.Test
import kotlin.test.assertEquals

private class InboundIdentityTarget {
    var signed = 0
    var unsigned = 0u
    var onSigned: ((Int) -> Unit)? = null
}

@WinRTProjectionInboundCallSite
private fun consumeIdentity(
    target: InboundIdentityTarget,
    @WinRTProjectionParameter(abiType = "System.Int32") value: Int,
) {
    target.signed = value
    target.onSigned?.invoke(value)
    TODO("lower signed inbound entry")
}

@WinRTProjectionInboundCallSite
private fun consumeIdentity(
    target: InboundIdentityTarget,
    @WinRTProjectionParameter(abiType = "System.UInt32") value: UInt,
) {
    target.unsigned = value
    TODO("lower unsigned inbound entry")
}

class InboundEntryIdentityTest {
    @Test
    fun semantic_function_without_abi_entry_remains_callable() {
        val target = InboundIdentityTarget()
        consumeManagedOnly(target)
        assertEquals(9, target.signed)
    }

    @Test
    fun reentrant_calls_through_one_abi_entry_resolve_each_receiver() {
        val signed: (InboundIdentityTarget, Int) -> Unit = ::consumeIdentity
        val method = WinRTInspectableMethodDefinition(
            ComMethodSignature.of(ComAbiValueKind.Int32),
            abiEntryPoint = winRTProjectionInboundEntryPoint(signed),
        )
        val iid = Guid("d87cfe5c-964e-47b7-a663-7d1afcd3a6d7")
        val interfaces = listOf(WinRTInspectableInterfaceDefinition(iid, listOf(method)))
        fun host(target: InboundIdentityTarget) =
            WinRTInspectableComObject(interfaces, defaultInterfaceId = iid, managedValue = target)
        fun call(host: WinRTInspectableComObject, value: Int) {
            host.createPrimaryReference().use {
                HResult(ComVtableInvoker.invokeArgs(it.pointer, 6, value)).requireSuccess()
            }
        }

        val first = InboundIdentityTarget()
        val second = InboundIdentityTarget()
        host(first).use { outer ->
            host(second).use { inner ->
                first.onSigned = { if (it == 1) call(inner, 2) }
                second.onSigned = { if (it == 2) call(outer, 3) }
                call(outer, 1)
                assertEquals(3, first.signed)
                assertEquals(2, second.signed)
            }
        }
    }

    @Test
    fun equal_abi_overloads_and_immutable_aliases_preserve_managed_dispatch() {
        // CsWinRT Do_Abi entries identify semantic methods, even when ABI carriers agree.
        val signed: (InboundIdentityTarget, Int) -> Unit = ::consumeIdentity
        val signedAlias = signed
        val unsigned: (InboundIdentityTarget, UInt) -> Unit = ::consumeIdentity
        val target = InboundIdentityTarget()
        val iid = Guid("723801ca-a091-44e5-a301-432f624580b5")
        val methods = listOf(
            WinRTInspectableMethodDefinition(
                ComMethodSignature.of(ComAbiValueKind.Int32),
                abiEntryPoint = winRTProjectionInboundEntryPoint(signedAlias),
            ),
            WinRTInspectableMethodDefinition(
                ComMethodSignature.of(ComAbiValueKind.Int32),
                abiEntryPoint = winRTProjectionInboundEntryPoint(unsigned),
            ),
        )
        WinRTInspectableComObject(
            listOf(WinRTInspectableInterfaceDefinition(iid, methods)),
            defaultInterfaceId = iid,
            managedValue = target,
        ).use { host ->
            host.createPrimaryReference().use { receiver ->
                HResult(ComVtableInvoker.invokeArgs(receiver.pointer, 6, -7)).requireSuccess()
                HResult(ComVtableInvoker.invokeArgs(receiver.pointer, 7, -1)).requireSuccess()
                assertEquals(-7, target.signed)
                assertEquals(UInt.MAX_VALUE, target.unsigned)
            }
        }
    }
}

@WinRTProjectionInboundCallSite
private fun consumeManagedOnly(target: InboundIdentityTarget) {
    target.signed = 9
    TODO("inbound")
}
