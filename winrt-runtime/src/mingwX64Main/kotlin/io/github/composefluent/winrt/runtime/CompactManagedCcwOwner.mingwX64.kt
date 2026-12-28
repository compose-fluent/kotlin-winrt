@file:OptIn(
    kotlinx.cinterop.ExperimentalForeignApi::class,
    kotlin.experimental.ExperimentalNativeApi::class,
    kotlin.native.internal.InternalForKotlinNative::class,
)
@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")

package io.github.composefluent.winrt.runtime

import io.github.composefluent.winrt.runtime.nativeapi.*
import kotlinx.cinterop.COpaque
import kotlinx.cinterop.COpaquePointer
import kotlinx.cinterop.StableRef
import kotlinx.cinterop.asStableRef
import kotlinx.cinterop.rawValue
import kotlinx.cinterop.staticCFunction
import kotlinx.cinterop.toCPointer
import kotlin.native.internal.GCUnsafeCall
import kotlin.native.internal.ref.createRetainedExternalRCRef
import kotlin.native.internal.ref.createUnretainedExternalRCRef
import kotlin.native.internal.ref.dereferenceExternalRCRefOrNull
import kotlin.native.internal.ref.disposeExternalRCRef
import kotlin.native.internal.ref.releaseExternalRCRef
import kotlin.native.ref.createCleaner

internal actual val useCompactManagedCcwOwner: Boolean = true

internal actual fun createCompactManagedCcwOwner(
    value: Any,
    definition: WinRTCcwDefinition,
    firstInterfaceId: Guid?,
): CompactCallOwner? {
    val template = compactOwnerTemplate(definition) ?: return null
    val shape = template.descriptor.shape
    val primary = shape.primaryInterfaceId
    val firstIndex = if (firstInterfaceId == null ||
        firstInterfaceId.abiLowBits == primary.abiLowBits && firstInterfaceId.abiHighBits == primary.abiHighBits
    ) shape.primaryInterfaceIndex else shape.interfaceIndex(firstInterfaceId).let { if (it < 0) shape.primaryInterfaceIndex else it }
    val address = template.allocate(value, firstNativeOwner = false, borrowReady = true)
    return try {
        NativeCompactManagedOwner(value, address, template.descriptor, firstIndex)
    } catch (failure: Throwable) {
        releaseFailedOwner(address, failure)
    }
}

@RetainNativeEntry @NoNativeInline
private fun releaseFailedOwner(address: Long, failure: Throwable): Nothing {
    kotlin_winrt_managed_owner_release_baseline(address)
    throw failure
}

internal actual fun preparedCompactDelegateLayout(definition: WinRTCcwDefinition): PreparedCompactDelegateLayout? =
    compactOwnerTemplate(definition)

private typealias EventPointer = COpaquePointer?

// The two pointer parameters are fixed. Select the exact third ABI carrier,
// including XMM2 for Float/Double, without a per-signature callback trampoline.
internal actual fun platformRawEventEntryPoint(signature: ComMethodSignature): RawAddress {
    val kinds = signature.explicitParameterKinds
    if (signature.resultKind != ComAbiValueKind.Int32 || kinds.size != 2 || kinds[0] != ComAbiValueKind.Pointer) {
        return RawAddress.Null
    }
    val entry: COpaquePointer = when (kinds[1]) {
        ComAbiValueKind.Int8 -> staticCFunction { p: EventPointer, s: EventPointer, v: Byte -> rawEvent(p, s, v.toLong()) }
        ComAbiValueKind.Int16 -> staticCFunction { p: EventPointer, s: EventPointer, v: Short -> rawEvent(p, s, v.toLong()) }
        ComAbiValueKind.Int32 -> staticCFunction { p: EventPointer, s: EventPointer, v: Int -> rawEvent(p, s, v.toLong()) }
        ComAbiValueKind.Int64 -> staticCFunction { p: EventPointer, s: EventPointer, v: Long -> rawEvent(p, s, v) }
        ComAbiValueKind.Float -> staticCFunction { p: EventPointer, s: EventPointer, v: Float ->
            rawEvent(p, s, v.toRawBits().toLong())
        }
        ComAbiValueKind.Double -> staticCFunction { p: EventPointer, s: EventPointer, v: Double ->
            rawEvent(p, s, v.toRawBits())
        }
        ComAbiValueKind.Pointer -> staticCFunction { p: EventPointer, s: EventPointer, v: EventPointer ->
            rawEvent(p, s, v.asRawAddress().value)
        }
        is ComAbiValueKind.Struct -> return RawAddress.Null
    }
    return entry.asRawAddress()
}

private fun rawEvent(self: EventPointer, sender: EventPointer, args: Long): Int = try {
    val target = knownCompactManagedOwnerValue(self.asRawAddress().value) as? WinRTRawDelegateCallback
    if (target == null) KnownHResults.E_POINTER.value else target.invoke(sender.asRawAddress().value, args, 0, 0, 0, 0, 0)
} catch (failure: Throwable) {
    winRTProjectionInboundFailure(failure)
}

// Like NativeMem allocation, this only initializes native storage. The caller
// has already created the external root and keeps the type alive until return.
@GCUnsafeCall("kotlin_winrt_allocate_managed_owner")
private external fun allocateManagedOwner(type: Long, target: Long, initialCount: Long, registered: Int): Long

@GCUnsafeCall("kotlin_winrt_allocate_transferred_managed_owner")
private external fun allocateTransferredManagedOwner(type: Long, retainedTarget: Long, event: Int): Long

@GCUnsafeCall("kotlin_winrt_try_retain_managed_owner")
private external fun tryRetainManagedOwner(address: Long): Int

@GCUnsafeCall("kotlin_winrt_try_retire_rooted_managed_owner")
private external fun tryRetireRootedManagedOwner(address: Long): Int

private fun compactOwnerTemplate(definition: WinRTCcwDefinition): CompactManagedOwnerTemplate? {
    if (!definition.hasSharedInterfaceLayout || !definition.supportsWeakManagedValue || FeatureSwitches.traceCcw) return null
    return definition.preparedCompactOwner as? CompactManagedOwnerTemplate ?: prepareCompactManagedOwner(definition)
}

// Native type storage roots only this descriptor. It must not point back to the
// definition/template owner, otherwise its cleaner could never retire the type.
private class CompactManagedOwnerDescriptor(
    val shape: WinRTInspectableComObject.ManagedCcwShape,
    val runtimeClassName: String?,
) {
    val lock = PlatformLock()
    val interfaces = Array(shape.interfaceCount) { index ->
        val iid = shape.recordDefinitions[index].interfaceId
        CompactInterfaceLayout(iid.abiLowBits, iid.abiHighBits,
            (shape.inspectableInterfaceIndex - index) * managedComInterfaceObjectSizeBytes)
    }
    val marshalingType = if (shape.referencesAreAgile) WinRTObjectReferenceMarshalingType.Agile else WinRTObjectReferenceMarshalingType.Unknown
}

private class CompactManagedOwnerTemplate(val address: Long, val descriptor: CompactManagedOwnerDescriptor) : PreparedCompactDelegateLayout {
    @Suppress("unused")
    private val cleanup = createCleaner(address) { kotlin_winrt_capture_type_release(it) }
    private val inspectableOffset = relativeInterfaceOffset(descriptor.shape.inspectableInterfaceIndex)

    private fun relativeInterfaceOffset(index: Int): Long =
        (index - descriptor.shape.primaryInterfaceIndex).toLong() * managedComInterfaceObjectSizeBytes

    fun allocate(value: Any, firstNativeOwner: Boolean, borrowReady: Boolean = false): Long {
        val target = if (firstNativeOwner) createRetainedExternalRCRef(value) else createUnretainedExternalRCRef(value)
        val initial = if (firstNativeOwner) 2L else if (borrowReady) managedComBorrowReadyBaseline else 1L
        // Only a compiler-owned default CCW has a registered weak source.
        // Unwrap-capable targets can select another identity at Resolve.
        val registered = borrowReady && value !is IWinRTObject && value !is ComObjectReference
        val primary = allocateManagedOwner(address, target.toLong(), initial, if (registered) 1 else 0)
        return finishAllocation(primary, target, firstNativeOwner)
    }

    private fun finishAllocation(primary: Long, target: kotlin.native.internal.NativePtr, retained: Boolean): Long {
        winRTKeepAlive(this)
        if (primary == 0L) allocationFailed(target, retained)
        return primary
    }

    @RetainNativeEntry @NoNativeInline
    private fun allocationFailed(target: kotlin.native.internal.NativePtr, retained: Boolean): Nothing {
        if (retained) releaseExternalRCRef(target)
        disposeExternalRCRef(target)
        throw OutOfMemoryError("Cannot allocate native managed WinRT owner.")
    }

    private fun acquirePrimary(handle: WinRTDelegateHandle, target: Any): Long {
        if (handle.compactPrimary == 0L) {
            val first = allocateForHandle(handle, target, firstNativeOwner = true)
            if (first != 0L) return first
        }
        return descriptor.lock.withLock {
            val primary = handle.compactPrimary
            if (primary == retiredCompactPrimary) return 0L
            retainCompactReference(primary, target)
            primary
        }
    }

    // The first native owner is reserved before publication. Close can retire
    // the baseline during registration, but cannot consume that external owner.
    private fun allocateForHandle(handle: WinRTDelegateHandle, target: Any, firstNativeOwner: Boolean): Long {
        val primary = allocate(target, firstNativeOwner)
        val cleanup = try {
            createCompactDelegateBaselineRegistration(primary)
        } catch (failure: Throwable) {
            discardUnpublished(primary, firstNativeOwner)
            throw failure
        }
        if (handle.installCompactPrimary(primary)) {
            if (!handle.installCompactCleanup(cleanup)) disarmCompactDelegateBaselineRegistration(cleanup)
            return primary
        }
        disarmCompactDelegateBaselineRegistration(cleanup)
        discardUnpublished(primary, firstNativeOwner)
        return 0L
    }

    private fun discardUnpublished(primary: Long, firstNativeOwner: Boolean) {
        if (firstNativeOwner) kotlin_winrt_managed_owner_release(primary)
        kotlin_winrt_managed_owner_release_baseline(primary)
    }

    override fun tryCreatePrimaryReference(handle: WinRTDelegateHandle, target: Any): WinRTDelegateReference? {
        val primary = acquirePrimary(handle, target)
        if (primary == 0L) return null
        return WinRTDelegateReference.adoptPrimary(RawAddress(primary), handle.descriptor, descriptor.marshalingType)
    }

    private fun transferredPointer(target: Any, event: Int): RawAddress {
        val pinned = createRetainedExternalRCRef(target)
        val primary = allocateTransferredManagedOwner(address, pinned.toLong(), event)
        return RawAddress(finishAllocation(primary, pinned, retained = true))
    }

    override fun createTransferredReference(target: Any, type: WinRTDelegateDescriptor): WinRTDelegateReference =
        WinRTDelegateReference.adoptPrimary(transferredPointer(target, event = 0), type, descriptor.marshalingType)

    override fun createEventReference(target: Any): RawAddress =
        transferredPointer(target, event = 1)

    override fun tryAcquireMarshalingReference(handle: WinRTDelegateHandle, target: Any, inspectable: Boolean): RawAddress {
        if (inspectable && descriptor.shape.inspectableInterfaceIndex < 0) return RawAddress.Null
        val primary = acquirePrimary(handle, target)
        return RawAddress(if (inspectable && primary != 0L) primary + inspectableOffset else primary)
    }

    override fun tryCreateInterfaceReference(handle: WinRTDelegateHandle, target: Any, interfaceId: Guid): ComObjectReference? {
        val index = descriptor.shape.interfaceIndex(interfaceId)
        if (index < 0) return null // A forwarded IID needs the host's external QI path.
        val primary = acquirePrimary(handle, target)
        if (primary == 0L) return null
        val pointer = RawAddress(primary + relativeInterfaceOffset(index))
        val owner = createProjectedResultOwner(pointer.asRawComPtr(), interfaceId, descriptor.marshalingType)
        return ComWrappersSupport.withProjectionFailureCleanup(owner) { ComObjectReference(owner) }
    }

    override fun hostOrNull(handle: WinRTDelegateHandle, target: Any?): WinRTInspectableComObject? =
        descriptor.lock.withLock { hostWhileLocked(handle, target) }

    private fun hostWhileLocked(handle: WinRTDelegateHandle, target: Any?): WinRTInspectableComObject? {
        var address = handle.compactPrimary
        if (address == 0L) {
            if (target == null) return null
            address = allocateForHandle(handle, target, firstNativeOwner = false)
            if (address == 0L) address = handle.compactPrimary
        }
        if (address == retiredCompactPrimary) return handle.observedCompactHost
        return compactHostOrNull(address, target)
    }

    override fun close(handle: WinRTDelegateHandle) = descriptor.lock.withLock {
        handle.closeCompactWhileLocked { primary -> retireHandleBaseline(primary, handle) }
    }

    override fun transferBaseline(handle: WinRTDelegateHandle, target: Any?) {
        descriptor.lock.withLock {
            try {
                // A cache can reacquire through its full host after the handoff.
                checkNotNull(hostWhileLocked(handle, target))
            } finally {
                val address = handle.retireCompactPrimary()
                if (address != 0L && address != retiredCompactPrimary) retireHandleBaseline(address, handle)
            }
        }
    }

    private fun retireHandleBaseline(primary: Long, handle: WinRTDelegateHandle) {
        handle.retireCompactCleanup()?.let(::disarmCompactDelegateBaselineRegistration)
        releaseCompactBaseline(primary, handle)
    }
}

private object CompactManagedOwnerTemplates { val lock = PlatformLock() }

@RetainNativeEntry @NoNativeInline
private fun prepareCompactManagedOwner(definition: WinRTCcwDefinition): CompactManagedOwnerTemplate =
    CompactManagedOwnerTemplates.lock.withLock {
        (definition.preparedCompactOwner as? CompactManagedOwnerTemplate)?.let { return@withLock it }
        val shape = WinRTInspectableComObject.cachedShape(definition)
        shape.queryInterfaceTableShape.shareNativeEntries()
        val descriptor = CompactManagedOwnerDescriptor(shape, definition.runtimeClassName)
        val config = PlatformAbi.allocateBytesOwned(shape.interfaceCount.toLong() * 2 * Long.SIZE_BYTES, 8)
        val reference = try { StableRef.create(descriptor) } catch (failure: Throwable) {
            config.close()
            throw failure
        }
        var address = 0L
        try {
            shape.recordDefinitions.forEachIndexed { index, entry ->
                val offset = index.toLong() * 2 * Long.SIZE_BYTES
                val prefix = if (entry.baseKind == WinRTComInterfaceBaseKind.IInspectable) 6 else 3
                config.writeInt64(offset, shape.vtablePointerValues[index])
                config.writeInt64(offset + 8, (prefix + entry.methods.size).toLong())
            }
            val weakSourceIndex = shape.interfaceIndex(IID.IWeakReferenceSource).let { index ->
                val method = shape.recordDefinitions.getOrNull(index)?.methods?.singleOrNull()
                if (method?.abiEntryPoint == managedWeakReferenceSourceEntryPoint) index else -1
            }
            address = kotlin_winrt_managed_owner_type_create(
                reference.asCPointer().rawValue.toLong(), shape.interfaceCount,
                shape.queryInterfaceTableShape.entryCount, config.pointer.value,
                shape.queryInterfaceTableShape.sharedEntriesPointer.value,
                shape.primaryInterfaceIndex.toLong() * managedComInterfaceObjectSizeBytes,
                staticCFunction(::promoteCompactManagedOwnerCallback).rawValue.toLong(),
                staticCFunction(::disposeCompactManagedOwnerDescriptor).rawValue.toLong(),
                weakSourceIndex, if (weakSourceIndex >= 0) WeakObjectAbi.vtable else 0L,
                staticCFunction(::createCompactOwnerWeakReference).rawValue.toLong(),
                staticCFunction(::retireCompactEvent).rawValue.toLong(),
            )
            if (address == 0L) throw OutOfMemoryError("Cannot allocate managed WinRT owner type.")
            CompactManagedOwnerTemplate(address, descriptor).also { definition.preparedCompactOwner = it }
        } catch (failure: Throwable) {
            if (address == 0L) reference.dispose() else kotlin_winrt_capture_type_release(address)
            throw failure
        } finally {
            config.close()
        }
    }

@GCUnsafeCall("kotlin_winrt_managed_owner_read_acquire")
private external fun readAcquireWord(counter: Long): Long

@GCUnsafeCall("kotlin_winrt_managed_owner_end_borrowed_call")
private external fun endCompactBorrowedCall(address: Long): Int

private class CompactInterfaceLayout(val low: Long, val high: Long, val inspectableOffset: Long)

private class NativeCompactManagedOwner(
    value: Any,
    primary: Long,
    private val descriptor: CompactManagedOwnerDescriptor,
    private val firstIndex: Int,
    firstLayout: CompactInterfaceLayout = descriptor.interfaces[firstIndex],
) : CompactCallOwner(value, RawAddress(primary + (firstIndex - descriptor.shape.primaryInterfaceIndex) * managedComInterfaceObjectSizeBytes)) {
    private val address get() = abi.value
    // Compare unboxed words without returning a managed Guid through a
    // Kotlin/Native reference result slot on every projected call.
    private val firstLow = firstLayout.low
    private val firstHigh = firstLayout.high
    override fun matchesFirstIid(iid: Guid) = iid.abiLowBits == firstLow && iid.abiHighBits == firstHigh

    override val inspectableAbi: RawAddress = descriptor.shape.inspectableInterfaceIndex.let { index ->
        if (index < 0) RawAddress.Null else RawAddress(address + firstLayout.inspectableOffset)
    }

    private fun interfacePointer(index: Int) = RawAddress(address + (index - firstIndex) * managedComInterfaceObjectSizeBytes)

    private val counterAddress = readNativeWord(address + managedComReferenceCounterSlot * Long.SIZE_BYTES)

    override fun isUnescapedBorrowBaseline(): Boolean =
        readAcquireWord(counterAddress) == managedComBorrowReadyBaseline

    override fun finishEscapedOrAdoptedCall(target: Any?) {
        if (endCompactBorrowedCall(address) != 0) {
            existingCompactManagedOwnerBinding(address)?.host?.endProjectedCallLease(target)
        }
    }

    override fun targetWasCollected(): Boolean =
        dereferenceExternalRCRefOrNull(nativeAddressBits(compactTargetHandle(address))) == null

    override fun pointerFor(interfaceId: Guid): RawAddress {
        val shape = descriptor.shape
        if (matchesFirstIid(interfaceId)) return abi
        val index = shape.interfaceIndex(interfaceId)
        return if (index < 0) RawAddress.Null else interfacePointer(index)
    }

    override fun tryAcquireOwnedAbi(iidLow: Long, iidHigh: Long, knownManagedValue: Any): RawAddress =
        if (iidLow == firstLow && iidHigh == firstHigh) acquireOwnedInterface(firstIndex, knownManagedValue)
        else acquireOtherOwnedInterface(iidLow, iidHigh, knownManagedValue)

    @RetainNativeEntry @NoNativeInline
    private fun acquireOtherOwnedInterface(low: Long, high: Long, target: Any): RawAddress =
        acquireOwnedInterface(descriptor.shape.interfaceIndexByAbiWords(low, high), target)

    private fun acquireOwnedInterface(index: Int, knownManagedValue: Any): RawAddress {
        if (index < 0) return RawAddress.Null
        return descriptor.lock.withLock {
            if (!baselineAlive) return RawAddress.Null
            retainCompactReference(address, knownManagedValue)
            interfacePointer(index)
        }
    }

    override fun tryAcquireOwnedAbi(interfaceId: Guid?, knownManagedValue: Any): RawAddress {
        val shape = descriptor.shape
        val index = if (interfaceId == null) shape.primaryInterfaceIndex else shape.interfaceIndex(interfaceId)
        return acquireOwnedInterface(index, knownManagedValue)
    }

    override fun tryCreateOwnedReference(interfaceId: Guid?, knownManagedValue: Any): ComObjectReference? {
        val pointer = tryAcquireOwnedAbi(interfaceId, knownManagedValue)
        if (pointer == RawAddress.Null) return null
        // The compact vtable owns this count even if a callback subsequently
        // materializes the full host. The wrapper can release through IUnknown.
        val owner = ComPtr.createForOwnedAbi(
            pointer.asRawComPtr(), interfaceId ?: descriptor.shape.primaryInterfaceId, descriptor.marshalingType,
        )
        return try {
            ComObjectReference(owner)
        } catch (failure: Throwable) {
            owner.close()
            throw failure
        }
    }

    override fun hostOrNull(): WinRTInspectableComObject? = descriptor.lock.withLock {
        if (!baselineAlive) return@withLock null
        compactHostOrNull(address, null)
    }

    override fun disconnectWeakSource() = kotlin_winrt_disconnect_managed_weak_source(address)

    override fun dropBaseline() = descriptor.lock.withLock {
        releaseCompactBaseline(address)
    }
}

// All three operations run under the type's lock. Adoption must preserve the
// distinction between an owned reference and a caller borrowing an existing root.
private fun retainCompactReference(address: Long, target: Any) {
    if (tryRetainManagedOwner(address) == 0) {
        val binding = existingCompactManagedOwnerBinding(address)
        if (binding != null) binding.host.retainReferenceForKnownManagedValue(target)
        else check(kotlin_winrt_managed_owner_acquire(address) != 0)
    }
    winRTKeepAlive(target)
}

private fun compactHostOrNull(address: Long, knownTarget: Any?): WinRTInspectableComObject? {
    existingCompactManagedOwnerBinding(address)?.let { return it.host }
    val target = knownTarget ?: dereferenceExternalRCRefOrNull(nativeAddressBits(kotlin_winrt_managed_owner_target(address))) ?: return null
    HResult(kotlin_winrt_managed_owner_promote(address)).requireSuccess("Adopt managed WinRT owner")
    winRTKeepAlive(target)
    return existingCompactManagedOwnerBinding(address)?.host
}

private fun releaseCompactBaseline(address: Long, handle: WinRTDelegateHandle? = null) {
    if (tryRetireRootedManagedOwner(address) != 0) return
    val binding = existingCompactManagedOwnerBinding(address)
    if (binding != null) {
        handle?.retainObservedHost(binding.host)
        binding.host.releaseInitialReference()
    } else kotlin_winrt_managed_owner_release_baseline(address)
}

// The outstanding managed baseline owns the record and its descriptor even
// after all external references disappear. Adoption takes the same type lock.
internal fun releaseCollectedDelegateBaseline(address: Long) {
    val descriptor = kotlin_winrt_capture_descriptor(address).toCPointer<COpaque>()!!
        .asStableRef<CompactManagedOwnerDescriptor>().get()
    descriptor.lock.withLock { releaseCompactBaseline(address) }
}

private fun disposeCompactManagedOwnerDescriptor(address: Long) {
    address.toCPointer<COpaque>()!!.asStableRef<CompactManagedOwnerDescriptor>().dispose()
}

internal actual fun compactEventHasOtherReferences(pointer: RawAddress): Boolean {
    val counter = readNativeWord(pointer.value + managedComReferenceCounterSlot * Long.SIZE_BYTES)
    while (true) {
        // A zero-to-zero comparison observes the aligned counter without taking the type lock.
        val state = compareExchangeManagedComReferenceCount(nativeAddressBits(counter), 0L, 0L)
        if (state == managedComRootTransitionCount) continue
        // The raw count includes the retired baseline and registration's temporary reference.
        if ((state and managedComReferenceCountMask) > 2L) return true
        // A tracker requires an adopted host. Only inspect an existing binding.
        return existingCompactManagedOwnerBinding(pointer.value)?.host?.hasEventReferences(ownsRegistrationReference = true) ?: false
    }
}

private fun existingCompactManagedOwnerBinding(address: Long): ManagedComInboundBinding? {
    val binding = compactBindingHandle(address)
    return if (binding == 0L) null else binding.toCPointer<COpaque>()!!
        .asStableRef<NativeManagedComHostMemory>().get().binding
}

private fun eventState(target: Any?): EventSourceState.Callback<*> =
    if (target is EventSourceState.Callback<*>) target
    else (target as EventHandlerEventSource.RawEventCallback<*>).eventState

// The last unadopted reference pins its callback through retirement. Adopted
// owners instead run the same cleanup from the full host on COM/tracker release.
private fun retireCompactEvent(targetHandle: Long) {
    try {
        eventState(dereferenceExternalRCRefOrNull(nativeAddressBits(targetHandle))).close()
    } catch (_: Throwable) {
        // IUnknown.Release has no failure result. Never unwind through native code.
    }
}

private fun promoteCompactManagedOwnerCallback(address: Long): Int = try {
    val descriptor = kotlin_winrt_capture_descriptor(address).toCPointer<COpaque>()!!
        .asStableRef<CompactManagedOwnerDescriptor>().get()
    var event: EventSourceState.Callback<*>? = null
    val installed = descriptor.lock.withLock {
        if (existingCompactManagedOwnerBinding(address) != null) return@withLock null
        // The native promoter owns an extra reference until after publication.
        val targetHandle = nativeAddressBits(kotlin_winrt_managed_owner_target(address))
        val target = checkNotNull(dereferenceExternalRCRefOrNull(targetHandle))
        val allocation = AdoptedCompactManagedOwnerMemory(kotlin_winrt_capture_base(address))
        try {
            val host = WinRTInspectableComObject.adoptCompactManagedOwner(
                descriptor.shape, descriptor.runtimeClassName, target,
                PlatformManagedComInboundWeakReference.borrowCompactTarget(targetHandle),
                kotlin_winrt_managed_owner_baseline_released(address) != 0, allocation,
            )
            if (kotlin_winrt_managed_owner_is_event(address) != 0) {
                val state = eventState(target)
                host.addCleanupAction(state.getWeakReferenceForCache())
                event = state
            }
            allocation.committed = true
            kotlin_winrt_managed_owner_publish(address, host.platformHandle.value)
            host
        } catch (failure: Throwable) {
            // Before commit, only the new descriptor/root belongs to this attempt.
            // The native block and the existing target handle remain untouched.
            allocation.close()
            throw failure
        }
    }
    // Handler equality under the event lock can reenter this descriptor. Publish
    // first and attach outside the descriptor lock, still under the native guard.
    if (installed != null) event?.adoptEventHost(installed)
    KnownHResults.S_OK.value
} catch (failure: Throwable) {
    winRTProjectionInboundFailure(failure)
}

@PublishedApi
internal fun compactManagedOwnerInboundBinding(address: Long): ManagedComInboundBinding? {
    // nativeOwnerInboundBinding already proved the compact layout.
    existingCompactManagedOwnerBinding(address)?.let { return it }
    HResult(kotlin_winrt_managed_owner_promote(address)).requireSuccess("Adopt managed WinRT owner")
    return existingCompactManagedOwnerBinding(address)
}

@PublishedApi
internal fun compactManagedOwnerTarget(address: Long): Any? {
    val handle = tryReadCompactManagedOwnerTarget(address)
    if (handle == 0L) return null
    return dereferenceExternalRCRefOrNull(nativeAddressBits(handle))
}

// A returned COM reference keeps the compact record and its target handle alive,
// including after adoption. Reading that identity needs no inbound dispatch host.
internal fun knownCompactManagedOwnerValue(address: Long): Any? =
    dereferenceExternalRCRefOrNull(nativeAddressBits(compactTargetHandle(address)))
        ?: compactManagedOwnerInboundBinding(address)?.get()

// Only reads native words. The caller owns a live COM reference through the
// callback; resolving the handle to a managed receiver stays in Kotlin.
// The receiver above is an owned compact record. This leaf only reads its handle.
@GCUnsafeCall("kotlin_winrt_managed_owner_target")
private external fun compactTargetHandle(address: Long): Long

// Reads the native record's published binding while the caller owns its lifetime.
@GCUnsafeCall("kotlin_winrt_capture_binding")
private external fun compactBindingHandle(address: Long): Long

@GCUnsafeCall("kotlin_winrt_try_managed_owner_target")
private external fun tryReadCompactManagedOwnerTarget(address: Long): Long

internal class AdoptedCompactManagedOwnerMemory(private val base: Long) : NativeManagedComHostMemory(
    (base - Long.SIZE_BYTES).toCPointer<COpaque>()!!, nativeAddressBits(base), 0,
) {
    var committed = false

    override fun close() {
        binding = null
        reference.dispose()
        // The block retires its target handle or drops its cache owner on the shared weak record.
        if (committed) kotlin_winrt_managed_owner_destroy_storage(base)
    }
}
