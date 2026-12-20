package io.github.composefluent.winrt.projections.generator

import io.github.composefluent.winrt.compiler.ProjectionUsage
import io.github.composefluent.winrt.metadata.projectionClosureForUsage
import java.nio.file.Path

/**
 * One application-wide demand graph. Each producer still renders its own declarations, so an
 * overlay in a dependent SDK cannot alter the ABI of its dependencies. Build tools supply the
 * producer order and storage only. All decisions about ABI and reachability live here.
 */
class ProjectionImplementationPlan(
    recipes: List<NativeProjectionRecipe.Recipe>,
    inputs: List<ProjectionUsage>,
) {
    private val usage = ProjectionUsage.merge(inputs)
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
        usage.exposedTypes, usage.constructionTypes, usage.staticMembers, abiOnly) { owner ->
        // Use the same winning producer as the member graph above. Dependency overlays
        // must never rename protected methods in the owner they reference.
        declarations.lastOrNull { owner in it.first.ownedTypes }?.first?.model
    }
    private val names = NativeProjectionRecipe.implementationTypeNames(contracts, usage.types, demand, abiOnly)

    fun selectedTypes(recipe: NativeProjectionRecipe.Recipe): Set<String> = recipe.ownedTypes.intersect(names)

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
        "omitted-instance-owner-members" to demand.omittedMembers.values.sumOf { it.size },
    )
}
