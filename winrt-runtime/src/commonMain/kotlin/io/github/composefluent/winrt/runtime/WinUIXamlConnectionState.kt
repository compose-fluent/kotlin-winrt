@file:OptIn(io.github.composefluent.winrt.runtime.InternalWinRTApi::class)

package io.github.composefluent.winrt.runtime

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * The only receiver captured by a generated event delegate. Native code can keep a
 * copy after removal, so this must never link back to the subscription or its source.
 * Ordinary handlers keep the component alive while connected. x:Bind stays weak.
 */
@InternalWinRTApi
class WinUIXamlEventTarget internal constructor(
    receiver: Any,
    private val weak: Boolean,
    private val owner: WinRTLifetime.Handle?,
) {
    @kotlin.concurrent.Volatile
    private var value: Any? = if (weak) WeakReference(receiver) else receiver

    fun current(): Any? {
        val target = value ?: return null
        if (owner?.closed == true) return null
        if (!weak) return target
        // Resolving a native weak reference can itself re-enter disconnect.
        val resolved = (target as WeakReference<*>).tryGetTarget()
        return if (value === target && owner?.closed != true) resolved else null
    }

    internal val detached: Boolean get() = value == null
    private var handlerScope: CoroutineScope? = null

    /** UI-thread entry, shared only by invocations of this subscription. */
    fun launchHandler(block: suspend () -> Unit) {
        if (detached || owner?.closed == true) return
        val scope = handlerScope ?: CoroutineScope(SupervisorJob() + Dispatchers.Unconfined).also { handlerScope = it }
        scope.launch(start = CoroutineStart.UNDISPATCHED) { block() }
    }

    internal fun detach() {
        value = null
        val scope = handlerScope
        handlerScope = null
        scope?.cancel()
    }
}

/**
 * Compiler-owned ordinary XAML event subscriptions, separate from binding tracking.
 * CsWinRT EventSource.Subscribe/Unsubscribe pairs the original source and ABI token;
 * generated typed removers preserve that pairing without reflection or ABI policy here.
 * Access belongs to the component's UI thread.
 */
class WinUIXamlConnectionState : AutoCloseable {
    // Component-owned, never rooted by the development session registry.
    internal var hotReloadBaseline: WinUIXamlCollectionBaseline? = null

    private var subscriptions: XamlSubscription? = null
    // A failed disconnect blocks new subscriptions but leaves other slots to drain.
    // Permanent close supersedes that failure and releases the publisher it may retain.
    private var closeState = Result.success(false)
    private val closed: Boolean get() = closeState.getOrDefault(false)
    private val failure: Throwable? get() = closeState.exceptionOrNull()
    private var templates: MutableList<ManagedWeakTarget<WinUIXamlBindingScope>>? = null
    internal var owner: WinRTLifetime.Handle? = null
    private val managed: Boolean get() = owner != null

    /** Re-enter only this component's owner when XAML calls back after construction. */
    internal inline fun runConnected(block: () -> Unit) {
        if (closed) return
        if (!managed) return block()
        // Losing a weak owner is not a permanent exit. Only close seals a component.
        val lifetime = owner?.get() ?: return block()
        lifetime.checkThread()
        if (!lifetime.isClosed) lifetime.withOwner(block)
    }

    /** Late typed connections arrive without the constructor's thread-local capture.
     * The publisher is borrowed here. Joining its graph never transfers ownership. */
    @InternalWinRTApi
    fun acceptConnection(target: Any?): Boolean {
        if (closed) return false
        if (!managed) return true
        val lifetime = owner?.get()
        if (lifetime?.isClosed == true) return false
        lifetime?.checkThread()
        (target as? WinRTObjectBase<*>)?.tryGetInitializedNativeObject()?.joinXamlTracker()
        return !closed && lifetime?.isClosed != true
    }

    /** Template realization can happen after construction. Never pin a virtualized child. */
    internal fun trackTemplate(scope: WinUIXamlBindingScope) {
        if (closed) return scope.close()
        if (!managed) return
        if (owner?.closed == true) return scope.close()
        scope.bindToOwner()
        val children = templates ?: mutableListOf<ManagedWeakTarget<WinUIXamlBindingScope>>().also { templates = it }
        // Prune dead slots on geometric growth, without a scan for each realized item.
        val count = children.size
        if (count >= 16 && count and (count - 1) == 0) children.removeAll { it.get() == null }
        children.add(ManagedWeakTarget.of(scope))
    }

    /**
     * Reserve the slot before entering foreign code. A synchronous disconnect can
     * then revoke a copied callback even before add returns its removal token.
     */
    @InternalWinRTApi
    fun <Source : Any, Registration> subscribeEvent(
        connectionId: Int,
        source: Source,
        receiver: Any,
        template: Boolean,
        weak: Boolean,
        remove: (Source, Registration) -> Unit,
        add: (Source, Any, WinUIXamlEventTarget) -> Registration,
    ) {
        if (closed || owner?.closed == true) return
        checkHealthy()
        val target = WinUIXamlEventTarget(receiver, weak, owner)
        val entry = XamlSubscription.Event<Source, Registration>(connectionId, subscriptions, source, template, target)
        subscriptions = entry
        val registration = try {
            // Supply ephemeral inputs explicitly so the compiler can share an
            // unbound add operation across component instances.
            add(source, receiver, target)
        } catch (error: Throwable) {
            target.detach()
            subscriptions = subscriptions?.unlink(entry)
            throw error
        }
        if (target.detached || closed || owner?.closed == true || failure != null) {
            target.detach()
            subscriptions = subscriptions?.unlink(entry)
            return removeLate(source, registration, remove)
        }
        entry.attach(registration, remove)
    }

    fun <Source : Any, Registration> trackEvent(
        connectionId: Int,
        source: Source,
        registration: Registration,
        remove: (Source, Registration) -> Unit,
    ) {
        // A source can synchronously retire its owner while add is still returning the token.
        if (closed || failure != null) return removeLate(source, registration, remove)
        subscriptions = XamlSubscription.Event<Source, Registration>(connectionId, subscriptions, source)
            .also { it.attach(registration, remove) }
    }

    private fun <Source : Any, Registration> removeLate(
        source: Source,
        registration: Registration,
        remove: (Source, Registration) -> Unit,
    ) {
        if (closed) return remove(source, registration)
        failure?.let { error ->
            try { remove(source, registration) } catch (cleanup: Throwable) {
                if (cleanup !== error) error.addSuppressed(cleanup)
            }
            throw IllegalStateException("XAML event cleanup failed; restart the component", error)
        }
        try {
            remove(source, registration)
        } catch (error: Throwable) {
            failRemoval(error)
        }
    }

    private fun failRemoval(error: Throwable): Nothing {
        // A remover can re-enter close before it throws. Never reopen the component.
        if (!closed) closeState = Result.failure(error)
        throw error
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
        subscriptions = XamlSubscription.Event<Source, Registration>(connectionId, subscriptions, source, template = true)
            .also { it.attach(registration, remove) }
    }

    /** Detach before reconnecting a slot; a failed removal must never add another handler. */
    fun disconnect(connectionId: Int) = release(connectionId)

    @InternalWinRTApi
    fun disconnectTemplate(connectionId: Int, source: Any) = release(connectionId, source)

    fun disconnectAll() = release(null)

    /** Permanent exit also drains unaffected slots after a failed temporary disconnect. */
    override fun close() {
        if (closed) return
        closeState = Result.success(true)
        subscriptions?.detachReceivers()
        hotReloadBaseline = null
        val children = templates
        templates = null
        var error: Throwable? = null
        if (children != null) for (index in children.lastIndex downTo 0) {
            error = error.attemptRelease { children[index].get()?.close() }
        }
        error.attemptRelease { drain(null) }?.let { throw it }
    }

    private fun checkHealthy() {
        if (!closed) failure?.let { throw IllegalStateException("XAML event cleanup failed; restart the component", it) }
    }

    private fun release(connectionId: Int?, source: Any? = null) {
        checkHealthy()
        if (connectionId == null) subscriptions?.detachReceivers()
        drain(connectionId, source)
    }

    private fun drain(connectionId: Int?, source: Any? = null) {
        subscriptions?.drain(connectionId, source) { subscriptions = it }?.let { failRemoval(it) }
    }
}
