@file:OptIn(io.github.composefluent.winrt.runtime.InternalWinRTApi::class)

package io.github.composefluent.winrt.runtime

/** Controls compiled bindings on a XAML page. Use on the page's UI thread. */
interface WinUIXamlBindings {
    /** Evaluate all bindings and start tracking, including after [stopTracking]. */
    fun initialize()
    /** Re-evaluate even OneTime bindings and resume tracking. */
    fun update()
    /** Detach change listeners without disconnecting the page or its event handlers. */
    fun stopTracking()
    /** Page paths are statically rooted at the page. Any [root], including null, requests
     * a refresh without replacing the page, its DataContext or template data items. */
    fun setDataRoot(root: Any?)
}

@InternalWinRTApi
fun winUIXamlPageBindings(state: WinUIXamlBindingState, evaluate: (Boolean) -> Unit): WinUIXamlBindings =
    object : WinUIXamlBindings {
        override fun initialize() = update()
        override fun update() = state.updateAll(evaluate)
        override fun stopTracking() = state.stopTracking()
        override fun setDataRoot(root: Any?) = update()
    }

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
    private var designTargets: MutableMap<Int, Any>? = null
    @InternalWinRTApi
    fun registerDesignTarget(connectionId: Int, target: Any?) {
        if (closed || target == null) return
        val targets = designTargets ?: mutableMapOf<Int, Any>().also { designTargets = it }
        targets[connectionId] = target
    }
    @InternalWinRTApi
    fun designTarget(connectionId: Int): Any? = designTargets?.get(connectionId)
    @InternalWinRTApi
    fun stopDesignBindings() { stopTracking(); designTargets = null }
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
    internal class Generation(@kotlin.concurrent.Volatile var live: Boolean)
    private var generation: Generation? = null
    private var laterPhases: MutableMap<Int, Generation>? = null
    internal fun listenerGeneration(): Generation {
        if (!active || closed) return Generation(false)
        // Ordinary pages and unphased templates need only the first slot.
        if (trackingPhase == 0) return generation ?: Generation(true).also { generation = it }
        val phases = laterPhases ?: mutableMapOf<Int, Generation>().also { laterPhases = it }
        return phases.getOrPut(trackingPhase) { Generation(true) }
    }
    private var subscriptions: XamlSubscription? = null
    private var trackingPhase = 0
    private var deferredAssignments: MutableMap<Int, MutableMap<String, () -> Unit>>? = null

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
        if (!active) return
        val deferred = deferredAssignments ?: mutableMapOf<Int, MutableMap<String, () -> Unit>>()
            .also { deferredAssignments = it }
        deferred.getOrPut(connectionId) { linkedMapOf() }[member] = assignment
    }

    fun connected(connectionId: Int): Boolean {
        val deferred = deferredAssignments ?: return false
        val pending = deferred.remove(connectionId) ?: return false
        if (deferred.isEmpty()) deferredAssignments = null
        val activation = listenerGeneration()
        // CSharpPagePass2.Connect applies deferred values before installing
        // TwoWay listeners. Reconnection is still a source-to-target update.
        val wasUpdating = updating
        updating = true
        try {
            eventConnections.runConnected {
                for (assignment in pending.values) if (activation.live) assignment()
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
        deferredAssignments = null
        disconnect()
    }

    /** Unlike StopTracking, permanent exit also seals late connections and binding events. */
    override fun close() {
        if (closed) return
        closed = true
        designTargets = null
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
        // A native publisher may already have copied these delegates. Revoke the
        // whole selection before the first remover can re-enter another listener.
        if (phase == null || phase == 0) {
            generation?.live = false
            generation = null
        }
        if (phase == null) {
            laterPhases?.values?.forEach { it.live = false }
            laterPhases = null
        } else if (phase != 0) {
            laterPhases?.remove(phase)?.live = false
        }
        subscriptions?.drain(phase) { subscriptions = it }?.let { throw it }
    }

    fun <Source : Any, Property : Any> trackProperty(
        source: Source,
        property: Property,
        token: Long,
        remove: (Source, Property, Long) -> Unit,
    ) {
        if (!active) return remove(source, property, token)
        subscriptions = XamlSubscription.Property(trackingPhase, subscriptions, source, property, token, remove)
    }

    fun <Source : Any, Handler : Any> trackEvent(
        source: Source,
        handler: Handler,
        remove: (Source, Handler) -> Unit,
    ) {
        if (!active) return remove(source, handler)
        subscriptions = XamlSubscription.Event<Source, Handler>(trackingPhase, subscriptions, source)
            .also { it.attach(handler, remove) }
    }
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
        // Resolving a native weak reference may itself re-enter a refresh.
        if (generation.live) reference.tryGetTarget()?.let { if (generation.live) invoke(it, first, second) }
    }
}
