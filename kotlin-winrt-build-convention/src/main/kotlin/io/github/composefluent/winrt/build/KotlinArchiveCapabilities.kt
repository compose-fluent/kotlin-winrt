package io.github.composefluent.winrt.build

import groovy.json.JsonOutput
import groovy.json.JsonSlurper
import java.io.File

// KGP 2.5 no longer creates a Native MavenPublication in archive mode. Its fallback
// capability uses the Gradle project name even when the legacy publication was renamed.
// Both Gradle and Kotlin Toolchain identify that replacement by the root Maven ID.
internal fun alignKotlinArchiveCapabilities(metadata: File, projectName: String) {
    val document = JsonSlurper().parse(metadata) as Map<*, *>
    val component = document["component"] as Map<*, *>
    val module = component["module"] as String
    val root = mapOf("group" to component["group"], "name" to module, "version" to component["version"])
    val target = root + ("name" to "$module-mingwx64")

    var changed = false
    for (variant in document["variants"] as List<*>) {
        val capabilities = (variant as Map<*, *>)["capabilities"] as? List<*> ?: continue
        if (capabilities.size != 2 || root !in capabilities || target in capabilities) continue
        val legacy = capabilities.singleOrNull { it is Map<*, *> && it["name"] == "$projectName-mingwx64" }
            ?: continue
        @Suppress("UNCHECKED_CAST")
        (legacy as MutableMap<String, Any?>).putAll(target)
        changed = true
    }
    if (changed) metadata.writeText(JsonOutput.prettyPrint(JsonOutput.toJson(document)) + "\n")
}
