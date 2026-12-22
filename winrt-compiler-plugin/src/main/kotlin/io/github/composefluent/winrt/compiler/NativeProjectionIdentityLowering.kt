package io.github.composefluent.winrt.compiler

import io.github.composefluent.winrt.compiler.callsites.lowering.constantWinRTGuid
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
    layouts: Map<String, NativeProjectionIdentityLayout>? = null,
): NativeProjectionIdentities {
    val split = NativeProjectionIdentities()
    val metadataMarker = FqName("io.github.composefluent.winrt.runtime.WinRTMetadataType")
    val storageByShape = mutableMapOf<List<IrType>, IdentityStorage>()
    val generatedFiles = module.files.filter { it.isKotlinWinRTGeneratedFile() }
    for (file in generatedFiles) for (owner in file.declarations.filterIsInstance<IrClass>()) {
        val entry = byClass[owner.fqNameWhenAvailable?.asString()]?.singleOrNull() ?: continue
        if (entry.metadataClassName.isEmpty() || owner.typeParameters.isNotEmpty()) continue
        val layout = if (layouts == null) null else layouts[entry.kotlinClassName]?.takeIf { it.entry == entry } ?: continue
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
        val declared = properties.filterNot { it.isConst }.mapNotNull { it.backingField }
        // Old sources have no layout. Keep their exact order check. A current
        // producer can reorder only the recognized, independently checked fields.
        val fields = if (layout == null) declared else layout.resolveFields(declared) ?: continue
        if (fields.size !in 2..3 || fields[0].name.asString() != iid || fields[1].name.asString() != "TYPE_HANDLE") continue
        if (fields.size == 3) {
            val policy = fields[2].initializer?.expression as? IrGetEnumValue ?: continue
            if (fields[2].name.asString() != "MARSHALING_TYPE" ||
                policy.type.classFqName?.asString() != "io.github.composefluent.winrt.runtime.WinRTObjectReferenceMarshalingType" ||
                (layout != null && policy.symbol.owner.name.asString() != layout.marshaling)) continue
        }
        if (!fields.all { it.isPrivateIdentityField() }) continue
        val guid = fields[0].initializer?.expression as? IrConstructorCall ?: continue
        if (guid.type.classFqName?.asString() != "io.github.composefluent.winrt.runtime.Guid" ||
            guid.arguments.any { it != null && it !is IrConst }) continue
        if (layout != null && !layout.iid.equals(guid.constantWinRTGuid(), ignoreCase = true)) continue
        val handle = fields[1].initializer?.expression as? IrConstructorCall ?: continue
        if (handle.type.classFqName?.asString() != "io.github.composefluent.winrt.runtime.WinRTTypeHandle" ||
            handle.arguments.size != 2) continue
        val typeName = handle.arguments.getOrNull(0)
        if (typeName !is IrConst && (typeName as? IrCall)?.symbol?.owner?.correspondingPropertySymbol?.owner?.isConst != true) continue
        if (layout != null && typeName.constantString() !=
            (if (entry.kind == "Interface") entry.kotlinClassName else entry.projectedTypeName)) continue
        if ((handle.arguments.getOrNull(1) as? IrCall)?.symbol != fields[0].correspondingPropertySymbol?.owner?.getter?.symbol) continue
        val interfaceId = handle.type.classOrNull?.owner?.properties?.singleOrNull {
            it.name.asString() == "interfaceId" && !it.isVar
        }?.getter?.takeIf { it.returnType == guid.type } ?: continue
        val initializer = metadata.declarations.filterIsInstance<IrAnonymousInitializer>().singleOrNull() ?: continue
        when (initializer.registrationKind(entry, fields[1], layout)) {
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

        // Fold the sole initializer into a normal object constructor. A plugin
        // may already have changed its control flow, in which case keep it intact.
        val constructor = metadata.constructors.singleOrNull() ?: continue
        val body = constructor.body as? IrBlockBody ?: continue
        if (body.statements.size != 2 || body.statements.first() !is IrDelegatingConstructorCall ||
            body.statements.last() !is IrInstanceInitializerCall) continue
        val name = Name.identifier("WinRTId\$" + owner.name.asString())
        if (file.declarations.any { it is IrClass && it.name == name }) continue
        // IID is already part of the handle. Only the optional marshaling policy varies.
        val values = fields.drop(1)
        val storage = storageByShape.getOrPut(values.map { it.type }) {
            IdentityStorage(context, module, file, values)
        }
        val identity = split.extract(context, file, name, metadata, fields, initializer, interfaceId, storage)
        split.holders[entry] = identity
        // An external KLIB may reference just the public companion.
        body.statements += DeclarationIrBuilder(context, constructor.symbol).irGetObject(identity.symbol)
    }
    return split
}

@OptIn(UnsafeDuringIrConstructionAPI::class)
private fun IrField.isPrivateIdentityField(): Boolean =
    isFinal && visibility == DescriptorVisibilities.PRIVATE && annotations.isEmpty() &&
        correspondingPropertySymbol?.owner?.getter?.origin == IrDeclarationOrigin.DEFAULT_PROPERTY_ACCESSOR

@OptIn(UnsafeDuringIrConstructionAPI::class)
private fun NativeProjectionIdentityLayout.resolveFields(fields: List<IrField>): List<IrField>? {
    val expectedSize = if (marshaling.isEmpty()) 2 else 3
    if (fields.size != expectedSize) return null
    val iid = fields.singleOrNull { it.name.asString() == iidField } ?: return null
    val handle = fields.singleOrNull { it.name.asString() == "TYPE_HANDLE" } ?: return null
    if (marshaling.isEmpty()) return listOf(iid, handle)
    val policy = fields.singleOrNull { it.name.asString() == "MARSHALING_TYPE" } ?: return null
    return listOf(iid, handle, policy)
}

@OptIn(UnsafeDuringIrConstructionAPI::class)
private fun IrExpression?.constantString(): String? {
    val literal = (this as? IrCall)?.symbol?.owner?.correspondingPropertySymbol?.owner
        ?.takeIf { it.isConst }?.backingField?.initializer?.expression ?: this
    return (literal as? IrConst)?.value as? String
}

/**
 * The base stores only constructor arguments. Each identity object still owns
 * its handle creation, factory and registration. No reference from this class
 * can initialize an unrelated projection.
 */
@OptIn(UnsafeDuringIrConstructionAPI::class)
private class IdentityStorage(
    context: IrPluginContext,
    module: IrModuleFragment,
    file: IrFile,
    fields: List<IrField>,
) {
    val owner = context.irFactory.buildClass {
        val key = fields.joinToString(prefix = "${module.name}|") { it.type.classFqName.toString() }
        name = Name.identifier("WinRTIdentityFields_" + key.projectionSymbolSuffix(12))
        kind = ClassKind.CLASS
        visibility = DescriptorVisibilities.INTERNAL
        modality = Modality.ABSTRACT
    }.apply {
        parent = file
        superTypes = listOf(context.irBuiltIns.anyType)
        createThisReceiverParameter()
    }
    val constructor = owner.addConstructor {
        isPrimary = true
        visibility = DescriptorVisibilities.PROTECTED
    }
    private val properties = fields.associate { source ->
        val property = owner.addProperty {
            name = source.name
            visibility = DescriptorVisibilities.INTERNAL
        }
        property.addBackingField {
            type = source.type
            visibility = DescriptorVisibilities.PRIVATE
            isFinal = true
        }
        property.addDefaultGetter(owner, context.irBuiltIns)
        source.name to property
    }

    fun getter(field: IrField) = requireNotNull(properties.getValue(field.name).getter)

    init {
        constructor.body = DeclarationIrBuilder(context, constructor.symbol).irBlockBody {
            +irDelegatingConstructorCall(context.irBuiltIns.anyClass.owner.constructors.single())
            for (property in properties.values) {
                val field = requireNotNull(property.backingField)
                val value = constructor.addValueParameter(field.name.asString(), field.type)
                +irSetField(irGet(owner.thisReceiver!!), field, irGet(value))
            }
        }
        file.declarations += owner
    }
}

@OptIn(UnsafeDuringIrConstructionAPI::class)
private fun NativeProjectionIdentities.extract(
    context: IrPluginContext,
    file: IrFile,
    identityName: Name,
    metadata: IrClass,
    fields: List<IrField>,
    initializer: IrAnonymousInitializer,
    interfaceId: IrSimpleFunction,
    storage: IdentityStorage,
): IrClass {
    val identity = context.irFactory.buildClass {
        name = identityName
        kind = ClassKind.OBJECT
        visibility = DescriptorVisibilities.INTERNAL
        modality = Modality.FINAL
    }.apply {
        parent = file
        superTypes = listOf(storage.owner.defaultType)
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
    val initializers = fields.drop(1).map { requireNotNull(it.initializer).expression }
    val getters = fields.associate { field ->
        val property = requireNotNull(field.correspondingPropertySymbol).owner
        val source = requireNotNull(property.getter)
        val read = if (field === iid) {
            NativeProjectionIdentities.Read(identity, storage.getter(handle), interfaceId)
        } else {
            NativeProjectionIdentities.Read(identity, storage.getter(field))
        }
        // Keep the original getter symbol and its visibility for external consumers.
        // Both access paths return the same object, even for a computed receiver.
        property.backingField = null
        source.origin = IrDeclarationOrigin.DEFINED
        source.body = DeclarationIrBuilder(context, source.symbol).irBlockBody { +irReturn(read.build(this)) }
        source.symbol to read
    }
    reads.putAll(getters)
    val constants = metadata.declarations.filterIsInstance<IrProperty>().filter { it.isConst }
        .associate { it.getter?.symbol to it.backingField?.initializer?.expression }
    val redirect = object : IrElementTransformerVoid() {
        override fun visitCall(expression: IrCall): IrExpression {
            getters[expression.symbol]?.let { return it.build(builder, builder.irGet(identity.thisReceiver!!)) }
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
        +irDelegatingConstructorCall(storage.constructor).also { call ->
            initializers.forEachIndexed { index, argument ->
                argument.transformChildrenVoid(redirect)
                call.arguments[index] = argument
            }
        }
        initializer.body.transformChildrenVoid(redirect)
        initializer.body.statements.forEach { +it }
    }
    metadata.declarations.remove(initializer)
    ctor.body!!.patchDeclarationParents(ctor)
    file.declarations += identity
    for (function in metadata.declarations.filterIsInstance<IrSimpleFunction>()) {
        function.interfaceForwarder()?.let { forwarders[function.symbol] = it }
    }
    return identity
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
    class Read(
        private val owner: IrClass,
        val getter: IrSimpleFunction,
        private val member: IrSimpleFunction? = null,
    ) {
        fun build(
            builder: IrBuilderWithScope,
            receiver: IrExpression = builder.irGetObject(owner.symbol),
        ): IrExpression = with(builder) {
            val value = irCall(getter.symbol).apply { dispatchReceiver = receiver }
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
    layout: NativeProjectionIdentityLayout?,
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
    val getter = handle.correspondingPropertySymbol?.owner?.getter?.symbol
    fun IrExpression?.readsHandle() = (this as? IrCall)?.symbol == getter
    if (entry.kind == "Interface") return ProjectionRegistration.Factory.takeIf {
        calls.singleOrNull()?.callee() == support + "registerInterfaceProjectionFactory" &&
            (layout == null || (layout.factory == NativeProjectionIdentityLayout.Factory.Interface &&
                calls.single().arguments.getOrNull(1).readsHandle()))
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
    if (layout != null) {
        if (!arguments[1].readsHandle() ||
            (arguments[3] as? IrClassReference)?.classType?.classFqName?.asString() != layout.defaultClass ||
            arguments[4].constantString() != layout.defaultInterface ||
            arguments[5].constantString() != layout.defaultSignature) return null
        val factory = operations.first()
        val input = factory.arguments.getOrNull(1)
        val matches = when (layout.factory) {
            NativeProjectionIdentityLayout.Factory.None -> operations.size == 1
            NativeProjectionIdentityLayout.Factory.SealedRuntimeClass ->
                factory.callee() == support + "registerSealedRuntimeClassFactory" && input.readsHandle()
            NativeProjectionIdentityLayout.Factory.RuntimeClass ->
                factory.callee() == support + "registerRuntimeClassFactory" && input.constantString() == entry.projectedTypeName
            NativeProjectionIdentityLayout.Factory.Interface -> false
        }
        if (!matches) return null
    }
    if (operations.size == 2) {
        val factory = operations.first().callee()
        return ProjectionRegistration.Factory.takeIf {
            factory == support + "registerRuntimeClassFactory" || factory == support + "registerSealedRuntimeClassFactory"
        }
    }
    if (entry.interfaceIid.isNotEmpty() || !arguments[1].readsHandle()) return null
    val name = (handle.initializer?.expression as? IrConstructorCall)?.arguments?.getOrNull(0)
    if (name.constantString() != entry.projectedTypeName) return null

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
