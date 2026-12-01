package io.github.composefluent.winrt.runtime

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class ComIdentityKeyTest {
    // CsWinRT Runtime2 WindowsRuntimeMarshal.NativeReferenceEquals uses IUnknown
    // identity and disposes its temporary owner. Exercise the raw ABI because a
    // normal managed CCW cannot return the malformed/failing QI outputs below.
    @Test
    fun identity_query_balances_success_and_preserves_failure_contract() {
        if (!PlatformRuntime.isWindows) return
        withIdentityProbe { probe ->
            for (success in listOf(KnownHResults.S_OK, KnownHResults.S_FALSE)) {
                probe.result = success.value
                probe.output = probe.identity
                val releases = probe.releases
                assertEquals(probe.identity.value, ComWrappersSupport.rcwCacheKey(probe.input))
                assertEquals(releases + 1, probe.releases)
            }
            val releases = probe.releases
            for (failure in listOf(KnownHResults.E_NOINTERFACE, KnownHResults.E_FAIL)) {
                probe.result = failure.value
                probe.output = RawAddress.Null
                assertEquals(probe.input.value, ComWrappersSupport.rcwCacheKey(probe.input))
                probe.output = probe.identity
                if (failure == KnownHResults.E_NOINTERFACE) {
                    assertEquals(probe.input.value, ComWrappersSupport.rcwCacheKey(probe.input))
                } else {
                    assertEquals(failure, assertFailsWith<WinRTRuntimeException> {
                        ComWrappersSupport.rcwCacheKey(probe.input)
                    }.hResult)
                }
                assertEquals(releases, probe.releases)
            }
            probe.result = KnownHResults.S_OK.value
            probe.output = RawAddress.Null
            assertEquals(probe.input.value, ComWrappersSupport.rcwCacheKey(probe.input))
            assertEquals(releases, probe.releases)
            assertEquals(0L, ComWrappersSupport.rcwCacheKey(RawAddress.Null))
        }
    }

    @Test
    fun query_and_release_can_reenter_identity_resolution() {
        if (!PlatformRuntime.isWindows) return
        withIdentityProbe { probe ->
            var nested = false
            var entries = 0
            probe.reenter = {
                if (!nested) {
                    nested = true
                    try {
                        assertEquals(probe.identity.value, ComWrappersSupport.rcwCacheKey(probe.input))
                        entries++
                    } finally {
                        nested = false
                    }
                }
            }
            assertEquals(probe.identity.value, ComWrappersSupport.rcwCacheKey(probe.input))
            assertEquals(2, entries)
            assertEquals(3, probe.releases)
        }
    }

    private class IdentityProbe(val input: RawAddress, val identity: RawAddress) {
        var result = KnownHResults.S_OK.value
        var output = identity
        var releases = 0
        var reenter: (() -> Unit)? = null
    }

    private fun withIdentityProbe(block: (IdentityProbe) -> Unit) {
        PlatformAbi.confinedScope().use { scope ->
            val table = PlatformAbi.allocatePointerArray(scope, 3)
            val probe = IdentityProbe(
                PlatformAbi.allocatePointerArray(scope, 1),
                PlatformAbi.allocatePointerArray(scope, 1),
            )
            PlatformAbi.writePointer(probe.input, table)
            PlatformAbi.writePointer(probe.identity, table)
            ComAbiInteropBridge.createRawInt32Callback(
                parameterKinds = List(3) { ComAbiValueKind.Pointer },
            ) { arguments ->
                assertEquals(IID.IUnknown, PlatformAbi.readGuid(arguments[1] as RawAddress))
                probe.reenter?.invoke()
                PlatformAbi.writePointer(arguments[2] as RawAddress, probe.output)
                probe.result
            }.use { query ->
                ComAbiInteropBridge.createRawInt32Callback(
                    parameterKinds = listOf(ComAbiValueKind.Pointer),
                ) { arguments ->
                    assertEquals(probe.identity, arguments.single())
                    probe.releases++
                    probe.reenter?.invoke()
                    1
                }.use { release ->
                    PlatformAbi.writePointerAt(table, 0, query.pointer)
                    PlatformAbi.writePointerAt(table, 1, RawAddress.Null)
                    PlatformAbi.writePointerAt(table, 2, release.pointer)
                    block(probe)
                }
            }
        }
    }
}
