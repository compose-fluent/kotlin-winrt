package io.github.composefluent.winrt.runtime

internal object InteropRuntimeHooks {
    @kotlin.concurrent.Volatile
    private var augmentationGeneration: Any = Any()

    // Synthetic and boxed definitions own fixed interface lists. The provider decision can only
    // change when a feature switch or the augmentation generation changes.
    fun augmentFixedInterfaceDefinition(definition: WinRTCcwDefinition): WinRTCcwDefinition {
        val generation = augmentationGeneration
        val cached = definition.preparedAugmentation
        if (cached != null && cached.matchesSettings(
                generation,
                FeatureSwitches.enableDefaultCustomTypeMappings,
                FeatureSwitches.enableICustomPropertyProviderSupport,
            )
        ) {
            return cached.definition
        }
        return augmentInspectableDefinition(definition)
    }

    fun augmentInspectableDefinition(
        definition: WinRTCcwDefinition,
    ): WinRTCcwDefinition {
        val generation = augmentationGeneration
        val cached = definition.preparedAugmentation
        val customPropertyProvider =
            XamlSystemProjectionRuntimeHooks.defaultCustomPropertyProviderInterfaceDefinition(
                existingInterfaceDefinitions = definition.interfaceDefinitions,
            )
        val defaultCustomTypeMappings = FeatureSwitches.enableDefaultCustomTypeMappings
        val customPropertyProviderSupport = FeatureSwitches.enableICustomPropertyProviderSupport
        val customPropertyProviderIncluded = customPropertyProvider != null
        if (cached != null &&
            cached.matchesSettings(generation, defaultCustomTypeMappings, customPropertyProviderSupport) &&
            cached.customPropertyProviderIncluded == customPropertyProviderIncluded
        ) {
            return cached.definition
        }
        return initializeAugmentedDefinition(
            definition,
            generation,
            customPropertyProvider,
            defaultCustomTypeMappings,
            customPropertyProviderSupport,
        )
    }

    // CsWinRT GetVtableInfo keeps initialization separate from the cached lookup.
    private fun initializeAugmentedDefinition(
        definition: WinRTCcwDefinition,
        generation: Any,
        customPropertyProvider: WinRTInspectableInterfaceDefinition?,
        defaultCustomTypeMappings: Boolean,
        customPropertyProviderSupport: Boolean,
    ): WinRTCcwDefinition {
        val cacheable =
            definition.queryInterfaceFallback == null &&
                definition.interfaceDefinitions.all(::isHostValueHandler) &&
                definition.hiddenInterfaceDefinitions.all(::isHostValueHandler)
        val augmented = augmentInspectableDefinitionUncached(
            definition = definition,
            customPropertyProvider = customPropertyProvider,
        )
        if (cacheable) {
            // As in CsWinRT GetVtableInfo, concurrent initialization may compute equivalent
            // metadata; publish it as one immutable entry owned by the source definition.
            definition.preparedAugmentation = CachedAugmentedDefinition(
                generation,
                defaultCustomTypeMappings,
                customPropertyProviderSupport,
                customPropertyProvider != null,
                augmented,
            )
        }
        return augmented
    }

    internal fun clearForTests() {
        // Retained definitions must not reuse metadata from a previous registry/test generation.
        augmentationGeneration = Any()
    }

    private fun augmentInspectableDefinitionUncached(
        definition: WinRTCcwDefinition,
        customPropertyProvider: WinRTInspectableInterfaceDefinition?,
    ): WinRTCcwDefinition {
        val hasAuthoredMarshal = definition.interfaceDefinitions.any { it.interfaceId == IID.IMarshal }
        val authoredInterfaces = definition.interfaceDefinitions.filterNot {
            it.interfaceId in referenceAppendedInterfaceIds && it.interfaceId != IID.IMarshal
        }
        val augmentedInterfaces = buildList {
            addAll(authoredInterfaces)
            add(stringableInterfaceDefinition)
            customPropertyProvider?.let(::add)
            add(weakReferenceSourceInterfaceDefinition)
            if (!hasAuthoredMarshal) {
                add(marshalInterfaceDefinition)
            }
            add(agileObjectInterfaceDefinition)
            add(inspectableInterfaceDefinition)
            add(unknownInterfaceDefinition)
        }
        return definition.copy(
            interfaceDefinitions = augmentedInterfaces,
            hiddenInterfaceDefinitions = definition.hiddenInterfaceDefinitions +
                referenceTrackerTargetInterfaceDefinition +
                referenceTrackerExtensionInterfaceDefinition,
        )
    }

    private fun isHostValueHandler(definition: WinRTInspectableInterfaceDefinition): Boolean =
        definition.methods.all { method ->
            method.readsHostManagedValue || method.abiEntryPoint != null || method.rawWordHandler != null
        }

    internal class CachedAugmentedDefinition(
        val generation: Any,
        val defaultCustomTypeMappings: Boolean,
        val customPropertyProviderSupport: Boolean,
        val customPropertyProviderIncluded: Boolean,
        val definition: WinRTCcwDefinition,
    ) {
        // Only the fixed-list path records that this shape already satisfies a XAML ABI.
        @kotlin.concurrent.Volatile
        var xamlAbiRequiringNoAugmentation: XamlAbiContract? = null

        fun matchesSettings(generation: Any, mappings: Boolean, provider: Boolean): Boolean =
            this.generation === generation &&
                defaultCustomTypeMappings == mappings && customPropertyProviderSupport == provider
    }

    private val referenceAppendedInterfaceIds = setOf(
        IID.IStringable,
        IID.IWeakReferenceSource,
        IID.IReferenceTrackerTarget,
        IID.IReferenceTrackerExtension,
        IID.IMarshal,
        IID.IAgileObject,
        IID.IInspectable,
        IID.IUnknown,
    )

    // The actual tracker counter is owned by ManagedComHostState and dispatched by
    // WinRTInspectableComObject.invokeMethod. This definition is immutable shape metadata.
    private val referenceTrackerTargetInterfaceDefinition =
        WinRTInspectableInterfaceDefinition(
            interfaceId = IID.IReferenceTrackerTarget,
            baseKind = WinRTComInterfaceBaseKind.IUnknown,
            methods = listOf(
                WinRTInspectableMethodDefinition(ComMethodSignatures.HResult) { _, _ -> KnownHResults.S_OK.value },
                WinRTInspectableMethodDefinition(ComMethodSignatures.HResult) { _, _ -> KnownHResults.S_OK.value },
                WinRTInspectableMethodDefinition(ComMethodSignatures.HResult) { _, _ -> KnownHResults.S_OK.value },
                WinRTInspectableMethodDefinition(ComMethodSignatures.HResult) { _, _ -> KnownHResults.S_OK.value },
            ),
        )

    private val referenceTrackerExtensionInterfaceDefinition =
        WinRTInspectableInterfaceDefinition(
            interfaceId = IID.IReferenceTrackerExtension,
            baseKind = WinRTComInterfaceBaseKind.IUnknown,
            methods = emptyList(),
        )

    private val resolveWeakReferenceCallback by lazy {
        fixedComCallback(FixedComCallback.Resolve, ComMethodSignatures.HResult_Ptr_Ptr) { args ->
            val thisWord = (args[0] as RawAddress).value
            val iidWord = (args[1] as RawAddress).value
            val resultWord = (args[2] as RawAddress).value
            resolveWeakReferenceAtAbi(iidWord, resultWord) {
                val weak = winRTProjectionInboundManagedValue(thisWord) as? PlatformManagedWeakReference<*>
                    ?: return@fixedComCallback KnownHResults.E_POINTER.value
                weak.get()
            }
        }
    }

    private val weakReferenceSourceInterfaceDefinition by lazy {
        WinRTInspectableInterfaceDefinition(
            interfaceId = IID.IWeakReferenceSource,
            baseKind = WinRTComInterfaceBaseKind.IUnknown,
            methods = listOf(
                WinRTInspectableMethodDefinition(
                    signature = ComMethodSignatures.HResult_Ptr,
                    abiEntryPoint = managedWeakReferenceSourceEntryPoint,
                ),
            ),
        )
    }

    private val managedWeakReferenceDefinition by lazy {
        WinRTCcwDefinition(
            interfaceDefinitions = listOf(
                WinRTInspectableInterfaceDefinition(
                    interfaceId = IID.IWeakReference,
                    baseKind = WinRTComInterfaceBaseKind.IUnknown,
                    methods = listOf(
                        WinRTInspectableMethodDefinition(
                            signature = ComMethodSignatures.HResult_Ptr_Ptr,
                            abiEntryPoint = resolveWeakReferenceCallback.pointer,
                        ),
                    ),
                ),
            ),
            defaultInterfaceId = IID.IWeakReference,
        )
    }

    private val marshalInterfaceDefinition =
        WinRTInspectableInterfaceDefinition(
            interfaceId = IID.IMarshal,
            baseKind = WinRTComInterfaceBaseKind.IUnknown,
            methods = listOf(
                WinRTInspectableMethodDefinition(
                    signature = ComMethodSignatures.HResult_Ptr_Ptr_Int32_Ptr_Int32_Ptr,
                ) { _, rawArgs ->
                    val requestedInterfaceId = PlatformAbi.readGuid(rawArgs[0] as RawAddress)
                    val sourcePointer = rawArgs[1] as RawAddress
                    val destinationContext = rawArgs[2] as Int
                    val destinationContextPointer = rawArgs[3] as RawAddress
                    val flags = rawArgs[4] as Int
                    val resultOut = rawArgs[5] as RawAddress
                    PlatformAbi.writeGuid(
                        resultOut,
                        FreeThreadedMarshalerSupport.proxy().getUnmarshalClass(
                            interfaceId = requestedInterfaceId,
                            sourcePointer = sourcePointer,
                            destinationContext = destinationContext,
                            destinationContextPointer = destinationContextPointer,
                            flags = flags,
                        ),
                    )
                    KnownHResults.S_OK.value
                },
                WinRTInspectableMethodDefinition(
                    signature = ComMethodSignatures.HResult_Ptr_Ptr_Int32_Ptr_Int32_Ptr,
                ) { _, rawArgs ->
                    val requestedInterfaceId = PlatformAbi.readGuid(rawArgs[0] as RawAddress)
                    val sourcePointer = rawArgs[1] as RawAddress
                    val destinationContext = rawArgs[2] as Int
                    val destinationContextPointer = rawArgs[3] as RawAddress
                    val flags = rawArgs[4] as Int
                    val resultOut = rawArgs[5] as RawAddress
                    PlatformAbi.writeInt32(
                        resultOut,
                        FreeThreadedMarshalerSupport.proxy().getMarshalSizeMax(
                            interfaceId = requestedInterfaceId,
                            sourcePointer = sourcePointer,
                            destinationContext = destinationContext,
                            destinationContextPointer = destinationContextPointer,
                            flags = flags,
                        ).toInt(),
                    )
                    KnownHResults.S_OK.value
                },
                WinRTInspectableMethodDefinition(
                    signature = ComMethodSignatures.HResult_Ptr_Ptr_Ptr_Int32_Ptr_Int32,
                ) { _, rawArgs ->
                    FreeThreadedMarshalerSupport.proxy().marshalInterface(
                        streamPointer = rawArgs[0] as RawAddress,
                        interfaceId = PlatformAbi.readGuid(rawArgs[1] as RawAddress),
                        interfacePointer = rawArgs[2] as RawAddress,
                        destinationContext = rawArgs[3] as Int,
                        destinationContextPointer = rawArgs[4] as RawAddress,
                        flags = rawArgs[5] as Int,
                    )
                    KnownHResults.S_OK.value
                },
                WinRTInspectableMethodDefinition(
                    signature = ComMethodSignatures.HResult_Ptr_Ptr_Ptr,
                ) { _, rawArgs ->
                    val resultOut = rawArgs[2] as RawAddress
                    val resolved = FreeThreadedMarshalerSupport.proxy().unmarshalInterface(
                        streamPointer = rawArgs[0] as RawAddress,
                        interfaceId = PlatformAbi.readGuid(rawArgs[1] as RawAddress),
                    )
                    PlatformAbi.writePointer(resultOut, resolved?.useAndGetRef() ?: PlatformAbi.nullPointer)
                    KnownHResults.S_OK.value
                },
                WinRTInspectableMethodDefinition(
                    signature = ComMethodSignatures.HResult_Ptr,
                ) { _, rawArgs ->
                    FreeThreadedMarshalerSupport.proxy().releaseMarshalData(rawArgs[0] as RawAddress)
                    KnownHResults.S_OK.value
                },
                WinRTInspectableMethodDefinition(
                    signature = ComMethodSignatures.HResult_Int32,
                ) { _, rawArgs ->
                    FreeThreadedMarshalerSupport.proxy().disconnectObject(rawArgs[0] as Int)
                    KnownHResults.S_OK.value
                },
            ),
        )

    private val agileObjectInterfaceDefinition =
        WinRTInspectableInterfaceDefinition(
            interfaceId = IID.IAgileObject,
            baseKind = WinRTComInterfaceBaseKind.IUnknown,
            methods = emptyList(),
        )

    private val inspectableInterfaceDefinition =
        WinRTInspectableInterfaceDefinition(
            interfaceId = IID.IInspectable,
            methods = emptyList(),
        )

    private val unknownInterfaceDefinition =
        WinRTInspectableInterfaceDefinition(
            interfaceId = IID.IUnknown,
            baseKind = WinRTComInterfaceBaseKind.IUnknown,
            methods = emptyList(),
        )

    private val stringableInterfaceDefinition =
        WinRTInspectableInterfaceDefinition(
            interfaceId = IID.IStringable,
            methods = listOf(
                WinRTInspectableMethodDefinition(
                    signature = ComMethodSignature.of(ComAbiValueKind.Pointer),
                ) { managedValue, rawArgs ->
                    PlatformAbi.writePointer(
                        rawArgs[0] as RawAddress,
                        NativeStringMarshaller.toOwnedAbi(requireNotNull(managedValue).toString()),
                    )
                    KnownHResults.S_OK.value
                },
            ),
        )

    internal fun createHostedWeakReferencePointer(target: Any): RawAddress {
        // The IWeakReference CCW owns the weak handle, never its target. Its sole ABI
        // interface receives the initial reference, like ComInterfaceMarshaller.ConvertToUnmanaged.
        return WinRTInspectableComObject(
            interfaceDefinitions = managedWeakReferenceDefinition.interfaceDefinitions,
            defaultInterfaceId = managedWeakReferenceDefinition.defaultInterfaceId,
            managedValue = PlatformManagedWeakReference(target),
            shapeCacheKey = managedWeakReferenceDefinition,
        ).initialPrimaryReference()
    }

    // IWeakReference.Resolve clears the out before inspecting the IID or the target;
    // an expired target is success with a null output, on either platform.
    internal inline fun resolveWeakReferenceAtAbi(iidWord: Long, resultWord: Long, target: () -> Any?): Int {
        if (resultWord == 0L) return KnownHResults.E_POINTER.value
        val resultOut = RawAddress(resultWord)
        PlatformAbi.writePointer(resultOut, RawAddress.Null)
        if (iidWord == 0L) return KnownHResults.E_POINTER.value
        val live = target() ?: return KnownHResults.S_OK.value
        val interfaceId = PlatformAbi.readGuid(RawAddress(iidWord))
        if (live is WinRTInspectableComObject) return live.resolveWeakInterface(interfaceId, resultOut)
        PlatformAbi.writePointer(resultOut, ComWrappersSupport.acquireOwnedCcwForMarshaling(
            live, interfaceId.abiLowBits, interfaceId.abiHighBits,
        ))
        return KnownHResults.S_OK.value
    }
}

internal expect fun createManagedWeakReferencePointer(target: Any): RawAddress

internal expect val managedWeakReferenceSourceEntryPoint: RawAddress

internal fun getManagedWeakReferenceAtAbi(thisWord: Long, resultWord: Long): Int {
    if (resultWord == 0L) return KnownHResults.E_POINTER.value
    val out = RawAddress(resultWord)
    PlatformAbi.writePointer(out, RawAddress.Null)
    val target = winRTProjectionInboundBinding(thisWord)?.host?.weakReferenceTarget()
        ?: return KnownHResults.E_POINTER.value
    PlatformAbi.writePointer(out, createManagedWeakReferencePointer(target))
    return KnownHResults.S_OK.value
}

internal interface ManagedWeakReferenceSlot : AutoCloseable {
    /** Returns a null pointer when the previous reference is still owned by a caller. */
    fun tryAcquire(): RawAddress
}
