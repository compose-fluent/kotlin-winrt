package io.github.composefluent.winrt.runtime

import kotlinx.atomicfu.atomic
import java.lang.foreign.Arena
import java.lang.foreign.ValueLayout.JAVA_LONG
import java.lang.ref.Cleaner
import java.lang.ref.WeakReference
import java.util.concurrent.ConcurrentHashMap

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
): CompactCallOwner? {
    val template = compactOwnerTemplate(definition) ?: return null
    val shape = template.descriptor.shape
    val firstIndex = if (firstInterfaceId == null || firstInterfaceId == shape.primaryInterfaceId) shape.primaryInterfaceIndex
        else shape.interfaceIndex(firstInterfaceId).let { if (it < 0) shape.primaryInterfaceIndex else it }
    val address = template.descriptor.allocate(value, rooted = false, transferred = false, event = false, borrowReady = true)
    return try {
        JvmCompactManagedOwner(value, address, template.descriptor, template.descriptor.interfaces[firstIndex])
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

// Shared by every instance of the same prepared COM layout.
private class CompactInterfaceLayout(val index: Int, shape: WinRTInspectableComObject.ManagedCcwShape) {
    val iid = shape.recordDefinitions[index].interfaceId
    val offset = (index - shape.primaryInterfaceIndex) * managedComInterfaceObjectSizeBytes
    val inspectableOffset = (shape.inspectableInterfaceIndex - index) * managedComInterfaceObjectSizeBytes
}

private class CompactManagedOwnerDescriptor(
    val shape: WinRTInspectableComObject.ManagedCcwShape,
    val runtimeClassName: String?,
) {
    val lock = PlatformLock()
    val marshalingType = if (shape.referencesAreAgile) WinRTObjectReferenceMarshalingType.Agile else WinRTObjectReferenceMarshalingType.Unknown
    val interfaces = Array(shape.interfaceCount) { CompactInterfaceLayout(it, shape) }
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

    fun allocate(target: Any, rooted: Boolean, transferred: Boolean, event: Boolean, borrowReady: Boolean = false): Long {
        val slot = CompactHandles.take()
        try {
            slot.event = event
            slot.retired = transferred
            if (!transferred && !borrowReady) slot.weak = WeakReference(target)
            if (rooted) slot.strong = target
            slot.borrowReady = borrowReady
            val initial = if (rooted) 2L else if (borrowReady) managedComBorrowReadyBaseline else 1L
            val base = JvmNativeBridge.compactAllocate(type, -slot.id.toLong(), initial)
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
    value: Any,
    primary: Long,
    private val descriptor: CompactManagedOwnerDescriptor,
    private val first: CompactInterfaceLayout,
) : CompactCallOwner(value, RawAddress(primary + first.offset)) {
    private val address get() = abi.value
    override fun matchesFirstIid(iid: Guid) = first.iid == iid
    override val inspectableAbi get() =
        if (descriptor.shape.inspectableInterfaceIndex < 0) RawAddress.Null else RawAddress(address + first.inspectableOffset)

    private fun interfacePointer(index: Int) = RawAddress(address + (index - first.index) * managedComInterfaceObjectSizeBytes)

    private val slot = compactSlot(address).also { it.weak = this }

    override fun isUnescapedBorrowBaseline(): Boolean = slot.count() == managedComBorrowReadyBaseline

    override fun finishEscapedOrAdoptedCall(target: Any?) {
        val host = slot.host ?: synchronized(slot) {
            slot.changingRoot {
                slot.host ?: run {
                    slot.pinEscapedReferences(target)
                    return
                }
            }
        }
        host.endProjectedCallLease(target)
    }

    override fun targetWasCollected(): Boolean = slot.value() == null

    override fun pointerFor(interfaceId: Guid): RawAddress {
        val shape = descriptor.shape
        if (matchesFirstIid(interfaceId)) return abi
        val index = shape.interfaceIndex(interfaceId)
        return if (index < 0) RawAddress.Null else interfacePointer(index)
    }

    override fun tryAcquireOwnedAbi(iidLow: Long, iidHigh: Long, knownManagedValue: Any): RawAddress =
        acquireOwnedInterface(
            if (iidLow == first.iid.abiLowBits && iidHigh == first.iid.abiHighBits) first.index
            else descriptor.shape.interfaceIndexByAbiWords(iidLow, iidHigh),
            knownManagedValue,
        )

    private fun acquireOwnedInterface(index: Int, knownManagedValue: Any): RawAddress {
        if (index < 0) return RawAddress.Null
        return synchronized(slot) {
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

    override fun hostOrNull(): WinRTInspectableComObject? = synchronized(slot) {
        if (!baselineAlive) return@synchronized null
        compactHostOrNull(address, null)
    }

    override fun dropBaseline() = releaseCompactBaseline(address)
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
        slot.borrowReady = false
        slot.observer?.close()
        slot.observer = null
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
    private val transition = atomic(false)

    inline fun <T> changingRoot(block: () -> T): T {
        while (!transition.compareAndSet(false, true)) Thread.onSpinWait()
        try {
            return block()
        } finally {
            transition.value = false
        }
    }

    var next = 0
    var base = 0L
    @Volatile var descriptor: CompactManagedOwnerDescriptor? = null
    @Volatile var borrowReady = false

    // Ordinary call owners have no delegate handle. Their own stable slot
    // serializes adoption and retirement without blocking unrelated objects
    // of the same type. Delegate handles still share the template lock.
    inline fun <T> withOwnerLock(block: () -> T): T =
        if (borrowReady) synchronized(this, block) else descriptor!!.lock.withLock(block)

    var retired = false
    var event = false
    var observer: JvmWeakReferenceSlot? = null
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

internal fun getCompactWeakReference(receiver: Long, out: Long): Int {
    val slot = compactSlot(receiver)
    // Event registrations need the adopted host itself as their weak target.
    val target = if (slot.event) compactHostOrNull(receiver, null) else slot.value()
    if (target == null) return KnownHResults.E_POINTER.value
    val cached = slot.withOwnerLock {
        val observer = slot.observer ?: JvmWeakReferenceSlot(target).also {
            slot.observer = it
            JvmNativeBridge.weakPublish.invokeExact(receiver, it.pointer.value)
        }
        observer.tryAcquire()
    }
    val owned = if (cached != RawAddress.Null) cached else CompactWeakHandles.create(target, cached = false)
    PlatformAbi.writePointer(RawAddress(out), owned)
    return KnownHResults.S_OK.value
}

internal fun compactValue(word: Long): Any? = CompactHandles[word].value()

internal fun forgetAdoptedCompactOwner(word: Long) {
    CompactHandles.put(CompactHandles[word])
}

// The owner lock protects root transitions, adoption and baseline
// retirement. Ordinary C increments/decrements still race the CAS above 1.
private fun retainCompactReference(address: Long, target: Any) {
    val slot = compactSlot(address)
    slot.host?.let { return it.retainReferenceForKnownManagedValue(target) }
    slot.changingRoot { check(slot.retain(target) != 0) }
}

// The owner lock excludes adoption and other root changes. Bridge CAS
// operations can still change the borrowed count, including back to baseline.
private fun CompactSlot.pinEscapedReferences(target: Any?) {
    while (true) {
        val current = count()
        val count = current and managedComReferenceCountMask
        if (current and managedComBorrowReadyReferenceFlag == 0L || count <= 1L) return
        strong = target ?: value() ?: error("Escaped compact reference lost its target")
        if (change(current, count)) return
        strong = null
    }
}

private fun CompactSlot.retain(target: Any): Int {
    while (true) {
        val current = count()
        val count = current and managedComReferenceCountMask
        if (count !in 1L until Int.MAX_VALUE.toLong()) return 0
        val pin = count == 1L || current and managedComBorrowReadyReferenceFlag != 0L
        if (pin) strong = target
        if (change(current, count + 1)) return count.toInt()
        if (pin) strong = null
    }
}

private fun releaseCompactBaseline(address: Long, handle: WinRTDelegateHandle? = null) {
    val slot = compactSlot(address)
    slot.withOwnerLock {
        val host = slot.host
        if (host != null) {
            handle?.retainObservedHost(host)
            host.releaseInitialReference()
        } else {
            slot.retired = true
            if (slot.change(1, 0) || (slot.borrowReady && slot.change(managedComBorrowReadyBaseline, 0))) {
                slot.recycle()
            } else if (slot.borrowReady) {
                // A raw borrower may have taken a copy outside a scoped call.
                slot.changingRoot { slot.pinEscapedReferences(null) }
                if (slot.change(managedComBorrowReadyBaseline, 0)) slot.recycle()
            }
        }
    }
}

// An ABI caller may AddRef a borrowed registration before any external
// reference exists. Pin it without constructing a host for this transition.
internal fun addJvmCompact(address: Long): Int {
    val slot = compactSlot(address)
    return slot.withOwnerLock {
        slot.host?.let { return@withOwnerLock it.addBorrowedReference() }
        val target = slot.value() ?: return@withOwnerLock 0
        slot.changingRoot { slot.retain(target) }
    }
}

// Release can reenter the event source. Never hold the owner lock while
// retiring a callback or running an adopted host's cleanup actions.
internal fun releaseJvmCompact(address: Long): Int {
    val slot = compactSlot(address)
    val host = slot.withOwnerLock {
        slot.host?.let { return@withOwnerLock it }
        slot.changingRoot {
            while (true) {
                val current = slot.count()
                val count = current and managedComReferenceCountMask
                check(count > 0)
                val last = count == 1L || (count == 2L && slot.retired)
                val next = when {
                    last -> 0L
                    count == 2L && slot.borrowReady -> managedComBorrowReadyBaseline
                    else -> current - 1
                }
                if (!slot.change(current, next)) continue
                if (last) break
                if (count == 2L) slot.strong = null
                return count.toInt() - 2
            }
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
    val host = slot.withOwnerLock {
        slot.host?.let { return it }
        val target = knownTarget ?: slot.value() ?: return null
        val storage = OwnedNativeAllocation(RawAddress(slot.base).asMemorySegment(), slot.base)
        val adopted = WinRTInspectableComObject.adoptCompactManagedOwner(
            owner.shape, owner.runtimeClassName, target, PlatformManagedComInboundWeakReference(target),
            slot.retired, storage,
        )
        if (slot.event) {
            event = eventState(target)
            adopted.addCleanupAction(event!!.getWeakReferenceForCache())
        }
        slot.changingRoot {
            while (true) {
                val current = slot.count()
                val count = current and managedComReferenceCountMask
                if (count == 1L) {
                    adopted.setRecycledDelegateTarget(null)
                    break
                }
                if (current and managedComBorrowReadyReferenceFlag == 0L || slot.change(current, count)) break
            }
            slot.host = adopted
            slot.strong = null
            slot.weak = null
        }
        adopted
    }
    event?.adoptEventHost(host)
    return host
}

internal actual fun compactEventHasOtherReferences(pointer: RawAddress): Boolean {
    val slot = compactSlot(pointer.value)
    return slot.host?.hasEventReferences(ownsRegistrationReference = true) ?: ((slot.count() and managedComReferenceCountMask) > 2L)
}
