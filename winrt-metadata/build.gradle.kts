plugins {
    `java-library`
    alias(libs.plugins.kotlinJvm)
    alias(libs.plugins.kotlinSerialization)
    id("build-convention")
    id("winrt.publish")
}

description = "WinMD metadata loading and model construction for the Kotlin WinRT projection"

dependencies {
    api(project(":winrt-runtime:contracts"))
    implementation(libs.kotlinx.serialization.json)
    testImplementation(libs.junit)
}

tasks.test {
    testLogging.exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    for (name in listOf("KOTLIN_WINRT_WINDOWS_WINMD", "KOTLIN_WINRT_WINDOWS_APP_SDK_NUGET")) {
        providers.environmentVariable(name).orNull?.takeIf(String::isNotBlank)?.let { path ->
            inputs.file(path).withPropertyName(name).withPathSensitivity(PathSensitivity.NAME_ONLY)
        }
    }
}
