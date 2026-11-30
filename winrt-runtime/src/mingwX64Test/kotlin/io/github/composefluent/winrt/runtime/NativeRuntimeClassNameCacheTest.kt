@file:OptIn(
    kotlinx.cinterop.ExperimentalForeignApi::class,
    kotlin.native.runtime.NativeRuntimeApi::class,
    kotlin.native.concurrent.ObsoleteWorkersApi::class,
    kotlin.native.internal.InternalForKotlinNative::class,
    kotlin.ExperimentalStdlibApi::class,
)
@file:Suppress("DEPRECATION", "INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")

package io.github.composefluent.winrt.runtime

import kotlinx.cinterop.*
import kotlin.native.concurrent.TransferMode
import kotlin.native.concurrent.Worker
import kotlin.native.concurrent.waitWorkerTermination
import kotlin.native.runtime.GC
import kotlin.test.Test
import kotlin.test.assertEquals

// C++/WinRT hstring releases its retained native string with its owner. The
// Native adaptation's per-thread Cleaner root must also retire at thread exit.
class NativeRuntimeClassNameCacheTest {
    @Test
    fun canonical_inspectable_reads_the_name_after_release_and_cached_tear_off_skips_it() = memScoped {
        // C++/WinRT queries IUnknown for identity and owns the result HSTRING.
        // The Kotlin alias may return an existing projection at that boundary.
        val table = allocArray<COpaquePointerVar>(6)
        val direct = allocArray<COpaquePointerVar>(3)
        val alias = allocArray<COpaquePointerVar>(3)
        val counts = allocArray<IntVar>(4)
        for (i in 0..3) counts[i] = 0
        table[0] = staticCFunction(::queryDiscoveryIdentity).reinterpret()
        table[2] = staticCFunction(::releaseDiscoveryIdentity).reinterpret()
        table[4] = staticCFunction(::readDiscoveryName).reinterpret()
        direct[0] = table.reinterpret()
        direct[1] = direct.reinterpret()
        direct[2] = counts.reinterpret()
        alias[0] = table.reinterpret()
        alias[1] = direct.reinterpret()
        alias[2] = counts.reinterpret()
        val canonical = RawAddress(direct.rawValue.toLong())
        val tearOff = RawAddress(alias.rawValue.toLong())
        assertEquals("Tests.Canonical", tryReadRuntimeClassName(canonical))
        counts[3] = 0
        assertEquals("Tests.Canonical", readInspectableClassNameAfterIdentity(canonical) { error("Direct identity") })
        assertEquals(listOf(1, 1, 1), (1..3).map { counts[it] })
        fun knownAlias(): String? {
            return readInspectableClassNameAfterIdentity(tearOff) {
                assertEquals(canonical.value, it)
                assertEquals(2, counts[2])
                return "cached"
            }
        }
        assertEquals("cached", knownAlias())
        assertEquals(1, counts[3])
        assertEquals("Tests.Canonical", readInspectableClassNameAfterIdentity(tearOff) {
            assertEquals(canonical.value, it)
            assertEquals(3, counts[2])
            assertEquals(1, counts[3])
        })
        assertEquals(listOf(3, 3, 2), (1..3).map { counts[it] })
        counts[0] = KnownHResults.E_NOINTERFACE.value
        assertEquals("Tests.Canonical", readInspectableClassNameAfterIdentity(tearOff) { error("Optional QI miss") })
        counts[0] = KnownHResults.E_FAIL.value
        kotlin.test.assertEquals(KnownHResults.E_FAIL, kotlin.test.assertFailsWith<WinRTRuntimeException> {
            readInspectableClassNameAfterIdentity(tearOff) { error("Failed identity") }
        }.hResult)
        assertEquals(listOf(5, 3, 3), (1..3).map { counts[it] })
        alias[1] = null
        assertEquals("Tests.Canonical", readInspectableClassNameAfterIdentity(tearOff) { error("No identity") })
        assertEquals(listOf(6, 3, 4), (1..3).map { counts[it] })
    }

    @Test
    fun terminated_threads_release_the_class_name_cache_root() {
        exerciseClassNames()
        runWorker()
        drain()
        val roots = requireNotNull(GC.lastGCInfo).rootSet.stableReferences
        repeat(8) { runWorker() }
        drain()
        assertEquals(roots, requireNotNull(GC.lastGCInfo).rootSet.stableReferences)
    }

    private fun runWorker() {
        val worker = Worker.start()
        try {
            worker.execute(TransferMode.SAFE, { Unit }) { exerciseClassNames() }.result
        } finally {
            worker.requestTermination().result
            waitWorkerTermination(worker)
        }
    }

    private fun drain() {
        repeat(8) { PlatformFinalization.drain() }
    }
}

private fun exerciseClassNames() = memScoped {
    val table = allocArray<COpaquePointerVar>(6)
    val instance = allocArray<COpaquePointerVar>(1)
    table[4] = staticCFunction(::readProbeClassName).reinterpret()
    instance[0] = table.reinterpret()
    repeat(256) {
        assertEquals("Tests.Cache.Worker", tryReadRuntimeClassName(RawAddress(instance.rawValue.toLong())))
    }
}

private fun readProbeClassName(unused: COpaquePointer?, result: CPointer<COpaquePointerVar>?): Int {
    result!!.pointed.value = createOwnedHString("Tests.Cache.Worker").value.toCPointer()
    return KnownHResults.S_OK.value
}

private fun queryDiscoveryIdentity(self: COpaquePointer?, iid: COpaquePointer?, out: CPointer<COpaquePointerVar>?): Int {
    val fields = self!!.reinterpret<COpaquePointerVar>()
    val counts = fields[2]!!.reinterpret<IntVar>()
    counts[1] = counts[1] + 1
    out!!.pointed.value = fields[1]
    return counts[0]
}

private fun releaseDiscoveryIdentity(self: COpaquePointer?): UInt {
    val counts = self!!.reinterpret<COpaquePointerVar>()[2]!!.reinterpret<IntVar>()
    counts[2] = counts[2] + 1
    return 1u
}

private fun readDiscoveryName(self: COpaquePointer?, result: CPointer<COpaquePointerVar>?): Int {
    val counts = self!!.reinterpret<COpaquePointerVar>()[2]!!.reinterpret<IntVar>()
    counts[3] = counts[3] + 1
    result!!.pointed.value = createOwnedHString("Tests.Canonical").value.toCPointer()
    return KnownHResults.S_OK.value
}
