@file:OptIn(org.jetbrains.kotlin.ir.symbols.UnsafeDuringIrConstructionAPI::class)

package io.github.composefluent.winrt.compiler.callsites.lowering

import org.jetbrains.kotlin.backend.common.extensions.IrPluginContext
import org.jetbrains.kotlin.backend.common.lower.DeclarationIrBuilder
import org.jetbrains.kotlin.ir.IrElement
import org.jetbrains.kotlin.ir.IrStatement
import org.jetbrains.kotlin.ir.builders.irBlock
import org.jetbrains.kotlin.ir.builders.irCall
import org.jetbrains.kotlin.ir.builders.irEquals
import org.jetbrains.kotlin.ir.builders.irBoolean
import org.jetbrains.kotlin.ir.builders.irGet
import org.jetbrains.kotlin.ir.builders.irString
import org.jetbrains.kotlin.ir.builders.irTemporary
import org.jetbrains.kotlin.ir.declarations.IrClass
import org.jetbrains.kotlin.ir.declarations.IrFunction
import org.jetbrains.kotlin.ir.declarations.IrModuleFragment
import org.jetbrains.kotlin.ir.declarations.IrSimpleFunction
import org.jetbrains.kotlin.ir.declarations.IrValueDeclaration
import org.jetbrains.kotlin.ir.declarations.IrVariable
import org.jetbrains.kotlin.ir.expressions.IrBlock
import org.jetbrains.kotlin.ir.expressions.IrBlockBody
import org.jetbrains.kotlin.ir.expressions.IrBreakContinue
import org.jetbrains.kotlin.ir.expressions.IrCall
import org.jetbrains.kotlin.ir.expressions.IrConst
import org.jetbrains.kotlin.ir.expressions.IrExpression
import org.jetbrains.kotlin.ir.expressions.IrFunctionExpression
import org.jetbrains.kotlin.ir.expressions.IrGetValue
import org.jetbrains.kotlin.ir.expressions.IrReturn
import org.jetbrains.kotlin.ir.expressions.IrSetValue
import org.jetbrains.kotlin.ir.expressions.IrStatementOrigin
import org.jetbrains.kotlin.ir.expressions.IrTypeOperator
import org.jetbrains.kotlin.ir.expressions.IrTypeOperatorCall
import org.jetbrains.kotlin.ir.expressions.IrWhen
import org.jetbrains.kotlin.ir.expressions.IrWhileLoop
import org.jetbrains.kotlin.ir.types.IrSimpleType
import org.jetbrains.kotlin.ir.types.IrStarProjection
import org.jetbrains.kotlin.ir.types.classOrNull
import org.jetbrains.kotlin.ir.types.defaultType
import org.jetbrains.kotlin.ir.types.makeNullable
import org.jetbrains.kotlin.ir.types.typeOrNull
import org.jetbrains.kotlin.ir.types.typeWith
import org.jetbrains.kotlin.ir.builders.irTry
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

private val witnessRuntime = FqName("io.github.composefluent.winrt.runtime")
private val witnessClassId = ClassId.topLevel(witnessRuntime.child(Name.identifier("WinRTMapResultWitness")))
private val witnessRead = CallableId(witnessRuntime, Name.identifier("readWinRTMapWithPrevious"))
private val mapAdapterId = ClassId.topLevel(witnessRuntime.child(Name.identifier("WinRTReferenceValueAdapter")))
private val mapOwnerId = ClassId.topLevel(witnessRuntime.child(Name.identifier("ComPtr")))
private val selectValues = CallableId(witnessRuntime, Name.identifier("selectWinRTMapValues"))
private val selectOwner = CallableId(witnessRuntime, Name.identifier("selectWinRTMapOwner"))
private val selectType = CallableId(witnessRuntime, Name.identifier("selectPreviousMapType"))
private val selectedRead = CallableId(witnessRuntime, Name.identifier("readSelectedMapWithPrevious"))
private val presenceRead = CallableId(witnessRuntime, Name.identifier("hasNonNullTypedWinRTMapValue"))
private val typedRead = CallableId(witnessRuntime, Name.identifier("readTypedWinRTMap"))
private val runtimeClassAnnotation = witnessRuntime.child(Name.identifier("WindowsRuntimeType"))
private val repeatId = CallableId(FqName("kotlin"), Name.identifier("repeat"))

/** Borrow the caller's existing strong local across a lookup that must return before it can be compared. */
internal fun lowerRetainedMapLookups(module: IrModuleFragment, plugin: IrPluginContext) {
    val builtins = plugin.irBuiltIns
    for (file in module.files) {
        val finder = plugin.finderForSource(file)
        fun helper(name: String) = finder.findFunctions(CallableId(witnessRuntime, Name.identifier(name)))
            .singleOrNull()?.owner?.takeUnless { it.isSuspend }
        val direct by lazy {
            helper("readDirectLiteralWinRTMap")?.takeIf { call ->
                val v = call.typeParameters.singleOrNull()?.symbol?.defaultType ?: return@takeIf false
                call.parameters.map { it.type } == listOf(builtins.mapClass.typeWith(builtins.stringType, v), builtins.stringType) &&
                    call.returnType == v.makeNullable()
            }
        }
        val append by lazy {
            helper("appendLiteralHString")?.takeIf {
                it.typeParameters.isEmpty() && it.returnType == builtins.booleanType &&
                    it.parameters.map { p -> p.type } == listOf(
                        builtins.mutableListClass.typeWith(builtins.stringType), builtins.stringType,
                    )
            }
        }
        val runtime by lazy {
            val witness = finder.findClass(witnessClassId) ?: return@lazy null
            val acquire = helper("acquireWinRTMapResultWitness") ?: return@lazy null
            val release = helper("releaseWinRTMapResultWitness") ?: return@lazy null
            if (acquire.parameters.isNotEmpty() || acquire.returnType != witness.defaultType ||
                release.parameters.singleOrNull()?.type != witness.defaultType || release.returnType != builtins.unitType
            ) return@lazy null
            val helper = finder.findFunctions(witnessRead).singleOrNull()?.owner ?: return@lazy null
            if (helper.typeParameters.size != 2 || helper.parameters.size != 4) return@lazy null
            val key = helper.typeParameters[0].symbol.defaultType
            val value = helper.typeParameters[1].symbol.defaultType
            if (helper.parameters.map { it.type } != listOf(
                    builtins.mapClass.typeWith(key, value), key, value.makeNullable(), witness.defaultType,
                ) || helper.returnType != value.makeNullable()) return@lazy null
            Triple(acquire.symbol, release.symbol, helper.symbol)
        }
        // An older runtime without the complete helper set will
        // continue to use the original four-argument previous-result call.
        val selected by lazy {
            val witness = finder.findClass(witnessClassId)?.defaultType ?: return@lazy null
            val adapter = finder.findClass(mapAdapterId) ?: return@lazy null
            val owner = finder.findClass(mapOwnerId)?.defaultType?.makeNullable() ?: return@lazy null
            val select = finder.findFunctions(selectValues).singleOrNull()?.owner ?: return@lazy null
            val values = select.returnType as? IrSimpleType ?: return@lazy null
            if (select.typeParameters.isNotEmpty() || select.parameters.singleOrNull()?.type != builtins.anyNType ||
                values.classOrNull != adapter || values != values.makeNullable() ||
                values.arguments.singleOrNull() !is IrStarProjection
            ) return@lazy null
            val resolve = finder.findFunctions(selectOwner).singleOrNull()?.owner ?: return@lazy null
            if (resolve.typeParameters.isNotEmpty() || resolve.parameters.map { it.type } != listOf(builtins.anyNType, values) ||
                resolve.returnType != owner
            ) return@lazy null
            val type = finder.findFunctions(selectType).singleOrNull()?.owner ?: return@lazy null
            val expected = type.returnType as? IrSimpleType ?: return@lazy null
            if (type.typeParameters.isNotEmpty() || type.parameters.singleOrNull()?.type != values ||
                expected.classOrNull != builtins.kClassClass || expected != expected.makeNullable() ||
                expected.arguments.singleOrNull() !is IrStarProjection
            ) return@lazy null
            val read = finder.findFunctions(selectedRead).singleOrNull()?.owner ?: return@lazy null
            if (!read.isInline || read.typeParameters.size != 2 ||
                read.isSuspend || resolve.isSuspend || select.isSuspend || type.isSuspend
            ) return@lazy null
            val key = read.typeParameters[0].symbol.defaultType
            val value = read.typeParameters[1].symbol.defaultType
            if (read.parameters.map { it.type } != listOf(
                    builtins.mapClass.typeWith(key, value), key, value.makeNullable(), witness, values, owner, expected,
                ) || read.returnType != value.makeNullable()
            ) return@lazy null
            val ordinary = finder.findFunctions(typedRead).singleOrNull()?.owner?.takeIf { call ->
                if (!call.isInline || call.isSuspend || call.typeParameters.size != 2) return@takeIf false
                val k = call.typeParameters[0].symbol.defaultType
                val v = call.typeParameters[1].symbol.defaultType
                call.parameters.map { it.type } == listOf(builtins.mapClass.typeWith(k, v), k, values, owner, expected) &&
                    call.returnType == v.makeNullable()
            }
            val presence = finder.findFunctions(presenceRead).singleOrNull()?.owner?.takeIf { call ->
                if (!call.isInline || call.isSuspend || call.typeParameters.size != 2) return@takeIf false
                val k = call.typeParameters[0].symbol.defaultType
                val v = call.typeParameters[1].symbol.defaultType
                call.parameters.map { it.type } == listOf(builtins.mapClass.typeWith(k, v), k, values, owner) &&
                    call.returnType == builtins.booleanType
            }
            // The entire literal extension is optional, including for old runtime klibs.
            val address = finder.findClass(ClassId.topLevel(witnessRuntime.child(Name.identifier("RawAddress"))))?.defaultType
            val cache = helper("cachedLiteralHString")?.takeIf {
                it.typeParameters.isEmpty() && it.parameters.map { p -> p.type } == listOf(owner, builtins.stringType) &&
                    it.returnType == address
            }
            fun literal(name: String, base: IrSimpleFunction?) = helper(name)?.takeIf { call ->
                if (cache == null || base == null || !call.isInline || call.typeParameters.size != 2) return@takeIf false
                val k = call.typeParameters[0].symbol.defaultType
                val v = call.typeParameters[1].symbol.defaultType
                val prefix = listOf(builtins.mapClass.typeWith(k, v), k)
                val rest = when (base) {
                    read -> listOf(v.makeNullable(), witness, values, owner, expected)
                    presence -> listOf(values, owner)
                    else -> listOf(values, owner, expected)
                }
                call.parameters.map { it.type } == prefix + rest + address &&
                    call.returnType == (if (base == presence) builtins.booleanType else v.makeNullable())
            }
            SelectedMapLookup(select, resolve, type, read, ordinary, presence, cache,
                literal("readLiteralMapWithPrevious", read), literal("readLiteralWinRTMap", ordinary),
                literal("hasLiteralWinRTMapValue", presence))
        }
        file.acceptChildrenVoid(object : IrVisitorVoid() {
            override fun visitElement(element: IrElement) = element.acceptChildrenVoid(this)

            override fun visitSimpleFunction(declaration: IrSimpleFunction) {
                declaration.acceptChildrenVoid(this)
                val body = declaration.body as? IrBlockBody ?: return
                if (declaration.isSuspend) return
                for (index in body.statements.indices) {
                    val loop = body.statements[index] as? IrExpression ?: continue
                    val statements: List<IrStatement>
                    val iterationIndex: IrValueDeclaration?
                    when (loop) {
                        is IrCall -> {
                            if (loop.symbol.owner.fqNameWhenAvailable != repeatId.asSingleFqName() ||
                                loop.symbol !in finder.findFunctions(repeatId) || loop.arguments.size != 2 ||
                                ((loop.arguments[0] as? IrConst)?.value as? Int ?: 0) < 2) continue
                            val action = (loop.arguments[1] as? IrFunctionExpression)?.function ?: continue
                            statements = (action.body as? IrBlockBody)?.statements ?: continue
                            iterationIndex = action.parameters.singleOrNull() ?: continue
                        }
                        is IrWhileLoop -> {
                            statements = (loop.body as? IrBlock)?.statements ?: continue
                            iterationIndex = null
                        }
                        else -> continue
                    }
                    val match = matchRetainedLookup(plugin, statements, iterationIndex)
                    if (match == null) {
                        if (loop is IrCall) selected?.lowerOrdinaryReads(plugin, declaration, body, index, loop)
                        continue
                    }
                    // A top-level loop in this activation executes at most once. There is no
                    // incoming old value when repeat's index==0 shortcut skips the first comparison.
                    if (body.statements.take(index).none { it === match.previous } ||
                        !match.hasPrivatePrevious(declaration)) continue
                    val (acquire, release, helper) = runtime ?: continue
                    val builder = DeclarationIrBuilder(plugin, declaration.symbol, loop.startOffset, loop.endOffset)
                    body.statements[index] = builder.irBlock(resultType = loop.type) {
                        val get = match.get
                        // Read only immutable receiver fields before a nonempty
                        // repeat. Only literal strings can move with them.
                        val receiver = (get.arguments[0] as? IrGetValue)?.symbol?.owner
                        val bind = if (loop is IrCall && receiver != null &&
                            (receiver in declaration.parameters || receiver is IrVariable && !receiver.isVar &&
                                receiver.initializer != null && body.statements.take(index).any { it === receiver })
                        ) selected else null
                        val literal = get.literalString()
                        val fast = bind?.literalPrevious?.takeIf { literal != null }
                        val read = irCall(fast?.symbol ?: bind?.read?.symbol ?: helper).apply {
                            type = get.type
                            typeArguments[0] = builtins.stringType
                            typeArguments[1] = match.valueType
                            arguments[0] = get.arguments[0]
                            arguments[1] = get.arguments[1]
                            arguments[2] = irGet(match.previous)
                        }
                        if (bind != null && receiver != null) {
                            val values = irTemporary(irCall(bind.values.symbol).apply {
                                arguments[0] = irGet(receiver)
                            }, "mapValues")
                            val owner = irTemporary(irCall(bind.owner.symbol).apply {
                                arguments[0] = irGet(receiver)
                                arguments[1] = irGet(values)
                            }, "mapOwner")
                            val expected = irTemporary(irCall(bind.type.symbol).apply {
                                arguments[0] = irGet(values)
                            }, "mapClass")
                            read.arguments[4] = irGet(values)
                            read.arguments[5] = irGet(owner)
                            read.arguments[6] = irGet(expected)
                            if (fast != null) {
                                val handle = irTemporary(irCall(checkNotNull(bind.cache).symbol).apply {
                                    arguments[0] = irGet(owner)
                                    arguments[1] = irString(checkNotNull(literal))
                                }, "mapKey")
                                read.arguments[7] = irGet(handle)
                            }
                        }
                        val witness = irTemporary(irCall(acquire), "mapResultWitness")
                        read.arguments[3] = irGet(witness)
                        if (match.current == null) match.assignment.value = read else match.current.initializer = read
                        +irTry(loop.type, loop, emptyList(), irCall(release).apply { arguments[0] = irGet(witness) })
                    }
                }
            }
        })
        // Direct checks and loops without an invariant receiver. Kotlin represents
        // != as Boolean.not(eqeq(...)), so the outer not stays intact.
        file.transformChildrenVoid(object : IrElementTransformerVoid() {
            override fun visitCall(expression: IrCall): IrExpression {
                val checked = expression.nullCheckedGet(plugin)
                val get = checked ?: expression
                val literal = get.literalString()
                val receiver = get.arguments.firstOrNull() ?: return super.visitCall(expression)
                val builder = DeclarationIrBuilder(plugin, file.symbol, expression.startOffset, expression.endOffset)
                if (literal != null && get.symbol.owner.name.asString() == "add" &&
                    get.symbol.owner.parent === builtins.mutableListClass.owner && get.superQualifierSymbol == null &&
                    receiver.type == builtins.mutableListClass.typeWith(builtins.stringType) &&
                    get.type == builtins.booleanType && checked == null
                ) {
                    val target = append ?: return super.visitCall(expression)
                    get.transformChildrenVoid(this)
                    return builder.irCall(target.symbol).apply {
                        arguments[0] = get.arguments[0]
                        arguments[1] = get.arguments[1]
                    }
                }
                if (checked == null && literal == null || get.symbol.owner.name.asString() != "get")
                    return super.visitCall(expression)
                val value = projectedMapValueType(plugin, get, receiver.type) ?: return super.visitCall(expression)
                if (checked == null && literal != null) {
                    direct?.let { target ->
                        get.transformChildrenVoid(this)
                        return builder.irCall(target.symbol).apply {
                            type = get.type
                            typeArguments[0] = value
                            arguments[0] = get.arguments[0]
                            arguments[1] = get.arguments[1]
                        }
                    }
                }
                val bind = selected ?: return super.visitCall(expression)
                val fast = if (literal == null) null else if (checked == null) bind.literalRead else bind.literalPresence
                val target = fast ?: (if (checked != null) bind.presence else null) ?: return super.visitCall(expression)
                get.transformChildrenVoid(this)
                return builder.irBlock(resultType = expression.type) {
                    val map = irTemporary(get.arguments[0]!!, "map")
                    val key = irTemporary(get.arguments[1]!!, "key")
                    val adapter = irTemporary(irCall(bind.values.symbol).apply { arguments[0] = irGet(map) })
                    val owner = irTemporary(irCall(bind.owner.symbol).apply {
                        arguments[0] = irGet(map)
                        arguments[1] = irGet(adapter)
                    })
                    val call = irCall(target.symbol).apply {
                        type = expression.type
                        typeArguments[0] = builtins.stringType
                        typeArguments[1] = value
                        arguments[0] = irGet(map)
                        arguments[1] = irGet(key)
                        arguments[2] = irGet(adapter)
                        arguments[3] = irGet(owner)
                        if (checked == null) arguments[4] = irCall(bind.type.symbol).apply { arguments[0] = irGet(adapter) }
                        if (fast != null) arguments[arguments.size - 1] = irCall(checkNotNull(bind.cache).symbol).apply {
                            arguments[0] = irGet(owner)
                            arguments[1] = irGet(key)
                        }
                    }
                    +(if (checked == null) call else irEquals(call, irBoolean(false)))
                }
            }
        })
    }
}

private fun IrCall.nullCheckedGet(plugin: IrPluginContext): IrCall? {
    if (symbol != plugin.irBuiltIns.eqeqSymbol) return null
    return when {
        arguments[1].isNullConstant() -> arguments[0]
        arguments[0].isNullConstant() -> arguments[1]
        else -> null
    } as? IrCall
}

private fun IrCall.literalString(): String? =
    if (arguments.size == 2) ((arguments[1] as? IrConst)?.value as? String)?.takeIf { it.isNotEmpty() } else null

private class SelectedMapLookup(
    val values: IrSimpleFunction,
    val owner: IrSimpleFunction,
    val type: IrSimpleFunction,
    val read: IrSimpleFunction,
    val ordinary: IrSimpleFunction?,
    val presence: IrSimpleFunction?,
    val cache: IrSimpleFunction?,
    val literalPrevious: IrSimpleFunction?,
    val literalRead: IrSimpleFunction?,
    val literalPresence: IrSimpleFunction?,
)

/** Resolve immutable receiver fields once. Nested declarations may outlive this invocation. */
private fun SelectedMapLookup.lowerOrdinaryReads(
    plugin: IrPluginContext,
    declaration: IrSimpleFunction,
    body: IrBlockBody,
    index: Int,
    loop: IrCall,
) {
    val readMap = ordinary ?: return
    val action = (loop.arguments[1] as? IrFunctionExpression)?.function ?: return
    val initialized = body.statements.take(index).filterIsInstance<IrVariable>()
        .filterTo(mutableSetOf()) { !it.isVar && it.initializer != null }
    val builder = DeclarationIrBuilder(plugin, declaration.symbol, loop.startOffset, loop.endOffset)
    val locals = mutableMapOf<IrValueDeclaration, Triple<IrVariable, IrVariable, Lazy<IrVariable>>>()
    val handles = mutableMapOf<Pair<IrValueDeclaration, String>, IrVariable>()
    val select = values.symbol
    val resolve = owner.symbol
    val selectClass = type.symbol
    val prepared = builder.irBlock(resultType = loop.type) {
        action.body?.transformChildrenVoid(object : IrElementTransformerVoid() {
            override fun visitFunction(declaration: IrFunction): IrStatement = declaration
            override fun visitClass(declaration: IrClass): IrStatement = declaration

            override fun visitCall(expression: IrCall): IrExpression {
                val checked = if (presence != null) expression.nullCheckedGet(plugin) else null
                val get = checked ?: expression
                if (get.symbol.owner.name.asString() != "get") return super.visitCall(expression)
                val receiver = (get.arguments.firstOrNull() as? IrGetValue)
                    ?.symbol?.owner ?: return super.visitCall(expression)
                if (receiver !in declaration.parameters && receiver !in initialized) return super.visitCall(expression)
                val value = projectedMapValueType(plugin, get, receiver.type) ?: return super.visitCall(expression)
                get.transformChildrenVoid(this)
                val (adapter, owner, expected) = locals.getOrPut(receiver) {
                    // Never move a dynamic key evaluation, call reservation or result out of the loop.
                    val adapterLocal = irTemporary(irCall(select).apply {
                        arguments[0] = irGet(receiver)
                    }, "mapValues")
                    val pointerOwner = irTemporary(irCall(resolve).apply {
                        arguments[0] = irGet(receiver)
                        arguments[1] = irGet(adapterLocal)
                    }, "mapOwner")
                    val mapClass = lazy {
                        irTemporary(irCall(selectClass).apply {
                            arguments[0] = irGet(adapterLocal)
                        }, "mapClass")
                    }
                    Triple(adapterLocal, pointerOwner, mapClass)
                }
                val literal = get.literalString()
                val fast = if (literal == null) null else if (checked == null) literalRead else literalPresence
                val target = fast ?: if (checked == null) readMap else checkNotNull(presence)
                val handle = if (fast == null) null else handles.getOrPut(receiver to checkNotNull(literal)) {
                    irTemporary(irCall(checkNotNull(cache).symbol).apply {
                        arguments[0] = irGet(owner)
                        arguments[1] = irString(literal)
                    }, "mapKey")
                }
                val call = irCall(target.symbol).apply {
                    type = expression.type
                    typeArguments[0] = plugin.irBuiltIns.stringType
                    typeArguments[1] = value
                    arguments[0] = get.arguments[0]
                    arguments[1] = get.arguments[1]
                    arguments[2] = irGet(adapter)
                    arguments[3] = irGet(owner)
                    if (checked == null) arguments[4] = irGet(expected.value)
                    if (handle != null) arguments[arguments.size - 1] = irGet(handle)
                }
                return if (checked == null) call else irEquals(call, irBoolean(false))
            }
        })
        +loop
    }
    if (locals.isNotEmpty()) body.statements[index] = prepared
}

private class RetainedLookup(
    val get: IrCall,
    val current: IrVariable?,
    val previous: IrVariable,
    val priorRead: IrGetValue?,
    val assignment: IrSetValue,
    val valueType: org.jetbrains.kotlin.ir.types.IrType,
) {
    // Exclude other reads/writes, including captures in nested functions, finally
    // blocks and reentrant callbacks. Only the actual caller can commit its pair.
    fun hasPrivatePrevious(owner: IrFunction): Boolean {
        var confined = true
        owner.acceptChildrenVoid(object : IrVisitorVoid() {
            override fun visitElement(element: IrElement) {
                if (!confined) return
                if (priorRead != null && element is IrGetValue && element.symbol == previous.symbol && element !== priorRead ||
                    element is IrSetValue && element.symbol == previous.symbol && element !== assignment) confined = false
                else element.acceptChildrenVoid(this)
            }
        })
        return confined
    }
}

private fun projectedMapValueType(
    plugin: IrPluginContext,
    get: IrCall,
    receiverType: org.jetbrains.kotlin.ir.types.IrType,
): org.jetbrains.kotlin.ir.types.IrType? {
    val builtins = plugin.irBuiltIns
    val mapType = receiverType as? IrSimpleType ?: return null
    val valueType = mapType.arguments.getOrNull(1)?.typeOrNull ?: return null
    val valueClass = valueType.classOrNull?.owner ?: return null
    val annotation = valueClass.getAnnotation(runtimeClassAnnotation) ?: return null
    if (((annotation.arguments.firstOrNull() as? IrConst)?.value as? String)?.startsWith("rc(") != true ||
        mapType.arguments.firstOrNull()?.typeOrNull != builtins.stringType ||
        mapType.classOrNull !in setOf(builtins.mapClass, builtins.mutableMapClass) ||
        get.symbol.owner.parent !== mapType.classOrNull?.owner || get.symbol.owner.name.asString() != "get" ||
        !get.symbol.owner.isOperator || get.superQualifierSymbol != null || get.arguments.size != 2 ||
        get.type != valueType.makeNullable()) return null
    return valueType
}

private fun matchRetainedLookup(
    plugin: IrPluginContext,
    statements: List<IrStatement>,
    iterationIndex: IrValueDeclaration?,
): RetainedLookup? {
    // A last-result loop can borrow the assignment target until its RHS
    // completes. The caller may read the final result after the loop.
    if (statements.size == 1 && iterationIndex != null) {
        val assignment = statements.single() as? IrSetValue ?: return null
        val previous = assignment.symbol.owner as? IrVariable ?: return null
        val get = assignment.value as? IrCall ?: return null
        val map = get.arguments.firstOrNull()?.localRead()?.symbol?.owner ?: return null
        if (map is IrVariable && map.isVar || !previous.isVar || !previous.initializer.isNullConstant() || previous.type != get.type) return null
        val value = projectedMapValueType(plugin, get, map.type) ?: return null
        return RetainedLookup(get, null, previous, null, assignment, value)
    }
    if (statements.size != 3) return null
    val current = statements[0] as? IrVariable ?: return null
    val get = current.initializer as? IrCall ?: return null
    val conditional = statements[1] as? IrWhen ?: return null
    val branch = conditional.branches.singleOrNull() ?: return null
    val assignment = statements[2] as? IrSetValue ?: return null
    val previous = assignment.symbol.owner as? IrVariable ?: return null
    if (current.isVar || !previous.isVar || !previous.initializer.isNullConstant() ||
        previous.type != current.type || assignment.value.localRead()?.symbol != current.symbol) return null

    val map = get.arguments.firstOrNull()?.localRead()?.symbol?.owner ?: return null
    if (map is IrVariable && map.isVar) return null
    val valueType = projectedMapValueType(plugin, get, map.type) ?: return null
    if (current.type != get.type) return null

    // The comparison is unconditional, except that a null result cannot identify a
    // wrapper and index zero in stdlib repeat has no previous result. No arbitrary
    // application call, exception handler or alternate loop exit precedes the commit.
    val priorRead = previousReadInComparison(plugin, branch.condition, current, previous, iterationIndex) ?: return null
    var maySkipCommit = false
    branch.result.accept(object : IrVisitorVoid() {
        override fun visitElement(element: IrElement) {
            when (element) {
                is IrBreakContinue, is IrReturn, is IrFunction -> maySkipCommit = true
                else -> element.acceptChildrenVoid(this)
            }
        }
    }, null)
    if (maySkipCommit) return null
    return RetainedLookup(get, current, previous, priorRead, assignment, valueType)
}

private fun IrExpression?.localRead(): IrGetValue? = when {
    this is IrGetValue -> this
    this is IrTypeOperatorCall && operator == IrTypeOperator.IMPLICIT_CAST -> argument.localRead()
    else -> null
}

private fun IrExpression?.isNullConstant(): Boolean = this is IrConst && value == null

private fun previousReadInComparison(
    plugin: IrPluginContext,
    condition: IrExpression,
    current: IrVariable,
    previous: IrVariable,
    iterationIndex: IrValueDeclaration?,
): IrGetValue? {
    val builtins = plugin.irBuiltIns
    if (condition is IrCall && condition.symbol == builtins.eqeqeqSymbol) {
        val a = condition.arguments[0].localRead()
        val b = condition.arguments[1].localRead()
        if (a?.symbol == current.symbol && b?.symbol == previous.symbol) return b
        if (b?.symbol == current.symbol && a?.symbol == previous.symbol) return a
        return null
    }
    val whenExpr = condition as? IrWhen ?: return null
    if (whenExpr.branches.size != 2) return null
    val (first, last) = whenExpr.branches
    if ((last.condition as? IrConst)?.value != true) return null
    val guard = first.condition as? IrCall ?: return null
    val rest = when (whenExpr.origin) {
        IrStatementOrigin.ANDAND -> {
            val comparison = guard.arguments.singleOrNull() as? IrCall ?: return null
            if (guard.symbol.owner.name.asString() != "not" || guard.symbol.owner.parent !== builtins.booleanClass.owner ||
                comparison.symbol != builtins.eqeqSymbol || comparison.arguments[0].localRead()?.symbol != current.symbol ||
                !comparison.arguments[1].isNullConstant() || (last.result as? IrConst)?.value != false) return null
            first.result
        }
        IrStatementOrigin.OROR -> {
            if (iterationIndex == null || guard.symbol != builtins.eqeqSymbol ||
                guard.arguments[0].localRead()?.symbol != iterationIndex.symbol ||
                (guard.arguments[1] as? IrConst)?.value != 0 || (first.result as? IrConst)?.value != true) return null
            last.result
        }
        else -> return null
    }
    return previousReadInComparison(plugin, rest, current, previous, iterationIndex)
}
