package io.github.composefluent.winrt.ide.xaml

import com.intellij.lang.documentation.AbstractDocumentationProvider
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.util.text.StringUtil
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.psi.xml.XmlAttribute
import com.intellij.psi.xml.XmlTag
import io.github.composefluent.winrt.metadata.*

class WinUIXamlDocumentationProvider : AbstractDocumentationProvider() {
    override fun getCustomDocumentationElement(
        editor: Editor, file: PsiFile, contextElement: PsiElement?, targetOffset: Int,
    ): PsiElement? {
        if (!WinUIXamlSymbols.isXaml(file)) return null
        val element = contextElement ?: file.findElementAt(targetOffset) ?: return null
        val target = PsiTreeUtil.getParentOfType(element, XmlAttribute::class.java, false)
            ?: PsiTreeUtil.getParentOfType(element, XmlTag::class.java, false)
        return target?.takeIf { generateDoc(it, element) != null }
    }

    override fun generateDoc(element: PsiElement, originalElement: PsiElement?): String? {
        val source = originalElement?.takeIf { WinUIXamlSymbols.isXaml(it.containingFile) } ?: element
        if (!WinUIXamlSymbols.isXaml(source.containingFile)) return null
        val tag = PsiTreeUtil.getParentOfType(source, XmlTag::class.java, false) ?: return null
        val catalog = WinUIXamlSymbols.catalog(tag.containingFile) ?: return null
        val attribute = PsiTreeUtil.getParentOfType(source, XmlAttribute::class.java, false)
        val part = attribute?.takeIf { WinUIXamlSymbols.isDirective(it, "Name") }?.let {
            catalog.templateTarget(tag)?.let { target -> catalog.templateParts(target).find { it.name == attribute.value } }
        }
        val member = when {
            part != null -> null
            attribute != null -> WinUIXamlSymbols.member(tag, attribute.name) ?: return null
            '.' in tag.localName -> tag.parentTag?.let { WinUIXamlSymbols.member(it, tag.localName.substringAfter('.')) }
            else -> null
        }
        val type = when {
            part != null -> catalog.templateTarget(tag)
            member != null -> catalog.types[member.owner]
            else -> catalog.resolve(tag.namespace, tag.localName)
        } ?: return null
        val name = type.qualifiedName
        val key = when {
            member == null -> "T:$name"
            member.isEvent -> "E:$name.${member.name}"
            else -> "P:$name.${member.name}"
        }
        val doc = catalog.documentation[key]
        val requirements = catalog.requirements(type)
        val requirement = requirements[member?.name] ?: requirements[""]
        fun escape(value: String) = StringUtil.escapeXmlEntities(value)
        return buildString {
            append("<div class='definition'><pre>").append(escape(key.drop(2)))
            if (member != null) append(" : ").append(escape(member.typeName))
            if (part != null) append(" · ").append(escape("${part.name} : ${part.typeName}"))
            append("</pre></div><div class='content'>")
            for (paragraph in listOfNotNull(doc?.summary, doc?.remarks).filter(String::isNotBlank)) {
                append("<p>").append(escape(paragraph).replace("\n\n", "<br><br>")
                    .replace(Regex("`([^`]+)`"), "<code>$1</code>")).append("</p>")
            }
            fun section(label: String, values: List<String>) {
                if (values.isNotEmpty()) append("<p><b>$label</b><br>").append(values.joinToString("<br>") { escape(it) }).append("</p>")
            }
            val declaration = when {
                member == null -> null
                member.isEvent -> type.events.find { it.name == member.name }
                else -> type.properties.find { it.name == member.name }
            }
            val contracts = (type.introductionContracts + declaration?.introductionContracts.orEmpty())
                .mapNotNull { c -> c.contractName?.let { "$it v${c.majorVersion}" } }
            section("Availability", (contracts + listOfNotNull(
                requirement?.contract?.let { "$it v${requirement.major}" }, requirement?.let { "Windows ${it.platform}" }
            )).distinct())
            if (type.marshalingBehavior == WinRTMarshalingBehavior.None) {
                section("MarshalingBehavior.None", listOf("Apartment-bound. Cannot be marshaled across COM apartments or threads."))
            }
            if (member?.isVariant == true || member == null && type.hasVariant) {
                section("Variant", listOf("Accepts WinRT PropertyValue-boxable values or WinRT runtime values."))
            }
            if (member != null && !member.isEvent) {
                section("Default value", listOfNotNull(member.defaultValue))
                when (catalog.animatability(member)) {
                    WinRTPropertyAnimatability.Independent -> section("Animation", listOf("Independently animatable"))
                    WinRTPropertyAnimatability.ConditionallyIndependent ->
                        section("Animation", listOf("Conditionally independently animatable"))
                    WinRTPropertyAnimatability.Dependent -> Unit
                }
            }
            section("Template parts", catalog.templateParts(type).map { "${it.name} · ${it.typeName}" })
            section("Visual states", catalog.visualStates(type).groupBy { it.groupName }.map { (group, states) ->
                "$group · ${states.joinToString { it.name }}"
            })
            section("Style targets", catalog.styleTypedProperties(type).map { "${it.propertyName} · ${it.styleTargetType}" })
            section("Returns", listOfNotNull(catalog.markupExtensionReturnType(type)))
            append("</div>")
        }
    }
}
