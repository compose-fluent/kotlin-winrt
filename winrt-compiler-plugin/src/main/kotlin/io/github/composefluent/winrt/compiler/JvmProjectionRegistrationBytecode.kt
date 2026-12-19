package io.github.composefluent.winrt.compiler

import org.jetbrains.org.objectweb.asm.ClassWriter
import org.jetbrains.org.objectweb.asm.Label
import org.jetbrains.org.objectweb.asm.Opcodes.*
import org.jetbrains.org.objectweb.asm.Type
import java.nio.file.Path

private const val RUNTIME = "io/github/composefluent/winrt/runtime"
private const val FACTORY = "$RUNTIME/GeneratedProjectionModuleKt"
private const val BLOCK = "$RUNTIME/GeneratedProjectionBlock"
private const val MODULE = "$RUNTIME/GeneratedProjectionModule"
private const val RESOLVER = "kotlin/jvm/functions/Function2"
private const val DISPATCH = "kotlin/jvm/functions/Function1"

/** Same static entry point as the reference artifact, without linking the compiler into the app. */
internal fun JvmProjectionRegistration.writeClasses(output: Path, owner: String) {
    val names = blocks.indices.map { projectionRegistrarChunkInternalName(owner, it) }
    val writer = ClassWriter(ClassWriter.COMPUTE_FRAMES)
    writer.visit(V17, ACC_PUBLIC or ACC_FINAL or ACC_SUPER, owner, null, "java/lang/Object", arrayOf(DISPATCH))
    writer.visitSource("compiler-support.tsv", null)
    writer.addDefaultConstructor()
    writer.visitField(ACC_PRIVATE or ACC_FINAL or ACC_STATIC, "module", "L$MODULE;", null, null).visitEnd()
    writer.visitMethod(ACC_STATIC, "<clinit>", "()V", null, null).apply {
        visitCode()
        for (values in constants) {
            visitLdcInsn(values.size)
            visitTypeInsn(ANEWARRAY, "java/lang/String")
            values.forEachIndexed { index, text ->
                visitInsn(DUP)
                visitLdcInsn(index)
                visitLdcInsn(text)
                visitInsn(AASTORE)
            }
        }
        visitTypeInsn(NEW, owner)
        visitInsn(DUP)
        visitMethodInsn(INVOKESPECIAL, owner, "<init>", "()V", false)
        visitMethodInsn(INVOKESTATIC, FACTORY, "generatedIndexedProjectionModule",
            "(${"[Ljava/lang/String;".repeat(constants.size)}L$DISPATCH;)L$MODULE;", false)
        visitFieldInsn(PUTSTATIC, owner, "module", "L$MODULE;")
        visitInsn(RETURN)
        visitMaxs(0, 0)
        visitEnd()
    }
    writer.visitMethod(ACC_PUBLIC or ACC_FINAL, "invoke", "(Ljava/lang/Object;)Ljava/lang/Object;", null, null).apply {
        visitCode()
        val arms = Array(names.size) { Label() }
        visitVarInsn(ALOAD, 1)
        visitTypeInsn(CHECKCAST, "java/lang/Number")
        visitMethodInsn(INVOKEVIRTUAL, "java/lang/Number", "intValue", "()I", false)
        visitTableSwitchInsn(0, names.lastIndex, arms.last(), *arms)
        names.forEachIndexed { index, name ->
            visitLabel(arms[index])
            visitMethodInsn(INVOKESTATIC, name, "block", "()L$BLOCK;", false)
            visitInsn(ARETURN)
        }
        visitMaxs(0, 0)
        visitEnd()
    }
    writer.visitMethod(ACC_PUBLIC or ACC_STATIC, "initialize", "()V", null, null).apply {
        visitCode()
        visitFieldInsn(GETSTATIC, owner, "module", "L$MODULE;")
        visitMethodInsn(INVOKESTATIC, FACTORY, "registerGeneratedProjectionTypeIndexModule", "(L$MODULE;)V", false)
        visitInsn(RETURN)
        visitMaxs(0, 0)
        visitEnd()
    }
    writer.visitEnd()
    blocks.forEachIndexed { index, block ->
        writeBytesIfChanged(output.resolve("${names[index]}.class"), block.bytecode(names[index]))
    }
    writeBytesIfChanged(output.resolve("$owner.class"), writer.toByteArray())
    retainProjectionSupportClasses(output, names.toSet() + owner)
}

private fun JvmProjectionBlock.bytecode(owner: String): ByteArray {
    val writer = ClassWriter(ClassWriter.COMPUTE_FRAMES)
    writer.visit(V17, ACC_PUBLIC or ACC_FINAL or ACC_SUPER, owner, null, "java/lang/Object", arrayOf(RESOLVER))
    writer.visitSource("compiler-support.tsv", null)
    writer.addDefaultConstructor()
    writer.visitMethod(ACC_PUBLIC or ACC_STATIC, "block", "()L$BLOCK;", null, null).apply {
        visitCode()
        visitLdcInsn("")
        visitTypeInsn(NEW, owner)
        visitInsn(DUP)
        visitMethodInsn(INVOKESPECIAL, owner, "<init>", "()V", false)
        visitMethodInsn(INVOKESTATIC, FACTORY, "generatedProjectionBlock", "(Ljava/lang/String;L$RESOLVER;)L$BLOCK;", false)
        visitInsn(ARETURN)
        visitMaxs(0, 0)
        visitEnd()
    }
    writer.visitMethod(ACC_PUBLIC or ACC_FINAL, "invoke", "(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;", null, null).apply {
        visitCode()
        val arms = Array(rows.size) { Label() }
        visitVarInsn(ALOAD, 1)
        visitTypeInsn(CHECKCAST, "java/lang/Number")
        visitMethodInsn(INVOKEVIRTUAL, "java/lang/Number", "intValue", "()I", false)
        visitTableSwitchInsn(0, rows.lastIndex, arms.last(), *arms)
        rows.forEachIndexed { i, row ->
            visitLabel(arms[i])
            val type = row.internalName
            if (row.metadata != null) {
                val literal = Label()
                visitVarInsn(ALOAD, 2)
                visitTypeInsn(CHECKCAST, "java/lang/Boolean")
                visitMethodInsn(INVOKEVIRTUAL, "java/lang/Boolean", "booleanValue", "()Z", false)
                visitJumpInsn(IFEQ, literal)
                visitFieldInsn(GETSTATIC, type, "Metadata", "L$type\$Metadata;")
                visitInsn(POP)
                visitLabel(literal)
            }
            visitLdcInsn(Type.getObjectType(type))
            visitMethodInsn(INVOKESTATIC, "kotlin/jvm/internal/Reflection", "getOrCreateKotlinClass",
                "(Ljava/lang/Class;)Lkotlin/reflect/KClass;", false)
            visitInsn(ARETURN)
        }
        visitMaxs(0, 0)
        visitEnd()
    }
    writer.visitEnd()
    return writer.toByteArray()
}
