package io.github.composefluent.winrt.projections.generator

import io.github.composefluent.winrt.metadata.WinRTMetadataModel
import io.github.composefluent.winrt.metadata.WinRTAbiMarshalerPlanDescriptor
import io.github.composefluent.winrt.metadata.WinRTAbiMarshalerSlotDescriptor
import io.github.composefluent.winrt.metadata.WinRTCustomMappedMemberOutputDescriptor
import io.github.composefluent.winrt.metadata.WinRTEventDefinition
import io.github.composefluent.winrt.metadata.WinRTEventInvokeDescriptor
import io.github.composefluent.winrt.metadata.WinRTFactorySurfaceDescriptor
import io.github.composefluent.winrt.metadata.WinRTFieldDefinition
import io.github.composefluent.winrt.metadata.WinRTGuidSignatureDescriptor
import io.github.composefluent.winrt.metadata.WinRTInterfaceImplementationDefinition
import io.github.composefluent.winrt.metadata.WinRTInterfaceMemberSignatureSetDescriptor
import io.github.composefluent.winrt.metadata.WinRTIntegralType
import io.github.composefluent.winrt.metadata.WinRTMetadataProjectionContext
import io.github.composefluent.winrt.metadata.WinRTMetadataProjectionInventory
import io.github.composefluent.winrt.metadata.WinRTMetadataProjectionInventoryBuilder
import io.github.composefluent.winrt.metadata.WinRTMetadataParameterCategory
import io.github.composefluent.winrt.metadata.WinRTModuleActivationAndAuthoringDescriptor
import io.github.composefluent.winrt.metadata.WinRTMethodVtableDescriptor
import io.github.composefluent.winrt.metadata.WinRTMethodDefinition
import io.github.composefluent.winrt.metadata.WinRTNamespace
import io.github.composefluent.winrt.metadata.WinRTObjectReferenceSurfaceDescriptor
import io.github.composefluent.winrt.metadata.WinRTPropertyDefinition
import io.github.composefluent.winrt.metadata.WinRTRequiredInterfaceAugmentationDescriptor
import io.github.composefluent.winrt.metadata.WinRTSignatureWriterDescriptor
import io.github.composefluent.winrt.metadata.WinRTTypeDeclarationDescriptor
import io.github.composefluent.winrt.metadata.WinRTTypeDefinition
import io.github.composefluent.winrt.metadata.WinRTTypeRef
import io.github.composefluent.winrt.metadata.WinRTTypeKind
import io.github.composefluent.winrt.metadata.WinRTMetadataValidationOptions
import io.github.composefluent.winrt.metadata.WinRTMetadataSemanticHelpers
import io.github.composefluent.winrt.metadata.isWinRTValueType
import io.github.composefluent.winrt.metadata.requireValidForProjection
import io.github.composefluent.winrt.metadata.semanticHelpers
import io.github.composefluent.winrt.metadata.winRTFundamentalTypeForName
import io.github.composefluent.winrt.runtime.ActivationFactory
import io.github.composefluent.winrt.runtime.ComObjectReference
import io.github.composefluent.winrt.runtime.ComVtableInvoker
import io.github.composefluent.winrt.runtime.Guid
import io.github.composefluent.winrt.runtime.HResult
import io.github.composefluent.winrt.runtime.HString
import io.github.composefluent.winrt.runtime.IUnknownReference
import io.github.composefluent.winrt.runtime.IWinRTObject
import io.github.composefluent.winrt.runtime.Marshaler
import io.github.composefluent.winrt.runtime.PlatformAbi
import io.github.composefluent.winrt.runtime.ParameterizedInterfaceId
import io.github.composefluent.winrt.runtime.RawAddress
import io.github.composefluent.winrt.runtime.NativeNestedStructFieldSpec
import io.github.composefluent.winrt.runtime.NativeScalarFieldSpec
import io.github.composefluent.winrt.runtime.NativeStructLayout
import io.github.composefluent.winrt.runtime.NativeStructScalarKind
import io.github.composefluent.winrt.runtime.WinRTBindableIterableProjection
import io.github.composefluent.winrt.runtime.WinRTBindableVectorProjection
import io.github.composefluent.winrt.runtime.WinRTBindableVectorViewProjection
import io.github.composefluent.winrt.runtime.WinRTCollectionInterfaceIds
import io.github.composefluent.winrt.runtime.WinRTDictionaryProjection
import io.github.composefluent.winrt.runtime.WinRTIterableProjection
import io.github.composefluent.winrt.runtime.WinRTListProjection
import io.github.composefluent.winrt.runtime.WinRTAsyncActionReference
import io.github.composefluent.winrt.runtime.WinRTAsyncActionWithProgressReference
import io.github.composefluent.winrt.runtime.WinRTAsyncActionWithProgressVftblSlots
import io.github.composefluent.winrt.runtime.WinRTAsyncInterfaceIds
import io.github.composefluent.winrt.runtime.WinRTAsyncOperationReference
import io.github.composefluent.winrt.runtime.WinRTAsyncOperationWithProgressReference
import io.github.composefluent.winrt.runtime.WinRTAsyncOperationWithProgressVftblSlots
import io.github.composefluent.winrt.runtime.WinRTAsyncOperationVftblSlots
import io.github.composefluent.winrt.runtime.WinRTReadOnlyDictionaryProjection
import io.github.composefluent.winrt.runtime.WinRTReadOnlyListProjection
import io.github.composefluent.winrt.runtime.WinRTReferenceArrayProjection
import io.github.composefluent.winrt.runtime.WinRTReferenceProjection
import io.github.composefluent.winrt.runtime.WinRTReferenceValueAdapter
import io.github.composefluent.winrt.runtime.WinRTPlatformApi
import io.github.composefluent.winrt.runtime.WinRTTypeSignature
import io.github.composefluent.winrt.runtime.WinRTTypeHandle
import io.github.composefluent.winrt.runtime.WinRTDelegateBridge
import io.github.composefluent.winrt.runtime.WinRTDelegateDescriptor
import io.github.composefluent.winrt.runtime.WinRTDelegateReference
import io.github.composefluent.winrt.runtime.WinRTDelegateValueKind
import io.github.composefluent.winrt.runtime.WinRTEvent
import com.squareup.kotlinpoet.AnnotationSpec
import com.squareup.kotlinpoet.ANY
import com.squareup.kotlinpoet.ClassName
import com.squareup.kotlinpoet.CodeBlock
import com.squareup.kotlinpoet.FileSpec
import com.squareup.kotlinpoet.FunSpec
import com.squareup.kotlinpoet.KModifier
import com.squareup.kotlinpoet.ParameterSpec
import com.squareup.kotlinpoet.ParameterizedTypeName.Companion.parameterizedBy
import com.squareup.kotlinpoet.PropertySpec
import com.squareup.kotlinpoet.TypeName
import com.squareup.kotlinpoet.TypeSpec
import com.squareup.kotlinpoet.TypeVariableName
import com.squareup.kotlinpoet.UNIT
import com.squareup.kotlinpoet.asClassName
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.time.OffsetDateTime
import kotlin.collections.AbstractList
import kotlin.collections.AbstractMap
import kotlin.LazyThreadSafetyMode
import kotlin.io.path.extension

internal fun KotlinProjectionRenderer.asyncActionWithProgressReturnReadback(
    returnBinding: KotlinProjectionAbiTypeBinding,
): CodeBlock? {
    val expression = asyncReferenceExpression(
        returnBinding = returnBinding,
        pointerExpression = CodeBlock.of("%T.readPointer(__resultOut)", PLATFORM_ABI_CLASS_NAME),
    ) ?: return null
    return CodeBlock.of("val __result = %L\nreturn __result\n", expression)
}

internal fun KotlinProjectionRenderer.asyncOperationReturnReadback(
    returnBinding: KotlinProjectionAbiTypeBinding,
): CodeBlock? {
    val expression = asyncReferenceExpression(
        returnBinding = returnBinding,
        pointerExpression = CodeBlock.of("%T.readPointer(__resultOut)", PLATFORM_ABI_CLASS_NAME),
    ) ?: return null
    return CodeBlock.of("val __result = %L\nreturn __result\n", expression)
}

internal fun KotlinProjectionRenderer.asyncOperationWithProgressReturnReadback(
    returnBinding: KotlinProjectionAbiTypeBinding,
): CodeBlock? {
    val expression = asyncReferenceExpression(
        returnBinding = returnBinding,
        pointerExpression = CodeBlock.of("%T.readPointer(__resultOut)", PLATFORM_ABI_CLASS_NAME),
    ) ?: return null
    return CodeBlock.of("val __result = %L\nreturn __result\n", expression)
}

internal fun KotlinProjectionRenderer.asyncReferenceExpression(
    returnBinding: KotlinProjectionAbiTypeBinding,
    pointerExpression: CodeBlock,
    hoistMetadata: Boolean = false,
    ownsAbi: Boolean = false,
): CodeBlock? =
    when (returnBinding.kind) {
        KotlinProjectionAbiValueKind.MappedAsyncAction ->
            if (ownsAbi) CodeBlock.of("%T.fromOwnedAction(%L)", WINRT_ASYNC_PROJECTION_INTEROP_CLASS_NAME, pointerExpression)
            else CodeBlock.of("%T(%L)", WINRT_ASYNC_ACTION_REFERENCE_CLASS_NAME, pointerExpression)
        KotlinProjectionAbiValueKind.MappedAsyncActionWithProgress ->
            asyncActionWithProgressExpression(returnBinding, pointerExpression, hoistMetadata, ownsAbi)
        KotlinProjectionAbiValueKind.MappedAsyncOperation,
        KotlinProjectionAbiValueKind.MappedAsyncOperationWithProgress ->
            asyncOperationExpression(returnBinding, pointerExpression, hoistMetadata, ownsAbi)
        else -> null
    }

private fun KotlinProjectionRenderer.asyncActionWithProgressExpression(
    returnBinding: KotlinProjectionAbiTypeBinding,
    pointerExpression: CodeBlock,
    hoistMetadata: Boolean,
    ownsAbi: Boolean,
): CodeBlock? {
    val progressBinding = returnBinding.typeArguments.singleOrNull() ?: return null
    val progressTypeSignature = asyncOperationResultTypeSignature(progressBinding) ?: return null
    val progressGuidSignature = progressBinding.guidSignature
    val factory = if (ownsAbi && hoistMetadata && progressGuidSignature != null) "fromOwnedActionWithProgress" else "actionWithProgress"
    return CodeBlock.builder()
        .add("%T.%L<%T>(\n", WINRT_ASYNC_PROJECTION_INTEROP_CLASS_NAME, factory, resolveValueTypeName(progressBinding))
        .indent()
        .add("pointer = %L,\n", pointerExpression)
        .apply {
            if (hoistMetadata && progressGuidSignature != null) {
                add(
                    "interfaceId = %L,\n",
                    hoistAsyncInterfaceId(
                        returnBinding,
                        "interface-id",
                        WinRTAsyncInterfaceIds.IAsyncActionWithProgressGeneric,
                        progressGuidSignature,
                    ),
                )
                add(
                    "progressHandlerInterfaceId = %L,\n",
                    hoistAsyncInterfaceId(
                        returnBinding,
                        "progress-handler-interface-id",
                        WinRTAsyncInterfaceIds.AsyncActionProgressHandlerGeneric,
                        progressGuidSignature,
                    ),
                )
                add(
                    "completedHandlerInterfaceId = %L,\n",
                    hoistAsyncInterfaceId(
                        returnBinding,
                        "completed-handler-interface-id",
                        WinRTAsyncInterfaceIds.AsyncActionWithProgressCompletedHandlerGeneric,
                        progressGuidSignature,
                    ),
                )
            } else {
                add("progressSignature = %L,\n", progressTypeSignature)
            }
        }
        .unindent()
        .add(")")
        .build()
}

private fun KotlinProjectionRenderer.asyncOperationExpression(
    returnBinding: KotlinProjectionAbiTypeBinding,
    pointerExpression: CodeBlock,
    hoistMetadata: Boolean,
    ownsAbi: Boolean,
): CodeBlock? {
    val withProgress = returnBinding.kind == KotlinProjectionAbiValueKind.MappedAsyncOperationWithProgress
    val arguments = returnBinding.typeArguments
    if (arguments.size != (if (withProgress) 2 else 1)) return null
    val result = arguments.first()
    val progress = arguments.getOrNull(1)
    val closed = hoistMetadata && arguments.all { it.guidSignature != null }
    return CodeBlock.builder().apply {
        if (closed && !ownsAbi) {
            val reference = if (withProgress) WINRT_ASYNC_OPERATION_WITH_PROGRESS_REFERENCE_CLASS_NAME
                else WINRT_ASYNC_OPERATION_REFERENCE_CLASS_NAME
            add("%T(\n", reference.parameterizedBy(arguments.map { resolveValueTypeName(it) }))
        } else {
            val factory = when {
                closed && withProgress -> "fromOwnedOperationWithProgress"
                closed -> "fromOwnedOperation"
                withProgress -> "operationWithProgress"
                else -> "operation"
            }
            add("%T.%L<%T", WINRT_ASYNC_PROJECTION_INTEROP_CLASS_NAME, factory, resolveValueTypeName(result))
            if (progress != null) add(", %T", resolveValueTypeName(progress))
            add(">(\n")
        }
        indent()
        add("pointer = %L,\n", pointerExpression)
        if (closed) {
            val signatures = arguments.map { requireNotNull(it.guidSignature) }.toTypedArray()
            fun id(role: String, generic: Guid) = hoistAsyncInterfaceId(returnBinding, role, generic, *signatures)
            val operationId = if (withProgress) WinRTAsyncInterfaceIds.IAsyncOperationWithProgressGeneric
                else WinRTAsyncInterfaceIds.IAsyncOperationGeneric
            val completedId = if (withProgress) WinRTAsyncInterfaceIds.AsyncOperationWithProgressCompletedHandlerGeneric
                else WinRTAsyncInterfaceIds.AsyncOperationCompletedHandlerGeneric
            add("interfaceId = %L,\n", id("interface-id", operationId))
            if (withProgress) {
                add("progressHandlerInterfaceId = %L,\n",
                    id("progress-handler-interface-id", WinRTAsyncInterfaceIds.AsyncOperationProgressHandlerGeneric))
            }
            add("completedHandlerInterfaceId = %L,\n", id("completed-handler-interface-id", completedId))

            // C++/WinRT consumes GetResults with the same typed ABI as an ordinary getter.
            // The generated reference can share one capture-free reader for this closed type.
            val plan = buildAbiCallPlan(result, emptyList()) ?: return null
            val support = modulePlatformAbiCalls ?: inlineOnlyModulePlatformAbiCallSupport()
            val invocation = composeTypedProjectionCallSite(plan, support)
            val slots = if (withProgress) WINRT_ASYNC_OPERATION_WITH_PROGRESS_VFTBL_SLOTS_CLASS_NAME
                else WINRT_ASYNC_OPERATION_VFTBL_SLOTS_CLASS_NAME
            val read = support.typedInvocation("operation", CodeBlock.of("%T.GetResults", slots), invocation)
            add("resultReader = { operation -> %L },\n", read)
        } else {
            add("resultSignature = %L,\n", asyncOperationResultTypeSignature(result) ?: return null)
            if (progress != null) add("progressSignature = %L,\n", asyncOperationResultTypeSignature(progress) ?: return null)
            val allocation = abiResultAllocationForAsyncOperationResult(result, "__operationScope") ?: return null
            val reader = asyncOperationResultReadbackExpression(result, hoistMetadata) ?: return null
            add("resultOut = { __operationScope -> %L },\n", allocation)
            add("resultReader = { __operationResultOut ->\n").indent().add("%L\n", reader).unindent().add("},\n")
        }
        unindent()
        add(")")
    }.build()
}

private fun KotlinProjectionRenderer.hoistAsyncInterfaceId(
    binding: KotlinProjectionAbiTypeBinding,
    role: String,
    genericInterfaceId: Guid,
    vararg argumentSignatures: String,
): CodeBlock {
    val signature = parameterizedProjectionSignature(genericInterfaceId, *argumentSignatures)
    return hoistModuleMetadata(
        identity = binding.moduleMetadataIdentity("async-$role"),
        type = GUID_CLASS_NAME,
        initializer = CodeBlock.of("%T(%S)", GUID_CLASS_NAME, ParameterizedInterfaceId.createFromSignature(signature).toString()),
    )
}

internal fun KotlinProjectionRenderer.asyncOperationResultTypeSignature(
    resultBinding: KotlinProjectionAbiTypeBinding,
    hoistMetadata: Boolean = false,
): CodeBlock? = abiTypeSignature(resultBinding, hoistMetadata)

internal fun KotlinProjectionRenderer.referenceReadbackExpression(
    typeBinding: KotlinProjectionAbiTypeBinding,
    projectionClass: ClassName,
    resultOutName: String,
    hoistMetadata: Boolean = false,
): CodeBlock? {
    typedReferenceReadbackExpression(
        typeBinding,
        CodeBlock.of("%T.readPointer(%L)", PLATFORM_ABI_CLASS_NAME, resultOutName),
    )?.let { return it }
    val projectedType = resolveValueTypeName(typeBinding)
    val interfaceId = referenceInterfaceIdCode(typeBinding, hoistMetadata) ?: return null
    return CodeBlock.of(
        "%T.fromAbi(%T.readPointer(%L), %L) as %T",
        projectionClass,
        PLATFORM_ABI_CLASS_NAME,
        resultOutName,
        interfaceId,
        projectedType,
    )
}

internal fun KotlinProjectionRenderer.referenceReturnReadback(
    typeBinding: KotlinProjectionAbiTypeBinding,
    projectionClass: ClassName,
    hoistMetadata: Boolean = false,
): CodeBlock? =
    referenceReadbackExpression(typeBinding, projectionClass, "__resultOut", hoistMetadata)
        ?.let { CodeBlock.of("return %L\n", it) }

internal fun KotlinProjectionRenderer.abiTypeSignature(
    binding: KotlinProjectionAbiTypeBinding,
    hoistMetadata: Boolean = false,
): CodeBlock? {
    val expression = when (binding.kind) {
    KotlinProjectionAbiValueKind.MappedIterable ->
        binding.typeArguments.singleOrNull()?.let { abiTypeSignature(it) }
            ?.let { CodeBlock.of("%T.iterableSignature(%L)", WINRT_COLLECTION_INTERFACE_IDS_CLASS_NAME, it) }
    KotlinProjectionAbiValueKind.MappedVectorView ->
        binding.typeArguments.singleOrNull()?.let { abiTypeSignature(it) }
            ?.let { CodeBlock.of("%T.vectorViewSignature(%L)", WINRT_COLLECTION_INTERFACE_IDS_CLASS_NAME, it) }
    KotlinProjectionAbiValueKind.MappedVector ->
        binding.typeArguments.singleOrNull()?.let { abiTypeSignature(it) }
            ?.let { CodeBlock.of("%T.vectorSignature(%L)", WINRT_COLLECTION_INTERFACE_IDS_CLASS_NAME, it) }
    KotlinProjectionAbiValueKind.MappedMapView -> {
        val key = binding.typeArguments.getOrNull(0)?.let { abiTypeSignature(it) }
        val value = binding.typeArguments.getOrNull(1)?.let { abiTypeSignature(it) }
        if (key != null && value != null) CodeBlock.of("%T.mapViewSignature(%L, %L)", WINRT_COLLECTION_INTERFACE_IDS_CLASS_NAME, key, value) else null
    }
    KotlinProjectionAbiValueKind.MappedMap -> {
        val key = binding.typeArguments.getOrNull(0)?.let { abiTypeSignature(it) }
        val value = binding.typeArguments.getOrNull(1)?.let { abiTypeSignature(it) }
        if (key != null && value != null) CodeBlock.of("%T.mapSignature(%L, %L)", WINRT_COLLECTION_INTERFACE_IDS_CLASS_NAME, key, value) else null
    }
    KotlinProjectionAbiValueKind.MappedKeyValuePair -> {
        val key = binding.typeArguments.getOrNull(0)?.let { abiTypeSignature(it) }
        val value = binding.typeArguments.getOrNull(1)?.let { abiTypeSignature(it) }
        if (key != null && value != null) CodeBlock.of("%T.keyValuePairSignature(%L, %L)", WINRT_COLLECTION_INTERFACE_IDS_CLASS_NAME, key, value) else null
    }
    KotlinProjectionAbiValueKind.MappedAsyncAction ->
        CodeBlock.of("%T.guid(%T.IAsyncAction)", WINRT_TYPE_SIGNATURE_CLASS_NAME, WINRT_ASYNC_INTERFACE_IDS_CLASS_NAME)
    KotlinProjectionAbiValueKind.MappedAsyncActionWithProgress -> {
        val progress = binding.typeArguments.getOrNull(0)?.let { abiTypeSignature(it) }
        if (progress != null) {
            CodeBlock.of(
                "%T.parameterizedInterface(%T.IAsyncActionWithProgressGeneric, %L)",
                WINRT_TYPE_SIGNATURE_CLASS_NAME,
                WINRT_ASYNC_INTERFACE_IDS_CLASS_NAME,
                progress,
            )
        } else {
            null
        }
    }
    KotlinProjectionAbiValueKind.MappedAsyncOperation -> {
        val result = binding.typeArguments.getOrNull(0)?.let { abiTypeSignature(it) }
        if (result != null) {
            CodeBlock.of(
                "%T.parameterizedInterface(%T.IAsyncOperationGeneric, %L)",
                WINRT_TYPE_SIGNATURE_CLASS_NAME,
                WINRT_ASYNC_INTERFACE_IDS_CLASS_NAME,
                result,
            )
        } else {
            null
        }
    }
    KotlinProjectionAbiValueKind.MappedAsyncOperationWithProgress -> {
        val result = binding.typeArguments.getOrNull(0)?.let { abiTypeSignature(it) }
        val progress = binding.typeArguments.getOrNull(1)?.let { abiTypeSignature(it) }
        if (result != null && progress != null) {
            CodeBlock.of(
                "%T.parameterizedInterface(%T.IAsyncOperationWithProgressGeneric, %L, %L)",
                WINRT_TYPE_SIGNATURE_CLASS_NAME,
                WINRT_ASYNC_INTERFACE_IDS_CLASS_NAME,
                result,
                progress,
            )
        } else {
            null
        }
    }
    KotlinProjectionAbiValueKind.GenericParameter -> CodeBlock.of("%T.object_()", WINRT_TYPE_SIGNATURE_CLASS_NAME)
    KotlinProjectionAbiValueKind.Reference,
    KotlinProjectionAbiValueKind.ReferenceArray -> referenceTypeSignatureCode(binding)
    KotlinProjectionAbiValueKind.String -> CodeBlock.of("%T.string()", WINRT_TYPE_SIGNATURE_CLASS_NAME)
    KotlinProjectionAbiValueKind.Boolean -> CodeBlock.of("%T.boolean()", WINRT_TYPE_SIGNATURE_CLASS_NAME)
    KotlinProjectionAbiValueKind.Int8 -> CodeBlock.of("%T.int8()", WINRT_TYPE_SIGNATURE_CLASS_NAME)
    KotlinProjectionAbiValueKind.UInt8 -> CodeBlock.of("%T.uint8()", WINRT_TYPE_SIGNATURE_CLASS_NAME)
    KotlinProjectionAbiValueKind.Int16 -> CodeBlock.of("%T.int16()", WINRT_TYPE_SIGNATURE_CLASS_NAME)
    KotlinProjectionAbiValueKind.UInt16 -> CodeBlock.of("%T.uint16()", WINRT_TYPE_SIGNATURE_CLASS_NAME)
    KotlinProjectionAbiValueKind.Int32 -> CodeBlock.of("%T.int32()", WINRT_TYPE_SIGNATURE_CLASS_NAME)
    KotlinProjectionAbiValueKind.UInt32 -> CodeBlock.of("%T.uint32()", WINRT_TYPE_SIGNATURE_CLASS_NAME)
    KotlinProjectionAbiValueKind.Int64 -> CodeBlock.of("%T.int64()", WINRT_TYPE_SIGNATURE_CLASS_NAME)
    KotlinProjectionAbiValueKind.UInt64 -> CodeBlock.of("%T.uint64()", WINRT_TYPE_SIGNATURE_CLASS_NAME)
    KotlinProjectionAbiValueKind.Float -> CodeBlock.of("%T.float32()", WINRT_TYPE_SIGNATURE_CLASS_NAME)
    KotlinProjectionAbiValueKind.Double -> CodeBlock.of("%T.float64()", WINRT_TYPE_SIGNATURE_CLASS_NAME)
    KotlinProjectionAbiValueKind.Char16 -> CodeBlock.of("%T.char16()", WINRT_TYPE_SIGNATURE_CLASS_NAME)
    KotlinProjectionAbiValueKind.GuidValue -> CodeBlock.of("%T.guidValue()", WINRT_TYPE_SIGNATURE_CLASS_NAME)
    KotlinProjectionAbiValueKind.Enum ->
        resolvedReturnClassName(binding)?.let {
            CodeBlock.of("%T.enum(%S, %L)", WINRT_TYPE_SIGNATURE_CLASS_NAME, binding.resolvedTypeName, binding.enumUnderlyingType?.let(::abiTypeSignatureForIntegralType) ?: CodeBlock.of("%T.int32()", WINRT_TYPE_SIGNATURE_CLASS_NAME))
        }
    KotlinProjectionAbiValueKind.Struct ->
        nativeStructClassName(binding)?.let {
            val fieldSignatures = binding.structFieldBindings.map { fieldBinding ->
                abiTypeSignature(fieldBinding) ?: return null
            }
            CodeBlock.builder()
                .add("%T.struct(%S", WINRT_TYPE_SIGNATURE_CLASS_NAME, binding.resolvedTypeName)
                .apply {
                    fieldSignatures.forEach { fieldSignature ->
                        add(", %L", fieldSignature)
                    }
                }
                .add(")")
                .build()
        }
    KotlinProjectionAbiValueKind.Object,
    KotlinProjectionAbiValueKind.InspectableReference -> CodeBlock.of("%T.object_()", WINRT_TYPE_SIGNATURE_CLASS_NAME)
    KotlinProjectionAbiValueKind.ProjectedInterface -> {
        val customAbi = customObjectAbi(binding)
        if (customAbi != null) {
            CodeBlock.of("%T.guid(%T(%S))", WINRT_TYPE_SIGNATURE_CLASS_NAME, GUID_CLASS_NAME, customAbi.interfaceId.toString())
        } else if (binding.typeArguments.isNotEmpty()) {
            val resultType = projectionClassName(binding.resolvedTypeName.trim().removeSuffix("?").substringBefore('<'))
            val arguments = binding.typeArguments.map { argument ->
                abiTypeSignature(argument) ?: return null
            }
            CodeBlock.builder()
                .add("%T.parameterizedInterface(%T.Metadata.IID", WINRT_TYPE_SIGNATURE_CLASS_NAME, resultType)
                .apply {
                    arguments.forEach { argument ->
                        add(", %L", argument)
                    }
                }
                .add(")")
                .build()
        } else {
            resolvedReturnClassName(binding)?.let { resultType ->
                CodeBlock.of("%T.guid(%T.Metadata.IID)", WINRT_TYPE_SIGNATURE_CLASS_NAME, resultType)
            }
        }
    }
    KotlinProjectionAbiValueKind.ProjectedRuntimeClass ->
        customObjectAbi(binding)?.let { customAbi ->
            CodeBlock.of(
                "%T.runtimeClass(%S, %T.guid(%T(%S)))",
                WINRT_TYPE_SIGNATURE_CLASS_NAME,
                binding.resolvedTypeName,
                WINRT_TYPE_SIGNATURE_CLASS_NAME,
                GUID_CLASS_NAME,
                customAbi.interfaceId.toString(),
            )
        } ?: binding.interfaceId?.let { defaultInterfaceId ->
            // A WinRT signature is fully determined by metadata. Referencing another
            // projection's Metadata companion here can re-enter that class initializer
            // while the module-wide projection registrar is initializing collection types.
            CodeBlock.of(
                "%T.runtimeClass(%S, %T.guid(%T(%S)))",
                WINRT_TYPE_SIGNATURE_CLASS_NAME,
                binding.resolvedTypeName,
                WINRT_TYPE_SIGNATURE_CLASS_NAME,
                GUID_CLASS_NAME,
                defaultInterfaceId.toString(),
            )
        }
    else -> null
    }
    if (!hoistMetadata || expression == null || binding.kind !in MODULE_COMPOSED_SIGNATURE_KINDS) {
        return expression
    }
    return hoistModuleMetadata(
        identity = binding.moduleMetadataIdentity("type-signature"),
        type = WINRT_TYPE_SIGNATURE_CLASS_NAME,
        initializer = expression,
    )
}

internal fun KotlinProjectionRenderer.collectionInterfaceIdCode(
    binding: KotlinProjectionAbiTypeBinding,
    hoistMetadata: Boolean = false,
): CodeBlock? {
    if (binding.kind !in setOf(
            KotlinProjectionAbiValueKind.MappedIterable,
            KotlinProjectionAbiValueKind.MappedVectorView,
            KotlinProjectionAbiValueKind.MappedVector,
            KotlinProjectionAbiValueKind.MappedMapView,
            KotlinProjectionAbiValueKind.MappedMap,
            KotlinProjectionAbiValueKind.MappedKeyValuePair,
        )
    ) {
        return null
    }
    val typeSignature = abiTypeSignature(binding, hoistMetadata) ?: return null
    val expression = CodeBlock.of(
        "%T.createFromSignature(%L)",
        PARAMETERIZED_INTERFACE_ID_CLASS_NAME,
        typeSignature,
    )
    if (!hoistMetadata) return expression
    return hoistModuleMetadata(
        identity = binding.moduleMetadataIdentity("collection-interface-id"),
        type = GUID_CLASS_NAME,
        initializer = expression,
    )
}

private val MODULE_COMPOSED_SIGNATURE_KINDS = setOf(
    KotlinProjectionAbiValueKind.MappedIterable,
    KotlinProjectionAbiValueKind.MappedVectorView,
    KotlinProjectionAbiValueKind.MappedVector,
    KotlinProjectionAbiValueKind.MappedMapView,
    KotlinProjectionAbiValueKind.MappedMap,
    KotlinProjectionAbiValueKind.MappedKeyValuePair,
    KotlinProjectionAbiValueKind.MappedAsyncAction,
    KotlinProjectionAbiValueKind.MappedAsyncActionWithProgress,
    KotlinProjectionAbiValueKind.MappedAsyncOperation,
    KotlinProjectionAbiValueKind.MappedAsyncOperationWithProgress,
    KotlinProjectionAbiValueKind.Reference,
    KotlinProjectionAbiValueKind.ReferenceArray,
    KotlinProjectionAbiValueKind.Enum,
    KotlinProjectionAbiValueKind.Struct,
    KotlinProjectionAbiValueKind.ProjectedInterface,
    KotlinProjectionAbiValueKind.ProjectedRuntimeClass,
)

internal fun KotlinProjectionRenderer.referenceTypeSignatureCode(
    binding: KotlinProjectionAbiTypeBinding,
): CodeBlock? {
    val genericInterfaceId = binding.interfaceId ?: return null
    val elementSignature = binding.typeArguments.singleOrNull()?.let { abiTypeSignature(it) } ?: return null
    return CodeBlock.of(
        "%T.parameterizedInterface(%T(%S), %L)",
        WINRT_TYPE_SIGNATURE_CLASS_NAME,
        GUID_CLASS_NAME,
        genericInterfaceId.toString(),
        elementSignature,
    )
}

internal fun KotlinProjectionRenderer.referenceInterfaceIdCode(
    binding: KotlinProjectionAbiTypeBinding,
    hoistMetadata: Boolean = false,
): CodeBlock? {
    val genericInterfaceId = binding.interfaceId ?: return null
    val elementSignature = binding.typeArguments.singleOrNull()?.let { abiTypeSignature(it) } ?: return null
    val expression = CodeBlock.of(
        "%T.createFromParameterizedInterface(%T(%S), %L)",
        PARAMETERIZED_INTERFACE_ID_CLASS_NAME,
        GUID_CLASS_NAME,
        genericInterfaceId.toString(),
        elementSignature,
    )
    if (!hoistMetadata) return expression
    return hoistModuleMetadata(
        identity = binding.moduleMetadataIdentity("parameterized-interface-id"),
        type = GUID_CLASS_NAME,
        initializer = expression,
    )
}

internal fun KotlinProjectionRenderer.abiResultAllocationForAsyncOperationResult(
    resultBinding: KotlinProjectionAbiTypeBinding,
    scopeName: String,
): CodeBlock? = when {
    customObjectAbi(resultBinding) != null -> CodeBlock.of("%T.allocatePointerSlot(%L)", PLATFORM_ABI_CLASS_NAME, scopeName)
    else -> when (resultBinding.kind) {
    KotlinProjectionAbiValueKind.String -> CodeBlock.of("%T.allocatePointerSlot(%L)", PLATFORM_ABI_CLASS_NAME, scopeName)
    KotlinProjectionAbiValueKind.Boolean -> CodeBlock.of("%T.allocateInt8Slot(%L)", PLATFORM_ABI_CLASS_NAME, scopeName)
    KotlinProjectionAbiValueKind.Int8,
    KotlinProjectionAbiValueKind.UInt8 -> CodeBlock.of("%T.allocateInt8Slot(%L)", PLATFORM_ABI_CLASS_NAME, scopeName)
    KotlinProjectionAbiValueKind.Int16,
    KotlinProjectionAbiValueKind.UInt16 -> CodeBlock.of("%T.allocateBytes(%L, 2)", PLATFORM_ABI_CLASS_NAME, scopeName)
    KotlinProjectionAbiValueKind.Int32,
    KotlinProjectionAbiValueKind.UInt32 -> CodeBlock.of("%T.allocateInt32Slot(%L)", PLATFORM_ABI_CLASS_NAME, scopeName)
    KotlinProjectionAbiValueKind.Int64,
    KotlinProjectionAbiValueKind.UInt64 -> CodeBlock.of("%T.allocateInt64Slot(%L)", PLATFORM_ABI_CLASS_NAME, scopeName)
    KotlinProjectionAbiValueKind.Float -> CodeBlock.of("%T.allocateBytes(%L, 4)", PLATFORM_ABI_CLASS_NAME, scopeName)
    KotlinProjectionAbiValueKind.Double -> CodeBlock.of("%T.allocateDoubleSlot(%L)", PLATFORM_ABI_CLASS_NAME, scopeName)
    KotlinProjectionAbiValueKind.Char16 -> CodeBlock.of("%T.allocateBytes(%L, 2)", PLATFORM_ABI_CLASS_NAME, scopeName)
    KotlinProjectionAbiValueKind.GuidValue -> CodeBlock.of("%T.allocateBytes(%L, %T.BYTE_SIZE.toLong())", PLATFORM_ABI_CLASS_NAME, scopeName, GUID_CLASS_NAME)
    KotlinProjectionAbiValueKind.Enum -> bindingAllocationForAsyncEnum(resultBinding, scopeName)
    KotlinProjectionAbiValueKind.Struct ->
        nativeStructClassName(resultBinding)?.let { resultType ->
            CodeBlock.of("%T.allocateBytes(%L, %T.Metadata.layout.sizeBytes)", PLATFORM_ABI_CLASS_NAME, scopeName, resultType)
        }
    KotlinProjectionAbiValueKind.MappedIterable,
    KotlinProjectionAbiValueKind.MappedVector,
    KotlinProjectionAbiValueKind.MappedMap,
    KotlinProjectionAbiValueKind.MappedVectorView,
    KotlinProjectionAbiValueKind.MappedMapView -> CodeBlock.of("%T.allocatePointerSlot(%L)", PLATFORM_ABI_CLASS_NAME, scopeName)
    KotlinProjectionAbiValueKind.ProjectedInterface,
    KotlinProjectionAbiValueKind.ProjectedRuntimeClass,
    KotlinProjectionAbiValueKind.Object,
    KotlinProjectionAbiValueKind.UnknownReference,
    KotlinProjectionAbiValueKind.InspectableReference,
    KotlinProjectionAbiValueKind.Reference,
    KotlinProjectionAbiValueKind.ReferenceArray -> CodeBlock.of("%T.allocatePointerSlot(%L)", PLATFORM_ABI_CLASS_NAME, scopeName)
    else -> null
    }
}

internal fun KotlinProjectionRenderer.bindingAllocationForAsyncEnum(
    resultBinding: KotlinProjectionAbiTypeBinding,
    scopeName: String,
): CodeBlock? = resultBinding.enumUnderlyingType?.let { integralResultSlotAllocation(it, scopeName) }

internal fun KotlinProjectionRenderer.abiTypeSignatureForIntegralType(type: WinRTIntegralType): CodeBlock =
    integralTypeSignatureCode(type)

internal fun KotlinProjectionRenderer.asyncOperationResultReadbackExpression(
    resultBinding: KotlinProjectionAbiTypeBinding,
    hoistMetadata: Boolean = false,
): CodeBlock? = customObjectAsyncOperationResultReadbackExpression(resultBinding) ?: when (resultBinding.kind) {
    KotlinProjectionAbiValueKind.String ->
        CodeBlock.of(
            "run {\nval __operationResultString = %T.fromHandle(%T.readPointer(__operationResultOut), owner = true)\n__operationResultString.use { value -> value.toKString() }\n}",
            HSTRING_CLASS_NAME,
            PLATFORM_ABI_CLASS_NAME,
        )
    KotlinProjectionAbiValueKind.Boolean ->
        CodeBlock.of("%T.readInt8(__operationResultOut).toInt() != 0", PLATFORM_ABI_CLASS_NAME)
    KotlinProjectionAbiValueKind.Int8 ->
        CodeBlock.of("%T.readInt8(__operationResultOut)", PLATFORM_ABI_CLASS_NAME)
    KotlinProjectionAbiValueKind.UInt8 ->
        CodeBlock.of("%T.readInt8(__operationResultOut).toUByte()", PLATFORM_ABI_CLASS_NAME)
    KotlinProjectionAbiValueKind.Int16 ->
        CodeBlock.of("%T.readInt16(__operationResultOut)", PLATFORM_ABI_CLASS_NAME)
    KotlinProjectionAbiValueKind.UInt16 ->
        CodeBlock.of("%T.readInt16(__operationResultOut).toUShort()", PLATFORM_ABI_CLASS_NAME)
    KotlinProjectionAbiValueKind.Int32 ->
        CodeBlock.of("%T.readInt32(__operationResultOut)", PLATFORM_ABI_CLASS_NAME)
    KotlinProjectionAbiValueKind.UInt32 ->
        CodeBlock.of("%T.readInt32(__operationResultOut).toUInt()", PLATFORM_ABI_CLASS_NAME)
    KotlinProjectionAbiValueKind.Int64 ->
        CodeBlock.of("%T.readInt64(__operationResultOut)", PLATFORM_ABI_CLASS_NAME)
    KotlinProjectionAbiValueKind.UInt64 ->
        CodeBlock.of("%T.readInt64(__operationResultOut).toULong()", PLATFORM_ABI_CLASS_NAME)
    KotlinProjectionAbiValueKind.Float ->
        CodeBlock.of("%T.readFloat(__operationResultOut)", PLATFORM_ABI_CLASS_NAME)
    KotlinProjectionAbiValueKind.Double ->
        CodeBlock.of("%T.readDouble(__operationResultOut)", PLATFORM_ABI_CLASS_NAME)
    KotlinProjectionAbiValueKind.Char16 ->
        CodeBlock.of("%T.readChar16(__operationResultOut)", PLATFORM_ABI_CLASS_NAME)
    KotlinProjectionAbiValueKind.GuidValue ->
        CodeBlock.of("%T.readGuid(__operationResultOut)", PLATFORM_ABI_CLASS_NAME)
    KotlinProjectionAbiValueKind.Enum ->
        asyncEnumResultReadbackExpression(resultBinding)
    KotlinProjectionAbiValueKind.Struct ->
        nativeStructClassName(resultBinding)?.let { resultType ->
            CodeBlock.of("%T.Metadata.fromAbi(__operationResultOut)", resultType)
        }
    KotlinProjectionAbiValueKind.MappedIterable,
    KotlinProjectionAbiValueKind.MappedVectorView,
    KotlinProjectionAbiValueKind.MappedMapView,
    KotlinProjectionAbiValueKind.MappedVector,
    KotlinProjectionAbiValueKind.MappedMap ->
        asyncMappedCollectionResultReadbackExpression(resultBinding, hoistMetadata)
    KotlinProjectionAbiValueKind.Reference ->
        referenceReadbackExpression(resultBinding, WINRT_REFERENCE_PROJECTION_CLASS_NAME, "__operationResultOut", hoistMetadata)
    KotlinProjectionAbiValueKind.ReferenceArray ->
        referenceReadbackExpression(resultBinding, WINRT_REFERENCE_ARRAY_PROJECTION_CLASS_NAME, "__operationResultOut", hoistMetadata)
    KotlinProjectionAbiValueKind.Object ->
        CodeBlock.of(
            "%T.fromAbi(%T.readPointer(__operationResultOut))",
            WINRT_OBJECT_MARSHALLER_CLASS_NAME,
            PLATFORM_ABI_CLASS_NAME,
        )
    KotlinProjectionAbiValueKind.InspectableReference ->
        CodeBlock.of(
            "run {\nval __operationResultRef = %T((%T.readPointer(__operationResultOut)).asRawComPtr())\nval __operationInspectable = try {\n__operationResultRef.asInspectable()\n} finally {\n__operationResultRef.close()\n}\n__operationInspectable\n}",
            IUNKNOWN_REFERENCE_CLASS_NAME,
            PLATFORM_ABI_CLASS_NAME,
        )
    KotlinProjectionAbiValueKind.UnknownReference ->
        CodeBlock.of(
            "%T((%T.readPointer(__operationResultOut)).asRawComPtr())",
            IUNKNOWN_REFERENCE_CLASS_NAME,
            PLATFORM_ABI_CLASS_NAME,
        )
    KotlinProjectionAbiValueKind.ProjectedInterface ->
        resolvedReturnClassName(resultBinding)?.let { resultType ->
            val nullReadback = asyncNullResultReadbackExpression(resultBinding, "__operationResultPointer")
            CodeBlock.of(
                "run {\nval __operationResultPointer = %T.readPointer(__operationResultOut)\n%L%T.Metadata.wrap(%T(__operationResultPointer.asRawComPtr()))\n}",
                PLATFORM_ABI_CLASS_NAME,
                nullReadback,
                resultType,
                IUNKNOWN_REFERENCE_CLASS_NAME,
            )
        }
    KotlinProjectionAbiValueKind.ProjectedRuntimeClass ->
        resolvedReturnClassName(resultBinding)?.let { resultType ->
            val nullReadback = asyncNullResultBranchExpression(resultBinding)
            CodeBlock.of(
                "run {\nval __operationResultPointer = %T.readPointer(__operationResultOut)\nif (%T.isNull(__operationResultPointer)) %L else {\nval __operationResultRef = %T(__operationResultPointer.asRawComPtr())\nval __operationInspectable = try {\n__operationResultRef.asInspectable()\n} finally {\n__operationResultRef.close()\n}\n%T.Metadata.wrap(__operationInspectable)\n}\n}",
                PLATFORM_ABI_CLASS_NAME,
                PLATFORM_ABI_CLASS_NAME,
                nullReadback,
                IUNKNOWN_REFERENCE_CLASS_NAME,
                resultType,
            )
        }
    else -> null
    }

private fun asyncNullResultBranchExpression(
    binding: KotlinProjectionAbiTypeBinding,
): CodeBlock =
    if (binding.isNullableAbiReturn) {
        CodeBlock.of("null")
    } else {
        CodeBlock.of("error(%S)", "WINRT_E_NULL_ABI_RETURN")
    }

private fun asyncNullResultReadbackExpression(
    binding: KotlinProjectionAbiTypeBinding,
    pointerName: String,
): CodeBlock =
    if (binding.isNullableAbiReturn) {
        CodeBlock.of("if (%T.isNull(%L)) null else ", PLATFORM_ABI_CLASS_NAME, pointerName)
    } else {
        CodeBlock.of(
            "if (%T.isNull(%L)) error(%S) else ",
            PLATFORM_ABI_CLASS_NAME,
            pointerName,
            "WINRT_E_NULL_ABI_RETURN",
        )
    }

internal fun KotlinProjectionRenderer.customObjectAsyncOperationResultReadbackExpression(
    resultBinding: KotlinProjectionAbiTypeBinding,
): CodeBlock? {
    val customAbi = customObjectAbi(resultBinding) ?: return null
    val projectedType = resolveTypeName(resultBinding.resolvedTypeName)
    val projectedClassLiteralType = projectedType.copy(nullable = false)
    val nullReadback = if (resultBinding.isNullableAbiReturn) {
        CodeBlock.of("if (%T.isNull(__operationResultPointer)) null else ", PLATFORM_ABI_CLASS_NAME)
    } else {
        CodeBlock.of(
            "if (%T.isNull(__operationResultPointer)) error(%S) else ",
            PLATFORM_ABI_CLASS_NAME,
            "WINRT_E_NULL_ASYNC_ABI_RESULT",
        )
    }
    val readback = if (customAbi.fromAbiFunctionName == "objectFromAbi") {
        CodeBlock.of(
            "%T.%L(__operationResultPointer, %T(%S, %T(%S)), %T::class) ?: error(%S)",
            WINRT_SYSTEM_PROJECTION_MARSHALERS_CLASS_NAME,
            customAbi.fromAbiFunctionName,
            WINRT_TYPE_HANDLE_CLASS_NAME,
            customAbi.typeHandleName,
            GUID_CLASS_NAME,
            customAbi.interfaceId.toString(),
            projectedType,
            "WINRT_E_NULL_ASYNC_PROJECTED_RESULT",
        )
    } else {
        CodeBlock.of(
            "%T.%L(__operationResultPointer) ?: error(%S)",
            WINRT_SYSTEM_PROJECTION_MARSHALERS_CLASS_NAME,
            customAbi.fromAbiFunctionName,
            "WINRT_E_NULL_ASYNC_PROJECTED_RESULT",
        )
    }
    return CodeBlock.of(
        "run {\nval __operationResultPointer = %T.readPointer(__operationResultOut)\n%L%L\n}",
        PLATFORM_ABI_CLASS_NAME,
        nullReadback,
        readback,
    )
}

internal fun KotlinProjectionRenderer.asyncMappedCollectionResultReadbackExpression(
    resultBinding: KotlinProjectionAbiTypeBinding,
    hoistMetadata: Boolean = false,
): CodeBlock? {
    val expression = asyncNonNullMappedCollectionResultReadbackExpression(resultBinding, hoistMetadata) ?: return null
    return if (resultBinding.isNullableAbiReturn) {
        CodeBlock.of("if (%T.isNull(%T.readPointer(__operationResultOut))) null else %L",
            PLATFORM_ABI_CLASS_NAME, PLATFORM_ABI_CLASS_NAME, expression)
    } else expression
}

private fun KotlinProjectionRenderer.asyncNonNullMappedCollectionResultReadbackExpression(
    resultBinding: KotlinProjectionAbiTypeBinding,
    hoistMetadata: Boolean,
): CodeBlock? {
    readOnlyCollectionBindingForReturn(resultBinding)?.let { binding ->
        asyncRuntimeReadOnlyCollectionResultReadback(binding, hoistMetadata)?.let { return it }
        return CodeBlock.of(
            "run {\nval __collectionRef = %T((%T.readPointer(__operationResultOut)).asRawComPtr())\n%L}\n",
            IUNKNOWN_REFERENCE_CLASS_NAME,
            PLATFORM_ABI_CLASS_NAME,
            renderReadOnlyCollectionDelegateInitializer(binding),
        )
    }
    mutableCollectionBindingForReturn(resultBinding)?.let { binding ->
        asyncRuntimeMutableCollectionResultReadback(binding, hoistMetadata)?.let { return it }
        return CodeBlock.of(
            "run {\nval __collectionRef = %T((%T.readPointer(__operationResultOut)).asRawComPtr())\n%L}\n",
            IUNKNOWN_REFERENCE_CLASS_NAME,
            PLATFORM_ABI_CLASS_NAME,
            renderMutableCollectionDelegateInitializer(binding),
        )
    }
    return null
}

private fun KotlinProjectionRenderer.asyncRuntimeReadOnlyCollectionResultReadback(
    binding: KotlinProjectionReadOnlyCollectionBinding,
    hoistMetadata: Boolean,
): CodeBlock? =
    when (binding.kind) {
        KotlinProjectionReadOnlyCollectionKind.Iterable -> {
            val elementAdapter = collectionReferenceAdapterCode(requireNotNull(binding.elementBinding), hoistMetadata) ?: return null
            CodeBlock.of(
                "run {\nval __collectionPointer = %T.readPointer(__operationResultOut)\n%T.fromAbi(__collectionPointer, %L) ?: error(%S)\n}",
                PLATFORM_ABI_CLASS_NAME,
                WINRT_ITERABLE_PROJECTION_CLASS_NAME,
                elementAdapter,
                "WINRT_E_NULL_ABI_RETURN",
            )
        }
        KotlinProjectionReadOnlyCollectionKind.VectorView -> {
            val elementAdapter = collectionReferenceAdapterCode(requireNotNull(binding.elementBinding), hoistMetadata) ?: return null
            CodeBlock.of(
                "run {\nval __collectionPointer = %T.readPointer(__operationResultOut)\n%T.fromAbi(__collectionPointer, %L) ?: error(%S)\n}",
                PLATFORM_ABI_CLASS_NAME,
                WINRT_READ_ONLY_LIST_PROJECTION_CLASS_NAME,
                elementAdapter,
                "WINRT_E_NULL_ABI_RETURN",
            )
        }
        KotlinProjectionReadOnlyCollectionKind.MapView -> {
            val arguments = closedMapProjectionArguments(
                WinRTCollectionInterfaceIds.iMapView, requireNotNull(binding.keyBinding), requireNotNull(binding.valueBinding), hoistMetadata,
            ) ?: return null
            CodeBlock.of(
                "run {\nval __collectionPointer = %T.readPointer(__operationResultOut)\n%T.fromAbi(__collectionPointer, %L) ?: error(%S)\n}",
                PLATFORM_ABI_CLASS_NAME,
                WINRT_READ_ONLY_DICTIONARY_PROJECTION_CLASS_NAME,
                arguments,
                "WINRT_E_NULL_ABI_RETURN",
            )
        }
    }

private fun KotlinProjectionRenderer.asyncRuntimeMutableCollectionResultReadback(
    binding: KotlinProjectionMutableCollectionBinding,
    hoistMetadata: Boolean,
): CodeBlock? =
    when (binding.kind) {
        KotlinProjectionMutableCollectionKind.Vector -> {
            val elementAdapter = collectionReferenceAdapterCode(requireNotNull(binding.elementBinding), hoistMetadata) ?: return null
            CodeBlock.of(
                "run {\nval __collectionPointer = %T.readPointer(__operationResultOut)\n%T.fromAbi(__collectionPointer, %L) ?: error(%S)\n}",
                PLATFORM_ABI_CLASS_NAME,
                WINRT_LIST_PROJECTION_CLASS_NAME,
                elementAdapter,
                "WINRT_E_NULL_ABI_RETURN",
            )
        }
        KotlinProjectionMutableCollectionKind.Map -> {
            val arguments = closedMapProjectionArguments(
                WinRTCollectionInterfaceIds.iMap, requireNotNull(binding.keyBinding), requireNotNull(binding.valueBinding), hoistMetadata,
            ) ?: return null
            CodeBlock.of(
                "run {\nval __collectionPointer = %T.readPointer(__operationResultOut)\n%T.fromAbi(__collectionPointer, %L) ?: error(%S)\n}",
                PLATFORM_ABI_CLASS_NAME,
                WINRT_DICTIONARY_PROJECTION_CLASS_NAME,
                arguments,
                "WINRT_E_NULL_ABI_RETURN",
            )
        }
    }

internal fun KotlinProjectionRenderer.asyncEnumResultReadbackExpression(
    resultBinding: KotlinProjectionAbiTypeBinding,
): CodeBlock? {
    val enumType = resolvedReturnClassName(resultBinding) ?: return null
    val readback = integralPlatformReadExpression(resultBinding.enumUnderlyingType ?: return null, CodeBlock.of("__operationResultOut"))
    return CodeBlock.of("%T.Metadata.fromAbi(%L)", enumType, readback)
}

internal fun KotlinProjectionRenderer.mappedCollectionReturnReadback(
    returnBinding: KotlinProjectionAbiTypeBinding,
): CodeBlock? {
    readOnlyCollectionBindingForReturn(returnBinding)?.let { binding ->
        renderStringReadOnlyListReturnReadback(binding)?.let { return it }
        renderRuntimeReadOnlyCollectionReturnReadback(binding)?.let { return it }
        return CodeBlock.of(
            "val __collectionRef = %T((%T.readPointer(__resultOut)).asRawComPtr())\nreturn %L\n",
            IUNKNOWN_REFERENCE_CLASS_NAME,
            PLATFORM_ABI_CLASS_NAME,
            renderReadOnlyCollectionDelegateInitializer(binding),
        )
    }
    mutableCollectionBindingForReturn(returnBinding)?.let { binding ->
        renderStringMutableListReturnReadback(binding)?.let { return it }
        renderRuntimeMutableCollectionReturnReadback(binding)?.let { return it }
        return CodeBlock.of(
            "val __collectionRef = %T((%T.readPointer(__resultOut)).asRawComPtr())\nreturn %L\n",
            IUNKNOWN_REFERENCE_CLASS_NAME,
            PLATFORM_ABI_CLASS_NAME,
            renderMutableCollectionDelegateInitializer(binding),
        )
    }
    return null
}

private fun KotlinProjectionRenderer.renderRuntimeMutableCollectionReturnReadback(
    binding: KotlinProjectionMutableCollectionBinding,
): CodeBlock? =
    when (binding.kind) {
        KotlinProjectionMutableCollectionKind.Vector -> {
            val elementAdapter = collectionReferenceAdapterCode(requireNotNull(binding.elementBinding)) ?: return null
            CodeBlock.of(
                "val __collectionPointer = %T.readPointer(__resultOut)\nval __collection = %T.fromAbi(__collectionPointer, %L)\nreturn __collection ?: error(%S)\n",
                PLATFORM_ABI_CLASS_NAME,
                WINRT_LIST_PROJECTION_CLASS_NAME,
                elementAdapter,
                "WINRT_E_NULL_ABI_RETURN",
            )
        }
        KotlinProjectionMutableCollectionKind.Map -> {
            val arguments = closedMapProjectionArguments(
                WinRTCollectionInterfaceIds.iMap, requireNotNull(binding.keyBinding), requireNotNull(binding.valueBinding),
            ) ?: return null
            CodeBlock.of(
                "val __collectionPointer = %T.readPointer(__resultOut)\nval __collection = %T.fromAbi(__collectionPointer, %L)\nreturn __collection ?: error(%S)\n",
                PLATFORM_ABI_CLASS_NAME,
                WINRT_DICTIONARY_PROJECTION_CLASS_NAME,
                arguments,
                "WINRT_E_NULL_ABI_RETURN",
            )
        }
    }

private fun KotlinProjectionRenderer.renderRuntimeReadOnlyCollectionReturnReadback(
    binding: KotlinProjectionReadOnlyCollectionBinding,
): CodeBlock? =
    when (binding.kind) {
        KotlinProjectionReadOnlyCollectionKind.Iterable -> {
            val elementAdapter = collectionReferenceAdapterCode(requireNotNull(binding.elementBinding)) ?: return null
            CodeBlock.of(
                "val __collectionPointer = %T.readPointer(__resultOut)\nval __collection = %T.fromAbi(__collectionPointer, %L)\nreturn __collection ?: error(%S)\n",
                PLATFORM_ABI_CLASS_NAME,
                WINRT_ITERABLE_PROJECTION_CLASS_NAME,
                elementAdapter,
                "WINRT_E_NULL_ABI_RETURN",
            )
        }
        KotlinProjectionReadOnlyCollectionKind.VectorView -> {
            val elementAdapter = collectionReferenceAdapterCode(requireNotNull(binding.elementBinding)) ?: return null
            CodeBlock.of(
                "val __collectionPointer = %T.readPointer(__resultOut)\nval __collection = %T.fromAbi(__collectionPointer, %L)\nreturn __collection ?: error(%S)\n",
                PLATFORM_ABI_CLASS_NAME,
                WINRT_READ_ONLY_LIST_PROJECTION_CLASS_NAME,
                elementAdapter,
                "WINRT_E_NULL_ABI_RETURN",
            )
        }
        KotlinProjectionReadOnlyCollectionKind.MapView -> {
            val arguments = closedMapProjectionArguments(
                WinRTCollectionInterfaceIds.iMapView, requireNotNull(binding.keyBinding), requireNotNull(binding.valueBinding),
            ) ?: return null
            CodeBlock.of(
                "val __collectionPointer = %T.readPointer(__resultOut)\nval __collection = %T.fromAbi(__collectionPointer, %L)\nreturn __collection ?: error(%S)\n",
                PLATFORM_ABI_CLASS_NAME,
                WINRT_READ_ONLY_DICTIONARY_PROJECTION_CLASS_NAME,
                arguments,
                "WINRT_E_NULL_ABI_RETURN",
            )
        }
    }

private fun renderStringMutableListReturnReadback(
    binding: KotlinProjectionMutableCollectionBinding,
): CodeBlock? {
    if (
        binding.kind != KotlinProjectionMutableCollectionKind.Vector ||
        binding.elementBinding?.kind != KotlinProjectionAbiValueKind.String
    ) {
        return null
    }
    return CodeBlock.of(
        "val __collectionPointer = %T.readPointer(__resultOut)\nreturn %T.fromAbi(__collectionPointer, %T.string) ?: error(%S)\n",
        PLATFORM_ABI_CLASS_NAME,
        WINRT_LIST_PROJECTION_CLASS_NAME,
        WINRT_REFERENCE_VALUE_ADAPTERS_CLASS_NAME,
        "WINRT_E_NULL_ABI_RETURN",
    )
}

private fun renderStringReadOnlyListReturnReadback(
    binding: KotlinProjectionReadOnlyCollectionBinding,
): CodeBlock? {
    if (
        binding.kind != KotlinProjectionReadOnlyCollectionKind.VectorView ||
        binding.elementBinding?.kind != KotlinProjectionAbiValueKind.String
    ) {
        return null
    }
    return CodeBlock.of(
        "val __collectionPointer = %T.readPointer(__resultOut)\nreturn %T.fromAbi(__collectionPointer, %T.string) ?: error(%S)\n",
        PLATFORM_ABI_CLASS_NAME,
        WINRT_READ_ONLY_LIST_PROJECTION_CLASS_NAME,
        WINRT_REFERENCE_VALUE_ADAPTERS_CLASS_NAME,
        "WINRT_E_NULL_ABI_RETURN",
    )
}

internal fun KotlinProjectionRenderer.observableVectorReturnReadback(
    returnBinding: KotlinProjectionAbiTypeBinding,
): CodeBlock? {
    if (returnBinding.resolvedTypeName != "Windows.Foundation.Collections.IObservableVector") {
        return null
    }
    val elementBinding = returnBinding.typeArguments.singleOrNull() ?: return null
    val binding = createMutableCollectionBindingPlan(
        collectionKind = KotlinProjectionMutableCollectionKind.Vector,
        ownerInterfaceQualifiedName = returnBinding.typeName,
        ownerCachePropertyName = "__collectionRef",
        slotInterfaceQualifiedName = "Windows.Foundation.Collections.IVector",
        delegatePropertyName = "__observableVectorList",
        typeArguments = listOf(elementBinding),
        errorContext = returnBinding.typeName,
        requireSupportedBinding = true,
        bindingLocationLabel = "return",
    ) ?: return null
    val elementType = resolveValueTypeName(elementBinding)
    val observableVectorType = resolveValueTypeName(returnBinding).copy(nullable = false)
    val vectorChangedHandlerType = projectionClassName("Windows.Foundation.Collections.VectorChangedEventHandler")
        .parameterizedBy(elementType)
    val vectorChangedEventType = WINRT_EVENT_CLASS_NAME.parameterizedBy(vectorChangedHandlerType)
    val eventSourceType = WINRT_EVENT_SOURCE_CLASS_NAME.parameterizedBy(vectorChangedHandlerType)
    return CodeBlock.of(
        """
        val __collectionRef = %T((%T.readPointer(__resultOut)).asRawComPtr())
        val __observableVectorList = %L
        return object : %T, %T by __observableVectorList, %T {
            override val nativeObject: %T
                get() = __collectionRef

            override val vectorChanged: %T by %M({
                val __eventSource = %T.%L(__collectionRef, %T.Metadata.VECTORCHANGED_ADD_SLOT) as? %T
                __eventSource?.let { %T.fromEventSource(it) } ?: error(%S)
            })

            override fun addVectorChanged(handler: %T): %T =
                vectorChanged.add(handler)

            override fun removeVectorChanged(token: %T) {
                vectorChanged.remove(token)
            }
        }
        """.trimIndent() + "\n",
        IUNKNOWN_REFERENCE_CLASS_NAME,
        PLATFORM_ABI_CLASS_NAME,
        renderMutableCollectionDelegateInitializer(binding),
        observableVectorType,
        MUTABLE_LIST_CLASS_NAME.parameterizedBy(elementType),
        IWINRT_OBJECT_CLASS_NAME,
        COM_OBJECT_REFERENCE_CLASS_NAME,
        vectorChangedEventType,
        WINRT_PROJECTION_LAZY_FUNCTION_NAME,
        ClassName(
            WINRT_EVENT_PROJECTION_HELPERS_CLASS_NAME.packageName,
            eventSourceOwnerHelperName(
                ownerType = "Windows.Foundation.Collections.IObservableVector",
                eventType = "Windows.Foundation.Collections.VectorChangedEventHandler<${elementBinding.resolvedTypeName}>",
                supportOwnerIdentity = supportOwnerIdentity,
            ),
        ),
        eventSourceCreateFunctionName(
            eventType = "Windows.Foundation.Collections.VectorChangedEventHandler<${elementBinding.resolvedTypeName}>",
            ownerType = "Windows.Foundation.Collections.IObservableVector",
        ),
        projectionClassName("Windows.Foundation.Collections.IObservableVector"),
        eventSourceType,
        WINRT_EVENT_CLASS_NAME,
        "Event source VectorChanged is not registered.",
        vectorChangedHandlerType,
        EVENT_REGISTRATION_TOKEN_CLASS_NAME,
        EVENT_REGISTRATION_TOKEN_CLASS_NAME,
    )
}

internal fun KotlinProjectionRenderer.readOnlyCollectionBindingForReturn(
    returnBinding: KotlinProjectionAbiTypeBinding,
): KotlinProjectionReadOnlyCollectionBinding? {
    val mappedType = mappedTypeByAbiKind(returnBinding.kind) ?: return null
    val collectionKind = mappedType.readOnlyCollectionKind ?: return null
    return createReadOnlyCollectionBindingPlan(
        collectionKind = collectionKind,
        ownerInterfaceQualifiedName = returnBinding.typeName,
        ownerCachePropertyName = "__collectionRef",
        slotInterfaceQualifiedName = returnBinding.resolvedTypeName,
        delegatePropertyName = collectionKind.returnDelegatePropertyName(),
        typeArguments = returnBinding.typeArguments,
        errorContext = returnBinding.typeName,
        requireSupportedBinding = true,
        bindingLocationLabel = "return",
    )
}

internal fun KotlinProjectionRenderer.mutableCollectionBindingForReturn(
    returnBinding: KotlinProjectionAbiTypeBinding,
): KotlinProjectionMutableCollectionBinding? {
    val mappedType = mappedTypeByAbiKind(returnBinding.kind) ?: return null
    val collectionKind = mappedType.mutableCollectionKind ?: return null
    return createMutableCollectionBindingPlan(
        collectionKind = collectionKind,
        ownerInterfaceQualifiedName = returnBinding.typeName,
        ownerCachePropertyName = "__collectionRef",
        slotInterfaceQualifiedName = returnBinding.resolvedTypeName,
        delegatePropertyName = collectionKind.returnDelegatePropertyName(),
        typeArguments = returnBinding.typeArguments,
        errorContext = returnBinding.typeName,
        requireSupportedBinding = true,
        bindingLocationLabel = "return",
    )
}

internal fun KotlinProjectionRenderer.collectionReferenceAdapterCode(
    typeBinding: KotlinProjectionAbiTypeBinding,
    hoistMetadata: Boolean = false,
): CodeBlock? {
    fun hoistAdapter(
        projectedType: TypeName,
        expression: CodeBlock,
    ): CodeBlock {
        val nullable = typeBinding.isNullableAbiTypeName && !projectedType.isNullable
        val adapterExpression = if (nullable) {
            CodeBlock.of("%T.nullableReference(%L)", WINRT_REFERENCE_VALUE_ADAPTERS_CLASS_NAME, expression)
        } else expression
        if (!hoistMetadata) return adapterExpression
        return hoistModuleMetadata(
            identity = typeBinding.moduleMetadataIdentity("reference-adapter"),
            type = WINRT_REFERENCE_VALUE_ADAPTER_CLASS_NAME.parameterizedBy(projectedType.copy(nullable = nullable || projectedType.isNullable)),
            initializer = adapterExpression,
        )
    }

    if (typeBinding.kind == KotlinProjectionAbiValueKind.String) {
        return CodeBlock.of("%T.string", WINRT_REFERENCE_VALUE_ADAPTERS_CLASS_NAME)
    }
    if (typeBinding.kind == KotlinProjectionAbiValueKind.Object) {
        return CodeBlock.of("%T.object_", WINRT_REFERENCE_VALUE_ADAPTERS_CLASS_NAME)
    }
    if (typeBinding.kind == KotlinProjectionAbiValueKind.InspectableReference) {
        return CodeBlock.of("%T.inspectable", WINRT_REFERENCE_VALUE_ADAPTERS_CLASS_NAME)
    }
    val mapped = mappedTypeByAbiKind(typeBinding.kind)?.callSiteAdapter
    if (mapped?.collectionReferenceAdapterFunction != null) {
        if (typeBinding.typeArguments.size != mapped.inputTypeArgumentAdapterCount) return null
        val factory = CodeBlock.builder()
            .add("%T.%N(%S", requireNotNull(mapped.runtimeProjectionClassName),
                mapped.collectionReferenceAdapterFunction, typeBinding.typeName.trim().removeSuffix("?"))
        for (argument in typeBinding.typeArguments) {
            factory.add(", %L", collectionReferenceAdapterCode(argument, hoistMetadata) ?: return null)
        }
        return hoistAdapter(mappedCollectionProjectedType(typeBinding), factory.add(")").build())
    }
    if (typeBinding.kind == KotlinProjectionAbiValueKind.MappedKeyValuePair && typeBinding.typeArguments.size == 2) {
        val keyAdapter = collectionReferenceAdapterCode(typeBinding.typeArguments[0], hoistMetadata = false) ?: return null
        val valueAdapter = collectionReferenceAdapterCode(typeBinding.typeArguments[1], hoistMetadata = false) ?: return null
        val projectedType = mappedCollectionProjectedType(typeBinding)
        return hoistAdapter(
            projectedType,
            CodeBlock.of("%M(%L, %L)", WINRT_KEY_VALUE_PAIR_ADAPTER_FUNCTION_NAME, keyAdapter, valueAdapter),
        )
    }
    if (typeBinding.kind == KotlinProjectionAbiValueKind.GuidValue ||
        winRTFundamentalTypeForName(typeBinding.typeName)?.isWinRTValueType == true
    ) {
        val projectedType = resolveValueTypeName(typeBinding).copy(nullable = false)
        val typeSignature = abiTypeSignature(typeBinding, hoistMetadata) ?: return null
        return hoistAdapter(projectedType, CodeBlock.of(
            "%T.valueType(%T::class, %S, %L)",
            WINRT_REFERENCE_VALUE_ADAPTERS_CLASS_NAME,
            projectedType,
            typeBinding.typeName.trim().removeSuffix("?"),
            typeSignature,
        ))
    }
    if (typeBinding.kind == KotlinProjectionAbiValueKind.Enum) {
        val projectedType = resolveValueTypeName(typeBinding).copy(nullable = false)
        val typeSignature = abiTypeSignature(typeBinding, hoistMetadata) ?: return null
        return hoistAdapter(projectedType, CodeBlock.of(
            "%T.valueType(%T::class, %S, %L)",
            WINRT_REFERENCE_VALUE_ADAPTERS_CLASS_NAME,
            projectedType,
            typeBinding.resolvedTypeName,
            typeSignature,
        ))
    }
    if (typeBinding.kind == KotlinProjectionAbiValueKind.Struct) {
        val projectedType = nativeStructClassName(typeBinding) ?: return null
        val typeSignature = abiTypeSignature(typeBinding, hoistMetadata) ?: return null
        return hoistAdapter(projectedType, CodeBlock.of(
            "%T.valueType(%T::class, %S, %L)",
            WINRT_REFERENCE_VALUE_ADAPTERS_CLASS_NAME,
            projectedType,
            typeBinding.resolvedTypeName,
            typeSignature,
        ))
    }
    if (typeBinding.kind == KotlinProjectionAbiValueKind.GenericParameter) {
        val projectedType = resolveValueTypeName(typeBinding)
        return CodeBlock.of(
            "%T.genericParameter<%T>(%S)",
            WINRT_REFERENCE_VALUE_ADAPTERS_CLASS_NAME,
            projectedType,
            typeBinding.typeName,
        )
    }
    typeBinding.closedGenericProjectionHelperClassName(supportOwnerIdentity)?.let { helperClass ->
        val adapter = CodeBlock.of("%T.referenceValueAdapter", helperClass)
        return if (typeBinding.isNullableAbiTypeName) {
            CodeBlock.of("%T.nullableReference(%L)", WINRT_REFERENCE_VALUE_ADAPTERS_CLASS_NAME, adapter)
        } else adapter
    }
    when (typeBinding.kind) {
        KotlinProjectionAbiValueKind.ProjectedRuntimeClass,
        KotlinProjectionAbiValueKind.ProjectedInterface,
        KotlinProjectionAbiValueKind.UnknownReference,
        KotlinProjectionAbiValueKind.InspectableReference -> Unit
        else -> return null
    }
    val projectedType = resolveTypeName(typeBinding.resolvedTypeName)
    val projectedClassLiteralType = projectedType.copy(nullable = false)
    val projectedTypeName = typeBinding.resolvedTypeName
    if (typeBinding.kind == KotlinProjectionAbiValueKind.ProjectedRuntimeClass) {
        return hoistAdapter(projectedType, CodeBlock.of(
            "%T.generatedRuntimeClass(%T::class, %T.Metadata.TYPE_HANDLE) { %T.Metadata.wrap(it) }",
            WINRT_REFERENCE_VALUE_ADAPTERS_CLASS_NAME,
            projectedClassLiteralType,
            projectedClassLiteralType,
            projectedType,
        ))
    }
    if (typeBinding.kind == KotlinProjectionAbiValueKind.ProjectedInterface && typeBinding.typeArguments.isEmpty()) {
        val signature = abiTypeSignature(typeBinding, hoistMetadata) ?: return null
        return hoistAdapter(projectedType, CodeBlock.of(
            "%T.generatedInterface(%T::class, %S, %L, %T.Metadata.TYPE_HANDLE) { %T.Metadata.wrap(it) }",
            WINRT_REFERENCE_VALUE_ADAPTERS_CLASS_NAME, projectedClassLiteralType, projectedTypeName, signature, projectedType, projectedType,
        ))
    }
    val projector = when (typeBinding.kind) {
        KotlinProjectionAbiValueKind.ProjectedInterface ->
            // The adapter lends its input reference only for the projection call.
            // Like CsWinRT MarshalInterface<T>.FromAbi, retain an independent owner
            // before the collection releases its ABI result.
            CodeBlock.of("%T.Metadata.wrap(%T(it!!.acquireOwnedPointer()))", projectedType, IUNKNOWN_REFERENCE_CLASS_NAME)
        KotlinProjectionAbiValueKind.UnknownReference ->
            CodeBlock.of("%T(it!!.acquireOwnedPointer())", IUNKNOWN_REFERENCE_CLASS_NAME)
        KotlinProjectionAbiValueKind.InspectableReference ->
            CodeBlock.of("it!!.asInspectable()")
        else -> return null
    }
    val marshaller = when (typeBinding.kind) {
        KotlinProjectionAbiValueKind.ProjectedRuntimeClass,
        KotlinProjectionAbiValueKind.ProjectedInterface ->
            CodeBlock.of("%T((it as %T).nativeObject.acquireOwnedPointer())", IUNKNOWN_REFERENCE_CLASS_NAME, IWINRT_OBJECT_CLASS_NAME)
        KotlinProjectionAbiValueKind.UnknownReference,
        KotlinProjectionAbiValueKind.InspectableReference ->
            CodeBlock.of("%T(it.acquireOwnedPointer())", IUNKNOWN_REFERENCE_CLASS_NAME)
        else -> return null
    }
    // CsWinRT GuidGenerator.GetSignature preserves interface GUIDs inside nested
    // collection signatures; substituting IInspectable changes their closed IIDs.
    val typeSignature = abiTypeSignature(typeBinding, hoistMetadata) ?: return null
    return hoistAdapter(projectedType, CodeBlock.of(
        "%T<%T>(projectedTypeName = %S, typeSignature = %L, projector = { %L }, marshaller = { %L })",
        WINRT_REFERENCE_VALUE_ADAPTER_CLASS_NAME,
        projectedType,
        projectedTypeName,
        typeSignature,
        projector,
        marshaller,
    ))
}

internal fun KotlinProjectionRenderer.mutableListProjectionDescriptorCode(
    typeBinding: KotlinProjectionAbiTypeBinding,
    hoistMetadata: Boolean = false,
): CodeBlock? {
    if (typeBinding.kind != KotlinProjectionAbiValueKind.MappedVector || typeBinding.typeArguments.size != 1) {
        return null
    }
    val elementBinding = typeBinding.typeArguments.single()
    val elementAdapter = collectionReferenceAdapterCode(elementBinding, hoistMetadata) ?: return null
    val expression = CodeBlock.of("%T.descriptor(%L)", WINRT_LIST_PROJECTION_CLASS_NAME, elementAdapter)
    if (!hoistMetadata) return expression
    return hoistModuleMetadata(
        identity = typeBinding.moduleMetadataIdentity("mutable-list-projection-descriptor"),
        type = WINRT_LIST_PROJECTION_DESCRIPTOR_CLASS_NAME.parameterizedBy(
            mappedCollectionArgumentProjectedType(elementBinding),
        ),
        initializer = expression,
        deferredInitialization = true,
    )
}

internal fun KotlinProjectionRenderer.hoistedVectorViewReader(binding: KotlinProjectionAbiTypeBinding): CodeBlock? {
    val element = binding.typeArguments.singleOrNull() ?: return null
    val adapter = collectionReferenceAdapterCode(element, hoistMetadata = true) ?: return null
    val iid = closedVectorViewInterfaceId(element) ?: collectionInterfaceIdCode(binding, hoistMetadata = true) ?: return null
    return hoistModuleMetadata(
        identity = binding.moduleMetadataIdentity("owned-vector-view-result-reader"),
        type = WINRT_CLOSED_COLLECTION_READER_CLASS_NAME.parameterizedBy(mappedCollectionProjectedType(binding)),
        initializer = CodeBlock.of("%T.ownedReader(%L, %L)", WINRT_READ_ONLY_LIST_PROJECTION_CLASS_NAME, adapter, iid),
        deferredInitialization = true,
    )
}

internal fun KotlinProjectionRenderer.vectorSizeReaderProvider(binding: KotlinProjectionAbiTypeBinding): String? {
    val module = modulePlatformAbiCalls?.takeIf { it.sharesTypedInputs } ?: return null
    val genericId = when (binding.kind) {
        KotlinProjectionAbiValueKind.MappedVector -> WinRTCollectionInterfaceIds.iVector
        KotlinProjectionAbiValueKind.MappedVectorView -> WinRTCollectionInterfaceIds.iVectorView
        else -> return null
    }
    val element = binding.typeArguments.singleOrNull() ?: return null
    if (closedVectorSignature(genericId, element) == null) return null
    val (reader, type) = if (binding.kind == KotlinProjectionAbiValueKind.MappedVector) {
        val descriptor = mutableListProjectionDescriptorCode(binding, hoistMetadata = true) ?: return null
        descriptor to WINRT_LIST_PROJECTION_DESCRIPTOR_CLASS_NAME.parameterizedBy(mappedCollectionArgumentProjectedType(element))
    } else {
        val descriptor = hoistedVectorViewReader(binding) ?: return null
        descriptor to WINRT_CLOSED_COLLECTION_READER_CLASS_NAME.parameterizedBy(mappedCollectionProjectedType(binding))
    }
    val identity = binding.moduleMetadataIdentity("temporary-vector-size-reader")
    return module.registerVectorSizeReaderProvider(
        identity = identity,
        type = com.squareup.kotlinpoet.LambdaTypeName.get(returnType = type),
        initializer = CodeBlock.of("{ %L }", reader),
    )
}

private fun KotlinProjectionRenderer.mappedCollectionProjectedType(
    typeBinding: KotlinProjectionAbiTypeBinding,
): TypeName {
    val rawTypeName = typeBinding.resolvedTypeName.substringBefore('<').removeSuffix("?")
    val mappedType = mappedTypeByAbiName(rawTypeName)
        ?: return resolveValueTypeName(typeBinding).copy(nullable = false)
    val arguments = typeBinding.typeArguments.map { argument -> mappedCollectionArgumentProjectedType(argument) }
    return mappedType.projectedTypeResolver(arguments).copy(nullable = false)
}

private fun KotlinProjectionRenderer.mappedCollectionArgumentProjectedType(
    typeBinding: KotlinProjectionAbiTypeBinding,
): TypeName =
    when (typeBinding.kind) {
        KotlinProjectionAbiValueKind.MappedIterable,
        KotlinProjectionAbiValueKind.MappedVector,
        KotlinProjectionAbiValueKind.MappedVectorView,
        KotlinProjectionAbiValueKind.MappedMap,
        KotlinProjectionAbiValueKind.MappedMapView,
        KotlinProjectionAbiValueKind.MappedKeyValuePair -> mappedCollectionProjectedType(typeBinding)
            .copy(nullable = typeBinding.isNullableAbiTypeName)
        else -> resolveValueTypeName(typeBinding)
    }

internal fun KotlinProjectionRenderer.bindableCollectionReturnReadback(
    returnBinding: KotlinProjectionAbiTypeBinding,
): CodeBlock? {
    val projectionClass = when (returnBinding.kind) {
        KotlinProjectionAbiValueKind.MappedBindableIterable -> WINRT_BINDABLE_ITERABLE_PROJECTION_CLASS_NAME
        KotlinProjectionAbiValueKind.MappedBindableVector -> WINRT_BINDABLE_VECTOR_PROJECTION_CLASS_NAME
        KotlinProjectionAbiValueKind.MappedBindableVectorView -> WINRT_BINDABLE_VECTOR_VIEW_PROJECTION_CLASS_NAME
        else -> return null
    }
    return CodeBlock.of(
        "return %T.fromAbi(%T.readPointer(__resultOut)) ?: error(%S)\n",
        projectionClass,
        PLATFORM_ABI_CLASS_NAME,
        "Expected non-null bindable collection from ABI return for ${returnBinding.resolvedTypeName}.",
    )
}
