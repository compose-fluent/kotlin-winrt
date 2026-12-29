@file:OptIn(io.github.composefluent.winrt.runtime.InternalWinRTApi::class)

package io.github.composefluent.winrt.runtime

import java.util.concurrent.ConcurrentHashMap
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
class GeneratedProjectionModule internal constructor(
    internal val records: Array<String>,
    internal val tables: JvmProjectionIndex.Tables,
    internal val dispatch: ((Int) -> GeneratedProjectionBlock)?,
    internal val indexed: Boolean,
    internal val dependencies: String = "",
    internal val loader: ClassLoader? = dispatch?.javaClass?.classLoader,
) {
    @Volatile
    internal var installedGeneration: Any? = null
}

/** Compatibility entry point for artifacts compiled before the producer emitted indexes. */
@InternalWinRTApi
fun generatedProjectionModule(vararg blocks: GeneratedProjectionBlock): GeneratedProjectionModule {
    val records = Array(blocks.size) { blocks[it].index }
    return GeneratedProjectionModule(records, JvmProjectionIndex.encode(records.asList()), { blocks[it] }, false)
}

/** The producer transfers its constant pools. No block, slot, class or GUID is resolved here. */
@InternalWinRTApi
fun generatedIndexedProjectionModule(
    records: Array<String>,
    names: Array<String>,
    classes: Array<String>,
    interfaces: Array<String>,
    dispatch: (Int) -> GeneratedProjectionBlock,
): GeneratedProjectionModule = GeneratedProjectionModule(records, JvmProjectionIndex.Tables(
    JvmProjectionIndex(names), JvmProjectionIndex(classes), JvmProjectionIndex(interfaces),
), dispatch, true)

/** Dependencies are producer anchors, never individual projected type names. */
@InternalWinRTApi
fun generatedLinkedProjectionModule(
    records: Array<String>,
    names: Array<String>,
    classes: Array<String>,
    interfaces: Array<String>,
    dispatch: (Int) -> GeneratedProjectionBlock,
    dependencies: String,
): GeneratedProjectionModule = GeneratedProjectionModule(records, JvmProjectionIndex.Tables(
    JvmProjectionIndex(names), JvmProjectionIndex(classes), JvmProjectionIndex(interfaces),
), dispatch, true, dependencies)

/** The marker belongs to the producer, even when the runtime is loaded by its parent. */
@InternalWinRTApi
fun generatedShrinkableProjectionModule(
    records: Array<String>,
    names: Array<String>,
    classes: Array<String>,
    interfaces: Array<String>,
    loaderAnchor: KClass<*>,
    dependencies: String = "",
): GeneratedProjectionModule = GeneratedProjectionModule(records, JvmProjectionIndex.Tables(
    JvmProjectionIndex(names), JvmProjectionIndex(classes), JvmProjectionIndex(interfaces),
), null, true, dependencies, loaderAnchor.java.classLoader)

/** Both embedded IR and separately published JVM implementations install the same tables. */
@InternalWinRTApi
fun registerGeneratedProjectionTypeIndexModule(module: GeneratedProjectionModule) {
    if (module.installedGeneration === directoryGeneration) return
    // Run foreign initialization outside the registration lock and only on
    // the cold path. A directory reset must also reinstall the dependencies.
    if (module.dependencies.isNotEmpty()) {
        val loader = module.loader
        for (anchor in module.dependencies.split(',')) {
            val facade = try {
                Class.forName("io.github.composefluent.winrt.projections.support.${anchor}Kt", false, loader)
            } catch (_: ClassNotFoundException) {
                continue // Optional compile-only producer.
            }
            facade.getMethod(anchor + "Initialize").invoke(null)
        }
    }
    Projections.mappingRegistrationLock.withLock {
        if (module.installedGeneration === directoryGeneration) return
        val previous = installedDirectory
        if (previous == null || !previous.contains(module)) {
            // Check all overlapping names before publishing any of the new aliases.
            installedDirectory = JvmProjectionDirectory(previous, InstalledModule(module))
            WinRTTypeRegistry.typesChanged()
            WinRTValueBoxing.clearRuntimeClassProjectionPlans()
        }
        module.installedGeneration = directoryGeneration
    }
}

@Volatile
private var directoryGeneration = Any()

@Volatile
private var installedDirectory: JvmProjectionDirectory? = null

internal actual val projectionTypeDirectory: ProjectionTypeDirectory? get() = installedDirectory

/** Generation-local state. Resetting the directory also discards the published bits. */
private class InstalledModule(val module: GeneratedProjectionModule) {
    val tables = module.tables
    private val blocks = ConcurrentHashMap<Int, GeneratedProjectionBlock>()
    private val slots = ConcurrentHashMap<Int, ProjectionSlot>()

    fun sameLoader(other: GeneratedProjectionModule): Boolean =
        module.indexed && other.indexed &&
            module.loader === other.loader

    fun matches(table: JvmProjectionIndex, row: Int, key: String): Boolean {
        val text = module.records[table.block(row)]
        var start = table.offset(row)
        if (table === tables.names) start = text.indexOf('\t', start) + 1
        return text.getOrNull(start + key.length) == '\t' && text.regionMatches(start, key, 0, key.length)
    }

    fun slot(table: JvmProjectionIndex, row: Int): ProjectionSlot? {
        val block = table.block(row)
        val index = table.slot(row)
        val key = (block shl 16) or index
        slots[key]?.let { return it }
        val text = module.records[block]
        val start = table.offset(row)
        val end = text.indexOf('\n', start).let { if (it < 0) text.length else it }
        // The class key was matched in place. Keep only the four remaining
        // fields, without a full row, binary name, or split list per first hit.
        val name = text.indexOf('\t', start) + 1
        val kind = text.indexOf('\t', name) + 1
        val base = text.indexOf('\t', kind) + 1
        val iid = text.indexOf('\t', base) + 1
        require(name > start + 1 && kind > name + 1 && base > kind && iid > base && iid <= end) {
            "Invalid WinRT projection block $block at slot $index"
        }
        // Filter pruned rows before they can claim a name or an IID. Loading without
        // initialization preserves the separate publication/reentrancy protocol.
        val literal = if (module.dispatch == null) {
            try {
                Class.forName(text.substring(start, name - 1), false, module.loader).kotlin
            } catch (_: ClassNotFoundException) {
                return null
            }
        } else null
        val created = ProjectionSlot(this, block, index, text.substring(name, kind - 1),
            kindName(text, kind, base - 1), text.substring(base, iid - 1), text.substring(iid, end), literal)
        return slots.putIfAbsent(key, created) ?: created
    }

    private fun kindName(text: String, start: Int, end: Int): String {
        val length = end - start
        if (length == "Interface".length && text.regionMatches(start, "Interface", 0, length)) return "Interface"
        if (length == "RuntimeClass".length && text.regionMatches(start, "RuntimeClass", 0, length)) return "RuntimeClass"
        return text.substring(start, end)
    }

    fun resolve(block: Int, index: Int, initialize: Boolean): KClass<*> {
        // Keep producer code outside computeIfAbsent. Class loading may re-enter this directory.
        val resolver = blocks[block] ?: requireNotNull(module.dispatch)(block).let { blocks.putIfAbsent(block, it) ?: it }
        return resolver.resolve(index, initialize)
    }

    fun initialize(block: Int, index: Int, literal: KClass<*>?): KClass<*> {
        if (module.dispatch != null) return resolve(block, index, true)
        val type = requireNotNull(literal)
        val binaryName = type.javaObjectType.name
        Class.forName(binaryName, true, module.loader)
        try {
            Class.forName("$binaryName\$Metadata", true, module.loader)
        } catch (_: ClassNotFoundException) {
            // Some projections have no Metadata companion.
        }
        return type
    }

    fun named(name: String): ProjectionSlot? {
        val names = tables.names
        names.candidates(name.hashCode()) { row ->
            if (matches(names, row, name)) return slot(names, row)
        }
        return null
    }

    // Compare packed rows first. Installing overlapping subsets from one producer should
    // not load thousands of classes, and colliding hashes need an exact name comparison.
    fun checkOverlap(previous: InstalledModule) {
        val names = tables.names
        val other = previous.tables.names
        val sharedLoader = sameLoader(previous.module)
        var cursor = 0
        for (row in 0 until names.size) {
            val hash = names.hash(row)
            while (cursor < other.size && other.hash(cursor) < hash) cursor++
            if (cursor == other.size) break
            var i = cursor
            while (i < other.size && other.hash(i) == hash) {
                val text = module.records[names.block(row)]
                val start = names.offset(row)
                val oldText = previous.module.records[other.block(i)]
                val oldStart = other.offset(i)
                if (sharedLoader) {
                    val end = text.indexOf('\n', start).let { if (it < 0) text.length else it }
                    val length = end - start
                    if (text.regionMatches(start, oldText, oldStart, length) &&
                        (oldStart + length == oldText.length || oldText[oldStart + length] == '\n')) break
                }
                val from = text.indexOf('\t', start) + 1
                val name = text.substring(from, text.indexOf('\t', from))
                if (previous.matches(other, i, name)) {
                    val next = slot(names, row) ?: break
                    previous.slot(other, i)?.checkOwner(next.literal(), next.kind, next.base, next.iid)
                    break
                }
                i++
            }
        }
    }
}

private class ProjectionSlot(
    private val module: InstalledModule,
    private val block: Int,
    private val index: Int,
    val name: String,
    val kind: String,
    val base: String,
    iidText: String,
    literal: KClass<*>?,
) {
    val iid = iidText.takeIf(String::isNotEmpty)?.let(::Guid)
    @Volatile private var resolvedClass: KClass<*>? = literal
    @Volatile private var published = false

    // Resolve in the producer's loader. Keep this separate from publication:
    // metadata may re-enter or fail after the literal has already been checked.
    fun literal(): KClass<*> = resolvedClass ?: module.resolve(block, index, false).also { resolvedClass = it }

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
        if (this in active) return
        active.add(this)
        try {
            val type = module.initialize(block, index, resolvedClass)
            Projections.mappingRegistrationLock.withLock {
                if (!published) {
                    registerResolvedGeneratedProjectionTypeIndex(type, name, kind, base, iid)
                    published = true
                }
            }
        } finally {
            active.removeAt(active.lastIndex)
        }
    }

    companion object {
        // Class initialization is nested on this thread. Retain just the
        // reusable stack storage, never an entry for an already resolved slot.
        private val initializing = ThreadLocal.withInitial { ArrayList<ProjectionSlot>(4) }
    }
}

/** Immutable module order. Adding a module shares prior resolvers and publication state. */
private class JvmProjectionDirectory(previous: JvmProjectionDirectory?, added: InstalledModule) :
    ProjectionTypeDirectory {
    private val modules: Array<InstalledModule> = previous?.modules?.plus(added) ?: arrayOf(added)
    private val names = ConcurrentHashMap<String, ProjectionSlot>()
    private val classes = ConcurrentHashMap<String, List<ProjectionSlot>>()
    private val interfaces = ConcurrentHashMap<Guid, List<ProjectionSlot>>()

    init {
        previous?.modules?.forEach { added.checkOverlap(it) }
        for ((name, owner) in GeneratedProjectionTypeOwners.owners) {
            added.named(name)?.checkOwner(owner.type, owner.kind, owner.base, owner.iid)
        }
    }

    fun contains(module: GeneratedProjectionModule): Boolean = modules.any {
        it.sameLoader(module) && it.module.records.contentEquals(module.records)
    }

    // A later, compatible declaration may supply an IID missing from an older artifact.
    private fun named(name: String): ProjectionSlot? {
        names[name]?.let { return it }
        var found: ProjectionSlot? = null
        for (module in modules) {
            val slot = module.named(name) ?: continue
            if (found == null || slot.iid != null) found = slot
            if (slot.iid != null) break
        }
        val slot = found ?: return null
        names[slot.name] = slot
        return slot
    }

    private fun aliases(binaryName: String): List<ProjectionSlot> {
        classes[binaryName]?.let { return it }
        var first: ProjectionSlot? = null
        var found: MutableList<ProjectionSlot>? = null
        for (module in modules) {
            val table = module.tables.classes
            table.candidates(binaryName.hashCode()) { row ->
                if (module.matches(table, row, binaryName)) {
                    val slot = module.slot(table, row) ?: return@candidates
                    // Publishing the descriptor checks this exact name. A single
                    // module already established its unique slot from the class
                    // index. Multiple modules must still resolve IID enrichment.
                    val owner = if (modules.size == 1) {
                        names.putIfAbsent(slot.name, slot)
                        slot
                    } else requireNotNull(named(slot.name))
                    val previous = first
                    if (previous == null) first = owner
                    else if (owner !== previous) {
                        val matches = found ?: arrayListOf(previous).also { found = it }
                        if (owner !in matches) matches.add(owner)
                    }
                }
            }
        }
        val result = found ?: listOf(first ?: return emptyList())
        classes[binaryName] = result
        return result
    }

    override fun ensureClass(type: KClass<*>) {
        val matches = aliases(type.javaObjectType.name)
        for (i in matches.indices) matches[i].ensure(type)
    }

    override fun ensureName(name: String) {
        named(name)?.ensure()
    }

    override fun ensureHandle(handle: WinRTTypeHandle) {
        val name = handle.projectedTypeName
        named(name)?.let {
            it.ensure()
            return
        }
        // Kotlin handle names use lowercase packages. The registry keeps the earliest
        // active spelling for a folded name, and gives an exact match precedence.
        val binary = aliases(name)
        for (i in binary.indices) binary[i].ensure()
        val matches = interfaceAliases(handle.interfaceId)
        for (i in matches.indices) {
            val slot = matches[i]
            if (slot.name.equals(name, ignoreCase = true)) slot.ensure()
        }
    }

    private fun interfaceAliases(iid: Guid): List<ProjectionSlot> {
        interfaces[iid]?.let { return it }
        var found: MutableList<ProjectionSlot>? = null
        for (module in modules) {
            val table = module.tables.interfaces
            table.candidates(JvmProjectionIndex.interfaceHash(iid)) { row ->
                val slot = module.slot(table, row) ?: return@candidates
                if (slot.iid == iid) {
                    val owner = if (modules.size == 1) slot else requireNotNull(named(slot.name))
                    val matches = found ?: mutableListOf<ProjectionSlot>().also { found = it }
                    if (owner !in matches) matches.add(owner)
                }
            }
        }
        val result = found ?: return emptyList()
        // The first interface is the IID owner. Runtime classes and additional aliases
        // retain their relative order for case-insensitive handle matching.
        val primary = result.indexOfFirst { it.kind == "Interface" }
        if (primary > 0) result.add(0, result.removeAt(primary))
        interfaces[iid] = result
        return result
    }

    override fun ensureInterface(iid: Guid) {
        interfaceAliases(iid).firstOrNull()?.takeIf { it.kind == "Interface" }?.ensure()
    }

    override fun checkOwner(name: String, type: KClass<*>, kind: String, base: String, iid: Guid?) {
        named(name)?.checkOwner(type, kind, base, iid)
    }

    override fun clearForTests() {
        installedDirectory = null
        directoryGeneration = Any()
    }
}
