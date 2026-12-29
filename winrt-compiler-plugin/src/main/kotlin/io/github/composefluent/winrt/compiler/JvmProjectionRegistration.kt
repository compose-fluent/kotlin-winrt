@file:OptIn(io.github.composefluent.winrt.runtime.InternalWinRTApi::class)

package io.github.composefluent.winrt.compiler

import io.github.composefluent.winrt.compiler.callsites.WinRTProjectionSupportLayout
import io.github.composefluent.winrt.runtime.JvmProjectionIndex
import org.jetbrains.kotlin.backend.common.extensions.IrPluginContext
import org.jetbrains.kotlin.backend.common.lower.DeclarationIrBuilder
import org.jetbrains.kotlin.backend.jvm.lower.getFileClassInfo
import org.jetbrains.kotlin.builtins.jvm.JavaToKotlinClassMap
import org.jetbrains.kotlin.descriptors.ClassKind
import org.jetbrains.kotlin.descriptors.DescriptorVisibilities
import org.jetbrains.kotlin.descriptors.Modality
import org.jetbrains.kotlin.ir.builders.*
import org.jetbrains.kotlin.ir.builders.declarations.*
import org.jetbrains.kotlin.ir.declarations.*
import org.jetbrains.kotlin.ir.expressions.IrExpression
import org.jetbrains.kotlin.ir.expressions.IrStatementOrigin
import org.jetbrains.kotlin.ir.expressions.impl.IrFunctionExpressionImpl
import org.jetbrains.kotlin.ir.symbols.IrClassSymbol
import org.jetbrains.kotlin.ir.symbols.IrSimpleFunctionSymbol
import org.jetbrains.kotlin.ir.symbols.UnsafeDuringIrConstructionAPI
import org.jetbrains.kotlin.ir.types.starProjectedType
import org.jetbrains.kotlin.ir.util.classId
import org.jetbrains.kotlin.ir.util.createThisReceiverParameter
import org.jetbrains.kotlin.ir.util.functions
import org.jetbrains.kotlin.ir.util.fqNameWhenAvailable
import org.jetbrains.kotlin.name.*
import org.jetbrains.kotlin.resolve.jvm.JvmClassName

/** Call the public facade even when the file is a package-private multifile part. */
@OptIn(UnsafeDuringIrConstructionAPI::class)
internal fun IrSimpleFunctionSymbol.projectionFacadeInternalName(): String =
    (owner.parent as IrFile).getFileClassInfo().facadeClassFqName.asString().replace('.', '/')

private class JvmProjectionRow(
    val projectedClass: IrClassSymbol,
    val metadata: IrClassSymbol?,
    internalName: String,
    entry: KotlinWinRTProjectionRegistrarEntry,
) {
    val record = listOf(internalName.replace('/', '.'), entry.projectedTypeName, entry.kind,
        entry.baseTypeName, entry.interfaceIid).joinToString("\t") { field ->
        require(field.none { it == '\t' || it == '\r' || it == '\n' })
        field
    }
}

private class JvmProjectionBlock(val rows: List<JvmProjectionRow>) {
    val index = rows.joinToString("\n") { it.record }
}

@OptIn(UnsafeDuringIrConstructionAPI::class)
internal class JvmProjectionRegistration private constructor(
    private val blocks: List<JvmProjectionBlock>,
    private val blockFactory: IrSimpleFunctionSymbol,
    private val moduleFactory: IrSimpleFunctionSymbol,
    private val install: IrSimpleFunctionSymbol,
    private val dependencies: List<String>,
    private val shrinkable: Boolean,
) {
    companion object {
        fun create(
            context: IrPluginContext,
            file: IrFile,
            entries: List<KotlinWinRTProjectionRegistrarEntry>,
            local: List<KotlinWinRTProjectionRegistrarEntry>,
            dependencies: List<String>,
            shrinkable: Boolean,
        ): JvmProjectionRegistration? {
            if (entries.isEmpty()) return null
            fun runtime(name: String) = context.findFunctionSymbols(
                CallableId(FqName("io.github.composefluent.winrt.runtime"), Name.identifier(name)), file,
            ).singleOrNull()
            // Older runtimes expose only the original five-argument registration API.
            val install = runtime("registerGeneratedProjectionTypeIndexModule") ?: return null
            val blockFactory = requireNotNull(runtime("generatedProjectionBlock"))
            val linked = if (dependencies.isNotEmpty() && local.isNotEmpty())
                runtime("generatedLinkedProjectionModule") else null
            val moduleFactory = if (shrinkable) requireNotNull(runtime("generatedShrinkableProjectionModule")) {
                "Shrinkable registration requires a runtime with generatedShrinkableProjectionModule"
            } else linked ?: runtime("generatedIndexedProjectionModule") ?: return null
            val resolved = resolveProjectionRegistrarClasses(if (linked == null) entries else local) { name ->
                context.findClassSymbol(ClassId.topLevel(FqName(name)), file)
            }
            val blocks = mutableListOf<JvmProjectionBlock>()
            var rows = mutableListOf<JvmProjectionRow>()
            var length = 0
            for ((entry, klass) in resolved) {
                val id = requireNotNull(klass.owner.classId)
                val javaId = JavaToKotlinClassMap.mapKotlinToJava(id.asSingleFqName().toUnsafe()) ?: id
                val metadata = entry.metadataClassName.takeIf(String::isNotBlank)?.let { name ->
                    requireCompilerSupportPrerequisite("projection registrar", "metadata object $name for ${entry.projectedTypeName}",
                        klass.owner.declarations.filterIsInstance<IrClass>()
                            .singleOrNull { it.fqNameWhenAvailable?.asString() == name }?.symbol)
                }
                val row = JvmProjectionRow(klass, metadata, JvmClassName.byClassId(javaId).internalName, entry)
                // A JVM constant is limited to 65535 modified UTF-8 bytes (at most three per Char).
                require(row.record.length <= 65535 / 3) { "Oversized projection entry for ${entry.projectedTypeName}" }
                if (rows.size == WinRTProjectionSupportLayout.REGISTRAR_CHUNK_SIZE ||
                    length + row.record.length > 65535 / 3) {
                    blocks += JvmProjectionBlock(rows)
                    rows = mutableListOf()
                    length = 0
                }
                rows += row
                length += row.record.length + 1
            }
            if (rows.isNotEmpty()) blocks += JvmProjectionBlock(rows)
            return JvmProjectionRegistration(blocks, blockFactory, moduleFactory, install, if (linked == null) emptyList() else dependencies, shrinkable)
        }
    }

    fun emitIr(context: IrPluginContext, anchors: List<IrFile>, hash: String): IrSimpleFunctionSymbol {
        val file = anchors.first()
        val create = context.irFactory.buildFun {
            name = Name.identifier("kotlinWinRTCreateProjectionModule_$hash")
            returnType = moduleFactory.owner.returnType
            visibility = DescriptorVisibilities.PRIVATE
            modality = Modality.FINAL
        }.apply { parent = file }
        val loaderOrDispatch = if (shrinkable) {
            val marker = context.irFactory.buildClass {
                kind = ClassKind.CLASS
                name = Name.identifier("WinRTProjectionLoader_$hash")
                visibility = DescriptorVisibilities.PRIVATE
                modality = Modality.FINAL
            }.apply {
                parent = file
                superTypes = listOf(context.irBuiltIns.anyType)
                createThisReceiverParameter()
            }
            file.declarations += marker
            context.projectionClassLiteral(marker.symbol)
        } else directDispatch(context, anchors, hash, create)
        val records = blocks.map { it.index }
        val tables = JvmProjectionIndex.encode(records)
        val constants = listOf(records, tables.names.segments.asList(),
            tables.classes.segments.asList(), tables.interfaces.segments.asList())
        // Imported registrations can dwarf the local projection. Bound the constant
        // pool independently of the number of source anchors (which is local only).
        val split = constants.sumOf { values -> values.sumOf { it.length.toLong() } } > 200_000
        create.body = DeclarationIrBuilder(context, create.symbol).irBlockBody {
            val arrays = constants.mapIndexed { i, values ->
                if (!split) irVararg(context.irBuiltIns.stringType, values.map { irString(it) })
                else indexArray(context, file, hash, i, values)
            }
            +irReturn(irCall(moduleFactory).apply {
                arrays.forEachIndexed { i, array -> arguments[i] = array }
                if (shrinkable || dependencies.isNotEmpty()) arguments[5] = irString(dependencies.joinToString(","))
                arguments[4] = loaderOrDispatch
            })
        }
        file.declarations += create
        val module = context.irFactory.buildField {
            name = Name.identifier("kotlinWinRTProjectionModule_$hash")
            type = moduleFactory.owner.returnType
            visibility = DescriptorVisibilities.PRIVATE
            isFinal = true
            isStatic = true
        }.apply {
            parent = file
            val builder = DeclarationIrBuilder(context, symbol)
            initializer = context.irFactory.createExpressionBody(startOffset, endOffset, builder.irCall(create.symbol))
        }
        // A file without a dedicated anchor may already have top-level property initializers.
        file.declarations.add(0, module)
        val function = context.irFactory.buildFun {
            name = Name.identifier("kotlinWinRTProjectionSupportInitialize_$hash")
            returnType = context.irBuiltIns.unitType
            visibility = DescriptorVisibilities.INTERNAL
            modality = Modality.FINAL
        }.apply { parent = file }
        function.body = DeclarationIrBuilder(context, function.symbol).irBlockBody {
            +irCall(install).apply { arguments[0] = irGetField(null, module) }
        }
        file.declarations += function
        return function.symbol
    }

    private fun directDispatch(
        context: IrPluginContext, anchors: List<IrFile>, hash: String, create: IrSimpleFunction,
    ): IrExpression {
        val blockType = blockFactory.owner.returnType
        // The merged dependency index can be much larger than the local
        // registrar. Bound class literals and Metadata references per JVM
        // constant pool even when the producer supplied only one anchor.
        val blocksPerClass = 4096 / WinRTProjectionSupportLayout.REGISTRAR_CHUNK_SIZE
        val hosts = anchors.toMutableList<IrDeclarationContainer>()
        while (hosts.size * blocksPerClass < blocks.size) {
            val file = anchors.first()
            val holder = context.irFactory.buildClass {
                kind = ClassKind.CLASS
                name = Name.identifier("WinRTProjectionResolvers_${hash}_${hosts.size}")
                visibility = DescriptorVisibilities.PRIVATE
                modality = Modality.FINAL
            }.apply {
                parent = file
                superTypes = listOf(context.irBuiltIns.anyType)
                createThisReceiverParameter()
            }
            file.declarations += holder
            hosts += holder
        }
        val factories = blocks.mapIndexed { index, block ->
            val file = hosts[index % hosts.size]
            val factory = context.irFactory.buildFun {
                name = Name.identifier("kotlinWinRTProjectionBlock_${hash}_${index.toString().padStart(3, '0')}")
                returnType = blockType
                visibility = DescriptorVisibilities.INTERNAL
                modality = Modality.FINAL
            }.apply { parent = file }
            val resolver = resolver(context, factory, block)
            factory.body = DeclarationIrBuilder(context, factory.symbol).irBlockBody {
                +irReturn(irCall(blockFactory).apply {
                    // The module already owns the text. A loaded resolver only needs its dispatch.
                    arguments[0] = irString("")
                    arguments[1] = resolver
                })
            }
            file.declarations += factory
            factory
        }
        val dispatch = context.irFactory.buildFun {
            name = SpecialNames.ANONYMOUS
            returnType = blockType
            visibility = DescriptorVisibilities.LOCAL
            origin = IrDeclarationOrigin.LOCAL_FUNCTION_FOR_LAMBDA
        }.apply { parent = create }
        val chunk = dispatch.addValueParameter("chunk", context.irBuiltIns.intType)
        dispatch.body = DeclarationIrBuilder(context, dispatch.symbol).irBlockBody {
            +irReturn(irWhen(blockType, mutableListOf()).apply {
                factories.forEachIndexed { index, factory ->
                    val load = irCall(factory.symbol)
                    branches += if (index == factories.lastIndex) irElseBranch(load)
                    else irBranch(irEquals(irGet(chunk), irInt(index)), load)
                }
            })
        }
        return IrFunctionExpressionImpl(create.startOffset, create.endOffset,
            moduleFactory.owner.parameters[4].type, dispatch, IrStatementOrigin.LAMBDA)
    }

    // Fill each final array once, directly from constant strings. No concatenation,
    // decoding, extra arrays or change to the block/slot dispatch at lookup time.
    private fun IrBlockBodyBuilder.indexArray(
        context: IrPluginContext,
        file: IrFile,
        hash: String,
        table: Int,
        values: List<String>,
    ): IrExpression {
        val builtIns = context.irBuiltIns
        val type = moduleFactory.owner.parameters[table].type
        val result = irTemporary(irCall(builtIns.arrayOfNulls, type).apply {
            typeArguments[0] = builtIns.stringType
            arguments[0] = irInt(values.size)
        }, "index$table")
        val set = builtIns.arrayClass.owner.functions.single { it.name.asString() == "set" }
        var start = 0
        while (start < values.size) {
            // Modified UTF-8 takes at most three bytes per UTF-16 code unit.
            var end = start
            var units = 0
            while (end < values.size && units + values[end].length <= 240_000 && end - start < 1024) {
                units += values[end++].length
            }
            check(end > start) { "Oversized WinRT registration string" }
            val holder = context.irFactory.buildClass {
                kind = ClassKind.CLASS
                name = Name.identifier("WinRTProjectionIndex_${hash}_${table}_$start")
                visibility = DescriptorVisibilities.PRIVATE
                modality = Modality.FINAL
            }.apply {
                parent = file
                superTypes = listOf(builtIns.anyType)
                createThisReceiverParameter()
            }
            val fill = context.irFactory.buildFun {
                name = Name.identifier("fill")
                returnType = builtIns.unitType
                visibility = DescriptorVisibilities.INTERNAL
                modality = Modality.FINAL
            }.apply { parent = holder }
            val array = fill.addValueParameter("array", type)
            fill.body = DeclarationIrBuilder(context, fill.symbol).irBlockBody {
                for (index in start until end) {
                    +irCall(set.symbol).apply {
                        arguments[0] = irGet(array)
                        arguments[1] = irInt(index)
                        arguments[2] = irString(values[index])
                    }
                }
            }
            holder.declarations += fill
            file.declarations += holder
            +irCall(fill.symbol).apply { arguments[0] = irGet(result) }
            start = end
        }
        return irGet(result)
    }

    private fun resolver(context: IrPluginContext, owner: IrSimpleFunction, block: JvmProjectionBlock): IrFunctionExpressionImpl {
        val result = context.irBuiltIns.kClassClass.starProjectedType
        val function = context.irFactory.buildFun {
            name = SpecialNames.ANONYMOUS
            visibility = DescriptorVisibilities.LOCAL
            returnType = result
            origin = IrDeclarationOrigin.LOCAL_FUNCTION_FOR_LAMBDA
        }.apply { parent = owner }
        val slot = function.addValueParameter("slot", context.irBuiltIns.intType)
        val initialize = function.addValueParameter("initialize", context.irBuiltIns.booleanType)
        function.body = DeclarationIrBuilder(context, function.symbol).irBlockBody {
            +irReturn(irWhen(result, mutableListOf()).apply {
                block.rows.forEachIndexed { index, row ->
                    val literal = irBlock(resultType = result) {
                        row.metadata?.let { metadata ->
                            +irIfThen(context.irBuiltIns.unitType, irGet(initialize), irBlock {
                                +irGetObject(metadata)
                                +irUnit()
                            })
                        }
                        +irImplicitCast(context.projectionClassLiteral(row.projectedClass), result)
                    }
                    // Only the runtime's ordinal for a row of this very block reaches the lambda.
                    branches += if (index == block.rows.lastIndex) irElseBranch(literal)
                    else irBranch(irEquals(irGet(slot), irInt(index)), literal)
                }
            })
        }
        return IrFunctionExpressionImpl(owner.startOffset, owner.endOffset, blockFactory.owner.parameters[1].type,
            function, IrStatementOrigin.LAMBDA)
    }
}
