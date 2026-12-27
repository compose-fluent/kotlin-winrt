@file:OptIn(org.jetbrains.kotlin.ir.symbols.UnsafeDuringIrConstructionAPI::class)

package io.github.composefluent.winrt.compiler.callsites.lowering

import org.jetbrains.kotlin.backend.common.extensions.IrPluginContext
import org.jetbrains.kotlin.backend.common.IrElementTransformerVoidWithContext
import org.jetbrains.kotlin.backend.common.lower.DeclarationIrBuilder
import org.jetbrains.kotlin.descriptors.ClassKind
import org.jetbrains.kotlin.descriptors.DescriptorVisibilities
import org.jetbrains.kotlin.descriptors.Modality
import org.jetbrains.kotlin.ir.IrElement
import org.jetbrains.kotlin.ir.IrStatement
import org.jetbrains.kotlin.ir.builders.*
import org.jetbrains.kotlin.ir.builders.declarations.buildFun
import org.jetbrains.kotlin.ir.declarations.*
import org.jetbrains.kotlin.ir.expressions.*
import org.jetbrains.kotlin.ir.expressions.impl.IrFunctionExpressionImpl
import org.jetbrains.kotlin.ir.expressions.impl.IrGetValueImpl
import org.jetbrains.kotlin.ir.symbols.IrSimpleFunctionSymbol
import org.jetbrains.kotlin.ir.symbols.IrValueSymbol
import org.jetbrains.kotlin.ir.types.*
import org.jetbrains.kotlin.ir.util.*
import org.jetbrains.kotlin.ir.visitors.*
import org.jetbrains.kotlin.name.CallableId
import org.jetbrains.kotlin.name.ClassId
import org.jetbrains.kotlin.name.FqName
import org.jetbrains.kotlin.name.Name

/** C++/WinRT's empty event has no allocated handler graph. Prove that same empty state here. */
internal fun lowerWinRTAuthoredEventInitialization(module: IrModuleFragment, context: IrPluginContext) {
    val candidates = mutableListOf<Pair<IrClass, List<IrProperty>>>()
    module.acceptChildrenVoid(object : IrVisitorVoid() {
        override fun visitElement(element: IrElement) = element.acceptChildrenVoid(this)
        override fun visitClass(declaration: IrClass) {
            deferredEventFields(declaration)?.let { candidates += declaration to it }
            super.visitClass(declaration)
        }
    })
    if (candidates.isEmpty()) return
    // Older runtimes without the initialization helper keep eager fields.
    val lock = context.referenceFunctions(CallableId(FqName("io.github.composefluent.winrt.runtime"),
        Name.identifier("withWinRTAuthoredEventInitialization"))).singleOrNull() ?: return
    val volatile = context.referenceConstructors(ClassId.topLevel(FqName("kotlin.concurrent.Volatile")))
        .singleOrNull() ?: return
    val adapter = context.referenceFunctions(CallableId(FqName("io.github.composefluent.winrt.runtime"),
        Name.identifier("winRTAuthoredTableEvent"))).singleOrNull()
    val forwarded = mutableMapOf<IrSimpleFunctionSymbol, IrField>()
    val replaced = mutableMapOf<IrField, IrSimpleFunction>()
    for ((owner, properties) in candidates) {
        // Resolve forwarding before changing the table fields and their getters.
        if (adapter != null) for (property in properties) {
            val field = property.backingField ?: continue
            val initial = field.initializer ?: continue
            val call = initial.expression as? IrConstructorCall ?: continue
            val add = forwardingTable(call.arguments[0], "addEventHandler", field) ?: continue
            val remove = forwardingTable(call.arguments[1], "removeEventHandler", field) ?: continue
            // Older adapters maintain a separate registration list. Bypassing
            // those would hide direct additions from later handler removals.
            val table = checkNotNull(add.table.field)
            if (table.type.classOrNull?.owner?.functions?.any {
                    it.name.asString() == "removeEventHandlerByHandler"
                } == true) {
                forwarded[checkNotNull(property.getter).symbol] = table
            }
            val receiver = add.capturedOwner ?: remove.capturedOwner
            val builder = DeclarationIrBuilder(context, field.symbol, call.startOffset, call.endOffset)
            initial.expression = builder.irCall(adapter, call.type).apply {
                typeArguments[0] = call.typeArguments[0]
                arguments[0] = add.table.expression
                arguments[1] = receiver ?: builder.irNull()
            }
        }
        for (property in properties) {
            val field = checkNotNull(property.backingField)
            val getter = checkNotNull(property.getter)
            val initial = checkNotNull(field.initializer).expression
            field.initializer = null
            field.isFinal = false
            field.type = field.type.makeNullable()
            val builder = DeclarationIrBuilder(context, getter.symbol, field.startOffset, field.endOffset)
            field.annotations += builder.irAnnotation(volatile)
            // This accessor now owns initialization; backend default-accessor folding
            // must not turn its calls back into reads of the nullable storage.
            getter.origin = IrDeclarationOrigin.DEFINED
            initializeEventGetter(owner, getter, field, initial, lock, context)
            replaced[field] = getter
        }
    }
    // Reads inside the original callback bodies must also follow the lazy table getter.
    // Synthetic getter reads are left raw to avoid recursively calling themselves.
    module.transformChildrenVoid(object : IrElementTransformerVoidWithContext() {
        private var activeGetter: IrSimpleFunction? = null
        private val emptyStateReads = mutableSetOf<IrGetField>()
        override fun visitSimpleFunction(declaration: IrSimpleFunction): IrStatement {
            val previous = activeGetter
            if (declaration in replaced.values) activeGetter = declaration
            val result = super.visitSimpleFunction(declaration)
            activeGetter = previous
            return result
        }
        override fun visitGetField(expression: IrGetField): IrExpression {
            val read = super.visitGetField(expression) as IrGetField
            if (read in emptyStateReads) return read
            val getter = replaced[read.symbol.owner] ?: return read
            if (getter == activeGetter) return read
            return DeclarationIrBuilder(context, getter.symbol, read.startOffset, read.endOffset)
                .irCall(getter.symbol).apply { arguments[0] = read.receiver }
        }
        override fun visitCall(expression: IrCall): IrExpression {
            val call = super.visitCall(expression) as IrCall
            val event = call.arguments.firstOrNull() as? IrCall
            val table = event?.let { forwarded[it.symbol] }
            if (table != null && call.arguments.size == 2 &&
                call.symbol.owner.parentClassOrNull?.fqNameWhenAvailable?.asString() == EVENT_CLASS) {
                val owner = event.arguments.singleOrNull() as? IrGetValue ?: return call
                val receiver = owner.symbol.owner as? IrValueParameter ?: return call
                if (receiver.kind != IrParameterKind.DispatchReceiver || receiver.type.classOrNull?.owner != table.parent)
                    return call
                val method = when (call.symbol.owner.name.asString()) {
                    "add" -> "addEventHandler"
                    "remove" -> if (call.symbol.owner.parameters[1].type.classFqName?.asString() ==
                        "windows.foundation.EventRegistrationToken") "removeEventHandler" else return call
                    else -> return call
                }
                val target = table.type.classOrNull?.owner?.functions?.singleOrNull { it.isTableMethod(method) }
                    ?: return call
                val getter = replaced.getValue(table)
                val scope = currentScope?.scope?.scopeOwnerSymbol ?: return call
                val builder = DeclarationIrBuilder(context, scope, call.startOffset, call.endOffset)
                if (method == "addEventHandler") return builder.irCall(target.symbol, call.type).apply {
                    arguments[0] = builder.irCall(getter.symbol).apply { arguments[0] = owner }
                    arguments[1] = call.arguments[1]
                }
                return builder.irBlock(resultType = context.irBuiltIns.unitType) {
                    // The token expression may itself register a handler.
                    val token = irTemporary(checkNotNull(call.arguments[1]), "token")
                    val current = irTemporary(irGetField(owner, table), "eventTable")
                    +irIfThen(context.irBuiltIns.unitType, irNotEquals(irGet(current), irNull()), irBlock {
                        +irCall(target.symbol, context.irBuiltIns.anyNType).apply {
                            arguments[0] = irImplicitCast(irGet(current), getter.returnType)
                            arguments[1] = irGet(token)
                        }
                        +irUnit()
                    })
                }
            }
            if (call.symbol.owner.fqNameWhenAvailable?.asString() != "$TABLE_CLASS.forEachHandler" ||
                call.arguments.size != 2 || !call.arguments[1].isPureInlineAction()) return call
            val receiver = call.arguments[0] as? IrCall ?: return call
            val field = replaced.entries.singleOrNull { it.value.symbol == receiver.symbol }?.key ?: return call
            val owner = receiver.arguments.singleOrNull() ?: return call
            val scope = currentScope?.scope?.scopeOwnerSymbol ?: return call
            // Like C++/WinRT event::operator(), observing an empty event does not
            // need to allocate or initialize its handler storage. Mutation keeps
            // using the synchronized getter. A volatile read preserves publication.
            return DeclarationIrBuilder(context, scope, call.startOffset, call.endOffset).irBlock {
                val read = irGetField(owner, field).also { emptyStateReads += it }
                val table = irTemporary(read, "eventTable")
                call.arguments[0] = irImplicitCast(irGet(table), receiver.type)
                +irIfThen(context.irBuiltIns.unitType, irNotEquals(irGet(table), irNull()), call)
            }
        }
    })
}

private fun IrExpression?.isPureInlineAction(): Boolean = when (this) {
    is IrFunctionExpression -> true
    is IrRichFunctionReference -> boundValues.all { it is IrGetValue || it is IrConst }
    else -> false
}

private fun deferredEventFields(owner: IrClass): List<IrProperty>? {
    if (owner.kind != ClassKind.CLASS || owner.modality != Modality.FINAL || owner.isInner ||
        owner.isValue || owner.isExternal || owner.isExpect || owner.typeParameters.isNotEmpty() ||
        owner.visibility != DescriptorVisibilities.PRIVATE || owner.parent !is IrFile) return null
    if (owner.superTypes.any { it.classOrNull?.owner?.let { base ->
            base.kind != ClassKind.INTERFACE && base.fqNameWhenAvailable?.asString() != "kotlin.Any"
        } != false }) return null
    if (owner.superTypes.none { it.classOrNull?.owner?.annotations?.any { annotation ->
            annotation.type.classFqName?.asString() == "io.github.composefluent.winrt.runtime.WinRTProjectedInterface"
        } == true }) return null
    if (owner.declarations.any { it is IrAnonymousInitializer || it is IrField && !it.isStatic }) return null
    val constructor = owner.declarations.filterIsInstance<IrConstructor>().singleOrNull() ?: return null
    if (!constructor.isPrimary || constructor.parameters.any { it.kind == IrParameterKind.Regular }) return null
    val body = constructor.body as? IrBlockBody ?: return null
    if (body.statements.size != 2 || body.statements[0] !is IrDelegatingConstructorCall ||
        body.statements[1] !is IrInstanceInitializerCall) return null
    val properties = owner.declarations.filterIsInstance<IrProperty>().filter { it.backingField?.isStatic == false }
    if (properties.isEmpty()) return null
    val tables = mutableSetOf<IrField>()
    var events = 0
    for (property in properties) {
        val field = property.backingField ?: return null
        val getter = property.getter ?: return null
        if (property.isVar || property.isDelegated || property.isLateinit || !field.isFinal ||
            getter.origin != IrDeclarationOrigin.DEFAULT_PROPERTY_ACCESSOR || field.annotations.isNotEmpty()) return null
        when (field.type.classFqName?.asString()) {
            TABLE_CLASS -> {
                if (property.visibility != DescriptorVisibilities.PRIVATE) return null
                val create = field.initializer?.expression as? IrCall ?: return null
                if (create.symbol.owner.fqNameWhenAvailable?.asString() != "$TABLE_CLASS.Companion.create" ||
                    create.arguments.firstOrNull() !is IrGetObjectValue ||
                    create.arguments.drop(1).any { it != null && it !is IrClassReference }) return null
                if (create.typeArguments.any { it?.classOrNull == null }) return null
                tables += field
            }
            EVENT_CLASS -> {
                val call = field.initializer?.expression as? IrConstructorCall ?: return null
                if (call.symbol.owner.parentClassOrNull?.fqNameWhenAvailable?.asString() != EVENT_CLASS ||
                    call.symbol.owner.parameters.map { it.name.asString() } !=
                    listOf("subscribe", "unsubscribe", "unsubscribeHandler")) return null
                val custom = call.arguments[2]
                if (custom != null && (custom !is IrConst || custom.value != null)) return null
                val add = forwardingTable(call.arguments[0], "addEventHandler", field) ?: return null
                val remove = forwardingTable(call.arguments[1], "removeEventHandler", field) ?: return null
                if (add.table.field !in tables || add.table.field != remove.table.field ||
                    add.table.value != remove.table.value) return null
                events++
            }
            else -> return null
        }
    }
    return properties.takeIf { events != 0 }
}

private fun initializeEventGetter(
    owner: IrClass,
    getter: IrSimpleFunction,
    field: IrField,
    initial: IrExpression,
    lock: IrSimpleFunctionSymbol,
    context: IrPluginContext,
) {
    val receiver = getter.parameters.single { it.kind == IrParameterKind.DispatchReceiver }
    val action = context.irFactory.buildFun {
        name = Name.special("<anonymous>")
        origin = IrDeclarationOrigin.LOCAL_FUNCTION_FOR_LAMBDA
        visibility = DescriptorVisibilities.LOCAL
        returnType = getter.returnType
    }.apply { parent = getter }
    val moved = initial.deepCopyWithSymbols(action).transform(object : IrElementTransformerVoid() {
        override fun visitGetValue(expression: IrGetValue): IrExpression =
            if (expression.symbol == owner.thisReceiver?.symbol)
                IrGetValueImpl(expression.startOffset, expression.endOffset, receiver.symbol)
            else expression
    }, null)
    action.body = DeclarationIrBuilder(context, action.symbol).irBlockBody {
        val current = irTemporary(irGetField(irGet(receiver), field), "current")
        +irIfThen(context.irBuiltIns.unitType, irNotEquals(irGet(current), irNull()),
            irReturn(irImplicitCast(irGet(current), getter.returnType)))
        val created = irTemporary(moved, "created")
        +irSetField(irGet(receiver), field, irGet(created))
        +irReturn(irGet(created))
    }
    getter.body = DeclarationIrBuilder(context, getter.symbol).irBlockBody {
        val cached = irTemporary(irGetField(irGet(receiver), field), "cached")
        +irIfThen(context.irBuiltIns.unitType, irNotEquals(irGet(cached), irNull()),
            irReturn(irImplicitCast(irGet(cached), getter.returnType)))
        +irReturn(irCall(lock, getter.returnType).apply {
            typeArguments[0] = getter.returnType
            arguments[0] = irGet(receiver)
            arguments[1] = IrFunctionExpressionImpl(startOffset, endOffset,
                context.irBuiltIns.functionN(0).typeWith(getter.returnType), action, IrStatementOrigin.LAMBDA)
        })
    }
}

private data class StableEventTable(
    val expression: IrExpression,
    val value: IrValueSymbol,
    val field: IrField?,
    val owner: IrGetValue?,
)

private data class EventTableForward(val table: StableEventTable, val capturedOwner: IrGetValue?)

private fun forwardingTable(expression: IrExpression?, method: String, eventField: IrField?): EventTableForward? {
    if (expression is IrFunctionReference) {
        val target = expression.symbol.owner as? IrSimpleFunction ?: return null
        if (!target.isTableMethod(method) || expression.arguments[1] != null) return null
        val receiver = expression.arguments[0] ?: return null
        return EventTableForward(stableTable(receiver, eventField) ?: return null, null)
    }
    val function: IrSimpleFunction
    val boundValues: List<IrExpression>
    when (expression) {
        is IrRichFunctionReference -> {
            if (expression.hasSuspendConversion || expression.hasVarargConversion) return null
            function = expression.invokeFunction
            boundValues = expression.boundValues
        }
        is IrFunctionExpression -> {
            function = expression.function
            boundValues = emptyList()
        }
        else -> return null
    }
    if (function.isSuspend || function.typeParameters.isNotEmpty() || boundValues.size > 1 ||
        function.parameters.size != boundValues.size + 1) return null
    val invocation = forwardingCall(function) ?: return null
    val target = invocation.symbol.owner
    if (!target.isTableMethod(method) || invocation.superQualifierSymbol != null) return null
    val argument = invocation.arguments[1] as? IrGetValue ?: return null
    if (argument.symbol != function.parameters.last().symbol) return null
    // Rich references evaluate boundValues at creation. The first invoke parameters
    // receive those values; reflectionTarget's parameter mapping is not a contract.
    var receiver = invocation.arguments[0] ?: return null
    val boundReceiver = boundValues.isNotEmpty() && receiver is IrGetValue &&
        receiver.symbol == function.parameters.first().symbol
    if (boundValues.isNotEmpty()) {
        if (!boundReceiver) return null
        receiver = boundValues.single()
    }
    val table = stableTable(receiver, eventField) ?: return null
    // A bound table reference retains only the table. An implicit owner capture
    // must also survive in the direct adapter, including during an invocation.
    return EventTableForward(table, table.owner.takeUnless { boundReceiver })
}

private fun IrSimpleFunction.isTableMethod(method: String): Boolean =
    parentClassOrNull?.fqNameWhenAvailable?.asString() == TABLE_CLASS && name.asString() == method &&
        parameters.map { it.kind } == listOf(IrParameterKind.DispatchReceiver, IrParameterKind.Regular) &&
        (if (method == "addEventHandler") returnType else parameters[1].type)
            .classFqName?.asString() == "windows.foundation.EventRegistrationToken"

private fun forwardingCall(function: IrSimpleFunction): IrCall? {
    val body = function.body as? IrBlockBody ?: return null
    val statements = body.statements
    if (statements.size == 2) {
        val returned = statements[1] as? IrReturn ?: return null
        if (returned.returnTargetSymbol != function.symbol ||
            (returned.value as? IrGetObjectValue)?.type?.classFqName?.asString() != "kotlin.Unit") return null
    } else if (statements.size != 1) return null
    fun forwarded(statement: IrStatement): IrCall? = when (statement) {
        is IrCall -> statement
        is IrReturn -> if (statement.returnTargetSymbol == function.symbol) forwarded(statement.value) else null
        is IrTypeOperatorCall -> if (statement.operator == IrTypeOperator.IMPLICIT_COERCION_TO_UNIT)
            forwarded(statement.argument) else null
        else -> null
    }
    return forwarded(statements.first())
}

private fun stableTable(expression: IrExpression, eventField: IrField?): StableEventTable? {
    if (expression.type.classFqName?.asString() != TABLE_CLASS) return null
    if (expression is IrGetValue && expression.isImmutableValue()) {
        return StableEventTable(expression, expression.symbol, null, null)
    }
    val field: IrField
    val receiver: IrGetValue
    when (expression) {
        is IrGetField -> {
            field = expression.symbol.owner
            receiver = expression.receiver as? IrGetValue ?: return null
        }
        is IrCall -> {
            val getter = expression.symbol.owner
            if (getter.origin != IrDeclarationOrigin.DEFAULT_PROPERTY_ACCESSOR ||
                getter.parameters.singleOrNull()?.kind != IrParameterKind.DispatchReceiver) return null
            val property = getter.correspondingPropertySymbol?.owner ?: return null
            if (property.isVar || property.isDelegated || property.isLateinit) return null
            field = property.backingField ?: return null
            receiver = expression.arguments.singleOrNull() as? IrGetValue ?: return null
        }
        else -> return null
    }
    // Only private immutable fields initialized before this event initializer.
    // This excludes custom/delegated/overridden getters and constructor-time reads
    // of a field whose later initialization could change what the callback sees.
    val owner = field.parent as? IrClass ?: return null
    if (eventField == null || eventField.parent != owner || !field.isFinal || field.isStatic ||
        field.visibility != DescriptorVisibilities.PRIVATE || field.initializer == null ||
        receiver.symbol != owner.thisReceiver?.symbol) return null
    val tableIndex = owner.declarations.indexOf(field.correspondingPropertySymbol?.owner ?: field)
    val eventIndex = owner.declarations.indexOf(eventField.correspondingPropertySymbol?.owner ?: eventField)
    if (tableIndex < 0 || eventIndex <= tableIndex) return null
    return StableEventTable(expression, receiver.symbol, field, receiver)
}

private fun IrGetValue.isImmutableValue(): Boolean = when (val declaration = symbol.owner) {
    is IrVariable -> !declaration.isVar
    is IrValueParameter -> true
    else -> false
}

private const val EVENT_CLASS = "io.github.composefluent.winrt.runtime.WinRTEvent"
private const val TABLE_CLASS = "io.github.composefluent.winrt.runtime.EventRegistrationTokenTable"
