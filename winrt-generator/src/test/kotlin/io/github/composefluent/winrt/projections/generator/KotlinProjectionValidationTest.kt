package io.github.composefluent.winrt.projections.generator

import io.github.composefluent.winrt.metadata.WinRTActivationShape
import io.github.composefluent.winrt.metadata.WinRTEnumMemberDefinition
import io.github.composefluent.winrt.metadata.WinRTFieldDefinition
import io.github.composefluent.winrt.metadata.WinRTGenericParameterDefinition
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
import io.github.composefluent.winrt.runtime.Guid
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class KotlinProjectionValidationTest {
    @Test
    fun generator_rejects_runtime_surface_without_required_interface_iid() {
        val model = modelIn("Sample.Foundation",
            sampleWidgetInterface().copy(
                implementedInterfaces = listOf(
                    WinRTInterfaceImplementationDefinition("Sample.Foundation.IWidgetRequired"),
                ),
            ),
            WinRTTypeDefinition("Sample.Foundation", "IWidgetRequired", WinRTTypeKind.Interface),
            sampleWidget(),
        )

        assertProjectionRejected(model,
            "requires interface Sample.Foundation.IWidget required interface Sample.Foundation.IWidgetRequired to carry metadata IID before projection rendering",
        )
    }

    @Test
    fun generator_rejects_event_surface_without_delegate_definition() {
        val model = modelIn("Sample.Foundation",
            sampleWidgetInterface().copy(
                events = listOf(eventWithAccessors("Updated", "Sample.Foundation.WidgetUpdatedHandler", 6, 7)),
            ),
        )

        assertProjectionRejected(model,
            "requires interface Sample.Foundation.IWidget event Updated delegate Sample.Foundation.WidgetUpdatedHandler to be present in the metadata model",
        )
    }

    @Test
    fun generator_uses_the_event_state_for_zero_argument_delegate_callbacks() {
        val handler = WinRTTypeDefinition("Sample.Foundation", "SignalHandler", WinRTTypeKind.Delegate,
            iid = Guid("11111111-2222-3333-4444-555555555555"),
            methods = listOf(WinRTMethodDefinition("Invoke", "Unit")),
        )
        val source = WinRTTypeDefinition("Sample.Foundation", "ISignal", WinRTTypeKind.Interface,
            iid = Guid("11111111-2222-3333-4444-555555555556"),
            events = listOf(
                WinRTEventDefinition(
                    "Changed", handler.qualifiedName,
                    addMethodName = "add_Changed", removeMethodName = "remove_Changed",
                    addMethodRowId = 6, removeMethodRowId = 7,
                ),
            ),
        )
        val model = WinRTMetadataModel(listOf(WinRTNamespace("Sample.Foundation", listOf(handler, source))))
        val helpers = KotlinProjectionGenerator(emitSupportFiles = true).generate(model)
            .filter { "WinRTEventProjectionHelper" in it.relativePath }
            .joinToString("\n") { it.contents }.normalizedSource()

        helpers.assertContainsAll(
            "object : EventSourceState<SignalHandler>(",
            "override fun createEventInvoke(): SignalHandler = this",
            "override fun invoke() { forEachHandler { handler -> handler.invoke() }",
        )
    }

    @Test
    fun generator_accepts_mapped_typed_event_handler_without_delegate_definition() {
        val model = modelIn("Sample.Foundation",
            sampleWidgetInterface().copy(
                events = listOf(
                    eventWithAccessors("Updated", "Windows.Foundation.TypedEventHandler<Sample.Foundation.Widget,System.Object>", 6, 7),
                ),
            ),
            sampleWidget(),
        )

        val contents = KotlinProjectionGenerator()
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
            .getValue("IWidget.kt")
            .contents

        assertTrue(contents.contains("fun addUpdated(handler: TypedEventHandler<Widget?, Any?>?): EventRegistrationToken"))
    }

    @Test
    fun generator_rejects_event_surface_without_delegate_iid() {
        val model = modelIn("Sample.Foundation",
            sampleWidgetInterface().copy(
                events = listOf(eventWithAccessors("Updated", "Sample.Foundation.WidgetUpdatedHandler", 6, 7)),
            ),
            WinRTTypeDefinition("Sample.Foundation", "WidgetUpdatedHandler", WinRTTypeKind.Delegate,
                methods = listOf(
                    WinRTMethodDefinition("Invoke", "Unit",
                        parameters = listOf(
                            WinRTParameterDefinition("sender", "Object"),
                            WinRTParameterDefinition("args", "Object"),
                        ),
                    ),
                ),
            ),
        )

        assertProjectionRejected(model,
            "requires interface Sample.Foundation.IWidget event Updated delegate Sample.Foundation.WidgetUpdatedHandler to carry metadata IID before projection rendering",
        )
    }

    @Test
    fun generator_rejects_mapped_event_handler_without_event_args_type_before_projection_rendering() {
        val model = modelIn("Sample.Foundation",
            sampleWidgetInterface("11111111-2222-3333-4444-555555555565").copy(
                events = listOf(eventWithAccessors("Updated", "Windows.Foundation.EventHandler", 6, 7)),
            ),
        )

        assertProjectionRejected(model,
            "Generator requires interface Sample.Foundation.IWidget event Updated mapped delegate Windows.Foundation.EventHandler to carry 1 generic argument(s) before projection rendering; found 0.",
        )
    }

    @Test
    fun generator_rejects_mapped_property_changed_event_handler_with_generic_argument_before_projection_rendering() {
        val model = modelIn("Sample.Foundation",
            sampleWidgetInterface("11111111-2222-3333-4444-555555555566").copy(
                events = listOf(
                    eventWithAccessors("PropertyChanged", "Microsoft.UI.Xaml.Data.PropertyChangedEventHandler<String>", 6, 7),
                ),
            ),
        )

        assertProjectionRejected(model,
            "Generator requires interface Sample.Foundation.IWidget event PropertyChanged mapped delegate Microsoft.UI.Xaml.Data.PropertyChangedEventHandler<String> to carry 0 generic argument(s) before projection rendering; found 1.",
        )
    }

    @Test
    fun generator_rejects_runtime_event_without_accessor_binding() {
        val model = modelIn("Sample.Foundation",
            WinRTTypeDefinition("Sample.Foundation", "WidgetUpdatedHandler", WinRTTypeKind.Delegate,
                iid = Guid("22222222-3333-4444-5555-666666666666"),
                methods = listOf(
                    WinRTMethodDefinition("Invoke", "Unit",
                        parameters = listOf(
                            WinRTParameterDefinition("sender", "Object"),
                            WinRTParameterDefinition("args", "Object"),
                        ),
                    ),
                ),
            ),
            sampleWidgetInterface(),
            WinRTTypeDefinition("Sample.Foundation", "Widget", WinRTTypeKind.RuntimeClass,
                defaultInterfaceName = "Sample.Foundation.IWidget",
                events = listOf(eventWithAccessors("Updated", "Sample.Foundation.WidgetUpdatedHandler", 6, 7)),
            ),
        )

        assertProjectionRejected(model,
            "requires runtime class Sample.Foundation.Widget event Updated add binding UPDATED_ADD_SLOT to be present before projection rendering",
        )
    }

    @Test
    fun generator_binds_runtime_event_declared_on_instantiated_generic_interface() {
        val model = modelIn("Windows.Foundation.Collections",
            collectionInterface("IMap", "11111111-2222-3333-4444-555555555556", 2).copy(
                methods = listOf(
                    WinRTMethodDefinition("Lookup", "T1", parameters = listOf(WinRTParameterDefinition("key", "T0"))),
                    WinRTMethodDefinition("HasKey", "Boolean", parameters = listOf(WinRTParameterDefinition("key", "T0"))),
                    WinRTMethodDefinition("Insert", "Boolean", parameters = listOf(WinRTParameterDefinition("key", "T0"), WinRTParameterDefinition("value", "T1"))),
                    WinRTMethodDefinition("Remove", "Unit", parameters = listOf(WinRTParameterDefinition("key", "T0"))),
                    WinRTMethodDefinition("Clear", "Unit"),
                ),
                properties = listOf(WinRTPropertyDefinition("Size", "UInt", getterMethodName = "get_Size")),
            ),
            collectionInterface("IObservableMap", "11111111-2222-3333-4444-555555555557", 2).copy(
                implementedInterfaces = listOf(
                    WinRTInterfaceImplementationDefinition(
                        interfaceName = "Windows.Foundation.Collections.IMap<T0, T1>",
                    ),
                ),
                events = listOf(
                    eventWithAccessors("MapChanged", "Windows.Foundation.Collections.MapChangedEventHandler<T0,T1>", 10, 11),
                ),
            ),
            WinRTTypeDefinition("Windows.Foundation.Collections", "IPropertySet", WinRTTypeKind.Interface,
                iid = Guid("11111111-2222-3333-4444-55555555555a"),
                implementedInterfaces = listOf(
                    WinRTInterfaceImplementationDefinition(
                        interfaceName = "Windows.Foundation.Collections.IObservableMap<String, System.Object>",
                    ),
                ),
            ),
            WinRTTypeDefinition("Windows.Foundation.Collections", "IValueSet", WinRTTypeKind.Interface,
                iid = Guid("11111111-2222-3333-4444-55555555555b"),
            ),
            WinRTTypeDefinition("Windows.Foundation.Collections", "ValueSet", WinRTTypeKind.RuntimeClass,
                defaultInterfaceName = "Windows.Foundation.Collections.IValueSet",
                implementedInterfaces = listOf(
                    WinRTInterfaceImplementationDefinition(
                        interfaceName = "Windows.Foundation.Collections.IValueSet",
                        isDefault = true,
                    ),
                    WinRTInterfaceImplementationDefinition(
                        interfaceName = "Windows.Foundation.Collections.IPropertySet",
                    ),
                ),
                events = listOf(
                    eventWithAccessors("MapChanged", "Windows.Foundation.Collections.MapChangedEventHandler<T0,T1>", 20, 21),
                ),
            ),
            collectionInterface("IMapChangedEventArgs", "11111111-2222-3333-4444-555555555558", 1),
            WinRTTypeDefinition("Windows.Foundation.Collections", "MapChangedEventHandler", WinRTTypeKind.Delegate,
                iid = Guid("11111111-2222-3333-4444-555555555559"),
                genericParameterCount = 2,
                methods = listOf(
                    WinRTMethodDefinition("Invoke", "Unit",
                        parameters = listOf(
                            WinRTParameterDefinition("sender", "Windows.Foundation.Collections.IObservableMap<T0,T1>"),
                            WinRTParameterDefinition("event", "Windows.Foundation.Collections.IMapChangedEventArgs<T0>"),
                        ),
                    ),
                ),
            ),
        )

        val filesByName = KotlinProjectionGenerator()
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
        val observableMapContents = filesByName.getValue("IObservableMap.kt").contents
        val propertySetContents = filesByName.getValue("IPropertySet.kt").contents
        val valueSetContents = filesByName.getValue("ValueSet.kt").contents

        observableMapContents.assertContainsAll(
            "const val MAPCHANGED_ADD_SLOT: Int = 6", "const val MAPCHANGED_REMOVE_SLOT: Int = 7",
        )
        propertySetContents.assertContainsAll(
            "internal var _iObservableMapCache: IUnknownReference? = null",
            "get() = _iObservableMapCache ?: _iObservableMapMake()",
            "publishGeneratedWinRTObjectReference(", "{ _iObservableMapCache },",
            "_iObservableMapCache = value", ".createEvent_", "_iObservableMap,",
        )
        propertySetContents.assertExcludesAll(
            "WinRTObjectReferenceCache",
            "nativeObject, IObservableMap.Metadata.MAPCHANGED_ADD_SLOT",
        )
        valueSetContents.assertContainsAll(
            "get() = _iPropertySetProjection.mapChanged",
            "\"Windows.Foundation.Collections.IPropertySet\"",
            "const val MAPCHANGED_ADD_SLOT: Int =", "const val MAPCHANGED_REMOVE_SLOT: Int =",
            "fun addMapChanged", "fun removeMapChanged",
        )
        valueSetContents.assertExcludesAll("MAPCHANGED_ADD_SLOT_OWNER_INTERFACE", "MAPCHANGED_ADD_SLOT_OWNER_CACHE")
    }

    @Test
    fun generator_suppresses_runtime_class_collection_members_when_mapped_map_facade_exists() {
        val model = modelIn("Windows.Foundation.Collections",
            collectionInterface("IMap", "11111111-2222-3333-4444-555555555571", 2).copy(
                methods = listOf(
                    WinRTMethodDefinition("Lookup", "T1", parameters = listOf(WinRTParameterDefinition("key", "T0")), methodRowId = 6),
                    WinRTMethodDefinition("HasKey", "Boolean", parameters = listOf(WinRTParameterDefinition("key", "T0")), methodRowId = 7),
                    WinRTMethodDefinition("Insert", "Boolean", parameters = listOf(WinRTParameterDefinition("key", "T0"), WinRTParameterDefinition("value", "T1")), methodRowId = 8),
                    WinRTMethodDefinition("Remove", "Unit", parameters = listOf(WinRTParameterDefinition("key", "T0")), methodRowId = 9),
                    WinRTMethodDefinition("Clear", "Unit", methodRowId = 10),
                ),
                properties = listOf(
                    WinRTPropertyDefinition("Size", "UInt", getterMethodName = "get_Size", getterMethodRowId = 11),
                ),
            ),
            WinRTTypeDefinition("Windows.Foundation.Collections", "IPropertySet", WinRTTypeKind.Interface,
                iid = Guid("11111111-2222-3333-4444-555555555572"),
                implementedInterfaces = listOf(
                    WinRTInterfaceImplementationDefinition("Windows.Foundation.Collections.IMap<String, System.Object>"),
                ),
                methods = listOf(
                    WinRTMethodDefinition("Lookup", "System.Object", parameters = listOf(WinRTParameterDefinition("key", "String")), methodRowId = 6),
                    WinRTMethodDefinition("HasKey", "Boolean", parameters = listOf(WinRTParameterDefinition("key", "String")), methodRowId = 7),
                    WinRTMethodDefinition("Insert", "Boolean", parameters = listOf(WinRTParameterDefinition("key", "String"), WinRTParameterDefinition("value", "System.Object")), methodRowId = 8),
                    WinRTMethodDefinition("Remove", "Unit", parameters = listOf(WinRTParameterDefinition("key", "String")), methodRowId = 9),
                    WinRTMethodDefinition("Clear", "Unit", methodRowId = 10),
                ),
                properties = listOf(
                    WinRTPropertyDefinition("Size", "UInt", getterMethodName = "get_Size", getterMethodRowId = 11),
                ),
            ),
            WinRTTypeDefinition("Windows.Foundation.Collections", "ValueSet", WinRTTypeKind.RuntimeClass,
                defaultInterfaceName = "Windows.Foundation.Collections.IPropertySet",
                implementedInterfaces = listOf(
                    WinRTInterfaceImplementationDefinition("Windows.Foundation.Collections.IPropertySet", isDefault = true),
                ),
                methods = listOf(
                    WinRTMethodDefinition("Lookup", "System.Object", parameters = listOf(WinRTParameterDefinition("key", "String"))),
                    WinRTMethodDefinition("HasKey", "Boolean", parameters = listOf(WinRTParameterDefinition("key", "String"))),
                    WinRTMethodDefinition("Insert", "Boolean", parameters = listOf(WinRTParameterDefinition("key", "String"), WinRTParameterDefinition("value", "System.Object"))),
                    WinRTMethodDefinition("Remove", "Unit", parameters = listOf(WinRTParameterDefinition("key", "String"))),
                    WinRTMethodDefinition("Clear", "Unit"),
                ),
                properties = listOf(WinRTPropertyDefinition("Size", "UInt", getterMethodName = "get_Size")),
            ),
        )

        val contents = KotlinProjectionGenerator()
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
            .getValue("ValueSet.kt")
            .contents

        contents.assertContainsAll("MutableMap<String, Any?>,", "override val size: Int")
        contents.assertExcludesAll(
            "override val size: UInt", "override fun lookup(key: String)", "override fun hasKey(key: String)",
            "override fun insert(key: String", "override fun remove(key: String) {\n",
        )
    }

    @Test
    fun generator_keeps_non_collection_remove_when_runtime_class_also_has_mapped_iterable_facade() {
        val model = modelOf(
            namespaceOf("Windows.Foundation.Collections",
                collectionInterface("IIterable", "11111111-2222-3333-4444-555555555581", 1),
            ),
            namespaceOf("Sample.Foundation",
                sampleRuntimeClass("Visual"),
                sampleInterface("IVisual", "11111111-2222-3333-4444-555555555582"),
                sampleInterface("IVisualCollection", "11111111-2222-3333-4444-555555555583").copy(
                    methods = listOf(
                        WinRTMethodDefinition("Remove", "Unit",
                            parameters = listOf(WinRTParameterDefinition("child", "Sample.Foundation.Visual")),
                            methodRowId = 6,
                        ),
                    ),
                ),
                WinRTTypeDefinition("Sample.Foundation", "VisualCollection", WinRTTypeKind.RuntimeClass,
                    defaultInterfaceName = "Sample.Foundation.IVisualCollection",
                    implementedInterfaces = listOf(
                        WinRTInterfaceImplementationDefinition("Sample.Foundation.IVisualCollection", isDefault = true),
                        WinRTInterfaceImplementationDefinition("Windows.Foundation.Collections.IIterable<Sample.Foundation.Visual>"),
                    ),
                    methods = listOf(
                        WinRTMethodDefinition("Remove", "Unit",
                            parameters = listOf(WinRTParameterDefinition("child", "Sample.Foundation.Visual")),
                        ),
                    ),
                ),
            ),
        )

        val contents = KotlinProjectionGenerator()
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
            .getValue("VisualCollection.kt")
            .contents

        contents.assertContainsAll("Iterable<Visual?> {", "override fun remove(child: Visual?)")
        assertTrue(contents, contents.memberBody("override fun remove").contains("_defaultInterface"))
    }

    @Test
    fun generator_rejects_static_event_without_accessor_binding() {
        val model = modelIn("Sample.Foundation",
            WinRTTypeDefinition("Sample.Foundation", "WidgetUpdatedHandler", WinRTTypeKind.Delegate,
                iid = Guid("22222222-3333-4444-5555-666666666666"),
                methods = listOf(
                    WinRTMethodDefinition("Invoke", "Unit",
                        parameters = listOf(
                            WinRTParameterDefinition("sender", "Object"),
                            WinRTParameterDefinition("args", "Object"),
                        ),
                    ),
                ),
            ),
            sampleWidgetInterface(),
            sampleInterface("IWidgetStatics", "33333333-4444-5555-6666-777777777777"),
            WinRTTypeDefinition("Sample.Foundation", "Widget", WinRTTypeKind.RuntimeClass,
                defaultInterfaceName = "Sample.Foundation.IWidget",
                activation = WinRTActivationShape(staticInterfaceNames = listOf("Sample.Foundation.IWidgetStatics")),
                events = listOf(
                    eventWithAccessors("Updated", "Sample.Foundation.WidgetUpdatedHandler", 6, 7, isStatic = true),
                ),
            ),
        )

        assertProjectionRejected(model,
            "requires runtime class Sample.Foundation.Widget static event Updated add binding STATIC_UPDATED_ADD_SLOT to be present before projection rendering",
        )
    }

    @Test
    fun planner_does_not_synthesize_static_event_binding_for_invalid_accessor_metadata() {
        val namespace = namespaceOf("Sample.Foundation",
            WinRTTypeDefinition("Sample.Foundation", "WidgetUpdatedHandler", WinRTTypeKind.Delegate,
                iid = Guid("22222222-3333-4444-5555-666666666666"),
                methods = listOf(
                    WinRTMethodDefinition("Invoke", "Unit",
                        parameters = listOf(
                            WinRTParameterDefinition("sender", "Object"),
                            WinRTParameterDefinition("args", "Object"),
                        ),
                    ),
                ),
            ),
            sampleWidgetInterface(),
            sampleInterface("IWidgetStatics", "33333333-4444-5555-6666-777777777777").copy(
                events = listOf(
                    WinRTEventDefinition(
                        name = "Updated",
                        delegateTypeName = "Sample.Foundation.WidgetUpdatedHandler",
                        isStatic = true,
                        addMethodName = "add_Updated",
                        removeMethodName = "remove_Updated",
                        addMethodRowId = 6,
                        removeMethodRowId = 7,
                        hasValidAccessors = false,
                    ),
                ),
            ),
            WinRTTypeDefinition("Sample.Foundation", "Widget", WinRTTypeKind.RuntimeClass,
                defaultInterfaceName = "Sample.Foundation.IWidget",
                activation = WinRTActivationShape(staticInterfaceNames = listOf("Sample.Foundation.IWidgetStatics")),
            ),
        )
        val typesByName = namespace.types.associateBy(WinRTTypeDefinition::qualifiedName)

        val widgetPlan = KotlinProjectionPlanner()
            .planNamespace(
                namespace = namespace,
                interfaceIidsByName = typesByName.mapValues { it.value.iid },
                typesByQualifiedName = typesByName,
            )
            .single { it.type.qualifiedName == "Sample.Foundation.Widget" }

        assertFalse(widgetPlan.staticMemberBindings.any { it.bindingName == "STATIC_UPDATED_ADD_SLOT" })
        assertFalse(widgetPlan.staticMemberBindings.any { it.bindingName == "STATIC_UPDATED_REMOVE_SLOT" })
    }

    @Test
    fun generator_rejects_static_event_accessor_delegate_without_delegate_iid() {
        val model = modelIn("Sample.Foundation",
            WinRTTypeDefinition("Sample.Foundation", "WidgetUpdatedHandler", WinRTTypeKind.Delegate,
                methods = listOf(
                    WinRTMethodDefinition("Invoke", "Unit",
                        parameters = listOf(
                            WinRTParameterDefinition("sender", "Object"),
                            WinRTParameterDefinition("args", "Object"),
                        ),
                    ),
                ),
            ),
            sampleWidgetInterface(),
            sampleInterface("IWidgetStatics", "33333333-4444-5555-6666-777777777777").copy(
                events = listOf(
                    eventWithAccessors("Updated", "Sample.Foundation.WidgetUpdatedHandler", 6, 7, isStatic = true),
                ),
            ),
            WinRTTypeDefinition("Sample.Foundation", "Widget", WinRTTypeKind.RuntimeClass,
                defaultInterfaceName = "Sample.Foundation.IWidget",
                activation = WinRTActivationShape(staticInterfaceNames = listOf("Sample.Foundation.IWidgetStatics")),
            ),
        )

        assertProjectionRejected(model,
            "Generator requires interface Sample.Foundation.IWidgetStatics event Updated delegate Sample.Foundation.WidgetUpdatedHandler to carry metadata IID before projection rendering.",
        )
    }

    @Test
    fun generator_rejects_instance_event_accessor_without_delegate_marshaler_call_plan() {
        val model = modelIn("Sample.Foundation",
            WinRTTypeDefinition("Sample.Foundation", "WidgetUpdatedHandler", WinRTTypeKind.Delegate,
                iid = Guid("22222222-3333-4444-5555-666666666666"),
                methods = listOf(
                    WinRTMethodDefinition("Invoke", "Unit",
                        parameters = listOf(
                            WinRTParameterDefinition("sender", "Object"),
                            WinRTParameterDefinition("value", "Windows.Foundation.IReference<Int32>"),
                        ),
                    ),
                ),
            ),
            sampleWidgetInterface().copy(
                methods = listOf(
                    WinRTMethodDefinition("add_Updated", "Windows.Foundation.EventRegistrationToken",
                        parameters = listOf(WinRTParameterDefinition("handler", "Sample.Foundation.WidgetUpdatedHandler")),
                        isSpecialName = true,
                        methodRowId = 6,
                    ),
                    WinRTMethodDefinition("remove_Updated", "Unit",
                        parameters = listOf(WinRTParameterDefinition("token", "Windows.Foundation.EventRegistrationToken")),
                        isSpecialName = true,
                        methodRowId = 7,
                    ),
                ),
                events = listOf(eventWithAccessors("Updated", "Sample.Foundation.WidgetUpdatedHandler", 6, 7)),
            ),
        )

        val error = runCatching { KotlinProjectionGenerator().generate(model) }.exceptionOrNull()
        val message = error?.message.orEmpty()

        assertNotNull(error)
        assertTrue(error is IllegalArgumentException)
        assertTrue(
            message,
            message.contains(
                "Generator requires interface Sample.Foundation.IWidget event Updated event-source helper " +
                    "for Sample.Foundation.IWidget::Sample.Foundation.WidgetUpdatedHandler to use supported " +
                    "event-source ABI metadata before projection rendering.",
            ),
        )
    }

    @Test
    fun generator_rejects_invalid_delegate_parameters_before_projection_rendering() {
        val widget = sampleWidgetInterface().copy(
            methods = listOf(
                WinRTMethodDefinition("setHandler", "Unit",
                    parameters = listOf(WinRTParameterDefinition("handler", "Sample.Foundation.WidgetHandler")),
                    methodRowId = 6,
                ),
            ),
        )
        val iid = Guid("22222222-3333-4444-5555-666666666666")
        val binding = "requires interface Sample.Foundation.IWidget ABI binding SETHANDLER_SLOT " +
            "parameter handler delegate Sample.Foundation.WidgetHandler"
        val unsupported = "to use supported ABI metadata before projection rendering; " +
            "found Unsupported(Sample.Foundation.NativeHandle)"
        data class Case(val iid: Guid?, val invoke: WinRTMethodDefinition, val diagnostic: String)
        listOf(
            Case(null,
                WinRTMethodDefinition("Invoke", "Unit", listOf(WinRTParameterDefinition("value", "String"))),
                "$binding to carry metadata IID before projection rendering",
            ),
            Case(iid,
                WinRTMethodDefinition("Invoke", "Unit", listOf(
                    WinRTParameterDefinition("handle", "Sample.Foundation.NativeHandle"),
                )),
                "$binding Invoke parameter handle $unsupported",
            ),
            Case(iid,
                WinRTMethodDefinition("Invoke", "Sample.Foundation.NativeHandle"),
                "$binding Invoke return $unsupported",
            ),
        ).forEach { case ->
            val handler = WinRTTypeDefinition("Sample.Foundation", "WidgetHandler", WinRTTypeKind.Delegate,
                iid = case.iid,
                methods = listOf(case.invoke),
            )
            assertProjectionRejected(modelIn("Sample.Foundation", handler, widget), case.diagnostic)
        }
    }

    @Test
    fun generator_renders_event_source_helper_with_key_value_pair_array_payload() {
        val model = modelOf(
            namespaceOf("Windows.Foundation.Collections",
                collectionInterface("IKeyValuePair", "02B51929-C1C4-4A7E-8940-0312B5C18500", 2).copy(
                    methods = listOf(
                        WinRTMethodDefinition("get_Key", "T0",
                            isSpecialName = true,
                            methodRowId = 6,
                        ),
                        WinRTMethodDefinition("get_Value", "T1",
                            isSpecialName = true,
                            methodRowId = 7,
                        ),
                    ),
                    properties = listOf(
                        WinRTPropertyDefinition("Key", "T0",
                            getterMethodName = "get_Key",
                            getterMethodRowId = 6,
                        ),
                        WinRTPropertyDefinition("Value", "T1",
                            getterMethodName = "get_Value",
                            getterMethodRowId = 7,
                        ),
                    ),
                ),
            ),
            namespaceOf("Sample.Foundation",
                WinRTTypeDefinition("Sample.Foundation", "IBox", WinRTTypeKind.Interface,
                    iid = Guid("11111111-2222-3333-4444-555555555556"),
                    genericParameterCount = 1,
                    methods = listOf(
                        WinRTMethodDefinition("get_Value", "Array<Windows.Foundation.Collections.IKeyValuePair<String, String>>",
                            isSpecialName = true,
                            methodRowId = 9,
                        ),
                    ),
                    properties = listOf(
                        WinRTPropertyDefinition("Value", "Array<Windows.Foundation.Collections.IKeyValuePair<String, String>>",
                            getterMethodName = "get_Value",
                            getterMethodRowId = 9,
                        ),
                    ),
                ),
                WinRTTypeDefinition("Sample.Foundation", "WidgetChangedHandler", WinRTTypeKind.Delegate,
                    iid = Guid("22222222-3333-4444-5555-666666666666"),
                    methods = listOf(
                        WinRTMethodDefinition("Invoke", "Unit",
                            parameters = listOf(WinRTParameterDefinition("box", "Sample.Foundation.IBox<String>")),
                        ),
                    ),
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
                    events = listOf(eventWithAccessors("Changed", "Sample.Foundation.WidgetChangedHandler", 6, 7)),
                ),
            ),
        )

        val filesByName = KotlinProjectionGenerator().generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
        val eventHelpers = filesByName.values.joinToString("\n") { it.contents }
        val keyValuePairAbiType = "Windows.Foundation.Collections.IKeyValuePair<String,String>"
        val arrayAbiType = "Array<$keyValuePairAbiType>"
        val normalizedEventHelpers = eventHelpers.normalizedSource()

        assertTrue(
            eventHelpers,
            Regex("WinRTClosedProjection_IBox_[A-Za-z0-9_]+\\.wrap").containsMatchIn(eventHelpers),
        )
        eventHelpers.assertContainsAll("WinRTReferenceValueAdapter<IBox<String>>", "Array<Map.Entry<String, String>>")
        assertTrue(
            eventHelpers,
            normalizedEventHelpers.contains("returnAbiType = \"$arrayAbiType\""),
        )
        eventHelpers.assertContainsAll(
            "name = \"$arrayAbiType\"", "name = \"$keyValuePairAbiType\"",
            "kind = WinRTProjectionAbiTypeKind.ARRAY",
            "kind = WinRTProjectionAbiTypeKind.COM_REFERENCE",
            "type = \"$arrayAbiType\"", "type = \"$keyValuePairAbiType\"",
            "role = WinRTProjectionAbiCodecRole.FROM_ABI",
            "role = WinRTProjectionAbiCodecRole.DISPOSE_ABI",
            "coTaskMemFreeRaw(__arrayData)",
        )
        eventHelpers.assertExcludesAll(
            "createMarshalerArray(", "fromAbiArray(", "Marshaler.referenceValueAdapter(",
            "winRTKeyValuePairAdapter(", "generic-abi-registry",
        )
    }

    @Test
    fun generator_rejects_abi_member_runtime_class_parameter_without_default_interface_iid() {
        val model = modelIn("Sample.Foundation",
            WinRTTypeDefinition("Sample.Foundation", "Widget", WinRTTypeKind.RuntimeClass,
                defaultInterfaceName = "Sample.Foundation.IWidget",
            ),
            WinRTTypeDefinition("Sample.Foundation", "IWidget", WinRTTypeKind.Interface),
            sampleInterface("IWidgetSink", "11111111-2222-3333-4444-555555555555").copy(
                methods = listOf(
                    WinRTMethodDefinition("setWidget", "Unit",
                        parameters = listOf(WinRTParameterDefinition("widget", "Sample.Foundation.Widget")),
                        methodRowId = 6,
                    ),
                ),
            ),
        )

        assertProjectionRejected(model,
            "requires interface Sample.Foundation.IWidgetSink ABI binding SETWIDGET_SLOT parameter widget runtime class Sample.Foundation.Widget to carry default-interface metadata IID before projection rendering",
        )
    }

    @Test
    fun generator_rejects_abi_member_projected_interface_parameter_without_interface_iid() {
        val model = modelIn("Sample.Foundation",
            WinRTTypeDefinition("Sample.Foundation", "IWidget", WinRTTypeKind.Interface),
            sampleInterface("IWidgetSink", "11111111-2222-3333-4444-555555555555").copy(
                methods = listOf(
                    WinRTMethodDefinition("setWidget", "Unit",
                        parameters = listOf(WinRTParameterDefinition("widget", "Sample.Foundation.IWidget")),
                        methodRowId = 6,
                    ),
                ),
            ),
        )

        assertProjectionRejected(model,
            "requires interface Sample.Foundation.IWidgetSink ABI binding SETWIDGET_SLOT parameter widget interface Sample.Foundation.IWidget to carry metadata IID before projection rendering",
        )
    }

    @Test
    fun generator_rejects_projected_interface_binding_with_wrong_generic_arity_before_projection_rendering() {
        val model = modelIn("Sample.Foundation",
            WinRTTypeDefinition("Sample.Foundation", "IBox", WinRTTypeKind.Interface,
                iid = Guid("11111111-2222-3333-4444-555555555596"),
                genericParameterCount = 1,
                genericParameters = listOf(WinRTGenericParameterDefinition("T", 0)),
            ),
            sampleInterface("IWidgetSink", "11111111-2222-3333-4444-555555555597").copy(
                methods = listOf(
                    WinRTMethodDefinition("setBox", "Unit",
                        parameters = listOf(WinRTParameterDefinition("box", "Sample.Foundation.IBox<String, Int>")),
                        methodRowId = 6,
                    ),
                ),
            ),
        )

        assertProjectionRejected(model,
            "Generator requires interface Sample.Foundation.IWidgetSink ABI binding SETBOX_SLOT parameter box interface Sample.Foundation.IBox to carry 1 generic argument(s) before projection rendering; found 2.",
        )
    }

    @Test
    fun generator_rejects_abi_member_unsupported_parameter_before_projection_rendering() {
        val model = modelIn("Sample.Foundation",
            sampleWidgetInterface().copy(
                methods = listOf(
                    WinRTMethodDefinition("setHandle", "Unit",
                        parameters = listOf(WinRTParameterDefinition("handle", "Sample.Foundation.NativeHandle")),
                        methodRowId = 6,
                    ),
                ),
            ),
        )

        assertProjectionRejected(model,
            "requires interface Sample.Foundation.IWidget ABI binding SETHANDLE_SLOT parameter handle to use supported ABI metadata before projection rendering; found Unsupported(Sample.Foundation.NativeHandle)",
        )
    }

    @Test
    fun generator_rejects_mapped_bindable_collection_with_generic_argument_before_projection_rendering() {
        val model = modelIn("Sample.Foundation",
            sampleWidgetInterface().copy(
                methods = listOf(
                    WinRTMethodDefinition("setItems", "Unit",
                        parameters = listOf(
                            WinRTParameterDefinition("items", "Microsoft.UI.Xaml.Interop.IBindableVector<String>"),
                        ),
                        methodRowId = 6,
                    ),
                ),
            ),
        )

        assertProjectionRejected(model,
            "Generator requires interface Sample.Foundation.IWidget ABI binding SETITEMS_SLOT parameter items collection Microsoft.UI.Xaml.Interop.IBindableVector to carry 0 type argument(s) before projection rendering; found 1.",
        )
    }

    @Test
    fun generator_rejects_abi_member_unsupported_return_before_projection_rendering() {
        val model = modelIn("Sample.Foundation",
            sampleWidgetInterface().copy(
                methods = listOf(WinRTMethodDefinition("getHandle", "Sample.Foundation.NativeHandle", methodRowId = 6)),
            ),
        )

        assertProjectionRejected(model,
            "requires interface Sample.Foundation.IWidget ABI binding GETHANDLE_SLOT return to use supported ABI metadata before projection rendering; found Unsupported(Sample.Foundation.NativeHandle)",
        )
    }

    @Test
    fun generator_rejects_abi_member_nested_unsupported_generic_argument_before_projection_rendering() {
        val model = modelIn("Sample.Foundation",
            sampleWidgetInterface().copy(
                methods = listOf(
                    WinRTMethodDefinition("setHandles", "Unit",
                        parameters = listOf(
                            WinRTParameterDefinition("handles", "Windows.Foundation.Collections.IVector<Sample.Foundation.NativeHandle>"),
                        ),
                        methodRowId = 6,
                    ),
                ),
            ),
        )

        assertProjectionRejected(model,
            "requires interface Sample.Foundation.IWidget ABI binding SETHANDLES_SLOT parameter handles to use supported ABI metadata before projection rendering; found Unsupported(Sample.Foundation.NativeHandle)",
        )
    }

    @Test
    fun generator_rejects_abi_member_array_unsupported_element_before_projection_rendering() {
        val model = modelIn("Sample.Foundation",
            sampleWidgetInterface().copy(
                methods = listOf(
                    WinRTMethodDefinition("setValues", "Unit",
                        parameters = listOf(
                            WinRTParameterDefinition("values", "Array<Sample.Foundation.NativeHandle>",
                                isInParameter = true,
                            ),
                        ),
                        methodRowId = 6,
                    ),
                ),
            ),
        )

        assertProjectionRejected(model,
            "requires interface Sample.Foundation.IWidget ABI binding SETVALUES_SLOT parameter values to use supported ABI metadata before projection rendering; found Unsupported(Sample.Foundation.NativeHandle)",
        )
    }

    @Test
    fun generator_rejects_abi_member_enum_parameter_without_underlying_type() {
        val model = modelIn("Sample.Foundation",
            WinRTTypeDefinition("Sample.Foundation", "WidgetKind", WinRTTypeKind.Enum,
                enumMembers = listOf(WinRTEnumMemberDefinition("small", 0u)),
            ),
            sampleWidgetInterface().copy(
                methods = listOf(
                    WinRTMethodDefinition("setKind", "Unit",
                        parameters = listOf(WinRTParameterDefinition("kind", "Sample.Foundation.WidgetKind")),
                        methodRowId = 6,
                    ),
                ),
            ),
        )

        assertProjectionRejected(model,
            "requires interface Sample.Foundation.IWidget ABI binding SETKIND_SLOT parameter kind enum Sample.Foundation.WidgetKind to carry underlying type metadata before projection rendering",
        )
    }

    @Test
    fun generator_rejects_abi_member_enum_return_without_underlying_type() {
        val model = modelIn("Sample.Foundation",
            WinRTTypeDefinition("Sample.Foundation", "WidgetKind", WinRTTypeKind.Enum,
                enumMembers = listOf(WinRTEnumMemberDefinition("small", 0u)),
            ),
            sampleWidgetInterface().copy(
                methods = listOf(WinRTMethodDefinition("getKind", "Sample.Foundation.WidgetKind", methodRowId = 6)),
            ),
        )

        assertProjectionRejected(model,
            "requires interface Sample.Foundation.IWidget ABI binding GETKIND_SLOT return enum Sample.Foundation.WidgetKind to carry underlying type metadata before projection rendering",
        )
    }

    @Test
    fun generator_rejects_abi_member_nested_enum_generic_argument_without_underlying_type() {
        val model = modelIn("Sample.Foundation",
            WinRTTypeDefinition("Sample.Foundation", "WidgetKind", WinRTTypeKind.Enum,
                enumMembers = listOf(WinRTEnumMemberDefinition("small", 0u)),
            ),
            sampleWidgetInterface().copy(
                methods = listOf(
                    WinRTMethodDefinition("setKinds", "Unit",
                        parameters = listOf(
                            WinRTParameterDefinition("kinds", "Windows.Foundation.Collections.IVector<Sample.Foundation.WidgetKind>"),
                        ),
                        methodRowId = 6,
                    ),
                ),
            ),
        )

        assertProjectionRejected(model,
            "requires interface Sample.Foundation.IWidget ABI binding SETKINDS_SLOT parameter kinds enum Sample.Foundation.WidgetKind to carry underlying type metadata before projection rendering",
        )
    }

    @Test
    fun generator_rejects_abi_member_struct_parameter_without_renderable_layout() {
        val model = modelIn("Sample.Foundation",
            WinRTTypeDefinition("Sample.Foundation", "WidgetPoint", WinRTTypeKind.Struct,
                fields = listOf(WinRTFieldDefinition("Handle", "Sample.Foundation.NativeHandle")),
            ),
            sampleWidgetInterface().copy(
                methods = listOf(
                    WinRTMethodDefinition("setPoint", "Unit",
                        parameters = listOf(WinRTParameterDefinition("point", "Sample.Foundation.WidgetPoint")),
                        methodRowId = 6,
                    ),
                ),
            ),
        )

        assertProjectionRejected(model,
            "requires interface Sample.Foundation.IWidget ABI binding SETPOINT_SLOT parameter point struct Sample.Foundation.WidgetPoint to carry renderable native struct layout metadata before projection rendering",
        )
    }

    @Test
    fun generator_rejects_abi_member_struct_return_without_renderable_layout() {
        val model = modelIn("Sample.Foundation",
            WinRTTypeDefinition("Sample.Foundation", "WidgetPoint", WinRTTypeKind.Struct,
                fields = listOf(WinRTFieldDefinition("Handle", "Sample.Foundation.NativeHandle")),
            ),
            sampleWidgetInterface().copy(
                methods = listOf(WinRTMethodDefinition("getPoint", "Sample.Foundation.WidgetPoint", methodRowId = 6)),
            ),
        )

        assertProjectionRejected(model,
            "requires interface Sample.Foundation.IWidget ABI binding GETPOINT_SLOT return struct Sample.Foundation.WidgetPoint to carry renderable native struct layout metadata before projection rendering",
        )
    }

    @Test
    fun generator_rejects_abi_member_nested_struct_generic_argument_without_renderable_layout() {
        val model = modelIn("Sample.Foundation",
            WinRTTypeDefinition("Sample.Foundation", "WidgetPoint", WinRTTypeKind.Struct,
                fields = listOf(WinRTFieldDefinition("Handle", "Sample.Foundation.NativeHandle")),
            ),
            sampleWidgetInterface().copy(
                methods = listOf(
                    WinRTMethodDefinition("setPoints", "Unit",
                        parameters = listOf(
                            WinRTParameterDefinition("points", "Windows.Foundation.Collections.IVector<Sample.Foundation.WidgetPoint>"),
                        ),
                        methodRowId = 6,
                    ),
                ),
            ),
        )

        assertProjectionRejected(model,
            "requires interface Sample.Foundation.IWidget ABI binding SETPOINTS_SLOT parameter points struct Sample.Foundation.WidgetPoint to carry renderable native struct layout metadata before projection rendering",
        )
    }

    @Test
    fun generator_rejects_instance_method_without_method_binding() {
        val model = modelIn("Sample.Foundation",
            sampleWidgetInterface(),
            WinRTTypeDefinition("Sample.Foundation", "Widget", WinRTTypeKind.RuntimeClass,
                defaultInterfaceName = "Sample.Foundation.IWidget",
                methods = listOf(WinRTMethodDefinition("Refresh", "Unit", methodRowId = 6)),
            ),
        )

        assertProjectionRejected(model,
            "requires runtime class Sample.Foundation.Widget method Refresh binding REFRESH_SLOT to be present before projection rendering",
        )
    }

    @Test
    fun generator_rejects_instance_method_without_binding_on_mapped_augmentation_runtime_class() {
        val model = modelOf(
            namespaceOf("Windows.Foundation",
                foundationInterface("IClosable", "30d5a829-7fa4-4026-83bb-d75bae4ea99e").copy(
                    methods = listOf(WinRTMethodDefinition(name = "Close", returnTypeName = "Unit", methodRowId = 6)),
                ),
            ),
            namespaceOf("Sample.Foundation",
                sampleInterface("IClosableOwner", "11111111-2222-3333-4444-555555555555").copy(
                    implementedInterfaces = listOf(
                        WinRTInterfaceImplementationDefinition("Windows.Foundation.IClosable"),
                    ),
                ),
                WinRTTypeDefinition("Sample.Foundation", "ClosableOwner", WinRTTypeKind.RuntimeClass,
                    defaultInterfaceName = "Sample.Foundation.IClosableOwner",
                    implementedInterfaces = listOf(
                        WinRTInterfaceImplementationDefinition("Sample.Foundation.IClosableOwner", isDefault = true),
                    ),
                    methods = listOf(WinRTMethodDefinition("Refresh", "Unit", methodRowId = 6)),
                ),
            ),
        )

        assertProjectionRejected(model,
            "requires runtime class Sample.Foundation.ClosableOwner method Refresh binding REFRESH_SLOT to be present before projection rendering",
        )
    }

    @Test
    fun generator_renders_instance_method_returning_key_value_pair_array() {
        val returnTypeName = "Array<Windows.Foundation.Collections.IKeyValuePair<String, String>>"
        val contract = WinRTTypeDefinition("Sample.Foundation", "IWidget", WinRTTypeKind.Interface,
            iid = Guid("11111111-2222-3333-4444-555555555555"),
            methods = listOf(
                WinRTMethodDefinition(name = "GetPair", returnTypeName = returnTypeName, methodRowId = 6),
            ),
        )
        val model = modelIn("Sample.Foundation",
            contract,
            WinRTTypeDefinition("Sample.Foundation", "Widget", WinRTTypeKind.RuntimeClass,
                defaultInterfaceName = "Sample.Foundation.IWidget",
                methods = contract.methods,
            ),
        )

        val filesByName = KotlinProjectionGenerator().generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
        val widgetContents = filesByName.getValue("Widget.kt").contents + filesByName.getValue("IWidget.kt").contents
        val generatedContents = filesByName.combinedContents()
        val keyValuePairAbiType = "Windows.Foundation.Collections.IKeyValuePair<String,String>"
        val arrayAbiType = "Array<$keyValuePairAbiType>"
        val normalizedGeneratedContents = generatedContents.normalizedSource()

        assertTrue(widgetContents, widgetContents.contains("Array<Map.Entry<String, String>>"))
        assertEquals(2, generatedContents.projectionCallSiteCount())
        assertTrue(
            generatedContents,
            normalizedGeneratedContents.contains("returnAbiType = \"$arrayAbiType\""),
        )
        generatedContents.assertContainsAll(
            "name = \"$arrayAbiType\"", "name = \"$keyValuePairAbiType\"",
            "kind = WinRTProjectionAbiTypeKind.ARRAY",
            "kind = WinRTProjectionAbiTypeKind.COM_REFERENCE",
            "type = \"$arrayAbiType\"", "type = \"$keyValuePairAbiType\"",
            "role = WinRTProjectionAbiCodecRole.FROM_ABI",
            "role = WinRTProjectionAbiCodecRole.DISPOSE_ABI",
            "coTaskMemFreeRaw(__arrayData)",
        )
        generatedContents.assertExcludesAll("Marshaler.referenceValueAdapter(", "winRTKeyValuePairAdapter(")
    }

    @Test
    fun generator_decodes_direct_projected_interface_array_through_owned_reference() {
        val returnTypeName = "Array<Sample.Foundation.IResult>"
        val contract = WinRTTypeDefinition("Sample.Foundation", "IWidget", WinRTTypeKind.Interface,
            iid = Guid("11111111-2222-3333-4444-555555555555"),
            methods = listOf(
                WinRTMethodDefinition(name = "GetResults", returnTypeName = returnTypeName, methodRowId = 6),
            ),
        )
        val model = modelIn("Sample.Foundation",
            sampleInterface("IResult", "aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee"),
            contract,
            WinRTTypeDefinition("Sample.Foundation", "Widget", WinRTTypeKind.RuntimeClass,
                defaultInterfaceName = "Sample.Foundation.IWidget",
                methods = contract.methods,
            ),
        )

        val generatedContents = KotlinProjectionGenerator().generate(model)
            .associateBy { it.relativePath }
            .combinedContents()
            .normalizedSource()

        assertTrue(generatedContents, generatedContents.contains("PlatformAbi.isNull(__abi)) null else"))
        assertTrue(generatedContents, generatedContents.contains(
            "IResult.Metadata.wrap(IUnknownReference(__abi.asRawComPtr(), IResult.Metadata.IID))",
        ))
        val transfer = generatedContents.indexOf("__transferredCount = __index + 1")
        assertTrue(generatedContents, transfer >= 0 && transfer < generatedContents.indexOf("IResult.Metadata.wrap("))
        assertFalse(
            generatedContents,
            generatedContents.contains("kind = WinRTProjectionAbiTypeKind.COM_REFERENCE"),
        )
    }

    @Test
    fun generator_rejects_instance_property_setter_without_setter_binding() {
        val model = modelIn("Sample.Foundation",
            sampleWidgetInterface().copy(
                properties = listOf(
                    WinRTPropertyDefinition("Count", "Int",
                        getterMethodName = "get_Count",
                        getterMethodRowId = 6,
                    ),
                ),
            ),
            WinRTTypeDefinition("Sample.Foundation", "Widget", WinRTTypeKind.RuntimeClass,
                defaultInterfaceName = "Sample.Foundation.IWidget",
                properties = listOf(
                    WinRTPropertyDefinition("Count", "Int",
                        getterMethodName = "get_Count",
                        setterMethodName = "put_Count",
                        getterMethodRowId = 6,
                        setterMethodRowId = 7,
                    ),
                ),
            ),
        )

        assertProjectionRejected(model,
            "requires runtime class Sample.Foundation.Widget property Count setter binding COUNT_SETTER_SLOT to be present before projection rendering",
        )
    }

    @Test
    fun generator_rejects_instance_property_getter_without_getter_binding() {
        val model = modelIn("Sample.Foundation",
            sampleWidgetInterface(),
            WinRTTypeDefinition("Sample.Foundation", "Widget", WinRTTypeKind.RuntimeClass,
                defaultInterfaceName = "Sample.Foundation.IWidget",
                properties = listOf(
                    WinRTPropertyDefinition("Count", "Int",
                        getterMethodName = "get_Count",
                        getterMethodRowId = 6,
                    ),
                ),
            ),
        )

        assertProjectionRejected(model,
            "requires runtime class Sample.Foundation.Widget property Count getter binding COUNT_GETTER_SLOT to be present before projection rendering",
        )
    }

    @Test
    fun generator_rejects_static_property_setter_without_static_setter_binding() {
        val model = modelIn("Sample.Foundation",
            sampleWidgetInterface(),
            sampleInterface("IWidgetStatics", "22222222-3333-4444-5555-666666666666").copy(
                properties = listOf(
                    WinRTPropertyDefinition("Count", "Int",
                        getterMethodName = "get_Count",
                        getterMethodRowId = 6,
                    ),
                ),
            ),
            WinRTTypeDefinition("Sample.Foundation", "Widget", WinRTTypeKind.RuntimeClass,
                defaultInterfaceName = "Sample.Foundation.IWidget",
                activation = WinRTActivationShape(staticInterfaceNames = listOf("Sample.Foundation.IWidgetStatics")),
                properties = listOf(
                    WinRTPropertyDefinition("Count", "Int",
                        isStatic = true,
                        getterMethodName = "get_Count",
                        setterMethodName = "put_Count",
                        getterMethodRowId = 6,
                        setterMethodRowId = 7,
                    ),
                ),
            ),
        )

        assertProjectionRejected(model,
            "requires runtime class Sample.Foundation.Widget static property Count setter binding STATIC_COUNT_SETTER_SLOT to be present before projection rendering",
        )
    }

    @Test
    fun generator_rejects_static_property_getter_without_static_getter_binding() {
        val model = modelIn("Sample.Foundation",
            sampleWidgetInterface(),
            sampleInterface("IWidgetStatics", "22222222-3333-4444-5555-666666666666"),
            WinRTTypeDefinition("Sample.Foundation", "Widget", WinRTTypeKind.RuntimeClass,
                defaultInterfaceName = "Sample.Foundation.IWidget",
                activation = WinRTActivationShape(staticInterfaceNames = listOf("Sample.Foundation.IWidgetStatics")),
                properties = listOf(
                    WinRTPropertyDefinition("Count", "Int",
                        isStatic = true,
                        getterMethodName = "get_Count",
                        getterMethodRowId = 6,
                    ),
                ),
            ),
        )

        assertProjectionRejected(model,
            "requires runtime class Sample.Foundation.Widget static property Count getter binding STATIC_COUNT_GETTER_SLOT to be present before projection rendering",
        )
    }

    @Test
    fun generator_rejects_static_property_setter_only_without_static_setter_binding() {
        val model = modelIn("Sample.Foundation",
            sampleWidgetInterface(),
            sampleInterface("IWidgetStatics", "22222222-3333-4444-5555-666666666666"),
            WinRTTypeDefinition("Sample.Foundation", "Widget", WinRTTypeKind.RuntimeClass,
                defaultInterfaceName = "Sample.Foundation.IWidget",
                activation = WinRTActivationShape(staticInterfaceNames = listOf("Sample.Foundation.IWidgetStatics")),
                properties = listOf(
                    WinRTPropertyDefinition("Count", "Int",
                        isStatic = true,
                        setterMethodName = "put_Count",
                        setterMethodRowId = 7,
                    ),
                ),
            ),
        )

        assertProjectionRejected(model,
            "requires runtime class Sample.Foundation.Widget static property Count setter binding STATIC_COUNT_SETTER_SLOT to be present before projection rendering",
        )
    }

    @Test
    fun generator_rejects_static_method_without_static_method_binding() {
        val model = modelIn("Sample.Foundation",
            sampleWidgetInterface(),
            sampleInterface("IWidgetStatics", "22222222-3333-4444-5555-666666666666"),
            WinRTTypeDefinition("Sample.Foundation", "Widget", WinRTTypeKind.RuntimeClass,
                defaultInterfaceName = "Sample.Foundation.IWidget",
                activation = WinRTActivationShape(staticInterfaceNames = listOf("Sample.Foundation.IWidgetStatics")),
                methods = listOf(
                    WinRTMethodDefinition("GetCount", "Int",
                        isStatic = true,
                        methodRowId = 6,
                    ),
                ),
            ),
        )

        assertProjectionRejected(model,
            "requires runtime class Sample.Foundation.Widget static method GetCount binding STATIC_GETCOUNT_SLOT to be present before projection rendering",
        )
    }

    @Test
    fun generator_renders_static_method_returning_key_value_pair_array() {
        val returnTypeName = "Array<Windows.Foundation.Collections.IKeyValuePair<String, String>>"
        val model = modelIn("Sample.Foundation",
            sampleWidgetInterface(),
            sampleInterface("IWidgetStatics", "22222222-3333-4444-5555-666666666666").copy(
                methods = listOf(
                    WinRTMethodDefinition(name = "GetPair", returnTypeName = returnTypeName, methodRowId = 6),
                ),
            ),
            WinRTTypeDefinition("Sample.Foundation", "Widget", WinRTTypeKind.RuntimeClass,
                defaultInterfaceName = "Sample.Foundation.IWidget",
                activation = WinRTActivationShape(staticInterfaceNames = listOf("Sample.Foundation.IWidgetStatics")),
                methods = listOf(
                    WinRTMethodDefinition(
                        name = "GetPair",
                        returnTypeName = returnTypeName,
                        isStatic = true,
                        methodRowId = 6,
                    ),
                ),
            ),
        )

        val filesByName = KotlinProjectionGenerator().generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
        val contents = filesByName.values.joinToString("\n") { it.contents }

        assertTrue(contents, contents.contains("Pair"))
    }

    @Test
    fun generator_renders_static_property_getter_returning_key_value_pair_array() {
        val propertyTypeName = "Array<Windows.Foundation.Collections.IKeyValuePair<String, String>>"
        val model = modelIn("Sample.Foundation",
            sampleWidgetInterface(),
            sampleInterface("IWidgetStatics", "22222222-3333-4444-5555-666666666666").copy(
                methods = listOf(
                    WinRTMethodDefinition("put_Pair", "Unit",
                        parameters = listOf(WinRTParameterDefinition("value", propertyTypeName)),
                        isSpecialName = true,
                        methodRowId = 7,
                    ),
                ),
                properties = listOf(
                    WinRTPropertyDefinition(
                        name = "Pair",
                        typeName = propertyTypeName,
                        getterMethodName = "get_Pair",
                        getterMethodRowId = 6,
                    ),
                ),
            ),
            WinRTTypeDefinition("Sample.Foundation", "Widget", WinRTTypeKind.RuntimeClass,
                defaultInterfaceName = "Sample.Foundation.IWidget",
                activation = WinRTActivationShape(staticInterfaceNames = listOf("Sample.Foundation.IWidgetStatics")),
                properties = listOf(
                    WinRTPropertyDefinition(
                        name = "Pair",
                        typeName = propertyTypeName,
                        isStatic = true,
                        getterMethodName = "get_Pair",
                        getterMethodRowId = 6,
                    ),
                ),
            ),
        )

        val filesByName = KotlinProjectionGenerator().generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
        val contents = filesByName.values.joinToString("\n") { it.contents }
        val keyValuePairAbiType = "Windows.Foundation.Collections.IKeyValuePair<String,String>"
        val arrayAbiType = "Array<$keyValuePairAbiType>"
        val normalizedContents = contents.normalizedSource()

        assertTrue(contents, contents.contains("Array<Map.Entry<String, String>>"))
        assertTrue(contents, normalizedContents.contains("returnAbiType = \"$arrayAbiType\""))
        contents.assertContainsAll(
            "name = \"$arrayAbiType\"", "name = \"$keyValuePairAbiType\"",
            "kind = WinRTProjectionAbiTypeKind.ARRAY",
            "kind = WinRTProjectionAbiTypeKind.COM_REFERENCE",
            "type = \"$arrayAbiType\"", "type = \"$keyValuePairAbiType\"",
            "role = WinRTProjectionAbiCodecRole.FROM_ABI",
            "role = WinRTProjectionAbiCodecRole.DISPOSE_ABI",
            "coTaskMemFreeRaw(__arrayData)",
        )
        contents.assertExcludesAll("Marshaler.referenceValueAdapter(", "winRTKeyValuePairAdapter(")
    }

    @Test
    fun generator_renders_static_property_setter_accepting_key_value_pair_array() {
        val propertyTypeName = "Array<Windows.Foundation.Collections.IKeyValuePair<String, String>>"
        val model = modelIn("Sample.Foundation",
            sampleWidgetInterface(),
            sampleInterface("IWidgetStatics", "22222222-3333-4444-5555-666666666666").copy(
                methods = listOf(
                    WinRTMethodDefinition(
                        name = "get_Pair",
                        returnTypeName = propertyTypeName,
                        isSpecialName = true,
                        methodRowId = 6,
                    ),
                    WinRTMethodDefinition("put_Pair", "Unit",
                        parameters = listOf(WinRTParameterDefinition("value", propertyTypeName)),
                        isSpecialName = true,
                        methodRowId = 7,
                    ),
                ),
                properties = listOf(
                    WinRTPropertyDefinition(
                        name = "Pair",
                        typeName = propertyTypeName,
                        getterMethodName = "get_Pair",
                        getterMethodRowId = 6,
                        setterMethodName = "put_Pair",
                        setterMethodRowId = 7,
                    ),
                ),
            ),
            WinRTTypeDefinition("Sample.Foundation", "Widget", WinRTTypeKind.RuntimeClass,
                defaultInterfaceName = "Sample.Foundation.IWidget",
                activation = WinRTActivationShape(staticInterfaceNames = listOf("Sample.Foundation.IWidgetStatics")),
                properties = listOf(
                    WinRTPropertyDefinition(
                        name = "Pair",
                        typeName = propertyTypeName,
                        isStatic = true,
                        getterMethodName = "get_Pair",
                        getterMethodRowId = 6,
                        setterMethodName = "put_Pair",
                        setterMethodRowId = 7,
                    ),
                ),
            ),
        )

        val filesByName = KotlinProjectionGenerator().generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
        val contents = filesByName.values.joinToString("\n") { it.contents }

        contents.assertContainsAll(
            "Marshaler.referenceValueAdapter(", "winRTKeyValuePairAdapter(",
            "WinRTReferenceValueAdapters.string",
        )
    }

    @Test
    fun generator_rejects_composable_runtime_surface_without_default_interface_iid() {
        val model = modelIn("Sample.Foundation",
            WinRTTypeDefinition("Sample.Foundation", "IWidget", WinRTTypeKind.Interface),
            sampleInterface("IWidgetFactory", "11111111-2222-3333-4444-555555555563").copy(
                methods = listOf(
                    WinRTMethodDefinition("CreateInstance", "Sample.Foundation.Widget",
                        parameters = listOf(
                            WinRTParameterDefinition("baseInterface", "Object"),
                            WinRTParameterDefinition("innerInterface", "Object"),
                        ),
                    ),
                ),
            ),
            WinRTTypeDefinition("Sample.Foundation", "Widget", WinRTTypeKind.RuntimeClass,
                defaultInterfaceName = "Sample.Foundation.IWidget",
                activation = WinRTActivationShape(
                    isActivatable = true,
                    factories = listOf(composableFactory("Sample.Foundation.IWidgetFactory")),
                ),
            ),
        )

        val error = runCatching { KotlinProjectionGenerator().generate(model) }.exceptionOrNull()

        assertNotNull(error)
        assertTrue(error is IllegalArgumentException)
        val message = error!!.message.orEmpty()
        assertTrue(
            message,
            message.contains("requires runtime class Sample.Foundation.Widget default interface Sample.Foundation.IWidget to carry metadata IID") ||
                message.contains("return runtime class Sample.Foundation.Widget to carry default-interface metadata IID"),
        )
    }

    @Test
    fun generator_rejects_composable_factory_create_interface_unsupported_user_parameter_before_projection_rendering() {
        val model = modelIn("Sample.Foundation",
            sampleWidgetInterface(),
            WinRTTypeDefinition("Sample.Foundation", "Widget", WinRTTypeKind.RuntimeClass,
                defaultInterfaceName = "Sample.Foundation.IWidget",
                activation = WinRTActivationShape(
                    isActivatable = true,
                    factories = listOf(composableFactory("Sample.Foundation.IWidgetFactory")),
                ),
            ),
            sampleInterface("IWidgetFactory", "11111111-2222-3333-4444-555555555563").copy(
                methods = listOf(
                    WinRTMethodDefinition("CreateInstance", "Sample.Foundation.Widget",
                        parameters = listOf(
                            WinRTParameterDefinition("handle", "Sample.Foundation.NativeHandle"),
                            WinRTParameterDefinition("baseInterface", "Object"),
                            WinRTParameterDefinition("innerInterface", "Object"),
                        ),
                    ),
                ),
            ),
        )

        assertProjectionRejected(model,
            "requires interface Sample.Foundation.IWidgetFactory ABI binding CREATEINSTANCE_SLOT parameter handle to use supported ABI metadata before projection rendering; found Unsupported(Sample.Foundation.NativeHandle)",
        )
    }

    @Test
    fun support_renderer_rejects_server_factory_unsupported_binding_before_emitting_notimpl_handler() {
        val model = modelIn("Sample.Foundation",
            sampleWidgetInterface(),
            sampleInterface("IWidgetStatics", "11111111-2222-3333-4444-555555555563").copy(
                methods = listOf(
                    WinRTMethodDefinition("CreateFromHandle", "Sample.Foundation.Widget",
                        parameters = listOf(WinRTParameterDefinition("handle", "Sample.Foundation.NativeHandle")),
                        methodRowId = 6,
                    ),
                ),
            ),
            WinRTTypeDefinition("Sample.Foundation", "Widget", WinRTTypeKind.RuntimeClass,
                defaultInterfaceName = "Sample.Foundation.IWidget",
                activation = WinRTActivationShape(staticInterfaceNames = listOf("Sample.Foundation.IWidgetStatics")),
                methods = listOf(
                    WinRTMethodDefinition("CreateFromHandle", "Sample.Foundation.Widget",
                        parameters = listOf(WinRTParameterDefinition("handle", "Sample.Foundation.NativeHandle")),
                        isStatic = true,
                        methodRowId = 6,
                    ),
                ),
            ),
        )

        val normalizedModel = model.normalized()
        val plans = KotlinProjectionPlanner().plan(normalizedModel)
        val error = runCatching {
            KotlinProjectionSupportRenderer().render(
                model = normalizedModel,
                plans = plans,
                context = WinRTMetadataProjectionContext(sources = emptyList(), component = true),
            )
        }.exceptionOrNull()
        val message = error?.message.orEmpty()

        assertNotNull(error)
        assertTrue(error is IllegalArgumentException)
        assertTrue(
            message,
            message.contains(
                "Support renderer requires authored factory binding Sample.Foundation.IWidgetStatics.CREATEFROMHANDLE_SLOT to use supported authored ABI metadata before rendering server activation factory definitions; unsupported parameter handle Unsupported(Sample.Foundation.NativeHandle) uses unsupported authored ABI shape.",
            ),
        )
    }

    @Test
    fun generator_rejects_composable_factory_create_without_trailing_object_parameters_before_projection_rendering() {
        val model = modelIn("Sample.Foundation",
            sampleWidgetInterface(),
            WinRTTypeDefinition("Sample.Foundation", "Widget", WinRTTypeKind.RuntimeClass,
                defaultInterfaceName = "Sample.Foundation.IWidget",
                activation = WinRTActivationShape(
                    isActivatable = true,
                    factories = listOf(composableFactory("Sample.Foundation.IWidgetFactory")),
                ),
            ),
            sampleInterface("IWidgetFactory", "11111111-2222-3333-4444-555555555563").copy(
                methods = listOf(
                    WinRTMethodDefinition("CreateInstance", "Sample.Foundation.Widget",
                        parameters = listOf(
                            WinRTParameterDefinition("baseInterface", "Object"),
                            WinRTParameterDefinition("innerInterface", "Int"),
                        ),
                    ),
                ),
            ),
        )

        assertProjectionRejected(model,
            "Generator requires runtime class Sample.Foundation.Widget composable factory interface Sample.Foundation.IWidgetFactory method CreateInstance to end with baseInterface and innerInterface object parameters before projection rendering.",
        )
    }

    @Test
    fun generator_supports_authored_ccw_async_action_return_before_support_rendering() {
        val model = modelIn("Sample.Foundation",
            sampleWidgetInterface().copy(
                methods = listOf(
                    WinRTMethodDefinition("RefreshAsync", "Windows.Foundation.IAsyncAction",
                        methodRowId = 6,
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
            "ComWrappersSupport.detachCCWForObject(__result",
            "WinRTAsyncInterfaceIds.IAsyncAction",
            "PlatformAbi.writePointer(rawArgs[0] as RawAddress",
        )
        ccwFactories.assertExcludesAll(
            "unsupported return IAsyncAction()", "unsupportedAuthoringAbi",
            "ComVtableInvoker.invokeGenericArgs",
        )
    }

    @Test
    fun generator_rejects_authored_ccw_method_without_slot_metadata_before_support_rendering() {
        val model = widgetWithoutRefreshSlotModel()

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
                "Generator requires authored runtime class Sample.Foundation.Widget CCW binding Sample.Foundation.IWidget.REFRESH_SLOT to carry ABI slot metadata before support rendering.",
            ),
        )
    }

    @Test
    fun generator_emits_authored_blittable_receive_array_return_with_cotaskmem_ownership() {
        val model = authoredReceiveArrayCcwModel(
            WinRTMethodDefinition("ReceiveValues", "Unit",
                parameters = listOf(
                    WinRTParameterDefinition("values", "Array<Int>",
                        typeIsByRef = true,
                        isOutParameter = true,
                    ),
                ),
                methodRowId = 6,
            ),
        )

        val ccwFactories = KotlinProjectionGenerator(
            emitSupportFiles = true,
            projectionContext = WinRTMetadataProjectionContext(sources = emptyList(), component = true),
        )
            .generate(model)
            .single { file -> file.relativePath.endsWith("WinRTAuthoringCcwFactories.kt") }
            .contents

        ccwFactories.assertContainsAll(
            "WinRTPlatformApi.coTaskMemAllocRaw",
            "if (__result.isEmpty()) PlatformAbi.nullPointer",
            "if (__result.isNotEmpty())", "check(!PlatformAbi.isNull(__returnArrayData))",
            "PlatformAbi.writeInt32(PlatformAbi.slice(__returnArrayData",
            "PlatformAbi.writePointer(rawArgs[1] as RawAddress, __returnArrayData)",
        )
        ccwFactories.assertExcludesAll("PlatformAbi.allocateBytesOwned")
    }

    @Test
    fun generator_rejects_authored_ccw_receive_array_not_projected_as_return_before_support_rendering() {
        val model = authoredReceiveArrayCcwModel(
            WinRTMethodDefinition("ReceiveNamesThenSuffix", "Unit",
                parameters = listOf(
                    WinRTParameterDefinition("names", "Array<String>", typeIsByRef = true, isOutParameter = true),
                    WinRTParameterDefinition("suffix", "String"),
                ),
                methodRowId = 6,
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
                "Generator requires authored runtime class Sample.Foundation.Widget CCW binding Sample.Foundation.IWidget.RECEIVENAMESTHENSUFFIX_SLOT to use supported authored ABI metadata before support rendering; unsupported parameter names receive-array ABI shape Array(String).",
            ),
        )
    }

    @Test
    fun generator_rejects_authored_ccw_multiple_receive_arrays_before_support_rendering() {
        val model = authoredReceiveArrayCcwModel(
            WinRTMethodDefinition("ReceiveTwoNameArrays", "Unit",
                parameters = listOf(
                    WinRTParameterDefinition("names", "Array<String>", typeIsByRef = true, isOutParameter = true),
                    WinRTParameterDefinition("aliases", "Array<String>",
                        typeIsByRef = true,
                        isOutParameter = true,
                    ),
                ),
                methodRowId = 6,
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
                "Generator requires authored runtime class Sample.Foundation.Widget CCW binding Sample.Foundation.IWidget.RECEIVETWONAMEARRAYS_SLOT to use supported authored ABI metadata before support rendering; unsupported parameter names receive-array ABI shape Array(String).",
            ),
        )
    }

    @Test
    fun generator_rejects_authored_ccw_interface_without_projection_plan_before_support_rendering() {
        val model = widgetWithVectorModel()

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
                "Generator requires authored runtime class Sample.Foundation.Widget CCW interface Windows.Foundation.Collections.IVector to have a projection plan before support rendering.",
            ),
        )
    }

    @Test
    fun generator_rejects_authored_ccw_property_without_slot_metadata_before_support_rendering() {
        val model = modelIn("Sample.Foundation",
            sampleWidgetInterface().copy(
                properties = listOf(WinRTPropertyDefinition("Title", "String", getterMethodName = "get_Title")),
            ),
            sampleWidget(),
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
                "Generator requires authored runtime class Sample.Foundation.Widget CCW binding Sample.Foundation.IWidget.TITLE_GETTER_SLOT to carry ABI slot metadata before support rendering.",
            ),
        )
    }

    @Test
    fun generator_rejects_authored_ccw_event_without_slot_metadata_before_support_rendering() {
        val model = modelIn("Sample.Foundation",
            WinRTTypeDefinition("Sample.Foundation", "WidgetHandler", WinRTTypeKind.Delegate,
                iid = Guid("11111111-2222-3333-4444-555555555556"),
                methods = listOf(WinRTMethodDefinition(name = "Invoke", returnTypeName = "Unit")),
            ),
            sampleWidgetInterface().copy(
                events = listOf(
                    WinRTEventDefinition(
                        name = "Changed",
                        delegateTypeName = "Sample.Foundation.WidgetHandler",
                        addMethodName = "add_Changed",
                        removeMethodName = "remove_Changed",
                    ),
                ),
            ),
            sampleWidget(),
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
                "Generator requires authored runtime class Sample.Foundation.Widget CCW binding Sample.Foundation.IWidget.CHANGED_ADD_SLOT to carry ABI slot metadata before support rendering.",
            ),
        )
    }

    private fun authoredReceiveArrayCcwModel(method: WinRTMethodDefinition): WinRTMetadataModel =
        modelIn("Sample.Foundation",
            sampleWidgetInterface().copy(
                methods = listOf(method),
            ),
            sampleWidget(),
        )
}
