package io.github.composefluent.winrt.projections.generator

import io.github.composefluent.winrt.metadata.WinRTActivationShape
import io.github.composefluent.winrt.metadata.WinRTAvailabilityMetadata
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
import io.github.composefluent.winrt.metadata.WinRTTypeDeclarationDescriptor
import io.github.composefluent.winrt.metadata.WinRTTypeDefinition
import io.github.composefluent.winrt.metadata.WinRTTypeKind
import io.github.composefluent.winrt.metadata.WinRTEventDefinition
import io.github.composefluent.winrt.runtime.Guid
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.file.Files
import kotlin.io.path.isRegularFile

class KotlinProjectionExpectActualTest {
    @get:Rule
    val temporary = TemporaryFolder.builder().assureDeletion().build()

    @Test
    fun generated_output_audit_rejects_stale_fallbacks_registries_duplicates_and_size_growth() {
        val contract = WinRTTypeDefinition("Sample.Foundation", "IWidget", WinRTTypeKind.Interface,
            iid = Guid("11111111-2222-3333-4444-555555555553"),
            methods = listOf(
                WinRTMethodDefinition("GetBoxedCount", "Windows.Foundation.IReference<Int>", methodRowId = 6),
            ),
            events = listOf(eventWithAccessors("Changed", "Windows.Foundation.EventHandler<Int>", 7, 8)),
        )
        val model = modelOf(
            namespaceOf("Windows.Foundation",
                WinRTTypeDefinition("Windows.Foundation", "EventHandler", WinRTTypeKind.Delegate,
                    iid = Guid("11111111-2222-3333-4444-555555555551"),
                    genericParameterCount = 1,
                    methods = listOf(
                        WinRTMethodDefinition("Invoke", "Unit",
                            parameters = listOf(
                                WinRTParameterDefinition("sender", "System.Object"),
                                WinRTParameterDefinition("args", "T0"),
                            ),
                            methodRowId = 6,
                        ),
                    ),
                ),
                foundationInterface("IReference", "11111111-2222-3333-4444-555555555552", 1).copy(
                    properties = listOf(
                        WinRTPropertyDefinition("Value", "T0",
                            getterMethodName = "get_Value",
                            getterMethodRowId = 6,
                        ),
                    ),
                ),
            ),
            namespaceOf("Sample.Foundation",
                contract,
                WinRTTypeDefinition("Sample.Foundation", "Widget", WinRTTypeKind.RuntimeClass,
                    defaultInterfaceName = "Sample.Foundation.IWidget",
                    implementedInterfaces = listOf(
                        WinRTInterfaceImplementationDefinition("Sample.Foundation.IWidget", isDefault = true),
                    ),
                    methods = contract.methods,
                ),
            ),
        )

        val files = KotlinProjectionGenerator(emitSupportFiles = true).generate(model)

        assertGeneratedOutputAuditPasses(files)
    }

    @Test
    fun generator_can_emit_expect_common_and_jvm_actual_interface_slice() {
        val model = modelIn("Sample.Foundation",
            sampleWidgetInterface().copy(
                methods = listOf(
                    WinRTMethodDefinition("Rename", "String",
                        parameters = listOf(WinRTParameterDefinition("value", "String")),
                    ),
                    WinRTMethodDefinition("ReceiveNames", "Unit",
                        parameters = listOf(
                            WinRTParameterDefinition("names", "Array<String>", typeIsByRef = true, isOutParameter = true),
                        ),
                    ),
                ),
                properties = listOf(WinRTPropertyDefinition("Count", "Int", getterMethodName = "get_Count")),
            ),
        )

        val filesByPath = KotlinProjectionGenerator(
            generationLayout = KotlinProjectionGenerationLayout.ExpectActualJvm,
        ).generate(model).associateBy(KotlinProjectionFile::relativePath)

        val common = filesByPath.getValue("commonMain/kotlin/sample/foundation/IWidget.kt").contents
        val jvm = filesByPath.getValue("jvmMain/kotlin/sample/foundation/IWidget.kt").contents
        assertGeneratedProjectionSuppressions(common)
        assertGeneratedProjectionSuppressions(jvm)
        common.assertContainsAll(
            "@WinRTProjectedInterface", "public interface IWidget {",
            "public fun rename(`value`: String): String", "public fun receiveNames(): Array<String>",
            "public val count: Int",
        )
        common.assertExcludesAll(
            "WinRTManagedProjectionStateAccess", "public expect interface IWidget", "NativeProjection",
        )
        jvm.assertContainsAll(
            "internal object IWidgetJvmProjection",
            "fun wrap(instance: IUnknownReference): IWidget",
            "private class NativeProjection", "override fun receiveNames(): Array<String>",
            "return __winrtCallSiteResult",
        )
        jvm.assertExcludesAll("public actual interface IWidget")
        assertTrue(jvm, jvm.projectionCallSiteCount() > 0)
        jvm.assertCallSiteResult("Array<String>")
        listOf("JvmAbi", "FunctionDescriptor", "Linker.nativeLinker()", "ComVtableInvoker").forEach { forbidden ->
            assertFalse(jvm, jvm.contains(forbidden))
        }
    }

    @Test
    fun expect_actual_interface_slice_emits_jvm_event_surface() {
        assertInterfaceEventLifetime("Sample.Foundation", xaml = false)
        assertInterfaceEventLifetime("Microsoft.UI.Xaml.Controls", xaml = true)
        assertInterfaceEventLifetime("Windows.UI.Xaml.Controls", xaml = true)
    }

    @Test
    fun generator_does_not_emit_event_helpers_for_dependency_owned_types() {
        val model = modelIn("Sample.Foundation",
            WinRTTypeDefinition("Sample.Foundation", "WidgetChangedHandler", WinRTTypeKind.Delegate,
                iid = Guid("99999999-2222-3333-4444-555555555555"),
                methods = listOf(WinRTMethodDefinition(name = "Invoke", returnTypeName = "Unit")),
            ),
            sampleWidgetInterface().copy(
                methods = listOf(
                    WinRTMethodDefinition("add_Changed", "Windows.Foundation.EventRegistrationToken", parameters = listOf(WinRTParameterDefinition("handler", "Sample.Foundation.WidgetChangedHandler")), isSpecialName = true, methodRowId = 6),
                    WinRTMethodDefinition("remove_Changed", "Unit", parameters = listOf(WinRTParameterDefinition("token", "Windows.Foundation.EventRegistrationToken")), isSpecialName = true, methodRowId = 7),
                ),
                events = listOf(eventWithAccessors("Changed", "Sample.Foundation.WidgetChangedHandler", 6, 7)),
            ),
        )

        val files = KotlinProjectionGenerator(
            emitSupportFiles = true,
            suppressedProjectionTypeNames = setOf(
                "Sample.Foundation.WidgetChangedHandler",
                "Sample.Foundation.IWidget",
            ),
        ).generate(model)

        assertFalse(files.any { file -> file.relativePath.contains("/WinRTEventProjectionHelper_") })
        assertFalse(files.any { file -> file.contents.contains("internal class _EventSource_") })
    }

    @Test
    fun expect_actual_interface_slice_falls_back_for_missing_event_remove_accessor() {
        val namespace = namespaceOf("Sample.Foundation",
            WinRTTypeDefinition("Sample.Foundation", "WidgetChangedHandler", WinRTTypeKind.Delegate,
                iid = Guid("99999999-2222-3333-4444-555555555555"),
                methods = listOf(WinRTMethodDefinition(name = "Invoke", returnTypeName = "Unit")),
            ),
            sampleWidgetInterface().copy(
                methods = listOf(
                    WinRTMethodDefinition("add_Changed", "Windows.Foundation.EventRegistrationToken",
                        parameters = listOf(WinRTParameterDefinition("handler", "Sample.Foundation.WidgetChangedHandler")),
                        isSpecialName = true,
                        methodRowId = 6,
                    ),
                ),
                events = listOf(
                    WinRTEventDefinition(
                        name = "Changed",
                        delegateTypeName = "Sample.Foundation.WidgetChangedHandler",
                        addMethodName = "add_Changed",
                        addMethodRowId = 6,
                    ),
                ),
            ),
        )
        val typesByQualifiedName = namespace.types.associateBy { it.qualifiedName }
        val interfaceIidsByName = namespace.types.associate { it.qualifiedName to it.iid }
        val plan = KotlinProjectionPlanner()
            .planNamespace(namespace, interfaceIidsByName, typesByQualifiedName)
            .single { it.type.qualifiedName == "Sample.Foundation.IWidget" }
        val filesByPath = KotlinExpectActualProjectionRenderer(KotlinProjectionRenderer())
            .render(plan)
            .associateBy(KotlinProjectionFile::relativePath)

        assertTrue(filesByPath.containsKey("commonMain/kotlin/sample/foundation/IWidget.kt"))
        assertFalse(filesByPath.containsKey("jvmMain/kotlin/sample/foundation/IWidget.kt"))
        assertFalse(plan.instanceMemberBindings.any { binding -> binding.bindingName.contains("Changed") })
        assertTrue(filesByPath.getValue("commonMain/kotlin/sample/foundation/IWidget.kt").contents.contains("public interface IWidget"))
    }

    @Test
    fun expect_actual_interface_slice_falls_back_for_invalid_event_accessors() {
        val namespace = namespaceOf("Sample.Foundation",
            WinRTTypeDefinition("Sample.Foundation", "WidgetChangedHandler", WinRTTypeKind.Delegate,
                iid = Guid("99999999-2222-3333-4444-555555555555"),
                methods = listOf(WinRTMethodDefinition(name = "Invoke", returnTypeName = "Unit")),
            ),
            sampleWidgetInterface().copy(
                methods = listOf(
                    WinRTMethodDefinition("add_Changed", "Windows.Foundation.EventRegistrationToken",
                        parameters = listOf(WinRTParameterDefinition("handler", "Sample.Foundation.WidgetChangedHandler")),
                        isSpecialName = true,
                        methodRowId = 6,
                    ),
                    WinRTMethodDefinition("remove_Changed", "Unit",
                        parameters = listOf(WinRTParameterDefinition("token", "Windows.Foundation.EventRegistrationToken")),
                        isSpecialName = true,
                        methodRowId = 7,
                    ),
                ),
                events = listOf(
                    WinRTEventDefinition(
                        name = "Changed",
                        delegateTypeName = "Sample.Foundation.WidgetChangedHandler",
                        addMethodName = "add_Changed",
                        removeMethodName = "remove_Changed",
                        addMethodRowId = 6,
                        removeMethodRowId = 7,
                        hasValidAccessors = false,
                    ),
                ),
            ),
        )
        val typesByQualifiedName = namespace.types.associateBy { it.qualifiedName }
        val interfaceIidsByName = namespace.types.associate { it.qualifiedName to it.iid }
        val plan = KotlinProjectionPlanner()
            .planNamespace(namespace, interfaceIidsByName, typesByQualifiedName)
            .single { it.type.qualifiedName == "Sample.Foundation.IWidget" }
        val filesByPath = KotlinExpectActualProjectionRenderer(KotlinProjectionRenderer())
            .render(plan)
            .associateBy(KotlinProjectionFile::relativePath)

        assertTrue(filesByPath.containsKey("commonMain/kotlin/sample/foundation/IWidget.kt"))
        assertFalse(filesByPath.containsKey("jvmMain/kotlin/sample/foundation/IWidget.kt"))
        assertTrue(filesByPath.getValue("commonMain/kotlin/sample/foundation/IWidget.kt").contents.contains("public interface IWidget"))
    }

    @Test
    fun interface_native_projection_falls_back_for_invalid_property_accessors() {
        val namespace = namespaceOf("Sample.Foundation",
            sampleWidgetInterface().copy(
                properties = listOf(
                    WinRTPropertyDefinition("Title", "String",
                        getterMethodName = "get_Title",
                        getterMethodRowId = 6,
                        hasValidAccessors = false,
                    ),
                ),
            ),
        )
        val typesByQualifiedName = namespace.types.associateBy { it.qualifiedName }
        val interfaceIidsByName = namespace.types.associate { it.qualifiedName to it.iid }
        val plan = KotlinProjectionPlanner()
            .planNamespace(namespace, interfaceIidsByName, typesByQualifiedName)
            .single { it.type.qualifiedName == "Sample.Foundation.IWidget" }
        val renderer = KotlinProjectionRenderer()
        val filesByPath = KotlinExpectActualProjectionRenderer(renderer)
            .render(plan)
            .associateBy(KotlinProjectionFile::relativePath)

        assertFalse(renderer.canRenderInterfaceProxy(plan))
        assertTrue(filesByPath.containsKey("commonMain/kotlin/sample/foundation/IWidget.kt"))
        assertFalse(filesByPath.containsKey("jvmMain/kotlin/sample/foundation/IWidget.kt"))
        assertTrue(filesByPath.getValue("commonMain/kotlin/sample/foundation/IWidget.kt").contents.contains("public interface IWidget"))
    }

    @Test
    fun expect_actual_interface_slice_emits_row_id_only_property_accessors() {
        val model = modelIn("Sample.Foundation",
            sampleWidgetInterface().copy(
                properties = listOf(
                    WinRTPropertyDefinition("Title", "String",
                        getterMethodRowId = 6,
                        setterMethodRowId = 7,
                    ),
                ),
            ),
        )

        val filesByPath = KotlinProjectionGenerator(
            generationLayout = KotlinProjectionGenerationLayout.ExpectActualJvm,
        ).generate(model).associateBy(KotlinProjectionFile::relativePath)

        val common = filesByPath.getValue("commonMain/kotlin/sample/foundation/IWidget.kt").contents
        val jvm = filesByPath.getValue("jvmMain/kotlin/sample/foundation/IWidget.kt").contents
        common.assertContainsAll(
            "public var title: String", "const val TITLE_GETTER_SLOT: Int = 6",
            "const val TITLE_SETTER_SLOT: Int = 7",
        )
        jvm.assertContainsAll(
            "override var title: String", "IWidget.Metadata.TITLE_GETTER_SLOT",
            "IWidget.Metadata.TITLE_SETTER_SLOT",
        )
        assertTrue(jvm, jvm.contains("WinRTProjectionIntrinsic.getString(") || jvm.contains("JvmAbi.invoke_"))
        assertFalse(jvm, jvm.contains("ComVtableInvoker"))
    }

    @Test
    fun expect_actual_interface_slice_emits_jvm_projected_interface_abi_calls() {
        val model = modelIn("Sample.Foundation",
            sampleInterface("IChild", "22222222-2222-3333-4444-555555555555"),
            sampleInterface("IBase", "22222222-2222-3333-4444-555555555556").copy(
                methods = listOf(WinRTMethodDefinition("Reset", "Unit", methodRowId = 10)),
            ),
            sampleWidgetInterface().copy(
                implementedInterfaces = listOf(WinRTInterfaceImplementationDefinition("IBase")),
                methods = listOf(
                    WinRTMethodDefinition("GetChild", "IChild"),
                    WinRTMethodDefinition("SetChild", "Unit",
                        parameters = listOf(WinRTParameterDefinition("child", "IChild")),
                    ),
                ),
                properties = listOf(
                    WinRTPropertyDefinition("Child", "IChild",
                        getterMethodName = "get_Child",
                        setterMethodName = "put_Child",
                    ),
                ),
            ),
        )

        val filesByPath = KotlinProjectionGenerator(
            generationLayout = KotlinProjectionGenerationLayout.ExpectActualJvm,
        ).generate(model).associateBy(KotlinProjectionFile::relativePath)

        val common = filesByPath.getValue("commonMain/kotlin/sample/foundation/IWidget.kt").contents
        val jvm = filesByPath.getValue("jvmMain/kotlin/sample/foundation/IWidget.kt").contents
        common.assertContainsAll(
            "public fun getChild(): IChild", "public fun setChild(child: IChild)", "public var child: IChild",
        )
        assertTrue(jvm, jvm.projectionCallSiteCount() > 0)
        jvm.assertContainsAll("val __winrtCallSiteResult: IChild", "val __winrtCallSiteArgument2: IChild")
        val moduleCodec = filesByPath.values
            .single { file -> file.relativePath.endsWith("/WinRTModulePlatformAbiCall.kt") }
            .contents
        moduleCodec.assertContainsAll(
            "@WinRTProjectionAbiType(",
            "kind = WinRTProjectionAbiTypeKind.COM_REFERENCE",
            "@WinRTProjectionAbiCodec(", "IChildJvmProjection.wrap",
        )
        moduleCodec.assertExcludesAll("internal object AbiType_")
        jvm.assertContainsAll("override fun reset()", "IBase.Metadata.RESET_SLOT")
        jvm.assertExcludesAll("IChild.Metadata.wrap")
        listOf("JvmAbi", "FunctionDescriptor", "ComVtableInvoker").forEach { forbidden ->
            assertFalse(jvm, jvm.contains(forbidden))
        }
    }

    @Test
    fun runtime_class_default_members_use_the_existing_abi_reference_in_single_source_layout() {
        // CsWinRT code_writers.h write_class_method/write_property call the existing object reference.
        val contract = WinRTTypeDefinition("Sample.Foundation", "IWidget", WinRTTypeKind.Interface,
            iid = Guid("11111111-2222-3333-4444-555555555555"),
            methods = listOf(
                WinRTMethodDefinition("Rename", "Unit",
                    parameters = listOf(WinRTParameterDefinition("value", "String")),
                    methodRowId = 6,
                ),
            ),
            properties = listOf(
                WinRTPropertyDefinition("Title", "String",
                    getterMethodName = "get_Title",
                    setterMethodName = "put_Title",
                    getterMethodRowId = 7,
                    setterMethodRowId = 8,
                ),
            ),
        )
        val model = widgetWithDefaultMembers(contract)

        val filesByPath = KotlinProjectionGenerator().generate(model).associateBy(KotlinProjectionFile::relativePath)
        val widget = filesByPath.getValue("sample/foundation/Widget.kt").contents

        widget.assertContainsAll("WinRTObjectBase<IInspectableReference>(_inner, Metadata.TYPE_HANDLE),\n    IWidget {")
        widget.assertExcludesAll("_iWidgetProjection", "by lazy")
        assertTrue(widget, widget.normalizedSource().contains("WinRTProjectionIntrinsic.getString( _defaultInterface, 7,"))
        assertTrue(widget, widget.normalizedSource().contains("WinRTProjectionIntrinsic.setString( _defaultInterface, 8, value,"))
        assertTrue(widget, widget.normalizedSource().contains("WinRTProjectionIntrinsic.setString( _defaultInterface, 6, value,"))
        widget.assertContainsAll("override fun rename(`value`: String)", "override var title: String")
        widget.assertExcludesAll("ComVtableInvoker", "PlatformAbi.confinedScope")
    }

    @Test
    fun expect_actual_interface_native_projection_implements_inherited_interface_members() {
        val model = inheritedWidgetModel(redeclareBase = false)

        val filesByPath = KotlinProjectionGenerator(
            generationLayout = KotlinProjectionGenerationLayout.ExpectActualJvm,
        ).generate(model).associateBy(KotlinProjectionFile::relativePath)

        val common = filesByPath.getValue("commonMain/kotlin/sample/foundation/IWidget.kt").contents
        val jvm = filesByPath.getValue("jvmMain/kotlin/sample/foundation/IWidget.kt").contents
        common.assertContainsAll("public interface IWidget : IWidgetBase")
        common.assertExcludesAll("public expect interface IWidget")
        jvm.assertContainsAll(
            "private var _iWidgetBaseCache:", "override fun reset()", "IWidgetBase.Metadata.RESET_SLOT",
            "override val count: Int", "IWidgetBase.Metadata.COUNT_GETTER_SLOT",
            "override fun rename(`value`: String): String", "IWidget.Metadata.RENAME_SLOT",
        )
        jvm.assertExcludesAll("_defaultInterface")
        assertTrue(jvm, jvm.projectionCallSiteCount() > 0)
        listOf("JvmAbi", "FunctionDescriptor", "ComVtableInvoker").forEach { forbidden ->
            assertFalse(jvm, jvm.contains(forbidden))
        }
    }

    @Test
    fun expect_actual_interface_native_projection_deduplicates_redeclared_inherited_members() {
        val model = inheritedWidgetModel(redeclareBase = true)

        val jvm = KotlinProjectionGenerator(
            generationLayout = KotlinProjectionGenerationLayout.ExpectActualJvm,
        ).generate(model)
            .single { it.relativePath == "jvmMain/kotlin/sample/foundation/IWidget.kt" }
            .contents

        assertEquals(1, "override fun reset\\(\\)".toRegex().findAll(jvm).count())
        assertEquals(1, "override val count: Int".toRegex().findAll(jvm).count())
        jvm.assertContainsAll("IWidgetBase.Metadata.RESET_SLOT", "IWidgetBase.Metadata.COUNT_GETTER_SLOT")
        jvm.assertExcludesAll(
            "slot =\n          IWidget.Metadata.RESET_SLOT",
            "slot =\n          IWidget.Metadata.COUNT_GETTER_SLOT",
        )
    }

    @Test
    fun expect_actual_interface_slice_falls_back_for_conflicting_inherited_noexception_shape() {
        val model = modelIn("Sample.Foundation",
            sampleInterface("IRetryingWidget", "11111111-2222-3333-4444-555555555555").copy(
                methods = listOf(WinRTMethodDefinition("TryRefresh", "Boolean", isNoException = true)),
                properties = listOf(
                    WinRTPropertyDefinition("Status", "Int",
                        getterMethodName = "get_Status",
                        isNoException = true,
                    ),
                ),
            ),
            sampleInterface("IThrowingWidget", "22222222-2222-3333-4444-555555555555").copy(
                methods = listOf(WinRTMethodDefinition("TryRefresh", "Boolean", isNoException = false)),
                properties = listOf(
                    WinRTPropertyDefinition("Status", "Int",
                        getterMethodName = "get_Status",
                        isNoException = false,
                    ),
                ),
            ),
            sampleWidgetInterface("33333333-2222-3333-4444-555555555555").copy(
                implementedInterfaces = listOf(
                    WinRTInterfaceImplementationDefinition("Sample.Foundation.IRetryingWidget"),
                    WinRTInterfaceImplementationDefinition("Sample.Foundation.IThrowingWidget"),
                ),
            ),
        )

        val filesByPath = KotlinProjectionGenerator(
            generationLayout = KotlinProjectionGenerationLayout.ExpectActualJvm,
        ).generate(model).associateBy(KotlinProjectionFile::relativePath)

        assertTrue(filesByPath.containsKey("commonMain/kotlin/sample/foundation/IRetryingWidget.kt"))
        assertTrue(filesByPath.containsKey("jvmMain/kotlin/sample/foundation/IRetryingWidget.kt"))
        assertTrue(filesByPath.containsKey("commonMain/kotlin/sample/foundation/IWidget.kt"))
        assertFalse(filesByPath.containsKey("jvmMain/kotlin/sample/foundation/IWidget.kt"))
        assertTrue(filesByPath.getValue("commonMain/kotlin/sample/foundation/IWidget.kt").contents.contains("public interface IWidget"))
    }

    @Test
    fun expect_actual_interface_slice_fails_closed_when_abi_call_plan_is_unavailable() {
        val model = modelIn("Sample.Foundation",
            sampleWidgetInterface().copy(
                methods = listOf(
                    WinRTMethodDefinition("Accept", "Unit",
                        parameters = listOf(WinRTParameterDefinition("value", "Sample.Foundation.MissingType")),
                    ),
                ),
            ),
        )

        val failure = runCatching {
            KotlinProjectionGenerator(
                generationLayout = KotlinProjectionGenerationLayout.ExpectActualJvm,
            ).generate(model)
        }.exceptionOrNull()

        assertNotNull(failure)
        assertTrue(
            failure?.message.orEmpty(),
            failure?.message.orEmpty().contains(
                "WinMD call-site type 'Sample.Foundation.MissingType' has no ABI recipe.",
            ),
        )
    }

    @Test
    fun expect_actual_interface_slice_emits_descriptor_calls_for_async_and_collection_shapes() {
        val model = modelIn("Sample.Foundation",
            sampleWidgetInterface().copy(
                methods = listOf(
                    WinRTMethodDefinition("RefreshAsync", "Windows.Foundation.IAsyncAction"),
                    WinRTMethodDefinition("GetNames", "Windows.Foundation.Collections.IVectorView<String>"),
                ),
            ),
        )

        val filesByPath = KotlinProjectionGenerator(
            generationLayout = KotlinProjectionGenerationLayout.ExpectActualJvm,
        ).generate(model).associateBy(KotlinProjectionFile::relativePath)

        assertTrue(filesByPath.containsKey("commonMain/kotlin/sample/foundation/IWidget.kt"))
        assertTrue(filesByPath.containsKey("jvmMain/kotlin/sample/foundation/IWidget.kt"))
        val common = filesByPath.getValue("commonMain/kotlin/sample/foundation/IWidget.kt").contents
        val jvm = filesByPath.getValue("jvmMain/kotlin/sample/foundation/IWidget.kt").contents
        common.assertContainsAll("public interface IWidget")
        common.assertExcludesAll("public expect interface IWidget")
        assertTrue(jvm, jvm.projectionCallSiteCount() >= 2)
        jvm.assertContainsAll(
            "val __winrtCallSiteResult: WinRTAsyncActionReference",
            "val __winrtCallSiteResult: List<String>",
        )
        listOf("JvmAbi", "FunctionDescriptor", "ComVtableInvoker").forEach { forbidden ->
            assertFalse(jvm, jvm.contains(forbidden))
        }
    }

    @Test
    fun expect_actual_interface_slice_falls_back_for_static_events() {
        val model = modelIn("Sample.Foundation",
            WinRTTypeDefinition("Sample.Foundation", "WidgetChangedHandler", WinRTTypeKind.Delegate,
                iid = Guid("99999999-2222-3333-4444-555555555555"),
                methods = listOf(WinRTMethodDefinition(name = "Invoke", returnTypeName = "Unit")),
            ),
            sampleWidgetInterface().copy(
                events = listOf(
                    eventWithAccessors("Changed", "Sample.Foundation.WidgetChangedHandler", 6, 7, isStatic = true),
                ),
            ),
        )

        val filesByPath = KotlinProjectionGenerator(
            generationLayout = KotlinProjectionGenerationLayout.ExpectActualJvm,
        ).generate(model).associateBy(KotlinProjectionFile::relativePath)

        assertTrue(filesByPath.containsKey("commonMain/kotlin/sample/foundation/IWidget.kt"))
        assertFalse(filesByPath.containsKey("jvmMain/kotlin/sample/foundation/IWidget.kt"))
        assertTrue(filesByPath.getValue("commonMain/kotlin/sample/foundation/IWidget.kt").contents.contains("public interface IWidget"))
    }

    @Test
    fun expect_actual_interface_slice_falls_back_for_static_members() {
        val model = modelIn("Sample.Foundation",
            sampleWidgetInterface().copy(
                methods = listOf(WinRTMethodDefinition("Create", "String", isStatic = true)),
                properties = listOf(
                    WinRTPropertyDefinition("Version", "Int",
                        isStatic = true,
                        getterMethodName = "get_Version",
                    ),
                ),
            ),
        )

        val filesByPath = KotlinProjectionGenerator(
            generationLayout = KotlinProjectionGenerationLayout.ExpectActualJvm,
        ).generate(model).associateBy(KotlinProjectionFile::relativePath)

        assertTrue(filesByPath.containsKey("commonMain/kotlin/sample/foundation/IWidget.kt"))
        assertFalse(filesByPath.containsKey("jvmMain/kotlin/sample/foundation/IWidget.kt"))
        assertTrue(filesByPath.getValue("commonMain/kotlin/sample/foundation/IWidget.kt").contents.contains("public interface IWidget"))
    }

    @Test
    fun expect_actual_interface_slice_falls_back_for_setter_only_properties() {
        val model = modelIn("Sample.Foundation",
            sampleWidgetInterface().copy(
                properties = listOf(WinRTPropertyDefinition("Name", "String", setterMethodName = "put_Name")),
            ),
        )

        val filesByPath = KotlinProjectionGenerator(
            generationLayout = KotlinProjectionGenerationLayout.ExpectActualJvm,
        ).generate(model).associateBy(KotlinProjectionFile::relativePath)

        assertTrue(filesByPath.containsKey("commonMain/kotlin/sample/foundation/IWidget.kt"))
        assertFalse(filesByPath.containsKey("jvmMain/kotlin/sample/foundation/IWidget.kt"))
        assertTrue(filesByPath.getValue("commonMain/kotlin/sample/foundation/IWidget.kt").contents.contains("public interface IWidget"))
    }

    @Test
    fun only_xaml_dependency_object_roots_enroll_an_owned_wrapper_in_both_layouts() {
        for (namespace in listOf("Microsoft.UI.Xaml", "Windows.UI.Xaml", "Sample.Other")) {
            val iid = Guid("11111111-2222-3333-4444-555555555555")
            val contract = WinRTTypeDefinition(
                namespace = namespace,
                name = "IDependencyObject",
                kind = WinRTTypeKind.Interface,
                iid = iid,
            )
            val root = WinRTTypeDefinition(
                namespace = namespace,
                name = "DependencyObject",
                kind = WinRTTypeKind.RuntimeClass,
                defaultInterfaceName = contract.qualifiedName,
                implementedInterfaces = listOf(WinRTInterfaceImplementationDefinition(contract.qualifiedName, isDefault = true)),
            )
            val model = WinRTMetadataModel(namespaces = listOf(WinRTNamespace(namespace, listOf(contract, root))))
            val file = namespace.lowercase().replace('.', '/') + "/DependencyObject.kt"
            val flat = KotlinProjectionGenerator().generate(model)
            val split = KotlinProjectionGenerator(generationLayout = KotlinProjectionGenerationLayout.ExpectActualJvm)
                .generate(model)
            val hook = "trackOwnedXamlReference("
            assertFalse(split.single { it.relativePath == "commonMain/kotlin/$file" }.contents.contains(hook))
            for (source in listOf(
                flat.single { it.relativePath.endsWith(file) }.contents,
                split.single { it.relativePath == "jvmMain/kotlin/$file" }.contents,
            )) {
                val xaml = namespace != "Sample.Other"
                assertEquals(source, if (xaml) 1 else 0, source.split(hook).size - 1)
                assertEquals(source, xaml, source.contains("@OptIn(InternalWinRTApi::class)"))
            }
        }
    }

    @Test
    fun generator_can_emit_expect_common_and_jvm_actual_runtime_class_slice() {
        val model = modelIn("Sample.Foundation",
            sampleWidgetInterface().copy(
                methods = listOf(
                    WinRTMethodDefinition("Rename", "String",
                        parameters = listOf(WinRTParameterDefinition("value", "String")),
                    ),
                ),
                properties = listOf(WinRTPropertyDefinition("Count", "Int", getterMethodName = "get_Count")),
            ),
            WinRTTypeDefinition("Sample.Foundation", "Widget", WinRTTypeKind.RuntimeClass,
                baseTypeName = "Object",
                defaultInterfaceName = "Sample.Foundation.IWidget",
                implementedInterfaces = listOf(
                    WinRTInterfaceImplementationDefinition("Sample.Foundation.IWidget", isDefault = true),
                ),
            ),
        )

        val filesByPath = KotlinProjectionGenerator(
            generationLayout = KotlinProjectionGenerationLayout.ExpectActualJvm,
        ).generate(model).associateBy(KotlinProjectionFile::relativePath)

        val common = filesByPath.getValue("commonMain/kotlin/sample/foundation/Widget.kt").contents
        val jvm = filesByPath.getValue("jvmMain/kotlin/sample/foundation/Widget.kt").contents
        val interfaceJvm = filesByPath.getValue("jvmMain/kotlin/sample/foundation/IWidget.kt").contents
        common.assertContainsAll(
            "public expect class Widget protected constructor(",
            ") : IWidget,\n    IWinRTObject",
        )
        common.assertExcludesAll("ComVtableInvoker")
        jvm.assertContainsAll(
            "public actual class Widget protected actual constructor(",
            "WinRTObjectBase<IInspectableReference>(_inner, Metadata.TYPE_HANDLE)",
            "IWidget by IWidgetJvmProjection.wrap(Metadata.acquireInterface(nativeObject,",
        )
        jvm.assertExcludesAll(
            "override val primaryTypeHandle",
            "private val _iWidget: IWidget by lazy(LazyThreadSafetyMode.PUBLICATION)",
            "override fun rename(`value`: String): String", "override val count: Int",
            "ComVtableInvoker.invokeArgs",
        )
        assertTrue(interfaceJvm, interfaceJvm.projectionCallSiteCount() > 0)
        listOf("JvmAbi", "FunctionDescriptor", "ComVtableInvoker").forEach { forbidden ->
            assertFalse(interfaceJvm, interfaceJvm.contains(forbidden))
        }

        // CsWinRT sealed callbacks publish identity outside the wrapper constructor.
        val sealedModel = model.copy(namespaces = model.namespaces.map { namespace ->
            namespace.copy(types = namespace.types.map { type ->
                if (type.kind == WinRTTypeKind.RuntimeClass) type.copy(isSealedType = true) else type
            })
        })
        val sealedFiles = KotlinProjectionGenerator(
            generationLayout = KotlinProjectionGenerationLayout.ExpectActualJvm,
        ).generate(sealedModel).associateBy(KotlinProjectionFile::relativePath)
        val sealedCommon = sealedFiles.getValue("commonMain/kotlin/sample/foundation/Widget.kt").contents
        val sealedJvm = sealedFiles.getValue("jvmMain/kotlin/sample/foundation/Widget.kt").contents.replace(Regex("\\s+"), " ")
        assertTrue(sealedCommon, sealedCommon.contains("public expect class Widget internal constructor("))
        sealedJvm.assertContainsAll(
            "public actual class Widget private constructor(",
            "internal actual constructor(_inner: IInspectableReference, __winrtWrapper: Unit) : this(_inner, true)",
            "if (__winrtRegisterIdentity)",
            "ComWrappersSupport.wrapGeneratedSealedRuntimeClass(instance, Widget::class)",
            "Widget(reference, false)",
            "registerSealedRuntimeClassFactory(TYPE_HANDLE,",
            "Widget(instance, registerIdentity)",
        )
        assertTrue(jvm, jvm.contains("registerRuntimeClassFactory(TYPE_NAME)"))
    }

    @Test
    fun expect_actual_runtime_class_slice_uses_public_interface_setters_for_forwarded_properties() {
        val model = modelIn("Sample.Foundation",
            sampleInterface("IKeyboardAccelerator", "11111111-2222-3333-4444-555555555561").copy(
                properties = listOf(
                    WinRTPropertyDefinition("Modifiers", "Windows.System.VirtualKeyModifiers",
                        getterMethodName = "get_Modifiers",
                        setterMethodName = "set_Modifiers",
                    ),
                ),
            ),
            WinRTTypeDefinition("Sample.Foundation", "KeyboardAccelerator", WinRTTypeKind.RuntimeClass,
                baseTypeName = "Object",
                defaultInterfaceName = "Sample.Foundation.IKeyboardAccelerator",
                implementedInterfaces = listOf(
                    WinRTInterfaceImplementationDefinition("Sample.Foundation.IKeyboardAccelerator", isDefault = true),
                ),
                properties = listOf(
                    WinRTPropertyDefinition("Modifiers", "Windows.System.VirtualKeyModifiers",
                        getterMethodName = "get_Modifiers",
                    ),
                ),
            ),
            WinRTTypeDefinition("Windows.System", "VirtualKeyModifiers", WinRTTypeKind.Enum,
                enumUnderlyingType = WinRTIntegralType.UInt32,
                enumMembers = listOf(
                    WinRTEnumMemberDefinition("None", 0u),
                    WinRTEnumMemberDefinition("Control", 1u),
                    WinRTEnumMemberDefinition("Shift", 2u),
                ),
                customAttributes = listOf(WinRTCustomAttributeDefinition("System.FlagsAttribute")),
            ),
        )

        val filesByPath = KotlinProjectionGenerator(
            generationLayout = KotlinProjectionGenerationLayout.ExpectActualJvm,
        ).generate(model).associateBy(KotlinProjectionFile::relativePath)

        val common = filesByPath.getValue("commonMain/kotlin/sample/foundation/KeyboardAccelerator.kt").contents
        val jvm = filesByPath.getValue("jvmMain/kotlin/sample/foundation/KeyboardAccelerator.kt").contents
        common.assertContainsAll(
            "public expect class KeyboardAccelerator protected constructor(",
            "IKeyboardAccelerator",
        )
        jvm.assertContainsAll(
            "IKeyboardAccelerator by",
            "IKeyboardAcceleratorJvmProjection.wrap(Metadata.acquireInterface(nativeObject,",
        )
        jvm.assertExcludesAll("override val modifiers", "override var modifiers")
    }

    @Test
    fun nullable_struct_property_setter_uses_full_struct_signature_for_reference_iid() {
        val model = modelOf(
            namespaceOf("Windows.Foundation",
                foundationInterface("IReference", "61C17706-2D65-11E0-9AE8-D48564015472").copy(
                    genericParameters = listOf(WinRTGenericParameterDefinition("T", 0)),
                ),
                WinRTTypeDefinition("Windows.Foundation", "Point", WinRTTypeKind.Struct,
                    fields = listOf(WinRTFieldDefinition("X", "Single"), WinRTFieldDefinition("Y", "Single")),
                ),
            ),
            namespaceOf("Microsoft.UI.Xaml.Controls.Primitives",
                WinRTTypeDefinition("Microsoft.UI.Xaml.Controls.Primitives", "IFlyoutShowOptions", WinRTTypeKind.Interface,
                    iid = Guid("11111111-2222-3333-4444-555555555581"),
                    properties = listOf(
                        WinRTPropertyDefinition("Position", "Windows.Foundation.IReference<Windows.Foundation.Point>",
                            getterMethodName = "get_Position",
                            setterMethodName = "set_Position",
                        ),
                    ),
                ),
                WinRTTypeDefinition("Microsoft.UI.Xaml.Controls.Primitives", "FlyoutShowOptions", WinRTTypeKind.RuntimeClass,
                    baseTypeName = "Object",
                    defaultInterfaceName = "Microsoft.UI.Xaml.Controls.Primitives.IFlyoutShowOptions",
                    implementedInterfaces = listOf(
                        WinRTInterfaceImplementationDefinition("Microsoft.UI.Xaml.Controls.Primitives.IFlyoutShowOptions", isDefault = true),
                    ),
                ),
            ),
        )

        val typesByQualifiedName = model.namespaces
            .flatMap(WinRTNamespace::types)
            .associateBy(WinRTTypeDefinition::qualifiedName)
        val referencePointBinding = KotlinProjectionPlanner().classifyAbiTypeBinding(
            typeName = "Windows.Foundation.IReference<Windows.Foundation.Point>",
            currentNamespace = "Microsoft.UI.Xaml.Controls.Primitives",
            typesByQualifiedName = typesByQualifiedName,
        )
        val options = KotlinProjectionRenderer().renderBoundProperty(
            plan = KotlinTypeProjectionPlan(
                type = typesByQualifiedName.getValue("Microsoft.UI.Xaml.Controls.Primitives.FlyoutShowOptions"),
                packageName = "microsoft.ui.xaml.controls.primitives",
                relativePath = "microsoft/ui/xaml/controls/primitives/FlyoutShowOptions.kt",
                declarationKind = KotlinProjectionDeclarationKind.Class,
                typeDeclarationDescriptor = WinRTTypeDeclarationDescriptor(
                    typeName = "Microsoft.UI.Xaml.Controls.Primitives.FlyoutShowOptions",
                    declarationKind = WinRTTypeKind.RuntimeClass,
                    writesProjectedDeclaration = true,
                    writesAbiDeclaration = true,
                    writesWrapperDeclaration = true,
                    writesImplementationClass = false,
                    writesHelperClass = true,
                    netStandardBranch = false,
                ),
                typesByQualifiedName = typesByQualifiedName,
                instanceMemberBindings = listOf(
                    KotlinProjectionInstanceMemberBinding(
                        bindingName = "POSITION_GETTER_SLOT",
                        ownerInterfaceQualifiedName = "Microsoft.UI.Xaml.Controls.Primitives.IFlyoutShowOptions",
                        ownerCachePropertyName = "_defaultInterface",
                        slotInterfaceQualifiedName = "Microsoft.UI.Xaml.Controls.Primitives.IFlyoutShowOptions",
                        slotConstantName = "POSITION_GETTER_SLOT",
                        slot = 6,
                        returnBinding = referencePointBinding,
                    ),
                    KotlinProjectionInstanceMemberBinding(
                        bindingName = "POSITION_SETTER_SLOT",
                        ownerInterfaceQualifiedName = "Microsoft.UI.Xaml.Controls.Primitives.IFlyoutShowOptions",
                        ownerCachePropertyName = "_defaultInterface",
                        slotInterfaceQualifiedName = "Microsoft.UI.Xaml.Controls.Primitives.IFlyoutShowOptions",
                        slotConstantName = "POSITION_SETTER_SLOT",
                        slot = 7,
                        returnBinding = KotlinProjectionAbiTypeBinding(KotlinProjectionAbiValueKind.Unit, "Unit"),
                        parameterBindings = listOf(KotlinProjectionAbiParameterBinding("value", referencePointBinding)),
                    ),
                ),
            ),
            property = typesByQualifiedName
                .getValue("Microsoft.UI.Xaml.Controls.Primitives.IFlyoutShowOptions")
                .properties
                .single { it.name == "Position" },
        ).toString()

        assertTrue(options, options.projectionCallSiteCount() == 2)
        options.assertContainsAll(
            "val __winrtCallSiteResult: windows.foundation.Point?",
            "val __winrtCallSiteArgument2: windows.foundation.Point?",
        )
        options.assertExcludesAll("struct(Windows.Foundation.Point)")
    }

    @Test
    fun only_sealed_agile_parameterless_activation_with_a_default_int_getter_allows_scoped_identity() {
        fun project(typeName: String = "Int", agile: Long? = 2L, sealed: Boolean = true, activate: Boolean = true): String {
            val model = keywordPackagePropertyModel(typeName)
            val namespace = model.namespaces.single()
            val generated = namespace.types.map {
                if (it.name != "AppInfo") it else it.copy(
                    isSealedType = sealed,
                    availability = WinRTAvailabilityMetadata(marshalingBehavior = agile),
                    activation = WinRTActivationShape(isActivatable = activate),
                )
            }
            return KotlinProjectionGenerator().generate(model.copy(namespaces = listOf(namespace.copy(types = generated))))
                .single { it.relativePath.endsWith("/AppInfo.kt") }.contents
        }

        val source = project().replace(Regex("\\s+"), " ")
        source.assertContainsAll(
            "@WinRTActivationInt32Getter", "internal fun __winrtActivateUnpublished()",
            "AppInfo(reference, false)",
            "this(null, true, 0L, false, ActivationFactory._activationFactory)",
            "AppInfo(null, false, 0L, false, _activationFactory)",
        )
        for (ordinary in listOf(project(agile = null), project(agile = 3L), project("Boolean"),
            project(sealed = false), project(activate = false))) {
            ordinary.assertExcludesAll("WinRTActivationInt32Getter", "__winrtActivateUnpublished")
        }
    }

    @Test
    fun generator_escapes_keyword_property_access_in_single_source_runtime_class_forwarders() {
        val original = keywordPackagePropertyModel(propertyTypeName = "Int")
        val namespace = original.namespaces.single()
        val defaultType = namespace.types.first().copy(
            name = "IAppInfoDefault", properties = emptyList(),
            iid = Guid("11111111-2222-3333-4444-555555555598"),
        )
        val types = namespace.types.map { type ->
            if (type.name != "AppInfo") type else type.copy(
                defaultInterfaceName = defaultType.qualifiedName,
                implementedInterfaces = listOf(
                    WinRTInterfaceImplementationDefinition(defaultType.qualifiedName, isDefault = true),
                    WinRTInterfaceImplementationDefinition("Windows.ApplicationModel.IAppInfo"),
                ),
            )
        } + defaultType
        val model = original.copy(namespaces = listOf(namespace.copy(types = types)))

        fun classSource(model: WinRTMetadataModel): String = KotlinProjectionGenerator().generate(model)
            .single { it.relativePath.substringAfterLast('/') == "AppInfo.kt" }.contents

        val direct = classSource(model)
        assertFalse(direct.contains("WinRTSecondaryInt32Getter"))
        val sealedModel = model.copy(namespaces = listOf(namespace.copy(types = types.map {
            if (it.name == "AppInfo") it.copy(isSealedType = true) else it
        })))
        val sealed = classSource(sealedModel)
        assertTrue(sealed, Regex("""@WinRTSecondaryInt32Getter\(\s*iid = "11111111-2222-3333-4444-555555555555",\s*slot = 6""").containsMatchIn(sealed))
        assertTrue(direct, direct.contains("override val `package`: Int"))
        assertTrue(direct, Regex("getInt32\\(\\s*_iAppInfo,\\s*6,").containsMatchIn(direct))
        assertFalse(direct, direct.contains("_iAppInfoProjection"))

        val method = WinRTMethodDefinition("Refresh", "Unit", methodRowId = 2)
        val mixedTypes = types.map { type ->
            if (type.name in setOf("AppInfo", "IAppInfo")) type.copy(methods = listOf(method)) else type
        }
        val contents = classSource(model.copy(namespaces = listOf(namespace.copy(types = mixedTypes))))
        contents.assertContainsAll("override val `package`: Int", "_iAppInfoProjection.`package`")
        contents.assertExcludesAll("_iAppInfoProjection.package")
        // CsWinRT code_writers.h keeps secondary interface caches in nullable fields.
        // A constructor must not allocate Lazy/initializer objects for an unused forwarder.
        contents.assertContainsAll(
            "private var _iAppInfoProjectionCache: IAppInfo? = null",
            "get() = _iAppInfoProjectionCache ?: _iAppInfoProjectionMake()",
            "IAppInfo.Metadata.wrap(_iAppInfo)", "publishGeneratedWinRTValue(",
        )
        contents.assertExcludesAll("by lazy(")
    }

    @Test
    fun generator_escapes_keyword_method_calls_in_runtime_class_forwarders() {
        // CsWinRT write_escaped_identifier applies at use sites as well as declarations.
        for (returnType in listOf("Int", "Unit")) {
            val method = WinRTMethodDefinition("Return", returnType, methodRowId = 1)
            val interfaceType = WinRTTypeDefinition("Sample.Foundation", "IKeyword", WinRTTypeKind.Interface,
                iid = Guid("11111111-2222-3333-4444-555555555597"), methods = listOf(method),
            )
            val defaultType = interfaceType.copy(
                name = "IKeywordDefault", methods = emptyList(),
                iid = Guid("11111111-2222-3333-4444-555555555598"),
            )
            val runtimeClass = WinRTTypeDefinition("Sample.Foundation", "Keyword", WinRTTypeKind.RuntimeClass,
                defaultInterfaceName = defaultType.qualifiedName,
                implementedInterfaces = listOf(
                    WinRTInterfaceImplementationDefinition(defaultType.qualifiedName, isDefault = true),
                    WinRTInterfaceImplementationDefinition(interfaceType.qualifiedName),
                ),
                methods = listOf(method),
            )
            val model = WinRTMetadataModel(listOf(WinRTNamespace(
                "Sample.Foundation", listOf(defaultType, interfaceType, runtimeClass),
            )))
            val source = KotlinProjectionGenerator().generate(model)
                .single { it.relativePath.endsWith("/Keyword.kt") }.contents
            source.assertContainsAll("_iKeywordProjection.`return`()")
            source.assertExcludesAll("_iKeywordProjection.return()")
        }
    }

    @Test
    fun expect_actual_runtime_class_delegates_keyword_projected_object_properties() {
        val model = keywordPackagePropertyModel(
            propertyTypeName = "Windows.ApplicationModel.Package",
            includePackageRuntimeClass = true,
        )

        val filesByPath = KotlinProjectionGenerator(
            generationLayout = KotlinProjectionGenerationLayout.ExpectActualJvm,
        ).generate(model).associateBy(KotlinProjectionFile::relativePath)
        val commonInterface = filesByPath.getValue("commonMain/kotlin/windows/applicationmodel/IAppInfo.kt").contents
        val jvm = filesByPath.getValue("jvmMain/kotlin/windows/applicationmodel/AppInfo.kt").contents

        assertTrue(commonInterface, commonInterface.contains("public val `package`: Package"))
        jvm.assertContainsAll("IAppInfo by IAppInfoJvmProjection.wrap(Metadata.acquireInterface(nativeObject,")
        jvm.assertExcludesAll("_iAppInfo.package", "override val `package`: Package")
    }

    @Test
    fun static_runtime_class_overload_binding_uses_declaring_static_interface_row_id() {
        val model = modelIn("Sample.Foundation",
            sampleInterface("ILauncherStatics", "11111111-2222-3333-4444-555555555555").copy(
                methods = listOf(
                    WinRTMethodDefinition("LaunchAsync", "Boolean",
                        parameters = listOf(WinRTParameterDefinition("uri", "String")),
                        methodRowId = 10,
                    ),
                    WinRTMethodDefinition("LaunchAsync", "Boolean",
                        parameters = listOf(
                            WinRTParameterDefinition("uri", "String"),
                            WinRTParameterDefinition("options", "String"),
                        ),
                        methodRowId = 11,
                    ),
                ),
            ),
            WinRTTypeDefinition("Sample.Foundation", "Launcher", WinRTTypeKind.RuntimeClass,
                activation = WinRTActivationShape(
                    staticInterfaceNames = listOf("Sample.Foundation.ILauncherStatics"),
                ),
                methods = listOf(
                    WinRTMethodDefinition("LaunchAsync", "Boolean",
                        parameters = listOf(WinRTParameterDefinition("uri", "String")),
                        isStatic = true,
                        methodRowId = 100,
                    ),
                    WinRTMethodDefinition("LaunchAsync", "Boolean",
                        parameters = listOf(
                            WinRTParameterDefinition("uri", "String"),
                            WinRTParameterDefinition("options", "String"),
                        ),
                        isStatic = true,
                        methodRowId = 101,
                    ),
                ),
            ),
        )

        val launcher = KotlinProjectionGenerator()
            .generate(model)
            .first { it.relativePath.endsWith("Launcher.kt") }
            .contents

        launcher.assertContainsAll("STATIC_LAUNCHASYNC_10_SLOT", "STATIC_LAUNCHASYNC_11_SLOT")
        launcher.assertExcludesAll(
            "STATIC_LAUNCHASYNC_100_SLOT", "STATIC_LAUNCHASYNC_101_SLOT",
            "ABI binding is unavailable for method LaunchAsync",
        )
    }

    @Test
    fun expect_actual_runtime_class_slice_forwards_event_surface() {
        val model = modelIn("Sample.Foundation",
            WinRTTypeDefinition("Sample.Foundation", "WidgetChangedHandler", WinRTTypeKind.Delegate,
                iid = Guid("99999999-2222-3333-4444-555555555555"),
                methods = listOf(WinRTMethodDefinition("Invoke", "Unit")),
            ),
            sampleWidgetInterface().copy(
                methods = listOf(
                    WinRTMethodDefinition("add_Changed", "Windows.Foundation.EventRegistrationToken", parameters = listOf(WinRTParameterDefinition("handler", "Sample.Foundation.WidgetChangedHandler")), isSpecialName = true, methodRowId = 6),
                    WinRTMethodDefinition("remove_Changed", "Unit", parameters = listOf(WinRTParameterDefinition("token", "Windows.Foundation.EventRegistrationToken")), isSpecialName = true, methodRowId = 7),
                ),
                events = listOf(
                    WinRTEventDefinition("Changed", "Sample.Foundation.WidgetChangedHandler", addMethodName = "add_Changed", removeMethodName = "remove_Changed", addMethodRowId = 6, removeMethodRowId = 7),
                ),
            ),
            WinRTTypeDefinition("Sample.Foundation", "Widget", WinRTTypeKind.RuntimeClass,
                defaultInterfaceName = "Sample.Foundation.IWidget",
                implementedInterfaces = listOf(
                    WinRTInterfaceImplementationDefinition("Sample.Foundation.IWidget", isDefault = true),
                ),
                events = listOf(
                    WinRTEventDefinition("Changed", "Sample.Foundation.WidgetChangedHandler", addMethodName = "add_Changed", removeMethodName = "remove_Changed", addMethodRowId = 6, removeMethodRowId = 7),
                ),
            ),
        )

        val filesByPath = KotlinProjectionGenerator(
            generationLayout = KotlinProjectionGenerationLayout.ExpectActualJvm,
        ).generate(model).associateBy(KotlinProjectionFile::relativePath)

        val common = filesByPath.getValue("commonMain/kotlin/sample/foundation/Widget.kt").contents
        val jvm = filesByPath.getValue("jvmMain/kotlin/sample/foundation/Widget.kt").contents
        assertTrue(common, common.contains("public expect class Widget protected constructor("))
        jvm.assertContainsAll(
            "public actual class Widget protected actual constructor(",
            "IWidget by IWidgetJvmProjection.wrap(Metadata.acquireInterface(nativeObject,",
        )
        jvm.assertExcludesAll(
            "override val changed: WinRTEvent<WidgetChangedHandler>",
            "override fun addChanged(handler: WidgetChangedHandler?): EventRegistrationToken",
            "override fun removeChanged(token: EventRegistrationToken)",
        )
    }

    @Test
    fun expect_actual_runtime_class_slice_allows_members_covered_by_default_interface() {
        val contract = WinRTTypeDefinition("Sample.Foundation", "IWidget", WinRTTypeKind.Interface,
            iid = Guid("11111111-2222-3333-4444-555555555555"),
            methods = listOf(
                WinRTMethodDefinition("Rename", "String",
                    parameters = listOf(WinRTParameterDefinition("value", "String")),
                ),
            ),
            properties = listOf(WinRTPropertyDefinition("Count", "Int", getterMethodName = "get_Count")),
        )
        val model = widgetWithDefaultMembers(contract)

        val filesByPath = KotlinProjectionGenerator(
            generationLayout = KotlinProjectionGenerationLayout.ExpectActualJvm,
        ).generate(model).associateBy(KotlinProjectionFile::relativePath)

        val common = filesByPath.getValue("commonMain/kotlin/sample/foundation/Widget.kt").contents
        val jvm = filesByPath.getValue("jvmMain/kotlin/sample/foundation/Widget.kt").contents
        common.assertContainsAll(
            "public expect class Widget protected constructor(",
            ") : IWidget,\n    IWinRTObject",
        )
        assertFalse(filesByPath.containsKey("sample/foundation/Widget.kt"))
        jvm.assertContainsAll(
            "public actual class Widget protected actual constructor(",
            "IWidget by IWidgetJvmProjection.wrap(Metadata.acquireInterface(nativeObject,",
        )
        jvm.assertExcludesAll(
            "private val _iWidget: IWidget by lazy(LazyThreadSafetyMode.PUBLICATION)",
            "override fun rename(`value`: String): String", "override val count: Int",
            "ComVtableInvoker.invokeArgs",
        )
    }

    @Test
    fun expect_actual_runtime_class_slice_accepts_row_id_only_property_accessors() {
        val contract = WinRTTypeDefinition("Sample.Foundation", "IWidget", WinRTTypeKind.Interface,
            iid = Guid("11111111-2222-3333-4444-555555555555"),
            properties = listOf(WinRTPropertyDefinition("Count", "Int", getterMethodRowId = 6)),
        )
        val model = modelIn("Sample.Foundation",
            contract,
            WinRTTypeDefinition("Sample.Foundation", "Widget", WinRTTypeKind.RuntimeClass,
                defaultInterfaceName = "Sample.Foundation.IWidget",
                implementedInterfaces = listOf(
                    WinRTInterfaceImplementationDefinition("Sample.Foundation.IWidget", isDefault = true),
                ),
                properties = contract.properties,
            ),
        )

        val filesByPath = KotlinProjectionGenerator(
            generationLayout = KotlinProjectionGenerationLayout.ExpectActualJvm,
        ).generate(model).associateBy(KotlinProjectionFile::relativePath)

        val common = filesByPath.getValue("commonMain/kotlin/sample/foundation/Widget.kt").contents
        val jvm = filesByPath.getValue("jvmMain/kotlin/sample/foundation/Widget.kt").contents
        assertTrue(common, common.contains("public expect class Widget protected constructor("))
        jvm.assertContainsAll(
            "public actual class Widget protected actual constructor(",
            "IWidget by IWidgetJvmProjection.wrap(Metadata.acquireInterface(nativeObject,",
        )
        jvm.assertExcludesAll("ComVtableInvoker.invokeArgs")
    }

    @Test
    fun expect_actual_runtime_class_slice_normalizes_nullable_public_interface_names() {
        val model = modelIn("Sample.Foundation",
            sampleWidgetInterface().copy(
                methods = listOf(WinRTMethodDefinition(name = "Reset", returnTypeName = "Unit")),
            ),
            WinRTTypeDefinition("Sample.Foundation", "Widget", WinRTTypeKind.RuntimeClass,
                defaultInterfaceName = "Sample.Foundation.IWidget",
                implementedInterfaces = listOf(
                    WinRTInterfaceImplementationDefinition("Sample.Foundation.IWidget?", isDefault = true),
                ),
            ),
        )

        val filesByPath = KotlinProjectionGenerator(
            generationLayout = KotlinProjectionGenerationLayout.ExpectActualJvm,
        ).generate(model).associateBy(KotlinProjectionFile::relativePath)

        val common = filesByPath.getValue("commonMain/kotlin/sample/foundation/Widget.kt").contents
        val jvm = filesByPath.getValue("jvmMain/kotlin/sample/foundation/Widget.kt").contents
        common.assertContainsAll("public expect class Widget protected constructor(", "IWidget")
        jvm.assertContainsAll("IWidget by IWidgetJvmProjection.wrap(Metadata.acquireInterface(nativeObject,")
        jvm.assertExcludesAll(
            "private val _iWidget: IWidget by lazy(LazyThreadSafetyMode.PUBLICATION)",
            "override fun reset()",
        )
        assertFalse(filesByPath.containsKey("sample/foundation/Widget.kt"))
    }

    @Test
    fun expect_actual_runtime_class_slice_allows_multiple_non_conflicting_public_interfaces() {
        val contract = WinRTTypeDefinition("Sample.Foundation", "INameReader", WinRTTypeKind.Interface,
            iid = Guid("11111111-2222-3333-4444-555555555555"),
            properties = listOf(WinRTPropertyDefinition("Name", "String", getterMethodName = "get_Name")),
        )
        val model = modelIn("Sample.Foundation",
            contract,
            sampleInterface("IEnabledReader", "22222222-2222-3333-4444-555555555555").copy(
                methods = listOf(WinRTMethodDefinition("IsEnabled", "Boolean")),
            ),
            WinRTTypeDefinition("Sample.Foundation", "Widget", WinRTTypeKind.RuntimeClass,
                defaultInterfaceName = "Sample.Foundation.INameReader",
                implementedInterfaces = listOf(
                    WinRTInterfaceImplementationDefinition("Sample.Foundation.INameReader", isDefault = true),
                    WinRTInterfaceImplementationDefinition("Sample.Foundation.IEnabledReader"),
                ),
                properties = contract.properties,
            ),
        )

        val filesByPath = KotlinProjectionGenerator(
            generationLayout = KotlinProjectionGenerationLayout.ExpectActualJvm,
        ).generate(model).associateBy(KotlinProjectionFile::relativePath)

        val common = filesByPath.getValue("commonMain/kotlin/sample/foundation/Widget.kt").contents
        val jvm = filesByPath.getValue("jvmMain/kotlin/sample/foundation/Widget.kt").contents
        common.assertContainsAll("INameReader", "IEnabledReader", "IWinRTObject")
        jvm.assertContainsAll(
            "INameReader by INameReaderJvmProjection.wrap(Metadata.acquireInterface(nativeObject,",
            "IEnabledReader by IEnabledReaderJvmProjection.wrap(Metadata.acquireInterface(nativeObject,",
        )
        jvm.assertExcludesAll("override val name: String", "override fun isEnabled(): Boolean")
        assertFalse(filesByPath.containsKey("sample/foundation/Widget.kt"))
    }

    @Test
    fun expect_actual_runtime_class_slice_forwards_inherited_public_interface_members() {
        val model = modelIn("Sample.Foundation",
            sampleInterface("IBaseWidget", "11111111-2222-3333-4444-555555555555").copy(
                methods = listOf(WinRTMethodDefinition(name = "Reset", returnTypeName = "Unit")),
            ),
            sampleWidgetInterface("22222222-2222-3333-4444-555555555555").copy(
                implementedInterfaces = listOf(WinRTInterfaceImplementationDefinition("Sample.Foundation.IBaseWidget")),
                properties = listOf(WinRTPropertyDefinition("Name", "String", getterMethodName = "get_Name")),
            ),
            WinRTTypeDefinition("Sample.Foundation", "Widget", WinRTTypeKind.RuntimeClass,
                defaultInterfaceName = "Sample.Foundation.IWidget",
                implementedInterfaces = listOf(
                    WinRTInterfaceImplementationDefinition("Sample.Foundation.IWidget", isDefault = true),
                ),
                methods = listOf(WinRTMethodDefinition(name = "Reset", returnTypeName = "Unit")),
            ),
        )

        val filesByPath = KotlinProjectionGenerator(
            generationLayout = KotlinProjectionGenerationLayout.ExpectActualJvm,
        ).generate(model).associateBy(KotlinProjectionFile::relativePath)

        val common = filesByPath.getValue("commonMain/kotlin/sample/foundation/Widget.kt").contents
        val jvm = filesByPath.getValue("jvmMain/kotlin/sample/foundation/Widget.kt").contents
        common.assertContainsAll("public expect class Widget protected constructor(", "IWidget", "IWinRTObject")
        jvm.assertContainsAll("IWidget by IWidgetJvmProjection.wrap(Metadata.acquireInterface(nativeObject,")
        jvm.assertExcludesAll(
            "private val _iBaseWidget: IBaseWidget by lazy(LazyThreadSafetyMode.PUBLICATION)",
            "private val _iWidget: IWidget by lazy(LazyThreadSafetyMode.PUBLICATION)",
            "override fun reset()", "override val name: String",
        )
        assertFalse(filesByPath.containsKey("sample/foundation/Widget.kt"))
    }

    @Test
    fun expect_actual_runtime_class_slice_rejects_conflicting_public_interface_members() {
        val model = modelIn("Sample.Foundation",
            sampleInterface("INameReader", "11111111-2222-3333-4444-555555555555").copy(
                methods = listOf(WinRTMethodDefinition("GetValue", "String")),
            ),
            sampleInterface("ICountReader", "22222222-2222-3333-4444-555555555555").copy(
                methods = listOf(WinRTMethodDefinition("GetValue", "Int")),
            ),
            WinRTTypeDefinition("Sample.Foundation", "Widget", WinRTTypeKind.RuntimeClass,
                defaultInterfaceName = "Sample.Foundation.INameReader",
                implementedInterfaces = listOf(
                    WinRTInterfaceImplementationDefinition("Sample.Foundation.INameReader", isDefault = true),
                    WinRTInterfaceImplementationDefinition("Sample.Foundation.ICountReader"),
                ),
            ),
        )

        val filesByPath = KotlinProjectionGenerator(
            generationLayout = KotlinProjectionGenerationLayout.ExpectActualJvm,
        ).generate(model).associateBy(KotlinProjectionFile::relativePath)

        assertTrue(filesByPath.containsKey("commonMain/kotlin/sample/foundation/INameReader.kt"))
        assertTrue(filesByPath.containsKey("jvmMain/kotlin/sample/foundation/INameReader.kt"))
        assertTrue(filesByPath.containsKey("commonMain/kotlin/sample/foundation/Widget.kt"))
        assertFalse(filesByPath.containsKey("jvmMain/kotlin/sample/foundation/Widget.kt"))
        assertTrue(filesByPath.getValue("commonMain/kotlin/sample/foundation/Widget.kt").contents.contains("public class Widget"))
    }

    @Test
    fun expect_actual_runtime_class_slice_rejects_conflicting_public_interface_parameter_names() {
        val model = modelIn("Sample.Foundation",
            sampleInterface("INameWriter", "11111111-2222-3333-4444-555555555555").copy(
                methods = listOf(
                    WinRTMethodDefinition("Rename", "Unit",
                        parameters = listOf(WinRTParameterDefinition("value", "String")),
                    ),
                ),
            ),
            sampleInterface("ILabelWriter", "22222222-2222-3333-4444-555555555555").copy(
                methods = listOf(
                    WinRTMethodDefinition("Rename", "Unit",
                        parameters = listOf(WinRTParameterDefinition("label", "String")),
                    ),
                ),
            ),
            WinRTTypeDefinition("Sample.Foundation", "Widget", WinRTTypeKind.RuntimeClass,
                defaultInterfaceName = "Sample.Foundation.INameWriter",
                implementedInterfaces = listOf(
                    WinRTInterfaceImplementationDefinition("Sample.Foundation.INameWriter", isDefault = true),
                    WinRTInterfaceImplementationDefinition("Sample.Foundation.ILabelWriter"),
                ),
            ),
        )

        val filesByPath = KotlinProjectionGenerator(
            generationLayout = KotlinProjectionGenerationLayout.ExpectActualJvm,
        ).generate(model).associateBy(KotlinProjectionFile::relativePath)

        assertTrue(filesByPath.containsKey("commonMain/kotlin/sample/foundation/INameWriter.kt"))
        assertTrue(filesByPath.containsKey("jvmMain/kotlin/sample/foundation/INameWriter.kt"))
        assertTrue(filesByPath.containsKey("commonMain/kotlin/sample/foundation/Widget.kt"))
        assertFalse(filesByPath.containsKey("jvmMain/kotlin/sample/foundation/Widget.kt"))
        assertTrue(filesByPath.getValue("commonMain/kotlin/sample/foundation/Widget.kt").contents.contains("public class Widget"))
    }

    @Test
    fun expect_actual_runtime_class_slice_rejects_conflicting_public_interface_noexception_shape() {
        val model = modelIn("Sample.Foundation",
            sampleInterface("IRetryingWidget", "11111111-2222-3333-4444-555555555555").copy(
                methods = listOf(WinRTMethodDefinition("TryRefresh", "Boolean", isNoException = true)),
            ),
            sampleInterface("IThrowingWidget", "22222222-2222-3333-4444-555555555555").copy(
                methods = listOf(WinRTMethodDefinition("TryRefresh", "Boolean", isNoException = false)),
            ),
            WinRTTypeDefinition("Sample.Foundation", "Widget", WinRTTypeKind.RuntimeClass,
                defaultInterfaceName = "Sample.Foundation.IRetryingWidget",
                implementedInterfaces = listOf(
                    WinRTInterfaceImplementationDefinition("Sample.Foundation.IRetryingWidget", isDefault = true),
                    WinRTInterfaceImplementationDefinition("Sample.Foundation.IThrowingWidget"),
                ),
            ),
        )

        val filesByPath = KotlinProjectionGenerator(
            generationLayout = KotlinProjectionGenerationLayout.ExpectActualJvm,
        ).generate(model).associateBy(KotlinProjectionFile::relativePath)

        assertTrue(filesByPath.containsKey("commonMain/kotlin/sample/foundation/IRetryingWidget.kt"))
        assertTrue(filesByPath.containsKey("jvmMain/kotlin/sample/foundation/IRetryingWidget.kt"))
        assertTrue(filesByPath.containsKey("commonMain/kotlin/sample/foundation/Widget.kt"))
        assertFalse(filesByPath.containsKey("jvmMain/kotlin/sample/foundation/Widget.kt"))
        assertTrue(filesByPath.getValue("commonMain/kotlin/sample/foundation/Widget.kt").contents.contains("public class Widget"))
    }

    @Test
    fun expect_actual_runtime_class_slice_rejects_conflicting_public_interface_property_accessors() {
        val model = modelIn("Sample.Foundation",
            sampleInterface("INameReader", "11111111-2222-3333-4444-555555555555").copy(
                properties = listOf(WinRTPropertyDefinition("Name", "String", getterMethodName = "get_Name")),
            ),
            sampleInterface("IDisplayNameReader", "22222222-2222-3333-4444-555555555555").copy(
                properties = listOf(WinRTPropertyDefinition("Name", "String", getterMethodName = "get_DisplayName")),
            ),
            WinRTTypeDefinition("Sample.Foundation", "Widget", WinRTTypeKind.RuntimeClass,
                defaultInterfaceName = "Sample.Foundation.INameReader",
                implementedInterfaces = listOf(
                    WinRTInterfaceImplementationDefinition("Sample.Foundation.INameReader", isDefault = true),
                    WinRTInterfaceImplementationDefinition("Sample.Foundation.IDisplayNameReader"),
                ),
            ),
        )

        val filesByPath = KotlinProjectionGenerator(
            generationLayout = KotlinProjectionGenerationLayout.ExpectActualJvm,
        ).generate(model).associateBy(KotlinProjectionFile::relativePath)

        assertTrue(filesByPath.containsKey("commonMain/kotlin/sample/foundation/INameReader.kt"))
        assertTrue(filesByPath.containsKey("jvmMain/kotlin/sample/foundation/INameReader.kt"))
        assertTrue(filesByPath.containsKey("commonMain/kotlin/sample/foundation/Widget.kt"))
        assertFalse(filesByPath.containsKey("jvmMain/kotlin/sample/foundation/Widget.kt"))
        assertTrue(filesByPath.getValue("commonMain/kotlin/sample/foundation/Widget.kt").contents.contains("public class Widget"))
    }

    @Test
    fun expect_actual_runtime_class_slice_rejects_class_member_type_mismatch() {
        val model = modelIn("Sample.Foundation",
            sampleWidgetInterface().copy(
                methods = listOf(WinRTMethodDefinition("GetValue", "String")),
            ),
            WinRTTypeDefinition("Sample.Foundation", "Widget", WinRTTypeKind.RuntimeClass,
                defaultInterfaceName = "Sample.Foundation.IWidget",
                implementedInterfaces = listOf(
                    WinRTInterfaceImplementationDefinition("Sample.Foundation.IWidget", isDefault = true),
                ),
                methods = listOf(WinRTMethodDefinition("GetValue", "Int")),
            ),
        )

        val filesByPath = KotlinProjectionGenerator(
            generationLayout = KotlinProjectionGenerationLayout.ExpectActualJvm,
        ).generate(model).associateBy(KotlinProjectionFile::relativePath)

        assertTrue(filesByPath.containsKey("commonMain/kotlin/sample/foundation/IWidget.kt"))
        assertTrue(filesByPath.containsKey("jvmMain/kotlin/sample/foundation/IWidget.kt"))
        assertTrue(filesByPath.containsKey("commonMain/kotlin/sample/foundation/Widget.kt"))
        assertFalse(filesByPath.containsKey("jvmMain/kotlin/sample/foundation/Widget.kt"))
    }

    @Test
    fun expect_actual_runtime_class_slice_rejects_class_member_parameter_name_mismatch() {
        val model = modelIn("Sample.Foundation",
            sampleWidgetInterface().copy(
                methods = listOf(
                    WinRTMethodDefinition("Rename", "String",
                        parameters = listOf(WinRTParameterDefinition("value", "String")),
                    ),
                ),
            ),
            WinRTTypeDefinition("Sample.Foundation", "Widget", WinRTTypeKind.RuntimeClass,
                defaultInterfaceName = "Sample.Foundation.IWidget",
                implementedInterfaces = listOf(
                    WinRTInterfaceImplementationDefinition("Sample.Foundation.IWidget", isDefault = true),
                ),
                methods = listOf(
                    WinRTMethodDefinition("Rename", "String",
                        parameters = listOf(WinRTParameterDefinition("text", "String")),
                    ),
                ),
            ),
        )

        val filesByPath = KotlinProjectionGenerator(
            generationLayout = KotlinProjectionGenerationLayout.ExpectActualJvm,
        ).generate(model).associateBy(KotlinProjectionFile::relativePath)

        assertTrue(filesByPath.containsKey("commonMain/kotlin/sample/foundation/IWidget.kt"))
        assertTrue(filesByPath.containsKey("jvmMain/kotlin/sample/foundation/IWidget.kt"))
        assertTrue(filesByPath.containsKey("commonMain/kotlin/sample/foundation/Widget.kt"))
        assertFalse(filesByPath.containsKey("jvmMain/kotlin/sample/foundation/Widget.kt"))
    }

    @Test
    fun expect_actual_runtime_class_slice_rejects_class_member_noexception_mismatch() {
        val model = modelIn("Sample.Foundation",
            sampleWidgetInterface().copy(
                methods = listOf(WinRTMethodDefinition("TryRefresh", "Boolean", isNoException = true)),
                properties = listOf(
                    WinRTPropertyDefinition("Status", "Int",
                        getterMethodName = "get_Status",
                        isNoException = true,
                    ),
                ),
            ),
            WinRTTypeDefinition("Sample.Foundation", "Widget", WinRTTypeKind.RuntimeClass,
                defaultInterfaceName = "Sample.Foundation.IWidget",
                implementedInterfaces = listOf(
                    WinRTInterfaceImplementationDefinition("Sample.Foundation.IWidget", isDefault = true),
                ),
                methods = listOf(WinRTMethodDefinition("TryRefresh", "Boolean", isNoException = false)),
                properties = listOf(
                    WinRTPropertyDefinition("Status", "Int",
                        getterMethodName = "get_Status",
                        isNoException = false,
                    ),
                ),
            ),
        )

        val filesByPath = KotlinProjectionGenerator(
            generationLayout = KotlinProjectionGenerationLayout.ExpectActualJvm,
        ).generate(model).associateBy(KotlinProjectionFile::relativePath)

        assertTrue(filesByPath.containsKey("commonMain/kotlin/sample/foundation/IWidget.kt"))
        assertTrue(filesByPath.containsKey("jvmMain/kotlin/sample/foundation/IWidget.kt"))
        assertTrue(filesByPath.containsKey("commonMain/kotlin/sample/foundation/Widget.kt"))
        assertFalse(filesByPath.containsKey("jvmMain/kotlin/sample/foundation/Widget.kt"))
    }

    @Test
    fun expect_actual_runtime_class_slice_rejects_property_setter_mismatch() {
        val model = modelIn("Sample.Foundation",
            sampleWidgetInterface().copy(
                properties = listOf(WinRTPropertyDefinition("Name", "String", getterMethodName = "get_Name")),
            ),
            WinRTTypeDefinition("Sample.Foundation", "Widget", WinRTTypeKind.RuntimeClass,
                defaultInterfaceName = "Sample.Foundation.IWidget",
                implementedInterfaces = listOf(
                    WinRTInterfaceImplementationDefinition("Sample.Foundation.IWidget", isDefault = true),
                ),
                properties = listOf(
                    WinRTPropertyDefinition("Name", "String",
                        getterMethodName = "get_Name",
                        setterMethodName = "put_Name",
                    ),
                ),
            ),
        )

        val filesByPath = KotlinProjectionGenerator(
            generationLayout = KotlinProjectionGenerationLayout.ExpectActualJvm,
        ).generate(model).associateBy(KotlinProjectionFile::relativePath)

        assertTrue(filesByPath.containsKey("commonMain/kotlin/sample/foundation/IWidget.kt"))
        assertTrue(filesByPath.containsKey("jvmMain/kotlin/sample/foundation/IWidget.kt"))
        assertTrue(filesByPath.containsKey("commonMain/kotlin/sample/foundation/Widget.kt"))
        assertFalse(filesByPath.containsKey("jvmMain/kotlin/sample/foundation/Widget.kt"))
    }

    @Test
    fun expect_actual_runtime_class_slice_rejects_property_accessor_name_mismatch() {
        val model = modelIn("Sample.Foundation",
            sampleWidgetInterface().copy(
                properties = listOf(
                    WinRTPropertyDefinition("Name", "String",
                        getterMethodName = "get_Name",
                        setterMethodName = "put_Name",
                    ),
                ),
            ),
            WinRTTypeDefinition("Sample.Foundation", "Widget", WinRTTypeKind.RuntimeClass,
                defaultInterfaceName = "Sample.Foundation.IWidget",
                implementedInterfaces = listOf(
                    WinRTInterfaceImplementationDefinition("Sample.Foundation.IWidget", isDefault = true),
                ),
                properties = listOf(
                    WinRTPropertyDefinition("Name", "String",
                        getterMethodName = "get_DisplayName",
                        setterMethodName = "put_DisplayName",
                    ),
                ),
            ),
        )

        val filesByPath = KotlinProjectionGenerator(
            generationLayout = KotlinProjectionGenerationLayout.ExpectActualJvm,
        ).generate(model).associateBy(KotlinProjectionFile::relativePath)

        assertTrue(filesByPath.containsKey("commonMain/kotlin/sample/foundation/IWidget.kt"))
        assertTrue(filesByPath.containsKey("jvmMain/kotlin/sample/foundation/IWidget.kt"))
        assertTrue(filesByPath.containsKey("commonMain/kotlin/sample/foundation/Widget.kt"))
        assertFalse(filesByPath.containsKey("jvmMain/kotlin/sample/foundation/Widget.kt"))
    }

    @Test
    fun expect_actual_runtime_class_slice_falls_back_for_static_events() {
        val model = modelIn("Sample.Foundation",
            sampleWidgetInterface(),
            sampleInterface("IWidgetStatics", "22222222-2222-3333-4444-555555555555"),
            WinRTTypeDefinition("Sample.Foundation", "Widget", WinRTTypeKind.RuntimeClass,
                defaultInterfaceName = "Sample.Foundation.IWidget",
                activation = WinRTActivationShape(staticInterfaceNames = listOf("Sample.Foundation.IWidgetStatics")),
                implementedInterfaces = listOf(
                    WinRTInterfaceImplementationDefinition("Sample.Foundation.IWidget", isDefault = true),
                ),
                events = listOf(
                    eventWithAccessors("Changed", "Sample.Foundation.WidgetChangedHandler", 6, 7, isStatic = true),
                ),
            ),
        )

        val filesByPath = KotlinProjectionGenerator(
            generationLayout = KotlinProjectionGenerationLayout.ExpectActualJvm,
        ).generate(model).associateBy(KotlinProjectionFile::relativePath)

        assertTrue(filesByPath.containsKey("commonMain/kotlin/sample/foundation/IWidget.kt"))
        assertTrue(filesByPath.containsKey("jvmMain/kotlin/sample/foundation/IWidget.kt"))
        assertTrue(filesByPath.containsKey("commonMain/kotlin/sample/foundation/Widget.kt"))
        assertFalse(filesByPath.containsKey("jvmMain/kotlin/sample/foundation/Widget.kt"))
    }

    @Test
    fun expect_actual_runtime_class_slice_uses_descriptor_calls_when_public_interface_uses_async_or_collections() {
        val model = modelIn("Sample.Foundation",
            sampleWidgetInterface().copy(
                methods = listOf(
                    WinRTMethodDefinition("RefreshAsync", "Windows.Foundation.IAsyncAction"),
                    WinRTMethodDefinition("GetNames", "Windows.Foundation.Collections.IVectorView<String>"),
                ),
            ),
            sampleInterface("IWidgetFactory", "dddddddd-bbbb-cccc-dddd-eeeeeeeeeeee").copy(
                methods = listOf(
                    WinRTMethodDefinition("CreateInstance", "Sample.Foundation.Widget",
                        methodRowId = 40,
                        parameters = listOf(
                            WinRTParameterDefinition("baseInterface", "Object"),
                            WinRTParameterDefinition("innerInterface", "Object"),
                        ),
                    ),
                ),
            ),
            sampleWidget(),
        )

        val filesByPath = KotlinProjectionGenerator(
            generationLayout = KotlinProjectionGenerationLayout.ExpectActualJvm,
        ).generate(model).associateBy(KotlinProjectionFile::relativePath)

        assertTrue(filesByPath.containsKey("commonMain/kotlin/sample/foundation/IWidget.kt"))
        assertTrue(filesByPath.containsKey("jvmMain/kotlin/sample/foundation/IWidget.kt"))
        assertTrue(filesByPath.containsKey("commonMain/kotlin/sample/foundation/Widget.kt"))
        assertTrue(filesByPath.containsKey("jvmMain/kotlin/sample/foundation/Widget.kt"))
        val interfaceJvm = filesByPath.getValue("jvmMain/kotlin/sample/foundation/IWidget.kt").contents
        assertTrue(interfaceJvm, interfaceJvm.projectionCallSiteCount() >= 2)
        interfaceJvm.assertContainsAll(
            "val __winrtCallSiteResult: WinRTAsyncActionReference",
            "val __winrtCallSiteResult: List<String>",
        )
        listOf("JvmAbi", "FunctionDescriptor", "ComVtableInvoker").forEach { forbidden ->
            assertFalse(interfaceJvm, interfaceJvm.contains(forbidden))
        }
    }

    @Test
    fun expect_actual_runtime_class_slice_falls_back_for_static_members() {
        val model = modelIn("Sample.Foundation",
            sampleWidgetInterface(),
            sampleInterface("IWidgetStatics", "22222222-2222-3333-4444-555555555555"),
            WinRTTypeDefinition("Sample.Foundation", "Widget", WinRTTypeKind.RuntimeClass,
                defaultInterfaceName = "Sample.Foundation.IWidget",
                activation = WinRTActivationShape(staticInterfaceNames = listOf("Sample.Foundation.IWidgetStatics")),
                implementedInterfaces = listOf(
                    WinRTInterfaceImplementationDefinition("Sample.Foundation.IWidget", isDefault = true),
                ),
                methods = listOf(WinRTMethodDefinition("Create", "String", isStatic = true)),
                properties = listOf(
                    WinRTPropertyDefinition("Version", "Int",
                        isStatic = true,
                        getterMethodName = "get_Version",
                    ),
                ),
            ),
        )

        val filesByPath = KotlinProjectionGenerator(
            generationLayout = KotlinProjectionGenerationLayout.ExpectActualJvm,
        ).generate(model).associateBy(KotlinProjectionFile::relativePath)

        assertTrue(filesByPath.containsKey("commonMain/kotlin/sample/foundation/IWidget.kt"))
        assertTrue(filesByPath.containsKey("jvmMain/kotlin/sample/foundation/IWidget.kt"))
        assertTrue(filesByPath.containsKey("commonMain/kotlin/sample/foundation/Widget.kt"))
        assertFalse(filesByPath.containsKey("jvmMain/kotlin/sample/foundation/Widget.kt"))
    }

    @Test
    fun expect_actual_runtime_class_slice_falls_back_for_setter_only_properties() {
        val model = modelIn("Sample.Foundation",
            sampleWidgetInterface(),
            WinRTTypeDefinition("Sample.Foundation", "Widget", WinRTTypeKind.RuntimeClass,
                defaultInterfaceName = "Sample.Foundation.IWidget",
                implementedInterfaces = listOf(
                    WinRTInterfaceImplementationDefinition("Sample.Foundation.IWidget", isDefault = true),
                ),
                properties = listOf(WinRTPropertyDefinition("Name", "String", setterMethodName = "put_Name")),
            ),
        )

        val filesByPath = KotlinProjectionGenerator(
            generationLayout = KotlinProjectionGenerationLayout.ExpectActualJvm,
        ).generate(model).associateBy(KotlinProjectionFile::relativePath)

        assertTrue(filesByPath.containsKey("commonMain/kotlin/sample/foundation/IWidget.kt"))
        assertTrue(filesByPath.containsKey("jvmMain/kotlin/sample/foundation/IWidget.kt"))
        assertTrue(filesByPath.containsKey("commonMain/kotlin/sample/foundation/Widget.kt"))
        assertFalse(filesByPath.containsKey("jvmMain/kotlin/sample/foundation/Widget.kt"))
    }

    @Test
    fun generator_emits_composed_descriptor_for_scalar_shape_without_local_abi_backend() {
        val model = modelIn("Sample.Foundation",
            sampleWidgetInterface().copy(
                methods = listOf(
                    WinRTMethodDefinition("TryUpdate", "Boolean",
                        parameters = listOf(
                            WinRTParameterDefinition("enabled", "Boolean"),
                            WinRTParameterDefinition("index", "UInt"),
                            WinRTParameterDefinition("opacity", "Float"),
                        ),
                    ),
                ),
            ),
        )

        val jvm = KotlinProjectionGenerator(
            generationLayout = KotlinProjectionGenerationLayout.ExpectActualJvm,
            emitSupportFiles = true,
        ).generate(model)
            .single { it.relativePath == "jvmMain/kotlin/sample/foundation/IWidget.kt" }
            .contents

        val normalizedJvm = jvm.normalizedSource()
        assertEquals(1, jvm.projectionCallSiteCount())
        assertTrue(jvm, normalizedJvm.contains("val __winrtCallSiteArgument2: Boolean = enabled"))
        assertTrue(jvm, normalizedJvm.contains("val __winrtCallSiteArgument3: UInt = index"))
        assertTrue(jvm, normalizedJvm.contains("val __winrtCallSiteArgument4: Float = opacity"))
        assertTrue(jvm, normalizedJvm.contains("winRTProjectionCallSiteArguments"))
        listOf("JvmAbi", "FunctionDescriptor", "Linker.nativeLinker()", "ComVtableInvoker").forEach { forbidden ->
            assertFalse(jvm, jvm.contains(forbidden))
        }
    }

    @Test
    fun expect_actual_layout_places_support_files_in_common_source_set() {
        val model = modelOf(namespaceOf("Sample.Foundation", sampleWidgetInterface()))

        val files = KotlinProjectionGenerator(
            emitSupportFiles = true,
            generationLayout = KotlinProjectionGenerationLayout.ExpectActualJvm,
        ).generate(model)

        val paths = files.map(KotlinProjectionFile::relativePath)
        assertTrue("commonMain/kotlin/sample/foundation/IWidget.kt" in paths)
        assertTrue("jvmMain/kotlin/sample/foundation/IWidget.kt" in paths)
        assertFalse(paths.any { it.startsWith("io/github/composefluent/winrt/projections/support/") })
        assertFalse(paths.any { it.startsWith("jvmMain/kotlin/io/github/composefluent/winrt/projections/support/") })
    }

    @Test
    fun expect_actual_generate_to_removes_stale_unprefixed_support_files() {
        val outputRoot = temporary.root.toPath()
        val staleSupportFile = outputRoot.resolve("io/github/composefluent/winrt/projections/support/StaleSupport.kt")
        Files.createDirectories(staleSupportFile.parent)
        Files.writeString(staleSupportFile, "package io.github.composefluent.winrt.projections.support\n")
        val model = modelOf(namespaceOf("Sample.Foundation", sampleWidgetInterface()))

        val summary = KotlinProjectionGenerator(
            emitSupportFiles = true,
            generationLayout = KotlinProjectionGenerationLayout.ExpectActualJvm,
        ).generateTo(model, outputRoot)

        assertTrue(summary.deletedStaleFiles >= 1)
        assertFalse(Files.exists(staleSupportFile))
        assertTrue(outputRoot.resolve("commonMain/kotlin/sample/foundation/IWidget.kt").isRegularFile())
        assertTrue(outputRoot.resolve("jvmMain/kotlin/sample/foundation/IWidget.kt").isRegularFile())
    }

    private fun assertInterfaceEventLifetime(namespace: String, xaml: Boolean) {
        val model = modelOf(
            WinRTNamespace(
                name = namespace,
                types = listOf(
                    WinRTTypeDefinition(
                        namespace = namespace,
                        name = "WidgetChangedHandler",
                        kind = WinRTTypeKind.Delegate,
                        iid = Guid("99999999-2222-3333-4444-555555555555"),
                        methods = listOf(WinRTMethodDefinition(name = "Invoke", returnTypeName = "Unit")),
                    ),
                    WinRTTypeDefinition(
                        namespace = namespace,
                        name = "IWidget",
                        kind = WinRTTypeKind.Interface,
                        iid = Guid("11111111-2222-3333-4444-555555555555"),
                        methods = listOf(
                            WinRTMethodDefinition("add_Changed", "Windows.Foundation.EventRegistrationToken", parameters = listOf(WinRTParameterDefinition("handler", "$namespace.WidgetChangedHandler")), isSpecialName = true, methodRowId = 6),
                            WinRTMethodDefinition("remove_Changed", "Unit", parameters = listOf(WinRTParameterDefinition("token", "Windows.Foundation.EventRegistrationToken")), isSpecialName = true, methodRowId = 7),
                        ),
                        events = listOf(eventWithAccessors("Changed", "$namespace.WidgetChangedHandler", 6, 7)),
                    ),
                ),
            ),
        )

        val filesByPath = KotlinProjectionGenerator(
            generationLayout = KotlinProjectionGenerationLayout.ExpectActualJvm,
        ).generate(model).associateBy(KotlinProjectionFile::relativePath)

        val path = namespace.lowercase().replace('.', '/')
        val common = filesByPath.getValue("commonMain/kotlin/$path/IWidget.kt").contents
        val jvm = filesByPath.getValue("jvmMain/kotlin/$path/IWidget.kt").contents
        common.assertContainsAll(
            "public val changed: WinRTEvent<WidgetChangedHandler>",
            "public fun addChanged(handler: WidgetChangedHandler?): EventRegistrationToken",
            "public fun removeChanged(token: EventRegistrationToken)",
            "const val CHANGED_ADD_SLOT: Int = 6", "const val CHANGED_REMOVE_SLOT: Int = 7",
        )
        jvm.assertContainsAll(
            "override val changed: WinRTEvent<WidgetChangedHandler>",
            "__winrtEventChangedCache: WinRTEvent<WidgetChangedHandler>? = null",
            "get() = __winrtEventChangedCache ?: __winrtEventChangedMake()",
            "WinRTEventProjectionHelper_", ".createEvent_", "IWidget.Metadata.CHANGED_ADD_SLOT",
            "xamlLifetime = $xaml",
            "override fun addChanged(handler: WidgetChangedHandler?): EventRegistrationToken",
        )
        assertTrue(jvm, jvm.contains(if (xaml) "changed.addUnscoped(handler)" else "changed.add(handler)"))
        jvm.assertContainsAll("override fun removeChanged(token: EventRegistrationToken)", "changed.remove(token)")
    }

    private fun inheritedWidgetModel(redeclareBase: Boolean): WinRTMetadataModel {
        val base = sampleWidgetInterface().copy(
            name = "IWidgetBase",
            methods = listOf(WinRTMethodDefinition(name = "Reset", returnTypeName = "Unit")),
            properties = listOf(WinRTPropertyDefinition(name = "Count", typeName = "Int", getterMethodName = "get_Count")),
        )
        val widget = sampleWidgetInterface("22222222-2222-3333-4444-555555555555").copy(
            implementedInterfaces = listOf(WinRTInterfaceImplementationDefinition("Sample.Foundation.IWidgetBase")),
        )
        val derived = if (redeclareBase) {
            widget.copy(methods = base.methods, properties = base.properties)
        } else {
            widget.copy(methods = listOf(WinRTMethodDefinition("Rename", "String",
                parameters = listOf(WinRTParameterDefinition("value", "String")),
            )))
        }
        return WinRTMetadataModel(namespaces = listOf(WinRTNamespace("Sample.Foundation", types = listOf(base, derived))))
    }

    private fun assertGeneratedOutputAuditPasses(files: List<KotlinProjectionFile>) {
        val kotlinFiles = files.filter { file -> file.relativePath.endsWith(".kt") }
        assertTrue("Generated-output audit requires generated Kotlin source.", kotlinFiles.isNotEmpty())

        val forbiddenTokens = listOf(
            "ComVtableInvoker.invokeArgs",
            "ComVtableInvoker.invokeGenericArgs",
            "Class.forName",
            "Proxy.newProxyInstance",
            "java.lang.reflect",
            "WinRTProjectionRegistrar",
            "WinRTGenericAbiRegistry",
            "WinRTGenericAbiSupport",
            "WinRTGenericTypeInstantiationRegistry",
            "WinRTGenericTypeInstantiations",
            "GenericTypeInstantiationRuntimeBinding",
            "WinRTGenericTypeInstantiationRuntime",
            "WinRTEventProjectionRegistry",
            "EventSourceEntry",
            "eventSourceEntriesChunk",
            "GENERIC_ABI_DELEGATES",
            "installRuntimeBinding",
            "registerGenericInstantiation",
            "fun installEventSources()",
            "fun createEventSource(",
            "WinRTEventSourceRuntime.createEventSource(",
            "unsupportedAuthoringAbiArrayOperation",
            "Unsupported authored ABI",
            "Authored ReceiveArray parameter",
        )
        kotlinFiles.forEach { file ->
            forbiddenTokens.forEach { token ->
                assertFalse(
                    "Generated output ${file.relativePath} must not contain stale registry, reflection/proxy, or fallback token $token.",
                    file.contents.contains(token),
                )
            }
        }

        val supportManifests = setOf("compiler-support.tsv", "projection-registrar.tsv", "type-shape-descriptors.tsv")
        supportManifests.forEach { manifest ->
            assertTrue(
                "Generated-output audit requires compiler-owned support manifest $manifest.",
                files.any { file -> file.relativePath.endsWith("/$manifest") || file.relativePath == manifest },
            )
        }
        assertFalse("Generic ABI registry manifest must not be emitted.", files.any { it.relativePath.endsWith("generic-abi-registry.tsv") })
        assertFalse("Generic instantiation registry manifest must not be emitted.", files.any { it.relativePath.endsWith("generic-instantiations.tsv") })
        assertFalse("Stale event-source registry manifest must not be emitted.", files.any { it.relativePath.endsWith("event-sources.tsv") })

        val duplicateFqns = generatedTopLevelFqns(kotlinFiles)
            .groupingBy { it }
            .eachCount()
            .filterValues { count -> count > 1 }
            .keys
        assertTrue("Generated output must not contain duplicate top-level FQNs: $duplicateFqns", duplicateFqns.isEmpty())

        val duplicateTablePatterns = listOf(
            Regex("""when\s*\(\s*(sourceType|projectedTypeName|runtimeClassName|ownerType|typeName|kind)\s*\)"""),
            Regex("""(sourceType|projectedTypeName|runtimeClassName|ownerType|typeName)\s+to\s+(?:\{|\w+Entry\()"""),
        )
        kotlinFiles.forEach { file ->
            duplicateTablePatterns.forEach { pattern ->
                assertFalse(
                    "Generated output ${file.relativePath} must not reintroduce duplicate type/category branch tables matching ${pattern.pattern}.",
                    pattern.containsMatchIn(file.contents),
                )
            }
        }

        val totalKotlinBytes = kotlinFiles.sumOf { file -> file.contents.length }
        assertTrue(
            "Generated support audit fixture grew unexpectedly to $totalKotlinBytes bytes.",
            totalKotlinBytes <= 450_000,
        )
        kotlinFiles.forEach { file ->
            val lineCount = file.contents.lineSequence().count()
            assertTrue(
                "Generated file ${file.relativePath} grew unexpectedly to $lineCount lines.",
                lineCount <= 2_500,
            )
        }
    }
}

private fun widgetWithDefaultMembers(contract: WinRTTypeDefinition) = modelIn("Sample.Foundation",
    contract,
    sampleWidget().copy(methods = contract.methods, properties = contract.properties),
)
