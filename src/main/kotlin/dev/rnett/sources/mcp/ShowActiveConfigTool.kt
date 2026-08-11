package dev.rnett.sources.mcp

import dev.rnett.sources.mcp.config.EffectiveOrtConfig
import dev.rnett.sources.mcp.config.OrtConfigLoader
import dev.rnett.sources.mcp.config.validateDeserializedPath
import io.modelcontextprotocol.kotlin.sdk.server.Server
import io.modelcontextprotocol.kotlin.sdk.types.CallToolResult
import io.modelcontextprotocol.kotlin.sdk.types.TextContent
import io.modelcontextprotocol.kotlin.sdk.types.ToolAnnotations
import io.modelcontextprotocol.kotlin.sdk.types.ToolSchema
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import org.slf4j.LoggerFactory
import java.io.File

class ShowActiveConfigTool(
    private val ortConfigLoader: OrtConfigLoader = OrtConfigLoader()
) {
    private val logger = LoggerFactory.getLogger(ShowActiveConfigTool::class.java)

    internal suspend fun execute(args: JsonObject?): CallToolResult {
        if (args == null) {
            return errorResult(ToolError(ErrorCodes.NO_ARGUMENTS, "No arguments provided."))
        }
        val projectRootText = args["projectRoot"]?.jsonPrimitive?.content.orEmpty()
        if (projectRootText.isBlank()) {
            return errorResult(ToolError(ErrorCodes.PROJECT_ROOT_BLANK, "'projectRoot' is required and must not be blank."))
        }
        val projectRoot = try {
            validateProjectRoot(projectRootText)
        } catch (e: ProjectRootValidationException) {
            return errorResult(toolErrorFor(e, SHOW_FALLBACK_MESSAGE))
        }
        val ortConfigFileRaw = args["ortConfigFile"]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() }?.let { raw ->
            if (!validateDeserializedPath(raw)) {
                return errorResult(ToolError(ErrorCodes.INTERNAL_ERROR, "ortConfigFile is not a valid absolute local path."))
            }
            raw
        }
        val ortRepoConfigFileRaw = args["ortRepoConfigFile"]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() }?.let { raw ->
            if (!validateDeserializedPath(raw)) {
                return errorResult(ToolError(ErrorCodes.INTERNAL_ERROR, "ortRepoConfigFile is not a valid absolute local path."))
            }
            raw
        }
        val explicitGlobal = ortConfigFileRaw?.let { File(it) }
        val explicitRepo = ortRepoConfigFileRaw?.let { File(it) }
        return try {
            val effective = ortConfigLoader.loadEffective(
                projectRoot = projectRoot,
                explicitGlobal = explicitGlobal,
                explicitRepo = explicitRepo
            )
            val markdown = buildMarkdown(projectRootText, effective)
            val redacted = redactSecrets(markdown)
            CallToolResult(
                content = listOf(TextContent(redacted)),
                structuredContent = buildJsonObject {
                    put("status", "success")
                }
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.error("show_active_config failed for $projectRoot", e)
            errorResult(toolErrorFor(e, SHOW_FALLBACK_MESSAGE))
        }
    }

    private fun buildMarkdown(projectRootText: String, effective: EffectiveOrtConfig): String {
        val warningsText = if (effective.warnings.isEmpty()) "none" else effective.warnings.joinToString("; ") { "${it.code}: ${it.message}" }
        val analyzerConfig = effective.mergedAnalyzerConfiguration
        val allowDynamicVersions = try {
            analyzerConfig::class.members.firstOrNull { it.name == "allowDynamicVersions" }?.call(analyzerConfig)?.toString() ?: "unknown"
        } catch (_: Exception) { "unknown" }
        val enabledPMs = try {
            analyzerConfig.toString().take(500)
        } catch (_: Exception) { "unknown" }
        return buildString {
            appendLine("## Active ORT Configuration")
            appendLine()
            appendLine("projectRoot: $projectRootText")
            appendLine("globalFile: ${effective.globalFile?.absolutePath ?: "none (defaults)"}")
            appendLine("globalMtimeMs: ${effective.globalMtimeMs?.toString() ?: "N/A"}")
            appendLine("globalSource: ${if (effective.globalFile != null) "file" else "default"}")
            appendLine("repoFile: ${effective.repoFile?.absolutePath ?: "none (defaults)"}")
            appendLine("repoMtimeMs: ${effective.repoMtimeMs?.toString() ?: "N/A"}")
            appendLine("repoSource: ${if (effective.repoFile != null) "file" else "default"}")
            appendLine("envSnapshotHash: ${effective.envSnapshotHash}")
            appendLine("warnings: $warningsText")
            appendLine("effectiveAnalyzerSummary:")
            appendLine("  allowDynamicVersions: $allowDynamicVersions")
            appendLine("  hasPMConfigs: ${enabledPMs.isNotEmpty()}")
            appendLine("  mergedConfig: $analyzerConfig")
            appendLine("repositoryConfiguration: ${effective.repositoryConfiguration}")
        }
    }

    private fun redactSecrets(text: String): String {
        var result = text
        val pattern = Regex("(?i)(password|token|secret|key)(\\s*[:=]\\s*)([^\\s\\n,;]+)")
        result = pattern.replace(result) { mr ->
            "${mr.groupValues[1]}${mr.groupValues[2]}***REDACTED***"
        }
        val quotedPattern = Regex("(?i)(\"[^\"]*(password|token|secret|key)[^\"]*\"\\s*[:=]\\s*\")[^\"]+(\")")
        result = quotedPattern.replace(result, "\$1***REDACTED***\$3")
        return result
    }

    fun registerAll(server: Server) {
        server.addTool(
            name = "show_active_config",
            description = "Show the effective ORT configuration for a project. " +
                "Resolves global config from ORT data dir (\$ORT_CONFIG_DIR/config.yml or config.yaml, else ~/.ort/config.yml) and repo config from .ort.yml/.ort.yaml/.ort/config.yml/.ort/config.yaml under projectRoot. " +
                "Returns provenance (globalFile, globalMtime, repoFile, repoMtime, envSnapshotHash), warnings, and effective analyzer summary. Secrets (password/token/secret/key) are redacted.",
            inputSchema = ToolSchema(
                properties = buildJsonObject {
                    putJsonObject("projectRoot") {
                        put("type", "string")
                        put("description", "Absolute local path to the project root; maximum 4096 characters; UNC paths are not supported")
                    }
                    putJsonObject("ortConfigFile") {
                        put("type", "string")
                        put("description", "Optional absolute path to an ORT global config.yml (validated: UNC/length/../absolute/regular-file/1MiB). Default: auto-discover.")
                    }
                    putJsonObject("ortRepoConfigFile") {
                        put("type", "string")
                        put("description", "Optional absolute path to an ORT repository .ort.yml (same validation). Default: auto-discover.")
                    }
                },
                required = listOf("projectRoot")
            ),
            toolAnnotations = ToolAnnotations(
                title = null,
                readOnlyHint = true,
                destructiveHint = false,
                idempotentHint = true
            )
        ) { request ->
            execute(request.arguments)
        }
    }

    private companion object {
        const val SHOW_FALLBACK_MESSAGE = "Internal error while showing active config. Check server logs for details."
    }
}
