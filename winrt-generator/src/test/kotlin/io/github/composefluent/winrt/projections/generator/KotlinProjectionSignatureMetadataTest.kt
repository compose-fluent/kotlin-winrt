package io.github.composefluent.winrt.projections.generator

import io.github.composefluent.winrt.metadata.*
import io.github.composefluent.winrt.runtime.Guid
import io.github.composefluent.winrt.runtime.ParameterizedInterfaceId
import io.github.composefluent.winrt.runtime.WinRTCollectionInterfaceIds
import io.github.composefluent.winrt.runtime.WinRTTypeSignature
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class KotlinProjectionSignatureMetadataTest {
    @Test
    fun member_binding_preserves_the_first_owner_of_each_closed_interface() {
        fun accept(type: String, row: Int) = WinRTMethodDefinition(
            "Accept", "Unit", listOf(WinRTParameterDefinition("item", type)), methodRowId = row,
        )
        val sink = WinRTTypeDefinition(
            namespace = "Sample", name = "ISink", kind = WinRTTypeKind.Interface, genericParameterCount = 1,
            methods = listOf(accept("T0", 1).copy(isNoException = true)),
        )
        fun owner(name: String, vararg types: String) = WinRTTypeDefinition(
            namespace = "Sample", name = name, kind = WinRTTypeKind.Interface,
            implementedInterfaces = types.map { WinRTInterfaceImplementationDefinition("Sample.ISink<$it>") },
        )
        val first = owner("IFirst", "Int")
        val second = owner("ISecond", "Int", "String")
        val widget = WinRTTypeDefinition(
            namespace = "Sample", name = "Widget", kind = WinRTTypeKind.RuntimeClass,
            defaultInterfaceName = first.qualifiedName,
            implementedInterfaces = listOf(
                WinRTInterfaceImplementationDefinition(first.qualifiedName, isDefault = true),
                WinRTInterfaceImplementationDefinition(second.qualifiedName),
            ),
            methods = listOf(accept("Int", 2), accept("String", 3)),
        )
        val types = listOf(sink, first, second, widget)
        val plans = KotlinProjectionPlanner().planNamespace(
            WinRTNamespace("Sample", types), typesByQualifiedName = types.associateBy { it.qualifiedName },
        )
        val members = plans.single { it.type.name == "Widget" }.instanceMemberBindings
        assertEquals(listOf("Sample.IFirst", "Sample.ISecond"), members.map { it.ownerInterfaceQualifiedName })
        assertEquals(listOf("ACCEPT_2_SLOT", "ACCEPT_3_SLOT"), members.map { it.bindingName })
        assertTrue(members.all { it.slotInterfaceQualifiedName == sink.qualifiedName && it.slot == 6 && it.suppressHResultCheck })
    }

    @Test
    fun static_interface_matching_ignores_projection_nullability_but_preserves_winmd_direction() {
        val input = WinRTParameterDefinition("item", "Sample.Item?")
        val method = WinRTMethodDefinition("Convert", "String?", listOf(input))
        val projected = method.copy(returnTypeName = "String", isStatic = true,
            parameters = listOf(input.copy(name = "value", typeName = "Sample.Item")))
        assertTrue(method.matchesMethodSignature(projected))
        assertFalse(method.matchesMethodSignature(projected.copy(parameters = emptyList())))
        assertFalse(method.matchesMethodSignature(projected.copy(returnTypeName = "Int32")))
        for (direction in listOf(WinRTParameterDirection.Ref, WinRTParameterDirection.Out)) {
            val other = method.copy(parameters = listOf(input.copy(direction = direction)))
            assertFalse(other.matchesMethodSignature(projected))
        }
    }

    @Test
    fun static_overloads_with_the_same_local_row_keep_their_own_interface_and_slot() {
        for (row in listOf(null, 17)) {
            fun owner(argument: String, id: Int) = WinRTTypeDefinition(
                "Sample", "I${argument}Statics", WinRTTypeKind.Interface,
                iid = Guid("22334455-6677-8899-aabb-ccddeeff000$id"),
                methods = listOf(WinRTMethodDefinition(
                    "Read", "Int", listOf(WinRTParameterDefinition("value", argument)), methodRowId = row,
                )),
            )
            val owners = listOf(owner("Int", 1), owner("Long", 2))
            val store = WinRTTypeDefinition(
                "Sample", "Store", WinRTTypeKind.RuntimeClass,
                activation = WinRTActivationShape(staticInterfaceNames = owners.map { it.qualifiedName }),
                methods = owners.map { it.methods.single().copy(isStatic = true) },
            )
            val model = WinRTMetadataModel(listOf(WinRTNamespace("Sample", owners + store)))
            val plan = KotlinProjectionPlanner().plan(model).single { it.type.name == "Store" }
            val bindings = store.methods.map { checkNotNull(plan.staticMethodBinding(it)) }
            assertEquals(owners.map { it.qualifiedName }, bindings.map { it.slotInterfaceQualifiedName })
            assertEquals(2, bindings.map { it.bindingName }.distinct().size)
            assertTrue(bindings.all { it.slotConstantName == "READ_SLOT" && it.slot == 6 })
        }
    }

    @Test
    fun rowless_methods_and_accessors_follow_ranked_rows_in_the_same_local_vtable() {
        val source = WinRTTypeDefinition(
            "Sample", "ISource", WinRTTypeKind.Interface,
            methods = listOf(WinRTMethodDefinition("Read", "Int"), WinRTMethodDefinition("Reset", "Unit", methodRowId = 20)),
            properties = listOf(WinRTPropertyDefinition("Size", "Int", getterMethodName = "get_Size")),
            events = listOf(WinRTEventDefinition("Changed", "Sample.Handler", addMethodName = "add_Changed", removeMethodRowId = 30)),
        )
        val plan = KotlinProjectionPlanner().planNamespace(
            WinRTNamespace("Sample", listOf(source)), typesByQualifiedName = mapOf(source.qualifiedName to source),
        ).single()
        val slots = plan.abiSlotBindings.associate { it.constantName to it.slot }
        assertEquals(mapOf("RESET_SLOT" to 6, "CHANGED_REMOVE_SLOT" to 7, "SIZE_GETTER_SLOT" to 8,
            "CHANGED_ADD_SLOT" to 9, "READ_SLOT" to 10), slots)
        assertTrue(plan.instanceMemberBindings.all { it.slot == slots.getValue(it.slotConstantName) })
    }

    @Test
    fun vector_of_object_uses_the_same_signature_after_generic_substitution() {
        val iid = WinRTCollectionInterfaceIds.iVector
        val element = KotlinProjectionAbiTypeBinding(KotlinProjectionAbiValueKind.Object, "System.Object?")
        val signature = "cinterface(IInspectable)"
        val expected = "pinterface({913337e9-11a1-4345-a3a2-4e7f956e222d};$signature)"
        assertEquals(expected, closedVectorSignature(iid, element.copy(guidSignature = signature)))
        assertEquals(expected, closedVectorSignature(iid, element))
    }

    @Test
    fun common_signatures_and_authored_returns_require_the_same_winrt_arity() {
        val renderer = KotlinProjectionRenderer()
        val text = KotlinProjectionAbiTypeBinding(KotlinProjectionAbiValueKind.String, "String", guidSignature = "string")
        val expected = mapOf(
            "IAsyncAction" to 0, "IAsyncActionWithProgress" to 1,
            "IAsyncOperation" to 1, "IAsyncOperationWithProgress" to 2,
            "IIterable" to 1, "IVector" to 1, "IVectorView" to 1,
            "IMap" to 2, "IMapView" to 2, "IKeyValuePair" to 2,
        )
        for ((name, arity) in expected) {
            val mapped = MAPPED_TYPES.single { it.abiQualifiedName.substringAfterLast('.') == name }
            for (size in 0..3) {
                val result = KotlinProjectionAbiTypeBinding(
                    requireNotNull(mapped.abiValueKind), mapped.abiQualifiedName, typeArguments = List(size) { text },
                )
                val member = KotlinProjectionInstanceMemberBinding(
                    "Read", "Sample.ISource", "_source", "Sample.ISource", "Read", returnBinding = result,
                )
                assertEquals("$name/$size", size == arity, renderer.abiTypeSignature(result) != null)
                assertEquals("$name/$size", size == arity, authoredCcwBindingUnsupportedReason(renderer, member) == null)
            }
        }
    }

    @Test
    fun factory_methods_share_the_signature_and_slot_of_their_declared_owner() {
        val reference = WinRTTypeDefinition(
            "Windows.Foundation", "IReference", WinRTTypeKind.Interface,
            iid = IREFERENCE_GENERIC_INTERFACE_ID, genericParameterCount = 1,
        )
        val parameter = WinRTParameterDefinition("width", "Windows.Foundation.IReference<Float>")
        val owner = WinRTTypeDefinition(
            "Sample", "IWidgetFactory", WinRTTypeKind.Interface,
            iid = Guid("22334455-6677-8899-aabb-ccddeeff0001"),
            methods = listOf(
                WinRTMethodDefinition("Ignore", "Int", methodRowId = 7),
                WinRTMethodDefinition("Create", "Sample.Widget", listOf(parameter), methodRowId = 8),
            ),
        )
        val face = WinRTTypeDefinition("Sample", "IWidget", WinRTTypeKind.Interface,
            iid = Guid("22334455-6677-8899-aabb-ccddeeff0002"))
        val widget = WinRTTypeDefinition(
            "Sample", "Widget", WinRTTypeKind.RuntimeClass, defaultInterfaceName = face.qualifiedName,
            implementedInterfaces = listOf(WinRTInterfaceImplementationDefinition(face.qualifiedName, isDefault = true)),
            activation = WinRTActivationShape(isActivatable = true, activatableFactoryInterfaceName = owner.qualifiedName),
        )
        val model = WinRTMetadataModel(listOf(WinRTNamespace("Windows.Foundation", listOf(reference)),
            WinRTNamespace("Sample", listOf(owner, face, widget))))
        val plans = KotlinProjectionPlanner().plan(model)
        val plan = plans.single { it.type.name == "Widget" }
        val operation = plan.activationMethods.single()
        val types = KotlinProjectionAbiTypes(plan.typesByQualifiedName, false, model.semanticHelpers())
        val binding = operation.bindParameters(types).single().typeBinding
        assertEquals(parameterizedProjectionSignature(IREFERENCE_GENERIC_INTERFACE_ID, "f4"), binding.guidSignature)
        val factory = plans.single { it.type.name == "IWidgetFactory" }
        val member = factory.instanceMemberBindings.single { it.slotConstantName == operation.slotName }
        assertEquals(7, member.slot)
        assertEquals(member.parameterBindings.single().typeBinding.guidSignature, binding.guidSignature)
        val support = KotlinProjectionGenerator(emitSupportFiles = true).generate(model)
            .single { it.relativePath.endsWith("WinRTModulePlatformAbiCall.kt") }.contents
        val expected = ParameterizedInterfaceId.createFromParameterizedInterface(
            IREFERENCE_GENERIC_INTERFACE_ID, WinRTTypeSignature.float32(),
        )
        assertTrue(support, support.contains("Guid(\"$expected\")"))
    }

    @Test
    fun closed_reference_iids_require_matching_value_layouts() {
        fun reference(element: KotlinProjectionAbiTypeBinding) = KotlinProjectionAbiTypeBinding(
            KotlinProjectionAbiValueKind.Reference, "Windows.Foundation.IReference<${element.typeName}>",
            interfaceId = IREFERENCE_GENERIC_INTERFACE_ID, typeArguments = listOf(element),
            guidSignature = parameterizedProjectionSignature(IREFERENCE_GENERIC_INTERFACE_ID, checkNotNull(element.guidSignature)),
        )
        val number = KotlinProjectionAbiTypeBinding(KotlinProjectionAbiValueKind.Float, "Float", guidSignature = "f4")
        val mode = KotlinProjectionAbiTypeBinding(KotlinProjectionAbiValueKind.Enum, "Sample.Mode",
            enumUnderlyingType = WinRTIntegralType.UInt32, guidSignature = "enum(Sample.Mode;u4)")
        val item = KotlinProjectionAbiTypeBinding(KotlinProjectionAbiValueKind.Struct, "Sample.Item",
            structFieldBindings = listOf(number, mode), guidSignature = "struct(Sample.Item;f4;enum(Sample.Mode;u4))")
        val expected = ParameterizedInterfaceId.createFromParameterizedInterface(
            IREFERENCE_GENERIC_INTERFACE_ID, WinRTTypeSignature.struct("Sample.Item", WinRTTypeSignature.float32(),
                WinRTTypeSignature.enum("Sample.Mode", WinRTTypeSignature.uint32())),
        )
        assertEquals(expected, reference(item).verifiedClosedIid())
        assertEquals(null, reference(item.copy(structFieldBindings = listOf(mode, number))).verifiedClosedIid())
        assertEquals(null, reference(mode.copy(enumUnderlyingType = WinRTIntegralType.Int32)).verifiedClosedIid())
        assertEquals(null, reference(number.copy(guidSignature = "i4")).verifiedClosedIid())
    }

    @Test
    fun closed_handle_requires_the_same_nested_iids_as_the_projection() {
        val element = KotlinProjectionAbiTypeBinding(KotlinProjectionAbiValueKind.String, "String", guidSignature = "string")
        val ids = WinRTCollectionInterfaceIds
        val vector = KotlinProjectionAbiTypeBinding(
            KotlinProjectionAbiValueKind.MappedVector, "Windows.Foundation.Collections.IVector<String>",
            typeArguments = listOf(element), guidSignature = parameterizedProjectionSignature(ids.iVector, "string"),
        )
        fun iterator(item: KotlinProjectionAbiTypeBinding) = KotlinProjectionAbiTypeBinding(
            KotlinProjectionAbiValueKind.ProjectedInterface, "Windows.Foundation.Collections.IIterator<${item.typeName}>",
            interfaceId = ids.iIterator, typeArguments = listOf(item),
            guidSignature = item.guidSignature?.let { parameterizedProjectionSignature(ids.iIterator, it) },
        )
        val expected = ids.iterator(ids.vectorSignature(WinRTTypeSignature.string()))
        assertEquals(expected, iterator(vector).verifiedClosedIid())
        assertEquals(null, iterator(vector.copy(guidSignature = null)).verifiedClosedIid())
        val view = vector.copy(guidSignature = parameterizedProjectionSignature(ids.iVectorView, "string"))
        assertEquals(null, iterator(view).verifiedClosedIid())
    }

    @Test
    fun event_handler_constants_match_both_invoke_and_projected_argument_iids() {
        val generic = Guid("9DE1C535-6AE1-11E0-84E1-18A905BCC53F")
        val argsIid = Guid("D026DD64-5F26-5F15-A86A-0DEC8A431796")
        val argsName = "Microsoft.UI.Xaml.Data.DataErrorsChangedEventArgs"
        val shape = KotlinProjectionDelegateInvokeShape(generic,
            returnBinding = KotlinProjectionAbiTypeBinding(KotlinProjectionAbiValueKind.Unit, "Unit"))
        fun handler(id: Guid): KotlinProjectionAbiTypeBinding {
            val arg = WinRTTypeSignature.runtimeClass(argsName, WinRTTypeSignature.guid(id)).render()
            return KotlinProjectionAbiTypeBinding(
                KotlinProjectionAbiValueKind.Delegate, "Windows.Foundation.EventHandler<$argsName>",
                interfaceId = generic, delegateInvokeShape = shape, guidSignature = parameterizedProjectionSignature(generic, arg),
                typeArguments = listOf(KotlinProjectionAbiTypeBinding(KotlinProjectionAbiValueKind.ProjectedRuntimeClass,
                    argsName, argsName, interfaceId = id, guidSignature = arg)),
            )
        }
        val expected = ParameterizedInterfaceId.createFromParameterizedInterface(
            generic, WinRTTypeSignature.runtimeClass(argsName, WinRTTypeSignature.guid(argsIid)),
        )
        assertEquals(expected, handler(argsIid).verifiedClosedIid())
        assertEquals(null, handler(generic).verifiedClosedIid())
        assertEquals(null, handler(argsIid).copy(delegateInvokeShape = shape.copy(interfaceId = argsIid)).verifiedClosedIid())
    }

    @Test
    fun runtime_class_declaration_carries_its_closed_winmd_signature() {
        // CsWinRT GuidGenerator.GetSignature uses the declared runtime class and default IID
        // when constructing a closed generic delegate IID. This fact must travel with the type.
        val iid = "11111111-2222-3333-4444-555555555555"
        val model = WinRTMetadataModel(namespaces = listOf(WinRTNamespace("Sample", listOf(
            WinRTTypeDefinition(namespace = "Sample", name = "IWidget", kind = WinRTTypeKind.Interface,
                iid = Guid(iid)),
            WinRTTypeDefinition(namespace = "Sample", name = "Widget", kind = WinRTTypeKind.RuntimeClass,
                defaultInterfaceName = "Sample.IWidget",
                implementedInterfaces = listOf(WinRTInterfaceImplementationDefinition("Sample.IWidget", isDefault = true))),
        ))))
        val files = KotlinProjectionGenerator().generate(model).associateBy { it.relativePath.substringAfterLast('/') }
        val source = files.getValue("Widget.kt").contents
        assertTrue(source, source.contains("@WindowsRuntimeType(guidSignature ="))
        assertTrue(source, source.contains("\"rc(Sample.Widget;{$iid})\""))
    }
}
