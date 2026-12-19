@file:OptIn(io.github.composefluent.winrt.runtime.InternalWinRTApi::class)

package io.github.composefluent.winrt.runtime

import kotlin.reflect.KClass

/**
 * A compiler-generated dispatch table. With initialize=false every arm is a class literal.
 * With initialize=true the same arm also reads the declared Metadata companion, if present.
 * These are typed references in the producer's loader. No scanning or name-based class loading.
 */
@InternalWinRTApi
class GeneratedProjectionBlock internal constructor(
    internal val index: String,
    internal val resolve: (Int, Boolean) -> KClass<*>,
)

@InternalWinRTApi
fun generatedProjectionBlock(index: String, resolve: (Int, Boolean) -> KClass<*>): GeneratedProjectionBlock =
    GeneratedProjectionBlock(index, resolve)

@InternalWinRTApi
class GeneratedProjectionModule internal constructor(internal val blocks: Array<out GeneratedProjectionBlock>) {
    @Volatile
    internal var installedGeneration: Any? = null
}

@InternalWinRTApi
fun generatedProjectionModule(vararg blocks: GeneratedProjectionBlock): GeneratedProjectionModule =
    GeneratedProjectionModule(blocks)

/** Used by both embedded IR and separately published JVM implementation artifacts. */
@InternalWinRTApi
fun registerGeneratedProjectionTypeIndexModule(module: GeneratedProjectionModule) {
    if (module.installedGeneration === directoryGeneration) return
    val entries = ArrayList<ProjectionSlot>()
    for (block in module.blocks) {
        val records = block.index
        var start = 0
        var index = 0
        while (start < records.length) {
            val end = records.indexOf('\n', start).let { if (it < 0) records.length else it }
            fun separator(from: Int): Int = records.indexOf('\t', from).also {
                require(it in from until end) { "Invalid generated projection block at row $index" }
            }
            val name = separator(start) + 1
            val kind = separator(name) + 1
            val base = separator(kind) + 1
            val iid = separator(base) + 1
            require(name > start + 1 && kind > name + 1 && records.indexOf('\t', iid) !in iid until end)
            entries += ProjectionSlot(block, index, records.substring(start, name - 1),
                records.substring(name, kind - 1), records.substring(kind, base - 1),
                records.substring(base, iid - 1), records.substring(iid, end))
            start = end + 1
            index++
        }
    }
    // Publish all aliases together. An invalid module must not hide a previously registered owner.
    Projections.mappingRegistrationLock.withLock {
        if (module.installedGeneration === directoryGeneration) return
        installedDirectory = JvmProjectionDirectory(installedDirectory, entries)
        TypeNameSupport.invalidateTypeLookups()
        Projections.clearDerivedCaches()
        WinRTTypeRegistry.typesChanged()
        WinRTValueBoxing.clearRuntimeClassProjectionPlans()
        module.installedGeneration = directoryGeneration
    }
}

@Volatile
private var directoryGeneration = Any()

@Volatile
private var installedDirectory: JvmProjectionDirectory? = null

internal actual val projectionTypeDirectory: ProjectionTypeDirectory? get() = installedDirectory

private class ProjectionSlot(
    private val block: GeneratedProjectionBlock,
    private val index: Int,
    val binaryName: String,
    val name: String,
    val kind: String,
    val base: String,
    val iidText: String,
) {
    val iid = iidText.takeIf(String::isNotEmpty)?.let(::Guid)
    @Volatile private var published = false

    fun literal(): KClass<*> = block.resolve(index, false)

    // IR and the published initializer can both describe this block. A symbolic reference
    // with the same binary name in the same defining loader denotes the same JVM class.
    fun sameDefinition(other: ProjectionSlot): Boolean =
        binaryName == other.binaryName && kind == other.kind && base == other.base && iid == other.iid &&
            block.resolve.javaClass.classLoader === other.block.resolve.javaClass.classLoader

    fun checkOwner(type: KClass<*>, kind: String, base: String, iid: Guid?) {
        require(this.kind == kind && this.base == base &&
            (this.iid == null || iid == null || this.iid == iid) && literal() == type) {
            "Conflicting generated WinRT projection '$name' for $type. Check projection definitions and class loaders."
        }
    }

    fun ensure(expected: KClass<*>? = null) {
        if (published) return
        if (expected != null && literal() != expected) return
        // Metadata can ask for itself, directly or via another projected class. Never hold a
        // registry or slot lock across a JVM class initializer. The JVM serializes <clinit>.
        val active = initializing.get()
        if (!active.add(this)) return
        try {
            val type = block.resolve(index, true)
            Projections.mappingRegistrationLock.withLock {
                if (!published) {
                    registerGeneratedProjectionTypeIndex(type, name, kind, base, iidText)
                    published = true
                }
            }
        } finally {
            active.remove(this)
        }
    }

    companion object {
        private val initializing = ThreadLocal.withInitial { mutableSetOf<ProjectionSlot>() }
    }
}

/** Immutable name indexes. A later module reuses every already installed slot and its state. */
private class JvmProjectionDirectory(previous: JvmProjectionDirectory?, entries: List<ProjectionSlot>) :
    ProjectionTypeDirectory {
    private val names: MutableMap<String, ProjectionSlot> = HashMap(previous?.names.orEmpty())
    private val classes: MutableMap<String, ProjectionSlot> = HashMap(previous?.classes.orEmpty())
    private val aliases: MutableMap<String, List<ProjectionSlot>> = HashMap(previous?.aliases.orEmpty())
    private val interfaces: MutableMap<Guid, ProjectionSlot> = HashMap(previous?.interfaces.orEmpty())
    private val alternateNames: MutableMap<Guid, List<ProjectionSlot>> = HashMap(previous?.alternateNames.orEmpty())

    init {
        for (entry in entries) {
            val prior = names[entry.name]
            if (prior != null && prior.sameDefinition(entry)) continue
            GeneratedProjectionTypeOwners.owners[entry.name]?.let {
                entry.checkOwner(it.type, it.kind, it.base, it.iid)
            }
            if (prior != null) {
                prior.checkOwner(entry.literal(), entry.kind, entry.base, entry.iid)
                if (prior.iid != null || entry.iid == null) continue
            }
            names[entry.name] = entry
            val other = classes.putIfAbsent(entry.binaryName, entry)
            if (other != null) {
                aliases[entry.binaryName] = aliases[entry.binaryName].orEmpty() + entry
            }
            if (entry.iid != null) {
                val iid = entry.iid
                if (entry.kind != "Interface" || interfaces.putIfAbsent(iid, entry) != null) {
                    alternateNames[iid] = alternateNames[iid].orEmpty() + entry
                }
            }
        }
    }

    override fun ensureClass(type: KClass<*>) {
        val binaryName = type.javaObjectType.name
        classes[binaryName]?.ensure(type) ?: return
        aliases[binaryName]?.forEach { it.ensure(type) }
    }

    override fun ensureName(name: String) {
        names[name]?.ensure()
    }

    override fun ensureHandle(handle: WinRTTypeHandle) {
        val name = handle.projectedTypeName
        val direct = names[name]
        if (direct != null) {
            direct.ensure()
            return
        }
        // Kotlin handle packages are lower-case. WinRTTypeRegistry still checks the IID
        // and the oldest active spelling after these candidate descriptors are published.
        classes[name]?.ensure()
        aliases[name]?.forEach { it.ensure() }
        interfaces[handle.interfaceId]?.takeIf { it.name.equals(name, ignoreCase = true) }?.ensure()
        alternateNames[handle.interfaceId]?.forEach { if (it.name.equals(name, ignoreCase = true)) it.ensure() }
    }

    override fun ensureInterface(iid: Guid) {
        interfaces[iid]?.ensure()
    }

    override fun checkOwner(name: String, type: KClass<*>, kind: String, base: String, iid: Guid?) {
        names[name]?.checkOwner(type, kind, base, iid)
    }

    override fun clearForTests() {
        installedDirectory = null
        directoryGeneration = Any()
    }
}
