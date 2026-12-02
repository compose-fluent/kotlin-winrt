package io.github.composefluent.windows.toolkit.gradle

import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.isRegularFile
import kotlin.io.path.name
import kotlin.streams.asSequence

internal object ProjectPriGenerator {
    fun generateApplicationPri(
        makePri: MakePriRunner,
        outputRoot: Path,
        projectPriRoot: Path,
        configRoot: Path,
        indexName: String,
        defaultQualifiers: List<Pair<String, String>>,
        items: Set<ApplicationPackageItem>,
    ): Boolean {
        GradleFileOperations.cleanDirectory(configRoot)
        Files.createDirectories(configRoot)
        ProjectPriConfigurationInputs.fromApplicationPackageItems(items).write(configRoot, projectPriRoot)
        val config = configRoot.resolve("priconfig.xml")
        val output = projectPriRoot.resolve("resources.pri")
        ProjectPriConfigXmlWriter.write(config, configRoot, projectPriRoot, defaultQualifiers)
        if (!makePri.run(
            listOf("new", "/pr", projectPriRoot.toString(), "/cf", config.toString(), "/of", output.toString(), "/in", indexName, "/o"),
            outputRoot,
            "generate application PRI",
        )) return false
        copyGeneratedPriOutputs(projectPriRoot, outputRoot)
        return true
    }

    /** Dumps the generated PRI into structured XML so package verification can validate mappings. */
    fun dumpApplicationPri(
        makePri: MakePriRunner,
        pri: Path,
        dump: Path,
        workingDirectory: Path,
    ): Boolean {
        Files.deleteIfExists(dump)
        Files.createDirectories(dump.parent)
        if (!makePri.run(
            listOf(
                "dump",
                "/if",
                pri.toString(),
                "/of",
                dump.toString(),
                "/dt",
                "detailed",
                "/o",
            ),
            workingDirectory,
            "dump application PRI",
        )) return false
        return Files.isRegularFile(dump)
    }

    private fun copyGeneratedPriOutputs(projectPriRoot: Path, outputRoot: Path) {
        Files.walk(projectPriRoot).use { stream ->
            stream.asSequence()
                .filter { it.isRegularFile() }
                .filter {
                    it.name.equals("resources.pri", ignoreCase = true) ||
                        it.name.startsWith("resources.language-", ignoreCase = true)
                }
                .forEach { source -> GradleFileOperations.copyFile(source, outputRoot.resolve(source.name)) }
        }
    }

}
