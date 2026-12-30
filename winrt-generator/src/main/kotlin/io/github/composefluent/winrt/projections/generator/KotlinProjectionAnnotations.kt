package io.github.composefluent.winrt.projections.generator

import com.squareup.kotlinpoet.AnnotationSpec
import com.squareup.kotlinpoet.ClassName
import io.github.composefluent.winrt.metadata.WinRTAttributedDefinition
import io.github.composefluent.winrt.metadata.WinRTAttributedFactoryKind
import io.github.composefluent.winrt.metadata.WinRTContractVersionMetadata
import io.github.composefluent.winrt.metadata.WinRTCustomAttributeDefinition
import io.github.composefluent.winrt.metadata.WinRTCustomAttributeValue
import io.github.composefluent.winrt.metadata.WinRTEventDefinition
import io.github.composefluent.winrt.metadata.WinRTMetadataProjectionAttributeResolver
import io.github.composefluent.winrt.metadata.WinRTMethodDefinition
import io.github.composefluent.winrt.metadata.WinRTProjectedAttributeDescriptor
import io.github.composefluent.winrt.metadata.WinRTPropertyDefinition
import io.github.composefluent.winrt.metadata.WinRTTypeDefinition
import io.github.composefluent.winrt.metadata.contractVersions
import io.github.composefluent.winrt.metadata.deprecationMessage
import io.github.composefluent.winrt.metadata.isDeprecatedNotRemoved
import io.github.composefluent.winrt.metadata.isExperimental
import io.github.composefluent.winrt.metadata.projectedAttributes
import io.github.composefluent.winrt.metadata.version

private val legacyVersionAnnotation = ClassName("io.github.composefluent.winrt.runtime", "WinRTVersion")
private const val METADATA = "Windows.Foundation.Metadata."

// Windows version numbers are dotted integers, so lexical comparison would rank 9 above 10.
private fun comparePlatforms(a: String, b: String): Int {
    val left = a.removePrefix("Windows").split('.')
    val right = b.removePrefix("Windows").split('.')
    for (index in 0 until maxOf(left.size, right.size)) {
        val order = (left.getOrNull(index)?.toIntOrNull() ?: 0).compareTo(right.getOrNull(index)?.toIntOrNull() ?: 0)
        if (order != 0) return order
    }
    return 0
}

private fun WinRTContractVersionMetadata.platform(): String? {
    platformVersion?.let { return "Windows$it" }
    val name = contractName ?: return null
    val attribute = WinRTCustomAttributeDefinition(
        "${METADATA}ContractVersionAttribute",
        listOf(WinRTCustomAttributeValue.StringValue(name), WinRTCustomAttributeValue.IntegralValue(version)),
    )
    return WinRTMetadataProjectionAttributeResolver().resolve(listOf(attribute))
        .firstOrNull { it.isPlatformAttribute }?.arguments?.firstOrNull()?.stringValue
}

private fun WinRTTypeDefinition.platform(): String? {
    // The normalized availability can carry a more precise SDK platform than the raw attribute.
    val versions = contractVersions.mapNotNull { contract ->
        val resolved = availability.contractVersion?.takeIf {
            it.contractName == contract.contractName && it.version == contract.version
        }
        (resolved ?: contract).platform()
    }
    val explicit = customAttributes.firstOrNull {
        it.typeName.removeSuffix("Attribute") == "System.Runtime.Versioning.SupportedOSPlatform"
    }?.fixedArguments?.firstOrNull()?.stringValue
    return (versions + listOfNotNull(explicit)).maxWithOrNull(::comparePlatforms)
}

private fun WinRTTypeDefinition.declarationFor(member: WinRTAttributedDefinition): WinRTAttributedDefinition? =
    when (member) {
        is WinRTMethodDefinition -> methods.firstOrNull { it.matchesMethodSignature(member) }
        is WinRTPropertyDefinition -> properties.firstOrNull { it.name == member.name }
        is WinRTEventDefinition -> events.firstOrNull { it.name == member.name }
        else -> null
    }

/** Collect once per Kotlin declaration, with the most specific declaration first. */
internal fun KotlinProjectionRenderer.declarationAnnotations(
    member: WinRTAttributedDefinition,
    slotInterface: String? = null,
    factory: WinRTAttributedFactoryKind? = null,
    attributes: List<WinRTProjectedAttributeDescriptor>? = null,
): List<AnnotationSpec> {
    val type = member as? WinRTTypeDefinition
    val owner = projectionOwner
    val source = slotInterface?.let { projectionTypesByQualifiedName[it.substringBefore('<')] }
    val declaration = source?.takeUnless { it === owner }?.declarationFor(member)
    if (factory == null && type == null && member.customAttributes.isEmpty() &&
        declaration?.customAttributes.isNullOrEmpty() && (source == null || source === owner) &&
        (member !is WinRTMethodDefinition || member.overloadName == null && !member.isDefaultOverload)
    ) return emptyList()
    val definitions = buildList {
        add(member)
        if (declaration != null && declaration !== member) add(declaration)
        if (factory != null && source != null) add(source)
    }
    val result = mutableListOf<AnnotationSpec>()
    val contracts = linkedSetOf<Pair<String, Long>>()
    var platform = source?.takeUnless { it === owner }?.platform()
    fun checkPlatform(candidate: String?) {
        val current = platform
        if (candidate != null && (current == null || comparePlatforms(candidate, current) > 0)) platform = candidate
    }
    fun contract(value: WinRTContractVersionMetadata) {
        val name = value.contractName ?: type?.qualifiedName ?: return
        contracts.add(name to value.version)
        checkPlatform(value.platform())
    }
    val projected = attributes ?: member.projectedAttributes()
    val applied = mutableSetOf<String>()
    for (attribute in projected) {
        when {
            attribute.isPlatformAttribute -> checkPlatform(attribute.arguments.firstOrNull()?.stringValue)
            attribute.projectedTypeName in builtinAttributes -> Unit
            else -> {
                val definition = projectionTypesByQualifiedName[attribute.metadataTypeName]
                if (type == null && definition?.isAttributeType != true) continue
                // Merged SDK contracts can also repeat non-repeatable annotations.
                if (!applied.add(attribute.metadataTypeName) && definition?.isAttributeType == true &&
                    !definition.projectedAttributes().any(WinRTProjectedAttributeDescriptor::allowsMultipleApplications)) continue
                renderProjectedAttributeAnnotation(attribute, projectionTypesByQualifiedName)?.let(result::add)
            }
        }
    }
    for (definition in definitions) definition.contractVersions.forEach(::contract)
    var version = definitions.firstNotNullOfOrNull { it.version }
    if (factory != null && owner != null) {
        for (shape in owner.activation.factories) {
            if (shape.kind != factory || shape.interfaceName != slotInterface) continue
            shape.contractVersion?.let(::contract)
            version = version ?: shape.version
        }
        // Activatable(UInt32[, Type]) has no factory interface, hence no factory shape.
        if (slotInterface == null) for (attribute in owner.customAttributes) {
            if (attribute.typeName != "${METADATA}ActivatableAttribute") continue
            val args = attribute.fixedArguments
            val number = (args.firstOrNull() as? WinRTCustomAttributeValue.IntegralValue)?.value ?: continue
            val name = args.getOrNull(1)?.stringValue
            if (name == null) version = version ?: number else contract(WinRTContractVersionMetadata(name, number))
        }
    }
    for ((name, number) in contracts) {
        result += AnnotationSpec.builder(WINRT_CONTRACT_VERSION_CLASS_NAME)
            .addMember("contract = %S", name).addMember("version = %LL", number).build()
    }
    if (contracts.isEmpty() && version != null) {
        result += AnnotationSpec.builder(legacyVersionAnnotation).addMember("%LL", version).build()
    }
    if (definitions.any { it.isExperimental } || (source != null && source !== owner && source.isExperimental)) {
        result += AnnotationSpec.builder(WINRT_EXPERIMENTAL_CLASS_NAME).build()
    }
    definitions.firstOrNull { it.isDeprecatedNotRemoved }?.let {
        val message = it.deprecationMessage?.takeIf(String::isNotBlank) ?: "Deprecated in WinRT metadata."
        result += AnnotationSpec.builder(ClassName("kotlin", "Deprecated")).addMember("message = %S", message).build()
    }
    val overload = definitions.firstNotNullOfOrNull { definition ->
        (definition as? WinRTMethodDefinition)?.overloadName ?: definition.customAttributes
            .firstOrNull { it.typeName == "${METADATA}OverloadAttribute" }?.fixedArguments?.firstOrNull()?.stringValue
    }
    if (overload != null) result += AnnotationSpec.builder(WINRT_OVERLOAD_CLASS_NAME).addMember("%S", overload).build()
    val isDefault = definitions.any { definition ->
        (definition as? WinRTMethodDefinition)?.isDefaultOverload == true ||
            definition.customAttributes.any { it.typeName == "${METADATA}DefaultOverloadAttribute" }
    }
    if (isDefault) result += AnnotationSpec.builder(WINRT_DEFAULT_OVERLOAD_CLASS_NAME).build()
    platform?.let { value ->
        val enclosing = if (type == null) owner?.platform() else null
        if (enclosing == null || comparePlatforms(value, enclosing) > 0) {
            result += AnnotationSpec.builder(WINRT_SUPPORTED_OS_PLATFORM_CLASS_NAME).addMember("%S", value).build()
        }
    }
    return result
}

internal fun WinRTProjectedAttributeDescriptor.allowsMultipleApplications(): Boolean =
    projectedTypeName == "System.AttributeUsage" && namedArguments.any { argument ->
        argument.name == "AllowMultiple" && argument.value == WinRTCustomAttributeValue.BooleanValue(true)
    }

private val builtinAttributes = setOf(
    "${METADATA}ContractVersion", "${METADATA}Experimental", "${METADATA}Overload", "${METADATA}DefaultOverload",
)
