package io.github.composefluent.winrt.runtime

/**
 * Compiler-owned ordinary XAML event subscriptions, separate from binding tracking.
 * CsWinRT EventSource.Subscribe/Unsubscribe pairs the original source and ABI token;
 * generated typed removers preserve that pairing without reflection or ABI policy here.
 * Access belongs to the component's UI thread.
 */
class WinUIXamlConnectionState : AutoCloseable {
    // Component-owned, never rooted by the development session registry.
    internal var hotReloadBaseline: WinUIXamlCollectionBaseline? = null

    private class Subscription(
        val connectionId: Int,
        val templateSource: ManagedWeakTarget<out Any>? = null,
        val remove: () -> Unit,
    )
    private var subscriptions: MutableList<Subscription>? = null
    private var failure: Throwable? = null
    private var closed = false
    private var templates: MutableList<ManagedWeakTarget<WinUIXamlBindingScope>>? = null
    internal var owner = ManagedWeakTarget.of<WinRTLifetime>(null)
    private val managed: Boolean get() = owner.handle != null

    /** Re-enter only this component's owner when XAML calls back after construction. */
    internal inline fun runConnected(block: () -> Unit) {
        if (closed) return
        if (!managed) return block()
        // Losing a weak owner is not a permanent exit. Only close seals a component.
        val lifetime = owner.get() ?: return block()
        lifetime.checkThread()
        if (!lifetime.isClosed) lifetime.withOwner(block)
    }

    /** Late typed connections arrive without the constructor's thread-local capture.
     * The publisher is borrowed here. Joining its graph never transfers ownership. */
    @InternalWinRTApi
    fun acceptConnection(target: Any?): Boolean {
        if (closed) return false
        if (!managed) return true
        val lifetime = owner.get()
        if (lifetime?.isClosed == true) return false
        lifetime?.checkThread()
        (target as? WinRTObjectBase<*>)?.tryGetInitializedNativeObject()?.joinXamlTracker()
        return !closed && lifetime?.isClosed != true
    }

    /** Template realization can happen after construction. Never pin a virtualized child. */
    internal fun trackTemplate(scope: WinUIXamlBindingScope) {
        if (closed) return scope.close()
        if (!managed) return
        if (owner.get()?.isClosed == true) return scope.close()
        scope.bindToOwner()
        val children = templates ?: mutableListOf<ManagedWeakTarget<WinUIXamlBindingScope>>().also { templates = it }
        // Prune dead slots on geometric growth, without a scan for each realized item.
        val count = children.size
        if (count >= 16 && count and (count - 1) == 0) children.removeAll { it.get() == null }
        children.add(ManagedWeakTarget.of(scope))
    }

    fun <Source : Any, Registration> trackEvent(
        connectionId: Int,
        source: Source,
        registration: Registration,
        remove: (Source, Registration) -> Unit,
    ) {
        // A source can synchronously retire its owner while add is still returning the token.
        if (closed) return remove(source, registration)
        failure?.let { error ->
            try { remove(source, registration) } catch (cleanup: Throwable) {
                if (cleanup !== error) error.addSuppressed(cleanup)
            }
            throw IllegalStateException("XAML event cleanup failed; restart the component", error)
        }
        val pending = subscriptions ?: mutableListOf<Subscription>().also { subscriptions = it }
        pending += Subscription(connectionId) { remove(source, registration) }
    }

    /** A template can realize a connection ID many times. Keep each original publisher weak. */
    @InternalWinRTApi
    fun <Source : Any, Registration> trackTemplateEvent(
        connectionId: Int,
        source: Source,
        registration: Registration,
        remove: (Source, Registration) -> Unit,
    ) {
        if (closed || failure != null) return trackEvent(connectionId, source, registration, remove)
        if (!managed) return
        val publisher = ManagedWeakTarget.of(source)
        val pending = subscriptions ?: mutableListOf<Subscription>().also { subscriptions = it }
        pending += Subscription(connectionId, publisher) { publisher.get()?.let { remove(it, registration) } }
    }

    /** Detach before reconnecting a slot; a failed removal must never add another handler. */
    fun disconnect(connectionId: Int) = release(connectionId)

    @InternalWinRTApi
    fun disconnectTemplate(connectionId: Int, source: Any) = release(connectionId, source)

    fun disconnectAll() = release(null)

    /** Permanent exit also drains unaffected slots after a failed temporary disconnect. */
    override fun close() {
        if (closed) return
        closed = true
        hotReloadBaseline = null
        val children = templates
        templates = null
        var error: Throwable? = null
        if (children != null) for (index in children.lastIndex downTo 0) {
            error = error.attemptRelease { children[index].get()?.close() }
        }
        error.attemptRelease { release(null) }?.let { throw it }
    }

    private fun release(connectionId: Int?, source: Any? = null) {
        if (!closed) failure?.let { throw IllegalStateException("XAML event cleanup failed; restart the component", it) }
        val current = subscriptions ?: return
        val pending = if (connectionId == null) {
            subscriptions = null
            current
        } else {
            val matches = mutableListOf<Subscription>()
            current.removeAll { item ->
                val publisher = item.templateSource?.get()
                if (item.templateSource != null && publisher == null) return@removeAll true
                if (item.connectionId != connectionId || publisher !== source) return@removeAll false
                matches.add(item)
            }
            matches
        }
        var error: Throwable? = null
        for (index in pending.lastIndex downTo 0) {
            error = error.attemptRelease { pending[index].remove() }
        }
        error?.let { failure = it; throw it }
    }
}
