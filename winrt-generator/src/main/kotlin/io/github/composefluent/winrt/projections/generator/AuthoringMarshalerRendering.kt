package io.github.composefluent.winrt.projections.generator

import com.squareup.kotlinpoet.ANY
import com.squareup.kotlinpoet.ClassName
import com.squareup.kotlinpoet.CodeBlock
import com.squareup.kotlinpoet.FunSpec
import com.squareup.kotlinpoet.KModifier
import com.squareup.kotlinpoet.ParameterizedTypeName.Companion.parameterizedBy
import com.squareup.kotlinpoet.PropertySpec
import com.squareup.kotlinpoet.TypeSpec
import com.squareup.kotlinpoet.asClassName

internal fun KotlinProjectionSupportRenderer.authoringWrapperObject(plan: KotlinTypeProjectionPlan): TypeSpec {
    val projectedType = projectionClassNameForQualifiedName(plan.type.qualifiedName)
    return TypeSpec.objectBuilder(authoringWrapperClassName(plan))
        .addModifiers(KModifier.INTERNAL)
        .addProperty(
            PropertySpec.builder("projectedTypeName", String::class)
                .initializer("%S", plan.type.qualifiedName)
                .build(),
        )
        .addProperty(
            PropertySpec.builder("metadataTypeName", String::class)
                .initializer("%S", "ABI.${plan.type.qualifiedName}")
                .build(),
        )
        .addProperty(
            PropertySpec.builder("defaultInterfaceName", String::class.asClassName().copy(nullable = true))
                .initializer("%L", nullableStringCode(plan.defaultInterfaceName))
                .build(),
        )
        .addFunction(
            FunSpec.builder("wrap")
                .addParameter("instance", IINSPECTABLE_REFERENCE_CLASS_NAME)
                .returns(projectedType)
                .addCode(
                    CodeBlock.of(
                        """
                            return %T.findObject(instance.pointer.asRawAddress(), %T::class)
                                ?: error(%S)
                            """.trimIndent() + "\n",
                        COM_WRAPPERS_SUPPORT_CLASS_NAME,
                        projectedType,
                        "Authored ABI instance for ${plan.type.qualifiedName} is not backed by a registered Kotlin authored object.",
                    ),
                )
                .build(),
        )
        .addFunction(
            FunSpec.builder("fromAbi")
                .addParameter("pointer", RAW_ADDRESS_CLASS_NAME)
                .returns(projectedType.copy(nullable = true))
                .addCode(
                    CodeBlock.of(
                        """
                            if (%T.isNull(pointer)) return null
                            return wrap(%T(pointer.asRawComPtr()))
                            """.trimIndent() + "\n",
                        PLATFORM_ABI_CLASS_NAME,
                        IINSPECTABLE_REFERENCE_CLASS_NAME,
                    ),
                )
                .build(),
        )
        .build()
}

internal fun KotlinProjectionSupportRenderer.authoringWrapperLookupFunction(entries: List<KotlinTypeProjectionPlan>): FunSpec {
    val code = CodeBlock.builder()
    code.add("return when (runtimeClassName) {\n")
    code.indent()
    entries.forEach { plan ->
        code.add("%S -> %T.fromAbi(pointer)\n", plan.type.qualifiedName, ClassName(SUPPORT_PACKAGE, authoringWrapperClassName(plan)))
    }
    code.add("else -> null\n")
    code.unindent()
    code.add("}\n")
    return FunSpec.builder("fromAbi")
        .addParameter("runtimeClassName", String::class)
        .addParameter("pointer", RAW_ADDRESS_CLASS_NAME)
        .returns(ANY.copy(nullable = true))
        .addCode(code.build())
        .build()
}

internal fun KotlinProjectionSupportRenderer.authoringAbiClassObject(plan: KotlinTypeProjectionPlan): TypeSpec {
    val projectedType = projectionClassNameForQualifiedName(plan.type.qualifiedName)
    val wrapperType = ClassName(SUPPORT_PACKAGE, authoringWrapperClassName(plan))
    val defaultInterfaceCode = plan.defaultInterfaceName
        ?.let { authoringInterfaceIdCode(it, plan) }
        ?: CodeBlock.of("%T.IInspectable", IID_CLASS_NAME)
    return TypeSpec.objectBuilder(authoringAbiClassName(plan))
        .addModifiers(KModifier.INTERNAL)
        .addProperty(
            PropertySpec.builder("projectedTypeName", String::class)
                .initializer("%S", plan.type.qualifiedName)
                .build(),
        )
        .addProperty(
            PropertySpec.builder("abiTypeName", String::class)
                .initializer("%S", "ABI.${plan.type.qualifiedName}")
                .build(),
        )
        .addProperty(
            PropertySpec.builder("defaultInterfaceId", GUID_CLASS_NAME)
                .initializer("%L", defaultInterfaceCode)
                .build(),
        )
        .addFunction(
            FunSpec.builder("CreateMarshaler")
                .addParameter("value", projectedType.copy(nullable = true))
                .returns(COM_OBJECT_REFERENCE_CLASS_NAME.copy(nullable = true))
                .addCode("return CreateMarshaler2(value, defaultInterfaceId)\n")
                .build(),
        )
        .addFunction(
            FunSpec.builder("CreateMarshaler2")
                .addParameter("value", projectedType.copy(nullable = true))
                .addParameter("interfaceId", GUID_CLASS_NAME)
                .returns(COM_OBJECT_REFERENCE_CLASS_NAME.copy(nullable = true))
                .addCode("return value?.let { %T.tryUnwrapObject(it) ?: %T.createCCWForObject(it, interfaceId) }\n", COM_WRAPPERS_SUPPORT_CLASS_NAME, COM_WRAPPERS_SUPPORT_CLASS_NAME)
                .build(),
        )
        .addFunction(
            FunSpec.builder("GetAbi")
                .addParameter("marshaler", COM_OBJECT_REFERENCE_CLASS_NAME.copy(nullable = true))
                .returns(RAW_ADDRESS_CLASS_NAME)
                .addCode("return marshaler?.pointer?.let({ it.asRawAddress() }) ?: %T.nullPointer\n", PLATFORM_ABI_CLASS_NAME)
                .build(),
        )
        .addFunction(
            FunSpec.builder("FromAbi")
                .addParameter("pointer", RAW_ADDRESS_CLASS_NAME)
                .returns(projectedType.copy(nullable = true))
                .addCode("return %T.fromAbi(pointer)\n", wrapperType)
                .build(),
        )
        .addFunction(
            FunSpec.builder("FromManaged")
                .addParameter("value", projectedType.copy(nullable = true))
                .returns(RAW_ADDRESS_CLASS_NAME)
                .addCode(
                    CodeBlock.of(
                        """
                            val marshaler = CreateMarshaler(value) ?: return %T.nullPointer
                            return try {
                                marshaler.acquireOwnedPointer().asRawAddress()
                            } finally {
                                marshaler.close()
                            }
                            """.trimIndent() + "\n",
                        PLATFORM_ABI_CLASS_NAME,
                    ),
                )
                .build(),
        )
        .addFunction(
            FunSpec.builder("CopyAbi")
                .addParameter("marshaler", COM_OBJECT_REFERENCE_CLASS_NAME.copy(nullable = true))
                .addParameter("destination", RAW_ADDRESS_CLASS_NAME)
                .addCode("%T.writePointer(destination, GetAbi(marshaler))\n", PLATFORM_ABI_CLASS_NAME)
                .build(),
        )
        .addFunction(
            FunSpec.builder("DisposeMarshaler")
                .addParameter("marshaler", COM_OBJECT_REFERENCE_CLASS_NAME.copy(nullable = true))
                .addCode("marshaler?.close()\n")
                .build(),
        )
        .addFunction(
            FunSpec.builder("DisposeAbi")
                .addParameter("pointer", RAW_ADDRESS_CLASS_NAME)
                .addCode(
                    CodeBlock.of(
                        """
                            if (!%T.isNull(pointer)) {
                                %T(pointer.asRawComPtr()).close()
                            }
                            """.trimIndent() + "\n",
                        PLATFORM_ABI_CLASS_NAME,
                        IUNKNOWN_REFERENCE_CLASS_NAME,
                    ),
                )
                .build(),
        )
        .addFunction(authoringAbiClassArrayMarshalerFunction(plan, projectedType, wrapperType))
        .addFunction(authoringAbiClassCreateMarshalerArrayFunction(projectedType))
        .addFunction(authoringAbiClassGetAbiArrayFunction())
        .addFunction(authoringAbiClassFromAbiArrayFunction(projectedType))
        .addFunction(authoringAbiClassCopyAbiArrayFunction(projectedType))
        .addFunction(authoringAbiClassFromManagedArrayFunction(projectedType))
        .addFunction(authoringAbiClassDisposeMarshalerArrayFunction())
        .addFunction(authoringAbiClassDisposeAbiArrayFunction())
        .build()
}

private fun KotlinProjectionSupportRenderer.authoringAbiClassArrayMarshalerFunction(
    plan: KotlinTypeProjectionPlan,
    projectedType: ClassName,
    wrapperType: ClassName,
): FunSpec =
    FunSpec.builder("arrayMarshaler")
        .addModifiers(KModifier.PRIVATE)
        .returns(MARSHALER_CLASS_NAME.parameterizedBy(projectedType))
        .addCode(
            CodeBlock.of(
                """
                    return %T.interfaceType(
                        %T(projectedTypeName, defaultInterfaceId),
                        %T::class,
                    ) { value ->
                        when (value) {
                            is %T -> value
                            is %T -> %T.fromAbi(value.nativeObject.pointer.asRawAddress())
                                ?: error(%S)
                            else -> error(%S)
                        }
                    }
                    """.trimIndent() + "\n",
                MARSHALER_CLASS_NAME,
                WINRT_TYPE_HANDLE_CLASS_NAME,
                projectedType,
                projectedType,
                IWINRT_OBJECT_CLASS_NAME,
                wrapperType,
                "Could not wrap ABI instance for authored type ${plan.type.qualifiedName}.",
                "Could not marshal ABI instance for authored type ${plan.type.qualifiedName}.",
            ),
        )
        .build()

private fun KotlinProjectionSupportRenderer.authoringAbiClassCreateMarshalerArrayFunction(projectedType: ClassName): FunSpec =
    FunSpec.builder("CreateMarshalerArray")
        .addParameter("values", Array::class.asClassName().parameterizedBy(projectedType.copy(nullable = true)).copy(nullable = true))
        .returns(WINRT_ABI_ARRAY_CLASS_NAME.copy(nullable = true))
        .addCode("return arrayMarshaler().createMarshalerArray(values)\n")
        .build()

private fun KotlinProjectionSupportRenderer.authoringAbiClassGetAbiArrayFunction(): FunSpec =
    FunSpec.builder("GetAbiArray")
        .addParameter("marshaler", WINRT_ABI_ARRAY_CLASS_NAME.copy(nullable = true))
        .returns(WINRT_ABI_ARRAY_CLASS_NAME.copy(nullable = true))
        .addCode("return marshaler\n")
        .build()

private fun KotlinProjectionSupportRenderer.authoringAbiClassFromAbiArrayFunction(projectedType: ClassName): FunSpec =
    FunSpec.builder("FromAbiArray")
        .addParameter("length", Int::class)
        .addParameter("data", RAW_ADDRESS_CLASS_NAME)
        .returns(List::class.asClassName().parameterizedBy(projectedType.copy(nullable = true)).copy(nullable = true))
        .addCode("return arrayMarshaler().fromAbiArray(length, data)\n")
        .build()

private fun KotlinProjectionSupportRenderer.authoringAbiClassCopyAbiArrayFunction(projectedType: ClassName): FunSpec =
    FunSpec.builder("CopyAbiArray")
        .addParameter("values", Array::class.asClassName().parameterizedBy(projectedType.copy(nullable = true)))
        .addParameter("marshaler", WINRT_ABI_ARRAY_CLASS_NAME.copy(nullable = true))
        .addCode(
            CodeBlock.of(
                """
                    arrayMarshaler().fromAbiArray(marshaler?.length ?: 0, marshaler?.data ?: %T.nullPointer)
                        ?.forEachIndexed { index, value ->
                            values[index] = value
                        }
                    """.trimIndent() + "\n",
                PLATFORM_ABI_CLASS_NAME,
            ),
        )
        .build()

private fun KotlinProjectionSupportRenderer.authoringAbiClassFromManagedArrayFunction(projectedType: ClassName): FunSpec =
    FunSpec.builder("FromManagedArray")
        .addParameter("values", Array::class.asClassName().parameterizedBy(projectedType.copy(nullable = true)).copy(nullable = true))
        .returns(WINRT_ABI_ARRAY_CLASS_NAME.copy(nullable = true))
        .addCode("return arrayMarshaler().fromManagedArray(values)\n")
        .build()

private fun KotlinProjectionSupportRenderer.authoringAbiClassDisposeMarshalerArrayFunction(): FunSpec =
    FunSpec.builder("DisposeMarshalerArray")
        .addParameter("marshaler", WINRT_ABI_ARRAY_CLASS_NAME.copy(nullable = true))
        .addCode("arrayMarshaler().disposeMarshalerArray(marshaler)\n")
        .build()

private fun KotlinProjectionSupportRenderer.authoringAbiClassDisposeAbiArrayFunction(): FunSpec =
    FunSpec.builder("DisposeAbiArray")
        .addParameter("length", Int::class)
        .addParameter("data", RAW_ADDRESS_CLASS_NAME)
        .addCode("arrayMarshaler().disposeAbiArray(length, data)\n")
        .build()

internal fun KotlinProjectionSupportRenderer.authoringAbiClassFromAbiLookupFunction(entries: List<KotlinTypeProjectionPlan>): FunSpec {
    val code = CodeBlock.builder()
    code.add("return when (runtimeClassName) {\n")
    code.indent()
    entries.forEach { plan ->
        code.add("%S -> %T.FromAbi(pointer)\n", plan.type.qualifiedName, ClassName(SUPPORT_PACKAGE, authoringAbiClassName(plan)))
    }
    code.add("else -> null\n")
    code.unindent()
    code.add("}\n")
    return FunSpec.builder("FromAbi")
        .addParameter("runtimeClassName", String::class)
        .addParameter("pointer", RAW_ADDRESS_CLASS_NAME)
        .returns(ANY.copy(nullable = true))
        .addCode(code.build())
        .build()
}

private fun KotlinProjectionSupportRenderer.authoringWrapperClassName(plan: KotlinTypeProjectionPlan): String =
    "_AuthoringWrapper_" + plan.type.qualifiedName
        .replace('.', '_')
        .replace('`', '_')

private fun KotlinProjectionSupportRenderer.authoringAbiClassName(plan: KotlinTypeProjectionPlan): String =
    "_AuthoringAbiClass_" + plan.type.qualifiedName
        .replace('.', '_')
        .replace('`', '_')
