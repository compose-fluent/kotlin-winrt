plugins {
    kotlin("multiplatform")
    id("io.github.compose-fluent.windows-toolkit")
}

kotlin {
    jvmToolchain(25)
    val jvm = jvm()
    mingwX64 {
        binaries.sharedLib(listOf(RELEASE)) {
            baseName = "winrt_probe"
            freeCompilerArgs += "-Xpartial-linkage-loglevel=error"
        }
    }
    sourceSets.getByName("winuiMain").dependencies {
        implementation(project(":producer"))
        implementation(project(":reader"))
    }

    val main = jvm.compilations.getByName("main")
    tasks.register<JavaExec>("runProjectedCalls") {
        classpath(main.output.allOutputs, main.runtimeDependencyFiles)
        mainClass = "io.github.composefluent.winrt.consumer.MainKt"
        jvmArgs("--enable-native-access=ALL-UNNAMED")
    }
}
