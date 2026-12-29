@file:OptIn(kotlin.native.concurrent.ObsoleteWorkersApi::class)
@file:Suppress("DEPRECATION")

package io.github.composefluent.winrt.runtime

import kotlin.native.concurrent.TransferMode
import kotlin.native.concurrent.Worker
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class NonMarshalingContextTest {
    @Test
    fun failed_registration_never_exposes_the_owner_pointer_to_a_foreign_apartment() {
        RuntimeScope.initializeMultithreaded().use {
            for (prepare in listOf(false, true)) {
                WinRTInspectableComObject(
                    interfaceDefinitions = listOf(
                        WinRTInspectableInterfaceDefinition(
                            interfaceId = Guid("ecc8691b-c1db-4dc0-855e-65f6c551af49"), // INoMarshal
                            methods = emptyList(),
                            baseKind = WinRTComInterfaceBaseKind.IUnknown,
                        ),
                    ),
                    managedValue = Unit,
                ).use { host ->
                    host.createReference(IID.IUnknown).use { reference ->
                        val local = reference.pointer
                        if (prepare) assertRegistrationFailure { reference.prepareForCrossApartmentAccess() }
                        val worker = Worker.start()
                        try {
                            worker.execute(TransferMode.SAFE, { reference }) { foreign ->
                                RuntimeScope.initializeSingleThreaded().use {
                                    repeat(2) { assertRegistrationFailure { foreign.pointer } }
                                    assertRegistrationFailure { foreign.acquireOwnedPointer() }
                                    assertRegistrationFailure { foreign.getRefPointer() }
                                }
                            }.result
                        } finally {
                            worker.requestTermination().result
                        }
                        assertEquals(local, reference.pointer)
                    }
                }
            }
        }
    }
}

private fun assertRegistrationFailure(action: () -> Unit) {
    val failure = assertFailsWith<WinRTRuntimeException> { action() }
    assertEquals(HResult(0x80004021.toInt()), failure.hResult) // CO_E_NOT_SUPPORTED
}
