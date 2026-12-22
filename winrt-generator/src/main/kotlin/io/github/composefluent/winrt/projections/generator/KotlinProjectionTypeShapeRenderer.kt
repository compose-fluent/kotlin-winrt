package io.github.composefluent.winrt.projections.generator

import com.squareup.kotlinpoet.CodeBlock
import com.squareup.kotlinpoet.KModifier
import com.squareup.kotlinpoet.ParameterizedTypeName.Companion.parameterizedBy
import com.squareup.kotlinpoet.PropertySpec
import com.squareup.kotlinpoet.TypeSpec
import com.squareup.kotlinpoet.asClassName
import io.github.composefluent.winrt.metadata.WinRTRequiredMappedHelperPlanDescriptor

internal fun TypeSpec.Builder.addTypeShapeProperties(plan: KotlinTypeProjectionPlan) {
    plan.writeTypeShape(
        text = { key, value ->
            addProperty(PropertySpec.builder(key, String::class)
                .addModifiers(KModifier.INTERNAL, KModifier.CONST)
                .initializer("%S", value)
                .build())
        },
        flag = { key, value ->
            addProperty(PropertySpec.builder(key, Boolean::class)
                .addModifiers(KModifier.INTERNAL, KModifier.CONST)
                .initializer("%L", value)
                .build())
        },
        strings = { key, values ->
            addProperty(PropertySpec.builder(key, List::class.asClassName().parameterizedBy(String::class.asClassName()))
                .addModifiers(KModifier.INTERNAL)
                .initializer("%L", stringListCode(values, useEmptyList = false))
                .build())
        },
    )
}

internal fun StringBuilder.appendTypeShapeDescriptor(plan: KotlinTypeProjectionPlan, visibilityOnly: Boolean) {
    val typeName = plan.type.qualifiedName
    fun row(key: String, value: String) {
        append(typeName).append('\t').append(key).append('\t').append(value).append('\n')
    }
    // Only the compiler input distinguishes internal exclusive interfaces across modules.
    row("PROJECTION_VISIBILITY", plan.visibility.name.lowercase())
    if (visibilityOnly) return
    plan.writeTypeShape(
        text = ::row,
        flag = { key, value -> row(key, value.toString()) },
        strings = { key, values ->
            if (values.isNotEmpty()) row(key, values.joinToString("\u001F"))
        },
    )
}

/** Keep field selection and ordering identical without materializing a second descriptor map. */
private inline fun KotlinTypeProjectionPlan.writeTypeShape(
    text: (String, String) -> Unit,
    flag: (String, Boolean) -> Unit,
    strings: (String, List<String>) -> Unit,
) {
    if (projectedAttributes.isNotEmpty()) {
        strings("PROJECTED_ATTRIBUTES", projectedAttributes.map {
            "${it.projectedTypeName}|${it.metadataTypeName}|platform=${it.isPlatformAttribute}|args=${it.renderedArguments.joinToString(",")}"
        })
    }
    val declaration = typeDeclarationDescriptor
    flag("WRITES_ABI_DECLARATION", declaration.writesAbiDeclaration)
    flag("WRITES_WRAPPER_DECLARATION", declaration.writesWrapperDeclaration)
    flag("WRITES_HELPER_CLASS", declaration.writesHelperClass)
    factorySurfaceDescriptor?.let { descriptor ->
        text("FACTORY_CACHE_NAME", descriptor.activationFactoryCacheName)
        strings("FACTORY_STATIC_TARGETS", descriptor.staticMemberTargets)
        strings("FACTORY_CONSTRUCTOR_TARGETS", descriptor.constructorFactories)
        strings("FACTORY_COMPOSABLE_TARGETS", descriptor.composableFactories)
    }
    objectReferenceSurfaceDescriptor?.let { descriptor ->
        strings("OBJECT_REFERENCE_NAMES", descriptor.objectReferenceNames)
        strings("OBJECT_REFERENCE_METADATA_NAMES", descriptor.exposedTypeMetadataNames)
        strings(
            "OBJECT_REFERENCE_PLANS",
            descriptor.objectReferencePlans.map { referencePlan ->
                "${referencePlan.interfaceName}|cache=${referencePlan.cacheName}|default=${referencePlan.isDefaultInterface}|" +
                    "skip=${referencePlan.skippedReason.orEmpty()}|inner=${referencePlan.usesInner}|" +
                    "defaultObjRef=${referencePlan.usesDefaultInterfaceObjRef}|" +
                    "hierarchy=${referencePlan.defaultInterfaceHierarchyIndex?.toString().orEmpty()}|" +
                    "defaultObjRefSlot=${referencePlan.defaultInterfaceObjRefVtableSlot?.toString().orEmpty()}|" +
                    "generic=${referencePlan.requiresGenericInstantiation}"
            },
        )
    }
    guidSignatureDescriptor?.takeIf { it.guidText != null }?.let { descriptor ->
        text("GUID_SIGNATURE_FRAGMENT", descriptor.signatureFragment)
    }
    interfaceMemberSignatureSetDescriptor?.let { descriptor ->
        strings(
            "INTERFACE_METHOD_SIGNATURES",
            descriptor.methodSignatures.map { signature ->
                "${signature.methodName}:${signature.returnTypeName}(${signature.parameterTypeNames.joinToString(",")})"
            },
        )
        strings("INTERFACE_PROPERTY_NAMES", descriptor.propertyNames)
        strings("INTERFACE_EVENT_NAMES", descriptor.eventNames)
    }
    customMappedMemberOutputDescriptor?.let { descriptor ->
        strings("CUSTOM_MAPPED_MEMBER_PLANS", descriptor.memberPlans)
        text("CUSTOM_MAPPED_MEMBER_CALL_MODE", descriptor.callMode)
        flag("CUSTOM_MAPPED_MEMBER_EXPLICIT", descriptor.emitsExplicitMembers)
        flag("CUSTOM_MAPPED_MEMBER_PRIVATE", descriptor.emitsPrivateMembers)
    }
    requiredInterfaceAugmentationDescriptor?.let { descriptor ->
        strings("REQUIRED_INTERFACE_NAMES", descriptor.requiredInterfaceNames)
        strings("REQUIRED_EXPLICIT_FORWARD_MEMBERS", descriptor.explicitForwardMemberNames)
        strings("REQUIRED_MAPPED_AUGMENTATION_MEMBERS", descriptor.mappedAugmentationMembers)
        strings(
            "REQUIRED_MAPPED_HELPER_PLANS",
            descriptor.mappedHelperPlans.map { helperPlan -> helperPlan.toSupportPlanString() },
        )
    }
    fastAbiClassDescriptor?.let { descriptor ->
        strings(
            "FAST_ABI_INTERFACE_SLOTS",
            descriptor.interfaceSlots.map { slot ->
                "${slot.interfaceName}|default=${slot.isDefault}|start=${slot.vtableStartIndex}|count=${slot.methodCount}|" +
                    "hierarchyOffset=${slot.hierarchyOffsetAfterDefault}|next=${slot.nextVtableStartIndex}"
            },
        )
        strings(
            "FAST_ABI_PROPERTY_SLOTS",
            descriptor.propertySlots.map { slot ->
                "${slot.propertyName}|start=${slot.vtableStartIndex}|get=${slot.getterVtableIndex ?: ""}|" +
                    "set=${slot.setterVtableIndex ?: ""}"
            },
        )
    }
    moduleActivationAndAuthoringDescriptor?.let { module ->
        strings("DEFERRED_AUTHORING_FACTORY_MEMBERS", module.factoryMemberNames)
        strings("DEFERRED_MODULE_ACTIVATION_FACTORY_ENTRIES", module.moduleActivationFactoryEntries)
    }
}

private fun WinRTRequiredMappedHelperPlanDescriptor.toSupportPlanString(): String =
    "$interfaceName|$memberFamily|$callMode|helper=${helperWrapperName.orEmpty()}|" +
        "adapter=${adapterFieldName.orEmpty()}|private=$emitsPrivateMembers|" +
        "mappedHelpers=$emitsMappedTypeHelpers|removeEnumerable=$removesNonGenericEnumerable|" +
        "removeGeneric=${removesGenericEnumerableName.orEmpty()}"

internal fun stringListCode(values: List<String>, useEmptyList: Boolean = true): CodeBlock {
    if (useEmptyList && values.isEmpty()) {
        return CodeBlock.of("emptyList()")
    }
    val code = CodeBlock.builder()
    code.add("listOf(")
    values.forEachIndexed { index, value ->
        if (index > 0) code.add(", ")
        code.add("%S", value)
    }
    code.add(")")
    return code.build()
}
