package io.github.composefluent.winrt.metadata

import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.ZipFile
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile
import kotlin.io.path.name
import kotlin.io.path.writeText
import io.github.composefluent.winrt.runtime.Guid
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.ClassRule
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class WinRTMetadataLoaderTest {
    @get:Rule
    val temporary = TemporaryFolder.builder().assureDeletion().build()

    @Test
    fun loads_namespace_and_type_kinds_from_real_cli_metadata() {
        val assembly = managedMetadataSample()

        val model = WinRTMetadataLoader.load(assembly).normalized()

        assertEquals(
            listOf(
                "Microsoft.UI.Xaml.Data",
                "Microsoft.UI.Xaml.Interop",
                "Sample.Foundation",
                "WinRT.Interop",
                "Windows.Foundation",
                "Windows.Foundation.Collections",
                "Windows.Foundation.Metadata",
            ),
            model.namespaces.map { it.name },
        )
        val sampleNamespace = model.namespaces.first { it.name == "Sample.Foundation" }
        assertEquals(
            listOf(
                "AttributeMode",
                "AttributeProbeAttribute",
                "Color",
                "IBox",
                "IConstrainedBox",
                "IGenericWidget",
                "IInternalContract",
                "ISpecialShapes",
                "IWidget",
                "IWidgetBase",
                "IWidgetFactory",
                "IWidgetOverrides",
                "IWidgetProtectedFactory",
                "IWidgetStatics",
                "Point",
                "Priority",
                "Widget",
                "WidgetAttribute",
                "WidgetContract",
                "WidgetHandler",
                "WidgetStaticsClass",
            ),
            sampleNamespace.types.map { it.name },
        )
        assertEquals(
            listOf(
                WinRTTypeKind.Enum,
                WinRTTypeKind.RuntimeClass,
                WinRTTypeKind.Enum,
                WinRTTypeKind.Interface,
                WinRTTypeKind.Interface,
                WinRTTypeKind.Interface,
                WinRTTypeKind.Interface,
                WinRTTypeKind.Interface,
                WinRTTypeKind.Interface,
                WinRTTypeKind.Interface,
                WinRTTypeKind.Interface,
                WinRTTypeKind.Interface,
                WinRTTypeKind.Interface,
                WinRTTypeKind.Interface,
                WinRTTypeKind.Struct,
                WinRTTypeKind.Enum,
                WinRTTypeKind.RuntimeClass,
                WinRTTypeKind.RuntimeClass,
                WinRTTypeKind.Struct,
                WinRTTypeKind.Delegate,
                WinRTTypeKind.RuntimeClass,
            ),
            sampleNamespace.types.map { it.kind },
        )

        val widget = sampleNamespace.types.first { it.name == "Widget" }
        assertEquals("Windows Ω", widget.fields.single { it.name == "Caption" }.constantStringValue)
        assertEquals((-1.5f).toBits().toUInt().toULong(), widget.fields.single { it.name == "Scale" }.constantValueBits)
        assertEquals(0.25.toBits().toULong(), widget.fields.single { it.name == "Offset" }.constantValueBits)
        assertEquals(Guid("33333333-3333-3333-3333-333333333333"), widget.iid)
        assertEquals("System.Object", widget.baseTypeName)
        assertFalse(widget.isProjectionInternal)
        assertFalse(widget.isExclusiveTo)
        assertFalse(widget.isApiContract)
        assertFalse(widget.isAttributeType)
        assertFalse(widget.isSealedType)
        assertNull(widget.defaultInterfaceName)
        assertEquals(listOf("Sample.Foundation.IWidget", "Sample.Foundation.IWidgetBase"), widget.implementedInterfaces.map { it.interfaceName })
        assertEquals(1, widget.genericParameterCount)
        assertEquals(true, widget.activation.isActivatable)
        assertEquals("Sample.Foundation.IWidgetFactory", widget.activation.activatableFactoryInterfaceName)
        assertEquals(listOf("Sample.Foundation.IWidgetStatics"), widget.activation.staticInterfaceNames)
        assertEquals("Sample.Foundation.IWidgetFactory", widget.activation.composableFactoryInterfaceName)
        assertEquals(
            listOf("Sample.Foundation.IWidgetFactory", "Sample.Foundation.IWidgetProtectedFactory"),
            widget.activation.factories
                .filter { it.kind == WinRTAttributedFactoryKind.Composable }
                .map { it.interfaceName },
        )
        assertEquals("Windows.Foundation.UniversalApiContract", widget.availability.contractVersion?.contractName)
        assertEquals(0x00030000L, widget.availability.contractVersion?.version)
        assertEquals(3, widget.availability.contractVersion?.majorVersion)
        assertEquals("10.0.14393.0", widget.availability.contractVersion?.platformVersion)
        assertEquals(0x00020000L, widget.availability.version)
        assertEquals(
            listOf("Windows.Foundation.UniversalApiContract" to 0x00010000L),
            widget.availability.previousContractVersions.map { it.contractName to it.version },
        )
        assertEquals("Use Widget2", widget.availability.deprecations.single().message)
        assertEquals(1L, widget.availability.deprecations.single().kind)
        assertEquals(0x00040000L, widget.availability.deprecations.single().version)
        assertEquals("Windows.Foundation.UniversalApiContract", widget.availability.deprecations.single().contractName)
        assertEquals(2L, widget.availability.threadingModel)
        assertEquals(1L, widget.availability.marshalingBehavior)
        assertTrue(widget.availability.isMuse)
        assertTrue(widget.availability.isWebHostHidden)
        val probeAttribute = widget.customAttributes.first { it.typeName == "Sample.Foundation.AttributeProbeAttribute" }
        assertEquals("widget", (probeAttribute.fixedArguments[0] as WinRTCustomAttributeValue.StringValue).value)
        assertEquals("Sample.Foundation.IWidget", (probeAttribute.fixedArguments[1] as WinRTCustomAttributeValue.TypeValue).typeName)
        assertEquals(
            WinRTCustomAttributeValue.EnumValue("Sample.Foundation.AttributeMode", 1),
            probeAttribute.fixedArguments[2],
        )
        assertEquals(
            listOf(1L, 2L, 3L),
            ((probeAttribute.fixedArguments[3] as WinRTCustomAttributeValue.ArrayValue).values)
                .map { (it as WinRTCustomAttributeValue.IntegralValue).value },
        )
        assertEquals(
            listOf(4L, 5L),
            ((probeAttribute.fixedArguments[4] as WinRTCustomAttributeValue.ArrayValue).values)
                .map { (it as WinRTCustomAttributeValue.IntegralValue).value },
        )
        assertEquals(
            WinRTCustomAttributeValue.BooleanValue(true),
            probeAttribute.namedArguments.first { it.name == "Enabled" }.value,
        )
        assertEquals(
            WinRTCustomAttributeValue.IntegralValue('Z'.code.toLong()),
            probeAttribute.namedArguments.first { it.name == "Code" }.value,
        )
        assertEquals(
            1.5,
            (probeAttribute.namedArguments.first { it.name == "Weight" }.value as WinRTCustomAttributeValue.FloatingPointValue).value,
            0.0001,
        )
        assertEquals(
            listOf("alpha", "beta"),
            ((probeAttribute.namedArguments.first { it.name == "Tags" }.value as WinRTCustomAttributeValue.ArrayValue).values)
                .map { (it as WinRTCustomAttributeValue.StringValue).value },
        )

        val widgetHandler = sampleNamespace.types.first { it.name == "WidgetHandler" }
        val widgetHandlerInvokes = widgetHandler.methods.filter { it.name == "Invoke" }
        assertEquals(1, widgetHandlerInvokes.size)

        val iWidget = sampleNamespace.types.first { it.name == "IWidget" }
        assertEquals(Guid("22222222-2222-2222-2222-222222222222"), iWidget.iid)
        assertEquals(listOf("Sample.Foundation.IWidgetBase"), iWidget.implementedInterfaces.map { it.interfaceName })
        assertEquals(listOf("Update", "UpdateArrays", "WithDefault"), iWidget.methods.map { it.name })
        assertEquals("Unit", iWidget.methods.first().returnTypeName)
        assertTrue((iWidget.methods.first().methodRowId ?: 0) > 0)
        assertEquals(WinRTMethodVisibility.Public, iWidget.methods.first().visibility)
        assertEquals("UpdateWithState", iWidget.methods.first().overloadName)
        assertTrue(iWidget.methods.first().isDefaultOverload)
        assertEquals(listOf("input", "written", "state"), iWidget.methods.first().parameters.map { it.name })
        assertEquals(listOf("String", "Int", "Int"), iWidget.methods.first().parameters.map { it.typeName })
        assertEquals(
            listOf(WinRTParameterDirection.In, WinRTParameterDirection.Out, WinRTParameterDirection.Ref),
            iWidget.methods.first().parameters.map { it.direction },
        )
        val updateArrays = iWidget.methods.first { it.name == "UpdateArrays" }
        assertEquals(listOf("input", "filled", "received"), updateArrays.parameters.map { it.name })
        assertEquals(listOf("Array<Int>", "Array<Int>", "Array<Int>"), updateArrays.parameters.map { it.typeName })
        assertEquals(
            listOf(WinRTParameterDirection.In, WinRTParameterDirection.Out, WinRTParameterDirection.Out),
            updateArrays.parameters.map { it.direction },
        )
        assertEquals(listOf(false, false, true), updateArrays.parameters.map { it.typeIsByRef })
        assertEquals(listOf(true, false, false), updateArrays.parameters.map { it.isInParameter })
        assertEquals(listOf(false, true, true), updateArrays.parameters.map { it.isOutParameter })
        assertTrue(updateArrays.isNoException)
        val withDefault = iWidget.methods.last()
        assertEquals(listOf(true), withDefault.parameters.map { it.hasDefaultValue })
        assertEquals(listOf(7uL), withDefault.parameters.map { it.defaultValueBits })
        assertEquals(listOf(8), withDefault.parameters.map { it.defaultValueElementType })
        assertEquals(listOf("Name", "Value"), iWidget.properties.map { it.name })
        assertTrue(iWidget.properties.first { it.name == "Value" }.isNoException)
        assertTrue(iWidget.properties.all { it.hasValidAccessors })
        assertTrue(iWidget.events.single { it.name == "Changed" }.hasValidAccessors)
        assertEquals(listOf("String", "Int"), iWidget.properties.map { it.typeName })
        assertEquals(listOf(true, false), iWidget.properties.map { it.isReadOnly })
        assertEquals(listOf("get_Name", "get_Value"), iWidget.properties.map { it.getterMethodName })
        assertEquals(listOf(null, "set_Value"), iWidget.properties.map { it.setterMethodName })
        assertTrue((iWidget.properties[0].getterMethodRowId ?: 0) > 0)
        assertTrue((iWidget.properties[1].getterMethodRowId ?: 0) > (iWidget.properties[0].getterMethodRowId ?: 0))
        assertNull(iWidget.properties[0].setterMethodRowId)
        assertTrue((iWidget.properties[1].setterMethodRowId ?: 0) > (iWidget.properties[1].getterMethodRowId ?: 0))
        assertEquals(listOf("Changed"), iWidget.events.map { it.name })
        assertEquals(listOf("Sample.Foundation.WidgetHandler"), iWidget.events.map { it.delegateTypeName })
        assertEquals(listOf("add_Changed"), iWidget.events.map { it.addMethodName })
        assertEquals(listOf("remove_Changed"), iWidget.events.map { it.removeMethodName })
        assertTrue((iWidget.events.single().addMethodRowId ?: 0) > 0)
        assertTrue((iWidget.events.single().removeMethodRowId ?: 0) > (iWidget.events.single().addMethodRowId ?: 0))

        val iBox = sampleNamespace.types.first { it.name == "IBox" }
        assertEquals(1, iBox.genericParameterCount)
        // GenericParam follows AssemblyRef in the CLI table stream. Its name and
        // constraint must survive the preceding table's row-size calculation.
        assertEquals(listOf("T"), iBox.genericParameters.map { it.name })

        val iConstrainedBox = sampleNamespace.types.first { it.name == "IConstrainedBox" }
        assertEquals(1, iConstrainedBox.genericParameterCount)
        assertEquals(listOf("TItem"), iConstrainedBox.genericParameters.map { it.name })
        assertEquals(listOf("Sample.Foundation.IWidgetBase"), iConstrainedBox.genericParameters.single().constraints)
        assertEquals(listOf("Sample.Foundation.IBox<String>"), iConstrainedBox.implementedInterfaces.map { it.interfaceName })
        assertEquals("T0", iConstrainedBox.properties.single().typeName)

        val iGenericWidget = sampleNamespace.types.first { it.name == "IGenericWidget" }
        assertEquals(Guid("44444444-4444-4444-4444-444444444444"), iGenericWidget.iid)
        assertEquals(1, iGenericWidget.genericParameterCount)
        assertEquals(listOf("T"), iGenericWidget.genericParameters.map { it.name })
        assertEquals("Sample.Foundation.IBox<String>", iGenericWidget.properties.single().typeName)
        assertEquals("Sample.Foundation.IBox", iGenericWidget.properties.single().type.qualifiedName)
        assertEquals(listOf("String"), iGenericWidget.properties.single().type.typeArguments.map { it.typeName })
        assertEquals("Sample.Foundation.IBox<Array<T0>>", iGenericWidget.methods.single().returnTypeName)
        assertEquals("Sample.Foundation.IBox", iGenericWidget.methods.single().returnType.qualifiedName)
        assertTrue(iGenericWidget.methods.single().returnType.rawSignature?.isNotBlank() == true)
        assertEquals(WinRTTypeRefKind.Array, iGenericWidget.methods.single().returnType.typeArguments.single().kind)
        assertEquals("T0", iGenericWidget.methods.single().returnType.typeArguments.single().elementType?.typeName)
        assertEquals(
            listOf(
                "Sample.Foundation.IBox<T0>",
                "Sample.Foundation.IBox<Int>",
                "Sample.Foundation.IBox<Sample.Foundation.IBox<String>>",
            ),
            iGenericWidget.methods.single().parameters.map { it.typeName },
        )
        assertEquals(
            listOf(
                "T0",
                "Int",
                "String",
            ),
            listOf(
                iGenericWidget.methods.single().parameters[0].type.typeArguments.single().typeName,
                iGenericWidget.methods.single().parameters[1].type.typeArguments.single().typeName,
                iGenericWidget.methods.single().parameters[2].type.typeArguments.single().typeArguments.single().typeName,
            ),
        )
        assertEquals(
            WinRTTypeRefKind.Named,
            iGenericWidget.methods.single().parameters[2].type.typeArguments.single().kind,
        )
        assertTrue(iGenericWidget.methods.single().parameters[2].type.rawSignature?.isNotBlank() == true)

        val abiResolver = model.abiResolver()
        val updateArraysAbi = abiResolver.resolveMethod(updateArrays, iWidget.namespace)
        assertEquals(WinRTAbiTypeCategory.Unit, updateArraysAbi.returnType.category)
        assertEquals(
            listOf(
                WinRTAbiParameterCategory.PassArray,
                WinRTAbiParameterCategory.FillArray,
                WinRTAbiParameterCategory.ReceiveArray,
            ),
            updateArraysAbi.parameters.map { it.category },
        )
        assertEquals(
            listOf(
                WinRTAbiTypeCategory.Fundamental,
                WinRTAbiTypeCategory.Fundamental,
                WinRTAbiTypeCategory.Fundamental,
            ),
            updateArraysAbi.parameters.map { it.type.elementType?.category },
        )

        val transformAbi = abiResolver.resolveMethod(iGenericWidget.methods.single(), iGenericWidget.namespace)
        assertEquals(WinRTAbiTypeCategory.Interface, transformAbi.returnType.category)
        assertEquals(WinRTAbiTypeCategory.Array, transformAbi.returnType.typeArguments.single().category)
        assertEquals(
            WinRTAbiTypeCategory.GenericTypeParameter,
            transformAbi.returnType.typeArguments.single().elementType?.category,
        )
        assertEquals(
            listOf(
                WinRTAbiParameterCategory.In,
                WinRTAbiParameterCategory.Out,
                WinRTAbiParameterCategory.Ref,
            ),
            transformAbi.parameters.map { it.category },
        )
        assertEquals(WinRTAbiTypeCategory.Interface, transformAbi.parameters[0].type.category)
        assertEquals(WinRTAbiTypeCategory.GenericTypeParameter, transformAbi.parameters[0].type.typeArguments.single().category)
        assertEquals(WinRTAbiTypeCategory.Interface, transformAbi.parameters[2].type.typeArguments.single().category)
        assertEquals(
            WinRTAbiTypeCategory.String,
            transformAbi.parameters[2].type.typeArguments.single().typeArguments.single().category,
        )

        val closureResolver = model.closureResolver()
        val widgetClosure = closureResolver.resolveRuntimeClass(widget)
        assertNull(widgetClosure.defaultInterfaceName)
        assertEquals(
            listOf("Sample.Foundation.IWidget", "Sample.Foundation.IWidgetBase"),
            widgetClosure.instanceInterfaceClosure.map { it.interfaceName },
        )
        assertEquals(
            "Sample.Foundation.IWidgetFactory",
            widgetClosure.activation.activatableFactoryInterface?.interfaceName,
        )
        assertEquals(
            listOf("Sample.Foundation.IWidgetStatics"),
            widgetClosure.activation.staticInterfaces.map { it.interfaceName },
        )
        val iWidgetClosure = closureResolver.resolveInterface(iWidget)
        assertEquals(listOf("Sample.Foundation.IWidgetBase"), iWidgetClosure.baseInterfaces.map { it.interfaceName })

        val lookupIndex = model.lookupIndex()
        val widgetLookup = lookupIndex.typeLookup("Sample.Foundation.Widget")!!
        assertEquals("Sample.Foundation.Widget", widgetLookup.canonicalType.displayName)
        assertNull(widgetLookup.defaultInterface)
        assertEquals(
            listOf("Sample.Foundation.IWidget", "Sample.Foundation.IWidgetBase"),
            widgetLookup.declaredInterfaces.map { it.interfaceName },
        )
        val canonicalGenericWidget = lookupIndex.canonicalType("Widget<Int>", "Sample.Foundation")
        assertEquals("Sample.Foundation.Widget<Int>", canonicalGenericWidget.displayName)
        assertEquals("Sample.Foundation.Widget", canonicalGenericWidget.definitionQualifiedName)
        assertEquals(
            "Sample.Foundation.Widget",
            lookupIndex.typeLookup(WinRTTypeRef.fromDisplayName("Widget<Int>"), "Sample.Foundation")?.qualifiedTypeName,
        )
        val iWidgetLookup = lookupIndex.typeLookup("Sample.Foundation.IWidget")!!
        assertEquals(
            listOf("Sample.Foundation.IWidgetBase"),
            iWidgetLookup.interfaceClosure?.baseInterfaces?.map { it.interfaceName },
        )
        val updateSignatureKey = iWidgetLookup.methodsBySignatureKey.entries.first { it.value.name == "Update" }.key
        assertEquals("Update", iWidgetLookup.method(updateSignatureKey)?.name)
        assertEquals("Name", iWidgetLookup.property("Name")?.name)
        val changedSignatureKey = iWidgetLookup.eventsBySignatureKey.keys.single()
        assertEquals("Changed", iWidgetLookup.eventBySignature(changedSignatureKey)?.name)

        val specialResolver = model.specialTypeResolver()
        val specialShapes = sampleNamespace.types.first { it.name == "ISpecialShapes" }
        val specialShapesLookup = lookupIndex.typeLookup("Sample.Foundation.ISpecialShapes")!!
        val loadAsyncSignatureKey = specialShapesLookup.methodsBySignatureKey.entries.first { it.value.name == "LoadWithProgressAsync" }.key
        assertEquals("LoadWithProgressAsync", specialShapesLookup.method(loadAsyncSignatureKey)?.name)
        val itemsDescriptor =
            specialResolver.resolveType(specialShapes.properties.first { it.name == "Items" }.type, specialShapes.namespace) as WinRTCollectionTypeDescriptor
        assertEquals(WinRTCollectionInterfaceKind.Vector, itemsDescriptor.kind)
        assertEquals("String", itemsDescriptor.elementType?.displayName)
        val lookupDescriptor =
            specialResolver.resolveType(specialShapes.properties.first { it.name == "Lookup" }.type, specialShapes.namespace) as WinRTCollectionTypeDescriptor
        assertEquals(WinRTCollectionInterfaceKind.Map, lookupDescriptor.kind)
        assertEquals("String", lookupDescriptor.keyType?.displayName)
        assertEquals("Int", lookupDescriptor.valueType?.displayName)
        val bindableDescriptor =
            specialResolver.resolveType(specialShapes.properties.first { it.name == "BindableVector" }.type, specialShapes.namespace) as WinRTBindableCollectionTypeDescriptor
        assertEquals(WinRTBindableCollectionKind.Vector, bindableDescriptor.kind)
        assertEquals("System.Object", bindableDescriptor.elementType?.displayName)
        val referenceDescriptor =
            specialResolver.resolveType(specialShapes.properties.first { it.name == "MaybeNames" }.type, specialShapes.namespace) as WinRTReferenceTypeDescriptor
        assertEquals(WinRTReferenceInterfaceKind.ReferenceArray, referenceDescriptor.kind)
        assertEquals("String", referenceDescriptor.valueType?.displayName)
        val asyncDescriptor =
            specialResolver.resolveType(specialShapes.methods.first { it.name == "LoadWithProgressAsync" }.returnType, specialShapes.namespace) as WinRTAsyncTypeDescriptor
        assertEquals(WinRTAsyncInterfaceKind.OperationWithProgress, asyncDescriptor.kind)
        assertEquals("String", asyncDescriptor.resultType?.displayName)
        assertEquals("Int", asyncDescriptor.progressType?.displayName)
        val eventDescriptor =
            specialResolver.resolveType(specialShapes.events.first { it.name == "WidgetChanged" }.delegateType, specialShapes.namespace) as WinRTEventHandlerTypeDescriptor
        assertEquals(WinRTEventHandlerKind.TypedEventHandler, eventDescriptor.kind)
        assertEquals("Sample.Foundation.IWidget", eventDescriptor.senderType?.displayName)
        assertEquals("String", eventDescriptor.eventArgsType?.displayName)
        val vectorChangedDescriptor =
            specialResolver.resolveType(specialShapes.events.first { it.name == "ItemsChanged" }.delegateType, specialShapes.namespace) as WinRTEventHandlerTypeDescriptor
        assertEquals(WinRTEventHandlerKind.VectorChangedEventHandler, vectorChangedDescriptor.kind)
        assertEquals("String", vectorChangedDescriptor.elementType?.displayName)
        val propertyChangedDescriptor =
            specialResolver.resolveType(specialShapes.events.first { it.name == "PropertyChanged" }.delegateType, specialShapes.namespace) as WinRTEventHandlerTypeDescriptor
        assertEquals(WinRTEventHandlerKind.PropertyChangedEventHandler, propertyChangedDescriptor.kind)
        val collectionChangedDescriptor =
            specialResolver.resolveType(specialShapes.events.first { it.name == "CollectionChanged" }.delegateType, specialShapes.namespace) as WinRTEventHandlerTypeDescriptor
        assertEquals(WinRTEventHandlerKind.NotifyCollectionChangedEventHandler, collectionChangedDescriptor.kind)

        val iWidgetOverrides = sampleNamespace.types.first { it.name == "IWidgetOverrides" }
        assertTrue(iWidgetOverrides.isExclusiveTo)
        assertFalse(iWidgetOverrides.isProjectionInternal)

        val internalContract = sampleNamespace.types.first { it.name == "IInternalContract" }
        assertTrue(internalContract.isProjectionInternal)

        val widgetAttribute = sampleNamespace.types.first { it.name == "WidgetAttribute" }
        assertEquals("System.Attribute", widgetAttribute.baseTypeName)
        assertTrue(widgetAttribute.isAttributeType)
        assertTrue(widgetAttribute.isSealedType)

        val widgetContract = sampleNamespace.types.first { it.name == "WidgetContract" }
        assertTrue(widgetContract.isApiContract)

        val widgetStaticsClass = sampleNamespace.types.first { it.name == "WidgetStaticsClass" }
        assertTrue(widgetStaticsClass.isStaticType)
        assertTrue(widgetStaticsClass.isFastAbi)
        assertEquals(120_000, widgetStaticsClass.gcPressureAmount)

        val point = sampleNamespace.types.first { it.name == "Point" }
        assertEquals(WinRTTypeLayoutKind.Explicit, point.layout.kind)
        assertEquals(4, point.layout.packingSize)
        assertEquals(16, point.layout.classSize)
        assertTrue(point.isBlittable)
        assertEquals(16, point.abiSize)
        assertEquals(4, point.abiAlignment)
        assertEquals(listOf("X", "Y", "Magic"), point.fields.map { it.name })
        assertEquals(listOf("Int", "Short", "Int"), point.fields.map { it.typeName })
        assertEquals(listOf(0, 8, null), point.fields.map { it.offset })
        assertEquals(listOf(false, false, true), point.fields.map { it.isStatic })
        assertEquals(listOf(false, false, true), point.fields.map { it.isLiteral })
        assertEquals(42uL, point.fields.single { it.name == "Magic" }.constantValueBits)

        val color = sampleNamespace.types.first { it.name == "Color" }
        assertTrue(color.isSealedType)
        assertEquals(WinRTIntegralType.UInt32, color.enumUnderlyingType)
        assertEquals(
            listOf(
                WinRTEnumMemberDefinition("Red", 0u),
                WinRTEnumMemberDefinition("Blue", 1u),
            ),
            color.enumMembers,
        )

        val priority = sampleNamespace.types.first { it.name == "Priority" }
        assertEquals(WinRTIntegralType.Int32, priority.enumUnderlyingType)
        assertEquals(
            listOf(
                WinRTEnumMemberDefinition("Low", 0u),
                WinRTEnumMemberDefinition("High", 1u),
            ),
            priority.enumMembers,
        )

        assertEquals(listOf("Update", "UpdateArrays", "WithDefault"), widget.methods.map { it.name })
        assertEquals(listOf("Name", "Value"), widget.properties.map { it.name })
        assertEquals(listOf("Changed"), widget.events.map { it.name })
        assertFalse(widget.methods.any { it.name.startsWith("get_") || it.name.startsWith("set_") || it.name.startsWith("add_") || it.name.startsWith("remove_") })
    }

    @Test
    fun loads_member_attributes_and_keeps_factory_versions_separate_from_interface_deprecation() {
        val model = WinRTMetadataLoader.load(managedMetadataSample())
        val types = model.typesByQualifiedName
        val widget = types.getValue("Sample.Foundation.Widget")
        assertTrue(widget.isRemoved)
        assertTrue(widget.methods.none { it.name == ".ctor" })
        val ctor = types.getValue("Sample.Foundation.AttributeProbeAttribute").methods.single { it.name == ".ctor" }
        assertEquals(listOf("name", "targetType", "mode", "values", "codes"), ctor.parameters.map { it.name })
        assertEquals("System.Type", ctor.parameters[1].typeName)

        val factory = widget.activation.factories.single { it.kind == WinRTAttributedFactoryKind.Activatable }
        assertEquals(0x00030000L, factory.version)
        assertNull(factory.contractVersion)
        assertTrue(factory.interfaceDefinition(model)!!.isDeprecatedNotRemoved)
        assertEquals("New factory", factory.interfaceDefinition(model)!!.deprecationMessage)
        val statics = widget.activation.factories.single { it.kind == WinRTAttributedFactoryKind.Static }
        assertEquals(14, statics.contractVersion?.majorVersion)
        assertEquals("10.0.22000.0", statics.contractVersion?.platformVersion)
        val composable = widget.activation.factories.single { it.kind == WinRTAttributedFactoryKind.Composable && it.isVisible }
        assertEquals("Sample.Foundation.IWidgetFactory", composable.interfaceName)
        assertEquals(19, composable.contractVersion?.majorVersion)
        assertEquals("Windows.Foundation.UniversalApiContract", composable.contractVersion?.contractName)

        val iface = types.getValue("Sample.Foundation.IWidget")
        val update = iface.methods.first { it.name == "Update" }
        assertTrue(update.isRemoteAsync)
        assertTrue(update.isDeprecatedNotRemoved)
        assertEquals("New method", update.deprecationMessage)
        assertEquals(0x10000L, update.version)
        assertEquals(listOf(9, 11), update.contractVersions.map { it.majorVersion })
        assertEquals(listOf(7), update.previousContractVersions.map { it.majorVersion })
        assertEquals(listOf("Overload", "DefaultOverload"), update.projectedAttributes()
            .map { it.projectedTypeName.substringAfterLast('.') }.filter { it.endsWith("Overload") })
        assertTrue(update.parameters[0].variant)
        assertEquals(-3..42, update.parameters[2].range)
        assertEquals(1, iface.methods.single { it.name == "UpdateArrays" }.parameters.first().lengthIs)
        assertTrue(iface.properties.single { it.name == "Value" }.isExperimental)
        assertEquals(-2..7, iface.properties.single { it.name == "Value" }.range)
        assertTrue(iface.events.single().isRemoved)
        assertEquals(2L, iface.events.single().featureStage)
        assertTrue(types.getValue("Sample.Foundation.Point").fields.first().isDualApiPartition)
        val mode = types.getValue("Sample.Foundation.AttributeMode")
        val important = mode.enumMembers.single { it.name == "Important" }
        assertTrue(important.isDeprecatedNotRemoved)
        assertEquals(important.customAttributes, mode.fields.single { it.name == "Important" }.customAttributes)
    }

    @Test
    fun loads_attribute_constructors_and_interface_impl_contracts_from_sdk_winmd() {
        val contracts = findWindowsSdkFoundationContracts()
        assumeTrue("Windows SDK contract WinMDs required", contracts != null)
        val model = WinRTMetadataLoader.load(contracts!!)
        val deprecated = model.typesByQualifiedName.getValue("Windows.Foundation.Metadata.DeprecatedAttribute")
        assertTrue(deprecated.isAttributeType)
        assertTrue(deprecated.methods.any { method ->
            method.name == ".ctor" && method.parameters.map { it.typeName } ==
                listOf("String", "Windows.Foundation.Metadata.DeprecationType", "UInt", "String")
        })
        val interfaces = model.typesByQualifiedName.values.asSequence().flatMap { it.implementedInterfaces }
        assertTrue(interfaces.any { impl -> impl.isDefault && impl.customAttributes.any { it.typeName == "Windows.Foundation.Metadata.DefaultAttribute" } })
        assertTrue(interfaces.any { impl -> impl.contractVersions.any { it.contractName == "Windows.Foundation.UniversalApiContract" } })
    }

    @Test
    fun discovers_metadata_files_from_directory_inputs() {
        val assembly = managedMetadataSample()

        val discovered = WinRTMetadataLoader.discoverMetadataFiles(listOf(assembly.parent))

        assertTrue(discovered.any { it.sameMetadataPathAs(assembly) })
    }

    @Test
    fun directory_metadata_inputs_match_reference_immediate_scan() {
        val assembly = managedMetadataSample()
        val root = temporary.newFolder().toPath()
        val nested = root.resolve("nested").createDirectories()
        val nestedAssembly = nested.resolve(assembly.fileName.toString())
        Files.copy(assembly, nestedAssembly)

        val discovered = WinRTMetadataLoader.discoverMetadataFiles(listOf(root))

        assertFalse(discovered.any { it.sameMetadataPathAs(nestedAssembly) })
    }

    @Test
    fun canonicalizes_duplicate_path_forms_and_keeps_loader_output_stable() {
        val assembly = managedMetadataSample()
        val duplicatePathForm = assembly.parent.resolve(".").resolve(assembly.fileName.toString())

        val discovered = WinRTMetadataLoader.discoverMetadataFiles(
            listOf(assembly, duplicatePathForm, assembly.parent),
        )
        val firstLoad = WinRTMetadataLoader.load(assembly, duplicatePathForm)
        val secondLoad = WinRTMetadataLoader.load(duplicatePathForm, assembly)
        val sampleNamespace = firstLoad.namespaces.first { it.name == "Sample.Foundation" }

        assertEquals(1, discovered.count { it.fileName == assembly.fileName })
        assertEquals(firstLoad, secondLoad)
        assertEquals(
            listOf(
                "AttributeMode",
                "AttributeProbeAttribute",
                "Color",
                "IBox",
                "IConstrainedBox",
                "IGenericWidget",
                "IInternalContract",
                "ISpecialShapes",
                "IWidget",
                "IWidgetBase",
                "IWidgetFactory",
                "IWidgetOverrides",
                "IWidgetProtectedFactory",
                "IWidgetStatics",
                "Point",
                "Priority",
                "Widget",
                "WidgetAttribute",
                "WidgetContract",
                "WidgetHandler",
                "WidgetStaticsClass",
            ),
            sampleNamespace.types.map { it.name },
        )
    }

    @Test
    fun resolves_windows_sdk_platform_contract_metadata_sources() {
        val assembly = managedMetadataSample()
        val sdkRoot = buildWindowsSdkMetadataRoot(
            version = "10.0.22621.0",
            platformContracts = listOf("Sample.Foundation" to assembly),
        )

        val cache = WinRTMetadataSourceResolver.resolve(
            WinRTMetadataSource.windowsSdk(version = "10.0.22621.0", sdkRoot = sdkRoot),
        )
        val model = WinRTMetadataLoader.load(
            WinRTMetadataSource.windowsSdk(version = "10.0.22621.0", sdkRoot = sdkRoot),
        )

        assertEquals(listOf("Sample.Foundation.winmd"), cache.files.map { it.fileName.toString() })
        assertTrue(model.namespaces.any { it.name == "Sample.Foundation" })
    }

    @Test
    fun retains_declared_windows_sdk_contract_inventory_on_cache_and_model() {
        val assembly = managedMetadataSample()
        val sdkRoot = buildWindowsSdkMetadataRoot(
            version = "10.0.22621.0",
            platformContracts = listOf(
                "Sample.Foundation" to assembly,
                "Windows.Foundation.UniversalApiContract" to assembly,
            ),
            contractVersion = "15.0.0.0",
        )

        val cache = WinRTMetadataSourceResolver.resolve(
            WinRTMetadataSource.windowsSdk(version = "10.0.22621.0", sdkRoot = sdkRoot),
        )
        val selection = cache.windowsSdkSelections.single()

        assertEquals("10.0.22621.0", selection.version)
        assertEquals(
            15,
            selection.contractMajorVersion("Windows.Foundation.UniversalApiContract"),
        )
        assertEquals(
            listOf(
                WinRTWindowsSdkContract("Sample.Foundation", "15.0.0.0"),
                WinRTWindowsSdkContract("Windows.Foundation.UniversalApiContract", "15.0.0.0"),
            ),
            selection.contracts,
        )
        assertEquals(15, cache.load().universalApiContractMajorVersion)
    }

    @Test
    fun normalizes_multiple_declared_windows_sdk_contract_inventories() {
        val assembly = managedMetadataSample()
        val sdk14Root = buildWindowsSdkMetadataRoot(
            version = "10.0.22000.0",
            platformContracts = listOf("Windows.Foundation.UniversalApiContract" to assembly),
            contractVersion = "14.0.0.0",
        )
        val sdk15Root = buildWindowsSdkMetadataRoot(
            version = "10.0.22621.0",
            platformContracts = listOf("Windows.Foundation.UniversalApiContract" to assembly),
            contractVersion = "15.0.0.0",
        )

        val cache = WinRTMetadataSourceResolver.resolve(
            WinRTMetadataSource.windowsSdk(version = "10.0.22621.0", sdkRoot = sdk15Root),
            WinRTMetadataSource.windowsSdk(version = "10.0.22000.0", sdkRoot = sdk14Root),
            WinRTMetadataSource.windowsSdk(version = "10.0.22621.0", sdkRoot = sdk15Root),
        )

        assertEquals(
            listOf("10.0.22000.0", "10.0.22621.0"),
            cache.windowsSdkSelections.map(WinRTWindowsSdkSelection::version),
        )
        assertEquals(15, cache.load().universalApiContractMajorVersion)
    }

    @Test
    fun rejects_invalid_windows_sdk_contract_versions() {
        val assembly = managedMetadataSample()

        listOf("", "abc", "0.0.0.0").forEach { contractVersion ->
            val sdkRoot = buildWindowsSdkMetadataRoot(
                version = "10.0.22621.0",
                platformContracts = listOf("Windows.Foundation.UniversalApiContract" to assembly),
                contractVersion = contractVersion,
            )

            val failure = runCatching {
                WinRTMetadataSourceResolver.resolve(
                    WinRTMetadataSource.windowsSdk(version = "10.0.22621.0", sdkRoot = sdkRoot),
                )
            }.exceptionOrNull()

            assertTrue("Expected contract version '$contractVersion' to fail", failure is IllegalArgumentException)
            assertTrue(failure?.message.orEmpty().contains("Windows.Foundation.UniversalApiContract"))
            assertTrue(failure?.message.orEmpty().contains("Platform.xml"))
        }
    }

    @Test
    fun resolves_latest_windows_sdk_version_and_extension_contracts() {
        val assembly = managedMetadataSample()
        val sdkRoot = buildWindowsSdkMetadataRoot(
            version = "10.0.19041.0",
            platformContracts = listOf("Old.Contract" to assembly),
        )
        addWindowsSdkVersion(
            sdkRoot = sdkRoot,
            version = "10.0.22621.0",
            platformContracts = listOf("Sample.Foundation" to assembly),
            extensionContracts = listOf("Sample.Extension" to assembly),
        )

        val withoutExtensions = WinRTMetadataSourceResolver.resolve(
            WinRTMetadataSource.windowsSdk(sdkRoot = sdkRoot),
        )
        val withExtensions = WinRTMetadataSourceResolver.resolve(
            WinRTMetadataSource.windowsSdk(includeExtensions = true, sdkRoot = sdkRoot),
        )

        assertEquals(listOf("Sample.Foundation.winmd"), withoutExtensions.files.map { it.fileName.toString() })
        assertEquals(
            listOf("Sample.Extension.winmd", "Sample.Foundation.winmd"),
            withExtensions.files.map { it.fileName.toString() },
        )
    }

    @Test
    fun expands_response_file_inputs_and_applies_reference_style_filters() {
        val assembly = managedMetadataSample()
        val responseFile = Files.createTempFile(temporary.root.toPath(), "kotlin-winrt-metadata-inputs", ".rsp")
        val nestedResponseFile = Files.createTempFile(temporary.root.toPath(), "kotlin-winrt-metadata-nested-inputs", ".rsp")
        nestedResponseFile.writeText(
            "\"C:\\metadata\\\\quoted name\"\n" +
                "plain\\path\n",
        )
        responseFile.writeText(
            "# comment lines are ignored like cswinrt response files\n" +
            "\"${assembly.parent}\"\n" +
                "@$nestedResponseFile\n",
        )
        val context = WinRTMetadataProjectionContext(
            sources = WinRTMetadataSource.parseInputs("@$responseFile")
                .filterIsInstance<WinRTMetadataSource.PathSource>()
                .take(1),
            include = setOf("Sample.Foundation"),
            exclude = setOf("Sample.Foundation.IInternal"),
            additionExclude = setOf("Sample.Foundation.Additions"),
            component = true,
            embedded = true,
            publicExclusiveTo = true,
            idicExclusiveTo = true,
            partialFactory = true,
        )

        val cache = context.resolveCache()
        val model = context.load()

        assertEquals(listOf(assembly.fileName.toString()), cache.files.map { it.fileName.toString() })
        assertEquals(
            listOf(
                WinRTMetadataSource.path(assembly.parent),
                WinRTMetadataSource.path(Path.of("""C:\metadata\\quoted name""")),
                WinRTMetadataSource.path(Path.of("""plain\path""")),
            ),
            WinRTMetadataSource.parseInputs("@$responseFile"),
        )
        assertTrue(context.filter.includes("Sample.Foundation.Widget"))
        assertFalse(context.filter.includes("Windows.Foundation.IStringable"))
        assertFalse(context.filter.includes("Sample.Foundation.IInternalContract"))
        assertTrue(context.additionFilter.includes("Sample.Foundation.Widget"))
        assertFalse(context.additionFilter.includes("Sample.Foundation.Additions.Custom"))
        assertTrue(context.component)
        assertTrue(context.embedded)
        assertTrue(context.publicExclusiveTo)
        assertTrue(context.idicExclusiveTo)
        assertTrue(context.partialFactory)
        assertTrue(model.namespaces.any { it.name == "Sample.Foundation" })
    }

    @Test
    fun resolves_mixed_metadata_sources_by_source_priority_with_deterministic_in_source_order() {
        val assembly = managedMetadataSample()
        val root = temporary.newFolder().toPath()
        val fileInput = root.resolve("file").resolve("Zeta.winmd")
        val directoryInput = root.resolve("directory")
        val directoryWinmd = directoryInput.resolve("Alpha.winmd")
        val packageDir = root.resolve("package")
        val packageWinmd = packageDir.resolve("lib/net8.0/Mid.winmd")
        fileInput.parent.createDirectories()
        directoryInput.createDirectories()
        packageWinmd.parent.createDirectories()
        Files.copy(assembly, fileInput)
        Files.copy(assembly, directoryWinmd)
        Files.copy(assembly, packageWinmd)

        val firstCache = WinRTMetadataSourceResolver.resolve(
            listOf(
                WinRTMetadataSource.nugetPackage(packageDir),
                WinRTMetadataSource.path(directoryInput),
                WinRTMetadataSource.path(fileInput),
                WinRTMetadataSource.path(directoryWinmd),
            ),
        )
        val secondCache = WinRTMetadataSourceResolver.resolve(
            listOf(
                WinRTMetadataSource.path(fileInput),
                WinRTMetadataSource.path(directoryWinmd),
                WinRTMetadataSource.path(directoryInput),
                WinRTMetadataSource.nugetPackage(packageDir),
            ),
        )

        assertEquals(
            listOf(packageWinmd, directoryWinmd, fileInput).map { it.toCanonicalTestPath() },
            firstCache.files.map { it.toCanonicalTestPath() },
        )
        assertEquals(
            listOf(fileInput, directoryWinmd, packageWinmd).map { it.toCanonicalTestPath() },
            secondCache.files.map { it.toCanonicalTestPath() },
        )
        assertEquals(firstCache.resolvedFiles.map { it.file.toCanonicalTestPath() }, firstCache.files.map { it.toCanonicalTestPath() })
        assertEquals(3, firstCache.files.size)
    }

    @Test
    fun rejects_response_file_prefix_for_metadata_files_and_models_windows_sdk_discovery_boundary() {
        val assembly = managedMetadataSample()

        val responseFailure = runCatching { WinRTMetadataSource.parseInputs("@$assembly") }.exceptionOrNull()
        assertTrue(responseFailure is IllegalArgumentException)
        assertEquals("'@' is reserved for response files", responseFailure?.message)
        val responseDirectory = temporary.newFolder().toPath()
        val directoryFailure = runCatching { WinRTMetadataSource.parseInputs("@$responseDirectory") }.exceptionOrNull()
        assertTrue(directoryFailure is IllegalArgumentException)
        assertEquals("'@' is reserved for response files", directoryFailure?.message)

        val sdkRoot = buildWindowsSdkMetadataRoot(
            version = "10.0.22621.0",
            platformContracts = listOf("Sample.Foundation" to assembly),
        )
        val explicitRoot = WinRTMetadataSourceResolver.resolve(
            WinRTMetadataSource.windowsSdk(
                sdkRoot = sdkRoot,
                discoveryMode = WinRTWindowsSdkDiscoveryMode.WindowsHostRegistry,
            ),
        )
        assertEquals(listOf("Sample.Foundation.winmd"), explicitRoot.files.map { it.fileName.toString() })

        val registryBoundary = runCatching {
            WinRTMetadataSourceResolver.resolve(
                WinRTMetadataSource.windowsSdk(discoveryMode = WinRTWindowsSdkDiscoveryMode.WindowsHostRegistry),
            )
        }.exceptionOrNull()
        assertTrue(registryBoundary is IllegalArgumentException)
        assertTrue(registryBoundary?.message?.contains("Windows SDK registry/module-version discovery") == true)
    }

    @Test
    fun fixture_sweep_runs_metadata_only_source_shapes_before_generator_growth() {
        val assembly = managedMetadataSample()
        val responseFile = Files.createTempFile(temporary.root.toPath(), "kotlin-winrt-metadata-sweep", ".rsp")
        responseFile.writeText("\"$assembly\"")
        val sdkRoot = buildWindowsSdkMetadataRoot(
            version = "10.0.22621.0",
            platformContracts = listOf("Sample.Foundation" to assembly),
            extensionContracts = listOf("Sample.Extension" to assembly),
        )
        val packageDir = temporary.newFolder().toPath()
        val packageWinmd = packageDir.resolve("lib/net8.0/Sample.Foundation.winmd")
        packageWinmd.parent.createDirectories()
        Files.copy(assembly, packageWinmd)
        packageDir.resolve("resources/Sample.pri").also {
            it.parent.createDirectories()
            it.writeText("resource")
        }

        val report = WinRTMetadataFixtureSweep.run(
            listOf(
                WinRTMetadataFixtureSweepCase(
                    name = "response-file",
                    context = WinRTMetadataProjectionContext(
                        sources = WinRTMetadataSource.parseInputs("@$responseFile"),
                        include = setOf("Sample.Foundation"),
                    ),
                    validateProjectionInputs = false,
                ),
                WinRTMetadataFixtureSweepCase(
                    name = "windows-sdk",
                    context = WinRTMetadataProjectionContext(
                        sources = listOf(WinRTMetadataSource.windowsSdk(version = "10.0.22621.0", sdkRoot = sdkRoot)),
                        include = setOf("Sample.Foundation"),
                    ),
                    validateProjectionInputs = false,
                    expectedNamespaces = setOf("Sample.Foundation"),
                ),
                WinRTMetadataFixtureSweepCase(
                    name = "windows-sdk-extensions",
                    context = WinRTMetadataProjectionContext(
                        sources = listOf(WinRTMetadataSource.windowsSdk(version = "10.0.22621.0", includeExtensions = true, sdkRoot = sdkRoot)),
                        include = setOf("Sample.Foundation", "Sample.Extension"),
                    ),
                    validateProjectionInputs = false,
                    expectedNamespaces = setOf("Sample.Foundation"),
                ),
                WinRTMetadataFixtureSweepCase(
                    name = "nuget-package",
                    context = WinRTMetadataProjectionContext(
                        sources = listOf(WinRTMetadataSource.nugetPackage(packageDir)),
                        include = setOf("Sample.Foundation"),
                    ),
                    validateProjectionInputs = false,
                    expectedNamespaces = setOf("Sample.Foundation"),
                    expectedPackageAssetKinds = setOf(WinRTPackageAssetKind.Resource, WinRTPackageAssetKind.Winmd),
                ),
                WinRTMetadataFixtureSweepCase(
                    name = "optional-missing-package",
                    context = WinRTMetadataProjectionContext(
                        sources = listOf(WinRTMetadataSource.nugetPackage(packageDir.resolve("missing"))),
                    ),
                    required = false,
                ),
            ),
            options = WinRTMetadataValidationOptions(validateRuntimeClassDefaultInterface = false),
        )

        assertEquals(listOf("response-file", "windows-sdk", "windows-sdk-extensions", "nuget-package", "optional-missing-package"), report.results.map { it.name })
        assertEquals(report.failed.flatMap { it.diagnosticReport.diagnostics }.joinToString("\n") { it.toString() }, true, report.isGreen)
        assertEquals(listOf(1, 1, 2, 1, 0), report.results.map { it.resolvedFiles.size })
        assertEquals(
            listOf(WinRTPackageAssetKind.Resource, WinRTPackageAssetKind.Winmd),
            report.results.single { it.name == "nuget-package" }.packageAssets.map { it.kind }.sortedBy { it.name },
        )
        assertEquals(
            listOf(WinRTMetadataDiagnosticSeverity.Warning),
            report.results.single { it.name == "optional-missing-package" }.diagnosticReport.diagnostics.map { it.severity },
        )
    }

    @Test
    fun fixture_sweep_validates_installed_windows_sdk_and_windows_app_sdk_metadata_surfaces() {
        val windowsSdkContracts = findWindowsSdkFoundationContracts()
        val windowsAppSdkPackage = findWindowsAppSdkPackage()
        assumeTrue(
            "Installed Windows SDK Foundation and UniversalApi contract WinMDs are required for Metadata Full-Parity 4.12 real SDK sweep",
            windowsSdkContracts != null,
        )
        assumeTrue(
            "A Windows App SDK package is required for Metadata Full-Parity 4.12 real package sweep",
            windowsAppSdkPackage != null,
        )
        val sdkContracts = windowsSdkContracts!!
        val appSdkPackage = windowsAppSdkPackage!!

        val report = WinRTMetadataFixtureSweep.run(
            listOf(
                WinRTMetadataFixtureSweepCase(
                    name = "installed-windows-sdk-contract-metadata",
                    context = WinRTMetadataProjectionContext(
                        sources = sdkContracts.map(WinRTMetadataSource::path),
                        include = setOf("Windows.Foundation", "Windows.Foundation.Collections"),
                    ),
                    validateProjectionInputs = false,
                    expectedNamespaces = setOf("Windows.Foundation", "Windows.Foundation.Collections"),
                ),
                WinRTMetadataFixtureSweepCase(
                    name = "installed-windows-app-sdk-nuget",
                    context = WinRTMetadataProjectionContext(
                        sources = sdkContracts.map(WinRTMetadataSource::path) + WinRTMetadataSource.nugetPackage(appSdkPackage),
                        include = setOf("Microsoft.UI.Xaml.Data", "Microsoft.UI.Xaml.Interop"),
                    ),
                    validateProjectionInputs = false,
                    expectedNamespaces = setOf("Microsoft.UI.Xaml.Data", "Microsoft.UI.Xaml.Interop"),
                    expectedPackageAssetKinds = setOf(
                        WinRTPackageAssetKind.Winmd,
                        WinRTPackageAssetKind.Native,
                        WinRTPackageAssetKind.Resource,
                    ),
                ),
            ),
            options = WinRTMetadataValidationOptions(
                validateRuntimeClassDefaultInterface = false,
                validateActivationFactoryReferences = false,
            ),
        )

        assertTrue(
            report.failed.flatMap { it.diagnosticReport.diagnostics }.joinToString("\n") { it.toString() },
            report.isGreen,
        )
        val sdkResult = report.results.single { it.name == "installed-windows-sdk-contract-metadata" }
        assertTrue(sdkResult.resolvedFiles.any { it.endsWith("Windows.Foundation.FoundationContract.winmd") })
        assertTrue(sdkResult.resolvedFiles.any { it.endsWith("Windows.Foundation.UniversalApiContract.winmd") })
        val packageResult = report.results.single { it.name == "installed-windows-app-sdk-nuget" }
        assertTrue(packageResult.resolvedFiles.any { it.endsWith("Microsoft.UI.Xaml.winmd") })
        assertTrue(packageResult.packageAssets.any { it.relativePath.endsWith("Microsoft.UI.Xaml.winmd") })
    }

    private fun findWindowsSdkFoundationContracts(): List<Path>? {
        val configuredVersion = System.getenv("KOTLIN_WINRT_WINDOWS_WINMD")?.takeIf(String::isNotBlank)
            ?.let(Path::of)?.parent?.takeIf { it.parent?.fileName?.toString().equals("UnionMetadata", ignoreCase = true) }
        val referenceRoots = configuredVersion?.let { listOf(it.parent.parent.resolve("References").resolve(it.fileName)) }
            ?: WindowsSdkRootDiscovery.candidateRootsWithRegistry().map { it.resolve("References") }
        val contracts = referenceRoots.asSequence().filter { it.isDirectory() }
            .flatMap { references ->
                Files.walk(references, 5).use { stream ->
                    stream.filter(Files::isRegularFile).filter {
                        it.name.equals("Windows.Foundation.FoundationContract.winmd", ignoreCase = true) ||
                            it.name.equals("Windows.Foundation.UniversalApiContract.winmd", ignoreCase = true)
                    }.toList().asSequence()
                }
            }
            .groupBy { sdkContractVersionKey(it) }
            .toSortedMap(compareByDescending<String> { it })
            .values
            .firstOrNull { paths ->
                paths.any { it.name.equals("Windows.Foundation.FoundationContract.winmd", ignoreCase = true) } &&
                    paths.any { it.name.equals("Windows.Foundation.UniversalApiContract.winmd", ignoreCase = true) }
            }
            ?.sortedBy { it.name }
        check(configuredVersion == null || contracts != null) { "Missing Windows SDK contracts under ${referenceRoots.single()}." }
        return contracts
    }

    private fun sdkContractVersionKey(path: Path): String {
        val parts = generateSequence(path) { it.parent }.toList().asReversed().map { it.fileName?.toString().orEmpty() }
        val referencesIndex = parts.indexOf("References")
        return parts.getOrNull(referencesIndex + 1).orEmpty()
    }

    @Test
    fun resolves_nuget_package_winmd_and_resource_inventory() {
        val assembly = managedMetadataSample()
        val packageDir = temporary.newFolder().toPath()
        val winmdPath = packageDir.resolve("lib/net8.0/Sample.Foundation.winmd")
        winmdPath.parent.createDirectories()
        Files.copy(assembly, winmdPath)
        packageDir.resolve("runtimes/win-x64/native/Sample.Native.dll").also {
            it.parent.createDirectories()
            it.writeText("native")
        }
        packageDir.resolve("resources/Sample.pri").also {
            it.parent.createDirectories()
            it.writeText("resource")
        }

        val cache = WinRTMetadataSourceResolver.resolve(WinRTMetadataSource.nugetPackage(packageDir))
        val model = cache.load()

        assertEquals(listOf("Sample.Foundation.winmd"), cache.files.map { it.fileName.toString() })
        assertEquals(listOf(WinRTMetadataSourceKind.NuGetPackage), cache.resolvedFiles.map { it.sourceKind })
        assertEquals(
            listOf(packageDir.toCanonicalTestPath()),
            cache.resolvedFiles.map { Path.of(it.sourceDescription).toCanonicalTestPath() },
        )
        assertEquals(
            listOf(WinRTPackageAssetKind.Native, WinRTPackageAssetKind.Resource, WinRTPackageAssetKind.Winmd),
            cache.packageAssets.map { it.kind }.sortedBy { it.name },
        )
        assertTrue(cache.packageAssets.any { it.relativePath == "resources/Sample.pri" })
        assertTrue(model.namespaces.any { it.name == "Sample.Foundation" })
    }

    @Test
    fun resolves_nuget_global_package_reference_and_dependency_closure() {
        val assembly = managedMetadataSample()
        val globalPackagesRoot = temporary.newFolder().toPath()
        val rootPackage = createRestoredNuGetPackage(
            globalPackagesRoot = globalPackagesRoot,
            packageId = "Sample.WinRT",
            version = "1.2.3",
            winmdSource = assembly,
            dependencies = listOf("Sample.Dependency" to "[2.0.0]"),
        )
        val dependencyPackage = createRestoredNuGetPackage(
            globalPackagesRoot = globalPackagesRoot,
            packageId = "Sample.Dependency",
            version = "2.0.0",
            winmdSource = assembly,
        )
        dependencyPackage.resolve("runtimes/win-x64/native/Sample.Dependency.dll").also {
            it.parent.createDirectories()
            it.writeText("native")
        }

        val source = WinRTMetadataSource.nugetPackage(
            packageId = "Sample.WinRT",
            version = "1.2.3",
            globalPackagesRoots = listOf(globalPackagesRoot),
        )
        val cache = WinRTMetadataSourceResolver.resolve(source)

        assertEquals(
            listOf(
                dependencyPackage.resolve("lib/net8.0/Sample.Dependency.winmd").toCanonicalTestPath(),
                rootPackage.resolve("lib/net8.0/Sample.WinRT.winmd").toCanonicalTestPath(),
            ).sorted(),
            cache.files.map { it.toCanonicalTestPath() }.sorted(),
        )
        assertTrue(cache.packageAssets.any {
            it.packagePath.toCanonicalTestPath() == dependencyPackage.toCanonicalTestPath() &&
                it.kind == WinRTPackageAssetKind.Native
        })
        assertTrue(cache.packageAssets.any {
            it.packagePath.toCanonicalTestPath() == rootPackage.toCanonicalTestPath() &&
                it.kind == WinRTPackageAssetKind.Winmd
        })
    }

    @Test
    fun resolves_transitive_dependencies_from_archived_nuspec_in_nuget_install_layout() {
        // CsWinRT main.cpp consumes resolved metadata inputs. NuGet manifest
        // discovery belongs to this resolver, before projection planning.
        val root = temporary.newFolder().toPath()
        fun installed(id: String, dependency: String = "") {
            val directory = Files.createDirectories(root.resolve("$id.1.0.0"))
            java.util.zip.ZipOutputStream(Files.newOutputStream(directory.resolve("$id.1.0.0.nupkg"))).use { zip ->
                zip.putNextEntry(java.util.zip.ZipEntry("$id.nuspec"))
                zip.write("""
                    <package xmlns="http://schemas.microsoft.com/packaging/2013/05/nuspec.xsd">
                    <metadata><id>$id</id><version>1.0.0</version>
                    <dependencies>$dependency</dependencies></metadata></package>
                """.trimIndent().toByteArray())
                zip.closeEntry()
            }
        }
        installed("Sample.Root", """<dependency id="Sample.Middle" version="[1.0.0]" />""")
        installed("Sample.Middle", """<dependency id="Sample.Leaf" version="[1.0.0]" />""")
        installed("Sample.Leaf")
        installed("Sample.Unrelated")
        val closure = WinRTNuGetPackageResolver.resolveClosure(
            WinRTNuGetPackageIdentity("Sample.Root", "1.0.0"), listOf(root),
        )
        assertEquals(
            listOf("Sample.Root@1.0.0", "Sample.Middle@1.0.0", "Sample.Leaf@1.0.0"),
            closure.map { it.identity.toString() },
        )
    }

    @Test
    fun resolves_only_requested_closure_from_flat_nuget_install_directories() {
        val root = temporary.newFolder().toPath()
        fun packageDirectory(id: String, version: String, dependency: String = "") {
            val directory = Files.createDirectories(root.resolve("$id.$version"))
            Files.writeString(directory.resolve("$id.nuspec"), """
                <package><metadata><id>$id</id><version>$version</version>
                <dependencies>$dependency</dependencies></metadata></package>
            """.trimIndent())
        }
        packageDirectory("Sample.Root", "1.0.0")
        packageDirectory("Sample.Root", "2.0.0", """<dependency id="Sample.Dependency" version="[1.0.0,2.0.0)" />""")
        packageDirectory("Sample.Dependency", "1.1.0")
        packageDirectory("Sample.Dependency", "2.0.0")
        packageDirectory("Sample.Unrelated", "1.0.0")
        val closure = WinRTNuGetPackageResolver.resolveClosure(
            WinRTNuGetPackageIdentity("Sample.Root", "2.0.0"), listOf(root),
        )
        assertEquals(
            listOf("Sample.Root@2.0.0", "Sample.Dependency@1.1.0"),
            closure.map { it.identity.toString() },
        )
        packageDirectory("Sample.Dependency", "1.0.0")
        val directReferences = WinRTNuGetPackageResolver.resolveClosures(listOf(
            WinRTNuGetPackageIdentity("Sample.Root", "2.0.0") to listOf(root),
            WinRTNuGetPackageIdentity("Sample.Dependency", "1.1.0") to listOf(root),
        ))
        assertEquals(closure.map { it.identity }, directReferences.map { it.identity })
    }

    @Test
    fun resolves_nuget_dependency_minimums_and_bounded_ranges_from_installed_versions() {
        val assembly = managedMetadataSample()
        val globalPackagesRoot = temporary.newFolder().toPath()
        createRestoredNuGetPackage(
            globalPackagesRoot = globalPackagesRoot,
            packageId = "Sample.Root",
            version = "1.0.0",
            winmdSource = assembly,
            dependencies = listOf(
                "Sample.Minimum" to "2.0.3",
                "Sample.Range" to "[2.1.1, 3.0.0)",
            ),
        )
        val minimumPackage = createRestoredNuGetPackage(
            globalPackagesRoot = globalPackagesRoot,
            packageId = "Sample.Minimum",
            version = "2.0.4",
            winmdSource = assembly,
        )
        val rangedPackage = createRestoredNuGetPackage(
            globalPackagesRoot = globalPackagesRoot,
            packageId = "Sample.Range",
            version = "2.1.1",
            winmdSource = assembly,
        )
        createRestoredNuGetPackage(
            globalPackagesRoot = globalPackagesRoot,
            packageId = "Sample.Range",
            version = "3.0.0",
            winmdSource = assembly,
        )

        val closure = WinRTNuGetPackageResolver.resolveClosure(
            WinRTNuGetPackageIdentity("Sample.Root", "1.0.0"),
            listOf(globalPackagesRoot),
        )

        assertTrue(closure.any { it.packageRoot.sameMetadataPathAs(minimumPackage) })
        assertTrue(closure.any { it.packageRoot.sameMetadataPathAs(rangedPackage) })
        assertTrue(closure.none { it.identity.normalizedVersion == "3.0.0" })
    }

    @Test
    fun rejects_nuget_dependency_closure_that_selects_multiple_versions_of_one_package() {
        val assembly = managedMetadataSample()
        val globalPackagesRoot = temporary.newFolder().toPath()
        createRestoredNuGetPackage(
            globalPackagesRoot = globalPackagesRoot,
            packageId = "Sample.Root",
            version = "1.0.0",
            winmdSource = assembly,
            dependencies = listOf("Sample.Left" to "1.0.0", "Sample.Right" to "1.0.0"),
        )
        createRestoredNuGetPackage(
            globalPackagesRoot = globalPackagesRoot,
            packageId = "Sample.Left",
            version = "1.0.0",
            winmdSource = assembly,
            dependencies = listOf("Sample.Shared" to "[1.0.0, 2.0.0)"),
        )
        createRestoredNuGetPackage(
            globalPackagesRoot = globalPackagesRoot,
            packageId = "Sample.Right",
            version = "1.0.0",
            winmdSource = assembly,
            dependencies = listOf("Sample.Shared" to "[2.0.0, 3.0.0)"),
        )
        createRestoredNuGetPackage(
            globalPackagesRoot = globalPackagesRoot,
            packageId = "Sample.Shared",
            version = "1.5.0",
            winmdSource = assembly,
        )
        createRestoredNuGetPackage(
            globalPackagesRoot = globalPackagesRoot,
            packageId = "Sample.Shared",
            version = "2.5.0",
            winmdSource = assembly,
        )

        val failure = runCatching {
            WinRTNuGetPackageResolver.resolveClosure(
                WinRTNuGetPackageIdentity("Sample.Root", "1.0.0"),
                listOf(globalPackagesRoot),
            )
        }.exceptionOrNull()

        assertTrue(failure is IllegalArgumentException)
        assertTrue(failure?.message.orEmpty().contains("Sample.Shared"))
        assertTrue(failure?.message.orEmpty().contains("1.5.0"))
        assertTrue(failure?.message.orEmpty().contains("2.5.0"))
    }

    @Test
    fun reuses_nearest_nuget_dependency_version_when_later_constraint_is_satisfied() {
        val assembly = managedMetadataSample()
        val globalPackagesRoot = temporary.newFolder().toPath()
        createRestoredNuGetPackage(
            globalPackagesRoot = globalPackagesRoot,
            packageId = "Sample.Root",
            version = "1.0.0",
            winmdSource = assembly,
            dependencies = listOf("Sample.Shared" to "2.0.4", "Sample.Indirect" to "1.0.0"),
        )
        val selectedSharedPackage = createRestoredNuGetPackage(
            globalPackagesRoot = globalPackagesRoot,
            packageId = "Sample.Shared",
            version = "2.0.4",
            winmdSource = assembly,
        )
        createRestoredNuGetPackage(
            globalPackagesRoot = globalPackagesRoot,
            packageId = "Sample.Shared",
            version = "2.0.3",
            winmdSource = assembly,
        )
        createRestoredNuGetPackage(
            globalPackagesRoot = globalPackagesRoot,
            packageId = "Sample.Indirect",
            version = "1.0.0",
            winmdSource = assembly,
            dependencies = listOf("Sample.Shared" to "2.0.3"),
        )

        val closure = WinRTNuGetPackageResolver.resolveClosure(
            WinRTNuGetPackageIdentity("Sample.Root", "1.0.0"),
            listOf(globalPackagesRoot),
        )

        val sharedPackages = closure.filter {
            it.identity.normalizedPackageId.equals("Sample.Shared", ignoreCase = true)
        }
        assertEquals(1, sharedPackages.size)
        assertTrue(sharedPackages.single().packageRoot.sameMetadataPathAs(selectedSharedPackage))
    }

    @Test
    fun nuget_resolver_matches_cli_global_packages_output_and_environment_fallback() {
        val cliGlobalPackagesRoot = temporary.newFolder().toPath()
        val envGlobalPackagesRoot = temporary.newFolder().toPath()
        val userHome = temporary.newFolder().toPath()

        assertEquals(
            listOf(cliGlobalPackagesRoot),
            WinRTNuGetPackageResolver.parseNuGetGlobalPackagesOutput("global-packages: $cliGlobalPackagesRoot"),
        )
        assertEquals(
            envGlobalPackagesRoot,
            WinRTNuGetPackageResolver.defaultGlobalPackagesRoot(
                environment = mapOf("NUGET_PACKAGES" to envGlobalPackagesRoot.toString()),
                userHome = userHome.resolve("ignored").toString(),
            ),
        )
        assertEquals(
            userHome.resolve(".nuget").resolve("packages"),
            WinRTNuGetPackageResolver.defaultGlobalPackagesRoot(
                environment = emptyMap(),
                userHome = userHome.toString(),
            ),
        )
        assertEquals(
            WinRTMetadataSource.nugetPackage("Sample.Package", "1.0.0"),
            WinRTMetadataSource.parse("nuget:Sample.Package@1.0.0"),
        )
    }

    @Test
    fun nuget_resolver_keeps_each_global_packages_root_as_one_absolute_path() {
        val explicitRoot = temporary.newFolder().toPath()
        val cliRoot = temporary.newFolder().toPath()
        val environmentRoot = temporary.newFolder().toPath()
            .resolve("nested")
            .resolve("packages")

        assertEquals(
            listOf(explicitRoot, cliRoot, environmentRoot).map { it.toAbsolutePath().normalize() },
            WinRTNuGetPackageResolver.globalPackagesRoots(
                explicitRoots = listOf(explicitRoot),
                nugetLocalsOutput = "global-packages: $cliRoot",
                environment = mapOf("NUGET_PACKAGES" to environmentRoot.toString()),
                userHome = null,
            ),
        )
    }

    @Test
    fun nuget_resolver_prefers_longest_version_suffix_for_cli_install_directories() {
        assertEquals(
            WinRTNuGetPackageIdentity("Microsoft.WindowsAppSDK.WinUI", "1.8.260415005"),
            WinRTNuGetPackageResolver.parsePackageIdentityFromInstallName("Microsoft.WindowsAppSDK.WinUI.1.8.260415005"),
        )
        assertEquals(
            WinRTNuGetPackageIdentity("Sample.Package", "1.0.0"),
            WinRTNuGetPackageResolver.parsePackageIdentityFromInstallName("Sample.Package.1.0.0"),
        )
    }

    @Test
    fun loads_cli_metadata_with_auxiliary_tables_used_by_real_winmd_caches() {
        val assembly = buildAuxiliaryTableMetadataSample()

        val model = WinRTMetadataLoader.load(assembly).normalized()
        val inventory = WinRTMetadataLoader.loadAuxiliaryTableInventory(WinRTMetadataSource.path(assembly))

        val namespace = model.namespaces.single { it.name == "Sample.Auxiliary" }
        val container = namespace.types.single { it.name == "Container" }
        assertTrue(container.methods.any { it.name == "Ping" })
        assertTrue(inventory.table("ExportedType").single().rowCount > 0)
        assertTrue(inventory.table("ManifestResource").single().rowCount > 0)
        assertTrue(inventory.table("NestedClass").single().rowCount > 0)
        assertTrue(inventory.table("MethodSpec").single().modeled)
    }

    @Test
    fun loads_exclusive_interface_properties_from_cli_metadata() {
        val assembly = buildExclusiveInterfacePropertyMetadataSample()

        val model = WinRTMetadataLoader.load(assembly).normalized()
        val composition = model.namespaces.single { it.name == "Microsoft.UI.Composition" }
        val supportsBackdrop = composition.types.single { it.name == "ICompositionSupportsSystemBackdrop" }

        assertTrue(supportsBackdrop.isExclusiveTo)
        assertEquals(emptyList<String>(), supportsBackdrop.methods.map { it.name })
        val property = supportsBackdrop.properties.single()
        assertEquals("SystemBackdrop", property.name)
        assertEquals("Microsoft.UI.Xaml.Media.SystemBackdrop", property.typeName)
        assertEquals("get_SystemBackdrop", property.getterMethodName)
        assertEquals("set_SystemBackdrop", property.setterMethodName)
        assertTrue(property.hasValidAccessors)
    }

    private fun findWindowsAppSdkPackage(): Path? {
        System.getenv("KOTLIN_WINRT_WINDOWS_APP_SDK_NUGET")
            ?.takeIf(String::isNotBlank)
            ?.let(Path::of)
            ?.takeIf { it.isRegularFile() }
            ?.let { return it }

        val roots = listOfNotNull(
            System.getProperty("user.home")?.let { Path.of(it, ".nuget", "packages", "microsoft.windowsappsdk") },
            Path.of("E:\\Documents\\Visual Studio Project"),
            Path.of("D:\\Documents\\Visual Studio Project"),
        ).filter { it.exists() }

        return roots.asSequence()
            .flatMap { root ->
                Files.walk(root, 8).use { stream ->
                    stream
                        .filter(Files::isRegularFile)
                        .filter { it.name.startsWith("Microsoft.WindowsAppSDK.", ignoreCase = true) }
                        .filter { it.name.endsWith(".nupkg", ignoreCase = true) }
                        .toList()
                        .asSequence()
                }
            }
            .sortedWith(compareBy<Path> { it.name }.reversed())
            .firstNotNullOfOrNull(::installedXamlPackage)
    }

    private fun installedXamlPackage(archive: Path): Path? =
        runCatching {
            ZipFile(archive.toFile()).use { zip ->
                val metadata = zip.entries().asSequence()
                    .filter { !it.isDirectory && it.name.endsWith(".winmd", ignoreCase = true) }
                    .toList()
                if (metadata.none { it.name.substringAfterLast('/').equals("Microsoft.UI.Xaml.winmd", ignoreCase = true) }) {
                    return null
                }
                val root = archive.parent
                // A packages.config or global-packages restore already contains the inputs to the real SDK sweep.
                val idAndVersion = archive.name.removeSuffix(".nupkg")
                val restored = root.name.equals(idAndVersion, ignoreCase = true) ||
                    "${root.parent?.fileName}.${root.name}".equals(idAndVersion, ignoreCase = true)
                if (!restored) return archive
                val hasMetadata = metadata.all { entry ->
                    val file = root.resolve(entry.name).normalize()
                    file.startsWith(root) && file.isRegularFile() && Files.size(file) == entry.size
                }
                if (hasMetadata) root else archive
            }
        }.getOrNull()

    private fun Path.sameMetadataPathAs(other: Path): Boolean =
        toCanonicalTestPath().equals(other.toCanonicalTestPath(), ignoreCase = isWindowsHost())

    private fun Path.toCanonicalTestPath(): String =
        runCatching { toRealPath().toString() }
            .getOrElse { toAbsolutePath().normalize().toString() }

    private fun isWindowsHost(): Boolean =
        System.getProperty("os.name").startsWith("Windows", ignoreCase = true)

    private fun createRestoredNuGetPackage(
        globalPackagesRoot: Path,
        packageId: String,
        version: String,
        winmdSource: Path,
        dependencies: List<Pair<String, String>> = emptyList(),
    ): Path {
        val packageRoot = globalPackagesRoot.resolve(packageId.lowercase()).resolve(version)
        val winmdPath = packageRoot.resolve("lib/net8.0/$packageId.winmd")
        winmdPath.parent.createDirectories()
        Files.copy(winmdSource, winmdPath)
        packageRoot.resolve("$packageId.nuspec").writeText(
            buildString {
                appendLine("""<?xml version="1.0" encoding="utf-8"?>""")
                appendLine("""<package><metadata><id>$packageId</id><version>$version</version>""")
                if (dependencies.isNotEmpty()) {
                    appendLine("<dependencies>")
                    dependencies.forEach { (dependencyId, dependencyVersion) ->
                        appendLine("""<dependency id="$dependencyId" version="$dependencyVersion" />""")
                    }
                    appendLine("</dependencies>")
                }
                appendLine("</metadata></package>")
            },
        )
        return packageRoot
    }

    companion object {
        @ClassRule
        @JvmField
        val sharedSampleDirectory = TemporaryFolder.builder().assureDeletion().build()
    }

    private fun managedMetadataSample(): Path = synchronized(sharedSampleDirectory) {
        val assembly = sharedSampleDirectory.root.toPath().resolve("SampleMetadata.dll")
        if (!Files.exists(assembly)) Files.move(buildManagedMetadataSample(), assembly)
        assembly
    }

    private fun buildManagedMetadataSample(): Path {
        val dotnet = findDotnet()
        assumeTrue("dotnet CLI is required for Metadata 2.1 tests", dotnet != null)
        val tempDir = temporary.newFolder().toPath()
        val projectDir = tempDir.resolve("SampleMetadata")
        projectDir.createDirectories()

        projectDir.resolve("SampleMetadata.csproj").writeText(
            """
            <Project Sdk="Microsoft.NET.Sdk">
              <PropertyGroup>
                <TargetFramework>net8.0</TargetFramework>
                <ImplicitUsings>disable</ImplicitUsings>
                <Nullable>disable</Nullable>
                <GenerateAssemblyInfo>false</GenerateAssemblyInfo>
                <GenerateTargetFrameworkAttribute>false</GenerateTargetFrameworkAttribute>
              </PropertyGroup>
            </Project>
            """.trimIndent(),
        )
        projectDir.resolve("MetadataTypes.cs").writeText(
            """
            namespace Windows.Foundation.Metadata
            {
                using System;

                [AttributeUsage(AttributeTargets.Class | AttributeTargets.Interface, AllowMultiple = false)]
                public sealed class GuidAttribute : Attribute
                {
                    public GuidAttribute(string value) {}
                }

                [AttributeUsage(AttributeTargets.Class, AllowMultiple = true)]
                public sealed class ActivatableAttribute : Attribute
                {
                    public ActivatableAttribute() {}
                    public ActivatableAttribute(string factoryInterfaceName, uint version) {}
                }

                [AttributeUsage(AttributeTargets.Class, AllowMultiple = true)]
                public sealed class StaticAttribute : Attribute
                {
                    public StaticAttribute(string interfaceName, uint version, string contract) {}
                }

                [AttributeUsage(AttributeTargets.Class, AllowMultiple = true)]
                public sealed class ComposableAttribute : Attribute
                {
                    public ComposableAttribute(string factoryInterfaceName) {}
                    public ComposableAttribute(Type factory, CompositionType visibility, uint version, string contract) {}
                }

                [AttributeUsage(AttributeTargets.All, AllowMultiple = false)]
                public sealed class DefaultAttribute : Attribute {}

                [AttributeUsage(AttributeTargets.All, AllowMultiple = false)]
                public sealed class OverridableAttribute : Attribute {}

                [AttributeUsage(AttributeTargets.All, AllowMultiple = false)]
                public sealed class ProtectedAttribute : Attribute {}

                [AttributeUsage(AttributeTargets.Interface, AllowMultiple = false)]
                public sealed class ExclusiveToAttribute : Attribute
                {
                    public ExclusiveToAttribute(Type type) {}
                }

                [AttributeUsage(AttributeTargets.Interface, AllowMultiple = false)]
                public sealed class ProjectionInternalAttribute : Attribute {}

                [AttributeUsage(AttributeTargets.Struct, AllowMultiple = false)]
                public sealed class ApiContractAttribute : Attribute {}

                public enum CompositionType { Protected = 1, Public = 2 }
                public enum FeatureStage { AlwaysDisabled, DisabledByDefault, EnabledByDefault, AlwaysEnabled }
                public sealed class ExperimentalAttribute : Attribute {}
                public sealed class FeatureAttribute : Attribute { public FeatureAttribute(FeatureStage stage, bool all) {} }
                public sealed class RemoteAsyncAttribute : Attribute {}
                public sealed class DualApiPartitionAttribute : Attribute {}
                public sealed class LengthIsAttribute : Attribute { public LengthIsAttribute(int index) {} }
                public sealed class RangeAttribute : Attribute { public RangeAttribute(int min, int max) {} }
                public sealed class VariantAttribute : Attribute {}
                public enum DeprecationType { Deprecate, Remove }
                public enum ThreadingModel { STA, MTA, Both }
                public enum MarshalingType { None, Agile, Standard }
                public enum GCPressureAmount { Low, Medium, High }

                [AttributeUsage(AttributeTargets.All, AllowMultiple = true)]
                public sealed class ContractVersionAttribute : Attribute
                {
                    public ContractVersionAttribute(Type contract, uint version) {}
                    public ContractVersionAttribute(string contract, uint version) {}
                }

                [AttributeUsage(AttributeTargets.All, AllowMultiple = false)]
                public sealed class VersionAttribute : Attribute
                {
                    public VersionAttribute(uint version) {}
                }

                [AttributeUsage(AttributeTargets.All, AllowMultiple = true)]
                public sealed class PreviousContractVersionAttribute : Attribute
                {
                    public PreviousContractVersionAttribute(Type contract, uint version) {}
                    public PreviousContractVersionAttribute(string contract, uint version) {}
                }

                [AttributeUsage(AttributeTargets.All, AllowMultiple = true)]
                public sealed class DeprecatedAttribute : Attribute
                {
                    public DeprecatedAttribute(string message, DeprecationType type, uint version, string contract) {}
                }

                [AttributeUsage(AttributeTargets.All, AllowMultiple = false)]
                public sealed class ThreadingAttribute : Attribute
                {
                    public ThreadingAttribute(ThreadingModel model) {}
                }

                [AttributeUsage(AttributeTargets.All, AllowMultiple = false)]
                public sealed class MarshalingBehaviorAttribute : Attribute
                {
                    public MarshalingBehaviorAttribute(MarshalingType type) {}
                }

                [AttributeUsage(AttributeTargets.All, AllowMultiple = false)]
                public sealed class MuseAttribute : Attribute {}

                [AttributeUsage(AttributeTargets.All, AllowMultiple = false)]
                public sealed class WebHostHiddenAttribute : Attribute {}

                [AttributeUsage(AttributeTargets.All, AllowMultiple = false)]
                public sealed class FastAbiAttribute : Attribute {}

                [AttributeUsage(AttributeTargets.Class, AllowMultiple = false)]
                public sealed class GCPressureAttribute : Attribute
                {
                    public GCPressureAmount Amount { get; set; }
                }

                [AttributeUsage(AttributeTargets.Method, AllowMultiple = false)]
                public sealed class OverloadAttribute : Attribute
                {
                    public OverloadAttribute(string method) {}
                }

                [AttributeUsage(AttributeTargets.Method, AllowMultiple = false)]
                public sealed class DefaultOverloadAttribute : Attribute {}

                [AttributeUsage(AttributeTargets.Method | AttributeTargets.Property, AllowMultiple = false)]
                public sealed class NoExceptionAttribute : Attribute {}
            }

            namespace Sample.Foundation
            {
                [Windows.Foundation.Metadata.Guid("11111111-1111-1111-1111-111111111111")]
                public interface IWidgetBase {}

                [Windows.Foundation.Metadata.Guid("22222222-2222-2222-2222-222222222222")]
                public interface IWidget : IWidgetBase
                {
                    string Name { get; }
                    [Windows.Foundation.Metadata.NoException, Windows.Foundation.Metadata.Experimental]
                    int Value { get; [param: Windows.Foundation.Metadata.Range(-2, 7)] set; }
                    [Windows.Foundation.Metadata.Deprecated("New event", Windows.Foundation.Metadata.DeprecationType.Remove, 1, "Old")]
                    [Windows.Foundation.Metadata.Feature(Windows.Foundation.Metadata.FeatureStage.EnabledByDefault, true)]
                    event WidgetHandler Changed;
                    [Windows.Foundation.Metadata.RemoteAsync]
                    [Windows.Foundation.Metadata.Deprecated("New method", Windows.Foundation.Metadata.DeprecationType.Deprecate, 1, "Old")]
                    [Windows.Foundation.Metadata.Version(0x10000)]
                    [Windows.Foundation.Metadata.ContractVersion("Windows.Foundation.UniversalApiContract", 0x90000)]
                    [Windows.Foundation.Metadata.ContractVersion("Windows.Foundation.UniversalApiContract", 0xb0000)]
                    [Windows.Foundation.Metadata.PreviousContractVersion("Old", 0x70000)]
                    [Windows.Foundation.Metadata.Overload("UpdateWithState")]
                    [Windows.Foundation.Metadata.DefaultOverload]
                    void Update([Windows.Foundation.Metadata.Variant] string input, out int written,
                        [Windows.Foundation.Metadata.Range(-3, 42)] ref int state);
                    [Windows.Foundation.Metadata.NoException]
                    void UpdateArrays(
                        [System.Runtime.InteropServices.In, Windows.Foundation.Metadata.LengthIs(1)] int[] input,
                        [System.Runtime.InteropServices.Out] int[] filled,
                        out int[] received);
                    int WithDefault(int amount = 7);
                }

                [Windows.Foundation.Metadata.Deprecated("New factory", Windows.Foundation.Metadata.DeprecationType.Deprecate, 1, "Old")]
                public interface IWidgetFactory {}

                public interface IWidgetProtectedFactory {}

                public interface IWidgetStatics {}

                public interface IBox<T> {}

                public interface IConstrainedBox<TItem> : IBox<string> where TItem : IWidgetBase
                {
                    TItem Item { get; }
                }

                public interface ISpecialShapes
                {
                    Windows.Foundation.Collections.IVector<string> Items { get; }
                    Windows.Foundation.Collections.IMap<string, int> Lookup { get; }
                    Microsoft.UI.Xaml.Interop.IBindableIterable BindableItems { get; }
                    Microsoft.UI.Xaml.Interop.IBindableVector BindableVector { get; }
                    Windows.Foundation.IReference<int> MaybeValue { get; }
                    Windows.Foundation.IReferenceArray<string> MaybeNames { get; }
                    Windows.Foundation.IAsyncAction StartAsync();
                    Windows.Foundation.IAsyncActionWithProgress<int> StartWithProgressAsync();
                    Windows.Foundation.IAsyncOperation<string> LoadAsync();
                    Windows.Foundation.IAsyncOperationWithProgress<string, int> LoadWithProgressAsync();
                    event Windows.Foundation.EventHandler<string> StatusChanged;
                    event Windows.Foundation.TypedEventHandler<IWidget, string> WidgetChanged;
                    event Windows.Foundation.Collections.VectorChangedEventHandler<string> ItemsChanged;
                    event Windows.Foundation.Collections.MapChangedEventHandler<string, int> LookupChanged;
                    event Microsoft.UI.Xaml.Data.PropertyChangedEventHandler PropertyChanged;
                    event Microsoft.UI.Xaml.Interop.NotifyCollectionChangedEventHandler CollectionChanged;
                }

                [Windows.Foundation.Metadata.Guid("44444444-4444-4444-4444-444444444444")]
                public interface IGenericWidget<T>
                {
                    IBox<string> PrimaryBox { get; }
                    IBox<T[]> Transform(IBox<T> input, out IBox<int> written, ref IBox<IBox<string>> state);
                }

                [Windows.Foundation.Metadata.ExclusiveTo(typeof(IWidget))]
                public interface IWidgetOverrides {}

                [WinRT.Interop.ProjectionInternal]
                public interface IInternalContract {}

                public enum AttributeMode {
                    Default,
                    [Windows.Foundation.Metadata.Deprecated("Old value", Windows.Foundation.Metadata.DeprecationType.Deprecate, 1, "Old")]
                    Important
                }

                [System.AttributeUsage(System.AttributeTargets.Class, AllowMultiple = false)]
                public sealed class AttributeProbeAttribute : System.Attribute
                {
                    public AttributeProbeAttribute(string name, System.Type targetType, AttributeMode mode, int[] values, byte[] codes) {}
                    public bool Enabled { get; set; }
                    public char Code { get; set; }
                    public float Weight { get; set; }
                    public string[] Tags { get; set; }
                }

                [Windows.Foundation.Metadata.Guid("33333333-3333-3333-3333-333333333333")]
                [Windows.Foundation.Metadata.Activatable]
                [Windows.Foundation.Metadata.Activatable("Sample.Foundation.IWidgetFactory", 0x30000)]
                [Windows.Foundation.Metadata.Static("Sample.Foundation.IWidgetStatics", 0xe0000, "Windows.Foundation.UniversalApiContract")]
                [Windows.Foundation.Metadata.Composable(typeof(IWidgetFactory), Windows.Foundation.Metadata.CompositionType.Public, 0x130000, "Windows.Foundation.UniversalApiContract")]
                [Windows.Foundation.Metadata.Composable("Sample.Foundation.IWidgetProtectedFactory")]
                [Windows.Foundation.Metadata.ContractVersion("Windows.Foundation.UniversalApiContract", 0x00030000)]
                [Windows.Foundation.Metadata.Version(0x00020000)]
                [Windows.Foundation.Metadata.PreviousContractVersion("Windows.Foundation.UniversalApiContract", 0x00010000)]
                [Windows.Foundation.Metadata.Deprecated("Use Widget2", Windows.Foundation.Metadata.DeprecationType.Remove, 0x00040000, "Windows.Foundation.UniversalApiContract")]
                [Windows.Foundation.Metadata.Threading(Windows.Foundation.Metadata.ThreadingModel.Both)]
                [Windows.Foundation.Metadata.MarshalingBehavior(Windows.Foundation.Metadata.MarshalingType.Agile)]
                [Windows.Foundation.Metadata.Muse]
                [Windows.Foundation.Metadata.WebHostHidden]
                [AttributeProbe("widget", typeof(IWidget), AttributeMode.Important, new int[] { 1, 2, 3 }, new byte[] { 4, 5 }, Enabled = true, Code = 'Z', Weight = 1.5f, Tags = new string[] { "alpha", "beta" })]
                public class Widget<T> : IWidget
                {
                    public const string Caption = "Windows Ω";
                    public const float Scale = -1.5f;
                    public const double Offset = 0.25;
                    public string Name => "widget";
                    public int Value { get; set; }
                    public event WidgetHandler Changed;

                    public void Update(string input, out int written, ref int state)
                    {
                        written = input.Length;
                        state += 1;
                        Changed?.Invoke();
                    }

                    public void UpdateArrays(
                        [System.Runtime.InteropServices.In] int[] input,
                        [System.Runtime.InteropServices.Out] int[] filled,
                        out int[] received)
                    {
                        filled = input;
                        received = input;
                    }

                    public int WithDefault(int amount = 7) => amount;
                }

                public enum Color : uint { Red, Blue }

                public enum Priority { Low, High }

                [System.Runtime.InteropServices.StructLayout(System.Runtime.InteropServices.LayoutKind.Explicit, Pack = 4, Size = 16)]
                public struct Point
                {
                    [System.Runtime.InteropServices.FieldOffset(0)]
                    [Windows.Foundation.Metadata.DualApiPartition]
                    public int X;
                    [System.Runtime.InteropServices.FieldOffset(8)]
                    public short Y;
                    public const int Magic = 42;
                }

                [Windows.Foundation.Metadata.ApiContract]
                public struct WidgetContract { public int Version; }

                public sealed class WidgetAttribute : System.Attribute {}

                [Windows.Foundation.Metadata.FastAbi]
                [Windows.Foundation.Metadata.GCPressure(Amount = Windows.Foundation.Metadata.GCPressureAmount.Medium)]
                public static class WidgetStaticsClass {}

                public delegate void WidgetHandler();
            }

            namespace WinRT.Interop
            {
                using System;

                [AttributeUsage(AttributeTargets.Interface, AllowMultiple = false)]
                public sealed class ProjectionInternalAttribute : Attribute {}
            }

            namespace Windows.Foundation
            {
                public interface IAsyncInfo {}

                public interface IAsyncAction : IAsyncInfo {}

                public interface IAsyncActionWithProgress<TProgress> : IAsyncInfo {}

                public interface IAsyncOperation<TResult> : IAsyncInfo {}

                public interface IAsyncOperationWithProgress<TResult, TProgress> : IAsyncInfo {}

                public interface IReference<T> {}

                public interface IReferenceArray<T> {}

                public delegate void EventHandler<T>(object sender, T args);

                public delegate void TypedEventHandler<TSender, TResult>(TSender sender, TResult args);

                public delegate void AsyncActionProgressHandler<TProgress>(IAsyncActionWithProgress<TProgress> asyncInfo, TProgress progressInfo);

                public delegate void AsyncOperationProgressHandler<TResult, TProgress>(IAsyncOperationWithProgress<TResult, TProgress> asyncInfo, TProgress progressInfo);
            }

            namespace Windows.Foundation.Collections
            {
                public interface IIterable<T> {}

                public interface IIterator<T> {}

                public interface IVectorView<T> : IIterable<T> {}

                public interface IVector<T> : IIterable<T> {}

                public interface IMapView<TKey, TValue> : IIterable<IKeyValuePair<TKey, TValue>> {}

                public interface IMap<TKey, TValue> : IIterable<IKeyValuePair<TKey, TValue>> {}

                public interface IKeyValuePair<TKey, TValue> {}

                public delegate void VectorChangedEventHandler<T>(IVector<T> sender, object args);

                public delegate void MapChangedEventHandler<TKey, TValue>(IMap<TKey, TValue> sender, object args);
            }

            namespace Microsoft.UI.Xaml.Data
            {
                public delegate void PropertyChangedEventHandler(object sender, object args);
            }

            namespace Microsoft.UI.Xaml.Interop
            {
                public interface IBindableIterable {}

                public interface IBindableVector {}

                public delegate void NotifyCollectionChangedEventHandler(object sender, object args);
            }
            """.trimIndent(),
        )

        runProcess(
            workingDirectory = projectDir,
            command = listOf(dotnet!!.toString(), "build", "-nologo", "-clp:ErrorsOnly"),
        )
        return projectDir.resolve("bin/Debug/net8.0/SampleMetadata.dll")
    }

    private fun buildAuxiliaryTableMetadataSample(): Path {
        val dotnet = findDotnet()
        assumeTrue("dotnet CLI is required for Metadata 3.2 tests", dotnet != null)
        val tempDir = temporary.newFolder().toPath()
        val forwardedDir = tempDir.resolve("ForwardedTypes")
        val mainDir = tempDir.resolve("AuxiliaryMetadata")
        forwardedDir.createDirectories()
        mainDir.createDirectories()

        forwardedDir.resolve("ForwardedTypes.csproj").writeText(
            """
            <Project Sdk="Microsoft.NET.Sdk">
              <PropertyGroup>
                <TargetFramework>net8.0</TargetFramework>
                <ImplicitUsings>disable</ImplicitUsings>
                <Nullable>disable</Nullable>
                <GenerateAssemblyInfo>false</GenerateAssemblyInfo>
                <GenerateTargetFrameworkAttribute>false</GenerateTargetFrameworkAttribute>
              </PropertyGroup>
            </Project>
            """.trimIndent(),
        )
        forwardedDir.resolve("ForwardedTypes.cs").writeText(
            """
            namespace External.Forwarded
            {
                public class ForwardedWidget {}
            }
            """.trimIndent(),
        )
        runProcess(
            workingDirectory = forwardedDir,
            command = listOf(dotnet!!.toString(), "build", "-nologo", "-clp:ErrorsOnly"),
        )

        mainDir.resolve("Resources").createDirectories()
        mainDir.resolve("Resources").resolve("sample.txt").writeText("resource")
        mainDir.resolve("AuxiliaryMetadata.csproj").writeText(
            """
            <Project Sdk="Microsoft.NET.Sdk">
              <PropertyGroup>
                <TargetFramework>net8.0</TargetFramework>
                <ImplicitUsings>disable</ImplicitUsings>
                <Nullable>disable</Nullable>
                <GenerateAssemblyInfo>false</GenerateAssemblyInfo>
                <GenerateTargetFrameworkAttribute>false</GenerateTargetFrameworkAttribute>
              </PropertyGroup>
              <ItemGroup>
                <Reference Include="ForwardedTypes">
                  <HintPath>..\ForwardedTypes\bin\Debug\net8.0\ForwardedTypes.dll</HintPath>
                </Reference>
                <EmbeddedResource Include="Resources\sample.txt" LogicalName="Sample.Auxiliary.sample.txt" />
              </ItemGroup>
            </Project>
            """.trimIndent(),
        )
        mainDir.resolve("AuxiliaryTypes.cs").writeText(
            """
            [assembly: System.Runtime.CompilerServices.TypeForwardedTo(typeof(External.Forwarded.ForwardedWidget))]

            namespace Sample.Auxiliary
            {
                public class Container
                {
                    public class Nested {}

                    public void Ping() {}
                }
            }
            """.trimIndent(),
        )
        runProcess(
            workingDirectory = mainDir,
            command = listOf(dotnet.toString(), "build", "-nologo", "-clp:ErrorsOnly"),
        )
        return mainDir.resolve("bin/Debug/net8.0/AuxiliaryMetadata.dll")
    }

    private fun buildExclusiveInterfacePropertyMetadataSample(): Path {
        val dotnet = findDotnet()
        assumeTrue("dotnet CLI is required for exclusive interface property metadata tests", dotnet != null)
        val tempDir = temporary.newFolder().toPath()
        val projectDir = tempDir.resolve("ExclusivePropertyMetadata")
        projectDir.createDirectories()

        projectDir.resolve("ExclusivePropertyMetadata.csproj").writeText(
            """
            <Project Sdk="Microsoft.NET.Sdk">
              <PropertyGroup>
                <TargetFramework>net8.0</TargetFramework>
                <ImplicitUsings>disable</ImplicitUsings>
                <Nullable>disable</Nullable>
                <GenerateAssemblyInfo>false</GenerateAssemblyInfo>
                <GenerateTargetFrameworkAttribute>false</GenerateTargetFrameworkAttribute>
              </PropertyGroup>
            </Project>
            """.trimIndent(),
        )
        projectDir.resolve("MetadataTypes.cs").writeText(
            """
            namespace Windows.Foundation.Metadata
            {
                using System;

                [AttributeUsage(AttributeTargets.Interface, AllowMultiple = false)]
                public sealed class ExclusiveToAttribute : Attribute
                {
                    public ExclusiveToAttribute(Type type) {}
                }
            }

            namespace Microsoft.UI.Xaml.Media
            {
                public class SystemBackdrop {}
            }

            namespace Microsoft.UI.Composition
            {
                [Windows.Foundation.Metadata.ExclusiveTo(typeof(CompositionTarget))]
                public interface ICompositionSupportsSystemBackdrop
                {
                    Microsoft.UI.Xaml.Media.SystemBackdrop SystemBackdrop { get; set; }
                }

                public class CompositionTarget : ICompositionSupportsSystemBackdrop
                {
                    public Microsoft.UI.Xaml.Media.SystemBackdrop SystemBackdrop { get; set; }
                }
            }
            """.trimIndent(),
        )
        runProcess(
            workingDirectory = projectDir,
            command = listOf(dotnet!!.toString(), "build", "-nologo", "-clp:ErrorsOnly"),
        )
        return projectDir.resolve("bin/Debug/net8.0/ExclusivePropertyMetadata.dll")
    }

    private fun buildWindowsSdkMetadataRoot(
        version: String,
        platformContracts: List<Pair<String, Path>>,
        extensionContracts: List<Pair<String, Path>> = emptyList(),
        contractVersion: String = "1.0.0.0",
    ): Path {
        val root = temporary.newFolder().toPath()
        addWindowsSdkVersion(root, version, platformContracts, extensionContracts, contractVersion)
        return root
    }

    private fun addWindowsSdkVersion(
        sdkRoot: Path,
        version: String,
        platformContracts: List<Pair<String, Path>>,
        extensionContracts: List<Pair<String, Path>> = emptyList(),
        contractVersion: String = "1.0.0.0",
    ) {
        writeApiContractXml(
            sdkRoot.resolve("Platforms").resolve("UAP").resolve(version).resolve("Platform.xml"),
            platformContracts.map { it.first },
            contractVersion,
        )
        platformContracts.forEach { (contractName, sourceAssembly) ->
            copyContractWinmd(sdkRoot, version, contractName, sourceAssembly, contractVersion)
        }
        if (extensionContracts.isNotEmpty()) {
            val manifest = sdkRoot
                .resolve("Extension SDKs")
                .resolve("SampleExtension")
                .resolve(version)
                .resolve("SDKManifest.xml")
            writeApiContractXml(manifest, extensionContracts.map { it.first })
            extensionContracts.forEach { (contractName, sourceAssembly) ->
                copyContractWinmd(sdkRoot, version, contractName, sourceAssembly)
            }
        }
    }

    private fun writeApiContractXml(
        path: Path,
        contractNames: List<String>,
        contractVersion: String = "1.0.0.0",
    ) {
        path.parent.createDirectories()
        path.writeText(
            buildString {
                appendLine("""<ApplicationPlatform xmlns="urn:schemas-microsoft-com:platform">""")
                appendLine("  <ContainedApiContracts>")
                contractNames.forEach { contractName ->
                    appendLine("""    <ApiContract name="$contractName" version="$contractVersion" />""")
                }
                appendLine("  </ContainedApiContracts>")
                appendLine("</ApplicationPlatform>")
            },
        )
    }

    private fun copyContractWinmd(
        sdkRoot: Path,
        sdkVersion: String,
        contractName: String,
        sourceAssembly: Path,
        contractVersion: String = "1.0.0.0",
    ) {
        val target = sdkRoot
            .resolve("References")
            .resolve(sdkVersion)
            .resolve(contractName)
            .resolve(contractVersion)
            .resolve("$contractName.winmd")
        target.parent.createDirectories()
        Files.copy(sourceAssembly, target)
    }

    private fun findDotnet(): Path? =
        runCatching {
            val locatorCommand = if (isWindows()) listOf("where", "dotnet") else listOf("which", "dotnet")
            val process = ProcessBuilder(locatorCommand)
                .redirectErrorStream(true)
                .start()
            val output = process.inputStream.bufferedReader().use { it.readText().trim() }
            val exitCode = process.waitFor()
            if (exitCode == 0 && output.isNotBlank()) {
                Path.of(output.lineSequence().first())
            } else {
                null
            }
        }.getOrNull()

    private fun isWindows(): Boolean = System.getProperty("os.name").startsWith("Windows", ignoreCase = true)

    private fun runProcess(workingDirectory: Path, command: List<String>) {
        assumeTrue("dotnet CLI is required for Metadata 2.1 tests", command.isNotEmpty())
        val processBuilder = ProcessBuilder(command)
            .directory(workingDirectory.toFile())
            .redirectErrorStream(true)
        processBuilder.environment()["DOTNET_ADD_GLOBAL_TOOLS_TO_PATH"] = "0"
        if (isWindows()) {
            processBuilder.environment()["APPDATA"] = workingDirectory.resolve(".appdata").createDirectories().toString()
            processBuilder.environment()["DOTNET_CLI_HOME"] = workingDirectory.resolve(".dotnet-home").createDirectories().toString()
        }
        val process = processBuilder.start()
        val output = process.inputStream.bufferedReader().use { it.readText() }
        val exitCode = process.waitFor()
        check(exitCode == 0) {
            "Command failed (${command.joinToString(" ")})\n$output"
        }
    }
}
