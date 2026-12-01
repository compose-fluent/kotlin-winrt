package io.github.composefluent.winrt.runtime

internal object WinRTBorrowedReferenceSupport {
    // CsWinRT 3 WindowsRuntimeObjectMarshaller / WindowsRuntimeInterfaceMarshaller<T> access
    // the projected object's reference directly. Do not allocate an adapter and bound callbacks.
    // This returns a borrowed reference; callers retain it when they need independent ownership.
    fun tryGetReference(
        value: Any?,
        interfaceType: WinRTTypeHandle?,
    ): ComObjectReference? = tryGetReference(value, interfaceType?.interfaceId) { interfaceType }

    // A raw reference already knows its exact IID. Only a projected object needs a type handle
    // for interface lookup; constructing a Kotlin type display name here allocates on Native.
    inline fun tryGetReference(
        value: Any?,
        interfaceId: Guid?,
        projectedType: () -> WinRTTypeHandle?,
    ): ComObjectReference? {
        if (value is ComObjectReference && (interfaceId == null || interfaceId == value.interfaceId)) {
            return value
        }
        val winrtObject = value as? IWinRTObject ?: return null
        if (!winrtObject.hasUnwrappableNativeObject) {
            return null
        }
        val interfaceType = projectedType() ?: return winrtObject.nativeObject
        return if (winrtObject is WinRTObjectBase<*>) winrtObject.borrowInterfaceForMarshaling(interfaceType)
        else winrtObject.borrowInterfaceThroughPublicLookup(interfaceType)
    }
}

internal fun IWinRTObject.borrowInterfaceThroughPublicLookup(type: WinRTTypeHandle): ComObjectReference? =
    if (isInterfaceImplemented(type, false)) getObjectReferenceForType(type) else null
