package io.github.composefluent.winrt.runtime

import java.util.concurrent.ConcurrentHashMap

@PublishedApi
internal actual class PlatformManagedComInboundWeakReference actual constructor(value: Any) : AutoCloseable {
    @PublishedApi
    internal val reference = java.lang.ref.WeakReference(value)

    @PublishedApi
    internal actual inline fun get(): Any? = reference.get()

    actual override fun close() = Unit
}

internal actual fun platformCreateManagedComInboundBindingHandle(
    binding: ManagedComInboundBinding,
    canonicalObjectMemory: RawAddress,
): RawAddress = canonicalObjectMemory.also {
    managedComInboundBindings[canonicalObjectMemory.value] = binding
}

internal actual fun platformDisposeManagedComInboundBindingHandle(
    binding: ManagedComInboundBinding,
    platformHandle: RawAddress,
) {
    binding.weakReference?.close()
    managedComInboundBindings.remove(platformHandle.value, binding)
}

internal actual fun platformManagedComBaseTrustEntry(): RawAddress =
    allocateWin64ExecutableCode(buildManagedComBaseTrustStub(), "the managed COM BaseTrust entry")

internal actual fun platformManagedComPointerMethodEntry(index: Int, signature: ComMethodSignature): RawAddress = RawAddress.Null

internal actual fun platformCreateInspectableQueryInterfaceCallback(): NativeCallbackHandle =
    ComAbiInteropBridge.createRawWordComMethodCallback(IUnknownVftbl.QueryInterface) {
            thisWord, interfaceIdWord, resultWord, _, _, _, _ ->
        when {
            thisWord == 0L || interfaceIdWord == 0L || resultWord == 0L -> KnownHResults.E_POINTER.value
            FeatureSwitches.traceCcw -> WinRTInspectableComObject.invokeQueryInterfaceCallback(
                thisPointer = RawAddress(thisWord),
                interfaceIdPointer = RawAddress(interfaceIdWord),
                resultPointer = RawAddress(resultWord),
            )
            // A tracker taking its first COM owner needs a root transition even
            // for a local hit. Match the IID without allocating a Guid for it.
            else -> PlatformAbi.readGuidWords(RawAddress(interfaceIdWord)) { low, high ->
                WinRTInspectableComObject.invokeQueryInterfaceCallbackByAbiWords(
                    thisPointer = RawAddress(thisWord),
                    interfaceIdLowBits = low,
                    interfaceIdHighBits = high,
                    resultPointer = RawAddress(resultWord),
                )
            }
        }
    }.withManagedComFastPath(
        description = "the JVM managed COM QueryInterface stub",
        buildCode = ::buildManagedComQueryInterfaceStub,
    )

internal actual fun platformCreateInspectableAddRefCallback(): NativeCallbackHandle =
    ComAbiInteropBridge.createRawWordComMethodCallback(IUnknownVftbl.AddRef) { thisWord, _, _, _, _, _, _ ->
        WinRTInspectableComObject.invokeAddRefCallback(RawAddress(thisWord))
    }.withManagedComFastPath(
        description = "the JVM managed COM AddRef stub",
        buildCode = { fallbackAddress ->
            buildManagedComReferenceCountStub(
                minimumCurrentCount = managedComAddRefFastPathMinimumCount,
                delta = 1,
                fallbackAddress = fallbackAddress,
            )
        },
    )

internal actual fun platformCreateInspectableReleaseCallback(): NativeCallbackHandle =
    ComAbiInteropBridge.createRawWordComMethodCallback(IUnknownVftbl.Release) { thisWord, _, _, _, _, _, _ ->
        WinRTInspectableComObject.invokeReleaseCallback(RawAddress(thisWord))
    }.withManagedComFastPath(
        description = "the JVM managed COM Release stub",
        buildCode = { fallbackAddress ->
            buildManagedComReferenceCountStub(
                minimumCurrentCount = managedComReleaseFastPathMinimumCount,
                delta = -1,
                fallbackAddress = fallbackAddress,
            )
        },
    )

@PublishedApi
internal actual inline fun platformWinRTProjectionInboundBinding(
    thisWord: Long,
): ManagedComInboundBinding? {
    if (thisWord == 0L) return null
    managedComInboundBindings[thisWord]?.let { return it }
    val canonicalObjectWord = PlatformAbi.readPointerAt(
        RawAddress(thisWord),
        managedComInboundBindingSlot,
    ).value
    return if (canonicalObjectWord == 0L) null else managedComInboundBindings[canonicalObjectWord]
}

internal actual inline fun platformReadRegisteredManagedValue(thisWord: Long, unregistered: () -> Any?): Any? {
    val binding = platformTryWinRTProjectionInboundBinding(thisWord) ?: return unregistered()
    return binding.get()
}

internal actual fun platformTryWinRTProjectionInboundBinding(thisWord: Long): ManagedComInboundBinding? {
    if (thisWord == 0L) return null
    managedComInboundBindings[thisWord]?.let { return it }
    val objectMemory = RawAddress(thisWord)
    val vtable = PlatformAbi.readPointer(objectMemory)
    if (!WinRTInspectableComObject.isManagedVtablePointer(vtable)) {
        return null
    }
    val canonicalObjectWord = PlatformAbi.readPointerAt(
        objectMemory,
        managedComInboundBindingSlot,
    ).value
    return if (canonicalObjectWord == 0L) null else managedComInboundBindings[canonicalObjectWord]
}

@PublishedApi
internal val managedComInboundBindings = ConcurrentHashMap<Long, ManagedComInboundBinding>()

private fun NativeCallbackHandle.withManagedComFastPath(
    description: String,
    buildCode: (Long) -> ByteArray,
): NativeCallbackHandle =
    try {
        NativeCallbackHandle(
            pointer = allocateWin64ExecutableCode(
                code = buildCode(pointer.value),
                description = description,
            ),
            onClose = ::close,
        )
    } catch (failure: Throwable) {
        close()
        throw failure
    }

@PublishedApi
internal actual inline fun platformWinRTProjectionInboundManagedValue(thisWord: Long): Any? {
    val binding = platformWinRTProjectionInboundBinding(thisWord) ?: return null
    return if (binding.publishHotEntry()) binding.get() else null
}
