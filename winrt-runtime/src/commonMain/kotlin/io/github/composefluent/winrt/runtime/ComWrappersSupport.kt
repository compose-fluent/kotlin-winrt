@file:OptIn(InternalWinRTApi::class)

package io.github.composefluent.winrt.runtime

import kotlinx.atomicfu.atomic
import kotlin.concurrent.atomics.AtomicInt
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.reflect.KClass

@InternalWinRTApi
data class WinRTCcwDefinition(
    val interfaceDefinitions: List<WinRTInspectableInterfaceDefinition>,
    val defaultInterfaceId: Guid,
    val runtimeClassName: String? = null,
    val hiddenInterfaceDefinitions: List<WinRTInspectableInterfaceDefinition> = emptyList(),
    val queryInterfaceFallback: ((Any, Guid) -> RawAddress?)? = null,
) {
    /**
     * Shape storage for callers that retain this immutable definition.  The value is deliberately
     * kept outside the data-class constructor so it cannot affect definition equality or retain a
     * managed value.  [WinRTInspectableComObject] fills it once and then bypasses the global weak
     * identity map for every host created from the same definition.
     */
    @OptIn(ExperimentalAtomicApi::class)
    internal val preparedShape = AtomicReference<Any?>(null)

    // CsWinRT 3 WindowsRuntimeMarshallingInfo owns its cached vtable metadata. Keep
    // augmentation on this definition too, so no global cache can root the owner.
    @kotlin.concurrent.Volatile
    internal var preparedAugmentation: InteropRuntimeHooks.CachedAugmentedDefinition? = null

    // Registration resolution sets this on a shared interface layout.
    // Value-specific factory and boxing definitions keep their own host.
    @kotlin.concurrent.Volatile
    internal var hasSharedInterfaceLayout: Boolean = false
    @kotlin.concurrent.Volatile
    internal var preparedCompactOwner: Any? = null

    internal val supportsWeakManagedValue: Boolean =
        queryInterfaceFallback == null &&
            interfaceDefinitions.all { definition ->
                definition.methods.all(WinRTInspectableMethodDefinition::readsHostManagedValue)
            } &&
            hiddenInterfaceDefinitions.all { definition ->
                definition.methods.all(WinRTInspectableMethodDefinition::readsHostManagedValue)
            }
}

internal fun augmentCcwDefinition(definition: WinRTCcwDefinition): WinRTCcwDefinition =
    InteropRuntimeHooks.augmentInspectableDefinition(
        XamlSystemProjectionRuntimeHooks.augmentInspectableDefinition(definition),
    )

internal fun mergeCcwDefinitions(definitions: List<WinRTCcwDefinition>): WinRTCcwDefinition {
    require(definitions.isNotEmpty()) { "At least one CCW definition is required." }
    if (definitions.size == 1) {
        return definitions.single()
    }
    val visibleInterfaces = definitions
        .flatMap(WinRTCcwDefinition::interfaceDefinitions)
        .distinctBy(WinRTInspectableInterfaceDefinition::interfaceId)
    val visibleInterfaceIds = visibleInterfaces.mapTo(mutableSetOf()) { definition -> definition.interfaceId }
    val hiddenInterfaces = definitions
        .flatMap(WinRTCcwDefinition::hiddenInterfaceDefinitions)
        .filterNot { definition -> definition.interfaceId in visibleInterfaceIds }
        .distinctBy(WinRTInspectableInterfaceDefinition::interfaceId)
    val fallbacks = definitions.mapNotNull(WinRTCcwDefinition::queryInterfaceFallback)
    return WinRTCcwDefinition(
        interfaceDefinitions = visibleInterfaces,
        defaultInterfaceId = definitions.first().defaultInterfaceId,
        runtimeClassName = definitions.firstNotNullOfOrNull(WinRTCcwDefinition::runtimeClassName),
        hiddenInterfaceDefinitions = hiddenInterfaces,
        queryInterfaceFallback = fallbacks.takeIf(List<*>::isNotEmpty)?.let {
            { value, interfaceId ->
                fallbacks.firstNotNullOfOrNull { fallback -> fallback(value, interfaceId) }
            }
        },
    )
}

@InternalWinRTApi
class SingleInterfaceOptimizedObject(
    primaryTypeHandle: WinRTTypeHandle,
    nativeObject: ComObjectReference,
) : WinRTObjectBase<ComObjectReference>(nativeObject, primaryTypeHandle) {
    override val hasUnwrappableNativeObject: Boolean
        get() = false
}

@InternalWinRTApi
object ComWrappersSupport {
    @OptIn(ExperimentalAtomicApi::class)
    private val ccwHostCacheGeneration = AtomicInt(0)
    private val ccwSlowStateCreationLock = PlatformLock()
    private val rcwPublicationLock = PlatformLock()
    private val ccwHostCache =
        WeakKeyStateMap<Any, CachedCcwHosts> { cachedHosts ->
            cachedHosts.releaseCacheRoots()
        }.also { it.enableGcReclamation() }
    private val rcwCache = RcwIdentityCache()
    @kotlin.concurrent.Volatile
    internal var weakHintEpoch = Any()
        private set
    // Set before any potentially-managed pointer enters rcwCache so compact unwrapping
    // can skip table probes in the common case where no CCW was explicitly wrapped.
    @kotlin.concurrent.Volatile
    private var hasWrappedManagedProjection = false
    // Explicit registrations can associate a plain managed object with a COM
    // identity. Match CsWinRT's reference-owning registration lifetime without
    // putting implicitly unboxed (possibly interned) scalar values in this table.
    private val registeredRcwReferences = WeakKeyStateMap<Any, ComObjectReference> { it.close() }
    // CLR's native wrapper owns a registered composition. A weak owner proves
    // its aliases are live without rooting the owner or its managed outer.
    @OptIn(ExperimentalAtomicApi::class)
    private val registeredComposableReferences =
        WeakKeyStateMap<Any, AtomicReference<PlatformManagedWeakReference<WinRTComposableObjectReference>>>()
    private val closedInterfaceRcwCache = ClosedInterfaceRcwIdentityCache()

    init {
        ensureInspectableProjectionInteropRegistered()
    }

    fun registerTypedRcwFactory(
        typeHandle: WinRTTypeHandle,
        factory: (IInspectableReference) -> Any,
    ): Boolean = RcwProjectionFactoryRegistry.registerTypedRcwFactory(typeHandle, factory)

    fun registerRuntimeClassFactory(
        runtimeClassName: String,
        factory: (IInspectableReference) -> Any,
    ): Boolean = RcwProjectionFactoryRegistry.registerRuntimeClassFactory(runtimeClassName, factory)

    /** Generated sealed classes can take their owned default interface and publish identity once. */
    fun registerSealedRuntimeClassFactory(
        type: WinRTTypeHandle,
        marshalingType: WinRTObjectReferenceMarshalingType,
        construct: (IInspectableReference, Boolean) -> IWinRTObject,
    ): Boolean = registerSealedRuntimeClassFactory(type, marshalingType, null, construct)

    @InternalWinRTApi
    fun registerSealedRuntimeClassFactory(
        type: WinRTTypeHandle,
        marshalingType: WinRTObjectReferenceMarshalingType,
        fused: FusedRuntimeClassConstructor?,
        construct: (IInspectableReference, Boolean) -> IWinRTObject,
    ): Boolean = registerRuntimeClassFactory(type.projectedTypeName, GeneratedSealedRuntimeClassFactory(type, marshalingType, fused, construct))

    fun registerInterfaceProjectionFactory(
        typeHandle: WinRTTypeHandle,
        factory: (IUnknownReference) -> Any,
    ): Boolean = RcwProjectionFactoryRegistry.registerInterfaceProjectionFactory(typeHandle, factory)

    fun registerInterfaceProjectionFactory(
        projectedTypeName: String,
        factory: (IUnknownReference) -> Any,
    ): Boolean = RcwProjectionFactoryRegistry.registerInterfaceProjectionFactory(projectedTypeName, factory)

    @WinRTProjectionLookup
    fun wrapGeneratedInterfaceProjection(
        typeHandle: WinRTTypeHandle,
        instance: IUnknownReference,
    ): Any =
        RcwProjectionFactoryRegistry.resolveInterfaceProjectionFactory(typeHandle, typeHandle.projectedTypeName)
            ?.invoke(instance)
            ?: throw WinRTUnsupportedOperationException(
                "Generated interface projection factory for '${typeHandle.projectedTypeName}' is not registered.",
                KnownHResults.E_NOINTERFACE,
            )

    @WinRTProjectionLookup
    fun wrapGeneratedInterfaceProjection(
        projectedTypeName: String,
        instance: IUnknownReference,
    ): Any =
        RcwProjectionFactoryRegistry.resolveInterfaceProjectionFactory(null, projectedTypeName)
            ?.invoke(instance)
            ?: throw WinRTUnsupportedOperationException(
                "Generated interface projection factory for '$projectedTypeName' is not registered.",
                KnownHResults.E_NOINTERFACE,
            )

    fun registerAuthoringActivationFactory(
        runtimeClassName: String,
        factory: () -> ComObjectReference,
    ): Boolean = AuthoringActivationFactoryRegistry.registerFactory(runtimeClassName, factory)

    fun tryGetAuthoringActivationFactory(
        runtimeClassName: String,
        interfaceId: Guid,
    ): ActivationResult = AuthoringActivationFactoryRegistry.tryGetFactory(runtimeClassName, interfaceId)

    fun registerAuthoringActivationFactoryFallback(
        lookup: (runtimeClassName: String, interfaceId: Guid) -> ActivationResult,
    ) {
        AuthoringActivationFactoryRegistry.registerFallback(lookup)
    }

    fun tryGetAuthoringActivationFactoryFallback(
        runtimeClassName: String,
        interfaceId: Guid,
    ): ActivationResult = AuthoringActivationFactoryRegistry.tryGetFallback(runtimeClassName, interfaceId)

    fun clearAuthoringActivationFactoryFallbacksForTests() {
        AuthoringActivationFactoryRegistry.clearFallbacksForTests()
    }

    fun registerHelperType(
        projectedType: WinRTTypeHandle,
        helperType: WinRTTypeHandle,
    ): Boolean = RcwProjectionFactoryRegistry.registerHelperType(projectedType, helperType)

    fun registerCcwFactory(
        implementationType: KClass<*>,
        factory: (Any) -> WinRTCcwDefinition,
    ): Boolean = CcwFactoryRegistry.registerFactory(implementationType, factory)

    /**
     * Registers an immutable, value-independent CCW definition for an implementation type.
     * Generated projected-interface support uses this path so object construction does not
     * invoke a factory or allocate a definition list for every managed instance.
     */
    fun registerStaticCcwDefinition(
        implementationType: KClass<*>,
        definition: WinRTCcwDefinition,
    ): Boolean = CcwFactoryRegistry.registerStaticDefinition(implementationType, definition)

    fun registerAuthoringTypeDetailsFactory(
        implementationType: KClass<*>,
        factory: (Any) -> WinRTCcwDefinition,
    ): Boolean = registerCcwFactory(implementationType, factory)

    fun registerProjectionType(
        type: KClass<*>,
        runtimeClassName: String? = null,
    ) {
        TypeNameSupport.registerProjectionType(type, runtimeClassName)
    }

    fun registerProjectionAssembly(
        vararg projectionTypes: KClass<*>,
    ) {
        TypeNameSupport.registerProjectionAssembly(*projectionTypes)
    }

    fun registerProjectionTypeBaseTypeMapping(
        typeNameToBaseTypeNameMapping: Map<String, String>,
    ) {
        TypeNameSupport.registerProjectionTypeBaseTypeMapping(typeNameToBaseTypeNameMapping)
    }

    fun registerTypeRuntimeClassNameLookup(
        lookup: (KClass<*>) -> String?,
    ) {
        RuntimeTypeLookupRegistry.registerRuntimeClassNameLookup(lookup)
    }

    fun registerAuthoringMetadataTypeLookup(
        lookup: (String) -> String?,
    ) {
        RuntimeTypeLookupRegistry.registerAuthoringMetadataTypeLookup(lookup)
    }

    fun registerAuthoringMetadataTypeMappings(
        mappings: Map<String, String>,
    ) {
        RuntimeTypeLookupRegistry.registerAuthoringMetadataTypeMappings(mappings)
    }

    fun getAuthoringMetadataTypeName(projectedTypeName: String): String? =
        RuntimeTypeLookupRegistry.getAuthoringMetadataTypeName(projectedTypeName)

    fun getInspectableInfo(pointer: RawAddress): WinRTInspectableInfo? =
        WinRTInspectableComObject.findInspectableInfo(pointer)?.let {
            WinRTInspectableInfo(it.runtimeClassName, it.interfaceIds)
        }

    internal fun clearRuntimeCache() {
        rcwCache.clear()
        weakHintEpoch = Any()
        hasWrappedManagedProjection = false
        closedInterfaceRcwCache.clear()
    }

    /**
     * The Kotlin object that already stands for the COM object behind [pointer], if it is a
     * [expectedType]: a wrapper registered for it, or the managed object of a CCW.
     *
     * [pointer] can be any interface of the object. An object that Kotlin composes over a WinRT
     * base class is registered under the pointers of its creation, but native code hands it back
     * through whatever interface of the inner object a member returns; only its `IUnknown`, which
     * is the CCW of the Kotlin object, is the same. CsWinRT queries `IUnknown` before
     * `FindObject` for that reason (`MarshalInspectable<T>.FromAbi`), so a miss on the pointer
     * itself is followed by the lookup of the COM identity.
     */
    @WinRTProjectionLookup
    fun <T : Any> findObject(
        pointer: RawAddress,
        expectedType: KClass<T>,
    ): T? = findObjectWithIdentity(pointer, expectedType) { _, _ -> null }

    private inline fun <T : Any> findObjectWithIdentity(
        pointer: RawAddress,
        expectedType: KClass<T>,
        onMiss: (Long, Long) -> T?,
    ): T? {
        val directPointerKey = PlatformAbi.pointerKey(pointer)
        findObjectAt(directPointerKey, pointer, expectedType)?.let { return it }
        val identityKey = rcwCacheKey(pointer)
        if (identityKey != directPointerKey) {
            findObjectAt(identityKey, RawAddress(identityKey), expectedType, directPointerKey)?.let { return it }
        }
        return onMiss(identityKey, directPointerKey)
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T : Any> findObjectAt(
        pointerKey: Long,
        pointer: RawAddress,
        expectedType: KClass<T>,
        alias: Long = pointerKey,
    ): T? {
        findCachedRcw(pointerKey)?.let { cached ->
            if (expectedType.isInstance(cached)) {
                // Only live RCWs participate in alias publication, never CCW managed values.
                if (alias != pointerKey) rcwCache[alias] = cached
                return cached as T
            }
        }
        val managedValue = WinRTInspectableComObject.findManagedValue(pointer) ?: return null
        return if (expectedType.isInstance(managedValue)) managedValue as T else null
    }

    @WinRTProjectionLookup
    inline fun <reified T : Any> findObject(pointer: RawAddress): T? = findObject(pointer, T::class)

    fun tryUnwrapObject(
        value: Any?,
        interfaceType: WinRTTypeHandle? = null,
    ): ComObjectReference? {
        if (value is ComObjectReference && interfaceType != null &&
            interfaceType.interfaceId != value.interfaceId && value !is IWinRTObject
        ) {
            return value.tryQueryInterface(interfaceType.interfaceId)
        }
        return WinRTBorrowedReferenceSupport.tryGetReference(
            value = value,
            interfaceType = interfaceType,
        )?.let(::cloneComReference)
    }

    @WinRTProjectionLookup
    fun createRcwForComObject(
        pointer: RawAddress,
        staticallyDeterminedType: WinRTTypeHandle? = null,
        tryUseCache: Boolean = true,
    ): Any? {
        ensureInspectableProjectionInteropRegistered()
        if (PlatformAbi.isNull(pointer)) {
            return null
        }

        val directPointerKey = PlatformAbi.pointerKey(pointer)
        if (tryUseCache) {
            findCachedRcw(directPointerKey, staticallyDeterminedType)?.let { cached ->
                return cached
            }
        }

        return createUncachedRcw(pointer, staticallyDeterminedType, tryUseCache, directPointerKey)
    }

    @RetainNativeEntry @NoNativeInline
    private fun createUncachedRcw(
        pointer: RawAddress, staticallyDeterminedType: WinRTTypeHandle?, tryUseCache: Boolean, directPointerKey: Long,
    ): Any? {
        val pointerKey = rcwCacheKey(pointer)
        // If QI returned the same address, the direct lookup already checked this key.
        // publishRcw still resolves a competing publication after construction.
        if (tryUseCache && directPointerKey != pointerKey) {
            findCachedRcw(pointerKey, staticallyDeterminedType)?.let { cached ->
                rcwCache[directPointerKey] = cached
                return cached
            }
        }

        val inspected = tryQueryComInterface(pointer, IID.IInspectable)
        if (!PlatformAbi.isNull(inspected)) {
            if (staticallyDeterminedType == null) {
                val entry = withProjectionFailureCleanup(inspected) {
                    if (directPointerKey == pointerKey && inspected.value == pointerKey) {
                        DynamicInspectablePic.lookup(PlatformAbi.readInt64(inspected))
                    } else null
                }
                if (entry != null) projectPrimaryHit(entry, inspected, directPointerKey, tryUseCache)?.let { return it }
                val name = withProjectionFailureCleanup(inspected) { tryReadRuntimeClassName(inspected) }
                return projectOwnedDynamicInspectable(inspected, name, pointerKey, directPointerKey, tryUseCache)
            }
            var typeId: WinRTTypeId<*>? = null
            val name = withProjectionFailureCleanup(inspected) {
                val type = staticallyDeterminedType
                val generation = WinRTTypeRegistry.referenceArgumentGeneration
                val known = WinRTTypeRegistry.findByTypeHandle(type)
                typeId = known
                // An interface with the requested IID is independent of the runtime class.
                if (known != null && !known.isRuntimeClass && !known.isDelegate && known.iid == type.interfaceId) {
                    null
                } else {
                    val actualName = tryReadRuntimeClassName(inspected)
                    // A reentrant getter can register the requested class or change its aliases.
                    if (generation !== WinRTTypeRegistry.referenceArgumentGeneration) {
                        typeId = WinRTTypeRegistry.findByTypeHandle(type)
                    }
                    actualName
                }
            }
            return createOwnedInspectableWrapper(
                inspected, name, pointerKey, directPointerKey, tryUseCache, staticallyDeterminedType, typeId, dynamicFactory = null,
            )
        }
        val type = staticallyDeterminedType ?: return null
        val typed = tryQueryComInterface(pointer, type.interfaceId)
        if (PlatformAbi.isNull(typed)) return null
        return projectOwnedInterface(typed, type, pointerKey, directPointerKey, tryUseCache, inspectable = false)
    }

    /**
     * Projects an ABI-owned inspectable pointer when the projected type is only `System.Object`.
     * The ABI reference is consumed on cache hits and transferred to the resulting inspectable
     * wrapper on the cold path, so object returns do not create a borrowed wrapper followed by a
     * second identity-owning RCW.
     */
    @WinRTProjectionLookup
    fun createRcwForOwnedComObject(
        pointer: RawAddress,
        tryUseCache: Boolean = true,
    ): Any? = projectOwnedInspectable(pointer, tryUseCache, unwrapManaged = false)

    internal fun projectOwnedInspectable(pointer: RawAddress, tryUseCache: Boolean, unwrapManaged: Boolean): Any? =
        projectOwnedInspectable(pointer, tryUseCache, unwrapManaged, probe = true)

    // A caller can explicitly wrap a CCW with unwrapManaged=false. Respect that
    // identity before returning the compact target, even on a later getter.
    internal fun hasPublishedProjection(pointer: RawAddress): Boolean =
        hasWrappedManagedProjection && withProjectionFailureCleanup(pointer) { rcwCache.readEntry(pointer.value) != null }

    @RetainNativeEntry @NoNativeInline
    internal fun projectOwnedInspectableAfterPicMiss(pointer: RawAddress, tryUseCache: Boolean, unwrapManaged: Boolean): Any? =
        projectOwnedInspectable(pointer, tryUseCache, unwrapManaged, probe = false, checkCompactManaged = false)

    private inline fun projectOwnedInspectable(
        pointer: RawAddress, tryUseCache: Boolean, unwrapManaged: Boolean, probe: Boolean,
        checkCompactManaged: Boolean = unwrapManaged,
    ): Any? {
        if (PlatformAbi.isNull(pointer)) return null
        if (checkCompactManaged && !hasWrappedManagedProjection) {
            tryUnwrapOwnedCompactManaged(pointer)?.let { return it }
        }
        val directPointerKey = PlatformAbi.pointerKey(pointer)
        // JVM benefits from the smaller shared lookup on alternating reads.
        val hot = if (inlineManagedProjectionCalls && tryUseCache) {
            // Pending publications are already visible in readEntry. Probe the
            // weak reader once and consult the table only on a miss.
            rcwCache.getHotEntry(directPointerKey)?.getHotValue()
        } else null
        val live = when (hot) {
            is WinRTObjectBase<*> -> hot.isLiveFusedOrMaterialized()
            is ComObjectReference -> !hot.isDisposed
            else -> false
        }
        if (live) {
            winRTReleaseRawPointer(pointer)
            return hot
        }
        return projectOwnedInspectableSlow(pointer, directPointerKey, tryUseCache, unwrapManaged, probe, hot)
    }

    @NoNativeInline
    private fun projectOwnedInspectableSlow(
        pointer: RawAddress, directPointerKey: Long, tryUseCache: Boolean,
        unwrapManaged: Boolean, probe: Boolean, hot: Any?,
    ): Any? {
        val existing = withProjectionFailureCleanup(pointer) {
            val cached = when {
                !tryUseCache -> null
                inlineManagedProjectionCalls -> validateCachedRcw(directPointerKey, hot ?: rcwCache.readEntry(directPointerKey), null)
                else -> findCachedRcw(directPointerKey)
            }
            cached ?: if (unwrapManaged) WinRTInspectableComObject.findManagedValue(pointer) else null
        }
        if (existing != null) {
            winRTReleaseRawPointer(pointer)
            return existing
        }
        return if (probe) projectOwnedInspectableAfterMiss(pointer, directPointerKey, tryUseCache)
        else projectOwnedInspectableAfterMissNoPic(pointer, directPointerKey, tryUseCache)
    }

    // Keep property decoding and canonical identity lookup out of the Native cache-hit GC frame.
    private fun projectOwnedInspectableAfterMiss(pointer: RawAddress, directPointerKey: Long, tryUseCache: Boolean): Any? {
        tryConsumeSystemProperty(pointer) { return it }
        return projectOwnedInspectableAfterMissNoPic(pointer, directPointerKey, tryUseCache)
    }

    private fun projectOwnedInspectableAfterMissNoPic(pointer: RawAddress, directPointerKey: Long, tryUseCache: Boolean): Any? {
        var ownsRawPointer = true
        try {
            // A canonical alias still takes precedence over any factory for the runtime class.
            ensureInspectableProjectionInteropRegistered()
            val entry = DynamicInspectablePic.lookup(PlatformAbi.readInt64(pointer))
            var pointerKey = directPointerKey
            val runtimeClassName = if (entry != null) {
                pointerKey = queryComIdentityKey(pointer)
                if (pointerKey == directPointerKey && entry.generation === DynamicInspectablePic.generation) {
                    ownsRawPointer = false
                    projectPrimaryHit(entry, pointer, directPointerKey, tryUseCache)?.let { return it }
                    ownsRawPointer = true
                } else if (tryUseCache) findCachedRcw(pointerKey)?.let { cached ->
                    rcwCache[directPointerKey] = cached
                    return cached
                }
                tryReadRuntimeClassName(pointer)
            } else readInspectableClassNameAfterIdentity(pointer) { canonical ->
                pointerKey = canonical
                if (tryUseCache) findCachedRcw(canonical)?.let { cached ->
                    rcwCache[directPointerKey] = cached
                    return cached
                }
            }
            ownsRawPointer = false
            return projectOwnedDynamicInspectable(pointer, runtimeClassName, pointerKey, directPointerKey, tryUseCache)
        } finally {
            if (ownsRawPointer) winRTReleaseRawPointer(pointer)
        }
    }

    // A null result alone returns ownership to the name-based path.
    private fun projectPrimaryHit(
        entry: DynamicVtablePicEntry, pointer: RawAddress, directKey: Long, tryUseCache: Boolean,
    ): Any? {
        val plan = entry.plan
        plan.valuePlan?.let { return it.projectOwnedDirectPrimaryOrReturnOnMiss(pointer) }
        val factory = plan.factory
        if (factory is GeneratedSealedRuntimeClassFactory && entry.defaultIsPrimary) {
            return constructSealedRcw(factory, pointer, pointer.value, directKey, tryUseCache, null)
        }
        // The ordinary wrapper owns the inspectable and releases it after secondary QI.
        return createOwnedInspectableWrapper(
            pointer, null, pointer.value, directKey, tryUseCache, null, null, factory,
        )
    }

    // Both a successful borrowed QI and a transferred ABI result own one IInspectable.
    // Keep the wrapper and static interface paths out of Native's value projection frame.
    @RetainNativeEntry @NoNativeInline
    private fun projectOwnedDynamicInspectable(
        pointer: RawAddress,
        runtimeClassName: String?,
        pointerKey: Long,
        directPointerKey: Long,
        tryUseCache: Boolean,
    ): Any {
        val plan = withProjectionFailureCleanup(pointer) {
            val generation = DynamicInspectablePic.generation
            val resolved = RcwProjectionFactoryRegistry.resolveDynamicProjectionPlan(runtimeClassName)
            if (resolved != null && pointerKey == directPointerKey && pointerKey == pointer.value) {
                DynamicInspectablePic.learn(pointer, generation, resolved)
            }
            resolved
        }
        // The plan selects either a factory or a value reader. Only a miss returns ownership.
        if (plan?.valuePlan != null) {
            projectDynamicValue(pointer, pointerKey, plan.valuePlan)?.let { return it }
        }
        return createOwnedInspectableWrapper(
            pointer, runtimeClassName, pointerKey, directPointerKey, tryUseCache,
            staticType = null, typeId = null, dynamicFactory = plan?.factory,
        )
    }

    // Boxed values reaching this point missed the primary interface cache.
    @RetainNativeEntry @NoNativeInline
    private fun projectDynamicValue(
        pointer: RawAddress, pointerKey: Long, plan: WinRTValueBoxing.RuntimeClassProjectionPlan,
    ): Any? {
        withProjectionFailureCleanup(pointer) { learnPropertyTable(pointer, pointerKey, plan.referenceCode) }
        return plan.projectOwnedOrReturnOnMiss(pointer)
    }

    // Keep the original input's direct and canonical keys across interface tear-offs.
    @RetainNativeEntry @NoNativeInline
    private fun createOwnedInspectableWrapper(
        pointer: RawAddress,
        runtimeClassName: String?,
        pointerKey: Long,
        directPointerKey: Long,
        tryUseCache: Boolean,
        staticType: WinRTTypeHandle?,
        typeId: WinRTTypeId<*>?,
        dynamicFactory: ((IInspectableReference) -> Any)?,
    ): Any {
        var ownsRawPointer = true
        val factory: ((IInspectableReference) -> Any)?
        try {
            factory = if (staticType == null) {
                dynamicFactory
            } else {
                RcwProjectionFactoryRegistry.resolveRuntimeClassFactory(staticType, runtimeClassName, typeId)
            }
            // A static fallback's marshaling metadata need not describe the actual class.
            if (factory is GeneratedSealedRuntimeClassFactory &&
                (staticType == null || factory.type.projectedTypeName == runtimeClassName)
            ) {
                return createGeneratedSealedRcw(factory, pointer, pointerKey, directPointerKey, tryUseCache, staticType)
            }
            if (factory == null && staticType != null) {
                val typed = queryOwnedInterface(pointer, staticType.interfaceId)
                ownsRawPointer = false
                withProjectionFailureCleanup(typed) { disposeComAbi(pointer) }
                return projectOwnedInterface(typed, staticType, pointerKey, directPointerKey, tryUseCache, inspectable = true)
            }
            ownsRawPointer = false
        } finally {
            if (ownsRawPointer) disposeComAbi(pointer)
        }

        val inspectable = if (tryUseCache && useTableOwnedDelegateResults) {
            InspectableReference(pointer.asRawComPtr(), IID.IInspectable, WinRTObjectReferenceMarshalingType.Unknown, unpublished = true)
        } else adoptInspectable(pointer)
        if (factory != null && factory !is ClosedPairFactory) {
            // Once construction succeeds the factory owns the reference, even if publication
            // reenters or the factory retained it separately from its returned object.
            val rcw = withProjectionFailureCleanup(inspectable) { factory(inspectable) }
            return publishFactoryResult(rcw, inspectable, pointerKey, directPointerKey, staticType, tryUseCache)
        }
        val value = if (factory is ClosedPairFactory) null else withProjectionFailureCleanup(inspectable) {
            tryProjectInspectableValue(inspectable, runtimeClassName, runtimeClassProjectionAttempted = true)
        }
        if (value != null) {
            inspectable.close()
            return value
        }
        return if (tryUseCache) withProjectionFailureCleanup(inspectable) {
            publishCacheableRcw(inspectable, pointerKey, directPointerKey, incoming = inspectable, discardLoser = true)
        } else inspectable
    }

    @RetainNativeEntry @NoNativeInline
    private fun projectOwnedInterface(
        pointer: RawAddress,
        type: WinRTTypeHandle,
        pointerKey: Long,
        directPointerKey: Long,
        tryUseCache: Boolean,
        inspectable: Boolean,
    ): Any {
        val factory = withProjectionFailureCleanup(pointer) {
            RcwProjectionFactoryRegistry.resolveInterfaceProjectionFactory(type, type.projectedTypeName)
        }
        val reference = if (tryUseCache && useTableOwnedDelegateResults &&
            (factory != null || !inspectable || ComReferenceWrapperSupport.kindForInterfaceId(type.interfaceId) == ComReferenceWrapperKind.Unknown)
        ) {
            IUnknownReference(pointer.asRawComPtr(), type.interfaceId, unpublished = true)
        } else createReferenceForOwnedInterfaceResult(pointer, type.interfaceId) { owner ->
            if (factory != null || !inspectable) IUnknownReference(owner)
            else ComReferenceWrapperSupport.wrap(ComReferenceWrapperSupport.kindForInterfaceId(type.interfaceId), owner)
        }
        val rcw = withProjectionFailureCleanup(reference) {
            if (factory != null) factory(reference as IUnknownReference)
            else SingleInterfaceOptimizedObject(primaryTypeHandle = type, nativeObject = reference)
        }
        return publishFactoryResult(rcw, reference, pointerKey, directPointerKey, type, tryUseCache, discardLoser = factory == null)
    }

    private fun publishFactoryResult(
        rcw: Any, reference: ComObjectReference, key: Long, directKey: Long, type: WinRTTypeHandle?,
        tryUseCache: Boolean, discardLoser: Boolean = false,
    ): Any {
        try {
            if (!tryUseCache || !canCacheRcwIdentity(rcw)) return rcw
            return publishCacheableRcw(rcw, key, directKey, type, incoming = reference, discardLoser = discardLoser)
        } finally {
            // A custom factory can retain its input even when returning an unrelated value.
            reference.persistUnpublishedEmbeddedRegistration()
        }
    }

    /**
     * Projects an ABI-owned COM pointer and transfers that ownership to the resulting RCW.
     * A cache hit consumes the duplicate ABI reference without constructing another [ComPtr].
     */
    @WinRTProjectionLookup
    fun <T : Any> createRcwForOwnedComObject(
        pointer: RawAddress,
        staticallyDeterminedType: WinRTTypeHandle,
        factory: (IUnknownReference, WinRTTypeHandle) -> T,
    ): T? = createRcwForOwnedReference(pointer, staticallyDeterminedType) { owner ->
        factory(IUnknownReference(owner), staticallyDeterminedType)
    }

    @WinRTProjectionLookup
    internal fun <T : Any> createRcwForOwnedRuntimeClass(
        pointer: RawAddress,
        staticallyDeterminedType: WinRTTypeHandle,
        projectedClass: KClass<T>,
        factory: (IUnknownReference, WinRTTypeHandle) -> T,
    ): T? = createRcwForOwnedReference(pointer, staticallyDeterminedType, projectedClass) { owner ->
        factory(IUnknownReference(owner), staticallyDeterminedType)
    }

    /**
     * Owned-ABI entry for generated projections that are also their object reference.
     * The owner is established before the factory runs, so a failed allocation or constructor
     * uses the same dispose-once cleanup as [createRcwForOwnedComObject].
     */
    @WinRTProjectionLookup
    fun <T : Any> createRcwForOwnedObjectReference(
        pointer: RawAddress,
        staticallyDeterminedType: WinRTTypeHandle,
        factory: (WinRTObjectReferenceOwner, WinRTTypeHandle) -> T,
    ): T? = createRcwForOwnedReference(pointer, staticallyDeterminedType) { owner ->
        factory(owner, staticallyDeterminedType)
    }

    /** Generated fixed-signature delegates keep their native registration from construction through final release. */
    @Suppress("UNCHECKED_CAST")
    @WinRTProjectionLookup
    fun <T : Any> createRcwForOwnedGeneratedDelegate(
        pointer: RawAddress,
        staticallyDeterminedType: WinRTTypeHandle,
        factory: (WinRTObjectReferenceOwner?) -> WinRTGeneratedDelegateReference,
    ): T? = findOrCreateOwnedReference(pointer, staticallyDeterminedType) { key, directKey, policy ->
        val candidate = constructGeneratedDelegate(pointer.asRawComPtr(), staticallyDeterminedType.interfaceId, policy, factory)
        withProjectionFailureCleanup(candidate) {
            publishCacheableRcw(candidate, key, directKey, staticallyDeterminedType) as T
        }
    }

    /**
     * The generated factory hands its freshly constructed wrapper exclusively to this call.
     * For an agile canonical result, the same weak entry that records its Kotlin identity
     * can also own the incoming COM reference until explicit close, eviction, ComPtr export or collection.
     */
    @Suppress("UNCHECKED_CAST")
    @WinRTProjectionLookup
    fun <T : Any> createRcwForOwnedDelegateResult(
        pointer: RawAddress,
        staticallyDeterminedType: WinRTTypeHandle,
        factory: (WinRTObjectReferenceOwner?) -> WinRTGeneratedDelegateReference,
    ): T? {
        if (pointer == RawAddress.Null) return null
        val value = ownedHotCandidate(pointer)
            ?: return createDelegateAfterDirectMiss(pointer, staticallyDeterminedType, factory)
        val cached = withProjectionFailureCleanup(pointer) {
            if (value is WinRTGeneratedDelegateReference && !value.isDisposed) {
                val primary = value.primaryTypeHandle
                if (primary === staticallyDeterminedType) value
                else validateDelegateHotCandidate(pointer.value, value, staticallyDeterminedType, primary)
            } else validateDelegateHotCandidate(pointer.value, value, staticallyDeterminedType, null)
        } ?: return createDelegateAfterDirectMiss(pointer, staticallyDeterminedType, factory)
        winRTReleaseRawPointer(pointer)
        return cached as T
    }

    @RetainNativeEntry @NoNativeInline
    private fun validateDelegateHotCandidate(key: Long, value: Any, type: WinRTTypeHandle, primary: WinRTTypeHandle?): Any? =
        if (primary == null) validatePresentTypedRcw(key, value, type, null)
        else if (matchesProjection(value as WinRTGeneratedDelegateReference, primary, type)) value else null

    @Suppress("UNCHECKED_CAST")
    private fun <T : Any> createDelegateAfterDirectMiss(
        pointer: RawAddress,
        staticallyDeterminedType: WinRTTypeHandle,
        factory: (WinRTObjectReferenceOwner?) -> WinRTGeneratedDelegateReference,
    ): T = findOrCreateAfterDirectMiss(pointer, staticallyDeterminedType, null, publishDelegate = true) { key, directKey, policy ->
        if (key != directKey || !useTableOwnedDelegateResults) {
            createNonCanonicalDelegate(pointer, staticallyDeterminedType, factory, key, directKey, policy) as T
        } else {
            val candidate = constructUnpublishedGeneratedDelegate(
                pointer.asRawComPtr(), staticallyDeterminedType.interfaceId, policy = policy, factory = factory,
            )
            withProjectionFailureCleanup(candidate) {
                notePublishedIdentity(key, directKey)
                if (rcwCache.tryPublishOwnedDelegate(key, candidate)) candidate as T
                else finishDelegatePublicationSlow(candidate, key, staticallyDeterminedType) as T
            }
        }
    }

    @RetainNativeEntry @NoNativeInline
    private fun createNonCanonicalDelegate(
        pointer: RawAddress, type: WinRTTypeHandle,
        factory: (WinRTObjectReferenceOwner?) -> WinRTGeneratedDelegateReference,
        key: Long, directKey: Long, policy: WinRTObjectReferenceMarshalingType,
    ): Any {
        val candidate = constructGeneratedDelegate(pointer.asRawComPtr(), type.interfaceId, policy, factory)
        return withProjectionFailureCleanup(candidate) {
            notePublishedIdentity(key, directKey)
            publishGeneratedDelegate(candidate, key, directKey, type)
        }
    }

    @RetainNativeEntry @NoNativeInline
    private fun finishDelegatePublicationSlow(candidate: WinRTGeneratedDelegateReference, key: Long, type: WinRTTypeHandle): Any {
        if (preferOwnedDelegateInsertion) {
            val winner = findCachedRcw(key, type)
            if (winner != null && winner !== candidate) {
                candidate.close()
                return winner
            }
            // A disposed wrapper at a reused COM address may just have been evicted.
            if (winner == null && rcwCache.tryPublishOwnedDelegate(key, candidate)) return candidate
        }
        candidate.persistUnpublishedOwnership()
        return publishGeneratedDelegate(candidate, key, key, type)
    }

    // Generated factories transfer an exclusive wrapper. When another identity
    // wins publication, release the incoming reference before invoking the winner.
    @RetainNativeEntry @NoNativeInline
    private fun publishGeneratedDelegate(
        candidate: WinRTGeneratedDelegateReference, key: Long, directKey: Long, type: WinRTTypeHandle,
    ): Any {
        val winner = publishCacheableRcw(candidate, key, directKey, type)
        if (winner !== candidate) candidate.close()
        return winner
    }

    internal fun detachEmbeddedIdentityOwnership(key: Long, target: IWinRTObject, persist: Boolean) {
        val shape = if (target is FusedClosedCollectionOwner && target.pointerBits != 0L) target.identityShape
            else if (target is WinRTObjectBase<*> && target.embeddedPointerBits != 0L) null
            else (target.nativeObject as? WinRTCollectionReferenceBase)?.closedIdentityShape
        if (shape == null) rcwCache.detachEmbeddedIdentityOwnership(key, target, persist)
        else closedInterfaceRcwCache.detachOwned(key, shape, target, persist)
    }

    internal fun detachIdentityOwnership(key: Long, target: WinRTGeneratedDelegateReference, persist: Boolean) =
        rcwCache.detachIdentityOwnership(key, target, persist)

    @Suppress("UNCHECKED_CAST")
    private inline fun <T : Any> createRcwForOwnedReference(
        pointer: RawAddress,
        staticallyDeterminedType: WinRTTypeHandle,
        projectedClass: KClass<*>? = null,
        factory: (ComPtr) -> T,
    ): T? = findOrCreateOwnedReference(pointer, staticallyDeterminedType, projectedClass) { key, directKey, policy ->
        // Attach consumes the incoming reference even on failure. The factory and publication
        // now share the owner's dispose-once guard; neither path may release the raw input.
        val owner = createProjectedResultOwner(
            pointer.asRawComPtr(), staticallyDeterminedType.interfaceId, policy,
        )
        withProjectionFailureCleanup(owner) {
            val candidate = factory(owner)
            publishRcw(candidate, key, directKey, staticallyDeterminedType, projectedClass) as T
        }
    }

    @PublishedApi
    internal fun constructTemporaryDelegate(
        pointer: RawAddress, key: Long, policy: WinRTObjectReferenceMarshalingType, invocation: WinRTTemporaryDelegateInvocation,
    ): WinRTGeneratedDelegateReference = if (supportsConditionalRcwPublication && key == pointer.value) {
        constructUnpublishedGeneratedDelegate(pointer.asRawComPtr(), invocation.type.interfaceId, invocation, policy, factory = invocation.factory)
    } else {
        constructGeneratedDelegate(pointer.asRawComPtr(), invocation.type.interfaceId, policy, invocation.factory)
    }

    // Null gives the caller exclusive responsibility for retiring the scoped identity.
    // A returned winner already has regular ownership, including the collision fallback.
    @PublishedApi
    internal fun publishTemporaryDelegate(
        key: Long, directKey: Long, type: WinRTTypeHandle, candidate: WinRTGeneratedDelegateReference,
    ): Any? = withProjectionFailureCleanup(candidate) {
        if (supportsConditionalRcwPublication && key == directKey) {
            notePublishedIdentity(key, directKey)
            var scoped = false
            try {
                scoped = rcwCache.tryPublishScoped(key, candidate)
            } finally {
                // Only a scoped embedded result can transfer its initial call to Invoke.
                if (!scoped && candidate.directOwner == null) candidate.endDelegateCall()
            }
            if (scoped) return@withProjectionFailureCleanup null
            candidate.persistUnpublishedOwnership()
        }
        publishGeneratedDelegate(candidate, key, directKey, type)
    }

    @PublishedApi
    internal fun invokeTemporaryScalar(
        key: Long, candidate: WinRTGeneratedDelegateReference, invocation: WinRTTemporaryDelegateInvocation,
    ): Long = try {
        // The call is protected before publication. Check for a close which won
        // entry after publication, including promotion to a shared owner.
        readScalarGetterBits(candidate.borrowPointer().asRawAddress(), WinRTDelegateVftblSlots.Invoke)
    } finally {
        finishTemporaryDelegate(key, candidate, invocation)
    }

    @PublishedApi
    internal fun finishTemporaryDelegate(key: Long, candidate: WinRTGeneratedDelegateReference, invocation: WinRTTemporaryDelegateInvocation) {
        val removed = try {
            rcwCache.retireUnobserved(key, candidate, activation = false)
        } catch (failure: Throwable) {
            failTemporaryRetirement(candidate, failure)
        }
        candidate.finishScopedOwnership(removed, invocation)
    }

    @RetainNativeEntry @NoNativeInline
    private fun failTemporaryRetirement(candidate: WinRTGeneratedDelegateReference, failure: Throwable): Nothing {
        if (candidate.directOwner == null) candidate.endDelegateCall()
        throw failure
    }

    @Suppress("UNCHECKED_CAST")
    private inline fun <T : Any> findOrCreateOwnedReference(
        pointer: RawAddress,
        staticallyDeterminedType: WinRTTypeHandle,
        projectedClass: KClass<*>? = null,
        create: (Long, Long, WinRTObjectReferenceMarshalingType) -> T,
    ): T? {
        if (PlatformAbi.isNull(pointer)) return null

        val cached = withProjectionFailureCleanup(pointer) {
            findHotCachedRcw(PlatformAbi.pointerKey(pointer), staticallyDeterminedType).matchingRuntimeClass(projectedClass)
        } ?: return findOrCreateAfterDirectMiss(pointer, staticallyDeterminedType, projectedClass, create = create)
        winRTReleaseRawPointer(pointer)
        return cached as T
    }

    @Suppress("UNCHECKED_CAST")
    private inline fun <T : Any> findOrCreateAfterDirectMiss(
        pointer: RawAddress,
        staticallyDeterminedType: WinRTTypeHandle,
        projectedClass: KClass<*>?,
        publishDelegate: Boolean = false,
        create: (Long, Long, WinRTObjectReferenceMarshalingType) -> T,
    ): T {
        val directKey = PlatformAbi.pointerKey(pointer)
        var policy = WinRTObjectReferenceMarshalingType.Unknown
        val key = withProjectionFailureCleanup(pointer) {
            probeIdentityAndAgility(pointer) { policy = it }
        }
        // The exclusive delegate factory can race. The owned insertion checks
        // for a winner under the shard lock before transferring the binding.
        if (publishDelegate && preferOwnedDelegateInsertion && key == directKey &&
            policy === WinRTObjectReferenceMarshalingType.Agile && useTableOwnedDelegateResults
        ) {
            return create(key, directKey, policy)
        }
        val cached = withProjectionFailureCleanup(pointer) {
            findTypedRcwAfterDirectMiss(key, directKey, staticallyDeterminedType, projectedClass)
        }
        if (cached != null) {
            winRTReleaseRawPointer(pointer)
            return cached as T
        }
        return create(key, directKey, policy)
    }

    // Keep the miss shared by the fused and materialized callers. A single
    // caller lets LLVM fold the entire publication frame back into the hit.
    @Suppress("NOTHING_TO_INLINE")
    internal inline fun projectOwnedWeakReference(pointer: RawAddress, type: WinRTTypeHandle): IWinRTObject? {
        if (pointer == RawAddress.Null) return null
        return reuseOwnedWeakReference(pointer, type) ?: projectWeakReferenceMiss(pointer, type)
    }

    private fun reuseOwnedWeakReference(pointer: RawAddress, type: WinRTTypeHandle): IWinRTObject? {
        val cached = withProjectionFailureCleanup(pointer) { hotRcwCandidate(pointer.value) }
        if (cached is SingleInterfaceOptimizedObject && cached.primaryTypeHandle === type &&
            !cached.isObjectDisposed
        ) {
            winRTReleaseRawPointer(pointer)
            return cached
        }
        return null
    }

    // Keep construction and publication roots off the Native cache-hit frame.
    internal fun projectUncachedWeakReference(pointer: RawAddress, type: WinRTTypeHandle): IWinRTObject? {
        if (pointer == RawAddress.Null) return null
        // A concurrent publication or a different projection may have won since the hint.
        val value = ownedHotCandidate(pointer)
        if (value != null) reuseWeakCandidate(pointer, value, type)?.let { return it }
        return findOrCreateAfterDirectMiss(pointer, type, null) { key, directKey, policy ->
            val reference = IUnknownReference(pointer.asRawComPtr(), type.interfaceId, policy,
                unpublished = useTableOwnedDelegateResults && key == directKey)
            withProjectionFailureCleanup(reference) {
                val candidate = SingleInterfaceOptimizedObject(type, reference)
                val winner = publishCacheableRcw(candidate, key, directKey, type, incoming = reference,
                    discardLoser = true) as IWinRTObject
                if (winner !== candidate) closeLosingWeakReference(reference)
                winner
            }
        }
    }

    @RetainNativeEntry @NoNativeInline
    private fun reuseWeakCandidate(pointer: RawAddress, value: Any, type: WinRTTypeHandle): IWinRTObject? {
        val cached = withProjectionFailureCleanup(pointer) {
            validatePresentTypedRcw(pointer.value, value, type, null)
        } ?: return null
        winRTReleaseRawPointer(pointer)
        return cached as IWinRTObject
    }

    @RetainNativeEntry @NoNativeInline
    private fun closeLosingWeakReference(reference: IUnknownReference) {
        if (!reference.isDisposed) reference.close()
    }

    // Ask only the already published weak reader on the common repeated-identity path.
    // Cache admission and canonical alias discovery stay in the generated cold call.
    internal fun findReusableTemporaryDelegate(pointer: Long): Any? = withProjectionFailureCleanup(RawAddress(pointer)) {
        rcwCache.getHotEntry(pointer)?.getHotValue()
    }

    @PublishedApi
    internal fun pendingTemporaryDelegate(pointer: Long): Any? = rcwCache.readPendingHotValue(pointer)

    @PublishedApi
    internal inline fun lookupTemporaryDelegateAfterHint(
        pointer: RawAddress, type: WinRTTypeHandle, candidate: Any?,
        onIdentity: (Long, WinRTObjectReferenceMarshalingType) -> Unit,
    ): Any? {
        val directKey = pointer.value
        val cached = withProjectionFailureCleanup(pointer) {
            val direct = candidate ?: pendingTemporaryDelegate(directKey)
            (if (direct != null) validateTemporaryDelegateHint(directKey, direct, type) else null) ?: run {
                var policy = WinRTObjectReferenceMarshalingType.Unknown
                val key = probeIdentityAndAgility(pointer) { policy = it }
                onIdentity(key, policy)
                findTypedRcwAfterDirectMiss(key, directKey, type)
            }
        }
        if (cached != null) winRTReleaseRawPointer(pointer)
        return cached
    }

    @PublishedApi
    internal fun validateTemporaryDelegateHint(key: Long, value: Any, type: WinRTTypeHandle): Any? =
        validateCachedRcw(key, value, type)

    @PublishedApi
    internal fun findTypedRcwAfterDirectMiss(key: Long, directKey: Long, type: WinRTTypeHandle): Any? =
        findTypedRcwAfterDirectMiss(key, directKey, type, null)

    @RetainNativeEntry @NoNativeInline
    private fun findTypedRcwAfterDirectMiss(
        key: Long,
        directKey: Long,
        type: WinRTTypeHandle,
        projectedClass: KClass<*>?,
    ): Any? {
        val isAlias = key != directKey
        val hot = if (isAlias) hotRcwCandidate(key)?.let { validatePresentTypedRcw(key, it, type, projectedClass) } else null
        val canonical = hot ?: rcwCache.readEntry(key)?.let { validatePresentTypedRcw(key, it, type, projectedClass) }
        if (!isAlias) return canonical

        // A reentrant or concurrent publisher may already have installed the other address.
        val alias = rcwCache.readEntry(directKey)
        if (canonical != null) {
            if (alias !== canonical) rcwCache[directKey] = canonical
            return canonical
        }
        return alias?.let { validatePresentTypedRcw(directKey, it, type, projectedClass) }?.also { rcwCache[key] = it }
    }

    // A new native object has no cached wrapper to inspect. Share the full liveness and
    // interface checks between the canonical and tear-off hits that actually need them.
    @RetainNativeEntry @NoNativeInline
    private fun validatePresentTypedRcw(key: Long, value: Any, type: WinRTTypeHandle, projectedClass: KClass<*>?): Any? =
        validateCachedRcw(key, value, type).matchingRuntimeClass(projectedClass)

    private fun Any?.matchingRuntimeClass(projectedClass: KClass<*>?): Any? =
        if (this == null || projectedClass == null || projectedClass.isInstance(this)) this else null

    /**
     * Consumes an ABI-owned pointer only when its statically typed RCW is already cached.
     * A caller that observes a miss still owns [pointer] and must use the full creation path.
     * A cache-validation exception consumes the input before propagating that exception.
     */
    @Suppress("UNCHECKED_CAST")
    internal fun <T : Any> tryConsumeCachedRcwForOwnedComObject(
        pointer: RawAddress,
        staticallyDeterminedType: WinRTTypeHandle,
    ): T? {
        if (PlatformAbi.isNull(pointer)) return null
        val cached = withProjectionFailureCleanup(pointer) {
            findHotCachedRcw(PlatformAbi.pointerKey(pointer), staticallyDeterminedType)
        } ?: return null
        winRTReleaseRawPointer(pointer)
        return cached as T
    }

    /**
     * Consumes an ABI-owned plain runtime-class pointer only for a direct, already-hot RCW entry.
     * The static Kotlin class check mirrors generated `Metadata.wrap` validation while avoiding
     * the managed-CCW identity probe and canonical `IUnknown` query on the fast miss path.
     */
    @PublishedApi
    @NoNativeInline
    internal fun tryConsumeCachedRcwForOwnedRuntimeClass(
        pointer: RawAddress,
        expectedType: KClass<*>,
    ): Any? = consumeCachedRuntimeClassReference(pointer, expectedType) { findHotCachedRcw(it) }

    /**
     * Returns an unvalidated hot candidate for a generated, statically typed native-result path.
     * Normal return never consumes the owned ABI pointer. The caller must prove type and
     * liveness before releasing it, or transfer it to the existing owned-wrapper fallback.
     */
    @PublishedApi
    internal fun findRcwCandidateForOwnedRuntimeClass(pointer: RawAddress): Any? {
        if (pointer.value == 0L) return null
        return ownedHotCandidate(pointer)
    }

    // Only the weak read is unconditional. Pending publication may enter the identity store.
    private fun ownedHotCandidate(pointer: RawAddress): Any? {
        return rcwCache.getHotEntry(pointer.value)?.getHotValue()
            ?: withProjectionFailureCleanup(pointer) { rcwCache.readPendingHotValue(pointer.value) }
    }

    /**
     * Checks the full direct-identity cache before a collection result constructs its reference.
     * As in CsWinRT ComWrappers, returning a live wrapper must not allocate a temporary owner.
     * A miss leaves the input owned by the caller and does not query canonical IUnknown identity.
     */
    // Inline before Native GC lowering so the cached return shares its caller's root frame.
    @Suppress("NOTHING_TO_INLINE")
    internal inline fun tryConsumeExistingRcwForOwnedRuntimeClass(
        pointer: RawAddress,
        expectedType: KClass<*>,
    ): Any? = consumeCachedRuntimeClassReference(pointer, expectedType) { key ->
        // The generated adapter already tried the hot reader. Consult the authoritative
        // table, including a pending activation or a replacement installed during validation.
        validateCachedRcw(key, rcwCache.readEntry(key), null)
    }

    internal fun tryConsumePreviousRcwForOwnedRuntimeClass(
        pointer: RawAddress,
        expectedType: KClass<*>,
        previous: Any?,
        priorEntry: RcwIdentityReference?,
        witness: WinRTMapResultWitness,
    ): Any? {
        var selectedEntry: RcwIdentityReference? = null
        val result = consumeCachedRuntimeClassReference(pointer, expectedType) { key ->
            val entry = rcwCache.getHotEntry(key)
            val candidate = entry?.getHotValueWithPrevious(if (entry === priorEntry) previous else null)
            val target = if (candidate == null) rcwCache.readPendingHotValue(key) else {
                selectedEntry = entry
                candidate
            }
            validateCachedRcw(key, target, null)
        }
        if (result != null) witness.entry = selectedEntry
        return result
    }

    private inline fun consumeCachedRuntimeClassReference(
        pointer: RawAddress,
        expectedType: KClass<*>,
        lookup: (Long) -> Any?,
    ): Any? {
        if (PlatformAbi.isNull(pointer)) return null
        val cached = withProjectionFailureCleanup(pointer) {
            val value = lookup(PlatformAbi.pointerKey(pointer))
            if (value != null && expectedType.isInstance(value)) value else null
        } ?: return null
        winRTReleaseRawPointer(pointer)
        return cached
    }

    /**
     * Projects an ABI-owned closed interface while preserving identity for that exact
     * parameterized interface. Different closed interfaces on the same COM identity keep
     * independent Kotlin views because Kotlin cannot add CsWinRT-style dynamic interfaces
     * to one wrapper at runtime. The factory must keep its new wrapper private until publication.
     */
    @PublishedApi
    @WinRTProjectionLookup
    internal inline fun <T : IWinRTObject> createRcwForOwnedInterfaceProjection(
        pointer: RawAddress,
        interfaceId: Guid,
        crossinline typeHandleFactory: () -> WinRTTypeHandle,
        crossinline factory: (ComPtr, WinRTTypeHandle) -> T,
    ): T? = createRcwForOwnedInterfaceProjection(pointer, ClosedProjectionShape(interfaceId), typeHandleFactory, factory)

    @PublishedApi
    internal inline fun lookupClosedInterfaceRcw(
        pointer: RawAddress, directKey: Long, interfaceId: Guid, canonicalKey: (Long) -> Unit,
    ): IWinRTObject? = lookupClosedInterfaceRcw(pointer, directKey, ClosedProjectionShape(interfaceId), canonicalKey)

    @PublishedApi
    internal fun findClosedInterfaceAfterDirectMiss(key: Long, directKey: Long, iid: Guid): IWinRTObject? =
        findClosedInterfaceAfterDirectMiss(key, directKey, ClosedProjectionShape(iid))

    @PublishedApi
    @WinRTProjectionLookup
    internal inline fun <T : IWinRTObject> createRcwForOwnedInterfaceProjection(
        pointer: RawAddress,
        shape: ClosedProjectionShape,
        crossinline typeHandleFactory: () -> WinRTTypeHandle,
        crossinline factory: (ComPtr, WinRTTypeHandle) -> T,
    ): T? = createRcwForInterfaceProjection(pointer, shape, false, typeHandleFactory, factory)

    // A callback argument stays owned by its caller. On an identity hit the existing
    // wrapper already owns a reference. Only a new wrapper must retain a borrowed input.
    @PublishedApi
    @WinRTProjectionLookup
    internal inline fun <T : IWinRTObject> createRcwForInterfaceProjection(
        pointer: RawAddress,
        shape: ClosedProjectionShape,
        borrowed: Boolean,
        crossinline typeHandleFactory: () -> WinRTTypeHandle,
        crossinline factory: (ComPtr, WinRTTypeHandle) -> T,
    ): T? {
        return readInterfaceProjection<T>(pointer, shape, borrowed) { key, directKey, policy ->
            // A closed interface fixes the IID, not the object's apartment. Use the
            // same agility probe and deferred support as other projected results.
            val owner = createProjectedResultOwner(
                pointer.asRawComPtr(), shape.interfaceId, policy,
            )
            withProjectionFailureCleanup(owner) {
                val candidate = factory(owner, typeHandleFactory())
                val published = publishClosedInterfaceRcw(candidate, key, directKey, shape)
                // A concurrent or reentrant projection can win during construction. Release the
                // unpublished reference outside the publication lock because Release can reenter.
                if (published !== candidate) owner.close()
                @Suppress("UNCHECKED_CAST")
                (published as T)
            }
        }
    }

    // Only built-in collection factories may construct an unpublished reference.
    // The factory must not expose it or export a ComPtr before ownership is armed.
    internal inline fun <T : IWinRTObject> createCollectionProjection(
        pointer: RawAddress,
        shape: ClosedProjectionShape,
        borrowed: Boolean,
        crossinline typeHandleFactory: () -> WinRTTypeHandle,
        allowEmbedded: Boolean = true,
        crossinline factory: (ComPtr?, WinRTTypeHandle) -> T,
    ): T? = readInterfaceProjection(pointer, shape, borrowed) { key, directKey, policy ->
        if (allowEmbedded && !borrowed && key == directKey && policy == WinRTObjectReferenceMarshalingType.Agile &&
            useTableOwnedDelegateResults
        ) {
            val candidate = withProjectionFailureCleanup(pointer) { factory(null, typeHandleFactory()) }
            publishEmbeddedCollection(candidate, key, directKey, shape)
        } else {
            val owner = createProjectedResultOwner(pointer.asRawComPtr(), shape.interfaceId, policy)
            withProjectionFailureCleanup(owner) {
                publishCollection(factory(owner, typeHandleFactory()), owner, key, directKey, shape)
            }
        }
    }

    @PublishedApi
    internal fun <T : IWinRTObject> publishEmbeddedCollection(
        candidate: T, key: Long, directKey: Long, shape: ClosedProjectionShape,
    ): T {
        if (candidate is FusedClosedCollectionOwner && candidate.pointerBits != 0L) {
            return withProjectionFailureCleanup(candidate) {
                if (closedInterfaceRcwCache.tryPublishOwned(key, shape, candidate)) candidate
                else {
                    candidate.persistFusedIfUnpublished()
                    publishCollection(candidate, candidate, key, directKey, shape)
                }
            }
        }
        val reference = candidate.nativeObject
        return withProjectionFailureCleanup(reference) {
            if (closedInterfaceRcwCache.tryPublishOwned(key, shape, candidate)) candidate
            else {
                reference.persistUnpublishedEmbeddedRegistration()
                publishCollection(candidate, reference, key, directKey, shape)
            }
        }
    }

    private fun <T : IWinRTObject> publishCollection(
        candidate: T, owner: AutoCloseable, key: Long, directKey: Long, shape: ClosedProjectionShape,
    ): T {
        val published = publishClosedInterfaceRcw(candidate, key, directKey, shape)
        if (published !== candidate) owner.close()
        @Suppress("UNCHECKED_CAST")
        return published as T
    }

    @PublishedApi
    internal inline fun <T : IWinRTObject> readInterfaceProjection(
        pointer: RawAddress, shape: ClosedProjectionShape, borrowed: Boolean,
        onMiss: (Long, Long, WinRTObjectReferenceMarshalingType) -> T,
    ): T? {
        if (PlatformAbi.isNull(pointer)) return null

        val directKey = PlatformAbi.pointerKey(pointer)
        var key = directKey
        var policy = WinRTObjectReferenceMarshalingType.Unknown
        val cached = try {
            findHotClosedInterfaceRcw(directKey, shape) ?: run {
                key = probeIdentityAndAgility(pointer) { policy = it }
                findClosedInterfaceAfterDirectMiss(key, directKey, shape)
            }
        } catch (failure: Throwable) {
            if (!borrowed) failOwnedProjection(pointer, failure)
            throw failure
        }
        if (cached != null) {
            if (!borrowed) winRTReleaseRawPointer(pointer)
            @Suppress("UNCHECKED_CAST")
            return cached as T
        }

        // From here on, both paths transfer one owned reference. A failed constructor
        // or publication closes the same owner as the cleaner.
        if (borrowed) WinRTPlatformApi.addRefRaw(pointer)
        return onMiss(key, directKey, policy)
    }

    @PublishedApi
    internal inline fun lookupClosedInterfaceRcw(
        pointer: RawAddress,
        directKey: Long,
        shape: ClosedProjectionShape,
        canonicalKey: (Long) -> Unit,
    ): IWinRTObject? = findHotClosedInterfaceRcw(directKey, shape) ?: run {
        val key = rcwCacheKey(pointer)
        canonicalKey(key)
        findClosedInterfaceAfterDirectMiss(key, directKey, shape)
    }

    @PublishedApi
    internal fun findClosedInterfaceAfterDirectMiss(key: Long, directKey: Long, shape: ClosedProjectionShape): IWinRTObject? {
        if (key == directKey) {
            return validateClosedInterfaceRcw(key, shape, closedInterfaceRcwCache.readEntry(key, shape))
        }
        // A canonical IUnknown entry wins over a tear-off. A live, matching alias
        // already holds its weak reference and has no publication work to do.
        val canonical = findClosedInterfaceRcw(key, shape)
        val alias = closedInterfaceRcwCache.readEntry(directKey, shape)
        if (canonical != null) {
            if (alias !== canonical) cacheClosedInterfaceRcw(directKey, shape, canonical)
            return canonical
        }
        val live = validateClosedInterfaceRcw(directKey, shape, alias) ?: return null
        // Validation can publish a canonical winner before we restore the alias.
        return publishClosedInterfaceRcw(live, key, directKey, shape, restoringAlias = true)
    }

    // A returned ABI pointer and an adopted owner have different rollback operations.
    // Keep only the call to the selected handler in a generated call site's landing pad.
    @PublishedApi
    internal inline fun <T> withProjectionFailureCleanup(pointer: RawAddress, block: () -> T): T =
        try {
            block()
        } catch (failure: Throwable) {
            failOwnedProjection(pointer, failure)
        }

    @PublishedApi
    internal inline fun <T> withProjectionFailureCleanup(owner: AutoCloseable, block: () -> T): T =
        try {
            block()
        } catch (failure: Throwable) {
            failOwnedProjection(owner, failure)
        }

    @PublishedApi
    @RetainNativeEntry @NoNativeInline
    internal fun failOwnedProjection(pointer: RawAddress, failure: Throwable): Nothing =
        rethrowAfterProjectionCleanup(failure) { winRTReleaseRawPointer(pointer) }

    @PublishedApi
    @RetainNativeEntry @NoNativeInline
    internal fun failOwnedProjection(owner: AutoCloseable, failure: Throwable): Nothing =
        rethrowAfterProjectionCleanup(failure) { owner.close() }

    @PublishedApi
    internal inline fun <T> withProjectionFailureCleanup(cleanup: () -> Unit, block: () -> T): T =
        try {
            block()
        } catch (failure: Throwable) {
            rethrowAfterProjectionCleanup(failure, cleanup)
        }

    @PublishedApi
    internal inline fun rethrowAfterProjectionCleanup(failure: Throwable, cleanup: () -> Unit): Nothing {
        try {
            cleanup()
        } catch (cleanupFailure: Throwable) {
            failure.addSuppressed(cleanupFailure)
        }
        throw failure
    }

    // CsWinRT RuntimeWrapperCache.AddOrUpdate runs factories outside its publication lock.
    // A racing factory may create a losing candidate. Keep that candidate's ordinary ComPtr
    // finalization lifetime: eagerly closing it would invalidate a wrapper retained by the
    // factory itself. Only the winning live wrapper is returned and stored under both aliases.
    private fun publishRcw(
        candidate: Any,
        pointerKey: Long,
        directPointerKey: Long,
        staticallyDeterminedType: WinRTTypeHandle? = null,
        expectedRuntimeClass: KClass<*>? = null,
    ): Any = if (canCacheRcwIdentity(candidate)) {
        publishCacheableRcw(candidate, pointerKey, directPointerKey, staticallyDeterminedType, expectedRuntimeClass)
    } else candidate

    private fun notePublishedIdentity(key: Long, direct: Long) {
        if (inlineManagedProjectionCalls && !hasWrappedManagedProjection && (mayBeManagedComObject(RawAddress(key)) ||
            (direct != key && mayBeManagedComObject(RawAddress(direct))))
        ) hasWrappedManagedProjection = true
    }

    // Generated delegates, sealed-class results and an owned inspectable all
    // carry their COM identity. Only an arbitrary projection factory needs classification.
    private fun publishCacheableRcw(
        candidate: Any,
        pointerKey: Long,
        directPointerKey: Long,
        staticallyDeterminedType: WinRTTypeHandle? = null,
        expectedRuntimeClass: KClass<*>? = null,
        incoming: ComObjectReference? = null,
        discardLoser: Boolean = false,
    ): Any {
        notePublishedIdentity(pointerKey, directPointerKey)
        val fused = (candidate as? WinRTObjectBase<*>)?.takeIf { incoming == null && it.isFusedUnpublished }
        if (fused != null || incoming?.isUnpublishedEmbeddedAgile == true) {
            val canOwn = candidate is IWinRTObject && (fused != null ||
                (candidate is WinRTObjectBase<*> || candidate === incoming) && candidate.nativeObject === incoming)
            if (canOwn && rcwCache.tryPublishOwnedAgileObject(pointerKey, candidate)) {
                if (directPointerKey != pointerKey) rcwCache[directPointerKey] = candidate
                return candidate
            }
            return publishContendedRcw(candidate, pointerKey, directPointerKey, staticallyDeterminedType,
                expectedRuntimeClass, incoming, discardLoser, fused, canOwn)
        }
        return publishOtherRcw(candidate, pointerKey, directPointerKey, staticallyDeterminedType, expectedRuntimeClass)
    }

    @RetainNativeEntry @NoNativeInline
    private fun publishContendedRcw(
        candidate: Any, pointerKey: Long, directPointerKey: Long, staticallyDeterminedType: WinRTTypeHandle?,
        expectedRuntimeClass: KClass<*>?, incoming: ComObjectReference?, discardLoser: Boolean,
        fused: WinRTObjectBase<*>?, canOwn: Boolean,
    ): Any {
        if (discardLoser || canOwn) {
            val winner = findCachedRcw(pointerKey, staticallyDeterminedType)
            if (discardLoser && winner != null && winner !== candidate &&
                (expectedRuntimeClass == null || expectedRuntimeClass.isInstance(winner))
            ) {
                if (fused != null) fused.closeFusedEmbeddedIfUnpublished() else incoming!!.close()
                if (directPointerKey != pointerKey) rcwCache[directPointerKey] = winner
                return winner
            }
            if (winner == null && canOwn && rcwCache.tryPublishOwnedAgileObject(pointerKey, candidate as IWinRTObject)) {
                if (directPointerKey != pointerKey) rcwCache[directPointerKey] = candidate
                return candidate
            }
        }
        if (fused != null) fused.persistFusedIfUnpublished() else incoming!!.persistUnpublishedEmbeddedRegistration()
        return publishOtherRcw(candidate, pointerKey, directPointerKey, staticallyDeterminedType, expectedRuntimeClass)
    }

    @RetainNativeEntry @NoNativeInline
    private fun publishOtherRcw(
        candidate: Any, pointerKey: Long, directPointerKey: Long, staticallyDeterminedType: WinRTTypeHandle?,
        expectedRuntimeClass: KClass<*>?,
    ): Any {
        if (supportsConditionalRcwPublication) {
            return publishRcwConditionally(candidate, pointerKey, directPointerKey, staticallyDeterminedType, expectedRuntimeClass)
        }
        return rcwPublicationLock.withLock {
            // Generated constructors may already have registered this wrapper. Like
            // CsWinRT's AddOrUpdate, retain a live cache entry instead of allocating
            // another weak reference (and another hot entry) during publication.
            val cached = findCachedRcw(pointerKey, staticallyDeterminedType)
            if (cached != null && (expectedRuntimeClass == null || expectedRuntimeClass.isInstance(cached))) {
                if (directPointerKey != pointerKey && rcwCache[directPointerKey] !== cached) {
                    rcwCache[directPointerKey] = cached
                }
                return@withLock cached
            }
            // A first publication must write both aliases; probing the empty alias
            // would add another cache lookup to every cold wrapper construction.
            rcwCache[pointerKey] = candidate
            if (directPointerKey != pointerKey) rcwCache[directPointerKey] = candidate
            candidate
        }
    }

    // C++/WinRT selects shared ownership with compare-exchange. Native needs a
    // managed identity winner too, but validation can invoke user code and must
    // run outside the storage lock. Retry only when that observed target changes.
    @Suppress("NOTHING_TO_INLINE")
    private inline fun publishRcwConditionally(
        candidate: Any,
        pointerKey: Long,
        directPointerKey: Long,
        staticallyDeterminedType: WinRTTypeHandle?,
        expectedRuntimeClass: KClass<*>?,
    ): Any {
        var expected: Any? = null
        while (true) {
            val current = rcwCache.compareAndPublish(pointerKey, expected, candidate)
            if (current == null) {
                if (directPointerKey != pointerKey) rcwCache[directPointerKey] = candidate
                return candidate
            }
            // Invalid entries are removed only if they still name current. A new
            // publisher between validation and retry is returned for revalidation.
            val cached = validateCachedRcw(pointerKey, current, staticallyDeterminedType)
            if (cached != null && (expectedRuntimeClass == null || expectedRuntimeClass.isInstance(cached))) {
                if (directPointerKey != pointerKey && rcwCache[directPointerKey] !== cached) {
                    rcwCache[directPointerKey] = cached
                }
                return cached
            }
            expected = current
        }
    }

    @PublishedApi
    internal fun publishClosedInterfaceRcw(
        candidate: IWinRTObject, pointerKey: Long, directPointerKey: Long, interfaceId: Guid,
    ): IWinRTObject = publishClosedInterfaceRcw(candidate, pointerKey, directPointerKey, ClosedProjectionShape(interfaceId))

    @PublishedApi
    internal fun findHotClosedInterfaceRcw(pointerKey: Long, interfaceId: Guid): IWinRTObject? =
        findHotClosedInterfaceRcw(pointerKey, ClosedProjectionShape(interfaceId))

    @PublishedApi
    internal fun findClosedInterfaceRcw(pointerKey: Long, interfaceId: Guid): IWinRTObject? =
        findClosedInterfaceRcw(pointerKey, ClosedProjectionShape(interfaceId))

    @PublishedApi
    internal fun cacheClosedInterfaceRcw(pointerKey: Long, interfaceId: Guid, value: IWinRTObject) =
        cacheClosedInterfaceRcw(pointerKey, ClosedProjectionShape(interfaceId), value)

    @PublishedApi
    internal fun publishClosedInterfaceRcw(
        candidate: IWinRTObject,
        pointerKey: Long,
        directPointerKey: Long,
        shape: ClosedProjectionShape,
    ): IWinRTObject = publishClosedInterfaceRcw(candidate, pointerKey, directPointerKey, shape, restoringAlias = false)

    private fun publishClosedInterfaceRcw(
        candidate: IWinRTObject,
        pointerKey: Long,
        directPointerKey: Long,
        shape: ClosedProjectionShape,
        restoringAlias: Boolean,
    ): IWinRTObject {
        // The cache already publishes a single key atomically. Serialize only
        // the two-key update that must also install or repair a tear-off alias.
        if (directPointerKey == pointerKey) return publishCanonicalClosedRcw(candidate, pointerKey, shape)
        return rcwPublicationLock.withLock {
            val winner = publishCanonicalClosedRcw(candidate, pointerKey, shape)
            if ((winner === candidate && !restoringAlias) || closedInterfaceRcwCache[directPointerKey, shape] !== winner) {
                cacheClosedInterfaceRcw(directPointerKey, shape, winner)
            }
            winner
        }
    }

    private fun publishCanonicalClosedRcw(
        candidate: IWinRTObject,
        pointerKey: Long,
        shape: ClosedProjectionShape,
    ): IWinRTObject {
        while (true) {
            val observed = closedInterfaceRcwCache.publishIfAbsent(pointerKey, shape, candidate) ?: return candidate
            // Validation can reenter. Only the stale identity is removed, so a
            // replacement published during validation wins on the next attempt.
            validateClosedInterfaceRcw(pointerKey, shape, observed)?.let { return it }
        }
    }

    @PublishedApi
    internal fun findHotClosedInterfaceRcw(
        pointerKey: Long,
        shape: ClosedProjectionShape,
    ): IWinRTObject? = validateClosedInterfaceRcw(
        pointerKey,
        shape,
        closedInterfaceRcwCache.getHot(pointerKey, shape),
    )

    @PublishedApi
    internal fun findClosedInterfaceRcw(
        pointerKey: Long,
        shape: ClosedProjectionShape,
    ): IWinRTObject? = validateClosedInterfaceRcw(
        pointerKey,
        shape,
        closedInterfaceRcwCache[pointerKey, shape],
    )

    @PublishedApi
    internal fun cacheClosedInterfaceRcw(
        pointerKey: Long,
        shape: ClosedProjectionShape,
        value: IWinRTObject,
    ) {
        closedInterfaceRcwCache[pointerKey, shape] = value
    }

    private fun validateClosedInterfaceRcw(
        pointerKey: Long,
        shape: ClosedProjectionShape,
        cached: IWinRTObject?,
    ): IWinRTObject? {
        cached ?: return null
        if (
            (if (cached is FusedClosedCollectionOwner) cached.isFusedDisposed else cached.nativeObject.isDisposed) ||
            cached.primaryTypeHandle?.interfaceId != shape.interfaceId
        ) {
            closedInterfaceRcwCache.removeIfSame(pointerKey, shape, cached)
            return null
        }
        return cached
    }

    private inline fun findHotCachedRcw(
        pointerKey: Long,
        staticallyDeterminedType: WinRTTypeHandle? = null,
    ): Any? {
        return validateCachedRcw(
            pointerKey = pointerKey,
            cached = hotRcwCandidate(pointerKey),
            staticallyDeterminedType = staticallyDeterminedType,
        )
    }

    private inline fun hotRcwCandidate(pointerKey: Long): Any? =
        rcwCache.getHotEntry(pointerKey)?.getHotValue() ?: rcwCache.readPendingHotValue(pointerKey)

    internal fun findHotCachedRcwForComObject(pointer: RawAddress): Any? =
        findHotCachedRcw(PlatformAbi.pointerKey(pointer))

    // Both the direct and canonical probes run before unboxing. Keep the
    // wrapper validation roots out of their caller on Native.
    private fun findCachedRcw(pointerKey: Long): Any? =
        validateCachedRcw(pointerKey, rcwCache[pointerKey], null)

    private inline fun findCachedRcw(
        pointerKey: Long,
        staticallyDeterminedType: WinRTTypeHandle?,
    ): Any? = validateCachedRcw(pointerKey, rcwCache[pointerKey], staticallyDeterminedType)

    // CsWinRT BoxedValueReferenceCache retains IInspectable while a boxed value
    // is cached. Kotlin scalar boxes may be interned (Boolean/small integers),
    // so they cannot own independent native identities. Decode these values on
    // each call instead of caching a pointer after its reference was released.
    internal fun canCacheRcwIdentity(value: Any): Boolean = value is IWinRTObject || value is ComObjectReference ||
        (value is WinRTComposableObject && value.winRTComposableObjectReference != null) ||
        registeredRcwReferences[value] != null || liveRegisteredComposition(value) != null

    private fun ComObjectReference?.isLiveReference(): Boolean = this != null && !isDisposed

    internal fun hasLiveRcwIdentity(value: Any): Boolean = when (value) {
        is WinRTObjectBase<*> -> value.hasInitializedNativeObject && !value.isObjectDisposed
        is IWinRTObject -> !value.nativeObject.isDisposed
        is ComObjectReference -> !value.isDisposed
        is WinRTComposableObject -> value.winRTComposableObjectReference?.instance.isLiveReference()
        else -> registeredRcwReferences[value].isLiveReference() || liveRegisteredComposition(value) != null
    }

    @OptIn(ExperimentalAtomicApi::class)
    private fun liveRegisteredComposition(value: Any): WinRTComposableObjectReference? =
        registeredComposableReferences[value]?.load()?.get()?.takeUnless { it.instance.isDisposed }

    private inline fun validateCachedRcw(
        pointerKey: Long,
        cached: Any?,
        staticallyDeterminedType: WinRTTypeHandle?,
    ): Any? {
        cached ?: return null
        // Generated wrappers have concrete bases with a known native owner.
        // C++/WinRT uses the typed wrapper directly; recognize the existing generated
        // delegate reference too, before falling back to hand-written IWinRTObject accessors.
        val winRTObjectBase = cached as? WinRTObjectBase<*>
        val directReference = if (winRTObjectBase == null) cached as? WinRTProjectedReference else null
        val winRTObject = winRTObjectBase ?: directReference ?: cached as? IWinRTObject
        if (winRTObject == null) {
            if (!hasLiveRcwIdentity(cached)) {
                if (supportsConditionalRcwPublication) rcwCache.removeIfSame(pointerKey, cached)
                else rcwCache.remove(pointerKey)
                return null
            }
            return if (staticallyDeterminedType == null) cached else null
        }
        if (winRTObjectBase != null && !winRTObjectBase.hasInitializedNativeObject) return null
        if (winRTObjectBase?.isObjectDisposed ?: (directReference ?: winRTObject.nativeObject).isDisposed) {
            if (supportsConditionalRcwPublication) rcwCache.removeIfSame(pointerKey, cached)
            else rcwCache.remove(pointerKey)
            return null
        }
        if (staticallyDeterminedType == null) return cached
        val primaryTypeHandle = if (winRTObjectBase != null) {
            winRTObjectBase.primaryTypeHandle
        } else if (directReference != null) {
            directReference.primaryTypeHandle
        } else {
            winRTObject.primaryTypeHandle
        }
        return if (matchesProjection(winRTObject, primaryTypeHandle, staticallyDeterminedType)) cached else null
    }

    private inline fun matchesProjection(value: IWinRTObject, primary: WinRTTypeHandle?, type: WinRTTypeHandle): Boolean =
        primary === type || primary == type || value.isInterfaceImplemented(type, false)

    internal fun registerObjectForComInterface(
        value: Any,
        pointer: RawAddress,
        retainUnownedReference: Boolean = true,
    ) {
        if (PlatformAbi.isNull(pointer)) {
            return
        }
        if (retainUnownedReference && !canCacheRcwIdentity(value)) {
            val reference = requireNotNull(wrapInspectable(pointer))
            val retained = registeredRcwReferences.getOrPut(value) { reference }
            if (retained !== reference) reference.close()
        }
        val directPointerKey = PlatformAbi.pointerKey(pointer)
        val identityKey = rcwCacheKey(pointer)
        // CsWinRT RegisterObjectForInterface uses TryAdd: a constructor racing another
        // factory must not overwrite an already-published live wrapper for this identity.
        publishRcw(value, identityKey, directPointerKey)
    }

    fun registerRuntimeClassWrapper(
        value: Any,
        instance: ComObjectReference,
    ) {
        instance.withLeasedPointer { pointer ->
            registerObjectForComInterface(value, pointer.asRawAddress())
        }
    }

    // As with registerRuntimeClassWrapper, a concurrent cache winner keeps its identity.
    // The getter still runs on the newly constructed receiver. Never activate it again.
    internal fun publishActivation(value: IWinRTObject, address: RawAddress, canScope: Boolean): Long {
        if (PlatformAbi.isNull(address)) return 0L
        val key = rcwCacheKey(address)
        val directKey = PlatformAbi.pointerKey(address)
        // Scoped entries may be retired unobserved, without a weak table entry.
        if (supportsConditionalRcwPublication) {
            if (value is WinRTObjectBase<*> && value.embeddedPointerBits != 0L) value.persistFusedForActivation()
            else value.nativeObject.persistUnpublishedEmbeddedRegistration()
        }
        if (canScope && supportsConditionalRcwPublication && key == directKey && key != 0L) {
            notePublishedIdentity(key, directKey)
            if (rcwCache.tryPublishScoped(key, value)) return key
        }
        publishCacheableRcw(value, key, directKey)
        return 0L
    }

    internal fun retireActivation(key: Long, value: IWinRTObject) {
        if (key != 0L) rcwCache.retireUnobserved(key, value, activation = true)
    }

    /** A generated wrapper already owns its native reference and can enter the identity cache. */
    @InternalWinRTApi
    fun registerFusedRuntimeClassWrapper(value: WinRTObjectBase<*>) {
        val bits = value.embeddedPointerBits
        if (bits == 0L) return registerRuntimeClassWrapper(value, value.nativeObject)
        try {
            if (inlineManagedProjectionCalls && value.hasVerifiedCanonicalIdentity) {
                publishCacheableRcw(value, bits, bits)
            } else value.withLeasedObjectPointer {
                publishCacheableRcw(value, rcwCacheKey(it.asRawAddress()), bits)
            }
        } finally {
            value.persistFusedForActivation()
        }
    }

    fun registerRuntimeClassWrapper(value: IWinRTObject, instance: ComObjectReference) {
        try {
            // Only fused Native activation proves identity before publication.
            // Keep adoption and tear-offs on the leased path through the COM query.
            if (inlineManagedProjectionCalls && instance.hasVerifiedCanonicalIdentity) {
                val key = PlatformAbi.pointerKey(instance.embeddedCallPointer.asRawAddress())
                publishCacheableRcw(value, key, key, incoming = instance)
                return
            }
            instance.withLeasedPointer { pointer ->
                val address = pointer.asRawAddress()
                if (!PlatformAbi.isNull(address)) {
                    publishCacheableRcw(value, rcwCacheKey(address), PlatformAbi.pointerKey(address), incoming = instance)
                }
            }
        } finally {
            instance.persistUnpublishedEmbeddedRegistration()
        }
    }

    /**
     * Consumes a generated Metadata.wrap reference while preserving the actual runtime class.
     * Mirrors CsWinRT GetRuntimeClassForTypeCreation and its static tear-off fallback.
     * Registered factories construct wrappers directly, without reentering Metadata.wrap.
     */
    @Suppress("UNCHECKED_CAST")
    fun <T : Any> wrapRuntimeClass(
        instance: IInspectableReference,
        staticallyDeterminedType: KClass<T>,
        factory: (IInspectableReference) -> T,
    ): T = wrapRuntimeClassReference(instance, staticallyDeterminedType) { reference ->
        val runtimeFactory = RcwProjectionFactoryRegistry.resolveRuntimeClassFactoryForType(
            staticallyDeterminedType,
            reference.tryGetRuntimeClassName(),
        )
        val projected = runtimeFactory?.invoke(reference) ?: factory(reference)
        check(staticallyDeterminedType.isInstance(projected)) {
            "The registered runtime-class factory cannot project '${staticallyDeterminedType.typeDisplayName()}'."
        }
        projected as T
    }

    /**
     * Uses the generated factory for a WinMD-sealed class. CsWinRT 3's
     * IWindowsRuntimeObjectComWrappersCallback bypasses GetRuntimeClassName and
     * derived-type discovery when the ABI's static type is already exact.
     */
    fun <T : Any> wrapSealedRuntimeClass(
        instance: IInspectableReference,
        staticallyDeterminedType: KClass<T>,
        factory: (IInspectableReference) -> T,
    ): T = wrapRuntimeClassReference(instance, staticallyDeterminedType, factory = factory)

    /**
     * Generated sealed factories create an unregistered wrapper. Like CsWinRT 3's
     * ComWrappers callback, creation stays outside the publication lock; this
     * owner publishes with the identity already obtained by the initial lookup.
     */
    @WinRTProjectionLookup
    fun <T : Any> wrapGeneratedSealedRuntimeClass(
        instance: IInspectableReference,
        staticallyDeterminedType: KClass<T>,
        factory: (IInspectableReference) -> T,
    ): T = wrapRuntimeClassReference(instance, staticallyDeterminedType, publishIdentity = true, factory = factory)

    /**
     * Shared by normal wrapping and generated agile sealed results. A hot miss
     * can skip the direct RCW lookup only when publication elects the winner
     * under that same key. Managed values and tear-offs still need lookup.
     */
    @InternalWinRTApi
    @Suppress("UNCHECKED_CAST")
    @RetainNativeEntry @NoNativeInline
    fun <T : IWinRTObject> wrapOwnedFusedRuntimeClass(
        pointer: RawAddress,
        projectedClass: KClass<T>,
        candidateMiss: Boolean,
        fused: FusedRuntimeClassConstructor,
    ): T {
        require(!PlatformAbi.isNull(pointer)) { "Cannot wrap a null default interface." }
        val direct = PlatformAbi.pointerKey(pointer)
        if (!candidateMiss || withProjectionFailureCleanup(pointer) { mayBeManagedComObject(pointer) }) {
            return wrapOwnedFusedRuntimeClassFallback(pointer, projectedClass, candidateMiss, fused, direct)
        }
        val key = withProjectionFailureCleanup(pointer) { rcwCacheKey(pointer) }
        if (key != direct) return wrapOwnedFusedRuntimeClassFallback(pointer, projectedClass, true, fused, direct, key)
        return publishFusedResult(pointer, key, direct, fused, true, null, projectedClass) as T
    }

    @NoNativeInline
    @Suppress("UNCHECKED_CAST")
    private fun <T : IWinRTObject> wrapOwnedFusedRuntimeClassFallback(
        pointer: RawAddress, projectedClass: KClass<T>, candidateMiss: Boolean,
        fused: FusedRuntimeClassConstructor, direct: Long, canonical: Long = direct,
    ): T {
        var key = canonical
        val existing = withProjectionFailureCleanup(pointer) {
            if (!candidateMiss) {
                findObjectWithIdentity(pointer, projectedClass) { identity, _ ->
                    key = identity
                    null
                }
            } else {
                val managed = if (canonical == direct) findFusedManagedValue(pointer, projectedClass) else null
                if (managed != null) managed else {
                    if (canonical == direct) key = rcwCacheKey(pointer)
                    if (key == direct) null else findObjectAt(direct, pointer, projectedClass)
                        ?: findObjectAt(key, RawAddress(key), projectedClass, direct)
                }
            }
        }
        if (existing != null) {
            disposeComAbi(pointer)
            return existing
        }
        return publishFusedResult(pointer, key, direct, fused, true, null, projectedClass) as T
    }

    /** The ABI has already supplied an owned default interface of this sealed class. */
    fun <T : IWinRTObject> wrapOwnedSealedRuntimeClass(
        pointer: RawAddress,
        type: WinRTTypeHandle,
        marshalingType: WinRTObjectReferenceMarshalingType,
        projectedClass: KClass<T>,
        construct: (IInspectableReference) -> T,
    ): T {
        return wrapOwnedSealedRuntimeClass(pointer, type, marshalingType, projectedClass, null, construct)
    }

    @InternalWinRTApi
    fun <T : IWinRTObject> wrapOwnedSealedRuntimeClass(
        pointer: RawAddress,
        type: WinRTTypeHandle,
        marshalingType: WinRTObjectReferenceMarshalingType,
        projectedClass: KClass<T>,
        fused: FusedRuntimeClassConstructor?,
        construct: (IInspectableReference) -> T,
    ): T {
        if (fused != null && marshalingType === WinRTObjectReferenceMarshalingType.Agile) {
            return wrapOwnedFusedRuntimeClass(pointer, projectedClass, candidateMiss = false, fused)
        }
        require(!PlatformAbi.isNull(pointer)) { "Cannot wrap a null default interface." }
        val directKey = PlatformAbi.pointerKey(pointer)
        var canonicalKey = directKey
        val existing = withProjectionFailureCleanup(pointer) {
            findObjectWithIdentity(pointer, projectedClass) { identity, _ ->
                canonicalKey = identity
                null
            }
        }
        if (existing != null) {
            disposeComAbi(pointer)
            return existing
        }
        return withOwnedDefaultInterface(pointer, type.interfaceId, marshalingType) { reference ->
            val candidate = construct(reference)
            @Suppress("UNCHECKED_CAST")
            publishCacheableRcw(candidate, canonicalKey, directKey, expectedRuntimeClass = projectedClass,
                incoming = reference, discardLoser = true) as T
        }
    }

    private inline fun <T : Any> withOwnedDefaultInterface(
        pointer: RawAddress,
        interfaceId: Guid,
        marshalingType: WinRTObjectReferenceMarshalingType,
        construct: (IInspectableReference) -> T,
    ): T {
        val reference = InspectableReference(pointer.asRawComPtr(), interfaceId, marshalingType,
            unpublished = useTableOwnedDelegateResults)
        // A constructor may attach secondary views before failing.
        return withProjectionFailureCleanup(reference) { construct(reference) }
    }

    private inline fun <T : Any> wrapRuntimeClassReference(
        instance: IInspectableReference,
        staticallyDeterminedType: KClass<T>,
        publishIdentity: Boolean = false,
        factory: (IInspectableReference) -> T,
    ): T {
        var ownershipTransferred = false
        var identityKey = 0L
        var directPointerKey = 0L
        try {
            instance.withLeasedPointer { pointer ->
                findObjectWithIdentity(pointer.asRawAddress(), staticallyDeterminedType) { identity, direct ->
                    if (publishIdentity) {
                        identityKey = identity
                        directPointerKey = direct
                    }
                    null
                }
            }?.let { cached ->
                instance.close()
                ownershipTransferred = true
                return cached
            }
            val projected = factory(instance)
            ownershipTransferred = true
            @Suppress("UNCHECKED_CAST")
            return if (publishIdentity) {
                publishRcw(projected, identityKey, directPointerKey, expectedRuntimeClass = staticallyDeterminedType) as T
            } else projected
        } finally {
            if (!ownershipTransferred && !instance.isDisposed) instance.close()
        }
    }

    // Kotlin owns both the factory result and the separately retained tracker.
    // No surrounding runtime reports the instance on our behalf. These are
    // source notifications, not extra IUnknown::AddRef calls on the instance.
    fun initializeComposableReference(instance: IInspectableReference): IInspectableReference =
        instance.also { it.tryInitializeReferenceTracker() }

    fun initializeComposableReference(
        instance: IUnknownReference,
        defaultInterfaceId: Guid,
    ): IInspectableReference {
        val copy = IInspectableReference(instance.acquireOwnedPointer(), defaultInterfaceId)
        return try {
            initializeComposableReference(copy)
        } catch (failure: Throwable) {
            failure.attemptRelease { copy.close() }
            throw failure
        }
    }

    fun attachComposableFactoryResult(
        result: WinRTComposableFactoryResult,
        defaultInterfaceId: Guid,
    ): IInspectableReference =
        attachComposableFactoryResult(result, defaultInterfaceId, WinRTObjectReferenceMarshalingType.Unknown)

    /** Attaches a non-aggregated factory result using the runtime class's metadata. */
    fun attachComposableFactoryResult(
        result: WinRTComposableFactoryResult,
        defaultInterfaceId: Guid,
        marshalingType: WinRTObjectReferenceMarshalingType,
    ): IInspectableReference {
        // CsWinRT 3 write_composable_constructors passes the same marshaling hint
        // as ordinary activation. This applies to a native instance, not a CCW's outer.
        val inner = result.inner.asRawAddress()
        val instance = try {
            InspectableReference(result.instance, defaultInterfaceId, marshalingType)
        } catch (error: Throwable) {
            if (!PlatformAbi.isNull(inner)) WinRTPlatformApi.releaseRaw(inner)
            throw error
        }
        return try {
            if (!PlatformAbi.isNull(inner)) WinRTPlatformApi.releaseRaw(inner)
            if (instance.hasEmbeddedOwner) {
                val tracker = tryQueryComInterface(result.instance.asRawAddress(), IID.IReferenceTracker)
                if (!PlatformAbi.isNull(tracker)) instance.comPtr.consumeActivationTracker(tracker)
                instance
            } else initializeComposableReference(instance)
        } catch (error: Throwable) {
            instance.close()
            throw error
        }
    }

    fun registerComposableWrapper(
        value: Any,
        instance: IInspectableReference,
    ) {
        registerRuntimeClassWrapper(value, instance)
    }

    fun createCCWForObject(
        value: Any,
        interfaceId: Guid? = null,
        declaredReferenceArrayElementType: KClass<*>? = null,
    ): ComObjectReference {
        ensureInspectableProjectionInteropRegistered()
        WinRTBorrowedReferenceSupport.tryGetReference(value, interfaceType = null)?.let { reference ->
            return copyComReference(reference, interfaceId ?: reference.interfaceId)
        }

        return withProjectedOrCachedCcw(value, interfaceId, declaredReferenceArrayElementType, { it }) { cache, key ->
            cache.createReference(key, interfaceId, value)
        }
    }

    internal fun acquireOwnedCcwForObject(
        value: Any,
        interfaceId: Guid?,
        declaredReferenceArrayElementType: KClass<*>? = null,
    ): RawAddress {
        WinRTBorrowedReferenceSupport.tryGetReference(value, interfaceType = null)?.let { reference ->
            return reference.acquireOwnedInterfaceAbi(interfaceId ?: reference.interfaceId)
        }
        ensureInspectableProjectionInteropRegistered()
        return withProjectedOrCachedCcw(value, interfaceId, declaredReferenceArrayElementType, { it.useAndGetRef() }) { cache, key ->
            cache.acquireOwnedAbi(key, interfaceId, value)
        }
    }

    private inline fun <T> withProjectedOrCachedCcw(
        value: Any,
        interfaceId: Guid?,
        declaredReferenceArrayElementType: KClass<*>?,
        projected: (ComObjectReference) -> T,
        cached: (CachedCcwHosts, CcwMetadataKey) -> T,
    ): T {
        tryCreateComposableCCWForObject(value, interfaceId)?.let { return projected(it) }
        val key = ccwMetadataKey(declaredReferenceArrayElementType.takeIf { value is Array<*> })
        return cached(cachedCcwHosts(value, key, allowCompact = true), key)
    }

    // A tracker target belongs to a full managed host, even when the proxy
    // already exposes a projected or compact ABI for ordinary calls.
    internal fun acquireReferenceTrackerTargetForObject(value: Any): RawAddress =
        cachedCcwHosts(value, defaultCcwMetadataKey).getOrCreate(defaultCcwMetadataKey, value)
            .acquireCachedAbi(IID.IReferenceTrackerTarget, value)

    @PublishedApi
    internal fun createCCWForObjectForMarshaling(
        value: Any,
        interfaceId: Guid,
        declaredReferenceArrayElementType: KClass<*>? = null,
    ): WinRTProjectionMarshaler =
        createCCWForObjectForMarshaling(value, interfaceId, declaredReferenceArrayElementType, callScoped = false)

    internal fun createCCWForObjectForMarshaling(
        value: Any,
        interfaceId: Guid,
        declaredReferenceArrayElementType: KClass<*>?,
        callScoped: Boolean,
    ): WinRTProjectionMarshaler =
        withMarshalingTarget(value, { interfaceId }, declaredReferenceArrayElementType,
            fromMarshaler = { it },
            allowCompact = callScoped,
            fromCache = { cache, key -> cache.createMarshaler(key, interfaceId, value, callScoped) },
        )

    // ManagedWeakReference.Resolve returns one independently owned reference. A local CCW
    // can establish that ownership directly, without an intermediate guarded call lease.
    internal fun acquireOwnedCcwForMarshaling(value: Any, iidLow: Long, iidHigh: Long): RawAddress {
        // Resolve already holds the live target. Only ordinary managed identities
        // publish compact owners. The platform lock checks retirement again
        // before retaining the requested tear-off.
        val slot = (value as? WinRTManagedProjectionLifetimeOwner)?.winRTReadManagedProjectionBinding()
        if (slot is CompactCallOwner && slot.registered) {
            val pointer = slot.tryAcquireOwnedAbi(iidLow, iidHigh, value)
            if (pointer != RawAddress.Null) return pointer
        }
        return acquireOtherOwnedCcw(value, iidLow, iidHigh)
    }

    @RetainNativeEntry @NoNativeInline
    private fun acquireOtherOwnedCcw(value: Any, iidLow: Long, iidHigh: Long): RawAddress =
        withMarshalingTarget(value, { Guid.fromAbiWords(iidLow, iidHigh) }, declaredReferenceArrayElementType = null,
            fromMarshaler = { it.acquireOwnedAbiAndClose() },
            fromCache = { cache, key ->
                // Resolve has already recovered a live managed target. Its default
                // compact CCW can transfer a prepared interface before host adoption.
                if (useCompactManagedCcwOwner) {
                    val pointer = cache.tryAcquireCompactAbi(iidLow, iidHigh, value)
                    if (pointer != RawAddress.Null) return@withMarshalingTarget pointer
                }
                val host = cache.getOrCreate(key, value)
                if (host.state.borrowReady) {
                    // Match the guarded lease: only an interface in this host's prepared shape is local.
                    val abi = RawAddress(host.interfacePointerValueByAbiWords(iidLow, iidHigh))
                    if (PlatformAbi.isNull(abi)) throw WinRTUnsupportedOperationException(
                        "Managed COM object does not implement interface '${Guid.fromAbiWords(iidLow, iidHigh)}'.",
                        KnownHResults.E_NOINTERFACE,
                    )
                    host.retainReferenceForKnownManagedValue(value)
                    abi
                } else {
                    host.acquireCachedAbi(Guid.fromAbiWords(iidLow, iidHigh), value)
                }
            },
        )

    internal fun tryAcquireReusableWeakReference(
        target: Any,
        createSlot: (Any) -> ManagedWeakReferenceSlot,
    ): RawAddress {
        if (target !is WinRTManagedProjectionLifetimeOwner) return RawAddress.Null
        return cachedCcwHostsOrNull(target)?.acquireWeakReferenceSlot(target, createSlot) ?: RawAddress.Null
    }

    private inline fun <R> withMarshalingTarget(
        value: Any,
        requestedId: () -> Guid,
        declaredReferenceArrayElementType: KClass<*>?,
        fromMarshaler: (WinRTProjectionMarshaler) -> R,
        allowCompact: Boolean = false,
        fromCache: (CachedCcwHosts, CcwMetadataKey) -> R,
    ): R {
        tryMarshalExistingIdentity(value, requestedId)?.let { return fromMarshaler(it) }
        val effectiveElementType = declaredReferenceArrayElementType.takeIf { value is Array<*> }
        val metadataKey = ccwMetadataKey(effectiveElementType)
        cachedCcwHostsOrNull(value)?.let { cache ->
            if (cache.contains(metadataKey)) return fromCache(cache, metadataKey)
        }
        val interfaceId = requestedId()
        ensureInspectableProjectionInteropRegistered()
        val projected = tryCreateComposableCCWForObject(value, interfaceId)
        if (projected != null) return fromMarshaler(WinRTProjectionMarshaler.owned(projected))
        // We already probed this owner's binding. Recheck the canonical identity
        // under its lock in case registration or a concurrent caller published it.
        val hosts = if (value is WinRTManagedProjectionLifetimeOwner) {
            getOrCreateOwnedHosts(value, metadataKey, allowCompact, interfaceId)
        } else cachedCcwHosts(value, metadataKey, allowCompact, interfaceId)
        return fromCache(hosts, metadataKey)
    }

    private inline fun tryMarshalExistingIdentity(value: Any, requestedId: () -> Guid): WinRTProjectionMarshaler? {
        // CsWinRT unwraps an existing native identity before considering a CCW. A different
        // IID needs one owned QI result; the borrowed reference already protects that call.
        WinRTBorrowedReferenceSupport.tryGetReference(value, interfaceType = null)?.let { borrowed ->
            val interfaceId = requestedId()
            val reference = if (interfaceId == borrowed.interfaceId) {
                cloneComReference(borrowed)
            } else {
                borrowed.queryInterface(interfaceId).getOrThrow()
            }
            return WinRTProjectionMarshaler.owned(reference)
        }

        return (value as? WinRTComposableObject)
            ?.winRTComposableObjectReference
            ?.let { composable ->
                val interfaceId = requestedId()
                // CsWinRT MarshalInspectable.CreateMarshaler2 must expose the
                // managed controlling identity for a derived class. NativeObject
                // is its nondelegating inner, reserved for inherited ABI calls.
                if (interfaceId == IID.IInspectable || interfaceId == IID.IUnknown) {
                    return WinRTProjectionMarshaler.owned(composable.outer.queryInterface(interfaceId).getOrThrow())
                }
                // Public inherited interfaces are implemented by the composed
                // native identity.  Keep the managed outer lease as a fallback
                // for authored override interfaces only.
                composable.tryCreateNativeCallMarshaler(interfaceId)
                    ?: composable.tryCreateStaticCallLease(interfaceId, value)
            }
    }

    // Foreign and composable identities retain their original marshaler until the AddRef succeeds.
    private fun WinRTProjectionMarshaler.acquireOwnedAbiAndClose(): RawAddress {
        var owned = RawAddress.Null
        return try {
            use { marshaler ->
                WinRTPlatformApi.addRefRaw(marshaler.abi)
                owned = marshaler.abi
            }
            owned
        } catch (error: Throwable) {
            if (!PlatformAbi.isNull(owned)) {
                runCatching { disposeComAbi(owned) }.exceptionOrNull()?.let(error::addSuppressed)
            }
            throw error
        }
    }

    @PublishedApi
    internal fun tryBorrowCachedCCWForObjectForMarshaling(
        value: Any,
        interfaceId: Guid,
    ): RawAddress =
        cachedCcwHostsOrNull(value)?.tryBorrowAbi(interfaceId)
            ?: RawAddress.Null

    @PublishedApi
    internal fun tryAcquireCachedCCWCallLease(
        value: Any,
        interfaceId: Guid,
    ): WinRTProjectionMarshaler? =
        cachedCcwHostsOrNull(value)?.tryAcquireCallLease(value, interfaceId)

    private fun WinRTInspectableComObject.acquireCachedAbi(interfaceId: Guid, value: Any): RawAddress {
        val owned = acquireReference(interfaceId, value)
        if (!state.borrowReady) withProjectionFailureCleanup(owned) { releaseInitialReference() }
        return owned
    }

    @OptIn(ExperimentalAtomicApi::class)
    private fun cachedCcwHosts(
        value: Any,
        initialMetadataKey: CcwMetadataKey,
        allowCompact: Boolean = false,
        firstInterfaceId: Guid? = null,
    ): CachedCcwHosts {
        if (value is WinRTManagedProjectionLifetimeOwner) {
            return cachedCcwHostsOrNull(value)
                ?: getOrCreateOwnedHosts(value, initialMetadataKey, allowCompact, firstInterfaceId)
        }
        val state = (value as? WinRTManagedProjectionStateAccess)?.winRTManagedProjectionState()
            ?: return ccwHostCache.getOrPut(value) { newCachedCcwHosts(initialMetadataKey, value) }
        return cachedCcwHostsWithWeakIdentity(value, state, initialMetadataKey)
    }

    // Native references and composed wrappers must go through their normal
    // identity selection before a managed cache can be created.
    @OptIn(ExperimentalAtomicApi::class)
    internal fun beginOwnedCall(value: WinRTManagedProjectionLifetimeOwner, slot: Any?, iid: Guid): ManagedProjectionCall? {
        if (slot is CachedCcwHosts && slot.isLive(ccwHostCacheGeneration.load())) {
            return if (slot is CompactCallOwner) slot.beginCall(iid) else slot.tryAcquireCallLease(value, iid)
        }
        if (slot is WinRTManagedProjectionState) {
            slot.tryAcquireCallLease(value, iid)?.let { return it }
            if (slot.snapshot() != null) return null
        }
        if (!useCompactManagedCcwOwner) return null
        ensureInspectableProjectionInteropRegistered()
        val cache = getOrCreateOwnedHosts(value, defaultCcwMetadataKey, true, iid)
        return if (cache is CompactCallOwner) cache.beginCall(iid) else cache.tryAcquireCallLease(value, iid)
    }

    @Suppress("NOTHING_TO_INLINE")
    private inline fun getOrCreateOwnedHosts(
        value: WinRTManagedProjectionLifetimeOwner,
        initialMetadataKey: CcwMetadataKey,
        allowCompact: Boolean,
        firstInterfaceId: Guid?,
    ): CachedCcwHosts {
        if (allowCompact && initialMetadataKey.isDefault && useCompactManagedCcwOwner &&
            value is WinRTCompiledProjectionLifetimeOwner && value.winRTReadManagedProjectionBinding() == null
        ) {
            tryPublishFreshCompactOwner(value, firstInterfaceId)?.let { return it }
        }
        return lockedOwnedHosts(value, initialMetadataKey, allowCompact, firstInterfaceId)
    }

    @OptIn(ExperimentalAtomicApi::class)
    private fun tryPublishFreshCompactOwner(
        value: WinRTCompiledProjectionLifetimeOwner, firstInterfaceId: Guid?,
    ): CompactCallOwner? {
        // Only immutable layouts can be speculatively constructed. A user factory
        // must run exactly once, and a Cleaner must be attached under the owner lock.
        if (value is WinRTComposableObject || value is IWinRTObject ||
            value is ComObjectReference || value is WinRTProjectedDelegate
        ) return null
        val epoch = ccwHostCacheGeneration.load()
        val definition = CcwFactoryRegistry.findRegistration(value).augmentedStaticDefinition ?: return null
        val fresh = createCompactManagedCcwOwner(value, definition, firstInterfaceId) ?: return null
        fresh.generation = epoch
        var linked = false
        try {
            val registration = createManagedProjectionCcwFinalizationRegistration(value, fresh)
            ManagedProjectionCcwRegistry.register(fresh, registration)
            linked = true
            if (value.winRTCompareAndSetManagedProjectionBinding(null, fresh)) {
                return fresh
            }
        } catch (failure: Throwable) {
            rollbackCompactOwner(fresh, linked)
            throw failure
        }
        rollbackCompactOwner(fresh, true)
        return null
    }

    @RetainNativeEntry @NoNativeInline
    private fun rollbackCompactOwner(fresh: CompactCallOwner, linked: Boolean) {
        if (linked) ManagedProjectionCcwRegistry.release(fresh) else fresh.releaseCacheRoots()
    }

    @OptIn(ExperimentalAtomicApi::class)
    private fun lockedOwnedHosts(
        value: WinRTManagedProjectionLifetimeOwner, initialMetadataKey: CcwMetadataKey,
        allowCompact: Boolean, firstInterfaceId: Guid?,
    ): CachedCcwHosts {
        return withObjectReferenceLock(value) {
            val currentGeneration = ccwHostCacheGeneration.load()
            var slot = value.winRTReadManagedProjectionBinding()
            // A noncompact request can race a compact publisher that never takes
            // this lock. Reserve the state before invoking any factory or Cleaner.
            if (slot == null && value is WinRTCompiledProjectionLifetimeOwner) {
                val reserved = WinRTManagedProjectionState()
                slot = if (value.winRTCompareAndSetManagedProjectionBinding(null, reserved)) reserved
                    else value.winRTReadManagedProjectionBinding()
            }
            if (slot is CachedCcwHosts && slot.isLive(currentGeneration)) return@withObjectReferenceLock slot
            val state = slot as? WinRTManagedProjectionState
            state?.ownedBinding?.let { current ->
                if ((current.cache as CachedCcwHosts).isLive(currentGeneration)) {
                    state.publish(current)
                    return@withObjectReferenceLock current.cache
                }
            }
            val cachedHosts = newCachedCcwHosts(initialMetadataKey, value, allowCompact, firstInterfaceId)
            var registered = false
            try {
                cachedHosts.generation = currentGeneration
                val binding = state?.let {
                    cachedHosts.attachProjectionState(it)
                    WinRTManagedProjectionStateBinding(currentGeneration, cachedHosts)
                }
                val registration = createManagedProjectionCcwFinalizationRegistration(value, cachedHosts)
                ManagedProjectionCcwRegistry.register(cachedHosts, registration)
                registered = true
                value.winRTAttachManagedProjectionFinalization(registration)
                if (state != null) {
                    state.ownedBinding = binding
                    state.publish(binding)
                    if (!cachedHosts.registered) state.detachBinding(cachedHosts)
                } else value.winRTWriteManagedProjectionBinding(cachedHosts)
                cachedHosts
            } catch (failure: Throwable) {
                if (registered) ManagedProjectionCcwRegistry.release(cachedHosts)
                else cachedHosts.releaseCacheRoots()
                throw failure
            }
        }
    }

    @OptIn(ExperimentalAtomicApi::class)
    private fun cachedCcwHostsWithWeakIdentity(
        value: Any,
        state: WinRTManagedProjectionState,
        initialMetadataKey: CcwMetadataKey,
    ): CachedCcwHosts {
        while (true) {
            val generation = ccwHostCacheGeneration.load()
            val current = state.snapshot()
            if (current != null && current.generation == generation) {
                return current.cache as CachedCcwHosts
            }
            if (ccwHostCacheGeneration.load() != generation) {
                continue
            }
            val cachedHosts = ccwHostCache.getOrPut(value) { newCachedCcwHosts(initialMetadataKey, value) }
            val newBinding = WinRTManagedProjectionStateBinding(generation, cachedHosts)
            if (state.publishIfCurrent(current, newBinding)) {
                cachedHosts.attachProjectionState(state)
                return cachedHosts
            }
        }
    }

    @OptIn(ExperimentalAtomicApi::class)
    private fun cachedCcwHostsOrNull(value: Any): CachedCcwHosts? {
        val state = if (value is WinRTManagedProjectionLifetimeOwner) {
            when (val slot = value.winRTReadManagedProjectionBinding()) {
                is CachedCcwHosts -> return slot.takeIf { it.isLive(ccwHostCacheGeneration.load()) }
                is WinRTManagedProjectionState -> slot
                else -> return null
            }
        } else (value as? WinRTManagedProjectionStateAccess)?.winRTManagedProjectionState()
        if (state != null) {
            // This is an optional fast lookup. An unpublished binding may miss even if another
            // caller has already created the host; cachedCcwHosts still resolves that miss through
            // its canonical identity storage, matching CsWinRT ComWrapperCache.GetValue.
            // A new managed object needs no weak lookup before authoritative creation.
            val generation = ccwHostCacheGeneration.load()
            return state.snapshot()
                ?.takeIf { binding -> binding.generation == generation }
                ?.let { binding -> binding.cache as CachedCcwHosts }
        }
        return ccwHostCache[value]
    }

    private fun ccwMetadataKey(declaredReferenceArrayElementType: KClass<*>?): CcwMetadataKey =
        declaredReferenceArrayElementType?.let(::CcwMetadataKey) ?: defaultCcwMetadataKey

    fun createCCWForActivationFactory(
        factory: WinRTActivationFactory,
        factoryInterfaces: List<WinRTInspectableInterfaceDefinition> = emptyList(),
        interfaceId: Guid = IID.IActivationFactory,
    ): ComObjectReference {
        val definition = WinRTActivationFactorySupport.createCcwDefinition(factory, factoryInterfaces)
        val host = WinRTInspectableComObject(
            interfaceDefinitions = definition.interfaceDefinitions,
            hiddenInterfaceDefinitions = definition.hiddenInterfaceDefinitions,
            defaultInterfaceId = definition.defaultInterfaceId,
            runtimeClassName = definition.runtimeClassName,
            managedValue = factory,
            queryInterfaceFallback = null,
            shapeCacheKey = definition,
        )
        return host.createCachedReference(interfaceId)
    }

    private fun createCachedCcwHost(
        value: Any,
        definition: WinRTCcwDefinition,
        retainIdleHost: Boolean,
        removeFromCache: ((Any?) -> Unit)? = null,
    ): WinRTInspectableComObject {
        val composableInnerReference = (value as? WinRTComposableObject)
            ?.winRTComposableObjectReference
            ?.inner
        val retainCacheRoot =
            retainIdleHost && composableInnerReference == null &&
                definition.supportsWeakManagedValue
        val host = WinRTInspectableComObject(
            interfaceDefinitions = definition.interfaceDefinitions,
            hiddenInterfaceDefinitions = definition.hiddenInterfaceDefinitions,
            defaultInterfaceId = definition.defaultInterfaceId,
            runtimeClassName = definition.runtimeClassName,
            managedValue = value,
            weakManagedValue = retainCacheRoot,
            queryInterfaceFallback = definition.queryInterfaceFallback?.let { fallback ->
                { requestedInterfaceId ->
                    fallback(value, requestedInterfaceId)?.takeUnless(PlatformAbi::isNull)
                }
            },
            initialQueryInterfaceForwardTarget = composableInnerReference,
            cleanupAction = removeFromCache,
            shapeCacheKey = definition,
        )
        return host
    }

    private fun WinRTInspectableComObject.createCachedReference(
        interfaceId: Guid,
    ): ComObjectReference {
        val reference = createReference(interfaceId)
        if (!state.borrowReady) {
            releaseInitialReference()
        }
        return reference
    }

    private fun WinRTInspectableComObject.createCachedReference(
        interfaceId: Guid,
        identityVerifiedManagedValue: Any,
    ): ComObjectReference {
        val reference = createReferenceForKnownManagedValue(interfaceId, identityVerifiedManagedValue)
        if (!state.borrowReady) {
            releaseInitialReference()
        }
        return reference
    }

    private fun WinRTInspectableComObject.createCachedMarshaler(
        interfaceId: Guid,
        identityVerifiedManagedValue: Any,
        callScoped: Boolean,
    ): WinRTProjectionMarshaler {
        if (state.borrowReady) {
            return if (callScoped) {
                tryAcquireStaticCallLease(interfaceId, identityVerifiedManagedValue)
                    ?: throw WinRTUnsupportedOperationException(
                        "Managed COM object does not implement interface '$interfaceId'.",
                        KnownHResults.E_NOINTERFACE,
                    )
            } else {
                createStaticCallLease(interfaceId, identityVerifiedManagedValue)
            }
        }

        val abi = acquireReference(interfaceId, identityVerifiedManagedValue)
        releaseInitialReference()
        return WinRTProjectionMarshaler.managed(abi, this)
    }

    private fun WinRTInspectableComObject.tryBorrowCachedAbi(interfaceId: Guid): RawAddress =
        if (state.borrowReady) tryBorrowCachedInterfacePointer(interfaceId) else RawAddress.Null

    private fun WinRTInspectableComObject.tryAcquireCachedCallLease(
        interfaceId: Guid,
        identityVerifiedManagedValue: Any,
    ): WinRTProjectionMarshaler? =
        if (state.borrowReady) {
            tryAcquireStaticCallLease(interfaceId, identityVerifiedManagedValue)
        } else {
            null
        }

    private fun tryCreateComposableCCWForObject(
        value: Any,
        interfaceId: Guid?,
    ): ComObjectReference? {
        val composableReference = (value as? WinRTComposableObject)
            ?.winRTComposableObjectReference
            ?: return null
        val outerReference = composableReference.outer
        traceCcw {
            "create composable CCW value=${value::class.qualifiedName} requested=$interfaceId " +
                "outer=${outerReference.interfaceId} instance=${composableReference.instance.interfaceId}"
        }
        return if (interfaceId == null || interfaceId == outerReference.interfaceId) {
            traceCcw { "create composable CCW using outer" }
            cloneComReference(outerReference)
        } else if (interfaceId == IID.IInspectable || interfaceId == IID.IUnknown) {
            outerReference.queryInterface(interfaceId).getOrThrow()
        } else {
            // A derived WinRT class is aggregated over the native composed
            // identity. Public SDK base interfaces must be queried from that identity;
            // the managed outer host only carries authored override interfaces.
            composableReference.tryCreateNativeCallReference(interfaceId)
                ?: throw WinRTUnsupportedOperationException(
                    "Composable CCW does not implement interface '$interfaceId'.",
                    KnownHResults.E_NOINTERFACE,
                )
        }
    }

    fun detachCCWForObject(
        value: Any?,
        interfaceId: Guid? = null,
    ): RawAddress {
        if (value == null) {
            return PlatformAbi.nullPointer
        }
        val winRTObject = value as? IWinRTObject
        if (winRTObject != null && winRTObject.hasUnwrappableNativeObject) {
            val nativeObject = winRTObject.nativeObject
            return nativeObject.acquireOwnedInterfaceAbi(interfaceId ?: nativeObject.interfaceId)
        }
        detachComposableCCWForObject(value, interfaceId)?.let { return it }
        traceCcw { "detach CCW value=${value::class.qualifiedName} requested=$interfaceId" }
        return acquireOwnedCcwForObject(value, interfaceId)
    }

    private fun detachComposableCCWForObject(
        value: Any,
        interfaceId: Guid?,
    ): RawAddress? {
        val composableReference = (value as? WinRTComposableObject)
            ?.winRTComposableObjectReference
            ?: return null
        val outerReference = composableReference.outer
        val detachedPointer = if (interfaceId == null || interfaceId == outerReference.interfaceId) {
            outerReference.acquireOwnedPointer().asRawAddress()
        } else {
            queryInterfacePointerForAbi(outerReference, interfaceId)
        } ?: throw WinRTUnsupportedOperationException(
            "Composable CCW does not implement interface '$interfaceId'.",
            KnownHResults.E_NOINTERFACE,
        )
        traceCcw {
            "detach composable CCW value=${value::class.qualifiedName} requested=$interfaceId " +
                "pointer=${PlatformAbi.pointerKey(detachedPointer)}"
        }
        return detachedPointer
    }

    fun createComposableCCWForObject(
        value: Any,
        outerInterfaceId: Guid? = null,
        createInstance: (baseInterface: RawAddress, innerOut: RawAddress, instanceOut: RawAddress) -> Int,
    ): WinRTComposableObjectReference =
        createComposableCCWForObject(value, outerInterfaceId, null, createInstance)

    fun createComposableCCWForObject(
        value: Any,
        outerInterfaceId: Guid? = null,
        createInstance: (baseInterface: RawAddress) -> WinRTComposableFactoryResult,
    ): WinRTComposableObjectReference =
        createComposableCCWForObject(
            value = value,
            outerInterfaceId = outerInterfaceId,
            instanceInterfaceId = null,
            createInstance = createInstance,
        )

    fun createComposableCCWForObject(
        value: Any,
        outerInterfaceId: Guid?,
        instanceInterfaceId: Guid? = null,
        createInstance: (baseInterface: RawAddress, innerOut: RawAddress, instanceOut: RawAddress) -> Int,
    ): WinRTComposableObjectReference =
        createComposableCCWForObject(value, outerInterfaceId, instanceInterfaceId) { baseInterface ->
            PlatformAbi.confinedScope().use { scope ->
                val innerOut = PlatformAbi.allocatePointerSlot(scope)
                val instanceOut = PlatformAbi.allocatePointerSlot(scope)
                HResult(createInstance(baseInterface, innerOut, instanceOut)).requireSuccess()
                WinRTComposableFactoryResult(
                    inner = (PlatformAbi.readPointer(innerOut)).asRawComPtr(),
                    instance = (PlatformAbi.readPointer(instanceOut)).asRawComPtr(),
                )
            }
        }

    @OptIn(ExperimentalAtomicApi::class)
    fun createComposableCCWForObject(
        value: Any,
        outerInterfaceId: Guid?,
        instanceInterfaceId: Guid? = null,
        createInstance: (baseInterface: RawAddress) -> WinRTComposableFactoryResult,
    ): WinRTComposableObjectReference {
        ensureInspectableProjectionInteropRegistered()
        val definition = createCcwDefinition(value)
        var innerReference: IInspectableReference? = null
        var composedReference: IInspectableReference? = null
        var nativeLifetime: WinRTNativeObjectLifetime? = null
        // Successful outputs own independent references even when their addresses coincide.
        // A synthetic aggregate's instance stays borrowed unless its IUnknown proves delegation.
        var pendingInner = RawAddress.Null
        var pendingProjection = RawAddress.Null
        var factoryInstanceToRelease = RawAddress.Null
        var constructionFailure: Throwable? = null
        lateinit var host: WinRTInspectableComObject
        host = WinRTInspectableComObject(
            interfaceDefinitions = definition.interfaceDefinitions,
            hiddenInterfaceDefinitions = definition.hiddenInterfaceDefinitions,
            defaultInterfaceId = definition.defaultInterfaceId,
            runtimeClassName = definition.runtimeClassName,
            managedValue = value,
            weakManagedValue = true,
            // This outer is published to native code without a borrowed-call
            // boundary. Its first external AddRef must pin the managed page.
            borrowReady = false,
            queryInterfaceFallback = definition.queryInterfaceFallback?.let { fallback ->
                { requestedInterfaceId ->
                    host.managedValue?.let { managed -> fallback(managed, requestedInterfaceId) }
                        ?.takeUnless(PlatformAbi::isNull)
                }
            },
            shapeCacheKey = definition,
        )
        val isAggregation = outerInterfaceId != null
        var outerReference: ComObjectReference? = null
        return try {
            // Every augmented CCW layout has a local IInspectable slot. Keep its +1
            // across the synchronous factory call, then return it on the same thread.
            val base = host.tryAcquireInspectableReference(value)
            if (PlatformAbi.isNull(base)) throw WinRTObjectDisposedException("Managed COM host is already closed.")
            val factoryResult = try {
                createInstance(base).also { result ->
                    pendingInner = result.inner.asRawAddress()
                    if (!isAggregation) factoryInstanceToRelease = result.instance.asRawAddress()
                }
            } finally {
                host.releaseKnownLocalReference()
            }
            val innerPointer = pendingInner
            if (!PlatformAbi.isNull(innerPointer)) {
                host.registerExternalPointerAlias(innerPointer)
            }
            val instancePointer = factoryResult.instance.asRawAddress()
            if (PlatformAbi.isNull(instancePointer)) {
                throw WinRTUnsupportedOperationException(
                    "Composable factory returned a null instance pointer.",
                    KnownHResults.E_POINTER,
                )
            }
            host.registerExternalPointerAlias(instancePointer)
            val outerPointer = host.borrowCachedInterfacePointer(IID.IUnknown)
            val instanceIdentity = when {
                !isAggregation -> 0L
                instancePointer == outerPointer -> outerPointer.value
                else -> factoryInstanceIdentity(instancePointer)
            }
            if (instanceIdentity == outerPointer.value) {
                factoryInstanceToRelease = instancePointer
                require(!PlatformAbi.isNull(innerPointer)) { "Composable aggregation requires a non-null inner pointer." }
                pendingInner = RawAddress.Null // create consumes the inner even on failure.
                nativeLifetime = WinRTNativeObjectLifetime.create(innerPointer.asRawComPtr(), host::close)
            }
            val requestedInstanceInterfaceId = instanceInterfaceId ?: definition.defaultInterfaceId
            val projectedInstancePointer =
                if (isAggregation) {
                    instancePointer
                } else {
                    queryInterfacePointerForComposableInstance(instancePointer, requestedInstanceInterfaceId)
                        .also { pendingProjection = it }
                }
            if (projectedInstancePointer != instancePointer) {
                host.registerExternalPointerAlias(projectedInstancePointer)
            }
            val referenceTrackerProbePointer =
                if (!PlatformAbi.isNull(innerPointer)) innerPointer else projectedInstancePointer
            val isReferenceTrackerObject = hasReferenceTracker(referenceTrackerProbePointer)
            val isAggregatedReferenceTrackerObject =
                !PlatformAbi.isNull(innerPointer) && isReferenceTrackerObject
            innerReference = if (PlatformAbi.isNull(innerPointer)) {
                null
            } else if (nativeLifetime != null) {
                IInspectableReference(ComPtr.create(
                    raw = innerPointer.asRawComPtr(), interfaceId = IID.IInspectable,
                    ownershipMode = ComOwnershipMode.Borrowed, isAggregated = true,
                    nativeObjectLifetime = nativeLifetime,
                ))
            } else {
                IInspectableReference(
                    innerPointer.asRawComPtr(),
                    IID.IInspectable,
                    preventReleaseOnDispose = isAggregatedReferenceTrackerObject,
                    isAggregated = isAggregation,
                )
            }
            pendingInner = RawAddress.Null
            if (nativeLifetime != null && isReferenceTrackerObject) {
                nativeLifetime.initializeReferenceTracker(requireNotNull(innerReference).comPtr)
            }
            host.setQueryInterfaceForwardTarget(innerReference, weak = true)
            // The page borrows its own CCW; only references crossing the ABI own
            // an AddRef on the outer. A self-owned outer would keep the page alive.
            outerReference = ComObjectReference(ComPtr.create(
                raw = outerPointer.asRawComPtr(),
                interfaceId = host.primaryInterfaceId, ownershipMode = ComOwnershipMode.Borrowed,
                trackContext = false, nativeObjectLifetime = nativeLifetime,
            ))
            val completedComposedReference = if (nativeLifetime != null) {
                IInspectableReference(ComPtr.create(
                    raw = projectedInstancePointer.asRawComPtr(), interfaceId = requestedInstanceInterfaceId,
                    ownershipMode = ComOwnershipMode.Borrowed, isAggregated = true,
                    nativeObjectLifetime = nativeLifetime,
                ))
            } else IInspectableReference(
                projectedInstancePointer.asRawComPtr(),
                requestedInstanceInterfaceId,
                preventReleaseOnDispose = isAggregation || isAggregatedReferenceTrackerObject,
            )
            composedReference = completedComposedReference
            pendingProjection = RawAddress.Null
            if (!isAggregation) {
                if (isReferenceTrackerObject) initializeComposableReference(completedComposedReference)
                // A QI can return a different tear-off. The factory's original interface
                // may disappear on Release, even while the composed identity stays alive.
                if (instancePointer != projectedInstancePointer && instancePointer != innerPointer) {
                    host.retireExternalPointerAlias(instancePointer)
                }
                factoryInstanceToRelease = RawAddress.Null
                WinRTPlatformApi.releaseRaw(instancePointer)
            }
            val projectedReference = if (isAggregation) {
                requireNotNull(innerReference) {
                    "Composable aggregation requires the factory to return a non-null inner pointer."
                }
            } else {
                completedComposedReference
            }
            WinRTComposableObjectReference(
                instance = projectedReference,
                inner = innerReference,
                composed = completedComposedReference.takeUnless { it === projectedReference },
                outer = requireNotNull(outerReference),
                isAggregatedReferenceTrackerObject = isAggregatedReferenceTrackerObject,
                outerHost = host,
                // The native owner's release callback closes the CCW after the
                // inner and tracker are released in their original apartment.
                cleanup = if (nativeLifetime == null) host::close else ({}),
                managedValue = value,
            ).also { reference ->
                val weakOwner = PlatformManagedWeakReference(reference)
                registeredComposableReferences.getOrPut(value) { AtomicReference(weakOwner) }.store(weakOwner)
                if (innerPointer != projectedInstancePointer) {
                    registerObjectForComInterface(value, innerPointer, retainUnownedReference = false)
                }
                val identity = if (instanceIdentity != 0L) instanceIdentity else rcwCacheKey(projectedInstancePointer)
                publishRcw(value, identity, PlatformAbi.pointerKey(projectedInstancePointer))
            }
        } catch (failure: Throwable) {
            constructionFailure = failure
            failure.attemptRelease { host.clearExternalPointerAliases() }
            failure.releaseComposablePart(composedReference, pendingProjection)
            if (!isAggregation) {
                failure.releaseComposablePart(null, factoryInstanceToRelease)
                factoryInstanceToRelease = RawAddress.Null
            }
            failure.releaseComposablePart(innerReference, pendingInner)
            failure.releaseComposablePart(outerReference)
            if (nativeLifetime == null) failure.releaseComposablePart(host)
            throw failure
        } finally {
            val failure = constructionFailure
                .releaseComposablePart(null, factoryInstanceToRelease)
                .releaseComposablePart(nativeLifetime)
            winRTKeepAlive(value)
            if (constructionFailure == null && failure != null) throw failure
        }
    }

    // Before attachment the factory owns a raw slot. Afterwards only the owner may close it.
    private fun Throwable?.releaseComposablePart(owner: AutoCloseable?, pending: RawAddress = RawAddress.Null): Throwable? =
        attemptRelease { if (owner == null) disposeComAbi(pending) else owner.close() }

    // A synthetic factory can return a separate identity. Only S_OK proves
    // delegation. Keep the key while the caller still owns the instance.
    private fun factoryInstanceIdentity(instance: RawAddress): Long =
        withQueryInterfaceResult(instance, IID.IUnknown) { hr, identity ->
            if (hr != KnownHResults.S_OK.value || PlatformAbi.isNull(identity)) return 0L
            val key = PlatformAbi.pointerKey(identity)
            WinRTPlatformApi.releaseRaw(identity)
            key
        }

    /** Test-only global reset. Callers must ensure no projected call is using a cached ABI. */
    @OptIn(ExperimentalAtomicApi::class)
    fun clearRegistriesForTests() {
        DynamicInspectablePic.clear()
        ReferenceTrackerManager.clearForTests()
        ccwHostCache.clear()
        ManagedProjectionCcwRegistry.clear()
        advanceCcwHostCacheGeneration()
        registeredRcwReferences.clear()
        registeredComposableReferences.clear()
        rcwCache.clear()
        weakHintEpoch = Any()
        hasWrappedManagedProjection = false
        closedInterfaceRcwCache.clear()
        RuntimeRegistryResetSupport.clearForTests()
    }

    @OptIn(ExperimentalAtomicApi::class)
    private fun advanceCcwHostCacheGeneration() {
        while (true) {
            val current = ccwHostCacheGeneration.load()
            if (ccwHostCacheGeneration.compareAndSet(current, current + 1)) {
                return
            }
        }
    }

    internal fun getRuntimeClassNameForNonWinRTTypeFromLookupTable(
        type: KClass<*>,
    ): String? = RuntimeTypeLookupRegistry.getRuntimeClassNameForNonWinRTType(type)

    // The caller owns a live IInspectable in this apartment. Query the default
    // vtable even when its address looks canonical: a class can expose tear-offs.
    private fun createGeneratedSealedRcw(
        factory: GeneratedSealedRuntimeClassFactory,
        inspectable: RawAddress,
        identityKey: Long,
        directKey: Long,
        tryUseCache: Boolean,
        staticType: WinRTTypeHandle? = null,
    ): Any {
        val iid = factory.type.interfaceId
        val defaultPointer = queryOwnedInterface(inspectable, iid)
        return constructSealedRcw(factory, defaultPointer, identityKey, directKey, tryUseCache, staticType)
    }

    @NoNativeInline
    @Suppress("UNCHECKED_CAST")
    private fun <T : IWinRTObject> findFusedManagedValue(pointer: RawAddress, expected: KClass<T>): T? =
        WinRTInspectableComObject.findManagedValue(pointer)?.takeIf { expected.isInstance(it) } as T?

    private fun publishFusedResult(
        pointer: RawAddress, key: Long, direct: Long, construct: FusedRuntimeClassConstructor,
        cache: Boolean, type: WinRTTypeHandle?, expected: KClass<*>? = null,
    ): Any {
        val candidate = withProjectionFailureCleanup(pointer) { construct.construct(pointer.value, false) }
        try {
            if (cache && key == direct) {
                notePublishedIdentity(key, direct)
                if (rcwCache.tryPublishOwnedAgileObject(key, candidate)) return candidate
            }
            return publishFusedResultFallback(candidate, key, direct, cache, type, expected)
        } catch (failure: Throwable) {
            rethrowAfterProjectionCleanup(failure) { candidate.closeFusedEmbeddedIfUnpublished() }
        }
    }

    @NoNativeInline
    private fun publishFusedResultFallback(
        candidate: WinRTObjectBase<*>, key: Long, direct: Long, cache: Boolean, type: WinRTTypeHandle?, expected: KClass<*>?,
    ): Any {
        val winner = publishCacheableRcw(candidate, key, direct, type, expected, discardLoser = cache)
        if (cache && winner !== candidate && !candidate.isObjectDisposed) candidate.closeFusedEmbeddedIfUnpublished()
        return if (cache) winner else candidate
    }

    private fun constructSealedRcw(
        factory: GeneratedSealedRuntimeClassFactory,
        defaultPointer: RawAddress,
        identityKey: Long,
        directKey: Long,
        tryUseCache: Boolean,
        staticType: WinRTTypeHandle?,
    ): Any {
        val iid = factory.type.interfaceId
        val defaultKey = PlatformAbi.pointerKey(defaultPointer)
        val winner = if (factory.fused != null && factory.marshalingType === WinRTObjectReferenceMarshalingType.Agile) {
            publishFusedResult(defaultPointer, identityKey, defaultKey, factory.fused, tryUseCache, if (tryUseCache) staticType else null)
        } else withOwnedDefaultInterface(defaultPointer, iid, factory.marshalingType) { reference ->
            val candidate = factory.construct(reference, false)
            val published = publishCacheableRcw(candidate, identityKey, defaultKey, if (tryUseCache) staticType else null,
                incoming = reference, discardLoser = tryUseCache)
            // Uncached creation returns its fresh wrapper even if another identity won.
            if (tryUseCache) published else candidate
        }
        if (!tryUseCache) return winner
        if (directKey != identityKey && directKey != defaultKey) rcwCache[directKey] = winner
        return winner
    }

    private fun hasReferenceTracker(pointer: RawAddress): Boolean =
        supportsComInterface(pointer, IID.IReferenceTracker)

    private fun queryInterfacePointerForAbi(
        reference: ComObjectReference,
        requestedInterfaceId: Guid,
    ): RawAddress? {
        // Mirrors CsWinRT IObjectReference.TryAs(Guid, out IntPtr) used from ICustomQueryInterface:
        // the QI result is an ABI-owned pointer and must not take the aggregated As<T>() release path.
        return reference.readOwnedAbiResult { pointer ->
            tryQueryOwnedInterface(pointer.asRawAddress(), requestedInterfaceId)
        }.takeUnless(PlatformAbi::isNull)
    }

    private fun queryInterfacePointerForComposableInstance(
        pointer: RawAddress,
        requestedInterfaceId: Guid,
    ): RawAddress {
        val queriedPointer = tryQueryOwnedInterface(pointer, requestedInterfaceId)
        if (PlatformAbi.isNull(queriedPointer)) {
            throw WinRTUnsupportedOperationException(
                "Composable factory instance does not implement interface '$requestedInterfaceId'.",
                KnownHResults.E_NOINTERFACE,
            )
        }
        return queriedPointer
    }

    @PublishedApi
    internal fun rcwCacheKey(pointer: RawAddress): Long = queryComIdentityKey(pointer)

    private fun wrapInspectable(pointer: RawAddress): IInspectableReference? {
        val inspected = tryQueryComInterface(pointer, IID.IInspectable)
        if (PlatformAbi.isNull(inspected)) return null
        return adoptInspectable(inspected)
    }

    private fun adoptInspectable(pointer: RawAddress): IInspectableReference =
        createReferenceForOwnedInterfaceResult(pointer, IID.IInspectable, createReference = ::InspectableReference)

    private fun createCcwDefinition(
        value: Any,
        declaredReferenceArrayElementType: KClass<*>? = null,
        registration: CcwRegistrationResolution = CcwFactoryRegistry.findRegistration(value),
    ): WinRTCcwDefinition {
        registration.augmentedStaticDefinition?.let { definition ->
            traceCcw { "create CCW definition value=${value::class.qualifiedName} source=static-definition" }
            return definition
        }
        registration.sources.takeIf(List<*>::isNotEmpty)?.let { sources ->
            val sourceName = if (registration.staticDefinitions.isNotEmpty()) {
                if (registration.factories.isEmpty()) "static-definition" else "registered-factory-and-static-definition"
            } else {
                "registered-factory"
            }
            traceCcw { "create CCW definition value=${value::class.qualifiedName} source=$sourceName" }
            val definition = if (sources.size == 1) {
                val source = sources.single()
                source.staticDefinition ?: requireNotNull(source.factory).invoke(value)
            } else {
                mergeCcwDefinitions(
                    sources.map { source ->
                        source.staticDefinition ?: requireNotNull(source.factory).invoke(value)
                    },
                )
            }
            return registration.withSyntheticInterfaces(augmentCcwDefinition(definition), value)
        }
        val syntheticDefinition = createSyntheticInspectableCcwDefinition(value, declaredReferenceArrayElementType, registration)
        syntheticDefinition?.let {
            traceCcw { "create CCW definition value=${value::class.qualifiedName} source=synthetic" }
            return registration.augmentUnregisteredDefinition(it)
        }
        traceCcw { "create CCW definition value=${value::class.qualifiedName} source=default-inspectable" }
        return registration.defaultInspectableDefinition(value)
    }

    private fun newCachedCcwHosts(
        initialMetadataKey: CcwMetadataKey,
        value: Any,
        allowCompact: Boolean = false,
        firstInterfaceId: Guid? = null,
    ): CachedCcwHosts {
        val registration = CcwFactoryRegistry.findRegistration(value)
        val definition = if (useCompactManagedCcwOwner && allowCompact && registration.retainIdleHost &&
            initialMetadataKey.isDefault && value is WinRTManagedProjectionLifetimeOwner &&
            value !is WinRTComposableObject && value !is IWinRTObject && value !is ComObjectReference &&
            value !is WinRTProjectedDelegate
        ) createCcwDefinition(value, registration = registration) else null
        if (definition != null) {
            createCompactManagedCcwOwner(value, definition, firstInterfaceId)?.let { return it }
        }
        return CachedCcwHosts(value).apply { initialize(initialMetadataKey, value, registration, definition) }
    }

    internal open class CachedCcwHosts(value: Any) :
        ManagedProjectionCcwCleanup(value as? WinRTManagedProjectionLifetimeOwner), WinRTManagedProjectionAbiSource, CcwEventOwner {
        // Promotion is one-way. A concurrent host removal must follow the host
        // into the promoted state, never replace that state with null.
        private val stateOrHost = atomic<Any?>(null)
        private val slowState get() = stateOrHost.value as? CachedCcwSlowState
        private val defaultHost: WinRTInspectableComObject?
            get() = when (val value = stateOrHost.value) {
                is CachedCcwSlowState -> value.host.value
                else -> value as? WinRTInspectableComObject
            }

        private fun clearHost(): WinRTInspectableComObject? {
            while (true) {
                val value = stateOrHost.value ?: return null
                if (value is CachedCcwSlowState) return value.host.getAndSet(null)
                if (stateOrHost.compareAndSet(value, null)) return value as WinRTInspectableComObject
            }
        }

        protected var lastLease: CompactCallLease?
            get() = slowState?.lastLease
            set(value) { slowStateOrCreate().lastLease = value }

        protected fun readCompactObserver(): Any? = slowState?.compactObserver

        protected fun writeCompactObserver(value: Any?) {
            if (value == null) slowState?.compactObserver = null
            else slowStateOrCreate().compactObserver = value
        }

        fun initialize(key: CcwMetadataKey, value: Any, registration: CcwRegistrationResolution, definition: WinRTCcwDefinition?) {
            val host = createHost(key, value, registration, definition)
            if (key.isDefault) stateOrHost.value = host
            else stateOrHost.value = CachedCcwSlowState(specializedHosts = mutableMapOf(key to host))
        }

        // Written before volatile publication. Registry unlink invalidates even
        // an owner slot retained across a direct registry reset or resurrection.
        var generation: Int = 0
        fun isLive(epoch: Int) = generation == epoch && registered

        fun attachStateView(state: WinRTManagedProjectionState) {
            attachProjectionState(state)
            val binding = WinRTManagedProjectionStateBinding(generation, this)
            state.ownedBinding = binding
            state.publish(binding)
            if (!registered) state.detachBinding(this)
        }

        open fun borrowInspectable(): RawAddress =
            if (registered) tryBorrowAbi(IID.IInspectable) else RawAddress.Null

        fun attachProjectionState(state: WinRTManagedProjectionState) {
            slowStateOrCreate().projectionState = state
        }

        fun contains(metadataKey: CcwMetadataKey): Boolean =
            if (metadataKey.isDefault) defaultHost != null || compactLifetime != null
            else get(metadataKey) != null

        private fun defaultHostOrNull(): WinRTInspectableComObject? =
            defaultHost ?: compactLifetime?.hostOrNull()?.also { host ->
                if (!stateOrHost.compareAndSet(null, host)) slowState?.let { it.host.compareAndSet(null, host) }
            }

        fun tryAcquireCompactAbi(iidLow: Long, iidHigh: Long, value: Any): RawAddress =
            compactLifetime?.tryAcquireOwnedAbi(iidLow, iidHigh, value) ?: RawAddress.Null

        fun createReference(key: CcwMetadataKey, interfaceId: Guid?, value: Any): ComObjectReference {
            if (key.isDefault) compactLifetime?.tryCreateOwnedReference(interfaceId, value)?.let { return it }
            val host = getOrCreate(key, value)
            return host.createCachedReference(interfaceId ?: host.primaryInterfaceId, value)
        }

        fun acquireOwnedAbi(key: CcwMetadataKey, interfaceId: Guid?, value: Any): RawAddress {
            if (key.isDefault) {
                val pointer = compactLifetime?.tryAcquireOwnedAbi(interfaceId, value) ?: RawAddress.Null
                if (pointer != RawAddress.Null) return pointer
            }
            val host = getOrCreate(key, value)
            return host.acquireCachedAbi(interfaceId ?: host.primaryInterfaceId, value)
        }

        fun createMarshaler(
            metadataKey: CcwMetadataKey,
            interfaceId: Guid,
            value: Any,
            callScoped: Boolean,
        ): WinRTProjectionMarshaler {
            if (callScoped && metadataKey.isDefault) {
                compactLifetime?.let { owner ->
                    owner.createScopedMarshaler(interfaceId, value)?.let { return it }
                }
            }
            return getOrCreate(metadataKey, value).createCachedMarshaler(interfaceId, value, callScoped)
        }

        operator fun get(metadataKey: CcwMetadataKey): WinRTInspectableComObject? =
            if (metadataKey.isDefault) {
                defaultHostOrNull()
            } else {
                slowState?.let { state ->
                    state.activeLock?.withLock { state.specializedHosts?.get(metadataKey) }
                }
            }

        fun getOrCreate(
            metadataKey: CcwMetadataKey,
            value: Any,
        ): WinRTInspectableComObject {
            if (metadataKey.isDefault) {
                defaultHostOrNull()?.let { return it }
                if (compactLifetime != null) throw WinRTObjectDisposedException("Managed COM cache has retired.")
            }
            val state = slowStateOrCreate()
            return state.lock.withLock {
                if (metadataKey.isDefault) {
                    defaultHost ?: createHost(metadataKey, value).also { state.host.value = it }
                } else {
                    val hosts = state.specializedHosts
                        ?: mutableMapOf<CcwMetadataKey, WinRTInspectableComObject>().also {
                            state.specializedHosts = it
                        }
                    hosts[metadataKey] ?: createHost(metadataKey, value).also { hosts[metadataKey] = it }
                }
            }
        }

        private fun createHost(
            metadataKey: CcwMetadataKey,
            value: Any,
            registration: CcwRegistrationResolution = CcwFactoryRegistry.findRegistration(value),
            prepared: WinRTCcwDefinition? = null,
        ): WinRTInspectableComObject {
            val definition = prepared ?: createCcwDefinition(value, metadataKey.declaredReferenceArrayElementType, registration)
            return if (metadataKey.isDefault) {
                // The ordinary cache key is fixed. Reuse the host's existing cleanup
                // state slot instead of allocating one capturing callback per CCW.
                createCachedCcwHost(value, definition, registration.retainIdleHost).also { host ->
                    host.setCleanupState(this, removeDefaultHost)
                }
            } else {
                createCachedCcwHost(value, definition, registration.retainIdleHost) { remove(metadataKey) }
            }
        }

        fun remove(metadataKey: CcwMetadataKey) {
            slowState?.projectionState?.invalidateBorrowedAbi(this)
            // The default host is stored independently of the specialized-host map.  Cleanup of
            // the ordinary CCW path must not allocate the slow state (and its lock) just to clear
            // that slot; the slow state is only needed when an array/declaration-specific host
            // has actually been requested.
            if (metadataKey.isDefault) {
                clearHost()
                return
            }
            val state = slowStateOrCreate()
            state.lock.withLock {
                state.specializedHosts?.remove(metadataKey)
                if (state.specializedHosts?.isEmpty() == true) {
                    state.specializedHosts = null
                }
            }
        }

        override fun releaseCacheRoots() {
            val attached = slowState?.projectionState
            slowState?.projectionState = null
            attached?.detachBinding(this)
            val specializedHosts = slowState?.let { state ->
                state.activeLock?.withLock {
                    state.weakReferenceSlot?.close()
                    state.weakReferenceSlot = null
                    state.specializedHosts?.values?.toList().orEmpty().also {
                        state.specializedHosts = null
                    }
                }
            }
            val compact = compactLifetime
            if (compact != null) {
                // The compact owner releases the baseline even after host adoption.
                clearHost()
                compact.releaseBaseline()
            } else {
                clearHost()?.releaseInitialReference()
            }
            specializedHosts?.forEach(WinRTInspectableComObject::releaseInitialReference)
        }

        fun acquireWeakReferenceSlot(target: Any, createSlot: (Any) -> ManagedWeakReferenceSlot): RawAddress {
            val state = slowStateOrCreate()
            return state.lock.withLock {
                // Reset detaches the owner before taking this lock. A caller with
                // an old cache snapshot must never install a slot after retirement.
                if (!registered) return@withLock RawAddress.Null
                val slot = state.weakReferenceSlot ?: createSlot(target).also { state.weakReferenceSlot = it }
                slot.tryAcquire()
            }
        }

        override fun tryBorrowAbi(interfaceId: Guid): RawAddress =
            defaultHost?.tryBorrowCachedAbi(interfaceId) ?: RawAddress.Null

        override fun tryAcquireCallLease(
            knownManagedValue: Any,
            interfaceId: Guid,
        ): WinRTProjectionMarshaler? =
            defaultHost?.tryAcquireCachedCallLease(interfaceId, knownManagedValue)

        override fun eventTables(create: Boolean): CcwEventTables? =
            if (create) slowStateOrCreate() else slowState

        private fun slowStateOrCreate(): CachedCcwSlowState {
            while (true) {
                val old = stateOrHost.value
                if (old is CachedCcwSlowState) return old
                val created = CachedCcwSlowState()
                created.host.value = old as? WinRTInspectableComObject
                if (stateOrHost.compareAndSet(old, created)) return created
            }
        }

        private companion object {
            val removeDefaultHost: (Any, Any?) -> Unit = { state, _ ->
                (state as CachedCcwHosts).remove(defaultCcwMetadataKey)
            }
        }
    }

    private class CachedCcwSlowState(
        var specializedHosts: MutableMap<CcwMetadataKey, WinRTInspectableComObject>? = null,
    ) : CcwEventTables() {
        val host = atomic<WinRTInspectableComObject?>(null)
        @kotlin.concurrent.Volatile var projectionState: WinRTManagedProjectionState? = null
        @kotlin.concurrent.Volatile var lastLease: CompactCallLease? = null
        @kotlin.concurrent.Volatile var compactObserver: Any? = null

        // An event-only publisher needs no platform lock. All weak slots and specialized
        // hosts are installed under this lock, so a read or final cleanup can skip it
        // while it is absent. A pre-populated specialized host starts with its lock.
        @kotlin.concurrent.Volatile
        var activeLock: PlatformLock? = if (specializedHosts == null) null else PlatformLock()
            private set

        val lock: PlatformLock
            get() = activeLock ?: ccwSlowStateCreationLock.withLock {
                activeLock ?: PlatformLock().also { activeLock = it }
            }
        var weakReferenceSlot: ManagedWeakReferenceSlot? = null
    }

    internal data class CcwMetadataKey(
        val declaredReferenceArrayElementType: KClass<*>?,
    ) {
        val isDefault: Boolean
            get() = declaredReferenceArrayElementType == null
    }

    private val defaultCcwMetadataKey = CcwMetadataKey(null)

}

@OptIn(ExperimentalAtomicApi::class)
// Module visibility lets the owned-cache probe inline before Native GC-frame lowering.
internal class RcwIdentityCache {
    private val entries = RcwIdentityMap()
    // CsWinRT delegates identity reuse to ComWrappers. Reuse the cache-owned weak
    // entry itself rather than allocating another record when the hot key changes.
    private val readers = RcwIdentityReaders()

    // A newly published native wrapper must already be visible to hot-only probes.
    // Remember its COM address until the first probe needs a leased weak reader.
    private val pendingHotKey = PendingHotKeyCell()

    @Suppress("NOTHING_TO_INLINE")
    inline fun getHotEntry(pointerKey: Long): RcwIdentityReference? = readers.get(pointerKey)

    fun readPendingHotValue(pointerKey: Long): Any? {
        if (!supportsConditionalRcwPublication || pointerKey != pendingHotKey.get() || pointerKey == 0L) return null
        return readEntry(pointerKey)
    }

    @Suppress("NOTHING_TO_INLINE")
    inline fun readEntry(pointerKey: Long): Any? = entries.readValue(pointerKey, readers)

    operator fun get(pointerKey: Long): Any? = entries.lookupValue(pointerKey, readers)

    operator fun set(pointerKey: Long, value: Any) {
        if (!ComWrappersSupport.canCacheRcwIdentity(value)) return
        readers.publish(rcwIdentityHash(pointerKey), entries.put(pointerKey, value))
    }

    fun tryPublishScoped(key: Long, value: IWinRTObject): Boolean {
        if (!entries.tryPublishScoped(key, value)) return false
        pendingHotKey.set(key)
        return true
    }

    fun retireUnobserved(key: Long, value: Any, activation: Boolean): Boolean =
        entries.retireUnobserved(key, value, activation)

    fun tryPublishOwnedAgileObject(key: Long, target: IWinRTObject): Boolean {
        if (!entries.tryPublishOwnedAgileObject(key, target)) return false
        pendingHotKey.set(key)
        return true
    }

    fun detachEmbeddedIdentityOwnership(key: Long, target: IWinRTObject, persist: Boolean) =
        entries.detachEmbeddedIdentityOwnership(key, target, persist)

    fun tryPublishOwnedDelegate(key: Long, target: WinRTGeneratedDelegateReference): Boolean {
        if (!entries.tryPublishOwnedDelegate(key, target)) return false
        pendingHotKey.set(key)
        return true
    }

    fun detachIdentityOwnership(key: Long, target: WinRTGeneratedDelegateReference, persist: Boolean) =
        entries.detachIdentityOwnership(key, target, persist)

    fun compareAndPublish(pointerKey: Long, expected: Any?, value: Any): Any? {
        if (expected != null || pointerKey == 0L) return entries.compareAndPublish(pointerKey, expected, value, readers)
        val winner = entries.compareAndPublish(pointerKey, null, value, null)
        pendingHotKey.set(pointerKey)
        return winner
    }

    fun removeIfSame(pointerKey: Long, expected: Any) {
        entries.removeIfSame(pointerKey, expected)
        // A concurrent newer publication remains in the map even if this cold
        // invalidation drops its hot hint; a subsequent lookup recovers it.
        readers.remove(pointerKey)
    }

    fun remove(pointerKey: Long): Any? {
        val removed = entries.remove(pointerKey)
        readers.remove(pointerKey)
        return removed
    }


    fun clear() {
        readers.clear()
        pendingHotKey.set(0L)
        entries.clear()
    }
}

// A closed WinRT IID identifies the ABI. Kotlin views of that ABI can decode or marshal
// elements differently. Detached mapping keys keep the weak cache from retaining an adapter.
@PublishedApi
internal data class ClosedProjectionShape(
    val interfaceId: Guid,
    val firstMapping: Any? = null,
    val secondMapping: Any? = null,
) {
    // Descriptors share immutable mapping keys across instances. A miss,
    // publication and the later GC sweep all hash the same shape.
    private val hash = 31 * (31 * interfaceId.hashCode() + firstMapping.hashCode()) + secondMapping.hashCode()

    override fun hashCode(): Int = hash
}

internal inline fun traceCcw(message: () -> String) {
    if (FeatureSwitches.traceCcw) {
        println("winrt-ccw: ${message()}")
    }
}

internal expect fun mayBeManagedComObject(pointer: RawAddress): Boolean
internal expect fun tryUnwrapOwnedCompactManaged(pointer: RawAddress): Any?

// External pointers can alias an authored object without carrying a Kotlin vtable.
@kotlin.concurrent.Volatile
internal var hasExternalAliases = false
