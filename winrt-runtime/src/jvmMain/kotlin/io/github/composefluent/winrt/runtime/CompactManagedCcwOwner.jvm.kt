package io.github.composefluent.winrt.runtime

import java.lang.invoke.MethodHandles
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
    val descriptor = template.descriptor
    val shape = descriptor.shape
    val primary = shape.primaryInterfaceId
    val firstIndex = if (firstInterfaceId == null ||
        firstInterfaceId.abiLowBits == primary.abiLowBits && firstInterfaceId.abiHighBits == primary.abiHighBits
    ) shape.primaryInterfaceIndex else shape.interfaceIndex(firstInterfaceId).let { if (it < 0) shape.primaryInterfaceIndex else it }
    val id = CompactHandles.reserveManagedId()
    val base = try {
        JvmNativeBridge.compactAllocate(descriptor.type, -id.toLong(), managedComBorrowReadyBaseline)
    } catch (failure: Throwable) {
        CompactHandles.releaseUnusedManagedId(id)
        throw failure
    }
    if (base == 0L) {
        CompactHandles.releaseUnusedManagedId(id)
        throw OutOfMemoryError("Cannot allocate compact CCW")
    }
    val owner = try {
        JvmCompactManagedOwner(value, base + descriptor.primaryOffset, descriptor.interfaces[firstIndex], id)
    } catch (failure: Throwable) {
        JvmNativeBridge.compactRecycle(descriptor.type, base)
        winRTKeepAlive(descriptor)
        CompactHandles.releaseUnusedManagedId(id)
        throw failure
    }
    CompactHandles.publishManaged(id, owner)
    return owner
}

internal actual fun preparedCompactDelegateLayout(definition: WinRTCcwDefinition): PreparedCompactDelegateLayout? =
    compactOwnerTemplate(definition)

private fun compactOwnerTemplate(definition: WinRTCcwDefinition): CompactManagedOwnerTemplate? {
    if (!useCompactManagedCcwOwner || !definition.hasSharedInterfaceLayout || !definition.supportsWeakManagedValue || FeatureSwitches.traceCcw) return null
    return definition.preparedCompactOwner as? CompactManagedOwnerTemplate ?: prepareCompactManagedOwner(definition)
}

private val cleaner = Cleaner.create()

// Shared by every instance of the same prepared COM layout.
private class CompactInterfaceLayout(val index: Int, val descriptor: CompactManagedOwnerDescriptor) {
    private val shape get() = descriptor.shape
    val iid = shape.recordDefinitions[index].interfaceId
    val offset = (index - shape.primaryInterfaceIndex) * managedComInterfaceObjectSizeBytes
    val baseOffset = index.toLong() * managedComInterfaceObjectSizeBytes
    val inspectableOffset = (shape.inspectableInterfaceIndex - index) * managedComInterfaceObjectSizeBytes
}

private class CompactManagedOwnerDescriptor(
    val shape: WinRTInspectableComObject.ManagedCcwShape,
    val runtimeClassName: String?,
) {
    val lock = PlatformLock()
    val marshalingType = if (shape.referencesAreAgile) WinRTObjectReferenceMarshalingType.Agile else WinRTObjectReferenceMarshalingType.Unknown
    val interfaces = Array(shape.interfaceCount) { CompactInterfaceLayout(it, this) }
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
        val slot = CompactHandles.takeDelegateSlot()
        try {
            slot.event = event
            slot.retired = transferred
            if (!transferred) slot.weak = WeakReference(target)
            if (rooted) slot.strong = target
            val initial = if (rooted) 2L else 1L
            val base = JvmNativeBridge.compactAllocate(type, -slot.id.toLong(), initial)
            if (base == 0L) throw OutOfMemoryError("Cannot allocate compact CCW")
            slot.base = base
            slot.descriptor = this // Publish the initialized slot before lending its address.
            return base + primaryOffset
        } catch (failure: Throwable) {
            CompactHandles.putDelegateSlot(slot)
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

private val ownerRootTransition = MethodHandles.lookup().findVarHandle(
    JvmCompactManagedOwner::class.java, "transition", Boolean::class.javaPrimitiveType,
)

private class JvmCompactManagedOwner(
    value: Any,
    primary: Long,
    private val first: CompactInterfaceLayout,
    override val id: Int,
) : CompactCallOwner(value, RawAddress(primary + first.offset)), CompactOwnerSlot {
    override val descriptor get() = first.descriptor
    override val base get() = abi.value - first.baseOffset
    override val borrowReady get() = true
    override val event get() = false
    @JvmField @Volatile var transition = false
    override var retired = false
    @Volatile override var host: WinRTInspectableComObject? = null
    @Volatile override var strong: Any? = null

    private val address get() = abi.value
    override fun matchesFirstIid(iid: Guid) = first.iid == iid
    override val inspectableAbi get() =
        if (descriptor.shape.inspectableInterfaceIndex < 0) RawAddress.Null else RawAddress(address + first.inspectableOffset)

    private fun interfacePointer(index: Int) = RawAddress(address + (index - first.index) * managedComInterfaceObjectSizeBytes)

    override fun enterRootTransition() {
        while (!ownerRootTransition.compareAndSet(this, false, true)) Thread.onSpinWait()
    }

    override fun exitRootTransition() {
        transition = false
    }

    override fun readObserver(): JvmWeakReferenceSlot? = readCompactObserver() as? JvmWeakReferenceSlot
    override fun writeObserver(value: JvmWeakReferenceSlot?) = writeCompactObserver(value)
    override fun clearWeak() = Unit

    override fun value(): Any? {
        host?.let { return it.get() }
        // Adoption publishes the host before dropping the transferred root.
        return strong ?: get() ?: host?.get()
    }

    override fun recycle() {
        val owner = descriptor
        val nativeBase = base
        strong = null
        readObserver()?.close()
        writeObserver(null)
        host = null
        JvmNativeBridge.compactRecycle(owner.type, nativeBase)
        winRTKeepAlive(owner)
        CompactHandles.releaseManagedId(id)
    }

    override fun forgetAdopted() {
        strong = null
        readObserver()?.close()
        writeObserver(null)
        host = null
        CompactHandles.releaseManagedId(id)
    }

    override fun isUnescapedBorrowBaseline(): Boolean = count() == managedComBorrowReadyBaseline

    override fun finishEscapedOrAdoptedCall(target: Any?) {
        val adopted = host ?: synchronized(this) {
            changingRoot {
                host ?: run {
                    pinEscapedReferences(target)
                    return
                }
            }
        }
        adopted.endProjectedCallLease(target)
    }

    override fun targetWasCollected(): Boolean = value() == null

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
        return synchronized(this) {
            if (!baselineAlive) return RawAddress.Null
            retainSlotReference(this, knownManagedValue)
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

    override fun hostOrNull(): WinRTInspectableComObject? = synchronized(this) {
        if (!baselineAlive) return@synchronized null
        compactHostOrNull(this, null)
    }

    override fun dropBaseline() = releaseCompactSlotBaseline(this, null)
}

private fun eventState(target: Any?): EventSourceState.Callback<*> =
    if (target is EventSourceState.Callback<*>) target
    else (target as EventHandlerEventSource.RawEventCallback<*>).eventState

// Negative binding words distinguish compact IDs from canonical addresses.
// The live COM reference protects the slot across lock-free reads. Managed
// owners embed their slot directly; delegate/event handles pool CompactSlot.
private object CompactHandles {
    @Volatile private var slots = arrayOfNulls<CompactOwnerSlot>(64)
    private var freeManagedIds = IntArray(32)
    private var freeManagedCount = 0
    private var freeDelegateHead = 0
    private var next = 1
    var live = 0
        private set

    private fun allocateSlotIndex(): Int {
        val id = next
        if (id == slots.size) slots = slots.copyOf(id * 2)
        next = id + 1
        return id
    }

    private fun pushFreeManagedId(id: Int) {
        if (freeManagedCount == freeManagedIds.size) freeManagedIds = freeManagedIds.copyOf(freeManagedCount * 2)
        freeManagedIds[freeManagedCount++] = id
    }

    @Synchronized fun reserveManagedId(): Int {
        if (freeManagedCount > 0) return freeManagedIds[--freeManagedCount]
        if (freeDelegateHead != 0) {
            val id = freeDelegateHead
            val idle = slots[id] as CompactSlot
            freeDelegateHead = idle.base.toInt()
            slots[id] = null
            return id
        }
        return allocateSlotIndex()
    }

    @Synchronized fun publishManaged(id: Int, owner: JvmCompactManagedOwner) {
        val array = slots
        array[id] = owner
        slots = array
        live++
    }

    @Synchronized fun releaseUnusedManagedId(id: Int) {
        pushFreeManagedId(id)
    }

    @Synchronized fun releaseManagedId(id: Int) {
        slots[id] = null
        pushFreeManagedId(id)
        live--
    }

    @Synchronized fun takeDelegateSlot(): CompactSlot {
        val slot = if (freeDelegateHead != 0) {
            val existing = slots[freeDelegateHead] as CompactSlot
            freeDelegateHead = existing.base.toInt()
            existing
        } else {
            val id = if (freeManagedCount > 0) freeManagedIds[--freeManagedCount] else allocateSlotIndex()
            CompactSlot(id).also {
                val array = slots
                array[id] = it
                slots = array
            }
        }
        live++
        return slot
    }

    operator fun get(word: Long): CompactOwnerSlot = checkNotNull(slots[(-word).toInt()])

    @Synchronized fun putDelegateSlot(slot: CompactSlot) {
        slot.strong = null
        slot.observer?.close()
        slot.observer = null
        slot.weak = null
        slot.host = null
        slot.descriptor = null
        // A free delegate slot owns no native storage. Reuse its address word as
        // the free-list link until allocate installs the next record.
        slot.base = freeDelegateHead.toLong()
        freeDelegateHead = slot.id
        live--
    }
}

internal val liveJvmCompactOwners: Int get() = synchronized(CompactHandles) { CompactHandles.live }

private sealed interface CompactOwnerSlot {
    val id: Int
    val base: Long
    val descriptor: CompactManagedOwnerDescriptor?
    val borrowReady: Boolean
    val event: Boolean
    var retired: Boolean
    var host: WinRTInspectableComObject?
    var strong: Any?

    fun enterRootTransition()
    fun exitRootTransition()
    fun readObserver(): JvmWeakReferenceSlot?
    fun writeObserver(value: JvmWeakReferenceSlot?)
    fun clearWeak()
    fun value(): Any?
    fun recycle()
    fun forgetAdopted()

    val countOffset get() = descriptor!!.shape.interfaceObjectMemorySizeBytes
    fun count(): Long = countHandle.getVolatile(WinRTJvmFfmDowncallHandles.ALL_MEMORY, base + countOffset) as Long
    fun change(previous: Long, next: Long): Boolean =
        countHandle.compareAndSet(WinRTJvmFfmDowncallHandles.ALL_MEMORY, base + countOffset, previous, next)
}

private inline fun <T> CompactOwnerSlot.changingRoot(block: () -> T): T {
    enterRootTransition()
    try {
        return block()
    } finally {
        exitRootTransition()
    }
}

// Ordinary call owners have no delegate handle. Their own stable owner
// serializes adoption and retirement without blocking unrelated objects
// of the same type. Delegate handles still share the template lock.
private inline fun <T> CompactOwnerSlot.withOwnerLock(block: () -> T): T =
    if (borrowReady) synchronized(this, block) else descriptor!!.lock.withLock(block)

private val rootTransition = MethodHandles.lookup().findVarHandle(
    CompactSlot::class.java, "transition", Boolean::class.javaPrimitiveType,
)

private class CompactSlot(override val id: Int) : CompactOwnerSlot {
    @JvmField @Volatile var transition = false
    override var base = 0L
    @Volatile override var descriptor: CompactManagedOwnerDescriptor? = null
    override val borrowReady get() = false
    override var retired = false
    override var event = false
    var observer: JvmWeakReferenceSlot? = null
    @Volatile override var host: WinRTInspectableComObject? = null
    @Volatile override var strong: Any? = null
    @Volatile var weak: WeakReference<Any>? = null

    override fun enterRootTransition() {
        while (!rootTransition.compareAndSet(this, false, true)) Thread.onSpinWait()
    }

    override fun exitRootTransition() {
        transition = false
    }

    override fun readObserver(): JvmWeakReferenceSlot? = observer
    override fun writeObserver(value: JvmWeakReferenceSlot?) { observer = value }
    override fun clearWeak() { weak = null }

    override fun value(): Any? {
        host?.let { return it.get() }
        // Adoption publishes the host before dropping the transferred root.
        return strong ?: weak?.get() ?: host?.get()
    }

    override fun recycle() {
        val owner = descriptor!!
        JvmNativeBridge.compactRecycle(owner.type, base)
        winRTKeepAlive(owner)
        CompactHandles.putDelegateSlot(this)
    }

    override fun forgetAdopted() = CompactHandles.putDelegateSlot(this)
}

private val countHandle = JAVA_LONG.varHandle()

private fun compactSlot(address: Long): CompactOwnerSlot =
    CompactHandles[PlatformAbi.readPointerAt(RawAddress(address), managedComInboundBindingSlot).value]

internal fun getCompactWeakReference(receiver: Long, out: Long): Int {
    val slot = compactSlot(receiver)
    // Event registrations need the adopted host itself as their weak target.
    val target = if (slot.event) compactHostOrNull(slot, null) else slot.value()
    if (target == null) return KnownHResults.E_POINTER.value
    val cached = slot.withOwnerLock {
        val observer = slot.readObserver() ?: JvmWeakReferenceSlot(target).also {
            slot.writeObserver(it)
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
    CompactHandles[word].forgetAdopted()
}

// The owner lock protects root transitions, adoption and baseline
// retirement. Ordinary C increments/decrements still race the CAS above 1.
private fun retainCompactReference(address: Long, target: Any) =
    retainSlotReference(compactSlot(address), target)

private fun retainSlotReference(slot: CompactOwnerSlot, target: Any) {
    slot.host?.let { return it.retainReferenceForKnownManagedValue(target) }
    slot.changingRoot { check(slot.retain(target) != 0) }
}

// The owner lock excludes adoption and other root changes. Bridge CAS
// operations can still change the borrowed count, including back to baseline.
private fun CompactOwnerSlot.pinEscapedReferences(target: Any?) {
    while (true) {
        val current = count()
        val count = current and managedComReferenceCountMask
        if (current and managedComBorrowReadyReferenceFlag == 0L || count <= 1L) return
        strong = target ?: value() ?: error("Escaped compact reference lost its target")
        if (change(current, count)) return
        strong = null
    }
}

private fun CompactOwnerSlot.retain(target: Any): Int {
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

private fun releaseCompactBaseline(address: Long, handle: WinRTDelegateHandle? = null) =
    releaseCompactSlotBaseline(compactSlot(address), handle)

private fun releaseCompactSlotBaseline(slot: CompactOwnerSlot, handle: WinRTDelegateHandle?) {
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

internal fun compactHostOrNull(address: Long, knownTarget: Any?): WinRTInspectableComObject? =
    compactHostOrNull(compactSlot(address), knownTarget)

private fun compactHostOrNull(slot: CompactOwnerSlot, knownTarget: Any?): WinRTInspectableComObject? {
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
            slot.clearWeak()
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
