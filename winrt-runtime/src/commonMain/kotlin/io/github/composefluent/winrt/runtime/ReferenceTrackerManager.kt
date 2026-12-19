package io.github.composefluent.winrt.runtime

/**
 * Common owner of the XAML reference-tracker manager protocol.
 *
 * CsWinRT delegates this responsibility to CLR `ComWrappers`/`TrackerObjectManager`. Kotlin's
 * collectors do not expose CLR dependent handles or GC callouts. During a XAML-requested walk,
 * each RCW therefore owns ordinary managed references to its discovered targets. Global tracker
 * pins are removed only after these edges are published, while XAML still locks its native graph.
 * Pins are restored before unlocking; ordinary collections outside this protocol stay conservative.
 * Native collection waits for cleaners, so COM releases are deferred until the XAML lock is gone.
 */
internal object ReferenceTrackerManager {
    private val lock = PlatformLock()
    private val trackers = linkedMapOf<Long, TrackerEntry>()
    private val targets = mutableSetOf<ManagedComHostState>()
    // A host request is unconditional. At an asynchronous retirement boundary, also
    // consider the amount of *new and still outstanding* cross-heap work. Counting
    // identity registrations here avoids a probe, allocation or lock on ordinary ABI calls.
    private var remainingGrowthBudget = GRAPH_GROWTH_BUDGET
    private var lastGraphSize = 0L

    private fun countAddition() {
        if (remainingGrowthBudget > 0) remainingGrowthBudget--
    }

    // Each registration represents one generation. Two pending owners can have the same COM address.
    private val disconnectedReleases = linkedMapOf<ReferenceTrackerRegistration, RawComObjectReferenceSupport>()
    private val finalizerReleases = mutableListOf<() -> Unit>()
    internal val isCollecting: Boolean get() = PlatformFinalization.tracking
    private var currentSource: ReferenceTrackerSource? = null
    private var managerPointer: RawComPtr = PlatformAbi.nullComPtr

    @kotlin.concurrent.Volatile
    internal var isGlobalPeggingEnabled: Boolean = true
        private set

    internal fun registerTarget(target: ManagedComHostState) {
        lock.withLock { if (targets.add(target)) countAddition() }
    }

    internal fun unregisterTarget(target: ManagedComHostState) {
        lock.withLock { targets -= target }
    }

    fun attach(registration: ReferenceTrackerRegistration) {
        val trackerPointer = registration.pointer
        ensureManager(trackerPointer)
        val key = PlatformAbi.pointerKey(trackerPointer.asRawAddress())
        var connect = false
        lock.withLock {
            val entry = trackers.getOrPut(key) {
                countAddition()
                TrackerEntry(pointer = trackerPointer, contextTokenKey = currentContextTokenKey())
            }
            if (!entry.connected) {
                entry.connected = true
                connect = true
            }
            entry.registrations.add(registration)
        }
        if (!connect) return
        try {
            invokeTracker(trackerPointer, ReferenceTrackerVftblSlots.ConnectFromTrackerSource)
        } catch (failure: Throwable) {
            // An unpublished wrapper must not strand its registration (or a raw
            // pointer to it) in the next walk. Preserve any reentrant registrations.
            lock.withLock {
                val entry = trackers[key]
                if (entry != null && entry.registrations.remove(registration)) {
                    if (entry.registrations.isEmpty()) trackers.remove(key)
                    else entry.connected = false
                }
            }
            throw failure
        }
    }

    /** True transfers responsibility to the host or a deferred return. False leaves it with the caller. */
    fun detach(
        registration: ReferenceTrackerRegistration,
        owner: RawComObjectReferenceSupport,
        origin: ComReleaseOrigin,
    ): Boolean {
        val key = PlatformAbi.pointerKey(registration.pointer.asRawAddress())
        val entry = lock.withLock {
            val entry = trackers[key] ?: return@withLock null
            if (!entry.registrations.remove(registration)) return@withLock null
            // A closed wrapper can itself remain reachable. Drop only its edge to
            // the shared target list; the other interfaces still need the contents.
            registration.source.get()?.targets = null
            if (entry.registrations.isNotEmpty()) return@withLock null
            trackers.remove(key)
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
        enqueueRelease { { owner.completeDisconnectedRelease() } }

    fun releaseDisconnectedReferenceSources() {
        val releases = lock.withLock {
            disconnectedReleases.values.toList().also { disconnectedReleases.clear() }
        }
        var failure: Throwable? = null
        for (owner in releases) failure = failure.attemptRelease { owner.completeDisconnectedRelease() }
        failure?.let { throw it }
    }

    private fun releaseAll(releases: List<() -> Unit>) {
        var failure: Throwable? = null
        releases.forEach { release ->
            runCatching(release).onFailure { error ->
                failure?.addSuppressed(error) ?: run { failure = error }
            }
        }
        failure?.let { throw it }
    }

    internal fun deferFinalizerRelease(release: () -> Unit): Boolean = enqueueRelease { release }

    internal fun deferOwnerRelease(
        owner: RawComObjectReferenceSupport,
        origin: ComReleaseOrigin,
    ): Boolean = enqueueRelease { { owner.releaseInContext(origin) } }

    private inline fun enqueueRelease(createAction: () -> () -> Unit): Boolean {
        // The decision linearizes at this read, just as the old locked false read
        // did: actual Release always runs outside the manager lock. Most objects
        // close outside a XAML tracking walk and need not serialize here at all.
        if (!isCollecting) return false
        return lock.withLock {
            if (!isCollecting) return@withLock false
            finalizerReleases += createAction()
            true
        }
    }

    internal fun clearForTests() {
        releaseDisconnectedReferenceSources()
        lock.withLock {
            trackers.values.forEach { entry ->
                if (entry.connected) {
                    invokeTracker(entry.pointer, ReferenceTrackerVftblSlots.DisconnectFromTrackerSource)
                }
            }
            trackers.clear()
            remainingGrowthBudget = GRAPH_GROWTH_BUDGET
            lastGraphSize = targets.size.toLong()
            if (!PlatformAbi.isNull(managerPointer)) {
                WinRTPlatformApi.releaseRaw(managerPointer.asRawAddress())
                managerPointer = PlatformAbi.nullComPtr
            }
        }
    }

    private fun ensureManager(trackerPointer: RawComPtr) {
        lock.withLock {
            if (!PlatformAbi.isNull(managerPointer)) {
                return@withLock
            }
            val candidate = queryTrackerManager(trackerPointer)
            try {
                referenceTrackerHost.createReference(IID.IReferenceTrackerHost).use { host ->
                    checkSucceeded(
                        ComVtableInvoker.invokeArgs(
                            candidate,
                            ReferenceTrackerManagerVftblSlots.SetReferenceTrackerHost,
                            host.pointer,
                        ),
                    )
                }
                managerPointer = candidate
            } catch (failure: Throwable) {
                WinRTPlatformApi.releaseRaw(candidate.asRawAddress())
                throw failure
            }
        }
    }

    private fun queryTrackerManager(trackerPointer: RawComPtr): RawComPtr =
        PlatformAbi.confinedScope().use { scope ->
            val resultOut = PlatformAbi.allocatePointerSlot(scope)
            checkSucceeded(
                ComVtableInvoker.invokeArgs(
                    trackerPointer,
                    ReferenceTrackerVftblSlots.GetReferenceTrackerManager,
                    resultOut,
                ),
            )
            PlatformAbi.readPointer(resultOut)
                .takeUnless(PlatformAbi::isNull)
                ?.let({ it.asRawComPtr() })
                ?: throw WinRTNullReferenceException(
                    "IReferenceTracker.GetReferenceTrackerManager returned a null pointer.",
                    KnownHResults.E_POINTER,
                )
        }

    internal fun collect() = collect(afterRetirement = false)

    /** Called after an accepted UI dispatch has finished retiring content, never by a cleaner. */
    internal fun afterContentRetired() = collect(afterRetirement = true)

    private fun collect(afterRetirement: Boolean) {
        var earlyHostRequest = false
        var extraBudget = 0
        val manager = lock.withLock {
            if (isCollecting || PlatformAbi.isNull(managerPointer)) return
            if (afterRetirement) {
                if (remainingGrowthBudget != 0 || trackers.isEmpty() || targets.isEmpty()) return
                val growth = trackers.size.toLong() + targets.size - lastGraphSize
                if (growth < GRAPH_GROWTH_BUDGET / 2) return
            }
            // If XAML is walking this graph well before the fallback is due, give
            // the host more room to do so again. Never carry unused budget forward.
            earlyHostRequest = !afterRetirement && remainingGrowthBudget > GRAPH_GROWTH_BUDGET / 2
            remainingGrowthBudget = GRAPH_GROWTH_BUDGET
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
                    // Unlike CLR dependent handles, Kotlin owns the edges on each RCW. Only
                    // remove global pins after every edge and every XAML root peg is published.
                    setGlobalPegging(false)
                    PlatformFinalization.collectForReferenceTracking()
                    disconnectCollectedSources()
                }
            } finally {
                try {
                    setGlobalPegging(true)
                } finally {
                    checkSucceeded(
                        ComVtableInvoker.invoke(manager, ReferenceTrackerManagerVftblSlots.ReferenceTrackingCompleted),
                    )
                }
            }
            // Only a completed host walk earns this one-time extension.
            if (earlyHostRequest && !walkFailed) extraBudget = GRAPH_GROWTH_BUDGET / 2
        } finally {
            val releases = lock.withLock {
                // Disconnect is synchronous but the platform cleaners may not have
                // removed their registrations yet. Exclude those dead sources.
                lastGraphSize = targets.size.toLong() + trackers.values.count { it.connected }
                if (remainingGrowthBudget > 0) remainingGrowthBudget += extraBudget
                PlatformFinalization.tracking = false
                finalizerReleases.toList().also { finalizerReleases.clear() }
            }
            // A failed release must not strand the other references queued by this collection.
            try {
                releaseAll(releases)
            } finally {
                // Finalizers avoid crossing apartments while Native GC waits for them.
                // XAML has unlocked its graph; release this apartment's queued owners now.
                drainDeferredComReleasesForCurrentContext()
            }
        }
    }

    private fun setGlobalPegging(enabled: Boolean) {
        isGlobalPeggingEnabled = enabled
        val snapshot = lock.withLock { targets.toList() }
        snapshot.forEach { it.updateTrackerRoot() }
    }

    private fun walkTrackerSources(): Boolean {
        val snapshot = lock.withLock { trackers.values.filter(TrackerEntry::connected) }
        val sources = ArrayList<ReferenceTrackerSource>()
        findReferenceTargetsCallback.createReference(IID.IFindReferenceTargetsCallback).use { callback ->
            for (entry in snapshot) {
                lock.withLock { entry.registrations.mapNotNullTo(sources) { it.source.get() } }
                // FindTrackerTargets describes one identity. Build its graph once,
                // then publish it to every independently live interface wrapper.
                val primary = sources.firstOrNull()
                primary?.targets?.clear()
                currentSource = primary
                try {
                    if (ComVtableInvoker.invokeArgs(
                            entry.pointer,
                            ReferenceTrackerVftblSlots.FindTrackerTargets,
                            callback.pointer,
                        ) < 0
                    ) return false
                    for (i in 1 until sources.size) sources[i].targets = primary?.targets
                } finally {
                    currentSource = null
                    sources.clear()
                }
            }
        }
        // No local owning source or target may remain in the collecting stack frame.
        return true
    }

    private fun disconnectCollectedSources() {
        disconnectSources { entry -> entry.registrations.none { it.source.get() != null } }
    }

    private fun disconnectCurrentThread() {
        val contextTokenKey = currentContextTokenKey()
        disconnectSources { it.contextTokenKey == contextTokenKey }
    }

    // Disconnect can close this owner, remove a later entry or connect a new owner at
    // the same address. Claim just this generation and never dispatch while iterating the map.
    private inline fun disconnectSources(matches: (TrackerEntry) -> Boolean) {
        val snapshot = lock.withLock { trackers.values.toList() }
        for (entry in snapshot) {
            val key = PlatformAbi.pointerKey(entry.pointer.asRawAddress())
            val claimed = lock.withLock {
                if (trackers[key] !== entry || !entry.connected || !matches(entry)) return@withLock false
                entry.connected = false
                true
            }
            if (!claimed) continue
            try {
                invokeTracker(entry.pointer, ReferenceTrackerVftblSlots.DisconnectFromTrackerSource)
            } catch (failure: Throwable) {
                lock.withLock {
                    if (trackers[key] === entry) entry.connected = true
                }
                throw failure
            }
        }
    }

    private fun getTrackerTarget(
        unknown: RawAddress,
        resultOut: RawAddress,
    ): Int {
        PlatformAbi.writePointer(resultOut, PlatformAbi.nullPointer)
        if (PlatformAbi.isNull(unknown)) {
            return KnownHResults.E_INVALIDARG.value
        }

        platformTryWinRTProjectionInboundBinding(unknown.value)?.host?.let { host ->
            host.createReference(IID.IReferenceTrackerTarget).use { target ->
                PlatformAbi.writePointer(resultOut, target.acquireOwnedPointer().asRawAddress())
            }
            return KnownHResults.S_OK.value
        }

        val identityResult = WinRTPlatformApi.queryInterfaceRaw(unknown, IID.IUnknown)
        if (identityResult.hResultValue < 0 || PlatformAbi.isNull(identityResult.pointer)) {
            return identityResult.hResultValue.takeIf { it < 0 } ?: KnownHResults.E_NOINTERFACE.value
        }
        return try {
            val proxy = ComWrappersSupport.createRcwForComObject(identityResult.pointer)
                ?: return KnownHResults.E_NOINTERFACE.value
            ComWrappersSupport.createReferenceTrackerTargetForObject(proxy).use { target ->
                PlatformAbi.writePointer(resultOut, target.acquireOwnedPointer().asRawAddress())
            }
            KnownHResults.S_OK.value
        } finally {
            WinRTPlatformApi.releaseRaw(identityResult.pointer)
        }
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

    private class TrackerEntry(
        val pointer: RawComPtr,
        val contextTokenKey: Long,
        var connected: Boolean = false,
    ) {
        val registrations = linkedSetOf<ReferenceTrackerRegistration>()
    }

    // Measured in new tracker identities plus newly tracked targets. Repeated
    // interfaces of one identity, navigation count and frame rate are irrelevant.
    internal const val GRAPH_GROWTH_BUDGET = 4096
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
internal class ReferenceTrackerSource {
    var targets: MutableList<Any>? = null

    fun add(target: Any) {
        val list = targets ?: ArrayList<Any>(2).also { targets = it }
        list.add(target)
    }
}
