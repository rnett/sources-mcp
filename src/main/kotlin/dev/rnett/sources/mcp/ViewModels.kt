package dev.rnett.sources.mcp

import dev.rnett.sources.mcp.config.ConfigWarning
import kotlinx.serialization.Serializable
import java.nio.file.Path
import java.time.Duration

/** Controls the caching behavior of [SourcesViewService.sync]. */
enum class SyncMode {
    /** Use cached analysis and cached downloads. */
    CACHED,
    /** Re-run ORT dependency analysis; reuse cached downloads. */
    REFRESH_ANALYSIS,
    /** Use cached analysis; re-download all sources. */
    REDOWNLOAD_SOURCES,
    /** Re-run analysis AND re-download all sources. */
    FULL_REFRESH,
}

enum class DependencyFailureReason {
    NO_SOURCE_AVAILABLE,
    DOWNLOAD_FAILED,
    INTERNAL,
}

@Serializable
data class FailedDependency(
    val id: String,
    val reason: DependencyFailureReason,
)

@Serializable
data class ConfigProvenance(
    val globalFile: String? = null,
    val globalMtimeMs: Long? = null,
    val repoFile: String? = null,
    val repoMtimeMs: Long? = null,
    val envSnapshotHash: String = "",
    val warnings: List<ConfigWarning> = emptyList()
)

@Serializable
data class ViewManifest(
    val sessionId: String,
    val timestamp: String,
    val projectRoot: String,
    val scopes: Set<String>,
    val depHash: String,
    val dependencies: List<ViewDependency>,
    val failedDependencies: List<FailedDependency> = emptyList(),
    val hasSupplementary: Boolean = false,
    val configProvenance: ConfigProvenance? = null
)

@Serializable
data class ArtifactDedupMetadata(
    val excludedFiles: Set<String> = emptySet(),
    val renamedFiles: Map<String, String> = emptyMap(),
)
@Serializable
data class ViewDependency(
    val id: String,
    val casKey: String,
    val ecosystem: String,
    val namespace: String,
    val name: String,
    val version: String,
    val dedup: ArtifactDedupMetadata? = null,
    val isSupplementary: Boolean = false
)

data class SessionView(
    val sessionId: String,
    val baseDir: Path,
    val sourcesDir: Path,
    val manifest: ViewManifest,
    /** Optional sanitized, path-free supplementary-discovery warning surfaced to the client. */
    val warning: String? = null,
    val configWarnings: List<ConfigWarning> = emptyList()
)

data class ViewCacheKey(
    val normalizedProjectRoot: Path,
    val scopes: Set<String>,
) {
    companion object {
        fun create(projectRoot: Path, scopes: Set<String>): ViewCacheKey {
            val normalized = runCatching { projectRoot.toAbsolutePath().normalize().toRealPath() }
                .getOrDefault(projectRoot.toAbsolutePath().normalize())
            return ViewCacheKey(normalized, scopes)
        }
    }
}

data class StalenessCheck(
    val viewExists: Boolean,
    val fresh: Boolean,
    val age: Duration?,
    val depHash: String?,
    val currentDepHash: String,
    val dependencyCount: Int?,
    val scopes: Set<String> = emptySet(),
    val failedDependencies: List<FailedDependency> = emptyList(),
)
