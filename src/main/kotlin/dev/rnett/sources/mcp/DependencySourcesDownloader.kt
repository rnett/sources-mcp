package dev.rnett.sources.mcp

import dev.rnett.sources.mcp.normalization.Ecosystem
import dev.rnett.sources.mcp.normalization.PipelineNormalizationService
import dev.rnett.sources.mcp.normalization.ProvenanceKind
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.ossreviewtoolkit.downloader.DownloadException
import org.ossreviewtoolkit.downloader.Downloader
import org.ossreviewtoolkit.model.Hash
import org.ossreviewtoolkit.model.Identifier
import org.ossreviewtoolkit.model.Package
import org.ossreviewtoolkit.model.Provenance
import org.ossreviewtoolkit.model.config.DownloaderConfiguration
import org.ossreviewtoolkit.model.utils.toPurl
import org.slf4j.LoggerFactory
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.UUID
import kotlin.io.path.createTempDirectory
import kotlin.io.path.exists
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * Service to download, normalize, and extract dependency sources into content-addressable storage.
 */
@OptIn(kotlin.io.path.ExperimentalPathApi::class)
class DependencySourcesDownloader(
    private val env: SourcesMcpEnvironment = SourcesMcpEnvironment.fromEnv(),
    private val normalizationPipeline: PipelineNormalizationService,
    private val downloader: Downloader = Downloader(DownloaderConfiguration()),
    private val lockTimeout: Duration = 60.seconds,
    private val lockPollDelay: Duration = 500.milliseconds,
) {
    private val logger = LoggerFactory.getLogger(DependencySourcesDownloader::class.java)

    companion object {
        const val PIPELINE_VERSION = "v1"
        private const val UUID_PATTERN =
            "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}"
        private val legacyTempPattern = Regex("^_tmp_${UUID_PATTERN}_.+$")
        private val unifiedTempPattern = Regex("^.+_tmp_${UUID_PATTERN}[0-9A-Za-z]*$")
        private val unsafeKeyCharacters = Regex("[^a-zA-Z0-9]")

        fun isTempDirName(name: String): Boolean =
            legacyTempPattern.matches(name) || unifiedTempPattern.matches(name)

        private fun sanitizeKeyComponent(value: String): String = value.replace(unsafeKeyCharacters, "_")
    }

    fun getNormalizedCasKey(rawCasKey: String): String = "norm-$PIPELINE_VERSION-$rawCasKey"

    /**
     * Downloads, extracts, and normalizes sources for the given [pkg] into the CAS.
     */
    suspend fun downloadSources(pkg: Package, forceRedownload: Boolean = false): Path = withContext(Dispatchers.IO) {
        val casKey = getCasKey(pkg)
        val normalizedTarget = env.casDir.resolve(getNormalizedCasKey(casKey))
        val normalizedLockFile = env.locksDir.resolve("${getNormalizedCasKey(casKey)}.lock")

        FileLockManager.withLockSuspend(normalizedLockFile, timeout = lockTimeout, pollDelay = lockPollDelay) {
            if (!forceRedownload && normalizedTarget.exists()) {
                return@withLockSuspend normalizedTarget
            }
            if (forceRedownload && normalizedTarget.exists()) {
                FileUtils.deleteRecursively(normalizedTarget)
            }

            val rawTarget = env.casDir.resolve(casKey)
            val rawEntryPath = ensureRawEntry(pkg, rawTarget, casKey, forceRedownload)
            val vcs = pkg.vcsProcessed
            val provenance = if (vcs.url.isNotBlank() && vcs.revision.isNotBlank()) {
                ProvenanceKind.VCS
            } else {
                ProvenanceKind.ARTIFACT
            }
            normalizeAndCommit(
                rawEntryPath = rawEntryPath,
                packageId = pkg.id,
                provenance = provenance,
                casKey = casKey,
                vcsSubdirectory = vcs.path.takeIf { it.isNotBlank() },
            )
        }
    }

    private suspend fun ensureRawEntry(
        pkg: Package,
        rawTarget: Path,
        casKey: String,
        forceRedownload: Boolean,
    ): Path {
        val lockFile = env.locksDir.resolve("$casKey.lock")
        return FileLockManager.withLockSuspend(lockFile, timeout = lockTimeout, pollDelay = lockPollDelay) {
            if (rawTarget.exists()) {
                if (forceRedownload) {
                    FileUtils.deleteRecursively(rawTarget)
                } else {
                    return@withLockSuspend rawTarget
                }
            }
            downloadAndCommitRaw(pkg, rawTarget, casKey)
        }
    }

    private fun downloadAndCommitRaw(pkg: Package, targetDir: Path, casKey: String): Path {
        val tempDir = createTempDirectory(env.casDir, "${casKey}_tmp_${UUID.randomUUID()}")
        try {
            performDownload(pkg, tempDir)
            FileUtils.atomicMoveIfAbsent(tempDir, targetDir)
            return targetDir
        } catch (exception: CancellationException) {
            if (tempDir.exists()) FileUtils.deleteRecursively(tempDir)
            throw exception
        } catch (exception: Exception) {
            logger.error("Failed to download sources for ${pkg.id.toCoordinates()}", exception)
            if (tempDir.exists()) FileUtils.deleteRecursively(tempDir)
            throw exception
        }
    }

    private suspend fun normalizeAndCommit(
        rawEntryPath: Path,
        packageId: Identifier,
        provenance: ProvenanceKind,
        casKey: String,
        vcsSubdirectory: String?,
    ): Path {
        val normalizedTarget = env.casDir.resolve(getNormalizedCasKey(casKey))

        val tempDir = createTempDirectory(env.casDir, "${getNormalizedCasKey(casKey)}_tmp_${UUID.randomUUID()}")
        try {
            copyDirectoryContents(rawEntryPath, tempDir)
            normalizationPipeline.normalize(
                workDir = tempDir,
                packageId = packageId,
                provenance = provenance,
                ecosystem = ecosystemFor(packageId),
                vcsSubdirectory = vcsSubdirectory,
            )
            FileUtils.atomicMoveIfAbsent(tempDir, normalizedTarget)
            return normalizedTarget
        } catch (exception: CancellationException) {
            if (tempDir.exists()) FileUtils.deleteRecursively(tempDir)
            throw exception
        } catch (exception: Exception) {
            if (tempDir.exists()) FileUtils.deleteRecursively(tempDir)
            throw exception
        }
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
                    Files.copy(
                        sourcePath,
                        destinationPath,
                        LinkOption.NOFOLLOW_LINKS,
                        StandardCopyOption.COPY_ATTRIBUTES,
                    )
                }
            }
        }
    }

    private fun ecosystemFor(packageId: Identifier): Ecosystem = when (packageId.type.lowercase()) {
        "maven", "gradle", "java" -> Ecosystem.JVM
        "npm" -> Ecosystem.NPM
        "pypi", "python" -> Ecosystem.PYTHON
        "cargo" -> Ecosystem.CARGO
        "go" -> Ecosystem.GO
        else -> Ecosystem.UNKNOWN
    }

    private fun performDownload(pkg: Package, tempDir: Path): Provenance {
        logger.info("Downloading sources for ${pkg.id.toCoordinates()}")
        return try {
            downloader.download(pkg, tempDir.toFile())
        } catch (exception: DownloadException) {
            if (classifyDownloadException(exception) == DependencyFailureReason.NO_SOURCE_AVAILABLE) {
                throw NoSourceAvailableException(exception)
            }
            throw DownloadFailedException(exception)
        }
    }

    internal fun getCasKey(pkg: Package): String {
        val hash = when {
            pkg.sourceArtifact.hash != Hash.NONE -> pkg.sourceArtifact.hash
            pkg.binaryArtifact.hash != Hash.NONE -> pkg.binaryArtifact.hash
            else -> null
        }

        if (hash != null) {
            val algorithm = sanitizeKeyComponent(hash.algorithm.toString())
            val value = sanitizeKeyComponent(hash.value)
            return "$algorithm-$value"
        }

        if (pkg.vcsProcessed.revision.isNotBlank()) {
            val vcs = pkg.vcsProcessed
            val sanitizedType = sanitizeKeyComponent(vcs.type.toString())
            val sanitizedUrl = sanitizeKeyComponent(vcs.url)
            val sanitizedRevision = sanitizeKeyComponent(vcs.revision)
            val sanitizedPath = sanitizeKeyComponent(vcs.path)
            return "vcs-$sanitizedType-$sanitizedUrl-$sanitizedRevision-$sanitizedPath"
        }

        return "purl-" + sanitizeKeyComponent(pkg.id.toPurl())
    }
}

internal class NoSourceAvailableException(cause: DownloadException) :
    Exception(cause.message, cause)

internal class DownloadFailedException(cause: DownloadException) :
    Exception(cause.message, cause)

internal fun classifyDownloadException(exception: DownloadException): DependencyFailureReason {
    val suppressedMessages = buildList {
        fun collect(current: Throwable) {
            current.suppressed.forEach { suppressed ->
                suppressed.message?.let(::add)
                collect(suppressed)
            }
        }
        collect(exception)
    }
    val noSourceMarkers = listOf(
        "No VCS URL provided for",
        "No source artifact URL provided",
        "does not provide a VCS URL",
        "No VCS URL is configured",
    )
    return if (suppressedMessages.isNotEmpty() && suppressedMessages.all { message ->
            noSourceMarkers.any(message::contains)
        }
    ) {
        DependencyFailureReason.NO_SOURCE_AVAILABLE
    } else {
        DependencyFailureReason.DOWNLOAD_FAILED
    }
}
