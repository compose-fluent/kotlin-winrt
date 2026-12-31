package io.github.composefluent.winrt.projections.generator

import com.squareup.kotlinpoet.CodeBlock
import io.github.composefluent.winrt.metadata.*

private val noDocumentation = CodeBlock.builder().build()
private val commentSlash = Regex("(?<=\\*)/|/(?=\\*)")

internal fun KotlinProjectionRenderer.kdoc(member: WinRTAttributedDefinition, slot: String? = null): CodeBlock {
    val notes = buildString {
        val variant = "Accepts WinRT PropertyValue-boxable values or WinRT runtime values."
        when (member) {
            is WinRTTypeDefinition -> if (member.marshalingBehavior == WinRTMarshalingBehavior.None) {
                appendLine("Apartment-bound (`MarshalingBehavior.None`). Cannot be marshaled across COM apartments or threads.")
            }
            is WinRTPropertyDefinition -> {
                propertyDefaultValue(member)?.let { appendLine("Default value: `$it`.") }
                if (member.isVariant) appendLine(variant)
            }
            is WinRTMethodDefinition -> member.parameters.filter { it.isVariant }.forEach {
                appendLine("`${it.name}`: $variant")
            }
        }
    }
    if (documentation === WinRTXmlDocumentation.EMPTY && notes.isEmpty()) return noDocumentation
    val owner = (member as? WinRTTypeDefinition ?: projectionOwner)?.qualifiedName ?: return noDocumentation
    fun lookup(type: String): WinRTXmlMember? = when (member) {
        is WinRTTypeDefinition -> documentation["T:$type"]
        is WinRTPropertyDefinition -> documentation["P:$type.${member.name}"]
        is WinRTEventDefinition -> documentation["E:$type.${member.name}"]
        is WinRTEnumMemberDefinition -> documentation["F:$type.${member.name}"]
        is WinRTFieldDefinition -> documentation["F:$type.${member.name}"]
        is WinRTMethodDefinition -> {
            val signature = if (member.parameters.isEmpty()) "" else member.parameters.joinToString(",", "(", ")") {
                when (val scalar = winRTFundamentalTypeForName(it.typeName)) {
                    WinRTFundamentalType.Int8 -> "System.SByte"
                    WinRTFundamentalType.UInt8 -> "System.Byte"
                    WinRTFundamentalType.Float -> "System.Single"
                    null -> it.typeName
                    else -> "System.$scalar"
                }
            }
            documentation["M:$type.${member.name}$signature"]
                ?: member.overloadName?.let { documentation["M:$type.$it$signature"] }
        }
        else -> null
    }
    val entry = lookup(owner) ?: slot?.substringBefore('<')?.let(::lookup)
    val content = buildString {
        if (entry == null) {
            append(notes)
            return@buildString
        }
        if (entry.summary.isNotEmpty()) appendLine(entry.summary)
        if (entry.remarks.isNotEmpty()) {
            if (isNotEmpty()) appendLine()
            appendLine(entry.remarks)
        }
        if (notes.isNotEmpty()) {
            if (isNotEmpty()) appendLine()
            append(notes)
        }
        if (member is WinRTMethodDefinition) {
            if (isNotEmpty() && (entry.params.isNotEmpty() || entry.returns.isNotEmpty())) appendLine()
            for ((name, description) in entry.params) appendLine("@param $name $description")
            if (entry.returns.isNotEmpty()) appendLine("@return ${entry.returns}")
        }
    }
    // Escape both directions, including overlapping delimiters, after composing all tags.
    return CodeBlock.of("%L", content.replace(commentSlash, "&#47;"))
}
