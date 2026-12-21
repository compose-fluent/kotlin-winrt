package io.github.composefluent.winrt.runtime

/**
 * Identity and weak source membership for one XAML tracker manager. All mutations run under
 * the manager lock. COM calls, host callbacks and GC run outside the graph.
 */
internal class ReferenceTrackerGraph {
    private val identities = linkedMapOf<Long, Entry>()
    private val targets = mutableSetOf<ManagedComHostState>()
    private val schedule = ReferenceTrackerSchedule()
    // A walk visits each membership twice, before and after GC. Reuse its ordered
    // snapshots until that membership changes. Entries contain only weak source links.
    private var sourceSnapshot: List<Entry>? = null
    private var hostSnapshot: List<ManagedComHostState>? = null
    // Never retain a source here. Its reachability during collection determines
    // whether any of its dependent targets survive. Reuse capacity across walks.
    private val published = ArrayList<Entry>()
    private var connected = 0
        set(value) {
            field = value
            sourceSnapshot = null
        }

    /** One registration needs no collection. Allocate the ordered set only for extra wrappers. */
    class Entry(val pointer: RawComPtr) {
        var contextTokenKey = 0L
        var connected = false
        var connectingThread = 0L
        private var first: ReferenceTrackerRegistration? = null
        private var aliases: LinkedHashSet<ReferenceTrackerRegistration>? = null
        val empty: Boolean get() = first == null

        fun add(registration: ReferenceTrackerRegistration) {
            if (first == null) first = registration
            else if (first !== registration) {
                val rest = aliases ?: linkedSetOf<ReferenceTrackerRegistration>().also { aliases = it }
                rest.add(registration)
            }
        }

        fun remove(registration: ReferenceTrackerRegistration): Boolean {
            val rest = aliases
            if (first === registration) {
                first = rest?.first()?.also { rest.remove(it) }
            } else if (rest?.remove(registration) != true) return false
            if (rest?.isEmpty() == true) aliases = null
            registration.source.get()?.reset()
            return true
        }

        fun liveSource(): ReferenceTrackerSource? =
            first?.source?.get() ?: aliases?.firstNotNullOfOrNull { it.source.get() }

        inline fun forEachRegistration(action: (ReferenceTrackerRegistration) -> Unit) {
            first?.let(action)
            aliases?.forEach(action)
        }
    }

    /** FindTrackerTargets can reenter, detach aliases or replace this generation. */
    fun publish(entry: Entry, edges: ReferenceTrackerSource) {
        if (edges.firstTarget == null || !isConnected(entry)) return
        published.add(entry)
        entry.forEachRegistration { it.source.get()?.adopt(edges) }
    }

    /** Global pins protect native owners again. A live RCW must not retain a stale
     * snapshot when XAML subsequently removes a target without another walk. */
    fun releaseWalkEdges() {
        for (index in published.indices) {
            published[index].forEachRegistration { it.source.get()?.finishWalk() }
        }
        published.clear()
    }

    fun register(target: ManagedComHostState) {
        if (targets.add(target)) {
            hostSnapshot = null
            schedule.added()
        }
    }

    fun unregister(target: ManagedComHostState) {
        if (targets.remove(target)) hostSnapshot = null
    }

    fun targetSnapshot(): List<ManagedComHostState> =
        hostSnapshot ?: targets.toList().also { hostSnapshot = it }

    fun connectedSnapshot(): List<Entry> =
        sourceSnapshot ?: identities.values.filterTo(ArrayList(connected)) { it.connected }.also { sourceSnapshot = it }

    private fun key(pointer: RawComPtr): Long = PlatformAbi.pointerKey(pointer.asRawAddress())
    private fun current(entry: Entry): Boolean = identities[key(entry.pointer)] === entry

    fun lookup(registration: ReferenceTrackerRegistration): Entry? = identities[key(registration.pointer)]

    /** A reservation keeps this generation alive but is invisible to walks and thread disconnects. */
    fun prepareConnect(registration: ReferenceTrackerRegistration): Entry {
        val entry = identities.getOrPut(key(registration.pointer)) { Entry(registration.pointer) }
        check(!entry.connected && entry.connectingThread == 0L)
        entry.connectingThread = platformCurrentThreadToken()
        entry.add(registration)
        return entry
    }

    fun finishConnect(entry: Entry, registration: ReferenceTrackerRegistration, context: Long, success: Boolean) {
        entry.connectingThread = 0L
        if (success) {
            entry.contextTokenKey = context
            entry.connected = true
            connected++
            schedule.added()
        } else {
            entry.remove(registration)
            if (entry.empty && current(entry)) identities.remove(key(entry.pointer))
        }
    }

    /** Only removal of the final registration transfers disconnect responsibility. */
    fun detach(registration: ReferenceTrackerRegistration): Entry? {
        val key = key(registration.pointer)
        val entry = identities[key] ?: return null
        if (!entry.remove(registration) || !entry.empty) return null
        identities.remove(key)
        if (entry.connected) connected--
        return entry
    }

    fun claimDisconnect(entry: Entry): Boolean {
        if (!isConnected(entry)) return false
        entry.connected = false
        connected--
        return true
    }

    fun disconnectFailed(entry: Entry) {
        if (!entry.connected && entry.connectingThread == 0L && current(entry)) {
            entry.connected = true
            connected++
        }
    }

    // A detached generation has lost its final registration. Its connected bit
    // still tells the detaching caller whether to notify COM. A reconnect at the
    // same address creates a different entry, so walkers need no address lookup.
    fun isConnected(entry: Entry): Boolean = entry.connected && !entry.empty

    fun begin(afterRetirement: Boolean): ReferenceTrackerSchedule.Walk? =
        schedule.begin(afterRetirement, connected, targets.size)

    fun finish(walk: ReferenceTrackerSchedule.Walk, completed: Boolean) {
        // Cleaners may still hold disconnected registrations. Do not count them as live edges.
        schedule.finish(walk, completed, connected, targets.size)
    }

    fun clearForTests() {
        releaseWalkEdges()
        identities.values.forEach { it.connected = false }
        identities.clear()
        hostSnapshot = null
        connected = 0
        schedule.reset(targets.size)
    }
}

/** Scheduling uses graph growth only. A host request always takes precedence over the fallback. */
internal class ReferenceTrackerSchedule {
    enum class Walk { Host, EarlyHost, Retirement }
    private var remaining = GROWTH_BUDGET
    private var lastSuccessfulSize = 0L
    private var retryFloor: Long? = null

    fun added() { if (remaining > 0) remaining-- }

    fun begin(afterRetirement: Boolean, identities: Int, targets: Int): Walk? {
        val walk = when {
            !afterRetirement -> if (remaining > GROWTH_BUDGET / 2) Walk.EarlyHost else Walk.Host
            remaining != 0 || identities == 0 || targets == 0 -> return null
            identities.toLong() + targets - (retryFloor ?: lastSuccessfulSize) < GROWTH_BUDGET / 2 -> return null
            else -> Walk.Retirement
        }
        remaining = GROWTH_BUDGET
        return walk
    }

    fun finish(walk: Walk, completed: Boolean, connected: Int, targets: Int) {
        if (!completed) {
            // A declined or incomplete walk did not relieve pressure. Retry after a smaller
            // amount of new work. A graph that shrank may regrow before the next success.
            retryFloor = minOf(retryFloor ?: lastSuccessfulSize, targets.toLong() + connected)
            remaining = (remaining - (GROWTH_BUDGET - RETRY_BUDGET)).coerceAtLeast(0)
            return
        }
        retryFloor = null
        lastSuccessfulSize = targets.toLong() + connected
        if (walk == Walk.EarlyHost && remaining > 0) remaining += GROWTH_BUDGET / 2
    }

    fun reset(targets: Int) {
        remaining = GROWTH_BUDGET
        lastSuccessfulSize = targets.toLong()
        retryFloor = null
    }

    companion object {
        const val GROWTH_BUDGET = 4096
        const val RETRY_BUDGET = GROWTH_BUDGET / 8
    }
}
