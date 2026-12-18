@file:OptIn(io.github.composefluent.winrt.runtime.InternalWinRTApi::class)

package io.github.composefluent.winrt.runtime

/** Called once by generated load code before any user defaults or XAML connections run. */
@InternalWinRTApi
fun registerWinUIXamlComponent(connections: WinUIXamlConnectionState, bindings: WinUIXamlBindingState?) {
    val lifetime = currentWinRTLifetime ?: return
    val handle = lifetime.handle()
    connections.owner = handle
    bindings?.eventConnections?.owner = handle
    lifetime.own(connections)
    if (bindings != null) lifetime.own(bindings)
}

/** The root's lifecycle listeners survive StopTracking and are removed only on permanent exit. */
@InternalWinRTApi
fun <Source : Any, Registration> trackWinUIXamlLifecycleEvent(
    source: Source,
    registration: Registration,
    remove: (Source, Registration) -> Unit,
) {
    currentWinRTLifetime?.onClose { remove(source, registration) }
}

/** CSharpPagePass2 keeps the file binding connector separate from ordinary event connections. */
interface WinUIXamlPageBindingOwner {
    fun _kotlinXamlConnectBindings(connectionId: Int, target: Any?)
    @InternalWinRTApi
    fun updateDesignBindings(suppressed: String) {}
    @InternalWinRTApi
    fun stopDesignBindings() {}
}

/** Managed lifecycle only; this interface is not a WinRT interface and has no CCW entry. */
interface WinUIXamlComponent {
    /** Pass-2 generated connection contract for isolated design binding. */
    @InternalWinRTApi
    fun _kotlinXamlDesignConnections(): String = ""
    @InternalWinRTApi
    fun _kotlinXamlConnectDesign(connectionId: Int, target: Any?) {}
    /** Override and call super first before accessing connected XAML elements. */
    fun initializeComponent() { _kotlinXamlInitialize() }

    /** Compiler-owned implementation of the guarded markup load. */
    fun _kotlinXamlInitialize()

    /** Compiler-owned once-only dispatch of the complete construction lifecycle. */
    fun _kotlinXamlCompleteConstruction()
}

/** Called by constructor-call lowering after the complete Kotlin constructor returns. */
fun <T : WinUIXamlComponent> initializeWinUIXamlComponent(instance: T): T {
    if (FeatureSwitches.traceCcw) println("winrt-xaml: initialize ${instance::class.qualifiedName}")
    instance._kotlinXamlCompleteConstruction()
    if (FeatureSwitches.traceCcw) println("winrt-xaml: initialized ${instance::class.qualifiedName}")
    return instance
}
