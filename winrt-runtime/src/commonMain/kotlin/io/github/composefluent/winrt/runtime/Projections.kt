package io.github.composefluent.winrt.runtime

import kotlin.reflect.KClass

interface WinRTInt32EnumValue {
    val abiValue: Int
}

interface WinRTUInt32EnumValue {
    val abiValue: UInt
}

/**
 * Shared projection/type-mapping registry corresponding to `.cswinrt/src/WinRT.Runtime/Projections.cs`.
 */
object Projections {
    internal val mappingRegistrationLock = PlatformLock()
    private val customTypeToHelperTypeMappings = ConcurrentCacheMap<KClass<*>, KClass<*>>()
    private val runtimeClassToDefaultInterfaceMappings = ConcurrentCacheMap<KClass<*>, KClass<*>>()

    // Bootstrap from the public operations below. Class initialization must never wait for a
    // registering thread that may itself need Projections while evaluating an update.
    fun registerCustomHelperTypeMapping(
        publicType: KClass<*>,
        helperType: KClass<*>,
    ): Boolean {
        ensureProjectionMappingsRegistered()
        explicitProjectedTypeName(publicType)?.let { projectedTypeName ->
            registerTypeDescriptor(
                type = publicType,
                projectedTypeName = projectedTypeName,
                helperType = helperType,
                runtimeClassName = publicType.registeredWinRTType()?.runtimeClassName,
                defaultInterface = tryGetDefaultInterfaceTypeForRuntimeClassType(publicType),
                isRuntimeClass = publicType.registeredWinRTType()?.isRuntimeClass == true,
                isWindowsRuntimeType = true,
            )
        }
        return customTypeToHelperTypeMappings.putIfAbsent(publicType, helperType) == null
    }

    fun registerCustomAbiTypeMapping(
        publicType: KClass<*>,
        helperType: KClass<*>,
        abiTypeName: String,
        isRuntimeClass: Boolean = false,
    ): Boolean {
        ensureProjectionMappingsRegistered()
        val helperAdded = customTypeToHelperTypeMappings.putIfAbsent(publicType, helperType) == null
        val existing = publicType.registeredWinRTType()
        registerTypeDescriptor(
            type = publicType,
            projectedTypeName = abiTypeName,
            helperType = helperType,
            runtimeClassName = if (isRuntimeClass) abiTypeName else publicType.registeredWinRTType()?.runtimeClassName,
            defaultInterface = tryGetDefaultInterfaceTypeForRuntimeClassType(publicType),
            isRuntimeClass = isRuntimeClass,
            isWindowsRuntimeType = true,
        )
        return helperAdded || existing == null || existing.projectedTypeName != abiTypeName || existing.helperType != helperType
    }

    /** Generated metadata knows the complete runtime class before its first publication. */
    @InternalWinRTApi
    fun registerGeneratedRuntimeClass(
        type: KClass<*>,
        handle: WinRTTypeHandle,
        baseTypeName: String,
        defaultInterface: KClass<*>,
        defaultInterfaceName: String,
        defaultInterfaceSignature: String,
    ) {
        require(handle.projectedTypeName.isNotBlank() && defaultInterfaceName.isNotBlank() && defaultInterfaceSignature.isNotBlank())
        ensureProjectionMappingsRegistered()
        mappingRegistrationLock.withLock {
            registerResolvedGeneratedProjectionTypeIndex(
                type, handle.projectedTypeName, "RuntimeClass", baseTypeName, handle.interfaceId,
                defaultInterface, defaultInterfaceName, defaultInterfaceSignature,
            )
            // Keep the first-writer return values of the dynamic registration APIs.
            customTypeToHelperTypeMappings.putIfAbsent(type, type)
            runtimeClassToDefaultInterfaceMappings.putIfAbsent(type, defaultInterface)
        }
    }

    fun registerAuthoredRuntimeClassType(
        publicType: KClass<*>,
        runtimeClassName: String,
        baseRuntimeClassName: String? = null,
    ): Boolean {
        require(runtimeClassName.isNotBlank()) { "Runtime class name must not be blank." }
        ensureProjectionMappingsRegistered()
        val existing = publicType.registeredWinRTType()
        registerTypeDescriptor(
            type = publicType,
            projectedTypeName = runtimeClassName,
            helperType = findCustomHelperTypeMapping(publicType),
            runtimeClassName = runtimeClassName,
            defaultInterface = tryGetDefaultInterfaceTypeForRuntimeClassType(publicType),
            isRuntimeClass = true,
            isWindowsRuntimeType = true,
        )
        if (baseRuntimeClassName != null) {
            WinUIAuthoredTypeMetadata.register(publicType, runtimeClassName, baseRuntimeClassName)
        }
        return existing == null || existing.runtimeClassName != runtimeClassName || !existing.isRuntimeClass
    }

    @Suppress("UNCHECKED_CAST")
    fun <T : Any> registerEnumType(
        type: KClass<T>,
        projectedTypeName: String,
        signature: String,
        abiValue: (T) -> Int,
        enumEntries: Array<T>,
    ): Boolean {
        require(projectedTypeName.isNotBlank()) { "Projected enum type name must not be blank." }
        require(signature.isNotBlank()) { "Projected enum signature must not be blank." }
        ensureProjectionMappingsRegistered()
        val existing = type.registeredWinRTType()
        registerTypeDescriptor(
            type = type,
            projectedTypeName = projectedTypeName,
            helperType = existing?.helperType,
            runtimeClassName = existing?.runtimeClassName,
            defaultInterface = existing?.defaultInterface,
            isRuntimeClass = false,
            isWindowsRuntimeType = true,
            signature = signature,
            enumAbiValue = { value -> abiValue(value as T) },
            enumEntries = enumEntries as Array<Any>,
        )
        WinRTValueBoxing.clearRuntimeClassProjectionPlans()
        return existing == null ||
            existing.projectedTypeName != projectedTypeName ||
            existing.signature != signature ||
            existing.enumAbiValue == null
    }

    fun <T : Any> registerInt32EnumType(
        type: KClass<T>,
        projectedTypeName: String,
        signature: String,
        enumEntries: Array<T>,
    ): Boolean =
        registerEnumType(
            type = type,
            projectedTypeName = projectedTypeName,
            signature = signature,
            abiValue = { value -> (value as WinRTInt32EnumValue).abiValue },
            enumEntries = enumEntries,
        )

    fun <T : Any> registerUInt32EnumType(
        type: KClass<T>,
        projectedTypeName: String,
        signature: String,
        enumEntries: Array<T>,
    ): Boolean =
        registerEnumType(
            type = type,
            projectedTypeName = projectedTypeName,
            signature = signature,
            abiValue = { value -> (value as WinRTUInt32EnumValue).abiValue.toInt() },
            enumEntries = enumEntries,
        )

    fun registerDefaultInterfaceType(
        runtimeClass: KClass<*>,
        defaultInterface: KClass<*>,
        defaultInterfaceId: Guid? = null,
    ): Boolean {
        ensureProjectionMappingsRegistered()
        explicitProjectedTypeName(runtimeClass)?.let { projectedTypeName ->
            registerTypeDescriptor(
                type = runtimeClass,
                projectedTypeName = projectedTypeName,
                helperType = findCustomHelperTypeMapping(runtimeClass),
                runtimeClassName = inferRuntimeClassName(runtimeClass) ?: runtimeClass.registeredWinRTType()?.runtimeClassName,
                defaultInterface = defaultInterface,
                isRuntimeClass = runtimeClass.registeredWinRTType()?.isRuntimeClass == true,
                isWindowsRuntimeType = true,
                guid = defaultInterfaceId,
                iid = defaultInterfaceId,
            )
        }
        return runtimeClassToDefaultInterfaceMappings.putIfAbsent(runtimeClass, defaultInterface) == null
    }

    fun registerDefaultInterfaceTypeName(
        runtimeClassName: String,
        defaultInterfaceName: String,
        defaultInterfaceSignature: String? = null,
    ): Boolean {
        require(runtimeClassName.isNotBlank()) { "Runtime class name must not be blank." }
        require(defaultInterfaceName.isNotBlank()) { "Default interface name must not be blank." }
        ensureProjectionMappingsRegistered()
        val existing = WinRTTypeRegistry.findRuntimeClassInfo(runtimeClassName)
        val normalizedSignature = defaultInterfaceSignature?.takeIf(String::isNotBlank)
        WinRTTypeRegistry.registerRuntimeClassInfo(
            runtimeClassName = runtimeClassName,
            defaultInterfaceName = defaultInterfaceName,
            defaultInterfaceSignature = normalizedSignature,
            isProjectedRuntimeClass = true,
        )
        return existing == null ||
            existing.defaultInterfaceName != defaultInterfaceName ||
            (normalizedSignature != null && existing.defaultInterfaceSignature != normalizedSignature)
    }

    @WinRTProjectionLookup
    fun findCustomHelperTypeMapping(
        publicType: KClass<*>,
        filterToRuntimeClass: Boolean = false,
    ): KClass<*>? {
        ensureProjectionMappingsRegistered()
        val registered = publicType.registeredWinRTType()
        if (filterToRuntimeClass && registered?.isRuntimeClass != true) {
            return null
        }

        registered?.helperType?.let { return it }
        customTypeToHelperTypeMappings[publicType]?.let { return it }
        return null
    }

    @WinRTProjectionLookup
    fun findCustomPublicTypeForAbiType(
        abiType: KClass<*>,
    ): KClass<*>? {
        ensureProjectionMappingsRegistered()
        return WinRTTypeRegistry.findByHelperClass(abiType)?.kClass
    }

    internal fun findCustomKClassForAbiTypeName(
        abiTypeName: String,
    ): KClass<*>? {
        ensureProjectionMappingsRegistered()
        return WinRTTypeRegistry.findByName(abiTypeName)?.kClass
    }

    @WinRTProjectionLookup
    fun findCustomAbiTypeNameForType(
        type: KClass<*>,
    ): String? {
        ensureProjectionMappingsRegistered()
        val registered = type.registeredWinRTType() ?: return null
        if (registered.isWindowsRuntimeType || registered.isRuntimeClass) {
            return registered.projectedTypeName
        }
        return null
    }

    @WinRTProjectionLookup
    fun isTypeWindowsRuntimeType(
        type: KClass<*>,
    ): Boolean {
        ensureProjectionMappingsRegistered()
        // A negative classification must not pin an unregistered class or its loader.
        val candidate = WinRTTypeClassifier.primitiveArrayElementType(type)
            ?: TypeNameSupport.registeredReferenceArrayElementType(type)
            ?: type
        if (WinRTTypeClassifier.isIntrinsicScalarOrObjectType(candidate)) return true
        val descriptor = candidate.registeredWinRTType() ?: return false
        return descriptor.isWindowsRuntimeType || descriptor.isRuntimeClass
    }

    @WinRTProjectionLookup
    fun tryGetDefaultInterfaceTypeForRuntimeClassType(
        runtimeClass: KClass<*>,
    ): KClass<*>? {
        ensureProjectionMappingsRegistered()
        runtimeClass.registeredWinRTType()?.defaultInterface?.let { return it }
        runtimeClassToDefaultInterfaceMappings[runtimeClass]?.let { return it }
        return null
    }

    @WinRTProjectionLookup
    fun tryGetDefaultInterfaceTypeNameForRuntimeClassName(
        runtimeClassName: String,
    ): String? {
        ensureProjectionMappingsRegistered()
        return WinRTTypeRegistry.findRuntimeClassInfo(runtimeClassName)?.defaultInterfaceName
    }

    @WinRTProjectionLookup
    fun tryGetDefaultInterfaceSignatureForRuntimeClassName(
        runtimeClassName: String,
    ): String? {
        ensureProjectionMappingsRegistered()
        return WinRTTypeRegistry.findRuntimeClassInfo(runtimeClassName)?.defaultInterfaceSignature
    }

    internal fun isProjectedRuntimeClassName(
        runtimeClassName: String,
    ): Boolean {
        ensureProjectionMappingsRegistered()
        return WinRTTypeRegistry.isProjectedRuntimeClassName(runtimeClassName)
    }

    internal fun clearRegistriesForTests() {
        WinUIAuthoredTypeMetadata.clearForTests()
        customTypeToHelperTypeMappings.clear()
        runtimeClassToDefaultInterfaceMappings.clear()
        WinRTTypeRegistry.clearForTests()
        ValueBoxingMetadata.clearDynamicDescriptorsForTests()
        ValueBoxingInterop.clearDynamicAdaptersForTests()
        WinRTValueBoxingRegistration.clearDelegateProjectionsForTests()
        WinRTValueBoxing.clearRuntimeClassProjectionPlans()
        clearProjectionMappingsForTests()
        ensureProjectionMappingsRegistered()
    }

    private fun explicitProjectedTypeName(type: KClass<*>): String? =
        type.registeredWinRTType()?.projectedTypeName

    @Suppress("UNCHECKED_CAST")
    private fun registerTypeDescriptor(
        type: KClass<*>,
        projectedTypeName: String,
        helperType: KClass<*>?,
        runtimeClassName: String?,
        defaultInterface: KClass<*>?,
        isRuntimeClass: Boolean,
        isWindowsRuntimeType: Boolean,
        guid: Guid? = null,
        iid: Guid? = null,
        signature: String? = null,
        enumAbiValue: ((Any) -> Int)? = null,
        enumEntries: Array<Any>? = null,
    ) {
        val kClass = type as KClass<Any>
        WinRTTypeRegistry.update(kClass) { existing ->
            WinRTTypeId(
                kClass = kClass,
                projectedTypeName = projectedTypeName,
                guid = guid ?: existing?.guid,
                iid = iid ?: existing?.iid,
                signature = signature ?: existing?.signature,
                enumAbiValue = enumAbiValue ?: existing?.enumAbiValue,
                enumEntries = enumEntries ?: existing?.enumEntries,
                isExceptionType = existing?.isExceptionType == true,
                helperType = helperType ?: existing?.helperType,
                defaultInterface = defaultInterface ?: existing?.defaultInterface,
                boxedName = existing?.boxedName,
                runtimeClassName = runtimeClassName ?: existing?.runtimeClassName,
                vftblType = existing?.vftblType,
                isDelegate = existing?.isDelegate == true,
                isRuntimeClass = isRuntimeClass || existing?.isRuntimeClass == true,
                isWindowsRuntimeType = isWindowsRuntimeType || existing?.isWindowsRuntimeType == true,
                aliases = existing?.aliases.orEmpty(),
            )
        }
    }

    private fun inferRuntimeClassName(type: KClass<*>): String? =
        type.registeredWinRTType()?.runtimeClassName
            ?: findCustomAbiTypeNameForType(type)?.takeIf(::isProjectedRuntimeClassName)
            ?: type.registeredWinRTType()?.takeIf { it.isRuntimeClass }?.projectedTypeName
}
