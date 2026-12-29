package io.github.composefluent.winrt.projections.generator

import com.squareup.kotlinpoet.ClassName
import io.github.composefluent.winrt.compiler.KotlinWinRTProjectionRegistrarEntry
import io.github.composefluent.winrt.compiler.NativeProjectionIdentityLayout
import io.github.composefluent.winrt.metadata.WinRTMetadataModel
import io.github.composefluent.winrt.metadata.WinRTMetadataProjectionContext
import io.github.composefluent.winrt.metadata.WinRTMetadataProjectionInventory
import io.github.composefluent.winrt.metadata.WinRTMetadataSemanticHelpers
import io.github.composefluent.winrt.metadata.WinRTTypeKind
import io.github.composefluent.winrt.metadata.projectionInventory
import io.github.composefluent.winrt.metadata.semanticHelpers
import io.github.composefluent.winrt.runtime.WinRTTypeSignature

internal fun projectedSlotLiteralMap(plans: List<KotlinTypeProjectionPlan>): Map<KotlinProjectionSlotLiteralKey, Int> =
    buildMap {
        for (plan in plans) {
            if (plan.type.kind != WinRTTypeKind.Interface) continue
            for (binding in plan.abiSlotBindings) {
                put(KotlinProjectionSlotLiteralKey(plan.type.qualifiedName, binding.constantName), binding.slot)
            }
        }
    }

/** Retained for one producer and its exact projection context, never shared across SDK owners. */
internal class KotlinProjectionDeclarations(
    val model: WinRTMetadataModel,
    val types: List<KotlinTypeProjectionPlan>,
    val helpers: WinRTMetadataSemanticHelpers,
)

/** Per generation pass. A selected implementation must not reuse the full declaration inventory. */
internal class KotlinProjectionInputs(
    val model: WinRTMetadataModel,
    val helpers: WinRTMetadataSemanticHelpers,
    val context: WinRTMetadataProjectionContext,
    private val excludedAdditions: Set<String>,
) {
    val inventory by lazy(LazyThreadSafetyMode.NONE) { model.supportInventory(context, excludedAdditions) }
    val instantiations by lazy(LazyThreadSafetyMode.NONE) { helpers.genericInstantiationWorklist(context).pending }

    fun select(types: Set<String>, demand: NativeInstanceMemberDemand?, abiOnly: Set<String>): KotlinProjectionInputs {
        val selected = model.selectProjectionDefinitions(types)
        val selectedHelpers = demand?.dependencies(selected, abiOnly)?.semanticHelpers() ?: helpers
        return KotlinProjectionInputs(selected, selectedHelpers, context, excludedAdditions)
    }
}

internal fun WinRTMetadataModel.supportInventory(
    context: WinRTMetadataProjectionContext,
    excluded: Set<String>,
): WinRTMetadataProjectionInventory {
    val inventory = projectionInventory(context)
    if (excluded.isEmpty()) return inventory
    return inventory.copy(namespaceAdditions = inventory.namespaceAdditions.mapNotNull { addition ->
        if (addition.generatedTypeNames.isEmpty()) return@mapNotNull addition
        val names = addition.generatedTypeNames.filterNot(excluded::contains)
        if (names.isEmpty()) null else addition.copy(generatedTypeNames = names)
    })
}

/**
 * Declaration plans always come from the complete WinMD input. A consumer may select which
 * bodies and helpers to emit, but cannot change inherited slots, overload names or visibility.
 */
internal class KotlinProjectionModulePlan(
    contracts: KotlinProjectionInputs,
    declarations: List<KotlinTypeProjectionPlan>,
    implementationTypes: Set<String>?,
    demand: NativeInstanceMemberDemand?,
    abiOnlyInterfaces: Set<String>,
    suppressed: Set<String>,
) {
    val inputs = implementationTypes?.let { contracts.select(it, demand, abiOnlyInterfaces) } ?: contracts
    val types = if (implementationTypes == null) declarations else declarations.filter {
        it.type.qualifiedName in implementationTypes
    }
    val emitted = types.filterNot { plan ->
        plan.omitted || plan.type.qualifiedName in suppressed ||
            (plan.type.kind == WinRTTypeKind.Delegate &&
                mappedTypeByAbiName(plan.type.qualifiedName)?.runtimeOwnedPublicDeclaration == true)
    }
    val inbound: List<KotlinTypeProjectionPlan> = run {
        val inputs = mutableSetOf<String>()
        for (plan in types) {
            for (binding in plan.instanceMemberBindings) binding.parameterBindings.forEachProjectedInterface(inputs::add)
            for (binding in plan.staticMemberBindings) binding.parameterBindings.forEachProjectedInterface(inputs::add)
        }
        types.filter { plan ->
            val type = plan.type
            !plan.omitted && type.kind == WinRTTypeKind.Interface && type.qualifiedName in inputs &&
                demand?.ccwInputTypes?.contains(type.qualifiedName) != false
        }.sortedBy { it.type.qualifiedName }
    }
}

internal inline fun List<KotlinProjectionAbiParameterBinding>.forEachProjectedInterface(visit: (String) -> Unit) {
    for (parameter in this) {
        val type = parameter.typeBinding
        if (type.kind == KotlinProjectionAbiValueKind.ProjectedInterface) {
            visit(type.resolvedTypeName.substringBefore('<').removeSuffix("?"))
        }
    }
}

/** One inventory for the manifest count, source anchors and both compiler backends. */
internal class ProjectionRegistrationPlan(
    plans: List<KotlinTypeProjectionPlan>,
    inventory: WinRTMetadataProjectionInventory,
    excluded: Set<String>,
    renderer: KotlinProjectionRenderer,
) {
    private val entries: List<KotlinWinRTProjectionRegistrarEntry>

    init {
        val hidden = inventory.authoredMetadataTypeMappings.mapTo(excluded.toMutableSet()) { it.projectedTypeName }
        entries = plans.asSequence()
            .filterNot { it.omitted || it.type.qualifiedName in hidden || it.type.kind == WinRTTypeKind.Unknown }
            .sortedBy { it.type.qualifiedName }
            .map { plan ->
                val name = projectionClassNameForQualifiedName(plan.type.qualifiedName).canonicalName
                KotlinWinRTProjectionRegistrarEntry(
                    kotlinClassName = name,
                    projectedTypeName = plan.type.qualifiedName,
                    kind = plan.type.kind.name,
                    baseTypeName = plan.type.baseTypeName.orEmpty(),
                    metadataClassName = if (renderer.hasProjectionMetadata(plan)) "$name.Metadata" else "",
                    interfaceIid = plan.interfaceIid?.toString().orEmpty(),
                    guidSignature = plan.guidSignatureDescriptor?.signatureFragment.orEmpty(),
                )
            }.toList()
    }

    val size: Int get() = entries.size

    fun nativeIdentityInput(
        plans: List<KotlinTypeProjectionPlan>, renderer: KotlinProjectionRenderer,
        owner: String, demand: NativeInstanceMemberDemand?, directRegistration: Boolean,
    ): KotlinProjectionFile? {
        val byName = plans.associateBy { it.type.qualifiedName }
        val layouts = entries.mapNotNull { entry ->
            if (entry.metadataClassName.isEmpty()) return@mapNotNull null
            val plan = byName.getValue(entry.projectedTypeName)
            if (plan.type.genericParameterCount != 0) return@mapNotNull null
            when {
                plan.type.kind == WinRTTypeKind.Interface && entry.interfaceIid.isNotBlank() &&
                    entry.projectedTypeName !in demand?.ccwInputTypes.orEmpty() ->
                    NativeProjectionIdentityLayout(entry, plan.registrationFactory(demand), entry.interfaceIid)
                directRegistration && plan.hasDirectRuntimeClassDefault() -> {
                    val name = requireNotNull(plan.defaultInterfaceName)
                    val type = renderer.resolveTypeName(plan.defaultClassName(name)) as? ClassName ?: return@mapNotNull null
                    val iid = requireNotNull(plan.defaultInterfaceIid)
                    NativeProjectionIdentityLayout(entry, plan.registrationFactory(demand), iid.toString(),
                        name, type.canonicalName, WinRTTypeSignature.guid(iid).render(),
                        plan.registeredMarshalingType()?.name.orEmpty())
                }
                else -> null
            }
        }
        if (layouts.isEmpty()) return null
        return KotlinProjectionFile("kotlin-winrt-support/${NativeProjectionIdentityLayout.FILE_NAME}", "",
            NativeProjectionIdentityLayout.encode(owner, layouts))
    }

    fun compilerInput(): KotlinProjectionFile? {
        if (entries.isEmpty()) return null
        return KotlinProjectionFile(
            relativePath = "kotlin-winrt-support/projection-registrar.tsv",
            packageName = "",
            contents = entries.joinToString("\n", prefix = KotlinWinRTProjectionRegistrarEntry.HEADER + "\n",
                postfix = "\n") { it.encode() },
        )
    }
}

internal fun KotlinProjectionRenderer.hasProjectionMetadata(plan: KotlinTypeProjectionPlan): Boolean = with(plan) {
    when (declarationKind) {
        KotlinProjectionDeclarationKind.Class ->
            KotlinProjectionSpecializationKind.StaticClass !in specializationKinds &&
                KotlinProjectionSpecializationKind.AttributeClass !in specializationKinds
        KotlinProjectionDeclarationKind.Enum -> type.enumUnderlyingType != null
        KotlinProjectionDeclarationKind.Struct -> type.fields.all { field ->
            field.isStatic || field.isLiteral || nativeStructFieldSpec(field, type.namespace, typesByQualifiedName) != null
        }
        KotlinProjectionDeclarationKind.Delegate ->
            type.genericParameterCount == 0 && mappedTypeByAbiName(type.qualifiedName)?.runtimeOwnedPublicDeclaration != true &&
                delegateInvokeShape?.isSupportedProjectedDelegateShape() == true
        KotlinProjectionDeclarationKind.Interface -> type.genericParameterCount == 0 && canRenderInterfaceWrapper(plan)
    }
}
