package dev.rnett.sources.mcp.normalization

import org.slf4j.LoggerFactory
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively

@OptIn(ExperimentalPathApi::class)
class MonorepoIsolationStep : NormalizationStep {
    override val name: String = "Monorepo Isolation"

    private val logger = LoggerFactory.getLogger(MonorepoIsolationStep::class.java)

    override suspend fun appliesTo(context: NormalizationContext): Boolean =
        context.provenance == ProvenanceKind.VCS && !context.vcsSubdirectory.isNullOrBlank()

    override suspend fun apply(context: NormalizationContext): NormalizationContext {
        if (!appliesTo(context)) return context

        val workDir = context.workDir.toAbsolutePath().normalize()
        val subdirectory = requireNotNull(context.vcsSubdirectory).trim()
        val isolatedRoot = workDir.resolve(subdirectory).normalize()
        require(isolatedRoot != workDir && isolatedRoot.startsWith(workDir)) {
            "VCS subdirectory must be a relative path within the normalization work directory"
        }

        if (!Files.isDirectory(isolatedRoot, LinkOption.NOFOLLOW_LINKS)) {
            logger.warn(
                "Skipping monorepo isolation because VCS subdirectory '{}' does not exist for {}",
                subdirectory,
                context.packageId.toCoordinates(),
            )
            return context
        }

        val parent = requireNotNull(workDir.parent) {
            "Normalization work directory must have a parent for ${context.packageId.toCoordinates()}"
        }
        val stagingRoot = Files.createTempDirectory(parent, ".monorepo-isolation-")
        var isolated = false
        try {
            copyDirectoryContents(isolatedRoot, stagingRoot)
            workDir.deleteRecursively()
            Files.createDirectories(workDir)
            moveDirectoryContents(stagingRoot, workDir)
            isolated = true
        } finally {
            if (!isolated && !Files.exists(workDir, LinkOption.NOFOLLOW_LINKS)) {
                Files.createDirectories(workDir)
                moveDirectoryContents(stagingRoot, workDir)
            }
            if (Files.exists(stagingRoot, LinkOption.NOFOLLOW_LINKS)) {
                stagingRoot.deleteRecursively()
            }
        }
        return context
    }

    private fun copyDirectoryContents(source: Path, destination: Path) {
        Files.walk(source).use { paths ->
            paths.forEach { sourcePath ->
                val relativePath = source.relativize(sourcePath)
                if (relativePath.toString().isEmpty()) return@forEach

                val destinationPath = destination.resolve(relativePath)
                if (Files.isDirectory(sourcePath, LinkOption.NOFOLLOW_LINKS)) {
                    Files.createDirectories(destinationPath)
                } else {
                    Files.createDirectories(requireNotNull(destinationPath.parent))
                    Files.copy(sourcePath, destinationPath, LinkOption.NOFOLLOW_LINKS)
                }
            }
        }
    }

    private fun moveDirectoryContents(source: Path, destination: Path) {
        Files.list(source).use { children ->
            children.forEach { child ->
                Files.move(child, destination.resolve(child.fileName))
            }
        }
    }
}
