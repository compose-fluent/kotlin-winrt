package io.github.composefluent.winrt.compiler

import org.jetbrains.kotlin.backend.common.extensions.IrGenerationExtension
import org.jetbrains.kotlin.backend.common.extensions.IrPluginContext
import org.jetbrains.kotlin.cli.common.ExitCode
import org.jetbrains.kotlin.cli.jvm.K2JVMCompiler
import org.jetbrains.kotlin.compiler.plugin.CompilerPluginRegistrar
import org.jetbrains.kotlin.compiler.plugin.ExperimentalCompilerApi
import org.jetbrains.kotlin.config.CompilerConfiguration
import org.jetbrains.kotlin.ir.declarations.IrAnonymousInitializer
import org.jetbrains.kotlin.ir.declarations.IrClass
import org.jetbrains.kotlin.ir.declarations.IrConstructor
import org.jetbrains.kotlin.ir.declarations.IrProperty
import org.jetbrains.kotlin.ir.declarations.IrModuleFragment
import org.jetbrains.kotlin.ir.declarations.IrSimpleFunction
import org.jetbrains.kotlin.ir.expressions.IrBlockBody
import org.jetbrains.kotlin.ir.expressions.IrCall
import org.jetbrains.kotlin.ir.expressions.IrFunctionExpression
import org.jetbrains.kotlin.ir.expressions.IrGetObjectValue
import org.jetbrains.kotlin.ir.expressions.IrReturn
import org.jetbrains.kotlin.backend.common.lower.DeclarationIrBuilder
import org.jetbrains.kotlin.ir.builders.irCall
import org.jetbrains.kotlin.ir.builders.irString
import org.jetbrains.kotlin.ir.symbols.UnsafeDuringIrConstructionAPI
import org.jetbrains.kotlin.ir.types.classOrNull
import org.jetbrains.kotlin.ir.types.isAny
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.PrintStream
import java.net.URLClassLoader
import java.nio.file.Files
import java.util.concurrent.Executors
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream

class NativeProjectionRegistrationLoweringTest {
    @Test fun registration_edges_follow_executed_bodies_and_concrete_type_arguments() = exercise(false)

    @Test fun validated_layout_accepts_an_independent_policy_before_the_handle_and_keeps_custom_initializers() =
        exercise(true)

    private fun exercise(withLayout: Boolean) {
        // Exercise the Native IR pass with the JVM backend for fast, observable execution.
        // Actual Native optimized linking is additionally covered by the KMP WinUI fixture.
        val root = Files.createTempDirectory("native-demand-registration").toFile()
        try {
            val plugin = File(root, "test-plugin.jar")
            val classes = File(NativeRegistrationTestRegistrar::class.java.protectionDomain.codeSource.location.toURI())
            JarOutputStream(plugin.outputStream()).use { jar ->
                classes.walkTopDown().filter { it.isFile && it.name.startsWith("NativeRegistrationTestRegistrar") }.forEach {
                    jar.putNextEntry(JarEntry(it.relativeTo(classes).invariantSeparatorsPath))
                    jar.write(it.readBytes()); jar.closeEntry()
                }
                jar.putNextEntry(JarEntry("META-INF/services/org.jetbrains.kotlin.compiler.plugin.CompilerPluginRegistrar"))
                jar.write(NativeRegistrationTestRegistrar::class.java.name.toByteArray()); jar.closeEntry()
            }
            val input = File(root, "Use.kt").apply { writeText("""
                package demand
                const val UNUSED_NAME = "Demand.Unused"
                val registrations = mutableSetOf<String>()
                val registrationCounts = mutableMapOf<String, Int>()
                val typeNames = mutableMapOf<String, kotlin.reflect.KClass<*>>()
                fun mark(name: String) {
                    registrations.add(name)
                    registrationCounts[name] = (registrationCounts[name] ?: 0) + 1
                }
                open class Base
                class Used : Base() { object Metadata { val instance = Used(); fun value() = 1 } }
                enum class Choice { A; object Metadata { val values = Choice.entries } }
                class GenericOnly<T> { object ComposableFactory }
                class NamedOnly { object ActivationFactory { fun acquire() = 1 } }
                class XamlOnly { object Metadata }
                class MetadataOnly { companion object { fun typedCall() = 1 } }
                class RuntimeOwned
                class ConcurrentOnly
                class GetterOnly { object Metadata }
                interface ReceiverContract
                interface GeneratedContract : ReceiverContract { object Metadata }
                open class PreparedBase(token: Unit) : ReceiverBase(Metadata.token), GeneratedContract {
                    var primaryTypeHandle = 0
                    object Metadata { val token = 1 }
                }
                class PreparedDerived : PreparedBase(Unit), ParameterContract {
                    init { primaryTypeHandle = Metadata.TYPE_HANDLE }
                    override fun observe() { check("ParameterContract" in registrations) }
                    fun read() = this.hashCode()
                    fun capture(): () -> Int = { this.hashCode() }
                    object Metadata { val TYPE_HANDLE = 2 }
                }
                interface ParameterContract
                interface RootContract
                interface ChildContract : RootContract
                class LayeredReceiver : ChildContract, ReceiverContract {
                    companion object { const val SLOT = 7 }
                    fun read() = this.hashCode()
                    fun again() = this.hashCode()
                    fun distinct(input: ConcurrentOnly) = this.hashCode() + input.hashCode()
                    inline fun inlineRead() = this.hashCode()
                    fun capture(): () -> Int = { this.hashCode() }
                    inline fun inlineCapture(): () -> Int = { this.hashCode() }
                }
                class AppControl : ChildContract, ReceiverContract {
                    init { this.hashCode() }
                    fun read() = this.hashCode()
                }
                open class ReceiverBase(val token: Int) {
                    init { observe() }
                    open fun observe() {}
                }
                class PreparedReceiver private constructor(token: Unit) : ReceiverBase(Metadata.token), ReceiverContract {
                    constructor() : this(Unit)
                    override fun observe() { check("ReceiverContract" in registrations) }
                    fun read() = this.hashCode()
                    fun argument(value: ParameterContract) = value.hashCode() + this.hashCode()
                    companion object Metadata {
                        val token: Int = 3
                        val nested = PreparedReceiver(Unit)
                    }
                }
                class UnprovenReceiver : ReceiverBase, ReceiverContract {
                    constructor() : super(Metadata.token)
                    constructor(token: Int) : super(token)
                    fun read() = this.hashCode()
                    companion object Metadata { val token: Int = 2 }
                }
                class ConstantReceiver : ReceiverBase(Metadata.token), ReceiverContract {
                    fun read() = this.hashCode()
                    companion object Metadata { const val token = 1 }
                }
                class PrivateReads {
                    private val direct = GetterOnly()
                    private val referenced = GetterOnly()
                    val publicRead = GetterOnly()
                    private val custom get() = direct
                    fun read() = direct
                    fun readReferenced() = referenced
                    fun readCustom() = custom
                    fun escape() = this::referenced
                }
                class Late { object Metadata { init { error("Type identity lookup must not initialize ABI metadata") } } }
                class NameReader {
                    fun type(): kotlin.reflect.KClass<*>? = typeNames[listOf("Demand", "Late").joinToString(".")]
                }
                class Unused
                open class SignatureOnly
                interface Instance { fun read(): Int; fun unusedInstance(): Int; var value: Int }
                open class InstanceBase : Instance {
                    override fun read() = 1
                    override fun unusedInstance() = 0
                    override var value = 1
                }
                class BusinessDerived : InstanceBase() { override fun read() = super.read() }
                class StaticOnly { companion object {
                    fun answer(): Int = 42
                    var setting: Int = 1
                    fun referencedOnly(): Int = 7
                    fun unused(): Int = 0
                } }
                fun unused(): Unused = Unused()
                inline fun <reified T> generic() = T::class.simpleName
                @Suppress("NOTHING_TO_INLINE")
                inline fun inlineUse() = GenericOnly<Int>()
            """.trimIndent()) }
            // Keep callers in a different file: Native registration holders must support
            // cross-file uses and inline bodies without file-private helper references.
            val calls = File(root, "Calls.kt").apply { writeText("""
                package demand
                fun <T : SignatureOnly> signature(value: T): T = value
                fun staticOnly(): Int = StaticOnly.answer()
                fun concurrentUse() = ConcurrentOnly()
                fun constructedElsewhere() = Late()
                fun lookupTypeName(): String? = NameReader().type()?.simpleName ?: NameReader().type()?.simpleName
                private fun sdkDevelopmentMetadata() {
                    StaticOnly.unused()
                    // Native must retain these SDK accessors for live XAML updates.
                }
                fun constructorReference() = ::StaticOnly
                fun buildPrepared() = PreparedReceiver()
                fun factoryReference() = NamedOnly.ActivationFactory.acquire()
                fun factoryObject() = GenericOnly.ComposableFactory
                fun typedMetadata() = io.github.composefluent.winrt.runtime.WinUIXamlTypeDefinition(
                    type = MetadataOnly::class, name = "Demand.MetadataOnly", baseName = "Demand.SignatureOnly",
                    members = listOf(io.github.composefluent.winrt.runtime.WinUIXamlMemberDefinition(
                        name = "Value", typeName = "Demand.GenericOnly", get = { MetadataOnly.typedCall() })))
                fun typedRegistration() = io.github.composefluent.winrt.runtime.Projections.registerAuthoredRuntimeClassType(
                    MetadataOnly::class, "Demand.MetadataOnly", "Demand.SignatureOnly")
                fun xamlStartup() {
                    XamlOnly::class
                    RuntimeOwned::class
                }
                fun instanceReferences(value: Instance): Int {
                    val call = value::read
                    val property = value::value
                    property.set(4)
                    return call() + property.get()
                }
                fun staticReferences(): Int {
                    val function = StaticOnly::referencedOnly
                    val property = StaticOnly::setting
                    property.set(3)
                    return property.get() + function()
                }
                fun run(): Set<String> {
                    sdkDevelopmentMetadata()
                    check(staticOnly() == 42)
                    xamlStartup()
                    Used.Metadata.value()
                    generic<List<GenericOnly<String>>>()
                    inlineUse()
                    generic<List<Choice>>()
                    check(Choice.Metadata.values.size == 1)
                    val name = "Demand.NamedOnly"
                    check(name.isNotEmpty())
                    val reads = PrivateReads()
                    check(reads.read() === reads.readCustom())
                    check(reads.escape().get() === reads.readReferenced())
                    check(reads.publicRead !== reads.read())
                    return registrations.toSet()
                }
            """.trimIndent()) }
            val runtime = File(root, if (withLayout) "LayoutRegistry.kt" else "Registry.kt").apply { writeText("""
                package io.github.composefluent.winrt.runtime
                annotation class WinRTMetadataType(val name: String, val kind: Kind) {
                    enum class Kind { Interface, RuntimeClass }
                }
                class Guid(val text: String) {
                    constructor(low: Long, high: Long, canonical: String) : this(canonical)
                }
                enum class WinRTObjectReferenceMarshalingType { Agile }
                class WinRTTypeHandle(val name: String, val interfaceId: Guid)
                fun acquireInterfaceReference(value: String, iid: Guid) = value + iid.text
                object ComWrappersSupport {
                    var factory: ((String) -> Any)? = null
                    fun registerSealedRuntimeClassFactory(handle: WinRTTypeHandle, wrap: (String) -> Any) {
                        check(handle.name == "Demand.Constructed")
                        check("ReceiverContract" in demand.registrations)
                        demand.mark("sealedFactory")
                    }
                    fun registerInterfaceProjectionFactory(handle: WinRTTypeHandle, wrap: (String) -> Any): Boolean {
                        if (handle.name == "demand.Annotated") {
                            demand.mark("annotatedFactory")
                            return true
                        }
                        if (handle.name == "demand.Sibling") {
                            check(handle.interfaceId.text == "00000002-0000-0000-0000-000000000000")
                            demand.mark("siblingFactory")
                            return true
                        }
                        check(handle.name == "demand.Generated" && handle.interfaceId.text == "00000001-0000-0000-0000-000000000000")
                        check(factory == null)
                        factory = wrap
                        return true
                    }
                }
                class WinUIXamlTypeDefinition(val type: kotlin.reflect.KClass<*>, val name: String,
                    val baseName: String, val members: List<WinUIXamlMemberDefinition>)
                class WinUIXamlMemberDefinition(val name: String, val typeName: String, val get: () -> Any?)
                object Projections {
                    fun registerGeneratedRuntimeClass(type: kotlin.reflect.KClass<*>, handle: WinRTTypeHandle, base: String,
                        defaultType: kotlin.reflect.KClass<*>, name: String, signature: String) {
                        check(handle.name == "Demand." + type.simpleName && defaultType == String::class && base.isEmpty())
                        demand.mark(type.simpleName!!)
                        demand.mark("typed")
                    }
                    fun tryGetDefaultInterfaceTypeForRuntimeClassType(type: kotlin.reflect.KClass<*>): kotlin.reflect.KClass<*>? {
                        check(type.simpleName == "Widget")
                        return sdk.Published.defaultType
                    }
                    fun registerAuthoredRuntimeClassType(type: kotlin.reflect.KClass<*>, name: String,
                        baseName: String? = null) = Unit
                }
                fun registerGeneratedProjectionTypeIndex(type: kotlin.reflect.KClass<*>, name: String,
                    kind: String, base: String, iid: String) {
                    demand.mark(type.simpleName!!)
                    demand.typeNames[name] = type
                }
            """.trimIndent()) }
            val support = File(root, "Bridge.kt").apply { writeText("""
                package io.github.composefluent.winrt.projections.support
                import io.github.composefluent.winrt.runtime.*
                import kotlin.reflect.KClass
                fun registerRuntimeClass_current(type: KClass<*>, handle: WinRTTypeHandle, base: String,
                    defaultType: KClass<*>, name: String, signature: String) {
                    Projections.registerGeneratedRuntimeClass(type, handle, base, defaultType, name, signature)
                }
                private fun Projections.registerGeneratedRuntimeClass(type: KClass<*>) = demand.mark("legacy")
                fun registerRuntimeClass_legacy(type: KClass<*>, handle: WinRTTypeHandle, base: String,
                    defaultType: KClass<*>, name: String, signature: String) {
                    Projections.registerGeneratedRuntimeClass(type)
                }
            """.trimIndent()) }
            val identities = File(root, "Identities.kt").apply { writeText("""
                @file:Suppress("KOTLIN_WINRT_GENERATED")
                package demand
                import io.github.composefluent.winrt.runtime.*
                import io.github.composefluent.winrt.projections.support.*
                open class HandleBase(val handle: WinRTTypeHandle)
                @WinRTMetadataType("Demand.Constructed", WinRTMetadataType.Kind.RuntimeClass)
                class Constructed : HandleBase(Metadata.TYPE_HANDLE), ReceiverContract {
                    fun read() = this.hashCode()
                    companion object Metadata {
                        const val TYPE_NAME = "Demand.Constructed"
                        val DEFAULT_INTERFACE_IID = Guid("00000001-0000-0000-0000-000000000000")
                        val TYPE_HANDLE = WinRTTypeHandle(TYPE_NAME, DEFAULT_INTERFACE_IID)
                        val MARSHALING_TYPE = WinRTObjectReferenceMarshalingType.Agile
                        init {
                            ComWrappersSupport.registerSealedRuntimeClassFactory(TYPE_HANDLE) { it }
                            registerRuntimeClass_current(Constructed::class, TYPE_HANDLE, "", String::class, "I", "{00000001-0000-0000-0000-000000000000}")
                        }
                    }
                }
                fun policy() = Constructed.MARSHALING_TYPE
                @WinRTMetadataType("Demand.Descriptor", WinRTMetadataType.Kind.RuntimeClass)
                class Descriptor {
                    companion object Metadata {
                        const val TYPE_NAME = "Demand.Descriptor"
                        ${if (withLayout) "val MARSHALING_TYPE = WinRTObjectReferenceMarshalingType.Agile" else ""}
                        val DEFAULT_INTERFACE_IID = Guid("00000001-0000-0000-0000-000000000000")
                        val TYPE_HANDLE = WinRTTypeHandle(TYPE_NAME, DEFAULT_INTERFACE_IID)
                        init { registerRuntimeClass_current(Descriptor::class, TYPE_HANDLE, "", String::class, "I", "{00000001-0000-0000-0000-000000000000}") }
                    }
                }
                @WinRTMetadataType("Demand.Legacy", WinRTMetadataType.Kind.RuntimeClass)
                class Legacy {
                    companion object Metadata {
                        val DEFAULT_INTERFACE_IID = Guid("00000001-0000-0000-0000-000000000000")
                        val TYPE_HANDLE = WinRTTypeHandle("Demand.Legacy", DEFAULT_INTERFACE_IID)
                        init { registerRuntimeClass_legacy(Legacy::class, TYPE_HANDLE, "", String::class, "I", "{00000001-0000-0000-0000-000000000000}") }
                    }
                }
                fun descriptorTypes() = listOf(Descriptor::class, Legacy::class)
                @WinRTMetadataType("Demand.Generated", WinRTMetadataType.Kind.Interface)
                interface Generated {
                    companion object Metadata {
                        // The normal call-site pass has already prepared metadata GUIDs before identity lowering.
                        val IID = Guid(1L, 0L, "00000001-0000-0000-0000-000000000000")
                        val TYPE_HANDLE = WinRTTypeHandle("demand.Generated", IID)
                        init { ComWrappersSupport.registerInterfaceProjectionFactory(TYPE_HANDLE) { wrap(it) } }
                        internal fun acquireInterface(value: String, iid: Guid) = acquireInterfaceReference(value, iid)
                        fun wrap(value: String) = value + IID.text
                    }
                }
                fun identityOnly() = Generated::class
                @Suppress("NOTHING_TO_INLINE")
                inline fun inlineIdentity() = Generated::class
                fun localIdentity() = identityOnly()
                fun useDeferred() = Deferred.call()
                fun useDeferredValue() = Deferred
                fun loadForeignObject() = sdk.Published
                fun directHandle() = Generated.TYPE_HANDLE
                fun directIid() = Generated.IID
                fun storedIid() = Generated.TYPE_HANDLE.interfaceId
                fun query() = Generated.acquireInterface("query:", Generated.IID)
                fun computedHandle() = run { mark("computed"); Generated.Metadata }.TYPE_HANDLE
                fun dynamicWrap(): String = ComWrappersSupport.factory!!("wrapped:") as String
                fun external() = sdk.Widget::class
            """.trimIndent()) }
            val sibling = File(root, "Sibling.kt").apply { writeText("""
                @file:Suppress("KOTLIN_WINRT_GENERATED")
                package demand
                import io.github.composefluent.winrt.runtime.*
                @WinRTMetadataType("Demand.Sibling", WinRTMetadataType.Kind.Interface)
                interface Sibling {
                    companion object Metadata {
                        val IID = Guid("00000002-0000-0000-0000-000000000000")
                        val TYPE_HANDLE = WinRTTypeHandle("demand.Sibling", IID)
                        init { ComWrappersSupport.registerInterfaceProjectionFactory(TYPE_HANDLE) { it } }
                    }
                }
                fun siblingHandle() = Sibling.TYPE_HANDLE
                fun otherFileHandle() = Generated.TYPE_HANDLE

                @Target(AnnotationTarget.FIELD)
                annotation class KeepField
                @WinRTMetadataType("Demand.Annotated", WinRTMetadataType.Kind.Interface)
                interface Annotated {
                    companion object Metadata {
                        @field:KeepField val IID = Guid("00000003-0000-0000-0000-000000000000")
                        val TYPE_HANDLE = WinRTTypeHandle("demand.Annotated", IID)
                        init { ComWrappersSupport.registerInterfaceProjectionFactory(TYPE_HANDLE) { it } }
                    }
                }
            """.trimIndent()) }
            val deferred = File(root, "Deferred.kt").apply { writeText("""
                @file:Suppress("${NativeProjectionEvidence.LAZY_OBJECT_MARKER}")
                package demand
                object Deferred {
                    fun call() = sdk.Published
                    fun name() = "Demand.NamedOnly"
                }
            """.trimIndent()) }
            val eager = File(root, "Eager.kt").apply { writeText("""
                @file:Suppress("${NativeProjectionEvidence.LAZY_OBJECT_MARKER}")
                package demand
                object Eager
                val initialized = sdk.Published
            """.trimIndent()) }
            val registrar = File(root, "Registrar.kt").apply { writeText("""
                package demand
                object Registrar {
                    private val token = registerOnce()
                    private fun registerOnce() {}
                }
            """.trimIndent()) }
            val output = File(root, "classes")
            val messages = ByteArrayOutputStream()
            val stdlib = File(Unit::class.java.protectionDomain.codeSource.location.toURI())
            // Compile the producer separately. A consumer cannot emit an internal
            // default interface's class literal, even if its public owner is visible.
            val sdk = File(root, "sdk")
            val streams = File(root, "Streams.kt").apply { writeText("""
                package windows.storage.streams
                interface IBuffer
                class Buffer : IBuffer
                fun ByteArray.toWinRTBuffer() = Buffer()
                fun IBuffer.toByteArray() = byteArrayOf()
                interface IInputStream
                interface IOutputStream
                class InMemoryRandomAccessStream : IInputStream, IOutputStream
                suspend fun IInputStream.readAllBytes(chunkSize: Int = 65536) = ByteArray(chunkSize)
                suspend fun IOutputStream.writeBytes(bytes: ByteArray, flush: Boolean = true) {}
                suspend fun ByteArray.toRandomAccessStream() = InMemoryRandomAccessStream()
            """.trimIndent()) }
            val core = File(root, "Core.kt").apply { writeText("""
                package windows.ui.core
                class CoreDispatcher
                class CoreDispatcherCoroutineDispatcher
                fun CoreDispatcher.asCoroutineDispatcher() = CoreDispatcherCoroutineDispatcher()
            """.trimIndent()) }
            val xaml = File(root, "Xaml.kt").apply { writeText("""
                package windows.ui.xaml
                class FrameworkElement
                class DependencyObject
                class ResourceDictionary
                fun ResourceDictionary.getWinRTOrNull(key: Any) = key
                fun DependencyObject.getValueOrDefault() = 0
                fun nullableDependencyProperty() = Unit
            """.trimIndent()) }
            val controls = File(root, "Controls.kt").apply { writeText("""
                package windows.ui.xaml.controls
                import windows.ui.xaml.FrameworkElement
                var FrameworkElement.gridRow: Int
                    get() = 0
                    set(value) {}
                val String.gridRow: Int get() = 0
            """.trimIndent()) }
            val consumer = File(root, "UseExtensions.kt").apply { writeText("""
                package demand
                import windows.storage.streams.*
                import windows.ui.core.*
                import windows.ui.xaml.*
                import windows.ui.xaml.controls.*
                fun row(element: FrameworkElement) { element.gridRow = 1 }
                fun rowRef() = FrameworkElement::gridRow
                fun unrelated() = "other".gridRow
                fun defaulted(element: DependencyObject) = element.getValueOrDefault()
                fun delegate() = nullableDependencyProperty()
                fun lookup(resources: ResourceDictionary) = resources.getWinRTOrNull("key")
                fun readBuffer(value: IBuffer) = value.toByteArray()
                fun makeBuffer() = ByteArray::toWinRTBuffer
                suspend fun readStream(value: IInputStream) = value.readAllBytes()
                fun writeStream() = IOutputStream::writeBytes
                suspend fun makeStream(bytes: ByteArray) = bytes.toRandomAccessStream()
                fun dispatch(value: CoreDispatcher) = value.asCoroutineDispatcher()
            """.trimIndent()) }
            val producer = File(root, "Sdk.kt").apply { writeText("""
                package sdk
                object Published { var defaultType: kotlin.reflect.KClass<*>? = null }
                internal interface Hidden
                class Widget : Hidden {
                    companion object Metadata {
                        init { Published.defaultType = Hidden::class }
                    }
                }
            """.trimIndent()) }
            val compiled = PrintStream(messages).use { K2JVMCompiler().exec(it,
                "-no-stdlib", "-no-reflect", "-module-name", "producer", "-classpath", stdlib.absolutePath,
                "-d", sdk.absolutePath, producer.absolutePath, streams.absolutePath, core.absolutePath,
                xaml.absolutePath, controls.absolutePath) }
            assertEquals(messages.toString(), ExitCode.OK, compiled)
            val plugins = listOf(plugin.absolutePath, System.getProperty("winrt.test.fullPluginJar"))
            val exit = PrintStream(messages).use { K2JVMCompiler().exec(it,
                "-no-stdlib", "-no-reflect", "-Xverify-ir=error", "-classpath", listOf(stdlib, sdk).joinToString(File.pathSeparator),
                "-Xplugin=${plugins.joinToString(",")}", "-d", output.absolutePath,
                input.absolutePath, calls.absolutePath, runtime.absolutePath, support.absolutePath, identities.absolutePath,
                sibling.absolutePath, deferred.absolutePath, eager.absolutePath, registrar.absolutePath, consumer.absolutePath) }
            assertEquals(messages.toString(), ExitCode.OK, exit)
            // Isolate the generated registry from the real runtime on the test classpath.
            fun isolated() = URLClassLoader(arrayOf(output.toURI().toURL(), sdk.toURI().toURL(), stdlib.toURI().toURL()),
                ClassLoader.getPlatformClassLoader())
            isolated().use { loader ->
                // Simulate an external consumer that references only the public companion.
                // No call in the lowered module may trigger registration on its behalf.
                val metadata = loader.loadClass("demand.Generated").getField("Metadata").get(null)
                val support = loader.loadClass("io.github.composefluent.winrt.runtime.ComWrappersSupport")
                assertNotNull(support.getMethod("getFactory").invoke(support.getField("INSTANCE").get(null)))
                val handle = metadata.javaClass.getMethod("getTYPE_HANDLE").invoke(metadata)
                val iid = metadata.javaClass.getMethod("getIID").invoke(metadata)
                val fixture = loader.loadClass("demand.IdentitiesKt")
                assertSame(handle, fixture.getMethod("directHandle").invoke(null))
                assertSame(iid, fixture.getMethod("storedIid").invoke(null))
            }
            isolated().use { loader ->
                val fixture = loader.loadClass("demand.IdentitiesKt")
                val counts = loader.loadClass("demand.UseKt").getMethod("getRegistrationCounts")
                repeat(2) { fixture.getMethod("identityOnly").invoke(null) }
                val handle = fixture.getMethod("directHandle").invoke(null)
                assertSame(handle, fixture.getMethod("directHandle").invoke(null))
                val iid = fixture.getMethod("storedIid").invoke(null)
                assertSame(iid, fixture.getMethod("directIid").invoke(null))
                assertEquals("query:00000001-0000-0000-0000-000000000000", fixture.getMethod("query").invoke(null))
                assertEquals(mapOf("Generated" to 1), counts.invoke(null))
                assertEquals("wrapped:00000001-0000-0000-0000-000000000000", fixture.getMethod("dynamicWrap").invoke(null))
                assertEquals(mapOf("Generated" to 1, "full" to 1), counts.invoke(null))
                assertSame(handle, fixture.getMethod("computedHandle").invoke(null))
                assertSame(iid, fixture.getMethod("directIid").invoke(null))
                assertEquals(mapOf("Generated" to 1, "full" to 1, "computed" to 1), counts.invoke(null))
                val siblingFile = loader.loadClass("demand.SiblingKt")
                assertSame(handle, siblingFile.getMethod("otherFileHandle").invoke(null))
                assertFalse("siblingFactory" in (counts.invoke(null) as Map<*, *>))
                val other = siblingFile.getMethod("siblingHandle")
                val second = other.invoke(null)
                assertNotSame(handle, second)
                assertSame(second, other.invoke(null))
                assertEquals(1, (counts.invoke(null) as Map<*, *>)["siblingFactory"])
                val annotated = loader.loadClass("demand.Annotated").getField("Metadata")
                repeat(2) { annotated.get(null) }
                assertEquals(1, (counts.invoke(null) as Map<*, *>)["annotatedFactory"])
                repeat(2) { fixture.getMethod("external").invoke(null) }
                assertEquals(1, (counts.invoke(null) as Map<*, *>)["Hidden"])
            }
            isolated().use { loader ->
                val instance = loader.loadClass("demand.Constructed").getConstructor().newInstance()
                repeat(2) { assertEquals(instance.hashCode(), instance.javaClass.getMethod("read").invoke(instance)) }
                val metadata = instance.javaClass.getField("Metadata").get(null)
                assertSame(instance.javaClass.getMethod("getHandle").invoke(instance),
                    metadata.javaClass.getMethod("getTYPE_HANDLE").invoke(metadata))
                val policy = loader.loadClass("demand.IdentitiesKt").getMethod("policy").invoke(null)
                assertEquals("Agile", policy.toString())
                assertSame(policy, metadata.javaClass.getMethod("getMARSHALING_TYPE").invoke(metadata))
                val counts = loader.loadClass("demand.UseKt").getMethod("getRegistrationCounts").invoke(null)
                assertEquals(mapOf("ReceiverContract" to 1, "sealedFactory" to 1, "Constructed" to 1, "typed" to 1), counts)
            }
            isolated().use { loader ->
                val types = loader.loadClass("demand.IdentitiesKt").getMethod("descriptorTypes")
                repeat(2) { types.invoke(null) }
                val counts = loader.loadClass("demand.UseKt").getMethod("getRegistrationCounts").invoke(null)
                assertEquals(mapOf("Descriptor" to 1, "typed" to 1, "Legacy" to 1, "legacy" to 1), counts)
            }
            isolated().use { loader ->
                assertEquals("Demand.Unused", loader.loadClass("demand.UseKt").getField("UNUSED_NAME").get(null))
                val names = loader.loadClass("demand.CallsKt").getMethod("run").invoke(null) as Set<*>
                // Enter directly from outside lowered Kotlin code. The base constructor
                // calls a virtual method during both initial and reentrant construction.
                isolated().use { derived ->
                    derived.loadClass("demand.PreparedDerived").getConstructor().newInstance()
                }
                val prepared = loader.loadClass("demand.PreparedReceiver").getConstructor().newInstance()
                assertNotNull(prepared)
                assertTrue(names.toString(), names.containsAll(listOf("Used", "Base", "GenericOnly", "NamedOnly", "Choice", "XamlOnly")))
                assertFalse("Runtime-owned XAML types need no generated Metadata: $names", "RuntimeOwned" in names)
                assertFalse("An unexecuted body must not eagerly register its types: $names", "Unused" in names)
                assertFalse("Unused registration holders must stay lazy: $names", "ConcurrentOnly" in names)
                val layered = loader.loadClass("demand.LayeredReceiver").getConstructor().newInstance()
                fun counts() = loader.loadClass("demand.UseKt").getMethod("getRegistrationCounts").invoke(null) as Map<*, *>
                val capture = layered.javaClass.getMethod("capture")
                val deferred = capture.invoke(layered)
                assertFalse("RootContract" in counts())
                assertEquals(layered.hashCode(), capture.returnType.getMethod("invoke").invoke(deferred))
                assertEquals(1, counts()["RootContract"])
                for (method in listOf("read", "again", "inlineRead")) {
                    assertEquals(layered.hashCode(), layered.javaClass.getMethod(method).invoke(layered))
                    assertEquals(1, counts()["RootContract"])
                    assertEquals(1, counts()["ChildContract"])
                    assertFalse("ConcurrentOnly" in counts())
                }
                repeat(20) { loader.loadClass("demand.CallsKt").getMethod("run").invoke(null) }
                val concurrentUse = loader.loadClass("demand.CallsKt").getMethod("concurrentUse")
                val workers = Executors.newFixedThreadPool(8)
                try {
                    List(8) { workers.submit { repeat(20) { concurrentUse.invoke(null) } } }.forEach { it.get() }
                } finally {
                    workers.shutdownNow()
                }
                val counts = counts()
                // Runtime2 TypeMapInfo caches one provider per type. In particular, mapped
                // types without Metadata must not redo registration at every executed use.
                assertEquals(1, counts["ConcurrentOnly"])
                assertTrue("Repeated and inline calls must only initialize each type once: $counts",
                    counts.values.all { it == 1 })
                // ABI.System.Type resolves an already discovered type even if its constructor
                // and Metadata have never executed. The Native identity index runs once, and
                // must not initialize the potentially much larger ABI/factory surface.
                assertFalse("Late type registered before any dynamic lookup", "Late" in counts)
                val lookup = loader.loadClass("demand.CallsKt").getMethod("lookupTypeName")
                repeat(20) { assertEquals("Late", lookup.invoke(null)) }
                assertEquals(1, counts["Late"])
            }
        } finally { root.deleteRecursively() }
    }
}

@OptIn(ExperimentalCompilerApi::class, UnsafeDuringIrConstructionAPI::class)
class NativeRegistrationTestRegistrar : CompilerPluginRegistrar() {
    override val supportsK2 = true
    override val pluginId = "native-registration-test"
    override fun ExtensionStorage.registerExtensions(configuration: CompilerConfiguration) {
        IrGenerationExtension.registerExtension(object : IrGenerationExtension {
            override fun generate(moduleFragment: IrModuleFragment, pluginContext: IrPluginContext) {
                val entries = listOf("Base", "Used", "GenericOnly", "NamedOnly", "Unused", "Choice", "SignatureOnly", "StaticOnly", "Instance", "InstanceBase", "XamlOnly", "MetadataOnly", "ConcurrentOnly", "Late", "NameReader", "GetterOnly").map {
                    KotlinWinRTProjectionRegistrarEntry("demand.$it", "Demand.$it", if (it == "Choice") "Enum" else "RuntimeClass", "",
                        if (it in listOf("Used", "Choice", "XamlOnly", "Late", "GetterOnly")) "demand.$it.Metadata" else "", "")
                } + listOf("PreparedBase", "PreparedDerived", "PreparedReceiver", "UnprovenReceiver", "ConstantReceiver", "Descriptor", "Legacy", "Constructed").map {
                    KotlinWinRTProjectionRegistrarEntry("demand.$it", "Demand.$it", "RuntimeClass", "", "demand.$it.Metadata", "")
                } + KotlinWinRTProjectionRegistrarEntry("demand.GeneratedContract", "Demand.GeneratedContract", "Interface", "",
                    "demand.GeneratedContract.Metadata", "") +
                    KotlinWinRTProjectionRegistrarEntry("demand.LayeredReceiver", "Demand.LayeredReceiver", "RuntimeClass", "", "", "") +
                    KotlinWinRTProjectionRegistrarEntry("demand.Generated", "Demand.Generated", "Interface", "", "demand.Generated.Metadata",
                        "00000001-0000-0000-0000-000000000000") +
                    KotlinWinRTProjectionRegistrarEntry("demand.Sibling", "Demand.Sibling", "Interface", "", "demand.Sibling.Metadata",
                        "00000002-0000-0000-0000-000000000000") +
                    KotlinWinRTProjectionRegistrarEntry("demand.Annotated", "Demand.Annotated", "Interface", "", "demand.Annotated.Metadata",
                        "00000003-0000-0000-0000-000000000000") +
                    KotlinWinRTProjectionRegistrarEntry("sdk.Hidden", "Sdk.Hidden", "Interface", "", "", "a11") +
                    KotlinWinRTProjectionRegistrarEntry("sdk.Widget", "Sdk.Widget", "RuntimeClass", "",
                        "sdk.Widget.Metadata", "", "rc(Sdk.Widget;{A11})") +
                    listOf("ReceiverContract", "ParameterContract", "ChildContract", "RootContract").map {
                    KotlinWinRTProjectionRegistrarEntry("demand.$it", "Demand.$it", "Interface", "", "", "")
                }
                val collector = ProjectionUseCollector(entries)
                val evidence = collector.nativeEvidence(moduleFragment)
                val nameBasedTypes = collector.collectNameBasedTypes(moduleFragment, evidence)
                val initial = collector.discover(moduleFragment, nameBasedTypes).usage
                val facts = evidence.finish(incomplete = false)
                check(!facts.provesIdentityOnly(initial))
                check("external-object" in facts.openBoundaries) { facts }
                val local = collector.nativeEvidence(moduleFragment)
                fun source(name: String) = moduleFragment.files.single { it.fileEntry.name.endsWith(name) }
                val extensions = ProjectionUseCollector(listOf(
                    KotlinWinRTProjectionRegistrarEntry("windows.storage.streams.IBuffer",
                        "Windows.Storage.Streams.IBuffer", "Interface", "", "", ""),
                    KotlinWinRTProjectionRegistrarEntry("windows.ui.core.CoreDispatcher",
                        "Windows.UI.Core.CoreDispatcher", "RuntimeClass", "", "", ""),
                    KotlinWinRTProjectionRegistrarEntry("windows.ui.xaml.controls.Grid",
                        "Windows.UI.Xaml.Controls.Grid", "RuntimeClass", "", "", ""),
                    KotlinWinRTProjectionRegistrarEntry("windows.ui.xaml.DependencyObject",
                        "Windows.UI.Xaml.DependencyObject", "RuntimeClass", "", "", ""),
                    KotlinWinRTProjectionRegistrarEntry("windows.ui.xaml.ResourceDictionary",
                        "Windows.UI.Xaml.ResourceDictionary", "RuntimeClass", "", "", ""),
                ))
                fun uses(name: String): ProjectionUsage {
                    val caller = source("UseExtensions.kt").declarations.filterIsInstance<IrSimpleFunction>()
                        .single { it.name.asString() == name }
                    return extensions.discover(caller, emptySet()).usage
                }
                val useBuffer = uses("readBuffer")
                check(useBuffer.instanceMembers.containsAll(listOf(
                    "Windows.Storage.Streams.IBuffer\tlength", "Windows.Storage.Streams.IBuffer\tcapacity",
                )) && useBuffer.constructionTypes.isEmpty()) { useBuffer }
                val make = uses("makeBuffer")
                check("Windows.Storage.Streams.Buffer" in make.constructionTypes) { make }
                val readStream = uses("readStream")
                val write = uses("writeStream")
                val create = uses("makeStream")
                val ns = "Windows.Storage.Streams"
                check(readStream.instanceMembers == useBuffer.instanceMembers +
                    setOf("$ns.IInputStream\treadAsync", "$ns.IInputStream\textension:readAllBytes")) { readStream }
                check(write.instanceMembers == useBuffer.instanceMembers +
                    setOf("$ns.IOutputStream\twriteAsync", "$ns.IOutputStream\tflushAsync",
                        "$ns.IOutputStream\textension:writeBytes")) { write }
                check(readStream.constructionTypes == make.constructionTypes && write.constructionTypes == make.constructionTypes)
                check(create.instanceMembers == write.instanceMembers +
                    setOf("$ns.IRandomAccessStream\tseek", "$ns.InMemoryRandomAccessStream\textension:toRandomAccessStream")) { create }
                check(create.constructionTypes == make.constructionTypes + "$ns.InMemoryRandomAccessStream")
                val dispatch = uses("dispatch")
                check("Windows.UI.Core.CoreDispatcher\trunAsync" in dispatch.instanceMembers) { dispatch }
                val grid = "Windows.UI.Xaml.Controls.Grid"
                for (call in listOf("row", "rowRef")) {
                    val use = uses(call)
                    check(use.staticMembers == setOf("$grid\tgetRow", "$grid\tsetRow")) { use }
                    check(use.instanceMembers == setOf("$grid\textension:gridRow")) { use }
                }
                check(uses("unrelated").roots().isEmpty())
                val obj = "Windows.UI.Xaml.DependencyObject"
                val propertyReads = setOf("$obj\tgetValue", "$obj\textension:getValueOrNull")
                check(uses("defaulted").instanceMembers == propertyReads + "$obj\textension:getValueOrDefault")
                check(uses("delegate").instanceMembers == propertyReads + setOf(
                    "$obj\tsetValue", "$obj\textension:nullableDependencyProperty"))
                val resources = "Windows.UI.Xaml.ResourceDictionary"
                check(uses("lookup").instanceMembers == setOf("$resources\tget", "$resources\textension:getWinRTOrNull"))
                check("Demand.NamedOnly" in collector.collectNameBasedTypes(source("Deferred.kt"), local))
                collector.collectNameBasedTypes(source("Registrar.kt"), local)
                val eager = collector.nativeEvidence(moduleFragment)
                collector.collectNameBasedTypes(source("Eager.kt"), eager)
                check("external-object" in eager.finish(false).openBoundaries)
                for (name in listOf("useDeferred", "useDeferredValue")) {
                    val use = collector.nativeEvidence(moduleFragment)
                    val method = moduleFragment.files.flatMap { it.declarations }.filterIsInstance<IrSimpleFunction>()
                        .single { it.name.asString() == name }
                    collector.collectNameBasedTypes(method, use)
                    check("external-object" in use.finish(false).openBoundaries) { use.finish(false) }
                }
                val identityUses = moduleFragment.files.flatMap { it.declarations }.filterIsInstance<IrSimpleFunction>()
                    .filter { it.name.asString() in setOf("identityOnly", "localIdentity") }
                    .map { collector.discover(it, collector.collectNameBasedTypes(it, local)).usage }
                check(identityUses.size == 2 && local.finish(false).provesIdentityOnly(ProjectionUsage.merge(identityUses))) {
                    local.finish(false)
                }
                check("Demand.Generated" in facts.classLiterals && "Demand.Used" in facts.projectedValues) { facts }
                check(facts.calls.any { it.startsWith("Demand.Instance#read") }) { facts.calls }
                check(facts.calls.any { it.startsWith("Demand.StaticOnly#static.") }) { facts.calls }
                check("Demand.StaticOnly\tunused" in initial.staticMembers)
                val demand = initial.types
                check(demand.containsAll(listOf("Demand.SignatureOnly", "Demand.StaticOnly", "Demand.GenericOnly", "Demand.Base"))) {
                    "Semantic demand omitted signature, companion, generic or base uses: $demand"
                }
                // CsWinRT Discover runs before Emit. Simulate the ABI identity constant
                // introduced by Kotlin call-site lowering after discovery, while retaining
                // actual typed member edges from the resulting executable bodies.
                val caller = moduleFragment.files.flatMap { it.declarations }.filterIsInstance<IrSimpleFunction>()
                    .single { it.name.asString() == "staticOnly" }
                (caller.body as IrBlockBody).statements.add(0,
                    DeclarationIrBuilder(pluginContext, caller.symbol).irString("Demand.Used"))
                check("Demand.Used" in collector.collectNameBasedTypes(moduleFragment))
                val usage = collector.discover(moduleFragment, nameBasedTypes).usage
                val members = usage.staticMembers
                check("Demand.Used\t*" !in members) { "Lowering metadata must not become name-based demand: $members" }
                check("Demand.StaticOnly\tanswer" in members) { "Static member demand missing: $members" }
                check("Demand.StaticOnly\tsetting" in members && "Demand.StaticOnly\treferencedOnly" in members) {
                    "Callable/property references must retain their member family: $members"
                }
                check("Demand.StaticOnly\tunused" in members) { "Development accessors must retain their SDK member demand: $members" }
                check("Demand.MetadataOnly\ttypedCall" in members) { "Typed metadata callbacks must still be scanned: $members" }
                check(listOf("Demand.MetadataOnly\t*", "Demand.SignatureOnly\t*", "Demand.GenericOnly\t*").none { it in members }) {
                    "Typed metadata labels must not root every static member: $members"
                }
                check("Demand.NamedOnly\t*" in members) { "Ordinary name-based uses must stay conservative: $members" }
                val instances = usage.instanceMembers
                val exposed = usage.exposedTypes
                check("Demand.Used\t*" !in instances) { "Lowering metadata must not root the instance surface: $instances" }
                check(instances.containsAll(listOf("Demand.Instance\tread", "Demand.Instance\tvalue"))) { "$instances" }
                check("Demand.Instance\tunusedInstance" !in instances) { "Unused declarations are not calls: $instances" }
                check(listOf("Demand.MetadataOnly\t*", "Demand.SignatureOnly\t*", "Demand.GenericOnly\t*").none { it in instances }) {
                    "Typed metadata labels must not root every instance member: $instances"
                }
                check("Demand.NamedOnly\t*" in instances) { "Ordinary dynamic names must retain their instance surface: $instances" }
                check(exposed.containsAll(listOf("Demand.Instance", "Demand.InstanceBase"))) { "Inbound inheritance missing: $exposed" }
                val constructed = usage.constructionTypes
                check("Demand.Used" in constructed && "Demand.InstanceBase" in constructed) { "$constructed" }
                check("Demand.StaticOnly" in constructed && "Demand.NamedOnly" in constructed) { "Constructor/factory references missing: $constructed" }
                check("Demand.GenericOnly" in constructed) { "Factory object references must retain factories: $constructed" }
                check("Demand.SignatureOnly" !in constructed) { "Ordinary type-only uses must not construct: $constructed" }
                check("Demand.XamlOnly" !in constructed) { "XAML type identity must not retain activation factories: $constructed" }
                val lookups = mutableListOf<List<String>>()
                val layouts = if (moduleFragment.files.any { it.fileEntry.name.endsWith("LayoutRegistry.kt") }) {
                    fun entry(name: String) = entries.single { it.kotlinClassName == "demand.$name" }
                    val iid = "00000001-0000-0000-0000-000000000000"
                    listOf(
                        NativeProjectionIdentityLayout(entry("Generated"), NativeProjectionIdentityLayout.Factory.Interface, iid),
                        NativeProjectionIdentityLayout(entry("Sibling"), NativeProjectionIdentityLayout.Factory.Interface,
                            "00000002-0000-0000-0000-000000000000"),
                        NativeProjectionIdentityLayout(entry("Annotated"), NativeProjectionIdentityLayout.Factory.Interface,
                            "00000003-0000-0000-0000-000000000000"),
                        NativeProjectionIdentityLayout(entry("Descriptor"), NativeProjectionIdentityLayout.Factory.None,
                            iid, "I", "kotlin.String", "{$iid}", "Agile"),
                        NativeProjectionIdentityLayout(entry("Constructed"), NativeProjectionIdentityLayout.Factory.SealedRuntimeClass,
                            iid, "I", "kotlin.String", "{$iid}", "Agile"),
                        NativeProjectionIdentityLayout(entry("Legacy"), NativeProjectionIdentityLayout.Factory.None,
                            iid, "I", "kotlin.String", "{$iid}"),
                    ).associateBy { it.entry.kotlinClassName }
                } else null
                lowerNativeProjectionRegistrations(moduleFragment, pluginContext, entries,
                    onTypeNameLookup = { lookups.add(it.split('\t')) }, identityLayouts = layouts)
                check(lookups.size == 2 && lookups.map { it[1] }.distinct().size == 2) { lookups }
                check(lookups.all { row ->
                    row.size == 6 && row[0] == "Calls.kt" && row[2] == "lookupTypeName" &&
                        row[3] == "demand.NameReader.type" && row[4] == "module" && row[5].toInt() > 0
                } && lookups.map { it.last() }.distinct().size == 1) { lookups }
                // The benchmark C++/WinRT consume_ shim uses its receiver without
                // a type lookup. Only a proven constructor path can cover that edge.
                val classes = moduleFragment.files.flatMap { it.declarations }.filterIsInstance<IrClass>()
                    .associateBy { it.name.asString() }
                val holders = listOf("Generated", "Sibling").map { classes.getValue("WinRTId\$$it") }
                val storage = holders.first().superTypes.single()
                check(!storage.isAny() && holders.last().superTypes.single() == storage) {
                    "Identical handle layouts must share storage code across files"
                }
                val sharedFields = storage.classOrNull!!.owner.declarations.filterIsInstance<IrProperty>()
                check(sharedFields.map { it.name.asString() } == listOf("TYPE_HANDLE"))
                val companion = classes.getValue("Generated").declarations.filterIsInstance<IrClass>().single { it.isCompanion }
                check(companion.declarations.none { it is IrAnonymousInitializer })
                fun identityAccess(name: String) = (moduleFragment.files.flatMap { it.declarations }
                    .filterIsInstance<IrSimpleFunction>().single { it.name.asString() == name }.body as IrBlockBody)
                    .statements.filterIsInstance<IrGetObjectValue>().single().symbol
                check(identityAccess("identityOnly") == holders.first().symbol)
                check(identityAccess("inlineIdentity") == companion.symbol) {
                    "Inline consumers must see the same metadata singleton in reference and implementation KLIBs"
                }
                val identityProperties = companion.declarations.filterIsInstance<IrProperty>()
                check(identityProperties.map { it.name.asString() } == listOf("IID", "TYPE_HANDLE"))
                check(identityProperties.all { it.backingField == null && it.getter != null })
                // A field annotation is observable even when its getter is a plain read.
                check("WinRTId\$Annotated" !in classes)
                val annotated = classes.getValue("Annotated").declarations.filterIsInstance<IrClass>().single { it.isCompanion }
                check(annotated.declarations.filterIsInstance<IrProperty>().single { it.name.asString() == "IID" }
                    .backingField!!.annotations.isNotEmpty())
                val withPolicy = classes.getValue("WinRTId\$Constructed").superTypes.single()
                check(withPolicy != storage && withPolicy.classOrNull!!.owner.declarations.filterIsInstance<IrProperty>()
                    .map { it.name.asString() } == listOf("TYPE_HANDLE", "MARSHALING_TYPE"))
                fun roots(owner: String, method: String) = (classes.getValue(owner).declarations
                    .filterIsInstance<IrSimpleFunction>().single { it.name.asString() == method }.body as IrBlockBody)
                    .statements.filterIsInstance<IrGetObjectValue>().map { it.symbol }
                val inherited = roots("ConstantReceiver", "read").single()
                check(roots("UnprovenReceiver", "read").single() == inherited)
                check(roots("PreparedReceiver", "read").isEmpty())
                check(roots("PreparedDerived", "read").isEmpty())
                check(roots("PreparedDerived", "observe").isEmpty())
                val capture = classes.getValue("PreparedDerived").declarations.filterIsInstance<IrSimpleFunction>()
                    .single { it.name.asString() == "capture" }.body as IrBlockBody
                val lambda = (capture.statements.single() as IrReturn).value as IrFunctionExpression
                check((lambda.function.body as IrBlockBody).statements.single() is IrReturn)
                check(roots("Constructed", "read").isEmpty()) { "The identity constructor must cover the receiver interface" }
                val layered = classes.getValue("LayeredReceiver").declarations.filterIsInstance<IrSimpleFunction>()
                fun shared(method: String) = ((layered.single { it.name.asString() == method }.body as IrBlockBody)
                    .statements.first() as IrCall).symbol.owner
                val helper = shared("read")
                check(helper == shared("again"))
                fun closure(name: String): IrBlockBody {
                    val factory = layered.single { it.name.asString() == name }.body as IrBlockBody
                    val returned = factory.statements.single() as IrReturn
                    return (returned.value as IrFunctionExpression).function.body as IrBlockBody
                }
                check((closure("capture").statements.first() as IrCall).symbol == helper.symbol)
                val authored = classes.getValue("AppControl").declarations
                val initializer = authored.filterIsInstance<IrAnonymousInitializer>().single()
                val authoredRead = authored.filterIsInstance<IrSimpleFunction>().single { it.name.asString() == "read" }
                check(((authoredRead.body as IrBlockBody).statements.first() as IrCall).symbol == helper.symbol)
                val constants = classes.getValue("LayeredReceiver").declarations.filterIsInstance<IrClass>().single()
                val slot = constants.declarations.filterIsInstance<IrProperty>().single { it.name.asString() == "SLOT" }
                check((slot.getter!!.body as IrBlockBody).statements.single() is IrReturn)
                val accesses = (helper.body as IrBlockBody).statements.filterIsInstance<IrGetObjectValue>().map { it.symbol }
                check(accesses.size == 3 && accesses == roots("LayeredReceiver", "inlineRead"))
                check(initializer.body.statements.filterIsInstance<IrGetObjectValue>().map { it.symbol } == accesses)
                check(closure("inlineCapture").statements.filterIsInstance<IrGetObjectValue>().map { it.symbol } == accesses)
                check(roots("LayeredReceiver", "distinct").size == 4)
                val parameter = roots("PreparedReceiver", "argument").single()
                check(parameter != inherited)
                val metadata = classes.getValue("PreparedReceiver").declarations.filterIsInstance<IrClass>()
                    .single { it.name.asString() == "Metadata" }
                val init = metadata.declarations.filterIsInstance<IrConstructor>().single()
                check(((init.body as IrBlockBody).statements[1] as IrGetObjectValue).symbol == inherited)
                val factory = moduleFragment.files.flatMap { it.declarations }.filterIsInstance<IrSimpleFunction>()
                    .single { it.name.asString() == "buildPrepared" }
                check((factory.body as IrBlockBody).statements.filterIsInstance<IrGetObjectValue>().single().symbol == metadata.symbol)
                // C++/WinRT reads these fields directly. A Native private default getter
                // must not retain metadata GC roots already established by every caller;
                // public/custom getters and escaping property references keep their edges.
                val reads = moduleFragment.files.flatMap { it.declarations }.filterIsInstance<IrClass>()
                    .single { it.name.asString() == "PrivateReads" }
                val properties = reads.declarations.filterIsInstance<IrProperty>().associateBy { it.name.asString() }
                val direct = properties.getValue("direct").getter!!.body as IrBlockBody
                check(direct.statements.singleOrNull() is IrReturn) { "A covered field read retained registration work" }
                for (name in listOf("referenced", "publicRead", "custom")) {
                    val body = properties.getValue(name).getter!!.body as IrBlockBody
                    check(body.statements.first() is IrGetObjectValue) { "Unproven getter lost registration: $name" }
                }
                val read = reads.declarations.filterIsInstance<IrSimpleFunction>().single { it.name.asString() == "read" }
                check((read.body as IrBlockBody).statements.first() is IrGetObjectValue) {
                    "The dominating caller must retain the metadata dependency"
                }
                val full = classes.getValue("Generated").declarations.filterIsInstance<IrClass>().single()
                    .declarations.filterIsInstance<IrConstructor>().single()
                val mark = moduleFragment.files.flatMap { it.declarations }.filterIsInstance<IrSimpleFunction>()
                    .single { it.name.asString() == "mark" }
                val builder = DeclarationIrBuilder(pluginContext, full.symbol)
                (full.body as IrBlockBody).statements.add(1, builder.irCall(mark.symbol).apply {
                    arguments[0] = builder.irString("full")
                })
            }
        })
    }
}
