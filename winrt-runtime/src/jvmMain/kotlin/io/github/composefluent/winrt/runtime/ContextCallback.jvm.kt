package io.github.composefluent.winrt.runtime

private const val contextCallbackSlot = 3

internal actual fun apartmentTimeNanos(): Long = System.nanoTime()

internal actual fun dispatchForeignContextCallbackResult(reference: ContextCallbackReference, action: () -> Unit): Int =
    JvmContextCallbacks.dispatch(reference, action)

private object JvmContextCallbacks {
    private val actions = ConcurrentCacheMap<Long, () -> Unit>()
    private val idLock = PlatformLock()
    private var nextId = 1L
    private val stub = ComAbiInteropBridge.createRawInt32Callback(parameterKinds = listOf(ComAbiValueKind.Pointer)) { args ->
        val data = args.singleOrNull() as? RawAddress ?: return@createRawInt32Callback KnownHResults.E_POINTER.value
        val userData = PlatformAbi.readPointerAt(data, 1)
        if (PlatformAbi.isNull(userData)) return@createRawInt32Callback KnownHResults.E_POINTER.value
        val action = actions[PlatformAbi.readInt64(userData)]
            ?: return@createRawInt32Callback KnownHResults.RO_E_CLOSED.value
        invokeContextCallbackAction(action)
    }

    fun dispatch(reference: ContextCallbackReference, action: () -> Unit): Int =
        PlatformAbi.confinedScope().use { scope ->
            val id = idLock.withLock { nextId++ }
            val userData = PlatformAbi.allocateInt64Slot(scope)
            PlatformAbi.writeInt64(userData, id)
            // Win64 ComCallData: two zero DWORDs followed by pUserDefined.
            val data = PlatformAbi.allocateBytes(scope, 16L)
            PlatformAbi.writeInt64(data, 0L)
            PlatformAbi.writePointer(data, 8L, userData)
            val iid = PlatformAbi.allocateBytes(scope, Guid.BYTE_SIZE.toLong())
            IID.ICallbackWithNoReentrancyToApplicationSTA.writeTo(iid)
            actions[id] = action
            try {
                tryDispatchContextCallback {
                    reference.comPtr.withCallPointer { pointer ->
                        ComVtableInvoker.invokeArgs(pointer, contextCallbackSlot, stub.pointer, data, iid, 5, RawAddress.Null)
                    }
                }
            } finally {
                actions.remove(id)
            }
        }
}
