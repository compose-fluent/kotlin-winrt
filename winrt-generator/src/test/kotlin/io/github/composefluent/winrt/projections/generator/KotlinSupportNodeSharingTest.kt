package io.github.composefluent.winrt.projections.generator

import io.github.composefluent.winrt.compiler.callsites.WinRTProjectionCallSiteAbiCodecRole
import com.squareup.kotlinpoet.ClassName
import com.squareup.kotlinpoet.CodeBlock
import com.squareup.kotlinpoet.UNIT
import io.github.composefluent.winrt.metadata.*
import io.github.composefluent.winrt.runtime.Guid
import org.junit.Assert.*
import org.junit.Test

class KotlinSupportNodeSharingTest {
    @Test
    fun composable_factories_share_names_between_instance_and_subclass_construction() {
        fun owner(ns: String, name: String, id: Int, vararg inputs: Pair<String, String>) = WinRTTypeDefinition(
            "Sample.$ns", name, WinRTTypeKind.Interface, iid = Guid("11223344-5566-7788-99aa-bbccddeeff0$id"),
            methods = listOf(WinRTMethodDefinition("Create$ns", "Sample.Panel",
                inputs.map { (input, type) -> WinRTParameterDefinition(input, type) } + listOf(
                    WinRTParameterDefinition("baseInterface", "System.Object"),
                    WinRTParameterDefinition("innerInterface", "System.Object")), methodRowId = 20)),
        )
        val owners = listOf(
            owner("A", "IFactory", 1),
            owner("B", "IFactory", 2, "value" to "String", "when" to "Int32", "ComposableFactory" to "Double"),
            owner("C", "IFactory_2", 3, "nativeObject" to "Int32", "_iFactory_2" to "Int32"),
            owner("D", "DEFAULT_INTERFACE", 4, "outerInterfaceId" to "Double", "Metadata" to "String"),
        )
        val face = WinRTTypeDefinition("Sample", "IPanel", WinRTTypeKind.Interface,
            iid = Guid("11223344-5566-7788-99aa-bbccddeeff05"))
        val panel = WinRTTypeDefinition("Sample", "Panel", WinRTTypeKind.RuntimeClass, isSealedType = false,
            defaultInterfaceName = face.qualifiedName,
            implementedInterfaces = listOf(WinRTInterfaceImplementationDefinition(face.qualifiedName, isDefault = true)),
            activation = WinRTActivationShape(factories = owners.map {
                WinRTAttributedFactoryShape(interfaceName = it.qualifiedName, kind = WinRTAttributedFactoryKind.Composable, isVisible = true)
            }))
        val model = WinRTMetadataModel(owners.map { WinRTNamespace(it.namespace, listOf(it)) } +
            WinRTNamespace("Sample", listOf(face, panel)))
        for (generator in listOf(KotlinProjectionGenerator(emitSupportFiles = true),
            KotlinProjectionGenerator(generationLayout = KotlinProjectionGenerationLayout.ExpectActualJvm))) {
            val files = generator.generate(model)
            val source = files.single { it.relativePath.endsWith("sample/Panel.kt") }
                .contents.replace(Regex("\\s+"), "")
            owners.zip(listOf("iFactory", "iFactory_3", "iFactory_2", "dEFAULT_INTERFACE_2")).forEach { (owner, cache) ->
                val iid = "${cache.uppercase()}_IID"
                assertTrue(source, source.contains("val$iid:Guid=Guid(\"${owner.iid}\")"))
                for (suffix in listOf("", "ForSubclass")) {
                    val method = owner.methods.single().name.replaceFirstChar(Char::lowercase)
                    val body = source.substringAfter("fun$method$suffix(", "").substringBefore("}")
                    assertTrue(body, body.contains("val__factory=_$cache"))
                }
            }
            assertTrue(source, source.contains("sample.d.DEFAULT_INTERFACE.Metadata.CREATED_SLOT"))
            assertTrue(source, source.contains("Panel.ComposableFactory.createB(value,`when`,ComposableFactory)"))
            assertTrue(source, source.contains("this.nativeObject=ComposableFactory.createC(nativeObject,_iFactory_2)"))
            assertTrue(source, source.contains("createDForSubclass(this,Panel.Metadata.DEFAULT_INTERFACE_IID,"))
            assertTrue(source, source.contains("createBForSubclass(`value`:Any,outerInterfaceId:Guid,p0:String,p1:Int,p2:Double"))
            assertTrue(files.any { it.relativePath.endsWith("IFactory_2.kt") && "this.nativeObject" in it.contents })
        }
    }

    @Test
    fun same_named_interfaces_use_their_own_vtables_in_proxies_and_runtime_classes() {
        fun origin(side: String, id: String) = WinRTTypeDefinition("Sample.$side", "IOrigin", WinRTTypeKind.Interface,
            iid = Guid(id), methods = listOf(WinRTMethodDefinition("Read$side", "Int", methodRowId = 10)))
        val left = origin("Left", "11223344-5566-7788-99aa-bbccddeeff01")
        val right = origin("Right", "11223344-5566-7788-99aa-bbccddeeff02")
        val cached = origin("Zed", "11223344-5566-7788-99aa-bbccddeeff04").copy(name = "IOriginCache")
        val reader = WinRTTypeDefinition("Sample", "IReader", WinRTTypeKind.Interface,
            iid = Guid("11223344-5566-7788-99aa-bbccddeeff03"),
            implementedInterfaces = listOf(left, right, cached).map { WinRTInterfaceImplementationDefinition(it.qualifiedName) })
        val wrapper = WinRTTypeDefinition("Sample", "Reader", WinRTTypeKind.RuntimeClass,
            defaultInterfaceName = reader.qualifiedName,
            implementedInterfaces = listOf(WinRTInterfaceImplementationDefinition(reader.qualifiedName, isDefault = true)))
        val model = WinRTMetadataModel(listOf(
            WinRTNamespace(left.namespace, listOf(left)), WinRTNamespace(right.namespace, listOf(right)),
            WinRTNamespace(cached.namespace, listOf(cached)),
            WinRTNamespace("Sample", listOf(reader, wrapper)),
        ))
        val files = KotlinProjectionGenerator(emitSupportFiles = true).generate(model)
        val jvm = KotlinProjectionGenerator(generationLayout = KotlinProjectionGenerationLayout.ExpectActualJvm)
            .generate(model).single { it.relativePath == "jvmMain/kotlin/sample/IReader.kt" }
        val common = files.associateBy { it.relativePath }
        for (file in listOf(common.getValue("sample/IReader.kt"), common.getValue("sample/Reader.kt"), jvm)) {
            val source = file.contents.replace(Regex("\\s+"), "")
            assertTrue(source, source.contains("nativeObject,LeftIOrigin.Metadata.IID"))
            assertTrue(source, source.contains("nativeObject,RightIOrigin.Metadata.IID"))
            assertTrue(source, source.contains("_iOrigin,LeftIOrigin.Metadata.READLEFT_SLOT"))
            assertTrue(source, source.contains("_iOrigin_2,RightIOrigin.Metadata.READRIGHT_SLOT"))
            assertTrue(source, source.contains("_iOriginCache_2,IOriginCache.Metadata.READZED_SLOT"))
        }
    }

    @Test
    fun static_interfaces_reserve_iid_constants_and_keep_existing_numbered_accessors() {
        fun factory(namespace: String, name: String, index: Int) = WinRTTypeDefinition(
            "Sample.$namespace", name, WinRTTypeKind.Interface, iid = Guid("11223344-5566-7788-99aa-bbccddeeff0$index"),
            methods = listOf(WinRTMethodDefinition("Open$namespace", "Int", methodRowId = index)),
        )
        val owners = listOf(factory("A", "IOrigin", 1), factory("B", "IOrigin", 2),
            factory("C", "IOrigin_IID", 3), factory("D", "IOrigin_2", 4))
        val type = WinRTTypeDefinition("Sample", "StaticReader", WinRTTypeKind.RuntimeClass,
            activation = WinRTActivationShape(staticInterfaceNames = owners.map { it.qualifiedName }),
            methods = owners.flatMap { it.methods }.map { it.copy(isStatic = true) })
        val model = WinRTMetadataModel((owners + type).map { WinRTNamespace(it.namespace, listOf(it)) })
        val source = KotlinProjectionGenerator().generate(model).single { it.relativePath == "sample/StaticReader.kt" }
            .contents.replace(Regex("\\s+"), "")
        owners.zip(listOf("iOrigin", "iOrigin_3", "iOrigin_IID_2", "iOrigin_2")).forEach { (owner, accessor) ->
            val constant = accessor.uppercase()
            assertTrue(source, source.contains("val$constant:String=\"${owner.qualifiedName}\""))
            assertTrue(source, source.contains("val${constant}_IID:Guid=Guid(\"${owner.iid}\")"))
            assertTrue(source, source.contains("StaticInterfaces.$accessor()"))
        }
    }

    @Test
    fun required_interfaces_close_each_edge_once_and_stop_recursive_generic_expansion() {
        val base = WinRTTypeDefinition("Sample", "IBase", WinRTTypeKind.Interface,
            iid = Guid("9df7d137-0cfa-40a2-a326-b3fde3dedf59"),
            genericParameterCount = 1, methods = listOf(WinRTMethodDefinition("Read", "T0")))
        val plan = KotlinProjectionPlanner().plan(
            WinRTMetadataModel(listOf(WinRTNamespace("Sample", listOf(base))))
        ).single()
        val left = base.copy(name = "ILeft", implementedInterfaces = listOf(
            WinRTInterfaceImplementationDefinition("IBase<T0>")))
        // Insert a malformed cycle after planning. Each turn would have a unique closed name.
        val cycle = base.copy(name = "ICycle", implementedInterfaces = listOf(
            WinRTInterfaceImplementationDefinition("ICycle<Array<T0>>")))
        val owner = WinRTTypeDefinition("Sample", "Widget", WinRTTypeKind.RuntimeClass,
            implementedInterfaces = listOf("ILeft<Int32>", "Sample.IBase<Int32>", "IBase<String>", "ICycle<String>")
                .map { WinRTInterfaceImplementationDefinition(it) })
        val closed = plan.copy(
            type = owner,
            typesByQualifiedName = listOf(base, left, cycle).associateBy { it.qualifiedName },
        ).requiredForwardInterfaces()
        assertEquals(listOf("Sample.ILeft<Int32>", "Sample.IBase<Int32>", "Sample.IBase<String>", "Sample.ICycle<String>"),
            closed.map { it.interfaceName })
        assertEquals(listOf("Int32", "String"), closed.filter { it.type == base }
            .map { it.substitute(base.methods.single()).returnTypeName })
    }

    @Test
    fun mapped_vector_does_not_consume_an_append_overload_declared_on_another_interface() {
        fun append(argument: String) = WinRTMethodDefinition("Append", "Unit", methodRowId = 6,
            parameters = listOf(WinRTParameterDefinition("item", argument)))
        val vector = WinRTTypeDefinition("Windows.Foundation.Collections", "IVector", WinRTTypeKind.Interface,
            iid = Guid("f8594eb4-bca0-4d20-b865-5cf7f5d9b373"), genericParameterCount = 1, methods = listOf(append("T0")))
        val widget = WinRTTypeDefinition("Sample", "IWidget", WinRTTypeKind.Interface,
            iid = Guid("c704f8b9-7421-4e3f-85cd-f5ebdb06a007"), methods = listOf(append("Int32")),
            implementedInterfaces = listOf(WinRTInterfaceImplementationDefinition("${vector.qualifiedName}<String>")))
        for (row in listOf(null, 8)) {
            val owner = WinRTTypeDefinition("Sample", "Widget", WinRTTypeKind.RuntimeClass,
                defaultInterfaceName = widget.qualifiedName,
                implementedInterfaces = listOf(WinRTInterfaceImplementationDefinition(widget.qualifiedName, isDefault = true)),
                methods = listOf(append("Int32").copy(methodRowId = row)))
            val model = WinRTMetadataModel(listOf(WinRTNamespace(vector.namespace, listOf(vector)),
                WinRTNamespace(owner.namespace, listOf(widget, owner))))
            val code = KotlinProjectionGenerator().generate(model).single { it.relativePath.endsWith("/Widget.kt") }.contents
            assertTrue(code, "MutableList<String>" in code)
            assertTrue(code, "override fun append(item: Int)" in code)
        }
    }

    @Test
    fun collection_planning_retains_closed_elements_and_the_first_owner_across_a_diamond() {
        val iid = Guid("8140acb4-a90f-4bbb-b853-fbcb585a80f8")
        fun contract(name: String, vararg bases: String) = WinRTTypeDefinition(
            "Sample", name, WinRTTypeKind.Interface, iid = iid,
            implementedInterfaces = bases.map { WinRTInterfaceImplementationDefinition(it) },
        )
        val prefix = "Windows.Foundation.Collections"
        val item = contract("IItem", "$prefix.IIterable<T0>", "Sample.IItem<Array<T0>>")
            .copy(genericParameterCount = 1)
        val types = mutableListOf(item, contract("IBase", "Sample.IItem<String>", "$prefix.IVector<String>"))
        repeat(7) { level ->
            val base = types.last().qualifiedName
            types += contract("IL$level", base)
            types += contract("IR$level", base)
            types += contract("IM$level", "Sample.IL$level", "Sample.IR$level")
        }
        val owner = contract("IOwner", types.last().qualifiedName, "Sample.IItem<Boolean>")
        val model = WinRTMetadataModel(listOf(WinRTNamespace("Sample", types + owner))).normalized()
        var reads = 0
        val index = object : Map<String, WinRTTypeDefinition> by model.typesByQualifiedName {
            override fun get(key: String) = model.typesByQualifiedName[key].also { reads++ }
        }
        val plan = KotlinProjectionPlanner().planNamespace(WinRTNamespace("Sample", listOf(owner)),
            typesByQualifiedName = index, semanticHelpers = model.semanticHelpers()).single()
        val vector = plan.mutableCollectionBindings.single()
        assertEquals(owner.qualifiedName, vector.ownerInterfaceQualifiedName)
        assertEquals("$prefix.IVector", vector.slotInterfaceQualifiedName)
        assertEquals("String", vector.elementBinding?.resolvedTypeName)
        // IVector<String> subsumes IIterable<String>, but not IIterable<Boolean>.
        assertEquals("Boolean", plan.readOnlyCollectionBindings.single().elementBinding?.resolvedTypeName)
        assertTrue("Unexpected metadata reads: $reads", reads < types.size * 12)
    }

    @Test
    fun native_projection_resolves_diamond_bases_once_per_instance() {
        val root = WinRTTypeDefinition("Sample", "IRoot", WinRTTypeKind.Interface,
            iid = Guid("b71a9a8e-72ad-4393-986d-2713f12340ec"))
        val initial = KotlinProjectionPlanner().plan(
            WinRTMetadataModel(listOf(WinRTNamespace("Sample", listOf(root))))
        ).single()
        val types = mutableMapOf<String, WinRTTypeDefinition>()
        fun add(name: String, vararg bases: WinRTTypeDefinition): WinRTTypeDefinition {
            val type = root.copy(name = name, implementedInterfaces = bases.map {
                WinRTInterfaceImplementationDefinition(it.qualifiedName)
            })
            types[type.qualifiedName] = type
            return type
        }
        var parent = root.copy(name = "IBase", methods = listOf(WinRTMethodDefinition("Read", "Int", methodRowId = 1)))
        types[parent.qualifiedName] = parent
        repeat(8) { level ->
            parent = add("IMerge$level", add("ILeft$level", parent), add("IRight$level", parent))
        }
        var reads = 0
        val index = object : Map<String, WinRTTypeDefinition> by types {
            override fun get(key: String): WinRTTypeDefinition? = types[key].also { reads++ }
        }
        val plan = initial.copy(type = parent, typesByQualifiedName = index)
        val renderer = KotlinProjectionRenderer()
        val projection = renderer.renderInterfaceNativeProjection(plan)
        assertEquals(listOf("_iBaseCache", "_iBase"), projection.propertySpecs.map { it.name })
        // The 24 intervening marker interfaces have no slots to call.
        assertTrue("Unexpected metadata reads: $reads", reads <= types.size * 8)
        assertEquals(types.keys, renderer.collectInterfaceProxyTypes(plan).map { it.qualifiedName }.toSet())
    }

    @Test
    fun closed_iterator_reuses_its_element_adapter_in_both_directions_and_wrap() {
        val model = WinRTMetadataModel(namespaces = listOf(
            WinRTNamespace("Sample", types = listOf(WinRTTypeDefinition(
                namespace = "Sample", name = "IProvider", kind = WinRTTypeKind.Interface,
                iid = Guid("11111111-1111-1111-1111-111111111111"),
                methods = listOf(WinRTMethodDefinition(name = "getNames",
                    returnTypeName = "Windows.Foundation.Collections.IIterator<Sample.Element>", methodRowId = 10)),
            ), WinRTTypeDefinition(namespace = "Sample", name = "IElement", kind = WinRTTypeKind.Interface,
                iid = Guid("22222222-2222-2222-2222-222222222222")),
                WinRTTypeDefinition(namespace = "Sample", name = "Element", kind = WinRTTypeKind.RuntimeClass,
                    defaultInterfaceName = "Sample.IElement"))),
            WinRTNamespace("Windows.Foundation.Collections", types = listOf(WinRTTypeDefinition(
                namespace = "Windows.Foundation.Collections", name = "IIterator", kind = WinRTTypeKind.Interface,
                iid = Guid("6A79E863-4300-459A-9966-CBB660963EE1"),
                genericParameters = listOf(WinRTGenericParameterDefinition("T0", 0)),
            ))),
        ))
        val files = KotlinProjectionGenerator(emitSupportFiles = true).generate(model)
        val source = files.filter { it.relativePath.contains("/support/") }
            .joinToString("\n") { it.contents }
        assertEquals(1, Regex("Element.Metadata.wrap\\(").findAll(source).count())
        val helper = files.filter { it.relativePath.contains("WinRTClosedGenericProjectionHelper_") }
            .joinToString("\n") { it.contents }
        assertFalse(helper.contains("WinRTReferenceValueAdapters.runtimeClass"))
        assertTrue(helper.contains("WinRTIteratorProjection.fromReference("))
        assertTrue(helper.contains("WinRTIteratorProjection.referenceAdapter("))
        val references = Regex("metadata_[0-9a-f]{16}").findAll(helper).map { it.value }.toList()
        assertEquals(2, references.size)
        assertEquals(1, references.distinct().size)
    }

    @Test
    fun identical_disposal_bodies_share_across_shards_without_erasing_type_bindings() {
        // CsWinRT Marshalers.cs: element disposal and buffer freeing define the cleanup contract.
        fun render(reverse: Boolean): String {
            val support = KotlinModulePlatformAbiCallSupport(ClassName("sample", "Support"), abiSupportShardCount = 4)
            val entries = listOf("sample.A", "sample.B", "sample.C", "sample.D")
            (if (reverse) entries.reversed() else entries).forEach { type ->
                support.registerCodec(
                    operation = "disposeAbiArray", role = WinRTProjectionCallSiteAbiCodecRole.DISPOSE_ABI,
                    abiTypeName = type, signature = type,
                    parameters = listOf("length", "data").map { KotlinProjectionCallSiteCodecParameter(it, RAW_ADDRESS_CLASS_NAME) },
                    returnType = UNIT,
                    body = CodeBlock.of(if (type == "sample.C") "releaseStrings(length, data)\n" else "releaseReferences(length, data)\n"),
                    arrayDisposalKey = KotlinProjectionArrayDisposalKey(
                        when (type) {
                            "sample.C" -> KotlinArrayCleanupKind.HSTRING
                            "sample.D" -> KotlinArrayCleanupKind.CUSTOM_ADDRESS
                            else -> KotlinArrayCleanupKind.COM_REFERENCE
                        }),
                )
                // Rendering between registrations must not freeze a stale representative.
                if (reverse) support.renderFiles(KotlinProjectionGenerationLayout.SingleSourceSet)
            }
            return support.renderFiles(KotlinProjectionGenerationLayout.SingleSourceSet)
                .sortedBy { it.relativePath }.joinToString("\n") { it.contents }
        }
        val source = render(false)
        assertEquals(source, render(true))
        // Equal text alone must not merge operations with different semantic identities.
        assertEquals(2, Regex("releaseReferences\\(").findAll(source).count())
        assertEquals(1, Regex("releaseStrings\\(").findAll(source).count())
        assertEquals(4, Regex("role = WinRTProjectionAbiCodecRole.DISPOSE_ABI").findAll(source).count())
    }
}
