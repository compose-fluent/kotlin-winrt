package io.github.composefluent.winrt.runtime

import io.github.composefluent.winrt.runtime.exception.ManagedErrorInfoComObject
import io.github.composefluent.winrt.runtime.exception.ManagedRestrictedErrorInfoComObject
import java.lang.foreign.Arena
import java.lang.foreign.FunctionDescriptor
import java.lang.foreign.Linker
import java.lang.foreign.MemorySegment
import java.lang.foreign.SymbolLookup
import java.lang.foreign.ValueLayout
import java.lang.invoke.MethodHandle
import java.nio.charset.StandardCharsets
import java.nio.file.Path

/**
 * JVM actual for the WinRT platform boundary.
 *
 * This owner keeps FFM carriers (`MemorySegment`, `Arena`, `SymbolLookup`, `MethodHandle`) on the hot path
 * instead of routing them through wrapper types.
 */
@InternalWinRTApi
actual object WinRTPlatformApi {
    private const val loadLibrarySearchSystem32 = 0x00000800
    private const val getModuleHandleExFlagFromAddress = 0x00000004
    private const val memCommit = 0x00001000
    private const val pageNoAccess = 0x01
    private const val pageGuard = 0x100
    private const val pageReadableMask = 0x0E
    private const val memoryBasicInformationStateOffset = 32L
    private const val memoryBasicInformationProtectOffset = 36L
    private const val memoryBasicInformationRegionSizeOffset = 24L
    private const val memoryBasicInformationSize = 48L

    private val linker: Linker by lazy { Linker.nativeLinker() }
    private val kernel32Lookup: SymbolLookup by lazy { SymbolLookup.libraryLookup("kernel32", Arena.global()) }
    private val combaseLookup: SymbolLookup by lazy { SymbolLookup.libraryLookup("combase", Arena.global()) }
    private val ole32Lookup: SymbolLookup by lazy { SymbolLookup.libraryLookup("ole32", Arena.global()) }
    private val oleaut32Lookup: SymbolLookup by lazy { SymbolLookup.libraryLookup("oleaut32", Arena.global()) }

    private object CoInitializeExHandle {
        @JvmField val value: MethodHandle = downcall(
            ole32Lookup,
            "CoInitializeEx",
            FunctionDescriptor.of(
                ValueLayout.JAVA_INT,
                ValueLayout.ADDRESS,
                ValueLayout.JAVA_INT,
            ),
        )
    }

    private object CoUninitializeHandle {
        @JvmField val value: MethodHandle = downcall(
            ole32Lookup,
            "CoUninitialize",
            FunctionDescriptor.ofVoid(),
        )
    }

    private object RoInitializeHandle {
        @JvmField val value: MethodHandle = downcall(
            combaseLookup,
            "RoInitialize",
            FunctionDescriptor.of(
                ValueLayout.JAVA_INT,
                ValueLayout.JAVA_INT,
            ),
        )
    }

    private object RoUninitializeHandle {
        @JvmField val value: MethodHandle = downcall(
            combaseLookup,
            "RoUninitialize",
            FunctionDescriptor.ofVoid(),
        )
    }

    private object RoGetActivationFactoryHandle {
        @JvmField val value: MethodHandle = downcall(
            combaseLookup,
            "RoGetActivationFactory",
            FunctionDescriptor.of(
                ValueLayout.JAVA_INT,
                ValueLayout.ADDRESS,
                ValueLayout.ADDRESS,
                ValueLayout.ADDRESS,
            ),
        )
    }

    private object RoGetAgileReferenceHandle {
        @JvmField val value: MethodHandle? = optionalDowncall(
            combaseLookup,
            "RoGetAgileReference",
            FunctionDescriptor.of(
                ValueLayout.JAVA_INT,
                ValueLayout.JAVA_INT,
                ValueLayout.ADDRESS,
                ValueLayout.ADDRESS,
                ValueLayout.ADDRESS,
            ),
        )
    }

    private object WindowsCreateStringHandle {
        @JvmField val value: MethodHandle = downcall(
            combaseLookup,
            "WindowsCreateString",
            FunctionDescriptor.of(
                ValueLayout.JAVA_INT,
                ValueLayout.ADDRESS,
                ValueLayout.JAVA_INT,
                ValueLayout.ADDRESS,
            ),
        )
    }

    private object WindowsCreateStringReferenceHandle {
        @JvmField val value: MethodHandle = downcall(
            combaseLookup,
            "WindowsCreateStringReference",
            FunctionDescriptor.of(
                ValueLayout.JAVA_INT,
                ValueLayout.ADDRESS,
                ValueLayout.JAVA_INT,
                ValueLayout.ADDRESS,
                ValueLayout.ADDRESS,
            ),
        )
    }

    // Keep the segment overload's FFM scope checks for JVM callers. A raw
    // Win64 handle already carries exactly the word expected by combase.
    private object WindowsDeleteStringWordHandle {
        @JvmField val value: MethodHandle = downcall(
            combaseLookup,
            "WindowsDeleteString",
            FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.JAVA_LONG),
        )
    }

    private object WindowsDeleteStringHandle {
        @JvmField val value: MethodHandle = downcall(
            combaseLookup,
            "WindowsDeleteString",
            FunctionDescriptor.of(
                ValueLayout.JAVA_INT,
                ValueLayout.ADDRESS,
            ),
        )
    }

    private object WindowsGetStringRawBufferWordHandle {
        @JvmField val value: MethodHandle = downcall(
            combaseLookup,
            "WindowsGetStringRawBuffer",
            FunctionDescriptor.of(ValueLayout.JAVA_LONG, ValueLayout.JAVA_LONG, ValueLayout.JAVA_LONG),
        )
    }

    private object WindowsGetStringRawBufferHandle {
        @JvmField val value: MethodHandle = downcall(
            combaseLookup,
            "WindowsGetStringRawBuffer",
            FunctionDescriptor.of(
                ValueLayout.ADDRESS,
                ValueLayout.ADDRESS,
                ValueLayout.ADDRESS,
            ),
        )
    }

    private object CoCreateInstanceHandle {
        @JvmField val value: MethodHandle = downcall(
            ole32Lookup,
            "CoCreateInstance",
            FunctionDescriptor.of(
                ValueLayout.JAVA_INT,
                ValueLayout.ADDRESS,
                ValueLayout.ADDRESS,
                ValueLayout.JAVA_INT,
                ValueLayout.ADDRESS,
                ValueLayout.ADDRESS,
            ),
        )
    }

    private object CoIncrementMtaUsageHandle {
        @JvmField val value: MethodHandle = downcall(
            ole32Lookup,
            "CoIncrementMTAUsage",
            FunctionDescriptor.of(
                ValueLayout.JAVA_INT,
                ValueLayout.ADDRESS,
            ),
        )
    }

    private object CoDecrementMtaUsageHandle {
        @JvmField val value: MethodHandle = downcall(
            ole32Lookup,
            "CoDecrementMTAUsage",
            FunctionDescriptor.of(
                ValueLayout.JAVA_INT,
                ValueLayout.ADDRESS,
            ),
        )
    }

    private val coGetContextTokenHandle get() = CoGetContextTokenHandle.value
    private object CoGetContextTokenHandle {
        @JvmField val value: MethodHandle = downcall(
            ole32Lookup,
            "CoGetContextToken",
            FunctionDescriptor.of(
                ValueLayout.JAVA_INT,
                ValueLayout.JAVA_LONG,
            ),
        )
    }

    private val coGetObjectContextHandle get() = CoGetObjectContextHandle.value
    private object CoGetObjectContextHandle {
        @JvmField val value: MethodHandle = downcall(
            ole32Lookup,
            "CoGetObjectContext",
            FunctionDescriptor.of(
                ValueLayout.JAVA_INT,
                ValueLayout.JAVA_LONG,
                ValueLayout.JAVA_LONG,
            ),
        )
    }

    private object GetErrorInfoHandle {
        @JvmField val value = downcall(oleaut32Lookup, "GetErrorInfo", FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.JAVA_INT, ValueLayout.ADDRESS))
    }

    private object SetErrorInfoHandle {
        @JvmField val value: MethodHandle = downcall(
            oleaut32Lookup,
            "SetErrorInfo",
            FunctionDescriptor.of(
                ValueLayout.JAVA_INT,
                ValueLayout.JAVA_INT,
                ValueLayout.ADDRESS,
            ),
        )
    }

    private object SysAllocStringLenHandle {
        @JvmField val value: MethodHandle = downcall(
            oleaut32Lookup,
            "SysAllocStringLen",
            FunctionDescriptor.of(
                ValueLayout.ADDRESS,
                ValueLayout.ADDRESS,
                ValueLayout.JAVA_INT,
            ),
        )
    }

    private object SysFreeStringHandle {
        @JvmField val value: MethodHandle = downcall(
            oleaut32Lookup,
            "SysFreeString",
            FunctionDescriptor.ofVoid(
                ValueLayout.ADDRESS,
            ),
        )
    }

    private object SysStringLenHandle {
        @JvmField val value: MethodHandle = downcall(
            oleaut32Lookup,
            "SysStringLen",
            FunctionDescriptor.of(
                ValueLayout.JAVA_INT,
                ValueLayout.ADDRESS,
            ),
        )
    }

    private object CoCreateFreeThreadedMarshalerHandle {
        @JvmField val value: MethodHandle = downcall(
            ole32Lookup,
            "CoCreateFreeThreadedMarshaler",
            FunctionDescriptor.of(
                ValueLayout.JAVA_INT,
                ValueLayout.ADDRESS,
                ValueLayout.ADDRESS,
            ),
        )
    }

    // A process-wide IMallocSpy can receive COM callbacks during task allocation and free.
    private object CoTaskMemAllocHandle {
        @JvmField val value: MethodHandle = downcall(
            ole32Lookup,
            "CoTaskMemAlloc",
            FunctionDescriptor.of(ValueLayout.JAVA_LONG, ValueLayout.JAVA_LONG),
        )
    }

    private object CoTaskMemFreeHandle {
        @JvmField val value: MethodHandle = downcall(
            ole32Lookup,
            "CoTaskMemFree",
            FunctionDescriptor.ofVoid(ValueLayout.JAVA_LONG),
        )
    }

    private object LoadLibraryExWHandle {
        @JvmField val value: MethodHandle = downcall(
            kernel32Lookup,
            "LoadLibraryExW",
            FunctionDescriptor.of(
                ValueLayout.ADDRESS,
                ValueLayout.ADDRESS,
                ValueLayout.ADDRESS,
                ValueLayout.JAVA_INT,
            ),
        )
    }

    private object GetProcAddressHandle {
        @JvmField val value: MethodHandle = downcall(
            kernel32Lookup,
            "GetProcAddress",
            FunctionDescriptor.of(
                ValueLayout.ADDRESS,
                ValueLayout.ADDRESS,
                ValueLayout.ADDRESS,
            ),
        )
    }

    private object GetModuleHandleExWHandle {
        @JvmField val value: MethodHandle = downcall(
            kernel32Lookup,
            "GetModuleHandleExW",
            FunctionDescriptor.of(
                ValueLayout.JAVA_INT,
                ValueLayout.JAVA_INT,
                ValueLayout.ADDRESS,
                ValueLayout.ADDRESS,
            ),
        )
    }

    private object VirtualQueryHandle {
        @JvmField val value: MethodHandle = downcall(
            kernel32Lookup,
            "VirtualQuery",
            FunctionDescriptor.of(
                ValueLayout.JAVA_LONG,
                ValueLayout.ADDRESS,
                ValueLayout.ADDRESS,
                ValueLayout.JAVA_LONG,
            ),
        )
    }

    private object FormatMessageWHandle {
        @JvmField val value: MethodHandle = downcall(
            kernel32Lookup,
            "FormatMessageW",
            FunctionDescriptor.of(
                ValueLayout.JAVA_INT,
                ValueLayout.JAVA_INT,
                ValueLayout.ADDRESS,
                ValueLayout.JAVA_INT,
                ValueLayout.JAVA_INT,
                ValueLayout.ADDRESS,
                ValueLayout.JAVA_INT,
                ValueLayout.ADDRESS,
            ),
        )
    }

    private object LocalFreeHandle {
        @JvmField val value: MethodHandle = downcall(
            kernel32Lookup,
            "LocalFree",
            FunctionDescriptor.of(
                ValueLayout.ADDRESS,
                ValueLayout.ADDRESS,
            ),
        )
    }

    private object FreeLibraryHandle {
        @JvmField val value: MethodHandle = downcall(
            kernel32Lookup,
            "FreeLibrary",
            FunctionDescriptor.of(
                ValueLayout.JAVA_INT,
                ValueLayout.ADDRESS,
            ),
        )
    }

    private object GetLastErrorHandle {
        @JvmField val value: MethodHandle = downcall(
            kernel32Lookup,
            "GetLastError",
            FunctionDescriptor.of(
                ValueLayout.JAVA_INT,
            ),
        )
    }

    private val winRTErrorModuleHandle: MemorySegment? by lazy {
        if (!PlatformRuntime.isWindows) {
            null
        } else {
            sequenceOf(
                "api-ms-win-core-winrt-error-l1-1-1.dll",
                "api-ms-win-core-winrt-error-l1-1-0.dll",
            ).firstNotNullOfOrNull { moduleName ->
                val handle = tryLoadLibraryExW(moduleName, loadLibrarySearchSystem32)
                handle.takeIf { it != MemorySegment.NULL }
            }
        }
    }

    private object GetRestrictedErrorInfoHandle {
        @JvmField val value: MethodHandle? = optionalDowncall(
            moduleHandle = winRTErrorModuleHandle,
            symbolName = "GetRestrictedErrorInfo",
            descriptor = FunctionDescriptor.of(
                ValueLayout.JAVA_INT,
                ValueLayout.ADDRESS,
            ),
        )
    }

    private object SetRestrictedErrorInfoHandle {
        @JvmField val value: MethodHandle? = optionalDowncall(
            moduleHandle = winRTErrorModuleHandle,
            symbolName = "SetRestrictedErrorInfo",
            descriptor = FunctionDescriptor.of(
                ValueLayout.JAVA_INT,
                ValueLayout.ADDRESS,
            ),
        )
    }

    private object RoReportUnhandledErrorHandle {
        @JvmField val value: MethodHandle? = optionalDowncall(
            moduleHandle = winRTErrorModuleHandle,
            symbolName = "RoReportUnhandledError",
            descriptor = FunctionDescriptor.of(
                ValueLayout.JAVA_INT,
                ValueLayout.ADDRESS,
            ),
        )
    }

    actual fun roGetActivationFactoryRaw(
        runtimeClassId: RawAddress,
        interfaceId: Guid,
    ): NativePointerResult =
        withIidResultScratch(interfaceId, { iid, out ->
            RoGetActivationFactoryHandle.value.invokeExact(
                runtimeClassId.asMemorySegment(), iid.asMemorySegment(), out.asMemorySegment(),
            ) as Int
        }, ::NativePointerResult)

    actual fun queryInterfaceRaw(
        unknown: RawAddress,
        interfaceId: Guid,
    ): NativePointerResult =
        withQueryInterfaceResult(unknown, interfaceId, ::NativePointerResult)

    actual fun addRefRaw(unknown: RawAddress): UInt =
        invokeUnknownRefCountMethod(unknown, IUnknownVftblSlots.AddRef)

    actual inline fun releaseRaw(unknown: RawAddress): UInt =
        invokeUnknownRefCountMethod(unknown, IUnknownVftblSlots.Release)

    actual fun dllGetActivationFactoryRaw(
        getActivationFactoryProc: RawAddress,
        runtimeClassId: RawAddress,
    ): NativePointerResult {
        ensureWindows()
        if (PlatformAbi.isNull(getActivationFactoryProc) || PlatformAbi.isNull(runtimeClassId)) {
            return NativePointerResult(KnownHResults.E_POINTER.value, PlatformAbi.nullPointer)
        }
        return Arena.ofConfined().use { arena ->
            val resultOut = arena.allocate(ValueLayout.ADDRESS)
            val getActivationFactory = linker.downcallHandle(
                getActivationFactoryProc.asMemorySegment(),
                FunctionDescriptor.of(
                    ValueLayout.JAVA_INT,
                    ValueLayout.ADDRESS,
                    ValueLayout.ADDRESS,
                ),
            )
            val hr = getActivationFactory.invokeWithArguments(
                runtimeClassId.asMemorySegment(),
                resultOut,
            ) as Int
            NativePointerResult(hr, resultOut.get(ValueLayout.ADDRESS, 0).asRawAddress())
        }
    }

    actual fun coCreateInstanceRaw(
        classId: Guid,
        interfaceId: Guid,
        classContext: Int,
    ): NativePointerResult =
        coCreateInstance(classId, interfaceId, classContext).toNativePointerResult()

    actual fun coInitializeExRaw(apartmentType: ApartmentType): Int =
        coInitializeEx(apartmentType).value

    actual fun coUninitializeRaw() {
        coUninitialize()
    }

    actual fun roInitializeRaw(apartmentType: ApartmentType): Int =
        roInitialize(apartmentType).value

    actual fun roUninitializeRaw() {
        roUninitialize()
    }

    actual fun coIncrementMtaUsageRaw(): NativePointerResult =
        coIncrementMtaUsage().toNativePointerResult()

    actual fun coDecrementMtaUsageRaw(cookie: RawAddress): Int =
        coDecrementMtaUsage(cookie.asMemorySegment()).value

    actual fun roGetAgileReferenceRaw(
        unknown: RawAddress,
        interfaceId: Guid,
    ): NativePointerResult =
        roGetAgileReference(unknown.asMemorySegment(), interfaceId).toNativePointerResult()

    actual fun coGetContextTokenRaw(): NativePointerResult =
        withContextTokenResult(::NativePointerResult)

    internal actual inline fun <T> withContextTokenResult(consume: (Int, RawAddress) -> T): T {
        ensureWindows()
        val out = acquireNativeScalarScratchFrame(clear = false)
        val hr: Int
        val token: RawAddress
        try {
            hr = coGetContextTokenHandle.invokeExact(out.pointer.value) as Int
            token = if (hr < 0) RawAddress.Null else RawAddress(out.readInt64())
        } finally {
            out.close()
        }
        return consume(hr, token)
    }

    actual fun coGetObjectContextRaw(interfaceId: Guid): NativePointerResult =
        withObjectContextResult(interfaceId, ::NativePointerResult)

    internal actual inline fun <T> withObjectContextResult(interfaceId: Guid, consume: (Int, RawAddress) -> T): T {
        ensureWindows()
        return withIidResultScratch(interfaceId, { iid, out ->
            coGetObjectContextHandle.invokeExact(iid.value, out.value) as Int
        }, consume)
    }

    actual fun setErrorInfoRaw(errorInfo: RawAddress): Int =
        setErrorInfo(errorInfo.asMemorySegment()).value

    actual fun setRestrictedErrorInfoRaw(errorInfo: RawAddress): Int? =
        SetRestrictedErrorInfoHandle.value
            ?.invokeWithArguments(errorInfo.asMemorySegment()) as? Int

    actual fun borrowRestrictedErrorInfoRaw(): RawAddress? {
        // SetErrorInfo can replace the restricted object with our classic COM host.
        // Match the restored thread error before consulting any retained fallback.
        if (JvmNativeBridge.isAvailable) acquireNativeScalarScratchFrame().use { frame ->
            val hr = GetErrorInfoHandle.value.invokeExact(0, frame.pointer.asMemorySegment()) as Int
            val classic = frame.readPointer()
            if (hr == 0 && !PlatformAbi.isNull(classic)) {
                val error = try {
                    setErrorInfoRaw(classic)
                    ManagedErrorInfoComObject.restrictedDetails(classic)
                } finally {
                    releaseRaw(classic)
                }
                val status = error?.hResult
                val details = error?.restrictedErrorInfo
                if (status != null && details != null) {
                    ManagedRestrictedErrorInfoComObject(status, details).detachReference().use {
                        val pointer = it.pointer.asRawAddress()
                        addRefRaw(pointer)
                        return pointer
                    }
                }
            }
        }
        return borrowRestrictedErrorInfo()?.asRawAddress()
    }

    actual fun reportUnhandledErrorRaw(errorInfo: RawAddress): Int? =
        reportUnhandledError(errorInfo.asMemorySegment())?.value

    actual fun sysAllocStringRaw(value: String?): RawAddress =
        sysAllocString(value).asRawAddress()

    actual fun sysFreeStringRaw(value: RawAddress) {
        sysFreeString(value.asMemorySegment())
    }

    actual fun readAndFreeBstrRaw(value: RawAddress): String =
        readAndFreeBstr(value.asMemorySegment())

    actual fun coCreateFreeThreadedMarshalerRaw(outer: RawAddress): NativePointerResult =
        coCreateFreeThreadedMarshaler(outer.asMemorySegment()).toNativePointerResult()

    actual fun coTaskMemAllocRaw(sizeBytes: Long): RawAddress {
        ensureWindows()
        return RawAddress(CoTaskMemAllocHandle.value.invokeExact(sizeBytes) as Long)
    }

    actual fun coTaskMemFreeRaw(pointer: RawAddress) {
        ensureWindows()
        CoTaskMemFreeHandle.value.invokeExact(pointer.value)
    }

    actual fun windowsCreateStringRaw(
        utf16Chars: RawAddress,
        length: Int,
        outHandle: RawAddress,
    ): Int =
        windowsCreateString(utf16Chars.asMemorySegment(), length, outHandle.asMemorySegment())

    actual fun windowsCreateStringReferenceRaw(
        utf16Chars: RawAddress,
        length: Int,
        header: RawAddress,
        outHandle: RawAddress,
    ): Int =
        windowsCreateStringReference(
            utf16Chars.asMemorySegment(),
            length,
            header.asMemorySegment(),
            outHandle.asMemorySegment(),
        )

    actual fun windowsDeleteStringRaw(handle: RawAddress) {
        ensureWindows()
        WindowsDeleteStringWordHandle.value.invokeExact(handle.value) as Int
    }

    actual fun windowsGetStringRawBufferRaw(
        handle: RawAddress,
        lengthOut: RawAddress,
    ): RawAddress {
        ensureWindows()
        return RawAddress(WindowsGetStringRawBufferWordHandle.value.invokeExact(handle.value, lengthOut.value) as Long)
    }

    actual fun tryLoadLibraryExWRaw(absolutePath: String, flags: Int): RawAddress =
        tryLoadLibraryExW(absolutePath, flags).asRawAddress()

    actual fun loadLibraryExWRaw(absolutePath: String, flags: Int): RawAddress =
        loadLibraryExW(absolutePath, flags).asRawAddress()

    actual fun tryGetProcAddressRaw(
        moduleHandle: RawAddress,
        procedureName: String,
    ): RawAddress =
        tryGetProcAddress(moduleHandle.asMemorySegment(), procedureName).asRawAddress()

    actual fun getProcAddressRaw(
        moduleHandle: RawAddress,
        procedureName: String,
    ): RawAddress =
        getProcAddress(moduleHandle.asMemorySegment(), procedureName).asRawAddress()

    actual fun freeLibraryRaw(moduleHandle: RawAddress): Boolean =
        freeLibrary(moduleHandle.asMemorySegment())

    actual fun tryGetModuleHandleExFromAddressRaw(address: RawAddress): RawAddress =
        tryGetModuleHandleExFromAddress(address.asMemorySegment()).asRawAddress()

    actual fun isReadableMemoryRaw(address: RawAddress, sizeBytes: Long): Boolean =
        isReadableMemory(address.asMemorySegment(), sizeBytes)

    actual fun tryFormatMessageRaw(hResultValue: Int): String? =
        tryFormatMessage(HResult(hResultValue))

    actual fun lastErrorAsHResultRaw(): Int =
        lastErrorAsHResult().value

    actual fun currentPackagePathRaw(): String? = null

    actual fun resolveModulePathRaw(fileName: String): String =
        resolveModulePath(fileName)

    internal fun coCreateInstance(
        classId: Guid,
        interfaceId: Guid,
        classContext: Int = 1,
    ): PointerResult {
        ensureWindows()
        Arena.ofConfined().use { arena ->
            val classIdMemory = arena.allocate(ValueLayout.JAVA_BYTE, 16)
            writeGuidTo(classId, classIdMemory)
            val interfaceIdMemory = arena.allocate(ValueLayout.JAVA_BYTE, 16)
            writeGuidTo(interfaceId, interfaceIdMemory)
            val instanceOut = arena.allocate(ValueLayout.ADDRESS)
            val hr = CoCreateInstanceHandle.value.invokeWithArguments(
                classIdMemory,
                MemorySegment.NULL,
                classContext,
                interfaceIdMemory,
                instanceOut,
            ) as Int
            return PointerResult(HResult(hr), instanceOut.get(ValueLayout.ADDRESS, 0))
        }
    }

    fun coInitializeEx(apartmentType: ApartmentType): HResult {
        ensureWindows()
        val flags = apartmentType.coInitializeFlags
        return HResult(CoInitializeExHandle.value.invokeWithArguments(MemorySegment.NULL, flags) as Int)
    }

    fun coUninitialize() {
        ensureWindows()
        CoUninitializeHandle.value.invokeWithArguments()
    }

    fun roInitialize(apartmentType: ApartmentType): HResult {
        ensureWindows()
        val initType = apartmentType.roInitializeType
        return HResult(RoInitializeHandle.value.invokeWithArguments(initType) as Int)
    }

    fun roUninitialize() {
        ensureWindows()
        RoUninitializeHandle.value.invokeWithArguments()
    }

    internal fun coIncrementMtaUsage(): PointerResult {
        ensureWindows()
        Arena.ofConfined().use { arena ->
            val cookieOut = arena.allocate(ValueLayout.ADDRESS)
            val hr = CoIncrementMtaUsageHandle.value.invokeWithArguments(cookieOut) as Int
            return PointerResult(HResult(hr), cookieOut.get(ValueLayout.ADDRESS, 0))
        }
    }

    fun coDecrementMtaUsage(cookie: MemorySegment): HResult {
        ensureWindows()
        return HResult(CoDecrementMtaUsageHandle.value.invokeWithArguments(cookie) as Int)
    }

    internal fun roGetAgileReference(
        unknown: MemorySegment,
        interfaceId: Guid = IID.IUnknown,
    ): PointerResult {
        ensureWindows()
        val handle = RoGetAgileReferenceHandle.value ?: return PointerResult(KnownHResults.E_NOTIMPL, MemorySegment.NULL)
        Arena.ofConfined().use { arena ->
            val interfaceIdMemory = arena.allocate(ValueLayout.JAVA_BYTE, 16)
            writeGuidTo(interfaceId, interfaceIdMemory)
            val resultOut = arena.allocate(ValueLayout.ADDRESS)
            val hr = handle.invokeWithArguments(
                0,
                interfaceIdMemory,
                unknown,
                resultOut,
            ) as Int
            return PointerResult(HResult(hr), resultOut.get(ValueLayout.ADDRESS, 0))
        }
    }

    internal fun coGetContextToken(): PointerResult =
        withContextTokenResult { hr, token -> PointerResult(HResult(hr), MemorySegment.ofAddress(token.value)) }

    internal fun coGetObjectContext(interfaceId: Guid): PointerResult =
        withObjectContextResult(interfaceId) { hr, pointer -> PointerResult(HResult(hr), pointer.asMemorySegment()) }

    fun setErrorInfo(errorInfo: MemorySegment): HResult {
        ensureWindows()
        return HResult(SetErrorInfoHandle.value.invokeWithArguments(0, errorInfo) as Int)
    }

    fun borrowRestrictedErrorInfo(): MemorySegment? {
        ensureWindows()
        val handle = GetRestrictedErrorInfoHandle.value ?: return null
        Arena.ofConfined().use { arena ->
            val errorInfoOut = arena.allocate(ValueLayout.ADDRESS)
            val hr = handle.invokeWithArguments(errorInfoOut) as Int
            checkSucceeded(hr)
            val errorInfo = errorInfoOut.get(ValueLayout.ADDRESS, 0)
            if (errorInfo == MemorySegment.NULL) {
                return null
            }
            SetRestrictedErrorInfoHandle.value?.invokeWithArguments(errorInfo)
            return errorInfo
        }
    }

    fun reportUnhandledError(errorInfo: MemorySegment): HResult? {
        ensureWindows()
        val handle = RoReportUnhandledErrorHandle.value ?: return null
        return HResult(handle.invokeWithArguments(errorInfo) as Int)
    }

    fun sysAllocString(value: String?): MemorySegment {
        ensureWindows()
        if (value.isNullOrEmpty()) {
            return SysAllocStringLenHandle.value.invokeWithArguments(MemorySegment.NULL, 0) as MemorySegment
        }
        Arena.ofConfined().use { arena ->
            val utf16 = arena.allocateFrom("$value\u0000", StandardCharsets.UTF_16LE)
            return SysAllocStringLenHandle.value.invokeWithArguments(utf16, value.length) as MemorySegment
        }
    }

    fun sysFreeString(value: MemorySegment) {
        ensureWindows()
        if (value != MemorySegment.NULL) {
            SysFreeStringHandle.value.invokeWithArguments(value)
        }
    }

    fun readAndFreeBstr(value: MemorySegment): String {
        ensureWindows()
        if (value == MemorySegment.NULL) {
            return ""
        }
        try {
            val charCount = SysStringLenHandle.value.invokeWithArguments(value) as Int
            return readUtf16Message(value, charCount)
        } finally {
            sysFreeString(value)
        }
    }

    internal fun coCreateFreeThreadedMarshaler(outer: MemorySegment = MemorySegment.NULL): PointerResult {
        ensureWindows()
        acquireNativeScalarScratchFrame(clear = true).use { frame ->
            val hr = CoCreateFreeThreadedMarshalerHandle.value.invokeExact(outer, frame.segment) as Int
            return PointerResult(HResult(hr), frame.segment.get(ValueLayout.ADDRESS, 0))
        }
    }

    fun windowsCreateString(
        utf16Chars: MemorySegment,
        length: Int,
        outHandle: MemorySegment,
    ): Int {
        ensureWindows()
        return WindowsCreateStringHandle.value.invokeExact(
            utf16Chars,
            length,
            outHandle,
        ) as Int
    }

    fun windowsCreateStringReference(
        utf16Chars: MemorySegment,
        length: Int,
        header: MemorySegment,
        outHandle: MemorySegment,
    ): Int {
        ensureWindows()
        return WindowsCreateStringReferenceHandle.value.invokeExact(
            utf16Chars,
            length,
            header,
            outHandle,
        ) as Int
    }

    fun windowsDeleteString(handle: MemorySegment) {
        ensureWindows()
        WindowsDeleteStringHandle.value.invokeExact(handle) as Int
    }

    fun windowsGetStringRawBuffer(handle: MemorySegment, lengthOut: MemorySegment): MemorySegment {
        ensureWindows()
        return WindowsGetStringRawBufferHandle.value.invokeExact(handle, lengthOut) as MemorySegment
    }

    fun tryLoadLibraryExW(absolutePath: String, flags: Int): MemorySegment {
        ensureWindows()
        Arena.ofConfined().use { arena ->
            val path = arena.allocateFrom("$absolutePath\u0000", StandardCharsets.UTF_16LE)
            return LoadLibraryExWHandle.value.invokeWithArguments(
                path,
                MemorySegment.NULL,
                flags,
            ) as MemorySegment
        }
    }

    fun loadLibraryExW(absolutePath: String, flags: Int): MemorySegment {
        val handle = tryLoadLibraryExW(absolutePath, flags)
        if (handle == MemorySegment.NULL) {
            throw WinRTExceptionTranslator.exceptionFor(lastErrorAsHResult(), "LoadLibraryExW($absolutePath)")
        }
        return handle
    }

    fun tryGetProcAddress(moduleHandle: MemorySegment, procedureName: String): MemorySegment {
        ensureWindows()
        Arena.ofConfined().use { arena ->
            val name = arena.allocateFrom("$procedureName\u0000", StandardCharsets.UTF_8)
            return GetProcAddressHandle.value.invokeWithArguments(
                moduleHandle,
                name,
            ) as MemorySegment
        }
    }

    fun getProcAddress(moduleHandle: MemorySegment, procedureName: String): MemorySegment {
        val pointer = tryGetProcAddress(moduleHandle, procedureName)
        if (pointer == MemorySegment.NULL) {
            throw WinRTExceptionTranslator.exceptionFor(lastErrorAsHResult(), "GetProcAddress($procedureName)")
        }
        return pointer
    }

    fun freeLibrary(moduleHandle: MemorySegment): Boolean {
        ensureWindows()
        if (moduleHandle == MemorySegment.NULL) {
            return false
        }
        return (FreeLibraryHandle.value.invokeWithArguments(moduleHandle) as Int) != 0
    }

    fun tryGetModuleHandleExFromAddress(address: MemorySegment): MemorySegment {
        ensureWindows()
        if (address == MemorySegment.NULL) {
            return MemorySegment.NULL
        }
        Arena.ofConfined().use { arena ->
            val moduleOut = arena.allocate(ValueLayout.ADDRESS)
            val ok = GetModuleHandleExWHandle.value.invokeWithArguments(
                getModuleHandleExFlagFromAddress,
                address,
                moduleOut,
            ) as Int
            return if (ok == 0) {
                MemorySegment.NULL
            } else {
                moduleOut.get(ValueLayout.ADDRESS, 0)
            }
        }
    }

    fun isReadableMemory(address: MemorySegment, sizeBytes: Long): Boolean {
        ensureWindows()
        if (address == MemorySegment.NULL || sizeBytes <= 0L) {
            return false
        }
        Arena.ofConfined().use { arena ->
            val info = arena.allocate(memoryBasicInformationSize)
            val bytes = VirtualQueryHandle.value.invokeWithArguments(
                address,
                info,
                memoryBasicInformationSize,
            ) as Long
            if (bytes == 0L) {
                return false
            }
            val state = info.get(ValueLayout.JAVA_INT, memoryBasicInformationStateOffset)
            val protect = info.get(ValueLayout.JAVA_INT, memoryBasicInformationProtectOffset)
            val regionSize = info.get(ValueLayout.JAVA_LONG, memoryBasicInformationRegionSizeOffset)
            return state == memCommit &&
                protect and pageNoAccess == 0 &&
                protect and pageGuard == 0 &&
                protect and pageReadableMask != 0 &&
                regionSize >= sizeBytes
        }
    }

    fun tryFormatMessage(hResult: HResult): String? {
        ensureWindows()
        Arena.ofConfined().use { arena ->
            val messageOut = arena.allocate(ValueLayout.ADDRESS)
            val charCount = FormatMessageWHandle.value.invokeWithArguments(
                0x13FF,
                MemorySegment.NULL,
                hResult.value,
                0,
                messageOut,
                0,
                MemorySegment.NULL,
            ) as Int
            if (charCount <= 0) {
                return null
            }
            val messagePointer = messageOut.get(ValueLayout.ADDRESS, 0)
            if (messagePointer == MemorySegment.NULL) {
                return null
            }
            try {
                return readUtf16Message(messagePointer, charCount)
            } finally {
                LocalFreeHandle.value.invokeWithArguments(messagePointer)
            }
        }
    }

    fun lastErrorAsHResult(): HResult {
        ensureWindows()
        val errorCode = GetLastErrorHandle.value.invokeExact() as Int
        return ExceptionHelpers.hResultFromWin32(errorCode)
    }

    fun checkSucceeded(result: Int) {
        val hResult = HResult(result)
        if (hResult.isFailure) {
            throw WinRTExceptionTranslator.exceptionFor(hResult)
        }
    }

    private fun downcall(
        lookup: SymbolLookup,
        symbolName: String,
        descriptor: FunctionDescriptor,
    ): MethodHandle {
        ensureWindows()
        val symbol = lookup.find(symbolName).orElseThrow {
            IllegalStateException("Missing Win32 symbol: $symbolName")
        }
        return linker.downcallHandle(symbol, descriptor)
    }

    private fun optionalDowncall(
        lookup: SymbolLookup,
        symbolName: String,
        descriptor: FunctionDescriptor,
    ): MethodHandle? =
        lookup.find(symbolName)
            .map { linker.downcallHandle(it, descriptor) }
            .orElse(null)

    private fun optionalDowncall(
        moduleHandle: MemorySegment?,
        symbolName: String,
        descriptor: FunctionDescriptor,
    ): MethodHandle? {
        if (moduleHandle == null || moduleHandle == MemorySegment.NULL) {
            return null
        }
        val symbol = tryGetProcAddress(moduleHandle, symbolName)
        if (symbol == MemorySegment.NULL) {
            return null
        }
        return linker.downcallHandle(symbol, descriptor)
    }

    private fun ensureWindows() {
        check(PlatformRuntime.isWindows) {
            "Windows runtime interop is only supported on Windows hosts."
        }
    }

    @PublishedApi
    internal fun invokeUnknownRefCountMethod(unknown: RawAddress, slot: Int): UInt {
        ensureWindows()
        if (PlatformAbi.isNull(unknown)) {
            return 0u
        }
        return ComVtableInvoker.invoke(unknown.asRawComPtr(), slot).toUInt()
    }

    fun resolveModulePath(fileName: String): String =
        (WinRTRuntimeAssets.resolveAssetPath(fileName)
            ?: Path.of(System.getProperty("user.dir") ?: ".", fileName))
            .toString()

    private fun readUtf16Message(pointer: MemorySegment, charCount: Int): String {
        val sized = pointer.reinterpret(charCount.toLong() * ValueLayout.JAVA_CHAR.byteSize())
        val chars = CharArray(charCount)
        var index = 0
        while (index < charCount) {
            chars[index] = sized.get(ValueLayout.JAVA_CHAR, index.toLong() * ValueLayout.JAVA_CHAR.byteSize())
            index += 1
        }
        return String(chars)
    }
}

internal val WindowsRuntimePlatform = WinRTPlatformApi

internal actual inline fun <T> withQueryInterfaceResult(
    unknown: RawAddress,
    interfaceId: Guid,
    consume: (Int, RawAddress) -> T,
): T = withQueryInterfaceScratchResult(unknown, interfaceId, consume)

internal actual inline fun <T> withResolvedInterfaceResult(
    instance: RawComPtr,
    interfaceId: Guid,
    consume: (Int, RawAddress) -> T,
): T = withIidResultScratch(interfaceId, { iid, out ->
    ComVtableInvoker.invokeArgs(instance, COM_RESOLVE_SLOT, iid, out)
}, consume)

private val inProcFreeThreadedMarshaler = guidOf("0000033A-0000-0000-C000-000000000046")

internal actual fun retainBorrowedDelegate(pointer: RawComPtr): WinRTObjectReferenceMarshalingType {
    retainBorrowedComPointer(pointer)
    return WinRTObjectReferenceMarshalingType.Unknown
}

internal actual fun classifyComAgility(pointer: RawComPtr): Boolean {
    if (!hasQueryInterface(pointer)) {
        return true
    }

    if (supportsComInterface(pointer.asRawAddress(), IID.IAgileObject)) {
        return true
    }

    return withQueryInterfaceResult(pointer.asRawAddress(), IID.IMarshal) { hr, marshal ->
        if (hr < 0 || PlatformAbi.isNull(marshal)) return@withQueryInterfaceResult false
        try {
            matchesInProcMarshaler(marshal, inProcFreeThreadedMarshaler)
        } finally {
            WinRTPlatformApi.releaseRaw(marshal)
        }
    }
}

private fun hasQueryInterface(pointer: RawComPtr): Boolean {
    val vtable = PlatformAbi.readPointerAt(pointer.asRawAddress(), 0)
    return !PlatformAbi.isNull(vtable) &&
        !PlatformAbi.isNull(PlatformAbi.readPointerAt(vtable, IUnknownVftblSlots.QueryInterface))
}

private fun matchesInProcMarshaler(marshal: RawAddress, expected: Guid): Boolean =
    withWinRTStructStorage(2L * Guid.BYTE_SIZE, Long.SIZE_BYTES.toLong()) { iid ->
        IID.IUnknown.writeTo(iid)
        val result = PlatformAbi.slice(iid, Guid.BYTE_SIZE.toLong(), Guid.BYTE_SIZE.toLong())
        HResult(ComVtableInvoker.invokeArgs(
            marshal.asRawComPtr(), MarshalInterfaceVftbl.GetUnmarshalClass, iid,
            PlatformAbi.nullPointer, WinRTMarshalingContext.InProc, PlatformAbi.nullPointer,
            WinRTMarshalingFlags.Normal, result,
        )).requireSuccess("IMarshal.GetUnmarshalClass")
        PlatformAbi.readGuid(result) == expected
    }

internal actual fun createTypeNameInput(name: String, kind: Int): TypeNameInput {
    check(PlatformRuntime.isWindows)
    val block = Arena.ofAuto().allocate(typeNameCharsOffset + (name.length + 1L) * 2, 8)
    for (i in name.indices) block.set(ValueLayout.JAVA_CHAR, typeNameCharsOffset + i * 2L, name[i])
    initializeTypeNameInput(block.asRawAddress(), name.length, kind)
    return TypeNameInput(block.asRawAddress(), block)
}

internal actual fun putBorrowedTypeNameForActiveCall(instance: RawComPtr, slot: Int, value: kotlin.reflect.KClass<*>?) {
    putManagedTypeName(instance, slot, TypeProjection.resolveManagedTypeName(value))
}

@PublishedApi
internal fun winRTInvokeObjectJavaTypeNameSetter(receiver: WinRTObjectBase<*>, slot: Int, value: Class<*>?) {
    beginObjectCallJvm(receiver)
    try {
        putBorrowedJavaTypeNameForActiveCall(pointerForActiveObjectCallJvm(receiver), slot, value)
    } finally {
        endObjectCallJvm(receiver)
    }
}

@PublishedApi
internal fun putBorrowedJavaTypeNameForActiveCall(instance: RawComPtr, slot: Int, value: Class<*>?) {
    putManagedTypeName(instance, slot, TypeProjection.resolveManagedJavaTypeName(value))
}

private fun putManagedTypeName(instance: RawComPtr, slot: Int, name: ManagedTypeName) {
    val abi = name.input.abi
    val hr = try {
        if (JvmNativeBridge.isAvailable) JvmNativeBridge.putTypeName(instance.asRawAddress().value, slot, abi.value)
        else ComVtableInvoker.invokeArgs(instance, slot, abi)
    } finally {
        winRTKeepAlive(name)
    }
    WinRTPlatformApi.checkSucceededRaw(hr)
}

internal actual fun ComPtr.readOptionalQueriedInt32(interfaceId: Guid, slot: Int): Int? =
    withCallPointer { active ->
        if (!JvmNativeBridge.isAvailable || isAggregated || hasReferenceTracker) {
            readOptionalQueriedInt32WithLease(active, interfaceId, slot)
        } else {
            val packed = JvmNativeBridge.optionalPacked32(
                active.asRawAddress().value, interfaceId.abiLowBits, interfaceId.abiHighBits, slot,
            )
            val hr = winRTPackedScalarResultHResult(packed)
            if (hr == KnownHResults.S_FALSE.value) null else {
                WinRTPlatformApi.checkSucceededRaw(hr)
                packed.toInt()
            }
        }
    }

internal actual fun readOwnedTypeNameForActiveCall(instance: RawComPtr, slot: Int): kotlin.reflect.KClass<*>? =
    TypeNameSupport.typeNameCache.readOwnedTypeName(instance, slot)

@PublishedApi
internal actual inline fun probeIdentityAndAgility(
    pointer: RawAddress, classify: (WinRTObjectReferenceMarshalingType) -> Unit,
): Long {
    return acquireNativeScalarScratchFrame().use { frame ->
        val code = queryIdentityAndAgility(pointer, frame)
        decodeIdentityAndAgility(frame.readInt64(), code, classify)
    }
}

@PublishedApi
internal fun queryIdentityAndAgility(pointer: RawAddress, frame: NativeScalarScratchFrame): Int {
    if (JvmNativeBridge.isAvailable) return JvmNativeBridge.queryIdentityAndAgility(pointer.value, frame.pointer.value)
    val key = queryComIdentityKey(pointer)
    val agile = ComThreadingSupport.isFreeThreaded(pointer.asRawComPtr())
    PlatformAbi.writePointer(frame.pointer, RawAddress(key))
    return if (agile) 1 else 0
}

internal actual fun queryComIdentityKey(pointer: RawAddress): Long =
    if (JvmNativeBridge.isAvailable) acquireNativeScalarScratchFrame().use { frame ->
        WinRTPlatformApi.checkSucceededRaw(JvmNativeBridge.queryIdentity(pointer.value, frame.pointer.value))
        frame.readInt64()
    } else withQueryInterfaceResult(pointer, IID.IUnknown) { hResult, identity ->
        if (hResult == KnownHResults.E_NOINTERFACE.value || PlatformAbi.isNull(identity)) {
            return@withQueryInterfaceResult PlatformAbi.pointerKey(pointer)
        }
        WinRTPlatformApi.checkSucceededRaw(hResult)
        try {
            PlatformAbi.pointerKey(identity)
        } finally {
            WinRTPlatformApi.releaseRaw(identity)
        }
    }

internal actual inline fun readInspectableClassNameAfterIdentity(pointer: RawAddress, onAlias: (Long) -> Unit): String? {
    if (!JvmNativeBridge.isAvailable) return readInspectableClassNameWithSeparateIdentity(pointer, onAlias)
    acquireNativeStructScratchFrame(16, 8, clear = false).use { frame ->
        val hr = JvmNativeBridge.queryIdentityAndClassName(pointer.value, frame.pointer.value)
        val identity = frame.readInt64Carrier()
        if (identity == 0L) WinRTPlatformApi.checkSucceededRaw(hr)
        if (identity != pointer.value) {
            // C deliberately skipped slot 4. An alias hit returns non-locally here.
            onAlias(identity)
            return tryReadRuntimeClassName(pointer)
        }
        if (hr < 0) return null
        val name = frame.readPointerAt(8)
        if (PlatformAbi.isNull(name)) return null
        try {
            return PlatformAbi.readRuntimeClassName(name)
        } finally {
            WinRTPlatformApi.windowsDeleteStringRaw(name)
        }
    }
}

internal actual fun tryReadRuntimeClassName(pointer: RawAddress): String? =
    acquireNativeScalarScratchFrame().use { frame ->
        val hr = ComVtableInvoker.invokeArgs(pointer.asRawComPtr(), IInspectableVftblSlots.GetRuntimeClassName, frame.pointer)
        if (hr < 0) null else frame.consumeOwnedRuntimeClassName()
    }

@PublishedApi
internal actual fun readReferenceScalarBits(pointer: RawAddress): Long = readScalarGetterBits(pointer, 6)

internal actual fun readPlatformPropertyValue(pointer: RawAddress): Any? =
    ValueBoxingInterop.readPropertyValue(pointer, ValueBoxingInterop.readPropertyType(pointer.asRawComPtr()))

internal actual fun readScalarGetterBits(pointer: RawAddress, slot: Int): Long =
    acquireNativeScalarScratchFrame().use { frame ->
        val hr = if (JvmNativeBridge.isAvailable) JvmNativeBridge.getWord64(pointer.value, slot, frame.pointer.value)
        else ComVtableInvoker.invokeArgs(pointer.asRawComPtr(), slot, frame.pointer)
        WinRTPlatformApi.checkSucceededRaw(hr)
        frame.readInt64()
    }

internal actual fun readIndexedScalarBits(instance: RawComPtr, slot: Int, index: UInt): Long =
    acquireNativeScalarScratchFrame().use { frame ->
        val hr = if (JvmNativeBridge.isAvailable) {
            JvmNativeBridge.getIndexedWord64(instance.asRawAddress().value, slot, index.toInt(), frame.pointer.value)
        } else winRTDirectInvokeHResultUInt32Address(instance, slot, index, frame.pointer)
        WinRTPlatformApi.checkSucceededRaw(hr)
        frame.readInt64()
    }

internal actual fun tryReadQueriedScalarArray(
    pointer: RawAddress, interfaceId: Guid, adapter: WinRTValueAdapter<*>,
): Array<Any?>? {
    if (!JvmNativeBridge.isAvailable) return WinRTValueBoxing.withQueriedInterface(pointer, interfaceId) { reference ->
        ValueBoxingInterop.readReferenceArrayValue(adapter, reference)
    }
    return acquireNativeStructScratchFrame(16, 8, clear = false).use { frame ->
        val status = JvmNativeBridge.readQueried(pointer.value, interfaceId, 6, 1, frame.pointer.value)
        if (status and QUERIED_REFERENCE_VALUE_PRESENT == 0L) return null
        WinRTPlatformApi.checkSucceededRaw(status.toInt())
        adapter.consumeOwnedArray(frame.readInt32Carrier(), frame.readPointerAt(8))
    }
}

internal actual fun tryConsumeQueriedScalarArray(
    pointer: RawAddress, interfaceId: Guid, adapter: WinRTValueAdapter<*>,
): Array<Any?>? = consumeIfProjected(pointer) { tryReadQueriedScalarArray(pointer, interfaceId, adapter) }

internal actual inline fun <T> readVtableArrayResult(
    instance: RawComPtr,
    slot: Int,
    consume: (Int, RawAddress) -> T,
): T = acquireNativeStructScratchFrame(
    sizeBytes = 2L * NativeAbiLayout.ADDRESS.byteSize,
    alignmentBytes = NativeAbiLayout.ADDRESS.byteAlignment,
).use { frame ->
    val countOut = frame.pointer
    val hr = if (JvmNativeBridge.isAvailable) {
        JvmNativeBridge.getArrayResult(instance.asRawAddress().value, slot, countOut.value)
    } else {
        val dataOut = PlatformAbi.slice(countOut, NativeAbiLayout.ADDRESS.byteSize, NativeAbiLayout.ADDRESS.byteSize)
        ComVtableInvoker.invokeArgs(instance, slot, countOut, dataOut)
    }
    WinRTPlatformApi.checkSucceededRaw(hr)
    consume(frame.readInt32Carrier(), frame.readPointerAt(NativeAbiLayout.ADDRESS.byteSize))
}

internal actual inline fun <T> withVtablePointerResult(
    instance: RawComPtr,
    slot: Int,
    consume: (Int, RawAddress) -> T,
): T = withWinRTScalarResult { resultOut ->
    val hr = ComVtableInvoker.invokeArgs(instance, slot, resultOut)
    consume(hr, PlatformAbi.readPointer(resultOut))
}

internal actual inline fun <T> withVtablePointerResult(
    instance: RawComPtr,
    slot: Int,
    index: UInt,
    consume: (Int, RawAddress) -> T,
): T {
    // The frame already owns a sized segment. Keep it alive through conversion
    // and avoid reconstructing a second segment from the output address.
    val frame = acquireNativeScalarScratchFrame(clear = true)
    return try {
        val hr = if (JvmNativeBridge.isAvailable) {
            JvmNativeBridge.getIndexedWord64(instance.value, slot, index.toInt(), frame.pointer.value)
        } else ComVtableInvoker.invokeArgs(instance, slot, index, frame.pointer)
        consume(hr, frame.readPointer())
    } finally {
        frame.close()
    }
}

@PublishedApi
internal actual fun consumeReferenceScalarBits(pointer: RawAddress): Long = consumeOwnedScalarBits(pointer, 6)

internal actual fun consumeOwnedScalarBits(pointer: RawAddress, slot: Int): Long = try {
    readScalarGetterBits(pointer, slot)
} finally {
    WinRTPlatformApi.releaseRaw(pointer)
}

internal actual fun <T : Any> tryReadQueriedReferenceScalar(
    unknown: RawAddress,
    interfaceId: Guid,
    reader: WinRTScalarValueReader<T>,
): T? = acquireNativeScalarScratchFrame().use { frame ->
    val status = if (JvmNativeBridge.isAvailable) {
        JvmNativeBridge.readQueried(unknown.value, interfaceId, 6, 0, frame.pointer.value)
    } else readQueriedReferenceValue(unknown, interfaceId, frame.pointer)
    if (status and QUERIED_REFERENCE_VALUE_PRESENT == 0L) return null
    WinRTPlatformApi.checkSucceededRaw(status.toInt())
    reader.fromBits(frame.readInt64())
}

internal actual fun <T : Any> tryConsumeQueriedReferenceScalar(
    unknown: RawAddress,
    interfaceId: Guid,
    reader: WinRTScalarValueReader<T>,
): T? = consumeIfProjected(unknown) { tryReadQueriedReferenceScalar(unknown, interfaceId, reader) }

internal actual fun readQueriedReferenceValue(
    unknown: RawAddress,
    interfaceId: Guid,
    valueOut: RawAddress,
): Long = withQueryInterfaceResult(unknown, interfaceId) { queryResult, reference ->
    if (queryResult == KnownHResults.E_NOINTERFACE.value || PlatformAbi.isNull(reference)) {
        queryResult.toLong() and 0xffffffffL
    } else {
        val valueResult = if (queryResult < 0) queryResult else try {
            ComVtableInvoker.invokeArgs(reference.asRawComPtr(), 6, valueOut)
        } finally {
            WinRTPlatformApi.releaseRaw(reference)
        }
        QUERIED_REFERENCE_VALUE_PRESENT or (valueResult.toLong() and 0xffffffffL)
    }
}

internal actual fun supportsComInterface(unknown: RawAddress, interfaceId: Guid): Boolean {
    val pointer = tryQueryComInterface(unknown, interfaceId)
    if (PlatformAbi.isNull(pointer)) return false
    WinRTPlatformApi.releaseRaw(pointer)
    return true
}

internal actual fun tryQueryComInterface(unknown: RawAddress, interfaceId: Guid): RawAddress =
    withQueryInterfaceResult(unknown, interfaceId) { hr, pointer -> if (hr < 0) RawAddress.Null else pointer }

internal data class PointerResult(
    val hResult: HResult,
    val pointer: MemorySegment,
)

private fun PointerResult.toNativePointerResult(): NativePointerResult =
    NativePointerResult(hResult.value, pointer.asRawAddress())

/** Writes [guid] as 16 little-endian bytes into [destination]. */
private fun writeGuidTo(guid: Guid, destination: MemorySegment) {
    PlatformAbi.writeGuid(destination.asRawAddress(), guid)
}
