package io.github.composefluent.winrt.metadata

import com.sun.nio.file.ExtendedOpenOption.NOSHARE_DELETE
import io.github.composefluent.winrt.runtime.Guid
import java.io.ByteArrayOutputStream
import java.nio.file.FileSystemException
import java.nio.file.Files
import java.nio.file.StandardOpenOption.READ
import java.util.concurrent.Callable
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

class WinRTMetadataModelCodecTest {
    @get:Rule val temporary = TemporaryFolder.builder().assureDeletion().build()

    @Test
    fun round_trips_normalized_model_without_dropping_projection_facts() {
        val model = WinRTMetadataModel(
            namespaces = listOf(
                WinRTNamespace(
                    "Sample.Foundation",
                    listOf(
                        WinRTTypeDefinition(
                            namespace = "Sample.Foundation",
                            name = "Widget",
                            kind = WinRTTypeKind.RuntimeClass,
                            iid = Guid("11111111-2222-3333-4444-555555555555"),
                            defaultInterfaceName = "Sample.Foundation.IWidget",
                            implementedInterfaces = listOf(
                                WinRTInterfaceImplementationDefinition("Sample.Foundation.IWidget", isDefault = true),
                            ),
                            genericParameterCount = 1,
                            genericParameters = listOf(WinRTGenericParameterDefinition("T", 0, constraints = listOf("System.Object"))),
                            activation = WinRTActivationShape(
                                isActivatable = true,
                                activatableFactoryInterfaceName = "Sample.Foundation.IWidgetFactory",
                                staticInterfaceNames = listOf("Sample.Foundation.IWidgetStatics"),
                                factories = listOf(
                                    WinRTAttributedFactoryShape("Sample.Foundation.IWidgetFactory", WinRTAttributedFactoryKind.Activatable, true),
                                ),
                            ),
                            availability = WinRTAvailabilityMetadata(
                                contractVersion = WinRTContractVersionMetadata("Windows.Foundation.UniversalApiContract", 0x00020000),
                                previousContractVersions = listOf(WinRTContractVersionMetadata("Windows.Foundation.UniversalApiContract", 0x00010000)),
                            ),
                            customAttributes = listOf(
                                WinRTCustomAttributeDefinition(
                                    "Sample.Foundation.WidgetAttribute",
                                    fixedArguments = listOf(
                                        WinRTCustomAttributeValue.StringValue("widget"),
                                        WinRTCustomAttributeValue.ArrayValue(
                                            listOf(WinRTCustomAttributeValue.IntegralValue(1), WinRTCustomAttributeValue.IntegralValue(2)),
                                        ),
                                    ),
                                ),
                            ),
                            methods = listOf(
                                WinRTMethodDefinition(
                                    name = "Transform",
                                    returnTypeName = "T0",
                                    returnTypeSignature = WinRTTypeRef.genericTypeParameter(0),
                                    genericParameterCount = 1,
                                    genericParameters = listOf(WinRTGenericParameterDefinition("M", 0)),
                                    parameters = listOf(
                                        WinRTParameterDefinition(
                                            name = "value",
                                            typeName = "Array<Sample.Foundation.IWidget>",
                                            typeSignature = WinRTTypeRef.array(WinRTTypeRef.named("Sample.Foundation.IWidget")),
                                            direction = WinRTParameterDirection.In,
                                        ),
                                    ),
                                ),
                            ),
                        ),
                    ),
                ),
            ),
            windowsSdkSelections = listOf(
                WinRTWindowsSdkSelection(
                    "10.0.26100.0",
                    listOf(WinRTWindowsSdkContract("Windows.Foundation.UniversalApiContract", "10.0.26100.0")),
                ),
            ),
        ).normalized()
        val directory = temporary.root.toPath()
        val path = directory.resolve("model.json")

        WinRTMetadataModelCodec.writeAtomic(path, model)

        assertEquals(model, WinRTMetadataModelCodec.read(path))
        assertEquals("kotlin-winrt-normalized-model-v1", Files.readString(path).substringAfter("\"header\":\"").substringBefore('"'))

        val binary = directory.resolve("model.bin")
        WinRTMetadataModelCodec.writeBinaryAtomic(binary, model)
        val roundTrip = WinRTMetadataModelCodec.read(binary)
        assertEquals(model.normalized(), roundTrip)
        val digest = java.security.MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(binary))
        assertEquals(java.util.HexFormat.of().formatHex(digest), WinRTMetadataModelCodec.fingerprint(roundTrip))
        Files.write(binary, Files.readAllBytes(binary).dropLast(1).toByteArray())
        assertThrows(IllegalArgumentException::class.java) { WinRTMetadataModelCodec.read(binary) }

        val compact = directory.resolve("portable.json")
        WinRTMetadataModelCodec.writeCompactAtomic(compact, model)
        val decoded = WinRTMetadataModelCodec.read(compact)
        assertEquals(model, decoded)
        assertEquals(WinRTMetadataModelCodec.fingerprint(model), WinRTMetadataModelCodec.fingerprint(decoded))
        org.junit.Assert.assertTrue(Files.size(compact) < Files.size(path))
    }

    @Test
    fun member_and_factory_metadata_round_trips_with_order_multiplicity_and_binary_sharing() {
        val contract = WinRTCustomAttributeDefinition(
            "Windows.Foundation.Metadata.ContractVersionAttribute",
            listOf(WinRTCustomAttributeValue.StringValue("Windows.Foundation.UniversalApiContract"),
                WinRTCustomAttributeValue.IntegralValue(0xe0000)),
        )
        val tag = WinRTCustomAttributeDefinition("Sample.TagAttribute",
            namedArguments = listOf(WinRTCustomAttributeNamedArgument("Label", WinRTCustomAttributeValue.StringValue("tag".repeat(4096)))))
        val attributes = listOf(tag, contract, tag)
        val factory = WinRTAttributedFactoryShape("Sample.IFactory", WinRTAttributedFactoryKind.Static,
            contractVersion = WinRTContractVersionMetadata("Windows.Foundation.UniversalApiContract", 0xe0000,
                platformVersion = "10.0.22000.0"))
        val owner = WinRTTypeDefinition("Sample", "Owner",
            activation = WinRTActivationShape(factories = listOf(factory, factory.copy(contractVersion = null, version = 7))),
            fields = listOf(WinRTFieldDefinition("Value", "Int", customAttributes = attributes)),
            enumMembers = listOf(WinRTEnumMemberDefinition("Choice", ULong.MAX_VALUE, attributes)),
            implementedInterfaces = listOf(WinRTInterfaceImplementationDefinition("Sample.I", customAttributes = attributes)),
            events = listOf(WinRTEventDefinition("Changed", "Handler", customAttributes = attributes)),
            properties = listOf(WinRTPropertyDefinition("Value", "Int", customAttributes = attributes)),
            methods = listOf(WinRTMethodDefinition("Map", "Array<Sample.I<Int>>", customAttributes = attributes,
                parameters = listOf(WinRTParameterDefinition("value", "Array<Sample.I<Int>>", customAttributes = attributes)),
                returnParameterAttributes = listOf(contract))),
        )
        val iface = WinRTTypeDefinition("Sample", "IFactory", WinRTTypeKind.Interface, customAttributes = attributes)
        val model = WinRTMetadataModel(listOf(WinRTNamespace("Sample", listOf(owner, iface)))).normalized()
        assertEquals(2, model.typesByQualifiedName.getValue("Sample.Owner").activation.factories.size)
        val codec = WinRTMetadataModelCodec
        val file = temporary.newFile().toPath()
        codec.writeAtomic(file, model)
        assertEquals(model, codec.read(file))
        codec.writeCompactAtomic(file, model)
        assertEquals(model, codec.read(file))
        codec.writeBinaryAtomic(file, model)
        val decoded = codec.read(file)
        assertEquals(model, decoded)
        assertEquals(attributes, factory.interfaceDefinition(decoded)!!.customAttributes)
        val bytes = Files.readAllBytes(file)
        val repeated = ByteArrayOutputStream().also { writeBinaryModel(it, decoded) }.toByteArray()
        assertTrue(bytes.contentEquals(repeated))
        val fromStream = readBinaryModel(bytes.inputStream())
        assertEquals(model, fromStream)
        val method = fromStream.typesByQualifiedName.getValue("Sample.Owner").methods.single()
        org.junit.Assert.assertSame(method.customAttributes.first(), method.parameters.single().customAttributes.last())
        val changed = owner.copy(events = listOf(owner.events.single().copy(customAttributes = emptyList())))
        val withoutEventAttributes = WinRTMetadataModel(listOf(WinRTNamespace("Sample", listOf(changed, iface))))
        assertNotEquals(codec.fingerprint(model), codec.fingerprint(withoutEventAttributes))
        Files.writeString(file, "Kotlin-winrt-normalized-model-bin-v1")
        assertThrows(IllegalArgumentException::class.java) { codec.read(file) }
    }

    @Test
    fun empty_member_lists_and_repeated_attributes_have_bounded_binary_cost() {
        val marker = WinRTCustomAttributeDefinition("Windows.Foundation.Metadata.ExperimentalAttribute")
        fun encode(attributes: List<WinRTCustomAttributeDefinition>): ByteArray {
            val parameters = List(512) { WinRTParameterDefinition("p$it", "Int", customAttributes = attributes) }
            val method = WinRTMethodDefinition("Test", "Unit", parameters)
            val owner = WinRTTypeDefinition("Sample", "Owner", methods = listOf(method))
            val model = WinRTMetadataModel(listOf(WinRTNamespace("Sample", listOf(owner)))).normalized()
            val bytes = ByteArrayOutputStream().also { writeBinaryModel(it, model) }.toByteArray()
            assertEquals(model, readBinaryModel(bytes.inputStream()))
            return bytes
        }
        val empty = encode(emptyList())
        val marked = encode(listOf(marker))
        // Repeated simple signatures are shared. The attribute count still fits in one byte,
        // and the marker needs just one reference byte per additional parameter.
        assertTrue("Empty lists: ${empty.size}", empty.size < 512 * 22)
        assertTrue("Additional bytes: ${marked.size - empty.size}", marked.size - empty.size <= 512 + 64)
    }

    @Test
    fun rejects_corrupt_or_schema_incompatible_model_cache() {
        val directory = temporary.root.toPath()
        val path = directory.resolve("model.json")
        Files.writeString(path, "{\"header\":\"kotlin-winrt-normalized-model-v0\",\"schema\":0}")

        assertThrows(IllegalArgumentException::class.java) { WinRTMetadataModelCodec.read(path) }
    }

    @Test
    fun reads_existing_tree_encoded_cache_and_keeps_its_wire_format() {
        // Kotlin persistent equivalent of cswinrt/main.cpp's metadata input cache.
        val json = Json { classDiscriminator = "kind"; encodeDefaults = true }
        val model = WinRTMetadataModel(namespaces = emptyList()).normalized()
        val oldDocument = buildJsonObject {
            put("header", "kotlin-winrt-normalized-model-v1")
            put("schema", 1)
            put("model", json.encodeToJsonElement(WinRTMetadataModel.serializer(), model))
        }
        val path = temporary.root.toPath().resolve("model.json")
        Files.writeString(path, json.encodeToString(JsonObject.serializer(), oldDocument))
        assertEquals(model, WinRTMetadataModelCodec.read(path))
        WinRTMetadataModelCodec.writeAtomic(path, model)
        assertEquals(oldDocument, json.parseToJsonElement(Files.readString(path)))
        Files.writeString(path, "{\"header\":\"kotlin-winrt-normalized-model-v1\",\"schema\":1}")
        assertThrows(IllegalArgumentException::class.java) { WinRTMetadataModelCodec.read(path) }
        Files.writeString(path, "{broken")
        assertThrows(IllegalArgumentException::class.java) { WinRTMetadataModelCodec.read(path) }
    }

    @Test
    fun normalized_snapshot_is_reused_but_copies_and_decoded_models_are_normalized() {
        // cswinrt/main.cpp's cache owns the merged input for all resolver queries.
        val raw = WinRTMetadataModel(listOf(WinRTNamespace(" Sample ", listOf(
            WinRTTypeDefinition(" Sample ", " Widget ", WinRTTypeKind.RuntimeClass),
        ))))
        val normalized = raw.normalized()
        org.junit.Assert.assertSame(normalized, normalized.normalized())
        val edited = normalized.copy(namespaces = listOf(WinRTNamespace(" Other ", emptyList())))
        assertEquals("Other", edited.normalized().namespaces.single().name)
        org.junit.Assert.assertNotSame(edited, edited.normalized())
        val path = Files.createTempDirectory("winrt-model-normalized-").resolve("model.json")
        WinRTMetadataModelCodec.writeAtomic(path, normalized)
        org.junit.Assert.assertFalse(Files.readString(path).contains("normalizedSnapshot"))
        val decoded = WinRTMetadataModelCodec.read(path)
        assertEquals(normalized, decoded)
        org.junit.Assert.assertSame(decoded, decoded.normalized())
    }

    @Test
    fun normalized_lookup_is_read_only_preserves_shadowing_and_stays_out_of_the_codec() {
        val nested = WinRTTypeDefinition("App", "Group.Nested", WinRTTypeKind.RuntimeClass)
        val sibling = WinRTTypeDefinition("App", "Other", WinRTTypeKind.RuntimeClass)
        val direct = WinRTTypeDefinition("App.Group", "Nested", WinRTTypeKind.Interface)
        val model = WinRTMetadataModel(listOf(
            WinRTNamespace("App", listOf(nested, sibling)), WinRTNamespace("App.Group", listOf(direct)),
        )).normalized()
        val before = WinRTMetadataModelCodec.fingerprint(model)
        val index = model.typesByQualifiedName
        org.junit.Assert.assertSame(index, buildTypesByQualifiedName(model))
        assertEquals(listOf("App.Group.Nested", "App.Other"), index.keys.toList())
        assertEquals(direct, index[direct.qualifiedName])
        val mutable = index as MutableMap<String, WinRTTypeDefinition>
        assertThrows(UnsupportedOperationException::class.java) { mutable.clear() }
        assertThrows(UnsupportedOperationException::class.java) { mutable.entries.first().setValue(nested) }
        assertEquals(before, WinRTMetadataModelCodec.fingerprint(model))
        val path = temporary.newFile().toPath()
        WinRTMetadataModelCodec.writeAtomic(path, model)
        val document = Json.parseToJsonElement(Files.readString(path)) as JsonObject
        assertEquals(setOf("namespaces", "windowsSdkSelections"), (document.getValue("model") as JsonObject).keys)
        val raw = model.copy(namespaces = model.namespaces.reversed())
        org.junit.Assert.assertNotSame(raw.typesByQualifiedName, raw.typesByQualifiedName)
        assertEquals(nested, raw.typesByQualifiedName[nested.qualifiedName])
    }

    @Test
    fun changing_sdk_selection_reuses_only_normalized_namespaces_and_validates_contracts() {
        val model = WinRTMetadataModel(listOf(WinRTNamespace(" Sample ", emptyList()))).normalized()
        val contract = WinRTWindowsSdkContract(" Sample.Contract ", " 2.0.0.0 ")
        val sdk = WinRTWindowsSdkSelection(" 10.0.2.0 ", listOf(contract, contract))
        val selections = listOf(sdk, WinRTWindowsSdkSelection("10.0.1.0", emptyList()), sdk)
        val selected = model.withWindowsSdkSelections(selections)
        assertEquals(model.copy(windowsSdkSelections = selections).normalized(), selected)
        org.junit.Assert.assertSame(model.namespaces, selected.namespaces)
        org.junit.Assert.assertSame(selected, selected.normalized())
        assertEquals(model, selected.withWindowsSdkSelections(emptyList()))
        val changed = selected.copy(namespaces = listOf(WinRTNamespace(" Other ", emptyList())))
        assertEquals(changed.normalized(), changed.withWindowsSdkSelections(selected.windowsSdkSelections))
        assertThrows(IllegalArgumentException::class.java) {
            model.withWindowsSdkSelections(listOf(sdk.copy(contracts = listOf(contract.copy(name = "")))))
        }
    }

    @Test
    fun cache_key_changes_when_same_path_metadata_content_changes() {
        val directory = temporary.root.toPath()
        val input = directory.resolve("sample.winmd")
        Files.writeString(input, "first")
        val first = WinRTMetadataModelCodec.cacheKey(listOf(input))
        Files.writeString(input, "second")

        assertNotEquals(first, WinRTMetadataModelCodec.cacheKey(listOf(input)))
    }

    @Test
    fun relocated_inputs_share_a_model_but_keep_each_callers_sdk_selection() {
        val directory = temporary.root.toPath()
        val input = directory.resolve("sample.winmd")
        WinRTPortableExecutableMetadataWriter.writeEmptyWinmd("Sample", input)
        val relocated = Files.copy(input, temporary.newFolder("relocated").toPath().resolve("renamed.winmd"))
        val cache = directory.resolve("cache")
        val inputs = listOf(input, relocated)
        val start = CyclicBarrier(inputs.size)
        val workers = Executors.newFixedThreadPool(inputs.size)
        try {
            val reads = inputs.mapIndexed { index, path ->
                val sdk = listOf(WinRTWindowsSdkSelection("10.0.$index.0", emptyList()))
                val source = WinRTMetadataCache(listOf(path), windowsSdkSelections = sdk)
                workers.submit(Callable {
                    start.await(10, TimeUnit.SECONDS)
                    assertEquals(sdk, source.load(cache).windowsSdkSelections)
                    source
                })
            }
            for (read in reads) {
                val source = read.get(30, TimeUnit.SECONDS)
                assertEquals(source.windowsSdkSelections, source.load(cache).windowsSdkSelections)
            }
            val entry = Files.list(cache).use { it.toList().single() }
            assertEquals(emptyList<WinRTWindowsSdkSelection>(), WinRTMetadataModelCodec.read(entry).windowsSdkSelections)
        } finally {
            workers.shutdownNow()
        }
    }

    @Test
    fun a_reader_preventing_replacement_can_only_reuse_identical_cache_contents() {
        assumeTrue(System.getProperty("os.name").startsWith("Windows"))
        val directory = temporary.root.toPath()
        val entry = directory.resolve("model.json")
        val model = WinRTMetadataModel(namespaces = emptyList())
        val other = model.copy(windowsSdkSelections = listOf(WinRTWindowsSdkSelection("10.0.1.0", emptyList())))
        WinRTMetadataModelCodec.writeAtomic(entry, model)

        Files.newByteChannel(entry, READ, NOSHARE_DELETE).use {
            WinRTMetadataModelCodec.writeAtomic(entry, model)
            assertThrows(FileSystemException::class.java) { WinRTMetadataModelCodec.writeAtomic(entry, other) }
            assertEquals(model, WinRTMetadataModelCodec.read(entry))
        }
        assertEquals(listOf(entry), Files.list(directory).use { it.toList() })
        WinRTMetadataModelCodec.writeAtomic(entry, other)
        assertEquals(other, WinRTMetadataModelCodec.read(entry))
    }

    @Test
    fun model_key_preserves_input_precedence_and_file_boundaries() {
        val directory = temporary.root.toPath()
        val first = Files.writeString(directory.resolve("first.winmd"), "ab")
        val second = Files.writeString(directory.resolve("second.winmd"), "c")
        val key = WinRTMetadataModelCodec.cacheKey(listOf(first, second))
        assertNotEquals(key, WinRTMetadataModelCodec.cacheKey(listOf(second, first)))
        Files.writeString(first, "a")
        Files.writeString(second, "bc")
        assertNotEquals(key, WinRTMetadataModelCodec.cacheKey(listOf(first, second)))
    }
}
