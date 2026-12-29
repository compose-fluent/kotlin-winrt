plugins {
    kotlin("multiplatform")
    id("io.github.compose-fluent.windows-toolkit")
    id("maven-publish")
}

group = "io.github.composefluent.winrt.consumer"
version = "1.0"
publishing {
    repositories {
        maven {
            name = "Fixture"
            url = uri(rootDir.resolve("build/fixture-maven"))
        }
    }
}

kotlin {
    jvmToolchain(25)
    jvm { compilerOptions { freeCompilerArgs.add("-Xno-optimize") } }
    mingwX64()
}

val selectNamespaces = providers.gradleProperty("selectNamespaces").map(String::toBooleanStrict).orElse(false)

windows {
    packageReferences {
        windowsSdk("10.0.26100.0", includeExtensions = false, generateProjection = true)
        if (selectNamespaces.get()) {
            namespace("Windows.Web.Http.Filters")
            namespace("Windows.Security.Cryptography.Certificates")
            namespace("Windows.Media.Core")
            namespace("Windows.Foundation")
        } else {
            type("Windows.Web.Http.Filters.HttpBaseProtocolFilter")
            type("Windows.Security.Cryptography.Certificates.ChainValidationResult")
            type("Windows.Media.Core.MediaSource")
            type("Windows.Foundation.Uri")
        }
    }
}
