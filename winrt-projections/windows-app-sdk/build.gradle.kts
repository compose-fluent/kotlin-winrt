import java.util.zip.ZipFile
import io.github.composefluent.winrt.build.projectionArtifactVersion

plugins {
    alias(libs.plugins.kotlinMultiplatform)
    id("winrt.projection-aggregator")
    id("io.github.compose-fluent.windows-toolkit")
}

description = "Aggregates the Windows App SDK projections."

base {
    archivesName.set("winrt-projections-windows-app-sdk")
}

val projectionWindowsSdkVersion = providers.gradleProperty("kotlinWinRT.projections.windowsSdkVersion")
    .orElse("10.0.26100.0")
val projectionWindowsAppSdkVersion = providers.gradleProperty("kotlinWinRT.projections.windowsAppSdkVersion")
    .orElse("2.5.1")
val projectionWindowsAppSdkArtifactVersion = providers.gradleProperty("kotlinWinRT.projections.windowsAppSdkArtifactVersion")
    .orElse(providers.provider { projectionArtifactVersion(projectionWindowsAppSdkVersion.get(), rootProject.version.toString()) })

version = projectionWindowsAppSdkArtifactVersion.get()

mavenPublishing {
    coordinates(group.toString(), "winrt-projections-windows-app-sdk", version.toString())
}

kotlin {
    jvm()
    mingwX64()
}

val appSdkComponents = listOf(
    "windows-app-sdk-interactive-experiences",
    "windows-app-sdk-foundation",
    "windows-app-sdk-winui",
    "windows-app-sdk-widgets",
    "windows-app-sdk-ai",
    "windows-app-sdk-ml",
    "windows-app-sdk-search",
)

dependencies {
    commonMainCompileOnly(project(":winrt-projections:windows-sdk"))
    appSdkComponents.forEach { commonMainApi(project(":winrt-projections:$it")) }
    commonMainApi(project(":winrt-projections:windows-webview2"))
}

// Preserve the runtime package reference without selecting any local projection sources.
windows {
    packageReferences {
        windowsSdk(projectionWindowsSdkVersion.get(), includeExtensions = false, generateProjection = false)
        nugetPackage("Microsoft.WindowsAppSDK", projectionWindowsAppSdkVersion.get()) {
            generateProjection = false
        }
    }
}

val audit = tasks.register("auditGeneratedWinRTProjectionOutput") {
    group = "verification"
    val jars = configurations.detachedConfiguration(*appSdkComponents.map {
        dependencies.project(mapOf("path" to ":winrt-projections:$it", "configuration" to "jvmRuntimeElements"))
    }.toTypedArray()).apply { isTransitive = false }
    appSdkComponents.forEach { dependsOn(":winrt-projections:$it:auditGeneratedWinRTProjectionOutput") }
    val expectedCount = appSdkComponents.size
    inputs.files(jars)
    doLast {
        check(inputs.files.files.size == expectedCount) { "Expected $expectedCount component JARs" }
        val owners = mutableMapOf<String, String>()
        inputs.files.forEach { jar ->
            ZipFile(jar).use { zip ->
                zip.entries().asSequence().map { it.name }.filter { it.endsWith(".class") }.forEach { name ->
                    val previous = owners.put(name, jar.name)
                    check(previous == null) { "$name is present in both $previous and ${jar.name}" }
                }
            }
        }
    }
}

tasks.named("check") { dependsOn(audit) }
