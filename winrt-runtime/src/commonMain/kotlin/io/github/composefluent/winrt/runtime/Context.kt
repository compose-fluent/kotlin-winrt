package io.github.composefluent.winrt.runtime

import kotlinx.atomicfu.atomic

internal open class ContextCallbackReference(
    comPtr: ComPtr,
) : IUnknownReference(comPtr) {
    constructor(
        pointer: RawAddress,
        interfaceId: Guid = IID.IContextCallback,
    ) : this(
        ComPtr.create(
            raw = pointer.asRawComPtr(),
            interfaceId = interfaceId,
            trackContext = false,
        ),
    )

    open fun releaseCapture() = close()
}

internal expect fun dispatchForeignContextCallbackResult(reference: ContextCallbackReference, action: () -> Unit): Int

/** Monotonic clock for a single dispatch turn. Only differences are meaningful. */
internal expect fun apartmentTimeNanos(): Long

internal fun dispatchForeignContextCallback(reference: ContextCallbackReference, action: () -> Unit): Boolean =
    dispatchForeignContextCallbackResult(reference, action) >= 0

internal inline fun tryDispatchContextCallback(call: () -> Int): Int = try {
    call()
} catch (error: Throwable) {
    platformHResultFromThrowable(error).value
}

internal fun invokeContextCallbackAction(action: () -> Unit): Int = try {
    action()
    KnownHResults.S_OK.value
} catch (error: Throwable) {
    platformSetErrorInfo(error)
    platformHResultFromThrowable(error).value
}

internal object Context {
    fun getContextToken(): RawAddress {
        if (!PlatformRuntime.isWindows) {
            return PlatformAbi.nullPointer
        }
        return WinRTPlatformApi.withContextTokenResult { hr, token ->
            HResult(hr).requireSuccess("CoGetContextToken")
            token
        }
    }

    fun getContextCallback(): ContextCallbackReference? =
        if (PlatformRuntime.isWindows) readContextCallback(false, ::ContextCallbackReference) else null

    internal inline fun <T> readContextCallback(allowUninitialized: Boolean, wrap: (RawAddress) -> T): T? =
        WinRTPlatformApi.withObjectContextResult(IID.IContextCallback) { hr, pointer ->
            if (hr < 0) {
                if (allowUninitialized && hr == KnownHResults.CO_E_NOTINITIALIZED.value) {
                    disposeComAbi(pointer)
                    return@withObjectContextResult null
                }
                throwOwnedInterfaceResultFailure(hr, pointer, "CoGetObjectContext")
            }
            if (PlatformAbi.isNull(pointer)) null else wrap(pointer)
        }

    inline fun <T> tryCapture(create: (ContextCallbackReference, RawAddress) -> T): T? {
        if (!PlatformRuntime.isWindows) {
            return null
        }

        val token = WinRTPlatformApi.withContextTokenResult { hr, value ->
            if (hr == KnownHResults.CO_E_NOTINITIALIZED.value) return null
            HResult(hr).requireSuccess("CoGetContextToken")
            value
        }

        // Cleaners cannot enter an STA that is waiting for GC. Service ready releases
        // when that apartment next captures a bound reference, using its existing token.
        DeferredContextActions.drainReady(token, reportFailure = false)
        val apartment = currentRuntimeApartment
        val callback = if (apartment != null && apartment.token == token) apartment.acquireCallback()
            else readContextCallback(true, ::ContextCallbackReference)
        return create(callback ?: return null, token)
    }

    fun <T> callInContext(
        contextCallback: ContextCallbackReference?,
        contextToken: RawAddress,
        callback: (T) -> Unit,
        onFail: ((T) -> Unit)? = null,
        state: T,
    ): HResult {
        if (contextCallback == null || PlatformAbi.isNull(contextToken)) {
            callback(state)
            return KnownHResults.S_OK
        }

        val currentToken = WinRTPlatformApi.withContextTokenResult { hr, value ->
            if (hr == KnownHResults.CO_E_NOTINITIALIZED.value) {
                return RuntimeScope.initializeMultithreaded().use {
                    callInContext(contextCallback, contextToken, callback, onFail, state)
                }
            }
            HResult(hr).requireSuccess("CoGetContextToken")
            value
        }
        if (PlatformAbi.pointerKey(currentToken) == PlatformAbi.pointerKey(contextToken)) {
            callback(state)
            return KnownHResults.S_OK
        }

        if (onFail == null) return HResult(dispatchForeignContextCallbackResult(contextCallback) { callback(state) })
        val release = ReleaseDispatch(state, callback)
        val result = dispatchForeignContextCallbackResult(contextCallback, release)
        release.failure?.let { throw it }
        if (result < 0 && !release.entered) onFail(state)
        return HResult(result)
    }

    // A failed ContextCallback can mean that the action itself threw after
    // releasing the pointer. Only a dispatch that never entered may retry.
    private class ReleaseDispatch<T>(private val state: T, private val callback: (T) -> Unit) : () -> Unit {
        @kotlin.concurrent.Volatile
        var entered = false
            private set

        @kotlin.concurrent.Volatile
        var failure: Throwable? = null
            private set

        override fun invoke() {
            entered = true
            try {
                callback(state)
            } catch (error: Throwable) {
                failure = error
                throw error
            }
        }
    }

    fun disposeContextCallback(contextCallback: ContextCallbackReference?) {
        contextCallback?.releaseCapture()
    }
}

@PublishedApi
internal class ObjectReferenceContext private constructor(
    callback: ContextCallbackReference,
    private val token: RawAddress,
    private val originalPointer: RawComPtr,
    private val interfaceIdLowBits: Long,
    private val interfaceIdHighBits: Long,
    private val knownInterfaceId: Guid?,
    private val callsAreFreeThreaded: Boolean,
) : AutoCloseable {
    private val ownedCallback = atomic<ContextCallbackReference?>(callback)
    private val callback get() = checkNotNull(ownedCallback.value)
    // CsWinRT 3 ContextAwareObjectReference initializes CachedContexts and its
    // agile reference only after leaving the original apartment. In particular,
    // an ordinary same-apartment reference needs neither native locks nor maps.
    private val currentContextReferences = atomic<ForeignContextReferences?>(null)
    // null before first use, then the registered reference or ClosedRegistration.
    private val agileRegistration = atomic<Any?>(null)

    fun pointerForCurrentContext(): RawComPtr {
        if (callsAreFreeThreaded) {
            return originalPointer
        }
        val currentToken = Context.getContextToken()
        if (PlatformAbi.pointerKey(currentToken) == PlatformAbi.pointerKey(token)) {
            return originalPointer
        }

        val contextKey = PlatformAbi.pointerKey(currentToken)
        val references = currentContextReferences.value
        references?.get(contextKey)?.let { return it.pointer }
        val resolved = getAgileReference().resolveForContextCache(interfaceId())
            ?: throwHResultFailure(KnownHResults.E_NOINTERFACE, "Resolving the agile reference returned no interface")
        if (references != null) return references.publish(contextKey, resolved).pointer
        if (currentContextReferences.compareAndSet(null, ForeignContextReferences(contextKey, resolved))) {
            return resolved.pointer
        }
        val published = currentContextReferences.value
        if (published == null) {
            resolved.close()
            throwDisposedObjectReference()
        }
        return published.publish(contextKey, resolved).pointer
    }

    /**
     * Whether a call through the reference runs on the calling thread. Any other call, the
     * final release included, enters the original context and waits for it to answer.
     */
    fun isCallableInCurrentContext(): Boolean {
        if (callsAreFreeThreaded) {
            return true
        }
        return WinRTPlatformApi.withContextTokenResult { hr, current ->
            hr >= 0 && PlatformAbi.pointerKey(current) == PlatformAbi.pointerKey(token)
        }
    }

    fun callInOriginalContext(
        callbackAction: () -> Unit,
        fallbackAction: () -> Unit = callbackAction,
    ) {
        // Keep the original signature for previously compiled projections.
        Context.callInContext(callback, token, { it() }, onFail = { fallbackAction() }, state = callbackAction)
    }

    // The same release must run if the original apartment has already shut down.
    internal fun <T> releaseInOriginalContext(state: T, release: (T) -> Unit) {
        Context.callInContext(callback, token, release, onFail = release, state = state)
    }

    // Only a scoped input owns its +1 directly through the context. Release that
    // original pointer before the proxies and the captured callback, even on failure.
    internal fun releaseScopedInput() = releaseInOriginalContext(this) { context ->
        try {
            WinRTPlatformApi.releaseRaw(context.originalPointer.asRawAddress())
        } finally {
            context.close()
        }
    }

    fun deferToOriginalContext(action: ApartmentRelease) {
        DeferredContextActions.enqueue(PlatformAbi.pointerKey(token), action)
    }

    override fun close() {
        val captured = ownedCallback.getAndSet(null) ?: return
        try {
            currentContextReferences.getAndSet(null)?.close()
        } finally {
            try {
                (agileRegistration.getAndSet(ClosedRegistration) as? AgileReference)?.close()
            } finally {
                Context.disposeContextCallback(captured)
            }
        }
    }

    fun prepareForCrossApartmentAccess() {
        if (!callsAreFreeThreaded) getAgileReference()
    }

    private fun getAgileReference(): AgileReference {
        agileRegistration.value?.let { return it as? AgileReference ?: throwDisposedObjectReference() }
        // Hold no lock across COM dispatch. A concurrent or reentrant registration may
        // succeed even if this dispatch fails. Leave failures retryable in other apartments.
        val result = Context.callInContext(callback, token, ObjectReferenceContext::registerAgileReference, state = this)
        agileRegistration.value?.let { return it as? AgileReference ?: throwDisposedObjectReference() }
        result.requireSuccess("Registering an agile reference in the owning context")
        throwHResultFailure(KnownHResults.E_FAIL, "Context callback did not register an agile reference")
    }

    private fun registerAgileReference() {
        if (agileRegistration.value != null) return
        val candidate = AgileReference(originalPointer.asRawAddress(), interfaceId())
        // MTA calls and reentrant custom marshalers can both finish a registration.
        if (!agileRegistration.compareAndSet(null, candidate)) candidate.close()
    }

    private object ClosedRegistration

    private fun interfaceId(): Guid =
        knownInterfaceId ?: Guid.fromAbiWords(interfaceIdLowBits, interfaceIdHighBits)

    companion object {
        fun capture(
            pointer: RawComPtr,
            interfaceIdLowBits: Long,
            interfaceIdHighBits: Long,
            knownInterfaceId: Guid?,
            callsAreFreeThreaded: Boolean,
        ): ObjectReferenceContext? {
            if (callsAreFreeThreaded) {
                return null
            }
            return captureCore(
                pointer = pointer,
                interfaceIdLowBits = interfaceIdLowBits,
                interfaceIdHighBits = interfaceIdHighBits,
                knownInterfaceId = knownInterfaceId,
                callsAreFreeThreaded = false,
            )
        }

        /**
         * CsWinRT delegates agile tracker lifetime to CLR ComWrappers. Kotlin keeps calls agile but
         * returns final release to the creating apartment because it has no CLR tracker manager.
         */
        fun captureForReferenceTrackerRelease(pointer: RawComPtr): ObjectReferenceContext? = captureCore(
            pointer = pointer,
            // Only final Release enters this context. Calls always use the original
            // agile pointer and never resolve an apartment proxy for an interface.
            interfaceIdLowBits = 0,
            interfaceIdHighBits = 0,
            knownInterfaceId = null,
            callsAreFreeThreaded = true,
        )

        private fun captureCore(
            pointer: RawComPtr,
            interfaceIdLowBits: Long,
            interfaceIdHighBits: Long,
            knownInterfaceId: Guid?,
            callsAreFreeThreaded: Boolean,
        ): ObjectReferenceContext? = Context.tryCapture { callback, token ->
            ObjectReferenceContext(
                callback = callback,
                token = token,
                originalPointer = pointer,
                interfaceIdLowBits = interfaceIdLowBits,
                interfaceIdHighBits = interfaceIdHighBits,
                knownInterfaceId = knownInterfaceId,
                callsAreFreeThreaded = callsAreFreeThreaded,
            )
        }
    }
}

/** The first resolved proxy is a single owned interface, as with agile_ref<T>.get().
 * Keep an indexed cache only after the owner is used in another foreign context. */
internal class ForeignContextReferences(
    private val firstToken: Long,
    private val first: IUnknownReference,
) : AutoCloseable {
    private val otherContexts = atomic<ConcurrentCacheMap<Long, IUnknownReference>?>(null)

    operator fun get(token: Long): IUnknownReference? =
        if (token == firstToken) first else otherContexts.value?.get(token)

    fun publish(token: Long, resolved: IUnknownReference): IUnknownReference {
        val existing = if (token == firstToken) first else otherReferences().putIfAbsent(token, resolved)
        if (existing == null) return resolved
        resolved.close()
        return existing
    }

    private fun otherReferences(): ConcurrentCacheMap<Long, IUnknownReference> {
        otherContexts.value?.let { return it }
        val candidate = ConcurrentCacheMap<Long, IUnknownReference>()
        if (otherContexts.compareAndSet(null, candidate)) return candidate
        return checkNotNull(otherContexts.value)
    }

    override fun close() {
        try {
            first.close()
        } finally {
            otherContexts.value?.let { references ->
                references.values.forEach(IUnknownReference::close)
            }
        }
    }
}

/** Runs only after the owning COM context has claimed the queued release. */
internal fun interface ApartmentRelease {
    fun releaseInApartment()
}

internal object DeferredContextActions {
    internal const val BATCH_SIZE = 64
    internal const val TURN_MILLIS = 2L
    internal const val DISPATCH_GRACE_MILLIS = 64L
    private val lock = PlatformLock()
    private val actionsByContext = mutableMapOf<Long, Queue>()
    private val pending = atomic(false)
    // Consecutive owners normally return to one apartment. Keep its queue under
    // the same lock as the map and forget it on removal, even during a nested flush.
    private var recent: Queue? = null
    private var spareActions: ArrayDeque<ApartmentRelease>? = null

    private class Queue(val key: Long, val actions: ArrayDeque<ApartmentRelease>) {
        var reusable = true
        var draining = false
        var scheduled: Turn? = null
    }

    private fun lookup(key: Long): Queue? {
        val cached = recent
        if (cached != null && cached.key == key) return cached
        return actionsByContext[key]?.also { recent = it }
    }

    /** One dispatch for one generation of the apartment queue. Never keep a host in a stale callback. */
    private class Turn(val key: Long, var dispatch: ((() -> Unit) -> Boolean)?) : () -> Unit {
        private var posting = true
        private var ranInline = false
        private var acceptedAt = 0L

        // Called under the queue lock. A slow or reentrant post still owns its turn.
        fun overdue(): Boolean =
            !posting && apartmentTimeNanos() - acceptedAt >= DISPATCH_GRACE_MILLIS * 1_000_000L

        fun post() {
            val enqueue = lock.withLock { dispatch } ?: return
            var accepted = false
            var failure = null.attemptRelease { accepted = enqueue(this) }
            val flush = lock.withLock {
                posting = false
                if (accepted && !ranInline) acceptedAt = apartmentTimeNanos()
                dispatch != null && (!accepted || ranInline)
            }
            // Shutdown, synchronous dispatch and failed dispatch cannot supply a later turn.
            // Finish here without recursively scheduling another batch.
            if (flush) failure = failure.attemptRelease { drain(key, reportFailure = true, dispatch = null) }
            failure?.let { throw it }
        }

        override fun invoke() {
            val enqueue = lock.withLock {
                if (posting) {
                    ranInline = true
                    return
                }
                val queue = lookup(key) ?: return
                if (queue.scheduled !== this) return
                queue.scheduled = null
                dispatch.also { dispatch = null }
            } ?: return
            // An old dispatcher may still deliver a callback after COM teardown.
            if (currentKey() == key) drain(key, reportFailure = true, dispatch = enqueue)
        }
    }

    fun enqueue(contextKey: Long, action: ApartmentRelease) {
        lock.withLock {
            val queue = lookup(contextKey) ?: Queue(contextKey, spareActions ?: ArrayDeque()).also {
                spareActions = null
                actionsByContext[contextKey] = it
                recent = it
            }
            queue.actions.addLast(action)
            if (queue.actions.size > ReferenceTrackerSchedule.GROWTH_BUDGET) queue.reusable = false
            pending.value = true
        }
    }

    private fun currentKey(): Long? =
        WinRTPlatformApi.withContextTokenResult { hr, token ->
            if (hr < 0 || PlatformAbi.isNull(token)) null else PlatformAbi.pointerKey(token)
        }

    fun drainCurrentContext(dispatch: ((() -> Unit) -> Boolean)? = null) {
        if (!pending.value || !PlatformRuntime.isWindows || ReferenceTrackerManager.isCollecting) return
        drain(currentKey() ?: return, reportFailure = true, dispatch = dispatch)
    }

    fun drainReady(current: RawAddress, reportFailure: Boolean) {
        if (!pending.value || ReferenceTrackerManager.isCollecting) return
        drain(PlatformAbi.pointerKey(current), reportFailure, dispatch = null)
    }

    private fun drain(key: Long, reportFailure: Boolean, dispatch: ((() -> Unit) -> Boolean)?) {
        val flush = reportFailure && dispatch == null
        val queue = lock.withLock {
            val queue = lookup(key) ?: return
            // An accepted callback may be dropped when a dispatcher shuts down.
            // Only another retirement on this apartment can replace an overdue
            // turn. Captures never steal a callback, and teardown always flushes.
            if (!flush) {
                if (queue.draining) return
                val scheduled = queue.scheduled
                if (scheduled != null && (dispatch == null || !scheduled.overdue())) return
            }
            queue.scheduled?.dispatch = null
            queue.scheduled = null
            queue.draining = true
            queue
        }
        var budget = BATCH_SIZE
        // A single COM Release can synchronously run arbitrary work. Bound
        // voluntary UI turns by elapsed time as well as count. Always finish
        // the claimed action before yielding, so even a slow FIFO makes progress.
        // No clock is needed for synchronous teardown or an ordinary capture.
        val started = if (dispatch != null) apartmentTimeNanos() else 0L
        var next: Turn? = null
        var failure: Throwable? = null
        while (true) {
            val action = lock.withLock {
                // Claim one action at a time so a reentrant shutdown can still see every
                // outstanding owner. A nested flush may already have retired this queue.
                if (lookup(key) !== queue) return@withLock null
                if (queue.actions.isNotEmpty() && !ReferenceTrackerManager.isCollecting && (flush || budget-- > 0)) {
                    return@withLock queue.actions.removeFirst()
                }
                queue.draining = false
                if (queue.actions.isEmpty()) {
                    actionsByContext.remove(key)
                    if (recent === queue) recent = null
                    // A nested flush may still have this generation on its stack.
                    // Reuse only the empty deque, never its key or scheduling state.
                    if (queue.reusable && spareActions == null) spareActions = queue.actions
                    pending.value = actionsByContext.isNotEmpty()
                } else if (dispatch != null) {
                    next = Turn(key, dispatch)
                    queue.scheduled = next
                }
                null
            } ?: break
            if (reportFailure) failure = failure.attemptRelease { action.releaseInApartment() }
            else runCatching { action.releaseInApartment() }
            if (dispatch != null && apartmentTimeNanos() - started >= TURN_MILLIS * 1_000_000L) budget = 0
        }
        failure.attemptRelease { next?.post() }?.let { throw it }
    }
}

internal fun drainDeferredComReleasesForCurrentContext() {
    DeferredContextActions.drainCurrentContext()
}

internal object ComThreadingSupport {
    fun isFreeThreaded(pointer: RawComPtr): Boolean = !PlatformRuntime.isWindows || classifyComAgility(pointer)
}
