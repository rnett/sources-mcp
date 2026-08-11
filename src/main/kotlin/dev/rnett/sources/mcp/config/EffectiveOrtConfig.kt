package dev.rnett.sources.mcp.config

import org.ossreviewtoolkit.model.config.AnalyzerConfiguration
import org.ossreviewtoolkit.model.config.RepositoryConfiguration
import java.io.File

data class EffectiveOrtConfig(
    val mergedAnalyzerConfiguration: AnalyzerConfiguration,
    val repositoryConfiguration: RepositoryConfiguration,
    val globalFile: File?,
    val globalMtimeMs: Long?,
    val repoFile: File?,
    val repoMtimeMs: Long?,
    val envSnapshotHash: String,
    val warnings: List<ConfigWarning>
)
