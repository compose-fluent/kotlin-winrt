package io.github.composefluent.winrt.runtime

import kotlin.concurrent.atomics.AtomicInt
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlinx.atomicfu.atomic

class WinRTInspectableMethodDefinition private constructor(
    val signature: ComMethodSignature,
    internal val handler: (Any?, List<Any?>) -> Int,
    internal val readsHostManagedValue: Boolean,
    internal val hostHandler: ((WinRTInspectableComObject, Any?, List<Any?>) -> Int)?,
) {
    internal var abiEntryPoint: RawAddress? = null
        private set

    // The shared vtable consumes the receiver. Word zero is the first explicit ABI argument.
    internal var rawWordHandler: ComRawWordCallback? = null
        private set

    internal var managedRawWordHandler: ManagedComRawWordCallback? = null
        private set

    constructor(
        signature: ComMethodSignature,
        handler: (List<Any?>) -> Int,
    ) : this(
        signature = signature,
        handler = { _, rawArguments -> handler(rawArguments) },
        readsHostManagedValue = false,
        hostHandler = null,
    )

    constructor(
        signature: ComMethodSignature,
        managedHandler: (Any?, List<Any?>) -> Int,
    ) : this(
        signature = signature,
        handler = managedHandler,
        readsHostManagedValue = true,
        hostHandler = null,
    )

    // Struct arguments and signatures wider than the raw thunk still use
    // the boxed entry. Both dispatch to this particular host's managed value.
    internal constructor(
        signature: ComMethodSignature,
        managedRawWordHandler: ManagedComRawWordCallback?,
        managedHandler: (Any?, List<Any?>) -> Int,
    ) : this(signature, managedHandler) {
        this.managedRawWordHandler = managedRawWordHandler
    }

    /**
     * Defines a shape-stable method whose behavior is resolved from the current CCW host.
     *
     * This is the managed equivalent of CsWinRT's type-level vtable entry: the method object can
     * be shared by every instance of one closed shape without capturing an older callback/value.
     */
    internal constructor(
        signature: ComMethodSignature,
        hostHandler: (WinRTInspectableComObject, Any?, List<Any?>) -> Int,
    ) : this(
        signature = signature,
        handler = { _, _ -> error("Host-aware COM method entered the compatibility callback path.") },
        readsHostManagedValue = true,
        hostHandler = hostHandler,
    )

    internal constructor(
        signature: ComMethodSignature,
        rawWordHandler: ComRawWordCallback,
    ) : this(
        signature = signature,
        handler = { _, _ -> error("Raw-word COM method handler entered the compatibility callback path.") },
        readsHostManagedValue = false,
        hostHandler = null,
    ) {
        this.rawWordHandler = rawWordHandler
    }

    internal constructor(
        signature: ComMethodSignature,
        managedRawWordHandler: ManagedComRawWordCallback,
    ) : this(
        signature = signature,
        handler = { _, _ -> error("Managed raw-word COM method entered the compatibility callback path.") },
        readsHostManagedValue = true,
        hostHandler = null,
    ) {
        this.managedRawWordHandler = managedRawWordHandler
    }

    constructor(
        signature: ComMethodSignature,
        abiEntryPoint: RawAddress,
    ) : this(
        signature = signature,
        handler = { _, _ -> error("Static COM method entry entered the compatibility callback path.") },
        readsHostManagedValue = true,
        hostHandler = null,
    ) {
        this.abiEntryPoint = abiEntryPoint
    }

    internal constructor(
        signature: ComMethodSignature,
        handler: (List<Any?>) -> Int,
        rawWordHandler: ComRawWordCallback,
    ) : this(
        signature = signature,
        handler = { _, rawArguments -> handler(rawArguments) },
        readsHostManagedValue = false,
        hostHandler = null,
    ) {
        this.rawWordHandler = rawWordHandler
    }
}

enum class WinRTComInterfaceBaseKind {
    IUnknown,
    IInspectable,
}

data class WinRTInspectableInterfaceDefinition(
    val interfaceId: Guid,
    val methods: List<WinRTInspectableMethodDefinition>,
    val baseKind: WinRTComInterfaceBaseKind = WinRTComInterfaceBaseKind.IInspectable,
)

/** A declaration owns the key. Subscriptions belong to the managed publisher. */
internal class CcwEventKey<T : Any>(val typeIdentity: String)

internal interface CcwEventOwner {
    fun eventTables(create: Boolean): CcwEventTables?
}

internal class CcwEventTables {
    private val events = atomic<PublishedEvent<*>?>(null)

    private class PublishedEvent<T : Any>(val key: CcwEventKey<T>, val next: PublishedEvent<*>?) {
        val table = EventRegistrationTokenTable.create<T>(key.typeIdentity)
    }

    // MUX and WUX views share their declaration key. No lock spans a user callback.
    @Suppress("UNCHECKED_CAST")
    fun <T : Any> eventTokens(key: CcwEventKey<T>, create: Boolean): EventRegistrationTokenTable<T>? {
        while (true) {
            val head = events.value
            var entry = head
            while (entry != null) {
                if (entry.key === key) return entry.table as EventRegistrationTokenTable<T>
                entry = entry.next
            }
            if (!create) return null
            val added = PublishedEvent(key, head)
            if (events.compareAndSet(head, added)) return added.table
        }
    }
}

internal data class WinRTInspectableInfoSnapshot(
    val runtimeClassName: String?,
    val interfaceIds: List<Guid>,
)

@OptIn(ExperimentalAtomicApi::class)
@PublishedApi
internal class WinRTInspectableComObject private constructor(
    private val ccwShape: ManagedCcwShape,
    private val runtimeClassName: String?,
    managedValue: Any?,
    weakManagedValue: Boolean,
    deferManagedWeakReference: Boolean,
    borrowReady: Boolean,
    externalInterfaces: OptionalHostState?,
    private var cleanupAction: ((Any?) -> Unit)?,
    initialNativeReference: Boolean,
    initialInboundPublication: Boolean,
    internal val hostOwnedMemory: OwnedNativeAllocation,
    initializeReferenceCounter: Boolean = true,
) : ManagedComInboundBinding(
    value = managedValue,
    weak = weakManagedValue,
    deferWeakReference = deferManagedWeakReference,
    initialNativeReference = initialNativeReference,
    initialInboundPublication = initialInboundPublication,
    interfaceObjectBaseWord = hostOwnedMemory.pointer.value,
    interfaceObjectSizeBytes = ccwShape.interfaceObjectMemorySizeBytes,
    borrowReady = borrowReady,
    referenceCounterStorage = RawAddress(hostOwnedMemory.pointer.value + ccwShape.interfaceObjectMemorySizeBytes),
    referenceCounterStorageView = hostOwnedMemory,
    referenceCounterStorageOffsetBytes = ccwShape.interfaceObjectMemorySizeBytes,
    initializeReferenceCounter = initializeReferenceCounter,
), ManagedReferenceHost, WinRTDelegateHandleStorage, AutoCloseable {
    // ComputeVtables owns the immutable shape. One dispatch instance owns the target,
    // COM/tracker state and ABI storage; all interface records refer to that same GC root.
    @PublishedApi
    internal override val host: WinRTInspectableComObject get() = this
    override val delegateHost: WinRTInspectableComObject get() = this
    internal override val platformHandle: RawAddress
    private val referencesAreAgile get() = ccwShape.referencesAreAgile
    internal val primaryInterfaceId get() = ccwShape.primaryInterfaceId
    private val referenceCounterStorageOffsetBytes get() = ccwShape.interfaceObjectMemorySizeBytes
    internal fun numericPayloadAddress(): RawAddress =
        RawAddress(interfaceObjectMemory.value + referenceCounterStorageOffsetBytes + Long.SIZE_BYTES)

    private val interfaceObjectMemory get() = hostOwnedMemory.pointer
    private val canonicalObjectMemory = interfaceObjectPointer(ccwShape.primaryInterfaceIndex)

    @PublishedApi
    internal val state: ManagedComHostState get() = this

    internal val managedValue: Any? get() = get()
    @kotlin.concurrent.Volatile
    private var lastStaticCallLease: WinRTProjectionMarshaler? = null
    // Forwarding, custom QI and event subscriptions are optional instance resources.
    // Keep ordinary hosts and delegate CCWs free of per-feature storage.
    private val optionalState = atomic(externalInterfaces)
    private var cleanupState: Any? = null
    private var cleanupStateAction: ((Any, Any?) -> Unit)? = null
    @kotlin.concurrent.Volatile
    private var nativeCaptureFactory: WinRTNativeCaptureFactory? = null

    internal val hasPendingNativeCapture: Boolean get() = nativeCaptureFactory != null

    internal fun initializeNativeCapture(factory: WinRTNativeCaptureFactory, bits: Long) {
        PlatformAbi.writeInt64(numericPayloadAddress(), bits)
        nativeCaptureFactory = factory
    }

    @PublishedApi
    internal fun materializeNativeCapture(): Any? {
        if (nativeCaptureFactory == null) return peek()
        if (!tryBeginInboundCachePublication()) return null
        try {
            return withObjectReferenceLock(this) {
                peek() ?: nativeCaptureFactory?.let { factory ->
                    // The publication lease protects the payload against final Release
                    // and recycling. The lock publishes a single managed identity.
                    val target = factory.materialize(PlatformAbi.readInt64(numericPayloadAddress()))
                    (target as WinRTManagedDelegateStorage).cachedDelegateCcw = this
                    setRecycledDelegateTarget(target)
                    nativeCaptureFactory = null
                    target
                }
            }
        } finally {
            endInboundCachePublication()
        }
    }

    init {
        platformHandle = platformCreateManagedComInboundBindingHandle(this, canonicalObjectMemory)
    }

    private fun attachRecords(reserveNumericPayload: Boolean, publishInboundBinding: Boolean, forwardTarget: RawAddress) {
        val bulkAttachment = useBulkManagedComInterfaceAttachment
        val storage = hostOwnedMemory
        val queryInterfaceTableStorageOffsetBytes = ccwShape.queryTableOffset(reserveNumericPayload)
        val fixedLayout = optionalState.value == null
        val rejectUnlistedIids = fixedLayout && !FeatureSwitches.traceCcw
        val reused = if (fixedLayout) {
            tryReuseManagedComHostLayout(
                storage, ccwShape.queryInterfaceTableShape, queryInterfaceTableStorageOffsetBytes, rejectUnlistedIids,
            )
        } else {
            invalidateManagedComHostLayout(storage)
            false
        }
        if (!reused) {
            initializeManagedComQueryInterfaceTable(
                storage = storage,
                storageOffsetBytes = queryInterfaceTableStorageOffsetBytes,
                shape = ccwShape.queryInterfaceTableShape,
                interfaceObjectMemory = storage,
                interfaceObjectMemoryOffsetBytes = 0L,
                interfaceObjectCount = ccwShape.interfaceCount,
                interfaceObjectStrideBytes = managedComInterfaceObjectSizeBytes,
                forwardTarget = forwardTarget,
                attachToInterfaces = !bulkAttachment,
                // ComputeVtables is authoritative without custom QI. Installing a forwarder publishes
                // a new table that can fall back; a reader always finishes against its own snapshot.
                rejectUnlistedIids = rejectUnlistedIids,
            )
            val bindingPointer = platformHandle
            val counterPointer = RawAddress(storage.pointer.value + referenceCounterStorageOffsetBytes)
            val tablePointer = RawAddress(storage.pointer.value + queryInterfaceTableStorageOffsetBytes)
            val sharedVtables = if (bulkAttachment) {
                ccwShape.queryInterfaceTableShape.sharedInterfaceVtablesPointer
            } else {
                RawAddress.Null
            }
            if (!PlatformAbi.isNull(sharedVtables)) {
                initializeManagedComInterfaceRecords(
                    storage, sharedVtables, ccwShape.interfaceCount, bindingPointer, counterPointer, tablePointer,
                )
            } else {
                var index = 0
                while (index < ccwShape.interfaceCount) {
                    val objectMemoryOffsetBytes = index * managedComInterfaceObjectSizeBytes
                    storage.writePointer(
                        objectMemoryOffsetBytes,
                        RawAddress(ccwShape.vtablePointerValues[index]),
                    )
                    if (bulkAttachment) {
                        storage.writePointer(
                            objectMemoryOffsetBytes + managedComInboundBindingSlot * Long.SIZE_BYTES, bindingPointer,
                        )
                        storage.writePointer(
                            objectMemoryOffsetBytes + managedComReferenceCounterSlot * Long.SIZE_BYTES, counterPointer,
                        )
                        storage.writePointer(
                            objectMemoryOffsetBytes + managedComQueryInterfaceTableSlot * Long.SIZE_BYTES, tablePointer,
                        )
                    } else {
                        val objectMemory = interfaceObjectPointer(index)
                        attach(
                            objectMemory = objectMemory,
                            objectMemoryView = storage,
                            objectMemoryOffsetBytes = objectMemoryOffsetBytes,
                        )
                        state.attachReferenceCounter(
                            objectMemory = objectMemory,
                            objectMemoryView = storage,
                            objectMemoryOffsetBytes = objectMemoryOffsetBytes,
                        )
                    }
                    index += 1
                }
            }
            if (fixedLayout) {
                rememberManagedComHostLayout(
                    storage, ccwShape.queryInterfaceTableShape, queryInterfaceTableStorageOffsetBytes, rejectUnlistedIids,
                )
            }
        }
        // Like ComWrappers construction, the first native owner already keeps
        // this fully initialized CCW alive. Publish only after every ABI record
        // is ready, before the constructor exposes that owner's pointer. State
        // starts in the published state so final release also clears this entry.
        if (publishInboundBinding) managedComInboundHotEntry.store(this)
    }

    override fun close() {
        state.releaseBaselineReference()
    }

    override fun createReference(interfaceId: Guid): ComObjectReference =
        tryCreateReference(interfaceId)
            ?: throw WinRTObjectDisposedException("Managed COM host is already closed.")

    internal fun createReferenceForKnownManagedValue(
        interfaceId: Guid,
        managedValue: Any,
    ): ComObjectReference =
        tryCreateReference(interfaceId, managedValue)
            ?: throw WinRTObjectDisposedException("Managed COM host is already closed.")

    internal fun tryCreateReference(
        interfaceId: Guid,
        knownManagedValue: Any? = null,
    ): ComObjectReference? {
        val localPointerValue = interfacePointerValueOrZero(interfaceId)
        val pointer: RawAddress = if (localPointerValue != 0L) {
            if (addReferenceCount(knownManagedValue) == 0) return null
            RawAddress(localPointerValue)
        } else {
            tryAcquireExternalInterfacePointer(interfaceId)
        }
        return projectOwnedInterface(pointer, interfaceId, localPointerValue != 0L, ::ComObjectReference)
    }

    /** Transfers an already owned reference to this host into the requested local interface wrapper. */
    internal fun createReferenceFromOwnedPrimary(interfaceId: Guid): ComObjectReference {
        val localPointerValue = interfacePointerValueOrZero(interfaceId)
        if (localPointerValue != 0L) {
            return projectOwnedInterface(RawAddress(localPointerValue), interfaceId, true, ::ComObjectReference)
        }
        return try {
            tryCreateReference(interfaceId)
                ?: throw WinRTObjectDisposedException("Managed COM host is already closed.")
        } finally {
            releaseKnownLocalReference()
        }
    }

    /** Transfers the initial native reference directly to a projection of this host's primary interface. */
    internal inline fun <T> projectOwnedPrimary(project: (ComPtr) -> T): T =
        projectOwnedInterface(canonicalObjectMemory, primaryInterfaceId, true, project)

    private inline fun <T> projectOwnedInterface(
        pointer: RawAddress,
        interfaceId: Guid,
        local: Boolean,
        project: (ComPtr) -> T,
    ): T {
        val owner = ComPtr.createForOwnedAbi(
            raw = pointer.asRawComPtr(),
            interfaceId = interfaceId,
            trackContext = !referencesAreAgile,
            managedCcwReleaseIdentity = if (local) canonicalObjectMemory else RawAddress.Null,
        )
        return ComWrappersSupport.withProjectionFailureCleanup(owner) { project(owner) }
    }

    override fun acquireReference(interfaceId: Guid): RawAddress = acquireReference(interfaceId, null)

    internal fun acquireReference(
        interfaceId: Guid,
        knownManagedValue: Any?,
    ): RawAddress {
        val pointer = tryAcquireReference(interfaceId, knownManagedValue)
        if (pointer == RawAddress.Null) throw WinRTObjectDisposedException("Managed COM host is already closed.")
        return pointer
    }

    internal fun retainReferenceForKnownManagedValue(managedValue: Any) {
        if (addReferenceCount(managedValue) == 0) {
            throw WinRTObjectDisposedException("Managed COM host is already closed.")
        }
    }

    internal fun tryAcquireReference(
        interfaceId: Guid,
        knownManagedValue: Any? = null,
    ): RawAddress {
        val local = interfacePointerValueOrZero(interfaceId)
        if (local == 0L) return tryAcquireExternalInterfacePointer(interfaceId)
        return if (addReferenceCount(knownManagedValue) == 0) RawAddress.Null else RawAddress(local)
    }

    // The prepared definition selects the primary slot before a host is created.
    // A typed owner already knows that contract and need not repeat IID lookup.
    internal fun tryAcquirePrimaryReference(knownManagedValue: Any?): RawAddress =
        if (addReferenceCount(knownManagedValue) == 0) RawAddress.Null else canonicalObjectMemory

    // The delegate handle transfers its reserved first owner exactly once.
    internal fun initialPrimaryReference(): RawAddress = canonicalObjectMemory

    internal fun initialInspectableReference(): RawAddress = interfaceObjectPointer(ccwShape.inspectableInterfaceIndex)

    // Callers must own a definition that guarantees IInspectable support, as
    // delegate factories do. Its slot was resolved with the immutable shape.
    internal fun tryAcquireInspectableReference(knownManagedValue: Any?): RawAddress =
        if (addReferenceCount(knownManagedValue) == 0) RawAddress.Null else interfaceObjectPointer(ccwShape.inspectableInterfaceIndex)

    internal fun borrowCachedInterfacePointer(interfaceId: Guid): RawAddress =
        interfacePointer(interfaceId)

    // A local sibling can use the primary owner's call lease in every apartment
    // only when this prepared CCW layout exposes IAgileObject.
    internal fun borrowAgileInterfacePointer(interfaceId: Guid): RawAddress =
        if (referencesAreAgile) tryBorrowCachedInterfacePointer(interfaceId) else RawAddress.Null

    internal fun tryBorrowCachedInterfacePointer(interfaceId: Guid): RawAddress =
        RawAddress(interfacePointerValueOrZero(interfaceId))

    internal fun tryCreateStaticCallLease(
        interfaceId: Guid,
        identityVerifiedManagedValue: Any,
    ): WinRTProjectionMarshaler? {
        val lease = tryAcquireStaticCallLease(interfaceId, identityVerifiedManagedValue) ?: return null
        return try {
            WinRTProjectionMarshaler.guardedCallLease(lease, identityVerifiedManagedValue)
        } catch (failure: Throwable) {
            endProjectedCallLease(identityVerifiedManagedValue)
            throw failure
        }
    }

    internal fun tryAcquireStaticCallLease(
        interfaceId: Guid,
        identityVerifiedManagedValue: Any,
    ): WinRTProjectionMarshaler? {
        val abiValue = interfacePointerValueOrZero(interfaceId)
        if (abiValue == 0L) return null
        val abi = RawAddress(abiValue)
        beginStaticCallLease(identityVerifiedManagedValue)
        return try {
            lastStaticCallLease
                ?.takeIf { marshaler -> marshaler.abi.value == abiValue }
                ?: WinRTProjectionMarshaler.cachedCallLease(abi, this).also { marshaler ->
                    lastStaticCallLease = marshaler
                }
        } catch (failure: Throwable) {
            state.endBorrowedCall(identityVerifiedManagedValue)
            throw failure
        }
    }

    internal fun beginStaticCallLease(identityVerifiedManagedValue: Any) {
        if (!state.tryBeginBorrowedCall(identityVerifiedManagedValue)) {
            throw WinRTObjectDisposedException("Managed COM host is already closed.")
        }
    }

    @PublishedApi
    internal inline fun endProjectedCallLease(identityVerifiedManagedValue: Any?) {
        if (inlineManagedProjectionCalls) state.endBorrowedCall(identityVerifiedManagedValue)
        else endStaticCallLease(identityVerifiedManagedValue)
    }

    @PublishedApi
    internal fun endStaticCallLease(identityVerifiedManagedValue: Any?) {
        state.endBorrowedCall(identityVerifiedManagedValue)
    }

    internal fun releaseInitialReference(): Int = state.releaseBaselineReference()

    internal fun createStaticCallLease(
        interfaceId: Guid,
        identityVerifiedManagedValue: Any,
    ): WinRTProjectionMarshaler =
        tryCreateStaticCallLease(interfaceId, identityVerifiedManagedValue)
            ?: throw WinRTUnsupportedOperationException(
                "Managed COM object does not implement interface '$interfaceId'.",
                KnownHResults.E_NOINTERFACE,
            )

    internal fun tryCreateDetachedReference(interfaceId: Guid): RawAddress? =
        tryAcquireReference(interfaceId).takeUnless { it == RawAddress.Null }

    fun createPrimaryReference(): ComObjectReference = createReference(primaryInterfaceId)

    fun registerExternalPointerAlias(pointer: RawAddress) {
        if (PlatformAbi.isNull(pointer)) {
            return
        }
        val key = PlatformAbi.pointerKey(pointer)
        val existing = platformTryWinRTProjectionInboundBinding(pointer.value)
            ?: externalAliasRegistry[key]
        if (existing != null && existing.host !== this) {
            return
        }
        val external = getOrCreateOptionalState()
        val aliases = external.pointerAliases ?: mutableSetOf<Long>().also { external.pointerAliases = it }
        if (!aliases.add(key)) {
            return
        }
        if (externalAliasRegistry.putIfAbsent(key, this) != null) {
            aliases.remove(key)
            return
        }
        incrementExternalPointerAliasCount()
    }

    internal fun retireExternalPointerAlias(pointer: RawAddress) {
        val key = PlatformAbi.pointerKey(pointer)
        if (optionalState.value?.pointerAliases?.remove(key) == true) removeExternalAlias(key)
    }

    internal fun clearExternalPointerAliases() {
        val aliases = optionalState.value?.pointerAliases ?: return
        aliases.forEach(::removeExternalAlias)
        aliases.clear()
    }

    private fun removeExternalAlias(key: Long) {
        try {
            externalAliasRegistry.compute(key) { _, current -> if (current === this) null else current }
        } finally {
            decrementExternalPointerAliasCount()
        }
    }

    internal fun setQueryInterfaceForwardTarget(reference: ComObjectReference?, weak: Boolean = false) {
        // The resource owner retains the inner. The CCW must not retain its RCW's
        // managed tracker graph through a forwarding wrapper.
        val external = getOrCreateOptionalState()
        external.forwardTarget = reference.takeUnless { weak }
        external.weakForwardTarget = reference?.takeIf { weak }?.let(::PlatformManagedWeakReference)
        val publisher = external.tablePublisher
            ?: ManagedComQueryInterfaceTablePublisher(
                shape = ccwShape.queryInterfaceTableShape,
                interfaceObjectMemory = interfaceObjectMemory,
                interfaceObjectCount = ccwShape.interfaceCount,
                interfaceObjectStrideBytes = managedComInterfaceObjectSizeBytes,
            ).also { external.tablePublisher = it }
        // Published forwarding tables replace the fixed pointers in the ABI records.
        invalidateManagedComHostLayout(hostOwnedMemory)
        publisher.publish(directQueryInterfaceForwardTarget())
    }

    override fun detachReference(interfaceId: Guid): RawAddress =
        ManagedReferenceHostSupport.detachReference(
            createReference = { acquireReference(interfaceId) },
            releaseManagedReference = ::releaseManagedReference,
        )

    override fun releaseManagedReference() {
        releaseReferenceWithTrace()
    }

    private fun interfacePointer(interfaceId: Guid): RawAddress {
        val pointerValue = interfacePointerValueOrZero(interfaceId)
        if (pointerValue == 0L) {
            throw WinRTUnsupportedOperationException(
                "Managed COM object does not implement interface '$interfaceId'.",
                KnownHResults.E_NOINTERFACE,
            )
        }
        return RawAddress(pointerValue)
    }

    // CsWinRT's cached interface entries own IID/vtable metadata; only the local tear-off address
    // depends on this host. Keep it a word until a caller actually needs the nullable ABI carrier.
    @Suppress("NOTHING_TO_INLINE")
    private inline fun interfacePointerValueOrZero(interfaceId: Guid): Long {
        val index = ccwShape.interfaceIndex(interfaceId)
        return if (index >= 0) interfaceObjectPointer(index).value else 0L
    }

    private fun tryAcquireExternalInterfacePointer(interfaceId: Guid): RawAddress {
        val result = queryExternalInterface(interfaceId)
        if (result.hResultValue == KnownHResults.E_NOINTERFACE.value) {
            throw WinRTUnsupportedOperationException(
                "Managed COM object does not implement interface '$interfaceId'.",
                KnownHResults.E_NOINTERFACE,
            )
        }
        WinRTPlatformApi.checkSucceededRaw(result.hResultValue)
        if (PlatformAbi.isNull(result.pointer)) {
            throw WinRTNullReferenceException(
                "QueryInterface succeeded for '$interfaceId' but returned a null pointer.",
                KnownHResults.E_POINTER,
            )
        }
        return result.pointer
    }

    private fun queryExternalInterface(interfaceId: Guid): NativePointerResult {
        val external = optionalState.value
            ?: return NativePointerResult(KnownHResults.E_NOINTERFACE.value, PlatformAbi.nullPointer)
        external.fallback
            ?.invoke(interfaceId)
            ?.takeUnless(PlatformAbi::isNull)
            ?.let { pointer ->
                registerExternalPointerAlias(pointer)
                return NativePointerResult(KnownHResults.S_OK.value, pointer)
            }
        val forwardTarget = external.forwardReference()
            ?: return NativePointerResult(KnownHResults.E_NOINTERFACE.value, PlatformAbi.nullPointer)
        return forwardTarget.comPtr.withCallPointer { pointer ->
            WinRTPlatformApi.queryInterfaceRaw(pointer.asRawAddress(), interfaceId)
        }
    }

    private fun directQueryInterfaceForwardTarget(): RawAddress =
        optionalState.value?.directForwardTarget() ?: RawAddress.Null

    internal fun <T : Any> eventTokens(key: CcwEventKey<T>, create: Boolean): EventRegistrationTokenTable<T>? {
        // Cached hosts may retire between add and remove. Standalone hosts own their own tables.
        val owner = cleanupState as? CcwEventOwner
        val events = if (owner != null) owner.eventTables(create)
        else (if (create) getOrCreateOptionalState() else optionalState.value)?.events
        return events?.eventTokens(key, create)
    }

    private fun getOrCreateOptionalState(): OptionalHostState {
        optionalState.value?.let { return it }
        val created = OptionalHostState(null, null)
        return if (optionalState.compareAndSet(null, created)) created
        else requireNotNull(optionalState.value)
    }

    private class OptionalHostState(
        val fallback: ((Guid) -> RawAddress?)?,
        initialForwardTarget: ComObjectReference?,
    ) {
        val events = CcwEventTables()
        @kotlin.concurrent.Volatile
        var forwardTarget = initialForwardTarget
        var weakForwardTarget: PlatformManagedWeakReference<ComObjectReference>? = null
        var tablePublisher: ManagedComQueryInterfaceTablePublisher? = null
        var pointerAliases: MutableSet<Long>? = null

        fun directForwardTarget(): RawAddress =
            if (fallback != null) RawAddress.Null else forwardReference()?.pointer?.asRawAddress() ?: RawAddress.Null

        fun forwardReference(): ComObjectReference? =
            (forwardTarget ?: weakForwardTarget?.get())?.takeUnless { it.isDisposed }
    }

    @Suppress("NOTHING_TO_INLINE")
    private inline fun interfaceObjectPointer(index: Int): RawAddress =
        RawAddress(interfaceObjectMemory.value + index * managedComInterfaceObjectSizeBytes)

    // This is the same local QI table as queryInterface. The acquired owner can
    // transfer directly to any local sibling. Hold it across a foreign fallback.
    internal fun resolveWeakInterface(interfaceId: Guid, result: RawAddress): Int {
        if (addReferenceCount() == 0) return KnownHResults.S_OK.value
        var transferred = false
        try {
            val local = interfacePointerValueOrZero(interfaceId)
            if (local == 0L) return queryInterface(interfaceId, result)
            PlatformAbi.writePointer(result, RawAddress(local))
            transferred = true
            return KnownHResults.S_OK.value
        } finally {
            if (!transferred) releaseKnownLocalReference()
        }
    }

    private fun queryInterface(
        requestedInterfaceId: Guid,
        resultPointer: RawAddress,
    ): Int {
        trace { "QI request=$requestedInterfaceId runtimeClassName=$runtimeClassName primary=$primaryInterfaceId" }
        val local = interfacePointerValueOrZero(requestedInterfaceId)
        if (local != 0L) {
            val retained = addReferenceCount() != 0 || state.retainTrackerControl(requestedInterfaceId)
            val hResult = if (retained) KnownHResults.S_OK else KnownHResults.E_POINTER
            PlatformAbi.writePointer(
                resultPointer,
                if (retained) RawAddress(local) else RawAddress.Null,
            )
            return hResult.value
        }

        val externalResult = queryExternalInterface(requestedInterfaceId)
        val hResultValue = when {
            externalResult.hResultValue < 0 -> externalResult.hResultValue
            PlatformAbi.isNull(externalResult.pointer) -> KnownHResults.E_POINTER.value
            else -> externalResult.hResultValue
        }
        PlatformAbi.writePointer(
            resultPointer,
            externalResult.pointer.takeIf { hResultValue >= 0 } ?: PlatformAbi.nullPointer,
        )
        trace {
            "QI external result request=$requestedInterfaceId hr=$hResultValue " +
                "pointer=${externalResult.pointer.takeIf { hResultValue >= 0 }?.let(PlatformAbi::pointerKey) ?: 0L}"
        }
        return hResultValue
    }

    /**
     * Fast QI entry used by the Native fixed IUnknown callback.  Native WinRT
     * passes an IID as two little-endian 64-bit words; matching those words
     * directly keeps the steady-state callback free of Guid/ByteArray and
     * query-result allocations.  A Guid is reconstructed only for fallback or
     * diagnostic paths that genuinely need the value object.
     */
    private fun queryInterfaceByAbiWords(
        requestedInterfaceLowBits: Long,
        requestedInterfaceHighBits: Long,
        resultPointer: RawAddress,
    ): Int {
        val targetPointerValue = interfacePointerValueByAbiWords(
            requestedInterfaceLowBits,
            requestedInterfaceHighBits,
        )
        if (targetPointerValue != 0L) {
            if (addReferenceCount() == 0 &&
                !state.retainTrackerControl(Guid.fromAbiWords(requestedInterfaceLowBits, requestedInterfaceHighBits))
            ) {
                PlatformAbi.writePointer(resultPointer, PlatformAbi.nullPointer)
                return KnownHResults.E_POINTER.value
            }
            PlatformAbi.writePointer(resultPointer, RawAddress(targetPointerValue))
            return KnownHResults.S_OK.value
        }

        // Only misses can reach the fallback, so paying for the Guid object is
        // intentional here and keeps the common generated-interface path lean.
        return queryInterface(
            requestedInterfaceId = Guid.fromAbiWords(
                requestedInterfaceLowBits,
                requestedInterfaceHighBits,
            ),
            resultPointer = resultPointer,
        )
    }

    internal fun interfacePointerValueByAbiWords(
        requestedInterfaceLowBits: Long,
        requestedInterfaceHighBits: Long,
    ): Long {
        val index = ccwShape.interfaceIndexByAbiWords(
            requestedInterfaceLowBits,
            requestedInterfaceHighBits,
        )
        return if (index >= 0) interfaceObjectPointer(index).value else 0L
    }

    private fun addBorrowedReferenceWithTrace(): Int {
        val count = state.addBorrowedReference()
        trace { "AddRef runtimeClassName=$runtimeClassName count=$count" }
        return count
    }

    private fun addReferenceCount(knownManagedValue: Any? = null): Int {
        val count = state.addReference(knownManagedValue)
        trace { "AddRef runtimeClassName=$runtimeClassName count=$count" }
        return count
    }

    private fun releaseReferenceWithTrace(): Int {
        val count = state.releaseReference()
        trace { "Release runtimeClassName=$runtimeClassName count=$count" }
        return count
    }

    internal fun releaseKnownLocalReference() {
        releaseReferenceWithTrace()
    }

    // A generated call keeps its exact acquired host across reentrant cache changes.
    internal fun releaseCallReference() {
        try {
            val count = state.releaseReference(allowScopedReuse = true)
            trace { "Release runtimeClassName=$runtimeClassName count=$count" }
        } catch (error: Throwable) {
            // Match IUnknown.Release callback error translation when cleanup hooks fail.
            platformSetErrorInfo(error)
        }
    }

    // Selected by the compiler together with acquireNativeCaptureCallReference.
    // A managed observation permanently switches the publication gate to fallback.
    internal fun releaseNativeCaptureCallReference() {
        try {
            val count = if (state.tryCloseUnpublishedNativeCapture()) {
                if (!tryRecycleUnpublishedNativeCapture(this)) {
                    disposeClosedHost(wasPublished = false, allowScopedReuse = false)
                }
                0
            } else {
                state.releaseReference(allowScopedReuse = true)
            }
            trace { "Release runtimeClassName=$runtimeClassName count=$count" }
        } catch (error: Throwable) {
            // Match IUnknown.Release callback error translation when cleanup hooks fail.
            platformSetErrorInfo(error)
        }
    }

    private fun tryProbeReferenceCount(): UInt? {
        if (addReferenceCount() == 0) {
            return null
        }
        return releaseReferenceWithTrace().toUInt()
    }

    private fun getIids(
        countOut: RawAddress,
        idsOut: RawAddress,
    ): Int {
        val interfaceIds = ccwShape.visibleInterfaceIds
        trace { "GetIids count=${interfaceIds.size} ids=${interfaceIds.joinToString()}" }
        val memory = WinRTPlatformApi.coTaskMemAllocRaw(interfaceIds.size.toLong() * Guid.BYTE_SIZE)
        if (PlatformAbi.isNull(memory)) {
            PlatformAbi.writeInt32(countOut, 0)
            PlatformAbi.writePointer(idsOut, PlatformAbi.nullPointer)
            return KnownHResults.E_OUTOFMEMORY.value
        }
        interfaceIds.forEachIndexed { index, interfaceId ->
            PlatformAbi.writeGuid(memory, index.toLong() * Guid.BYTE_SIZE, interfaceId)
        }
        PlatformAbi.writeInt32(countOut, interfaceIds.size)
        PlatformAbi.writePointer(idsOut, memory)
        return KnownHResults.S_OK.value
    }

    private fun getRuntimeClassName(resultOut: RawAddress): Int {
        trace { "GetRuntimeClassName runtimeClassName=$runtimeClassName" }
        PlatformAbi.writePointer(resultOut, HString.create(runtimeClassName.orEmpty()).handle)
        return KnownHResults.S_OK.value
    }

    private inline fun trace(message: () -> String) {
        if (FeatureSwitches.traceCcw) {
            println("winrt-ccw: ${message()}")
        }
    }

    private fun invokeMethod(
        interfaceId: Guid,
        methodIndex: Int,
        method: WinRTInspectableMethodDefinition,
        rawArguments: List<Any?>,
    ): Int = runCatching {
        trace { "Invoke interface=$interfaceId methodIndex=$methodIndex runtimeClassName=$runtimeClassName" }
        if (interfaceId == IID.IReferenceTrackerTarget) {
            when (methodIndex) {
                // The reference-tracker target ABI returns the current tracker
                // reference count for AddRefFromReferenceTracker and
                // ReleaseFromReferenceTracker.  CsWinRT uses the count to keep
                // event sources alive while a tracker reference is held.
                0 -> return@runCatching addTrackerReference()
                1 -> return@runCatching releaseTrackerReference()
                2 -> {
                    state.setTrackerPeg(true)
                    return@runCatching KnownHResults.S_OK.value
                }
                3 -> {
                    state.setTrackerPeg(false)
                    return@runCatching KnownHResults.S_OK.value
                }
            }
        }
        method.hostHandler?.invoke(this, managedValue, rawArguments)
            ?: method.handler(managedValue, rawArguments)
    }.getOrElse { error ->
        trace { "Invoke failed interface=$interfaceId methodIndex=$methodIndex runtimeClassName=$runtimeClassName\n${error.stackTraceToString()}" }
        platformSetErrorInfo(error)
        platformHResultFromThrowable(error).value
    }

    private fun interfaceDefinition(interfaceOffset: Long): WinRTInspectableInterfaceDefinition {
        // The actual receiver identifies both its IID and its handlers, even with a shared vtable.
        val interfaceIndex = (interfaceOffset / managedComInterfaceObjectSizeBytes).toInt()
        return ccwShape.recordDefinitions[interfaceIndex]
    }

    // Store optional lifetime hooks on the ABI host itself. A delegate without a
    // hook needs no separate cleanup state or bound-method object. Hooks must not
    // capture the managed target: COM/tracker ownership lives in the inbound binding.
    // EventSource installs its final-release action before publishing the delegate.
    // That action excludes host recycling. Only this host can resolve the private
    // registration, even if Kotlin still holds the callback after native retirement.
    internal fun weakReferenceTarget(): Any? =
        if (cleanupAction is EventSourceState.CacheReference) this else get()

    internal fun addCleanupAction(action: (Any?) -> Unit) {
        if (nativeCaptureFactory != null) materializeNativeCapture()
        val previous = cleanupAction
        cleanupAction = if (previous == null) action else {
            { managedValue ->
                previous(managedValue)
                action(managedValue)
            }
        }
    }

    /** A single owner can use a shared callback instead of allocating a closure. */
    internal fun setCleanupState(state: Any, action: (Any, Any?) -> Unit) {
        check(cleanupState == null) { "Managed COM cleanup state is already registered." }
        if (nativeCaptureFactory != null) materializeNativeCapture()
        cleanupState = state
        cleanupStateAction = action
    }

    // Generated delegate cleanup is fixed by its prepared factory. Reuse the
    // existing cleanup-state slot for its immutable publication generation;
    // custom cleanup continues to carry a non-null action.
    internal val generatedDelegateCacheGeneration: Any?
        get() = if (cleanupStateAction == null) cleanupState else null

    internal fun setGeneratedDelegateCacheGeneration(generation: Any) {
        check(cleanupState == null) { "Managed COM cleanup state is already registered." }
        cleanupState = generation
    }

    private fun clearGeneratedDelegateCache(value: Any?) {
        (value as? WinRTManagedDelegateStorage)?.clearCachedDelegateCcw(this)
    }

    internal fun retireScopedDelegateTarget(): Boolean {
        // Only generated delegates have no externally reachable owning handle.
        // Do not reuse a host with custom cleanup, forwarding or weak state.
        if (!weak || weakReference != null || cleanupState == null ||
            cleanupStateAction != null ||
            cleanupAction != null || lastStaticCallLease != null || optionalState.value != null
        ) return false
        clearGeneratedDelegateCache(peek())
        nativeCaptureFactory = null
        cleanupState = null
        cleanupStateAction = null
        setRecycledDelegateTarget(null)
        return true
    }

    // Only after the compiler-selected owner closes an unobserved capture.
    // Any materialization, weak/tracker observation or custom hook publishes
    // the binding first and therefore cannot reach this retirement. No managed
    // target or tracker root was installed; retain only the empty bridge storage.
    internal fun retireUnpublishedNativeCapture() {
        // A generated static materializer is already rooted by its type. Keep
        // that binding while this closed bridge is idle; no captured value or
        // user object is retained. Dynamic factories must release their closure.
        val factory = nativeCaptureFactory
        if (factory == null || !factory.staticMaterializer) nativeCaptureFactory = null
        cleanupState = null
    }

    internal fun matchesRecycledDelegateShape(definition: WinRTCcwDefinition): Boolean =
        ccwShape === definition.preparedShape.load()

    internal fun reuseScopedDelegateTarget(
        value: Any?,
        captureFactory: WinRTNativeCaptureFactory? = null,
        captureBits: Long = 0L,
    ) {
        ccwShape.queryInterfaceTableShape.shareNativeEntries()
        // Only unobserved static capture retirement leaves this marker installed.
        // Matching it proves both managed roots are still empty. Any managed
        // observation clears the marker or takes the full retirement path.
        val retainedCapture = captureFactory != null && nativeCaptureFactory === captureFactory
        if (!retainedCapture) setRecycledDelegateTarget(value)
        prepareRecycledNativeReference()
        // Preserve immutable-layout promotion and diagnostic-policy changes.
        // A stale cache reader cannot acquire this host until publication opens.
        attachRecords(
            reserveNumericPayload = captureFactory != null,
            publishInboundBinding = false,
            forwardTarget = RawAddress.Null,
        )
        if (retainedCapture) {
            PlatformAbi.writeInt64(numericPayloadAddress(), captureBits)
        } else if (captureFactory != null) initializeNativeCapture(captureFactory, captureBits)
        // Static payload Invoke never reads the managed binding. Only a cold
        // managed observer needs to publish it through the normal lookup lease.
        val publishBinding = captureFactory == null
        publishRecycledNativeReference(publishBinding)
        if (publishBinding) managedComInboundHotEntry.store(this)
    }

    internal fun detachRecycledDelegateHost() {
        nativeCaptureFactory = null
        disposeReferenceCounterStorage(ownsStorage = false)
        disposeInboundBinding()
    }

    internal fun cleanup() {
        val action = cleanupAction
        val state = cleanupState
        val stateAction = cleanupStateAction
        // Reuse the CCW's existing weak target for identity-cache cleanup. Resolve it
        // before disposing the binding, but run hooks after all ABI storage is released.
        val managedValue = if (action != null || state != null) peek() else null
        nativeCaptureFactory = null
        // A final Release has already closed publication. Retire the generated
        // cache before external releases or user cleanup can marshal this target
        // again; a reentrant publisher must never wait for this cleanup to return.
        if (state != null && stateAction == null) clearGeneratedDelegateCache(managedValue)
        val external = optionalState.value
        clearExternalPointerAliases()
        // Final COM/tracker release has already closed inbound publication. The
        // binding is removed below and the storage is returned to its allocator; clearing
        // each private binding slot first cannot make a released COM pointer valid.
        external?.tablePublisher?.close()
        disposeInboundBinding()
        hostOwnedMemory.close()
        cleanupAction = null
        cleanupState = null
        cleanupStateAction = null
        try {
            action?.invoke(managedValue)
        } finally {
            if (state != null) stateAction?.invoke(state, managedValue)
        }
    }

    /**
     * Immutable exposed-interface metadata. It deliberately contains no method handler or managed
     * value; those remain owned by each CCW host and are resolved at callback time.
     */
    internal class ManagedCcwShape(
        val referencesAreAgile: Boolean,
        val primaryInterfaceId: Guid,
        val primaryInterfaceIndex: Int,
        val inspectableInterfaceIndex: Int,
        val visibleInterfaceIds: List<Guid>,
        val recordDefinitions: List<WinRTInspectableInterfaceDefinition>,
        val interfaceIndexById: Map<Guid, Int>,
        val interfaceObjectMemorySizeBytes: Long,
        val vtablePointerValues: LongArray,
        val queryInterfaceTableShape: ManagedComQueryInterfaceTableShape,
    ) {
        // CsWinRT WindowsRuntimeVtableInfo.Count is fixed with the type's entries.
        // Do not repeat List.size dispatch in every instance's initialization loop.
        val interfaceCount: Int = vtablePointerValues.size

        fun queryTableOffset(reserveNumericPayload: Boolean): Long =
            interfaceObjectMemorySizeBytes + Long.SIZE_BYTES + (if (reserveNumericPayload) Long.SIZE_BYTES else 0)

        fun interfaceIndex(interfaceId: Guid): Int =
            when (interfaceId) {
                IID.IUnknown -> primaryInterfaceIndex
                IID.IInspectable -> inspectableInterfaceIndex
                else -> interfaceIndexById[interfaceId] ?: -1
            }

        fun interfaceIndexByAbiWords(
            lowBits: Long,
            highBits: Long,
        ): Int {
            val entries = queryInterfaceTableShape
            for (index in entries.interfaceIdLowBits.indices) {
                if (entries.interfaceIdLowBits[index] == lowBits && entries.interfaceIdHighBits[index] == highBits) {
                    return (entries.targetOffsetsBytes[index] / managedComInterfaceObjectSizeBytes).toInt()
                }
            }
            return -1
        }

        companion object {
            fun create(
                interfaceDefinitions: List<WinRTInspectableInterfaceDefinition>,
                hiddenInterfaceDefinitions: List<WinRTInspectableInterfaceDefinition>,
                defaultInterfaceId: Guid? = null,
            ): ManagedCcwShape {
                val visibleById = linkedMapOf<Guid, WinRTInspectableInterfaceDefinition>()
                interfaceDefinitions.forEach { definition ->
                    visibleById[definition.interfaceId] = definition
                }
                val allById = linkedMapOf<Guid, WinRTInspectableInterfaceDefinition>()
                (interfaceDefinitions + hiddenInterfaceDefinitions).forEach { definition ->
                    allById[definition.interfaceId] = definition
                }
                val primaryInspectableInterfaceId = interfaceDefinitions.firstOrNull {
                    it.baseKind == WinRTComInterfaceBaseKind.IInspectable
                }?.interfaceId
                val visibleInterfaceIds = visibleById.keys.toList()
                val primaryInterfaceId = defaultInterfaceId
                    ?.takeIf(visibleById::containsKey)
                    ?: primaryInspectableInterfaceId
                    ?: interfaceDefinitions.firstOrNull()?.interfaceId
                    ?: error("Inspectable COM object must expose at least one interface.")
                val inspectableImplementation = primaryInspectableInterfaceId?.takeIf { iid ->
                    iid != IID.IInspectable && allById.getValue(iid).baseKind == WinRTComInterfaceBaseKind.IInspectable
                }
                // C++/WinRT returns the canonical unknown for IAgileObject and an existing
                // inspectable vtable for IInspectable. Omit records only for those exact ABIs.
                val recordDefinitions = allById.values.filterNot { definition ->
                    definition.interfaceId != primaryInterfaceId && definition.methods.isEmpty() && when (definition.interfaceId) {
                        IID.IUnknown, IID.IAgileObject -> definition.baseKind == WinRTComInterfaceBaseKind.IUnknown
                        IID.IInspectable -> definition.baseKind == WinRTComInterfaceBaseKind.IInspectable && inspectableImplementation != null
                        else -> false
                    }
                }
                val interfaceIndexById = buildMap(allById.size + 2) {
                    recordDefinitions.forEachIndexed { index, definition -> put(definition.interfaceId, index) }
                    val primary = getValue(primaryInterfaceId)
                    put(IID.IUnknown, primary)
                    if (IID.IAgileObject in allById && IID.IAgileObject !in this) put(IID.IAgileObject, primary)
                    if (IID.IInspectable !in this) {
                        val target = if (IID.IInspectable in allById) inspectableImplementation else primaryInspectableInterfaceId
                        if (target != null) put(IID.IInspectable, getValue(target))
                    }
                }
                val primaryInterfaceIndex = interfaceIndexById.getValue(primaryInterfaceId)
                val inspectableInterfaceIndex = interfaceIndexById[IID.IInspectable] ?: -1
                val queryInterfaceIds = buildList(allById.size + 2) {
                    fun addIfMissing(interfaceId: Guid) {
                        if (interfaceId !in this) {
                            add(interfaceId)
                        }
                    }
                    addIfMissing(IID.IUnknown)
                    if (IID.IInspectable in allById || primaryInspectableInterfaceId != null) {
                        addIfMissing(IID.IInspectable)
                    }
                    allById.keys.forEach(::addIfMissing)
                }
                val queryInterfaceLowBits = LongArray(queryInterfaceIds.size)
                val queryInterfaceHighBits = LongArray(queryInterfaceIds.size)
                val queryInterfaceTargetOffsets = LongArray(queryInterfaceIds.size)
                queryInterfaceIds.forEachIndexed { index, interfaceId ->
                    queryInterfaceLowBits[index] = interfaceId.abiLowBits
                    queryInterfaceHighBits[index] = interfaceId.abiHighBits
                    val targetIndex = interfaceIndexById.getValue(interfaceId)
                    queryInterfaceTargetOffsets[index] =
                        targetIndex.toLong() * managedComInterfaceObjectSizeBytes
                }
                val vtablePointerValues = LongArray(recordDefinitions.size) { index ->
                    SharedInspectableVtables.getOrCreate(recordDefinitions[index]).value
                }
                return ManagedCcwShape(
                    referencesAreAgile = interfaceIndexById.containsKey(IID.IAgileObject),
                    primaryInterfaceId = primaryInterfaceId,
                    primaryInterfaceIndex = primaryInterfaceIndex,
                    inspectableInterfaceIndex = inspectableInterfaceIndex,
                    visibleInterfaceIds = visibleInterfaceIds,
                    recordDefinitions = recordDefinitions,
                    interfaceIndexById = interfaceIndexById,
                    interfaceObjectMemorySizeBytes =
                        recordDefinitions.size.toLong() * managedComInterfaceObjectSizeBytes,
                    vtablePointerValues = vtablePointerValues,
                    queryInterfaceTableShape = ManagedComQueryInterfaceTableShape(
                        interfaceIdLowBits = queryInterfaceLowBits,
                        interfaceIdHighBits = queryInterfaceHighBits,
                        targetOffsetsBytes = queryInterfaceTargetOffsets,
                        interfaceVtablePointers = if (useBulkManagedComInterfaceAttachment) vtablePointerValues else null,
                    ),
                )
            }
        }
    }

    companion object {
        // Adopt the existing count and ABI identity. A temporary native owner
        // keeps the target live until the platform commits the binding and
        // lends the native target handle for the lifetime of this storage.
        internal fun adoptCompactManagedOwner(
            shape: ManagedCcwShape,
            runtimeClassName: String?,
            target: Any,
            weakReference: PlatformManagedComInboundWeakReference,
            baselineReleased: Boolean,
            storage: OwnedNativeAllocation,
        ): WinRTInspectableComObject = WinRTInspectableComObject(
            shape, runtimeClassName, target, true, true, true, null, null,
            baselineReleased, true, storage, initializeReferenceCounter = false,
        ).also { host ->
            host.weakReference = weakReference
            host.setRecycledDelegateTarget(target)
        }

        // C++/WinRT keeps a pure value capture entirely native. A cold Kotlin
        // observer adopts the live block without overwriting concurrent COM owners.
        // The platform publishes binding slots only after this constructor succeeds.
        internal fun adoptNativeCapture(
            factory: WinRTNativeCaptureFactory,
            definition: WinRTCcwDefinition,
            shape: ManagedCcwShape,
            generation: Any,
            storage: OwnedNativeAllocation,
        ): WinRTInspectableComObject = WinRTInspectableComObject(
            shape, factory.runtimeClassName(definition), null, definition.supportsWeakManagedValue,
            true, definition.supportsWeakManagedValue, null, null, true, true, storage,
            initializeReferenceCounter = false,
        ).also { host ->
            host.nativeCaptureFactory = factory
            host.setGeneratedDelegateCacheGeneration(generation)
        }

        @PublishedApi
        internal operator fun invoke(
            interfaceDefinitions: List<WinRTInspectableInterfaceDefinition>,
            hiddenInterfaceDefinitions: List<WinRTInspectableInterfaceDefinition> = emptyList(),
            defaultInterfaceId: Guid? = null,
            runtimeClassName: String? = null,
            managedValue: Any? = null,
            weakManagedValue: Boolean = false,
            deferManagedWeakReference: Boolean = false,
            borrowReady: Boolean = weakManagedValue,
            queryInterfaceFallback: ((Guid) -> RawAddress?)? = null,
            initialQueryInterfaceForwardTarget: ComObjectReference? = null,
            cleanupAction: ((Any?) -> Unit)? = null,
            shapeCacheKey: WinRTCcwDefinition? = null,
            initialNativeReference: Boolean = false,
            reserveNumericPayload: Boolean = false,
            publishInitialInboundBinding: Boolean = true,
        ): WinRTInspectableComObject {
            val shape = shapeCacheKey?.let(::cachedShape)
                ?: ManagedCcwShape.create(interfaceDefinitions, hiddenInterfaceDefinitions, defaultInterfaceId)
            val external = if (queryInterfaceFallback != null || initialQueryInterfaceForwardTarget != null) {
                OptionalHostState(queryInterfaceFallback, initialQueryInterfaceForwardTarget)
            } else null
            // Cross-apartment forwarder resolution can fail. Resolve it before acquiring native storage or a GC root.
            val forwardTarget = external?.directForwardTarget() ?: RawAddress.Null
            val storage = allocateManagedComHostMemory(
                shape.queryTableOffset(reserveNumericPayload) + shape.queryInterfaceTableShape.instanceStorageSizeBytes,
            )
            var unpublished: WinRTInspectableComObject? = null
            try {
                val host = WinRTInspectableComObject(
                    shape, runtimeClassName, managedValue, weakManagedValue, deferManagedWeakReference, borrowReady,
                    external, cleanupAction, initialNativeReference,
                    initialNativeReference && publishInitialInboundBinding, storage,
                )
                unpublished = host
                host.attachRecords(reserveNumericPayload, initialNativeReference && publishInitialInboundBinding, forwardTarget)
                return host
            } catch (failure: Throwable) {
                invalidateManagedComHostLayout(storage)
                // Until all records are published, the factory owns the block and any attached binding.
                try {
                    unpublished?.disposeInboundBinding()
                } finally {
                    storage.close()
                }
                throw failure
            }
        }

        private val externalAliasRegistry = ConcurrentCacheMap<Long, ManagedComInboundBinding>()
        private val externalPointerAliasCount = AtomicInt(0)

        internal fun cachedShape(definition: WinRTCcwDefinition): ManagedCcwShape {
            @Suppress("UNCHECKED_CAST")
            (definition.preparedShape.load() as ManagedCcwShape?)?.let {
                it.queryInterfaceTableShape.shareNativeEntries()
                return it
            }

            val created = ManagedCcwShape.create(
                interfaceDefinitions = definition.interfaceDefinitions,
                hiddenInterfaceDefinitions = definition.hiddenInterfaceDefinitions,
                defaultInterfaceId = definition.defaultInterfaceId,
            )
            if (definition.preparedShape.compareAndSet(null, created)) {
                return created
            }

            @Suppress("UNCHECKED_CAST")
            return (definition.preparedShape.load() as ManagedCcwShape).also {
                it.queryInterfaceTableShape.shareNativeEntries()
            }
        }

        internal fun findManagedValue(pointer: RawAddress): Any? =
            platformReadRegisteredManagedValue(pointer.value) { findRegisteredExternalAliasBinding(pointer)?.get() }

        internal fun findInspectableInfo(pointer: RawAddress): WinRTInspectableInfoSnapshot? =
            findRegisteredInboundBinding(pointer)?.host?.let { host ->
                WinRTInspectableInfoSnapshot(
                    runtimeClassName = host.runtimeClassName,
                    interfaceIds = host.ccwShape.visibleInterfaceIds,
                )
            }

        internal fun tryProbeReferenceCount(pointer: RawAddress): UInt? =
            findRegisteredInboundBinding(pointer)?.host?.tryProbeReferenceCount()

        internal fun inspectableBox(
            value: Any?,
            runtimeClassName: String? = null,
        ): WinRTInspectableComObject =
            WinRTInspectableComObject(
                interfaceDefinitions = listOf(
                    WinRTInspectableInterfaceDefinition(
                        interfaceId = IID.IInspectable,
                        methods = emptyList(),
                    ),
                ),
                defaultInterfaceId = IID.IInspectable,
                runtimeClassName = runtimeClassName,
                managedValue = value,
            )

        @PublishedApi
        internal fun findRegisteredInboundBinding(pointer: RawAddress): ManagedComInboundBinding? =
            platformTryWinRTProjectionInboundBinding(pointer.value)
                ?: findRegisteredExternalAliasBinding(pointer)

        internal fun isManagedVtablePointer(pointer: RawAddress): Boolean =
            SharedInspectableVtables.contains(pointer)

        private fun findRegisteredExternalAliasBinding(pointer: RawAddress): ManagedComInboundBinding? =
            if (externalPointerAliasCount.load() == 0) {
                null
            } else {
                externalAliasRegistry[PlatformAbi.pointerKey(pointer)]
            }

        private fun incrementExternalPointerAliasCount() {
            while (true) {
                val current = externalPointerAliasCount.load()
                if (externalPointerAliasCount.compareAndSet(current, current + 1)) {
                    return
                }
            }
        }

        private fun decrementExternalPointerAliasCount() {
            while (true) {
                val current = externalPointerAliasCount.load()
                check(current > 0) { "External pointer alias count underflow." }
                if (externalPointerAliasCount.compareAndSet(current, current - 1)) {
                    return
                }
            }
        }

        private fun findCallbackInboundBinding(pointer: RawAddress): ManagedComInboundBinding? =
            winRTProjectionInboundBinding(pointer.value)

        private fun findHost(pointer: RawAddress): WinRTInspectableComObject? =
            findCallbackInboundBinding(pointer)?.host

        private fun rawWordToCallbackValue(kind: ComAbiValueKind, word: Long): Any =
            when (kind) {
                ComAbiValueKind.Pointer -> RawAddress(word)
                ComAbiValueKind.Int8 -> word.toByte()
                ComAbiValueKind.Int16 -> word.toShort()
                ComAbiValueKind.Int32 -> word.toInt()
                ComAbiValueKind.Int64 -> word
                ComAbiValueKind.Float -> Float.fromBits(word.toInt())
                ComAbiValueKind.Double -> Double.fromBits(word)
                is ComAbiValueKind.Struct -> error("Struct callbacks use the compatibility callback path.")
            }

        internal fun invokeRawMethod(
            methodIndex: Int, thisWord: Long, arg0: Long, arg1: Long, arg2: Long, arg3: Long, arg4: Long, arg5: Long,
        ): Int {
            val binding = findCallbackInboundBinding(RawAddress(thisWord)) ?: return KnownHResults.E_POINTER.value
            val definition = binding.host.interfaceDefinition(thisWord - binding.interfaceObjectBaseWord)
            val method = definition.methods[methodIndex]
            method.managedRawWordHandler?.let { return it.invoke(binding.get(), arg0, arg1, arg2, arg3, arg4, arg5) }
            method.rawWordHandler?.let { return it.invoke(arg0, arg1, arg2, arg3, arg4, arg5, 0L) }
            return binding.host.invokeMethod(
                interfaceId = definition.interfaceId,
                methodIndex = methodIndex,
                method = method,
                rawArguments = method.signature.explicitParameterKinds.mapIndexed { index, kind ->
                    rawWordToCallbackValue(kind, rawComCallbackWord(index, arg0, arg1, arg2, arg3, arg4, arg5))
                },
            )
        }

        internal fun invokeQueryInterfaceCallback(
            thisPointer: RawAddress,
            interfaceIdPointer: RawAddress,
            resultPointer: RawAddress,
        ): Int = try {
            findHost(thisPointer)?.queryInterface(
                requestedInterfaceId = PlatformAbi.readGuid(interfaceIdPointer),
                resultPointer = resultPointer,
            ) ?: KnownHResults.E_POINTER.value
        } catch (error: Throwable) {
            winRTProjectionInboundFailure(error)
        }

        internal fun invokeQueryInterfaceCallbackByAbiWords(
            thisPointer: RawAddress,
            interfaceIdLowBits: Long,
            interfaceIdHighBits: Long,
            resultPointer: RawAddress,
        ): Int = try {
            findHost(thisPointer)?.queryInterfaceByAbiWords(
                requestedInterfaceLowBits = interfaceIdLowBits,
                requestedInterfaceHighBits = interfaceIdHighBits,
                resultPointer = resultPointer,
            ) ?: KnownHResults.E_POINTER.value
        } catch (error: Throwable) {
            winRTProjectionInboundFailure(error)
        }

        internal fun invokeAddRefCallback(thisPointer: RawAddress): Int =
            try {
                findHost(thisPointer)?.addBorrowedReferenceWithTrace() ?: 0
            } catch (error: Throwable) {
                platformSetErrorInfo(error)
                0
            }

        internal fun invokeReleaseCallback(thisPointer: RawAddress): Int =
            try {
                findHost(thisPointer)?.releaseReferenceWithTrace() ?: 0
            } catch (error: Throwable) {
                platformSetErrorInfo(error)
                0
            }
    }

    private object SharedInspectableVtables {
        private val scope = PlatformAbi.sharedScope()
        private val vtables = ConcurrentCacheMap<SharedVtableKey, RawAddress>()
        private val vtablePointers = ConcurrentCacheSet<Long>()
        private val methodCallbacks = ConcurrentCacheMap<SharedMethodCallbackKey, NativeCallbackHandle>()

        private val queryInterfaceCallback = platformCreateInspectableQueryInterfaceCallback()
        private val addRefCallback = platformCreateInspectableAddRefCallback()
        private val releaseCallback = platformCreateInspectableReleaseCallback()
        private val getIidsCallback =
            rawWordCallbackOf(IInspectableVftbl.GetIids) { thisWord, countWord, idsWord, _, _, _, _ ->
                findHost(RawAddress(thisWord))?.getIids(
                    countOut = RawAddress(countWord),
                    idsOut = RawAddress(idsWord),
                ) ?: KnownHResults.E_POINTER.value
            }
        private val getRuntimeClassNameCallback =
            rawWordCallbackOf(IInspectableVftbl.GetRuntimeClassName) { thisWord, resultWord, _, _, _, _, _ ->
                findHost(RawAddress(thisWord))?.getRuntimeClassName(RawAddress(resultWord))
                    ?: KnownHResults.E_POINTER.value
            }
        // Configuration is cached for the process. Select tracing once with the
        // shared vtable; the fixed BaseTrust ABI needs no managed callback otherwise.
        private val getTrustLevelCallback = if (FeatureSwitches.traceCcw) {
            rawWordCallbackOf(IInspectableVftbl.GetTrustLevel) { _, resultWord, _, _, _, _, _ ->
                if (FeatureSwitches.traceCcw) println("winrt-ccw: GetTrustLevel trustLevel=0")
                PlatformAbi.writeInt32(RawAddress(resultWord), 0)
                KnownHResults.S_OK.value
            }
        } else null
        private val getTrustLevelPointer = getTrustLevelCallback?.pointer ?: platformManagedComBaseTrustEntry()

        fun getOrCreate(definition: WinRTInspectableInterfaceDefinition): RawAddress =
            vtables.computeIfAbsent(SharedVtableKey.from(definition)) { key ->
                val vtable = PlatformAbi.allocatePointerArray(scope, key.firstCustomSlot + key.methodSignatures.size)
                PlatformAbi.writePointerAt(vtable, IUnknownVftblSlots.QueryInterface, queryInterfaceCallback.pointer)
                PlatformAbi.writePointerAt(vtable, IUnknownVftblSlots.AddRef, addRefCallback.pointer)
                PlatformAbi.writePointerAt(vtable, IUnknownVftblSlots.Release, releaseCallback.pointer)
                if (key.baseKind == WinRTComInterfaceBaseKind.IInspectable) {
                    PlatformAbi.writePointerAt(vtable, IInspectableVftblSlots.GetIids, getIidsCallback.pointer)
                    PlatformAbi.writePointerAt(vtable, IInspectableVftblSlots.GetRuntimeClassName, getRuntimeClassNameCallback.pointer)
                    PlatformAbi.writePointerAt(vtable, IInspectableVftblSlots.GetTrustLevel, getTrustLevelPointer)
                }
                key.methodSignatures.forEachIndexed { index, signature ->
                    PlatformAbi.writePointerAt(
                        vtable,
                        key.firstCustomSlot + index,
                        key.methodEntryPoints[index] ?: methodEntry(index, signature),
                    )
                }
                vtable.also { pointer -> vtablePointers.add(pointer.value) }
            }

        fun contains(pointer: RawAddress): Boolean = pointer.value in vtablePointers

        private fun methodEntry(index: Int, signature: ComMethodSignature): RawAddress {
            val entry = platformManagedComPointerMethodEntry(index, signature)
            return if (!PlatformAbi.isNull(entry)) entry else methodCallback(SharedMethodCallbackKey(index, signature)).pointer
        }

        private fun methodCallback(key: SharedMethodCallbackKey): NativeCallbackHandle =
            methodCallbacks.computeIfAbsent(key) {
                if (key.signature.supportsRawWordCallback()) {
                    rawWordCallbackOf(key.signature) { thisWord, arg0, arg1, arg2, arg3, arg4, arg5 ->
                        invokeRawMethod(key.methodIndex, thisWord, arg0, arg1, arg2, arg3, arg4, arg5)
                    }
                } else {
                    callbackOf(key.signature) { args ->
                        val receiver = args[0] as RawAddress
                        val binding = findCallbackInboundBinding(receiver) ?: return@callbackOf KnownHResults.E_POINTER.value
                        val offset = receiver.value - binding.interfaceObjectBaseWord
                        val definition = binding.host.interfaceDefinition(offset)
                        binding.host.invokeMethod(
                            interfaceId = definition.interfaceId,
                            methodIndex = key.methodIndex,
                            method = definition.methods[key.methodIndex],
                            rawArguments = args.drop(1),
                        )
                    }
                }
            }

        private fun rawWordCallbackOf(
            signature: ComMethodSignature,
            callback: ComRawWordCallback,
        ): NativeCallbackHandle = ComAbiInteropBridge.createRawWordComMethodCallback(signature, callback)

        private fun callbackOf(
            signature: ComMethodSignature,
            callback: (List<Any?>) -> Int,
        ): NativeCallbackHandle = ComAbiInteropBridge.createComMethodCallback(signature, callback)

    }

    private data class SharedVtableKey(
        val baseKind: WinRTComInterfaceBaseKind,
        val methodSignatures: List<ComMethodSignature>,
        val methodEntryPoints: List<RawAddress?>,
    ) {
        val firstCustomSlot: Int
            get() = when (baseKind) {
                WinRTComInterfaceBaseKind.IUnknown -> IUnknownVftblSlots.Release + 1
                WinRTComInterfaceBaseKind.IInspectable -> IInspectableVftblSlots.FirstCustom
            }

        companion object {
            fun from(definition: WinRTInspectableInterfaceDefinition): SharedVtableKey =
                SharedVtableKey(
                    baseKind = definition.baseKind,
                    methodSignatures = definition.methods.map { method -> method.signature },
                    methodEntryPoints = definition.methods.map { method -> method.abiEntryPoint },
                )
        }
    }

    private data class SharedMethodCallbackKey(
        val methodIndex: Int,
        val signature: ComMethodSignature,
    )

}

@PublishedApi
internal fun winRTProjectionInboundFailure(error: Throwable): Int {
    platformSetErrorInfo(error)
    return platformHResultFromThrowable(error).value
}

internal fun rawComCallbackWord(
    index: Int,
    arg0: Long,
    arg1: Long,
    arg2: Long,
    arg3: Long,
    arg4: Long,
    arg5: Long,
): Long = when (index) {
    0 -> arg0
    1 -> arg1
    2 -> arg2
    3 -> arg3
    4 -> arg4
    5 -> arg5
    else -> error("Raw-word COM callback index $index exceeds the supported arity.")
}
