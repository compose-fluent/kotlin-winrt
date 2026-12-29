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
        val contract = WinRTTypeDefinition(
            namespace = "Sample.Foundation",
            name = "IWidget",
            kind = WinRTTypeKind.Interface,
            iid = Guid("11111111-2222-3333-4444-555555555553"),
            methods = listOf(
                WinRTMethodDefinition(
                    name = "GetBoxedCount",
                    returnTypeName = "Windows.Foundation.IReference<Int>",
                    methodRowId = 6,
                ),
            ),
            events = listOf(
                WinRTEventDefinition(
                    name = "Changed",
                    delegateTypeName = "Windows.Foundation.EventHandler<Int>",
                    addMethodName = "add_Changed",
                    removeMethodName = "remove_Changed",
                    addMethodRowId = 7,
                    removeMethodRowId = 8,
                ),
            ),
        )
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Windows.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Windows.Foundation",
                            name = "EventHandler",
                            kind = WinRTTypeKind.Delegate,
                            iid = Guid("11111111-2222-3333-4444-555555555551"),
                            genericParameterCount = 1,
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "Invoke",
                                    returnTypeName = "Unit",
                                    parameters = listOf(
                                        WinRTParameterDefinition("sender", "System.Object"),
                                        WinRTParameterDefinition("args", "T0"),
                                    ),
                                    methodRowId = 6,
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Windows.Foundation",
                            name = "IReference",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555552"),
                            genericParameterCount = 1,
                            properties = listOf(
                                WinRTPropertyDefinition(
                                    name = "Value",
                                    typeName = "T0",
                                    getterMethodName = "get_Value",
                                    getterMethodRowId = 6,
                                ),
                            ),
                        ),
                    ),
                ),
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        contract,
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "Widget",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Sample.Foundation.IWidget",
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition("Sample.Foundation.IWidget", isDefault = true),
                            ),
                            methods = contract.methods,
                        ),
                    ),
                ),
            ),
        )

        val files = KotlinProjectionGenerator(emitSupportFiles = true).generate(model)

        assertGeneratedOutputAuditPasses(files)
    }

    @Test
    fun generator_can_emit_expect_common_and_jvm_actual_interface_slice() {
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
                                    name = "Rename",
                                    returnTypeName = "String",
                                    parameters = listOf(WinRTParameterDefinition("value", "String")),
                                ),
                                WinRTMethodDefinition(
                                    name = "ReceiveNames",
                                    returnTypeName = "Unit",
                                    parameters = listOf(
                                        WinRTParameterDefinition("names", "Array<String>", typeIsByRef = true, isOutParameter = true),
                                    ),
                                ),
                            ),
                            properties = listOf(
                                WinRTPropertyDefinition(
                                    name = "Count",
                                    typeName = "Int",
                                    getterMethodName = "get_Count",
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val filesByPath = KotlinProjectionGenerator(
            generationLayout = KotlinProjectionGenerationLayout.ExpectActualJvm,
        ).generate(model).associateBy(KotlinProjectionFile::relativePath)

        val common = filesByPath.getValue("commonMain/kotlin/sample/foundation/IWidget.kt").contents
        val jvm = filesByPath.getValue("jvmMain/kotlin/sample/foundation/IWidget.kt").contents
        assertGeneratedProjectionSuppressions(common)
        assertGeneratedProjectionSuppressions(jvm)
        assertTrue(common, common.contains("@WinRTProjectedInterface"))
        assertTrue(common, common.contains("public interface IWidget {"))
        assertFalse(common, common.contains("WinRTManagedProjectionStateAccess"))
        assertFalse(common, common.contains("public expect interface IWidget"))
        assertTrue(common, common.contains("public fun rename(`value`: String): String"))
        assertTrue(common, common.contains("public fun receiveNames(): Array<String>"))
        assertTrue(common, common.contains("public val count: Int"))
        assertFalse(common, common.contains("NativeProjection"))
        assertTrue(jvm, jvm.contains("internal object IWidgetJvmProjection"))
        assertTrue(jvm, jvm.contains("fun wrap(instance: IUnknownReference): IWidget"))
        assertFalse(jvm, jvm.contains("public actual interface IWidget"))
        assertTrue(jvm, jvm.contains("private class NativeProjection"))
        assertTrue(jvm, jvm.contains("override fun receiveNames(): Array<String>"))
        assertTrue(jvm, jvm.contains("return(kotlin.run {"))
        assertTrue(jvm, jvm.projectionCallSiteCount() > 0)
        assertTrue(jvm, jvm.normalizedSource().contains("val __winrtCallSiteResult: Array<String> = winRTProjectionCallSiteArguments("))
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
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "WidgetChangedHandler",
                            kind = WinRTTypeKind.Delegate,
                            iid = Guid("99999999-2222-3333-4444-555555555555"),
                            methods = listOf(
                                WinRTMethodDefinition(name = "Invoke", returnTypeName = "Unit"),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IWidget",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555555"),
                            methods = listOf(
                                WinRTMethodDefinition("add_Changed", "Windows.Foundation.EventRegistrationToken", parameters = listOf(WinRTParameterDefinition("handler", "Sample.Foundation.WidgetChangedHandler")), isSpecialName = true, methodRowId = 6),
                                WinRTMethodDefinition("remove_Changed", "Unit", parameters = listOf(WinRTParameterDefinition("token", "Windows.Foundation.EventRegistrationToken")), isSpecialName = true, methodRowId = 7),
                            ),
                            events = listOf(
                                WinRTEventDefinition(
                                    name = "Changed",
                                    delegateTypeName = "Sample.Foundation.WidgetChangedHandler",
                                    addMethodName = "add_Changed",
                                    removeMethodName = "remove_Changed",
                                    addMethodRowId = 6,
                                    removeMethodRowId = 7,
                                ),
                            ),
                        ),
                    ),
                ),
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
        val namespace = WinRTNamespace(
            name = "Sample.Foundation",
            types = listOf(
                WinRTTypeDefinition(
                    namespace = "Sample.Foundation",
                    name = "WidgetChangedHandler",
                    kind = WinRTTypeKind.Delegate,
                    iid = Guid("99999999-2222-3333-4444-555555555555"),
                    methods = listOf(
                        WinRTMethodDefinition(name = "Invoke", returnTypeName = "Unit"),
                    ),
                ),
                WinRTTypeDefinition(
                    namespace = "Sample.Foundation",
                    name = "IWidget",
                    kind = WinRTTypeKind.Interface,
                    iid = Guid("11111111-2222-3333-4444-555555555555"),
                    methods = listOf(
                        WinRTMethodDefinition(
                            name = "add_Changed",
                            returnTypeName = "Windows.Foundation.EventRegistrationToken",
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
        val namespace = WinRTNamespace(
            name = "Sample.Foundation",
            types = listOf(
                WinRTTypeDefinition(
                    namespace = "Sample.Foundation",
                    name = "WidgetChangedHandler",
                    kind = WinRTTypeKind.Delegate,
                    iid = Guid("99999999-2222-3333-4444-555555555555"),
                    methods = listOf(
                        WinRTMethodDefinition(name = "Invoke", returnTypeName = "Unit"),
                    ),
                ),
                WinRTTypeDefinition(
                    namespace = "Sample.Foundation",
                    name = "IWidget",
                    kind = WinRTTypeKind.Interface,
                    iid = Guid("11111111-2222-3333-4444-555555555555"),
                    methods = listOf(
                        WinRTMethodDefinition(
                            name = "add_Changed",
                            returnTypeName = "Windows.Foundation.EventRegistrationToken",
                            parameters = listOf(WinRTParameterDefinition("handler", "Sample.Foundation.WidgetChangedHandler")),
                            isSpecialName = true,
                            methodRowId = 6,
                        ),
                        WinRTMethodDefinition(
                            name = "remove_Changed",
                            returnTypeName = "Unit",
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
        val namespace = WinRTNamespace(
            name = "Sample.Foundation",
            types = listOf(
                WinRTTypeDefinition(
                    namespace = "Sample.Foundation",
                    name = "IWidget",
                    kind = WinRTTypeKind.Interface,
                    iid = Guid("11111111-2222-3333-4444-555555555555"),
                    properties = listOf(
                        WinRTPropertyDefinition(
                            name = "Title",
                            typeName = "String",
                            getterMethodName = "get_Title",
                            getterMethodRowId = 6,
                            hasValidAccessors = false,
                        ),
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
                            properties = listOf(
                                WinRTPropertyDefinition(
                                    name = "Title",
                                    typeName = "String",
                                    getterMethodRowId = 6,
                                    setterMethodRowId = 7,
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val filesByPath = KotlinProjectionGenerator(
            generationLayout = KotlinProjectionGenerationLayout.ExpectActualJvm,
        ).generate(model).associateBy(KotlinProjectionFile::relativePath)

        val common = filesByPath.getValue("commonMain/kotlin/sample/foundation/IWidget.kt").contents
        val jvm = filesByPath.getValue("jvmMain/kotlin/sample/foundation/IWidget.kt").contents
        assertTrue(common, common.contains("public var title: String"))
        assertTrue(common, common.contains("const val TITLE_GETTER_SLOT: Int = 6"))
        assertTrue(common, common.contains("const val TITLE_SETTER_SLOT: Int = 7"))
        assertTrue(jvm, jvm.contains("override var title: String"))
        assertTrue(jvm, jvm.contains("IWidget.Metadata.TITLE_GETTER_SLOT"))
        assertTrue(jvm, jvm.contains("IWidget.Metadata.TITLE_SETTER_SLOT"))
        assertTrue(jvm, jvm.contains("WinRTProjectionIntrinsic.getString(") || jvm.contains("JvmAbi.invoke_"))
        assertFalse(jvm, jvm.contains("ComVtableInvoker"))
    }

    @Test
    fun expect_actual_interface_slice_emits_jvm_projected_interface_abi_calls() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IChild",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("22222222-2222-3333-4444-555555555555"),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IBase",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("22222222-2222-3333-4444-555555555556"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "Reset",
                                    returnTypeName = "Unit",
                                    methodRowId = 10,
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IWidget",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555555"),
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition("IBase"),
                            ),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "GetChild",
                                    returnTypeName = "IChild",
                                ),
                                WinRTMethodDefinition(
                                    name = "SetChild",
                                    returnTypeName = "Unit",
                                    parameters = listOf(WinRTParameterDefinition("child", "IChild")),
                                ),
                            ),
                            properties = listOf(
                                WinRTPropertyDefinition(
                                    name = "Child",
                                    typeName = "IChild",
                                    getterMethodName = "get_Child",
                                    setterMethodName = "put_Child",
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val filesByPath = KotlinProjectionGenerator(
            generationLayout = KotlinProjectionGenerationLayout.ExpectActualJvm,
        ).generate(model).associateBy(KotlinProjectionFile::relativePath)

        val common = filesByPath.getValue("commonMain/kotlin/sample/foundation/IWidget.kt").contents
        val jvm = filesByPath.getValue("jvmMain/kotlin/sample/foundation/IWidget.kt").contents
        assertTrue(common, common.contains("public fun getChild(): IChild"))
        assertTrue(common, common.contains("public fun setChild(child: IChild)"))
        assertTrue(common, common.contains("public var child: IChild"))
        assertTrue(jvm, jvm.projectionCallSiteCount() > 0)
        assertTrue(jvm, jvm.contains("val __winrtCallSiteResult: IChild"))
        assertTrue(jvm, jvm.contains("val __winrtCallSiteArgument2: IChild"))
        val moduleCodec = filesByPath.values
            .single { file -> file.relativePath.endsWith("/WinRTModulePlatformAbiCall.kt") }
            .contents
        assertTrue(moduleCodec, moduleCodec.contains("@WinRTProjectionAbiType("))
        assertTrue(moduleCodec, moduleCodec.contains("kind = WinRTProjectionAbiTypeKind.COM_REFERENCE"))
        assertTrue(moduleCodec, moduleCodec.contains("@WinRTProjectionAbiCodec("))
        assertFalse(moduleCodec, moduleCodec.contains("internal object AbiType_"))
        assertTrue(moduleCodec, moduleCodec.contains("IChildJvmProjection.wrap"))
        assertTrue(jvm, jvm.contains("override fun reset()"))
        assertTrue(jvm, jvm.contains("IBase.Metadata.RESET_SLOT"))
        assertFalse(jvm, jvm.contains("IChild.Metadata.wrap"))
        listOf("JvmAbi", "FunctionDescriptor", "ComVtableInvoker").forEach { forbidden ->
            assertFalse(jvm, jvm.contains(forbidden))
        }
    }

    @Test
    fun runtime_class_default_members_use_the_existing_abi_reference_in_single_source_layout() {
        // CsWinRT code_writers.h write_class_method/write_property call the existing object reference.
        val contract = WinRTTypeDefinition(
            namespace = "Sample.Foundation",
            name = "IWidget",
            kind = WinRTTypeKind.Interface,
            iid = Guid("11111111-2222-3333-4444-555555555555"),
            methods = listOf(
                WinRTMethodDefinition(
                    name = "Rename",
                    returnTypeName = "Unit",
                    parameters = listOf(WinRTParameterDefinition("value", "String")),
                    methodRowId = 6,
                ),
            ),
            properties = listOf(
                WinRTPropertyDefinition(
                    name = "Title",
                    typeName = "String",
                    getterMethodName = "get_Title",
                    setterMethodName = "put_Title",
                    getterMethodRowId = 7,
                    setterMethodRowId = 8,
                ),
            ),
        )
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        contract,
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "Widget",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Sample.Foundation.IWidget",
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition("Sample.Foundation.IWidget", isDefault = true),
                            ),
                            methods = contract.methods,
                            properties = contract.properties,
                        ),
                    ),
                ),
            ),
        )

        val filesByPath = KotlinProjectionGenerator().generate(model).associateBy(KotlinProjectionFile::relativePath)
        val widget = filesByPath.getValue("sample/foundation/Widget.kt").contents

        assertTrue(widget, widget.contains("WinRTObjectBase<IInspectableReference>(_inner, Metadata.TYPE_HANDLE),\n    IWidget {"))
        assertFalse(widget, widget.contains("_iWidgetProjection"))
        assertFalse(widget, widget.contains("by lazy"))
        assertTrue(widget, widget.normalizedSource().contains("WinRTProjectionIntrinsic.getString( _defaultInterface, 7,"))
        assertTrue(widget, widget.normalizedSource().contains("WinRTProjectionIntrinsic.setString( _defaultInterface, 8, value,"))
        assertTrue(widget, widget.normalizedSource().contains("WinRTProjectionIntrinsic.setString( _defaultInterface, 6, value,"))
        assertTrue(widget, widget.contains("override fun rename(`value`: String)"))
        assertTrue(widget, widget.contains("override var title: String"))
        assertFalse(widget, widget.contains("ComVtableInvoker"))
        assertFalse(widget, widget.contains("PlatformAbi.confinedScope"))
    }

    @Test
    fun expect_actual_interface_native_projection_implements_inherited_interface_members() {
        val model = inheritedWidgetModel(redeclareBase = false)

        val filesByPath = KotlinProjectionGenerator(
            generationLayout = KotlinProjectionGenerationLayout.ExpectActualJvm,
        ).generate(model).associateBy(KotlinProjectionFile::relativePath)

        val common = filesByPath.getValue("commonMain/kotlin/sample/foundation/IWidget.kt").contents
        val jvm = filesByPath.getValue("jvmMain/kotlin/sample/foundation/IWidget.kt").contents
        assertTrue(common, common.contains("public interface IWidget : IWidgetBase"))
        assertFalse(common, common.contains("public expect interface IWidget"))
        assertFalse(jvm, jvm.contains("_defaultInterface"))
        assertTrue(jvm, jvm.contains("private var _iWidgetBaseCache:"))
        assertTrue(jvm, jvm.contains("override fun reset()"))
        assertTrue(jvm, jvm.contains("IWidgetBase.Metadata.RESET_SLOT"))
        assertTrue(jvm, jvm.contains("override val count: Int"))
        assertTrue(jvm, jvm.contains("IWidgetBase.Metadata.COUNT_GETTER_SLOT"))
        assertTrue(jvm, jvm.contains("override fun rename(`value`: String): String"))
        assertTrue(jvm, jvm.contains("IWidget.Metadata.RENAME_SLOT"))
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
        assertTrue(jvm, jvm.contains("IWidgetBase.Metadata.RESET_SLOT"))
        assertTrue(jvm, jvm.contains("IWidgetBase.Metadata.COUNT_GETTER_SLOT"))
        assertFalse(jvm, jvm.contains("slot =\n          IWidget.Metadata.RESET_SLOT"))
        assertFalse(jvm, jvm.contains("slot =\n          IWidget.Metadata.COUNT_GETTER_SLOT"))
    }

    @Test
    fun expect_actual_interface_slice_falls_back_for_conflicting_inherited_noexception_shape() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IRetryingWidget",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555555"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "TryRefresh",
                                    returnTypeName = "Boolean",
                                    isNoException = true,
                                ),
                            ),
                            properties = listOf(
                                WinRTPropertyDefinition(
                                    name = "Status",
                                    typeName = "Int",
                                    getterMethodName = "get_Status",
                                    isNoException = true,
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IThrowingWidget",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("22222222-2222-3333-4444-555555555555"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "TryRefresh",
                                    returnTypeName = "Boolean",
                                    isNoException = false,
                                ),
                            ),
                            properties = listOf(
                                WinRTPropertyDefinition(
                                    name = "Status",
                                    typeName = "Int",
                                    getterMethodName = "get_Status",
                                    isNoException = false,
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IWidget",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("33333333-2222-3333-4444-555555555555"),
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition("Sample.Foundation.IRetryingWidget"),
                                WinRTInterfaceImplementationDefinition("Sample.Foundation.IThrowingWidget"),
                            ),
                        ),
                    ),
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
                                    name = "Accept",
                                    returnTypeName = "Unit",
                                    parameters = listOf(
                                        WinRTParameterDefinition("value", "Sample.Foundation.MissingType"),
                                    ),
                                ),
                            ),
                        ),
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
                                    name = "RefreshAsync",
                                    returnTypeName = "Windows.Foundation.IAsyncAction",
                                ),
                                WinRTMethodDefinition(
                                    name = "GetNames",
                                    returnTypeName = "Windows.Foundation.Collections.IVectorView<String>",
                                ),
                            ),
                        ),
                    ),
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
        assertTrue(common, common.contains("public interface IWidget"))
        assertFalse(common, common.contains("public expect interface IWidget"))
        assertTrue(jvm, jvm.projectionCallSiteCount() >= 2)
        assertTrue(jvm, jvm.contains("val __winrtCallSiteResult: WinRTAsyncActionReference"))
        assertTrue(jvm, jvm.contains("val __winrtCallSiteResult: List<String>"))
        listOf("JvmAbi", "FunctionDescriptor", "ComVtableInvoker").forEach { forbidden ->
            assertFalse(jvm, jvm.contains(forbidden))
        }
    }

    @Test
    fun expect_actual_interface_slice_falls_back_for_static_events() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "WidgetChangedHandler",
                            kind = WinRTTypeKind.Delegate,
                            iid = Guid("99999999-2222-3333-4444-555555555555"),
                            methods = listOf(
                                WinRTMethodDefinition(name = "Invoke", returnTypeName = "Unit"),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IWidget",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555555"),
                            events = listOf(
                                WinRTEventDefinition(
                                    name = "Changed",
                                    delegateTypeName = "Sample.Foundation.WidgetChangedHandler",
                                    isStatic = true,
                                    addMethodName = "add_Changed",
                                    removeMethodName = "remove_Changed",
                                    addMethodRowId = 6,
                                    removeMethodRowId = 7,
                                ),
                            ),
                        ),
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
    fun expect_actual_interface_slice_falls_back_for_static_members() {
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
                                    name = "Create",
                                    returnTypeName = "String",
                                    isStatic = true,
                                ),
                            ),
                            properties = listOf(
                                WinRTPropertyDefinition(
                                    name = "Version",
                                    typeName = "Int",
                                    isStatic = true,
                                    getterMethodName = "get_Version",
                                ),
                            ),
                        ),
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
                            properties = listOf(
                                WinRTPropertyDefinition(
                                    name = "Name",
                                    typeName = "String",
                                    setterMethodName = "put_Name",
                                ),
                            ),
                        ),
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
                                    name = "Rename",
                                    returnTypeName = "String",
                                    parameters = listOf(WinRTParameterDefinition("value", "String")),
                                ),
                            ),
                            properties = listOf(
                                WinRTPropertyDefinition(
                                    name = "Count",
                                    typeName = "Int",
                                    getterMethodName = "get_Count",
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "Widget",
                            kind = WinRTTypeKind.RuntimeClass,
                            baseTypeName = "Object",
                            defaultInterfaceName = "Sample.Foundation.IWidget",
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition("Sample.Foundation.IWidget", isDefault = true),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val filesByPath = KotlinProjectionGenerator(
            generationLayout = KotlinProjectionGenerationLayout.ExpectActualJvm,
        ).generate(model).associateBy(KotlinProjectionFile::relativePath)

        val common = filesByPath.getValue("commonMain/kotlin/sample/foundation/Widget.kt").contents
        val jvm = filesByPath.getValue("jvmMain/kotlin/sample/foundation/Widget.kt").contents
        val interfaceJvm = filesByPath.getValue("jvmMain/kotlin/sample/foundation/IWidget.kt").contents
        assertTrue(common, common.contains("public expect class Widget protected constructor("))
        assertTrue(common, common.contains(") : IWidget,\n    IWinRTObject"))
        assertFalse(common, common.contains("ComVtableInvoker"))
        assertTrue(jvm, jvm.contains("public actual class Widget protected actual constructor("))
        assertTrue(jvm, jvm.contains("WinRTObjectBase<IInspectableReference>(_inner, Metadata.TYPE_HANDLE)"))
        assertFalse(jvm, jvm.contains("override val primaryTypeHandle"))
        assertTrue(jvm, jvm.contains("IWidget by IWidgetJvmProjection.wrap(Metadata.acquireInterface(nativeObject,"))
        assertFalse(jvm, jvm.contains("private val _iWidget: IWidget by lazy(LazyThreadSafetyMode.PUBLICATION)"))
        assertFalse(jvm, jvm.contains("override fun rename(`value`: String): String"))
        assertFalse(jvm, jvm.contains("override val count: Int"))
        assertFalse(jvm, jvm.contains("ComVtableInvoker.invokeArgs"))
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
        assertTrue(sealedJvm, sealedJvm.contains("public actual class Widget private constructor("))
        assertTrue(sealedJvm, sealedJvm.contains("internal actual constructor(_inner: IInspectableReference, __winrtWrapper: Unit) : this(_inner, true)"))
        assertTrue(sealedJvm, sealedJvm.contains("if (__winrtRegisterIdentity)"))
        assertTrue(sealedJvm, sealedJvm.contains("ComWrappersSupport.wrapGeneratedSealedRuntimeClass(instance, Widget::class)"))
        assertTrue(sealedJvm, sealedJvm.contains("Widget(reference, false)"))
        assertTrue(sealedJvm, sealedJvm.contains("registerSealedRuntimeClassFactory(TYPE_HANDLE,"))
        assertTrue(sealedJvm, sealedJvm.contains("Widget(instance, registerIdentity)"))
        assertTrue(jvm, jvm.contains("registerRuntimeClassFactory(TYPE_NAME)"))
    }

    @Test
    fun expect_actual_runtime_class_slice_uses_public_interface_setters_for_forwarded_properties() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IKeyboardAccelerator",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555561"),
                            properties = listOf(
                                WinRTPropertyDefinition(
                                    name = "Modifiers",
                                    typeName = "Windows.System.VirtualKeyModifiers",
                                    getterMethodName = "get_Modifiers",
                                    setterMethodName = "set_Modifiers",
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "KeyboardAccelerator",
                            kind = WinRTTypeKind.RuntimeClass,
                            baseTypeName = "Object",
                            defaultInterfaceName = "Sample.Foundation.IKeyboardAccelerator",
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition("Sample.Foundation.IKeyboardAccelerator", isDefault = true),
                            ),
                            properties = listOf(
                                WinRTPropertyDefinition(
                                    name = "Modifiers",
                                    typeName = "Windows.System.VirtualKeyModifiers",
                                    getterMethodName = "get_Modifiers",
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Windows.System",
                            name = "VirtualKeyModifiers",
                            kind = WinRTTypeKind.Enum,
                            enumUnderlyingType = WinRTIntegralType.UInt32,
                            enumMembers = listOf(
                                WinRTEnumMemberDefinition("None", 0u),
                                WinRTEnumMemberDefinition("Control", 1u),
                                WinRTEnumMemberDefinition("Shift", 2u),
                            ),
                            customAttributes = listOf(WinRTCustomAttributeDefinition("System.FlagsAttribute")),
                        ),
                    ),
                ),
            ),
        )

        val filesByPath = KotlinProjectionGenerator(
            generationLayout = KotlinProjectionGenerationLayout.ExpectActualJvm,
        ).generate(model).associateBy(KotlinProjectionFile::relativePath)

        val common = filesByPath.getValue("commonMain/kotlin/sample/foundation/KeyboardAccelerator.kt").contents
        val jvm = filesByPath.getValue("jvmMain/kotlin/sample/foundation/KeyboardAccelerator.kt").contents
        assertTrue(common, common.contains("public expect class KeyboardAccelerator protected constructor("))
        assertTrue(common, common.contains("IKeyboardAccelerator"))
        assertTrue(jvm, jvm.contains("IKeyboardAccelerator by"))
        assertTrue(jvm, jvm.contains("IKeyboardAcceleratorJvmProjection.wrap(Metadata.acquireInterface(nativeObject,"))
        assertFalse(jvm, jvm.contains("override val modifiers"))
        assertFalse(jvm, jvm.contains("override var modifiers"))
    }

    @Test
    fun nullable_struct_property_setter_uses_full_struct_signature_for_reference_iid() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Windows.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Windows.Foundation",
                            name = "IReference",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("61C17706-2D65-11E0-9AE8-D48564015472"),
                            genericParameters = listOf(WinRTGenericParameterDefinition("T", 0)),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Windows.Foundation",
                            name = "Point",
                            kind = WinRTTypeKind.Struct,
                            fields = listOf(
                                WinRTFieldDefinition("X", "Single"),
                                WinRTFieldDefinition("Y", "Single"),
                            ),
                        ),
                    ),
                ),
                WinRTNamespace(
                    name = "Microsoft.UI.Xaml.Controls.Primitives",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Microsoft.UI.Xaml.Controls.Primitives",
                            name = "IFlyoutShowOptions",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555581"),
                            properties = listOf(
                                WinRTPropertyDefinition(
                                    name = "Position",
                                    typeName = "Windows.Foundation.IReference<Windows.Foundation.Point>",
                                    getterMethodName = "get_Position",
                                    setterMethodName = "set_Position",
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Microsoft.UI.Xaml.Controls.Primitives",
                            name = "FlyoutShowOptions",
                            kind = WinRTTypeKind.RuntimeClass,
                            baseTypeName = "Object",
                            defaultInterfaceName = "Microsoft.UI.Xaml.Controls.Primitives.IFlyoutShowOptions",
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition("Microsoft.UI.Xaml.Controls.Primitives.IFlyoutShowOptions", isDefault = true),
                            ),
                        ),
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
        assertTrue(options, options.contains("val __winrtCallSiteResult: windows.foundation.Point?"))
        assertTrue(options, options.contains("val __winrtCallSiteArgument2: windows.foundation.Point?"))
        assertFalse(options, options.contains("struct(Windows.Foundation.Point)"))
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
        assertTrue(source, source.contains("@WinRTActivationInt32Getter"))
        assertTrue(source, source.contains("internal fun __winrtActivateUnpublished()"))
        assertTrue(source, source.contains("AppInfo(reference, false)"))
        assertTrue(source, source.contains("this(null, true, 0L, false, ActivationFactory._activationFactory)"))
        assertTrue(source, source.contains("AppInfo(null, false, 0L, false, _activationFactory)"))
        for (ordinary in listOf(project(agile = null), project(agile = 3L), project("Boolean"),
            project(sealed = false), project(activate = false))) {
            assertFalse(ordinary, ordinary.contains("WinRTActivationInt32Getter"))
            assertFalse(ordinary, ordinary.contains("__winrtActivateUnpublished"))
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
        assertTrue(contents, contents.contains("override val `package`: Int"))
        assertTrue(contents, contents.contains("_iAppInfoProjection.`package`"))
        assertFalse(contents, contents.contains("_iAppInfoProjection.package"))
        // CsWinRT code_writers.h keeps secondary interface caches in nullable fields.
        // A constructor must not allocate Lazy/initializer objects for an unused forwarder.
        assertTrue(contents, contents.contains("private var _iAppInfoProjectionCache: IAppInfo? = null"))
        assertTrue(contents, contents.contains("get() = _iAppInfoProjectionCache ?: _iAppInfoProjectionMake()"))
        assertTrue(contents, contents.contains("IAppInfo.Metadata.wrap(_iAppInfo)"))
        assertTrue(contents, contents.contains("publishGeneratedWinRTValue("))
        assertFalse(contents, contents.contains("by lazy("))
    }

    @Test
    fun generator_escapes_keyword_method_calls_in_runtime_class_forwarders() {
        // CsWinRT write_escaped_identifier applies at use sites as well as declarations.
        for (returnType in listOf("Int", "Unit")) {
            val method = WinRTMethodDefinition("Return", returnType, methodRowId = 1)
            val interfaceType = WinRTTypeDefinition(
                namespace = "Sample.Foundation", name = "IKeyword", kind = WinRTTypeKind.Interface,
                iid = Guid("11111111-2222-3333-4444-555555555597"), methods = listOf(method),
            )
            val defaultType = interfaceType.copy(
                name = "IKeywordDefault", methods = emptyList(),
                iid = Guid("11111111-2222-3333-4444-555555555598"),
            )
            val runtimeClass = WinRTTypeDefinition(
                namespace = "Sample.Foundation", name = "Keyword", kind = WinRTTypeKind.RuntimeClass,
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
            assertTrue(source, source.contains("_iKeywordProjection.`return`()"))
            assertFalse(source, source.contains("_iKeywordProjection.return()"))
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
        assertTrue(jvm, jvm.contains("IAppInfo by IAppInfoJvmProjection.wrap(Metadata.acquireInterface(nativeObject,"))
        assertFalse(jvm, jvm.contains("_iAppInfo.package"))
        assertFalse(jvm, jvm.contains("override val `package`: Package"))
    }

    @Test
    fun static_runtime_class_overload_binding_uses_declaring_static_interface_row_id() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "ILauncherStatics",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555555"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "LaunchAsync",
                                    returnTypeName = "Boolean",
                                    parameters = listOf(WinRTParameterDefinition("uri", "String")),
                                    methodRowId = 10,
                                ),
                                WinRTMethodDefinition(
                                    name = "LaunchAsync",
                                    returnTypeName = "Boolean",
                                    parameters = listOf(
                                        WinRTParameterDefinition("uri", "String"),
                                        WinRTParameterDefinition("options", "String"),
                                    ),
                                    methodRowId = 11,
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "Launcher",
                            kind = WinRTTypeKind.RuntimeClass,
                            activation = WinRTActivationShape(
                                staticInterfaceNames = listOf("Sample.Foundation.ILauncherStatics"),
                            ),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "LaunchAsync",
                                    returnTypeName = "Boolean",
                                    parameters = listOf(WinRTParameterDefinition("uri", "String")),
                                    isStatic = true,
                                    methodRowId = 100,
                                ),
                                WinRTMethodDefinition(
                                    name = "LaunchAsync",
                                    returnTypeName = "Boolean",
                                    parameters = listOf(
                                        WinRTParameterDefinition("uri", "String"),
                                        WinRTParameterDefinition("options", "String"),
                                    ),
                                    isStatic = true,
                                    methodRowId = 101,
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val launcher = KotlinProjectionGenerator()
            .generate(model)
            .first { it.relativePath.endsWith("Launcher.kt") }
            .contents

        assertTrue(launcher, launcher.contains("STATIC_LAUNCHASYNC_10_SLOT"))
        assertTrue(launcher, launcher.contains("STATIC_LAUNCHASYNC_11_SLOT"))
        assertFalse(launcher, launcher.contains("STATIC_LAUNCHASYNC_100_SLOT"))
        assertFalse(launcher, launcher.contains("STATIC_LAUNCHASYNC_101_SLOT"))
        assertFalse(launcher, launcher.contains("ABI binding is unavailable for method LaunchAsync"))
    }

    @Test
    fun expect_actual_runtime_class_slice_forwards_event_surface() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "WidgetChangedHandler",
                            kind = WinRTTypeKind.Delegate,
                            iid = Guid("99999999-2222-3333-4444-555555555555"),
                            methods = listOf(WinRTMethodDefinition("Invoke", "Unit")),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IWidget",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555555"),
                            methods = listOf(
                                WinRTMethodDefinition("add_Changed", "Windows.Foundation.EventRegistrationToken", parameters = listOf(WinRTParameterDefinition("handler", "Sample.Foundation.WidgetChangedHandler")), isSpecialName = true, methodRowId = 6),
                                WinRTMethodDefinition("remove_Changed", "Unit", parameters = listOf(WinRTParameterDefinition("token", "Windows.Foundation.EventRegistrationToken")), isSpecialName = true, methodRowId = 7),
                            ),
                            events = listOf(
                                WinRTEventDefinition("Changed", "Sample.Foundation.WidgetChangedHandler", addMethodName = "add_Changed", removeMethodName = "remove_Changed", addMethodRowId = 6, removeMethodRowId = 7),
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
                            events = listOf(
                                WinRTEventDefinition("Changed", "Sample.Foundation.WidgetChangedHandler", addMethodName = "add_Changed", removeMethodName = "remove_Changed", addMethodRowId = 6, removeMethodRowId = 7),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val filesByPath = KotlinProjectionGenerator(
            generationLayout = KotlinProjectionGenerationLayout.ExpectActualJvm,
        ).generate(model).associateBy(KotlinProjectionFile::relativePath)

        val common = filesByPath.getValue("commonMain/kotlin/sample/foundation/Widget.kt").contents
        val jvm = filesByPath.getValue("jvmMain/kotlin/sample/foundation/Widget.kt").contents
        assertTrue(common, common.contains("public expect class Widget protected constructor("))
        assertTrue(jvm, jvm.contains("public actual class Widget protected actual constructor("))
        assertTrue(jvm, jvm.contains("IWidget by IWidgetJvmProjection.wrap(Metadata.acquireInterface(nativeObject,"))
        assertFalse(jvm, jvm.contains("override val changed: WinRTEvent<WidgetChangedHandler>"))
        assertFalse(jvm, jvm.contains("override fun addChanged(handler: WidgetChangedHandler?): EventRegistrationToken"))
        assertFalse(jvm, jvm.contains("override fun removeChanged(token: EventRegistrationToken)"))
    }

    @Test
    fun expect_actual_runtime_class_slice_allows_members_covered_by_default_interface() {
        val contract = WinRTTypeDefinition(
            namespace = "Sample.Foundation",
            name = "IWidget",
            kind = WinRTTypeKind.Interface,
            iid = Guid("11111111-2222-3333-4444-555555555555"),
            methods = listOf(
                WinRTMethodDefinition(
                    name = "Rename",
                    returnTypeName = "String",
                    parameters = listOf(WinRTParameterDefinition("value", "String")),
                ),
            ),
            properties = listOf(
                WinRTPropertyDefinition(
                    name = "Count",
                    typeName = "Int",
                    getterMethodName = "get_Count",
                ),
            ),
        )
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        contract,
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "Widget",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Sample.Foundation.IWidget",
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition("Sample.Foundation.IWidget", isDefault = true),
                            ),
                            methods = contract.methods,
                            properties = contract.properties,
                        ),
                    ),
                ),
            ),
        )

        val filesByPath = KotlinProjectionGenerator(
            generationLayout = KotlinProjectionGenerationLayout.ExpectActualJvm,
        ).generate(model).associateBy(KotlinProjectionFile::relativePath)

        val common = filesByPath.getValue("commonMain/kotlin/sample/foundation/Widget.kt").contents
        val jvm = filesByPath.getValue("jvmMain/kotlin/sample/foundation/Widget.kt").contents
        assertTrue(common, common.contains("public expect class Widget protected constructor("))
        assertTrue(common, common.contains(") : IWidget,\n    IWinRTObject"))
        assertFalse(filesByPath.containsKey("sample/foundation/Widget.kt"))
        assertTrue(jvm, jvm.contains("public actual class Widget protected actual constructor("))
        assertTrue(jvm, jvm.contains("IWidget by IWidgetJvmProjection.wrap(Metadata.acquireInterface(nativeObject,"))
        assertFalse(jvm, jvm.contains("private val _iWidget: IWidget by lazy(LazyThreadSafetyMode.PUBLICATION)"))
        assertFalse(jvm, jvm.contains("override fun rename(`value`: String): String"))
        assertFalse(jvm, jvm.contains("override val count: Int"))
        assertFalse(jvm, jvm.contains("ComVtableInvoker.invokeArgs"))
    }

    @Test
    fun expect_actual_runtime_class_slice_accepts_row_id_only_property_accessors() {
        val contract = WinRTTypeDefinition(
            namespace = "Sample.Foundation",
            name = "IWidget",
            kind = WinRTTypeKind.Interface,
            iid = Guid("11111111-2222-3333-4444-555555555555"),
            properties = listOf(
                WinRTPropertyDefinition(
                    name = "Count",
                    typeName = "Int",
                    getterMethodRowId = 6,
                ),
            ),
        )
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        contract,
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "Widget",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Sample.Foundation.IWidget",
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition("Sample.Foundation.IWidget", isDefault = true),
                            ),
                            properties = contract.properties,
                        ),
                    ),
                ),
            ),
        )

        val filesByPath = KotlinProjectionGenerator(
            generationLayout = KotlinProjectionGenerationLayout.ExpectActualJvm,
        ).generate(model).associateBy(KotlinProjectionFile::relativePath)

        val common = filesByPath.getValue("commonMain/kotlin/sample/foundation/Widget.kt").contents
        val jvm = filesByPath.getValue("jvmMain/kotlin/sample/foundation/Widget.kt").contents
        assertTrue(common, common.contains("public expect class Widget protected constructor("))
        assertTrue(jvm, jvm.contains("public actual class Widget protected actual constructor("))
        assertTrue(jvm, jvm.contains("IWidget by IWidgetJvmProjection.wrap(Metadata.acquireInterface(nativeObject,"))
        assertFalse(jvm, jvm.contains("ComVtableInvoker.invokeArgs"))
    }

    @Test
    fun expect_actual_runtime_class_slice_normalizes_nullable_public_interface_names() {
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
                                WinRTMethodDefinition(name = "Reset", returnTypeName = "Unit"),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "Widget",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Sample.Foundation.IWidget",
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition("Sample.Foundation.IWidget?", isDefault = true),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val filesByPath = KotlinProjectionGenerator(
            generationLayout = KotlinProjectionGenerationLayout.ExpectActualJvm,
        ).generate(model).associateBy(KotlinProjectionFile::relativePath)

        val common = filesByPath.getValue("commonMain/kotlin/sample/foundation/Widget.kt").contents
        val jvm = filesByPath.getValue("jvmMain/kotlin/sample/foundation/Widget.kt").contents
        assertTrue(common, common.contains("public expect class Widget protected constructor("))
        assertTrue(common, common.contains("IWidget"))
        assertTrue(jvm, jvm.contains("IWidget by IWidgetJvmProjection.wrap(Metadata.acquireInterface(nativeObject,"))
        assertFalse(jvm, jvm.contains("private val _iWidget: IWidget by lazy(LazyThreadSafetyMode.PUBLICATION)"))
        assertFalse(jvm, jvm.contains("override fun reset()"))
        assertFalse(filesByPath.containsKey("sample/foundation/Widget.kt"))
    }

    @Test
    fun expect_actual_runtime_class_slice_allows_multiple_non_conflicting_public_interfaces() {
        val contract = WinRTTypeDefinition(
            namespace = "Sample.Foundation",
            name = "INameReader",
            kind = WinRTTypeKind.Interface,
            iid = Guid("11111111-2222-3333-4444-555555555555"),
            properties = listOf(
                WinRTPropertyDefinition(
                    name = "Name",
                    typeName = "String",
                    getterMethodName = "get_Name",
                ),
            ),
        )
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        contract,
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IEnabledReader",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("22222222-2222-3333-4444-555555555555"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "IsEnabled",
                                    returnTypeName = "Boolean",
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "Widget",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Sample.Foundation.INameReader",
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition("Sample.Foundation.INameReader", isDefault = true),
                                WinRTInterfaceImplementationDefinition("Sample.Foundation.IEnabledReader"),
                            ),
                            properties = contract.properties,
                        ),
                    ),
                ),
            ),
        )

        val filesByPath = KotlinProjectionGenerator(
            generationLayout = KotlinProjectionGenerationLayout.ExpectActualJvm,
        ).generate(model).associateBy(KotlinProjectionFile::relativePath)

        val common = filesByPath.getValue("commonMain/kotlin/sample/foundation/Widget.kt").contents
        val jvm = filesByPath.getValue("jvmMain/kotlin/sample/foundation/Widget.kt").contents
        assertTrue(common, common.contains("INameReader"))
        assertTrue(common, common.contains("IEnabledReader"))
        assertTrue(common, common.contains("IWinRTObject"))
        assertTrue(jvm, jvm.contains("INameReader by INameReaderJvmProjection.wrap(Metadata.acquireInterface(nativeObject,"))
        assertTrue(jvm, jvm.contains("IEnabledReader by IEnabledReaderJvmProjection.wrap(Metadata.acquireInterface(nativeObject,"))
        assertFalse(jvm, jvm.contains("override val name: String"))
        assertFalse(jvm, jvm.contains("override fun isEnabled(): Boolean"))
        assertFalse(filesByPath.containsKey("sample/foundation/Widget.kt"))
    }

    @Test
    fun expect_actual_runtime_class_slice_forwards_inherited_public_interface_members() {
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
                                WinRTMethodDefinition(name = "Reset", returnTypeName = "Unit"),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IWidget",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("22222222-2222-3333-4444-555555555555"),
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition("Sample.Foundation.IBaseWidget"),
                            ),
                            properties = listOf(
                                WinRTPropertyDefinition(
                                    name = "Name",
                                    typeName = "String",
                                    getterMethodName = "get_Name",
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
                            methods = listOf(
                                WinRTMethodDefinition(name = "Reset", returnTypeName = "Unit"),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val filesByPath = KotlinProjectionGenerator(
            generationLayout = KotlinProjectionGenerationLayout.ExpectActualJvm,
        ).generate(model).associateBy(KotlinProjectionFile::relativePath)

        val common = filesByPath.getValue("commonMain/kotlin/sample/foundation/Widget.kt").contents
        val jvm = filesByPath.getValue("jvmMain/kotlin/sample/foundation/Widget.kt").contents
        assertTrue(common, common.contains("public expect class Widget protected constructor("))
        assertTrue(common, common.contains("IWidget"))
        assertTrue(common, common.contains("IWinRTObject"))
        assertTrue(jvm, jvm.contains("IWidget by IWidgetJvmProjection.wrap(Metadata.acquireInterface(nativeObject,"))
        assertFalse(jvm, jvm.contains("private val _iBaseWidget: IBaseWidget by lazy(LazyThreadSafetyMode.PUBLICATION)"))
        assertFalse(jvm, jvm.contains("private val _iWidget: IWidget by lazy(LazyThreadSafetyMode.PUBLICATION)"))
        assertFalse(jvm, jvm.contains("override fun reset()"))
        assertFalse(jvm, jvm.contains("override val name: String"))
        assertFalse(filesByPath.containsKey("sample/foundation/Widget.kt"))
    }

    @Test
    fun expect_actual_runtime_class_slice_rejects_conflicting_public_interface_members() {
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
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "GetValue",
                                    returnTypeName = "String",
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "ICountReader",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("22222222-2222-3333-4444-555555555555"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "GetValue",
                                    returnTypeName = "Int",
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "Widget",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Sample.Foundation.INameReader",
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition("Sample.Foundation.INameReader", isDefault = true),
                                WinRTInterfaceImplementationDefinition("Sample.Foundation.ICountReader"),
                            ),
                        ),
                    ),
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
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "INameWriter",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555555"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "Rename",
                                    returnTypeName = "Unit",
                                    parameters = listOf(WinRTParameterDefinition("value", "String")),
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "ILabelWriter",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("22222222-2222-3333-4444-555555555555"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "Rename",
                                    returnTypeName = "Unit",
                                    parameters = listOf(WinRTParameterDefinition("label", "String")),
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "Widget",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Sample.Foundation.INameWriter",
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition("Sample.Foundation.INameWriter", isDefault = true),
                                WinRTInterfaceImplementationDefinition("Sample.Foundation.ILabelWriter"),
                            ),
                        ),
                    ),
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
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IRetryingWidget",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555555"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "TryRefresh",
                                    returnTypeName = "Boolean",
                                    isNoException = true,
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IThrowingWidget",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("22222222-2222-3333-4444-555555555555"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "TryRefresh",
                                    returnTypeName = "Boolean",
                                    isNoException = false,
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "Widget",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Sample.Foundation.IRetryingWidget",
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition("Sample.Foundation.IRetryingWidget", isDefault = true),
                                WinRTInterfaceImplementationDefinition("Sample.Foundation.IThrowingWidget"),
                            ),
                        ),
                    ),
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
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IDisplayNameReader",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("22222222-2222-3333-4444-555555555555"),
                            properties = listOf(
                                WinRTPropertyDefinition(
                                    name = "Name",
                                    typeName = "String",
                                    getterMethodName = "get_DisplayName",
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "Widget",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Sample.Foundation.INameReader",
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition("Sample.Foundation.INameReader", isDefault = true),
                                WinRTInterfaceImplementationDefinition("Sample.Foundation.IDisplayNameReader"),
                            ),
                        ),
                    ),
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
                                    name = "GetValue",
                                    returnTypeName = "String",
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
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "GetValue",
                                    returnTypeName = "Int",
                                ),
                            ),
                        ),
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
    fun expect_actual_runtime_class_slice_rejects_class_member_parameter_name_mismatch() {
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
                                    name = "Rename",
                                    returnTypeName = "String",
                                    parameters = listOf(WinRTParameterDefinition("value", "String")),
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
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "Rename",
                                    returnTypeName = "String",
                                    parameters = listOf(WinRTParameterDefinition("text", "String")),
                                ),
                            ),
                        ),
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
                                    name = "TryRefresh",
                                    returnTypeName = "Boolean",
                                    isNoException = true,
                                ),
                            ),
                            properties = listOf(
                                WinRTPropertyDefinition(
                                    name = "Status",
                                    typeName = "Int",
                                    getterMethodName = "get_Status",
                                    isNoException = true,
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
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "TryRefresh",
                                    returnTypeName = "Boolean",
                                    isNoException = false,
                                ),
                            ),
                            properties = listOf(
                                WinRTPropertyDefinition(
                                    name = "Status",
                                    typeName = "Int",
                                    getterMethodName = "get_Status",
                                    isNoException = false,
                                ),
                            ),
                        ),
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
                            properties = listOf(
                                WinRTPropertyDefinition(
                                    name = "Name",
                                    typeName = "String",
                                    getterMethodName = "get_Name",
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
                            properties = listOf(
                                WinRTPropertyDefinition(
                                    name = "Name",
                                    typeName = "String",
                                    getterMethodName = "get_Name",
                                    setterMethodName = "put_Name",
                                ),
                            ),
                        ),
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
                            properties = listOf(
                                WinRTPropertyDefinition(
                                    name = "Name",
                                    typeName = "String",
                                    getterMethodName = "get_Name",
                                    setterMethodName = "put_Name",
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
                            properties = listOf(
                                WinRTPropertyDefinition(
                                    name = "Name",
                                    typeName = "String",
                                    getterMethodName = "get_DisplayName",
                                    setterMethodName = "put_DisplayName",
                                ),
                            ),
                        ),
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
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        sampleWidgetInterface(),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IWidgetStatics",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("22222222-2222-3333-4444-555555555555"),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "Widget",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Sample.Foundation.IWidget",
                            activation = WinRTActivationShape(
                                staticInterfaceNames = listOf("Sample.Foundation.IWidgetStatics"),
                            ),
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition("Sample.Foundation.IWidget", isDefault = true),
                            ),
                            events = listOf(
                                WinRTEventDefinition(
                                    name = "Changed",
                                    delegateTypeName = "Sample.Foundation.WidgetChangedHandler",
                                    isStatic = true,
                                    addMethodName = "add_Changed",
                                    removeMethodName = "remove_Changed",
                                    addMethodRowId = 6,
                                    removeMethodRowId = 7,
                                ),
                            ),
                        ),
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
    fun expect_actual_runtime_class_slice_uses_descriptor_calls_when_public_interface_uses_async_or_collections() {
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
                                    name = "RefreshAsync",
                                    returnTypeName = "Windows.Foundation.IAsyncAction",
                                ),
                                WinRTMethodDefinition(
                                    name = "GetNames",
                                    returnTypeName = "Windows.Foundation.Collections.IVectorView<String>",
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IWidgetFactory",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("dddddddd-bbbb-cccc-dddd-eeeeeeeeeeee"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "CreateInstance",
                                    returnTypeName = "Sample.Foundation.Widget",
                                    methodRowId = 40,
                                    parameters = listOf(
                                        WinRTParameterDefinition("baseInterface", "Object"),
                                        WinRTParameterDefinition("innerInterface", "Object"),
                                    ),
                                ),
                            ),
                        ),
                        sampleWidget(),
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
        assertTrue(filesByPath.containsKey("jvmMain/kotlin/sample/foundation/Widget.kt"))
        val interfaceJvm = filesByPath.getValue("jvmMain/kotlin/sample/foundation/IWidget.kt").contents
        assertTrue(interfaceJvm, interfaceJvm.projectionCallSiteCount() >= 2)
        assertTrue(interfaceJvm, interfaceJvm.contains("val __winrtCallSiteResult: WinRTAsyncActionReference"))
        assertTrue(interfaceJvm, interfaceJvm.contains("val __winrtCallSiteResult: List<String>"))
        listOf("JvmAbi", "FunctionDescriptor", "ComVtableInvoker").forEach { forbidden ->
            assertFalse(interfaceJvm, interfaceJvm.contains(forbidden))
        }
    }

    @Test
    fun expect_actual_runtime_class_slice_falls_back_for_static_members() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        sampleWidgetInterface(),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IWidgetStatics",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("22222222-2222-3333-4444-555555555555"),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "Widget",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Sample.Foundation.IWidget",
                            activation = WinRTActivationShape(
                                staticInterfaceNames = listOf("Sample.Foundation.IWidgetStatics"),
                            ),
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition("Sample.Foundation.IWidget", isDefault = true),
                            ),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "Create",
                                    returnTypeName = "String",
                                    isStatic = true,
                                ),
                            ),
                            properties = listOf(
                                WinRTPropertyDefinition(
                                    name = "Version",
                                    typeName = "Int",
                                    isStatic = true,
                                    getterMethodName = "get_Version",
                                ),
                            ),
                        ),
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
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        sampleWidgetInterface(),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "Widget",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Sample.Foundation.IWidget",
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition("Sample.Foundation.IWidget", isDefault = true),
                            ),
                            properties = listOf(
                                WinRTPropertyDefinition(
                                    name = "Name",
                                    typeName = "String",
                                    setterMethodName = "put_Name",
                                ),
                            ),
                        ),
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
    fun generator_emits_composed_descriptor_for_scalar_shape_without_local_abi_backend() {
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
                                    name = "TryUpdate",
                                    returnTypeName = "Boolean",
                                    parameters = listOf(
                                        WinRTParameterDefinition("enabled", "Boolean"),
                                        WinRTParameterDefinition("index", "UInt"),
                                        WinRTParameterDefinition("opacity", "Float"),
                                    ),
                                ),
                            ),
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
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        sampleWidgetInterface(),
                    ),
                ),
            ),
        )

        val files = KotlinProjectionGenerator(
            emitSupportFiles = true,
            generationLayout = KotlinProjectionGenerationLayout.ExpectActualJvm,
        ).generate(model)

        val paths = files.map(KotlinProjectionFile::relativePath)
        assertTrue(paths.contains("commonMain/kotlin/sample/foundation/IWidget.kt"))
        assertTrue(paths.contains("jvmMain/kotlin/sample/foundation/IWidget.kt"))
        assertFalse(paths.any { it.startsWith("io/github/composefluent/winrt/projections/support/") })
        assertFalse(paths.any { it.startsWith("jvmMain/kotlin/io/github/composefluent/winrt/projections/support/") })
    }

    @Test
    fun expect_actual_generate_to_removes_stale_unprefixed_support_files() {
        val outputRoot = temporary.root.toPath()
        val staleSupportFile = outputRoot.resolve("io/github/composefluent/winrt/projections/support/StaleSupport.kt")
        Files.createDirectories(staleSupportFile.parent)
        Files.writeString(staleSupportFile, "package io.github.composefluent.winrt.projections.support\n")
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        sampleWidgetInterface(),
                    ),
                ),
            ),
        )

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
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = namespace,
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = namespace,
                            name = "WidgetChangedHandler",
                            kind = WinRTTypeKind.Delegate,
                            iid = Guid("99999999-2222-3333-4444-555555555555"),
                            methods = listOf(
                                WinRTMethodDefinition(name = "Invoke", returnTypeName = "Unit"),
                            ),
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
                            events = listOf(
                                WinRTEventDefinition(
                                    name = "Changed",
                                    delegateTypeName = "$namespace.WidgetChangedHandler",
                                    addMethodName = "add_Changed",
                                    removeMethodName = "remove_Changed",
                                    addMethodRowId = 6,
                                    removeMethodRowId = 7,
                                ),
                            ),
                        ),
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
        assertTrue(common, common.contains("public val changed: WinRTEvent<WidgetChangedHandler>"))
        assertTrue(common, common.contains("public fun addChanged(handler: WidgetChangedHandler?): EventRegistrationToken"))
        assertTrue(common, common.contains("public fun removeChanged(token: EventRegistrationToken)"))
        assertTrue(common, common.contains("const val CHANGED_ADD_SLOT: Int = 6"))
        assertTrue(common, common.contains("const val CHANGED_REMOVE_SLOT: Int = 7"))
        assertTrue(jvm, jvm.contains("override val changed: WinRTEvent<WidgetChangedHandler>"))
        assertTrue(jvm, jvm.contains("__winrtEventChangedCache: WinRTEvent<WidgetChangedHandler>? = null"))
        assertTrue(jvm, jvm.contains("get() = __winrtEventChangedCache ?: __winrtEventChangedMake()"))
        assertTrue(jvm, jvm.contains("WinRTEventProjectionHelper_"))
        assertTrue(jvm, jvm.contains(".createEvent_"))
        assertTrue(jvm, jvm.contains("IWidget.Metadata.CHANGED_ADD_SLOT"))
        assertTrue(jvm, jvm.contains("xamlLifetime = $xaml"))
        assertTrue(jvm, jvm.contains("override fun addChanged(handler: WidgetChangedHandler?): EventRegistrationToken"))
        assertTrue(jvm, jvm.contains(if (xaml) "changed.addUnscoped(handler)" else "changed.add(handler)"))
        assertTrue(jvm, jvm.contains("override fun removeChanged(token: EventRegistrationToken)"))
        assertTrue(jvm, jvm.contains("changed.remove(token)"))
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
            widget.copy(methods = listOf(WinRTMethodDefinition(
                name = "Rename",
                returnTypeName = "String",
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

        val supportManifests = setOf(
            "compiler-support.tsv",
            "projection-registrar.tsv",
            "type-shape-descriptors.tsv",
        )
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
