@file:OptIn(com.squareup.kotlinpoet.ExperimentalKotlinPoetApi::class)

package io.github.composefluent.winrt.projections.generator

import com.squareup.kotlinpoet.*
import io.github.composefluent.winrt.compiler.callsites.WINRT_PROJECTION_INBOUND_CALL_SITE_ANNOTATION_FQ_NAME

/**
 * Reference declarations are derived from the very same KotlinPoet declaration tree as the
 * implementation (cswinrt/code_writers.h: reference_projection). There is no second WinRT type
 * classifier or member planner. Inline bodies and constant/default expressions are part of
 * Kotlin's compilation contract and must survive this pass.
 */
fun FileSpec.referenceDeclarations(): FileSpec = toBuilder().apply {
    members.clear()
    val body = if (imports.none { (it.alias ?: it.qualifiedName.substringAfterLast('.')) == referenceStub.name } &&
        this@referenceDeclarations.canShareStub()
    ) stubCall else referenceBody
    this@referenceDeclarations.members.forEach { member ->
        when (member) {
            is TypeSpec -> addType(member.referenceDeclaration(body))
            is FunSpec -> if (member !== referenceStub) addFunction(member.referenceDeclaration(body))
            is PropertySpec -> addProperty(member.referenceDeclaration(emptySet(), false, body))
            is TypeAliasSpec -> addTypeAlias(member)
            else -> error("Unsupported reference declaration: ${member::class}")
        }
    }
    if (body === stubCall) addFunction(referenceStub)
}.build()

internal fun FileSpec.requiresImplementationLayout(): Boolean =
    members.any { it !is TypeSpec || it.hasInlineDeclarations() }

private fun TypeSpec.hasInlineDeclarations(): Boolean =
    KModifier.INLINE in modifiers ||
        funSpecs.any { KModifier.INLINE in it.modifiers } ||
        propertySpecs.any { it.hasInlineAccessor() } ||
        typeSpecs.any { it.hasInlineDeclarations() } ||
        enumConstants.values.any { it.hasInlineDeclarations() }

private fun PropertySpec.hasInlineAccessor(): Boolean =
    KModifier.INLINE in modifiers ||
        getter?.modifiers?.contains(KModifier.INLINE) == true ||
        setter?.modifiers?.contains(KModifier.INLINE) == true

private val referenceBody = CodeBlock.of("throw %T(%S)", ClassName("kotlin", "UnsupportedOperationException"), "WinRT reference projection")

private val referenceStub = FunSpec.builder("__winrtStub").addModifiers(KModifier.PRIVATE)
    .returns(NOTHING).addStatement("%L", referenceBody).build()
private val stubCall = CodeBlock.of("%N()", referenceStub)

// A file-local function keeps the exception and message out of thousands of bodies.
// Use the original expression in small files or if a declaration could shadow the call.
private fun FileSpec.canShareStub(): Boolean {
    var count = 0
    val name = referenceStub.name
    fun shadows(member: Any): Boolean = when (member) {
        is FunSpec -> {
            if (count < 3 && member.canReplaceBody()) count++
            member.name == name || member.parameters.any { it.name == name }
        }
        is PropertySpec -> member.name == name || member.getter?.let(::shadows) == true || member.setter?.let(::shadows) == true
        is TypeAliasSpec -> member.name == name
        is TypeSpec -> member.name == name || member.primaryConstructor?.parameters?.any { it.name == name } == true ||
            name in member.enumConstants || member.enumConstants.values.any(::shadows) ||
            member.propertySpecs.any(::shadows) || member.funSpecs.any(::shadows) || member.typeSpecs.any(::shadows)
        else -> false
    }
    return members.none { it !== referenceStub && shadows(it) } && count >= 3
}

// Some ordinary functions determine compiler-generated ABI, e.g. a private
// constructor bridge or the exact placeholder required by call-site lowering.
internal object RetainReferenceBody

private fun FunSpec.canReplaceBody(): Boolean =
    !body.isEmpty() && KModifier.INLINE !in modifiers && KModifier.EXPECT !in modifiers &&
        KModifier.ABSTRACT !in modifiers && KModifier.EXTERNAL !in modifiers && tag(RetainReferenceBody::class) == null &&
        annotations.none { it.typeName.toString() == WINRT_PROJECTION_INBOUND_CALL_SITE_ANNOTATION_FQ_NAME }

private fun FunSpec.referenceDeclaration(stub: CodeBlock): FunSpec =
    if (canReplaceBody()) toBuilder().clearBody().addStatement("%L", stub).build() else this

private fun PropertySpec.referenceDeclaration(constructorParameters: Set<String>, inInterface: Boolean, stub: CodeBlock): PropertySpec {
    // Preserve primary-constructor property promotion, data/value classes and constants.
    // Delegation is encoded in Kotlin metadata; retaining only accessor signatures is insufficient.
    if (delegated || KModifier.CONST in modifiers || hasInlineAccessor() ||
        name in constructorParameters && initializer?.toString()?.let {
            it == name || it == CodeBlock.of("%N", name).toString()
        } == true) return this
    val declaration = PropertySpec.builder(name, type, modifiers)
        .mutable(mutable)
        .addAnnotations(annotations)
        .addTypeVariables(typeVariables)
        .addKdoc(kdoc)
    receiverType?.let(declaration::receiver)
    declaration.contextReceiverTypes.addAll(contextReceiverTypes)
    getter?.let { declaration.getter(it.referenceDeclaration(stub)) }
    setter?.let { declaration.setter(it.referenceDeclaration(stub)) }
    if (initializer != null || (getter == null && !inInterface &&
            modifiers.none { it == KModifier.ABSTRACT || it == KModifier.EXPECT || it == KModifier.LATEINIT })) {
        declaration.initializer(stub)
    }
    return declaration.build()
}

private fun TypeSpec.referenceDeclaration(stub: CodeBlock): TypeSpec {
    val declaration = when {
        isAnonymousClass -> TypeSpec.anonymousClassBuilder()
        isCompanion -> TypeSpec.companionObjectBuilder(name)
        isEnum -> TypeSpec.enumBuilder(requireNotNull(name))
        isAnnotation -> TypeSpec.annotationBuilder(requireNotNull(name))
        kind == TypeSpec.Kind.INTERFACE -> TypeSpec.interfaceBuilder(requireNotNull(name))
        kind == TypeSpec.Kind.OBJECT -> TypeSpec.objectBuilder(requireNotNull(name))
        else -> TypeSpec.classBuilder(requireNotNull(name))
    }.addModifiers(modifiers).addAnnotations(annotations).addTypeVariables(typeVariables).addKdoc(kdoc)
    declaration.contextReceiverTypes.addAll(contextReceiverTypes)
    primaryConstructor?.let(declaration::primaryConstructor)
    if (superclass != ANY) declaration.superclass(superclass)
    superclassConstructorParameters.forEach(declaration::addSuperclassConstructorParameter)
    superinterfaces.forEach { (type, delegate) ->
        if (delegate == null) declaration.addSuperinterface(type) else declaration.addSuperinterface(type, delegate)
    }
    enumConstants.forEach { (name, type) -> declaration.addEnumConstant(name, type.referenceDeclaration(stub)) }
    val parameters = primaryConstructor?.parameters.orEmpty().mapTo(mutableSetOf()) { it.name }
    propertySpecs.forEach { declaration.addProperty(it.referenceDeclaration(parameters, kind == TypeSpec.Kind.INTERFACE, stub)) }
    funSpecs.forEach { declaration.addFunction(it.referenceDeclaration(stub)) }
    typeSpecs.forEach { declaration.addType(it.referenceDeclaration(stub)) }
    return declaration.build()
}
