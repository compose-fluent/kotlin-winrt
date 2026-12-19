package io.github.composefluent.winrt.runtime

import kotlin.reflect.KClass

/**
 * Generated names exist independently of their Kotlin metadata. Resolving one of these keys
 * may run a generated initializer. Always call before entering a cache mutation or registry lock.
 * Native emits direct references at the use site, so it has no dynamic directory.
 */
internal interface ProjectionTypeDirectory {
    fun ensureClass(type: KClass<*>)
    fun ensureName(name: String)
    fun ensureHandle(handle: WinRTTypeHandle)
    fun ensureInterface(iid: Guid)
    fun checkOwner(name: String, type: KClass<*>, kind: String, base: String, iid: Guid?)
    fun clearForTests()
}

internal expect val projectionTypeDirectory: ProjectionTypeDirectory?
