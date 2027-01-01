package io.github.composefluent.windows.toolkit.gradle

import kotlinx.serialization.json.*
import org.gradle.api.Project
import org.gradle.api.attributes.Attribute
import org.gradle.api.file.RegularFile
import org.gradle.api.provider.Provider
import org.jetbrains.kotlin.gradle.ExperimentalKotlinGradlePluginApi
import org.jetbrains.kotlin.gradle.dsl.KotlinMultiplatformExtension
import org.jetbrains.kotlin.gradle.plugin.KotlinPublicationFormat
import org.jetbrains.kotlin.gradle.plugin.getKotlinPluginVersion
import org.jetbrains.kotlin.gradle.plugin.mpp.KotlinNativeTarget
import java.io.File

// KGP 2.4 has no publicationFormat getter. Read the effective DSL value only on
// supported KGP versions, independently of the selected Native distribution.
@OptIn(ExperimentalKotlinGradlePluginApi::class)
internal fun Project.nativePublicationName(target: KotlinNativeTarget): String {
    if (getKotlinPluginVersion().startsWith("2.4.")) return target.name
    val kotlin = extensions.getByType(KotlinMultiplatformExtension::class.java)
    return if (kotlin.publishing.publicationFormat.orNull == KotlinPublicationFormat.KOTLIN_ARCHIVE)
        "kotlinMultiplatform" else target.name
}

internal val KAR_STATE = Attribute.of("org.jetbrains.kotlin.kar.state", String::class.java)
internal const val KAR_PLATFORM_ARTIFACTS = "platform-artifacts-extracted"
private const val KAR_COMPRESSION = "org.jetbrains.kotlin.kar.compression.method"

internal fun File.isNativeLibrary(): Boolean {
    check(!name.endsWith(".kar.xz") && extension != "kar") {
        "Untransformed Kotlin archive $this. Resolve Native dependencies with KGP 2.5 and $KAR_PLATFORM_ARTIFACTS."
    }
    return isDirectory || (isFile && extension == "klib")
}

// KGP takes the main compile output directly, bypassing the promoted outgoing
// artifact. A projection-only SDK has no main output. Supply its ABI header in
// the same platform slot before KGP compresses the archive.
internal fun Project.archiveProjectionHeader(reference: Provider<RegularFile>) {
    val header = zipTree(reference)
    tasks.matching { it.name == "assembleKotlinArchive" }.configureEach { task ->
        task.inputs.file(reference).withPropertyName("winrtProjectionHeader")
        task.doLast {
            val platform = it.outputs.files.singleFile.resolve("platform/mingwX64")
            check(!platform.resolve("default/manifest").exists()) { "Cannot replace a business KLIB in $platform" }
            header.visit { entry ->
                if (!entry.isDirectory) entry.copyTo(entry.relativePath.getFile(platform))
            }
        }
    }
}

internal fun JsonObject.mingwApi(): JsonObject = getValue("variants").jsonArray.map { it.jsonObject }.single { variant ->
    val attributes = variant["attributes"]?.jsonObject
    attributes?.get("org.jetbrains.kotlin.platform.type")?.jsonPrimitive?.content == "native" &&
        attributes["org.gradle.usage"]?.jsonPrimitive?.content == "kotlin-api" &&
        attributes["org.jetbrains.kotlin.native.target"]?.jsonPrimitive?.content in listOf(null, "mingw_x64") &&
        WINRT_NATIVE_PROJECTION_ARTIFACT.name !in attributes && variant["files"] != null &&
        !variant.getValue("name").jsonPrimitive.content.endsWith("-winrt-default")
}

internal fun JsonObject.isKotlinArchive() = KAR_COMPRESSION in getValue("attributes").jsonObject

internal fun JsonObject.withNativeFiles(kind: String, files: List<JsonElement>): JsonObject = JsonObject(this + mapOf(
    "name" to JsonPrimitive(getValue("name").jsonPrimitive.content + "-winrt-$kind"),
    "attributes" to JsonObject(getValue("attributes").jsonObject - KAR_COMPRESSION - KAR_STATE.name +
        (WINRT_NATIVE_PROJECTION_ARTIFACT.name to JsonPrimitive(kind))),
    "files" to JsonArray(files),
))

// Gradle infers artifactType=xz only when the KAR is the sole artifact of
// the variant. A mixed file list bypasses KGP's decompression and extraction.
// Use a separate capability of the same component for the accompanying files.
internal fun JsonObject.archiveWithSupplement(
    archive: JsonObject, kind: String, files: List<JsonElement>,
): List<JsonObject> {
    val component = getValue("component").jsonObject
    val capability = buildJsonObject {
        put("group", component.getValue("group"))
        put("name", component.getValue("module").jsonPrimitive.content + "-winrt-mingwx64-$kind")
        put("version", component.getValue("version"))
    }
    val dependency = buildJsonObject {
        put("group", component.getValue("group"))
        put("module", component.getValue("module"))
        putJsonObject("version") { put("requires", component.getValue("version")) }
        putJsonArray("requestedCapabilities") { add(capability) }
    }
    val dependencies = archive["dependencies"]?.jsonArray.orEmpty()
    val supplement = buildJsonObject {
        put("name", archive.getValue("name").jsonPrimitive.content + if (kind == "header") "-winrt-header" else "-files")
        put("attributes", JsonObject(archive.getValue("attributes").jsonObject - KAR_COMPRESSION - KAR_STATE.name +
            (WINRT_NATIVE_PROJECTION_ARTIFACT.name to JsonPrimitive(kind))))
        putJsonArray("capabilities") { add(capability) }
        put("files", JsonArray(files))
    }
    return listOf(JsonObject(archive + ("dependencies" to JsonArray(dependencies + dependency))), supplement)
}

internal fun JsonObject.writeNativeVariants(metadata: File, replacements: List<JsonObject>) {
    val updated = (getValue("variants").jsonArray.map { it.jsonObject } + replacements)
        .associateByTo(linkedMapOf()) { it.getValue("name") }
    val api = updated.getValue(mingwApi().getValue("name"))
    // With multiple compatible variants Gradle prefers an exact capability match.
    // KGP's KAR variant advertises both root and target. Keep that mapping and
    // expose the same files with just the implicit root capability for plain KMP.
    if (api.isKotlinArchive() && api["capabilities"]?.jsonArray.orEmpty().size > 1) {
        val name = JsonPrimitive(api.getValue("name").jsonPrimitive.content + "-winrt-default")
        updated[name] = JsonObject(api - "capabilities" + ("name" to name))
    }
    val result = JsonObject(this + ("variants" to JsonArray(updated.values.toList())))
    metadata.writeText(Json { prettyPrint = true }.encodeToString(JsonObject.serializer(), result) + "\n")
}
