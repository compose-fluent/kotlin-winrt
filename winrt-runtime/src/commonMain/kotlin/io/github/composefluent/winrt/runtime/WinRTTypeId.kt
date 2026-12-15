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

object WinRTTypeRegistry {
    @kotlin.concurrent.Volatile
    internal var referenceArgumentGeneration: Any = Any()
        private set

    // Lookups read the maps without this lock. Writers take it so read-modify-write updates can't drop each other.
    private val lock = PlatformLock()
    private val byClass = ConcurrentCacheMap<KClass<*>, WinRTTypeId<*>>()
    private val byName = ConcurrentCacheMap<String, WinRTTypeId<*>>()
    private val byHelperClass = ConcurrentCacheMap<KClass<*>, WinRTTypeId<*>>()
    private val runtimeClassInfoByName = ConcurrentCacheMap<String, WinRTRuntimeClassInfo>()

    fun register(typeId: WinRTTypeId<*>) {
        lock.withLock { index(typeId) }
        typesChanged()
    }

    @Suppress("UNCHECKED_CAST")
    fun <T : Any> findByClass(type: KClass<T>): WinRTTypeId<T>? = byClass[type] as? WinRTTypeId<T>

    fun findByName(name: String): WinRTTypeId<*>? = byName[name]

    fun findByProjectedName(projectedTypeName: String): WinRTTypeId<*>? = findByName(projectedTypeName)

    /**
     * Resolves the kind of a statically supplied type handle without relying on
     * the Kotlin package spelling. Generated handles use lowercase names while
     * WinMD metadata keeps the original casing; the IID disambiguates aliases.
     */
    internal fun findByTypeHandle(typeHandle: WinRTTypeHandle): WinRTTypeId<*>? =
        byName[typeHandle.projectedTypeName]
            ?: byName.firstValueOrNull { name, candidate ->
                name.equals(typeHandle.projectedTypeName, ignoreCase = true) &&
                    candidate.iid == typeHandle.interfaceId
            }

    fun findByHelperClass(helperType: KClass<*>): WinRTTypeId<*>? = byHelperClass[helperType]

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

    fun findRuntimeClassInfo(runtimeClassName: String): WinRTRuntimeClassInfo? =
        runtimeClassInfoByName[runtimeClassName]

    fun isProjectedRuntimeClassName(runtimeClassName: String): Boolean =
        runtimeClassInfoByName[runtimeClassName]?.isProjectedRuntimeClass == true ||
            byName[runtimeClassName]?.isRuntimeClass == true

    fun registerAlias(
        type: KClass<*>,
        alias: String,
    ) {
        lock.withLock {
            val existing = byClass[type] ?: return
            @Suppress("UNCHECKED_CAST")
            index(
                (existing as WinRTTypeId<Any>).copy(
                    aliases = existing.aliases + alias,
                ),
            )
        }
        typesChanged()
    }

    fun <T : Any> update(
        type: KClass<T>,
        transform: (WinRTTypeId<T>?) -> WinRTTypeId<T>,
    ): WinRTTypeId<T> {
        val updated = lock.withLock { transform(findByClass(type)).also(::index) }
        typesChanged()
        return updated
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

    inline fun <reified T : Any> find(): WinRTTypeId<T>? = findByClass(T::class)

    internal fun clearForTests() {
        Projections.mappingRegistrationLock.withLock {
            clearGeneratedProjectionTypeOwnersForTests()
            lock.withLock {
                byClass.clear()
                byName.clear()
                byHelperClass.clear()
                runtimeClassInfoByName.clear()
            }
            clearProjectionMappingsForTests()
            typesChanged()
        }
    }

    private fun typesChanged() {
        invalidateTypeProjectionNameCache()
        referenceArgumentGeneration = Any()
    }

    /** Callers hold [lock]. Adds the new names before dropping stale ones, so lookups never miss a registered type. */
    private fun index(typeId: WinRTTypeId<*>) {
        val previous = byClass[typeId.kClass]
        byClass[typeId.kClass] = typeId
        val names = typeId.indexedNames()
        names.forEach { name -> byName[name] = typeId }
        typeId.helperType?.let { helper -> byHelperClass[helper] = typeId }
        if (previous != null) {
            (previous.indexedNames() - names).forEach { name ->
                if (byName[name] == previous) byName.remove(name)
            }
            previous.helperType
                ?.takeIf { helper -> helper != typeId.helperType && byHelperClass[helper] == previous }
                ?.let(byHelperClass::remove)
        }
        val runtimeClassName =
            typeId.runtimeClassName
                ?: typeId.projectedTypeName.takeIf { typeId.isRuntimeClass }
        if (!runtimeClassName.isNullOrBlank()) {
            mergeRuntimeClassInfo(runtimeClassName, isProjectedRuntimeClass = typeId.isRuntimeClass)
        }
    }

    private fun WinRTTypeId<*>.indexedNames(): Set<String> =
        (listOfNotNull(projectedTypeName, runtimeClassName, boxedName) + aliases).filterTo(mutableSetOf()) { it.isNotBlank() }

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
