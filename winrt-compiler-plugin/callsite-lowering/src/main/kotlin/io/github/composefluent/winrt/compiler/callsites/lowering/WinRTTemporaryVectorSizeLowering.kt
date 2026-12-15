@file:OptIn(org.jetbrains.kotlin.ir.symbols.UnsafeDuringIrConstructionAPI::class)

package io.github.composefluent.winrt.compiler.callsites.lowering

import org.jetbrains.kotlin.backend.common.IrElementTransformerVoidWithContext
import org.jetbrains.kotlin.backend.common.extensions.IrPluginContext
import org.jetbrains.kotlin.backend.common.lower.DeclarationIrBuilder
import org.jetbrains.kotlin.descriptors.DescriptorVisibilities
import org.jetbrains.kotlin.descriptors.Modality
import org.jetbrains.kotlin.ir.IrElement
import org.jetbrains.kotlin.ir.IrStatement
import org.jetbrains.kotlin.ir.builders.irAnnotation
import org.jetbrains.kotlin.ir.builders.irBlock
import org.jetbrains.kotlin.ir.builders.irEquals
import org.jetbrains.kotlin.ir.builders.irGet
import org.jetbrains.kotlin.ir.builders.irIfThenElse
import org.jetbrains.kotlin.ir.builders.irNull
import org.jetbrains.kotlin.ir.builders.irTemporary
import org.jetbrains.kotlin.ir.builders.irBoolean
import org.jetbrains.kotlin.ir.builders.irCall
import org.jetbrains.kotlin.ir.builders.irGetObject
import org.jetbrains.kotlin.ir.builders.irInt
import org.jetbrains.kotlin.ir.builders.irLong
import org.jetbrains.kotlin.ir.declarations.IrClass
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

private val vectorGetter = FqName("io.github.composefluent.winrt.runtime.WinRTMappedVectorResultGetter")
private val delegateGetter = FqName("io.github.composefluent.winrt.runtime.WinRTDelegateResultGetter")
private val actionResultMethod = FqName("io.github.composefluent.winrt.runtime.WinRTAsyncActionResultMethod")
private val immediateActionAwaitMarker = FqName("io.github.composefluent.winrt.runtime.WinRTImmediateActionAwait")
private val actionReference = ClassId.topLevel(FqName("io.github.composefluent.winrt.runtime.WinRTAsyncActionReference"))
private val awaitAction = CallableId(actionResultMethod.parent(), Name.identifier("await"))
private val awaitTemporaryAction = CallableId(actionResultMethod.parent(), Name.identifier("awaitTemporaryAsyncAction"))
private val readDelegateNull = CallableId(delegateGetter.parent(), Name.identifier("isTemporaryDelegateResultNull"))
private val readMutableSize = CallableId(vectorGetter.parent(), Name.identifier("readTemporaryMutableVectorSize"))
private val readViewSize = CallableId(vectorGetter.parent(), Name.identifier("readTemporaryVectorViewSize"))
private val collectionOwners = setOf("kotlin.collections.Collection", "kotlin.collections.MutableCollection",
    "kotlin.collections.List", "kotlin.collections.MutableList")

private fun IrCall.finalGetterReceiver(): IrExpression? {
    val getter = symbol.owner
    val owner = getter.parent as? IrClass ?: return null
    val receiver = arguments.singleOrNull() ?: return null
    if (owner.modality != Modality.FINAL || receiver.type.classOrNull != owner.symbol || superQualifierSymbol != null ||
        getter.correspondingPropertySymbol?.owner?.getter != getter ||
        getter.parameters.singleOrNull()?.kind != IrParameterKind.DispatchReceiver) return null
    return receiver
}

private fun IrCall.temporaryDelegateSlot(): Int? {
    val annotation = symbol.owner.getAnnotation(delegateGetter) ?: return null
    val slot = (annotation.arguments.singleOrNull() as? IrConst)?.value as? Int ?: return null
    return slot.takeIf { it >= 6 }
}

/** Only an immediately consumed result can use the owned interface within the calling apartment. */
internal fun lowerTemporaryProjectionCalls(module: IrModuleFragment, plugin: IrPluginContext) {
    val typeSystem by lazy { IrTypeSystemContextImpl(plugin.irBuiltIns) }
    val noInlineName = FqName("kotlin.native.NoInline")
    val noInline by lazy { plugin.referenceConstructors(ClassId.topLevel(noInlineName)).singleOrNull() }
    module.transformChildrenVoid(object : IrElementTransformerVoidWithContext() {
        override fun visitSimpleFunction(declaration: IrSimpleFunction): IrStatement {
            if (declaration.name.asString() == "invokeTemporaryMiss" && declaration.visibility == DescriptorVisibilities.PRIVATE) {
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
            if (!target.isOperator || target.name.asString() != "invoke" || invoke.arguments.size != 1) return null
            val delegate = get.type.classOrNull?.owner ?: return null
            if (target.parent != delegate) return null
            val receiver = get.finalGetterReceiver() ?: return null
            val slot = get.temporaryDelegateSlot() ?: return null
            val companion = delegate.declarations.filterIsInstance<IrClass>().singleOrNull { it.isCompanion } ?: return null
            val members = companion.declarations.filterIsInstance<IrSimpleFunction>()
            val read = members.singleOrNull {
                it.name.asString() == "__winrtReadTemporaryDelegate" && it.returnType == plugin.irBuiltIns.longType &&
                    it.parameters.size == 3 && it.parameters[2].type == plugin.irBuiltIns.intType
            } ?: return null
            val consume = members.singleOrNull {
                it.name.asString() == "__winrtInvokeTemporary" && it.returnType == invoke.type &&
                    it.parameters.size == 2 && it.parameters[1].type == plugin.irBuiltIns.longType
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

        private fun vectorSize(get: IrCall, call: IrCall): IrExpression? {
            val receiver = get.finalGetterReceiver() ?: return null
            val metadata = get.symbol.owner.getAnnotation(vectorGetter) ?: return null
            val slot = (metadata.arguments[0] as? IrConst)?.value as? Int ?: return null
            val view = (metadata.arguments[1] as? IrConst)?.value as? Boolean ?: return null
            val provider = (metadata.arguments[2] as? IrConst)?.value as? String ?: return null
            if (slot < 6 || '.' !in provider) return null
            val finder = plugin.finderForSource(currentFile)
            val helper = finder.findFunctions(if (view) readViewSize else readMutableSize).singleOrNull() ?: return null
            val receiverClass = helper.owner.parameters.first().type.classOrNull ?: return null
            if (!receiver.type.isSubtypeOfClass(receiverClass)) return null
            val property = FqName(provider)
            val holder = finder.findClass(ClassId.topLevel(property.parent())) ?: return null
            if (holder.owner.kind != org.jetbrains.kotlin.descriptors.ClassKind.OBJECT) return null
            val getter = holder.owner.declarations.filterIsInstance<IrProperty>()
                .singleOrNull { it.name == property.shortName() }?.getter ?: return null
            if (getter.parameters.singleOrNull()?.kind != IrParameterKind.DispatchReceiver ||
                !getter.returnType.isSubtypeOf(helper.owner.parameters.last().type, typeSystem)) return null
            val scope = currentScope?.scope?.scopeOwnerSymbol ?: return null
            val builder = DeclarationIrBuilder(plugin, scope, call.startOffset, call.endOffset)
            return builder.irCall(helper).apply {
                arguments[0] = receiver
                arguments[1] = builder.irInt(slot)
                arguments[2] = builder.irCall(getter.symbol).apply { arguments[0] = builder.irGetObject(holder) }
            }
        }

        private fun immediateActionAwait(call: IrCall): IrExpression? {
            val await = call.symbol.owner
            if (!await.isSuspend || await.fqNameWhenAvailable != awaitAction.asSingleFqName() ||
                await.getAnnotation(immediateActionAwaitMarker) == null) return null
            val checked = call.arguments.singleOrNull() as? IrCall ?: return null
            if (checked.symbol.owner.fqNameWhenAvailable?.asString() != "kotlin.requireNotNull") return null
            val result = checked.arguments.singleOrNull() as? IrCall ?: return null
            val method = result.symbol.owner
            val slot = (method.getAnnotation(actionResultMethod)?.arguments?.singleOrNull() as? IrConst)?.value as? Int
                ?: return null
            val owner = method.parent as? IrClass ?: return null
            val receiver = result.arguments.singleOrNull() ?: return null
            if (slot < 6 || owner.modality != Modality.FINAL || receiver.type.classOrNull != owner.symbol ||
                result.superQualifierSymbol != null || method.parameters.singleOrNull()?.kind != IrParameterKind.DispatchReceiver ||
                !result.type.isNullable()) return null

            // Other await overloads and user extensions must retain their own behavior.
            val finder = plugin.finderForSource(currentFile)
            val action = finder.findClass(actionReference) ?: return null
            val extension = await.parameters.singleOrNull() ?: return null
            if (extension.kind != IrParameterKind.ExtensionReceiver || extension.type.classOrNull != action ||
                extension.type.isNullable() || await.typeParameters.isNotEmpty() || result.type.classOrNull != action ||
                call.type != plugin.irBuiltIns.unitType) return null
            val helper = finder.findFunctions(awaitTemporaryAction).singleOrNull() ?: return null
            val receiverClass = helper.owner.parameters.firstOrNull()?.type?.classOrNull ?: return null
            val declaration = helper.owner
            if (!declaration.isSuspend || declaration.returnType != plugin.irBuiltIns.unitType ||
                declaration.typeParameters.isNotEmpty() || declaration.parameters.size != 2 ||
                declaration.parameters.any { it.kind != IrParameterKind.Regular } ||
                declaration.parameters.first().type.isNullable() ||
                receiverClass.owner.fqNameWhenAvailable?.asString() != "io.github.composefluent.winrt.runtime.IWinRTObject" ||
                declaration.parameters[1].type != plugin.irBuiltIns.intType ||
                !receiver.type.isSubtypeOfClass(receiverClass)
            ) return null
            val scope = currentScope?.scope?.scopeOwnerSymbol ?: return null
            val builder = DeclarationIrBuilder(plugin, scope, call.startOffset, call.endOffset)
            return builder.irCall(helper).apply {
                arguments[0] = receiver
                arguments[1] = builder.irInt(slot)
            }
        }

        private fun delegateNullTest(get: IrCall): IrExpression? {
            // A non-null Kotlin getter may enforce its contract even if a broken
            // ABI implementation returns S_OK and a null pointer.
            if (!get.type.isNullable()) return null
            val slot = get.temporaryDelegateSlot() ?: return null
            val receiver = get.finalGetterReceiver() ?: return null
            val helper = plugin.finderForSource(currentFile).findFunctions(readDelegateNull).singleOrNull() ?: return null
            val receiverClass = helper.owner.parameters.first().type.classOrNull ?: return null
            if (!receiver.type.isSubtypeOfClass(receiverClass)) return null
            val scope = currentScope?.scope?.scopeOwnerSymbol ?: return null
            val builder = DeclarationIrBuilder(plugin, scope, get.startOffset, get.endOffset)
            return builder.irCall(helper).apply {
                arguments[0] = receiver
                arguments[1] = builder.irInt(slot)
            }
        }

        override fun visitTypeOperator(expression: IrTypeOperatorCall): IrExpression {
            val op = super.visitTypeOperator(expression) as IrTypeOperatorCall
            val get = op.argument as? IrCall
            if (op.operator == IrTypeOperator.IMPLICIT_COERCION_TO_UNIT && get != null) {
                delegateNullTest(get)?.let { op.argument = it }
            }
            return op
        }

        // A bare call before a block result, or in a declaration's statement
        // list, discards its value. An escaping call sits inside a return,
        // assignment, argument, or the final expression of a value block.
        private fun lowerDiscarded(statements: MutableList<IrStatement>, end: Int) {
            for (i in 0 until end) {
                val get = statements[i] as? IrCall ?: continue
                delegateNullTest(get)?.let { statements[i] = it }
            }
        }

        private fun operandComparedToNull(call: IrCall): IrExpression? {
            if (call.symbol != plugin.irBuiltIns.eqeqSymbol && call.symbol != plugin.irBuiltIns.eqeqeqSymbol) return null
            val left = call.arguments[0]
            val right = call.arguments[1]
            return when {
                left is IrConst && left.value == null -> right
                right is IrConst && right.value == null -> left
                else -> null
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
                if (invoke.symbol.owner.name.asString() != "invoke" || invoke.arguments.size != 1) return null
                return initializer as? IrGetValue
            }
            val call = expression as? IrCall ?: return null
            (operandComparedToNull(call) as? IrGetValue)?.let { return it }
            val target = call.symbol.owner
            val argument = call.arguments.singleOrNull() ?: return null
            if (target.name.asString() == "not" && target.parent == plugin.irBuiltIns.booleanClass.owner) {
                return immediateLocalOperand(argument)
            }
            if (target.name.asString() != "invoke" || !target.isOperator) return null
            val check = argument as? IrCall ?: return null
            val name = check.symbol.owner.fqNameWhenAvailable?.asString()
            if (check.symbol != plugin.irBuiltIns.checkNotNullSymbol && name != "kotlin.requireNotNull" && name != "kotlin.checkNotNull") return null
            return check.arguments.singleOrNull() as? IrGetValue
        }

        private fun foldTerminalDelegateLocals(statements: MutableList<IrStatement>) {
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
            if (getter.temporaryDelegateSlot() == null || getter.finalGetterReceiver() == null) return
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
            immediateActionAwait(call)?.let { return it }
            (operandComparedToNull(call) as? IrCall)?.let { get -> delegateNullTest(get)?.let { return it } }
            val target = call.symbol.owner
            val size = target.correspondingPropertySymbol?.owner?.name?.asString() == "size" &&
                call.type == plugin.irBuiltIns.intType &&
                (target.parent as? IrClass)?.fqNameWhenAvailable?.asString() in collectionOwners
            if (!size && (!target.isOperator || target.name.asString() != "invoke")) return call
            val check = call.arguments.singleOrNull() as? IrCall ?: return call
            val checkName = check.symbol.owner.fqNameWhenAvailable?.asString()
            val assertion = check.symbol == plugin.irBuiltIns.checkNotNullSymbol && check.origin == IrStatementOrigin.EXCLEXCL
            if (checkName != "kotlin.requireNotNull" && checkName != "kotlin.checkNotNull" && (size || !assertion)) return call
            val get = check.arguments.singleOrNull() as? IrCall ?: return call
            if (!size) return delegateInvocation(get, call, check) ?: call
            val result = vectorSize(get, call) ?: return call
            val scope = currentScope?.scope?.scopeOwnerSymbol ?: return call
            val builder = DeclarationIrBuilder(plugin, scope, check.startOffset, check.endOffset)
            return builder.irCall(check.symbol).apply {
                type = call.type
                origin = check.origin
                typeArguments[0] = call.type
                arguments[0] = result
            }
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
}
