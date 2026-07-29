package dev.rnett.sources.mcp.normalization

import org.slf4j.LoggerFactory
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile

class EcosystemDetectionStep : NormalizationStep {
    override val name: String = "Ecosystem Detection"

    private val logger = LoggerFactory.getLogger(EcosystemDetectionStep::class.java)

    override suspend fun appliesTo(context: NormalizationContext): Boolean = true

    override suspend fun apply(context: NormalizationContext): NormalizationContext {
        val detected = detectAtRoot(context.workDir)
            .ifEmpty { detectOneLevelDeep(context.workDir) }
            .minByOrNull(priority::indexOf)
            ?: Ecosystem.UNKNOWN

        logger.info(
            "Detected ecosystem {} for {}",
            detected,
            context.packageId.toCoordinates(),
        )
        return context.copy(ecosystem = detected)
    }

    private fun detectAtRoot(directory: Path): Set<Ecosystem> = Files.list(directory).use { it.toList() }
        .asSequence()
        .filter { it.isRegularFile() }
        .mapNotNull { manifests[it.fileName.toString()] }
        .toSet()

    private fun detectOneLevelDeep(workDir: Path): Set<Ecosystem> = Files.list(workDir).use { it.toList() }
        .asSequence()
        .filter { it.isDirectory() }
        .flatMap { directory -> Files.list(directory).use { it.toList() }.asSequence() }
        .filter { it.isRegularFile() }
        .mapNotNull { manifests[it.fileName.toString()] }
        .toSet()

    private companion object {
        val priority = listOf(
            Ecosystem.JVM,
            Ecosystem.NPM,
            Ecosystem.PYTHON,
            Ecosystem.CARGO,
            Ecosystem.GO,
        )

        val manifests = buildMap {
            listOf(
                "pom.xml",
                "build.gradle",
                "build.gradle.kts",
                "settings.gradle",
                "settings.gradle.kts",
                "build.groovy",
                "mvnw",
                "gradlew",
            ).forEach { put(it, Ecosystem.JVM) }
            put("package.json", Ecosystem.NPM)
            listOf("setup.py", "setup.cfg", "pyproject.toml", "requirements.txt")
                .forEach { put(it, Ecosystem.PYTHON) }
            put("Cargo.toml", Ecosystem.CARGO)
            put("go.mod", Ecosystem.GO)
        }
    }
}
