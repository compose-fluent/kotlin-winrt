package io.github.composefluent.winrt.projections.generator

import io.github.composefluent.winrt.metadata.WinRTActivationShape
import io.github.composefluent.winrt.metadata.WinRTAttributedFactoryKind
import io.github.composefluent.winrt.metadata.WinRTAttributedFactoryShape
import io.github.composefluent.winrt.metadata.WinRTCustomAttributeDefinition
import io.github.composefluent.winrt.metadata.WinRTEnumMemberDefinition
import io.github.composefluent.winrt.metadata.WinRTFieldDefinition
import io.github.composefluent.winrt.metadata.WinRTGenericParameterDefinition
import io.github.composefluent.winrt.metadata.WinRTIntegralType
import io.github.composefluent.winrt.metadata.WinRTInterfaceImplementationDefinition
import io.github.composefluent.winrt.metadata.WinRTMetadataModel
import io.github.composefluent.winrt.metadata.WinRTMetadataProjectionContext
import io.github.composefluent.winrt.metadata.WinRTMethodDefinition
import io.github.composefluent.winrt.metadata.WinRTParameterDefinition
import io.github.composefluent.winrt.metadata.WinRTParameterDirection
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
        val model = modelIn("Sample.Foundation",
            sampleWidgetInterface().copy(
                methods = listOf(
                    WinRTMethodDefinition("Transform", "M0",
                        genericParameterCount = 1,
                        genericParameters = listOf(WinRTGenericParameterDefinition("M0", 0)),
                        parameters = listOf(WinRTParameterDefinition("value", "M0")),
                    ),
                ),
            ),
        )

        val filesByName = KotlinProjectionGenerator()
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }

        val contents = filesByName.getValue("IWidget.kt").contents
        contents.assertContainsAll("fun <M0> transform(`value`: M0): M0")
        contents.assertExcludesAll("private class NativeProjection")
        assertEquals(0, contents.projectionCallSiteCount())
        assertFalse(contents, contents.contains("import M0"))
    }

    @Test
    fun generate_to_skips_unchanged_files_and_removes_stale_outputs() {
        val outputRoot = temporary.root.toPath()
        val fullModel = modelIn("Sample.Foundation",
            sampleInterface("IFirst", "11111111-1111-1111-1111-111111111111"),
            sampleInterface("ISecond", "22222222-2222-2222-2222-222222222222"),
        )
        val narrowedModel = modelIn("Sample.Foundation",
            sampleInterface("IFirst", "11111111-1111-1111-1111-111111111111"),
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

        jsonValue.assertContainsAll(
            "IStringable",
            "fun createNumberValue(input: Double): JsonValue?",
            "fun getNumber(): Double", "override fun toString(): String",
        )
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

        jsonObject.assertContainsAll(
            "fun parse(input: String): JsonObject?",
            "fun getNamedString(name: String, defaultValue: String): String",
            "fun getNamedValue(name: String): JsonValue?",
            "fun getNamedBoolean(name: String, defaultValue: Boolean): Boolean",
            "fun getNamedArray(name: String, defaultValue: JsonArray?): JsonArray?",
        )
        assertTrue(iJsonObject, iJsonObject.contains("fun getNamedArray(name: String): JsonArray?"))
        assertTrue(jsonArray, jsonArray.contains("public constructor()"))
        iJsonValue.assertContainsAll("val valueType: JsonValueType", "fun getObject(): JsonObject?")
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
        jsonObject.assertContainsAll(
            "public class JsonObject private constructor(",
            "internal constructor(_inner: IInspectableReference, __winrtWrapper: Unit)",
        )
        assertTrue(jsonObject, Regex("""\bIJsonObject\b""").containsMatchIn(jsonObject))
        assertTrue(
            jsonObject,
            jsonObject.contains("WinRTObjectBase<IInspectableReference>(_inner, Metadata.TYPE_HANDLE)"),
        )
        jsonObject.assertContainsAll("fun setNamedValue(name: String, `value`: JsonValue?)")
        jsonObject.assertExcludesAll(
            "override val primaryTypeHandle", "val _inner: IInspectableReference", "override val nativeObject",
        )
        // CsWinRT code_writers.h compares runtime classes through ThisPtr on the default interface.
        jsonObject.assertContainsAll(
            "_defaultInterface.pointer == other._defaultInterface.pointer",
            "_defaultInterface.pointer.hashCode()",
        )
        // Without WinMD row IDs this fixture sorts by signature. Parse is first and CreateStringValue third.
        assertTrue(jsonObject, jsonObject.contains("const val STATIC_PARSE_SLOT: Int = 6\n"))
        val parse = jsonObject.memberBody("fun parse(json: String): JsonObject")
        assertTrue(parse, parse.projectionCallSiteCount() > 0)
        parse.assertContainsAll(
            "Metadata.iJsonObjectStatics()",
            "val __winrtCallSiteArgument1: Int = STATIC_PARSE_SLOT",
            "val __winrtCallSiteArgument2: String",
        )
        jsonObject.assertContainsAll(
            "companion object Metadata",
            "_iJsonObjectStaticsCache ?: _iJsonObjectStaticsMake()",
        )
        assertSealedJsonObjectDefaultInterface(jsonObject)
        assertTrue(jsonObject, jsonObject.contains("override fun getNamedString(name: String): String"))

        jsonArray.assertContainsAll(
            "public class JsonArray private constructor(",
            "internal constructor(_inner: IInspectableReference, __winrtWrapper: Unit)",
            "fun getStringAt(index: UInt): String", "override fun getNumberAt(index: UInt): Double",
            "fun create(): JsonArray", "Metadata.wrap(", "Metadata.__winrtActivate()",
        )

        jsonValue.assertContainsAll(
            "public class JsonValue private constructor(",
            "internal constructor(_inner: IInspectableReference, __winrtWrapper: Unit)",
            "fun stringify(): String", "override fun getNumber(): Double",
            "const val STATIC_CREATESTRINGVALUE_SLOT: Int = 8\n",
        )
        val createString = jsonValue.memberBody("fun createStringValue(`value`: String): JsonValue")
        createString.assertContainsAll(
            "Metadata.iJsonValueStatics()",
            "val __winrtCallSiteArgument1: Int = STATIC_CREATESTRINGVALUE_SLOT",
        )
        assertTrue(
            jsonValue,
            jsonValue.contains("JsonValueType.Metadata.fromAbi") ||
                jsonValue.memberBody("override val valueType").contains("_defaultInterface"),
        )
        assertFalse(jsonValue, jsonValue.contains("JsonValueType.Metadata.wrap"))

        jsonError.assertContainsAll(
            "public class JsonError internal constructor(",
            "fun getJsonStatus(hResult: Int): JsonErrorStatus",
        )
        assertTrue(jsonError, jsonError.projectionCallSiteCount() > 0)
        assertTrue(jsonError, jsonError.contains("winRTProjectionCallSiteArguments("))
        assertFalse(filesByName.containsKey("WinRTModulePlatformAbiCall.kt"))

        iJsonObject.assertContainsAll(
            "fun getNamedArray(name: String): JsonArray",
            "fun setNamedValue(name: String, `value`: JsonValue?)",
        )

        iJsonValueStatics.assertContainsAll(
            "fun createBooleanValue(`value`: Boolean): JsonValue",
            "fun createNumberValue(`value`: Double): JsonValue",
            "fun createStringValue(`value`: String): JsonValue",
        )
    }

    @Test
    fun plans_deterministic_projection_paths_from_metadata_model() {
        val model = modelIn("Windows.Data.Json",
            WinRTTypeDefinition("Windows.Data.Json", "JsonValue", WinRTTypeKind.RuntimeClass),
            WinRTTypeDefinition("Windows.Data.Json", "IJsonValue", WinRTTypeKind.Interface),
            WinRTTypeDefinition("Windows.Data.Json", "JsonValueType", WinRTTypeKind.Enum),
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
        val model = modelIn("Windows.Data.Json",
            WinRTTypeDefinition("Windows.Data.Json", "JsonObject", WinRTTypeKind.RuntimeClass,
                activation = WinRTActivationShape(
                    staticInterfaceNames = listOf("Windows.Data.Json.IJsonObjectStatics"),
                ),
                methods = listOf(
                    WinRTMethodDefinition("getNamedString", "String",
                        parameters = listOf(WinRTParameterDefinition("name", "String")),
                    ),
                    WinRTMethodDefinition("parse", "JsonObject",
                        parameters = listOf(WinRTParameterDefinition("json", "String")),
                        isStatic = true,
                    ),
                ),
            ),
            WinRTTypeDefinition("Windows.Data.Json", "IJsonObjectStatics", WinRTTypeKind.Interface,
                iid = Guid("11111111-2222-3333-4444-555555555555"),
            ),
        )

        val file = KotlinProjectionGenerator().generate(model)
            .single { it.relativePath.endsWith("JsonObject.kt") }

        assertEquals("windows/data/json/JsonObject.kt", file.relativePath)
        file.contents.assertContainsAll(
            "package windows.`data`.json",
            "public class JsonObject protected constructor(",
            "WinRTObjectBase<IInspectableReference>(_inner,",
            "WinRT ABI binding is unavailable for method getNamedString",
            "companion object",
            "WinRT ABI binding is unavailable for method parse",
        )
        file.contents.assertExcludesAll(
            "val _inner: IInspectableReference", "Not yet bound to winrt-runtime", "JsonValueType",
        )
    }

    @Test
    fun planner_carries_metadata_contract_fields_for_later_generator_passes() {
        val interfaceIid = Guid("11111111-2222-3333-4444-555555555555")
        val model = modelIn("Sample.Foundation",
            WinRTTypeDefinition("Sample.Foundation", "IWidget", WinRTTypeKind.Interface,
                iid = interfaceIid,
                methods = listOf(WinRTMethodDefinition(name = "ping", returnTypeName = "Unit")),
            ),
            sampleInterface("IWidgetStatics", "66666666-7777-8888-9999-000000000000"),
            sampleInterface("IComposableWidgetFactory", "aaaaaaaa-7777-8888-9999-000000000000"),
            WinRTTypeDefinition("Sample.Foundation", "Widget", WinRTTypeKind.RuntimeClass,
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
                methods = listOf(WinRTMethodDefinition(name = "create", returnTypeName = "Widget", isStatic = true)),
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
        assertEquals(listOf(KotlinProjectionCompanionKind.Metadata), interfacePlan.companionKinds)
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
        val model = modelOf(
            namespaceOf("Windows.Foundation",
                WinRTTypeDefinition("Windows.Foundation", "IAsyncOperation", WinRTTypeKind.Interface,
                    iid = genericInterfaceIid,
                    genericParameterCount = 1,
                ),
            ),
            namespaceOf("Windows.Storage.Streams",
                WinRTTypeDefinition("Windows.Storage.Streams", "DataReaderLoadOperation", WinRTTypeKind.RuntimeClass,
                    defaultInterfaceName = "Windows.Foundation.IAsyncOperation<UInt>",
                    implementedInterfaces = listOf(
                        WinRTInterfaceImplementationDefinition(
                            interfaceName = "Windows.Foundation.IAsyncOperation<UInt>",
                            isDefault = true,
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
        val model = modelIn("Sample.Foundation",
            WinRTTypeDefinition("Sample.Foundation", "WidgetChangedHandler", WinRTTypeKind.Delegate,
                iid = Guid("99999999-2222-3333-4444-555555555555"),
                methods = listOf(
                    WinRTMethodDefinition("Invoke", "Unit",
                        parameters = listOf(WinRTParameterDefinition("message", "String")),
                    ),
                ),
            ),
            sampleWidgetInterface().copy(
                methods = listOf(
                    WinRTMethodDefinition("getTitle", "String",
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
            WinRTTypeDefinition("Sample.Foundation", "Widget", WinRTTypeKind.RuntimeClass,
                defaultInterfaceName = "Sample.Foundation.IWidget",
                methods = listOf(
                    WinRTMethodDefinition("getTitle", "String",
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
        generatedWidget.assertContainsAll(
            "const val WRITES_WRAPPER_DECLARATION: Boolean = true",
            "const val FACTORY_CACHE_NAME: String = \"WidgetActivationFactory\"",
            "val OBJECT_REFERENCE_NAMES: List<String> = listOf(\"Sample_Foundation_IWidgetCache\")",
            "val REQUIRED_INTERFACE_NAMES: List<String> = listOf()",
        )
    }

    @Test
    fun planner_maps_all_metadata_type_kinds_into_declaration_plans() {
        val model = nonClassDeclarationsModel()

        val plans = KotlinProjectionPlanner().plan(model)

        assertEquals(
            listOf(
                KotlinProjectionDeclarationKind.Struct,
                KotlinProjectionDeclarationKind.Enum,
                KotlinProjectionDeclarationKind.Delegate,
            ),
            plans.map { it.declarationKind },
        )
        assertEquals(listOf("Point", "Status", "WidgetHandler"), plans.map { it.type.name })
        assertTrue(plans.all { it.companionKinds.isEmpty() })
    }

    @Test
    fun generator_projects_system_object_as_kotlin_object_with_winrt_object_marshaling() {
        val model = modelIn("Sample.Foundation",
            sampleInterface("IObjectSource", "11111111-2222-3333-4444-555555555555").copy(
                methods = listOf(
                    WinRTMethodDefinition("GetObject", "System.Object",
                        parameters = listOf(WinRTParameterDefinition("input", "System.Object")),
                    ),
                    WinRTMethodDefinition("EchoObjectAlias", "Object",
                        parameters = listOf(WinRTParameterDefinition("input", "Object")),
                    ),
                ),
            ),
        )

        val generated = KotlinProjectionGenerator().generate(model)
        val contents = generated.single { it.relativePath.endsWith("/IObjectSource.kt") }.contents

        contents.assertContainsAll("fun getObject(input: Any?): Any?", "fun echoObjectAlias(input: Any?): Any?")
        val generatedSource = generated.associateBy { it.relativePath }.combinedContents()
        assertEquals(2, generatedSource.projectionCallSiteCount())
        // Runtime2 WindowsRuntimeObjectReferenceValue: generated input ownership is caller-scoped.
        generatedSource.assertContainsAll(
            "WinRTObjectMarshaller.createInputMarshaler(__value)",
            "scopedNativeInspectable = true", "WinRTObjectMarshaller.fromOwnedAbi(__abi)",
            "@WinRTProjectionAbiType(",
            "kind = WinRTProjectionAbiTypeKind.COM_REFERENCE",
            "reference = WinRTProjectionAbiReferenceKind.INSPECTABLE",
            "role = WinRTProjectionAbiCodecRole.CREATE_MARSHALER",
            "role = WinRTProjectionAbiCodecRole.FROM_ABI",
        )
        contents.assertExcludesAll(
            "fun getObject(input: IInspectableReference): IInspectableReference",
            "fun echoObjectAlias(input: IInspectableReference): IInspectableReference",
        )
    }

    @Test
    fun exclusive_abi_owners_keep_runtime_members_and_registration_in_both_outputs() {
        val read = WinRTMethodDefinition("Read", "Int32", methodRowId = 1)
        val reset = WinRTMethodDefinition("Reset", "Unit", methodRowId = 2)
        val handler = WinRTTypeDefinition("Sample.Foundation", "UpdatedHandler", WinRTTypeKind.Delegate,
            iid = Guid("11111111-2222-3333-4444-555555555560"),
            methods = listOf(WinRTMethodDefinition("Invoke", "Unit", parameters = listOf(
                WinRTParameterDefinition("sender", "Object"), WinRTParameterDefinition("args", "Object"),
            ))))
        val events = listOf(eventWithAccessors("Updated", handler.qualifiedName, 5, 6))
        val primary = sampleWidgetInterface().copy(isExclusiveTo = true, methods = listOf(read), events = events)
        val version = sampleInterface("IWidget2", "11111111-2222-3333-4444-555555555556")
            .copy(isExclusiveTo = true, methods = listOf(reset))
        val statics = sampleInterface("IWidgetStatics", "11111111-2222-3333-4444-555555555557")
            .copy(isExclusiveTo = true, methods = listOf(WinRTMethodDefinition("Count", "Int32", methodRowId = 3)))
        val factory = sampleInterface("IWidgetFactory", "11111111-2222-3333-4444-555555555558")
            .copy(isExclusiveTo = true, methods = listOf(WinRTMethodDefinition("Create", "Sample.Foundation.Widget",
                parameters = listOf(WinRTParameterDefinition("size", "Int32")), methodRowId = 4)))
        val reader = sampleInterface("IReader", "11111111-2222-3333-4444-555555555559").copy(methods = listOf(read))
        val widget = sampleWidget(activation = WinRTActivationShape(
            isActivatable = true, activatableFactoryInterfaceName = factory.qualifiedName,
            staticInterfaceNames = listOf(statics.qualifiedName),
        )).copy(methods = listOf(read, reset), events = events, implementedInterfaces = listOf(
            WinRTInterfaceImplementationDefinition(primary.qualifiedName, isDefault = true),
            WinRTInterfaceImplementationDefinition(version.qualifiedName),
            WinRTInterfaceImplementationDefinition(reader.qualifiedName),
        ))
        val model = modelIn("Sample.Foundation", primary, version, statics, factory, reader, widget, handler)
        for (reference in listOf(false, true)) {
            val files = KotlinProjectionGenerator(emitSupportFiles = true, referenceProjection = reference)
                .generate(model).associateBy { it.relativePath.substringAfterLast('/') }
            val registrar = files.getValue("projection-registrar.tsv").contents
            val source = files.getValue("Widget.kt").contents.normalizedSource()
            for (owner in listOf(primary, version, statics, factory)) {
                assertFalse("${owner.name}.kt" in files)
                assertFalse(registrar.contains(owner.qualifiedName))
                source.assertExcludesAll("${owner.name}.Metadata", "${owner.name}::class")
            }
            assertTrue("IReader.kt" in files)
            registrar.assertContainsAll("Sample.Foundation.IReader", "rc(Sample.Foundation.Widget;{11111111-2222-3333-4444-555555555555})")
            source.assertContainsAll("override fun read(", "fun reset(", "fun count(", "constructor(size: Int)")
            source.assertContainsAll("val updated:", "fun addUpdated(", "fun removeUpdated(")
            source.assertExcludesAll("override fun reset(", "override val updated:", "override fun addUpdated(", "override fun removeUpdated(")
        }
        val split = KotlinProjectionGenerator(generationLayout = KotlinProjectionGenerationLayout.ExpectActualJvm)
            .generate(model)
        assertFalse(split.any { it.relativePath.endsWith("/IWidget.kt") })
        assertTrue(split.any { it.contents.contains("fun reset(") })
    }

    @Test
    fun omitted_interfaces_preserve_open_and_overridden_base_methods() {
        val read = WinRTMethodDefinition("Read", "Int32", methodRowId = 1)
        val base = sampleWidgetInterface().copy(isExclusiveTo = true, methods = listOf(read))
        val child = sampleInterface("IChild", "11111111-2222-3333-4444-555555555556")
            .copy(isExclusiveTo = true, methods = listOf(read))
        val model = modelIn("Sample.Foundation", base, child, sampleWidget().copy(methods = listOf(read)),
            sampleRuntimeClass("Child").copy(baseTypeName = "Sample.Foundation.Widget", methods = listOf(read)))
        val files = KotlinProjectionGenerator().generate(model).associateBy { it.relativePath.substringAfterLast('/') }
        files.getValue("Widget.kt").contents.assertContainsAll("open fun read(")
        files.getValue("Child.kt").contents.assertContainsAll("override fun read(")
    }

    @Test
    fun exclusive_interface_in_public_signature_or_inheritance_is_retained() {
        val contract = sampleWidgetInterface().copy(isExclusiveTo = true)
        val other = sampleInterface("IOther", "11111111-2222-3333-4444-555555555556").copy(isExclusiveTo = true)
        val reader = sampleInterface("IReader", "11111111-2222-3333-4444-555555555557").copy(
            implementedInterfaces = listOf(WinRTInterfaceImplementationDefinition(other.qualifiedName)),
            methods = listOf(WinRTMethodDefinition("Read", contract.qualifiedName)),
        )
        val plans = KotlinProjectionPlanner().plan(modelIn("Sample.Foundation", contract, other, reader))
        assertEquals(setOf("IWidget", "IOther", "IReader"), plans.map { it.type.name }.toSet())
        assertTrue(plans.all { it.visibility == KotlinProjectionVisibility.Public })
    }

    @Test
    fun planner_tracks_reference_declaration_ownership_traits() {
        val model = modelIn("Sample.Foundation",
            WinRTTypeDefinition("Sample.Foundation", "WidgetAttribute", WinRTTypeKind.RuntimeClass,
                baseTypeName = "System.Attribute",
                isAttributeType = true,
                isSealedType = true,
            ),
            WinRTTypeDefinition("Sample.Foundation", "IWidgetOverrides", WinRTTypeKind.Interface,
                isExclusiveTo = true,
                iid = Guid("aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee"),
            ),
            WinRTTypeDefinition("Sample.Foundation", "InternalContract", WinRTTypeKind.Interface,
                isProjectionInternal = true,
                iid = Guid("11111111-bbbb-cccc-dddd-eeeeeeeeeeee"),
            ),
            WinRTTypeDefinition("Sample.Foundation", "WidgetContract", WinRTTypeKind.Struct,
                isApiContract = true,
            ),
            WinRTTypeDefinition("Sample.Foundation", "WidgetStatics", WinRTTypeKind.RuntimeClass,
                isStaticType = true,
            ),
            WinRTTypeDefinition("Sample.Foundation", "Widget", WinRTTypeKind.RuntimeClass,
                isSealedType = true,
            ),
        )

        val plansByName = KotlinProjectionPlanner().plan(model).associateBy { it.type.name }

        assertEquals(
            listOf(KotlinProjectionSpecializationKind.AttributeClass),
            plansByName.getValue("WidgetAttribute").specializationKinds,
        )
        assertEquals(listOf(KotlinProjectionModifier.Sealed), plansByName.getValue("WidgetAttribute").modifiers)
        assertTrue(plansByName.getValue("WidgetAttribute").companionKinds.isEmpty())

        assertTrue("IWidgetOverrides" !in plansByName)
        val optedIn = KotlinProjectionPlanner().plan(model, WinRTMetadataProjectionContext(
            sources = emptyList(), idicExclusiveTo = true,
        )).single { it.type.name == "IWidgetOverrides" }
        assertEquals(KotlinProjectionVisibility.Internal, optedIn.visibility)
        assertEquals(listOf(KotlinProjectionSpecializationKind.ExclusiveInterface), optedIn.specializationKinds)
        assertEquals(listOf(KotlinProjectionCompanionKind.Metadata), optedIn.companionKinds)

        assertEquals(KotlinProjectionVisibility.Internal, plansByName.getValue("InternalContract").visibility)
        assertEquals(
            listOf(KotlinProjectionSpecializationKind.ProjectionInternal),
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
        assertEquals(listOf(KotlinProjectionModifier.Static), plansByName.getValue("WidgetStatics").modifiers)
        assertTrue(plansByName.getValue("WidgetStatics").companionKinds.isEmpty())

        assertEquals(listOf(KotlinProjectionModifier.Sealed), plansByName.getValue("Widget").modifiers)
    }

    @Test
    fun generator_renders_shells_for_non_class_declarations() {
        val model = nonClassDeclarationsModel()

        val filesByName = KotlinProjectionGenerator().generate(model).associateBy { it.relativePath.substringAfterLast('/') }

        assertTrue(filesByName.getValue("Status.kt").contents.contains("class Status"))
        assertTrue(filesByName.getValue("Point.kt").contents.contains("class Point"))
        assertTrue(filesByName.getValue("WidgetHandler.kt").contents.contains("fun interface WidgetHandler"))
        assertTrue(filesByName.getValue("WidgetHandler.kt").contents.contains("public operator fun invoke(title: String, count: Int): Boolean"))
    }

    @Test
    fun well_known_struct_helpers_survive_reference_emission() {
        fun struct(namespace: String, name: String, type: String, vararg names: String) =
            WinRTTypeDefinition(namespace, name, WinRTTypeKind.Struct, fields = names.map { WinRTFieldDefinition(it, type) })
        for (xaml in listOf("Windows.UI.Xaml", "Microsoft.UI.Xaml")) {
            val model = modelOf(
                namespaceOf("Windows.Foundation",
                    struct("Windows.Foundation", "Point", "Float", "X", "Y"),
                    struct("Windows.Foundation", "Rect", "Float", "X", "Y", "Width", "Height"),
                    struct("Windows.Foundation", "Size", "Float", "Width", "Height")),
                namespaceOf("Windows.UI", struct("Windows.UI", "Color", "UInt8", "A", "R", "G", "B")),
                namespaceOf(xaml,
                    struct(xaml, "Thickness", "Double", "Left", "Top", "Right", "Bottom"),
                    struct(xaml, "CornerRadius", "Double", "TopLeft", "TopRight", "BottomRight", "BottomLeft"),
                    WinRTTypeDefinition(xaml, "GridLength", WinRTTypeKind.Struct,
                        fields = listOf(WinRTFieldDefinition("Value", "Double"), WinRTFieldDefinition("GridUnitType", "$xaml.GridUnitType"))),
                    WinRTTypeDefinition(xaml, "GridUnitType", WinRTTypeKind.Enum, enumUnderlyingType = WinRTIntegralType.Int32,
                        enumMembers = listOf("Auto", "Pixel", "Star").mapIndexed { i, name -> WinRTEnumMemberDefinition(name, i.toULong()) })),
                namespaceOf("Sample", struct("Sample", "Thickness", "Double", "Left", "Top", "Right", "Bottom"),
                    struct("Sample", "Empty", "Int")),
            )
            for (reference in listOf(false, true)) {
                val files = KotlinProjectionGenerator(referenceProjection = reference).generate(model)
                fun source(name: String) = files.single { it.relativePath.endsWith("/$name.kt") && !it.relativePath.startsWith("sample/") }
                    .contents.replace(Regex("\\s+"), " ")
                source("Point").assertContainsAll("data class Point(", "x: Float = 0.0f", "y: Float = 0.0f",
                    "override fun equals(", "override fun hashCode(")
                source("Size").assertContainsAll("val isEmpty: Boolean")
                source("Rect").assertContainsAll("val left: Float", "val top: Float", "val right: Float", "val bottom: Float",
                    "val isEmpty: Boolean", "operator fun contains(point: Point): Boolean")
                source("Thickness").assertContainsAll("constructor(uniformLength: Double)", "constructor(horizontal: Double, vertical: Double)")
                source("CornerRadius").assertContainsAll("constructor(uniformRadius: Double)")
                source("GridLength").assertContainsAll("GridUnitType = GridUnitType.fromAbi(0)", "constructor(pixels: Double)", "val isAbsolute: Boolean", "val isAuto: Boolean",
                    "val isStar: Boolean", "val auto: GridLength", "fun star(", "Double = 1.0", "fun pixel(")
                source("Color").assertContainsAll("a: UByte = 0u", "override fun toString()", "fun fromArgb(", "argb: UInt", "fun fromRgb(")
                assertEquals(2, Regex("fun fromArgb").findAll(source("Color")).count())
                files.single { it.relativePath == "sample/Thickness.kt" }.contents.assertExcludesAll("uniformLength")
                files.single { it.relativePath == "sample/Empty.kt" }.contents.assertExcludesAll("data class", "fun copy(")
                if (!reference) {
                    source("Rect").assertContainsAll("x + width", "y + height", "point.x <= right", "point.y <= bottom")
                    source("Size").assertContainsAll("width < 0f || height < 0f")
                    source("GridLength").assertContainsAll("GridUnitType.Auto", "GridUnitType.Star", "GridUnitType.Pixel")
                    source("Color").assertContainsAll("0123456789ABCDEF", "CharArray(9)", "argb shr 24", "argb shr 8", "255u")
                    source("Color").assertExcludesAll("HexFormat", "toHexString(")
                }
            }
        }
    }

    @Test
    fun try_helpers_are_default_methods_and_avoid_output_only_overloads() {
        val output = WinRTParameterDefinition("result", "Int", direction = WinRTParameterDirection.Out,
            isOutParameter = true, typeIsByRef = true)
        val method = WinRTMethodDefinition("TryRead", "Boolean", listOf(WinRTParameterDefinition("key", "String"), output))
        val api = sampleWidgetInterface().copy(methods = listOf(
            method, method.copy(name = "TryPair", parameters = listOf(output.copy(name = "first"), output)),
            method.copy(name = "TryList", parameters = listOf(output.copy(typeName = "Array<Int>"))),
            method.copy(name = "TryOther", returnTypeName = "Int"),
            method.copy(name = "TryOverload"), method.copy(name = "TryOverload",
                parameters = listOf(method.parameters.first(), output.copy(typeName = "String"))),
            method.copy(name = "TryExisting"), WinRTMethodDefinition("TryExistingOrNull", "String"),
        ))
        for (reference in listOf(false, true)) {
            val source = KotlinProjectionGenerator(referenceProjection = reference).generate(modelIn(api.namespace, api))
                .single { it.relativePath.endsWith("IWidget.kt") }.contents.substringBefore("companion object")
            source.assertContainsAll("fun tryReadOrNull(key: String): Int?")
            source.assertExcludesAll("tryPairOrNull", "tryListOrNull", "tryOtherOrNull", "tryOverloadOrNull", "tryExistingOrNull(key")
            if (!reference) source.assertContainsAll("val result = WinRTOut<Int>()", "if (tryRead(key, result)) result.value else null")
        }
    }

    @Test
    fun generator_projects_flags_enums_as_bitmask_value_types() {
        val model = modelIn("Windows.System",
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

        val contents = KotlinProjectionGenerator().generate(model)
            .single { it.relativePath.endsWith("VirtualKeyModifiers.kt") }
            .contents

        contents.assertContainsAll(
            "@JvmInline", "public value class VirtualKeyModifiers(", ") : WinRTUInt32EnumValue",
            "override val abiValue: UInt", "@get:WinRTEnumConstant(valueBits = 1L)",
            "public val Control: VirtualKeyModifiers", "get() = VirtualKeyModifiers(1.toUInt())",
            "public fun fromAbi(abiValue: UInt): VirtualKeyModifiers",
            "VirtualKeyModifiers(abiValue)",
            "public operator fun contains(flag: VirtualKeyModifiers): Boolean = hasFlag(flag)",
            "val masked = abiValue and flag.abiValue", "return masked == flag.abiValue",
            "public fun hasFlag(flag: VirtualKeyModifiers): Boolean",
            "public infix fun or(other: VirtualKeyModifiers): VirtualKeyModifiers",
            "Projections.registerUInt32EnumType(",
            "signature = \"enum(Windows.System.VirtualKeyModifiers;u4)\"",
            "public infix fun xor(", "public operator fun plus(", "public operator fun minus(",
            "public fun inv()", "public val isEmpty: Boolean", "abiValue and other.abiValue.inv()",
            "val entries: List<VirtualKeyModifiers>", "fun valueOfOrNull(name: String): VirtualKeyModifiers?",
            "arrayOf(None, Control, Shift)",
            "enumEntries = enumEntries",
        )
        contents.assertExcludesAll(
            "abiValue = { value ->", "internal fun register()", "enum class VirtualKeyModifiers",
            "Unknown Windows.System.VirtualKeyModifiers ABI value",
        )
    }

    @Test
    fun generator_projects_ordinary_enums_as_open_abi_value_types() {
        val model = modelIn("Windows.System",
            WinRTTypeDefinition("Windows.System", "VirtualKey", WinRTTypeKind.Enum,
                enumUnderlyingType = WinRTIntegralType.Int32,
                enumMembers = listOf(
                    WinRTEnumMemberDefinition("None", 0u),
                    WinRTEnumMemberDefinition("LeftButton", 1u),
                ),
            ),
        )

        val contents = KotlinProjectionGenerator().generate(model)
            .single { it.relativePath.endsWith("VirtualKey.kt") }
            .contents

        contents.assertContainsAll(
            "@JvmInline", "public value class VirtualKey(", ") : WinRTInt32EnumValue",
            "override val abiValue: Int", "@get:WinRTEnumConstant(valueBits = 1L)",
            "public val LeftButton: VirtualKey", "get() = VirtualKey(1)",
            "public fun fromAbi(abiValue: Int): VirtualKey", "VirtualKey(abiValue)",
            "Projections.registerInt32EnumType(",
            "signature = \"enum(Windows.System.VirtualKey;i4)\"",
            "val entries: List<VirtualKey>", "fun valueOfOrNull(name: String): VirtualKey?",
            "arrayOf(None, LeftButton)",
            "enumEntries = enumEntries",
        )
        contents.assertExcludesAll(
            "abiValue = { value ->", "internal fun register()", "enum class VirtualKey", "entries.forEach",
            "Unknown Windows.System.VirtualKey ABI value",
        )
    }

    @Test
    fun projected_ref_methods_and_authoring_overrides_share_the_same_holder_types() {
        val api = sampleWidgetInterface("11111111-2222-3333-4444-555555555571").copy(
            methods = listOf(WinRTMethodDefinition("Change", "Unit", methodRowId = 5, parameters = listOf(
                WinRTParameterDefinition("number", "Int32", typeIsByRef = true),
                WinRTParameterDefinition("label", "String", typeIsByRef = true),
                WinRTParameterDefinition("item", "Object", typeIsByRef = true),
            ))),
        )
        val model = modelIn(api.namespace, api, sampleWidget(overridable = true))
        val files = KotlinProjectionGenerator(emitSupportFiles = true,
            projectionContext = WinRTMetadataProjectionContext(sources = emptyList(), component = true)).generate(model)
        fun source(suffix: String) = files.single { it.relativePath.endsWith(suffix) }.contents.normalizedSource()
        for (suffix in listOf("/IWidget.kt", "/Widget.kt")) {
            source(suffix).assertContainsAll("number: WinRTRef<Int>", "label: WinRTRef<String>", "item: WinRTRef<Any?>")
        }
        source("WinRTAuthoringCcwFactories.kt").assertContainsAll(
            "WinRTRef<Int>(PlatformAbi.readInt32(", "WinRTRef<String>(NativeStringMarshaller.fromAbi(",
            "WinRTRef<Any?>(WinRTObjectMarshaller.fromAbi(", "__winrtAuthoringInvokeChange(",
            "PlatformAbi.writeInt32(", "NativeStringMarshaller.disposeAbi(previous)", "disposeComAbi(previous)",
        )
    }

    @Test
    fun authoring_ccw_decodes_and_writes_uint32_flags_enums_through_unsigned_carrier() {
        val model = modelIn("Sample.Foundation",
            WinRTTypeDefinition("Sample.Foundation", "WidgetFlags", WinRTTypeKind.Enum,
                enumUnderlyingType = WinRTIntegralType.UInt32,
                enumMembers = listOf(WinRTEnumMemberDefinition("None", 0u), WinRTEnumMemberDefinition("Enabled", 1u)),
                customAttributes = listOf(WinRTCustomAttributeDefinition("System.FlagsAttribute")),
            ),
            sampleWidgetInterface("11111111-2222-3333-4444-555555555571").copy(
                methods = listOf(
                    WinRTMethodDefinition("EchoFlags", "Sample.Foundation.WidgetFlags",
                        methodRowId = 5,
                        parameters = listOf(WinRTParameterDefinition("flags", "Sample.Foundation.WidgetFlags")),
                    ),
                ),
            ),
            sampleWidget(overridable = true),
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
        ccwFactories.assertExcludesAll("rawArgs", "WidgetFlags.Metadata.fromAbi", "WidgetFlags.Metadata.toAbi")
    }

    @Test
    fun authoring_ccw_decodes_winui_type_name_custom_struct_arguments_through_runtime_marshaler() {
        val model = modelIn("Sample.Foundation",
            sampleWidgetInterface("11111111-2222-3333-4444-555555555572").copy(
                methods = listOf(
                    WinRTMethodDefinition("GetMetadata", "Unit",
                        methodRowId = 5,
                        parameters = listOf(WinRTParameterDefinition("forType", "Windows.UI.Xaml.Interop.TypeName")),
                    ),
                ),
            ),
            sampleWidget(),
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
        ccwFactories.assertExcludesAll(
            "Unsupported authored ABI struct argument Struct(Windows.UI.Xaml.Interop.TypeName)",
            "unsupportedAuthoringAbi",
        )
    }

    @Test
    fun authoring_ccw_writes_mapped_vector_runtime_class_returns_through_common_collection_projection() {
        val model = modelIn("Sample.Foundation",
            sampleInterface("IWidgetItem", "11111111-2222-3333-4444-555555555573"),
            WinRTTypeDefinition("Sample.Foundation", "WidgetItem", WinRTTypeKind.RuntimeClass,
                defaultInterfaceName = "Sample.Foundation.IWidgetItem",
                implementedInterfaces = listOf(
                    WinRTInterfaceImplementationDefinition(
                        interfaceName = "Sample.Foundation.IWidgetItem",
                        isDefault = true,
                    ),
                ),
            ),
            sampleWidgetInterface("11111111-2222-3333-4444-555555555574").copy(
                properties = listOf(
                    WinRTPropertyDefinition("Items", "Windows.Foundation.Collections.IVector<Sample.Foundation.WidgetItem>",
                        getterMethodName = "get_Items",
                        getterMethodRowId = 5,
                    ),
                ),
            ),
            sampleWidget(),
        )

        val ccwFactories = KotlinProjectionGenerator(
            emitSupportFiles = true,
            projectionContext = WinRTMetadataProjectionContext(sources = emptyList(), component = true),
        )
            .generate(model)
            .single { it.relativePath.endsWith("WinRTAuthoringCcwFactories.kt") }
            .contents

        ccwFactories.assertContainsAll(
            "WinRTListProjection.fromManaged(__result",
            "WinRTReferenceValueAdapters.generatedRuntimeClass(WidgetItem::class",
            "WidgetItem.Metadata.TYPE_HANDLE",
            "PlatformAbi.writePointer(rawArgs[0] as RawAddress",
        )
        ccwFactories.assertExcludesAll(
            "collection Vector(Sample.Foundation.WidgetItem) uses unsupported authored ABI shape",
            "unsupportedAuthoringAbi", "ComVtableInvoker.invokeGenericArgs",
        )
    }

    @Test
    fun authoring_ccw_validates_overridable_map_view_key_value_pair_returns_before_support_rendering() {
        val model = modelIn("Sample.Foundation",
            sampleInterface("IResourceCandidate", "11111111-2222-3333-4444-555555555580"),
            WinRTTypeDefinition("Sample.Foundation", "ResourceCandidate", WinRTTypeKind.RuntimeClass,
                defaultInterfaceName = "Sample.Foundation.IResourceCandidate",
                implementedInterfaces = listOf(
                    WinRTInterfaceImplementationDefinition(
                        interfaceName = "Sample.Foundation.IResourceCandidate",
                        isDefault = true,
                    ),
                ),
            ),
            sampleInterface("IResourceMap", "11111111-2222-3333-4444-555555555581").copy(
                methods = listOf(
                    WinRTMethodDefinition("GetValueByIndex", "Windows.Foundation.Collections.IKeyValuePair<String, Sample.Foundation.ResourceCandidate>",
                        methodRowId = 32,
                        parameters = listOf(WinRTParameterDefinition("index", "UInt")),
                    ),
                ),
            ),
            WinRTTypeDefinition("Sample.Foundation", "ResourceMap", WinRTTypeKind.RuntimeClass,
                defaultInterfaceName = "Sample.Foundation.IResourceMap",
                implementedInterfaces = listOf(
                    WinRTInterfaceImplementationDefinition(
                        interfaceName = "Sample.Foundation.IResourceMap",
                        isDefault = true,
                        isOverridable = true,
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
        ccwFactories.assertContainsAll(
            "ComMethodSignature.of(ComAbiValueKind.Int32, ComAbiValueKind.Pointer)",
            "value.__winrtAuthoringInvokeGetValueByIndex(__arg0)",
            "winRTKeyValuePairAdapter(WinRTReferenceValueAdapters.string",
            "WinRTReferenceValueAdapters.generatedRuntimeClass(ResourceCandidate::class",
            "ResourceCandidate.Metadata.TYPE_HANDLE", "createOutputMarshaler(__result).use",
            "PlatformAbi.writePointer(rawArgs[1] as RawAddress",
        )
        ccwFactories.assertExcludesAll(
            "return KeyValuePair(String,Sample.Foundation.ResourceCandidate) uses unsupported authored ABI shape",
            "Unsupported authored ABI return KeyValuePair", "unsupportedAuthoringAbi",
        )
    }

    @Test
    fun authoring_ccw_decodes_reachable_overridable_collection_parameters_before_support_rendering() {
        val model = modelIn("Sample.Foundation",
            sampleInterface("IResourceMap", "11111111-2222-3333-4444-555555555582").copy(
                methods = listOf(
                    WinRTMethodDefinition("Configure", "Unit",
                        methodRowId = 33,
                        parameters = listOf(
                            WinRTParameterDefinition("values", "Windows.Foundation.Collections.IIterable<String>"),
                            WinRTParameterDefinition("lookup", "Windows.Foundation.Collections.IMapView<String, Int>"),
                            WinRTParameterDefinition("entry", "Windows.Foundation.Collections.IKeyValuePair<String, Int>"),
                            WinRTParameterDefinition("bindable", "Microsoft.UI.Xaml.Interop.IBindableVector"),
                            WinRTParameterDefinition("pending", "Windows.Foundation.IAsyncOperation<Int>"),
                        ),
                    ),
                ),
            ),
            WinRTTypeDefinition("Sample.Foundation", "ResourceMap", WinRTTypeKind.RuntimeClass,
                defaultInterfaceName = "Sample.Foundation.IResourceMap",
                implementedInterfaces = listOf(
                    WinRTInterfaceImplementationDefinition(
                        interfaceName = "Sample.Foundation.IResourceMap",
                        isDefault = true,
                        isOverridable = true,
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
        ccwFactories.assertContainsAll(
            "winRTKeyValuePairAdapter(WinRTReferenceValueAdapters.string",
            ").projectAbi(rawArgs[2] as RawAddress)",
        )
        assertTrue(ccwFactories, ccwFactories.normalizedSource().contains("WinRTBindableVectorProjection.fromBorrowedAbi(rawArgs[3] as RawAddress)"))
        ccwFactories.assertContainsAll(
            "WinRTAsyncProjectionInterop.fromBorrowedOperation<Int>",
            "pointer = rawArgs[4] as RawAddress",
            "value.__winrtAuthoringInvokeConfigure(__arg0, __arg1, __arg2, __arg3, __arg4)",
        )
        ccwFactories.assertExcludesAll(
            "uses unsupported authored ABI shape", "Unsupported authored ABI argument",
            "unsupportedAuthoringAbi",
        )
    }

    @Test
    fun generator_rejects_reachable_overridable_ccw_collection_parameters_with_unrenderable_adapters_before_support_rendering() {
        val model = modelIn("Sample.Foundation",
            WinRTTypeDefinition("Sample.Foundation", "WidgetHandler", WinRTTypeKind.Delegate,
                iid = Guid("11111111-2222-3333-4444-555555555583"),
                methods = listOf(WinRTMethodDefinition(name = "Invoke", returnTypeName = "Unit")),
            ),
            sampleInterface("IResourceMap", "11111111-2222-3333-4444-555555555584").copy(
                methods = listOf(
                    WinRTMethodDefinition("LoadAll", "Unit",
                        methodRowId = 34,
                        parameters = listOf(
                            WinRTParameterDefinition("handlers", "Windows.Foundation.Collections.IIterable<Sample.Foundation.WidgetHandler>"),
                        ),
                    ),
                ),
            ),
            WinRTTypeDefinition("Sample.Foundation", "ResourceMap", WinRTTypeKind.RuntimeClass,
                defaultInterfaceName = "Sample.Foundation.IResourceMap",
                implementedInterfaces = listOf(
                    WinRTInterfaceImplementationDefinition(
                        interfaceName = "Sample.Foundation.IResourceMap",
                        isDefault = true,
                        isOverridable = true,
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
        val model = modelIn("Sample.Foundation",
            WinRTTypeDefinition("Sample.Foundation", "WidgetResult", WinRTTypeKind.Enum,
                enumUnderlyingType = WinRTIntegralType.Int32,
                enumMembers = listOf(
                    WinRTEnumMemberDefinition("None", 0u),
                    WinRTEnumMemberDefinition("Accepted", 1u),
                ),
            ),
            sampleWidgetInterface("11111111-2222-3333-4444-555555555575").copy(
                methods = listOf(
                    WinRTMethodDefinition("StartDragAsync", "Windows.Foundation.IAsyncOperation<Sample.Foundation.WidgetResult>",
                        methodRowId = 5,
                    ),
                ),
            ),
            sampleWidget(),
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
        ccwFactories.assertContainsAll("PlatformAbi.writePointer(rawArgs[0] as RawAddress")
        ccwFactories.assertExcludesAll(
            "WinRTAsyncOperationReference.interfaceId(",
            "unsupported return IAsyncOperation(Sample.Foundation.WidgetResult)",
            "unsupportedAuthoringAbi", "ComVtableInvoker.invokeGenericArgs",
        )
    }

    @Test
    fun authoring_ccw_writes_nullable_boolean_reference_returns_through_runtime_reference_projection() {
        val model = modelIn("Sample.Foundation",
            sampleWidgetInterface("11111111-2222-3333-4444-555555555576").copy(
                properties = listOf(
                    WinRTPropertyDefinition("IsSynchronized", "Windows.Foundation.IReference<Boolean>",
                        getterMethodName = "get_IsSynchronized",
                        getterMethodRowId = 5,
                    ),
                ),
            ),
            sampleWidget(),
        )

        val ccwFactories = KotlinProjectionGenerator(
            emitSupportFiles = true,
            projectionContext = WinRTMetadataProjectionContext(sources = emptyList(), component = true),
        )
            .generate(model)
            .single { it.relativePath.endsWith("WinRTAuthoringCcwFactories.kt") }
            .contents

        ccwFactories.assertContainsAll(
            "WinRTReferenceProjection.fromManaged(__result",
            "ParameterizedInterfaceId.createFromParameterizedInterface(",
            "WinRTTypeSignature.boolean()",
            "PlatformAbi.writePointer(rawArgs[0] as RawAddress",
        )
        ccwFactories.assertExcludesAll(
            "return IReference(Boolean) uses unsupported authored ABI shape",
            "unsupportedAuthoringAbi", "ComVtableInvoker.invokeGenericArgs",
        )
    }

    @Test
    fun authoring_ccw_decodes_reference_parameters_through_runtime_reference_projection() {
        val model = modelIn("Sample.Foundation",
            sampleWidgetInterface("11111111-2222-3333-4444-555555555577").copy(
                methods = listOf(
                    WinRTMethodDefinition("Configure", "Unit",
                        methodRowId = 6,
                        parameters = listOf(
                            WinRTParameterDefinition("enabled", "Windows.Foundation.IReference<Boolean>"),
                            WinRTParameterDefinition("names", "Windows.Foundation.IReferenceArray<String>"),
                        ),
                    ),
                ),
            ),
            sampleWidget(overridable = true),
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
        ccwFactories.assertContainsAll(
            "WinRTReferenceProjection.fromAbi(rawArgs[0] as RawAddress",
            "WinRTReferenceArrayProjection.fromAbi(rawArgs[1] as RawAddress",
            "ParameterizedInterfaceId.createFromParameterizedInterface(",
            "WinRTTypeSignature.boolean()", "WinRTTypeSignature.string()",
            "value.__winrtAuthoringInvokeConfigure(__arg0, __arg1)",
        )
        ccwFactories.assertExcludesAll(
            "argument IReference(Boolean) uses unsupported authored ABI shape",
            "argument IReferenceArray(String) uses unsupported authored ABI shape",
            "Unsupported authored ABI argument", "unsupportedAuthoringAbi",
        )
    }

    @Test
    fun authoring_ccw_decodes_and_writes_property_value_through_runtime_value_projection() {
        val model = modelIn("Sample.Foundation",
            sampleWidgetInterface("11111111-2222-3333-4444-555555555578").copy(
                methods = listOf(
                    WinRTMethodDefinition("Normalize", "Windows.Foundation.IPropertyValue",
                        methodRowId = 7,
                        parameters = listOf(WinRTParameterDefinition("value", "Windows.Foundation.IPropertyValue")),
                    ),
                ),
            ),
            sampleWidget(overridable = true),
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
        ccwFactories.assertContainsAll(
            "value.__winrtAuthoringInvokeNormalize(__arg0)",
            "WinRTPropertyValueProjection.fromManaged(__result)",
            "PlatformAbi.writePointer(rawArgs[1] as RawAddress",
        )
        ccwFactories.assertExcludesAll(
            "IPropertyValue uses unsupported authored ABI shape",
            "Unsupported authored ABI argument", "Unsupported authored ABI return", "unsupportedAuthoringAbi",
        )
    }

    @Test
    fun authoring_ccw_decodes_and_writes_runtime_owned_custom_objects_through_system_projection_marshalers() {
        val model = modelIn("Sample.Foundation",
            sampleWidgetInterface("11111111-2222-3333-4444-555555555579").copy(
                methods = listOf(
                    WinRTMethodDefinition("NormalizeCommand", "Microsoft.UI.Xaml.Input.ICommand",
                        methodRowId = 8,
                        parameters = listOf(WinRTParameterDefinition("value", "Microsoft.UI.Xaml.Input.ICommand")),
                    ),
                ),
            ),
            sampleWidget(overridable = true),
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
        ccwFactories.assertContainsAll("PlatformAbi.writePointer(rawArgs[1] as RawAddress")
        ccwFactories.assertExcludesAll(
            "ICommand.Metadata.wrap", "__returnReference.acquireOwnedPointer()",
            "ICommand uses unsupported authored ABI shape", "Unsupported authored ABI argument",
            "Unsupported authored ABI return", "unsupportedAuthoringAbi",
        )
    }

    @Test
    fun authoring_ccw_writes_bindable_collection_returns_through_runtime_projection() {
        val model = modelIn("Sample.Foundation",
            sampleWidgetInterface("11111111-2222-3333-4444-555555555585").copy(
                methods = listOf(
                    WinRTMethodDefinition("Snapshot", "Windows.UI.Xaml.Interop.IBindableVectorView",
                        methodRowId = 9,
                        parameters = listOf(
                            WinRTParameterDefinition("items", "Microsoft.UI.Xaml.Interop.IBindableVector"),
                        ),
                    ),
                ),
            ),
            sampleWidget(overridable = true),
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
        ccwFactories.assertContainsAll(
            "value.__winrtAuthoringInvokeSnapshot(__arg0)",
            "WinRTBindableVectorViewProjection.fromManaged(__result)",
            "PlatformAbi.writePointer(rawArgs[1] as RawAddress",
        )
        ccwFactories.assertExcludesAll(
            "IBindableVectorView uses unsupported authored ABI shape",
            "Unsupported authored ABI return", "unsupportedAuthoringAbi",
        )
    }

    @Test
    fun renderer_uses_visibility_modifiers_and_metadata_companion_shells() {
        val contract = WinRTTypeDefinition("Sample.Foundation", "IWidget", WinRTTypeKind.Interface,
            iid = Guid("22222222-2222-3333-4444-555555555555"),
            methods = listOf(
                WinRTMethodDefinition("Rename", "String",
                    parameters = listOf(WinRTParameterDefinition("value", "String")),
                    methodRowId = 25,
                ),
                WinRTMethodDefinition("Rename", "String",
                    parameters = listOf(
                        WinRTParameterDefinition("value", "String"),
                        WinRTParameterDefinition("culture", "String"),
                    ),
                    methodRowId = 26,
                ),
                WinRTMethodDefinition("ReceiveNamesForPrefix", "Unit",
                    parameters = listOf(
                        WinRTParameterDefinition("prefix", "String"),
                        WinRTParameterDefinition("names", "Array<String>", typeIsByRef = true, isOutParameter = true),
                    ),
                    methodRowId = 27,
                ),
            ),
            properties = listOf(
                WinRTPropertyDefinition("Name", "String",
                    getterMethodName = "get_Name",
                    setterMethodName = "put_Name",
                    getterMethodRowId = 21,
                    setterMethodRowId = 28,
                ),
                WinRTPropertyDefinition("Owner", "Sample.Foundation.Widget?",
                    getterMethodName = "get_Owner",
                    getterMethodRowId = 29,
                ),
            ),
            events = listOf(
                WinRTEventDefinition(name = "Changed", delegateTypeName = "Sample.Foundation.WidgetHandler", addMethodRowId = 23, removeMethodRowId = 24),
            ),
        )
        val model = modelIn("Sample.Foundation",
            sampleInterface("IInternalContract", "11111111-2222-3333-4444-555555555555").copy(
                isProjectionInternal = true,
                properties = listOf(
                    WinRTPropertyDefinition(name = "Name", typeName = "String", getterMethodName = "get_Name", getterMethodRowId = 5),
                ),
                events = listOf(
                    WinRTEventDefinition(name = "Changed", delegateTypeName = "Sample.Foundation.WidgetHandler", addMethodRowId = 9, removeMethodRowId = 10),
                ),
            ),
            contract,
            sampleInterface("IWidgetStatics", "33333333-2222-3333-4444-555555555555").copy(
                methods = listOf(
                    WinRTMethodDefinition("Find", "Sample.Foundation.Widget",
                        parameters = listOf(WinRTParameterDefinition("name", "String")),
                        methodRowId = 30,
                    ),
                    WinRTMethodDefinition("Find", "Sample.Foundation.Widget",
                        parameters = listOf(
                            WinRTParameterDefinition("name", "String"),
                            WinRTParameterDefinition("culture", "String"),
                        ),
                        methodRowId = 31,
                    ),
                ),
                properties = listOf(
                    WinRTPropertyDefinition("Count", "Int",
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
            sampleInterface("IWidgetFactory", "44444444-2222-3333-4444-555555555555").copy(
                methods = listOf(
                    WinRTMethodDefinition("CreateInstance", "Sample.Foundation.Widget",
                        parameters = listOf(
                            WinRTParameterDefinition("baseInterface", "System.Object"),
                            WinRTParameterDefinition("innerInterface", "System.Object"),
                        ),
                        methodRowId = 13,
                    ),
                ),
            ),
            WinRTTypeDefinition("Sample.Foundation", "Widget", WinRTTypeKind.RuntimeClass,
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
                    WinRTMethodDefinition("create", "Widget",
                        isStatic = true,
                        methodRowId = 20,
                    ),
                ) + contract.methods,
                properties = contract.properties,
                events = contract.events,
            ),
            WinRTTypeDefinition("Sample.Foundation", "WidgetStatics", WinRTTypeKind.RuntimeClass,
                isStaticType = true,
            ),
            WinRTTypeDefinition("Sample.Foundation", "WidgetHandler", WinRTTypeKind.Delegate,
                iid = Guid("55555555-2222-3333-4444-555555555555"),
                methods = listOf(
                    WinRTMethodDefinition("Invoke", "Unit",
                        parameters = listOf(WinRTParameterDefinition("value", "String")),
                    ),
                ),
            ),
            WinRTTypeDefinition("Sample.Foundation", "WidgetContract", WinRTTypeKind.Struct,
                isApiContract = true,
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
        iWidgetContents.assertContainsAll(
            "fun rename(`value`: String): String",
            "fun rename(`value`: String, culture: String): String",
            "fun receiveNamesForPrefix(prefix: String): Array<String>",
            "var name: String", "val owner: Widget?",
        )
        iWidgetContents.assertExcludesAll("receiveNamesForPrefix(prefix: String, names: Array<String>)")

        val widgetContents = filesByName.getValue("Widget.kt").contents
        widgetContents.assertContainsAll(
            "public class Widget internal constructor(",
            "private val _defaultInterface: ComObjectReference",
            "public constructor() : this(Metadata.__winrtActivate(), kotlin.Unit)",
            "_activationFactoryCache ?: _activationFactoryMake()",
            "ActivationFactory.get(TYPE_NAME)",
        )
        widgetContents.assertExcludesAll("val _inner: IInspectableReference")
        assertTrue(
            widgetContents,
            widgetContents.contains(
                "_activationFactory.activateDefaultInstance(Metadata.DEFAULT_INTERFACE_IID)",
            ),
        )
        widgetContents.assertContainsAll(
            "fun rename(`value`: String): String",
            "fun rename(`value`: String, culture: String): String",
            "fun receiveNamesForPrefix(prefix: String): Array<String>",
            "RECEIVENAMESFORPREFIX_SLOT", "var name: String", "WinRTProjectionIntrinsic.setString(",
            "val owner: Widget?", "companion object Metadata",
            "internal fun acquireInterface(instance: IInspectableReference, iid: Guid): IUnknownReference",
        )
        widgetContents.assertExcludesAll(
            "ActivationFactoryReference by lazy",
            "ActivationFactory.activateInstance(Metadata.TYPE_NAME)",
            "receiveNamesForPrefix(prefix: String, names: Array<String>)",
            "init {\n        register()\n    }",
        )
        val widgetWrapping = widgetContents.replace(Regex("\\s+"), " ")
        assertTrue(widgetWrapping.contains("ComWrappersSupport.registerRuntimeClassFactory(TYPE_NAME) { instance -> Widget(instance, kotlin.Unit) }"))
        widgetContents.assertContainsAll(
            "Projections.registerCustomAbiTypeMapping(", "isRuntimeClass = true",
            "Projections.registerDefaultInterfaceType(Widget::class, IWidget::class, DEFAULT_INTERFACE_IID)",
        )
        widgetContents.assertExcludesAll("internal fun register()")
        widgetWrapping.assertContainsAll(
            "ComWrappersSupport.wrapSealedRuntimeClass(instance, Widget::class)",
            "reference -> Widget(reference, kotlin.Unit)",
        )
        widgetContents.assertContainsAll("public constructor() : this(Metadata.__winrtCompose_createInstance(), kotlin.Unit)")
        widgetContents.assertExcludesAll("METHOD_ROW_ID")
        assertFalse(filesByName.getValue("IWidgetStatics.kt").contents.contains("METHOD_ROW_ID"))
        widgetContents.assertContainsAll(
            "fun acquireDefaultInterface(instance: IInspectableReference): IUnknownReference",
            "acquireInterface(instance, DEFAULT_INTERFACE_IID)",
            "fun create(): Widget", "fun find(name: String): Widget",
            "fun find(name: String, culture: String): Widget",
            "STATIC_FIND_30_SLOT", "STATIC_FIND_31_SLOT", "Metadata.wrap(", "var count: Int",
            "STATIC_COUNT_SETTER_SLOT", "val changed: WinRTEvent<WidgetHandler>",
            "fun addChanged(handler: WidgetHandler?): EventRegistrationToken",
            "fun removeChanged(token: EventRegistrationToken)",
            "val loaded: WinRTEvent<WidgetHandler>",
            "__winrtEventLoadedCache ?: __winrtEventLoadedMake()",
            "Metadata.iWidgetStatics()",
            "fun addLoaded(handler: WidgetHandler?): EventRegistrationToken =",
            "loaded.add(handler)", "internal fun __winrtActivate",
            "_factoryInterfaceCache ?: _factoryInterfaceMake()",
            "_iWidgetStaticsCache ?: _iWidgetStaticsMake()",
            "_iWidgetFactoryCache ?: _iWidgetFactoryMake()",
            "fun iWidgetStatics(): IUnknownReference",
            "fun __winrtActivate(): IInspectableReference",
            "ActivationFactory.get(TYPE_NAME, Guid(",
            "@Volatile",
        )
        widgetContents.assertExcludesAll(
            "object ActivationFactory", "object ComposableFactory", "object StaticInterfaces",
            "lazy(LazyThreadSafetyMode.PUBLICATION)",
        )
        val composableFactoryContents = widgetContents.substringAfter("fun __winrtCompose_createInstance")
        composableFactoryContents.assertContainsAll("val __factory = _iWidgetFactory")
        composableFactoryContents.assertExcludesAll("fun acquire(factoryInterfaceIid: Guid)")
        widgetContents.assertContainsAll(
            "fun __winrtCompose_createInstance(): IInspectableReference", "IWidgetFactory.Metadata.CREATEINSTANCE_SLOT",
            "attachComposableFactoryResult(__factoryResult,",
            "ComWrappersSupport.registerComposableWrapper(this, nativeObject)",
        )
        assertEquals(1, "companion object Metadata".toRegex().findAll(widgetContents).count())

        val widgetFactoryContents = filesByName.getValue("IWidgetFactory.kt").contents
        widgetFactoryContents.assertContainsAll("const val CREATEINSTANCE_SLOT: Int = 6")
        widgetFactoryContents.assertExcludesAll("METHOD_ROW_ID")

        assertTrue(filesByName.getValue("WidgetStatics.kt").contents.contains("public class WidgetStatics"))
        assertTrue(filesByName.getValue("WidgetStatics.kt").contents.contains("static WinRT class shell"))
        assertTrue(filesByName.getValue("WidgetContract.kt").contents.contains("public class WidgetContract"))
        assertTrue(filesByName.getValue("WidgetContract.kt").contents.contains("api contract WinRT declaration shell"))
    }

    private fun assertSealedJsonObjectDefaultInterface(jsonObject: String) {
        jsonObject.assertContainsAll(
            "@file:OptIn(\n  InternalWinRTApi::class,\n  ExperimentalAtomicApi::class,\n)",
            "private val _defaultInterface: ComObjectReference",
            "get() = nativeObject",
        )
        jsonObject.assertExcludesAll("val _inner: IInspectableReference")
        assertTrue(jsonObject, jsonObject.replace(Regex("\\s+"), " ").contains("castOwnedInspectableReference(_inner, Metadata.DEFAULT_INTERFACE_IID)"))
        jsonObject.assertExcludesAll(
            "private val _defaultInterface: ComObjectReference by lazy",
            "private val _defaultInterfaceCache:", "private fun _defaultInterfaceMake()",
            "publishWinRTObjectReference(_defaultInterfaceCache, candidate)",
            "WinRTObjectReferenceCache", "createReference = {", "_defaultInterfaceCache.value",
        )
    }

    private fun windowsDataJsonProjectionModel(): WinRTMetadataModel =
        modelIn("Windows.Data.Json",
            WinRTTypeDefinition("Windows.Data.Json", "IJsonValue", WinRTTypeKind.Interface,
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
                    WinRTPropertyDefinition("ValueType", "Windows.Data.Json.JsonValueType",
                        getterMethodName = "get_ValueType",
                    ),
                ),
            ),
            WinRTTypeDefinition("Windows.Data.Json", "IJsonValueStatics", WinRTTypeKind.Interface,
                iid = Guid("5F6B544A-2F53-48E1-91A3-F78B50A6345C"),
                methods = listOf(
                    WinRTMethodDefinition(name = "parse", returnTypeName = "Windows.Data.Json.JsonValue", parameters = listOf(WinRTParameterDefinition("json", "String"))),
                    WinRTMethodDefinition(name = "tryParse", returnTypeName = "Windows.Data.Json.JsonValue", parameters = listOf(WinRTParameterDefinition("json", "String"))),
                    WinRTMethodDefinition(name = "createBooleanValue", returnTypeName = "Windows.Data.Json.JsonValue", parameters = listOf(WinRTParameterDefinition("value", "Boolean"))),
                    WinRTMethodDefinition(name = "createNumberValue", returnTypeName = "Windows.Data.Json.JsonValue", parameters = listOf(WinRTParameterDefinition("value", "Double"))),
                    WinRTMethodDefinition(name = "createStringValue", returnTypeName = "Windows.Data.Json.JsonValue", parameters = listOf(WinRTParameterDefinition("value", "String"))),
                ),
            ),
            WinRTTypeDefinition("Windows.Data.Json", "JsonValue", WinRTTypeKind.RuntimeClass,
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
            WinRTTypeDefinition("Windows.Data.Json", "IJsonObject", WinRTTypeKind.Interface,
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
            WinRTTypeDefinition("Windows.Data.Json", "IJsonObjectStatics", WinRTTypeKind.Interface,
                iid = Guid("2289F159-54DE-45D8-ABCC-22603FA066A0"),
                methods = listOf(
                    WinRTMethodDefinition(name = "parse", returnTypeName = "Windows.Data.Json.JsonObject", parameters = listOf(WinRTParameterDefinition("json", "String"))),
                    WinRTMethodDefinition(name = "tryParse", returnTypeName = "Windows.Data.Json.JsonObject", parameters = listOf(WinRTParameterDefinition("json", "String"))),
                ),
            ),
            WinRTTypeDefinition("Windows.Data.Json", "JsonObject", WinRTTypeKind.RuntimeClass,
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
            WinRTTypeDefinition("Windows.Data.Json", "IJsonArray", WinRTTypeKind.Interface,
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
            WinRTTypeDefinition("Windows.Data.Json", "IJsonArrayStatics", WinRTTypeKind.Interface,
                iid = Guid("DB1434A9-E164-499F-93E2-8A8F49BB90BA"),
                methods = listOf(
                    WinRTMethodDefinition(name = "parse", returnTypeName = "Windows.Data.Json.JsonArray", parameters = listOf(WinRTParameterDefinition("json", "String"))),
                    WinRTMethodDefinition(name = "tryParse", returnTypeName = "Windows.Data.Json.JsonArray", parameters = listOf(WinRTParameterDefinition("json", "String"))),
                ),
            ),
            WinRTTypeDefinition("Windows.Data.Json", "JsonArray", WinRTTypeKind.RuntimeClass,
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
            WinRTTypeDefinition("Windows.Data.Json", "IJsonErrorStatics", WinRTTypeKind.Interface,
                iid = Guid("FE616766-BF27-4064-87B7-6563BB11CE2E"),
                methods = listOf(
                    WinRTMethodDefinition(name = "getJsonStatus", returnTypeName = "Windows.Data.Json.JsonErrorStatus", parameters = listOf(WinRTParameterDefinition("hResult", "Int"))),
                ),
            ),
            WinRTTypeDefinition("Windows.Data.Json", "JsonError", WinRTTypeKind.RuntimeClass,
                isSealedType = true,
                activation = WinRTActivationShape(
                    staticInterfaceNames = listOf("Windows.Data.Json.IJsonErrorStatics"),
                ),
                methods = listOf(
                    WinRTMethodDefinition(name = "getJsonStatus", returnTypeName = "Windows.Data.Json.JsonErrorStatus", parameters = listOf(WinRTParameterDefinition("hResult", "Int")), isStatic = true),
                ),
            ),
            WinRTTypeDefinition("Windows.Data.Json", "JsonErrorStatus", WinRTTypeKind.Enum,
                enumUnderlyingType = WinRTIntegralType.Int32,
                enumMembers = listOf(
                    WinRTEnumMemberDefinition("Unknown", 0u),
                    WinRTEnumMemberDefinition("InvalidJsonString", 1u),
                ),
            ),
            WinRTTypeDefinition("Windows.Data.Json", "JsonValueType", WinRTTypeKind.Enum,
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

private fun nonClassDeclarationsModel() = modelIn("Sample.Foundation",
    WinRTTypeDefinition("Sample.Foundation", "Status", WinRTTypeKind.Enum),
    WinRTTypeDefinition("Sample.Foundation", "Point", WinRTTypeKind.Struct),
    WinRTTypeDefinition("Sample.Foundation", "WidgetHandler", WinRTTypeKind.Delegate,
        iid = Guid("55555555-2222-3333-4444-555555555555"),
        methods = listOf(
            WinRTMethodDefinition("Invoke", "Boolean",
                parameters = listOf(
                    WinRTParameterDefinition("title", "String"),
                    WinRTParameterDefinition("count", "Int"),
                ),
            ),
        ),
    ),
)
