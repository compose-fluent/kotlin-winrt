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
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition("Sample.Foundation.IWidgetRequired"),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IWidgetRequired",
                            kind = WinRTTypeKind.Interface,
                        ),
                        sampleWidget(),
                    ),
                ),
            ),
        )

        val error = runCatching { KotlinProjectionGenerator().generate(model) }.exceptionOrNull()
        val message = error?.message.orEmpty()

        assertNotNull(error)
        assertTrue(error is IllegalArgumentException)
        assertTrue(
            message,
            message
                .contains("requires interface Sample.Foundation.IWidget required interface Sample.Foundation.IWidgetRequired to carry metadata IID before projection rendering"),
        )
    }

    @Test
    fun generator_rejects_event_surface_without_delegate_definition() {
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
                            events = listOf(
                                WinRTEventDefinition(
                                    name = "Updated",
                                    delegateTypeName = "Sample.Foundation.WidgetUpdatedHandler",
                                    addMethodName = "add_Updated",
                                    removeMethodName = "remove_Updated",
                                    addMethodRowId = 6,
                                    removeMethodRowId = 7,
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val error = runCatching { KotlinProjectionGenerator().generate(model) }.exceptionOrNull()
        val message = error?.message.orEmpty()

        assertNotNull(error)
        assertTrue(error is IllegalArgumentException)
        assertTrue(
            message,
            message
                .contains("requires interface Sample.Foundation.IWidget event Updated delegate Sample.Foundation.WidgetUpdatedHandler to be present in the metadata model"),
        )
    }

    @Test
    fun generator_uses_the_event_state_for_zero_argument_delegate_callbacks() {
        val handler = WinRTTypeDefinition(
            "Sample.Foundation", "SignalHandler", WinRTTypeKind.Delegate,
            iid = Guid("11111111-2222-3333-4444-555555555555"),
            methods = listOf(WinRTMethodDefinition("Invoke", "Unit")),
        )
        val source = WinRTTypeDefinition(
            "Sample.Foundation", "ISignal", WinRTTypeKind.Interface,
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

        assertTrue(helpers, helpers.contains("object : EventSourceState<SignalHandler>("))
        assertTrue(helpers, helpers.contains("override fun createEventInvoke(): SignalHandler = this"))
        assertTrue(helpers, helpers.contains("override fun invoke() { forEachHandler { handler -> handler.invoke() }"))
    }

    @Test
    fun generator_accepts_mapped_typed_event_handler_without_delegate_definition() {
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
                            events = listOf(
                                WinRTEventDefinition(
                                    name = "Updated",
                                    delegateTypeName = "Windows.Foundation.TypedEventHandler<Sample.Foundation.Widget,System.Object>",
                                    addMethodName = "add_Updated",
                                    removeMethodName = "remove_Updated",
                                    addMethodRowId = 6,
                                    removeMethodRowId = 7,
                                ),
                            ),
                        ),
                        sampleWidget(),
                    ),
                ),
            ),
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
                            events = listOf(
                                WinRTEventDefinition(
                                    name = "Updated",
                                    delegateTypeName = "Sample.Foundation.WidgetUpdatedHandler",
                                    addMethodName = "add_Updated",
                                    removeMethodName = "remove_Updated",
                                    addMethodRowId = 6,
                                    removeMethodRowId = 7,
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "WidgetUpdatedHandler",
                            kind = WinRTTypeKind.Delegate,
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "Invoke",
                                    returnTypeName = "Unit",
                                    parameters = listOf(
                                        WinRTParameterDefinition("sender", "Object"),
                                        WinRTParameterDefinition("args", "Object"),
                                    ),
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val error = runCatching { KotlinProjectionGenerator().generate(model) }.exceptionOrNull()
        val message = error?.message.orEmpty()

        assertNotNull(error)
        assertTrue(error is IllegalArgumentException)
        assertTrue(
            message,
            message
                .contains("requires interface Sample.Foundation.IWidget event Updated delegate Sample.Foundation.WidgetUpdatedHandler to carry metadata IID before projection rendering"),
        )
    }

    @Test
    fun generator_rejects_mapped_event_handler_without_event_args_type_before_projection_rendering() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IWidget",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555565"),
                            events = listOf(
                                WinRTEventDefinition(
                                    name = "Updated",
                                    delegateTypeName = "Windows.Foundation.EventHandler",
                                    addMethodName = "add_Updated",
                                    removeMethodName = "remove_Updated",
                                    addMethodRowId = 6,
                                    removeMethodRowId = 7,
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val error = runCatching { KotlinProjectionGenerator().generate(model) }.exceptionOrNull()
        val message = error?.message.orEmpty()

        assertNotNull(error)
        assertTrue(error is IllegalArgumentException)
        assertTrue(
            message,
            message.contains(
                "Generator requires interface Sample.Foundation.IWidget event Updated mapped delegate Windows.Foundation.EventHandler to carry 1 generic argument(s) before projection rendering; found 0.",
            ),
        )
    }

    @Test
    fun generator_rejects_mapped_property_changed_event_handler_with_generic_argument_before_projection_rendering() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IWidget",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555566"),
                            events = listOf(
                                WinRTEventDefinition(
                                    name = "PropertyChanged",
                                    delegateTypeName = "Microsoft.UI.Xaml.Data.PropertyChangedEventHandler<String>",
                                    addMethodName = "add_PropertyChanged",
                                    removeMethodName = "remove_PropertyChanged",
                                    addMethodRowId = 6,
                                    removeMethodRowId = 7,
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val error = runCatching { KotlinProjectionGenerator().generate(model) }.exceptionOrNull()
        val message = error?.message.orEmpty()

        assertNotNull(error)
        assertTrue(error is IllegalArgumentException)
        assertTrue(
            message,
            message.contains(
                "Generator requires interface Sample.Foundation.IWidget event PropertyChanged mapped delegate Microsoft.UI.Xaml.Data.PropertyChangedEventHandler<String> to carry 0 generic argument(s) before projection rendering; found 1.",
            ),
        )
    }

    @Test
    fun generator_rejects_runtime_event_without_accessor_binding() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "WidgetUpdatedHandler",
                            kind = WinRTTypeKind.Delegate,
                            iid = Guid("22222222-3333-4444-5555-666666666666"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "Invoke",
                                    returnTypeName = "Unit",
                                    parameters = listOf(
                                        WinRTParameterDefinition("sender", "Object"),
                                        WinRTParameterDefinition("args", "Object"),
                                    ),
                                ),
                            ),
                        ),
                        sampleWidgetInterface(),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "Widget",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Sample.Foundation.IWidget",
                            events = listOf(
                                WinRTEventDefinition(
                                    name = "Updated",
                                    delegateTypeName = "Sample.Foundation.WidgetUpdatedHandler",
                                    addMethodName = "add_Updated",
                                    removeMethodName = "remove_Updated",
                                    addMethodRowId = 6,
                                    removeMethodRowId = 7,
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val error = runCatching { KotlinProjectionGenerator().generate(model) }.exceptionOrNull()
        val message = error?.message.orEmpty()

        assertNotNull(error)
        assertTrue(error is IllegalArgumentException)
        assertTrue(
            message,
            message
                .contains("requires runtime class Sample.Foundation.Widget event Updated add binding UPDATED_ADD_SLOT to be present before projection rendering"),
        )
    }

    @Test
    fun generator_binds_runtime_event_declared_on_instantiated_generic_interface() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Windows.Foundation.Collections",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Windows.Foundation.Collections",
                            name = "IMap",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555556"),
                            genericParameterCount = 2,
                            methods = listOf(
                                WinRTMethodDefinition("Lookup", "T1", parameters = listOf(WinRTParameterDefinition("key", "T0"))),
                                WinRTMethodDefinition("HasKey", "Boolean", parameters = listOf(WinRTParameterDefinition("key", "T0"))),
                                WinRTMethodDefinition("Insert", "Boolean", parameters = listOf(WinRTParameterDefinition("key", "T0"), WinRTParameterDefinition("value", "T1"))),
                                WinRTMethodDefinition("Remove", "Unit", parameters = listOf(WinRTParameterDefinition("key", "T0"))),
                                WinRTMethodDefinition("Clear", "Unit"),
                            ),
                            properties = listOf(
                                WinRTPropertyDefinition("Size", "UInt", getterMethodName = "get_Size"),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Windows.Foundation.Collections",
                            name = "IObservableMap",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555557"),
                            genericParameterCount = 2,
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition(
                                    interfaceName = "Windows.Foundation.Collections.IMap<T0, T1>",
                                ),
                            ),
                            events = listOf(
                                WinRTEventDefinition(
                                    name = "MapChanged",
                                    delegateTypeName = "Windows.Foundation.Collections.MapChangedEventHandler<T0,T1>",
                                    addMethodName = "add_MapChanged",
                                    removeMethodName = "remove_MapChanged",
                                    addMethodRowId = 10,
                                    removeMethodRowId = 11,
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Windows.Foundation.Collections",
                            name = "IPropertySet",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-55555555555a"),
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition(
                                    interfaceName = "Windows.Foundation.Collections.IObservableMap<String, System.Object>",
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Windows.Foundation.Collections",
                            name = "IValueSet",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-55555555555b"),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Windows.Foundation.Collections",
                            name = "ValueSet",
                            kind = WinRTTypeKind.RuntimeClass,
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
                                WinRTEventDefinition(
                                    name = "MapChanged",
                                    delegateTypeName = "Windows.Foundation.Collections.MapChangedEventHandler<T0,T1>",
                                    addMethodName = "add_MapChanged",
                                    removeMethodName = "remove_MapChanged",
                                    addMethodRowId = 20,
                                    removeMethodRowId = 21,
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Windows.Foundation.Collections",
                            name = "IMapChangedEventArgs",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555558"),
                            genericParameterCount = 1,
                        ),
                        WinRTTypeDefinition(
                            namespace = "Windows.Foundation.Collections",
                            name = "MapChangedEventHandler",
                            kind = WinRTTypeKind.Delegate,
                            iid = Guid("11111111-2222-3333-4444-555555555559"),
                            genericParameterCount = 2,
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "Invoke",
                                    returnTypeName = "Unit",
                                    parameters = listOf(
                                        WinRTParameterDefinition(
                                            "sender",
                                            "Windows.Foundation.Collections.IObservableMap<T0,T1>",
                                        ),
                                        WinRTParameterDefinition(
                                            "event",
                                            "Windows.Foundation.Collections.IMapChangedEventArgs<T0>",
                                        ),
                                    ),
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
        val observableMapContents = filesByName.getValue("IObservableMap.kt").contents
        val propertySetContents = filesByName.getValue("IPropertySet.kt").contents
        val valueSetContents = filesByName.getValue("ValueSet.kt").contents

        assertTrue(observableMapContents.contains("const val MAPCHANGED_ADD_SLOT: Int = 6"))
        assertTrue(observableMapContents.contains("const val MAPCHANGED_REMOVE_SLOT: Int = 7"))
        assertTrue(propertySetContents.contains("private var _iObservableMapCache: IUnknownReference? = null"))
        assertTrue(propertySetContents.contains("get() = _iObservableMapCache ?: _iObservableMapMake()"))
        assertTrue(propertySetContents.contains("publishGeneratedWinRTObjectReference("))
        assertTrue(propertySetContents.contains("{ _iObservableMapCache },"))
        assertTrue(propertySetContents.contains("_iObservableMapCache = value"))
        assertFalse(propertySetContents.contains("WinRTObjectReferenceCache"))
        assertTrue(propertySetContents.contains(".createEvent_"))
        assertTrue(propertySetContents.contains("_iObservableMap,"))
        assertFalse(propertySetContents.contains("nativeObject, IObservableMap.Metadata.MAPCHANGED_ADD_SLOT"))
        assertTrue(valueSetContents.contains("get() = _iPropertySetProjection.mapChanged"))
        assertFalse(valueSetContents.contains("MAPCHANGED_ADD_SLOT_OWNER_INTERFACE"))
        assertTrue(valueSetContents.contains("\"Windows.Foundation.Collections.IPropertySet\""))
        assertFalse(valueSetContents.contains("MAPCHANGED_ADD_SLOT_OWNER_CACHE"))
        assertTrue(valueSetContents.contains("const val MAPCHANGED_ADD_SLOT: Int ="))
        assertTrue(valueSetContents.contains("const val MAPCHANGED_REMOVE_SLOT: Int ="))
        assertTrue(valueSetContents.contains("fun addMapChanged"))
        assertTrue(valueSetContents.contains("fun removeMapChanged"))
    }

    @Test
    fun generator_suppresses_runtime_class_collection_members_when_mapped_map_facade_exists() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Windows.Foundation.Collections",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Windows.Foundation.Collections",
                            name = "IMap",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555571"),
                            genericParameterCount = 2,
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
                        WinRTTypeDefinition(
                            namespace = "Windows.Foundation.Collections",
                            name = "IPropertySet",
                            kind = WinRTTypeKind.Interface,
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
                        WinRTTypeDefinition(
                            namespace = "Windows.Foundation.Collections",
                            name = "ValueSet",
                            kind = WinRTTypeKind.RuntimeClass,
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
                            properties = listOf(
                                WinRTPropertyDefinition("Size", "UInt", getterMethodName = "get_Size"),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val contents = KotlinProjectionGenerator()
            .generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
            .getValue("ValueSet.kt")
            .contents

        assertTrue(contents, contents.contains("MutableMap<String, Any?>,"))
        assertTrue(contents, contents.contains("override val size: Int"))
        assertFalse(contents, contents.contains("override val size: UInt"))
        assertFalse(contents, contents.contains("override fun lookup(key: String)"))
        assertFalse(contents, contents.contains("override fun hasKey(key: String)"))
        assertFalse(contents, contents.contains("override fun insert(key: String"))
        assertFalse(contents, contents.contains("override fun remove(key: String) {\n"))
    }

    @Test
    fun generator_keeps_non_collection_remove_when_runtime_class_also_has_mapped_iterable_facade() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Windows.Foundation.Collections",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Windows.Foundation.Collections",
                            name = "IIterable",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555581"),
                            genericParameterCount = 1,
                        ),
                    ),
                ),
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "Visual",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Sample.Foundation.IVisual",
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition("Sample.Foundation.IVisual", isDefault = true),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IVisual",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555582"),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IVisualCollection",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555583"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "Remove",
                                    returnTypeName = "Unit",
                                    parameters = listOf(WinRTParameterDefinition("child", "Sample.Foundation.Visual")),
                                    methodRowId = 6,
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "VisualCollection",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Sample.Foundation.IVisualCollection",
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition("Sample.Foundation.IVisualCollection", isDefault = true),
                                WinRTInterfaceImplementationDefinition("Windows.Foundation.Collections.IIterable<Sample.Foundation.Visual>"),
                            ),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "Remove",
                                    returnTypeName = "Unit",
                                    parameters = listOf(WinRTParameterDefinition("child", "Sample.Foundation.Visual")),
                                ),
                            ),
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

        assertTrue(contents, contents.contains("Iterable<Visual?> {"))
        assertTrue(contents, contents.contains("override fun remove(child: Visual?)"))
        assertTrue(contents, contents.memberBody("override fun remove").contains("_defaultInterface"))
    }

    @Test
    fun generator_rejects_static_event_without_accessor_binding() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "WidgetUpdatedHandler",
                            kind = WinRTTypeKind.Delegate,
                            iid = Guid("22222222-3333-4444-5555-666666666666"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "Invoke",
                                    returnTypeName = "Unit",
                                    parameters = listOf(
                                        WinRTParameterDefinition("sender", "Object"),
                                        WinRTParameterDefinition("args", "Object"),
                                    ),
                                ),
                            ),
                        ),
                        sampleWidgetInterface(),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IWidgetStatics",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("33333333-4444-5555-6666-777777777777"),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "Widget",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Sample.Foundation.IWidget",
                            activation = WinRTActivationShape(
                                staticInterfaceNames = listOf("Sample.Foundation.IWidgetStatics"),
                            ),
                            events = listOf(
                                WinRTEventDefinition(
                                    name = "Updated",
                                    delegateTypeName = "Sample.Foundation.WidgetUpdatedHandler",
                                    isStatic = true,
                                    addMethodName = "add_Updated",
                                    removeMethodName = "remove_Updated",
                                    addMethodRowId = 6,
                                    removeMethodRowId = 7,
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val error = runCatching { KotlinProjectionGenerator().generate(model) }.exceptionOrNull()
        val message = error?.message.orEmpty()

        assertNotNull(error)
        assertTrue(error is IllegalArgumentException)
        assertTrue(
            message,
            message
                .contains("requires runtime class Sample.Foundation.Widget static event Updated add binding STATIC_UPDATED_ADD_SLOT to be present before projection rendering"),
        )
    }

    @Test
    fun planner_does_not_synthesize_static_event_binding_for_invalid_accessor_metadata() {
        val namespace = WinRTNamespace(
            name = "Sample.Foundation",
            types = listOf(
                WinRTTypeDefinition(
                    namespace = "Sample.Foundation",
                    name = "WidgetUpdatedHandler",
                    kind = WinRTTypeKind.Delegate,
                    iid = Guid("22222222-3333-4444-5555-666666666666"),
                    methods = listOf(
                        WinRTMethodDefinition(
                            name = "Invoke",
                            returnTypeName = "Unit",
                            parameters = listOf(
                                WinRTParameterDefinition("sender", "Object"),
                                WinRTParameterDefinition("args", "Object"),
                            ),
                        ),
                    ),
                ),
                sampleWidgetInterface(),
                WinRTTypeDefinition(
                    namespace = "Sample.Foundation",
                    name = "IWidgetStatics",
                    kind = WinRTTypeKind.Interface,
                    iid = Guid("33333333-4444-5555-6666-777777777777"),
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
                WinRTTypeDefinition(
                    namespace = "Sample.Foundation",
                    name = "Widget",
                    kind = WinRTTypeKind.RuntimeClass,
                    defaultInterfaceName = "Sample.Foundation.IWidget",
                    activation = WinRTActivationShape(
                        staticInterfaceNames = listOf("Sample.Foundation.IWidgetStatics"),
                    ),
                ),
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
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "WidgetUpdatedHandler",
                            kind = WinRTTypeKind.Delegate,
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "Invoke",
                                    returnTypeName = "Unit",
                                    parameters = listOf(
                                        WinRTParameterDefinition("sender", "Object"),
                                        WinRTParameterDefinition("args", "Object"),
                                    ),
                                ),
                            ),
                        ),
                        sampleWidgetInterface(),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IWidgetStatics",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("33333333-4444-5555-6666-777777777777"),
                            events = listOf(
                                WinRTEventDefinition(
                                    name = "Updated",
                                    delegateTypeName = "Sample.Foundation.WidgetUpdatedHandler",
                                    isStatic = true,
                                    addMethodName = "add_Updated",
                                    removeMethodName = "remove_Updated",
                                    addMethodRowId = 6,
                                    removeMethodRowId = 7,
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "Widget",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Sample.Foundation.IWidget",
                            activation = WinRTActivationShape(
                                staticInterfaceNames = listOf("Sample.Foundation.IWidgetStatics"),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val error = runCatching { KotlinProjectionGenerator().generate(model) }.exceptionOrNull()
        val message = error?.message.orEmpty()

        assertNotNull(error)
        assertTrue(error is IllegalArgumentException)
        assertTrue(
            message,
            message.contains(
                "Generator requires interface Sample.Foundation.IWidgetStatics event Updated delegate Sample.Foundation.WidgetUpdatedHandler to carry metadata IID before projection rendering.",
            ),
        )
    }

    @Test
    fun generator_rejects_instance_event_accessor_without_delegate_marshaler_call_plan() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "WidgetUpdatedHandler",
                            kind = WinRTTypeKind.Delegate,
                            iid = Guid("22222222-3333-4444-5555-666666666666"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "Invoke",
                                    returnTypeName = "Unit",
                                    parameters = listOf(
                                        WinRTParameterDefinition("sender", "Object"),
                                        WinRTParameterDefinition("value", "Windows.Foundation.IReference<Int32>"),
                                    ),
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
                                    name = "add_Updated",
                                    returnTypeName = "Windows.Foundation.EventRegistrationToken",
                                    parameters = listOf(WinRTParameterDefinition("handler", "Sample.Foundation.WidgetUpdatedHandler")),
                                    isSpecialName = true,
                                    methodRowId = 6,
                                ),
                                WinRTMethodDefinition(
                                    name = "remove_Updated",
                                    returnTypeName = "Unit",
                                    parameters = listOf(WinRTParameterDefinition("token", "Windows.Foundation.EventRegistrationToken")),
                                    isSpecialName = true,
                                    methodRowId = 7,
                                ),
                            ),
                            events = listOf(
                                WinRTEventDefinition(
                                    name = "Updated",
                                    delegateTypeName = "Sample.Foundation.WidgetUpdatedHandler",
                                    addMethodName = "add_Updated",
                                    removeMethodName = "remove_Updated",
                                    addMethodRowId = 6,
                                    removeMethodRowId = 7,
                                ),
                            ),
                        ),
                    ),
                ),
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
    fun generator_rejects_abi_member_delegate_parameter_without_delegate_iid() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "WidgetHandler",
                            kind = WinRTTypeKind.Delegate,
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
                            name = "IWidget",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555555"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "setHandler",
                                    returnTypeName = "Unit",
                                    parameters = listOf(WinRTParameterDefinition("handler", "Sample.Foundation.WidgetHandler")),
                                    methodRowId = 6,
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val error = runCatching { KotlinProjectionGenerator().generate(model) }.exceptionOrNull()
        val message = error?.message.orEmpty()

        assertNotNull(error)
        assertTrue(error is IllegalArgumentException)
        assertTrue(
            message,
            message
                .contains("requires interface Sample.Foundation.IWidget ABI binding SETHANDLER_SLOT parameter handler delegate Sample.Foundation.WidgetHandler to carry metadata IID before projection rendering"),
        )
    }

    @Test
    fun generator_rejects_abi_member_delegate_invoke_unsupported_parameter_before_projection_rendering() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "WidgetHandler",
                            kind = WinRTTypeKind.Delegate,
                            iid = Guid("22222222-3333-4444-5555-666666666666"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "Invoke",
                                    returnTypeName = "Unit",
                                    parameters = listOf(WinRTParameterDefinition("handle", "Sample.Foundation.NativeHandle")),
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
                                    name = "setHandler",
                                    returnTypeName = "Unit",
                                    parameters = listOf(WinRTParameterDefinition("handler", "Sample.Foundation.WidgetHandler")),
                                    methodRowId = 6,
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val error = runCatching { KotlinProjectionGenerator().generate(model) }.exceptionOrNull()
        val message = error?.message.orEmpty()

        assertNotNull(error)
        assertTrue(error is IllegalArgumentException)
        assertTrue(
            message,
            message
                .contains("requires interface Sample.Foundation.IWidget ABI binding SETHANDLER_SLOT parameter handler delegate Sample.Foundation.WidgetHandler Invoke parameter handle to use supported ABI metadata before projection rendering; found Unsupported(Sample.Foundation.NativeHandle)"),
        )
    }

    @Test
    fun generator_rejects_abi_member_delegate_invoke_unsupported_return_before_projection_rendering() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "WidgetHandler",
                            kind = WinRTTypeKind.Delegate,
                            iid = Guid("22222222-3333-4444-5555-666666666666"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "Invoke",
                                    returnTypeName = "Sample.Foundation.NativeHandle",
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
                                    name = "setHandler",
                                    returnTypeName = "Unit",
                                    parameters = listOf(WinRTParameterDefinition("handler", "Sample.Foundation.WidgetHandler")),
                                    methodRowId = 6,
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val error = runCatching { KotlinProjectionGenerator().generate(model) }.exceptionOrNull()
        val message = error?.message.orEmpty()

        assertNotNull(error)
        assertTrue(error is IllegalArgumentException)
        assertTrue(
            message,
            message
                .contains("requires interface Sample.Foundation.IWidget ABI binding SETHANDLER_SLOT parameter handler delegate Sample.Foundation.WidgetHandler Invoke return to use supported ABI metadata before projection rendering; found Unsupported(Sample.Foundation.NativeHandle)"),
        )
    }

    @Test
    fun generator_renders_event_source_helper_with_key_value_pair_array_payload() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Windows.Foundation.Collections",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Windows.Foundation.Collections",
                            name = "IKeyValuePair",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("02B51929-C1C4-4A7E-8940-0312B5C18500"),
                            genericParameterCount = 2,
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "get_Key",
                                    returnTypeName = "T0",
                                    isSpecialName = true,
                                    methodRowId = 6,
                                ),
                                WinRTMethodDefinition(
                                    name = "get_Value",
                                    returnTypeName = "T1",
                                    isSpecialName = true,
                                    methodRowId = 7,
                                ),
                            ),
                            properties = listOf(
                                WinRTPropertyDefinition(
                                    name = "Key",
                                    typeName = "T0",
                                    getterMethodName = "get_Key",
                                    getterMethodRowId = 6,
                                ),
                                WinRTPropertyDefinition(
                                    name = "Value",
                                    typeName = "T1",
                                    getterMethodName = "get_Value",
                                    getterMethodRowId = 7,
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
                            name = "IBox",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555556"),
                            genericParameterCount = 1,
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "get_Value",
                                    returnTypeName = "Array<Windows.Foundation.Collections.IKeyValuePair<String, String>>",
                                    isSpecialName = true,
                                    methodRowId = 9,
                                ),
                            ),
                            properties = listOf(
                                WinRTPropertyDefinition(
                                    name = "Value",
                                    typeName = "Array<Windows.Foundation.Collections.IKeyValuePair<String, String>>",
                                    getterMethodName = "get_Value",
                                    getterMethodRowId = 9,
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "WidgetChangedHandler",
                            kind = WinRTTypeKind.Delegate,
                            iid = Guid("22222222-3333-4444-5555-666666666666"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "Invoke",
                                    returnTypeName = "Unit",
                                    parameters = listOf(
                                        WinRTParameterDefinition("box", "Sample.Foundation.IBox<String>"),
                                    ),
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
                                ),
                            ),
                        ),
                    ),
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
        assertTrue(eventHelpers, eventHelpers.contains("WinRTReferenceValueAdapter<IBox<String>>"))
        assertTrue(eventHelpers, eventHelpers.contains("Array<Map.Entry<String, String>>"))
        assertTrue(
            eventHelpers,
            normalizedEventHelpers.contains("returnAbiType = \"$arrayAbiType\""),
        )
        assertTrue(eventHelpers, eventHelpers.contains("name = \"$arrayAbiType\""))
        assertTrue(eventHelpers, eventHelpers.contains("name = \"$keyValuePairAbiType\""))
        assertTrue(eventHelpers, eventHelpers.contains("kind = WinRTProjectionAbiTypeKind.ARRAY"))
        assertTrue(eventHelpers, eventHelpers.contains("kind = WinRTProjectionAbiTypeKind.COM_REFERENCE"))
        assertTrue(eventHelpers, eventHelpers.contains("type = \"$arrayAbiType\""))
        assertTrue(eventHelpers, eventHelpers.contains("type = \"$keyValuePairAbiType\""))
        assertTrue(eventHelpers, eventHelpers.contains("role = WinRTProjectionAbiCodecRole.FROM_ABI"))
        assertTrue(eventHelpers, eventHelpers.contains("role = WinRTProjectionAbiCodecRole.DISPOSE_ABI"))
        assertTrue(eventHelpers, eventHelpers.contains("coTaskMemFreeRaw(__arrayData)"))
        assertFalse(eventHelpers.contains("createMarshalerArray("))
        assertFalse(eventHelpers.contains("fromAbiArray("))
        assertFalse(eventHelpers.contains("Marshaler.referenceValueAdapter("))
        assertFalse(eventHelpers.contains("winRTKeyValuePairAdapter("))
        assertFalse(eventHelpers.contains("generic-abi-registry"))
    }

    @Test
    fun generator_rejects_abi_member_runtime_class_parameter_without_default_interface_iid() {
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
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IWidgetSink",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555555"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "setWidget",
                                    returnTypeName = "Unit",
                                    parameters = listOf(WinRTParameterDefinition("widget", "Sample.Foundation.Widget")),
                                    methodRowId = 6,
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val error = runCatching { KotlinProjectionGenerator().generate(model) }.exceptionOrNull()
        val message = error?.message.orEmpty()

        assertNotNull(error)
        assertTrue(error is IllegalArgumentException)
        assertTrue(
            message,
            message
                .contains("requires interface Sample.Foundation.IWidgetSink ABI binding SETWIDGET_SLOT parameter widget runtime class Sample.Foundation.Widget to carry default-interface metadata IID before projection rendering"),
        )
    }

    @Test
    fun generator_rejects_abi_member_projected_interface_parameter_without_interface_iid() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IWidget",
                            kind = WinRTTypeKind.Interface,
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IWidgetSink",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555555"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "setWidget",
                                    returnTypeName = "Unit",
                                    parameters = listOf(WinRTParameterDefinition("widget", "Sample.Foundation.IWidget")),
                                    methodRowId = 6,
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val error = runCatching { KotlinProjectionGenerator().generate(model) }.exceptionOrNull()
        val message = error?.message.orEmpty()

        assertNotNull(error)
        assertTrue(error is IllegalArgumentException)
        assertTrue(
            message,
            message
                .contains("requires interface Sample.Foundation.IWidgetSink ABI binding SETWIDGET_SLOT parameter widget interface Sample.Foundation.IWidget to carry metadata IID before projection rendering"),
        )
    }

    @Test
    fun generator_rejects_projected_interface_binding_with_wrong_generic_arity_before_projection_rendering() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IBox",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555596"),
                            genericParameterCount = 1,
                            genericParameters = listOf(WinRTGenericParameterDefinition("T", 0)),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IWidgetSink",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555597"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "setBox",
                                    returnTypeName = "Unit",
                                    parameters = listOf(
                                        WinRTParameterDefinition("box", "Sample.Foundation.IBox<String, Int>"),
                                    ),
                                    methodRowId = 6,
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val error = runCatching { KotlinProjectionGenerator().generate(model) }.exceptionOrNull()
        val message = error?.message.orEmpty()

        assertNotNull(error)
        assertTrue(error is IllegalArgumentException)
        assertTrue(
            message,
            message.contains(
                "Generator requires interface Sample.Foundation.IWidgetSink ABI binding SETBOX_SLOT parameter box interface Sample.Foundation.IBox to carry 1 generic argument(s) before projection rendering; found 2.",
            ),
        )
    }

    @Test
    fun generator_rejects_abi_member_unsupported_parameter_before_projection_rendering() {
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
                                    name = "setHandle",
                                    returnTypeName = "Unit",
                                    parameters = listOf(WinRTParameterDefinition("handle", "Sample.Foundation.NativeHandle")),
                                    methodRowId = 6,
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val error = runCatching { KotlinProjectionGenerator().generate(model) }.exceptionOrNull()
        val message = error?.message.orEmpty()

        assertNotNull(error)
        assertTrue(error is IllegalArgumentException)
        assertTrue(
            message,
            message
                .contains("requires interface Sample.Foundation.IWidget ABI binding SETHANDLE_SLOT parameter handle to use supported ABI metadata before projection rendering; found Unsupported(Sample.Foundation.NativeHandle)"),
        )
    }

    @Test
    fun generator_rejects_mapped_bindable_collection_with_generic_argument_before_projection_rendering() {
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
                                    name = "setItems",
                                    returnTypeName = "Unit",
                                    parameters = listOf(
                                        WinRTParameterDefinition("items", "Microsoft.UI.Xaml.Interop.IBindableVector<String>"),
                                    ),
                                    methodRowId = 6,
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val error = runCatching { KotlinProjectionGenerator().generate(model) }.exceptionOrNull()
        val message = error?.message.orEmpty()

        assertNotNull(error)
        assertTrue(error is IllegalArgumentException)
        assertTrue(
            message,
            message.contains(
                "Generator requires interface Sample.Foundation.IWidget ABI binding SETITEMS_SLOT parameter items collection Microsoft.UI.Xaml.Interop.IBindableVector to carry 0 type argument(s) before projection rendering; found 1.",
            ),
        )
    }

    @Test
    fun generator_rejects_abi_member_unsupported_return_before_projection_rendering() {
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
                                    name = "getHandle",
                                    returnTypeName = "Sample.Foundation.NativeHandle",
                                    methodRowId = 6,
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val error = runCatching { KotlinProjectionGenerator().generate(model) }.exceptionOrNull()
        val message = error?.message.orEmpty()

        assertNotNull(error)
        assertTrue(error is IllegalArgumentException)
        assertTrue(
            message,
            message
                .contains("requires interface Sample.Foundation.IWidget ABI binding GETHANDLE_SLOT return to use supported ABI metadata before projection rendering; found Unsupported(Sample.Foundation.NativeHandle)"),
        )
    }

    @Test
    fun generator_rejects_abi_member_nested_unsupported_generic_argument_before_projection_rendering() {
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
                                    name = "setHandles",
                                    returnTypeName = "Unit",
                                    parameters = listOf(
                                        WinRTParameterDefinition(
                                            "handles",
                                            "Windows.Foundation.Collections.IVector<Sample.Foundation.NativeHandle>",
                                        ),
                                    ),
                                    methodRowId = 6,
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val error = runCatching { KotlinProjectionGenerator().generate(model) }.exceptionOrNull()
        val message = error?.message.orEmpty()

        assertNotNull(error)
        assertTrue(error is IllegalArgumentException)
        assertTrue(
            message,
            message
                .contains("requires interface Sample.Foundation.IWidget ABI binding SETHANDLES_SLOT parameter handles to use supported ABI metadata before projection rendering; found Unsupported(Sample.Foundation.NativeHandle)"),
        )
    }

    @Test
    fun generator_rejects_abi_member_array_unsupported_element_before_projection_rendering() {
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
                                    name = "setValues",
                                    returnTypeName = "Unit",
                                    parameters = listOf(
                                        WinRTParameterDefinition(
                                            "values",
                                            "Array<Sample.Foundation.NativeHandle>",
                                            isInParameter = true,
                                        ),
                                    ),
                                    methodRowId = 6,
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val error = runCatching { KotlinProjectionGenerator().generate(model) }.exceptionOrNull()
        val message = error?.message.orEmpty()

        assertNotNull(error)
        assertTrue(error is IllegalArgumentException)
        assertTrue(
            message,
            message
                .contains("requires interface Sample.Foundation.IWidget ABI binding SETVALUES_SLOT parameter values to use supported ABI metadata before projection rendering; found Unsupported(Sample.Foundation.NativeHandle)"),
        )
    }

    @Test
    fun generator_rejects_abi_member_enum_parameter_without_underlying_type() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "WidgetKind",
                            kind = WinRTTypeKind.Enum,
                            enumMembers = listOf(WinRTEnumMemberDefinition("small", 0u)),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IWidget",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555555"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "setKind",
                                    returnTypeName = "Unit",
                                    parameters = listOf(WinRTParameterDefinition("kind", "Sample.Foundation.WidgetKind")),
                                    methodRowId = 6,
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val error = runCatching { KotlinProjectionGenerator().generate(model) }.exceptionOrNull()
        val message = error?.message.orEmpty()

        assertNotNull(error)
        assertTrue(error is IllegalArgumentException)
        assertTrue(
            message,
            message
                .contains("requires interface Sample.Foundation.IWidget ABI binding SETKIND_SLOT parameter kind enum Sample.Foundation.WidgetKind to carry underlying type metadata before projection rendering"),
        )
    }

    @Test
    fun generator_rejects_abi_member_enum_return_without_underlying_type() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "WidgetKind",
                            kind = WinRTTypeKind.Enum,
                            enumMembers = listOf(WinRTEnumMemberDefinition("small", 0u)),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IWidget",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555555"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "getKind",
                                    returnTypeName = "Sample.Foundation.WidgetKind",
                                    methodRowId = 6,
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val error = runCatching { KotlinProjectionGenerator().generate(model) }.exceptionOrNull()
        val message = error?.message.orEmpty()

        assertNotNull(error)
        assertTrue(error is IllegalArgumentException)
        assertTrue(
            message,
            message
                .contains("requires interface Sample.Foundation.IWidget ABI binding GETKIND_SLOT return enum Sample.Foundation.WidgetKind to carry underlying type metadata before projection rendering"),
        )
    }

    @Test
    fun generator_rejects_abi_member_nested_enum_generic_argument_without_underlying_type() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "WidgetKind",
                            kind = WinRTTypeKind.Enum,
                            enumMembers = listOf(WinRTEnumMemberDefinition("small", 0u)),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IWidget",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555555"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "setKinds",
                                    returnTypeName = "Unit",
                                    parameters = listOf(
                                        WinRTParameterDefinition(
                                            "kinds",
                                            "Windows.Foundation.Collections.IVector<Sample.Foundation.WidgetKind>",
                                        ),
                                    ),
                                    methodRowId = 6,
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val error = runCatching { KotlinProjectionGenerator().generate(model) }.exceptionOrNull()
        val message = error?.message.orEmpty()

        assertNotNull(error)
        assertTrue(error is IllegalArgumentException)
        assertTrue(
            message,
            message
                .contains("requires interface Sample.Foundation.IWidget ABI binding SETKINDS_SLOT parameter kinds enum Sample.Foundation.WidgetKind to carry underlying type metadata before projection rendering"),
        )
    }

    @Test
    fun generator_rejects_abi_member_struct_parameter_without_renderable_layout() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "WidgetPoint",
                            kind = WinRTTypeKind.Struct,
                            fields = listOf(WinRTFieldDefinition("Handle", "Sample.Foundation.NativeHandle")),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IWidget",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555555"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "setPoint",
                                    returnTypeName = "Unit",
                                    parameters = listOf(WinRTParameterDefinition("point", "Sample.Foundation.WidgetPoint")),
                                    methodRowId = 6,
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val error = runCatching { KotlinProjectionGenerator().generate(model) }.exceptionOrNull()
        val message = error?.message.orEmpty()

        assertNotNull(error)
        assertTrue(error is IllegalArgumentException)
        assertTrue(
            message,
            message
                .contains("requires interface Sample.Foundation.IWidget ABI binding SETPOINT_SLOT parameter point struct Sample.Foundation.WidgetPoint to carry renderable native struct layout metadata before projection rendering"),
        )
    }

    @Test
    fun generator_rejects_abi_member_struct_return_without_renderable_layout() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "WidgetPoint",
                            kind = WinRTTypeKind.Struct,
                            fields = listOf(WinRTFieldDefinition("Handle", "Sample.Foundation.NativeHandle")),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IWidget",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555555"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "getPoint",
                                    returnTypeName = "Sample.Foundation.WidgetPoint",
                                    methodRowId = 6,
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val error = runCatching { KotlinProjectionGenerator().generate(model) }.exceptionOrNull()
        val message = error?.message.orEmpty()

        assertNotNull(error)
        assertTrue(error is IllegalArgumentException)
        assertTrue(
            message,
            message
                .contains("requires interface Sample.Foundation.IWidget ABI binding GETPOINT_SLOT return struct Sample.Foundation.WidgetPoint to carry renderable native struct layout metadata before projection rendering"),
        )
    }

    @Test
    fun generator_rejects_abi_member_nested_struct_generic_argument_without_renderable_layout() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "WidgetPoint",
                            kind = WinRTTypeKind.Struct,
                            fields = listOf(WinRTFieldDefinition("Handle", "Sample.Foundation.NativeHandle")),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IWidget",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555555"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "setPoints",
                                    returnTypeName = "Unit",
                                    parameters = listOf(
                                        WinRTParameterDefinition(
                                            "points",
                                            "Windows.Foundation.Collections.IVector<Sample.Foundation.WidgetPoint>",
                                        ),
                                    ),
                                    methodRowId = 6,
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val error = runCatching { KotlinProjectionGenerator().generate(model) }.exceptionOrNull()
        val message = error?.message.orEmpty()

        assertNotNull(error)
        assertTrue(error is IllegalArgumentException)
        assertTrue(
            message,
            message
                .contains("requires interface Sample.Foundation.IWidget ABI binding SETPOINTS_SLOT parameter points struct Sample.Foundation.WidgetPoint to carry renderable native struct layout metadata before projection rendering"),
        )
    }

    @Test
    fun generator_rejects_instance_method_without_method_binding() {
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
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "Refresh",
                                    returnTypeName = "Unit",
                                    methodRowId = 6,
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val error = runCatching { KotlinProjectionGenerator().generate(model) }.exceptionOrNull()
        val message = error?.message.orEmpty()

        assertNotNull(error)
        assertTrue(error is IllegalArgumentException)
        assertTrue(
            message,
            message
                .contains("requires runtime class Sample.Foundation.Widget method Refresh binding REFRESH_SLOT to be present before projection rendering"),
        )
    }

    @Test
    fun generator_rejects_instance_method_without_binding_on_mapped_augmentation_runtime_class() {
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
                            name = "IClosableOwner",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555555"),
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition("Windows.Foundation.IClosable"),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "ClosableOwner",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Sample.Foundation.IClosableOwner",
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition("Sample.Foundation.IClosableOwner", isDefault = true),
                            ),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "Refresh",
                                    returnTypeName = "Unit",
                                    methodRowId = 6,
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val error = runCatching { KotlinProjectionGenerator().generate(model) }.exceptionOrNull()
        val message = error?.message.orEmpty()

        assertNotNull(error)
        assertTrue(error is IllegalArgumentException)
        assertTrue(
            message,
            message
                .contains("requires runtime class Sample.Foundation.ClosableOwner method Refresh binding REFRESH_SLOT to be present before projection rendering"),
        )
    }

    @Test
    fun generator_renders_instance_method_returning_key_value_pair_array() {
        val returnTypeName = "Array<Windows.Foundation.Collections.IKeyValuePair<String, String>>"
        val contract = WinRTTypeDefinition(
            namespace = "Sample.Foundation",
            name = "IWidget",
            kind = WinRTTypeKind.Interface,
            iid = Guid("11111111-2222-3333-4444-555555555555"),
            methods = listOf(
                WinRTMethodDefinition(
                    name = "GetPair",
                    returnTypeName = returnTypeName,
                    methodRowId = 6,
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
                            methods = contract.methods,
                        ),
                    ),
                ),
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
        assertTrue(generatedContents, generatedContents.contains("name = \"$arrayAbiType\""))
        assertTrue(generatedContents, generatedContents.contains("name = \"$keyValuePairAbiType\""))
        assertTrue(generatedContents, generatedContents.contains("kind = WinRTProjectionAbiTypeKind.ARRAY"))
        assertTrue(generatedContents, generatedContents.contains("kind = WinRTProjectionAbiTypeKind.COM_REFERENCE"))
        assertTrue(generatedContents, generatedContents.contains("type = \"$arrayAbiType\""))
        assertTrue(generatedContents, generatedContents.contains("type = \"$keyValuePairAbiType\""))
        assertTrue(generatedContents, generatedContents.contains("role = WinRTProjectionAbiCodecRole.FROM_ABI"))
        assertTrue(generatedContents, generatedContents.contains("role = WinRTProjectionAbiCodecRole.DISPOSE_ABI"))
        assertTrue(generatedContents, generatedContents.contains("coTaskMemFreeRaw(__arrayData)"))
        assertFalse(generatedContents.contains("Marshaler.referenceValueAdapter("))
        assertFalse(generatedContents.contains("winRTKeyValuePairAdapter("))
    }

    @Test
    fun generator_decodes_direct_projected_interface_array_through_owned_reference() {
        val returnTypeName = "Array<Sample.Foundation.IResult>"
        val contract = WinRTTypeDefinition(
            namespace = "Sample.Foundation",
            name = "IWidget",
            kind = WinRTTypeKind.Interface,
            iid = Guid("11111111-2222-3333-4444-555555555555"),
            methods = listOf(
                WinRTMethodDefinition(
                    name = "GetResults",
                    returnTypeName = returnTypeName,
                    methodRowId = 6,
                ),
            ),
        )
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IResult",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee"),
                        ),
                        contract,
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "Widget",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Sample.Foundation.IWidget",
                            methods = contract.methods,
                        ),
                    ),
                ),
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
                                    name = "Count",
                                    typeName = "Int",
                                    getterMethodName = "get_Count",
                                    getterMethodRowId = 6,
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "Widget",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Sample.Foundation.IWidget",
                            properties = listOf(
                                WinRTPropertyDefinition(
                                    name = "Count",
                                    typeName = "Int",
                                    getterMethodName = "get_Count",
                                    setterMethodName = "put_Count",
                                    getterMethodRowId = 6,
                                    setterMethodRowId = 7,
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val error = runCatching { KotlinProjectionGenerator().generate(model) }.exceptionOrNull()
        val message = error?.message.orEmpty()

        assertNotNull(error)
        assertTrue(error is IllegalArgumentException)
        assertTrue(
            message,
            message
                .contains("requires runtime class Sample.Foundation.Widget property Count setter binding COUNT_SETTER_SLOT to be present before projection rendering"),
        )
    }

    @Test
    fun generator_rejects_instance_property_getter_without_getter_binding() {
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
                            properties = listOf(
                                WinRTPropertyDefinition(
                                    name = "Count",
                                    typeName = "Int",
                                    getterMethodName = "get_Count",
                                    getterMethodRowId = 6,
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val error = runCatching { KotlinProjectionGenerator().generate(model) }.exceptionOrNull()
        val message = error?.message.orEmpty()

        assertNotNull(error)
        assertTrue(error is IllegalArgumentException)
        assertTrue(
            message,
            message
                .contains("requires runtime class Sample.Foundation.Widget property Count getter binding COUNT_GETTER_SLOT to be present before projection rendering"),
        )
    }

    @Test
    fun generator_rejects_static_property_setter_without_static_setter_binding() {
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
                            iid = Guid("22222222-3333-4444-5555-666666666666"),
                            properties = listOf(
                                WinRTPropertyDefinition(
                                    name = "Count",
                                    typeName = "Int",
                                    getterMethodName = "get_Count",
                                    getterMethodRowId = 6,
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "Widget",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Sample.Foundation.IWidget",
                            activation = WinRTActivationShape(
                                staticInterfaceNames = listOf("Sample.Foundation.IWidgetStatics"),
                            ),
                            properties = listOf(
                                WinRTPropertyDefinition(
                                    name = "Count",
                                    typeName = "Int",
                                    isStatic = true,
                                    getterMethodName = "get_Count",
                                    setterMethodName = "put_Count",
                                    getterMethodRowId = 6,
                                    setterMethodRowId = 7,
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val error = runCatching { KotlinProjectionGenerator().generate(model) }.exceptionOrNull()
        val message = error?.message.orEmpty()

        assertNotNull(error)
        assertTrue(error is IllegalArgumentException)
        assertTrue(
            message,
            message
                .contains("requires runtime class Sample.Foundation.Widget static property Count setter binding STATIC_COUNT_SETTER_SLOT to be present before projection rendering"),
        )
    }

    @Test
    fun generator_rejects_static_property_getter_without_static_getter_binding() {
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
                            iid = Guid("22222222-3333-4444-5555-666666666666"),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "Widget",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Sample.Foundation.IWidget",
                            activation = WinRTActivationShape(
                                staticInterfaceNames = listOf("Sample.Foundation.IWidgetStatics"),
                            ),
                            properties = listOf(
                                WinRTPropertyDefinition(
                                    name = "Count",
                                    typeName = "Int",
                                    isStatic = true,
                                    getterMethodName = "get_Count",
                                    getterMethodRowId = 6,
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val error = runCatching { KotlinProjectionGenerator().generate(model) }.exceptionOrNull()
        val message = error?.message.orEmpty()

        assertNotNull(error)
        assertTrue(error is IllegalArgumentException)
        assertTrue(
            message,
            message
                .contains("requires runtime class Sample.Foundation.Widget static property Count getter binding STATIC_COUNT_GETTER_SLOT to be present before projection rendering"),
        )
    }

    @Test
    fun generator_rejects_static_property_setter_only_without_static_setter_binding() {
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
                            iid = Guid("22222222-3333-4444-5555-666666666666"),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "Widget",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Sample.Foundation.IWidget",
                            activation = WinRTActivationShape(
                                staticInterfaceNames = listOf("Sample.Foundation.IWidgetStatics"),
                            ),
                            properties = listOf(
                                WinRTPropertyDefinition(
                                    name = "Count",
                                    typeName = "Int",
                                    isStatic = true,
                                    setterMethodName = "put_Count",
                                    setterMethodRowId = 7,
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val error = runCatching { KotlinProjectionGenerator().generate(model) }.exceptionOrNull()
        val message = error?.message.orEmpty()

        assertNotNull(error)
        assertTrue(error is IllegalArgumentException)
        assertTrue(
            message,
            message
                .contains("requires runtime class Sample.Foundation.Widget static property Count setter binding STATIC_COUNT_SETTER_SLOT to be present before projection rendering"),
        )
    }

    @Test
    fun generator_rejects_static_method_without_static_method_binding() {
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
                            iid = Guid("22222222-3333-4444-5555-666666666666"),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "Widget",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Sample.Foundation.IWidget",
                            activation = WinRTActivationShape(
                                staticInterfaceNames = listOf("Sample.Foundation.IWidgetStatics"),
                            ),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "GetCount",
                                    returnTypeName = "Int",
                                    isStatic = true,
                                    methodRowId = 6,
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val error = runCatching { KotlinProjectionGenerator().generate(model) }.exceptionOrNull()
        val message = error?.message.orEmpty()

        assertNotNull(error)
        assertTrue(error is IllegalArgumentException)
        assertTrue(
            message,
            message
                .contains("requires runtime class Sample.Foundation.Widget static method GetCount binding STATIC_GETCOUNT_SLOT to be present before projection rendering"),
        )
    }

    @Test
    fun generator_renders_static_method_returning_key_value_pair_array() {
        val returnTypeName = "Array<Windows.Foundation.Collections.IKeyValuePair<String, String>>"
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
                            iid = Guid("22222222-3333-4444-5555-666666666666"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "GetPair",
                                    returnTypeName = returnTypeName,
                                    methodRowId = 6,
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "Widget",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Sample.Foundation.IWidget",
                            activation = WinRTActivationShape(
                                staticInterfaceNames = listOf("Sample.Foundation.IWidgetStatics"),
                            ),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "GetPair",
                                    returnTypeName = returnTypeName,
                                    isStatic = true,
                                    methodRowId = 6,
                                ),
                            ),
                        ),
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
                            iid = Guid("22222222-3333-4444-5555-666666666666"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "put_Pair",
                                    returnTypeName = "Unit",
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
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "Widget",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Sample.Foundation.IWidget",
                            activation = WinRTActivationShape(
                                staticInterfaceNames = listOf("Sample.Foundation.IWidgetStatics"),
                            ),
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
        assertTrue(contents, contents.contains("name = \"$arrayAbiType\""))
        assertTrue(contents, contents.contains("name = \"$keyValuePairAbiType\""))
        assertTrue(contents, contents.contains("kind = WinRTProjectionAbiTypeKind.ARRAY"))
        assertTrue(contents, contents.contains("kind = WinRTProjectionAbiTypeKind.COM_REFERENCE"))
        assertTrue(contents, contents.contains("type = \"$arrayAbiType\""))
        assertTrue(contents, contents.contains("type = \"$keyValuePairAbiType\""))
        assertTrue(contents, contents.contains("role = WinRTProjectionAbiCodecRole.FROM_ABI"))
        assertTrue(contents, contents.contains("role = WinRTProjectionAbiCodecRole.DISPOSE_ABI"))
        assertTrue(contents, contents.contains("coTaskMemFreeRaw(__arrayData)"))
        assertFalse(contents.contains("Marshaler.referenceValueAdapter("))
        assertFalse(contents.contains("winRTKeyValuePairAdapter("))
    }

    @Test
    fun generator_renders_static_property_setter_accepting_key_value_pair_array() {
        val propertyTypeName = "Array<Windows.Foundation.Collections.IKeyValuePair<String, String>>"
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
                            iid = Guid("22222222-3333-4444-5555-666666666666"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "get_Pair",
                                    returnTypeName = propertyTypeName,
                                    isSpecialName = true,
                                    methodRowId = 6,
                                ),
                                WinRTMethodDefinition(
                                    name = "put_Pair",
                                    returnTypeName = "Unit",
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
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "Widget",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Sample.Foundation.IWidget",
                            activation = WinRTActivationShape(
                                staticInterfaceNames = listOf("Sample.Foundation.IWidgetStatics"),
                            ),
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
                    ),
                ),
            ),
        )

        val filesByName = KotlinProjectionGenerator().generate(model)
            .associateBy { it.relativePath.substringAfterLast('/') }
        val contents = filesByName.values.joinToString("\n") { it.contents }

        assertTrue(contents, contents.contains("Marshaler.referenceValueAdapter("))
        assertTrue(contents, contents.contains("winRTKeyValuePairAdapter("))
        assertTrue(contents, contents.contains("WinRTReferenceValueAdapters.string"))
    }

    @Test
    fun generator_rejects_composable_runtime_surface_without_default_interface_iid() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IWidget",
                            kind = WinRTTypeKind.Interface,
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IWidgetFactory",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555563"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "CreateInstance",
                                    returnTypeName = "Sample.Foundation.Widget",
                                    parameters = listOf(
                                        WinRTParameterDefinition("baseInterface", "Object"),
                                        WinRTParameterDefinition("innerInterface", "Object"),
                                    ),
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "Widget",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Sample.Foundation.IWidget",
                            activation = WinRTActivationShape(
                                isActivatable = true,
                                factories = listOf(composableFactory("Sample.Foundation.IWidgetFactory")),
                            ),
                        ),
                    ),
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
                            activation = WinRTActivationShape(
                                isActivatable = true,
                                factories = listOf(composableFactory("Sample.Foundation.IWidgetFactory")),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IWidgetFactory",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555563"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "CreateInstance",
                                    returnTypeName = "Sample.Foundation.Widget",
                                    parameters = listOf(
                                        WinRTParameterDefinition("handle", "Sample.Foundation.NativeHandle"),
                                        WinRTParameterDefinition("baseInterface", "Object"),
                                        WinRTParameterDefinition("innerInterface", "Object"),
                                    ),
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val error = runCatching { KotlinProjectionGenerator().generate(model) }.exceptionOrNull()
        val message = error?.message.orEmpty()

        assertNotNull(error)
        assertTrue(error is IllegalArgumentException)
        assertTrue(
            message,
            message.contains("requires interface Sample.Foundation.IWidgetFactory ABI binding CREATEINSTANCE_SLOT parameter handle to use supported ABI metadata before projection rendering; found Unsupported(Sample.Foundation.NativeHandle)"),
        )
    }

    @Test
    fun support_renderer_rejects_server_factory_unsupported_binding_before_emitting_notimpl_handler() {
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
                            iid = Guid("11111111-2222-3333-4444-555555555563"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "CreateFromHandle",
                                    returnTypeName = "Sample.Foundation.Widget",
                                    parameters = listOf(
                                        WinRTParameterDefinition("handle", "Sample.Foundation.NativeHandle"),
                                    ),
                                    methodRowId = 6,
                                ),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "Widget",
                            kind = WinRTTypeKind.RuntimeClass,
                            defaultInterfaceName = "Sample.Foundation.IWidget",
                            activation = WinRTActivationShape(
                                staticInterfaceNames = listOf("Sample.Foundation.IWidgetStatics"),
                            ),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "CreateFromHandle",
                                    returnTypeName = "Sample.Foundation.Widget",
                                    parameters = listOf(
                                        WinRTParameterDefinition("handle", "Sample.Foundation.NativeHandle"),
                                    ),
                                    isStatic = true,
                                    methodRowId = 6,
                                ),
                            ),
                        ),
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
                            activation = WinRTActivationShape(
                                isActivatable = true,
                                factories = listOf(composableFactory("Sample.Foundation.IWidgetFactory")),
                            ),
                        ),
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IWidgetFactory",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555563"),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "CreateInstance",
                                    returnTypeName = "Sample.Foundation.Widget",
                                    parameters = listOf(
                                        WinRTParameterDefinition("baseInterface", "Object"),
                                        WinRTParameterDefinition("innerInterface", "Int"),
                                    ),
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val error = runCatching { KotlinProjectionGenerator().generate(model) }.exceptionOrNull()
        val message = error?.message.orEmpty()

        assertNotNull(error)
        assertTrue(error is IllegalArgumentException)
        assertTrue(
            message,
            message.contains(
                "Generator requires runtime class Sample.Foundation.Widget composable factory interface Sample.Foundation.IWidgetFactory method CreateInstance to end with baseInterface and innerInterface object parameters before projection rendering.",
            ),
        )
    }

    @Test
    fun generator_supports_authored_ccw_async_action_return_before_support_rendering() {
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
                                    methodRowId = 6,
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

        assertTrue(ccwFactories, ccwFactories.contains("ComWrappersSupport.detachCCWForObject(__result"))
        assertTrue(ccwFactories, ccwFactories.contains("WinRTAsyncInterfaceIds.IAsyncAction"))
        assertTrue(ccwFactories, ccwFactories.contains("PlatformAbi.writePointer(rawArgs[0] as RawAddress"))
        assertFalse(ccwFactories, ccwFactories.contains("unsupported return IAsyncAction()"))
        assertFalse(ccwFactories, ccwFactories.contains("unsupportedAuthoringAbi"))
        assertFalse(ccwFactories, ccwFactories.contains("ComVtableInvoker.invokeGenericArgs"))
    }

    @Test
    fun generator_rejects_authored_ccw_method_without_slot_metadata_before_support_rendering() {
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
                                    name = "Refresh",
                                    returnTypeName = "Unit",
                                ),
                            ),
                        ),
                        sampleWidget(),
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
                "Generator requires authored runtime class Sample.Foundation.Widget CCW binding Sample.Foundation.IWidget.REFRESH_SLOT to carry ABI slot metadata before support rendering.",
            ),
        )
    }

    @Test
    fun generator_emits_authored_blittable_receive_array_return_with_cotaskmem_ownership() {
        val model = authoredReceiveArrayCcwModel(
            WinRTMethodDefinition(
                name = "ReceiveValues",
                returnTypeName = "Unit",
                parameters = listOf(
                    WinRTParameterDefinition(
                        "values",
                        "Array<Int>",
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

        assertTrue(ccwFactories.contains("WinRTPlatformApi.coTaskMemAllocRaw"))
        assertTrue(ccwFactories.contains("if (__result.isEmpty()) PlatformAbi.nullPointer"))
        assertTrue(ccwFactories.contains("if (__result.isNotEmpty())"))
        assertTrue(ccwFactories.contains("check(!PlatformAbi.isNull(__returnArrayData))"))
        assertTrue(ccwFactories.contains("PlatformAbi.writeInt32(PlatformAbi.slice(__returnArrayData"))
        assertTrue(ccwFactories.contains("PlatformAbi.writePointer(rawArgs[1] as RawAddress, __returnArrayData)"))
        assertFalse(ccwFactories.contains("PlatformAbi.allocateBytesOwned"))
    }

    @Test
    fun generator_rejects_authored_ccw_receive_array_not_projected_as_return_before_support_rendering() {
        val model = authoredReceiveArrayCcwModel(
            WinRTMethodDefinition(
                name = "ReceiveNamesThenSuffix",
                returnTypeName = "Unit",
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
            WinRTMethodDefinition(
                name = "ReceiveTwoNameArrays",
                returnTypeName = "Unit",
                parameters = listOf(
                    WinRTParameterDefinition("names", "Array<String>", typeIsByRef = true, isOutParameter = true),
                    WinRTParameterDefinition(
                        "aliases",
                        "Array<String>",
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
                                WinRTInterfaceImplementationDefinition("Windows.Foundation.Collections.IVector<String>"),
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
                "Generator requires authored runtime class Sample.Foundation.Widget CCW interface Windows.Foundation.Collections.IVector to have a projection plan before support rendering.",
            ),
        )
    }

    @Test
    fun generator_rejects_authored_ccw_property_without_slot_metadata_before_support_rendering() {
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
                                    getterMethodName = "get_Title",
                                ),
                            ),
                        ),
                        sampleWidget(),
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
                "Generator requires authored runtime class Sample.Foundation.Widget CCW binding Sample.Foundation.IWidget.TITLE_GETTER_SLOT to carry ABI slot metadata before support rendering.",
            ),
        )
    }

    @Test
    fun generator_rejects_authored_ccw_event_without_slot_metadata_before_support_rendering() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "WidgetHandler",
                            kind = WinRTTypeKind.Delegate,
                            iid = Guid("11111111-2222-3333-4444-555555555556"),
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
                                    delegateTypeName = "Sample.Foundation.WidgetHandler",
                                    addMethodName = "add_Changed",
                                    removeMethodName = "remove_Changed",
                                ),
                            ),
                        ),
                        sampleWidget(),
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
                "Generator requires authored runtime class Sample.Foundation.Widget CCW binding Sample.Foundation.IWidget.CHANGED_ADD_SLOT to carry ABI slot metadata before support rendering.",
            ),
        )
    }

    private fun authoredReceiveArrayCcwModel(method: WinRTMethodDefinition): WinRTMetadataModel =
        WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    name = "Sample.Foundation",
                    types = listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "IWidget",
                            kind = WinRTTypeKind.Interface,
                            iid = Guid("11111111-2222-3333-4444-555555555555"),
                            methods = listOf(method),
                        ),
                        sampleWidget(),
                    ),
                ),
            ),
        )
}
