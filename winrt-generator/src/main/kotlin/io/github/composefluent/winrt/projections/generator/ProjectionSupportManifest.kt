package io.github.composefluent.winrt.projections.generator

import io.github.composefluent.winrt.compiler.callsites.WinRTProjectionSupportLayout
import io.github.composefluent.winrt.metadata.xamlComponentResourceDictionaryTypes
import io.github.composefluent.winrt.metadata.WinRTMetadataModel
import io.github.composefluent.winrt.metadata.WinRTMetadataProjectionInventory
import io.github.composefluent.winrt.metadata.WinRTNamespaceAddition
import com.squareup.kotlinpoet.ClassName
import com.squareup.kotlinpoet.FileSpec
import com.squareup.kotlinpoet.FunSpec
import com.squareup.kotlinpoet.KModifier

internal fun KotlinProjectionSupportRenderer.collectSourceAdditionCallSites(
    model: WinRTMetadataModel,
    inventory: WinRTMetadataProjectionInventory,
    modulePlatformAbiCalls: KotlinModulePlatformAbiCallSupport,
) {
    val comInteropAdaptersByTypeName = inventory.namespaceAdditions
        .flatMap(WinRTNamespaceAddition::comInteropAdapters)
        .associateBy { adapter -> adapter.projectedTypeName }
    inventory.namespaceAdditions
        .flatMap(WinRTNamespaceAddition::generatedTypeNames)
        .distinct()
        .sorted()
        .forEach { typeName ->
            comInteropAdaptersByTypeName[typeName]
                ?.let { adapter ->
                    KotlinComInteropSourceRenderer(typeRenderer, modulePlatformAbiCalls)
                        .collectCallSites(adapter, model)
                }
                ?: when (typeName) {
                    "winrt.interop.WindowNative", "winrt.interop.InitializeWithWindow" -> {
                        modulePlatformAbiCalls.registerOverlayCall(typeRenderer.composeTypedProjectionCallSite(
                            prepareWindowInteropCall(typeName), modulePlatformAbiCalls,
                        ))
                    }
                    else -> Unit
                }
        }
}

internal fun KotlinProjectionSupportRenderer.renderProjectionSupportAnchors(
    supportOwnerIdentity: String?,
    registrationCount: Int,
    runtimeClassRegistration: String?,
    emptyReference: Boolean,
): List<KotlinProjectionFile> {
    val projectionSupportAnchorShardCount = WinRTProjectionSupportLayout.anchorFileCount(registrationCount) - 1
    val baseFileName = winRTProjectionSupportAnchorFileName(supportOwnerIdentity)
    return (listOf(baseFileName) + (0 until projectionSupportAnchorShardCount).map { index ->
        "${baseFileName}_${index.toString().padStart(3, '0')}"
    }).map { fileName ->
        // The empty reference contains only a stub. Keep its ownership marker
        // without importing InternalWinRTApi into a runtime-free KLIB.
        val anchor = if (emptyReference) {
            FileSpec.builder(SUPPORT_PACKAGE, fileName).addAnnotation(generatedProjectionSuppressAnnotation())
        } else supportFileSpec(fileName)
        supportFile(
            "$fileName.kt",
            anchor.addFileComment("Owner-scoped compiler-plugin anchor for generated projection support initializers.")
                .apply {
                    if (fileName == baseFileName) {
                        if (runtimeClassRegistration != null) addRuntimeClassRegistration(runtimeClassRegistration)
                        // A source declaration gives Native consumers a serialized KLIB symbol.
                        // Its intrinsic is lowered to the owning module's registration pass.
                        addFunction(
                            FunSpec.builder("${baseFileName}Initialize")
                                .addAnnotation(PublishedApi::class)
                                .addModifiers(KModifier.INTERNAL)
                                .addStatement(
                                    "%T.ensureInitialized()",
                                    ClassName("io.github.composefluent.winrt.runtime", "WinRTProjectionSupportIntrinsic"),
                                )
                                .build(),
                        )
                    }
                }
                .build(),
        )
    }
}

internal fun KotlinProjectionSupportRenderer.renderProjectionExtensions(
    planNames: Set<String>,
    demand: NativeInstanceMemberDemand? = null,
    plans: List<KotlinTypeProjectionPlan> = emptyList(),
    staticMembers: Set<String>? = null,
): List<KotlinProjectionFile> =
    listOfNotNull(
        bufferExtensions(planNames, demand),
        streamExtensions(planNames, demand),
        coreDispatcherAddition(planNames, demand),
        enqueueAsyncAddition("Microsoft.UI.Dispatching", planNames, demand),
        enqueueAsyncAddition("Windows.System", planNames, demand),
    ) + typeRenderer.xamlExtensions(planNames, plans, demand, staticMembers)

internal fun KotlinProjectionSupportRenderer.renderDispatcherQueueSynchronizationContextAdditions(planNames: Set<String>): List<KotlinProjectionFile> =
    listOfNotNull(
        dispatcherQueueSynchronizationContextAddition(
            dispatcherQueueTypeName = "Microsoft.UI.Dispatching.DispatcherQueue",
            dispatcherQueueHandlerTypeName = "Microsoft.UI.Dispatching.DispatcherQueueHandler",
            planNames = planNames,
        ),
        dispatcherQueueSynchronizationContextAddition(
            dispatcherQueueTypeName = "Windows.System.DispatcherQueue",
            dispatcherQueueHandlerTypeName = "Windows.System.DispatcherQueueHandler",
            planNames = planNames,
        ),
    )

private fun bufferExtensions(planNames: Set<String>, demand: NativeInstanceMemberDemand?): KotlinProjectionFile? {
    val type = "Windows.Storage.Streams.IBuffer"
    if (type !in planNames || demand?.retain(type, "length") == false || demand?.retain(type, "capacity") == false) return null
    val packageName = projectionClassNameForQualifiedName(type).packageName
    val source = buildString {
        appendLine("""
            @file:Suppress("$KOTLIN_WINRT_GENERATED_SUPPRESS_MARKER")
            @file:OptIn(io.github.composefluent.winrt.runtime.InternalWinRTApi::class)

            package $packageName

            import io.github.composefluent.winrt.runtime.copyWinRTBufferFrom
            import io.github.composefluent.winrt.runtime.copyWinRTBufferTo
            import io.github.composefluent.winrt.runtime.readWinRTBuffer

            public fun IBuffer.toByteArray(): ByteArray = readWinRTBuffer(this, length)

            public fun IBuffer.copyTo(
              destination: ByteArray,
              destinationOffset: Int = 0,
              sourceOffset: Int = 0,
              count: Int = length.toInt() - sourceOffset,
            ) {
              copyWinRTBufferTo(this, length, destination, destinationOffset, sourceOffset, count)
            }

            public fun IBuffer.copyFrom(
              source: ByteArray,
              sourceOffset: Int = 0,
              count: Int = source.size - sourceOffset,
            ) {
              copyWinRTBufferFrom(this, capacity, source, sourceOffset, count)
              length = count.toUInt()
            }
        """.trimIndent())
        val concrete = "Windows.Storage.Streams.Buffer"
        if (concrete in planNames && demand?.retainsFactories(concrete) != false) {
            appendLine()
            appendLine("""
                public fun ByteArray.toWinRTBuffer(offset: Int = 0, count: Int = size - offset): Buffer {
                  require(offset in 0..size && count in 0..(size - offset)) { "Invalid ByteArray range." }
                  val buffer = Buffer(count.toUInt())
                  try {
                    buffer.copyFrom(this, offset, count)
                    return buffer
                  } catch (failure: Throwable) {
                    buffer.nativeObject.close()
                    throw failure
                  }
                }
            """.trimIndent())
        }
    }
    return KotlinProjectionFile(
        relativePath = "${packageName.replace('.', '/')}/WinRTBufferExtensions.kt",
        packageName = packageName,
        contents = source,
    )
}

private fun coreDispatcherAddition(planNames: Set<String>, demand: NativeInstanceMemberDemand?): KotlinProjectionFile? {
    if ("Windows.UI.Core.CoreDispatcher" !in planNames ||
        demand?.retain("Windows.UI.Core.CoreDispatcher", "runAsync") == false ||
        "Windows.UI.Core.DispatchedHandler" !in planNames ||
        "Windows.UI.Core.CoreDispatcherPriority" !in planNames
    ) return null
    val packageName = projectionClassNameForQualifiedName("Windows.UI.Core.CoreDispatcher").packageName
    return KotlinProjectionFile(
        relativePath = "${packageName.replace('.', '/')}/CoreDispatcherCoroutineDispatcher.kt",
        packageName = packageName,
        contents = """
            @file:Suppress("$KOTLIN_WINRT_GENERATED_SUPPRESS_MARKER")

            package $packageName

            import kotlin.coroutines.CoroutineContext
            import kotlinx.coroutines.CoroutineDispatcher
            import kotlinx.coroutines.Runnable

            public class CoreDispatcherCoroutineDispatcher(
              private val dispatcher: CoreDispatcher,
            ) : CoroutineDispatcher() {
              override fun dispatch(context: CoroutineContext, block: Runnable) {
                dispatcher.runAsync(CoreDispatcherPriority.Normal, DispatchedHandler(block::run))
              }
            }

            public fun CoreDispatcher.asCoroutineDispatcher(): CoreDispatcherCoroutineDispatcher =
              CoreDispatcherCoroutineDispatcher(this)
        """.trimIndent() + "\n",
    )
}

private fun enqueueAsyncAddition(
    namespace: String,
    names: Set<String>,
    demand: NativeInstanceMemberDemand?,
): KotlinProjectionFile? {
    val queue = "$namespace.DispatcherQueue"
    if (queue !in names || "$namespace.DispatcherQueuePriority" !in names || "$namespace.DispatcherQueueHandler" !in names ||
        demand?.usesExtension(queue, "enqueueAsync") == false || demand?.retain(queue, "tryEnqueue") == false) return null
    val pkg = projectionClassNameForQualifiedName(queue).packageName
    return KotlinProjectionFile(
        relativePath = "${pkg.replace('.', '/')}/DispatcherQueueExtensions.kt",
        packageName = pkg,
        contents = """
            @file:Suppress("$KOTLIN_WINRT_GENERATED_SUPPRESS_MARKER")

            package $pkg

            import kotlin.coroutines.cancellation.CancellationException
            import kotlinx.coroutines.suspendCancellableCoroutine

            /** Always posts to this queue. Cancellation skips work that has not started. */
            public suspend fun <T> DispatcherQueue.enqueueAsync(
              priority: DispatcherQueuePriority = DispatcherQueuePriority.Normal,
              block: () -> T,
            ): T = suspendCancellableCoroutine { continuation ->
              val accepted = tryEnqueue(priority) {
                if (continuation.isActive) continuation.resumeWith(runCatching(block))
              }
              if (!accepted) continuation.cancel(CancellationException("DispatcherQueue rejected enqueued work."))
            }
        """.trimIndent() + "\n",
    )
}

private fun KotlinProjectionSupportRenderer.dispatcherQueueSynchronizationContextAddition(
    dispatcherQueueTypeName: String,
    dispatcherQueueHandlerTypeName: String,
    planNames: Set<String>,
): KotlinProjectionFile? {
    if (dispatcherQueueTypeName !in planNames || dispatcherQueueHandlerTypeName !in planNames) {
        return null
    }
    val dispatcherQueueType = projectionClassNameForQualifiedName(dispatcherQueueTypeName)
    val dispatcherQueueHandlerType = projectionClassNameForQualifiedName(dispatcherQueueHandlerTypeName)
    val packageName = dispatcherQueueType.packageName
    val contents = """
            package $packageName

            import io.github.composefluent.winrt.runtime.ExceptionHelpers
            import io.github.composefluent.winrt.runtime.InternalWinRTApi
            import io.github.composefluent.winrt.runtime.WinRTDispatcherQueueSupport
            import kotlin.coroutines.CoroutineContext
            import kotlinx.coroutines.CoroutineDispatcher
            import kotlinx.coroutines.Runnable

            /** Coalesces posts through one reusable WinRT handler. */
            @OptIn(InternalWinRTApi::class)
            public class DispatcherQueueCoroutineDispatcher(
              private val dispatcherQueue: ${dispatcherQueueType.simpleName},
            ) : CoroutineDispatcher() {
              private val posts = WinRTDispatcherQueueSupport()
              private val drainHandler: ${dispatcherQueueHandlerType.simpleName} = ${dispatcherQueueHandlerType.simpleName}(posts::drain)
              private val enqueue = { dispatcherQueue.tryEnqueue(drainHandler) }

              override fun dispatch(context: CoroutineContext, block: Runnable) {
                if (!post { block.run() }) {
                  ExceptionHelpers.reportUnhandledError(
                    IllegalStateException("DispatcherQueue.TryEnqueue returned false."),
                  )
                }
              }

              public fun post(action: () -> Unit): Boolean = posts.post(action, enqueue)

              public fun createCopy(): DispatcherQueueCoroutineDispatcher =
                DispatcherQueueCoroutineDispatcher(dispatcherQueue)
            }

            public fun ${dispatcherQueueType.simpleName}.asCoroutineDispatcher(): DispatcherQueueCoroutineDispatcher =
              DispatcherQueueCoroutineDispatcher(this)
        """.trimIndent() + "\n"
    return KotlinProjectionFile(
        relativePath = "${packageName.replace('.', '/')}/DispatcherQueueCoroutineDispatcher.kt",
        packageName = packageName,
        contents = contents,
    )
}

internal fun KotlinProjectionSupportRenderer.renderWinUIXamlComponentResourceInput(
    resourceDictionaryRuntimeClassNames: List<String>,
): KotlinProjectionFile? {
    if (resourceDictionaryRuntimeClassNames.isEmpty()) {
        return null
    }
    return KotlinProjectionFile(
        relativePath = "kotlin-winrt-support/xaml-component-resources.tsv",
        packageName = "",
        contents = resourceDictionaryRuntimeClassNames.joinToString(
            separator = "\n",
            postfix = "\n",
            prefix = "runtimeClassName\n",
        ),
    )
}

internal fun KotlinProjectionSupportRenderer.winUIXamlComponentResourceDictionaryRuntimeClassNames(
    model: WinRTMetadataModel,
    plans: List<KotlinTypeProjectionPlan>,
): List<String> {
    return model.xamlComponentResourceDictionaryTypes(plans.mapTo(mutableSetOf()) { it.type.qualifiedName })
}

internal fun KotlinProjectionSupportRenderer.renderTypeShapeDescriptorCompilerInput(plans: List<KotlinTypeProjectionPlan>): KotlinProjectionFile? {
    if (plans.isEmpty()) return null
    return KotlinProjectionFile(
        relativePath = "kotlin-winrt-support/type-shape-descriptors.tsv",
        packageName = "",
        contents = buildString {
            append("projectedTypeName\tkey\tvalue\n")
            plans.sortedBy { it.type.qualifiedName }.forEach { plan ->
                appendTypeShapeDescriptor(plan, visibilityOnlyTypeDescriptors)
            }
        },
    )
}

internal fun KotlinProjectionSupportRenderer.renderCompilerSupportManifest(
    xamlComponentResourceEntries: Int,
    registrarEntries: Int,
    supportOwnerIdentity: String?,
): KotlinProjectionFile? {
    val rows = listOfNotNull(
        compilerSupportManifestRow(
            kind = "projection-registrar",
            className = WINRT_PROJECTION_SUPPORT_INTRINSIC_CLASS_NAME.canonicalName,
            sourceFile = "projection-registrar.tsv",
            entries = registrarEntries,
            owner = supportOwnerIdentity.orEmpty(),
        ),
        compilerSupportManifestRow(
            kind = "xaml-component-resource",
            className = "$SUPPORT_PACKAGE.WinUIXamlComponentResources",
            sourceFile = "xaml-component-resources.tsv",
            entries = xamlComponentResourceEntries,
            owner = supportOwnerIdentity.orEmpty(),
        ),
    )
    if (rows.isEmpty()) {
        return null
    }
    return KotlinProjectionFile(
        relativePath = "kotlin-winrt-support/compiler-support.tsv",
        packageName = "",
        contents = rows.joinToString(
            separator = "\n",
            postfix = "\n",
            prefix = "kind\tclassName\tsourceFile\tentries\towner\n",
        ),
    )
}

private fun KotlinProjectionSupportRenderer.compilerSupportManifestRow(
    kind: String,
    className: String,
    sourceFile: String,
    entries: Int,
    owner: String,
): String? =
    if (entries == 0) {
        null
    } else {
        listOf(kind, className, sourceFile, entries.toString(), owner).joinToString("\t")
    }

internal fun KotlinProjectionSupportRenderer.supportEntryClassName(
    baseName: String,
    ownerScopedContainerName: String,
    defaultContainerName: String,
): ClassName = ClassName(
    SUPPORT_PACKAGE,
    baseName + ownerScopedContainerName.removePrefix(defaultContainerName),
)
