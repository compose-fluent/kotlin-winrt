package io.github.composefluent.winrt.runtime

import java.lang.foreign.Arena
import java.lang.foreign.ValueLayout.JAVA_LONG
import java.lang.ref.Cleaner
import java.lang.ref.WeakReference
import java.util.concurrent.ConcurrentHashMap
import kotlinx.atomicfu.atomic

internal actual val useCompactManagedCcwOwner: Boolean get() = JvmNativeBridge.isAvailable

private val rawEvents = ConcurrentHashMap<ComAbiValueKind, NativeCallbackHandle>()

internal actual fun platformRawEventEntryPoint(signature: ComMethodSignature): RawAddress {
    val kinds = signature.explicitParameterKinds
    if (signature.resultKind != ComAbiValueKind.Int32 || kinds.size != 2 ||
        kinds[0] != ComAbiValueKind.Pointer || kinds[1] is ComAbiValueKind.Struct
    ) return RawAddress.Null
    return rawEvents.computeIfAbsent(kinds[1]) {
        ComAbiInteropBridge.createRawWordComMethodCallback(signature) { self, sender, args, _, _, _, _ ->
            try {
                val target = winRTProjectionInboundManagedValue(self) as? WinRTRawDelegateCallback
                target?.invoke(sender, args, 0, 0, 0, 0, 0) ?: KnownHResults.E_POINTER.value
            } catch (failure: Throwable) {
                winRTProjectionInboundFailure(failure)
            }
        }
    }.pointer
}

internal actual fun createCompactManagedCcwOwner(
    value: Any,
    definition: WinRTCcwDefinition,
    firstInterfaceId: Guid?,
): CompactManagedCcwOwner? {
    val template = compactOwnerTemplate(definition) ?: return null
    val shape = template.descriptor.shape
    val firstIndex = if (firstInterfaceId == null || firstInterfaceId == shape.primaryInterfaceId) shape.primaryInterfaceIndex
        else shape.interfaceIndex(firstInterfaceId).let { if (it < 0) shape.primaryInterfaceIndex else it }
    val address = template.allocate(value, firstNativeOwner = false)
    return try {
        JvmCompactManagedOwner(address, template.descriptor, firstIndex)
    } catch (failure: Throwable) {
        releaseCompactBaseline(address)
        throw failure
    }
}

internal actual fun preparedCompactDelegateLayout(definition: WinRTCcwDefinition): PreparedCompactDelegateLayout? =
    compactOwnerTemplate(definition)

private fun compactOwnerTemplate(definition: WinRTCcwDefinition): CompactManagedOwnerTemplate? {
    if (!useCompactManagedCcwOwner || !definition.hasSharedInterfaceLayout || !definition.supportsWeakManagedValue || FeatureSwitches.traceCcw) return null
    return definition.preparedCompactOwner as? CompactManagedOwnerTemplate ?: prepareCompactManagedOwner(definition)
}

private val cleaner = Cleaner.create()

private class CompactManagedOwnerDescriptor(
    val shape: WinRTInspectableComObject.ManagedCcwShape,
    val runtimeClassName: String?,
) {
    val lock = PlatformLock()
    val marshalingType = if (shape.referencesAreAgile) WinRTObjectReferenceMarshalingType.Agile else WinRTObjectReferenceMarshalingType.Unknown
    val primaryOffset = shape.primaryInterfaceIndex * managedComInterfaceObjectSizeBytes
    val type = Arena.ofConfined().use { arena ->
        val query = shape.queryInterfaceTableShape
        query.shareNativeEntries()
        val vtables = arena.allocateFrom(JAVA_LONG, *shape.vtablePointerValues)
        JvmNativeBridge.compactType(shape.interfaceCount, vtables.address(), query.entryCount,
            query.sharedEntriesPointer.value, managedCompactFallbacks)
    }.also {
        if (it == 0L) throw OutOfMemoryError("Cannot prepare compact CCW")
        try {
            cleaner.register(this, DestroyType(it))
        } catch (failure: Throwable) {
            JvmNativeBridge.compactDestroy(it)
            throw failure
        }
    }

    private class DestroyType(val type: Long) : Runnable {
        override fun run() = JvmNativeBridge.compactDestroy(type)
    }

    fun allocate(target: Any, rooted: Boolean, transferred: Boolean, event: Boolean): Long {
        val slot = CompactHandles.take()
        try {
            slot.event = event
            slot.retired = transferred
            if (!transferred) slot.weak = WeakReference(target)
            if (rooted) slot.strong = target
            val base = JvmNativeBridge.compactAllocate(type, -slot.id.toLong(), if (rooted) 2L else 1L)
            if (base == 0L) throw OutOfMemoryError("Cannot allocate compact CCW")
            slot.base = base
            slot.descriptor = this // Publish the initialized slot before lending its address.
            return base + primaryOffset
        } catch (failure: Throwable) {
            CompactHandles.put(slot)
            throw failure
        }
    }
}

private val templateLock = Any()

private fun prepareCompactManagedOwner(definition: WinRTCcwDefinition): CompactManagedOwnerTemplate =
    synchronized(templateLock) {
        (definition.preparedCompactOwner as? CompactManagedOwnerTemplate) ?: run {
            val descriptor = CompactManagedOwnerDescriptor(WinRTInspectableComObject.cachedShape(definition), definition.runtimeClassName)
            CompactManagedOwnerTemplate(descriptor).also { definition.preparedCompactOwner = it }
        }
    }

private class CompactManagedOwnerTemplate(val descriptor: CompactManagedOwnerDescriptor) : PreparedCompactDelegateLayout {
    private val inspectableOffset = relativeInterfaceOffset(descriptor.shape.inspectableInterfaceIndex)

    private fun relativeInterfaceOffset(index: Int): Long =
        (index - descriptor.shape.primaryInterfaceIndex).toLong() * managedComInterfaceObjectSizeBytes

    fun allocate(value: Any, firstNativeOwner: Boolean): Long =
        descriptor.allocate(value, firstNativeOwner, transferred = false, event = false)

    private fun acquirePrimary(handle: WinRTDelegateHandle, target: Any): Long = descriptor.lock.withLock {
        when (val primary = handle.compactPrimary) {
            0L -> allocateForHandle(handle, target, firstNativeOwner = true)
            retiredCompactPrimary -> 0L
            else -> {
                retainCompactReference(primary, target)
                primary
            }
        }
    }

    private class Baseline(private val primary: Long) : Runnable {
        @Volatile var armed = true
        lateinit var registration: Cleaner.Cleanable
        override fun run() {
            if (armed) releaseCompactBaseline(primary)
        }
        fun cancel() {
            armed = false
            registration.clean()
        }
    }

    private fun allocateForHandle(handle: WinRTDelegateHandle, target: Any, firstNativeOwner: Boolean): Long {
        val primary = allocate(target, firstNativeOwner)
        try {
            val action = Baseline(primary)
            action.registration = cleaner.register(handle, action)
            if (handle.installCompactPrimary(primary)) {
                if (!handle.installCompactCleanup(action)) action.cancel()
                return primary
            }
            action.cancel()
        } catch (failure: Throwable) {
            discardUnpublished(primary, firstNativeOwner)
            throw failure
        }
        discardUnpublished(primary, firstNativeOwner)
        return 0L
    }

    private fun discardUnpublished(primary: Long, firstNativeOwner: Boolean) {
        if (firstNativeOwner) disposeComAbi(RawAddress(primary))
        releaseCompactBaseline(primary)
    }

    override fun tryCreatePrimaryReference(handle: WinRTDelegateHandle, target: Any): WinRTDelegateReference? {
        val primary = acquirePrimary(handle, target)
        if (primary == 0L) return null
        return WinRTDelegateReference.adoptPrimary(RawAddress(primary), handle.descriptor, descriptor.marshalingType)
    }

    private fun transferredPointer(target: Any, event: Int): RawAddress =
        RawAddress(descriptor.allocate(target, rooted = true, transferred = true, event = event != 0))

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
        (handle.retireCompactCleanup() as? Baseline)?.cancel()
        releaseCompactBaseline(primary, handle)
    }
}

private class JvmCompactManagedOwner(
    primary: Long,
    private val descriptor: CompactManagedOwnerDescriptor,
    private val firstIndex: Int,
) : WinRTProjectionMarshaler.PlatformOwned(
    RawAddress(primary + (firstIndex - descriptor.shape.primaryInterfaceIndex) * managedComInterfaceObjectSizeBytes),
), CompactManagedCcwOwner {
    // Every prepared interface record points to the same native count and allocation.
    // The selected interface and its first owned call share this Kotlin object.
    private val address: Long get() = abi.value

    private fun interfacePointer(index: Int) = RawAddress(address + (index - firstIndex) * managedComInterfaceObjectSizeBytes)

    private val firstLease = atomic(0)
    private var baselineAlive = true // descriptor lock

    // The registry owns this baseline until unlink, including after adoption.
    override fun targetWasCollected(): Boolean =
        compactSlot(address).value() == null

    // The immutable interface records already belong to the baseline. A retained
    // state may outlive its target, so verify that lifetime before lending one.
    override fun tryBorrowAbi(interfaceId: Guid): RawAddress {
        val index = descriptor.shape.interfaceIndex(interfaceId)
        if (index < 0) return RawAddress.Null
        return descriptor.lock.withLock {
            if (baselineAlive && !targetWasCollected()) interfacePointer(index) else RawAddress.Null
        }
    }

    override fun tryAcquireOwnedAbi(iidLow: Long, iidHigh: Long, knownManagedValue: Any): RawAddress =
        acquireOwnedInterface(descriptor.shape.interfaceIndexByAbiWords(iidLow, iidHigh), knownManagedValue)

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

    override fun tryCreateFirstMarshaler(interfaceId: Guid, knownManagedValue: Any): WinRTProjectionMarshaler? =
        descriptor.lock.withLock {
            if (!baselineAlive || firstLease.value != 0) return@withLock null
            val shape = descriptor.shape
            val index = if (shape.recordDefinitions[firstIndex].interfaceId == interfaceId) firstIndex
                else shape.interfaceIndex(interfaceId)
            if (index < 0) return@withLock null
            // A concurrent caller can request another IID first. Prepare its adapter
            // before acquiring native ownership, so allocation failure needs no rollback.
            val lease = if (index == firstIndex) this else WinRTProjectionMarshaler.owned(interfacePointer(index), this)
            retainCompactReference(address, knownManagedValue)
            firstLease.value = 1
            lease
        }

    override fun close() {
        if (firstLease.compareAndSet(1, 2)) disposeComAbi(RawAddress(address))
    }

    override fun hostOrNull(): WinRTInspectableComObject? = descriptor.lock.withLock {
        if (!baselineAlive) return@withLock null
        compactHostOrNull(address, null)
    }

    override fun releaseBaseline() = descriptor.lock.withLock {
        if (!baselineAlive) return@withLock
        baselineAlive = false
        releaseCompactBaseline(address)
    }
}

private fun eventState(target: Any?): EventSourceState.Callback<*> =
    if (target is EventSourceState.Callback<*>) target
    else (target as EventHandlerEventSource.RawEventCallback<*>).eventState

// Negative binding words distinguish compact IDs from canonical addresses.
// The live COM reference protects the slot across lock-free reads. Array
// growth copies stable slot objects, never a snapshot of their mutable roots.
private object CompactHandles {
    @Volatile private var slots = arrayOfNulls<CompactSlot>(64)
    private var free = 0
    private var next = 1
    var live = 0
        private set

    @Synchronized fun take(): CompactSlot {
        val slot = if (free != 0) {
            checkNotNull(slots[free]).also { free = it.next }
        } else {
            val id = next
            if (id == slots.size) slots = slots.copyOf(id * 2)
            CompactSlot(id).also {
                val array = slots
                array[id] = it
                slots = array
                next++
            }
        }
        live++
        return slot
    }

    operator fun get(word: Long): CompactSlot = checkNotNull(slots[(-word).toInt()])

    @Synchronized fun put(slot: CompactSlot) {
        slot.strong = null
        slot.weak = null
        slot.host = null
        slot.descriptor = null
        slot.base = 0
        slot.next = free
        free = slot.id
        live--
    }
}

internal val liveJvmCompactOwners: Int get() = synchronized(CompactHandles) { CompactHandles.live }

private class CompactSlot(val id: Int) {
    var next = 0
    var base = 0L
    @Volatile var descriptor: CompactManagedOwnerDescriptor? = null
    var retired = false
    var event = false
    @Volatile var host: WinRTInspectableComObject? = null
    @Volatile var strong: Any? = null
    @Volatile var weak: WeakReference<Any>? = null

    fun value(): Any? {
        host?.let { return it.get() }
        // Adoption publishes the host before dropping the transferred root.
        return strong ?: weak?.get() ?: host?.get()
    }

    val countOffset get() = descriptor!!.shape.interfaceObjectMemorySizeBytes
    fun count(): Long = countHandle.getVolatile(WinRTJvmFfmDowncallHandles.ALL_MEMORY, base + countOffset) as Long
    fun change(previous: Long, next: Long): Boolean =
        countHandle.compareAndSet(WinRTJvmFfmDowncallHandles.ALL_MEMORY, base + countOffset, previous, next)

    fun recycle() {
        val owner = descriptor!!
        JvmNativeBridge.compactRecycle(owner.type, base)
        winRTKeepAlive(owner)
        CompactHandles.put(this)
    }
}

private val countHandle = JAVA_LONG.varHandle()

private fun compactSlot(address: Long) =
    CompactHandles[PlatformAbi.readPointerAt(RawAddress(address), managedComInboundBindingSlot).value]

internal fun compactValue(word: Long): Any? = CompactHandles[word].value()

internal fun forgetAdoptedCompactOwner(word: Long) {
    CompactHandles.put(CompactHandles[word])
}

// The descriptor lock protects root transitions, adoption and baseline
// retirement. Ordinary C increments/decrements still race the CAS above 1.
private fun retainCompactReference(address: Long, target: Any) {
    val slot = compactSlot(address)
    slot.host?.let { return it.retainReferenceForKnownManagedValue(target) }
    check(slot.retain(target) != 0)
}

private fun CompactSlot.retain(target: Any): Int {
    while (true) {
        val count = count()
        if (count !in 1L until Int.MAX_VALUE.toLong()) return 0
        if (count == 1L) strong = target
        if (change(count, count + 1)) return count.toInt()
    }
}

private fun releaseCompactBaseline(address: Long, handle: WinRTDelegateHandle? = null) {
    val slot = compactSlot(address)
    val owner = slot.descriptor!!
    owner.lock.withLock {
        val host = slot.host
        if (host != null) {
            handle?.retainObservedHost(host)
            host.releaseInitialReference()
        } else {
            slot.retired = true
            if (slot.change(1, 0)) slot.recycle()
        }
    }
}

// An ABI caller may AddRef a borrowed registration before any external
// reference exists. Pin it without constructing a host for this transition.
internal fun addJvmCompact(address: Long): Int {
    val slot = compactSlot(address)
    val owner = slot.descriptor!!
    return owner.lock.withLock {
        slot.host?.let { return@withLock it.addBorrowedReference() }
        val target = slot.value() ?: return@withLock 0
        slot.retain(target)
    }
}

// Release can reenter the event source. Never hold the descriptor lock while
// retiring a callback or running an adopted host's cleanup actions.
internal fun releaseJvmCompact(address: Long): Int {
    val slot = compactSlot(address)
    val owner = slot.descriptor!!
    val host = owner.lock.withLock {
        slot.host?.let { return@withLock it }
        while (true) {
            val count = slot.count()
            check(count > 0)
            val last = count == 1L || (count == 2L && slot.retired)
            if (!slot.change(count, if (last) 0 else count - 1)) continue
            if (last) break
            if (count == 2L) slot.strong = null
            return count.toInt() - 2
        }
        null
    }
    if (host != null) return host.releaseReference()
    try {
        if (slot.event) eventState(slot.strong).close()
    } finally {
        slot.recycle()
    }
    return 0
}

internal fun compactHostOrNull(address: Long, knownTarget: Any?): WinRTInspectableComObject? {
    val slot = compactSlot(address)
    slot.host?.let { return it }
    val owner = slot.descriptor!!
    var event: EventSourceState.Callback<*>? = null
    val host = owner.lock.withLock {
        slot.host?.let { return it }
        val target = knownTarget ?: slot.value() ?: return null
        val storage = OwnedNativeAllocation(RawAddress(slot.base).asMemorySegment(), slot.base)
        val adopted = WinRTInspectableComObject.adoptCompactManagedOwner(
            owner.shape, owner.runtimeClassName, target, PlatformManagedComInboundWeakReference(target),
            slot.retired, storage,
        )
        if (slot.count() == 1L) adopted.setRecycledDelegateTarget(null)
        if (slot.event) {
            event = eventState(target)
            adopted.addCleanupAction(event!!.getWeakReferenceForCache())
        }
        slot.host = adopted
        slot.strong = null
        adopted
    }
    event?.adoptEventHost(host)
    return host
}

internal actual fun compactEventHasOtherReferences(pointer: RawAddress): Boolean {
    val slot = compactSlot(pointer.value)
    return slot.host?.hasEventReferences(ownsRegistrationReference = true) ?: (slot.count() > 2L)
}
