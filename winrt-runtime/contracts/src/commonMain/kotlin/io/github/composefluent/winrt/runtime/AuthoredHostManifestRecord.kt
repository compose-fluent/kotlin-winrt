package io.github.composefluent.winrt.runtime

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** The same host document is consumed by packaging, JVM authoring and DLL discovery. */
@InternalWinRTApi
data class AuthoredHostManifestRecord(
    val assemblyName: String,
    val hostExportsClass: String?,
    val targetArtifact: String,
    val activatableClasses: List<String>,
    val activatableClassTargets: Map<String, String>,
) {
    val hasClasses: Boolean get() = activatableClasses.isNotEmpty() || activatableClassTargets.isNotEmpty()

    val classNames: Set<String> get() = buildSet {
        addAll(activatableClasses)
        addAll(activatableClassTargets.keys)
    }

    // Apply overrides before filtering the result by host kind (JAR or DLL).
    fun declaredTargets(): Map<String, String> {
        if (targetArtifact.isBlank() || activatableClasses.isEmpty()) return activatableClassTargets
        return buildMap {
            activatableClasses.forEach { put(it, targetArtifact) }
            putAll(activatableClassTargets)
        }
    }

    companion object {
        fun parse(text: String): AuthoredHostManifestRecord {
            val root = Json.parseToJsonElement(text.removePrefix("\uFEFF"))
            require(root is JsonObject) { "Expected a JSON object." }
            return fromJson(root)
        }

        fun fromJson(root: JsonObject): AuthoredHostManifestRecord {
            fun string(value: JsonElement?): String? = (value as? JsonPrimitive)?.takeIf { it.isString }?.content
            return AuthoredHostManifestRecord(
                assemblyName = string(root["assemblyName"]).orEmpty(),
                hostExportsClass = string(root["hostExportsClass"]),
                targetArtifact = string(root["targetArtifact"]).orEmpty(),
                activatableClasses = (root["activatableClasses"] as? JsonArray).orEmpty()
                    .mapNotNull { string(it)?.takeIf(String::isNotBlank) },
                activatableClassTargets = buildMap {
                    (root["activatableClassTargets"] as? JsonObject).orEmpty().forEach { (key, value) ->
                        if (key.isNotBlank()) string(value)?.let { put(key, it) }
                    }
                },
            )
        }
    }
}
