plugins {
    kotlin("multiplatform") apply false
    id("io.github.compose-fluent.windows-toolkit") apply false
}

subprojects {
    configurations.configureEach {
        resolutionStrategy.eachDependency {
            check(!requested.name.startsWith("winrt-projections-")) {
                "Unexpected prebuilt projection dependency in $path: $requested"
            }
        }
    }
}
