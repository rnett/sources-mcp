package dev.rnett.sources.mcp

import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import org.slf4j.LoggerFactory
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.time.Instant
import kotlin.io.path.exists
import kotlin.io.path.isDirectory
import kotlin.io.path.readText

/**
 * Serves the lightweight, scope-aware staleness check (`check_dependencies`); hashes declaration files
 * and reads manifests only. Candidates come from the in-memory cache and the on-disk scan through one
 * shared path, collapsed by `sessionId` (on-disk authoritative) and reduced to a deterministic
 * `(timestamp, sessionId)` winner. Every on-disk manifest path passes the shared guard
 * [validateManifestPath] (Invariant #17) before any `Path.of`/`Files.list`/`resolve`.
 */
class ViewStalenessChecker(
    private val dependencyAnalyzer: DependencyAnalyzer,
    private val env: SourcesMcpEnvironment,
    private val scopeFilterService: ScopeFilterService,
    private val viewCacheManager: ViewCacheManager,
) {
    private val logger = LoggerFactory.getLogger(ViewStalenessChecker::class.java)
    private val json = Json { prettyPrint = true }

    companion object {
        private const val MAX_MANIFEST_SIZE = 10L * 1024 * 1024 // 10MB
        private const val MAX_DEPENDENCIES = 50_000
        private val isWindows: Boolean = System.getProperty("os.name").lowercase().contains("win")
    }

    suspend fun check(projectRoot: Path, scopes: Set<String> = emptySet()): StalenessCheck {
        val currentDepHash: String = try {
            dependencyAnalyzer.computeDepHash(projectRoot)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return StalenessCheck(
                viewExists = false,
                fresh = false,
                age = null,
                depHash = null,
                currentDepHash = "",
                dependencyCount = null,
            )
        }

        val normalizedRoot = runCatching { projectRoot.toAbsolutePath().normalize().toRealPath() }
            .getOrDefault(projectRoot.toAbsolutePath().normalize())

        val candidates = mutableListOf<ViewManifest>()

        for ((key, view) in viewCacheManager.cacheEntriesSnapshot()) {
            if (key.normalizedProjectRoot != normalizedRoot) continue
            if (!view.isValid()) {
                viewCacheManager.evictBothCaches(key)
                logger.warn("Evicted stale cache entry for view ${view.sessionId} - directory no longer exists")
                continue
            }
            if (!scopeFilterService.matchesScopeRule(key.scopes, scopes)) continue
            candidates += view.manifest
        }

        val viewsDir = env.viewsDir
        if (viewsDir.exists() && viewsDir.isDirectory()) {
            candidates += scanViewManifests(viewsDir, normalizedRoot, scopes)
        }

        if (candidates.isEmpty()) {
            return StalenessCheck(
                viewExists = false,
                fresh = false,
                age = null,
                depHash = null,
                currentDepHash = currentDepHash,
                dependencyCount = null,
            )
        }

        val bySession = LinkedHashMap<String, ViewManifest>()
        for (manifest in candidates) {
            bySession[manifest.sessionId] = manifest
        }

        val winner = bySession.values.maxWithOrNull(
            compareBy<ViewManifest> { parseTimestamp(it.timestamp) }
                .thenBy { it.sessionId }
        ) ?: return StalenessCheck(
            viewExists = false,
            fresh = false,
            age = null,
            depHash = null,
            currentDepHash = currentDepHash,
            dependencyCount = null,
        )

        val age = computeAge(winner.timestamp)
        return StalenessCheck(
            viewExists = true,
            fresh = winner.depHash == currentDepHash,
            age = age,
            depHash = winner.depHash,
            currentDepHash = currentDepHash,
            dependencyCount = winner.dependencies.size,
            scopes = winner.scopes,
            failedDependencies = winner.failedDependencies,
        )
    }

    private fun computeAge(timestamp: String): Duration? =
        runCatching { Duration.between(Instant.parse(timestamp), Instant.now()) }.getOrNull()

    private fun parseTimestamp(timestamp: String): Instant =
        runCatching { Instant.parse(timestamp) }.getOrDefault(Instant.EPOCH)

    internal fun scanViewManifests(
        viewsDir: Path,
        normalizedRoot: Path,
        scopes: Set<String>,
    ): List<ViewManifest> {
        val viewDirs = Files.list(viewsDir).use { stream ->
            stream.filter { it.isDirectory() }.toList()
        }

        val candidates = mutableListOf<ViewManifest>()

        for (dir in viewDirs) {
            val manifestFile = dir.resolve("manifest.json")
            if (!manifestFile.exists()) continue

            if (manifestFile.toFile().length() > MAX_MANIFEST_SIZE) {
                logger.warn("Skipping oversized manifest: $manifestFile")
                continue
            }

            val manifest = runCatching {
                json.decodeFromString(ViewManifest.serializer(), manifestFile.readText())
            }.getOrNull() ?: continue

            if (manifest.dependencies.size > MAX_DEPENDENCIES) {
                logger.warn("Skipping manifest with too many dependencies: ${manifest.dependencies.size}")
                continue
            }

            if (!validateManifestPath(manifest.projectRoot)) continue

            val resolved = runCatching {
                Path.of(manifest.projectRoot).toAbsolutePath().normalize().toRealPath().toString()
            }.getOrNull() ?: continue

            if (resolved != normalizedRoot.toString()) continue

            if (scopeFilterService.matchesScopeRule(manifest.scopes, scopes)) {
                candidates += manifest
            }
        }

        return candidates
    }

    internal fun validateManifestPath(raw: String): Boolean {
        if (raw.length > MAX_PROJECT_ROOT_LENGTH) return false
        if (isUncPathPrefix(raw)) return false
        return if (isWindows) {
            raw.matches(Regex("^[A-Za-z]:\\\\.*"))
        } else {
            raw.startsWith("/")
        }
    }

    private fun SessionView.isValid(): Boolean = baseDir.exists() && sourcesDir.exists()
}
