package io.github.composefluent.winrt.metadata

data class WinRTProjectedAttributeDescriptor(
    val metadataTypeName: String,
    val projectedTypeName: String,
    val arguments: List<WinRTCustomAttributeValue>,
    val namedArguments: List<WinRTCustomAttributeNamedArgument>,
    val isPlatformAttribute: Boolean = false,
) {
    val renderedArguments: List<String>
        get() = arguments.map(::renderAttributeValue) +
            namedArguments.map { argument -> "${argument.name} = ${renderAttributeValue(argument.value)}" }
}

class WinRTMetadataProjectionAttributeResolver {
    fun resolve(
        definition: WinRTAttributedDefinition,
        enablePlatformAttributes: Boolean = true,
    ): List<WinRTProjectedAttributeDescriptor> {
        val migrated = definition.previousContractVersions.isNotEmpty()
        val platform = if (migrated) definition.introductionContracts.singleOrNull()?.platformVersion
            else (definition as? WinRTTypeDefinition)?.availability?.contractVersion?.platformVersion
        return resolve(definition.customAttributes, enablePlatformAttributes && (!migrated || platform != null), platform)
    }

    fun resolve(
        attributes: List<WinRTCustomAttributeDefinition>,
        enablePlatformAttributes: Boolean = true,
        contractPlatformVersion: String? = null,
    ): List<WinRTProjectedAttributeDescriptor> {
        if (attributes.isEmpty()) return emptyList()
        var allowMultiple = false
        var usage: WinRTProjectedAttributeDescriptor? = null
        var hasPlatform = false
        val projected = ArrayList<WinRTProjectedAttributeDescriptor>(attributes.size)
        for (attribute in attributes) {
            val shortName = attribute.shortAttributeName()
            if (shortName in SKIPPED_ATTRIBUTE_NAMES) continue
            if (attribute.typeName.startsWith("Windows.Foundation.Metadata.")) {
                if (shortName == "AllowMultiple") allowMultiple = true
                if (!projectsMetadataAttribute(shortName)) continue
            }
            if (enablePlatformAttributes && !hasPlatform && shortName == "ContractVersion") {
                platformAttribute(attribute, contractPlatformVersion)?.let {
                    projected.add(it)
                    hasPlatform = true
                }
            }
            val isUsage = shortName == "AttributeUsage"
            val projectedName = if (isUsage) "System.AttributeUsage" else attribute.typeName.removeSuffix("Attribute")
            if (projectedName == SUPPORTED_OS_PLATFORM) {
                if (hasPlatform) continue
                hasPlatform = true
            }
            val descriptor = WinRTProjectedAttributeDescriptor(
                metadataTypeName = attribute.typeName,
                projectedTypeName = projectedName,
                arguments = attribute.fixedArguments,
                namedArguments = attribute.namedArguments,
                isPlatformAttribute = projectedName == SUPPORTED_OS_PLATFORM,
            )
            if (isUsage) usage = descriptor else projected.add(descriptor)
        }
        // Keep the single usage declaration first and all repeatable applications in metadata order.
        if (usage != null || allowMultiple) {
            val named = usage?.namedArguments.orEmpty()
            val multiple = allowMultiple || named.any {
                it.name == "AllowMultiple" && (it.value as? WinRTCustomAttributeValue.BooleanValue)?.value == true
            }
            projected.add(0, WinRTProjectedAttributeDescriptor(
                metadataTypeName = usage?.metadataTypeName ?: "System.AttributeUsageAttribute",
                projectedTypeName = "System.AttributeUsage",
                arguments = usage?.arguments ?: listOf(WinRTCustomAttributeValue.EnumValue("System.AttributeTargets", 0x7fff)),
                namedArguments = named.filterNot { it.name == "AllowMultiple" } +
                    WinRTCustomAttributeNamedArgument("AllowMultiple", WinRTCustomAttributeValue.BooleanValue(multiple)),
            ))
        }
        return projected
    }

    private fun platformAttribute(
        attribute: WinRTCustomAttributeDefinition,
        contractPlatformVersion: String?,
    ): WinRTProjectedAttributeDescriptor? {
        if (attribute.fixedArguments.size != 2) return null
        val name = attribute.fixedArguments[0].stringValue ?: return null
        val version = attribute.fixedArguments.integralAt(1) ?: return null
        val platform = contractPlatformVersion?.takeIf(String::isNotBlank)
            ?: getContractPlatform(name, (version ushr 16).toInt()) ?: return null
        return WinRTProjectedAttributeDescriptor(
            metadataTypeName = attribute.typeName,
            projectedTypeName = SUPPORTED_OS_PLATFORM,
            arguments = listOf(WinRTCustomAttributeValue.StringValue("Windows$platform")),
            namedArguments = emptyList(),
            isPlatformAttribute = true,
        )
    }

    private fun WinRTCustomAttributeDefinition.shortAttributeName(): String =
        typeName.substringAfterLast('.').removeSuffix("Attribute")

    internal companion object {
        fun projectsMetadataAttribute(shortName: String): Boolean = shortName in PROJECTED_METADATA_ATTRIBUTE_NAMES

        private const val SUPPORTED_OS_PLATFORM = "System.Runtime.Versioning.SupportedOSPlatform"
        private val SKIPPED_ATTRIBUTE_NAMES = setOf("GCPressure", "Guid", "Flags", "ProjectionInternal")
        private val PROJECTED_METADATA_ATTRIBUTE_NAMES = setOf(
            "CreateFromString",
            "ApiContract",
            "DefaultOverload",
            "Overload",
            "AttributeUsage",
            "ContractVersion",
            "Experimental",
        )
    }
}

private fun renderAttributeValue(value: WinRTCustomAttributeValue): String =
    when (value) {
        is WinRTCustomAttributeValue.StringValue -> value.value?.let { "\"${it.escapeAttributeString()}\"" } ?: "null"
        is WinRTCustomAttributeValue.TypeValue -> value.typeName?.let { "typeof($it)" } ?: "null"
        is WinRTCustomAttributeValue.BooleanValue -> value.value.toString()
        is WinRTCustomAttributeValue.IntegralValue -> value.value.toString()
        is WinRTCustomAttributeValue.FloatingPointValue -> value.value.toString()
        is WinRTCustomAttributeValue.EnumValue -> renderEnumAttributeValue(value)
        is WinRTCustomAttributeValue.ArrayValue -> value.values.joinToString(prefix = "new[] { ", postfix = " }", transform = ::renderAttributeValue)
        WinRTCustomAttributeValue.NullValue -> "null"
    }

private fun renderEnumAttributeValue(value: WinRTCustomAttributeValue.EnumValue): String {
    if (value.enumTypeName == "System.AttributeTargets" && value.value == 0x7fffL) return "System.AttributeTargets.All"
    if (value.enumTypeName == "Windows.Foundation.Metadata.AttributeTargets") {
        val flags = listOf(
            0x1L to "Delegate",
            0x2L to "Enum",
            0x4L to "Event",
            0x8L to "Field",
            0x10L to "Interface",
            0x20L to "Method",
            0x40L to "Parameter",
            0x80L to "Property",
            0x100L to "RuntimeClass",
            0x200L to "Struct",
            0x400L to "InterfaceImpl",
            0x800L to "ApiContract",
        ).filter { (mask, _) -> value.value and mask != 0L }
        if (flags.isNotEmpty()) {
            return flags.joinToString(" | ") { (_, name) -> "System.AttributeTargets.$name" }
        }
    }
    return "${value.enumTypeName}.${value.value}"
}

private fun String.escapeAttributeString(): String =
    replace("\\", "\\\\").replace("\"", "\\\"")

fun WinRTTypeDefinition.projectedAttributes(
    enablePlatformAttributes: Boolean = true,
): List<WinRTProjectedAttributeDescriptor> =
    WinRTMetadataProjectionAttributeResolver().resolve(this, enablePlatformAttributes)

fun WinRTAttributedDefinition.projectedAttributes(
    enablePlatformAttributes: Boolean = true,
): List<WinRTProjectedAttributeDescriptor> =
    WinRTMetadataProjectionAttributeResolver().resolve(this, enablePlatformAttributes)
