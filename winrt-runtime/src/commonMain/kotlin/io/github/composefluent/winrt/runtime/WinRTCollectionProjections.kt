package io.github.composefluent.winrt.runtime

import kotlin.collections.AbstractList
import kotlin.collections.AbstractMap
import kotlin.collections.AbstractMutableList
import kotlin.collections.AbstractMutableMap
import kotlin.contracts.ExperimentalContracts
import kotlin.contracts.InvocationKind
import kotlin.contracts.contract
import kotlin.reflect.KClass
import kotlinx.atomicfu.atomic

/**
 * Runtime projection helper layer corresponding to `.cswinrt/src/WinRT.Runtime/Projections/IEnumerable*`,
 * `IList*`, `IReadOnlyList*`, `IDictionary*`, and `IReadOnlyDictionary*`.
 *
 * This slice owns RCW/CCW helper structure and `CreateMarshaler` / `FromManaged` / `FromAbi` paths.
 * Reference elements use pointer marshalers; value elements reuse the registered typed ABI
 * descriptor used by value boxing. Collection behavior is shared by all generated projections.
 */
@InternalWinRTApi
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

    @kotlin.concurrent.Volatile
    private var cachedCollections: CollectionLayouts<T>? = null

    internal val collections: CollectionLayouts<T>
        get() = cachedCollections ?: withObjectReferenceLock(this) {
            cachedCollections ?: CollectionLayouts(this).also { cachedCollections = it }
        }

    // A process-wide key adapter must not keep a value adapter or its closures alive.
    @kotlin.concurrent.Volatile
    private var lastMapLayouts: PlatformManagedWeakReference<MapLayouts<T, *>>? = null

    @Suppress("UNCHECKED_CAST")
    internal fun <V> mapLayouts(values: WinRTReferenceValueAdapter<V>): MapLayouts<T, V> {
        val current = lastMapLayouts?.get()
        if (current != null && current.values === values) return current as MapLayouts<T, V>
        return MapLayouts(this, values).also { lastMapLayouts = PlatformManagedWeakReference(it) }
    }

    // Equivalent adapters share only an RCW's type handle. The caller still supplies
    // the mapping for cache lookup and conversion. CCWs require the exact adapter.
    internal fun mapType(values: WinRTReferenceValueAdapter<*>, mutable: Boolean): WinRTTypeHandle {
        val recent = lastMapLayouts?.get()
        val layouts = if (recent != null && recent.matchesType(values)) recent else mapLayouts(values)
        return if (mutable) layouts.mapType else layouts.viewType
    }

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

    // Custom adapters may attach a fallible owner. Publish the result only after closing it.
    internal open fun detachOutputAbi(value: T): RawAddress {
        val carrier = createOutputMarshaler(value)
        val abi = carrier.abi
        try {
            carrier.close()
        } catch (error: Throwable) {
            error.attemptRelease { disposeAbi(abi) }
            throw error
        }
        return abi
    }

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

@InternalWinRTApi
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
    // Reference-valued lookups capture a ComPtr during construction. Value
    // lookups keep the reference itself and can publish without exporting it.
    internal fun supportsEmbeddedMap(shape: ClosedProjectionShape): Boolean =
        shape.secondMapping is ValueMapping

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

            override fun detachOutputAbi(value: T?): RawAddress =
                if (value == null) RawAddress.Null else adapter.detachOutputAbi(value)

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
                    reference.comPtr.withCallPointer { active ->
                        ValueBoxingInterop.readReferenceValue(IID.NullableString, active.asRawAddress()) as? String ?: ""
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
            ): R = withNativeHStringReferenceAbi(value, action)

            override fun <R> withInputAbiAndPointerOutRaw(
                value: String,
                action: RawAddressPairAction<R>,
            ): R = withNativeHStringReferenceAbi(value, action::invoke)

            override fun <V> mapLookup(
                reference: WinRTCollectionReferenceBase, values: WinRTReferenceValueAdapter<V>,
            ): (String) -> V? = stringMapLookup(reference, values)

            override fun detachOutputAbi(value: String): RawAddress =
                NativeStringMarshaller.toOwnedAbi(value)

            override fun createOutputMarshaler(value: String): WinRTObjectMarshaler {
                val hstring = NativeStringMarshaller.fromManaged(value)
                return WinRTObjectMarshaler(NativeStringMarshaller.getAbi(hstring))
            }

            override fun projectAbi(pointer: RawAddress): String =
                NativeStringMarshaller.fromAbi(pointer)

            override fun projectOwnedAbi(pointer: RawAddress): String =
                consumeOwnedHString(pointer)

            override fun disposeAbi(pointer: RawAddress) {
                NativeStringMarshaller.disposeAbi(pointer)
            }
        }

    val inspectable: WinRTReferenceValueAdapter<IInspectableReference> =
        object : WinRTReferenceValueAdapter<IInspectableReference>(
            projectedTypeName = "io.github.composefluent.winrt.runtime.IInspectableReference",
            typeSignature = WinRTTypeSignature.object_(),
            projector = { reference ->
                reference?.asInspectable() ?: IInspectableReference(PlatformAbi.nullComPtr, IID.IInspectable)
            },
            marshaller = { value -> IInspectableReference(value.acquireOwnedPointer(), IID.IInspectable) },
        ) {
            // Transfer one independent reference without creating a second owner and Cleaner.
            override fun detachOutputAbi(value: IInspectableReference): RawAddress =
                value.acquireOwnedPointer().asRawAddress()
        }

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

            // Object already has a borrowed ABI reader. A temporary IUnknownReference
            // would only pass this same pointer back and register a cleaner.
            override fun projectAbi(pointer: RawAddress): Any? = WinRTObjectMarshaller.fromAbi(pointer)

            override fun createInputMarshaler(value: Any?): WinRTObjectMarshaler =
                WinRTObjectMarshaller.createMarshaler(value)

            // Map lookup initializes its own output. Pass both addresses without boxing them.
            override fun <R> withInputAbiAndPointerOutRaw(
                value: Any?,
                action: RawAddressPairAction<R>,
            ): R {
                if (value is ComObjectReference && value !is WinRTProjectedDelegate) {
                    return value.withScopedInspectableInput { action.withOutput(it) }
                }
                // Keep the concrete owner visible to HotSpot in the map lookup loop.
                if (inlineManagedProjectionCalls && value != null) {
                    return WinRTObjectMarshaller.handOffCallInput(value) { input, owner ->
                        owner.use { action.withOutput(input) }
                    }
                }
                val key = if (value == null) null else createInputMarshaler(value)
                return key.use { action.withOutput(if (key == null) RawAddress.Null else key.abi) }
            }

            // A separate Native call here adds a GC frame to every explicit interface lookup.
            @Suppress("NOTHING_TO_INLINE")
            private inline fun <R> RawAddressPairAction<R>.withOutput(input: RawAddress): R =
                acquireNativeScalarScratchFrame().use { frame -> invoke(input, frame.pointer) }

            override fun detachOutputAbi(value: Any?): RawAddress =
                WinRTObjectMarshaller.fromManaged(value)

            // CsWinRT MarshalInspectable<T>.FromManaged detaches the caller's owned output.
            // Closing this transfer carrier must leave that reference in the ABI result slot.
            override fun createOutputMarshaler(value: Any?): WinRTObjectMarshaler {
                val abi = detachOutputAbi(value)
                return ComWrappersSupport.withProjectionFailureCleanup(cleanup = { disposeAbi(abi) }) {
                    WinRTObjectMarshaler(abi)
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

@InternalWinRTApi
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

    override fun detachOutputAbi(value: T): RawAddress = detach(value)

    override fun createOutputMarshaler(value: T): WinRTObjectMarshaler {
        val owned = detachOutputAbi(value)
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

// Only metadata preparation precedes the RCW's ownership boundary. Once
// createRcwForInterfaceProjection starts it handles its own rollback.
@OptIn(ExperimentalContracts::class)
private inline fun <T> prepareCollectionInput(pointer: RawAddress, borrowed: Boolean, prepare: () -> T): T {
    contract { callsInPlace(prepare, InvocationKind.EXACTLY_ONCE) }
    return try {
        prepare()
    } catch (failure: Throwable) {
        if (!borrowed) ComWrappersSupport.failOwnedProjection(pointer, failure)
        throw failure
    }
}

// Keep closed metadata off adapters used only for scalar values. Concurrent readers
// can publish equivalent immutable handles. Only marshaling a Kotlin collection
// requires method tables and their callbacks.
internal class CollectionLayouts<T>(private val element: WinRTReferenceValueAdapter<T>) {
    @kotlin.concurrent.Volatile
    private var cachedIterableType: WinRTTypeHandle? = null
    val iterableType: WinRTTypeHandle
        get() = cachedIterableType ?: iterableTypeHandle(element).also { cachedIterableType = it }

    @kotlin.concurrent.Volatile
    private var cachedIteratorType: WinRTTypeHandle? = null
    val iteratorType: WinRTTypeHandle
        get() = cachedIteratorType ?: iteratorTypeHandle(element).also { cachedIteratorType = it }

    @kotlin.concurrent.Volatile
    private var cachedViewType: WinRTTypeHandle? = null
    val viewType: WinRTTypeHandle
        get() = cachedViewType ?: vectorViewTypeHandle(element).also { cachedViewType = it }

    // Marshaling a view only needs its type. Create the mapping on the first projection back into Kotlin.
    @kotlin.concurrent.Volatile
    private var cachedViewShape: ClosedProjectionShape? = null
    val viewShape: ClosedProjectionShape
        get() = cachedViewShape ?: ClosedProjectionShape(viewType.interfaceId, element.projectionMapping)
            .also { cachedViewShape = it }

    // Explicit IIDs can differ from the default. Keep the mapping only,
    // and resolve the type handle only when building a new wrapper.
    @kotlin.concurrent.Volatile
    private var cachedExplicitView: ClosedProjectionShape? = null

    @kotlin.concurrent.Volatile
    private var cachedViewLayout: WinRTListProjection.Layout<T>? = null

    fun viewLayout(type: WinRTTypeHandle, shape: ClosedProjectionShape): WinRTListProjection.Layout<T> {
        val recent = cachedViewLayout
        if (recent != null && recent.type === type && recent.shape === shape) return recent
        return WinRTListProjection.Layout(element, type, directSlots = true, shape = shape)
            .also { cachedViewLayout = it }
    }

    fun explicitViewShape(interfaceId: Guid): ClosedProjectionShape {
        val recent = cachedExplicitView
        if (recent != null && recent.interfaceId == interfaceId) return recent
        return ClosedProjectionShape(interfaceId, element.projectionMapping).also { cachedExplicitView = it }
    }

    @kotlin.concurrent.Volatile
    private var cachedVectorDescriptor: WinRTListProjection.Descriptor<T>? = null
    val vectorDescriptor: WinRTListProjection.Descriptor<T>
        get() = cachedVectorDescriptor ?: WinRTListProjection.Descriptor(element).also { cachedVectorDescriptor = it }

    @kotlin.concurrent.Volatile
    private var cachedHosts: CollectionHostLayouts<T>? = null

    val hosts: CollectionHostLayouts<T>
        get() = cachedHosts ?: withObjectReferenceLock(this) {
            cachedHosts ?: CollectionHostLayouts(element).also { cachedHosts = it }
        }
}

@InternalWinRTApi
object WinRTIterableProjection {
    fun <T> referenceAdapter(name: String, element: WinRTReferenceValueAdapter<T>): WinRTReferenceValueAdapter<Iterable<T>> {
        val signature = WinRTCollectionInterfaceIds.iterableSignature(element.typeSignature)
        val iid = ParameterizedInterfaceId.createFromSignature(signature)
        val type = iterableTypeHandle(element, iid)
        return OwnedInterfaceAdapter(name, signature, type, ClosedProjectionShape(iid, element.projectionMapping),
            { read(it, element, type) ?: emptyList() },
            { value ->
                acquireProjectedAbiOr(value, type) { element.collections.hosts.iterableLayout.detachCollection(value) }
            })
    }

    class FromAbiHelper<T> internal constructor(
        private val iterable: WinRTIterableReference,
        private val elementAdapter: WinRTReferenceValueAdapter<T>,
        override val primaryTypeHandle: WinRTTypeHandle,
    ) : Iterable<T>, IWinRTObject, AutoCloseable {
        override val nativeObject: ComObjectReference
            get() = iterable

        override fun iterator(): Iterator<T> {
            val type = elementAdapter.collections.iteratorType
            return WinRTIteratorProjection.FromAbiHelper(iterable.first(type.interfaceId), elementAdapter, type)
        }

        override fun close() {
            iterable.close()
        }
    }

    fun <T> createMarshaler(
        value: Iterable<T>?,
        elementAdapter: WinRTReferenceValueAdapter<T>,
    ): WinRTCollectionProjectionMarshaler? {
        if (value == null) {
            return null
        }
        val layouts = elementAdapter.collections
        return borrowedProjectionMarshaler(value, layouts.iterableType) ?: layouts.hosts.iterableLayout.marshalCollection(value)
    }

    fun <T> fromManaged(
        value: Iterable<T>?,
        elementAdapter: WinRTReferenceValueAdapter<T>,
    ): RawAddress =
        if (value == null) {
            PlatformAbi.nullPointer
        } else {
            val layouts = elementAdapter.collections
            acquireProjectedAbiOr(value, layouts.iterableType) { layouts.hosts.iterableLayout.detachCollection(value) }
        }

    fun <T> fromBorrowedAbi(pointer: RawAddress, elementAdapter: WinRTReferenceValueAdapter<T>): FromAbiHelper<T>? =
        read(pointer, elementAdapter, borrowed = true)

    fun <T> fromAbi(pointer: RawAddress, elementAdapter: WinRTReferenceValueAdapter<T>): FromAbiHelper<T>? =
        read(pointer, elementAdapter)

    private fun <T> read(
        pointer: RawAddress,
        elementAdapter: WinRTReferenceValueAdapter<T>,
        type: WinRTTypeHandle? = null,
        borrowed: Boolean = false,
    ): FromAbiHelper<T>? {
        if (PlatformAbi.isNull(pointer)) return null
        val handle: WinRTTypeHandle
        val shape = prepareCollectionInput(pointer, borrowed) {
            handle = type ?: elementAdapter.collections.iterableType
            ClosedProjectionShape(handle.interfaceId, elementAdapter.projectionMapping)
        }
        return ComWrappersSupport.createRcwForInterfaceProjection(
            pointer = pointer,
            borrowed = borrowed,
            shape = shape,
            typeHandleFactory = { handle },
        ) { owner, typeHandle ->
            FromAbiHelper(
                iterable = WinRTIterableReference(owner),
                elementAdapter = elementAdapter,
                primaryTypeHandle = typeHandle,
            )
        }
    }
}

@InternalWinRTApi
object WinRTIteratorProjection {
    fun <T> referenceAdapter(
        name: String,
        signature: WinRTTypeSignature,
        interfaceId: Guid,
        element: WinRTReferenceValueAdapter<T>,
    ): WinRTReferenceValueAdapter<Iterator<T>> {
        val type = iteratorTypeHandle(element, interfaceId)
        val layout by lazy { iteratorLayout(interfaceId, element) }
        return object : OwnedInterfaceAdapter<Iterator<T>>(name, signature, type,
            collectionShape = ClosedProjectionShape(interfaceId, element.projectionMapping),
            fromOwned = { pointer ->
                require(!PlatformAbi.isNull(pointer)) { "Expected a non-null $name iterator." }
                val owner = createReferenceForOwnedInterfaceResult(pointer, interfaceId, createReference = ::WinRTIteratorReference)
                ComWrappersSupport.withProjectionFailureCleanup(owner) { FromAbiHelper(owner, element, type) }
            },
            detach = { layout.detachCollection(ManagedCollectionIterator(it)) },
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

    fun <T> detachReference(
        managed: Iterator<T>,
        elementAdapter: WinRTReferenceValueAdapter<T>,
    ): RawAddress =
        elementAdapter.collections.hosts.iteratorLayout.detachCollection(ManagedCollectionIterator(managed))

    fun <T> fromReference(
        reference: IUnknownReference,
        elementAdapter: WinRTReferenceValueAdapter<T>,
    ): FromAbiHelper<T> {
        val type = elementAdapter.collections.iteratorType
        val iterator = WinRTIteratorReference(reference.acquireOwnedPointer().asRawAddress(), type.interfaceId)
        return FromAbiHelper(iterator, elementAdapter, type)
    }

    fun <T> createReference(
        managed: Iterator<T>,
        elementAdapter: WinRTReferenceValueAdapter<T>,
    ): IUnknownReference {
        val layout = elementAdapter.collections.hosts.iteratorLayout
        val pointer = layout.detachCollection(ManagedCollectionIterator(managed))
        return IUnknownReference(pointer.asRawComPtr(), layout.defaultInterfaceId)
    }
}

@InternalWinRTApi
object WinRTReadOnlyListProjection {
    fun <T> referenceAdapter(name: String, element: WinRTReferenceValueAdapter<T>): WinRTReferenceValueAdapter<List<T>> {
        val signature = WinRTCollectionInterfaceIds.vectorViewSignature(element.typeSignature)
        val iid = ParameterizedInterfaceId.createFromSignature(signature)
        val type = vectorViewTypeHandle(element, iid)
        val shape = ClosedProjectionShape(iid, element.projectionMapping)
        return OwnedInterfaceAdapter(name, signature, type, shape,
            { read(it, element, shape) { type } ?: emptyList() },
            { value ->
                acquireProjectedAbiOr(value, type) { element.collections.hosts.viewLayout.detachCollection(value) }
            })
    }

    class FromAbiHelper<T> internal constructor(
        vectorView: WinRTVectorViewReference?,
        private val layout: WinRTListProjection.Layout<T>,
        internal val embeddedPointerBits: Long = 0L,
    ) : AbstractList<T>(), FusedClosedCollectionOwner {
        @kotlin.concurrent.Volatile
        private var _vector: WinRTVectorViewReference? = null
        private val embeddedLeases = atomic(0)
        private val embeddedRegistration = atomic<Any?>(null)
        init {
            if (vectorView != null) _vector = vectorView
        }
        internal val hasMaterializedNativeObject get() = _vector != null
        private val elementAdapter get() = layout.element
        private val directSlots get() = layout.directSlots
        override val primaryTypeHandle: WinRTTypeHandle get() = layout.type
        internal val fusedShape get() = checkNotNull(layout.shape)
        internal val leaseCount get() = embeddedLeases.value
        internal fun changeLeases(old: Int, new: Int) = embeddedLeases.compareAndSet(old, new)
        internal val currentRegistration get() = embeddedRegistration.value
        internal fun swapRegistration(old: Any?, new: Any?) = embeddedRegistration.compareAndSet(old, new)

        private val vectorView: WinRTVectorViewReference get() = _vector ?: withObjectReferenceLock(this) {
            _vector ?: (materializeVector() as WinRTVectorViewReference).also { _vector = it }
        }

        internal constructor(
            owner: ComPtr, elementAdapter: WinRTReferenceValueAdapter<T>, primaryTypeHandle: WinRTTypeHandle,
        ) : this(WinRTVectorViewReference(owner), WinRTListProjection.Layout(elementAdapter, primaryTypeHandle, true))

        // Existing callers can supply a subclass that overrides the ABI accessors.
        internal constructor(
            vectorView: WinRTVectorViewReference,
            elementAdapter: WinRTReferenceValueAdapter<T>,
            primaryTypeHandle: WinRTTypeHandle,
        ) : this(vectorView, WinRTListProjection.Layout(elementAdapter, primaryTypeHandle, false))

        override val nativeObject: ComObjectReference get() = vectorView
        override fun iterator(): Iterator<T> =
            if (directSlots) VectorBatchIterator(this, 9, elementAdapter)
            else super.iterator()
        override val size: Int get() = if (embeddedPointerBits != 0L) vectorSize() else vectorView.listSize()
        override fun get(index: Int): T =
            if (embeddedPointerBits != 0L) vectorGet(index, elementAdapter)
            else if (directSlots) vectorView.projectedListGet(index, elementAdapter)
            else vectorView.listGet(index, elementAdapter)
        override fun indexOf(element: T): Int =
            if (embeddedPointerBits != 0L) vectorIndexOf(element, elementAdapter, WinRTCollectionSlots.VectorViewIndexOf)
            else if (directSlots && element is String && elementAdapter === WinRTReferenceValueAdapters.string) {
                vectorView.comPtr.projectedStringIndexOf(element, WinRTCollectionSlots.VectorViewIndexOf, "IVectorView.IndexOf")
            } else vectorView.listIndexOf(element, elementAdapter)
        override fun contains(element: T): Boolean = indexOf(element) >= 0
        override fun close() = closeVector()
    }

    fun <T> createMarshaler(
        value: List<T>?,
        elementAdapter: WinRTReferenceValueAdapter<T>,
    ): WinRTCollectionProjectionMarshaler? {
        if (value == null) {
            return null
        }
        val layouts = elementAdapter.collections
        return borrowedProjectionMarshaler(value, layouts.viewType) ?: layouts.hosts.viewLayout.marshalCollection(value)
    }

    fun <T> fromManaged(
        value: List<T>?,
        elementAdapter: WinRTReferenceValueAdapter<T>,
    ): RawAddress =
        if (value == null) {
            PlatformAbi.nullPointer
        } else {
            val layouts = elementAdapter.collections
            acquireProjectedAbiOr(value, layouts.viewType) { layouts.hosts.viewLayout.detachCollection(value) }
        }

    fun <T> fromAbi(
        pointer: RawAddress,
        elementAdapter: WinRTReferenceValueAdapter<T>,
    ): FromAbiHelper<T>? = readAbi(pointer, elementAdapter, borrowed = false)

    fun <T> fromBorrowedAbi(pointer: RawAddress, elementAdapter: WinRTReferenceValueAdapter<T>): FromAbiHelper<T>? =
        readAbi(pointer, elementAdapter, borrowed = true)

    fun <T> fromAbi(
        pointer: RawAddress,
        elementAdapter: WinRTReferenceValueAdapter<T>,
        interfaceId: Guid,
    ): FromAbiHelper<T>? {
        if (PlatformAbi.isNull(pointer)) return null
        val shape = prepareCollectionInput(pointer, borrowed = false) {
            elementAdapter.collections.explicitViewShape(interfaceId)
        }
        return read(pointer, elementAdapter, shape) { vectorViewTypeHandle(elementAdapter, interfaceId) }
    }

    private fun <T> readAbi(
        pointer: RawAddress,
        elementAdapter: WinRTReferenceValueAdapter<T>,
        borrowed: Boolean,
    ): FromAbiHelper<T>? {
        if (PlatformAbi.isNull(pointer)) return null
        val layouts: CollectionLayouts<T>
        val shape = prepareCollectionInput(pointer, borrowed) {
            layouts = elementAdapter.collections
            layouts.viewShape
        }
        return read(pointer, elementAdapter, shape, borrowed) { layouts.viewType }
    }

    fun <T> ownedReader(
        elementAdapter: WinRTReferenceValueAdapter<T>,
        interfaceId: Guid,
    ): WinRTClosedCollectionReader<List<T>> {
        return OwnedReader(elementAdapter, vectorViewTypeHandle(elementAdapter, interfaceId))
    }

    internal class OwnedReader<T>(
        private val element: WinRTReferenceValueAdapter<T>,
        private val handle: WinRTTypeHandle,
    ) : WinRTClosedCollectionReader<List<T>> {
        val shape = ClosedProjectionShape(handle.interfaceId, element.projectionMapping)

        override fun fromAbi(pointer: RawAddress): List<T>? =
            read(pointer, element, shape) { handle }
    }

    private inline fun <T> read(
        pointer: RawAddress,
        elementAdapter: WinRTReferenceValueAdapter<T>,
        shape: ClosedProjectionShape,
        borrowed: Boolean = false,
        crossinline typeHandleFactory: () -> WinRTTypeHandle,
    ): FromAbiHelper<T>? {
        return ComWrappersSupport.createCollectionProjection(
            pointer = pointer,
            borrowed = borrowed,
            shape = shape,
            typeHandleFactory = typeHandleFactory,
        ) { owner, typeHandle ->
            FromAbiHelper(
                vectorView = owner?.let { WinRTVectorViewReference(it) },
                layout = elementAdapter.collections.viewLayout(typeHandle, shape),
                embeddedPointerBits = if (owner == null) pointer.value else 0L,
            )
        }
    }
}

private fun throwNegativeListIndex(): Nothing =
    throw IllegalArgumentException("index must be non-negative.")

@InternalWinRTApi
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
        internal val layout = Layout(elementAdapter, typeHandle, directSlots = true, shape = cacheShape)
    }

    fun <T> descriptor(elementAdapter: WinRTReferenceValueAdapter<T>): Descriptor<T> =
        elementAdapter.collections.vectorDescriptor

    // Share the immutable mapping across all vectors of the same closed type.
    // Only a vector constructed here can bypass overridable ABI accessors.
    internal class Layout<T>(
        val element: WinRTReferenceValueAdapter<T>,
        val type: WinRTTypeHandle,
        val directSlots: Boolean,
        val shape: ClosedProjectionShape? = null,
    ) {
        // Only the built-in adapter owns an HSTRING directly. Equal IIDs can still have custom mappings.
        val directStrings = preferDirectVectorSlots && directSlots && element === WinRTReferenceValueAdapters.string
    }

    class FromAbiHelper<T> internal constructor(
        vector: WinRTVectorReference?,
        private val layout: Layout<T>,
        internal val embeddedPointerBits: Long = 0L,
    ) : AbstractMutableList<T>(), FusedClosedCollectionOwner {
        @kotlin.concurrent.Volatile
        private var _vector: WinRTVectorReference? = null
        private val embeddedLeases = atomic(0)
        private val embeddedRegistration = atomic<Any?>(null)
        init {
            if (vector != null) _vector = vector
        }
        internal val hasMaterializedNativeObject get() = _vector != null
        internal val fusedShape get() = checkNotNull(layout.shape)
        internal val leaseCount get() = embeddedLeases.value
        internal fun changeLeases(old: Int, new: Int) = embeddedLeases.compareAndSet(old, new)
        internal val currentRegistration get() = embeddedRegistration.value
        internal fun swapRegistration(old: Any?, new: Any?) = embeddedRegistration.compareAndSet(old, new)

        @NoNativeInline
        private fun beginExternalVectorCall(): RawComObjectReferenceSupport? = vector.beginCallWithState()
        @NoNativeInline
        private fun externalVectorPointer(state: RawComObjectReferenceSupport?): RawComPtr = vector.pointerForCallState(state)
        @NoNativeInline
        private fun endExternalVectorCall(state: RawComObjectReferenceSupport?) = vector.endCallWithState(state)

        // Keep the uncontended IVector path on this concrete receiver without
        // inlining ComObjectReference's full fallback into every hot frame.
        internal inline fun <R> withVectorPointer(block: (RawComPtr) -> R): R {
            val bits = embeddedPointerBits
            val state = if (bits != 0L) {
                if (!changeLeases(0, 1)) beginNestedVectorCall()
                null
            } else {
                beginExternalVectorCall()
            }
            try {
                return block(if (bits != 0L) RawComPtr(bits) else externalVectorPointer(state))
            } finally {
                if (bits != 0L) {
                    if (!changeLeases(1, 0)) endNestedVectorCall()
                    winRTKeepAlive(this)
                } else {
                    endExternalVectorCall(state)
                }
            }
        }

        private val vector: WinRTVectorReference get() = _vector ?: withObjectReferenceLock(this) {
            _vector ?: (materializeVector() as WinRTVectorReference).also { _vector = it }
        }

        internal constructor(owner: ComPtr, descriptor: Descriptor<T>) :
            this(WinRTVectorReference(owner), descriptor.layout)

        internal constructor(
            vector: WinRTVectorReference,
            elementAdapter: WinRTReferenceValueAdapter<T>,
            primaryTypeHandle: WinRTTypeHandle,
        ) : this(vector, Layout(elementAdapter, primaryTypeHandle, directSlots = false))

        private val elementAdapter get() = layout.element
        private val directStrings get() = preferDirectVectorSlots && layout.directStrings
        override val primaryTypeHandle: WinRTTypeHandle get() = layout.type
        override val nativeObject: ComObjectReference get() = vector
        override fun iterator(): MutableIterator<T> =
            if (layout.directSlots) VectorBatchIterator(this, 16, elementAdapter, this)
            else super.iterator()
        override val size: Int get() {
            val bits = embeddedPointerBits
            if (bits == 0L) return externalSize()
            if (!embeddedLeases.compareAndSet(0, 1)) beginNestedVectorCall()
            val raw = try {
                readScalarGetterBits(RawAddress(bits), WinRTCollectionSlots.VectorSize)
            } finally {
                if (!embeddedLeases.compareAndSet(1, 0)) endNestedVectorCall()
                winRTKeepAlive(this)
            }
            return raw.toUInt().toIntChecked("IVector.Size")
        }

        @RetainNativeEntry @NoNativeInline
        private fun externalSize(): Int =
            if (directStrings) vector.projectedVectorSize() else vector.listSize()

        @Suppress("UNCHECKED_CAST")
        override fun get(index: Int): T {
            val bits = embeddedPointerBits
            if (!directStrings || bits == 0L) return slowGet(index)
            if (index < 0) throwNegativeListIndex()
            if (!embeddedLeases.compareAndSet(0, 1)) beginNestedVectorCall()
            return try {
                projectedStringGetAt(RawComPtr(bits), WinRTCollectionSlots.VectorGetAt, index.toUInt()) as T
            } finally {
                if (!embeddedLeases.compareAndSet(1, 0)) endNestedVectorCall()
                winRTKeepAlive(this)
            }
        }

        @Suppress("UNCHECKED_CAST")
        @RetainNativeEntry @NoNativeInline
        private fun slowGet(index: Int): T = when {
            directStrings -> vector.projectedStringGet(index) as T
            embeddedPointerBits != 0L -> vectorGet(index, elementAdapter)
            layout.directSlots -> vector.projectedListGet(index, elementAdapter)
            else -> vector.listGet(index, elementAdapter)
        }
        override fun indexOf(element: T): Int =
            if (embeddedPointerBits != 0L) vectorIndexOf(element, elementAdapter, WinRTCollectionSlots.VectorIndexOf)
            else if (layout.directSlots && element is String && elementAdapter === WinRTReferenceValueAdapters.string) {
                vector.comPtr.projectedStringIndexOf(element, WinRTCollectionSlots.VectorIndexOf, "IVector.IndexOf")
            } else vector.listIndexOf(element, elementAdapter)
        override fun contains(element: T): Boolean = indexOf(element) >= 0
        override fun remove(element: T): Boolean {
            val index = indexOf(element)
            if (index < 0) return false
            removePosition(index.toUInt())
            return true
        }
        override fun set(index: Int, element: T): T =
            updateVectorAt(index) {
                if (embeddedPointerBits != 0L) vectorWrite(10, element, elementAdapter, it)
                else vector.setElement(it, element, elementAdapter)
            }
        @Suppress("UNCHECKED_CAST")
        internal fun appendLiteral(value: String): Boolean {
            if (!directStrings) return add(value as T)
            appendProjectedString(value, literal = true)
            return true
        }

        override fun add(element: T): Boolean {
            // Caller-supplied vectors must still dispatch through their virtual append().
            if (directStrings && element is String) {
                appendProjectedString(element)
                return true
            }
            if (embeddedPointerBits == 0L) return vector.listAdd(element, elementAdapter)
            vectorWrite(WinRTCollectionSlots.VectorAppend, element, elementAdapter)
            return true
        }

        override fun add(index: Int, element: T) {
            if (embeddedPointerBits == 0L) return vector.listAdd(index, element, elementAdapter)
            require(index >= 0) { "index must be non-negative." }
            if (index == size) add(element) else vectorWrite(11, element, elementAdapter, index.toUInt())
        }

        private fun removePosition(index: UInt) {
            if (embeddedPointerBits == 0L) return vector.removeAt(index)
            withVectorPointer {
                WinRTPlatformApi.checkSucceededRaw(ComVtableInvoker.invokeArgs(it, WinRTCollectionSlots.VectorRemoveAt, index))
            }
        }

        override fun removeAt(index: Int): T = updateVectorAt(index, ::removePosition)
        override fun clear() {
            if (embeddedPointerBits == 0L) return vector.clear()
            withVectorPointer {
                WinRTPlatformApi.checkSucceededRaw(ComVtableInvoker.invoke(it, WinRTCollectionSlots.VectorClear))
            }
        }
        override fun close() = closeVector()
    }

    fun <T> createMarshaler(
        value: MutableList<T>?,
        elementAdapter: WinRTReferenceValueAdapter<T>,
    ): WinRTCollectionProjectionMarshaler? =
        value?.let { createMarshaler(it, elementAdapter.collections.vectorDescriptor) }

    fun <T> createMarshaler(
        value: MutableList<T>?,
        descriptor: Descriptor<T>,
    ): WinRTCollectionProjectionMarshaler? {
        if (value == null) {
            return null
        }
        borrowedProjectionMarshaler(value, descriptor.typeHandle)?.let { return it }
        return descriptor.elementAdapter.collections.hosts.vectorLayout.marshalCollection(value)
    }

    fun <T> fromManaged(
        value: MutableList<T>?,
        elementAdapter: WinRTReferenceValueAdapter<T>,
    ): RawAddress =
        if (value == null) RawAddress.Null else fromManaged(value, elementAdapter.collections.vectorDescriptor)

    fun <T> fromManaged(
        value: MutableList<T>?,
        descriptor: Descriptor<T>,
    ): RawAddress =
        if (value == null) {
            PlatformAbi.nullPointer
        } else {
            acquireProjectedAbiOr(value, descriptor.typeHandle) {
                descriptor.elementAdapter.collections.hosts.vectorLayout.detachCollection(value)
            }
        }

    fun <T> fromBorrowedAbi(pointer: RawAddress, elementAdapter: WinRTReferenceValueAdapter<T>): FromAbiHelper<T>? =
        if (PlatformAbi.isNull(pointer)) null
        else readAbi(pointer, elementAdapter.collections.vectorDescriptor, borrowed = true)

    fun <T> fromAbi(pointer: RawAddress, elementAdapter: WinRTReferenceValueAdapter<T>): FromAbiHelper<T>? =
        if (PlatformAbi.isNull(pointer)) null
        else {
            val descriptor = prepareCollectionInput(pointer, borrowed = false) { elementAdapter.collections.vectorDescriptor }
            fromAbi(pointer, descriptor)
        }

    fun <T> fromAbi(pointer: RawAddress, descriptor: Descriptor<T>): FromAbiHelper<T>? =
        readAbi(pointer, descriptor, borrowed = false)

    @RetainNativeEntry @NoNativeInline
    private fun <T> readAbi(pointer: RawAddress, descriptor: Descriptor<T>, borrowed: Boolean): FromAbiHelper<T>? {
        return ComWrappersSupport.createCollectionProjection(
            pointer = pointer,
            borrowed = borrowed,
            shape = descriptor.cacheShape,
            typeHandleFactory = { descriptor.typeHandle },
            factory = { owner, _ ->
                if (owner != null) FromAbiHelper(owner, descriptor)
                else FromAbiHelper(null, descriptor.layout, pointer.value)
            },
        )
    }
}

/** Reads one transferred ABI result using the metadata of a closed collection type. */
@InternalWinRTApi
fun interface WinRTClosedCollectionReader<out T> {
    fun fromAbi(pointer: RawAddress): T?
}

// A key adapter only holds a weak hint to the last pair. A live Kotlin-backed
// map can keep these handles through its slots. Pure native maps need no slots.
internal class MapLayouts<K, V>(
    val keys: WinRTReferenceValueAdapter<K>,
    val values: WinRTReferenceValueAdapter<V>,
) {
    @kotlin.concurrent.Volatile
    private var cachedMapType: WinRTTypeHandle? = null
    val mapType: WinRTTypeHandle
        get() = cachedMapType ?: mapTypeHandle(keys, values).also { cachedMapType = it }

    @kotlin.concurrent.Volatile
    private var cachedViewType: WinRTTypeHandle? = null
    val viewType: WinRTTypeHandle
        get() = cachedViewType ?: mapViewTypeHandle(keys, values).also { cachedViewType = it }

    fun matchesType(other: WinRTReferenceValueAdapter<*>): Boolean =
        values === other ||
            (values.typeSignature === other.typeSignature && values.projectedTypeName == other.projectedTypeName)

    @kotlin.concurrent.Volatile
    private var cachedHosts: MapHostLayouts<K, V>? = null
    val hosts: MapHostLayouts<K, V>
        get() = cachedHosts ?: MapHostLayouts(this).also { cachedHosts = it }
}

// The two dictionary interfaces share ownership and cache lookup, never an IID or a wrapper.
private typealias MapWrapper<K, V, T> = (
    ComPtr?, RawAddress, ClosedProjectionShape, WinRTTypeHandle,
    WinRTReferenceValueAdapter<K>, WinRTReferenceValueAdapter<V>, WinRTMapIteration<K, V>?,
) -> T

private inline fun <K, V, T : IWinRTObject> readMapAbi(
    pointer: RawAddress,
    keys: WinRTReferenceValueAdapter<K>,
    values: WinRTReferenceValueAdapter<V>,
    interfaceId: Guid?,
    mutable: Boolean,
    borrowed: Boolean,
    crossinline wrap: MapWrapper<K, V, T>,
): T? {
    if (PlatformAbi.isNull(pointer)) return null
    val type: WinRTTypeHandle?
    val shape = prepareCollectionInput(pointer, borrowed) {
        type = if (interfaceId == null) keys.mapType(values, mutable) else null
        val iid = interfaceId ?: checkNotNull(type).interfaceId
        ClosedProjectionShape(iid, keys.projectionMapping, values.projectionMapping)
    }
    return ComWrappersSupport.createCollectionProjection(
        pointer, shape, borrowed,
        allowEmbedded = WinRTReferenceValueAdapters.supportsEmbeddedMap(shape),
        typeHandleFactory = {
            type ?: if (mutable) mapTypeHandle(keys, values, shape.interfaceId)
            else mapViewTypeHandle(keys, values, shape.interfaceId)
        },
    ) { owner, handle -> wrap(owner, pointer, shape, handle, keys, values, null) }
}

private inline fun <K, V, T : IWinRTObject> ownedMapReader(
    keys: WinRTReferenceValueAdapter<K>,
    values: WinRTReferenceValueAdapter<V>,
    type: WinRTTypeHandle,
    iteration: WinRTMapIteration<K, V>?,
    crossinline wrap: MapWrapper<K, V, T>,
): WinRTClosedCollectionReader<T> {
    val shape = ClosedProjectionShape(type.interfaceId, keys.projectionMapping, values.projectionMapping)
    return WinRTClosedCollectionReader { pointer ->
        ComWrappersSupport.createCollectionProjection(
            pointer, shape, borrowed = false, typeHandleFactory = { type },
            allowEmbedded = WinRTReferenceValueAdapters.supportsEmbeddedMap(shape),
        ) { owner, handle -> wrap(owner, pointer, shape, handle, keys, values, iteration) }
    }
}

private fun <K, V> wrapMapView(
    owner: ComPtr?,
    pointer: RawAddress,
    shape: ClosedProjectionShape,
    type: WinRTTypeHandle,
    keys: WinRTReferenceValueAdapter<K>,
    values: WinRTReferenceValueAdapter<V>,
    iteration: WinRTMapIteration<K, V>?,
) = WinRTReadOnlyDictionaryProjection.FromAbiHelper(
    if (owner == null) WinRTMapViewReference.Projected(pointer.asRawComPtr(), shape) else WinRTMapViewReference.Projected(owner),
    keys, values, type, iteration,
)

private inline fun <K> WinRTCollectionReferenceBase.containsProjectedKey(
    key: K, adapter: WinRTReferenceValueAdapter<K>, crossinline hasKey: (RawAddress) -> Boolean,
): Boolean = when {
    adapter.valueAbi != null -> hasElementKey(key, adapter)
    key is String && adapter === WinRTReferenceValueAdapters.string &&
        (this is WinRTMapViewReference.Projected || this is WinRTMapReference.Projected) -> hasProjectedStringKey(key)
    else -> adapter.withInputAbi(key) { hasKey(it) }
}

@InternalWinRTApi
object WinRTReadOnlyDictionaryProjection {
    fun <K, V> referenceAdapter(
        name: String,
        key: WinRTReferenceValueAdapter<K>,
        value: WinRTReferenceValueAdapter<V>,
    ): WinRTReferenceValueAdapter<Map<K, V>> {
        val signature = WinRTCollectionInterfaceIds.mapViewSignature(key.typeSignature, value.typeSignature)
        val iid = ParameterizedInterfaceId.createFromSignature(signature)
        val type = mapViewTypeHandle(key, value, iid)
        val hosts by lazy { key.mapLayouts(value).hosts }
        val shape = ClosedProjectionShape(iid, key.projectionMapping, value.projectionMapping)
        return OwnedInterfaceAdapter(name, signature, type, shape,
            { pointer ->
                ComWrappersSupport.createCollectionProjection(
                    pointer, shape, borrowed = false, typeHandleFactory = { type },
                    allowEmbedded = WinRTReferenceValueAdapters.supportsEmbeddedMap(shape),
                ) { owner, handle -> wrapMapView(owner, pointer, shape, handle, key, value, null) } ?: emptyMap()
            },
            { source ->
                existingMapReference(source, key, value, iid, mutable = false)?.acquireOwnedPointer()?.asRawAddress()
                    ?: hosts.view(iid).detachCollection(source)
            })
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

        internal val lookup = projectedMapLookup(mapView, keyAdapter, valueAdapter) { key ->
            mapView.lookupElement(key, keyAdapter, valueAdapter)
        }

        override val size: Int get() = mapView.size().toIntChecked("IMapView.Size")

        override val entries: Set<Map.Entry<K, V>>
            get() = WinRTReadOnlyMapEntries(this, { owner, entry ->
                owner.mapView.matchesEntry(entry, owner.keyAdapter, owner.valueAdapter)
            }) { it.entryIterator() }

        override fun containsKey(key: K): Boolean = mapView.containsProjectedKey(key, keyAdapter, mapView::hasKey)

        override fun get(key: K): V? = lookup(key)

        override fun close() {
            mapView.close()
        }
    }

    fun <K, V> createMarshaler(
        value: Map<K, V>?,
        keyAdapter: WinRTReferenceValueAdapter<K>,
        valueAdapter: WinRTReferenceValueAdapter<V>,
        interfaceId: Guid? = null,
    ): WinRTCollectionProjectionMarshaler? {
        if (value == null) return null
        val reference = existingMapReference(value, keyAdapter, valueAdapter, interfaceId, mutable = false)
        return reference?.let(::marshalBorrowedProjectionReference)
            ?: keyAdapter.mapLayouts(valueAdapter).hosts.view(interfaceId).marshalCollection(value)
    }

    fun <K, V> fromManaged(
        value: Map<K, V>?,
        keyAdapter: WinRTReferenceValueAdapter<K>,
        valueAdapter: WinRTReferenceValueAdapter<V>,
        interfaceId: Guid? = null,
    ): RawAddress {
        if (value == null) return RawAddress.Null
        val reference = existingMapReference(value, keyAdapter, valueAdapter, interfaceId, mutable = false)
        return reference?.acquireOwnedPointer()?.asRawAddress()
            ?: keyAdapter.mapLayouts(valueAdapter).hosts.view(interfaceId).detachCollection(value)
    }

    fun <K, V> fromBorrowedAbi(
        pointer: RawAddress,
        keyAdapter: WinRTReferenceValueAdapter<K>,
        valueAdapter: WinRTReferenceValueAdapter<V>,
    ): FromAbiHelper<K, V>? =
        readMapAbi(pointer, keyAdapter, valueAdapter, null, mutable = false, borrowed = true, wrap = ::wrapMapView)

    fun <K, V> fromAbi(
        pointer: RawAddress,
        keyAdapter: WinRTReferenceValueAdapter<K>,
        valueAdapter: WinRTReferenceValueAdapter<V>,
        interfaceId: Guid? = null,
    ): FromAbiHelper<K, V>? =
        readMapAbi(pointer, keyAdapter, valueAdapter, interfaceId, mutable = false, borrowed = false, wrap = ::wrapMapView)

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
        keys: WinRTReferenceValueAdapter<K>,
        values: WinRTReferenceValueAdapter<V>,
        iid: Guid,
        iteration: WinRTMapIteration<K, V>?,
    ): WinRTClosedCollectionReader<Map<K, V>> =
        ownedMapReader(keys, values, mapViewTypeHandle(keys, values, iid), iteration, ::wrapMapView)
}

private fun <K, V> wrapMap(
    owner: ComPtr?,
    pointer: RawAddress,
    shape: ClosedProjectionShape,
    type: WinRTTypeHandle,
    keys: WinRTReferenceValueAdapter<K>,
    values: WinRTReferenceValueAdapter<V>,
    iteration: WinRTMapIteration<K, V>?,
) = WinRTDictionaryProjection.FromAbiHelper(
    if (owner == null) WinRTMapReference.Projected(pointer.asRawComPtr(), shape) else WinRTMapReference.Projected(owner),
    keys, values, type, iteration,
)

@InternalWinRTApi
object WinRTDictionaryProjection {
    fun <K, V> referenceAdapter(
        name: String,
        key: WinRTReferenceValueAdapter<K>,
        value: WinRTReferenceValueAdapter<V>,
    ): WinRTReferenceValueAdapter<MutableMap<K, V>> {
        val signature = WinRTCollectionInterfaceIds.mapSignature(key.typeSignature, value.typeSignature)
        val iid = ParameterizedInterfaceId.createFromSignature(signature)
        val type = mapTypeHandle(key, value, iid)
        val hosts by lazy { key.mapLayouts(value).hosts }
        val shape = ClosedProjectionShape(iid, key.projectionMapping, value.projectionMapping)
        return OwnedInterfaceAdapter(name, signature, type, shape,
            { pointer ->
                ComWrappersSupport.createCollectionProjection(
                    pointer, shape, borrowed = false, typeHandleFactory = { type },
                    allowEmbedded = WinRTReferenceValueAdapters.supportsEmbeddedMap(shape),
                ) { owner, handle -> wrapMap(owner, pointer, shape, handle, key, value, null) } ?: linkedMapOf()
            },
            { source ->
                existingMapReference(source, key, value, iid, mutable = true)?.acquireOwnedPointer()?.asRawAddress()
                    ?: hosts.map(iid).detachCollection(source)
            })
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

        internal val lookup = projectedMapLookup(map, keyAdapter, valueAdapter) { key ->
            map.lookupElement(key, keyAdapter, valueAdapter)
        }

        override val size: Int get() = map.size().toIntChecked("IMap.Size")

        override val entries: MutableSet<MutableMap.MutableEntry<K, V>>
            get() = WinRTMutableMapEntries(this, { owner, entry, remove ->
                owner.map.matchesEntry(entry, owner.keyAdapter, owner.valueAdapter, remove)
            }) { it.entryIterator() }

        override fun containsKey(key: K): Boolean = map.containsProjectedKey(key, keyAdapter, map::hasKey)

        override fun put(key: K, value: V): V? {
            val previous = map.lookupElement(key, keyAdapter, valueAdapter, preflight = true)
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
    ): List<WinRTInspectableInterfaceDefinition> =
        keyAdapter.mapLayouts(valueAdapter).hosts.map(interfaceId).interfaceDefinitions

    fun <K, V> createMarshaler(
        value: MutableMap<K, V>?,
        keyAdapter: WinRTReferenceValueAdapter<K>,
        valueAdapter: WinRTReferenceValueAdapter<V>,
        interfaceId: Guid? = null,
    ): WinRTCollectionProjectionMarshaler? {
        if (value == null) return null
        val reference = existingMapReference(value, keyAdapter, valueAdapter, interfaceId, mutable = true)
        return reference?.let(::marshalBorrowedProjectionReference)
            ?: keyAdapter.mapLayouts(valueAdapter).hosts.map(interfaceId).marshalCollection(value)
    }

    fun <K, V> fromManaged(
        value: MutableMap<K, V>?,
        keyAdapter: WinRTReferenceValueAdapter<K>,
        valueAdapter: WinRTReferenceValueAdapter<V>,
        interfaceId: Guid? = null,
    ): RawAddress {
        if (value == null) return RawAddress.Null
        val reference = existingMapReference(value, keyAdapter, valueAdapter, interfaceId, mutable = true)
        return reference?.acquireOwnedPointer()?.asRawAddress()
            ?: keyAdapter.mapLayouts(valueAdapter).hosts.map(interfaceId).detachCollection(value)
    }

    fun <K, V> fromBorrowedAbi(
        pointer: RawAddress,
        keyAdapter: WinRTReferenceValueAdapter<K>,
        valueAdapter: WinRTReferenceValueAdapter<V>,
    ): FromAbiHelper<K, V>? =
        readMapAbi(pointer, keyAdapter, valueAdapter, null, mutable = true, borrowed = true, wrap = ::wrapMap)

    fun <K, V> fromAbi(
        pointer: RawAddress,
        keyAdapter: WinRTReferenceValueAdapter<K>,
        valueAdapter: WinRTReferenceValueAdapter<V>,
        interfaceId: Guid? = null,
    ): FromAbiHelper<K, V>? =
        readMapAbi(pointer, keyAdapter, valueAdapter, interfaceId, mutable = true, borrowed = false, wrap = ::wrapMap)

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
        keys: WinRTReferenceValueAdapter<K>,
        values: WinRTReferenceValueAdapter<V>,
        iid: Guid,
        iteration: WinRTMapIteration<K, V>?,
    ): WinRTClosedCollectionReader<MutableMap<K, V>> =
        ownedMapReader(keys, values, mapTypeHandle(keys, values, iid), iteration, ::wrapMap)
}

private fun iterableTypeHandle(
    adapter: WinRTReferenceValueAdapter<*>,
    interfaceId: Guid = WinRTCollectionInterfaceIds.iterable(adapter.typeSignature),
): WinRTTypeHandle =
    WinRTTypeHandle("kotlin.collections.Iterable<${adapter.projectedTypeName}>", interfaceId)

private fun iteratorTypeHandle(
    adapter: WinRTReferenceValueAdapter<*>,
    interfaceId: Guid = WinRTCollectionInterfaceIds.iterator(adapter.typeSignature),
): WinRTTypeHandle = WinRTTypeHandle("kotlin.collections.Iterator<${adapter.projectedTypeName}>", interfaceId)

private fun vectorViewTypeHandle(
    adapter: WinRTReferenceValueAdapter<*>,
    interfaceId: Guid = WinRTCollectionInterfaceIds.vectorView(adapter.typeSignature),
): WinRTTypeHandle = WinRTTypeHandle("kotlin.collections.List<${adapter.projectedTypeName}>", interfaceId)

// A projected object may already supply the requested interface. Plain Kotlin maps
// need neither a type display name nor a second computation of the closed IID.
private fun <K, V> existingMapReference(
    value: Map<K, V>,
    keys: WinRTReferenceValueAdapter<K>,
    values: WinRTReferenceValueAdapter<V>,
    interfaceId: Guid?,
    mutable: Boolean,
): ComObjectReference? {
    if (value !is IWinRTObject && value !is ComObjectReference) return null
    val type = if (interfaceId == null) keys.mapType(values, mutable) else null
    val iid = interfaceId ?: checkNotNull(type).interfaceId
    val known = if (mutable) (value as? WinRTDictionaryProjection.FromAbiHelper<*, *>)?.nativeObject
        else (value as? WinRTReadOnlyDictionaryProjection.FromAbiHelper<*, *>)?.nativeObject
    if (known != null && known.interfaceId == iid) return known
    return WinRTBorrowedReferenceSupport.tryGetReference(value, iid) {
        type ?: if (mutable) mapTypeHandle(keys, values, iid) else mapViewTypeHandle(keys, values, iid)
    }
}

private fun <K, V> mapViewTypeHandle(
    keyAdapter: WinRTReferenceValueAdapter<K>,
    valueAdapter: WinRTReferenceValueAdapter<V>,
    interfaceId: Guid = WinRTCollectionInterfaceIds.mapView(keyAdapter.typeSignature, valueAdapter.typeSignature),
): WinRTTypeHandle =
    WinRTTypeHandle(
        "kotlin.collections.Map<${keyAdapter.projectedTypeName}, ${valueAdapter.projectedTypeName}>",
        interfaceId,
    )

private fun <K, V> mapTypeHandle(
    keyAdapter: WinRTReferenceValueAdapter<K>,
    valueAdapter: WinRTReferenceValueAdapter<V>,
    interfaceId: Guid = WinRTCollectionInterfaceIds.map(keyAdapter.typeSignature, valueAdapter.typeSignature),
): WinRTTypeHandle =
    WinRTTypeHandle(
        "kotlin.collections.MutableMap<${keyAdapter.projectedTypeName}, ${valueAdapter.projectedTypeName}>",
        interfaceId,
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

@InternalWinRTApi
fun <K, V> winRTKeyValuePairAdapter(
    keyAdapter: WinRTReferenceValueAdapter<K>,
    valueAdapter: WinRTReferenceValueAdapter<V>,
): WinRTReferenceValueAdapter<Map.Entry<K, V>> {
    val signature = WinRTCollectionInterfaceIds.keyValuePairSignature(keyAdapter.typeSignature, valueAdapter.typeSignature)
    val layout by lazy {
        val id = ParameterizedInterfaceId.createFromSignature(signature)
        @Suppress("UNCHECKED_CAST")
        val pair = WinRTInspectableInterfaceDefinition(
            id,
            methods = listOf(
                managedCollectionMethod(ComMethodSignatures.HResult_Ptr) { target, out, _, _, _, _, _ ->
                    keyAdapter.writeElement((target as Map.Entry<K, V>).key, RawAddress(out))
                    KnownHResults.S_OK.value
                },
                managedCollectionMethod(ComMethodSignatures.HResult_Ptr) { target, out, _, _, _, _, _ ->
                    valueAdapter.writeElement((target as Map.Entry<K, V>).value, RawAddress(out))
                    KnownHResults.S_OK.value
                },
            ),
        )
        WinRTCcwDefinition(listOf(pair), id)
    }
    return object : WinRTReferenceValueAdapter<Map.Entry<K, V>>(
        projectedTypeName = "kotlin.collections.Map.Entry<${keyAdapter.projectedTypeName}, ${valueAdapter.projectedTypeName}>",
        typeSignature = signature,
        projector = { reference ->
            reference?.comPtr?.withCallPointer { pair -> readPair(pair.asRawAddress(), keyAdapter, valueAdapter) }
                ?: ProjectionEntrySnapshot(keyAdapter.defaultValue(), valueAdapter.defaultValue())
        },
        marshaller = { entry ->
            winRTAdoptProjectedInterfaceReference(layout.detachCollection(entry), layout.defaultInterfaceId)
        },
    ) {
        override fun detachOutputAbi(value: Map.Entry<K, V>): RawAddress = layout.detachCollection(value)

        override fun createOutputMarshaler(value: Map.Entry<K, V>): WinRTObjectMarshaler {
            val owned = detachOutputAbi(value)
            return ComWrappersSupport.withProjectionFailureCleanup(owned) { WinRTObjectMarshaler(owned) }
        }

        override val projectionMapping: Any = EntryProjectionMapping(keyAdapter.projectionMapping, valueAdapter.projectionMapping)

        // A collection already returns the typed IKeyValuePair pointer. Both getters
        // complete before the caller releases it, including on a projection failure.
        override fun projectAbi(pointer: RawAddress): Map.Entry<K, V> =
            readPair(pointer, keyAdapter, valueAdapter)

        override fun defaultValue(): Map.Entry<K, V> =
            ProjectionEntrySnapshot(keyAdapter.defaultValue(), valueAdapter.defaultValue())
    }
}

internal fun createCollectionHost(managedValue: Any, layout: WinRTCcwDefinition): WinRTInspectableComObject {
    val definition = InteropRuntimeHooks.augmentFixedInterfaceDefinition(layout)
    return WinRTInspectableComObject(
        interfaceDefinitions = definition.interfaceDefinitions,
        hiddenInterfaceDefinitions = definition.hiddenInterfaceDefinitions,
        defaultInterfaceId = definition.defaultInterfaceId,
        managedValue = managedValue,
        shapeCacheKey = definition,
    )
}

// C++/WinRT collection vtables receive the operands in their closed ABI types.
// Choose the register entry when the method is prepared. By-value structs use the
// platform callback's borrowed struct storage, and tracing keeps the host's diagnostic path.
internal fun managedCollectionMethod(signature: ComMethodSignature, callback: ManagedComRawWordCallback): WinRTInspectableMethodDefinition =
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

internal fun managedIterableInterfaceDefinition(
    elementAdapter: WinRTReferenceValueAdapter<*>,
    iteratorFactory: (Any?) -> Iterator<*>,
): WinRTInspectableInterfaceDefinition =
    WinRTInspectableInterfaceDefinition(
        interfaceId = elementAdapter.collections.iterableType.interfaceId,
        methods = listOf(
            managedCollectionMethod(ComMethodSignatures.HResult_Ptr) { value, resultOutWord, _, _, _, _, _ ->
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

internal class ProjectionEntrySnapshot<K, V>(
    override val key: K,
    override val value: V,
) : Map.Entry<K, V> {
    override fun equals(other: Any?): Boolean = other is Map.Entry<*, *> && key == other.key && value == other.value
    override fun hashCode(): Int = (key?.hashCode() ?: 0) xor (value?.hashCode() ?: 0)
    override fun toString(): String = "$key=$value"
}
