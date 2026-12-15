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

        val result = dispatchForeignContextCallbackResult(contextCallback) { callback(state) }
        if (result < 0) onFail?.invoke(state)
        return HResult(result)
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
        val resolved = getAgileReference().getReference(interfaceId())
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
        val actions = callbackAction to fallbackAction
        Context.callInContext(
            contextCallback = callback,
            contextToken = token,
            callback = { state: Pair<() -> Unit, () -> Unit> -> state.first() },
            onFail = { state: Pair<() -> Unit, () -> Unit> -> state.second() },
            state = actions,
        )
    }

    fun deferToOriginalContext(action: () -> Unit) {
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

internal object DeferredContextActions {
    private val lock = PlatformLock()
    private val actionsByContext = mutableMapOf<Long, MutableList<() -> Unit>>()
    private val pending = atomic(false)

    fun enqueue(contextKey: Long, action: () -> Unit) {
        lock.withLock {
            actionsByContext.getOrPut(contextKey, ::mutableListOf).add(action)
            pending.value = true
        }
    }

    fun drainCurrentContext() {
        if (!pending.value || !PlatformRuntime.isWindows) {
            return
        }
        val current = WinRTPlatformApi.withContextTokenResult { hr, token ->
            if (hr < 0 || PlatformAbi.isNull(token)) return
            token
        }
        drainReady(current, reportFailure = true)
    }

    fun drainReady(current: RawAddress, reportFailure: Boolean) {
        if (!pending.value || ReferenceTrackerManager.isCollecting) return
        val contextKey = PlatformAbi.pointerKey(current)
        var failure: Throwable? = null
        while (true) {
            val actions = lock.withLock {
                actionsByContext.remove(contextKey).also { pending.value = actionsByContext.isNotEmpty() }
            } ?: break
            // The detached list belongs to this drain. A release can enqueue a dependent
            // owner or reenter COM, so execute it outside the lock and consume the next batch.
            for (action in actions) {
                try {
                    action()
                } catch (error: Throwable) {
                    if (reportFailure) failure?.addSuppressed(error) ?: run { failure = error }
                }
            }
            if (!pending.value) break
        }
        failure?.let { throw it }
    }
}

internal fun drainDeferredComReleasesForCurrentContext() {
    DeferredContextActions.drainCurrentContext()
}

internal object ComThreadingSupport {
    fun isFreeThreaded(pointer: RawComPtr): Boolean = !PlatformRuntime.isWindows || classifyComAgility(pointer)
}
