package dev.rnett.sources.mcp

import io.modelcontextprotocol.kotlin.sdk.types.CallToolResult
import io.modelcontextprotocol.kotlin.sdk.types.TextContent
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

internal object ErrorCodes {
    const val NO_ARGUMENTS = "NO_ARGUMENTS"
    const val PROJECT_ROOT_BLANK = "PROJECT_ROOT_BLANK"
    const val PROJECT_ROOT_TOO_LONG = "PROJECT_ROOT_TOO_LONG"
    const val PROJECT_ROOT_NOT_ABSOLUTE = "PROJECT_ROOT_NOT_ABSOLUTE"
    const val PROJECT_ROOT_UNC_UNSUPPORTED = "PROJECT_ROOT_UNC_UNSUPPORTED"
    const val INTERNAL_ERROR = "INTERNAL_ERROR"
    const val SERVER_BUSY = "SERVER_BUSY"
    const val PROJECT_ROOT_NOT_FOUND = "PROJECT_ROOT_NOT_FOUND"
    const val PROJECT_ROOT_NOT_DIRECTORY = "PROJECT_ROOT_NOT_DIRECTORY"
    const val PROJECT_ROOT_NO_SUPPORTED_PROJECTS = "PROJECT_ROOT_NO_SUPPORTED_PROJECTS"
    const val ANALYSIS_FAILED = "ANALYSIS_FAILED"

    val all = setOf(
        NO_ARGUMENTS,
        PROJECT_ROOT_BLANK,
        PROJECT_ROOT_TOO_LONG,
        PROJECT_ROOT_NOT_ABSOLUTE,
        PROJECT_ROOT_UNC_UNSUPPORTED,
        INTERNAL_ERROR,
        SERVER_BUSY,
        PROJECT_ROOT_NOT_FOUND,
        PROJECT_ROOT_NOT_DIRECTORY,
        PROJECT_ROOT_NO_SUPPORTED_PROJECTS,
        ANALYSIS_FAILED,
    )
}

internal val ERROR_HINTS = mapOf(
    ErrorCodes.NO_ARGUMENTS to "Call the tool again with a JSON arguments object that includes 'projectRoot'.",
    ErrorCodes.PROJECT_ROOT_BLANK to "Pass 'projectRoot' as a nonblank string containing an absolute local path.",
    ErrorCodes.PROJECT_ROOT_TOO_LONG to "Shorten 'projectRoot' to at most 4096 characters and retry.",
    ErrorCodes.PROJECT_ROOT_NOT_ABSOLUTE to
        "Pass an absolute path for 'projectRoot', starting with '/' on Unix or a drive letter such as 'C:' on Windows, then retry.",
    ErrorCodes.PROJECT_ROOT_UNC_UNSUPPORTED to
        "Use a local directory instead of a UNC share; map the share to a drive letter or local path first.",
    ErrorCodes.PROJECT_ROOT_NOT_FOUND to
        "Check that the path exists on the machine running the server and points at the project root.",
    ErrorCodes.PROJECT_ROOT_NOT_DIRECTORY to "Point 'projectRoot' at the project's directory, not at a file.",
    ErrorCodes.PROJECT_ROOT_NO_SUPPORTED_PROJECTS to
        "Ensure the directory contains a supported dependency manifest (e.g. build.gradle(.kts), pom.xml, package-lock.json, Cargo.lock) and retry.",
    ErrorCodes.ANALYSIS_FAILED to
        "Dependency resolution reported errors. See the server logs for the analysis issues, fix the project's dependency configuration, and retry.",
    ErrorCodes.SERVER_BUSY to "Wait a few seconds and retry the same call.",
    ErrorCodes.INTERNAL_ERROR to
        "This is an unexpected server-side failure. Retry the call; if it persists, check the server logs.",
)

internal data class ToolError(
    val code: String,
    val message: String,
) {
    val hint: String = ERROR_HINTS.getValue(code)
}

internal fun toolErrorFor(throwable: Throwable, fallbackMessage: String): ToolError = when (throwable) {
    is ProjectRootValidationException.TooLong ->
        ToolError(ErrorCodes.PROJECT_ROOT_TOO_LONG, throwable.message.orEmpty())
    is ProjectRootValidationException.NotAbsolute ->
        ToolError(ErrorCodes.PROJECT_ROOT_NOT_ABSOLUTE, throwable.message.orEmpty())
    is ProjectRootValidationException.UncUnsupported ->
        ToolError(ErrorCodes.PROJECT_ROOT_UNC_UNSUPPORTED, throwable.message.orEmpty())
    is ProjectAnalysisException.RootNotFound ->
        ToolError(ErrorCodes.PROJECT_ROOT_NOT_FOUND, throwable.message.orEmpty())
    is ProjectAnalysisException.RootNotDirectory ->
        ToolError(ErrorCodes.PROJECT_ROOT_NOT_DIRECTORY, throwable.message.orEmpty())
    is ProjectAnalysisException.NoSupportedProjects ->
        ToolError(ErrorCodes.PROJECT_ROOT_NO_SUPPORTED_PROJECTS, throwable.message.orEmpty())
    is ServerBusyException -> ToolError(ErrorCodes.SERVER_BUSY, throwable.message.orEmpty())
    is ProjectAnalysisFailedException -> ToolError(ErrorCodes.ANALYSIS_FAILED, throwable.message.orEmpty())
    else -> ToolError(ErrorCodes.INTERNAL_ERROR, fallbackMessage)
}

internal fun dependencyFailureReasonPhrase(reason: DependencyFailureReason): String = when (reason) {
    DependencyFailureReason.NO_SOURCE_AVAILABLE -> "no source available"
    DependencyFailureReason.DOWNLOAD_FAILED -> "download failed"
    DependencyFailureReason.INTERNAL -> "internal error"
}

internal fun errorResult(error: ToolError) = CallToolResult(
    content = listOf(TextContent("Error: ${error.message}\nHint: ${error.hint}")),
    structuredContent = buildJsonObject {
        put("status", "error")
        put("errorCode", error.code)
        put("message", error.message)
        put("hint", error.hint)
    },
    isError = true,
)

internal fun successResult(
    text: String,
    failedDependencies: List<FailedDependency>,
    warning: String? = null,
) = CallToolResult(
    content = listOf(TextContent(text)),
    structuredContent = buildJsonObject {
        put("status", "success")
        putJsonArray("failedDependencies") {
            failedDependencies.forEach { failure ->
                addJsonObject {
                    put("id", failure.id)
                    put("reason", failure.reason.name)
                }
            }
        }
        if (warning != null) {
            put("warning", warning)
        }
    },
)
