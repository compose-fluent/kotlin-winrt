package io.github.composefluent.winrt.runtime

@InternalWinRTApi
object WinRTDelegateBridge {
    /**
     * Borrows a projected callback argument for immediate ABI decoding.
     * The caller keeps the reference alive. Never store or release this address.
     */
    fun borrowedInterfaceAbi(value: Any?): RawAddress = when (value) {
        null -> RawAddress.Null
        is RawAddress -> value
        is RawComPtr -> value.asRawAddress()
        is ComObjectReference -> value.pointer.asRawAddress()
        else -> error("Expected a projected delegate parameter pointer.")
    }

    /** Prepares the fixed interface entries once for a generated closed delegate type. */
    fun prepareDelegateStatic(
        descriptor: WinRTDelegateDescriptor,
        abiEntryPoint: RawAddress,
    ): WinRTDelegateFactory = WinRTDelegateFactory(descriptor, abiEntryPoint)

    fun createUnitDelegate(
        iid: Guid,
        parameterKinds: List<WinRTDelegateValueKind>,
        callback: (List<Any?>) -> Unit,
    ): WinRTDelegateHandle =
        createDelegate(
            iid = iid,
            parameterKinds = parameterKinds,
            returnKind = WinRTDelegateValueKind.UNIT,
        ) { arguments ->
            callback(arguments)
            Unit
        }

    fun createDelegate(
        iid: Guid,
        parameterKinds: List<WinRTDelegateValueKind>,
        returnKind: WinRTDelegateValueKind,
        parameterStructAdapters: List<NativeStructAdapter<*>?> = emptyList(),
        returnStructAdapter: NativeStructAdapter<*>? = null,
        runtimeClassName: String? = null,
        callback: (List<Any?>) -> Any?,
    ): WinRTDelegateHandle = createDelegate(
        descriptor = WinRTDelegateDescriptor(
            interfaceId = iid,
            parameterKinds = parameterKinds,
            returnKind = returnKind,
            parameterStructAdapters = parameterStructAdapters,
            returnStructAdapter = returnStructAdapter,
            runtimeClassName = runtimeClassName,
        ),
        callback = callback,
    )

    /**
     * Creates a delegate from an already metadata-composed closed descriptor.
     *
     * Generated projected delegates keep this descriptor in their companion metadata object.
     * Reusing it avoids rebuilding the parameter-shape lists and closed signature on every
     * managed lambda marshaling operation while preserving the existing CCW/cache contract.
     */
    fun createDelegate(
        descriptor: WinRTDelegateDescriptor,
        callback: (List<Any?>) -> Any?,
    ): WinRTDelegateHandle = createDelegateCore(
        descriptor = descriptor,
        callback = callback,
    )

    /**
     * Creates a delegate whose Invoke slot is a compiler-generated static ABI entry point.
     *
     * The entry point recovers [managedTarget] from the CCW binding, so no per-instance
     * compatibility callback or argument-list closure is needed on the Native hot path. The
     * descriptor remains the single source of ABI shape and ownership metadata.
     */
    fun createDelegateStatic(
        descriptor: WinRTDelegateDescriptor,
        managedTarget: Any,
        abiEntryPoint: RawAddress,
    ): WinRTDelegateHandle = createDelegateCore(
        descriptor = descriptor,
        callback = null,
        managedTarget = managedTarget,
        abiEntryPoint = abiEntryPoint,
    )

    internal fun createUnitDelegateRaw(
        iid: Guid,
        parameterKinds: List<WinRTDelegateValueKind>,
        callback: (List<Any?>) -> Unit,
        rawWordCallback: ComRawWordCallback,
    ): WinRTDelegateHandle = createUnitDelegateRaw(
        descriptor = WinRTDelegateDescriptor(
            interfaceId = iid,
            parameterKinds = parameterKinds,
            returnKind = WinRTDelegateValueKind.UNIT,
        ),
        callback = callback,
        rawWordCallback = rawWordCallback,
    )

    /**
     * Creates a scalar-carrier delegate from an already closed descriptor.
     *
     * Event sources and other generated helpers keep the descriptor composed from WinMD facts;
     * accepting it here avoids rebuilding the parameter-kind list and closed ABI signature for
     * every subscription while leaving the compatibility path available to runtime-only callers.
     */
    internal fun createUnitDelegateRaw(
        descriptor: WinRTDelegateDescriptor,
        callback: (List<Any?>) -> Unit,
        rawWordCallback: ComRawWordCallback,
    ): WinRTDelegateHandle = createUnitDelegateRaw(descriptor, SeparateRawDelegateCallback(callback, rawWordCallback))

    internal fun createUnitDelegateRaw(
        descriptor: WinRTDelegateDescriptor,
        target: WinRTRawDelegateCallback,
    ): WinRTDelegateHandle = WinRTDelegateHandle(
        descriptor = descriptor,
        callback = target,
        managedTarget = target,
        definitionTemplate = WinRTDelegateCcwTemplates.rawWords(descriptor),
    )

    internal fun createUnitDelegateStatic(
        iid: Guid,
        parameterKinds: List<WinRTDelegateValueKind>,
        managedTarget: Any,
        abiEntryPoint: RawAddress,
        callback: (List<Any?>) -> Unit,
    ): WinRTDelegateHandle = createUnitDelegateStatic(
        descriptor = WinRTDelegateDescriptor(
            interfaceId = iid,
            parameterKinds = parameterKinds,
            returnKind = WinRTDelegateValueKind.UNIT,
        ),
        managedTarget = managedTarget,
        abiEntryPoint = abiEntryPoint,
        callback = callback,
    )

    /** Creates a static-entry delegate from a pre-composed closed descriptor. */
    internal fun createUnitDelegateStatic(
        descriptor: WinRTDelegateDescriptor,
        managedTarget: Any,
        abiEntryPoint: RawAddress,
    ): WinRTDelegateHandle = createDelegateStatic(descriptor, managedTarget, abiEntryPoint)

    /** EventSource installs a final-release hook before its first ABI export. */
    fun createEventSourceDelegate(
        descriptor: WinRTDelegateDescriptor,
        managedTarget: Any,
        abiEntryPoint: RawAddress,
    ): WinRTDelegateHandle = WinRTDelegateHandle(
        descriptor = descriptor,
        callback = null,
        managedTarget = managedTarget,
        definitionTemplate = WinRTDelegateCcwTemplates.static(descriptor, abiEntryPoint),
        needsCleanupHost = true,
    )

    /**
     * Compatibility overload for runtime-only callers that still need a managed callback for
     * testing or a non-generated fallback. Generated static inbound entries must use the
     * callback-free overload above: the entry point recovers [managedTarget] from the CCW host.
     */
    internal fun createUnitDelegateStatic(
        descriptor: WinRTDelegateDescriptor,
        managedTarget: Any,
        abiEntryPoint: RawAddress,
        callback: (List<Any?>) -> Unit,
    ): WinRTDelegateHandle = createDelegateCore(
        descriptor = descriptor,
        callback = { arguments ->
            callback(arguments)
            Unit
        },
        managedTarget = managedTarget,
        abiEntryPoint = abiEntryPoint,
    )

    private fun createDelegateCore(
        descriptor: WinRTDelegateDescriptor,
        callback: ((List<Any?>) -> Any?)?,
        managedTarget: Any = requireNotNull(callback),
        abiEntryPoint: RawAddress? = null,
    ): WinRTDelegateHandle {
        val definitionTemplate = if (abiEntryPoint != null) {
            WinRTDelegateCcwTemplates.static(descriptor, abiEntryPoint)
        } else {
            WinRTDelegateCcwTemplates.compatibility(descriptor)
        }
        return WinRTDelegateHandle(
            descriptor = descriptor,
            callback = callback,
            managedTarget = managedTarget,
            abiEntryPoint = abiEntryPoint,
            definitionTemplate = definitionTemplate,
        )
    }

    fun createDelegateArgument(
        iid: Guid,
        parameterKinds: List<WinRTDelegateValueKind>,
        returnKind: WinRTDelegateValueKind,
        parameterStructAdapters: List<NativeStructAdapter<*>?> = emptyList(),
        returnStructAdapter: NativeStructAdapter<*>? = null,
        runtimeClassName: String? = null,
        delegate: Any? = null,
        callback: ((List<Any?>) -> Any?)?,
    ): WinRTDelegateArgumentMarshaler {
        if (delegate is WinRTProjectedDelegate) {
            return createProjectedDelegateArgument(delegate)
        }
        val handle = callback?.let {
            createDelegate(
                iid = iid,
                parameterKinds = parameterKinds,
                returnKind = returnKind,
                parameterStructAdapters = parameterStructAdapters,
                returnStructAdapter = returnStructAdapter,
                runtimeClassName = runtimeClassName,
                callback = it,
            )
        }
        return WinRTDelegateArgumentMarshaler(handle = handle, reference = handle?.createReference())
    }

    fun createProjectedDelegateHandle(delegate: WinRTProjectedDelegate): WinRTDelegateHandle =
        delegate.createWinRTDelegateHandle()

    fun createProjectedDelegateArgument(delegate: WinRTProjectedDelegate?): WinRTDelegateArgumentMarshaler {
        if (delegate == null) {
            return WinRTDelegateArgumentMarshaler(handle = null, reference = null)
        }
        ComWrappersSupport.tryUnwrapObject(delegate)?.let { reference ->
            return WinRTDelegateArgumentMarshaler(handle = null, reference = reference)
        }
        return WinRTDelegateArgumentMarshaler(
            handle = null,
            reference = null,
            callScopedOwnedAbi = ProjectedDelegateCcwCache.acquireMarshalingReference(delegate),
        )
    }
}

/**
 * Builds a closed delegate descriptor from compiler-composed metadata. This is
 * intentionally a tiny common helper: the compiler owns the IID and value-kind
 * composition, while the runtime owns descriptor validation and caching.
 */
@InternalWinRTApi
fun createWinRTDelegateDescriptor(
    interfaceId: Guid,
    returnKind: WinRTDelegateValueKind,
    vararg parameterKinds: WinRTDelegateValueKind,
): WinRTDelegateDescriptor =
    WinRTDelegateDescriptor(
        interfaceId = interfaceId,
        parameterKinds = parameterKinds.asList(),
        returnKind = returnKind,
    )

/** Preserves CsWinRT's statically determined parameter types at the callback boundary. */
@kotlin.jvm.JvmOverloads
@InternalWinRTApi
fun createWinRTTypedDelegateDescriptor(
    interfaceId: Guid,
    returnKind: WinRTDelegateValueKind,
    parameterKinds: Array<WinRTDelegateValueKind>,
    vararg parameterTypeHandles: WinRTTypeHandle?,
    parameterStructAdapters: Array<NativeStructAdapter<*>?> = emptyArray(),
    returnStructAdapter: NativeStructAdapter<*>? = null,
): WinRTDelegateDescriptor = WinRTDelegateDescriptor(
    interfaceId = interfaceId,
    parameterKinds = parameterKinds.asList(),
    returnKind = returnKind,
    parameterTypeHandles = parameterTypeHandles.asList(),
    parameterStructAdapters = parameterStructAdapters.asList(),
    returnStructAdapter = returnStructAdapter,
)

@InternalWinRTApi
class WinRTDelegateArgumentMarshaler internal constructor(
    private val handle: WinRTDelegateHandle?,
    private val reference: ComObjectReference?,
    callScopedOwnedAbi: RawAddress = PlatformAbi.nullPointer,
) : AutoCloseable {
    private var callScopedOwnedAbi = callScopedOwnedAbi

    val abi: RawAddress =
        reference?.pointer?.asRawAddress() ?: callScopedOwnedAbi

    override fun close() {
        try {
            reference?.close()
            val ownedAbi = callScopedOwnedAbi
            callScopedOwnedAbi = PlatformAbi.nullPointer
            if (!PlatformAbi.isNull(ownedAbi)) {
                WinRTPlatformApi.releaseRaw(ownedAbi)
            }
        } finally {
            handle?.close()
        }
    }
}

// Both Invoke entries belong to the same per-instance capture, as in C++/WinRT.
internal interface WinRTRawDelegateCallback : (List<Any?>) -> Unit, ComRawWordCallback

private class SeparateRawDelegateCallback(
    private val boxed: (List<Any?>) -> Unit,
    private val words: ComRawWordCallback,
) : WinRTRawDelegateCallback {
    override fun invoke(arg0: Long, arg1: Long, arg2: Long, arg3: Long, arg4: Long, arg5: Long, arg6: Long): Int =
        words.invoke(arg0, arg1, arg2, arg3, arg4, arg5, arg6)

    override fun invoke(arguments: List<Any?>) = boxed(arguments)
}
