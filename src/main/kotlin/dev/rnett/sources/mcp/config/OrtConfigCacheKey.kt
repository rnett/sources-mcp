package dev.rnett.sources.mcp.config

import java.io.File
import java.nio.file.Path

data class OrtConfigCacheKey(
    val projectRoot: Path,
    val ortConfigDir: File,
    val scopes: Set<String>,
    val sessionId: String?,
    val globalMtime: Long?,
    val repoMtime: Long?,
    val envSnapshotHash: String,
    val optionsHash: String
) {
    companion object {
        fun normalizeScopes(scopes: Set<String>): Set<String> =
            scopes.map { it.trim() }.filter { it.isNotEmpty() }.toSortedSet()
    }
}
