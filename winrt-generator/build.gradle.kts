import org.gradle.api.tasks.testing.Test

plugins {
    alias(libs.plugins.kotlinJvm)
    id("build-convention")
    id("winrt.publish")
    application
}

description = "Kotlin source generator for WinRT and WinUI projection bindings"

kotlin.compilerOptions.optIn.add("io.github.composefluent.winrt.runtime.InternalWinRTApi")

// Read the runtime's binary annotations without loading or publishing its implementation.
val intrinsicCatalog by configurations.creating {
    isCanBeConsumed = false
    isTransitive = false
}

// The toolkit compiles against generator classes. Only executing or packaging
// the generator requires the runtime-derived intrinsic catalog.
configurations.consumable("generatorCompileClasses") {
    outgoing.artifact(tasks.compileKotlin.flatMap { it.destinationDirectory }) {
        builtBy(tasks.compileKotlin)
        type = "java-classes-directory"
    }
}

tasks.processResources {
    dependsOn(intrinsicCatalog)
    from({ zipTree(intrinsicCatalog.singleFile) }) {
        include("io/github/composefluent/winrt/runtime/WinRTProjectionIntrinsic.class")
        eachFile { path = "META-INF/winrt/projection-intrinsics.bin" }
        includeEmptyDirs = false
    }
}

dependencies {
    intrinsicCatalog(project(path = ":winrt-runtime", configuration = "jvmRuntimeElements"))
    implementation(projects.winrtRuntime.contracts)
    implementation(projects.winrtMetadata)
    implementation(projects.winrtCompilerPlugin.callsiteContract)
    implementation(libs.kotlinpoet)
    implementation(libs.kotlinx.serialization.json)
    testImplementation(libs.junit)
}

application {
    mainClass.set("io.github.composefluent.winrt.projections.generator.KotlinProjectionGeneratorCliKt")
}

tasks.withType<Test>().configureEach {
    minHeapSize = "128m"
    // The main build sets the test heap and collector centrally.
    if (rootProject.name != "kotlin-winrt") {
        maxHeapSize = "768m"
        jvmArgs("-XX:+UseSerialGC")
    }
    jvmArgs(
        "-XX:TieredStopAtLevel=1",
        "-XX:CICompilerCount=1",
        "-XX:HeapBaseMinAddress=8g",
    )
}

// The fixture is rendered by the real generator and compiled by both runtime test targets.
// A separate task makes source production explicit, including after a clean/cache restore.
val generateCallSiteIntegrationSources by tasks.registering(Test::class) {
    group = "verification"
    description = "Generates actual projection source for JVM and Native ABI integration tests."
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    filter.includeTestsMatching("*.KotlinScalarCallSiteSourceTest.scalar_conversions_and_storage_are_lowered_from_generated_markers")
    filter.includeTestsMatching("*.KotlinScalarCallSiteSourceTest.reference_cells_round_trip_through_generated_outbound_and_ccw_code")
    filter.includeTestsMatching("*.KotlinGuidCallSiteSourceTest.guid_input_and_return_use_ir_marshaling")
    filter.includeTestsMatching("*.KotlinHStringCallSiteSourceTest.hstring_input_and_return_use_ir_marshaling")
    filter.includeTestsMatching("*.KotlinSharedCallSiteInputTest.generated_shared_inputs_preserve_null_disposal_and_enum_bits")
    filter.includeTestsMatching("*.KotlinDelegateInboundSourceTest.closed_scalar_delegates_use_typed_inbound_entries")
    filter.includeTestsMatching("*.KotlinProjectionSemanticsTest.metadata_declarations_compile_on_both_runtime_targets")
    val outputDirectory = layout.buildDirectory.dir("generated/callsite-integration")
    outputs.dir(outputDirectory).withPropertyName("generatedCallSiteSources")
    systemProperty("winrt.callsite.integration.output", outputDirectory.get().asFile.absolutePath)
    systemProperty("winrt.callsite.benchmark", providers.gradleProperty("winrt.callsite.benchmark").getOrElse("false"))
}

val callSiteIntegrationSources by configurations.creating {
    isCanBeConsumed = true
    isCanBeResolved = false
}
artifacts.add(callSiteIntegrationSources.name, layout.buildDirectory.dir("generated/callsite-integration")) {
    builtBy(generateCallSiteIntegrationSources)
}
