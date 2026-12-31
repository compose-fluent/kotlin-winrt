package io.github.composefluent.winrt.ide.xaml

import com.intellij.psi.xml.XmlAttribute
import com.intellij.psi.xml.XmlTag
import io.github.composefluent.winrt.metadata.WinRTTypeDefinition
import io.github.composefluent.winrt.metadata.winRTFundamentalTypeForName

internal fun WinUIXamlCatalog.resolveName(tag: XmlTag, name: String): WinRTTypeDefinition? =
    resolve(tag.getNamespaceByPrefix(name.substringBefore(':', "")), name.substringAfter(':'))

private fun XmlTag.ancestor(name: String) =
    generateSequence(parentTag) { it.parentTag }.firstOrNull { it.localName == name }

private fun WinUIXamlCatalog.target(tag: XmlTag?): WinRTTypeDefinition? =
    tag?.getAttributeValue("TargetType")?.trim()?.let { resolveName(tag, it) }

internal fun WinUIXamlCatalog.templateTarget(tag: XmlTag) = target(tag.ancestor("ControlTemplate"))

private fun WinUIXamlCatalog.styleTarget(style: XmlTag): String? {
    val parent = style.parentTag ?: return null
    val setter = if (parent.localName == "Setter.Value") parent.parentTag else parent
    val property: String
    val owner: WinRTTypeDefinition?
    if (setter?.localName == "Setter") {
        property = setter.getAttributeValue("Property") ?: return null
        owner = if ('.' in property) resolveName(setter, property.substringBefore('.'))
            else target(setter.ancestor("Style")) ?: templateTarget(setter)
    } else {
        if ('.' !in parent.localName) return null
        property = parent.localName
        val declared = resolve(parent.namespace, property.substringBefore('.'))
        val enclosing = parent.parentTag?.let { resolve(it.namespace, it.localName) }
        owner = enclosing?.takeIf { declared == null || acceptsType(declared.qualifiedName, it) } ?: declared
    }
    return styleTypedProperties(owner ?: return null)
        .firstOrNull { it.propertyName == property.substringAfterLast('.') }?.styleTargetType
}

private fun WinUIXamlCatalog.compatible(expected: String, actual: String): Boolean {
    if (expected == actual || expected == "Object" || expected == "System.Object") return true
    val scalar = winRTFundamentalTypeForName(actual)
    if (scalar != null) return scalar == winRTFundamentalTypeForName(expected)
    if (winRTFundamentalTypeForName(expected) != null) return false
    return types[actual]?.let { acceptsType(expected, it) } ?: true
}

internal fun WinUIXamlCatalog.contractWarning(attribute: XmlAttribute): String? {
    val tag = attribute.parent
    val value = attribute.value?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val actual: String
    val expected: String
    when {
        WinUIXamlSymbols.isDirective(attribute, "Name") && value.startsWith("PART_") -> {
            expected = templateParts(templateTarget(tag) ?: return null).find { it.name == value }?.typeName ?: return null
            actual = resolve(tag.namespace, tag.localName)?.qualifiedName ?: return null
        }
        tag.localName == "Style" && attribute.name == "TargetType" -> {
            expected = styleTarget(tag) ?: return null
            actual = resolveName(tag, value)?.qualifiedName ?: return null
        }
        value.startsWith('{') && value.endsWith('}') -> {
            val name = value.drop(1).trimStart().takeWhile { !it.isWhitespace() && it != '}' && it != ',' }
            if (name.isEmpty()) return null
            val extension = resolveName(tag, name) ?: resolveName(tag, "${name}Extension") ?: return null
            actual = markupExtensionReturnType(extension) ?: return null
            expected = WinUIXamlSymbols.member(tag, attribute.name)?.takeUnless { it.isEvent }?.typeName ?: return null
        }
        else -> return null
    }
    return if (compatible(expected, actual)) null else "$value requires $expected, found $actual."
}

internal fun WinUIXamlCatalog.contractSuggestions(attribute: XmlAttribute, entered: String): List<Pair<String, String>> {
    val tag = attribute.parent
    if (WinUIXamlSymbols.isDirective(attribute, "Name")) {
        val control = templateTarget(tag) ?: return emptyList()
        return when (tag.localName) {
            "VisualStateGroup" -> visualStates(control).map { it.groupName to control.name }.distinct()
            "VisualState" -> {
                val group = tag.ancestor("VisualStateGroup")?.getAttributeValue("Name", WinUIXamlCatalog.XAML)
                visualStates(control).filter { group.isNullOrBlank() || it.groupName == group }.map { it.name to it.groupName }
            }
            else -> templateParts(control).map { it.name to it.typeName }
        }
    }
    if (tag.localName == "Style" && attribute.name == "TargetType") {
        val expected = styleTarget(tag) ?: return emptyList()
        val name = expected.substringAfterLast('.')
        val prefix = if (resolveName(tag, name)?.qualifiedName == expected) ""
            else tag.getPrefixByNamespace("using:${expected.substringBeforeLast('.')}")?.let { "$it:" } ?: return emptyList()
        return listOf("$prefix$name" to expected)
    }
    if (entered.startsWith('{') && ':' in entered && entered.none(Char::isWhitespace)) {
        val prefix = entered.substringAfter('{').substringBefore(':')
        val member = WinUIXamlSymbols.member(tag, attribute.name)?.takeUnless { it.isEvent } ?: return emptyList()
        return candidates(tag.getNamespaceByPrefix(prefix)).mapNotNull { extension ->
            val result = markupExtensionReturnType(extension) ?: return@mapNotNull null
            if (compatible(member.typeName, result)) extension.name to result else null
        }
    }
    return emptyList()
}
