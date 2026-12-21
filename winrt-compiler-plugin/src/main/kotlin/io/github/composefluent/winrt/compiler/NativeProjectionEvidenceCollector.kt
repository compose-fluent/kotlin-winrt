package io.github.composefluent.winrt.compiler

import org.jetbrains.kotlin.ir.IrElement
import org.jetbrains.kotlin.ir.declarations.*
import org.jetbrains.kotlin.ir.expressions.*
import org.jetbrains.kotlin.ir.symbols.UnsafeDuringIrConstructionAPI
import org.jetbrains.kotlin.ir.types.*
import org.jetbrains.kotlin.ir.util.fqNameWhenAvailable
import org.jetbrains.kotlin.ir.util.isNullable

/**
 * Observe the application before lowering adds its own calls. Only a closed
 * identity query can currently omit a factory. Values, callbacks, and unknown
 * code are deliberately more conservative than ordinary member selection.
 */
@OptIn(UnsafeDuringIrConstructionAPI::class)
internal class NativeProjectionEvidenceCollector(entries: List<KotlinWinRTProjectionRegistrarEntry>) {
    private val projections = entries.groupBy { it.kotlinClassName }
    private val literals = sortedSetOf<String>()
    private val values = sortedSetOf<String>()
    private val signatures = sortedSetOf<String>()
    private val boundaries = sortedSetOf<String>()
    private val inspected = mutableSetOf<IrFunction>()

    fun finish(incomplete: Boolean): NativeProjectionEvidence {
        if (incomplete || projections.isEmpty()) boundaries += "incomplete"
        return NativeProjectionEvidence(literals, values, signatures, boundaries)
    }

    fun visit(element: IrElement) {
        when (element) {
            is IrClassReference -> projections[element.classType.classFqName?.asString()]?.forEach {
                literals += it.projectedTypeName
            }
            is IrFunction -> if (element.isExternal) boundaries += "external"
            is IrExpression -> projections[element.type.classFqName?.asString()]?.forEach {
                values += it.projectedTypeName
            }
        }
        val target = element.referencedDeclaration() as? IrFunction ?: return
        val owner = target.parent as? IrClass
        val type = if (owner?.isCompanion == true) owner.parent as? IrClass else owner
        val rows = projections[type?.fqNameWhenAvailable?.asString()]
        if (rows != null) {
            val call = element as? IrMemberAccessExpression<*>
            // The declared parameter tuple disambiguates overloads even when
            // argument values are implicit upcasts. Keep closed type arguments too.
            val signature = buildString {
                append(if (owner?.isCompanion == true) "static." else "")
                append(target.name.asString())
                call?.dispatchReceiver?.let { append('@').append(it.type.key()) }
                if (call != null && call.typeArguments.isNotEmpty()) {
                    append(call.typeArguments.joinToString(",", "<", ">") { it?.key() ?: "*" })
                }
                append(target.parameters.filter { it.kind != IrParameterKind.DispatchReceiver }
                    .joinToString(",", "(", ")") { it.type.key() })
                append("->").append((call?.type ?: target.returnType).key())
            }
            rows.forEach { signatures += it.projectedTypeName + "#" + signature }
        } else if (inspected.add(target)) {
            val name = target.fqNameWhenAvailable?.asString()
            when {
                name == null -> boundaries += "unresolved"
                name.startsWith("kotlin.") && !name.startsWith("kotlin.native.") -> Unit
                name in identityQueries -> Unit
                name.startsWith("$RUNTIME.WinRTTypeId.<get-") -> Unit
                name.startsWith("$RUNTIME.") -> boundaries += "runtime-call"
                else -> boundaries += "external-call"
            }
        }
    }

    private fun IrType.key(): String {
        val simple = this as? IrSimpleType ?: return "?"
        val classifier = simple.classifier.owner
        val base = when (classifier) {
            is IrClass -> classifier.fqNameWhenAvailable?.asString() ?: "?"
            is IrTypeParameter -> "T" + classifier.index
            else -> "?"
        }
        val args = if (simple.arguments.isEmpty()) "" else
            simple.arguments.joinToString(",", "<", ">") { it.typeOrNull?.key() ?: "*" }
        return base + args + if (isNullable()) "?" else ""
    }

    private companion object {
        const val RUNTIME = "io.github.composefluent.winrt.runtime"
        val identityQueries = setOf(
            "$RUNTIME.WinRTTypeRegistry.findByClass",
            "$RUNTIME.WinRTTypeRegistry.findByName",
            "$RUNTIME.WinRTTypeRegistry.findByProjectedName",
            "$RUNTIME.RuntimeScope.Companion.initializeSingleThreaded",
            "$RUNTIME.RuntimeScope.Companion.initializeMultithreaded",
            "$RUNTIME.RuntimeScope.close",
        )
    }
}
