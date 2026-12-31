package io.github.composefluent.winrt.compiler.platform

import org.jetbrains.kotlin.KtSourceElement
import org.jetbrains.kotlin.diagnostics.DiagnosticReporter
import org.jetbrains.kotlin.diagnostics.reportOn
import org.jetbrains.kotlin.fir.analysis.checkers.context.CheckerContext
import org.jetbrains.kotlin.fir.declarations.*
import org.jetbrains.kotlin.fir.expressions.*
import org.jetbrains.kotlin.fir.references.toResolvedFunctionSymbol
import org.jetbrains.kotlin.fir.symbols.FirBasedSymbol
import org.jetbrains.kotlin.fir.symbols.impl.*
import org.jetbrains.kotlin.name.Name

private val featureId = runtimeAnnotation("WinRTFeature")
private val rangeId = runtimeAnnotation("WinRTRange")
private val threadingId = runtimeAnnotation("WinRTThreading")
private val dualId = runtimeAnnotation("WinRTDualApiPartition")

context(context: CheckerContext, reporter: DiagnosticReporter)
internal fun checkMetadata(
    source: KtSourceElement,
    type: FirClassLikeSymbol<*>?,
    member: FirCallableSymbol<*>?,
    accessor: FirPropertyAccessorSymbol?,
    uwp: Boolean,
) {
    val session = context.session
    val feature = accessor?.getAnnotationWithResolvedArgumentsByClassId(featureId, session)
        ?: member?.getAnnotationWithResolvedArgumentsByClassId(featureId, session)
        ?: type?.getAnnotationWithResolvedArgumentsByClassId(featureId, session)
    if (feature != null) {
        val stage = feature.getStringArgument(Name.identifier("stage"))
        if (stage == "AlwaysDisabled" || stage == "DisabledByDefault") {
            val name = feature.getStringArgument(Name.identifier("name")).orEmpty().ifBlank {
                member?.callableId?.asSingleFqName()?.asString() ?: type?.metadataName(session).orEmpty()
            }
            reporter.reportOn(source, WindowsPlatformDiagnostics.WINRT_DISABLED_FEATURE, name, stage)
        }
    }
    if (!uwp || type == null || type.hasAnnotationWithClassId(dualId, session)) return
    // Absence of DualApiPartition is common even for UniversalApiContract. Unknown and
    // device-family contracts are not evidence that a desktop app model is required.
    val contracts = type.resolvedAnnotationsWithArguments.getAnnotationsByClassId(contractId, session)
    if (contracts.isNotEmpty() && contracts.all {
        val name = it.getStringArgument(Name.identifier("contract"))
        name == "Windows.Foundation.DesktopApiContract" || name == "Windows.Desktop.DesktopContract" ||
            name == "Windows.Desktop.DesktopApiContract"
    }) reporter.reportOn(source, WindowsPlatformDiagnostics.WINRT_DESKTOP_ONLY, type.metadataName(session))
}

context(context: CheckerContext, reporter: DiagnosticReporter)
internal fun checkArguments(
    call: FirFunctionCall,
    member: FirCallableSymbol<*>,
    owner: FirClassLikeSymbol<*>?,
    source: KtSourceElement,
) {
    call.resolvedArgumentMapping?.forEach { (argument, parameter) ->
        checkRange(argument.unwrapArgument(), parameter.symbol)
    }
    if (member !is FirConstructorSymbol || owner == null) return
    val model = owner.getAnnotationWithResolvedArgumentsByClassId(threadingId, context.session)
        ?.getStringArgument(Name.identifier("model"))
    if (model == "STA" && context.directMtaScope()) {
        reporter.reportOn(source, WindowsPlatformDiagnostics.WINRT_STA_ACTIVATION, owner.metadataName(context.session))
    }
}

private fun CheckerContext.directMtaScope(): Boolean {
    val lambda = containingDeclarations.lastOrNull { it is FirFunctionSymbol<*> } as? FirAnonymousFunctionSymbol ?: return false
    val scope = containingElements.filterIsInstance<FirFunctionCall>().lastOrNull { call ->
        call.arguments.any { (it.unwrapArgument() as? FirAnonymousFunctionExpression)?.anonymousFunction?.symbol === lambda }
    } ?: return false
    fun FirFunctionCall.id() = calleeReference.toResolvedFunctionSymbol()?.callableId?.asSingleFqName()?.asString()
    val initializer = when (scope.id()) {
        "kotlin.use", "kotlin.io.use" -> scope.explicitReceiver as? FirFunctionCall ?: return false
        else -> scope
    }
    return when (initializer.id()) {
        "io.github.composefluent.winrt.runtime.RuntimeScope.Companion.initializeMultithreaded",
        "io.github.composefluent.winrt.runtime.RuntimeScope.Companion.initializeMultiThreaded" -> true
        else -> false
    }
}

context(context: CheckerContext, reporter: DiagnosticReporter)
internal fun checkRange(argument: FirExpression, vararg declarations: FirBasedSymbol<*>?) {
    val session = context.session
    val range = declarations.firstNotNullOfOrNull { it?.getAnnotationWithResolvedArgumentsByClassId(rangeId, session) }
        ?: return
    fun FirExpression.integer(): Long? {
        val value = (this as? FirLiteralExpression ?: evaluateAs<FirLiteralExpression>(session))?.value
        return when (value) {
            is Byte, is Short, is Int, is Long -> (value as Number).toLong()
            else -> null
        }
    }
    val value = argument.integer() ?: return
    val min = range.findArgumentByName(Name.identifier("min"))?.integer() ?: return
    val max = range.findArgumentByName(Name.identifier("max"))?.integer() ?: return
    if (min <= max && value !in min..max) {
        reporter.reportOn(argument.source, WindowsPlatformDiagnostics.WINRT_OUT_OF_RANGE, value.toString(), "$min..$max")
    }
}
