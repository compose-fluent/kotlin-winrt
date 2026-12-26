package io.github.composefluent.winrt.runtime

/**
 * Compiler hook for final generated RCWs whose projected interfaces always use their native
 * identity. Authored and composable objects can select a managed or outer identity at call time.
 */
interface WinRTNativeProjectionInput : IWinRTObject

interface IWinRTObject {
    val nativeObject: ComObjectReference

    /**
     * Kotlin-side equivalent of the "typed RCW" fast-path in cswinrt's `SingleInterfaceOptimizedObject`.
     *
     * When a wrapper already represents a specific projected interface type, later runtime projection code
     * must be able to retrieve that object reference directly instead of redundantly issuing `QueryInterface`.
     */
    val primaryTypeHandle: WinRTTypeHandle?
        get() = null

    val hasUnwrappableNativeObject: Boolean
        get() = true

    val queryInterfaceCache: ConcurrentCacheMap<WinRTTypeHandle, ComObjectReference>
        get() = nativeObject.projectedObjectState.queryInterfaceCache

    val additionalTypeData: ConcurrentCacheMap<WinRTTypeHandle, Any>
        get() = nativeObject.projectedObjectState.additionalTypeData

    fun isInterfaceImplemented(
        interfaceType: WinRTTypeHandle,
        throwIfNotImplemented: Boolean = false,
    ): Boolean =
        winRTObjectSupport.isInterfaceImplemented(
            instance = this,
            primaryTypeHandle = nativePrimaryTypeHandle(),
            interfaceType = interfaceType,
            nativeObject = nativeObject,
            throwIfNotImplemented = throwIfNotImplemented,
            tryQueryInterface = nativeObject::tryQueryInterface,
            missingInterfaceError = ::missingInterfaceError,
        )

    fun getObjectReferenceForType(interfaceType: WinRTTypeHandle): ComObjectReference =
        winRTObjectSupport.getObjectReferenceForType(
            instance = this,
            primaryTypeHandle = nativePrimaryTypeHandle(),
            interfaceType = interfaceType,
            nativeObject = nativeObject,
            tryQueryInterface = nativeObject::tryQueryInterface,
            missingInterfaceError = ::missingInterfaceError,
        )

    fun <T : Any> getOrAddAdditionalTypeData(
        type: WinRTTypeHandle,
        factory: () -> T,
    ): T =
        winRTObjectSupport.getOrAddAdditionalTypeData(
            instance = this,
            type = type,
            factory = factory,
        )
}

// CsWinRT MarshalInspectable.CreateMarshaler2 uses objRef.AsValue(iid). A runtime-class
// wrapper can hold IInspectable (for example a XAML connector target), even though
// its projected primary type describes the default interface. Only bypass QI when
// the stored native reference actually has that interface's ABI layout.
private fun IWinRTObject.nativePrimaryTypeHandle(): WinRTTypeHandle? =
    primaryTypeHandle?.takeIf { it.interfaceId == nativeObject.interfaceId }

abstract class WinRTObjectBase<T : ComObjectReference>(
    nativeObject: T?,
    primaryTypeHandle: WinRTTypeHandle?,
) : IWinRTObject {
    @kotlin.concurrent.Volatile
    private var objectState: WinRTObjectState<ComObjectReference>? = null

    private fun objectState(): WinRTObjectState<ComObjectReference> =
        objectState ?: withObjectReferenceLock(this) {
            objectState ?: WinRTObjectState<ComObjectReference>().also { objectState = it }
        }

    final override val queryInterfaceCache: ConcurrentCacheMap<WinRTTypeHandle, ComObjectReference>
        get() = objectState().queryInterfaceCache

    final override val additionalTypeData: ConcurrentCacheMap<WinRTTypeHandle, Any>
        get() = objectState().additionalTypeData

    internal fun borrowInterfaceForMarshaling(type: WinRTTypeHandle): ComObjectReference? =
        resolveInterfaceForMarshaling(type)

    protected open fun resolveInterfaceForMarshaling(type: WinRTTypeHandle): ComObjectReference? =
        borrowInterfaceThroughPublicLookup(type)

    // An explicitly cached reference takes precedence. Checking an uninitialized
    // cache must not allocate a map or lock just to pass a typed ABI argument.
    @PublishedApi
    internal fun cachedInterfaceForMarshaling(type: WinRTTypeHandle): ComObjectReference? =
        objectState?.cachedQueryInterface(type)

    @PublishedApi
    internal fun tryAcquireInterfaceForMarshaling(iid: Guid): IUnknownReference? =
        nativeObject.querySecondary(iid, required = false)?.let { nativeObject.ownInterfaceReference(it) }

    /** Uses the same secondary-interface field as the generated member accessors. */
    protected inline fun borrowGeneratedInterface(
        type: WinRTTypeHandle,
        crossinline read: () -> IUnknownReference?,
        crossinline publish: (IUnknownReference) -> Unit,
    ): ComObjectReference? {
        if (nativeObject.isDisposed) throwDisposedObjectReference()
        val cached = cachedInterfaceForMarshaling(type) ?: read()
        if (cached != null) {
            if (cached.isDisposed) throwDisposedObjectReference()
            return cached
        }
        val candidate = tryAcquireInterfaceForMarshaling(type.interfaceId) ?: return null
        return publishGeneratedWinRTObjectReference(candidate, read, publish)
    }

    final override lateinit var nativeObject: T
        protected set

    /**
     * Composable constructors may publish their identity before assigning the native reference.
     * Cache metadata must be able to observe that lifecycle state without triggering the lateinit
     * getter; callers fall back to the regular IWinRTObject validation until it is initialized.
     */
    @PublishedApi
    internal fun tryGetInitializedNativeObject(): T? =
        if (this::nativeObject.isInitialized) nativeObject else null

    final override var primaryTypeHandle: WinRTTypeHandle? = primaryTypeHandle
        protected set

    init {
        nativeObject?.let { this.nativeObject = it }
    }
}

private val winRTObjectSupport =
    WinRTObjectSupport<IWinRTObject, ComObjectReference>(
        queryInterfaceCacheFor = IWinRTObject::queryInterfaceCache,
        additionalTypeDataFor = IWinRTObject::additionalTypeData,
        closeReference = ComObjectReference::close,
        validateReference = { if (it.isDisposed) throwDisposedObjectReference() },
        ownReference = { owner, reference -> owner.ownInterfaceReference(reference) },
    )

private fun missingInterfaceError(interfaceType: WinRTTypeHandle): Throwable =
    WinRTUnsupportedOperationException(
        "Interface '${interfaceType.projectedTypeName}' is not implemented.",
        KnownHResults.E_NOINTERFACE,
    )
