@file:OptIn(kotlin.metadata.jvm.UnstableMetadataApi::class)

package io.github.composefluent.windows.toolkit.gradle

import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.tasks.*
import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.ClassVisitor
import org.objectweb.asm.AnnotationVisitor
import org.objectweb.asm.FieldVisitor
import org.objectweb.asm.MethodVisitor
import org.objectweb.asm.Opcodes
import kotlin.metadata.jvm.KotlinClassMetadata
import kotlin.metadata.jvm.KotlinModuleMetadata
import java.io.File
import java.security.MessageDigest

/** Compare Kotlin's ABI-generator outputs, including metadata and retained inline bytecode. */
@CacheableTask
abstract class VerifyWinRTReferenceAbiTask : DefaultTask() {
    @get:InputDirectory
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val implementationAbi: DirectoryProperty

    @get:InputDirectory
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val referenceAbi: DirectoryProperty

    @get:OutputFile
    abstract val reportFile: RegularFileProperty

    @TaskAction
    fun verify() {
        val implementation = projectionAbiInventory(implementationAbi.get().asFile)
        val reference = projectionAbiInventory(referenceAbi.get().asFile)
        val differences = (implementation.keys + reference.keys).sorted().filter {
            implementation[it] != reference[it]
        }
        val report = reportFile.get().asFile
        report.parentFile.mkdirs()
        report.writeText(differences.joinToString("\n", postfix = "\n"))
        if (differences.isNotEmpty()) throw GradleException(
            "WinRT reference and implementation ABI differ in ${differences.size} files. " +
                "See $report. First differences: ${differences.take(8).joinToString()}",
        )
    }
}

internal fun projectionAbiInventory(directory: File): Map<String, String> {
    val inventory = linkedMapOf<String, String>()
    val emptyFacades = mutableSetOf<String>()
    val modules = mutableListOf<Pair<String, File>>()
    val digest = MessageDigest.getInstance("SHA-256")
    val hex = java.util.HexFormat.of()
    fun fingerprint(bytes: ByteArray) = hex.formatHex(digest.digest(bytes))

    for (file in directory.walkTopDown()) {
        val extension = file.extension
        if ((extension != "class" && extension != "kotlin_module") || !file.isFile) continue
        val path = file.relativeTo(directory).invariantSeparatorsPath
        if (extension == "kotlin_module") {
            // Reserve the original inventory order while collecting all empty file facades.
            inventory[path] = ""
            modules += path to file
        } else {
            val bytes = classAbi(ClassReader(file.readBytes()))
            if (bytes == null) emptyFacades += path.removeSuffix(".class")
            else inventory[path] = fingerprint(bytes)
        }
    }
    for ((path, file) in modules) {
        if (path in emptyFacades) {
            inventory.remove(path)
            continue
        }
        val metadata = KotlinModuleMetadata.read(file.readBytes())
        metadata.kmModule.packageParts.values.forEach { it.fileFacades.removeAll(emptyFacades) }
        metadata.kmModule.packageParts.entries.removeAll { (_, parts) ->
            parts.fileFacades.isEmpty() && parts.multiFileClassParts.isEmpty()
        }
        inventory[path] = fingerprint(metadata.write())
    }
    return inventory
}

private fun classAbi(reader: ClassReader): ByteArray? {
    var kotlinMetadata = false
    var members = 0
    var kind = 0
    var version = intArrayOf()
    var extraInt = 0
    var extraString = ""
    var packageName = ""
    val data1 = mutableListOf<String>()
    val data2 = mutableListOf<String>()
    reader.accept(object : ClassVisitor(Opcodes.ASM9) {
        override fun visitField(access: Int, name: String, descriptor: String, signature: String?, value: Any?): FieldVisitor? {
            members++
            return null
        }
        override fun visitMethod(access: Int, name: String, descriptor: String, signature: String?, exceptions: Array<out String>?): MethodVisitor? {
            members++
            return null
        }
        override fun visitAnnotation(descriptor: String, visible: Boolean): AnnotationVisitor? {
            if (descriptor != "Lkotlin/Metadata;") return null
            kotlinMetadata = true
            return object : AnnotationVisitor(Opcodes.ASM9) {
                override fun visit(name: String, value: Any) {
                    when (name) {
                        "k" -> kind = value as Int
                        "mv" -> version = value as IntArray
                        "xi" -> extraInt = value as Int
                        "xs" -> extraString = value as String
                        "pn" -> packageName = value as String
                    }
                }
                override fun visitArray(name: String): AnnotationVisitor? {
                    val values = when (name) { "d1" -> data1; "d2" -> data2; else -> return null }
                    return object : AnnotationVisitor(Opcodes.ASM9) {
                        override fun visit(name: String?, value: Any) { values += value as String }
                    }
                }
            }
        }
    }, ClassReader.SKIP_CODE or ClassReader.SKIP_DEBUG or ClassReader.SKIP_FRAMES)
    // Empty facades left by JVM lambda lowering have no declarations. A typealias can
    // still be a public Kotlin API even if its facade has no class-file members.
    if (kind == 2 && members == 0) {
        val metadata = KotlinClassMetadata.readStrict(Metadata(kind = kind, metadataVersion = version,
            data1 = data1.toTypedArray(), data2 = data2.toTypedArray(), extraString = extraString,
            packageName = packageName, extraInt = extraInt)) as KotlinClassMetadata.FileFacade
        if (metadata.kmPackage.let { it.functions.isEmpty() && it.properties.isEmpty() && it.typeAliases.isEmpty() }) return null
    }
    // Keep Kotlin inline bodies, omit Java/ASM code, and strip both copies of SMAP data.
    val writer = ClassWriter(0)
    val abi = object : ClassVisitor(Opcodes.ASM9, writer) {
        override fun visitAnnotation(descriptor: String, visible: Boolean): AnnotationVisitor? =
            if (!visible && descriptor == "Lkotlin/jvm/internal/SourceDebugExtension;") null
            else super.visitAnnotation(descriptor, visible)
    }
    reader.accept(abi, ClassReader.SKIP_DEBUG or if (kotlinMetadata) 0 else ClassReader.SKIP_CODE)
    return writer.toByteArray()
}
