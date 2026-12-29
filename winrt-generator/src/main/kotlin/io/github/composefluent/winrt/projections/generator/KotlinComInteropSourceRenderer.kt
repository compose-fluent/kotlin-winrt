package io.github.composefluent.winrt.projections.generator

import com.squareup.kotlinpoet.CodeBlock
import com.squareup.kotlinpoet.ClassName
import io.github.composefluent.winrt.metadata.WinRTComInteropAdapterDescriptor
import io.github.composefluent.winrt.metadata.WinRTComInteropMethodDescriptor
import io.github.composefluent.winrt.metadata.WinRTComInteropParameterDescriptor
import io.github.composefluent.winrt.metadata.WinRTComInteropParameterType
import io.github.composefluent.winrt.metadata.WinRTComInteropResultDescriptor
import io.github.composefluent.winrt.metadata.WinRTComInteropRuntimeClassIidSource
import io.github.composefluent.winrt.metadata.WinRTMetadataLookupIndex
import io.github.composefluent.winrt.metadata.WinRTMetadataModel
import io.github.composefluent.winrt.metadata.WinRTTypeDefinition
import io.github.composefluent.winrt.metadata.lookupIndex

internal class KotlinComInteropSourceRenderer(
    private val typeRenderer: KotlinProjectionRenderer = KotlinProjectionRenderer(),
    private val modulePlatformAbiCalls: KotlinModulePlatformAbiCallSupport =
        inlineOnlyModulePlatformAbiCallSupport(),
) {
    fun render(
        descriptor: WinRTComInteropAdapterDescriptor,
        model: WinRTMetadataModel,
    ): KotlinProjectionFile {
        val typesByQualifiedName = model.typesByQualifiedName
        val metadataLookupIndex = model.lookupIndex()
        val queryIidName = "I_${descriptor.name.toScreamingSnakeCase()}_IID"
        val methods = descriptor.methods.map { method ->
            renderMethod(descriptor, method, queryIidName, typesByQualifiedName)
        }
        val constantResultIids = descriptor.methods
            .mapNotNull { method ->
                val result = method.result as? WinRTComInteropResultDescriptor.ProjectedRuntimeClass
                    ?: return@mapNotNull null
                val iid = (result.iidSource as? WinRTComInteropRuntimeClassIidSource.Constant)?.iid
                    ?: return@mapNotNull null
                result.typeName to iid
            }
            .distinctBy { (typeName, _) -> typeName }
        val foreignProjectedImports = renderForeignProjectedImports(descriptor, metadataLookupIndex, typesByQualifiedName)
        val contents = buildString {
            appendLine("package ${descriptor.projectedPackageName}")
            appendLine()
            appendLine("import io.github.composefluent.winrt.runtime.ActivationFactory")
            appendLine("import io.github.composefluent.winrt.runtime.Guid")
            appendLine("import io.github.composefluent.winrt.runtime.PlatformAbi")
            appendLine("import io.github.composefluent.winrt.runtime.RawAddress")
            if (descriptor.methods.any { it.result == WinRTComInteropResultDescriptor.AsyncAction }) {
                appendLine("import io.github.composefluent.winrt.runtime.WinRTAsyncActionReference")
            }
            if (descriptor.methods.any { it.result is WinRTComInteropResultDescriptor.AsyncOperation }) {
                appendLine("import io.github.composefluent.winrt.runtime.WinRTAsyncOperationReference")
            }
            foreignProjectedImports.forEach { importName ->
                appendLine("import $importName")
            }
            appendLine()
            appendLine("public object ${descriptor.name} {")
            appendLine("    private val $queryIidName: Guid = Guid(\"${descriptor.queryIid}\")")
            constantResultIids.forEach { (typeName, iid) ->
                appendLine(
                    "    private val ${typeName.substringAfterLast('.').toScreamingSnakeCase()}_RESULT_IID: Guid = " +
                        "Guid(\"$iid\")",
                )
            }
            if (methods.isNotEmpty()) {
                appendLine()
            }
            methods.forEachIndexed { index, methodSource ->
                append(methodSource.prependIndent("    "))
                if (index != methods.lastIndex) {
                    appendLine()
                    appendLine()
                } else {
                    appendLine()
                }
            }
            appendLine("}")
        }
        return KotlinProjectionFile(
            relativePath = descriptor.projectedTypeName.replace('.', '/') + ".kt",
            packageName = descriptor.projectedPackageName,
            contents = contents,
        )
    }

    internal fun collectCallSites(
        descriptor: WinRTComInteropAdapterDescriptor,
        model: WinRTMetadataModel,
    ) {
        val typesByQualifiedName = model.typesByQualifiedName
        descriptor.methods.forEach { method ->
            val plan = methodPlan(descriptor, method, typesByQualifiedName)
            modulePlatformAbiCalls.registerOverlayCall(prepareMethodCall(descriptor, method, plan))
        }
    }

    private fun methodPlan(
        descriptor: WinRTComInteropAdapterDescriptor,
        method: WinRTComInteropMethodDescriptor,
        typesByQualifiedName: Map<String, WinRTTypeDefinition>,
    ): KotlinProjectionAbiCallPlan {
        val result = method.result
        if ((result is WinRTComInteropResultDescriptor.ProjectedRuntimeClass || result == WinRTComInteropResultDescriptor.UnitResult) &&
            method.parameters.any { it.type != WinRTComInteropParameterType.RawAddress }
        ) {
            unsupportedMethod(descriptor, method, "runtime-class and unit results only support RawAddress parameters")
        }
        // The output codec owns the returned pointer. Wrapping an intermediate IUnknown's
        // address a second time would give two independently finalized objects one COM ref.
        val returnBinding = when (result) {
            is WinRTComInteropResultDescriptor.ProjectedRuntimeClass -> KotlinProjectionAbiTypeBinding(
                KotlinProjectionAbiValueKind.InspectableReference, IINSPECTABLE_REFERENCE_CLASS_NAME.canonicalName,
            )
            WinRTComInteropResultDescriptor.UnitResult ->
                KotlinProjectionAbiTypeBinding(KotlinProjectionAbiValueKind.Unit, "Unit")
            WinRTComInteropResultDescriptor.AsyncAction ->
                typeRenderer.renderAbiTypeBinding("Windows.Foundation.IAsyncAction", typesByQualifiedName, descriptor.namespace)
            is WinRTComInteropResultDescriptor.AsyncOperation ->
                typeRenderer.renderAbiTypeBinding(
                    "Windows.Foundation.IAsyncOperation<${result.resultTypeName}>", typesByQualifiedName, descriptor.namespace,
                )
        }
        val parameters = method.parameters.map { parameter ->
            KotlinProjectionAbiParameterBinding(
                parameter.name,
                typeRenderer.renderAbiTypeBinding(
                    comInteropParameterTypeName(parameter), typesByQualifiedName, descriptor.namespace,
                ),
            )
        }
        val callParameters = if (method.result == WinRTComInteropResultDescriptor.UnitResult) parameters else
            parameters + KotlinProjectionAbiParameterBinding("resultIid", typeRenderer.renderAbiTypeBinding("RawAddress"))
        return typeRenderer.requireAbiCallPlan(
            bindingName = "${descriptor.projectedTypeName}.${method.name}",
            returnBinding = returnBinding,
            parameterBindings = callParameters,
        )
    }

    private fun prepareMethodCall(
        descriptor: WinRTComInteropAdapterDescriptor,
        method: WinRTComInteropMethodDescriptor,
        callPlan: KotlinProjectionAbiCallPlan,
    ): KotlinTypedProjectionCallSiteInvocation =
        requireNotNull(typeRenderer.composeTypedProjectionCallSite(callPlan, modulePlatformAbiCalls)) {
            "COM interop method ${descriptor.projectedTypeName}.${method.name} must fold every ABI marshaler slot."
        }

    private fun renderForeignProjectedImports(
        descriptor: WinRTComInteropAdapterDescriptor,
        metadataLookupIndex: WinRTMetadataLookupIndex,
        typesByQualifiedName: Map<String, WinRTTypeDefinition>,
    ): List<String> =
        descriptor.requiredTypeNames
            .asSequence()
            .map { typeName ->
                metadataLookupIndex.canonicalType(typeName, descriptor.namespace)
            }
            .map { canonicalType ->
                canonicalType.definitionQualifiedName
                    ?.takeIf { canonicalType.definitionType?.genericParameterCount != 0 }
                    ?.let(::projectionClassNameForQualifiedName)
                    ?: typeRenderer.resolveTypeName(
                        typeRenderer.renderAbiTypeBinding(
                            canonicalType.displayName,
                            typesByQualifiedName,
                            descriptor.namespace,
                        ).typeName,
                    )
            }
            .filterIsInstance<ClassName>()
            .filter { className ->
                className.packageName.isNotBlank() &&
                    className.packageName != descriptor.projectedPackageName &&
                    !className.packageName.startsWith("io.github.composefluent.winrt.runtime") &&
                    !className.packageName.startsWith("kotlin")
            }
            .map(ClassName::canonicalName)
            .distinct()
            .sorted()
            .toList()

    private fun renderMethod(
        descriptor: WinRTComInteropAdapterDescriptor,
        method: WinRTComInteropMethodDescriptor,
        queryIidName: String,
        typesByQualifiedName: Map<String, WinRTTypeDefinition>,
    ): String {
        val plan = methodPlan(descriptor, method, typesByQualifiedName)
        val parameters = method.parameters.indices.joinToString(", ") { index ->
            val binding = plan.parameterSlots[index].binding
            val type = projectionClassNameForQualifiedName(binding.typeBinding.resolvedTypeName).simpleName
            "${binding.name}: $type"
        }
        val invocation = modulePlatformAbiCalls.typedInvocation(
            referenceExpression = "interop",
            slotExpression = CodeBlock.of("%L", method.slot),
            invocation = prepareMethodCall(descriptor, method, plan),
        ).renderCallSiteSource(descriptor.projectedPackageName)
        val activationTypeName = descriptor.activationTypeName.substringAfterLast('.')
        val activate = "ActivationFactory.get($activationTypeName.Metadata.TYPE_NAME, $queryIidName).use { interop ->"
        val result = method.result
        if (result == WinRTComInteropResultDescriptor.UnitResult) {
            return buildString {
                appendLine("public fun ${method.name}($parameters) {")
                appendLine("    $activate")
                appendLine(invocation.prependIndent("        "))
                appendLine("    }")
                append("}")
            }
        }

        val returnType: String
        val resultIid: String
        val readResult: String
        if (result is WinRTComInteropResultDescriptor.ProjectedRuntimeClass) {
            val binding = typeRenderer.renderAbiTypeBinding(result.typeName, typesByQualifiedName, descriptor.namespace)
            returnType = projectionClassNameForQualifiedName(binding.resolvedTypeName).simpleName
            resultIid = when (val iid = result.iidSource) {
                WinRTComInteropRuntimeClassIidSource.DefaultInterface -> "$returnType.Metadata.DEFAULT_INTERFACE_IID"
                is WinRTComInteropRuntimeClassIidSource.Constant -> "${returnType.toScreamingSnakeCase()}_RESULT_IID"
            }
            readResult = "$returnType.Metadata.wrap(\n${invocation.prependIndent("    ")}\n)"
        } else {
            val binding = plan.returnBinding
            returnType = CodeBlock.of("%T", typeRenderer.resolveValueTypeName(binding).copy(nullable = false))
                .renderComInteropSource(descriptor.projectedPackageName).replace("kotlin.", "")
            val iid = typeRenderer.asyncInterfaceId(binding)
                ?: unsupportedMethod(descriptor, method, "no async interface ID for '${binding.typeName}'")
            resultIid = typeRenderer.retainProjectionMetadata(iid).renderCallSiteSource(descriptor.projectedPackageName)
            readResult = "$invocation ?: error(\"WINRT_E_NULL_ABI_RETURN\")"
        }
        return buildString {
            appendLine("public fun ${method.name}($parameters): $returnType =")
            appendLine("    PlatformAbi.confinedScope().use { scope ->")
            appendLine("        val resultIid = PlatformAbi.allocateBytes(scope, Guid.BYTE_SIZE.toLong())")
            appendLine("        PlatformAbi.writeGuid(resultIid, $resultIid)")
            appendLine("        $activate")
            appendLine(readResult.prependIndent("            "))
            appendLine("        }")
            append("    }")
        }
    }

    private fun unsupportedMethod(
        descriptor: WinRTComInteropAdapterDescriptor,
        method: WinRTComInteropMethodDescriptor,
        reason: String,
    ): Nothing = throw IllegalArgumentException(
        "Unsupported COM interop method '${descriptor.projectedTypeName}.${method.name}' " +
            "at vtable slot ${method.slot}: $reason",
    )
}

private fun comInteropParameterTypeName(parameter: WinRTComInteropParameterDescriptor): String =
    when (val type = parameter.type) {
        WinRTComInteropParameterType.RawAddress -> "RawAddress"
        WinRTComInteropParameterType.StringValue -> "String"
        is WinRTComInteropParameterType.ProjectedObject -> type.typeName
    }

private fun CodeBlock.renderComInteropSource(projectedPackageName: String): String =
    toString()
        .replace("io.github.composefluent.winrt.runtime.", "")
        .replace("$projectedPackageName.", "")

private fun CodeBlock.renderCallSiteSource(projectedPackageName: String): String =
    toString().replace("$projectedPackageName.", "")

private fun String.toScreamingSnakeCase(): String =
    replace(Regex("([a-z0-9])([A-Z])"), "$1_$2").uppercase()
