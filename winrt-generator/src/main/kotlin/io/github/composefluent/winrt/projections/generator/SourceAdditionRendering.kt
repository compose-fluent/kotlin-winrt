package io.github.composefluent.winrt.projections.generator

import io.github.composefluent.winrt.compiler.NativeProjectionEvidence
import io.github.composefluent.winrt.metadata.WinRTMetadataModel
import io.github.composefluent.winrt.metadata.WinRTMetadataProjectionInventory
import io.github.composefluent.winrt.metadata.WinRTNamespaceAddition
import io.github.composefluent.winrt.runtime.Guid
import com.squareup.kotlinpoet.ClassName
import com.squareup.kotlinpoet.CodeBlock
import com.squareup.kotlinpoet.FunSpec
import com.squareup.kotlinpoet.KModifier
import com.squareup.kotlinpoet.ParameterizedTypeName.Companion.parameterizedBy
import com.squareup.kotlinpoet.PropertySpec
import com.squareup.kotlinpoet.TypeSpec
import com.squareup.kotlinpoet.UNIT
import com.squareup.kotlinpoet.asClassName

internal fun KotlinProjectionSupportRenderer.renderNamespaceAdditions(
    inventory: WinRTMetadataProjectionInventory,
    namespaceAdditionsClassName: ClassName,
): KotlinProjectionFile? {
    if (inventory.namespaceAdditions.isEmpty()) {
        return null
    }
    val entryClass = supportEntryClassName(
        baseName = "NamespaceAdditionEntry",
        ownerScopedContainerName = namespaceAdditionsClassName.simpleName,
        defaultContainerName = WINRT_NAMESPACE_ADDITIONS_CLASS_NAME.simpleName,
    )
    val fileSpec = supportFileSpec(namespaceAdditionsClassName.simpleName)
        .addType(
            dataClass(
                className = entryClass.simpleName,
                fields = listOf(
                    "namespace" to stringTypeName(),
                    "kind" to stringTypeName(),
                    "sourceFiles" to stringListTypeName(),
                    "generatedTypeNames" to stringListTypeName(),
                ),
            ),
        )
        .addType(
            TypeSpec.objectBuilder(namespaceAdditionsClassName.simpleName)
                .addModifiers(KModifier.INTERNAL)
                .addProperty(
                    PropertySpec.builder("ENTRIES", List::class.asClassName().parameterizedBy(entryClass))
                        .addJvmFieldAnnotation()
                        .initializer(namespaceAdditionEntriesCode(inventory, entryClass))
                        .build(),
                )
                .addProperty(
                    PropertySpec.builder("ENTRIES_BY_NAMESPACE", Map::class.asClassName().parameterizedBy(stringTypeName(), entryClass))
                        .addJvmFieldAnnotation()
                        .initializer("ENTRIES.associateBy({ it.namespace })")
                        .build(),
                )
                .addFunction(
                    FunSpec.builder("entryForNamespace")
                        .addParameter("namespace", String::class)
                        .returns(entryClass.copy(nullable = true))
                        .addStatement("return ENTRIES_BY_NAMESPACE[namespace]")
                        .build(),
                )
                .addFunction(
                    FunSpec.builder("installNamespaceAdditions")
                        .addParameter("install", Function1::class.asClassName().parameterizedBy(entryClass, UNIT))
                        .addStatement("ENTRIES.forEach(install)")
                        .build(),
                )
                .build(),
        )
        .build()
    return supportFile("${namespaceAdditionsClassName.simpleName}.kt", fileSpec)
}

internal fun KotlinProjectionSupportRenderer.businessOverlays(
    model: WinRTMetadataModel,
    inventory: WinRTMetadataProjectionInventory,
    names: Set<String>,
): List<KotlinProjectionFile> =
    renderSourceAdditionFiles(model, inventory, inlineOnlyModulePlatformAbiCallSupport(), nativeOverlay = true)
        .filterNot { isProjectionImplementationSourceHeader(it.contents.lineSequence().take(32).toList()) } +
        renderDispatcherQueueSynchronizationContextAdditions(names)

internal fun KotlinProjectionSupportRenderer.renderSourceAdditionFiles(
    model: WinRTMetadataModel,
    inventory: WinRTMetadataProjectionInventory,
    modulePlatformAbiCalls: KotlinModulePlatformAbiCallSupport,
    nativeOverlay: Boolean = false,
): List<KotlinProjectionFile> {
    // Only standalone object files with no eager initializers may opt in.
    val lazyObjectHeader = if (nativeOverlay)
        "@file:Suppress(\"${NativeProjectionEvidence.LAZY_OBJECT_MARKER}\")\n\n" else ""
    val comInteropAdaptersByTypeName = inventory.namespaceAdditions
        .flatMap(WinRTNamespaceAddition::comInteropAdapters)
        .associateBy { adapter -> adapter.projectedTypeName }
    return inventory.namespaceAdditions
        .flatMap(WinRTNamespaceAddition::generatedTypeNames)
        .distinct()
        .sorted()
        .mapNotNull { typeName ->
            comInteropAdaptersByTypeName[typeName]
                ?.let { adapter ->
                    KotlinComInteropSourceRenderer(typeRenderer, modulePlatformAbiCalls).render(adapter, model)
                }
                ?: renderSourceAdditionFile(typeName, modulePlatformAbiCalls, lazyObjectHeader)
        }.map { file ->
            // COM interop overlays are raw source strings, outside the KotlinPoet file builder.
            file.copy(contents = "@file:OptIn(io.github.composefluent.winrt.runtime.InternalWinRTApi::class)\n\n" + file.contents)
        }
}

internal fun KotlinProjectionSupportRenderer.renderSourceAdditionCompilerInput(inventory: WinRTMetadataProjectionInventory): KotlinProjectionFile? {
    val generatedTypeNames = inventory.namespaceAdditions
        .flatMap(WinRTNamespaceAddition::generatedTypeNames)
        .distinct()
        .sorted()
    if (generatedTypeNames.isEmpty()) {
        return null
    }
    return KotlinProjectionFile(
        relativePath = "kotlin-winrt-support/source-additions.tsv",
        packageName = "",
        contents = generatedTypeNames.joinToString(
            separator = "\n",
            prefix = "generatedTypeName\n",
            postfix = "\n",
        ),
    )
}

private fun KotlinProjectionSupportRenderer.renderSourceAdditionFile(
    typeName: String,
    modulePlatformAbiCalls: KotlinModulePlatformAbiCallSupport,
    lazyObjectHeader: String,
): KotlinProjectionFile? =
    when (typeName) {
        "winrt.interop.WindowNative" -> KotlinProjectionFile(
            relativePath = "winrt/interop/WindowNative.kt",
            packageName = "winrt.interop",
            contents = lazyObjectHeader + winRTInteropWindowNativeSource(modulePlatformAbiCalls),
        )
        "winrt.interop.InitializeWithWindow" -> KotlinProjectionFile(
            relativePath = "winrt/interop/InitializeWithWindow.kt",
            packageName = "winrt.interop",
            contents = lazyObjectHeader + winRTInteropInitializeWithWindowSource(modulePlatformAbiCalls),
        )
        "microsoft.ui.Win32Interop" -> KotlinProjectionFile(
            relativePath = "microsoft/ui/Win32Interop.kt",
            packageName = "microsoft.ui",
            contents = microsoftUiWin32InteropSource(),
        )
        else -> null
    }

internal fun KotlinProjectionSupportRenderer.prepareWindowInteropCall(typeName: String): KotlinProjectionAbiCallPlan =
    requireNotNull(typeRenderer.buildAbiCallPlan(
        returnBinding = if (typeName == "winrt.interop.WindowNative") typeRenderer.renderAbiTypeBinding("RawAddress")
            else KotlinProjectionAbiTypeBinding(KotlinProjectionAbiValueKind.Unit, "Unit"),
        parameterBindings = if (typeName == "winrt.interop.WindowNative") emptyList()
            else listOf(KotlinProjectionAbiParameterBinding("hwnd", typeRenderer.renderAbiTypeBinding("RawAddress"))),
    ))

private fun KotlinProjectionSupportRenderer.winRTInteropWindowNativeSource(
    modulePlatformAbiCalls: KotlinModulePlatformAbiCallSupport,
): String {
    val invocation = modulePlatformAbiCalls.typedInvocation(
        referenceExpression = "reference",
        slotExpression = CodeBlock.of("3"),
        invocation = typeRenderer.composeTypedProjectionCallSite(
            prepareWindowInteropCall("winrt.interop.WindowNative"), modulePlatformAbiCalls,
        ),
    )
    return """
        package winrt.interop

        import io.github.composefluent.winrt.runtime.Guid
        import io.github.composefluent.winrt.runtime.IUnknownReference
        import io.github.composefluent.winrt.runtime.PlatformAbi
        import io.github.composefluent.winrt.runtime.RawAddress
        import io.github.composefluent.winrt.runtime.winRTProjectionMarshaler

        public object WindowNative {
            private val I_WINDOW_NATIVE_IID: Guid = Guid("EECDBF0E-BAE9-4CB6-A68E-9598E1CB57BB")

            public fun getWindowHandle(target: Any): RawAddress =
                winRTProjectionMarshaler(target, "WinRT.Interop.IWindowNative", I_WINDOW_NATIVE_IID).use { marshaler ->
                    IUnknownReference(
                        pointer = marshaler.abi.asRawComPtr(),
                        interfaceId = I_WINDOW_NATIVE_IID,
                        preventReleaseOnDispose = true,
                    ).use { reference ->
${invocation.toString().prependIndent("                        ")}
                    }
                }
        }
        """.trimIndent() + "\n"
}

private fun KotlinProjectionSupportRenderer.winRTInteropInitializeWithWindowSource(
    modulePlatformAbiCalls: KotlinModulePlatformAbiCallSupport,
): String {
    val invocation = modulePlatformAbiCalls.typedInvocation(
        referenceExpression = "reference",
        slotExpression = CodeBlock.of("3"),
        invocation = typeRenderer.composeTypedProjectionCallSite(
            prepareWindowInteropCall("winrt.interop.InitializeWithWindow"), modulePlatformAbiCalls,
        ),
    )
    return """
        package winrt.interop

        import io.github.composefluent.winrt.runtime.Guid
        import io.github.composefluent.winrt.runtime.IUnknownReference
        import io.github.composefluent.winrt.runtime.PlatformAbi
        import io.github.composefluent.winrt.runtime.RawAddress
        import io.github.composefluent.winrt.runtime.winRTProjectionMarshaler

        public object InitializeWithWindow {
            private val I_INITIALIZE_WITH_WINDOW_IID: Guid = Guid("3E68D4BD-7135-4D10-8018-9FB6D9F33FA1")

            public fun initialize(target: Any, hwnd: RawAddress) {
                winRTProjectionMarshaler(target, "WinRT.Interop.IInitializeWithWindow", I_INITIALIZE_WITH_WINDOW_IID).use { marshaler ->
                    IUnknownReference(
                        pointer = marshaler.abi.asRawComPtr(),
                        interfaceId = I_INITIALIZE_WITH_WINDOW_IID,
                        preventReleaseOnDispose = true,
                    ).use { reference ->
${invocation.toString().prependIndent("                        ")}
                    }
                }
            }
        }
        """.trimIndent() + "\n"
}

private fun KotlinProjectionSupportRenderer.microsoftUiWin32InteropSource(): String =
    """
        package microsoft.ui

        import io.github.composefluent.winrt.runtime.PlatformAbi
        import io.github.composefluent.winrt.runtime.RawAddress
        import io.github.composefluent.winrt.runtime.WinRTNativeExportInvoker
        import io.github.composefluent.winrt.runtime.WinRTPlatformApi
        import io.github.composefluent.winrt.runtime.checkSucceededRaw

        public object Win32Interop {
            public fun getWindowIdFromWindow(hwnd: RawAddress): WindowId =
                PlatformAbi.confinedScope().use { scope ->
                    requireStruct8("WindowId", WindowId.Metadata.layout.sizeBytes)
                    val resultOut = PlatformAbi.allocateBytes(scope, WindowId.Metadata.layout.sizeBytes)
                    val hResult = WinRTNativeExportInvoker.invokeHResultAddressAddress(
                        frameworkUdkProcedure("Windowing_GetWindowIdFromWindow"),
                        hwnd,
                        resultOut,
                    )
                    WinRTPlatformApi.checkSucceededRaw(hResult)
                    WindowId.Metadata.fromAbi(resultOut)
                }

            public fun getWindowFromWindowId(windowId: WindowId): RawAddress =
                PlatformAbi.confinedScope().use { scope ->
                    requireStruct8("WindowId", WindowId.Metadata.layout.sizeBytes)
                    val windowIdAbi = PlatformAbi.allocateBytes(scope, WindowId.Metadata.layout.sizeBytes)
                    val resultOut = PlatformAbi.allocatePointerSlot(scope)
                    WindowId.Metadata.copyTo(windowId, windowIdAbi)
                    val hResult = WinRTNativeExportInvoker.invokeHResultStruct8Address(
                        frameworkUdkProcedure("Windowing_GetWindowFromWindowId"),
                        windowIdAbi,
                        resultOut,
                    )
                    WinRTPlatformApi.checkSucceededRaw(hResult)
                    PlatformAbi.readPointer(resultOut)
                }

            public fun getDisplayIdFromMonitor(hmonitor: RawAddress): DisplayId =
                PlatformAbi.confinedScope().use { scope ->
                    requireStruct8("DisplayId", DisplayId.Metadata.layout.sizeBytes)
                    val resultOut = PlatformAbi.allocateBytes(scope, DisplayId.Metadata.layout.sizeBytes)
                    val hResult = WinRTNativeExportInvoker.invokeHResultAddressAddress(
                        frameworkUdkProcedure("Windowing_GetDisplayIdFromMonitor"),
                        hmonitor,
                        resultOut,
                    )
                    WinRTPlatformApi.checkSucceededRaw(hResult)
                    DisplayId.Metadata.fromAbi(resultOut)
                }

            public fun getMonitorFromDisplayId(displayId: DisplayId): RawAddress =
                PlatformAbi.confinedScope().use { scope ->
                    requireStruct8("DisplayId", DisplayId.Metadata.layout.sizeBytes)
                    val displayIdAbi = PlatformAbi.allocateBytes(scope, DisplayId.Metadata.layout.sizeBytes)
                    val resultOut = PlatformAbi.allocatePointerSlot(scope)
                    DisplayId.Metadata.copyTo(displayId, displayIdAbi)
                    val hResult = WinRTNativeExportInvoker.invokeHResultStruct8Address(
                        frameworkUdkProcedure("Windowing_GetMonitorFromDisplayId"),
                        displayIdAbi,
                        resultOut,
                    )
                    WinRTPlatformApi.checkSucceededRaw(hResult)
                    PlatformAbi.readPointer(resultOut)
                }

            public fun getIconIdFromIcon(hicon: RawAddress): IconId =
                PlatformAbi.confinedScope().use { scope ->
                    requireStruct8("IconId", IconId.Metadata.layout.sizeBytes)
                    val resultOut = PlatformAbi.allocateBytes(scope, IconId.Metadata.layout.sizeBytes)
                    val hResult = WinRTNativeExportInvoker.invokeHResultAddressAddress(
                        frameworkUdkProcedure("Windowing_GetIconIdFromIcon"),
                        hicon,
                        resultOut,
                    )
                    WinRTPlatformApi.checkSucceededRaw(hResult)
                    IconId.Metadata.fromAbi(resultOut)
                }

            public fun getIconFromIconId(iconId: IconId): RawAddress =
                PlatformAbi.confinedScope().use { scope ->
                    requireStruct8("IconId", IconId.Metadata.layout.sizeBytes)
                    val iconIdAbi = PlatformAbi.allocateBytes(scope, IconId.Metadata.layout.sizeBytes)
                    val resultOut = PlatformAbi.allocatePointerSlot(scope)
                    IconId.Metadata.copyTo(iconId, iconIdAbi)
                    val hResult = WinRTNativeExportInvoker.invokeHResultStruct8Address(
                        frameworkUdkProcedure("Windowing_GetIconFromIconId"),
                        iconIdAbi,
                        resultOut,
                    )
                    WinRTPlatformApi.checkSucceededRaw(hResult)
                    PlatformAbi.readPointer(resultOut)
                }

            private fun frameworkUdkProcedure(name: String): RawAddress =
                FRAMEWORK_UDK_PROCEDURES.getValue(name)

            private fun requireStruct8(typeName: String, sizeBytes: Long) {
                require(sizeBytes == 8L) {
                    "Microsoft.UI.Win32Interop expected ${'$'}typeName to remain an 8-byte ABI value, got ${'$'}sizeBytes bytes."
                }
            }

            private val FRAMEWORK_UDK_PROCEDURES: Map<String, RawAddress> by lazy {
                val module = loadFrameworkUdk()
                val resolved = FRAMEWORK_UDK_EXPORTS.associateWith { exportName ->
                    WinRTPlatformApi.tryGetProcAddressRaw(module, exportName)
                }
                val missing = resolved.filterValues(PlatformAbi::isNull).keys
                if (missing.isNotEmpty()) {
                    WinRTPlatformApi.checkSucceededRaw(WinRTPlatformApi.lastErrorAsHResultRaw())
                    error("Missing Microsoft.Internal.FrameworkUdk.dll exports: ${'$'}{missing.joinToString()}")
                }
                resolved
            }

            private fun loadFrameworkUdk(): RawAddress {
                val module = WinRTPlatformApi.tryLoadLibraryExWRaw("Microsoft.Internal.FrameworkUdk.dll", 0)
                if (!PlatformAbi.isNull(module)) {
                    return module
                }
                WinRTPlatformApi.checkSucceededRaw(WinRTPlatformApi.lastErrorAsHResultRaw())
                error("Microsoft.Internal.FrameworkUdk.dll could not be loaded.")
            }

            private val FRAMEWORK_UDK_EXPORTS: List<String> = listOf(
                "Windowing_GetWindowIdFromWindow",
                "Windowing_GetWindowFromWindowId",
                "Windowing_GetDisplayIdFromMonitor",
                "Windowing_GetMonitorFromDisplayId",
                "Windowing_GetIconIdFromIcon",
                "Windowing_GetIconFromIconId",
            )
        }
        """.trimIndent() + "\n"
