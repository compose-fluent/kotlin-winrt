package io.github.composefluent.winrt.projections.generator

import io.github.composefluent.winrt.compiler.ProjectionUsage
import io.github.composefluent.winrt.compiler.ProjectionMemberId
import io.github.composefluent.winrt.compiler.NativeProjectionEvidence
import io.github.composefluent.winrt.metadata.projectionDependencyParents
import io.github.composefluent.winrt.metadata.projectionClosureForUsage
import io.github.composefluent.winrt.metadata.projectionTraceSignature
import io.github.composefluent.winrt.metadata.traceProjectionDependencies
import io.github.composefluent.winrt.metadata.WinRTMetadataModel
import io.github.composefluent.winrt.metadata.WinRTTypeKind
import java.nio.file.Files
import java.nio.file.Path

/**
 * One application-wide demand graph. Each producer still renders its own declarations, so an
 * overlay in a dependent SDK cannot alter the ABI of its dependencies. Build tools supply the
 * producer order and storage only. All decisions about ABI and reachability live here.
 */
class ProjectionImplementationPlan @JvmOverloads constructor(
    recipes: List<NativeProjectionRecipe.Recipe>,
    inputs: List<ProjectionUsage>,
    private val evidence: NativeProjectionEvidence? = null,
) {
    private val usage = ProjectionUsage.merge(inputs)
    private val identityOnly = evidence?.provesIdentityOnly(usage) == true && recipes.none { it.context.component }
    private val closure = NativeProjectionRecipe.combinedModel(recipes, usage.types).projectionClosureForUsage(
        usage.types, ::redirectedWinUIXamlProjectionSurfaceTypeReferences,
    )
    private val contracts = closure.contracts
    private val abiOnly = closure.abiOnlyStaticInterfaces
    private val contractNames = contracts.typesByQualifiedName.keys
    // Keep the producer's complete dependency shapes (including hidden vtable slots) for
    // rendering. Resolve a shared member family against its owning declaration only.
    private val declarations = recipes.map { recipe ->
        val declarations = if (recipes.size == 1) {
            // The closure already contains this owner's complete declarations and resolved layouts.
            contracts.withWindowsSdkSelections(recipe.model.windowsSdkSelections)
        } else {
            recipe.model.selectProjectionDefinitions(contractNames)
        }
        recipe to recipe.implementationGenerator(contractNames, usage.staticMembers, abiOnly, null)
            .declarations(declarations)
    }
    private val demand = NativeInstanceMemberDemand.create(buildMap<String, KotlinTypeProjectionPlan> {
        declarations.forEach { (recipe, plan) ->
            for (type in plan.types) {
                val name = type.type.qualifiedName
                if (name in recipe.ownedTypes || name !in this) put(name, type)
            }
        }
    }.values.toList(), usage.instanceMembers,
        usage.exposedTypes, usage.constructionTypes, usage.staticMembers, abiOnly, identityOnly) { owner ->
        // Use the same winning producer as the member graph above. Dependency overlays
        // must never rename protected methods in the owner they reference.
        declarations.lastOrNull { owner in it.first.ownedTypes }?.first?.model
    }
    private val names = NativeProjectionRecipe.implementationTypeNames(contracts, usage.types, demand, abiOnly)

    fun selectedTypes(recipe: NativeProjectionRecipe.Recipe): Set<String> = recipe.ownedTypes.intersect(names)

    /** Explain only on request, using the same pruned shapes as the implementation walk. */
    fun retentionReasons(): Map<String, Set<String>> {
        val reasons = directReasons()
        val parents = demand.dependencies(contracts, abiOnly).projectionDependencyParents(
            usage.types, ::redirectedWinUIXamlProjectionSurfaceTypeReferences,
        )
        parents.forEach { (child, parent) -> reasons.getOrPut(child) { sortedSetOf() } += "dependency:$parent" }
        return reasons
    }

    /** Diagnostic output stays outside the generated source tree and its KLIB cache key. */
    fun writeRetentionReport(output: Path) {
        Files.createDirectories(output)
        val direct = directReasons()
        val owners = mutableMapOf<String, String>()
        for ((recipe) in declarations) for (name in selectedTypes(recipe)) owners[name] = recipe.owner
        val edges = sortedSetOf<String>()
        val dependencies = demand.dependencies(contracts, abiOnly)
        val parents = dependencies.traceProjectionDependencies(
            usage.types, ::redirectedWinUIXamlProjectionSurfaceTypeReferences,
        ) { owner, child, role, member ->
            edges += "$owner\t$child\t$role\t$member"
        }
        check(names == direct.keys + parents.keys) { "Native retention trace differs from the implementation closure" }
        writeRows(output.resolve("edges.tsv"), "owner\tdependency\trole\tmember", edges)
        writeRows(output.resolve("slots.tsv"),
            "interface\tslot\tconstant\tmethod-def\tmember\tin-dependency-shape", slotRows(dependencies))

        // Count each type once under its first shortest path. Other parents, including
        // links to types that are themselves roots, remain visible in edges.tsv.
        val expansions = mutableMapOf<String, Int>()
        val types = names.sorted().map { name ->
            var root = name
            while (root in parents) root = parents.getValue(root)
            expansions[root] = (expansions[root] ?: 0) + 1
            val type = contracts.typesByQualifiedName.getValue(name)
            val policy = when {
                name !in owners -> "external"
                name in abiOnly -> "abi-only"
                type.kind != WinRTTypeKind.RuntimeClass && type.kind != WinRTTypeKind.Interface -> "-"
                type.genericParameterCount != 0 -> "generic"
                identityOnly -> "omit"
                else -> "preserve"
            }
            listOf(name, type.kind.name, owners[name].orEmpty(), direct[name].orEmpty().joinToString(","),
                parents[name].orEmpty(), root, policy, demand.retainsFactories(name).toString(),
                (name in demand.ccwInputTypes).toString()).joinToString("\t")
        }
        writeRows(output.resolve("types.tsv"),
            "type\tkind\tproducer\tdirect\tparent\troot\trcw-policy\tconstruction-demand\tccw-input", types)
        writeRows(output.resolve("roots.tsv"), "root\tattributed-types", expansions.entries
            .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
            .map { "${it.key}\t${it.value}" })
        writeRows(output.resolve("evidence.tsv"), "fact\tvalue", buildList {
            if (evidence == null) add("boundary\tno-complete-executable-evidence")
            if (declarations.any { it.first.context.component }) add("boundary\tcomponent")
            evidence?.openBoundaries?.sorted()?.forEach { add("boundary\t$it") }
            evidence?.classLiterals?.sorted()?.forEach { add("literal\t$it") }
            evidence?.projectedValues?.sorted()?.forEach { add("value\t$it") }
            evidence?.calls?.sorted()?.forEach { add("call\t$it") }
            (usage.types - names).sorted().forEach { add("outside-model\t$it") }
        })
        Files.writeString(output.resolve("summary.txt"), statistics().entries.joinToString("\n", postfix = "\n") {
            "${it.key}=${it.value}"
        })
    }

    // Read slot numbers from the original producer plan, including fast ABI
    // offsets. Filtering the dependency shape must never compact a vtable.
    private fun slotRows(dependencies: WinRTMetadataModel): List<String> = buildList {
        val plans = declarations.flatMap { (recipe, declaration) ->
            declaration.types.filter { it.type.qualifiedName in recipe.ownedTypes &&
                it.type.qualifiedName in names && it.abiSlotBindings.isNotEmpty() }
        }.sortedBy { it.type.qualifiedName }
        for (plan in plans) {
            val owner = plan.type.qualifiedName
            val shape = dependencies.typesByQualifiedName.getValue(owner)
            val kept = mutableSetOf<String>()
            // Match real MethodDefs by row. Removing a sibling overload can
            // change a synthetic Kotlin constant's spelling in the sliced model.
            shape.forEachLocalSlot { constant, row, _, _ -> kept.add(row?.toString() ?: constant) }
            val methods = plan.type.methods.filter { it.methodRowId != null }.associateBy { it.methodRowId }
            val members = mutableMapOf<String, String>()
            plan.type.forEachLocalSlot { constant, row, name, method ->
                val signature = (method ?: methods[row])?.projectionTraceSignature() ?: name.orEmpty()
                val retained = (row?.toString() ?: constant) in kept
                members[constant] = "${row ?: ""}\t$signature\t$retained"
            }
            for (binding in plan.abiSlotBindings) {
                val member = members.getValue(binding.constantName)
                add("$owner\t${binding.slot}\t${binding.constantName}\t$member")
            }
        }
    }

    private fun writeRows(path: Path, header: String, rows: Collection<String>) {
        Files.newBufferedWriter(path).use { writer ->
            writer.appendLine(header)
            for (row in rows) writer.appendLine(row)
        }
    }

    private fun directReasons(): MutableMap<String, MutableSet<String>> {
        val reasons = sortedMapOf<String, MutableSet<String>>()
        fun mark(type: String, reason: String) {
            if (type in names) reasons.getOrPut(type) { sortedSetOf() } += reason
        }
        usage.types.forEach { mark(it, "type") }
        usage.constructionTypes.forEach { mark(it, "construction") }
        usage.exposedTypes.forEach { mark(it, "exposed") }
        fun members(kind: String, members: Set<String>) = members.forEach { id ->
            val member = ProjectionMemberId.decode(id)
            mark(member.owner, "$kind:${member.name}")
        }
        members("instance", usage.instanceMembers)
        members("static", usage.staticMembers)
        return reasons
    }

    fun generate(recipe: NativeProjectionRecipe.Recipe, output: Path): KotlinProjectionWriteSummary =
        recipe.implementationGenerator(contractNames, usage.staticMembers, abiOnly, demand).generateTo(
            declarations.first { it.first === recipe || it.first == recipe }.second, output, names,
        )

    fun statistics(): Map<String, Int> = linkedMapOf(
        "roots" to usage.types.size,
        "closure" to names.size,
        "contract-types" to contracts.namespaces.sumOf { it.types.size },
        "static-member-roots" to usage.staticMembers.size,
        "abi-only-static-interfaces" to abiOnly.size,
        "instance-member-roots" to usage.instanceMembers.size,
        "exposed-type-roots" to usage.exposedTypes.size,
        "identity-only-link" to if (identityOnly) 1 else 0,
        "omitted-instance-owner-members" to demand.omittedMembers.values.sumOf { it.size },
    )
}
