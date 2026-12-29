package io.github.composefluent.winrt.runtime

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking

/**
 * Common owner of the XAML reference-tracker manager protocol.
 *
 * CsWinRT delegates this responsibility to CLR `ComWrappers`/`TrackerObjectManager`. Kotlin's
 * collectors do not expose CLR dependent handles or GC callouts. During a XAML-requested walk,
 * each RCW therefore owns ordinary managed references to its discovered targets. Global tracker
 * pins are removed only after these edges are published, while XAML still locks its native graph.
 * After restoring the pins we discard the temporary edges before unlocking. Ordinary
 * collections outside this protocol stay conservative.
 * Native collection waits for cleaners, so COM releases are deferred until the XAML lock is gone.
 */
internal object ReferenceTrackerManager {
    private val lock = PlatformLock()
    private val graph = ReferenceTrackerGraph()

    // Each registration represents one generation. Two pending owners can have the same COM address.
    private var disconnectedReleases = linkedMapOf<ReferenceTrackerRegistration, RawComObjectReferenceSupport>()
    private val finalizerReleases = FinalizerReleaseQueue(lock)
    internal val isCollecting: Boolean get() = PlatformFinalization.tracking
    private var currentSource: ReferenceTrackerSource? = null
    private var managerPointer: RawComPtr = PlatformAbi.nullComPtr
    private var installingThread = 0L
    // Only contended registrations need a notification. A null key denotes manager installation.
    private val waiters = mutableMapOf<ReferenceTrackerGraph.Entry?, CompletableDeferred<Unit>>()

    private fun waiter(entry: ReferenceTrackerGraph.Entry?, owner: Long): CompletableDeferred<Unit> {
        check(owner != platformCurrentThreadToken()) { "Reentrant registration of an uncommitted reference tracker" }
        return waiters.getOrPut(entry) { CompletableDeferred() }
    }

    @kotlin.concurrent.Volatile
    internal var isGlobalPeggingEnabled: Boolean = true
        private set

    internal fun registerTarget(target: ManagedComHostState) {
        lock.withLock { graph.register(target) }
    }

    internal fun unregisterTarget(target: ManagedComHostState) {
        lock.withLock { graph.unregister(target) }
    }

    fun attach(registration: ReferenceTrackerRegistration) {
        val trackerPointer = registration.pointer
        ensureManager(trackerPointer)
        val entry = prepareConnect(registration) ?: return
        val context = currentContextTokenKey()
        var connected = false
        try {
            invokeTracker(trackerPointer, ReferenceTrackerVftblSlots.ConnectFromTrackerSource)
            connected = true
        } finally {
            lock.withLock {
                graph.finishConnect(entry, registration, context, connected)
                waiters.remove(entry)
            }?.complete(Unit)
        }
    }

    private fun prepareConnect(registration: ReferenceTrackerRegistration): ReferenceTrackerGraph.Entry? {
        while (true) {
            val completion = lock.withLock {
                val entry = graph.lookup(registration)
                if (entry?.connected == true) {
                    entry.add(registration)
                    return null
                }
                if (entry == null || entry.connectingThread == 0L) return graph.prepareConnect(registration)
                waiter(entry, entry.connectingThread)
            }
            // A racing wrapper must recheck the generation after either commit or rollback.
            runBlocking { completion.await() }
        }
    }

    /** True transfers responsibility to the host or a deferred return. False leaves it with the caller. */
    fun detach(
        registration: ReferenceTrackerRegistration,
        owner: RawComObjectReferenceSupport,
        origin: ComReleaseOrigin,
    ): Boolean {
        val entry = lock.withLock {
            val entry = graph.detach(registration) ?: return@withLock null
            // Disconnect can synchronously ask the host to complete all pending releases.
            disconnectedReleases[registration] = owner
            entry
        } ?: return false
        if (entry.connected) {
            try {
                invokeTracker(entry.pointer, ReferenceTrackerVftblSlots.DisconnectFromTrackerSource)
            } catch (failure: Throwable) {
                // A failed disconnect promises no later host flush. A reentrant flush
                // may already have taken this generation, including on the error path.
                val unclaimed = lock.withLock { disconnectedReleases.remove(registration) }
                if (unclaimed != null) failure.attemptRelease {
                    if (!deferDisconnectedRelease(unclaimed)) unclaimed.completeDisconnectedRelease()
                }
                throw failure
            }
        }
        if (origin == ComReleaseOrigin.Finalizer) {
            // A host flush can expedite finalization. A cleaner that has already run must also
            // complete its own release if the host never requests a flush. Claim it once,
            // then respect the same tracking barrier as every other finalizer.
            val claimed = lock.withLock { disconnectedReleases.remove(registration) } ?: return true
            // The normal cleaner path already reached its apartment. Only a new walk
            // between disconnect and claim needs to redispatch the actual return.
            return deferDisconnectedRelease(claimed)
        }
        return true
    }

    private fun deferDisconnectedRelease(owner: RawComObjectReferenceSupport): Boolean =
        enqueueRelease { it.add { owner.completeDisconnectedRelease() } }

    fun releaseDisconnectedReferenceSources() {
        val releases = lock.withLock {
            if (disconnectedReleases.isEmpty()) return
            disconnectedReleases.values.also { disconnectedReleases = linkedMapOf() }
        }
        var failure: Throwable? = null
        for (owner in releases) failure = failure.attemptRelease { owner.completeDisconnectedRelease() }
        failure?.let { throw it }
    }

    internal fun deferFinalizerRelease(release: FinalizerRelease): Boolean = enqueueRelease { it.add(release) }

    internal fun deferAgilePointer(pointer: RawAddress): Boolean = enqueueRelease { it.add(pointer) }

    internal fun deferOwnerRelease(
        owner: RawComObjectReferenceSupport,
        origin: ComReleaseOrigin,
    ): Boolean = enqueueRelease { it.add { owner.releaseInContext(origin) } }

    private inline fun enqueueRelease(enqueue: (FinalizerReleaseBatch) -> Unit): Boolean {
        // The decision linearizes at this read, just as the old locked false read
        // did: actual Release always runs outside the manager lock. Most objects
        // close outside a XAML tracking walk and need not serialize here at all.
        if (!isCollecting) return false
        return lock.withLock {
            if (!isCollecting) return@withLock false
            enqueue(finalizerReleases.batch())
            true
        }
    }

    internal fun clearForTests() {
        releaseDisconnectedReferenceSources()
        disconnectSources { true }
        val previous = lock.withLock {
            graph.clearForTests()
            managerPointer.also { managerPointer = PlatformAbi.nullComPtr }
        }
        if (!PlatformAbi.isNull(previous)) WinRTPlatformApi.releaseRaw(previous.asRawAddress())
    }

    private fun ensureManager(trackerPointer: RawComPtr) {
        while (true) {
            val completion = lock.withLock {
                if (!PlatformAbi.isNull(managerPointer)) return
                if (installingThread != 0L) return@withLock waiter(null, installingThread)
                installingThread = platformCurrentThreadToken()
                null
            } ?: break
            runBlocking { completion.await() }
        }
        // GetReferenceTrackerManager, host creation and SetReferenceTrackerHost can each
        // reenter the runtime. The host must not see a partially installed manager.
        var installed = PlatformAbi.nullComPtr
        try {
            val candidate = queryTrackerManager(trackerPointer)
            try {
                // The manager owns this host's baseline for the process lifetime.
                // A COM consumer retaining this input takes its own reference.
                val host = referenceTrackerHost.borrowCachedInterfacePointer(IID.IReferenceTrackerHost)
                checkSucceeded(
                    ComVtableInvoker.invokeArgs(
                        candidate,
                        ReferenceTrackerManagerVftblSlots.SetReferenceTrackerHost,
                        host,
                    ),
                )
            } catch (failure: Throwable) {
                failure.attemptRelease { WinRTPlatformApi.releaseRaw(candidate.asRawAddress()) }
                throw failure
            }
            installed = candidate
        } finally {
            lock.withLock {
                managerPointer = installed
                installingThread = 0L
                waiters.remove(null)
            }?.complete(Unit)
        }
    }

    private fun queryTrackerManager(trackerPointer: RawComPtr): RawComPtr =
        PlatformAbi.confinedScope().use { scope ->
            val resultOut = PlatformAbi.allocatePointerSlot(scope)
            PlatformAbi.writePointer(resultOut, PlatformAbi.nullPointer)
            val hr = ComVtableInvoker.invokeArgs(
                trackerPointer,
                ReferenceTrackerVftblSlots.GetReferenceTrackerManager,
                resultOut,
            )
            val pointer = PlatformAbi.readPointer(resultOut)
            if (hr < 0) throwOwnedInterfaceResultFailure(hr, pointer, "IReferenceTracker.GetReferenceTrackerManager")
            pointer
                .takeUnless(PlatformAbi::isNull)
                ?.let({ it.asRawComPtr() })
                ?: throw WinRTNullReferenceException(
                    "IReferenceTracker.GetReferenceTrackerManager returned a null pointer.",
                    KnownHResults.E_POINTER,
                )
        }

    internal fun collect() = collect(afterRetirement = false)

    /** Called after an accepted UI dispatch has finished retiring content, never by a cleaner. */
    internal fun afterContentRetired(enqueue: ((() -> Unit) -> Boolean)? = null) {
        try {
            collect(afterRetirement = true)
        } finally {
            // Also service cleaners when pressure was below the threshold for a new walk.
            DeferredContextActions.drainCurrentContext(enqueue)
        }
    }

    private fun collect(afterRetirement: Boolean) {
        var walk = ReferenceTrackerSchedule.Walk.Host
        var completedWalk = false
        val manager = lock.withLock {
            if (isCollecting || PlatformAbi.isNull(managerPointer)) return
            walk = graph.begin(afterRetirement) ?: return
            PlatformFinalization.tracking = true
            managerPointer
        }
        try {
            val started = ComVtableInvoker.invoke(manager, ReferenceTrackerManagerVftblSlots.ReferenceTrackingStarted)
            // A manager can decline an unsolicited walk. Nothing has been unpinned yet.
            // Host-initiated requests must still report all protocol errors to the caller.
            if (afterRetirement && started < 0) return
            checkSucceeded(started)
            var walkFailed = true
            try {
                try {
                    walkFailed = !walkTrackerSources()
                } finally {
                    val completed = ComVtableInvoker.invokeArgs(
                        manager,
                        ReferenceTrackerManagerVftblSlots.FindTrackerTargetsCompleted,
                        if (walkFailed) 1 else 0,
                    )
                    if (afterRetirement && completed < 0) walkFailed = true else checkSucceeded(completed)
                }
                if (!walkFailed) {
                    // XAML may peg roots during FindTrackerTargetsCompleted. Only now can
                    // a voluntary retirement tell whether dropping global pins could help.
                    // A racing ownership change can postpone a review, never prove death.
                    if (unpegForCollection(afterRetirement)) {
                        PlatformFinalization.collectForReferenceTracking()
                    }
                    // A normal platform collection may already have cleared sources.
                    disconnectCollectedSources()
                }
            } finally {
                try {
                    // Restore the current membership, including any racing peg changes.
                    if (!isGlobalPeggingEnabled) setGlobalPegging(true)
                    // Includes partial publication on a failed or declined target walk.
                    // Never drop the only edge if restoring the native pins itself fails.
                    lock.withLock { graph.releaseWalkEdges() }
                } finally {
                    checkSucceeded(
                        ComVtableInvoker.invoke(manager, ReferenceTrackerManagerVftblSlots.ReferenceTrackingCompleted),
                    )
                }
            }
            completedWalk = !walkFailed
        } finally {
            val releases = lock.withLock {
                graph.finish(walk, completedWalk)
                PlatformFinalization.tracking = false
                finalizerReleases.detach()
            }
            // A failed release must not strand the other references queued by this collection.
            try {
                finalizerReleases.drain(releases)
            } finally {
                // Finalizers avoid crossing apartments while Native GC waits for them.
                // Host requests flush synchronously. Only a UI retirement may yield after
                // the entire protocol and all explicit releases have completed.
                if (!afterRetirement) drainDeferredComReleasesForCurrentContext()
            }
        }
    }

    private fun unpegForCollection(afterRetirement: Boolean): Boolean {
        // The host always requests a collection, including when there are no targets.
        if (!afterRetirement) {
            setGlobalPegging(false)
            return true
        }
        var unpegged = false
        for (target in lock.withLock { graph.targetSnapshot() }) {
            if (!target.needsTrackerCollection()) continue
            if (!unpegged) {
                isGlobalPeggingEnabled = false
                unpegged = true
            }
            target.updateTrackerRoot()
        }
        return unpegged
    }

    private fun setGlobalPegging(enabled: Boolean) {
        isGlobalPeggingEnabled = enabled
        lock.withLock { graph.targetSnapshot() }.forEach { it.updateTrackerRoot() }
    }

    private fun walkTrackerSources(): Boolean {
        val snapshot = lock.withLock { graph.connectedSnapshot() }
        if (snapshot.isEmpty()) return true
        // Scratch storage belongs to this walk only. The graph retains weak source links,
        // never the targets discovered by the callback.
        val scratch = ReferenceTrackerSource()
        // The process-owned callback is a borrowed COM input throughout this walk.
        // Projecting it would enqueue its own cleanup in every collection.
        val callback = findReferenceTargetsCallback.borrowCachedInterfacePointer(IID.IFindReferenceTargetsCallback)
        for (entry in snapshot) {
            val claimed = lock.withLock {
                if (!graph.isConnected(entry)) return@withLock false
                val primary = entry.liveSource()
                scratch.reset(primary)
                currentSource = if (primary == null) null else scratch
                true
            }
            if (!claimed) continue
            try {
                if (ComVtableInvoker.invokeArgs(
                        entry.pointer,
                        ReferenceTrackerVftblSlots.FindTrackerTargets,
                        callback,
                    ) < 0
                ) return false
                if (scratch.firstTarget != null) lock.withLock { graph.publish(entry, scratch) }
            } finally {
                currentSource = null
                scratch.reset()
            }
        }
        // No local owning source or target may remain in the collecting stack frame.
        return true
    }

    private fun disconnectCollectedSources() {
        disconnectSources { entry ->
            if (entry.liveSource() != null) return@disconnectSources false
            enqueueCollectedTrackerOwners(entry, finalizerReleases.batch())
            true
        }
    }

    private fun disconnectCurrentThread() {
        val contextTokenKey = currentContextTokenKey()
        disconnectSources { it.contextTokenKey == contextTokenKey }
    }

    // Disconnect can close this owner, remove a later entry or connect a new owner at
    // the same address. Claim just this generation and never dispatch while iterating the map.
    private inline fun disconnectSources(matches: (ReferenceTrackerGraph.Entry) -> Boolean) {
        val snapshot = lock.withLock { graph.connectedSnapshot() }
        for (entry in snapshot) {
            val claimed = lock.withLock { graph.isConnected(entry) && matches(entry) && graph.claimDisconnect(entry) }
            if (!claimed) continue
            try {
                invokeTracker(entry.pointer, ReferenceTrackerVftblSlots.DisconnectFromTrackerSource)
            } catch (failure: Throwable) {
                lock.withLock { graph.disconnectFailed(entry) }
                throw failure
            }
        }
    }

    private fun getTrackerTarget(
        unknown: RawAddress,
        resultOut: RawAddress,
    ): Int {
        if (PlatformAbi.isNull(resultOut)) return KnownHResults.E_POINTER.value
        PlatformAbi.writePointer(resultOut, PlatformAbi.nullPointer)
        if (PlatformAbi.isNull(unknown)) return KnownHResults.E_INVALIDARG.value

        platformTryWinRTProjectionInboundBinding(unknown.value)?.host?.let { host ->
            return writeTrackerTarget(resultOut, host.acquireReference(IID.IReferenceTrackerTarget))
        }

        val identity = WinRTPlatformApi.queryInterfaceRaw(unknown, IID.IUnknown)
        if (identity.hResultValue < 0) return identity.hResultValue
        if (PlatformAbi.isNull(identity.pointer)) return KnownHResults.E_NOINTERFACE.value
        return try {
            val proxy = ComWrappersSupport.createRcwForComObject(identity.pointer)
                ?: return KnownHResults.E_NOINTERFACE.value
            writeTrackerTarget(resultOut, ComWrappersSupport.acquireReferenceTrackerTargetForObject(proxy))
        } finally {
            WinRTPlatformApi.releaseRaw(identity.pointer)
        }
    }

    private fun writeTrackerTarget(resultOut: RawAddress, owned: RawAddress): Int {
        ComWrappersSupport.withProjectionFailureCleanup(owned) { PlatformAbi.writePointer(resultOut, owned) }
        return KnownHResults.S_OK.value
    }

    private fun invokeTracker(
        trackerPointer: RawComPtr,
        slot: Int,
    ) {
        checkSucceeded(ComVtableInvoker.invoke(trackerPointer, slot))
    }

    private fun checkSucceeded(hResultValue: Int) {
        WinRTPlatformApi.checkSucceededRaw(hResultValue)
    }

    private fun currentContextTokenKey(): Long =
        runCatching { PlatformAbi.pointerKey(Context.getContextToken()) }.getOrDefault(0L)

    private val referenceTrackerHost: WinRTInspectableComObject by lazy {
        WinRTInspectableComObject(
            interfaceDefinitions = listOf(
                WinRTInspectableInterfaceDefinition(
                    interfaceId = IID.IReferenceTrackerHost,
                    baseKind = WinRTComInterfaceBaseKind.IUnknown,
                    methods = listOf(
                        WinRTInspectableMethodDefinition(ComMethodSignatures.HResult_Int32) { _, _ ->
                            collect()
                            KnownHResults.S_OK.value
                        },
                        WinRTInspectableMethodDefinition(ComMethodSignatures.HResult) { _, _ ->
                            releaseDisconnectedReferenceSources()
                            KnownHResults.S_OK.value
                        },
                        WinRTInspectableMethodDefinition(ComMethodSignatures.HResult) { _, _ ->
                            disconnectCurrentThread()
                            KnownHResults.S_OK.value
                        },
                        WinRTInspectableMethodDefinition(ComMethodSignatures.HResult_Ptr_Ptr) { _, args ->
                            getTrackerTarget(args[0] as RawAddress, args[1] as RawAddress)
                        },
                        WinRTInspectableMethodDefinition(ComMethodSignatures.HResult_Int64) { _, _ ->
                            KnownHResults.S_OK.value
                        },
                        WinRTInspectableMethodDefinition(ComMethodSignatures.HResult_Int64) { _, _ ->
                            KnownHResults.S_OK.value
                        },
                    ),
                ),
                unknownInterfaceDefinition,
            ),
            defaultInterfaceId = IID.IReferenceTrackerHost,
        )
    }

    private val findReferenceTargetsCallback: WinRTInspectableComObject by lazy {
        WinRTInspectableComObject(
            interfaceDefinitions = listOf(
                WinRTInspectableInterfaceDefinition(
                    interfaceId = IID.IFindReferenceTargetsCallback,
                    baseKind = WinRTComInterfaceBaseKind.IUnknown,
                    methods = listOf(
                        WinRTInspectableMethodDefinition(ComMethodSignatures.HResult_Ptr) { _, args ->
                            val pointer = args[0] as RawAddress
                            if (PlatformAbi.isNull(pointer)) {
                                KnownHResults.E_POINTER.value
                            } else {
                                val target = WinRTInspectableComObject.findManagedValue(pointer)
                                if (target == null) {
                                    KnownHResults.S_FALSE.value
                                } else {
                                    currentSource?.add(target)
                                    KnownHResults.S_OK.value
                                }
                            }
                        },
                    ),
                ),
                unknownInterfaceDefinition,
            ),
            defaultInterfaceId = IID.IFindReferenceTargetsCallback,
        )
    }

    private val unknownInterfaceDefinition = WinRTInspectableInterfaceDefinition(
        interfaceId = IID.IUnknown,
        baseKind = WinRTComInterfaceBaseKind.IUnknown,
        methods = emptyList(),
    )

    internal const val GRAPH_GROWTH_BUDGET = ReferenceTrackerSchedule.GROWTH_BUDGET
}

/** How this owner obtained its tracker-source notification for the instance pointer. */
internal enum class TrackerObjectReference { Register, Inherit, None }

/** Shared by the manager and the RCW cleaner. Only the RCW itself may retain the source's target graph. */
internal class ReferenceTrackerRegistration(
    val pointer: RawComPtr,
    val source: PlatformManagedWeakReference<ReferenceTrackerSource>,
    val ownsPointer: Boolean,
    val tracksObjectReference: Boolean,
)

/** Only the RCW owns this link. Neither its cleaner nor the tracker registry owns the graph. */
internal open class ReferenceTrackerSource {
    var firstTarget: Any? = null
        private set
    var otherTargets: MutableList<Any>? = null
        private set

    // Only the walk scratch borrows storage, while global pins still protect
    // targets. Detaching one alias must never clear another alias's edges.
    fun reset(previous: ReferenceTrackerSource? = null) {
        firstTarget = null
        otherTargets = previous?.otherTargets?.also { it.clear() }
    }

    fun adopt(edges: ReferenceTrackerSource) {
        firstTarget = edges.firstTarget
        otherTargets = edges.otherTargets?.takeUnless { it.isEmpty() }
    }

    // Alias removal uses reset() and must leave the other aliases untouched.
    // Only the end of a whole walk can clear shared overflow storage in place.
    fun finishWalk() {
        firstTarget = null
        otherTargets?.clear()
    }

    fun add(target: Any) {
        if (firstTarget == null) {
            firstTarget = target
        } else if (target !== firstTarget) {
            val rest = otherTargets ?: ArrayList<Any>(2).also { otherTargets = it }
            rest.add(target)
        }
    }
}
