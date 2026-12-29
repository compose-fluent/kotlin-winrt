package io.github.composefluent.winrt.build

import org.gradle.api.DefaultTask
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.InputDirectory
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.objectweb.asm.*
import org.objectweb.asm.tree.MethodNode
import java.util.concurrent.Callable
import java.util.concurrent.Executors

@CacheableTask
abstract class StripPrebuiltProjectionBytecodeTask : DefaultTask() {
    @get:InputDirectory
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val inputDirectory: DirectoryProperty

    @get:OutputDirectory
    abstract val outputDirectory: DirectoryProperty

    @TaskAction
    fun strip() {
        val input = inputDirectory.get().asFile
        val output = outputDirectory.get().asFile
        require(!input.startsWith(output) && !output.startsWith(input))
        check(output.deleteRecursively() && output.mkdirs()) { "Cannot reset $output" }
        val pool = Executors.newFixedThreadPool(Runtime.getRuntime().availableProcessors().coerceIn(1, 4))
        try {
            val jobs = input.walkTopDown().filter { it.isFile }.map { file ->
                Callable {
                    val target = output.resolve(file.relativeTo(input))
                    target.parentFile.mkdirs()
                    if (file.extension == "class") {
                        target.writeBytes(stripProjectionClass(ClassReader(file.readBytes())))
                    } else {
                        file.copyTo(target)
                    }
                }
            }
            pool.invokeAll(jobs.toList()).forEach { it.get() }
        } finally {
            pool.shutdownNow()
        }
    }
}

private val anonymousHelper = Regex("""\$\d+$""")

private fun ClassReader.canDropMetadata(): Boolean {
    val name = className.substringAfterLast('/')
    if (name.endsWith("\$Metadata") ||
        name.startsWith("WinRTModulePlatformAbiCall_") && "_Abi_" in name ||
        name.startsWith("WinRTProjectionSupportAnchor_") ||
        name.startsWith("WinRTProjectedInterfaceCcwFactories_")
    ) return false

    var published = false
    var privateNested = false
    var anonymous = false
    accept(object : ClassVisitor(Opcodes.ASM9) {
        override fun visitAnnotation(descriptor: String, visible: Boolean): AnnotationVisitor? {
            if (descriptor == "Lkotlin/PublishedApi;") published = true
            return null
        }

        override fun visitInnerClass(inner: String, outer: String?, simple: String?, flags: Int) {
            if (inner == className) {
                privateNested = flags and Opcodes.ACC_PRIVATE != 0
                anonymous = simple == null
            }
        }
    }, ClassReader.SKIP_CODE or ClassReader.SKIP_DEBUG or ClassReader.SKIP_FRAMES)
    if (published) return false
    if (access and Opcodes.ACC_PUBLIC == 0) return true

    // Only generated infrastructure lives in this package. A projected WinMD
    // type in another namespace may legitimately have a helper-like name.
    val support = className.substringBeforeLast('/') == "io/github/composefluent/winrt/projections/support"
    if (support && (name.startsWith("WinRTClosedProjection_") ||
            name.startsWith("WinRTEventProjectionHelper_") || name.startsWith("WinRTEventProjectionHelpers_") ||
            "_EventSource_" in name || name.startsWith("CcwHolder_") ||
            "ProjectedInterfaceCcwDefinitionHolder_" in name || name.startsWith("WinRTProjectionIndex_") ||
            name.startsWith("WinRTModulePlatformAbiCall_") && "\$Metadata_" in name)) return true
    if (anonymous && anonymousHelper.containsMatchIn(name)) return true
    if (name.endsWith("\$NativeProjection") || name.endsWith("\$EntrySnapshot")) return true
    return privateNested && name.substringAfterLast('$') in
        setOf("StaticInterfaces", "ActivationFactory", "ComposableFactory")
}

private const val RUNTIME = "Lio/github/composefluent/winrt/runtime/"
private val compileOnlyAnnotations = setOf(
    "Lorg/jetbrains/annotations/NotNull;",
    "Lorg/jetbrains/annotations/Nullable;",
    "Lkotlin/PublishedApi;",
    "${RUNTIME}WinRTProjectionCallSite;",
    "${RUNTIME}WinRTProjectionInboundCallSite;",
    "${RUNTIME}WinRTProjectionAbiType;",
    "${RUNTIME}WinRTProjectionAbiCodec;",
    "${RUNTIME}WinRTProjectionParameter;",
    "${RUNTIME}WinRTAbiContract;",
    "${RUNTIME}WinRTEnumConstant;",
    "${RUNTIME}WinRTProjectedInterface;",
    "${RUNTIME}InternalWinRTApi;",
)

private fun MethodNode.isEmptyAnnotationCarrier(): Boolean =
    visibleAnnotations.isNullOrEmpty() && invisibleAnnotations.isNullOrEmpty() &&
        visibleTypeAnnotations.isNullOrEmpty() && invisibleTypeAnnotations.isNullOrEmpty() &&
        annotationDefault == null && tryCatchBlocks.isNullOrEmpty() &&
        instructions.asSequence().filter { it.opcode > Opcodes.NOP }.singleOrNull()?.opcode == Opcodes.RETURN

internal fun stripProjectionClass(reader: ClassReader): ByteArray {
    val dropMetadata = reader.canDropMetadata()
    // A fresh pool discards strings referenced only by removed attributes.
    val writer = ClassWriter(0)
    reader.accept(object : ClassVisitor(Opcodes.ASM9, writer) {
        override fun visitSource(source: String?, debug: String?) = super.visitSource(source, null)

        override fun visitAnnotation(descriptor: String, visible: Boolean): AnnotationVisitor? =
            if (descriptor in compileOnlyAnnotations || dropMetadata && descriptor == "Lkotlin/Metadata;") null
            else super.visitAnnotation(descriptor, visible)

        override fun visitField(
            access: Int, name: String, descriptor: String, signature: String?, value: Any?,
        ): FieldVisitor = object : FieldVisitor(Opcodes.ASM9, super.visitField(access, name, descriptor, signature, value)) {
            override fun visitAnnotation(descriptor: String, visible: Boolean): AnnotationVisitor? =
                if (descriptor in compileOnlyAnnotations) null else super.visitAnnotation(descriptor, visible)
        }

        override fun visitMethod(
            access: Int, name: String, descriptor: String, signature: String?, exceptions: Array<out String>?,
        ): MethodVisitor {
            // Delay writing only potential property annotation carriers. Ordinary methods stream through ASM.
            val carrier = if (access and Opcodes.ACC_SYNTHETIC != 0 && name.endsWith("\$annotations") && descriptor == "()V")
                MethodNode(Opcodes.ASM9, access, name, descriptor, signature, exceptions)
            else null
            val target = carrier ?: super.visitMethod(access, name, descriptor, signature, exceptions)
            return object : MethodVisitor(Opcodes.ASM9, target) {
                override fun visitAnnotation(descriptor: String, visible: Boolean): AnnotationVisitor? =
                    if (descriptor in compileOnlyAnnotations) null else super.visitAnnotation(descriptor, visible)

                override fun visitParameterAnnotation(parameter: Int, descriptor: String, visible: Boolean): AnnotationVisitor? =
                    if (descriptor in compileOnlyAnnotations) null else super.visitParameterAnnotation(parameter, descriptor, visible)

                override fun visitLocalVariable(
                    name: String, descriptor: String, signature: String?, start: Label, end: Label, index: Int,
                ) = Unit

                override fun visitEnd() {
                    super.visitEnd()
                    if (carrier != null && !carrier.isEmptyAnnotationCarrier()) carrier.accept(writer)
                }
            }
        }
    }, 0)
    return writer.toByteArray()
}
