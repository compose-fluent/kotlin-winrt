package io.github.composefluent.winrt.compiler

import org.jetbrains.kotlin.backend.common.extensions.IrPluginContext
import org.jetbrains.kotlin.backend.common.lower.DeclarationIrBuilder
import org.jetbrains.kotlin.descriptors.ClassKind
import org.jetbrains.kotlin.descriptors.DescriptorVisibilities
import org.jetbrains.kotlin.descriptors.Modality
import org.jetbrains.kotlin.ir.builders.*
import org.jetbrains.kotlin.ir.builders.declarations.*
import org.jetbrains.kotlin.ir.declarations.*
import org.jetbrains.kotlin.ir.expressions.*
import org.jetbrains.kotlin.ir.symbols.IrSimpleFunctionSymbol
import org.jetbrains.kotlin.ir.symbols.UnsafeDuringIrConstructionAPI
import org.jetbrains.kotlin.ir.types.*
import org.jetbrains.kotlin.ir.util.*
import org.jetbrains.kotlin.ir.visitors.IrElementTransformerVoid
import org.jetbrains.kotlin.ir.visitors.transformChildrenVoid
import org.jetbrains.kotlin.name.FqName
import org.jetbrains.kotlin.name.Name

/**
 * Extract the generated identity and typed factory from local Native projections.
 * Neither a KClass literal nor a type used in a signature needs the companion. The
 * factory must still be discoverable by an untyped ABI result before the first
 * explicit wrap. Only its invocation can read the original Metadata receiver.
 *
 * The registrar is also used with external KLIBs and handwritten metadata. Leave
 * both alone. In particular, enum initialization, authored code and registration
 * of custom aliases cannot be split just because the class is named Metadata.
 */
@OptIn(UnsafeDuringIrConstructionAPI::class)
internal fun splitNativeProjectionIdentities(
    module: IrModuleFragment,
    context: IrPluginContext,
    byClass: Map<String, List<KotlinWinRTProjectionRegistrarEntry>>,
): NativeProjectionIdentities {
    val split = NativeProjectionIdentities()
    val metadataMarker = FqName("io.github.composefluent.winrt.runtime.WinRTMetadataType")
    val generatedFiles = module.files.filter { it.isKotlinWinRTGeneratedFile() }
    for (file in generatedFiles) for (owner in file.declarations.filterIsInstance<IrClass>()) {
        val entry = byClass[owner.fqNameWhenAvailable?.asString()]?.singleOrNull() ?: continue
        if (entry.metadataClassName.isEmpty() || owner.typeParameters.isNotEmpty()) continue
        val marker = owner.getAnnotation(metadataMarker) ?: continue
        if ((marker.arguments.getOrNull(0) as? IrConst)?.value != entry.projectedTypeName ||
            (marker.arguments.getOrNull(1) as? IrGetEnumValue)?.symbol?.owner?.name?.asString() != entry.kind) continue
        val iid = when (entry.kind) {
            "Interface" -> if (entry.interfaceIid.isNotBlank()) "IID" else continue
            "RuntimeClass" -> "DEFAULT_INTERFACE_IID"
            else -> continue
        }
        val metadata = owner.declarations.filterIsInstance<IrClass>().singleOrNull {
            it.kind == ClassKind.OBJECT && it.fqNameWhenAvailable?.asString() == entry.metadataClassName
        } ?: continue
        if (!metadata.isCompanion || metadata.superTypes.any { !it.isAny() }) continue
        val properties = metadata.declarations.filterIsInstance<IrProperty>()
        val fields = properties.filterNot { it.isConst }.mapNotNull { it.backingField }
        if (fields.size !in 2..3 || fields[0].name.asString() != iid || fields[1].name.asString() != "TYPE_HANDLE") continue
        if (fields.size == 3 && (fields[2].name.asString() != "MARSHALING_TYPE" ||
            fields[2].initializer?.expression !is IrGetEnumValue)) continue
        if (!fields.all { it.isFinal && it.correspondingPropertySymbol?.owner?.getter?.origin ==
                IrDeclarationOrigin.DEFAULT_PROPERTY_ACCESSOR }) continue
        val guid = fields[0].initializer?.expression as? IrConstructorCall ?: continue
        if (guid.type.classFqName?.asString() != "io.github.composefluent.winrt.runtime.Guid" ||
            guid.arguments.any { it != null && it !is IrConst }) continue
        val handle = fields[1].initializer?.expression as? IrConstructorCall ?: continue
        if (handle.type.classFqName?.asString() != "io.github.composefluent.winrt.runtime.WinRTTypeHandle") continue
        val typeName = handle.arguments.getOrNull(0)
        if (typeName !is IrConst && (typeName as? IrCall)?.symbol?.owner?.correspondingPropertySymbol?.owner?.isConst != true) continue
        if ((handle.arguments.getOrNull(1) as? IrCall)?.symbol != fields[0].correspondingPropertySymbol?.owner?.getter?.symbol) continue
        val interfaceId = handle.type.classOrNull?.owner?.properties?.singleOrNull {
            it.name.asString() == "interfaceId" && !it.isVar
        }?.getter?.takeIf { it.returnType == guid.type } ?: continue
        val initializer = metadata.declarations.filterIsInstance<IrAnonymousInitializer>().singleOrNull() ?: continue
        when (initializer.registrationKind(entry, fields[1])) {
            null -> continue
            ProjectionRegistration.Descriptor -> {
                // A closed identity-only implementation already registers the
                // complete descriptor in its public companion. Keep that entry
                // for external KLIBs without creating a second singleton.
                split.descriptorOwners += entry
                continue
            }
            ProjectionRegistration.Factory -> Unit
        }

        val name = Name.identifier("WinRTId\$" + owner.name.asString())
        if (file.declarations.any { it is IrClass && it.name == name }) continue
        split.extract(context, file, name, entry, metadata, fields, initializer, interfaceId)
    }
    return split
}

@OptIn(UnsafeDuringIrConstructionAPI::class)
private fun NativeProjectionIdentities.extract(
    context: IrPluginContext,
    file: IrFile,
    identityName: Name,
    entry: KotlinWinRTProjectionRegistrarEntry,
    metadata: IrClass,
    fields: List<IrField>,
    initializer: IrAnonymousInitializer,
    interfaceId: IrSimpleFunction,
) {
    val identity = context.irFactory.buildClass {
        name = identityName
        kind = ClassKind.OBJECT
        visibility = DescriptorVisibilities.INTERNAL
        modality = Modality.FINAL
    }.apply {
        parent = file
        superTypes = listOf(context.irBuiltIns.anyType)
        createThisReceiverParameter()
    }
    val ctor = identity.addConstructor {
        isPrimary = true
        visibility = DescriptorVisibilities.PRIVATE
    }
    val builder = DeclarationIrBuilder(context, ctor.symbol)
    // The handle already owns the exact Guid object. Keep it as the single source
    // for both public properties, including reads from a different generated file.
    val (iid, handle) = fields
    val newHandle = requireNotNull(handle.initializer).expression as IrConstructorCall
    newHandle.arguments[1] = requireNotNull(iid.initializer).expression
    val moved = fields.drop(1).associateWith { original ->
        val property = identity.addProperty {
            name = original.name
            visibility = DescriptorVisibilities.INTERNAL
        }
        val field = property.addBackingField {
            type = original.type
            visibility = DescriptorVisibilities.PRIVATE
            isFinal = true
        }
        property.addDefaultGetter(identity, context.irBuiltIns)
        val source = requireNotNull(original.correspondingPropertySymbol?.owner?.getter)
        reads[source.symbol] = NativeProjectionIdentities.Read(requireNotNull(property.getter))
        field
    }
    val handleGetter = requireNotNull(moved.getValue(handle).correspondingPropertySymbol?.owner?.getter)
    val iidRead = NativeProjectionIdentities.Read(handleGetter, interfaceId)
    reads[requireNotNull(iid.correspondingPropertySymbol?.owner?.getter).symbol] = iidRead
    iid.initializer = DeclarationIrBuilder(context, iid.symbol).run { irExprBody(iidRead.build(this)) }
    val constants = metadata.declarations.filterIsInstance<IrProperty>().filter { it.isConst }
        .associate { it.getter?.symbol to it.backingField?.initializer?.expression }
    val getters = fields.associateBy { it.correspondingPropertySymbol?.owner?.getter?.symbol }
    val redirect = object : IrElementTransformerVoid() {
        override fun visitCall(expression: IrCall): IrExpression {
            getters[expression.symbol]?.let { field ->
                if (field === iid) return builder.irCall(interfaceId.symbol).apply {
                    dispatchReceiver = builder.irGetField(builder.irGet(identity.thisReceiver!!), moved.getValue(handle))
                }
                return builder.irGetField(builder.irGet(identity.thisReceiver!!), moved.getValue(field))
            }
            val constant = (constants[expression.symbol] as? IrConst)?.value as? String
            if (constant != null) return builder.irString(constant)
            return super.visitCall(expression)
        }

        override fun visitGetValue(expression: IrGetValue): IrExpression {
            // The interface factory's wrap(instance) has an implicit companion receiver.
            // Resolve it at invocation time without capturing Metadata during registration.
            if (expression.symbol == metadata.thisReceiver?.symbol) return builder.irGetObject(metadata.symbol)
            return expression
        }
    }
    ctor.body = builder.irBlockBody {
        +irDelegatingConstructorCall(context.irBuiltIns.anyClass.owner.constructors.single())
        for ((source, destination) in moved) {
            val expression = requireNotNull(source.initializer).expression
            expression.transformChildrenVoid(redirect)
            +irSetField(irGet(identity.thisReceiver!!), destination, expression)
            source.initializer = DeclarationIrBuilder(context, source.symbol).run {
                val getter = requireNotNull(destination.correspondingPropertySymbol?.owner?.getter)
                irExprBody(irCall(getter.symbol).apply { dispatchReceiver = irGetObject(identity.symbol) })
            }
        }
        initializer.body.transformChildrenVoid(redirect)
        initializer.body.statements.forEach { +it }
    }
    metadata.declarations.remove(initializer)
    ctor.body!!.patchDeclarationParents(ctor)
    file.declarations += identity
    holders[entry] = identity
    for (function in metadata.declarations.filterIsInstance<IrSimpleFunction>()) {
        function.interfaceForwarder()?.let { forwarders[function.symbol] = it }
    }
}

// Only bypass a generated forwarding method with two unchanged arguments. This
// keeps an ABI query in a receiver cache from rooting the entire companion.
@OptIn(UnsafeDuringIrConstructionAPI::class)
private fun IrSimpleFunction.interfaceForwarder(): IrSimpleFunctionSymbol? {
    if (name.asString() != "acquireInterface" || parameters.size != 3 || typeParameters.isNotEmpty()) return null
    val statement = (body as? IrBlockBody)?.statements?.singleOrNull() as? IrReturn ?: return null
    val call = statement.value as? IrCall ?: return null
    if (call.symbol.owner.fqNameWhenAvailable?.asString() != "io.github.composefluent.winrt.runtime.acquireInterfaceReference" ||
        call.arguments.size != 2 || call.typeArguments.isNotEmpty() || returnType != call.type) return null
    for (index in call.arguments.indices) {
        if ((call.arguments[index] as? IrGetValue)?.symbol != parameters[index + 1].symbol) return null
    }
    return call.symbol
}

internal class NativeProjectionIdentities {
    @OptIn(UnsafeDuringIrConstructionAPI::class)
    class Read(val getter: IrSimpleFunction, private val member: IrSimpleFunction? = null) {
        fun build(builder: IrBuilderWithScope): IrExpression = with(builder) {
            val value = irCall(getter.symbol).apply { dispatchReceiver = irGetObject((getter.parent as IrClass).symbol) }
            if (member == null) value else irCall(member.symbol).apply { dispatchReceiver = value }
        }
    }

    val holders = mutableMapOf<KotlinWinRTProjectionRegistrarEntry, IrClass>()
    val descriptorOwners = mutableSetOf<KotlinWinRTProjectionRegistrarEntry>()
    val reads = mutableMapOf<IrSimpleFunctionSymbol, Read>()
    val forwarders = mutableMapOf<IrSimpleFunctionSymbol, IrSimpleFunctionSymbol>()

    // Only rewrite literal receivers. A computed Metadata expression can have
    // side effects and is still responsible for regular companion initialization.
    @OptIn(UnsafeDuringIrConstructionAPI::class)
    fun redirectReads(module: IrModuleFragment, context: IrPluginContext) {
        if (holders.isEmpty()) return
        module.transformChildrenVoid(object : IrElementTransformerVoid() {
            override fun visitCall(expression: IrCall): IrExpression {
                if (expression.dispatchReceiver !is IrGetObjectValue) return super.visitCall(expression)
                reads[expression.symbol]?.let { read ->
                    return read.build(DeclarationIrBuilder(context, read.getter.symbol, expression.startOffset, expression.endOffset))
                }
                val target = forwarders[expression.symbol] ?: return super.visitCall(expression)
                expression.transformChildrenVoid(this)
                val builder = DeclarationIrBuilder(context, target, expression.startOffset, expression.endOffset)
                return builder.irCall(target).apply {
                    arguments[0] = expression.arguments[1]
                    arguments[1] = expression.arguments[2]
                }
            }
        })
    }
}

private enum class ProjectionRegistration { Factory, Descriptor }

@OptIn(UnsafeDuringIrConstructionAPI::class)
private fun IrAnonymousInitializer.registrationKind(
    entry: KotlinWinRTProjectionRegistrarEntry,
    handle: IrField,
): ProjectionRegistration? {
    val calls = mutableListOf<IrCall>()
    fun IrCall.callee() = symbol.owner.fqNameWhenAvailable?.asString().orEmpty()
    fun collect(statement: org.jetbrains.kotlin.ir.IrStatement): Boolean = when (statement) {
        is IrBlock -> statement.statements.all(::collect)
        // Native has already lowered the support-initialization intrinsic to Unit.
        is IrGetObjectValue -> statement.type.classFqName?.asString() == "kotlin.Unit"
        is IrTypeOperatorCall -> statement.operator == IrTypeOperator.IMPLICIT_COERCION_TO_UNIT && collect(statement.argument)
        is IrCall -> {
            calls += statement
            true
        }
        else -> false
    }
    if (!body.statements.all(::collect)) return null
    val support = "io.github.composefluent.winrt.runtime.ComWrappersSupport."
    if (entry.kind == "Interface") return ProjectionRegistration.Factory.takeIf {
        calls.singleOrNull()?.callee() == support + "registerInterfaceProjectionFactory"
    }
    val operations = calls.filterNot {
        it.callee() == "io.github.composefluent.winrt.runtime.WinRTProjectionSupportIntrinsic.ensureInitialized"
    }
    if (operations.size !in 1..2) return null
    val registration = operations.last()
    if (!registration.callee().startsWith("io.github.composefluent.winrt.projections.support.registerRuntimeClass_")) return null
    // This call replaces the manifest registration only if the same owner and
    // base are published by the generated typed descriptor.
    val arguments = registration.arguments
    if (arguments.size != 6 ||
        (arguments[0] as? IrClassReference)?.classType?.classFqName?.asString() != entry.kotlinClassName ||
        (arguments[2] as? IrConst)?.value != entry.baseTypeName) return null
    if (operations.size == 2) {
        val factory = operations.first().callee()
        return ProjectionRegistration.Factory.takeIf {
            factory == support + "registerRuntimeClassFactory" || factory == support + "registerSealedRuntimeClassFactory"
        }
    }
    if (entry.interfaceIid.isNotEmpty() ||
        (arguments[1] as? IrCall)?.symbol != handle.correspondingPropertySymbol?.owner?.getter?.symbol) return null
    val name = (handle.initializer?.expression as? IrConstructorCall)?.arguments?.getOrNull(0)
    val constant = (name as? IrCall)?.symbol?.owner?.correspondingPropertySymbol?.owner
        ?.takeIf { it.isConst }?.backingField?.initializer?.expression ?: name
    if ((constant as? IrConst)?.value != entry.projectedTypeName) return null

    // Older runtimes select a compatibility extension with the same simple
    // name. It does not register the owner, so the index is still required.
    val bridge = registration.symbol.owner
    val call = (bridge.body as? IrBlockBody)?.statements?.singleOrNull() as? IrCall ?: return null
    if (call.callee() != "io.github.composefluent.winrt.runtime.Projections.registerGeneratedRuntimeClass" ||
        call.dispatchReceiver !is IrGetObjectValue || call.arguments.size != 7 ||
        bridge.parameters.size != 6 || bridge.parameters.indices.any {
            (call.arguments[it + 1] as? IrGetValue)?.symbol != bridge.parameters[it].symbol
        }) return null
    return ProjectionRegistration.Descriptor
}
