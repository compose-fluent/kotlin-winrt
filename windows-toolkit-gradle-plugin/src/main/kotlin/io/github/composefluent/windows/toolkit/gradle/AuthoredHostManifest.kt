@file:OptIn(io.github.composefluent.winrt.runtime.InternalWinRTApi::class)

package io.github.composefluent.windows.toolkit.gradle

import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

internal typealias AuthoredHostManifestRecord = io.github.composefluent.winrt.runtime.AuthoredHostManifestRecord

internal fun File.readManifestJson(): JsonObject = parseManifestJson(takeIf(File::isFile)?.readText().orEmpty())

internal fun File.parseManifestJson(text: String): JsonObject {
    val content = text.removePrefix("\uFEFF")
    if (content.isBlank()) return JsonObject(emptyMap())
    return try {
        Json.parseToJsonElement(content) as? JsonObject ?: throw IllegalArgumentException("Expected a JSON object.")
    } catch (failure: IllegalArgumentException) {
        throw IllegalArgumentException("Malformed JSON in '$absolutePath'.", failure)
    }
}

internal fun JsonObject.identityStringMap(name: String): Map<String, String> {
    val fields = this[name] as? JsonObject ?: return emptyMap()
    return buildMap {
        for (key in fields.keys) {
            if (key.isNotBlank()) fields.identityString(key)?.let { put(key, it) }
        }
    }
}

// Keep absent and blank export names distinct until the consuming task has validated them.
internal fun JsonObject.hostManifest(): AuthoredHostManifestRecord {
    val host = AuthoredHostManifestRecord.fromJson(this)
    return host.copy(
        activatableClasses = host.activatableClasses.distinct().sorted(),
        activatableClassTargets = host.activatableClassTargets.toSortedMap(),
    )
}

internal fun File.requiredHostManifest(): AuthoredHostManifestRecord {
    val json = readManifestJson()
    val name = json.identityString("assemblyName")
        ?: throw IllegalArgumentException("Kotlin/WinRT authoring host manifest '$absolutePath' is missing assemblyName.")
    require(name.isNotBlank()) { "Kotlin/WinRT authoring host manifest '$absolutePath' has blank assemblyName." }
    return json.hostManifest()
}

internal fun readAuthoredHostManifestRecord(record: JsonObject): AuthoredHostManifestRecord? {
    val host = record.hostManifest()
    if (host.assemblyName.isBlank() || !host.hasClasses) return null
    return if (host.hostExportsClass?.isBlank() == true) host.copy(hostExportsClass = null) else host
}
