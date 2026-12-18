package io.github.composefluent.winrt.runtime

/** Typed bodies are generated in the page; template instances own their connections and tracking. */
interface WinUIXamlBindingScopeOwner {
    fun _kotlinXamlUpdateScope(scope: WinUIXamlBindingScope, initial: Boolean)
    fun _kotlinXamlConnectScope(scope: WinUIXamlBindingScope, connectionId: Int, target: Any?)
    fun _kotlinXamlWriteBackScope(scope: WinUIXamlBindingScope, bindingId: Int)
    fun _kotlinXamlCreateScopeConnector(connectionId: Int, target: Any?): Any?
}

@OptIn(InternalWinRTApi::class)
fun weakXamlBindingScopeWriteBack(scope: WinUIXamlBindingScope, bindingId: Int): (Any?, Any?) -> Unit =
    weakTrackedXamlBindingCallback(scope.state, scope) { current, _, _ -> current.writeBack(bindingId) }

/** CSharpPagePass2 creates one binding object per DataTemplate/ControlTemplate instance. */
class WinUIXamlBindingScope(owner: WinUIXamlBindingScopeOwner, val scopeId: Int) : AutoCloseable {
    private val owner = WeakReference(owner)
    private val targets = mutableMapOf<Int, Any>()
    private val phases = mutableMapOf<Int, Int>()
    private var completedPhases = 0
    private var updatingPhases = -1
    private var closed = false
    private var realization: WinRTLifetime? = null
    private var detachDataContext: (() -> Unit)? = null
    @InternalWinRTApi
    var templateRoot: Any? = null
        private set
    val state: WinUIXamlBindingState = WinUIXamlBindingState()
    var dataRoot: Any? = null
        private set

    // A page tracks its realizations weakly. A realized template owns any components
    // created inside its callbacks, independently of the current data item.
    internal fun bindToOwner() {
        val lifetime = WinRTLifetime()
        realization = lifetime
        state.eventConnections.owner = lifetime.handle()
    }

    /** Connectors can outlive a page via the native template component. Only this scope
     * holds the root, including while the item is temporarily recycled. */
    @InternalWinRTApi
    fun attachTemplate(parent: WinUIXamlConnectionState?, root: Any): Boolean {
        if (closed) return false
        check(templateRoot == null)
        templateRoot = root
        parent?.trackTemplate(this)
        if (closed) return false
        // A shared dictionary can outlive every realization. Join the XAML graph before
        // the connector reads DataContext or obtains secondary event interfaces, so they
        // inherit the tracker. The primary reference retains its own cleanup obligations.
        val reference = (root as? WinRTObjectBase<*>)?.tryGetInitializedNativeObject()
        if (reference != null && !reference.isDisposed && !reference.isAggregated &&
            !reference.comPtr.preventReleaseOnDispose && !reference.hasReferenceTracker
        ) {
            reference.tryInitializeReferenceTracker()
        }
        return !closed
    }

    fun target(connectionId: Int): Any = requireNotNull(targets[connectionId]) {
        "XAML template scope $scopeId has not connected element $connectionId"
    }

    fun targetOrNull(connectionId: Int): Any? = targets[connectionId]

    fun disconnect(connectionId: Int) {
        state.eventConnections.disconnect(connectionId)
        targets.remove(connectionId)
    }

    fun registerPhase(connectionId: Int, phase: Int) { if (!closed) phases[connectionId] = phase }
    fun phaseOf(connectionId: Int): Int = phases[connectionId] ?: 0
    fun phaseTargets(phase: Int): List<Any> = phases.filterValues { it == phase }.keys.mapNotNull(targets::get)
    fun phasedTargets(): List<Any> = phases.filterValues { it != 0 }.keys.mapNotNull(targets::get)
    fun isPhaseActive(phase: Int): Boolean = (updatingPhases and (1 shl phase)) != 0

    fun connect(connectionId: Int, target: Any?) {
        if (closed) return
        requireNotNull(target) { "XAML template connection $connectionId has a null target" }
        state.eventConnections.disconnect(connectionId)
        // A typed remover can synchronously close the page that owns this template.
        if (closed) return
        if (FeatureSwitches.traceCcw) {
            println("winrt-xaml-binding: owner=${owner.tryGetTarget()?.let { it::class }} scope=$scopeId connection=$connectionId target=${target::class}")
        }
        targets[connectionId] = target
        state.eventConnections.runConnected {
            owner.tryGetTarget()?._kotlinXamlConnectScope(this, connectionId, target)
        }
        if (state.connected(connectionId)) state.update(::update)
    }

    fun createConnector(connectionId: Int, target: Any?): Any? =
        if (closed) null else owner.tryGetTarget()?._kotlinXamlCreateScopeConnector(connectionId, target)

    /** The template, not the outer construction scope, owns the transient data listener. */
    @InternalWinRTApi
    fun trackDataContext(attach: () -> Unit, detach: () -> Unit) {
        if (closed) return
        WinRTLifetime.withoutCapture(attach)
        if (closed) detach() else detachDataContext = detach
    }

    @InternalWinRTApi
    fun disconnectDataContext() {
        val release = detachDataContext ?: return
        detachDataContext = null
        release()
    }

    /** CSharpPagePass2.SetDataRoot prepares the source before template children connect. */
    fun setDataRoot(data: Any?) {
        if (closed) return
        if (dataRoot !== data) {
            state.stopTracking()
            if (closed) return
            dataRoot = data
            completedPhases = 0
        }
    }

    fun initialize(data: Any?) {
        if (closed) return
        setDataRoot(data)
        if (data != null) {
            completedPhases = completedPhases or 1
            updatingPhases = if (phases.values.any { it != 0 }) 1 else -1
            try { state.initialize(::update) } finally { updatingPhases = completedPhases }
        }
    }

    /** Mirrors CSharpPagePass2.ProcessBindings and its phase bitmask. */
    fun processBindings(data: Any?, phase: Int): Int {
        if (closed) return -1
        require(phase in 0..31) { "Invalid XAML binding phase $phase" }
        setDataRoot(data)
        // CSharpPagePass2 updates every requested phase, including phase 0
        // when a container still holds the same item. Initialize's one-shot
        // guard must not suppress that refresh of OneTime bindings.
        if (dataRoot != null) {
            updatingPhases = 1 shl phase
            completedPhases = completedPhases or updatingPhases
            try { state.updatePhase(phase, ::update) } finally { updatingPhases = completedPhases }
        }
        return phases.values.filter { it > phase }.minOrNull() ?: -1
    }

    private fun update(initial: Boolean) {
        if (dataRoot != null) owner.tryGetTarget()?._kotlinXamlUpdateScope(this, initial)
    }

    fun changed(sender: Any?, args: Any?) = state.update(::update)
    fun writeBack(bindingId: Int) = state.changeTarget(
        { owner.tryGetTarget()?._kotlinXamlWriteBackScope(this, bindingId) }, ::update)

    fun recycle() {
        try {
            state.stopTracking()
        } finally {
            dataRoot = null
            completedPhases = 0
            updatingPhases = -1
        }
    }

    @OptIn(InternalWinRTApi::class)
    override fun close() {
        if (closed) return
        closed = true
        templateRoot = null
        dataRoot = null
        targets.clear()
        phases.clear()
        val lifetime = realization
        realization = null
        val failure = null.attemptRelease { disconnectDataContext() }
            .attemptRelease { state.close() }
        failure.attemptRelease { lifetime?.close() }?.let { throw it }
    }
}
