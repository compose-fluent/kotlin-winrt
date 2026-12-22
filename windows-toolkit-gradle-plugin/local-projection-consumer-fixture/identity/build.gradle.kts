plugins {
    kotlin("multiplatform")
    id("io.github.compose-fluent.windows-toolkit")
}

val identityProbe = providers.gradleProperty("identityProbe").getOrElse("identity")
require(identityProbe in setOf("identity", "construct", "typed", "erased"))

kotlin {
    jvmToolchain(25)
    mingwX64 {
        binaries.executable(listOf(RELEASE)) {
            baseName = "winrt_identity"
            entryPoint = "io.github.composefluent.winrt.consumer.identity.main"
            freeCompilerArgs += "-Xpartial-linkage-loglevel=error"
        }
    }
    sourceSets.getByName("winuiMain").dependencies {
        implementation("io.github.composefluent.winrt.consumer:bindings:1.0")
    }
    // Each compilation sees exactly one entry point, including during IR collection.
    sourceSets.getByName("mingwX64Main") {
        kotlin.srcDir("src/$identityProbe")
        if (identityProbe == "typed" || identityProbe == "erased") kotlin.srcDir("src/factory")
    }
}
