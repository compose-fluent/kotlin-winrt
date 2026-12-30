@file:OptIn(org.jetbrains.kotlin.ir.symbols.UnsafeDuringIrConstructionAPI::class)

package io.github.composefluent.winrt.compiler.callsites.lowering

import io.github.composefluent.winrt.compiler.callsites.lowering.RecipeSymbolNames.KOTLIN_DOUBLE_FQ_NAME
import io.github.composefluent.winrt.compiler.callsites.lowering.RecipeSymbolNames.KOTLIN_FLOAT_FQ_NAME
import io.github.composefluent.winrt.compiler.callsites.lowering.RecipeSymbolNames.KOTLIN_LONG_FQ_NAME
import io.github.composefluent.winrt.compiler.callsites.lowering.RecipeSymbolNames.KOTLIN_INT_FQ_NAME
import io.github.composefluent.winrt.compiler.callsites.lowering.RecipeSymbolNames.KOTLIN_SHORT_FQ_NAME
import io.github.composefluent.winrt.compiler.callsites.lowering.RecipeSymbolNames.KOTLIN_BYTE_FQ_NAME
import io.github.composefluent.winrt.compiler.callsites.lowering.RecipeSymbolNames.WINRT_ABI_ARRAY_FQ_NAME
import io.github.composefluent.winrt.compiler.callsites.lowering.RecipeSymbolNames.WINRT_HRESULT_FQ_NAME
import io.github.composefluent.winrt.compiler.callsites.lowering.RecipeSymbolNames.WINRT_GUID_FQ_NAME
import io.github.composefluent.winrt.compiler.callsites.lowering.RecipeSymbolNames.WINRT_RAW_COM_PTR_FQ_NAME
import io.github.composefluent.winrt.compiler.callsites.lowering.RecipeSymbolNames.WINRT_RAW_ADDRESS_FQ_NAME
import io.github.composefluent.winrt.compiler.callsites.lowering.RecipeSymbolNames.WINRT_REFERENCE_MARSHALING_TYPE_FQ_NAME
import io.github.composefluent.winrt.compiler.callsites.lowering.RecipeSymbolNames.WINRT_INSPECTABLE_REFERENCE_FQ_NAME
import io.github.composefluent.winrt.compiler.callsites.lowering.RecipeSymbolNames.WINRT_IUNKNOWN_REFERENCE_FQ_NAME
import io.github.composefluent.winrt.compiler.callsites.lowering.RecipeSymbolNames.WINRT_PROJECTION_MARSHALER_FQ_NAME
import io.github.composefluent.winrt.compiler.callsites.lowering.RecipeSymbolNames.MANAGED_CALL
import io.github.composefluent.winrt.compiler.callsites.lowering.RecipeSymbolNames.WINRT_PLATFORM_API_FQ_NAME
import io.github.composefluent.winrt.compiler.callsites.lowering.RecipeSymbolNames.WINRT_PLATFORM_ABI_FQ_NAME
import io.github.composefluent.winrt.compiler.callsites.lowering.RecipeSymbolNames.WINRT_NATIVE_STRING_MARSHALLER_FQ_NAME
import io.github.composefluent.winrt.compiler.callsites.lowering.RecipeSymbolNames.WINRT_NATIVE_HSTRING_REFERENCE_FRAME_FQ_NAME
import io.github.composefluent.winrt.compiler.callsites.lowering.RecipeSymbolNames.WINRT_NATIVE_STRUCT_SCRATCH_FRAME_FQ_NAME
import io.github.composefluent.winrt.compiler.callsites.lowering.RecipeSymbolNames.WINRT_NATIVE_SCALAR_SCRATCH_FRAME_FQ_NAME
import io.github.composefluent.winrt.compiler.callsites.lowering.RecipeSymbolNames.WINRT_COM_OBJECT_REFERENCE_FQ_NAME
import io.github.composefluent.winrt.compiler.callsites.lowering.RecipeSymbolNames.WINRT_RUNTIME_PACKAGE_FQ_NAME
import org.jetbrains.kotlin.backend.common.extensions.IrPluginContext
import org.jetbrains.kotlin.backend.common.lower.DeclarationIrBuilder
import org.jetbrains.kotlin.ir.IrElement
import org.jetbrains.kotlin.ir.builders.irBlock
import org.jetbrains.kotlin.ir.builders.irBlockBody
import org.jetbrains.kotlin.ir.builders.irByte
import org.jetbrains.kotlin.ir.builders.irCall
import org.jetbrains.kotlin.ir.builders.irGet
import org.jetbrains.kotlin.ir.builders.irGetObject
import org.jetbrains.kotlin.ir.builders.irInt
import org.jetbrains.kotlin.ir.builders.irLong
import org.jetbrains.kotlin.ir.builders.irNull
import org.jetbrains.kotlin.ir.builders.irReturn
import org.jetbrains.kotlin.ir.builders.irString
import org.jetbrains.kotlin.ir.builders.irTemporary
import org.jetbrains.kotlin.ir.builders.irTry
import org.jetbrains.kotlin.ir.declarations.IrClass
import org.jetbrains.kotlin.ir.declarations.IrFile
import org.jetbrains.kotlin.ir.declarations.IrModuleFragment
import org.jetbrains.kotlin.ir.declarations.IrParameterKind
import org.jetbrains.kotlin.ir.declarations.IrSimpleFunction
import org.jetbrains.kotlin.ir.declarations.IrVariable
import org.jetbrains.kotlin.ir.expressions.IrExpression
import org.jetbrains.kotlin.ir.symbols.IrClassSymbol
import org.jetbrains.kotlin.ir.symbols.IrConstructorSymbol
import org.jetbrains.kotlin.ir.symbols.IrSimpleFunctionSymbol
import org.jetbrains.kotlin.ir.types.IrType
import org.jetbrains.kotlin.ir.types.classFqName
import org.jetbrains.kotlin.ir.util.fqNameWhenAvailable
import org.jetbrains.kotlin.ir.util.isNullable
import org.jetbrains.kotlin.ir.visitors.IrVisitorVoid
import org.jetbrains.kotlin.ir.visitors.acceptChildrenVoid
import org.jetbrains.kotlin.name.CallableId
import org.jetbrains.kotlin.name.FqName

/** Lowers every declaration placement through one ordered recipe fold. */
internal class WinRTCallSiteRecipeLowering private constructor(
    internal val pluginContext: IrPluginContext,
    internal val fromFile: IrFile?,
    internal val resolver: CallSiteSymbolResolver,
    private val backendFactory: () -> WinRTDirectCallBackend,
) {
    internal val reference by lazy {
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

    internal val winRTPlatformApi by lazy {
        requiredCallSiteSymbol(
            "WinRTPlatformApi",
            resolver.classSymbol(WINRT_PLATFORM_API_FQ_NAME),
        ) ?: abortCallSiteLowering()
    }

    internal val hResult by lazy {
        requiredCallSiteSymbol("HResult", resolver.classSymbol(WINRT_HRESULT_FQ_NAME)) ?: abortCallSiteLowering()
    }

    internal val structFrame by lazy {
        resolver.classSymbol(WINRT_NATIVE_STRUCT_SCRATCH_FRAME_FQ_NAME)
    }

    internal val platformAbi by lazy {
        resolver.classSymbol(WINRT_PLATFORM_ABI_FQ_NAME)
    }

    private val winRTProjectionMarshalerClass by lazy {
        requiredCallSiteSymbol(
            "WinRTProjectionMarshaler",
            resolver.classSymbol(WINRT_PROJECTION_MARSHALER_FQ_NAME),
        ) ?: abortCallSiteLowering()
    }

    internal val directCallBackend: WinRTDirectCallBackend by lazy {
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

    internal val comReferenceBeginCall by lazy { referenceCall("beginCall", "beginComCall", "kotlin.Unit") }
    internal val comReferenceEndCall by lazy { referenceCall("endCall", "endComCallJvm", "kotlin.Unit") }
    internal val comReferenceActivePointer by lazy {
        referenceCall("pointerForActiveCall", "pointerForActiveComCall", WINRT_RAW_COM_PTR_FQ_NAME.asString())
    }

    internal class ReceiverStateSymbols(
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
    internal val embeddedDelegateState: ReceiverStateSymbols? by lazy {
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

    internal val acquireScalarScratchFrame: IrSimpleFunctionSymbol by lazy {
        requiredCallSiteSymbol(
            "acquireNativeScalarScratchFrame",
            resolver.topLevelFunction(WINRT_RUNTIME_PACKAGE_FQ_NAME, "acquireNativeScalarScratchFrame", listOf("kotlin.Boolean"), "io.github.composefluent.winrt.runtime.NativeScalarScratchFrame"),
        ) ?: abortCallSiteLowering()
    }

    internal val scalarScratchFramePointerGetter: IrSimpleFunctionSymbol by lazy {
        requiredCallSiteSymbol(
            "NativeScalarScratchFrame.pointer",
            scalarFrame.propertyGetter("pointer"),
        ) ?: abortCallSiteLowering()
    }

    internal val scalarScratchFrameConsumeOwnedHString: IrSimpleFunctionSymbol by lazy {
        requiredCallSiteSymbol(
            "NativeScalarScratchFrame.consumeOwnedHString",
            resolver.function(WINRT_NATIVE_SCALAR_SCRATCH_FRAME_FQ_NAME, "consumeOwnedHString", listOf(), "kotlin.String"),
        ) ?: abortCallSiteLowering()
    }

    // Successful accesses only index a fixed-size table. Missing optional symbols are
    // recorded by CallSiteSymbolResolver, like other unavailable runtime entry points.
    internal val scalarReads = carrierTable()
    internal val structReads = carrierTable()
    internal val platformReads = carrierTable()
    internal val platformWrites = carrierTable()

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

    internal inline fun Array<IrSimpleFunctionSymbol?>.resolve(
        carrier: WinRTProjectionCallSiteAbiCarrier,
        find: (suffix: String, type: String) -> IrSimpleFunctionSymbol?,
    ): IrSimpleFunctionSymbol? {
        this[carrier.ordinal]?.let { return it }
        return find(carrier.accessorSuffix, carrier.kotlinCarrierFqName.asString())?.also { this[carrier.ordinal] = it }
    }

    internal val scalarScratchFrameClose: IrSimpleFunctionSymbol by lazy {
        requiredCallSiteSymbol(
            "NativeScalarScratchFrame.close",
            resolver.function(WINRT_NATIVE_SCALAR_SCRATCH_FRAME_FQ_NAME, "close", listOf(), "kotlin.Unit"),
        ) ?: abortCallSiteLowering()
    }

    internal val acquireHStringReferenceFrame: IrSimpleFunctionSymbol by lazy {
        requiredCallSiteSymbol(
            "acquireInitializedNativeHStringReferenceFrame",
            resolver.topLevelFunction(WINRT_RUNTIME_PACKAGE_FQ_NAME, "acquireInitializedNativeHStringReferenceFrame", listOf("kotlin.String"), "io.github.composefluent.winrt.runtime.NativeHStringReferenceFrame"),
        ) ?: abortCallSiteLowering()
    }

    internal val hStringReferenceFrameHandleGetter: IrSimpleFunctionSymbol by lazy {
        requiredCallSiteSymbol(
            "NativeHStringReferenceFrame.handle",
            hStringFrame.propertyGetter("handle"),
        ) ?: abortCallSiteLowering()
    }

    internal val hStringReferenceFrameClose: IrSimpleFunctionSymbol by lazy {
        requiredCallSiteSymbol(
            "NativeHStringReferenceFrame.close",
            resolver.function(WINRT_NATIVE_HSTRING_REFERENCE_FRAME_FQ_NAME, "close", listOf(), "kotlin.Unit"),
        ) ?: abortCallSiteLowering()
    }

    internal enum class NativeHStringInput { ReferenceFrame, Recipe, SingleSpan }

    internal val winRTPinStringSpan: IrSimpleFunctionSymbol by lazy {
        // Older runtimes accept long inputs only when the compiler supplies the terminator.
        resolver.topLevelFunction(
            WINRT_RUNTIME_PACKAGE_FQ_NAME, "winRTPinStringSpan", listOf("kotlin.String", "kotlin.Int"), "kotlin.String",
        ) ?: winRTPinRecipeString
    }

    internal val winRTPinRecipeString: IrSimpleFunctionSymbol by lazy {
        requiredCallSiteSymbol(
            "winRTPinRecipeString",
            resolver.topLevelFunction(WINRT_RUNTIME_PACKAGE_FQ_NAME, "winRTPinRecipeString", listOf("kotlin.String", "kotlin.Int"), "kotlin.String"),
        ) ?: abortCallSiteLowering()
    }

    internal val winRTStringAddress: IrSimpleFunctionSymbol by lazy {
        requiredCallSiteSymbol(
            "winRTStringAddress",
            resolver.topLevelFunction(WINRT_RUNTIME_PACKAGE_FQ_NAME, "winRTStringAddress", listOf("kotlin.String", "kotlin.Int"), "io.github.composefluent.winrt.runtime.RawAddress"),
        ) ?: abortCallSiteLowering()
    }

    internal val winRTStringLength: IrSimpleFunctionSymbol by lazy {
        requiredCallSiteSymbol(
            "winRTStringLength",
            resolver.topLevelFunction(WINRT_RUNTIME_PACKAGE_FQ_NAME, "winRTStringLength", listOf("kotlin.String"), "kotlin.Int"),
        ) ?: abortCallSiteLowering()
    }

    internal val acquireStructScratchFrame: IrSimpleFunctionSymbol? by lazy {
        resolver.topLevelFunction(WINRT_RUNTIME_PACKAGE_FQ_NAME, "acquireNativeStructScratchFrame", listOf("kotlin.Long", "kotlin.Long", "kotlin.Boolean"), "io.github.composefluent.winrt.runtime.NativeStructScratchFrame")
    }

    internal val structScratchFramePointerGetter: IrSimpleFunctionSymbol? by lazy {
        structFrame?.propertyGetter("pointer")
    }

    internal val structScratchFrameClose: IrSimpleFunctionSymbol? by lazy {
        structFrame?.let {
            resolver.function(WINRT_NATIVE_STRUCT_SCRATCH_FRAME_FQ_NAME, "close", listOf(), "kotlin.Unit")
    }
    }

    internal val platformAbiNullPointerGetter: IrSimpleFunctionSymbol? by lazy {
        platformAbi?.propertyGetter("nullPointer")
    }

    private val platformAbiNullComPtrGetter: IrSimpleFunctionSymbol? by lazy {
        platformAbi?.propertyGetter("nullComPtr")
    }

    private val rawComPtrAsAddress: IrSimpleFunctionSymbol? by lazy {
        resolver.function(WINRT_RAW_COM_PTR_FQ_NAME, "asRawAddress", emptyList(), "io.github.composefluent.winrt.runtime.RawAddress")
    }

    internal val rawAddressAsComPtr: IrSimpleFunctionSymbol? by lazy {
        resolver.function(WINRT_RAW_ADDRESS_FQ_NAME, "asRawComPtr", emptyList(), "io.github.composefluent.winrt.runtime.RawComPtr")
    }

    internal val platformAbiReadGuid: IrSimpleFunctionSymbol? by lazy {
        platformAbi?.let { resolver.function(WINRT_PLATFORM_ABI_FQ_NAME, "readGuid", listOf("io.github.composefluent.winrt.runtime.RawAddress"), "io.github.composefluent.winrt.runtime.Guid") }
    }

    internal val platformAbiSlice: IrSimpleFunctionSymbol? by lazy {
        platformAbi?.let { resolver.function(WINRT_PLATFORM_ABI_FQ_NAME, "slice", listOf("io.github.composefluent.winrt.runtime.RawAddress", "kotlin.Long", "kotlin.Long"), "io.github.composefluent.winrt.runtime.RawAddress") }
    }

    internal val platformAbiWriteGuid: IrSimpleFunctionSymbol? by lazy {
        platformAbi?.let { resolver.function(WINRT_PLATFORM_ABI_FQ_NAME, "writeGuid", listOf("io.github.composefluent.winrt.runtime.RawAddress", "io.github.composefluent.winrt.runtime.Guid"), "kotlin.Unit") }
    }

    internal val platformAbiIsNullPointer: IrSimpleFunctionSymbol? by lazy {
        platformAbi?.functionNamedWithRegularParameterTypes(
            "isNull",
            listOf(WINRT_RAW_ADDRESS_FQ_NAME),
        )
    }

    internal val beginManagedProjectionCall: IrSimpleFunctionSymbol by lazy {
        requiredCallSiteSymbol(
            "beginManagedProjectionCall",
            resolver.topLevelFunction(WINRT_RUNTIME_PACKAGE_FQ_NAME, "beginManagedProjectionCall",
                listOf("kotlin.Any", "io.github.composefluent.winrt.runtime.WinRTTypeHandle"), "$MANAGED_CALL?"),
        ) ?: abortCallSiteLowering()
    }

    internal val endManagedProjectionCall: IrSimpleFunctionSymbol by lazy {
        requiredCallSiteSymbol(
            "endManagedProjectionCall",
            resolver.topLevelFunction(WINRT_RUNTIME_PACKAGE_FQ_NAME, "endManagedProjectionCall",
                listOf(MANAGED_CALL, "kotlin.Any"), "kotlin.Unit"),
        ) ?: abortCallSiteLowering()
    }

    internal val tryBorrowManagedProjectionAbiCold by lazy {
        resolver.topLevelFunction(
            WINRT_RUNTIME_PACKAGE_FQ_NAME, "tryBorrowManagedProjectionAbiCold",
            listOf("kotlin.Any", "io.github.composefluent.winrt.runtime.WinRTTypeHandle"),
            "io.github.composefluent.winrt.runtime.RawAddress",
        )
    }

    internal val tryBorrowWinRTManagedProjectionAbi: IrSimpleFunctionSymbol by lazy {
        requiredCallSiteSymbol(
            "tryBorrowWinRTManagedProjectionAbi",
            resolver.topLevelFunction(WINRT_RUNTIME_PACKAGE_FQ_NAME, "tryBorrowWinRTManagedProjectionAbi", listOf("kotlin.Any?", "io.github.composefluent.winrt.runtime.WinRTTypeHandle"), "io.github.composefluent.winrt.runtime.RawAddress"),
        ) ?: abortCallSiteLowering()
    }

    internal val tryBorrowWinRTManagedInspectableAbi: IrSimpleFunctionSymbol by lazy {
        requiredCallSiteSymbol(
            "tryBorrowWinRTManagedInspectableAbi",
            resolver.topLevelFunction(WINRT_RUNTIME_PACKAGE_FQ_NAME, "tryBorrowWinRTManagedInspectableAbi", listOf("kotlin.Any?"), "io.github.composefluent.winrt.runtime.RawAddress"),
        ) ?: abortCallSiteLowering()
    }

    internal val borrowDefaultPointer by lazy {
        resolver.topLevelFunction(WINRT_RUNTIME_PACKAGE_FQ_NAME, "borrowDefaultPointerForMarshaling",
            listOf("kotlin.Any?", "io.github.composefluent.winrt.runtime.WinRTTypeHandle?"), "kotlin.Any?")
    }

    internal val projectedObjectInput: ReceiverStateSymbols? by lazy {
        val reference = "kotlin.Any?"
        val begin = resolver.topLevelFunction(WINRT_RUNTIME_PACKAGE_FQ_NAME,
            "beginProjectedObjectInput", listOf("kotlin.Any?"), reference) ?: return@lazy null
        val pointer = resolver.topLevelFunction(WINRT_RUNTIME_PACKAGE_FQ_NAME,
            "projectedObjectInputPointer", listOf(reference), WINRT_RAW_ADDRESS_FQ_NAME.asString()) ?: return@lazy null
        val end = resolver.topLevelFunction(WINRT_RUNTIME_PACKAGE_FQ_NAME,
            "endProjectedObjectInput", listOf(reference), "kotlin.Unit") ?: return@lazy null
        ReceiverStateSymbols(begin, pointer, end)
    }

    internal val nativeInspectableInput: ReceiverStateSymbols? by lazy {
        val reference = "kotlin.Any?"
        val begin = resolver.topLevelFunction(WINRT_RUNTIME_PACKAGE_FQ_NAME,
            "tryBeginInspectableInput", listOf("kotlin.Any?"), reference) ?: return@lazy null
        val pointer = resolver.topLevelFunction(WINRT_RUNTIME_PACKAGE_FQ_NAME,
            "inspectableInputPointer", listOf(reference), WINRT_RAW_ADDRESS_FQ_NAME.asString()) ?: return@lazy null
        val end = resolver.topLevelFunction(WINRT_RUNTIME_PACKAGE_FQ_NAME,
            "endInspectableInput", listOf(reference), "kotlin.Unit") ?: return@lazy null
        ReceiverStateSymbols(begin, pointer, end)
    }

    internal val nativeProjectionInput by lazy {
        resolver.classSymbol(FqName("io.github.composefluent.winrt.runtime.WinRTNativeProjectionInput"))
    }

    internal val projectedInterfaceReference: IrSimpleFunctionSymbol by lazy {
        requiredCallSiteSymbol(
            "projectedInterfaceReference",
            resolver.topLevelFunction(WINRT_RUNTIME_PACKAGE_FQ_NAME, "projectedInterfaceReference", listOf("kotlin.Any", "io.github.composefluent.winrt.runtime.WinRTTypeHandle"), "io.github.composefluent.winrt.runtime.ComObjectReference?"),
        ) ?: abortCallSiteLowering()
    }

    internal val prepareProjectedInterfaceCall: IrSimpleFunctionSymbol by lazy {
        requiredCallSiteSymbol(
            "prepareProjectedInterfaceCall",
            resolver.topLevelFunction(WINRT_RUNTIME_PACKAGE_FQ_NAME, "prepareProjectedInterfaceCall", listOf("kotlin.Any", "io.github.composefluent.winrt.runtime.WinRTTypeHandle", "io.github.composefluent.winrt.runtime.ComObjectReference?"), "io.github.composefluent.winrt.runtime.WinRTProjectionMarshaler?"),
        ) ?: abortCallSiteLowering()
    }

    internal val winRTProjectionMarshalerAbiGetter: IrSimpleFunctionSymbol by lazy {
        requiredCallSiteSymbol(
            "WinRTProjectionMarshaler.abi",
            winRTProjectionMarshalerClass.propertyGetter("abi"),
        ) ?: abortCallSiteLowering()
    }

    internal val nativeInputHelpers by lazy {
        if (!directCallBackend.supportsNativeRecipeThunks) null else resolveNativeInputHelpers { name, args, result ->
            resolver.topLevelFunction(WINRT_RUNTIME_PACKAGE_FQ_NAME, name, args, result)
        }
    }

    // Older runtimes still use the expanded cleanup below.
    internal val endProjectedInterfaceCallJvm: IrSimpleFunctionSymbol? by lazy {
        if (directCallBackend.supportsNativeRecipeThunks) return@lazy null
        val marshaler = "$WINRT_PROJECTION_MARSHALER_FQ_NAME?"
        resolver.topLevelFunction(
            WINRT_RUNTIME_PACKAGE_FQ_NAME, "endProjectedInterfaceCallJvm",
            listOf("kotlin.Any?", "$MANAGED_CALL?", marshaler, "$WINRT_COM_OBJECT_REFERENCE_FQ_NAME?"),
            "kotlin.Unit",
        )
    }

    internal val releaseWinRTProjectionCallMarshaler: IrSimpleFunctionSymbol by lazy {
        requiredCallSiteSymbol(
            "releaseWinRTProjectionCallMarshaler",
            resolver.topLevelFunction(WINRT_RUNTIME_PACKAGE_FQ_NAME, "releaseWinRTProjectionCallMarshaler", listOf("io.github.composefluent.winrt.runtime.WinRTProjectionMarshaler", "kotlin.Any?"), "kotlin.Unit"),
        ) ?: abortCallSiteLowering()
    }

    internal val winRTKeepAlive: IrSimpleFunctionSymbol by lazy {
        requiredCallSiteSymbol(
            "winRTKeepAlive",
            resolver.topLevelFunction(WINRT_RUNTIME_PACKAGE_FQ_NAME, "winRTKeepAlive", listOf("kotlin.Any?"), "kotlin.Unit"),
        ) ?: abortCallSiteLowering()
    }

    internal val winRTAbiArrayAllocateInput: IrSimpleFunctionSymbol by lazy {
        requiredCallSiteSymbol(
            "WinRTAbiArray.allocateInput",
            resolver.function(requireNotNull(winRTAbiArrayCompanion.owner.fqNameWhenAvailable), "allocateInput", listOf("kotlin.Int", "kotlin.Int", "kotlin.Int"), "io.github.composefluent.winrt.runtime.WinRTAbiArray"),
        ) ?: abortCallSiteLowering()
    }

    internal val winRTAbiArrayDataGetter: IrSimpleFunctionSymbol by lazy {
        requiredCallSiteSymbol(
            "WinRTAbiArray.data",
            winRTAbiArray.propertyGetter("data"),
        ) ?: abortCallSiteLowering()
    }

    internal val winRTAbiArrayClose: IrSimpleFunctionSymbol by lazy {
        requiredCallSiteSymbol(
            "WinRTAbiArray.close",
            resolver.function(WINRT_ABI_ARRAY_FQ_NAME, "close", emptyList(), "kotlin.Unit"),
        ) ?: abortCallSiteLowering()
    }

    internal val nativeStringMarshallerToOwnedAbi: IrSimpleFunctionSymbol by lazy {
        requiredCallSiteSymbol(
            "NativeStringMarshaller.toOwnedAbi",
            resolver.function(WINRT_NATIVE_STRING_MARSHALLER_FQ_NAME, "toOwnedAbi", listOf("kotlin.String"), WINRT_RAW_ADDRESS_FQ_NAME.asString()),
        ) ?: abortCallSiteLowering()
    }

    internal val nativeStringMarshallerFromAbi: IrSimpleFunctionSymbol by lazy {
        requiredCallSiteSymbol(
            "NativeStringMarshaller.fromAbi",
            resolver.function(WINRT_NATIVE_STRING_MARSHALLER_FQ_NAME, "fromAbi", listOf("io.github.composefluent.winrt.runtime.RawAddress"), "kotlin.String"),
        ) ?: abortCallSiteLowering()
    }

    internal val createHStringInputArray: IrSimpleFunctionSymbol by lazy {
        requiredCallSiteSymbol(
            "createHStringInputArray",
            resolver.topLevelFunction(
                WINRT_RUNTIME_PACKAGE_FQ_NAME, "createHStringInputArray",
                listOf("kotlin.Array<*>"), WINRT_ABI_ARRAY_FQ_NAME.asString(),
            ),
        ) ?: abortCallSiteLowering()
    }

    internal val nativeStringMarshallerDisposeAbi: IrSimpleFunctionSymbol by lazy {
        requiredCallSiteSymbol(
            "NativeStringMarshaller.disposeAbi",
            resolver.function(WINRT_NATIVE_STRING_MARSHALLER_FQ_NAME, "disposeAbi", listOf("io.github.composefluent.winrt.runtime.RawAddress"), "kotlin.Unit"),
        ) ?: abortCallSiteLowering()
    }

    internal val winRTProjectionInboundRetainAddress: IrSimpleFunctionSymbol by lazy {
        requiredCallSiteSymbol(
            "winRTProjectionInboundRetainAddress",
            resolver.topLevelFunction(WINRT_RUNTIME_PACKAGE_FQ_NAME, "winRTProjectionInboundRetainAddress", listOf("io.github.composefluent.winrt.runtime.RawAddress"), "io.github.composefluent.winrt.runtime.RawAddress"),
        ) ?: abortCallSiteLowering()
    }

    internal val tryConsumeOwnedRuntimeClassRcw: IrSimpleFunctionSymbol by lazy {
        requiredCallSiteSymbol(
            "tryConsumeOwnedRuntimeClassRcw",
            resolver.topLevelFunction(WINRT_RUNTIME_PACKAGE_FQ_NAME, "tryConsumeOwnedRuntimeClassRcw", listOf("io.github.composefluent.winrt.runtime.RawAddress", "kotlin.reflect.KClass<*>"), "kotlin.Any?"),
        ) ?: abortCallSiteLowering()
    }

    internal val tryFindOwnedRuntimeClassRcwCandidate: IrSimpleFunctionSymbol by lazy {
        requiredCallSiteSymbol(
            "tryFindOwnedRuntimeClassRcwCandidate",
            resolver.topLevelFunction(WINRT_RUNTIME_PACKAGE_FQ_NAME, "tryFindOwnedRuntimeClassRcwCandidate", listOf("io.github.composefluent.winrt.runtime.RawAddress"), "kotlin.Any?"),
        ) ?: abortCallSiteLowering()
    }

    internal val isLiveRuntimeClassRcwCandidate: IrSimpleFunctionSymbol by lazy {
        nativeInputHelpers?.live ?: requiredCallSiteSymbol(
            "isLiveRuntimeClassRcwCandidate",
            resolver.topLevelFunction(WINRT_RUNTIME_PACKAGE_FQ_NAME, "isLiveRuntimeClassRcwCandidate", listOf("io.github.composefluent.winrt.runtime.WinRTObjectBase<*>"), "kotlin.Boolean"),
        ) ?: abortCallSiteLowering()
    }

    internal val winRTPlatformApiReleaseRaw: IrSimpleFunctionSymbol by lazy {
        requiredCallSiteSymbol(
            "WinRTPlatformApi.releaseRaw",
            resolver.function(WINRT_PLATFORM_API_FQ_NAME, "releaseRaw", listOf("io.github.composefluent.winrt.runtime.RawAddress"), "kotlin.UInt"),
        ) ?: abortCallSiteLowering()
    }

    internal val winRTPlatformApiCoTaskMemFreeRaw: IrSimpleFunctionSymbol by lazy {
        requiredCallSiteSymbol(
            "WinRTPlatformApi.coTaskMemFreeRaw",
            resolver.function(WINRT_PLATFORM_API_FQ_NAME, "coTaskMemFreeRaw", listOf("io.github.composefluent.winrt.runtime.RawAddress"), "kotlin.Unit"),
        ) ?: abortCallSiteLowering()
    }

    internal val hResultConstructor: IrConstructorSymbol by lazy {
        requiredCallSiteSymbol(
            "HResult constructor",
            hResult.recipeValueConstructor(),
        ) ?: abortCallSiteLowering()
    }

    internal val hResultIsFailureGetter: IrSimpleFunctionSymbol by lazy {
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

    internal fun checkCallResult(builder: DeclarationIrBuilder, result: IrVariable): IrExpression {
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

    internal val winRTConsumeOwnedHStringScalarResult: IrSimpleFunctionSymbol by lazy {
        requiredCallSiteSymbol(
            "winRTConsumeOwnedHStringScalarResult",
            resolver.topLevelFunction(WINRT_RUNTIME_PACKAGE_FQ_NAME, "winRTConsumeOwnedHStringScalarResult", listOf("kotlin.Long", "kotlin.Int", "kotlin.Boolean"), "kotlin.String"),
        ) ?: abortCallSiteLowering()
    }

    internal val winRTAdoptProjectedInterfaceReference by lazy {
        resolver.topLevelFunction(
            WINRT_RUNTIME_PACKAGE_FQ_NAME, "winRTAdoptProjectedInterfaceReference",
            listOf(WINRT_RAW_ADDRESS_FQ_NAME.asString(), WINRT_GUID_FQ_NAME.asString()),
            WINRT_IUNKNOWN_REFERENCE_FQ_NAME.asString(),
        )
    }

    internal val winRTAdoptInspectableFactoryResult by lazy {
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

    internal val winRTCheckReferenceScalarResultFailure: IrSimpleFunctionSymbol by lazy {
        requiredCallSiteSymbol(
            "winRTCheckReferenceScalarResultFailure",
            resolver.topLevelFunction(WINRT_RUNTIME_PACKAGE_FQ_NAME, "winRTCheckReferenceScalarResultFailure",
                listOf("kotlin.Long", "kotlin.Int"), "kotlin.Unit"),
        ) ?: abortCallSiteLowering()
    }

    private val winRTScalarResultRecord: IrSimpleFunctionSymbol? by lazy {
        resolver.topLevelFunction(WINRT_RUNTIME_PACKAGE_FQ_NAME, "winRTScalarResultRecord", listOf(), "io.github.composefluent.winrt.runtime.RawAddress")
    }

    internal val winRTScalarResultHResult: IrSimpleFunctionSymbol? by lazy {
        resolver.topLevelFunction(WINRT_RUNTIME_PACKAGE_FQ_NAME, "winRTScalarResultHResult", listOf("io.github.composefluent.winrt.runtime.RawAddress"), "kotlin.Int")
    }

    internal val winRTScalarResultValue: IrSimpleFunctionSymbol? by lazy {
        resolver.topLevelFunction(WINRT_RUNTIME_PACKAGE_FQ_NAME, "winRTScalarResultValue", listOf("io.github.composefluent.winrt.runtime.RawAddress"), "io.github.composefluent.winrt.runtime.RawAddress")
    }

    internal val winRTWideScalarResultFloat64: IrSimpleFunctionSymbol? by lazy {
        resolver.topLevelFunction(WINRT_RUNTIME_PACKAGE_FQ_NAME, "winRTWideScalarResultFloat64", listOf("kotlin.Long"), "kotlin.Double")
    }

    internal val winRTPackedScalarResultHResult: IrSimpleFunctionSymbol by lazy {
        requiredCallSiteSymbol(
            "winRTPackedScalarResultHResult",
            resolver.topLevelFunction(WINRT_RUNTIME_PACKAGE_FQ_NAME, "winRTPackedScalarResultHResult", listOf("kotlin.Long"), "kotlin.Int"),
        ) ?: abortCallSiteLowering()
    }

    internal val winRTPackedScalarResultInt8: IrSimpleFunctionSymbol by lazy {
        requiredCallSiteSymbol(
            "winRTPackedScalarResultInt8",
            resolver.topLevelFunction(WINRT_RUNTIME_PACKAGE_FQ_NAME, "winRTPackedScalarResultInt8", listOf("kotlin.Long"), "kotlin.Byte"),
        ) ?: abortCallSiteLowering()
    }

    internal val winRTPackedScalarResultInt16: IrSimpleFunctionSymbol by lazy {
        requiredCallSiteSymbol(
            "winRTPackedScalarResultInt16",
            resolver.topLevelFunction(WINRT_RUNTIME_PACKAGE_FQ_NAME, "winRTPackedScalarResultInt16", listOf("kotlin.Long"), "kotlin.Short"),
        ) ?: abortCallSiteLowering()
    }

    internal val winRTPackedScalarResultInt32: IrSimpleFunctionSymbol by lazy {
        requiredCallSiteSymbol(
            "winRTPackedScalarResultInt32",
            resolver.topLevelFunction(WINRT_RUNTIME_PACKAGE_FQ_NAME, "winRTPackedScalarResultInt32", listOf("kotlin.Long"), "kotlin.Int"),
        ) ?: abortCallSiteLowering()
    }

    internal val winRTPackedScalarResultFloat32: IrSimpleFunctionSymbol by lazy {
        requiredCallSiteSymbol(
            "winRTPackedScalarResultFloat32",
            resolver.topLevelFunction(WINRT_RUNTIME_PACKAGE_FQ_NAME, "winRTPackedScalarResultFloat32", listOf("kotlin.Long"), "kotlin.Float"),
        ) ?: abortCallSiteLowering()
    }

    internal val primitiveSymbols: PrimitiveCallSiteSymbols by lazy {
        requiredCallSiteSymbol(
            "PrimitiveCallSiteSymbols",
            PrimitiveCallSiteSymbols.create(resolver),
        ) ?: abortCallSiteLowering()
    }

    internal val freshDelegateInputs = java.util.IdentityHashMap<IrSimpleFunction, Set<org.jetbrains.kotlin.ir.symbols.IrValueSymbol>>()

    internal val readOwnedInspectable by lazy {
        resolver.topLevelFunction(
            WINRT_RUNTIME_PACKAGE_FQ_NAME, "readOwnedInspectable",
            listOf(WINRT_COM_OBJECT_REFERENCE_FQ_NAME.asString(), "kotlin.Int"), "kotlin.Any?",
        )
    }

    internal val readOwnedInterfaceGetter by lazy {
        resolver.topLevelFunction(
            WINRT_RUNTIME_PACKAGE_FQ_NAME, "winRTReadOwnedInterfaceGetter",
            listOf(WINRT_COM_OBJECT_REFERENCE_FQ_NAME.asString(), "kotlin.Int"), WINRT_RAW_ADDRESS_FQ_NAME.asString(),
        )
    }

    internal val objectOwnedInspectable by lazy {
        resolver.topLevelFunction(
            WINRT_RUNTIME_PACKAGE_FQ_NAME, "readOwnedInspectable",
            listOf("$WINRT_OBJECT_BASE_RECEIVER<*>", "kotlin.Int"), "kotlin.Any?",
        )
    }

    internal val objectOwnedInterfaceGetter by lazy {
        resolver.topLevelFunction(
            WINRT_RUNTIME_PACKAGE_FQ_NAME, "winRTReadOwnedInterfaceGetter",
            listOf("$WINRT_OBJECT_BASE_RECEIVER<*>", "kotlin.Int"), WINRT_RAW_ADDRESS_FQ_NAME.asString(),
        )
    }

    internal val nativeCaptureInputs = java.util.IdentityHashMap<IrSimpleFunction, Map<org.jetbrains.kotlin.ir.symbols.IrValueSymbol, IrSimpleFunctionSymbol>>()

    var lastFailureDetail: String? = null
        private set

    fun lowerPlan(
        function: IrSimpleFunction,
        plan: PlannedWinRTProjectionCallSite,
        pluginContext: IrPluginContext,
        freshDelegateParameterIndices: Set<Int> = emptySet(),
        nativeCaptureFactories: Map<Int, IrSimpleFunctionSymbol> = emptyMap(),
    ): Boolean {
        val descriptor = plan.descriptor
        val callerOwnedConstructor = plan.callerOwnedConstructor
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

        val parameters = function.recipeValueParameters()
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
            { state -> emitSlot(builder, function, plan, folded, parameters, pluginContext, state, continuation) }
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

    // Only a non-inline runtime entry point crosses projection package boundaries.
    // Older runtime dependencies keep the ordinary JVM output-frame recipe.
    internal val jvmPackedGetter by lazy {
        resolver.topLevelFunction(
            WINRT_RUNTIME_PACKAGE_FQ_NAME, "winRTJvmPackedGetter",
            listOf(WINRT_RAW_COM_PTR_FQ_NAME.asString(), "kotlin.Int"), "kotlin.Long",
        )
    }

    internal fun rawComPtrToAddress(builder: DeclarationIrBuilder, value: IrExpression): IrExpression? {
        val asAddress = rawComPtrAsAddress ?: return null
        return builder.irCall(asAddress).apply {
            arguments[0] = value
        }
    }

    internal fun normalizeCarrier(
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

    internal fun normalizeInboundCarrier(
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
        val constructor = rawAddress.recipeValueConstructor() ?: return null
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

    internal fun platformAbiStaticProperty(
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

internal fun List<IrSimpleFunctionSymbol>.uniqueImplementation(): IrSimpleFunctionSymbol? =
    singleOrNull() ?: singleOrNull { symbol -> symbol.owner.body != null }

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

internal object RecipeSymbolNames {
    val WINRT_RUNTIME_PACKAGE_FQ_NAME = FqName("io.github.composefluent.winrt.runtime")
    val WINRT_COM_OBJECT_REFERENCE_FQ_NAME = FqName("io.github.composefluent.winrt.runtime.ComObjectReference")
    val WINRT_NATIVE_SCALAR_SCRATCH_FRAME_FQ_NAME = FqName("io.github.composefluent.winrt.runtime.NativeScalarScratchFrame")
    val WINRT_NATIVE_STRUCT_SCRATCH_FRAME_FQ_NAME = FqName("io.github.composefluent.winrt.runtime.NativeStructScratchFrame")
    val WINRT_NATIVE_HSTRING_REFERENCE_FRAME_FQ_NAME = FqName("io.github.composefluent.winrt.runtime.NativeHStringReferenceFrame")
    val WINRT_NATIVE_STRING_MARSHALLER_FQ_NAME = FqName("io.github.composefluent.winrt.runtime.NativeStringMarshaller")
    val WINRT_PLATFORM_ABI_FQ_NAME = FqName("io.github.composefluent.winrt.runtime.PlatformAbi")
    val WINRT_PLATFORM_API_FQ_NAME = FqName("io.github.composefluent.winrt.runtime.WinRTPlatformApi")
    const val MANAGED_CALL = "io.github.composefluent.winrt.runtime.ManagedProjectionCall"
    val WINRT_PROJECTION_MARSHALER_FQ_NAME = FqName("io.github.composefluent.winrt.runtime.WinRTProjectionMarshaler")
    val WINRT_IUNKNOWN_REFERENCE_FQ_NAME = FqName("io.github.composefluent.winrt.runtime.IUnknownReference")
    val WINRT_INSPECTABLE_REFERENCE_FQ_NAME = FqName("io.github.composefluent.winrt.runtime.InspectableReference")
    val WINRT_REFERENCE_MARSHALING_TYPE_FQ_NAME = FqName("io.github.composefluent.winrt.runtime.WinRTObjectReferenceMarshalingType")
    val WINRT_RAW_ADDRESS_FQ_NAME = FqName("io.github.composefluent.winrt.runtime.RawAddress")
    val WINRT_RAW_COM_PTR_FQ_NAME = FqName("io.github.composefluent.winrt.runtime.RawComPtr")
    val WINRT_GUID_FQ_NAME = FqName("io.github.composefluent.winrt.runtime.Guid")
    val WINRT_REF_FQ_NAME = FqName("io.github.composefluent.winrt.runtime.WinRTRef")
    val WINRT_OUT_FQ_NAME = FqName("io.github.composefluent.winrt.runtime.WinRTOut")
    val WINRT_HRESULT_FQ_NAME = FqName("io.github.composefluent.winrt.runtime.HResult")
    val WINRT_ABI_ARRAY_FQ_NAME = FqName("io.github.composefluent.winrt.runtime.WinRTAbiArray")
    val KOTLIN_BYTE_FQ_NAME = FqName("kotlin.Byte")
    val KOTLIN_ARRAY_FQ_NAME = FqName("kotlin.Array")
    val KOTLIN_UBYTE_FQ_NAME = FqName("kotlin.UByte")
    val KOTLIN_SHORT_FQ_NAME = FqName("kotlin.Short")
    val KOTLIN_USHORT_FQ_NAME = FqName("kotlin.UShort")
    val KOTLIN_INT_FQ_NAME = FqName("kotlin.Int")
    val KOTLIN_UINT_FQ_NAME = FqName("kotlin.UInt")
    val KOTLIN_LONG_FQ_NAME = FqName("kotlin.Long")
    val KOTLIN_ULONG_FQ_NAME = FqName("kotlin.ULong")
    val KOTLIN_FLOAT_FQ_NAME = FqName("kotlin.Float")
    val KOTLIN_DOUBLE_FQ_NAME = FqName("kotlin.Double")
    val KOTLIN_CHAR_FQ_NAME = FqName("kotlin.Char")
}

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
