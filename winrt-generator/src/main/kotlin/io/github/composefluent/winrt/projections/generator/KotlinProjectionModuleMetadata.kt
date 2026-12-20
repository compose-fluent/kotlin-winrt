package io.github.composefluent.winrt.projections.generator

import com.squareup.kotlinpoet.CodeBlock
import com.squareup.kotlinpoet.KModifier
import com.squareup.kotlinpoet.PropertySpec
import com.squareup.kotlinpoet.TypeName
import io.github.composefluent.winrt.metadata.isWinRTFundamentalTypeName
import io.github.composefluent.winrt.metadata.guidSignatureFragment
import io.github.composefluent.winrt.metadata.winRTFundamentalTypeForName
import io.github.composefluent.winrt.runtime.Guid
import io.github.composefluent.winrt.runtime.WinRTCollectionInterfaceIds
import io.github.composefluent.winrt.runtime.ParameterizedInterfaceId
import io.github.composefluent.winrt.runtime.WinRTTypeSignature

/**
 * Hoists an immutable expression which was composed from closed WinMD facts into the generated
 * module helper. The module support object owns the cache; CallSite annotations remain semantic
 * metadata only and never carry this expression or its implementation recipe.
 */
internal fun KotlinProjectionRenderer.hoistModuleMetadata(
    identity: String,
    type: TypeName,
    initializer: CodeBlock,
    deferredInitialization: Boolean = false,
): CodeBlock = modulePlatformAbiCalls?.registerMetadataExpression(
    identity = identity,
    type = type,
    initializer = initializer,
    deferredInitialization = deferredInitialization,
) ?: initializer

internal fun KotlinProjectionAbiTypeBinding.moduleMetadataIdentity(prefix: String): String =
    "$prefix|${canonicalCallSiteTypeSignature()}"

/** CsWinRT's closed generic PIID is a metadata constant shared by the ABI owner and its facade. */
internal fun parameterizedProjectionSignature(genericIid: Guid, vararg arguments: String): String =
    buildString {
        append("pinterface(")
        append(WinRTTypeSignature.guid(genericIid).render())
        arguments.forEach { append(';').append(it) }
        append(')')
    }

/** A standalone projection has no module helper. Keep its closed IIDs private to its source file. */
internal class KotlinProjectionFileIids(private val owner: String) {
    val properties = linkedMapOf<Guid, PropertySpec>()

    fun reference(iid: Guid, initializer: CodeBlock): CodeBlock {
        val field = properties.getOrPut(iid) {
            PropertySpec.builder("__${owner}_iid_${iid.value.replace("-", "")}", GUID_CLASS_NAME, KModifier.PRIVATE)
                .initializer(initializer)
                .build()
        }
        return CodeBlock.of("%N", field)
    }
}

internal inline fun <T> KotlinProjectionRenderer.withFileIids(owner: String, render: () -> T): T {
    if (modulePlatformAbiCalls?.sharesTypedInputs == true) return render()
    val previous = fileIids
    fileIids = KotlinProjectionFileIids(owner)
    return try { render() } finally { fileIids = previous }
}

// A mapped argument may have a projection-owned signature different from its WinMD definition
// (such as IKeyValuePair inside IIterator). Leave those arguments to abiTypeSignature.
private fun KotlinProjectionAbiTypeBinding.hasUnmappedIidArgument(): Boolean =
    isWinRTFundamentalTypeName(typeName) || kind == KotlinProjectionAbiValueKind.Object ||
        kind == KotlinProjectionAbiValueKind.GuidValue || hasGeneratedRuntimeClassSignature() ||
        (kind == KotlinProjectionAbiValueKind.ProjectedInterface && customObjectAbi(this) == null &&
            typeArguments.all { it.hasUnmappedIidArgument() })

// Closed helpers already own a TYPE_HANDLE, so a literal here creates no extra module
// metadata. Verify nested mapped interfaces against the IDs used by their KMP adapters.
internal fun KotlinProjectionAbiTypeBinding.closedTypeHandleIid(): Guid? {
    if (typeArguments.isEmpty()) return null
    return projectedSignature()?.let(ParameterizedInterfaceId::createFromSignature)
}

private fun KotlinProjectionAbiTypeBinding.projectedSignature(): String? {
    val signature = guidSignature ?: return null
    if (kind == KotlinProjectionAbiValueKind.Struct) {
        return signature.takeIf { structFieldBindings.isNotEmpty() && structFieldBindings.all { it.projectedSignature() != null } }
    }
    if (typeArguments.isEmpty()) return signature.takeIf { hasUnmappedIidArgument() }
    val generic = when (kind) {
        KotlinProjectionAbiValueKind.ProjectedInterface -> interfaceId?.takeIf { customObjectAbi(this) == null }
        KotlinProjectionAbiValueKind.MappedIterable -> WinRTCollectionInterfaceIds.iIterable
        KotlinProjectionAbiValueKind.MappedVector -> WinRTCollectionInterfaceIds.iVector
        KotlinProjectionAbiValueKind.MappedVectorView -> WinRTCollectionInterfaceIds.iVectorView
        KotlinProjectionAbiValueKind.MappedKeyValuePair -> WinRTCollectionInterfaceIds.iKeyValuePair
        KotlinProjectionAbiValueKind.MappedMap -> WinRTCollectionInterfaceIds.iMap
        KotlinProjectionAbiValueKind.MappedMapView -> WinRTCollectionInterfaceIds.iMapView
        else -> null
    } ?: return null
    val arguments = typeArguments.map { it.projectedSignature() ?: return null }
    return signature.takeIf { it == parameterizedProjectionSignature(generic, *arguments.toTypedArray()) }
}

// The generated class adapter uses the WinMD class name and its default interface GUID.
// A parameterized default interface or custom projection has a different signature recipe.
private fun KotlinProjectionAbiTypeBinding.hasGeneratedRuntimeClassSignature(): Boolean {
    if (kind != KotlinProjectionAbiValueKind.ProjectedRuntimeClass || customObjectAbi(this) != null || typeArguments.isNotEmpty()) return false
    val iid = interfaceId ?: return false
    val signature = guidSignature ?: return false
    return signature.startsWith("rc(") && signature.substringAfter(';') == WinRTTypeSignature.guid(iid).render() + ")"
}

internal fun closedVectorSignature(genericIid: Guid, element: KotlinProjectionAbiTypeBinding): String? {
    if (!element.hasUnmappedIidArgument()) return null
    // Direct and generic-substituted bindings for the same WinRT primitive share one ABI reader.
    val signature = when (element.kind) {
        KotlinProjectionAbiValueKind.Object -> WinRTTypeSignature.object_().render()
        else -> element.guidSignature ?: winRTFundamentalTypeForName(element.typeName)?.guidSignatureFragment()
    } ?: return null
    return parameterizedProjectionSignature(genericIid, signature)
}

internal fun KotlinProjectionRenderer.closedVectorViewInterfaceId(element: KotlinProjectionAbiTypeBinding): CodeBlock? =
    closedVectorSignature(WinRTCollectionInterfaceIds.iVectorView, element)?.let(::closedProjectionIid)

internal fun KotlinProjectionRenderer.closedMapInterfaceId(
    genericIid: Guid,
    key: KotlinProjectionAbiTypeBinding,
    value: KotlinProjectionAbiTypeBinding,
): CodeBlock? {
    val signature = closedMapSignature(genericIid, key, value) ?: return null
    return hoistClosedProjectionIid(signature)
}

private fun closedMapSignature(genericIid: Guid, key: KotlinProjectionAbiTypeBinding, value: KotlinProjectionAbiTypeBinding): String? {
    if (!key.hasUnmappedIidArgument() || !value.hasUnmappedIidArgument()) return null
    return parameterizedProjectionSignature(genericIid, key.guidSignature ?: return null, value.guidSignature ?: return null)
}

internal fun KotlinProjectionRenderer.closedMapIterationArguments(binding: KotlinProjectionAbiTypeBinding): List<CodeBlock> {
    val entry = closedMapSignature(WinRTCollectionInterfaceIds.iKeyValuePair, binding.typeArguments[0], binding.typeArguments[1])
        ?: return emptyList()
    return listOf(WinRTCollectionInterfaceIds.iIterable, WinRTCollectionInterfaceIds.iIterator).map { iid ->
        closedProjectionIid(parameterizedProjectionSignature(iid, entry))
    }
}

// A codec may be discarded after planning. Only callers emitting a reference outside
// a codec should retain its metadata independently of the codec dependency graph.
internal fun KotlinProjectionRenderer.retainProjectionMetadata(expression: CodeBlock): CodeBlock {
    modulePlatformAbiCalls?.retainMetadataReference(expression)
    return expression
}

internal fun KotlinProjectionRenderer.hoistClosedProjectionIid(signature: String): CodeBlock =
    retainProjectionMetadata(closedProjectionIid(signature))

internal fun KotlinProjectionRenderer.closedProjectionIid(signature: String): CodeBlock =
    projectionIid(ParameterizedInterfaceId.createFromSignature(signature), signature)

internal fun KotlinProjectionRenderer.hoistProjectionIid(iid: Guid): CodeBlock =
    retainProjectionMetadata(projectionIid(iid, iid.toString()))

private fun KotlinProjectionRenderer.projectionIid(iid: Guid, key: String): CodeBlock {
    val initializer = CodeBlock.of("%T(%S)", GUID_CLASS_NAME, iid.toString())
    val support = modulePlatformAbiCalls
    if (support?.sharesTypedInputs != true) return fileIids?.reference(iid, initializer) ?: initializer
    return support.registerMetadataExpression("closed-interface-id|$key", GUID_CLASS_NAME, initializer)
}

internal fun KotlinProjectionRenderer.closedInterfaceIdOrDynamic(
    binding: KotlinProjectionAbiTypeBinding,
    signature: CodeBlock,
): CodeBlock {
    // A projected interface's ABI IID comes from its own WinMD definition; a mapped
    // interface instead follows its projection contract (for example IMap versus IMapView).
    if (binding.kind == KotlinProjectionAbiValueKind.ProjectedInterface && customObjectAbi(binding) == null &&
        binding.typeArguments.isNotEmpty() && binding.typeArguments.all { it.hasUnmappedIidArgument() }
    ) {
        binding.guidSignature?.takeIf { it.startsWith("pinterface(") }?.let { return hoistClosedProjectionIid(it) }
    }
    val genericIid = when (binding.kind) {
        KotlinProjectionAbiValueKind.MappedMap -> WinRTCollectionInterfaceIds.iMap
        KotlinProjectionAbiValueKind.MappedMapView -> WinRTCollectionInterfaceIds.iMapView
        else -> null
    }
    if (genericIid != null && binding.typeArguments.size == 2) {
        closedMapInterfaceId(genericIid, binding.typeArguments[0], binding.typeArguments[1])?.let { return it }
    }
    return CodeBlock.of("%T.createFromSignature(%L)", PARAMETERIZED_INTERFACE_ID_CLASS_NAME, signature)
}
