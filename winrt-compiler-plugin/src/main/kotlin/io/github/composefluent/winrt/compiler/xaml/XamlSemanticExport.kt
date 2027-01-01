package io.github.composefluent.winrt.compiler.xaml

import io.github.composefluent.winrt.compiler.WinRTCompilationInputs
import io.github.composefluent.winrt.compiler.CompilationSourceContributions
import io.github.composefluent.winrt.compiler.combine
import io.github.composefluent.winrt.compiler.callsites.lowering.reportWinRTError
import io.github.composefluent.winrt.compiler.authoring.resolveIndexedWinRTTypeByProjectedName
import io.github.composefluent.winrt.metadata.*
import io.github.composefluent.winrt.runtime.XamlFramework
import kotlinx.serialization.json.*
import org.jetbrains.kotlin.backend.common.extensions.IrGenerationExtension
import org.jetbrains.kotlin.backend.common.extensions.IrPluginContext
import org.jetbrains.kotlin.cli.common.messages.CompilerMessageLocation
import org.jetbrains.kotlin.compiler.plugin.CliOption
import org.jetbrains.kotlin.compiler.plugin.ExperimentalCompilerApi
import org.jetbrains.kotlin.config.CompilerConfiguration
import org.jetbrains.kotlin.config.CompilerConfigurationKey
import org.jetbrains.kotlin.ir.declarations.*
import org.jetbrains.kotlin.ir.expressions.IrConst
import org.jetbrains.kotlin.ir.symbols.UnsafeDuringIrConstructionAPI
import org.jetbrains.kotlin.ir.types.classFqName
import org.jetbrains.kotlin.ir.util.fqNameWhenAvailable
import org.jetbrains.kotlin.ir.util.parentClassOrNull
import java.io.File
import java.nio.file.Files
import java.nio.file.Path

/** Private handlers remain private in application schema, never in the public component ABI. */
@OptIn(ExperimentalCompilerApi::class)
internal object XamlSemanticOptions {
    private val keys = listOf("xamlDeclarations", "xamlSemanticOutput", "xamlReferences", "xamlReferencesFile", "xamlApplicationHeader", "xamlImplementation", "xamlCompile", "xamlFramework")
        .associateWith { CompilerConfigurationKey<String>(it) }
    val options = keys.keys.map { CliOption(it, "<path>", "Kotlin XAML semantic compilation $it", false) }

    fun process(name: String, value: String, configuration: CompilerConfiguration): Boolean {
        val key = keys[name] ?: return false
        configuration.put(key, value)
        return true
    }

    fun framework(configuration: CompilerConfiguration): XamlFramework =
        configuration.get(keys.getValue("xamlFramework"))?.let(::parseXamlFramework) ?: XamlFramework.WinUI

    fun declarations(configuration: CompilerConfiguration): WinUIXamlDeclarationIndex? {
        fun value(name: String) = configuration.get(keys.getValue(name))
        if (keys.keys.filterNot { it == "xamlFramework" }.all { value(it) == null }) return null
        val declarationPath = Path.of(requireNotNull(value("xamlDeclarations")))
        val declarations = WinUIXamlDeclarations.parse(Files.readString(declarationPath))
        value("xamlFramework")?.let { require(parseXamlFramework(it) == declarations.framework) {
            "XAML framework option does not match the declaration index"
        } }
        return declarations
    }

    fun export(configuration: CompilerConfiguration, declarations: WinUIXamlDeclarationIndex,
               inputs: WinRTCompilationInputs): XamlSemanticExport? {
        fun value(name: String) = configuration.get(keys.getValue(name))
        val finalPath = value("xamlImplementation")
        if (finalPath != null) {
            require(value("xamlSemanticOutput") == null) { "XAML final and semantic modes are mutually exclusive" }
            val (document, actual) = WinUIXamlDeclarations.readCompilerResult(Path.of(finalPath))
            val plan = document.getValue("KotlinImplementation").jsonObject
            val expected = WinUIXamlDeclarations.canonicalText(declarations)
            require(plan.getValue("SchemaVersion").jsonPrimitive.int in 1..WinUIXamlDeclarations.SCHEMA_VERSION &&
                plan.getValue("DeclarationFingerprint").jsonPrimitive.content == WinUIXamlDeclarations.canonicalFingerprint(expected) &&
                WinUIXamlDeclarations.canonicalText(actual) == expected) {
                "XAML final plan does not match declaration input"
            }
            return null
        }
        val output = Path.of(requireNotNull(value("xamlSemanticOutput")))
        // Invalidate before frontend analysis too: syntax/type errors never reach IR export.
        Files.deleteIfExists(output)
        WinRTMetadataFiles.deleteGenerated(output.resolveSibling("KotlinXaml.winmd"))
        require(value("xamlReferences") == null || value("xamlReferencesFile") == null) {
            "Specify either xamlReferences or xamlReferencesFile"
        }
        val references = value("xamlReferencesFile")?.let { Files.readAllLines(Path.of(it)).filter(String::isNotBlank) }
            ?: requireNotNull(value("xamlReferences")).split(File.pathSeparator)
        val semanticOnly = value("xamlCompile")?.toBooleanStrict()?.not() ?: true
        return XamlSemanticExport(declarations, output, references.map(Path::of), inputs,
            value("xamlApplicationHeader")?.let(Path::of), semanticOnly)
    }
}

/** A file may declare multiple application models and at most one page. Keep inferred signatures
 * and handler symbols together, so replacing a source cannot leave any of its old members. */
internal data class XamlSourceType(
    val descriptor: WinUIXamlApplicationTypeDescriptor,
    val members: WinUIXamlApplicationTypeMembers,
    val page: JsonObject? = null,
) {
    fun encode(): JsonObject = buildJsonObject {
        put("descriptor", Json.encodeToJsonElement(WinUIXamlApplicationTypeDescriptor.serializer(), descriptor))
        put("members", Json.encodeToJsonElement(WinUIXamlApplicationTypeMembers.serializer(), members))
        if (page != null) put("page", page)
    }

    companion object {
        fun merge(state: CompilationSourceContributions?, current: Map<String, List<XamlSourceType>>): List<XamlSourceType> {
            val values = state.combine("xaml", current, { types ->
                JsonArray(types.map { it.encode() }).toString()
            }) { text ->
                Json.parseToJsonElement(text).jsonArray.map { element ->
                    val row = element.jsonObject
                    XamlSourceType(
                        Json.decodeFromJsonElement(WinUIXamlApplicationTypeDescriptor.serializer(), row.getValue("descriptor")),
                        Json.decodeFromJsonElement(WinUIXamlApplicationTypeMembers.serializer(), row.getValue("members")),
                        row["page"]?.jsonObject,
                    )
                }
            }
            return values.flatten().sortedWith(compareBy({ it.page == null }, { it.descriptor.runtimeClassName }))
        }
    }
}

@OptIn(UnsafeDuringIrConstructionAPI::class)
internal class XamlSemanticExport(
    private val index: WinUIXamlDeclarationIndex,
    private val output: Path,
    private val references: List<Path>,
    private val inputs: WinRTCompilationInputs,
    private val applicationHeader: Path?,
    val semanticOnly: Boolean,
) : IrGenerationExtension {
    private val state = if (semanticOnly) null else inputs.sourceState
    val incremental: Boolean get() = state != null

    override fun generate(moduleFragment: IrModuleFragment, pluginContext: IrPluginContext) {
        // Isolated and combined semantic export share the same hash-independent schema.
        val declarations = index.copy(pages = index.pages.map { it.copy(sourceHash = "") })
        val types = requireNotNull(inputs.types) { "XAML semantic export requires the WinRT metadata index" }
        val classes = moduleFragment.files.flatMap { file ->
            file.declarations.filterIsInstance<IrClass>().map { it to file }
        }.withIndex().groupBy { it.value.first.fqNameWhenAvailable?.asString() }
        fun localClass(name: String) = classes[name]?.singleOrNull()?.value
        // The CLR symbol sidecar cannot express Kotlin nullability. Validate against
        // the projected delegate here, before XamlCompiler accepts that sidecar.
        var invalidHandler = false
        for (page in declarations.pages) {
            val (klass, file) = localClass(page.className) ?: continue
            for (event in page.connections.flatMap { it.events }) {
                val candidates = xamlIrFunctions(klass, event.handlerName)
                val declaringId = xamlTypeClassId(event.declaringTypeName)
                // Preserve declaration order when both source and projected spellings occur.
                val declaringClass = listOfNotNull(classes[event.declaringTypeName]?.firstOrNull(),
                    classes[declaringId.asSingleFqName().asString()]?.firstOrNull()).minByOrNull { it.index }?.value?.first
                    ?: pluginContext.referenceClass(declaringId)?.owner
                    ?: if (state != null) pluginContext.referenceClass(
                        org.jetbrains.kotlin.name.ClassId.topLevel(org.jetbrains.kotlin.name.FqName(event.declaringTypeName))
                    )?.owner else null
                val delegateType = declaringClass?.let { xamlIrFunctions(it, "add${event.name}") }?.singleOrNull()
                    ?.parameters?.singleOrNull { it.kind == IrParameterKind.Regular }?.type
                if (delegateType == null || candidates.none { xamlEventHandlerMatches(it, delegateType) }) {
                    pluginContext.reportWinRTError(
                        "XAML handler ${page.className}.${event.handlerName} does not match projected delegate " +
                            "${event.delegateTypeName}; parameter types must accept all delegate arguments, including null " +
                            "for nullable arguments, and the handler must be a non-generic instance method returning Unit.",
                        CompilerMessageLocation.create(
                            Path.of(file.fileEntry.name).resolveSibling(Path.of(file.fileEntry.name).fileName.toString()
                                .removeSuffix(".kt") + ".xaml").toString(),
                            event.location.line, event.location.column, null))
                    invalidHandler = true
                }
            }
        }
        if (invalidHandler) return
        val current = moduleFragment.files.associate { it.fileEntry.name to mutableListOf<XamlSourceType>() }
        val headerTypes = applicationHeader?.let { WinRTMetadataLoader.load(it).namespaces.flatMap { it.types } }.orEmpty()
        val dependencyTypes = references.filter { it.fileName.toString().endsWith(".KotlinXaml.winmd") }
            .flatMap { WinRTMetadataLoader.load(it).namespaces.flatMap { namespace -> namespace.types } }
        val pageNames = declarations.pages.mapTo(hashSetOf()) { it.className }
        val applicationTypes = buildSet {
            addAll(pageNames)
            headerTypes.mapTo(this) { it.qualifiedName }
            dependencyTypes.mapTo(this) { it.qualifiedName }
        }
        for (page in declarations.pages.sortedBy { it.className }) {
            val local = localClass(page.className)
            if (local == null && state != null) continue
            val (klass, file) = requireNotNull(local) {
                "XAML ${page.resourcePath}: missing top-level Kotlin class ${page.className}"
            }
            val source = Path.of(file.fileEntry.name)
            require(source.fileName.toString() == page.className.substringAfterLast('.') + ".kt" &&
                Files.isRegularFile(source.resolveSibling(source.fileName.toString().removeSuffix(".kt") + ".xaml"))) {
                "XAML ${page.className}: requires same-directory, same-basename .kt and .xaml files"
            }
            require(klass.superTypes.any { type -> type.classFqName?.asString()?.let {
                if (it in applicationTypes) it else resolveIndexedWinRTTypeByProjectedName(it, types, declarations.framework)?.qualifiedName
            } == page.baseTypeName }) { "XAML ${page.className}: expected direct base ${page.baseTypeName}" }
            val isActivatable = klass.declarations.filterIsInstance<IrConstructor>().any { constructor ->
                constructor.visibility == org.jetbrains.kotlin.descriptors.DescriptorVisibilities.PUBLIC &&
                    constructor.parameters.none { it.kind == IrParameterKind.Regular }
            }
            // LoadComponent fills this already constructed root. A no-argument
            // constructor is needed only if IXamlType activates it from markup.
            val descriptor = WinUIXamlApplicationTypeDescriptor(page.className, page.baseTypeName,
                declarations.framework.xamlComponentInterfaceNames, isActivatable = isActivatable)
            val members = xamlApplicationProperties(klass, types, applicationTypes,
                xamlProperties = page.properties, framework = declarations.framework)
            val handlers = page.connections.flatMap { it.events }.map { it.handlerName }.distinct().sorted().flatMap { name ->
                xamlIrFunctions(klass, name).mapNotNull { handler ->
                    if (handler.typeParameters.isNotEmpty() || handler.dispatchReceiverParameter == null ||
                        handler.parameters.any { it.kind == IrParameterKind.ExtensionReceiver || it.kind == IrParameterKind.Context } ||
                        handler.returnType.classFqName?.asString() != "kotlin.Unit") return@mapNotNull null
                    val parameters = handler.parameters.filter { it.kind == IrParameterKind.Regular }.map { parameter ->
                        if (parameter.varargElementType != null) return@mapNotNull null
                        val type = parameter.type.classFqName?.asString() ?: return@mapNotNull null
                        when {
                            type == "kotlin.Any" -> "System.Object"
                            type in applicationTypes -> type
                            else -> resolveIndexedWinRTTypeByProjectedName(type, types, declarations.framework)?.qualifiedName
                                ?: winRTFundamentalTypeForName(type.removePrefix("kotlin."))?.let { primitive ->
                                    when (primitive) {
                                        WinRTFundamentalType.Int8 -> "System.SByte"
                                        WinRTFundamentalType.UInt8 -> "System.Byte"
                                        WinRTFundamentalType.Float -> "System.Single"
                                        else -> "System.${primitive.name}"
                                    }
                                }
                                ?: return@mapNotNull null
                        }
                    }
                    buildJsonObject {
                        put("Name", name)
                        put("ReturnTypeName", "System.Void")
                        if (handler.isSuspend) put("IsSuspend", true)
                        put("ParameterTypeNames", JsonArray(parameters.map(::JsonPrimitive)))
                    }
                }
            }
            current.getValue(file.fileEntry.name) += XamlSourceType(descriptor, members,
                buildJsonObject { put("ClassName", page.className); put("Handlers", JsonArray(handlers)) })
        }
        headerTypes.filterNot { it.qualifiedName in pageNames }
            .sortedBy { it.qualifiedName }.forEach { type ->
                val local = localClass(type.qualifiedName)
                if (local == null && state != null) return@forEach
                val (klass, file) = requireNotNull(local) {
                    "XAML application type ${type.qualifiedName} is missing from Kotlin semantic compilation"
                }
                val descriptor = WinUIXamlApplicationTypeDescriptor(type.qualifiedName, type.baseTypeName,
                    type.implementedInterfaces.map { it.interfaceName }, type.activation.isActivatable,
                    isSealed = klass.modality == org.jetbrains.kotlin.descriptors.Modality.FINAL,
                    enumEntries = if (klass.kind == org.jetbrains.kotlin.descriptors.ClassKind.ENUM_CLASS)
                        klass.declarations.filterIsInstance<IrEnumEntry>().map { it.name.asString() } else null)
                current.getValue(file.fileEntry.name) += XamlSourceType(descriptor,
                    xamlApplicationProperties(klass, types, applicationTypes, framework = declarations.framework))
            }
        val merged = XamlSourceType.merge(state, current)
        val authored = merged.map { it.descriptor }
        val applicationMembers = merged.associate { it.descriptor.runtimeClassName to it.members }
        val pages = merged.mapNotNull { it.page }
        val expectedPages = declarations.pages.map { it.className }.sorted()
        val expectedTypes = (expectedPages + headerTypes.map { it.qualifiedName }).toSet()
        require(pages.map { it.getValue("ClassName").jsonPrimitive.content } == expectedPages &&
            authored.size == expectedTypes.size && applicationMembers.keys == expectedTypes) {
            "XAML semantic sources do not match declarations: missing ${expectedTypes - applicationMembers.keys}, " +
                "unexpected ${applicationMembers.keys - expectedTypes}"
        }
        val canonical = WinUIXamlDeclarations.canonicalText(declarations)
        val symbols = buildJsonObject {
            put("SchemaVersion", declarations.schemaVersion)
            put("DeclarationFingerprint", WinUIXamlDeclarations.canonicalFingerprint(canonical))
            put("Declarations", Json.parseToJsonElement(canonical))
            put("Pages", JsonArray(pages))
        }
        Files.createDirectories(output.toAbsolutePath().parent)
        WinRTPortableExecutableMetadataWriter.writeXamlSchemaWinmd(
            applicationHeader?.let { WinRTMetadataLoader.loadTypeAssemblyNames(listOf(it)).values.distinct().singleOrNull() }
                ?: "KotlinXaml", authored, applicationMembers, output.resolveSibling("KotlinXaml.winmd"),
            loadXamlReferenceTypeAssemblyNames(references),
            types.xamlValueTypeNames(),
            framework = declarations.framework,
        )
        Files.writeString(output, symbols.toString())
        // This isolated compilation owns only schema/symbol outputs. Keep full frontend
        // analysis (including inferred and inherited signatures), but consume its IR after
        // export so JVM/Native lowering and code generation do not compile business bodies
        // that the final application compilation must compile again. Never do this in the
        // final XAML implementation pass or a library's ordinary compilation.
        if (semanticOnly) moduleFragment.consumeXamlSemanticDeclarations()
    }
}
