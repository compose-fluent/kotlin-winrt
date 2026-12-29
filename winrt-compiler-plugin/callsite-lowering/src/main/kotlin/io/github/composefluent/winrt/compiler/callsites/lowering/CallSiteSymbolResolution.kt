@file:OptIn(org.jetbrains.kotlin.ir.symbols.UnsafeDuringIrConstructionAPI::class)
@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")

package io.github.composefluent.winrt.compiler.callsites.lowering

import io.github.composefluent.winrt.compiler.callsites.lowering.RecipeSymbolNames.KOTLIN_CHAR_FQ_NAME
import io.github.composefluent.winrt.compiler.callsites.lowering.RecipeSymbolNames.KOTLIN_DOUBLE_FQ_NAME
import io.github.composefluent.winrt.compiler.callsites.lowering.RecipeSymbolNames.KOTLIN_FLOAT_FQ_NAME
import io.github.composefluent.winrt.compiler.callsites.lowering.RecipeSymbolNames.KOTLIN_ULONG_FQ_NAME
import io.github.composefluent.winrt.compiler.callsites.lowering.RecipeSymbolNames.KOTLIN_LONG_FQ_NAME
import io.github.composefluent.winrt.compiler.callsites.lowering.RecipeSymbolNames.KOTLIN_UINT_FQ_NAME
import io.github.composefluent.winrt.compiler.callsites.lowering.RecipeSymbolNames.KOTLIN_INT_FQ_NAME
import io.github.composefluent.winrt.compiler.callsites.lowering.RecipeSymbolNames.KOTLIN_USHORT_FQ_NAME
import io.github.composefluent.winrt.compiler.callsites.lowering.RecipeSymbolNames.KOTLIN_SHORT_FQ_NAME
import io.github.composefluent.winrt.compiler.callsites.lowering.RecipeSymbolNames.KOTLIN_UBYTE_FQ_NAME
import io.github.composefluent.winrt.compiler.callsites.lowering.RecipeSymbolNames.KOTLIN_BYTE_FQ_NAME
import io.github.composefluent.winrt.compiler.callsites.lowering.RecipeSymbolNames.WINRT_RAW_COM_PTR_FQ_NAME
import org.jetbrains.kotlin.backend.common.extensions.IrPluginContext
import org.jetbrains.kotlin.backend.common.lower.DeclarationIrBuilder
import org.jetbrains.kotlin.ir.builders.irByte
import org.jetbrains.kotlin.ir.builders.irCall
import org.jetbrains.kotlin.ir.builders.irGetObject
import org.jetbrains.kotlin.ir.builders.irIfThenElse
import org.jetbrains.kotlin.ir.builders.irNotEquals
import org.jetbrains.kotlin.ir.declarations.IrClass
import org.jetbrains.kotlin.ir.declarations.IrConstructor
import org.jetbrains.kotlin.ir.declarations.IrFile
import org.jetbrains.kotlin.ir.declarations.IrFunction
import org.jetbrains.kotlin.ir.declarations.IrParameterKind
import org.jetbrains.kotlin.ir.declarations.IrProperty
import org.jetbrains.kotlin.ir.declarations.IrSimpleFunction
import org.jetbrains.kotlin.ir.declarations.IrValueParameter
import org.jetbrains.kotlin.ir.expressions.IrExpression
import org.jetbrains.kotlin.ir.expressions.impl.IrConstImpl
import org.jetbrains.kotlin.ir.symbols.IrClassSymbol
import org.jetbrains.kotlin.ir.symbols.IrConstructorSymbol
import org.jetbrains.kotlin.ir.symbols.IrSimpleFunctionSymbol
import org.jetbrains.kotlin.ir.types.IrType
import org.jetbrains.kotlin.ir.types.IrTypeSystemContextImpl
import org.jetbrains.kotlin.ir.types.isSubtypeOf
import org.jetbrains.kotlin.ir.types.classFqName
import org.jetbrains.kotlin.ir.types.classOrNull
import org.jetbrains.kotlin.ir.util.classId
import org.jetbrains.kotlin.name.CallableId
import org.jetbrains.kotlin.name.ClassId
import org.jetbrains.kotlin.name.FqName
import org.jetbrains.kotlin.name.Name

internal class PrimitiveCallSiteSymbols private constructor(
    private val ubyteConstructor: IrConstructorSymbol,
    private val ushortConstructor: IrConstructorSymbol,
    private val uintConstructor: IrConstructorSymbol,
    private val ulongConstructor: IrConstructorSymbol,
    private val ubyteToByte: IrSimpleFunctionSymbol,
    private val ushortToShort: IrSimpleFunctionSymbol,
    private val uintToInt: IrSimpleFunctionSymbol,
    private val ulongToLong: IrSimpleFunctionSymbol,
    val intToByte: IrSimpleFunctionSymbol,
    val intToShort: IrSimpleFunctionSymbol,
    val intToLong: IrSimpleFunctionSymbol,
    val longTimes: IrSimpleFunctionSymbol,
    private val shortToInt: IrSimpleFunctionSymbol,
    private val intToChar: IrSimpleFunctionSymbol,
    private val charToInt: IrSimpleFunctionSymbol,
) {
    fun toAbi(
        builder: DeclarationIrBuilder,
        recipe: WinRTProjectionCallSiteRecipe,
        value: IrExpression,
    ): IrExpression? =
        when (recipe.valueTransform) {
            WinRTProjectionCallSiteValueTransform.IDENTITY -> value
            WinRTProjectionCallSiteValueTransform.BOOLEAN -> builder.irIfThenElse(
                type = value.type.classOrNull?.owner?.parent.let { value.type }.let { builder.context.irBuiltIns.byteType },
                condition = value,
                thenPart = builder.irByte(1),
                elsePart = builder.irByte(0),
            )
            WinRTProjectionCallSiteValueTransform.UNSIGNED -> unsignedToAbi(builder, value)
            WinRTProjectionCallSiteValueTransform.CHAR16 -> {
                val code = builder.irCall(charToInt).apply { arguments[0] = value }
                builder.irCall(intToShort).apply { arguments[0] = code }
            }
        }

    fun fromAbi(
        builder: DeclarationIrBuilder,
        recipe: WinRTProjectionCallSiteRecipe,
        returnType: IrType,
        value: IrExpression,
    ): IrExpression? =
        when (recipe.valueTransform) {
            WinRTProjectionCallSiteValueTransform.IDENTITY -> value
            WinRTProjectionCallSiteValueTransform.BOOLEAN -> builder.irNotEquals(value, builder.irByte(0))
            WinRTProjectionCallSiteValueTransform.UNSIGNED -> when (returnType.classFqName) {
                KOTLIN_UBYTE_FQ_NAME -> builder.irCall(ubyteConstructor).apply { arguments[0] = value }
                KOTLIN_USHORT_FQ_NAME -> builder.irCall(ushortConstructor).apply { arguments[0] = value }
                KOTLIN_UINT_FQ_NAME -> builder.irCall(uintConstructor).apply { arguments[0] = value }
                KOTLIN_ULONG_FQ_NAME -> builder.irCall(ulongConstructor).apply { arguments[0] = value }
                else -> null
            }
            WinRTProjectionCallSiteValueTransform.CHAR16 -> {
                val intValue = builder.irCall(shortToInt).apply { arguments[0] = value }
                builder.irCall(intToChar).apply { arguments[0] = intValue }
            }
        }

    fun normalizeCarrier(
        builder: DeclarationIrBuilder,
        carrier: WinRTProjectionCallSiteAbiCarrier,
        value: IrExpression,
    ): IrExpression? {
        val expected = when (carrier) {
            WinRTProjectionCallSiteAbiCarrier.INT8 -> KOTLIN_BYTE_FQ_NAME
            WinRTProjectionCallSiteAbiCarrier.INT16 -> KOTLIN_SHORT_FQ_NAME
            WinRTProjectionCallSiteAbiCarrier.INT32 -> KOTLIN_INT_FQ_NAME
            WinRTProjectionCallSiteAbiCarrier.INT64 -> KOTLIN_LONG_FQ_NAME
            WinRTProjectionCallSiteAbiCarrier.FLOAT32 -> KOTLIN_FLOAT_FQ_NAME
            WinRTProjectionCallSiteAbiCarrier.FLOAT64 -> KOTLIN_DOUBLE_FQ_NAME
            WinRTProjectionCallSiteAbiCarrier.ADDRESS -> return null
        }
        if (value.type.classFqName == expected) return value
        return unsignedToAbi(builder, value)
    }

    private fun unsignedToAbi(builder: DeclarationIrBuilder, value: IrExpression): IrExpression? =
        when (value.type.classFqName) {
            KOTLIN_UBYTE_FQ_NAME -> builder.irCall(ubyteToByte).apply { arguments[0] = value }
            KOTLIN_USHORT_FQ_NAME -> builder.irCall(ushortToShort).apply { arguments[0] = value }
            KOTLIN_UINT_FQ_NAME -> builder.irCall(uintToInt).apply { arguments[0] = value }
            KOTLIN_ULONG_FQ_NAME -> builder.irCall(ulongToLong).apply { arguments[0] = value }
            else -> null
        }

    fun zeroFloat(builder: DeclarationIrBuilder): IrExpression =
        IrConstImpl.float(builder.startOffset, builder.endOffset, builder.context.irBuiltIns.floatType, 0.0f)

    fun zeroDouble(builder: DeclarationIrBuilder): IrExpression =
        IrConstImpl.double(builder.startOffset, builder.endOffset, builder.context.irBuiltIns.doubleType, 0.0)

    companion object {
        fun create(resolver: CallSiteSymbolResolver): PrimitiveCallSiteSymbols? {
            val ubyte = requiredCallSiteSymbol("kotlin.UByte", resolver.classSymbol(KOTLIN_UBYTE_FQ_NAME)) ?: return null
            val ushort = requiredCallSiteSymbol("kotlin.UShort", resolver.classSymbol(KOTLIN_USHORT_FQ_NAME)) ?: return null
            val uint = requiredCallSiteSymbol("kotlin.UInt", resolver.classSymbol(KOTLIN_UINT_FQ_NAME)) ?: return null
            val ulong = requiredCallSiteSymbol("kotlin.ULong", resolver.classSymbol(KOTLIN_ULONG_FQ_NAME)) ?: return null
            val int = requiredCallSiteSymbol("kotlin.Int", resolver.classSymbol(KOTLIN_INT_FQ_NAME)) ?: return null
            val long = requiredCallSiteSymbol("kotlin.Long", resolver.classSymbol(KOTLIN_LONG_FQ_NAME)) ?: return null
            val short = requiredCallSiteSymbol("kotlin.Short", resolver.classSymbol(KOTLIN_SHORT_FQ_NAME)) ?: return null
            val char = requiredCallSiteSymbol("kotlin.Char", resolver.classSymbol(KOTLIN_CHAR_FQ_NAME)) ?: return null
            return PrimitiveCallSiteSymbols(
                ubyteConstructor = requiredCallSiteSymbol("UByte constructor", ubyte.recipeValueConstructor()) ?: return null,
                ushortConstructor = requiredCallSiteSymbol("UShort constructor", ushort.recipeValueConstructor()) ?: return null,
                uintConstructor = requiredCallSiteSymbol("UInt constructor", uint.recipeValueConstructor()) ?: return null,
                ulongConstructor = requiredCallSiteSymbol("ULong constructor", ulong.recipeValueConstructor()) ?: return null,
                ubyteToByte = requiredCallSiteSymbol("UByte.toByte", ubyte.functionNamedWithRegularParameterCount("toByte", 0)) ?: return null,
                ushortToShort = requiredCallSiteSymbol("UShort.toShort", ushort.functionNamedWithRegularParameterCount("toShort", 0)) ?: return null,
                uintToInt = requiredCallSiteSymbol("UInt.toInt", uint.functionNamedWithRegularParameterCount("toInt", 0)) ?: return null,
                ulongToLong = requiredCallSiteSymbol("ULong.toLong", ulong.functionNamedWithRegularParameterCount("toLong", 0)) ?: return null,
                intToByte = requiredCallSiteSymbol("Int.toByte", int.functionNamedWithRegularParameterCount("toByte", 0)) ?: return null,
                intToShort = requiredCallSiteSymbol("Int.toShort", int.functionNamedWithRegularParameterCount("toShort", 0)) ?: return null,
                intToLong = requiredCallSiteSymbol("Int.toLong", int.functionNamedWithRegularParameterCount("toLong", 0)) ?: return null,
                longTimes = requiredCallSiteSymbol(
                    "Long.times(Long)",
                    long.functionNamedWithRegularParameterTypes("times", listOf(KOTLIN_LONG_FQ_NAME)),
                ) ?: return null,
                shortToInt = requiredCallSiteSymbol("Short.toInt", short.functionNamedWithRegularParameterCount("toInt", 0)) ?: return null,
                intToChar = requiredCallSiteSymbol("Int.toChar", int.functionNamedWithRegularParameterCount("toChar", 0)) ?: return null,
                charToInt = requiredCallSiteSymbol(
                    "Char.toInt",
                    char.functionNamedWithRegularParameterCount("toInt", 0),
                ) ?: return null,
            )
        }
    }
}

internal class CallSiteSymbolResolver(
    private val pluginContext: IrPluginContext,
    private val fromFile: IrFile?,
    private val sourceClasses: Map<FqName, IrClassSymbol>,
    private val sourceFunctions: Map<CallableId, List<IrSimpleFunctionSymbol>>,
) {
    private val memberFunctionsByName = mutableMapOf<MemberFunctionName, List<IrSimpleFunctionSymbol>>()
    private val memberFunctionsBySignature = mutableMapOf<MemberFunctionSignature, IrSimpleFunctionSymbol?>()
    private val topLevelFunctionsBySignature = mutableMapOf<MemberFunctionSignature, IrSimpleFunctionSymbol?>()
    private val typeSystem = IrTypeSystemContextImpl(pluginContext.irBuiltIns)
    private val classesByName = mutableMapOf<FqName, IrClassSymbol?>()

    fun classSymbol(fqName: FqName): IrClassSymbol? {
        sourceClasses[fqName]?.let { return it }
        if (classesByName.containsKey(fqName)) return classesByName[fqName]
        for (classId in fqName.candidateClassIds()) {
            pluginContext.findCallSiteClass(classId, fromFile)?.let {
                classesByName[fqName] = it
                return it
            }
        }
        classesByName[fqName] = null
        return null
    }

    fun topLevelFunction(
        packageName: FqName, name: String, parameterTypes: List<String>, returnType: String, extensionReceiverType: String? = null,
    ): IrSimpleFunctionSymbol? {
        val key = MemberFunctionSignature(packageName.asString(), name, parameterTypes, returnType, extensionReceiverType)
        if (topLevelFunctionsBySignature.containsKey(key)) return topLevelFunctionsBySignature[key]
        val callableId = CallableId(packageName, Name.identifier(name))
        val local = selectSignature(sourceFunctions[callableId].orEmpty(), key)
        val resolved = local ?: run {
            val source = fromFile?.let { pluginContext.finderForSource(it).findFunctions(callableId) }.orEmpty()
            selectSignature(source.ifEmpty { pluginContext.finderForBuiltins().findFunctions(callableId) }, key)
        }
        topLevelFunctionsBySignature[key] = resolved
        return resolved
    }

    fun codecCall(
        builder: DeclarationIrBuilder,
        ownerFqName: String,
        functionName: String,
        exactSymbol: IrSimpleFunctionSymbol?,
        arguments: List<IrExpression>,
    ): IrExpression? {
        // Annotated codecs were selected by their full typed contract in the planner.
        // Preserve that symbol, including when it comes from a compiled dependency.
        val symbol = exactSymbol ?: return call(builder, ownerFqName, functionName, arguments)
        require(symbol.owner.recipeValueParameters().size == arguments.size) {
            "Codec $ownerFqName.$functionName has an incompatible parameter count"
        }
        return if (symbol.owner.parent is IrClass) call(builder, symbol, arguments)
        else topLevelCall(builder, symbol, arguments)
    }

    fun call(
        builder: DeclarationIrBuilder,
        ownerFqName: String,
        functionName: String,
        arguments: List<IrExpression>,
    ): IrExpression? {
        val candidates = functions(ownerFqName, functionName)
        val applicable = candidates.filter { candidate ->
            val parameters = candidate.owner.recipeValueParameters()
            candidate.owner.typeParameters.isEmpty() &&
                candidate.owner.parameters.none { it.kind == IrParameterKind.ExtensionReceiver || it.kind == IrParameterKind.Context } &&
                parameters.size == arguments.size && parameters.zip(arguments).all { (parameter, argument) ->
                argument.type.isSubtypeOf(parameter.type, typeSystem)
            }
        }
        val exact = applicable.filter { candidate ->
            candidate.owner.recipeValueParameters().map { it.type } == arguments.map { it.type }
        }
        val function = selectUnique(exact.ifEmpty { applicable }, "$ownerFqName.$functionName")
            ?: abortCallSiteLowering(
                "cannot resolve $ownerFqName.$functionName(${arguments.joinToString { it.type.callSiteTypeName() }}); " +
                    "candidates: ${candidates.joinToString { it.callSiteSignature() }}",
            )
        return call(builder, function, arguments)
    }

    fun function(
        ownerFqName: FqName, functionName: String, parameterTypes: List<String>, returnType: String,
    ): IrSimpleFunctionSymbol? {
        val key = MemberFunctionSignature(ownerFqName.asString(), functionName, parameterTypes, returnType)
        if (memberFunctionsBySignature.containsKey(key)) return memberFunctionsBySignature[key]
        return selectSignature(functions(ownerFqName.asString(), functionName), key)
            .also { memberFunctionsBySignature[key] = it }
    }

    fun codecFunction(
        ownerFqName: String, name: String, argumentType: IrType? = null, returnType: IrType? = null,
    ): IrSimpleFunctionSymbol? {
        val candidates = functions(ownerFqName, name).filter { symbol ->
            val parameters = symbol.owner.recipeValueParameters()
            symbol.owner.typeParameters.isEmpty() &&
                symbol.owner.parameters.none { it.kind == IrParameterKind.ExtensionReceiver || it.kind == IrParameterKind.Context } &&
                parameters.size == 1 &&
                (argumentType == null || argumentType.isSubtypeOf(parameters.single().type, typeSystem)) &&
                (returnType == null || symbol.owner.returnType == returnType)
        }
        val exact = candidates.filter { it.owner.recipeValueParameters().single().type == argumentType }
        return selectUnique(exact.ifEmpty { candidates }, "$ownerFqName.$name")
    }
    private fun selectSignature(
        candidates: Collection<IrSimpleFunctionSymbol>, key: MemberFunctionSignature,
    ): IrSimpleFunctionSymbol? = selectUnique(candidates.filter { symbol ->
        symbol.owner.matchesCallSiteSignature(key.parameterTypes, key.returnType, key.extensionReceiverType)
    }, key.toString())

    private fun selectUnique(candidates: List<IrSimpleFunctionSymbol>, requested: String): IrSimpleFunctionSymbol? {
        val distinct = candidates.distinct()
        val selected = distinct.uniqueImplementation()
        if (selected == null && distinct.isNotEmpty()) abortCallSiteLowering(
            "ambiguous helper $requested; candidates: ${distinct.joinToString { it.callSiteSignature() }}",
        )
        return selected
    }

    fun functions(ownerFqName: String, functionName: String): List<IrSimpleFunctionSymbol> {
        if (functionName.isBlank()) return emptyList()
        val key = MemberFunctionName(ownerFqName, functionName)
        memberFunctionsByName[key]?.let { return it }
        val owner = classSymbol(FqName(ownerFqName)) ?: return emptyList()
        val callableId = owner.owner.classId?.let { resolvedClassId ->
            CallableId(resolvedClassId, Name.identifier(functionName))
        }
        val materialized = callableId?.let(::findMemberFunctions).orEmpty()
        return (materialized + owner.owner.declarations.filterIsInstance<IrSimpleFunction>()
            .filter { function -> function.name.asString() == functionName }
            .map(IrSimpleFunction::symbol))
            .distinctBy { symbol -> symbol.signature ?: symbol.owner }
            .also { functions -> memberFunctionsByName[key] = functions }
    }

    private fun findMemberFunctions(callableId: CallableId): Collection<IrSimpleFunctionSymbol> {
        val source = fromFile?.let { pluginContext.finderForSource(it).findFunctions(callableId) }.orEmpty()
        return source.ifEmpty { pluginContext.finderForBuiltins().findFunctions(callableId) }
    }

    fun call(
        builder: DeclarationIrBuilder,
        function: IrSimpleFunctionSymbol,
        arguments: List<IrExpression>,
    ): IrExpression {
        val owner = function.owner.parent as IrClass
        val call = builder.irCall(function)
        function.owner.parameters.forEachIndexed { index, parameter ->
            when (parameter.kind) {
                IrParameterKind.DispatchReceiver -> call.arguments[index] = builder.irGetObject(owner.symbol)
                IrParameterKind.Regular -> {
                    val regularIndex = function.owner.parameters.take(index).count { it.kind == IrParameterKind.Regular }
                    call.arguments[index] = arguments[regularIndex]
                }
                else -> Unit
            }
        }
        return call
    }

    fun topLevelCall(
        builder: DeclarationIrBuilder,
        function: IrSimpleFunctionSymbol,
        arguments: List<IrExpression>,
    ): IrExpression {
        val call = builder.irCall(function)
        function.owner.parameters.forEachIndexed { index, parameter ->
            if (parameter.kind == IrParameterKind.Regular) {
                val regularIndex = function.owner.parameters.take(index).count { it.kind == IrParameterKind.Regular }
                call.arguments[index] = arguments[regularIndex]
            }
        }
        return call
    }

    fun memberCall(
        builder: DeclarationIrBuilder,
        function: IrSimpleFunctionSymbol,
        receiver: IrExpression,
        arguments: List<IrExpression>,
    ): IrExpression {
        val call = builder.irCall(function)
        function.owner.parameters.forEachIndexed { index, parameter ->
            when (parameter.kind) {
                IrParameterKind.DispatchReceiver,
                IrParameterKind.ExtensionReceiver -> call.arguments[index] = receiver
                IrParameterKind.Regular -> {
                    val regularIndex = function.owner.parameters.take(index).count { it.kind == IrParameterKind.Regular }
                    call.arguments[index] = arguments[regularIndex]
                }
                else -> Unit
            }
        }
        return call
    }

    fun memberCall(
        builder: DeclarationIrBuilder,
        function: IrSimpleFunctionSymbol,
        receiver: IrExpression,
        arguments: List<IrExpression>,
        returnType: IrType,
    ): IrExpression {
        val call = builder.irCall(function, returnType)
        function.owner.parameters.forEachIndexed { index, parameter ->
            when (parameter.kind) {
                IrParameterKind.DispatchReceiver,
                IrParameterKind.ExtensionReceiver -> call.arguments[index] = receiver
                IrParameterKind.Regular -> {
                    val regularIndex = function.owner.parameters.take(index).count { it.kind == IrParameterKind.Regular }
                    call.arguments[index] = arguments[regularIndex]
                }
                else -> Unit
            }
        }
        return call
    }
}

private data class MemberFunctionName(
    val ownerFqName: String,
    val functionName: String,
)

private data class MemberFunctionSignature(
    val ownerFqName: String,
    val functionName: String,
    val parameterTypes: List<String>,
    val returnType: String,
    val extensionReceiverType: String? = null,
)

private fun FqName.candidateClassIds(): List<ClassId> {
    val segments = pathSegments().map(Name::asString)
    return buildList {
        add(ClassId.topLevel(this@candidateClassIds))
        for (packageSize in segments.lastIndex downTo 0) {
            val packageName = FqName(segments.take(packageSize).joinToString("."))
            val relativeName = FqName(segments.drop(packageSize).joinToString("."))
            add(ClassId(packageName, relativeName, false))
        }
    }.distinct()
}

private fun IrPluginContext.findCallSiteClass(classId: ClassId, fromFile: IrFile?): IrClassSymbol? =
    fromFile?.let { finderForSource(it).findClass(classId) } ?: finderForBuiltins().findClass(classId)

internal fun IrFunction.recipeValueParameters(): List<IrValueParameter> =
    parameters.filter { it.kind == IrParameterKind.Regular }

internal fun IrClassSymbol.functionNamedWithRegularParameterCount(
    name: String,
    count: Int,
): IrSimpleFunctionSymbol? = owner.declarations.filterIsInstance<IrSimpleFunction>()
    .singleOrNull { it.name.asString() == name && it.recipeValueParameters().size == count }
    ?.symbol

internal fun IrClassSymbol.functionNamedWithRegularParameterTypes(
    name: String,
    types: List<FqName>,
): IrSimpleFunctionSymbol? = owner.declarations.filterIsInstance<IrSimpleFunction>()
    .singleOrNull { function ->
        function.name.asString() == name &&
            function.recipeValueParameters().map { parameter -> parameter.type.classFqName } == types
    }
    ?.symbol

internal fun IrClassSymbol.propertyGetter(name: String): IrSimpleFunctionSymbol? =
    owner.declarations.filterIsInstance<IrProperty>().singleOrNull { it.name.asString() == name }?.getter?.symbol

internal fun IrClassSymbol.propertySetter(name: String): IrSimpleFunctionSymbol? =
    owner.declarations.filterIsInstance<IrProperty>().singleOrNull { it.name.asString() == name }?.setter?.symbol

internal fun IrClassSymbol.recipeValueConstructor(): IrConstructorSymbol? =
    owner.declarations.filterIsInstance<IrConstructor>().singleOrNull { it.recipeValueParameters().size == 1 }?.symbol

internal fun IrClassSymbol.rawComPtrConstructor(): IrConstructorSymbol? =
    owner.declarations.filterIsInstance<IrConstructor>().singleOrNull { constructor ->
        val parameters = constructor.recipeValueParameters()
        parameters.firstOrNull()?.type?.classFqName == WINRT_RAW_COM_PTR_FQ_NAME &&
            parameters.drop(1).all { parameter -> parameter.defaultValue != null }
    }?.symbol
