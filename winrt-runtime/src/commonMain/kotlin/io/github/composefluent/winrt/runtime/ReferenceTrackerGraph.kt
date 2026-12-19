package io.github.composefluent.winrt.runtime

/**
 * Identity and weak source membership for one XAML tracker manager. All mutations run under
 * the manager lock. COM calls, host callbacks and GC run outside the graph.
 */
internal class ReferenceTrackerGraph {
    private val identities = linkedMapOf<Long, Entry>()
    private val targets = mutableSetOf<ManagedComHostState>()
    private val schedule = ReferenceTrackerSchedule()
    private var connected = 0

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
            registration.source.get()?.targets = null
            return true
        }

        fun liveSource(): ReferenceTrackerSource? =
            first?.source?.get() ?: aliases?.firstNotNullOfOrNull { it.source.get() }

        /** Refer back to current registrations after FindTrackerTargets, which can reenter and detach. */
        fun publish(edges: MutableList<Any>?) {
            first?.source?.get()?.targets = edges
            aliases?.forEach { it.source.get()?.targets = edges }
        }
    }

    fun register(target: ManagedComHostState) {
        if (targets.add(target)) schedule.added()
    }

    fun unregister(target: ManagedComHostState) { targets.remove(target) }

    fun targetSnapshot(): List<ManagedComHostState> = targets.toList()
    fun connectedSnapshot(): List<Entry> = identities.values.filterTo(ArrayList(connected)) { it.connected }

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
        if (!entry.connected || !current(entry)) return false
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

    fun isConnected(entry: Entry): Boolean = entry.connected && current(entry)

    fun begin(afterRetirement: Boolean): ReferenceTrackerSchedule.Walk? =
        schedule.begin(afterRetirement, connected, targets.size)

    fun finish(walk: ReferenceTrackerSchedule.Walk, completed: Boolean) {
        // Cleaners may still hold disconnected registrations. Do not count them as live edges.
        schedule.finish(walk, completed, connected, targets.size)
    }

    fun clearForTests() {
        identities.clear()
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
