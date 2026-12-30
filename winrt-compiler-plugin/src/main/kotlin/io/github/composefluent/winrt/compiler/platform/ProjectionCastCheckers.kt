package io.github.composefluent.winrt.compiler.platform

import org.jetbrains.kotlin.KtRealSourceElementKind
import org.jetbrains.kotlin.descriptors.ClassKind
import org.jetbrains.kotlin.diagnostics.DiagnosticReporter
import org.jetbrains.kotlin.diagnostics.reportOn
import org.jetbrains.kotlin.fir.FirSession
import org.jetbrains.kotlin.fir.analysis.checkers.MppCheckerKind
import org.jetbrains.kotlin.fir.analysis.checkers.context.CheckerContext
import org.jetbrains.kotlin.fir.analysis.checkers.expression.ExpressionCheckers
import org.jetbrains.kotlin.fir.analysis.checkers.expression.FirTypeOperatorCallChecker
import org.jetbrains.kotlin.fir.analysis.extensions.FirAdditionalCheckersExtension
import org.jetbrains.kotlin.fir.declarations.extractEnumValueArgumentInfo
import org.jetbrains.kotlin.fir.declarations.findArgumentByName
import org.jetbrains.kotlin.fir.declarations.getAnnotationWithResolvedArgumentsByClassId
import org.jetbrains.kotlin.fir.declarations.hasAnnotationWithClassId
import org.jetbrains.kotlin.fir.declarations.utils.isInlineOrValue
import org.jetbrains.kotlin.fir.expressions.FirOperation
import org.jetbrains.kotlin.fir.expressions.FirTypeOperatorCall
import org.jetbrains.kotlin.fir.resolve.fullyExpandedType
import org.jetbrains.kotlin.fir.resolve.toRegularClassSymbol
import org.jetbrains.kotlin.fir.symbols.impl.FirRegularClassSymbol
import org.jetbrains.kotlin.fir.types.*
import org.jetbrains.kotlin.name.Name

private val projectedInterface = runtimeAnnotation("WinRTProjectedInterface")
private val projectedClass = runtimeAnnotation("ProjectedRuntimeClass")

/** Kotlin checks wrapper identity. A downcast across projections needs QueryInterface. */
internal class ProjectionCastCheckers(session: FirSession) : FirAdditionalCheckersExtension(session) {
    override val expressionCheckers = object : ExpressionCheckers() {
        override val typeOperatorCallCheckers = setOf(object : FirTypeOperatorCallChecker(MppCheckerKind.Common) {
            context(context: CheckerContext, reporter: DiagnosticReporter)
            override fun check(expression: FirTypeOperatorCall) {
                val source = expression.source ?: return
                if (source.kind != KtRealSourceElementKind || generated(context)) return
                // XAMLC output and Gradle-generated source copies don't necessarily
                // carry the projection generator's file suppression marker.
                val path = context.containingFileSymbol?.sourceFile?.path?.replace('\\', '/')
                if (path != null && ("/build/generated/" in path || "/generated/kotlin-winrt/" in path)) return
                when (expression.operation) {
                    FirOperation.AS, FirOperation.SAFE_AS, FirOperation.IS, FirOperation.NOT_IS -> Unit
                    else -> return
                }
                val target = expression.conversionTypeRef.coneType.fullyExpandedType()
                val symbol = target.toRegularClassSymbol(session) ?: return
                if (!symbol.isProjection()) return
                val receiver = expression.argumentList.arguments.singleOrNull()?.resolvedType ?: return
                // A null check alone never requires a different COM interface.
                if (receiver.isSubtypeOf(target.withNullability(true, session.typeContext), session)) return
                reporter.reportOn(source, WindowsPlatformDiagnostics.WINRT_UNSAFE_PROJECTION_CAST,
                    symbol.metadataName(session), expression.operation.operator,
                    !receiver.isSubtypeOf(session.builtinTypes.anyType.coneType, session))
            }
        })
    }

    private fun FirRegularClassSymbol.isProjection(): Boolean {
        if (classKind != ClassKind.CLASS && classKind != ClassKind.INTERFACE || isInlineOrValue) return false
        val metadata = getAnnotationWithResolvedArgumentsByClassId(metadataId, session)
        if (metadata != null) {
            val kind = metadata.findArgumentByName(Name.identifier("kind"))
                ?.extractEnumValueArgumentInfo()?.enumEntryName?.asString()
            return kind == "RuntimeClass" || kind == "Interface"
        }
        return hasAnnotationWithClassId(projectedInterface, session) || hasAnnotationWithClassId(projectedClass, session)
    }
}
