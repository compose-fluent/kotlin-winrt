package io.github.composefluent.winrt.runtime

/**
 * Type-level CCW metadata for closed delegates.
 *
 * The cache key identifies the closed WinMD descriptor and its boxed, raw-word or static
 * Invoke entry. No callback or managed target is retained by the definition, so every
 * delegate instance can safely share the augmented interface shape and vtables.
 */
internal object WinRTDelegateCcwTemplates {
    private val definitions = ConcurrentCacheMap<TemplateKey, WinRTCcwDefinition>()
    private val referenceValueCallback by lazy { platformCreateDelegateReferenceValueCallback() }
    @kotlin.concurrent.Volatile
    internal var generation = Any()
        private set

    internal class CachedDefinition(
        val generation: Any,
        val abiEntryPoint: RawAddress?,
        val definition: WinRTCcwDefinition,
        val rawWords: Boolean = false,
    )

    fun compatibility(descriptor: WinRTDelegateDescriptor): WinRTCcwDefinition =
        prepare(descriptor, null).definition

    fun rawWords(descriptor: WinRTDelegateDescriptor): WinRTCcwDefinition =
        prepare(descriptor, null, rawWords = true).definition

    fun static(
        descriptor: WinRTDelegateDescriptor,
        abiEntryPoint: RawAddress,
    ): WinRTCcwDefinition {
        // Keep the address unboxed on a static hit. A null entry denotes one of
        // the two managed invoke paths, never a static vtable slot.
        val cached = descriptor.cachedCcwDefinition
        if (cached != null && cached.generation === generation &&
            cached.abiEntryPoint != null && cached.abiEntryPoint.value == abiEntryPoint.value
        ) return cached.definition
        return prepare(descriptor, abiEntryPoint).definition
    }

    internal fun prepare(
        descriptor: WinRTDelegateDescriptor,
        abiEntryPoint: RawAddress?,
        rawWords: Boolean = false,
    ): CachedDefinition {
        val currentGeneration = generation
        val cached = descriptor.cachedCcwDefinition
        if (cached != null && cached.generation === currentGeneration &&
            cached.abiEntryPoint == abiEntryPoint && cached.rawWords == rawWords
        ) return cached
        val definition = definitions.computeIfAbsent(TemplateKey(descriptor, abiEntryPoint, rawWords)) { key ->
            createDefinition(key.descriptor, key.abiEntryPoint, key.rawWords)
        }
        return CachedDefinition(currentGeneration, abiEntryPoint, definition, rawWords).also {
            descriptor.cachedCcwDefinition = it
        }
    }

    internal fun clearForTests() {
        definitions.clear()
        generation = Any()
    }

    // The vtable supplies six explicit ABI words. The final pad matches
    // the argument supplied by the ordinary raw callback thunk.
    private val rawInvoke = ManagedComRawWordCallback { target, a, b, c, d, e, f ->
        (target as ComRawWordCallback).invoke(a, b, c, d, e, f, 0L)
    }

    private fun createDefinition(
        descriptor: WinRTDelegateDescriptor,
        abiEntryPoint: RawAddress?,
        rawWords: Boolean,
    ): WinRTCcwDefinition {
        val delegateReferenceInterfaceId = descriptor.referenceInterfaceId
        val invokeMethod = abiEntryPoint?.let { entryPoint ->
            WinRTInspectableMethodDefinition(
                signature = descriptor.functionSignature,
                abiEntryPoint = entryPoint,
            )
        } ?: run {
            val words = if (rawWords) rawInvoke else WinRTDelegateInvocationSupport.wordCallback(descriptor)
            if (words == null) WinRTDelegateInvocationSupport.indirectStructMethod(descriptor)?.let { return@run it }
            WinRTInspectableMethodDefinition(descriptor.functionSignature, managedRawWordHandler = words) { target, args ->
                // The vtable bridge gives this method an independent list on every invocation.
                WinRTDelegateInvocationSupport.invoke(descriptor, boxedDelegateCallback(target), args, ownsArgumentList = true)
            }
        }
        val definition = WinRTCcwDefinition(
            interfaceDefinitions = listOf(
                WinRTInspectableInterfaceDefinition(
                    interfaceId = descriptor.interfaceId,
                    baseKind = WinRTComInterfaceBaseKind.IUnknown,
                    methods = listOf(invokeMethod),
                ),
                createHostPropertyValueInterfaceDefinition(),
                WinRTInspectableInterfaceDefinition(
                    interfaceId = delegateReferenceInterfaceId,
                    methods = listOf(
                        WinRTInspectableMethodDefinition(
                            signature = ComMethodSignature.of(ComAbiValueKind.Pointer),
                            abiEntryPoint = referenceValueCallback.pointer,
                        ),
                    ),
                ),
                WinRTInspectableInterfaceDefinition(
                    interfaceId = IID.IInspectable,
                    methods = emptyList(),
                ),
            ),
            defaultInterfaceId = descriptor.interfaceId,
            runtimeClassName = descriptor.runtimeClassName,
        )
        return InteropRuntimeHooks.augmentInspectableDefinition(definition).also {
            // A static Invoke entry and its interface layout are shared by the closed delegate type.
            if (abiEntryPoint != null) it.hasSharedInterfaceLayout = true
        }
    }

    private data class TemplateKey(
        val descriptor: WinRTDelegateDescriptor,
        val abiEntryPoint: RawAddress?,
        val rawWords: Boolean,
    )
}

// Native can fill a fixed snapshot directly. JVM callers receiving several
// signatures benefit from reusing the existing ArrayList representation.
internal expect inline fun scalarCallbackValues(count: Int, read: (Int) -> Any?): List<Any?>

internal expect fun platformCreateDelegateReferenceValueCallback(): NativeCallbackHandle
internal expect fun platformIndirectStructDelegateEntry(signature: ComMethodSignature): RawAddress

/** CsWinRT code_writers.h write_reference_impl emits a fixed pointer-out entry for delegates. */
internal fun invokeDelegateReferenceValueCallback(thisPointer: RawAddress, resultPointer: RawAddress): Int {
    if (PlatformAbi.isNull(resultPointer)) return KnownHResults.E_POINTER.value
    return try {
        val host = winRTProjectionInboundBinding(thisPointer.value)?.host
            ?: return KnownHResults.E_POINTER.value
        // This entry is installed only by the delegate template above, whose
        // primary interface is the delegate. The result owns an independent ref.
        val pointer = host.tryAcquirePrimaryReference(knownManagedValue = null)
        if (PlatformAbi.isNull(pointer)) throw WinRTObjectDisposedException("Delegate COM host is already closed.")
        PlatformAbi.writePointer(resultPointer, pointer)
        KnownHResults.S_OK.value
    } catch (error: Throwable) {
        winRTProjectionInboundFailure(error)
    }
}

@Suppress("UNCHECKED_CAST")
private fun boxedDelegateCallback(target: Any?): (List<Any?>) -> Any? =
    target as? (List<Any?>) -> Any? ?: error("Delegate CCW host does not contain its callback.")

internal object WinRTDelegateInvocationSupport {
    fun wordCallback(descriptor: WinRTDelegateDescriptor): ManagedComRawWordCallback? {
        if (FeatureSwitches.traceCcw || descriptor.interfaceId == IID.IReferenceTrackerTarget) return null
        // Preserve reader selection when the descriptor changed since the ABI layout was built.
        scalarCallback(descriptor)?.let { return it }
        if (descriptor.returnKind != WinRTDelegateValueKind.UNIT) return null
        val layout = descriptor.functionSignature.explicitParameterKinds
        if (layout.singleOrNull() == ComAbiValueKind.Pointer) {
            // The ABI slot is fixed, but the descriptor can still change between calls.
            return ManagedComRawWordCallback { target, pointer, _, _, _, _, _ ->
                invokeSafely(descriptor) {
                    boxedDelegateCallback(target)(
                        WinRTDelegateAbiMarshaller.decodePointerArguments(descriptor, RawAddress(pointer)),
                    )
                    KnownHResults.S_OK.value
                }
            }
        }
        return null
    }

    // A closed delegate supplies its scalar readers once. The raw vtable thunk
    // already carries scalar bits and the optional out pointer in separate words.
    private fun scalarCallback(descriptor: WinRTDelegateDescriptor): ManagedComRawWordCallback? {
        val slots = descriptor.functionSignature.explicitParameterKinds.size
        if (slots > 6 || descriptor.parameterTypeHandles.any { it != null }) return null
        val readers = descriptor.parameterKinds.map { it.scalarReader ?: return null }
        val hasResult = descriptor.returnKind != WinRTDelegateValueKind.UNIT
        // A changed parameter list cannot move the result into a former input slot.
        if (hasResult && readers.size != slots - 1) return null
        return ManagedComRawWordCallback { target, a, b, c, d, e, f ->
            invokeSafely(descriptor) {
                val result = if (hasResult) rawComCallbackWord(readers.size, a, b, c, d, e, f) else 0L
                if (hasResult && result == 0L) return@invokeSafely KnownHResults.E_POINTER.value
                val arguments = when (readers.size) {
                    0 -> emptyList()
                    1 -> singleValueList(readers[0].fromBits(a))
                    else -> scalarCallbackValues(readers.size) { index ->
                        readers[index].fromBits(rawComCallbackWord(index, a, b, c, d, e, f))
                    }
                }
                val value = boxedDelegateCallback(target)(arguments)
                if (hasResult) WinRTDelegateAbiMarshaller.writeReturnValue(descriptor, value, RawAddress(result))
                KnownHResults.S_OK.value
            }
        }
    }

    // Install the direct two-address entry on this method only. A raw event or an
    // ordinary CCW can have the same signature but require the boxed struct path.
    fun indirectStructMethod(descriptor: WinRTDelegateDescriptor): WinRTInspectableMethodDefinition? {
        if (FeatureSwitches.traceCcw || descriptor.interfaceId == IID.IReferenceTrackerTarget ||
            descriptor.returnKind != WinRTDelegateValueKind.UNIT ||
            descriptor.parameterTypeHandles !== emptyList<WinRTTypeHandle?>() ||
            !WinRTDelegateAbiMarshaller.hasFixedPair(descriptor.parameterKinds)
        ) return null
        val entry = platformIndirectStructDelegateEntry(descriptor.functionSignature)
        if (PlatformAbi.isNull(entry)) return null
        return WinRTInspectableMethodDefinition(descriptor.functionSignature, entry) { target, a, b, _, _, _, _ ->
            invokeSafely(descriptor) {
                boxedDelegateCallback(target)(
                    WinRTDelegateAbiMarshaller.decodeIndirectPair(descriptor, RawAddress(a), RawAddress(b)),
                )
                KnownHResults.S_OK.value
            }
        }
    }

    fun invoke(
        descriptor: WinRTDelegateDescriptor,
        callback: (List<Any?>) -> Any?,
        rawArguments: List<Any?>,
        ownsArgumentList: Boolean = false,
    ): Int =
        invokeSafely(descriptor) {
            val slots = descriptor.functionSignature.explicitParameterKinds.size
            WinRTDelegateAbiMarshaller.requireArgumentCount(rawArguments, slots)
            val hasResult = descriptor.returnKind != WinRTDelegateValueKind.UNIT
            val out = if (hasResult) {
                val address = rawArguments.last() as? RawAddress
                    ?: error("Non-unit delegate invocation requires a trailing ABI return buffer.")
                if (PlatformAbi.isNull(address)) return@invokeSafely KnownHResults.E_POINTER.value
                address
            } else RawAddress.Null

            // A mutable descriptor can expand an input while another argument is being
            // projected. Never expose the output address to the input readers.
            val inputs = when {
                !hasResult -> rawArguments
                slots == 1 -> emptyList()
                ownsArgumentList && rawArguments is ArrayList<Any?> -> rawArguments.apply { removeAt(lastIndex) }
                else -> rawArguments.subList(0, slots - 1)
            }
            val arguments = WinRTDelegateAbiMarshaller.decodeInvocationArguments(descriptor, inputs, ownsArgumentList)
            val value = callback(arguments)
            if (hasResult) WinRTDelegateAbiMarshaller.writeReturnValue(descriptor, value, out)
            KnownHResults.S_OK.value
        }

    private inline fun invokeSafely(descriptor: WinRTDelegateDescriptor, action: () -> Int): Int =
        try {
            action()
        } catch (error: Throwable) {
            if (FeatureSwitches.traceCcw) {
                println("winrt-delegate: Invoke failed for ${descriptor.runtimeClassName ?: descriptor.interfaceId}: ${error::class.qualifiedName}: ${error.message}")
                error.printStackTrace()
            }
            platformSetErrorInfo(error)
            platformHResultFromThrowable(error).value
        }
}

class WinRTDelegateReference internal constructor(
    comPtr: ComPtr,
    val descriptor: WinRTDelegateDescriptor,
) : ComObjectReference(comPtr) {
    internal constructor(
        pointer: RawAddress,
        descriptor: WinRTDelegateDescriptor,
    ) : this(
        ComPtr.create(pointer.asRawComPtr(), descriptor.interfaceId),
        descriptor,
    )

    companion object {
        internal fun adoptPrimary(
            pointer: RawAddress,
            descriptor: WinRTDelegateDescriptor,
            marshalingType: WinRTObjectReferenceMarshalingType,
        ): WinRTDelegateReference {
            val owner = createProjectedResultOwner(pointer.asRawComPtr(), descriptor.interfaceId, marshalingType)
            return ComWrappersSupport.withProjectionFailureCleanup(owner) { WinRTDelegateReference(owner, descriptor) }
        }

        fun fromOwnedReference(
            reference: IUnknownReference,
            descriptor: WinRTDelegateDescriptor,
        ): WinRTDelegateReference = WinRTDelegateReference(reference.comPtr, descriptor)

        fun fromAbi(
            pointer: RawAddress,
            descriptor: WinRTDelegateDescriptor,
        ): WinRTDelegateReference? =
            if (PlatformAbi.isNull(pointer)) {
                null
            } else {
                WinRTDelegateReference(pointer, descriptor)
            }
    }

    fun invokeAbi(arguments: List<Any?>): HResult {
        require(arguments.size == descriptor.parameterKinds.size) {
            "ABI argument count ${arguments.size} must match delegate parameter count ${descriptor.parameterKinds.size}."
        }
        return invokeAbiWithValidatedArguments(arguments, checked = false)
    }

    private fun invokeAbiWithValidatedArguments(arguments: List<Any?>, checked: Boolean): HResult {
        if (descriptor.parameterKinds.isEmpty() && descriptor.returnKind == WinRTDelegateValueKind.UNIT) {
            return invokeSlot(checked) { ComVtableInvoker.invoke(it, WinRTDelegateVftblSlots.Invoke) }
        }
        return WinRTDelegateAbiMarshaller.withArgumentWords(descriptor, arguments, hasResultSlot = false) { words ->
            invokeSlot(checked) { descriptor.preparedCall.invoke(it, WinRTDelegateVftblSlots.Invoke, words) }
        }
    }

    fun invoke(arguments: List<Any?>): Any? {
        val count = arguments.size
        require(count == descriptor.parameterKinds.size) {
            "Argument count ${arguments.size} must match delegate parameter count ${descriptor.parameterKinds.size}."
        }
        val reader = descriptor.parameterlessScalarResult
        if (reader != null && count == 0) {
            return comPtr.withCallPointer { pointer ->
                reader.fromBits(readScalarGetterBits(pointer.asRawAddress(), WinRTDelegateVftblSlots.Invoke))
            }
        }
        return when (descriptor.returnKind) {
            WinRTDelegateValueKind.UNIT -> {
                invokeAbiWithValidatedArguments(arguments, checked = true)
                Unit
            }
            WinRTDelegateValueKind.GUID ->
                acquireNativeStructScratchFrame(Guid.BYTE_SIZE.toLong(), Long.SIZE_BYTES.toLong()).use {
                    invokeReturning(arguments, it.pointer)
                }
            WinRTDelegateValueKind.STRUCT -> {
                val layout = checkNotNull(descriptor.returnStructAdapter).layout
                acquireNativeStructScratchFrame(layout.sizeBytes, layout.alignmentBytes).use {
                    invokeReturning(arguments, it.pointer)
                }
            }
            else -> acquireNativeScalarScratchFrame().use { invokeReturning(arguments, it.pointer) }
        }
    }

    // Typed Invoke must translate a failing HRESULT before releasing the receiver or any input.
    // Raw invokeAbi returns it unchanged. Use a concrete Int across try to avoid Native boxing.
    private inline fun invokeSlot(
        checked: Boolean,
        crossinline onSuccess: () -> Unit = {},
        crossinline call: (RawComPtr) -> Int,
    ): HResult {
        val lease = beginCallWithState()
        val result = try {
            val hr = call(pointerForCallState(lease))
            if (checked) {
                WinRTPlatformApi.checkSucceededRaw(hr)
                onSuccess()
            }
            hr
        } catch (failure: Throwable) {
            ComWrappersSupport.rethrowAfterProjectionCleanup(failure) { endCallWithState(lease) }
        }
        endCallWithState(lease)
        return HResult(result)
    }

    private fun invokeReturning(arguments: List<Any?>, resultOut: RawAddress): Any? {
        var initialized = false
        try {
            WinRTDelegateAbiMarshaller.withArgumentWords(descriptor, arguments, hasResultSlot = true) { words ->
                words[words.lastIndex] = resultOut.value
                // A successful result is ours even if ending the receiver lease fails.
                invokeSlot(checked = true, onSuccess = { initialized = true }) { pointer ->
                    descriptor.preparedCall.invoke(pointer, WinRTDelegateVftblSlots.Invoke, words)
                }
                Unit
            }
        } catch (failure: Throwable) {
            WinRTDelegateAbiMarshaller.discardReturnAfterFailure(descriptor, resultOut, initialized, failure)
        }
        return WinRTDelegateAbiMarshaller.decodeReturnValue(descriptor, resultOut)
    }
}
