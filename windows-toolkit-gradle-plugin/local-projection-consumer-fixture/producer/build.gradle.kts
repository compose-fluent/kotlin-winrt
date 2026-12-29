plugins {
    kotlin("multiplatform")
    id("io.github.compose-fluent.windows-toolkit")
}

kotlin {
    jvmToolchain(25)
    jvm()
    mingwX64()
    sourceSets.getByName("winuiMain").dependencies {
        api(project(":bindings"))
    }
}
