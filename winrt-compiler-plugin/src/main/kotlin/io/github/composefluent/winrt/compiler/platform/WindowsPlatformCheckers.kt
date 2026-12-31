package io.github.composefluent.winrt.compiler.platform

import org.jetbrains.kotlin.KtFakeSourceElementKind
import org.jetbrains.kotlin.KtRealSourceElementKind
import org.jetbrains.kotlin.KtSourceElement
import org.jetbrains.kotlin.diagnostics.DiagnosticReporter
import org.jetbrains.kotlin.diagnostics.reportOn
import org.jetbrains.kotlin.fir.FirSession
import org.jetbrains.kotlin.fir.analysis.checkers.MppCheckerKind
import org.jetbrains.kotlin.fir.analysis.checkers.context.CheckerContext
import org.jetbrains.kotlin.fir.analysis.checkers.expression.ExpressionCheckers
import org.jetbrains.kotlin.fir.analysis.checkers.expression.FirGetClassCallChecker
import org.jetbrains.kotlin.fir.analysis.checkers.expression.FirQualifiedAccessExpressionChecker
import org.jetbrains.kotlin.fir.analysis.checkers.type.FirResolvedTypeRefChecker
import org.jetbrains.kotlin.fir.analysis.checkers.type.TypeCheckers
import org.jetbrains.kotlin.fir.analysis.extensions.FirAdditionalCheckersExtension
import org.jetbrains.kotlin.fir.declarations.getAnnotationWithResolvedArgumentsByClassId
import org.jetbrains.kotlin.fir.declarations.getStringArgument
import org.jetbrains.kotlin.fir.declarations.getTargetType
import org.jetbrains.kotlin.fir.declarations.utils.isCompanion
import org.jetbrains.kotlin.fir.expressions.*
import org.jetbrains.kotlin.fir.references.toResolvedCallableSymbol
import org.jetbrains.kotlin.fir.resolve.getContainingClassSymbol
import org.jetbrains.kotlin.fir.resolve.toClassLikeSymbol
import org.jetbrains.kotlin.fir.symbols.FirBasedSymbol
import org.jetbrains.kotlin.fir.symbols.impl.*
import org.jetbrains.kotlin.fir.types.FirResolvedTypeRef
import org.jetbrains.kotlin.name.ClassId
import org.jetbrains.kotlin.name.FqName
import org.jetbrains.kotlin.name.Name

internal fun runtimeAnnotation(name: String) = ClassId.topLevel(FqName("io.github.composefluent.winrt.runtime.$name"))
private val platformId = runtimeAnnotation("WinRTSupportedOSPlatform")
internal val metadataId = runtimeAnnotation("WinRTMetadataType")

internal fun generated(context: CheckerContext) = "KOTLIN_WINRT_GENERATED" in context.suppressedDiagnostics

private fun FirBasedSymbol<*>.platform(session: FirSession): WindowsVersion? =
    getAnnotationWithResolvedArgumentsByClassId(platformId, session)
        ?.getStringArgument(Name.identifier("value"))?.let(WindowsVersion::parse)

internal fun FirClassLikeSymbol<*>.metadataName(session: FirSession) =
    getAnnotationWithResolvedArgumentsByClassId(metadataId, session)
        ?.getStringArgument(Name.identifier("name")) ?: classId.asSingleFqName().asString()

internal fun FirClassLikeSymbol<*>.projectedOwner(): FirClassLikeSymbol<*> =
    if (isCompanion) getContainingClassSymbol() ?: this else this

internal class WindowsPlatformCheckers(session: FirSession, private val minimum: WindowsVersion?, private val uwp: Boolean) :
    FirAdditionalCheckersExtension(session) {
    override val expressionCheckers = object : ExpressionCheckers() {
        // A single dispatch point for calls, reads, writes, enum entries and callable references.
        override val qualifiedAccessExpressionCheckers = setOf(object : FirQualifiedAccessExpressionChecker(MppCheckerKind.Common) {
            context(context: CheckerContext, reporter: DiagnosticReporter)
            override fun check(expression: FirQualifiedAccessExpression) {
                if (expression !is FirFunctionCall && expression !is FirPropertyAccessExpression &&
                    expression !is FirCallableReferenceAccess) return
                val source = expression.calleeReference.source ?: return
                if (source.kind != KtRealSourceElementKind &&
                    source.kind != KtFakeSourceElementKind.ReferenceInAtomicQualifiedAccess) return
                if (generated(context)) return
                val member = expression.calleeReference.toResolvedCallableSymbol() ?: return
                if (expression is FirPropertyAccessExpression && member is FirVariableSymbol<*>) {
                    checkThreadCrossing(expression, member, source)
                }
                if (member is FirValueParameterSymbol) return
                val owner = member.getContainingClassSymbol()
                val accessor = if (member is FirPropertySymbol) {
                    val write = context.containingElements.any { it is FirVariableAssignment && it.lValue === expression }
                    if (write) member.setterSymbol else member.getterSymbol
                } else null
                if (expression is FirFunctionCall) {
                    checkArguments(expression, member, owner, source)
                } else if (member is FirPropertySymbol && accessor != null && accessor == member.setterSymbol) {
                    val assignment = context.containingElements.filterIsInstance<FirVariableAssignment>()
                        .firstOrNull { it.lValue === expression } ?: return
                    checkValue(assignment.rValue, member, accessor, accessor.valueParameterSymbols.firstOrNull())
                }
                checkUse(source, owner, member, accessor)
            }
        })

        override val getClassCallCheckers = setOf(object : FirGetClassCallChecker(MppCheckerKind.Common) {
            context(context: CheckerContext, reporter: DiagnosticReporter)
            override fun check(expression: FirGetClassCall) {
                val qualifier = expression.argument as? FirResolvedQualifier ?: return
                val source = qualifier.source ?: return
                if (source.kind != KtRealSourceElementKind || generated(context)) return
                checkUse(source, expression.getTargetType()?.toClassLikeSymbol(session) ?: return)
            }
        })
    }

    override val typeCheckers = object : TypeCheckers() {
        override val resolvedTypeRefCheckers = setOf(object : FirResolvedTypeRefChecker(MppCheckerKind.Common) {
            context(context: CheckerContext, reporter: DiagnosticReporter)
            override fun check(typeRef: FirResolvedTypeRef) {
                // Inferred expression types and synthetic constructor return types have no written type.
                val source = typeRef.source ?: return
                if (source.kind != KtRealSourceElementKind || generated(context)) return
                val type = typeRef.coneType.toClassLikeSymbol(session) ?: return
                checkUse(source, type)
            }
        })
    }

    context(context: CheckerContext, reporter: DiagnosticReporter)
    private fun checkUse(
        source: KtSourceElement,
        owner: FirClassLikeSymbol<*>?,
        member: FirCallableSymbol<*>? = null,
        accessor: FirPropertyAccessorSymbol? = null,
    ) {
        val type = owner?.projectedOwner()
        val outer = type?.takeUnless { it === owner }
        checkMetadata(source, type, member, accessor, uwp)
        val minimum = minimum ?: return
        // Most Kotlin uses have no platform annotation. Only gather contract information for a potential warning.
        val required = maxOf(
            member?.platform(session) ?: minimum, accessor?.platform(session) ?: minimum,
            owner?.platform(session) ?: minimum, outer?.platform(session) ?: minimum,
        )
        if (required <= minimum) return
        if (context.containingDeclarations.any { (it.platform(session) ?: minimum) >= required } ||
            (context.containingFileSymbol?.platform(session) ?: minimum) >= required) return

        val typeName = type?.metadataName(session)
        val guard = typeName?.let { ApiInformationGuard(it, member, listOfNotNull(member, owner, outer), required, session) }
        if (guard?.covers(context) == true) return
        val displayName = when {
            member == null || member is FirConstructorSymbol -> typeName ?: return
            typeName != null -> "$typeName.${member.name.asString()}"
            else -> member.callableId?.asSingleFqName()?.asString() ?: member.name.asString()
        }
        reporter.reportOn(source, WindowsPlatformDiagnostics.WINRT_API_REQUIRES_HIGHER_WINDOWS_VERSION,
            displayName, required.toString(), minimum.toString(), guard?.suggestion().orEmpty())
    }
}
