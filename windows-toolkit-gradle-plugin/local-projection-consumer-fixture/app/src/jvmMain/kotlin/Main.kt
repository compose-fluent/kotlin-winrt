package io.github.composefluent.winrt.consumer

import io.github.composefluent.winrt.runtime.WinRTMetadataType
import java.lang.classfile.AnnotationValue
import java.lang.classfile.Attributes
import java.lang.classfile.ClassFile
import windows.foundation.Uri
import windows.media.core.MediaSource

// This mapping is a bridge policy. Read the binary contract from each actual declaration.
private fun bridgeName(type: Class<*>): String {
    val bytes = checkNotNull(type.getResourceAsStream("/" + type.name.replace('.', '/') + ".class"))
        .use { it.readBytes() }
    val identity = ClassFile.of().parse(bytes)
        .findAttribute(Attributes.runtimeInvisibleAnnotations()).orElseThrow()
        .annotations().single { it.className().stringValue() == WinRTMetadataType::class.java.descriptorString() }
        .elements().associate { it.name().stringValue() to it.value() }
    val kind = (identity.getValue("kind") as AnnotationValue.OfEnum).constantName().stringValue()
    check(kind == WinRTMetadataType.Kind.RuntimeClass.name)
    val name = (identity.getValue("name") as AnnotationValue.OfString).stringValue()
    return if (name == "Windows.Foundation.Uri") "System.Uri" else name
}

fun main() {
    check(bridgeName(Uri::class.java) == "System.Uri")
    check(bridgeName(MediaSource::class.java) == "Windows.Media.Core.MediaSource")
    repeat(2) {
        call(0)
        call(1)
    }
    println("WinRT JVM calls passed")
}
