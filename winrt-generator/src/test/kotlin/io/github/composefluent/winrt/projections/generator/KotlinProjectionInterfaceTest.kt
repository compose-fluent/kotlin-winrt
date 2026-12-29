package io.github.composefluent.winrt.projections.generator


import com.squareup.kotlinpoet.CodeBlock
import com.squareup.kotlinpoet.ClassName
import io.github.composefluent.winrt.metadata.WinRTActivationShape
import io.github.composefluent.winrt.metadata.WinRTCustomAttributeDefinition
import io.github.composefluent.winrt.metadata.WinRTEnumMemberDefinition
import io.github.composefluent.winrt.metadata.WinRTFieldDefinition
import io.github.composefluent.winrt.metadata.WinRTGenericParameterDefinition
import io.github.composefluent.winrt.metadata.WinRTIntegralType
import io.github.composefluent.winrt.metadata.WinRTInterfaceImplementationDefinition
import io.github.composefluent.winrt.metadata.WinRTMetadataModel
import io.github.composefluent.winrt.metadata.WinRTMethodDefinition
import io.github.composefluent.winrt.metadata.WinRTNamespace
import io.github.composefluent.winrt.metadata.WinRTParameterDefinition
import io.github.composefluent.winrt.metadata.WinRTPropertyDefinition
import io.github.composefluent.winrt.metadata.WinRTTypeDefinition
import io.github.composefluent.winrt.metadata.WinRTTypeLayout
import io.github.composefluent.winrt.metadata.WinRTTypeLayoutKind
import io.github.composefluent.winrt.metadata.WinRTTypeKind
import io.github.composefluent.winrt.metadata.WinRTEventDefinition
import io.github.composefluent.winrt.runtime.Guid
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class KotlinProjectionInterfaceTest {
    @Test
    fun generator_orders_interface_slots_across_properties_events_and_methods() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IMixedStatics",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555555"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "Start",
                                    returnTypeName = "Unit",
                                    methodRowId = 101,
                                ),
                            ),
                            properties = listOf(
                                WinRTPropertyDefinition(
                                    name = "Current",
                                    typeName = "String",
                                    getterMethodName = "get_Current",
                                    getterMethodRowId = 100,
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val contents = KotlinProjectionGenerator()
            .generate(model)
            .single { it.relativePath.endsWith("IMixedStatics.kt") }
            .contents

        assertTrue(contents.contains("const val CURRENT_GETTER_SLOT: Int = 6"))
        assertTrue(contents.contains("const val START_SLOT: Int = 7"))
    }

    @Test
    fun generator_emits_single_native_projection_wrapper_for_method_only_interfaces() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "ICalculator",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555555"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "Add",
                                    returnTypeName = "Int",
                                    parameters = listOf(
                                        WinRTParameterDefinition("left", "Int"),
                                        WinRTParameterDefinition("right", "Int"),
                                    ),
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val contents = KotlinProjectionGenerator().generate(model).single { it.relativePath.endsWith("/ICalculator.kt") }.contents

        assertTrue(contents.contains("TYPE_HANDLE: WinRTTypeHandle"))
        assertTrue(contents.contains("WinRTTypeHandle("))
        assertTrue(contents.contains("private class NativeProjection("))
        assertTrue(contents.contains("WinRTObjectBase<IUnknownReference>(nativeObject, Metadata.TYPE_HANDLE)"))
        assertFalse(contents.contains("override val primaryTypeHandle"))
        assertTrue(contents.contains("fun wrap(instance: IUnknownReference): ICalculator = NativeProjection(instance)"))
        assertTrue(contents.replace(Regex("\\s+"), " ").contains(
            "registerInterfaceProjectionFactory(TYPE_HANDLE) { instance -> NativeProjection(instance) }",
        ))
        assertFalse(contents.contains("return object : ICalculator, IWinRTObject"))
    }

    @Test
    fun generator_marshals_nullable_delegate_setters_without_runtime_proxy_fallback() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IAsyncAction",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555585"),
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition("Sample.Foundation.IAsyncInfo"),
                            ),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "GetResults",
                                    returnTypeName = "Unit",
                                    methodRowId = 8,
                                ),
                            ),
                            properties = listOf(
                                WinRTPropertyDefinition(
                                    name = "Completed",
                                    typeName = "Sample.Foundation.AsyncActionCompletedHandler?",
                                    getterMethodName = "get_Completed",
                                    setterMethodName = "put_Completed",
                                    getterMethodRowId = 6,
                                    setterMethodRowId = 7,
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IAsyncInfo",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555587"),
                            properties = listOf(
                                WinRTPropertyDefinition(
                                    name = "Id",
                                    typeName = "UInt",
                                    getterMethodName = "get_Id",
                                    getterMethodRowId = 9,
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "AsyncActionCompletedHandler",
                            kind = WinRTTypeKind.Delegate,
                            iid = Guid("11111111-2222-3333-4444-555555555586"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "Invoke",
                                    returnTypeName = "Unit",
                                    parameters = listOf(
                                        WinRTParameterDefinition("asyncInfo", "Sample.Foundation.IAsyncAction"),
                                        WinRTParameterDefinition("asyncStatus", "Int"),
                                    ),
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val generated = KotlinProjectionGenerator(emitSupportFiles = true).generate(model)
        val contents = generated.single { it.relativePath.endsWith("IAsyncAction.kt") }.contents
        val support = generated.single { it.relativePath.endsWith("WinRTModulePlatformAbiCall.kt") }.contents

        assertTrue(contents, contents.contains("private class NativeProjection("))
        assertTrue(contents, contents.contains("const val COMPLETED_GETTER_SLOT: Int = 6"))
        assertTrue(contents, contents.contains("const val COMPLETED_SETTER_SLOT: Int = 7"))
        assertTrue(contents, contents.contains("const val GETRESULTS_SLOT: Int = 8"))
        assertTrue(contents, contents.projectionCallSiteCount() > 0)
        assertTrue(contents, contents.contains("val __winrtCallSiteArgument2: AsyncActionCompletedHandler?"))
        assertTrue(support, support.contains("kind = WinRTProjectionAbiTypeKind.COM_REFERENCE"))
        assertFalse(support, support.contains("role = WinRTProjectionAbiCodecRole.CREATE_MARSHALER"))
        assertFalse(contents, contents.contains("IAsyncAction::class.java"))
    }

    @Test
    fun generator_emits_metadata_for_empty_exclusive_interfaces_with_native_projection() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IWidgetFactory",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555556"),
                            isExclusiveTo = true,
                        ),
                    ),
                ),
            ),
        )

        val contents = KotlinProjectionGenerator().generate(model).single().contents

        assertTrue(contents, contents.contains("private class NativeProjection("))
        assertTrue(contents, contents.contains("public companion object Metadata"))
        assertTrue(contents, contents.contains("TYPE_HANDLE: WinRTTypeHandle"))
        assertTrue(contents, contents.contains("fun wrap(instance: IUnknownReference): IWidgetFactory = NativeProjection(instance)"))
        assertFalse(contents, contents.contains("Unresolved"))
    }

    @Test
    fun generator_keeps_empty_interface_native_projection_in_generated_source_when_support_files_are_enabled() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IWidgetFactory",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555556"),
                            isExclusiveTo = true,
                        ),
                    ),
                ),
            ),
        )

        val filesByName = KotlinProjectionGenerator(emitSupportFiles = true)
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
        val interfaceContents = filesByName.getValue("IWidgetFactory.kt").contents
        val manifest = filesByName.getValue("compiler-support.tsv").contents

        assertTrue(interfaceContents, interfaceContents.contains("private class NativeProjection("))
        assertTrue(interfaceContents, interfaceContents.contains("fun wrap(instance: IUnknownReference): IWidgetFactory = NativeProjection(instance)"))
        assertFalse(manifest, manifest.contains("interface-native"))
    }

    @Test
    fun generator_keeps_supported_method_property_interface_native_projection_in_generated_source() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IWidget",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555555"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "Add",
                                    returnTypeName = "Int",
                                    parameters = listOf(
                                        WinRTParameterDefinition("left", "Int"),
                                        WinRTParameterDefinition("right", "Int"),
                                    ),
                                    methodRowId = 10,
                                ),
                            ),
                            properties = listOf(
                                WinRTPropertyDefinition(
                                    name = "Title",
                                    typeName = "String",
                                    getterMethodName = "get_Title",
                                    setterMethodName = "put_Title",
                                    getterMethodRowId = 11,
                                    setterMethodRowId = 12,
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val filesByName = KotlinProjectionGenerator(emitSupportFiles = true)
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
        val interfaceContents = filesByName.getValue("IWidget.kt").contents

        assertTrue(interfaceContents, interfaceContents.contains("private class NativeProjection("))
        assertTrue(interfaceContents, interfaceContents.contains("override fun add(left: Int, right: Int): Int"))
        assertTrue(interfaceContents, interfaceContents.contains("override var title: String"))
        assertTrue(interfaceContents, interfaceContents.contains("WinRTProjectionIntrinsic.getString("))
        assertTrue(interfaceContents, interfaceContents.contains("WinRTProjectionIntrinsic.setString("))
        assertFalse(filesByName.containsKey("WinRTModulePlatformAbiCall.kt"))
    }

    @Test
    fun runtime_owned_calls_bypass_expect_and_jvm_actual_module_helpers() {
        val support = KotlinModulePlatformAbiCallSupport(
            ClassName("io.github.composefluent.winrt.projections.support", "WinRTModulePlatformAbiCall"),
        )
        val getter = KotlinRuntimeOwnedProjectionCallSites.catalog.declarations.single { it.functionName == "getString" }
        val setter = KotlinRuntimeOwnedProjectionCallSites.catalog.declarations.single { it.functionName == "setString" }
        val renderer = KotlinProjectionRenderer()
        val getterPlan = renderer.composeTypedProjectionCallSite(
            renderer.requireAbiCallPlan(
                bindingName = getter.functionName,
                returnBinding = KotlinProjectionAbiTypeBinding(KotlinProjectionAbiValueKind.String, "String"),
                parameterBindings = emptyList(),
            ),
        ).plan
        val setterPlan = renderer.composeTypedProjectionCallSite(
            renderer.requireAbiCallPlan(
                bindingName = setter.functionName,
                returnBinding = KotlinProjectionAbiTypeBinding(KotlinProjectionAbiValueKind.Unit, "Unit"),
                parameterBindings = listOf(
                    KotlinProjectionAbiParameterBinding(
                        "value",
                        KotlinProjectionAbiTypeBinding(KotlinProjectionAbiValueKind.String, "String"),
                    ),
                ),
            ),
        ).plan

        support.typedInvocation(
            referenceExpression = "nativeObject",
            slotExpression = CodeBlock.of("9"),
            invocation = KotlinTypedProjectionCallSiteInvocation(
                plan = getterPlan,
                arguments = emptyList(),
            ),
        )
        support.typedInvocation(
            referenceExpression = "nativeObject",
            slotExpression = CodeBlock.of("10"),
            invocation = KotlinTypedProjectionCallSiteInvocation(
                plan = setterPlan,
                arguments = listOf(CodeBlock.of("value")),
            ),
        )

        assertTrue(support.renderFiles(KotlinProjectionGenerationLayout.ExpectActualJvm).isEmpty())
        assertTrue(support.plannedCallNames().isEmpty())
    }

    @Test
    fun descriptor_equivalent_calls_resolve_to_the_runtime_owned_declaration() {
        val support = KotlinModulePlatformAbiCallSupport(
            ClassName("io.github.composefluent.winrt.projections.support", "WinRTModulePlatformAbiCall"),
        )

        val setter = KotlinRuntimeOwnedProjectionCallSites.catalog.declarations.single { it.functionName == "setString" }
        val renderer = KotlinProjectionRenderer()
        val setterPlan = renderer.composeTypedProjectionCallSite(
            renderer.requireAbiCallPlan(
                bindingName = setter.functionName,
                returnBinding = KotlinProjectionAbiTypeBinding(KotlinProjectionAbiValueKind.Unit, "Unit"),
                parameterBindings = listOf(
                    KotlinProjectionAbiParameterBinding(
                        "value",
                        KotlinProjectionAbiTypeBinding(KotlinProjectionAbiValueKind.String, "String"),
                    ),
                ),
            ),
        ).plan
        val call = support.typedInvocation(
            referenceExpression = "nativeObject",
            slotExpression = CodeBlock.of("10"),
            invocation = KotlinTypedProjectionCallSiteInvocation(
                plan = setterPlan,
                arguments = listOf(CodeBlock.of("value")),
            ),
        )

        assertTrue(call.toString().contains("WinRTProjectionIntrinsic.setString("))
        assertTrue(support.renderFiles(KotlinProjectionGenerationLayout.ExpectActualJvm).isEmpty())
        assertTrue(support.plannedCallNames().isEmpty())
    }

    @Test
    fun generator_routes_single_use_projected_object_members_through_inline_call_sites() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Xaml",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Xaml",
                            name = "IElement",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555561"),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Xaml",
                            name = "Element",
                            kind = WinRTTypeKind.RuntimeClass,
                            iid = Guid("11111111-2222-3333-4444-555555555562"),
                            defaultInterfaceName = "Sample.Xaml.IElement",
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition("Sample.Xaml.IElement", isDefault = true),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Xaml",
                            name = "IPanel",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555563"),
                            properties = listOf(
                                WinRTPropertyDefinition(
                                    name = "Content",
                                    typeName = "Sample.Xaml.Element",
                                    getterMethodName = "get_Content",
                                    setterMethodName = "put_Content",
                                    getterMethodRowId = 10,
                                    setterMethodRowId = 11,
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val filesByName = KotlinProjectionGenerator(emitSupportFiles = true)
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
        val interfaceContents = filesByName.getValue("IPanel.kt").contents

        assertTrue(interfaceContents, interfaceContents.contains("private class NativeProjection("))
        assertEquals(2, interfaceContents.projectionCallSiteCount())
        assertTrue(interfaceContents, interfaceContents.contains("val __winrtCallSiteResult: Element?"))
        assertTrue(interfaceContents, interfaceContents.contains("val __winrtCallSiteArgument2: Element?"))
        assertTrue(interfaceContents, interfaceContents.contains("winRTProjectionCallSiteArguments"))
        assertFalse(interfaceContents, interfaceContents.contains("WinRTModulePlatformAbiCall."))
        assertFalse(interfaceContents, interfaceContents.contains("WinRTProjectionIntrinsic.getNullableProjectedRuntimeClass"))
        assertFalse(filesByName.containsKey("WinRTModulePlatformAbiCall.kt"))
    }

    @Test
    fun generator_routes_runtime_owned_floating_point_getters_and_setters_directly() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IRange",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555557"),
                            properties = listOf(
                                WinRTPropertyDefinition(
                                    name = "Minimum",
                                    typeName = "Double",
                                    getterMethodName = "get_Minimum",
                                    setterMethodName = "put_Minimum",
                                    getterMethodRowId = 10,
                                    setterMethodRowId = 11,
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val filesByName = KotlinProjectionGenerator(emitSupportFiles = true)
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
        val interfaceContents = filesByName.getValue("IRange.kt").contents

        assertTrue(interfaceContents, interfaceContents.contains("private class NativeProjection("))
        assertTrue(interfaceContents, interfaceContents.contains("WinRTProjectionIntrinsic.getDouble"))
        assertEquals(0, interfaceContents.projectionCallSiteCount())
        assertTrue(interfaceContents, interfaceContents.contains("WinRTProjectionIntrinsic.setDouble("))
        assertFalse(interfaceContents, interfaceContents.contains("Fixed WinRT ABI call"))

        assertFalse(interfaceContents, interfaceContents.contains("WinRTModulePlatformAbiCall.setDouble"))
        assertFalse(filesByName.containsKey("WinRTModulePlatformAbiCall.kt"))
        assertFalse(interfaceContents, interfaceContents.contains("wrapGeneratedInterfaceProjection(TYPE_HANDLE, instance) as IRange"))
    }

    @Test
    fun generator_merges_float_string_unit_interface_methods_into_annotated_module_call_sites() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IKeyFrameAnimation",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555558"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "InsertExpressionKeyFrame",
                                    returnTypeName = "Unit",
                                    parameters = listOf(
                                        WinRTParameterDefinition("normalizedProgressKey", "Float"),
                                        WinRTParameterDefinition("value", "String"),
                                    ),
                                    methodRowId = 13,
                                ),
                                WinRTMethodDefinition(
                                    name = "InsertExpressionKeyFrame2",
                                    returnTypeName = "Unit",
                                    parameters = listOf(
                                        WinRTParameterDefinition("normalizedProgressKey", "Float"),
                                        WinRTParameterDefinition("value", "String"),
                                    ),
                                    methodRowId = 15,
                                ),
                                WinRTMethodDefinition(
                                    name = "InsertExpressionKeyFrame",
                                    returnTypeName = "Unit",
                                    parameters = listOf(
                                        WinRTParameterDefinition("normalizedProgressKey", "Float"),
                                        WinRTParameterDefinition("value", "String"),
                                        WinRTParameterDefinition("easingFunction", "Sample.Foundation.CompositionEasingFunction"),
                                    ),
                                    methodRowId = 14,
                                ),
                                WinRTMethodDefinition(
                                    name = "InsertExpressionKeyFrame2",
                                    returnTypeName = "Unit",
                                    parameters = listOf(
                                        WinRTParameterDefinition("normalizedProgressKey", "Float"),
                                        WinRTParameterDefinition("value", "String"),
                                        WinRTParameterDefinition("easingFunction", "Sample.Foundation.CompositionEasingFunction"),
                                    ),
                                    methodRowId = 16,
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "ICompositionEasingFunction",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555562"),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "CompositionEasingFunction",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Sample.Foundation.ICompositionEasingFunction",
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition("Sample.Foundation.ICompositionEasingFunction", isDefault = true),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val filesByName = KotlinProjectionGenerator(emitSupportFiles = true)
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
        val interfaceContents = filesByName.getValue("IKeyFrameAnimation.kt").contents
        val moduleAbiContents = filesByName["WinRTModulePlatformAbiCall.kt"]?.contents.orEmpty()

        assertTrue(interfaceContents, interfaceContents.contains("private class NativeProjection("))
        assertEquals(4, Regex("WinRTModulePlatformAbiCall\\.callSite_[a-f0-9]+\\(").findAll(interfaceContents).count())
        assertEquals(2, moduleAbiContents.projectionCallSiteCount())
        val normalizedModuleAbi = moduleAbiContents.normalizedSource()
        assertTrue(moduleAbiContents, normalizedModuleAbi.contains("arg0: Float, arg1: String"))
        assertTrue(moduleAbiContents, normalizedModuleAbi.contains("arg2: CompositionEasingFunction"))
        assertTrue(moduleAbiContents, moduleAbiContents.contains("Lowered while compiling the generated WinRT module"))
        assertFalse(moduleAbiContents, moduleAbiContents.contains("WinRTProjectionIntrinsic.callUnit("))
        assertFalse(interfaceContents, interfaceContents.contains("callUnitWith"))
        assertTrue(interfaceContents, interfaceContents.contains("normalizedProgressKey,"))
        assertTrue(interfaceContents, interfaceContents.contains("value,"))
        assertFalse(moduleAbiContents, moduleAbiContents.contains("kind = WinRTProjectionAbiTypeKind.COM_REFERENCE"))
        assertFalse(moduleAbiContents, moduleAbiContents.contains("role = WinRTProjectionAbiCodecRole.TO_ABI"))
        assertFalse(interfaceContents, interfaceContents.contains("easingFunction as IWinRTObject,"))
        assertFalse(interfaceContents, interfaceContents.contains("HString.createReference(value)"))
        assertFalse(interfaceContents, interfaceContents.contains("ComVtableInvoker.invokeGenericArgs"))
    }

    @Test
    fun generator_marks_low_frequency_descriptor_unit_shape_at_the_call_point() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IKeyFrameAnimation",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555578"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "InsertExpressionKeyFrame",
                                    returnTypeName = "Unit",
                                    parameters = listOf(
                                        WinRTParameterDefinition("normalizedProgressKey", "Float"),
                                        WinRTParameterDefinition("value", "String"),
                                    ),
                                    methodRowId = 13,
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val filesByName = KotlinProjectionGenerator(emitSupportFiles = true)
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
        val interfaceContents = filesByName.getValue("IKeyFrameAnimation.kt").contents

        assertTrue(interfaceContents, interfaceContents.contains("kotlin.run {"))
        assertEquals(1, interfaceContents.projectionCallSiteCount())
        assertTrue(interfaceContents, interfaceContents.contains("val __winrtCallSiteArgument2: Float = normalizedProgressKey"))
        assertTrue(interfaceContents, interfaceContents.normalizedSource().contains("val __winrtCallSiteArgument3: String = value"))
        assertFalse(interfaceContents, interfaceContents.contains("withWinRTHStringReference("))
        assertFalse(interfaceContents, interfaceContents.contains("requireSuccess()"))
        assertFalse(interfaceContents, interfaceContents.contains("WinRTModulePlatformAbiCall.callUnit_Float_String("))
        assertFalse(interfaceContents, interfaceContents.contains("WinRTProjectionIntrinsic.callUnit("))
        assertFalse(interfaceContents, interfaceContents.contains("fun __winrtCallSite_"))
        assertFalse(filesByName.containsKey("WinRTModulePlatformAbiCall.kt"))
        assertFalse(interfaceContents, interfaceContents.contains("ComVtableInvoker.invokeGenericArgs"))
    }

    fun generator_routes_string_float_unit_interface_methods_through_projection_intrinsic() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "ICompositionPropertySet",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555559"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "InsertScalar",
                                    returnTypeName = "Unit",
                                    parameters = listOf(
                                        WinRTParameterDefinition("propertyName", "String"),
                                        WinRTParameterDefinition("value", "Float"),
                                    ),
                                    methodRowId = 15,
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val filesByName = KotlinProjectionGenerator(emitSupportFiles = true)
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
        val interfaceContents = filesByName.getValue("ICompositionPropertySet.kt").contents
        val moduleAbiContents = filesByName.getValue("WinRTModulePlatformAbiCall.kt").contents

        assertTrue(interfaceContents, interfaceContents.contains("private class NativeProjection("))
        assertTrue(interfaceContents, interfaceContents.contains("WinRTModulePlatformAbiCall.callUnit_String_Float("))
        assertTrue(moduleAbiContents, moduleAbiContents.contains("WinRTProjectionIntrinsic.callUnit("))
        assertTrue(moduleAbiContents, moduleAbiContents.contains("\"String,Float\""))
        assertFalse(interfaceContents, interfaceContents.contains("callUnitWith"))
        assertTrue(interfaceContents, interfaceContents.contains("propertyName,"))
        assertTrue(interfaceContents, interfaceContents.contains("value,"))
        assertFalse(interfaceContents, interfaceContents.contains("HString.createReference(propertyName)"))
        assertFalse(interfaceContents, interfaceContents.contains("ComVtableInvoker.invokeGenericArgs"))
    }

    @Test
    fun generator_marks_single_use_double_double_unit_method_at_the_call_point() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IRangeBaseOverrides",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555561"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "OnValueChanged",
                                    returnTypeName = "Unit",
                                    parameters = listOf(
                                        WinRTParameterDefinition("oldValue", "Double"),
                                        WinRTParameterDefinition("newValue", "Double"),
                                    ),
                                    methodRowId = 17,
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val filesByName = KotlinProjectionGenerator(emitSupportFiles = true)
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
        val interfaceContents = filesByName.getValue("IRangeBaseOverrides.kt").contents

        assertTrue(interfaceContents, interfaceContents.contains("private class NativeProjection("))
        assertEquals(1, interfaceContents.projectionCallSiteCount())
        assertTrue(interfaceContents, interfaceContents.contains("Double = oldValue"))
        assertTrue(interfaceContents, interfaceContents.contains("Double = newValue"))
        assertFalse(interfaceContents, interfaceContents.contains("WinRTProjectionIntrinsic.callUnit("))
        assertTrue(interfaceContents, interfaceContents.contains("winRTProjectionCallSiteArguments"))
        assertFalse(filesByName.containsKey("WinRTModulePlatformAbiCall.kt"))
        assertFalse(interfaceContents, interfaceContents.contains("ComVtableInvoker.invokeGenericArgs"))
    }

    @Test
    fun generator_marks_distinct_single_use_boolean_and_scalar_returns_at_the_call_points() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "ICompositionPropertySet",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555564"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "HasProperty",
                                    returnTypeName = "Boolean",
                                    parameters = listOf(
                                        WinRTParameterDefinition("propertyName", "String"),
                                    ),
                                    methodRowId = 18,
                                ),
                                WinRTMethodDefinition(
                                    name = "GetScalar",
                                    returnTypeName = "Float",
                                    parameters = listOf(
                                        WinRTParameterDefinition("propertyName", "String"),
                                    ),
                                    methodRowId = 19,
                                ),
                                WinRTMethodDefinition(
                                    name = "GetLevel",
                                    returnTypeName = "Short",
                                    parameters = listOf(
                                        WinRTParameterDefinition("propertyName", "String"),
                                    ),
                                    methodRowId = 20,
                                ),
                                WinRTMethodDefinition(
                                    name = "GetFlags",
                                    returnTypeName = "Byte",
                                    parameters = listOf(
                                        WinRTParameterDefinition("propertyName", "String"),
                                    ),
                                    methodRowId = 21,
                                ),
                                WinRTMethodDefinition(
                                    name = "GetKind",
                                    returnTypeName = "UByte",
                                    parameters = listOf(
                                        WinRTParameterDefinition("propertyName", "String"),
                                    ),
                                    methodRowId = 22,
                                ),
                                WinRTMethodDefinition(
                                    name = "GetCode",
                                    returnTypeName = "UShort",
                                    parameters = listOf(
                                        WinRTParameterDefinition("propertyName", "String"),
                                    ),
                                    methodRowId = 23,
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val filesByName = KotlinProjectionGenerator(emitSupportFiles = true)
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
        val interfaceContents = filesByName.getValue("ICompositionPropertySet.kt").contents

        assertTrue(interfaceContents, interfaceContents.contains("private class NativeProjection("))
        assertEquals(6, interfaceContents.projectionCallSiteCount())
        val normalizedInterface = interfaceContents.normalizedSource()
        listOf("readInt8", "readInt16", "readFloat", "toUByte()", "toUShort()").forEach { conversion ->
            assertFalse(interfaceContents, normalizedInterface.contains(conversion))
        }
        assertEquals(0, Regex("withWinRTHStringReference\\(").findAll(normalizedInterface).count())
        assertFalse(interfaceContents, interfaceContents.contains("WinRTProjectionIntrinsic.callBoolean("))
        assertFalse(interfaceContents, interfaceContents.contains("WinRTProjectionIntrinsic.callScalar("))
        assertTrue(interfaceContents, interfaceContents.contains("winRTProjectionCallSiteArguments"))
        assertFalse(filesByName.containsKey("WinRTModulePlatformAbiCall.kt"))
        assertFalse(interfaceContents, interfaceContents.contains("ComVtableInvoker.invokeArgs"))
        assertFalse(interfaceContents, interfaceContents.contains("ComVtableInvoker.invokeGenericArgs"))
    }

    @Test
    fun generator_merges_string_projected_object_unit_methods_into_annotated_module_call_sites() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "ICompositionAnimation",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555560"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "SetReferenceParameter",
                                    returnTypeName = "Unit",
                                    parameters = listOf(
                                        WinRTParameterDefinition("key", "String"),
                                        WinRTParameterDefinition("compositionObject", "Sample.Foundation.CompositionObject"),
                                    ),
                                    methodRowId = 16,
                                ),
                                WinRTMethodDefinition(
                                    name = "SetReferenceParameter2",
                                    returnTypeName = "Unit",
                                    parameters = listOf(
                                        WinRTParameterDefinition("key", "String"),
                                        WinRTParameterDefinition("compositionObject", "Sample.Foundation.CompositionObject"),
                                    ),
                                    methodRowId = 17,
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "ICompositionObject",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555563"),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "CompositionObject",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Sample.Foundation.ICompositionObject",
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition("Sample.Foundation.ICompositionObject", isDefault = true),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val filesByName = KotlinProjectionGenerator(emitSupportFiles = true)
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
        val interfaceContents = filesByName.getValue("ICompositionAnimation.kt").contents
        val moduleAbiContents = filesByName.getValue("WinRTModulePlatformAbiCall.kt").contents

        assertTrue(interfaceContents, interfaceContents.contains("private class NativeProjection("))
        assertEquals(2, Regex("WinRTModulePlatformAbiCall\\.callSite_[a-f0-9]+\\(").findAll(interfaceContents).count())
        assertEquals(1, moduleAbiContents.projectionCallSiteCount())
        assertTrue(moduleAbiContents, moduleAbiContents.normalizedSource().contains("arg0: String, arg1: CompositionObject"))
        assertTrue(moduleAbiContents, moduleAbiContents.contains("Lowered while compiling the generated WinRT module"))
        assertFalse(moduleAbiContents, moduleAbiContents.contains("WinRTProjectionIntrinsic.callUnit("))
        assertFalse(interfaceContents, interfaceContents.contains("callUnitWith"))
        assertTrue(interfaceContents, interfaceContents.contains("key,"))
        assertFalse(moduleAbiContents, moduleAbiContents.contains("kind = WinRTProjectionAbiTypeKind.COM_REFERENCE"))
        assertFalse(moduleAbiContents, moduleAbiContents.contains("role = WinRTProjectionAbiCodecRole.TO_ABI"))
        assertFalse(interfaceContents, interfaceContents.contains("compositionObject as IWinRTObject,"))
        assertFalse(interfaceContents, interfaceContents.contains("HString.createReference(key)"))
        assertFalse(interfaceContents, interfaceContents.contains("ComVtableInvoker.invokeArgs"))
        assertFalse(interfaceContents, interfaceContents.contains("((compositionObject as IWinRTObject).nativeObject.pointer).asRawAddress()"))
    }

    @Test
    fun generator_marks_unsupported_interface_native_projection_calls_at_the_call_points() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "Widget",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Sample.Foundation.IWidget",
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IWidget",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555566"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "Reset",
                                    returnTypeName = "Unit",
                                    methodRowId = 11,
                                ),
                            ),
                            properties = listOf(
                                WinRTPropertyDefinition(
                                    name = "Owner",
                                    typeName = "Sample.Foundation.Widget",
                                    getterMethodName = "get_Owner",
                                    getterMethodRowId = 10,
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val interfaceContents = KotlinProjectionGenerator(emitSupportFiles = true)
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
            .getValue("IWidget.kt")
            .contents

        assertTrue(interfaceContents, interfaceContents.contains("private class NativeProjection("))
        assertTrue(interfaceContents, interfaceContents.contains("fun wrap(instance: IUnknownReference): IWidget = NativeProjection(instance)"))
        assertTrue(interfaceContents, interfaceContents.contains("override fun reset()"))
        assertEquals(1, interfaceContents.projectionCallSiteCount())
        assertTrue(interfaceContents, interfaceContents.contains("WinRTProjectionIntrinsic.invokeVoid("))
        assertTrue(interfaceContents, interfaceContents.contains("winRTProjectionCallSiteArguments"))
        assertTrue(interfaceContents, interfaceContents.normalizedSource().contains("val __winrtCallSiteResult: Widget? = winRTProjectionCallSiteArguments("))
        assertFalse(interfaceContents, interfaceContents.contains("WinRTProjectionIntrinsic.callUnit("))
        assertTrue(interfaceContents, interfaceContents.contains("IWidget.Metadata.RESET_SLOT"))
        assertFalse(interfaceContents, interfaceContents.contains("ComVtableInvoker.invoke(instance = nativeObject.pointer"))
        assertFalse(interfaceContents, interfaceContents.contains("WinRTProjectionIntrinsic.invokeUnit"))
        assertFalse(interfaceContents, interfaceContents.contains("wrapGeneratedInterfaceProjection(TYPE_HANDLE, instance) as IWidget"))
    }

    @Test
    fun generator_fails_interface_native_projection_closed_for_missing_event_remove_accessor() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "EventHandlerCallback",
                            kind = WinRTTypeKind.Delegate,
                            iid = Guid("11111111-2222-3333-4444-555555555567"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "Invoke",
                                    returnTypeName = "Unit",
                                    parameters = listOf(
                                        WinRTParameterDefinition("sender", "Object"),
                                        WinRTParameterDefinition("args", "Object"),
                                    ),
                                    methodRowId = 6,
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IWidget",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555568"),
                            events = listOf(
                                WinRTEventDefinition(
                                    name = "Changed",
                                    delegateTypeName = "Sample.Foundation.EventHandlerCallback",
                                    addMethodName = "add_Changed",
                                    addMethodRowId = 6,
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val error = runCatching {
            KotlinProjectionGenerator(emitSupportFiles = true).generate(model)
        }.exceptionOrNull()

        assertNotNull(error)
        assertTrue(error!!.message.orEmpty().contains("InvalidEventAccessors"))
    }

    @Test
    fun generator_routes_single_use_projected_object_and_collection_members_without_a_module_helper() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IChild",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555558"),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IWidget",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555559"),
                            properties = listOf(
                                WinRTPropertyDefinition(
                                    name = "Child",
                                    typeName = "Sample.Foundation.IChild",
                                    getterMethodName = "get_Child",
                                    getterMethodRowId = 10,
                                ),
                                WinRTPropertyDefinition(
                                    name = "Items",
                                    typeName = "Windows.Foundation.Collections.IVector<String>",
                                    getterMethodName = "get_Items",
                                    getterMethodRowId = 11,
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val filesByName = KotlinProjectionGenerator(emitSupportFiles = true)
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
        val interfaceContents = filesByName.getValue("IWidget.kt").contents
        val supportContents = filesByName.getValue("WinRTModulePlatformAbiCall.kt").contents

        assertTrue(interfaceContents, interfaceContents.contains("val child: IChild?"))
        assertTrue(interfaceContents, interfaceContents.contains("val items: MutableList<String>"))
        assertTrue(interfaceContents, interfaceContents.contains("private class NativeProjection("))
        assertEquals(2, interfaceContents.projectionCallSiteCount())
        assertTrue(
            interfaceContents,
            Regex("val __winrtCallSiteResult: (?:sample\\.foundation\\.)?IChild\\? = winRTProjectionCallSiteArguments\\(")
                .containsMatchIn(interfaceContents.normalizedSource()),
        )
        assertTrue(
            interfaceContents,
            Regex("val __winrtCallSiteResult: (?:kotlin\\.collections\\.)?MutableList<String>\\? = winRTProjectionCallSiteArguments\\(")
                .containsMatchIn(interfaceContents.normalizedSource()),
        )
        assertTrue(interfaceContents, interfaceContents.contains("winRTProjectionCallSiteArguments"))
        assertFalse(interfaceContents, interfaceContents.contains("WinRTModulePlatformAbiCall."))
        assertFalse(interfaceContents, interfaceContents.contains("WinRTProjectionIntrinsic.getNullableProjectedInterface"))
        assertFalse(interfaceContents, interfaceContents.contains("IChild.Metadata::wrap"))
        assertEquals(0, supportContents.projectionCallSiteCount())
        assertTrue(supportContents, supportContents.contains("kind = WinRTProjectionAbiTypeKind.COM_REFERENCE"))
        assertTrue(supportContents, supportContents.contains("role = WinRTProjectionAbiCodecRole.FROM_ABI"))
        val normalizedSupport = supportContents.normalizedSource()
        assertTrue(
            supportContents,
            Regex(
                "internal val (metadata_[a-f0-9]+): WinRTListProjection\\.Descriptor<String> " +
                    "get\\(\\) = Metadata_[a-f0-9]+\\.descriptor",
            ).containsMatchIn(normalizedSupport),
        )
        assertTrue(
            supportContents,
            Regex(
                "private object Metadata_[a-f0-9]+ \\{ public val descriptor: " +
                    "WinRTListProjection\\.Descriptor<String> = " +
                    "WinRTListProjection\\.descriptor\\(WinRTReferenceValueAdapters\\.string\\)",
            ).containsMatchIn(normalizedSupport),
        )
        assertTrue(
            supportContents,
            Regex("WinRTListProjection\\.fromAbi\\(__abi, WinRTModulePlatformAbiCall\\.metadata_[a-f0-9]+\\)")
                .containsMatchIn(normalizedSupport),
        )
        assertFalse(
            supportContents,
            normalizedSupport.contains("WinRTListProjection.fromAbi(__abi, WinRTReferenceValueAdapters.string)"),
        )
        assertFalse(interfaceContents, interfaceContents.contains("ComVtableInvoker.invokeArgs"))
        assertFalse(interfaceContents, interfaceContents.contains("ComVtableInvoker.invokeGenericArgs"))
        assertFalse(interfaceContents, interfaceContents.contains("wrapGeneratedInterfaceProjection(TYPE_HANDLE, instance) as IWidget"))
    }

    @Test
    fun generator_routes_fallback_closable_close_through_runtime_intrinsic() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Windows.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Windows.Foundation",
                            name = "IClosable",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("30d5a829-7fa4-4026-83bb-d75bae4ea99e"),
                            methods = listOf(
                                WinRTMethodDefinition(name = "Close", returnTypeName = "Unit", methodRowId = 6),
                            ),
                        ),
                    ),
                ),
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IChild",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555558"),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IWidget",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555559"),
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition("Windows.Foundation.IClosable"),
                            ),
                            properties = listOf(
                                WinRTPropertyDefinition(
                                    name = "Child",
                                    typeName = "Sample.Foundation.IChild",
                                    getterMethodName = "get_Child",
                                    getterMethodRowId = 10,
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val interfaceContents = KotlinProjectionGenerator(emitSupportFiles = true)
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
            .getValue("IWidget.kt")
            .contents

        assertTrue(interfaceContents, interfaceContents.contains("public interface IWidget : AutoCloseable"))
        assertTrue(interfaceContents, interfaceContents.contains("@WinRTProjectedInterface"))
        assertTrue(interfaceContents, interfaceContents.contains("private class NativeProjection("))
        assertTrue(interfaceContents, interfaceContents.contains("override fun close()"))
        assertTrue(interfaceContents, interfaceContents.projectionCallSiteCount() > 0)
        // IClosable is a required interface with its own vtable: Close is slot 6 of the IClosable
        // reference, not of IWidget, whose slot 6 is get_Child.
        // Qualified, because the interface's own Metadata.IID is in scope there.
        assertTrue(
            interfaceContents,
            interfaceContents.replace(Regex("\\s+"), "").contains(
                "acquireInterfaceReference(nativeObject,io.github.composefluent.winrt.runtime.IID.IDisposable)",
            ),
        )
        val closeBody = interfaceContents
            .substringAfter("override fun close()")
            .substringBefore("\n    }")
        assertTrue(closeBody, closeBody.contains("WinRTProjectionIntrinsic.invokeVoid("))
        assertTrue(closeBody, closeBody.contains("__iClosable,"))
        assertTrue(closeBody, closeBody.contains("6,"))
        assertFalse(closeBody, closeBody.contains("nativeObject"))
        assertFalse(interfaceContents, interfaceContents.contains("WinRTProjectionIntrinsic.callUnit("))
        assertFalse(interfaceContents, interfaceContents.contains("ComVtableInvoker.invoke(instance = nativeObject.pointer"))
    }

    @Test
    fun generator_keeps_inherited_interface_native_projection_in_generated_source() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IBaseWidget",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555555"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "Reset",
                                    returnTypeName = "Unit",
                                    methodRowId = 10,
                                ),
                            ),
                            properties = listOf(
                                WinRTPropertyDefinition(
                                    name = "Title",
                                    typeName = "String",
                                    getterMethodName = "get_Title",
                                    getterMethodRowId = 11,
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IChildWidget",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("22222222-2222-3333-4444-555555555555"),
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition("Sample.Foundation.IBaseWidget"),
                            ),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "Activate",
                                    returnTypeName = "Boolean",
                                    methodRowId = 20,
                                ),
                            ),
                            properties = listOf(
                                WinRTPropertyDefinition(
                                    name = "Count",
                                    typeName = "Int",
                                    getterMethodName = "get_Count",
                                    getterMethodRowId = 21,
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val filesByName = KotlinProjectionGenerator(emitSupportFiles = true)
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
        val interfaceContents = filesByName.getValue("IChildWidget.kt").contents

        assertTrue(interfaceContents, interfaceContents.contains("private class NativeProjection("))
        assertFalse(interfaceContents, interfaceContents.contains("_defaultInterface"))
        assertTrue(interfaceContents, interfaceContents.contains("private var _iBaseWidgetCache:"))
        assertTrue(interfaceContents, interfaceContents.contains("override fun reset()"))
        assertTrue(interfaceContents, interfaceContents.contains("override val title: String"))
        assertTrue(interfaceContents, interfaceContents.contains("override fun activate(): Boolean"))
        assertTrue(interfaceContents, interfaceContents.contains("override val count: Int"))
    }

    @Test
    fun generator_routes_native_projection_events_through_event_source_table() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Windows.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Windows.Foundation",
                            name = "EventHandler",
                            kind = WinRTTypeKind.Delegate,
                            iid = Guid("33333333-2222-3333-4444-555555555555"),
                            genericParameterCount = 1,
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "Invoke",
                                    returnTypeName = "Unit",
                                    parameters = listOf(
                                        WinRTParameterDefinition("sender", "System.Object"),
                                        WinRTParameterDefinition("args", "T0"),
                                    ),
                                ),
                            ),
                        ),
                    ),
                ),
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "ICalculator",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555555"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "Reset",
                                    returnTypeName = "Unit",
                                    methodRowId = 6,
                                ),
                            ),
                            events = listOf(
                                WinRTEventDefinition(
                                    name = "Changed",
                                    delegateTypeName = "Windows.Foundation.EventHandler<Int>",
                                    addMethodRowId = 7,
                                    removeMethodRowId = 8,
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val contents = KotlinProjectionGenerator().generate(model).single { it.relativePath.endsWith("ICalculator.kt") }.contents

        assertTrue(contents.contains("private class NativeProjection("))
        assertTrue(contents.contains("WinRTEventProjectionHelper_"))
        assertTrue(contents.contains(".createEvent_"))
        assertTrue(contents.contains("ICalculator.Metadata.CHANGED_ADD_SLOT"))
        assertTrue(contents.contains(".add(handler)"))
        assertTrue(contents.contains(".remove(token)"))
    }

    @Test
    fun generator_merges_required_interface_property_accessors_across_interfaces() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "INameReader",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555555"),
                            properties = listOf(
                                WinRTPropertyDefinition(
                                    name = "Name",
                                    typeName = "String",
                                    getterMethodName = "get_Name",
                                    getterMethodRowId = 1,
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "INameWriter",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("22222222-2222-3333-4444-555555555555"),
                            properties = listOf(
                                WinRTPropertyDefinition(
                                    name = "Name",
                                    typeName = "String",
                                    setterMethodName = "put_Name",
                                    setterMethodRowId = 1,
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "NamedObject",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Sample.Foundation.INameReader",
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition("Sample.Foundation.INameReader", isDefault = true),
                                WinRTInterfaceImplementationDefinition("Sample.Foundation.INameWriter"),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val contents = KotlinProjectionGenerator().generate(model)
            .single { it.relativePath.endsWith("NamedObject.kt") }
            .contents

        assertEquals(1, "override var name: String".toRegex().findAll(contents).count())
        assertTrue(contents.contains("INameReader.Metadata.NAME_GETTER_SLOT"))
        assertTrue(contents.contains("INameWriter.Metadata.NAME_SETTER_SLOT"))
    }

    @Test
    fun generator_binds_static_methods_and_properties_through_static_interfaces() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Windows.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Windows.Foundation",
                            name = "EventHandler",
                            kind = WinRTTypeKind.Delegate,
                            iid = Guid("44444444-4444-4444-4444-444444444444"),
                            genericParameterCount = 1,
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "Invoke",
                                    returnTypeName = "Unit",
                                    parameters = listOf(
                                        WinRTParameterDefinition("sender", "System.Object"),
                                        WinRTParameterDefinition("args", "T0"),
                                    ),
                                ),
                            ),
                        ),
                    ),
                ),
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        sampleWidgetInterface(iid = "11111111-1111-1111-1111-111111111111"),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IWidgetStatics",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("22222222-2222-2222-2222-222222222222"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "parse",
                                    returnTypeName = "Sample.Foundation.Widget",
                                    parameters = listOf(WinRTParameterDefinition("value", "String")),
                                    methodRowId = 10,
                                ),
                                WinRTMethodDefinition(
                                    name = "getOwner",
                                    returnTypeName = "Sample.Foundation.Widget",
                                    parameters = listOf(WinRTParameterDefinition("element", "Sample.Foundation.Widget")),
                                    methodRowId = 16,
                                ),
                                WinRTMethodDefinition(
                                    name = "isVisible",
                                    returnTypeName = "Boolean",
                                    parameters = listOf(WinRTParameterDefinition("element", "Sample.Foundation.Widget")),
                                    methodRowId = 17,
                                ),
                                WinRTMethodDefinition(
                                    name = "show",
                                    returnTypeName = "Unit",
                                    parameters = listOf(WinRTParameterDefinition("element", "Sample.Foundation.Widget")),
                                    methodRowId = 18,
                                ),
                            ),
                            properties = listOf(
                                WinRTPropertyDefinition(
                                    name = "Count",
                                    typeName = "Int",
                                    getterMethodName = "get_Count",
                                    getterMethodRowId = 11,
                                ),
                                WinRTPropertyDefinition(
                                    name = "StaticToken",
                                    typeName = "Microsoft.UI.Xaml.DependencyProperty",
                                    getterMethodName = "get_StaticToken",
                                    getterMethodRowId = 15,
                                ),
                            ),
                            events = listOf(
                                WinRTEventDefinition(
                                    name = "Changed",
                                    delegateTypeName = "Windows.Foundation.EventHandler<Int>",
                                    addMethodRowId = 13,
                                    removeMethodRowId = 14,
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IWidgetStatics2",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("33333333-3333-3333-3333-333333333333"),
                            properties = listOf(
                                WinRTPropertyDefinition(
                                    name = "Count",
                                    typeName = "Int",
                                    setterMethodName = "put_Count",
                                    setterMethodRowId = 12,
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "Widget",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Sample.Foundation.IWidget",
                            implementedInterfaces = listOf(
                                io.github.composefluent.winrt.metadata.WinRTInterfaceImplementationDefinition("Sample.Foundation.IWidget", isDefault = true),
                            ),
                            activation = WinRTActivationShape(
                                staticInterfaceNames = listOf(
                                    "Sample.Foundation.IWidgetStatics",
                                    "Sample.Foundation.IWidgetStatics2",
                                ),
                            ),
                        ),
                    ),
                ),
                WinRTNamespace(
                    name = "Microsoft.UI.Xaml",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Microsoft.UI.Xaml",
                            name = "IDependencyProperty",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("55555555-5555-5555-5555-555555555555"),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Microsoft.UI.Xaml",
                            name = "DependencyProperty",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Microsoft.UI.Xaml.IDependencyProperty",
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition("Microsoft.UI.Xaml.IDependencyProperty", isDefault = true),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val filesByName = KotlinProjectionGenerator()
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
        val widgetContents = filesByName.getValue("Widget.kt").contents
        val generatedContents = filesByName.combinedContents()

        assertTrue(widgetContents.contains("private val _iWidgetStatics: IUnknownReference by lazy(LazyThreadSafetyMode.PUBLICATION)"))
        assertTrue(widgetContents.contains("fun iWidgetStatics(): IUnknownReference"))
        assertTrue(widgetContents.contains("fun parse(`value`: String): Widget"))
        assertTrue(generatedContents, generatedContents.projectionCallSiteCount() > 0)
        assertFalse(generatedContents, generatedContents.contains("kind = WinRTProjectionAbiTypeKind.COM_REFERENCE"))
        assertFalse(generatedContents.contains("ComVtableInvoker.invokeArgs"))
        assertTrue(widgetContents.contains("fun getOwner(element: Widget?): Widget"))
        assertFalse(widgetContents.contains("WinRTStaticProjectionInterop"))
        assertTrue(widgetContents.contains("STATIC_GETOWNER_SLOT"))
        assertTrue(widgetContents.contains("fun isVisible(element: Widget?): Boolean"))
        assertTrue(widgetContents.contains("fun show(element: Widget?)"))
        assertTrue(widgetContents.contains("const val STATIC_PARSE_SLOT: Int ="))
        assertTrue(widgetContents.contains("var count: Int"))
        assertTrue(widgetContents.contains("const val STATIC_COUNT_GETTER_SLOT: Int ="))
        assertTrue(widgetContents.contains("const val STATIC_COUNT_SETTER_SLOT: Int ="))
        assertFalse(generatedContents, generatedContents.contains("role = WinRTProjectionAbiCodecRole.TO_ABI"))
        assertTrue(widgetContents.contains("public companion object Metadata"))
        assertTrue(widgetContents.contains("val staticToken: DependencyProperty?"))
        assertTrue(widgetContents.contains("STATIC_STATICTOKEN_GETTER_SLOT"))
        assertTrue(widgetContents.contains("val changed: WinRTEvent<EventHandler<Int>>"))
        assertTrue(widgetContents.contains("__winrtEventChangedCache ?: __winrtEventChangedMake()"))
        assertTrue(widgetContents.contains("WinRTEventProjectionHelper_"))
        assertTrue(widgetContents.contains(".createEvent_"))
        assertTrue(widgetContents.contains("StaticInterfaces.iWidgetStatics()"))
        assertTrue(widgetContents.contains("STATIC_CHANGED_ADD_SLOT"))
    }

    @Test
    fun generator_emits_static_runtime_class_forwarding_members_from_static_interfaces() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Windows.ApplicationModel.DataTransfer",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Windows.ApplicationModel.DataTransfer",
                            name = "IClipboardStatics",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-1111-1111-1111-111111111111"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "GetContent",
                                    returnTypeName = "Windows.ApplicationModel.DataTransfer.DataPackageView",
                                    methodRowId = 1,
                                ),
                                WinRTMethodDefinition(
                                    name = "SetContent",
                                    returnTypeName = "Unit",
                                    parameters = listOf(
                                        WinRTParameterDefinition(
                                            name = "content",
                                            typeName = "Windows.ApplicationModel.DataTransfer.DataPackage",
                                        ),
                                    ),
                                    methodRowId = 2,
                                ),
                                WinRTMethodDefinition(
                                    name = "Clear",
                                    returnTypeName = "Unit",
                                    methodRowId = 3,
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Windows.ApplicationModel.DataTransfer",
                            name = "IStandardDataFormatsStatics",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("22222222-2222-2222-2222-222222222222"),
                            properties = listOf(
                                WinRTPropertyDefinition(
                                    name = "Text",
                                    typeName = "String",
                                    getterMethodName = "get_Text",
                                    getterMethodRowId = 4,
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Windows.ApplicationModel.DataTransfer",
                            name = "Clipboard",
                            kind = WinRTTypeKind.RuntimeClass,
                            isStaticType = true,
                            activation = WinRTActivationShape(
                                staticInterfaceNames = listOf("Windows.ApplicationModel.DataTransfer.IClipboardStatics"),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Windows.ApplicationModel.DataTransfer",
                            name = "StandardDataFormats",
                            kind = WinRTTypeKind.RuntimeClass,
                            isStaticType = true,
                            activation = WinRTActivationShape(
                                staticInterfaceNames = listOf("Windows.ApplicationModel.DataTransfer.IStandardDataFormatsStatics"),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Windows.ApplicationModel.DataTransfer",
                            name = "IDataPackageView",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("33333333-3333-3333-3333-333333333333"),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Windows.ApplicationModel.DataTransfer",
                            name = "IDataPackage",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("44444444-4444-4444-4444-444444444444"),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Windows.ApplicationModel.DataTransfer",
                            name = "DataPackageView",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Windows.ApplicationModel.DataTransfer.IDataPackageView",
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition("Windows.ApplicationModel.DataTransfer.IDataPackageView", isDefault = true),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Windows.ApplicationModel.DataTransfer",
                            name = "DataPackage",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Windows.ApplicationModel.DataTransfer.IDataPackage",
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition("Windows.ApplicationModel.DataTransfer.IDataPackage", isDefault = true),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val filesByName = KotlinProjectionGenerator()
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }

        val clipboard = filesByName.getValue("Clipboard.kt").contents
        assertTrue(clipboard.contains("static WinRT class shell"))
        assertTrue(clipboard.contains("companion object Metadata"))
        assertTrue(clipboard.contains("fun getContent(): DataPackageView"))
        assertTrue(clipboard.contains("fun setContent(content: DataPackage?)"))
        assertTrue(clipboard.contains("fun clear()"))
        assertTrue(clipboard.contains("StaticInterfaces.iClipboardStatics()"))
        val generatedContents = filesByName.combinedContents()
        assertTrue(generatedContents, generatedContents.projectionCallSiteCount() > 0)
        assertTrue(generatedContents, generatedContents.contains("DataPackageView"))
        assertFalse(generatedContents, generatedContents.contains("kind = WinRTProjectionAbiTypeKind.COM_REFERENCE"))

        val standardDataFormats = filesByName.getValue("StandardDataFormats.kt").contents
        assertTrue(standardDataFormats.contains("val text: String"))
        assertTrue(standardDataFormats.contains("StaticInterfaces.iStandardDataFormatsStatics()"))
        assertTrue(standardDataFormats.contains("STATIC_TEXT_GETTER_SLOT"))
    }

    @Test
    fun generator_routes_static_unit_methods_through_projection_intrinsic_when_support_files_are_enabled() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        sampleWidgetInterface(iid = "11111111-1111-1111-1111-111111111111"),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IWidgetStatics",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("22222222-2222-2222-2222-222222222222"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "show",
                                    returnTypeName = "Unit",
                                    parameters = listOf(
                                        WinRTParameterDefinition("element", "Sample.Foundation.Widget"),
                                    ),
                                    methodRowId = 10,
                                ),
                                WinRTMethodDefinition(
                                    name = "setVisible",
                                    returnTypeName = "Unit",
                                    parameters = listOf(
                                        WinRTParameterDefinition("element", "Sample.Foundation.Widget"),
                                        WinRTParameterDefinition("visible", "Boolean"),
                                    ),
                                    methodRowId = 11,
                                ),
                            ),
                        ),
                        sampleWidget(activation = WinRTActivationShape(staticInterfaceNames = listOf("Sample.Foundation.IWidgetStatics"))),
                    ),
                ),
            ),
        )

        val filesByName = KotlinProjectionGenerator(emitSupportFiles = true)
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
        val widgetContents = filesByName.getValue("Widget.kt").contents
        val moduleAbiContents = filesByName.getValue("WinRTModulePlatformAbiCall.kt").contents

        assertTrue(widgetContents.contains("fun show(element: Widget?)"))
        assertTrue(widgetContents.contains("fun setVisible(element: Widget?, visible: Boolean)"))
        assertEquals(2, Regex("WinRTModulePlatformAbiCall\\.callSite_[a-f0-9]+\\(").findAll(widgetContents).count())
        assertEquals(2, moduleAbiContents.projectionCallSiteCount())
        val normalizedModuleAbi = moduleAbiContents.normalizedSource()
        assertTrue(moduleAbiContents, normalizedModuleAbi.contains("arg0: Widget"))
        assertTrue(moduleAbiContents, normalizedModuleAbi.contains("arg1: Boolean"))
        assertFalse(moduleAbiContents, moduleAbiContents.contains("kind = WinRTProjectionAbiTypeKind.COM_REFERENCE"))
        assertFalse(moduleAbiContents, moduleAbiContents.contains("role = WinRTProjectionAbiCodecRole.TO_ABI"))
        assertFalse(widgetContents.contains("element as IWinRTObject"))
        assertFalse(widgetContents.contains("WinRTProjectionIntrinsic.callUnit("))
        assertFalse(moduleAbiContents.contains("WinRTProjectionIntrinsic.callUnit("))
        assertFalse(widgetContents.contains("WinRTStaticProjectionInterop.callUnit("))
    }

    @Test
    fun generator_routes_static_boolean_methods_through_projection_intrinsic_when_support_files_are_enabled() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        sampleWidgetInterface(iid = "11111111-1111-1111-1111-111111111111"),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IWidgetStatics",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("22222222-2222-2222-2222-222222222222"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "isCustomizationSupported",
                                    returnTypeName = "Boolean",
                                    methodRowId = 9,
                                ),
                                WinRTMethodDefinition(
                                    name = "isVisible",
                                    returnTypeName = "Boolean",
                                    parameters = listOf(
                                        WinRTParameterDefinition("element", "Sample.Foundation.Widget"),
                                    ),
                                    methodRowId = 10,
                                ),
                                WinRTMethodDefinition(
                                    name = "listenerExists",
                                    returnTypeName = "Boolean",
                                    parameters = listOf(
                                        WinRTParameterDefinition("status", "Sample.Foundation.Status"),
                                    ),
                                    methodRowId = 11,
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "Status",
                            kind = WinRTTypeKind.Enum,
                            enumUnderlyingType = WinRTIntegralType.Int32,
                            enumMembers = listOf(
                                WinRTEnumMemberDefinition("Ready", 0u),
                                WinRTEnumMemberDefinition("Busy", 1u),
                            ),
                        ),
                        sampleWidget(activation = WinRTActivationShape(staticInterfaceNames = listOf("Sample.Foundation.IWidgetStatics"))),
                    ),
                ),
            ),
        )

        val filesByName = KotlinProjectionGenerator(emitSupportFiles = true)
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
        val widgetContents = filesByName.getValue("Widget.kt").contents

        assertTrue(widgetContents.contains("fun isVisible(element: Widget?): Boolean"))
        assertTrue(widgetContents.contains("fun isCustomizationSupported(): Boolean"))
        assertTrue(widgetContents.contains("fun listenerExists(status: Status): Boolean"))
        assertTrue(widgetContents.contains("WinRTProjectionIntrinsic.getBoolean("))
        val moduleAbiContents = filesByName.getValue("WinRTModulePlatformAbiCall.kt").contents
        assertEquals(2, Regex("WinRTModulePlatformAbiCall\\.callSite_[a-f0-9]+\\(").findAll(widgetContents).count())
        assertEquals(2, moduleAbiContents.projectionCallSiteCount())
        assertTrue(moduleAbiContents, Regex("internal fun callSite_[a-f0-9]+\\([\\s\\S]*?\\): Boolean").findAll(moduleAbiContents).count() == 2)
        assertFalse(moduleAbiContents, moduleAbiContents.contains("kind = WinRTProjectionAbiTypeKind.COM_REFERENCE"))
        assertFalse(moduleAbiContents.contains("kind = WinRTProjectionAbiTypeKind.ENUM"))
        assertFalse(moduleAbiContents.contains("type = \"Sample.Foundation.Status\""))
        assertFalse(widgetContents.contains("element as IWinRTObject"))
        assertTrue(filesByName.getValue("Status.kt").contents.contains("fun toAbi"))
        assertFalse(widgetContents.contains("WinRTProjectionIntrinsic.callBoolean("))
        assertFalse(moduleAbiContents.contains("WinRTProjectionIntrinsic.callBoolean("))
        assertFalse(widgetContents.contains("WinRTStaticProjectionInterop.callBoolean("))
    }

    @Test
    fun generator_routes_static_descriptor_scalar_methods_through_projection_intrinsic() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        sampleWidgetInterface(iid = "11111111-1111-1111-1111-111111111111"),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IWidgetStatics",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("22222222-2222-2222-2222-222222222222"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "indexOf",
                                    returnTypeName = "Int",
                                    parameters = listOf(WinRTParameterDefinition("element", "Sample.Foundation.Widget")),
                                    methodRowId = 10,
                                ),
                                WinRTMethodDefinition(
                                    name = "rankOf",
                                    returnTypeName = "UInt",
                                    parameters = listOf(WinRTParameterDefinition("status", "Sample.Foundation.Status")),
                                    methodRowId = 11,
                                ),
                                WinRTMethodDefinition(
                                    name = "scoreOf",
                                    returnTypeName = "Double",
                                    parameters = listOf(WinRTParameterDefinition("name", "String")),
                                    methodRowId = 12,
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "Status",
                            kind = WinRTTypeKind.Enum,
                            enumUnderlyingType = WinRTIntegralType.Int32,
                            enumMembers = listOf(
                                WinRTEnumMemberDefinition("Ready", 0u),
                                WinRTEnumMemberDefinition("Busy", 1u),
                            ),
                        ),
                        sampleWidget(activation = WinRTActivationShape(staticInterfaceNames = listOf("Sample.Foundation.IWidgetStatics"))),
                    ),
                ),
            ),
        )

        val filesByName = KotlinProjectionGenerator(emitSupportFiles = true)
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
        val widgetContents = filesByName.getValue("Widget.kt").contents

        assertTrue(widgetContents.contains("fun indexOf(element: Widget?): Int"))
        assertTrue(widgetContents.contains("fun rankOf(status: Status): UInt"))
        assertTrue(widgetContents.contains("fun scoreOf(name: String): Double"))
        val moduleAbiContents = filesByName["WinRTModulePlatformAbiCall.kt"]?.contents.orEmpty()
        assertEquals(3, Regex("WinRTModulePlatformAbiCall\\.callSite_[a-f0-9]+\\(").findAll(widgetContents).count())
        assertEquals(3, moduleAbiContents.projectionCallSiteCount())
        assertTrue(moduleAbiContents, moduleAbiContents.contains("): Int"))
        assertTrue(moduleAbiContents, moduleAbiContents.contains("): UInt"))
        assertTrue(moduleAbiContents, moduleAbiContents.contains("): Double"))
        assertTrue(moduleAbiContents, moduleAbiContents.contains("returnAbiType = \"kotlin.UInt\""))
        assertTrue(moduleAbiContents, moduleAbiContents.contains("arg0: Widget"))
        assertTrue(moduleAbiContents, moduleAbiContents.contains("arg0: Int"))
        assertTrue(moduleAbiContents, moduleAbiContents.contains("arg0: String"))
        assertFalse(moduleAbiContents, moduleAbiContents.contains("kind = WinRTProjectionAbiTypeKind.COM_REFERENCE"))
        assertFalse(moduleAbiContents, moduleAbiContents.contains("kind = WinRTProjectionAbiTypeKind.ENUM"))
        assertFalse(moduleAbiContents, moduleAbiContents.contains("role = WinRTProjectionAbiCodecRole.TO_ABI"))
        assertFalse(
            moduleAbiContents,
            moduleAbiContents.contains("((__value as IWinRTObject).nativeObject.pointer).asRawAddress()"),
        )
        assertFalse(widgetContents.contains("element as IWinRTObject"))
        assertFalse(widgetContents.contains("WinRTProjectionIntrinsic.callInt32("))
        assertFalse(widgetContents.contains("WinRTProjectionIntrinsic.callUInt32("))
        assertFalse(widgetContents.contains("WinRTProjectionIntrinsic.callDouble("))
        assertFalse(widgetContents.contains("WinRTStaticProjectionInterop.callInt32("))
        assertFalse(widgetContents.contains("WinRTStaticProjectionInterop.callUInt32("))
        assertFalse(widgetContents.contains("WinRTStaticProjectionInterop.callDouble("))
        assertFalse(widgetContents.contains("WinRTProjectionIntrinsic.callScalar("))
        assertFalse(moduleAbiContents.contains("WinRTProjectionIntrinsic.callScalar("))
    }

    @Test
    fun generator_merges_instance_descriptor_scalar_methods_into_annotated_module_call_sites() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "ICalculator",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-1111-1111-1111-111111111111"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "subtract",
                                    returnTypeName = "Double",
                                    parameters = listOf(
                                        WinRTParameterDefinition("left", "Double"),
                                        WinRTParameterDefinition("right", "Double"),
                                    ),
                                    methodRowId = 10,
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "Calculator",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Sample.Foundation.ICalculator",
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition("Sample.Foundation.ICalculator", isDefault = true),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val filesByName = KotlinProjectionGenerator(emitSupportFiles = true)
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
        val calculatorContents = filesByName.getValue("Calculator.kt").contents
        val moduleAbiContents = filesByName.getValue("WinRTModulePlatformAbiCall.kt").contents

        assertTrue(calculatorContents.contains("fun subtract(left: Double, right: Double): Double"))
        assertTrue(calculatorContents.contains("WinRTModulePlatformAbiCall.callSite_"))
        assertEquals(1, moduleAbiContents.projectionCallSiteCount())
        assertTrue(moduleAbiContents, moduleAbiContents.normalizedSource().contains("arg0: Double, arg1: Double"))
        assertTrue(moduleAbiContents, moduleAbiContents.contains("): Double"))
        assertTrue(moduleAbiContents.contains("Lowered while compiling the generated WinRT module"))
        assertFalse(moduleAbiContents.contains("WinRTProjectionIntrinsic.callScalar("))
        assertTrue(calculatorContents.contains("left,"))
        assertTrue(calculatorContents.contains("right,"))
        assertFalse(calculatorContents.contains("ComVtableInvoker.invokeGenericArgs"))
    }

    @Test
    fun generator_marks_instance_scalar_struct_argument_at_the_call_point() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "Point",
                            kind = WinRTTypeKind.Struct,
                            fields = listOf(
                                WinRTFieldDefinition("X", "Float"),
                                WinRTFieldDefinition("Y", "Float"),
                            ),
                            abiSize = 8,
                            abiAlignment = 4,
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IGeometry",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-1111-1111-1111-111111111112"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "length",
                                    returnTypeName = "Float",
                                    parameters = listOf(
                                        WinRTParameterDefinition("point", "Sample.Foundation.Point"),
                                    ),
                                    methodRowId = 10,
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "Geometry",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Sample.Foundation.IGeometry",
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition("Sample.Foundation.IGeometry", isDefault = true),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val filesByName = KotlinProjectionGenerator(emitSupportFiles = true)
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
        val pointContents = filesByName.getValue("Point.kt").contents
        val geometryContents = filesByName.getValue("Geometry.kt").contents
        val moduleAbiContents = filesByName.getValue("WinRTModulePlatformAbiCall.kt").contents

        assertTrue(geometryContents.contains("fun length(point: Point): Float"))
        assertTrue(geometryContents.contains("WinRTModulePlatformAbiCall.callSite_"))
        assertEquals(1, moduleAbiContents.projectionCallSiteCount())
        assertTrue(moduleAbiContents, moduleAbiContents.contains("arg0: Point"))
        assertTrue(moduleAbiContents, moduleAbiContents.contains("): Float"))
        assertTrue(pointContents, pointContents.contains("kind = WinRTProjectionAbiTypeKind.STRUCT"))
        assertTrue(pointContents, pointContents.contains("size = 8"))
        assertTrue(pointContents, pointContents.contains("alignment = 4"))
        assertFalse(moduleAbiContents, moduleAbiContents.contains("name = \"sample.foundation.Point\""))
        assertFalse(moduleAbiContents, moduleAbiContents.contains("Point.Metadata.copyTo"))
        assertFalse(geometryContents.contains("WinRTProjectionIntrinsic.callScalar("))
        assertFalse(geometryContents.contains("PlatformAbi.allocateBytes"))
        assertFalse(geometryContents.contains("ComVtableInvoker.invokeGenericArgs"))
    }

    @Test
    fun generator_marks_instance_boolean_struct_argument_at_the_call_point() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "Point",
                            kind = WinRTTypeKind.Struct,
                            fields = listOf(
                                WinRTFieldDefinition("X", "Float"),
                                WinRTFieldDefinition("Y", "Float"),
                            ),
                            abiSize = 8,
                            abiAlignment = 4,
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IGeometry",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-1111-1111-1111-111111111113"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "checkPoint",
                                    returnTypeName = "Boolean",
                                    parameters = listOf(
                                        WinRTParameterDefinition("point", "Sample.Foundation.Point"),
                                    ),
                                    methodRowId = 10,
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "Geometry",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Sample.Foundation.IGeometry",
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition("Sample.Foundation.IGeometry", isDefault = true),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val filesByName = KotlinProjectionGenerator(emitSupportFiles = true)
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
        val pointContents = filesByName.getValue("Point.kt").contents
        val geometryContents = filesByName.getValue("Geometry.kt").contents
        val moduleAbiContents = filesByName.getValue("WinRTModulePlatformAbiCall.kt").contents

        assertTrue(geometryContents.contains("fun checkPoint(point: Point): Boolean"))
        assertTrue(geometryContents.contains("WinRTModulePlatformAbiCall.callSite_"))
        assertEquals(1, moduleAbiContents.projectionCallSiteCount())
        assertTrue(moduleAbiContents, moduleAbiContents.contains("arg0: Point"))
        assertTrue(moduleAbiContents, moduleAbiContents.contains("): Boolean"))
        assertTrue(pointContents, pointContents.contains("kind = WinRTProjectionAbiTypeKind.STRUCT"))
        assertTrue(pointContents, pointContents.contains("size = 8"))
        assertTrue(pointContents, pointContents.contains("alignment = 4"))
        assertFalse(moduleAbiContents, moduleAbiContents.contains("name = \"sample.foundation.Point\""))
        assertFalse(moduleAbiContents, moduleAbiContents.contains("Point.Metadata.copyTo"))
        assertFalse(geometryContents.contains("WinRTProjectionIntrinsic.callBoolean("))
        assertFalse(geometryContents.contains("PlatformAbi.allocateBytes"))
        assertFalse(geometryContents.contains("ComVtableInvoker.invokeGenericArgs"))
    }

    @Test
    fun generator_merges_repeated_struct_setters_by_concrete_type() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "Range",
                            kind = WinRTTypeKind.Struct,
                            fields = listOf(
                                WinRTFieldDefinition("Start", "Int", rowId = 1, offset = 0, abiSize = 4, abiAlignment = 4, isBlittable = true),
                                WinRTFieldDefinition("End", "Int", rowId = 2, offset = 4, abiSize = 4, abiAlignment = 4, isBlittable = true),
                            ),
                            layout = WinRTTypeLayout(WinRTTypeLayoutKind.Sequential, packingSize = 4, classSize = 8),
                            isBlittable = true,
                            abiSize = 8,
                            abiAlignment = 4,
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "Rect",
                            kind = WinRTTypeKind.Struct,
                            fields = listOf(
                                WinRTFieldDefinition("X", "Float", rowId = 3, offset = 0, abiSize = 4, abiAlignment = 4, isBlittable = true),
                                WinRTFieldDefinition("Y", "Float", rowId = 4, offset = 4, abiSize = 4, abiAlignment = 4, isBlittable = true),
                                WinRTFieldDefinition("Width", "Float", rowId = 5, offset = 8, abiSize = 4, abiAlignment = 4, isBlittable = true),
                                WinRTFieldDefinition("Height", "Float", rowId = 6, offset = 12, abiSize = 4, abiAlignment = 4, isBlittable = true),
                            ),
                            layout = WinRTTypeLayout(WinRTTypeLayoutKind.Sequential, packingSize = 4, classSize = 16),
                            isBlittable = true,
                            abiSize = 16,
                            abiAlignment = 4,
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "ISelectionRequest",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-1111-1111-1111-111111111114"),
                            properties = listOf(
                                WinRTPropertyDefinition(
                                    name = "Selection",
                                    typeName = "Sample.Foundation.Range",
                                    getterMethodName = "get_Selection",
                                    getterMethodRowId = 10,
                                    setterMethodName = "put_Selection",
                                    setterMethodRowId = 11,
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "ILayoutBounds",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-1111-1111-1111-111111111115"),
                            properties = listOf(
                                WinRTPropertyDefinition(
                                    name = "TextBounds",
                                    typeName = "Sample.Foundation.Rect",
                                    setterMethodName = "put_TextBounds",
                                    setterMethodRowId = 12,
                                ),
                                WinRTPropertyDefinition(
                                    name = "ControlBounds",
                                    typeName = "Sample.Foundation.Rect",
                                    setterMethodName = "put_ControlBounds",
                                    setterMethodRowId = 13,
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "SelectionRequest",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Sample.Foundation.ISelectionRequest",
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition("Sample.Foundation.ISelectionRequest", isDefault = true),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "LayoutBounds",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Sample.Foundation.ILayoutBounds",
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition("Sample.Foundation.ILayoutBounds", isDefault = true),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val filesByName = KotlinProjectionGenerator(emitSupportFiles = true)
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
        val requestContents = filesByName.getValue("SelectionRequest.kt").contents
        val requestInterfaceContents = filesByName.getValue("ISelectionRequest.kt").contents
        val rangeContents = filesByName.getValue("Range.kt").contents
        val rectContents = filesByName.getValue("Rect.kt").contents
        val moduleAbiContents = filesByName.getValue("WinRTModulePlatformAbiCall.kt").contents

        assertTrue(requestContents.contains("var selection: Range"))
        assertEquals(0, requestContents.projectionCallSiteCount())
        assertEquals(0, requestInterfaceContents.projectionCallSiteCount())
        assertEquals(
            2,
            Regex("WinRTModulePlatformAbiCall\\.callSite_[a-f0-9]+\\(").findAll(requestInterfaceContents).count(),
        )
        assertTrue(moduleAbiContents, moduleAbiContents.contains("arg0: Range"))
        assertEquals(
            2,
            Regex("WinRTModulePlatformAbiCall\\.callSite_[a-f0-9]+\\(").findAll(requestContents).count(),
        )
        assertFalse(requestContents.contains("WinRTProjectionIntrinsic.callUnit("))
        assertFalse(requestContents.contains("setStruct("))
        assertFalse(requestContents.contains("\"Object\""))

        val boundsContents = filesByName.getValue("LayoutBounds.kt").contents
        assertTrue(boundsContents.contains("var textBounds: Rect"))
        assertTrue(boundsContents.contains("var controlBounds: Rect"))
        assertEquals(2, Regex("WinRTModulePlatformAbiCall\\.callSite_[a-f0-9]+\\(").findAll(boundsContents).count())
        assertEquals(3, moduleAbiContents.projectionCallSiteCount())
        assertTrue(moduleAbiContents, moduleAbiContents.contains("arg0: Rect"))
        assertTrue(rangeContents, Regex("name = \"sample.foundation.Range\"[\\s\\S]*?size = 8[\\s\\S]*?alignment = 4").containsMatchIn(rangeContents))
        assertTrue(rectContents, Regex("name = \"sample.foundation.Rect\"[\\s\\S]*?size = 16[\\s\\S]*?alignment = 4").containsMatchIn(rectContents))
        assertFalse(moduleAbiContents, moduleAbiContents.contains("name = \"sample.foundation.Range\""))
        assertFalse(moduleAbiContents, moduleAbiContents.contains("name = \"sample.foundation.Rect\""))
        assertFalse(moduleAbiContents, moduleAbiContents.contains("Range.Metadata.copyTo"))
        assertFalse(moduleAbiContents, moduleAbiContents.contains("Rect.Metadata.copyTo"))
        assertFalse(moduleAbiContents.contains("WinRTProjectionIntrinsic.callUnit("))
        assertFalse(boundsContents.contains("setStruct("))
        assertFalse(boundsContents.contains("\"Object\""))
    }

    @Test
    fun generator_marks_single_use_instance_descriptor_boolean_method_at_the_call_point() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IPropertySet",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-1111-1111-1111-111111111111"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "hasNamedValue",
                                    returnTypeName = "Boolean",
                                    parameters = listOf(
                                        WinRTParameterDefinition("name", "String"),
                                        WinRTParameterDefinition("defaultValue", "Boolean"),
                                        WinRTParameterDefinition("threshold", "Float"),
                                    ),
                                    methodRowId = 10,
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val filesByName = KotlinProjectionGenerator(emitSupportFiles = true)
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
        val propertySetContents = filesByName.getValue("IPropertySet.kt").contents

        assertTrue(propertySetContents.contains("fun hasNamedValue("))
        assertTrue(propertySetContents.contains("name: String"))
        assertTrue(propertySetContents.contains("defaultValue: Boolean"))
        assertTrue(propertySetContents.contains("threshold: Float"))
        assertEquals(1, propertySetContents.projectionCallSiteCount())
        val normalizedPropertySet = propertySetContents.normalizedSource()
        assertTrue(propertySetContents, normalizedPropertySet.contains("val __winrtCallSiteArgument2: String = name"))
        assertTrue(propertySetContents, normalizedPropertySet.contains("val __winrtCallSiteArgument3: Boolean = defaultValue"))
        assertTrue(propertySetContents, normalizedPropertySet.contains("val __winrtCallSiteArgument4: Float = threshold"))
        assertTrue(propertySetContents, normalizedPropertySet.contains("val __winrtCallSiteResult: Boolean"))
        assertTrue(propertySetContents.contains("String = name"))
        assertTrue(propertySetContents.contains("Boolean = defaultValue"))
        assertTrue(propertySetContents.contains("Float = threshold"))
        assertFalse(propertySetContents.contains("WinRTProjectionIntrinsic.callBoolean("))
        assertTrue(propertySetContents.contains("winRTProjectionCallSiteArguments"))
        assertFalse(filesByName.containsKey("WinRTModulePlatformAbiCall.kt"))
        assertFalse(propertySetContents.contains("ComVtableInvoker.invokeGenericArgs"))
    }

    @Test
    fun generator_marks_instance_descriptor_enum_method_at_the_call_point() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IPropertySet",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-1111-1111-1111-111111111111"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "tryGetBoolean",
                                    returnTypeName = "Sample.Foundation.GetValueStatus",
                                    parameters = listOf(
                                        WinRTParameterDefinition("name", "String"),
                                        WinRTParameterDefinition("value", "Boolean"),
                                    ),
                                    methodRowId = 10,
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "GetValueStatus",
                            kind = WinRTTypeKind.Enum,
                            enumUnderlyingType = WinRTIntegralType.Int32,
                            enumMembers = listOf(
                                WinRTEnumMemberDefinition("Succeeded", 0u),
                                WinRTEnumMemberDefinition("NotFound", 1u),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val filesByName = KotlinProjectionGenerator(emitSupportFiles = true)
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
        val propertySetContents = filesByName.getValue("IPropertySet.kt").contents
        val moduleAbiContents = filesByName["WinRTModulePlatformAbiCall.kt"]?.contents.orEmpty()

        assertTrue(propertySetContents.contains("fun tryGetBoolean(name: String, `value`: Boolean): GetValueStatus"))
        assertTrue(propertySetContents.contains("private class NativeProjection("))
        assertEquals(1, propertySetContents.projectionCallSiteCount())
        assertTrue(propertySetContents, propertySetContents.contains("val __winrtCallSiteArgument2: String = name"))
        assertTrue(propertySetContents, propertySetContents.normalizedSource().contains("val __winrtCallSiteArgument3: Boolean = value"))
        assertTrue(propertySetContents, propertySetContents.normalizedSource().contains("val __winrtCallSiteResult: GetValueStatus"))
        assertFalse(moduleAbiContents.contains("kind = WinRTProjectionAbiTypeKind.ENUM"))
        assertFalse(moduleAbiContents.contains("role = WinRTProjectionAbiCodecRole.FROM_ABI"))
        assertTrue(filesByName.getValue("GetValueStatus.kt").contents.contains("fun fromAbi"))
        assertTrue(propertySetContents.contains("Boolean = value"))
        assertFalse(propertySetContents.contains("WinRTProjectionIntrinsic.callScalar("))
        assertFalse(propertySetContents.contains("ComVtableInvoker.invokeGenericArgs"))
    }

    @Test
    fun generated_call_site_codecs_bridge_unsigned_enum_values_and_signed_abi_carriers() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IWidget",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-1111-1111-1111-111111111111"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "echoFlags",
                                    returnTypeName = "Sample.Foundation.WidgetFlags",
                                    parameters = listOf(
                                        WinRTParameterDefinition("flags", "Sample.Foundation.WidgetFlags"),
                                    ),
                                    methodRowId = 10,
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "WidgetFlags",
                            kind = WinRTTypeKind.Enum,
                            enumUnderlyingType = WinRTIntegralType.UInt32,
                            enumMembers = listOf(
                                WinRTEnumMemberDefinition("None", 0u),
                                WinRTEnumMemberDefinition("Enabled", 1u),
                            ),
                            customAttributes = listOf(WinRTCustomAttributeDefinition("System.FlagsAttribute")),
                        ),
                    ),
                ),
            ),
        )

        val files = KotlinProjectionGenerator(emitSupportFiles = true).generate(model)
        val moduleAbiContents = files
            .firstOrNull { it.relativePath.endsWith("WinRTModulePlatformAbiCall.kt") }
            ?.contents
            .orEmpty()

        assertFalse(moduleAbiContents.contains("WidgetFlags.Metadata.toAbi"))
        assertFalse(moduleAbiContents.contains("WidgetFlags.Metadata.fromAbi"))
        val flagsContents = files
            .single { it.relativePath.endsWith("WidgetFlags.kt") }
            .contents
        assertTrue(flagsContents.contains("public fun fromAbi"))
        assertTrue(flagsContents.contains("public fun toAbi"))
    }

    @Test
    fun generated_call_site_codec_uses_the_metadata_composed_closed_generic_interface_helper() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IProvider",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-1111-1111-1111-111111111111"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "getObservableNames",
                                    returnTypeName =
                                        "Windows.Foundation.Collections.IObservableVector<String>",
                                    methodRowId = 10,
                                ),
                            ),
                        ),
                    ),
                ),
                WinRTNamespace(
                    name = "Windows.Foundation.Collections",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Windows.Foundation.Collections",
                            name = "IObservableVector",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("5917EB53-50B4-4A0D-B309-65862B3F1DBC"),
                            genericParameters = listOf(WinRTGenericParameterDefinition("T0", 0)),
                        ),
                    ),
                ),
            ),
        )

        val files = KotlinProjectionGenerator(emitSupportFiles = true).generate(model)
        val moduleAbiContents = files
            .single { it.relativePath.endsWith("WinRTModulePlatformAbiCall.kt") }
            .contents
        val closedGenericContents = files
            .filter { it.relativePath.substringAfterLast('/').startsWith("WinRTClosedGenericProjectionHelper_") }
            .joinToString("\n", transform = KotlinProjectionFile::contents)
        val helperName = requireNotNull(
            Regex("internal object (WinRTClosedProjection_IObservableVector_[A-Za-z0-9_]+)")
                .find(closedGenericContents)
                ?.groupValues
                ?.get(1),
        )

        assertTrue(moduleAbiContents, moduleAbiContents.contains("return $helperName.wrap(__reference)"))
        assertFalse(moduleAbiContents, moduleAbiContents.contains("IObservableVector.Metadata.wrap(__reference)"))
    }

    @Test
    fun generator_marks_single_use_instance_descriptor_projected_object_method_at_the_call_point() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IEasingStatics",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-1111-1111-1111-111111111111"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "createBackEasingFunction",
                                    returnTypeName = "Sample.Foundation.BackEasingFunction",
                                    parameters = listOf(
                                        WinRTParameterDefinition("owner", "Sample.Foundation.Compositor"),
                                        WinRTParameterDefinition("mode", "Sample.Foundation.CompositionEasingFunctionMode"),
                                        WinRTParameterDefinition("amplitude", "Float"),
                                    ),
                                    methodRowId = 10,
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "CompositionEasingFunctionMode",
                            kind = WinRTTypeKind.Enum,
                            enumUnderlyingType = WinRTIntegralType.Int32,
                            enumMembers = listOf(
                                WinRTEnumMemberDefinition("In", 0u),
                                WinRTEnumMemberDefinition("Out", 1u),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "ICompositor",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("33333333-3333-3333-3333-333333333333"),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "Compositor",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Sample.Foundation.ICompositor",
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition("Sample.Foundation.ICompositor", isDefault = true),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IBackEasingFunction",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("22222222-2222-2222-2222-222222222222"),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "BackEasingFunction",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Sample.Foundation.IBackEasingFunction",
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition(
                                    "Sample.Foundation.IBackEasingFunction",
                                    isDefault = true,
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val filesByName = KotlinProjectionGenerator(emitSupportFiles = true)
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
        val easingContents = filesByName.getValue("IEasingStatics.kt").contents
        assertTrue(easingContents.contains("fun createBackEasingFunction("))
        assertEquals(1, easingContents.projectionCallSiteCount())
        val normalizedEasing = easingContents.normalizedSource()
        assertTrue(easingContents, normalizedEasing.contains("val __winrtCallSiteArgument2: Compositor? = owner"))
        assertTrue(easingContents, normalizedEasing.contains("val __winrtCallSiteArgument3: Int = CompositionEasingFunctionMode.Metadata.toAbi(mode)"))
        assertTrue(easingContents, normalizedEasing.contains("val __winrtCallSiteArgument4: Float"))
        assertTrue(easingContents, normalizedEasing.contains("val __winrtCallSiteResult: BackEasingFunction"))
        assertTrue(easingContents.contains("winRTProjectionCallSiteArguments"))
        assertFalse(easingContents.contains("WinRTProjectionIntrinsic.callProjectedRuntimeClass"))
        assertFalse(easingContents.contains("WinRTModulePlatformAbiCall."))
        assertFalse(easingContents.contains("BackEasingFunction.Metadata::wrap"))
        assertFalse(filesByName.containsKey("WinRTModulePlatformAbiCall.kt"))
        assertFalse(easingContents.contains("owner as IWinRTObject"))
        assertTrue(easingContents.contains("CompositionEasingFunctionMode.Metadata.toAbi(mode)"))
        assertTrue(easingContents.contains("Float = amplitude"))
        assertFalse(easingContents.contains("ComVtableInvoker.invokeGenericArgs"))
    }

    @Test
    fun generator_routes_static_properties_through_projection_intrinsics_when_support_files_are_enabled() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        sampleWidgetInterface(iid = "11111111-1111-1111-1111-111111111111"),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IWidgetStatics",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("22222222-2222-2222-2222-222222222222"),
                            properties = listOf(
                                WinRTPropertyDefinition(
                                    name = "Count",
                                    typeName = "Int",
                                    getterMethodName = "get_Count",
                                    setterMethodName = "put_Count",
                                    getterMethodRowId = 11,
                                    setterMethodRowId = 12,
                                ),
                                WinRTPropertyDefinition(
                                    name = "StaticToken",
                                    typeName = "Sample.Foundation.DependencyProperty",
                                    getterMethodName = "get_StaticToken",
                                    getterMethodRowId = 13,
                                ),
                            ),
                        ),
                        sampleWidget(activation = WinRTActivationShape(staticInterfaceNames = listOf("Sample.Foundation.IWidgetStatics"))),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IDependencyProperty",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("33333333-3333-3333-3333-333333333333"),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "DependencyProperty",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Sample.Foundation.IDependencyProperty",
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition("Sample.Foundation.IDependencyProperty", isDefault = true),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val filesByName = KotlinProjectionGenerator(emitSupportFiles = true)
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
        val widgetContents = filesByName.getValue("Widget.kt").contents
        val moduleAbiContents = filesByName.getValue("WinRTModulePlatformAbiCall.kt").contents

        assertTrue(widgetContents.contains("var count: Int"))
        assertTrue(widgetContents.contains("WinRTProjectionIntrinsic.getInt32("))
        assertTrue(widgetContents.contains("WinRTProjectionIntrinsic.setInt32("))
        assertTrue(widgetContents, widgetContents.contains("WinRTModulePlatformAbiCall.callSite_"))
        assertEquals(1, moduleAbiContents.projectionCallSiteCount())
        assertTrue(moduleAbiContents, moduleAbiContents.normalizedSource().contains("): DependencyProperty?"))
        assertFalse(moduleAbiContents, moduleAbiContents.contains("kind = WinRTProjectionAbiTypeKind.COM_REFERENCE"))
        assertFalse(moduleAbiContents, moduleAbiContents.contains("role = WinRTProjectionAbiCodecRole.FROM_ABI"))
        assertFalse(moduleAbiContents, moduleAbiContents.contains("DependencyProperty.Metadata.wrap("))
        assertFalse(widgetContents, widgetContents.contains("DependencyProperty.Metadata::wrap"))
        assertFalse(moduleAbiContents.contains("WinRTProjectionIntrinsic.getNullableProjectedRuntimeClass("))
        assertFalse(widgetContents.contains("WinRTStaticProjectionInterop.callInt32("))
        assertFalse(widgetContents.contains("WinRTStaticProjectionInterop.callUnit("))
        assertFalse(widgetContents.contains("WinRTStaticProjectionInterop.getProjectedRuntimeClass("))
    }

    @Test
    fun generator_marks_static_string_projected_object_method_at_the_call_point() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        sampleWidgetInterface(iid = "11111111-1111-1111-1111-111111111111"),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IWidgetStatics",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("22222222-2222-2222-2222-222222222222"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "parse",
                                    returnTypeName = "Sample.Foundation.Widget",
                                    parameters = listOf(WinRTParameterDefinition("value", "String")),
                                    methodRowId = 10,
                                ),
                            ),
                        ),
                        sampleWidget(activation = WinRTActivationShape(staticInterfaceNames = listOf("Sample.Foundation.IWidgetStatics"))),
                    ),
                ),
            ),
        )

        val filesByName = KotlinProjectionGenerator(emitSupportFiles = true)
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
        val widgetContents = filesByName.getValue("Widget.kt").contents
        val moduleAbiContents = filesByName.getValue("WinRTModulePlatformAbiCall.kt").contents

        assertTrue(widgetContents.contains("fun parse(`value`: String): Widget"))
        assertTrue(widgetContents.contains("WinRTModulePlatformAbiCall.callSite_"))
        assertEquals(1, moduleAbiContents.projectionCallSiteCount())
        assertTrue(moduleAbiContents, moduleAbiContents.normalizedSource().contains("arg0: String"))
        assertTrue(moduleAbiContents, moduleAbiContents.contains("): Widget"))
        assertFalse(moduleAbiContents, moduleAbiContents.contains("role = WinRTProjectionAbiCodecRole.FROM_ABI"))
        assertFalse(moduleAbiContents.contains("Widget.Metadata.wrap("))
        assertFalse(widgetContents.contains("WinRTProjectionIntrinsic.staticCallProjectedRuntimeClassWithString("))
        assertFalse(widgetContents.contains("HString.createReference(`value`)"))
        assertFalse(widgetContents.contains("STATIC_PARSE_SLOT, arg0"))
        assertFalse(moduleAbiContents.contains("WinRTProjectionIntrinsic.callProjectedRuntimeClass("))
    }

    @Test
    fun generator_marks_static_descriptor_projected_object_methods_at_the_call_points() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        sampleWidgetInterface(iid = "11111111-1111-1111-1111-111111111111"),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IWidgetStatics",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("22222222-2222-2222-2222-222222222222"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "copy",
                                    returnTypeName = "Sample.Foundation.Widget",
                                    parameters = listOf(WinRTParameterDefinition("source", "Sample.Foundation.Widget")),
                                    methodRowId = 10,
                                ),
                                WinRTMethodDefinition(
                                    name = "fromPointerId",
                                    returnTypeName = "Sample.Foundation.Widget",
                                    parameters = listOf(WinRTParameterDefinition("pointerId", "UInt")),
                                    methodRowId = 11,
                                ),
                                WinRTMethodDefinition(
                                    name = "fromNameAndSource",
                                    returnTypeName = "Sample.Foundation.Widget",
                                    parameters = listOf(
                                        WinRTParameterDefinition("name", "String"),
                                        WinRTParameterDefinition("source", "Sample.Foundation.Widget"),
                                    ),
                                    methodRowId = 12,
                                ),
                            ),
                        ),
                        sampleWidget(activation = WinRTActivationShape(staticInterfaceNames = listOf("Sample.Foundation.IWidgetStatics"))),
                    ),
                ),
            ),
        )

        val filesByName = KotlinProjectionGenerator(emitSupportFiles = true)
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
        val widgetContents = filesByName.getValue("Widget.kt").contents
        val moduleAbiContents = filesByName.getValue("WinRTModulePlatformAbiCall.kt").contents

        assertTrue(widgetContents.contains("fun copy(source: Widget?): Widget"))
        assertTrue(widgetContents.contains("fun fromPointerId(pointerId: UInt): Widget"))
        assertTrue(widgetContents.contains("fun fromNameAndSource(name: String, source: Widget?): Widget"))
        assertEquals(3, Regex("WinRTModulePlatformAbiCall\\.callSite_[a-f0-9]+\\(").findAll(widgetContents).count())
        assertEquals(3, moduleAbiContents.projectionCallSiteCount())
        assertEquals(3, Regex("internal fun callSite_[a-f0-9]+\\([\\s\\S]*?\\): Widget").findAll(moduleAbiContents).count())
        assertTrue(moduleAbiContents, moduleAbiContents.contains("arg0: UInt"))
        assertTrue(moduleAbiContents, moduleAbiContents.contains("abiType = \"kotlin.UInt\""))
        assertTrue(moduleAbiContents, moduleAbiContents.normalizedSource().contains("arg0: String, arg1: Widget"))
        assertFalse(moduleAbiContents, moduleAbiContents.contains("role = WinRTProjectionAbiCodecRole.TO_ABI"))
        assertFalse(moduleAbiContents, moduleAbiContents.contains("role = WinRTProjectionAbiCodecRole.FROM_ABI"))
        assertFalse(moduleAbiContents.contains("Widget.Metadata.wrap("))
        assertFalse(
            moduleAbiContents,
            moduleAbiContents.contains("((__value as IWinRTObject).nativeObject.pointer).asRawAddress()"),
        )
        assertFalse(widgetContents.contains("source as IWinRTObject"))
        assertFalse(widgetContents.contains("WinRTProjectionIntrinsic.callProjectedRuntimeClass("))
        assertFalse(moduleAbiContents.contains("WinRTProjectionIntrinsic.callProjectedRuntimeClass("))
        assertFalse(widgetContents.contains("WinRTStaticProjectionInterop.callProjectedRuntimeClass("))
    }

    @Test
    fun generator_lowers_required_projected_types_from_model() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IAsset",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-1111-1111-1111-111111111111"),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IWidgetAsset",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("22222222-2222-2222-2222-222222222222"),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "WidgetAsset",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Sample.Foundation.IWidgetAsset",
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition("Sample.Foundation.IWidgetAsset", isDefault = true),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IWidgetBase",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("33333333-3333-3333-3333-333333333333"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "Resolve",
                                    returnTypeName = "WidgetAsset",
                                    parameters = listOf(WinRTParameterDefinition("asset", "IAsset")),
                                    methodRowId = 10,
                                ),
                            ),
                            properties = listOf(
                                WinRTPropertyDefinition(
                                    name = "Current",
                                    typeName = "WidgetAsset",
                                    getterMethodName = "get_Current",
                                    setterMethodName = "put_Current",
                                    getterMethodRowId = 11,
                                    setterMethodRowId = 12,
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IWidget",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("44444444-4444-4444-4444-444444444444"),
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition("IWidgetBase"),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "Widget",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Sample.Foundation.IWidget",
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition("IWidget", isDefault = true),
                                WinRTInterfaceImplementationDefinition("IWidgetBase"),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val filesByName = KotlinProjectionGenerator(emitSupportFiles = true)
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
        val widgetContents = filesByName.getValue("Widget.kt").contents
        val moduleAbiContents = filesByName.getValue("WinRTModulePlatformAbiCall.kt").contents

        assertTrue(widgetContents.contains("override fun resolve(asset: IAsset): WidgetAsset"))
        assertTrue(widgetContents.contains("override var current: WidgetAsset"))
        assertEquals(3, Regex("WinRTModulePlatformAbiCall\\.callSite_[a-f0-9]+\\(").findAll(widgetContents).count())
        assertEquals(3, moduleAbiContents.projectionCallSiteCount())
        assertFalse(moduleAbiContents, moduleAbiContents.contains("kind = WinRTProjectionAbiTypeKind.COM_REFERENCE"))
        assertFalse(moduleAbiContents, moduleAbiContents.contains("role = WinRTProjectionAbiCodecRole.TO_ABI"))
        assertFalse(moduleAbiContents, moduleAbiContents.contains("role = WinRTProjectionAbiCodecRole.FROM_ABI"))
        assertTrue(moduleAbiContents, moduleAbiContents.contains("): Unit"))
        assertTrue(moduleAbiContents, moduleAbiContents.contains("): WidgetAsset"))
        assertFalse(moduleAbiContents.contains("WidgetAsset.Metadata.wrap("))
        assertFalse(moduleAbiContents, moduleAbiContents.contains("winRTProjectionMarshaler("))
        assertFalse(widgetContents.contains("ComVtableInvoker.invokeGenericArgs"))
        assertFalse(widgetContents.contains("ComVtableInvoker.invokeArgs"))
        assertFalse(widgetContents.contains("WinRTProjectionIntrinsic.callProjectedRuntimeClass("))
        assertFalse(widgetContents.contains("WinRTProjectionIntrinsic.callUnit("))
        assertFalse(moduleAbiContents.contains("WinRTProjectionIntrinsic.callProjectedRuntimeClass("))
        assertFalse(moduleAbiContents.contains("WinRTProjectionIntrinsic.callUnit("))
    }

    @Test
    fun generator_marks_activation_factory_create_at_the_call_point() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "Color",
                            kind = WinRTTypeKind.Struct,
                            fields = listOf(
                                WinRTFieldDefinition("A", "Byte"),
                                WinRTFieldDefinition("R", "Byte"),
                                WinRTFieldDefinition("G", "Byte"),
                                WinRTFieldDefinition("B", "Byte"),
                            ),
                            abiSize = 4,
                            abiAlignment = 1,
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "WidgetKind",
                            kind = WinRTTypeKind.Enum,
                            enumUnderlyingType = WinRTIntegralType.Int32,
                            enumMembers = listOf(
                                WinRTEnumMemberDefinition("Default", 0u),
                                WinRTEnumMemberDefinition("Advanced", 1u),
                            ),
                        ),
                        sampleWidgetInterface(iid = "11111111-1111-1111-1111-111111111111"),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IWidgetFactory",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("22222222-2222-2222-2222-222222222222"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "CreateWithId",
                                    returnTypeName = "Sample.Foundation.Widget",
                                    parameters = listOf(
                                        WinRTParameterDefinition("kind", "Sample.Foundation.WidgetKind"),
                                        WinRTParameterDefinition("width", "Int"),
                                        WinRTParameterDefinition("id", "UInt"),
                                        WinRTParameterDefinition("color", "Sample.Foundation.Color"),
                                        WinRTParameterDefinition("payload", "Array<UByte>"),
                                    ),
                                    methodRowId = 10,
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "Widget",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Sample.Foundation.IWidget",
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition("Sample.Foundation.IWidget", isDefault = true),
                            ),
                            activation = WinRTActivationShape(
                                isActivatable = true,
                                activatableFactoryInterfaceName = "Sample.Foundation.IWidgetFactory",
                            ),
                        ),
                    ),
                ),
            ),
        )

        val filesByName = KotlinProjectionGenerator(emitSupportFiles = true)
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
        val widgetContents = filesByName.getValue("Widget.kt").contents
        val colorContents = filesByName.getValue("Color.kt").contents

        assertTrue(widgetContents.contains("internal fun createWithId("))
        assertEquals(1, widgetContents.projectionCallSiteCount())
        val normalizedWidget = widgetContents.normalizedSource()
        assertTrue(widgetContents, normalizedWidget.contains("val __winrtCallSiteArgument2: Int = WidgetKind.Metadata.toAbi(kind)"))
        assertTrue(widgetContents, normalizedWidget.contains("val __winrtCallSiteArgument3: Int = width"))
        assertTrue(widgetContents, normalizedWidget.contains("@WinRTProjectionParameter(abiType = \"kotlin.UInt\") val __winrtCallSiteArgument4: UInt = id"))
        assertTrue(widgetContents, normalizedWidget.contains("val __winrtCallSiteArgument5: Color = color"))
        assertTrue(
            widgetContents,
            normalizedWidget.contains(
                "@WinRTProjectionParameter(direction = WinRTCallSiteParameterDirection.PASS_ARRAY) " +
                    "val __winrtCallSiteArgument6: Array<UByte> = payload",
            ),
        )
        assertTrue(widgetContents, normalizedWidget.contains("val __winrtCallSiteResult: IInspectableReference = winRTProjectionCallSiteArguments("))
        assertTrue(widgetContents.contains("ComObjectReference = _factoryInterface"))
        assertTrue(colorContents, colorContents.contains("kind = WinRTProjectionAbiTypeKind.STRUCT"))
        assertTrue(colorContents, colorContents.contains("size = 4"))
        assertTrue(colorContents, colorContents.contains("alignment = 1"))
        assertFalse(filesByName.containsKey("WinRTModulePlatformAbiCall.kt"))
        assertFalse(widgetContents.contains("it.asInspectable()"))
        assertTrue(
            widgetContents,
            Regex("""return\(kotlin\.run\s+\{""").containsMatchIn(widgetContents),
        )
        assertTrue(widgetContents.contains("WidgetKind.Metadata.toAbi(kind)"))
        assertTrue(widgetContents.contains("Color = color"))
        assertFalse(widgetContents.contains("WinRTProjectionIntrinsic.callProjectedInterface("))
        assertFalse(widgetContents.contains("PlatformAbi.allocateBytes"))
        assertFalse(widgetContents.contains("ComVtableInvoker.invokeGenericArgs(instance = acquire().pointer"))
    }

    @Test
    fun generator_routes_static_array_returns_through_projection_intrinsic() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        sampleWidgetInterface(iid = "11111111-1111-1111-1111-111111111111"),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IWidgetStatics",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("22222222-2222-2222-2222-222222222222"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "findAll",
                                    returnTypeName = "Array<Sample.Foundation.Widget>",
                                    methodRowId = 10,
                                ),
                                WinRTMethodDefinition(
                                    name = "findAllForOwner",
                                    returnTypeName = "Array<Sample.Foundation.Widget>",
                                    parameters = listOf(WinRTParameterDefinition("owner", "Sample.Foundation.Widget")),
                                    methodRowId = 11,
                                ),
                            ),
                        ),
                        sampleWidget(activation = WinRTActivationShape(staticInterfaceNames = listOf("Sample.Foundation.IWidgetStatics"))),
                    ),
                ),
            ),
        )

        val filesByName = KotlinProjectionGenerator(emitSupportFiles = true)
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
        val widgetContents = filesByName.getValue("Widget.kt").contents
        val generatedContents = filesByName.combinedContents()

        assertTrue(widgetContents.contains("fun findAll(): Array<Widget?>"))
        assertTrue(widgetContents.contains("fun findAllForOwner(owner: Widget?): Array<Widget?>"))
        assertEquals(2, generatedContents.projectionCallSiteCount())
                assertTrue(generatedContents, Regex("(val __winrtCallSiteResult|internal(?: inline)? fun callSite_[a-f0-9]+\\([\\s\\S]*?\\))\\s*:\\s*Array<Widget\\?>").findAll(generatedContents).count() >= 2)
        assertTrue(generatedContents, generatedContents.contains("kind = WinRTProjectionAbiTypeKind.ARRAY"))
        assertFalse(generatedContents, generatedContents.contains("kind = WinRTProjectionAbiTypeKind.COM_REFERENCE"))
        assertTrue(generatedContents, generatedContents.contains("role = WinRTProjectionAbiCodecRole.FROM_ABI"))
        assertTrue(generatedContents, generatedContents.contains("role = WinRTProjectionAbiCodecRole.DISPOSE_ABI"))
        val arrayCode = generatedContents.normalizedSource()
        assertTrue(arrayCode, arrayCode.contains("consumesOwnedAbi = true"))
        assertTrue(arrayCode, arrayCode.contains("PlatformAbi.writePointer(__resultDataOut, RawAddress.Null)"))
        assertTrue(arrayCode, arrayCode.contains("Widget.Metadata.wrap(IInspectableReference(__abi.asRawComPtr(),"))
        assertTrue(arrayCode, arrayCode.contains("Widget.Metadata.TYPE_HANDLE.interfaceId"))
        assertTrue(arrayCode, arrayCode.contains("disposeComAbi(PlatformAbi.readPointerAt(__arrayData, __index))"))
        assertFalse(generatedContents.contains("WinRTProjectionIntrinsic.staticGetArray"))
    }

    @Test
    fun generator_binds_projected_runtime_class_parameters_without_module_marshaler() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IWidgetValue",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("22222222-2222-2222-2222-222222222222"),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "WidgetValue",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Sample.Foundation.IWidgetValue",
                            implementedInterfaces = listOf(
                                io.github.composefluent.winrt.metadata.WinRTInterfaceImplementationDefinition("Sample.Foundation.IWidgetValue", isDefault = true),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IWidget",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-1111-1111-1111-111111111111"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "setValue",
                                    returnTypeName = "Unit",
                                    parameters = listOf(WinRTParameterDefinition("value", "Sample.Foundation.WidgetValue")),
                                    methodRowId = 10,
                                ),
                                WinRTMethodDefinition(
                                    name = "setNamedValue",
                                    returnTypeName = "Unit",
                                    parameters = listOf(
                                        WinRTParameterDefinition("name", "String"),
                                        WinRTParameterDefinition("value", "Sample.Foundation.WidgetValue"),
                                    ),
                                    methodRowId = 11,
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "Widget",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Sample.Foundation.IWidget",
                            implementedInterfaces = listOf(
                                io.github.composefluent.winrt.metadata.WinRTInterfaceImplementationDefinition("Sample.Foundation.IWidget", isDefault = true),
                            ),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "setValue",
                                    returnTypeName = "Unit",
                                    parameters = listOf(WinRTParameterDefinition("value", "Sample.Foundation.WidgetValue")),
                                ),
                                WinRTMethodDefinition(
                                    name = "setNamedValue",
                                    returnTypeName = "Unit",
                                    parameters = listOf(
                                        WinRTParameterDefinition("name", "String"),
                                        WinRTParameterDefinition("value", "Sample.Foundation.WidgetValue"),
                                    ),
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val generated = KotlinProjectionGenerator()
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
        val widgetContents = generated.getValue("Widget.kt").contents
        val widgetInterfaceContents = generated.getValue("IWidget.kt").contents

        assertTrue(widgetContents.contains("IWidget"))
        assertTrue(widgetContents.contains("WinRTObjectBase<IInspectableReference>(_inner,"))
        assertFalse(widgetContents.contains("override val nativeObject"))
        assertTrue(widgetContents.contains("fun setValue(`value`: WidgetValue?)"))
        assertFalse(widgetContents, widgetContents.contains("((value as IWinRTObject).nativeObject.pointer).asRawAddress()"))
        assertTrue(widgetContents.contains("fun setNamedValue(name: String, `value`: WidgetValue?)"))
        assertEquals(2, widgetInterfaceContents.projectionCallSiteCount())
        assertTrue(widgetInterfaceContents, widgetInterfaceContents.contains("val __winrtCallSiteArgument2: WidgetValue"))
        assertFalse(generated.containsKey("WinRTModulePlatformAbiCall.kt"))
        assertFalse(widgetInterfaceContents, widgetInterfaceContents.contains("((value as IWinRTObject).nativeObject.pointer).asRawAddress()"))
    }
}
