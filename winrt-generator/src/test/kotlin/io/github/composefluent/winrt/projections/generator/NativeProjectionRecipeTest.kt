package io.github.composefluent.winrt.projections.generator

import io.github.composefluent.winrt.metadata.*
import io.github.composefluent.winrt.compiler.NativeProjectionEvidence
import io.github.composefluent.winrt.compiler.NativeProjectionIdentityLayout
import io.github.composefluent.winrt.compiler.ProjectionUsage
import io.github.composefluent.winrt.runtime.Guid
import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Files

class NativeProjectionRecipeTest {
    @Test fun sliced_enum_registration_only_shares_its_array_with_demanded_helpers() {
        val state = WinRTTypeDefinition("App", "State", WinRTTypeKind.Enum,
            enumUnderlyingType = WinRTIntegralType.Int32,
            enumMembers = listOf(WinRTEnumMemberDefinition("Off", 0u), WinRTEnumMemberDefinition("On", 1u)))
        val model = WinRTMetadataModel(listOf(WinRTNamespace("App", listOf(state))))
        fun source(vararg members: String) = KotlinProjectionGenerator(
            nativeStaticMemberDemand = members.map { "App.State\t$it" }.toSet(),
        ).generate(model).single { it.relativePath == "app/State.kt" }.contents
        val unused = source()
        assertTrue(unused, "enumEntries = arrayOf(Off, On)" in unused)
        assertFalse("val enumEntries:" in unused || "fun valueOfOrNull(" in unused || "val entries:" in unused)
        val entries = source("entries")
        assertTrue("val entries:" in entries && "fun valueOfOrNull(" !in entries)
        val lookup = source("valueOfOrNull")
        assertTrue("fun valueOfOrNull(" in lookup && "val entries:" !in lookup)
        val both = source("*")
        assertTrue("val entries:" in both && "fun valueOfOrNull(" in both)
        assertEquals(1, Regex("arrayOf\\(").findAll(both).count())
    }

    @Test fun diagnostic_files_follow_only_retained_members_and_never_change_implementation_output() {
        val owner = WinRTTypeDefinition("App", "IReader", WinRTTypeKind.Interface,
            iid = Guid("11111111-2222-3333-4444-555555555574"), methods = listOf(
                WinRTMethodDefinition("Read", "App.State", methodRowId = 1),
                WinRTMethodDefinition("Unused", "App.Hidden", methodRowId = 2),
            ))
        val state = WinRTTypeDefinition("App", "State", WinRTTypeKind.Enum, enumUnderlyingType = WinRTIntegralType.Int32)
        val model = WinRTMetadataModel(listOf(WinRTNamespace("App", listOf(owner, state, state.copy(name = "Hidden"))))).normalized()
        val recipe = NativeProjectionRecipe.Recipe(model, WinRTMetadataProjectionContext(emptyList()),
            emptySet(), emptySet(), emptySet(), "sdk", 1)
        val usage = ProjectionUsage(setOf("App.IReader"), emptySet(), setOf("App.IReader\tread"), emptySet(), emptySet())
        val proof = NativeProjectionEvidence(calls = setOf("App.IReader#read()->app.State"))
        val plan = ProjectionImplementationPlan(listOf(recipe), listOf(usage), proof)
        val root = Files.createTempDirectory("native-explain")
        try {
            val sources = root.resolve("src")
            val report = root.resolve("report")
            plan.generate(recipe, sources)
            plan.writeRetentionReport(report)
            val names = Files.readAllLines(report.resolve("types.tsv")).drop(1).map { it.substringBefore('\t') }
            assertEquals(listOf("App.IReader", "App.State"), names)
            assertEquals(plan.retentionReasons().keys, names.toSet())
            assertEquals(listOf("App.IReader\tApp.State\tmethod\tRead()->App.State"),
                Files.readAllLines(report.resolve("edges.tsv")).drop(1))
            val slots = report.resolve("slots.tsv")
            assertEquals(listOf("App.IReader\t6\tREAD_SLOT\t1\tRead()->App.State\ttrue",
                "App.IReader\t7\tUNUSED_SLOT\t2\tUnused()->App.Hidden\tfalse"), Files.readAllLines(slots).drop(1))
            assertEquals("App.IReader\t2", Files.readAllLines(report.resolve("roots.tsv")).last())
            assertEquals("call\tApp.IReader#read()->app.State", Files.readAllLines(report.resolve("evidence.tsv")).last())
            assertEquals(0, plan.generate(recipe, sources).writtenFiles)
            val minimal = ProjectionImplementationPlan(listOf(recipe), listOf(usage.copy(instanceMembers = emptySet())),
                NativeProjectionEvidence(classLiterals = usage.types))
            minimal.writeRetentionReport(report)
            assertTrue("\tomit\t" in Files.readString(report.resolve("types.tsv")))
            assertEquals(1, Files.readAllLines(report.resolve("edges.tsv")).size)
            assertTrue(Files.readAllLines(slots).drop(1).all { it.endsWith("\tfalse") })
            assertFalse("App.State" in Files.readString(report.resolve("types.tsv")))
            assertFalse("call\t" in Files.readString(report.resolve("evidence.tsv")))
        } finally { root.toFile().deleteRecursively() }
    }

    @Test fun only_proven_identity_links_drop_dynamic_factory_references() {
        val contract = WinRTTypeDefinition("App", "IReader", WinRTTypeKind.Interface,
            iid = Guid("11111111-2222-3333-4444-555555555571"))
        val model = WinRTMetadataModel(listOf(WinRTNamespace("App", listOf(contract)))).normalized()
        val recipe = NativeProjectionRecipe.Recipe(model, WinRTMetadataProjectionContext(emptyList()),
            emptySet(), emptySet(), emptySet(), "app", 1)
        val usage = ProjectionUsage(setOf("App.IReader"), emptySet(), emptySet(), emptySet(), emptySet())
        val evidence = NativeProjectionEvidence(classLiterals = usage.types)
        val root = Files.createTempDirectory("winrt-native-identity")
        try {
            fun render(facts: NativeProjectionEvidence?, uses: ProjectionUsage = usage): String {
                val plan = ProjectionImplementationPlan(listOf(recipe), listOf(uses), facts)
                plan.generate(recipe, root)
                return root.resolve("app").toFile().walkTopDown().filter { it.extension == "kt" }.joinToString { it.readText() }
            }
            val layout = root.resolve("kotlin-winrt-support").resolve(NativeProjectionIdentityLayout.FILE_NAME)
            val full = render(null)
            assertTrue(Files.readAllLines(layout).last().startsWith("Interface\t${contract.iid}\t"))
            val slim = render(evidence)
            assertTrue(Files.readAllLines(layout).last().startsWith("None\t${contract.iid}\t"))
            assertTrue("registerInterfaceProjectionFactory" in full)
            assertFalse("registerInterfaceProjectionFactory" in slim)
            assertTrue("TYPE_HANDLE" in slim && "fun wrap(" in slim)
            assertEquals(full, render(evidence.copy(openBoundaries = setOf("external-call"))))
            assertTrue("registerInterfaceProjectionFactory" in render(evidence, usage.copy(exposedTypes = usage.types)))
        } finally { root.toFile().deleteRecursively() }
    }

    @Test fun reference_and_recipe_share_the_same_effective_declaration_context() {
        val root = Files.createTempDirectory("native-recipe-shared-plan")
        try {
            val context = WinRTMetadataProjectionContext(emptyList(), publicEnums = true,
                xamlFramework = io.github.composefluent.winrt.runtime.XamlFramework.UWP)
            val state = WinRTTypeDefinition("App", "State", WinRTTypeKind.Enum, enumUnderlyingType = WinRTIntegralType.Int32)
            val model = WinRTMetadataModel(listOf(WinRTNamespace("App", listOf(state))))
            KotlinProjectionGenerator(referenceProjection = true, projectionContext = context, emitSupportFiles = true,
                supportOwnerIdentity = "app").generateReferenceTo(model, root)
            assertFalse(Files.exists(root.resolve("kotlin-winrt-support").resolve(NativeProjectionIdentityLayout.FILE_NAME)))
            val recipe = NativeProjectionRecipe.read(root.resolve("kotlin-winrt-native-recipe"))
            assertEquals(context, recipe.context)
            assertEquals(model.normalized(), recipe.model)
            assertEquals(setOf("App.State"), recipe.ownedTypes)
            val sdk = listOf(WinRTWindowsSdkSelection("10.0.26100.0", emptyList()))
            val producer = recipe.copy(model = recipe.model.withWindowsSdkSelections(sdk))
            val graph = NativeProjectionRecipe.combinedModel(listOf(producer), producer.ownedTypes)
            assertSame(producer.model.namespaces, graph.namespaces)
            assertTrue(graph.windowsSdkSelections.isEmpty())
            assertEquals(sdk, producer.model.windowsSdkSelections)
            val usage = io.github.composefluent.winrt.compiler.ProjectionUsage(setOf("App.State"),
                emptySet(), emptySet(), emptySet(), emptySet())
            val plan = ProjectionImplementationPlan(listOf(recipe), listOf(usage))
            assertEquals(recipe.ownedTypes, plan.selectedTypes(recipe))
            assertTrue(Files.isRegularFile(root.resolve("kotlin-winrt-support/type-shape-descriptors.tsv")))
            plan.generate(recipe, root.resolve("implementation"))
            val support = root.resolve("implementation/kotlin-winrt-support")
            assertTrue(Files.isRegularFile(support.resolve("projection-registrar.tsv")))
            assertFalse(Files.exists(support.resolve("type-shape-descriptors.tsv")))
            assertFalse(Files.exists(support.resolve("source-additions.tsv")))
            assertTrue(root.resolve("implementation").toFile().walkTopDown().any { it.name == "State.kt" })
        } finally { root.toFile().deleteRecursively() }
    }

    @Test fun bundled_native_implementation_preserves_slot_constants_and_endpoint_order() {
        val contract = WinRTTypeDefinition("App", "IReader", WinRTTypeKind.Interface,
            iid = Guid("11111111-2222-3333-4444-555555555571"), methods = listOf(
                WinRTMethodDefinition("Skip", "Int32", methodRowId = 1),
                WinRTMethodDefinition("Read", "Int32", methodRowId = 2),
            ))
        val state = WinRTTypeDefinition("App", "State", WinRTTypeKind.Enum, enumUnderlyingType = WinRTIntegralType.Int32)
        val model = WinRTMetadataModel(listOf(WinRTNamespace("App", listOf(state, contract)))).normalized()
        val recipe = NativeProjectionRecipe.Recipe(model, WinRTMetadataProjectionContext(emptyList(), publicEnums = true),
            emptySet(), emptySet(), emptySet(), "app", 1)
        val usage = io.github.composefluent.winrt.compiler.ProjectionUsage(setOf("App.State", "App.IReader"),
            emptySet(), setOf("App.IReader\tread"), emptySet(), emptySet())
        val plan = ProjectionImplementationPlan(listOf(recipe), listOf(usage))
        val root = Files.createTempDirectory("winrt-native-pack")
        try {
            assertEquals(setOf("type", "instance:read"), plan.retentionReasons()["App.IReader"])
            assertEquals(plan.selectedTypes(recipe), plan.retentionReasons().keys)
            plan.generate(recipe, root)
            val body = root.resolve("app").toFile().listFiles()!!.single { it.extension == "kt" }.readText()
            assertTrue(body, "class State" in body)
            assertTrue(body, "fun read(" in body)
            assertTrue(body, "READ_SLOT: Int = 7" in body)
            assertFalse(body, "fun skip(" in body)
            assertEquals(0, plan.generate(recipe, root).writtenFiles)
        } finally { root.toFile().deleteRecursively() }
    }

    @Test fun implementation_walk_ignores_only_proven_unused_members_and_keeps_the_original_slots() {
        fun state(name: String) = WinRTTypeDefinition("Shared", name, WinRTTypeKind.Enum,
            enumUnderlyingType = WinRTIntegralType.Int32)
        val owner = WinRTTypeDefinition("App", "IApi", WinRTTypeKind.Interface,
            iid = Guid("11111111-2222-3333-4444-555555555575"),
            methods = listOf(
                WinRTMethodDefinition("Unused", "Shared.Unused", methodRowId = 1),
                WinRTMethodDefinition("get_Hidden", "Shared.Hidden", isSpecialName = true, methodRowId = 2),
                WinRTMethodDefinition("Read", "Shared.State", methodRowId = 3),
            ),
            properties = listOf(WinRTPropertyDefinition("Hidden", "Shared.Hidden",
                getterMethodName = "get_Hidden", getterMethodRowId = 2)),
        )
        val contracts = WinRTMetadataModel(listOf(
            WinRTNamespace("App", listOf(owner)),
            WinRTNamespace("Shared", listOf(state("State"), state("Unused"), state("Hidden"))),
        )).normalized()
        fun selected(
            members: Set<String> = setOf("App.IApi\tread"),
            roots: Set<String> = setOf("App.IApi"),
            exposed: Set<String> = emptySet(),
            abiOnly: Set<String> = emptySet(),
            construction: Set<String>? = emptySet(),
        ): WinRTMetadataModel {
            val demand = NativeInstanceMemberDemand.create(contracts, members, exposed, construction)
            return NativeProjectionRecipe.implementationClosure(contracts, roots, demand, abiOnly)
        }
        fun WinRTMetadataModel.names() = namespaces.flatMap { it.types }.map { it.qualifiedName }.toSet()
        val implementation = selected()
        assertEquals(setOf("App.IApi", "Shared.State"), implementation.names())
        assertSame(contracts.namespaces.first().types.single(), implementation.namespaces.first().types.single())
        assertEquals(listOf(1, 2, 3), implementation.namespaces.first().types.single().methods.map { it.methodRowId })
        assertEquals(setOf("App.IApi", "Shared.Hidden"), selected(setOf("App.IApi\thidden")).names())
        assertTrue(selected(roots = emptySet()).namespaces.isEmpty())
        assertEquals(contracts.names(), selected(setOf("App.IApi\t*")).names())
        assertEquals(contracts.names(), selected(exposed = setOf("App.IApi")).names())
        assertEquals(contracts.names(), selected(abiOnly = setOf("App.IApi")).names())
        assertEquals(contracts.names(), selected(construction = null).names())
        assertEquals(setOf("App.IApi", "Shared.State", "Shared.Hidden"),
            selected(roots = setOf("App.IApi", "Shared.Hidden")).names())
    }

    @Test fun abi_only_static_interface_retains_calls_without_a_kotlin_declaration() {
        val statics = WinRTTypeDefinition("App", "IStatics", WinRTTypeKind.Interface, isExclusiveTo = true,
            iid = Guid("11111111-2222-3333-4444-555555555569"),
            methods = listOf(WinRTMethodDefinition("Read", "Int32", methodRowId = 1)))
        val tools = WinRTTypeDefinition("App", "Tools", WinRTTypeKind.RuntimeClass, isStaticType = true,
            activation = WinRTActivationShape(staticInterfaceNames = listOf(statics.qualifiedName)))
        val model = WinRTMetadataModel(listOf(WinRTNamespace("App", listOf(statics, tools))))
        val files = KotlinProjectionGenerator(nativeAbiOnlyInterfaces = model.staticFactoryInterfacesWithoutProjectedUses(setOf(tools.qualifiedName)))
            .generate(model).associate { it.relativePath to it.contents }
        assertFalse("app/IStatics.kt" in files)
        val source = files.getValue("app/Tools.kt")
        assertTrue(source, source.contains("fun read("))
        assertTrue(source, source.contains(statics.iid.toString()))
        assertFalse(source, source.contains("IStatics.Metadata"))
    }

    @Test fun discarded_signatures_are_validated_but_do_not_emit_closed_generic_helpers() {
        val generic = WinRTTypeDefinition("App", "IBox", WinRTTypeKind.Interface,
            iid = Guid("11111111-2222-3333-4444-555555555570"), genericParameterCount = 1,
            methods = listOf(WinRTMethodDefinition("Get", "T0", methodRowId = 1)))
        val state = WinRTTypeDefinition("App", "State", WinRTTypeKind.Enum,
            enumUnderlyingType = WinRTIntegralType.Int32)
        val unused = state.copy(name = "Discarded")
        val reader = WinRTTypeDefinition("App", "IReader", WinRTTypeKind.Interface,
            iid = Guid("11111111-2222-3333-4444-555555555571"),
            methods = listOf(
                WinRTMethodDefinition("Skip", "App.IBox<App.Discarded>", methodRowId = 2),
                WinRTMethodDefinition("Read", "App.IBox<App.State>", methodRowId = 3),
            ))
        val model = WinRTMetadataModel(listOf(WinRTNamespace("App", listOf(generic, state, unused, reader)))).normalized()
        val demand = NativeInstanceMemberDemand.create(model, setOf("App.IReader\tread"), emptySet(), emptySet())
        val closure = NativeProjectionRecipe.implementationClosure(model, setOf("App.IReader"), demand, emptySet())
        val types = closure.namespaces.flatMap { it.types }.mapTo(sortedSetOf()) { it.qualifiedName }
        assertEquals(setOf("App.IReader", "App.IBox", "App.State"), types)
        val output = Files.createTempDirectory("native-implementation")
        try {
            KotlinProjectionGenerator(emitSupportFiles = true, nativeInstanceMemberDemand = demand)
                .generateTo(model, output, types)
            val emitted = output.toFile().walkTopDown().filter { it.extension == "kt" }.toList()
            val api = emitted.single { it.name == "IReader.kt" }.readText()
            assertTrue(api, api.contains("fun read("))
            assertFalse(api, api.contains("fun skip("))
            assertTrue(emitted.any { it.readText().contains("IBox<State>") })
            assertEquals(emptyList<String>(), emitted.filter { it.readText().contains("Discarded") }.map { it.name })
        } finally {
            output.toFile().deleteRecursively()
        }
    }

    @Test fun static_member_demand_preserves_contract_slots_and_overload_families() {
        // CsWinRT Discover excludes SDK projections as roots and separately discovers
        // exposed interface shapes. Static-wrapper slicing is the Native adaptation:
        // DLL public roots survive optimization, but ABI shapes must remain complete.
        val statics = WinRTTypeDefinition("App", "IToolsStatics", WinRTTypeKind.Interface,
            iid = Guid("11111111-2222-3333-4444-555555555563"), methods = listOf(
                WinRTMethodDefinition("Unused", "Int32", methodRowId = 10),
                WinRTMethodDefinition("Read", "Int32", methodRowId = 11),
                WinRTMethodDefinition("Read", "Int32", methodRowId = 12,
                    parameters = listOf(WinRTParameterDefinition("value", "Int32"))),
            ), properties = listOf(
                WinRTPropertyDefinition("Setting", "Int32", getterMethodName = "get_Setting",
                    setterMethodName = "put_Setting", getterMethodRowId = 13, setterMethodRowId = 14),
                WinRTPropertyDefinition("UnusedSetting", "Int32", getterMethodName = "get_UnusedSetting", getterMethodRowId = 15),
            ), events = listOf(WinRTEventDefinition("Changed", "App.Handler",
                addMethodName = "add_Changed", removeMethodName = "remove_Changed",
                addMethodRowId = 16, removeMethodRowId = 17)))
        val tools = WinRTTypeDefinition("App", "Tools", WinRTTypeKind.RuntimeClass,
            isStaticType = true, activation = WinRTActivationShape(staticInterfaceNames = listOf(statics.qualifiedName)))
        val handler = WinRTTypeDefinition("App", "Handler", WinRTTypeKind.Delegate,
            iid = Guid("11111111-2222-3333-4444-555555555564"),
            methods = listOf(WinRTMethodDefinition("Invoke", "Unit", methodRowId = 18)))
        val model = WinRTMetadataModel(listOf(WinRTNamespace("App", listOf(statics, tools, handler))))
        fun generate(demand: Set<String>?) = KotlinProjectionGenerator(nativeStaticMemberDemand = demand)
            .generate(model).associate { it.relativePath to it.contents }
        val full = generate(null)
        val selected = generate(setOf("App.Tools\tread", "App.Tools\tsetting"))
        val source = selected.getValue("app/Tools.kt")
        assertFalse(source, source.contains("fun unused("))
        assertEquals(source, 2, Regex("fun read\\(").findAll(source).count())
        assertTrue(source, source.contains("var setting:"))
        assertTrue(source, source.contains("set(`value`)"))
        assertFalse(source, source.contains("val unusedSetting:"))
        assertEquals("Interface ABI layout and all callbacks remain intact",
            full.getValue("app/IToolsStatics.kt"), selected.getValue("app/IToolsStatics.kt"))
        assertEquals(full, generate(setOf("App.Tools\t*")))
        assertFalse(generate(emptySet()).getValue("app/Tools.kt").contains("fun read("))
        assertFalse(source, source.contains("fun addChanged("))
        val eventSource = generate(setOf("App.Tools\tremoveChanged")).getValue("app/Tools.kt")
        assertTrue(eventSource, eventSource.contains("fun addChanged("))
        assertTrue(eventSource, eventSource.contains("fun removeChanged("))
        assertTrue(eventSource, eventSource.contains("val changed:"))
        // Static helper discovery follows the same complete event family as the
        // emitted wrappers, including a use through removeChanged alone.
        val planner = KotlinProjectionPlanner()
        val plans = planner.plan(model)
        fun helpers(demand: Set<String>?) = planner.eventSourceDescriptors(model, model.semanticHelpers(), plans,
            nativeInstanceMemberDemand = NativeInstanceMemberDemand.create(model, emptySet(), emptySet(), emptySet(),
                demand, setOf(statics.qualifiedName)), nativeStaticMemberDemand = demand)
        assertTrue(helpers(emptySet()).isEmpty())
        assertTrue(helpers(setOf("App.Tools\tremoveChanged")).isNotEmpty())
        assertEquals(helpers(null), helpers(setOf("App.Tools\t*")))
    }

    @Test fun demand_closes_over_signatures_without_moving_dependency_ownership() {
        // CsWinRT 3 InteropGenerator.Discover harvests business uses while the
        // projection modules supply shape information. ImplGenerator preserves owners.
        val shared = WinRTTypeDefinition("Shared", "State", WinRTTypeKind.Enum, enumUnderlyingType = WinRTIntegralType.Int32)
        val used = WinRTTypeDefinition("App", "IUsed", WinRTTypeKind.Interface,
            iid = Guid("11111111-2222-3333-4444-555555555561"),
            methods = listOf(WinRTMethodDefinition("Read", "Shared.State", methodRowId = 1)))
        val unused = WinRTTypeDefinition("App", "IUnused", WinRTTypeKind.Interface,
            iid = Guid("11111111-2222-3333-4444-555555555562"))
        val dateTime = WinRTTypeDefinition("Windows.Foundation", "DateTime", WinRTTypeKind.Struct,
            fields = listOf(WinRTFieldDefinition("UniversalTime", "Int64")))
        val sharedModel = WinRTMetadataModel(listOf(WinRTNamespace("Shared", listOf(shared)),
            WinRTNamespace("Windows.Foundation", listOf(dateTime))),
            windowsSdkSelections = listOf(WinRTWindowsSdkSelection("10.0.26100.0", listOf(
                WinRTWindowsSdkContract("Windows.Foundation.UniversalApiContract", "19.0.0.0")))))
        val appModel = WinRTMetadataModel(sharedModel.namespaces + WinRTNamespace("App", listOf(used, unused)))
        val root = Files.createTempDirectory("native-recipe-test")
        try {
            NativeProjectionRecipe.write(root.resolve("shared"), sharedModel,
                WinRTMetadataProjectionContext(emptyList(), include = setOf("Shared"), exclude = setOf("Other")),
                emptySet(), emptySet(), emptySet(), "shared.dll")
            NativeProjectionRecipe.write(root.resolve("app"), appModel,
                WinRTMetadataProjectionContext(emptyList()), setOf("Shared.State"), emptySet(), emptySet(), "app.dll")
            val recipes = listOf("shared", "app").map { NativeProjectionRecipe.read(root.resolve(it)) }
            assertEquals(19, recipes.first().model.universalApiContractMajorVersion)
            assertEquals(setOf("Shared"), recipes.first().context.include)
            assertEquals(setOf("Other"), recipes.first().context.exclude)
            assertFalse("Runtime mappings are not SDK implementation owners",
                "Windows.Foundation.DateTime" in recipes.first().ownedTypes)
            // The declaration inventory is an optional producer-side acceleration.
            // Old recipes retain the exact same ownership; suppression still belongs
            // to each owner, rather than a consumer rebuilding SDK ABI plans.
            val recipeFile = root.resolve("shared/recipe.json")
            val saved = Files.readString(recipeFile)
            val json = kotlinx.serialization.json.Json.parseToJsonElement(saved) as kotlinx.serialization.json.JsonObject
            Files.writeString(recipeFile, kotlinx.serialization.json.JsonObject(json - "declarationTypes").toString())
            assertEquals(recipes.first().ownedTypes, NativeProjectionRecipe.read(root.resolve("shared")).ownedTypes)
            Files.writeString(recipeFile, saved)
            assertTrue(NativeProjectionRecipe.closure(recipes, emptySet()).namespaces.isEmpty())
            val closure = NativeProjectionRecipe.closure(recipes, setOf("App.IUsed"))
            assertEquals(setOf("App.IUsed", "Shared.State"), closure.namespaces.flatMap { it.types }.map { it.qualifiedName }.toSet())
            recipes[1].generate(closure, root.resolve("out"))
            val names = root.resolve("out").toFile().walkTopDown().filter { it.extension == "kt" }.map { it.name }.toSet()
            assertTrue(names.toString(), "IUsed.kt" in names)
            assertFalse(names.toString(), "IUnused.kt" in names)
            assertFalse("A dependency-owned type must not be regenerated in its consumer", "State.kt" in names)
        } finally { root.toFile().deleteRecursively() }
    }
}
