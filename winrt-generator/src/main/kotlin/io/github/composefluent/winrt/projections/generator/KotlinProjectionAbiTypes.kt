package io.github.composefluent.winrt.projections.generator

import io.github.composefluent.winrt.metadata.WinRTEventHandlerKind
import io.github.composefluent.winrt.metadata.WinRTFieldDefinition
import io.github.composefluent.winrt.metadata.WinRTMetadataSemanticHelpers
import io.github.composefluent.winrt.metadata.WinRTTypeDefinition
import io.github.composefluent.winrt.metadata.WinRTTypeKind
import io.github.composefluent.winrt.metadata.WinRTTypeRef
import io.github.composefluent.winrt.metadata.WinRTTypeRefKind
import io.github.composefluent.winrt.metadata.isNullableReferenceProjection
import io.github.composefluent.winrt.metadata.isWinRTGuidTypeName
import io.github.composefluent.winrt.metadata.isWinRTObjectTypeName
import io.github.composefluent.winrt.metadata.isWinRTVoidTypeName
import io.github.composefluent.winrt.metadata.winRTEventHandlerKindForTypeName
import io.github.composefluent.winrt.metadata.winRTFundamentalTypeForName
import io.github.composefluent.winrt.runtime.Guid
import io.github.composefluent.winrt.runtime.IID
import io.github.composefluent.winrt.runtime.IUnknownReference
import io.github.composefluent.winrt.runtime.RawAddress

/** Bindings are scoped to one normalized WinMD model, signature source and XAML mapping. */
internal class KotlinProjectionAbiTypes(
    val typesByQualifiedName: Map<String, WinRTTypeDefinition>,
    val useWinUIXamlTypeRedirects: Boolean,
    private val guidSignatureHelpers: WinRTMetadataSemanticHelpers?,
) {
    // Normalizing before lookup would erase nullable arguments. A delegate inside its
    // own Invoke signature also has a smaller shape than the top-level declaration.
    private data class Key(val spelling: String, val namespace: String, val withInvoke: Boolean)
    private val bindings = HashMap<Key, KotlinProjectionAbiTypeBinding>()

    fun classify(
        typeName: String,
        currentNamespace: String,
        includeDelegateInvokeShape: Boolean = true,
    ): KotlinProjectionAbiTypeBinding =
        bindings.getOrPut(Key(typeName, currentNamespace, includeDelegateInvokeShape)) {
            bind(typeName, currentNamespace, includeDelegateInvokeShape)
        }

    private fun bind(
        typeName: String,
        currentNamespace: String,
        includeDelegateInvokeShape: Boolean,
    ): KotlinProjectionAbiTypeBinding {
        val projectedTypeName = redirectedWinUIXamlAbiTypeExpression(typeName, useWinUIXamlTypeRedirects, typesByQualifiedName)
        val normalizedType = WinRTTypeRef.fromDisplayName(projectedTypeName).normalized()
        val trimmedTypeName = normalizedType.typeName
        val rawTypeName = when (normalizedType.kind) {
            WinRTTypeRefKind.Named -> (normalizedType.qualifiedName ?: trimmedTypeName.substringBefore('<')).removeSuffix("?")
            WinRTTypeRefKind.Array -> "Array"
            else -> trimmedTypeName
        }
        // WinMD signatures omit nullability. Keep the projected generic argument
        // spelling for marshaling, while normalizedType still owns ABI identity.
        val projectedArguments = projectedTypeName.removeSuffix("?").let { displayName ->
            if ('<' in displayName && displayName.endsWith('>'))
                splitGenericArguments(displayName.substringAfter('<').substringBeforeLast('>'))
            else emptyList()
        }
        val typeArguments = when (normalizedType.kind) {
            WinRTTypeRefKind.Named -> normalizedType.typeArguments.mapIndexed { index, argument ->
                    classify(
                        typeName = projectedArguments.getOrElse(index) { argument.typeName },
                        currentNamespace = currentNamespace,
                        includeDelegateInvokeShape = false,
                    )
                }
            WinRTTypeRefKind.Array -> listOf(
                classify(
                    typeName = projectedArguments.singleOrNull() ?: (normalizedType.elementType ?: WinRTTypeRef.unknown()).typeName,
                    currentNamespace = currentNamespace,
                    includeDelegateInvokeShape = false,
                ),
            )
            else -> emptyList()
        }
        val resolvedTypeName = if (isWinRTObjectTypeName(rawTypeName)) {
            "System.Object"
        } else {
            resolveProjectionTypeName(rawTypeName, currentNamespace, typesByQualifiedName)
        }
        val resolvedType = typesByQualifiedName[resolvedTypeName]
        val eventHandlerKind = winRTEventHandlerKindForTypeName(resolvedTypeName) ?: winRTEventHandlerKindForTypeName(rawTypeName)
        val mappedType = mappedTypeByAbiName(resolvedTypeName) ?: mappedTypeByAbiName(rawTypeName)
        val isProjectedKeyValuePair = rawTypeName == "Map.Entry" || rawTypeName == "kotlin.collections.Map.Entry"
        val fundamentalType = winRTFundamentalTypeForName(rawTypeName)
        val kind = if (isWinRTVoidTypeName(rawTypeName)) {
            KotlinProjectionAbiValueKind.Unit
        } else if (fundamentalType != null) {
            fundamentalType.toProjectionAbiValueKind()
        } else if (isWinRTGuidTypeName(rawTypeName)) {
            KotlinProjectionAbiValueKind.GuidValue
        } else when (trimmedTypeName) {
            RAW_ADDRESS_CLASS_NAME.simpleName,
            "io.github.composefluent.winrt.runtime.RawAddress" -> KotlinProjectionAbiValueKind.RawAddress
            "RawComPtr",
            "io.github.composefluent.winrt.runtime.RawComPtr" -> KotlinProjectionAbiValueKind.RawComPtr
            IUNKNOWN_REFERENCE_CLASS_NAME.simpleName -> KotlinProjectionAbiValueKind.UnknownReference
            IINSPECTABLE_REFERENCE_CLASS_NAME.simpleName -> KotlinProjectionAbiValueKind.InspectableReference
            "io.github.composefluent.winrt.runtime.IUnknownReference" -> KotlinProjectionAbiValueKind.UnknownReference
            "io.github.composefluent.winrt.runtime.IInspectableReference" -> KotlinProjectionAbiValueKind.InspectableReference
            else -> when {
                normalizedType.kind == WinRTTypeRefKind.GenericTypeParameter ||
                    normalizedType.kind == WinRTTypeRefKind.MethodTypeParameter -> KotlinProjectionAbiValueKind.GenericParameter
                normalizedType.kind == WinRTTypeRefKind.Array -> KotlinProjectionAbiValueKind.Array
                isWinRTObjectTypeName(rawTypeName) -> KotlinProjectionAbiValueKind.Object
                isProjectedKeyValuePair -> KotlinProjectionAbiValueKind.MappedKeyValuePair
                rawTypeName == "Windows.Foundation.IPropertyValue" ||
                    resolvedTypeName == "Windows.Foundation.IPropertyValue" -> KotlinProjectionAbiValueKind.PropertyValue
                mappedType?.abiValueKind != null -> mappedType.abiValueKind
                eventHandlerKind != null -> KotlinProjectionAbiValueKind.Delegate
                resolvedType != null -> when (resolvedType.kind) {
                    WinRTTypeKind.Interface -> KotlinProjectionAbiValueKind.ProjectedInterface
                    WinRTTypeKind.RuntimeClass -> KotlinProjectionAbiValueKind.ProjectedRuntimeClass
                    WinRTTypeKind.Enum -> KotlinProjectionAbiValueKind.Enum
                    WinRTTypeKind.Struct -> KotlinProjectionAbiValueKind.Struct
                    WinRTTypeKind.Delegate -> KotlinProjectionAbiValueKind.Delegate
                    WinRTTypeKind.Unknown -> KotlinProjectionAbiValueKind.Unsupported
                }
                rawTypeName.isProjectedWinRTInterfaceReferenceName() -> KotlinProjectionAbiValueKind.ProjectedInterface
                mappedType != null -> KotlinProjectionAbiValueKind.Unsupported
                else -> KotlinProjectionAbiValueKind.Unsupported
            }
        }
        val delegateInvokeShape = if (includeDelegateInvokeShape && kind == KotlinProjectionAbiValueKind.Delegate) {
            if (resolvedType != null) {
                val invokeMethod = requireDelegateInvokeMethod(resolvedType)
                val delegateGenericArguments = normalizedType.typeArguments
                KotlinProjectionDelegateInvokeShape(
                    interfaceId = resolvedType.iid,
                    parameterBindings = invokeMethod.parameters.map { parameter ->
                        KotlinProjectionAbiParameterBinding(
                            name = parameter.name,
                            typeBinding = classify(
                                typeName = parameter.type
                                    .substituteTypeParameters(delegateGenericArguments)
                                    .normalized()
                                    .typeName,
                                currentNamespace = resolvedType.namespace,
                                includeDelegateInvokeShape = false,
                            ),
                        )
                    },
                    returnBinding = classify(
                        typeName = invokeMethod.returnType
                            .substituteTypeParameters(delegateGenericArguments)
                            .normalized()
                            .typeName,
                        currentNamespace = resolvedType.namespace,
                        includeDelegateInvokeShape = false,
                    ),
                )
            } else {
                syntheticEventHandlerDelegateInvokeShape(eventHandlerKind, resolvedTypeName, typeArguments)
            }
        } else {
            null
        }
        val structType = resolvedType?.takeIf {
            kind == KotlinProjectionAbiValueKind.Struct && it.kind == WinRTTypeKind.Struct
        }
        val structFields = structType?.fields
            ?.filterNot { field -> field.isStatic || field.isLiteral }
            .orEmpty()
        val structFieldBindings = if (structFields.isNotEmpty()) {
            val structTypeArguments = normalizedType.typeArguments
            structFields.map { field ->
                classify(
                    typeName = field.type
                        .substituteTypeParameters(structTypeArguments)
                        .normalized()
                        .typeName,
                    currentNamespace = requireNotNull(structType).namespace,
                    includeDelegateInvokeShape = false,
                )
            }
        } else {
            emptyList()
        }
        val structFieldOffsets = if (structFields.isNotEmpty()) {
            structFields.mapNotNull(WinRTFieldDefinition::offset)
        } else {
            emptyList()
        }
        val interfaceId = when (resolvedType?.kind) {
            WinRTTypeKind.RuntimeClass -> resolvedType.defaultInterfaceName
                ?.let { defaultInterfaceName ->
                    typesByQualifiedName[defaultInterfaceName]
                        ?: typesByQualifiedName[defaultInterfaceName.substringBefore('<').removeSuffix("?")]
                }
                ?.iid
            else -> resolvedType?.iid
        } ?: externalProjectedInterfaceId(rawTypeName, resolvedTypeName)
            ?: mappedReferenceGenericInterfaceId(kind)
        val isNullableDisplayName = typeName.trim().endsWith("?")
        return KotlinProjectionAbiTypeBinding(
            kind = kind,
            referenceNullable = normalizedType.isNullableReferenceProjection(currentNamespace, typesByQualifiedName),
            typeName = if (typeArguments.isNotEmpty()) {
                "$rawTypeName<${typeArguments.joinToString(", ") { it.typeName }}>".let {
                    if (isNullableDisplayName) it.withNullableSuffix() else it
                }
            } else if (isNullableDisplayName) trimmedTypeName.withNullableSuffix() else trimmedTypeName,
            resolvedTypeName = resolvedTypeName,
            sourceTypeKind = resolvedType?.kind,
            abiSize = resolvedType?.abiSize,
            abiAlignment = resolvedType?.abiAlignment,
            interfaceId = interfaceId,
            guidSignature = guidSignatureHelpers
                ?.parameterizedGuidSignatureFragment(normalizedType, currentNamespace)
                ?.takeIf(String::isNotBlank),
            enumUnderlyingType = resolvedType?.enumUnderlyingType,
            delegateInvokeShape = delegateInvokeShape,
            typeArguments = typeArguments,
            structFieldBindings = structFieldBindings,
            structFieldOffsets = structFieldOffsets,
            packedStructWord = structType?.structFieldLayout(structFields) == StructFieldLayout.PackedWord,
        )
    }

    private fun String.withNullableSuffix(): String =
        if (trim().endsWith("?")) this else "$this?"

    private fun syntheticEventHandlerDelegateInvokeShape(
        eventHandlerKind: WinRTEventHandlerKind?,
        eventHandlerTypeName: String,
        typeArguments: List<KotlinProjectionAbiTypeBinding>,
    ): KotlinProjectionDelegateInvokeShape? {
        val interfaceId = when (eventHandlerKind) {
            WinRTEventHandlerKind.EventHandler ->
                if (typeArguments.isEmpty()) IID.EventHandler else Guid(IID.EVENT_HANDLER_GENERIC)
            WinRTEventHandlerKind.TypedEventHandler -> Guid(IID.TYPED_EVENT_HANDLER_GENERIC)
            WinRTEventHandlerKind.VectorChangedEventHandler -> Guid("0C051752-9FBF-4C70-AA0C-0E4C82D9A761")
            WinRTEventHandlerKind.BindableVectorChangedEventHandler -> Guid("624CD4E1-D007-43B1-9C03-AF4D3E6258C4")
            WinRTEventHandlerKind.MapChangedEventHandler -> Guid("179517F3-94EE-41F8-BDDC-768A895544F3")
            else -> null
        }
        val parameters = when (eventHandlerKind) {
            WinRTEventHandlerKind.EventHandler -> listOf(
                KotlinProjectionAbiParameterBinding(
                    "sender",
                    KotlinProjectionAbiTypeBinding(KotlinProjectionAbiValueKind.Object, "Any", "System.Object"),
                ),
                KotlinProjectionAbiParameterBinding(
                    "args",
                    typeArguments.getOrNull(0) ?: KotlinProjectionAbiTypeBinding(KotlinProjectionAbiValueKind.Unsupported, "T0"),
                ),
            )
            WinRTEventHandlerKind.TypedEventHandler -> listOf(
                KotlinProjectionAbiParameterBinding(
                    "sender",
                    typeArguments.getOrNull(0) ?: KotlinProjectionAbiTypeBinding(KotlinProjectionAbiValueKind.Unsupported, "T0"),
                ),
                KotlinProjectionAbiParameterBinding(
                    "args",
                    typeArguments.getOrNull(1) ?: KotlinProjectionAbiTypeBinding(KotlinProjectionAbiValueKind.Unsupported, "T1"),
                ),
            )
            WinRTEventHandlerKind.VectorChangedEventHandler -> listOf(
                KotlinProjectionAbiParameterBinding(
                    "sender",
                    KotlinProjectionAbiTypeBinding(
                        KotlinProjectionAbiValueKind.ProjectedInterface,
                        "Windows.Foundation.Collections.IObservableVector",
                        "Windows.Foundation.Collections.IObservableVector",
                        interfaceId = Guid("5917EB53-50B4-4A0D-B309-65862B3F1DBC"),
                        typeArguments = listOf(
                            typeArguments.getOrNull(0)
                                ?: KotlinProjectionAbiTypeBinding(KotlinProjectionAbiValueKind.Unsupported, "T0"),
                        ),
                    ),
                ),
                KotlinProjectionAbiParameterBinding(
                    "event",
                    KotlinProjectionAbiTypeBinding(KotlinProjectionAbiValueKind.Object, "Any", "System.Object"),
                ),
            )
            WinRTEventHandlerKind.BindableVectorChangedEventHandler -> {
                val ownerTypeName = bindableObservableVectorTypeNameFor(eventHandlerTypeName)
                listOf(
                    KotlinProjectionAbiParameterBinding(
                        "vector",
                        KotlinProjectionAbiTypeBinding(
                            KotlinProjectionAbiValueKind.ProjectedInterface,
                            ownerTypeName,
                            ownerTypeName,
                            interfaceId = Guid("FE1EB536-7E7F-4F90-AC9A-474984AAE512"),
                        ),
                    ),
                    KotlinProjectionAbiParameterBinding(
                        "event",
                        KotlinProjectionAbiTypeBinding(KotlinProjectionAbiValueKind.Object, "Any", "System.Object"),
                    ),
                )
            }
            WinRTEventHandlerKind.MapChangedEventHandler -> {
                val keyBinding = typeArguments.getOrNull(0)
                    ?: KotlinProjectionAbiTypeBinding(KotlinProjectionAbiValueKind.Unsupported, "T0")
                val valueBinding = typeArguments.getOrNull(1)
                    ?: KotlinProjectionAbiTypeBinding(KotlinProjectionAbiValueKind.Unsupported, "T1")
                listOf(
                    KotlinProjectionAbiParameterBinding(
                        "sender",
                        KotlinProjectionAbiTypeBinding(
                            KotlinProjectionAbiValueKind.ProjectedInterface,
                            "Windows.Foundation.Collections.IObservableMap",
                            "Windows.Foundation.Collections.IObservableMap",
                            interfaceId = Guid("65DF2BF5-BF39-41B5-AEBE-5D7E0513B129"),
                            typeArguments = listOf(keyBinding, valueBinding),
                        ),
                    ),
                    KotlinProjectionAbiParameterBinding(
                        "event",
                        KotlinProjectionAbiTypeBinding(
                            KotlinProjectionAbiValueKind.ProjectedInterface,
                            "Windows.Foundation.Collections.IMapChangedEventArgs",
                            "Windows.Foundation.Collections.IMapChangedEventArgs",
                            interfaceId = Guid("9939F4DF-050A-4C0F-AA60-77075F9C4777"),
                            typeArguments = listOf(keyBinding),
                        ),
                    ),
                )
            }
            else -> return null
        }
        return KotlinProjectionDelegateInvokeShape(
            interfaceId = interfaceId,
            parameterBindings = parameters,
            returnBinding = KotlinProjectionAbiTypeBinding(KotlinProjectionAbiValueKind.Unit, "Unit"),
        )
    }

    private fun bindableObservableVectorTypeNameFor(eventHandlerTypeName: String): String =
        if (eventHandlerTypeName.substringBefore('<').removeSuffix("?").startsWith("Windows.UI.Xaml.Interop.")) {
            "Windows.UI.Xaml.Interop.IBindableObservableVector"
        } else {
            "Microsoft.UI.Xaml.Interop.IBindableObservableVector"
        }

    private fun mappedReferenceGenericInterfaceId(kind: KotlinProjectionAbiValueKind): Guid? =
        when (kind) {
            KotlinProjectionAbiValueKind.Reference -> IREFERENCE_GENERIC_INTERFACE_ID
            KotlinProjectionAbiValueKind.ReferenceArray -> IREFERENCE_ARRAY_GENERIC_INTERFACE_ID
            else -> null
        }

    private fun externalProjectedInterfaceId(
        rawTypeName: String,
        resolvedTypeName: String,
    ): Guid? =
        when (resolvedTypeName.substringBefore('<').removeSuffix("?")) {
            "Windows.Foundation.Collections.IObservableVector",
            rawTypeName.takeIf { it == "Windows.Foundation.Collections.IObservableVector" } ->
                Guid("5917EB53-50B4-4A0D-B309-65862B3F1DBC")
            "Microsoft.UI.Xaml.Interop.IBindableObservableVector",
            rawTypeName.takeIf { it == "Microsoft.UI.Xaml.Interop.IBindableObservableVector" },
            "Windows.UI.Xaml.Interop.IBindableObservableVector",
            rawTypeName.takeIf { it == "Windows.UI.Xaml.Interop.IBindableObservableVector" } ->
                Guid("FE1EB536-7E7F-4F90-AC9A-474984AAE512")
            else -> null
        }
}
