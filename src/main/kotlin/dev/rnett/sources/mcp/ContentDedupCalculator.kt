package dev.rnett.sources.mcp

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.slf4j.LoggerFactory
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.exists
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile

/**
 * Key for the deduplication result cache. Composed of the common and platform normalized CAS keys
 * plus the platform label. Changing any component naturally invalidates prior cache entries.
 */
data class DedupCacheKey(
    val commonCasKey: String,
    val platformCasKey: String,
    val platformLabel: String,
) {
    override fun toString(): String = "DedupCacheKey(common=$commonCasKey, platform=$platformCasKey, label=$platformLabel)"
}

/**
 * Computes content-based deduplication results between a common artifact and its platform counterpart.
 *
 * Walks the normalized CAS trees on [Dispatchers.IO], compares files byte-for-byte using SHA-256,
 * and returns a [DedupResult] describing which platform files should be excluded (identical content
 * exists elsewhere in the common artifact) or suffixed (same path but different content).
 *
 * Results are cached via [dedupCache] to avoid recomputing when CAS keys haven't changed.
 * Failures are isolated per-pair: if computation fails, the caller falls back to linking both
 * artifacts as-is without deduplication.
 */
open class ContentDedupCalculator(
    private val dedupCache: BoundedLruCache<DedupCacheKey, DedupResult>,
) {
    private val logger = LoggerFactory.getLogger(ContentDedupCalculator::class.java)
    private val cacheComputationMutex = Mutex()

    internal var hashFn: suspend (Path) -> String = { file ->
        withContext(Dispatchers.IO) { sha256Hex(file) }
    }

    /**
     * Computes the deduplication result for a single common/platform pair.
     *
     * @param common The common package (base artifact).
     * @param platform The platform-specific package.
     * @param platformLabel The KMP platform label (e.g., `"jvm"`, `"wasm-js"`).
     * @param commonCasDir Absolute path to the common artifact's normalized CAS directory.
     * @param platformCasDir Absolute path to the platform artifact's normalized CAS directory.
     * @return A [DedupResult] describing exclusions and suffix renames.
     */
    open suspend fun calculate(
        common: ViewDependency,
        platform: ViewDependency,
        platformLabel: String,
        commonCasDir: Path,
        platformCasDir: Path,
    ): DedupResult {
        val cacheKey = DedupCacheKey(common.casKey, platform.casKey, platformLabel)
        return try {
            computeCachedResult(cacheKey, common, platform, platformLabel, commonCasDir, platformCasDir)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.warn("Dedup calculation failed for pair ${common.id} / ${platform.id}")
            DedupResult.EMPTY
        }
    }

    /**
     * Coordinates the suspend tree walk with cache access. The mutex establishes a happens-before
     * edge between a completed computation and every later lookup, so a missing pair is computed once.
     */
    private suspend fun computeCachedResult(
        cacheKey: DedupCacheKey,
        common: ViewDependency,
        platform: ViewDependency,
        platformLabel: String,
        commonCasDir: Path,
        platformCasDir: Path,
    ): DedupResult = cacheComputationMutex.withLock {
        dedupCache[cacheKey]?.let { return@withLock it }

        doCalculate(common, platform, platformLabel, commonCasDir, platformCasDir).also { result ->
            dedupCache.put(cacheKey, result)
        }
    }

    /**
     * Core algorithm:
     * 1. Walk the common CAS tree and index content hashes and basenames.
     * 2. Walk the platform CAS tree. For each file:
     *    - If its hash appears anywhere in the common tree -> exclusion
     *    - Else if its basename appears in the common tree -> suffix rename
     *    - Otherwise -> keep as-is (unique platform file)
     */
    private suspend fun doCalculate(
        common: ViewDependency,
        platform: ViewDependency,
        platformLabel: String,
        commonCasDir: Path,
        platformCasDir: Path,
    ): DedupResult {
        // Phase 1: Walk common tree - build content-hash and basename indices
        val (commonHashes, commonBasenames) = walkCasTree(commonCasDir)

        // Phase 2: Walk platform tree - compare against common indices
        val (exclusions, suffixRenames) = processPlatformFiles(
            platformCasDir,
            commonHashes,
            commonBasenames,
            platform.casKey,
            platformLabel,
        )

        return DedupResult(exclusions.toSet(), suffixRenames.toSet())
    }

    /**
     * Walks a normalized CAS directory tree concurrently and returns:
     * - Set of all content hashes found across all files
     * - Set of all file basenames (for cross-artifact collision detection)
     */
    private suspend fun walkCasTree(casDir: Path): Pair<Set<String>, Set<String>> {
        if (!casDir.exists() || !casDir.isDirectory()) {
            return emptySet<String>() to emptySet<String>()
        }

        val filePaths = Files.walk(casDir).use { stream ->
            stream.filter { it.isRegularFile() }.toList()
        }

        if (filePaths.isEmpty()) {
            return emptySet<String>() to emptySet<String>()
        }

        val hashesAndBases = coroutineScope {
            filePaths.chunked(DEFAULT_PARALLELISM).flatMap { chunk ->
                chunk.map { file ->
                    async {
                        val relativePath = normalizeRelativePath(casDir.relativize(file).toString())
                        val contentHash = hashFn(file)
                        val basename = relativePath.substringAfterLast('/')
                        contentHash to basename
                    }
                }.awaitAll()
            }
        }

        val hashes = hashesAndBases.map { it.first }.toSet()
        val basenames = hashesAndBases.map { it.second }.toSet()
        return hashes to basenames
    }

    /**
     * Processes each file in the platform CAS tree, comparing against common file indices.
     *
     * @return Pair of (exclusion entries, suffix-rename entries)
     */
    private suspend fun processPlatformFiles(
        platformCasDir: Path,
        commonHashes: Set<String>,
        commonBasenames: Set<String>,
        platformCasKey: String,
        platformLabel: String,
    ): Pair<List<ExclusionEntry>, List<SuffixRenameEntry>> {
        if (!platformCasDir.exists() || !platformCasDir.isDirectory()) {
            return emptyList<ExclusionEntry>() to emptyList<SuffixRenameEntry>()
        }

        val filePaths = Files.walk(platformCasDir).use { stream ->
            stream.filter { it.isRegularFile() }.toList()
        }

        if (filePaths.isEmpty()) {
            return emptyList<ExclusionEntry>() to emptyList<SuffixRenameEntry>()
        }

        val results = mutableListOf<ResultEntry>()
        results.addAll(coroutineScope {
            filePaths.chunked(DEFAULT_PARALLELISM).flatMap { chunk ->
                chunk.map { file ->
                    async {
                        val relativePath = normalizeRelativePath(platformCasDir.relativize(file).toString())
                        val contentHash = hashFn(file)
                        val basename = relativePath.substringAfterLast('/')

                        when {
                            contentHash in commonHashes -> {
                                ResultEntry.Exclusion(ExclusionEntry(platformCasKey, relativePath))
                            }
                            basename in commonBasenames -> {
                                val suffixedName = generateSuffixedName(relativePath, platformLabel)
                                ResultEntry.SuffixRename(
                                    SuffixRenameEntry(platformCasKey, relativePath, suffixedName, platformLabel),
                                )
                            }
                            else -> {
                                ResultEntry.Keep(null)
                            }
                        }
                    }
                }.awaitAll()
            }
        })

        val exclusions = results.filterIsInstance<ResultEntry.Exclusion>().map { it.entry }
        val suffixRenames = results.filterIsInstance<ResultEntry.SuffixRename>().map { it.entry }
        return exclusions to suffixRenames
    }

    private sealed interface ResultEntry {
        data class Exclusion(val entry: ExclusionEntry) : ResultEntry
        data class SuffixRename(val entry: SuffixRenameEntry) : ResultEntry
        data class Keep(val dummy: Nothing?) : ResultEntry
    }

    companion object {
        private const val DEFAULT_PARALLELISM = 8
    }
}

/**
 * Normalizes a relative path string to always use forward slashes, ensuring consistent
 * comparison across platforms (Windows backslashes vs Unix forward slashes).
 */
private fun normalizeRelativePath(path: String): String = path.replace('\\', '/')

/**
 * Generates a platform-suffixed name for a file that collides by path with a common file.
 *
 * Rules:
 * - Kotlin file (`Actuals.kt`) → `Actuals.jvm.kt`
 * - Multi-dot file (`Actuals.test.kt`) → `Actuals.test.js.kt`
 * - No extension (`README`) → `README.ios-arm64`
 * - Hyphenated label preserved (`wasm-js`) → `Actuals.wasm-js.kt`
 *
 * @param originalPath The original relative path within the artifact.
 * @param platformLabel The KMP platform label (e.g., `"jvm"`, `"wasm-js"`, `"ios-arm64"`).
 * @return The suffixed name preserving the final extension (or appending the label if no extension).
 */
fun generateSuffixedName(originalPath: String, platformLabel: String): String {
    val pathSeparatorIndex = originalPath.lastIndexOf('/')
    val dirPart = if (pathSeparatorIndex >= 0) originalPath.substring(0, pathSeparatorIndex + 1) else ""
    val fileName = Path.of(originalPath).fileName.toString()
    val dotIndex = fileName.lastIndexOf('.')
    val newFileName = if (dotIndex <= 0) {
        "$fileName.$platformLabel"
    } else {
        "${fileName.substring(0, dotIndex)}.$platformLabel${fileName.substring(dotIndex)}"
    }
    return "$dirPart$newFileName"
}
