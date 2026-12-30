package io.github.composefluent.winrt.compiler

import io.github.composefluent.winrt.runtime.ComObjectReference
import io.github.composefluent.winrt.runtime.Guid
import org.jetbrains.kotlin.cli.common.ExitCode
import org.jetbrains.kotlin.cli.jvm.K2JVMCompiler
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.jetbrains.org.objectweb.asm.ClassReader
import org.jetbrains.org.objectweb.asm.Opcodes
import org.jetbrains.org.objectweb.asm.tree.ClassNode
import org.jetbrains.org.objectweb.asm.tree.MethodInsnNode
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.PrintStream
import java.nio.file.Files

class CallSiteCompilationBoundaryTest {
    @Test
    fun separately_compiled_projected_interface_uses_one_volatile_owner_slot() = inDirectory { root ->
        val library = compile(root, "projected", """
            package boundary.projected
            import io.github.composefluent.winrt.runtime.WinRTProjectedInterface
            @WinRTProjectedInterface interface Events
        """.trimIndent())
        val consumer = compile(root, "managed", """
            package boundary.consumer
            class ManagedEvents : boundary.projected.Events
        """.trimIndent(), library)
        val node = ClassNode().apply {
            ClassReader(File(consumer, "boundary/consumer/ManagedEvents.class").readBytes()).accept(this, 0)
        }
        val field = node.fields.single { it.name == "__kotlinWinRTManagedProjectionBinding" }
        assertTrue(field.access and Opcodes.ACC_VOLATILE != 0)
        assertTrue(field.access and Opcodes.ACC_PRIVATE != 0)
        assertTrue(node.methods.single { it.name == "<init>" }.instructions.none { it.opcode == Opcodes.NEW })
        val handle = node.fields.single { it.name == "__kotlinWinRTManagedBindingHandle" }
        val flags = Opcodes.ACC_PRIVATE or Opcodes.ACC_STATIC or Opcodes.ACC_FINAL
        assertEquals(flags, handle.access and flags)
        assertEquals(1, node.fields.count { it.access and Opcodes.ACC_STATIC == 0 })
        val cas = node.methods.single { it.name == "winRTCompareAndSetManagedProjectionBinding" }
        assertTrue(cas.instructions.any { it.opcode == Opcodes.GETSTATIC })
        assertTrue(cas.instructions.none { it.opcode == Opcodes.MONITORENTER })
        val read = node.methods.single { it.name == "winRTReadManagedProjectionBinding" }
        assertEquals(listOf(Opcodes.ALOAD, Opcodes.GETFIELD, Opcodes.ARETURN),
            read.instructions.map { it.opcode }.filter { it >= 0 })
    }

    @Test
    fun scoped_activation_requires_exact_binary_factory_and_dispatch_contracts() = inDirectory { root ->
        val library = compile(root, "activation", """
            package boundary.activation
            import io.github.composefluent.winrt.runtime.*
            @WinRTMetadataType("Test.Value", WinRTMetadataType.Kind.RuntimeClass)
            @WinRTAbiContract("activation", factory = "ActivationFactory", iidLow = 11, iidHigh = 22)
            class Value private constructor(ref: IInspectableReference?) : WinRTObjectBase<IInspectableReference>(ref, null) {
                constructor() : this(null)
                @WinRTAbiContract("factoryConstructor", 7, factory = "createRaw")
                constructor(text: String) : this(null)
                object ActivationFactory {
                    @PublishedApi internal fun __winrtDirectFactory(): IUnknownReference = TODO()
                    @PublishedApi @WinRTAbiContract("rawFactory", 7)
                    internal fun createRaw(text: String): RawAddress = TODO()
                }
            }
            interface Sink {
                @WinRTAbiContract("default", 6, input = "inspectable")
                fun put(value: Any?)
            }
            @WinRTMetadataType("Test.Open", WinRTMetadataType.Kind.RuntimeClass)
            open class Open(ref: IInspectableReference) : WinRTObjectBase<IInspectableReference>(ref, null), Sink {
                @WinRTAbiContract("default", 6, input = "inspectable")
                override fun put(value: Any?) {}
                @WinRTAbiContract("default", 9, input = "typeName")
                fun type(value: kotlin.reflect.KClass<*>?) {}
            }
            @WinRTMetadataType("Test.Target", WinRTMetadataType.Kind.RuntimeClass)
            class Target(ref: IInspectableReference) : WinRTObjectBase<IInspectableReference>(ref, null) {
                @WinRTAbiContract("default", 6, input = "inspectable")
                fun put(value: Any?) {}
                @WinRTAbiContract("default", 7, input = "interface", iidLow = 11, iidHigh = 22)
                fun typed(value: Value) {}
                @WinRTAbiContract("default", 8, input = "interface", iidLow = 11, iidHigh = 23)
                fun other(value: Value) {}
                @WinRTAbiContract("default", 9, input = "typeName")
                fun type(value: kotlin.reflect.KClass<*>?) {}
                @set:WinRTAbiContract("default", 10, input = "typeName")
                var newType: kotlin.reflect.KClass<*>? = null
            }
        """.trimIndent())
        val consumer = compile(root, "scoped", """
            package boundary.consumer
            import boundary.activation.*
            import boundary.activation.Target
            fun literal(t: Target) = t.type(Int::class)
            fun setter(t: Target) { t.newType = Target::class }
            fun dynamic(t: Target, value: kotlin.reflect.KClass<*>?) = t.type(value)
            fun runtime(t: Target, obj: Any) = t.type(obj::class)
            fun nothing(t: Target) = t.type(Nothing::class)
            fun openType(t: Open) = t.type(String::class)
            fun plain(t: Target) = t.put(Value())
            fun typed(t: Target) = t.typed(Value())
            fun text(t: Target) = t.typed(Value("test"))
            fun wrong(t: Target) = t.other(Value())
            fun named(t: Target) { val v = Value(); t.put(v) }
            fun viaOpen(t: Open) = t.put(Value())
            fun viaInterface(t: Sink) = t.put(Value())
        """.trimIndent(), library)
        val node = ClassNode().apply {
            ClassReader(File(consumer, "boundary/consumer/ScopedKt.class").readBytes()).accept(this, 0)
        }
        fun calls(name: String) = node.methods.single { it.name == name }.instructions.toArray()
            .filterIsInstance<MethodInsnNode>().map { it.name.substringBefore('-') }
        for (name in listOf("literal", "setter")) {
            val code = calls(name)
            assertTrue(code.toString(), "winRTInvokeObjectJavaTypeNameSetter" in code && "getOrCreateKotlinClass" !in code)
        }
        for (name in listOf("dynamic", "runtime", "nothing", "openType")) {
            assertTrue(name, "type" in calls(name) && "winRTInvokeObjectJavaTypeNameSetter" !in calls(name))
        }
        for ((name, activation) in mapOf("plain" to "winRTActivateRawInspectable",
            "typed" to "winRTActivateRawDefaultInterface", "text" to "createRaw")) {
            val code = calls(name)
            assertTrue(code.toString(), activation in code && "winRTInvokeObjectRawPointerSetter" in code)
            assertTrue(code.toString(), "<init>" !in code && code.count { it == "winRTReleaseActivation" } == 2)
            assertTrue(node.methods.single { it.name == name }.tryCatchBlocks.any { it.type == null })
        }
        for (name in listOf("wrong", "named", "viaOpen", "viaInterface")) {
            assertTrue(name, "<init>" in calls(name) && "winRTReleaseActivation" !in calls(name))
        }
    }

    @Test
    fun published_factory_keeps_the_owned_result_unboxed_through_inline_run() = inDirectory { root ->
        val output = compile(root, "factory", """
            package boundary.factory
            import io.github.composefluent.winrt.runtime.*
            @OptIn(InternalWinRTApi::class)
            @WinRTMetadataType("Test.Widget", WinRTMetadataType.Kind.RuntimeClass)
            class Widget private constructor(
                ref: IInspectableReference?, __winrtRegisterIdentity: Boolean, __winrtBits: Long = 0L,
                canonical: Boolean = false, factory: ActivationFactoryReference? = null
            ) : WinRTObjectBase<IInspectableReference>(ref, WinRTTypeHandle("Test.Widget", IID.IInspectable),
                __winrtBits, canonical, factory) {
                init { if (__winrtRegisterIdentity) ComWrappersSupport.registerFusedRuntimeClassWrapper(this) }
                constructor(bits: Long) : this(ActivationFactory.create(bits), true)
                object ActivationFactory {
                    fun create(bits: Long) = kotlin.run {
                        val result = InspectableReference(RawComPtr(bits), IID.IInspectable,
                            WinRTObjectReferenceMarshalingType.Agile)
                        result
                    }
                }
            }
        """.trimIndent())
        val node = ClassNode().apply {
            ClassReader(File(output, "boundary/factory/Widget\$ActivationFactory.class").readBytes()).accept(this, 0)
        }
        val publish = node.methods.single { it.name == "__winrtPublish_create" }
        assertEquals("(J)J", publish.desc)
        val calls = publish.instructions.toArray().filterIsInstance<MethodInsnNode>()
        assertTrue(calls.any { it.name.startsWith("winRTAdoptFusedAgile") })
        assertTrue(calls.none { it.name == "valueOf" || it.owner.endsWith("/InspectableReference") })
    }

    @Test
    fun default_call_uses_the_object_lease_from_a_separately_compiled_runtime() = inDirectory { root ->
        val consumer = compile(root, "fused", """
            package boundary.fused
            import io.github.composefluent.winrt.runtime.*
            @WinRTProjectionCallSite
            fun read(receiver: WinRTObjectBase<*>, slot: Int): Int = TODO()
            @WinRTProjectionCallSite
            fun write(receiver: WinRTObjectBase<*>, slot: Int, value: Int): Unit = TODO()
            @WinRTProjectionCallSite
            fun writeLong(receiver: WinRTObjectBase<*>, slot: Int, value: Long): Unit = TODO()
            @WinRTProjectionCallSite
            fun invokeVoid(receiver: WinRTObjectBase<*>, slot: Int): Unit = TODO()
        """.trimIndent(), fullPlugin = true)
        val node = ClassNode().apply {
            ClassReader(File(consumer, "boundary/fused/FusedKt.class").readBytes()).accept(this, 0)
        }
        fun callsIn(name: String) = node.methods.single { it.name == name }.instructions.toArray()
            .filterIsInstance<MethodInsnNode>().map { it.name.substringBefore('-') }
        for ((name, helper) in mapOf(
            "read" to "winRTJvmReadPacked32",
            "write" to "winRTJvmWriteI32",
            "invokeVoid" to "winRTJvmInvokeNoArgs",
        )) {
            val fused = callsIn(name)
            assertTrue(fused.toString(), fused.count { it == helper } == 1)
            assertTrue(fused.toString(), fused.none { it == "beginObjectCallJvm" || it == "endObjectCallJvm" })
        }
        val calls = callsIn("writeLong")
        assertTrue(calls.toString(), "winRTJvmInvokeI64" in calls)
        assertTrue(calls.toString(), "beginObjectCallJvm" in calls)
        assertTrue(calls.toString(), "pointerForActiveObjectCallJvm" in calls)
        assertTrue(calls.toString(), "endObjectCallJvm" in calls)
        assertTrue(calls.toString(), "beginFusedEmbeddedCall" !in calls)
    }

    @Test
    fun event_operators_and_direct_calls_share_one_descriptor_per_closed_shape() = inDirectory { root ->
        val consumer = compile(root, "events", """
            package boundary.events
            import io.github.composefluent.winrt.runtime.*
            import windows.foundation.*
            suspend fun consume(event: WinRTEvent<EventHandler<Int>>, typed: WinRTEvent<TypedEventHandler<Any?, Int>>) {
                event += { _, _ -> }
                typed += { _, _ -> }
                event.subscribe { _, _ -> }.close()
                typed.subscribe { _, _ -> }.close()
                event.asFlow()
                typed.asFlow()
                event.awaitOnce()
                typed.awaitOnce()
            }
        """.trimIndent(), fullPlugin = true)
        val node = ClassNode().apply {
            ClassReader(File(consumer, "boundary/events/EventsKt.class").readBytes()).accept(this, 0)
        }
        val calls = node.methods.flatMap { it.instructions.toArray().filterIsInstance<MethodInsnNode>() }
        for (type in listOf("EventHandler", "TypedEventHandler")) {
            assertEquals(2, calls.count { it.name == "adaptWinRT$type" })
            assertEquals(2, calls.count { it.name == "winRT${type}Factory" })
        }
        assertEquals(2, calls.count { it.name == "createWinRTTypedDelegateDescriptor" })
    }

    @Test
    fun direct_wait_without_a_source_sam_still_emits_the_projected_type_handle() = inDirectory { root ->
        val consumer = compile(root, "wait", """
            package boundary.wait
            import io.github.composefluent.winrt.runtime.*
            import windows.foundation.EventHandler
            @WindowsRuntimeType(guidSignature = "rc(Sample.Widget;{11111111-2222-3333-4444-555555555555})")
            class Widget {
                object Metadata {
                    val TYPE_HANDLE = WinRTTypeHandle("Sample.Widget", Guid("11111111-2222-3333-4444-555555555555"))
                }
            }
            suspend fun receive(event: WinRTEvent<EventHandler<Widget?>>): Widget? = event.awaitOnce()
        """.trimIndent())
        val node = ClassNode().apply {
            ClassReader(File(consumer, "boundary/wait/WaitKt.class").readBytes()).accept(this, 0)
        }
        val calls = node.methods.flatMap { it.instructions.toArray().filterIsInstance<MethodInsnNode>() }
        assertEquals(1, calls.count { it.name == "winRTEventHandlerFactory" })
        assertEquals(1, calls.count { it.owner == "boundary/wait/Widget\$Metadata" && it.name == "getTYPE_HANDLE" })
    }

    @Test
    fun generic_event_sam_reads_runtime_class_signatures_from_dependency_annotations() = inDirectory { root ->
        // CsWinRT GuidGenerator.GetSignature includes the declared runtime class's default IID.
        // A consumer must retain this contract without the producer's registrar sidecar.
        val library = compile(root, "signature-library", """
            package boundary.library
            import io.github.composefluent.winrt.runtime.*
            @WindowsRuntimeType(guidSignature = "rc(Sample.Widget;{11111111-2222-3333-4444-555555555555})")
            class Widget {
                object Metadata {
                    val TYPE_HANDLE = WinRTTypeHandle("Sample.Widget", Guid("11111111-2222-3333-4444-555555555555"))
                }
            }
        """.trimIndent())
        val consumer = compile(root, "signature-consumer", """
            package boundary.consumer
            import boundary.library.Widget
            import windows.foundation.TypedEventHandler
            fun handler(): TypedEventHandler<Widget, Widget> = TypedEventHandler { _, _ -> }
        """.trimIndent(), library)
        val calls = consumer.walkTopDown().filter { it.extension == "class" }.flatMap { file ->
            val node = ClassNode().apply { ClassReader(file.readBytes()).accept(this, 0) }
            node.methods.flatMap { it.instructions.toArray().filterIsInstance<MethodInsnNode>() }
        }.toList()
        assertEquals("The standalone K2 plugin must adapt the closed generic event SAM", 1,
            calls.count { it.name == "adaptWinRTTypedEventHandler" })
        assertEquals("Both projected callback parameters must retain their declared type", 2,
            calls.count { it.owner == "boundary/library/Widget\$Metadata" && it.name == "getTYPE_HANDLE" })
    }

    @Test
    fun dependency_codecs_respect_public_friend_and_private_boundaries() = inDirectory { root ->
        // CsWinRT resolves a projected type's marshaler from its owning assembly. The Kotlin
        // contract uses annotated codecs beside that type, including separately compiled modules.
        for (visibility in listOf("public", "internal", "private")) {
            val library = compile(root, "library-$visibility", """
                package boundary.library
                import io.github.composefluent.winrt.runtime.*
                class Value
                @WinRTProjectionAbiType(name="boundary.library.Value", kind=WinRTProjectionAbiTypeKind.PROJECTION,
                    reference=WinRTProjectionAbiReferenceKind.UNKNOWN)
                $visibility object Codec {
                    @WinRTProjectionAbiCodec(role=WinRTProjectionAbiCodecRole.FROM_ABI, type="boundary.library.Value")
                    fun decode(pointer: RawAddress): Value = Value()
                }
            """.trimIndent())
            for (friend in listOf(false, true)) {
                compile(root, "consumer-$visibility-$friend", """
                    package boundary.consumer
                    import io.github.composefluent.winrt.runtime.*
                    import boundary.library.Value
                    @WinRTProjectionCallSite
                    fun read(receiver: ComObjectReference, slot: Int): Value = TODO()
                """.trimIndent(), library, friend,
                    expected = if (visibility == "public" || visibility == "internal" && friend)
                        ExitCode.OK else ExitCode.COMPILATION_ERROR)
            }
        }
    }

    @Test
    fun overlay_resolves_async_metadata_only_from_friend_projection_support() = inDirectory { root ->
        val library = compile(root, "projection", """
            package io.github.composefluent.winrt.projections.support
            import io.github.composefluent.winrt.runtime.*
            internal object WinRTModulePlatformAbiCall_windows_sdk_dll_Abi_14 {
                @WinRTProjectionAbiType(name="Windows.Foundation.IAsyncAction",
                    kind=WinRTProjectionAbiTypeKind.COM_REFERENCE, reference=WinRTProjectionAbiReferenceKind.UNKNOWN)
                @WinRTProjectionAbiCodec(role=WinRTProjectionAbiCodecRole.FROM_ABI,
                    type="Windows.Foundation.IAsyncAction", consumesOwnedAbi=true)
                internal fun decode(pointer: RawAddress): WinRTAsyncActionReference? = null
            }
        """.trimIndent())
        for (friend in listOf(false, true)) {
            compile(root, "overlay-$friend", """
                package windows.graphics.printing
                import io.github.composefluent.winrt.runtime.*
                @WinRTProjectionCallSite(returnAbiType="Windows.Foundation.IAsyncAction")
                fun read(receiver: ComObjectReference, slot: Int): WinRTAsyncActionReference? = TODO()
            """.trimIndent(), library, friend, expected = if (friend) ExitCode.OK else ExitCode.COMPILATION_ERROR)
        }
    }

    @Test
    fun top_level_dependency_codec_keeps_friend_visibility() = inDirectory { root ->
        val library = compile(root, "top-library", """
            package boundary.library
            import io.github.composefluent.winrt.runtime.*
            class Value
            @WinRTProjectionAbiType(name="boundary.library.Value", kind=WinRTProjectionAbiTypeKind.PROJECTION,
                reference=WinRTProjectionAbiReferenceKind.UNKNOWN)
            @WinRTProjectionAbiCodec(role=WinRTProjectionAbiCodecRole.FROM_ABI, type="boundary.library.Value")
            internal fun decode(pointer: RawAddress): Value = Value()
        """.trimIndent())
        for (friend in listOf(false, true)) {
            compile(root, "top-consumer-$friend", """
                package boundary.consumer
                import io.github.composefluent.winrt.runtime.*
                import boundary.library.Value
                @WinRTProjectionCallSite
                fun read(receiver: ComObjectReference, slot: Int): Value = TODO()
            """.trimIndent(), library, friend,
                expected = if (friend) ExitCode.OK else ExitCode.COMPILATION_ERROR)
        }
    }

    @Test
    fun owned_runtime_class_getter_uses_the_dependency_helper_after_a_checked_cache_probe() = inDirectory { root ->
        val library = compile(root, "owned-library", """
            package boundary.library
            import io.github.composefluent.winrt.runtime.*
            class Widget(reference: InspectableReference) : WinRTObjectBase<InspectableReference>(reference, TYPE_HANDLE) {
                companion object Metadata {
                    val TYPE_HANDLE = WinRTTypeHandle("boundary.library.Widget", IID.IInspectable)
                    fun wrap(reference: InspectableReference): Widget = Widget(reference)
                    @InternalWinRTApi
                    public fun wrapOwned(pointer: RawAddress): Widget = Widget(InspectableReference(pointer.asRawComPtr()))
                }
            }
        """.trimIndent())
        val consumer = compile(root, "owned-consumer", """
            package boundary.consumer
            import boundary.library.Widget
            import io.github.composefluent.winrt.runtime.*
            @WinRTProjectionCallSite
            fun read(receiver: ComObjectReference, slot: Int): Widget? = TODO()
        """.trimIndent(), library)
        val read = consumer.walkTopDown().filter { it.extension == "class" }.flatMap { file ->
            ClassNode().apply { ClassReader(file.readBytes()).accept(this, 0) }.methods
        }.single { it.name == "read" }
        val calls = read.instructions.toArray().filterIsInstance<MethodInsnNode>()
        val probe = calls.indexOfFirst { it.name.startsWith("findRcwCandidateForOwnedRuntimeClass") }
        val live = calls.indexOfFirst { it.name == "isObjectDisposed" }
        assertTrue(calls.none { it.name == "tryGetInitializedNativeObject" || it.name == "getNativeObject" })
        val wrap = calls.indexOfFirst { it.owner == "boundary/library/Widget\$Metadata" && it.name.startsWith("wrapOwned") }
        assertTrue(calls.joinToString { it.name }, probe >= 0 && live > probe && wrap > live)
        assertTrue(calls.none { it.owner.endsWith("/InspectableReference") && it.name == "<init>" })
    }

    @Test
    fun jvm_runtime_class_outputs_keep_the_existing_owned_fallback() = inDirectory { root ->
        // CsWinRT uses the declared class FromAbi. The new Native default-IID tag must not
        // change JVM's existing owning output path, including nullable returns and OUT values.
        val library = compile(root, "default-interface-library", """
            package boundary.library
            import io.github.composefluent.winrt.runtime.*
            class Widget(override val nativeObject: ComObjectReference) : IWinRTObject {
                companion object Metadata {
                    val DEFAULT_INTERFACE_IID = Guid("11111111-2222-3333-4444-555555555555")
                    val TYPE_HANDLE = WinRTTypeHandle("boundary.library.Widget", DEFAULT_INTERFACE_IID)
                    fun wrap(reference: InspectableReference): Widget = Widget(reference)
                }
            }
        """.trimIndent())
        val consumer = compile(root, "default-interface-consumer", """
            package boundary.consumer
            import boundary.library.Widget
            import io.github.composefluent.winrt.runtime.*
            @WinRTProjectionCallSite
            fun read(receiver: ComObjectReference, slot: Int): Widget? = TODO()
            @WinRTProjectionCallSite
            fun readOut(receiver: ComObjectReference, slot: Int,
                @WinRTProjectionParameter(direction = WinRTCallSiteParameterDirection.OUT)
                result: WinRTOut<Widget?>): Unit = TODO()
        """.trimIndent(), library)
        val methods = consumer.walkTopDown().filter { it.extension == "class" }.flatMap { file ->
            val node = ClassNode().apply { ClassReader(file.readBytes()).accept(this, 0) }
            node.methods.asSequence()
        }.toList()
        for (name in listOf("read", "readOut")) {
            val calls = methods.single { it.name == name }.instructions.toArray()
                .filterIsInstance<MethodInsnNode>()
            val handle = calls.indexOfFirst {
                it.owner == "boundary/library/Widget\$Metadata" && it.name == "getTYPE_HANDLE"
            }
            val iid = calls.indexOfFirst {
                it.owner == "io/github/composefluent/winrt/runtime/WinRTTypeHandle" &&
                    it.name == "getInterfaceId"
            }
            val owner = calls.indexOfFirst {
                it.owner == "io/github/composefluent/winrt/runtime/InspectableReference" &&
                    it.name == "<init>"
            }
            val wrap = calls.indexOfFirst {
                it.owner == "boundary/library/Widget\$Metadata" && it.name == "wrap"
            }
            assertEquals(name, -1, handle)
            assertEquals(name, -1, iid)
            assertTrue(name, owner >= 0 && wrap > owner)
            assertEquals(name, 1, calls.count {
                it.owner == "io/github/composefluent/winrt/runtime/InspectableReference" &&
                    it.name == "<init>"
            })
        }
    }

    @Test
    fun specialized_output_codec_precedes_runtime_class_default_iid() = inDirectory { root ->
        // CsWinRT keeps the type's registered marshaler ahead of ordinary class projection.
        val library = compile(root, "specialized-default-library", """
            package boundary.library
            import io.github.composefluent.winrt.runtime.*
            class Widget(override val nativeObject: ComObjectReference) : IWinRTObject {
                companion object Metadata {
                    val DEFAULT_INTERFACE_IID = Guid("11111111-2222-3333-4444-555555555555")
                    val TYPE_HANDLE = WinRTTypeHandle("boundary.library.Widget", DEFAULT_INTERFACE_IID)
                    fun wrap(reference: InspectableReference): Widget = Widget(reference)
                }
            }
            @WinRTProjectionAbiType(name = "boundary.library.Widget",
                kind = WinRTProjectionAbiTypeKind.PROJECTION,
                reference = WinRTProjectionAbiReferenceKind.INSPECTABLE)
            object Codec {
                @WinRTProjectionAbiCodec(role = WinRTProjectionAbiCodecRole.FROM_ABI,
                    type = "boundary.library.Widget", consumesOwnedAbi = true)
                fun decode(pointer: RawAddress): Widget = Widget(
                    InspectableReference(pointer.asRawComPtr(), Widget.Metadata.DEFAULT_INTERFACE_IID))
            }
        """.trimIndent())
        val consumer = compile(root, "specialized-default-consumer", """
            package boundary.consumer
            import boundary.library.Widget
            import io.github.composefluent.winrt.runtime.*
            @WinRTProjectionCallSite
            fun read(receiver: ComObjectReference, slot: Int): Widget = TODO()
        """.trimIndent(), library)
        val methods = consumer.walkTopDown().filter { it.extension == "class" }.flatMap { file ->
            val node = ClassNode().apply { ClassReader(file.readBytes()).accept(this, 0) }
            node.methods.asSequence()
        }.toList()
        val calls = methods.single { it.name == "read" }.instructions.toArray()
            .filterIsInstance<MethodInsnNode>()
        assertEquals(1, calls.count { it.owner == "boundary/library/Codec" && it.name.startsWith("decode") })
        assertEquals(0, calls.count {
            it.owner == "boundary/library/Widget\$Metadata" &&
                (it.name == "wrap" || it.name == "getTYPE_HANDLE")
        })
        assertEquals(0, calls.count {
            it.owner == "io/github/composefluent/winrt/runtime/InspectableReference" && it.name == "<init>"
        })
    }

    @Test
    fun bootstrap_and_full_plugin_adapt_each_delegate_only_once() = inDirectory { root ->
        // CsWinRT supplies one ComWrappers identity per managed delegate. Running
        // both compiler entry points must not nest owners or duplicate singleton IR.
        val consumer = compile(root, "delegates", """
            package boundary.delegates
            import io.github.composefluent.winrt.runtime.WinRTDelegateType
            @WinRTDelegateType(adapterFunction = "boundary.delegates.adapt")
            fun interface Callback { fun invoke(value: Int): Int }
            fun adapt(callback: Callback): Callback = object : Callback {
                override fun invoke(value: Int): Int = callback.invoke(value)
            }
            fun stateless(): Callback = Callback { it + 1 }
            fun captured(seed: Int): Callback = Callback { seed + it }
            fun localCall(): Int {
                fun call(callback: Callback): Int = callback.invoke(1)
                return call(Callback { it + 2 })
            }
        """.trimIndent(), fullPlugin = true)
        val calls = consumer.walkTopDown().filter { it.extension == "class" }.flatMap { file ->
            val node = ClassNode().apply { ClassReader(file.readBytes()).accept(this, 0) }
            node.methods.flatMap { it.instructions.toArray().filterIsInstance<MethodInsnNode>() }
        }.toList()
        assertEquals(3, calls.count { it.owner == "boundary/delegates/DelegatesKt" && it.name == "adapt" })
    }

    @Test
    fun bootstrap_and_full_plugin_can_lower_the_same_fixed_stub() = inDirectory { root ->
        compile(root, "dual", """
            package boundary.fixed
            import io.github.composefluent.winrt.runtime.*
            @WinRTAbiCallSite
            fun invoke(receiver: RawComPtr, slot: Int, value: Int): Int = TODO()
        """.trimIndent(), fullPlugin = true)
    }

    private fun compile(root: File, name: String, source: String, library: File? = null,
        friend: Boolean = false, expected: ExitCode = ExitCode.OK, fullPlugin: Boolean = false): File {
        val input = File(root, "$name.kt").apply { writeText(source) }
        val destination = File(root, name)
        val classpath = (listOf(Guid::class.java, ComObjectReference::class.java, Unit::class.java,
            kotlinx.coroutines.flow.Flow::class.java).map {
            File(it.protectionDomain.codeSource.location.toURI())
        } + listOfNotNull(library)).distinct().joinToString(File.pathSeparator) { it.absolutePath }
        val plugins = System.getProperty("winrt.test.callsitePluginClasspath").split(File.pathSeparator) +
            if (fullPlugin) listOf(System.getProperty("winrt.test.fullPluginJar")) else emptyList()
        val arguments = mutableListOf("-no-stdlib", "-no-reflect", "-jvm-target", "17",
            "-opt-in=io.github.composefluent.winrt.runtime.InternalWinRTApi", "-classpath", classpath,
            "-Xplugin=${plugins.joinToString(",")}", "-d", destination.absolutePath, input.absolutePath)
        if (friend) arguments += "-Xfriend-paths=${library!!.absolutePath}"
        val output = ByteArrayOutputStream()
        val result = PrintStream(output).use { K2JVMCompiler().exec(it, *arguments.toTypedArray()) }
        assertEquals(output.toString(), expected, result)
        return destination
    }

    private fun inDirectory(action: (File) -> Unit) {
        val root = Files.createTempDirectory("winrt-compilation-boundary").toFile()
        try { action(root) } finally { root.deleteRecursively() }
    }
}
