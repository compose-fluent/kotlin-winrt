@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")
@file:OptIn(org.jetbrains.kotlin.ir.symbols.UnsafeDuringIrConstructionAPI::class)

package io.github.composefluent.winrt.compiler.callsites.lowering

import org.jetbrains.kotlin.backend.common.IrElementTransformerVoidWithContext
import org.jetbrains.kotlin.backend.common.extensions.IrPluginContext
import org.jetbrains.kotlin.backend.common.lower.DeclarationIrBuilder
import org.jetbrains.kotlin.backend.common.lower.ClosureAnnotator
import org.jetbrains.kotlin.descriptors.DescriptorVisibilities
import org.jetbrains.kotlin.ir.builders.declarations.buildField
import org.jetbrains.kotlin.ir.builders.declarations.buildProperty
import org.jetbrains.kotlin.ir.builders.declarations.addGetter
import org.jetbrains.kotlin.ir.builders.irBlockBody
import org.jetbrains.kotlin.ir.builders.irReturn
import org.jetbrains.kotlin.ir.builders.irCall
import org.jetbrains.kotlin.ir.builders.irCallWithSubstitutedType
import org.jetbrains.kotlin.ir.builders.irGetField
import org.jetbrains.kotlin.ir.builders.irImplicitCast
import org.jetbrains.kotlin.ir.builders.irString
import org.jetbrains.kotlin.ir.builders.irVararg
import org.jetbrains.kotlin.ir.declarations.IrClass
import org.jetbrains.kotlin.ir.declarations.IrProperty
import org.jetbrains.kotlin.ir.builders.irGetObject
import org.jetbrains.kotlin.ir.builders.irNull
import org.jetbrains.kotlin.ir.types.makeNullable
import org.jetbrains.kotlin.ir.declarations.IrDeclaration
import org.jetbrains.kotlin.ir.declarations.IrDeclarationOrigin
import org.jetbrains.kotlin.ir.declarations.IrField
import org.jetbrains.kotlin.ir.declarations.IrFile
import org.jetbrains.kotlin.ir.declarations.IrFunction
import org.jetbrains.kotlin.ir.declarations.IrParameterKind
import org.jetbrains.kotlin.ir.declarations.IrSimpleFunction
import org.jetbrains.kotlin.ir.declarations.IrTypeParameter
import org.jetbrains.kotlin.ir.declarations.createExpressionBody
import org.jetbrains.kotlin.ir.expressions.IrConstructorCall
import org.jetbrains.kotlin.ir.expressions.IrCall
import org.jetbrains.kotlin.ir.expressions.IrExpression
import org.jetbrains.kotlin.ir.expressions.IrFunctionAccessExpression
import org.jetbrains.kotlin.ir.expressions.IrFunctionExpression
import org.jetbrains.kotlin.ir.expressions.IrGetEnumValue
import org.jetbrains.kotlin.ir.expressions.IrRichFunctionReference
import org.jetbrains.kotlin.ir.expressions.IrTypeOperatorCall
import org.jetbrains.kotlin.ir.expressions.IrTypeOperator
import org.jetbrains.kotlin.ir.expressions.IrStatementOrigin
import org.jetbrains.kotlin.ir.expressions.impl.IrFunctionExpressionImpl
import org.jetbrains.kotlin.ir.symbols.IrClassSymbol
import org.jetbrains.kotlin.ir.symbols.IrEnumEntrySymbol
import org.jetbrains.kotlin.ir.symbols.IrSimpleFunctionSymbol
import org.jetbrains.kotlin.ir.symbols.IrTypeParameterSymbol
import org.jetbrains.kotlin.ir.types.IrSimpleType
import org.jetbrains.kotlin.ir.types.IrType
import org.jetbrains.kotlin.ir.types.classFqName
import org.jetbrains.kotlin.ir.types.classOrNull
import org.jetbrains.kotlin.ir.util.isNullable
import org.jetbrains.kotlin.ir.types.typeWith
import org.jetbrains.kotlin.ir.types.typeOrNull
import org.jetbrains.kotlin.ir.types.IrTypeSubstitutor
import org.jetbrains.kotlin.ir.expressions.impl.IrGetEnumValueImpl
import org.jetbrains.kotlin.ir.util.constructors
import org.jetbrains.kotlin.ir.util.defaultType
import org.jetbrains.kotlin.ir.util.fqNameWhenAvailable
import org.jetbrains.kotlin.ir.util.patchDeclarationParents
import org.jetbrains.kotlin.name.CallableId
import org.jetbrains.kotlin.name.ClassId
import org.jetbrains.kotlin.name.FqName
import org.jetbrains.kotlin.name.Name

private const val RUNTIME_PACKAGE = "io.github.composefluent.winrt.runtime"

internal fun IrSimpleFunction.isDirectEventArgumentsCall(): Boolean {
    val method = name.asString()
    return (method == "asFlow" || method == "awaitOnce") && parameters.size == 1 &&
        parameters[0].kind == IrParameterKind.ExtensionReceiver &&
        fqNameWhenAvailable?.asString() == "$RUNTIME_PACKAGE.$method" &&
        parameters[0].type.classFqName?.asString() == "$RUNTIME_PACKAGE.WinRTEvent"
}

/**
 * Lowers WinRT delegate SAM values before Kotlin's ordinary SAM lowering.
 * Generated closed delegates carry an adapter with object-owned CCW storage.
 * Generic declarations additionally need a descriptor composed from IR arguments.
 */
internal fun lowerWinRTGenericDelegateSamReferences(
    files: Iterable<IrFile>,
    pluginContext: IrPluginContext,
    guidSignaturesByKotlinClass: Map<String, String>,
): Map<IrCall, FreshDelegateAdapter> {
    val freshAdapters = mutableMapOf<IrCall, FreshDelegateAdapter>()
    val descriptorFields = mutableMapOf<Pair<IrFile, WinRTDelegateDescriptorShape>, IrField>()
    val closures = mutableMapOf<IrFile, ClosureAnnotator>()
    val singletonDelegates = mutableMapOf<IrFile, MutableList<IrProperty>>()
    files.transformProjectionFiles(
        object : IrElementTransformerVoidWithContext() {
            override fun visitCall(expression: IrCall): IrExpression {
                if (expression.symbol.owner.isDirectEventArgumentsCall()) {
                    val call = super.visitCall(expression) as IrCall
                    val scope = currentScope?.scope?.scopeOwnerSymbol ?: return call
                    return lowerEventArguments(call, DeclarationIrBuilder(pluginContext, scope,
                        call.startOffset, call.endOffset), pluginContext, currentFile,
                        guidSignaturesByKotlinClass, descriptorFields) ?: call
                }
                // The bootstrap and full plugins can run this lowering on the same
                // module. An existing adapter owns its SAM; revisiting that argument
                // would nest wrappers and duplicate a hoisted singleton's signature.
                val annotation = expression.type.classOrNull?.owner?.annotations?.singleOrNull {
                    it.type.classFqName?.asString() == WINRT_DELEGATE_TYPE_ANNOTATION_FQ_NAME
                }
                if (annotation == null) return super.visitCall(expression)
                val calledName = expression.symbol.owner.fqNameWhenAvailable?.asString()
                if (annotation.stringArgument("adapterFunction") == calledName ||
                    annotation.stringArgument("inlineAdapterFunction") == calledName) return expression
                return super.visitCall(expression)
            }

            override fun visitRichFunctionReference(expression: IrRichFunctionReference): IrExpression {
                val transformed = super.visitRichFunctionReference(expression) as IrRichFunctionReference
                return lowerGenericDelegateSamValue(
                    delegateType = transformed.type as? IrSimpleType ?: return transformed,
                    callback = transformed,
                    samValue = transformed,
                    pluginContext = pluginContext,
                    guidSignaturesByKotlinClass = guidSignaturesByKotlinClass,
                    descriptorFields = descriptorFields,
                    closures = closures,
                    singletonDelegates = singletonDelegates,
                    freshAdapters = freshAdapters,
                    scopeOwner = currentScope?.scope?.scopeOwnerSymbol ?: return transformed,
                ) ?: transformed
            }

            override fun visitTypeOperator(expression: IrTypeOperatorCall): IrExpression {
                val transformed = super.visitTypeOperator(expression) as IrTypeOperatorCall
                if (transformed.operator != IrTypeOperator.SAM_CONVERSION) return transformed
                val delegateType = transformed.type as? IrSimpleType ?: return transformed
                return lowerGenericDelegateSamValue(
                    delegateType = delegateType,
                    callback = transformed.argument,
                    samValue = transformed,
                    pluginContext = pluginContext,
                    guidSignaturesByKotlinClass = guidSignaturesByKotlinClass,
                    descriptorFields = descriptorFields,
                    closures = closures,
                    singletonDelegates = singletonDelegates,
                    freshAdapters = freshAdapters,
                    scopeOwner = currentScope?.scope?.scopeOwnerSymbol ?: return transformed,
                ) ?: transformed
            }
        },
    )
    // Do not visit the moved SAM again while transforming this file.
    singletonDelegates.forEach { (file, properties) -> file.declarations.addAll(properties) }
    return freshAdapters
}

// Reuse the public factory overload, including its cancellation and reentrant
// removal protocol. The closed descriptor and its TYPE_HANDLE reads live in
// the consumer file, visible to projection demand collection on both targets.
private fun lowerEventArguments(
    call: IrCall,
    builder: DeclarationIrBuilder,
    pluginContext: IrPluginContext,
    file: IrFile,
    signatures: Map<String, String>,
    fields: MutableMap<Pair<IrFile, WinRTDelegateDescriptorShape>, IrField>,
): IrExpression? {
    val method = call.symbol.owner
    val receiver = method.parameters.single().type as? IrSimpleType ?: return null
    val delegate = receiver.arguments.singleOrNull()?.typeOrNull?.classOrNull ?: return null
    val types = call.typeArguments.map { it ?: return null }
    val factoryName = when (delegate.owner.fqNameWhenAvailable?.asString()) {
        "windows.foundation.EventHandler" -> if (types.requiresEventArgument()) {
            "winRTRequiredEventHandlerFactory"
        } else "winRTEventHandlerFactory"
        "windows.foundation.TypedEventHandler" -> if (types.requiresEventArgument()) {
            "winRTRequiredTypedEventHandlerFactory"
        } else "winRTTypedEventHandlerFactory"
        else -> return null
    }
    if (types.size != delegate.owner.typeParameters.size) return null
    val factory = resolveAdapterFunction(pluginContext, "$RUNTIME_PACKAGE.$factoryName", file) ?: return null
    val target = pluginContext.findFunctions(CallableId(FqName(RUNTIME_PACKAGE), method.name), file)
        .singleOrNull {
            val parameters = it.owner.parameters
            it.owner.typeParameters.size == 2 && parameters.size == 2 &&
                parameters[0].type.classOrNull == receiver.classOrNull &&
                parameters[1].type.classFqName?.asString() == "kotlin.Function1"
        } ?: return null
    val descriptor = closedDelegateDescriptor(delegate.owner, types, builder, pluginContext, file, signatures, fields)
        ?: return null
    return builder.irCallWithSubstitutedType(target, listOf(delegate.typeWith(types), types.last())).apply {
        arguments[0] = call.arguments[0]
        arguments[1] = builder.irCallWithSubstitutedType(factory, types).apply { arguments[0] = descriptor }
    }
}

// Keep the IID and cached descriptor independent of Kotlin nullability. The
// adapter checks the decoded argument before it can cross an erased SAM bridge.
private fun List<IrType>.requiresEventArgument(): Boolean =
    isNotEmpty() && !last().isNullable() && last().classFqName?.shortName()?.asString()?.endsWith("EventArgs") == true

private fun lowerGenericDelegateSamValue(
    delegateType: IrSimpleType,
    callback: IrExpression,
    samValue: IrExpression,
    pluginContext: IrPluginContext,
    guidSignaturesByKotlinClass: Map<String, String>,
    descriptorFields: MutableMap<Pair<IrFile, WinRTDelegateDescriptorShape>, IrField>,
    closures: MutableMap<IrFile, ClosureAnnotator>,
    singletonDelegates: MutableMap<IrFile, MutableList<IrProperty>>,
    scopeOwner: org.jetbrains.kotlin.ir.symbols.IrSymbol,
    freshAdapters: MutableMap<IrCall, FreshDelegateAdapter>,
): IrExpression? {
    val delegateClass = delegateType.classOrNull?.owner ?: return null
    val annotation = delegateClass.annotations
        .filterIsInstance<IrConstructorCall>()
        .singleOrNull { it.type.classFqName?.asString() == WINRT_DELEGATE_TYPE_ANNOTATION_FQ_NAME }
        ?: return null
    val adapterFunctionName = annotation.stringArgument("adapterFunction")
        .takeIf(String::isNotBlank)
        ?: return null
    val genericInterfaceIid = annotation.stringArgument("genericInterfaceIid")
    if (genericInterfaceIid.isBlank()) {
        if (delegateClass.typeParameters.isNotEmpty()) return null
        val fromFile = (scopeOwner.owner as? IrDeclaration)?.containingFile() ?: return null
        val adapter = resolveRuntimeFunction(pluginContext, adapterFunctionName, fromFile) ?: return null
        val parameter = adapter.owner.parameters.singleOrNull { it.kind == IrParameterKind.Regular } ?: return null
        val builder = DeclarationIrBuilder(pluginContext, scopeOwner, callback.startOffset, callback.endOffset)
        var call = builder.irCall(adapter).apply {
            arguments[adapter.owner.parameters.indexOf(parameter)] = samValue
        }
        // Only an actual lambda has identity equality. Bound/unbound callable
        // references retain the backend's SAM adapter and equality semantics.
        val lambda = when (callback) {
            is IrFunctionExpression -> callback.function
            is IrRichFunctionReference -> callback.invokeFunction.takeIf {
                callback.origin == IrStatementOrigin.LAMBDA &&
                    callback.reflectionTargetSymbol == null && callback.boundValues.isEmpty()
            }
            else -> null
        }
        val inlineName = annotation.stringArgument("inlineAdapterFunction")
        if (lambda != null && inlineName.isNotBlank()) {
            val inlineAdapter = resolveRuntimeFunction(pluginContext, inlineName, fromFile)
            val inlineParameter = inlineAdapter?.owner?.parameters
                ?.singleOrNull { it.kind == IrParameterKind.Regular && it.isCrossinline }
            if (inlineAdapter != null && inlineParameter != null && inlineAdapter.owner.isInline) {
                call = builder.irCall(inlineAdapter).apply {
                    arguments[inlineAdapter.owner.parameters.indexOf(inlineParameter)] = IrFunctionExpressionImpl(
                        callback.startOffset,
                        callback.endOffset,
                        inlineParameter.type,
                        lambda,
                        IrStatementOrigin.LAMBDA,
                    )
                }
            }
        }
        val invokeFunction = when (callback) {
            is IrRichFunctionReference -> {
                if (callback.boundValues.isNotEmpty()) return call
                callback.invokeFunction
            }
            is IrFunctionExpression -> callback.function
            else -> return call
        }
        // Rich references can still capture locals implicitly before Kotlin's
        // LocalDeclarationsLowering. Use its closure analysis, including calls
        // to capturing local functions, rather than treating empty boundValues
        // as proof that the SAM is stateless.
        val closure = closures.getOrPut(fromFile) {
            ClosureAnnotator(fromFile, mutableMapOf(), null)
        }.getFunctionClosure(invokeFunction)
        if (closure.capturedValues.isNotEmpty() || closure.capturedTypeParameters.isNotEmpty()) {
            // Only this lowering constructs a known fresh, identity-based adapter.
            // Do not infer freshness from a runtime null cache or a callable reference.
            if (lambda != null && call.symbol.owner.fqNameWhenAvailable?.asString() == inlineName) {
                freshAdapters[call] = FreshDelegateAdapter(
                    call, lambda, closure.capturedValues.toList(), closure.capturedTypeParameters.isNotEmpty(),
                )
            }
            return call
        }
        // Preserve the backend's singleton reuse for noncapturing SAMs. Wrapping
        // the same singleton on every evaluation would create new COM identities.
        val properties = singletonDelegates.getOrPut(fromFile) { mutableListOf() }
        val field = pluginContext.irFactory.buildField {
            startOffset = callback.startOffset
            endOffset = callback.endOffset
            origin = IrDeclarationOrigin.DEFINED
            name = Name.identifier("kotlinWinRTDelegate_${descriptorFieldFileSuffix(fromFile)}_${properties.size}")
            visibility = DescriptorVisibilities.PRIVATE
            type = delegateType
            isFinal = true
            isStatic = true
        }.apply {
            parent = fromFile
            initializer = pluginContext.irFactory.createExpressionBody(call)
            call.patchDeclarationParents(this)
        }
        val property = staticDelegateProperty(pluginContext, fromFile, field)
        properties += property
        return builder.irCall(property.getter!!.symbol)
    }
    val typeArguments = delegateType.arguments.map { argument -> argument.typeOrNull ?: return null }
    if (typeArguments.size != delegateClass.typeParameters.size || typeArguments.any { it is IrSimpleType && it.arguments.any { nested -> nested.typeOrNull == null } }) {
        return null
    }
    val fromFile = (scopeOwner.owner as? IrDeclaration)?.containingFile() ?: return null
    val name = if (!typeArguments.requiresEventArgument()) adapterFunctionName else when (adapterFunctionName) {
        "$RUNTIME_PACKAGE.adaptWinRTTypedEventHandler" -> "$RUNTIME_PACKAGE.adaptWinRTRequiredTypedEventHandler"
        "$RUNTIME_PACKAGE.adaptWinRTEventHandler" -> "$RUNTIME_PACKAGE.adaptWinRTRequiredEventHandler"
        else -> adapterFunctionName
    }
    val adapter = resolveAdapterFunction(pluginContext, name, fromFile) ?: return null
    val builder = DeclarationIrBuilder(pluginContext, scopeOwner, callback.startOffset, callback.endOffset)
    val descriptor = closedDelegateDescriptor(delegateClass, typeArguments, builder, pluginContext, fromFile,
        guidSignaturesByKotlinClass, descriptorFields) ?: return null
    val call = builder.irCallWithSubstitutedType(adapter, typeArguments)
    val regularParameters = adapter.owner.parameters.filter { parameter -> parameter.kind == IrParameterKind.Regular }
    if (regularParameters.size != 2) return null
    call.arguments[adapter.owner.parameters.indexOf(regularParameters[0])] = callback
    call.arguments[adapter.owner.parameters.indexOf(regularParameters[1])] = descriptor
    call.type = delegateType
    return call
}

private fun closedDelegateDescriptor(
    delegateClass: IrClass,
    typeArguments: List<IrType>,
    builder: DeclarationIrBuilder,
    pluginContext: IrPluginContext,
    fromFile: IrFile,
    guidSignaturesByKotlinClass: Map<String, String>,
    descriptorFields: MutableMap<Pair<IrFile, WinRTDelegateDescriptorShape>, IrField>,
): IrExpression? {
    val genericInterfaceIid = delegateClass.annotations.singleOrNull {
        it.type.classFqName?.asString() == WINRT_DELEGATE_TYPE_ANNOTATION_FQ_NAME
    }?.stringArgument("genericInterfaceIid")?.takeIf(String::isNotBlank) ?: return null
    val invoke = delegateClass.declarations
        .filterIsInstance<IrSimpleFunction>()
        .singleOrNull { function ->
            function.name.asString() == "invoke" &&
                function.parameters.any { parameter -> parameter.kind == IrParameterKind.Regular }
        }
        ?: return null
    val substitutions = delegateClass.typeParameters
        .map(IrTypeParameter::symbol)
        .zip(typeArguments)
        .toMap()
    val substitutor = IrTypeSubstitutor(substitutions, allowEmptySubstitution = true)
    val invokeParameters = invoke.parameters
        .filter { parameter -> parameter.kind == IrParameterKind.Regular }
        .map { parameter -> substitutor.substitute(parameter.type) }
    val invokeReturnType = substitutor.substitute(invoke.returnType)
    val parameterKinds = invokeParameters.map { type -> valueKindForType(type, guidSignaturesByKotlinClass) ?: return null }
    val returnKind = valueKindForType(invokeReturnType, guidSignaturesByKotlinClass) ?: return null
    val argumentSignatures = typeArguments.map { type -> typeSignatureForType(type, guidSignaturesByKotlinClass) ?: return null }
    val closedInterfaceId = guidForSignature(
        buildString {
            append("pinterface({")
            append(genericInterfaceIid.lowercase())
            append("};")
            argumentSignatures.joinTo(this, separator = ";")
            append(')')
        },
    )
    return descriptorFieldExpression(
        builder = builder,
        pluginContext = pluginContext,
        file = fromFile,
        interfaceId = closedInterfaceId,
        parameterKinds = parameterKinds,
        parameterTypes = invokeParameters,
        returnKind = returnKind,
        returnType = invokeReturnType,
        descriptorFields = descriptorFields,
        startOffset = builder.startOffset,
        endOffset = builder.endOffset,
    )
}

private fun createDescriptorExpression(
    builder: DeclarationIrBuilder,
    pluginContext: IrPluginContext,
    fromFile: IrFile?,
    helper: IrSimpleFunctionSymbol,
    interfaceId: String,
    parameterKinds: List<DelegateValueKind>,
    parameterTypes: List<IrType>,
    returnKind: DelegateValueKind,
    returnType: IrType,
): IrExpression? {
    val guidClass = pluginContext.findClassSymbol(ClassId.topLevel(FqName(WINRT_GUID_FQ_NAME)), fromFile) ?: return null
    val guidConstructor = guidClass.owner.constructors.singleOrNull { constructor ->
        constructor.parameters.count { it.kind == IrParameterKind.Regular } == 1 &&
            constructor.parameters.single { it.kind == IrParameterKind.Regular }.type.classFqName?.asString() == KOTLIN_STRING_FQ_NAME
    } ?: return null
    val enumClass = pluginContext.findClassSymbol(ClassId.topLevel(FqName(WINRT_DELEGATE_VALUE_KIND_FQ_NAME)), fromFile) ?: return null
    val enumType = enumClass.owner.defaultType
    val guid = builder.irCall(guidConstructor.symbol).apply {
        arguments[guidConstructor.parameters.indexOfFirst { it.kind == IrParameterKind.Regular }] = builder.irString(interfaceId)
    }
    val parameterElements = parameterKinds.map { kind -> enumValue(builder, enumClass, enumType, kind.name) ?: return null }
    val returnElement = enumValue(builder, enumClass, enumType, returnKind.name) ?: return null
    val call = builder.irCall(helper)
    val regularParameters = helper.owner.parameters.filter { parameter -> parameter.kind == IrParameterKind.Regular }
    if (regularParameters.size !in setOf(4, 6)) return null
    val interfaceIndex = helper.owner.parameters.indexOf(regularParameters[0])
    val returnIndex = helper.owner.parameters.indexOf(regularParameters[1])
    val varargIndex = helper.owner.parameters.indexOf(regularParameters[2])
    call.arguments[interfaceIndex] = guid
    call.arguments[returnIndex] = returnElement
    // `irVararg` takes the element type. Passing Array<WinRTDelegateValueKind>
    // here would make the backend allocate WinRTDelegateValueKind[][] while
    // the runtime helper expects WinRTDelegateValueKind[].
    call.arguments[varargIndex] = builder.irVararg(enumType, parameterElements)
    val handleType = regularParameters[3].varargElementType ?: return null
    val handles = parameterTypes.map { type ->
        val metadata = type.classOrNull?.owner?.declarations?.filterIsInstance<IrClass>()
            ?.singleOrNull { it.name.asString() == "Metadata" }
        val getter = metadata?.declarations?.filterIsInstance<IrProperty>()
            ?.singleOrNull { it.name.asString() == "TYPE_HANDLE" }?.getter
        if (getter == null) builder.irNull(handleType.makeNullable()) else builder.irCall(getter.symbol).apply {
            val receiver = getter.parameters.indexOfFirst { it.kind == IrParameterKind.DispatchReceiver }
            if (receiver >= 0) arguments[receiver] = builder.irGetObject(metadata.symbol)
        }
    }
    call.arguments[helper.owner.parameters.indexOf(regularParameters[3])] = builder.irVararg(handleType, handles)
    // CsWinRT closes Marshaler<T>.AbiType together with the delegate IID.
    // Carry the generated struct adapter through the same closed descriptor;
    // Native and JVM must not discover this information through reflection.
    if (regularParameters.size == 6) {
        val adapterType = (regularParameters[4].type as? IrSimpleType)
            ?.arguments?.singleOrNull()?.typeOrNull ?: return null
        val adapters = parameterTypes.zip(parameterKinds).map { (type, kind) ->
            structAdapterExpression(builder, type, kind, adapterType)
        }
        call.arguments[helper.owner.parameters.indexOf(regularParameters[4])] = builder.irVararg(adapterType, adapters)
        call.arguments[helper.owner.parameters.indexOf(regularParameters[5])] = structAdapterExpression(
            builder, returnType, returnKind, regularParameters[5].type,
        )
    } else {
        check(DelegateValueKind.STRUCT !in parameterKinds && returnKind != DelegateValueKind.STRUCT) {
            "Struct-valued WinRT delegates require the updated kotlin-winrt runtime."
        }
    }
    return call
}

private fun structAdapterExpression(
    builder: DeclarationIrBuilder,
    type: IrType,
    kind: DelegateValueKind,
    adapterType: IrType,
): IrExpression {
    if (kind != DelegateValueKind.STRUCT) return builder.irNull(adapterType.makeNullable())
    val metadata = type.classOrNull?.owner?.declarations?.filterIsInstance<IrClass>()
        ?.singleOrNull { it.isCompanion && it.superTypes.any { parent ->
            parent.classFqName?.asString() == WINRT_NATIVE_STRUCT_ADAPTER_FQ_NAME
        } }
    checkNotNull(metadata) {
        "WinRT struct '${type.classFqName}' must expose its generated NativeStructAdapter companion."
    }
    return builder.irImplicitCast(builder.irGetObject(metadata.symbol), adapterType)
}

/**
 * Hoists a closed delegate descriptor into one private static field per source
 * file and exact closed shape.  The field is compiler-generated from the IR
 * facts, so every runtime-owned and intrinsic/generated use shares the same
 * descriptor construction without adding a runtime type family or CallSite
 * implementation payload.
 */
private fun descriptorFieldExpression(
    builder: DeclarationIrBuilder,
    pluginContext: IrPluginContext,
    file: IrFile,
    interfaceId: String,
    parameterKinds: List<DelegateValueKind>,
    parameterTypes: List<IrType>,
    returnKind: DelegateValueKind,
    returnType: IrType,
    descriptorFields: MutableMap<Pair<IrFile, WinRTDelegateDescriptorShape>, IrField>,
    startOffset: Int,
    endOffset: Int,
): IrExpression? {
    val shape = WinRTDelegateDescriptorShape(interfaceId, parameterKinds, returnKind)
    val key = file to shape
    fun read(field: IrField): IrExpression = field.correspondingPropertySymbol?.owner?.getter?.let {
        builder.irCall(it.symbol)
    } ?: builder.irGetField(null, field)
    descriptorFields[key]?.let { field -> return read(field) }

    val helper = resolveRuntimeFunction(pluginContext, WINRT_CREATE_DESCRIPTOR_FQ_NAME, file)
        ?: return null
    // Kotlin/Native gives top-level fields in the same package one shared IR
    // signature across source files.  Keep the per-file cache, but include a
    // stable source-file discriminator so equal closed shapes from different
    // files do not collide during Native lowering.
    val fieldName = Name.identifier(
        "kotlinWinRTDelegateDescriptor_${descriptorFieldFileSuffix(file)}_${descriptorFieldSuffix(shape)}",
    )
    val field = file.declarations
        .filterIsInstance<IrProperty>().mapNotNull { it.backingField }
        .singleOrNull { candidate -> candidate.name == fieldName }
        ?: pluginContext.irFactory.buildField {
            this.startOffset = startOffset
            this.endOffset = endOffset
            origin = IrDeclarationOrigin.DEFINED
            name = fieldName
            visibility = DescriptorVisibilities.PRIVATE
            type = helper.owner.returnType
            isFinal = true
            isStatic = true
        }.also { created ->
            created.parent = file
            val initializerBuilder = DeclarationIrBuilder(
                pluginContext,
                created.symbol,
                startOffset,
                endOffset,
            )
            val initializer = createDescriptorExpression(
                builder = initializerBuilder,
                pluginContext = pluginContext,
                fromFile = file,
                helper = helper,
                interfaceId = interfaceId,
                parameterKinds = parameterKinds,
                parameterTypes = parameterTypes,
                returnKind = returnKind,
                returnType = returnType,
            ) ?: return null
            created.initializer = pluginContext.irFactory.createExpressionBody(
                startOffset,
                endOffset,
                initializer,
            )
            // Native's lazy file initialization is attached to property accessors.
            // A naked IrGetField in a class method can read the zero-initialized
            // storage before the descriptor initializer has run.
            val property = staticDelegateProperty(pluginContext, file, created)
            file.declarations += property
        }
    descriptorFields[key] = field
    return read(field)
}

internal fun staticDelegateProperty(pluginContext: IrPluginContext, file: IrFile, field: IrField): IrProperty =
    pluginContext.irFactory.buildProperty {
        startOffset = field.startOffset
        endOffset = field.endOffset
        origin = IrDeclarationOrigin.DEFINED
        name = field.name
        visibility = DescriptorVisibilities.PRIVATE
        isVar = false
    }.apply {
        parent = file
        backingField = field
        field.correspondingPropertySymbol = symbol
        val getter = addGetter {
            origin = IrDeclarationOrigin.DEFAULT_PROPERTY_ACCESSOR
            visibility = DescriptorVisibilities.PRIVATE
            returnType = field.type
        }
        getter.body = DeclarationIrBuilder(pluginContext, getter.symbol, startOffset, endOffset).irBlockBody {
            +irReturn(irGetField(null, field))
        }
    }

private data class WinRTDelegateDescriptorShape(
    val interfaceId: String,
    val parameterKinds: List<DelegateValueKind>,
    val returnKind: DelegateValueKind,
)

private fun descriptorFieldSuffix(shape: WinRTDelegateDescriptorShape): String =
    buildString {
        append(shape.interfaceId)
        append('|')
        append(shape.returnKind.name)
        append('|')
        shape.parameterKinds.joinTo(this, separator = ",", transform = DelegateValueKind::name)
    }.abiSymbolSuffix(8)

internal fun descriptorFieldFileSuffix(file: IrFile): String =
    file.fileEntry.name.replace('\\', '/').substringAfterLast('/').abiSymbolSuffix(4)

private fun enumValue(
    builder: DeclarationIrBuilder,
    enumClass: IrClassSymbol,
    enumType: IrType,
    name: String,
): IrGetEnumValue? {
    val entry = enumClass.owner.declarations
        .filterIsInstance<org.jetbrains.kotlin.ir.declarations.IrEnumEntry>()
        .singleOrNull { candidate -> candidate.name.asString() == name }
        ?: return null
    return IrGetEnumValueImpl(
        constructorIndicator = null,
        startOffset = builder.startOffset,
        endOffset = builder.endOffset,
        type = enumType,
        symbol = entry.symbol,
    )
}

private fun resolveAdapterFunction(
    pluginContext: IrPluginContext,
    fqName: String,
    fromFile: IrFile?,
): IrSimpleFunctionSymbol? {
    val name = runCatching { FqName(fqName) }.getOrNull() ?: return null
    val callableId = CallableId(name.parent(), name.shortName())
    return pluginContext.findFunctions(callableId, fromFile)
        .singleOrNull { function -> function.owner.typeParameters.size == 1 || function.owner.typeParameters.size == 2 }
}

private fun resolveRuntimeFunction(
    pluginContext: IrPluginContext,
    fqName: String,
    fromFile: IrFile?,
): IrSimpleFunctionSymbol? {
    val name = FqName(fqName)
    val callableId = CallableId(name.parent(), name.shortName())
    return pluginContext.findFunctions(callableId, fromFile)
        .singleOrNull { function -> function.owner.typeParameters.isEmpty() }
}

private fun IrPluginContext.findClassSymbol(classId: ClassId, fromFile: IrFile?): IrClassSymbol? =
    fromFile?.let { finderForSource(it).findClass(classId) } ?: finderForBuiltins().findClass(classId)

private fun IrPluginContext.findFunctions(
    callableId: CallableId,
    fromFile: IrFile?,
): Collection<IrSimpleFunctionSymbol> {
    val source = fromFile?.let { finderForSource(it).findFunctions(callableId) }.orEmpty()
    return source.ifEmpty { finderForBuiltins().findFunctions(callableId) }
}

private fun IrDeclaration.containingFile(): IrFile? {
    var parent = parent
    while (parent !is IrFile) {
        parent = (parent as? IrDeclaration)?.parent ?: return null
    }
    return parent
}

private fun typeSignatureForType(
    type: IrType,
    guidSignaturesByKotlinClass: Map<String, String>,
): String? {
    val simple = type as? IrSimpleType ?: return null
    val fqName = simple.classFqName?.asString() ?: return null
    builtinWinRTGuidSignature(fqName)?.let { return it }
    val base = simple.classOrNull?.owner?.winRTGuidSignature(guidSignaturesByKotlinClass)
    if (simple.arguments.isEmpty()) return base
    val genericBase = base?.let(::genericDefinitionGuid)
        ?: base?.takeIf { it.startsWith("{") }
        ?: return null
    val arguments = simple.arguments.map { argument -> argument.typeOrNull?.let { typeSignatureForType(it, guidSignaturesByKotlinClass) } ?: return null }
    return buildString {
        append("pinterface(")
        append(genericBase)
        arguments.joinTo(this, separator = ";", prefix = ";")
        append(')')
    }
}

private fun valueKindForType(
    type: IrType,
    guidSignaturesByKotlinClass: Map<String, String>,
): DelegateValueKind? {
    val fqName = type.classFqName?.asString() ?: return null
    builtinDelegateValueKind(fqName)?.let { return it }
    val signature = typeSignatureForType(type, guidSignaturesByKotlinClass) ?: return null
    return when {
        signature.startsWith("enum(") -> enumUnderlyingKind(signature)
        signature.startsWith("struct(") -> DelegateValueKind.STRUCT
        signature.startsWith("rc(") -> DelegateValueKind.IINSPECTABLE
        signature.startsWith("cinterface(") || signature.startsWith("pinterface(") -> DelegateValueKind.IUNKNOWN
        signature.startsWith("delegate(") || signature.startsWith("{") -> DelegateValueKind.IUNKNOWN
        else -> null
    }
}

private fun builtinDelegateValueKind(fqName: String): DelegateValueKind? = when (fqName) {
    KOTLIN_UNIT_FQ_NAME -> DelegateValueKind.UNIT
    KOTLIN_BOOLEAN_FQ_NAME -> DelegateValueKind.BOOLEAN
    KOTLIN_BYTE_FQ_NAME -> DelegateValueKind.INT8
    KOTLIN_UBYTE_FQ_NAME -> DelegateValueKind.UINT8
    KOTLIN_SHORT_FQ_NAME -> DelegateValueKind.INT16
    KOTLIN_USHORT_FQ_NAME -> DelegateValueKind.UINT16
    KOTLIN_INT_FQ_NAME -> DelegateValueKind.INT32
    KOTLIN_UINT_FQ_NAME -> DelegateValueKind.UINT32
    KOTLIN_LONG_FQ_NAME -> DelegateValueKind.INT64
    KOTLIN_ULONG_FQ_NAME -> DelegateValueKind.UINT64
    KOTLIN_FLOAT_FQ_NAME -> DelegateValueKind.FLOAT
    KOTLIN_DOUBLE_FQ_NAME -> DelegateValueKind.DOUBLE
    KOTLIN_CHAR_FQ_NAME -> DelegateValueKind.CHAR16
    KOTLIN_STRING_FQ_NAME -> DelegateValueKind.HSTRING
    KOTLIN_ANY_FQ_NAME -> DelegateValueKind.OBJECT
    WINRT_GUID_FQ_NAME -> DelegateValueKind.GUID
    else -> null
}

private fun enumUnderlyingKind(signature: String): DelegateValueKind? =
    signature.substringAfter(';', missingDelimiterValue = "")
        .removeSuffix(")")
        .let { primitiveSignature ->
            when (primitiveSignature) {
                "i1" -> DelegateValueKind.INT8
                "u1" -> DelegateValueKind.UINT8
                "i2" -> DelegateValueKind.INT16
                "u2" -> DelegateValueKind.UINT16
                "i4" -> DelegateValueKind.INT32
                "u4" -> DelegateValueKind.UINT32
                "i8" -> DelegateValueKind.INT64
                "u8" -> DelegateValueKind.UINT64
                else -> null
            }
        }

internal fun builtinWinRTGuidSignature(kotlinClassName: String): String? =
    builtinDelegateValueKind(kotlinClassName)?.guidSignature

private fun genericDefinitionGuid(signature: String): String? =
    signature.takeIf { it.startsWith("delegate({") && it.endsWith("})") }
        ?.removePrefix("delegate(")
        ?.removeSuffix(")")
        ?: signature.takeIf { it.startsWith("pinterface(") }
            ?.substringAfter("pinterface(")
            ?.substringBefore(';')

private fun IrConstructorCall.stringArgument(name: String): String {
    val index = symbol.owner.parameters.indexOfFirst { parameter -> parameter.name.asString() == name }
    if (index < 0) return ""
    return (arguments.getOrNull(index) as? org.jetbrains.kotlin.ir.expressions.IrConst)?.value as? String ?: ""
}

private enum class DelegateValueKind(val guidSignature: String? = null) {
    UNIT,
    BOOLEAN("b1"),
    INT8("i1"),
    UINT8("u1"),
    INT16("i2"),
    UINT16("u2"),
    INT32("i4"),
    UINT32("u4"),
    INT64("i8"),
    UINT64("u8"),
    FLOAT("f4"),
    DOUBLE("f8"),
    CHAR16("c2"),
    GUID("g16"),
    STRUCT,
    HSTRING("string"),
    OBJECT("cinterface(IInspectable)"),
    IUNKNOWN,
    IINSPECTABLE,
}

private const val WINRT_DELEGATE_TYPE_ANNOTATION_FQ_NAME = "io.github.composefluent.winrt.runtime.WinRTDelegateType"
private const val WINRT_CREATE_DESCRIPTOR_FQ_NAME = "io.github.composefluent.winrt.runtime.createWinRTTypedDelegateDescriptor"
private const val WINRT_DELEGATE_VALUE_KIND_FQ_NAME = "io.github.composefluent.winrt.runtime.WinRTDelegateValueKind"
private const val WINRT_GUID_FQ_NAME = "io.github.composefluent.winrt.runtime.Guid"
private const val WINRT_NATIVE_STRUCT_ADAPTER_FQ_NAME = "io.github.composefluent.winrt.runtime.NativeStructAdapter"
private const val KOTLIN_UNIT_FQ_NAME = "kotlin.Unit"
private const val KOTLIN_BOOLEAN_FQ_NAME = "kotlin.Boolean"
private const val KOTLIN_BYTE_FQ_NAME = "kotlin.Byte"
private const val KOTLIN_UBYTE_FQ_NAME = "kotlin.UByte"
private const val KOTLIN_SHORT_FQ_NAME = "kotlin.Short"
private const val KOTLIN_USHORT_FQ_NAME = "kotlin.UShort"
private const val KOTLIN_INT_FQ_NAME = "kotlin.Int"
private const val KOTLIN_UINT_FQ_NAME = "kotlin.UInt"
private const val KOTLIN_LONG_FQ_NAME = "kotlin.Long"
private const val KOTLIN_ULONG_FQ_NAME = "kotlin.ULong"
private const val KOTLIN_FLOAT_FQ_NAME = "kotlin.Float"
private const val KOTLIN_DOUBLE_FQ_NAME = "kotlin.Double"
private const val KOTLIN_CHAR_FQ_NAME = "kotlin.Char"
private const val KOTLIN_STRING_FQ_NAME = "kotlin.String"
private const val KOTLIN_ANY_FQ_NAME = "kotlin.Any"
