package io.github.composefluent.winrt.compiler.xaml

import io.github.composefluent.winrt.metadata.*
import io.github.composefluent.winrt.runtime.XamlFramework
import org.jetbrains.kotlin.GeneratedDeclarationKey
import org.jetbrains.kotlin.descriptors.Visibilities
import org.jetbrains.kotlin.fir.FirSession
import org.jetbrains.kotlin.fir.declarations.FirClassLikeDeclaration
import org.jetbrains.kotlin.fir.extensions.*
import org.jetbrains.kotlin.fir.expressions.builder.buildAnnotation
import org.jetbrains.kotlin.fir.expressions.impl.FirEmptyAnnotationArgumentMapping
import org.jetbrains.kotlin.fir.toFirResolvedTypeRef
import org.jetbrains.kotlin.fir.plugin.*
import org.jetbrains.kotlin.fir.resolve.providers.symbolProvider
import org.jetbrains.kotlin.fir.symbols.impl.*
import org.jetbrains.kotlin.fir.scopes.getProperties
import org.jetbrains.kotlin.fir.types.*
import org.jetbrains.kotlin.name.*

internal object XamlDeclarationKey : GeneratedDeclarationKey()
internal fun xamlConnectorId(framework: XamlFramework) = xamlProjectionClassId(framework.xamlTypeName("Markup.IComponentConnector"))
internal val xamlStateId = ClassId.topLevel(FqName("io.github.composefluent.winrt.runtime.WinUIXamlLoadState"))
internal val xamlComponentId = ClassId.topLevel(FqName("io.github.composefluent.winrt.runtime.WinUIXamlComponent"))
internal val xamlStateName = Name.identifier("_kotlinXamlState")
internal val xamlConnectionStateId = ClassId.topLevel(FqName("io.github.composefluent.winrt.runtime.WinUIXamlConnectionState"))
internal val xamlConnectionStateName = Name.identifier("_kotlinXamlConnections")
internal val xamlConstructionName = Name.identifier("_kotlinXamlCompleteConstruction")
internal val xamlLoadName = Name.identifier("_kotlinXamlLoad")
internal val xamlDesignConnectionsName = Name.identifier("_kotlinXamlDesignConnections")
internal val xamlDesignConnectName = Name.identifier("_kotlinXamlConnectDesign")
internal val xamlInitializeName = Name.identifier("_kotlinXamlInitialize")
internal val xamlConnectName = Name.identifier("connect")
internal val xamlBindingName = Name.identifier("getBindingConnector")
internal val xamlPageBindingOwnerId = ClassId.topLevel(FqName("io.github.composefluent.winrt.runtime.WinUIXamlPageBindingOwner"))
internal val xamlPageBindingConnectName = Name.identifier("_kotlinXamlConnectBindings")
internal val xamlBindingStateId = ClassId.topLevel(FqName("io.github.composefluent.winrt.runtime.WinUIXamlBindingState"))
internal val xamlBindingStateName = Name.identifier("_kotlinXamlBindings")
internal val xamlUpdateBindingsName = Name.identifier("_kotlinXamlUpdateBindings")
internal val xamlBindingsChangedName = Name.identifier("_kotlinXamlBindingsChanged")
internal val xamlBindingsLoadingName = Name.identifier("_kotlinXamlBindingsLoading")
internal val xamlBindingsUnloadedName = Name.identifier("_kotlinXamlBindingsUnloaded")
internal val xamlDesignBindingsName = Name.identifier("updateDesignBindings")
internal val xamlStopDesignBindingsName = Name.identifier("stopDesignBindings")
internal val xamlHandleName = Name.identifier("bindings")
internal val xamlHandleId = ClassId.topLevel(FqName("io.github.composefluent.winrt.runtime.WinUIXamlBindings"))
internal val xamlRefreshBindingsName = Name.identifier("updateBindings")
internal val xamlBindingScopeId = ClassId.topLevel(FqName("io.github.composefluent.winrt.runtime.WinUIXamlBindingScope"))
internal val xamlBindingScopeOwnerId = ClassId.topLevel(FqName("io.github.composefluent.winrt.runtime.WinUIXamlBindingScopeOwner"))
internal val xamlPropertyEventId = ClassId.topLevel(FqName("io.github.composefluent.winrt.runtime.WinUIXamlPropertyChangedEvent"))
internal fun WinUIXamlPropertyDeclaration.eventStorageName() = Name.identifier("_kotlinXamlPropertyEvent_$name")
internal fun WinUIXamlPropertyDeclaration.eventFunctions(): List<Name> = changedHandler?.let {
    listOf(Name.identifier("add$it"), Name.identifier("remove$it"))
}.orEmpty()
internal val xamlScopeUpdateName = Name.identifier("_kotlinXamlUpdateScope")
internal val xamlScopeConnectName = Name.identifier("_kotlinXamlConnectScope")
internal val xamlScopeWriteBackName = Name.identifier("_kotlinXamlWriteBackScope")
internal val xamlScopeCreateName = Name.identifier("_kotlinXamlCreateScopeConnector")
internal val xamlScopeNames = setOf(xamlScopeUpdateName, xamlScopeConnectName, xamlScopeWriteBackName, xamlScopeCreateName)
internal fun WinUIXamlPageDeclaration.hasTemplateScopes() = connections.any { it.isTemplateChild && it.isScopeRoot }
internal fun WinUIXamlConnectionDeclaration.isControlTemplateScope() =
    isScopeRoot && isTemplateChild && isXamlTypeName(typeName, "Controls.ControlTemplate")

internal fun WinUIXamlPageDeclaration.hasCompiledBindings() = connections.any { it.bindings.isNotEmpty() }
internal fun WinUIXamlPageDeclaration.bindBackNames(): Set<Name> = connections.flatMap { connection ->
    connection.bindings.filter { !connection.isTemplateChild && it.mode == "TwoWay" }.map { binding -> binding.bindBackName(connection) }
}.toSet()
internal fun WinUIXamlBindingDeclaration.bindBackName(connection: WinUIXamlConnectionDeclaration): Name =
    Name.identifier("_kotlinXamlBindBack${connection.id}_$name")
internal fun WinUIXamlConnectionDeclaration.storageName(): String? =
    if (isTemplateChild) null else fieldName ?: if (bindings.isNotEmpty()) "_kotlinXamlConnection$id" else null

// Same namespace casing contract as KotlinProjectionTypeResolver.projectionClassNameForQualifiedName.
internal fun xamlProjectionClassId(name: String): ClassId = ClassId(
    FqName(name.substringBeforeLast('.', "").lowercase()), Name.identifier(name.substringAfterLast('.')),
)

internal class XamlFirRegistrar(private val index: WinUIXamlDeclarationIndex) : FirExtensionRegistrar() {
    private val pages = index.pages.associateBy { ClassId.topLevel(FqName(it.className)) }
    override fun ExtensionRegistrarContext.configurePlugin() {
        +FirDeclarationGenerationExtension.Factory { XamlDeclarations(it, pages, index.framework) }
        +FirSupertypeGenerationExtension.Factory { XamlSupertypes(it, pages, index.framework) }
        +org.jetbrains.kotlin.fir.analysis.extensions.FirAdditionalCheckersExtension.Factory { XamlNameCheckers(it, pages) }
    }
}

private class XamlDeclarations(session: FirSession, private val pages: Map<ClassId, WinUIXamlPageDeclaration>, private val framework: XamlFramework) :
    FirDeclarationGenerationExtension(session) {
    override fun getCallableNamesForClass(classSymbol: FirClassSymbol<*>, context: MemberGenerationContext): Set<Name> {
        val page = pages[classSymbol.classId] ?: return emptySet()
        val exposeHandle = page.hasCompiledBindings() &&
            context.declaredScope?.getProperties(xamlHandleName).isNullOrEmpty()
        return (if (exposeHandle) setOf(xamlHandleName) else emptySet()) +
            page.connections.mapNotNull { it.storageName()?.let(Name::identifier) }.toSet() +
            page.properties.map { Name.identifier(it.name) } +
            page.properties.filterNot { it.isReadOnly }.map { it.eventStorageName() } +
            page.properties.flatMap { it.eventFunctions() } +
            setOf(xamlStateName, xamlConnectionStateName, xamlConstructionName, xamlLoadName, xamlInitializeName, xamlDesignConnectionsName, xamlDesignConnectName, xamlConnectName, xamlBindingName) +
            if (page.hasCompiledBindings()) setOf(xamlBindingStateName, xamlUpdateBindingsName, xamlBindingsChangedName,
                xamlBindingsLoadingName, xamlBindingsUnloadedName, xamlRefreshBindingsName, xamlDesignBindingsName, xamlStopDesignBindingsName, xamlPageBindingConnectName) + page.bindBackNames() +
                (if (page.hasTemplateScopes()) xamlScopeNames else emptySet()) else emptySet()
    }

    override fun generateProperties(callableId: CallableId, context: MemberGenerationContext?): List<FirPropertySymbol> {
        val owner = context?.owner ?: return emptyList()
        val page = pages[owner.classId] ?: return emptyList()
        val name = callableId.callableName
        val property = page.properties.singleOrNull { it.name == name.asString() }
        if (property != null) {
            val exact = ClassId.topLevel(FqName(property.typeName))
            val id = if (session.symbolProvider.getClassLikeSymbolByClassId(exact) is FirClassSymbol<*>) exact
                else xamlTypeClassId(property.typeName)
            return listOf(createMemberProperty(owner, XamlDeclarationKey, name,
                id.createConeType(session, nullable = !property.isValueType), isVal = property.isReadOnly).symbol)
        }
        if (page.properties.any { !it.isReadOnly && it.eventStorageName() == name }) {
            return listOf(createMemberProperty(owner, XamlDeclarationKey, name, xamlPropertyEventId.createConeType(session)) {
                visibility = Visibilities.Private
            }.symbol)
        }
        val element = page.connections.singleOrNull { it.storageName() == name.asString() }
        if (element == null && name == xamlHandleName && page.hasCompiledBindings()) {
            return listOf(createMemberProperty(owner, XamlDeclarationKey, name,
                xamlHandleId.createConeType(session), hasBackingField = false).symbol)
        }
        val state = name == xamlStateName
        val type = if (state) xamlStateId else if (name == xamlBindingStateName) xamlBindingStateId
            else if (name == xamlConnectionStateName) xamlConnectionStateId
            else element?.typeName?.let(::xamlProjectionClassId) ?: return emptyList()
        return listOf(createMemberProperty(owner, XamlDeclarationKey, name, type.createConeType(session)) {
            visibility = when {
                state || name == xamlBindingStateName || element?.fieldName == null -> Visibilities.Private
                else -> when (element.fieldModifier) {
                    "internal" -> Visibilities.Internal
                    "private" -> Visibilities.Private
                    "protected" -> Visibilities.Protected
                    else -> Visibilities.Public
                }
            }
        }.symbol)
    }

    override fun generateFunctions(callableId: CallableId, context: MemberGenerationContext?): List<FirNamedFunctionSymbol> {
        val owner = context?.owner ?: return emptyList()
        val page = pages[owner.classId] ?: return emptyList()
        val name = callableId.callableName
        if (page.properties.any { name in it.eventFunctions() }) {
            // PropertyChangedEventHandler is a typealias to EventHandler<Args>,
            // so FIR must construct the expanded delegate type.
            val args = xamlProjectionClassId(framework.xamlTypeName("Data.PropertyChangedEventArgs"))
                .createConeType(session)
            val handler = ClassId.topLevel(FqName("windows.foundation.EventHandler"))
                .createConeType(session, typeArguments = arrayOf(args))
            return listOf(createMemberFunction(owner, XamlDeclarationKey, name, session.builtinTypes.unitType.coneType) {
                valueParameter(Name.identifier("handler"), handler)
            }.symbol)
        }
        if (name in xamlScopeNames && page.hasTemplateScopes()) {
            return listOf(createMemberFunction(owner, XamlDeclarationKey, name,
                if (name == xamlScopeCreateName) session.builtinTypes.nullableAnyType.coneType else session.builtinTypes.unitType.coneType) {
                status { isOverride = true }
                if (name != xamlScopeCreateName) valueParameter(Name.identifier("scope"), xamlBindingScopeId.createConeType(session))
                if (name == xamlScopeUpdateName) valueParameter(Name.identifier("initial"), session.builtinTypes.booleanType.coneType)
                else valueParameter(Name.identifier(if (name == xamlScopeWriteBackName) "bindingId" else "connectionId"), session.builtinTypes.intType.coneType)
                if (name == xamlScopeCreateName || name == xamlScopeConnectName) valueParameter(Name.identifier("target"), session.builtinTypes.nullableAnyType.coneType)
            }.symbol)
        }
        val bindingMethod = page.hasCompiledBindings() && name in setOf(xamlUpdateBindingsName, xamlBindingsChangedName,
            xamlBindingsLoadingName, xamlBindingsUnloadedName, xamlRefreshBindingsName, xamlDesignBindingsName, xamlStopDesignBindingsName, xamlPageBindingConnectName) + page.bindBackNames()
        if (!bindingMethod && name !in setOf(xamlLoadName, xamlInitializeName, xamlConstructionName, xamlDesignConnectionsName, xamlDesignConnectName, xamlConnectName, xamlBindingName)) return emptyList()
        val result = if (name == xamlDesignConnectionsName) session.builtinTypes.stringType.coneType
            else if (name == xamlBindingName) xamlConnectorId(framework).createConeType(session, nullable = true)
            else session.builtinTypes.unitType.coneType
        return listOf(createMemberFunction(owner, XamlDeclarationKey, name, result) {
            if (name == xamlLoadName || (bindingMethod && name !in setOf(xamlRefreshBindingsName, xamlDesignBindingsName, xamlStopDesignBindingsName, xamlPageBindingConnectName))) visibility = Visibilities.Private
            if (name == xamlDesignBindingsName) valueParameter(Name.identifier("suppressed"), session.builtinTypes.stringType.coneType)
            if (name in setOf(xamlDesignBindingsName, xamlStopDesignBindingsName)) status { isOverride = true }
            if (name == xamlUpdateBindingsName) valueParameter(Name.identifier("initial"), session.builtinTypes.booleanType.coneType)
            if (name in setOf(xamlBindingsChangedName, xamlBindingsLoadingName, xamlBindingsUnloadedName) + page.bindBackNames()) {
                valueParameter(Name.identifier("sender"), session.builtinTypes.nullableAnyType.coneType)
                valueParameter(Name.identifier("args"), session.builtinTypes.nullableAnyType.coneType)
            }
            if (name in setOf(xamlDesignConnectionsName, xamlDesignConnectName)) status { isOverride = true }
            if (name == xamlDesignConnectName) {
                valueParameter(Name.identifier("connectionId"), session.builtinTypes.intType.coneType)
                valueParameter(Name.identifier("target"), session.builtinTypes.nullableAnyType.coneType)
            }
            if (name == xamlInitializeName || name == xamlConstructionName) status { isOverride = true }
            if (name == xamlConnectName || name == xamlBindingName || name == xamlPageBindingConnectName) {
                status { isOverride = true }
                valueParameter(Name.identifier("connectionId"), session.builtinTypes.intType.coneType)
                valueParameter(Name.identifier("target"), session.builtinTypes.nullableAnyType.coneType)
            }
        }.apply {
            // Overrides are new declarations: preserve the runtime's internal API
            // diagnostic in FIR/IDE analysis and in emitted JVM/Native metadata.
            if (name in setOf(xamlDesignConnectionsName, xamlDesignConnectName, xamlDesignBindingsName, xamlStopDesignBindingsName)) {
                replaceAnnotations(annotations + buildAnnotation {
                    annotationTypeRef = ClassId.topLevel(FqName("io.github.composefluent.winrt.runtime.InternalWinRTApi"))
                        .createConeType(session).toFirResolvedTypeRef()
                    argumentMapping = FirEmptyAnnotationArgumentMapping
                })
            }
        }.symbol)
    }
}

private class XamlSupertypes(session: FirSession, private val pages: Map<ClassId, WinUIXamlPageDeclaration>, private val framework: XamlFramework) : FirSupertypeGenerationExtension(session) {
    override fun needTransformSupertypes(declaration: FirClassLikeDeclaration) = declaration.symbol.classId in pages
    override fun computeAdditionalSupertypes(classLikeDeclaration: FirClassLikeDeclaration,
        resolvedSupertypes: List<FirResolvedTypeRef>, typeResolver: TypeResolveService): List<ConeKotlinType> =
        (framework.xamlComponentInterfaceNames.map(::xamlProjectionClassId) + listOf(xamlComponentId) +
            (if (pages[classLikeDeclaration.symbol.classId]?.hasCompiledBindings() == true) listOf(xamlPageBindingOwnerId) else emptyList()) +
            (if (pages[classLikeDeclaration.symbol.classId]?.hasTemplateScopes() == true) listOf(xamlBindingScopeOwnerId) else emptyList()))
            .filterNot { id -> resolvedSupertypes.any { it.coneType.classId == id } }
            .map { it.createConeType(session) }
}
