package dev.rnett.sources.mcp

import org.ossreviewtoolkit.model.config.Excludes
import org.ossreviewtoolkit.model.config.Includes

data class DependencyRequestOptions(
    val excludes: Excludes = Excludes(),
    val includes: Includes = Includes.EMPTY,
    val analyzeSetupPyInsecurely: Boolean = false,
    val packageManagerOptions: Map<String, Map<String, String>> = emptyMap(),
    val includeBuildProvenance: Boolean = false
)
