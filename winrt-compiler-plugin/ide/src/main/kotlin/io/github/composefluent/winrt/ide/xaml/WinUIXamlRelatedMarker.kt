package io.github.composefluent.winrt.ide.xaml

import com.intellij.codeInsight.daemon.RelatedItemLineMarkerInfo
import com.intellij.codeInsight.daemon.RelatedItemLineMarkerProvider
import com.intellij.codeInsight.navigation.NavigationGutterIconBuilder
import com.intellij.icons.AllIcons
import com.intellij.openapi.components.service
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiManager
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.psi.xml.XmlFile
import io.github.composefluent.winrt.ide.analysis.WinUIXamlSnapshotService
import io.github.composefluent.winrt.ide.project.WinRTProjectService
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtProperty
import com.intellij.openapi.module.ModuleUtilCore
import com.intellij.psi.search.*
import com.intellij.psi.xml.XmlAttribute
import com.intellij.psi.xml.XmlTag

class WinUIXamlRelatedMarker : RelatedItemLineMarkerProvider() {
    override fun getName() = "Kotlin classes and dependency properties in XAML"

    internal fun propertyTargets(property: KtProperty): Set<PsiElement> {
        if (property.isLocal || com.intellij.openapi.project.DumbService.isDumb(property.project)) return emptySet()
        val name = property.name ?: return emptySet()
        val spelling = when {
            property.delegateExpression?.text?.substringBefore('(')?.substringBefore('<')?.substringAfterLast('.') == "dependencyProperty" -> name
            property.initializer?.text?.contains("DependencyProperty.register") == true -> name.removeSuffix("Property")
            else -> return emptySet()
        }.replaceFirstChar(Char::uppercase)
        if (spelling.isBlank()) return emptySet()
        val module = ModuleUtilCore.findModuleForPsiElement(property) ?: return emptySet()
        val scope = GlobalSearchScope.getScopeRestrictedByFileTypes(GlobalSearchScope.moduleScope(module),
            WinUIXamlFileType.INSTANCE, com.intellij.ide.highlighter.XmlFileType.INSTANCE)
        val targets = linkedSetOf<PsiElement>()
        PsiSearchHelper.getInstance(property.project).processElementsWithWord({ leaf, _ ->
            if (WinUIXamlSymbols.isXaml(leaf.containingFile)) {
                val attribute = PsiTreeUtil.getParentOfType(leaf, XmlAttribute::class.java, false)
                val tag = PsiTreeUtil.getParentOfType(leaf, XmlTag::class.java, false)
                val member = when {
                    attribute != null && attribute.localName.substringAfter('.') == spelling ->
                        WinUIXamlAttributeAnalysis.forAttribute(attribute)
                    attribute == null && tag != null && tag.localName.endsWith(".$spelling") ->
                        WinUIXamlAttributeAnalysis.forName(tag, spelling)
                    else -> null
                }
                if (member?.targets?.any { property.manager.areElementsEquivalent(it, property) } == true)
                    targets.add(attribute?.nameElement ?: tag!!)
            }
            true
        }, scope, spelling, UsageSearchContext.ANY, true)
        return targets
    }
    override fun collectNavigationMarkers(element: PsiElement, result: MutableCollection<in RelatedItemLineMarkerInfo<*>>) {
        val property = element.parent as? KtProperty
        if (property != null && property.nameIdentifier == element) {
            val targets = propertyTargets(property)
            if (targets.isNotEmpty()) result += NavigationGutterIconBuilder.create(AllIcons.FileTypes.Xml)
                .setTargets(targets).setTooltipText("Navigate to XAML property usages").createLineMarkerInfo(element)
            return
        }
        val owner = element.parent as? KtClassOrObject ?: return
        if (owner.nameIdentifier != element) return
        val name = owner.fqName?.asString() ?: return
        val project = element.project
        val pages = project.service<WinUIXamlSnapshotService>().state.value.values.flatMap { it.declarations.pages }.filter { it.className == name }
        if (pages.isEmpty()) return
        val roots = project.service<WinRTProjectService>().modules.value.flatMap { it.xamlCompilations }.flatMap { it.sourceRoots }.distinct()
        val targets = pages.flatMap { page -> roots.mapNotNull { root ->
            val file = LocalFileSystem.getInstance().findFileByPath("${root.replace('\\', '/')}/${page.resourcePath}") ?: return@mapNotNull null
            (PsiManager.getInstance(project).findFile(file) as? XmlFile)?.rootTag?.getAttribute("Class", WinUIXamlCatalog.XAML)?.valueElement
        } }
        if (targets.isNotEmpty()) result += NavigationGutterIconBuilder.create(AllIcons.FileTypes.Xml)
            .setTargets(targets).setTooltipText("Navigate to XAML document").createLineMarkerInfo(element)
    }
}
