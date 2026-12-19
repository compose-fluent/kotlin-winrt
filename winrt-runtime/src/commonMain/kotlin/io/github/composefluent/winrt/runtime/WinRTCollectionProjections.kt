package io.github.composefluent.winrt.runtime

import kotlin.collections.AbstractList
import kotlin.collections.AbstractMap
import kotlin.collections.AbstractMutableList
import kotlin.collections.AbstractMutableMap
import kotlin.reflect.KClass

/**
 * Runtime projection helper layer corresponding to `.cswinrt/src/WinRT.Runtime/Projections/IEnumerable*`,
 * `IList*`, `IReadOnlyList*`, `IDictionary*`, and `IReadOnlyDictionary*`.
 *
 * This slice owns RCW/CCW helper structure and `CreateMarshaler` / `FromManaged` / `FromAbi` paths.
 * Reference elements use pointer marshalers; value elements reuse the registered typed ABI
 * descriptor used by value boxing. Collection behavior is shared by all generated projections.
 */
open class WinRTReferenceValueAdapter<T>(
    val projectedTypeName: String,
    val typeSignature: WinRTTypeSignature,
    val projector: (IUnknownReference?) -> T,
    // Non-null COM-reference construction hook, not a public marshaling operation.
    // Consumers use createInputMarshaler/createOutputMarshaler (CsWinRT CreateMarshaler/FromManaged),
    // which also handle null references, HSTRINGs, and boxed value representations.
    internal val marshaller: (T) -> ComObjectReference,
) {
    // A custom adapter can override marshaling independently of its projected name and ABI.
    internal open val projectionMapping: Any? = Any()

    internal open val supportsPreviousRuntimeClass: Boolean get() = false

    // A miss leaves this map's ABI result owned, including on nullable layers.
    internal open fun projectAfterMapCacheMiss(pointer: RawAddress): T = projectOwnedAbi(pointer)

    internal open fun projectOwnedAbiWithPrevious(
        pointer: RawAddress, previous: Any?, priorEntry: RcwIdentityReference?, witness: WinRTMapResultWitness,
    ): T = projectOwnedAbi(pointer)

    internal open val valueAbi: WinRTValueAdapter<*>? = null

    // Shape can be selected before a custom value descriptor is registered.
    internal open val usesValueAbi: Boolean get() = valueAbi != null

    /** Default projected value, independent of unmarshaling a null IReference<T>. */
    open fun defaultValue(): T = error("No projected default for $projectedTypeName")

    open val abiValueIsComReference: Boolean = true

    open fun createInputMarshaler(value: T): WinRTObjectMarshaler =
        marshaller(value).let { reference ->
            WinRTObjectMarshaler(reference.pointer.asRawAddress(), reference)
        }

    /**
     * Runs an ABI operation while keeping the input representation alive for the duration of
     * the call.  Reference adapters can override this when the ABI view is already borrowed and
     * no owning marshaler object is needed.
     */
    open fun <R> withInputAbi(
        value: T,
        action: (RawAddress) -> R,
    ): R =
        createInputMarshaler(value).use { marshaled ->
            action(marshaled.abi)
        }

    open fun <R> withInputAbiAndPointerOut(
        value: T,
        action: (inputAbi: RawAddress, resultOut: RawAddress) -> R,
    ): R =
        withInputAbi(value) { inputAbi ->
            acquireNativeScalarScratchFrame(clear = true).use { frame ->
                action(inputAbi, frame.pointer)
            }
        }

    internal open fun <R> withInputAbiAndPointerOutRaw(
        value: T,
        action: RawAddressPairAction<R>,
    ): R =
        withInputAbiAndPointerOut(value) { inputAbi, resultOut ->
            action.invoke(inputAbi, resultOut)
        }

    // The closed key adapter selects the calling convention once per projected map.
    internal open fun <V> mapLookup(
        reference: WinRTCollectionReferenceBase, values: WinRTReferenceValueAdapter<V>,
    ): (T) -> V? = ReferenceMapLookup(reference, this, values)

    open fun createOutputMarshaler(value: T): WinRTObjectMarshaler =
        marshaller(value).let { reference ->
            WinRTObjectMarshaler(reference.acquireOwnedPointer().asRawAddress(), reference)
        }

    open fun projectAbi(pointer: RawAddress): T {
        val reference = if (PlatformAbi.isNull(pointer)) {
            null
        } else {
            IUnknownReference(pointer.asRawComPtr(), preventReleaseOnDispose = true)
        }
        return try {
            projector(reference)
        } finally {
            reference?.close()
        }
    }

    open fun projectOwnedAbi(pointer: RawAddress): T =
        try {
            projectAbi(pointer)
        } finally {
            disposeAbi(pointer)
        }

    open fun disposeAbi(pointer: RawAddress) {
        if (!PlatformAbi.isNull(pointer)) {
            disposeComAbi(pointer)
        }
    }
}

object WinRTReferenceValueAdapters {
    private data class GeneratedRuntimeClassMapping(val projectedType: KClass<*>, val typeHandle: WinRTTypeHandle)
    private data class NullableMapping(val underlying: Any?)

    // Nullability changes only the null result. For non-null values the
    // adapter's generated mapping identifies its declared Kotlin class.
    internal fun generatedMapValueType(adapter: WinRTReferenceValueAdapter<*>): KClass<*>? {
        var mapping = adapter.projectionMapping
        while (mapping is NullableMapping) mapping = mapping.underlying
        return (mapping as? GeneratedRuntimeClassMapping)?.projectedType
    }
    private data class ValueMapping(
        val projectedType: KClass<*>,
        val projectedName: String,
        val signature: String,
        val nullableInterfaceId: Guid,
    )

    /** Adopts the typed interface result into the generated wrapper, like C++/WinRT's ABI receiver. */
    fun <T : Any> generatedInterface(
        name: String,
        signature: WinRTTypeSignature,
        type: WinRTTypeHandle,
        wrap: (IUnknownReference) -> T,
    ): WinRTReferenceValueAdapter<T> {
        val callbackKey = LegacyInterfaceMapping.callbacks.getOrPut(wrap) { Any() }
        return interfaceAdapter(name, signature, type, LegacyInterfaceMapping(name, signature.render(), type, callbackKey), wrap)
    }

    /** Shared mapping for generated calls to the declared Kotlin interface's Metadata.wrap. */
    fun <T : Any> generatedInterface(
        projectedType: KClass<in T>,
        name: String,
        signature: WinRTTypeSignature,
        type: WinRTTypeHandle,
        wrap: (IUnknownReference) -> T,
    ): WinRTReferenceValueAdapter<T> =
        interfaceAdapter(name, signature, type, GeneratedInterfaceMapping(projectedType, type), wrap)

    private data class LegacyInterfaceMapping(
        val projectedName: String,
        val signature: String,
        val type: WinRTTypeHandle,
        val callbackKey: Any,
    ) {
        companion object {
            // Independent factories can reuse the exact callback. Cache only its detached identity.
            val callbacks = WeakKeyStateMap<Any, Any>().also { it.enableGcReclamation() }
        }
    }

    private data class GeneratedInterfaceMapping(val projection: KClass<*>, val type: WinRTTypeHandle)

    private fun <T : Any> interfaceAdapter(
        name: String,
        signature: WinRTTypeSignature,
        type: WinRTTypeHandle,
        mapping: Any,
        wrap: (IUnknownReference) -> T,
    ): WinRTReferenceValueAdapter<T> = OwnedInterfaceAdapter(
        name, signature, type, mapping,
        fromOwned = { pointer ->
            require(!PlatformAbi.isNull(pointer)) { "Expected a non-null $name interface result." }
            val reference = winRTAdoptProjectedInterfaceReference(pointer, type.interfaceId)
            ComWrappersSupport.withProjectionFailureCleanup(reference) { wrap(reference) }
        },
        detach = { value -> acquireProjectedAbiOr(value, type) { ComWrappersSupport.detachCCWForObject(value, type.interfaceId) } },
    )

    /** CsWinRT MarshalInterface<T>: a null COM reference round-trips as null.
     * This adapts reference elements without changing their WinRT signature/IID.
     * HSTRING and value-type adapters retain their own marshaling semantics.
     */
    fun <T> nullableReference(adapter: WinRTReferenceValueAdapter<T>): WinRTReferenceValueAdapter<T?> {
        require(adapter.abiValueIsComReference)
        return object : WinRTReferenceValueAdapter<T?>(
            projectedTypeName = adapter.projectedTypeName,
            typeSignature = adapter.typeSignature,
            projector = { reference -> reference?.let(adapter.projector) },
            marshaller = { value -> adapter.marshaller(requireNotNull(value)) },
        ) {
            override val projectionMapping: Any = NullableMapping(adapter.projectionMapping)
            override val supportsPreviousRuntimeClass: Boolean get() = adapter.supportsPreviousRuntimeClass

            override fun projectAfterMapCacheMiss(pointer: RawAddress): T? =
                if (PlatformAbi.isNull(pointer)) null else adapter.projectAfterMapCacheMiss(pointer)

            override fun projectOwnedAbiWithPrevious(
                pointer: RawAddress, previous: Any?, priorEntry: RcwIdentityReference?, witness: WinRTMapResultWitness,
            ): T? = if (PlatformAbi.isNull(pointer)) null else
                adapter.projectOwnedAbiWithPrevious(pointer, previous, priorEntry, witness)

            override fun defaultValue(): T? = null

            override fun <R> withInputAbi(value: T?, action: (RawAddress) -> R): R =
                if (value == null) action(RawAddress.Null) else adapter.withInputAbi(value, action)

            override fun createInputMarshaler(value: T?): WinRTObjectMarshaler =
                if (value == null) WinRTObjectMarshaler(PlatformAbi.nullPointer) else adapter.createInputMarshaler(value)

            override fun createOutputMarshaler(value: T?): WinRTObjectMarshaler =
                if (value == null) WinRTObjectMarshaler(PlatformAbi.nullPointer) else adapter.createOutputMarshaler(value)

            override fun projectAbi(pointer: RawAddress): T? =
                if (PlatformAbi.isNull(pointer)) null else adapter.projectAbi(pointer)

            override fun projectOwnedAbi(pointer: RawAddress): T? =
                if (PlatformAbi.isNull(pointer)) null else adapter.projectOwnedAbi(pointer)

            override fun disposeAbi(pointer: RawAddress) = adapter.disposeAbi(pointer)
        }
    }

    val string: WinRTReferenceValueAdapter<String> =
        object : WinRTReferenceValueAdapter<String>(
            projectedTypeName = "String",
            typeSignature = WinRTTypeSignature.string(),
            projector = { reference ->
                if (reference == null) {
                    ""
                } else {
                    WinRTReferenceReference(
                        pointer = reference.pointer.asRawAddress(),
                        interfaceId = IID.NullableString,
                        preventReleaseOnDispose = true,
                    ).use { valueReference ->
                        ValueBoxingInterop.readReferenceValue(IID.NullableString, valueReference) as? String ?: ""
                    }
                }
            },
            marshaller = { value -> ComWrappersSupport.createCCWForObject(value, IID.NullableString) },
        ) {
            override val projectionMapping: Any? get() = null

            // Kotlin projects HSTRING as non-null String, so CLR default(string) = null
            // maps to the empty string here, just as a zero HSTRING does.
            override fun defaultValue(): String = ""

            override val abiValueIsComReference: Boolean = false

            override fun createInputMarshaler(value: String): WinRTObjectMarshaler {
                val marshaler = NativeStringMarshaller.createMarshaler(value)
                return WinRTObjectMarshaler(NativeStringMarshaller.getAbi(marshaler), marshaler)
            }

            override fun <R> withInputAbi(
                value: String,
                action: (RawAddress) -> R,
            ): R =
                withNativeHStringReferenceAbi(value) { handle, _ ->
                    action(handle)
                }

            override fun <R> withInputAbiAndPointerOut(
                value: String,
                action: (inputAbi: RawAddress, resultOut: RawAddress) -> R,
            ): R = withNativeHStringReferenceAbi(value) { inputAbi, resultOut ->
                action(inputAbi, resultOut)
            }

            override fun <R> withInputAbiAndPointerOutRaw(
                value: String,
                action: RawAddressPairAction<R>,
            ): R = withNativeHStringReferenceAbi(value, action)

            override fun <V> mapLookup(
                reference: WinRTCollectionReferenceBase, values: WinRTReferenceValueAdapter<V>,
            ): (String) -> V? = stringMapLookup(reference, values)

            override fun createOutputMarshaler(value: String): WinRTObjectMarshaler {
                val hstring = NativeStringMarshaller.fromManaged(value)
                return WinRTObjectMarshaler(NativeStringMarshaller.getAbi(hstring))
            }

            override fun projectAbi(pointer: RawAddress): String =
                NativeStringMarshaller.fromAbi(pointer)

            override fun disposeAbi(pointer: RawAddress) {
                NativeStringMarshaller.disposeAbi(pointer)
            }
        }

    val inspectable: WinRTReferenceValueAdapter<IInspectableReference> =
        WinRTReferenceValueAdapter(
            projectedTypeName = "io.github.composefluent.winrt.runtime.IInspectableReference",
            typeSignature = WinRTTypeSignature.object_(),
            projector = { reference ->
                reference?.asInspectable() ?: IInspectableReference(PlatformAbi.nullComPtr, IID.IInspectable)
            },
            marshaller = { value -> IInspectableReference(value.acquireOwnedPointer(), IID.IInspectable) },
        )

    val object_: WinRTReferenceValueAdapter<Any?> =
        object : WinRTReferenceValueAdapter<Any?>(
            projectedTypeName = "Any?",
            typeSignature = WinRTTypeSignature.object_(),
            projector = { reference ->
                WinRTObjectMarshaller.fromAbi(reference?.pointer?.asRawAddress() ?: PlatformAbi.nullPointer)
            },
            marshaller = { value ->
                ComWrappersSupport.createCCWForObject(requireNotNull(value), IID.IInspectable)
            },
        ) {
            override fun defaultValue(): Any? = null

            override fun createInputMarshaler(value: Any?): WinRTObjectMarshaler =
                WinRTObjectMarshaller.createMarshaler(value)

            // CsWinRT MarshalInspectable<T>.FromManaged detaches the caller's owned output.
            // Closing this transfer carrier must leave that reference in the ABI result slot.
            override fun createOutputMarshaler(value: Any?): WinRTObjectMarshaler {
                val abi = WinRTObjectMarshaller.fromManaged(value)
                return try {
                    WinRTObjectMarshaler(abi)
                } catch (error: Throwable) {
                    try {
                        disposeAbi(abi)
                    } catch (cleanupError: Throwable) {
                        error.addSuppressed(cleanupError)
                    }
                    throw error
                }
            }
        }

    fun <T : Any> valueType(
        projectedType: KClass<T>,
        projectedTypeName: String,
        typeSignature: WinRTTypeSignature,
    ): WinRTReferenceValueAdapter<T> =
        valueType(
            projectedType = projectedType,
            projectedTypeName = projectedTypeName,
            typeSignature = typeSignature,
            nullableInterfaceId = ParameterizedInterfaceId.createFromParameterizedInterface(
                "61C17706-2D65-11E0-9AE8-D48564015472",
                typeSignature,
            ),
        )

    fun <T : Any> valueType(
        projectedType: KClass<T>,
        projectedTypeName: String,
        typeSignature: WinRTTypeSignature,
        nullableInterfaceId: Guid,
    ): WinRTReferenceValueAdapter<T> =
        object : WinRTReferenceValueAdapter<T>(
            projectedTypeName = projectedTypeName,
            typeSignature = typeSignature,
            projector = { reference ->
                val inspectable = reference?.asInspectable()
                    ?: throw WinRTInvalidCastException(
                        "Expected non-null IReference<$projectedTypeName> value.",
                        HResult(TYPE_E_TYPEMISMATCH),
                    )
                try {
                    WinRTValueBoxing.tryProjectInspectableAsType(inspectable, projectedType) as? T
                        ?: throw WinRTInvalidCastException(
                            "Unable to project IReference<$projectedTypeName> value.",
                            HResult(TYPE_E_TYPEMISMATCH),
                        )
                } finally {
                    inspectable.close()
                }
            },
            marshaller = { value -> ComWrappersSupport.createCCWForObject(value, nullableInterfaceId) },
        ) {
            override val projectionMapping: Any =
                ValueMapping(projectedType, projectedTypeName, typeSignature.render(), nullableInterfaceId)

            @Suppress("UNCHECKED_CAST")
            override fun defaultValue(): T = defaultWinRTValue(projectedType) as T

            override val usesValueAbi: Boolean get() = true

            override val valueAbi: WinRTValueAdapter<*> by lazy {
                ValueBoxingInterop.requireValueAdapter(projectedType)
            }
        }

    @Suppress("UNCHECKED_CAST")
    fun <T : Any> runtimeClass(
        projectedType: KClass<T>,
        projectedTypeName: String,
        defaultInterfaceId: Guid,
        fallbackProjector: (IInspectableReference) -> T,
    ): WinRTReferenceValueAdapter<T> =
        runtimeClass(
            projectedType = projectedType,
            typeHandle = WinRTTypeHandle(projectedTypeName, defaultInterfaceId),
            fallbackProjector = fallbackProjector,
        )

    /**
     * Uses generated Metadata.wrap as the owner of runtime-class selection and RCW publication,
     * matching CsWinRT's statically typed ComWrappers callback. [wrap] must consume its owned
     * default-interface reference on success and failure. Custom projectors use [runtimeClass].
     */
    @Suppress("UNCHECKED_CAST")
    fun <T : Any> generatedRuntimeClass(
        projectedType: KClass<T>,
        typeHandle: WinRTTypeHandle,
        wrap: (IInspectableReference) -> T,
    ): WinRTReferenceValueAdapter<T> =
        object : RuntimeClassAdapter<T>(projectedType, typeHandle, wrap) {
            // Independent generated owners call the same Metadata.wrap for this class and handle.
            // The runtimeClass factory for custom projection callbacks keeps its own mapping.
            override val projectionMapping: Any = GeneratedRuntimeClassMapping(projectedType, typeHandle)
            override val supportsPreviousRuntimeClass: Boolean get() = true

            override fun projectAfterMapCacheMiss(pointer: RawAddress): T = projectAfterHotMiss(pointer)

            override fun projectOwnedAbiWithPrevious(
                pointer: RawAddress, previous: Any?, priorEntry: RcwIdentityReference?, witness: WinRTMapResultWitness,
            ): T {
                val cached = ComWrappersSupport.tryConsumePreviousRcwForOwnedRuntimeClass(
                    pointer, projectedType, previous, priorEntry, witness,
                )
                return if (cached == null) projectAfterHotMiss(pointer) else cached as T
            }

            override fun projectOwnedAbi(pointer: RawAddress): T {
                // Custom wrappers can advertise the same WinRT type handle without
                // implementing the generated Kotlin class. Check both caches by class.
                ComWrappersSupport.tryConsumeCachedRcwForOwnedRuntimeClass(pointer, projectedType)?.let { return it as T }
                return projectAfterHotMiss(pointer)
            }

            private fun projectAfterHotMiss(pointer: RawAddress): T {
                ComWrappersSupport.tryConsumeExistingRcwForOwnedRuntimeClass(pointer, projectedType)?.let { return it as T }
                return wrapOwnedAbi(pointer)
            }

            // The generated callback runs only on a cache miss. Keep its temporary owners
            // and error-message roots out of Native's cache-hit GC frame.
            private fun wrapOwnedAbi(pointer: RawAddress): T {
                if (PlatformAbi.isNull(pointer)) {
                    throw WinRTInvalidCastException("Expected non-null $projectedTypeName value.", HResult(TYPE_E_TYPEMISMATCH))
                }
                return wrap(InspectableReference(ComPtr.createForOwnedAbi(pointer.asRawComPtr(), typeHandle.interfaceId)))
            }
        }

    @Suppress("UNCHECKED_CAST")
    fun <T : Any> runtimeClass(
        projectedType: KClass<T>,
        typeHandle: WinRTTypeHandle,
        fallbackProjector: (IInspectableReference) -> T,
    ): WinRTReferenceValueAdapter<T> {
        val projectedTypeName = typeHandle.projectedTypeName
        return object : RuntimeClassAdapter<T>(projectedType, typeHandle, fallbackProjector) {
            private val ownedFactory: (IUnknownReference, WinRTTypeHandle) -> T = { reference, _ ->
                val inspectable = reference.asInspectable()
                var transferredToFallback = false
                try {
                    val projected = fallbackProjector(inspectable)
                    if (!projectedType.isInstance(projected)) {
                        throw WinRTInvalidCastException(
                            "Unable to project $projectedTypeName value.",
                            HResult(TYPE_E_TYPEMISMATCH),
                        )
                    }
                    transferredToFallback = true
                    projected
                } finally {
                    // The original owned interface is always consumed here. The inspectable
                    // reference is transferred to the generated wrapper only on success.
                    reference.close()
                    if (!transferredToFallback) {
                        inspectable.close()
                    }
                }
            }

            override fun projectOwnedAbi(pointer: RawAddress): T {
                return ComWrappersSupport.createRcwForOwnedRuntimeClass(
                    pointer = pointer,
                    staticallyDeterminedType = typeHandle,
                    projectedClass = projectedType,
                    factory = ownedFactory,
                ) ?: throw WinRTInvalidCastException(
                    "Expected non-null $projectedTypeName value.",
                    HResult(TYPE_E_TYPEMISMATCH),
                )
            }
        }
    }

    @Suppress("UNCHECKED_CAST")
    private abstract class RuntimeClassAdapter<T : Any>(
        projectedType: KClass<T>,
        typeHandle: WinRTTypeHandle,
        fallbackProjector: (IInspectableReference) -> T,
    ) : WinRTReferenceValueAdapter<T>(
        projectedTypeName = typeHandle.projectedTypeName,
        typeSignature = WinRTTypeSignature.runtimeClass(
            TypeNameSupport.inferRuntimeClassName(projectedType)
                ?: error("Runtime class '${typeHandle.projectedTypeName}' is missing its registered WinRT class name."),
            WinRTTypeSignature.guid(typeHandle.interfaceId),
        ),
        projector = { reference ->
            val inspectable = reference?.asInspectable()
                ?: throw WinRTInvalidCastException(
                    "Expected non-null ${typeHandle.projectedTypeName} value.",
                    HResult(TYPE_E_TYPEMISMATCH),
                )
            var transferredToFallback = false
            try {
                val projected = ComWrappersSupport.createRcwForComObject(
                    inspectable.pointer.asRawAddress(),
                    typeHandle,
                ) ?: run {
                    transferredToFallback = true
                    fallbackProjector(inspectable)
                }
                if (!projectedType.isInstance(projected)) {
                    throw WinRTInvalidCastException(
                        "Unable to project ${typeHandle.projectedTypeName} value.",
                        HResult(TYPE_E_TYPEMISMATCH),
                    )
                }
                projected as T
            } finally {
                if (!transferredToFallback) {
                    inspectable.close()
                }
            }
        },
        marshaller = { value ->
            (value as IWinRTObject).nativeObject.queryInterface(typeHandle.interfaceId).getOrThrow()
        },
    )

    @Suppress("UNCHECKED_CAST")
    fun <T> genericParameter(projectedTypeName: String): WinRTReferenceValueAdapter<T> =
        WinRTReferenceValueAdapter(
            projectedTypeName = projectedTypeName,
            typeSignature = WinRTTypeSignature.object_(),
            projector = { reference ->
                val pointer = reference?.pointer?.asRawAddress() ?: PlatformAbi.nullPointer
                if (PlatformAbi.isNull(pointer)) {
                    null as T
                } else {
                    (WinRTInspectableComObject.findManagedValue(pointer)
                        ?: ComWrappersSupport.createRcwForComObject(pointer)) as T
                }
            },
            marshaller = { value -> ComWrappersSupport.createCCWForObject(value as Any, IID.IInspectable) },
        )
}

object WinRTGenericParameterProjection {
    @Suppress("UNCHECKED_CAST")
    fun <T> fromAbi(pointer: RawAddress): T {
        return WinRTObjectMarshaller.fromAbi(pointer) as T
    }

    fun <T> fromManaged(value: T): RawAddress =
        WinRTObjectMarshaller.fromManaged(value)

    fun <T> createReference(value: T): ComObjectReference? =
        value?.let { ComWrappersSupport.createCCWForObject(it as Any, IID.IInspectable) }
}

typealias WinRTCollectionProjectionMarshaler = WinRTProjectionMarshaler

// C++/WinRT adopts an interface result with take_ownership_from_abi. The closed
// adapter supplies its owning projector and detaches one reference for native outputs.
private open class OwnedInterfaceAdapter<T>(
    name: String,
    signature: WinRTTypeSignature,
    private val type: WinRTTypeHandle,
    private val collectionShape: Any? = null,
    private val fromOwned: (RawAddress) -> T,
    private val detach: (T) -> RawAddress,
) : WinRTReferenceValueAdapter<T>(
    name, signature,
    { reference -> fromOwned(reference?.acquireOwnedPointer()?.asRawAddress() ?: RawAddress.Null) },
    { value -> winRTAdoptProjectedInterfaceReference(detach(value), type.interfaceId) },
) {
    override val projectionMapping: Any? get() = collectionShape ?: super.projectionMapping

    override fun projectAbi(pointer: RawAddress): T {
        if (!PlatformAbi.isNull(pointer)) WinRTPlatformApi.addRefRaw(pointer)
        return fromOwned(pointer)
    }

    override fun projectOwnedAbi(pointer: RawAddress): T = fromOwned(pointer)

    override fun createOutputMarshaler(value: T): WinRTObjectMarshaler {
        val owned = detach(value)
        return ComWrappersSupport.withProjectionFailureCleanup(owned) { WinRTObjectMarshaler(owned) }
    }

    override fun <R> withInputAbi(value: T, action: (RawAddress) -> R): R {
        val reference = WinRTBorrowedReferenceSupport.tryGetReference(value, type)
        if (reference != null) {
            // Borrow across reentrant close only when this owner controls the final Release.
            // Other ownership modes get the same independent input reference as a public marshaler.
            if (!reference.canFinalizeOwnedPointer) return super.withInputAbi(value, action)
            val state = reference.beginCallWithState()
            return try {
                action(reference.pointerForCallState(state).asRawAddress())
            } finally {
                reference.endCallWithState(state)
            }
        }
        return withDetachedInput(value, action)
    }

    protected fun <R> withDetachedInput(value: T, action: (RawAddress) -> R): R {
        val owned = detach(value)
        return try {
            action(owned)
        } finally {
            disposeAbi(owned)
        }
    }
}

object WinRTIterableProjection {
    fun <T> referenceAdapter(name: String, element: WinRTReferenceValueAdapter<T>): WinRTReferenceValueAdapter<Iterable<T>> {
        val signature = WinRTCollectionInterfaceIds.iterableSignature(element.typeSignature)
        val iid = ParameterizedInterfaceId.createFromSignature(signature)
        val type = iterableTypeHandle(element, iid)
        return OwnedInterfaceAdapter(name, signature, type, ClosedProjectionShape(iid, element.projectionMapping),
            { readOwned(it, element, iid) { type } ?: emptyList() },
            { value -> acquireProjectedAbiOr(value, type) { ToAbiHelper(value, element, iid).detachReference() } })
    }

    class FromAbiHelper<T> internal constructor(
        private val iterable: WinRTIterableReference,
        private val elementAdapter: WinRTReferenceValueAdapter<T>,
        override val primaryTypeHandle: WinRTTypeHandle,
    ) : Iterable<T>, IWinRTObject, AutoCloseable {
        override val nativeObject: ComObjectReference
            get() = iterable

        override fun iterator(): Iterator<T> =
            WinRTIteratorProjection.FromAbiHelper(
                iterable = iterable.first(iteratorInterfaceId(elementAdapter)),
                elementAdapter = elementAdapter,
                primaryTypeHandle = iteratorTypeHandle(elementAdapter),
            )

        override fun close() {
            iterable.close()
        }
    }

    internal class ToAbiHelper<T>(
        private val managed: Iterable<T>,
        private val elementAdapter: WinRTReferenceValueAdapter<T>,
        private val interfaceId: Guid = iterableInterfaceId(elementAdapter),
    ) {
        private val host = createCollectionHost(
            managedValue = managed,
            defaultInterfaceId = interfaceId,
            interfaceDefinitions = listOf(
                WinRTInspectableInterfaceDefinition(
                    interfaceId = interfaceId,
                    methods = listOf(
                        collectionMethod(
                            signature = ComMethodSignature.of(ComAbiValueKind.Pointer),
                        ) { resultOutWord, _, _, _, _, _, _ ->
                            val resultOut = RawAddress(resultOutWord)
                            resultOut.writeReturnedPointer(
                                WinRTIteratorProjection.detachReference(managed.iterator(), elementAdapter),
                            )
                            KnownHResults.S_OK.value
                        },
                    ),
                ),
            ),
        )

        fun createMarshaler(): WinRTCollectionProjectionMarshaler =
            WinRTProjectionMarshaler.hosted(host, interfaceId)

        fun detachReference(): RawAddress = host.detachReference(interfaceId)
    }

    fun <T> createMarshaler(
        value: Iterable<T>?,
        elementAdapter: WinRTReferenceValueAdapter<T>,
    ): WinRTCollectionProjectionMarshaler? {
        if (value == null) {
            return null
        }
        borrowedProjectionMarshaler(value, iterableTypeHandle(elementAdapter))?.let { return it }
        return ToAbiHelper(value, elementAdapter).createMarshaler()
    }

    fun <T> fromManaged(
        value: Iterable<T>?,
        elementAdapter: WinRTReferenceValueAdapter<T>,
    ): RawAddress =
        if (value == null) {
            PlatformAbi.nullPointer
        } else {
            acquireProjectedAbiOr(value, iterableTypeHandle(elementAdapter)) {
                ToAbiHelper(value, elementAdapter).detachReference()
            }
        }

    fun <T> fromAbi(
        pointer: RawAddress,
        elementAdapter: WinRTReferenceValueAdapter<T>,
    ): FromAbiHelper<T>? {
        val interfaceId = iterableInterfaceId(elementAdapter)
        return readOwned(pointer, elementAdapter, interfaceId) { iterableTypeHandle(elementAdapter, interfaceId) }
    }

    private inline fun <T> readOwned(
        pointer: RawAddress,
        elementAdapter: WinRTReferenceValueAdapter<T>,
        interfaceId: Guid,
        crossinline typeHandleFactory: () -> WinRTTypeHandle,
    ): FromAbiHelper<T>? {
        return ComWrappersSupport.createRcwForOwnedInterfaceProjection(
            pointer = pointer,
            shape = ClosedProjectionShape(interfaceId, elementAdapter.projectionMapping),
            typeHandleFactory = typeHandleFactory,
        ) { owner, typeHandle ->
            FromAbiHelper(
                iterable = WinRTIterableReference(owner),
                elementAdapter = elementAdapter,
                primaryTypeHandle = typeHandle,
            )
        }
    }
}

object WinRTIteratorProjection {
    fun <T> referenceAdapter(
        name: String,
        signature: WinRTTypeSignature,
        interfaceId: Guid,
        element: WinRTReferenceValueAdapter<T>,
    ): WinRTReferenceValueAdapter<Iterator<T>> {
        val type = iteratorTypeHandle(element, interfaceId)
        return object : OwnedInterfaceAdapter<Iterator<T>>(name, signature, type,
            collectionShape = ClosedProjectionShape(interfaceId, element.projectionMapping),
            fromOwned = { pointer ->
                require(!PlatformAbi.isNull(pointer)) { "Expected a non-null $name iterator." }
                val owner = createReferenceForOwnedInterfaceResult(pointer, interfaceId, createReference = ::WinRTIteratorReference)
                ComWrappersSupport.withProjectionFailureCleanup(owner) { FromAbiHelper(owner, element, type) }
            },
            detach = { ToAbiHelper(it, element, interfaceId).detachReference() },
        ) {
            // next() delays MoveNext until the following read. Expose the Kotlin cursor
            // through the iterator host so a native consumer starts at the next element.
            override fun <R> withInputAbi(value: Iterator<T>, action: (RawAddress) -> R): R =
                withDetachedInput(value, action)
        }
    }

    class FromAbiHelper<T> internal constructor(
        private val iterable: WinRTIteratorReference,
        private val elementAdapter: WinRTReferenceValueAdapter<T>,
        override val primaryTypeHandle: WinRTTypeHandle,
    ) : Iterator<T>, IWinRTObject, AutoCloseable {
        override val nativeObject: ComObjectReference
            get() = iterable

        private var initialized = false
        private var hasCurrent = false
        private var needsAdvance = false
        private var closed = false

        override fun hasNext(): Boolean {
            ensureInitialized()
            return hasCurrent
        }

        override fun next(): T {
            ensureInitialized()
            if (!hasCurrent) {
                throw NoSuchElementException("IIterator has no remaining elements.")
            }
            val value = iterable.currentElement(elementAdapter)
            needsAdvance = true
            return value
        }

        override fun close() {
            if (!closed) {
                closed = true
                hasCurrent = false
                iterable.close()
            }
        }

        private fun ensureInitialized() {
            if (closed) return
            if (!initialized) {
                initialized = true
                hasCurrent = iterable.hasCurrent()
            } else if (needsAdvance) {
                needsAdvance = false
                hasCurrent = iterable.moveNext()
            }
            if (!hasCurrent) close()
        }
    }

    internal class ToAbiHelper<T>(
        managed: Iterator<T>,
        private val elementAdapter: WinRTReferenceValueAdapter<T>,
        private val interfaceId: Guid = iteratorInterfaceId(elementAdapter),
    ) {
        private val state = IteratorState(managed)
        private val host = createCollectionHost(
            managedValue = state,
            defaultInterfaceId = interfaceId,
            interfaceDefinitions = listOf(
                WinRTInspectableInterfaceDefinition(
                    interfaceId = interfaceId,
                    methods = listOf(
                        collectionMethod(
                            signature = ComMethodSignature.of(ComAbiValueKind.Pointer),
                        ) { resultOutWord, _, _, _, _, _, _ ->
                            val resultOut = RawAddress(resultOutWord)
                            if (!state.hasCurrent) {
                                return@collectionMethod KnownHResults.E_BOUNDS.value
                            }
                            resultOut.writeManagedValue(state.current(), elementAdapter)
                            KnownHResults.S_OK.value
                        },
                        collectionMethod(
                            signature = ComMethodSignature.of(ComAbiValueKind.Pointer),
                        ) { outWord, _, _, _, _, _, _ ->
                            RawAddress(outWord).writeBoolean(state.hasCurrent)
                            KnownHResults.S_OK.value
                        },
                        collectionMethod(
                            signature = ComMethodSignature.of(ComAbiValueKind.Pointer),
                        ) { outWord, _, _, _, _, _, _ ->
                            state.moveNext()
                            RawAddress(outWord).writeBoolean(state.hasCurrent)
                            KnownHResults.S_OK.value
                        },
                        collectionMethod(
                            signature = ComMethodSignature.of(ComAbiValueKind.Int32, ComAbiValueKind.Pointer, ComAbiValueKind.Pointer),
                        ) { capacityWord, itemsOutWord, countOutWord, _, _, _, _ ->
                            val capacity = capacityWord.toInt()
                            val itemsOut = RawAddress(itemsOutWord)
                            val countOut = RawAddress(countOutWord)
                            val written = state.getMany(capacity)
                            itemsOut.writeManagedValues(written, elementAdapter)
                            countOut.writeUInt32(written.size.toUInt())
                            KnownHResults.S_OK.value
                        },
                    ),
                ),
            ),
        )

        fun createMarshaler(): WinRTCollectionProjectionMarshaler =
            WinRTProjectionMarshaler.hosted(host, interfaceId)

        fun detachReference(): RawAddress = host.detachReference(interfaceId)
    }

    fun <T> detachReference(
        managed: Iterator<T>,
        elementAdapter: WinRTReferenceValueAdapter<T>,
    ): RawAddress = ToAbiHelper(managed, elementAdapter).detachReference()

    fun <T> fromReference(
        reference: IUnknownReference,
        elementAdapter: WinRTReferenceValueAdapter<T>,
    ): FromAbiHelper<T> =
        FromAbiHelper(
            iterable = WinRTIteratorReference(
                reference.acquireOwnedPointer().asRawAddress(),
                iteratorInterfaceId(elementAdapter),
            ),
            elementAdapter = elementAdapter,
            primaryTypeHandle = iteratorTypeHandle(elementAdapter),
        )

    fun <T> createReference(
        managed: Iterator<T>,
        elementAdapter: WinRTReferenceValueAdapter<T>,
    ): IUnknownReference =
        IUnknownReference(
            detachReference(managed, elementAdapter).asRawComPtr(),
            iteratorInterfaceId(elementAdapter),
        )

    private class IteratorState<T>(
        managed: Iterator<T>,
    ) {
        private val iterator = managed
        var hasCurrent: Boolean = iterator.hasNext()
            private set
        private var currentValue: T? = if (hasCurrent) iterator.next() else null

        fun currentOrNull(): T? = currentValue

        fun current(): T {
            check(hasCurrent) { "Iterator current value is not available." }
            @Suppress("UNCHECKED_CAST")
            return currentValue as T
        }

        fun moveNext(): Boolean {
            hasCurrent = iterator.hasNext()
            currentValue = if (hasCurrent) iterator.next() else null
            return hasCurrent
        }

        fun getMany(capacity: Int): List<T> {
            require(capacity >= 0) { "capacity must be non-negative." }
            if (capacity == 0 || !hasCurrent) {
                return emptyList()
            }
            val written = mutableListOf<T>()
            written.add(current())
            while (written.size < capacity && moveNext()) {
                written.add(current())
            }
            if (written.size >= capacity) {
                moveNext()
            }
            return written
        }
    }
}

object WinRTReadOnlyListProjection {
    fun <T> referenceAdapter(name: String, element: WinRTReferenceValueAdapter<T>): WinRTReferenceValueAdapter<List<T>> {
        val signature = WinRTCollectionInterfaceIds.vectorViewSignature(element.typeSignature)
        val iid = ParameterizedInterfaceId.createFromSignature(signature)
        val type = vectorViewTypeHandle(element, iid)
        return OwnedInterfaceAdapter(name, signature, type, ClosedProjectionShape(iid, element.projectionMapping),
            { readOwned(it, element, iid) { type } ?: emptyList() },
            { value -> acquireProjectedAbiOr(value, type) { ToAbiHelper(value, element, iid).detachReference() } })
    }

    class FromAbiHelper<T> internal constructor(
        vectorView: WinRTVectorViewReference,
        elementAdapter: WinRTReferenceValueAdapter<T>,
        override val primaryTypeHandle: WinRTTypeHandle,
    ) : AbstractList<T>(), IWinRTObject, AutoCloseable {
        private val adapter = WinRTVectorViewListAdapter(vectorView, elementAdapter)

        override val nativeObject: ComObjectReference
            get() = adapter.vectorView

        override val size: Int
            get() = adapter.size

        override fun get(index: Int): T = adapter[index]

        override fun indexOf(element: T): Int = adapter.indexOf(element)

        override fun contains(element: T): Boolean = adapter.contains(element)

        override fun close() {
            adapter.close()
        }
    }

    internal class ToAbiHelper<T>(
        private val managed: List<T>,
        private val elementAdapter: WinRTReferenceValueAdapter<T>,
        private val interfaceId: Guid = vectorViewInterfaceId(elementAdapter),
    ) {
        private val host = createCollectionHost(
            managedValue = managed,
            defaultInterfaceId = interfaceId,
            interfaceDefinitions = listOf(
                iterableInterfaceDefinition(
                    elementAdapter = elementAdapter,
                    iteratorFactory = { managed.iterator() },
                ),
                WinRTInspectableInterfaceDefinition(
                    interfaceId = interfaceId,
                    methods = listOf(
                        collectionMethod(
                            signature = ComMethodSignature.of(ComAbiValueKind.Int32, ComAbiValueKind.Pointer),
                        ) { indexWord, resultOutWord, _, _, _, _, _ ->
                            val index = indexWord.toUInt()
                            val resultOut = RawAddress(resultOutWord)
                            if (index >= managed.size.toUInt()) {
                                return@collectionMethod KnownHResults.E_BOUNDS.value
                            }
                            val value = managed[index.toInt()]
                            resultOut.writeManagedValue(value, elementAdapter)
                            KnownHResults.S_OK.value
                        },
                        collectionMethod(
                            signature = ComMethodSignature.of(ComAbiValueKind.Pointer),
                        ) { outWord, _, _, _, _, _, _ ->
                            RawAddress(outWord).writeUInt32(managed.size.toUInt())
                            KnownHResults.S_OK.value
                        },
                        collectionMethod(
                            signature = ComMethodSignature.of(elementAdapter.elementAbiKind, ComAbiValueKind.Pointer, ComAbiValueKind.Pointer),
                        ) { valueWord, indexOutWord, foundOutWord, _, _, _, _ ->
                            val value = elementAdapter.readElementWord(valueWord)
                            val indexOut = RawAddress(indexOutWord)
                            val foundOut = RawAddress(foundOutWord)
                            val index = managed.indexOf(value)
                            foundOut.writeBoolean(index >= 0)
                            indexOut.writeUInt32(if (index >= 0) index.toUInt() else 0u)
                            KnownHResults.S_OK.value
                        },
                        collectionMethod(
                            signature = ComMethodSignature.of(
                                ComAbiValueKind.Int32,
                                ComAbiValueKind.Int32,
                                ComAbiValueKind.Pointer,
                                ComAbiValueKind.Pointer,
                            ),
                        ) { startIndexWord, capacityWord, itemsOutWord, countOutWord, _, _, _ ->
                            val startIndex = startIndexWord.toUInt()
                            val capacity = capacityWord.toInt()
                            val itemsOut = RawAddress(itemsOutWord)
                            val countOut = RawAddress(countOutWord)
                            val written = managed.drop(startIndex.toInt()).take(capacity)
                            itemsOut.writeManagedValues(written, elementAdapter)
                            countOut.writeUInt32(written.size.toUInt())
                            KnownHResults.S_OK.value
                        },
                    ),
                ),
            ),
        )

        fun createMarshaler(): WinRTCollectionProjectionMarshaler =
            WinRTProjectionMarshaler.hosted(host, interfaceId)

        fun detachReference(): RawAddress = host.detachReference(interfaceId)
    }

    fun <T> createMarshaler(
        value: List<T>?,
        elementAdapter: WinRTReferenceValueAdapter<T>,
    ): WinRTCollectionProjectionMarshaler? {
        if (value == null) {
            return null
        }
        borrowedProjectionMarshaler(value, vectorViewTypeHandle(elementAdapter))?.let { return it }
        return ToAbiHelper(value, elementAdapter).createMarshaler()
    }

    fun <T> fromManaged(
        value: List<T>?,
        elementAdapter: WinRTReferenceValueAdapter<T>,
    ): RawAddress =
        if (value == null) {
            PlatformAbi.nullPointer
        } else {
            acquireProjectedAbiOr(value, vectorViewTypeHandle(elementAdapter)) {
                ToAbiHelper(value, elementAdapter).detachReference()
            }
        }

    fun <T> fromAbi(
        pointer: RawAddress,
        elementAdapter: WinRTReferenceValueAdapter<T>,
    ): FromAbiHelper<T>? = fromAbi(pointer, elementAdapter, vectorViewInterfaceId(elementAdapter))

    fun <T> fromAbi(
        pointer: RawAddress,
        elementAdapter: WinRTReferenceValueAdapter<T>,
        interfaceId: Guid,
    ): FromAbiHelper<T>? = readOwned(pointer, elementAdapter, interfaceId) {
        vectorViewTypeHandle(elementAdapter, interfaceId)
    }

    fun <T> ownedReader(
        elementAdapter: WinRTReferenceValueAdapter<T>,
        interfaceId: Guid,
    ): WinRTClosedCollectionReader<List<T>> {
        return OwnedReader(elementAdapter, interfaceId, vectorViewTypeHandle(elementAdapter, interfaceId))
    }

    internal class OwnedReader<T>(
        private val element: WinRTReferenceValueAdapter<T>,
        interfaceId: Guid,
        private val handle: WinRTTypeHandle,
    ) : WinRTClosedCollectionReader<List<T>> {
        val shape = ClosedProjectionShape(interfaceId, element.projectionMapping)

        override fun fromAbi(pointer: RawAddress): List<T>? =
            readOwned(pointer, element, shape.interfaceId, shape) { handle }
    }

    private inline fun <T> readOwned(
        pointer: RawAddress,
        elementAdapter: WinRTReferenceValueAdapter<T>,
        interfaceId: Guid,
        shape: ClosedProjectionShape = ClosedProjectionShape(interfaceId, elementAdapter.projectionMapping),
        crossinline typeHandleFactory: () -> WinRTTypeHandle,
    ): FromAbiHelper<T>? {
        return ComWrappersSupport.createRcwForOwnedInterfaceProjection(
            pointer = pointer,
            shape = shape,
            typeHandleFactory = typeHandleFactory,
        ) { owner, typeHandle ->
            FromAbiHelper(
                vectorView = WinRTVectorViewReference(owner),
                elementAdapter = elementAdapter,
                primaryTypeHandle = typeHandle,
            )
        }
    }
}

object WinRTListProjection {
    fun <T> referenceAdapter(name: String, element: WinRTReferenceValueAdapter<T>): WinRTReferenceValueAdapter<MutableList<T>> {
        val closed = descriptor(element)
        return OwnedInterfaceAdapter(name, closed.typeSignature, closed.typeHandle, closed.cacheShape,
            { fromAbi(it, closed) ?: mutableListOf() }, { fromManaged(it, closed) })
    }

    class Descriptor<T> internal constructor(
        internal val elementAdapter: WinRTReferenceValueAdapter<T>,
    ) {
        internal val typeSignature: WinRTTypeSignature =
            WinRTCollectionInterfaceIds.vectorSignature(elementAdapter.typeSignature)
        internal val interfaceId: Guid = ParameterizedInterfaceId.createFromSignature(typeSignature)
        internal val typeHandle = WinRTTypeHandle(
            "kotlin.collections.MutableList<${elementAdapter.projectedTypeName}>",
            interfaceId,
        )
        internal val cacheShape = ClosedProjectionShape(interfaceId, elementAdapter.projectionMapping)
        internal val typeHandleFactory: () -> WinRTTypeHandle = { typeHandle }
        internal val ownedFactory: (ComPtr, WinRTTypeHandle) -> FromAbiHelper<T> =
            { owner, primaryTypeHandle ->
                FromAbiHelper(
                    vector = WinRTVectorReference(owner),
                    elementAdapter = elementAdapter,
                    primaryTypeHandle = primaryTypeHandle,
                )
            }
    }

    fun <T> descriptor(elementAdapter: WinRTReferenceValueAdapter<T>): Descriptor<T> =
        Descriptor(elementAdapter)

    class FromAbiHelper<T> internal constructor(
        vector: WinRTVectorReference,
        elementAdapter: WinRTReferenceValueAdapter<T>,
        override val primaryTypeHandle: WinRTTypeHandle,
    ) : AbstractMutableList<T>(), IWinRTObject, AutoCloseable {
        private val adapter = WinRTVectorListAdapter(vector, elementAdapter)

        override val nativeObject: ComObjectReference
            get() = adapter.vector

        override val size: Int
            get() = adapter.size

        override fun get(index: Int): T = adapter[index]

        override fun indexOf(element: T): Int = adapter.indexOf(element)

        override fun contains(element: T): Boolean = adapter.contains(element)

        override fun remove(element: T): Boolean = adapter.remove(element)

        override fun set(index: Int, element: T): T = adapter.set(index, element)

        override fun add(element: T): Boolean = adapter.add(element)

        override fun add(index: Int, element: T) {
            adapter.add(index, element)
        }

        override fun removeAt(index: Int): T = adapter.removeAt(index)

        override fun clear() {
            adapter.clear()
        }

        override fun close() {
            adapter.close()
        }
    }

    internal class ToAbiHelper<T>(
        private val managed: MutableList<T>,
        private val descriptor: Descriptor<T>,
    ) {
        private val elementAdapter = descriptor.elementAdapter
        private val host = createCollectionHost(
            managedValue = managed,
            defaultInterfaceId = descriptor.interfaceId,
            interfaceDefinitions = listOf(
                iterableInterfaceDefinition(
                    elementAdapter = elementAdapter,
                    iteratorFactory = { managed.iterator() },
                ),
                WinRTInspectableInterfaceDefinition(
                    interfaceId = descriptor.interfaceId,
                    methods = listOf(
                        collectionMethod(
                            signature = ComMethodSignature.of(ComAbiValueKind.Int32, ComAbiValueKind.Pointer),
                        ) { indexWord, resultOutWord, _, _, _, _, _ ->
                            val index = indexWord.toUInt()
                            val resultOut = RawAddress(resultOutWord)
                            if (index >= managed.size.toUInt()) {
                                return@collectionMethod KnownHResults.E_BOUNDS.value
                            }
                            val value = managed[index.toInt()]
                            resultOut.writeManagedValue(value, elementAdapter)
                            KnownHResults.S_OK.value
                        },
                        collectionMethod(
                            signature = ComMethodSignature.of(ComAbiValueKind.Pointer),
                        ) { outWord, _, _, _, _, _, _ ->
                            RawAddress(outWord).writeUInt32(managed.size.toUInt())
                            KnownHResults.S_OK.value
                        },
                        collectionMethod(
                            signature = ComMethodSignature.of(ComAbiValueKind.Pointer),
                        ) { resultOutWord, _, _, _, _, _, _ ->
                            val resultOut = RawAddress(resultOutWord)
                            resultOut.writeReturnedPointer(
                                WinRTReadOnlyListProjection.ToAbiHelper(managed.toList(), elementAdapter).detachReference(),
                            )
                            KnownHResults.S_OK.value
                        },
                        collectionMethod(
                            signature = ComMethodSignature.of(elementAdapter.elementAbiKind, ComAbiValueKind.Pointer, ComAbiValueKind.Pointer),
                        ) { valueWord, indexOutWord, foundOutWord, _, _, _, _ ->
                            val value = elementAdapter.readElementWord(valueWord)
                            val indexOut = RawAddress(indexOutWord)
                            val foundOut = RawAddress(foundOutWord)
                            val index = managed.indexOf(value)
                            foundOut.writeBoolean(index >= 0)
                            indexOut.writeUInt32(if (index >= 0) index.toUInt() else 0u)
                            KnownHResults.S_OK.value
                        },
                        collectionMethod(
                            signature = ComMethodSignature.of(ComAbiValueKind.Int32, elementAdapter.elementAbiKind),
                        ) { indexWord, valueWord, _, _, _, _, _ ->
                            val index = indexWord.toUInt()
                            val value = elementAdapter.readElementWord(valueWord)
                            if (index.toInt() !in managed.indices) {
                                return@collectionMethod KnownHResults.E_BOUNDS.value
                            }
                            managed[index.toInt()] = value
                            KnownHResults.S_OK.value
                        },
                        collectionMethod(
                            signature = ComMethodSignature.of(ComAbiValueKind.Int32, elementAdapter.elementAbiKind),
                        ) { indexWord, valueWord, _, _, _, _, _ ->
                            val index = indexWord.toUInt()
                            val value = elementAdapter.readElementWord(valueWord)
                            if (index.toInt() > managed.size) {
                                return@collectionMethod KnownHResults.E_BOUNDS.value
                            }
                            managed.add(index.toInt(), value)
                            KnownHResults.S_OK.value
                        },
                        collectionMethod(
                            signature = ComMethodSignature.of(ComAbiValueKind.Int32),
                        ) { indexWord, _, _, _, _, _, _ ->
                            val index = indexWord.toUInt()
                            if (index.toInt() !in managed.indices) {
                                return@collectionMethod KnownHResults.E_BOUNDS.value
                            }
                            managed.removeAt(index.toInt())
                            KnownHResults.S_OK.value
                        },
                        collectionMethod(
                            signature = ComMethodSignature.of(elementAdapter.elementAbiKind),
                        ) { valueWord, _, _, _, _, _, _ ->
                            managed.add(elementAdapter.readElementWord(valueWord))
                            KnownHResults.S_OK.value
                        },
                        collectionMethod(
                            signature = ComMethodSignature.of(),
                        ) { _, _, _, _, _, _, _ ->
                            if (managed.isEmpty()) {
                                KnownHResults.E_BOUNDS.value
                            } else {
                                managed.removeAt(managed.lastIndex)
                                KnownHResults.S_OK.value
                            }
                        },
                        collectionMethod(
                            signature = ComMethodSignature.of(),
                        ) { _, _, _, _, _, _, _ ->
                            managed.clear()
                            KnownHResults.S_OK.value
                        },
                        collectionMethod(
                            signature = ComMethodSignature.of(
                                ComAbiValueKind.Int32,
                                ComAbiValueKind.Int32,
                                ComAbiValueKind.Pointer,
                                ComAbiValueKind.Pointer,
                            ),
                        ) { startIndexWord, capacityWord, itemsOutWord, countOutWord, _, _, _ ->
                            val startIndex = startIndexWord.toUInt()
                            val capacity = capacityWord.toInt()
                            val itemsOut = RawAddress(itemsOutWord)
                            val countOut = RawAddress(countOutWord)
                            val written = managed.drop(startIndex.toInt()).take(capacity)
                            itemsOut.writeManagedValues(written, elementAdapter)
                            countOut.writeUInt32(written.size.toUInt())
                            KnownHResults.S_OK.value
                        },
                        collectionMethod(
                            signature = ComMethodSignature.of(ComAbiValueKind.Int32, ComAbiValueKind.Pointer),
                        ) { sizeWord, itemsInWord, _, _, _, _, _ ->
                            val size = sizeWord.toInt()
                            val itemsIn = RawAddress(itemsInWord)
                            managed.clear()
                            repeat(size) { index ->
                                managed += elementAdapter.readElement(elementAdapter.elementAt(itemsIn, index))
                            }
                            KnownHResults.S_OK.value
                        },
                    ),
                ),
            ),
        )

        fun createMarshaler(): WinRTCollectionProjectionMarshaler =
            WinRTProjectionMarshaler.hosted(host, descriptor.interfaceId)

        fun detachReference(): RawAddress = host.detachReference(descriptor.interfaceId)
    }

    fun <T> createMarshaler(
        value: MutableList<T>?,
        elementAdapter: WinRTReferenceValueAdapter<T>,
    ): WinRTCollectionProjectionMarshaler? =
        createMarshaler(value, descriptor(elementAdapter))

    fun <T> createMarshaler(
        value: MutableList<T>?,
        descriptor: Descriptor<T>,
    ): WinRTCollectionProjectionMarshaler? {
        if (value == null) {
            return null
        }
        borrowedProjectionMarshaler(value, descriptor.typeHandle)?.let { return it }
        return ToAbiHelper(value, descriptor).createMarshaler()
    }

    fun <T> fromManaged(
        value: MutableList<T>?,
        elementAdapter: WinRTReferenceValueAdapter<T>,
    ): RawAddress = fromManaged(value, descriptor(elementAdapter))

    fun <T> fromManaged(
        value: MutableList<T>?,
        descriptor: Descriptor<T>,
    ): RawAddress =
        if (value == null) {
            PlatformAbi.nullPointer
        } else {
            acquireProjectedAbiOr(value, descriptor.typeHandle) {
                ToAbiHelper(value, descriptor).detachReference()
            }
        }

    fun <T> fromAbi(
        pointer: RawAddress,
        elementAdapter: WinRTReferenceValueAdapter<T>,
    ): FromAbiHelper<T>? = fromAbi(pointer, descriptor(elementAdapter))

    fun <T> fromAbi(
        pointer: RawAddress,
        descriptor: Descriptor<T>,
    ): FromAbiHelper<T>? {
        return ComWrappersSupport.createRcwForOwnedInterfaceProjection(
            pointer = pointer,
            shape = descriptor.cacheShape,
            typeHandleFactory = descriptor.typeHandleFactory,
            factory = descriptor.ownedFactory,
        )
    }
}

/** Reads one transferred ABI result using the metadata of a closed collection type. */
fun interface WinRTClosedCollectionReader<out T> {
    fun fromAbi(pointer: RawAddress): T?
}

object WinRTReadOnlyDictionaryProjection {
    fun <K, V> referenceAdapter(
        name: String,
        key: WinRTReferenceValueAdapter<K>,
        value: WinRTReferenceValueAdapter<V>,
    ): WinRTReferenceValueAdapter<Map<K, V>> {
        val signature = WinRTCollectionInterfaceIds.mapViewSignature(key.typeSignature, value.typeSignature)
        val iid = ParameterizedInterfaceId.createFromSignature(signature)
        val type = mapViewTypeHandle(key, value, iid)
        return OwnedInterfaceAdapter(name, signature, type,
            ClosedProjectionShape(iid, key.projectionMapping, value.projectionMapping),
            { readOwned(it, key, value, iid) { type } ?: emptyMap() }, { fromManaged(it, key, value, iid) })
    }

    /** CsWinRT IReadOnlyDictionaryMethods.Count: the generated owner already holds this exact interface. */
    fun count(reference: ComObjectReference): Int =
        WinRTProjectionIntrinsic.getUInt32(reference, WinRTCollectionSlots.MapViewSize).toIntChecked("IMapView.Size")

    class FromAbiHelper<K, V> internal constructor(
        private val mapView: WinRTMapViewReference,
        private val keyAdapter: WinRTReferenceValueAdapter<K>,
        private val valueAdapter: WinRTReferenceValueAdapter<V>,
        override val primaryTypeHandle: WinRTTypeHandle,
        iteration: WinRTMapIteration<K, V>? = null,
    ) : AbstractMap<K, V>(), IWinRTObject, AutoCloseable {
        override val nativeObject: ComObjectReference
            get() = mapView

        @kotlin.concurrent.Volatile
        private var cachedIteration: WinRTMapIteration<K, V>? = iteration

        private fun entryIterator(): Iterator<Map.Entry<K, V>> {
            val shape = cachedIteration ?: withObjectReferenceLock(this) {
                cachedIteration ?: WinRTMapIteration.forAdapters(keyAdapter, valueAdapter).also { cachedIteration = it }
            }
            return shape.open(mapView::firstIterator)
        }

        internal val previousStringMapValues: WinRTReferenceValueAdapter<V>?
            get() = if (keyAdapter === WinRTReferenceValueAdapters.string && valueAdapter.supportsPreviousRuntimeClass)
                valueAdapter else null

        private val lookup = projectedMapLookup(mapView, keyAdapter, valueAdapter) { key ->
            mapView.lookupElement(key, keyAdapter, valueAdapter)
        }

        override val size: Int get() = mapView.size().toIntChecked("IMapView.Size")

        override val entries: Set<Map.Entry<K, V>>
            get() = WinRTReadOnlyMapEntries(this, { owner, entry ->
                owner.mapView.matchesEntry(entry, owner.keyAdapter, owner.valueAdapter)
            }) { it.entryIterator() }

        override fun containsKey(key: K): Boolean =
            if (keyAdapter.valueAbi != null) mapView.hasElementKey(key, keyAdapter) else keyAdapter.withInputAbi(key) { keyAbi ->
                mapView.hasKey(keyAbi)
            }

        override fun get(key: K): V? = lookup(key)

        override fun close() {
            mapView.close()
        }
    }

    internal class ToAbiHelper<K, V>(
        private val managed: Map<K, V>,
        private val keyAdapter: WinRTReferenceValueAdapter<K>,
        private val valueAdapter: WinRTReferenceValueAdapter<V>,
        interfaceId: Guid? = null,
    ) {
        private val mapViewId: Guid = interfaceId ?: mapViewInterfaceId(keyAdapter, valueAdapter)
        private val host = createCollectionHost(
            managedValue = managed,
            defaultInterfaceId = mapViewId,
            interfaceDefinitions = listOf(
                iterableInterfaceDefinition(
                    elementAdapter = winRTKeyValuePairAdapter(keyAdapter, valueAdapter),
                    iteratorFactory = { managed.entries.asSequence().map { ProjectionEntrySnapshot(it.key, it.value) }.iterator() },
                ),
                WinRTInspectableInterfaceDefinition(
                            interfaceId = mapViewId,
                    methods = listOf(
                        collectionMethod(
                            signature = ComMethodSignature.of(keyAdapter.elementAbiKind, ComAbiValueKind.Pointer),
                        ) { keyWord, resultOutWord, _, _, _, _, _ ->
                            val key = keyAdapter.readElementWord(keyWord)
                            val resultOut = RawAddress(resultOutWord)
                            if (!managed.containsKey(key)) {
                                return@collectionMethod KnownHResults.E_BOUNDS.value
                            }
                            val value = managed.getValue(key)
                            resultOut.writeManagedValue(value, valueAdapter)
                            KnownHResults.S_OK.value
                        },
                        collectionMethod(
                            signature = ComMethodSignature.of(ComAbiValueKind.Pointer),
                        ) { outWord, _, _, _, _, _, _ ->
                            RawAddress(outWord).writeUInt32(managed.size.toUInt())
                            KnownHResults.S_OK.value
                        },
                        collectionMethod(
                            signature = ComMethodSignature.of(keyAdapter.elementAbiKind, ComAbiValueKind.Pointer),
                        ) { keyWord, outWord, _, _, _, _, _ ->
                            val key = keyAdapter.readElementWord(keyWord)
                            RawAddress(outWord).writeBoolean(managed.containsKey(key))
                            KnownHResults.S_OK.value
                        },
                        collectionMethod(
                            signature = ComMethodSignature.of(ComAbiValueKind.Pointer, ComAbiValueKind.Pointer),
                        ) { firstOutWord, secondOutWord, _, _, _, _, _ ->
                            val firstOut = RawAddress(firstOutWord)
                            val secondOut = RawAddress(secondOutWord)
                            val entries = managed.entries.map { ProjectionEntrySnapshot(it.key, it.value) }
                            val midpoint = entries.size / 2
                            val first = entries.take(midpoint).associate { it.key to it.value }
                            val second = entries.drop(midpoint).associate { it.key to it.value }
                            firstOut.writeReturnedPointer(
                                ToAbiHelper(first, keyAdapter, valueAdapter).detachReference(),
                            )
                            secondOut.writeReturnedPointer(
                                ToAbiHelper(second, keyAdapter, valueAdapter).detachReference(),
                            )
                            KnownHResults.S_OK.value
                        },
                    ),
                ),
            ),
        )

        fun createMarshaler(): WinRTCollectionProjectionMarshaler =
            WinRTProjectionMarshaler.hosted(host, mapViewId)

        fun detachReference(): RawAddress = host.detachReference(mapViewId)
    }

    fun <K, V> createMarshaler(
        value: Map<K, V>?,
        keyAdapter: WinRTReferenceValueAdapter<K>,
        valueAdapter: WinRTReferenceValueAdapter<V>,
        interfaceId: Guid? = null,
    ): WinRTCollectionProjectionMarshaler? {
        if (value == null) {
            return null
        }
        borrowedProjectionMarshaler(value, mapViewTypeHandle(keyAdapter, valueAdapter, interfaceId))?.let { return it }
        return ToAbiHelper(value, keyAdapter, valueAdapter, interfaceId).createMarshaler()
    }

    fun <K, V> fromManaged(
        value: Map<K, V>?,
        keyAdapter: WinRTReferenceValueAdapter<K>,
        valueAdapter: WinRTReferenceValueAdapter<V>,
        interfaceId: Guid? = null,
    ): RawAddress =
        if (value == null) {
            PlatformAbi.nullPointer
        } else {
            val iid = interfaceId ?: mapViewInterfaceId(keyAdapter, valueAdapter)
            acquireMapAbiOr(
                value, (value as? FromAbiHelper<*, *>)?.nativeObject, iid,
                { mapViewTypeHandle(keyAdapter, valueAdapter, iid) },
            ) { ToAbiHelper(value, keyAdapter, valueAdapter, iid).detachReference() }
        }

    fun <K, V> fromAbi(
        pointer: RawAddress,
        keyAdapter: WinRTReferenceValueAdapter<K>,
        valueAdapter: WinRTReferenceValueAdapter<V>,
        interfaceId: Guid? = null,
    ): FromAbiHelper<K, V>? {
        val iid = interfaceId ?: mapViewInterfaceId(keyAdapter, valueAdapter)
        return readOwned(pointer, keyAdapter, valueAdapter, iid) { mapViewTypeHandle(keyAdapter, valueAdapter, iid) }
    }

    fun <K, V> ownedReader(
        keyAdapter: WinRTReferenceValueAdapter<K>,
        valueAdapter: WinRTReferenceValueAdapter<V>,
        interfaceId: Guid,
    ): WinRTClosedCollectionReader<Map<K, V>> = ownedReader(keyAdapter, valueAdapter, interfaceId, null)

    fun <K, V> ownedReader(
        keyAdapter: WinRTReferenceValueAdapter<K>,
        valueAdapter: WinRTReferenceValueAdapter<V>,
        interfaceId: Guid,
        iterableInterfaceId: Guid,
        iteratorInterfaceId: Guid,
    ): WinRTClosedCollectionReader<Map<K, V>> = ownedReader(
        keyAdapter, valueAdapter, interfaceId,
        WinRTMapIteration(iterableInterfaceId, iteratorInterfaceId, winRTKeyValuePairAdapter(keyAdapter, valueAdapter)),
    )

    private fun <K, V> ownedReader(
        keyAdapter: WinRTReferenceValueAdapter<K>,
        valueAdapter: WinRTReferenceValueAdapter<V>,
        interfaceId: Guid,
        iteration: WinRTMapIteration<K, V>?,
    ): WinRTClosedCollectionReader<Map<K, V>> {
        val typeHandle = mapViewTypeHandle(keyAdapter, valueAdapter, interfaceId)
        val cacheShape = ClosedProjectionShape(interfaceId, keyAdapter.projectionMapping, valueAdapter.projectionMapping)
        return WinRTClosedCollectionReader { pointer ->
            readOwned(pointer, keyAdapter, valueAdapter, interfaceId, iteration, cacheShape) { typeHandle }
        }
    }

    private inline fun <K, V> readOwned(
        pointer: RawAddress,
        keyAdapter: WinRTReferenceValueAdapter<K>,
        valueAdapter: WinRTReferenceValueAdapter<V>,
        interfaceId: Guid,
        iteration: WinRTMapIteration<K, V>? = null,
        cacheShape: ClosedProjectionShape = ClosedProjectionShape(interfaceId, keyAdapter.projectionMapping, valueAdapter.projectionMapping),
        crossinline typeHandleFactory: () -> WinRTTypeHandle,
    ): FromAbiHelper<K, V>? {
        return ComWrappersSupport.createRcwForOwnedInterfaceProjection(
            pointer = pointer,
            shape = cacheShape,
            typeHandleFactory = typeHandleFactory,
        ) { owner, typeHandle ->
            FromAbiHelper(
                mapView = WinRTMapViewReference.Projected(owner),
                keyAdapter = keyAdapter,
                valueAdapter = valueAdapter,
                primaryTypeHandle = typeHandle,
                iteration = iteration,
            )
        }
    }
}

object WinRTDictionaryProjection {
    fun <K, V> referenceAdapter(
        name: String,
        key: WinRTReferenceValueAdapter<K>,
        value: WinRTReferenceValueAdapter<V>,
    ): WinRTReferenceValueAdapter<MutableMap<K, V>> {
        val signature = WinRTCollectionInterfaceIds.mapSignature(key.typeSignature, value.typeSignature)
        val iid = ParameterizedInterfaceId.createFromSignature(signature)
        val type = mapTypeHandle(key, value, iid)
        return OwnedInterfaceAdapter(name, signature, type,
            ClosedProjectionShape(iid, key.projectionMapping, value.projectionMapping),
            { readOwned(it, key, value, iid) { type } ?: linkedMapOf() }, { fromManaged(it, key, value, iid) })
    }

    /** CsWinRT IMapMethods.Count: the generated owner already holds this exact interface. */
    fun count(reference: ComObjectReference): Int =
        WinRTProjectionIntrinsic.getUInt32(reference, WinRTCollectionSlots.MapSize).toIntChecked("IMap.Size")

    class FromAbiHelper<K, V> internal constructor(
        private val map: WinRTMapReference,
        private val keyAdapter: WinRTReferenceValueAdapter<K>,
        private val valueAdapter: WinRTReferenceValueAdapter<V>,
        override val primaryTypeHandle: WinRTTypeHandle,
        iteration: WinRTMapIteration<K, V>? = null,
    ) : AbstractMutableMap<K, V>(), IWinRTObject, AutoCloseable {
        override val nativeObject: ComObjectReference
            get() = map

        @kotlin.concurrent.Volatile
        private var cachedIteration: WinRTMapIteration<K, V>? = iteration

        private fun entryIterator(): Iterator<Map.Entry<K, V>> {
            val shape = cachedIteration ?: withObjectReferenceLock(this) {
                cachedIteration ?: WinRTMapIteration.forAdapters(keyAdapter, valueAdapter).also { cachedIteration = it }
            }
            return shape.open(map::firstIterator)
        }

        internal val previousStringMapValues: WinRTReferenceValueAdapter<V>?
            get() = if (keyAdapter === WinRTReferenceValueAdapters.string && valueAdapter.supportsPreviousRuntimeClass)
                valueAdapter else null

        private val lookup = projectedMapLookup(map, keyAdapter, valueAdapter) { key ->
            map.lookupElement(key, keyAdapter, valueAdapter)
        }

        override val size: Int get() = map.size().toIntChecked("IMap.Size")

        override val entries: MutableSet<MutableMap.MutableEntry<K, V>>
            get() = WinRTMutableMapEntries(this, { owner, entry, remove ->
                owner.map.matchesEntry(entry, owner.keyAdapter, owner.valueAdapter, remove)
            }) { it.entryIterator() }

        override fun containsKey(key: K): Boolean =
            if (keyAdapter.valueAbi != null) map.hasElementKey(key, keyAdapter) else keyAdapter.withInputAbi(key) { keyAbi -> map.hasKey(keyAbi) }

        override fun put(key: K, value: V): V? {
            val previous = get(key)
            map.insertElement(key, value, keyAdapter, valueAdapter)
            return previous
        }

        override fun get(key: K): V? = lookup(key)

        override fun remove(key: K): V? = map.lookupElement(key, keyAdapter, valueAdapter, remove = true)

        override fun clear() {
            map.clear()
        }

        override fun close() {
            map.close()
        }
    }

    /**
     * CsWinRT IDictionaryAdapter supplies mapped IMap methods on the authored object's
     * existing CCW. Resolve the current host value so shared shapes do not capture another
     * object's map or require a separate COM identity.
     */
    fun <K, V> ccwInterfaceDefinitions(
        keyAdapter: WinRTReferenceValueAdapter<K>,
        valueAdapter: WinRTReferenceValueAdapter<V>,
        interfaceId: Guid? = null,
    ): List<WinRTInspectableInterfaceDefinition> = listOf(
        managedIterableInterfaceDefinition(
            elementAdapter = winRTKeyValuePairAdapter(keyAdapter, valueAdapter),
            iteratorFactory = { value ->
                @Suppress("UNCHECKED_CAST")
                val managed = value as MutableMap<K, V>
                managed.entries.asSequence().map { ProjectionEntrySnapshot(it.key, it.value) }.iterator()
            },
        ),
        WinRTInspectableInterfaceDefinition(
            interfaceId = interfaceId ?: mapInterfaceId(keyAdapter, valueAdapter),
            methods = listOf(
                managedCollectionMethod(
                    signature = ComMethodSignature.of(keyAdapter.elementAbiKind, ComAbiValueKind.Pointer),
                ) { value, keyWord, resultOutWord, _, _, _, _ ->
                    @Suppress("UNCHECKED_CAST")
                    val managed = value as MutableMap<K, V>
                    val key = keyAdapter.readElementWord(keyWord)
                    val resultOut = RawAddress(resultOutWord)
                    if (!managed.containsKey(key)) {
                        return@managedCollectionMethod KnownHResults.E_BOUNDS.value
                    }
                    val value = managed.getValue(key)
                    resultOut.writeManagedValue(value, valueAdapter)
                    KnownHResults.S_OK.value
                },
                managedCollectionMethod(
                    signature = ComMethodSignature.of(ComAbiValueKind.Pointer),
                ) { value, outWord, _, _, _, _, _ ->
                    @Suppress("UNCHECKED_CAST")
                    val managed = value as MutableMap<K, V>
                    RawAddress(outWord).writeUInt32(managed.size.toUInt())
                    KnownHResults.S_OK.value
                },
                managedCollectionMethod(
                    signature = ComMethodSignature.of(keyAdapter.elementAbiKind, ComAbiValueKind.Pointer),
                ) { value, keyWord, outWord, _, _, _, _ ->
                    @Suppress("UNCHECKED_CAST")
                    val managed = value as MutableMap<K, V>
                    val key = keyAdapter.readElementWord(keyWord)
                    RawAddress(outWord).writeBoolean(managed.containsKey(key))
                    KnownHResults.S_OK.value
                },
                managedCollectionMethod(
                    signature = ComMethodSignature.of(ComAbiValueKind.Pointer),
                ) { value, resultOutWord, _, _, _, _, _ ->
                    @Suppress("UNCHECKED_CAST")
                    val managed = value as MutableMap<K, V>
                    val resultOut = RawAddress(resultOutWord)
                    resultOut.writeReturnedPointer(
                        WinRTReadOnlyDictionaryProjection.ToAbiHelper(
                            managed.toMap(),
                            keyAdapter,
                            valueAdapter,
                        ).detachReference(),
                    )
                    KnownHResults.S_OK.value
                },
                managedCollectionMethod(
                    signature = ComMethodSignature.of(keyAdapter.elementAbiKind, valueAdapter.elementAbiKind, ComAbiValueKind.Pointer),
                ) { value, keyWord, valueWord, outWord, _, _, _ ->
                    @Suppress("UNCHECKED_CAST")
                    val managed = value as MutableMap<K, V>
                    val key = keyAdapter.readElementWord(keyWord)
                    val value = valueAdapter.readElementWord(valueWord)
                    val replaced = managed.containsKey(key)
                    managed[key] = value
                    RawAddress(outWord).writeBoolean(replaced)
                    KnownHResults.S_OK.value
                },
                managedCollectionMethod(
                    signature = ComMethodSignature.of(keyAdapter.elementAbiKind),
                ) { value, keyWord, _, _, _, _, _ ->
                    @Suppress("UNCHECKED_CAST")
                    val managed = value as MutableMap<K, V>
                    val key = keyAdapter.readElementWord(keyWord)
                    if (!managed.containsKey(key)) {
                        KnownHResults.E_BOUNDS.value
                    } else {
                        managed.remove(key)
                        KnownHResults.S_OK.value
                    }
                },
                managedCollectionMethod(
                    signature = ComMethodSignature.of(),
                ) { value, _, _, _, _, _, _ ->
                    @Suppress("UNCHECKED_CAST")
                    val managed = value as MutableMap<K, V>
                    managed.clear()
                    KnownHResults.S_OK.value
                },
            ),
        ),
    )

    internal class ToAbiHelper<K, V>(
        private val managed: MutableMap<K, V>,
        private val keyAdapter: WinRTReferenceValueAdapter<K>,
        private val valueAdapter: WinRTReferenceValueAdapter<V>,
        interfaceId: Guid? = null,
    ) {
        private val mapId: Guid = interfaceId ?: mapInterfaceId(keyAdapter, valueAdapter)
        private val host = createCollectionHost(
            managedValue = managed,
            defaultInterfaceId = mapId,
            interfaceDefinitions = ccwInterfaceDefinitions(keyAdapter, valueAdapter, mapId),
        )

        fun createMarshaler(): WinRTCollectionProjectionMarshaler =
            WinRTProjectionMarshaler.hosted(host, mapId)

        fun detachReference(): RawAddress = host.detachReference(mapId)
    }

    fun <K, V> createMarshaler(
        value: MutableMap<K, V>?,
        keyAdapter: WinRTReferenceValueAdapter<K>,
        valueAdapter: WinRTReferenceValueAdapter<V>,
        interfaceId: Guid? = null,
    ): WinRTCollectionProjectionMarshaler? {
        if (value == null) {
            return null
        }
        borrowedProjectionMarshaler(value, mapTypeHandle(keyAdapter, valueAdapter, interfaceId))?.let { return it }
        return ToAbiHelper(value, keyAdapter, valueAdapter, interfaceId).createMarshaler()
    }

    fun <K, V> fromManaged(
        value: MutableMap<K, V>?,
        keyAdapter: WinRTReferenceValueAdapter<K>,
        valueAdapter: WinRTReferenceValueAdapter<V>,
        interfaceId: Guid? = null,
    ): RawAddress =
        if (value == null) {
            PlatformAbi.nullPointer
        } else {
            val iid = interfaceId ?: mapInterfaceId(keyAdapter, valueAdapter)
            acquireMapAbiOr(
                value, (value as? FromAbiHelper<*, *>)?.nativeObject, iid,
                { mapTypeHandle(keyAdapter, valueAdapter, iid) },
            ) { ToAbiHelper(value, keyAdapter, valueAdapter, iid).detachReference() }
        }

    fun <K, V> fromAbi(
        pointer: RawAddress,
        keyAdapter: WinRTReferenceValueAdapter<K>,
        valueAdapter: WinRTReferenceValueAdapter<V>,
        interfaceId: Guid? = null,
    ): FromAbiHelper<K, V>? {
        val iid = interfaceId ?: mapInterfaceId(keyAdapter, valueAdapter)
        return readOwned(pointer, keyAdapter, valueAdapter, iid) { mapTypeHandle(keyAdapter, valueAdapter, iid) }
    }

    fun <K, V> ownedReader(
        keyAdapter: WinRTReferenceValueAdapter<K>,
        valueAdapter: WinRTReferenceValueAdapter<V>,
        interfaceId: Guid,
    ): WinRTClosedCollectionReader<MutableMap<K, V>> = ownedReader(keyAdapter, valueAdapter, interfaceId, null)

    fun <K, V> ownedReader(
        keyAdapter: WinRTReferenceValueAdapter<K>,
        valueAdapter: WinRTReferenceValueAdapter<V>,
        interfaceId: Guid,
        iterableInterfaceId: Guid,
        iteratorInterfaceId: Guid,
    ): WinRTClosedCollectionReader<MutableMap<K, V>> = ownedReader(
        keyAdapter, valueAdapter, interfaceId,
        WinRTMapIteration(iterableInterfaceId, iteratorInterfaceId, winRTKeyValuePairAdapter(keyAdapter, valueAdapter)),
    )

    private fun <K, V> ownedReader(
        keyAdapter: WinRTReferenceValueAdapter<K>,
        valueAdapter: WinRTReferenceValueAdapter<V>,
        interfaceId: Guid,
        iteration: WinRTMapIteration<K, V>?,
    ): WinRTClosedCollectionReader<MutableMap<K, V>> {
        val typeHandle = mapTypeHandle(keyAdapter, valueAdapter, interfaceId)
        val cacheShape = ClosedProjectionShape(interfaceId, keyAdapter.projectionMapping, valueAdapter.projectionMapping)
        return WinRTClosedCollectionReader { pointer ->
            readOwned(pointer, keyAdapter, valueAdapter, interfaceId, iteration, cacheShape) { typeHandle }
        }
    }

    private inline fun <K, V> readOwned(
        pointer: RawAddress,
        keyAdapter: WinRTReferenceValueAdapter<K>,
        valueAdapter: WinRTReferenceValueAdapter<V>,
        interfaceId: Guid,
        iteration: WinRTMapIteration<K, V>? = null,
        cacheShape: ClosedProjectionShape = ClosedProjectionShape(interfaceId, keyAdapter.projectionMapping, valueAdapter.projectionMapping),
        crossinline typeHandleFactory: () -> WinRTTypeHandle,
    ): FromAbiHelper<K, V>? {
        return ComWrappersSupport.createRcwForOwnedInterfaceProjection(
            pointer = pointer,
            shape = cacheShape,
            typeHandleFactory = typeHandleFactory,
        ) { owner, typeHandle ->
            FromAbiHelper(
                map = WinRTMapReference.Projected(owner),
                keyAdapter = keyAdapter,
                valueAdapter = valueAdapter,
                primaryTypeHandle = typeHandle,
                iteration = iteration,
            )
        }
    }
}

private fun <T> iterableInterfaceId(adapter: WinRTReferenceValueAdapter<T>): Guid =
    WinRTCollectionInterfaceIds.iterable(adapter.typeSignature)

private fun <T> iteratorInterfaceId(adapter: WinRTReferenceValueAdapter<T>): Guid =
    WinRTCollectionInterfaceIds.iterator(adapter.typeSignature)

private fun <T> vectorViewInterfaceId(adapter: WinRTReferenceValueAdapter<T>): Guid =
    WinRTCollectionInterfaceIds.vectorView(adapter.typeSignature)

private fun <K, V> mapViewInterfaceId(
    keyAdapter: WinRTReferenceValueAdapter<K>,
    valueAdapter: WinRTReferenceValueAdapter<V>,
): Guid = WinRTCollectionInterfaceIds.mapView(keyAdapter.typeSignature, valueAdapter.typeSignature)

private fun <K, V> mapInterfaceId(
    keyAdapter: WinRTReferenceValueAdapter<K>,
    valueAdapter: WinRTReferenceValueAdapter<V>,
): Guid = WinRTCollectionInterfaceIds.map(keyAdapter.typeSignature, valueAdapter.typeSignature)

private fun <K, V> keyValuePairInterfaceId(
    keyAdapter: WinRTReferenceValueAdapter<K>,
    valueAdapter: WinRTReferenceValueAdapter<V>,
): Guid = WinRTCollectionInterfaceIds.keyValuePair(keyAdapter.typeSignature, valueAdapter.typeSignature)

private fun <T> iterableTypeHandle(
    adapter: WinRTReferenceValueAdapter<T>,
    interfaceId: Guid = iterableInterfaceId(adapter),
): WinRTTypeHandle =
    WinRTTypeHandle("kotlin.collections.Iterable<${adapter.projectedTypeName}>", interfaceId)

private fun <T> iteratorTypeHandle(
    adapter: WinRTReferenceValueAdapter<T>,
    interfaceId: Guid = iteratorInterfaceId(adapter),
): WinRTTypeHandle = WinRTTypeHandle("kotlin.collections.Iterator<${adapter.projectedTypeName}>", interfaceId)

private fun <T> vectorViewTypeHandle(
    adapter: WinRTReferenceValueAdapter<T>,
    interfaceId: Guid = vectorViewInterfaceId(adapter),
): WinRTTypeHandle = WinRTTypeHandle("kotlin.collections.List<${adapter.projectedTypeName}>", interfaceId)

// CsWinRT's closed IMap / IMapView marshaler can copy an existing native interface.
// Only the final wrapper for that map family supplies a known reference. Alternate IIDs
// and user-defined projections still use the normal interface lookup.
private inline fun acquireMapAbiOr(
    value: Any,
    knownReference: ComObjectReference?,
    interfaceId: Guid,
    projectedType: () -> WinRTTypeHandle,
    create: () -> RawAddress,
): RawAddress =
    if (knownReference != null && knownReference.interfaceId == interfaceId) {
        knownReference.acquireOwnedPointer().asRawAddress()
    } else {
        acquireProjectedAbiOr(value, interfaceId, projectedType, create)
    }

private fun <K, V> mapViewTypeHandle(
    keyAdapter: WinRTReferenceValueAdapter<K>,
    valueAdapter: WinRTReferenceValueAdapter<V>,
    interfaceId: Guid? = null,
): WinRTTypeHandle =
    WinRTTypeHandle(
        "kotlin.collections.Map<${keyAdapter.projectedTypeName}, ${valueAdapter.projectedTypeName}>",
        interfaceId ?: mapViewInterfaceId(keyAdapter, valueAdapter),
    )

private fun <K, V> mapTypeHandle(
    keyAdapter: WinRTReferenceValueAdapter<K>,
    valueAdapter: WinRTReferenceValueAdapter<V>,
    interfaceId: Guid? = null,
): WinRTTypeHandle =
    WinRTTypeHandle(
        "kotlin.collections.MutableMap<${keyAdapter.projectedTypeName}, ${valueAdapter.projectedTypeName}>",
        interfaceId ?: mapInterfaceId(keyAdapter, valueAdapter),
    )

private fun <K, V> readPair(
    pointer: RawAddress,
    keys: WinRTReferenceValueAdapter<K>,
    values: WinRTReferenceValueAdapter<V>,
): Map.Entry<K, V> {
    if (PlatformAbi.isNull(pointer)) return ProjectionEntrySnapshot(keys.defaultValue(), values.defaultValue())
    val pair = pointer.asRawComPtr()
    return ProjectionEntrySnapshot(
        readPairElement(pair, WinRTCollectionSlots.KeyValuePairKey, keys),
        readPairElement(pair, WinRTCollectionSlots.KeyValuePairValue, values),
    )
}

private data class EntryProjectionMapping(val key: Any?, val value: Any?)

fun <K, V> winRTKeyValuePairAdapter(
    keyAdapter: WinRTReferenceValueAdapter<K>,
    valueAdapter: WinRTReferenceValueAdapter<V>,
): WinRTReferenceValueAdapter<Map.Entry<K, V>> =
    object : WinRTReferenceValueAdapter<Map.Entry<K, V>>(
        projectedTypeName = "kotlin.collections.Map.Entry<${keyAdapter.projectedTypeName}, ${valueAdapter.projectedTypeName}>",
        typeSignature = WinRTCollectionInterfaceIds.keyValuePairSignature(keyAdapter.typeSignature, valueAdapter.typeSignature),
        projector = { reference ->
            reference?.comPtr?.withCallPointer { pair -> readPair(pair.asRawAddress(), keyAdapter, valueAdapter) }
                ?: ProjectionEntrySnapshot(keyAdapter.defaultValue(), valueAdapter.defaultValue())
        },
        marshaller = { entry ->
            createCollectionHost(
                managedValue = entry,
                defaultInterfaceId = keyValuePairInterfaceId(keyAdapter, valueAdapter),
                interfaceDefinitions = listOf(
                    WinRTInspectableInterfaceDefinition(
                        interfaceId = keyValuePairInterfaceId(keyAdapter, valueAdapter),
                        methods = listOf(
                            collectionMethod(
                                signature = ComMethodSignature.of(ComAbiValueKind.Pointer),
                            ) { outWord, _, _, _, _, _, _ ->
                                RawAddress(outWord).writeManagedValue(entry.key, keyAdapter)
                                KnownHResults.S_OK.value
                            },
                            collectionMethod(
                                signature = ComMethodSignature.of(ComAbiValueKind.Pointer),
                            ) { outWord, _, _, _, _, _, _ ->
                                RawAddress(outWord).writeManagedValue(entry.value, valueAdapter)
                                KnownHResults.S_OK.value
                            },
                        ),
                    ),
                ),
            ).let { host ->
                val reference = host.createReference(keyValuePairInterfaceId(keyAdapter, valueAdapter))
                host.releaseManagedReference()
                reference
            }
        },
    ) {
        override val projectionMapping: Any = EntryProjectionMapping(keyAdapter.projectionMapping, valueAdapter.projectionMapping)

        // A collection already returns the typed IKeyValuePair pointer. Both getters
        // complete before the caller releases it, including on a projection failure.
        override fun projectAbi(pointer: RawAddress): Map.Entry<K, V> =
            readPair(pointer, keyAdapter, valueAdapter)

        override fun defaultValue(): Map.Entry<K, V> =
            ProjectionEntrySnapshot(keyAdapter.defaultValue(), valueAdapter.defaultValue())
    }

private fun createCollectionHost(
    managedValue: Any,
    defaultInterfaceId: Guid,
    interfaceDefinitions: List<WinRTInspectableInterfaceDefinition>,
): WinRTInspectableComObject {
    val definition = InteropRuntimeHooks.augmentInspectableDefinition(
        definition = WinRTCcwDefinition(
            interfaceDefinitions = interfaceDefinitions,
            defaultInterfaceId = defaultInterfaceId,
        ),
    )
    return WinRTInspectableComObject(
        interfaceDefinitions = definition.interfaceDefinitions,
        hiddenInterfaceDefinitions = definition.hiddenInterfaceDefinitions,
        defaultInterfaceId = definition.defaultInterfaceId,
        managedValue = managedValue,
        shapeCacheKey = definition,
    )
}

private fun iterableInterfaceDefinition(
    elementAdapter: WinRTReferenceValueAdapter<*>,
    iteratorFactory: () -> Iterator<*>,
): WinRTInspectableInterfaceDefinition =
    managedIterableInterfaceDefinition(elementAdapter) { _: Any? -> iteratorFactory() }

// C++/WinRT collection vtables receive the operands in their closed ABI types.
// Choose the register entry when the method is prepared. By-value structs use the
// platform callback's borrowed struct storage, and tracing keeps the host's diagnostic path.
private fun collectionMethod(signature: ComMethodSignature, callback: ComRawWordCallback): WinRTInspectableMethodDefinition =
    if (signature.supportsRawWordCallback() && !FeatureSwitches.traceCcw) {
        WinRTInspectableMethodDefinition(signature, rawWordHandler = callback)
    } else {
        WinRTInspectableMethodDefinition(signature) { args ->
            signature.withCollectionWords(args) { a, b, c, d, e, f -> callback.invoke(a, b, c, d, e, f, 0L) }
        }
    }

private fun managedCollectionMethod(signature: ComMethodSignature, callback: ManagedComRawWordCallback): WinRTInspectableMethodDefinition =
    if (signature.supportsRawWordCallback() && !FeatureSwitches.traceCcw) {
        WinRTInspectableMethodDefinition(signature, managedRawWordHandler = callback)
    } else {
        WinRTInspectableMethodDefinition(signature) { target, args ->
            signature.withCollectionWords(args) { a, b, c, d, e, f -> callback.invoke(target, a, b, c, d, e, f) }
        }
    }

private inline fun ComMethodSignature.withCollectionWords(
    arguments: List<Any?>,
    invoke: (Long, Long, Long, Long, Long, Long) -> Int,
): Int = invoke(
    collectionWord(arguments, 0), collectionWord(arguments, 1), collectionWord(arguments, 2),
    collectionWord(arguments, 3), collectionWord(arguments, 4), collectionWord(arguments, 5),
)

private fun ComMethodSignature.collectionWord(arguments: List<Any?>, index: Int): Long =
    if (index < arguments.size) ComAbiWord.fromDynamic(explicitParameterKinds[index], arguments[index]) else 0L

private fun managedIterableInterfaceDefinition(
    elementAdapter: WinRTReferenceValueAdapter<*>,
    iteratorFactory: (Any?) -> Iterator<*>,
): WinRTInspectableInterfaceDefinition =
    WinRTInspectableInterfaceDefinition(
        interfaceId = iterableInterfaceId(elementAdapter),
        methods = listOf(
            managedCollectionMethod(
                signature = ComMethodSignature.of(ComAbiValueKind.Pointer),
            ) { value, resultOutWord, _, _, _, _, _ ->
                val resultOut = RawAddress(resultOutWord)
                @Suppress("UNCHECKED_CAST")
                resultOut.writeReturnedPointer(
                    WinRTIteratorProjection.detachReference(
                        iteratorFactory(value),
                        elementAdapter as WinRTReferenceValueAdapter<Any?>,
                    ),
                )
                KnownHResults.S_OK.value
            },
        ),
    )

private fun RawAddress.writeReturnedPointer(pointer: RawAddress) {
    PlatformAbi.writePointer(this, pointer)
}

private fun <T> RawAddress.writeManagedValues(
    values: List<T>,
    adapter: WinRTReferenceValueAdapter<T>,
) {
    var writtenCount = 0
    try {
        values.forEachIndexed { index, value ->
            writeManagedValue(value, adapter, index)
            writtenCount++
        }
    } catch (error: Throwable) {
        // CsWinRT MarshalInterfaceHelper<T>.CopyManagedArray releases prior owned outputs.
        // The scalar writer already rolled back the current element before propagating.
        repeat(writtenCount) { index ->
            try {
                adapter.disposeElement(adapter.elementAt(this, index))
            } catch (cleanupError: Throwable) {
                error.addSuppressed(cleanupError)
            }
        }
        throw error
    }
}

private fun <T> RawAddress.writeManagedValue(
    value: T,
    adapter: WinRTReferenceValueAdapter<T>,
    index: Int = 0,
) {
    adapter.writeElement(value, adapter.elementAt(this, index))
}

private fun RawAddress.writeBoolean(value: Boolean) {
    PlatformAbi.writeInt8(this, if (value) 1 else 0)
}

private fun RawAddress.writeUInt32(value: UInt) {
    PlatformAbi.writeInt32(this, value.toInt())
}


private class ProjectionEntrySnapshot<K, V>(
    override val key: K,
    override val value: V,
) : Map.Entry<K, V> {
    override fun equals(other: Any?): Boolean = other is Map.Entry<*, *> && key == other.key && value == other.value
    override fun hashCode(): Int = (key?.hashCode() ?: 0) xor (value?.hashCode() ?: 0)
    override fun toString(): String = "$key=$value"
}
