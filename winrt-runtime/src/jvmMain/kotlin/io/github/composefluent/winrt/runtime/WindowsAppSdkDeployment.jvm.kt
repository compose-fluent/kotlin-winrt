package io.github.composefluent.winrt.runtime

import java.lang.foreign.Arena
import java.lang.foreign.FunctionDescriptor
import java.lang.foreign.Linker
import java.lang.foreign.MemoryLayout
import java.lang.foreign.MemorySegment
import java.lang.foreign.SymbolLookup
import java.lang.foreign.ValueLayout
import java.lang.invoke.MethodHandle
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlinx.io.files.Path

private val arena: Arena = Arena.ofAuto()
private val linker by lazy { Linker.nativeLinker() }
private val kernel32: SymbolLookup by lazy { SymbolLookup.libraryLookup("kernel32", Arena.global()) }
private val platformHandles = ConcurrentHashMap<Long, Any>()
private val nextPlatformHandle = AtomicLong(1)
private const val applicationManifestNameProperty: String = "kotlin.winrt.applicationManifestName"

private val actCtxLayout: MemoryLayout = MemoryLayout.structLayout(
    ValueLayout.JAVA_INT.withName("cbSize"),
    ValueLayout.JAVA_INT.withName("dwFlags"),
    ValueLayout.ADDRESS.withName("lpSource"),
    ValueLayout.JAVA_SHORT.withName("wProcessorArchitecture"),
    ValueLayout.JAVA_SHORT.withName("wLangId"),
    MemoryLayout.paddingLayout(4),
    ValueLayout.ADDRESS.withName("lpAssemblyDirectory"),
    ValueLayout.ADDRESS.withName("lpResourceName"),
    ValueLayout.ADDRESS.withName("lpApplicationName"),
    ValueLayout.ADDRESS.withName("hModule"),
)

internal actual fun platformDiscoverRuntimeAssetsRoot(anchorFileName: String): Path? =
    WinRTRuntimeAssets.discoverRuntimeAssetsRoot(anchorFileName)?.let { Path(it.toString()) }

internal actual fun platformWindowsApplicationManifestPath(root: Path): Path =
    System.getProperty(applicationManifestNameProperty)
        ?.takeIf { it.isNotBlank() }
        ?.let { name -> java.nio.file.Path.of(root.toString()).resolve(name) }
        ?.takeIf { path -> Files.isRegularFile(path) }
        ?.let { path -> Path(path.toString()) }
        ?: Files.list(java.nio.file.Path.of(root.toString())).use { stream ->
            stream
                .filter { path -> path.fileName.toString().endsWith(".exe.manifest", ignoreCase = true) }
                .sorted()
                .findFirst()
                .orElse(java.nio.file.Path.of(root.toString()).resolve("app.exe.manifest"))
                .let { path -> Path(path.toString()) }
        }

internal actual fun platformActivateWindowsManifest(manifestPath: Path): AutoCloseable =
    Arena.ofConfined().use { callArena ->
        val state = callArena.allocate(callStateLayout)
        val manifestSegment = allocateWideString(callArena, manifestPath.canonicalString())
        val actCtx = callArena.allocate(actCtxLayout)
        actCtx.set(ValueLayout.JAVA_INT, 0L, actCtxLayout.byteSize().toInt())
        actCtx.set(ValueLayout.JAVA_INT, 4L, 0)
        actCtx.set(ValueLayout.ADDRESS, 8L, manifestSegment)
        actCtx.set(ValueLayout.JAVA_SHORT, 16L, 0)
        actCtx.set(ValueLayout.JAVA_SHORT, 18L, 0)
        actCtx.set(ValueLayout.ADDRESS, 24L, MemorySegment.NULL)
        actCtx.set(ValueLayout.ADDRESS, 32L, MemorySegment.NULL)
        actCtx.set(ValueLayout.ADDRESS, 40L, MemorySegment.NULL)
        actCtx.set(ValueLayout.ADDRESS, 48L, MemorySegment.NULL)
        val handle = createActCtxW.invokeExact(state, actCtx) as MemorySegment
        if (handle.address() == -1L) {
            error("CreateActCtxW failed with GetLastError=${state.lastError()} for ${manifestPath.canonicalString()}")
        }
        val cookieOut = callArena.allocate(ValueLayout.JAVA_LONG)
        val activated = activateActCtx.invokeExact(state, handle, cookieOut) as Int
        if (activated == 0) {
            val lastError = state.lastError()
            releaseActCtx(handle)
            error("ActivateActCtx failed with GetLastError=$lastError for ${manifestPath.canonicalString()}")
        }
        JvmActivationContextScope(
            handle = RawAddress(handle.address()),
            cookie = RawAddress(cookieOut.get(ValueLayout.JAVA_LONG, 0L)),
        )
    }

internal actual fun platformGetWindowsEnvironmentVariable(name: String): String? =
    Arena.ofConfined().use { callArena ->
        val state = callArena.allocate(callStateLayout)
        val nameSegment = allocateWideString(callArena, name)
        var capacity = 256
        while (true) {
            val buffer = callArena.allocate(capacity.toLong() * ValueLayout.JAVA_CHAR.byteSize(), 2L)
            val length = getEnvironmentVariableW.invokeExact(state, nameSegment, buffer, capacity) as Int
            if (length == 0) {
                val lastError = state.lastError()
                if (lastError == windowsEnvironmentVariableNotFound) {
                    return@use null
                }
                if (lastError == 0) {
                    return@use ""
                }
                error("GetEnvironmentVariableW failed with GetLastError=$lastError for $name")
            }
            if (length < capacity) {
                val chars = buffer.asSlice(0L, length.toLong() * ValueLayout.JAVA_CHAR.byteSize())
                    .toArray(ValueLayout.JAVA_CHAR.withOrder(ByteOrder.LITTLE_ENDIAN))
                return@use String(chars)
            }
            capacity = length + 1
        }
        error("GetEnvironmentVariableW did not return a value.")
    }

internal actual fun platformSetWindowsEnvironmentVariable(name: String, value: String?) {
    Arena.ofConfined().use { callArena ->
        val state = callArena.allocate(callStateLayout)
        val result = setEnvironmentVariableW.invokeExact(
            state,
            allocateWideString(callArena, name),
            value?.let { allocateWideString(callArena, it) } ?: MemorySegment.NULL,
        ) as Int
        if (result == 0) {
            error("SetEnvironmentVariableW failed with GetLastError=${state.lastError()} for $name")
        }
    }
}

internal actual fun platformTryLoadWindowsLibrary(path: Path): RawAddress? =
    runCatching { platformLoadWindowsLibrary(path) }.getOrNull()

internal actual fun platformLoadWindowsLibrary(path: Path): RawAddress =
    storePlatformHandle(SymbolLookup.libraryLookup(java.nio.file.Path.of(path.canonicalString()), arena))

internal actual fun platformFreeWindowsLibrary(module: RawAddress) {
    // FFM keeps libraries loaded by the process-wide arena. Remove only the lookup handle here;
    // unloading the DLL would invalidate retained function pointers used by the runtime.
    platformHandles.remove(module.value)
}

internal actual fun platformTryGetWindowsProcAddress(module: RawAddress, procedureName: String): RawAddress? =
    lookup(module).find(procedureName).orElse(null)?.let(::storePlatformHandle)

internal actual fun platformGetWindowsProcAddress(module: RawAddress, procedureName: String): RawAddress =
    lookup(module).find(procedureName).orElseThrow().let(::storePlatformHandle)

// Cache unbound handles so each deployment supplies its own module's entry points.
private val ensureLoaded by lazy { linker.downcallHandle(FunctionDescriptor.of(ValueLayout.JAVA_INT)) }
private val bootstrapInitialize by lazy {
    linker.downcallHandle(
        FunctionDescriptor.of(
            ValueLayout.JAVA_INT, ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.JAVA_LONG, ValueLayout.JAVA_INT,
        ),
    )
}
private val bootstrapShutdownCall by lazy { linker.downcallHandle(FunctionDescriptor.ofVoid()) }

internal actual fun platformCallWindowsAppRuntimeEnsureIsLoaded(procedure: RawAddress) {
    HResult(ensureLoaded.invokeExact(symbol(procedure)) as Int).requireSuccess("WindowsAppRuntime_EnsureIsLoaded")
}

internal actual fun platformCallMddBootstrapInitialize2(
    procedure: RawAddress,
    majorMinorVersion: Int,
    versionTag: String?,
    minVersion: Long,
    options: Int,
) {
    Arena.ofConfined().use { callArena ->
        val tag = versionTag?.takeIf { it.isNotEmpty() }?.let { allocateWideString(callArena, it) } ?: MemorySegment.NULL
        HResult(bootstrapInitialize.invokeExact(symbol(procedure), majorMinorVersion, tag, minVersion, options) as Int)
            .requireSuccess("MddBootstrapInitialize2")
    }
}

internal actual fun platformWindowsAppSdkBootstrapShutdown(module: RawAddress): AutoCloseable {
    val shutdown = lookup(module).find("MddBootstrapShutdown").orElse(null)
        ?: error("Microsoft.WindowsAppRuntime.Bootstrap.dll does not export MddBootstrapShutdown.")
    val call = bootstrapShutdownCall
    return AutoCloseable { call.invokeExact(shutdown) }
}

private class JvmActivationContextScope(
    private val handle: RawAddress,
    private val cookie: RawAddress,
) : AutoCloseable {
    override fun close() {
        var failure: Throwable? = null
        try {
            Arena.ofConfined().use { callArena ->
                val state = callArena.allocate(callStateLayout)
                val result = deactivateActCtx.invokeExact(state, 0, cookie.value) as Int
                if (result == 0) error("DeactivateActCtx failed with GetLastError=${state.lastError()}")
            }
        } catch (error: Throwable) {
            failure = error
        }
        try {
            releaseActCtx(handle)
        } catch (error: Throwable) {
            failure?.addSuppressed(error) ?: run { failure = error }
        }
        failure?.let { throw it }
    }
}

private fun storePlatformHandle(value: Any): RawAddress {
    val key = nextPlatformHandle.getAndIncrement()
    platformHandles[key] = value
    return RawAddress(key)
}

private fun lookup(handle: RawAddress): SymbolLookup =
    platformHandles[handle.value] as? SymbolLookup
        ?: error("Windows library handle is no longer valid.")

private fun symbol(handle: RawAddress): MemorySegment =
    platformHandles[handle.value] as? MemorySegment
        ?: error("Windows procedure handle is no longer valid.")

private val callStateLayout by lazy { Linker.Option.captureStateLayout() }
private val lastErrorOffset by lazy { callStateLayout.byteOffset(MemoryLayout.PathElement.groupElement("GetLastError")) }

private fun MemorySegment.lastError(): Int = get(ValueLayout.JAVA_INT, lastErrorOffset)

private fun capturedCall(name: String, descriptor: FunctionDescriptor): MethodHandle =
    linker.downcallHandle(kernel32.find(name).orElseThrow(), descriptor, Linker.Option.captureCallState("GetLastError"))

private val createActCtxW by lazy {
    capturedCall("CreateActCtxW", FunctionDescriptor.of(ValueLayout.ADDRESS, ValueLayout.ADDRESS))
}
private val activateActCtx by lazy {
    capturedCall("ActivateActCtx", FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.ADDRESS))
}
private val deactivateActCtx by lazy {
    capturedCall("DeactivateActCtx", FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.JAVA_INT, ValueLayout.JAVA_LONG))
}
private val getEnvironmentVariableW by lazy {
    capturedCall("GetEnvironmentVariableW",
        FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.JAVA_INT))
}
private val setEnvironmentVariableW by lazy {
    capturedCall("SetEnvironmentVariableW",
        FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.ADDRESS))
}
private val releaseActCtxHandle by lazy {
    linker.downcallHandle(kernel32.find("ReleaseActCtx").orElseThrow(), FunctionDescriptor.ofVoid(ValueLayout.ADDRESS))
}

private fun releaseActCtx(handle: MemorySegment) {
    releaseActCtxHandle.invokeExact(handle)
}

private fun releaseActCtx(handle: RawAddress) {
    releaseActCtx(MemorySegment.ofAddress(handle.value))
}

private fun allocateWideString(arena: Arena, value: String): MemorySegment {
    val bytes = (value + '\u0000').toByteArray(StandardCharsets.UTF_16LE)
    return arena.allocate(bytes.size.toLong(), 2).copyFrom(MemorySegment.ofArray(bytes))
}

private const val windowsEnvironmentVariableNotFound = 203
