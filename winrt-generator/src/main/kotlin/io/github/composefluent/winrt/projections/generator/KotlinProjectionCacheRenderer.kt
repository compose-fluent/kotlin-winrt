package io.github.composefluent.winrt.projections.generator

import com.squareup.kotlinpoet.CodeBlock
import com.squareup.kotlinpoet.FunSpec
import com.squareup.kotlinpoet.KModifier
import com.squareup.kotlinpoet.MemberName
import com.squareup.kotlinpoet.PropertySpec
import com.squareup.kotlinpoet.TypeName
import com.squareup.kotlinpoet.TypeSpec

// CsWinRT code_writers.h publishes interface caches from nullable fields. Keep
// managed projection/adapter values in the same field shape, without allocating
// a Lazy and its initializer on every projected object construction.
internal fun TypeSpec.Builder.addManagedValueCacheProperty(
    name: String,
    type: TypeName,
    createValue: CodeBlock,
    property: PropertySpec.Builder = PropertySpec.builder(name, type).addModifiers(KModifier.PRIVATE),
) = addPublishedCache(name, type, createValue, property, PUBLISH_GENERATED_WINRT_VALUE_FUNCTION_NAME)

internal fun TypeSpec.Builder.addObjectReferenceCacheProperty(
    name: String,
    type: TypeName,
    createReference: CodeBlock,
    property: PropertySpec.Builder = PropertySpec.builder(name, type).addModifiers(KModifier.PRIVATE),
) = addPublishedCache(
    name, type, createReference, property,
    PUBLISH_GENERATED_WINRT_OBJECT_REFERENCE_FUNCTION_NAME,
)

// Both caches publish a single winner. Only an owned COM reference releases losing candidates.
private fun TypeSpec.Builder.addPublishedCache(
    name: String,
    type: TypeName,
    createValue: CodeBlock,
    property: PropertySpec.Builder,
    publish: MemberName,
) {
    val cacheName = "${name}Cache"
    val makeName = "${name}Make"
    // A derived projection may independently cache a field with exactly the same name.
    val inheritable = KModifier.OPEN in modifiers || KModifier.ABSTRACT in modifiers || KModifier.SEALED in modifiers
    addProperty(
        PropertySpec.builder(cacheName, type.copy(nullable = true))
            .apply {
                if (inheritable) {
                    addModifiers(KModifier.PRIVATE)
                } else {
                    // Crossinline publication lambdas otherwise need two JVM access bridges per cache.
                    addModifiers(KModifier.INTERNAL)
                    addJvmFieldAnnotation()
                    addAnnotation(JvmSynthetic::class)
                }
            }
            .mutable(true)
            .addAnnotation(KOTLIN_VOLATILE_CLASS_NAME)
            .initializer("null")
            .build(),
    )
    addFunction(
        FunSpec.builder(makeName)
            .addModifiers(KModifier.PRIVATE)
            .returns(type)
            .addCode(
                CodeBlock.builder()
                    .add("val candidate: %T = kotlin.run·{\n", type)
                    .indent()
                    .add(createValue)
                    .unindent()
                    .add("}\n")
                    .add("return %M(\n", publish)
                    .indent()
                    .add("candidate,\n")
                    .add("{ %L },\n", cacheName)
                    .add("{ value ->\n")
                    .indent()
                    .add("%L = value\n", cacheName)
                    .unindent()
                    .add("},\n")
                    .unindent()
                    .add(")\n")
                    .build(),
            )
            .build(),
    )
    addProperty(
        property
            .getter(
                FunSpec.getterBuilder()
                    .addCode("return %L ?: %L()\n", cacheName, makeName)
                    .build(),
            )
            .build(),
    )
}
