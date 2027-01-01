package io.github.composefluent.winrt.compiler.xaml

import org.jetbrains.kotlin.descriptors.ClassKind
import org.jetbrains.kotlin.ir.expressions.IrGetEnumValue
import org.jetbrains.kotlin.ir.util.getAnnotation
import org.jetbrains.kotlin.name.FqName
import org.jetbrains.kotlin.ir.declarations.IrParameterKind
import org.jetbrains.kotlin.ir.declarations.IrSimpleFunction
import org.jetbrains.kotlin.ir.symbols.UnsafeDuringIrConstructionAPI
import org.jetbrains.kotlin.ir.types.*
import org.jetbrains.kotlin.ir.util.functions

/** Check the projected delegate, including Kotlin nullability, before exporting CLR-only symbols. */
@OptIn(UnsafeDuringIrConstructionAPI::class)
internal fun xamlEventHandlerMatches(handler: IrSimpleFunction, delegateType: IrType): Boolean {
    val delegateClass = delegateType.classOrNull?.owner ?: return false
    val invoke = delegateClass.functions.singleOrNull { it.name.asString() == "invoke" } ?: return false
    val parameters = handler.parameters.filter { it.kind == IrParameterKind.Regular }
    val delegateParameters = invoke.parameters.filter { it.kind == IrParameterKind.Regular }
    // C# method-group conversion accepts a base argument type but cannot narrow nullability.
    return handler.typeParameters.isEmpty() && handler.dispatchReceiverParameter != null &&
        handler.parameters.none { it.kind == IrParameterKind.ExtensionReceiver || it.kind == IrParameterKind.Context } &&
        handler.returnType == invoke.returnType && parameters.size == delegateParameters.size &&
        parameters.zip(delegateParameters).all { (destination, source) ->
            // Substitute T before inspecting nullability: T's nullable upper bound
            // does not make EventHandler<Color>'s Color argument nullable.
            val sourceType = xamlIrMemberType(delegateType, delegateClass, source.type)
            destination.varargElementType == null &&
                (!sourceType.isNullable() || destination.type.isNullable()) &&
                if (sourceType.isXamlEventValueType()) sourceType == destination.type
                else destination.type.classOrNull?.let { sourceType.isSubtypeOfClass(it) } == true
        }
}

private val metadataType = FqName("io.github.composefluent.winrt.runtime.WinRTMetadataType")

@OptIn(UnsafeDuringIrConstructionAPI::class)
private fun IrType.isXamlEventValueType(): Boolean {
    if (makeNotNull().isPrimitiveType()) return true
    val owner = classOrNull?.owner ?: return false
    if (owner.isValue || owner.kind == ClassKind.ENUM_CLASS) return true
    val kind = owner.getAnnotation(metadataType)?.arguments?.getOrNull(1) as? IrGetEnumValue
    return when (kind?.symbol?.owner?.name?.asString()) {
        "Struct", "Enum" -> true
        else -> false
    }
}
