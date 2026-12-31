@file:OptIn(org.jetbrains.kotlin.analysis.api.KaExperimentalApi::class, org.jetbrains.kotlin.psi.KtExperimentalApi::class)

package io.github.composefluent.winrt.ide.analysis

import com.intellij.codeInspection.*
import com.intellij.openapi.project.Project
import com.intellij.psi.PsiElementVisitor
import io.github.composefluent.winrt.compiler.XamlAttachedProperty
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.annotations.KaAnnotationValue
import org.jetbrains.kotlin.analysis.api.symbols.*
import org.jetbrains.kotlin.analysis.api.types.*
import org.jetbrains.kotlin.idea.references.mainReference
import org.jetbrains.kotlin.name.FqName
import org.jetbrains.kotlin.name.Name
import org.jetbrains.kotlin.psi.*

private const val runtime = "io.github.composefluent.winrt.runtime"
private const val event = "$runtime.WinRTEvent"
private val families = XamlAttachedProperty.families.map { it.lowercase() }
private val delegates = setOf("windows.foundation.EventHandler", "windows.foundation.TypedEventHandler",
    "microsoft.ui.xaml.RoutedEventHandler", "windows.ui.xaml.RoutedEventHandler")

private class Rewrite(private val label: String, private val before: String, private val after: String,
    private val import: String? = null) : LocalQuickFix {
    override fun getFamilyName() = label
    override fun applyFix(project: Project, descriptor: ProblemDescriptor) {
        val expression = descriptor.psiElement as? KtExpression ?: return
        if (expression.text != before) return
        val file = expression.containingKtFile
        val replacement = if (import == null) after else {
            val name = file.importName(import)
            after.replaceFirst(".${import.substringAfterLast('.')}", ".$name")
        }
        expression.replace(KtPsiFactory(project).createExpression(replacement))
    }
}

private fun KaType?.fq() = (this as? KaClassType)?.classId?.asSingleFqName()?.asString()
private fun KaSession.resolve(call: KtCallExpression) =
    (call.calleeExpression as? KtNameReferenceExpression)?.mainReference?.resolveToSymbol() as? KaNamedFunctionSymbol

private fun KaNamedFunctionSymbol.id() = callableId?.asSingleFqName()?.asString()
private fun KaNamedFunctionSymbol.isEventMethod(method: String) =
    id() == "$event.$method" || (id() == "$runtime.$method" && receiverParameter?.returnType.fq() == event)

class WinRTUnclosedResourceInspection : LocalInspectionTool() {
    override fun buildVisitor(holder: ProblemsHolder, isOnTheFly: Boolean): PsiElementVisitor = object : KtVisitorVoid() {
        override fun visitCallExpression(expression: KtCallExpression) {
            val name = expression.calleeExpression?.text ?: return
            val target = (expression.parent as? KtDotQualifiedExpression)?.takeIf { it.selectorExpression == expression } ?: expression
            if (target.parent !is KtBlockExpression) return
            val message = analyze(expression) {
                if (target.isUsedAsExpression) return@analyze null
                val type = expression.expressionType as? KaClassType
                val pressure = type?.symbol?.annotations?.firstOrNull {
                    it.classId?.asSingleFqName()?.asString() == "$runtime.WinRTGCPressure"
                }?.arguments?.firstOrNull { it.name.asString() == "amount" }?.expression as? KaAnnotationValue.ConstantValue
                val amount = pressure?.value?.value
                if ((amount == "High" || amount == "Medium") && type != null &&
                    type.allSupertypes.any { it.fq() in setOf("kotlin.AutoCloseable", "java.lang.AutoCloseable",
                        "windows.foundation.IClosable", "io.github.composefluent.winrt.windows.foundation.IClosable") }) {
                    return@analyze "Discarded WinRT resource has $amount unmanaged memory/GPU pressure. Close it with .use { }."
                }
                if (name != "subscribe" && name != "toRandomAccessStream" && !name.startsWith("initialize")) return@analyze null
                val function = resolve(expression) ?: return@analyze null
                val known = when (name) {
                    "subscribe" -> function.isEventMethod(name)
                    "toRandomAccessStream" -> function.id() == "windows.storage.streams.toRandomAccessStream" &&
                        function.receiverParameter?.returnType.fq() == "kotlin.ByteArray"
                    else -> function.id() == "$runtime.RuntimeScope.Companion.$name" &&
                        function.returnType.fq() == "$runtime.RuntimeScope"
                }
                if (known) "Discarded WinRT resource must be closed" else null
            }
            if (message != null) holder.registerProblem(target, message,
                Rewrite("Wrap WinRT resource in use", target.text, "${target.text}.use {\n\n}"))
        }
    }
}

private val methods = XamlAttachedProperty.properties.values.flatMap { listOf(it.getter, it.setter) }.toSet() +
    setOf("register", "registerAttached", "hasFlag", "add", "subscribe")

class WinRTModernizationInspection : LocalInspectionTool() {
    override fun buildVisitor(holder: ProblemsHolder, isOnTheFly: Boolean): PsiElementVisitor = object : KtVisitorVoid() {
        override fun visitCallExpression(expression: KtCallExpression) {
            val method = expression.calleeExpression?.text?.takeIf { it in methods } ?: return
            val target = expression.parent as? KtDotQualifiedExpression ?: return
            if (target.selectorExpression != expression || expression.typeArgumentList != null ||
                expression.valueArguments.any { it.isNamed() || it.getSpreadElement() != null }) return
            if (method in listOf("add", "subscribe") &&
                expression.valueArguments.singleOrNull()?.getArgumentExpression() !is KtCallExpression) return
            val args = expression.valueArguments.map { it.getArgumentExpression() ?: return }
            if (args.isEmpty()) return
            val fix = analyze(expression) { replacement(target, expression, method, args) } ?: return
            holder.registerProblem(target, fix.familyName, ProblemHighlightType.WEAK_WARNING, fix)
        }
    }

    private fun KaSession.replacement(target: KtDotQualifiedExpression, call: KtCallExpression, method: String,
        args: List<KtExpression>): Rewrite? {
        val function = resolve(call) ?: return null
        val receiver = target.receiverExpression
        fun change(label: String, replacement: String, import: String? = null) =
            Rewrite(label, target.text, replacement, import)
        when (method) {
            "subscribe", "add" -> {
                if (!function.isEventMethod(method)) return null
                val wrapper = args.singleOrNull() as? KtCallExpression ?: return null
                val lambda = wrapper.valueArguments.singleOrNull()?.getArgumentExpression() as? KtLambdaExpression ?: return null
                val delegate = wrapper.expressionType as? KaClassType ?: return null
                if (delegate.fq() !in delegates || (delegate.expandedSymbol as? KaNamedClassSymbol)?.isFun != true) return null
                val eventType = receiver.expressionType as? KaClassType ?: return null
                if (eventType.fq() != event || eventType.typeArguments.singleOrNull()?.type?.semanticallyEquals(delegate) != true) return null
                // Generic extensions lose SAM conversion unless a nominal overload is visible.
                if (method == "subscribe" && function.isExtension &&
                    findTopLevelCallables(FqName(runtime), Name.identifier(method)).filterIsInstance<KaNamedFunctionSymbol>()
                        .none { it.isEventMethod(method) && it.valueParameters.singleOrNull()?.returnType.fq() == delegate.fq() }) return null
                if ("@${wrapper.calleeExpression?.text}" in lambda.text) return null
                return change("Use direct WinRT event lambda", "${receiver.text}.$method ${lambda.text}")
            }
            "hasFlag" -> {
                val type = receiver.expressionType as? KaClassType ?: return null
                val flag = args.singleOrNull() ?: return null
                val symbol = type.expandedSymbol as? KaNamedClassSymbol ?: return null
                if (function.id() != "${type.fq()}.hasFlag" ||
                    (symbol.superTypes.none { it.fq() == "$runtime.WinRTUInt32EnumValue" } &&
                        symbol.annotations.none { it.classId?.asSingleFqName()?.asString() == "$runtime.WinRTFlags" })) return null
                if (type.scope?.getCallableSignatures(Name.identifier("contains"))?.none {
                    val operator = it.symbol as? KaNamedFunctionSymbol
                    operator?.isOperator == true && operator.valueParameters.singleOrNull()?.returnType?.semanticallyEquals(type) == true
                } != false) return null
                return change("Use in for WinRT flags", "${flag.text} in ${receiver.text}")
            }
        }
        val owner = function.callableId?.classId?.asSingleFqName()?.asString()
            ?.removeSuffix(".Metadata")?.removeSuffix(".Companion") ?: return null
        val family = families.firstOrNull { owner.startsWith("$it.") } ?: return null
        if (owner == "$family.DependencyProperty" && method in listOf("register", "registerAttached")) {
            if (args.size !in 3..4) return null
            val property = (args[1] as? KtClassLiteralExpression)?.receiverExpression ?: return null
            val declaring = (args[2] as? KtClassLiteralExpression)?.receiverExpression ?: return null
            val overload = findTopLevelCallables(FqName(family), Name.identifier(method)).filterIsInstance<KaNamedFunctionSymbol>()
                .firstOrNull { it.receiverParameter?.returnType.fq() == "$owner.Metadata" && it.typeParameters.size == 2 }
                ?: return null
            val types = args.slice(1..2).map { (it.expressionType as? KaClassType)?.typeArguments?.singleOrNull()?.type ?: return null }
            if (overload.typeParameters.first().upperBounds.any { !types[1].isSubtypeOf(it) }) return null
            // A callback or a metadata variable cannot be passed as the reified default value.
            val metadata = args.getOrNull(3)?.takeUnless { it.text == "null" }
            val default = if (metadata == null) "" else {
                val ctor = metadata as? KtCallExpression ?: return null
                if (ctor.expressionType.fq() != "$family.PropertyMetadata" || overload.valueParameters.size < 2) return null
                val value = ctor.valueArguments.singleOrNull()?.getArgumentExpression() ?: return null
                if (value.expressionType?.isSubtypeOf(types.first()) != true) return null
                ", ${value.text}"
            }
            return change("Use reified DependencyProperty.$method",
                "${receiver.text}.$method<${declaring.text}, ${property.text}>(${args.first().text}$default)", "$family.$method")
        }
        val attached = XamlAttachedProperty.properties.values.singleOrNull {
            owner == "$family.${it.owner.lowercase().substringBeforeLast('.')}.${it.owner.substringAfterLast('.')}" &&
                (it.getter == method || it.setter == method)
        } ?: return null
        val setter = method == attached.setter
        if (args.size != (if (setter) 2 else 1) || setter && target.parent !is KtBlockExpression) return null
        val pkg = family + attached.packageSuffix
        val name = Name.identifier(attached.name)
        val element = args.first()
        val type = element.expressionType ?: return null
        if (type.scope?.getCallableSignatures(name)?.any() == true ||
            findTopLevelCallables(FqName(pkg), name).filterIsInstance<KaPropertySymbol>().none {
                val expected = it.receiverParameter?.returnType
                expected != null && expected.fq() == "$family.${attached.receiver}" && type.isSubtypeOf(expected) && (!setter || !it.isVal)
            }) return null
        val lhs = if (element is KtNameReferenceExpression || element is KtQualifiedExpression ||
            element is KtCallExpression || element is KtThisExpression) element.text else "(${element.text})"
        return change("Use ${attached.name} attached property", "$lhs.${attached.name}" +
            if (setter) " = ${args.last().text}" else "", "$pkg.${attached.name}")
    }
}
