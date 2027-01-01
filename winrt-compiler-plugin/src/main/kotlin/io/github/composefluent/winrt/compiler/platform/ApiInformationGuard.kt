package io.github.composefluent.winrt.compiler.platform

import io.github.composefluent.winrt.metadata.getContractPlatform
import org.jetbrains.kotlin.KtNodeTypes
import org.jetbrains.kotlin.contracts.description.LogicOperationKind
import org.jetbrains.kotlin.fir.FirSession
import org.jetbrains.kotlin.fir.analysis.checkers.context.CheckerContext
import org.jetbrains.kotlin.fir.declarations.evaluateAs
import org.jetbrains.kotlin.fir.declarations.findArgumentByName
import org.jetbrains.kotlin.fir.declarations.getAnnotationsByClassId
import org.jetbrains.kotlin.fir.declarations.getStringArgument
import org.jetbrains.kotlin.fir.declarations.hasAnnotationWithClassId
import org.jetbrains.kotlin.fir.expressions.*
import org.jetbrains.kotlin.fir.references.toResolvedFunctionSymbol
import org.jetbrains.kotlin.fir.resolve.getContainingClassSymbol
import org.jetbrains.kotlin.fir.symbols.FirBasedSymbol
import org.jetbrains.kotlin.fir.symbols.impl.*
import org.jetbrains.kotlin.fir.types.classId
import org.jetbrains.kotlin.name.ClassId
import org.jetbrains.kotlin.name.FqName
import org.jetbrains.kotlin.name.Name

internal val contractId = runtimeAnnotation("WinRTContractVersion")
private val enumConstantId = runtimeAnnotation("WinRTEnumConstant")
private const val API_INFORMATION = "Windows.Foundation.Metadata.ApiInformation"
private val eventId = runtimeAnnotation("WinRTEvent")
private val tokenId = ClassId.topLevel(FqName("windows.foundation.EventRegistrationToken"))

/** Prove availability only on paths where a matching probe must have succeeded. */
internal class ApiInformationGuard(
    private val typeName: String,
    private val member: FirCallableSymbol<*>?,
    private val symbols: List<FirBasedSymbol<*>>,
    private val required: WindowsVersion,
    private val session: FirSession,
) {
    fun covers(context: CheckerContext): Boolean {
        val path = context.containingElements
        for (element in path) {
            when (element) {
                is FirWhenBranch -> if (element.result in path && proves(element.condition, true)) return true
                is FirBooleanOperatorExpression -> if (element.rightOperand in path &&
                    proves(element.leftOperand, element.kind == LogicOperationKind.AND)) return true
                is FirBlock -> {
                    for (statement in element.statements) {
                        if (statement in path) break
                        if (statement !is FirWhenExpression || statement.source?.elementType != KtNodeTypes.IF) continue
                        val branch = statement.branches.firstOrNull() ?: continue
                        val exit = branch.result.statements.lastOrNull()
                        if ((exit is FirReturnExpression || exit is FirThrowExpression) &&
                            proves(branch.condition, false)) return true
                    }
                }
            }
        }
        return false
    }

    private fun proves(expression: FirExpression, truth: Boolean): Boolean {
        if (expression is FirBooleanOperatorExpression) {
            // A true conjunction or a false disjunction determines both operands.
            if ((expression.kind == LogicOperationKind.AND) != truth) return false
            return proves(expression.leftOperand, truth) || proves(expression.rightOperand, truth)
        }
        val call = expression as? FirFunctionCall ?: return false
        val function = call.calleeReference.toResolvedFunctionSymbol() ?: return false
        if (function.callableId.asSingleFqName().asString() == "kotlin.Boolean.not") {
            return proves(call.explicitReceiver ?: return false, !truth)
        }
        if (!truth) return false
        val owner = function.getContainingClassSymbol()?.projectedOwner() ?: return false
        val name = owner.metadataName(session)
        if (!name.equals(API_INFORMATION, true) &&
            name != "io.github.composefluent.winrt.windows.foundation.metadata.ApiInformation") return false

        // Read named arguments in parameter order, including compile-time constants.
        val mapping = call.resolvedArgumentMapping ?: return false
        val arguments = mapping.entries.sortedBy { function.valueParameterSymbols.indexOf(it.value.symbol) }
        fun argument(index: Int) = arguments.getOrNull(index)?.key?.unwrapArgument()?.constant()
        val target = argument(0) as? String ?: return false
        val method = function.name.asString()
        if (method == "isApiContractPresent") {
            val major = argument(1).number() ?: return false
            val minor = if (arguments.size == 2) 0 else argument(2).number() ?: return false
            if (major !in 0..65535 || minor !in 0..65535) return false
            return contractCovers(target, major, minor)
        }
        if (!target.equals(typeName, ignoreCase = true)) return false
        if (method == "isTypePresent") return true
        val expected = argument(1) as? String ?: return false
        val actual = member?.name?.asString() ?: return false
        val sameName = actual.equals(expected, ignoreCase = true)
        return when (method) {
            "isMethodPresent" -> member is FirNamedFunctionSymbol && sameName &&
                (arguments.size == 2 || argument(2).number() == member.valueParameterSymbols.size)
            "isPropertyPresent", "isReadOnlyPropertyPresent", "isWriteablePropertyPresent" ->
                member is FirPropertySymbol && sameName
            // Projected WinMD enums are value classes with named constants on the companion.
            "isEnumNamedValuePresent" -> sameName && (member is FirEnumEntrySymbol ||
                (member is FirPropertySymbol && member.getterSymbol?.hasAnnotationWithClassId(enumConstantId, session) == true))
            "isEventPresent" -> sameName || (member is FirNamedFunctionSymbol &&
                (actual.equals("add$expected", true) || actual.equals("remove$expected", true)))
            else -> false
        }
    }

    // Keep probe selection and recognition together. The IDE quotes the names and
    // renders unsigned literals, without needing to resolve the API a second time.
    fun suggestion(): List<String> {
        val contracts = contracts()
        val contract = contracts.firstOrNull()?.first
        if (contract != null) {
            val version = contracts.filter { it.first == contract }.maxOf { it.second }
            val minor = version and 0xffff
            return listOfNotNull("isApiContractPresent", contract, (version shr 16).toString(),
                minor.takeIf { it != 0L }?.toString())
        }
        if (member == null || member is FirConstructorSymbol) return listOf("isTypePresent", typeName)
        val name = member.name.asString().replaceFirstChar(Char::uppercaseChar)
        return when {
            member is FirEnumEntrySymbol || member is FirPropertySymbol &&
                member.getterSymbol?.hasAnnotationWithClassId(enumConstantId, session) == true ->
                listOf("isEnumNamedValuePresent", typeName, name)
            member is FirPropertySymbol && member.resolvedReturnType.classId == eventId ->
                listOf("isEventPresent", typeName, name)
            member is FirPropertySymbol -> listOf("isPropertyPresent", typeName, name)
            member is FirNamedFunctionSymbol && name.startsWith("Add") && member.resolvedReturnType.classId == tokenId ->
                listOf("isEventPresent", typeName, name.removePrefix("Add"))
            member is FirNamedFunctionSymbol && name.startsWith("Remove") &&
                member.valueParameterSymbols.singleOrNull()?.resolvedReturnType?.classId == tokenId ->
                listOf("isEventPresent", typeName, name.removePrefix("Remove"))
            member is FirNamedFunctionSymbol -> listOf("isMethodPresent", typeName, name)
            else -> listOf("isTypePresent", typeName)
        }
    }

    private fun contracts() = symbols.flatMap { symbol ->
        symbol.resolvedAnnotationsWithArguments.getAnnotationsByClassId(contractId, session).mapNotNull {
            val name = it.getStringArgument(Name.identifier("contract")) ?: return@mapNotNull null
            val version = (it.findArgumentByName(Name.identifier("version"))?.constant() as? Number)?.toLong()
                ?: return@mapNotNull null
            name to version
        }
    }

    private fun contractCovers(contract: String, major: Int, minor: Int): Boolean {
        val version = (major.toLong() shl 16) or minor.toLong()
        val annotated = contracts().filter { it.first == contract }.maxOfOrNull { it.second }
        if (annotated != null && version >= annotated) return true
        val platform = getContractPlatform(contract, major)?.let(WindowsVersion::parse) ?: return false
        return platform >= required
    }

    // Keep the literal representation of UInt/UShort arguments. The evaluator may
    // otherwise turn these into inline-class constructor calls.
    private fun FirExpression.constant(): Any? =
        (this as? FirLiteralExpression ?: evaluateAs<FirLiteralExpression>(session))?.value

    private fun Any?.number(): Int? = (this as? Number)?.toLong()?.takeIf { it in 0..Int.MAX_VALUE }?.toInt()
}
