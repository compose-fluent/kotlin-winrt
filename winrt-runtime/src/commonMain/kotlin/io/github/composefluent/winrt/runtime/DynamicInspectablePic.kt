package io.github.composefluent.winrt.runtime

import kotlin.concurrent.Volatile

internal expect fun pinExternalInspectableTable(table: Long): Boolean

internal val excludedInspectableModules = listOf(
    "combase.dll", "rpcrt4.dll", "ole32.dll", "oleaut32.dll", "actxprxy.dll",
    "WinTypes.dll", "WinRT.Runtime.dll", "kotlin_winrt_bridge.dll",
)

// One negative page hint avoids repeated loader calls for shared system tables
// (notably erased pairs in WinTypes). It never grants admission or selects a
// projection. Address reuse can only suppress learning until the next clear.
internal object ExcludedInspectablePage {
    @Volatile private var page = 0L
    fun contains(address: Long): Boolean = page == address.ushr(12)
    fun reject(address: Long): Boolean {
        page = address.ushr(12)
        return false
    }
    fun clear() { page = 0L }
}

internal class DynamicVtablePicEntry(
    val generation: Any,
    val plan: DynamicRcwProjectionPlan,
    val defaultIsPrimary: Boolean,
)

// Publish immutable snapshots. Never hold the writer lock over loader calls, QI or Release:
// all can reenter registration and retire the generation being learned.
internal object DynamicInspectablePic {
    private const val LIMIT = 256
    private val clientSecurity = Guid("0000013D-0000-0000-C000-000000000046")
    private val lock = PlatformLock()
    private class Snapshot(
        val generation: Any = Any(),
        val keys: LongArray = LongArray(0),
        val entries: Array<DynamicVtablePicEntry> = emptyArray(),
    )

    @Volatile private var current = Snapshot()
    val generation: Any get() = current.generation

    fun clear() = lock.withLock {
        current = Snapshot()
        ExcludedInspectablePage.clear()
    }

    fun lookup(table: Long): DynamicVtablePicEntry? {
        val snapshot = current
        val keys = snapshot.keys
        for (i in keys.indices) if (keys[i] == table) return snapshot.entries[i]
        return null
    }

    @RetainNativeEntry @NoNativeInline
    fun learn(pointer: RawAddress, generation: Any, plan: DynamicRcwProjectionPlan) {
        val sealed = plan.factory as? GeneratedSealedRuntimeClassFactory
        val iid = sealed?.type?.interfaceId ?: plan.valuePlan?.referenceIid
            ?: (plan.factory as? ClosedPairFactory)?.iid ?: return
        val table = PlatformAbi.readInt64(pointer)
        if (current.keys.size >= LIMIT || ExcludedInspectablePage.contains(table) || lookup(table) != null) return
        if (PlatformValueBox.available && table == PlatformValueBox.table(0)) return
        if (!pinExternalInspectableTable(table) || !isLocal(pointer)) return
        val queried = withQueryInterfaceResult(pointer, iid) { hr, result ->
            if (hr != 0 || result == RawAddress.Null) {
                if (hr >= 0 && result != RawAddress.Null) WinRTPlatformApi.releaseRaw(result)
                return
            }
            result
        }
        val primary = queried == pointer
        WinRTPlatformApi.releaseRaw(queried)
        if (!primary && sealed == null) return
        lock.withLock {
            val old = current
            if (old.generation === generation && old.keys.size < LIMIT && table !in old.keys) {
                current = Snapshot(generation, old.keys + table, old.entries + DynamicVtablePicEntry(generation, plan, primary))
            }
        }
    }

    private fun isLocal(pointer: RawAddress): Boolean =
        withQueryInterfaceResult(pointer, clientSecurity) { hr, result ->
            if (hr >= 0 && result != RawAddress.Null) WinRTPlatformApi.releaseRaw(result)
            hr == KnownHResults.E_NOINTERFACE.value
        }
}
