package io.github.composefluent.winrt.ide.xaml

import com.intellij.psi.xml.XmlAttribute
import com.intellij.psi.xml.XmlTag

internal object XamlDesign {
    const val DESIGN = "http://schemas.microsoft.com/expression/blend/2008"
    const val COMPATIBILITY = "http://schemas.openxmlformats.org/markup-compatibility/2006"
    val attributes = mapOf(
        DESIGN to listOf("DesignWidth", "DesignHeight", "DataContext", "IsHidden"),
        COMPATIBILITY to listOf("Ignorable"),
    )

    fun recognizes(attribute: XmlAttribute) = attribute.namespace == DESIGN ||
        attribute.namespace == COMPATIBILITY && attribute.localName == "Ignorable"

    fun dataType(tag: XmlTag): String? {
        for (ancestor in generateSequence(tag) { it.parentTag }) {
            val context = ancestor.getAttributeValue("DataContext", DESIGN)?.trim()
            if (context != null) {
                val name = if (context.startsWith('{')) {
                    val extension = context.substringAfter('{').substringBefore(' ').substringBefore(',')
                    if (extension.substringAfter(':') != "DesignInstance" ||
                        ancestor.getNamespaceByPrefix(extension.substringBefore(':')) != DESIGN) return null
                    val args = context.removePrefix("{$extension").removeSuffix("}").trimStart(',', ' ').split(',')
                    args.firstOrNull { it.substringBefore('=').trim() == "Type" }?.substringAfter('=')?.trim()
                        ?: args.firstOrNull()?.trim() ?: return null
                } else context
                return WinUIXamlScopes.qualifiedType(ancestor, name)
            }
            val property = ancestor.subTags.firstOrNull { it.namespace == DESIGN && it.localName.endsWith(".DataContext") }
            if (property != null) {
                val instance = property.subTags.singleOrNull() ?: return null
                return WinUIXamlScopes.qualifiedType(instance, instance.name)
            }
            if (ancestor.getAttribute("DataContext") != null || ancestor.localName.endsWith("Template")) break
        }
        return null
    }
}
