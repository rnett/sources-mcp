package dev.rnett.sources.mcp.normalization

import dev.rnett.sources.mcp.FileUtils
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.ossreviewtoolkit.model.Identifier
import org.slf4j.LoggerFactory
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import kotlin.io.path.createTempDirectory
import kotlin.io.path.isDirectory

@OptIn(kotlin.io.path.ExperimentalPathApi::class)
class PipelineNormalizationService(
    private val steps: List<NormalizationStep>,
) {
    constructor(vararg steps: NormalizationStep) : this(steps.toList())

    private val logger = LoggerFactory.getLogger(PipelineNormalizationService::class.java)

    suspend fun normalize(
        workDir: Path,
        packageId: Identifier,
        provenance: ProvenanceKind,
        ecosystem: Ecosystem,
        vcsSubdirectory: String? = null,
    ): Path = withContext(Dispatchers.IO) {
        require(workDir.isDirectory()) {
            "Normalization work directory must be an existing directory for ${packageId.toCoordinates()}"
        }

        val backupParent = requireNotNull(workDir.toAbsolutePath().parent) {
            "Normalization work directory must have a parent for ${packageId.toCoordinates()}"
        }
        val backupDir = createTempDirectory(backupParent, ".normalization-backup-")
        try {
            copyDirectory(workDir, backupDir)
        } catch (exception: Exception) {
            try {
                FileUtils.deleteRecursively(backupDir)
            } catch (cleanupException: Exception) {
                exception.addSuppressed(cleanupException)
            }
            throw IllegalStateException(
                "Unable to preserve the directory tree before normalizing ${packageId.toCoordinates()}",
                exception,
            )
        }

        var context = NormalizationContext(
            workDir = workDir,
            packageId = packageId,
            ecosystem = ecosystem,
            provenance = provenance,
            vcsSubdirectory = vcsSubdirectory,
        )

        try {
            for (step in steps) {
                context = runStep(step, context, backupDir)
            }
            workDir
        } finally {
            if (backupDir.isDirectory()) {
                try {
                    FileUtils.deleteRecursively(backupDir)
                } catch (exception: Exception) {
                    logger.warn(
                        "Unable to remove normalization backup for {}",
                        packageId.toCoordinates(),
                        exception,
                    )
                }
            }
        }
    }

    private suspend fun runStep(
        step: NormalizationStep,
        context: NormalizationContext,
        backupDir: Path,
    ): NormalizationContext {
        try {
            if (!step.appliesTo(context)) return context

            logger.info(
                "Running normalization step '{}' for {}",
                step.name,
                context.packageId.toCoordinates(),
            )
            return step.apply(context)
        } catch (exception: Exception) {
            try {
                restoreDirectory(backupDir, context.workDir)
            } catch (rollbackFailure: Exception) {
                exception.addSuppressed(rollbackFailure)
            }

            if (exception is CancellationException) throw exception

            throw IllegalStateException(
                "Normalization step '${step.name}' failed for ${context.packageId.toCoordinates()}",
                exception,
            )
        }
    }

    private fun copyDirectory(source: Path, destination: Path) {
        Files.walk(source).use { paths ->
            paths.forEach { sourcePath ->
                val targetPath = destination.resolve(source.relativize(sourcePath))
                if (Files.isDirectory(sourcePath, LinkOption.NOFOLLOW_LINKS)) {
                    Files.createDirectories(targetPath)
                } else {
                    Files.copy(
                        sourcePath,
                        targetPath,
                        LinkOption.NOFOLLOW_LINKS,
                        StandardCopyOption.COPY_ATTRIBUTES,
                        StandardCopyOption.REPLACE_EXISTING,
                    )
                }
            }
        }
    }

    private fun restoreDirectory(backupDir: Path, workDir: Path) {
        if (Files.isDirectory(workDir, LinkOption.NOFOLLOW_LINKS)) {
            FileUtils.deleteRecursively(workDir)
        } else {
            Files.deleteIfExists(workDir)
        }
        Files.move(backupDir, workDir)
    }
}
