package io.github.composefluent.winrt.runtime

internal class JavaTypeNameEntry(val javaClass: Class<*>, val name: ManagedTypeName)

internal actual open class PlatformTypeNames actual constructor() {
    @Volatile var recentJava: JavaTypeNameEntry? = null
    val javaNames = ConcurrentCacheMap<Class<*>, JavaTypeNameEntry>()
}

internal fun TypeProjection.resolveManagedJavaTypeName(value: Class<*>?): ManagedTypeName {
    if (value == null) return emptyManagedTypeName
    val cache = ManagedTypeNameCache.current()
    val recent = cache?.recentJava
    val name = if (recent != null && recent.javaClass === value) recent.name else lookupJavaTypeName(cache, value)
    if (FeatureSwitches.traceCcw) traceManagedTypeName(value.kotlin, name)
    return name
}

private fun TypeProjection.lookupJavaTypeName(
    generation: ManagedTypeNameCache.Generation?, value: Class<*>,
): ManagedTypeName {
    val cache = generation ?: ManagedTypeNameCache.install()
    val entry = cache.javaNames[value] ?: cache.javaNames.computeIfAbsent(value) {
        JavaTypeNameEntry(it, lookupManagedTypeName(cache, it.kotlin))
    }
    cache.recentJava = entry
    return entry.name
}
