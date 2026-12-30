package io.github.composefluent.winrt.runtime

import kotlin.reflect.KClass

/** Returns a Kotlin view of the requested interface, or null if it isn't supported. */
@WinRTProjectionLookup
inline fun <reified T : Any> Any.asWinRTOrNull(): T? {
    if (this is T) return this
    val handle = registeredInterfaceOrNull(T::class) ?: return null
    return projectInterfaceOrNull(handle, T::class) as T?
}

/** Tests interface support without constructing or caching a projected wrapper. */
@WinRTProjectionLookup
inline fun <reified T : Any> Any.isWinRT(): Boolean {
    if (this is T) return true
    return isWinRT(registeredInterfaceOrNull(T::class) ?: return false)
}

@PublishedApi
internal fun registeredInterfaceOrNull(type: KClass<*>): WinRTTypeHandle? {
    val id = WinRTTypeRegistry.findByClass(type) ?: return null
    if (!id.isWindowsRuntimeType || id.isRuntimeClass || id.isDelegate) return null
    return WinRTTypeHandle(id.projectedTypeName, id.iid ?: return null)
}

@WinRTProjectionLookup
fun Any.winrtAsOrNull(typeHandle: WinRTTypeHandle): Any? {
    if (this is IWinRTObject && primaryTypeHandle == typeHandle) return this
    return projectInterfaceOrNull(typeHandle, null)
}

@PublishedApi
internal fun Any.projectInterfaceOrNull(typeHandle: WinRTTypeHandle, target: KClass<*>?): Any? =
    withQueriedInterface(typeHandle, null) { pointer ->
        // A cached RCW with the right IID need not implement the requested Kotlin interface.
        val view = ComWrappersSupport.createRcwForComObject(pointer, typeHandle, tryUseCache = target == null)
        if (target == null || target.isInstance(view)) return@withQueriedInterface view
        // Without a typed factory the runtime returns an owned, untyped interface view.
        if (view is SingleInterfaceOptimizedObject) view.nativeObject.close()
        null
    }

fun Any.isWinRT(typeHandle: WinRTTypeHandle): Boolean =
    withQueriedInterface(typeHandle, false) { true }

private inline fun <R> Any.withQueriedInterface(type: WinRTTypeHandle, missing: R, use: (RawAddress) -> R): R {
    val source = WinRTBorrowedReferenceSupport.tryGetReference(this, null) ?: return missing
    val pointer = source.queryOptionalInterface(type.interfaceId)
    if (PlatformAbi.isNull(pointer)) return missing
    return try {
        use(pointer)
    } finally {
        disposeComAbi(pointer)
    }
}

// Like queryOwnedInterfaceAbi, protect a borrowed source against reentrant disposal.
// Only E_NOINTERFACE is a miss. Even a failure with a null out pointer can be an error.
private fun ComObjectReference.queryOptionalInterface(iid: Guid): RawAddress =
    readOwnedAbiResult { active ->
        val source = active.asRawAddress()
        val borrowed = borrowsNativePointer
        if (borrowed) WinRTPlatformApi.addRefRaw(source)
        try {
            withQueryInterfaceResult(source, iid) { hr, pointer ->
                if (hr == KnownHResults.E_NOINTERFACE.value) RawAddress.Null else {
                    HResult(hr).requireSuccess("QueryInterface")
                    pointer
                }
            }
        } finally {
            if (borrowed) disposeComAbi(source)
        }
    }
