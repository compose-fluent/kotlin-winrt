package io.github.composefluent.winrt.metadata

import io.github.composefluent.winrt.runtime.Guid
import java.nio.file.Files
import java.nio.file.Path
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class WinRTMetadataModelTest {
    @get:Rule
    val temporary = TemporaryFolder.builder().assureDeletion().build()

    @Test
    fun mutable_vectors_follow_runtime_class_interfaces_and_inherited_contracts() {
        // Runtime2 WindowsRuntimeList<T> projects IVector<T>, including classes
        // whose default interface itself is not the collection contract.
        val rows = WinRTTypeDefinition("Probe", "Rows", WinRTTypeKind.RuntimeClass,
            implementedInterfaces = listOf(WinRTInterfaceImplementationDefinition(
                "Windows.Foundation.Collections.IVector<Probe.Row>")))
        val derived = WinRTTypeDefinition("Probe", "DerivedRows", WinRTTypeKind.RuntimeClass,
            baseTypeName = rows.qualifiedName)
        val model = WinRTMetadataModel(listOf(WinRTNamespace("Probe", listOf(rows, derived))))
        val closure = model.closureResolver(); val special = model.specialTypeResolver()
        fun element(name: String) = closure.mutableVectorElementType(
            WinRTTypeRef.fromDisplayName(name), "Probe", special)?.qualifiedName
        assertEquals("Probe.Row", element("Windows.Foundation.Collections.IVector<Probe.Row>"))
        assertEquals("Probe.Row", element("Probe.Rows"))
        assertEquals("Probe.Row", element("Probe.DerivedRows"))
        assertEquals(null, element("Windows.Foundation.Collections.IVectorView<Probe.Row>"))
        assertEquals(null, element("Windows.Foundation.Collections.IMap<String, Probe.Row>"))
        assertEquals("Object", element("Microsoft.UI.Xaml.Interop.IBindableVector"))
    }

    @Test
    fun xaml_dependency_properties_follow_static_metadata_and_cycle_safe_bases() {
        // XAMLC XamlTypeExtensions.IsDependencyProperty + CsWinRT static interface projection.
        listOf("Microsoft.UI.Xaml", "Windows.UI.Xaml").forEach { ns ->
            val statics = WinRTTypeDefinition(ns, "IBaseStatics", WinRTTypeKind.Interface,
                properties = listOf(WinRTPropertyDefinition("WidthProperty", "$ns.DependencyProperty")))
            val base = WinRTTypeDefinition(ns, "Base", WinRTTypeKind.RuntimeClass,
                baseTypeName = "$ns.Derived", activation = WinRTActivationShape(staticInterfaceNames = listOf("$ns.IBaseStatics")),
                properties = listOf(WinRTPropertyDefinition("FakeProperty", "$ns.DependencyProperty"),
                    WinRTPropertyDefinition("WrongProperty", "String", isStatic = true)))
            val derived = WinRTTypeDefinition(ns, "Derived", WinRTTypeKind.RuntimeClass, baseTypeName = "$ns.Base")
            val resolver = WinRTMetadataModel(namespaces = listOf(WinRTNamespace(ns, listOf(statics, base, derived)))).closureResolver()
            assertEquals(base.qualifiedName, resolver.xamlDependencyPropertyOwner(derived, "Width")?.qualifiedName)
            assertEquals(null, resolver.xamlDependencyPropertyOwner(derived, "Fake"))
            assertEquals(null, resolver.xamlDependencyPropertyOwner(derived, "Wrong"))
            assertEquals(null, resolver.xamlDependencyPropertyOwner(derived, "Missing"))
        }
    }

    @Test
    fun picker_metadata_preserves_the_original_async_signature() {
        // CsWinRT MarshalInterface<T>.FromAbi(null) and the picker cancellation contract.
        listOf("Windows.Storage.Pickers", "Microsoft.Windows.Storage.Pickers").forEach { namespace ->
            listOf(
                "FileOpenPicker" to "PickSingleFileAsync",
                "FileSavePicker" to "PickSaveFileAsync",
                "FolderPicker" to "PickSingleFolderAsync",
            ).forEach { (owner, method) ->
                val owners = listOf(owner, "I$owner") +
                    if (owner == "FileOpenPicker" && namespace == "Windows.Storage.Pickers") listOf("IFileOpenPickerWithOperationId") else emptyList()
                owners.forEach { typeName ->
                    val signature = "Windows.Foundation.IAsyncOperation<Sample.Result>"
                    val type = WinRTTypeDefinition(
                        namespace = namespace, name = typeName, kind = WinRTTypeKind.Interface,
                        methods = listOf(WinRTMethodDefinition(method, signature)),
                    ).normalized()
                    assertEquals(signature, type.methods.single().returnTypeName)
                    assertEquals(signature, type.methods.single().returnType.typeName)
                    assertEquals(type, type.normalized())
                }
            }
        }
    }

    @Test
    fun layout_metadata_preserves_the_original_return_signature() {
        // WinUI Layout.h returns nullptr; CsWinRT MarshalInterface<T>.FromAbi
        // preserves that value for both calls and inherited virtual callbacks.
        listOf("Layout", "ILayoutOverrides").forEach { owner ->
            val type = WinRTTypeDefinition(
                namespace = "Microsoft.UI.Xaml.Controls",
                name = owner,
                kind = WinRTTypeKind.Interface,
                methods = listOf(WinRTMethodDefinition("CreateDefaultItemTransitionProvider", "Microsoft.UI.Xaml.Controls.ItemCollectionTransitionProvider")),
            ).normalized()
            assertEquals("Microsoft.UI.Xaml.Controls.ItemCollectionTransitionProvider", type.methods.single().returnTypeName)
            assertEquals(type, type.normalized())
            assertEquals("Microsoft.UI.Xaml.Controls.ItemCollectionTransitionProvider", type.methods.single().returnType.typeName)
        }
    }

    @Test
    fun normalization_composes_nested_struct_abi_layouts() {
        val rational = WinRTTypeDefinition("Sample.Foundation", "Rational", WinRTTypeKind.Struct,
            fields = listOf(
                WinRTFieldDefinition("Numerator", "UInt32"),
                WinRTFieldDefinition("Denominator", "UInt32"),
            ),
            layout = WinRTTypeLayout(kind = WinRTTypeLayoutKind.Sequential),
        )
        val presentationRate = WinRTTypeDefinition("Sample.Foundation", "PresentationRate", WinRTTypeKind.Struct,
            fields = listOf(
                WinRTFieldDefinition("VerticalSyncRate", "Sample.Foundation.Rational"),
                WinRTFieldDefinition("VerticalSyncsPerPresentation", "Int32"),
            ),
            layout = WinRTTypeLayout(kind = WinRTTypeLayoutKind.Sequential),
        )

        val types = modelOf(WinRTNamespace("Sample.Foundation", listOf(presentationRate, rational))).normalized().namespaces.single().types.associateBy(WinRTTypeDefinition::name)

        assertEquals(8, types.getValue("Rational").abiSize)
        assertEquals(4, types.getValue("Rational").abiAlignment)
        assertEquals(12, types.getValue("PresentationRate").abiSize)
        assertEquals(4, types.getValue("PresentationRate").abiAlignment)
        assertEquals(listOf(8, 4), types.getValue("PresentationRate").fields.map(WinRTFieldDefinition::abiSize))
        assertTrue(types.getValue("PresentationRate").isBlittable)
    }

    @Test
    fun preserves_declared_type_order() {
        val namespace = namespaceOf("Windows.Foundation",
            WinRTTypeDefinition(namespace = "Windows.Foundation", name = "IStringable"),
            WinRTTypeDefinition(namespace = "Windows.Foundation", name = "Uri"),
        )

        assertEquals(listOf("IStringable", "Uri"), namespace.types.map { it.name })
    }

    @Test
    fun property_readonly_uses_setter_accessor_identity() {
        val namedSetter = WinRTPropertyDefinition("Title", "String", setterMethodName = "put_Title")
        val rowIdSetter = WinRTPropertyDefinition("Subtitle", "String", setterMethodRowId = 42)
        val getterOnly = WinRTPropertyDefinition("Name", "String", getterMethodName = "get_Name")

        assertEquals(false, namedSetter.isReadOnly)
        assertEquals(false, rowIdSetter.isReadOnly)
        assertEquals(true, getterOnly.isReadOnly)
    }

    @Test
    fun xaml_style_core_properties_use_cswinrt_aligned_nullability() {
        val types = listOf(
            WinRTTypeDefinition("Microsoft.UI.Xaml", "IDependencyProperty", WinRTTypeKind.Interface),
            WinRTTypeDefinition("Microsoft.UI.Xaml", "DependencyProperty", WinRTTypeKind.RuntimeClass,
                defaultInterfaceName = "Microsoft.UI.Xaml.IDependencyProperty",
                implementedInterfaces = listOf(
                    WinRTInterfaceImplementationDefinition("Microsoft.UI.Xaml.IDependencyProperty", isDefault = true),
                ),
            ),
            WinRTTypeDefinition("Microsoft.UI.Xaml.Controls", "Button", WinRTTypeKind.RuntimeClass),
            WinRTTypeDefinition("Microsoft.UI.Xaml", "ISetterBaseCollection", WinRTTypeKind.Interface),
            WinRTTypeDefinition("Microsoft.UI.Xaml", "SetterBaseCollection", WinRTTypeKind.RuntimeClass,
                defaultInterfaceName = "Microsoft.UI.Xaml.ISetterBaseCollection",
                implementedInterfaces = listOf(
                    WinRTInterfaceImplementationDefinition("Microsoft.UI.Xaml.ISetterBaseCollection", isDefault = true),
                ),
            ),
            WinRTTypeDefinition("Microsoft.UI.Xaml", "IStyle", WinRTTypeKind.Interface),
            WinRTTypeDefinition("Microsoft.UI.Xaml", "Style", WinRTTypeKind.RuntimeClass,
                defaultInterfaceName = "Microsoft.UI.Xaml.IStyle",
                implementedInterfaces = listOf(
                    WinRTInterfaceImplementationDefinition("Microsoft.UI.Xaml.IStyle", isDefault = true),
                ),
            ),
            WinRTTypeDefinition("Microsoft.UI.Xaml", "IResourceDictionary", WinRTTypeKind.Interface),
            WinRTTypeDefinition("Microsoft.UI.Xaml", "ResourceDictionary", WinRTTypeKind.RuntimeClass,
                defaultInterfaceName = "Microsoft.UI.Xaml.IResourceDictionary",
                implementedInterfaces = listOf(
                    WinRTInterfaceImplementationDefinition("Microsoft.UI.Xaml.IResourceDictionary", isDefault = true),
                ),
            ),
        ).associateBy(WinRTTypeDefinition::qualifiedName)
        val dependencyProperty = WinRTPropertyDefinition("BackgroundProperty", "Microsoft.UI.Xaml.DependencyProperty",
            getterMethodRowId = 6,
        )
        val settersProperty = WinRTPropertyDefinition("Setters", "Microsoft.UI.Xaml.SetterBaseCollection",
            getterMethodRowId = 7,
        )
        val basedOnProperty = WinRTPropertyDefinition("BasedOn", "Microsoft.UI.Xaml.Style",
            getterMethodRowId = 8,
            setterMethodRowId = 9,
        )
        val resourcesProperty = WinRTPropertyDefinition("Resources", "Microsoft.UI.Xaml.ResourceDictionary",
            getterMethodRowId = 10,
            setterMethodRowId = 11,
        )

        assertEquals(
            "Microsoft.UI.Xaml.DependencyProperty?",
            dependencyProperty.projectedPropertyTypeName("Microsoft.UI.Xaml.Controls.IControlStatics", types),
        )
        assertEquals(
            "Microsoft.UI.Xaml.SetterBaseCollection?",
            settersProperty.projectedPropertyTypeName("Microsoft.UI.Xaml.IStyle", types),
        )
        assertEquals(
            "Microsoft.UI.Xaml.Style?",
            basedOnProperty.projectedPropertyTypeName("Microsoft.UI.Xaml.IStyle", types),
        )
        assertEquals(
            "Microsoft.UI.Xaml.ResourceDictionary?",
            resourcesProperty.projectedPropertyTypeName("Microsoft.UI.Xaml.IApplication", types),
        )
    }

    @Test
    fun interface_signature_new_properties_use_accessor_identity() {
        val type = WinRTTypeDefinition("Sample.Foundation", "IWidget2", WinRTTypeKind.Interface,
            properties = listOf(
                WinRTPropertyDefinition("Title", "String",
                    getterMethodRowId = 6,
                    setterMethodRowId = 7,
                ),
                WinRTPropertyDefinition("Subtitle", "String", setterMethodRowId = 8),
            ),
        )

        val descriptor = modelOf(WinRTNamespace("Sample.Foundation", types = listOf(type))).semanticHelpers().interfaceMemberSignatureSetDescriptor(type)

        assertEquals(listOf("Subtitle"), descriptor.newPropertyNames)
    }

    @Test
    fun normalizes_namespace_and_type_order_deterministically() {
        val model = modelOf(
            namespaceOf("Windows.Data.Json",
                WinRTTypeDefinition(namespace = "Windows.Data.Json", name = "JsonValue"),
                WinRTTypeDefinition(namespace = "Windows.Data.Json", name = "JsonArray"),
            ),
            namespaceOf("Windows.Foundation",
                WinRTTypeDefinition(namespace = "Windows.Foundation", name = "Uri"),
                WinRTTypeDefinition(namespace = "Windows.Foundation", name = "IStringable"),
            ),
        )

        val normalized = model.normalized()

        assertEquals(listOf("Windows.Data.Json", "Windows.Foundation"), normalized.namespaces.map { it.name })
        assertEquals(listOf("JsonArray", "JsonValue"), normalized.namespaces[0].types.map { it.name })
        assertEquals(listOf("IStringable", "Uri"), normalized.namespaces[1].types.map { it.name })
    }

    @Test
    fun normalization_rejects_conflicting_non_null_type_iids() {
        val leftIid = Guid("11111111-2222-3333-4444-555555555555")
        val rightIid = Guid("aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee")
        val model = metadataModelWithDuplicateInterfaceIids(leftIid, rightIid)

        val failure = runCatching { model.normalized() }.exceptionOrNull()

        assertTrue(failure is IllegalStateException)
        assertTrue(failure?.message.orEmpty().contains("Sample.Foundation.IWidget"))
        assertTrue(failure?.message.orEmpty().contains(leftIid.toString()))
        assertTrue(failure?.message.orEmpty().contains(rightIid.toString()))
    }

    @Test
    fun normalization_preserves_the_known_iid_when_merging_interfaces() {
        val expected = Guid("11111111-2222-3333-4444-555555555555")
        for (first in listOf(null, expected)) {
            val normalized = metadataModelWithDuplicateInterfaceIids(first, expected).normalized()
            assertEquals("first IID $first", expected, normalized.namespaces.single().types.single().iid)
        }
    }

    @Test
    fun normalization_merges_duplicate_namespaces_types_and_methods_deterministically() {
        val model = modelOf(
            namespaceOf("Sample.Foundation",
                WinRTTypeDefinition("Sample.Foundation", "Widget", WinRTTypeKind.Unknown,
                    baseTypeName = " System.Object ",
                    isProjectionInternal = true,
                    isSealedType = true,
                    implementedInterfaces = listOf(
                        WinRTInterfaceImplementationDefinition(" Sample.Foundation.IWidget ", isProtected = true),
                    ),
                    genericParameterCount = 1,
                    activation = WinRTActivationShape(
                        isActivatable = true,
                        activatableFactoryInterfaceName = " Sample.Foundation.IWidgetFactory ",
                        staticInterfaceNames = listOf(" Sample.Foundation.IWidgetStatics "),
                    ),
                    methods = listOf(
                        WinRTMethodDefinition("zeta", "Unit",
                            parameters = listOf(WinRTParameterDefinition(" value ", " String ", WinRTParameterDirection.Ref)),
                            methodRowId = 20,
                        ),
                    ),
                    properties = listOf(
                        WinRTPropertyDefinition(" Name ", " String ",
                            getterMethodName = " get_Name ",
                            getterMethodRowId = 30,
                        ),
                    ),
                    events = listOf(
                        WinRTEventDefinition(
                            name = " Changed ",
                            delegateTypeName = " Sample.Foundation.WidgetHandler ",
                            addMethodName = " add_Changed ",
                            addMethodRowId = 40,
                        ),
                    ),
                ),
            ),
            namespaceOf("Sample.Foundation",
                WinRTTypeDefinition("Sample.Foundation", "Widget", WinRTTypeKind.RuntimeClass,
                    isAttributeType = true,
                    isStaticType = true,
                    defaultInterfaceName = " Sample.Foundation.IWidget ",
                    implementedInterfaces = listOf(
                        WinRTInterfaceImplementationDefinition("Sample.Foundation.IWidget", isDefault = true),
                    ),
                    genericParameterCount = 1,
                    activation = WinRTActivationShape(
                        staticInterfaceNames = listOf("Sample.Foundation.IWidgetStatics"),
                        composableFactoryInterfaceName = " Sample.Foundation.IWidgetFactory ",
                    ),
                    methods = listOf(
                        WinRTMethodDefinition("alpha", "Unit", methodRowId = 10),
                        WinRTMethodDefinition("zeta", "Unit",
                            parameters = listOf(WinRTParameterDefinition("value", "String", WinRTParameterDirection.Ref)),
                            methodRowId = 20,
                        ),
                    ),
                    properties = listOf(
                        WinRTPropertyDefinition("Name", "String",
                            getterMethodName = "get_Name",
                            getterMethodRowId = 30,
                        ),
                        WinRTPropertyDefinition("Value", "Int",
                            getterMethodName = "get_Value",
                            setterMethodName = "set_Value",
                            getterMethodRowId = 31,
                            setterMethodRowId = 32,
                        ),
                    ),
                    events = listOf(
                        WinRTEventDefinition(
                            name = "Changed",
                            delegateTypeName = "Sample.Foundation.WidgetHandler",
                            removeMethodName = "remove_Changed",
                            removeMethodRowId = 41,
                        ),
                    ),
                ),
            ),
        )

        val normalized = model.normalized()

        assertEquals(listOf("Sample.Foundation"), normalized.namespaces.map { it.name })
        val widget = normalized.namespaces.single().types.single()
        assertEquals(WinRTTypeKind.RuntimeClass, widget.kind)
        assertEquals("System.Object", widget.baseTypeName)
        assertEquals(true, widget.isProjectionInternal)
        assertEquals(true, widget.isAttributeType)
        assertEquals(true, widget.isStaticType)
        assertEquals(true, widget.isSealedType)
        assertEquals("Sample.Foundation.IWidget", widget.defaultInterfaceName)
        assertEquals(listOf("Sample.Foundation.IWidget"), widget.implementedInterfaces.map { it.interfaceName })
        assertEquals(listOf(true), widget.implementedInterfaces.map { it.isDefault })
        assertEquals(1, widget.genericParameterCount)
        assertEquals(true, widget.activation.isActivatable)
        assertEquals("Sample.Foundation.IWidgetFactory", widget.activation.activatableFactoryInterfaceName)
        assertEquals(listOf("Sample.Foundation.IWidgetStatics"), widget.activation.staticInterfaceNames)
        assertEquals("Sample.Foundation.IWidgetFactory", widget.activation.composableFactoryInterfaceName)
        assertEquals(listOf("alpha", "zeta"), widget.methods.map { it.name })
        assertEquals(listOf(10, 20), widget.methods.map { it.methodRowId })
        assertEquals(listOf("value"), widget.methods.last().parameters.map { it.name })
        assertEquals(listOf("String"), widget.methods.last().parameters.map { it.typeName })
        assertEquals(listOf(WinRTParameterDirection.Ref), widget.methods.last().parameters.map { it.direction })
        assertEquals(listOf("Name", "Value"), widget.properties.map { it.name })
        assertEquals(listOf(true, false), widget.properties.map { it.isReadOnly })
        assertEquals(listOf("get_Name", "get_Value"), widget.properties.map { it.getterMethodName })
        assertEquals(listOf(null, "set_Value"), widget.properties.map { it.setterMethodName })
        assertEquals(listOf(30, 31), widget.properties.map { it.getterMethodRowId })
        assertEquals(listOf(null, 32), widget.properties.map { it.setterMethodRowId })
        assertEquals(listOf("Changed"), widget.events.map { it.name })
        assertEquals(listOf("Sample.Foundation.WidgetHandler"), widget.events.map { it.delegateTypeName })
        assertEquals(listOf("add_Changed"), widget.events.map { it.addMethodName })
        assertEquals(listOf("remove_Changed"), widget.events.map { it.removeMethodName })
        assertEquals(listOf(40), widget.events.map { it.addMethodRowId })
        assertEquals(listOf(41), widget.events.map { it.removeMethodRowId })
    }

    @Test
    fun normalization_preserves_enum_underlying_type_and_members() {
        val model = modelOf(
            namespaceOf("Sample.Foundation",
                WinRTTypeDefinition("Sample.Foundation", "Status", WinRTTypeKind.Enum,
                    enumUnderlyingType = WinRTIntegralType.Int32,
                    enumMembers = listOf(WinRTEnumMemberDefinition(" Active ", 1u)),
                ),
            ),
            namespaceOf("Sample.Foundation",
                WinRTTypeDefinition("Sample.Foundation", "Status", WinRTTypeKind.Enum,
                    enumUnderlyingType = WinRTIntegralType.Int32,
                    enumMembers = listOf(
                        WinRTEnumMemberDefinition("None", 0u),
                        WinRTEnumMemberDefinition("Active", 1u),
                    ),
                ),
            ),
        )

        val status = model.normalized().namespaces.single().types.single()

        assertEquals(WinRTIntegralType.Int32, status.enumUnderlyingType)
        assertEquals(
            listOf(WinRTEnumMemberDefinition("Active", 1u), WinRTEnumMemberDefinition("None", 0u)),
            status.enumMembers,
        )
    }

    @Test
    fun structured_type_refs_canonicalize_generic_and_array_shapes() {
        val type = WinRTTypeDefinition(
            namespace = "Sample.Foundation",
            name = "WidgetHolder",
            baseTypeName = " Sample.Foundation.IBox< Array< String > > ",
            defaultInterfaceName = " Sample.Foundation.IBox< Sample.Foundation.IBox<Int> > ",
            activation = WinRTActivationShape(
                activatableFactoryInterfaceName = " Sample.Foundation.IWidgetFactory ",
                staticInterfaceNames = listOf(" Sample.Foundation.IWidgetStatics ", "Sample.Foundation.IBox< String >"),
            ),
            methods = listOf(
                WinRTMethodDefinition("Transform", " Sample.Foundation.IBox<Array<T0>> ",
                    parameters = listOf(
                        WinRTParameterDefinition("input", " Sample.Foundation.IBox<T0> "),
                        WinRTParameterDefinition("state", " Sample.Foundation.IBox<Sample.Foundation.IBox<String>> ", WinRTParameterDirection.Ref),
                    ),
                ),
            ),
            properties = listOf(WinRTPropertyDefinition("PrimaryBox", " Sample.Foundation.IBox< String > ")),
            events = listOf(
                WinRTEventDefinition(
                    name = "Changed",
                    delegateTypeName = " Sample.Foundation.IHandler< Array<String> > ",
                ),
            ),
        ).normalized()

        assertEquals("Sample.Foundation.IBox<Array<String>>", type.baseTypeName)
        assertEquals(WinRTTypeRefKind.Named, type.baseType?.kind)
        assertEquals("Sample.Foundation.IBox", type.baseType?.qualifiedName)
        assertEquals("Array<String>", type.baseType?.typeArguments?.single()?.typeName)
        assertEquals(WinRTTypeRefKind.Array, type.baseType?.typeArguments?.single()?.kind)

        assertEquals("Sample.Foundation.IWidgetFactory", type.activation.activatableFactoryInterfaceName)
        assertEquals(
            listOf("Sample.Foundation.IBox<String>", "Sample.Foundation.IWidgetStatics"),
            type.activation.staticInterfaceNames,
        )
        assertEquals(
            listOf("Sample.Foundation.IBox<String>", "Sample.Foundation.IWidgetStatics"),
            type.activation.staticInterfaces.map { it.typeName },
        )

        val method = type.methods.single()
        assertEquals("Sample.Foundation.IBox<Array<T0>>", method.returnTypeName)
        assertEquals("Sample.Foundation.IBox", method.returnType.qualifiedName)
        assertEquals(WinRTTypeRefKind.Array, method.returnType.typeArguments.single().kind)
        assertEquals("T0", method.returnType.typeArguments.single().elementType?.typeName)
        assertEquals("Sample.Foundation.IBox<T0>", method.parameters.first().typeName)
        assertEquals(WinRTTypeRefKind.GenericTypeParameter, method.parameters.first().type.typeArguments.single().kind)
        assertEquals("Sample.Foundation.IBox<Sample.Foundation.IBox<String>>", method.parameters.last().typeName)
        assertEquals("String", method.parameters.last().type.typeArguments.single().typeArguments.single().typeName)

        val property = type.properties.single()
        assertEquals("Sample.Foundation.IBox<String>", property.typeName)
        assertEquals("String", property.type.typeArguments.single().typeName)

        val event = type.events.single()
        assertEquals("Sample.Foundation.IHandler<Array<String>>", event.delegateTypeName)
        assertEquals(WinRTTypeRefKind.Array, event.delegateType.typeArguments.single().kind)
        assertEquals("String", event.delegateType.typeArguments.single().elementType?.typeName)
    }

    @Test
    fun abi_resolver_exposes_generator_facing_type_and_parameter_categories() {
        val model = modelIn("Sample.Foundation",
            WinRTTypeDefinition("Sample.Foundation", "IWidget", WinRTTypeKind.Interface),
            WinRTTypeDefinition("Sample.Foundation", "Widget", WinRTTypeKind.RuntimeClass),
            WinRTTypeDefinition("Sample.Foundation", "WidgetHandler", WinRTTypeKind.Delegate),
            WinRTTypeDefinition("Sample.Foundation", "Point", WinRTTypeKind.Struct),
            WinRTTypeDefinition("Sample.Foundation", "Priority", WinRTTypeKind.Enum,
                enumUnderlyingType = WinRTIntegralType.Int32,
            ),
        )

        val resolver = model.abiResolver()
        listOf(
            "Int" to WinRTAbiTypeCategory.Fundamental,
            "String" to WinRTAbiTypeCategory.String,
            "IWidget" to WinRTAbiTypeCategory.Interface,
            "Widget" to WinRTAbiTypeCategory.RuntimeClass,
            "Widget?" to WinRTAbiTypeCategory.RuntimeClass,
            "WidgetHandler" to WinRTAbiTypeCategory.Delegate,
            "Point" to WinRTAbiTypeCategory.Struct,
            "Priority" to WinRTAbiTypeCategory.Enum,
        ).forEach { (name, category) ->
            val type = resolver.resolveType(WinRTTypeRef.fromDisplayName(name), "Sample.Foundation")
            assertEquals(name, category, type.category)
        }
        assertEquals(
            WinRTIntegralType.Int32,
            resolver.resolveType(WinRTTypeRef.fromDisplayName("Priority"), "Sample.Foundation").enumUnderlyingType,
        )
        assertEquals(
            WinRTAbiTypeCategory.GenericTypeParameter,
            resolver.resolveType(WinRTTypeRef.fromDisplayName("T0"), "Sample.Foundation").category,
        )
        val arrayDescriptor = resolver.resolveType(WinRTTypeRef.fromDisplayName("Array<WidgetHandler>"), "Sample.Foundation")
        assertEquals(WinRTAbiTypeCategory.Array, arrayDescriptor.category)
        assertEquals(WinRTAbiTypeCategory.Delegate, arrayDescriptor.elementType?.category)

        val abiMethod = resolver.resolveMethod(
            WinRTMethodDefinition("Project", "Array<Widget>",
                parameters = listOf(
                    WinRTParameterDefinition("count", "Int"),
                    WinRTParameterDefinition("name", "String"),
                    WinRTParameterDefinition("widget", "IWidget"),
                    WinRTParameterDefinition("callback", "WidgetHandler"),
                    WinRTParameterDefinition("priority", "Priority"),
                    WinRTParameterDefinition("location", "Point"),
                    WinRTParameterDefinition("genericValue", "T0"),
                    WinRTParameterDefinition("passValues", "Array<Int>", isInParameter = true),
                    WinRTParameterDefinition("filledValues", "Array<Int>",
                        direction = WinRTParameterDirection.Out,
                        isOutParameter = true,
                    ),
                    WinRTParameterDefinition("receivedValues", "Array<Int>",
                        direction = WinRTParameterDirection.Out,
                        typeIsByRef = true,
                        isOutParameter = true,
                    ),
                ),
            ),
            currentNamespace = "Sample.Foundation",
        )

        assertEquals(WinRTAbiTypeCategory.Array, abiMethod.returnType.category)
        assertEquals(WinRTAbiTypeCategory.RuntimeClass, abiMethod.returnType.elementType?.category)
        assertEquals(
            listOf(
                WinRTAbiTypeCategory.Fundamental,
                WinRTAbiTypeCategory.String,
                WinRTAbiTypeCategory.Interface,
                WinRTAbiTypeCategory.Delegate,
                WinRTAbiTypeCategory.Enum,
                WinRTAbiTypeCategory.Struct,
                WinRTAbiTypeCategory.GenericTypeParameter,
                WinRTAbiTypeCategory.Array,
                WinRTAbiTypeCategory.Array,
                WinRTAbiTypeCategory.Array,
            ),
            abiMethod.parameters.map { it.type.category },
        )
        assertEquals(
            listOf(
                WinRTAbiParameterCategory.In,
                WinRTAbiParameterCategory.In,
                WinRTAbiParameterCategory.In,
                WinRTAbiParameterCategory.In,
                WinRTAbiParameterCategory.In,
                WinRTAbiParameterCategory.In,
                WinRTAbiParameterCategory.In,
                WinRTAbiParameterCategory.PassArray,
                WinRTAbiParameterCategory.FillArray,
                WinRTAbiParameterCategory.ReceiveArray,
            ),
            abiMethod.parameters.map { it.category },
        )
    }

    @Test
    fun type_classifier_converges_mapped_types_special_shapes_and_projection_categories() {
        val model = modelOf(
            namespaceOf("Windows.Foundation",
                WinRTTypeDefinition("Windows.Foundation", "IReference", WinRTTypeKind.Interface, genericParameterCount = 1),
            ),
            namespaceOf("Windows.Foundation.Collections",
                WinRTTypeDefinition("Windows.Foundation.Collections", "IVector", WinRTTypeKind.Interface, genericParameterCount = 1),
            ),
            namespaceOf("Microsoft.UI.Xaml.Interop",
                WinRTTypeDefinition("Microsoft.UI.Xaml.Interop", "IBindableVectorView", WinRTTypeKind.Interface),
                WinRTTypeDefinition("Microsoft.UI.Xaml.Interop", "IBindableVector", WinRTTypeKind.Interface),
            ),
            namespaceOf("Sample.Foundation",
                WinRTTypeDefinition("Sample.Foundation", "UniversalApiContract", WinRTTypeKind.Struct,
                    isApiContract = true,
                    isBlittable = true,
                ),
                WinRTTypeDefinition("Sample.Foundation", "WidgetAttribute", WinRTTypeKind.RuntimeClass,
                    isAttributeType = true,
                    isProjectionInternal = true,
                ),
                WinRTTypeDefinition("Sample.Foundation", "IWidget", WinRTTypeKind.Interface),
                WinRTTypeDefinition("Sample.Foundation", "Widget", WinRTTypeKind.RuntimeClass),
                WinRTTypeDefinition("Sample.Foundation", "WidgetHandler", WinRTTypeKind.Delegate),
                WinRTTypeDefinition("Sample.Foundation", "Point", WinRTTypeKind.Struct, isBlittable = true),
                WinRTTypeDefinition("Sample.Foundation", "Priority", WinRTTypeKind.Enum,
                    enumUnderlyingType = WinRTIntegralType.Int32,
                ),
            ),
        )

        val classifier = model.typeClassifier()
        assertEquals(
            listOf("IBindableIterable", "IBindableVector", "IBindableVectorView", "INotifyCollectionChanged", "NotifyCollectionChangedAction", "NotifyCollectionChangedEventArgs", "NotifyCollectionChangedEventHandler"),
            classifier.mappedTypesInNamespace("Microsoft.UI.Xaml.Interop").map { it.abiName },
        )
        assertEquals(
            "System.Collections.IList",
            classifier.mappedType("Microsoft.UI.Xaml.Interop", "IBindableVector")?.mappedQualifiedName,
        )

        val vector = classifier.classify(
            WinRTTypeRef.fromDisplayName("Windows.Foundation.Collections.IVector<String>"),
            "Sample.Foundation",
        )
        assertEquals(WinRTProjectionCategory.Interface, vector.projectionCategory)
        assertEquals(WinRTAbiTypeCategory.Interface, vector.abiCategory)
        assertEquals("Windows.Foundation.Collections.IVector", vector.mappedType?.abiQualifiedName)
        assertEquals("System.Collections.Generic.IList`1", vector.mappedType?.mappedQualifiedName)
        assertEquals(true, vector.requiresMarshaling)
        assertEquals(true, vector.hasCustomMembersOutput)
        assertEquals(WinRTSpecialTypeFamily.Collection, vector.specialType?.family)
        assertEquals(WinRTCollectionInterfaceKind.Vector, (vector.specialType as WinRTCollectionTypeDescriptor).kind)

        val bindable = classifier.classify(
            WinRTTypeRef.fromDisplayName("Microsoft.UI.Xaml.Interop.IBindableVector"),
            "Sample.Foundation",
        )
        assertEquals("System.Collections.IList", bindable.mappedType?.mappedQualifiedName)

        val bindableView = classifier.classify(
            WinRTTypeRef.fromDisplayName("Microsoft.UI.Xaml.Interop.IBindableVectorView"),
            "Sample.Foundation",
        )
        assertEquals("System.Collections.IList", bindableView.mappedType?.mappedQualifiedName)
        assertEquals(WinRTSpecialTypeFamily.BindableCollection, bindableView.specialType?.family)
        assertEquals(WinRTBindableCollectionKind.VectorView, (bindableView.specialType as WinRTBindableCollectionTypeDescriptor).kind)
        assertEquals(true, bindable.requiresMarshaling)
        assertEquals(true, bindable.hasCustomMembersOutput)
        assertEquals(true, bindable.isXamlAlias)
        assertEquals(WinRTSpecialTypeFamily.BindableCollection, bindable.specialType?.family)

        val reference = classifier.classify(
            WinRTTypeRef.fromDisplayName("Windows.Foundation.IReference<Int>"),
            "Sample.Foundation",
        )
        assertEquals("System.Nullable", reference.mappedType?.mappedQualifiedName)
        assertEquals(true, reference.requiresMarshaling)
        assertEquals(WinRTSpecialTypeFamily.Reference, reference.specialType?.family)
        assertEquals(WinRTReferenceInterfaceKind.Reference, (reference.specialType as WinRTReferenceTypeDescriptor).kind)

        val xamlHelper = classifier.classify(
            WinRTTypeRef.fromDisplayName("Microsoft.UI.Xaml.GridLengthHelper"),
            "Sample.Foundation",
        )
        assertEquals(true, xamlHelper.isMappedType)
        assertEquals(null, xamlHelper.mappedType?.mappedQualifiedName)
        assertEquals(true, xamlHelper.isXamlAlias)

        val apiContract = classifier.classify(WinRTTypeRef.fromDisplayName("UniversalApiContract"), "Sample.Foundation")
        assertEquals(WinRTProjectionCategory.ApiContract, apiContract.projectionCategory)
        assertEquals(WinRTAbiTypeCategory.Struct, apiContract.abiCategory)
        assertEquals(true, apiContract.isApiContract)
        assertEquals(true, apiContract.isBlittable)

        val attribute = classifier.classify(WinRTTypeRef.fromDisplayName("WidgetAttribute"), "Sample.Foundation")
        assertEquals(WinRTProjectionCategory.Attribute, attribute.projectionCategory)
        assertEquals(WinRTAbiTypeCategory.RuntimeClass, attribute.abiCategory)
        assertEquals(true, attribute.isAttributeType)
        assertEquals(true, attribute.isProjectionInternal)

        assertEquals(
            WinRTProjectionCategory.Fundamental,
            classifier.classify(WinRTTypeRef.fromDisplayName("Int"), "Sample.Foundation").projectionCategory,
        )
        listOf("System.Int32", "Int8", "Single").forEach { fundamentalTypeName ->
            assertEquals(
                WinRTProjectionCategory.Fundamental,
                classifier.classify(WinRTTypeRef.fromDisplayName(fundamentalTypeName), "Sample.Foundation").projectionCategory,
            )
        }
        listOf("String", "System.String").forEach { stringTypeName ->
            assertEquals(
                WinRTProjectionCategory.String,
                classifier.classify(WinRTTypeRef.fromDisplayName(stringTypeName), "Sample.Foundation").projectionCategory,
            )
        }
        assertTrue(isWinRTVoidTypeName("System.Void"))
        listOf("Unit", "Void", "System.Void").forEach { voidTypeName ->
            assertEquals(
                WinRTProjectionCategory.Unit,
                classifier.classify(WinRTTypeRef.fromDisplayName(voidTypeName), "Sample.Foundation").projectionCategory,
            )
        }
        assertTrue(isWinRTGuidTypeName("System.Guid"))
        listOf("Guid", "System.Guid").forEach { guidTypeName ->
            assertEquals(
                WinRTProjectionCategory.Guid,
                classifier.classify(WinRTTypeRef.fromDisplayName(guidTypeName), "Sample.Foundation").projectionCategory,
            )
        }
        assertTrue(isWinRTTypeTypeName("System.Type"))
        listOf("Type", "System.Type").forEach { typeTypeName ->
            assertEquals(
                WinRTProjectionCategory.Type,
                classifier.classify(WinRTTypeRef.fromDisplayName(typeTypeName), "Sample.Foundation").projectionCategory,
            )
        }
        assertTrue(isWinRTObjectTypeName("Any"))
        assertEquals(
            WinRTProjectionCategory.Object,
            classifier.classify(WinRTTypeRef.fromDisplayName("Object"), "Sample.Foundation").projectionCategory,
        )
        mapOf(
            "System.Enum" to Triple(WinRTTypeKind.Enum, WinRTProjectionCategory.Enum, WinRTAbiTypeCategory.Enum),
            "System.ValueType" to Triple(WinRTTypeKind.Struct, WinRTProjectionCategory.Struct, WinRTAbiTypeCategory.Struct),
            "System.MulticastDelegate" to Triple(WinRTTypeKind.Delegate, WinRTProjectionCategory.Delegate, WinRTAbiTypeCategory.Delegate),
        ).forEach { (systemBaseTypeName, categories) ->
            val (typeKind, projectionCategory, abiCategory) = categories
            val descriptor = classifier.classify(WinRTTypeRef.fromDisplayName(systemBaseTypeName), "Sample.Foundation")
            assertEquals(typeKind, winRTTypeKindForSystemBaseTypeName(systemBaseTypeName))
            assertEquals(projectionCategory, descriptor.projectionCategory)
            assertEquals(abiCategory, descriptor.abiCategory)
        }
        assertEquals(
            WinRTProjectionCategory.Enum,
            classifier.classify(WinRTTypeRef.fromDisplayName("Priority"), "Sample.Foundation").projectionCategory,
        )
        assertEquals(
            WinRTProjectionCategory.Struct,
            classifier.classify(WinRTTypeRef.fromDisplayName("Point"), "Sample.Foundation").projectionCategory,
        )
        assertEquals(
            WinRTProjectionCategory.Interface,
            classifier.classify(WinRTTypeRef.fromDisplayName("IWidget"), "Sample.Foundation").projectionCategory,
        )
        assertEquals(
            WinRTProjectionCategory.Delegate,
            classifier.classify(WinRTTypeRef.fromDisplayName("WidgetHandler"), "Sample.Foundation").projectionCategory,
        )
        assertEquals(
            WinRTProjectionCategory.RuntimeClass,
            classifier.classify(WinRTTypeRef.fromDisplayName("Widget"), "Sample.Foundation").projectionCategory,
        )
    }

    @Test
    fun metadata_validator_reports_projection_blocking_diagnostics_before_generator_emission() {
        val model = modelIn("Sample.Foundation",
            WinRTTypeDefinition("Sample.Foundation", "IWidget", WinRTTypeKind.Interface,
                methods = listOf(
                    WinRTMethodDefinition("Transform", "M0",
                        parameters = listOf(WinRTParameterDefinition("missing", "Missing.Foundation.IMissing")),
                        returnParameterAttributes = listOf(
                            WinRTCustomAttributeDefinition(
                                typeName = "Missing.Foundation.ReturnAttribute",
                                fixedArguments = listOf(WinRTCustomAttributeValue.NullValue),
                            ),
                        ),
                    ),
                ),
                properties = listOf(
                    WinRTPropertyDefinition("BrokenProperty", "Missing.Foundation.Value",
                        hasValidAccessors = false,
                    ),
                ),
                events = listOf(
                    WinRTEventDefinition(
                        name = "BrokenEvent",
                        delegateTypeName = "Missing.Foundation.Handler",
                        hasValidAccessors = false,
                    ),
                ),
                customAttributes = listOf(
                    WinRTCustomAttributeDefinition(
                        typeName = "Missing.Foundation.TypeAttribute",
                        fixedArguments = listOf(
                            WinRTCustomAttributeValue.TypeValue("Missing.Foundation.TypeArgument"),
                            WinRTCustomAttributeValue.EnumValue("Missing.Foundation.Mode", 1),
                        ),
                    ),
                ),
            ),
            WinRTTypeDefinition("Sample.Foundation", "Widget", WinRTTypeKind.RuntimeClass,
                activation = WinRTActivationShape(
                    isActivatable = true,
                    activatableFactoryInterfaceName = "Sample.Foundation.IWidgetFactory",
                ),
                methods = listOf(
                    WinRTMethodDefinition(name = "DoWork", returnTypeName = "Unit"),
                    WinRTMethodDefinition(name = "Create", returnTypeName = "Unit", isStatic = true),
                ),
            ),
        )

        val report = model.validateForProjection(
            WinRTMetadataValidationOptions(validateCustomAttributeTypeReferences = true),
        )
        val codes = report.errors.map(WinRTMetadataDiagnostic::code).toSet()

        assertTrue(report.hasErrors)
        assertTrue(WinRTMetadataDiagnosticCode.MissingInterfaceIid in codes)
        assertTrue(WinRTMetadataDiagnosticCode.UnresolvedTypeReference in codes)
        assertTrue(WinRTMetadataDiagnosticCode.InvalidPropertyAccessors in codes)
        assertTrue(WinRTMetadataDiagnosticCode.InvalidEventAccessors in codes)
        assertTrue(WinRTMetadataDiagnosticCode.UnknownCustomAttributeBlob in codes)
        assertTrue(WinRTMetadataDiagnosticCode.MissingRuntimeClassDefaultInterface in codes)
        assertTrue(WinRTMetadataDiagnosticCode.MissingRuntimeClassStaticInterface in codes)
        assertTrue(WinRTMetadataDiagnosticCode.MissingActivationFactoryMetadata in codes)

        val error = runCatching {
            model.requireValidForProjection(
                WinRTMetadataValidationOptions(validateCustomAttributeTypeReferences = true),
            )
        }.exceptionOrNull()
        assertTrue(error is WinRTMetadataDiagnosticException)
        assertTrue(error?.message?.contains("Sample.Foundation.IWidget.Transform") == true)
    }

    @Test
    fun metadata_validator_rejects_events_without_add_remove_accessor_pair() {
        val model = modelIn("Sample.Foundation",
            WinRTTypeDefinition("Sample.Foundation", "EventHandlerCallback", WinRTTypeKind.Delegate,
                iid = Guid("11111111-2222-3333-4444-555555555569"),
                methods = listOf(
                    WinRTMethodDefinition("Invoke", "Unit",
                        parameters = listOf(
                            WinRTParameterDefinition("sender", "Object"),
                            WinRTParameterDefinition("args", "Object"),
                        ),
                    ),
                ),
            ),
            WinRTTypeDefinition("Sample.Foundation", "IWidget", WinRTTypeKind.Interface,
                iid = Guid("11111111-2222-3333-4444-555555555570"),
                events = listOf(
                    WinRTEventDefinition(
                        name = "Changed",
                        delegateTypeName = "Sample.Foundation.EventHandlerCallback",
                        addMethodName = "add_Changed",
                    ),
                ),
            ),
        )

        val report = model.validateForProjection()

        assertTrue(report.hasErrors)
        assertTrue(report.errors.any { diagnostic ->
            diagnostic.code == WinRTMetadataDiagnosticCode.InvalidEventAccessors &&
                diagnostic.typeName == "Sample.Foundation.IWidget" &&
                diagnostic.memberName == "Changed"
        })
    }

    @Test
    fun metadata_validator_rejects_properties_without_getter_or_setter_accessor() {
        val model = modelIn("Sample.Foundation",
            WinRTTypeDefinition("Sample.Foundation", "IWidget", WinRTTypeKind.Interface,
                iid = Guid("11111111-2222-3333-4444-555555555571"),
                properties = listOf(WinRTPropertyDefinition("Title", "String")),
            ),
        )

        val report = model.validateForProjection()

        assertTrue(report.hasErrors)
        assertTrue(report.errors.any { diagnostic ->
            diagnostic.code == WinRTMetadataDiagnosticCode.InvalidPropertyAccessors &&
                diagnostic.typeName == "Sample.Foundation.IWidget" &&
                diagnostic.memberName == "Title"
        })
    }

    @Test
    fun closure_resolver_materializes_default_precedence_and_generic_interface_closure() {
        val model = modelIn("Sample.Foundation",
            WinRTTypeDefinition("Sample.Foundation", "IIterable", WinRTTypeKind.Interface, genericParameterCount = 1),
            WinRTTypeDefinition("Sample.Foundation", "IVector", WinRTTypeKind.Interface,
                genericParameterCount = 1,
                implementedInterfaces = listOf(
                    WinRTInterfaceImplementationDefinition("Sample.Foundation.IIterable<T0>"),
                ),
            ),
            WinRTTypeDefinition("Sample.Foundation", "IWidgetExtra", WinRTTypeKind.Interface,
                implementedInterfaces = listOf(
                    WinRTInterfaceImplementationDefinition("Sample.Foundation.IIterable<Int>"),
                ),
            ),
            WinRTTypeDefinition("Sample.Foundation", "IWidgetOverrides", WinRTTypeKind.Interface,
                isExclusiveTo = true,
                availability = WinRTAvailabilityMetadata(
                    contractVersion = universalContract(0x00030000, "10.0.14393.0"),
                ),
            ),
            WinRTTypeDefinition("Sample.Foundation", "IWidgetLegacy", WinRTTypeKind.Interface,
                isExclusiveTo = true,
                availability = WinRTAvailabilityMetadata(
                    contractVersion = universalContract(0x00020000, "10.0.10586.0"),
                    previousContractVersions = listOf(universalContract(0x00010000)),
                ),
            ),
            WinRTTypeDefinition("Sample.Foundation", "IWidgetStatics", WinRTTypeKind.Interface,
                implementedInterfaces = listOf(
                    WinRTInterfaceImplementationDefinition("Sample.Foundation.IIterable<String>"),
                ),
            ),
            WinRTTypeDefinition("Sample.Foundation", "IWidgetFactory", WinRTTypeKind.Interface),
            WinRTTypeDefinition("Sample.Foundation", "BaseWidget", WinRTTypeKind.RuntimeClass),
            WinRTTypeDefinition("Sample.Foundation", "Widget", WinRTTypeKind.RuntimeClass,
                baseTypeName = "Sample.Foundation.BaseWidget",
                isFastAbi = true,
                gcPressureAmount = 120_000,
                defaultInterfaceName = "Sample.Foundation.IVector<String>",
                implementedInterfaces = listOf(
                    WinRTInterfaceImplementationDefinition("Sample.Foundation.IVector<String>", isDefault = true),
                    WinRTInterfaceImplementationDefinition("Sample.Foundation.IWidgetExtra", isOverridable = true),
                    WinRTInterfaceImplementationDefinition("Sample.Foundation.IWidgetOverrides", isProtected = true),
                    WinRTInterfaceImplementationDefinition("Sample.Foundation.IWidgetLegacy"),
                ),
                activation = WinRTActivationShape(
                    isActivatable = true,
                    activatableFactoryInterfaceName = "Sample.Foundation.IWidgetFactory",
                    staticInterfaceNames = listOf("Sample.Foundation.IWidgetStatics"),
                    composableFactoryInterfaceName = "Sample.Foundation.IWidgetFactory",
                ),
            ),
        )

        val resolver = model.closureResolver()
        val vectorClosure = resolver.resolveInterface(
            WinRTTypeRef.fromDisplayName("Sample.Foundation.IVector<String>"),
            currentNamespace = "Sample.Foundation",
        )
        assertEquals("Sample.Foundation.IVector<String>", vectorClosure.interfaceName)
        assertEquals(listOf("Sample.Foundation.IIterable<String>"), vectorClosure.baseInterfaces.map { it.interfaceName })

        val widget = model.normalized().namespaces.single().types.first { it.name == "Widget" }
        val widgetClosure = resolver.resolveRuntimeClass(widget)
        assertEquals("Sample.Foundation.IVector<String>", widgetClosure.defaultInterfaceName)
        assertEquals(1, widgetClosure.classHierarchyIndex)
        assertEquals(true, widgetClosure.isFastAbi)
        assertEquals(120_000, widgetClosure.gcPressureAmount)
        assertEquals(
            listOf(
                "Sample.Foundation.IVector<String>",
                "Sample.Foundation.IWidgetExtra",
                "Sample.Foundation.IWidgetLegacy",
                "Sample.Foundation.IWidgetOverrides",
            ),
            widgetClosure.instanceInterfaces.map { it.interfaceName },
        )
        assertEquals(
            listOf(
                WinRTRuntimeClassInterfaceKind.Default,
                WinRTRuntimeClassInterfaceKind.Implemented,
                WinRTRuntimeClassInterfaceKind.Implemented,
                WinRTRuntimeClassInterfaceKind.Implemented,
            ),
            widgetClosure.instanceInterfaces.map { it.kind },
        )
        assertEquals(listOf(true, false, false, false), widgetClosure.instanceInterfaces.map { it.isDefault })
        assertEquals(listOf(false, true, false, false), widgetClosure.instanceInterfaces.map { it.isOverridable })
        assertEquals(listOf(false, false, false, true), widgetClosure.instanceInterfaces.map { it.isProtected })
        assertEquals(listOf(false, false, true, true), widgetClosure.instanceInterfaces.map { it.isExclusiveTo })
        assertEquals(
            listOf(
                "Sample.Foundation.IVector<String>",
                "Sample.Foundation.IWidgetLegacy",
                "Sample.Foundation.IWidgetOverrides",
            ),
            widgetClosure.fastAbiInterfaces.map { it.interfaceName },
        )
        assertEquals(
            listOf(
                "Sample.Foundation.IVector<String>",
                "Sample.Foundation.IIterable<String>",
                "Sample.Foundation.IWidgetExtra",
                "Sample.Foundation.IIterable<Int>",
                "Sample.Foundation.IWidgetLegacy",
                "Sample.Foundation.IWidgetOverrides",
            ),
            widgetClosure.instanceInterfaceClosure.map { it.interfaceName },
        )
        assertEquals(true, widgetClosure.activation.isActivatable)
        assertEquals(
            "Sample.Foundation.IWidgetFactory",
            widgetClosure.activation.activatableFactoryInterface?.interfaceName,
        )
        assertEquals(
            listOf("Sample.Foundation.IWidgetStatics"),
            widgetClosure.activation.staticInterfaces.map { it.interfaceName },
        )
        assertEquals(
            listOf("Sample.Foundation.IIterable<String>"),
            widgetClosure.activation.staticInterfaces.single().closure?.baseInterfaces?.map { it.interfaceName },
        )
        assertEquals(
            "Sample.Foundation.IWidgetFactory",
            widgetClosure.activation.composableFactoryInterface?.interfaceName,
        )
    }

    @Test
    fun lookup_index_materializes_canonical_types_member_signatures_and_interface_queries() {
        val model = modelIn("Sample.Foundation",
            WinRTTypeDefinition("Sample.Foundation", "IWidgetBase", WinRTTypeKind.Interface),
            WinRTTypeDefinition("Sample.Foundation", "IWidget", WinRTTypeKind.Interface,
                implementedInterfaces = listOf(WinRTInterfaceImplementationDefinition("Sample.Foundation.IWidgetBase")),
                methods = listOf(
                    WinRTMethodDefinition("Open", "Unit",
                        parameters = listOf(WinRTParameterDefinition("id", "Int")),
                    ),
                    WinRTMethodDefinition("Open", "Unit",
                        parameters = listOf(WinRTParameterDefinition("name", "String")),
                    ),
                ),
                properties = listOf(WinRTPropertyDefinition(name = "Name", typeName = "String")),
                events = listOf(
                    WinRTEventDefinition(name = "Changed", delegateTypeName = "Sample.Foundation.WidgetHandler"),
                ),
            ),
            WinRTTypeDefinition("Sample.Foundation", "IWidgetStatics", WinRTTypeKind.Interface),
            WinRTTypeDefinition("Sample.Foundation", "WidgetHandler", WinRTTypeKind.Delegate),
            WinRTTypeDefinition("Sample.Foundation", "Widget", WinRTTypeKind.RuntimeClass,
                genericParameterCount = 1,
                defaultInterfaceName = "Sample.Foundation.IWidget",
                implementedInterfaces = listOf(
                    WinRTInterfaceImplementationDefinition("Sample.Foundation.IWidget", isDefault = true),
                    WinRTInterfaceImplementationDefinition("Sample.Foundation.IWidgetBase"),
                ),
                activation = WinRTActivationShape(staticInterfaceNames = listOf("Sample.Foundation.IWidgetStatics")),
            ),
        ).normalized()

        val index = model.lookupIndex()
        val canonicalLocal = index.canonicalType("Widget", "Sample.Foundation")
        assertEquals("Sample.Foundation.Widget", canonicalLocal.displayName)
        assertEquals("Sample.Foundation.Widget", canonicalLocal.definitionQualifiedName)
        val canonicalGeneric = index.canonicalType("Widget<String>", "Sample.Foundation")
        assertEquals("Sample.Foundation.Widget<String>", canonicalGeneric.displayName)
        assertEquals("Sample.Foundation.Widget", canonicalGeneric.definitionQualifiedName)

        val widgetLookup = index.typeLookup("Sample.Foundation.Widget")!!
        assertEquals("Sample.Foundation.IWidget", widgetLookup.defaultInterface?.interfaceName)
        assertEquals(
            listOf("Sample.Foundation.IWidget", "Sample.Foundation.IWidgetBase"),
            widgetLookup.declaredInterfaces.map { it.interfaceName },
        )
        assertEquals(true, widgetLookup.declaredInterface("Sample.Foundation.IWidget")?.isDefault)
        assertEquals(
            listOf("Sample.Foundation.IWidget", "Sample.Foundation.IWidgetBase"),
            widgetLookup.runtimeClassClosure?.instanceInterfaceClosure?.map { it.interfaceName },
        )

        val iWidgetLookup = index.typeLookup(WinRTTypeRef.fromDisplayName("IWidget"), "Sample.Foundation")!!
        assertEquals("Sample.Foundation.IWidget", iWidgetLookup.qualifiedTypeName)
        assertEquals(
            listOf("Sample.Foundation.IWidgetBase"),
            iWidgetLookup.interfaceClosure?.baseInterfaces?.map { it.interfaceName },
        )
        assertEquals(2, iWidgetLookup.methodOverloads("Open").size)
        val intOverload = iWidgetLookup.methodOverloads("Open").first { it.parameters.single().typeName == "Int" }
        val intOverloadKey = iWidgetLookup.methodsBySignatureKey.entries.first { it.value == intOverload }.key
        assertEquals(intOverload, iWidgetLookup.method(intOverloadKey))
        assertEquals("Name", iWidgetLookup.property("Name")?.name)
        val propertySignatureKey = iWidgetLookup.propertiesBySignatureKey.keys.single()
        assertEquals("Name", iWidgetLookup.propertyBySignature(propertySignatureKey)?.name)
        assertEquals("Changed", iWidgetLookup.event("Changed")?.name)
        val eventSignatureKey = iWidgetLookup.eventsBySignatureKey.keys.single()
        assertEquals("Changed", iWidgetLookup.eventBySignature(eventSignatureKey)?.name)
    }

    @Test
    fun special_type_resolver_classifies_collection_async_reference_and_event_families() {
        val model = modelOf(
            namespaceOf("Windows.Foundation",
                WinRTTypeDefinition("Windows.Foundation", "IAsyncInfo", WinRTTypeKind.Interface),
                WinRTTypeDefinition("Windows.Foundation", "IAsyncAction", WinRTTypeKind.Interface),
                WinRTTypeDefinition("Windows.Foundation", "IAsyncActionWithProgress", WinRTTypeKind.Interface, genericParameterCount = 1),
                WinRTTypeDefinition("Windows.Foundation", "IAsyncOperation", WinRTTypeKind.Interface, genericParameterCount = 1),
                WinRTTypeDefinition("Windows.Foundation", "IAsyncOperationWithProgress", WinRTTypeKind.Interface, genericParameterCount = 2),
                WinRTTypeDefinition("Windows.Foundation", "IReference", WinRTTypeKind.Interface, genericParameterCount = 1),
                WinRTTypeDefinition("Windows.Foundation", "IReferenceArray", WinRTTypeKind.Interface, genericParameterCount = 1),
                WinRTTypeDefinition("Windows.Foundation", "EventHandler", WinRTTypeKind.Delegate, genericParameterCount = 1),
                WinRTTypeDefinition("Windows.Foundation", "TypedEventHandler", WinRTTypeKind.Delegate, genericParameterCount = 2),
                WinRTTypeDefinition("Windows.Foundation", "AsyncActionProgressHandler", WinRTTypeKind.Delegate, genericParameterCount = 1),
                WinRTTypeDefinition("Windows.Foundation", "AsyncOperationProgressHandler", WinRTTypeKind.Delegate, genericParameterCount = 2),
            ),
            namespaceOf("Windows.Foundation.Collections",
                WinRTTypeDefinition("Windows.Foundation.Collections", "IIterable", WinRTTypeKind.Interface, genericParameterCount = 1),
                WinRTTypeDefinition("Windows.Foundation.Collections", "IIterator", WinRTTypeKind.Interface, genericParameterCount = 1),
                WinRTTypeDefinition("Windows.Foundation.Collections", "IVectorView", WinRTTypeKind.Interface, genericParameterCount = 1),
                WinRTTypeDefinition("Windows.Foundation.Collections", "IVector", WinRTTypeKind.Interface, genericParameterCount = 1),
                WinRTTypeDefinition("Windows.Foundation.Collections", "IMapView", WinRTTypeKind.Interface, genericParameterCount = 2),
                WinRTTypeDefinition("Windows.Foundation.Collections", "IMap", WinRTTypeKind.Interface, genericParameterCount = 2),
                WinRTTypeDefinition("Windows.Foundation.Collections", "IKeyValuePair", WinRTTypeKind.Interface, genericParameterCount = 2),
                WinRTTypeDefinition("Windows.Foundation.Collections", "VectorChangedEventHandler", WinRTTypeKind.Delegate, genericParameterCount = 1),
                WinRTTypeDefinition("Windows.Foundation.Collections", "MapChangedEventHandler", WinRTTypeKind.Delegate, genericParameterCount = 2),
            ),
            namespaceOf("Microsoft.UI.Xaml.Interop",
                WinRTTypeDefinition("Microsoft.UI.Xaml.Interop", "IBindableIterable", WinRTTypeKind.Interface),
                WinRTTypeDefinition("Microsoft.UI.Xaml.Interop", "IBindableVector", WinRTTypeKind.Interface),
                WinRTTypeDefinition("Microsoft.UI.Xaml.Interop", "BindableVectorChangedEventHandler", WinRTTypeKind.Delegate),
                WinRTTypeDefinition("Microsoft.UI.Xaml.Interop", "NotifyCollectionChangedEventHandler", WinRTTypeKind.Delegate),
            ),
            namespaceOf("Microsoft.UI.Xaml.Data",
                WinRTTypeDefinition("Microsoft.UI.Xaml.Data", "PropertyChangedEventHandler", WinRTTypeKind.Delegate),
            ),
            namespaceOf("Sample.Foundation",
                WinRTTypeDefinition("Sample.Foundation", "Widget", WinRTTypeKind.RuntimeClass),
            ),
        )

        val resolver = model.specialTypeResolver()
        fun resolve(name: String) = resolver.resolveType(WinRTTypeRef.fromDisplayName(name), "Sample.Foundation")

        val vector = resolve("Windows.Foundation.Collections.IVector<String>") as WinRTCollectionTypeDescriptor
        assertEquals(WinRTCollectionInterfaceKind.Vector, vector.kind)
        assertEquals("String", vector.elementType?.displayName)

        val map = resolve("Windows.Foundation.Collections.IMap<String, Int>") as WinRTCollectionTypeDescriptor
        assertEquals(WinRTCollectionInterfaceKind.Map, map.kind)
        assertEquals("String", map.keyType?.displayName)
        assertEquals("Int", map.valueType?.displayName)

        val bindable = resolve("Microsoft.UI.Xaml.Interop.IBindableVector") as WinRTBindableCollectionTypeDescriptor
        assertEquals(WinRTBindableCollectionKind.Vector, bindable.kind)
        assertEquals("System.Object", bindable.elementType?.displayName)

        val async = resolve("Windows.Foundation.IAsyncOperationWithProgress<Sample.Foundation.Widget, Int>") as WinRTAsyncTypeDescriptor
        assertEquals(WinRTAsyncInterfaceKind.OperationWithProgress, async.kind)
        assertEquals("Sample.Foundation.Widget", async.resultType?.displayName)
        assertEquals("Int", async.progressType?.displayName)

        val reference = resolve("Windows.Foundation.IReferenceArray<String>") as WinRTReferenceTypeDescriptor
        assertEquals(WinRTReferenceInterfaceKind.ReferenceArray, reference.kind)
        assertEquals("String", reference.valueType?.displayName)

        val eventHandler = resolve("Windows.Foundation.EventHandler<String>") as WinRTEventHandlerTypeDescriptor
        assertEquals(WinRTEventHandlerKind.EventHandler, eventHandler.kind)
        assertEquals("String", eventHandler.eventArgsType?.displayName)
        assertEquals(WinRTEventHandlerKind.EventHandler, winRTEventHandlerKindForTypeName("System.EventHandler<String>"))

        val typedEventHandler = resolve("Windows.Foundation.TypedEventHandler<Sample.Foundation.Widget, String>") as WinRTEventHandlerTypeDescriptor
        assertEquals(WinRTEventHandlerKind.TypedEventHandler, typedEventHandler.kind)
        assertEquals("Sample.Foundation.Widget", typedEventHandler.senderType?.displayName)
        assertEquals("String", typedEventHandler.eventArgsType?.displayName)

        val progressHandler = resolve("Windows.Foundation.AsyncOperationProgressHandler<Sample.Foundation.Widget, Int>") as WinRTEventHandlerTypeDescriptor
        assertEquals(WinRTEventHandlerKind.AsyncOperationProgressHandler, progressHandler.kind)
        assertEquals("Sample.Foundation.Widget", progressHandler.resultType?.displayName)
        assertEquals("Int", progressHandler.progressType?.displayName)

        val propertyChanged = resolve("Microsoft.UI.Xaml.Data.PropertyChangedEventHandler") as WinRTEventHandlerTypeDescriptor
        assertEquals(WinRTEventHandlerKind.PropertyChangedEventHandler, propertyChanged.kind)

        val collectionChanged = resolve("Microsoft.UI.Xaml.Interop.NotifyCollectionChangedEventHandler") as WinRTEventHandlerTypeDescriptor
        assertEquals(WinRTEventHandlerKind.NotifyCollectionChangedEventHandler, collectionChanged.kind)

        val bindableVectorChanged = resolve("Microsoft.UI.Xaml.Interop.BindableVectorChangedEventHandler") as WinRTEventHandlerTypeDescriptor
        assertEquals(WinRTEventHandlerKind.BindableVectorChangedEventHandler, bindableVectorChanged.kind)
        assertEquals("System.Object", bindableVectorChanged.elementType?.displayName)
    }
    @Test
    fun type_ref_normalization_preserves_nested_signature_fidelity_and_by_ref() {
        val raw = WinRTTypeRef(WinRTTypeRefKind.Named, " App.IBox ", listOf(
            WinRTTypeRef(WinRTTypeRefKind.GenericTypeParameter, genericParameterIndex = -1),
            WinRTTypeRef(WinRTTypeRefKind.Array, arrayRank = 0, elementType = WinRTTypeRef(
                WinRTTypeRefKind.MethodTypeParameter, genericParameterIndex = 2, optionalModifiers = listOf(" M "),
            )),
        ), isByRef = true, rawSignature = " signature ",
            requiredModifiers = listOf(" B ", "", "A", "B"), optionalModifiers = listOf(" X ", "X"))
        val type = raw.normalized()
        assertEquals(WinRTTypeRef.named("App.IBox", listOf(
            WinRTTypeRef.genericTypeParameter(0),
            WinRTTypeRef.array(WinRTTypeRef.methodTypeParameter(2, optionalModifiers = listOf("M"))),
        ), isByRef = true, rawSignature = "signature", requiredModifiers = listOf("A", "B"),
            optionalModifiers = listOf("X")), type)
        org.junit.Assert.assertSame(type, type.withByRef())
        assertEquals(type, type.withByRef(false).withByRef())
        assertEquals(WinRTTypeRef.unknown(), WinRTTypeRef.unknown(rawSignature = " ").normalized())
    }

    @Test
    fun resolves_type_semantics_like_reference_helper_kernel() {
        val iBox = WinRTTypeDefinition("Sample.Foundation", "IBox", WinRTTypeKind.Interface,
            genericParameters = listOf(WinRTGenericParameterDefinition("T", 0)),
        )
        val widget = WinRTTypeDefinition("Sample.Foundation", "Widget", WinRTTypeKind.RuntimeClass)
        val localType = WinRTTypeDefinition("Sample.Foundation", "Type", WinRTTypeKind.RuntimeClass)
        val model = modelOf(namespaceOf("Sample.Foundation", iBox, widget, localType))
        val resolver = model.typeSemanticsResolver()

        assertEquals(
            WinRTTypeSemantics.Fundamental(WinRTFundamentalType.String),
            resolver.resolve(WinRTTypeRef.named("System.String"), "Sample.Foundation"),
        )
        assertEquals(
            WinRTTypeSemantics.Fundamental(WinRTFundamentalType.Int8),
            resolver.resolve(WinRTTypeRef.named("Int8"), "Sample.Foundation"),
        )
        assertEquals(
            WinRTTypeSemantics.Fundamental(WinRTFundamentalType.UInt8),
            resolver.resolve(WinRTTypeRef.named("System.Byte"), "Sample.Foundation"),
        )
        assertEquals(WinRTTypeSemantics.Object, resolver.resolve(WinRTTypeRef.named("System.Object"), "Sample.Foundation"))
        assertEquals(WinRTTypeSemantics.Object, resolver.resolve(WinRTTypeRef.named("Object"), "Sample.Foundation"))
        assertEquals(WinRTTypeSemantics.Guid, resolver.resolve(WinRTTypeRef.named("Guid"), "Sample.Foundation"))
        assertEquals(WinRTTypeSemantics.Guid, resolver.resolve(WinRTTypeRef.named("System.Guid"), "Sample.Foundation"))
        assertEquals(WinRTTypeSemantics.TypeDefinition(localType), resolver.resolve(WinRTTypeRef.named("Type"), "Sample.Foundation"))
        assertEquals(WinRTTypeSemantics.Type, resolver.resolve(WinRTTypeRef.named("Type"), "Other.Namespace"))
        assertEquals(WinRTTypeSemantics.Type, resolver.resolve(WinRTTypeRef.named("System.Type"), "Sample.Foundation"))
        assertEquals(
            WinRTTypeSemantics.TypeDefinition(widget),
            resolver.resolve(WinRTTypeRef.named("Widget"), "Sample.Foundation"),
        )

        val generic = resolver.resolve(
            WinRTTypeRef.named(
                "Sample.Foundation.IBox",
                listOf(WinRTTypeRef.genericTypeParameter(0)),
            ),
            currentNamespace = "Sample.Foundation",
            genericParameters = iBox.genericParameters,
        ) as WinRTTypeSemantics.GenericTypeInstance

        assertEquals(iBox.qualifiedName, generic.genericType.qualifiedName)
        assertEquals(
            WinRTTypeSemantics.GenericTypeParameter(iBox.genericParameters.single()),
            generic.genericArguments.single(),
        )
    }

    @Test
    fun fundamental_type_projection_names_are_owned_by_type_semantics() {
        val aliases = mapOf(
            "System.Boolean" to "Boolean",
            "System.Char" to "Char",
            "System.SByte" to "Byte",
            "System.Byte" to "UByte",
            "System.Int16" to "Short",
            "System.UInt16" to "UShort",
            "System.Int32" to "Int",
            "System.UInt32" to "UInt",
            "System.Int64" to "Long",
            "System.UInt64" to "ULong",
            "System.Single" to "Float",
            "System.Double" to "Double",
            "System.String" to "String",
        )

        aliases.forEach { (alias, projectionTypeName) ->
            assertEquals(projectionTypeName, winRTFundamentalTypeForName(alias)?.toKotlinProjectionTypeName())
        }

        assertEquals(WinRTIntegralType.Int8, winRTFundamentalTypeForName("System.SByte")?.toIntegralType())
        assertEquals(WinRTIntegralType.UInt8, winRTFundamentalTypeForName("System.Byte")?.toIntegralType())
        assertEquals(WinRTIntegralType.Int16, winRTFundamentalTypeForName("System.Int16")?.toIntegralType())
        assertEquals(WinRTIntegralType.UInt16, winRTFundamentalTypeForName("System.UInt16")?.toIntegralType())
        assertEquals(WinRTIntegralType.Int32, winRTFundamentalTypeForName("System.Int32")?.toIntegralType())
        assertEquals(WinRTIntegralType.UInt32, winRTFundamentalTypeForName("System.UInt32")?.toIntegralType())
        assertEquals(WinRTIntegralType.Int64, winRTFundamentalTypeForName("System.Int64")?.toIntegralType())
        assertEquals(WinRTIntegralType.UInt64, winRTFundamentalTypeForName("System.UInt64")?.toIntegralType())
        assertEquals(null, winRTFundamentalTypeForName("System.Boolean")?.toIntegralType())
        assertEquals(null, winRTFundamentalTypeForName("System.Char")?.toIntegralType())
        assertEquals(null, winRTFundamentalTypeForName("System.String")?.toIntegralType())
    }

    @Test
    fun semantic_helpers_mirror_reference_method_type_and_accessor_helpers() {
        val defaultInterface = WinRTTypeDefinition("Sample.Foundation", "IWidget", WinRTTypeKind.Interface,
            availability = WinRTAvailabilityMetadata(
                contractVersion = universalContract(0x00030000, "10.0.14393.0"),
                version = 0x00020000,
            ),
            customAttributes = listOf(
                WinRTCustomAttributeDefinition(
                    typeName = "Sample.Foundation.MarkerAttribute",
                    fixedArguments = listOf(WinRTCustomAttributeValue.StringValue("marked")),
                ),
            ),
            methods = listOf(
                WinRTMethodDefinition("Invoke", "Unit",
                    isSpecialName = true,
                    methodRowId = 10,
                    parameters = listOf(WinRTParameterDefinition("value", "String")),
                ),
                WinRTMethodDefinition("UpdateArrays", "Unit",
                    methodRowId = 11,
                    parameters = listOf(
                        WinRTParameterDefinition("input", "Array<Int>", isInParameter = true),
                        WinRTParameterDefinition("filled", "Array<Int>", direction = WinRTParameterDirection.Out, isOutParameter = true),
                        WinRTParameterDefinition("received", "Array<Int>", direction = WinRTParameterDirection.Out, typeIsByRef = true, isOutParameter = true),
                    ),
                ),
                WinRTMethodDefinition("remove_Changed", "Unit",
                    isSpecialName = true,
                    isRemoveOverload = true,
                    methodRowId = 12,
                ),
                WinRTMethodDefinition("get_Name", "String",
                    isSpecialName = true,
                    methodRowId = 13,
                ),
            ),
            properties = listOf(
                WinRTPropertyDefinition("Name", "String",
                    getterMethodName = "get_Name",
                    getterMethodRowId = 10,
                ),
            ),
            events = listOf(
                WinRTEventDefinition(
                    name = "Changed",
                    delegateTypeName = "Sample.Foundation.WidgetHandler",
                    addMethodName = "add_Changed",
                    removeMethodName = "remove_Changed",
                    addMethodRowId = 20,
                    removeMethodRowId = 21,
                ),
            ),
        )
        val widget = WinRTTypeDefinition("Sample.Foundation", "Widget", WinRTTypeKind.RuntimeClass,
            isStaticType = true,
            isFastAbi = true,
            gcPressureAmount = 120_000,
            defaultInterfaceName = "Sample.Foundation.IWidget",
            implementedInterfaces = listOf(
                WinRTInterfaceImplementationDefinition(
                    interfaceName = "Sample.Foundation.IWidget",
                    isDefault = true,
                    isOverridable = true,
                ),
                WinRTInterfaceImplementationDefinition(interfaceName = "Sample.Foundation.IWidgetOverrides"),
            ),
            methods = listOf(
                WinRTMethodDefinition("Sample.Foundation.IWidgetOverrides.get_Mode", "Int",
                    visibility = WinRTMethodVisibility.Private,
                ),
            ),
            activation = WinRTActivationShape(
                isActivatable = true,
                activatableFactoryInterfaceName = "Sample.Foundation.IWidgetFactory",
                staticInterfaceNames = listOf("Sample.Foundation.IWidgetStatics"),
                composableFactoryInterfaceName = "Sample.Foundation.IWidgetFactory",
                factories = listOf(
                    WinRTAttributedFactoryShape("Sample.Foundation.IWidgetFactory", WinRTAttributedFactoryKind.Activatable),
                    WinRTAttributedFactoryShape("Sample.Foundation.IWidgetStatics", WinRTAttributedFactoryKind.Static),
                    WinRTAttributedFactoryShape("Sample.Foundation.IWidgetFactory", WinRTAttributedFactoryKind.Composable, isVisible = true),
                ),
            ),
        )
        val widgetBase = WinRTTypeDefinition("Sample.Foundation", "WidgetBase", WinRTTypeKind.RuntimeClass)
        val derivedWidget = widget.copy(
            name = "DerivedWidget",
            baseTypeName = "Sample.Foundation.WidgetBase",
            activation = WinRTActivationShape(),
        )
        val composableOnly = WinRTTypeDefinition("Sample.Foundation", "ComposableOnly", WinRTTypeKind.RuntimeClass,
            activation = WinRTActivationShape(
                composableFactoryInterfaceName = "Sample.Foundation.IWidgetFactory",
                factories = listOf(
                    WinRTAttributedFactoryShape("Sample.Foundation.IWidgetFactory", WinRTAttributedFactoryKind.Composable, isVisible = true),
                ),
            ),
        )
        val overrides = WinRTTypeDefinition("Sample.Foundation", "IWidgetOverrides", WinRTTypeKind.Interface,
            isExclusiveTo = true,
            customAttributes = listOf(exclusiveTo("Sample.Foundation.Widget")),
            properties = listOf(
                WinRTPropertyDefinition("Mode", "Int",
                    getterMethodName = "get_Mode",
                    setterMethodName = "set_Mode",
                    getterMethodRowId = 20,
                    setterMethodRowId = 21,
                ),
            ),
            methods = listOf(
                WinRTMethodDefinition("get_Mode", "Int", isSpecialName = true, methodRowId = 20),
                WinRTMethodDefinition("set_Mode", "Unit", parameters = listOf(WinRTParameterDefinition("value", "Int")), isSpecialName = true, methodRowId = 21),
            ),
        )
        val factory = WinRTTypeDefinition("Sample.Foundation", "IWidgetFactory", WinRTTypeKind.Interface)
        val statics = WinRTTypeDefinition("Sample.Foundation", "IWidgetStatics", WinRTTypeKind.Interface)
        val flags = WinRTTypeDefinition("Sample.Foundation", "WidgetOptions", WinRTTypeKind.Enum,
            customAttributes = listOf(WinRTCustomAttributeDefinition("System.FlagsAttribute")),
        )
        val model = modelIn("Sample.Foundation",
            defaultInterface, widgetBase, widget, derivedWidget, composableOnly, overrides, factory, statics, flags
        )
        val helpers = model.semanticHelpers()

        val signature = helpers.methodSignature(defaultInterface.methods[1])
        assertEquals("Unit", signature.returnType.typeName)
        assertEquals(true, signature.hasParams())
        assertEquals(
            listOf(
                WinRTMetadataParameterCategory.PassArray,
                WinRTMetadataParameterCategory.FillArray,
                WinRTMetadataParameterCategory.ReceiveArray,
            ),
            signature.parameters.map { it.category },
        )
        assertEquals(true, helpers.isRemoveOverload(defaultInterface.methods[2]))
        assertEquals(true, helpers.isNoException(defaultInterface.methods[2]))
        assertEquals(true, helpers.isFlagsEnum(flags))
        assertEquals(true, helpers.isStatic(widget))
        assertEquals(true, helpers.isOverridable(widget.implementedInterfaces.first()))
        assertEquals("Invoke", helpers.getDelegateInvoke(defaultInterface)?.name)
        assertEquals("Sample.Foundation.IWidget", helpers.getDefaultInterface(widget)?.typeName)
        assertEquals("Sample.Foundation.IWidget", (helpers.getDefaultInterfaceSemantics(widget) as WinRTTypeSemantics.TypeDefinition).type.qualifiedName)
        assertEquals(true, helpers.isPType(WinRTTypeDefinition("Sample.Foundation", "IBox", WinRTTypeKind.Interface, genericParameterCount = 1)))
        assertEquals("Sample.Foundation.Widget", helpers.getExclusiveToType(overrides)?.qualifiedName)
        assertEquals(true, helpers.hasAttribute(defaultInterface, "Sample.Foundation.MarkerAttribute"))
        assertEquals(1, helpers.getNumberOfAttributes(defaultInterface, "Sample.Foundation.MarkerAttribute"))
        assertEquals(
            WinRTCustomAttributeValue.StringValue("marked"),
            helpers.getAttributeValue(
                requireNotNull(helpers.getAttribute(defaultInterface, "Sample.Foundation.MarkerAttribute")),
                0,
            ),
        )
        assertEquals(0x00030000L, helpers.getContractVersion(defaultInterface))
        assertEquals(0x00020000L, helpers.getVersion(defaultInterface))
        assertEquals("10.0.14393.0", helpers.getContractPlatform(defaultInterface))

        val propertyAccessors = helpers.getPropertyMethods(defaultInterface.properties.single())
        assertEquals("get_Name", propertyAccessors.getterMethodName)
        assertEquals(null, propertyAccessors.setterMethodName)

        val eventAccessors = helpers.getEventMethods(defaultInterface.events.single())
        assertEquals("add_Changed", eventAccessors.addMethodName)
        assertEquals("remove_Changed", eventAccessors.removeMethodName)

        val attributedTypes = helpers.getAttributedTypes(widget)
        assertEquals(listOf("Sample.Foundation.IWidgetFactory", "Sample.Foundation.IWidgetStatics"), attributedTypes.map { it.interfaceName })
        assertEquals(listOf(true, false), attributedTypes.map { it.activatable })
        assertEquals(listOf(false, true), attributedTypes.map { it.statics })
        assertEquals(listOf(true, false), attributedTypes.map { it.composable })
        assertEquals(listOf(true, false), attributedTypes.map { it.visible })
        assertEquals(listOf("Sample.Foundation.Widget"), helpers.componentActivatableClasses().map { it.className })
        val (defaultFastAbi, exclusiveFastAbi) = helpers.getDefaultAndExclusiveInterfaces(widget)
        assertEquals("Sample.Foundation.IWidget", defaultFastAbi?.interfaceName)
        assertEquals(listOf("Sample.Foundation.IWidgetOverrides"), exclusiveFastAbi.map { it.interfaceName })
        val fastAbiClass = requireNotNull(helpers.getFastAbiClassForClass(widget))
        assertEquals("Sample.Foundation.IWidget", fastAbiClass.defaultInterface?.interfaceName)
        assertEquals(listOf("Sample.Foundation.IWidgetOverrides"), fastAbiClass.otherInterfaces.map { it.interfaceName })
        assertEquals(
            listOf("Sample.Foundation.IWidget", "Sample.Foundation.IWidgetOverrides"),
            fastAbiClass.interfaceSlots.map { it.interfaceName },
        )
        assertEquals(listOf(6, 11), fastAbiClass.interfaceSlots.map { it.vtableStartIndex })
        assertEquals(listOf(5, 2), fastAbiClass.interfaceSlots.map { it.methodCount })
        assertEquals(listOf(0, 0), fastAbiClass.interfaceSlots.map { it.hierarchyOffsetAfterDefault })
        assertEquals(listOf(11, 13), fastAbiClass.interfaceSlots.map { it.nextVtableStartIndex })
        assertEquals(listOf("Name", "Mode"), fastAbiClass.propertySlots.map { it.propertyName })
        assertEquals(listOf(6, 11), fastAbiClass.propertySlots.map { it.vtableStartIndex })
        assertEquals(listOf(9, 11), fastAbiClass.propertySlots.map { it.getterVtableIndex })
        assertEquals(listOf(null, 12), fastAbiClass.propertySlots.map { it.setterVtableIndex })
        val derivedFastAbiClass = requireNotNull(helpers.getFastAbiClassForClass(derivedWidget))
        assertEquals(listOf(6, 12), derivedFastAbiClass.interfaceSlots.map { it.vtableStartIndex })
        assertEquals(listOf(1, 0), derivedFastAbiClass.interfaceSlots.map { it.hierarchyOffsetAfterDefault })
        assertEquals(listOf(12, 14), derivedFastAbiClass.interfaceSlots.map { it.nextVtableStartIndex })
        assertEquals(true, fastAbiClass.containsGetter("Name"))
        assertEquals(true, fastAbiClass.containsSetter("Mode"))
        assertEquals(false, fastAbiClass.containsSetter("Name"))
        assertEquals(true, fastAbiClass.containsOtherInterface("Sample.Foundation.IWidgetOverrides"))
        assertEquals(true, helpers.getFastAbiClassForInterface(defaultInterface) != null)
        assertEquals(listOf("Invoke_0", "UpdateArrays_1", "remove_Changed_2", "get_Name_3"), helpers.methodVtableDescriptors(defaultInterface).map { it.vmethodName })
        assertEquals(true, helpers.isImplementedAsPrivateMethod(widget, overrides, overrides.methods.first()).isImplementedAsPrivateMethod)
        assertEquals(true, helpers.isImplementedAsPrivateMappedInterface(widget, overrides).isImplementedAsPrivateMappedInterface)
        val queryInterface = helpers.customQueryInterfaceDescriptor(widget)
        assertEquals(listOf("Sample.Foundation.IWidget"), queryInterface.overridableInterfaceNames)
        assertEquals("protected", queryInterface.visibility)
        assertEquals("virtual", queryInterface.overridableModifier)
        assertEquals(120_000, helpers.getGcPressureAmount(widget))
        assertEquals("Sample.Foundation.Widget", helpers.getFastAbiClassForInterface(overrides)?.classType?.qualifiedName)
    }

    @Test
    fun fast_abi_counts_overloads_once_per_slot_and_merges_accessor_aliases() {
        fun read(argument: String, row: Int?) = WinRTMethodDefinition("Read", "Int",
             listOf(WinRTParameterDefinition("value", argument)), methodRowId = row,
        )
        val owner = WinRTTypeDefinition("Sample", "IStore", WinRTTypeKind.Interface,
             isExclusiveTo = true,
            methods = listOf(read("Long", 15), read("Int", 11), read("Boolean", null), read("String", null),
                WinRTMethodDefinition("get_Size", "Int", isSpecialName = true, methodRowId = 12)),
            properties = listOf(WinRTPropertyDefinition("Size", "Int", getterMethodName = "get_Size", getterMethodRowId = 12)),
        )
        val next = WinRTTypeDefinition("Sample", "IStore2", WinRTTypeKind.Interface,
             isExclusiveTo = true,
            properties = listOf(WinRTPropertyDefinition("Count", "Int", getterMethodRowId = 22)),
        )
        val store = WinRTTypeDefinition("Sample", "Store", WinRTTypeKind.RuntimeClass,
             isFastAbi = true,
            defaultInterfaceName = owner.qualifiedName, implementedInterfaces = listOf(
                WinRTInterfaceImplementationDefinition(owner.qualifiedName, isDefault = true),
                WinRTInterfaceImplementationDefinition(next.qualifiedName),
            ),
        )
        val helpers = WinRTMetadataModel(listOf(WinRTNamespace("Sample", listOf(owner, next, store)))).semanticHelpers()
        val fast = checkNotNull(helpers.getFastAbiClassForClass(store))
        assertEquals(listOf(5, 1), fast.interfaceSlots.map { it.methodCount })
        assertEquals(listOf(7, 11), fast.propertySlots.map { it.getterVtableIndex })
        assertEquals((6..10).toList(), helpers.methodVtableDescriptors(owner).map { it.slotIndex })
        assertEquals(listOf(8, 6, 9, 10, 7), owner.methods.map { helpers.methodVtableDescriptor(owner, it).slotIndex })
    }

    @Test
    fun fast_abi_slots_count_normalized_property_accessors() {
        val defaultInterface = WinRTTypeDefinition("Sample.FastAbi", "IWidget", WinRTTypeKind.Interface,
            isExclusiveTo = true,
            properties = listOf(
                WinRTPropertyDefinition("Value", "Int",
                    getterMethodName = "get_Value",
                    getterMethodRowId = 1,
                ),
            ),
        )
        val widget = WinRTTypeDefinition("Sample.FastAbi", "Widget", WinRTTypeKind.RuntimeClass,
            isFastAbi = true,
            defaultInterfaceName = defaultInterface.qualifiedName,
            implementedInterfaces = listOf(
                WinRTInterfaceImplementationDefinition(defaultInterface.qualifiedName, isDefault = true),
            ),
        )
        val helpers = modelOf(WinRTNamespace("Sample.FastAbi", listOf(defaultInterface, widget))).semanticHelpers()

        val descriptor = requireNotNull(helpers.getFastAbiClassForClass(widget))
        assertEquals(1, descriptor.interfaceSlots.single().methodCount)
        assertEquals(
            7,
            helpers.objectReferenceSurfaceDescriptor(widget)
                .objectReferencePlans
                .single()
                .defaultInterfaceObjRefVtableSlot,
        )
    }

    @Test
    fun direct_inbound_shapes_accept_only_closed_single_carrier_metadata_categories() {
        val enumType = WinRTTypeDefinition("Sample.CallSites", "Status", WinRTTypeKind.Enum,
            enumUnderlyingType = WinRTIntegralType.Int32,
        )
        val interfaceType = WinRTTypeDefinition("Sample.CallSites", "IWidget", WinRTTypeKind.Interface)
        val runtimeClassType = WinRTTypeDefinition("Sample.CallSites", "Widget", WinRTTypeKind.RuntimeClass)
        val asyncRuntimeClassType = WinRTTypeDefinition("Sample.CallSites", "WidgetOperation", WinRTTypeKind.RuntimeClass,
            defaultInterfaceName = "Windows.Foundation.IAsyncOperation<UInt>",
            implementedInterfaces = listOf(
                WinRTInterfaceImplementationDefinition(
                    interfaceName = "Windows.Foundation.IAsyncOperation<UInt>",
                    isDefault = true,
                ),
            ),
        )
        val model = modelOf(
            namespaceOf("Sample.CallSites",
                enumType,
                interfaceType,
                runtimeClassType,
                asyncRuntimeClassType,
                WinRTTypeDefinition("Sample.CallSites", "Point", WinRTTypeKind.Struct),
                WinRTTypeDefinition("Sample.CallSites", "Handler", WinRTTypeKind.Delegate),
                WinRTTypeDefinition("Sample.CallSites", "IBox`1", WinRTTypeKind.Interface,
                    genericParameterCount = 1,
                ),
            ),
            namespaceOf("Windows.Foundation",
                WinRTTypeDefinition("Windows.Foundation", "IAsyncAction", WinRTTypeKind.Interface),
                WinRTTypeDefinition("Windows.Foundation", "IAsyncOperation", WinRTTypeKind.Interface,
                    genericParameterCount = 1,
                ),
            ),
        )
        val helpers = model.semanticHelpers()

        listOf("Int", "System.Int32", "UInt", "System.UInt32", "Boolean", "System.Boolean").forEach { name ->
            val shape = requireNotNull(
                helpers.directInboundShapeDescriptor(WinRTTypeRef.fromDisplayName(name), "Sample.CallSites"),
            )
            assertEquals(name, WinRTDirectInboundShapeKind.Value, shape.kind)
        }
        assertEquals(
            WinRTDirectInboundShapeKind.Unit,
            helpers.directInboundShapeDescriptor(WinRTTypeRef.fromDisplayName("System.Void"), "", allowUnit = true)?.kind,
        )
        assertEquals(
            WinRTDirectInboundShapeKind.Enum,
            helpers.directInboundShapeDescriptor(WinRTTypeRef.named(enumType.qualifiedName), enumType.namespace)?.kind,
        )
        assertEquals(
            WinRTDirectInboundShapeKind.Projection,
            helpers.directInboundShapeDescriptor(WinRTTypeRef.named(interfaceType.qualifiedName), interfaceType.namespace)?.kind,
        )
        assertEquals(
            WinRTDirectInboundShapeKind.Projection,
            helpers.directInboundShapeDescriptor(WinRTTypeRef.named(runtimeClassType.qualifiedName), runtimeClassType.namespace)?.kind,
        )
        val asyncRuntimeClassShape = requireNotNull(
            helpers.directInboundShapeDescriptor(
                WinRTTypeRef.named(asyncRuntimeClassType.qualifiedName),
                asyncRuntimeClassType.namespace,
            ),
        )
        assertEquals(WinRTDirectInboundShapeKind.Projection, asyncRuntimeClassShape.kind)
        assertEquals("Windows.Foundation.IAsyncOperation<UInt>", asyncRuntimeClassShape.abiTypeName)
        assertEquals("Windows.Foundation.IAsyncOperation<UInt>", asyncRuntimeClassShape.projectedType.typeName)
        assertEquals(asyncRuntimeClassShape.projectedType, helpers.getDefaultAsyncInterface(asyncRuntimeClassType))

        val rejected = listOf(
            WinRTTypeRef.fromDisplayName("String"),
            WinRTTypeRef.named("Sample.CallSites.Point"),
            WinRTTypeRef.named("Sample.CallSites.Handler"),
            WinRTTypeRef.array(WinRTTypeRef.fromDisplayName("Int")),
            WinRTTypeRef.fromDisplayName("Int").withByRef(),
            WinRTTypeRef.genericTypeParameter(0),
            WinRTTypeRef.named("Sample.CallSites.IBox`1", listOf(WinRTTypeRef.fromDisplayName("Int"))),
            WinRTTypeRef.named("Windows.Foundation.IAsyncAction"),
            WinRTTypeRef.named("Microsoft.UI.Xaml.Data.DataErrorsChangedEventArgs"),
        )
        rejected.forEach { type ->
            assertEquals(type.typeName, null, helpers.directInboundShapeDescriptor(type, "Sample.CallSites"))
        }
        assertEquals(
            null,
            helpers.directInboundShapeDescriptor(WinRTTypeRef.fromDisplayName("Unit"), "Sample.CallSites"),
        )
    }

    @Test
    fun semantic_helpers_own_mapped_projection_type_lookup() {
        val helpers = modelOf(
            namespaceOf("Microsoft.UI.Xaml.Interop",
                WinRTTypeDefinition("Microsoft.UI.Xaml.Interop", "IBindableVectorView", WinRTTypeKind.Interface),
                WinRTTypeDefinition("Microsoft.UI.Xaml.Interop", "IBindableVector", WinRTTypeKind.Interface),
            ),
            namespaceOf("Windows.UI.Xaml",
                WinRTTypeDefinition("Windows.UI.Xaml", "IGridLengthHelperStatics", WinRTTypeKind.Interface),
            ),
        ).semanticHelpers()

        val muxBindableVector = requireNotNull(helpers.getMappedType("Microsoft.UI.Xaml.Interop", "IBindableVector"))
        assertEquals("System.Collections.IList", muxBindableVector.mappedQualifiedName)
        assertEquals(true, muxBindableVector.requiresMarshaling)
        assertEquals(true, muxBindableVector.hasCustomMembersOutput)
        assertEquals(true, muxBindableVector.isXamlAlias)

        val muxBindableVectorView = requireNotNull(helpers.getMappedType("Microsoft.UI.Xaml.Interop", "IBindableVectorView"))
        assertEquals("System.Collections.IList", muxBindableVectorView.mappedQualifiedName)
        assertEquals(true, muxBindableVectorView.requiresMarshaling)
        assertEquals(true, muxBindableVectorView.hasCustomMembersOutput)
        assertEquals(true, muxBindableVectorView.isXamlAlias)

        val wuxBindableVector = requireNotNull(helpers.getMappedType("Windows.UI.Xaml.Interop", "IBindableVector"))
        assertEquals("System.Collections.IList", wuxBindableVector.mappedQualifiedName)
        assertEquals(true, wuxBindableVector.requiresMarshaling)
        assertEquals(true, wuxBindableVector.hasCustomMembersOutput)

        val helperOnly = requireNotNull(helpers.getMappedType("Windows.UI.Xaml", "IGridLengthHelperStatics"))
        assertEquals(null, helperOnly.mappedQualifiedName)
        assertEquals(true, helperOnly.isXamlAlias)
        val serviceProvider = requireNotNull(helpers.getMappedType("Microsoft.UI.Xaml", "IXamlServiceProvider"))
        assertEquals("System.IServiceProvider", serviceProvider.mappedQualifiedName)
        assertEquals(true, serviceProvider.isXamlAlias)
        assertEquals(null, helpers.getMappedType("Windows.Foundation", "Point"))
        assertEquals(null, helpers.getMappedType("Windows.Foundation.Numerics", "Vector3"))
        assertEquals(null, helpers.getMappedType("Windows.UI", "Color"))
        assertEquals(null, helpers.getMappedType("Microsoft.UI.Xaml", "CornerRadius"))
        assertEquals(null, helpers.getMappedType("Microsoft.UI.Xaml", "Duration"))
        assertEquals(null, helpers.getMappedType("Microsoft.UI.Xaml", "GridLength"))
        assertEquals(null, helpers.getMappedType("Microsoft.UI.Xaml", "Thickness"))
        assertEquals(null, helpers.getMappedType("Microsoft.UI.Xaml.Controls.Primitives", "GeneratorPosition"))
        assertEquals(null, helpers.getMappedType("Microsoft.UI.Xaml.Media", "Matrix"))
        assertEquals(null, helpers.getMappedType("Microsoft.UI.Xaml.Media.Animation", "KeyTime"))
        assertEquals(null, helpers.getMappedType("Microsoft.UI.Xaml.Media.Animation", "RepeatBehavior"))
        assertEquals(null, helpers.getMappedType("Microsoft.UI.Xaml.Media.Media3D", "Matrix3D"))
        assertEquals(null, helpers.getMappedType("Windows.UI.Xaml", "GridLength"))
        assertEquals(
            listOf("IBindableIterable", "IBindableVector", "IBindableVectorView", "INotifyCollectionChanged", "NotifyCollectionChangedAction", "NotifyCollectionChangedEventArgs", "NotifyCollectionChangedEventHandler"),
            helpers.getMappedTypesInNamespace("Microsoft.UI.Xaml.Interop").map { it.abiName },
        )
        assertEquals(
            "System.Collections.IList",
            helpers.getMappedType(
                WinRTTypeRef.fromDisplayName("Microsoft.UI.Xaml.Interop.IBindableVector"),
                "Sample.Foundation",
            )?.mappedQualifiedName,
        )
    }

    @Test
    fun semantic_helpers_describe_value_type_layout_and_blittability() {
        val point = WinRTTypeDefinition("Windows.Foundation", "Point", WinRTTypeKind.Struct,
            fields = listOf(
                WinRTFieldDefinition("X", "Float", rowId = 1, offset = 0, abiSize = 4, abiAlignment = 4, isBlittable = true),
                WinRTFieldDefinition("Y", "Float", rowId = 2, offset = 4, abiSize = 4, abiAlignment = 4, isBlittable = true),
            ),
            layout = WinRTTypeLayout(kind = WinRTTypeLayoutKind.Sequential, packingSize = 4, classSize = 8),
            isBlittable = true,
            abiSize = 8,
            abiAlignment = 4,
        )
        val mode = WinRTTypeDefinition("Sample.Foundation", "WidgetMode", WinRTTypeKind.Enum,
            enumUnderlyingType = WinRTIntegralType.UInt32,
            enumMembers = listOf(WinRTEnumMemberDefinition("None", 0u), WinRTEnumMemberDefinition("Active", 1u)),
            customAttributes = listOf(WinRTCustomAttributeDefinition("System.FlagsAttribute")),
        )
        val holder = WinRTTypeDefinition("Sample.Foundation", "Holder", WinRTTypeKind.Struct,
            fields = listOf(WinRTFieldDefinition("Name", "String", rowId = 1, isBlittable = false)),
            isBlittable = false,
        )
        val helpers = modelOf(
            WinRTNamespace("Windows.Foundation", listOf(point)),
            WinRTNamespace("Sample.Foundation", listOf(mode, holder)),
        ).semanticHelpers()

        val pointDescriptor = helpers.valueTypeDescriptor(point)
        assertEquals(true, pointDescriptor.isValueType)
        assertEquals(true, pointDescriptor.isBlittable)
        assertEquals(false, pointDescriptor.requiresAbiCompanionShape)
        assertEquals(8, pointDescriptor.abiSize)
        assertEquals(4, pointDescriptor.abiAlignment)
        assertEquals(WinRTTypeLayoutKind.Sequential, pointDescriptor.layout.kind)
        assertEquals(listOf("X", "Y"), pointDescriptor.fields.map { it.field.name })
        assertEquals(listOf(0, 4), pointDescriptor.fields.map { it.offset })
        assertEquals(null, pointDescriptor.mappedType)

        val enumDescriptor = helpers.valueTypeDescriptor(mode)
        assertEquals(true, enumDescriptor.isValueType)
        assertEquals(true, enumDescriptor.isBlittable)
        assertEquals(WinRTIntegralType.UInt32, enumDescriptor.enumUnderlyingType)
        assertEquals(listOf("None", "Active"), enumDescriptor.enumMembers.map { it.name })
        assertEquals(true, enumDescriptor.isFlagsEnum)

        val holderDescriptor = helpers.valueTypeDescriptor(holder)
        assertEquals(false, holderDescriptor.isValueType)
        assertEquals(false, holderDescriptor.isBlittable)
        assertEquals(false, holderDescriptor.requiresAbiCompanionShape)
        assertEquals(false, helpers.isTypeBlittable(holder))
        assertEquals(false, helpers.isValueType(WinRTTypeRef.fromDisplayName("String"), "Sample.Foundation"))
        assertEquals(false, helpers.isValueType(WinRTTypeRef.fromDisplayName("System.String"), "Sample.Foundation"))
        assertEquals(true, helpers.isValueType(WinRTTypeRef.fromDisplayName("System.Int32"), "Sample.Foundation"))
        assertEquals(true, helpers.isValueType(WinRTTypeRef.fromDisplayName("Char16"), "Sample.Foundation"))
        assertEquals(false, helpers.isTypeBlittable(WinRTTypeRef.fromDisplayName("Boolean"), "Sample.Foundation"))
        assertEquals(false, helpers.isTypeBlittable(WinRTTypeRef.fromDisplayName("System.Boolean"), "Sample.Foundation"))
        assertEquals(false, helpers.isTypeBlittable(WinRTTypeRef.fromDisplayName("Char16"), "Sample.Foundation"))
        assertEquals(true, helpers.isTypeBlittable(WinRTTypeRef.fromDisplayName("System.Int32"), "Sample.Foundation"))
        assertEquals(true, helpers.isTypeBlittable(WinRTTypeRef.fromDisplayName("System.Byte"), "Sample.Foundation"))
        assertEquals(true, helpers.isTypeBlittable(WinRTTypeRef.fromDisplayName("Single"), "Sample.Foundation"))
        assertEquals(false, helpers.isTypeBlittable(WinRTTypeRef.fromDisplayName("Sample.Foundation.Mode"), "Sample.Foundation", forArray = true))
    }

    @Test
    fun semantic_helpers_collect_closed_generic_instantiations_from_metadata_shapes() {
        val model = modelOf(
            namespaceOf("Windows.Foundation",
                WinRTTypeDefinition("Windows.Foundation", "EventHandler", WinRTTypeKind.Delegate, genericParameterCount = 1),
                WinRTTypeDefinition("Windows.Foundation", "IReference", WinRTTypeKind.Interface, genericParameterCount = 1),
            ),
            namespaceOf("Windows.Foundation.Collections",
                WinRTTypeDefinition("Windows.Foundation.Collections", "IVector", WinRTTypeKind.Interface, genericParameterCount = 1),
                WinRTTypeDefinition("Windows.Foundation.Collections", "IMap", WinRTTypeKind.Interface, genericParameterCount = 2),
            ),
            namespaceOf("Sample.Foundation",
                WinRTTypeDefinition("Sample.Foundation", "IGenericBase", WinRTTypeKind.Interface,
                    genericParameterCount = 1,
                ),
                WinRTTypeDefinition("Sample.Foundation", "Point", WinRTTypeKind.Struct,
                    fields = listOf(WinRTFieldDefinition("Reference", "Windows.Foundation.IReference<Int>", rowId = 1)),
                    isBlittable = true,
                ),
                WinRTTypeDefinition("Sample.Foundation", "IWidgetOverrides", WinRTTypeKind.Interface,
                    isExclusiveTo = true,
                ),
                WinRTTypeDefinition("Sample.Foundation", "IWidget", WinRTTypeKind.Interface,
                    implementedInterfaces = listOf(
                        WinRTInterfaceImplementationDefinition("Sample.Foundation.IWidgetOverrides"),
                        WinRTInterfaceImplementationDefinition("Sample.Foundation.IGenericBase<Int>"),
                    ),
                    methods = listOf(
                        WinRTMethodDefinition("GetValues", "Windows.Foundation.Collections.IVector<Sample.Foundation.Point>",
                            parameters = listOf(
                                WinRTParameterDefinition("values", "Array<Int>", isInParameter = true),
                                WinRTParameterDefinition("map", "Windows.Foundation.Collections.IMap<String, Int>"),
                            ),
                        ),
                    ),
                    properties = listOf(WinRTPropertyDefinition("Current", "Windows.Foundation.IReference<Int>")),
                    events = listOf(
                        WinRTEventDefinition("Changed", "Windows.Foundation.EventHandler<Sample.Foundation.Point>"),
                    ),
                ),
            ),
        )

        val inventory = model.semanticHelpers().genericTypeInstantiationInventory()
        assertEquals(
            listOf(
                "Sample_Foundation_IGenericBase_Int_",
                "Windows_Foundation_Collections_IMap_String__Int_",
                "Windows_Foundation_Collections_IVector_Sample_Foundation_Point_",
                "Windows_Foundation_EventHandler_Sample_Foundation_Point_",
                "Windows_Foundation_IReference_Int_",
            ),
            inventory.genericTypeInstantiations.map { it.instantiationClassName },
        )
        assertEquals(
            listOf(false, false, false, false, false),
            inventory.genericTypeInstantiations.map { it.implementsCcwInterface },
        )
        assertEquals(true, model.semanticHelpers().hasDerivedGenericInterface(model.namespaces[2].types.first { it.name == "IWidget" }))
        assertEquals(
            "Windows.Foundation.IReference<Int>",
            model.semanticHelpers().convertGenericTypeInstanceToConcreteType(
                WinRTTypeRef.fromDisplayName("Windows.Foundation.IReference<T0>"),
                listOf(WinRTTypeRef.fromDisplayName("Int")),
            ).typeName,
        )
        assertEquals(
            false,
            model.semanticHelpers().doesAbiInterfaceImplementCcwInterface(
                WinRTTypeDefinition("Sample.Foundation", "IWidgetOverrides", WinRTTypeKind.Interface,
                    isExclusiveTo = true,
                ),
            ),
        )
        assertEquals(
            true,
            model.semanticHelpers().doesAbiInterfaceImplementCcwInterface(
                WinRTTypeDefinition("Sample.Foundation", "IWidgetOverrides", WinRTTypeKind.Interface,
                    isExclusiveTo = true,
                ),
                WinRTMetadataProjectionContext(sources = emptyList(), include = setOf("Sample.Foundation"), component = true),
            ),
        )
        val worklist = model.semanticHelpers().genericInstantiationWorklist()
        assertEquals(inventory.genericTypeInstantiations.map { it.instantiationClassName }, worklist.pending.map { it.instantiationClassName })
        assertEquals(
            worklist.pending.drop(1).map { it.instantiationClassName },
            worklist.markWritten(worklist.pending.first().instantiationClassName).pending.map { it.instantiationClassName },
        )
    }

    @Test
    fun generic_instantiation_worklist_includes_nested_closed_generic_arguments() {
        val model = modelOf(
            namespaceOf("Windows.Foundation",
                WinRTTypeDefinition("Windows.Foundation", "IReference", WinRTTypeKind.Interface,
                    genericParameterCount = 1,
                ),
            ),
            namespaceOf("Windows.Foundation.Collections",
                WinRTTypeDefinition("Windows.Foundation.Collections", "IVector", WinRTTypeKind.Interface,
                    genericParameterCount = 1,
                ),
            ),
            namespaceOf("Sample.Foundation",
                WinRTTypeDefinition("Sample.Foundation", "IWidget", WinRTTypeKind.Interface,
                    methods = listOf(
                        WinRTMethodDefinition("GetNestedReferences", "Windows.Foundation.Collections.IVector<Windows.Foundation.IReference<String>>"),
                    ),
                ),
            ),
        )
        val typeNames = model.semanticHelpers()
            .genericInstantiationWorklist()
            .pending
            .map { instantiation -> instantiation.type.typeName }

        assertEquals(
            listOf(
                "Windows.Foundation.Collections.IVector<Windows.Foundation.IReference<String>>",
                "Windows.Foundation.IReference<String>",
            ),
            typeNames,
        )
    }

    @Test
    fun generic_instantiation_worklist_closes_inherited_shapes_without_emitting_open_declarations() {
        val model = modelIn("Sample.Foundation",
            WinRTTypeDefinition("Sample.Foundation", "IBase", WinRTTypeKind.Interface,
                genericParameterCount = 1,
                genericParameters = listOf(WinRTGenericParameterDefinition("T", 0)),
            ),
            WinRTTypeDefinition("Sample.Foundation", "IDerived", WinRTTypeKind.Interface,
                genericParameterCount = 1,
                genericParameters = listOf(WinRTGenericParameterDefinition("T", 0)),
                implementedInterfaces = listOf(WinRTInterfaceImplementationDefinition("Sample.Foundation.IBase<T0>")),
            ),
            WinRTTypeDefinition("Sample.Foundation", "IConsumer", WinRTTypeKind.Interface,
                methods = listOf(WinRTMethodDefinition("GetValue", "Sample.Foundation.IDerived<String>")),
            ),
        )

        assertEquals(
            listOf("Sample.Foundation.IDerived<String>"),
            model.semanticHelpers().genericTypeInstantiationInventory().genericTypeInstantiations.map { it.type.typeName },
        )
        val closedWorklist = model.semanticHelpers().genericInstantiationWorklist().pending.map { it.type.typeName }
        assertEquals(listOf("Sample.Foundation.IBase<String>", "Sample.Foundation.IDerived<String>"), closedWorklist)
        assertFalse(closedWorklist.any { typeName -> typeName.contains("T0") })
    }

    @Test
    fun semantic_helpers_render_signature_writer_fundamentals_like_reference_abi_types() {
        val helpers = WinRTMetadataModel(emptyList()).semanticHelpers()
        val cases = mapOf(
            "System.String" to "IntPtr",
            "System.Boolean" to "byte",
            "System.Char" to "ushort",
            "System.SByte" to "sbyte",
            "System.Byte" to "byte",
            "System.Int16" to "short",
            "System.UInt16" to "ushort",
            "System.Int32" to "int",
            "System.UInt32" to "uint",
            "System.Int64" to "long",
            "System.UInt64" to "ulong",
            "System.Single" to "float",
            "System.Double" to "double",
        )

        cases.forEach { (projectionTypeName, abiTypeName) ->
            val descriptor = helpers.signatureWriterDescriptor(
                WinRTMethodDefinition(
                    name = "Format",
                    returnTypeName = projectionTypeName,
                    parameters = listOf(WinRTParameterDefinition("value", projectionTypeName)),
                ),
            )

            assertEquals(projectionTypeName, descriptor.projectionReturnTypeName)
            assertEquals(abiTypeName, descriptor.abiReturnTypeName)
            assertEquals(projectionTypeName, descriptor.parameters.single().projectionTypeName)
            assertEquals(abiTypeName, descriptor.parameters.single().abiTypeName)
        }
    }

    @Test
    fun semantic_helpers_expose_raw_table_boundaries() {
        val helpers = WinRTMetadataModel(emptyList()).semanticHelpers()
        val boundaries = helpers.auxiliaryTableSemanticBoundaries(
            WinRTMetadataAuxiliaryTableInventory(
                files = listOf(
                    WinRTMetadataFileAuxiliaryTableInventory(
                        file = Path.of("sample.winmd"),
                        tables = listOf(
                            WinRTMetadataAuxiliaryTableDescriptor(0x0D, "FieldMarshal", rowCount = 1, rowSize = 4, modeled = false),
                            WinRTMetadataAuxiliaryTableDescriptor(0x19, "MethodImpl", rowCount = 2, rowSize = 6, modeled = true),
                            WinRTMetadataAuxiliaryTableDescriptor(0x28, "ManifestResource", rowCount = 1, rowSize = 12, modeled = true),
                        ),
                    ),
                ),
            ),
        )

        assertEquals(listOf("FieldMarshal", "ManifestResource", "MethodImpl"), boundaries.map { it.tableName })
        assertEquals(listOf(true, false, false), boundaries.map { it.projectionAffecting })
        assertEquals(listOf(false, true, true), boundaries.map { it.modeled })
    }

    @Test
    fun projection_inventory_mirrors_reference_namespace_traversal_inputs() {
        val iWidget = WinRTTypeDefinition("Sample.Foundation", "IWidget", WinRTTypeKind.Interface,
            events = listOf(WinRTEventDefinition("Changed", "Sample.Foundation.WidgetHandler")),
        )
        val widget = WinRTTypeDefinition("Sample.Foundation", "Widget", WinRTTypeKind.RuntimeClass,
            baseTypeName = "Sample.Foundation.BaseWidget",
            implementedInterfaces = listOf(WinRTInterfaceImplementationDefinition("Sample.Foundation.IWidget")),
            customAttributes = listOf(
                WinRTCustomAttributeDefinition("Windows.Foundation.Metadata.ExperimentalAttribute"),
            ),
        )
        val model = modelOf(
            namespaceOf("Sample.Foundation",
                WinRTTypeDefinition("Sample.Foundation", "BaseWidget", WinRTTypeKind.RuntimeClass),
                iWidget,
                WinRTTypeDefinition("Sample.Foundation", "WidgetHandler", WinRTTypeKind.Delegate),
                WinRTTypeDefinition("Sample.Foundation", "WidgetMode", WinRTTypeKind.Enum),
                WinRTTypeDefinition("Sample.Foundation", "WidgetContract", WinRTTypeKind.Struct, isApiContract = true),
                WinRTTypeDefinition("Sample.Foundation", "WidgetAttribute", WinRTTypeKind.RuntimeClass, isAttributeType = true),
                widget,
                WinRTTypeDefinition("Sample.Foundation", "Hidden", WinRTTypeKind.Interface),
            ),
            namespaceOf("Microsoft.UI.Xaml.Interop",
                WinRTTypeDefinition("Microsoft.UI.Xaml.Interop", "IBindableVectorView", WinRTTypeKind.Interface),
                WinRTTypeDefinition("Microsoft.UI.Xaml.Interop", "IBindableVector", WinRTTypeKind.Interface),
            ),
        )
        val context = WinRTMetadataProjectionContext(
            sources = emptyList(),
            include = setOf("Sample.Foundation", "Microsoft.UI.Xaml.Interop"),
            exclude = setOf("Sample.Foundation.Hidden"),
            additionExclude = setOf("Microsoft.UI.Xaml"),
            component = true,
        )

        val inventory = model.projectionInventory(context)
        val sample = inventory.namespaces.first { it.namespace == "Sample.Foundation" }
        val xaml = inventory.namespaces.first { it.namespace == "Microsoft.UI.Xaml.Interop" }

        assertEquals(listOf("BaseWidget", "Widget", "WidgetAttribute"), sample.classes.map { it.name })
        assertEquals(listOf("Hidden", "IWidget"), sample.interfaces.map { it.name })
        assertEquals(listOf("WidgetMode"), sample.enums.map { it.name })
        assertEquals(listOf("WidgetContract"), sample.structs.map { it.name })
        assertEquals(listOf("WidgetHandler"), sample.delegates.map { it.name })
        assertEquals(listOf("BaseWidget", "IWidget", "Widget", "WidgetAttribute", "WidgetContract", "WidgetHandler", "WidgetMode"), sample.projectedTypes.map { it.type.name })
        assertEquals(
            listOf(WinRTSkippedTypeReason.Filtered, WinRTSkippedTypeReason.Attribute, WinRTSkippedTypeReason.ApiContract),
            sample.skippedTypes.map { it.reason },
        )
        assertEquals(true, sample.additionsIncluded)
        assertEquals(true, sample.requiresAbi)
        assertEquals(listOf("Microsoft.UI.Xaml.Interop.IBindableVector", "Microsoft.UI.Xaml.Interop.IBindableVectorView"), xaml.skippedTypes.map { it.type.qualifiedName })
        assertEquals(listOf(WinRTSkippedTypeReason.MappedType, WinRTSkippedTypeReason.MappedType), xaml.skippedTypes.map { it.reason })
        assertEquals(false, xaml.additionsIncluded)
        assertEquals(listOf(WinRTBaseTypeMapping("Sample.Foundation.Widget", "Sample.Foundation.BaseWidget")), inventory.baseTypeMappings)
        assertEquals(listOf("Sample.Foundation.WidgetHandler"), inventory.eventSourceMappings.map { it.eventTypeName })
        assertEquals(listOf("_EventSource_Sample_Foundation_WidgetHandler"), inventory.eventSourceMappings.map { it.sourceClassName })
        assertEquals(
            listOf(
                "Sample.Foundation.BaseWidget",
                "Sample.Foundation.IWidget",
                "Sample.Foundation.Widget",
                "Sample.Foundation.WidgetHandler",
                "Sample.Foundation.WidgetMode",
            ),
            inventory.authoredMetadataTypeMappings.map { it.projectedTypeName },
        )
        assertEquals(
            listOf(
                "ABI.Sample.Foundation.BaseWidget",
                "ABI.Sample.Foundation.IWidget",
                "ABI.Sample.Foundation.Widget",
                "ABI.Sample.Foundation.WidgetHandler",
                "ABI.Sample.Foundation.WidgetMode",
            ),
            inventory.authoredMetadataTypeMappings.map { it.metadataTypeName },
        )
        assertEquals(
            listOf("Windows.Foundation.Metadata.Experimental"),
            sample.projectedTypes.single { it.type.name == "Widget" }.projectedAttributes.map { it.projectedTypeName },
        )
        assertEquals(true, inventory.projectionFileWritten)
        assertEquals(
            listOf("WinRTEventHelpers.cs", "WinRTBaseTypeMappingHelper.cs", "AuthoringMetadataTypeMappingHelper.cs"),
            inventory.helperOutputs.requiredHelperFileNames,
        )
        assertEquals(true, inventory.helperOutputs.baseStringHelpersRequired)
        assertEquals(false, inventory.helperOutputs.comInteropHelpersRequired)
    }

    @Test
    fun projection_surface_filter_includes_transitive_signature_and_activation_dependencies() {
        val model = modelOf(
            namespaceOf("Microsoft.UI.Xaml",
                WinRTTypeDefinition("Microsoft.UI.Xaml", "Window", WinRTTypeKind.RuntimeClass,
                    baseTypeName = "Microsoft.UI.Xaml.DependencyObject",
                    defaultInterfaceName = "Microsoft.UI.Xaml.IWindow",
                    implementedInterfaces = listOf(WinRTInterfaceImplementationDefinition("Microsoft.UI.Xaml.IWindow")),
                    activation = WinRTActivationShape(
                        activatableFactoryInterfaceName = "Microsoft.UI.Xaml.IWindowFactory",
                        staticInterfaceNames = listOf("Microsoft.UI.Xaml.IWindowStatics"),
                    ),
                    methods = listOf(
                        WinRTMethodDefinition("SetIcon", "Void",
                            parameters = listOf(WinRTParameterDefinition("value", "Windows.Foundation.Uri")),
                        ),
                    ),
                ),
                WinRTTypeDefinition("Microsoft.UI.Xaml", "DependencyObject", WinRTTypeKind.RuntimeClass),
                WinRTTypeDefinition("Microsoft.UI.Xaml", "IWindow", WinRTTypeKind.Interface,
                    properties = listOf(WinRTPropertyDefinition("Content", "Windows.Foundation.IInspectable")),
                    events = listOf(
                        WinRTEventDefinition(
                            "Closed",
                            "Windows.Foundation.TypedEventHandler<Microsoft.UI.Xaml.Window,Windows.Foundation.IInspectable>",
                        ),
                    ),
                ),
                WinRTTypeDefinition("Microsoft.UI.Xaml", "IWindowFactory", WinRTTypeKind.Interface),
                WinRTTypeDefinition("Microsoft.UI.Xaml", "IWindowStatics", WinRTTypeKind.Interface),
            ),
            namespaceOf("Windows.Foundation",
                WinRTTypeDefinition("Windows.Foundation", "IInspectable", WinRTTypeKind.Interface),
                WinRTTypeDefinition("Windows.Foundation", "TypedEventHandler", WinRTTypeKind.Delegate, genericParameterCount = 2),
                WinRTTypeDefinition("Windows.Foundation", "Uri", WinRTTypeKind.RuntimeClass),
            ),
        )

        val filtered = model.filterProjectionSurface(namespaces = setOf("Microsoft"))

        assertEquals(
            listOf(
                "Microsoft.UI.Xaml.DependencyObject",
                "Microsoft.UI.Xaml.IWindow",
                "Microsoft.UI.Xaml.IWindowFactory",
                "Microsoft.UI.Xaml.IWindowStatics",
                "Microsoft.UI.Xaml.Window",
                "Windows.Foundation.IInspectable",
                "Windows.Foundation.TypedEventHandler",
                "Windows.Foundation.Uri",
            ),
            filtered.namespaces.flatMap { namespace -> namespace.types.map(WinRTTypeDefinition::qualifiedName) },
        )
    }

    @Test
    fun projection_surface_filter_matches_dotted_boundaries_with_large_identity_sets() {
        // CsWinRT main.cpp uses the metadata reader filter at root selection. This Kotlin
        // compile-surface filter retains its existing exact-or-dotted-prefix semantics.
        val names = listOf("Sample.Type", "Sample.Type.Nested", "Sample.Types", "Sample.Other", "Else.Type")
        val model = WinRTMetadataModel(names.groupBy { it.substringBeforeLast('.') }.map { (namespace, qualifiedNames) ->
            WinRTNamespace(namespace, qualifiedNames.map { WinRTTypeDefinition(
                namespace = namespace, name = it.substringAfterLast('.'), kind = WinRTTypeKind.Struct,
            ) })
        })
        val identities = (0 until 20_000).mapTo(mutableSetOf()) { "Dependency.Type$it" } + " Sample.Type "
        val filtered = model.filterProjectionSurface(types = identities, excludedTypes = setOf("Sample.Type.Nested"))
        assertEquals(listOf("Sample.Type"), filtered.namespaces.flatMap { it.types }.map { it.qualifiedName })
        assertEquals(listOf("Sample.Type", "Sample.Type.Nested"),
            model.filterProjectionSurface(types = identities).namespaces.flatMap { it.types }.map { it.qualifiedName })
    }

    @Test
    fun projection_surface_filter_reuses_normalized_signatures_but_resolves_layouts_after_exclusions() {
        fun token(namespace: String, primitive: String) = WinRTTypeDefinition(namespace, "Token", WinRTTypeKind.Struct,
            fields = listOf(WinRTFieldDefinition("Value", primitive)))
        val packet = WinRTTypeDefinition("App", "Packet", WinRTTypeKind.Struct,
            fields = listOf(WinRTFieldDefinition("Member", "Token")))
        val base = WinRTTypeDefinition("Other", "Base", WinRTTypeKind.RuntimeClass)
        val child = WinRTTypeDefinition("App", "Child", WinRTTypeKind.RuntimeClass, baseTypeName = base.qualifiedName)
        val model = WinRTMetadataModel(listOf(
            WinRTNamespace("", listOf(token("", "Int64"))),
            WinRTNamespace("App", listOf(token("App", "Int32"), packet, child)),
            WinRTNamespace("Other", listOf(base)),
        ), listOf(WinRTWindowsSdkSelection("10.0.1.0", emptyList()))).normalized()
        val filter = WinRTProjectionSurfaceFilter(namespaces = setOf("App"), excludedTypes = setOf("Token", "Other.Base"))
        fun WinRTMetadataModel.packet() = namespaces.single { it.name == "App" }.types.single { it.name == "Packet" }

        // The global Token shadows App.Token until explicitly excluded.
        assertEquals(8, model.packet().abiSize)
        val filtered = model.filterProjectionSurface(filter)
        assertEquals(4, filtered.packet().abiSize)
        assertEquals(4, filtered.packet().fields.single().abiSize)
        assertEquals("App", filtered.namespaces.single().name)
        assertTrue(filtered.windowsSdkSelections.isEmpty())
        assertEquals(model.copy().filterProjectionSurface(filter), filtered)

        val raw = model.copy(namespaces = listOf(WinRTNamespace("App", listOf(child, child))))
        assertEquals("Child", raw.filterProjectionSurface(filter).namespaces.single().types.single().name)
    }

    @Test
    fun projection_surface_filter_excluded_namespace_wins_over_explicit_root_include() {
        val model = modelOf(
            namespaceOf("Windows.UI.Xaml",
                WinRTTypeDefinition("Windows.UI.Xaml", "Hidden", WinRTTypeKind.RuntimeClass),
            ),
            namespaceOf("Windows.UI.Xaml.Interop",
                WinRTTypeDefinition("Windows.UI.Xaml.Interop", "Type", WinRTTypeKind.Struct),
            ),
        )

        val filtered = model.filterProjectionSurface(
            namespaces = setOf("Windows.UI.Xaml.Interop"),
            types = setOf("Windows.UI.Xaml.Interop.Type"),
            excludedNamespaces = setOf("Windows"),
        )

        assertEquals(
            emptyList<String>(),
            filtered.namespaces.flatMap { namespace -> namespace.types.map(WinRTTypeDefinition::qualifiedName) },
        )
    }

    @Test
    fun projection_surface_filter_keeps_referenced_dependencies_inside_excluded_namespaces() {
        val model = modelOf(
            namespaceOf("Microsoft.UI.Xaml",
                WinRTTypeDefinition("Microsoft.UI.Xaml", "Window", WinRTTypeKind.RuntimeClass,
                    methods = listOf(
                        WinRTMethodDefinition("SetPresenter", "Void",
                            parameters = listOf(
                                WinRTParameterDefinition("presenter", "Microsoft.UI.Composition.Compositor"),
                                WinRTParameterDefinition("input", "Windows.UI.Input.PointerPoint"),
                            ),
                        ),
                    ),
                    properties = listOf(
                        WinRTPropertyDefinition("Scaling", "Windows.UI.ViewManagement.ViewManagementViewScalingContract"),
                    ),
                ),
            ),
            namespaceOf("Microsoft.UI.Composition",
                WinRTTypeDefinition("Microsoft.UI.Composition", "Compositor", WinRTTypeKind.RuntimeClass),
            ),
            namespaceOf("Windows.UI.Input",
                WinRTTypeDefinition("Windows.UI.Input", "PointerPoint", WinRTTypeKind.RuntimeClass),
            ),
            namespaceOf("Windows.UI.ViewManagement",
                WinRTTypeDefinition("Windows.UI.ViewManagement", "ViewManagementViewScalingContract", WinRTTypeKind.Struct,
                    isApiContract = true,
                ),
            ),
        )

        val filtered = model.filterProjectionSurface(
            namespaces = setOf("Microsoft"),
            excludedNamespaces = setOf("Windows"),
        )

        assertEquals(
            listOf(
                "Microsoft.UI.Composition.Compositor",
                "Microsoft.UI.Xaml.Window",
                "Windows.UI.Input.PointerPoint",
                "Windows.UI.ViewManagement.ViewManagementViewScalingContract",
            ),
            filtered.namespaces.flatMap { namespace -> namespace.types.map(WinRTTypeDefinition::qualifiedName) },
        )
    }

    @Test
    fun projection_surface_filter_keeps_type_name_dependencies_when_signature_is_unknown() {
        val model = modelOf(
            namespaceOf("Microsoft.UI.Xaml",
                WinRTTypeDefinition("Microsoft.UI.Xaml", "IFrameworkElementOverrides", WinRTTypeKind.Interface,
                    methods = listOf(
                        WinRTMethodDefinition("MeasureOverride", "Windows.Foundation.Size",
                            returnTypeSignature = WinRTTypeRef.unknown(),
                            parameters = listOf(
                                WinRTParameterDefinition("availableSize", "Windows.Foundation.Size",
                                    typeSignature = WinRTTypeRef.unknown(),
                                ),
                            ),
                        ),
                    ),
                ),
            ),
            namespaceOf("Windows.Foundation",
                WinRTTypeDefinition("Windows.Foundation", "Size", WinRTTypeKind.Struct),
            ),
        )

        val filtered = model.filterProjectionSurface(types = setOf("Microsoft.UI.Xaml.IFrameworkElementOverrides"))

        assertEquals(
            listOf("Microsoft.UI.Xaml.IFrameworkElementOverrides", "Windows.Foundation.Size"),
            filtered.namespaces.flatMap { namespace -> namespace.types.map(WinRTTypeDefinition::qualifiedName) },
        )
    }

    private fun metadataModelWithDuplicateInterfaceIids(
        leftIid: Guid?,
        rightIid: Guid?,
    ): WinRTMetadataModel =
        modelIn("Sample.Foundation",
            WinRTTypeDefinition("Sample.Foundation", "IWidget", WinRTTypeKind.Interface, iid = leftIid),
            WinRTTypeDefinition("Sample.Foundation", "IWidget", WinRTTypeKind.Interface, iid = rightIid),
        )

    @Test
    fun projection_surface_filter_keeps_required_interface_augmentation_closure() {
        val model = modelIn("Microsoft.UI.Xaml",
            WinRTTypeDefinition("Microsoft.UI.Xaml", "IResourceDictionary", WinRTTypeKind.Interface,
                iid = Guid("11111111-2222-3333-4444-555555555555"),
            ),
            WinRTTypeDefinition("Microsoft.UI.Xaml", "IResourceDictionaryMap", WinRTTypeKind.Interface,
                iid = Guid("22222222-3333-4444-5555-666666666666"),
                implementedInterfaces = listOf(
                    WinRTInterfaceImplementationDefinition("Microsoft.UI.Xaml.IResourceDictionary"),
                ),
            ),
            WinRTTypeDefinition("Microsoft.UI.Xaml", "ResourceDictionary", WinRTTypeKind.RuntimeClass,
                defaultInterfaceName = "Microsoft.UI.Xaml.IResourceDictionaryMap",
                implementedInterfaces = listOf(
                    WinRTInterfaceImplementationDefinition("Microsoft.UI.Xaml.IResourceDictionaryMap", isDefault = true),
                ),
            ),
        )

        val filtered = model.filterProjectionSurface(types = setOf("Microsoft.UI.Xaml.ResourceDictionary"))

        assertEquals(
            listOf(
                "Microsoft.UI.Xaml.IResourceDictionary",
                "Microsoft.UI.Xaml.IResourceDictionaryMap",
                "Microsoft.UI.Xaml.ResourceDictionary",
            ),
            filtered.namespaces.flatMap { namespace -> namespace.types.map(WinRTTypeDefinition::qualifiedName) },
        )
    }

    @Test
    fun projection_surface_filter_keeps_setter_only_exclusive_interface_peer_getter_surface() {
        val model = modelOf(
            namespaceOf("Microsoft.UI.Xaml",
                WinRTTypeDefinition("Microsoft.UI.Xaml", "IXamlRoot", WinRTTypeKind.Interface),
                WinRTTypeDefinition("Microsoft.UI.Xaml", "XamlRoot", WinRTTypeKind.RuntimeClass,
                    defaultInterfaceName = "Microsoft.UI.Xaml.IXamlRoot",
                    implementedInterfaces = listOf(
                        WinRTInterfaceImplementationDefinition("Microsoft.UI.Xaml.IXamlRoot", isDefault = true),
                    ),
                ),
            ),
            namespaceOf("Microsoft.UI.Xaml.Media",
                WinRTTypeDefinition("Microsoft.UI.Xaml.Media", "ISystemBackdrop", WinRTTypeKind.Interface),
                WinRTTypeDefinition("Microsoft.UI.Xaml.Media", "ISystemBackdropOverrides", WinRTTypeKind.Interface,
                    isExclusiveTo = true,
                    customAttributes = listOf(exclusiveTo("Microsoft.UI.Xaml.Media.SystemBackdrop")),
                    methods = listOf(
                        WinRTMethodDefinition("OnTargetConnected", "Unit",
                            parameters = listOf(
                                WinRTParameterDefinition("connectedTarget", "Microsoft.UI.Composition.ICompositionSupportsSystemBackdrop"),
                                WinRTParameterDefinition("xamlRoot", "Microsoft.UI.Xaml.XamlRoot"),
                            ),
                        ),
                    ),
                ),
                WinRTTypeDefinition("Microsoft.UI.Xaml.Media", "SystemBackdrop", WinRTTypeKind.RuntimeClass,
                    defaultInterfaceName = "Microsoft.UI.Xaml.Media.ISystemBackdrop",
                    implementedInterfaces = listOf(
                        WinRTInterfaceImplementationDefinition("Microsoft.UI.Xaml.Media.ISystemBackdrop", isDefault = true),
                        WinRTInterfaceImplementationDefinition("Microsoft.UI.Xaml.Media.ISystemBackdropOverrides", isOverridable = true),
                    ),
                ),
            ),
            namespaceOf("Microsoft.UI.Composition",
                WinRTTypeDefinition("Microsoft.UI.Composition", "IBackdropSource", WinRTTypeKind.Interface,
                    properties = listOf(
                        WinRTPropertyDefinition("SystemBackdrop", "Microsoft.UI.Xaml.Media.SystemBackdrop",
                            getterMethodName = "get_SystemBackdrop",
                        ),
                    ),
                ),
                WinRTTypeDefinition("Microsoft.UI.Composition", "ICompositionSupportsSystemBackdrop", WinRTTypeKind.Interface,
                    isExclusiveTo = true,
                    customAttributes = listOf(exclusiveTo("Microsoft.UI.Composition.CompositionTarget")),
                    properties = listOf(
                        WinRTPropertyDefinition("SystemBackdrop", "Microsoft.UI.Xaml.Media.SystemBackdrop",
                            setterMethodName = "put_SystemBackdrop",
                        ),
                    ),
                ),
                WinRTTypeDefinition("Microsoft.UI.Composition", "CompositionTarget", WinRTTypeKind.RuntimeClass,
                    defaultInterfaceName = "Microsoft.UI.Composition.IBackdropSource",
                    implementedInterfaces = listOf(
                        WinRTInterfaceImplementationDefinition("Microsoft.UI.Composition.IBackdropSource", isDefault = true),
                        WinRTInterfaceImplementationDefinition("Microsoft.UI.Composition.ICompositionSupportsSystemBackdrop"),
                    ),
                ),
            ),
        )

        val filtered = model.filterProjectionSurface(types = setOf("Microsoft.UI.Xaml.Media.SystemBackdrop"))

        assertEquals(
            listOf(
                "Microsoft.UI.Composition.CompositionTarget",
                "Microsoft.UI.Composition.IBackdropSource",
                "Microsoft.UI.Composition.ICompositionSupportsSystemBackdrop",
                "Microsoft.UI.Xaml.IXamlRoot",
                "Microsoft.UI.Xaml.XamlRoot",
                "Microsoft.UI.Xaml.Media.ISystemBackdrop",
                "Microsoft.UI.Xaml.Media.ISystemBackdropOverrides",
                "Microsoft.UI.Xaml.Media.SystemBackdrop",
            ),
            filtered.namespaces.flatMap { namespace -> namespace.types.map(WinRTTypeDefinition::qualifiedName) },
        )
    }

    @Test
    fun member_forwarding_surface_collects_setter_only_property_peer_getter_dependencies() {
        val model = modelIn("Microsoft.UI.Composition",
            WinRTTypeDefinition("Microsoft.UI.Composition", "IBackdropSource", WinRTTypeKind.Interface,
                properties = listOf(
                    WinRTPropertyDefinition("SystemBackdrop", "Microsoft.UI.Xaml.Media.SystemBackdrop",
                        getterMethodName = "get_SystemBackdrop",
                    ),
                ),
            ),
            WinRTTypeDefinition("Microsoft.UI.Composition", "ICompositionSupportsSystemBackdrop", WinRTTypeKind.Interface,
                isExclusiveTo = true,
                customAttributes = listOf(exclusiveTo("Microsoft.UI.Composition.CompositionTarget")),
                properties = listOf(
                    WinRTPropertyDefinition("SystemBackdrop", "Microsoft.UI.Xaml.Media.SystemBackdrop",
                        setterMethodName = "put_SystemBackdrop",
                    ),
                ),
            ),
            WinRTTypeDefinition("Microsoft.UI.Composition", "CompositionTarget", WinRTTypeKind.RuntimeClass,
                defaultInterfaceName = "Microsoft.UI.Composition.IBackdropSource",
                implementedInterfaces = listOf(
                    WinRTInterfaceImplementationDefinition("Microsoft.UI.Composition.IBackdropSource", isDefault = true),
                    WinRTInterfaceImplementationDefinition("Microsoft.UI.Composition.ICompositionSupportsSystemBackdrop"),
                ),
            ),
        )
        val typesByName = model.namespaces
            .flatMap(WinRTNamespace::types)
            .associateBy(WinRTTypeDefinition::qualifiedName)
        val setterInterface = typesByName.getValue("Microsoft.UI.Composition.ICompositionSupportsSystemBackdrop")

        assertEquals(
            setOf("Microsoft.UI.Composition.CompositionTarget", "Microsoft.UI.Composition.IBackdropSource"),
            setterInterface.forwardedProjectionDependencyTypeNames(typesByName),
        )
    }

    @Test
    fun projection_inventory_tracks_reference_namespace_additions_for_generated_namespaces() {
        val model = modelOf(
            namespaceOf("Windows.Foundation",
                WinRTTypeDefinition("Windows.Foundation", "AsyncStatus", WinRTTypeKind.Enum),
            ),
            namespaceOf("Microsoft.UI.Xaml.Media.Animation",
                WinRTTypeDefinition("Microsoft.UI.Xaml.Media.Animation", "Timeline", WinRTTypeKind.RuntimeClass),
            ),
            namespaceOf("Windows.UI.Xaml.Controls.Primitives",
                WinRTTypeDefinition("Windows.UI.Xaml.Controls.Primitives", "SelectorItem", WinRTTypeKind.RuntimeClass),
            ),
            namespaceOf("Microsoft.UI",
                WinRTTypeDefinition("Microsoft.UI", "WindowId", WinRTTypeKind.Struct),
            ),
            namespaceOf("Sample.Foundation",
                WinRTTypeDefinition("Sample.Foundation", "Widget", WinRTTypeKind.RuntimeClass),
            ),
        )

        val inventory = model.projectionInventory(
            WinRTMetadataProjectionContext(
                sources = emptyList(),
                include = setOf(
                    "Windows.Foundation",
                    "Microsoft.UI",
                    "Microsoft.UI.Xaml",
                    "Windows.UI.Xaml.Controls.Primitives",
                ),
                additionExclude = setOf("Microsoft.UI.Xaml.Media.Animation"),
            ),
        )

        assertEquals(
            listOf("Microsoft.UI", "Windows.Foundation", "Windows.UI.Xaml.Controls.Primitives"),
            inventory.namespaceAdditions.map { it.namespace },
        )
        assertEquals(
            listOf(
                "strings/additions/Windows.Foundation/AsyncInfo.kt",
                "strings/additions/Windows.Foundation/AsyncInfoIdGenerator.kt",
                "strings/additions/Windows.Foundation/ExceptionDispatchHelper.kt",
                "strings/additions/Windows.Foundation/ITaskAwareAsyncInfo.kt",
                "strings/additions/Windows.Foundation/TaskToAsyncActionAdapter.kt",
                "strings/additions/Windows.Foundation/TaskToAsyncActionWithProgressAdapter.kt",
                "strings/additions/Windows.Foundation/TaskToAsyncInfoAdapter.kt",
                "strings/additions/Windows.Foundation/TaskToAsyncOperationAdapter.kt",
                "strings/additions/Windows.Foundation/TaskToAsyncOperationWithProgressAdapter.kt",
                "strings/additions/Windows.Foundation/Windows.Foundation.kt",
                "strings/additions/Windows.Foundation/Windows.Foundation.SR.kt",
            ),
            inventory.namespaceAdditions.single { it.namespace == "Windows.Foundation" }.sourceFiles,
        )
        assertEquals(
            listOf("strings/additions/Windows.UI.Xaml.Controls/Windows.UI.Xaml.Controls.Primitives.kt"),
            inventory.namespaceAdditions.single { it.namespace == "Windows.UI.Xaml.Controls.Primitives" }.sourceFiles,
        )
        assertEquals(
            listOf("microsoft.ui.Win32Interop"),
            inventory.namespaceAdditions.single { it.namespace == "Microsoft.UI" }.generatedTypeNames,
        )
        assertEquals(true, inventory.helperOutputs.namespaceAdditionsRequired)
        assertTrue("WinRTNamespaceAdditions.kt" in inventory.helperOutputs.requiredHelperFileNames)
    }

    @Test
    fun projection_inventory_resolves_prefixes_per_build_and_rechecks_its_input_sets() {
        val include = object : AbstractSet<String>() {
            var scans = 0
            var prefix = "  Sample.Left  "
            override val size = 1
            override fun iterator(): Iterator<String> {
                scans++
                return listOf(prefix).iterator()
            }
        }
        val model = WinRTMetadataModel(listOf("Sample.Left", "Sample.Right").map { namespace ->
            WinRTNamespace(namespace, List(32) { WinRTTypeDefinition(namespace, "Value$it", WinRTTypeKind.Struct) })
        })
        val builder = WinRTMetadataProjectionInventoryBuilder.create(model, WinRTMetadataProjectionContext(
            sources = emptyList(), include = include, additionExclude = setOf(" Sample.Left "),
        ))
        val first = builder.build()
        assertEquals(listOf(32, 0), first.namespaces.map { it.projectedTypes.size })
        assertFalse(first.namespaces.first().additionsIncluded)
        assertTrue("Repeated include normalization: ${include.scans}", include.scans < 32)
        include.prefix = "Sample.Right"
        val second = builder.build()
        assertEquals(listOf(0, 32), second.namespaces.map { it.projectedTypes.size })
        assertTrue(second.namespaces.last().additionsIncluded)
    }

    @Test
    fun projection_inventory_uses_exact_type_selection_to_trigger_namespace_additions_without_local_metadata() {
        val inventory = WinRTMetadataModel(namespaces = emptyList()).projectionInventory(
            WinRTMetadataProjectionContext(
                sources = emptyList(),
                include = setOf("Microsoft.UI.Windowing.AppWindow"),
            ),
        )

        assertEquals(
            listOf("microsoft.ui.Win32Interop"),
            inventory.namespaceAdditions.flatMap { addition -> addition.generatedTypeNames },
        )
        assertFalse(inventory.namespaceAdditions.any { addition -> addition.namespace == "WinRT.Interop" })
    }

    @Test
    fun windows_projection_namespace_triggers_winrt_interop_source_additions() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                namespaceOf("Windows.Foundation",
                    WinRTTypeDefinition("Windows.Foundation", "IStringable", WinRTTypeKind.Interface),
                ),
            ),
            windowsSdkSelections = windowsSdkSelections(1),
        )

        val inventory = model.projectionInventory(
            WinRTMetadataProjectionContext(
                sources = listOf(WinRTMetadataSource.windowsSdk(version = "10.0.10240.0")),
                include = setOf("Windows.Foundation"),
            ),
        )

        assertEquals(
            listOf("winrt.interop.InitializeWithWindow", "winrt.interop.WindowNative"),
            inventory.namespaceAdditions.single { it.namespace == "WinRT.Interop" }.generatedTypeNames,
        )
    }

    @Test
    fun windows_com_interop_adapters_follow_public_uac_boundaries() {
        val expectedUac1 = setOf(
            "windows.applicationmodel.datatransfer.DataTransferManagerInterop",
            "windows.applicationmodel.datatransfer.dragdrop.core.DragDropManagerInterop",
            "windows.graphics.printing.PrintManagerInterop",
            "windows.media.SystemMediaTransportControlsInterop",
            "windows.media.playto.PlayToManagerInterop",
            "windows.security.authentication.web.core.WebAuthenticationCoreManagerInterop",
            "windows.security.credentials.ui.UserConsentVerifierInterop",
            "windows.ui.applicationsettings.AccountsSettingsPaneInterop",
            "windows.ui.viewmanagement.InputPaneInterop",
            "windows.ui.viewmanagement.UIViewSettingsInterop",
            "winrt.interop.InitializeWithWindow",
            "winrt.interop.WindowNative",
        )
        val expectedByUac = mapOf(
            1 to expectedUac1,
            2 to expectedUac1 + "windows.ui.input.spatial.SpatialInteractionManagerInterop",
            3 to expectedUac1 + setOf(
                "windows.ui.input.spatial.SpatialInteractionManagerInterop",
                "windows.ui.input.RadialControllerConfigurationInterop",
                "windows.ui.input.RadialControllerInterop",
            ),
            4 to expectedUac1 + setOf(
                "windows.ui.input.spatial.SpatialInteractionManagerInterop",
                "windows.ui.input.RadialControllerConfigurationInterop",
                "windows.ui.input.RadialControllerInterop",
                "windows.ui.input.core.RadialControllerIndependentInputSourceInterop",
            ),
        )
        val expectedUac14 = expectedByUac.getValue(4)
        val expectedUac15 = expectedUac14 + "windows.graphics.display.DisplayInformationInterop"

        (expectedByUac + mapOf(14 to expectedUac14, 15 to expectedUac15)).forEach { (uac, expected) ->
            val inventory = comInteropAdapterModel(uac).projectionInventory(comInteropProjectionContext())

            assertEquals("Unexpected helper set for UAC $uac", expected, inventory.generatedSourceAdditionTypeNames())
        }
    }

    @Test
    fun windows_com_interop_adapters_require_an_explicit_windows_sdk_source() {
        val model = comInteropAdapterModel(15)
        val pathContext = comInteropProjectionContext(
            sources = listOf(WinRTMetadataSource.path(Path.of("Windows.winmd"))),
        )

        assertEquals(emptySet<String>(), model.projectionInventory(pathContext).generatedSourceAdditionTypeNames())
    }

    @Test
    fun windows_com_interop_adapters_accept_an_unpinned_declared_windows_sdk_with_resolved_selection() {
        val inventory = comInteropAdapterModel(15).projectionInventory(
            comInteropProjectionContext(sources = listOf(WinRTMetadataSource.windowsSdk())),
        )

        assertTrue(
            "A declared but unpinned Windows SDK must enable the resolved UAC15 helper inventory",
            "windows.graphics.display.DisplayInformationInterop" in inventory.generatedSourceAdditionTypeNames(),
        )
    }

    @Test
    fun windows_com_interop_adapter_is_selected_for_exact_activation_type_include() {
        val inventory = comInteropAdapterModel(15).projectionInventory(
            WinRTMetadataProjectionContext(
                sources = listOf(WinRTMetadataSource.windowsSdk(version = "10.0.22621.0")),
                include = setOf("Windows.Graphics.Display.DisplayInformation"),
            ),
        )

        assertTrue(
            "Exact activation-type selection must retain DisplayInformationInterop",
            "windows.graphics.display.DisplayInformationInterop" in inventory.generatedSourceAdditionTypeNames(),
        )
    }

    @Test
    fun windows_com_interop_adapters_resolve_loaded_generic_typedef_by_base_name_and_arity() {
        val winmd = Files.createTempFile(temporary.root.toPath(), "kotlin-winrt-com-interop-generic-prerequisite-", ".winmd")
        WinRTPortableExecutableMetadataWriter.writeProjectionFixtureWinmd(
            assemblyName = "Windows.Foundation.UniversalApiContract",
            interfaces = listOf(
                WinRTPortableExecutableInterfaceDescriptor(
                    interfaceName = "Windows.Foundation.IAsyncOperation`1",
                    iid = "00000000-0000-0000-0000-000000000001",
                ),
                WinRTPortableExecutableInterfaceDescriptor(
                    interfaceName = "Windows.Graphics.Printing.IPrintManager",
                    iid = "00000000-0000-0000-0000-000000000002",
                ),
            ),
            runtimeClasses = listOf(
                WinRTAuthoredRuntimeClassDescriptor(
                    runtimeClassName = "Windows.Graphics.Printing.PrintManager",
                    interfaceNames = listOf("Windows.Graphics.Printing.IPrintManager"),
                ),
            ),
            outputFile = winmd,
        )
        val loaded = WinRTMetadataLoader.load(winmd)
        val asyncOperation = loaded.namespaces
            .single { namespace -> namespace.name == "Windows.Foundation" }
            .types
            .single { type -> type.name == "IAsyncOperation" }
        assertEquals("Windows.Foundation.IAsyncOperation", asyncOperation.qualifiedName)
        assertEquals(1, asyncOperation.genericParameterCount)
        val model = loaded.copy(windowsSdkSelections = windowsSdkSelections(1)).normalized()

        val inventory = model.projectionInventory(
            WinRTMetadataProjectionContext(
                sources = listOf(WinRTMetadataSource.windowsSdk(version = "10.0.10240.0")),
                include = setOf("Windows.Graphics.Printing"),
            ),
        )

        assertTrue(
            "windows.graphics.printing.PrintManagerInterop" in inventory.generatedSourceAdditionTypeNames(),
        )
    }

    @Test
    fun windows_com_interop_adapters_fail_closed_when_the_declared_sdk_has_no_uac() {
        val model = comInteropAdapterModel(15).copy(
            windowsSdkSelections = listOf(
                WinRTWindowsSdkSelection(
                    version = "10.0.22621.0",
                    contracts = listOf(WinRTWindowsSdkContract("Windows.Foundation.FoundationContract", "4.0.0.0")),
                ),
            ),
        )

        val failure = runCatching {
            model.projectionInventory(comInteropProjectionContext())
        }.exceptionOrNull()

        assertTrue(failure is IllegalArgumentException)
        assertTrue(failure?.message.orEmpty().contains("Windows.Foundation.UniversalApiContract"))
    }

    @Test
    fun windows_com_interop_adapters_follow_addition_exclude_prefixes() {
        val inventory = comInteropAdapterModel(15).projectionInventory(
            comInteropProjectionContext(additionExclude = setOf("Windows.UI.Input")),
        )

        assertEquals(
            setOf(
                "windows.ui.input.RadialControllerConfigurationInterop",
                "windows.ui.input.RadialControllerInterop",
                "windows.ui.input.core.RadialControllerIndependentInputSourceInterop",
                "windows.ui.input.spatial.SpatialInteractionManagerInterop",
            ),
            comInteropAdapterModel(15).projectionInventory(comInteropProjectionContext()).generatedSourceAdditionTypeNames() -
                inventory.generatedSourceAdditionTypeNames(),
        )
    }

    @Test
    fun windows_com_interop_adapters_report_missing_required_projected_types() {
        val model = comInteropAdapterModel(1, omittedTypeNames = setOf("Windows.UI.ViewManagement.InputPane"))

        val failure = runCatching {
            model.projectionInventory(comInteropProjectionContext())
        }.exceptionOrNull()

        assertTrue(failure is IllegalArgumentException)
        assertTrue(failure?.message.orEmpty().contains("InputPaneInterop"))
        assertTrue(failure?.message.orEmpty().contains("Windows.UI.ViewManagement.InputPane"))
    }

    @Test
    fun projection_helper_outputs_follow_reference_target_and_filter_conditions() {
        val model = modelOf(
            namespaceOf("Windows.Foundation",
                WinRTTypeDefinition("Windows.Foundation", "AsyncStatus", WinRTTypeKind.Enum),
            ),
            namespaceOf("Sample.Foundation",
                WinRTTypeDefinition("Sample.Foundation", "Point", WinRTTypeKind.Struct),
                WinRTTypeDefinition("Sample.Foundation", "IWidget", WinRTTypeKind.Interface,
                    methods = listOf(
                        WinRTMethodDefinition("GetValues", "Windows.Foundation.Collections.IVector<Sample.Foundation.Point>"),
                    ),
                ),
            ),
        )

        val netstandardInventory = model.projectionInventory(
            WinRTMetadataProjectionContext(
                sources = emptyList(),
                include = setOf("Windows", "Sample.Foundation"),
                target = WinRTMetadataTarget.NetStandard20,
            ),
        )
        val net8Inventory = model.projectionInventory(
            WinRTMetadataProjectionContext(
                sources = emptyList(),
                include = setOf("Windows", "Sample.Foundation"),
                target = WinRTMetadataTarget.Net8,
            ),
        )

        assertEquals(true, netstandardInventory.helperOutputs.comInteropHelpersRequired)
        assertEquals(true, net8Inventory.genericTypeInstantiationInventory.genericTypeInstantiations.isNotEmpty())
        assertEquals(false, netstandardInventory.helperOutputs.requiredHelperFileNames.any { it.contains("GenericTypeInstantiation") })
        assertEquals(false, net8Inventory.helperOutputs.requiredHelperFileNames.any { it.contains("GenericTypeInstantiation") })
    }

    @Test
    fun semantic_helpers_expose_context_manual_interface_and_class_member_merge_descriptors() {
        val getName = WinRTMethodDefinition("get_Name", "String", methodRowId = 10)
        val setName = WinRTMethodDefinition("put_Name", "Void", parameters = listOf(WinRTParameterDefinition("value", "String")), methodRowId = 11)
        val widgetInterface = WinRTTypeDefinition("Sample.Foundation", "IWidget", WinRTTypeKind.Interface,
            availability = WinRTAvailabilityMetadata(contractVersion = universalContract(1, "10.0.1.0")),
            methods = listOf(getName),
            properties = listOf(WinRTPropertyDefinition("Name", "String", getterMethodName = "get_Name")),
        )
        val widgetMutableInterface = WinRTTypeDefinition("Sample.Foundation", "IWidgetMutable", WinRTTypeKind.Interface,
            methods = listOf(setName),
            properties = listOf(WinRTPropertyDefinition("Name", "String", setterMethodName = "put_Name")),
        )
        val exclusiveInterface = WinRTTypeDefinition("Sample.Foundation", "IWidgetOverrides", WinRTTypeKind.Interface,
            isExclusiveTo = true,
        )
        val overridableExclusiveInterface = WinRTTypeDefinition("Sample.Foundation", "IWidgetOverridables", WinRTTypeKind.Interface,
            isExclusiveTo = true,
        )
        val widget = WinRTTypeDefinition("Sample.Foundation", "Widget", WinRTTypeKind.RuntimeClass,
            implementedInterfaces = listOf(
                WinRTInterfaceImplementationDefinition("Sample.Foundation.IWidget", isDefault = true),
                WinRTInterfaceImplementationDefinition("Sample.Foundation.IWidgetMutable", isOverridable = true),
                WinRTInterfaceImplementationDefinition("Sample.Foundation.IWidgetOverrides"),
                WinRTInterfaceImplementationDefinition("Sample.Foundation.IWidgetOverridables", isOverridable = true),
            ),
        )
        val bindableVector = WinRTTypeDefinition("Microsoft.UI.Xaml.Interop", "IBindableVector", WinRTTypeKind.Interface)
        val model = modelOf(
            namespaceOf("Sample.Foundation",
                widgetInterface, widgetMutableInterface, exclusiveInterface, overridableExclusiveInterface, widget
            ),
            WinRTNamespace("Microsoft.UI.Xaml.Interop", listOf(bindableVector)),
        )
        val helpers = model.semanticHelpers()
        val context = WinRTMetadataProjectionContext(
            sources = emptyList(),
            target = WinRTMetadataTarget.Net8,
            internal = true,
            embedded = true,
            publicEnums = true,
            publicExclusiveTo = false,
            idicExclusiveTo = false,
            partialFactory = true,
        )

        assertEquals("internal", helpers.projectionContextSemantics(context).internalAccessibility)
        assertEquals("public", helpers.projectionContextSemantics(context).enumAccessibility)
        assertEquals("GetActivationFactoryPartial(runtimeClassId)", helpers.projectionContextSemantics(context).partialFactoryFallbackExpression)
        assertEquals(true, helpers.isManuallyGeneratedInterface(bindableVector).manuallyGenerated)
        assertEquals(false, helpers.isCrossModuleOverridableExclusiveInterface(exclusiveInterface))
        assertEquals(true, helpers.isCrossModuleOverridableExclusiveInterface(overridableExclusiveInterface))
        assertEquals(false, helpers.typeProjectionContextDescriptor(exclusiveInterface, context).writesVtablePointer)
        assertEquals(true, helpers.typeProjectionContextDescriptor(overridableExclusiveInterface, context).writesVtablePointer)
        assertEquals(false, helpers.typeProjectionContextDescriptor(exclusiveInterface, context).supportsDynamicInterfaceCastable)
        assertEquals(
            "internal",
            helpers.typeProjectionContextDescriptor(exclusiveInterface, WinRTMetadataProjectionContext(sources = emptyList())).accessibility,
        )
        assertEquals(
            "public",
            helpers.typeProjectionContextDescriptor(
                overridableExclusiveInterface,
                WinRTMetadataProjectionContext(sources = emptyList()),
            ).accessibility,
        )

        val merge = helpers.classMemberMergeDescriptor(widget, context)
        assertEquals(
            listOf(
                "Sample.Foundation.IWidget",
                "Sample.Foundation.IWidgetMutable",
                "Sample.Foundation.IWidgetOverridables",
                "Sample.Foundation.IWidgetOverrides",
            ),
            merge.interfaceDescriptors.map { it.interfaceTypeName },
        )
        val name = merge.mergedProperties.single { it.propertyName == "Name" }
        assertEquals("String", name.propertyTypeName)
        assertEquals("_default", name.getterTarget)
        assertEquals("AsInternal(new InterfaceTag<Sample.Foundation.IWidgetMutable>())", name.setterTarget)
        assertEquals(true, name.isOverridable)
        assertEquals(true, name.isPublic)
        assertEquals(false, name.isPrivate)
        assertEquals("Sample.Foundation.IWidget", name.getterStaticCallTarget)
        assertEquals("Sample.Foundation.IWidgetMutable", name.setterStaticCallTarget)
        // A loaded WinMD stores accessors on properties, not in the ordinary
        // method list. CsWinRT's MethodSemantics merge must stay identical.
        val normalized = model.copy(namespaces = model.namespaces.map { namespace ->
            namespace.copy(types = namespace.types.map { type ->
                if (type in listOf(widgetInterface, widgetMutableInterface)) type.copy(methods = emptyList()) else type
            })
        })
        assertEquals(merge, normalized.semanticHelpers().classMemberMergeDescriptor(widget, context))
    }

    @Test
    fun semantic_helpers_expose_reference_writer_exactness_descriptors() {
        val point = WinRTTypeDefinition("Sample.Foundation", "Point", WinRTTypeKind.Struct,
            fields = listOf(WinRTFieldDefinition("X", "Single"), WinRTFieldDefinition("Y", "System.Int32")),
        )
        val eventHandler = WinRTTypeDefinition("Windows.Foundation", "EventHandler", WinRTTypeKind.Delegate,
            iid = Guid("cccccccc-cccc-cccc-cccc-cccccccccccc"),
            genericParameterCount = 1,
            genericParameters = listOf(WinRTGenericParameterDefinition("T", 0)),
            methods = listOf(
                WinRTMethodDefinition("Invoke", "Void",
                    parameters = listOf(WinRTParameterDefinition("sender", "Any"), WinRTParameterDefinition("args", "T0")),
                ),
            ),
        )
        val vector = WinRTTypeDefinition("Windows.Foundation.Collections", "IVector", WinRTTypeKind.Interface,
            iid = Guid("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa"),
            genericParameterCount = 1,
            genericParameters = listOf(WinRTGenericParameterDefinition("T", 0)),
            methods = listOf(
                WinRTMethodDefinition("GetAt", "T0", parameters = listOf(WinRTParameterDefinition("index", "UInt")), methodRowId = 6),
                WinRTMethodDefinition("add_Changed", "Void", isSpecialName = true),
            ),
            properties = listOf(WinRTPropertyDefinition("Current", "T0", getterMethodRowId = 6)),
            events = listOf(WinRTEventDefinition("Changed", "Windows.Foundation.EventHandler<T0>")),
        )
        val iWidget = WinRTTypeDefinition("Sample.Foundation", "IWidget", WinRTTypeKind.Interface,
            iid = Guid("bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb"),
            methods = listOf(
                WinRTMethodDefinition("GetValue", "String",
                    parameters = listOf(WinRTParameterDefinition("class", "Array<Int>", isInParameter = true)),
                    methodRowId = 1,
                ),
            ),
            properties = listOf(WinRTPropertyDefinition("Value", "String", getterMethodName = "GetValue")),
            events = listOf(WinRTEventDefinition("RawChanged", "Windows.Foundation.EventHandler", addMethodRowId = 3, removeMethodRowId = 4)),
        )
        val widget = WinRTTypeDefinition("Sample.Foundation", "Widget", WinRTTypeKind.RuntimeClass,
            defaultInterfaceName = "Sample.Foundation.IWidget",
            implementedInterfaces = listOf(WinRTInterfaceImplementationDefinition("Sample.Foundation.IWidget", isDefault = true)),
            baseTypeName = "Sample.Foundation.BaseWidget",
            activation = WinRTActivationShape(
                factories = listOf(
                    WinRTAttributedFactoryShape("Sample.Foundation.IWidgetFactory", WinRTAttributedFactoryKind.Activatable),
                    WinRTAttributedFactoryShape("Sample.Foundation.IWidgetStatics", WinRTAttributedFactoryKind.Static),
                ),
            ),
            gcPressureAmount = 64,
            availability = WinRTAvailabilityMetadata(contractVersion = universalContract(1, "10.0.1.0")),
            methods = listOf(
                WinRTMethodDefinition("Equals", "System.Boolean", parameters = listOf(WinRTParameterDefinition("obj", "System.Object"))),
                WinRTMethodDefinition("Equals", "Bool", parameters = listOf(WinRTParameterDefinition("obj", "Sample.Foundation.Widget"))),
                WinRTMethodDefinition("GetHashCode", "System.Int32"),
            ),
            events = listOf(WinRTEventDefinition("Changed", "Windows.Foundation.EventHandler<Sample.Foundation.Point>")),
        )
        val exclusive = WinRTTypeDefinition("Sample.Foundation", "IWidgetOverrides`1", WinRTTypeKind.Interface,
            isExclusiveTo = true,
            genericParameterCount = 1,
            genericParameters = listOf(WinRTGenericParameterDefinition("T", 0)),
        )
        val bindableVector = WinRTTypeDefinition("Microsoft.UI.Xaml.Interop", "IBindableVector", WinRTTypeKind.Interface,
            methods = listOf(WinRTMethodDefinition("GetAt", "Any")),
        )
        val model = modelOf(
            WinRTNamespace("Windows.Foundation", listOf(eventHandler)),
            WinRTNamespace("Windows.Foundation.Collections", listOf(vector)),
            WinRTNamespace("Microsoft.UI.Xaml.Interop", listOf(bindableVector)),
            namespaceOf("Sample.Foundation",
                point,
                iWidget,
                widget,
                exclusive,
                WinRTTypeDefinition("Sample.Foundation", "IUsesVector", WinRTTypeKind.Interface,
                    methods = listOf(
                        WinRTMethodDefinition("Values", "Windows.Foundation.Collections.IVector<Sample.Foundation.Point>"),
                    ),
                ),
            ),
        )
        val helpers = model.semanticHelpers()

        val objectMethods = helpers.classObjectMethodDescriptor(widget)
        assertEquals(true, objectMethods.hasObjectEqualsMethod)
        assertEquals(true, objectMethods.hasClassEqualsMethod)
        assertEquals(true, objectMethods.hasObjectHashCodeMethod)
        assertEquals(true, objectMethods.objectEquals?.returnTypeMatches)

        val inventory = helpers.collectGenericTypeInstantiationInventory(
            WinRTTypeDefinition("Sample.Foundation", "IUsesVector", WinRTTypeKind.Interface,
                methods = listOf(
                    WinRTMethodDefinition("Values", "Windows.Foundation.Collections.IVector<Sample.Foundation.Point>"),
                ),
            ),
        )
        assertEquals(
            "Windows_Foundation_Collections_IVector_Sample_Foundation_Point_",
            inventory.genericTypeInstantiations.single().instantiationClassName,
        )
        val fixedPointInstantiations = helpers.genericInstantiationWorklist().pending.map { it.instantiationClassName }
        assertTrue("Windows_Foundation_Collections_IVector_Sample_Foundation_Point_" in fixedPointInstantiations)
        assertTrue("Windows_Foundation_EventHandler_Sample_Foundation_Point_" in fixedPointInstantiations)

        val typeName = helpers.typeNameDescriptor(
            exclusive,
            WinRTProjectedNameKind.Projected,
            WinRTTypeNameWriterContext(currentNamespace = "Other.Namespace", inAbiNamespace = true, component = true),
            forceNamespace = false,
        )
        assertEquals(true, typeName.rewritesExclusiveProjectedToCcw)
        assertEquals("IWidgetOverrides", typeName.genericArityStrippedName)
        assertEquals("ABI.Impl.Sample.Foundation.IWidgetOverridesCcw<T>", typeName.renderedName)

        val eventHelper = helpers.eventHelperSubclassDescriptors(widget).single()
        assertEquals("Windows.Foundation.EventHandler<Sample.Foundation.Point>", eventHelper.eventTypeName)
        assertEquals("EventHandlerEventSource", eventHelper.sourceClassName)
        assertEquals(listOf("Sample.Foundation.Point"), eventHelper.genericArgumentTypeNames)
        assertEquals(true, eventHelper.usesSharedEventHandlerSource)

        val platform = helpers.platformGuardDescriptor(widget.qualifiedName, widget.availability)
        assertEquals(true, platform.checkPlatform)
        assertEquals("[SupportedOSPlatform(\"windows10.0.1.0\")]", platform.platformAttribute)
        assertEquals(false, platform.suppressesDuplicatePlatform)
        assertEquals(true, helpers.platformGuardDescriptor(widget.qualifiedName, widget.availability, inheritedPlatform = "10.0.1.0").suppressesDuplicatePlatform)

        val signature = helpers.signatureWriterDescriptor(iWidget.methods.single())
        assertEquals("`class`", signature.parameters.single().escapedName)
        assertEquals(true, signature.parameters.single().expandsArrayLength)
        assertEquals("Array<Int>", signature.parameters.single().projectionTypeName)

        val eventInvoke = helpers.eventInvokeDescriptor(iWidget, iWidget.events.single())
        assertEquals("Invoke", eventInvoke.invokeMethodName)
        assertEquals(3, eventInvoke.sourceTableAddIndex)
        assertEquals(false, eventInvoke.isStatic)

        val marshaler = helpers.abiMarshalerPlanDescriptor(iWidget.methods.single())
        assertEquals("GetValue", marshaler.methodName)
        assertEquals(true, marshaler.requiresDispose)
        assertEquals(listOf("__return_value__", "`class`"), marshaler.marshalers.map { it.name })
        listOf("Unit", "Void", "System.Void").forEach { voidTypeName ->
            val voidMarshaler = helpers.abiMarshalerPlanDescriptor(WinRTMethodDefinition("Close", voidTypeName))
            assertEquals(emptyList<String>(), voidMarshaler.marshalers.map { it.name })
        }

        val factory = helpers.factorySurfaceDescriptor(widget)
        assertEquals("Sample.Foundation.IWidget", factory.defaultInterfaceName)
        assertEquals(listOf("Sample.Foundation.IWidgetFactory"), factory.constructorFactories)
        assertEquals(listOf("Sample.Foundation.IWidgetStatics"), factory.staticMemberTargets)
        assertEquals(64, factory.gcPressureAmount)
        val activationStaticOnlyFactory = helpers.factorySurfaceDescriptor(
            widget.copy(
                activation = WinRTActivationShape(staticInterfaceNames = listOf("Sample.Foundation.IWidgetStatics")),
            ),
        )
        assertEquals(listOf("Sample.Foundation.IWidgetStatics"), activationStaticOnlyFactory.staticMemberTargets)
        assertEquals(listOf("Sample_Foundation_IWidgetStaticsCache"), activationStaticOnlyFactory.staticFactoryCacheNames)

        val mapped = helpers.customMappedMemberOutputDescriptor(bindableVector)
        assertEquals("Microsoft.UI.Xaml.Interop.IBindableVector", mapped?.interfaceTypeName)
        assertEquals("static-abi", mapped?.callMode)
        assertEquals(true, mapped?.emitsExplicitMembers)
        val privateIdicMapped = helpers.customMappedMemberOutputDescriptor(
            bindableVector,
            context = WinRTMetadataProjectionContext(sources = emptyList(), target = WinRTMetadataTarget.NetStandard20),
            isPrivate = true,
        )
        assertEquals("idic", privateIdicMapped?.callMode)
        assertEquals(true, privateIdicMapped?.emitsPrivateMembers)

        val interfaceSignatures = helpers.interfaceMemberSignatureSetDescriptor(iWidget)
        assertEquals(listOf("GetValue"), interfaceSignatures.methodSignatures.map { it.methodName })
        assertEquals(listOf("Value"), interfaceSignatures.propertyNames)
        assertEquals(emptyList<String>(), interfaceSignatures.newPropertyNames)

        val guid = helpers.guidSignatureDescriptor(vector)
        assertEquals("AAAAAAAA-AAAA-AAAA-AAAA-AAAAAAAAAAAA", guid.guidText)
        assertEquals("{aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa}", guid.signatureFragment)
        assertEquals(16, guid.guidBytes.size)
        assertEquals("delegate({cccccccc-cccc-cccc-cccc-cccccccccccc})", helpers.guidSignatureDescriptor(eventHandler).signatureFragment)
        assertEquals("struct(Sample.Foundation.Point;f4;i4)", helpers.guidSignatureDescriptor(point).signatureFragment)
        assertEquals("rc(Sample.Foundation.Widget;{bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb})", helpers.guidSignatureDescriptor(widget).signatureFragment)

        val vtable = helpers.vtableWriterDescriptor(iWidget)
        assertEquals(listOf("GetValue_0"), vtable.methods.map { it.vmethodName })
        assertEquals(true, vtable.usesFunctionPointers)

        val mixedInterface = WinRTTypeDefinition("Sample.Foundation", "IMixedStatics", WinRTTypeKind.Interface,
            methods = listOf(WinRTMethodDefinition("Start", "Unit", methodRowId = 101)),
            properties = listOf(
                WinRTPropertyDefinition("Current", "Sample.Foundation.Widget",
                    getterMethodName = "get_Current",
                    getterMethodRowId = 100,
                ),
            ),
        )
        val mixedVtable = helpers.vtableWriterDescriptor(mixedInterface)
        assertEquals(listOf("Start_1"), mixedVtable.methods.map { it.vmethodName })
        assertEquals(listOf(7), mixedVtable.methods.map { it.slotIndex })

        // Descriptor order follows normalized rows. Delegate caches follow the input methods.
        val overloaded = mixedInterface.copy(methods = listOf(
            WinRTMethodDefinition("Start", "Unit", listOf(WinRTParameterDefinition("item", "String")), methodRowId = 108),
            WinRTMethodDefinition("get_Current", "Sample.Foundation.Widget", methodRowId = 99),
            WinRTMethodDefinition("Stop", "Unit"),
            mixedInterface.methods.single(),
        ))
        val ordered = helpers.vtableWriterDescriptor(overloaded)
        assertEquals(listOf("get_Current_0", "Start_1", "Start_2", "Stop_3"), ordered.methods.map { it.vmethodName })
        assertEquals(listOf("_Start_2", "_get_Current_0", "_Stop_3", "_Start_1"), ordered.delegateCacheNames)
        assertEquals(ordered.methods[2], helpers.methodVtableDescriptor(overloaded, overloaded.methods.first()))

        val declaration = helpers.typeDeclarationDescriptor(widget)
        assertEquals(true, declaration.writesAbiDeclaration)
        assertEquals(true, declaration.writesWrapperDeclaration)

        val objectReference = helpers.objectReferenceSurfaceDescriptor(widget)
        assertEquals(true, objectReference.hasRcwFactory)
        assertEquals(true, "Sample.Foundation.IWidget" in objectReference.inheritanceTypeNames)

        val invoke = helpers.managedAbiInvokeDescriptor("GetValue", iWidget.methods.single(), "method")
        assertEquals(true, invoke.requiresHelperMethod)
        assertEquals(true, invoke.conversionOperations.any { it.endsWith(":toAbi") })

        val required = helpers.requiredInterfaceAugmentationDescriptor(widget)
        assertEquals(listOf("Sample.Foundation.IWidget"), required.requiredInterfaceNames)

        val module = helpers.moduleActivationAndAuthoringDescriptor(widget)
        assertEquals("WidgetActivationFactory", module.factoryClassName)
        assertEquals("Sample.Foundation.Widget -> Sample.Foundation.BaseWidget", module.baseTypeEntry)
        assertEquals("Sample.Foundation.Widget", module.metadataTypeEntry)
    }

    @Test
    fun object_reference_descriptor_mirrors_reference_class_objref_rules() {
        val bindableVector = WinRTTypeDefinition("Microsoft.UI.Xaml.Interop", "IBindableVector", WinRTTypeKind.Interface)
        val defaultInterface = WinRTTypeDefinition("Sample.FastAbi", "IDefault", WinRTTypeKind.Interface)
        val genericInterface = WinRTTypeDefinition("Sample.FastAbi", "IGeneric", WinRTTypeKind.Interface,
            genericParameterCount = 1,
        )
        val exclusiveInterface = WinRTTypeDefinition("Sample.FastAbi", "IOverrides", WinRTTypeKind.Interface,
            isExclusiveTo = true,
            customAttributes = listOf(exclusiveTo("Sample.FastAbi.Widget")),
        )
        val exclusiveDefaultInterface = WinRTTypeDefinition("Sample.FastAbi", "IDefaultExclusive", WinRTTypeKind.Interface,
            methods = listOf(
                WinRTMethodDefinition("Start", "Unit", methodRowId = 10),
                WinRTMethodDefinition("Stop", "Unit", methodRowId = 11),
            ),
            isExclusiveTo = true,
            customAttributes = listOf(exclusiveTo("Sample.FastAbi.FastDefaultExclusiveWidget")),
        )
        val widget = WinRTTypeDefinition("Sample.FastAbi", "Widget", WinRTTypeKind.RuntimeClass,
            isFastAbi = true,
            defaultInterfaceName = "Sample.FastAbi.IDefault",
            implementedInterfaces = listOf(
                WinRTInterfaceImplementationDefinition("Sample.FastAbi.IDefault", isDefault = true),
                WinRTInterfaceImplementationDefinition("Sample.FastAbi.IOverrides"),
                WinRTInterfaceImplementationDefinition("Microsoft.UI.Xaml.Interop.IBindableVector"),
                WinRTInterfaceImplementationDefinition("Sample.FastAbi.IGeneric<String>"),
            ),
        )
        val fastDefaultExclusiveWidget = WinRTTypeDefinition("Sample.FastAbi", "FastDefaultExclusiveWidget", WinRTTypeKind.RuntimeClass,
            isFastAbi = true,
            isSealedType = false,
            defaultInterfaceName = "Sample.FastAbi.IDefaultExclusive",
            implementedInterfaces = listOf(
                WinRTInterfaceImplementationDefinition("Sample.FastAbi.IDefaultExclusive", isDefault = true),
            ),
        )
        val sealedWidget = widget.copy(
            name = "SealedWidget",
            isFastAbi = false,
            isSealedType = true,
            implementedInterfaces = listOf(
                WinRTInterfaceImplementationDefinition("Sample.FastAbi.IDefault", isDefault = true),
            ),
        )
        val helpers = modelOf(
            WinRTNamespace("Microsoft.UI.Xaml.Interop", listOf(bindableVector)),
            namespaceOf("Sample.FastAbi",
                defaultInterface,
                genericInterface,
                exclusiveInterface,
                exclusiveDefaultInterface,
                widget,
                fastDefaultExclusiveWidget,
                sealedWidget,
            ),
        ).semanticHelpers()

        val descriptor = helpers.objectReferenceSurfaceDescriptor(widget)
        assertEquals(listOf("Sample_FastAbi_IDefaultCache", "Sample_FastAbi_IGeneric_String_Cache"), descriptor.objectReferenceNames)
        assertEquals(null, descriptor.objectReferencePlans.single { it.interfaceName == "Sample.FastAbi.IDefault" }.skippedReason)
        assertEquals("fast-abi-non-default-exclusive", descriptor.objectReferencePlans.single { it.interfaceName == "Sample.FastAbi.IOverrides" }.skippedReason)
        assertEquals("manual-bindable", descriptor.objectReferencePlans.single { it.interfaceName == "Microsoft.UI.Xaml.Interop.IBindableVector" }.skippedReason)
        assertEquals(true, descriptor.objectReferencePlans.single { it.interfaceName == "Sample.FastAbi.IGeneric<String>" }.requiresGenericInstantiation)

        val defaultExclusiveDescriptor = helpers.objectReferenceSurfaceDescriptor(fastDefaultExclusiveWidget)
        val defaultExclusivePlan = defaultExclusiveDescriptor.objectReferencePlans.single()
        assertEquals(true, defaultExclusivePlan.usesDefaultInterfaceObjRef)
        assertEquals(0, defaultExclusivePlan.defaultInterfaceHierarchyIndex)
        assertEquals(8, defaultExclusivePlan.defaultInterfaceObjRefVtableSlot)
        val sealedDescriptor = helpers.objectReferenceSurfaceDescriptor(sealedWidget)
        assertEquals(true, sealedDescriptor.objectReferencePlans.single().usesInner)
    }

    @Test
    fun object_reference_descriptor_skips_mapped_helper_interfaces() {
        val defaultInterface = WinRTTypeDefinition("Sample.Xaml", "IWidget", WinRTTypeKind.Interface)
        val propertyChanged = WinRTTypeDefinition("Microsoft.UI.Xaml.Data", "INotifyPropertyChanged", WinRTTypeKind.Interface)
        val bindableVector = WinRTTypeDefinition("Windows.UI.Xaml.Interop", "IBindableVector", WinRTTypeKind.Interface)
        val vector = WinRTTypeDefinition("Windows.Foundation.Collections", "IVector", WinRTTypeKind.Interface,
            genericParameterCount = 1,
        )
        val widget = WinRTTypeDefinition("Sample.Xaml", "Widget", WinRTTypeKind.RuntimeClass,
            defaultInterfaceName = "Sample.Xaml.IWidget",
            implementedInterfaces = listOf(
                WinRTInterfaceImplementationDefinition("Sample.Xaml.IWidget", isDefault = true),
                WinRTInterfaceImplementationDefinition("Microsoft.UI.Xaml.Data.INotifyPropertyChanged"),
                WinRTInterfaceImplementationDefinition("Windows.UI.Xaml.Interop.IBindableVector"),
                WinRTInterfaceImplementationDefinition("Windows.Foundation.Collections.IVector<String>"),
            ),
        )
        val helpers = modelOf(
            namespaceOf("Sample.Xaml", defaultInterface, widget),
            namespaceOf("Microsoft.UI.Xaml.Data", propertyChanged),
            namespaceOf("Windows.UI.Xaml.Interop", bindableVector),
            namespaceOf("Windows.Foundation.Collections", vector),
        ).semanticHelpers()

        val descriptor = helpers.objectReferenceSurfaceDescriptor(widget)

        assertEquals(
            listOf("Sample_Xaml_IWidgetCache", "Windows_Foundation_Collections_IVector_String_Cache"),
            descriptor.objectReferenceNames,
        )
        assertEquals(
            listOf("Sample.Xaml.Widget", "Sample.Xaml.IWidget", "Windows.Foundation.Collections.IVector<String>"),
            descriptor.exposedTypeMetadataNames,
        )
        assertEquals(
            "runtime-owned-mapped",
            descriptor.objectReferencePlans.single { it.interfaceName == "Microsoft.UI.Xaml.Data.INotifyPropertyChanged" }.skippedReason,
        )
        assertEquals(
            "runtime-owned-mapped",
            descriptor.objectReferencePlans.single { it.interfaceName == "Windows.UI.Xaml.Interop.IBindableVector" }.skippedReason,
        )
        assertEquals(
            null,
            descriptor.objectReferencePlans.single { it.interfaceName == "Windows.Foundation.Collections.IVector<String>" }.skippedReason,
        )
    }

    @Test
    fun closed_interfaces_keep_distinct_arguments_and_stop_recursive_generic_bases() {
        fun contract(name: String, vararg bases: String) = WinRTTypeDefinition(
            "App", name, WinRTTypeKind.Interface,
            implementedInterfaces = bases.map { WinRTInterfaceImplementationDefinition(it) },
        )
        val box = contract("IBox", "App.IBox<App.Wrap<T0>>", "App.IValue<T0>").copy(genericParameterCount = 1)
        val root = contract("IRoot", "App.IBox<String>", "App.IAlias", "App.IBox<Boolean>")
        val alias = contract("IAlias", "App.IBox<String>")
        val model = WinRTMetadataModel(listOf(WinRTNamespace("App", listOf(box, alias, root))))
        val bases = WinRTMetadataClosureResolver.create(model).resolveInterface(root).baseInterfaces
        // Normalization visits IAlias first. Its IBox<String> keeps the depth of that first path.
        val names = listOf("App.IAlias", "App.IBox<String>", "App.IValue<String>", "App.IBox<Boolean>", "App.IValue<Boolean>")
        assertEquals(names, bases.map { it.interfaceName })
        assertEquals(listOf(1, 2, 3, 1, 2), bases.map { it.depth })
        assertEquals(names.sorted(), model.semanticHelpers().requiredInterfaceAugmentationDescriptor(root).requiredInterfaceNames)
    }

    @Test
    fun required_interface_mapped_helpers_carry_reference_call_mode_and_removal_rules() {
        val iterable = WinRTTypeDefinition("Windows.Foundation.Collections", "IIterable", WinRTTypeKind.Interface,
            genericParameterCount = 1,
        )
        val vector = WinRTTypeDefinition("Windows.Foundation.Collections", "IVector", WinRTTypeKind.Interface,
            genericParameterCount = 1,
            implementedInterfaces = listOf(
                WinRTInterfaceImplementationDefinition("Windows.Foundation.Collections.IIterable<T0>"),
            ),
        )
        val ownerInterface = WinRTTypeDefinition("Sample.Foundation", "IStringVectorOwner", WinRTTypeKind.Interface,
            implementedInterfaces = listOf(
                WinRTInterfaceImplementationDefinition("Windows.Foundation.Collections.IVector<String>"),
                WinRTInterfaceImplementationDefinition("Microsoft.UI.Xaml.Data.INotifyDataErrorInfo"),
                WinRTInterfaceImplementationDefinition("Microsoft.UI.Xaml.Data.INotifyPropertyChanged"),
            ),
        )
        val dataErrorInfo = WinRTTypeDefinition("Microsoft.UI.Xaml.Data", "INotifyDataErrorInfo", WinRTTypeKind.Interface)
        val propertyChanged = WinRTTypeDefinition("Microsoft.UI.Xaml.Data", "INotifyPropertyChanged", WinRTTypeKind.Interface)
        val owner = WinRTTypeDefinition("Sample.Foundation", "StringVectorOwner", WinRTTypeKind.RuntimeClass,
            implementedInterfaces = listOf(
                WinRTInterfaceImplementationDefinition("Sample.Foundation.IStringVectorOwner", isDefault = true),
            ),
        )
        val helpers = modelOf(
            WinRTNamespace("Windows.Foundation.Collections", listOf(iterable, vector)),
            WinRTNamespace("Microsoft.UI.Xaml.Data", listOf(dataErrorInfo, propertyChanged)),
            WinRTNamespace("Sample.Foundation", listOf(ownerInterface, owner)),
        ).semanticHelpers()

        val descriptor = helpers.requiredInterfaceAugmentationDescriptor(owner)
        val vectorPlan = descriptor.mappedHelperPlans.single { it.memberFamily == "IList" }
        assertEquals("Windows.Foundation.Collections.IVector<String>", vectorPlan.interfaceName)
        assertEquals("System.Collections.Generic.IList`1", vectorPlan.mappedTypeName)
        assertEquals("_vectorToList", vectorPlan.adapterFieldName)
        assertEquals("idic", vectorPlan.callMode)
        assertEquals(false, vectorPlan.emitsMappedTypeHelpers)
        assertEquals(true, vectorPlan.emitsPrivateMembers)
        assertEquals(true, vectorPlan.removesNonGenericEnumerable)
        assertEquals("System.Collections.Generic.IEnumerable<String>", vectorPlan.removesGenericEnumerableName)

        val iterablePlan = descriptor.mappedHelperPlans.single { it.memberFamily == "IEnumerable" }
        assertEquals("Windows.Foundation.Collections.IIterable<String>", iterablePlan.interfaceName)
        assertEquals("_iterableToEnumerable", iterablePlan.adapterFieldName)

        val dataErrorPlan = descriptor.mappedHelperPlans.single { it.memberFamily == "INotifyDataErrorInfo" }
        assertEquals("Microsoft.UI.Xaml.Data.INotifyDataErrorInfo", dataErrorPlan.interfaceName)
        assertEquals("System.ComponentModel.INotifyDataErrorInfo", dataErrorPlan.mappedTypeName)
        assertEquals(null, dataErrorPlan.helperWrapperName)
        assertEquals(null, dataErrorPlan.adapterFieldName)

        val propertyChangedPlan = descriptor.mappedHelperPlans.single { it.memberFamily == "INotifyPropertyChanged" }
        assertEquals("Microsoft.UI.Xaml.Data.INotifyPropertyChanged", propertyChangedPlan.interfaceName)
        assertEquals("System.ComponentModel.INotifyPropertyChanged", propertyChangedPlan.mappedTypeName)
        assertEquals(null, propertyChangedPlan.helperWrapperName)
        assertEquals(null, propertyChangedPlan.adapterFieldName)
    }

    @Test
    fun contract_platforms_use_the_first_covering_sdk_and_stop_at_the_last_known_version() {
        val universal = "Windows.Foundation.UniversalApiContract"
        val builds = listOf(10240, 10586, 14393, 15063, 16299, 17134, 17763, 18362, 19041, 19041,
            20348, 20348, 22000, 22000, 22621, 26100, 26100, 26100, 26100)
        builds.forEachIndexed { index, build ->
            assertEquals("Universal v${index + 1}", "10.0.$build.0", getContractPlatform(universal, index + 1))
        }
        assertEquals(null, getContractPlatform(universal, 20))
        assertEquals(null, getContractPlatform("Unknown.Contract", 1))
        assertEquals("10.0.26100.0", getContractPlatform("Windows.AI.Actions.ActionsContract", 1))
        assertEquals("10.0.26100.0", getContractPlatform("Windows.AI.Agents.AgentsContract", 2))
        assertEquals("10.0.26100.0", getContractPlatform("Windows.Management.Update.WindowsUpdateContract", 2))
        assertEquals("10.0.28000.0", getContractPlatform("Windows.Management.Update.Cluster.ClusterNativeUpdatingContract", 1))
        assertEquals("10.0.22000.0", getContractPlatform("Windows.UI.Xaml.Hosting.HostingContract", 5))
        assertEquals("10.0.22000.0", getContractPlatform("Windows.UI.UIAutomation.UIAutomationContract", 2))
        assertEquals("10.0.20348.0", getContractPlatform("Windows.Storage.Provider.CloudFilesContract", 5))
    }

    @Test
    fun repeatable_attributes_preserve_metadata_order_and_only_the_first_resolved_platform() {
        fun contract(name: String, major: Int) = WinRTCustomAttributeDefinition(
            "Windows.Foundation.Metadata.ContractVersionAttribute",
            listOf(WinRTCustomAttributeValue.TypeValue(name), WinRTCustomAttributeValue.IntegralValue(major.toLong() shl 16)),
        )
        fun xaml(name: String, part: String) = WinRTCustomAttributeDefinition(
            "Xaml.${name}Attribute", listOf(WinRTCustomAttributeValue.StringValue(part)),
        )
        val unknown = contract("Other.UnknownContract", 14)
        val resolver = WinRTMetadataProjectionAttributeResolver()
        assertFalse(resolver.resolve(listOf(unknown)).any { it.isPlatformAttribute })
        val applications = listOf(
            unknown, xaml("TemplatePart", "Header"), xaml("TemplateVisualState", "Normal"),
            contract("Windows.Foundation.UniversalApiContract", 13), xaml("TemplatePart", "Footer"),
            xaml("StyleTypedProperty", "HeaderStyle"), xaml("TemplateVisualState", "Normal"),
            contract("Windows.Foundation.UniversalApiContract", 9), xaml("StyleTypedProperty", "FooterStyle"),
            WinRTCustomAttributeDefinition("Windows.Foundation.Metadata.CreateFromStringAttribute"),
            WinRTCustomAttributeDefinition("Windows.Foundation.Metadata.ApiContractAttribute"),
        )
        val method = WinRTMethodDefinition("Render", "Unit", customAttributes = applications)
        val projected = resolver.resolve(method)
        assertEquals(listOf(WinRTCustomAttributeValue.StringValue("Windows10.0.22000.0")),
            projected.single { it.isPlatformAttribute }.arguments)
        assertEquals(listOf(14, 13, 9), method.contractVersions.map { it.majorVersion })
        val carried = projected.filterNot { it.isPlatformAttribute }
        assertEquals(applications.map { it.typeName }, carried.map { it.metadataTypeName })
        assertEquals(applications.map { it.fixedArguments }, carried.map { it.arguments })
        assertEquals(carried, method.projectedAttributes(enablePlatformAttributes = false))
        val marker = WinRTCustomAttributeDefinition("Windows.Foundation.Metadata.AllowMultipleAttribute")
        val usage = resolver.resolve(listOf(marker, marker)).single()
        assertEquals("System.AttributeUsage", usage.projectedTypeName)
        assertEquals(listOf("System.AttributeTargets.All", "AllowMultiple = true"), usage.renderedArguments)
        val explicit = WinRTCustomAttributeDefinition("Windows.Foundation.Metadata.AttributeUsageAttribute",
            listOf(WinRTCustomAttributeValue.EnumValue("Windows.Foundation.Metadata.AttributeTargets", 4)))
        assertEquals(listOf("System.AttributeTargets.Event", "AllowMultiple = true"),
            resolver.resolve(listOf(marker, explicit, explicit)).single().renderedArguments)
    }

    @Test
    fun merging_definitions_keeps_member_attributes_out_of_signature_identity_and_in_projection_closure() {
        fun definition(kind: Long): WinRTTypeDefinition {
            val attributes = listOf(
                WinRTCustomAttributeDefinition(" Windows.Foundation.Metadata.DeprecatedAttribute ", listOf(
                    WinRTCustomAttributeValue.StringValue("Replaced"), WinRTCustomAttributeValue.IntegralValue(kind),
                )),
                WinRTCustomAttributeDefinition("Windows.Foundation.Metadata.HasVariantAttribute"),
                WinRTCustomAttributeDefinition("Windows.Foundation.Metadata.ContractVersionAttribute",
                    listOf(WinRTCustomAttributeValue.IntegralValue(0x20000))),
            )
            fun tagged(name: String) = attributes + WinRTCustomAttributeDefinition("Sample.${name}Attribute",
                listOf(WinRTCustomAttributeValue.TypeValue("Sample.${name}Arg")))
            return WinRTTypeDefinition("Sample", "Owner", customAttributes = attributes,
                implementedInterfaces = listOf(WinRTInterfaceImplementationDefinition("Sample.I", customAttributes = tagged("Impl"))),
                fields = listOf(WinRTFieldDefinition("Field", "Int", customAttributes = tagged("Field"))),
                enumMembers = listOf(WinRTEnumMemberDefinition("Entry", 1u, tagged("Entry"))),
                properties = listOf(WinRTPropertyDefinition("Name", "String", customAttributes = tagged("Property"))),
                methods = listOf(WinRTMethodDefinition("Run", "Unit", customAttributes = tagged("Method"),
                    parameters = listOf(WinRTParameterDefinition("value", "Int", customAttributes = tagged("Param"))),
                    returnParameterAttributes = tagged("Result"))),
                events = listOf(WinRTEventDefinition("Changed", "Handler", customAttributes = tagged("Event"))),
            )
        }
        val dependencies = listOf("Impl", "Field", "Entry", "Property", "Method", "Param", "Result", "Event")
            .flatMap { listOf(WinRTTypeDefinition("Sample", "${it}Attribute"), WinRTTypeDefinition("Sample", "${it}Arg")) }
        val model = WinRTMetadataModel(listOf(WinRTNamespace("Sample", dependencies + definition(0) + definition(1)))).normalized()
        val filtered = model.filterProjectionSurface(types = setOf("Sample.Owner"))
        assertEquals(dependencies.map { it.qualifiedName }.toSet() + "Sample.Owner", filtered.typesByQualifiedName.keys)
        val type = filtered.typesByQualifiedName.getValue("Sample.Owner")
        val method = type.methods.single()
        assertEquals(8, method.returnParameterAttributes.size)
        for (member in listOf(type, type.fields.single(), type.enumMembers.single(), type.properties.single(),
            type.events.single(), method, method.parameters.single(), type.implementedInterfaces.single())) {
            assertTrue(member.isDeprecated)
            assertTrue(member.isRemoved)
            assertFalse(member.isDeprecatedNotRemoved)
            assertEquals("Replaced", member.deprecationMessage)
            assertTrue(member.hasVariant)
            assertEquals(listOf(2, 2), member.contractVersions.map { it.majorVersion })
        }
    }

    @Test
    fun projected_attributes_follow_reference_custom_and_platform_filtering() {
        val type = WinRTTypeDefinition(
            namespace = "Sample.Foundation",
            name = "WidgetAttribute",
            availability = WinRTAvailabilityMetadata(contractVersion = universalContract(0x00030000, "10.0.14393.0")),
            customAttributes = listOf(
                WinRTCustomAttributeDefinition(
                    typeName = "System.Runtime.InteropServices.GuidAttribute",
                    fixedArguments = listOf(WinRTCustomAttributeValue.StringValue("11111111-1111-1111-1111-111111111111")),
                ),
                WinRTCustomAttributeDefinition(
                    typeName = "Windows.Foundation.Metadata.ContractVersionAttribute",
                    fixedArguments = listOf(
                        WinRTCustomAttributeValue.StringValue("Windows.Foundation.UniversalApiContract"),
                        WinRTCustomAttributeValue.IntegralValue(0x00030000),
                    ),
                ),
                WinRTCustomAttributeDefinition(
                    typeName = "Windows.Foundation.Metadata.AttributeUsageAttribute",
                    fixedArguments = listOf(
                        WinRTCustomAttributeValue.EnumValue("Windows.Foundation.Metadata.AttributeTargets", 4),
                    ),
                ),
                WinRTCustomAttributeDefinition(typeName = "Windows.Foundation.Metadata.AllowMultipleAttribute"),
            ),
        )

        val attributes = type.projectedAttributes()

        assertEquals(
            listOf(
                "System.AttributeUsage",
                "System.Runtime.Versioning.SupportedOSPlatform",
                "Windows.Foundation.Metadata.ContractVersion",
            ),
            attributes.map { it.projectedTypeName },
        )
        assertEquals(
            WinRTCustomAttributeValue.BooleanValue(true),
            attributes.single { it.projectedTypeName == "System.AttributeUsage" }
                .namedArguments.single { it.name == "AllowMultiple" }
                .value,
        )
        assertEquals(
            listOf(WinRTCustomAttributeValue.StringValue("Windows10.0.14393.0")),
            attributes.single { it.projectedTypeName == "System.Runtime.Versioning.SupportedOSPlatform" }.arguments,
        )
        assertEquals(
            listOf("System.AttributeTargets.Event", "AllowMultiple = true"),
            attributes.single { it.projectedTypeName == "System.AttributeUsage" }.renderedArguments,
        )

        val singleUse = type.copy(
            customAttributes = type.customAttributes.filterNot {
                it.typeName == "Windows.Foundation.Metadata.AllowMultipleAttribute"
            },
        ).projectedAttributes().single { it.projectedTypeName == "System.AttributeUsage" }
        assertEquals("AllowMultiple = false", singleUse.renderedArguments.last())
    }

    @Test
    fun metadata_helpers_expose_explicit_implementation_and_generic_writer_scope_inputs() {
        val model = modelIn("Sample.Foundation",
            WinRTTypeDefinition("Sample.Foundation", "IWidget", WinRTTypeKind.Interface,
                methods = listOf(WinRTMethodDefinition("GetValue", "T0", methodRowId = 1)),
                genericParameterCount = 1,
                genericParameters = listOf(WinRTGenericParameterDefinition("T", 0)),
            ),
            WinRTTypeDefinition("Sample.Foundation", "Widget", WinRTTypeKind.RuntimeClass,
                methods = listOf(
                    WinRTMethodDefinition("Sample.Foundation.IWidget.GetValue", "String",
                        visibility = WinRTMethodVisibility.Private,
                        methodRowId = 2,
                    ),
                ),
                methodImplementations = listOf(
                    WinRTMethodImplementationDefinition(
                        classTypeName = "Sample.Foundation.Widget",
                        body = WinRTMethodImplementationMember(
                            kind = WinRTMethodImplementationMemberKind.MethodDefinition,
                            rowId = 2,
                            name = "Sample.Foundation.IWidget.GetValue",
                            ownerTypeName = "Sample.Foundation.Widget",
                        ),
                        declaration = WinRTMethodImplementationMember(
                            kind = WinRTMethodImplementationMemberKind.MemberReference,
                            rowId = 3,
                            name = "GetValue",
                            ownerTypeName = "Sample.Foundation.IWidget",
                        ),
                    ),
                ),
            ),
        ).normalized()

        val helpers = model.semanticHelpers()
        val widget = model.namespaces.single().types.single { it.name == "Widget" }
        val explicit = helpers.explicitImplementations(widget).single()
        assertEquals("Sample.Foundation.IWidget", explicit.interfaceTypeName)
        assertEquals("GetValue", explicit.declarationName)
        assertEquals(true, explicit.isPrivateBody)

        val scope = helpers.genericScope(model.namespaces.single().types.single { it.name == "IWidget" })
        assertEquals(listOf("T"), scope.parameters.map { it.projectedName })
        assertEquals(listOf("TAbi"), scope.parameters.map { it.abiName })

        val usage = helpers.genericSignatureUsage(WinRTTypeRef.fromDisplayName("Sample.Foundation.IWidget<T0>"))
        assertEquals(true, usage.containsProjectedGenericParameter)
        assertEquals(true, usage.containsAbiGenericParameter)
    }

    @Test
    fun projection_input_diagnostics_capture_context_resolution_and_kotlin_gap_warnings() {
        val missing = WinRTMetadataProjectionContext(
            sources = listOf(WinRTMetadataSource.path(java.nio.file.Path.of("missing.winmd"))),
        ).validateForProjectionInputs()
        assertEquals(true, missing.hasErrors)
        assertEquals(WinRTMetadataDiagnosticCode.InvalidMetadataSource, missing.errors.single().code)

        val corruptWinmd = Files.createTempFile(temporary.root.toPath(), "kotlin-winrt-corrupt-metadata", ".winmd")
        Files.write(corruptWinmd, byteArrayOf(0x4D, 0x5A))
        val corrupt = WinRTMetadataProjectionContext(
            sources = listOf(WinRTMetadataSource.path(corruptWinmd)),
        ).validateForProjectionInputs()
        assertEquals(true, corrupt.hasErrors)
        assertEquals(WinRTMetadataDiagnosticCode.InvalidMetadataSource, corrupt.errors.single().code)

        val model = modelIn("Sample.Foundation",
            WinRTTypeDefinition("Sample.Foundation", "IWidget", WinRTTypeKind.Interface,
                methods = listOf(
                    WinRTMethodDefinition("Transform", "M0",
                        genericParameterCount = 1,
                        genericParameters = listOf(WinRTGenericParameterDefinition("M0", 0)),
                        methodRowId = 12,
                    ),
                ),
            ),
        )
        val report = model.validateForProjection(
            WinRTMetadataValidationOptions(kotlinSpecificGaps = listOf("NuGet resource integration is planned in the Gradle plugin slice.")),
        )
        val codes = report.diagnostics.map(WinRTMetadataDiagnostic::code).toSet()
        assertEquals(false, WinRTMetadataDiagnosticCode.UnsupportedSemanticShape in codes)
        assertEquals(false, WinRTMetadataDiagnosticCode.UnsupportedGenericMethodShape in codes)
        assertEquals(true, WinRTMetadataDiagnosticCode.IntentionalKotlinGap in codes)
        assertEquals(1, report.warnings.count { it.code == WinRTMetadataDiagnosticCode.IntentionalKotlinGap })
        assertEquals(false, report.format().contains("Sample.Foundation.IWidget.Transform metadata row 12"))
    }

    private fun comInteropProjectionContext(
        sources: List<WinRTMetadataSource> = listOf(WinRTMetadataSource.windowsSdk(version = "10.0.22621.0")),
        additionExclude: Set<String> = emptySet(),
    ): WinRTMetadataProjectionContext = WinRTMetadataProjectionContext(
        sources = sources,
        include = setOf("Windows"),
        additionExclude = additionExclude,
    )

    private fun WinRTMetadataProjectionInventory.generatedSourceAdditionTypeNames(): Set<String> = namespaceAdditions
        .flatMap(WinRTNamespaceAddition::generatedTypeNames)
        .toSet()

    private fun windowsSdkSelections(uac: Int): List<WinRTWindowsSdkSelection> = listOf(
        WinRTWindowsSdkSelection(
            version = "10.0.22621.0",
            contracts = listOf(
                WinRTWindowsSdkContract(name = "Windows.Foundation.UniversalApiContract", version = "$uac.0.0.0"),
            ),
        ),
    )

    private fun comInteropAdapterModel(
        uac: Int,
        omittedTypeNames: Set<String> = emptySet(),
    ): WinRTMetadataModel {
        val types = buildList {
            addRuntimeClass("Windows.ApplicationModel.DataTransfer", "DataTransferManager")
            addRuntimeClass("Windows.ApplicationModel.DataTransfer.DragDrop.Core", "CoreDragDropManager")
            addRuntimeClass("Windows.Graphics.Display", "DisplayInformation")
            addRuntimeClass("Windows.Graphics.Printing", "PrintManager")
            addRuntimeClass("Windows.Media", "SystemMediaTransportControls")
            addRuntimeClass("Windows.Media.PlayTo", "PlayToManager")
            addRuntimeClass("Windows.Security.Authentication.Web.Core", "WebAuthenticationCoreManager")
            addRuntimeClass("Windows.Security.Authentication.Web.Core", "WebTokenRequest")
            addRuntimeClass("Windows.Security.Authentication.Web.Core", "WebTokenRequestResult")
            addRuntimeClass("Windows.Security.Credentials", "WebAccount")
            addRuntimeClass("Windows.Security.Credentials.UI", "UserConsentVerifier")
            add(
                WinRTTypeDefinition("Windows.Security.Credentials.UI", "UserConsentVerificationResult", WinRTTypeKind.Enum),
            )
            addRuntimeClass("Windows.UI.ApplicationSettings", "AccountsSettingsPane")
            addRuntimeClass("Windows.UI.Input", "RadialController")
            addRuntimeClass("Windows.UI.Input", "RadialControllerConfiguration")
            addRuntimeClass("Windows.UI.Input.Core", "RadialControllerIndependentInputSource")
            addRuntimeClass("Windows.UI.Input.Spatial", "SpatialInteractionManager")
            addRuntimeClass("Windows.UI.ViewManagement", "InputPane")
            addRuntimeClass("Windows.UI.ViewManagement", "UIViewSettings")
            add(WinRTTypeDefinition("Windows.Foundation", "IAsyncAction", WinRTTypeKind.Interface))
            add(
                WinRTTypeDefinition("Windows.Foundation", "IAsyncOperation", WinRTTypeKind.Interface,
                    genericParameterCount = 1,
                ),
            )
        }.filterNot { type -> type.qualifiedName in omittedTypeNames }

        return WinRTMetadataModel(
            namespaces = types
                .groupBy(WinRTTypeDefinition::namespace)
                .map { (namespace, namespaceTypes) -> WinRTNamespace(namespace, namespaceTypes) },
            windowsSdkSelections = windowsSdkSelections(uac),
        ).normalized()
    }

    private fun MutableList<WinRTTypeDefinition>.addRuntimeClass(namespace: String, name: String) {
        val interfaceName = "I$name"
        add(
            WinRTTypeDefinition(namespace = namespace, name = interfaceName, kind = WinRTTypeKind.Interface),
        )
        add(
            WinRTTypeDefinition(
                namespace = namespace,
                name = name,
                kind = WinRTTypeKind.RuntimeClass,
                defaultInterfaceName = "$namespace.$interfaceName",
            ),
        )
    }
}

private fun namespaceOf(name: String, vararg types: WinRTTypeDefinition) =
    WinRTNamespace(name, types.toList())

private fun modelOf(vararg namespaces: WinRTNamespace) = WinRTMetadataModel(namespaces.toList())

private fun modelIn(namespace: String, vararg types: WinRTTypeDefinition) =
    modelOf(namespaceOf(namespace, *types))

private fun universalContract(version: Long, platform: String? = null) =
    WinRTContractVersionMetadata("Windows.Foundation.UniversalApiContract", version, platformVersion = platform)

private fun exclusiveTo(owner: String) = WinRTCustomAttributeDefinition(
    "Windows.Foundation.Metadata.ExclusiveToAttribute",
    fixedArguments = listOf(WinRTCustomAttributeValue.TypeValue(owner)),
)
