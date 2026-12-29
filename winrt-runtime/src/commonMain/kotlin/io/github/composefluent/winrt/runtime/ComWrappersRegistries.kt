@file:OptIn(InternalWinRTApi::class)

package io.github.composefluent.winrt.runtime

import kotlin.reflect.KClass

/** A primitive signature avoids boxing the owned pointer at the package boundary. */
@InternalWinRTApi
fun interface FusedRuntimeClassConstructor {
    fun construct(pointerBits: Long, canonicalIdentity: Boolean): WinRTObjectBase<*>
}

/** One registration per generated type. Other factory consumers can still supply their owned inspectable. */
internal class GeneratedSealedRuntimeClassFactory(
    val type: WinRTTypeHandle,
    val marshalingType: WinRTObjectReferenceMarshalingType,
    val fused: FusedRuntimeClassConstructor?,
    val construct: (IInspectableReference, Boolean) -> IWinRTObject,
) : (IInspectableReference) -> Any {
    override fun invoke(instance: IInspectableReference): Any = construct(instance, true)
}

// Erased pairs keep the inspectable itself. This marker also tells the wrapper
// to use ordinary raw-reference publication and dispose any losing candidate.
internal class ClosedPairFactory(val iid: Guid) : (IInspectableReference) -> Any {
    override fun invoke(instance: IInspectableReference): Any = instance
}

internal class DynamicRcwProjectionPlan(
    val factory: ((IInspectableReference) -> Any)?,
    val valuePlan: WinRTValueBoxing.RuntimeClassProjectionPlan?,
)

internal object RcwProjectionFactoryRegistry {
    private val typedRcwFactories = ConcurrentCacheMap<WinRTTypeHandle, (IInspectableReference) -> Any>()
    private val runtimeClassFactories = ConcurrentCacheMap<String, (IInspectableReference) -> Any>()
    private val dynamicProjectionPlans = MetadataResolutionCache<String, DynamicRcwProjectionPlan>()
    private val interfaceProjectionFactoriesByHandle = ConcurrentCacheMap<WinRTTypeHandle, (IUnknownReference) -> Any>()
    /**
     * Generated metadata and the Kotlin projection use different casing for
     * the same WinRT name (for example `Microsoft.UI.Xaml.Data...` versus the
     * lowercase Kotlin package form).  IID is the stable identity of an
     * interface, so keep a direct index to avoid making RCW creation depend on
     * that spelling detail.
     */
    private val interfaceProjectionFactoriesByIid = ConcurrentCacheMap<Guid, (IUnknownReference) -> Any>()
    private val interfaceProjectionFactoriesByTypeName = ConcurrentCacheMap<String, (IUnknownReference) -> Any>()
    private val helperTypeRegistry = ConcurrentCacheMap<WinRTTypeHandle, WinRTTypeHandle>()

    fun registerTypedRcwFactory(
        typeHandle: WinRTTypeHandle,
        factory: (IInspectableReference) -> Any,
    ): Boolean = typedRcwFactories.putIfAbsent(typeHandle, factory) == null

    fun registerRuntimeClassFactory(
        runtimeClassName: String,
        factory: (IInspectableReference) -> Any,
    ): Boolean {
        val registered = runtimeClassFactories.putIfAbsent(runtimeClassName, factory) == null
        if (registered) invalidateDynamicProjectionPlans()
        return registered
    }

    // CsWinRT Runtime2 TryGetMostDerivedInfo caches the selected marshalling info.
    // Resolve factory precedence and the closed-value adapter once. Unlike its
    // fixed metadata set, Kotlin can register names later, so do not cache misses.
    fun resolveDynamicProjectionPlan(runtimeClassName: String?): DynamicRcwProjectionPlan? {
        if (runtimeClassName.isNullOrEmpty()) return null
        return dynamicProjectionPlans.getOrResolve(runtimeClassName) {
            resolveDynamicProjectionPlanSlow(runtimeClassName)
        }
    }

    @RetainNativeEntry @NoNativeInline
    private fun resolveDynamicProjectionPlanSlow(runtimeClassName: String): DynamicRcwProjectionPlan? {
        if (runtimeClassName.isBlank()) return null
        projectionTypeDirectory?.ensureName(runtimeClassName)
        val factory = runtimeClassFactories[runtimeClassName]
        val valuePlan = if (factory == null) WinRTValueBoxing.resolveRuntimeClassProjectionPlan(runtimeClassName) else null
        if (factory == null && valuePlan == null) {
            // Erased pairs have no registered factory. Preserve their ordinary raw RCW
            // projection, including loser disposal, only for an exact closed signature.
            val iid = closedPairIid(runtimeClassName) ?: return null
            return DynamicRcwProjectionPlan(ClosedPairFactory(iid), null)
        }
        return DynamicRcwProjectionPlan(
            factory = factory,
            valuePlan = valuePlan,
        )
    }

    @RetainNativeEntry @NoNativeInline
    private fun closedPairIid(name: String): Guid? {
        val prefix = "Windows.Foundation.Collections.IKeyValuePair`2<"
        if (!name.startsWith(prefix) || !name.endsWith('>')) return null
        val args = name.substring(prefix.length, name.lastIndex).split(',')
        if (args.size != 2) return null
        fun signature(type: String): WinRTTypeSignature? {
            if (type == "String") return WinRTTypeSignature.string()
            if (type == "Object") return WinRTTypeSignature.ObjectType
            projectionTypeDirectory?.ensureName(type)
            val sealed = runtimeClassFactories[type] as? GeneratedSealedRuntimeClassFactory ?: return null
            return WinRTTypeSignature.runtimeClass(type, WinRTTypeSignature.guid(sealed.type.interfaceId))
        }
        return WinRTCollectionInterfaceIds.keyValuePair(
            signature(args[0].trim()) ?: return null, signature(args[1].trim()) ?: return null,
        )
    }

    fun invalidateDynamicProjectionPlans() {
        dynamicProjectionPlans.invalidate()
        DynamicInspectablePic.clear()
    }

    fun registerInterfaceProjectionFactory(
        typeHandle: WinRTTypeHandle,
        factory: (IUnknownReference) -> Any,
    ): Boolean {
        require(typeHandle.projectedTypeName.isNotBlank()) { "Projected interface type name must not be blank." }
        interfaceProjectionFactoriesByTypeName.putIfAbsent(typeHandle.projectedTypeName, factory)
        interfaceProjectionFactoriesByIid.putIfAbsent(typeHandle.interfaceId, factory)
        return interfaceProjectionFactoriesByHandle.putIfAbsent(typeHandle, factory) == null
    }

    fun registerInterfaceProjectionFactory(
        projectedTypeName: String,
        factory: (IUnknownReference) -> Any,
    ): Boolean {
        require(projectedTypeName.isNotBlank()) { "Projected interface type name must not be blank." }
        return interfaceProjectionFactoriesByTypeName.putIfAbsent(projectedTypeName, factory) == null
    }

    fun registerHelperType(
        projectedType: WinRTTypeHandle,
        helperType: WinRTTypeHandle,
    ): Boolean = helperTypeRegistry.putIfAbsent(projectedType, helperType) == null

    fun resolveRuntimeClassFactory(
        staticallyDeterminedType: WinRTTypeHandle?,
        runtimeClassName: String?,
    ): ((IInspectableReference) -> Any)? = resolveRuntimeClassFactory(
        staticallyDeterminedType, runtimeClassName, staticallyDeterminedType?.let(WinRTTypeRegistry::findByTypeHandle),
    )

    fun resolveRuntimeClassFactory(
        staticallyDeterminedType: WinRTTypeHandle?,
        runtimeClassName: String?,
        typeId: WinRTTypeId<*>?,
    ): ((IInspectableReference) -> Any)? {
        if (staticallyDeterminedType != null) {
            if (typeId?.isRuntimeClass == true) {
                resolveRuntimeClassFactoryForType(typeId.kClass, runtimeClassName)?.let { return it }
            }
            typedRcwFactories[staticallyDeterminedType]?.let { return it }
            helperTypeRegistry[staticallyDeterminedType]?.let { helper ->
                typedRcwFactories[helper]?.let { return it }
            }
            if (typeId?.isRuntimeClass == true) {
                runtimeClassFactories[typeId.runtimeClassName ?: typeId.projectedTypeName]?.let { return it }
            }
            // A statically requested interface must be projected through its
            // interface factory below.  Falling back to the runtime-class
            // factory discovered from the pointer would return (for example)
            // DependencyObject when the caller requested ICollectionViewGroup.
            // Runtime classes use the compatible implementation selected above;
            // an unrelated runtime name must not replace the static tear-off type.
            return null
        }
        if (!runtimeClassName.isNullOrBlank()) {
            projectionTypeDirectory?.ensureName(runtimeClassName)
            runtimeClassFactories[runtimeClassName]?.let { return it }
        }
        return null
    }

    fun resolveRuntimeClassFactoryForType(
        staticallyDeterminedType: KClass<*>,
        runtimeClassName: String?,
    ): ((IInspectableReference) -> Any)? {
        if (runtimeClassName.isNullOrBlank()) return null
        projectionTypeDirectory?.ensureName(runtimeClassName)
        val factory = runtimeClassFactories[runtimeClassName] ?: return null
        val implementationType = TypeNameSupport.findRcwKClassByNameCached(runtimeClassName) ?: return null
        // CsWinRT ComWrappersSupport.GetRuntimeClassForTypeCreation prefers the
        // actual class only when it is assignable; tear-offs retain their static type.
        return factory.takeIf { isAssignableFrom(staticallyDeterminedType, implementationType) }
    }

    fun resolveInterfaceProjectionFactory(
        staticallyDeterminedType: WinRTTypeHandle?,
        projectedTypeName: String?,
    ): ((IUnknownReference) -> Any)? {
        if (staticallyDeterminedType != null) {
            projectionTypeDirectory?.ensureHandle(staticallyDeterminedType)
            interfaceProjectionFactoriesByHandle[staticallyDeterminedType]?.let { return it }
            projectionTypeDirectory?.ensureInterface(staticallyDeterminedType.interfaceId)
            interfaceProjectionFactoriesByIid[staticallyDeterminedType.interfaceId]?.let { return it }
        }
        if (!projectedTypeName.isNullOrBlank()) {
            projectionTypeDirectory?.ensureName(projectedTypeName)
            interfaceProjectionFactoriesByTypeName[projectedTypeName]?.let { return it }
        }
        return null
    }

    fun clearForTests() {
        typedRcwFactories.clear()
        runtimeClassFactories.clear()
        invalidateDynamicProjectionPlans()
        interfaceProjectionFactoriesByHandle.clear()
        interfaceProjectionFactoriesByIid.clear()
        interfaceProjectionFactoriesByTypeName.clear()
        helperTypeRegistry.clear()
    }
}

internal object AuthoringActivationFactoryRegistry {
    private val authoringActivationFactories = ConcurrentCacheMap<String, () -> ComObjectReference>()
    private val authoringActivationFactoryFallbacks = SnapshotList<(String, Guid) -> ActivationResult>()

    fun registerFactory(
        runtimeClassName: String,
        factory: () -> ComObjectReference,
    ): Boolean {
        require(runtimeClassName.isNotBlank()) { "Authored runtime class name must not be blank." }
        return authoringActivationFactories.putIfAbsent(runtimeClassName, factory) == null
    }

    fun tryGetFactory(
        runtimeClassName: String,
        interfaceId: Guid,
    ): ActivationResult {
        val createFactory = authoringActivationFactories[runtimeClassName]
            ?: return ActivationResult(KnownHResults.REGDB_E_CLASSNOTREG, PlatformAbi.nullPointer)
        val factory = createFactory()
        val requestedFactoryPointer = try {
            if (factory.interfaceId == interfaceId || interfaceId == IID.IUnknown) {
                factory.acquireOwnedPointer()
            } else {
                factory.queryInterface(interfaceId).getOrThrow().use { reference ->
                    reference.acquireOwnedPointer()
                }
            }
        } finally {
            factory.close()
        }
        return ActivationResult(KnownHResults.S_OK, requestedFactoryPointer.asRawAddress())
    }

    fun registerFallback(
        lookup: (runtimeClassName: String, interfaceId: Guid) -> ActivationResult,
    ) {
        authoringActivationFactoryFallbacks.add(lookup)
    }

    fun tryGetFallback(
        runtimeClassName: String,
        interfaceId: Guid,
    ): ActivationResult =
        authoringActivationFactoryFallbacks.firstNotNullOfOrNull { fallback ->
            fallback(runtimeClassName, interfaceId).takeIf { it.hResult != KnownHResults.REGDB_E_CLASSNOTREG }
        } ?: ActivationResult(KnownHResults.REGDB_E_CLASSNOTREG, PlatformAbi.nullPointer)

    fun clearFallbacksForTests() {
        authoringActivationFactoryFallbacks.clear()
    }

    fun clearForTests() {
        authoringActivationFactories.clear()
        authoringActivationFactoryFallbacks.clear()
    }
}

internal object RuntimeTypeLookupRegistry {
    private val runtimeClassNameLookups = SnapshotList<(KClass<*>) -> String?>()
    private val authoringMetadataTypeLookups = SnapshotList<(String) -> String?>()

    fun registerRuntimeClassNameLookup(
        lookup: (KClass<*>) -> String?,
    ) {
        runtimeClassNameLookups.add(lookup)
    }

    fun registerAuthoringMetadataTypeLookup(
        lookup: (String) -> String?,
    ) {
        authoringMetadataTypeLookups.add(lookup)
    }

    fun registerAuthoringMetadataTypeMappings(
        mappings: Map<String, String>,
    ) {
        if (mappings.isEmpty()) {
            return
        }
        val stableMappings = mappings.toMap()
        registerAuthoringMetadataTypeLookup { typeName -> stableMappings[typeName] }
    }

    fun getAuthoringMetadataTypeName(projectedTypeName: String): String? =
        authoringMetadataTypeLookups.firstNotNullOfOrNull { lookup ->
            lookup(projectedTypeName)?.takeIf { it.isNotBlank() }
        }

    fun getRuntimeClassNameForNonWinRTType(type: KClass<*>): String? =
        runtimeClassNameLookups.firstNotNullOfOrNull { lookup ->
            lookup(type)?.takeIf { it.isNotBlank() }
        }

    fun clearForTests() {
        runtimeClassNameLookups.clear()
        authoringMetadataTypeLookups.clear()
    }
}

internal sealed class CcwRegistrationSource {
    internal open val factory: ((Any) -> WinRTCcwDefinition)? get() = null
    internal open val staticDefinition: WinRTCcwDefinition? get() = null

    class PerValue(override val factory: (Any) -> WinRTCcwDefinition) : CcwRegistrationSource()
    class Fixed(override val staticDefinition: WinRTCcwDefinition) : CcwRegistrationSource()

    // Only value-independent layouts may be shared. Registration itself must stay
    // cheap even when a process never uses most of the available projections.
    class Deferred(create: () -> WinRTCcwDefinition, val retainIdleHost: Boolean) : CcwRegistrationSource() {
        override val staticDefinition: WinRTCcwDefinition by winRTProjectionLazy(create)
    }
}

internal class CcwRegistrationResolution internal constructor(
    internal val sources: List<CcwRegistrationSource>,
    value: Any,
    val implementationType: KClass<*>,
) {
    // Sharing dispatch code does not require keeping native storage alive until a managed GC.
    // A merged host must honor every registration that requires immediate final release.
    internal val retainIdleHost = sources.none { it is CcwRegistrationSource.Deferred && !it.retainIdleHost }
    private val syntheticInterfaces = syntheticInterfaceDefinitions(value)
    @kotlin.concurrent.Volatile
    private var unregisteredInterfaceLayout: WinRTCcwDefinition? = null
    internal val factories: List<(Any) -> WinRTCcwDefinition> = sources.mapNotNull { it.factory }
    internal val staticDefinitions: List<WinRTCcwDefinition> = sources.mapNotNull { it.staticDefinition }
    private val preparedStaticDefinition: WinRTCcwDefinition? =
        staticDefinitions
            .takeIf { definitions -> definitions.isNotEmpty() && factories.isEmpty() }
            ?.let(::mergeCcwDefinitions)
            ?.let(::augmentCcwDefinition)
            ?.let { definition ->
                when {
                    syntheticInterfaces.isEmpty() -> definition.also { it.hasSharedInterfaceLayout = true }
                    definition.runtimeClassName != null ->
                        mergeSyntheticInterfaces(definition, definition.runtimeClassName)
                    else -> null // The class-name fallback can depend on the current projection mappings.
                }
            }

    internal val augmentedStaticDefinition: WinRTCcwDefinition?
        get() {
            val definition = preparedStaticDefinition ?: return null
            if (syntheticInterfaces.isEmpty()) return definition
            // Reuse the merged interface list while letting the normal augmentation
            // cache select the current XAML provider and feature-switch settings.
            // Merging the static and synthetic interfaces produced private lists.
            return augmentFixedLayout(definition).asSharedLayout()
        }

    fun augmentUnregisteredDefinition(definition: WinRTCcwDefinition): WinRTCcwDefinition {
        // Both the boxed-value factory and syntheticInterfaceDefinitions supply fixed lists.
        val augmented = augmentFixedLayout(definition)
        // A remapping may have retired the type-owned native template.
        return if (definition === unregisteredInterfaceLayout) augmented.asSharedLayout() else augmented
    }

    private fun augmentFixedLayout(definition: WinRTCcwDefinition): WinRTCcwDefinition =
        InteropRuntimeHooks.augmentFixedInterfaceDefinition(
            XamlSystemProjectionRuntimeHooks.augmentFixedInspectableDefinition(definition),
        )

    private fun WinRTCcwDefinition.asSharedLayout(): WinRTCcwDefinition {
        if (!hasSharedInterfaceLayout) hasSharedInterfaceLayout = true
        return this
    }

    fun unregisteredInterfaceLayoutFor(value: Any): WinRTCcwDefinition? {
        if (syntheticInterfaces.isEmpty()) return null
        return unregisteredLayout(value)
    }

    fun defaultInspectableDefinition(value: Any): WinRTCcwDefinition =
        augmentUnregisteredDefinition(unregisteredLayout(value))

    private fun unregisteredLayout(value: Any): WinRTCcwDefinition {
        // Interface implementations follow the concrete Kotlin type. A late
        // projection mapping can still change the name reported by GetRuntimeClassName.
        val name = defaultInspectableRuntimeClassNameFor(value)
        val current = unregisteredInterfaceLayout
        if (current != null && current.runtimeClassName == name) return current
        val interfaces = syntheticInterfaces.ifEmpty { defaultInspectableInterfaces }
        return syntheticInterfaceCcwDefinition(interfaces, name).also { unregisteredInterfaceLayout = it }
    }

    fun withSyntheticInterfaces(definition: WinRTCcwDefinition, value: Any): WinRTCcwDefinition =
        if (syntheticInterfaces.isEmpty()) definition else {
            val name = definition.runtimeClassName ?: defaultInspectableRuntimeClassNameFor(value)
            augmentCcwDefinition(mergeSyntheticInterfaces(definition, name))
        }

    private fun mergeSyntheticInterfaces(definition: WinRTCcwDefinition, runtimeClassName: String?): WinRTCcwDefinition {
        val synthetic = syntheticInterfaceCcwDefinition(syntheticInterfaces, runtimeClassName)
        return mergeCcwDefinitions(listOf(definition, synthetic))
    }
}

private val defaultInspectableInterfaces =
    listOf(WinRTInspectableInterfaceDefinition(IID.IInspectable, methods = emptyList()))

// Null means that obtaining the dynamic class itself requires a slow lookup.
internal expect fun ccwImplementationType(value: Any): KClass<*>?

internal object CcwFactoryRegistry {
    private val ccwRegistrations = ConcurrentCacheMap<KClass<*>, CcwRegistrationSource>()
    private val resolvedRegistrations = MetadataResolutionCache<KClass<*>, CcwRegistrationResolution>()
    private class LastRegistration(val type: KClass<*>? = null, val resolution: CcwRegistrationResolution? = null)
    private val lastResolved = kotlinx.atomicfu.atomic(LastRegistration())

    init {
        registerBuiltInFactories()
    }

    fun registerFactory(
        implementationType: KClass<*>,
        factory: (Any) -> WinRTCcwDefinition,
    ): Boolean = register(implementationType, CcwRegistrationSource.PerValue(factory))

    fun registerStaticDefinition(
        implementationType: KClass<*>,
        definition: WinRTCcwDefinition,
    ): Boolean = register(implementationType, CcwRegistrationSource.Fixed(definition))

    fun registerSharedDefinition(
        implementationType: KClass<*>,
        create: () -> WinRTCcwDefinition,
        retainIdleHost: Boolean = false,
    ): Boolean = register(implementationType, CcwRegistrationSource.Deferred(create, retainIdleHost))

    private fun register(implementationType: KClass<*>, source: CcwRegistrationSource): Boolean {
        traceCcw { "register CCW type=${implementationType.qualifiedName} source=${source::class.simpleName}" }
        if (ccwRegistrations.putIfAbsent(implementationType, source) != null) return false
        resolvedRegistrations.invalidate()
        // A distinct empty marker prevents an in-flight miss republishing across invalidation.
        lastResolved.value = LastRegistration()
        return true
    }

    fun findRegistration(value: Any): CcwRegistrationResolution {
        val implementationType = ccwImplementationType(value)
        val last = lastResolved.value
        if (implementationType != null && last.type === implementationType) last.resolution?.let { return it }
        return findRegistrationSlow(value, implementationType, last)
    }

    @RetainNativeEntry @NoNativeInline
    private fun findRegistrationSlow(
        value: Any, cachedType: KClass<*>?, last: LastRegistration,
    ): CcwRegistrationResolution {
        val implementationType = cachedType ?: value::class
        // A late registration can change the implemented interface set. Retry an
        // in-flight miss that crossed that boundary; a hit already has its layout.
        val resolved = resolvedRegistrations.getOrResolveCurrent(implementationType) {
            resolveRegistrations(value, implementationType)
        }
        lastResolved.compareAndSet(last, LastRegistration(implementationType, resolved))
        return resolved
    }

    fun findFactories(value: Any): List<(Any) -> WinRTCcwDefinition> =
        findRegistration(value).factories

    fun findStaticDefinitions(value: Any): List<WinRTCcwDefinition> =
        findRegistration(value).staticDefinitions

    fun clearForTests() {
        ccwRegistrations.clear()
        registerBuiltInFactories()
        resolvedRegistrations.invalidate()
        // A distinct empty marker prevents an in-flight miss republishing across invalidation.
        lastResolved.value = LastRegistration()
    }

    private fun resolveRegistrations(value: Any, implementationType: KClass<*>): CcwRegistrationResolution {
        ccwRegistrations[implementationType]?.let { return CcwRegistrationResolution(listOf(it), value, implementationType) }
        val sources = ccwRegistrations.entries
            .asSequence()
            .filter { (type, _) -> type.isInstance(value) }
            .sortedBy { (type, _) -> type.qualifiedName.orEmpty() }
            .map { (_, source) -> source }
            .toList()
        return CcwRegistrationResolution(sources, value, implementationType)
    }

    private fun registerBuiltInFactories() {
        ccwRegistrations[WinRTActivationFactory::class] = CcwRegistrationSource.PerValue { value ->
            WinRTActivationFactorySupport.createCcwDefinition(value as WinRTActivationFactory)
        }
    }
}

internal object RuntimeRegistryResetSupport {
    fun clearForTests() {
        RcwProjectionFactoryRegistry.clearForTests()
        AuthoringActivationFactoryRegistry.clearForTests()
        CcwFactoryRegistry.clearForTests()
        ProjectedDelegateCcwCache.clearForTests()
        RuntimeTypeLookupRegistry.clearForTests()
        InteropRuntimeHooks.clearForTests()
        FreeThreadedMarshalerSupport.clearForTests()
        TypeNameSupport.clearRegistriesForTests()
        Projections.clearRegistriesForTests()
        WinRTBuiltInProjectionRuntimeHooks.clearForTests()
        ensureInspectableProjectionInteropRegistered()
    }
}
