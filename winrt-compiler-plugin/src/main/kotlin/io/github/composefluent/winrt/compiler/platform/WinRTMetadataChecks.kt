package io.github.composefluent.winrt.compiler.platform

import org.jetbrains.kotlin.KtSourceElement
import org.jetbrains.kotlin.descriptors.ClassKind
import org.jetbrains.kotlin.descriptors.Modality
import org.jetbrains.kotlin.fir.references.toResolvedCallableSymbol
import org.jetbrains.kotlin.fir.resolve.toClassLikeSymbol
import org.jetbrains.kotlin.fir.types.resolvedType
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
        checkValue(argument.unwrapArgument(), parameter.symbol)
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
        "io.github.composefluent.winrt.runtime.RuntimeScope.Companion.initializeMultiThreaded",
        "io.github.composefluent.winrt.runtime.RuntimeScope.Companion.multiThreaded" -> true
        else -> false
    }
}

context(context: CheckerContext, reporter: DiagnosticReporter)
internal fun checkValue(argument: FirExpression, vararg declarations: FirBasedSymbol<*>?) {
    val session = context.session
    if (declarations.any { it?.hasAnnotationWithClassId(variantId, session) == true }) {
        checkVariant(argument)
    }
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

private val variantId = runtimeAnnotation("WinRTVariant")
private val marshalingId = runtimeAnnotation("WinRTMarshalingBehavior")
private val projectedIds = listOf("WinRTType", "WinRTGuid", "WinRTMetadataType", "WinRTAuthoredRuntimeClass",
    "WinRTVariant", "WinRTMarshalingBehavior").map(::runtimeAnnotation)

context(context: CheckerContext, reporter: DiagnosticReporter)
private fun checkVariant(argument: FirExpression) {
    val session = context.session
    val type = argument.resolvedType.toClassLikeSymbol(session) as? FirRegularClassSymbol ?: return
    if (type.classKind != ClassKind.CLASS || type.resolvedStatus.modality != Modality.FINAL ||
        type.origin != FirDeclarationOrigin.Source && type.origin != FirDeclarationOrigin.Library) return
    val name = type.classId.asSingleFqName().asString()
    if (name.startsWith("kotlin.") || name.startsWith("java.") || name.startsWith("io.github.composefluent.winrt.runtime.")) return
    val visited = mutableSetOf<FirRegularClassSymbol>()
    fun projected(symbol: FirRegularClassSymbol): Boolean {
        if (!visited.add(symbol)) return false
        if (symbol.name.asString() in setOf("Guid", "WinRTObject", "IInspectable") ||
            projectedIds.any { symbol.hasAnnotationWithClassId(it, session) }) return true
        return symbol.resolvedSuperTypes.any {
            val parent = it.toClassLikeSymbol(session) as? FirRegularClassSymbol
            parent == null || projected(parent)
        }
    }
    if (!projected(type)) reporter.reportOn(argument.source, WindowsPlatformDiagnostics.WINRT_UNSUPPORTED_VARIANT_VALUE, name)
}

context(context: CheckerContext, reporter: DiagnosticReporter)
internal fun checkThreadCrossing(expression: FirPropertyAccessExpression, member: FirVariableSymbol<*>, source: KtSourceElement) {
    val lambda = context.containingDeclarations.lastOrNull { it is FirFunctionSymbol<*> } as? FirAnonymousFunctionSymbol ?: return
    val body = lambda.source ?: return
    if (expression.explicitReceiver != null && expression.explicitReceiver !is FirThisReceiverExpression) return
    val declaration = member.source ?: return
    if (declaration.startOffset >= body.startOffset && declaration.endOffset <= body.endOffset) return
    val session = context.session
    val type = member.resolvedReturnType.toClassLikeSymbol(session) ?: return
    if (type.getAnnotationWithResolvedArgumentsByClassId(marshalingId, session)
            ?.getStringArgument(Name.identifier("behavior")) != "None") return
    val call = context.containingElements.filterIsInstance<FirFunctionCall>().lastOrNull { candidate ->
        candidate.arguments.any {
            val argument = it.unwrapArgument()
            // Java Thread(Runnable) wraps the lambda in a SAM conversion.
            val block = (argument as? FirFunctionTypeConversionExpression)?.expression ?: argument
            (block as? FirAnonymousFunctionExpression)?.anonymousFunction?.symbol === lambda
        }
    } ?: return
    val function = call.calleeReference.toResolvedFunctionSymbol() ?: return
    when (function.callableId.asSingleFqName().asString()) {
        "kotlin.concurrent.thread" -> Unit
        "kotlinx.coroutines.launch", "kotlinx.coroutines.withContext" -> {
            val dispatcher = call.resolvedArgumentMapping?.entries?.firstOrNull { it.value.name.asString() == "context" }
                ?.key?.unwrapArgument() as? FirPropertyAccessExpression ?: return
            val id = dispatcher.calleeReference.toResolvedCallableSymbol()?.callableId ?: return
            if (id.classId?.asSingleFqName()?.asString() != "kotlinx.coroutines.Dispatchers" ||
                id.callableName.asString() !in setOf("Default", "IO")) return
        }
        else -> if (function !is FirConstructorSymbol ||
            function.callableId.classId?.asSingleFqName()?.asString() != "java.lang.Thread") return
    }
    reporter.reportOn(source, WindowsPlatformDiagnostics.WINRT_NON_MARSHALABLE_THREAD_CROSSING, member.name.asString())
}
