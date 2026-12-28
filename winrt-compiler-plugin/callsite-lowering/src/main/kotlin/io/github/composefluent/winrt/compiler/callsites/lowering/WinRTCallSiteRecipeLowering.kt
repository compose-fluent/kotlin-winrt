@file:OptIn(org.jetbrains.kotlin.ir.symbols.UnsafeDuringIrConstructionAPI::class)
@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")

package io.github.composefluent.winrt.compiler.callsites.lowering

import io.github.composefluent.winrt.compiler.callsites.WinRTProjectionCallSiteHResultPolicy
import org.jetbrains.kotlin.descriptors.DescriptorVisibilities
import org.jetbrains.kotlin.backend.common.extensions.IrPluginContext
import org.jetbrains.kotlin.backend.common.lower.DeclarationIrBuilder
import org.jetbrains.kotlin.ir.IrElement
import org.jetbrains.kotlin.ir.builders.irAs
import org.jetbrains.kotlin.ir.builders.irBlock
import org.jetbrains.kotlin.ir.builders.irBlockBody
import org.jetbrains.kotlin.ir.builders.irBoolean
import org.jetbrains.kotlin.ir.builders.irByte
import org.jetbrains.kotlin.ir.builders.irCall
import org.jetbrains.kotlin.ir.builders.irGet
import org.jetbrains.kotlin.ir.builders.irGetObject
import org.jetbrains.kotlin.ir.builders.irIfNull
import org.jetbrains.kotlin.ir.builders.irIfThen
import org.jetbrains.kotlin.ir.builders.irIfThenElse
import org.jetbrains.kotlin.ir.builders.irImplicitCast
import org.jetbrains.kotlin.ir.builders.irIs
import org.jetbrains.kotlin.ir.builders.irInt
import org.jetbrains.kotlin.ir.builders.irLong
import org.jetbrains.kotlin.ir.builders.irNotEquals
import org.jetbrains.kotlin.ir.builders.irNull
import org.jetbrains.kotlin.ir.builders.irReturn
import org.jetbrains.kotlin.ir.builders.irSet
import org.jetbrains.kotlin.ir.builders.irString
import org.jetbrains.kotlin.ir.builders.irTemporary
import org.jetbrains.kotlin.ir.builders.irTry
import org.jetbrains.kotlin.ir.builders.irUnit
import org.jetbrains.kotlin.ir.builders.irWhile
import org.jetbrains.kotlin.ir.declarations.IrClass
import org.jetbrains.kotlin.ir.declarations.IrConstructor
import org.jetbrains.kotlin.ir.declarations.IrDeclarationOrigin
import org.jetbrains.kotlin.ir.declarations.IrFile
import org.jetbrains.kotlin.ir.declarations.IrFunction
import org.jetbrains.kotlin.ir.declarations.IrModuleFragment
import org.jetbrains.kotlin.ir.declarations.IrParameterKind
import org.jetbrains.kotlin.ir.declarations.IrProperty
import org.jetbrains.kotlin.ir.declarations.IrSimpleFunction
import org.jetbrains.kotlin.ir.declarations.IrValueParameter
import org.jetbrains.kotlin.ir.declarations.IrVariable
import org.jetbrains.kotlin.ir.declarations.impl.IrVariableImpl
import org.jetbrains.kotlin.ir.expressions.IrBlockBody
import org.jetbrains.kotlin.ir.expressions.IrCall
import org.jetbrains.kotlin.ir.expressions.IrExpression
import org.jetbrains.kotlin.ir.expressions.IrExpressionBody
import org.jetbrains.kotlin.ir.expressions.IrGetValue
import org.jetbrains.kotlin.ir.expressions.IrReturn
import org.jetbrains.kotlin.ir.expressions.IrCatch
import org.jetbrains.kotlin.ir.expressions.impl.IrCatchImpl
import org.jetbrains.kotlin.ir.expressions.impl.IrClassReferenceImpl
import org.jetbrains.kotlin.ir.expressions.impl.IrConstImpl
import org.jetbrains.kotlin.ir.expressions.impl.IrThrowImpl
import org.jetbrains.kotlin.ir.symbols.IrClassSymbol
import org.jetbrains.kotlin.ir.symbols.IrConstructorSymbol
import org.jetbrains.kotlin.ir.symbols.IrSimpleFunctionSymbol
import org.jetbrains.kotlin.ir.symbols.impl.IrVariableSymbolImpl
import org.jetbrains.kotlin.ir.types.IrType
import org.jetbrains.kotlin.ir.types.IrTypeSystemContextImpl
import org.jetbrains.kotlin.ir.types.isSubtypeOf
import org.jetbrains.kotlin.ir.types.IrSimpleType
import org.jetbrains.kotlin.ir.types.classFqName
import org.jetbrains.kotlin.ir.types.classOrNull
import org.jetbrains.kotlin.ir.types.makeNotNull
import org.jetbrains.kotlin.ir.types.makeNullable
import org.jetbrains.kotlin.ir.types.typeOrNull
import org.jetbrains.kotlin.ir.types.starProjectedType
import org.jetbrains.kotlin.ir.types.typeWith
import org.jetbrains.kotlin.ir.util.defaultType
import org.jetbrains.kotlin.ir.util.fqNameWhenAvailable
import org.jetbrains.kotlin.ir.util.classId
import org.jetbrains.kotlin.ir.util.isNullable
import org.jetbrains.kotlin.ir.visitors.IrVisitorVoid
import org.jetbrains.kotlin.ir.visitors.acceptChildrenVoid
import org.jetbrains.kotlin.name.CallableId
import org.jetbrains.kotlin.name.ClassId
import org.jetbrains.kotlin.name.FqName
import org.jetbrains.kotlin.name.Name

/** Lowers every declaration placement through one ordered recipe fold. */
internal class WinRTCallSiteRecipeLowering private constructor(
    private val pluginContext: IrPluginContext,
    private val fromFile: IrFile?,
    private val resolver: CallSiteSymbolResolver,
    private val backendFactory: () -> WinRTDirectCallBackend,
) {
    private val reference by lazy {
        requiredCallSiteSymbol(
            "ComObjectReference",
            resolver.classSymbol(WINRT_COM_OBJECT_REFERENCE_FQ_NAME),
        ) ?: abortCallSiteLowering()
    }

    private val scalarFrame by lazy {
        requiredCallSiteSymbol(
            "NativeScalarScratchFrame",
            resolver.classSymbol(WINRT_NATIVE_SCALAR_SCRATCH_FRAME_FQ_NAME),
        ) ?: abortCallSiteLowering()
    }

    private val hStringFrame by lazy {
        requiredCallSiteSymbol(
            "NativeHStringReferenceFrame",
            resolver.classSymbol(WINRT_NATIVE_HSTRING_REFERENCE_FRAME_FQ_NAME),
        ) ?: abortCallSiteLowering()
    }

    private val winRTAbiArray by lazy {
        requiredCallSiteSymbol(
            "WinRTAbiArray",
            resolver.classSymbol(WINRT_ABI_ARRAY_FQ_NAME),
        ) ?: abortCallSiteLowering()
    }

    private val winRTAbiArrayCompanion by lazy {
        requiredCallSiteSymbol(
            "WinRTAbiArray.Companion",
            winRTAbiArray.owner.declarations.filterIsInstance<IrClass>()
                .singleOrNull { declaration -> declaration.name.asString() == "Companion" }
                ?.symbol,
        ) ?: abortCallSiteLowering()
    }

    private val winRTPlatformApi by lazy {
        requiredCallSiteSymbol(
            "WinRTPlatformApi",
            resolver.classSymbol(WINRT_PLATFORM_API_FQ_NAME),
        ) ?: abortCallSiteLowering()
    }

    private val hResult by lazy {
        requiredCallSiteSymbol("HResult", resolver.classSymbol(WINRT_HRESULT_FQ_NAME)) ?: abortCallSiteLowering()
    }

    private val structFrame by lazy {
        resolver.classSymbol(WINRT_NATIVE_STRUCT_SCRATCH_FRAME_FQ_NAME)
    }

    private val platformAbi by lazy {
        resolver.classSymbol(WINRT_PLATFORM_ABI_FQ_NAME)
    }

    private val winRTProjectionMarshalerClass by lazy {
        requiredCallSiteSymbol(
            "WinRTProjectionMarshaler",
            resolver.classSymbol(WINRT_PROJECTION_MARSHALER_FQ_NAME),
        ) ?: abortCallSiteLowering()
    }

    private val directCallBackend: WinRTDirectCallBackend by lazy {
        backendFactory()
    }

    // JVM already has these exact hooks. Calling them directly avoids inlining the
    // forwarding members on both exits of each reference scope.
    private fun referenceCall(member: String, jvm: String, result: String): IrSimpleFunctionSymbol {
        val reference = WINRT_COM_OBJECT_REFERENCE_FQ_NAME
        if (!directCallBackend.supportsNativeRecipeThunks) {
            resolver.topLevelFunction(WINRT_RUNTIME_PACKAGE_FQ_NAME, jvm, listOf(reference.asString()), result)?.let { return it }
        }
        return resolver.function(reference, member, emptyList(), result) ?: abortCallSiteLowering()
    }

    private val comReferenceBeginCall by lazy { referenceCall("beginCall", "beginComCall", "kotlin.Unit") }
    private val comReferenceEndCall by lazy { referenceCall("endCall", "endComCallJvm", "kotlin.Unit") }
    private val comReferenceActivePointer by lazy {
        referenceCall("pointerForActiveCall", "pointerForActiveComCall", WINRT_RAW_COM_PTR_FQ_NAME.asString())
    }

    private class ReceiverStateSymbols(
        val begin: IrSimpleFunctionSymbol,
        val pointer: IrSimpleFunctionSymbol,
        val end: IrSimpleFunctionSymbol,
    )

    private val nativeReceiverState: ReceiverStateSymbols? by lazy {
        if (!directCallBackend.supportsNativeRecipeThunks) return@lazy null
        val receiver = WINRT_COM_OBJECT_REFERENCE_FQ_NAME
        val state = WINRT_RUNTIME_PACKAGE_FQ_NAME.asString() + ".RawComObjectReferenceSupport?"
        val begin = resolver.function(receiver, "beginCallWithState", emptyList(), state) ?: return@lazy null
        val pointer = resolver.function(receiver, "pointerForCallState", listOf(state), WINRT_RAW_COM_PTR_FQ_NAME.asString()) ?: return@lazy null
        val end = resolver.function(receiver, "endCallWithState", listOf(state), "kotlin.Unit") ?: return@lazy null
        ReceiverStateSymbols(begin, pointer, end)
    }

    private val jvmObjectReceiverCalls: ReceiverStateSymbols? by lazy {
        if (directCallBackend.supportsNativeRecipeThunks) return@lazy null
        val target = "$WINRT_OBJECT_BASE_RECEIVER<*>"
        val begin = resolver.topLevelFunction(WINRT_RUNTIME_PACKAGE_FQ_NAME, "beginObjectCallJvm", listOf(target), "kotlin.Unit") ?: return@lazy null
        val pointer = resolver.topLevelFunction(WINRT_RUNTIME_PACKAGE_FQ_NAME, "pointerForActiveObjectCallJvm", listOf(target), WINRT_RAW_COM_PTR_FQ_NAME.asString()) ?: return@lazy null
        val end = resolver.topLevelFunction(WINRT_RUNTIME_PACKAGE_FQ_NAME, "endObjectCallJvm", listOf(target), "kotlin.Unit") ?: return@lazy null
        ReceiverStateSymbols(begin, pointer, end)
    }

    private val objectReceiverState: ReceiverStateSymbols? by lazy {
        val receiver = WINRT_OBJECT_BASE_RECEIVER
        val state = WINRT_RUNTIME_PACKAGE_FQ_NAME.asString() + ".RawComObjectReferenceSupport?"
        val begin = resolver.function(receiver, "beginObjectCallWithState", emptyList(), state) ?: return@lazy null
        val pointer = resolver.function(receiver, "pointerForObjectCallState", listOf(state), WINRT_RAW_COM_PTR_FQ_NAME.asString()) ?: return@lazy null
        val end = resolver.function(receiver, "endObjectCallWithState", listOf(state), "kotlin.Unit") ?: return@lazy null
        ReceiverStateSymbols(begin, pointer, end)
    }

    // A previous runtime has only the generic fallback. Require all three
    // symbols so the implementation that lends the pointer also ends the call.
    private val embeddedDelegateState: ReceiverStateSymbols? by lazy {
        if (!directCallBackend.supportsNativeRecipeThunks) return@lazy null
        val prefix = WINRT_RUNTIME_PACKAGE_FQ_NAME.asString()
        val reference = "$prefix.WinRTGeneratedDelegateReference"
        val begin = resolver.topLevelFunction(
            WINRT_RUNTIME_PACKAGE_FQ_NAME, "tryBeginEmbeddedDelegateCall",
            listOf("$prefix.WinRTProjectedDelegate?"), "$reference?",
        ) ?: return@lazy null
        val pointer = resolver.topLevelFunction(
            WINRT_RUNTIME_PACKAGE_FQ_NAME, "embeddedDelegateCallAbi", listOf(reference), WINRT_RAW_ADDRESS_FQ_NAME.asString(),
        ) ?: return@lazy null
        val end = resolver.topLevelFunction(
            WINRT_RUNTIME_PACKAGE_FQ_NAME, "endEmbeddedDelegateCall", listOf(reference), "kotlin.Unit",
        ) ?: return@lazy null
        ReceiverStateSymbols(begin, pointer, end)
    }

    private val acquireScalarScratchFrame: IrSimpleFunctionSymbol by lazy {
        requiredCallSiteSymbol(
            "acquireNativeScalarScratchFrame",
            resolver.topLevelFunction(WINRT_RUNTIME_PACKAGE_FQ_NAME, "acquireNativeScalarScratchFrame", listOf("kotlin.Boolean"), "io.github.composefluent.winrt.runtime.NativeScalarScratchFrame"),
        ) ?: abortCallSiteLowering()
    }

    private val scalarScratchFramePointerGetter: IrSimpleFunctionSymbol by lazy {
        requiredCallSiteSymbol(
            "NativeScalarScratchFrame.pointer",
            scalarFrame.propertyGetter("pointer"),
        ) ?: abortCallSiteLowering()
    }

    private val scalarScratchFrameConsumeOwnedHString: IrSimpleFunctionSymbol by lazy {
        requiredCallSiteSymbol(
            "NativeScalarScratchFrame.consumeOwnedHString",
            resolver.function(WINRT_NATIVE_SCALAR_SCRATCH_FRAME_FQ_NAME, "consumeOwnedHString", listOf(), "kotlin.String"),
        ) ?: abortCallSiteLowering()
    }

    // Successful accesses only index a fixed-size table. Missing optional symbols are
    // recorded by CallSiteSymbolResolver, like other unavailable runtime entry points.
    private val scalarReads = carrierTable()
    private val structReads = carrierTable()
    private val platformReads = carrierTable()
    private val platformWrites = carrierTable()

    private fun carrierTable() = arrayOfNulls<IrSimpleFunctionSymbol>(WinRTProjectionCallSiteAbiCarrier.entries.size)

    private val WinRTProjectionCallSiteAbiCarrier.accessorSuffix: String
        get() = when (this) {
            WinRTProjectionCallSiteAbiCarrier.ADDRESS -> "Pointer"
            WinRTProjectionCallSiteAbiCarrier.INT8 -> "Int8"
            WinRTProjectionCallSiteAbiCarrier.INT16 -> "Int16"
            WinRTProjectionCallSiteAbiCarrier.INT32 -> "Int32"
            WinRTProjectionCallSiteAbiCarrier.INT64 -> "Int64"
            WinRTProjectionCallSiteAbiCarrier.FLOAT32 -> "Float"
            WinRTProjectionCallSiteAbiCarrier.FLOAT64 -> "Double"
        }

    private inline fun Array<IrSimpleFunctionSymbol?>.resolve(
        carrier: WinRTProjectionCallSiteAbiCarrier,
        find: (suffix: String, type: String) -> IrSimpleFunctionSymbol?,
    ): IrSimpleFunctionSymbol? {
        this[carrier.ordinal]?.let { return it }
        return find(carrier.accessorSuffix, carrier.kotlinCarrierFqName.asString())?.also { this[carrier.ordinal] = it }
    }

    private val scalarScratchFrameClose: IrSimpleFunctionSymbol by lazy {
        requiredCallSiteSymbol(
            "NativeScalarScratchFrame.close",
            resolver.function(WINRT_NATIVE_SCALAR_SCRATCH_FRAME_FQ_NAME, "close", listOf(), "kotlin.Unit"),
        ) ?: abortCallSiteLowering()
    }

    private val acquireHStringReferenceFrame: IrSimpleFunctionSymbol by lazy {
        requiredCallSiteSymbol(
            "acquireInitializedNativeHStringReferenceFrame",
            resolver.topLevelFunction(WINRT_RUNTIME_PACKAGE_FQ_NAME, "acquireInitializedNativeHStringReferenceFrame", listOf("kotlin.String"), "io.github.composefluent.winrt.runtime.NativeHStringReferenceFrame"),
        ) ?: abortCallSiteLowering()
    }

    private val hStringReferenceFrameHandleGetter: IrSimpleFunctionSymbol by lazy {
        requiredCallSiteSymbol(
            "NativeHStringReferenceFrame.handle",
            hStringFrame.propertyGetter("handle"),
        ) ?: abortCallSiteLowering()
    }

    private val hStringReferenceFrameClose: IrSimpleFunctionSymbol by lazy {
        requiredCallSiteSymbol(
            "NativeHStringReferenceFrame.close",
            resolver.function(WINRT_NATIVE_HSTRING_REFERENCE_FRAME_FQ_NAME, "close", listOf(), "kotlin.Unit"),
        ) ?: abortCallSiteLowering()
    }

    private enum class NativeHStringInput { ReferenceFrame, Recipe, SingleSpan }

    private val winRTPinStringSpan: IrSimpleFunctionSymbol by lazy {
        // Older runtimes accept long inputs only when the compiler supplies the terminator.
        resolver.topLevelFunction(
            WINRT_RUNTIME_PACKAGE_FQ_NAME, "winRTPinStringSpan", listOf("kotlin.String", "kotlin.Int"), "kotlin.String",
        ) ?: winRTPinRecipeString
    }

    private val winRTPinRecipeString: IrSimpleFunctionSymbol by lazy {
        requiredCallSiteSymbol(
            "winRTPinRecipeString",
            resolver.topLevelFunction(WINRT_RUNTIME_PACKAGE_FQ_NAME, "winRTPinRecipeString", listOf("kotlin.String", "kotlin.Int"), "kotlin.String"),
        ) ?: abortCallSiteLowering()
    }

    private val winRTStringAddress: IrSimpleFunctionSymbol by lazy {
        requiredCallSiteSymbol(
            "winRTStringAddress",
            resolver.topLevelFunction(WINRT_RUNTIME_PACKAGE_FQ_NAME, "winRTStringAddress", listOf("kotlin.String", "kotlin.Int"), "io.github.composefluent.winrt.runtime.RawAddress"),
        ) ?: abortCallSiteLowering()
    }

    private val winRTStringLength: IrSimpleFunctionSymbol by lazy {
        requiredCallSiteSymbol(
            "winRTStringLength",
            resolver.topLevelFunction(WINRT_RUNTIME_PACKAGE_FQ_NAME, "winRTStringLength", listOf("kotlin.String"), "kotlin.Int"),
        ) ?: abortCallSiteLowering()
    }

    private val acquireStructScratchFrame: IrSimpleFunctionSymbol? by lazy {
        resolver.topLevelFunction(WINRT_RUNTIME_PACKAGE_FQ_NAME, "acquireNativeStructScratchFrame", listOf("kotlin.Long", "kotlin.Long", "kotlin.Boolean"), "io.github.composefluent.winrt.runtime.NativeStructScratchFrame")
    }

    private val structScratchFramePointerGetter: IrSimpleFunctionSymbol? by lazy {
        structFrame?.propertyGetter("pointer")
    }

    private val structScratchFrameClose: IrSimpleFunctionSymbol? by lazy {
        structFrame?.let {
            resolver.function(WINRT_NATIVE_STRUCT_SCRATCH_FRAME_FQ_NAME, "close", listOf(), "kotlin.Unit")
    }
    }

    private val platformAbiNullPointerGetter: IrSimpleFunctionSymbol? by lazy {
        platformAbi?.propertyGetter("nullPointer")
    }

    private val platformAbiNullComPtrGetter: IrSimpleFunctionSymbol? by lazy {
        platformAbi?.propertyGetter("nullComPtr")
    }

    private val rawComPtrAsAddress: IrSimpleFunctionSymbol? by lazy {
        resolver.function(WINRT_RAW_COM_PTR_FQ_NAME, "asRawAddress", emptyList(), "io.github.composefluent.winrt.runtime.RawAddress")
    }

    private val rawAddressAsComPtr: IrSimpleFunctionSymbol? by lazy {
        resolver.function(WINRT_RAW_ADDRESS_FQ_NAME, "asRawComPtr", emptyList(), "io.github.composefluent.winrt.runtime.RawComPtr")
    }

    private val platformAbiReadGuid: IrSimpleFunctionSymbol? by lazy {
        platformAbi?.let { resolver.function(WINRT_PLATFORM_ABI_FQ_NAME, "readGuid", listOf("io.github.composefluent.winrt.runtime.RawAddress"), "io.github.composefluent.winrt.runtime.Guid") }
    }

    private val platformAbiSlice: IrSimpleFunctionSymbol? by lazy {
        platformAbi?.let { resolver.function(WINRT_PLATFORM_ABI_FQ_NAME, "slice", listOf("io.github.composefluent.winrt.runtime.RawAddress", "kotlin.Long", "kotlin.Long"), "io.github.composefluent.winrt.runtime.RawAddress") }
    }

    private val platformAbiWriteGuid: IrSimpleFunctionSymbol? by lazy {
        platformAbi?.let { resolver.function(WINRT_PLATFORM_ABI_FQ_NAME, "writeGuid", listOf("io.github.composefluent.winrt.runtime.RawAddress", "io.github.composefluent.winrt.runtime.Guid"), "kotlin.Unit") }
    }

    private val platformAbiIsNullPointer: IrSimpleFunctionSymbol? by lazy {
        platformAbi?.functionNamedWithRegularParameterTypes(
            "isNull",
            listOf(WINRT_RAW_ADDRESS_FQ_NAME),
        )
    }

    private val beginManagedProjectionCall: IrSimpleFunctionSymbol by lazy {
        requiredCallSiteSymbol(
            "beginManagedProjectionCall",
            resolver.topLevelFunction(WINRT_RUNTIME_PACKAGE_FQ_NAME, "beginManagedProjectionCall",
                listOf("kotlin.Any", "io.github.composefluent.winrt.runtime.WinRTTypeHandle"), "$MANAGED_CALL?"),
        ) ?: abortCallSiteLowering()
    }

    private val endManagedProjectionCall: IrSimpleFunctionSymbol by lazy {
        requiredCallSiteSymbol(
            "endManagedProjectionCall",
            resolver.topLevelFunction(WINRT_RUNTIME_PACKAGE_FQ_NAME, "endManagedProjectionCall",
                listOf(MANAGED_CALL, "kotlin.Any"), "kotlin.Unit"),
        ) ?: abortCallSiteLowering()
    }

    private val tryBorrowManagedProjectionAbiCold by lazy {
        resolver.topLevelFunction(
            WINRT_RUNTIME_PACKAGE_FQ_NAME, "tryBorrowManagedProjectionAbiCold",
            listOf("kotlin.Any", "io.github.composefluent.winrt.runtime.WinRTTypeHandle"),
            "io.github.composefluent.winrt.runtime.RawAddress",
        )
    }

    private val tryBorrowWinRTManagedProjectionAbi: IrSimpleFunctionSymbol by lazy {
        requiredCallSiteSymbol(
            "tryBorrowWinRTManagedProjectionAbi",
            resolver.topLevelFunction(WINRT_RUNTIME_PACKAGE_FQ_NAME, "tryBorrowWinRTManagedProjectionAbi", listOf("kotlin.Any?", "io.github.composefluent.winrt.runtime.WinRTTypeHandle"), "io.github.composefluent.winrt.runtime.RawAddress"),
        ) ?: abortCallSiteLowering()
    }

    private val tryBorrowWinRTManagedInspectableAbi: IrSimpleFunctionSymbol by lazy {
        requiredCallSiteSymbol(
            "tryBorrowWinRTManagedInspectableAbi",
            resolver.topLevelFunction(WINRT_RUNTIME_PACKAGE_FQ_NAME, "tryBorrowWinRTManagedInspectableAbi", listOf("kotlin.Any?"), "io.github.composefluent.winrt.runtime.RawAddress"),
        ) ?: abortCallSiteLowering()
    }

    private val borrowDefaultPointer by lazy {
        resolver.topLevelFunction(WINRT_RUNTIME_PACKAGE_FQ_NAME, "borrowDefaultPointerForMarshaling",
            listOf("kotlin.Any?", "io.github.composefluent.winrt.runtime.WinRTTypeHandle?"), "kotlin.Any?")
    }

    private val projectedObjectInput: ReceiverStateSymbols? by lazy {
        val reference = "kotlin.Any?"
        val begin = resolver.topLevelFunction(WINRT_RUNTIME_PACKAGE_FQ_NAME,
            "beginProjectedObjectInput", listOf("kotlin.Any?"), reference) ?: return@lazy null
        val pointer = resolver.topLevelFunction(WINRT_RUNTIME_PACKAGE_FQ_NAME,
            "projectedObjectInputPointer", listOf(reference), WINRT_RAW_ADDRESS_FQ_NAME.asString()) ?: return@lazy null
        val end = resolver.topLevelFunction(WINRT_RUNTIME_PACKAGE_FQ_NAME,
            "endProjectedObjectInput", listOf(reference), "kotlin.Unit") ?: return@lazy null
        ReceiverStateSymbols(begin, pointer, end)
    }

    private val nativeInspectableInput: ReceiverStateSymbols? by lazy {
        val reference = "kotlin.Any?"
        val begin = resolver.topLevelFunction(WINRT_RUNTIME_PACKAGE_FQ_NAME,
            "tryBeginInspectableInput", listOf("kotlin.Any?"), reference) ?: return@lazy null
        val pointer = resolver.topLevelFunction(WINRT_RUNTIME_PACKAGE_FQ_NAME,
            "inspectableInputPointer", listOf(reference), WINRT_RAW_ADDRESS_FQ_NAME.asString()) ?: return@lazy null
        val end = resolver.topLevelFunction(WINRT_RUNTIME_PACKAGE_FQ_NAME,
            "endInspectableInput", listOf(reference), "kotlin.Unit") ?: return@lazy null
        ReceiverStateSymbols(begin, pointer, end)
    }

    private val nativeProjectionInput by lazy {
        resolver.classSymbol(FqName("io.github.composefluent.winrt.runtime.WinRTNativeProjectionInput"))
    }

    private val projectedInterfaceReference: IrSimpleFunctionSymbol by lazy {
        requiredCallSiteSymbol(
            "projectedInterfaceReference",
            resolver.topLevelFunction(WINRT_RUNTIME_PACKAGE_FQ_NAME, "projectedInterfaceReference", listOf("kotlin.Any", "io.github.composefluent.winrt.runtime.WinRTTypeHandle"), "io.github.composefluent.winrt.runtime.ComObjectReference?"),
        ) ?: abortCallSiteLowering()
    }

    private val prepareProjectedInterfaceCall: IrSimpleFunctionSymbol by lazy {
        requiredCallSiteSymbol(
            "prepareProjectedInterfaceCall",
            resolver.topLevelFunction(WINRT_RUNTIME_PACKAGE_FQ_NAME, "prepareProjectedInterfaceCall", listOf("kotlin.Any", "io.github.composefluent.winrt.runtime.WinRTTypeHandle", "io.github.composefluent.winrt.runtime.ComObjectReference?"), "io.github.composefluent.winrt.runtime.WinRTProjectionMarshaler?"),
        ) ?: abortCallSiteLowering()
    }

    private val winRTProjectionMarshalerAbiGetter: IrSimpleFunctionSymbol by lazy {
        requiredCallSiteSymbol(
            "WinRTProjectionMarshaler.abi",
            winRTProjectionMarshalerClass.propertyGetter("abi"),
        ) ?: abortCallSiteLowering()
    }

    private val nativeInputHelpers by lazy {
        if (!directCallBackend.supportsNativeRecipeThunks) null else resolveNativeInputHelpers { name, args, result ->
            resolver.topLevelFunction(WINRT_RUNTIME_PACKAGE_FQ_NAME, name, args, result)
        }
    }

    // Older runtimes still use the expanded cleanup below.
    private val endProjectedInterfaceCallJvm: IrSimpleFunctionSymbol? by lazy {
        if (directCallBackend.supportsNativeRecipeThunks) return@lazy null
        val marshaler = "$WINRT_PROJECTION_MARSHALER_FQ_NAME?"
        resolver.topLevelFunction(
            WINRT_RUNTIME_PACKAGE_FQ_NAME, "endProjectedInterfaceCallJvm",
            listOf("kotlin.Any?", "$MANAGED_CALL?", marshaler, "$WINRT_COM_OBJECT_REFERENCE_FQ_NAME?"),
            "kotlin.Unit",
        )
    }

    private val releaseWinRTProjectionCallMarshaler: IrSimpleFunctionSymbol by lazy {
        requiredCallSiteSymbol(
            "releaseWinRTProjectionCallMarshaler",
            resolver.topLevelFunction(WINRT_RUNTIME_PACKAGE_FQ_NAME, "releaseWinRTProjectionCallMarshaler", listOf("io.github.composefluent.winrt.runtime.WinRTProjectionMarshaler", "kotlin.Any?"), "kotlin.Unit"),
        ) ?: abortCallSiteLowering()
    }

    private val winRTKeepAlive: IrSimpleFunctionSymbol by lazy {
        requiredCallSiteSymbol(
            "winRTKeepAlive",
            resolver.topLevelFunction(WINRT_RUNTIME_PACKAGE_FQ_NAME, "winRTKeepAlive", listOf("kotlin.Any?"), "kotlin.Unit"),
        ) ?: abortCallSiteLowering()
    }

    private val winRTAbiArrayAllocateInput: IrSimpleFunctionSymbol by lazy {
        requiredCallSiteSymbol(
            "WinRTAbiArray.allocateInput",
            resolver.function(requireNotNull(winRTAbiArrayCompanion.owner.fqNameWhenAvailable), "allocateInput", listOf("kotlin.Int", "kotlin.Int", "kotlin.Int"), "io.github.composefluent.winrt.runtime.WinRTAbiArray"),
        ) ?: abortCallSiteLowering()
    }

    private val winRTAbiArrayDataGetter: IrSimpleFunctionSymbol by lazy {
        requiredCallSiteSymbol(
            "WinRTAbiArray.data",
            winRTAbiArray.propertyGetter("data"),
        ) ?: abortCallSiteLowering()
    }

    private val winRTAbiArrayClose: IrSimpleFunctionSymbol by lazy {
        requiredCallSiteSymbol(
            "WinRTAbiArray.close",
            resolver.function(WINRT_ABI_ARRAY_FQ_NAME, "close", emptyList(), "kotlin.Unit"),
        ) ?: abortCallSiteLowering()
    }

    private val nativeStringMarshallerFromAbi: IrSimpleFunctionSymbol by lazy {
        requiredCallSiteSymbol(
            "NativeStringMarshaller.fromAbi",
            resolver.function(WINRT_NATIVE_STRING_MARSHALLER_FQ_NAME, "fromAbi", listOf("io.github.composefluent.winrt.runtime.RawAddress"), "kotlin.String"),
        ) ?: abortCallSiteLowering()
    }

    private val createHStringInputArray: IrSimpleFunctionSymbol by lazy {
        requiredCallSiteSymbol(
            "createHStringInputArray",
            resolver.topLevelFunction(
                WINRT_RUNTIME_PACKAGE_FQ_NAME, "createHStringInputArray",
                listOf("kotlin.Array<*>"), WINRT_ABI_ARRAY_FQ_NAME.asString(),
            ),
        ) ?: abortCallSiteLowering()
    }

    private val nativeStringMarshallerDisposeAbi: IrSimpleFunctionSymbol by lazy {
        requiredCallSiteSymbol(
            "NativeStringMarshaller.disposeAbi",
            resolver.function(WINRT_NATIVE_STRING_MARSHALLER_FQ_NAME, "disposeAbi", listOf("io.github.composefluent.winrt.runtime.RawAddress"), "kotlin.Unit"),
        ) ?: abortCallSiteLowering()
    }

    private val winRTProjectionInboundRetainAddress: IrSimpleFunctionSymbol by lazy {
        requiredCallSiteSymbol(
            "winRTProjectionInboundRetainAddress",
            resolver.topLevelFunction(WINRT_RUNTIME_PACKAGE_FQ_NAME, "winRTProjectionInboundRetainAddress", listOf("io.github.composefluent.winrt.runtime.RawAddress"), "io.github.composefluent.winrt.runtime.RawAddress"),
        ) ?: abortCallSiteLowering()
    }

    private val tryConsumeOwnedRuntimeClassRcw: IrSimpleFunctionSymbol by lazy {
        requiredCallSiteSymbol(
            "tryConsumeOwnedRuntimeClassRcw",
            resolver.topLevelFunction(WINRT_RUNTIME_PACKAGE_FQ_NAME, "tryConsumeOwnedRuntimeClassRcw", listOf("io.github.composefluent.winrt.runtime.RawAddress", "kotlin.reflect.KClass<*>"), "kotlin.Any?"),
        ) ?: abortCallSiteLowering()
    }

    private val tryFindOwnedRuntimeClassRcwCandidate: IrSimpleFunctionSymbol by lazy {
        requiredCallSiteSymbol(
            "tryFindOwnedRuntimeClassRcwCandidate",
            resolver.topLevelFunction(WINRT_RUNTIME_PACKAGE_FQ_NAME, "tryFindOwnedRuntimeClassRcwCandidate", listOf("io.github.composefluent.winrt.runtime.RawAddress"), "kotlin.Any?"),
        ) ?: abortCallSiteLowering()
    }

    private val isLiveRuntimeClassRcwCandidate: IrSimpleFunctionSymbol by lazy {
        nativeInputHelpers?.live ?: requiredCallSiteSymbol(
            "isLiveRuntimeClassRcwCandidate",
            resolver.topLevelFunction(WINRT_RUNTIME_PACKAGE_FQ_NAME, "isLiveRuntimeClassRcwCandidate", listOf("io.github.composefluent.winrt.runtime.WinRTObjectBase<*>"), "kotlin.Boolean"),
        ) ?: abortCallSiteLowering()
    }

    private val winRTPlatformApiReleaseRaw: IrSimpleFunctionSymbol by lazy {
        requiredCallSiteSymbol(
            "WinRTPlatformApi.releaseRaw",
            resolver.function(WINRT_PLATFORM_API_FQ_NAME, "releaseRaw", listOf("io.github.composefluent.winrt.runtime.RawAddress"), "kotlin.UInt"),
        ) ?: abortCallSiteLowering()
    }

    private val winRTPlatformApiCoTaskMemFreeRaw: IrSimpleFunctionSymbol by lazy {
        requiredCallSiteSymbol(
            "WinRTPlatformApi.coTaskMemFreeRaw",
            resolver.function(WINRT_PLATFORM_API_FQ_NAME, "coTaskMemFreeRaw", listOf("io.github.composefluent.winrt.runtime.RawAddress"), "kotlin.Unit"),
        ) ?: abortCallSiteLowering()
    }

    private val hResultConstructor: IrConstructorSymbol by lazy {
        requiredCallSiteSymbol(
            "HResult constructor",
            hResult.singleValueConstructor(),
        ) ?: abortCallSiteLowering()
    }

    private val hResultIsFailureGetter: IrSimpleFunctionSymbol by lazy {
        requiredCallSiteSymbol(
            "HResult.isFailure",
            hResult.propertyGetter("isFailure"),
        ) ?: abortCallSiteLowering()
    }

    private val hResultRequireSuccess: IrSimpleFunctionSymbol by lazy {
        requiredCallSiteSymbol(
            "HResult.requireSuccess",
            resolver.function(WINRT_HRESULT_FQ_NAME, "requireSuccess", listOf("kotlin.String"), "io.github.composefluent.winrt.runtime.HResult"),
        ) ?: abortCallSiteLowering()
    }

    // Match HResult.requireSuccess without copying its failure path into every JVM caller.
    private val jvmHResultCheck by lazy {
        if (directCallBackend.supportsNativeRecipeThunks) null else resolver.function(
            FqName("io.github.composefluent.winrt.runtime.ExceptionHelpers"),
            "throwExceptionForHR", listOf("kotlin.Int", "kotlin.String"), "kotlin.Unit",
        )
    }

    private fun checkCallResult(builder: DeclarationIrBuilder, result: IrVariable): IrExpression {
        val operation = builder.irString("WinRT call")
        jvmHResultCheck?.let { check ->
            return resolver.memberCall(
                builder, check, builder.irGetObject((check.owner.parent as IrClass).symbol),
                listOf(builder.irGet(result), operation),
            )
        }
        return builder.irCall(hResultRequireSuccess).apply {
            arguments[0] = builder.irCall(hResultConstructor).apply { arguments[0] = builder.irGet(result) }
            arguments[1] = operation
        }
    }

    private val winRTConsumeOwnedHStringScalarResult: IrSimpleFunctionSymbol by lazy {
        requiredCallSiteSymbol(
            "winRTConsumeOwnedHStringScalarResult",
            resolver.topLevelFunction(WINRT_RUNTIME_PACKAGE_FQ_NAME, "winRTConsumeOwnedHStringScalarResult", listOf("kotlin.Long", "kotlin.Int", "kotlin.Boolean"), "kotlin.String"),
        ) ?: abortCallSiteLowering()
    }

    private val winRTAdoptProjectedInterfaceReference by lazy {
        resolver.topLevelFunction(
            WINRT_RUNTIME_PACKAGE_FQ_NAME, "winRTAdoptProjectedInterfaceReference",
            listOf(WINRT_RAW_ADDRESS_FQ_NAME.asString(), WINRT_GUID_FQ_NAME.asString()),
            WINRT_IUNKNOWN_REFERENCE_FQ_NAME.asString(),
        )
    }

    private val winRTAdoptInspectableFactoryResult by lazy {
        resolver.topLevelFunction(
            WINRT_RUNTIME_PACKAGE_FQ_NAME,
            "winRTAdoptInspectableFactoryResult",
            listOf(
                "kotlin.Long", "kotlin.Int",
                WINRT_GUID_FQ_NAME.asString(), WINRT_REFERENCE_MARSHALING_TYPE_FQ_NAME.asString(),
            ),
            WINRT_INSPECTABLE_REFERENCE_FQ_NAME.asString(),
        )
    }

    private val winRTCheckReferenceScalarResultFailure: IrSimpleFunctionSymbol by lazy {
        requiredCallSiteSymbol(
            "winRTCheckReferenceScalarResultFailure",
            resolver.topLevelFunction(WINRT_RUNTIME_PACKAGE_FQ_NAME, "winRTCheckReferenceScalarResultFailure",
                listOf("kotlin.Long", "kotlin.Int"), "kotlin.Unit"),
        ) ?: abortCallSiteLowering()
    }

    private val winRTScalarResultRecord: IrSimpleFunctionSymbol? by lazy {
        resolver.topLevelFunction(WINRT_RUNTIME_PACKAGE_FQ_NAME, "winRTScalarResultRecord", listOf(), "io.github.composefluent.winrt.runtime.RawAddress")
    }

    private val winRTScalarResultHResult: IrSimpleFunctionSymbol? by lazy {
        resolver.topLevelFunction(WINRT_RUNTIME_PACKAGE_FQ_NAME, "winRTScalarResultHResult", listOf("io.github.composefluent.winrt.runtime.RawAddress"), "kotlin.Int")
    }

    private val winRTScalarResultValue: IrSimpleFunctionSymbol? by lazy {
        resolver.topLevelFunction(WINRT_RUNTIME_PACKAGE_FQ_NAME, "winRTScalarResultValue", listOf("io.github.composefluent.winrt.runtime.RawAddress"), "io.github.composefluent.winrt.runtime.RawAddress")
    }

    private val winRTWideScalarResultFloat64: IrSimpleFunctionSymbol? by lazy {
        resolver.topLevelFunction(WINRT_RUNTIME_PACKAGE_FQ_NAME, "winRTWideScalarResultFloat64", listOf("kotlin.Long"), "kotlin.Double")
    }

    private val winRTPackedScalarResultHResult: IrSimpleFunctionSymbol by lazy {
        requiredCallSiteSymbol(
            "winRTPackedScalarResultHResult",
            resolver.topLevelFunction(WINRT_RUNTIME_PACKAGE_FQ_NAME, "winRTPackedScalarResultHResult", listOf("kotlin.Long"), "kotlin.Int"),
        ) ?: abortCallSiteLowering()
    }

    private val winRTPackedScalarResultInt8: IrSimpleFunctionSymbol by lazy {
        requiredCallSiteSymbol(
            "winRTPackedScalarResultInt8",
            resolver.topLevelFunction(WINRT_RUNTIME_PACKAGE_FQ_NAME, "winRTPackedScalarResultInt8", listOf("kotlin.Long"), "kotlin.Byte"),
        ) ?: abortCallSiteLowering()
    }

    private val winRTPackedScalarResultInt16: IrSimpleFunctionSymbol by lazy {
        requiredCallSiteSymbol(
            "winRTPackedScalarResultInt16",
            resolver.topLevelFunction(WINRT_RUNTIME_PACKAGE_FQ_NAME, "winRTPackedScalarResultInt16", listOf("kotlin.Long"), "kotlin.Short"),
        ) ?: abortCallSiteLowering()
    }

    private val winRTPackedScalarResultInt32: IrSimpleFunctionSymbol by lazy {
        requiredCallSiteSymbol(
            "winRTPackedScalarResultInt32",
            resolver.topLevelFunction(WINRT_RUNTIME_PACKAGE_FQ_NAME, "winRTPackedScalarResultInt32", listOf("kotlin.Long"), "kotlin.Int"),
        ) ?: abortCallSiteLowering()
    }

    private val winRTPackedScalarResultFloat32: IrSimpleFunctionSymbol by lazy {
        requiredCallSiteSymbol(
            "winRTPackedScalarResultFloat32",
            resolver.topLevelFunction(WINRT_RUNTIME_PACKAGE_FQ_NAME, "winRTPackedScalarResultFloat32", listOf("kotlin.Long"), "kotlin.Float"),
        ) ?: abortCallSiteLowering()
    }

    private val primitiveSymbols: PrimitiveCallSiteSymbols by lazy {
        requiredCallSiteSymbol(
            "PrimitiveCallSiteSymbols",
            PrimitiveCallSiteSymbols.create(resolver),
        ) ?: abortCallSiteLowering()
    }

    private val freshDelegateInputs = java.util.IdentityHashMap<IrSimpleFunction, Set<org.jetbrains.kotlin.ir.symbols.IrValueSymbol>>()

    private val readOwnedInspectable by lazy {
        resolver.topLevelFunction(
            WINRT_RUNTIME_PACKAGE_FQ_NAME, "readOwnedInspectable",
            listOf(WINRT_COM_OBJECT_REFERENCE_FQ_NAME.asString(), "kotlin.Int"), "kotlin.Any?",
        )
    }

    private val readOwnedInterfaceGetter by lazy {
        resolver.topLevelFunction(
            WINRT_RUNTIME_PACKAGE_FQ_NAME, "winRTReadOwnedInterfaceGetter",
            listOf(WINRT_COM_OBJECT_REFERENCE_FQ_NAME.asString(), "kotlin.Int"), WINRT_RAW_ADDRESS_FQ_NAME.asString(),
        )
    }

    private val objectOwnedInspectable by lazy {
        resolver.topLevelFunction(
            WINRT_RUNTIME_PACKAGE_FQ_NAME, "readOwnedInspectable",
            listOf("$WINRT_OBJECT_BASE_RECEIVER<*>", "kotlin.Int"), "kotlin.Any?",
        )
    }

    private val objectOwnedInterfaceGetter by lazy {
        resolver.topLevelFunction(
            WINRT_RUNTIME_PACKAGE_FQ_NAME, "winRTReadOwnedInterfaceGetter",
            listOf("$WINRT_OBJECT_BASE_RECEIVER<*>", "kotlin.Int"), WINRT_RAW_ADDRESS_FQ_NAME.asString(),
        )
    }

    private val nativeCaptureInputs = java.util.IdentityHashMap<IrSimpleFunction, Map<org.jetbrains.kotlin.ir.symbols.IrValueSymbol, IrSimpleFunctionSymbol>>()

    var lastFailureDetail: String? = null
        private set

    fun lowerPlan(
        function: IrSimpleFunction,
        descriptor: WinRTProjectionCallSiteDescriptor,
        callerOwnedConstructor: IrConstructorSymbol?,
        pluginContext: IrPluginContext,
        freshDelegateParameterIndices: Set<Int> = emptySet(),
        nativeCaptureFactories: Map<Int, IrSimpleFunctionSymbol> = emptyMap(),
    ): Boolean {
        val foldedSlots = mutableListOf<FoldedSlot>()
        var parameterIndex = 2
        descriptor.slots.forEach { slot ->
            val folded = if (slot.functionParameterCount == 0) {
                FoldedSlot(slot, null)
            } else {
                FoldedSlot(slot, parameterIndex).also { parameterIndex += slot.functionParameterCount }
            }
            foldedSlots += folded
        }
        if (parameterIndex != descriptor.functionParameterCount + 2) return false

        val parameters = function.regularParameters()
        if (freshDelegateParameterIndices.isNotEmpty()) {
            freshDelegateInputs[function] = freshDelegateParameterIndices.mapTo(mutableSetOf()) { parameters[it].symbol }
        }
        if (nativeCaptureFactories.isNotEmpty()) {
            nativeCaptureInputs[function] = nativeCaptureFactories.mapKeys { (index, _) -> parameters[index].symbol }
        }
        val builder = DeclarationIrBuilder(pluginContext, function.symbol, function.startOffset, function.endOffset)
        val invoke: (LoweringState) -> IrExpression? = { state ->
            emitInvocation(
                builder,
                function,
                descriptor,
                callerOwnedConstructor,
                parameters,
                pluginContext,
                state,
            )
        }
        val emitPlan = foldedSlots.asReversed().fold(invoke) { continuation, folded ->
            { state -> emitSlot(builder, function, descriptor, folded, parameters, pluginContext, state, continuation) }
        }
        lastFailureDetail = null
        function.body = builder.irBlockBody {
            val objectReceiver = parameters[0].type.classFqName == WINRT_OBJECT_BASE_RECEIVER
            emitFusedScalarOrVoidCall(builder, function, descriptor, foldedSlots, parameters, pluginContext)?.let { result ->
                +builder.irReturn(result)
                return@irBlockBody
            }
            emitOwnedInterfaceGetter(builder, function, descriptor, parameters, pluginContext)?.let { result ->
                +builder.irReturn(result)
                return@irBlockBody
            }
            fun receiverCall(symbol: IrSimpleFunctionSymbol, state: IrVariable? = null): IrExpression =
                builder.irCall(symbol).apply {
                    arguments[0] = builder.irGet(parameters[0])
                    if (state != null) arguments[1] = builder.irGet(state)
                }

            // An older runtime or JVM keeps its compact two-hook lifetime contract.
            val jvmObjectCalls = if (objectReceiver) jvmObjectReceiverCalls else null
            val hooks = when {
                jvmObjectCalls != null -> null
                objectReceiver -> requireNotNull(objectReceiverState)
                else -> nativeReceiverState
            }
            val state = if (hooks != null) {
                irTemporary(receiverCall(hooks.begin), nameHint = "receiverState")
            } else {
                +receiverCall(jvmObjectCalls?.begin ?: comReferenceBeginCall)
                null
            }
            val pointer = { receiverCall(hooks?.pointer ?: jvmObjectCalls?.pointer ?: comReferenceActivePointer, state) }
            val body = try {
                emitSingleSlotCodecIfPossible(builder, function, descriptor, parameters, pluginContext, pointer)
                    ?: emitScalarResultInvocationIfPossible(
                        builder = builder,
                        function = function,
                        descriptor = descriptor,
                        foldedSlots = foldedSlots,
                        parameters = parameters,
                        pluginContext = pluginContext,
                        receiverPointer = pointer,
                    )
                    ?: emitPlan(LoweringState(receiverPointer = pointer))
            } catch (failure: CallSiteLoweringAborted) {
                lastFailureDetail = failure.message
                null
            } ?: run {
                if (lastFailureDetail == null) lastFailureDetail = "recipe emission returned no complete expression"
                return false
            }
            +builder.irReturn(builder.irTry(
                type = function.returnType,
                tryResult = body,
                catches = emptyList(),
                finallyExpression = receiverCall(hooks?.end ?: jvmObjectCalls?.end ?: comReferenceEndCall, state),
            ))
        }
        return true
    }

    internal fun encodeNativeCaptureValue(
        builder: DeclarationIrBuilder, recipe: WinRTProjectionCallSiteRecipe, value: IrExpression,
    ): IrExpression? = primitiveSymbols.toAbi(builder, recipe, value)

    // Custom codecs and opaque dependency bodies must keep their own factory.
    private fun WinRTProjectionCallSiteRecipe.isStandardInspectableInput(): Boolean {
        val codec = callables ?: return false
        if (!nullable || !codec.scopedNativeInspectable || codec.copyFromAbi.isNotEmpty() ||
            codec.carrierProperty != "abi" || codec.closeMarshaler != "close" ||
            children.singleOrNull()?.referenceAccess != WinRTProjectionCallSiteReferenceAccess.MANAGED_INSPECTABLE
        ) return false
        val factory = codec.createMarshalerSymbol?.owner ?: return false
        val expression = when (val body = factory.body) {
            is IrExpressionBody -> body.expression
            is IrBlockBody -> (body.statements.singleOrNull() as? IrReturn)?.value
            else -> null
        }
        val call = expression as? IrCall ?: return false
        return call.symbol.owner.fqNameWhenAvailable?.asString() == "$WINRT_RUNTIME_PACKAGE_FQ_NAME.WinRTObjectMarshaller.createInputMarshaler" &&
            (call.arguments.lastOrNull() as? IrGetValue)?.symbol == factory.regularParameters().singleOrNull()?.symbol
    }

    private fun emitFusedScalarOrVoidCall(
        builder: DeclarationIrBuilder,
        function: IrSimpleFunction,
        descriptor: WinRTProjectionCallSiteDescriptor,
        slots: List<FoldedSlot>,
        parameters: List<IrValueParameter>,
        pluginContext: IrPluginContext,
    ): IrExpression? {
        if (descriptor.hResultPolicy != WinRTProjectionCallSiteHResultPolicy.CHECK) return null
        val prefix = if (directCallBackend.supportsNativeRecipeThunks) "winRTNative" else "winRTJvm"
        val receiver = when (parameters.first().type.classFqName) {
            WINRT_OBJECT_BASE_RECEIVER -> "$WINRT_OBJECT_BASE_RECEIVER<*>"
            WINRT_COM_OBJECT_REFERENCE_FQ_NAME -> WINRT_COM_OBJECT_REFERENCE_FQ_NAME.asString()
            else -> return null
        }
        if (slots.size == 2 && parameters.size == 4 && function.returnType == pluginContext.irBuiltIns.unitType &&
            parameters[0].type.classFqName == WINRT_COM_OBJECT_REFERENCE_FQ_NAME &&
            parameters[2].type == pluginContext.irBuiltIns.anyNType && parameters[3].type == pluginContext.irBuiltIns.intType &&
            slots.all { it.slot.direction == WinRTProjectionCallSiteSlotDirection.IN && it.slot.functionParameterCount == 1 } &&
            slots[1].slot.recipe.kind == WinRTProjectionCallSiteRecipeKind.VALUE &&
            slots[1].slot.recipe.abiCarriers.singleOrNull() == WinRTProjectionCallSiteAbiCarrier.INT32
        ) {
            val invoke = nativeInputHelpers?.invokeInspectableI32 ?: return null
            if (!slots[0].slot.recipe.isStandardInspectableInput()) return null
            return resolver.topLevelCall(builder, invoke, parameters.map { builder.irGet(it) })
        }
        if (slots.isEmpty() && parameters.size == 2 && function.returnType == pluginContext.irBuiltIns.unitType) {
            val invoke = resolver.topLevelFunction(
                WINRT_RUNTIME_PACKAGE_FQ_NAME, prefix + "InvokeNoArgs", listOf(receiver, "kotlin.Int"), "kotlin.Unit",
            ) ?: return null
            return resolver.topLevelCall(builder, invoke, parameters.map { builder.irGet(it) })
        }
        val slot = slots.singleOrNull()?.slot ?: return null
        if (parameters.size == 3 && function.returnType == pluginContext.irBuiltIns.unitType &&
            parameters[2].type == pluginContext.irBuiltIns.anyNType &&
            slot.direction == WinRTProjectionCallSiteSlotDirection.IN && slot.functionParameterCount == 1 &&
            slot.recipe.isStandardInspectableInput()
        ) {
            val invoke = resolveInvokeInspectable(prefix, receiver) { name, args, result ->
                resolver.topLevelFunction(WINRT_RUNTIME_PACKAGE_FQ_NAME, name, args, result)
            } ?: return null
            return resolver.topLevelCall(builder, invoke, parameters.map { builder.irGet(it) })
        }
        val carrier = slot.recipe.abiCarriers.singleOrNull() ?: return null
        if (directCallBackend.supportsNativeRecipeThunks && parameters.size == 2 &&
            slot.direction == WinRTProjectionCallSiteSlotDirection.RETURN &&
            slot.ownership == WinRTProjectionCallSiteOwnership.OWNED && carrier == WinRTProjectionCallSiteAbiCarrier.ADDRESS
        ) {
            val result = function.returnType.callSiteTypeName()
            val getter = resolveNativeOwnedGetter(
                slot.recipe.kind, result, slot.recipe.callables?.ownedGetterSymbol?.owner?.ownedGetterAbiType(),
            ) { name ->
                resolver.topLevelFunction(WINRT_RUNTIME_PACKAGE_FQ_NAME, name, listOf(receiver, "kotlin.Int"), result)
            } ?: return null
            return resolver.topLevelCall(builder, getter, parameters.map { builder.irGet(it) })
        }
        if (!isScalarValueRecipe(slot.recipe) || slot.recipe.kind == WinRTProjectionCallSiteRecipeKind.PROJECTION) return null
        if (slot.direction == WinRTProjectionCallSiteSlotDirection.IN) {
            if (carrier != WinRTProjectionCallSiteAbiCarrier.INT32 || slot.functionParameterCount != 1 ||
                function.returnType != pluginContext.irBuiltIns.unitType || slot.recipe.hasInputPostCall()
            ) return null
            val write = resolver.topLevelFunction(
                WINRT_RUNTIME_PACKAGE_FQ_NAME, prefix + "WriteI32", listOf(receiver, "kotlin.Int", "kotlin.Int"), "kotlin.Unit",
            ) ?: return null
            return emitScalarInputSlots(builder, function, slots, 0, parameters, pluginContext, emptyList(), emptyList()) { inputs, owners ->
                if (owners.isNotEmpty()) return@emitScalarInputSlots null
                val word = inputs.singleOrNull()?.words?.singleOrNull() ?: return@emitScalarInputSlots null
                val value = primitiveSymbols.normalizeCarrier(builder, carrier, word) ?: return@emitScalarInputSlots null
                builder.irCall(write).apply {
                    arguments[0] = builder.irGet(parameters[0])
                    arguments[1] = builder.irGet(parameters[1])
                    arguments[2] = value
                }
            }
        }
        if (slot.direction != WinRTProjectionCallSiteSlotDirection.RETURN || parameters.size != 2 ||
            slot.ownership != WinRTProjectionCallSiteOwnership.NONE
        ) return null
        val read = resolver.topLevelFunction(
            WINRT_RUNTIME_PACKAGE_FQ_NAME, prefix + "ReadPacked32", listOf(receiver, "kotlin.Int"), "kotlin.Int",
        ) ?: return null
        val raw = builder.irCall(read).apply {
            arguments[0] = builder.irGet(parameters[0])
            arguments[1] = builder.irGet(parameters[1])
        }
        val value = when (carrier) {
            WinRTProjectionCallSiteAbiCarrier.INT8 -> builder.irCall(primitiveSymbols.intToByte).apply { arguments[0] = raw }
            WinRTProjectionCallSiteAbiCarrier.INT16 -> builder.irCall(primitiveSymbols.intToShort).apply { arguments[0] = raw }
            WinRTProjectionCallSiteAbiCarrier.INT32 -> raw
            else -> return null
        }
        val storage = OutputStorage(emptyList(), emptyList(), null, directScalarValue = { value })
        return decodeDirectResult(builder, function.returnType, slot.recipe, storage, slot, pluginContext)
    }

    private fun emitOwnedInterfaceGetter(
        builder: DeclarationIrBuilder,
        function: IrSimpleFunction,
        descriptor: WinRTProjectionCallSiteDescriptor,
        parameters: List<IrValueParameter>,
        pluginContext: IrPluginContext,
    ): IrExpression? {
        val objectReceiver = parameters[0].type.classFqName == WINRT_OBJECT_BASE_RECEIVER
        val slot = descriptor.slots.singleOrNull() ?: return null
        if (slot.direction != WinRTProjectionCallSiteSlotDirection.RETURN ||
            !slot.isSingleConsumingOwnedProjection(descriptor) ||
            slot.abiCarriers.singleOrNull() != WinRTProjectionCallSiteAbiCarrier.ADDRESS
        ) return null
        val codec = slot.recipe.callables ?: return null
        if (codec.ownedGetterSymbol != null || codec.fromReferenceValueSymbol != null) return null
        if (function.returnType == pluginContext.irBuiltIns.anyNType &&
            slot.ownership == WinRTProjectionCallSiteOwnership.OWNED &&
            slot.recipe.storageRecipe.kind == WinRTProjectionCallSiteRecipeKind.COM_REFERENCE
        ) {
            (if (objectReceiver) objectOwnedInspectable else readOwnedInspectable)?.let { read ->
                return resolver.topLevelCall(builder, read, parameters.map { builder.irGet(it) })
            }
        }
        if (!directCallBackend.supportsNativeRecipeThunks) return null
        val read = (if (objectReceiver) objectOwnedInterfaceGetter else readOwnedInterfaceGetter) ?: return null
        val owned = resolver.topLevelCall(builder, read, parameters.map { builder.irGet(it) })
        return decodeDirectResult(
            builder, function.returnType, slot.recipe,
            OutputStorage(emptyList(), emptyList(), null, directScalarValue = { owned }), slot, pluginContext,
        )
    }

    internal fun decodeNativeCaptureValue(
        builder: DeclarationIrBuilder, recipe: WinRTProjectionCallSiteRecipe, type: IrType, value: IrExpression,
    ): IrExpression? = primitiveSymbols.fromAbi(builder, recipe, type, value)

    internal fun decodeDirectInboundValue(
        builder: DeclarationIrBuilder,
        recipe: WinRTProjectionCallSiteRecipe,
        projectedType: IrType,
        abiValue: IrExpression,
        pluginContext: IrPluginContext,
    ): IrExpression? {
        // C++/WinRT event producers pass a borrowed delegate address directly to the typed
        // semantic body. Do not treat this carrier as an owning COM-reference result.
        if (recipe.isDirectInboundRawAddress) {
            return normalizeInboundCarrier(builder, WinRTProjectionCallSiteAbiCarrier.ADDRESS, abiValue)
        }
        if (recipe.kind !in DIRECT_INBOUND_LOWERING_RECIPE_KINDS || recipe.abiCarriers.size != 1) return null
        val carrier = recipe.abiCarriers.single()
        val normalized = normalizeInboundCarrier(builder, carrier, abiValue) ?: return null
        val decodedAbi = if (recipe.storageRecipe.kind == WinRTProjectionCallSiteRecipeKind.COM_REFERENCE &&
            recipe.inboundDecodeConsumesOwnedComReference
        ) {
            builder.irCall(winRTProjectionInboundRetainAddress).apply { arguments[0] = normalized }
        } else {
            normalized
        }
        val slot = WinRTProjectionCallSiteSlot(
            direction = WinRTProjectionCallSiteSlotDirection.RETURN,
            ownership = WinRTProjectionCallSiteSlotDirection.RETURN.ownership(recipe.requiresNativeOwnership),
            recipe = recipe,
        ).requireLowerable()
        return decodeDirectResult(
            builder = builder,
            returnType = projectedType,
            recipe = recipe,
            storage = OutputStorage(
                addresses = emptyList(),
                scalarFrames = emptyList(),
                structFrame = null,
                directScalarValue = { decodedAbi },
            ),
            slot = slot,
            pluginContext = pluginContext,
        )
    }

    internal fun emitDirectInboundResult(
        builder: DeclarationIrBuilder,
        function: IrSimpleFunction,
        recipe: WinRTProjectionCallSiteRecipe,
        projectedValue: IrExpression,
        pluginContext: IrPluginContext,
        publish: (IrExpression) -> IrExpression?,
    ): IrExpression? {
        if (recipe.kind !in DIRECT_INBOUND_LOWERING_RECIPE_KINDS || recipe.abiCarriers.size != 1) return null
        return emitInputRecipe(
            builder = builder,
            function = function,
            recipe = recipe,
            value = projectedValue,
            pluginContext = pluginContext,
            nativeHStringInput = NativeHStringInput.ReferenceFrame,
        ) { prepared ->
            val abiValue = prepared.abiValues.singleOrNull() ?: return@emitInputRecipe null
            val callerOwnedValue = if (recipe.storageRecipe.kind == WinRTProjectionCallSiteRecipeKind.COM_REFERENCE) {
                builder.irCall(winRTProjectionInboundRetainAddress).apply { arguments[0] = abiValue }
            } else {
                abiValue
            }
            val publication = publish(callerOwnedValue) ?: return@emitInputRecipe null
            builder.irBlock(resultType = function.returnType) {
                +publication
                prepared.keepAliveOwners.forEach { owner ->
                    +builder.irCall(winRTKeepAlive).apply { arguments[0] = owner }
                }
                +builder.irInt(0)
            }
        }
    }

    // The codec owns the complete ABI call and cleanup on both targets.
    // The receiver remains leased by the enclosing try/finally.
    private fun emitSingleSlotCodecIfPossible(
        builder: DeclarationIrBuilder,
        function: IrSimpleFunction,
        descriptor: WinRTProjectionCallSiteDescriptor,
        parameters: List<IrValueParameter>,
        pluginContext: IrPluginContext,
        receiverPointer: () -> IrExpression,
    ): IrExpression? {
        if (descriptor.hResultPolicy != WinRTProjectionCallSiteHResultPolicy.CHECK) return null
        val slot = descriptor.slots.singleOrNull() ?: return null
        val callables = slot.recipe.callables ?: return null
        val codec = when (slot.direction) {
            WinRTProjectionCallSiteSlotDirection.RETURN -> callables.ownedGetterSymbol.takeIf {
                slot.ownership == WinRTProjectionCallSiteOwnership.OWNED && slot.abiCarriers.size == 1
            }
            WinRTProjectionCallSiteSlotDirection.IN -> callables.borrowedSetterSymbol.takeIf {
                function.returnType == pluginContext.irBuiltIns.unitType
            }
            else -> null
        } ?: return null
        val instance = receiverPointer()
        return resolver.codecCall(
            builder, callables.ownerFqName, codec.owner.name.asString(), codec,
            listOf(instance) + parameters.drop(1).map { builder.irGet(it) },
        )
    }

    // Only a non-inline runtime entry point crosses projection package boundaries.
    // Older runtime dependencies keep the ordinary JVM output-frame recipe.
    private val jvmPackedGetter by lazy {
        resolver.topLevelFunction(
            WINRT_RUNTIME_PACKAGE_FQ_NAME, "winRTJvmPackedGetter",
            listOf(WINRT_RAW_COM_PTR_FQ_NAME.asString(), "kotlin.Int"), "kotlin.Long",
        )
    }

    private fun emitScalarResultInvocationIfPossible(
        builder: DeclarationIrBuilder,
        function: IrSimpleFunction,
        descriptor: WinRTProjectionCallSiteDescriptor,
        foldedSlots: List<FoldedSlot>,
        parameters: List<IrValueParameter>,
        pluginContext: IrPluginContext,
        receiverPointer: () -> IrExpression,
    ): IrExpression? {
        val jvmGetter = if (directCallBackend.supportsNativeRecipeThunks) null else jvmPackedGetter ?: return null
        if (descriptor.hResultPolicy == WinRTProjectionCallSiteHResultPolicy.RETURN) {
            return null
        }
        val resultSlot = descriptor.slots.singleOrNull { slot ->
            slot.direction == WinRTProjectionCallSiteSlotDirection.RETURN
        } ?: return null
        if (descriptor.slots.lastOrNull() !== resultSlot || resultSlot.abiCarriers.size != 1) {
            return null
        }
        // The wide thunk preserves the complete pointer and HRESULT in separate vector lanes.
        // A generated consuming COM codec already owns every decoding exit, just as on the
        // checked scratch path. Its output needs no pooled frame or ownership transaction.
        // Other native-owned recipes retain the transaction path below.
        val ownedHStringResult =
            resultSlot.ownership == WinRTProjectionCallSiteOwnership.OWNED &&
                resultSlot.recipe.kind == WinRTProjectionCallSiteRecipeKind.HSTRING &&
                resultSlot.recipe.storageRecipe.kind == WinRTProjectionCallSiteRecipeKind.HSTRING &&
                resultSlot.recipe.abiCarriers == listOf(WinRTProjectionCallSiteAbiCarrier.ADDRESS)
        // A generated activation factory returns its declared default interface directly.
        // Check for the consuming helper as well so older runtime dependencies keep their recipe.
        val factoryHandle = resultSlot.recipe.projectedTypeHandleSymbol?.takeIf {
            descriptor.hResultPolicy == WinRTProjectionCallSiteHResultPolicy.CHECK &&
                resultSlot.ownership == WinRTProjectionCallSiteOwnership.OWNED &&
                resultSlot.recipe.kind == WinRTProjectionCallSiteRecipeKind.COM_REFERENCE &&
                resultSlot.recipe.referenceAccess == WinRTProjectionCallSiteReferenceAccess.INSPECTABLE_REFERENCE &&
                !resultSlot.recipe.nullable && !function.returnType.isNullable() &&
                function.returnType.classFqName == WINRT_INSPECTABLE_REFERENCE_FQ_NAME &&
                marshalingTypeGetter(it) != null && winRTAdoptInspectableFactoryResult != null
        }
        val ownedProjectionResult = resultSlot.isSingleConsumingOwnedProjection(descriptor)
        val referenceValueDecoder = if (ownedProjectionResult) resultSlot.recipe.callables?.fromReferenceValueSymbol else null
        val unownedScalarResult =
            resultSlot.ownership == WinRTProjectionCallSiteOwnership.NONE &&
                isScalarValueRecipe(resultSlot.recipe)
        if (!ownedHStringResult && factoryHandle == null && !ownedProjectionResult && !unownedScalarResult) return null
        val inputSlots = foldedSlots.dropLast(1)
        if (jvmGetter != null && ownedHStringResult && inputSlots.isEmpty() &&
            descriptor.hResultPolicy == WinRTProjectionCallSiteHResultPolicy.CHECK &&
            function.returnType == pluginContext.irBuiltIns.stringType
        ) {
            val getter = resolver.topLevelFunction(
                WINRT_RUNTIME_PACKAGE_FQ_NAME, "winRTJvmGetString",
                listOf(WINRT_RAW_COM_PTR_FQ_NAME.asString(), "kotlin.Int"), "kotlin.String",
            ) ?: return null
            return builder.irCall(getter).apply {
                arguments[0] = receiverPointer()
                arguments[1] = builder.irGet(parameters[1])
            }
        }
        if (jvmGetter != null && (!unownedScalarResult || inputSlots.isNotEmpty())) return null
        if (inputSlots.any { folded ->
                val slot = folded.slot
                slot.direction != WinRTProjectionCallSiteSlotDirection.IN ||
                    slot.functionParameterCount != 1 ||
                    slot.abiCarriers.size != 1 ||
                    slot.recipe.hasInputPostCall() ||
                    folded.functionParameterIndex == null
            }) {
            return null
        }
        if (inputSlots.size > MAX_SCALAR_RESULT_ARGUMENT_WORD_COUNT) return null
        val resultCarrier = resultSlot.recipe.abiCarriers.single()
        val recordHResultReader = winRTScalarResultHResult
        val wideFloat64Reader = winRTWideScalarResultFloat64
        val wideScalarResult = ownedHStringResult || factoryHandle != null || ownedProjectionResult ||
            (unownedScalarResult && when (resultCarrier) {
                WinRTProjectionCallSiteAbiCarrier.INT64 -> true
                WinRTProjectionCallSiteAbiCarrier.FLOAT64 -> wideFloat64Reader != null
                else -> false
            })
        val useWideScalarResult =
            wideScalarResult &&
                directCallBackend.supportsNativeRecipeThunks
        val packedHResultReader = winRTPackedScalarResultHResult
        val packedValueReader = if (ownedHStringResult) {
            null
        } else {
            packedScalarResultValueReader(resultCarrier)
        }

        if (jvmGetter != null && packedValueReader == null) return null
        return emitScalarInputSlots(
            builder = builder,
            function = function,
            slots = inputSlots,
            index = 0,
            parameters = parameters,
            pluginContext = pluginContext,
            directInputs = emptyList(),
            keepAliveOwners = emptyList(),
        ) { inputDirectInputs, inputKeepAliveOwners ->
            val instance = receiverPointer()
            val packedCall = if (jvmGetter != null) {
                builder.irCall(jvmGetter).apply {
                    arguments[0] = instance
                    arguments[1] = builder.irGet(parameters[1])
                }
            } else if (packedValueReader != null) {
                directCallBackend.emitPackedScalarResultDirect(
                    builder = builder,
                    pluginContext = pluginContext,
                    ownerFunction = function,
                    instance = instance,
                    slot = builder.irGet(parameters[1]),
                    inputs = inputDirectInputs,
                )
            } else {
                null
            }
            val recordValueReader = winRTScalarResultValue
            val recordCall = if (
                packedCall == null &&
                !useWideScalarResult &&
                recordHResultReader != null &&
                recordValueReader != null
            ) {
                directCallBackend.emitScalarResultDirect(
                    builder = builder,
                    pluginContext = pluginContext,
                    ownerFunction = function,
                    instance = instance,
                    slot = builder.irGet(parameters[1]),
                    inputs = inputDirectInputs,
                )
            } else {
                null
            }
            if (packedCall == null && recordCall == null && !useWideScalarResult) return@emitScalarInputSlots null
            builder.irBlock(resultType = function.returnType) {
                val owners = listOf(builder.irGet(parameters[0])) + inputKeepAliveOwners
                if (referenceValueDecoder != null) {
                    val checked = if (inputDirectInputs.isEmpty()) nativeInputHelpers?.checkedReference else null
                    val wideResult = irTemporary(
                        if (checked != null) resolver.topLevelCall(builder, checked, listOf(instance, builder.irGet(parameters[1])))
                        else directCallBackend.emitWideScalarResultDirect(
                            builder, pluginContext, function, instance, builder.irGet(parameters[1]),
                            inputDirectInputs, consumeReference = true,
                        ) ?: abortCallSiteLowering("scalar reference result cannot use the Native direct backend"),
                        nameHint = "referenceScalarResult",
                    )
                    owners.forEach { owner ->
                        +builder.irCall(winRTKeepAlive).apply { arguments[0] = owner }
                    }
                    val bits = irTemporary(
                        directCallBackend.emitWideScalarResultValueBits(builder, builder.irGet(wideResult))
                            ?: abortCallSiteLowering("scalar reference bits are unavailable"),
                        nameHint = "referenceScalarBits",
                    )
                    if (checked == null) {
                        val hr = irTemporary(
                            directCallBackend.emitWideScalarResultHResult(builder, builder.irGet(wideResult))
                                ?: abortCallSiteLowering("scalar reference HRESULT is unavailable"),
                            nameHint = "referenceScalarHResult",
                        )
                        +builder.irIfThen(
                            pluginContext.irBuiltIns.unitType,
                            resolver.memberCall(builder, hResultIsFailureGetter,
                                builder.irCall(hResultConstructor).apply { arguments[0] = builder.irGet(hr) }, emptyList()),
                            builder.irCall(winRTCheckReferenceScalarResultFailure).apply {
                                arguments[0] = builder.irGet(bits)
                                arguments[1] = builder.irGet(hr)
                            },
                        )
                    }
                    val present = directCallBackend.emitReferenceScalarResultPresence(builder, builder.irGet(wideResult))
                        ?: abortCallSiteLowering("scalar reference presence is unavailable")
                    val decoded = resolver.call(builder, referenceValueDecoder, listOf(builder.irGet(bits)))
                    +builder.irIfThenElse(
                        function.returnType, builder.irNotEquals(present, builder.irInt(0)),
                        if (decoded.type == function.returnType) decoded else builder.irImplicitCast(decoded, function.returnType),
                        builder.irNull(function.returnType),
                    )
                } else if (ownedHStringResult || factoryHandle != null) {
                    // Resolve metadata before the ABI transfers its owned result.
                    val iid = factoryHandle?.let {
                        irTemporary(knownComReferenceInterfaceId(builder, it) ?: abortCallSiteLowering(), "factoryResultIid")
                    }
                    val threading = factoryHandle?.let {
                        irTemporary(knownComReferenceMarshalingType(builder, it) ?: abortCallSiteLowering(), "factoryResultMarshaling")
                    }
                    val wideResult = irTemporary(
                        directCallBackend.emitWideScalarResultDirect(
                            builder = builder,
                            pluginContext = pluginContext,
                            ownerFunction = function,
                            instance = instance,
                            slot = builder.irGet(parameters[1]),
                            inputs = inputDirectInputs,
                        ) ?: abortCallSiteLowering("owned pointer result cannot use the Native wide backend"),
                        nameHint = "ownedPointerWideResult",
                        isMutable = false,
                        origin = IrDeclarationOrigin.IR_TEMPORARY_VARIABLE,
                    )
                    owners.forEach { owner ->
                        +builder.irCall(winRTKeepAlive).apply { arguments[0] = owner }
                    }
                    val handleBits = directCallBackend.emitWideScalarResultValueBits(
                        builder,
                        builder.irGet(wideResult),
                    ) ?: abortCallSiteLowering("owned pointer cannot be read from the Native vector")
                    val hResult = directCallBackend.emitWideScalarResultHResult(
                        builder,
                        builder.irGet(wideResult),
                    ) ?: abortCallSiteLowering("owned pointer HRESULT cannot be read from the Native vector")
                    +if (iid != null && threading != null) builder.irCall(requireNotNull(winRTAdoptInspectableFactoryResult)).apply {
                        arguments[0] = handleBits
                        arguments[1] = hResult
                        arguments[2] = builder.irGet(iid)
                        arguments[3] = builder.irGet(threading)
                    } else builder.irCall(winRTConsumeOwnedHStringScalarResult).apply {
                        arguments[0] = handleBits
                        arguments[1] = hResult
                        arguments[2] = builder.irBoolean(
                            descriptor.hResultPolicy == WinRTProjectionCallSiteHResultPolicy.CHECK,
                        )
                    }
                } else {
                    val result = if (useWideScalarResult) {
                        val wideResult = irTemporary(
                            directCallBackend.emitWideScalarResultDirect(
                                builder = builder,
                                pluginContext = pluginContext,
                                ownerFunction = function,
                                instance = instance,
                                slot = builder.irGet(parameters[1]),
                                inputs = inputDirectInputs,
                            ) ?: abortCallSiteLowering("wide scalar result cannot use the Native direct backend"),
                            nameHint = "wideScalarResult",
                            isMutable = false,
                            origin = IrDeclarationOrigin.IR_TEMPORARY_VARIABLE,
                        )
                        owners.forEach { owner ->
                            +builder.irCall(winRTKeepAlive).apply { arguments[0] = owner }
                        }
                        val wideValueBits = directCallBackend.emitWideScalarResultValueBits(
                            builder,
                            builder.irGet(wideResult),
                        ) ?: abortCallSiteLowering("wide scalar result value cannot be read from the Native vector")
                        val directValue = irTemporary(
                            when (resultCarrier) {
                                WinRTProjectionCallSiteAbiCarrier.ADDRESS ->
                                    normalizeInboundCarrier(builder, resultCarrier, wideValueBits)
                                        ?: abortCallSiteLowering("owned COM result pointer cannot be decoded")
                                WinRTProjectionCallSiteAbiCarrier.INT64 -> wideValueBits
                                WinRTProjectionCallSiteAbiCarrier.FLOAT64 ->
                                    builder.irCall(requireNotNull(wideFloat64Reader)).apply {
                                        arguments[0] = wideValueBits
                                    }
                                else -> abortCallSiteLowering("unsupported wide scalar carrier $resultCarrier")
                            },
                            nameHint = "scalarResultValue",
                            isMutable = false,
                            origin = IrDeclarationOrigin.IR_TEMPORARY_VARIABLE,
                        )
                        val preparedResult = PreparedStorage(
                            slot = resultSlot,
                            storage = OutputStorage(
                                addresses = emptyList(),
                                scalarFrames = emptyList(),
                                structFrame = null,
                                directScalarValue = { builder.irGet(directValue) },
                            ),
                        )
                        if (descriptor.hResultPolicy == WinRTProjectionCallSiteHResultPolicy.CHECK) {
                            val hResult = irTemporary(
                                directCallBackend.emitWideScalarResultHResult(
                                    builder,
                                    builder.irGet(wideResult),
                                ) ?: abortCallSiteLowering(
                                    "wide scalar HRESULT cannot be read from the Native vector",
                                ),
                                nameHint = "hr",
                                isMutable = false,
                                origin = IrDeclarationOrigin.IR_TEMPORARY_VARIABLE,
                            )
                            +(emitResultHResultCheck(
                                builder, function, preparedResult, hResult,
                                ownedProjectionResult, pluginContext,
                            ) ?: abortCallSiteLowering("owned scalar result cannot be cleaned up"))
                        }
                        preparedResult
                    } else if (packedCall != null) {
                        val packed = irTemporary(
                            packedCall,
                            nameHint = "packedScalarResult",
                            isMutable = false,
                            origin = IrDeclarationOrigin.IR_TEMPORARY_VARIABLE,
                        )
                        owners.forEach { owner ->
                            +builder.irCall(winRTKeepAlive).apply { arguments[0] = owner }
                        }
                        val directValue = irTemporary(
                            builder.irCall(requireNotNull(packedValueReader)).apply {
                                arguments[0] = builder.irGet(packed)
                            },
                            nameHint = "scalarResultValue",
                            isMutable = false,
                            origin = IrDeclarationOrigin.IR_TEMPORARY_VARIABLE,
                        )
                        if (descriptor.hResultPolicy == WinRTProjectionCallSiteHResultPolicy.CHECK) {
                            val hResult = irTemporary(
                                builder.irCall(packedHResultReader).apply {
                                    arguments[0] = builder.irGet(packed)
                                },
                                nameHint = "hr",
                                isMutable = false,
                                origin = IrDeclarationOrigin.IR_TEMPORARY_VARIABLE,
                            )
                            +checkCallResult(builder, hResult)
                        }
                        PreparedStorage(
                            slot = resultSlot,
                            storage = OutputStorage(
                                addresses = emptyList(),
                                scalarFrames = emptyList(),
                                structFrame = null,
                                directScalarValue = { builder.irGet(directValue) },
                            ),
                        )
                    } else {
                        val record = irTemporary(
                            requireNotNull(recordCall),
                            nameHint = "scalarResultRecord",
                            isMutable = false,
                            origin = IrDeclarationOrigin.IR_TEMPORARY_VARIABLE,
                        )
                        owners.forEach { owner ->
                            +builder.irCall(winRTKeepAlive).apply { arguments[0] = owner }
                        }
                        val valueAddress = irTemporary(
                            builder.irCall(requireNotNull(recordValueReader)).apply {
                                arguments[0] = builder.irGet(record)
                            },
                            nameHint = "scalarResultValue",
                            isMutable = false,
                            origin = IrDeclarationOrigin.IR_TEMPORARY_VARIABLE,
                        )
                        if (descriptor.hResultPolicy == WinRTProjectionCallSiteHResultPolicy.CHECK) {
                            val hResult = irTemporary(
                                builder.irCall(requireNotNull(recordHResultReader)).apply {
                                    arguments[0] = builder.irGet(record)
                                },
                                nameHint = "hr",
                                isMutable = false,
                                origin = IrDeclarationOrigin.IR_TEMPORARY_VARIABLE,
                            )
                            +checkCallResult(builder, hResult)
                        }
                        PreparedStorage(
                            slot = resultSlot,
                            storage = OutputStorage(
                                addresses = listOf(builder.irGet(valueAddress)),
                                scalarFrames = emptyList(),
                                structFrame = null,
                            ),
                        )
                    }
                    +(decodeResult(
                        builder = builder,
                        function = function,
                        returnType = function.returnType,
                        result = result,
                        ownedOutputs = emptyList(),
                        pluginContext = pluginContext,
                    ) ?: abortCallSiteLowering())
                }
            }
        }
    }

    private fun packedScalarResultValueReader(
        carrier: WinRTProjectionCallSiteAbiCarrier,
    ): IrSimpleFunctionSymbol? = when (carrier) {
        WinRTProjectionCallSiteAbiCarrier.INT8 -> winRTPackedScalarResultInt8
        WinRTProjectionCallSiteAbiCarrier.INT16 -> winRTPackedScalarResultInt16
        WinRTProjectionCallSiteAbiCarrier.INT32 -> winRTPackedScalarResultInt32
        WinRTProjectionCallSiteAbiCarrier.FLOAT32 -> winRTPackedScalarResultFloat32
        WinRTProjectionCallSiteAbiCarrier.ADDRESS,
        WinRTProjectionCallSiteAbiCarrier.INT64,
        WinRTProjectionCallSiteAbiCarrier.FLOAT64 -> null
    }

    private fun emitScalarInputSlots(
        builder: DeclarationIrBuilder,
        function: IrSimpleFunction,
        slots: List<FoldedSlot>,
        index: Int,
        parameters: List<IrValueParameter>,
        pluginContext: IrPluginContext,
        directInputs: List<WinRTDirectCallInput>,
        keepAliveOwners: List<IrExpression>,
        continuation: (List<WinRTDirectCallInput>, List<IrExpression>) -> IrExpression?,
    ): IrExpression? {
        if (index == slots.size) return continuation(directInputs, keepAliveOwners)
        val folded = slots[index]
        val parameterIndex = folded.functionParameterIndex ?: return null
        val slot = folded.slot
        val value = builder.irGet(parameters[parameterIndex])
        return emitInputRecipe(
            builder = builder,
            function = function,
            recipe = slot.recipe,
            value = value,
            pluginContext = pluginContext,
            nativeHStringInput = if (directCallBackend.supportsNativeRecipeThunks) NativeHStringInput.Recipe else NativeHStringInput.ReferenceFrame,
        ) { prepared ->
            if (prepared.postCall != null) return@emitInputRecipe null
            val inputs = prepared.directInputsFor(slot) ?: return@emitInputRecipe null
            emitScalarInputSlots(
                builder = builder,
                function = function,
                slots = slots,
                index = index + 1,
                parameters = parameters,
                pluginContext = pluginContext,
                directInputs = directInputs + inputs,
                keepAliveOwners = keepAliveOwners + prepared.keepAliveOwners,
                continuation = continuation,
            )
        }
    }

    private fun WinRTProjectionCallSiteRecipe.hasInputPostCall(): Boolean =
        if (kind != WinRTProjectionCallSiteRecipeKind.PROJECTION) {
            false
        } else {
            val projectionCallables = requireNotNull(callables)
            when {
                projectionCallables.createMarshaler.isNotBlank() ->
                    projectionCallables.copyFromAbi.isNotBlank()
                projectionCallables.toAbi.isNotBlank() -> false
                else -> children.single().hasInputPostCall()
            }
        }

    private fun isScalarValueRecipe(recipe: WinRTProjectionCallSiteRecipe): Boolean = when (recipe.kind) {
        WinRTProjectionCallSiteRecipeKind.VALUE ->
            recipe.abiCarriers.size == 1 && recipe.valueCarrier != null
        WinRTProjectionCallSiteRecipeKind.ENUM,
        WinRTProjectionCallSiteRecipeKind.PROJECTION ->
            recipe.abiCarriers.size == 1 && recipe.children.singleOrNull()?.let(::isScalarValueRecipe) == true
        WinRTProjectionCallSiteRecipeKind.HSTRING,
        WinRTProjectionCallSiteRecipeKind.GUID,
        WinRTProjectionCallSiteRecipeKind.STRUCT,
        WinRTProjectionCallSiteRecipeKind.COM_REFERENCE,
        WinRTProjectionCallSiteRecipeKind.ARRAY -> false
    }

    private fun emitEnumToAbi(
        builder: DeclarationIrBuilder,
        value: IrExpression,
        callables: WinRTProjectionCallSiteCallables,
    ): IrExpression? {
        val converter = (callables.toAbiSymbol ?: resolver.codecFunction(callables.ownerFqName, callables.toAbi, argumentType = value.type)) ?: return null
        val enumClass = value.type.classOrNull?.owner ?: return null
        if (!enumClass.isValue) return null
        val constructorParameter = enumClass.declarations
            .filterIsInstance<IrConstructor>()
            .mapNotNull { constructor -> constructor.regularParameters().singleOrNull() }
            .singleOrNull { parameter -> parameter.type == converter.owner.returnType }
            ?: return null
        val getter = enumClass.declarations
            .filterIsInstance<IrProperty>()
            .singleOrNull { property ->
                property.name == constructorParameter.name &&
                    property.getter?.returnType == converter.owner.returnType
            }
            ?.getter
            ?.symbol
            ?: return null
        return resolver.memberCall(builder, getter, value, emptyList())
    }

    private fun emitEnumFromAbi(
        builder: DeclarationIrBuilder,
        enumType: IrType,
        abi: IrExpression,
    ): IrExpression? {
        val enumClass = enumType.classOrNull?.owner ?: return null
        if (!enumClass.isValue) return null
        val constructor = enumClass.declarations
            .filterIsInstance<IrConstructor>()
            .singleOrNull { candidate ->
                candidate.regularParameters().singleOrNull()?.type == abi.type
            }
            ?: return null
        return builder.irCall(constructor.symbol).apply {
            constructor.parameters.forEachIndexed { index, parameter ->
                if (parameter.kind == IrParameterKind.Regular) {
                    arguments[index] = abi
                }
            }
        }
    }

    private fun emitSlot(
        builder: DeclarationIrBuilder,
        function: IrSimpleFunction,
        descriptor: WinRTProjectionCallSiteDescriptor,
        folded: FoldedSlot,
        parameters: List<IrValueParameter>,
        pluginContext: IrPluginContext,
        state: LoweringState,
        continuation: (LoweringState) -> IrExpression?,
    ): IrExpression? {
        val slot = folded.slot
        val value = folded.functionParameterIndex?.let { builder.irGet(parameters[it]) }
        // Result and caller-owned slots have no Kotlin parameter. OUT has an explicit holder.
        if (value == null || slot.direction == WinRTProjectionCallSiteSlotDirection.OUT) {
            val projectedType = if (value == null) null else {
                val holderType = value.type as? IrSimpleType ?: return null
                if (holderType.classFqName != WINRT_OUT_FQ_NAME) return null
                holderType.arguments.singleOrNull()?.typeOrNull ?: return null
            }
            return emitOutputStorage(
                builder = builder,
                function = function,
                recipe = slot.recipe,
                clear = slot.ownership == WinRTProjectionCallSiteOwnership.OWNED ||
                    (value == null && descriptor.hResultPolicy == WinRTProjectionCallSiteHResultPolicy.IGNORE),
                pluginContext = pluginContext,
            ) { storage ->
                val inputs = standardDirectInputs(slot.abiCarriers, storage.addresses) ?: return@emitOutputStorage null
                val output = if (value == null) PreparedStorage(slot, storage)
                    else PreparedOutput(slot, value, requireNotNull(projectedType), storage)
                continuation(
                    state.copy(
                        directInputs = state.directInputs + inputs,
                        allocatedOutputs = state.allocatedOutputs + output,
                    ),
                )
            }
        }
        if (slot.direction == WinRTProjectionCallSiteSlotDirection.REF) {
            return emitReferenceStorage(
                builder = builder,
                function = function,
                recipe = slot.recipe,
                value = value,
                pluginContext = pluginContext,
            ) { address, postCall, keepAliveOwners ->
                val inputs = standardDirectInputs(slot.abiCarriers, listOf(address)) ?: return@emitReferenceStorage null
                continuation(
                    state.copy(
                        directInputs = state.directInputs + inputs,
                        postCalls = state.postCalls + listOfNotNull(postCall),
                        keepAliveOwners = state.keepAliveOwners + keepAliveOwners,
                    ),
                )
            }
        }

        return emitInputRecipe(
            builder = builder,
            function = function,
            recipe = slot.recipe,
            value = value,
            pluginContext = pluginContext,
            nativeHStringInput = when {
                !directCallBackend.canInvokeNativeWords(descriptor.slots.sumOf { candidate ->
                    if (candidate.direction == WinRTProjectionCallSiteSlotDirection.IN &&
                        candidate.recipe.storageRecipe.kind == WinRTProjectionCallSiteRecipeKind.HSTRING
                    ) 2 else candidate.abiCarriers.size
                }) -> NativeHStringInput.ReferenceFrame
                descriptor.slots.size == 1 && slot.recipe.kind == WinRTProjectionCallSiteRecipeKind.HSTRING -> NativeHStringInput.SingleSpan
                else -> NativeHStringInput.Recipe
            },
        ) { prepared ->
            val inputs = prepared.directInputsFor(slot) ?: return@emitInputRecipe null
            continuation(
                state.copy(
                    directInputs = state.directInputs + inputs,
                    postCalls = state.postCalls + listOfNotNull(prepared.postCall),
                    keepAliveOwners = state.keepAliveOwners + prepared.keepAliveOwners,
                ),
            )
        }
    }

    private fun emitInputRecipe(
        builder: DeclarationIrBuilder,
        function: IrSimpleFunction,
        recipe: WinRTProjectionCallSiteRecipe,
        value: IrExpression,
        pluginContext: IrPluginContext,
        nativeHStringInput: NativeHStringInput = NativeHStringInput.ReferenceFrame,
        continuation: (PreparedInput) -> IrExpression?,
    ): IrExpression? =
        when (recipe.kind) {
            WinRTProjectionCallSiteRecipeKind.VALUE ->
                continuation(PreparedInput(listOf(primitiveSymbols.toAbi(builder, recipe, value) ?: return null)))
            WinRTProjectionCallSiteRecipeKind.HSTRING -> builder.irBlock(resultType = function.returnType) {
                // CsWinRT MarshalString maps null and empty inputs to the empty HSTRING.
                val input = irTemporary(
                    if (value.type.isNullable()) builder.irIfNull(
                        type = pluginContext.irBuiltIns.stringType,
                        subject = value,
                        thenPart = builder.irString(""),
                        elsePart = builder.irAs(value, pluginContext.irBuiltIns.stringType),
                    ) else value,
                    nameHint = "hstringInput",
                )
                +if (nativeHStringInput != NativeHStringInput.ReferenceFrame) {
                    val pin = if (nativeHStringInput == NativeHStringInput.SingleSpan) winRTPinStringSpan else winRTPinRecipeString
                    emitDirectHStringInput(builder, function, input, pin, continuation)
                } else {
                    emitHStringInput(builder, function, recipe, input, pluginContext, continuation)
                }
            }
            WinRTProjectionCallSiteRecipeKind.GUID ->
                emitGuidInput(builder, function, recipe, value, pluginContext, continuation)
            WinRTProjectionCallSiteRecipeKind.ENUM -> {
                val callables = requireNotNull(recipe.callables)
                val abi = emitEnumToAbi(builder, value, callables)
                    ?: resolver.codecCall(builder, callables.ownerFqName, callables.toAbi, callables.toAbiSymbol, listOf(value))
                    ?: return null
                emitInputRecipe(
                    builder,
                    function,
                    recipe.children.single(),
                    abi,
                    pluginContext,
                    nativeHStringInput,
                    continuation,
                )
            }
            WinRTProjectionCallSiteRecipeKind.STRUCT ->
                emitStructInput(builder, function, recipe, value, pluginContext, continuation)
            WinRTProjectionCallSiteRecipeKind.COM_REFERENCE ->
                emitComReferenceInput(builder, function, recipe, value, pluginContext, continuation)
            WinRTProjectionCallSiteRecipeKind.ARRAY ->
                emitArrayInput(builder, function, recipe, value, pluginContext, continuation)
            WinRTProjectionCallSiteRecipeKind.PROJECTION ->
                emitProjectionInput(
                    builder,
                    function,
                    recipe,
                    value,
                    pluginContext,
                    nativeHStringInput,
                    continuation,
                )
        }

    private fun emitReferenceStorage(
        builder: DeclarationIrBuilder,
        function: IrSimpleFunction,
        recipe: WinRTProjectionCallSiteRecipe,
        value: IrExpression,
        pluginContext: IrPluginContext,
        continuation: (IrExpression, (() -> IrExpression?)?, List<IrExpression>) -> IrExpression?,
    ): IrExpression? {
        val storageRecipe = recipe.storageRecipe
        if (storageRecipe.kind == WinRTProjectionCallSiteRecipeKind.GUID) {
            return emitStructFrame(builder, function, storageRecipe, clear = false, pluginContext) { _, pointer ->
                val writeGuid = platformAbiWriteGuid ?: return@emitStructFrame null
                builder.irBlock(resultType = function.returnType) {
                    +builder.irCall(writeGuid).apply {
                        arguments[0] = builder.irGetObject(requireNotNull(platformAbi))
                        arguments[1] = pointer()
                        arguments[2] = value
                    }
                    +(continuation(pointer(), null, emptyList()) ?: abortCallSiteLowering())
                }
            }
        }
        if (storageRecipe.kind == WinRTProjectionCallSiteRecipeKind.STRUCT) {
            val callables = storageRecipe.callables ?: return null
            if (callables.copyToAbi.isBlank()) return null
            return emitStructFrame(builder, function, storageRecipe, clear = callables.disposeAbi.isNotBlank(), pluginContext) { _, pointer ->
                val copy = resolver.codecCall(
                    builder,
                    callables.ownerFqName,
                    callables.copyToAbi, callables.copyToAbiSymbol,
                    listOf(value, pointer()),
                ) ?: return@emitStructFrame null
                builder.irBlock(resultType = function.returnType) {
                    val downstream = continuation(pointer(), null, emptyList()) ?: abortCallSiteLowering()
                    if (callables.disposeAbi.isBlank()) {
                        +copy
                        +downstream
                    } else {
                        +builder.irTry(
                            type = function.returnType,
                            tryResult = builder.irBlock(resultType = function.returnType) {
                                +copy
                                +downstream
                            },
                            catches = emptyList(),
                            finallyExpression = resolver.codecCall(
                                builder,
                                callables.ownerFqName,
                                callables.disposeAbi, callables.disposeAbiSymbol,
                                listOf(pointer()),
                            ) ?: abortCallSiteLowering(),
                        )
                    }
                }
            }
        }
        if (recipe.abiCarriers.size != 1) return null
        return emitScalarOutputFrames(
            builder = builder,
            function = function,
            count = 1,
            clear = false,
            pluginContext = pluginContext,
            frames = emptyList(),
        ) { storage ->
            val address = storage.addresses.single()
            emitInputRecipe(
                builder,
                function,
                recipe,
                value,
                pluginContext,
                nativeHStringInput = NativeHStringInput.ReferenceFrame,
            ) { prepared ->
                val abiValue = prepared.abiValues.singleOrNull() ?: return@emitInputRecipe null
                val write = writeCarrier(builder, address, recipe.abiCarriers.single(), abiValue)
                    ?: return@emitInputRecipe null
                builder.irBlock(resultType = function.returnType) {
                    +write
                    +(continuation(address, prepared.postCall, prepared.keepAliveOwners) ?: abortCallSiteLowering())
                }
            }
        }
    }

    private fun writeCarrier(
        builder: DeclarationIrBuilder,
        address: IrExpression,
        carrier: WinRTProjectionCallSiteAbiCarrier,
        value: IrExpression,
    ): IrExpression? {
        val abi = platformAbi ?: return null
        val symbol = platformWrites.resolve(carrier) { suffix, type ->
            resolver.function(WINRT_PLATFORM_ABI_FQ_NAME, "write$suffix", listOf(WINRT_RAW_ADDRESS_FQ_NAME.asString(), type), "kotlin.Unit")
        } ?: return null
        return builder.irCall(symbol).apply {
            arguments[0] = builder.irGetObject(abi)
            arguments[1] = address
            arguments[2] = value
        }
    }

    private fun readCarrier(
        builder: DeclarationIrBuilder,
        address: IrExpression,
        carrier: WinRTProjectionCallSiteAbiCarrier,
    ): IrExpression? {
        val abi = platformAbi ?: return null
        val symbol = platformReads.resolve(carrier) { suffix, type ->
            resolver.function(WINRT_PLATFORM_ABI_FQ_NAME, "read$suffix", listOf(WINRT_RAW_ADDRESS_FQ_NAME.asString()), type)
        } ?: return null
        return builder.irCall(symbol).apply {
            arguments[0] = builder.irGetObject(abi)
            arguments[1] = address
        }
    }

    private fun encodeArrayElement(
        builder: DeclarationIrBuilder,
        recipe: WinRTProjectionCallSiteRecipe,
        value: IrExpression,
        address: IrExpression,
    ): IrExpression? = when (recipe.kind) {
        WinRTProjectionCallSiteRecipeKind.VALUE -> writeCarrier(
            builder,
            address,
            recipe.valueCarrier ?: return null,
            primitiveSymbols.toAbi(builder, recipe, value) ?: return null,
        )
        WinRTProjectionCallSiteRecipeKind.GUID -> {
            val write = platformAbiWriteGuid ?: return null
            builder.irCall(write).apply {
                arguments[0] = builder.irGetObject(requireNotNull(platformAbi))
                arguments[1] = address
                arguments[2] = value
            }
        }
        WinRTProjectionCallSiteRecipeKind.ENUM -> {
            val callables = recipe.callables ?: return null
            val abi = emitEnumToAbi(builder, value, callables)
                ?: resolver.codecCall(builder, callables.ownerFqName, callables.toAbi, callables.toAbiSymbol, listOf(value))
                ?: return null
            encodeArrayElement(builder, recipe.children.single(), abi, address)
        }
        WinRTProjectionCallSiteRecipeKind.STRUCT -> {
            val callables = recipe.callables ?: return null
            resolver.codecCall(builder, callables.ownerFqName, callables.copyToAbi, callables.copyToAbiSymbol, listOf(value, address))
        }
        WinRTProjectionCallSiteRecipeKind.HSTRING,
        WinRTProjectionCallSiteRecipeKind.COM_REFERENCE,
        WinRTProjectionCallSiteRecipeKind.PROJECTION,
        WinRTProjectionCallSiteRecipeKind.ARRAY -> null
    }

    private fun decodeArrayElement(
        builder: DeclarationIrBuilder,
        recipe: WinRTProjectionCallSiteRecipe,
        elementType: IrType,
        address: IrExpression,
    ): IrExpression? = when (recipe.kind) {
        WinRTProjectionCallSiteRecipeKind.VALUE -> primitiveSymbols.fromAbi(
            builder,
            recipe,
            elementType,
            readCarrier(builder, address, recipe.valueCarrier ?: return null) ?: return null,
        )
        WinRTProjectionCallSiteRecipeKind.HSTRING -> objectCall(
            builder,
            nativeStringMarshallerFromAbi,
            listOf(readCarrier(builder, address, WinRTProjectionCallSiteAbiCarrier.ADDRESS) ?: return null),
        )
        WinRTProjectionCallSiteRecipeKind.GUID -> {
            val read = platformAbiReadGuid ?: return null
            builder.irCall(read).apply {
                arguments[0] = builder.irGetObject(requireNotNull(platformAbi))
                arguments[1] = address
            }
        }
        WinRTProjectionCallSiteRecipeKind.ENUM -> {
            val callables = recipe.callables ?: return null
            val fromAbi = (callables.fromAbiSymbol ?: resolver.codecFunction(callables.ownerFqName, callables.fromAbi, returnType = elementType)) ?: return null
            val carrierType = fromAbi.owner.regularParameters().singleOrNull()?.type ?: return null
            val abi = decodeArrayElement(builder, recipe.children.single(), carrierType, address) ?: return null
            emitEnumFromAbi(builder, elementType, abi) ?: resolver.call(builder, fromAbi, listOf(abi))
        }
        WinRTProjectionCallSiteRecipeKind.STRUCT -> {
            val callables = recipe.callables ?: return null
            resolver.codecCall(builder, callables.ownerFqName, callables.fromAbi, callables.fromAbiSymbol, listOf(address))
        }
        WinRTProjectionCallSiteRecipeKind.COM_REFERENCE,
        WinRTProjectionCallSiteRecipeKind.PROJECTION,
        WinRTProjectionCallSiteRecipeKind.ARRAY -> null
    }?.let { decoded ->
        if (decoded.type == elementType) decoded else builder.irAs(decoded, elementType)
    }

    private fun cleanupArrayElement(
        builder: DeclarationIrBuilder,
        recipe: WinRTProjectionCallSiteRecipe,
        address: IrExpression,
    ): IrExpression? = when (recipe.kind) {
        WinRTProjectionCallSiteRecipeKind.VALUE,
        WinRTProjectionCallSiteRecipeKind.GUID -> builder.irUnit()
        WinRTProjectionCallSiteRecipeKind.HSTRING -> objectCall(
            builder,
            nativeStringMarshallerDisposeAbi,
            listOf(readCarrier(builder, address, WinRTProjectionCallSiteAbiCarrier.ADDRESS) ?: return null),
        )
        WinRTProjectionCallSiteRecipeKind.ENUM ->
            cleanupArrayElement(builder, recipe.children.single(), address)
        WinRTProjectionCallSiteRecipeKind.STRUCT -> {
            val callables = recipe.callables ?: return null
            if (callables.disposeAbi.isBlank()) builder.irUnit()
            else resolver.codecCall(builder, callables.ownerFqName, callables.disposeAbi, callables.disposeAbiSymbol, listOf(address))
        }
        WinRTProjectionCallSiteRecipeKind.COM_REFERENCE,
        WinRTProjectionCallSiteRecipeKind.PROJECTION,
        WinRTProjectionCallSiteRecipeKind.ARRAY -> null
    }

    private fun cleanupArrayElements(
        builder: DeclarationIrBuilder,
        elementRecipe: WinRTProjectionCallSiteRecipe,
        data: IrExpression,
        length: IrExpression,
        elementSize: Int,
        pluginContext: IrPluginContext,
    ): IrExpression? = builder.irBlock(resultType = pluginContext.irBuiltIns.unitType) {
        val stableData = irTemporary(data, nameHint = "arrayCleanupData", isMutable = false)
        val stableLength = irTemporary(length, nameHint = "arrayCleanupLength", isMutable = false)
        val index = irTemporary(builder.irInt(0), nameHint = "arrayCleanupIndex", isMutable = true)
        val loop = builder.irWhile()
        loop.condition = intLessThan(builder, builder.irGet(index), builder.irGet(stableLength))
        loop.body = builder.irBlock(resultType = pluginContext.irBuiltIns.unitType) {
            val address = arrayElementAddress(
                builder,
                builder.irGet(stableData),
                builder.irGet(index),
                elementSize,
            ) ?: return null
            +(cleanupArrayElement(builder, elementRecipe, address) ?: return null)
            +builder.irSet(index.symbol, intPlus(builder, builder.irGet(index), builder.irInt(1)))
        }
        +loop
        +builder.irUnit()
    }

    private fun arrayElementAddress(
        builder: DeclarationIrBuilder,
        data: IrExpression,
        index: IrExpression,
        elementSize: Int,
    ): IrExpression? {
        val slice = platformAbiSlice ?: return null
        val longIndex = builder.irCall(primitiveSymbols.intToLong).apply { arguments[0] = index }
        val offset = builder.irCall(primitiveSymbols.longTimes).apply {
            arguments[0] = longIndex
            arguments[1] = builder.irLong(elementSize.toLong())
        }
        return resolver.memberCall(
            builder,
            slice,
            builder.irGetObject(requireNotNull(platformAbi)),
            listOf(data, offset, builder.irLong(elementSize.toLong())),
        )
    }

    private fun arrayElementSizeBytes(recipe: WinRTProjectionCallSiteRecipe): Int? = when (recipe.kind) {
        WinRTProjectionCallSiteRecipeKind.VALUE -> recipe.valueCarrier?.storageSizeBytesForArray()
        WinRTProjectionCallSiteRecipeKind.HSTRING,
        WinRTProjectionCallSiteRecipeKind.COM_REFERENCE -> Long.SIZE_BYTES
        WinRTProjectionCallSiteRecipeKind.GUID -> 16
        WinRTProjectionCallSiteRecipeKind.ENUM,
        WinRTProjectionCallSiteRecipeKind.PROJECTION -> arrayElementSizeBytes(recipe.children.single())
        WinRTProjectionCallSiteRecipeKind.STRUCT -> recipe.sizeBytes
        WinRTProjectionCallSiteRecipeKind.ARRAY -> null
    }

    private fun arrayElementAlignmentBytes(recipe: WinRTProjectionCallSiteRecipe): Int? = when (recipe.kind) {
        WinRTProjectionCallSiteRecipeKind.VALUE -> recipe.valueCarrier?.storageSizeBytesForArray()
        WinRTProjectionCallSiteRecipeKind.HSTRING,
        WinRTProjectionCallSiteRecipeKind.COM_REFERENCE -> Long.SIZE_BYTES
        WinRTProjectionCallSiteRecipeKind.GUID -> Int.SIZE_BYTES
        WinRTProjectionCallSiteRecipeKind.ENUM,
        WinRTProjectionCallSiteRecipeKind.PROJECTION -> arrayElementAlignmentBytes(recipe.children.single())
        WinRTProjectionCallSiteRecipeKind.STRUCT -> recipe.alignmentBytes
        WinRTProjectionCallSiteRecipeKind.ARRAY -> null
    }

    private fun arrayElementNeedsCleanup(recipe: WinRTProjectionCallSiteRecipe): Boolean = when (recipe.kind) {
        WinRTProjectionCallSiteRecipeKind.HSTRING,
        WinRTProjectionCallSiteRecipeKind.COM_REFERENCE -> true
        WinRTProjectionCallSiteRecipeKind.ENUM,
        WinRTProjectionCallSiteRecipeKind.PROJECTION -> arrayElementNeedsCleanup(recipe.children.single())
        WinRTProjectionCallSiteRecipeKind.STRUCT -> recipe.callables?.disposeAbi?.isNotBlank() == true
        WinRTProjectionCallSiteRecipeKind.VALUE,
        WinRTProjectionCallSiteRecipeKind.GUID -> false
        WinRTProjectionCallSiteRecipeKind.ARRAY -> error("WinRT ABI arrays cannot contain nested arrays.")
    }

    private fun WinRTProjectionCallSiteAbiCarrier.storageSizeBytesForArray(): Int = when (this) {
        WinRTProjectionCallSiteAbiCarrier.INT8 -> Byte.SIZE_BYTES
        WinRTProjectionCallSiteAbiCarrier.INT16 -> Short.SIZE_BYTES
        WinRTProjectionCallSiteAbiCarrier.INT32,
        WinRTProjectionCallSiteAbiCarrier.FLOAT32 -> Int.SIZE_BYTES
        WinRTProjectionCallSiteAbiCarrier.ADDRESS,
        WinRTProjectionCallSiteAbiCarrier.INT64,
        WinRTProjectionCallSiteAbiCarrier.FLOAT64 -> Long.SIZE_BYTES
    }

    private fun intLessThan(
        builder: DeclarationIrBuilder,
        left: IrExpression,
        right: IrExpression,
    ): IrExpression = builder.irCall(
        builder.context.irBuiltIns.lessFunByOperandType.getValue(builder.context.irBuiltIns.intClass),
    ).apply {
        arguments[0] = left
        arguments[1] = right
    }

    private fun intPlus(
        builder: DeclarationIrBuilder,
        left: IrExpression,
        right: IrExpression,
    ): IrExpression = builder.irCall(builder.context.irBuiltIns.intPlusSymbol).apply {
        arguments[0] = left
        arguments[1] = right
    }

    /**
     * Keeps the Kotlin String as the pin owner and lets the Native recipe thunk build the
     * temporary HSTRING for the call. The one-string HRESULT thunk accepts an unterminated span
     * of any length. Other shapes require a trailing NUL for their long inputs.
     */
    private fun emitDirectHStringInput(
        builder: DeclarationIrBuilder,
        function: IrSimpleFunction,
        value: IrVariable,
        pin: IrSimpleFunctionSymbol,
        continuation: (PreparedInput) -> IrExpression?,
    ): IrExpression = builder.irBlock(resultType = function.returnType) {
        val length = irTemporary(
            builder.irCall(winRTStringLength).apply { arguments[0] = builder.irGet(value) },
            nameHint = "hstringLength",
            isMutable = false,
            origin = IrDeclarationOrigin.IR_TEMPORARY_VARIABLE,
        )
        val pinned = irTemporary(
            builder.irCall(pin).apply {
                arguments[0] = builder.irGet(value)
                arguments[1] = builder.irGet(length)
            },
            nameHint = "pinnedHString",
            isMutable = false,
            origin = IrDeclarationOrigin.IR_TEMPORARY_VARIABLE,
        )
        val address = builder.irCall(winRTStringAddress).apply {
            arguments[0] = builder.irGet(pinned)
            arguments[1] = builder.irGet(length)
        }
        val downstream = continuation(
            PreparedInput(
                // The target HSTRING value is synthesized by the thunk. Keep an address-shaped
                // placeholder so the ordinary ABI carrier vector remains one value wide.
                abiValues = listOf(address),
                directInputs = listOf(
                    WinRTDirectCallInput(
                        carrier = WinRTProjectionCallSiteAbiCarrier.ADDRESS,
                        kind = WinRTDirectCallInputKind.HSTRING,
                        words = listOf(address, builder.irGet(length)),
                    ),
                ),
                keepAliveOwners = listOf(builder.irGet(pinned)),
            ),
        ) ?: abortCallSiteLowering()
        +downstream
    }

    private fun emitHStringInput(
        builder: DeclarationIrBuilder,
        function: IrSimpleFunction,
        recipe: WinRTProjectionCallSiteRecipe,
        value: IrVariable,
        pluginContext: IrPluginContext,
        continuation: (PreparedInput) -> IrExpression?,
    ): IrExpression = builder.irBlock(resultType = function.returnType) {
        // MarshalString.CreateMarshaler: empty strings have no marshaler to acquire/dispose.
        // Branch only around frame acquisition, so the continuation is emitted exactly once.
        val frameType = hStringReferenceFrameHandleGetter.owner.parameters.first().type.makeNullable()
        val frame = irTemporary(
            builder.irIfThenElse(
                type = frameType,
                condition = intLessThan(builder,
                    builder.irCall(winRTStringLength).apply { arguments[0] = builder.irGet(value) }, builder.irInt(1)),
                thenPart = builder.irNull(frameType),
                elsePart = builder.irCall(acquireHStringReferenceFrame).apply { arguments[0] = builder.irGet(value) },
            ),
            nameHint = "hstringFrame",
            isMutable = false,
            origin = IrDeclarationOrigin.IR_TEMPORARY_VARIABLE,
        )
        val handle = builder.irIfNull(
            type = hStringReferenceFrameHandleGetter.owner.returnType,
            subject = builder.irGet(frame),
            thenPart = platformAbiStaticProperty(builder, platformAbiNullPointerGetter)
                ?: abortCallSiteLowering("cannot resolve the empty HSTRING handle"),
            elsePart = builder.irCall(hStringReferenceFrameHandleGetter).apply {
                arguments[0] = builder.irAs(builder.irGet(frame), frameType.makeNotNull())
            },
        )
        +builder.irTry(
            type = function.returnType,
            tryResult = continuation(PreparedInput(listOf(handle))) ?: abortCallSiteLowering(),
            catches = emptyList(),
            finallyExpression = builder.irBlock(resultType = pluginContext.irBuiltIns.unitType) {
                +builder.irIfNull(
                    type = pluginContext.irBuiltIns.unitType,
                    subject = builder.irGet(frame),
                    thenPart = builder.irUnit(),
                    elsePart = builder.irCall(hStringReferenceFrameClose).apply {
                        arguments[0] = builder.irAs(builder.irGet(frame), frameType.makeNotNull())
                    },
                )
            },
        )
    }

    private fun emitGuidInput(
        builder: DeclarationIrBuilder,
        function: IrSimpleFunction,
        recipe: WinRTProjectionCallSiteRecipe,
        value: IrExpression,
        pluginContext: IrPluginContext,
        continuation: (PreparedInput) -> IrExpression?,
    ): IrExpression? = emitStructFrame(builder, function, recipe, clear = false, pluginContext) { frame, pointer ->
        val writeGuid = platformAbiWriteGuid ?: return@emitStructFrame null
        builder.irBlock(resultType = function.returnType) {
            +builder.irCall(writeGuid).apply {
                arguments[0] = builder.irGetObject(requireNotNull(platformAbi))
                arguments[1] = pointer()
                arguments[2] = value
            }
            +(continuation(PreparedInput(listOf(pointer()))) ?: abortCallSiteLowering())
        }
    }

    private fun emitArrayInput(
        builder: DeclarationIrBuilder,
        function: IrSimpleFunction,
        recipe: WinRTProjectionCallSiteRecipe,
        value: IrExpression,
        pluginContext: IrPluginContext,
        continuation: (PreparedInput) -> IrExpression?,
    ): IrExpression? {
        if (recipe.callables != null) return null
        val elementRecipe = recipe.children.singleOrNull() ?: return null
        val arrayType = value.type as? IrSimpleType ?: return null
        val elementType = arrayType.arguments.singleOrNull()?.typeOrNull ?: return null
        val arrayClass = arrayType.classOrNull ?: return null
        val sizeGetter = arrayClass.propertyGetter("size") ?: return null
        val getElement = arrayClass.functionNamedWithRegularParameterCount("get", 1) ?: return null
        val elementSize = arrayElementSizeBytes(elementRecipe) ?: return null
        val elementAlignment = arrayElementAlignmentBytes(elementRecipe) ?: return null
        // The HSTRING table owns all its references. Only inline elements need
        // per-element encoding and cleanup of the initialized prefix here.
        val strings = elementRecipe.kind == WinRTProjectionCallSiteRecipeKind.HSTRING
        val needsCleanup = !strings && arrayElementNeedsCleanup(elementRecipe)

        return builder.irBlock(resultType = function.returnType) {
            val stableArray = irTemporary(
                value,
                nameHint = "inputArray",
                isMutable = false,
                origin = IrDeclarationOrigin.IR_TEMPORARY_VARIABLE,
            )
            val length = irTemporary(
                resolver.memberCall(builder, sizeGetter, builder.irGet(stableArray), emptyList()),
                nameHint = "inputArrayLength",
                isMutable = false,
                origin = IrDeclarationOrigin.IR_TEMPORARY_VARIABLE,
            )
            val array = irTemporary(
                if (strings) {
                    resolver.topLevelCall(builder, createHStringInputArray, listOf(builder.irGet(stableArray)))
                } else objectCall(
                    builder,
                    winRTAbiArrayAllocateInput,
                    listOf(
                        builder.irGet(length),
                        builder.irInt(elementSize),
                        builder.irInt(elementAlignment),
                    ),
                ),
                nameHint = "inputAbiArray",
                isMutable = false,
                origin = IrDeclarationOrigin.IR_TEMPORARY_VARIABLE,
            )
            val data = irTemporary(
                resolver.memberCall(builder, winRTAbiArrayDataGetter, builder.irGet(array), emptyList()),
                nameHint = "inputArrayData",
                isMutable = false,
                origin = IrDeclarationOrigin.IR_TEMPORARY_VARIABLE,
            )
            val initialized = if (needsCleanup) {
                irTemporary(
                    builder.irInt(0),
                    nameHint = "initializedArrayElements",
                    isMutable = true,
                    origin = IrDeclarationOrigin.IR_TEMPORARY_VARIABLE,
                )
            } else {
                null
            }
            val call = continuation(
                PreparedInput(
                    abiValues = listOf(builder.irGet(length), builder.irGet(data)),
                    keepAliveOwners = listOf(builder.irGet(stableArray)),
                ),
            ) ?: abortCallSiteLowering()
            val encode = if (strings) call else builder.irBlock(resultType = function.returnType) {
                val index = irTemporary(
                    builder.irInt(0),
                    nameHint = "arrayIndex",
                    isMutable = true,
                    origin = IrDeclarationOrigin.IR_TEMPORARY_VARIABLE,
                )
                val loop = builder.irWhile()
                loop.condition = intLessThan(builder, builder.irGet(index), builder.irGet(length))
                loop.body = builder.irBlock(resultType = pluginContext.irBuiltIns.unitType) {
                    val address = arrayElementAddress(
                        builder,
                        builder.irGet(data),
                        builder.irGet(index),
                        elementSize,
                    ) ?: abortCallSiteLowering("cannot address direct array element")
                    if (initialized != null) {
                        +builder.irSet(
                            initialized.symbol,
                            intPlus(builder, builder.irGet(index), builder.irInt(1)),
                        )
                    }
                    val element = resolver.memberCall(
                        builder,
                        getElement,
                        builder.irGet(stableArray),
                        listOf(builder.irGet(index)),
                        elementType,
                    )
                    +(encodeArrayElement(builder, elementRecipe, element, address)
                        ?: abortCallSiteLowering("cannot encode direct array element ${elementRecipe.typeSignature}"))
                    +builder.irSet(index.symbol, intPlus(builder, builder.irGet(index), builder.irInt(1)))
                }
                +loop
                +call
            }
            val close = resolver.memberCall(builder, winRTAbiArrayClose, builder.irGet(array), emptyList())
            val cleanup = initialized?.let { count ->
                cleanupArrayElements(
                    builder = builder,
                    elementRecipe = elementRecipe,
                    data = builder.irGet(data),
                    length = builder.irGet(count),
                    elementSize = elementSize,
                    pluginContext = pluginContext,
                ) ?: abortCallSiteLowering("cannot clean direct input array elements")
            }
            val cleanupAndClose = if (cleanup == null) {
                close
            } else {
                emitCleanupSequence(
                    builder = builder,
                    function = function,
                    actions = listOf(cleanup, close),
                    pluginContext = pluginContext,
                    namePrefix = "inputArrayCleanup",
                ) ?: abortCallSiteLowering("cannot lower direct input array cleanup")
            }
            +builder.irTry(
                type = function.returnType,
                tryResult = encode,
                catches = emptyList(),
                finallyExpression = cleanupAndClose,
            )
        }
    }

    private fun emitStructInput(
        builder: DeclarationIrBuilder,
        function: IrSimpleFunction,
        recipe: WinRTProjectionCallSiteRecipe,
        value: IrExpression,
        pluginContext: IrPluginContext,
        continuation: (PreparedInput) -> IrExpression?,
    ): IrExpression? {
        val callables = recipe.callables ?: return null
        if (recipe.abiCarriers.size == 1 &&
            recipe.abiCarriers.single() != WinRTProjectionCallSiteAbiCarrier.ADDRESS &&
            callables.toAbi.isNotBlank()
        ) {
            val abi = resolver.codecCall(builder, callables.ownerFqName, callables.toAbi, callables.toAbiSymbol, listOf(value)) ?: return null
            return continuation(
                PreparedInput(listOf(normalizeCarrier(builder, recipe.abiCarriers.single(), abi) ?: return null)),
            )
        }
        if (callables.copyToAbi.isBlank()) return null
        return emitStructFrame(builder, function, recipe, clear = callables.disposeAbi.isNotBlank(), pluginContext) { frame, pointer ->
            val copy = resolver.codecCall(
                builder,
                callables.ownerFqName,
                callables.copyToAbi, callables.copyToAbiSymbol,
                listOf(value, pointer()),
            ) ?: return@emitStructFrame null
            val carrier = structCarrier(builder, frame, pointer(), recipe.abiCarriers.singleOrNull() ?: return@emitStructFrame null)
                ?: return@emitStructFrame null
            builder.irBlock(resultType = function.returnType) {
                val downstream = continuation(PreparedInput(listOf(carrier))) ?: abortCallSiteLowering()
                if (callables.disposeAbi.isBlank()) {
                    +copy
                    +downstream
                } else {
                    +builder.irTry(
                        type = function.returnType,
                        tryResult = builder.irBlock(resultType = function.returnType) {
                            +copy
                            +downstream
                        },
                        catches = emptyList(),
                        finallyExpression = resolver.codecCall(
                            builder,
                            callables.ownerFqName,
                            callables.disposeAbi, callables.disposeAbiSymbol,
                            listOf(pointer()),
                        ) ?: abortCallSiteLowering(),
                    )
                }
            }
        }
    }

    private fun emitProjectionInput(
        builder: DeclarationIrBuilder,
        function: IrSimpleFunction,
        recipe: WinRTProjectionCallSiteRecipe,
        value: IrExpression,
        pluginContext: IrPluginContext,
        nativeHStringInput: NativeHStringInput,
        continuation: (PreparedInput) -> IrExpression?,
    ): IrExpression? {
        val callables = recipe.callables ?: return null
        if (callables.createMarshaler.isNotBlank()) {
            if (callables.ownerFqName == "io.github.composefluent.winrt.runtime.WinRTDelegateBridge" &&
                callables.createMarshaler == "createProjectedDelegateArgument"
            ) {
                return emitOwnedDelegateInput(builder, function, recipe, value, continuation)
            }
            if (recipe.children.singleOrNull()?.referenceAccess ==
                WinRTProjectionCallSiteReferenceAccess.MANAGED_INSPECTABLE
            ) {
                return emitManagedInspectableFactoryInput(
                    builder = builder,
                    function = function,
                    recipe = recipe,
                    value = value,
                    callables = callables,
                    pluginContext = pluginContext,
                    continuation = continuation,
                )
            }
            return emitFactoryInput(
                builder,
                function,
                recipe,
                value,
                callables,
                pluginContext,
                continuation,
            )
        }
        if (callables.toAbi.isNotBlank()) {
            if (recipe.abiCarriers.size != 1) return null
            return builder.irBlock(resultType = function.returnType) {
                val stableValue = irTemporary(
                    value,
                    nameHint = "projectedInput",
                    isMutable = false,
                    origin = IrDeclarationOrigin.IR_TEMPORARY_VARIABLE,
                )
                val abi = irTemporary(
                    resolver.codecCall(
                        builder,
                        callables.ownerFqName,
                        callables.toAbi, callables.toAbiSymbol,
                        listOf(builder.irGet(stableValue)),
                    ) ?: abortCallSiteLowering(),
                    nameHint = "projectedAbi",
                    isMutable = false,
                    origin = IrDeclarationOrigin.IR_TEMPORARY_VARIABLE,
                )
                val normalized = normalizeCarrier(
                    builder,
                    recipe.abiCarriers.single(),
                    builder.irGet(abi),
                ) ?: abortCallSiteLowering()
                val owners = if (recipe.storageRecipe.kind == WinRTProjectionCallSiteRecipeKind.COM_REFERENCE) {
                    listOf(builder.irGet(stableValue))
                } else {
                    emptyList()
                }
                +(continuation(PreparedInput(listOf(normalized), keepAliveOwners = owners)) ?: abortCallSiteLowering())
            }
        }
        return emitInputRecipe(
            builder,
            function,
            recipe.children.single(),
            value,
            pluginContext,
            nativeHStringInput,
            continuation,
        )
    }

    /** An existing RCW holds a managed call lease; a freshly marshaled delegate holds a CCW reference. */
    private fun emitOwnedDelegateInput(
        builder: DeclarationIrBuilder,
        function: IrSimpleFunction,
        recipe: WinRTProjectionCallSiteRecipe,
        value: IrExpression,
        continuation: (PreparedInput) -> IrExpression?,
    ): IrExpression? {
        if (recipe.abiCarriers.size != 1) return null
        fun codec(name: String, vararg args: IrExpression): IrExpression =
            resolver.codecCall(builder, "io.github.composefluent.winrt.runtime.MarshalDelegate", name, null, args.toList())
                ?: abortCallSiteLowering()
        val symbol = (value as? org.jetbrains.kotlin.ir.expressions.IrGetValue)?.symbol
        val captureFactory = nativeCaptureInputs[function]?.get(symbol)
        val fresh = symbol?.let { it in freshDelegateInputs[function].orEmpty() } == true
        if (fresh) return builder.irBlock(resultType = function.returnType) {
            val acquired = if (captureFactory != null) {
                codec("acquireOwnedNativeCaptureCallReference", builder.irCall(captureFactory), value)
            } else codec("acquireFreshCallReference", builder.irAs(value, value.type.makeNotNull()))
            val owner = irTemporary(acquired,
                nameHint = "freshDelegateOwner", isMutable = false)
            val abi = if (captureFactory != null) builder.irGet(owner)
                else codec("localCallReferenceAbi", builder.irGet(owner))
            val carrier = normalizeCarrier(builder, recipe.abiCarriers.single(), abi) ?: abortCallSiteLowering()
            val downstream = continuation(PreparedInput(listOf(carrier))) ?: abortCallSiteLowering()
            +builder.irTry(
                type = function.returnType, tryResult = downstream, catches = emptyList(),
                finallyExpression = codec(
                    if (captureFactory != null) "disposeOwnedNativeCaptureCallReference" else "disposeLocalCallReference",
                    builder.irGet(owner),
                ),
            )
        }
        return builder.irBlock(resultType = function.returnType) {
            val input = irTemporary(value, nameHint = "delegateInput", isMutable = false)
            val hooks = embeddedDelegateState
            val embedded = hooks?.let {
                irTemporary(resolver.topLevelCall(builder, it.begin, listOf(builder.irGet(input))), "embeddedDelegate")
            }
            val acquireLocal = codec("tryAcquireLocalCallReference", builder.irGet(input))
            val local = irTemporary(if (embedded == null) acquireLocal else builder.irIfNull(
                type = acquireLocal.type, subject = builder.irGet(embedded),
                thenPart = acquireLocal, elsePart = builder.irNull(acquireLocal.type),
            ), nameHint = "localDelegateOwner", isMutable = false)
            fun localOwner() = builder.irAs(builder.irGet(local), local.type.makeNotNull())
            val findNative = codec("nativeCallReference", builder.irGet(input))
            val native = irTemporary(builder.irNull(findNative.type), nameHint = "delegateRcw", isMutable = true)
            val localAbi = codec("localCallReferenceAbi", localOwner())
            val prepared = builder.irIfNull(
                type = localAbi.type,
                subject = builder.irGet(local),
                thenPart = builder.irBlock(resultType = localAbi.type) {
                    +builder.irSet(native.symbol, findNative)
                    +codec("acquireFallbackCallAbi", builder.irGet(input), builder.irGet(native))
                },
                elsePart = localAbi,
            )
            fun select(symbol: IrSimpleFunctionSymbol?, fallback: IrExpression): IrExpression {
                if (symbol == null || embedded == null) return fallback
                val reference = builder.irAs(builder.irGet(embedded), embedded.type.makeNotNull())
                return builder.irIfNull(
                    type = fallback.type,
                    subject = builder.irGet(embedded),
                    thenPart = fallback,
                    elsePart = resolver.topLevelCall(builder, symbol, listOf(reference)),
                )
            }
            val abi = irTemporary(select(hooks?.pointer, prepared), nameHint = "delegateAbi", isMutable = false)
            val carrier = normalizeCarrier(builder, recipe.abiCarriers.single(), builder.irGet(abi))
                ?: abortCallSiteLowering()
            val downstream = continuation(PreparedInput(
                abiValues = listOf(carrier), keepAliveOwners = listOf(builder.irGet(input)),
            )) ?: abortCallSiteLowering()
            val releaseNative = codec("releaseFallbackCallAbi", builder.irGet(native), builder.irGet(abi))
            +builder.irTry(
                type = function.returnType,
                tryResult = downstream,
                catches = emptyList(),
                finallyExpression = select(hooks?.end, builder.irIfNull(
                    type = releaseNative.type, subject = builder.irGet(local),
                    thenPart = releaseNative, elsePart = codec("disposeLocalCallReference", localOwner()),
                )),
            )
        }
    }

    /**
     * Lower an inspectable managed-object input as borrow-first/owned-fallback.  The ABI fact is
     * supplied by generated WinMD metadata; the concrete branch and keep-alive are emitted here so
     * runtime-owned and module/intrinsic call sites share exactly the same fast path.
     */
    private fun emitManagedInspectableFactoryInput(
        builder: DeclarationIrBuilder,
        function: IrSimpleFunction,
        recipe: WinRTProjectionCallSiteRecipe,
        value: IrExpression,
        callables: WinRTProjectionCallSiteCallables,
        pluginContext: IrPluginContext,
        continuation: (PreparedInput) -> IrExpression?,
    ): IrExpression? {
        val platformAbi = platformAbi ?: return null
        val isNullPointer = platformAbiIsNullPointer ?: return null
        val nullPointer = platformAbiStaticProperty(builder, platformAbiNullPointerGetter)
            ?: return null
        return builder.irBlock(resultType = function.returnType) {
            val stableValue = irTemporary(
                value,
                nameHint = "managedInspectableInput",
                isMutable = false,
                origin = IrDeclarationOrigin.IR_TEMPORARY_VARIABLE,
            )

            val factoryCall = resolver.codecCall(
                builder, callables.ownerFqName, callables.createMarshaler,
                callables.createMarshalerSymbol, listOf(builder.irGet(stableValue)),
            ) ?: abortCallSiteLowering()
            val factoryClass = factoryCall.type.classOrNull ?: abortCallSiteLowering()
            require(recipe.abiCarriers.size == 1 && callables.extraCarrierProperties.isEmpty())
            val getter = factoryClass.propertyGetter(callables.carrierProperty) ?: abortCallSiteLowering()
            val owned = irTemporary(builder.irNull(factoryCall.type.makeNullable()),
                nameHint = "ownedInspectableMarshaler", isMutable = true)
            val address = irTemporary(nullPointer, nameHint = "inspectableAddress", isMutable = true)
            val native = if (callables.scopedNativeInspectable && callables.copyFromAbi.isEmpty())
                nativeInspectableInput else null
            val lease = native?.let {
                irTemporary(builder.irNull(it.begin.owner.returnType), nameHint = "inspectableLease", isMutable = true)
            }
            fun isNull(expression: IrExpression) = builder.irCall(isNullPointer).apply {
                arguments[0] = builder.irGetObject(platformAbi)
                arguments[1] = expression
            }
            val factoryUsed = callables.copyFromAbi.takeIf(String::isNotBlank)?.let {
                irTemporary(builder.irBoolean(false), nameHint = "inspectableFactoryUsed", isMutable = true)
            }
            val carrier = resolver.memberCall(builder, getter,
                builder.irAs(builder.irGet(owned), factoryClass.owner.defaultType), emptyList())
            val selected = if (factoryCall.type.isNullable()) builder.irIfNull(
                type = carrier.type, subject = builder.irGet(owned),
                thenPart = zeroValue(builder, carrier.type) ?: abortCallSiteLowering(), elsePart = carrier,
            ) else carrier
            val preparation = builder.irBlock(resultType = pluginContext.irBuiltIns.unitType) {
                val borrow = resolver.topLevelCall(builder, nativeInputHelpers?.borrow ?: tryBorrowWinRTManagedInspectableAbi,
                    listOf(builder.irGet(stableValue)))
                if (native != null && lease != null) {
                    +builder.irSet(lease.symbol, resolver.topLevelCall(builder, native.begin,
                        listOf(builder.irGet(stableValue))))
                    +builder.irSet(address.symbol, builder.irIfNull(address.type, builder.irGet(lease),
                        borrow, resolver.topLevelCall(builder, native.pointer, listOf(builder.irGet(lease)))))
                } else {
                    +builder.irSet(address.symbol, borrow)
                }
                +builder.irIfThen(pluginContext.irBuiltIns.unitType,
                    isNull(builder.irGet(address)),
                    builder.irBlock(resultType = pluginContext.irBuiltIns.unitType) {
                        +builder.irSet(owned.symbol, factoryCall)
                        factoryUsed?.let { +builder.irSet(it.symbol, builder.irBoolean(true)) }
                        +builder.irSet(address.symbol,
                            normalizeCarrier(builder, recipe.abiCarriers.single(), selected) ?: abortCallSiteLowering())
                    },
                )
            }
            val postCall = factoryUsed?.let { used ->
                {
                    builder.irIfThen(pluginContext.irBuiltIns.unitType, builder.irGet(used),
                        resolver.codecCall(builder, callables.ownerFqName, callables.copyFromAbi,
                            callables.copyFromAbiSymbol,
                            listOf(builder.irAs(builder.irGet(owned), factoryCall.type), builder.irGet(stableValue)),
                        ) ?: abortCallSiteLowering())
                }
            }
            // CsWinRT prepares marshalers, invokes once, then conditionally disposes them.
            // Emit the continuation outside all branches, including for multiple object inputs.
            val downstream = continuation(PreparedInput(
                abiValues = listOf(builder.irGet(address)), postCall = postCall,
                keepAliveOwners = listOf(builder.irGet(stableValue)),
            )) ?: abortCallSiteLowering()
            +builder.irTry(
                type = function.returnType,
                tryResult = builder.irBlock(resultType = function.returnType) {
                    +if (recipe.nullable) builder.irIfNull(
                        type = pluginContext.irBuiltIns.unitType, subject = builder.irGet(stableValue),
                        thenPart = builder.irUnit(), elsePart = preparation,
                    ) else preparation
                    +downstream
                },
                catches = emptyList(),
                finallyExpression = (closeFactoryMarshaler(builder, owned, factoryClass,
                    callables.closeMarshaler, pluginContext) ?: abortCallSiteLowering()).let { close ->
                    if (native != null && lease != null) builder.irIfNull(
                        pluginContext.irBuiltIns.unitType, builder.irGet(lease), close,
                        resolver.topLevelCall(builder, native.end, listOf(builder.irGet(lease))),
                    ) else close
                },
            )
        }
    }

    private fun emitFactoryInput(
        builder: DeclarationIrBuilder,
        function: IrSimpleFunction,
        recipe: WinRTProjectionCallSiteRecipe,
        value: IrExpression,
        callables: WinRTProjectionCallSiteCallables,
        pluginContext: IrPluginContext,
        continuation: (PreparedInput) -> IrExpression?,
    ): IrExpression? {
        val argument = if (recipe.storageRecipe.kind == WinRTProjectionCallSiteRecipeKind.ARRAY &&
            callables.createMarshalerSymbol?.owner?.regularParameters()?.singleOrNull()?.type == pluginContext.irBuiltIns.intType
        ) {
            val size = value.type.classOrNull?.propertyGetter("size") ?: return null
            resolver.memberCall(builder, size, value, emptyList())
        } else value
        val factoryCall = resolver.codecCall(
            builder,
            callables.ownerFqName,
            callables.createMarshaler, callables.createMarshalerSymbol,
            listOf(argument),
        ) ?: return null
        val factoryClass = factoryCall.type.classOrNull ?: return null
        val propertyNames = listOf(callables.carrierProperty) + callables.extraCarrierProperties
        if (propertyNames.size != recipe.abiCarriers.size) return null
        return builder.irBlock(resultType = function.returnType) {
            val marshaler = irTemporary(
                factoryCall,
                nameHint = "marshaler",
                isMutable = false,
                origin = IrDeclarationOrigin.IR_TEMPORARY_VARIABLE,
            )
            val carrierValues = propertyNames.mapIndexed { index, propertyName ->
                val getter = factoryClass.propertyGetter(propertyName) ?: abortCallSiteLowering()
                val nonNullReceiver = builder.irAs(builder.irGet(marshaler), factoryClass.owner.defaultType)
                val property = resolver.memberCall(builder, getter, nonNullReceiver, emptyList())
                val selected = if (factoryCall.type.isNullable()) {
                    builder.irIfNull(
                        type = property.type,
                        subject = builder.irGet(marshaler),
                        thenPart = zeroValue(builder, property.type) ?: abortCallSiteLowering(),
                        elsePart = property,
                    )
                } else {
                    property
                }
                normalizeCarrier(builder, recipe.abiCarriers[index], selected) ?: abortCallSiteLowering()
            }
            val postCall = callables.copyFromAbi.takeIf(String::isNotBlank)?.let { copyName ->
                {
                    resolver.codecCall(
                        builder,
                        callables.ownerFqName,
                        copyName, callables.copyFromAbiSymbol,
                        listOf(builder.irGet(marshaler), value),
                    )
                }
            }
            val downstream = continuation(PreparedInput(abiValues = carrierValues, postCall = postCall)) ?: abortCallSiteLowering()
            +builder.irTry(
                type = function.returnType,
                tryResult = downstream,
                catches = emptyList(),
                finallyExpression = closeFactoryMarshaler(
                    builder,
                    marshaler,
                    factoryClass,
                    callables.closeMarshaler,
                    pluginContext,
                ) ?: abortCallSiteLowering(),
            )
        }
    }

    private fun closeFactoryMarshaler(
        builder: DeclarationIrBuilder,
        marshaler: IrVariable,
        factoryClass: IrClassSymbol,
        closeName: String,
        pluginContext: IrPluginContext,
    ): IrExpression? {
        val close = resolver.function(requireNotNull(factoryClass.owner.fqNameWhenAvailable), closeName, emptyList(), "kotlin.Unit") ?: return null
        val receiver = builder.irAs(builder.irGet(marshaler), factoryClass.owner.defaultType)
        val call = resolver.memberCall(builder, close, receiver, emptyList())
        return if (marshaler.type.isNullable()) {
            builder.irIfNull(
                type = pluginContext.irBuiltIns.unitType,
                subject = builder.irGet(marshaler),
                thenPart = builder.irUnit(),
                elsePart = call,
            )
        } else {
            call
        }
    }

    private fun emitOutputStorage(
        builder: DeclarationIrBuilder,
        function: IrSimpleFunction,
        recipe: WinRTProjectionCallSiteRecipe,
        clear: Boolean,
        pluginContext: IrPluginContext,
        continuation: (OutputStorage) -> IrExpression?,
    ): IrExpression? {
        val storageRecipe = recipe.storageRecipe
        return if (storageRecipe.kind == WinRTProjectionCallSiteRecipeKind.STRUCT ||
            storageRecipe.kind == WinRTProjectionCallSiteRecipeKind.GUID
        ) {
            // Preserve value-initialized GUID out storage when a pooled frame is reused.
            emitStructFrame(builder, function, storageRecipe,
                clear || storageRecipe.kind == WinRTProjectionCallSiteRecipeKind.GUID, pluginContext) { frame, pointer ->
                continuation(OutputStorage(listOf(pointer()), emptyList(), frame))
            }
        } else {
            emitScalarOutputFrames(
                builder,
                function,
                count = recipe.abiCarriers.size,
                clear = clear,
                pluginContext = pluginContext,
                frames = emptyList(),
                continuation = continuation,
            )
        }
    }

    private fun emitScalarOutputFrames(
        builder: DeclarationIrBuilder,
        function: IrSimpleFunction,
        count: Int,
        clear: Boolean,
        pluginContext: IrPluginContext,
        frames: List<IrVariable>,
        continuation: (OutputStorage) -> IrExpression?,
    ): IrExpression? {
        if (frames.size == count) {
            val addresses = frames.map { frame ->
                builder.irCall(scalarScratchFramePointerGetter).apply { arguments[0] = builder.irGet(frame) }
            }
            return continuation(OutputStorage(addresses, frames, null))
        }
        return builder.irBlock(resultType = function.returnType) {
            val frame = irTemporary(
                builder.irCall(acquireScalarScratchFrame).apply { arguments[0] = builder.irBoolean(clear) },
                nameHint = "resultFrame${frames.size}",
                isMutable = false,
                origin = IrDeclarationOrigin.IR_TEMPORARY_VARIABLE,
            )
            +builder.irTry(
                type = function.returnType,
                tryResult = emitScalarOutputFrames(
                    builder,
                    function,
                    count,
                    clear,
                    pluginContext,
                    frames + frame,
                    continuation,
                ) ?: abortCallSiteLowering(),
                catches = emptyList(),
                finallyExpression = builder.irBlock(resultType = pluginContext.irBuiltIns.unitType) {
                    +builder.irCall(scalarScratchFrameClose).apply { arguments[0] = builder.irGet(frame) }
                },
            )
        }
    }

    private fun emitStructFrame(
        builder: DeclarationIrBuilder,
        function: IrSimpleFunction,
        recipe: WinRTProjectionCallSiteRecipe,
        clear: Boolean,
        pluginContext: IrPluginContext,
        continuation: (IrVariable, () -> IrExpression) -> IrExpression?,
    ): IrExpression? {
        val acquire = acquireStructScratchFrame ?: return null
        val pointerGetter = structScratchFramePointerGetter ?: return null
        val close = structScratchFrameClose ?: return null
        return builder.irBlock(resultType = function.returnType) {
            val frame = irTemporary(
                builder.irCall(acquire).apply {
                    arguments[0] = builder.irLong(recipe.sizeBytes.toLong())
                    arguments[1] = builder.irLong(recipe.alignmentBytes.toLong())
                    arguments[2] = builder.irBoolean(clear)
                },
                nameHint = "structFrame",
                isMutable = false,
                origin = IrDeclarationOrigin.IR_TEMPORARY_VARIABLE,
            )
            fun pointer() = builder.irCall(pointerGetter).apply { arguments[0] = builder.irGet(frame) }
            +builder.irTry(
                type = function.returnType,
                tryResult = continuation(frame, ::pointer) ?: abortCallSiteLowering(),
                catches = emptyList(),
                finallyExpression = builder.irBlock(resultType = pluginContext.irBuiltIns.unitType) {
                    +builder.irCall(close).apply { arguments[0] = builder.irGet(frame) }
                },
            )
        }
    }

    private fun emitInvocation(
        builder: DeclarationIrBuilder,
        function: IrSimpleFunction,
        descriptor: WinRTProjectionCallSiteDescriptor,
        callerOwnedConstructor: IrConstructorSymbol?,
        parameters: List<IrValueParameter>,
        pluginContext: IrPluginContext,
        state: LoweringState,
    ): IrExpression? {
        if (canUseSimpleResultInvocation(descriptor, state)) {
            return emitSimpleResultInvocation(
                builder = builder,
                function = function,
                descriptor = descriptor,
                parameters = parameters,
                pluginContext = pluginContext,
                state = state,
            )
        }
        val allocatedOwnedOutputs = state.allocatedOutputs.filter { output ->
            output.slot.ownership == WinRTProjectionCallSiteOwnership.OWNED
        }
        val owners = listOf(builder.irGet(parameters[0])) + state.keepAliveOwners
        if (allocatedOwnedOutputs.isEmpty()) {
            return emitInvocationBody(
                builder = builder,
                function = function,
                descriptor = descriptor,
                callerOwnedConstructor = callerOwnedConstructor,
                parameters = parameters,
                pluginContext = pluginContext,
                state = state,
                owners = owners,
                ownedOutputs = emptyList(),
            )
        }
        return builder.irBlock(resultType = function.returnType) {
            val ownedOutputs = allocatedOwnedOutputs.mapIndexed { index, output ->
                OwnedOutputState(
                    output = output,
                    claimed = irTemporary(
                        builder.irBoolean(false),
                        nameHint = "outputClaimed$index",
                        isMutable = true,
                        origin = IrDeclarationOrigin.IR_TEMPORARY_VARIABLE,
                    ),
                )
            }
            // Every normal exit commits its outputs in assignOutput, decodeResult or
            // assembleCallerOutputs. Only a failure can leave an unclaimed ABI slot.
            +builder.irTry(
                type = function.returnType,
                tryResult = emitInvocationBody(
                    builder = builder,
                    function = function,
                    descriptor = descriptor,
                    callerOwnedConstructor = callerOwnedConstructor,
                    parameters = parameters,
                    pluginContext = pluginContext,
                    state = state,
                    owners = owners,
                    ownedOutputs = ownedOutputs,
                ) ?: return null,
                catches = listOf(
                    catchThrowable(builder, function, pluginContext, "callFailure") { error ->
                        builder.irBlock(resultType = function.returnType) {
                            +(emitOwnedOutputCleanup(builder, function, ownedOutputs, error, pluginContext) ?: return null)
                            +IrThrowImpl(
                                builder.startOffset,
                                builder.endOffset,
                                pluginContext.irBuiltIns.nothingType,
                                builder.irGet(error),
                            )
                        }
                    }
                ),
                finallyExpression = null,
            )
        }
    }

    private fun emitInvocationBody(
        builder: DeclarationIrBuilder,
        function: IrSimpleFunction,
        descriptor: WinRTProjectionCallSiteDescriptor,
        callerOwnedConstructor: IrConstructorSymbol?,
        parameters: List<IrValueParameter>,
        pluginContext: IrPluginContext,
        state: LoweringState,
        owners: List<IrExpression>,
        ownedOutputs: List<OwnedOutputState>,
    ): IrExpression? = builder.irBlock(resultType = function.returnType) {
        val hResult = irTemporary(
            directCallBackend.emitDirect(
                builder = builder,
                pluginContext = pluginContext,
                ownerFunction = function,
                instance = state.receiverPointer(),
                slot = builder.irGet(parameters[1]),
                inputs = state.directInputs,
            ) ?: return null,
            nameHint = "hr",
            isMutable = false,
            origin = IrDeclarationOrigin.IR_TEMPORARY_VARIABLE,
        )
        owners.forEach { owner ->
            +builder.irCall(winRTKeepAlive).apply { arguments[0] = owner }
        }
        if (descriptor.hResultPolicy == WinRTProjectionCallSiteHResultPolicy.CHECK) {
            +checkCallResult(builder, hResult)
        }
        state.postCalls.forEach { postCall -> +(postCall() ?: return null) }
        state.allocatedOutputs.forEach { output ->
            if (output is PreparedOutput) {
                +(assignOutput(builder, function, output, ownedOutputs, pluginContext) ?: return null)
            }
        }
        val result = state.result
        when {
            descriptor.hResultPolicy == WinRTProjectionCallSiteHResultPolicy.RETURN -> +builder.irGet(hResult)
            callerOwnedConstructor != null -> +(
                assembleCallerOutputs(
                    builder,
                    function,
                    callerOwnedConstructor,
                    state,
                    ownedOutputs,
                    pluginContext,
                ) ?: return null
            )
            result != null -> +(
                decodeResult(
                    builder,
                    function,
                    function.returnType,
                    result,
                    ownedOutputs,
                    pluginContext,
                ) ?: return null
            )
            else -> +builder.irUnit()
        }
    }

    /**
     * Keeps single-scalar results on the small typed-getter route. An owned projection may join
     * only when its exact codec consumes ownership on every exit; all other owned outputs retain
     * the full transaction below.
     */
    private fun canUseSimpleResultInvocation(
        descriptor: WinRTProjectionCallSiteDescriptor,
        state: LoweringState,
    ): Boolean {
        val result = state.result ?: return false
        if (state.allocatedOutputs.size != 1 || state.postCalls.isNotEmpty()) return false
        if (result.slot.ownership != WinRTProjectionCallSiteOwnership.NONE &&
            !result.slot.isSingleConsumingOwnedProjection(descriptor)
        ) {
            return false
        }
        val storage = result.storage
        return storage.scalarFrames.size == 1 && storage.structFrame == null && storage.addresses.size == 1
    }

    private fun emitSimpleResultInvocation(
        builder: DeclarationIrBuilder,
        function: IrSimpleFunction,
        descriptor: WinRTProjectionCallSiteDescriptor,
        parameters: List<IrValueParameter>,
        pluginContext: IrPluginContext,
        state: LoweringState,
    ): IrExpression? {
        val result = state.result ?: return null
        val consumingOwnedProjection = result.slot.isSingleConsumingOwnedProjection(descriptor)
        val instance = state.receiverPointer()
        val call = directCallBackend.emitDirect(
            builder = builder,
            pluginContext = pluginContext,
            ownerFunction = function,
            instance = instance,
            slot = builder.irGet(parameters[1]),
            inputs = state.directInputs,
        ) ?: return null
        return builder.irBlock(resultType = function.returnType) {
            val hResult = irTemporary(
                call,
                nameHint = "hr",
                isMutable = false,
                origin = IrDeclarationOrigin.IR_TEMPORARY_VARIABLE,
            )
            +builder.irCall(winRTKeepAlive).apply {
                arguments[0] = builder.irGet(parameters[0])
            }
            state.keepAliveOwners.forEach { owner ->
                +builder.irCall(winRTKeepAlive).apply { arguments[0] = owner }
            }
            if (descriptor.hResultPolicy == WinRTProjectionCallSiteHResultPolicy.CHECK) {
                +(emitResultHResultCheck(
                    builder, function, result, hResult, consumingOwnedProjection, pluginContext,
                ) ?: return null)
            }
            +(if (consumingOwnedProjection) {
                decodeDirectResult(
                    builder = builder,
                    returnType = function.returnType,
                    recipe = result.slot.recipe,
                    storage = result.storage,
                    slot = result.slot,
                    pluginContext = pluginContext,
                ) ?: return null
            } else {
                decodeResult(
                    builder = builder,
                    function = function,
                    returnType = function.returnType,
                    result = result,
                    ownedOutputs = emptyList(),
                    pluginContext = pluginContext,
                ) ?: return null
            })
        }
    }

    private fun emitResultHResultCheck(
        builder: DeclarationIrBuilder,
        function: IrSimpleFunction,
        result: PreparedStorage,
        hResult: IrVariable,
        consumingOwnedProjection: Boolean,
        pluginContext: IrPluginContext,
    ): IrExpression? {
        fun checkedHResult() = builder.irCall(hResultConstructor).apply {
            arguments[0] = builder.irGet(hResult)
        }
        fun requireSuccess() = checkCallResult(builder, hResult)
        if (!consumingOwnedProjection) return requireSuccess()
        return builder.irIfThen(
            type = pluginContext.irBuiltIns.unitType,
            condition = resolver.memberCall(builder, hResultIsFailureGetter, checkedHResult(), emptyList()),
            thenPart = builder.irBlock(resultType = pluginContext.irBuiltIns.unitType) {
                +(cleanupOwnedRecipe(builder, function, result.slot.recipe, result.storage, pluginContext)
                    ?: return null)
                +requireSuccess()
                +builder.irUnit()
            },
        )
    }

    private fun WinRTProjectionCallSiteSlot.isSingleConsumingOwnedProjection(
        descriptor: WinRTProjectionCallSiteDescriptor,
    ): Boolean =
        descriptor.hResultPolicy == WinRTProjectionCallSiteHResultPolicy.CHECK &&
            recipe.kind == WinRTProjectionCallSiteRecipeKind.PROJECTION && decoderConsumesOwnedOutput

    private fun assembleCallerOutputs(
        builder: DeclarationIrBuilder,
        function: IrSimpleFunction,
        constructor: IrConstructorSymbol,
        state: LoweringState,
        ownedOutputs: List<OwnedOutputState>,
        pluginContext: IrPluginContext,
    ): IrExpression? {
        return builder.irBlock(resultType = function.returnType) {
            val constructorParameters = constructor.owner.regularParameters()
            val callerOutputs = state.allocatedOutputs.filter { it.slot.direction == WinRTProjectionCallSiteSlotDirection.CALLER_OUT }
            if (callerOutputs.size != constructorParameters.size) return null
            val values = callerOutputs.mapIndexed { index, output ->
                val parameter = constructorParameters[index]
                +claimConsumingOutput(builder, output.slot, output.storage, ownedOutputs)
                irTemporary(
                    decodeDirectResult(
                        builder = builder,
                        returnType = parameter.type,
                        recipe = output.slot.recipe,
                        storage = output.storage,
                        slot = output.slot,
                        pluginContext = pluginContext,
                    ) ?: return null,
                    nameHint = "callerOutput$index",
                    isMutable = false,
                    origin = IrDeclarationOrigin.IR_TEMPORARY_VARIABLE,
                )
            }
            val result = irTemporary(
                builder.irCall(constructor).apply {
                    constructor.owner.parameters.forEachIndexed { parameterIndex, parameter ->
                        if (parameter.kind == IrParameterKind.Regular) {
                            val regularIndex = constructor.owner.parameters.take(parameterIndex)
                                .count { candidate -> candidate.kind == IrParameterKind.Regular }
                            arguments[parameterIndex] = builder.irGet(values[regularIndex])
                        }
                    }
                },
                nameHint = "callerOutputResult",
                isMutable = false,
                origin = IrDeclarationOrigin.IR_TEMPORARY_VARIABLE,
            )
            callerOutputs.forEach { output ->
                +(completeOwnedOutput(builder, function, output.slot, output.storage, ownedOutputs, pluginContext) ?: return null)
            }
            +builder.irGet(result)
        }
    }

    private fun emitOwnedOutputCleanup(
        builder: DeclarationIrBuilder,
        function: IrSimpleFunction,
        ownedOutputs: List<OwnedOutputState>,
        primaryFailure: IrVariable,
        pluginContext: IrPluginContext,
    ): IrExpression? {
        val actions = ownedOutputs.asReversed().map { state ->
            val output = state.output
            val cleanup = cleanupOwnedRecipe(builder, function, output.slot.recipe, output.storage, pluginContext)
                ?: return null
            builder.irIfThen(
                pluginContext.irBuiltIns.unitType,
                builder.irNotEquals(builder.irGet(state.claimed), builder.irBoolean(true)),
                cleanup,
            )
        }
        return emitCleanupSequence(builder, function, actions, pluginContext, "ownedOutput", primaryFailure)
    }

    private fun emitCleanupSequence(
        builder: DeclarationIrBuilder,
        function: IrSimpleFunction,
        actions: List<IrExpression>,
        pluginContext: IrPluginContext,
        namePrefix: String,
        primaryFailure: IrVariable? = null,
    ): IrExpression? = builder.irBlock(resultType = pluginContext.irBuiltIns.unitType) {
        val throwableType = pluginContext.irBuiltIns.throwableType
        val nullableThrowableType = throwableType.makeNullable()
        val addSuppressed = resolver.topLevelFunction(FqName("kotlin"), "addSuppressed", listOf("kotlin.Throwable"), "kotlin.Unit", "kotlin.Throwable")
            ?: resolver.function(FqName("kotlin.Throwable"), "addSuppressed", listOf("kotlin.Throwable"), "kotlin.Unit")
            ?: return null
        fun suppress(primary: IrExpression, secondary: IrExpression) =
            resolver.memberCall(builder, addSuppressed, primary, listOf(secondary))

        // Multiple cleanup failures remain grouped under the first one, even if the call failed.
        val cleanupFailure = if (actions.size == 1 && primaryFailure != null) null else irTemporary(
            builder.irNull(nullableThrowableType),
            nameHint = "${namePrefix}Failure",
            isMutable = true,
            origin = IrDeclarationOrigin.IR_TEMPORARY_VARIABLE,
        )
        actions.forEachIndexed { index, action ->
            +builder.irTry(
                type = pluginContext.irBuiltIns.unitType,
                tryResult = action,
                catches = listOf(
                    catchThrowable(builder, function, pluginContext, "${namePrefix}Error$index") { error ->
                        when {
                            cleanupFailure == null -> suppress(builder.irGet(requireNotNull(primaryFailure)), builder.irGet(error))
                            index == 0 -> builder.irSet(cleanupFailure.symbol, builder.irGet(error))
                            else -> builder.irIfThenElse(
                                type = pluginContext.irBuiltIns.unitType,
                                condition = builder.irNotEquals(builder.irGet(cleanupFailure), builder.irNull(nullableThrowableType)),
                                thenPart = suppress(builder.irAs(builder.irGet(cleanupFailure), throwableType), builder.irGet(error)),
                                elsePart = builder.irSet(cleanupFailure.symbol, builder.irGet(error)),
                            )
                        }
                    },
                ),
                finallyExpression = null,
            )
        }
        if (cleanupFailure != null) {
            val failure = builder.irAs(builder.irGet(cleanupFailure), throwableType)
            +builder.irIfThen(
                type = pluginContext.irBuiltIns.unitType,
                condition = builder.irNotEquals(builder.irGet(cleanupFailure), builder.irNull(nullableThrowableType)),
                thenPart = if (primaryFailure != null) {
                    suppress(builder.irGet(primaryFailure), failure)
                } else {
                    IrThrowImpl(builder.startOffset, builder.endOffset, pluginContext.irBuiltIns.nothingType, failure)
                },
            )
        }
        +builder.irUnit()
    }

    private inline fun catchThrowable(
        builder: DeclarationIrBuilder,
        function: IrSimpleFunction,
        pluginContext: IrPluginContext,
        name: String,
        result: (IrVariable) -> IrExpression,
    ): IrCatch {
        val parameter = IrVariableImpl(
            null,
            builder.startOffset,
            builder.endOffset,
            IrDeclarationOrigin.CATCH_PARAMETER,
            Name.identifier(name),
            pluginContext.irBuiltIns.throwableType,
            IrVariableSymbolImpl(),
            isVar = false,
            isConst = false,
            isLateinit = false,
        ).apply { parent = function }
        return IrCatchImpl(builder.startOffset, builder.endOffset, parameter).apply {
            this.result = result(parameter)
        }
    }

    private fun assignOutput(
        builder: DeclarationIrBuilder,
        function: IrSimpleFunction,
        output: PreparedOutput,
        ownedOutputs: List<OwnedOutputState>,
        pluginContext: IrPluginContext,
    ): IrExpression? {
        val decoded = decodeDirectResult(
            builder = builder,
            returnType = output.projectedType,
            recipe = output.slot.recipe,
            storage = output.storage,
            slot = output.slot,
            pluginContext = pluginContext,
        ) ?: return null
        return builder.irBlock(resultType = pluginContext.irBuiltIns.unitType) {
            +claimConsumingOutput(builder, output.slot, output.storage, ownedOutputs)
            val value = irTemporary(
                decoded,
                nameHint = "outputValue",
                isMutable = false,
                origin = IrDeclarationOrigin.IR_TEMPORARY_VARIABLE,
            )
            val valueSetter = output.holder.type.classOrNull?.propertySetter("value")
                ?: return null
            +resolver.memberCall(
                builder = builder,
                function = valueSetter,
                receiver = output.holder,
                arguments = listOf(builder.irGet(value)),
            )
            +(completeOwnedOutput(builder, function, output.slot, output.storage, ownedOutputs, pluginContext) ?: return null)
            +builder.irUnit()
        }
    }

    private fun cleanupOwnedRecipe(
        builder: DeclarationIrBuilder,
        function: IrSimpleFunction,
        recipe: WinRTProjectionCallSiteRecipe,
        storage: OutputStorage,
        pluginContext: IrPluginContext,
    ): IrExpression? =
        when (recipe.kind) {
            WinRTProjectionCallSiteRecipeKind.VALUE,
            WinRTProjectionCallSiteRecipeKind.GUID,
            WinRTProjectionCallSiteRecipeKind.ENUM -> builder.irUnit()
            WinRTProjectionCallSiteRecipeKind.HSTRING -> {
                val handle = scalarRead(builder, recipe, storage) ?: return null
                objectCall(builder, nativeStringMarshallerDisposeAbi, listOf(handle))
            }
            WinRTProjectionCallSiteRecipeKind.STRUCT -> {
                val callables = recipe.callables ?: return null
                if (callables.disposeAbi.isBlank()) {
                    builder.irUnit()
                } else {
                    resolver.codecCall(
                        builder,
                        callables.ownerFqName,
                        callables.disposeAbi, callables.disposeAbiSymbol,
                        listOf(storage.addresses.singleOrNull() ?: return null),
                    )
                }
            }
            WinRTProjectionCallSiteRecipeKind.COM_REFERENCE -> {
                val read = scalarRead(builder, recipe, storage) ?: return null
                val isNull = platformAbiIsNullPointer ?: return null
                // The null check and Release must observe the same ABI result. Each
                // use gets a distinct IR node, including on the failure cleanup path.
                builder.irBlock(resultType = pluginContext.irBuiltIns.unitType) {
                    val pointer = irTemporary(read, nameHint = "ownedResult")
                    +builder.irIfThenElse(
                        type = pluginContext.irBuiltIns.unitType,
                        condition = builder.irCall(isNull).apply {
                            arguments[0] = builder.irGetObject(requireNotNull(platformAbi))
                            arguments[1] = builder.irGet(pointer)
                        },
                        thenPart = builder.irUnit(),
                        elsePart = builder.irBlock(resultType = pluginContext.irBuiltIns.unitType) {
                            +objectCall(builder, winRTPlatformApiReleaseRaw, listOf(builder.irGet(pointer)))
                            +builder.irUnit()
                        },
                    )
                }
            }
            WinRTProjectionCallSiteRecipeKind.PROJECTION -> {
                val callables = recipe.callables ?: return null
                if (callables.disposeAbi.isBlank()) {
                    cleanupOwnedRecipe(builder, function, recipe.children.single(), storage, pluginContext)
                } else {
                    val abiValue = rawStoredValue(builder, recipe.children.single(), storage) ?: return null
                    resolver.codecCall(builder, callables.ownerFqName, callables.disposeAbi, callables.disposeAbiSymbol, listOf(abiValue))
                }
            }
            WinRTProjectionCallSiteRecipeKind.ARRAY -> {
                val callables = recipe.callables
                if (callables == null) {
                    cleanupOwnedDirectArray(builder, function, recipe, storage, pluginContext)
                } else {
                    if (callables.disposeAbi.isBlank() || storage.addresses.size != recipe.abiCarriers.size) return null
                    resolver.codecCall(builder, callables.ownerFqName, callables.disposeAbi, callables.disposeAbiSymbol, storage.addresses)
                }
            }
        }

    private fun rawStoredValue(
        builder: DeclarationIrBuilder,
        recipe: WinRTProjectionCallSiteRecipe,
        storage: OutputStorage,
    ): IrExpression? =
        when (recipe.kind) {
            WinRTProjectionCallSiteRecipeKind.VALUE,
            WinRTProjectionCallSiteRecipeKind.HSTRING,
            WinRTProjectionCallSiteRecipeKind.COM_REFERENCE -> scalarRead(builder, recipe, storage)
            WinRTProjectionCallSiteRecipeKind.GUID,
            WinRTProjectionCallSiteRecipeKind.STRUCT -> storage.addresses.singleOrNull()
            WinRTProjectionCallSiteRecipeKind.ENUM,
            WinRTProjectionCallSiteRecipeKind.PROJECTION -> rawStoredValue(
                builder,
                recipe.children.single(),
                storage,
            )
            WinRTProjectionCallSiteRecipeKind.ARRAY -> null
        }

    private fun objectCall(
        builder: DeclarationIrBuilder,
        function: IrSimpleFunctionSymbol,
        arguments: List<IrExpression>,
    ): IrExpression {
        val owner = function.owner.parent as IrClass
        return resolver.memberCall(builder, function, builder.irGetObject(owner.symbol), arguments)
    }

    private fun decodeResult(
        builder: DeclarationIrBuilder,
        function: IrSimpleFunction,
        returnType: IrType,
        result: PreparedStorage,
        ownedOutputs: List<OwnedOutputState>,
        pluginContext: IrPluginContext,
    ): IrExpression? = builder.irBlock(resultType = returnType) {
        +claimConsumingOutput(builder, result.slot, result.storage, ownedOutputs)
        val value = irTemporary(
            decodeDirectResult(builder, returnType, result.slot.recipe, result.storage, result.slot, pluginContext)
                ?: return null,
            nameHint = "resultValue",
            isMutable = false,
            origin = IrDeclarationOrigin.IR_TEMPORARY_VARIABLE,
        )
        +(completeOwnedOutput(builder, function, result.slot, result.storage, ownedOutputs, pluginContext) ?: return null)
        +builder.irGet(value)
    }

    /** Claim before invoking a consuming decoder so the failure path cannot dispose its input twice. */
    private fun claimConsumingOutput(
        builder: DeclarationIrBuilder,
        slot: WinRTProjectionCallSiteSlot,
        storage: OutputStorage,
        ownedOutputs: List<OwnedOutputState>,
    ): IrExpression {
        if (!slot.decoderConsumesOwnedOutput) return builder.irUnit()
        val output = ownedOutputs.singleOrNull { it.output.storage === storage } ?: return builder.irUnit()
        return builder.irSet(output.claimed.symbol, builder.irBoolean(true))
    }

    private fun completeOwnedOutput(
        builder: DeclarationIrBuilder,
        function: IrSimpleFunction,
        slot: WinRTProjectionCallSiteSlot,
        storage: OutputStorage,
        ownedOutputs: List<OwnedOutputState>,
        pluginContext: IrPluginContext,
    ): IrExpression? {
        if (slot.decoderConsumesOwnedOutput) return builder.irUnit()
        val ownedOutput = ownedOutputs.singleOrNull { output -> output.output.storage === storage }
            ?: return builder.irUnit()
        return builder.irBlock(resultType = pluginContext.irBuiltIns.unitType) {
            +builder.irSet(ownedOutput.claimed.symbol, builder.irBoolean(true))
            if (slot.recipe.storageRecipe.kind == WinRTProjectionCallSiteRecipeKind.ARRAY ||
                slot.recipe.storageRecipe.kind == WinRTProjectionCallSiteRecipeKind.STRUCT
            ) {
                +(cleanupOwnedRecipe(builder, function, slot.recipe, storage, pluginContext) ?: return null)
            }
            +builder.irUnit()
        }
    }

    private fun decodeDirectResult(
        builder: DeclarationIrBuilder,
        returnType: IrType,
        recipe: WinRTProjectionCallSiteRecipe,
        storage: OutputStorage,
        slot: WinRTProjectionCallSiteSlot,
        pluginContext: IrPluginContext,
    ): IrExpression? =
        when (recipe.kind) {
            WinRTProjectionCallSiteRecipeKind.VALUE ->
                primitiveSymbols.fromAbi(builder, recipe, returnType, scalarRead(builder, recipe, storage) ?: return null)
            WinRTProjectionCallSiteRecipeKind.HSTRING -> {
                val frame = storage.scalarFrames.singleOrNull() ?: return null
                builder.irCall(scalarScratchFrameConsumeOwnedHString).apply { arguments[0] = builder.irGet(frame) }
            }
            WinRTProjectionCallSiteRecipeKind.GUID -> {
                val readGuid = platformAbiReadGuid ?: return null
                builder.irCall(readGuid).apply {
                    arguments[0] = builder.irGetObject(requireNotNull(platformAbi))
                    arguments[1] = storage.addresses.single()
                }
            }
            WinRTProjectionCallSiteRecipeKind.ENUM -> {
                val child = recipe.children.single()
                val callables = recipe.callables ?: return null
                val fromAbi = (callables.fromAbiSymbol ?: resolver.codecFunction(callables.ownerFqName, callables.fromAbi, returnType = returnType)) ?: return null
                val childProjectedType = fromAbi.owner.regularParameters().singleOrNull()?.type ?: return null
                val raw = decodeDirectResult(builder, childProjectedType, child, storage, slot, pluginContext)
                    ?: return null
                emitEnumFromAbi(builder, returnType, raw) ?: resolver.call(builder, fromAbi, listOf(raw))
            }
            WinRTProjectionCallSiteRecipeKind.STRUCT -> decodeStructResult(builder, returnType, recipe, storage, slot)
            WinRTProjectionCallSiteRecipeKind.COM_REFERENCE ->
                decodeComReferenceResult(builder, returnType, recipe, storage)
            WinRTProjectionCallSiteRecipeKind.ARRAY -> {
                val callables = recipe.callables
                if (callables == null) {
                    decodeDirectArrayResult(builder, returnType, recipe, storage, pluginContext)
                } else {
                    if (callables.fromAbi.isBlank()) return null
                    resolver.codecCall(builder, callables.ownerFqName, callables.fromAbi, callables.fromAbiSymbol, storage.addresses)
                }
            }
            WinRTProjectionCallSiteRecipeKind.PROJECTION -> {
                val callables = recipe.callables ?: return null
                if (callables.fromAbi.isBlank()) return null
                callables.projectedWrapSymbol?.let { fromAbi ->
                    return decodeDirectProjectionResult(
                        builder = builder,
                        returnType = returnType,
                        recipe = recipe,
                        storage = storage,
                        slot = slot,
                        pluginContext = pluginContext,
                        fromAbi = fromAbi,
                    )
                }
                val rawAddressType = resolver.classSymbol(WINRT_RAW_ADDRESS_FQ_NAME)?.owner?.defaultType ?: return null
                val raw = decodeDirectResult(
                    builder,
                    rawAddressType,
                    recipe.children.single(),
                    storage,
                    slot,
                    pluginContext,
                ) ?: return null
                resolver.codecCall(builder, callables.ownerFqName, callables.fromAbi, callables.fromAbiSymbol, listOf(raw))
                    ?.let { expression ->
                        if (expression.type == returnType) expression else builder.irAs(expression, returnType)
                    }
            }
        }

    private fun decodeDirectArrayResult(
        builder: DeclarationIrBuilder,
        returnType: IrType,
        recipe: WinRTProjectionCallSiteRecipe,
        storage: OutputStorage,
        pluginContext: IrPluginContext,
    ): IrExpression? {
        val addresses = storage.addresses.takeIf { it.size == 2 } ?: return null
        val elementRecipe = recipe.children.singleOrNull() ?: return null
        val arrayType = returnType as? IrSimpleType ?: return null
        if (arrayType.classFqName != KOTLIN_ARRAY_FQ_NAME) return null
        val elementType = arrayType.arguments.singleOrNull()?.typeOrNull ?: return null
        val arrayClass = arrayType.classOrNull ?: return null
        val setElement = arrayClass.functionNamedWithRegularParameterCount("set", 2) ?: return null
        val elementSize = arrayElementSizeBytes(elementRecipe) ?: return null
        val error = resolver.topLevelFunction(FqName("kotlin"), "error", listOf("kotlin.Any"), "kotlin.Nothing") ?: return null
        val isNull = platformAbiIsNullPointer ?: return null

        return builder.irBlock(resultType = returnType) {
            val length = irTemporary(
                readCarrier(builder, addresses[0], WinRTProjectionCallSiteAbiCarrier.INT32) ?: return null,
                nameHint = "resultArrayLength",
                isMutable = false,
            )
            val data = irTemporary(
                readCarrier(builder, addresses[1], WinRTProjectionCallSiteAbiCarrier.ADDRESS) ?: return null,
                nameHint = "resultArrayData",
                isMutable = false,
            )
            +builder.irIfThen(
                type = pluginContext.irBuiltIns.unitType,
                condition = intLessThan(builder, builder.irGet(length), builder.irInt(0)),
                thenPart = resolver.topLevelCall(
                    builder,
                    error,
                    listOf(builder.irString("WinRT returned a negative array length.")),
                ),
            )
            +builder.irIfThen(
                type = pluginContext.irBuiltIns.unitType,
                condition = intLessThan(builder, builder.irInt(0), builder.irGet(length)),
                thenPart = builder.irIfThen(
                    type = pluginContext.irBuiltIns.unitType,
                    condition = builder.irCall(isNull).apply {
                        arguments[0] = builder.irGetObject(requireNotNull(platformAbi))
                        arguments[1] = builder.irGet(data)
                    },
                    thenPart = resolver.topLevelCall(
                        builder,
                        error,
                        listOf(builder.irString("WinRT returned a null array buffer with a non-zero length.")),
                    ),
                ),
            )
            val result = irTemporary(
                builder.irCall(pluginContext.irBuiltIns.arrayOfNulls, returnType).apply {
                    typeArguments[0] = elementType
                    arguments[0] = builder.irGet(length)
                },
                nameHint = "resultArray",
                isMutable = false,
            )
            val index = irTemporary(builder.irInt(0), nameHint = "arrayIndex", isMutable = true)
            val loop = builder.irWhile()
            loop.condition = intLessThan(builder, builder.irGet(index), builder.irGet(length))
            loop.body = builder.irBlock(resultType = pluginContext.irBuiltIns.unitType) {
                val address = arrayElementAddress(
                    builder,
                    builder.irGet(data),
                    builder.irGet(index),
                    elementSize,
                ) ?: abortCallSiteLowering("cannot address direct output array element")
                val element = decodeArrayElement(builder, elementRecipe, elementType, address)
                    ?: abortCallSiteLowering("cannot decode direct array element ${elementRecipe.typeSignature}")
                +resolver.memberCall(
                    builder,
                    setElement,
                    builder.irGet(result),
                    listOf(builder.irGet(index), element),
                )
                +builder.irSet(index.symbol, intPlus(builder, builder.irGet(index), builder.irInt(1)))
            }
            +loop
            +builder.irGet(result)
        }
    }

    private fun cleanupOwnedDirectArray(
        builder: DeclarationIrBuilder,
        function: IrSimpleFunction,
        recipe: WinRTProjectionCallSiteRecipe,
        storage: OutputStorage,
        pluginContext: IrPluginContext,
    ): IrExpression? {
        val addresses = storage.addresses.takeIf { it.size == 2 } ?: return null
        val elementRecipe = recipe.children.singleOrNull() ?: return null
        val elementSize = arrayElementSizeBytes(elementRecipe) ?: return null
        val isNull = platformAbiIsNullPointer ?: return null
        return builder.irBlock(resultType = pluginContext.irBuiltIns.unitType) {
            val length = irTemporary(
                readCarrier(builder, addresses[0], WinRTProjectionCallSiteAbiCarrier.INT32) ?: return null,
                nameHint = "ownedArrayLength",
                isMutable = false,
            )
            val data = irTemporary(
                readCarrier(builder, addresses[1], WinRTProjectionCallSiteAbiCarrier.ADDRESS) ?: return null,
                nameHint = "ownedArrayData",
                isMutable = false,
            )
            val cleanupElements = if (arrayElementNeedsCleanup(elementRecipe)) {
                cleanupArrayElements(
                    builder = builder,
                    elementRecipe = elementRecipe,
                    data = builder.irGet(data),
                    length = builder.irGet(length),
                    elementSize = elementSize,
                    pluginContext = pluginContext,
                ) ?: abortCallSiteLowering("cannot clean direct output array elements")
            } else {
                builder.irUnit()
            }
            val free = objectCall(
                builder,
                winRTPlatformApiCoTaskMemFreeRaw,
                listOf(builder.irGet(data)),
            )
            +builder.irIfThenElse(
                type = pluginContext.irBuiltIns.unitType,
                condition = builder.irCall(isNull).apply {
                    arguments[0] = builder.irGetObject(requireNotNull(platformAbi))
                    arguments[1] = builder.irGet(data)
                },
                thenPart = builder.irUnit(),
                elsePart = emitCleanupSequence(
                    builder = builder,
                    function = function,
                    actions = listOf(cleanupElements, free),
                    pluginContext = pluginContext,
                    namePrefix = "ownedArrayCleanup",
                ) ?: return null,
            )
        }
    }

    private fun decodeStructResult(
        builder: DeclarationIrBuilder,
        returnType: IrType,
        recipe: WinRTProjectionCallSiteRecipe,
        storage: OutputStorage,
        slot: WinRTProjectionCallSiteSlot,
    ): IrExpression? {
        val callables = recipe.callables ?: abortCallSiteLowering("struct result has no callable contract")
        val pointer = storage.addresses.singleOrNull()
            ?: abortCallSiteLowering("struct result has ${storage.addresses.size} storage addresses instead of one")
        val decode = if (recipe.abiCarriers.singleOrNull() != WinRTProjectionCallSiteAbiCarrier.ADDRESS &&
            callables.fromAbiCarrier.isNotBlank()
        ) {
            val raw = structCarrier(
                builder,
                storage.structFrame ?: abortCallSiteLowering("struct result has no scratch frame"),
                pointer,
                recipe.abiCarriers.single(),
            ) ?: abortCallSiteLowering("struct result cannot read ${recipe.abiCarriers.single()} carrier")
            resolver.codecCall(builder, callables.ownerFqName, callables.fromAbiCarrier, callables.fromAbiCarrierSymbol, listOf(raw))
        } else {
            resolver.codecCall(builder, callables.ownerFqName, callables.fromAbi, callables.fromAbiSymbol, listOf(pointer))
        } ?: abortCallSiteLowering(
            "struct result cannot call ${callables.ownerFqName}." +
                if (recipe.abiCarriers.singleOrNull() != WinRTProjectionCallSiteAbiCarrier.ADDRESS &&
                    callables.fromAbiCarrier.isNotBlank()
                ) {
                    callables.fromAbiCarrier
                } else {
                    callables.fromAbi
                },
        )
        return if (decode.type == returnType) decode else builder.irAs(decode, returnType)
    }

    private fun decodeDirectProjectionResult(
        builder: DeclarationIrBuilder,
        returnType: IrType,
        recipe: WinRTProjectionCallSiteRecipe,
        storage: OutputStorage,
        slot: WinRTProjectionCallSiteSlot,
        pluginContext: IrPluginContext,
        fromAbi: IrSimpleFunctionSymbol,
    ): IrExpression? {
        val child = recipe.children.singleOrNull() ?: return null
        val parameterType = fromAbi.owner.regularParameters().singleOrNull()?.type ?: return null
        val interfaceId = child.projectedTypeHandleSymbol?.let { typeHandleGetter ->
            knownComReferenceInterfaceId(builder, typeHandleGetter) ?: return null
        }
        val rawAddressType = resolver.classSymbol(WINRT_RAW_ADDRESS_FQ_NAME)?.owner?.defaultType ?: return null
        val rawAddress = decodeDirectResult(
            builder,
            rawAddressType,
            child,
            storage,
            slot,
            pluginContext,
        ) ?: return null
        val isNull = platformAbiIsNullPointer ?: return null
        val abi = platformAbi ?: return null
        val error = if (recipe.nullable) {
            null
        } else {
            resolver.topLevelFunction(FqName("kotlin"), "error", listOf("kotlin.Any"), "kotlin.Nothing") ?: return null
        }
        val expectedClass = returnType.classOrNull
        // C++/WinRT selects the concrete wrapper at generation time. Keep the
        // legacy validator for handwritten interfaces; the proven base
        // has a final native-reference accessor, including its uninitialized state.
        val generatedLiveness = expectedClass?.owner?.superTypes?.any {
            it.classFqName == FqName("io.github.composefluent.winrt.runtime.WinRTObjectBase")
        } == true
        return builder.irBlock(resultType = returnType) {
            val address = irTemporary(
                rawAddress,
                nameHint = "projectionAbi",
                isMutable = false,
                origin = IrDeclarationOrigin.IR_TEMPORARY_VARIABLE,
            )
            val nullResult = if (recipe.nullable) {
                builder.irNull(returnType)
            } else {
                resolver.topLevelCall(
                    builder,
                    requireNotNull(error),
                    listOf(builder.irString("WINRT_E_NULL_ABI_RETURN")),
                )
            }
            val nonNullResult = builder.irBlock(resultType = returnType) {
                val fastCached = if (
                    child.referenceAccess == WinRTProjectionCallSiteReferenceAccess.INSPECTABLE_REFERENCE &&
                        expectedClass != null
                ) {
                    irTemporary(
                        if (generatedLiveness) resolver.topLevelCall(
                            builder, tryFindOwnedRuntimeClassRcwCandidate, listOf(builder.irGet(address)),
                        ) else resolver.topLevelCall(
                            builder,
                            tryConsumeOwnedRuntimeClassRcw,
                            listOf(
                                builder.irGet(address),
                                IrClassReferenceImpl(
                                    startOffset = 0,
                                    endOffset = 0,
                                    type = pluginContext.irBuiltIns.kClassClass.typeWith(expectedClass.starProjectedType),
                                    symbol = expectedClass,
                                    classType = expectedClass.starProjectedType,
                                ),
                            ),
                        ),
                        nameHint = "cachedRuntimeClass",
                        isMutable = false,
                        origin = IrDeclarationOrigin.IR_TEMPORARY_VARIABLE,
                    )
                } else {
                    null
                }
                val ownedFactory = if (child.referenceAccess == WinRTProjectionCallSiteReferenceAccess.INSPECTABLE_REFERENCE) {
                    // JVM recipes can omit TYPE_HANDLE. The selected wrap method
                    // still identifies the projection's Metadata companion.
                    fromAbi.owner.parent as? IrClass
                } else null
                fun ownedMethod(name: String) = ownedFactory?.declarations?.filterIsInstance<IrSimpleFunction>()?.singleOrNull {
                    it.name.asString() == name &&
                        (it.visibility == DescriptorVisibilities.PUBLIC ||
                            it.visibility == DescriptorVisibilities.INTERNAL &&
                            it.origin != IrDeclarationOrigin.IR_EXTERNAL_DECLARATION_STUB) &&
                        it.regularParameters().singleOrNull()?.type?.classFqName == WINRT_RAW_ADDRESS_FQ_NAME &&
                        it.returnType.classOrNull == returnType.classOrNull
                }
                val wrapOwned = ownedMethod("wrapOwned")
                fun wrapResult(metadata: IrVariable? = null): IrExpression = if (wrapOwned != null) {
                    resolver.memberCall(
                        builder, wrapOwned.symbol,
                        metadata?.let { builder.irGet(it) } ?: builder.irGetObject((wrapOwned.parent as IrClass).symbol),
                        listOf(builder.irGet(address)),
                    )
                } else {
                    val reference = decodeComReferenceAddress(
                        builder = builder,
                        returnType = parameterType,
                        referenceAccess = child.referenceAccess,
                        address = builder.irGet(address),
                        interfaceId = interfaceId,
                        marshalingType = child.projectedTypeHandleSymbol?.let {
                            knownComReferenceMarshalingType(builder, it)
                        },
                    ) ?: abortCallSiteLowering("plain projection output cannot construct ${parameterType.classFqName}")
                    resolver.call(builder, fromAbi, listOf(reference))
                }.let { expression ->
                    if (expression.type == returnType) expression else builder.irAs(expression, returnType)
                }
                if (fastCached == null) {
                    +wrapResult()
                } else if (generatedLiveness) {
                    val afterMiss = ownedMethod("wrapOwnedAfterCandidateMiss")
                    fun miss(): IrExpression {
                        if (afterMiss == null) return wrapResult()
                        return builder.irBlock(resultType = returnType) {
                            // Both miss variants use the same companion. Keep its initialization
                            // below the hit test, even when both factory bodies are inlined.
                            val factory = (afterMiss.parent as IrClass).symbol
                            val metadata = if (directCallBackend.supportsNativeRecipeThunks) {
                                irTemporary(builder.irGetObject(factory), nameHint = "missMetadata")
                            } else null
                            +builder.irIfNull(
                                type = returnType,
                                subject = builder.irGet(fastCached),
                                thenPart = resolver.memberCall(
                                    builder, afterMiss.symbol, metadata?.let { builder.irGet(it) } ?: builder.irGetObject(factory),
                                    listOf(builder.irGet(address)),
                                ),
                                elsePart = wrapResult(metadata),
                            )
                        }
                    }
                    val live = builder.irIfThenElse(
                        type = pluginContext.irBuiltIns.booleanType,
                        condition = builder.irIs(builder.irGet(fastCached), returnType.makeNotNull()),
                        thenPart = resolver.topLevelCall(
                            builder, isLiveRuntimeClassRcwCandidate,
                            listOf(builder.irImplicitCast(builder.irGet(fastCached),
                                isLiveRuntimeClassRcwCandidate.owner.regularParameters().single().type)),
                        ),
                        elsePart = builder.irBoolean(false),
                    )
                    +builder.irIfThenElse(
                        type = returnType, condition = live,
                        thenPart = builder.irBlock(resultType = returnType) {
                            val release = nativeInputHelpers?.release
                            +if (release != null) resolver.topLevelCall(builder, release, listOf(builder.irGet(address)))
                            else resolver.memberCall(builder, winRTPlatformApiReleaseRaw,
                                builder.irGetObject(requireNotNull(winRTPlatformApi)), listOf(builder.irGet(address)))
                            +builder.irImplicitCast(builder.irGet(fastCached), returnType)
                        },
                        elsePart = miss(),
                    )
                } else {
                    +builder.irIfNull(
                        type = returnType,
                        subject = builder.irGet(fastCached),
                        thenPart = wrapResult(),
                        elsePart = builder.irAs(builder.irGet(fastCached), returnType),
                    )
                }
            }
            +builder.irIfThenElse(
                type = returnType,
                condition = builder.irCall(isNull).apply {
                    arguments[0] = builder.irGetObject(abi)
                    arguments[1] = builder.irGet(address)
                },
                thenPart = nullResult,
                elsePart = nonNullResult,
            )
        }
    }

    private fun decodeComReferenceResult(
        builder: DeclarationIrBuilder,
        returnType: IrType,
        recipe: WinRTProjectionCallSiteRecipe,
        storage: OutputStorage,
    ): IrExpression? {
        val address = scalarRead(builder, recipe, storage) ?: return null
        val interfaceId = recipe.projectedTypeHandleSymbol?.let { typeHandleGetter ->
            knownComReferenceInterfaceId(builder, typeHandleGetter) ?: return null
        }
        return decodeComReferenceAddress(
            builder, returnType, recipe.referenceAccess, address, interfaceId,
            recipe.projectedTypeHandleSymbol?.let { knownComReferenceMarshalingType(builder, it) },
        )
    }

    private fun knownComReferenceInterfaceId(
        builder: DeclarationIrBuilder,
        typeHandleGetter: IrSimpleFunctionSymbol,
    ): IrExpression? {
        val owner = typeHandleGetter.owner.parent as? IrClass ?: return null
        val typeHandle = builder.irCall(typeHandleGetter).apply {
            arguments[0] = builder.irGetObject(owner.symbol)
        }
        val interfaceIdGetter = typeHandleGetter.owner.returnType.classOrNull
            ?.propertyGetter("interfaceId") ?: return null
        return resolver.memberCall(builder, interfaceIdGetter, typeHandle, emptyList())
    }

    private fun marshalingTypeGetter(typeHandleGetter: IrSimpleFunctionSymbol): IrSimpleFunctionSymbol? =
        (typeHandleGetter.owner.parent as? IrClass)?.symbol?.propertyGetter("MARSHALING_TYPE")?.takeIf {
            it.owner.returnType.classFqName == WINRT_REFERENCE_MARSHALING_TYPE_FQ_NAME && !it.owner.returnType.isNullable()
        }

    private fun knownComReferenceMarshalingType(
        builder: DeclarationIrBuilder,
        typeHandleGetter: IrSimpleFunctionSymbol,
    ): IrExpression? {
        val metadata = typeHandleGetter.owner.parent as? IrClass ?: return null
        // Only generated sealed classes with a known WinMD policy expose this.
        // Interface IIDs and unsealed base classes do not establish agility.
        val getter = marshalingTypeGetter(typeHandleGetter) ?: return null
        return resolver.memberCall(builder, getter, builder.irGetObject(metadata.symbol), emptyList())
    }

    private fun decodeComReferenceAddress(
        builder: DeclarationIrBuilder,
        returnType: IrType,
        referenceAccess: WinRTProjectionCallSiteReferenceAccess?,
        address: IrExpression,
        interfaceId: IrExpression? = null,
        marshalingType: IrExpression? = null,
    ): IrExpression? {
        if (returnType.classFqName == WINRT_RAW_ADDRESS_FQ_NAME) return address
        return when (referenceAccess) {
            WinRTProjectionCallSiteReferenceAccess.RAW_ADDRESS -> address
            WinRTProjectionCallSiteReferenceAccess.RAW_COM_PTR -> {
                val asComPtr = rawAddressAsComPtr ?: return null
                builder.irCall(asComPtr).apply {
                    arguments[0] = address
                }
            }
            WinRTProjectionCallSiteReferenceAccess.UNKNOWN_REFERENCE -> {
                val adopt = winRTAdoptProjectedInterfaceReference
                if (interfaceId != null && adopt != null) {
                    resolver.topLevelCall(builder, adopt, listOf(address, interfaceId))
                } else {
                    constructOwnedComReference(builder, WINRT_IUNKNOWN_REFERENCE_FQ_NAME, address, interfaceId)
                }
            }
            WinRTProjectionCallSiteReferenceAccess.INSPECTABLE_REFERENCE ->
                constructOwnedComReference(builder, WINRT_INSPECTABLE_REFERENCE_FQ_NAME, address, interfaceId, marshalingType)
            else -> null
        }
    }

    private fun constructOwnedComReference(
        builder: DeclarationIrBuilder,
        classFqName: FqName,
        address: IrExpression,
        interfaceId: IrExpression? = null,
        marshalingType: IrExpression? = null,
    ): IrExpression? {
        val asComPtr = rawAddressAsComPtr ?: return null
        val rawComPtr = builder.irCall(asComPtr).apply {
            arguments[0] = address
        }
        val referenceClass = resolver.classSymbol(classFqName) ?: return null
        val constructor = if (marshalingType == null) {
            referenceClass.rawComPtrConstructor()
        } else {
            if (interfaceId == null) return null
            referenceClass.owner.declarations.filterIsInstance<IrConstructor>().singleOrNull { candidate ->
                candidate.regularParameters().map { it.type.classFqName } == listOf(
                    WINRT_RAW_COM_PTR_FQ_NAME, WINRT_GUID_FQ_NAME, WINRT_REFERENCE_MARSHALING_TYPE_FQ_NAME,
                )
            }?.symbol
        } ?: return null
        return builder.irCall(constructor).apply {
            val pointerIndex = constructor.owner.parameters.indexOfFirst { parameter ->
                parameter.kind == IrParameterKind.Regular && parameter.type.classFqName == WINRT_RAW_COM_PTR_FQ_NAME
            }
            if (pointerIndex < 0) return null
            arguments[pointerIndex] = rawComPtr
            if (interfaceId != null) {
                val interfaceIdIndex = constructor.owner.parameters.indexOfFirst { parameter ->
                    parameter.kind == IrParameterKind.Regular && parameter.type.classFqName == WINRT_GUID_FQ_NAME
                }
                if (interfaceIdIndex < 0) return null
                arguments[interfaceIdIndex] = interfaceId
            }
            if (marshalingType != null) {
                val index = constructor.owner.parameters.indexOfFirst {
                    it.kind == IrParameterKind.Regular && it.type.classFqName == WINRT_REFERENCE_MARSHALING_TYPE_FQ_NAME
                }
                arguments[index] = marshalingType
            }
        }
    }

    private fun scalarRead(
        builder: DeclarationIrBuilder,
        recipe: WinRTProjectionCallSiteRecipe,
        storage: OutputStorage,
    ): IrExpression? {
        storage.directScalarValue?.let { return it() }
        val carrier = recipe.valueCarrier ?: return null
        val frame = storage.scalarFrames.singleOrNull()
        if (frame != null) {
            val symbol = scalarReads.resolve(carrier) { suffix, type ->
                requiredCallSiteSymbol(
                    "NativeScalarScratchFrame.read$suffix",
                    resolver.function(WINRT_NATIVE_SCALAR_SCRATCH_FRAME_FQ_NAME, "read$suffix", emptyList(), type),
                )
            } ?: abortCallSiteLowering()
            return builder.irCall(symbol).apply { arguments[0] = builder.irGet(frame) }
        }
        return readCarrier(builder, storage.addresses.singleOrNull() ?: return null, carrier)
    }

    private fun structCarrier(
        builder: DeclarationIrBuilder,
        frame: IrVariable,
        pointer: IrExpression,
        carrier: WinRTProjectionCallSiteAbiCarrier,
    ): IrExpression? {
        when (carrier) {
            WinRTProjectionCallSiteAbiCarrier.ADDRESS -> return pointer
            WinRTProjectionCallSiteAbiCarrier.FLOAT32, WinRTProjectionCallSiteAbiCarrier.FLOAT64 -> return null
            else -> Unit
        }
        val symbol = structReads.resolve(carrier) { suffix, type ->
            structFrame?.let {
                resolver.function(WINRT_NATIVE_STRUCT_SCRATCH_FRAME_FQ_NAME, "read${suffix}Carrier", emptyList(), type)
            }
        } ?: return null
        return builder.irCall(symbol).apply { arguments[0] = builder.irGet(frame) }
    }

    private fun emitComReferenceInput(
        builder: DeclarationIrBuilder,
        function: IrSimpleFunction,
        recipe: WinRTProjectionCallSiteRecipe,
        value: IrExpression,
        pluginContext: IrPluginContext,
        continuation: (PreparedInput) -> IrExpression?,
    ): IrExpression? = when (recipe.referenceAccess) {
            WinRTProjectionCallSiteReferenceAccess.RAW_ADDRESS ->
                continuation(PreparedInput(listOf(value)))
            WinRTProjectionCallSiteReferenceAccess.RAW_COM_PTR ->
                continuation(PreparedInput(listOf(rawComPtrToAddress(builder, value) ?: return null)))
            WinRTProjectionCallSiteReferenceAccess.UNKNOWN_REFERENCE,
            WinRTProjectionCallSiteReferenceAccess.INSPECTABLE_REFERENCE ->
                emitLeasedReferenceInput(builder, function, value, pluginContext, continuation)
            WinRTProjectionCallSiteReferenceAccess.MANAGED_INSPECTABLE -> null
            WinRTProjectionCallSiteReferenceAccess.PROJECTED_INTERFACE -> builder.irBlock(
                resultType = function.returnType,
            ) {
                val stableValue = irTemporary(
                    value,
                    nameHint = "projectedInput",
                    isMutable = false,
                    origin = IrDeclarationOrigin.IR_TEMPORARY_VARIABLE,
                )
                val typeHandleGetter = recipe.projectedTypeHandleSymbol ?: return null
                val typeHandleOwner = typeHandleGetter.owner.parent as? IrClass ?: return null
                val typeHandle = irTemporary(
                    builder.irCall(typeHandleGetter).apply {
                        arguments[0] = builder.irGetObject(typeHandleOwner.symbol)
                    },
                    nameHint = "projectedTypeHandle",
                    isMutable = false,
                    origin = IrDeclarationOrigin.IR_TEMPORARY_VARIABLE,
                )
                val marshalerClass = winRTProjectionMarshalerAbiGetter.owner.parent as? IrClass
                    ?: return null
                val isNullPointer = platformAbiIsNullPointer ?: return null
                val platformAbi = platformAbi ?: return null
                val nullPointer = platformAbiStaticProperty(builder, platformAbiNullPointerGetter)
                    ?: return null
                val callClass = resolver.classSymbol(FqName(MANAGED_CALL)) ?: return null
                val callAbi = callClass.propertyGetter("abi") ?: return null
                val callType = callClass.owner.defaultType
                val marshalerType = marshalerClass.defaultType
                val nullableMarshalerType = marshalerType.makeNullable()
                val address = irTemporary(
                    nullPointer,
                    nameHint = "projectedAbi",
                    isMutable = true,
                    origin = IrDeclarationOrigin.IR_TEMPORARY_VARIABLE,
                )
                val callLease = irTemporary(
                    builder.irNull(callType.makeNullable()),
                    nameHint = "managedProjectedCallLease",
                    isMutable = true,
                    origin = IrDeclarationOrigin.IR_TEMPORARY_VARIABLE,
                )
                val ownedMarshaler = irTemporary(
                    builder.irNull(nullableMarshalerType),
                    nameHint = "ownedProjectedMarshaler",
                    isMutable = true,
                    origin = IrDeclarationOrigin.IR_TEMPORARY_VARIABLE,
                )

                val hooks = nativeInputHelpers?.projected
                val leasedReference = irTemporary(
                    builder.irNull(if (hooks == null) reference.owner.defaultType.makeNullable() else pluginContext.irBuiltIns.anyNType),
                    nameHint = "leasedProjectedReference",
                    isMutable = true,
                )

                fun nonNullManagedValue(): IrExpression =
                    builder.irAs(builder.irGet(stableValue), stableValue.type.makeNotNull())

                fun nonNullMarshaler(variable: IrVariable): IrExpression =
                    builder.irAs(builder.irGet(variable), marshalerType)

                fun prepareNonNullInput(): IrExpression = builder.irBlock(
                    resultType = pluginContext.irBuiltIns.unitType,
                ) {
                    fun prepareManagedInput(): IrExpression = builder.irBlock(resultType = pluginContext.irBuiltIns.booleanType) {
                        +builder.irSet(callLease.symbol, resolver.topLevelCall(
                            builder, beginManagedProjectionCall, listOf(nonNullManagedValue(), builder.irGet(typeHandle)),
                        ))
                        +builder.irIfNull(
                            type = pluginContext.irBuiltIns.booleanType,
                            subject = builder.irGet(callLease),
                            thenPart = builder.irBlock(resultType = pluginContext.irBuiltIns.booleanType) {
                                +builder.irSet(address.symbol, resolver.topLevelCall(
                                    builder, tryBorrowManagedProjectionAbiCold ?: tryBorrowWinRTManagedProjectionAbi,
                                    listOf(nonNullManagedValue(), builder.irGet(typeHandle)),
                                ))
                                +builder.irCall(isNullPointer).apply {
                                    arguments[0] = builder.irGetObject(platformAbi)
                                    arguments[1] = builder.irGet(address)
                                }
                            },
                            elsePart = builder.irBlock(resultType = pluginContext.irBuiltIns.booleanType) {
                                +builder.irSet(address.symbol, resolver.memberCall(
                                    builder, callAbi, builder.irAs(builder.irGet(callLease), callType), emptyList(),
                                ))
                                +builder.irBoolean(false)
                            },
                        )
                    }

                    val native = if (directCallBackend.supportsNativeRecipeThunks) nativeProjectionInput else null
                    val needsReference = if (native != null) {
                        builder.irIfThenElse(
                            pluginContext.irBuiltIns.booleanType,
                            builder.irIs(builder.irGet(stableValue), native.owner.defaultType),
                            builder.irBoolean(true),
                            prepareManagedInput(),
                        )
                    } else {
                        prepareManagedInput()
                    }
                    +builder.irIfThen(pluginContext.irBuiltIns.unitType, needsReference, builder.irBlock {
                        if (hooks != null) {
                            +builder.irSet(leasedReference.symbol, resolver.topLevelCall(builder, hooks.begin,
                                listOf(nonNullManagedValue(), builder.irGet(typeHandle))))
                            +builder.irSet(address.symbol, resolver.topLevelCall(builder, hooks.pointer,
                                listOf(builder.irGet(leasedReference))))
                            return@irBlock
                        }
                        val source = irTemporary(
                            resolver.topLevelCall(builder, projectedInterfaceReference,
                                listOf(nonNullManagedValue(), builder.irGet(typeHandle))),
                            nameHint = "projectedSourceReference",
                        )
                        val marshaler = irTemporary(
                            resolver.topLevelCall(builder, prepareProjectedInterfaceCall,
                                listOf(nonNullManagedValue(), builder.irGet(typeHandle), builder.irGet(source))),
                            nameHint = "projectedMarshaler",
                        )
                        +builder.irIfNull(
                            type = pluginContext.irBuiltIns.unitType,
                            subject = builder.irGet(marshaler),
                            thenPart = builder.irBlock(resultType = pluginContext.irBuiltIns.unitType) {
                                +builder.irSet(leasedReference.symbol, builder.irGet(source))
                                val pointer = builder.irCall(comReferenceActivePointer).apply {
                                    arguments[0] = builder.irAs(builder.irGet(source), reference.owner.defaultType)
                                }
                                +builder.irSet(address.symbol, rawComPtrToAddress(builder, pointer)
                                    ?: abortCallSiteLowering())
                            },
                            elsePart = builder.irBlock(resultType = pluginContext.irBuiltIns.unitType) {
                                +builder.irSet(ownedMarshaler.symbol, builder.irGet(marshaler))
                                +builder.irSet(address.symbol, resolver.memberCall(builder,
                                    winRTProjectionMarshalerAbiGetter, nonNullMarshaler(marshaler), emptyList()))
                            },
                        )
                    })
                }

                val fused = borrowDefaultPointer?.takeIf { nativeInspectableInput != null }?.let {
                    irTemporary(resolver.topLevelCall(builder, it, listOf(builder.irGet(stableValue), builder.irGet(typeHandle))),
                        nameHint = "defaultLease")
                }
                val preparation = if (recipe.nullable) {
                    builder.irIfNull(
                        type = pluginContext.irBuiltIns.unitType,
                        subject = builder.irGet(stableValue),
                        thenPart = builder.irUnit(),
                        elsePart = prepareNonNullInput(),
                    )
                } else {
                    prepareNonNullInput()
                }
                val downstream = continuation(
                    PreparedInput(
                        abiValues = listOf(builder.irGet(address)),
                        keepAliveOwners = listOf(builder.irGet(stableValue)),
                    ),
                ) ?: abortCallSiteLowering()
                val cleanup = hooks?.let {
                    resolver.topLevelCall(builder, it.end, listOf(
                        builder.irGet(stableValue), builder.irGet(callLease), builder.irGet(leasedReference),
                    ))
                } ?: endProjectedInterfaceCallJvm?.let { release ->
                    resolver.topLevelCall(
                        builder, release,
                        listOf(builder.irGet(stableValue), builder.irGet(callLease),
                            builder.irGet(ownedMarshaler), builder.irGet(leasedReference)),
                    )
                } ?: builder.irIfNull(
                    type = pluginContext.irBuiltIns.unitType,
                    subject = builder.irGet(callLease),
                    thenPart = builder.irIfNull(
                        type = pluginContext.irBuiltIns.unitType,
                        subject = builder.irGet(ownedMarshaler),
                        thenPart = builder.irIfNull(
                            type = pluginContext.irBuiltIns.unitType,
                            subject = builder.irGet(leasedReference),
                            thenPart = builder.irUnit(),
                            elsePart = builder.irCall(comReferenceEndCall).apply {
                                arguments[0] = builder.irAs(builder.irGet(leasedReference), reference.owner.defaultType)
                            },
                        ),
                        elsePart = resolver.topLevelCall(
                            builder,
                            releaseWinRTProjectionCallMarshaler,
                            listOf(nonNullMarshaler(ownedMarshaler), builder.irGet(stableValue)),
                        ),
                    ),
                    elsePart = resolver.topLevelCall(
                        builder,
                        endManagedProjectionCall,
                        listOf(builder.irAs(builder.irGet(callLease), callType), nonNullManagedValue()),
                    ),
                )
                +builder.irTry(
                    type = function.returnType,
                    tryResult = builder.irBlock(resultType = function.returnType) {
                        +if (fused == null) preparation else builder.irIfNull(
                            pluginContext.irBuiltIns.unitType, builder.irGet(fused), preparation,
                            builder.irSet(address.symbol, resolver.topLevelCall(builder,
                                nativeInspectableInput!!.pointer, listOf(builder.irGet(fused)))),
                        )
                        +downstream
                    },
                    catches = emptyList(),
                    finallyExpression = if (fused == null) cleanup else builder.irIfNull(
                        pluginContext.irBuiltIns.unitType, builder.irGet(fused), cleanup,
                        resolver.topLevelCall(builder, nativeInspectableInput!!.end, listOf(builder.irGet(fused))),
                    ),
                )
            }
            WinRTProjectionCallSiteReferenceAccess.PROJECTED_OBJECT -> builder.irBlock(
                resultType = function.returnType,
            ) {
                val hooks = projectedObjectInput ?: return null
                val lease = irTemporary(resolver.topLevelCall(builder, hooks.begin, listOf(value)), nameHint = "objectLease")
                val pointer = resolver.topLevelCall(builder, hooks.pointer, listOf(builder.irGet(lease)))
                +builder.irTry(
                    type = function.returnType,
                    tryResult = continuation(PreparedInput(listOf(pointer))) ?: abortCallSiteLowering(),
                    catches = emptyList(),
                    finallyExpression = resolver.topLevelCall(builder, hooks.end, listOf(builder.irGet(lease))),
                )
            }
            else -> null
        }

    /** Hold a managed reference lease across the entire continuation, including failure. */
    private fun emitLeasedReferenceInput(
        builder: DeclarationIrBuilder,
        function: IrSimpleFunction,
        value: IrExpression,
        pluginContext: IrPluginContext,
        continuation: (PreparedInput) -> IrExpression?,
    ): IrExpression = builder.irBlock(resultType = function.returnType) {
        val stable = irTemporary(value, nameHint = "inputReference")
        val acquired = irTemporary(builder.irBoolean(false), nameHint = "referenceLeaseAcquired", isMutable = true)
        val address = irTemporary(
            platformAbiStaticProperty(builder, platformAbiNullPointerGetter) ?: abortCallSiteLowering(),
            nameHint = "referenceAddress", isMutable = true,
        )
        fun owner() = builder.irAs(builder.irGet(stable), value.type.makeNotNull())
        val prepare = builder.irBlock(resultType = pluginContext.irBuiltIns.unitType) {
            +builder.irCall(comReferenceBeginCall).apply { arguments[0] = owner() }
            +builder.irSet(acquired.symbol, builder.irBoolean(true))
            +builder.irSet(address.symbol, rawComPtrToAddress(builder,
                builder.irCall(comReferenceActivePointer).apply { arguments[0] = owner() },
            ) ?: abortCallSiteLowering())
        }
        val downstream = continuation(PreparedInput(listOf(builder.irGet(address)))) ?: abortCallSiteLowering()
        +builder.irTry(
            type = function.returnType,
            tryResult = builder.irBlock(resultType = function.returnType) {
                +if (value.type.isNullable()) builder.irIfNull(
                    type = pluginContext.irBuiltIns.unitType,
                    subject = builder.irGet(stable), thenPart = builder.irUnit(), elsePart = prepare,
                ) else prepare
                +downstream
            },
            catches = emptyList(),
            finallyExpression = builder.irIfThen(pluginContext.irBuiltIns.unitType, builder.irGet(acquired),
                builder.irCall(comReferenceEndCall).apply { arguments[0] = owner() },
            ),
        )
    }

    private fun rawComPtrToAddress(builder: DeclarationIrBuilder, value: IrExpression): IrExpression? {
        val asAddress = rawComPtrAsAddress ?: return null
        return builder.irCall(asAddress).apply {
            arguments[0] = value
        }
    }

    private fun normalizeCarrier(
        builder: DeclarationIrBuilder,
        carrier: WinRTProjectionCallSiteAbiCarrier,
        value: IrExpression,
    ): IrExpression? {
        if (carrier == WinRTProjectionCallSiteAbiCarrier.ADDRESS) {
            return when (value.type.classFqName) {
                WINRT_RAW_ADDRESS_FQ_NAME -> value
                WINRT_RAW_COM_PTR_FQ_NAME -> rawComPtrToAddress(builder, value)
                else -> null
            }
        }
        return primitiveSymbols.normalizeCarrier(builder, carrier, value)
    }

    private fun normalizeInboundCarrier(
        builder: DeclarationIrBuilder,
        carrier: WinRTProjectionCallSiteAbiCarrier,
        value: IrExpression,
    ): IrExpression? {
        if (carrier != WinRTProjectionCallSiteAbiCarrier.ADDRESS) {
            return primitiveSymbols.normalizeCarrier(builder, carrier, value)
        }
        if (value.type.classFqName == WINRT_RAW_ADDRESS_FQ_NAME) return value
        if (value.type.classFqName != KOTLIN_LONG_FQ_NAME) return null
        val rawAddress = resolver.classSymbol(WINRT_RAW_ADDRESS_FQ_NAME) ?: return null
        val constructor = rawAddress.singleValueConstructor() ?: return null
        val valueIndex = constructor.owner.parameters.indexOfFirst { parameter ->
            parameter.kind == IrParameterKind.Regular
        }
        if (valueIndex < 0) return null
        return builder.irCall(constructor).apply {
            arguments[valueIndex] = value
        }
    }

    internal fun zeroValue(builder: DeclarationIrBuilder, type: IrType): IrExpression? =
        when (type.classFqName) {
            WINRT_RAW_ADDRESS_FQ_NAME -> platformAbiStaticProperty(builder, platformAbiNullPointerGetter)
            WINRT_RAW_COM_PTR_FQ_NAME -> platformAbiStaticProperty(builder, platformAbiNullComPtrGetter)
            KOTLIN_BYTE_FQ_NAME -> builder.irByte(0)
            KOTLIN_SHORT_FQ_NAME -> builder.irCall(primitiveSymbols.intToShort).apply { arguments[0] = builder.irInt(0) }
            KOTLIN_INT_FQ_NAME -> builder.irInt(0)
            KOTLIN_LONG_FQ_NAME -> builder.irLong(0L)
            KOTLIN_FLOAT_FQ_NAME -> primitiveSymbols.zeroFloat(builder)
            KOTLIN_DOUBLE_FQ_NAME -> primitiveSymbols.zeroDouble(builder)
            else -> if (type.isNullable()) builder.irNull(type) else null
        }

    private fun platformAbiStaticProperty(
        builder: DeclarationIrBuilder,
        getter: IrSimpleFunctionSymbol?,
    ): IrExpression? = getter?.let { symbol ->
        builder.irCall(symbol).apply { arguments[0] = builder.irGetObject(requireNotNull(platformAbi)) }
    }

    companion object {
        fun create(
            pluginContext: IrPluginContext,
            moduleFragment: IrModuleFragment,
            backendFactory: () -> WinRTDirectCallBackend,
        ): WinRTCallSiteRecipeLowering? {
            val fromFile = moduleFragment.files.firstOrNull()
            val sourceClasses = mutableMapOf<FqName, IrClassSymbol>()
            val sourceFunctions = mutableMapOf<CallableId, MutableList<IrSimpleFunctionSymbol>>()
            moduleFragment.acceptChildrenVoid(
                object : IrVisitorVoid() {
                    override fun visitElement(element: IrElement) = element.acceptChildrenVoid(this)
                    override fun visitClass(declaration: IrClass) {
                        declaration.fqNameWhenAvailable?.let { sourceClasses[it] = declaration.symbol }
                        super.visitClass(declaration)
                    }
                    override fun visitSimpleFunction(declaration: IrSimpleFunction) {
                        if (declaration.parent is IrFile) {
                            declaration.fqNameWhenAvailable?.let { fqName ->
                                val callableId = CallableId(fqName.parent(), fqName.shortName())
                                sourceFunctions.getOrPut(callableId, ::mutableListOf) += declaration.symbol
                            }
                        }
                        super.visitSimpleFunction(declaration)
                    }
                },
            )
            val resolver = CallSiteSymbolResolver(
                pluginContext,
                fromFile,
                sourceClasses,
                sourceFunctions,
            )
            return WinRTCallSiteRecipeLowering(pluginContext, fromFile, resolver, backendFactory)
        }
    }
}

private fun <T> requiredCallSiteSymbol(name: String, value: T?): T? {
    if (value == null) abortCallSiteLowering("kotlin-winrt missing shared call-site symbol: $name")
    return value
}

private class CallSiteLoweringAborted(detail: String?) : RuntimeException(detail, null, false, false)

private fun abortCallSiteLowering(detail: String? = null): Nothing = throw CallSiteLoweringAborted(detail)

private class FoldedSlot(
    val slot: WinRTProjectionCallSiteSlot,
    val functionParameterIndex: Int?,
)

private data class LoweringState(
    val receiverPointer: () -> IrExpression,
    val directInputs: List<WinRTDirectCallInput> = emptyList(),
    val postCalls: List<() -> IrExpression?> = emptyList(),
    val keepAliveOwners: List<IrExpression> = emptyList(),
    val allocatedOutputs: List<PreparedStorage> = emptyList(),
) {
    // WinRTProjectionCallSiteDescriptor places the only projected result last.
    val result: PreparedStorage?
        get() = allocatedOutputs.lastOrNull()?.takeIf { it.slot.direction.isProjectedResult }
}

private open class PreparedStorage(
    val slot: WinRTProjectionCallSiteSlot,
    val storage: OutputStorage,
)

private class PreparedInput(
    val abiValues: List<IrExpression>,
    val directInputs: List<WinRTDirectCallInput> = emptyList(),
    val postCall: (() -> IrExpression?)? = null,
    val keepAliveOwners: List<IrExpression> = emptyList(),
)

private class PreparedOutput(
    slot: WinRTProjectionCallSiteSlot,
    val holder: IrExpression,
    val projectedType: IrType,
    storage: OutputStorage,
) : PreparedStorage(slot, storage)

private class OwnedOutputState(
    val output: PreparedStorage,
    // Set before consuming a reference or disposing aggregate storage, even if that operation throws.
    val claimed: IrVariable,
)

private class OutputStorage(
    val addresses: List<IrExpression>,
    val scalarFrames: List<IrVariable>,
    val structFrame: IrVariable?,
    val directScalarValue: (() -> IrExpression)? = null,
)

private fun standardDirectInputs(
    carriers: List<WinRTProjectionCallSiteAbiCarrier>,
    values: List<IrExpression>,
): List<WinRTDirectCallInput>? {
    if (carriers.size != values.size) return null
    return carriers.zip(values) { carrier, value ->
        WinRTDirectCallInput(
            carrier = carrier,
            kind = carrier.directInputKindForLowering,
            words = listOf(value),
        )
    }
}

private fun PreparedInput.directInputsFor(slot: WinRTProjectionCallSiteSlot): List<WinRTDirectCallInput>? {
    val carriers = slot.abiCarriers
    if (directInputs.isEmpty()) return standardDirectInputs(carriers, abiValues)
    // A pinned HSTRING carries two words but still represents one ABI argument.
    return directInputs.takeIf { abiValues.size == carriers.size && it.size == carriers.size }
}

private val WinRTProjectionCallSiteAbiCarrier.directInputKindForLowering: WinRTDirectCallInputKind
    get() = when (this) {
        WinRTProjectionCallSiteAbiCarrier.FLOAT32 -> WinRTDirectCallInputKind.FLOAT32
        WinRTProjectionCallSiteAbiCarrier.FLOAT64 -> WinRTDirectCallInputKind.FLOAT64
        else -> WinRTDirectCallInputKind.INTEGER_OR_ADDRESS
    }

private const val MAX_SCALAR_RESULT_ARGUMENT_WORD_COUNT = 6

private class PrimitiveCallSiteSymbols private constructor(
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
                ubyteConstructor = requiredCallSiteSymbol("UByte constructor", ubyte.singleValueConstructor()) ?: return null,
                ushortConstructor = requiredCallSiteSymbol("UShort constructor", ushort.singleValueConstructor()) ?: return null,
                uintConstructor = requiredCallSiteSymbol("UInt constructor", uint.singleValueConstructor()) ?: return null,
                ulongConstructor = requiredCallSiteSymbol("ULong constructor", ulong.singleValueConstructor()) ?: return null,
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

private class CallSiteSymbolResolver(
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
        require(symbol.owner.regularParameters().size == arguments.size) {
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
            val parameters = candidate.owner.regularParameters()
            candidate.owner.typeParameters.isEmpty() &&
                candidate.owner.parameters.none { it.kind == IrParameterKind.ExtensionReceiver || it.kind == IrParameterKind.Context } &&
                parameters.size == arguments.size && parameters.zip(arguments).all { (parameter, argument) ->
                argument.type.isSubtypeOf(parameter.type, typeSystem)
            }
        }
        val exact = applicable.filter { candidate ->
            candidate.owner.regularParameters().map { it.type } == arguments.map { it.type }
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
            val parameters = symbol.owner.regularParameters()
            symbol.owner.typeParameters.isEmpty() &&
                symbol.owner.parameters.none { it.kind == IrParameterKind.ExtensionReceiver || it.kind == IrParameterKind.Context } &&
                parameters.size == 1 &&
                (argumentType == null || argumentType.isSubtypeOf(parameters.single().type, typeSystem)) &&
                (returnType == null || symbol.owner.returnType == returnType)
        }
        val exact = candidates.filter { it.owner.regularParameters().single().type == argumentType }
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

internal fun List<IrSimpleFunctionSymbol>.uniqueImplementation(): IrSimpleFunctionSymbol? =
    singleOrNull() ?: singleOrNull { symbol -> symbol.owner.body != null }

private fun IrPluginContext.findCallSiteClass(classId: ClassId, fromFile: IrFile?): IrClassSymbol? =
    fromFile?.let { finderForSource(it).findClass(classId) } ?: finderForBuiltins().findClass(classId)

private fun IrFunction.regularParameters(): List<IrValueParameter> =
    parameters.filter { it.kind == IrParameterKind.Regular }

private fun IrClassSymbol.functionNamedWithRegularParameterCount(
    name: String,
    count: Int,
): IrSimpleFunctionSymbol? = owner.declarations.filterIsInstance<IrSimpleFunction>()
    .singleOrNull { it.name.asString() == name && it.regularParameters().size == count }
    ?.symbol

private fun IrClassSymbol.functionNamedWithRegularParameterTypes(
    name: String,
    types: List<FqName>,
): IrSimpleFunctionSymbol? = owner.declarations.filterIsInstance<IrSimpleFunction>()
    .singleOrNull { function ->
        function.name.asString() == name &&
            function.regularParameters().map { parameter -> parameter.type.classFqName } == types
    }
    ?.symbol

private fun IrClassSymbol.propertyGetter(name: String): IrSimpleFunctionSymbol? =
    owner.declarations.filterIsInstance<IrProperty>().singleOrNull { it.name.asString() == name }?.getter?.symbol

private fun IrClassSymbol.propertySetter(name: String): IrSimpleFunctionSymbol? =
    owner.declarations.filterIsInstance<IrProperty>().singleOrNull { it.name.asString() == name }?.setter?.symbol

private fun IrClassSymbol.singleValueConstructor(): IrConstructorSymbol? =
    owner.declarations.filterIsInstance<IrConstructor>().singleOrNull { it.regularParameters().size == 1 }?.symbol

private fun IrClassSymbol.rawComPtrConstructor(): IrConstructorSymbol? =
    owner.declarations.filterIsInstance<IrConstructor>().singleOrNull { constructor ->
        val parameters = constructor.regularParameters()
        parameters.firstOrNull()?.type?.classFqName == WINRT_RAW_COM_PTR_FQ_NAME &&
            parameters.drop(1).all { parameter -> parameter.defaultValue != null }
    }?.symbol

internal class NativeInputHelpers<S>(
    val release: S?, val live: S?, val borrow: S?, val invokeInspectableI32: S?,
    val checkedReference: S?, val projected: ProjectedInputHelpers<S>?,
)
internal class ProjectedInputHelpers<S>(val begin: S, val pointer: S, val end: S)

// Resolve the resource protocol atomically. Never mix two runtime versions' cleanup rules.
internal fun <S : Any> resolveNativeInputHelpers(resolve: (String, List<String>, String) -> S?): NativeInputHelpers<S> {
    val address = WINRT_RAW_ADDRESS_FQ_NAME.asString()
    val release = resolve("winRTReleaseRawPointer", listOf(address), "kotlin.Unit")
    fun projected(): ProjectedInputHelpers<S>? {
        val begin = resolve("beginProjectedReferenceNative",
            listOf("kotlin.Any", "io.github.composefluent.winrt.runtime.WinRTTypeHandle"), "kotlin.Any") ?: return null
        val pointer = resolve("projectedReferencePointerNative", listOf("kotlin.Any?"), address) ?: return null
        val end = resolve("endProjectedInterfaceCallNative",
            listOf("kotlin.Any?", "$MANAGED_CALL?", "kotlin.Any?"), "kotlin.Unit") ?: return null
        return ProjectedInputHelpers(begin, pointer, end)
    }
    val borrow = resolve("borrowManagedInspectableNative", listOf("kotlin.Any?"), address)
    val live = resolve("isLiveRuntimeClassRcwCandidateNative", listOf("$WINRT_OBJECT_BASE_RECEIVER<*>"), "kotlin.Boolean")
    val invoke = resolve("winRTNativeInvokeInspectableI32",
        listOf(WINRT_COM_OBJECT_REFERENCE_FQ_NAME.asString(), "kotlin.Int", "kotlin.Any?", "kotlin.Int"), "kotlin.Unit")
    val checkedReference = resolve("winRTCheckedReferenceResultNoArgs",
        listOf(WINRT_RAW_COM_PTR_FQ_NAME.asString(), "kotlin.Int"), "kotlinx.cinterop.Vector128")
    return NativeInputHelpers(release, live, borrow, invoke, checkedReference, projected())
}

private val WINRT_RUNTIME_PACKAGE_FQ_NAME = FqName("io.github.composefluent.winrt.runtime")
private val WINRT_COM_OBJECT_REFERENCE_FQ_NAME = FqName("io.github.composefluent.winrt.runtime.ComObjectReference")
private val WINRT_NATIVE_SCALAR_SCRATCH_FRAME_FQ_NAME = FqName("io.github.composefluent.winrt.runtime.NativeScalarScratchFrame")
private val WINRT_NATIVE_STRUCT_SCRATCH_FRAME_FQ_NAME = FqName("io.github.composefluent.winrt.runtime.NativeStructScratchFrame")
private val WINRT_NATIVE_HSTRING_REFERENCE_FRAME_FQ_NAME = FqName("io.github.composefluent.winrt.runtime.NativeHStringReferenceFrame")
private val WINRT_NATIVE_STRING_MARSHALLER_FQ_NAME = FqName("io.github.composefluent.winrt.runtime.NativeStringMarshaller")
private val WINRT_PLATFORM_ABI_FQ_NAME = FqName("io.github.composefluent.winrt.runtime.PlatformAbi")
private val WINRT_PLATFORM_API_FQ_NAME = FqName("io.github.composefluent.winrt.runtime.WinRTPlatformApi")
private const val MANAGED_CALL = "io.github.composefluent.winrt.runtime.ManagedProjectionCall"
private val WINRT_PROJECTION_MARSHALER_FQ_NAME = FqName("io.github.composefluent.winrt.runtime.WinRTProjectionMarshaler")
private val WINRT_IUNKNOWN_REFERENCE_FQ_NAME = FqName("io.github.composefluent.winrt.runtime.IUnknownReference")
private val WINRT_INSPECTABLE_REFERENCE_FQ_NAME = FqName("io.github.composefluent.winrt.runtime.InspectableReference")
private val WINRT_REFERENCE_MARSHALING_TYPE_FQ_NAME = FqName("io.github.composefluent.winrt.runtime.WinRTObjectReferenceMarshalingType")
private val WINRT_RAW_ADDRESS_FQ_NAME = FqName("io.github.composefluent.winrt.runtime.RawAddress")
private val WINRT_RAW_COM_PTR_FQ_NAME = FqName("io.github.composefluent.winrt.runtime.RawComPtr")
private val WINRT_GUID_FQ_NAME = FqName("io.github.composefluent.winrt.runtime.Guid")
private val WINRT_OUT_FQ_NAME = FqName("io.github.composefluent.winrt.runtime.WinRTOut")
private val WINRT_HRESULT_FQ_NAME = FqName("io.github.composefluent.winrt.runtime.HResult")
private val WINRT_ABI_ARRAY_FQ_NAME = FqName("io.github.composefluent.winrt.runtime.WinRTAbiArray")
private val KOTLIN_BYTE_FQ_NAME = FqName("kotlin.Byte")
private val KOTLIN_ARRAY_FQ_NAME = FqName("kotlin.Array")
private val KOTLIN_UBYTE_FQ_NAME = FqName("kotlin.UByte")
private val KOTLIN_SHORT_FQ_NAME = FqName("kotlin.Short")
private val KOTLIN_USHORT_FQ_NAME = FqName("kotlin.UShort")
private val KOTLIN_INT_FQ_NAME = FqName("kotlin.Int")
private val KOTLIN_UINT_FQ_NAME = FqName("kotlin.UInt")
private val KOTLIN_LONG_FQ_NAME = FqName("kotlin.Long")
private val KOTLIN_ULONG_FQ_NAME = FqName("kotlin.ULong")
private val KOTLIN_FLOAT_FQ_NAME = FqName("kotlin.Float")
private val KOTLIN_DOUBLE_FQ_NAME = FqName("kotlin.Double")
private val KOTLIN_CHAR_FQ_NAME = FqName("kotlin.Char")

private val DIRECT_INBOUND_LOWERING_RECIPE_KINDS = setOf(
    WinRTProjectionCallSiteRecipeKind.VALUE,
    WinRTProjectionCallSiteRecipeKind.ENUM,
    WinRTProjectionCallSiteRecipeKind.PROJECTION,
)

// A missing runtime symbol leaves the original leased codec or scratch recipe in place.
internal inline fun <T> resolveNativeOwnedGetter(
    kind: WinRTProjectionCallSiteRecipeKind, result: String, codecType: String?, resolve: (String) -> T?,
): T? = when {
    kind == WinRTProjectionCallSiteRecipeKind.HSTRING && result == "kotlin.String" ->
        resolve("winRTNativeReadOwnedString")
    kind == WinRTProjectionCallSiteRecipeKind.STRUCT && result == "kotlin.reflect.KClass<*>?" &&
        (codecType == "Windows.UI.Xaml.Interop.TypeName" || codecType == "Microsoft.UI.Xaml.Interop.TypeName") ->
        resolve("winRTNativeReadOwnedTypeName")
    else -> null
}

internal fun <T> resolveInvokeInspectable(
    prefix: String, receiver: String, resolve: (String, List<String>, String) -> T?,
): T? = resolve(prefix + "InvokeInspectable", listOf(receiver, "kotlin.Int", "kotlin.Any?"), "kotlin.Unit")
