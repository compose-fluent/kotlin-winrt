@file:OptIn(
    kotlinx.cinterop.ExperimentalForeignApi::class,
    kotlin.experimental.ExperimentalNativeApi::class,
    kotlin.native.internal.InternalForKotlinNative::class,
)
@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")

package io.github.composefluent.winrt.runtime

import io.github.composefluent.winrt.runtime.nativeapi.*
import kotlinx.cinterop.COpaque
import kotlinx.cinterop.StableRef
import kotlinx.cinterop.asStableRef
import kotlinx.cinterop.rawValue
import kotlinx.cinterop.staticCFunction
import kotlinx.cinterop.toCPointer
import kotlin.native.concurrent.ThreadLocal
import kotlin.native.ref.createCleaner
import kotlin.native.internal.GCUnsafeCall

// Keep the scoped ABI input in one Native root frame; only a typed result needs a wrapper.
@kotlin.native.NoInline
internal actual fun acquireOwnedNativeCapture(factory: WinRTNativeCaptureFactory, bits: Long): RawAddress {
    if (!factory.staticMaterializer || FeatureSwitches.traceCcw) {
        return acquireCaptureWithManagedHost(factory, bits)
    }
    return acquirePreparedCapture(currentCaptureTemplate(factory), bits)
}

internal actual fun createOwnedNativeCaptureReference(
    factory: WinRTNativeCaptureFactory, bits: Long,
): WinRTDelegateReference {
    if (!factory.staticMaterializer || FeatureSwitches.traceCcw) return factory.createHostedReference(bits)
    val template = currentCaptureTemplate(factory)
    val primary = acquirePreparedCapture(template, bits)
    return WinRTDelegateReference.adoptPrimary(primary, factory.descriptor, template.marshalingType)
}

@Suppress("NOTHING_TO_INLINE")
private inline fun currentCaptureTemplate(factory: WinRTNativeCaptureFactory): NativeCaptureTemplate {
    val generation = ProjectedDelegateCcwCache.generation
    val cached = factory.platformTemplate
    return if (cached != null && cached.generation === generation &&
        cached.definitionGeneration === WinRTDelegateCcwTemplates.generation) cached
        else createNativeCaptureTemplate(factory, generation)
}

@Suppress("NOTHING_TO_INLINE")
private inline fun acquirePreparedCapture(template: NativeCaptureTemplate, bits: Long): RawAddress {
    val slot = nativeCaptureSlot ?: createNativeCaptureSlot()
    val address = acquireNativeCaptureLeaf(slot.address, template.address, bits)
    // A generation change may remove the cache owner while native creation runs.
    // The new instance acquires its type reference before this owner can be collected.
    winRTKeepAlive(template)
    winRTKeepAlive(slot)
    if (address == 0L) throwNativeCaptureAllocationFailure()
    return RawAddress(address)
}

// NativeMem.kt uses the same Native contract for malloc/free. These leaves
// touch only native storage and atomics; no Kotlin callback is permitted.
@GCUnsafeCall("kotlin_winrt_capture_acquire_slot")
private external fun acquireNativeCaptureLeaf(slotAddress: Long, typeAddress: Long, bits: Long): Long

@GCUnsafeCall("kotlin_winrt_capture_try_release_slot")
private external fun releaseNativeCaptureLeaf(address: Long, slotAddress: Long): Long

internal actual fun releaseOwnedNativeCapture(pointer: RawAddress) {
    // A release on a foreign thread must not allocate a cache or cleaner.
    val slot = nativeCaptureSlot
    val outcome = releaseNativeCaptureLeaf(pointer.value, if (slot == null) 0L else slot.address)
    winRTKeepAlive(slot)
    if (outcome != 1L) releaseNativeCaptureSlowPath(pointer, outcome)
}

@ThreadLocal
private var nativeCaptureSlot: NativeCaptureSlot? = null

private class NativeCaptureSlot(val address: Long) {
    @Suppress("unused")
    private val cleanup = createCleaner(address) { kotlin_winrt_capture_slot_dispose(it) }
}

@RetainNativeEntry @NoNativeInline
private fun createNativeCaptureSlot(): NativeCaptureSlot {
    val address = kotlin_winrt_capture_slot_create()
    if (address == 0L) throwNativeCaptureAllocationFailure()
    return try {
        NativeCaptureSlot(address).also { nativeCaptureSlot = it }
    } catch (failure: Throwable) {
        kotlin_winrt_capture_slot_dispose(address)
        throw failure
    }
}

// Native root placement runs after its own inliner. Keep the managed roots
// required by these rare transitions out of the primitive-only success path.
@RetainNativeEntry @NoNativeInline
private fun releaseNativeCaptureSlowPath(pointer: RawAddress, outcome: Long) {
    if (outcome == 0L) {
        // Managed root transitions, tracing and non-native factories retain the
        // ordinary COM boundary, which can run arbitrary managed cleanup.
        WinRTPlatformApi.releaseRaw(pointer)
    } else {
        // The leaf retired the last type reference but did not call Kotlin.
        // Dispose its StableRef through an ordinary, GC-safe foreign call.
        kotlin_winrt_capture_dispose_retired_type(outcome)
    }
}

@RetainNativeEntry @NoNativeInline
private fun throwNativeCaptureAllocationFailure(): Nothing =
    throw OutOfMemoryError("Cannot allocate native WinRT capture.")

// Keep compatibility setup and its GC roots out of every static capture call.
@RetainNativeEntry @NoNativeInline
private fun acquireCaptureWithManagedHost(factory: WinRTNativeCaptureFactory, bits: Long): RawAddress =
    ProjectedDelegateCcwCache.acquireNativeCaptureCallReference(factory, bits).initialPrimaryReference()

// The descriptor is rooted by native type metadata. It deliberately does not
// reference its template owner: retired generations must be collectable while
// their last native instances still keep the descriptor alive.
private class NativeCaptureDescriptor(
    val factory: WinRTNativeCaptureFactory,
    val definition: WinRTCcwDefinition,
    val shape: WinRTInspectableComObject.ManagedCcwShape,
    val generation: Any,
)

internal actual class NativeCaptureTemplate(
    val address: Long,
    val generation: Any,
    val definitionGeneration: Any,
    val marshalingType: WinRTObjectReferenceMarshalingType,
) {
    @Suppress("unused")
    private val cleanup = createCleaner(address) { kotlin_winrt_capture_type_release(it) }
}

// Only immutable type-cache initialization uses this lock. Per-object identity
// locking remains lazy until an actual managed observer asks for a host.
private object NativeCaptureTemplateCache {
    val lock = PlatformLock()
}

// Native places root frames after its own inliner. LLVM may still inline this
// cold call later, but its frame then remains on the initialization branch.
@RetainNativeEntry @NoNativeInline
private fun createNativeCaptureTemplate(factory: WinRTNativeCaptureFactory, generation: Any): NativeCaptureTemplate =
    NativeCaptureTemplateCache.lock.withLock {
        val current = factory.platformTemplate
        val definitionGeneration = WinRTDelegateCcwTemplates.generation
        if (current != null && current.generation === generation &&
            current.definitionGeneration === definitionGeneration) return@withLock current
        val definition = factory.preparedDefinition()
        val shape = WinRTInspectableComObject.cachedShape(definition)
        shape.queryInterfaceTableShape.shareNativeEntries()
        val descriptor = NativeCaptureDescriptor(factory, definition, shape, generation)
        val config = PlatformAbi.allocateBytesOwned(shape.interfaceCount.toLong() * 3 * Long.SIZE_BYTES, 8)
        val reference = try { StableRef.create(descriptor) } catch (failure: Throwable) {
            config.close()
            throw failure
        }
        var address = 0L
        try {
            shape.recordDefinitions.forEachIndexed { index, entry ->
                val offset = index.toLong() * 3 * Long.SIZE_BYTES
                val prefix = if (entry.baseKind == WinRTComInterfaceBaseKind.IInspectable) 6 else 3
                config.writeInt64(offset, shape.vtablePointerValues[index])
                config.writeInt64(offset + 8, (prefix + entry.methods.size).toLong())
                config.writeInt64(offset + 16,
                    if (index == shape.primaryInterfaceIndex || entry.interfaceId == IID.IAgileObject) 1 else 0)
            }
            address = kotlin_winrt_capture_type_create(
                reference.asCPointer().rawValue.toLong(), shape.interfaceCount,
                shape.queryInterfaceTableShape.entryCount, config.pointer.value,
                shape.queryInterfaceTableShape.sharedEntriesPointer.value,
                shape.primaryInterfaceIndex.toLong() * managedComInterfaceObjectSizeBytes,
                staticCFunction(::promoteNativeCaptureCallback).rawValue.toLong(),
                staticCFunction(::disposeNativeCaptureDescriptor).rawValue.toLong(),
            )
            if (address == 0L) throw OutOfMemoryError("Cannot allocate WinRT capture type.")
            val marshalingType = if (shape.referencesAreAgile) WinRTObjectReferenceMarshalingType.Agile
                else WinRTObjectReferenceMarshalingType.Unknown
            NativeCaptureTemplate(address, generation, definitionGeneration, marshalingType).also { factory.platformTemplate = it }
        } catch (failure: Throwable) {
            if (address == 0L) reference.dispose() else kotlin_winrt_capture_type_release(address)
            throw failure
        } finally {
            config.close()
        }
    }

private fun disposeNativeCaptureDescriptor(address: Long) {
    address.toCPointer<COpaque>()!!.asStableRef<NativeCaptureDescriptor>().dispose()
}

private fun promoteNativeCaptureCallback(address: Long): Int = try {
    promoteNativeCapture(address)
    KnownHResults.S_OK.value
} catch (failure: Throwable) {
    winRTProjectionInboundFailure(failure)
}

private fun existingNativeCaptureBinding(address: Long): ManagedComInboundBinding? {
    val binding = kotlin_winrt_capture_binding(address)
    return if (binding == 0L) null else binding.toCPointer<COpaque>()!!
        .asStableRef<NativeManagedComHostMemory>().get().binding
}

@PublishedApi
internal fun promoteNativeCapture(address: Long): ManagedComInboundBinding {
    existingNativeCaptureBinding(address)?.let { return it }
    val descriptor = kotlin_winrt_capture_descriptor(address).toCPointer<COpaque>()!!
        .asStableRef<NativeCaptureDescriptor>().get()
    // The caller owns a COM reference. Other owners can change the native count
    // during construction, so adoption must never initialize that count cell.
    // Platform locking can park safely during GC; no C spin waits for Kotlin.
    return withObjectReferenceLock(descriptor) {
        existingNativeCaptureBinding(address)?.let { return@withObjectReferenceLock it }
        val base = kotlin_winrt_capture_base(address)
        val allocation = AdoptedNativeCaptureMemory(base)
        try {
            val host = WinRTInspectableComObject.adoptNativeCapture(
                descriptor.factory, descriptor.definition, descriptor.shape, descriptor.generation, allocation,
            )
            allocation.committed = true
            kotlin_winrt_capture_publish(address, host.platformHandle.value)
            host
        } catch (failure: Throwable) {
            // Constructor failure has not consumed the caller's native owner.
            // Drop only the new managed descriptor/root; leave its COM block live.
            allocation.close()
            throw failure
        }
    }
}

private class AdoptedNativeCaptureMemory(private val base: Long) : NativeManagedComHostMemory(
    (base - Long.SIZE_BYTES).toCPointer<COpaque>()!!, nativeAddressBits(base), 0,
) {
    var committed = false

    override fun close() {
        binding = null
        reference.dispose()
        if (committed) kotlin_winrt_capture_destroy(base)
    }
}
