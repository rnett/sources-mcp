package dev.rnett.sources.mcp

import dev.rnett.sources.mcp.config.validateDeserializedPath
import io.modelcontextprotocol.kotlin.sdk.server.Server
import io.modelcontextprotocol.kotlin.sdk.types.CallToolResult
import io.modelcontextprotocol.kotlin.sdk.types.TextContent
import io.modelcontextprotocol.kotlin.sdk.types.ToolAnnotations
import io.modelcontextprotocol.kotlin.sdk.types.ToolSchema
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import org.slf4j.LoggerFactory
import java.nio.file.Path

internal const val READ_SOURCES_TOOL_DESCRIPTION =
    "Materialize or reuse dependency sources and return the session view root for direct inspection. " +
        "Despite the read-oriented name, this is not a pure read: on a cache miss CACHED runs ORT analysis, " +
        "downloads sources to CAS, creates session-view directories, and updates caches. FULL_REFRESH forces " +
        "re-analysis, re-download, and a new view generation. The name is retained for source-consumption " +
        "discoverability, but callers must not assume it is side-effect free. projectRoot must be a nonblank " +
        "absolute local path of at most 4096 characters; UNC paths are unsupported. Omitted or empty scopes " +
        "include all dependencies; otherwise a dependency scope is included iff depScope == userScope || " +
        "depScope.endsWith(\":\${'$'}userScope\"). forceRefresh=false maps to CACHED and forceRefresh=true maps to " +
        "FULL_REFRESH. ORT config auto-discovery: global from \$ORT_CONFIG_DIR/config.yml (else ~/.ort) and repo from .ort.yml under projectRoot; use show_active_config to verify. " +
        "Optional ortConfigFile/ortRepoConfigFile overrides take precedence. Returns viewPath, sourcesRoot, sessionId, createdAt, depHash, dependencyCount, scopes, " +
        "up to 200 ordinal-sorted dependency coordinates, and a failedDependencies block with reason phrases " +
        "when individual dependencies cannot be materialized; metadata-only packages are silent successes. " +
        "Errors use a two-line Error/Hint response with a machine-readable errorCode. Search/index is unavailable; " +
        "use filesystem search tools on sourcesRoot."

internal val READ_SOURCES_TOOL_ANNOTATIONS = ToolAnnotations(
    title = null,
    readOnlyHint = false,
    destructiveHint = true,
    idempotentHint = false,
    openWorldHint = true,
)

class ReadSourcesTools(
    private val viewService: SourcesViewService,
) {
    private val logger = LoggerFactory.getLogger(ReadSourcesTools::class.java)

    fun registerAll(server: Server) {
        server.addTool(
            name = "read_dependency_sources",
            description = READ_SOURCES_TOOL_DESCRIPTION,
            inputSchema = ToolSchema(
                properties = buildJsonObject {
                    putJsonObject("projectRoot") {
                        put("type", "string")
                        put("minLength", 1)
                        put("maxLength", 4096)
                        put("description", "Absolute local path to the project root; UNC paths are not supported")
                    }
                    putJsonObject("scopes") {
                        put("type", "array")
                        put("description", "ORT scope names. Omit or pass an empty array for all dependencies.")
                        putJsonObject("items") {
                            put("type", "string")
                        }
                    }
                    putJsonObject("forceRefresh") {
                        put("type", "boolean")
                        put("description", "Force re-analysis, re-download, and a new view generation. Default: false")
                        put("default", false)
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
                required = listOf("projectRoot"),
            ),
            toolAnnotations = READ_SOURCES_TOOL_ANNOTATIONS,
        ) { request ->
            execute(request.arguments)
        }
    }

    internal suspend fun execute(args: JsonObject?): CallToolResult {
        if (args == null) {
            return errorResult(ToolError(ErrorCodes.NO_ARGUMENTS, "No arguments provided."))
        }
        val projectRootText = args["projectRoot"]?.jsonPrimitive?.content.orEmpty()
        if (projectRootText.isBlank()) {
            return errorResult(
                ToolError(ErrorCodes.PROJECT_ROOT_BLANK, "'projectRoot' is required and must not be blank."),
            )
        }
        val projectRoot = try {
            validateProjectRoot(projectRootText)
        } catch (e: ProjectRootValidationException) {
            return errorResult(toolErrorFor(e, READ_FALLBACK_MESSAGE))
        }

        val scopes = args["scopes"]?.jsonArray?.map { it.jsonPrimitive.content }?.toSet().orEmpty()
        val mode = if (args["forceRefresh"]?.jsonPrimitive?.booleanOrNull == true) {
            SyncMode.FULL_REFRESH
        } else {
            SyncMode.CACHED
        }
        val ortConfigFile = args["ortConfigFile"]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() }?.let { raw ->
            if (!validateDeserializedPath(raw)) {
                return errorResult(ToolError(ErrorCodes.INTERNAL_ERROR, "ortConfigFile is not a valid absolute local path."))
            }
            raw
        }
        val ortRepoConfigFile = args["ortRepoConfigFile"]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() }?.let { raw ->
            if (!validateDeserializedPath(raw)) {
                return errorResult(ToolError(ErrorCodes.INTERNAL_ERROR, "ortRepoConfigFile is not a valid absolute local path."))
            }
            raw
        }
        val options = DependencyRequestOptions(ortConfigFile = ortConfigFile, ortRepoConfigFile = ortRepoConfigFile)

        return try {
            val sessionView = viewService.sync(
                projectRoot = projectRoot,
                scopes = scopes,
                mode = mode,
                options = options
            )
            successResult(
                render(sessionView),
                sessionView.manifest.failedDependencies,
                warning = sessionView.warning,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (e is ProjectAnalysisException || e is ProjectAnalysisFailedException || e is ServerBusyException) {
                logger.warn("read_dependency_sources failed with a client-actionable error: {}", e.message)
            } else {
                logger.error("read_dependency_sources failed for $projectRoot", e)
            }
            errorResult(toolErrorFor(e, READ_FALLBACK_MESSAGE))
        }
    }

    private fun render(sessionView: SessionView): String {
        val manifest = sessionView.manifest
        val coordinates = manifest.dependencies.map { it.id }.sorted().take(MAX_RENDERED_DEPENDENCIES)
        return buildString {
            if (sessionView.warning != null) {
                appendLine(sessionView.warning)
                appendLine()
            }
            appendLine("## Dependency Sources Ready")
            appendLine()
            appendLine("viewPath: ${sessionView.sourcesDir.toAbsolutePath().normalize()}")
            appendLine("sourcesRoot: ${sessionView.sourcesDir.toAbsolutePath().normalize()}")
            appendLine("sessionId: ${manifest.sessionId}")
            appendLine("createdAt: ${manifest.timestamp}")
            appendLine("depHash: ${manifest.depHash}")
            appendLine("dependencyCount: ${manifest.dependencies.size}")
            appendLine("scopes: ${manifest.scopes.ifEmpty { setOf("(all)") }.sorted().joinToString(", ")}")
            appendLine()
            appendLine("Search/index is unavailable; use filesystem search tools on sourcesRoot.")
            appendLine()
            if (coordinates.isEmpty()) {
                appendLine("No dependency sources available.")
            } else {
                appendLine("dependencies:")
                coordinates.forEach { appendLine("- $it") }
                if (manifest.dependencies.size > MAX_RENDERED_DEPENDENCIES) {
                    appendLine(
                        "… (+${manifest.dependencies.size - MAX_RENDERED_DEPENDENCIES} more; " +
                            "use search tools to locate specific sources)",
                    )
                }
            }
            if (manifest.failedDependencies.isNotEmpty()) {
                appendLine()
                appendLine("failedDependencies:")
                manifest.failedDependencies.forEach { failure ->
                    appendLine("- ${failure.id} — ${dependencyFailureReasonPhrase(failure.reason)}")
                }
            }
        }
    }


    private companion object {
        const val MAX_RENDERED_DEPENDENCIES = 200
        const val READ_FALLBACK_MESSAGE = "Unable to prepare dependency sources. Check server logs for details and retry."
    }
}
