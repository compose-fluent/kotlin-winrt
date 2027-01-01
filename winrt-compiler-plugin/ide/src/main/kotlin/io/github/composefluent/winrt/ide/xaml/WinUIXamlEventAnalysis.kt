package io.github.composefluent.winrt.ide.xaml

import com.intellij.lang.annotation.Annotator
import com.intellij.lang.annotation.AnnotationHolder
import com.intellij.lang.annotation.HighlightSeverity
import com.intellij.openapi.project.DumbService
import com.intellij.openapi.components.service
import io.github.composefluent.winrt.ide.analysis.WinUIXamlSnapshotService
import com.intellij.psi.PsiElement
import com.intellij.psi.util.CachedValueProvider
import com.intellij.psi.util.CachedValuesManager
import com.intellij.psi.util.PsiModificationTracker
import com.intellij.openapi.roots.ProjectRootModificationTracker
import com.intellij.psi.xml.XmlAttribute
import com.intellij.psi.xml.XmlAttributeValue
import com.intellij.psi.xml.XmlTag
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.KaExperimentalApi
import io.github.composefluent.winrt.ide.analysis.analyze
import org.jetbrains.kotlin.analysis.api.signatures.KaFunctionSignature
import org.jetbrains.kotlin.analysis.api.symbols.KaNamedFunctionSymbol
import org.jetbrains.kotlin.analysis.api.types.KaErrorType
import org.jetbrains.kotlin.analysis.api.types.KaType
import org.jetbrains.kotlin.analysis.api.renderer.types.impl.KaTypeRendererForSource
import org.jetbrains.kotlin.name.Name
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.types.Variance

/** IDE form of XamlSemanticExport/XamlPageBodies' instance-method contract.
 * The projected add<Event> parameter closes generic delegate arguments before
 * looking up invoke; no event/control-specific signature table lives in the IDE.
 * Only PSI and immutable diagnostics escape the Analysis API session.
 */
@OptIn(KaExperimentalApi::class)
internal object WinUIXamlEventAnalysis {
    data class Handler(val name: String, val declaration: PsiElement?, val problem: String?, val nullableArgs: Int? = null)
    data class Parameter(val name: String, val type: String)
    data class Result(val candidates: List<Handler>, val delegateAvailable: Boolean, val parameters: List<Parameter>? = null) {
        fun matching(name: String) = candidates.filter { it.name == name }.ifEmpty {
            candidates.filter { it.name == name.replaceFirstChar(Char::lowercase) }
        }
        fun target(name: String) = matching(name).singleOrNull()?.declaration
        fun problem(name: String): String? {
            val handlers = matching(name)
            return when {
                handlers.isEmpty() -> "XAML event handler '$name' was not found in the owning Kotlin class."
                handlers.size > 1 -> "XAML event handler '$name' is overloaded; an unambiguous instance method is required."
                else -> handlers.single().problem
            }
        }
    }

    fun forAttribute(attribute: XmlAttribute): Result? {
        if (!WinUIXamlSymbols.isXaml(attribute.containingFile) || DumbService.isDumb(attribute.project)) return null
        val member = WinUIXamlSymbols.member(attribute.parent, attribute.localName)?.takeIf { it.isEvent } ?: return null
        return CachedValuesManager.getCachedValue(attribute) {
            val result = inspect(attribute.parent, member)
            CachedValueProvider.Result.create(result, PsiModificationTracker.MODIFICATION_COUNT,
                ProjectRootModificationTracker.getInstance(attribute.project), attribute.project.service<WinUIXamlSnapshotService>())
        }
    }

    private fun inspect(tag: XmlTag, member: WinUIXamlMember): Result? {
        val owner = WinUIXamlSymbols.ownerClass(tag) ?: return null
        return analyze(owner) {
                val ownerType = owner.classSymbol?.defaultType ?: return@analyze null
                val handlers = ownerType.scope?.getCallableSignatures { true }
                    ?.filterIsInstance<KaFunctionSignature<*>>()
                    ?.filter { it.symbol is KaNamedFunctionSymbol && it.symbol.psi is KtNamedFunction }
                    ?.toList().orEmpty()
                val invoke = delegateInvoke(tag, member)
                val parameters = invoke?.takeIf { it.returnType.semanticallyEquals(builtinTypes.unit) &&
                    it.valueParameters.all { parameter -> resolved(parameter.returnType) } }?.valueParameters?.mapIndexed { index, parameter ->
                    Parameter(parameter.symbol.name.asString().takeIf(WinUIXamlEventCreation::isIdentifier) ?: "arg$index",
                        parameter.returnType.render(KaTypeRendererForSource.WITH_QUALIFIED_NAMES, Variance.IN_VARIANCE))
                }
                Result(handlers.map { handler ->
                    val symbol = handler.symbol as KaNamedFunctionSymbol
                    val problem = handlerProblem(handler, invoke)
                    val legacy = if (problem != null || invoke == null) null else
                        handler.valueParameters.indices.firstOrNull { index ->
                            val expected = invoke.valueParameters[index].returnType
                            val actual = handler.valueParameters[index].returnType
                            expected is org.jetbrains.kotlin.analysis.api.types.KaClassType &&
                                expected.classId.shortClassName.asString().endsWith("EventArgs") &&
                                !expected.isMarkedNullable && actual.isMarkedNullable &&
                                actual.semanticallyEquals(expected.withNullability(true))
                        }
                    Handler(symbol.name.asString(), symbol.psi, problem ?: legacy?.let {
                        "XAML event handler parameter ${it + 1} should match the non-null EventArgs signature."
                    }, legacy)
                }, invoke != null, parameters)
        }
    }

    context(session: KaSession)
    private fun delegateInvoke(tag: XmlTag, member: WinUIXamlMember): KaFunctionSignature<*>? = with(session) {
        val control = WinUIXamlSymbols.tagClass(tag) ?: return null
        val type = control.classSymbol?.defaultType ?: return null
        val add = type.scope?.getCallableSignatures(Name.identifier("add${member.name}"))
            ?.filterIsInstance<KaFunctionSignature<*>>()?.singleOrNull() ?: return null
        val delegate = add.valueParameters.singleOrNull()?.returnType ?: return null
        return delegate.scope?.getCallableSignatures(Name.identifier("invoke"))
            ?.filterIsInstance<KaFunctionSignature<*>>()?.singleOrNull()
    }

    context(session: KaSession)
    private fun handlerProblem(handler: KaFunctionSignature<*>, invoke: KaFunctionSignature<*>?): String? = with(session) {
        val symbol = handler.symbol as KaNamedFunctionSymbol
        val name = symbol.name.asString()
        if (symbol.isSuspend || symbol.isStatic || symbol.isExtension || symbol.typeParameters.isNotEmpty() ||
            symbol.contextParameters.isNotEmpty() || symbol.valueParameters.any { it.isVararg })
            return "XAML event handler '$name' must be an ordinary instance method without type, context or vararg parameters."
        if (handler.returnType !is KaErrorType && !handler.returnType.semanticallyEquals(builtinTypes.unit))
            return "XAML event handler '$name' must return Unit."
        if (invoke == null) return null // Dependencies may still be preparing; do not invent a signature.
        if (handler.valueParameters.size != invoke.valueParameters.size)
            return "XAML event handler '$name' requires ${invoke.valueParameters.size} parameters."
        handler.valueParameters.zip(invoke.valueParameters).forEachIndexed { index, (destination, source) ->
            if (resolved(source.returnType) && resolved(destination.returnType) &&
                !source.returnType.isSubtypeOf(destination.returnType))
                return "XAML event handler '$name' parameter ${index + 1} cannot accept the event delegate parameter (including nullability)."
        }
        return null
    }

    private fun resolved(type: KaType) = type !is KaErrorType
}

class WinUIXamlEventAnnotator : Annotator {
    override fun annotate(element: PsiElement, holder: AnnotationHolder) {
        val value = element as? XmlAttributeValue ?: return
        val attribute = value.parent as? XmlAttribute ?: return
        if (value.value.isBlank() || value.value.trimStart().startsWith('{')) return
        val result = WinUIXamlEventAnalysis.forAttribute(attribute) ?: return
        val problem = result.problem(value.value) ?: return
        val handler = result.matching(value.value).singleOrNull()
        val legacy = handler?.nullableArgs
        val annotation = holder.newAnnotation(if (legacy == null) HighlightSeverity.ERROR else HighlightSeverity.WARNING, problem).range(value.valueTextRange)
        WinUIXamlEventCreation.proposal(attribute, value.value, result)?.let { creation ->
            annotation.withFix(WinUIXamlCreateEventHandler(value, creation))
        }
        if (legacy != null) {
            val function = handler.declaration as? KtNamedFunction
            val type = function?.valueParameters?.getOrNull(legacy)?.typeReference
            if (type != null && type.containingFile.isWritable && type.text.endsWith('?'))
                annotation.withFix(WinUIXamlNormalizeHandler(type))
        }
        annotation.create()
    }
}
