package io.github.composefluent.winrt.projections.generator

import io.github.composefluent.winrt.metadata.*
import io.github.composefluent.winrt.runtime.XamlFramework
import kotlinx.serialization.json.*
import java.nio.file.Files
import java.nio.file.Path

internal fun WinRTMetadataModel.selectProjectionDefinitions(names: Set<String>): WinRTMetadataModel =
    copy(namespaces = namespaces.mapNotNull { namespace ->
        namespace.types.filter { it.qualifiedName in names }.takeIf { it.isNotEmpty() }
            ?.let { WinRTNamespace(namespace.name, it) }
    })

/** Portable generation inputs, not generated SDK bodies. Corresponds to CsWinRT 3's
 * projection modules consumed by InteropGenerator.Discover/Emit. Module identity is
 * supplied by the Native publication, independently of the selected implementation. */
object NativeProjectionRecipe {
    const val BUSINESS_OVERLAYS_DIRECTORY = "kotlin-winrt-business-overlays"
    const val BUSINESS_OVERLAYS_MARKER = ".complete"

    fun write(
        directory: Path,
        model: WinRTMetadataModel,
        context: WinRTMetadataProjectionContext,
        suppressedTypes: Set<String>,
        suppressedAdditions: Set<String>,
        authoredTypes: Set<String>,
        owner: String,
    ) = writePlanned(directory, model, context, suppressedTypes, suppressedAdditions, authoredTypes, owner,
        KotlinProjectionPlanner().declarations(model, context).types)

    internal fun writePlanned(
        directory: Path,
        model: WinRTMetadataModel,
        context: WinRTMetadataProjectionContext,
        suppressedTypes: Set<String>,
        suppressedAdditions: Set<String>,
        authoredTypes: Set<String>,
        owner: String,
        declarations: List<KotlinTypeProjectionPlan>,
    ) {
        WinRTMetadataModelCodec.writeBinaryAtomic(directory.resolve("model.bin"), model)
        val settings = buildJsonObject {
            put("schema", 1)
            put("owner", owner)
            put("xamlFramework", context.xamlFramework.name)
            put("windowsSdk", context.sources.any { it is WinRTMetadataSource.WindowsSdk })
            put("component", context.component)
            put("target", context.target.name)
            put("internal", context.internal)
            put("embedded", context.embedded)
            put("publicEnums", context.publicEnums)
            put("publicExclusiveTo", context.publicExclusiveTo)
            put("idicExclusiveTo", context.idicExclusiveTo)
            put("partialFactory", context.partialFactory)
            put("abiSupportShardCount", projectionAbiSupportShardCount(declarations.size))
            fun names(key: String, values: Set<String>) = put(key, JsonArray(values.sorted().map(::JsonPrimitive)))
            names("declarationTypes", declarations.mapTo(linkedSetOf()) { it.type.qualifiedName })
            names("suppressedTypes", suppressedTypes)
            names("include", context.include)
            names("exclude", context.exclude)
            names("suppressedAdditions", suppressedAdditions)
            names("authoredTypes", authoredTypes)
            names("excludedTypes", context.excludedTypes)
            names("additionExclude", context.additionExclude)
            names("inaccessibleDependencyTypes", context.inaccessibleDependencyTypes)
        }
        Files.writeString(directory.resolve("recipe.json"), settings.toString())
    }

    fun modelPath(directory: Path): Path =
        directory.resolve("model.bin").takeIf { Files.isRegularFile(it) } ?: directory.resolve("model.json")

    fun read(directory: Path): Recipe {
        val settings = Json.parseToJsonElement(Files.readString(directory.resolve("recipe.json"))).jsonObject
        require(settings.getValue("schema").jsonPrimitive.int == 1) { "Unsupported Native projection recipe" }
        fun names(key: String) = settings.getValue(key).jsonArray.map { it.jsonPrimitive.content }.toSet()
        val defaults = WinRTMetadataProjectionContext(sources = emptyList())
        val model = WinRTMetadataModelCodec.read(modelPath(directory))
        val declarations = settings["declarationTypes"]?.jsonArray?.map { it.jsonPrimitive.content }?.toSet()
        require(declarations == null || model.typesByQualifiedName.keys.containsAll(declarations)) {
            "Native declaration inventory contains types absent from its metadata model"
        }
        return Recipe(
            model,
            WinRTMetadataProjectionContext(
                sources = if (settings.getValue("windowsSdk").jsonPrimitive.boolean)
                    listOf(WinRTMetadataSource.WindowsSdk()) else emptyList(),
                xamlFramework = XamlFramework.valueOf(settings.getValue("xamlFramework").jsonPrimitive.content),
                component = settings.getValue("component").jsonPrimitive.boolean,
                target = settings["target"]?.jsonPrimitive?.content?.let(WinRTMetadataTarget::valueOf) ?: defaults.target,
                internal = settings["internal"]?.jsonPrimitive?.boolean ?: defaults.internal,
                embedded = settings["embedded"]?.jsonPrimitive?.boolean ?: defaults.embedded,
                publicEnums = settings["publicEnums"]?.jsonPrimitive?.boolean ?: defaults.publicEnums,
                publicExclusiveTo = settings["publicExclusiveTo"]?.jsonPrimitive?.boolean ?: defaults.publicExclusiveTo,
                idicExclusiveTo = settings["idicExclusiveTo"]?.jsonPrimitive?.boolean ?: defaults.idicExclusiveTo,
                partialFactory = settings["partialFactory"]?.jsonPrimitive?.boolean ?: defaults.partialFactory,
                include = names("include"),
                exclude = names("exclude"),
                excludedTypes = names("excludedTypes"),
                additionExclude = names("additionExclude"),
                inaccessibleDependencyTypes = names("inaccessibleDependencyTypes"),
            ), names("suppressedTypes"), names("suppressedAdditions"), names("authoredTypes"),
            settings.getValue("owner").jsonPrimitive.content,
            settings.getValue("abiSupportShardCount").jsonPrimitive.int,
            declarations,
        )
    }

    data class Recipe(
        val model: WinRTMetadataModel,
        val context: WinRTMetadataProjectionContext,
        val suppressedTypes: Set<String>,
        val suppressedAdditions: Set<String>,
        val authoredTypes: Set<String>,
        val owner: String,
        val abiSupportShardCount: Int,
        private val declarationTypes: Set<String>? = null,
    ) {
        // The model also contains runtime-owned mappings (DateTime, IReference, etc.).
        // Reuse declaration planning so those shapes never become SDK implementation owners.
        val ownedTypes: Set<String> by lazy {
            (declarationTypes ?: KotlinProjectionPlanner().declarations(model, context).types.map { it.type.qualifiedName }.toSet()) -
                suppressedTypes - authoredTypes
        }

        fun generateBusinessOverlays(output: Path) = KotlinProjectionGenerator(
            emitSupportFiles = true, projectionContext = context,
            suppressedProjectionTypeNames = if (declarationTypes == null) suppressedTypes + authoredTypes
                else model.typesByQualifiedName.keys - ownedTypes,
            suppressedSourceAdditionTypeNames = suppressedAdditions,
            resolveSupplementalMetadata = false,
        ).generateBusinessOverlaysTo(model, output)

        fun generate(closure: WinRTMetadataModel, output: Path, staticMembers: Set<String>? = null,
            abiOnlyInterfaces: Set<String> = emptySet(),
            instanceDemand: NativeInstanceMemberDemand? = null): KotlinProjectionWriteSummary =
            generateImplementation(closure, null, output, staticMembers, abiOnlyInterfaces, instanceDemand)

        fun generateImplementation(
            contracts: WinRTMetadataModel,
            implementationTypes: Set<String>?,
            output: Path,
            staticMembers: Set<String>?,
            abiOnlyInterfaces: Set<String>,
            instanceDemand: NativeInstanceMemberDemand?,
        ): KotlinProjectionWriteSummary {
            val selected = contracts.typesByQualifiedName.keys
            // Each owner keeps its original shape/context. A higher SDK's metadata must
            // not introduce source additions or change declarations in a lower SDK owner.
            return implementationGenerator(selected, staticMembers, abiOnlyInterfaces, instanceDemand)
                .generateTo(model.selectProjectionDefinitions(selected), output, implementationTypes)
        }

        internal fun implementationGenerator(
            selected: Set<String>, staticMembers: Set<String>?, abiOnlyInterfaces: Set<String>,
            instanceDemand: NativeInstanceMemberDemand?,
        ) = KotlinProjectionGenerator(
                renderer = KotlinProjectionRenderer().apply { producerForType = { model } },
                emitSupportFiles = true,
                projectionContext = context,
                suppressedProjectionTypeNames = selected - ownedTypes,
                suppressedSourceAdditionTypeNames = suppressedAdditions,
                authoredRuntimeClassNames = authoredTypes,
                supportOwnerIdentity = owner,
                emitJvmAuthoringHostExports = false,
                abiSupportShardCountOverride = abiSupportShardCount,
                nativeStaticMemberDemand = staticMembers,
                nativeAbiOnlyInterfaces = abiOnlyInterfaces,
                nativeInstanceMemberDemand = instanceDemand,
                resolveSupplementalMetadata = false,
            )
    }

    internal fun combinedModel(recipes: List<Recipe>, roots: Set<String>): WinRTMetadataModel =
        when {
            roots.isEmpty() -> WinRTMetadataModel(emptyList())
            // A single producer already owns a normalized model. The cross-producer graph
            // has no SDK policy. Each renderer keeps its original SDK selection.
            recipes.size == 1 -> recipes.single().model.withWindowsSdkSelections(emptyList())
            else -> WinRTMetadataModel(recipes.flatMap { it.model.namespaces }).normalized()
        }

    /** Empty demand means empty implementation, unlike an empty user selection filter. */
    fun closure(recipes: List<Recipe>, roots: Set<String>): WinRTMetadataModel {
        if (roots.isEmpty()) return WinRTMetadataModel(emptyList())
        return combinedModel(recipes, roots).filterProjectionSurface(types = roots,
            additionalTypeReferences = ::redirectedWinUIXamlProjectionSurfaceTypeReferences)
    }

    /**
     * Walk the graph again after override families and exposed interfaces are known.
     * An omitted instance member cannot make its parameter and result types reachable.
     * Use the filtered shapes only for traversal. Recipe.generate always takes declaration
     * shapes (including every original vtable slot) from the producer's model.
     */
    fun implementationClosure(
        contracts: WinRTMetadataModel,
        roots: Set<String>,
        demand: NativeInstanceMemberDemand,
        abiOnlyInterfaces: Set<String>,
    ): WinRTMetadataModel {
        if (roots.isEmpty()) return WinRTMetadataModel(emptyList())
        return contracts.selectProjectionDefinitions(implementationTypeNames(contracts, roots, demand, abiOnlyInterfaces))
    }

    internal fun implementationTypeNames(
        contracts: WinRTMetadataModel,
        roots: Set<String>,
        demand: NativeInstanceMemberDemand,
        abiOnlyInterfaces: Set<String>,
    ): Set<String> = if (roots.isEmpty()) emptySet() else demand.dependencies(contracts, abiOnlyInterfaces)
        .projectionTypeNamesForUsage(roots, ::redirectedWinUIXamlProjectionSurfaceTypeReferences)
}
