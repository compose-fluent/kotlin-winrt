@file:OptIn(org.jetbrains.kotlin.ir.symbols.UnsafeDuringIrConstructionAPI::class)

package io.github.composefluent.winrt.compiler.callsites.lowering

import io.github.composefluent.winrt.compiler.callsites.OwnedProjectionResult
import io.github.composefluent.winrt.compiler.callsites.OwnedProjectionResult.Use
import org.jetbrains.kotlin.backend.common.IrElementTransformerVoidWithContext
import org.jetbrains.kotlin.backend.common.extensions.IrPluginContext
import org.jetbrains.kotlin.backend.common.lower.DeclarationIrBuilder
import org.jetbrains.kotlin.descriptors.DescriptorVisibilities
import org.jetbrains.kotlin.ir.IrElement
import org.jetbrains.kotlin.ir.IrStatement
import org.jetbrains.kotlin.ir.builders.irAnnotation
import org.jetbrains.kotlin.ir.builders.irBlock
import org.jetbrains.kotlin.ir.builders.irEquals
import org.jetbrains.kotlin.ir.builders.irGet
import org.jetbrains.kotlin.ir.builders.irIfThenElse
import org.jetbrains.kotlin.ir.builders.irIfNull
import org.jetbrains.kotlin.ir.builders.irImplicitCast
import org.jetbrains.kotlin.ir.builders.irString
import org.jetbrains.kotlin.ir.builders.irNull
import org.jetbrains.kotlin.ir.builders.irTemporary
import org.jetbrains.kotlin.ir.builders.irCall
import org.jetbrains.kotlin.ir.builders.irGetObject
import org.jetbrains.kotlin.ir.builders.irInt
import org.jetbrains.kotlin.ir.builders.irLong
import org.jetbrains.kotlin.ir.declarations.IrClass
import org.jetbrains.kotlin.ir.declarations.IrFile
import org.jetbrains.kotlin.ir.declarations.IrModuleFragment
import org.jetbrains.kotlin.ir.declarations.IrProperty
import org.jetbrains.kotlin.ir.declarations.IrParameterKind
import org.jetbrains.kotlin.ir.declarations.IrSimpleFunction
import org.jetbrains.kotlin.ir.declarations.IrVariable
import org.jetbrains.kotlin.ir.expressions.IrBlock
import org.jetbrains.kotlin.ir.expressions.IrBlockBody
import org.jetbrains.kotlin.ir.expressions.IrBranch
import org.jetbrains.kotlin.ir.expressions.IrCall
import org.jetbrains.kotlin.ir.expressions.IrConst
import org.jetbrains.kotlin.ir.expressions.IrElseBranch
import org.jetbrains.kotlin.ir.expressions.IrExpression
import org.jetbrains.kotlin.ir.expressions.IrGetValue
import org.jetbrains.kotlin.ir.expressions.IrReturn
import org.jetbrains.kotlin.ir.expressions.IrStatementOrigin
import org.jetbrains.kotlin.ir.expressions.IrTypeOperator
import org.jetbrains.kotlin.ir.expressions.IrTypeOperatorCall
import org.jetbrains.kotlin.ir.expressions.IrWhen
import org.jetbrains.kotlin.ir.types.IrSimpleType
import org.jetbrains.kotlin.ir.types.typeOrNull
import org.jetbrains.kotlin.ir.types.IrTypeSystemContextImpl
import org.jetbrains.kotlin.ir.types.isSubtypeOf
import org.jetbrains.kotlin.ir.types.classOrNull
import org.jetbrains.kotlin.ir.types.isNullable
import org.jetbrains.kotlin.ir.types.isSubtypeOfClass
import org.jetbrains.kotlin.ir.types.makeNotNull
import org.jetbrains.kotlin.ir.types.makeNullable
import org.jetbrains.kotlin.ir.util.fqNameWhenAvailable
import org.jetbrains.kotlin.ir.util.getAnnotation
import org.jetbrains.kotlin.ir.visitors.IrElementTransformerVoid
import org.jetbrains.kotlin.ir.visitors.IrVisitorVoid
import org.jetbrains.kotlin.ir.visitors.acceptChildrenVoid
import org.jetbrains.kotlin.ir.visitors.transformChildrenVoid
import org.jetbrains.kotlin.name.CallableId
import org.jetbrains.kotlin.name.ClassId
import org.jetbrains.kotlin.name.FqName
import org.jetbrains.kotlin.name.Name

private val runtimePackage = FqName("io.github.composefluent.winrt.runtime")
private val actionReference = ClassId.topLevel(FqName("io.github.composefluent.winrt.runtime.WinRTAsyncActionReference"))
private val operationReference = ClassId.topLevel(runtimePackage.child(Name.identifier("WinRTAsyncOperationReference")))
private val operationReaders = ClassId.topLevel(runtimePackage.child(Name.identifier("TemporaryOperationReaders")))
private val awaitTemporaryOperation = CallableId(runtimePackage, Name.identifier("awaitTemporaryAsyncOperation"))
private val awaitTemporaryAction = CallableId(runtimePackage, Name.identifier("awaitTemporaryAsyncAction"))
private val readMutableSize = CallableId(runtimePackage, Name.identifier("readTemporaryMutableVectorSize"))
private val readViewSize = CallableId(runtimePackage, Name.identifier("readTemporaryVectorViewSize"))

/** Only an immediately consumed result can use the owned interface within the calling apartment. */
internal fun lowerTemporaryProjectionCalls(module: IrModuleFragment, plugin: IrPluginContext, native: Boolean): Set<IrFile> {
    val mapFiles = linkedSetOf<IrFile>()
    val consumption = ProjectionConsumptionPlanner(native = native, temporaryResults = true)
    val typeSystem by lazy { IrTypeSystemContextImpl(plugin.irBuiltIns) }
    val noInlineName = FqName("kotlin.native.NoInline")
    val noInline by lazy { plugin.referenceConstructors(ClassId.topLevel(noInlineName)).singleOrNull() }
    module.transformChildrenVoid(object : IrElementTransformerVoidWithContext() {
        override fun visitSimpleFunction(declaration: IrSimpleFunction): IrStatement {
            if (native && declaration.name.asString() == "invokeTemporaryMiss" && declaration.visibility == DescriptorVisibilities.PRIVATE) {
                val owner = declaration.parent as? IrClass
                val delegate = owner?.parent as? IrClass
                if (owner?.isCompanion == true &&
                    delegate?.getAnnotation(FqName("io.github.composefluent.winrt.runtime.WinRTDelegateType")) != null &&
                    declaration.getAnnotation(noInlineName) == null &&
                    owner.declarations.filterIsInstance<IrSimpleFunction>().any { it.name.asString() == "__winrtInvokeTemporary" }) {
                    noInline?.let { ctor ->
                        val builder = DeclarationIrBuilder(plugin, declaration.symbol)
                        declaration.annotations += builder.irAnnotation(ctor)
                    }
                }
            }
            return super.visitSimpleFunction(declaration)
        }

        private fun delegateInvocation(get: IrCall, invoke: IrCall, check: IrCall? = null, fallback: IrExpression? = null): IrExpression? {
            val target = invoke.symbol.owner
            if (!invoke.isImmediateDelegateInvocation()) return null
            val delegate = get.type.classOrNull?.owner ?: return null
            if (target.parent != delegate) return null
            val plan = consumption.plan(get, Use.InvokeDelegate) ?: return null
            val receiver = plan.receiver
            val slot = plan.slot
            val companion = delegate.declarations.filterIsInstance<IrClass>().singleOrNull { it.isCompanion } ?: return null
            val members = companion.declarations.filterIsInstance<IrSimpleFunction>()
            fun IrSimpleFunction.isCompanionMethod(arity: Int) =
                !isSuspend && typeParameters.isEmpty() && parameters.size == arity + 1 &&
                    parameters[0].kind == IrParameterKind.DispatchReceiver &&
                    parameters.drop(1).all { it.kind == IrParameterKind.Regular }
            val read = members.singleOrNull {
                it.name.asString() == "__winrtReadTemporaryDelegate" && it.returnType == plugin.irBuiltIns.longType &&
                    it.isCompanionMethod(2) && it.parameters[2].type == plugin.irBuiltIns.intType
            } ?: return null
            val consume = members.singleOrNull {
                it.name.asString() == "__winrtInvokeTemporary" && it.returnType == invoke.type &&
                    it.isCompanionMethod(1) && it.parameters[1].type == plugin.irBuiltIns.longType
            } ?: return null
            val receiverClass = read.parameters[1].type.classOrNull ?: return null
            if (!receiver.type.isSubtypeOfClass(receiverClass)) return null
            val scope = currentScope?.scope?.scopeOwnerSymbol ?: return null
            val builder = DeclarationIrBuilder(plugin, scope, get.startOffset, invoke.endOffset)
            val resultType = if (check == null && fallback == null) invoke.type.makeNullable() else invoke.type
            return builder.irBlock(resultType = resultType) {
                val pointer = irTemporary(builder.irCall(read.symbol).apply {
                    arguments[0] = builder.irGetObject(companion.symbol)
                    arguments[1] = receiver
                    arguments[2] = builder.irInt(slot)
                }, nameHint = "ownedDelegate", isMutable = false)
                // Preserve the original kind and source location of the null assertion.
                // The successful branch returns the generated scalar directly.
                val onNull = fallback ?: if (check == null) builder.irNull(resultType) else {
                    check.arguments[0] = builder.irNull(get.type)
                    invoke
                }
                +builder.irIfThenElse(resultType,
                    builder.irEquals(builder.irGet(pointer), builder.irLong(0)), onNull,
                    builder.irCall(consume.symbol).apply {
                        arguments[0] = builder.irGetObject(companion.symbol)
                        arguments[1] = builder.irGet(pointer)
                    })
            }
        }

        private fun checkedVectorSize(call: IrCall): IrExpression? {
            val sizeReceiver = call.vectorSizeReceiver(plugin) ?: return null
            val check = call.vectorReceiverCheck(plugin)
            val get = if (check != null) check.arguments.singleOrNull() as? IrCall ?: return null else sizeReceiver
            if (get.type.isNullable() != (check != null)) return null
            val plan = consumption.plan(get, Use.ReadSize) ?: return null
            val vector = plan.result as? OwnedProjectionResult.Vector ?: return null
            val receiver = plan.receiver
            val finder = plugin.finderForSource(currentFile)
            val helper = finder.findFunctions(if (vector.view) readViewSize else readMutableSize).singleOrNull() ?: return null
            val parameters = helper.owner.parameters
            if (helper.owner.isSuspend || helper.owner.typeParameters.isNotEmpty() ||
                parameters.size != 3 || parameters.any { it.kind != IrParameterKind.Regular } ||
                parameters[1].type != plugin.irBuiltIns.intType ||
                helper.owner.returnType != plugin.irBuiltIns.intType.makeNullable()) return null
            val receiverClass = parameters[0].type.classOrNull ?: return null
            if (!receiver.type.isSubtypeOfClass(receiverClass)) return null
            val property = FqName(vector.readerProvider)
            val holder = finder.findClass(ClassId.topLevel(property.parent())) ?: return null
            if (holder.owner.kind != org.jetbrains.kotlin.descriptors.ClassKind.OBJECT) return null
            val getter = holder.owner.declarations.filterIsInstance<IrProperty>()
                .singleOrNull { it.name == property.shortName() }?.getter ?: return null
            if (getter.parameters.singleOrNull()?.kind != IrParameterKind.DispatchReceiver ||
                !getter.returnType.isSubtypeOf(helper.owner.parameters.last().type, typeSystem)) return null
            val scope = currentScope?.scope?.scopeOwnerSymbol ?: return null
            val builder = DeclarationIrBuilder(plugin, scope, call.startOffset, call.endOffset)
            val result = builder.irCall(helper).apply {
                arguments[0] = receiver
                arguments[1] = builder.irInt(vector.slot)
                arguments[2] = builder.irCall(getter.symbol).apply { arguments[0] = builder.irGetObject(holder) }
            }
            if (check == null) {
                // A direct size read bypasses the generated getter. Preserve its
                // S_OK/null failure and consume the owned vector exactly once.
                val error = finder.findFunctions(CallableId(FqName("kotlin"), Name.identifier("error")))
                    .singleOrNull() ?: return null
                return builder.irBlock(resultType = call.type) {
                    val size = irTemporary(result, nameHint = "vectorSize", isMutable = false)
                    +builder.irIfNull(call.type, builder.irGet(size), builder.irCall(error).apply {
                        arguments[0] = builder.irString("WINRT_E_NULL_ABI_RETURN")
                    }, builder.irImplicitCast(builder.irGet(size), call.type))
                }
            }
            val assertion = DeclarationIrBuilder(plugin, scope, check.startOffset, check.endOffset)
            return assertion.irCall(check.symbol).apply {
                type = call.type
                origin = check.origin
                typeArguments[0] = call.type
                arguments[0] = result
            }
        }

        private fun immediateAsyncAwait(call: IrCall): IrExpression? {
            val result = call.immediateAsyncResult(plugin) ?: return null
            val plan = consumption.plan(result, Use.Await) ?: return null
            val shape = plan.result as? OwnedProjectionResult.Async ?: return null
            val output = shape.output
            val finder = plugin.finderForSource(currentFile)
            val marker = result.symbol.owner.abiContract()
            val progress = marker?.fact("kind", "") == "progress"
            val referenceId = if (progress) ClassId.topLevel(runtimePackage.child(Name.identifier(
                if (output == null) "WinRTAsyncActionWithProgressReference" else "WinRTAsyncOperationWithProgressReference"
            ))) else if (output == null) actionReference else operationReference
            val reference = finder.findClass(referenceId) ?: return null
            if (call.symbol.owner.parameters.single().type.classOrNull != reference ||
                result.type.classOrNull != reference) return null
            val argument = result.arguments.getOrNull(1)
            val progressReader = if (progress) {
                val scalar = OwnedProjectionResult.Scalar.fromSignature(marker?.fact("progress", "") ?: return null) ?: return null
                val element = (result.type as? IrSimpleType)?.arguments?.lastOrNull()?.typeOrNull ?: return null
                if (element.classOrNull?.owner?.fqNameWhenAvailable?.asString() != scalar.kotlinName) return null
                val holder = finder.findClass(operationReaders) ?: return null
                val getter = holder.owner.declarations.filterIsInstance<IrProperty>()
                    .singleOrNull { it.name.asString() == scalar.name.lowercase() }?.getter ?: return null
                holder to getter
            } else null
            val arity = 2 + (if (argument != null) 1 else 0) + (if (output != null) 1 else 0) + (if (progress) 1 else 0)
            val helperId = if (progress) CallableId(runtimePackage, Name.identifier(
                if (output == null) "awaitTemporaryProgressAction" else "awaitTemporaryProgressOperation"
            )) else if (output == null) awaitTemporaryAction else awaitTemporaryOperation
            val helper = finder.findFunctions(helperId).singleOrNull { function ->
                val parameters = function.owner.parameters
                parameters.size == arity && (argument == null || parameters[2].type == argument.type)
            } ?: return null
            val declaration = helper.owner
            val receiverClass = declaration.parameters.first().type.classOrNull ?: return null
            if (!declaration.isSuspend || declaration.parameters.any { it.kind != IrParameterKind.Regular } ||
                declaration.parameters.first().type.isNullable() ||
                receiverClass.owner.fqNameWhenAvailable?.asString() != "io.github.composefluent.winrt.runtime.IWinRTObject" ||
                declaration.parameters[1].type != plugin.irBuiltIns.intType ||
                !plan.receiver.type.isSubtypeOfClass(receiverClass)) return null
            val scope = currentScope?.scope?.scopeOwnerSymbol ?: return null
            val builder = DeclarationIrBuilder(plugin, scope, call.startOffset, call.endOffset)
            val reader = if (output != null) {
                val typeParameter = declaration.typeParameters.singleOrNull() ?: return null
                fun org.jetbrains.kotlin.ir.types.IrType.element() =
                    (this as? IrSimpleType)?.arguments?.singleOrNull()?.typeOrNull
                if ((result.type as? IrSimpleType)?.arguments?.firstOrNull()?.typeOrNull != call.type ||
                    call.type.classOrNull?.owner?.fqNameWhenAvailable?.asString() != output.kotlinName ||
                    (declaration.returnType as? IrSimpleType)?.classifier != typeParameter.symbol) return null
                val holder = finder.findClass(operationReaders) ?: return null
                if (holder.owner.kind != org.jetbrains.kotlin.descriptors.ClassKind.OBJECT) return null
                val getter = holder.owner.declarations.filterIsInstance<IrProperty>()
                    .singleOrNull { it.name.asString() == output.name.lowercase() }?.getter ?: return null
                val readerType = declaration.parameters.last().type
                if (getter.parameters.singleOrNull()?.kind != IrParameterKind.DispatchReceiver ||
                    getter.returnType.classOrNull != readerType.classOrNull || getter.returnType.element() != call.type ||
                    (readerType.element() as? IrSimpleType)?.classifier != typeParameter.symbol) return null
                builder.irCall(getter.symbol).apply { arguments[0] = builder.irGetObject(holder) }
            } else {
                if (declaration.typeParameters.isNotEmpty() || declaration.returnType != plugin.irBuiltIns.unitType ||
                    call.type != declaration.returnType) return null
                null
            }
            return builder.irCall(helper).apply {
                arguments[0] = plan.receiver
                arguments[1] = builder.irInt(plan.slot)
                if (argument != null) arguments[2] = argument
                if (progressReader != null) {
                    arguments[if (argument == null) 2 else 3] = builder.irCall(progressReader.second.symbol).apply {
                        arguments[0] = builder.irGetObject(progressReader.first)
                    }
                }
                if (reader != null) {
                    type = call.type
                    typeArguments[0] = call.type
                    arguments[arity - 1] = reader
                }
            }
        }

        private fun delegateNullTest(get: IrCall, use: Use): IrExpression? =
            get.lowerDelegateNullTest(consumption, use, plugin, currentFile, currentScope?.scope?.scopeOwnerSymbol)

        override fun visitTypeOperator(expression: IrTypeOperatorCall): IrExpression {
            val op = super.visitTypeOperator(expression) as IrTypeOperatorCall
            val get = op.argument as? IrCall
            if (op.operator == IrTypeOperator.CAST && get != null && !op.type.isNullable() &&
                get.type == plugin.irBuiltIns.anyNType) {
                val receiver = get.finalGetterReceiver() ?: return op
                val marker = get.symbol.owner.abiContract() ?: return op
                if (marker.fact("kind", "") != "inspectable") return op
                val slot = OwnedProjectionResult.checkedSlot(marker.fact("slot", -1)) ?: return op
                val suffix = when (op.type.classOrNull?.owner?.fqNameWhenAvailable?.asString()) {
                    "kotlin.Int" -> "Int32"
                    "kotlin.Long" -> "Int64"
                    "kotlin.Double" -> "Double"
                    "kotlin.Float" -> "Single"
                    "kotlin.Boolean" -> "Boolean"
                    "kotlin.String" -> "String"
                    "kotlin.Array" -> "Array"
                    else -> return op
                }
                val id = CallableId(runtimePackage, Name.identifier("readOwnedInspectableAs$suffix"))
                val helper = plugin.finderForSource(currentFile).findFunctions(id).singleOrNull() ?: return op
                val parameters = helper.owner.parameters
                if (helper.owner.returnType != op.type || parameters.size != 2 ||
                    !receiver.type.isSubtypeOfClass(parameters[0].type.classOrNull ?: return op) ||
                    parameters[1].type != plugin.irBuiltIns.intType) return op
                val scope = currentScope?.scope?.scopeOwnerSymbol ?: return op
                val builder = DeclarationIrBuilder(plugin, scope, op.startOffset, op.endOffset)
                return builder.irCall(helper).apply {
                    arguments[0] = receiver
                    arguments[1] = builder.irInt(slot)
                }
            }
            if (op.operator == IrTypeOperator.IMPLICIT_COERCION_TO_UNIT && get != null) {
                delegateNullTest(get, Use.Discard)?.let { op.argument = it }
            }
            return op
        }

        // A bare call before a block result, or in a declaration's statement
        // list, discards its value. An escaping call sits inside a return,
        // assignment, argument, or the final expression of a value block.
        private fun lowerDiscarded(statements: MutableList<IrStatement>, end: Int) {
            for (i in 0 until end) {
                val get = statements[i] as? IrCall ?: continue
                delegateNullTest(get, Use.Discard)?.let { statements[i] = it }
            }
        }

        // Only move a getter across adjacent val-to-val copies into the first
        // operation of the terminal expression. No user call, branch or capture
        // may run between acquiring the delegate and observing or invoking it.
        private fun immediateLocalOperand(expression: IrExpression): IrGetValue? {
            if (expression is IrBlock && (expression.origin == IrStatementOrigin.SAFE_CALL || expression.origin == IrStatementOrigin.ELVIS)) {
                val subject = expression.statements.firstOrNull() as? IrVariable ?: return null
                val initializer = subject.initializer ?: return null
                if (expression.origin == IrStatementOrigin.ELVIS) return immediateLocalOperand(initializer)
                val invoke = nullBranches(expression, subject)?.get(1)?.result as? IrCall ?: return null
                if (!invoke.isImmediateDelegateInvocation()) return null
                return initializer as? IrGetValue
            }
            val call = expression as? IrCall ?: return null
            (call.operandComparedToNull(plugin) as? IrGetValue)?.let { return it }
            val target = call.symbol.owner
            val argument = call.arguments.singleOrNull() ?: return null
            if (target.name.asString() == "not" && target.parent == plugin.irBuiltIns.booleanClass.owner) {
                return immediateLocalOperand(argument)
            }
            val check = call.delegateReceiverCheck(plugin) ?: return null
            return check.arguments.singleOrNull() as? IrGetValue
        }

        private fun foldTerminalDelegateLocals(statements: MutableList<IrStatement>) {
            if (!native) return
            val last = statements.lastIndex
            if (last < 1 || statements[last - 1] !is IrVariable) return
            val result = statements[last] as? IrExpression ?: return
            val read = immediateLocalOperand((result as? IrReturn)?.value ?: result) ?: return
            val aliases = mutableMapOf<IrVariable, Int>()
            var index = last - 1
            var symbol = read.symbol
            while (index >= 0) {
                val variable = statements[index] as? IrVariable ?: return
                if (variable.symbol != symbol || variable.isVar) return
                val initializer = variable.initializer ?: return
                if (variable.type != initializer.type) return
                aliases[variable] = 0
                if (initializer is IrCall) break
                symbol = (initializer as? IrGetValue)?.symbol ?: return
                index--
            }
            if (index < 0) return
            val getter = (statements[index] as IrVariable).initializer as IrCall
            if (consumption.plan(getter, Use.CompareNull) == null) return
            val uses = object : IrVisitorVoid() {
                override fun visitElement(element: IrElement) = element.acceptChildrenVoid(this)
                override fun visitGetValue(expression: IrGetValue) {
                    val local = expression.symbol.owner as? IrVariable ?: return
                    aliases[local]?.let { aliases[local] = it + 1 }
                }
            }
            for (statement in statements) statement.accept(uses, null)
            if (aliases.values.any { it != 1 }) return
            result.transformChildrenVoid(object : IrElementTransformerVoid() {
                override fun visitGetValue(expression: IrGetValue): IrExpression = if (expression === read) getter else expression
            })
            statements.subList(index, last).clear()
        }

        override fun visitBlockBody(body: IrBlockBody): IrBlockBody {
            foldTerminalDelegateLocals(body.statements)
            val result = super.visitBlockBody(body) as IrBlockBody
            lowerDiscarded(result.statements, result.statements.size)
            return result
        }

        override fun visitCall(expression: IrCall): IrExpression {
            val call = super.visitCall(expression) as IrCall
            // Every retained lookup requires get, or add for a literal append.
            when (call.symbol.owner.name.asString()) {
                "get", "add" -> mapFiles += currentFile
            }
            if (call.arguments.size == 2 && (call.arguments[1] as? IrConst)?.value is String &&
                call.symbol.owner.correspondingPropertySymbol?.owner?.setter == call.symbol.owner &&
                call.superQualifierSymbol == null) {
                val marker = call.symbol.owner.abiContract()
                if (marker?.fact("kind", "") == "stringSetter") {
                    val receiver = call.arguments[0] ?: return call
                    val owner = call.symbol.owner.parent as? IrClass ?: return call
                    val slot = OwnedProjectionResult.checkedSlot(marker.fact("slot", -1)) ?: return call
                    val id = CallableId(runtimePackage, Name.identifier("writeLiteralHString"))
                    val helper = plugin.finderForSource(currentFile).findFunctions(id).singleOrNull() ?: return call
                    if (owner.modality != org.jetbrains.kotlin.descriptors.Modality.FINAL || receiver.type.classOrNull != owner.symbol ||
                        !receiver.type.isSubtypeOfClass(helper.owner.parameters.first().type.classOrNull ?: return call)) return call
                    val scope = currentScope?.scope?.scopeOwnerSymbol ?: return call
                    val builder = DeclarationIrBuilder(plugin, scope, call.startOffset, call.endOffset)
                    return builder.irCall(helper).apply {
                        arguments[0] = receiver
                        arguments[1] = builder.irInt(slot)
                        arguments[2] = call.arguments[1]
                    }
                }
            }
            immediateAsyncAwait(call)?.let { return it }
            (call.operandComparedToNull(plugin) as? IrCall)?.let { get -> delegateNullTest(get, Use.CompareNull)?.let { return it } }
            checkedVectorSize(call)?.let { return it }
            val check = call.delegateReceiverCheck(plugin) ?: return call
            val get = check.arguments.singleOrNull() as? IrCall ?: return call
            return delegateInvocation(get, call, check) ?: call
        }

        private fun nullBranches(block: IrBlock, variable: IrVariable): List<IrBranch>? {
            val branches = (block.statements.getOrNull(1) as? IrWhen)?.branches ?: return null
            if (branches.size != 2 || branches[1] !is IrElseBranch) return null
            val condition = branches[0].condition as? IrCall ?: return null
            if (condition.symbol != plugin.irBuiltIns.eqeqSymbol ||
                (condition.arguments[0] as? IrGetValue)?.symbol != variable.symbol ||
                condition.arguments[1].let { it !is IrConst || it.value != null }) return null
            return branches
        }

        private fun safeInvocation(block: IrBlock, fallback: IrExpression? = null): IrExpression? {
            if (block.origin != IrStatementOrigin.SAFE_CALL || block.statements.size != 2) return null
            val receiver = block.statements[0] as? IrVariable ?: return null
            val get = receiver.initializer as? IrCall ?: return null
            val branches = nullBranches(block, receiver) ?: return null
            val onNull = branches[0].result as? IrConst ?: return null
            if (onNull.value != null) return null
            val invoke = branches[1].result as? IrCall ?: return null
            val subject = invoke.arguments.singleOrNull()
            val read = if (subject is IrTypeOperatorCall && subject.operator == IrTypeOperator.IMPLICIT_CAST &&
                subject.typeOperand == receiver.type.makeNotNull()) subject.argument else subject
            if ((read as? IrGetValue)?.symbol != receiver.symbol) return null
            return delegateInvocation(get, invoke, fallback = fallback)
        }

        override fun visitBlock(expression: IrBlock): IrExpression {
            if (expression.origin == null) foldTerminalDelegateLocals(expression.statements)
            // The frontend binds the nullable result of ?.invoke() to the Elvis temporary.
            // Consume the complete expression before lowering its children so the successful
            // branch is a primitive and the fallback still runs only for a null delegate.
            if (expression.origin == IrStatementOrigin.ELVIS && expression.statements.size == 2) {
                val subject = expression.statements[0] as? IrVariable
                val safe = subject?.initializer as? IrBlock
                val branches = subject?.let { nullBranches(expression, it) }
                if (subject != null && safe != null && branches != null &&
                    (branches[1].result as? IrGetValue)?.symbol == subject.symbol &&
                    safe.type.makeNotNull() == expression.type) {
                    val folded = safeInvocation(safe, branches[0].result)
                    if (folded != null && folded.type == expression.type) {
                        folded.transformChildrenVoid(this)
                        return folded
                    }
                }
            }
            val block = super.visitBlock(expression) as IrBlock
            lowerDiscarded(block.statements, block.statements.lastIndex)
            return safeInvocation(block)?.takeIf { it.type == block.type } ?: block
        }
    })
    return mapFiles
}
