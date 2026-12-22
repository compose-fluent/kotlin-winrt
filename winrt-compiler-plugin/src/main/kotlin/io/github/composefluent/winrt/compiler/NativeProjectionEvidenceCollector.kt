package io.github.composefluent.winrt.compiler

import org.jetbrains.kotlin.descriptors.ClassKind
import org.jetbrains.kotlin.descriptors.DescriptorVisibilities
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
internal class NativeProjectionEvidenceCollector(
    private val projections: Map<String, List<KotlinWinRTProjectionRegistrarEntry>>,
    files: List<IrFile>,
) {
    // These two rules must agree. Code in a deferred file contributes no eager
    // effects, and a reference to it from ANY other file crosses an open boundary.
    // Ordinary discovery (including v4 member and name demand) still visits it.
    private val localFiles = files.filterNotTo(hashSetOf()) { file ->
        file.hasWinRTFileMarker(NativeProjectionEvidence.LAZY_OBJECT_MARKER) &&
            file.annotations.size == 1 &&
            (file.declarations.singleOrNull() as? IrClass)?.let { owner ->
                owner.kind == ClassKind.OBJECT && owner.annotations.isEmpty() &&
                    owner.superTypes.all { it.isAny() }
            } == true
    }

    fun inspects(file: IrFile) = file in localFiles

    private val classes = mutableMapOf<IrClass, List<KotlinWinRTProjectionRegistrarEntry>>()
    private val literals = sortedSetOf<String>()
    private val values = sortedSetOf<String>()
    private val signatures = sortedSetOf<String>()
    private val boundaries = sortedSetOf<String>()
    private val inspected = mutableSetOf<IrFunction>()

    private fun rows(owner: IrClass?): List<KotlinWinRTProjectionRegistrarEntry> =
        if (owner == null) emptyList() else classes.getOrPut(owner) {
            projections[owner.fqNameWhenAvailable?.asString()].orEmpty()
        }

    // An object or field can initialize foreign code without an IrCall at the use
    // site. Only declarations in the same fully inspected module are local.
    private fun IrDeclaration.isLocal(): Boolean {
        var container = parent
        while (container is IrDeclaration) container = container.parent
        return container is IrFile && container in localFiles
    }

    fun finish(incomplete: Boolean): NativeProjectionEvidence {
        if (incomplete || projections.isEmpty()) boundaries += "incomplete"
        return NativeProjectionEvidence(literals, values, signatures, boundaries)
    }

    fun visit(element: IrElement) {
        when (element) {
            is IrClassReference -> rows(element.classType.classOrNull?.owner).forEach {
                literals += it.projectedTypeName
            }
            is IrFunction -> if (element.isExternal) boundaries += "external"
            is IrExpression -> rows(element.type.classOrNull?.owner).forEach {
                values += it.projectedTypeName
            }
        }
        when (element) {
            is IrGetObjectValue -> {
                val owner = element.symbol.owner
                val name = owner.fqNameWhenAvailable?.asString()
                if (name !in identityObjects && name?.startsWith("kotlin.") != true && !owner.isLocal()) {
                    boundaries += "external-object"
                }
            }
            is IrGetEnumValue -> if (!element.symbol.owner.isLocal()) boundaries += "external-enum"
            is IrFieldAccessExpression -> if (!element.symbol.owner.isLocal()) boundaries += "external-field"
        }
        val target = element.referencedDeclaration()
        if (target is IrProperty && !target.isLocal()) boundaries += "external-property"
        if (target !is IrFunction) return
        val owner = target.parent as? IrClass
        val type = if (owner?.isCompanion == true) owner.parent as? IrClass else owner
        val rows = rows(type)
        if (rows.isNotEmpty()) {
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
                // Neither top-level nor private helpers can be overridden. Their
                // bodies (including an empty registrar) are inspected in full.
                (target.parent is IrFile || target.visibility == DescriptorVisibilities.PRIVATE) &&
                    target.isLocal() && target.body != null && !target.isExternal -> Unit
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
        val identityObjects = setOf("$RUNTIME.WinRTTypeRegistry", "$RUNTIME.RuntimeScope.Companion")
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
