package io.github.composefluent.winrt.projections.generator

import io.github.composefluent.winrt.compiler.KotlinWinRTProjectionRegistrarEntry
import io.github.composefluent.winrt.metadata.WinRTMetadataModel
import io.github.composefluent.winrt.metadata.WinRTMetadataProjectionInventory
import io.github.composefluent.winrt.metadata.WinRTMetadataSemanticHelpers
import io.github.composefluent.winrt.metadata.WinRTTypeKind
import io.github.composefluent.winrt.metadata.semanticHelpers

/** Retained for one producer and its exact projection context, never shared across SDK owners. */
internal class KotlinProjectionDeclarations(
    val model: WinRTMetadataModel,
    val types: List<KotlinTypeProjectionPlan>,
    val helpers: WinRTMetadataSemanticHelpers,
)

/**
 * Declaration plans always come from the complete WinMD input. A consumer may select which
 * bodies and helpers to emit, but cannot change inherited slots, overload names or visibility.
 */
internal class KotlinProjectionModulePlan(
    contracts: WinRTMetadataModel,
    declarations: List<KotlinTypeProjectionPlan>,
    contractHelpers: WinRTMetadataSemanticHelpers,
    implementationTypes: Set<String>?,
    demand: NativeInstanceMemberDemand?,
    abiOnlyInterfaces: Set<String>,
    authoredTypes: (WinRTMetadataModel) -> Set<String>,
) {
    val model = implementationTypes?.let(contracts::selectProjectionDefinitions) ?: contracts
    val helpers = if (implementationTypes == null || demand == null) contractHelpers
        else demand.dependencies(model, abiOnlyInterfaces).semanticHelpers()
    val types = if (implementationTypes == null) declarations else declarations.filter {
        it.type.qualifiedName in implementationTypes
    }
    private val authored = authoredTypes(model)
    val emitted = types.filterNot { plan ->
        plan.type.qualifiedName in authored ||
            (plan.type.kind == WinRTTypeKind.Delegate &&
                mappedTypeByAbiName(plan.type.qualifiedName)?.runtimeOwnedPublicDeclaration == true)
    }
    val inbound = types.projectedInterfaceCcwInputPlans().filter {
        demand?.ccwInputTypes?.contains(it.type.qualifiedName) != false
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
            .filterNot { it.type.qualifiedName in hidden || it.type.kind == WinRTTypeKind.Unknown }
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
