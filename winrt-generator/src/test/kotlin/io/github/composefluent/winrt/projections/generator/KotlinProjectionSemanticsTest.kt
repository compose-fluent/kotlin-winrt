package io.github.composefluent.winrt.projections.generator

import io.github.composefluent.winrt.metadata.*
import io.github.composefluent.winrt.runtime.Guid
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class KotlinProjectionSemanticsTest {
    private val namespace = "Sample.Foundation"
    private val metadata = "Windows.Foundation.Metadata"
    private val contract = "Windows.Foundation.UniversalApiContract"
    private fun number(value: Long) = WinRTCustomAttributeValue.IntegralValue(value)
    private fun text(value: String) = WinRTCustomAttributeValue.StringValue(value)
    private fun attribute(name: String, vararg args: WinRTCustomAttributeValue) =
        WinRTCustomAttributeDefinition("$metadata.${name}Attribute", args.toList())

    @Test fun semanticNotesWithoutXml() {
        val variant = attribute("Variant")
        val method = WinRTMethodDefinition("SetCount", "Unit", listOf(count.copy(customAttributes = listOf(variant))))
        val iface = sampleWidgetInterface().copy(methods = listOf(method), customAttributes = listOf(attribute("HasVariant")),
            properties = listOf(WinRTPropertyDefinition("Level", "Int", getterMethodName = "get_Level",
                setterMethodName = "put_Level", customAttributes = listOf(variant, WinRTCustomAttributeDefinition(
                    "Microsoft.UI.Xaml.CustomAttributes.MUXPropertyDefaultValueAttribute", listOf(text("1.0f")))))))
        val widget = sampleWidget().copy(methods = listOf(method), properties = iface.properties,
            availability = WinRTAvailabilityMetadata(marshalingBehavior = 1L))
        val files = KotlinProjectionGenerator().generate(modelIn(namespace, iface, widget))
        val api = files.single { it.relativePath.endsWith("/IWidget.kt") }.contents
        assertEquals(api, 3, Regex("@WinRTVariant").findAll(api).count())
        api.assertContainsAll("Default value: `1.0`.", "PropertyValue-boxable", "`count`")
        files.single { it.relativePath.endsWith("/Widget.kt") }.contents.assertContainsAll(
            "@WinRTMarshalingBehavior(\"None\")", "MarshalingBehavior.None")
    }

    private fun version(major: Long) = attribute("ContractVersion", text(contract), number(major shl 16))
    @Test fun migrated_and_gated_declarations_preserve_winmd_semantics() {
        val previous = attribute("PreviousContractVersion", text("Windows.Foundation.FoundationContract"), number(65536))
        val range = attribute("Range", number(-1), number(4))
        val method = WinRTMethodDefinition("SetCount", "Unit", listOf(count.copy(customAttributes = listOf(range))),
            customAttributes = listOf(version(15), previous, attribute("Feature", text("Preview"), number(1))))
        val iface = sampleWidgetInterface().copy(methods = listOf(method),
            properties = listOf(WinRTPropertyDefinition("Level", "Int", getterMethodName = "get_Level",
                setterMethodName = "put_Level", customAttributes = listOf(range))))
        val widget = sampleWidget().copy(methods = listOf(method), properties = iface.properties,
            customAttributes = listOf(version(15), previous, attribute("Threading", number(1)),
                attribute("Feature", number(0)), attribute("DualApiPartition", number(7)), attribute("GCPressure", number(2))))
        val files = KotlinProjectionGenerator().generate(modelIn(namespace, iface, widget))
        val source = files.single { it.relativePath.endsWith("/Widget.kt") }.contents
        source.assertContainsAll("@WinRTThreading(\"STA\")", "@WinRTFeature(\"\", \"AlwaysDisabled\")",
            "@WinRTDualApiPartition(7L)", "@WinRTGCPressure(\"High\")", "Windows10.0.10240.0")
        val api = files.single { it.relativePath.endsWith("/IWidget.kt") }.contents
        api.assertContainsAll("@WinRTFeature(\"Preview\", \"DisabledByDefault\")", "Windows10.0.10240.0")
        assertEquals(api, 2, Regex("@WinRTRange").findAll(api).count())
        (source + api).assertExcludesAll("Windows10.0.22621.0")
    }

    @Test fun static_constants_are_inlined_and_do_not_enter_the_struct_layout() {
        fun field(name: String, type: String, bits: ULong) =
            WinRTFieldDefinition(name, type, isStatic = true, hasConstant = true, constantValueBits = bits)
        val fields = listOf(field("Min", "Long", Long.MIN_VALUE.toULong()), field("Mask", "UInt", UInt.MAX_VALUE.toULong()),
            field("Scale", "Float", 1.5f.toBits().toULong()), field("Label", "String", 0UL).copy(constantStringValue = "a\"b"),
            field("NotConstant", "Int", 4UL).copy(hasConstant = false))
        val record = WinRTTypeDefinition(namespace, "Record", WinRTTypeKind.Struct,
            fields = fields + WinRTFieldDefinition("Id", "Int"))
        for (reference in listOf(true, false)) {
            val sources = KotlinProjectionGenerator(referenceProjection = reference).generate(modelIn(namespace, record,
                sampleWidgetInterface(), sampleWidget().copy(fields = fields)))
            for (name in listOf("Record", "Widget")) {
                val source = sources.single { it.relativePath.endsWith("/$name.kt") }.contents
                source.assertContainsAll("const val Min: Long = kotlin.Long.MIN_VALUE", "const val Mask: UInt = 4294967295u",
                    "const val Scale: Float = 1.5f", "const val Label: String = \"a\\\"b\"")
                source.assertExcludesAll("NotConstant")
            }
        }
    }

    private val removed = attribute("Deprecated", text("Removed"), number(1))
    private val deprecated = attribute("Deprecated", text("Use New instead."), number(0))
    private val experimental = attribute("Experimental")
    private val count = WinRTParameterDefinition("count", "Int", hasDefaultValue = true,
        defaultValueBits = 42UL, defaultValueElementType = 8)

    @Test
    fun removed_slots_stay_in_the_original_vtable_and_removed_types_only_survive_signature_references() {
        val old = listOf(removed)
        val methods = listOf(
            WinRTMethodDefinition("Before", "Unit", methodRowId = 1, customAttributes = old),
            WinRTMethodDefinition("After", "Int", methodRowId = 6, customAttributes = listOf(deprecated)),
        )
        val properties = listOf(WinRTPropertyDefinition("Gone", "Int",
            getterMethodName = "get_Gone", setterMethodName = "put_Gone",
            getterMethodRowId = 2, setterMethodRowId = 3, customAttributes = old))
        val events = listOf(WinRTEventDefinition("Obsolete", "$namespace.Missing",
            addMethodName = "add_Obsolete", removeMethodName = "remove_Obsolete",
            addMethodRowId = 4, removeMethodRowId = 5, customAttributes = old))
        val iface = sampleWidgetInterface().copy(methods = methods, properties = properties, events = events)
        val widget = sampleWidget().copy(methods = methods, properties = properties, events = events)
        val required = WinRTTypeDefinition(namespace, "Required", WinRTTypeKind.Struct,
            fields = listOf(WinRTFieldDefinition("Code", "Int")), customAttributes = old)
        val model = modelIn(namespace, iface, widget, required, required.copy(name = "Unused"),
            WinRTTypeDefinition(namespace, "Container", WinRTTypeKind.Struct,
                fields = listOf(WinRTFieldDefinition("Nested", required.qualifiedName, customAttributes = listOf(deprecated)))))
        val plans = KotlinProjectionPlanner().plan(model).associateBy { it.type.name }
        val remaining = plans.getValue("IWidget").abiSlotBindings.single()
        assertEquals("AFTER_SLOT", remaining.constantName)
        assertEquals(11, remaining.slot)
        assertEquals(11, plans.getValue("Widget").instanceMemberBindings.single().slot)
        val files = KotlinProjectionGenerator().generate(model)
        val source = files.joinToString("\n") { it.contents }
        source.assertExcludesAll("fun before(", "val gone:", "var gone:", "addObsolete", "class Unused")
        source.assertContainsAll("class Required", "AFTER_SLOT: Int = 11", "@Deprecated(message = \"Use New instead.\")")
        files.single { it.relativePath.endsWith("Container.kt") }.contents.assertContainsAll("@Deprecated(", "val nested:")
    }

    @Test
    fun callback_tables_preserve_removed_entries_including_trailing_slots() {
        val callback = sampleInterface("ICallback", "11111111-2222-3333-4444-555555555551").copy(
            methods = listOf(
                WinRTMethodDefinition("Old", "Int", methodRowId = 1, customAttributes = listOf(removed)),
                WinRTMethodDefinition("Read", "Int", methodRowId = 2),
                WinRTMethodDefinition("Last", "Unit", methodRowId = 3, customAttributes = listOf(removed)),
            ))
        val host = sampleWidgetInterface().copy(methods = listOf(
            WinRTMethodDefinition("Use", "Unit", listOf(WinRTParameterDefinition("callback", callback.qualifiedName)), methodRowId = 1)))
        val files = KotlinProjectionGenerator(emitSupportFiles = true).generate(modelIn(namespace, callback, host))
        val ccw = files.single { it.relativePath.endsWith("WinRTProjectedInterfaceCcwFactories.kt") }.contents
        assertEquals(ccw, 2, Regex("E_NOTIMPL.value").findAll(ccw).count())
        val entry = ccw.indexOf("abiEntryPoint =")
        assertTrue(ccw, ccw.indexOf("E_NOTIMPL.value") < entry && entry < ccw.lastIndexOf("E_NOTIMPL.value"))
        ccw.assertExcludesAll(".old(", ".last(")
    }

    @Test
    fun constructors_combine_factory_method_and_activation_metadata_and_keep_the_factory_slot() {
        val create = WinRTMethodDefinition("Create", "$namespace.Widget", listOf(count), methodRowId = 2,
            customAttributes = listOf(deprecated, version(3), attribute("Overload", text("CreateWithCount"))))
        val factory = sampleInterface("IWidgetFactory", "11111111-2222-3333-4444-555555555556").copy(
            methods = listOf(create.copy(name = "DeleteMe", methodRowId = 1, customAttributes = listOf(removed)), create),
            customAttributes = listOf(version(2), experimental),
        )
        val activation = WinRTActivationShape(isActivatable = true, activatableFactoryInterfaceName = factory.qualifiedName,
            factories = listOf(WinRTAttributedFactoryShape(factory.qualifiedName, WinRTAttributedFactoryKind.Activatable,
                contractVersion = WinRTContractVersionMetadata(contract, 4L shl 16))))
        val widget = sampleWidget(activation = activation)
        fun generate(owner: WinRTTypeDefinition, runtime: WinRTTypeDefinition) =
            KotlinProjectionGenerator().generate(modelIn(namespace, sampleWidgetInterface(), owner, runtime))
        val files = generate(factory, widget)
        files.single { it.relativePath.endsWith("/IWidgetFactory.kt") }.contents.assertContainsAll("CREATE_SLOT: Int = 7")
        val source = files.single { it.relativePath.endsWith("/Widget.kt") }.contents
        source.assertContainsAll("@WinRTExperimental", "@Deprecated(", "@WinRTOverload(\"CreateWithCount\")",
            "constructor(count: Int = 42)", "version = 131_072L", "version = 196_608L", "version = 262_144L")
        source.assertExcludesAll("deleteMe", "DeleteMe")
        val gone = generate(factory.copy(customAttributes = listOf(removed)), widget)
        assertTrue(gone.none { it.relativePath.endsWith("/IWidgetFactory.kt") })
        gone.joinToString { it.contents }.assertExcludesAll("constructor(count:", "IWidgetFactory")
        val independent = generate(factory.copy(customAttributes = listOf(removed)),
            widget.copy(customAttributes = listOf(attribute("Activatable", number(123)))))
        independent.single { it.relativePath.endsWith("/Widget.kt") }.contents
            .assertContainsAll("@WinRTVersion(123L)", "constructor()")
        val composed = create.copy(parameters = listOf(count, WinRTParameterDefinition("outer", "Object"),
            WinRTParameterDefinition("inner", "Object", direction = WinRTParameterDirection.Out)))
        val composable = WinRTActivationShape(composableFactoryInterfaceName = factory.qualifiedName,
            factories = listOf(composableFactory(factory.qualifiedName).copy(contractVersion = WinRTContractVersionMetadata(contract, 5L shl 16))))
        val composedSource = generate(factory.copy(methods = listOf(composed, composed.copy(name = "Gone", methodRowId = 1,
            customAttributes = listOf(removed)))), sampleWidget(activation = composable))
            .single { it.relativePath.endsWith("/Widget.kt") }.contents
        composedSource.assertContainsAll("constructor(count: Int = 42)", "@Deprecated(", "version = 327_680L")
        composedSource.assertExcludesAll("Factory_gone")
    }

    @Test
    fun member_platforms_are_compared_numerically_and_overrides_do_not_redeclare_defaults() {
        val call = WinRTMethodDefinition("Read", "Int", listOf(count), methodRowId = 1,
            customAttributes = listOf(version(2), experimental, attribute("DefaultOverload"), attribute("Overload", text("ReadCount"))))
        val newer = WinRTPropertyDefinition("New", "Int", getterMethodName = "get_New", getterMethodRowId = 2,
            customAttributes = listOf(version(4), deprecated))
        val iface = sampleWidgetInterface().copy(customAttributes = listOf(version(3)), methods = listOf(call), properties = listOf(newer))
        val widget = sampleWidget().copy(methods = listOf(call), properties = listOf(newer), customAttributes = listOf(version(3)))
        val files = KotlinProjectionGenerator().generate(modelIn(namespace, iface, widget))
        for (file in files) {
            val source = file.contents
            source.assertContainsAll("@WinRTOverload(\"ReadCount\")", "@WinRTDefaultOverload", "@WinRTExperimental",
                "@WinRTContractVersion(", "@Deprecated(", "Windows10.0.14393.0", "Windows10.0.15063.0")
            assertEquals(source, 2, Regex("@WinRTSupportedOSPlatform").findAll(source).count())
            source.assertExcludesAll("override fun read(count: Int =")
        }
        files.single { it.relativePath.endsWith("/IWidget.kt") }.contents.assertContainsAll("fun read(count: Int = 42)")
        files.single { it.relativePath.endsWith("/Widget.kt") }.contents.assertContainsAll("override fun read(count: Int)")
    }

    @Test
    fun events_and_static_members_expose_their_own_metadata() {
        val legacy = attribute("Version", number(12))
        val changed = eventWithAccessors("Changed", "Windows.Foundation.EventHandler<Int>", 1, 2)
            .copy(customAttributes = listOf(legacy, experimental, deprecated))
        val iface = sampleWidgetInterface().copy(events = listOf(changed))
        val statics = sampleInterface("IStatics", "11111111-2222-3333-4444-555555555560").copy(
            methods = listOf(WinRTMethodDefinition("OpenItem", "Int", listOf(count), methodRowId = 1,
                customAttributes = listOf(version(3), legacy, attribute("Overload", text("OpenCount"))))),
            properties = listOf(WinRTPropertyDefinition("Current", "Int", getterMethodName = "get_Current",
                getterMethodRowId = 2, customAttributes = listOf(attribute("Deprecated", text(" "), number(0))))),
            events = listOf(eventWithAccessors("Updated", changed.delegateTypeName, 3, 4)
                .copy(customAttributes = listOf(legacy, experimental))),
        )
        val widget = sampleWidget(activation = WinRTActivationShape(staticInterfaceNames = listOf(statics.qualifiedName)))
            .copy(events = listOf(changed))
        val model = modelOf(namespaceOf(namespace, iface, statics, widget),
            namespaceOf("Windows.Foundation", foundationEventHandler("C50898F6-C536-5F47-8583-8B2C2438A13B")))
        val files = KotlinProjectionGenerator().generate(model)
        val source = files.single { it.relativePath.endsWith("/Widget.kt") }.contents
        source.assertContainsAll("@WinRTVersion(12L)", "@WinRTExperimental", "val changed:", "val updated:",
            "@Deprecated(message = \"Deprecated in WinRT metadata.\")", "val current:", "@WinRTOverload(\"OpenCount\")",
            "fun openItem(count: Int = 42)", "@WinRTContractVersion(")
        assertEquals(source, 6, Regex("@WinRTVersion").findAll(source).count())
        val hidden = widget.copy(
            methods = statics.methods.map { it.copy(isStatic = true, customAttributes = listOf(removed)) },
            properties = statics.properties.map { it.copy(isStatic = true, customAttributes = listOf(removed)) },
            events = statics.events.map { it.copy(isStatic = true, customAttributes = listOf(removed)) },
        )
        val hiddenFiles = KotlinProjectionGenerator().generate(modelOf(namespaceOf(namespace, iface, statics, hidden),
            namespaceOf("Windows.Foundation", foundationEventHandler("C50898F6-C536-5F47-8583-8B2C2438A13B"))))
        hiddenFiles.single { it.relativePath.endsWith("/Widget.kt") }.contents
            .assertExcludesAll("fun openItem(", "val current:", "fun addUpdated(", "fun removeUpdated(")
    }

    @Test
    fun closed_proxies_substitute_semantic_arguments_by_index() {
        val pair = sampleInterface("IPair", "11111111-2222-3333-4444-555555555559").copy(
            genericParameters = listOf(WinRTGenericParameterDefinition("TKey", 0), WinRTGenericParameterDefinition("TValue", 1)),
            methods = listOf(WinRTMethodDefinition("Lookup", "T1", listOf(WinRTParameterDefinition("key", "T0")), methodRowId = 1)))
        val provider = sampleWidgetInterface().copy(methods = listOf(
            WinRTMethodDefinition("GetPair", "$namespace.IPair<String,Int>", methodRowId = 2)))
        val files = KotlinProjectionGenerator(emitSupportFiles = true).generate(modelIn(namespace, pair, provider))
        val closed = files.filter { "WinRTClosedGenericProjectionHelper_" in it.relativePath }.joinToString { it.contents }
        closed.assertContainsAll("IPair<String, Int>", "override fun lookup(key: String): Int")
        closed.assertExcludesAll("TKey", "TValue")
    }

    @Test
    fun metadata_declarations_compile_on_both_runtime_targets() {
        val usage = attribute("AttributeUsage", WinRTCustomAttributeValue.EnumValue("$metadata.AttributeTargets", 0x10))
        val mode = WinRTTypeDefinition(namespace, "Mode", WinRTTypeKind.Enum, enumUnderlyingType = WinRTIntegralType.Int32,
            enumMembers = listOf(
                WinRTEnumMemberDefinition("Old", 1UL, listOf(deprecated, attribute("Version", number(9)))),
                WinRTEnumMemberDefinition("Gone", 2UL, listOf(removed)),
                WinRTEnumMemberDefinition("New", 3UL, listOf(experimental, version(3))),
            ))
        val part = WinRTTypeDefinition(namespace, "TemplatePartAttribute", WinRTTypeKind.RuntimeClass, isAttributeType = true,
            customAttributes = listOf(usage, attribute("AllowMultiple")),
            methods = listOf(WinRTMethodDefinition(".ctor", "Unit", listOf(
                WinRTParameterDefinition("name", "String"), WinRTParameterDefinition("type", "System.Type"),
                WinRTParameterDefinition("mode", mode.qualifiedName), WinRTParameterDefinition("labels", "Array<String>"),
            ), isRuntimeSpecialName = true)))
        fun apply(name: String) = WinRTCustomAttributeDefinition(part.qualifiedName, listOf(text(name),
            WinRTCustomAttributeValue.TypeValue(mode.qualifiedName), WinRTCustomAttributeValue.EnumValue(mode.qualifiedName, 3),
            WinRTCustomAttributeValue.ArrayValue(listOf(text(name)))))
        val method = WinRTMethodDefinition("Transform", "M0", listOf(
            WinRTParameterDefinition("key", "T0"), WinRTParameterDefinition("item", "T1"),
            WinRTParameterDefinition("other", "M0"), count.copy(customAttributes = listOf(attribute("Range", number(0), number(50)))),
            count.copy(name = "wrong", defaultValueElementType = 2)),
            genericParameters = listOf(WinRTGenericParameterDefinition("TKey", 0)), genericParameterCount = 1)
        val keyed = sampleWidgetInterface().copy(
            customAttributes = listOf(apply("Left"), apply("Right"), version(2), version(3)),
            genericParameterCount = 2, genericParameters = listOf(WinRTGenericParameterDefinition("TKey", 0),
                WinRTGenericParameterDefinition("TValue", 1)), methods = listOf(method))
        val callback = WinRTTypeDefinition(namespace, "Handler", WinRTTypeKind.Delegate,
            iid = Guid("11111111-2222-3333-4444-555555555557"), genericParameterCount = 2,
            genericParameters = listOf(WinRTGenericParameterDefinition("TSender", 0), WinRTGenericParameterDefinition("TResult", 1)),
            methods = listOf(WinRTMethodDefinition("Invoke", "T1", listOf(WinRTParameterDefinition("sender", "T0")), isSpecialName = true)))
        val shadow = sampleInterface("IShadow", "11111111-2222-3333-4444-555555555558").copy(
            genericParameters = listOf(WinRTGenericParameterDefinition("class", 0), WinRTGenericParameterDefinition("IShadow", 1)),
            methods = listOf(WinRTMethodDefinition("Select", "T1", listOf(WinRTParameterDefinition("input", "T0")))))
        val parser = WinRTTypeDefinition(metadata, "CreateFromStringAttribute", WinRTTypeKind.RuntimeClass,
            isAttributeType = true, methods = listOf(WinRTMethodDefinition(".ctor", "Unit", isRuntimeSpecialName = true)),
            fields = listOf(WinRTFieldDefinition("MethodName", "String")))
        val record = WinRTTypeDefinition(namespace, "Token", WinRTTypeKind.Struct,
            fields = listOf(
                WinRTFieldDefinition("Code", "Int", customAttributes = listOf(deprecated)),
                WinRTFieldDefinition("Mask", "UInt", isStatic = true, hasConstant = true, constantValueBits = 4294967295UL),
                WinRTFieldDefinition("Max", "ULong", isStatic = true, hasConstant = true, constantValueBits = ULong.MAX_VALUE),
                WinRTFieldDefinition("Title", "String", isStatic = true, hasConstant = true, constantStringValue = "WinRT"),
            ),
            customAttributes = listOf(WinRTCustomAttributeDefinition(parser.qualifiedName,
                namedArguments = listOf(WinRTCustomAttributeNamedArgument("MethodName", text("Parse"))))))
        val model = modelOf(namespaceOf(namespace, part, mode, keyed, callback, shadow, record), namespaceOf(metadata, parser))
        val files = KotlinProjectionGenerator().generate(model)
        fun source(name: String) = files.single { it.relativePath.endsWith("/$name.kt") }.contents
        source("TemplatePartAttribute").assertContainsAll("@Repeatable", "@Target(AnnotationTarget.CLASS)",
            "val mode: Int", "val type: KClass<*>", "val labels: Array<String>")
        source("Mode").assertContainsAll("@WinRTVersion(9L)", "@Deprecated(", "@WinRTExperimental", "val New:")
        source("Mode").assertExcludesAll("Gone")
        source("Token").assertContainsAll("@CreateFromStringAttribute(MethodName = \"Parse\")")
        source("Token").assertExcludesAll("WinUIXamlCreateFromString")
        val api = source("IWidget")
        assertEquals(api, 2, Regex("@TemplatePartAttribute").findAll(api).count())
        assertEquals(api, 2, Regex("@WinRTContractVersion").findAll(api).count())
        api.assertContainsAll("IWidget<TKey, TValue>", "fun <TKey2> transform", "key: TKey", "item: TValue",
            "other: TKey2", "count: Int = 42", "wrong: Int")
        api.substringBefore("companion object").assertExcludesAll("wrong: Int =", "T0", "T1", "M0")
        source("IShadow").assertContainsAll("IShadow<`class`, IShadow2>", "input: `class`", "): IShadow2")
        source("Handler").assertContainsAll("Handler<TSender, TResult>", "sender: TSender", "): TResult")
        val reference = KotlinProjectionGenerator(referenceProjection = true).generate(model)
        reference.single { it.relativePath.endsWith("/IWidget.kt") }.contents.assertContainsAll(
            "IWidget<TKey, TValue>", "fun <TKey2> transform", "count: Int = 42", "@TemplatePartAttribute")
        val output = System.getProperty("winrt.callsite.integration.output") ?: return
        for (file in files) File(output, file.relativePath).apply {
            parentFile.mkdirs()
            writeText(file.contents)
        }
    }
}
