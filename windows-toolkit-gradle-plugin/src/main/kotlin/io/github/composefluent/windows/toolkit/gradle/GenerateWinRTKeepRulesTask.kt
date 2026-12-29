package io.github.composefluent.windows.toolkit.gradle

import org.gradle.api.DefaultTask
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property
import org.gradle.api.provider.SetProperty
import org.gradle.api.tasks.*

@CacheableTask
abstract class GenerateWinRTKeepRulesTask : DefaultTask() {
    @get:Input abstract val keepTypes: SetProperty<String>
    @get:Input abstract val keepNamespaces: SetProperty<String>
    @get:Input abstract val preserveAllXamlControls: Property<Boolean>
    @get:Input abstract val xamlPackage: Property<String>
    @get:OutputFile abstract val rules: RegularFileProperty

    @TaskAction
    fun generate() {
        val names = sortedSetOf<String>()
        val identifier = Regex("""[\p{L}_$][\p{L}\p{N}_$]*""")
        fun checked(value: String): String {
            require(value.split('.').all(identifier::matches)) { "Expected a JVM binary name, got '$value'" }
            return value
        }
        for (type in keepTypes.get()) {
            names += checked(type)
            names += "$type\$Metadata"
            names += "$type\$Companion"
        }
        for (namespace in keepNamespaces.get()) names += "${checked(namespace)}.**"
        if (preserveAllXamlControls.get()) names += "${xamlPackage.get()}.controls.**"
        rules.get().asFile.writeText(names.joinToString("\n", postfix = "\n") { "-keep class $it { *; }" })
    }
}
