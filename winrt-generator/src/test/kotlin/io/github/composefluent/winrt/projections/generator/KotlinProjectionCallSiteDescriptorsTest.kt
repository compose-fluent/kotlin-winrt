package io.github.composefluent.winrt.projections.generator

import com.squareup.kotlinpoet.ClassName
import com.squareup.kotlinpoet.CodeBlock
import com.squareup.kotlinpoet.INT
import io.github.composefluent.winrt.compiler.callsites.WinRTProjectionCallSiteAbiCodecRole
import io.github.composefluent.winrt.compiler.callsites.WinRTProjectionCallSiteAbiTypeKind
import io.github.composefluent.winrt.compiler.callsites.WinRTProjectionCallSiteHResultPolicy
import io.github.composefluent.winrt.compiler.callsites.WinRTProjectionCallSiteResultKind
import io.github.composefluent.winrt.metadata.WinRTMetadataParameterCategory
import io.github.composefluent.winrt.runtime.Guid
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class KotlinProjectionCallSiteDescriptorsTest {
    @Test
    fun runtime_class_signature_uses_metadata_iid_without_initializing_projection_companion() {
        // CsWinRT GuidGenerator.GetSignature derives runtime-class signatures from the
        // metadata type/default-interface shape; generated signatures must not initialize
        // a second projection companion while the module projection registrar is running.
        val binding = KotlinProjectionAbiTypeBinding(
            kind = KotlinProjectionAbiValueKind.ProjectedRuntimeClass,
            typeName = "Microsoft.UI.Xaml.UIElement",
            resolvedTypeName = "Microsoft.UI.Xaml.UIElement",
            interfaceId = Guid("C3C01020-320C-5CF6-9D24-D396BBFA4D8B"),
        )

        val signature = KotlinProjectionRenderer().abiTypeSignature(binding).toString()

        assertTrue(signature, signature.contains("runtimeClass(\"Microsoft.UI.Xaml.UIElement\""))
        assertTrue(signature, signature.contains("Guid(\"C3C01020-320C-5CF6-9D24-D396BBFA4D8B\")"))
        assertFalse(signature, signature.contains("Metadata.DEFAULT_INTERFACE_IID"))
    }

    @Test
    fun receive_array_parameters_preserve_other_outputs_and_the_declared_return() {
        // CsWinRT code_writers.h write_projection_parameter_type emits out T[].
        // Only Kotlin's established sole trailing array on a void method is lifted.
        val renderer = KotlinProjectionRenderer()
        val integer = KotlinProjectionAbiTypeBinding(KotlinProjectionAbiValueKind.Int32, "Int")
        val unit = KotlinProjectionAbiTypeBinding(KotlinProjectionAbiValueKind.Unit, "Unit")
        val array = KotlinProjectionAbiTypeBinding(KotlinProjectionAbiValueKind.Array, "Array<Int>", typeArguments = listOf(integer))
        fun output(name: String) = KotlinProjectionAbiParameterBinding(name, array, category = WinRTMetadataParameterCategory.ReceiveArray)
        fun plan(result: KotlinProjectionAbiTypeBinding, parameters: List<KotlinProjectionAbiParameterBinding>) =
            renderer.composeTypedProjectionCallSite(renderer.requireAbiCallPlan("sample.Read", result, parameters)).plan
        val withReturn = plan(integer, listOf(output("values")))
        assertEquals(listOf(WinRTProjectionCallSiteSlotDirection.OUT, WinRTProjectionCallSiteSlotDirection.RETURN), withReturn.descriptor.slots.map { it.direction })
        assertEquals(2, withReturn.descriptor.slots.first().abiCarriers.size)
        assertEquals(4, withReturn.platformShape.arguments.size) // this, length*, data**, result*
        assertTrue(withReturn.parameters.single().type.toString().contains("WinRTOut<kotlin.Array<kotlin.Int>>"))
        val twoArrays = plan(unit, listOf(output("first"), output("second")))
        assertEquals(2, twoArrays.parameters.size)
        assertEquals(5, twoArrays.platformShape.arguments.size)
        assertNull(twoArrays.descriptor.returnSlot)
        val nonTrailing = plan(unit, listOf(output("values"), KotlinProjectionAbiParameterBinding("limit", integer)))
        assertEquals(2, nonTrailing.parameters.size)
        assertNull(nonTrailing.descriptor.returnSlot)
        val lifted = plan(unit, listOf(output("values")))
        assertTrue(lifted.parameters.isEmpty())
        assertEquals(WinRTProjectionCallSiteSlotDirection.RECEIVE_ARRAY, lifted.descriptor.returnSlot?.direction)
    }

    @Test
    fun runtime_class_inputs_preserve_the_declared_default_interface_contract() {
        // cswinrt/code_writers.h write_marshaler emits the declared class's default IID.
        // Grid.SetRow takes FrameworkElement even when the supplied value is NavigationView.
        val renderer = KotlinProjectionRenderer()
        fun plan(name: String) = renderer.composeTypedProjectionCallSite(
            renderer.requireAbiCallPlan(
                bindingName = "sample.accept",
                returnBinding = KotlinProjectionAbiTypeBinding(KotlinProjectionAbiValueKind.Unit, "Unit"),
                parameterBindings = listOf(KotlinProjectionAbiParameterBinding("value",
                    KotlinProjectionAbiTypeBinding(KotlinProjectionAbiValueKind.ProjectedRuntimeClass, name))),
            ),
        ).plan
        val base = plan("Microsoft.UI.Xaml.FrameworkElement")
        val derived = plan("Microsoft.UI.Xaml.Controls.NavigationView")
        assertEquals(base.platformShape, derived.platformShape)
        assertNotEquals(base.functionName, derived.functionName)
        assertEquals("microsoft.ui.xaml.FrameworkElement", base.descriptor.slots.single().recipe.projectedKotlinTypeName)
        assertEquals("microsoft.ui.xaml.controls.NavigationView", derived.descriptor.slots.single().recipe.projectedKotlinTypeName)
    }

    @Test
    fun sharded_guid_literals_share_the_owner_but_derived_guids_stay_deferred() {
        val support = KotlinModulePlatformAbiCallSupport(ClassName("sample", "MetadataAbi"), abiSupportShardCount = 4)
        val iid = Guid("11111111-2222-3333-4444-555555555555")
        val literal = support.registerClosedIid("sample", iid)
        val derived = support.registerMetadataExpression("alias", GUID_CLASS_NAME, literal)
        support.retainMetadataReference(derived)
        val text = support.renderFiles(KotlinProjectionGenerationLayout.SingleSourceSet)
            .joinToString("\n") { it.contents }.replace(Regex("\\s+"), " ")
        assertEquals(2, Regex("public val metadata_[a-f0-9]+").findAll(text).map { it.value }.distinct().count())
        assertTrue(text, text.contains(": Guid = Guid(\"$iid\")"))
        assertEquals(1, Regex("private object MetadataLayer_").findAll(text).count())
        assertTrue(text, text.contains("get() = MetadataLayer_"))
    }

    @Test
    fun cross_shard_dependencies_use_strictly_ordered_shared_layers() {
        val a = ClassName("sample", "MetadataAbi")
        val b = ClassName("sample", "MetadataAbi_Abi_01")
        val support = KotlinModulePlatformAbiCallSupport(a, abiSupportShardCount = 4)
        val leaf = support.registerMetadataExpression("leaf", INT, CodeBlock.of("1"), owner = a)
        val local = support.registerMetadataExpression("local", INT, leaf, owner = a)
        val first = support.registerMetadataExpression("first", INT, local, owner = b)
        val second = support.registerMetadataExpression("second", INT, first, owner = a)
        repeat(32) { index ->
            val expression = support.registerMetadataExpression("parent$index", INT,
                CodeBlock.of("%L + 1", second), owner = b)
            support.retainMetadataReference(expression)
        }
        val files = support.renderFiles(KotlinProjectionGenerationLayout.SingleSourceSet)
        val text = files.joinToString("\n") { it.contents }
        assertEquals(36, Regex("public val metadata_[a-f0-9]+").findAll(text).map { it.value }.distinct().count())
        assertEquals(3, Regex("private object MetadataLayer_").findAll(text).count())
        assertEquals(32, Regex("MetadataLayer_2\\.metadata_").findAll(text).count())
        assertTrue(text.contains("MetadataLayer_1.${second.toString().substringAfterLast('.')}"))
        assertTrue(text.contains("MetadataLayer_0.${first.toString().substringAfterLast('.')}"))
        val structured = support.renderFiles(KotlinProjectionGenerationLayout.SingleSourceSet, renderContents = false)
        assertEquals(files.map { it.contents }, structured.map { it.withContents().contents })
        val reference = structured.joinToString("\n") { requireNotNull(it.kotlinPoetFile).referenceDeclarations().toString() }
        assertEquals(36, Regex("public val metadata_[a-f0-9]+").findAll(reference).map { it.value }.distinct().count())
        assertTrue(reference.contains("WinRT reference projection"))
        assertFalse(reference.contains(" + 1"))
    }

    @Test
    fun scalar_result_pointee_types_share_only_the_physical_output_pointer_shape() {
        val renderer = KotlinProjectionRenderer()
        fun plan(kind: KotlinProjectionAbiValueKind, name: String) = renderer.composeTypedProjectionCallSite(
            renderer.requireAbiCallPlan(
                bindingName = "sample.read$name",
                returnBinding = KotlinProjectionAbiTypeBinding(kind, name),
                parameterBindings = emptyList(),
            ),
        ).plan
        val integer = plan(KotlinProjectionAbiValueKind.Int32, "Int")
        val floating = plan(KotlinProjectionAbiValueKind.Float, "Float")
        assertEquals(integer.platformShape, floating.platformShape)
        assertNotEquals(integer.functionName, floating.functionName)
        val arguments = listOf(CodeBlock.of("instance"), CodeBlock.of("slot"))
        val support = KotlinModulePlatformAbiCallSupport(ClassName("sample", "ScalarAbi"))
        assertTrue(support.inlineInvocation(integer, arguments).toString().contains(": kotlin.Int ="))
        assertTrue(support.inlineInvocation(floating, arguments).toString().contains(": kotlin.Float ="))
    }

    @Test
    fun platform_shape_is_shared_when_only_public_projection_identity_differs() {
        val first = modulePlan("sample.FirstResult")
        val second = modulePlan("sample.SecondResult")
        assertNotEquals(first.functionName, second.functionName)
        assertEquals(first.platformShape, second.platformShape)
        assertTrue(first.platformShape.canonicalDescriptor.contains("ADDRESS:1"))

        val support = KotlinModulePlatformAbiCallSupport(
            className = ClassName("sample", "ModulePlatformAbi"),
            abiSupportShardCount = 4,
        )
        listOf(first, second).forEach { plan ->
            support.typedInvocation(
                "instance", CodeBlock.of("slot"),
                KotlinTypedProjectionCallSiteInvocation(plan, listOf(CodeBlock.of("value"))),
            )
        }

        assertEquals(setOf(first.platformShape), support.observedPlatformCallShapes())
        val files = support.renderFiles(KotlinProjectionGenerationLayout.SingleSourceSet)
        assertEquals(setOf(support.callSiteOwnerFqName(first), support.callSiteOwnerFqName(second)).size, files.size)
        // Typed wrappers have independent placement even when their physical ABI is identical.
        val plans = (0 until 64).map { modulePlan("sample.Result$it") }
        assertEquals(1, plans.map { support.platformShapeOwnerFqName(it.platformShape) }.toSet().size)
        assertTrue(plans.map(support::callSiteOwnerFqName).toSet().size > 1)
    }

    @Test
    fun platform_shape_retains_hstring_transport_and_ordered_carriers() {
        val renderer = KotlinProjectionRenderer()
        val stringPlan = renderer.composeTypedProjectionCallSite(
            renderer.requireAbiCallPlan(
                bindingName = "sample.consumeString",
                returnBinding = KotlinProjectionAbiTypeBinding(KotlinProjectionAbiValueKind.Unit, "Unit"),
                parameterBindings = listOf(
                    KotlinProjectionAbiParameterBinding(
                        name = "value",
                        typeBinding = KotlinProjectionAbiTypeBinding(KotlinProjectionAbiValueKind.String, "String"),
                    ),
                ),
            ),
        ).plan
        val addressPlan = renderer.composeTypedProjectionCallSite(
            renderer.requireAbiCallPlan(
                bindingName = "sample.consumeAddress",
                returnBinding = KotlinProjectionAbiTypeBinding(KotlinProjectionAbiValueKind.Unit, "Unit"),
                parameterBindings = listOf(
                    KotlinProjectionAbiParameterBinding(
                        name = "value",
                        typeBinding = KotlinProjectionAbiTypeBinding(
                            KotlinProjectionAbiValueKind.RawAddress,
                            "io.github.composefluent.winrt.runtime.RawAddress",
                        ),
                    ),
                ),
            ),
        ).plan

        assertEquals(
            listOf(
                KotlinProjectionPlatformCallArgument.INSTANCE,
                KotlinProjectionPlatformCallArgument.hstring(),
            ),
            stringPlan.platformShape.arguments,
        )
        assertEquals(
            listOf(
                KotlinProjectionPlatformCallArgument.INSTANCE,
                KotlinProjectionPlatformCallArgument.pointer(),
            ),
            addressPlan.platformShape.arguments,
        )
        assertNotEquals(stringPlan.platformShape, addressPlan.platformShape)
    }

    @Test
    fun module_metadata_emits_only_reachable_values_in_dependency_order() {
        // CsWinRT main.cpp emits ABI support beside the projected declarations. Kotlin's
        // shared initializer support additionally needs dependency-before-user ordering.
        val support = KotlinModulePlatformAbiCallSupport(ClassName("sample", "ModulePlatformAbi"))
        val leaf = support.registerMetadataExpression("leaf", INT, CodeBlock.of("1"))
        val parent = support.registerMetadataExpression("parent", INT, CodeBlock.of("%L + 1", leaf))
        val unused = support.registerMetadataExpression("unused", INT, CodeBlock.of("3"))
        support.registerCodec(
            operation = "test", abiTypeName = "sample.Value", signature = "test",
            parameters = emptyList(), returnType = INT, body = CodeBlock.of("return %L\n", parent),
        )
        val text = support.renderFiles(KotlinProjectionGenerationLayout.SingleSourceSet).single().contents
        fun name(reference: CodeBlock) = reference.toString().substringAfterLast('.')
        assertTrue(text.indexOf("val ${name(leaf)}") >= 0)
        assertTrue(text.indexOf("val ${name(leaf)}") < text.indexOf("val ${name(parent)}"))
        assertFalse(text.contains(name(unused)))
    }

    @Test
    fun caller_owned_composable_outputs_are_derived_by_lowering_not_generator_slots() {
        val support = KotlinModulePlatformAbiCallSupport(ClassName("sample", "ModulePlatformAbi"))
        val renderer = KotlinProjectionRenderer(modulePlatformAbiCalls = support)
        val invocation = renderer.composeTypedProjectionCallSite(
            callPlan = renderer.requireAbiCallPlan(
                bindingName = "sample.Factory.CreateInstance",
                returnBinding = KotlinProjectionAbiTypeBinding(KotlinProjectionAbiValueKind.Unit, "Unit"),
                parameterBindings = listOf(
                    KotlinProjectionAbiParameterBinding(
                        "__baseInterface",
                        KotlinProjectionAbiTypeBinding(
                            KotlinProjectionAbiValueKind.RawAddress,
                            "io.github.composefluent.winrt.runtime.RawAddress",
                        ),
                    ),
                ),
            ),
            callSiteSupport = support,
            callerOwnedResultType = ClassName("sample", "ComposableResult"),
        )

        assertEquals(1, invocation.plan.parameters.size)
        assertEquals(1, invocation.arguments.size)
        assertEquals(listOf(WinRTProjectionCallSiteSlotDirection.IN), invocation.plan.descriptor.slots.map { it.direction })
        assertEquals(1, invocation.plan.descriptor.functionParameterCount)
        assertEquals(ClassName("sample", "ComposableResult"), invocation.plan.returnType)
        assertEquals(WinRTProjectionCallSiteResultKind.CALLER_OWNED, invocation.plan.resultKind)
        assertEquals(WinRTProjectionCallSiteResultKind.CALLER_OWNED, invocation.plan.metadata.resultKind)
    }

    @Test
    fun runtime_catalog_preserves_structured_call_sites() {
        val expectedNames = setOf(
            "getString",
            "getBoolean",
            "getNoExceptionBoolean",
            "getInt32",
            "getUInt32",
            "getInt64",
            "getUInt64",
            "getFloat",
            "getDouble",
            "setString",
            "setInt32",
            "setUInt32",
            "setInt64",
            "setUInt64",
            "setBoolean",
            "setFloat",
            "setDouble",
            "invokeVoid",
        )
        val declarations = KotlinRuntimeOwnedProjectionCallSites.catalog.declarations

        assertEquals(expectedNames, declarations.map { it.functionName }.toSet())
        assertEquals(expectedNames.size, declarations.size)
        declarations.forEach { declaration -> assertEquals(declaration.metadata, declaration.key.metadata) }
    }

    @Test
    fun runtime_owned_selection_is_an_exact_complete_plan_match() {
        val declaration = KotlinRuntimeOwnedProjectionCallSites.catalog.declarations.single { it.functionName == "getInt32" }
        val renderer = KotlinProjectionRenderer()
        val matching = renderer.composeTypedProjectionCallSite(
            callPlan = renderer.requireAbiCallPlan(
                bindingName = "sample.RuntimeOwned.getInt32",
                returnBinding = KotlinProjectionAbiTypeBinding(KotlinProjectionAbiValueKind.Int32, "Int32"),
                parameterBindings = emptyList(),
            ),
        ).plan
        val different = matching.copy(
            descriptor = matching.descriptor.copy(
                hResultPolicy = WinRTProjectionCallSiteHResultPolicy.IGNORE,
            ),
        )

        assertEquals(declaration, KotlinRuntimeOwnedProjectionCallSites.declarationFor(matching))
        assertEquals(null, KotlinRuntimeOwnedProjectionCallSites.declarationFor(different))
    }

    @Test
    fun runtime_owned_string_selection_uses_the_jvm_mapped_string_descriptor() {
        val renderer = KotlinProjectionRenderer()
        val string = KotlinProjectionAbiTypeBinding(KotlinProjectionAbiValueKind.String, "String")
        val unit = KotlinProjectionAbiTypeBinding(KotlinProjectionAbiValueKind.Unit, "Unit")
        val getter = renderer.composeTypedProjectionCallSite(
            renderer.requireAbiCallPlan("sample.get", string, emptyList()),
        ).plan
        val setter = renderer.composeTypedProjectionCallSite(
            renderer.requireAbiCallPlan(
                "sample.set",
                unit,
                listOf(KotlinProjectionAbiParameterBinding("value", string)),
            ),
        ).plan

        assertEquals("getString", KotlinRuntimeOwnedProjectionCallSites.declarationFor(getter)?.functionName)
        assertEquals("setString", KotlinRuntimeOwnedProjectionCallSites.declarationFor(setter)?.functionName)
    }

    @Test
    fun runtime_owned_unsigned_selection_survives_jvm_inline_type_erasure() {
        val renderer = KotlinProjectionRenderer()
        val uint32 = KotlinProjectionAbiTypeBinding(KotlinProjectionAbiValueKind.UInt32, "UInt32")
        val uint64 = KotlinProjectionAbiTypeBinding(KotlinProjectionAbiValueKind.UInt64, "UInt64")
        val unit = KotlinProjectionAbiTypeBinding(KotlinProjectionAbiValueKind.Unit, "Unit")

        fun getter(binding: KotlinProjectionAbiTypeBinding) =
            renderer.composeTypedProjectionCallSite(
                renderer.requireAbiCallPlan("sample.get", binding, emptyList()),
            ).plan

        fun setter(binding: KotlinProjectionAbiTypeBinding) =
            renderer.composeTypedProjectionCallSite(
                renderer.requireAbiCallPlan(
                    "sample.set",
                    unit,
                    listOf(KotlinProjectionAbiParameterBinding("value", binding)),
                ),
            ).plan

        assertEquals("getUInt32", KotlinRuntimeOwnedProjectionCallSites.declarationFor(getter(uint32))?.functionName)
        assertEquals("getUInt64", KotlinRuntimeOwnedProjectionCallSites.declarationFor(getter(uint64))?.functionName)
        assertEquals("setUInt32", KotlinRuntimeOwnedProjectionCallSites.declarationFor(setter(uint32))?.functionName)
        assertEquals("setUInt64", KotlinRuntimeOwnedProjectionCallSites.declarationFor(setter(uint64))?.functionName)
    }

    @Test
    fun mapped_call_site_adapter_resolution_is_exact_and_ambiguous_kind_indexes_fail_closed() {
        val renderer = KotlinProjectionRenderer()
        val intBinding = KotlinProjectionAbiTypeBinding(KotlinProjectionAbiValueKind.Int32, "Int32")
        val exactBinding = KotlinProjectionAbiTypeBinding(
            kind = KotlinProjectionAbiValueKind.MappedIterable,
            typeName = "Windows.Foundation.Collections.IIterable<Int32>",
            resolvedTypeName = "Windows.Foundation.Collections.IIterable<Int32>",
            typeArguments = listOf(intBinding),
        )

        val exactPlan = renderer.buildCallSiteRecipe(exactBinding)
        val spoofedFailure = runCatching {
            renderer.buildCallSiteRecipe(
                exactBinding.copy(
                    typeName = "Sample.Collections.IFakeIterable<Int32>",
                    resolvedTypeName = "Sample.Collections.IFakeIterable<Int32>",
                ),
            )
        }.exceptionOrNull()

        assertNotNull(exactPlan.inputFactory)
        assertNotNull(renderer.collectionReferenceAdapterCode(exactBinding, hoistMetadata = true))
        assertNotNull(spoofedFailure)
        assertTrue(spoofedFailure!!.message.orEmpty().contains("has no central adapter description"))
        assertTrue(AMBIGUOUS_MAPPED_TYPE_ABI_KINDS.contains(KotlinProjectionAbiValueKind.MappedBindableIterable))
        assertNull(mappedTypeByAbiKind(KotlinProjectionAbiValueKind.MappedBindableIterable))
    }

    @Test
    fun object_aliases_normalize_to_the_exact_system_object_adapter_identity() {
        val planner = KotlinProjectionPlanner()
        val renderer = KotlinProjectionRenderer()

        listOf("Object", "Any", "System.Object").forEach { alias ->
            val binding = planner.classifyAbiTypeBinding(alias, "sample", emptyMap())
            val recipePlan = renderer.buildCallSiteRecipe(binding)

            assertEquals(KotlinProjectionAbiValueKind.Object, binding.kind)
            assertEquals("System.Object", binding.resolvedTypeName)
            assertNotNull(recipePlan.inputFactory)
            assertNotNull(recipePlan.recipe.callables?.fromAbi)
        }
        assertEquals(
            KotlinProjectionAbiValueKind.Object,
            mappedTypeByAbiName("System.Object")?.abiValueKind,
        )
    }

    @Test
    fun direct_inbound_descriptors_only_publish_borrowed_codecs_for_supported_callbacks() {
        val planner = KotlinProjectionPlanner()
        val support = KotlinModulePlatformAbiCallSupport(ClassName("sample", "ModulePlatformAbi"))
        val renderer = KotlinProjectionRenderer(modulePlatformAbiCalls = support)
        val objectBinding = planner.classifyAbiTypeBinding("System.Object", "Sample.Foundation", emptyMap())
        val intBinding = KotlinProjectionAbiTypeBinding(
            kind = KotlinProjectionAbiValueKind.Int32,
            typeName = "Int",
            resolvedTypeName = "Int",
        )
        val vectorViewBinding = KotlinProjectionAbiTypeBinding(
            kind = KotlinProjectionAbiValueKind.MappedVectorView,
            typeName = "Windows.Foundation.Collections.IVectorView<Int>",
            resolvedTypeName = "Windows.Foundation.Collections.IVectorView<Int>",
            typeArguments = listOf(intBinding),
        )

        val string = KotlinProjectionAbiTypeBinding(KotlinProjectionAbiValueKind.String, "String")
        assertNull(renderer.composeDirectInboundCallSiteParameters(listOf(vectorViewBinding, string)))
        assertTrue(support.renderFiles(KotlinProjectionGenerationLayout.SingleSourceSet).isEmpty())

        val (objectParameter, intParameter) = requireNotNull(
            renderer.composeDirectInboundCallSiteParameters(listOf(objectBinding, intBinding)),
        )
        val operation = KotlinProjectionAbiTypeBinding(
            KotlinProjectionAbiValueKind.MappedAsyncOperation, "Windows.Foundation.IAsyncOperation<Int>",
            typeArguments = listOf(intBinding.copy(guidSignature = "i4")),
        )
        assertNotNull(renderer.composeDirectInboundCallSiteParameters(listOf(vectorViewBinding, operation)))
        renderer.composeTypedProjectionCallSite(
            renderer.requireAbiCallPlan("sample.getObject", objectBinding, emptyList()),
            support,
        )
        val supportContents = support.renderFiles(KotlinProjectionGenerationLayout.SingleSourceSet)
            .joinToString("\n") { file -> file.contents }

        assertEquals("System.Object", objectParameter.abiType)
        assertEquals("kotlin.Int", intParameter.abiType)
        assertTrue(supportContents, supportContents.contains("WinRTReadOnlyListProjection.fromBorrowedAbi(__abi,"))
        assertTrue(supportContents, supportContents.contains("WinRTAsyncProjectionInterop.fromBorrowedOperation<Int>("))
        assertFalse(supportContents.contains("fromOwnedOperation<"))
        assertTrue(supportContents.contains("role = WinRTProjectionAbiCodecRole.FROM_BORROWED_ABI"))
        assertTrue(supportContents.contains("WinRTObjectMarshaller.fromAbi(__abi)"))
        assertTrue(supportContents.contains("role = WinRTProjectionAbiCodecRole.FROM_ABI"))
        assertTrue(supportContents.contains("WinRTObjectMarshaller.fromOwnedAbi(__abi)"))
    }

    @Test
    fun nullable_custom_object_factory_uses_nullable_return_and_descriptor_contract() {
        val renderer = KotlinProjectionRenderer()
        val binding = KotlinProjectionAbiTypeBinding(
            kind = KotlinProjectionAbiValueKind.ProjectedInterface,
            typeName = "Windows.UI.Xaml.Data.INotifyPropertyChanged?",
            resolvedTypeName = "Windows.UI.Xaml.Data.INotifyPropertyChanged?",
        )
        val recipePlan = renderer.buildCallSiteRecipe(binding)
        val factory = requireNotNull(recipePlan.inputFactory)
        val support = KotlinModulePlatformAbiCallSupport(ClassName("sample", "ModulePlatformAbi"))
        val invocation = renderer.composeTypedProjectionCallSite(
            renderer.buildAbiCallPlan(
                returnBinding = KotlinProjectionAbiTypeBinding(KotlinProjectionAbiValueKind.Unit, "Unit"),
                parameterBindings = listOf(KotlinProjectionAbiParameterBinding("value", binding)),
            ) ?: error("Expected nullable custom-object call plan."),
            support,
        )
        val generatedSource = support.renderFiles(KotlinProjectionGenerationLayout.SingleSourceSet)
            .joinToString("\n") { file -> file.contents }

        assertTrue(factory.returnType.isNullable)
        assertTrue(factory.nullable)
        assertTrue(factory.body.toString().contains("createObjectReferenceOrNull"))
        assertTrue(invocation.plan.descriptor.slots.single().recipe.nullable)
        assertTrue(invocation.plan.descriptor.slots.single().recipe.callables?.createMarshaler.orEmpty().isNotBlank())
        assertTrue(generatedSource.contains("ComObjectReference?"))
        assertTrue(generatedSource.contains("createObjectReferenceOrNull"))
    }

    @Test
    fun nullable_projected_object_input_omits_module_codec_for_long_generated_signatures() {
        val support = KotlinModulePlatformAbiCallSupport(ClassName("sample", "ModulePlatformAbi"))
        val renderer = KotlinProjectionRenderer(modulePlatformAbiCalls = support)
        val binding = KotlinProjectionAbiTypeBinding(
            kind = KotlinProjectionAbiValueKind.ProjectedRuntimeClass,
            typeName = "Windows.Web.Http.HttpRequestMessage?",
            resolvedTypeName = "Windows.Web.Http.HttpRequestMessage?",
        )

        val invocation = renderer.composeTypedProjectionCallSite(
            renderer.buildAbiCallPlan(
                returnBinding = KotlinProjectionAbiTypeBinding(KotlinProjectionAbiValueKind.Unit, "Unit"),
                parameterBindings = listOf(KotlinProjectionAbiParameterBinding("request", binding)),
            ) ?: error("Expected nullable projected-object call plan."),
            support,
        )
        val generatedFiles = support.renderFiles(KotlinProjectionGenerationLayout.SingleSourceSet)
        assertTrue(invocation.plan.descriptor.slots.single().recipe.callables?.toAbi.orEmpty().isBlank())
        assertEquals(
            "windows.web.http.HttpRequestMessage?",
            invocation.plan.descriptor.slots.single().recipe.projectedKotlinTypeName,
        )
        assertTrue(generatedFiles.isEmpty())
    }

    @Test
    fun mapped_recipe_signature_uses_the_composed_kotlin_surface_type() {
        val renderer = KotlinProjectionRenderer()
        val intBinding = KotlinProjectionAbiTypeBinding(KotlinProjectionAbiValueKind.Int32, "Int32")
        val binding = KotlinProjectionAbiTypeBinding(
            kind = KotlinProjectionAbiValueKind.MappedVectorView,
            typeName = "Windows.Foundation.Collections.IVectorView<Int32>",
            resolvedTypeName = "Windows.Foundation.Collections.IVectorView<Int32>",
            typeArguments = listOf(intBinding),
        )

        val recipe = renderer.buildCallSiteRecipe(binding, category = null).recipe

        assertEquals("kotlin.collections.List<kotlin.Int>?", recipe.projectedKotlinTypeName)
        assertTrue(recipe.typeSignature.contains("Windows.Foundation.Collections.IVectorView<Int32>"))
    }

    @Test
    fun mapped_reference_recipe_uses_projected_nullability() {
        val renderer = KotlinProjectionRenderer()
        val intBinding = KotlinProjectionAbiTypeBinding(KotlinProjectionAbiValueKind.Int32, "Int32")
        val binding = KotlinProjectionAbiTypeBinding(
            kind = KotlinProjectionAbiValueKind.Reference,
            typeName = "Windows.Foundation.IReference<Int32>",
            resolvedTypeName = "Windows.Foundation.IReference<Int32>",
            interfaceId = Guid("61C17706-2D65-11E0-9AE8-D48564015472"),
            typeArguments = listOf(intBinding),
        )

        val recipe = renderer.buildCallSiteRecipe(binding, category = null).recipe

        assertTrue(recipe.nullable)
        assertEquals("kotlin.Int?", recipe.projectedKotlinTypeName)
    }

    @Test
    fun mapped_reference_call_sites_keep_the_closed_winmd_abi_identity() {
        val planner = KotlinProjectionPlanner()
        val support = KotlinModulePlatformAbiCallSupport(ClassName("sample", "ModulePlatformAbi"))
        val renderer = KotlinProjectionRenderer(modulePlatformAbiCalls = support)
        val reference = planner.classifyAbiTypeBinding(
            typeName = "Windows.Foundation.IReference<Int>",
            currentNamespace = "sample",
            typesByQualifiedName = emptyMap(),
        )
        val unit = KotlinProjectionAbiTypeBinding(KotlinProjectionAbiValueKind.Unit, "Unit")

        val getter = renderer.composeTypedProjectionCallSite(
            renderer.requireAbiCallPlan("sample.get", reference, emptyList()),
            support,
        ).plan
        val setter = renderer.composeTypedProjectionCallSite(
            renderer.requireAbiCallPlan(
                "sample.set",
                unit,
                listOf(KotlinProjectionAbiParameterBinding("value", reference)),
            ),
            support,
        ).plan

        assertEquals("Windows.Foundation.IReference<Int>", reference.explicitCallSiteAbiTypeName())
        assertEquals("Windows.Foundation.IReference<Int>", getter.metadata.returnAbiType)
        assertEquals(
            "Windows.Foundation.IReference<Int>",
            setter.metadata.parameters.single().abiType,
        )
        assertNull(KotlinRuntimeOwnedProjectionCallSites.declarationFor(getter))
        assertNull(KotlinRuntimeOwnedProjectionCallSites.declarationFor(setter))
    }

    @Test
    fun shared_recipes_register_nested_get_results_only_for_emitted_outputs() {
        val support = KotlinModulePlatformAbiCallSupport(ClassName("sample", "ModulePlatformAbi"))
        val renderer = KotlinProjectionRenderer(modulePlatformAbiCalls = support)
        val result = KotlinProjectionAbiTypeBinding(KotlinProjectionAbiValueKind.GuidValue, "System.Guid", guidSignature = "g16")
        val input = renderer.buildCallSiteRecipe(result)
        assertTrue(input === renderer.buildCallSiteRecipe(result.copy()))
        assertFalse(input === renderer.buildCallSiteRecipe(result, category = null))

        val operation = KotlinProjectionAbiTypeBinding(
            KotlinProjectionAbiValueKind.MappedAsyncOperation,
            "Windows.Foundation.IAsyncOperation<System.Guid>",
            typeArguments = listOf(result),
        )
        val parameter = renderer.buildCallSiteRecipe(operation)
        assertTrue(parameter.outputCodecs.isEmpty())
        assertEquals(0, support.observedTypedCallSitePlans().size)
        assertTrue(parameter === renderer.buildCallSiteRecipe(operation))
        val plan = requireNotNull(renderer.buildAbiCallPlan(operation, emptyList()))
        assertTrue(plan.returnRecipePlan === renderer.buildCallSiteRecipe(operation, category = null))
        assertEquals(0, support.observedTypedCallSitePlans().size)
        renderer.composeTypedProjectionCallSite(plan)
        assertEquals(1, support.observedTypedCallSitePlans().size)
        renderer.composeTypedProjectionCallSite(plan)
        assertEquals(
            support.observedTypedCallSitePlans().single().functionName,
            support.plannedCallNames(minCallOccurrences = 1).single(),
        )
        assertTrue(support.plannedCallNames().isEmpty())
    }

    @Test
    fun mapped_call_site_abi_identity_recursively_composes_multiple_winmd_type_arguments() {
        val binding = KotlinProjectionAbiTypeBinding(
            kind = KotlinProjectionAbiValueKind.MappedAsyncOperationWithProgress,
            typeName = "Windows.Foundation.IAsyncOperationWithProgress<Int, String>",
            resolvedTypeName = "Windows.Foundation.IAsyncOperationWithProgress<Int, String>",
            typeArguments = listOf(
                KotlinProjectionAbiTypeBinding(KotlinProjectionAbiValueKind.Int32, "Int"),
                KotlinProjectionAbiTypeBinding(KotlinProjectionAbiValueKind.String, "String"),
            ),
        )

        assertEquals(
            "Windows.Foundation.IAsyncOperationWithProgress<Int,String>",
            binding.explicitCallSiteAbiTypeName(),
        )
    }

    @Test
    fun enclosing_array_call_site_identity_preserves_a_mapped_winmd_element() {
        val entry = KotlinProjectionAbiTypeBinding(
            kind = KotlinProjectionAbiValueKind.MappedKeyValuePair,
            typeName = "Windows.Foundation.Collections.IKeyValuePair<String, Int>",
            resolvedTypeName = "Windows.Foundation.Collections.IKeyValuePair<String, Int>",
            typeArguments = listOf(
                KotlinProjectionAbiTypeBinding(KotlinProjectionAbiValueKind.String, "String"),
                KotlinProjectionAbiTypeBinding(KotlinProjectionAbiValueKind.Int32, "Int"),
            ),
        )
        val array = KotlinProjectionAbiTypeBinding(
            kind = KotlinProjectionAbiValueKind.Array,
            typeName = "Array<Windows.Foundation.Collections.IKeyValuePair<String, Int>>",
            resolvedTypeName = "Array<Windows.Foundation.Collections.IKeyValuePair<String, Int>>",
            typeArguments = listOf(entry),
        )

        assertEquals(
            "Array<Windows.Foundation.Collections.IKeyValuePair<String,Int>>",
            array.explicitCallSiteAbiTypeName(),
        )
    }

    @Test
    fun metadata_composed_struct_recipes_use_win64_size_classification() {
        fun structBinding(sizeBytes: Int, fieldBindings: List<KotlinProjectionAbiTypeBinding>) =
            KotlinProjectionAbiTypeBinding(
                kind = KotlinProjectionAbiValueKind.Struct,
                typeName = "Sample.Foundation.Value$sizeBytes",
                resolvedTypeName = "Sample.Foundation.Value$sizeBytes",
                abiSize = sizeBytes,
                abiAlignment = fieldBindings.maxOf { binding -> binding.abiSize ?: sizeBytes },
                structFieldBindings = fieldBindings,
                structFieldOffsets = fieldBindings.runningFold(0) { offset, binding ->
                    offset + requireNotNull(binding.abiSize)
                }.dropLast(1),
            )
        val int32 = KotlinProjectionAbiTypeBinding(
            kind = KotlinProjectionAbiValueKind.Int32,
            typeName = "Int32",
            abiSize = Int.SIZE_BYTES,
            abiAlignment = Int.SIZE_BYTES,
        )

        val scalar = structBinding(Int.SIZE_BYTES, listOf(int32))
        fun boxFactory(element: KotlinProjectionAbiTypeBinding) = KotlinProjectionRenderer().buildCallSiteRecipe(
            KotlinProjectionAbiTypeBinding(
                kind = KotlinProjectionAbiValueKind.Reference,
                typeName = "Windows.Foundation.IReference<${element.typeName}>",
                resolvedTypeName = "Windows.Foundation.IReference<${element.typeName}>",
                interfaceId = Guid("61C17706-2D65-11E0-9AE8-D48564015472"),
                typeArguments = listOf(element),
            ),
        ).inputFactory
        // CsWinRT write_reference_impl / BoxToUnmanaged<T> knows the closed value carrier.
        val primitive = requireNotNull(boxFactory(int32))
        assertFalse(primitive.returnType.isNullable)
        assertTrue(primitive.body.toString().contains("createStructArgument<kotlin.Int>"))
        val string = KotlinProjectionAbiTypeBinding(kind = KotlinProjectionAbiValueKind.String, typeName = "String")
        assertTrue(requireNotNull(boxFactory(string)).body.toString().contains("createMarshaler(__value"))
        // The WinMD scalar mapping fixes the projected carrier, even without local struct fields.
        fun mappedBox(abiName: String) = requireNotNull(boxFactory(KotlinProjectionAbiTypeBinding(
            kind = KotlinProjectionAbiValueKind.Struct, typeName = abiName, resolvedTypeName = abiName,
        ))).body.toString()
        assertTrue(mappedBox("Windows.Foundation.TimeSpan").contains("createStructArgument<kotlin.time.Duration>"))
        assertTrue(mappedBox("Windows.Foundation.DateTime").contains("createStructArgument<kotlin.time.Instant>"))
        assertTrue(mappedBox("Windows.Foundation.HResult").contains("createMarshaler(__value"))
        val concrete = requireNotNull(boxFactory(scalar))
        assertFalse(concrete.returnType.isNullable)
        assertTrue(concrete.body.toString().contains("createStructArgument<"))
        assertTrue(requireNotNull(boxFactory(scalar.copy(abiSize = null, abiAlignment = null)))
            .body.toString().contains("createMarshaler(__value"))

        val fourByteRecipe = KotlinProjectionRenderer().buildCallSiteRecipe(
            structBinding(Int.SIZE_BYTES, listOf(int32)),
        ).recipe
        val eightByteRecipe = KotlinProjectionRenderer().buildCallSiteRecipe(
            structBinding(Long.SIZE_BYTES, listOf(int32, int32)),
        ).recipe
        val twelveByteRecipe = KotlinProjectionRenderer().buildCallSiteRecipe(
            structBinding(12, listOf(int32, int32, int32)),
        ).recipe

        assertEquals(listOf(WinRTProjectionCallSiteAbiCarrier.INT32), fourByteRecipe.abiCarriers)
        assertEquals(listOf(WinRTProjectionCallSiteAbiCarrier.INT64), eightByteRecipe.abiCarriers)
        assertEquals(listOf(WinRTProjectionCallSiteAbiCarrier.ADDRESS), twelveByteRecipe.abiCarriers)
        listOf(fourByteRecipe, eightByteRecipe, twelveByteRecipe).forEach { recipe ->
            assertEquals("copyTo", recipe.callables?.copyToAbi)
            assertEquals("fromAbi", recipe.callables?.fromAbi)
        }
    }

    @Test
    fun closed_reference_input_factory_is_owned_by_module_metadata() {
        // C++/WinRT reference<T> specializes its layout once; never construct a prepared
        // factory inside a standalone generated call that cannot own module metadata.
        val element = KotlinProjectionAbiTypeBinding(KotlinProjectionAbiValueKind.Int32, "Int32")
        val reference = KotlinProjectionAbiTypeBinding(
            kind = KotlinProjectionAbiValueKind.Reference,
            typeName = "Windows.Foundation.IReference<Int32>",
            resolvedTypeName = "Windows.Foundation.IReference<Int32>",
            interfaceId = Guid("61C17706-2D65-11E0-9AE8-D48564015472"),
            typeArguments = listOf(element),
        )
        val support = KotlinModulePlatformAbiCallSupport(ClassName("sample", "ReferenceAbi"), abiSupportShardCount = 4)
        val renderer = KotlinProjectionRenderer(modulePlatformAbiCalls = support)
        val plan = renderer.requireAbiCallPlan(
            "sample.SetReference", KotlinProjectionAbiTypeBinding(KotlinProjectionAbiValueKind.Unit, "Unit"),
            listOf(KotlinProjectionAbiParameterBinding("value", reference)),
        )
        val call = renderer.composeTypedProjectionCallSite(plan)
        support.typedInvocation("reference", CodeBlock.of("6"), call)
        val source = support.renderFiles(KotlinProjectionGenerationLayout.SingleSourceSet).joinToString("\n") { it.contents }
        assertEquals(1, Regex("prepareStructArgument<").findAll(source).count())
        assertTrue(source.contains("WinRTReferenceArgumentFactory<Int>"))
        assertTrue(source.contains(".create(__value)"))
        assertFalse(source.contains("createStructArgument<"))

        val inlineSupport = KotlinModulePlatformAbiCallSupport(ClassName("sample", "InlineReferenceAbi"), emitSupportFile = false)
        val inlineFactory = KotlinProjectionRenderer(modulePlatformAbiCalls = inlineSupport)
            .buildCallSiteRecipe(reference).inputFactory!!
        assertTrue(inlineFactory.body.toString().contains("createStructArgument<kotlin.Int>"))
        assertFalse(inlineFactory.body.toString().contains("prepareStructArgument"))
    }

    @Test
    fun mapped_and_reference_array_factories_fold_closed_child_adapters_in_both_placements() {
        val intBinding = KotlinProjectionAbiTypeBinding(KotlinProjectionAbiValueKind.Int32, "Int32")
        val mappedElement = KotlinProjectionAbiTypeBinding(
            kind = KotlinProjectionAbiValueKind.MappedIterable,
            typeName = "Windows.Foundation.Collections.IIterable<Int32>",
            resolvedTypeName = "Windows.Foundation.Collections.IIterable<Int32>",
            typeArguments = listOf(intBinding),
        )
        val referenceElement = KotlinProjectionAbiTypeBinding(
            kind = KotlinProjectionAbiValueKind.ProjectedRuntimeClass,
            typeName = "Sample.Foundation.Widget",
            resolvedTypeName = "Sample.Foundation.Widget",
        )

        listOf(mappedElement, referenceElement).forEach { elementBinding ->
            val arrayBinding = KotlinProjectionAbiTypeBinding(
                kind = KotlinProjectionAbiValueKind.Array,
                typeName = "Array<${elementBinding.typeName}>",
                resolvedTypeName = "Array<${elementBinding.resolvedTypeName}>",
                typeArguments = listOf(elementBinding),
            )
            val renderer = KotlinProjectionRenderer()
            val recipePlan = renderer.buildCallSiteRecipe(arrayBinding)
            val childAdapter = requireNotNull(renderer.collectionReferenceAdapterCode(elementBinding, hoistMetadata = true))
            val factoryBody = requireNotNull(recipePlan.inputFactory).body.toString()

            assertTrue(factoryBody.contains(childAdapter.toString()))
            assertTrue(factoryBody.contains("referenceValueAdapter"))

            val collectingSupport = KotlinModulePlatformAbiCallSupport(ClassName("sample", "ModulePlatformAbi"))
            val collectingRenderer = KotlinProjectionRenderer(modulePlatformAbiCalls = collectingSupport)
            val invocation = collectingRenderer.composeTypedProjectionCallSite(
                collectingRenderer.buildAbiCallPlan(
                    returnBinding = KotlinProjectionAbiTypeBinding(KotlinProjectionAbiValueKind.Unit, "Unit"),
                    parameterBindings = listOf(
                        KotlinProjectionAbiParameterBinding(
                            name = "values",
                            typeBinding = arrayBinding,
                            category = WinRTMetadataParameterCategory.In,
                        ),
                    ),
                ) ?: error("Expected closed array call plan."),
                collectingSupport,
            )
            collectingSupport.typedInvocation("instance", CodeBlock.of("slot"), invocation)
            collectingSupport.typedInvocation("instance", CodeBlock.of("slot"), invocation)
            val enabledCalls = collectingSupport.plannedCallNames()
            val selectedSupport = KotlinModulePlatformAbiCallSupport(
                className = ClassName("sample", "ModulePlatformAbi"),
                enabledCalls = enabledCalls,
            )
            val selectedRenderer = KotlinProjectionRenderer(modulePlatformAbiCalls = selectedSupport)
            val selectedInvocation = selectedRenderer.composeTypedProjectionCallSite(
                selectedRenderer.buildAbiCallPlan(
                    returnBinding = KotlinProjectionAbiTypeBinding(KotlinProjectionAbiValueKind.Unit, "Unit"),
                    parameterBindings = listOf(KotlinProjectionAbiParameterBinding("values", arrayBinding)),
                ) ?: error("Expected selected closed array call plan."),
                selectedSupport,
            )
            selectedSupport.typedInvocation("instance", CodeBlock.of("slot"), selectedInvocation)
            val moduleSource = selectedSupport.renderFiles(KotlinProjectionGenerationLayout.SingleSourceSet)
                .joinToString("\n") { file -> file.contents }

            val inlineSupport = KotlinModulePlatformAbiCallSupport(
                className = ClassName("sample", "InlinePlatformAbi"),
                enabledCalls = emptySet(),
            )
            val inlineRenderer = KotlinProjectionRenderer(modulePlatformAbiCalls = inlineSupport)
            val inlineInvocation = inlineRenderer.composeTypedProjectionCallSite(
                inlineRenderer.buildAbiCallPlan(
                    returnBinding = KotlinProjectionAbiTypeBinding(KotlinProjectionAbiValueKind.Unit, "Unit"),
                    parameterBindings = listOf(KotlinProjectionAbiParameterBinding("values", arrayBinding)),
                ) ?: error("Expected inline closed array call plan."),
                inlineSupport,
            )
            val inlineExpression = inlineSupport
                .typedInvocation("instance", CodeBlock.of("slot"), inlineInvocation)
                .toString()
            val inlineSource = inlineSupport.renderFiles(KotlinProjectionGenerationLayout.SingleSourceSet)
                .joinToString("\n") { file -> file.contents }

            assertTrue(invocation.plan.functionName in enabledCalls)
            assertTrue(moduleSource.contains("fun ${selectedInvocation.plan.functionName}("))
            assertTrue(moduleSource.contains("referenceValueAdapter"))
            assertTrue(inlineSource.contains("referenceValueAdapter"))
            assertTrue(inlineExpression.contains("__winrtCallSiteResult"))
            assertFalse(inlineExpression.contains("callSite_"))
        }
    }

    @Test
    fun ordered_slot_composition_is_the_merge_key_without_a_result_family() {
        val first = modulePlan("sample.First")
        val second = modulePlan("sample.Second")

        assertNotEquals(first, second)
        assertNotEquals(first.functionName, second.functionName)
        assertEquals(
            WinRTProjectionCallSiteRecipeKind.PROJECTION,
            first.descriptor.returnSlot?.recipe?.kind,
        )
        assertEquals(2, first.descriptor.slots.size)
    }

    @Test
    fun repeated_complete_plan_emits_one_annotated_module_helper() {
        val support = KotlinModulePlatformAbiCallSupport(ClassName("sample", "ModulePlatformAbi"))
        val plan = modulePlan("sample.Result")
        val invocation = KotlinTypedProjectionCallSiteInvocation(plan, listOf(CodeBlock.of("value")))

        support.typedInvocation("instance", CodeBlock.of("slot"), invocation)
        support.typedInvocation("instance", CodeBlock.of("slot"), invocation)
        val enabled = support.plannedCallNames()
        val rendered = KotlinModulePlatformAbiCallSupport(
            className = ClassName("sample", "ModulePlatformAbi"),
            enabledCalls = enabled,
        ).also { selected ->
            selected.typedInvocation("instance", CodeBlock.of("slot"), invocation)
        }.renderFiles(KotlinProjectionGenerationLayout.SingleSourceSet).single().contents

        assertEquals(setOf(plan.functionName), enabled)
        assertTrue(rendered.contains("@WinRTProjectionCallSite"))
        assertTrue(rendered.contains("@PublishedApi"))
        assertTrue(rendered.contains("internal fun ${plan.functionName}("))
        assertTrue(rendered.contains("fun ${plan.functionName}("))
        assertFalse(rendered.contains("WinRTProjectionIntrinsic"))
    }

    @Test(expected = IllegalArgumentException::class)
    fun module_helper_rejects_unowned_com_results() {
        modulePlan("sample.Result").descriptor.slots.last().copy(ownership = WinRTProjectionCallSiteOwnership.NONE)
    }

    @Test
    fun module_helper_merge_uses_emitted_call_site_identity_not_private_recipe() {
        val first = modulePlan("sample.Result")
        val second = modulePlan("sample.Result", fromAbi = "adoptResult")
        assertNotEquals(first, second)
        assertEquals(first.functionName, second.functionName)

        val collector = KotlinModulePlatformAbiCallSupport(ClassName("sample", "ModulePlatformAbi"))
        listOf(first, second).forEach { plan ->
            collector.typedInvocation(
                "instance",
                CodeBlock.of("slot"),
                KotlinTypedProjectionCallSiteInvocation(plan, listOf(CodeBlock.of("value"))),
            )
        }
        val enabled = collector.plannedCallNames()
        assertEquals(1, enabled.size)

        collector.beginEmission()
        assertTrue(collector.observedTypedCallSitePlans().isEmpty())
        collector.observe(KotlinTypedProjectionCallSiteInvocation(first, listOf(CodeBlock.of("value"))))
        assertTrue(collector.renderFiles(KotlinProjectionGenerationLayout.SingleSourceSet).isEmpty())
        listOf(first, second).forEach { plan ->
            collector.typedInvocation(
                "instance",
                CodeBlock.of("slot"),
                KotlinTypedProjectionCallSiteInvocation(plan, listOf(CodeBlock.of("value"))),
            )
        }
        val rendered = collector.renderFiles(KotlinProjectionGenerationLayout.SingleSourceSet).single().contents

        assertEquals(1, Regex("fun ${first.functionName}\\(").findAll(rendered).count())
        val helper = collector.renderFiles(KotlinProjectionGenerationLayout.SingleSourceSet, renderContents = false).single()
        val reference = requireNotNull(helper.kotlinPoetFile).referenceDeclarations().toString()
        assertTrue(reference, reference.contains("TODO("))
    }

    @Test
    fun independently_emitted_overlay_registers_only_planned_shared_helpers() {
        val support = KotlinModulePlatformAbiCallSupport(ClassName("sample", "OverlayAbi"), enabledCalls = emptySet())
        val plan = modulePlan("sample.Result")
        val call = KotlinTypedProjectionCallSiteInvocation(plan, listOf(CodeBlock.of("value")))
        support.registerOverlayCall(call)
        support.registerOverlayCall(call)
        support.beginEmission()
        support.registerOverlayCall(call)
        val file = support.renderFiles(KotlinProjectionGenerationLayout.SingleSourceSet, renderContents = false).single()
        val reference = requireNotNull(file.kotlinPoetFile).referenceDeclarations().toString()
        assertTrue(reference, reference.contains("fun ${plan.functionName}("))
    }

    @Test
    fun singleton_plan_is_annotated_at_the_real_call_point() {
        val support = KotlinModulePlatformAbiCallSupport(
            className = ClassName("sample", "ModulePlatformAbi"),
            enabledCalls = emptySet(),
        )
        val plan = modulePlan("sample.Result")
        val expression = support.typedInvocation(
            "instance",
            CodeBlock.of("slot"),
            KotlinTypedProjectionCallSiteInvocation(plan, listOf(CodeBlock.of("value"))),
        ).toString()

        assertTrue(expression.contains("WinRTProjectionCallSite"))
        assertFalse(expression.contains("v4|"))
        assertFalse(expression.contains("Base64"))
        assertTrue(expression.contains("__winrtCallSiteResult"))
        assertFalse(expression.contains("callSite_"))
    }

    @Test
    fun module_codec_merge_uses_the_plugin_visible_identity_not_the_private_recipe() {
        val support = KotlinModulePlatformAbiCallSupport(ClassName("sample", "ModulePlatformAbi"))

        fun registerCodec(
            signature: String,
            consumesOwnedAbi: Boolean = true,
        ): String = support.registerCodec(
            operation = "fromAbi",
            role = WinRTProjectionCallSiteAbiCodecRole.FROM_ABI,
            abiTypeName = "System.Object",
            signature = signature,
            parameters = listOf(KotlinProjectionCallSiteCodecParameter("__abi", INT)),
            returnType = INT,
            body = CodeBlock.of("return __abi\n"),
            consumesOwnedAbi = consumesOwnedAbi,
        )

        val first = registerCodec("private-recipe-a")
        val second = registerCodec("private-recipe-b")
        val rendered = support.renderFiles(KotlinProjectionGenerationLayout.SingleSourceSet)
            .joinToString("\n", transform = KotlinProjectionFile::contents)

        assertEquals(first, second)
        assertEquals(1, Regex("fun $first\\(").findAll(rendered).count())
        assertEquals(1, Regex("role = WinRTProjectionAbiCodecRole.FROM_ABI").findAll(rendered).count())
        assertEquals(1, Regex("consumesOwnedAbi = true").findAll(rendered).count())
        val conflict = runCatching {
            registerCodec("private-recipe-c", consumesOwnedAbi = false)
        }.exceptionOrNull()
        assertNotNull(conflict)
        assertTrue(conflict?.message.orEmpty().contains("Conflicting generated ABI codec implementations"))
    }

    @Test
    fun large_module_support_stably_shards_call_sites_with_abi_metadata() {
        val support = KotlinModulePlatformAbiCallSupport(
            className = ClassName("sample", "ModulePlatformAbi"),
            abiSupportShardCount = 4,
        )
        val abiTypeNames = (0..64).map { index -> "sample.Type$index" }
        val firstAbiType = abiTypeNames.first()
        val firstOwner = support.codecOwnerFqName(firstAbiType)
        val secondAbiType = abiTypeNames.first { candidate ->
            support.codecOwnerFqName(candidate) != firstOwner
        }
        val secondOwner = support.codecOwnerFqName(secondAbiType)

        fun registerCodec(operation: String, abiTypeName: String): String = support.registerCodec(
            operation = operation,
            role = WinRTProjectionCallSiteAbiCodecRole.TO_ABI,
            abiTypeName = abiTypeName,
            signature = "$operation|$abiTypeName",
            parameters = listOf(KotlinProjectionCallSiteCodecParameter("__value", INT)),
            returnType = INT,
            body = CodeBlock.of("return __value\n"),
        )

        val firstToAbi = registerCodec("toAbi", firstAbiType)
        val firstCopyToAbi = registerCodec("copyToAbi", firstAbiType)
        val secondToAbi = registerCodec("toAbi", secondAbiType)
        listOf(firstAbiType, secondAbiType).forEach { abiTypeName ->
            support.registerAbiType(
                KotlinProjectionAbiTypeMetadata(
                    abiTypeName = abiTypeName,
                    kind = WinRTProjectionCallSiteAbiTypeKind.COM_REFERENCE,
                ),
            )
        }
        val callSitePlan = modulePlan("sample.Result")
        val invocation = support.typedInvocation(
            "instance",
            CodeBlock.of("slot"),
            KotlinTypedProjectionCallSiteInvocation(callSitePlan, listOf(CodeBlock.of("value"))),
        )

        val files = support.renderFiles(KotlinProjectionGenerationLayout.SingleSourceSet)
        val callSiteOwner = support.callSiteOwnerFqName(callSitePlan)
        val callSiteFile = files.single { file -> file.contents.contains("fun ${callSitePlan.functionName}(") }
        val firstShard = files.single { file -> file.contents.contains("fun $firstToAbi(") }
        val secondShard = files.single { file -> file.contents.contains("fun $secondToAbi(") }

        assertEquals(setOf(firstOwner, secondOwner, callSiteOwner).size, files.size)
        assertTrue(
            invocation.toString().contains(
                "${callSiteOwner.substringAfterLast('.')}.${callSitePlan.functionName}("
            ),
        )
        assertTrue(callSiteFile.relativePath.endsWith("/${callSiteOwner.substringAfterLast('.')}.kt"))
        assertNotEquals(firstShard.relativePath, secondShard.relativePath)
        assertTrue(firstShard.relativePath.endsWith("/${firstOwner.substringAfterLast('.')}.kt"))
        assertTrue(secondShard.relativePath.endsWith("/${secondOwner.substringAfterLast('.')}.kt"))
        assertTrue(firstShard.contents.contains("fun $firstCopyToAbi("))
        assertTrue(firstShard.contents.contains("name = \"$firstAbiType\""))
        assertTrue(secondShard.contents.contains("name = \"$secondAbiType\""))
    }

    private fun modulePlan(projectedResultName: String, fromAbi: String = "wrap"): KotlinTypedProjectionCallSitePlan {
        val typeSignature =
            "RuntimeClass($projectedResultName|$projectedResultName|-|0:0|-|-)"
        val descriptor = WinRTProjectionCallSiteDescriptor(
            hResultPolicy = WinRTProjectionCallSiteHResultPolicy.CHECK,
            slots = listOf(
                WinRTProjectionCallSiteSlot(
                    direction = WinRTProjectionCallSiteSlotDirection.IN,
                    recipe = WinRTProjectionCallSiteRecipe(
                        kind = WinRTProjectionCallSiteRecipeKind.VALUE,
                        abiCarriers = listOf(WinRTProjectionCallSiteAbiCarrier.INT32),
                        valueCarrier = WinRTProjectionCallSiteAbiCarrier.INT32,
                        typeSignature = "Int32",
                    ),
                ),
                WinRTProjectionCallSiteSlot(
                    direction = WinRTProjectionCallSiteSlotDirection.RETURN,
                    ownership = WinRTProjectionCallSiteOwnership.OWNED,
                    recipe = WinRTProjectionCallSiteRecipe(
                        kind = WinRTProjectionCallSiteRecipeKind.PROJECTION,
                        abiCarriers = listOf(WinRTProjectionCallSiteAbiCarrier.ADDRESS),
                        valueCarrier = WinRTProjectionCallSiteAbiCarrier.ADDRESS,
                        callables = WinRTProjectionCallSiteCallables(
                            ownerFqName = "$projectedResultName.Metadata",
                            fromAbi = fromAbi,
                        ),
                        children = listOf(
                            WinRTProjectionCallSiteRecipe(
                                kind = WinRTProjectionCallSiteRecipeKind.COM_REFERENCE,
                                abiCarriers = listOf(WinRTProjectionCallSiteAbiCarrier.ADDRESS),
                                valueCarrier = WinRTProjectionCallSiteAbiCarrier.ADDRESS,
                                referenceAccess = WinRTProjectionCallSiteReferenceAccess.PROJECTED_OBJECT,
                                typeSignature = typeSignature,
                            ),
                        ),
                        typeSignature = typeSignature,
                    ),
                ),
            ),
        )
        return KotlinTypedProjectionCallSitePlan(
            descriptor = descriptor,
            returnType = ClassName.bestGuess(projectedResultName),
            parameters = listOf(KotlinTypedProjectionCallSiteParameter(INT)),
        )
    }
}
