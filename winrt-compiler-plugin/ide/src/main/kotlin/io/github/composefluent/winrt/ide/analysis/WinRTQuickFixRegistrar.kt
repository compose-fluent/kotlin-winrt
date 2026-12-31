package io.github.composefluent.winrt.ide.analysis

import com.intellij.codeInsight.intention.IntentionAction
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.project.Project
import org.jetbrains.kotlin.analysis.api.KaExperimentalApi
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.fir.diagnostics.KaCompilerPluginDiagnostic3
import org.jetbrains.kotlin.analysis.api.fir.diagnostics.KaCompilerPluginDiagnostic4
import org.jetbrains.kotlin.idea.base.psi.addAnnotation
import org.jetbrains.kotlin.idea.base.psi.imports.addImport
import org.jetbrains.kotlin.idea.codeinsight.api.applicators.fixes.KotlinQuickFixFactory
import org.jetbrains.kotlin.idea.codeinsight.api.applicators.fixes.KotlinQuickFixRegistrar
import org.jetbrains.kotlin.idea.codeinsight.api.applicators.fixes.KtQuickFixesListBuilder
import org.jetbrains.kotlin.idea.codeinsight.api.classic.quickfixes.KotlinQuickFixAction
import org.jetbrains.kotlin.name.ClassId
import org.jetbrains.kotlin.name.FqName
import org.jetbrains.kotlin.name.Name
import org.jetbrains.kotlin.name.render
import org.jetbrains.kotlin.psi.*
import org.jetbrains.kotlin.psi.psiUtil.parentsWithSelf

private const val RUNTIME = "io.github.composefluent.winrt.runtime"
private const val PLATFORM = "WinRTSupportedOSPlatform"
private const val API_INFORMATION = "windows.foundation.metadata.ApiInformation"

/** Bind to K2's compiler plugin diagnostics. Never retain KaSession objects in actions. */
@OptIn(KaExperimentalApi::class)
class WinRTQuickFixRegistrar : KotlinQuickFixRegistrar() {
    override val list = KtQuickFixesListBuilder.registerPsiQuickFix {
        registerFactory(KotlinQuickFixFactory.IntentionBased<KaCompilerPluginDiagnostic3> { diagnostic ->
            if (diagnostic.factoryName != "WINRT_UNSAFE_PROJECTION_CAST") return@IntentionBased emptyList()
            val cast = diagnostic.psi as? KtOperationExpression ?: return@IntentionBased emptyList()
            val helper = when (diagnostic.parameter2) {
                "as" -> "asWinRT"
                "as?" -> "asWinRTOrNull"
                "is", "!is" -> "isWinRT"
                else -> return@IntentionBased emptyList()
            }
            listOf(ProjectionCastFix(cast, helper, diagnostic.parameter3 == true))
        })
        registerFactory(KotlinQuickFixFactory.IntentionBased<KaCompilerPluginDiagnostic4> { diagnostic ->
            if (diagnostic.factoryName != "WINRT_API_REQUIRES_HIGHER_WINDOWS_VERSION") emptyList()
            else contextOf<KaSession>().platformFixes(diagnostic)
        })
    }

    private fun KaSession.platformFixes(diagnostic: KaCompilerPluginDiagnostic4): List<IntentionAction> {
        val use = diagnostic.psi
        val target = use.parentsWithSelf.firstOrNull {
            it is KtNamedFunction && it.name != null || it is KtProperty && !it.isLocal || it is KtConstructor<*> ||
                it is KtClassOrObject && it.name != null || it is KtFile
        } as? KtAnnotated ?: return emptyList()
        val name = when (target) {
            is KtConstructor<*> -> target.getContainingClassOrObject().name
            is KtNamedDeclaration -> target.name
            else -> target.containingFile.name
        }
        val existing = target.annotationEntries.firstOrNull {
            it.typeReference?.type?.expandedSymbol?.classId?.asSingleFqName()?.asString() == "$RUNTIME.$PLATFORM"
        }
        val version = "windows${diagnostic.parameter2}"
        val propagate = PlatformAnnotationFix(existing ?: target, name ?: "constructor", version)
        val probe = (diagnostic.parameter4 as? List<*>)?.filterIsInstance<String>().orEmpty()
        // A guard without an else must not discard an initializer, a return value or a lambda result.
        val statement = use.parentsWithSelf.takeWhile { it !is KtDeclaration }
            .filterIsInstance<KtExpression>().firstOrNull { it.parent is KtBlockExpression }
        if (probe.isEmpty() || statement == null || statement is KtReturnExpression ||
            statement.isUsedAsExpression || findClass(ClassId.topLevel(FqName(API_INFORMATION))) == null
        ) return listOf(propagate)
        return listOf(propagate, ApiInformationFix(statement, probe))
    }
}

/** Extension calls require an import even when the receiver is fully qualified. */
internal fun KtFile.importName(path: String): String {
    val fqName = FqName(path)
    findAliasByFqName(fqName)?.name?.let { return Name.identifier(it).render() }
    val short = fqName.shortName()
    if (packageFqName == fqName.parent() || importDirectives.any {
            it.importedFqName == fqName || it.isAllUnder && it.importedFqName == fqName.parent()
        }) return short.render()
    val conflict = importDirectives.any { it.importedName == short } ||
        declarations.any { it is KtNamedDeclaration && it.nameAsName == short }
    val alias = if (conflict) Name.identifier("winrt" + short.asString().replaceFirstChar(Char::uppercaseChar)) else null
    addImport(fqName, alias = alias)
    return (alias ?: short).render()
}

private class ProjectionCastFix(
    cast: KtOperationExpression,
    private val helper: String,
    private val nullableReceiver: Boolean,
) : KotlinQuickFixAction<KtOperationExpression>(cast) {
    override fun getFamilyName() = "Use WinRT projection cast"
    override fun getText() = "Replace '${element?.operationReference?.text}' with '$helper'"

    override fun invoke(project: Project, editor: Editor?, file: KtFile) {
        val cast = element ?: return
        val (receiver, type) = when (cast) {
            is KtBinaryExpressionWithTypeRHS -> cast.left to (cast.right ?: return)
            is KtIsExpression -> cast.leftHandSide to (cast.typeReference ?: return)
            else -> return
        }
        val factory = KtPsiFactory(project)
        val nullable = type.typeElement as? KtNullableType
        val argument = nullable?.innerType?.let { factory.createType(it.text) } ?: type
        val method = file.importName("$RUNTIME.$helper")
        val operator = when {
            !nullableReceiver -> "."
            helper == "asWinRT" && nullable == null -> "!!."
            else -> "?."
        }
        val call = "$0$operator$method<$1>()"
        val replacement = when {
            cast !is KtIsExpression -> call
            !nullableReceiver -> if (cast.isNegated) "!$call" else call
            // null is T? is true, while null is T is false.
            nullable != null -> "($call ${if (cast.isNegated) "==" else "!="} false)"
            else -> "($call ${if (cast.isNegated) "!=" else "=="} true)"
        }
        cast.replace(factory.createExpressionByPattern(replacement, receiver, argument))
    }
}

private class PlatformAnnotationFix(target: KtElement, private val name: String, private val version: String) :
    KotlinQuickFixAction<KtElement>(target) {
    override fun getFamilyName() = "Propagate Windows version requirement"
    override fun getText() = "Add '@$PLATFORM(\"$version\")' to '$name'"

    override fun invoke(project: Project, editor: Editor?, file: KtFile) {
        val target = element ?: return
        val factory = KtPsiFactory(project)
        if (target is KtAnnotationEntry) {
            target.valueArguments.singleOrNull()?.getArgumentExpression()?.replace(factory.createExpression("\"$version\""))
            return
        }
        val annotation = "${file.importName("$RUNTIME.$PLATFORM")}(\"$version\")"
        if (target is KtModifierListOwner) {
            target.addAnnotation(factory.createAnnotationEntry("@$annotation"))
        } else if (target is KtFile) {
            val list = target.fileAnnotationList
            if (list == null) {
                val added = target.addBefore(factory.createFileAnnotationListWithAnnotation(annotation), target.packageDirective)
                target.addAfter(factory.createNewLine(), added)
            } else {
                list.add(factory.createNewLine())
                list.add(factory.createFileAnnotation(annotation))
            }
        }
    }
}

private class ApiInformationFix(statement: KtExpression, private val probe: List<String>) :
    KotlinQuickFixAction<KtExpression>(statement) {
    override fun getFamilyName() = "Guard Windows API availability"
    override fun getText() = "Surround with 'if (ApiInformation.${probe.first()}(...))' check"

    override fun invoke(project: Project, editor: Editor?, file: KtFile) {
        val statement = element ?: return
        val api = file.importName(API_INFORMATION)
        val arguments = probe.drop(1).mapIndexed { index, value ->
            if (index > 0 && probe.first() == "isApiContractPresent") "${value}u"
            else "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"").replace("$", "\\$") + "\""
        }
        val factory = KtPsiFactory(project)
        val condition = factory.createExpression("$api.${probe.first()}(${arguments.joinToString()})")
        statement.replace(factory.createExpressionByPattern("if ($0) {\n$1\n}", condition, statement))
    }
}
