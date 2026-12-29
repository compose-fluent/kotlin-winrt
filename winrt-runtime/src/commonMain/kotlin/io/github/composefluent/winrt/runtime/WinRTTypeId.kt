package io.github.composefluent.winrt.runtime

import kotlin.reflect.KClass

data class WinRTTypeId<T : Any>(
    val kClass: KClass<T>,
    val projectedTypeName: String,
    val guid: Guid? = null,
    val iid: Guid? = null,
    val signature: String? = null,
    val enumAbiValue: ((T) -> Int)? = null,
    /** All enum constants for this type, populated at registration time.  Non-null iff [enumAbiValue] is non-null. */
    val enumEntries: Array<T>? = null,
    /** Whether this type is a Kotlin exception / Error subtype, registered explicitly at registration time. */
    val isExceptionType: Boolean = false,
    val helperType: KClass<*>? = null,
    val defaultInterface: KClass<*>? = null,
    val boxedName: String? = null,
    val runtimeClassName: String? = null,
    val vftblType: KClass<*>? = null,
    val isDelegate: Boolean = false,
    val isRuntimeClass: Boolean = false,
    val isWindowsRuntimeType: Boolean = false,
    val aliases: Set<String> = emptySet(),
)

data class WinRTRuntimeClassInfo(
    val runtimeClassName: String,
    val defaultInterfaceName: String? = null,
    val defaultInterfaceSignature: String? = null,
    val isProjectedRuntimeClass: Boolean = false,
)

// Most projected types have exactly one spelling. Keep that public alias without
// allocating a mutable hash table for every descriptor.
internal fun Set<String>.withProjectionAlias(name: String): Set<String> = when {
    isEmpty() -> setOf(name)
    name in this -> this
    else -> this + name
}

object WinRTTypeRegistry {
    @kotlin.concurrent.Volatile
    internal var referenceArgumentGeneration: Any = Any()
        private set

    // A single-key lookup needs only its map's synchronization. Mutations and reads spanning
    // indexes use the same recursive lock as built-in and generated projection registration.
    private val lock get() = Projections.mappingRegistrationLock
    private val byClass = ConcurrentCacheMap<KClass<*>, WinRTTypeId<*>>()
    private val byName = ConcurrentCacheMap<String, WinRTTypeId<*>>()
    private val handleNames = mutableMapOf<HandleName, List<String>>()
    private val byHelperClass = ConcurrentCacheMap<KClass<*>, WinRTTypeId<*>>()
    private val runtimeClassInfoByName = ConcurrentCacheMap<String, WinRTRuntimeClassInfo>()

    fun register(typeId: WinRTTypeId<*>) {
        lock.withLock { index(typeId) }
    }

    @Suppress("UNCHECKED_CAST")
    @WinRTProjectionLookup
    fun <T : Any> findByClass(type: KClass<T>): WinRTTypeId<T>? {
        projectionTypeDirectory?.ensureClass(type)
        return byClass[type] as? WinRTTypeId<T>
    }

    @WinRTProjectionLookup
    fun findByName(name: String): WinRTTypeId<*>? {
        projectionTypeDirectory?.ensureName(name)
        return byName[name]
    }

    @WinRTProjectionLookup
    fun findByProjectedName(projectedTypeName: String): WinRTTypeId<*>? = findByName(projectedTypeName)

    /**
     * Resolves the kind of a statically supplied type handle without relying on
     * the Kotlin package spelling. Generated handles use lowercase names while
     * WinMD metadata keeps the original casing; the IID disambiguates aliases.
     */
    internal fun findByTypeHandle(typeHandle: WinRTTypeHandle): WinRTTypeId<*>? {
        projectionTypeDirectory?.ensureHandle(typeHandle)
        return byName[typeHandle.projectedTypeName] ?: findFoldedHandle(typeHandle)
    }

    private fun findFoldedHandle(typeHandle: WinRTTypeHandle): WinRTTypeId<*>? {
        val name = typeHandle.projectedTypeName
        return lock.withLock {
            // An exact match may have been published while acquiring the lock. It wins even
            // with a different IID. For a folded collision the oldest active spelling wins.
            byName[name] ?: handleNames[HandleName(name, typeHandle.interfaceId)]?.first()?.let { byName[it] }
        }
    }

    @WinRTProjectionLookup
    fun findByHelperClass(helperType: KClass<*>): WinRTTypeId<*>? {
        projectionTypeDirectory?.ensureClass(helperType)
        return byHelperClass[helperType]
    }

    fun registerRuntimeClassInfo(
        runtimeClassName: String,
        defaultInterfaceName: String? = null,
        defaultInterfaceSignature: String? = null,
        isProjectedRuntimeClass: Boolean = false,
    ) {
        require(runtimeClassName.isNotBlank()) { "Runtime class name must not be blank." }
        lock.withLock {
            mergeRuntimeClassInfo(runtimeClassName, defaultInterfaceName, defaultInterfaceSignature, isProjectedRuntimeClass)
        }
    }

    @WinRTProjectionLookup
    fun findRuntimeClassInfo(runtimeClassName: String): WinRTRuntimeClassInfo? {
        projectionTypeDirectory?.ensureName(runtimeClassName)
        return runtimeClassInfoByName[runtimeClassName]
    }

    @WinRTProjectionLookup
    fun isProjectedRuntimeClassName(runtimeClassName: String): Boolean {
        projectionTypeDirectory?.ensureName(runtimeClassName)
        return lock.withLock {
            runtimeClassInfoByName[runtimeClassName]?.isProjectedRuntimeClass == true ||
                byName[runtimeClassName]?.isRuntimeClass == true
        }
    }

    fun registerAlias(
        type: KClass<*>,
        alias: String,
    ) {
        lock.withLock {
            val existing = byClass[type] ?: return
            if (byName[alias] === existing && alias in existing.aliases) return
            @Suppress("UNCHECKED_CAST")
            index(
                (existing as WinRTTypeId<Any>).copy(
                    aliases = existing.aliases.withProjectionAlias(alias),
                ),
            )
        }
    }

    @WinRTProjectionLookup
    @Suppress("UNCHECKED_CAST")
    fun <T : Any> update(
        type: KClass<T>,
        transform: (WinRTTypeId<T>?) -> WinRTTypeId<T>,
    ): WinRTTypeId<T> {
        projectionTypeDirectory?.ensureClass(type)
        return lock.withLock { transform(byClass[type] as? WinRTTypeId<T>).also { index(it) } }
    }

    /** Incremental registration must retain the rest of an existing descriptor, including enum and exception metadata. */
    internal fun <T : Any> registerMetadata(
        type: KClass<T>,
        projectedTypeName: String,
        helperType: KClass<*>? = null,
        guid: Guid? = null,
        iid: Guid? = null,
        signature: String? = null,
        boxedName: String? = null,
        runtimeClassName: String? = null,
        defaultInterface: KClass<*>? = null,
        isRuntimeClass: Boolean = false,
        enumAbiValue: ((T) -> Int)? = null,
        enumEntries: Array<T>? = null,
    ) {
        update(type) { existing ->
            WinRTTypeId(
                kClass = type,
                projectedTypeName = projectedTypeName,
                guid = guid ?: existing?.guid,
                iid = iid ?: existing?.iid,
                signature = signature ?: existing?.signature,
                enumAbiValue = enumAbiValue ?: existing?.enumAbiValue,
                enumEntries = enumEntries ?: existing?.enumEntries,
                isExceptionType = existing?.isExceptionType == true,
                helperType = helperType ?: existing?.helperType,
                defaultInterface = defaultInterface ?: existing?.defaultInterface,
                boxedName = boxedName ?: existing?.boxedName,
                runtimeClassName = runtimeClassName ?: existing?.runtimeClassName,
                vftblType = existing?.vftblType,
                isDelegate = existing?.isDelegate == true,
                isRuntimeClass = isRuntimeClass || existing?.isRuntimeClass == true,
                isWindowsRuntimeType = true,
                aliases = existing?.aliases.orEmpty(),
            )
        }
    }

    // The directory and Metadata can reach us in either order. Under the mapping lock,
    // inspect the active indexes directly, without re-entering a class initializer.
    @Suppress("UNCHECKED_CAST")
    internal fun <T : Any> registerGenerated(
        type: KClass<T>,
        name: String,
        kind: String,
        iid: Guid?,
        defaultInterface: KClass<*>?,
        defaultInterfaceName: String?,
        defaultInterfaceSignature: String?,
    ) {
        val existing = byClass[type] as? WinRTTypeId<T>
        val runtimeClass = kind == "RuntimeClass"
        val typed = defaultInterface != null
        if (runtimeClass && existing?.isRuntimeClass == true && existing.isWindowsRuntimeType &&
            existing.projectedTypeName == name && existing.runtimeClassName == name &&
            byName[name] === existing && name in existing.aliases && (iid == null || existing.iid == iid)) {
            if (!typed) return
            val info = runtimeClassInfoByName[name]
            if (existing.guid == iid && existing.defaultInterface == defaultInterface &&
                existing.helperType == type && byHelperClass[type] === existing &&
                info?.defaultInterfaceName == defaultInterfaceName && info?.defaultInterfaceSignature == defaultInterfaceSignature) return
        }
        index(
            WinRTTypeId(
                kClass = type,
                projectedTypeName = name,
                guid = if (typed) iid else existing?.guid,
                iid = iid ?: existing?.iid,
                signature = existing?.signature,
                enumAbiValue = existing?.enumAbiValue,
                enumEntries = existing?.enumEntries,
                isExceptionType = existing?.isExceptionType == true,
                helperType = if (typed) type else existing?.helperType,
                defaultInterface = defaultInterface ?: existing?.defaultInterface,
                boxedName = existing?.boxedName,
                runtimeClassName = if (runtimeClass) name else existing?.runtimeClassName,
                vftblType = existing?.vftblType,
                isDelegate = kind == "Delegate" || existing?.isDelegate == true,
                isRuntimeClass = runtimeClass || existing?.isRuntimeClass == true,
                isWindowsRuntimeType = true,
                aliases = existing?.aliases.orEmpty().withProjectionAlias(name),
            ),
            defaultInterfaceName,
            defaultInterfaceSignature,
        )
    }

    inline fun <reified T : Any> register(
        projectedTypeName: String,
        guid: Guid? = null,
        iid: Guid? = null,
        signature: String? = null,
        noinline enumAbiValue: ((T) -> Int)? = null,
        enumEntries: Array<T>? = null,
        isExceptionType: Boolean = false,
        helperType: KClass<*>? = null,
        defaultInterface: KClass<*>? = null,
        boxedName: String? = null,
        runtimeClassName: String? = null,
        vftblType: KClass<*>? = null,
        isDelegate: Boolean = false,
        isRuntimeClass: Boolean = false,
        isWindowsRuntimeType: Boolean = false,
        aliases: Set<String> = emptySet(),
    ): WinRTTypeId<T> =
        WinRTTypeId(
            kClass = T::class,
            projectedTypeName = projectedTypeName,
            guid = guid,
            iid = iid,
            signature = signature,
            enumAbiValue = enumAbiValue,
            enumEntries = enumEntries,
            isExceptionType = isExceptionType,
            helperType = helperType,
            defaultInterface = defaultInterface,
            boxedName = boxedName,
            runtimeClassName = runtimeClassName,
            vftblType = vftblType,
            isDelegate = isDelegate,
            isRuntimeClass = isRuntimeClass,
            isWindowsRuntimeType = isWindowsRuntimeType,
            aliases = aliases,
        ).also(::register)

    @WinRTProjectionLookup
    inline fun <reified T : Any> find(): WinRTTypeId<T>? = findByClass(T::class)

    internal fun clearForTests() {
        lock.withLock {
            clearGeneratedProjectionTypeOwnersForTests()
            projectionTypeDirectory?.clearForTests()
            byClass.clear()
            byName.clear()
            handleNames.clear()
            byHelperClass.clear()
            runtimeClassInfoByName.clear()
            clearProjectionMappingsForTests()
            typesChanged()
        }
    }

    internal fun typesChanged() {
        // Publish every name, alias and helper before retiring the old lookup generation.
        TypeNameSupport.invalidateTypeLookups()
        invalidateTypeProjectionNameCache()
        referenceArgumentGeneration = Any()
    }

    /** Callers hold [lock]. Adds the new names before dropping stale ones, so lookups never miss a registered type. */
    private fun index(
        typeId: WinRTTypeId<*>,
        defaultInterfaceName: String? = null,
        defaultInterfaceSignature: String? = null,
    ) {
        val previous = byClass[typeId.kClass]
        val runtimeClassName = typeId.runtimeClassName ?: typeId.projectedTypeName.takeIf { typeId.isRuntimeClass }
        if (!runtimeClassName.isNullOrBlank()) {
            mergeRuntimeClassInfo(runtimeClassName, defaultInterfaceName, defaultInterfaceSignature, typeId.isRuntimeClass)
        }
        byClass[typeId.kClass] = typeId
        typeId.forEachIndexedName { name ->
            val oldIid = byName[name]?.iid
            if (oldIid != typeId.iid) {
                if (oldIid != null) removeHandleName(name, oldIid)
                typeId.iid?.let { iid ->
                    val key = HandleName(name, iid)
                    handleNames[key] = handleNames[key]?.plus(name) ?: listOf(name)
                }
            }
            byName[name] = typeId
        }
        typeId.helperType?.let { helper -> byHelperClass[helper] = typeId }
        if (previous != null && previous !== typeId) {
            // All retained names already point to typeId. Identity also protects a spelling
            // claimed by another class between registrations, without building two sets.
            previous.forEachIndexedName { name ->
                if (byName[name] === previous) {
                    byName.remove(name)
                    previous.iid?.let { removeHandleName(name, it) }
                }
            }
            previous.helperType
                ?.takeIf { helper -> helper != typeId.helperType && byHelperClass[helper] === previous }
                ?.let(byHelperClass::remove)
        }
        typesChanged()
    }

    private fun removeHandleName(name: String, iid: Guid) {
        val key = HandleName(name, iid)
        val spellings = handleNames.getValue(key)
        if (spellings.size == 1) handleNames.remove(key) else handleNames[key] = spellings - name
    }

    private class HandleName(val name: String, val iid: Guid) {
        override fun equals(other: Any?): Boolean =
            other is HandleName && iid == other.iid && name.equals(other.name, ignoreCase = true)

        override fun hashCode(): Int {
            var hash = iid.hashCode()
            for (char in name) {
                // Match equals(ignoreCase) without allocating a normalized string. JVM can
                // compare supplementary pairs as code points, so never hash surrogate bits.
                val code = when {
                    char in 'A'..'Z' -> char.code + 32
                    char.code < 128 -> char.code
                    char.isSurrogate() -> 0
                    else -> char.uppercaseChar().lowercaseChar().code
                }
                hash = hash * 31 + code
            }
            return hash
        }
    }

    private inline fun WinRTTypeId<*>.forEachIndexedName(visit: (String) -> Unit) {
        if (projectedTypeName.isNotBlank()) visit(projectedTypeName)
        if (!runtimeClassName.isNullOrBlank() && runtimeClassName != projectedTypeName) visit(runtimeClassName)
        if (!boxedName.isNullOrBlank() && boxedName != projectedTypeName && boxedName != runtimeClassName) visit(boxedName)
        for (alias in aliases) {
            if (alias != projectedTypeName && alias != runtimeClassName && alias != boxedName && alias.isNotBlank()) visit(alias)
        }
    }

    /** Callers hold [lock]. */
    private fun mergeRuntimeClassInfo(
        runtimeClassName: String,
        defaultInterfaceName: String? = null,
        defaultInterfaceSignature: String? = null,
        isProjectedRuntimeClass: Boolean = false,
    ) {
        val existing = runtimeClassInfoByName[runtimeClassName]
        runtimeClassInfoByName[runtimeClassName] =
            WinRTRuntimeClassInfo(
                runtimeClassName = runtimeClassName,
                defaultInterfaceName = defaultInterfaceName ?: existing?.defaultInterfaceName,
                defaultInterfaceSignature = defaultInterfaceSignature ?: existing?.defaultInterfaceSignature,
                isProjectedRuntimeClass = isProjectedRuntimeClass || existing?.isProjectedRuntimeClass == true,
            )
    }
}
