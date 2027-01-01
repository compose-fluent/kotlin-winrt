package io.github.composefluent.winrt.ide.xaml

import com.intellij.codeInsight.intention.IntentionAction
import com.intellij.lang.annotation.*
import com.intellij.openapi.components.service
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.project.Project
import com.intellij.psi.*
import com.intellij.psi.xml.*
import io.github.composefluent.winrt.ide.project.WinRTProjectService
import io.github.composefluent.winrt.metadata.*

private const val MC = "http://schemas.openxmlformats.org/markup-compatibility/2006"

internal fun windowsVersion(text: String): Long? {
    val parts = text.lowercase().removePrefix("windows").split('.')
    if (parts.size != 4) return null
    return parts.fold(0L) { n, part -> (n shl 16) + (part.toUShortOrNull()?.toLong() ?: return null) }
}

data class XamlRequirement(val platform: String, val version: Long, val contract: String?, val major: Int) {
    fun condition(owner: String, property: String?) = when {
        contract != null -> "IsApiContractPresent($contract,$major)"
        property != null -> "IsPropertyPresent($owner,$property)"
        else -> "IsTypePresent($owner)"
    }

    fun covered(uri: String, owner: String, property: String?): Boolean {
        val guard = uri.substringAfter('?', "").replace(" ", "")
        if (property == null && guard == "IsTypePresent($owner)") return true
        if (property != null && guard == "IsPropertyPresent($owner,$property)") return true
        if (contract == null || !guard.startsWith("IsApiContractPresent($contract,") || !guard.endsWith(')')) return false
        return (guard.substringAfter(',').dropLast(1).toIntOrNull() ?: 0) >= major
    }
}

internal fun WinRTAttributedDefinition.xamlRequirement(): XamlRequirement? {
    var best: XamlRequirement? = null
    fun add(platform: String?, contract: String? = null, major: Int = 0) {
        val version = windowsVersion(platform ?: return) ?: return
        if (version > (best?.version ?: 0)) best = XamlRequirement(platform.lowercase().removePrefix("windows"), version, contract, major)
    }
    for (entry in introductionContracts) {
        val name = entry.contractName ?: continue
        val precise = (this as? WinRTTypeDefinition)?.availability?.contractVersion
            ?.takeIf { it.contractName == name && it.version == entry.version }
        add(precise?.platformVersion ?: entry.platformVersion ?: getContractPlatform(name, entry.majorVersion), name, entry.majorVersion)
    }
    for (attribute in customAttributes) if (attribute.typeName.removeSuffix("Attribute") in
        listOf("System.Runtime.Versioning.SupportedOSPlatform", "io.github.composefluent.winrt.runtime.WinRTSupportedOSPlatform"))
        add(attribute.fixedArguments.firstOrNull()?.stringValue)
    return best
}

class WinUIXamlVersionAnnotator : Annotator {
    override fun annotate(element: PsiElement, holder: AnnotationHolder) {
        val tag = element as? XmlTag ?: return
        val file = tag.containingFile
        if (!WinUIXamlSymbols.isXaml(file)) return
        val path = file.originalFile.virtualFile?.path ?: return
        fun inside(root: String) = path.startsWith(root.replace('\\', '/').trimEnd('/') + "/", true)
        val module = tag.project.service<WinRTProjectService>().modules.value.filter {
            inside(it.projectDirectory) || it.xamlCompilations.any { c -> c.sourceRoots.any(::inside) }
        }.maxByOrNull { it.projectDirectory.length } ?: return
        val sources = module.sourceSets.filter { set -> set.kotlinRoots.any(::inside) }.ifEmpty { module.sourceSets }
        val minimum = sources.mapNotNull { it.compilerMinimumWindowsVersion?.let(::windowsVersion) }.minOrNull()
            ?: module.packageLayouts.mapNotNull { windowsVersion(it.minWindowsVersion) }.minOrNull() ?: return
        val catalog = WinUIXamlSymbols.catalog(file) ?: return
        fun check(target: PsiElement, requirement: XamlRequirement?, owner: String, property: String?, uri: String) {
            if (requirement == null || requirement.version <= minimum) return
            if (requirement.covered(uri, owner, property) ||
                generateSequence(tag) { it.parentTag }.any { requirement.covered(it.namespace, owner, property) }) return
            val name = (target as? XmlAttribute)?.nameElement ?: com.intellij.xml.util.XmlTagUtil.getStartTagNameElement(tag) ?: return
            val warning = holder.newAnnotation(HighlightSeverity.WARNING,
                "Requires Windows ${requirement.platform}, above the module minimum").range(name)
            if ('?' !in uri && (requirement.contract != null || property == null || target !is XmlAttribute ||
                    WinUIXamlSymbols.member(tag, target.localName)?.isEvent != true))
                warning.withFix(ConditionalNamespace(target, uri + "?" + requirement.condition(owner, property)))
            warning.create()
        }
        val type = catalog.resolve(tag.namespace, tag.localName.substringBefore('.'))
        val members by lazy { type?.let(catalog::members).orEmpty() }
        if (type != null && '.' in tag.localName) {
            val name = tag.localName.substringAfter('.')
            val member = members.firstOrNull { it.name == name } ?: catalog.attachedMembers(type).firstOrNull { it.name == name }
            check(tag, member?.requirement, member?.owner ?: type.qualifiedName, name, tag.namespace)
        } else if (type != null) check(tag, catalog.requirements(type)[""], type.qualifiedName, null, tag.namespace)
        for (attribute in tag.attributes) {
            if (attribute.isNamespaceDeclaration) continue
            val uri = when {
                attribute.namespacePrefix.isNotEmpty() -> attribute.namespace
                '.' in attribute.localName -> tag.getNamespaceByPrefix("").substringBefore('?')
                else -> tag.namespace.substringBefore('?')
            }
            if (uri.substringBefore('?') != tag.namespace.substringBefore('?') && '.' !in attribute.localName) continue
            val member = if ('.' in attribute.localName) WinUIXamlSymbols.member(tag, attribute.name)
                else members.firstOrNull { it.name == attribute.localName }
            member ?: continue
            val ownerRequirement = if ('.' in attribute.localName)
                catalog.types[member.owner]?.let { catalog.requirements(it)[""] } else null
            val required = if ((ownerRequirement?.version ?: 0) > (member.requirement?.version ?: 0))
                ownerRequirement else member.requirement
            check(attribute, required, member.owner, member.name, uri)
        }
    }
}

internal class ConditionalNamespace(target: PsiElement, private val uri: String) : IntentionAction {
    private val pointer = SmartPointerManager.createPointer(target)
    override fun getText() = "Guard with ${uri.substringAfter('?')}"
    override fun getFamilyName() = "Add Conditional XAML namespace"
    override fun startInWriteAction() = true
    override fun isAvailable(project: Project, editor: Editor?, file: PsiFile?) = pointer.element != null
    override fun invoke(project: Project, editor: Editor?, file: PsiFile?) {
        val target = pointer.element ?: return
        val tag = (target as? XmlTag) ?: (target as XmlAttribute).parent
        val root = (tag.containingFile as XmlFile).rootTag ?: return
        fun prefix(base: String, namespace: String): String {
            root.getPrefixByNamespace(namespace)?.takeIf { it.isNotEmpty() && tag.getNamespaceByPrefix(it) == namespace }?.let { return it }
            val name = generateSequence(0) { it + 1 }.map { if (it == 0) base else "$base$it" }
                .first { tag.getNamespaceByPrefix(it).isEmpty() && root.getNamespaceByPrefix(it).isEmpty() }
            root.setAttribute("xmlns:$name", namespace)
            return name
        }
        val guard = prefix("contract", uri)
        val mc = prefix("mc", MC)
        val ignored = root.getAttributeValue("Ignorable", MC).orEmpty().split(Regex("\\s+")).filter(String::isNotEmpty)
        if (guard !in ignored) root.setAttribute("$mc:Ignorable", (ignored + guard).joinToString(" "))
        if (target is XmlAttribute) target.setName("$guard:${target.localName}") else tag.setName("$guard:${tag.localName}")
    }
}
