package io.github.composefluent.winrt.compiler

import io.github.composefluent.winrt.metadata.WinUIXamlNamespaces
import io.github.composefluent.winrt.metadata.xamlTypeName
import io.github.composefluent.winrt.metadata.xamlComponentInterfaceNames
import io.github.composefluent.winrt.metadata.parseXamlFramework
import io.github.composefluent.winrt.runtime.XamlFramework

import io.github.composefluent.winrt.compiler.authoring.IndexedWinRTType
import io.github.composefluent.winrt.compiler.authoring.KotlinImports
import io.github.composefluent.winrt.compiler.authoring.KotlinWinRTAuthoredRuntimeClassAnnotation
import io.github.composefluent.winrt.compiler.authoring.KotlinWinRTAuthoredTypeCandidate
import io.github.composefluent.winrt.compiler.authoring.KotlinWinRTAuthoringCandidateFile
import io.github.composefluent.winrt.compiler.authoring.PROJECTION_PACKAGE_PREFIX
import io.github.composefluent.winrt.compiler.authoring.WINRT_AUTHORED_RUNTIME_CLASS_ANNOTATION
import io.github.composefluent.winrt.compiler.authoring.inheritedOverridableInterfaceNames
import io.github.composefluent.winrt.compiler.authoring.requiresComponentAuthoring
import io.github.composefluent.winrt.compiler.authoring.projectionPackageToMetadataName
import io.github.composefluent.winrt.compiler.authoring.readAuthoringMetadataIndex
import io.github.composefluent.winrt.compiler.authoring.resolveIndexedWinRTType
import io.github.composefluent.winrt.compiler.authoring.resolveIndexedWinRTTypeByProjectedName
import io.github.composefluent.winrt.metadata.WinUIXamlDeclarations
import io.github.composefluent.winrt.metadata.WinRTAuthoredRuntimeClassDescriptor
import io.github.composefluent.winrt.metadata.WinRTPortableExecutableMetadataWriter
import io.github.composefluent.winrt.metadata.WinRTMetadataLoader
import io.github.composefluent.winrt.metadata.WinRTTypeKind
import io.github.composefluent.winrt.metadata.WinRTTypeRef
import io.github.composefluent.winrt.metadata.WinUIXamlApplicationProperty
import io.github.composefluent.winrt.metadata.WinUIXamlApplicationEvent
import io.github.composefluent.winrt.metadata.WinUIXamlApplicationMethod
import io.github.composefluent.winrt.metadata.isWinRTVoidTypeName
import io.github.composefluent.winrt.metadata.WinUIXamlApplicationTypeMembers
import io.github.composefluent.winrt.metadata.WinUIXamlApplicationTypeDescriptor
import io.github.composefluent.winrt.metadata.WinRTCollectionInterfaceKind
import io.github.composefluent.winrt.compiler.xaml.writeXamlBindingSupportSource
import io.github.composefluent.winrt.compiler.xaml.loadXamlReferenceTypeAssemblyNames
import io.github.composefluent.winrt.compiler.xaml.isXamlValueType
import io.github.composefluent.winrt.compiler.xaml.xamlValueTypeNames
import io.github.composefluent.winrt.compiler.xaml.xamlKotlinTypeArguments
import io.github.composefluent.winrt.compiler.xaml.xamlPropertyRegistrationSource
import io.github.composefluent.winrt.compiler.xaml.xamlAttachedRegistrationSources
import io.github.composefluent.winrt.compiler.xaml.xamlCollectionRegistrationSources
import io.github.composefluent.winrt.compiler.xaml.xamlCreateFromStringMethodSource
import io.github.composefluent.winrt.compiler.xaml.XamlStaticAccessor
import io.github.composefluent.winrt.compiler.xaml.writeXamlProguardRules
import io.github.composefluent.winrt.compiler.xaml.writeXamlProjectedTypeRegistrationSource
import io.github.composefluent.winrt.compiler.xaml.writeXamlVisualInspectorSource
import io.github.composefluent.winrt.compiler.xaml.xamlDevelopmentConfigurationSource
import io.github.composefluent.winrt.compiler.xaml.writeXamlMemberConversionSource
import io.github.composefluent.winrt.metadata.WinRTTypeRefKind
import io.github.composefluent.winrt.metadata.winRTArrayElementForKotlinType
import io.github.composefluent.winrt.metadata.winRTFundamentalTypeForName
import io.github.composefluent.winrt.metadata.winRTCollectionAbiNameForKotlinType
import io.github.composefluent.winrt.metadata.winRTCollectionKindForAbiName
import io.github.composefluent.winrt.metadata.toKotlinProjectionTypeName
import io.github.composefluent.winrt.metadata.isWinRTValueType
import org.jetbrains.kotlin.KtNodeTypes
import org.jetbrains.kotlin.KtInMemoryTextSourceFile
import org.jetbrains.kotlin.cli.jvm.compiler.KotlinCoreApplicationEnvironment
import org.jetbrains.kotlin.cli.jvm.compiler.KotlinCoreApplicationEnvironmentMode
import org.jetbrains.kotlin.com.intellij.lang.LighterASTNode
import org.jetbrains.kotlin.com.intellij.openapi.application.ApplicationManager
import org.jetbrains.kotlin.com.intellij.openapi.util.Disposer
import org.jetbrains.kotlin.com.intellij.psi.tree.IElementType
import org.jetbrains.kotlin.com.intellij.util.diff.FlyweightCapableTreeStructure
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.parsing.KotlinLightParser
import org.jetbrains.kotlin.util.getChildren
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.extension
import kotlin.io.path.name
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.streams.asSequence

object KotlinWinRTAuthoringScannerCli {
    @JvmStatic
    fun main(args: Array<String>) {
        val options = CliOptions.parse(args)
        val index = readAuthoringMetadataIndex(options.metadataIndex)
        val sources = scan(options, index)
        if (options.xamlHeader) {
            writeXamlHeader(options, index, sources)
            return
        }
        // Targets often share the entire declaration document. Validate every distinct input,
        // even if another compilation has already supplied the same page class.
        val parsed = mutableListOf<Path>()
        val pages = options.xamlDeclarations.flatMap { path ->
            if (parsed.any { Files.mismatch(it, path) == -1L }) return@flatMap emptyList()
            parsed.add(path)
            val declarations = WinUIXamlDeclarations.parse(path.readText())
            require(declarations.framework == options.xamlFramework) { "XAML scanner framework does not match declarations: $path" }
            declarations.pages
        }
        val byName = sources.candidates.associateBy { it.sourceTypeName }
        val connectors = options.xamlFramework.xamlComponentInterfaceNames
        if (pages.isNotEmpty()) {
            connectors.forEach { connector -> require(index[connector]?.kind == "Interface") { "XAML authoring requires $connector in the metadata index." } }
        }
        pages.forEach { page ->
            val candidate = requireNotNull(byName[page.className]) {
                "XAML class ${page.className} must resolve to an authored Kotlin class."
            }
            // Application bases are checked against Kotlin's direct superclass by
            // semantic compilation; the authored ABI candidate owns the SDK base.
            require(page.baseTypeName in sources.typeNames || candidate.winRTBaseClassName == page.baseTypeName) {
                "XAML class ${page.className} requires base ${page.baseTypeName}, found ${candidate.winRTBaseClassName}."
            }
        }
        val pageNames = pages.map { it.className }.toSet()
        val candidates = sources.candidates.map { candidate ->
            if (candidate.sourceTypeName in pageNames) candidate.copy(
                winRTInterfaceNames = (candidate.winRTInterfaceNames + connectors).distinct().sorted(),
            ) else candidate
        }
        KotlinWinRTAuthoringCandidateFile.write(options.output, candidates)
    }

    /** Source declarations precede XamlCompiler pass 1; Kotlin IR checks them in the semantic pass. */
    private fun writeXamlHeader(options: CliOptions, index: Map<String, IndexedWinRTType>, sources: SourceScan) {
        val declarations = sources.xamlClasses
        val classes = declarations.mapValues { (_, type) ->
            val imports = type.source.imports
            if (type.source.enumEntries(type.klass) != null) return@mapValues type.copy(schemaBaseName = "System.Enum")
            val base = type.source.superTypeNames(type.klass).firstNotNullOfOrNull { name ->
                val local = resolveApplicationTypeName(name, type.packageName, imports, declarations.keys)
                if (local != null && declarations.getValue(local).source.isRuntimeClassDeclaration(declarations.getValue(local).klass)) local
                else resolveIndexedWinRTType(name, type.packageName, imports, index)?.takeIf { it.kind == "RuntimeClass" }?.qualifiedName
            }
            type.copy(schemaBaseName = base)
        }
        val pageSources = sources.adjacentPages.entries.associate { (path, name) ->
            val simpleName = path.name.removeSuffix(".kt")
            val type = requireNotNull(classes[name]) { "XAML $path requires one top-level Kotlin class $name" }
            require(type.candidate?.winRTBaseClassName != null) {
                "XAML $name requires a WinRT base"
            }
            name to path.resolveSibling("${simpleName}.xaml").toAbsolutePath().normalize()
        }
        val pageNames = pageSources.keys
        val selected = pageNames.toMutableSet()
        val referenced = linkedSetOf<String>()
        val projected = linkedSetOf<String>()
        forEachXamlTypeReference(options.sourceRoots, options.xamlFramework) { candidates ->
            referenced.addAll(candidates)
            candidates.firstOrNull(classes::containsKey)?.let(selected::add)
            if (options.xamlHeaderSources != null) candidates.firstOrNull(index::containsKey)?.let(projected::add)
        }
        // Dependency application schemas retain Kotlin names; they are not projected
        // SDK types and must never enter component authoring/projection generation.
        val dependencyTypes = options.references.filter { it.name.endsWith(".KotlinXaml.winmd") }
            .flatMap { WinRTMetadataLoader.load(it).namespaces.flatMap { namespace -> namespace.types } }
        val applicationNames = classes.keys + dependencyTypes.map { it.qualifiedName }
        val enumNames = classes.values.filter { it.source.enumEntries(it.klass) != null }.mapTo(mutableSetOf()) { it.name } +
            dependencyTypes.filter { it.kind == WinRTTypeKind.Enum }.map { it.qualifiedName }
        val superInterfaces = mutableMapOf<String, List<Pair<WinRTTypeRef, String>>>()
        fun interfaces(name: String) = superInterfaces.getOrPut(name) {
            val type = classes.getValue(name)
            val imports = type.source.imports
            val resolve = type.source.xamlTypeResolver(applicationNames, index, enumNames)
            type.source.superTypes(type.klass).mapNotNull { raw ->
                val base = raw.substringBefore('<').trim()
                if (winRTCollectionAbiNameForKotlinType(base) == null &&
                    resolveIndexedWinRTType(base, type.packageName, imports, index)?.kind != WinRTTypeKind.Interface.name) null
                else resolve(raw) to raw
            }
        }
        val schemas = mutableMapOf<String, XamlSourceMembers>()
        val sourceSchemas = mutableMapOf<String, Result<XamlSourceMembers>>()
        fun sourceSchema(name: String): Result<XamlSourceMembers> = sourceSchemas.getOrPut(name) {
            val type = classes.getValue(name)
            runCatching { if (type.source.enumEntries(type.klass) != null)
                XamlSourceMembers(WinUIXamlApplicationTypeMembers(), emptyList())
            else type.source.xamlApplicationMembers(type.klass, applicationNames, index, enumNames) }
        }
        // Private x:Bind inputs belong only to the compiler's temporary schema. An
        // unrelated private implementation object must not pull an unprojectable
        // object graph into the application WinMD. Public members remain strict.
        fun representable(ref: WinRTTypeRef, visiting: Set<String> = emptySet()): Boolean {
            if (!ref.typeArguments.all { representable(it, visiting) }) return false
            val name = ref.qualifiedName?.takeIf(classes::containsKey) ?: return true
            if (name in visiting) return true
            val dependency = sourceSchema(name).getOrNull() ?: return false
            val path = visiting + name
            return dependency.properties.filter { it.metadata.isPublic }.all { representable(it.metadata.type, path) } &&
                dependency.metadata.events.all { representable(it.handlerType, path) }
        }
        // Schema dependencies, including data models and collection elements, precede pass 1.
        while (schemas.keys != selected) {
            for (name in selected.toList().sorted().filterNot(schemas::containsKey)) {
                classes.getValue(name).schemaBaseName?.takeIf(classes::containsKey)?.let(selected::add)
                val raw = sourceSchema(name).getOrThrow()
                val properties = raw.properties.filter { it.metadata.isPublic || representable(it.metadata.type) }
                val methods = raw.methods.filter { method ->
                    (method.metadata.parameterTypes + method.metadata.returnType).all { representable(it) }
                }
                val schema = raw.copy(properties = properties, methods = methods,
                    metadata = raw.metadata.copy(properties = properties.map(XamlSourceProperty::metadata),
                        methods = methods.map(XamlSourceMethod::metadata)))
                schemas[name] = schema
                fun include(ref: WinRTTypeRef) {
                    ref.qualifiedName?.takeIf(classes::containsKey)?.let(selected::add)
                    ref.typeArguments.forEach(::include)
                }
                schema.properties.forEach { include(it.metadata.type) }
                schema.metadata.events.forEach { include(it.handlerType) }
                schema.metadata.methods.forEach { method -> (method.parameterTypes + method.returnType).forEach(::include) }
                schema.metadata.createFromStringMethod?.substringBeforeLast('.', "")?.takeIf(classes::containsKey)?.let(selected::add)
                interfaces(name).forEach { include(it.first) }
            }
        }
        val applicationClasses = selected.sorted().map(classes::getValue)
        val members = schemas.mapValues { it.value.metadata }
        val descriptors = applicationClasses.map { type ->
            WinUIXamlApplicationTypeDescriptor(type.name, type.schemaBaseName,
                ((if (type.name in pageNames) options.xamlFramework.xamlComponentInterfaceNames
                else type.candidate?.winRTInterfaceNames.orEmpty()) + interfaces(type.name).map { it.first.typeName }).distinct(),
                isActivatable = type.source.enumEntries(type.klass) == null && !type.source.isObjectDeclaration(type.klass) && !type.source.isAbstractClass(type.klass) &&
                    type.source.hasPublicDefaultActivationConstructor(type.klass, allowDefaultArguments = true),
                isSealed = !type.source.isUnsealedAuthoredClass(type.klass),
                enumEntries = type.source.enumEntries(type.klass))
        }
        WinRTPortableExecutableMetadataWriter.writeXamlSchemaWinmd(
            options.xamlAssemblyName?.let { "$it.KotlinXaml" } ?: "KotlinXaml", descriptors, members, options.output,
            loadXamlReferenceTypeAssemblyNames(options.references),
            index.xamlValueTypeNames(),
            framework = options.xamlFramework,
        )
        options.xamlApplicationItems?.let { output ->
            // XAMLC SourceFileManager assigns IsApplication from XamlApplications, not
            // the root element. Reuse Kotlin's resolved SDK base to classify its input
            // items before either native pass; Gradle does not interpret XAML syntax.
            Files.createDirectories(output.toAbsolutePath().parent)
            Files.writeString(output, pageSources.filterKeys { name ->
                classes.getValue(name).candidate?.winRTBaseClassName == options.xamlFramework.xamlTypeName("Application")
            }.values.map(Path::toString).sorted().joinToString("\n"))
        }
        options.xamlHeaderSources?.let { root ->
            val authored = selected + sources.candidates.map { it.sourceTypeName } +
                dependencyTypes.map { it.qualifiedName }.filter { it in referenced }
            val factories = members.values.mapNotNull { it.createFromStringMethod?.substringBeforeLast('.', "") }
                .filter(String::isNotBlank)
            val projectedTypes = projected + applicationClasses.mapNotNull { it.schemaBaseName }.filter(index::containsKey) +
                factories.filter(index::containsKey)
            writeXamlProguardRules(root, projectedTypes, authored + factories.filterNot(index::containsKey))
            writeXamlRegistrationSources(root, applicationClasses, schemas, superInterfaces, options.xamlAssemblyName,
                options.references, projected, options.xamlPreviewHost, options.xamlPreviewRegistrars, options.xamlFramework)
        }
    }

    private data class XamlHeaderClass(val source: KotlinLightSource, val klass: LighterASTNode,
        val name: String, val candidate: KotlinWinRTAuthoredTypeCandidate?,
        val schemaBaseName: String? = candidate?.winRTBaseClassName,
        val sourceSetName: String? = candidate?.sourceSetName) {
        val className get() = name.substringAfterLast('.')
        val packageName get() = name.substringBeforeLast('.', "")
    }

    /** Namespace discovery only; XamlCompiler remains responsible for parsing XAML and binding paths. */
    private fun forEachXamlTypeReference(roots: List<Path>, framework: XamlFramework, visit: (List<String>) -> Unit) {
        roots.flatMap { root ->
            if (Files.isDirectory(root)) Files.walk(root).use { stream ->
                stream.filter { Files.isRegularFile(it) && it.extension.equals("xaml", true) }.toList()
            } else emptyList()
        }.distinct().sorted().forEach { path ->
            WinUIXamlNamespaces.typeReferences(path, framework).forEach(visit)
        }
    }

    private data class XamlSourceProperty(val metadata: WinUIXamlApplicationProperty, val kotlinType: String)
    private data class XamlSourceMethod(val metadata: WinUIXamlApplicationMethod,
        val kotlinReturnType: String, val kotlinParameterTypes: List<String>)
    private data class XamlSourceMembers(
        val metadata: WinUIXamlApplicationTypeMembers,
        val properties: List<XamlSourceProperty>,
        val methods: List<XamlSourceMethod> = emptyList(),
    )

    private fun String.kotlinLiteral(): String = buildString {
        append('"')
        for (character in this@kotlinLiteral) when (character) {
            '\\' -> append("\\\\")
            '"' -> append("\\\"")
            '\n' -> append("\\n")
            '\r' -> append("\\r")
            else -> append(character)
        }
        append('"')
    }

    private fun writeXamlRegistrationSources(
        root: Path,
        pages: List<XamlHeaderClass>,
        schemas: Map<String, XamlSourceMembers>,
        superInterfaces: Map<String, List<Pair<WinRTTypeRef, String>>>,
        assemblyName: String? = null,
        references: List<Path> = emptyList(),
        projectedNames: Set<String> = emptySet(),
        previewHost: Boolean = false,
        previewRegistrars: List<String> = emptyList(),
        framework: XamlFramework = XamlFramework.WinUI,
    ) {
        Files.createDirectories(root)
        val registrations = pages.map { type ->
            val source = type.source
            val klass = type.klass
            val candidate = type
            val schema = schemas.getValue(candidate.name)
            val registerName = "registerKotlinWinUIXaml${candidate.className}"
            val ownerRoot = candidate.sourceSetName?.let { root.resolve("sourceSets/$it") } ?: root
            val file = ownerRoot.resolve(candidate.packageName.replace('.', '/'))
                .resolve("KotlinWinUIXaml${candidate.className}.kt")
            Files.createDirectories(file.parent)
            val code = buildString {
                appendLine("@file:OptIn(kotlin.ExperimentalUnsignedTypes::class, io.github.composefluent.winrt.runtime.InternalWinRTApi::class)")
                if (candidate.packageName.isNotBlank()) appendLine("package ${candidate.packageName}")
                source.importLines.forEach { appendLine("import $it") }
                appendLine()
                appendLine("internal fun $registerName() {")
                if (source.enumEntries(klass) != null) {
                    appendLine("  io.github.composefluent.winrt.runtime.registerWinUIXamlEnumType(${candidate.className}::class,")
                    appendLine("    ${candidate.name.kotlinLiteral()}, ${candidate.className}.entries.toTypedArray())")
                    appendLine("}")
                    return@buildString
                }
                appendLine("  io.github.composefluent.winrt.runtime.registerWinUIXamlTypeDefinition(")
                appendLine("    io.github.composefluent.winrt.runtime.WinUIXamlTypeDefinition(")
                appendLine("      type = ${candidate.className}::class,")
                appendLine("      name = ${candidate.name.kotlinLiteral()},")
                appendLine("      baseName = ${(candidate.schemaBaseName ?: "System.Object").kotlinLiteral()},")
                appendLine("      baseType = ${if (candidate.schemaBaseName == null) "Any" else source.superTypeNames(klass).first()}::class,")
                appendLine("      isWinRTComponent = ${candidate.candidate != null},")
                if (!source.isObjectDeclaration(klass) && !source.isAbstractClass(klass) && source.hasPublicDefaultActivationConstructor(klass, allowDefaultArguments = true)) appendLine("      activate = { ${candidate.className}() },")
                source.staticInitializerOwner(klass)?.let { owner ->
                    appendLine("      initializer = { ${candidate.className}${if (owner.isEmpty()) "" else ".$owner"}; Unit },")
                }
                schema.metadata.contentProperty?.let { appendLine("      contentProperty = ${it.kotlinLiteral()},") }
                xamlCreateFromStringMethodSource(candidate.name, schemas.mapValues { it.value.metadata })?.let { factory ->
                    appendLine("      createFromString = { $factory(it) },")
                }
                val convert: (String, String) -> String = { value, type -> "io.github.composefluent.winrt.generated.xaml.kotlinWinUIXamlMemberValue<$type>($value)" }
                val shape = xamlCollectionRegistrationSources(superInterfaces[candidate.name].orEmpty(), convert)
                if (shape.isNotEmpty()) {
                    appendLine("      shape = ${shape.last()},")
                    appendLine("      valueTypes = listOf(${shape.joinToString(",\n")}),")
                }
                appendLine("      members = listOf(")
                schema.properties.filter { it.metadata.isPublic && !it.metadata.isStatic }.forEach { property ->
                    appendLine(xamlPropertyRegistrationSource(candidate.className, property.metadata, property.kotlinType, convert).prependIndent("        ") + ",")
                }
                xamlAttachedRegistrationSources(candidate.className, schema.metadata, schema.methods.map {
                    XamlStaticAccessor(it.metadata, it.kotlinReturnType, it.kotlinParameterTypes)
                }, convert).forEach { member ->
                    appendLine(member.prependIndent("        ") + ",")
                }
                appendLine("      ),")
                appendLine("    ),")
                appendLine("  )")
                appendLine("}")
            }
            file.writeText(code)
            candidate.sourceSetName to "${candidate.packageName}.$registerName".removePrefix(".")
        }.toMutableList()
        val projectedOwner = pages.firstOrNull()?.sourceSetName
        val projectedRoot = projectedOwner?.let { root.resolve("sourceSets/$it") } ?: root
        if (pages.isNotEmpty()) writeXamlProjectedTypeRegistrationSource(projectedRoot, references, projectedNames, assemblyName, framework)?.let {
            registrations.add(projectedOwner to it)
        }
        // Resource-only KMP libraries still need a semantic compilation. Their
        // shared source root is attached even when there are no adjacent page classes.
        val supportRoot = root.resolve("shared")
        if (pages.isEmpty()) {
            // Keep the compiler invocation alive so it exports the empty schema,
            // without pulling SDK projections into a pure XAML resource library.
            val suffix = assemblyName?.replace(Regex("[^A-Za-z0-9_]"), "_")?.let { "_$it" }.orEmpty()
            val marker = supportRoot.resolve("io/github/composefluent/winrt/generated/xaml/KotlinXamlResources$suffix.kt")
            Files.createDirectories(marker.parent)
            marker.writeText("package io.github.composefluent.winrt.generated.xaml\n" +
                "private const val kotlinWinUIXamlResources$suffix = ${(assemblyName ?: "KotlinXaml").kotlinLiteral()}\n")
            root.resolve("registrars.tsv").writeText("className\n")
            return
        }
        writeXamlMemberConversionSource(supportRoot, framework)
        val registrarNames = registrations.groupBy { it.first }.toSortedMap(compareBy { it.orEmpty() })
            .map { (owner, entries) ->
                val ownerRoot = owner?.let { root.resolve("sourceSets/$it") } ?: root
                val moduleSuffix = assemblyName?.replace(Regex("[^A-Za-z0-9_]"), "_")?.let { "_$it" }.orEmpty()
                val registryName = "KotlinXamlApplicationDefinitions$moduleSuffix" + (owner?.let { "_$it" } ?: "")
                val inspector = writeXamlVisualInspectorSource(ownerRoot, listOfNotNull(assemblyName, owner).joinToString("_"),
                    previewHost && owner == projectedOwner, previewRegistrars + registryName, framework)
                val registry = ownerRoot.resolve("io/github/composefluent/winrt/generated/xaml/$registryName.kt")
                Files.createDirectories(registry.parent)
                registry.writeText(buildString {
                    appendLine("@file:OptIn(io.github.composefluent.winrt.runtime.InternalWinRTApi::class)")
                    appendLine("package io.github.composefluent.winrt.generated.xaml")
                    appendLine("import io.github.composefluent.winrt.runtime.asWinRT")
                    appendLine("object $registryName {")
                    appendLine("  private val registration: Unit = run {")
                    appendLine("    io.github.composefluent.winrt.runtime.XamlRuntime.initialize(io.github.composefluent.winrt.runtime.XamlFramework.${framework.name})")
                    appendLine(xamlDevelopmentConfigurationSource(inspector, framework).prependIndent("    "))
                    entries.forEach { appendLine("    ${it.second}()") }
                    appendLine("  }")
                    appendLine("  fun registerAll() { registration }")
                    appendLine("}")
                })
                "io.github.composefluent.winrt.generated.xaml.$registryName"
            }
        root.resolve("registrars.tsv").writeText((listOf("className") + registrarNames).joinToString("\n", postfix = "\n"))
        writeXamlBindingSupportSource(supportRoot, assemblyName, framework)
    }

    private class SourceScan(
        val candidates: List<KotlinWinRTAuthoredTypeCandidate>,
        val typeNames: Set<String>,
        val xamlClasses: Map<String, XamlHeaderClass>,
        val adjacentPages: Map<Path, String>,
    )

    private fun scan(options: CliOptions, winRTTypes: Map<String, IndexedWinRTType>): SourceScan {
        val sourceFiles = options.sourceRoots
            .onEach { root ->
                require(Files.exists(root)) {
                    "kotlin-winrt authoring scanner source root $root does not exist."
                }
            }
            .flatMap(::kotlinSourceFiles)
            .distinct()
            .sorted()
        val adjacentPages = linkedMapOf<Path, String>()
        val sourceClasses = sourceFiles.flatMap { path ->
            val declarationSource = parseSource(path)
            val owner = sourceSetForPath(path, options.sourceRootOwners)
            val packageName = declarationSource.packageName
            if (options.xamlHeader) {
                val simpleName = path.name.removeSuffix(".kt")
                if (Files.isRegularFile(path.resolveSibling("$simpleName.xaml"))) {
                    adjacentPages[path] = listOf(packageName, simpleName).filter(String::isNotBlank).joinToString(".")
                }
            }
            declarationSource.classes().mapNotNull { klass ->
                // Anonymous objects have no type name that markup could reference.
                val className = declarationSource.className(klass) ?: return@mapNotNull null
                val sourceTypeName = if (packageName.isBlank()) className else "$packageName.$className"
                SourceClass(declarationSource, klass, className, sourceTypeName, owner)
            }
        }
        val sourceClassIndex = sourceClasses.associateBy(SourceClass::sourceTypeName)
        val sourceSubtypedNames = sourceClasses
            .flatMap { sourceClass ->
                sourceClass.source.superTypeNames(sourceClass.klass)
                    .mapNotNull { superType ->
                        resolveSourceTypeName(superType, sourceClass.source.packageName, sourceClass.source.imports, sourceClassIndex)
                    }
            }
            .toSet()
        val candidates = sourceClasses
            .mapNotNull { sourceClass -> scanSourceClass(sourceClass, sourceClassIndex, sourceSubtypedNames, winRTTypes) }
        val duplicateTypeNames = candidates
            .groupBy(KotlinWinRTAuthoredTypeCandidate::sourceTypeName)
            .filterValues { matches -> matches.size > 1 }
            .keys
            .sorted()
        require(duplicateTypeNames.isEmpty()) {
            "kotlin-winrt authoring scanner found duplicate authored type candidates: " +
                duplicateTypeNames.joinToString()
        }
        // Only XAML-visible declarations need their light trees after inheritance resolution.
        // Copy type names out of the index so an ordinary scan retains no syntax trees.
        val ordered = candidates.sortedBy(KotlinWinRTAuthoredTypeCandidate::sourceTypeName)
        if (!options.xamlHeader) return SourceScan(ordered, sourceClassIndex.keys.toSet(), emptyMap(), emptyMap())
        val byName = ordered.associateBy { it.sourceTypeName }
        val declarations = sourceClasses.mapNotNull { type ->
            val source = type.source
            val klass = type.klass
            if (source.isNestedClass(klass) || !source.isEffectivelyAuthorableClass(klass) ||
                !(source.isRuntimeClassDeclaration(klass) || source.isObjectDeclaration(klass)) ||
                source.hasTypeParameters(klass)) return@mapNotNull null
            XamlHeaderClass(source, klass, type.sourceTypeName, byName[type.sourceTypeName], sourceSetName = type.sourceSetName)
        }.associateBy { it.name }
        return SourceScan(ordered, emptySet(), declarations, adjacentPages)
    }

    private fun scanSourceClass(
        sourceClass: SourceClass,
        sourceClassIndex: Map<String, SourceClass>,
        sourceSubtypedNames: Set<String>,
        winRTTypes: Map<String, IndexedWinRTType>,
    ): KotlinWinRTAuthoredTypeCandidate? {
        val source = sourceClass.source
        val klass = sourceClass.klass
        val packageName = source.packageName
        val imports = source.imports
        val className = sourceClass.className
        val sourceTypeName = sourceClass.sourceTypeName
        if (!source.isEffectivelyAuthorableClass(klass)) {
            return null
        }
        if (sourceTypeName in sourceSubtypedNames && source.isUnsealedAuthoredClass(klass)) {
            return null
        }
        val projectedMetadataName = projectionPackageToMetadataName(sourceTypeName)
        if (sourceTypeName.startsWith(PROJECTION_PACKAGE_PREFIX) ||
            (projectedMetadataName != sourceTypeName && projectedMetadataName in winRTTypes)
        ) {
            return null
        }
        val annotation = source.authoredRuntimeClassAnnotation(klass, packageName, imports)
        val inheritedWinRTTypes = inheritedWinRTTypes(sourceClass, sourceClassIndex, winRTTypes)
        val annotatedBase = annotation.baseClassName
            ?.let { typeName ->
                resolveAnnotatedWinRTType(typeName, winRTTypes, sourceTypeName).also { type ->
                    require(type.kind == "RuntimeClass") {
                        "WinRT authored type $sourceTypeName annotation baseClassName must reference a WinRT runtime class: $typeName."
                    }
                }
            }
        val annotatedInterfaces = annotation.interfaceNames
            .map { typeName ->
                resolveAnnotatedWinRTType(typeName, winRTTypes, sourceTypeName).also { type ->
                    require(type.kind == "Interface") {
                        "WinRT authored type $sourceTypeName annotation interfaceNames must reference WinRT interfaces: $typeName."
                    }
                }
            }
        val annotatedOverridableInterfaces = annotation.overridableInterfaceNames
            .map { typeName ->
                resolveAnnotatedWinRTType(typeName, winRTTypes, sourceTypeName).also { type ->
                    require(type.kind == "Interface") {
                        "WinRT authored type $sourceTypeName annotation overridableInterfaceNames must reference WinRT interfaces: $typeName."
                    }
                }
            }
            .map(IndexedWinRTType::qualifiedName)
        val annotatedActivatableFactoryInterface = annotation.activatableFactoryInterfaceName
            ?.let { typeName ->
                resolveAnnotatedWinRTType(typeName, winRTTypes, sourceTypeName).also { type ->
                    require(type.kind == "Interface") {
                        "WinRT authored type $sourceTypeName annotation activatableFactoryInterfaceName must reference a WinRT interface: $typeName."
                    }
                }.qualifiedName
            }
        val annotatedStaticFactoryInterfaces = annotation.staticFactoryInterfaceNames
            .map { typeName ->
                resolveAnnotatedWinRTType(typeName, winRTTypes, sourceTypeName).also { type ->
                    require(type.kind == "Interface") {
                        "WinRT authored type $sourceTypeName annotation staticFactoryInterfaceNames must reference WinRT interfaces: $typeName."
                    }
                }
            }
            .map(IndexedWinRTType::qualifiedName)
        val resolvedWinRTTypes = listOfNotNull(annotatedBase) + annotatedInterfaces + inheritedWinRTTypes
        if (!requiresComponentAuthoring(resolvedWinRTTypes, annotation.isPresent)) {
            return null
        }
        require(source.isRuntimeClassDeclaration(klass)) {
            "WinRT authored type $sourceTypeName must be a concrete Kotlin class."
        }
        require(!source.isValueClass(klass)) {
            "WinRT authored type $sourceTypeName must not be a Kotlin value class."
        }
        require(!source.isEffectivelyPublicClass(klass) || source.hasPublicDefaultActivationConstructor(klass)) {
            "Public WinRT authored type $sourceTypeName must declare an accessible zero-argument constructor for default activation."
        }
        require(!source.hasTypeParameters(klass)) {
            "WinRT authored type $sourceTypeName must not be generic."
        }
        require(!source.isUnsealedAuthoredClass(klass)) {
            "WinRT authored class $sourceTypeName must be final."
        }
        require(!source.isNestedClass(klass)) {
            "WinRT authored type $sourceTypeName must be a top-level Kotlin type; " +
                "nested authored runtime classes are not supported."
        }
        val winRTBase = resolvedWinRTTypes.firstOrNull { type -> type.kind == "RuntimeClass" }
        val directInterfaces = resolvedWinRTTypes
            .filter { type -> type.kind == "Interface" }
            .map { type -> type.qualifiedName }
        val overridableInterfaces = (annotatedOverridableInterfaces + inheritedOverridableInterfaceNames(winRTBase, winRTTypes))
            .distinct()
            .sorted()
        return KotlinWinRTAuthoredTypeCandidate(
            packageName = packageName,
            className = className,
            sourceTypeName = sourceTypeName,
            sourceSetName = sourceClass.sourceSetName,
            winRTBaseClassName = winRTBase?.qualifiedName,
            winRTInterfaceNames = (directInterfaces + overridableInterfaces).distinct().sorted(),
            overridableInterfaceNames = overridableInterfaces,
            isPublic = source.isEffectivelyPublicClass(klass),
            activatableFactoryInterfaceName = annotatedActivatableFactoryInterface,
            staticFactoryInterfaceNames = annotatedStaticFactoryInterfaces.distinct().sorted(),
        )
    }

    private fun inheritedWinRTTypes(
        sourceClass: SourceClass,
        sourceClassIndex: Map<String, SourceClass>,
        winRTTypes: Map<String, IndexedWinRTType>,
        visitedSourceTypes: MutableSet<String> = mutableSetOf(),
    ): List<IndexedWinRTType> =
        sourceClass.source.superTypeNames(sourceClass.klass).flatMap { superType ->
            resolveIndexedWinRTType(superType, sourceClass.source.packageName, sourceClass.source.imports, winRTTypes)
                ?.let { return@flatMap listOf(it) }
            val resolvedSourceTypeName = resolveSourceTypeName(
                superType,
                sourceClass.source.packageName,
                sourceClass.source.imports,
                sourceClassIndex,
            ) ?: return@flatMap emptyList()
            if (!visitedSourceTypes.add(resolvedSourceTypeName)) {
                return@flatMap emptyList()
            }
            val resolvedSourceClass = sourceClassIndex[resolvedSourceTypeName] ?: return@flatMap emptyList()
            inheritedWinRTTypes(resolvedSourceClass, sourceClassIndex, winRTTypes, visitedSourceTypes)
        }

    private fun resolveSourceTypeName(
        typeName: String,
        packageName: String,
        imports: KotlinImports,
        sourceClassIndex: Map<String, SourceClass>,
    ): String? = resolveApplicationTypeName(typeName, packageName, imports, sourceClassIndex.keys)

    private fun resolveApplicationTypeName(
        typeName: String,
        packageName: String,
        imports: KotlinImports,
        names: Set<String>,
    ): String? {
        val candidates = buildList {
            add(typeName)
            imports.explicit[typeName]?.let(::add)
            imports.wildcards.forEach { wildcard -> add("$wildcard.$typeName") }
            if (packageName.isNotBlank()) {
                add("$packageName.$typeName")
            }
        }
        return candidates.firstOrNull(names::contains)
    }

    private data class SourceClass(
        val source: KotlinLightSource,
        val klass: LighterASTNode,
        val className: String,
        val sourceTypeName: String,
        val sourceSetName: String? = null,
    )

    private fun parseSource(source: Path): KotlinLightSource {
        ensureKotlinApplicationEnvironment()
        // KotlinLightParser receives the LF-normalized text used by Kotlin's
        // source loader. Raw CRLF otherwise splits multiline property accessors
        // into error nodes, losing setter visibility and other member syntax.
        val text = source.readText().replace("\r\n", "\n").replace('\r', '\n')
        val tree = KotlinLightParser.buildLightTree(
            text,
            KtInMemoryTextSourceFile(source.name, source.toAbsolutePath().toString(), text),
            errorListener = null,
        )
        return KotlinLightSource(text, tree)
    }

    private fun resolveAnnotatedWinRTType(
        typeName: String,
        winRTTypes: Map<String, IndexedWinRTType>,
        sourceTypeName: String,
    ): IndexedWinRTType =
        requireNotNull(resolveIndexedWinRTTypeByProjectedName(typeName, winRTTypes)) {
            "WinRT authored type $sourceTypeName annotation references unknown WinRT metadata type $typeName."
        }

    private fun ensureKotlinApplicationEnvironment() {
        if (ApplicationManager.getApplication() == null) {
            kotlinApplicationEnvironment
        }
    }

    private val kotlinApplicationEnvironment by lazy {
        ensureIntellijHomePath()
        KotlinCoreApplicationEnvironment.create(
            Disposer.newDisposable("kotlin-winrt-authoring-light-tree"),
            KotlinCoreApplicationEnvironmentMode.UnitTest,
        )
    }

    private fun ensureIntellijHomePath() {
        if (System.getProperty("idea.home.path") != null) return
        val home = Files.createTempDirectory("kotlin-winrt-intellij-home-")
        home.resolve("product-info.json").writeText("""{"name":"kotlin-winrt","version":"0"}""")
        System.setProperty("idea.home.path", home.toString())
    }

    private fun kotlinSourceFiles(root: Path): List<Path> {
        if (Files.isRegularFile(root)) {
            return if (root.extension == "kt") listOf(root) else emptyList()
        }
        if (!Files.isDirectory(root)) {
            return emptyList()
        }
        return Files.walk(root).use { stream ->
            stream.asSequence()
                .filter(Files::isRegularFile)
                .filter { path -> path.extension == "kt" }
                .toList()
        }
    }

    private fun parseImports(imports: List<String>): KotlinImports {
        val explicit = linkedMapOf<String, String>()
        val wildcards = mutableListOf<String>()
        imports.forEach { imported ->
            // Backticks escape Kotlin tokens; they are not part of metadata identity.
            val path = imported.substringBefore(" as ").trim().split('.')
                .joinToString(".") { it.removeSurrounding("`") }
            if (path.endsWith(".*")) {
                wildcards += path.removeSuffix(".*")
            } else if (path.isNotBlank()) {
                val alias = imported.substringAfter(" as ", missingDelimiterValue = "")
                    .trim()
                    .removeSurrounding("`")
                    .takeIf(String::isNotBlank)
                explicit[alias ?: path.substringAfterLast('.')] = path
            }
        }
        return KotlinImports(explicit, wildcards)
    }

    private data class CliOptions(
        val metadataIndex: Path,
        val output: Path,
        val sourceRoots: List<Path>,
        val xamlDeclarations: List<Path>,
        val xamlHeader: Boolean,
        val references: List<Path>,
        val xamlHeaderSources: Path?,
        val xamlApplicationItems: Path?,
        val sourceRootOwners: Map<Path, String>,
        val xamlAssemblyName: String?,
        val xamlPreviewHost: Boolean,
        val xamlPreviewRegistrars: List<String>,
        val xamlFramework: XamlFramework,
    ) {
        companion object {
            fun parse(args: Array<String>): CliOptions {
                var metadataIndex: Path? = null
                var output: Path? = null
                val xamlDeclarations = mutableListOf<Path>()
                val sourceRootOwners = linkedMapOf<Path, String>()
                var xamlAssemblyName: String? = null
                var xamlFramework = XamlFramework.WinUI
                var xamlHeader = false
                var xamlPreviewHost = false
                val xamlPreviewRegistrars = mutableListOf<String>()
                val references = mutableListOf<Path>()
                var xamlHeaderSources: Path? = null
                var xamlApplicationItems: Path? = null
                val sourceRoots = mutableListOf<Path>()
                var index = 0
                while (index < args.size) {
                    when (args[index]) {
                        "--metadata-index" -> {
                            metadataIndex = Path.of(argumentValue(args, index))
                            index += 2
                        }
                        "--output" -> {
                            output = Path.of(argumentValue(args, index))
                            index += 2
                        }
                        "--source-root" -> {
                            sourceRoots.add(Path.of(argumentValue(args, index)))
                            index += 2
                        }
                        "--xaml-declarations" -> {
                            xamlDeclarations.add(Path.of(argumentValue(args, index)))
                            index += 2
                        }
                        "--source-root-owner" -> {
                            val path = Path.of(argumentValue(args, index)).toAbsolutePath().normalize()
                            val owner = requireNotNull(args.getOrNull(index + 2)) { "--source-root-owner requires a source set" }
                            require(owner.matches(Regex("[A-Za-z_][A-Za-z0-9_]*"))) { "Invalid Kotlin source set: $owner" }
                            require(sourceRootOwners.put(path, owner).let { it == null || it == owner }) { "Ambiguous source set owner for $path" }
                            index += 3
                        }
                        "--xaml-framework" -> { xamlFramework = parseXamlFramework(argumentValue(args, index)); index += 2 }
                        "--xaml-header" -> { xamlHeader = true; index += 1 }
                        "--xaml-preview-host" -> { xamlPreviewHost = true; index += 1 }
                        "--xaml-preview-registrar" -> {
                            val name = argumentValue(args, index)
                            require(name.matches(Regex("[A-Za-z_][A-Za-z0-9_]*(\\.[A-Za-z_][A-Za-z0-9_]*)+"))) { "Invalid XAML registrar" }
                            xamlPreviewRegistrars += name; index += 2
                        }
                        "--xaml-assembly-name" -> { xamlAssemblyName = argumentValue(args, index); index += 2 }
                        "--reference" -> { references.add(Path.of(argumentValue(args, index))); index += 2 }
                        "--reference-list" -> {
                            Files.readAllLines(Path.of(argumentValue(args, index)))
                                .filter(String::isNotBlank)
                                .mapTo(references, Path::of)
                            index += 2
                        }
                        "--xaml-header-sources" -> { xamlHeaderSources = Path.of(argumentValue(args, index)); index += 2 }
                        "--xaml-application-items" -> { xamlApplicationItems = Path.of(argumentValue(args, index)); index += 2 }
                        else -> error("Unknown kotlin-winrt authoring scanner argument: ${args[index]}")
                    }
                }
                return CliOptions(
                    metadataIndex = requireNotNull(metadataIndex) { "--metadata-index is required" },
                    output = requireNotNull(output) { "--output is required" },
                    sourceRoots = sourceRoots,
                    xamlDeclarations = xamlDeclarations,
                    xamlHeader = xamlHeader,
                    references = references,
                    xamlHeaderSources = xamlHeaderSources,
                    xamlApplicationItems = xamlApplicationItems,
                    sourceRootOwners = sourceRootOwners,
                    xamlAssemblyName = xamlAssemblyName,
                    xamlPreviewHost = xamlPreviewHost,
                    xamlPreviewRegistrars = xamlPreviewRegistrars,
                    xamlFramework = xamlFramework,
                )
            }

            private fun argumentValue(args: Array<String>, index: Int): String =
                args.getOrNull(index + 1)
                    ?: throw IllegalArgumentException(
                        "kotlin-winrt authoring scanner argument ${args[index]} requires a path value.",
                    )
        }
    }

    private fun sourceSetForPath(path: Path, owners: Map<Path, String>): String? = owners.entries
        .filter { path.toAbsolutePath().normalize().startsWith(it.key) }.maxByOrNull { it.key.nameCount }?.value

    private data class KotlinLightSource(
        val text: String,
        val tree: FlyweightCapableTreeStructure<LighterASTNode>,
    ) {
        val packageName: String =
            tree.root.descendants().firstOrNull { it.tokenType == KtNodeTypes.PACKAGE_DIRECTIVE }
                ?.let(::nodeText)
                ?.substringAfter("package", missingDelimiterValue = "")
                ?.trim()
                .orEmpty()

        val importLines: List<String> =
            Regex("""(?m)^\s*import\s+([^\r\n]+)""")
                .findAll(text)
                .map { match -> match.groupValues[1].trim() }
                .toList()
        val imports = parseImports(importLines)

        fun classes(): List<LighterASTNode> = buildList {
            // Keep the scanner's declaration order even when objects precede classes.
            val objects = mutableListOf<LighterASTNode>()
            for (node in tree.root.descendants()) when (node.tokenType) {
                KtNodeTypes.CLASS -> add(node)
                KtNodeTypes.OBJECT_DECLARATION -> objects += node
            }
            addAll(objects)
        }

        fun xamlTypeResolver(
            applicationNames: Set<String>,
            indexedTypes: Map<String, IndexedWinRTType>,
            applicationEnumNames: Set<String> = emptySet(),
        ): (String) -> WinRTTypeRef {
            fun resolve(raw: String): WinRTTypeRef {
                val nullable = raw.trim().endsWith('?')
                val parsed = WinRTTypeRef.fromDisplayName(raw.trim().removeSuffix("?"))
                val arguments = xamlKotlinTypeArguments(raw).map(::resolve)
                val name = parsed.qualifiedName ?: parsed.typeName
                if (isWinRTVoidTypeName(name.removePrefix("kotlin."))) return WinRTTypeRef.named("System.Void")
                if (parsed.kind == WinRTTypeRefKind.Array || name == "Array" || name == "kotlin.Array") {
                    require(arguments.size == 1) { "XAML property Array requires one element type: $raw" }
                    return WinRTTypeRef.array(arguments.single())
                }
                winRTArrayElementForKotlinType(name)?.let { return WinRTTypeRef.array(WinRTTypeRef.named(it.toKotlinProjectionTypeName())) }
                val primitive = winRTFundamentalTypeForName(name.removePrefix("kotlin."))
                val local = buildList {
                    add(name)
                    imports.explicit[name]?.let(::add)
                    imports.wildcards.forEach { add("$it.$name") }
                    if (packageName.isNotBlank()) add("$packageName.$name")
                }.firstOrNull(applicationNames::contains)
                val indexed = resolveIndexedWinRTType(name, packageName, imports, indexedTypes)
                val collection = winRTCollectionAbiNameForKotlinType(name)
                val metadataName = when {
                    primitive != null -> primitive.toKotlinProjectionTypeName()
                    name == "Any" || name == "kotlin.Any" || name == "System.Object" -> "System.Object"
                    local != null -> local
                    collection != null -> "$collection`${arguments.size}"
                    indexed != null -> indexed.qualifiedName.substringBefore('`') +
                        if (arguments.isEmpty()) "" else "`${arguments.size}"
                    else -> error("XAML property type $raw has no WinRT metadata projection")
                }
                val result = WinRTTypeRef.named(metadataName, arguments)
                val isValue = primitive?.isWinRTValueType == true ||
                    indexed?.isXamlValueType == true || local in applicationEnumNames
                return if (nullable && isValue)
                    WinRTTypeRef.named("Windows.Foundation.IReference`1", listOf(result)) else result
            }
            return ::resolve
        }

        fun xamlApplicationMembers(
            classNode: LighterASTNode,
            applicationNames: Set<String>,
            indexedTypes: Map<String, IndexedWinRTType>,
            applicationEnumNames: Set<String> = emptySet(),
        ): XamlSourceMembers {
            val resolve = xamlTypeResolver(applicationNames, indexedTypes, applicationEnumNames)
            val body = classNode.children().firstOrNull { it.tokenType == KtNodeTypes.CLASS_BODY }
            val companions = body?.children().orEmpty().filter { it.tokenType == KtNodeTypes.OBJECT_DECLARATION &&
                hasModifier(it, KtTokens.COMPANION_KEYWORD) }
            val staticProperties = companions.flatMap { companion ->
                companion.children().firstOrNull { it.tokenType == KtNodeTypes.CLASS_BODY }?.children().orEmpty()
                    .filter { it.tokenType == KtNodeTypes.PROPERTY }
            }
            val privateStaticProperties = companions.filter { hasModifier(it, KtTokens.PRIVATE_KEYWORD, KtTokens.PROTECTED_KEYWORD) }
                .flatMap { companion -> companion.children().firstOrNull { it.tokenType == KtNodeTypes.CLASS_BODY }?.children().orEmpty()
                    .filter { it.tokenType == KtNodeTypes.PROPERTY } }.toSet()
            val dependencyPropertyNames = (staticProperties + if (isObjectDeclaration(classNode))
                body?.children().orEmpty().filter { it.tokenType == KtNodeTypes.PROPERTY } else emptyList()).mapNotNull { property ->
                if (property.children().firstOrNull { it.tokenType == KtNodeTypes.TYPE_REFERENCE }?.let(::nodeText)?.substringAfterLast('.') != "DependencyProperty") null
                else property.descendants().dropWhile { it.tokenType != KtTokens.VAL_KEYWORD && it.tokenType != KtTokens.VAR_KEYWORD }
                    .drop(1).firstOrNull { it.tokenType == KtTokens.IDENTIFIER }?.let(::nodeText)
            }.toSet()
            val constructorProperties = classNode.children().filter { it.tokenType == KtNodeTypes.PRIMARY_CONSTRUCTOR }
                .flatMap { it.descendantsOfType(KtNodeTypes.VALUE_PARAMETER) }
                .filter { it.children().any { child -> child.tokenType == KtTokens.VAL_KEYWORD || child.tokenType == KtTokens.VAR_KEYWORD } }
            val properties = (body?.children().orEmpty().filter { it.tokenType == KtNodeTypes.PROPERTY }
                .map { it to isObjectDeclaration(classNode) } + constructorProperties.map { it to false } + staticProperties.map { it to true })
                .mapNotNull { (property, isStatic) ->
                    val private = hasModifier(property, KtTokens.PRIVATE_KEYWORD, KtTokens.PROTECTED_KEYWORD) || property in privateStaticProperties
                    val typeNode = property.children().firstOrNull {
                        it.tokenType == KtNodeTypes.TYPE_REFERENCE
                    } ?: if (private || isStatic) return@mapNotNull null else error(
                        "Public Kotlin XAML property in ${className(classNode)} requires an explicit type " +
                            "so XamlCompiler pass 1 can resolve it before Kotlin semantic compilation")
                    val name = property.descendants().dropWhile {
                        it.tokenType != KtTokens.VAL_KEYWORD && it.tokenType != KtTokens.VAR_KEYWORD
                    }.drop(1).firstOrNull { it.tokenType == KtTokens.IDENTIFIER }?.let(::nodeText)
                        ?: error("XAML property declaration is missing a name")
                    val setter = property.children().firstOrNull { accessor ->
                        accessor.tokenType == KtNodeTypes.PROPERTY_ACCESSOR &&
                            accessor.children().any { it.tokenType == KtTokens.SET_KEYWORD }
                    }
                    val mutable = property.descendants().any { it.tokenType == KtTokens.VAR_KEYWORD }
                    val rawType = nodeText(typeNode).trim()
                    val resolved = if (private) runCatching { resolve(rawType) }.getOrNull() ?: return@mapNotNull null else resolve(rawType)
                    XamlSourceProperty(WinUIXamlApplicationProperty(name, resolved,
                        isReadOnly = !mutable || setter?.let {
                            hasModifier(it, KtTokens.PRIVATE_KEYWORD, KtTokens.PROTECTED_KEYWORD)
                        } == true, isPublic = !private, isStatic = isStatic,
                        isDependencyProperty = !isStatic && "${name}Property" in dependencyPropertyNames), rawType)
                }
            val contentProperty = xamlStringAnnotation(classNode, "WinUIXamlContentProperty", "name")
            val parser = xamlStringAnnotation(classNode, "WinUIXamlCreateFromString", "methodName")?.let { value ->
                if ('.' !in value) value else {
                    val owner = resolveApplicationTypeName(value.substringBeforeLast('.'), packageName, imports, applicationNames)
                    (owner ?: value.substringBeforeLast('.')) + "." + value.substringAfterLast('.')
                }
            }
            // Match the same add/remove handler convention as projected Kotlin events.
            // Only the schema gets CLR Event rows; the Kotlin connector calls these typed methods.
            val functions = body?.children().orEmpty().filter { it.tokenType == KtNodeTypes.FUN &&
                !hasModifier(it, KtTokens.PRIVATE_KEYWORD, KtTokens.PROTECTED_KEYWORD, KtTokens.OVERRIDE_KEYWORD) }
                .groupBy { function -> function.children().firstOrNull { it.tokenType == KtTokens.IDENTIFIER }?.let(::nodeText) }
            fun handlerType(function: LighterASTNode): String? {
                val parameters = function.children().firstOrNull { it.tokenType == KtNodeTypes.VALUE_PARAMETER_LIST }
                    ?.children().orEmpty().filter { it.tokenType == KtNodeTypes.VALUE_PARAMETER }
                return parameters.singleOrNull()?.children()?.firstOrNull { it.tokenType == KtNodeTypes.TYPE_REFERENCE }?.let(::nodeText)
            }
            val events = functions.keys.filterNotNull().filter { it.startsWith("add") && it.length > 3 && it[3].isUpperCase() }
                .mapNotNull { name ->
                    val add = functions.getValue(name).singleOrNull() ?: return@mapNotNull null
                    val remove = functions["remove${name.removePrefix("add")}"]?.singleOrNull() ?: return@mapNotNull null
                    val raw = handlerType(add) ?: return@mapNotNull null
                    if (raw != handlerType(remove)) return@mapNotNull null
                    val type = runCatching { resolve(raw) }.getOrNull() ?: return@mapNotNull null
                    if (indexedTypes[type.qualifiedName?.substringBefore('`')]?.kind != WinRTTypeKind.Delegate.name) return@mapNotNull null
                    WinUIXamlApplicationEvent(name.removePrefix("add"), type)
                }
            val methods = (listOf(classNode) + companions).flatMap { owner ->
                owner.children().firstOrNull { it.tokenType == KtNodeTypes.CLASS_BODY }?.children().orEmpty()
                    .filter { it.tokenType == KtNodeTypes.FUN &&
                        !hasModifier(it, KtTokens.OVERRIDE_KEYWORD, KtTokens.SUSPEND_KEYWORD) &&
                        it.children().none { child -> child.tokenType == KtNodeTypes.TYPE_PARAMETER_LIST || child.tokenType == KtTokens.DOT } }
                    .mapNotNull { function ->
                        val name = function.children().firstOrNull { it.tokenType == KtTokens.IDENTIFIER }?.let(::nodeText)
                            ?: return@mapNotNull null
                        if (events.any { name == "add${it.name}" || name == "remove${it.name}" }) return@mapNotNull null
                        val parameters = function.children().firstOrNull { it.tokenType == KtNodeTypes.VALUE_PARAMETER_LIST }
                            ?.children().orEmpty().filter { it.tokenType == KtNodeTypes.VALUE_PARAMETER }
                        if (parameters.any { hasModifier(it, KtTokens.VARARG_KEYWORD) }) return@mapNotNull null
                        val rawParameters = parameters.map { parameter ->
                            parameter.children().firstOrNull { it.tokenType == KtNodeTypes.TYPE_REFERENCE }?.let(::nodeText)
                                ?: return@mapNotNull null
                        }
                        val rawReturn = function.children().firstOrNull { it.tokenType == KtNodeTypes.TYPE_REFERENCE }?.let(::nodeText)
                            ?: if (function.children().any { it.tokenType == KtNodeTypes.BLOCK }) "Unit" else return@mapNotNull null
                        runCatching {
                            XamlSourceMethod(WinUIXamlApplicationMethod(name, resolve(rawReturn), rawParameters.map(resolve),
                                isStatic = isObjectDeclaration(owner),
                                isPublic = !hasModifier(function, KtTokens.PRIVATE_KEYWORD, KtTokens.PROTECTED_KEYWORD) &&
                                    !hasModifier(owner, KtTokens.PRIVATE_KEYWORD, KtTokens.PROTECTED_KEYWORD)), rawReturn, rawParameters)
                        }.getOrNull()
                    }
            }
            return XamlSourceMembers(WinUIXamlApplicationTypeMembers(
                properties.map(XamlSourceProperty::metadata), contentProperty, events, methods.map(XamlSourceMethod::metadata), parser), properties, methods)
        }

        private fun xamlStringAnnotation(classNode: LighterASTNode, name: String, argumentName: String): String? {
            val modifier = classNode.children().firstOrNull { it.tokenType == KtNodeTypes.MODIFIER_LIST }?.let(::nodeText).orEmpty()
            val qualified = "io.github.composefluent.winrt.runtime.$name"
            val names = linkedSetOf(qualified)
            imports.explicit.filterValues { it == qualified }.keys.forEach(names::add)
            if (qualified.substringBeforeLast('.') in imports.wildcards || packageName == qualified.substringBeforeLast('.')) names += name
            val annotation = names.firstNotNullOfOrNull { annotationTextForName(modifier, it) } ?: return null
            return annotationStringArgument(annotation, argumentName).ifEmpty {
                annotationPositionalArguments(annotation).firstOrNull().stringLiteralArgument()
            }
        }

        fun isEffectivelyAuthorableClass(classNode: LighterASTNode): Boolean =
            isPublicOrInternalClass(classNode) &&
                classes()
                    .filter { candidate -> candidate !== classNode }
                    .filter { candidate -> candidate.startOffset < classNode.startOffset && candidate.endOffset > classNode.endOffset }
                    .all(::isPublicOrInternalClass)

        fun isEffectivelyPublicClass(classNode: LighterASTNode): Boolean =
            isPublicClass(classNode) &&
                classes()
                    .filter { candidate -> candidate !== classNode }
                    .filter { candidate -> candidate.startOffset < classNode.startOffset && candidate.endOffset > classNode.endOffset }
                    .all(::isPublicClass)

        fun isNestedClass(classNode: LighterASTNode): Boolean =
            classes()
                .filter { candidate -> candidate !== classNode }
                .any { candidate -> candidate.startOffset < classNode.startOffset && candidate.endOffset > classNode.endOffset }

        fun hasTypeParameters(classNode: LighterASTNode): Boolean =
            classNode.children().any { child -> child.tokenType == KtNodeTypes.TYPE_PARAMETER_LIST }

        fun isRuntimeClassDeclaration(classNode: LighterASTNode): Boolean =
            classDeclarationKeyword(classNode) == KtTokens.CLASS_KEYWORD

        fun enumEntries(classNode: LighterASTNode): List<String>? {
            if (!hasModifier(classNode, KtTokens.ENUM_KEYWORD)) return null
            return classNode.children().firstOrNull { it.tokenType == KtNodeTypes.CLASS_BODY }?.children().orEmpty()
                .filter { it.tokenType == KtNodeTypes.ENUM_ENTRY }
                .map { entry -> nodeText(requireNotNull(entry.children().firstOrNull { it.tokenType == KtTokens.IDENTIFIER })) }
        }

        fun isObjectDeclaration(classNode: LighterASTNode): Boolean =
            classDeclarationKeyword(classNode) == KtTokens.OBJECT_KEYWORD

        // XamlUserType.RunInitializer ensures static DP registration before native lookup.
        // Typed object access has the same initialization semantics on JVM and Native.
        fun staticInitializerOwner(classNode: LighterASTNode): String? {
            if (isObjectDeclaration(classNode)) return ""
            val companion = classNode.children().firstOrNull { it.tokenType == KtNodeTypes.CLASS_BODY }?.children().orEmpty()
                .firstOrNull { it.tokenType == KtNodeTypes.OBJECT_DECLARATION && hasModifier(it, KtTokens.COMPANION_KEYWORD) &&
                    !hasModifier(it, KtTokens.PRIVATE_KEYWORD, KtTokens.PROTECTED_KEYWORD) } ?: return null
            return companion.children().firstOrNull { it.tokenType == KtTokens.IDENTIFIER }?.let(::nodeText) ?: "Companion"
        }

        fun isValueClass(classNode: LighterASTNode): Boolean =
            hasModifier(classNode, KtTokens.VALUE_KEYWORD, KtTokens.INLINE_KEYWORD)

        fun hasPublicDefaultActivationConstructor(classNode: LighterASTNode, allowDefaultArguments: Boolean = false): Boolean {
            // CsWinRT Authoring examines this type's InstanceConstructors.
            // Nested classes' constructors do not affect the containing type.
            val constructors = classNode.children().filter { it.tokenType == KtNodeTypes.PRIMARY_CONSTRUCTOR } +
                classNode.children().firstOrNull { it.tokenType == KtNodeTypes.CLASS_BODY }?.children().orEmpty()
                    .filter { it.tokenType == KtNodeTypes.SECONDARY_CONSTRUCTOR }
            if (constructors.isEmpty()) {
                return true
            }
            return constructors.any { constructor ->
                isPublicConstructor(constructor) && constructor.valueParameters().all { parameter ->
                    // XAML application activators call ordinary Kotlin constructors.
                    // Public component ABI authoring still requires zero declared arguments.
                    allowDefaultArguments && parameter.children().any { it.tokenType == KtTokens.EQ }
                }
            }
        }

        fun isUnsealedAuthoredClass(classNode: LighterASTNode): Boolean =
            classDeclarationKeyword(classNode) == KtTokens.CLASS_KEYWORD &&
                hasModifier(classNode, KtTokens.OPEN_KEYWORD, KtTokens.ABSTRACT_KEYWORD, KtTokens.SEALED_KEYWORD)

        fun isAbstractClass(classNode: LighterASTNode): Boolean =
            hasModifier(classNode, KtTokens.ABSTRACT_KEYWORD, KtTokens.SEALED_KEYWORD)

        private fun isPublicConstructor(constructorNode: LighterASTNode): Boolean =
            !hasModifier(constructorNode, KtTokens.PRIVATE_KEYWORD, KtTokens.INTERNAL_KEYWORD, KtTokens.PROTECTED_KEYWORD)

        private fun LighterASTNode.valueParameters(): List<LighterASTNode> =
            children()
                .firstOrNull { child -> child.tokenType == KtNodeTypes.VALUE_PARAMETER_LIST }
                ?.children()
                .orEmpty()
                .filter { child -> child.tokenType == KtNodeTypes.VALUE_PARAMETER }

        fun className(classNode: LighterASTNode): String? {
            var seenDeclarationKeyword = false
            // An unnamed companion has no class-name token. Descending into its
            // body would mistake its first function name for an authored class.
            return classNode.children().firstNotNullOfOrNull { node ->
                when (node.tokenType) {
                    KtTokens.CLASS_KEYWORD,
                    KtTokens.INTERFACE_KEYWORD,
                    KtTokens.OBJECT_KEYWORD,
                    -> {
                        seenDeclarationKeyword = true
                        null
                    }
                    KtTokens.IDENTIFIER -> if (seenDeclarationKeyword) nodeText(node) else null
                    else -> null
                }
            }
        }

        fun superTypeNames(classNode: LighterASTNode): List<String> = superTypes(classNode).map { it.substringBefore('<').trim() }

        fun superTypes(classNode: LighterASTNode): List<String> =
            classNode.children()
                .firstOrNull { child -> child.tokenType == KtNodeTypes.SUPER_TYPE_LIST }
                ?.children()
                .orEmpty()
                .filter { child ->
                    child.tokenType == KtNodeTypes.SUPER_TYPE_ENTRY ||
                        child.tokenType == KtNodeTypes.SUPER_TYPE_CALL_ENTRY ||
                        child.tokenType == KtNodeTypes.DELEGATED_SUPER_TYPE_ENTRY
                }
                .mapNotNull { entry ->
                    entry.descendantsOfType(KtNodeTypes.USER_TYPE)
                        .firstOrNull()
                        ?.let(::nodeText)
                        ?.trim()
                        ?.takeIf(String::isNotBlank)
                }

        fun authoredRuntimeClassAnnotation(
            classNode: LighterASTNode,
            packageName: String,
            imports: KotlinImports,
        ): KotlinWinRTAuthoredRuntimeClassAnnotation {
            val leadingDeclarationText = text.substring(0, classNode.startOffset)
            val modifierText = classNode.children()
                .firstOrNull { child -> child.tokenType == KtNodeTypes.MODIFIER_LIST }
                ?.let(::nodeText)
                .orEmpty()
            val modifierAnnotationText = authoredRuntimeClassAnnotationText(modifierText, packageName, imports)
            val annotationText = modifierAnnotationText
                ?.takeIf { annotation -> annotation.substringAfter('@').contains('(') }
                ?: authoredRuntimeClassAnnotationText(leadingDeclarationText, packageName, imports)
                ?: modifierAnnotationText
                ?: return KotlinWinRTAuthoredRuntimeClassAnnotation()
            val positionalArguments = annotationPositionalArguments(annotationText)
            return KotlinWinRTAuthoredRuntimeClassAnnotation(
                isPresent = true,
                baseClassName = (
                    annotationStringArgument(annotationText, "baseClassName")
                        .takeIf(String::isNotBlank)
                        ?: positionalArguments.getOrNull(0).stringLiteralArgument()
                    ).takeIf(String::isNotBlank),
                interfaceNames = annotationStringArrayArgument(annotationText, "interfaceNames")
                    .ifEmpty { positionalArguments.getOrNull(1).stringArrayArgument() },
                overridableInterfaceNames = annotationStringArrayArgument(annotationText, "overridableInterfaceNames")
                    .ifEmpty { positionalArguments.getOrNull(2).stringArrayArgument() },
                activatableFactoryInterfaceName = annotationStringArgument(annotationText, "activatableFactoryInterfaceName")
                    .takeIf(String::isNotBlank)
                    ?: positionalArguments.getOrNull(3).stringLiteralArgument().takeIf(String::isNotBlank),
                staticFactoryInterfaceNames = annotationStringArrayArgument(annotationText, "staticFactoryInterfaceNames")
                    .ifEmpty { positionalArguments.getOrNull(4).stringArrayArgument() },
            )
        }

        private fun LighterASTNode.children(): List<LighterASTNode> = getChildren(tree)

        private fun isPublicClass(classNode: LighterASTNode): Boolean {
            val modifierList = classNode.children().firstOrNull { child -> child.tokenType == KtNodeTypes.MODIFIER_LIST }
                ?: return true
            return modifierList.descendants().none { node ->
                node.tokenType == KtTokens.PRIVATE_KEYWORD ||
                    node.tokenType == KtTokens.INTERNAL_KEYWORD ||
                    node.tokenType == KtTokens.PROTECTED_KEYWORD
            }
        }

        private fun isPublicOrInternalClass(classNode: LighterASTNode): Boolean {
            val modifierList = classNode.children().firstOrNull { child -> child.tokenType == KtNodeTypes.MODIFIER_LIST }
                ?: return true
            return modifierList.descendants().none { node ->
                node.tokenType == KtTokens.PRIVATE_KEYWORD ||
                    node.tokenType == KtTokens.PROTECTED_KEYWORD
            }
        }

        private fun hasModifier(classNode: LighterASTNode, vararg modifiers: IElementType): Boolean {
            val modifierTypes = modifiers.toSet()
            val modifierList = classNode.children().firstOrNull { child -> child.tokenType == KtNodeTypes.MODIFIER_LIST }
                ?: return false
            return modifierList.descendants().any { node -> node.tokenType in modifierTypes }
        }

        private fun classDeclarationKeyword(classNode: LighterASTNode): IElementType? =
            classNode.descendants()
                .firstOrNull { node ->
                    node.tokenType == KtTokens.CLASS_KEYWORD ||
                        node.tokenType == KtTokens.INTERFACE_KEYWORD ||
                        node.tokenType == KtTokens.OBJECT_KEYWORD
                }
                ?.tokenType

        private fun LighterASTNode.descendants(): Sequence<LighterASTNode> = sequence {
            val pending = ArrayDeque<LighterASTNode>()
            pending.addLast(this@descendants)
            while (pending.isNotEmpty()) {
                val node = pending.removeLast()
                yield(node)
                val children = node.children()
                for (index in children.indices.reversed()) pending.addLast(children[index])
            }
        }

        private fun LighterASTNode.descendantsOfType(type: IElementType): List<LighterASTNode> =
            descendants().filter { node -> node.tokenType == type }.toList()

        private fun nodeText(node: LighterASTNode): String =
            text.substring(node.startOffset, node.endOffset)

        private fun authoredRuntimeClassAnnotationText(
            modifierText: String,
            packageName: String,
            imports: KotlinImports,
        ): String? {
            val acceptedNames = linkedSetOf(
                WINRT_AUTHORED_RUNTIME_CLASS_ANNOTATION,
            )
            imports.explicit
                .filterValues { it == WINRT_AUTHORED_RUNTIME_CLASS_ANNOTATION }
                .keys
                .forEach(acceptedNames::add)
            if (WINRT_AUTHORED_RUNTIME_CLASS_ANNOTATION.substringBeforeLast('.') in imports.wildcards) {
                acceptedNames += "WinRTAuthoredRuntimeClass"
            }
            if (packageName == WINRT_AUTHORED_RUNTIME_CLASS_ANNOTATION.substringBeforeLast('.')) {
                acceptedNames += "WinRTAuthoredRuntimeClass"
            }
            return acceptedNames.firstNotNullOfOrNull { name ->
                annotationTextForName(modifierText, name)
            }
        }

        private fun annotationTextForName(modifierText: String, name: String): String? {
            val match = Regex("""@${Regex.escape(name)}\b""").findAll(modifierText).lastOrNull() ?: return null
            var index = match.range.last + 1
            while (index < modifierText.length && modifierText[index].isWhitespace()) {
                index += 1
            }
            if (modifierText.getOrNull(index) != '(') {
                return modifierText.substring(match.range.first, index)
            }
            var depth = 0
            var inString = false
            var escaped = false
            while (index < modifierText.length) {
                val char = modifierText[index]
                when {
                    escaped -> escaped = false
                    char == '\\' && inString -> escaped = true
                    char == '"' -> inString = !inString
                    !inString && char == '(' -> depth += 1
                    !inString && char == ')' -> {
                        depth -= 1
                        if (depth == 0) {
                            return modifierText.substring(match.range.first, index + 1)
                        }
                    }
                }
                index += 1
            }
            return modifierText.substring(match.range.first)
        }

        private fun annotationStringArgument(annotationText: String, name: String): String =
            Regex("\\b${Regex.escape(name)}\\s*=\\s*\"([^\"]*)\"")
                .find(annotationText)
                ?.groupValues
                ?.get(1)
                .orEmpty()

        private fun annotationStringArrayArgument(annotationText: String, name: String): List<String> {
            val body = Regex("\\b${Regex.escape(name)}\\s*=\\s*\\[([^\\]]*)]")
                .find(annotationText)
                ?.groupValues
                ?.get(1)
                ?: return emptyList()
            return Regex("\"([^\"]*)\"")
                .findAll(body)
                .map { match -> match.groupValues[1] }
                .toList()
        }

        private fun annotationPositionalArguments(annotationText: String): List<String> {
            val body = annotationText.substringAfter('(', missingDelimiterValue = "")
                .substringBeforeLast(')', missingDelimiterValue = "")
                .takeIf(String::isNotBlank)
                ?: return emptyList()
            return splitTopLevelArguments(body)
                .filterNot(::hasTopLevelEquals)
        }

        private fun splitTopLevelArguments(body: String): List<String> {
            val arguments = mutableListOf<String>()
            var start = 0
            var bracketDepth = 0
            var inString = false
            var escaped = false
            body.forEachIndexed { index, char ->
                when {
                    escaped -> escaped = false
                    char == '\\' && inString -> escaped = true
                    char == '"' -> inString = !inString
                    !inString && char == '[' -> bracketDepth += 1
                    !inString && char == ']' -> bracketDepth -= 1
                    !inString && char == ',' && bracketDepth == 0 -> {
                        arguments += body.substring(start, index).trim()
                        start = index + 1
                    }
                }
            }
            arguments += body.substring(start).trim()
            return arguments.filter(String::isNotBlank)
        }

        private fun hasTopLevelEquals(argument: String): Boolean {
            var inString = false
            var escaped = false
            argument.forEach { char ->
                when {
                    escaped -> escaped = false
                    char == '\\' && inString -> escaped = true
                    char == '"' -> inString = !inString
                    !inString && char == '=' -> return true
                }
            }
            return false
        }

        private fun String?.stringLiteralArgument(): String =
            this
                ?.let { Regex("^\\s*\"([^\"]*)\"\\s*$").find(it) }
                ?.groupValues
                ?.get(1)
                .orEmpty()

        private fun String?.stringArrayArgument(): List<String> {
            val body = this
                ?.let { Regex("^\\s*\\[([^\\]]*)]\\s*$").find(it) }
                ?.groupValues
                ?.get(1)
                ?: return emptyList()
            return Regex("\"([^\"]*)\"")
                .findAll(body)
                .map { match -> match.groupValues[1] }
                .toList()
        }
    }
}
