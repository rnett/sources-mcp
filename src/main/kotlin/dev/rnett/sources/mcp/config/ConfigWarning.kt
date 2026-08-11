package dev.rnett.sources.mcp.config

import kotlinx.serialization.Serializable

@Serializable
enum class ConfigWarningCode {
    REPO_ALT_COLLISION,
    GLOBAL_YML_COLLISION,
    PIP_INSECURE_ENABLED,
    UNKNOWN_PM,
    ENV_ALIAS_DEPRECATED,
    FRESH_ALIAS_CONFLICT
}

@Serializable
data class ConfigWarning(
    val code: ConfigWarningCode,
    val message: String
)

internal fun dedupWarnings(warnings: List<ConfigWarning>): List<ConfigWarning> =
    warnings.distinctBy { it.code }
