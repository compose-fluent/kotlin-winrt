package io.github.composefluent.winrt.runtime

import kotlin.reflect.KClass

enum class TypeNameGenerationFlag {
    GenerateBoxedName,
    ForGetRuntimeClassName,
}

/**
 * Shared runtime-class/type-name lookup layer corresponding to `.cswinrt/src/WinRT.Runtime/TypeNameSupport.cs`.
 */
object TypeNameSupport {
    private sealed interface TypeLookupResult {
        data class Found(val type: KClass<*>) : TypeLookupResult

        data object Missing : TypeLookupResult
    }

    private val registeredProjectionTypes = ConcurrentCacheMap<String, KClass<*>>()
    private val registeredReferenceArrayTypes = ConcurrentCacheMap<KClass<*>, KClass<*>>()
    private val registeredReferenceArrayElementTypes = ConcurrentCacheMap<KClass<*>, KClass<*>>()
    private val ambiguousReferenceArrayTypes = ConcurrentCacheSet<KClass<*>>()
    private val erasedReferenceArrayType = emptyArray<Any?>()::class
    private val registeredReferenceArrayTypesLock = PlatformLock()
    private val projectionTypeNameToBaseTypeNameMappingsLock = PlatformLock()
    private val projectionTypeNameToBaseTypeNameMappings = mutableMapOf<String, List<String>>()
    internal val typeNameCache = TypeNameLookupCache(::resolveTypeByName)
    private val baseRcwTypeCache = ConcurrentCacheMap<String, TypeLookupResult>()
    private val resolvedBases = MetadataResolutionCache<String, TypeLookupResult>()

    internal fun invalidateTypeLookups() {
        typeNameCache.clear()
        resolvedBases.invalidate()
    }

    fun registerProjectionAssembly(
        vararg projectionTypes: KClass<*>,
    ) {
        projectionTypes.forEach(::registerProjectionType)
    }

    fun registerProjectionType(
        type: KClass<*>,
        runtimeClassName: String? = inferRuntimeClassName(type),
    ) {
        if (runtimeClassName != null) {
            registeredProjectionTypes[runtimeClassName] = type
            WinRTTypeRegistry.registerAlias(type, runtimeClassName)
        }
        invalidateTypeLookups()
    }

    fun registerProjectionTypes(
        vararg types: KClass<*>,
    ) {
        types.forEach(::registerProjectionType)
    }

    fun registerProjectionTypeBaseTypeMapping(
        typeNameToBaseTypeNameMapping: Map<String, String>,
    ) {
        projectionTypeNameToBaseTypeNameMappingsLock.withLock {
            for ((name, base) in typeNameToBaseTypeNameMapping) {
                val current = projectionTypeNameToBaseTypeNameMappings[name].orEmpty()
                if (base !in current) projectionTypeNameToBaseTypeNameMappings[name] = current + base
            }
        }
        resolvedBases.invalidate()
    }

    fun registerBaseTypeForTypeName(
        runtimeClassName: String,
        baseType: KClass<*>,
    ) {
        baseRcwTypeCache.compute(runtimeClassName) { _, existing ->
            when (existing) {
                is TypeLookupResult.Found ->
                    if (isAssignableFrom(existing.type, baseType)) {
                        TypeLookupResult.Found(baseType)
                    } else {
                        existing
                    }

                else -> TypeLookupResult.Found(baseType)
            }
        }
        resolvedBases.invalidate()
    }

    /** Uses the generator's WinMD inheritance index on JVM and Native alike. */
    internal fun isProjectionAssignableFrom(targetType: KClass<*>, candidateType: KClass<*>): Boolean {
        var typeName = candidateType.registeredWinRTType()?.projectedTypeName ?: return false
        val visited = mutableSetOf<String>()
        while (visited.add(typeName)) {
            if (findKClassByNameCached(typeName) == targetType) {
                return true
            }
            typeName = projectionTypeNameToBaseTypeNameMappingsLock.withLock {
                projectionTypeNameToBaseTypeNameMappings[typeName]?.firstOrNull()
            } ?: return false
        }
        return false
    }

    fun registerReferenceArrayType(
        elementType: KClass<*>,
        arrayType: KClass<*>,
    ) {
        registeredReferenceArrayTypes[elementType] = arrayType
        registeredReferenceArrayTypesLock.withLock {
            if (arrayType == erasedReferenceArrayType) {
                registeredReferenceArrayElementTypes.remove(arrayType)
                ambiguousReferenceArrayTypes.add(arrayType)
            } else if (arrayType !in ambiguousReferenceArrayTypes) {
                val existing = registeredReferenceArrayElementTypes[arrayType]
                if (existing == null || existing == elementType) {
                    registeredReferenceArrayElementTypes[arrayType] = elementType
                } else {
                    registeredReferenceArrayElementTypes.remove(arrayType)
                    ambiguousReferenceArrayTypes.add(arrayType)
                }
            }
        }
        invalidateTypeLookups()
        invalidateTypeProjectionNameCache()
    }

    internal fun registeredReferenceArrayElementType(arrayType: KClass<*>): KClass<*>? =
        registeredReferenceArrayElementTypes[arrayType]

    internal fun findRcwKClassByNameCached(
        runtimeClassName: String,
    ): KClass<*>? {
        val direct = findKClassByNameCached(runtimeClassName)
        if (direct != null) {
            return direct
        }

        val cached = baseRcwTypeCache[runtimeClassName] ?: resolvedBases.getOrResolveCurrent(runtimeClassName) {
            // A new base may initialize a projection and invalidate the map during this lookup.
            // Keep immutable candidates in registration order and run initializers outside the lock.
            val names = projectionTypeNameToBaseTypeNameMappingsLock.withLock {
                projectionTypeNameToBaseTypeNameMappings[runtimeClassName]
            }
            // Cache only declared inheritance edges, never arbitrary unknown class names.
            if (names == null) return null
            names.firstNotNullOfOrNull { base ->
                findRcwKClassByNameCached(base)?.let(TypeLookupResult::Found)
            } ?: TypeLookupResult.Missing
        }
        return when (cached) {
            is TypeLookupResult.Found -> cached.type
            TypeLookupResult.Missing -> null
        }
    }

    internal fun findKClassByNameCached(
        runtimeClassName: String,
    ): KClass<*>? =
        typeNameCache.get(runtimeClassName)

    internal fun findKClassByAbiName(name: RawAddress): KClass<*>? = typeNameCache.getAbiName(name)

    @WinRTProjectionLookup
    fun getNameForType(
        type: KClass<*>?,
        flags: Set<TypeNameGenerationFlag> = emptySet(),
    ): String {
        if (type == null) {
            return ""
        }
        ensureProjectionMappingsRegistered()

        referenceArrayRuntimeClassName(type)?.let { return it }
        if (type.isUnsupportedErasedArrayType()) {
            return ""
        }

        if (flags.contains(TypeNameGenerationFlag.GenerateBoxedName)) {
            boxedRuntimeClassName(type)?.let { return it }
        }

        WinRTTypeClassifier.classify(type)?.let { return it.canonicalRuntimeName }

        type.registeredWinRTType()?.takeIf { it.isWindowsRuntimeType || it.isRuntimeClass }?.projectedTypeName
            ?.let { return it }

        inferRuntimeClassName(type)?.let { return it }

        if (flags.contains(TypeNameGenerationFlag.ForGetRuntimeClassName)) {
            return runtimeClassNameForNonWinRTType(type) ?: ""
        }

        return typeName(type)
    }

    internal fun inferRuntimeClassName(
        type: KClass<*>,
    ): String? =
        type.registeredWinRTType()?.runtimeClassName
            ?: type.registeredWinRTType()?.takeIf { it.isRuntimeClass }?.projectedTypeName

    internal fun clearRegistriesForTests() {
        registeredProjectionTypes.clear()
        baseRcwTypeCache.clear()
        registeredReferenceArrayTypes.clear()
        registeredReferenceArrayElementTypes.clear()
        ambiguousReferenceArrayTypes.clear()
        projectionTypeNameToBaseTypeNameMappingsLock.withLock {
            projectionTypeNameToBaseTypeNameMappings.clear()
        }
        invalidateTypeLookups()
        invalidateTypeProjectionNameCache()
    }

    private fun resolveTypeByName(
        runtimeClassName: String,
    ): KClass<*>? {
        WinRTReferenceTypeNames.parseReferenceElement(runtimeClassName)?.let { elementTypeName ->
            return resolveTypeByName(elementTypeName)
        }
        WinRTReferenceTypeNames.parseReferenceArrayElement(runtimeClassName)?.let { elementTypeName ->
            return resolveTypeByName(elementTypeName)?.let(::arrayClassForElementType)
        }

        WinRTTypeRegistry.findByName(runtimeClassName)?.let { return it.kClass }
        registeredProjectionTypes[runtimeClassName]?.let { return it }
        WinRTTypeClassifier.resolve(runtimeClassName)?.let { return it.representativeType }

        val genericBaseName = runtimeClassName.substringBefore('<')
        if (genericBaseName != runtimeClassName) {
            WinRTTypeRegistry.findByName(genericBaseName)?.let { return it.kClass }
            registeredProjectionTypes[genericBaseName]?.let { return it }
            WinRTTypeClassifier.resolve(genericBaseName)?.let { return it.representativeType }
        }

        return null
    }

    private fun arrayClassForElementType(
        elementType: KClass<*>,
    ): KClass<*>? =
        WinRTTypeClassifier.primitiveArrayTypeForElementType(elementType)
            ?: registeredReferenceArrayTypes[elementType]

    private fun referenceArrayRuntimeClassName(type: KClass<*>): String? {
        val elementType = WinRTTypeClassifier.primitiveArrayElementType(type)
            ?: registeredReferenceArrayElementType(type)
            ?: return null
        return WinRTValueBoxing.boxedRuntimeClassNameForReferenceArrayElementType(elementType)
    }

    // Kotlin common KClass does not preserve Array<T>'s element type. Match CsWinRT's
    // fail-closed array path by returning an empty type name instead of a Kotlin name.
    private fun KClass<*>.isUnsupportedErasedArrayType(): Boolean =
        isErasedReferenceArrayType(this, erasedReferenceArrayType)
}
