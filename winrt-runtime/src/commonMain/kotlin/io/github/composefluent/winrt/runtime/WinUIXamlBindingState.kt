@file:OptIn(io.github.composefluent.winrt.runtime.InternalWinRTApi::class)

package io.github.composefluent.winrt.runtime

/**
 * Per-instance tracking owned by generated compiled bindings. XamlCompiler's
 * CSharpPagePass2 Initialize/Update/StopTracking owns the same lifecycle;
 * CsWinRT EventSource owns the actual projected delegate and token mechanics.
 * The generated code supplies typed accessors and subscriptions, never paths.
 */
class WinUIXamlBindingState : AutoCloseable {
    // Event x:Bind connections outlive a tracking refresh and template recycling.
    // DisconnectUnloadedObject, rather than StopTracking, owns their removal.
    val eventConnections = WinUIXamlConnectionState()
    private var designSuppressed = emptySet<String>()
    private val designTargets = mutableMapOf<Int, Any>()
    @InternalWinRTApi
    fun registerDesignTarget(connectionId: Int, target: Any?) { if (!closed && target != null) designTargets[connectionId] = target }
    @InternalWinRTApi
    fun designTarget(connectionId: Int): Any? = designTargets[connectionId]
    @InternalWinRTApi
    fun stopDesignBindings() { stopTracking(); designTargets.clear() }
    @InternalWinRTApi
    fun configureDesignBindings(suppressed: String) {
        stopTracking()
        designSuppressed = suppressed.lineSequence().filter { it.isNotBlank() }.toSet()
    }
    @InternalWinRTApi
    fun addDesignSuppression(values: List<String>) { designSuppressed = designSuppressed + values }
    @InternalWinRTApi
    fun isDesignBindingEnabled(connectionId: Int, member: String): Boolean =
        designSuppressed.isEmpty() || "$connectionId:$member" !in designSuppressed
    private var closed = false
    private var active = false
    private var updating = false
    // Only listeners that escape into native code need a generation. The callback
    // retains this flag, never the binding state, page, lifetime or data item.
    internal class Generation(var live: Boolean)
    private var generation: Generation? = null
    internal fun listenerGeneration(): Generation =
        generation ?: Generation(active && !closed).also { if (it.live) generation = it }
    private data class Subscription(val phase: Int, val remove: () -> Unit)
    private var subscriptions: MutableList<Subscription>? = null
    private var trackingPhase = 0
    private val deferredAssignments = mutableMapOf<Pair<Int, String>, () -> Unit>()

    fun initialize(update: (Boolean) -> Unit) {
        if (closed || active) return
        active = true
        refresh(true, update)
    }

    fun update(update: (Boolean) -> Unit) {
        if (active) refresh(false, update)
    }

    /** Explicit Bindings.Update refreshes OneTime bindings too, as in CSharpPagePass2. */
    fun updateAll(update: (Boolean) -> Unit) {
        if (closed) return
        active = true
        refresh(true, update)
    }

    /** A later template phase keeps listeners installed by earlier phases. */
    fun updatePhase(phase: Int, update: (Boolean) -> Unit) {
        if (closed) return
        active = true
        refresh(true, update, phase)
    }

    fun trackPhase(phase: Int) { trackingPhase = phase }

    /** XamlCompiler stores typed values until a deferred element is connected. */
    fun defer(connectionId: Int, member: String, assignment: () -> Unit) {
        if (active) deferredAssignments[connectionId to member] = assignment
    }

    fun connected(connectionId: Int): Boolean {
        val pending = deferredAssignments.filterKeys { it.first == connectionId }
        if (pending.isEmpty()) return false
        pending.keys.forEach(deferredAssignments::remove)
        // CSharpPagePass2.Connect applies deferred values before installing
        // TwoWay listeners. Reconnection is still a source-to-target update.
        val wasUpdating = updating
        updating = true
        try {
            eventConnections.runConnected {
                for (assignment in pending.values) if (active) assignment()
            }
        } catch (error: Throwable) {
            failUpdate(error)
        } finally {
            updating = wasUpdating
        }
        return true
    }

    /** Target changes must not write back values while a source update is running. */
    fun changeTarget(change: () -> Unit, update: (Boolean) -> Unit) {
        if (!active || updating) return
        updating = true
        try { change() } catch (error: Throwable) { failUpdate(error) } finally { updating = false }
        refresh(false, update)
    }

    private fun refresh(initial: Boolean, update: (Boolean) -> Unit, phase: Int? = null) {
        if (closed || updating) return
        updating = true
        try {
            disconnect(phase)
            if (active) eventConnections.runConnected { update(initial) }
        } catch (error: Throwable) {
            failUpdate(error)
        } finally {
            updating = false
        }
    }

    fun stopTracking() {
        active = false
        generation?.live = false
        generation = null
        deferredAssignments.clear()
        disconnect()
    }

    /** Unlike StopTracking, permanent exit also seals late connections and binding events. */
    override fun close() {
        if (closed) return
        closed = true
        designTargets.clear()
        designSuppressed = emptySet()
        val failure = null.attemptRelease { stopTracking() }
        failure.attemptRelease { eventConnections.close() }?.let { throw it }
    }

    private fun failUpdate(error: Throwable): Nothing {
        try { stopTracking() } catch (cleanupError: Throwable) {
            if (cleanupError !== error) error.addSuppressed(cleanupError)
        }
        throw error
    }

    private fun disconnect(phase: Int? = null) {
        val current = subscriptions ?: return
        val pending = if (phase == null) {
            subscriptions = null
            current
        } else {
            current.filter { it.phase == phase }.also { current.removeAll { it.phase == phase } }
        }
        var failure: Throwable? = null
        for (index in pending.lastIndex downTo 0) {
            failure = failure.attemptRelease { pending[index].remove() }
        }
        failure?.let { throw it }
    }

    private fun track(remove: () -> Unit) {
        if (!active) return remove()
        val pending = subscriptions ?: mutableListOf<Subscription>().also { subscriptions = it }
        pending += Subscription(trackingPhase, remove)
    }

    fun <Source : Any, Property : Any> trackProperty(
        source: Source,
        property: Property,
        token: Long,
        remove: (Source, Property, Long) -> Unit,
    ) = track { remove(source, property, token) }

    fun <Source : Any, Handler : Any> trackEvent(
        source: Source,
        handler: Handler,
        remove: (Source, Handler) -> Unit,
    ) = track { remove(source, handler) }
}

/** Mirrors the weak binding receiver used by XamlCompiler's generated tracking callbacks. */
fun <Target : Any, A, B> weakXamlBindingCallback(
    target: Target,
    invoke: (Target, A, B) -> Unit,
): (A, B) -> Unit {
    val reference = WeakReference(target)
    return { first, second -> reference.tryGetTarget()?.let { invoke(it, first, second) } }
}

/** A delayed write-back from a previous activation must not edit a recycled data item. */
@InternalWinRTApi
fun <Target : Any, A, B> weakTrackedXamlBindingCallback(
    state: WinUIXamlBindingState,
    target: Target,
    invoke: (Target, A, B) -> Unit,
): (A, B) -> Unit {
    val generation = state.listenerGeneration()
    val reference = WeakReference(target)
    return { first, second ->
        if (generation.live) reference.tryGetTarget()?.let { invoke(it, first, second) }
    }
}
