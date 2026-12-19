package io.github.composefluent.winrt.runtime

/**
 * Link contract used by generated projections on both JVM and mingwX64.
 *
 * This is the minimum runtime surface required by newly compiled projections. ABI 2 adds
 * shared call lifetime, type registration and dispatcher entry points and retains ABI 1.
 * SDK, package and Kotlin compiler versions are independent of this contract.
 */
const val WINRT_PROJECTION_RUNTIME_ABI_VERSION: Int = 2
