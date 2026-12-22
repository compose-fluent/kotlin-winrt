import java.util.Properties

// The default compiler and lowering use their parent projects. Each other
// supported patch needs its own compiler API classpath and Maven coordinates.
val compiler = project(":winrt-compiler-plugin")
val lowering = project("${compiler.path}:callsite-lowering")
val versions = Properties().apply {
    compiler.projectDir.resolve("compiler-versions.properties").inputStream().use(::load)
}
val defaultVersion = versions.getProperty("default")
val supported = versions.getProperty("supported").split(',')
require(defaultVersion in supported) { "Default Kotlin compiler $defaultVersion must be supported" }

for (version in supported - defaultVersion) {
    val suffix = version.replace('.', '-')
    val compilerPath = "${compiler.path}:compiler-kotlin-$suffix"
    val loweringPath = "${lowering.path}:lowering-kotlin-$suffix"
    include(compilerPath, loweringPath)
    project(compilerPath).projectDir = compiler.projectDir.resolve("kotlin-$version")
    project(loweringPath).projectDir = lowering.projectDir.resolve("kotlin-$version")
}
