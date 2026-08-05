package dev.rnett.sources.mcp

import io.modelcontextprotocol.kotlin.sdk.types.CallToolResult
import io.modelcontextprotocol.kotlin.sdk.server.Server
import io.modelcontextprotocol.kotlin.sdk.types.TextContent
import kotlinx.coroutines.CancellationException
import io.modelcontextprotocol.kotlin.sdk.types.ToolAnnotations
import io.modelcontextprotocol.kotlin.sdk.types.ToolSchema
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import org.slf4j.LoggerFactory
import java.nio.file.Path

class SyncCheckTools(
    private val viewService: SourcesViewService,
) {
    private val logger = LoggerFactory.getLogger(SyncCheckTools::class.java)

    private fun extractProjectRoot(args: JsonObject): Path {
        val content = args["projectRoot"]?.jsonPrimitive?.content
            ?: throw IllegalArgumentException("Error: 'projectRoot' is required and must not be blank.")
        require(content.isNotBlank()) { "Error: 'projectRoot' is required and must not be blank." }
        require(content.length <= 4096) {
            "Error: 'projectRoot' path exceeds maximum length of 4096 characters."
        }
        return Path.of(content).toAbsolutePath().normalize()
    }

    fun registerAll(server: Server) {
        server.addTool(
            name = "sync_dependencies",
            description = "Analyze, download, and materialize dependency sources for a project. " +
                "Runs ORT dependency analysis on the project at 'projectRoot', downloads all dependency " +
                "source jars/tarballs to a content-addressed cache, and creates a view directory " +
                "containing symlinks (junctions on Windows) to every dependency's source tree. " +
                "Known Kotlin Multiplatform common/target pairs are deduplicated by file content in the view; " +
                "different target files that collide with common filenames receive a platform suffix before " +
                "the final extension. Pair failures link both artifacts unchanged, while cancellation propagates. " +
                "Dedup results use a process-memory, service-scoped LRU cache capped at 100 entries; CAS data is immutable. " +
                "Non-KMP package lists bypass dedup filesystem work. Returns the 'viewPath' as an absolute directory " +
                "to explore with tools such as rg, fd, or tilth. Pass 'fresh=true' to force ORT re-analysis " +
                "while reusing cached downloads, or 'redownload=true' to force source downloads. " +
                "Use 'scopes' to filter by ORT scope name with OR logic. This call is the freshness sync point.",
            inputSchema = ToolSchema(
                properties = buildJsonObject {
                    putJsonObject("projectRoot") {
                        put("type", "string")
                        put("description", "Absolute path to the project root directory")
                    }
                    putJsonObject("scopes") {
                        put("type", "array")
                        put("description", "Scope names to filter dependencies (OR logic). Omit for all dependencies.")
                        putJsonObject("items") {
                            put("type", "string")
                        }
                    }
                    putJsonObject("fresh") {
                        put("type", "boolean")
                        put("description", "Re-run ORT analysis and reuse CAS downloads. Default: false")
                        put("default", false)
                    }
                    putJsonObject("redownload") {
                        put("type", "boolean")
                        put("description", "Force re-download all sources to new CAS entries. Default: false")
                        put("default", false)
                    }
                },
                required = listOf("projectRoot")
            ),
            toolAnnotations = ToolAnnotations(
                title = null,
                readOnlyHint = false,
                destructiveHint = true,
                idempotentHint = false
            )
        ) { request ->
            val args = request.arguments
                ?: return@addTool CallToolResult(
                    content = listOf(TextContent("Error: No arguments provided.")),
                    isError = true
                )

            val projectRoot: Path
            try {
                projectRoot = extractProjectRoot(args)
            } catch (e: IllegalArgumentException) {
                return@addTool CallToolResult(
                    content = listOf(TextContent("Error: ${e.message}")),
                    isError = true
                )
            }

            val scopes = (args["scopes"]?.jsonArray?.map { it.jsonPrimitive.content } ?: emptyList()).toSet()
            val freshArg = args["fresh"]?.jsonPrimitive?.booleanOrNull
            val redownloadArg = args["redownload"]?.jsonPrimitive?.booleanOrNull

            val mode = when {
                (freshArg ?: false) && (redownloadArg ?: false) -> SyncMode.FULL_REFRESH
                freshArg ?: false -> SyncMode.REFRESH_ANALYSIS
                redownloadArg ?: false -> SyncMode.REDOWNLOAD_SOURCES
                else -> SyncMode.CACHED
            }

            try {
                val sessionView = viewService.sync(
                    projectRoot = projectRoot,
                    scopes = scopes,
                    mode = mode
                )

                val manifest = sessionView.manifest
                val output = buildString {
                    appendLine("## Dependencies Synced")
                    appendLine()
                    appendLine("viewPath: ${sessionView.sourcesDir.toAbsolutePath().normalize()}")
                    appendLine("sessionId: ${manifest.sessionId}")
                    appendLine("createdAt: ${manifest.timestamp}")
                    appendLine("depHash: ${manifest.depHash}")
                    appendLine("dependencyCount: ${manifest.dependencies.size}")
                    appendLine("scopes: ${manifest.scopes.ifEmpty { listOf("(all)") }.joinToString(", ")}")
                }

                return@addTool CallToolResult(content = listOf(TextContent(text = output)))
            } catch (e: IllegalArgumentException) {
                return@addTool CallToolResult(
                    content = listOf(TextContent("Error: ${e.message}")),
                    isError = true
                )
            } catch (e: Exception) {
                logger.error("sync_dependencies failed for $projectRoot", e)
                return@addTool CallToolResult(
                    content = listOf(TextContent("Error: Internal error while syncing dependencies. Check server logs for details.")),
                    isError = true
                )
            }
        }

        server.addTool(
            name = "check_dependencies",
            description = "Lightweight scope-aware staleness check for a project's synced dependency source view. " +
                "Computes a hash of the project's dependency declaration files and compares it against the stored " +
                "hash of the view synced under the exact requested scope-set identity (or the newest view when scopes " +
                "are omitted). Returns 'fresh: true' when the hashes match — the existing view is still valid — and " +
                "'fresh: false' or 'viewExists: false' when 'sync_dependencies' should be called. An optional 'scopes' " +
                "array selects which synced view is checked by exact, case-sensitive, order-insensitive set equality; " +
                "an omitted/empty scopes array checks the newest view regardless of scope variant. This is a lightweight " +
                "read-only check (no download or ORT analysis, no cache population). Also returns the matched view's " +
                "age, dependency count, both stored/current hashes, and the 'scopes' field (matched view's scopes, " +
                "'(all)' for an unscoped view, 'N/A' when no view matched). projectRoot must be a nonblank absolute " +
                "local path of at most 4096 characters; UNC paths are unsupported.",
            inputSchema = ToolSchema(
                properties = buildJsonObject {
                    putJsonObject("projectRoot") {
                        put("type", "string")
                        put("description", "Absolute local path to the project root; UNC paths are not supported")
                    }
                    putJsonObject("scopes") {
                        put("type", "array")
                        put("description", "Exact scope-set identity selecting which synced view is checked. Omit or pass an empty array to check the newest view regardless of scope variant.")
                        putJsonObject("items") {
                            put("type", "string")
                        }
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
            val args = request.arguments
                ?: return@addTool CallToolResult(
                    content = listOf(TextContent("Error: No arguments provided.")),
                    isError = true
                )

            val projectRootText = args["projectRoot"]?.jsonPrimitive?.content.orEmpty()
            if (projectRootText.isBlank()) {
                return@addTool CallToolResult(
                    content = listOf(TextContent("Error: 'projectRoot' is required and must not be blank.")),
                    isError = true
                )
            }

            val projectRoot: Path
            try {
                projectRoot = validateProjectRoot(projectRootText)
            } catch (e: ProjectRootValidationException) {
                return@addTool CallToolResult(
                    content = listOf(TextContent("Error: ${e.message}")),
                    isError = true
                )
            }

            try {
                val scopes = (args["scopes"]?.jsonArray?.map { it.jsonPrimitive.content } ?: emptyList()).toSet()
                val stalenessCheck = viewService.check(projectRoot, scopes)

                val output = buildString {
                    appendLine("## Dependencies Check")
                    appendLine()
                    appendLine("viewExists: ${stalenessCheck.viewExists}")
                    appendLine("fresh: ${stalenessCheck.fresh}")
                    appendLine("age: ${stalenessCheck.age?.toString() ?: "N/A"}")
                    appendLine("depHash: ${stalenessCheck.depHash ?: "N/A"}")
                    appendLine("currentDepHash: ${stalenessCheck.currentDepHash}")
                    appendLine("dependencyCount: ${stalenessCheck.dependencyCount ?: "N/A"}")
                    appendLine(
                        "scopes: " + if (!stalenessCheck.viewExists) {
                            "N/A"
                        } else {
                            stalenessCheck.scopes.ifEmpty { setOf("(all)") }.sorted().joinToString(", ")
                        }
                    )
                    if (stalenessCheck.failedDependencies.isNotEmpty()) {
                        appendLine()
                        appendLine("failedDependencies:")
                        stalenessCheck.failedDependencies.forEach { appendLine("  - $it") }
                    }
                    if (stalenessCheck.error != null) {
                        appendLine()
                        appendLine("error: ${stalenessCheck.error}")
                    }
                }

                return@addTool CallToolResult(content = listOf(TextContent(text = output)))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logger.error("check_dependencies failed for $projectRoot", e)
                return@addTool CallToolResult(
                    content = listOf(TextContent("Error: Internal error while checking dependencies. Check server logs for details.")),
                    isError = true
                )
            }
        }
    }
}
