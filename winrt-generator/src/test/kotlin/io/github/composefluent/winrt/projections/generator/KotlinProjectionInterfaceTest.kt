package io.github.composefluent.winrt.projections.generator

import io.github.composefluent.winrt.metadata.WinRTMetadataProjectionContext
import com.squareup.kotlinpoet.CodeBlock
import com.squareup.kotlinpoet.ClassName
import io.github.composefluent.winrt.metadata.WinRTActivationShape
import io.github.composefluent.winrt.metadata.WinRTCustomAttributeDefinition
import io.github.composefluent.winrt.metadata.WinRTEnumMemberDefinition
import io.github.composefluent.winrt.metadata.WinRTFieldDefinition
import io.github.composefluent.winrt.metadata.WinRTGenericParameterDefinition
import io.github.composefluent.winrt.metadata.WinRTIntegralType
import io.github.composefluent.winrt.metadata.WinRTInterfaceImplementationDefinition
import io.github.composefluent.winrt.metadata.WinRTMethodDefinition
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
        val model = modelIn("Sample.Foundation",
            sampleInterface("IMixedStatics", "11111111-2222-3333-4444-555555555555").copy(
                methods = listOf(WinRTMethodDefinition("Start", "Unit", methodRowId = 101)),
                properties = listOf(
                    WinRTPropertyDefinition("Current", "String",
                        getterMethodName = "get_Current",
                        getterMethodRowId = 100,
                    ),
                ),
            ),
        )

        val contents = KotlinProjectionGenerator()
            .generate(model)
            .single { it.relativePath.endsWith("IMixedStatics.kt") }
            .contents

        contents.assertContainsAll("const val CURRENT_GETTER_SLOT: Int = 6", "const val START_SLOT: Int = 7")
    }

    @Test
    fun generator_emits_single_native_projection_wrapper_for_method_only_interfaces() {
        val model = modelIn("Sample.Foundation",
            sampleInterface("ICalculator", "11111111-2222-3333-4444-555555555555").copy(
                methods = listOf(
                    WinRTMethodDefinition("Add", "Int",
                        parameters = listOf(
                            WinRTParameterDefinition("left", "Int"),
                            WinRTParameterDefinition("right", "Int"),
                        ),
                    ),
                ),
            ),
        )

        val contents = KotlinProjectionGenerator().generate(model).single { it.relativePath.endsWith("/ICalculator.kt") }.contents

        contents.assertContainsAll(
            "TYPE_HANDLE: WinRTTypeHandle", "WinRTTypeHandle(", "private class NativeProjection(",
            "WinRTObjectBase<IUnknownReference>(nativeObject, Metadata.TYPE_HANDLE)",
            "fun wrap(instance: IUnknownReference): ICalculator = NativeProjection(instance)",
        )
        contents.assertExcludesAll("override val primaryTypeHandle")
        assertTrue(contents.replace(Regex("\\s+"), " ").contains(
            "registerInterfaceProjectionFactory(TYPE_HANDLE) { instance -> NativeProjection(instance) }",
        ))
        assertFalse(contents.contains("return object : ICalculator, IWinRTObject"))
    }

    @Test
    fun generator_marshals_nullable_delegate_setters_without_runtime_proxy_fallback() {
        val model = modelIn("Sample.Foundation",
            sampleInterface("IAsyncAction", "11111111-2222-3333-4444-555555555585").copy(
                implementedInterfaces = listOf(WinRTInterfaceImplementationDefinition("Sample.Foundation.IAsyncInfo")),
                methods = listOf(WinRTMethodDefinition("GetResults", "Unit", methodRowId = 8)),
                properties = listOf(
                    WinRTPropertyDefinition("Completed", "Sample.Foundation.AsyncActionCompletedHandler?",
                        getterMethodName = "get_Completed",
                        setterMethodName = "put_Completed",
                        getterMethodRowId = 6,
                        setterMethodRowId = 7,
                    ),
                ),
            ),
            sampleInterface("IAsyncInfo", "11111111-2222-3333-4444-555555555587").copy(
                properties = listOf(
                    WinRTPropertyDefinition("Id", "UInt",
                        getterMethodName = "get_Id",
                        getterMethodRowId = 9,
                    ),
                ),
            ),
            WinRTTypeDefinition("Sample.Foundation", "AsyncActionCompletedHandler", WinRTTypeKind.Delegate,
                iid = Guid("11111111-2222-3333-4444-555555555586"),
                methods = listOf(
                    WinRTMethodDefinition("Invoke", "Unit",
                        parameters = listOf(
                            WinRTParameterDefinition("asyncInfo", "Sample.Foundation.IAsyncAction"),
                            WinRTParameterDefinition("asyncStatus", "Int"),
                        ),
                    ),
                ),
            ),
        )

        val generated = KotlinProjectionGenerator(emitSupportFiles = true).generate(model)
        val contents = generated.single { it.relativePath.endsWith("IAsyncAction.kt") }.contents
        val support = generated.single { it.relativePath.endsWith("WinRTModulePlatformAbiCall.kt") }.contents

        contents.assertContainsAll(
            "private class NativeProjection(", "const val COMPLETED_GETTER_SLOT: Int = 6",
            "const val COMPLETED_SETTER_SLOT: Int = 7", "const val GETRESULTS_SLOT: Int = 8",
        )
        assertTrue(contents, contents.projectionCallSiteCount() > 0)
        assertTrue(contents, contents.contains("val __winrtCallSiteArgument2: AsyncActionCompletedHandler?"))
        support.assertContainsAll("kind = WinRTProjectionAbiTypeKind.COM_REFERENCE")
        support.assertExcludesAll("role = WinRTProjectionAbiCodecRole.CREATE_MARSHALER")
        assertFalse(contents, contents.contains("IAsyncAction::class.java"))
    }

    @Test
    fun generator_emits_metadata_for_empty_exclusive_interfaces_with_native_projection() {
        val model = emptyExclusiveFactoryModel()

        assertTrue(KotlinProjectionGenerator().generate(model).isEmpty())
        val contents = KotlinProjectionGenerator(
            projectionContext = WinRTMetadataProjectionContext(sources = emptyList(), publicExclusiveTo = true),
        ).generate(model).single().contents
        assertTrue(contents.contains("public interface IWidgetFactory"))

        contents.assertContainsAll(
            "private class NativeProjection(", "public companion object Metadata",
            "TYPE_HANDLE: WinRTTypeHandle",
            "fun wrap(instance: IUnknownReference): IWidgetFactory = NativeProjection(instance)",
        )
        contents.assertExcludesAll("Unresolved")
    }

    @Test
    fun generator_keeps_empty_interface_native_projection_in_generated_source_when_support_files_are_enabled() {
        val model = emptyExclusiveFactoryModel()

        val filesByName = KotlinProjectionGenerator(emitSupportFiles = true,
            projectionContext = WinRTMetadataProjectionContext(sources = emptyList(), idicExclusiveTo = true))
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
        val interfaceContents = filesByName.getValue("IWidgetFactory.kt").contents
        val manifest = filesByName.getValue("compiler-support.tsv").contents

        interfaceContents.assertContainsAll(
            "private class NativeProjection(",
            "fun wrap(instance: IUnknownReference): IWidgetFactory = NativeProjection(instance)",
        )
        assertFalse(manifest, manifest.contains("interface-native"))
    }

    @Test
    fun generator_keeps_supported_method_property_interface_native_projection_in_generated_source() {
        val model = modelIn("Sample.Foundation",
            sampleWidgetInterface().copy(
                methods = listOf(
                    WinRTMethodDefinition("Add", "Int",
                        parameters = listOf(
                            WinRTParameterDefinition("left", "Int"),
                            WinRTParameterDefinition("right", "Int"),
                        ),
                        methodRowId = 10,
                    ),
                ),
                properties = listOf(
                    WinRTPropertyDefinition("Title", "String",
                        getterMethodName = "get_Title",
                        setterMethodName = "put_Title",
                        getterMethodRowId = 11,
                        setterMethodRowId = 12,
                    ),
                ),
            ),
        )

        val filesByName = KotlinProjectionGenerator(emitSupportFiles = true)
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
        val interfaceContents = filesByName.getValue("IWidget.kt").contents

        interfaceContents.assertContainsAll(
            "private class NativeProjection(", "override fun add(left: Int, right: Int): Int",
            "override var title: String", "WinRTProjectionIntrinsic.getString(",
            "WinRTProjectionIntrinsic.setString(",
        )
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
        val model = modelIn("Sample.Xaml",
            WinRTTypeDefinition("Sample.Xaml", "IElement", WinRTTypeKind.Interface,
                iid = Guid("11111111-2222-3333-4444-555555555561"),
            ),
            WinRTTypeDefinition("Sample.Xaml", "Element", WinRTTypeKind.RuntimeClass,
                iid = Guid("11111111-2222-3333-4444-555555555562"),
                defaultInterfaceName = "Sample.Xaml.IElement",
                implementedInterfaces = listOf(
                    WinRTInterfaceImplementationDefinition("Sample.Xaml.IElement", isDefault = true),
                ),
            ),
            WinRTTypeDefinition("Sample.Xaml", "IPanel", WinRTTypeKind.Interface,
                iid = Guid("11111111-2222-3333-4444-555555555563"),
                properties = listOf(
                    WinRTPropertyDefinition("Content", "Sample.Xaml.Element",
                        getterMethodName = "get_Content",
                        setterMethodName = "put_Content",
                        getterMethodRowId = 10,
                        setterMethodRowId = 11,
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
        interfaceContents.assertContainsAll(
            "val __winrtCallSiteResult: Element?", "val __winrtCallSiteArgument2: Element?",
            "winRTProjectionCallSiteArguments",
        )
        interfaceContents.assertExcludesAll(
            "WinRTModulePlatformAbiCall.",
            "WinRTProjectionIntrinsic.getNullableProjectedRuntimeClass",
        )
        assertFalse(filesByName.containsKey("WinRTModulePlatformAbiCall.kt"))
    }

    @Test
    fun generator_routes_runtime_owned_floating_point_getters_and_setters_directly() {
        val model = modelIn("Sample.Foundation",
            sampleInterface("IRange", "11111111-2222-3333-4444-555555555557").copy(
                properties = listOf(
                    WinRTPropertyDefinition("Minimum", "Double",
                        getterMethodName = "get_Minimum",
                        setterMethodName = "put_Minimum",
                        getterMethodRowId = 10,
                        setterMethodRowId = 11,
                    ),
                ),
            ),
        )

        val filesByName = KotlinProjectionGenerator(emitSupportFiles = true)
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
        val interfaceContents = filesByName.getValue("IRange.kt").contents

        interfaceContents.assertContainsAll("private class NativeProjection(", "WinRTProjectionIntrinsic.getDouble")
        assertEquals(0, interfaceContents.projectionCallSiteCount())
        interfaceContents.assertContainsAll("WinRTProjectionIntrinsic.setDouble(")
        interfaceContents.assertExcludesAll("Fixed WinRT ABI call")

        assertFalse(interfaceContents, interfaceContents.contains("WinRTModulePlatformAbiCall.setDouble"))
        assertFalse(filesByName.containsKey("WinRTModulePlatformAbiCall.kt"))
        assertFalse(interfaceContents, interfaceContents.contains("wrapGeneratedInterfaceProjection(TYPE_HANDLE, instance) as IRange"))
    }

    @Test
    fun generator_merges_float_string_unit_interface_methods_into_annotated_module_call_sites() {
        val model = modelIn("Sample.Foundation",
            sampleInterface("IKeyFrameAnimation", "11111111-2222-3333-4444-555555555558").copy(
                methods = listOf(
                    WinRTMethodDefinition("InsertExpressionKeyFrame", "Unit",
                        parameters = listOf(
                            WinRTParameterDefinition("normalizedProgressKey", "Float"),
                            WinRTParameterDefinition("value", "String"),
                        ),
                        methodRowId = 13,
                    ),
                    WinRTMethodDefinition("InsertExpressionKeyFrame2", "Unit",
                        parameters = listOf(
                            WinRTParameterDefinition("normalizedProgressKey", "Float"),
                            WinRTParameterDefinition("value", "String"),
                        ),
                        methodRowId = 15,
                    ),
                    WinRTMethodDefinition("InsertExpressionKeyFrame", "Unit",
                        parameters = listOf(
                            WinRTParameterDefinition("normalizedProgressKey", "Float"),
                            WinRTParameterDefinition("value", "String"),
                            WinRTParameterDefinition("easingFunction", "Sample.Foundation.CompositionEasingFunction"),
                        ),
                        methodRowId = 14,
                    ),
                    WinRTMethodDefinition("InsertExpressionKeyFrame2", "Unit",
                        parameters = listOf(
                            WinRTParameterDefinition("normalizedProgressKey", "Float"),
                            WinRTParameterDefinition("value", "String"),
                            WinRTParameterDefinition("easingFunction", "Sample.Foundation.CompositionEasingFunction"),
                        ),
                        methodRowId = 16,
                    ),
                ),
            ),
            sampleInterface("ICompositionEasingFunction", "11111111-2222-3333-4444-555555555562"),
            sampleRuntimeClass("CompositionEasingFunction"),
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
        moduleAbiContents.assertContainsAll("Lowered while compiling the generated WinRT module")
        moduleAbiContents.assertExcludesAll("WinRTProjectionIntrinsic.callUnit(")
        interfaceContents.assertContainsAll("normalizedProgressKey,", "value,")
        interfaceContents.assertExcludesAll("callUnitWith")
        moduleAbiContents.assertExcludesAll(
            "kind = WinRTProjectionAbiTypeKind.COM_REFERENCE",
            "role = WinRTProjectionAbiCodecRole.TO_ABI",
        )
        interfaceContents.assertExcludesAll(
            "easingFunction as IWinRTObject,", "HString.createReference(value)",
            "ComVtableInvoker.invokeGenericArgs",
        )
    }

    @Test
    fun generator_marks_low_frequency_descriptor_unit_shape_at_the_call_point() {
        val model = modelIn("Sample.Foundation",
            sampleInterface("IKeyFrameAnimation", "11111111-2222-3333-4444-555555555578").copy(
                methods = listOf(
                    WinRTMethodDefinition("InsertExpressionKeyFrame", "Unit",
                        parameters = listOf(
                            WinRTParameterDefinition("normalizedProgressKey", "Float"),
                            WinRTParameterDefinition("value", "String"),
                        ),
                        methodRowId = 13,
                    ),
                ),
            ),
        )

        val filesByName = KotlinProjectionGenerator(emitSupportFiles = true)
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
        val interfaceContents = filesByName.getValue("IKeyFrameAnimation.kt").contents

        assertFalse(interfaceContents, interfaceContents.contains("kotlin.run {"))
        assertEquals(1, interfaceContents.projectionCallSiteCount())
        assertTrue(interfaceContents, interfaceContents.contains("val __winrtCallSiteArgument2: Float = normalizedProgressKey"))
        assertTrue(interfaceContents, interfaceContents.normalizedSource().contains("val __winrtCallSiteArgument3: String = value"))
        interfaceContents.assertExcludesAll(
            "withWinRTHStringReference(", "requireSuccess()",
            "WinRTModulePlatformAbiCall.callUnit_Float_String(",
            "WinRTProjectionIntrinsic.callUnit(", "fun __winrtCallSite_",
        )
        assertFalse(filesByName.containsKey("WinRTModulePlatformAbiCall.kt"))
        assertFalse(interfaceContents, interfaceContents.contains("ComVtableInvoker.invokeGenericArgs"))
    }

    fun generator_routes_string_float_unit_interface_methods_through_projection_intrinsic() {
        val model = modelIn("Sample.Foundation",
            sampleInterface("ICompositionPropertySet", "11111111-2222-3333-4444-555555555559").copy(
                methods = listOf(
                    WinRTMethodDefinition("InsertScalar", "Unit",
                        parameters = listOf(
                            WinRTParameterDefinition("propertyName", "String"),
                            WinRTParameterDefinition("value", "Float"),
                        ),
                        methodRowId = 15,
                    ),
                ),
            ),
        )

        val filesByName = KotlinProjectionGenerator(emitSupportFiles = true)
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
        val interfaceContents = filesByName.getValue("ICompositionPropertySet.kt").contents
        val moduleAbiContents = filesByName.getValue("WinRTModulePlatformAbiCall.kt").contents

        interfaceContents.assertContainsAll(
            "private class NativeProjection(",
            "WinRTModulePlatformAbiCall.callUnit_String_Float(",
        )
        moduleAbiContents.assertContainsAll("WinRTProjectionIntrinsic.callUnit(", "\"String,Float\"")
        interfaceContents.assertContainsAll("propertyName,", "value,")
        interfaceContents.assertExcludesAll(
            "callUnitWith", "HString.createReference(propertyName)", "ComVtableInvoker.invokeGenericArgs",
        )
    }

    @Test
    fun generator_marks_single_use_double_double_unit_method_at_the_call_point() {
        val model = modelIn("Sample.Foundation",
            sampleInterface("IRangeBaseOverrides", "11111111-2222-3333-4444-555555555561").copy(
                methods = listOf(
                    WinRTMethodDefinition("OnValueChanged", "Unit",
                        parameters = listOf(
                            WinRTParameterDefinition("oldValue", "Double"),
                            WinRTParameterDefinition("newValue", "Double"),
                        ),
                        methodRowId = 17,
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
        interfaceContents.assertContainsAll(
            "Double = oldValue", "Double = newValue", "winRTProjectionCallSiteArguments",
        )
        interfaceContents.assertExcludesAll("WinRTProjectionIntrinsic.callUnit(")
        assertFalse(filesByName.containsKey("WinRTModulePlatformAbiCall.kt"))
        assertFalse(interfaceContents, interfaceContents.contains("ComVtableInvoker.invokeGenericArgs"))
    }

    @Test
    fun generator_marks_distinct_single_use_boolean_and_scalar_returns_at_the_call_points() {
        val model = modelIn("Sample.Foundation",
            sampleInterface("ICompositionPropertySet", "11111111-2222-3333-4444-555555555564").copy(
                methods = listOf(
                    WinRTMethodDefinition("HasProperty", "Boolean",
                        parameters = listOf(WinRTParameterDefinition("propertyName", "String")),
                        methodRowId = 18,
                    ),
                    WinRTMethodDefinition("GetScalar", "Float",
                        parameters = listOf(WinRTParameterDefinition("propertyName", "String")),
                        methodRowId = 19,
                    ),
                    WinRTMethodDefinition("GetLevel", "Short",
                        parameters = listOf(WinRTParameterDefinition("propertyName", "String")),
                        methodRowId = 20,
                    ),
                    WinRTMethodDefinition("GetFlags", "Byte",
                        parameters = listOf(WinRTParameterDefinition("propertyName", "String")),
                        methodRowId = 21,
                    ),
                    WinRTMethodDefinition("GetKind", "UByte",
                        parameters = listOf(WinRTParameterDefinition("propertyName", "String")),
                        methodRowId = 22,
                    ),
                    WinRTMethodDefinition("GetCode", "UShort",
                        parameters = listOf(WinRTParameterDefinition("propertyName", "String")),
                        methodRowId = 23,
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
        interfaceContents.assertContainsAll("winRTProjectionCallSiteArguments")
        interfaceContents.assertExcludesAll(
            "WinRTProjectionIntrinsic.callBoolean(", "WinRTProjectionIntrinsic.callScalar(",
        )
        assertFalse(filesByName.containsKey("WinRTModulePlatformAbiCall.kt"))
        interfaceContents.assertExcludesAll("ComVtableInvoker.invokeArgs", "ComVtableInvoker.invokeGenericArgs")
    }

    @Test
    fun generator_merges_string_projected_object_unit_methods_into_annotated_module_call_sites() {
        val model = modelIn("Sample.Foundation",
            sampleInterface("ICompositionAnimation", "11111111-2222-3333-4444-555555555560").copy(
                methods = listOf(
                    WinRTMethodDefinition("SetReferenceParameter", "Unit",
                        parameters = listOf(
                            WinRTParameterDefinition("key", "String"),
                            WinRTParameterDefinition("compositionObject", "Sample.Foundation.CompositionObject"),
                        ),
                        methodRowId = 16,
                    ),
                    WinRTMethodDefinition("SetReferenceParameter2", "Unit",
                        parameters = listOf(
                            WinRTParameterDefinition("key", "String"),
                            WinRTParameterDefinition("compositionObject", "Sample.Foundation.CompositionObject"),
                        ),
                        methodRowId = 17,
                    ),
                ),
            ),
            sampleInterface("ICompositionObject", "11111111-2222-3333-4444-555555555563"),
            sampleRuntimeClass("CompositionObject"),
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
        moduleAbiContents.assertContainsAll("Lowered while compiling the generated WinRT module")
        moduleAbiContents.assertExcludesAll("WinRTProjectionIntrinsic.callUnit(")
        interfaceContents.assertContainsAll("key,")
        interfaceContents.assertExcludesAll("callUnitWith")
        moduleAbiContents.assertExcludesAll(
            "kind = WinRTProjectionAbiTypeKind.COM_REFERENCE",
            "role = WinRTProjectionAbiCodecRole.TO_ABI",
        )
        interfaceContents.assertExcludesAll(
            "compositionObject as IWinRTObject,", "HString.createReference(key)",
            "ComVtableInvoker.invokeArgs",
            "((compositionObject as IWinRTObject).nativeObject.pointer).asRawAddress()",
        )
    }

    @Test
    fun generator_marks_unsupported_interface_native_projection_calls_at_the_call_points() {
        val model = modelIn("Sample.Foundation",
            WinRTTypeDefinition("Sample.Foundation", "Widget", WinRTTypeKind.RuntimeClass,
                defaultInterfaceName = "Sample.Foundation.IWidget",
            ),
            sampleWidgetInterface("11111111-2222-3333-4444-555555555566").copy(
                methods = listOf(WinRTMethodDefinition("Reset", "Unit", methodRowId = 11)),
                properties = listOf(
                    WinRTPropertyDefinition("Owner", "Sample.Foundation.Widget",
                        getterMethodName = "get_Owner",
                        getterMethodRowId = 10,
                    ),
                ),
            ),
        )

        val interfaceContents = KotlinProjectionGenerator(emitSupportFiles = true)
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
            .getValue("IWidget.kt")
            .contents

        interfaceContents.assertContainsAll(
            "private class NativeProjection(",
            "fun wrap(instance: IUnknownReference): IWidget = NativeProjection(instance)",
            "override fun reset()",
        )
        assertEquals(1, interfaceContents.projectionCallSiteCount())
        interfaceContents.assertContainsAll(
            "WinRTProjectionIntrinsic.invokeVoid(", "winRTProjectionCallSiteArguments",
        )
        interfaceContents.assertCallSiteResult("Widget?")
        interfaceContents.assertContainsAll("IWidget.Metadata.RESET_SLOT")
        interfaceContents.assertExcludesAll(
            "WinRTProjectionIntrinsic.callUnit(",
            "ComVtableInvoker.invoke(instance = nativeObject.pointer",
            "WinRTProjectionIntrinsic.invokeUnit",
            "wrapGeneratedInterfaceProjection(TYPE_HANDLE, instance) as IWidget",
        )
    }

    @Test
    fun generator_fails_interface_native_projection_closed_for_missing_event_remove_accessor() {
        val model = modelIn("Sample.Foundation",
            WinRTTypeDefinition("Sample.Foundation", "EventHandlerCallback", WinRTTypeKind.Delegate,
                iid = Guid("11111111-2222-3333-4444-555555555567"),
                methods = listOf(
                    WinRTMethodDefinition("Invoke", "Unit",
                        parameters = listOf(
                            WinRTParameterDefinition("sender", "Object"),
                            WinRTParameterDefinition("args", "Object"),
                        ),
                        methodRowId = 6,
                    ),
                ),
            ),
            sampleWidgetInterface("11111111-2222-3333-4444-555555555568").copy(
                events = listOf(
                    WinRTEventDefinition(
                        name = "Changed",
                        delegateTypeName = "Sample.Foundation.EventHandlerCallback",
                        addMethodName = "add_Changed",
                        addMethodRowId = 6,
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
        val model = modelIn("Sample.Foundation",
            sampleInterface("IChild", "11111111-2222-3333-4444-555555555558"),
            sampleWidgetInterface("11111111-2222-3333-4444-555555555559").copy(
                properties = listOf(
                    WinRTPropertyDefinition("Child", "Sample.Foundation.IChild",
                        getterMethodName = "get_Child",
                        getterMethodRowId = 10,
                    ),
                    WinRTPropertyDefinition("Items", "Windows.Foundation.Collections.IVector<String>",
                        getterMethodName = "get_Items",
                        getterMethodRowId = 11,
                    ),
                ),
            ),
        )

        val filesByName = KotlinProjectionGenerator(emitSupportFiles = true)
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
        val interfaceContents = filesByName.getValue("IWidget.kt").contents
        val supportContents = filesByName.getValue("WinRTModulePlatformAbiCall.kt").contents

        interfaceContents.assertContainsAll(
            "val child: IChild?", "val items: MutableList<String>", "private class NativeProjection(",
        )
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
        interfaceContents.assertContainsAll("winRTProjectionCallSiteArguments")
        interfaceContents.assertExcludesAll(
            "WinRTModulePlatformAbiCall.",
            "WinRTProjectionIntrinsic.getNullableProjectedInterface",
            "IChild.Metadata::wrap",
        )
        assertEquals(0, supportContents.projectionCallSiteCount())
        supportContents.assertContainsAll(
            "kind = WinRTProjectionAbiTypeKind.COM_REFERENCE",
            "role = WinRTProjectionAbiCodecRole.FROM_ABI",
        )
        val normalizedSupport = supportContents.normalizedSource()
        assertTrue(
            supportContents,
            Regex(
                "public val (metadata_[a-f0-9]+): WinRTListProjection\\.Descriptor<String> " +
                    "get\\(\\) = MetadataLayer_[0-9]+\\.metadata_[a-f0-9]+",
            ).containsMatchIn(normalizedSupport),
        )
        assertTrue(
            supportContents,
            Regex(
                "private object MetadataLayer_[0-9]+ \\{ public val metadata_[a-f0-9]+: " +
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
        interfaceContents.assertExcludesAll(
            "ComVtableInvoker.invokeArgs", "ComVtableInvoker.invokeGenericArgs",
            "wrapGeneratedInterfaceProjection(TYPE_HANDLE, instance) as IWidget",
        )
    }

    @Test
    fun generator_routes_fallback_closable_close_through_runtime_intrinsic() {
        val model = modelOf(
            namespaceOf("Windows.Foundation",
                foundationInterface("IClosable", "30d5a829-7fa4-4026-83bb-d75bae4ea99e").copy(
                    methods = listOf(WinRTMethodDefinition(name = "Close", returnTypeName = "Unit", methodRowId = 6)),
                ),
            ),
            namespaceOf("Sample.Foundation",
                sampleInterface("IChild", "11111111-2222-3333-4444-555555555558"),
                sampleWidgetInterface("11111111-2222-3333-4444-555555555559").copy(
                    implementedInterfaces = listOf(
                        WinRTInterfaceImplementationDefinition("Windows.Foundation.IClosable"),
                    ),
                    properties = listOf(
                        WinRTPropertyDefinition("Child", "Sample.Foundation.IChild",
                            getterMethodName = "get_Child",
                            getterMethodRowId = 10,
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

        interfaceContents.assertContainsAll(
            "public interface IWidget : AutoCloseable", "@WinRTProjectedInterface",
            "private class NativeProjection(", "override fun close()",
        )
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
        assertTrue(closeBody, closeBody.containsIgnoringWhitespace("WinRTProjectionIntrinsic.invokeVoid( __iClosable, 6,"))
        closeBody.assertExcludesAll("nativeObject")
        interfaceContents.assertExcludesAll(
            "WinRTProjectionIntrinsic.callUnit(",
            "ComVtableInvoker.invoke(instance = nativeObject.pointer",
        )
    }

    @Test
    fun generator_keeps_inherited_interface_native_projection_in_generated_source() {
        val model = modelIn("Sample.Foundation",
            sampleInterface("IBaseWidget", "11111111-2222-3333-4444-555555555555").copy(
                methods = listOf(WinRTMethodDefinition("Reset", "Unit", methodRowId = 10)),
                properties = listOf(
                    WinRTPropertyDefinition("Title", "String",
                        getterMethodName = "get_Title",
                        getterMethodRowId = 11,
                    ),
                ),
            ),
            sampleInterface("IChildWidget", "22222222-2222-3333-4444-555555555555").copy(
                implementedInterfaces = listOf(WinRTInterfaceImplementationDefinition("Sample.Foundation.IBaseWidget")),
                methods = listOf(WinRTMethodDefinition("Activate", "Boolean", methodRowId = 20)),
                properties = listOf(
                    WinRTPropertyDefinition("Count", "Int",
                        getterMethodName = "get_Count",
                        getterMethodRowId = 21,
                    ),
                ),
            ),
        )

        val filesByName = KotlinProjectionGenerator(emitSupportFiles = true)
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
        val interfaceContents = filesByName.getValue("IChildWidget.kt").contents

        interfaceContents.assertContainsAll(
            "private class NativeProjection(", "@JvmField", "@JvmSynthetic", "internal var _iBaseWidgetCache:", "override fun reset()",
            "override val title: String", "override fun activate(): Boolean", "override val count: Int",
        )
        interfaceContents.assertExcludesAll("_defaultInterface")
    }

    @Test
    fun generator_routes_native_projection_events_through_event_source_table() {
        val model = modelOf(
            namespaceOf("Windows.Foundation",
                foundationEventHandler("33333333-2222-3333-4444-555555555555"),
            ),
            namespaceOf("Sample.Foundation",
                sampleInterface("ICalculator", "11111111-2222-3333-4444-555555555555").copy(
                    methods = listOf(WinRTMethodDefinition("Reset", "Unit", methodRowId = 6)),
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
        )

        val contents = KotlinProjectionGenerator().generate(model).single { it.relativePath.endsWith("ICalculator.kt") }.contents

        contents.assertContainsAll(
            "private class NativeProjection(", "WinRTEventProjectionHelper_", ".createEvent_",
            "ICalculator.Metadata.CHANGED_ADD_SLOT", ".add(handler)", ".remove(token)",
        )
    }

    @Test
    fun generator_merges_required_interface_property_accessors_across_interfaces() {
        val model = modelIn("Sample.Foundation",
            sampleInterface("INameReader", "11111111-2222-3333-4444-555555555555").copy(
                properties = listOf(
                    WinRTPropertyDefinition("Name", "String",
                        getterMethodName = "get_Name",
                        getterMethodRowId = 1,
                    ),
                ),
            ),
            sampleInterface("INameWriter", "22222222-2222-3333-4444-555555555555").copy(
                properties = listOf(
                    WinRTPropertyDefinition("Name", "String",
                        setterMethodName = "put_Name",
                        setterMethodRowId = 1,
                    ),
                ),
            ),
            WinRTTypeDefinition("Sample.Foundation", "NamedObject", WinRTTypeKind.RuntimeClass,
                defaultInterfaceName = "Sample.Foundation.INameReader",
                implementedInterfaces = listOf(
                    WinRTInterfaceImplementationDefinition("Sample.Foundation.INameReader", isDefault = true),
                    WinRTInterfaceImplementationDefinition("Sample.Foundation.INameWriter"),
                ),
            ),
        )

        val contents = KotlinProjectionGenerator().generate(model)
            .single { it.relativePath.endsWith("NamedObject.kt") }
            .contents

        assertEquals(1, "override var name: String".toRegex().findAll(contents).count())
        contents.assertContainsAll("INameReader.Metadata.NAME_GETTER_SLOT", "INameWriter.Metadata.NAME_SETTER_SLOT")
    }

    @Test
    fun generator_binds_static_methods_and_properties_through_static_interfaces() {
        val model = modelOf(
            namespaceOf("Windows.Foundation",
                foundationEventHandler("44444444-4444-4444-4444-444444444444"),
            ),
            namespaceOf("Sample.Foundation",
                sampleWidgetInterface(iid = "11111111-1111-1111-1111-111111111111"),
                sampleInterface("IWidgetStatics", "22222222-2222-2222-2222-222222222222").copy(
                    methods = listOf(
                        WinRTMethodDefinition("parse", "Sample.Foundation.Widget",
                            parameters = listOf(WinRTParameterDefinition("value", "String")),
                            methodRowId = 10,
                        ),
                        WinRTMethodDefinition("getOwner", "Sample.Foundation.Widget",
                            parameters = listOf(WinRTParameterDefinition("element", "Sample.Foundation.Widget")),
                            methodRowId = 16,
                        ),
                        WinRTMethodDefinition("isVisible", "Boolean",
                            parameters = listOf(WinRTParameterDefinition("element", "Sample.Foundation.Widget")),
                            methodRowId = 17,
                        ),
                        WinRTMethodDefinition("show", "Unit",
                            parameters = listOf(WinRTParameterDefinition("element", "Sample.Foundation.Widget")),
                            methodRowId = 18,
                        ),
                    ),
                    properties = listOf(
                        WinRTPropertyDefinition("Count", "Int",
                            getterMethodName = "get_Count",
                            getterMethodRowId = 11,
                        ),
                        WinRTPropertyDefinition("StaticToken", "Microsoft.UI.Xaml.DependencyProperty",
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
                sampleInterface("IWidgetStatics2", "33333333-3333-3333-3333-333333333333").copy(
                    properties = listOf(
                        WinRTPropertyDefinition("Count", "Int",
                            setterMethodName = "put_Count",
                            setterMethodRowId = 12,
                        ),
                    ),
                ),
                WinRTTypeDefinition("Sample.Foundation", "Widget", WinRTTypeKind.RuntimeClass,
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
            namespaceOf("Microsoft.UI.Xaml",
                WinRTTypeDefinition("Microsoft.UI.Xaml", "IDependencyProperty", WinRTTypeKind.Interface,
                    iid = Guid("55555555-5555-5555-5555-555555555555"),
                ),
                WinRTTypeDefinition("Microsoft.UI.Xaml", "DependencyProperty", WinRTTypeKind.RuntimeClass,
                    defaultInterfaceName = "Microsoft.UI.Xaml.IDependencyProperty",
                    implementedInterfaces = listOf(
                        WinRTInterfaceImplementationDefinition("Microsoft.UI.Xaml.IDependencyProperty", isDefault = true),
                    ),
                ),
            ),
        )

        val filesByName = KotlinProjectionGenerator()
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
        val widgetContents = filesByName.getValue("Widget.kt").contents
        val generatedContents = filesByName.combinedContents()

        widgetContents.assertContainsAll(
            "_iWidgetStaticsCache ?: _iWidgetStaticsMake()",
            "fun iWidgetStatics(): IUnknownReference", "fun parse(`value`: String): Widget",
        )
        assertTrue(generatedContents, generatedContents.projectionCallSiteCount() > 0)
        generatedContents.assertExcludesAll(
            "kind = WinRTProjectionAbiTypeKind.COM_REFERENCE",
            "ComVtableInvoker.invokeArgs",
        )
        widgetContents.assertContainsAll(
            "fun getOwner(element: Widget?): Widget", "STATIC_GETOWNER_SLOT",
            "fun isVisible(element: Widget?): Boolean", "fun show(element: Widget?)",
            "const val STATIC_PARSE_SLOT: Int =", "var count: Int",
            "const val STATIC_COUNT_GETTER_SLOT: Int =", "const val STATIC_COUNT_SETTER_SLOT: Int =",
        )
        widgetContents.assertExcludesAll("WinRTStaticProjectionInterop")
        assertFalse(generatedContents, generatedContents.contains("role = WinRTProjectionAbiCodecRole.TO_ABI"))
        widgetContents.assertContainsAll(
            "public companion object Metadata", "val staticToken: DependencyProperty?",
            "STATIC_STATICTOKEN_GETTER_SLOT", "val changed: WinRTEvent<EventHandler<Int>>",
            "__winrtEventChangedCache ?: __winrtEventChangedMake()",
            "WinRTEventProjectionHelper_", ".createEvent_", "Metadata.iWidgetStatics()",
            "STATIC_CHANGED_ADD_SLOT",
        )
    }

    @Test
    fun generator_emits_static_runtime_class_forwarding_members_from_static_interfaces() {
        val model = modelIn("Windows.ApplicationModel.DataTransfer",
            WinRTTypeDefinition("Windows.ApplicationModel.DataTransfer", "IClipboardStatics", WinRTTypeKind.Interface,
                iid = Guid("11111111-1111-1111-1111-111111111111"),
                methods = listOf(
                    WinRTMethodDefinition("GetContent", "Windows.ApplicationModel.DataTransfer.DataPackageView",
                        methodRowId = 1,
                    ),
                    WinRTMethodDefinition("SetContent", "Unit",
                        parameters = listOf(
                            WinRTParameterDefinition("content", "Windows.ApplicationModel.DataTransfer.DataPackage"),
                        ),
                        methodRowId = 2,
                    ),
                    WinRTMethodDefinition("Clear", "Unit", methodRowId = 3),
                ),
            ),
            WinRTTypeDefinition("Windows.ApplicationModel.DataTransfer", "IStandardDataFormatsStatics", WinRTTypeKind.Interface,
                iid = Guid("22222222-2222-2222-2222-222222222222"),
                properties = listOf(
                    WinRTPropertyDefinition("Text", "String",
                        getterMethodName = "get_Text",
                        getterMethodRowId = 4,
                    ),
                ),
            ),
            WinRTTypeDefinition("Windows.ApplicationModel.DataTransfer", "Clipboard", WinRTTypeKind.RuntimeClass,
                isStaticType = true,
                activation = WinRTActivationShape(
                    staticInterfaceNames = listOf("Windows.ApplicationModel.DataTransfer.IClipboardStatics"),
                ),
            ),
            WinRTTypeDefinition("Windows.ApplicationModel.DataTransfer", "StandardDataFormats", WinRTTypeKind.RuntimeClass,
                isStaticType = true,
                activation = WinRTActivationShape(
                    staticInterfaceNames = listOf("Windows.ApplicationModel.DataTransfer.IStandardDataFormatsStatics"),
                ),
            ),
            WinRTTypeDefinition("Windows.ApplicationModel.DataTransfer", "IDataPackageView", WinRTTypeKind.Interface,
                iid = Guid("33333333-3333-3333-3333-333333333333"),
            ),
            WinRTTypeDefinition("Windows.ApplicationModel.DataTransfer", "IDataPackage", WinRTTypeKind.Interface,
                iid = Guid("44444444-4444-4444-4444-444444444444"),
            ),
            WinRTTypeDefinition("Windows.ApplicationModel.DataTransfer", "DataPackageView", WinRTTypeKind.RuntimeClass,
                defaultInterfaceName = "Windows.ApplicationModel.DataTransfer.IDataPackageView",
                implementedInterfaces = listOf(
                    WinRTInterfaceImplementationDefinition("Windows.ApplicationModel.DataTransfer.IDataPackageView", isDefault = true),
                ),
            ),
            WinRTTypeDefinition("Windows.ApplicationModel.DataTransfer", "DataPackage", WinRTTypeKind.RuntimeClass,
                defaultInterfaceName = "Windows.ApplicationModel.DataTransfer.IDataPackage",
                implementedInterfaces = listOf(
                    WinRTInterfaceImplementationDefinition("Windows.ApplicationModel.DataTransfer.IDataPackage", isDefault = true),
                ),
            ),
        )

        val filesByName = KotlinProjectionGenerator()
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }

        val clipboard = filesByName.getValue("Clipboard.kt").contents
        clipboard.assertContainsAll(
            "static WinRT class shell", "companion object Metadata", "fun getContent(): DataPackageView",
            "fun setContent(content: DataPackage?)", "fun clear()", "Metadata.iClipboardStatics()",
        )
        val generatedContents = filesByName.combinedContents()
        assertTrue(generatedContents, generatedContents.projectionCallSiteCount() > 0)
        generatedContents.assertContainsAll("DataPackageView")
        generatedContents.assertExcludesAll("kind = WinRTProjectionAbiTypeKind.COM_REFERENCE")

        val standardDataFormats = filesByName.getValue("StandardDataFormats.kt").contents
        standardDataFormats.assertContainsAll(
            "val text: String",
            "Metadata.iStandardDataFormatsStatics()",
            "STATIC_TEXT_GETTER_SLOT",
        )
    }

    @Test
    fun generator_routes_static_unit_methods_through_projection_intrinsic_when_support_files_are_enabled() {
        val model = modelIn("Sample.Foundation",
            sampleWidgetInterface(iid = "11111111-1111-1111-1111-111111111111"),
            sampleInterface("IWidgetStatics", "22222222-2222-2222-2222-222222222222").copy(
                methods = listOf(
                    WinRTMethodDefinition("show", "Unit",
                        parameters = listOf(WinRTParameterDefinition("element", "Sample.Foundation.Widget")),
                        methodRowId = 10,
                    ),
                    WinRTMethodDefinition("setVisible", "Unit",
                        parameters = listOf(
                            WinRTParameterDefinition("element", "Sample.Foundation.Widget"),
                            WinRTParameterDefinition("visible", "Boolean"),
                        ),
                        methodRowId = 11,
                    ),
                ),
            ),
            sampleWidget(activation = WinRTActivationShape(staticInterfaceNames = listOf("Sample.Foundation.IWidgetStatics"))),
        )

        val filesByName = KotlinProjectionGenerator(emitSupportFiles = true)
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
        val widgetContents = filesByName.getValue("Widget.kt").contents
        val moduleAbiContents = filesByName.getValue("WinRTModulePlatformAbiCall.kt").contents

        widgetContents.assertContainsAll(
            "fun show(element: Widget?)",
            "fun setVisible(element: Widget?, visible: Boolean)",
        )
        assertEquals(2, Regex("WinRTModulePlatformAbiCall\\.callSite_[a-f0-9]+\\(").findAll(widgetContents).count())
        assertEquals(2, moduleAbiContents.projectionCallSiteCount())
        val normalizedModuleAbi = moduleAbiContents.normalizedSource()
        assertTrue(moduleAbiContents, normalizedModuleAbi.contains("arg0: Widget"))
        assertTrue(moduleAbiContents, normalizedModuleAbi.contains("arg1: Boolean"))
        moduleAbiContents.assertExcludesAll(
            "kind = WinRTProjectionAbiTypeKind.COM_REFERENCE",
            "role = WinRTProjectionAbiCodecRole.TO_ABI",
        )
        widgetContents.assertExcludesAll("element as IWinRTObject", "WinRTProjectionIntrinsic.callUnit(")
        assertFalse(moduleAbiContents.contains("WinRTProjectionIntrinsic.callUnit("))
        assertFalse(widgetContents.contains("WinRTStaticProjectionInterop.callUnit("))
    }

    @Test
    fun generator_routes_static_boolean_methods_through_projection_intrinsic_when_support_files_are_enabled() {
        val model = modelIn("Sample.Foundation",
            sampleWidgetInterface(iid = "11111111-1111-1111-1111-111111111111"),
            sampleInterface("IWidgetStatics", "22222222-2222-2222-2222-222222222222").copy(
                methods = listOf(
                    WinRTMethodDefinition("isCustomizationSupported", "Boolean", methodRowId = 9),
                    WinRTMethodDefinition("isVisible", "Boolean",
                        parameters = listOf(WinRTParameterDefinition("element", "Sample.Foundation.Widget")),
                        methodRowId = 10,
                    ),
                    WinRTMethodDefinition("listenerExists", "Boolean",
                        parameters = listOf(WinRTParameterDefinition("status", "Sample.Foundation.Status")),
                        methodRowId = 11,
                    ),
                ),
            ),
            WinRTTypeDefinition("Sample.Foundation", "Status", WinRTTypeKind.Enum,
                enumUnderlyingType = WinRTIntegralType.Int32,
                enumMembers = listOf(WinRTEnumMemberDefinition("Ready", 0u), WinRTEnumMemberDefinition("Busy", 1u)),
            ),
            sampleWidget(activation = WinRTActivationShape(staticInterfaceNames = listOf("Sample.Foundation.IWidgetStatics"))),
        )

        val filesByName = KotlinProjectionGenerator(emitSupportFiles = true)
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
        val widgetContents = filesByName.getValue("Widget.kt").contents

        widgetContents.assertContainsAll(
            "fun isVisible(element: Widget?): Boolean", "fun isCustomizationSupported(): Boolean",
            "fun listenerExists(status: Status): Boolean", "WinRTProjectionIntrinsic.getBoolean(",
        )
        val moduleAbiContents = filesByName.getValue("WinRTModulePlatformAbiCall.kt").contents
        assertEquals(2, Regex("WinRTModulePlatformAbiCall\\.callSite_[a-f0-9]+\\(").findAll(widgetContents).count())
        assertEquals(2, moduleAbiContents.projectionCallSiteCount())
        assertTrue(moduleAbiContents, Regex("internal fun callSite_[a-f0-9]+\\([\\s\\S]*?\\): Boolean").findAll(moduleAbiContents).count() == 2)
        moduleAbiContents.assertExcludesAll(
            "kind = WinRTProjectionAbiTypeKind.COM_REFERENCE",
            "kind = WinRTProjectionAbiTypeKind.ENUM", "type = \"Sample.Foundation.Status\"",
        )
        assertFalse(widgetContents.contains("element as IWinRTObject"))
        assertTrue(filesByName.getValue("Status.kt").contents.contains("fun toAbi"))
        assertFalse(widgetContents.contains("WinRTProjectionIntrinsic.callBoolean("))
        assertFalse(moduleAbiContents.contains("WinRTProjectionIntrinsic.callBoolean("))
        assertFalse(widgetContents.contains("WinRTStaticProjectionInterop.callBoolean("))
    }

    @Test
    fun generator_routes_static_descriptor_scalar_methods_through_projection_intrinsic() {
        val model = modelIn("Sample.Foundation",
            sampleWidgetInterface(iid = "11111111-1111-1111-1111-111111111111"),
            sampleInterface("IWidgetStatics", "22222222-2222-2222-2222-222222222222").copy(
                methods = listOf(
                    WinRTMethodDefinition("indexOf", "Int",
                        parameters = listOf(WinRTParameterDefinition("element", "Sample.Foundation.Widget")),
                        methodRowId = 10,
                    ),
                    WinRTMethodDefinition("rankOf", "UInt",
                        parameters = listOf(WinRTParameterDefinition("status", "Sample.Foundation.Status")),
                        methodRowId = 11,
                    ),
                    WinRTMethodDefinition("scoreOf", "Double",
                        parameters = listOf(WinRTParameterDefinition("name", "String")),
                        methodRowId = 12,
                    ),
                ),
            ),
            WinRTTypeDefinition("Sample.Foundation", "Status", WinRTTypeKind.Enum,
                enumUnderlyingType = WinRTIntegralType.Int32,
                enumMembers = listOf(WinRTEnumMemberDefinition("Ready", 0u), WinRTEnumMemberDefinition("Busy", 1u)),
            ),
            sampleWidget(activation = WinRTActivationShape(staticInterfaceNames = listOf("Sample.Foundation.IWidgetStatics"))),
        )

        val filesByName = KotlinProjectionGenerator(emitSupportFiles = true)
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
        val widgetContents = filesByName.getValue("Widget.kt").contents

        widgetContents.assertContainsAll(
            "fun indexOf(element: Widget?): Int", "fun rankOf(status: Status): UInt",
            "fun scoreOf(name: String): Double",
        )
        val moduleAbiContents = filesByName["WinRTModulePlatformAbiCall.kt"]?.contents.orEmpty()
        assertEquals(3, Regex("WinRTModulePlatformAbiCall\\.callSite_[a-f0-9]+\\(").findAll(widgetContents).count())
        assertEquals(3, moduleAbiContents.projectionCallSiteCount())
        moduleAbiContents.assertContainsAll(
            "): Int", "): UInt", "): Double", "returnAbiType = \"kotlin.UInt\"", "arg0: Widget", "arg0: Int",
            "arg0: String",
        )
        moduleAbiContents.assertExcludesAll(
            "kind = WinRTProjectionAbiTypeKind.COM_REFERENCE",
            "kind = WinRTProjectionAbiTypeKind.ENUM", "role = WinRTProjectionAbiCodecRole.TO_ABI",
        )
        assertFalse(
            moduleAbiContents,
            moduleAbiContents.contains("((__value as IWinRTObject).nativeObject.pointer).asRawAddress()"),
        )
        widgetContents.assertExcludesAll(
            "element as IWinRTObject", "WinRTProjectionIntrinsic.callInt32(",
            "WinRTProjectionIntrinsic.callUInt32(", "WinRTProjectionIntrinsic.callDouble(",
            "WinRTStaticProjectionInterop.callInt32(", "WinRTStaticProjectionInterop.callUInt32(",
            "WinRTStaticProjectionInterop.callDouble(", "WinRTProjectionIntrinsic.callScalar(",
        )
        assertFalse(moduleAbiContents.contains("WinRTProjectionIntrinsic.callScalar("))
    }

    @Test
    fun generator_merges_instance_descriptor_scalar_methods_into_annotated_module_call_sites() {
        val model = modelIn("Sample.Foundation",
            sampleInterface("ICalculator", "11111111-1111-1111-1111-111111111111").copy(
                methods = listOf(
                    WinRTMethodDefinition("subtract", "Double",
                        parameters = listOf(
                            WinRTParameterDefinition("left", "Double"),
                            WinRTParameterDefinition("right", "Double"),
                        ),
                        methodRowId = 10,
                    ),
                ),
            ),
            sampleRuntimeClass("Calculator"),
        )

        val filesByName = KotlinProjectionGenerator(emitSupportFiles = true)
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
        val calculatorContents = filesByName.getValue("Calculator.kt").contents
        val moduleAbiContents = filesByName.getValue("WinRTModulePlatformAbiCall.kt").contents

        calculatorContents.assertContainsAll(
            "fun subtract(left: Double, right: Double): Double",
            "WinRTModulePlatformAbiCall.callSite_",
        )
        assertEquals(1, moduleAbiContents.projectionCallSiteCount())
        assertTrue(moduleAbiContents, moduleAbiContents.normalizedSource().contains("arg0: Double, arg1: Double"))
        moduleAbiContents.assertContainsAll("): Double", "Lowered while compiling the generated WinRT module")
        moduleAbiContents.assertExcludesAll("WinRTProjectionIntrinsic.callScalar(")
        calculatorContents.assertContainsAll("left,", "right,")
        calculatorContents.assertExcludesAll("ComVtableInvoker.invokeGenericArgs")
    }

    @Test
    fun generator_marks_instance_struct_arguments_at_the_call_point() {
        data class Case(val method: String, val result: String, val iid: String, val fallback: String)
        listOf(
            Case("length", "Float", "11111111-1111-1111-1111-111111111112", "callScalar"),
            Case("checkPoint", "Boolean", "11111111-1111-1111-1111-111111111113", "callBoolean"),
        ).forEach { (method, result, iid, fallback) ->
            val model = modelIn("Sample.Foundation",
                WinRTTypeDefinition("Sample.Foundation", "Point", WinRTTypeKind.Struct,
                    fields = listOf(WinRTFieldDefinition("X", "Float"), WinRTFieldDefinition("Y", "Float")),
                    abiSize = 8,
                    abiAlignment = 4,
                ),
                sampleInterface("IGeometry", iid).copy(
                    methods = listOf(
                        WinRTMethodDefinition(method, result,
                            parameters = listOf(WinRTParameterDefinition("point", "Sample.Foundation.Point")),
                            methodRowId = 10,
                        ),
                    ),
                ),
                sampleRuntimeClass("Geometry"),
            )

            val filesByName = KotlinProjectionGenerator(emitSupportFiles = true)
                .generate(model)
                .associateBy { it.relativePath.substringAfterLast('/') }
            val pointContents = filesByName.getValue("Point.kt").contents
            val geometryContents = filesByName.getValue("Geometry.kt").contents
            val moduleAbiContents = filesByName.getValue("WinRTModulePlatformAbiCall.kt").contents

            geometryContents.assertContainsAll("fun $method(point: Point): $result", "WinRTModulePlatformAbiCall.callSite_")
            assertEquals(1, moduleAbiContents.projectionCallSiteCount())
            moduleAbiContents.assertContainsAll("arg0: Point", "): $result")
            pointContents.assertContainsAll("kind = WinRTProjectionAbiTypeKind.STRUCT", "size = 8", "alignment = 4")
            moduleAbiContents.assertExcludesAll("name = \"sample.foundation.Point\"", "Point.Metadata.copyTo")
            geometryContents.assertExcludesAll(
                "WinRTProjectionIntrinsic.$fallback(", "PlatformAbi.allocateBytes",
                "ComVtableInvoker.invokeGenericArgs",
            )
        }
    }

    @Test
    fun generator_merges_repeated_struct_setters_by_concrete_type() {
        val model = modelIn("Sample.Foundation",
            WinRTTypeDefinition("Sample.Foundation", "Range", WinRTTypeKind.Struct,
                fields = listOf(
                    WinRTFieldDefinition("Start", "Int", rowId = 1, offset = 0, abiSize = 4, abiAlignment = 4, isBlittable = true),
                    WinRTFieldDefinition("End", "Int", rowId = 2, offset = 4, abiSize = 4, abiAlignment = 4, isBlittable = true),
                ),
                layout = WinRTTypeLayout(WinRTTypeLayoutKind.Sequential, packingSize = 4, classSize = 8),
                isBlittable = true,
                abiSize = 8,
                abiAlignment = 4,
            ),
            WinRTTypeDefinition("Sample.Foundation", "Rect", WinRTTypeKind.Struct,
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
            sampleInterface("ISelectionRequest", "11111111-1111-1111-1111-111111111114").copy(
                properties = listOf(
                    WinRTPropertyDefinition("Selection", "Sample.Foundation.Range",
                        getterMethodName = "get_Selection",
                        getterMethodRowId = 10,
                        setterMethodName = "put_Selection",
                        setterMethodRowId = 11,
                    ),
                ),
            ),
            sampleInterface("ILayoutBounds", "11111111-1111-1111-1111-111111111115").copy(
                properties = listOf(
                    WinRTPropertyDefinition("TextBounds", "Sample.Foundation.Rect",
                        setterMethodName = "put_TextBounds",
                        setterMethodRowId = 12,
                    ),
                    WinRTPropertyDefinition("ControlBounds", "Sample.Foundation.Rect",
                        setterMethodName = "put_ControlBounds",
                        setterMethodRowId = 13,
                    ),
                ),
            ),
            sampleRuntimeClass("SelectionRequest"),
            sampleRuntimeClass("LayoutBounds"),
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
        assertEquals(2, Regex("WinRTModulePlatformAbiCall\\.callSite_[a-f0-9]+\\(").findAll(requestContents).count())
        requestContents.assertExcludesAll("WinRTProjectionIntrinsic.callUnit(", "setStruct(", "\"Object\"")

        val boundsContents = filesByName.getValue("LayoutBounds.kt").contents
        boundsContents.assertContainsAll("var textBounds: Rect", "var controlBounds: Rect")
        assertEquals(2, Regex("WinRTModulePlatformAbiCall\\.callSite_[a-f0-9]+\\(").findAll(boundsContents).count())
        assertEquals(3, moduleAbiContents.projectionCallSiteCount())
        assertTrue(moduleAbiContents, moduleAbiContents.contains("arg0: Rect"))
        assertTrue(rangeContents, Regex("name = \"sample.foundation.Range\"[\\s\\S]*?size = 8[\\s\\S]*?alignment = 4").containsMatchIn(rangeContents))
        assertTrue(rectContents, Regex("name = \"sample.foundation.Rect\"[\\s\\S]*?size = 16[\\s\\S]*?alignment = 4").containsMatchIn(rectContents))
        moduleAbiContents.assertExcludesAll(
            "name = \"sample.foundation.Range\"", "name = \"sample.foundation.Rect\"", "Range.Metadata.copyTo",
            "Rect.Metadata.copyTo", "WinRTProjectionIntrinsic.callUnit(",
        )
        boundsContents.assertExcludesAll("setStruct(", "\"Object\"")
    }

    @Test
    fun generator_marks_single_use_instance_descriptor_boolean_method_at_the_call_point() {
        val model = modelIn("Sample.Foundation",
            sampleInterface("IPropertySet", "11111111-1111-1111-1111-111111111111").copy(
                methods = listOf(
                    WinRTMethodDefinition("hasNamedValue", "Boolean",
                        parameters = listOf(
                            WinRTParameterDefinition("name", "String"),
                            WinRTParameterDefinition("defaultValue", "Boolean"),
                            WinRTParameterDefinition("threshold", "Float"),
                        ),
                        methodRowId = 10,
                    ),
                ),
            ),
        )

        val filesByName = KotlinProjectionGenerator(emitSupportFiles = true)
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
        val propertySetContents = filesByName.getValue("IPropertySet.kt").contents

        propertySetContents.assertContainsAll(
            "fun hasNamedValue(", "name: String", "defaultValue: Boolean", "threshold: Float",
        )
        assertEquals(1, propertySetContents.projectionCallSiteCount())
        val normalizedPropertySet = propertySetContents.normalizedSource()
        assertTrue(propertySetContents, normalizedPropertySet.contains("val __winrtCallSiteArgument2: String = name"))
        assertTrue(propertySetContents, normalizedPropertySet.contains("val __winrtCallSiteArgument3: Boolean = defaultValue"))
        assertTrue(propertySetContents, normalizedPropertySet.contains("val __winrtCallSiteArgument4: Float = threshold"))
        assertTrue(propertySetContents, normalizedPropertySet.contains("val __winrtCallSiteResult: Boolean"))
        propertySetContents.assertContainsAll(
            "String = name", "Boolean = defaultValue", "Float = threshold", "winRTProjectionCallSiteArguments",
        )
        propertySetContents.assertExcludesAll("WinRTProjectionIntrinsic.callBoolean(")
        assertFalse(filesByName.containsKey("WinRTModulePlatformAbiCall.kt"))
        assertFalse(propertySetContents.contains("ComVtableInvoker.invokeGenericArgs"))
    }

    @Test
    fun generator_marks_instance_descriptor_enum_method_at_the_call_point() {
        val model = modelIn("Sample.Foundation",
            sampleInterface("IPropertySet", "11111111-1111-1111-1111-111111111111").copy(
                methods = listOf(
                    WinRTMethodDefinition("tryGetBoolean", "Sample.Foundation.GetValueStatus",
                        parameters = listOf(
                            WinRTParameterDefinition("name", "String"),
                            WinRTParameterDefinition("value", "Boolean"),
                        ),
                        methodRowId = 10,
                    ),
                ),
            ),
            WinRTTypeDefinition("Sample.Foundation", "GetValueStatus", WinRTTypeKind.Enum,
                enumUnderlyingType = WinRTIntegralType.Int32,
                enumMembers = listOf(
                    WinRTEnumMemberDefinition("Succeeded", 0u),
                    WinRTEnumMemberDefinition("NotFound", 1u),
                ),
            ),
        )

        val filesByName = KotlinProjectionGenerator(emitSupportFiles = true)
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
        val propertySetContents = filesByName.getValue("IPropertySet.kt").contents
        val moduleAbiContents = filesByName["WinRTModulePlatformAbiCall.kt"]?.contents.orEmpty()

        propertySetContents.assertContainsAll(
            "fun tryGetBoolean(name: String, `value`: Boolean): GetValueStatus",
            "private class NativeProjection(",
        )
        assertEquals(1, propertySetContents.projectionCallSiteCount())
        assertTrue(propertySetContents, propertySetContents.contains("val __winrtCallSiteArgument2: String = name"))
        assertTrue(propertySetContents, propertySetContents.normalizedSource().contains("val __winrtCallSiteArgument3: Boolean = value"))
        assertTrue(propertySetContents, propertySetContents.normalizedSource().contains("val __winrtCallSiteResult: GetValueStatus"))
        moduleAbiContents.assertExcludesAll(
            "kind = WinRTProjectionAbiTypeKind.ENUM", "role = WinRTProjectionAbiCodecRole.FROM_ABI",
        )
        assertTrue(filesByName.getValue("GetValueStatus.kt").contents.contains("fun fromAbi"))
        propertySetContents.assertContainsAll("Boolean = value")
        propertySetContents.assertExcludesAll(
            "WinRTProjectionIntrinsic.callScalar(", "ComVtableInvoker.invokeGenericArgs",
        )
    }

    @Test
    fun generated_call_site_codecs_bridge_unsigned_enum_values_and_signed_abi_carriers() {
        val model = modelIn("Sample.Foundation",
            sampleWidgetInterface("11111111-1111-1111-1111-111111111111").copy(
                methods = listOf(
                    WinRTMethodDefinition("echoFlags", "Sample.Foundation.WidgetFlags",
                        parameters = listOf(WinRTParameterDefinition("flags", "Sample.Foundation.WidgetFlags")),
                        methodRowId = 10,
                    ),
                ),
            ),
            WinRTTypeDefinition("Sample.Foundation", "WidgetFlags", WinRTTypeKind.Enum,
                enumUnderlyingType = WinRTIntegralType.UInt32,
                enumMembers = listOf(WinRTEnumMemberDefinition("None", 0u), WinRTEnumMemberDefinition("Enabled", 1u)),
                customAttributes = listOf(WinRTCustomAttributeDefinition("System.FlagsAttribute")),
            ),
        )

        val files = KotlinProjectionGenerator(emitSupportFiles = true).generate(model)
        val moduleAbiContents = files
            .firstOrNull { it.relativePath.endsWith("WinRTModulePlatformAbiCall.kt") }
            ?.contents
            .orEmpty()

        moduleAbiContents.assertExcludesAll("WidgetFlags.Metadata.toAbi", "WidgetFlags.Metadata.fromAbi")
        val flagsContents = files
            .single { it.relativePath.endsWith("WidgetFlags.kt") }
            .contents
        flagsContents.assertContainsAll("public fun fromAbi", "public fun toAbi")
    }

    @Test
    fun generated_call_site_codec_uses_the_metadata_composed_closed_generic_interface_helper() {
        val model = modelOf(
            namespaceOf("Sample.Foundation",
                sampleInterface("IProvider", "11111111-1111-1111-1111-111111111111").copy(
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
            namespaceOf("Windows.Foundation.Collections",
                WinRTTypeDefinition("Windows.Foundation.Collections", "IObservableVector", WinRTTypeKind.Interface,
                    iid = Guid("5917EB53-50B4-4A0D-B309-65862B3F1DBC"),
                    genericParameters = listOf(WinRTGenericParameterDefinition("T0", 0)),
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

        moduleAbiContents.assertContainsAll("return $helperName.wrap(__reference)")
        moduleAbiContents.assertExcludesAll("IObservableVector.Metadata.wrap(__reference)")
    }

    @Test
    fun generator_marks_single_use_instance_descriptor_projected_object_method_at_the_call_point() {
        val model = modelIn("Sample.Foundation",
            sampleInterface("IEasingStatics", "11111111-1111-1111-1111-111111111111").copy(
                methods = listOf(
                    WinRTMethodDefinition("createBackEasingFunction", "Sample.Foundation.BackEasingFunction",
                        parameters = listOf(
                            WinRTParameterDefinition("owner", "Sample.Foundation.Compositor"),
                            WinRTParameterDefinition("mode", "Sample.Foundation.CompositionEasingFunctionMode"),
                            WinRTParameterDefinition("amplitude", "Float"),
                        ),
                        methodRowId = 10,
                    ),
                ),
            ),
            WinRTTypeDefinition("Sample.Foundation", "CompositionEasingFunctionMode", WinRTTypeKind.Enum,
                enumUnderlyingType = WinRTIntegralType.Int32,
                enumMembers = listOf(WinRTEnumMemberDefinition("In", 0u), WinRTEnumMemberDefinition("Out", 1u)),
            ),
            sampleInterface("ICompositor", "33333333-3333-3333-3333-333333333333"),
            sampleRuntimeClass("Compositor"),
            sampleInterface("IBackEasingFunction", "22222222-2222-2222-2222-222222222222"),
            sampleRuntimeClass("BackEasingFunction"),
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
        easingContents.assertContainsAll("winRTProjectionCallSiteArguments")
        easingContents.assertExcludesAll(
            "WinRTProjectionIntrinsic.callProjectedRuntimeClass",
            "WinRTModulePlatformAbiCall.", "BackEasingFunction.Metadata::wrap",
        )
        assertFalse(filesByName.containsKey("WinRTModulePlatformAbiCall.kt"))
        easingContents.assertContainsAll("CompositionEasingFunctionMode.Metadata.toAbi(mode)", "Float = amplitude")
        easingContents.assertExcludesAll("owner as IWinRTObject", "ComVtableInvoker.invokeGenericArgs")
    }

    @Test
    fun generator_routes_static_properties_through_projection_intrinsics_when_support_files_are_enabled() {
        val model = modelIn("Sample.Foundation",
            sampleWidgetInterface(iid = "11111111-1111-1111-1111-111111111111"),
            sampleInterface("IWidgetStatics", "22222222-2222-2222-2222-222222222222").copy(
                properties = listOf(
                    WinRTPropertyDefinition("Count", "Int",
                        getterMethodName = "get_Count",
                        setterMethodName = "put_Count",
                        getterMethodRowId = 11,
                        setterMethodRowId = 12,
                    ),
                    WinRTPropertyDefinition("StaticToken", "Sample.Foundation.DependencyProperty",
                        getterMethodName = "get_StaticToken",
                        getterMethodRowId = 13,
                    ),
                ),
            ),
            sampleWidget(activation = WinRTActivationShape(staticInterfaceNames = listOf("Sample.Foundation.IWidgetStatics"))),
            sampleInterface("IDependencyProperty", "33333333-3333-3333-3333-333333333333"),
            sampleRuntimeClass("DependencyProperty"),
        )

        val filesByName = KotlinProjectionGenerator(emitSupportFiles = true)
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
        val widgetContents = filesByName.getValue("Widget.kt").contents
        val moduleAbiContents = filesByName.getValue("WinRTModulePlatformAbiCall.kt").contents

        widgetContents.assertContainsAll(
            "var count: Int", "WinRTProjectionIntrinsic.getInt32(", "WinRTProjectionIntrinsic.setInt32(",
            "WinRTModulePlatformAbiCall.callSite_",
        )
        assertEquals(1, moduleAbiContents.projectionCallSiteCount())
        assertTrue(moduleAbiContents, moduleAbiContents.normalizedSource().contains("): DependencyProperty?"))
        moduleAbiContents.assertExcludesAll(
            "kind = WinRTProjectionAbiTypeKind.COM_REFERENCE",
            "role = WinRTProjectionAbiCodecRole.FROM_ABI", "DependencyProperty.Metadata.wrap(",
        )
        assertFalse(widgetContents, widgetContents.contains("DependencyProperty.Metadata::wrap"))
        assertFalse(moduleAbiContents.contains("WinRTProjectionIntrinsic.getNullableProjectedRuntimeClass("))
        widgetContents.assertExcludesAll(
            "WinRTStaticProjectionInterop.callInt32(", "WinRTStaticProjectionInterop.callUnit(",
            "WinRTStaticProjectionInterop.getProjectedRuntimeClass(",
        )
    }

    @Test
    fun generator_marks_static_string_projected_object_method_at_the_call_point() {
        val model = modelIn("Sample.Foundation",
            sampleWidgetInterface(iid = "11111111-1111-1111-1111-111111111111"),
            sampleInterface("IWidgetStatics", "22222222-2222-2222-2222-222222222222").copy(
                methods = listOf(
                    WinRTMethodDefinition("parse", "Sample.Foundation.Widget",
                        parameters = listOf(WinRTParameterDefinition("value", "String")),
                        methodRowId = 10,
                    ),
                ),
            ),
            sampleWidget(activation = WinRTActivationShape(staticInterfaceNames = listOf("Sample.Foundation.IWidgetStatics"))),
        )

        val filesByName = KotlinProjectionGenerator(emitSupportFiles = true)
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
        val widgetContents = filesByName.getValue("Widget.kt").contents
        val moduleAbiContents = filesByName.getValue("WinRTModulePlatformAbiCall.kt").contents

        widgetContents.assertContainsAll("fun parse(`value`: String): Widget", "WinRTModulePlatformAbiCall.callSite_")
        assertEquals(1, moduleAbiContents.projectionCallSiteCount())
        assertTrue(moduleAbiContents, moduleAbiContents.normalizedSource().contains("arg0: String"))
        moduleAbiContents.assertContainsAll("): Widget")
        moduleAbiContents.assertExcludesAll("role = WinRTProjectionAbiCodecRole.FROM_ABI", "Widget.Metadata.wrap(")
        widgetContents.assertExcludesAll(
            "WinRTProjectionIntrinsic.staticCallProjectedRuntimeClassWithString(",
            "HString.createReference(`value`)", "STATIC_PARSE_SLOT, arg0",
        )
        assertFalse(moduleAbiContents.contains("WinRTProjectionIntrinsic.callProjectedRuntimeClass("))
    }

    @Test
    fun generator_marks_static_descriptor_projected_object_methods_at_the_call_points() {
        val model = modelIn("Sample.Foundation",
            sampleWidgetInterface(iid = "11111111-1111-1111-1111-111111111111"),
            sampleInterface("IWidgetStatics", "22222222-2222-2222-2222-222222222222").copy(
                methods = listOf(
                    WinRTMethodDefinition("copy", "Sample.Foundation.Widget",
                        parameters = listOf(WinRTParameterDefinition("source", "Sample.Foundation.Widget")),
                        methodRowId = 10,
                    ),
                    WinRTMethodDefinition("fromPointerId", "Sample.Foundation.Widget",
                        parameters = listOf(WinRTParameterDefinition("pointerId", "UInt")),
                        methodRowId = 11,
                    ),
                    WinRTMethodDefinition("fromNameAndSource", "Sample.Foundation.Widget",
                        parameters = listOf(
                            WinRTParameterDefinition("name", "String"),
                            WinRTParameterDefinition("source", "Sample.Foundation.Widget"),
                        ),
                        methodRowId = 12,
                    ),
                ),
            ),
            sampleWidget(activation = WinRTActivationShape(staticInterfaceNames = listOf("Sample.Foundation.IWidgetStatics"))),
        )

        val filesByName = KotlinProjectionGenerator(emitSupportFiles = true)
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
        val widgetContents = filesByName.getValue("Widget.kt").contents
        val moduleAbiContents = filesByName.getValue("WinRTModulePlatformAbiCall.kt").contents

        widgetContents.assertContainsAll(
            "fun copy(source: Widget?): Widget", "fun fromPointerId(pointerId: UInt): Widget",
            "fun fromNameAndSource(name: String, source: Widget?): Widget",
        )
        assertEquals(3, Regex("WinRTModulePlatformAbiCall\\.callSite_[a-f0-9]+\\(").findAll(widgetContents).count())
        assertEquals(3, moduleAbiContents.projectionCallSiteCount())
        assertEquals(3, Regex("internal fun callSite_[a-f0-9]+\\([\\s\\S]*?\\): Widget").findAll(moduleAbiContents).count())
        moduleAbiContents.assertContainsAll("arg0: UInt", "abiType = \"kotlin.UInt\"")
        assertTrue(moduleAbiContents, moduleAbiContents.normalizedSource().contains("arg0: String, arg1: Widget"))
        moduleAbiContents.assertExcludesAll(
            "role = WinRTProjectionAbiCodecRole.TO_ABI", "role = WinRTProjectionAbiCodecRole.FROM_ABI",
            "Widget.Metadata.wrap(",
        )
        assertFalse(
            moduleAbiContents,
            moduleAbiContents.contains("((__value as IWinRTObject).nativeObject.pointer).asRawAddress()"),
        )
        widgetContents.assertExcludesAll(
            "source as IWinRTObject",
            "WinRTProjectionIntrinsic.callProjectedRuntimeClass(",
        )
        assertFalse(moduleAbiContents.contains("WinRTProjectionIntrinsic.callProjectedRuntimeClass("))
        assertFalse(widgetContents.contains("WinRTStaticProjectionInterop.callProjectedRuntimeClass("))
    }

    @Test
    fun generator_lowers_required_projected_types_from_model() {
        val model = modelIn("Sample.Foundation",
            sampleInterface("IAsset", "11111111-1111-1111-1111-111111111111"),
            sampleInterface("IWidgetAsset", "22222222-2222-2222-2222-222222222222"),
            sampleRuntimeClass("WidgetAsset"),
            sampleInterface("IWidgetBase", "33333333-3333-3333-3333-333333333333").copy(
                methods = listOf(
                    WinRTMethodDefinition("Resolve", "WidgetAsset",
                        parameters = listOf(WinRTParameterDefinition("asset", "IAsset")),
                        methodRowId = 10,
                    ),
                ),
                properties = listOf(
                    WinRTPropertyDefinition("Current", "WidgetAsset",
                        getterMethodName = "get_Current",
                        setterMethodName = "put_Current",
                        getterMethodRowId = 11,
                        setterMethodRowId = 12,
                    ),
                ),
            ),
            sampleWidgetInterface("44444444-4444-4444-4444-444444444444").copy(
                implementedInterfaces = listOf(WinRTInterfaceImplementationDefinition("IWidgetBase")),
            ),
            WinRTTypeDefinition("Sample.Foundation", "Widget", WinRTTypeKind.RuntimeClass,
                defaultInterfaceName = "Sample.Foundation.IWidget",
                implementedInterfaces = listOf(
                    WinRTInterfaceImplementationDefinition("IWidget", isDefault = true),
                    WinRTInterfaceImplementationDefinition("IWidgetBase"),
                ),
            ),
        )

        val filesByName = KotlinProjectionGenerator(emitSupportFiles = true)
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
        val widgetContents = filesByName.getValue("Widget.kt").contents
        val moduleAbiContents = filesByName.getValue("WinRTModulePlatformAbiCall.kt").contents

        widgetContents.assertContainsAll(
            "override fun resolve(asset: IAsset): WidgetAsset",
            "override var current: WidgetAsset",
        )
        assertEquals(3, Regex("WinRTModulePlatformAbiCall\\.callSite_[a-f0-9]+\\(").findAll(widgetContents).count())
        assertEquals(3, moduleAbiContents.projectionCallSiteCount())
        moduleAbiContents.assertContainsAll("): Unit", "): WidgetAsset")
        moduleAbiContents.assertExcludesAll(
            "kind = WinRTProjectionAbiTypeKind.COM_REFERENCE",
            "role = WinRTProjectionAbiCodecRole.TO_ABI", "role = WinRTProjectionAbiCodecRole.FROM_ABI",
            "WidgetAsset.Metadata.wrap(", "winRTProjectionMarshaler(",
        )
        widgetContents.assertExcludesAll(
            "ComVtableInvoker.invokeGenericArgs", "ComVtableInvoker.invokeArgs",
            "WinRTProjectionIntrinsic.callProjectedRuntimeClass(",
            "WinRTProjectionIntrinsic.callUnit(",
        )
        moduleAbiContents.assertExcludesAll(
            "WinRTProjectionIntrinsic.callProjectedRuntimeClass(",
            "WinRTProjectionIntrinsic.callUnit(",
        )
    }

    @Test
    fun generator_marks_activation_factory_create_at_the_call_point() {
        val model = modelIn("Sample.Foundation",
            WinRTTypeDefinition("Sample.Foundation", "Color", WinRTTypeKind.Struct,
                fields = listOf(
                    WinRTFieldDefinition("A", "Byte"),
                    WinRTFieldDefinition("R", "Byte"),
                    WinRTFieldDefinition("G", "Byte"),
                    WinRTFieldDefinition("B", "Byte"),
                ),
                abiSize = 4,
                abiAlignment = 1,
            ),
            WinRTTypeDefinition("Sample.Foundation", "WidgetKind", WinRTTypeKind.Enum,
                enumUnderlyingType = WinRTIntegralType.Int32,
                enumMembers = listOf(
                    WinRTEnumMemberDefinition("Default", 0u),
                    WinRTEnumMemberDefinition("Advanced", 1u),
                ),
            ),
            sampleWidgetInterface(iid = "11111111-1111-1111-1111-111111111111"),
            sampleInterface("IWidgetFactory", "22222222-2222-2222-2222-222222222222").copy(
                methods = listOf(
                    WinRTMethodDefinition("CreateWithId", "Sample.Foundation.Widget",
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
            WinRTTypeDefinition("Sample.Foundation", "Widget", WinRTTypeKind.RuntimeClass,
                defaultInterfaceName = "Sample.Foundation.IWidget",
                implementedInterfaces = listOf(
                    WinRTInterfaceImplementationDefinition("Sample.Foundation.IWidget", isDefault = true),
                ),
                activation = WinRTActivationShape(
                    isActivatable = true,
                    activatableFactoryInterfaceName = "Sample.Foundation.IWidgetFactory",
                ),
            ),
        )

        val filesByName = KotlinProjectionGenerator(emitSupportFiles = true)
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
        val widgetContents = filesByName.getValue("Widget.kt").contents
        val colorContents = filesByName.getValue("Color.kt").contents

        assertTrue(widgetContents.contains("internal fun __winrtFactory_createWithId("))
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
        normalizedWidget.assertCallSiteResult("IInspectableReference")
        assertTrue(widgetContents.contains("ComObjectReference = _factoryInterface"))
        colorContents.assertContainsAll("kind = WinRTProjectionAbiTypeKind.STRUCT", "size = 4", "alignment = 1")
        assertFalse(filesByName.containsKey("WinRTModulePlatformAbiCall.kt"))
        assertFalse(widgetContents.contains("it.asInspectable()"))
        assertTrue(
            widgetContents,
            widgetContents.contains("return __winrtCallSiteResult"),
        )
        widgetContents.assertContainsAll("WidgetKind.Metadata.toAbi(kind)", "Color = color")
        widgetContents.assertExcludesAll(
            "WinRTProjectionIntrinsic.callProjectedInterface(",
            "PlatformAbi.allocateBytes",
            "ComVtableInvoker.invokeGenericArgs(instance = acquire().pointer",
        )
    }

    @Test
    fun generator_routes_static_array_returns_through_projection_intrinsic() {
        val model = modelIn("Sample.Foundation",
            sampleWidgetInterface(iid = "11111111-1111-1111-1111-111111111111"),
            sampleInterface("IWidgetStatics", "22222222-2222-2222-2222-222222222222").copy(
                methods = listOf(
                    WinRTMethodDefinition("findAll", "Array<Sample.Foundation.Widget>", methodRowId = 10),
                    WinRTMethodDefinition("findAllForOwner", "Array<Sample.Foundation.Widget>",
                        parameters = listOf(WinRTParameterDefinition("owner", "Sample.Foundation.Widget")),
                        methodRowId = 11,
                    ),
                ),
            ),
            sampleWidget(activation = WinRTActivationShape(staticInterfaceNames = listOf("Sample.Foundation.IWidgetStatics"))),
        )

        val filesByName = KotlinProjectionGenerator(emitSupportFiles = true)
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
        val widgetContents = filesByName.getValue("Widget.kt").contents
        val generatedContents = filesByName.combinedContents()

        widgetContents.assertContainsAll(
            "fun findAll(): Array<Widget?>",
            "fun findAllForOwner(owner: Widget?): Array<Widget?>",
        )
        assertEquals(2, generatedContents.projectionCallSiteCount())
                assertTrue(generatedContents, Regex("(val __winrtCallSiteResult|internal(?: inline)? fun callSite_[a-f0-9]+\\([\\s\\S]*?\\))\\s*:\\s*Array<Widget\\?>").findAll(generatedContents).count() >= 2)
        generatedContents.assertContainsAll(
            "kind = WinRTProjectionAbiTypeKind.ARRAY", "role = WinRTProjectionAbiCodecRole.FROM_ABI",
            "role = WinRTProjectionAbiCodecRole.DISPOSE_ABI",
        )
        generatedContents.assertExcludesAll("kind = WinRTProjectionAbiTypeKind.COM_REFERENCE")
        val arrayCode = generatedContents.normalizedSource()
        arrayCode.assertContainsAll(
            "consumesOwnedAbi = true",
            "PlatformAbi.writePointer(__resultDataOut, RawAddress.Null)",
            "Widget.Metadata.wrap(IInspectableReference(__abi.asRawComPtr(),",
            "Widget.Metadata.TYPE_HANDLE.interfaceId",
            "disposeComAbi(PlatformAbi.readPointerAt(__arrayData, __index))",
        )
        assertFalse(generatedContents.contains("WinRTProjectionIntrinsic.staticGetArray"))
    }

    @Test
    fun generator_binds_projected_runtime_class_parameters_without_module_marshaler() {
        val model = modelIn("Sample.Foundation",
            sampleInterface("IWidgetValue", "22222222-2222-2222-2222-222222222222"),
            WinRTTypeDefinition("Sample.Foundation", "WidgetValue", WinRTTypeKind.RuntimeClass,
                defaultInterfaceName = "Sample.Foundation.IWidgetValue",
                implementedInterfaces = listOf(
                    io.github.composefluent.winrt.metadata.WinRTInterfaceImplementationDefinition("Sample.Foundation.IWidgetValue", isDefault = true),
                ),
            ),
            sampleWidgetInterface("11111111-1111-1111-1111-111111111111").copy(
                methods = listOf(
                    WinRTMethodDefinition("setValue", "Unit",
                        parameters = listOf(WinRTParameterDefinition("value", "Sample.Foundation.WidgetValue")),
                        methodRowId = 10,
                    ),
                    WinRTMethodDefinition("setNamedValue", "Unit",
                        parameters = listOf(
                            WinRTParameterDefinition("name", "String"),
                            WinRTParameterDefinition("value", "Sample.Foundation.WidgetValue"),
                        ),
                        methodRowId = 11,
                    ),
                ),
            ),
            WinRTTypeDefinition("Sample.Foundation", "Widget", WinRTTypeKind.RuntimeClass,
                defaultInterfaceName = "Sample.Foundation.IWidget",
                implementedInterfaces = listOf(
                    io.github.composefluent.winrt.metadata.WinRTInterfaceImplementationDefinition("Sample.Foundation.IWidget", isDefault = true),
                ),
                methods = listOf(
                    WinRTMethodDefinition("setValue", "Unit",
                        parameters = listOf(WinRTParameterDefinition("value", "Sample.Foundation.WidgetValue")),
                    ),
                    WinRTMethodDefinition("setNamedValue", "Unit",
                        parameters = listOf(
                            WinRTParameterDefinition("name", "String"),
                            WinRTParameterDefinition("value", "Sample.Foundation.WidgetValue"),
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

        widgetContents.assertContainsAll(
            "IWidget",
            "WinRTObjectBase<IInspectableReference>(_inner,",
            "fun setValue(`value`: WidgetValue?)",
            "fun setNamedValue(name: String, `value`: WidgetValue?)",
        )
        widgetContents.assertExcludesAll(
            "override val nativeObject",
            "((value as IWinRTObject).nativeObject.pointer).asRawAddress()",
        )
        assertEquals(2, widgetInterfaceContents.projectionCallSiteCount())
        assertTrue(widgetInterfaceContents, widgetInterfaceContents.contains("val __winrtCallSiteArgument2: WidgetValue"))
        assertFalse(generated.containsKey("WinRTModulePlatformAbiCall.kt"))
        assertFalse(widgetInterfaceContents, widgetInterfaceContents.contains("((value as IWinRTObject).nativeObject.pointer).asRawAddress()"))
    }
}

private fun emptyExclusiveFactoryModel() = modelIn("Sample.Foundation",
    sampleInterface("IWidgetFactory", "11111111-2222-3333-4444-555555555556").copy(
        isExclusiveTo = true,
    ),
)
