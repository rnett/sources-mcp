package dev.rnett.sources.mcp

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import org.slf4j.LoggerFactory
import java.io.IOException
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.Path
import java.time.Clock
import java.time.Duration
import java.util.TreeSet
import kotlin.io.path.deleteRecursively
import kotlin.io.path.exists
import kotlin.io.path.getLastModifiedTime
import kotlin.io.path.isDirectory
import kotlin.io.path.name
import kotlin.io.path.readText

enum class CasGcStatus {
    RAN,
    SKIPPED_BARRIER,
    ABORTED_MANIFEST,
    DISABLED,
}

data class CasGcResult(
    val scannedViews: Int,
    val referencedKeys: Int,
    val candidates: Int,
    val deletedEntries: Int,
    val deletedTempDirs: Int,
    val failedDeletions: Int,
    val skippedEntries: Int,
    val status: CasGcStatus,
    val reason: String? = null,
)

@OptIn(kotlin.io.path.ExperimentalPathApi::class)
open class CasGarbageCollector(
    private val env: SourcesMcpEnvironment,
    private val enabled: Boolean = parseEnabledFlag(System.getenv(SOURCES_CAS_GC_ENABLED)),
    private val minEntryAge: Duration = parseMinAgeHours(System.getenv(SOURCES_CAS_GC_MIN_AGE_HOURS)),
    private val maxDeletionsPerCycle: Int = 200,
    private val maxManifestSizeBytes: Long = DEFAULT_MAX_MANIFEST_SIZE_BYTES,
    private val clock: Clock = Clock.systemUTC(),
) {
    private val logger = LoggerFactory.getLogger(CasGarbageCollector::class.java)
    private val json = Json { ignoreUnknownKeys = true }

    init {
        require(!minEntryAge.isNegative) { "minEntryAge must not be negative" }
        require(maxDeletionsPerCycle >= 0) { "maxDeletionsPerCycle must not be negative" }
        require(maxManifestSizeBytes >= 0) { "maxManifestSizeBytes must not be negative" }
    }

    open suspend fun collectGarbage(): CasGcResult = withContext(Dispatchers.IO) {
        if (!enabled) return@withContext result(CasGcStatus.DISABLED, reason = "collection disabled")
        if (!env.casDir.exists() || !env.viewsDir.exists()) {
            logger.debug("CAS or views directory is missing, nothing to collect")
            return@withContext result(CasGcStatus.RAN, reason = "storage directory missing")
        }

        val barrier = try {
            FileLockManager.tryAcquireOrNull(env.casGcBarrierLockFile)
        } catch (exception: LockAcquisitionException) {
            logger.warn("CAS garbage collection could not acquire the barrier", exception)
            return@withContext result(CasGcStatus.SKIPPED_BARRIER, reason = "barrier acquisition failed")
        }
        if (barrier == null) {
            logger.info("CAS garbage collection skipped because the barrier is busy")
            return@withContext result(CasGcStatus.SKIPPED_BARRIER, reason = "barrier busy")
        }

        try {
            collectUnderBarrier()
        } finally {
            barrier.release()
        }
    }

    private suspend fun collectUnderBarrier(): CasGcResult {
        val references = TreeSet(String.CASE_INSENSITIVE_ORDER)
        var scannedViews = 0
        val viewDirs = Files.list(env.viewsDir).use { stream ->
            stream.filter { it.isDirectory() }.toList()
        }

        for (viewDir in viewDirs) {
            scannedViews++
            val manifestFile = viewDir.resolve("manifest.json")
            if (!manifestFile.exists()) continue
            if (Files.size(manifestFile) > maxManifestSizeBytes) {
                logger.warn("Aborting CAS garbage collection because a view manifest is oversized: ${viewDir.name}")
                return result(
                    status = CasGcStatus.ABORTED_MANIFEST,
                    scannedViews = scannedViews,
                    referencedKeys = references.size,
                    reason = "oversized manifest",
                )
            }

            val manifest = try {
                json.decodeFromString(ViewManifest.serializer(), manifestFile.readText())
            } catch (exception: Exception) {
                if (exception is CancellationException) throw exception
                logger.warn("Aborting CAS garbage collection because a view manifest is unreadable: ${viewDir.name}", exception)
                return result(
                    status = CasGcStatus.ABORTED_MANIFEST,
                    scannedViews = scannedViews,
                    referencedKeys = references.size,
                    reason = "unreadable manifest",
                )
            }

            for (dependency in manifest.dependencies) {
                val childName = referencedChildName(env.casDir, dependency.casKey)
                if (childName == null) {
                    logger.warn("Aborting CAS garbage collection because a view manifest contains an unclassifiable CAS key: ${viewDir.name}")
                    return result(
                        status = CasGcStatus.ABORTED_MANIFEST,
                        scannedViews = scannedViews,
                        referencedKeys = references.size,
                        reason = "unclassifiable manifest key",
                    )
                }
                references += childName
            }
        }

        val cutoff = clock.instant().minus(minEntryAge)
        val candidates = Files.list(env.casDir).use { stream ->
            stream.filter { entry ->
                entry.name !in references && !entry.getLastModifiedTime().toInstant().isAfter(cutoff)
            }.sorted(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name }).toList()
        }

        var deletedEntries = 0
        var deletedTempDirs = 0
        var failedDeletions = 0
        var skippedEntries = 0

        for (candidate in candidates) {
            if (deletedEntries + deletedTempDirs >= maxDeletionsPerCycle) {
                skippedEntries++
                continue
            }

            try {
                if (DependencySourcesDownloader.isTempDirName(candidate.name)) {
                    if (candidate.exists()) {
                        candidate.deleteRecursively()
                        deletedTempDirs++
                        logger.debug("Deleted orphaned CAS temp directory: ${candidate.name}")
                    } else {
                        skippedEntries++
                    }
                } else {
                    val deleted = FileLockManager.withLockSuspendOrNull(
                        env.locksDir.resolve("${candidate.name}.lock")
                    ) {
                        if (!candidate.exists()) {
                            false
                        } else {
                            candidate.deleteRecursively()
                            true
                        }
                    }
                    when (deleted) {
                        true -> {
                            deletedEntries++
                            logger.debug("Deleted unreferenced CAS entry: ${candidate.name}")
                        }
                        false, null -> skippedEntries++
                    }
                }
            } catch (exception: IOException) {
                logger.warn("Failed to delete CAS entry ${candidate.name}; will retry next cycle", exception)
                failedDeletions++
            } catch (exception: CancellationException) {
                throw exception
            }
        }

        return result(
            status = CasGcStatus.RAN,
            scannedViews = scannedViews,
            referencedKeys = references.size,
            candidates = candidates.size,
            deletedEntries = deletedEntries,
            deletedTempDirs = deletedTempDirs,
            failedDeletions = failedDeletions,
            skippedEntries = skippedEntries,
        )
    }

    private fun result(
        status: CasGcStatus,
        scannedViews: Int = 0,
        referencedKeys: Int = 0,
        candidates: Int = 0,
        deletedEntries: Int = 0,
        deletedTempDirs: Int = 0,
        failedDeletions: Int = 0,
        skippedEntries: Int = 0,
        reason: String? = null,
    ): CasGcResult = CasGcResult(
        scannedViews = scannedViews,
        referencedKeys = referencedKeys,
        candidates = candidates,
        deletedEntries = deletedEntries,
        deletedTempDirs = deletedTempDirs,
        failedDeletions = failedDeletions,
        skippedEntries = skippedEntries,
        status = status,
        reason = reason,
    ).also {
        logger.info(
            "CAS garbage collection: views={} referenced={} candidates={} deleted={} tempDeleted={} failed={} skipped={} reason={}",
            it.scannedViews,
            it.referencedKeys,
            it.candidates,
            it.deletedEntries,
            it.deletedTempDirs,
            it.failedDeletions,
            it.skippedEntries,
            it.reason ?: it.status.name,
        )
    }

    companion object {
        const val SOURCES_CAS_GC_ENABLED: String = "SOURCES_CAS_GC_ENABLED"
        const val SOURCES_CAS_GC_MIN_AGE_HOURS: String = "SOURCES_CAS_GC_MIN_AGE_HOURS"
        const val DEFAULT_MAX_MANIFEST_SIZE_BYTES: Long = 10L * 1024 * 1024
        private const val DEFAULT_MIN_AGE_HOURS = 24L
        private const val MAX_MIN_AGE_HOURS = 8760L
        private val logger = LoggerFactory.getLogger(CasGarbageCollector::class.java)

        internal fun parseEnabledFlag(raw: String?): Boolean = when (raw?.trim()?.lowercase()) {
            "true" -> true
            "false" -> false
            else -> {
                logger.warn("Invalid or missing $SOURCES_CAS_GC_ENABLED value '$raw'; using true")
                true
            }
        }

        internal fun parseMinAgeHours(raw: String?): Duration {
            val hours = raw?.trim()?.toLongOrNull()
            if (hours == null || hours !in 1..MAX_MIN_AGE_HOURS) {
                logger.warn("Invalid or missing $SOURCES_CAS_GC_MIN_AGE_HOURS value '$raw'; using $DEFAULT_MIN_AGE_HOURS")
                return Duration.ofHours(DEFAULT_MIN_AGE_HOURS)
            }
            return Duration.ofHours(hours)
        }

        internal fun referencedChildName(casDir: Path, casKey: String): String? {
            // Raw-string validation runs before any `Path.of` or `resolve` construction: reject blank
            // keys, control characters, and UNC prefixes (`\\` and `//`) (Invariant #17).
            if (casKey.isBlank() || casKey.any { it.code < 32 } || isUncPathPrefix(casKey)) return null
            return try {
                val relativeKey = Path.of(casKey)
                if (relativeKey.isAbsolute) return null
                val normalizedCasDir = casDir.toAbsolutePath().normalize()
                val resolved = normalizedCasDir.resolve(relativeKey).normalize()
                if (!resolved.startsWith(normalizedCasDir)) return null
                val relative = normalizedCasDir.relativize(resolved)
                if (relative.nameCount == 0) null else relative.getName(0).toString().takeIf { it.isNotBlank() }
            } catch (_: InvalidPathException) {
                null
            }
        }
    }
}
