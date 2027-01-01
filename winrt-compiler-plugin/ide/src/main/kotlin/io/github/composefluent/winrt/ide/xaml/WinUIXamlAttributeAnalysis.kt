package io.github.composefluent.winrt.ide.xaml

import com.intellij.codeInsight.intention.IntentionAction
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.project.Project
import com.intellij.psi.PsiFile
import com.intellij.psi.SmartPointerManager
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.psi.xml.XmlFile
import io.github.composefluent.winrt.metadata.WinRTPropertyAnimatability
import com.intellij.lang.annotation.AnnotationHolder
import com.intellij.lang.annotation.Annotator
import com.intellij.lang.annotation.HighlightSeverity
import com.intellij.openapi.components.service
import com.intellij.openapi.project.DumbService
import com.intellij.openapi.roots.ProjectRootModificationTracker
import com.intellij.psi.PsiElement
import com.intellij.psi.util.CachedValueProvider
import com.intellij.psi.util.CachedValuesManager
import com.intellij.psi.util.PsiModificationTracker
import com.intellij.psi.xml.XmlAttribute
import com.intellij.psi.xml.XmlTag
import io.github.composefluent.winrt.ide.analysis.WinUIXamlSnapshotService
import io.github.composefluent.winrt.ide.fir.WinRTIdeTypeNames
import org.jetbrains.kotlin.analysis.api.KaExperimentalApi
import io.github.composefluent.winrt.ide.analysis.analyze
import org.jetbrains.kotlin.analysis.api.symbols.KaNamedClassSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaVariableSymbol
import org.jetbrains.kotlin.analysis.api.types.KaClassType
import org.jetbrains.kotlin.name.Name

/** Mirrors DirectUIXamlType's instance/attachable lookup and its
 * <Name>Property dependency-property convention. Metadata supplies the XAML
 * vocabulary; the Kotlin member scope supplies inheritance and real PSI. */
@OptIn(KaExperimentalApi::class)
internal object WinUIXamlAttributeAnalysis {
    data class Member(val primary: PsiElement?, val dependencyProperty: PsiElement?, val owner: PsiElement?, val attached: Boolean) {
        val targets get() = listOfNotNull(primary, dependencyProperty).distinct()
    }

    fun forAttribute(attribute: XmlAttribute): Member? {
        if (!WinUIXamlSymbols.isXaml(attribute.containingFile) || attribute.isNamespaceDeclaration ||
            XamlDesign.recognizes(attribute) || attribute.namespace == WinUIXamlCatalog.XAML || DumbService.isDumb(attribute.project)) return null
        return CachedValuesManager.getCachedValue(attribute) {
            CachedValueProvider.Result.create(inspect(attribute.parent, attribute.name), PsiModificationTracker.MODIFICATION_COUNT,
                ProjectRootModificationTracker.getInstance(attribute.project), attribute.project.service<WinUIXamlSnapshotService>(),
                attribute.project.service<WinUIXamlCatalogService>().modificationTracker)
        }
    }

    fun forName(tag: XmlTag, name: String): Member? = tag.getAttribute(name)?.let(::forAttribute) ?: inspect(tag, name)

    private fun inspect(tag: XmlTag, name: String): Member? {
        if (DumbService.isDumb(tag.project)) return null
        val attached = name.contains('.')
        val metadata = WinUIXamlSymbols.member(tag, name)
        val owner = if (attached) WinUIXamlSymbols.tagClass(tag, name.substringBefore('.'))
            else metadata?.owner?.let { WinUIXamlSymbols.kotlinClass(tag.containingFile, it) } ?: WinUIXamlSymbols.tagClass(tag)
        owner ?: return null
        val property = if (!attached && metadata != null) metadata.name else name.substringAfter('.').substringAfter(':')
        if (property.contains(':')) return null
        return analyze(owner) {
            val symbol = owner.classSymbol as? KaNamedClassSymbol ?: return@analyze null
            val names = WinUIXamlSymbols.memberNames(property)
            fun instance(): PsiElement? {
                val scope = symbol.defaultType.scope ?: return null
                for (candidate in names) {
                    val matches = scope.getCallableSignatures(Name.identifier(candidate)).filter { it.symbol is KaVariableSymbol }.toList()
                    matches.singleOrNull()?.symbol?.psi?.let { return it }
                }
                if (metadata?.isEvent == true) return scope.getCallableSignatures(Name.identifier("add$property"))
                    .singleOrNull()?.symbol?.psi
                return null
            }
            var primary = if (attached) null else instance()
            var dependency: PsiElement? = null
            val seen = hashSetOf<KaNamedClassSymbol>()
            fun statics(current: KaNamedClassSymbol) {
                if (!seen.add(current) || seen.size > 64) return
                val scope = current.companionObject?.defaultType?.scope
                if (scope != null) {
                    if (attached && primary == null) {
                        // GetX/SetX remain ordinary projected methods; accept the
                        // same Kotlin casing adaptation as property lookup.
                        primary = listOf("Get$property" to 1, "Set$property" to 2).firstNotNullOfOrNull { (method, arity) ->
                            WinUIXamlSymbols.memberNames(method).firstNotNullOfOrNull { candidate ->
                                scope.getCallableSignatures(Name.identifier(candidate)).filterIsInstance<org.jetbrains.kotlin.analysis.api.signatures.KaFunctionSignature<*>>()
                                    .singleOrNull { it.valueParameters.size == arity }?.symbol?.psi
                            }
                        }
                    }
                    if (dependency == null) {
                        dependency = WinUIXamlSymbols.memberNames("${property}Property").firstNotNullOfOrNull { candidate ->
                            scope.getCallableSignatures(Name.identifier(candidate)).filter { it.symbol is KaVariableSymbol }.singleOrNull()
                                ?.takeIf { variable -> (variable.returnType as? KaClassType)?.classId?.asSingleFqName()?.asString() in
                                    setOf("Microsoft.UI.Xaml.DependencyProperty", "Windows.UI.Xaml.DependencyProperty",
                                        WinRTIdeTypeNames.projection("Microsoft.UI.Xaml.DependencyProperty"),
                                        WinRTIdeTypeNames.projection("Windows.UI.Xaml.DependencyProperty")) }?.symbol?.psi
                        }
                    }
                }
                current.superTypes.mapNotNull { it.expandedSymbol as? KaNamedClassSymbol }.forEach(::statics)
            }
            statics(symbol)
            Member(primary, dependency, owner, attached).takeIf { it.targets.isNotEmpty() }
        }
    }
}

/** XML descriptors supply the ordinary Ctrl+B target. Offer the actual DP
 * registration as a second destination instead of jumping to its owner class. */
class WinUIXamlAttributeNavigation : com.intellij.codeInsight.navigation.actions.GotoDeclarationHandler {
    override fun getGotoDeclarationTargets(sourceElement: PsiElement?, offset: Int,
        editor: com.intellij.openapi.editor.Editor): Array<PsiElement>? {
        val attribute = com.intellij.psi.util.PsiTreeUtil.getParentOfType(sourceElement, XmlAttribute::class.java, false) ?: return null
        val name = attribute.nameElement ?: return null
        if (!name.textRange.containsOffset(offset)) return null
        val member = WinUIXamlAttributeAnalysis.forAttribute(attribute) ?: return null
        if (member.attached && offset < name.textRange.startOffset + name.text.lastIndexOf('.'))
            return member.owner?.let { arrayOf(it) }
        return member.targets.toTypedArray().takeIf { it.isNotEmpty() }
    }
}

class WinUIXamlAttributeAnnotator : Annotator {
    override fun annotate(element: PsiElement, holder: AnnotationHolder) {
        val attribute = element as? XmlAttribute ?: return
        if (!WinUIXamlSymbols.isXaml(attribute.containingFile)) return
        if (attribute.isNamespaceDeclaration) {
            val uri = attribute.value ?: return
            if ('?' in uri && WinUIXamlCatalog.namespaces(uri).isNotEmpty()) {
                XamlCondition.problem(uri.substringAfter('?'))?.let {
                    holder.newAnnotation(HighlightSeverity.WARNING, it).range(attribute.valueElement ?: attribute).create()
                }
            }
            return
        }
        if (XamlDesign.recognizes(attribute)) {
            holder.newSilentAnnotation(HighlightSeverity.TEXT_ATTRIBUTES).range(attribute.nameElement ?: attribute)
                .textAttributes(WinUIXamlMarkupColors.ATTRIBUTE).create()
            return
        }
        if (!DumbService.isDumb(attribute.project)) {
            if (attribute.name == "Storyboard.TargetProperty" && dependentAnimation(attribute)) {
                holder.newAnnotation(HighlightSeverity.WARNING,
                    "This dependent animation will not run without EnableDependentAnimation=\"True\".")
                    .range(attribute.valueElement ?: attribute).withFix(EnableDependentAnimation(attribute)).create()
            }
            WinUIXamlSymbols.catalog(attribute.containingFile)?.contractWarning(attribute)?.let { message ->
                holder.newAnnotation(HighlightSeverity.WARNING, message).range(attribute.valueElement ?: attribute).create()
            }
            val value = attribute.value?.trim()?.toLongOrNull()
            if (value != null) {
                val limits = WinUIXamlSymbols.member(attribute.parent, attribute.name)?.range
                if (limits != null && !limits.isEmpty() && value !in limits.first.toLong()..limits.last.toLong()) {
                    holder.newAnnotation(HighlightSeverity.WARNING, "WinRT value $value is outside the allowed range $limits.")
                        .range(attribute.valueElement ?: attribute).create()
                }
            }
        }
        val member = WinUIXamlAttributeAnalysis.forAttribute(attribute) ?: return
        val name = attribute.nameElement ?: return
        val color = if (member.dependencyProperty != null) WinUIXamlMarkupColors.DEPENDENCY_PROPERTY else WinUIXamlMarkupColors.ATTRIBUTE
        val range = if (member.attached) com.intellij.openapi.util.TextRange(
            name.textRange.startOffset + name.text.lastIndexOf('.') + 1, name.textRange.endOffset) else name.textRange
        holder.newSilentAnnotation(HighlightSeverity.TEXT_ATTRIBUTES).range(range).textAttributes(color).create()
    }
}

private val animations = setOf("DoubleAnimation", "DoubleAnimationUsingKeyFrames", "ColorAnimation",
    "ColorAnimationUsingKeyFrames", "PointAnimation", "PointAnimationUsingKeyFrames")
private val simpleProperty = Regex("""\w+""")
private val qualifiedProperty = Regex("""\(((?:\w+:)?\w+)\.(\w+)\)""")

private fun dependentAnimation(attribute: XmlAttribute): Boolean {
    val tag = attribute.parent
    if (tag.localName !in animations || tag.namespace != WinUIXamlCatalog.PRESENTATION) return false
    val enabled = tag.getAttribute("EnableDependentAnimation")
    if (enabled != null && !enabled.value?.trim().equals("False", ignoreCase = true)) return false
    if (tag.subTags.any { it.localName.endsWith(".EnableDependentAnimation") }) return false
    val path = attribute.value?.trim() ?: return false
    val file = tag.containingFile as? XmlFile ?: return false
    val catalog = WinUIXamlSymbols.catalog(file) ?: return false
    val member = if (simpleProperty.matches(path)) {
        val target = tag.getAttributeValue("Storyboard.TargetName") ?: return false
        if (target.isBlank()) return false
        val element = PsiTreeUtil.findChildrenOfType(file, XmlTag::class.java).singleOrNull {
            (it.getAttributeValue("Name", WinUIXamlCatalog.XAML) ?: it.getAttributeValue("Name")) == target
        } ?: return false
        val owner = catalog.resolve(element.namespace, element.localName) ?: return false
        catalog.members(owner).singleOrNull { it.name == path && !it.isEvent }
    } else {
        // Only accept complete qualified segments. A trailing indexer or unknown owner is ambiguous.
        val segments = qualifiedProperty.findAll(path).toList()
        if (segments.isEmpty() || segments.joinToString(".") { it.value } != path) return false
        segments.map { segment ->
            val (name, property) = segment.destructured
            val uri = tag.getNamespaceByPrefix(name.substringBefore(':', ""))
            val owner = catalog.resolve(uri, name.substringAfter(':')) ?: return false
            (catalog.members(owner) + catalog.attachedMembers(owner)).singleOrNull {
                it.name == property && !it.isEvent
            } ?: return false
        }.last()
    } ?: return false
    return catalog.animatability(member) == WinRTPropertyAnimatability.Dependent
}

private class EnableDependentAnimation(attribute: XmlAttribute) : IntentionAction {
    private val pointer = SmartPointerManager.createPointer(attribute)
    override fun getText() = "Set EnableDependentAnimation to True"
    override fun getFamilyName() = text
    override fun startInWriteAction() = true
    override fun isAvailable(project: Project, editor: Editor?, file: PsiFile?) =
        pointer.element?.let(::dependentAnimation) == true

    override fun invoke(project: Project, editor: Editor?, file: PsiFile?) {
        pointer.element?.takeIf(::dependentAnimation)?.parent?.setAttribute("EnableDependentAnimation", "True")
    }
}
