package io.github.composefluent.winrt.compiler.xaml

import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.writeText

/** WinMD namespaces map to lowercase Kotlin packages. Authored names retain their spelling. */
internal fun writeXamlProguardRules(root: Path, projectedNames: Collection<String>, authoredNames: Collection<String>) {
    val keep = sortedSetOf<String>()
    for (name in projectedNames) {
        val binary = xamlTypeClassId(name).asSingleFqName().asString()
        keep += binary
        keep += "$binary\$Metadata"
    }
    for (binary in authoredNames) {
        keep += binary
        keep += "$binary\$Metadata"
        keep += "$binary\$Companion"
        keep += binary.substringBeforeLast('.', "").let { if (it.isEmpty()) "" else "$it." } +
            "KotlinWinUIXaml" + binary.substringAfterLast('.') + "Kt"
    }
    val pkg = "io.github.composefluent.winrt.generated.xaml"
    keep += "$pkg.KotlinXamlApplicationDefinitions*"
    keep += "$pkg.KotlinXamlLibraryDefinitions*"
    keep += "$pkg.KotlinXamlProjectedTypes_*"
    Files.createDirectories(root)
    root.resolve("winrt-xaml-keep.pro").writeText(keep.joinToString("\n", postfix = "\n") {
        "-keep class $it { *; }"
    })
}
