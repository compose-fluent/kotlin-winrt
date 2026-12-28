package io.github.composefluent.winrt.runtime

// Keep uncommon ownership paths out of Native call-site root frames.
@OptIn(ExperimentalMultiplatform::class)
@OptionalExpectation
@Target(AnnotationTarget.FUNCTION, AnnotationTarget.PROPERTY)
internal expect annotation class NoNativeInline()

// NoInline stops the Kotlin inliner. LLVM can still fold a single-use function
// into its caller, including its GC frame. Preserve selected cold entry points.
@OptIn(ExperimentalMultiplatform::class)
@OptionalExpectation
@Target(AnnotationTarget.FUNCTION)
@Retention(AnnotationRetention.BINARY)
internal expect annotation class RetainNativeEntry()

// Keep Native's call-site fast paths while JVM callers share the existing runtime methods.
@PublishedApi
internal expect val inlineManagedProjectionCalls: Boolean

@PublishedApi
internal expect fun beginComCall(reference: ComObjectReference)

@PublishedApi
internal expect fun pointerForActiveComCall(reference: ComObjectReference): RawComPtr

// Both targets use RawComObjectReferenceSupport's CsWinRT 3 lifetime contract.
// Native expands the transitions at the ABI call; JVM leaves small helpers for
// its JIT so projected getters stay below HotSpot's hot-method inlining budget.
@PublishedApi
internal expect inline fun beginComCall(support: RawComObjectReferenceSupport)

@PublishedApi
internal expect inline fun endComCall(reference: ComObjectReference)
