plugins {
    `kotlin-dsl`
}

dependencies {
    implementation("org.jetbrains.kotlin:kotlin-gradle-plugin:${libs.versions.kotlin.get()}")
    implementation("com.vanniktech:gradle-maven-publish-plugin:${libs.versions.mavenPublish.get()}")
    implementation("org.ow2.asm:asm:9.8")
    implementation("org.ow2.asm:asm-tree:9.8")
    testImplementation(kotlin("reflect"))
    testImplementation(libs.junit)
    testImplementation(gradleTestKit())
}

gradlePlugin {
    plugins {
        create("winRTProjectionAggregator") {
            id = "winrt.projection-aggregator"
            implementationClass = "io.github.composefluent.winrt.build.WinRTProjectionAggregatorConventionPlugin"
        }
        create("winRTPrebuiltProjection") {
            id = "winrt.prebuilt-projection"
            implementationClass = "io.github.composefluent.winrt.build.WinRTPrebuiltProjectionConventionPlugin"
        }
    }
}
