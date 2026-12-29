package io.github.composefluent.winrt.projections.generator


import io.github.composefluent.winrt.metadata.WinRTActivationShape
import io.github.composefluent.winrt.metadata.WinRTAttributedFactoryKind
import io.github.composefluent.winrt.metadata.WinRTAttributedFactoryShape
import io.github.composefluent.winrt.metadata.WinRTCustomAttributeDefinition
import io.github.composefluent.winrt.metadata.WinRTEnumMemberDefinition
import io.github.composefluent.winrt.metadata.WinRTGenericParameterDefinition
import io.github.composefluent.winrt.metadata.WinRTIntegralType
import io.github.composefluent.winrt.metadata.WinRTInterfaceImplementationDefinition
import io.github.composefluent.winrt.metadata.WinRTMetadataModel
import io.github.composefluent.winrt.metadata.WinRTMetadataProjectionContext
import io.github.composefluent.winrt.metadata.WinRTMethodDefinition
import io.github.composefluent.winrt.metadata.WinRTNamespace
import io.github.composefluent.winrt.metadata.WinRTParameterDefinition
import io.github.composefluent.winrt.metadata.WinRTPropertyDefinition
import io.github.composefluent.winrt.metadata.WinRTTypeDefinition
import io.github.composefluent.winrt.metadata.WinRTTypeKind
import io.github.composefluent.winrt.metadata.WinRTEventDefinition
import io.github.composefluent.winrt.metadata.WinRTMetadataLoader
import io.github.composefluent.winrt.runtime.Guid
import io.github.composefluent.winrt.runtime.ParameterizedInterfaceId
import io.github.composefluent.winrt.runtime.WinRTTypeSignature
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import kotlin.io.path.isRegularFile

class KotlinProjectionGeneratorTest {
    @get:Rule
    val temporary = TemporaryFolder.builder().assureDeletion().build()

    @Test
    fun generator_projects_method_generic_parameters_like_reference_method_generic_signature_branch() {
        // Mirrors .cswinrt/src/cswinrt/code_writers.h write_abi_signature MethodDef.GenericParam() handling.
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
                                    name = "Transform",
                                    returnTypeName = "M0",
                                    genericParameterCount = 1,
                                    genericParameters = listOf(WinRTGenericParameterDefinition("M0", 0)),
                                    parameters = listOf(WinRTParameterDefinition("value", "M0")),
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val filesByName = KotlinProjectionGenerator()
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }

        val contents = filesByName.getValue("IWidget.kt").contents
        assertTrue(contents, contents.contains("fun <M0> transform(`value`: M0): M0"))
        assertFalse(contents, contents.contains("private class NativeProjection"))
        assertEquals(0, contents.projectionCallSiteCount())
        assertFalse(contents, contents.contains("import M0"))
    }

    @Test
    fun generate_to_skips_unchanged_files_and_removes_stale_outputs() {
        val outputRoot = temporary.root.toPath()
        val fullModel = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IFirst",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-1111-1111-1111-111111111111"),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "ISecond",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("22222222-2222-2222-2222-222222222222"),
                        ),
                    ),
                ),
            ),
        )
        val narrowedModel = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IFirst",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-1111-1111-1111-111111111111"),
                        ),
                    ),
                ),
            ),
        )
        val generator = KotlinProjectionGenerator()

        val first = generator.generateTo(fullModel, outputRoot)
        val second = generator.generateTo(fullModel, outputRoot)
        val narrowed = generator.generateTo(narrowedModel, outputRoot)

        assertEquals(2, first.renderedFiles)
        assertEquals(2, first.writtenFiles)
        assertEquals(0, first.unchangedFiles)
        assertEquals(0, first.deletedStaleFiles)
        assertEquals(2, second.renderedFiles)
        assertEquals(0, second.writtenFiles)
        assertEquals(2, second.unchangedFiles)
        assertEquals(0, second.deletedStaleFiles)
        assertEquals(1, narrowed.renderedFiles)
        assertEquals(0, narrowed.writtenFiles)
        assertEquals(1, narrowed.unchangedFiles)
        assertEquals(1, narrowed.deletedStaleFiles)
        assertTrue(outputRoot.resolve("sample/foundation/IFirst.kt").isRegularFile())
        assertFalse(outputRoot.resolve("sample/foundation/ISecond.kt").isRegularFile())
    }

    @Test
    fun generator_reproduces_reference_json_value_function_calls_surface_from_real_winmd() {
        // Mirrors .cswinrt/src/Tests/FunctionalTests/JsonValueFunctionCalls/Program.cs.
        val filesByName = generateWindowsDataJsonFromInstalledWinmd()

        val jsonValue = filesByName.getValue("JsonValue.kt").contents
        val iJsonValue = filesByName.getValue("IJsonValue.kt").contents

        assertTrue(jsonValue, jsonValue.contains("IStringable"))
        assertTrue(jsonValue, jsonValue.contains("fun createNumberValue(input: Double): JsonValue?"))
        assertTrue(jsonValue, jsonValue.contains("fun getNumber(): Double"))
        assertTrue(jsonValue, jsonValue.contains("override fun toString(): String"))
        assertTrue(iJsonValue, iJsonValue.contains("fun getNumber(): Double"))
    }

    @Test
    fun generator_reproduces_reference_json_api_compat_surface_from_real_winmd() {
        // Mirrors the Windows.Data.Json block in .cswinrt/src/Tests/UnitTest/ApiCompatTests.cs.
        val filesByName = generateWindowsDataJsonFromInstalledWinmd()

        val jsonObject = filesByName.getValue("JsonObject.kt").contents
        val iJsonObject = filesByName.getValue("IJsonObject.kt").contents
        val jsonArray = filesByName.getValue("JsonArray.kt").contents
        val iJsonValue = filesByName.getValue("IJsonValue.kt").contents

        assertTrue(jsonObject, jsonObject.contains("fun parse(input: String): JsonObject?"))
        assertTrue(jsonObject, jsonObject.contains("fun getNamedString(name: String, defaultValue: String): String"))
        assertTrue(jsonObject, jsonObject.contains("fun getNamedValue(name: String): JsonValue?"))
        assertTrue(jsonObject, jsonObject.contains("fun getNamedBoolean(name: String, defaultValue: Boolean): Boolean"))
        assertTrue(jsonObject, jsonObject.contains("fun getNamedArray(name: String, defaultValue: JsonArray?): JsonArray?"))
        assertTrue(iJsonObject, iJsonObject.contains("fun getNamedArray(name: String): JsonArray?"))
        assertTrue(jsonArray, jsonArray.contains("public constructor()"))
        assertTrue(iJsonValue, iJsonValue.contains("val valueType: JsonValueType"))
        assertTrue(iJsonValue, iJsonValue.contains("fun getObject(): JsonObject?"))
        assertTrue(jsonObject, jsonObject.contains("override val valueType: JsonValueType"))
        assertTrue(jsonArray, jsonArray.contains("override val valueType: JsonValueType"))
    }

    @Test
    fun generator_reproduces_windows_data_json_smoke_slice_declaration_set() {
        val files = KotlinProjectionGenerator().generate(windowsDataJsonProjectionModel())
        val filesByName = files.associateBy { it.relativePath.substringAfterLast('/') }
        assertEquals(files.size, filesByName.size)

        assertEquals(
            listOf(
                "IJsonArray.kt",
                "IJsonArrayStatics.kt",
                "IJsonErrorStatics.kt",
                "IJsonObject.kt",
                "IJsonObjectStatics.kt",
                "IJsonValue.kt",
                "IJsonValueStatics.kt",
                "JsonArray.kt",
                "JsonError.kt",
                "JsonErrorStatus.kt",
                "JsonObject.kt",
                "JsonValue.kt",
                "JsonValueType.kt",
            ),
            filesByName.keys.sorted(),
        )

        val jsonObject = filesByName.getValue("JsonObject.kt").contents
        val jsonArray = filesByName.getValue("JsonArray.kt").contents
        val jsonValue = filesByName.getValue("JsonValue.kt").contents
        val jsonError = filesByName.getValue("JsonError.kt").contents
        val iJsonObject = filesByName.getValue("IJsonObject.kt").contents
        val iJsonValueStatics = filesByName.getValue("IJsonValueStatics.kt").contents

        assertGeneratedProjectionSuppressions(jsonObject)
        assertGeneratedProjectionSuppressions(iJsonObject)
        assertTrue(jsonObject, jsonObject.contains("public class JsonObject private constructor("))
        assertTrue(jsonObject, jsonObject.contains("internal constructor(_inner: IInspectableReference, __winrtWrapper: Unit)"))
        assertTrue(jsonObject, Regex("""\bIJsonObject\b""").containsMatchIn(jsonObject))
        assertTrue(
            jsonObject,
            jsonObject.contains("WinRTObjectBase<IInspectableReference>(_inner, Metadata.TYPE_HANDLE)"),
        )
        assertFalse(jsonObject, jsonObject.contains("override val primaryTypeHandle"))
        assertFalse(jsonObject, jsonObject.contains("val _inner: IInspectableReference"))
        assertFalse(jsonObject, jsonObject.contains("override val nativeObject"))
        assertTrue(jsonObject, jsonObject.contains("fun setNamedValue(name: String, `value`: JsonValue?)"))
        // CsWinRT code_writers.h compares runtime classes through ThisPtr on the default interface.
        assertTrue(jsonObject, jsonObject.contains("_defaultInterface.pointer == other._defaultInterface.pointer"))
        assertTrue(jsonObject, jsonObject.contains("_defaultInterface.pointer.hashCode()"))
        // Without WinMD row IDs this fixture sorts by signature. Parse is first and CreateStringValue third.
        assertTrue(jsonObject, jsonObject.contains("const val STATIC_PARSE_SLOT: Int = 6\n"))
        val parse = jsonObject.memberBody("fun parse(json: String): JsonObject")
        assertTrue(parse, parse.projectionCallSiteCount() > 0)
        assertTrue(parse, parse.contains("StaticInterfaces.iJsonObjectStatics()"))
        assertTrue(parse, parse.contains("val __winrtCallSiteArgument1: Int = STATIC_PARSE_SLOT"))
        assertTrue(parse, parse.contains("val __winrtCallSiteArgument2: String"))
        assertTrue(jsonObject, jsonObject.contains("public object StaticInterfaces"))
        assertTrue(jsonObject, jsonObject.contains("public const val IJSONOBJECTSTATICS: String = \"Windows.Data.Json.IJsonObjectStatics\""))
        assertTrue(jsonObject, jsonObject.contains("private val _iJsonObjectStatics: IUnknownReference by lazy(LazyThreadSafetyMode.PUBLICATION)"))
        assertSealedJsonObjectDefaultInterface(jsonObject)
        assertTrue(jsonObject, jsonObject.contains("override fun getNamedString(name: String): String"))

        assertTrue(jsonArray, jsonArray.contains("public class JsonArray private constructor("))
        assertTrue(jsonArray, jsonArray.contains("internal constructor(_inner: IInspectableReference, __winrtWrapper: Unit)"))
        assertTrue(jsonArray, jsonArray.contains("fun getStringAt(index: UInt): String"))
        assertTrue(jsonArray, jsonArray.contains("override fun getNumberAt(index: UInt): Double"))
        assertTrue(jsonArray, jsonArray.contains("fun create(): JsonArray"))
        assertTrue(jsonArray, jsonArray.contains("Metadata.wrap("))
        assertTrue(jsonArray, jsonArray.contains("ActivationFactory.activate()"))

        assertTrue(jsonValue, jsonValue.contains("public class JsonValue private constructor("))
        assertTrue(jsonValue, jsonValue.contains("internal constructor(_inner: IInspectableReference, __winrtWrapper: Unit)"))
        assertTrue(jsonValue, jsonValue.contains("fun stringify(): String"))
        assertTrue(jsonValue, jsonValue.contains("override fun getNumber(): Double"))
        assertTrue(jsonValue, jsonValue.contains("const val STATIC_CREATESTRINGVALUE_SLOT: Int = 8\n"))
        val createString = jsonValue.memberBody("fun createStringValue(`value`: String): JsonValue")
        assertTrue(createString, createString.contains("StaticInterfaces.iJsonValueStatics()"))
        assertTrue(createString, createString.contains("val __winrtCallSiteArgument1: Int = STATIC_CREATESTRINGVALUE_SLOT"))
        assertTrue(
            jsonValue,
            jsonValue.contains("JsonValueType.Metadata.fromAbi") ||
                jsonValue.memberBody("override val valueType").contains("_defaultInterface"),
        )
        assertFalse(jsonValue, jsonValue.contains("JsonValueType.Metadata.wrap"))

        assertTrue(jsonError, jsonError.contains("public class JsonError internal constructor("))
        assertTrue(jsonError, jsonError.contains("fun getJsonStatus(hResult: Int): JsonErrorStatus"))
        assertTrue(jsonError, jsonError.projectionCallSiteCount() > 0)
        assertTrue(jsonError, jsonError.contains("winRTProjectionCallSiteArguments("))
        assertFalse(filesByName.containsKey("WinRTModulePlatformAbiCall.kt"))

        assertTrue(iJsonObject, iJsonObject.contains("fun getNamedArray(name: String): JsonArray"))
        assertTrue(iJsonObject, iJsonObject.contains("fun setNamedValue(name: String, `value`: JsonValue?)"))

        assertTrue(iJsonValueStatics, iJsonValueStatics.contains("fun createBooleanValue(`value`: Boolean): JsonValue"))
        assertTrue(iJsonValueStatics, iJsonValueStatics.contains("fun createNumberValue(`value`: Double): JsonValue"))
        assertTrue(iJsonValueStatics, iJsonValueStatics.contains("fun createStringValue(`value`: String): JsonValue"))
    }

    @Test
    fun plans_deterministic_projection_paths_from_metadata_model() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Windows.Data.Json",
                    types = listOf(
                        WinRTTypeDefinition(namespace = "Windows.Data.Json", name = "JsonValue", kind = WinRTTypeKind.RuntimeClass),
                        WinRTTypeDefinition(namespace = "Windows.Data.Json", name = "IJsonValue", kind = WinRTTypeKind.Interface),
                        WinRTTypeDefinition(namespace = "Windows.Data.Json", name = "JsonValueType", kind = WinRTTypeKind.Enum),
                    ),
                ),
            ),
        )

        val plans = KotlinProjectionPlanner().plan(model)

        assertEquals(
            listOf(
                "windows/data/json/IJsonValue.kt",
                "windows/data/json/JsonValue.kt",
                "windows/data/json/JsonValueType.kt",
            ),
            plans.map { it.relativePath },
        )
        assertEquals(
            listOf(
                KotlinProjectionDeclarationKind.Interface,
                KotlinProjectionDeclarationKind.Class,
                KotlinProjectionDeclarationKind.Enum,
            ),
            plans.map { it.declarationKind },
        )
    }

    @Test
    fun renders_runtime_class_and_static_methods_from_metadata_shape() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Windows.Data.Json",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Windows.Data.Json",
                            name = "JsonObject",
                            kind = WinRTTypeKind.RuntimeClass,
                            activation = WinRTActivationShape(
                                staticInterfaceNames = listOf("Windows.Data.Json.IJsonObjectStatics"),
                            ),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "getNamedString",
                                    returnTypeName = "String",
                                    parameters = listOf(WinRTParameterDefinition("name", "String")),
                                ),
                                WinRTMethodDefinition(
                                    name = "parse",
                                    returnTypeName = "JsonObject",
                                    parameters = listOf(WinRTParameterDefinition("json", "String")),
                                    isStatic = true,
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Windows.Data.Json",
                            name = "IJsonObjectStatics",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555555"),
                        ),
                    ),
                ),
            ),
        )

        val file = KotlinProjectionGenerator().generate(model)
            .single { it.relativePath.endsWith("JsonObject.kt") }

        assertEquals("windows/data/json/JsonObject.kt", file.relativePath)
        assertTrue(file.contents.contains("package windows.`data`.json"))
        assertTrue(file.contents.contains("public class JsonObject protected constructor("))
        assertTrue(file.contents.contains("WinRTObjectBase<IInspectableReference>(_inner,"))
        assertFalse(file.contents.contains("val _inner: IInspectableReference"))
        assertTrue(file.contents.contains("WinRT ABI binding is unavailable for method getNamedString"))
        assertTrue(file.contents.contains("companion object"))
        assertTrue(file.contents.contains("WinRT ABI binding is unavailable for method parse"))
        assertFalse(file.contents.contains("Not yet bound to winrt-runtime"))
        assertFalse(file.contents.contains("JsonValueType"))
    }

    @Test
    fun planner_carries_metadata_contract_fields_for_later_generator_passes() {
        val interfaceIid = Guid("11111111-2222-3333-4444-555555555555")
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IWidget",
                            kind = WinRTTypeKind.Interface,
                            iid = interfaceIid,
                            methods = listOf(WinRTMethodDefinition(name = "ping", returnTypeName = "Unit")),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IWidgetStatics",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("66666666-7777-8888-9999-000000000000"),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IComposableWidgetFactory",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("aaaaaaaa-7777-8888-9999-000000000000"),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "Widget",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Sample.Foundation.IWidget",
                            activation = WinRTActivationShape(
                                isActivatable = true,
                                staticInterfaceNames = listOf("Sample.Foundation.IWidgetStatics"),
                                factories = listOf(
                                    WinRTAttributedFactoryShape(
                                        interfaceName = "Sample.Foundation.IComposableWidgetFactory",
                                        kind = WinRTAttributedFactoryKind.Composable,
                                        isVisible = true,
                                    ),
                                ),
                            ),
                            methods = listOf(
                                WinRTMethodDefinition(name = "create", returnTypeName = "Widget", isStatic = true),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val plans = KotlinProjectionPlanner().plan(model)
        val interfacePlan = plans.first { it.type.name == "IWidget" }
        val classPlan = plans.first { it.type.name == "Widget" }

        assertEquals(interfaceIid, interfacePlan.interfaceIid)
        assertEquals("Sample.Foundation.IWidget", classPlan.defaultInterfaceName)
        assertEquals(interfaceIid, classPlan.defaultInterfaceIid)
        assertEquals(listOf("Sample.Foundation.IWidgetStatics"), classPlan.staticInterfaceNames)
        assertEquals(
            listOf(
                KotlinProjectionInterfaceBinding(
                    qualifiedName = "Sample.Foundation.IWidgetStatics",
                    iid = Guid("66666666-7777-8888-9999-000000000000"),
                ),
            ),
            classPlan.staticInterfaceBindings,
        )
        assertTrue(classPlan.implementedInterfaceBindings.isEmpty())
        assertEquals(
            listOf(
                KotlinProjectionComposableFactoryBinding(
                    qualifiedName = "Sample.Foundation.IComposableWidgetFactory",
                    iid = Guid("aaaaaaaa-7777-8888-9999-000000000000"),
                    isVisible = true,
                ),
            ),
            classPlan.composableFactoryBindings,
        )
        assertEquals(
            listOf(KotlinProjectionCompanionKind.Metadata),
            interfacePlan.companionKinds,
        )
        assertEquals(
            listOf(
                KotlinProjectionCompanionKind.Metadata,
                KotlinProjectionCompanionKind.ActivationFactory,
                KotlinProjectionCompanionKind.StaticInterfaces,
                KotlinProjectionCompanionKind.ComposableFactory,
            ),
            classPlan.companionKinds,
        )
    }

    @Test
    fun planner_uses_parameterized_default_interface_iid_for_generic_runtime_class_default_interface() {
        val genericInterfaceIid = Guid("9fc2b0bb-e446-44e2-aa61-9cab8f636af2")
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Windows.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Windows.Foundation",
                            name = "IAsyncOperation",
                            kind = WinRTTypeKind.Interface,
                            iid = genericInterfaceIid,
                            genericParameterCount = 1,
                        ),
                    ),
                ),
                WinRTNamespace(
                    name = "Windows.Storage.Streams",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Windows.Storage.Streams",
                            name = "DataReaderLoadOperation",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Windows.Foundation.IAsyncOperation<UInt>",
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition(
                                    interfaceName = "Windows.Foundation.IAsyncOperation<UInt>",
                                    isDefault = true,
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val plan = KotlinProjectionPlanner().plan(model).single { it.type.name == "DataReaderLoadOperation" }

        assertEquals(
            ParameterizedInterfaceId.createFromSignature(
                WinRTTypeSignature.parameterizedInterface(
                    genericInterfaceIid,
                    WinRTTypeSignature.uint32(),
                ),
            ),
            plan.defaultInterfaceIid,
        )
    }

    @Test
    fun planner_consumes_metadata_handoff_descriptors_for_abi_emission() {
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
                                WinRTMethodDefinition(
                                    name = "Invoke",
                                    returnTypeName = "Unit",
                                    parameters = listOf(WinRTParameterDefinition("message", "String")),
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IWidget",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555555"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "getTitle",
                                    returnTypeName = "String",
                                    parameters = listOf(WinRTParameterDefinition("class", "String")),
                                    methodRowId = 9,
                                ),
                            ),
                            events = listOf(
                                WinRTEventDefinition(
                                    name = "Changed",
                                    delegateTypeName = "Sample.Foundation.WidgetChangedHandler",
                                    addMethodRowId = 10,
                                    removeMethodRowId = 11,
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "Widget",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Sample.Foundation.IWidget",
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "getTitle",
                                    returnTypeName = "String",
                                    parameters = listOf(WinRTParameterDefinition("class", "String")),
                                ),
                            ),
                            events = listOf(
                                WinRTEventDefinition(
                                    name = "Changed",
                                    delegateTypeName = "Sample.Foundation.WidgetChangedHandler",
                                    addMethodName = "add_Changed",
                                    removeMethodName = "remove_Changed",
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val plansByName = KotlinProjectionPlanner().plan(model).associateBy { it.type.name }
        val interfacePlan = plansByName.getValue("IWidget")
        val classPlan = plansByName.getValue("Widget")
        val getTitleSlot = interfacePlan.abiSlotBindings.single { it.constantName == "GETTITLE_SLOT" }
        val getTitleBinding = classPlan.instanceMemberBindings.single { it.bindingName == "GETTITLE_SLOT" }
        val eventDescriptor = classPlan.eventInvokeDescriptors.single { it.eventName == "Changed" }

        assertEquals(6, getTitleSlot.slot)
        assertEquals("getTitle", getTitleSlot.descriptor?.methodName)
        assertEquals("String", getTitleBinding.signatureDescriptor?.projectionReturnTypeName)
        assertEquals("IntPtr", getTitleBinding.signatureDescriptor?.abiReturnTypeName)
        assertEquals("`class`", getTitleBinding.signatureDescriptor?.parameters?.single()?.escapedName)
        assertTrue(getTitleBinding.marshalerPlanDescriptor?.requiresDispose == true)
        assertEquals("Sample.Foundation.WidgetChangedHandler", eventDescriptor.delegateTypeName)
        assertEquals("Invoke", eventDescriptor.invokeMethodName)
        assertTrue(classPlan.typeDeclarationDescriptor.writesWrapperDeclaration)
        assertEquals("WidgetActivationFactory", classPlan.factorySurfaceDescriptor?.activationFactoryCacheName)
        assertEquals(listOf("Sample_Foundation_IWidgetCache"), classPlan.objectReferenceSurfaceDescriptor?.objectReferenceNames)
        assertEquals(emptyList<String>(), classPlan.requiredInterfaceAugmentationDescriptor?.requiredInterfaceNames)
        assertEquals(emptyList<String>(), classPlan.moduleActivationAndAuthoringDescriptor?.moduleActivationFactoryEntries)

        val generatedWidget = KotlinProjectionGenerator().generate(model)
            .single { it.relativePath.endsWith("/Widget.kt") }
            .contents
        assertTrue(generatedWidget, generatedWidget.contains("const val WRITES_WRAPPER_DECLARATION: Boolean = true"))
        assertTrue(generatedWidget, generatedWidget.contains("const val FACTORY_CACHE_NAME: String = \"WidgetActivationFactory\""))
        assertTrue(generatedWidget, generatedWidget.contains("val OBJECT_REFERENCE_NAMES: List<String> = listOf(\"Sample_Foundation_IWidgetCache\")"))
        assertTrue(generatedWidget, generatedWidget.contains("val REQUIRED_INTERFACE_NAMES: List<String> = listOf()"))
    }

    @Test
    fun planner_maps_all_metadata_type_kinds_into_declaration_plans() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(namespace = "Sample.Foundation", name = "Status", kind = WinRTTypeKind.Enum),
                        WinRTTypeDefinition(namespace = "Sample.Foundation", name = "Point", kind = WinRTTypeKind.Struct),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "WidgetHandler",
                            kind = WinRTTypeKind.Delegate,
                            iid = Guid("55555555-2222-3333-4444-555555555555"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "Invoke",
                                    returnTypeName = "Boolean",
                                    parameters = listOf(
                                        WinRTParameterDefinition("title", "String"),
                                        WinRTParameterDefinition("count", "Int"),
                                    ),
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val plans = KotlinProjectionPlanner().plan(model)

        assertEquals(
            listOf(
                KotlinProjectionDeclarationKind.Struct,
                KotlinProjectionDeclarationKind.Enum,
                KotlinProjectionDeclarationKind.Delegate,
            ),
            plans.map { it.declarationKind },
        )
        assertEquals(
            listOf(
                "Point",
                "Status",
                "WidgetHandler",
            ),
            plans.map { it.type.name },
        )
        assertTrue(plans.all { it.companionKinds.isEmpty() })
    }

    @Test
    fun generator_projects_system_object_as_kotlin_object_with_winrt_object_marshaling() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IObjectSource",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555555"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "GetObject",
                                    returnTypeName = "System.Object",
                                    parameters = listOf(WinRTParameterDefinition("input", "System.Object")),
                                ),
                                WinRTMethodDefinition(
                                    name = "EchoObjectAlias",
                                    returnTypeName = "Object",
                                    parameters = listOf(WinRTParameterDefinition("input", "Object")),
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val generated = KotlinProjectionGenerator().generate(model)
        val contents = generated.single { it.relativePath.endsWith("/IObjectSource.kt") }.contents

        assertTrue(contents, contents.contains("fun getObject(input: Any?): Any?"))
        assertTrue(contents, contents.contains("fun echoObjectAlias(input: Any?): Any?"))
        val generatedSource = generated.associateBy { it.relativePath }.combinedContents()
        assertEquals(2, generatedSource.projectionCallSiteCount())
        // Runtime2 WindowsRuntimeObjectReferenceValue: generated input ownership is caller-scoped.
        assertTrue(generatedSource, generatedSource.contains("WinRTObjectMarshaller.createInputMarshaler(__value)"))
        assertTrue(generatedSource, generatedSource.contains("scopedNativeInspectable = true"))
        assertTrue(generatedSource, generatedSource.contains("WinRTObjectMarshaller.fromOwnedAbi(__abi)"))
        assertTrue(generatedSource, generatedSource.contains("@WinRTProjectionAbiType("))
        assertTrue(generatedSource, generatedSource.contains("kind = WinRTProjectionAbiTypeKind.COM_REFERENCE"))
        assertTrue(generatedSource, generatedSource.contains("reference = WinRTProjectionAbiReferenceKind.INSPECTABLE"))
        assertTrue(generatedSource, generatedSource.contains("role = WinRTProjectionAbiCodecRole.CREATE_MARSHALER"))
        assertTrue(generatedSource, generatedSource.contains("role = WinRTProjectionAbiCodecRole.FROM_ABI"))
        assertFalse(contents, contents.contains("fun getObject(input: IInspectableReference): IInspectableReference"))
        assertFalse(contents, contents.contains("fun echoObjectAlias(input: IInspectableReference): IInspectableReference"))
    }

    @Test
    fun planner_tracks_reference_declaration_ownership_traits() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "WidgetAttribute",
                            kind = WinRTTypeKind.RuntimeClass,
                            baseTypeName = "System.Attribute",
                            isAttributeType = true,
                            isSealedType = true,
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IWidgetOverrides",
                            kind = WinRTTypeKind.Interface,
                            isExclusiveTo = true,
                            iid = Guid("aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee"),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "InternalContract",
                            kind = WinRTTypeKind.Interface,
                            isProjectionInternal = true,
                            iid = Guid("11111111-bbbb-cccc-dddd-eeeeeeeeeeee"),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "WidgetContract",
                            kind = WinRTTypeKind.Struct,
                            isApiContract = true,
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "WidgetStatics",
                            kind = WinRTTypeKind.RuntimeClass,
                            isStaticType = true,
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "Widget",
                            kind = WinRTTypeKind.RuntimeClass,
                            isSealedType = true,
                        ),
                    ),
                ),
            ),
        )

        val plansByName = KotlinProjectionPlanner().plan(model).associateBy { it.type.name }

        assertEquals(
            listOf(KotlinProjectionSpecializationKind.AttributeClass),
            plansByName.getValue("WidgetAttribute").specializationKinds,
        )
        assertEquals(
            listOf(KotlinProjectionModifier.Sealed),
            plansByName.getValue("WidgetAttribute").modifiers,
        )
        assertTrue(plansByName.getValue("WidgetAttribute").companionKinds.isEmpty())

        assertEquals(KotlinProjectionVisibility.Internal, plansByName.getValue("IWidgetOverrides").visibility)
        assertEquals(
            listOf(KotlinProjectionSpecializationKind.ExclusiveInterface),
            plansByName.getValue("IWidgetOverrides").specializationKinds,
        )
        assertEquals(
            listOf(KotlinProjectionCompanionKind.Metadata),
            plansByName.getValue("IWidgetOverrides").companionKinds,
        )

        assertEquals(KotlinProjectionVisibility.Internal, plansByName.getValue("InternalContract").visibility)
        assertEquals(
            listOf(
                KotlinProjectionSpecializationKind.ProjectionInternal,
            ),
            plansByName.getValue("InternalContract").specializationKinds,
        )
        assertEquals(
            listOf(KotlinProjectionCompanionKind.Metadata),
            plansByName.getValue("InternalContract").companionKinds,
        )

        assertEquals(
            listOf(KotlinProjectionSpecializationKind.ApiContract),
            plansByName.getValue("WidgetContract").specializationKinds,
        )
        assertEquals(KotlinProjectionDeclarationKind.Enum, plansByName.getValue("WidgetContract").declarationKind)
        assertTrue(plansByName.getValue("WidgetContract").companionKinds.isEmpty())

        assertEquals(
            listOf(KotlinProjectionSpecializationKind.StaticClass),
            plansByName.getValue("WidgetStatics").specializationKinds,
        )
        assertEquals(
            listOf(KotlinProjectionModifier.Static),
            plansByName.getValue("WidgetStatics").modifiers,
        )
        assertTrue(plansByName.getValue("WidgetStatics").companionKinds.isEmpty())

        assertEquals(
            listOf(KotlinProjectionModifier.Sealed),
            plansByName.getValue("Widget").modifiers,
        )
    }

    @Test
    fun generator_renders_shells_for_non_class_declarations() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(namespace = "Sample.Foundation", name = "Status", kind = WinRTTypeKind.Enum),
                        WinRTTypeDefinition(namespace = "Sample.Foundation", name = "Point", kind = WinRTTypeKind.Struct),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "WidgetHandler",
                            kind = WinRTTypeKind.Delegate,
                            iid = Guid("55555555-2222-3333-4444-555555555555"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "Invoke",
                                    returnTypeName = "Boolean",
                                    parameters = listOf(
                                        WinRTParameterDefinition("title", "String"),
                                        WinRTParameterDefinition("count", "Int"),
                                    ),
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val filesByName = KotlinProjectionGenerator().generate(model).associateBy { it.relativePath.substringAfterLast('/') }

        assertTrue(filesByName.getValue("Status.kt").contents.contains("class Status"))
        assertTrue(filesByName.getValue("Point.kt").contents.contains("class Point"))
        assertTrue(filesByName.getValue("WidgetHandler.kt").contents.contains("fun interface WidgetHandler"))
        assertTrue(filesByName.getValue("WidgetHandler.kt").contents.contains("public operator fun invoke(title: String, count: Int): Boolean"))
    }

    @Test
    fun generator_projects_flags_enums_as_bitmask_value_types() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Windows.System",
                    types = listOf(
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

        val contents = KotlinProjectionGenerator().generate(model)
            .single { it.relativePath.endsWith("VirtualKeyModifiers.kt") }
            .contents

        assertTrue(contents, contents.contains("@JvmInline"))
        assertTrue(contents, contents.contains("public value class VirtualKeyModifiers("))
        assertTrue(contents, contents.contains(") : WinRTUInt32EnumValue"))
        assertTrue(contents, contents.contains("override val abiValue: UInt"))
        assertTrue(contents, contents.contains("@get:WinRTEnumConstant(valueBits = 1L)"))
        assertTrue(contents, contents.contains("public val Control: VirtualKeyModifiers = VirtualKeyModifiers(1.toUInt())"))
        assertTrue(contents, contents.contains("public fun fromAbi(abiValue: UInt): VirtualKeyModifiers"))
        assertTrue(contents, contents.contains("VirtualKeyModifiers(abiValue)"))
        assertTrue(contents, contents.contains("public operator fun contains(flag: VirtualKeyModifiers): Boolean {"))
        assertTrue(contents, contents.contains("val masked = abiValue and flag.abiValue"))
        assertTrue(contents, contents.contains("return masked == flag.abiValue"))
        assertTrue(contents, contents.contains("public fun hasFlag(flag: VirtualKeyModifiers): Boolean"))
        assertTrue(contents, contents.contains("public infix fun or(other: VirtualKeyModifiers): VirtualKeyModifiers"))
        assertTrue(contents, contents.contains("Projections.registerUInt32EnumType("))
        assertTrue(contents, contents.contains("signature = \"enum(Windows.System.VirtualKeyModifiers;u4)\""))
        assertTrue(contents, contents.contains("enumEntries = arrayOf(None, Control, Shift)"))
        assertFalse(contents, contents.contains("abiValue = { value ->"))
        assertFalse(contents, contents.contains("internal fun register()"))
        assertFalse(contents, contents.contains("enum class VirtualKeyModifiers"))
        assertFalse(contents, contents.contains("Unknown Windows.System.VirtualKeyModifiers ABI value"))
    }

    @Test
    fun generator_projects_ordinary_enums_as_open_abi_value_types() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Windows.System",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Windows.System",
                            name = "VirtualKey",
                            kind = WinRTTypeKind.Enum,
                            enumUnderlyingType = WinRTIntegralType.Int32,
                            enumMembers = listOf(
                                WinRTEnumMemberDefinition("None", 0u),
                                WinRTEnumMemberDefinition("LeftButton", 1u),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val contents = KotlinProjectionGenerator().generate(model)
            .single { it.relativePath.endsWith("VirtualKey.kt") }
            .contents

        assertTrue(contents, contents.contains("@JvmInline"))
        assertTrue(contents, contents.contains("public value class VirtualKey("))
        assertTrue(contents, contents.contains(") : WinRTInt32EnumValue"))
        assertTrue(contents, contents.contains("override val abiValue: Int"))
        assertTrue(contents, contents.contains("@get:WinRTEnumConstant(valueBits = 1L)"))
        assertTrue(contents, contents.contains("public val LeftButton: VirtualKey = VirtualKey(1)"))
        assertTrue(contents, contents.contains("public fun fromAbi(abiValue: Int): VirtualKey"))
        assertTrue(contents, contents.contains("VirtualKey(abiValue)"))
        assertTrue(contents, contents.contains("Projections.registerInt32EnumType("))
        assertTrue(contents, contents.contains("signature = \"enum(Windows.System.VirtualKey;i4)\""))
        assertTrue(contents, contents.contains("enumEntries = arrayOf(None, LeftButton)"))
        assertFalse(contents, contents.contains("abiValue = { value ->"))
        assertFalse(contents, contents.contains("internal fun register()"))
        assertFalse(contents, contents.contains("enum class VirtualKey"))
        assertFalse(contents, contents.contains("entries.forEach"))
        assertFalse(contents, contents.contains("Unknown Windows.System.VirtualKey ABI value"))
    }

    @Test
    fun authoring_ccw_decodes_and_writes_uint32_flags_enums_through_unsigned_carrier() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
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
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IWidget",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555571"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "EchoFlags",
                                    returnTypeName = "Sample.Foundation.WidgetFlags",
                                    methodRowId = 5,
                                    parameters = listOf(
                                        WinRTParameterDefinition("flags", "Sample.Foundation.WidgetFlags"),
                                    ),
                                ),
                            ),
                        ),
                        sampleWidget(overridable = true),
                    ),
                ),
            ),
        )

        val ccwFactories = KotlinProjectionGenerator(
            emitSupportFiles = true,
            projectionContext = WinRTMetadataProjectionContext(sources = emptyList(), component = true),
        )
            .generate(model)
            .single { it.relativePath.endsWith("WinRTAuthoringCcwFactories.kt") }
            .contents

        val normalizedCcwFactories = ccwFactories.normalizedSource()
        assertTrue(
            ccwFactories,
            normalizedCcwFactories.contains(
                "@WinRTProjectionInboundCallSite(returnAbiType = \"Sample.Foundation.WidgetFlags\")",
            ),
        )
        assertTrue(
            ccwFactories,
            normalizedCcwFactories.contains(
                "@WinRTProjectionParameter(abiType = \"Sample.Foundation.WidgetFlags\") __arg0: WidgetFlags",
            ),
        )
        assertTrue(ccwFactories, normalizedCcwFactories.contains("WidgetFlags = (value.__winrtAuthoringInvokeEchoFlags(__arg0)).also"))
        assertEquals(1, Regex("TODO\\(").findAll(ccwFactories).count())
        assertFalse(ccwFactories, ccwFactories.contains("rawArgs"))
        assertFalse(ccwFactories, ccwFactories.contains("WidgetFlags.Metadata.fromAbi"))
        assertFalse(ccwFactories, ccwFactories.contains("WidgetFlags.Metadata.toAbi"))
    }

    @Test
    fun authoring_ccw_decodes_winui_type_name_custom_struct_arguments_through_runtime_marshaler() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IWidget",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555572"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "GetMetadata",
                                    returnTypeName = "Unit",
                                    methodRowId = 5,
                                    parameters = listOf(
                                        WinRTParameterDefinition("forType", "Windows.UI.Xaml.Interop.TypeName"),
                                    ),
                                ),
                            ),
                        ),
                        sampleWidget(),
                    ),
                ),
            ),
        )

        val ccwFactories = KotlinProjectionGenerator(
            emitSupportFiles = true,
            projectionContext = WinRTMetadataProjectionContext(sources = emptyList(), component = true),
        )
            .generate(model)
            .single { it.relativePath.endsWith("WinRTAuthoringCcwFactories.kt") }
            .contents

        assertTrue(ccwFactories, ccwFactories.contains("ComAbiValueKind.Struct(NativeAbiLayout.TYPE_NAME)"))
        assertTrue(
            ccwFactories,
            ccwFactories.normalizedSource().contains(
                "WinRTSystemProjectionMarshalers.typeNameFromAbi(rawArgs[0] as RawAddress)",
            ),
        )
        assertFalse(ccwFactories, ccwFactories.contains("Unsupported authored ABI struct argument Struct(Windows.UI.Xaml.Interop.TypeName)"))
        assertFalse(ccwFactories, ccwFactories.contains("unsupportedAuthoringAbi"))
    }

    @Test
    fun authoring_ccw_writes_mapped_vector_runtime_class_returns_through_common_collection_projection() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IWidgetItem",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555573"),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "WidgetItem",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Sample.Foundation.IWidgetItem",
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition(
                                    interfaceName = "Sample.Foundation.IWidgetItem",
                                    isDefault = true,
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IWidget",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555574"),
                            properties = listOf(
                                WinRTPropertyDefinition(
                                    name = "Items",
                                    typeName = "Windows.Foundation.Collections.IVector<Sample.Foundation.WidgetItem>",
                                    getterMethodName = "get_Items",
                                    getterMethodRowId = 5,
                                ),
                            ),
                        ),
                        sampleWidget(),
                    ),
                ),
            ),
        )

        val ccwFactories = KotlinProjectionGenerator(
            emitSupportFiles = true,
            projectionContext = WinRTMetadataProjectionContext(sources = emptyList(), component = true),
        )
            .generate(model)
            .single { it.relativePath.endsWith("WinRTAuthoringCcwFactories.kt") }
            .contents

        assertTrue(ccwFactories, ccwFactories.contains("WinRTListProjection.fromManaged(__result"))
        assertTrue(ccwFactories, ccwFactories.contains("WinRTReferenceValueAdapters.generatedRuntimeClass(WidgetItem::class"))
        assertTrue(ccwFactories, ccwFactories.contains("WidgetItem.Metadata.TYPE_HANDLE"))
        assertTrue(ccwFactories, ccwFactories.contains("PlatformAbi.writePointer(rawArgs[0] as RawAddress"))
        assertFalse(ccwFactories, ccwFactories.contains("collection Vector(Sample.Foundation.WidgetItem) uses unsupported authored ABI shape"))
        assertFalse(ccwFactories, ccwFactories.contains("unsupportedAuthoringAbi"))
        assertFalse(ccwFactories, ccwFactories.contains("ComVtableInvoker.invokeGenericArgs"))
    }

    @Test
    fun authoring_ccw_validates_overridable_map_view_key_value_pair_returns_before_support_rendering() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IResourceCandidate",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555580"),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "ResourceCandidate",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Sample.Foundation.IResourceCandidate",
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition(
                                    interfaceName = "Sample.Foundation.IResourceCandidate",
                                    isDefault = true,
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IResourceMap",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555581"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "GetValueByIndex",
                                    returnTypeName = "Windows.Foundation.Collections.IKeyValuePair<String, Sample.Foundation.ResourceCandidate>",
                                    methodRowId = 32,
                                    parameters = listOf(
                                        WinRTParameterDefinition("index", "UInt"),
                                    ),
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "ResourceMap",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Sample.Foundation.IResourceMap",
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition(
                                    interfaceName = "Sample.Foundation.IResourceMap",
                                    isDefault = true,
                                    isOverridable = true,
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val filesByName = KotlinProjectionGenerator(
            emitSupportFiles = true,
            projectionContext = WinRTMetadataProjectionContext(sources = emptyList(), component = true),
        )
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
        val ccwFactories = filesByName.getValue("WinRTAuthoringCcwFactories.kt").contents
        val customQiPlan = filesByName.getValue("WinRTAuthoringCustomQueryInterfacePlan.kt").contents

        assertTrue(customQiPlan.contains("overridableInterfaceNames = listOf(\"Sample.Foundation.IResourceMap\")"))
        assertTrue(ccwFactories, ccwFactories.contains("ComMethodSignature.of(ComAbiValueKind.Int32, ComAbiValueKind.Pointer)"))
        assertTrue(ccwFactories, ccwFactories.contains("value.__winrtAuthoringInvokeGetValueByIndex(__arg0)"))
        assertTrue(ccwFactories, ccwFactories.contains("winRTKeyValuePairAdapter(WinRTReferenceValueAdapters.string"))
        assertTrue(ccwFactories, ccwFactories.contains("WinRTReferenceValueAdapters.generatedRuntimeClass(ResourceCandidate::class"))
        assertTrue(ccwFactories, ccwFactories.contains("ResourceCandidate.Metadata.TYPE_HANDLE"))
        assertTrue(ccwFactories, ccwFactories.contains("createOutputMarshaler(__result).use"))
        assertTrue(ccwFactories, ccwFactories.contains("PlatformAbi.writePointer(rawArgs[1] as RawAddress"))
        assertFalse(ccwFactories, ccwFactories.contains("return KeyValuePair(String,Sample.Foundation.ResourceCandidate) uses unsupported authored ABI shape"))
        assertFalse(ccwFactories, ccwFactories.contains("Unsupported authored ABI return KeyValuePair"))
        assertFalse(ccwFactories, ccwFactories.contains("unsupportedAuthoringAbi"))
    }

    @Test
    fun authoring_ccw_decodes_reachable_overridable_collection_parameters_before_support_rendering() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IResourceMap",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555582"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "Configure",
                                    returnTypeName = "Unit",
                                    methodRowId = 33,
                                    parameters = listOf(
                                        WinRTParameterDefinition(
                                            name = "values",
                                            typeName = "Windows.Foundation.Collections.IIterable<String>",
                                        ),
                                        WinRTParameterDefinition(
                                            name = "lookup",
                                            typeName = "Windows.Foundation.Collections.IMapView<String, Int>",
                                        ),
                                        WinRTParameterDefinition(
                                            name = "entry",
                                            typeName = "Windows.Foundation.Collections.IKeyValuePair<String, Int>",
                                        ),
                                        WinRTParameterDefinition(
                                            name = "bindable",
                                            typeName = "Microsoft.UI.Xaml.Interop.IBindableVector",
                                        ),
                                        WinRTParameterDefinition(
                                            name = "pending",
                                            typeName = "Windows.Foundation.IAsyncOperation<Int>",
                                        ),
                                    ),
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "ResourceMap",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Sample.Foundation.IResourceMap",
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition(
                                    interfaceName = "Sample.Foundation.IResourceMap",
                                    isDefault = true,
                                    isOverridable = true,
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val filesByName = KotlinProjectionGenerator(
            emitSupportFiles = true,
            projectionContext = WinRTMetadataProjectionContext(sources = emptyList(), component = true),
        )
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
        val ccwFactories = filesByName.getValue("WinRTAuthoringCcwFactories.kt").contents
        val customQiPlan = filesByName.getValue("WinRTAuthoringCustomQueryInterfacePlan.kt").contents

        assertTrue(customQiPlan.contains("overridableInterfaceNames = listOf(\"Sample.Foundation.IResourceMap\")"))
        assertTrue(ccwFactories, ccwFactories.normalizedSource().contains("WinRTIterableProjection.fromBorrowedAbi(rawArgs[0] as RawAddress"))
        assertTrue(ccwFactories, ccwFactories.normalizedSource().contains("WinRTReadOnlyDictionaryProjection.fromBorrowedAbi(rawArgs[1] as RawAddress"))
        assertTrue(ccwFactories, ccwFactories.contains("winRTKeyValuePairAdapter(WinRTReferenceValueAdapters.string"))
        assertTrue(ccwFactories, ccwFactories.contains(").projectAbi(rawArgs[2] as RawAddress)"))
        assertTrue(ccwFactories, ccwFactories.normalizedSource().contains("WinRTBindableVectorProjection.fromBorrowedAbi(rawArgs[3] as RawAddress)"))
        assertTrue(ccwFactories, ccwFactories.contains("WinRTAsyncProjectionInterop.fromBorrowedOperation<Int>"))
        assertTrue(ccwFactories, ccwFactories.contains("pointer = rawArgs[4] as RawAddress"))
        assertTrue(ccwFactories, ccwFactories.contains("value.__winrtAuthoringInvokeConfigure(__arg0, __arg1, __arg2, __arg3, __arg4)"))
        assertFalse(ccwFactories, ccwFactories.contains("uses unsupported authored ABI shape"))
        assertFalse(ccwFactories, ccwFactories.contains("Unsupported authored ABI argument"))
        assertFalse(ccwFactories, ccwFactories.contains("unsupportedAuthoringAbi"))
    }

    @Test
    fun generator_rejects_reachable_overridable_ccw_collection_parameters_with_unrenderable_adapters_before_support_rendering() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "WidgetHandler",
                            kind = WinRTTypeKind.Delegate,
                            iid = Guid("11111111-2222-3333-4444-555555555583"),
                            methods = listOf(
                                WinRTMethodDefinition(name = "Invoke", returnTypeName = "Unit"),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IResourceMap",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555584"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "LoadAll",
                                    returnTypeName = "Unit",
                                    methodRowId = 34,
                                    parameters = listOf(
                                        WinRTParameterDefinition(
                                            name = "handlers",
                                            typeName = "Windows.Foundation.Collections.IIterable<Sample.Foundation.WidgetHandler>",
                                        ),
                                    ),
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "ResourceMap",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Sample.Foundation.IResourceMap",
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition(
                                    interfaceName = "Sample.Foundation.IResourceMap",
                                    isDefault = true,
                                    isOverridable = true,
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val error = runCatching {
            KotlinProjectionGenerator(
                emitSupportFiles = true,
                projectionContext = WinRTMetadataProjectionContext(sources = emptyList(), component = true),
            ).generate(model)
        }.exceptionOrNull()
        val message = error?.message.orEmpty()

        assertNotNull(error)
        assertTrue(error is IllegalArgumentException)
        assertTrue(
            message,
            message.contains(
                "Generator requires authored runtime class Sample.Foundation.ResourceMap CCW binding Sample.Foundation.IResourceMap.LOADALL_SLOT to use supported authored ABI metadata before support rendering; unsupported parameter handlers collection Iterable(Sample.Foundation.WidgetHandler) uses unsupported authored ABI shape.",
            ),
        )
    }

    @Test
    fun authoring_ccw_writes_async_operation_returns_through_existing_async_reference() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "WidgetResult",
                            kind = WinRTTypeKind.Enum,
                            enumUnderlyingType = WinRTIntegralType.Int32,
                            enumMembers = listOf(
                                WinRTEnumMemberDefinition("None", 0u),
                                WinRTEnumMemberDefinition("Accepted", 1u),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IWidget",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555575"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "StartDragAsync",
                                    returnTypeName = "Windows.Foundation.IAsyncOperation<Sample.Foundation.WidgetResult>",
                                    methodRowId = 5,
                                ),
                            ),
                        ),
                        sampleWidget(),
                    ),
                ),
            ),
        )

        val files = KotlinProjectionGenerator(
            emitSupportFiles = true,
            projectionContext = WinRTMetadataProjectionContext(sources = emptyList(), component = true),
        ).generate(model)
        val ccwFactories = files.single { it.relativePath.endsWith("WinRTAuthoringCcwFactories.kt") }.contents
        val iid = ParameterizedInterfaceId.createFromParameterizedInterface(
            io.github.composefluent.winrt.runtime.WinRTAsyncInterfaceIds.IAsyncOperationGeneric,
            WinRTTypeSignature.enum("Sample.Foundation.WidgetResult", WinRTTypeSignature.int32()),
        )
        val resultIid = Regex("""detachCCWForObject\(__result,\s*WinRTModulePlatformAbiCall\.(metadata_[a-f0-9]{16})\)""")
        val metadata = requireNotNull(resultIid.find(ccwFactories)) { ccwFactories }.groupValues[1]
        val support = files.single { it.relativePath.endsWith("WinRTModulePlatformAbiCall.kt") }.contents
        assertTrue(support, support.contains("val $metadata: Guid = Guid(\"$iid\")"))
        assertFalse(ccwFactories, ccwFactories.contains("WinRTAsyncOperationReference.interfaceId("))
        assertTrue(ccwFactories, ccwFactories.contains("PlatformAbi.writePointer(rawArgs[0] as RawAddress"))
        assertFalse(ccwFactories, ccwFactories.contains("unsupported return IAsyncOperation(Sample.Foundation.WidgetResult)"))
        assertFalse(ccwFactories, ccwFactories.contains("unsupportedAuthoringAbi"))
        assertFalse(ccwFactories, ccwFactories.contains("ComVtableInvoker.invokeGenericArgs"))
    }

    @Test
    fun authoring_ccw_writes_nullable_boolean_reference_returns_through_runtime_reference_projection() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IWidget",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555576"),
                            properties = listOf(
                                WinRTPropertyDefinition(
                                    name = "IsSynchronized",
                                    typeName = "Windows.Foundation.IReference<Boolean>",
                                    getterMethodName = "get_IsSynchronized",
                                    getterMethodRowId = 5,
                                ),
                            ),
                        ),
                        sampleWidget(),
                    ),
                ),
            ),
        )

        val ccwFactories = KotlinProjectionGenerator(
            emitSupportFiles = true,
            projectionContext = WinRTMetadataProjectionContext(sources = emptyList(), component = true),
        )
            .generate(model)
            .single { it.relativePath.endsWith("WinRTAuthoringCcwFactories.kt") }
            .contents

        assertTrue(ccwFactories, ccwFactories.contains("WinRTReferenceProjection.fromManaged(__result"))
        assertTrue(ccwFactories, ccwFactories.contains("ParameterizedInterfaceId.createFromParameterizedInterface("))
        assertTrue(ccwFactories, ccwFactories.contains("WinRTTypeSignature.boolean()"))
        assertTrue(ccwFactories, ccwFactories.contains("PlatformAbi.writePointer(rawArgs[0] as RawAddress"))
        assertFalse(ccwFactories, ccwFactories.contains("return IReference(Boolean) uses unsupported authored ABI shape"))
        assertFalse(ccwFactories, ccwFactories.contains("unsupportedAuthoringAbi"))
        assertFalse(ccwFactories, ccwFactories.contains("ComVtableInvoker.invokeGenericArgs"))
    }

    @Test
    fun authoring_ccw_decodes_reference_parameters_through_runtime_reference_projection() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IWidget",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555577"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "Configure",
                                    returnTypeName = "Unit",
                                    methodRowId = 6,
                                    parameters = listOf(
                                        WinRTParameterDefinition(
                                            name = "enabled",
                                            typeName = "Windows.Foundation.IReference<Boolean>",
                                        ),
                                        WinRTParameterDefinition(
                                            name = "names",
                                            typeName = "Windows.Foundation.IReferenceArray<String>",
                                        ),
                                    ),
                                ),
                            ),
                        ),
                        sampleWidget(overridable = true),
                    ),
                ),
            ),
        )

        val filesByName = KotlinProjectionGenerator(
            emitSupportFiles = true,
            projectionContext = WinRTMetadataProjectionContext(sources = emptyList(), component = true),
        )
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
        val ccwFactories = filesByName.getValue("WinRTAuthoringCcwFactories.kt").contents
        val customQiPlan = filesByName.getValue("WinRTAuthoringCustomQueryInterfacePlan.kt").contents

        assertTrue(customQiPlan.contains("overridableInterfaceNames = listOf(\"Sample.Foundation.IWidget\")"))
        assertTrue(ccwFactories, ccwFactories.contains("WinRTReferenceProjection.fromAbi(rawArgs[0] as RawAddress"))
        assertTrue(ccwFactories, ccwFactories.contains("WinRTReferenceArrayProjection.fromAbi(rawArgs[1] as RawAddress"))
        assertTrue(ccwFactories, ccwFactories.contains("ParameterizedInterfaceId.createFromParameterizedInterface("))
        assertTrue(ccwFactories, ccwFactories.contains("WinRTTypeSignature.boolean()"))
        assertTrue(ccwFactories, ccwFactories.contains("WinRTTypeSignature.string()"))
        assertTrue(ccwFactories, ccwFactories.contains("value.__winrtAuthoringInvokeConfigure(__arg0, __arg1)"))
        assertFalse(ccwFactories, ccwFactories.contains("argument IReference(Boolean) uses unsupported authored ABI shape"))
        assertFalse(ccwFactories, ccwFactories.contains("argument IReferenceArray(String) uses unsupported authored ABI shape"))
        assertFalse(ccwFactories, ccwFactories.contains("Unsupported authored ABI argument"))
        assertFalse(ccwFactories, ccwFactories.contains("unsupportedAuthoringAbi"))
    }

    @Test
    fun authoring_ccw_decodes_and_writes_property_value_through_runtime_value_projection() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IWidget",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555578"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "Normalize",
                                    returnTypeName = "Windows.Foundation.IPropertyValue",
                                    methodRowId = 7,
                                    parameters = listOf(
                                        WinRTParameterDefinition(
                                            name = "value",
                                            typeName = "Windows.Foundation.IPropertyValue",
                                        ),
                                    ),
                                ),
                            ),
                        ),
                        sampleWidget(overridable = true),
                    ),
                ),
            ),
        )

        val filesByName = KotlinProjectionGenerator(
            emitSupportFiles = true,
            projectionContext = WinRTMetadataProjectionContext(sources = emptyList(), component = true),
        )
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
        val ccwFactories = filesByName.getValue("WinRTAuthoringCcwFactories.kt").contents
        val customQiPlan = filesByName.getValue("WinRTAuthoringCustomQueryInterfacePlan.kt").contents

        assertFalse(filesByName.containsKey("IPropertyValue.kt"))
        assertTrue(customQiPlan.contains("overridableInterfaceNames = listOf(\"Sample.Foundation.IWidget\")"))
        assertTrue(ccwFactories, ccwFactories.contains("ComMethodSignature.of(ComAbiValueKind.Pointer, ComAbiValueKind.Pointer)"))
        assertTrue(
            ccwFactories,
            ccwFactories.normalizedSource().contains(
                "WinRTPropertyValueProjection.tryFromBorrowedAbi(rawArgs[0] as RawAddress)",
            ),
        )
        assertTrue(ccwFactories, ccwFactories.contains("value.__winrtAuthoringInvokeNormalize(__arg0)"))
        assertTrue(ccwFactories, ccwFactories.contains("WinRTPropertyValueProjection.fromManaged(__result)"))
        assertTrue(ccwFactories, ccwFactories.contains("PlatformAbi.writePointer(rawArgs[1] as RawAddress"))
        assertFalse(ccwFactories, ccwFactories.contains("IPropertyValue uses unsupported authored ABI shape"))
        assertFalse(ccwFactories, ccwFactories.contains("Unsupported authored ABI argument"))
        assertFalse(ccwFactories, ccwFactories.contains("Unsupported authored ABI return"))
        assertFalse(ccwFactories, ccwFactories.contains("unsupportedAuthoringAbi"))
    }

    @Test
    fun authoring_ccw_decodes_and_writes_runtime_owned_custom_objects_through_system_projection_marshalers() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IWidget",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555579"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "NormalizeCommand",
                                    returnTypeName = "Microsoft.UI.Xaml.Input.ICommand",
                                    methodRowId = 8,
                                    parameters = listOf(
                                        WinRTParameterDefinition(
                                            name = "value",
                                            typeName = "Microsoft.UI.Xaml.Input.ICommand",
                                        ),
                                    ),
                                ),
                            ),
                        ),
                        sampleWidget(overridable = true),
                    ),
                ),
            ),
        )

        val filesByName = KotlinProjectionGenerator(
            emitSupportFiles = true,
            projectionContext = WinRTMetadataProjectionContext(sources = emptyList(), component = true),
        )
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
        val ccwFactories = filesByName.getValue("WinRTAuthoringCcwFactories.kt").contents
        val customQiPlan = filesByName.getValue("WinRTAuthoringCustomQueryInterfacePlan.kt").contents

        assertTrue(customQiPlan.contains("overridableInterfaceNames = listOf(\"Sample.Foundation.IWidget\")"))
        assertTrue(
            ccwFactories,
            ccwFactories.normalizedSource().contains(
                "WinRTSystemProjectionMarshalers.objectFromAbi(rawArgs[0] as RawAddress",
            ),
        )
        assertTrue(ccwFactories, ccwFactories.contains("value.__winrtAuthoringInvokeNormalizeCommand(__arg0)"))
        val commandType = Regex("""detachCCWForObject\(__result,\s*WinRTModulePlatformAbiCall\.(metadata_[a-f0-9]{16})\.interfaceId\)""")
        val handle = requireNotNull(commandType.find(ccwFactories)) { ccwFactories }.groupValues[1]
        val support = filesByName.getValue("WinRTModulePlatformAbiCall.kt").contents.normalizedSource()
        assertTrue(support, support.contains(
            """val $handle: WinRTTypeHandle = WinRTTypeHandle("microsoft.ui.xaml.input.ICommand", Guid("E5AF3542-CA67-4081-995B-709DD13792DF"))""",
        ))
        assertTrue(ccwFactories, ccwFactories.contains("PlatformAbi.writePointer(rawArgs[1] as RawAddress"))
        assertFalse(ccwFactories, ccwFactories.contains("ICommand.Metadata.wrap"))
        assertFalse(ccwFactories, ccwFactories.contains("__returnReference.acquireOwnedPointer()"))
        assertFalse(ccwFactories, ccwFactories.contains("ICommand uses unsupported authored ABI shape"))
        assertFalse(ccwFactories, ccwFactories.contains("Unsupported authored ABI argument"))
        assertFalse(ccwFactories, ccwFactories.contains("Unsupported authored ABI return"))
        assertFalse(ccwFactories, ccwFactories.contains("unsupportedAuthoringAbi"))
    }

    @Test
    fun authoring_ccw_writes_bindable_collection_returns_through_runtime_projection() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IWidget",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555585"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "Snapshot",
                                    returnTypeName = "Windows.UI.Xaml.Interop.IBindableVectorView",
                                    methodRowId = 9,
                                    parameters = listOf(
                                        WinRTParameterDefinition(
                                            name = "items",
                                            typeName = "Microsoft.UI.Xaml.Interop.IBindableVector",
                                        ),
                                    ),
                                ),
                            ),
                        ),
                        sampleWidget(overridable = true),
                    ),
                ),
            ),
        )

        val filesByName = KotlinProjectionGenerator(
            emitSupportFiles = true,
            projectionContext = WinRTMetadataProjectionContext(sources = emptyList(), component = true),
        )
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
        val ccwFactories = filesByName.getValue("WinRTAuthoringCcwFactories.kt").contents
        val customQiPlan = filesByName.getValue("WinRTAuthoringCustomQueryInterfacePlan.kt").contents

        assertTrue(customQiPlan.contains("overridableInterfaceNames = listOf(\"Sample.Foundation.IWidget\")"))
        assertTrue(ccwFactories, ccwFactories.normalizedSource().contains("WinRTBindableVectorProjection.fromBorrowedAbi(rawArgs[0] as RawAddress)"))
        assertTrue(ccwFactories, ccwFactories.contains("value.__winrtAuthoringInvokeSnapshot(__arg0)"))
        assertTrue(ccwFactories, ccwFactories.contains("WinRTBindableVectorViewProjection.fromManaged(__result)"))
        assertTrue(ccwFactories, ccwFactories.contains("PlatformAbi.writePointer(rawArgs[1] as RawAddress"))
        assertFalse(ccwFactories, ccwFactories.contains("IBindableVectorView uses unsupported authored ABI shape"))
        assertFalse(ccwFactories, ccwFactories.contains("Unsupported authored ABI return"))
        assertFalse(ccwFactories, ccwFactories.contains("unsupportedAuthoringAbi"))
    }

    @Test
    fun renderer_uses_visibility_modifiers_and_metadata_companion_shells() {
        val contract = WinRTTypeDefinition(
            namespace = "Sample.Foundation",
            name = "IWidget",
            kind = WinRTTypeKind.Interface,
            iid = Guid("22222222-2222-3333-4444-555555555555"),
            methods = listOf(
                WinRTMethodDefinition(
                    name = "Rename",
                    returnTypeName = "String",
                    parameters = listOf(WinRTParameterDefinition("value", "String")),
                    methodRowId = 25,
                ),
                WinRTMethodDefinition(
                    name = "Rename",
                    returnTypeName = "String",
                    parameters = listOf(
                        WinRTParameterDefinition("value", "String"),
                        WinRTParameterDefinition("culture", "String"),
                    ),
                    methodRowId = 26,
                ),
                WinRTMethodDefinition(
                    name = "ReceiveNamesForPrefix",
                    returnTypeName = "Unit",
                    parameters = listOf(
                        WinRTParameterDefinition("prefix", "String"),
                        WinRTParameterDefinition("names", "Array<String>", typeIsByRef = true, isOutParameter = true),
                    ),
                    methodRowId = 27,
                ),
            ),
            properties = listOf(
                WinRTPropertyDefinition(
                    name = "Name",
                    typeName = "String",
                    getterMethodName = "get_Name",
                    setterMethodName = "put_Name",
                    getterMethodRowId = 21,
                    setterMethodRowId = 28,
                ),
                WinRTPropertyDefinition(
                    name = "Owner",
                    typeName = "Sample.Foundation.Widget?",
                    getterMethodName = "get_Owner",
                    getterMethodRowId = 29,
                ),
            ),
            events = listOf(
                WinRTEventDefinition(name = "Changed", delegateTypeName = "Sample.Foundation.WidgetHandler", addMethodRowId = 23, removeMethodRowId = 24),
            ),
        )
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IInternalContract",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555555"),
                            isProjectionInternal = true,
                            properties = listOf(
                                WinRTPropertyDefinition(name = "Name", typeName = "String", getterMethodName = "get_Name", getterMethodRowId = 5),
                            ),
                            events = listOf(
                                WinRTEventDefinition(name = "Changed", delegateTypeName = "Sample.Foundation.WidgetHandler", addMethodRowId = 9, removeMethodRowId = 10),
                            ),
                        ),
                        contract,
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IWidgetStatics",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("33333333-2222-3333-4444-555555555555"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "Find",
                                    returnTypeName = "Sample.Foundation.Widget",
                                    parameters = listOf(WinRTParameterDefinition("name", "String")),
                                    methodRowId = 30,
                                ),
                                WinRTMethodDefinition(
                                    name = "Find",
                                    returnTypeName = "Sample.Foundation.Widget",
                                    parameters = listOf(
                                        WinRTParameterDefinition("name", "String"),
                                        WinRTParameterDefinition("culture", "String"),
                                    ),
                                    methodRowId = 31,
                                ),
                            ),
                            properties = listOf(
                                WinRTPropertyDefinition(
                                    name = "Count",
                                    typeName = "Int",
                                    getterMethodName = "get_Count",
                                    setterMethodName = "put_Count",
                                    getterMethodRowId = 22,
                                    setterMethodRowId = 32,
                                ),
                            ),
                            events = listOf(
                                WinRTEventDefinition(
                                    name = "Loaded",
                                    delegateTypeName = "Sample.Foundation.WidgetHandler",
                                    addMethodRowId = 11,
                                    removeMethodRowId = 12,
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IWidgetFactory",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("44444444-2222-3333-4444-555555555555"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "CreateInstance",
                                    returnTypeName = "Sample.Foundation.Widget",
                                    parameters = listOf(
                                        WinRTParameterDefinition("baseInterface", "System.Object"),
                                        WinRTParameterDefinition("innerInterface", "System.Object"),
                                    ),
                                    methodRowId = 13,
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "Widget",
                            kind = WinRTTypeKind.RuntimeClass,
                            isSealedType = true,
                            defaultInterfaceName = "Sample.Foundation.IWidget",
                            activation = WinRTActivationShape(
                                isActivatable = true,
                                activatableFactoryInterfaceName = "Sample.Foundation.IWidgetFactory",
                                staticInterfaceNames = listOf("Sample.Foundation.IWidgetStatics"),
                                factories = listOf(
                                    WinRTAttributedFactoryShape(
                                        interfaceName = "Sample.Foundation.IWidgetFactory",
                                        kind = WinRTAttributedFactoryKind.Activatable,
                                    ),
                                    WinRTAttributedFactoryShape(
                                        interfaceName = "Sample.Foundation.IWidgetFactory",
                                        kind = WinRTAttributedFactoryKind.Composable,
                                        isVisible = true,
                                    ),
                                ),
                            ),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "create",
                                    returnTypeName = "Widget",
                                    isStatic = true,
                                    methodRowId = 20,
                                ),
                            ) + contract.methods,
                            properties = contract.properties,
                            events = contract.events,
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "WidgetStatics",
                            kind = WinRTTypeKind.RuntimeClass,
                            isStaticType = true,
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "WidgetHandler",
                            kind = WinRTTypeKind.Delegate,
                            iid = Guid("55555555-2222-3333-4444-555555555555"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "Invoke",
                                    returnTypeName = "Unit",
                                    parameters = listOf(WinRTParameterDefinition("value", "String")),
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "WidgetContract",
                            kind = WinRTTypeKind.Struct,
                            isApiContract = true,
                        ),
                    ),
                ),
            ),
        )

        val widgetPlan = KotlinProjectionPlanner().plan(model)
            .single { it.type.qualifiedName == "Sample.Foundation.Widget" }
        assertTrue(widgetPlan.staticMemberBindings.any { it.bindingName == "STATIC_LOADED_ADD_SLOT" })
        assertTrue(widgetPlan.staticMemberBindings.any { it.bindingName == "STATIC_LOADED_REMOVE_SLOT" })

        val filesByName = KotlinProjectionGenerator().generate(model).associateBy { it.relativePath.substringAfterLast('/') }

        assertTrue(filesByName.getValue("IInternalContract.kt").contents.contains("internal interface IInternalContract"))
        assertTrue(filesByName.getValue("IInternalContract.kt").contents.contains("companion object Metadata"))
        assertTrue(filesByName.getValue("IInternalContract.kt").contents.contains("IID: Guid = Guid(\"11111111-2222-3333-4444-555555555555\")"))
        assertFalse(filesByName.getValue("IInternalContract.kt").contents.contains("METHOD_ROW_ID"))
        assertTrue(filesByName.getValue("IInternalContract.kt").contents.contains("const val NAME_GETTER_SLOT: Int = 6"))
        assertTrue(filesByName.getValue("IInternalContract.kt").contents.contains("const val CHANGED_ADD_SLOT: Int = 7"))
        assertTrue(filesByName.getValue("IInternalContract.kt").contents.contains("const val CHANGED_REMOVE_SLOT: Int = 8"))
        assertTrue(filesByName.getValue("IInternalContract.kt").contents.contains("val name: String"))
        assertTrue(filesByName.getValue("IInternalContract.kt").contents.contains("val changed: WinRTEvent<WidgetHandler>"))
        assertTrue(filesByName.getValue("IInternalContract.kt").contents.contains("fun addChanged(handler: WidgetHandler?): EventRegistrationToken"))
        assertTrue(filesByName.getValue("IInternalContract.kt").contents.contains("fun removeChanged(token: EventRegistrationToken)"))

        val iWidgetContents = filesByName.getValue("IWidget.kt").contents
        assertTrue(iWidgetContents.contains("fun rename(`value`: String): String"))
        assertTrue(iWidgetContents.contains("fun rename(`value`: String, culture: String): String"))
        assertTrue(iWidgetContents.contains("fun receiveNamesForPrefix(prefix: String): Array<String>"))
        assertFalse(iWidgetContents.contains("receiveNamesForPrefix(prefix: String, names: Array<String>)"))
        assertTrue(iWidgetContents.contains("var name: String"))
        assertTrue(iWidgetContents.contains("val owner: Widget?"))

        val widgetContents = filesByName.getValue("Widget.kt").contents
        assertTrue(widgetContents.contains("public class Widget internal constructor("))
        assertFalse(widgetContents.contains("val _inner: IInspectableReference"))
        assertTrue(widgetContents.contains("private val _defaultInterface: ComObjectReference"))
        assertTrue(widgetContents.contains("public constructor() : this(ActivationFactory.activate(), kotlin.Unit)"))
        assertTrue(widgetContents.contains("private val _activationFactory: ActivationFactoryReference ="))
        assertTrue(widgetContents.contains("io.github.composefluent.winrt.runtime.ActivationFactory.get(RUNTIME_CLASS)"))
        assertTrue(
            widgetContents,
            widgetContents.contains(
                "_activationFactory.activateDefaultInstance(Metadata.DEFAULT_INTERFACE_IID)",
            ),
        )
        assertFalse(widgetContents.contains("ActivationFactoryReference by lazy"))
        assertFalse(widgetContents.contains("ActivationFactory.activateInstance(Metadata.TYPE_NAME)"))
        assertTrue(widgetContents.contains("fun rename(`value`: String): String"))
        assertTrue(widgetContents.contains("fun rename(`value`: String, culture: String): String"))
        assertTrue(widgetContents.contains("fun receiveNamesForPrefix(prefix: String): Array<String>"))
        assertTrue(widgetContents.contains("RECEIVENAMESFORPREFIX_SLOT"))
        assertFalse(widgetContents.contains("receiveNamesForPrefix(prefix: String, names: Array<String>)"))
        assertTrue(widgetContents.contains("var name: String"))
        assertTrue(widgetContents, widgetContents.contains("WinRTProjectionIntrinsic.setString("))
        assertTrue(widgetContents.contains("val owner: Widget?"))
        assertTrue(widgetContents.contains("companion object Metadata"))
        assertFalse(widgetContents.contains("init {\n        register()\n    }"))
        assertTrue(widgetContents.contains("internal fun acquireInterface(instance: IInspectableReference, iid: Guid): IUnknownReference"))
        val widgetWrapping = widgetContents.replace(Regex("\\s+"), " ")
        assertTrue(widgetWrapping.contains("ComWrappersSupport.registerRuntimeClassFactory(TYPE_NAME) { instance -> Widget(instance, kotlin.Unit) }"))
        assertFalse(widgetContents.contains("internal fun register()"))
        assertTrue(widgetContents.contains("Projections.registerCustomAbiTypeMapping("))
        assertTrue(widgetContents.contains("isRuntimeClass = true"))
        assertTrue(widgetContents.contains("Projections.registerDefaultInterfaceType(Widget::class, IWidget::class, DEFAULT_INTERFACE_IID)"))
        assertTrue(widgetWrapping.contains("ComWrappersSupport.wrapSealedRuntimeClass(instance, Widget::class)"))
        assertTrue(widgetWrapping.contains("reference -> Widget(reference, kotlin.Unit)"))
        assertTrue(widgetContents.contains("public constructor() : this(ComposableFactory.createInstance(), kotlin.Unit)"))
        assertFalse(widgetContents.contains("METHOD_ROW_ID"))
        assertFalse(filesByName.getValue("IWidgetStatics.kt").contents.contains("METHOD_ROW_ID"))
        assertTrue(widgetContents.contains("fun acquireDefaultInterface(instance: IInspectableReference): IUnknownReference"))
        assertTrue(widgetContents.contains("acquireInterface(instance, DEFAULT_INTERFACE_IID)"))
        assertTrue(widgetContents.contains("fun create(): Widget"))
        assertTrue(widgetContents.contains("fun find(name: String): Widget"))
        assertTrue(widgetContents.contains("fun find(name: String, culture: String): Widget"))
        assertTrue(widgetContents.contains("STATIC_FIND_30_SLOT"))
        assertTrue(widgetContents.contains("STATIC_FIND_31_SLOT"))
        assertTrue(widgetContents.contains("Metadata.wrap("))
        assertTrue(widgetContents.contains("var count: Int"))
        assertTrue(widgetContents.contains("STATIC_COUNT_SETTER_SLOT"))
        assertTrue(widgetContents.contains("val changed: WinRTEvent<WidgetHandler>"))
        assertTrue(widgetContents.contains("fun addChanged(handler: WidgetHandler?): EventRegistrationToken"))
        assertTrue(widgetContents.contains("fun removeChanged(token: EventRegistrationToken)"))
        assertTrue(widgetContents.contains("val loaded: WinRTEvent<WidgetHandler>"))
        assertTrue(widgetContents.contains("__winrtEventLoadedCache ?: __winrtEventLoadedMake()"))
        assertTrue(widgetContents.contains("\"Sample.Foundation.IWidgetStatics\""))
        assertTrue(widgetContents.contains("StaticInterfaces.iWidgetStatics()"))
        assertTrue(widgetContents.contains("fun addLoaded(handler: WidgetHandler?): EventRegistrationToken ="))
        assertTrue(widgetContents.contains("loaded.add(handler)"))
        assertTrue(widgetContents.contains("public object ActivationFactory"))
        assertTrue(widgetContents.contains("public const val FACTORY_INTERFACE: String = \"Sample.Foundation.IWidgetFactory\""))
        assertTrue(widgetContents.contains("val FACTORY_INTERFACE_IID: Guid = Guid(\"44444444-2222-3333-4444-555555555555\")"))
        assertTrue(widgetContents.contains("private val _factoryInterface: IUnknownReference ="))
        assertTrue(
            widgetContents.normalizedSource().contains(
                "io.github.composefluent.winrt.runtime.ActivationFactory.get(RUNTIME_CLASS, FACTORY_INTERFACE_IID)",
            ),
        )
        assertTrue(widgetContents.contains("fun acquire(): IUnknownReference"))
        assertTrue(widgetContents.contains("io.github.composefluent.winrt.runtime.ActivationFactory.get(RUNTIME_CLASS,"))
        assertTrue(widgetContents.contains("fun activate(): IInspectableReference"))
        assertTrue(widgetContents.contains("public object StaticInterfaces"))
        assertTrue(widgetContents.contains("val IWIDGETSTATICS_IID: Guid = Guid(\"33333333-2222-3333-4444-555555555555\")"))
        assertTrue(widgetContents.contains("fun iWidgetStatics(): IUnknownReference"))
        assertTrue(widgetContents.contains("io.github.composefluent.winrt.runtime.ActivationFactory.get(Metadata.TYPE_NAME,"))
        assertTrue(widgetContents.contains("public object ComposableFactory"))
        assertTrue(widgetContents.contains("public const val DEFAULT_INTERFACE: String = \"Sample.Foundation.IWidget\""))
        assertTrue(widgetContents.contains("val DEFAULT_INTERFACE_IID: Guid = Guid(\"22222222-2222-3333-4444-555555555555\")"))
        val composableFactoryContents = widgetContents.substringAfter("public object ComposableFactory")
        assertFalse(composableFactoryContents.contains("public const val FACTORY_INTERFACE"))
        assertFalse(composableFactoryContents.contains("FACTORY_INTERFACE_IID"))
        assertFalse(composableFactoryContents.contains("fun acquire(): IUnknownReference"))
        assertTrue(composableFactoryContents.contains("val IWIDGETFACTORY_IID: Guid = Guid(\"44444444-2222-3333-4444-555555555555\")"))
        assertTrue(composableFactoryContents.contains("private val _iWidgetFactory: IUnknownReference by"))
        assertTrue(composableFactoryContents.contains("lazy(LazyThreadSafetyMode.PUBLICATION)"))
        assertTrue(
            Regex("""ActivationFactory\.get\(\s*Metadata\.TYPE_NAME,\s*IWIDGETFACTORY_IID,?\s*\)""")
                .containsMatchIn(composableFactoryContents),
        )
        assertTrue(composableFactoryContents.contains("val __factory = _iWidgetFactory"))
        assertFalse(composableFactoryContents.contains("fun acquire(factoryInterfaceIid: Guid)"))
        assertTrue(widgetContents.contains("fun createInstance(): IInspectableReference"))
        assertTrue(widgetContents.contains("IWidgetFactory.Metadata.CREATEINSTANCE_SLOT"))
        assertTrue(widgetContents.contains("attachComposableFactoryResult(__factoryResult,"))
        assertTrue(widgetContents.contains("ComWrappersSupport.registerComposableWrapper(this, nativeObject)"))
        assertEquals(1, "companion object Metadata".toRegex().findAll(widgetContents).count())

        val widgetFactoryContents = filesByName.getValue("IWidgetFactory.kt").contents
        assertFalse(widgetFactoryContents.contains("METHOD_ROW_ID"))
        assertTrue(widgetFactoryContents.contains("const val CREATEINSTANCE_SLOT: Int = 6"))

        assertTrue(filesByName.getValue("WidgetStatics.kt").contents.contains("public class WidgetStatics"))
        assertTrue(filesByName.getValue("WidgetStatics.kt").contents.contains("static WinRT class shell"))
        assertTrue(filesByName.getValue("WidgetContract.kt").contents.contains("public class WidgetContract"))
        assertTrue(filesByName.getValue("WidgetContract.kt").contents.contains("api contract WinRT declaration shell"))
    }

    private fun assertSealedJsonObjectDefaultInterface(jsonObject: String) {
        assertTrue(jsonObject.contains("@file:OptIn(\n  InternalWinRTApi::class,\n  ExperimentalAtomicApi::class,\n)"))
        assertFalse(jsonObject.contains("val _inner: IInspectableReference"))
        assertTrue(jsonObject.contains("private val _defaultInterface: ComObjectReference"))
        assertTrue(jsonObject.contains("get() = nativeObject"))
        assertTrue(jsonObject, jsonObject.replace(Regex("\\s+"), " ").contains("castOwnedInspectableReference(_inner, Metadata.DEFAULT_INTERFACE_IID)"))
        assertFalse(jsonObject.contains("private val _defaultInterface: ComObjectReference by lazy"))
        assertFalse(jsonObject.contains("private val _defaultInterfaceCache:"))
        assertFalse(jsonObject.contains("private fun _defaultInterfaceMake()"))
        assertFalse(jsonObject.contains("publishWinRTObjectReference(_defaultInterfaceCache, candidate)"))
        assertFalse(jsonObject.contains("WinRTObjectReferenceCache"))
        assertFalse(jsonObject.contains("createReference = {"))
        assertFalse(jsonObject.contains("_defaultInterfaceCache.value"))
    }

    private fun windowsDataJsonProjectionModel(): WinRTMetadataModel =
        WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Windows.Data.Json",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Windows.Data.Json",
                            name = "IJsonValue",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("A3219FD4-B4C3-42C6-9EE6-8DCD1C3FBE9A"),
                            methods = listOf(
                                WinRTMethodDefinition(name = "stringify", returnTypeName = "String"),
                                WinRTMethodDefinition(name = "getString", returnTypeName = "String"),
                                WinRTMethodDefinition(name = "getNumber", returnTypeName = "Double"),
                                WinRTMethodDefinition(name = "getBoolean", returnTypeName = "Boolean"),
                                WinRTMethodDefinition(name = "getArray", returnTypeName = "Windows.Data.Json.JsonArray"),
                                WinRTMethodDefinition(name = "getObject", returnTypeName = "Windows.Data.Json.JsonObject"),
                            ),
                            properties = listOf(
                                WinRTPropertyDefinition(
                                    name = "ValueType",
                                    typeName = "Windows.Data.Json.JsonValueType",
                                    getterMethodName = "get_ValueType",
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Windows.Data.Json",
                            name = "IJsonValueStatics",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("5F6B544A-2F53-48E1-91A3-F78B50A6345C"),
                            methods = listOf(
                                WinRTMethodDefinition(name = "parse", returnTypeName = "Windows.Data.Json.JsonValue", parameters = listOf(WinRTParameterDefinition("json", "String"))),
                                WinRTMethodDefinition(name = "tryParse", returnTypeName = "Windows.Data.Json.JsonValue", parameters = listOf(WinRTParameterDefinition("json", "String"))),
                                WinRTMethodDefinition(name = "createBooleanValue", returnTypeName = "Windows.Data.Json.JsonValue", parameters = listOf(WinRTParameterDefinition("value", "Boolean"))),
                                WinRTMethodDefinition(name = "createNumberValue", returnTypeName = "Windows.Data.Json.JsonValue", parameters = listOf(WinRTParameterDefinition("value", "Double"))),
                                WinRTMethodDefinition(name = "createStringValue", returnTypeName = "Windows.Data.Json.JsonValue", parameters = listOf(WinRTParameterDefinition("value", "String"))),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Windows.Data.Json",
                            name = "JsonValue",
                            kind = WinRTTypeKind.RuntimeClass,
                            isSealedType = true,
                            defaultInterfaceName = "Windows.Data.Json.IJsonValue",
                            implementedInterfaces = listOf(
                                io.github.composefluent.winrt.metadata.WinRTInterfaceImplementationDefinition("Windows.Data.Json.IJsonValue", isDefault = true),
                            ),
                            activation = WinRTActivationShape(
                                staticInterfaceNames = listOf("Windows.Data.Json.IJsonValueStatics"),
                            ),
                            methods = listOf(
                                WinRTMethodDefinition(name = "stringify", returnTypeName = "String"),
                                WinRTMethodDefinition(name = "getString", returnTypeName = "String"),
                                WinRTMethodDefinition(name = "getNumber", returnTypeName = "Double"),
                                WinRTMethodDefinition(name = "getBoolean", returnTypeName = "Boolean"),
                                WinRTMethodDefinition(name = "getArray", returnTypeName = "Windows.Data.Json.JsonArray"),
                                WinRTMethodDefinition(name = "getObject", returnTypeName = "Windows.Data.Json.JsonObject"),
                                WinRTMethodDefinition(name = "parse", returnTypeName = "Windows.Data.Json.JsonValue", parameters = listOf(WinRTParameterDefinition("json", "String")), isStatic = true),
                                WinRTMethodDefinition(name = "tryParse", returnTypeName = "Windows.Data.Json.JsonValue", parameters = listOf(WinRTParameterDefinition("json", "String")), isStatic = true),
                                WinRTMethodDefinition(name = "createBooleanValue", returnTypeName = "Windows.Data.Json.JsonValue", parameters = listOf(WinRTParameterDefinition("value", "Boolean")), isStatic = true),
                                WinRTMethodDefinition(name = "createNumberValue", returnTypeName = "Windows.Data.Json.JsonValue", parameters = listOf(WinRTParameterDefinition("value", "Double")), isStatic = true),
                                WinRTMethodDefinition(name = "createStringValue", returnTypeName = "Windows.Data.Json.JsonValue", parameters = listOf(WinRTParameterDefinition("value", "String")), isStatic = true),
                            ),
                            properties = listOf(
                                WinRTPropertyDefinition(name = "ValueType", typeName = "Windows.Data.Json.JsonValueType", getterMethodName = "get_ValueType"),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Windows.Data.Json",
                            name = "IJsonObject",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("064E24DD-29C2-4F83-9AC1-9EE11578BEB3"),
                            implementedInterfaces = listOf(
                                io.github.composefluent.winrt.metadata.WinRTInterfaceImplementationDefinition("Windows.Foundation.Collections.IMap<String, Windows.Data.Json.IJsonValue>"),
                            ),
                            methods = listOf(
                                WinRTMethodDefinition(name = "setNamedValue", returnTypeName = "Unit", parameters = listOf(WinRTParameterDefinition("name", "String"), WinRTParameterDefinition("value", "Windows.Data.Json.JsonValue"))),
                                WinRTMethodDefinition(name = "getNamedObject", returnTypeName = "Windows.Data.Json.JsonObject", parameters = listOf(WinRTParameterDefinition("name", "String"))),
                                WinRTMethodDefinition(name = "getNamedArray", returnTypeName = "Windows.Data.Json.JsonArray", parameters = listOf(WinRTParameterDefinition("name", "String"))),
                                WinRTMethodDefinition(name = "getNamedValue", returnTypeName = "Windows.Data.Json.JsonValue", parameters = listOf(WinRTParameterDefinition("name", "String"))),
                                WinRTMethodDefinition(name = "getNamedString", returnTypeName = "String", parameters = listOf(WinRTParameterDefinition("name", "String"))),
                                WinRTMethodDefinition(name = "getNamedString", returnTypeName = "String", parameters = listOf(WinRTParameterDefinition("name", "String"), WinRTParameterDefinition("defaultValue", "String"))),
                                WinRTMethodDefinition(name = "getNamedNumber", returnTypeName = "Double", parameters = listOf(WinRTParameterDefinition("name", "String"))),
                                WinRTMethodDefinition(name = "getNamedBoolean", returnTypeName = "Boolean", parameters = listOf(WinRTParameterDefinition("name", "String"))),
                                WinRTMethodDefinition(name = "getNamedBoolean", returnTypeName = "Boolean", parameters = listOf(WinRTParameterDefinition("name", "String"), WinRTParameterDefinition("defaultValue", "Boolean"))),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Windows.Data.Json",
                            name = "IJsonObjectStatics",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("2289F159-54DE-45D8-ABCC-22603FA066A0"),
                            methods = listOf(
                                WinRTMethodDefinition(name = "parse", returnTypeName = "Windows.Data.Json.JsonObject", parameters = listOf(WinRTParameterDefinition("json", "String"))),
                                WinRTMethodDefinition(name = "tryParse", returnTypeName = "Windows.Data.Json.JsonObject", parameters = listOf(WinRTParameterDefinition("json", "String"))),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Windows.Data.Json",
                            name = "JsonObject",
                            kind = WinRTTypeKind.RuntimeClass,
                            isSealedType = true,
                            defaultInterfaceName = "Windows.Data.Json.IJsonObject",
                            implementedInterfaces = listOf(
                                io.github.composefluent.winrt.metadata.WinRTInterfaceImplementationDefinition("Windows.Data.Json.IJsonObject", isDefault = true),
                            ),
                            activation = WinRTActivationShape(
                                staticInterfaceNames = listOf("Windows.Data.Json.IJsonObjectStatics"),
                            ),
                            methods = listOf(
                                WinRTMethodDefinition(name = "setNamedValue", returnTypeName = "Unit", parameters = listOf(WinRTParameterDefinition("name", "String"), WinRTParameterDefinition("value", "Windows.Data.Json.JsonValue"))),
                                WinRTMethodDefinition(name = "getNamedObject", returnTypeName = "Windows.Data.Json.JsonObject", parameters = listOf(WinRTParameterDefinition("name", "String"))),
                                WinRTMethodDefinition(name = "getNamedArray", returnTypeName = "Windows.Data.Json.JsonArray", parameters = listOf(WinRTParameterDefinition("name", "String"))),
                                WinRTMethodDefinition(name = "getNamedValue", returnTypeName = "Windows.Data.Json.JsonValue", parameters = listOf(WinRTParameterDefinition("name", "String"))),
                                WinRTMethodDefinition(name = "getNamedString", returnTypeName = "String", parameters = listOf(WinRTParameterDefinition("name", "String"))),
                                WinRTMethodDefinition(name = "getNamedString", returnTypeName = "String", parameters = listOf(WinRTParameterDefinition("name", "String"), WinRTParameterDefinition("defaultValue", "String"))),
                                WinRTMethodDefinition(name = "getNamedNumber", returnTypeName = "Double", parameters = listOf(WinRTParameterDefinition("name", "String"))),
                                WinRTMethodDefinition(name = "getNamedBoolean", returnTypeName = "Boolean", parameters = listOf(WinRTParameterDefinition("name", "String"))),
                                WinRTMethodDefinition(name = "getNamedBoolean", returnTypeName = "Boolean", parameters = listOf(WinRTParameterDefinition("name", "String"), WinRTParameterDefinition("defaultValue", "Boolean"))),
                                WinRTMethodDefinition(name = "parse", returnTypeName = "Windows.Data.Json.JsonObject", parameters = listOf(WinRTParameterDefinition("json", "String")), isStatic = true),
                                WinRTMethodDefinition(name = "tryParse", returnTypeName = "Windows.Data.Json.JsonObject", parameters = listOf(WinRTParameterDefinition("json", "String")), isStatic = true),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Windows.Data.Json",
                            name = "IJsonArray",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("08C1D4F8-B5C6-46F7-9D5A-0CC4C8FA1BBA"),
                            implementedInterfaces = listOf(
                                io.github.composefluent.winrt.metadata.WinRTInterfaceImplementationDefinition("Windows.Foundation.Collections.IVector<Windows.Data.Json.IJsonValue>"),
                            ),
                            methods = listOf(
                                WinRTMethodDefinition(name = "getObjectAt", returnTypeName = "Windows.Data.Json.JsonObject", parameters = listOf(WinRTParameterDefinition("index", "UInt"))),
                                WinRTMethodDefinition(name = "getArrayAt", returnTypeName = "Windows.Data.Json.JsonArray", parameters = listOf(WinRTParameterDefinition("index", "UInt"))),
                                WinRTMethodDefinition(name = "getStringAt", returnTypeName = "String", parameters = listOf(WinRTParameterDefinition("index", "UInt"))),
                                WinRTMethodDefinition(name = "getNumberAt", returnTypeName = "Double", parameters = listOf(WinRTParameterDefinition("index", "UInt"))),
                                WinRTMethodDefinition(name = "getBooleanAt", returnTypeName = "Boolean", parameters = listOf(WinRTParameterDefinition("index", "UInt"))),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Windows.Data.Json",
                            name = "IJsonArrayStatics",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("DB1434A9-E164-499F-93E2-8A8F49BB90BA"),
                            methods = listOf(
                                WinRTMethodDefinition(name = "parse", returnTypeName = "Windows.Data.Json.JsonArray", parameters = listOf(WinRTParameterDefinition("json", "String"))),
                                WinRTMethodDefinition(name = "tryParse", returnTypeName = "Windows.Data.Json.JsonArray", parameters = listOf(WinRTParameterDefinition("json", "String"))),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Windows.Data.Json",
                            name = "JsonArray",
                            kind = WinRTTypeKind.RuntimeClass,
                            isSealedType = true,
                            defaultInterfaceName = "Windows.Data.Json.IJsonArray",
                            implementedInterfaces = listOf(
                                io.github.composefluent.winrt.metadata.WinRTInterfaceImplementationDefinition("Windows.Data.Json.IJsonArray", isDefault = true),
                            ),
                            activation = WinRTActivationShape(
                                isActivatable = true,
                                staticInterfaceNames = listOf("Windows.Data.Json.IJsonArrayStatics"),
                            ),
                            methods = listOf(
                                WinRTMethodDefinition(name = "getObjectAt", returnTypeName = "Windows.Data.Json.JsonObject", parameters = listOf(WinRTParameterDefinition("index", "UInt"))),
                                WinRTMethodDefinition(name = "getArrayAt", returnTypeName = "Windows.Data.Json.JsonArray", parameters = listOf(WinRTParameterDefinition("index", "UInt"))),
                                WinRTMethodDefinition(name = "getStringAt", returnTypeName = "String", parameters = listOf(WinRTParameterDefinition("index", "UInt"))),
                                WinRTMethodDefinition(name = "getNumberAt", returnTypeName = "Double", parameters = listOf(WinRTParameterDefinition("index", "UInt"))),
                                WinRTMethodDefinition(name = "getBooleanAt", returnTypeName = "Boolean", parameters = listOf(WinRTParameterDefinition("index", "UInt"))),
                                WinRTMethodDefinition(name = "create", returnTypeName = "Windows.Data.Json.JsonArray", isStatic = true),
                                WinRTMethodDefinition(name = "parse", returnTypeName = "Windows.Data.Json.JsonArray", parameters = listOf(WinRTParameterDefinition("json", "String")), isStatic = true),
                                WinRTMethodDefinition(name = "tryParse", returnTypeName = "Windows.Data.Json.JsonArray", parameters = listOf(WinRTParameterDefinition("json", "String")), isStatic = true),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Windows.Data.Json",
                            name = "IJsonErrorStatics",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("FE616766-BF27-4064-87B7-6563BB11CE2E"),
                            methods = listOf(
                                WinRTMethodDefinition(name = "getJsonStatus", returnTypeName = "Windows.Data.Json.JsonErrorStatus", parameters = listOf(WinRTParameterDefinition("hResult", "Int"))),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Windows.Data.Json",
                            name = "JsonError",
                            kind = WinRTTypeKind.RuntimeClass,
                            isSealedType = true,
                            activation = WinRTActivationShape(
                                staticInterfaceNames = listOf("Windows.Data.Json.IJsonErrorStatics"),
                            ),
                            methods = listOf(
                                WinRTMethodDefinition(name = "getJsonStatus", returnTypeName = "Windows.Data.Json.JsonErrorStatus", parameters = listOf(WinRTParameterDefinition("hResult", "Int")), isStatic = true),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Windows.Data.Json",
                            name = "JsonErrorStatus",
                            kind = WinRTTypeKind.Enum,
                            enumUnderlyingType = WinRTIntegralType.Int32,
                            enumMembers = listOf(
                                WinRTEnumMemberDefinition("Unknown", 0u),
                                WinRTEnumMemberDefinition("InvalidJsonString", 1u),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Windows.Data.Json",
                            name = "JsonValueType",
                            kind = WinRTTypeKind.Enum,
                            enumUnderlyingType = WinRTIntegralType.Int32,
                            enumMembers = listOf(
                                WinRTEnumMemberDefinition("Null", 0u),
                                WinRTEnumMemberDefinition("Boolean", 1u),
                                WinRTEnumMemberDefinition("Number", 2u),
                                WinRTEnumMemberDefinition("String", 3u),
                                WinRTEnumMemberDefinition("Array", 4u),
                                WinRTEnumMemberDefinition("Object", 5u),
                            ),
                        ),
                    ),
                ),
            ),
        )

    private fun generateWindowsDataJsonFromInstalledWinmd(): Map<String, KotlinProjectionFile> {
        val windowsWinmd = runCatching { KotlinProjectionGeneratorOptions.locateWindowsWinmd() }.getOrNull()
        assumeTrue("Windows SDK Windows.winmd is required for CsWinRT parity fixture.", windowsWinmd?.isRegularFile() == true)
        // A missing SDK may skip this fixture; a discovered but unreadable WinMD
        // is a test failure, not successful validation of the projection surface.
        val model = WinRTMetadataLoader.load(windowsWinmd!!)
            .filterToWindowsDataJson()
        return KotlinProjectionGenerator()
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
    }
}
