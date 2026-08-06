package dev.rnett.sources.mcp

import io.modelcontextprotocol.kotlin.sdk.types.TextContent
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Test
import org.ossreviewtoolkit.downloader.DownloadException
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class ToolErrorsTest {
    @Test
    fun typedFailureMappingReturnsExactCodeMessageAndHintTriples() {
        val cases = listOf(
            Triple(ProjectRootValidationException.TooLong(), ErrorCodes.PROJECT_ROOT_TOO_LONG, "projectRoot exceeds 4096 characters"),
            Triple(ProjectRootValidationException.NotAbsolute(), ErrorCodes.PROJECT_ROOT_NOT_ABSOLUTE, "projectRoot must be an absolute path"),
            Triple(
                ProjectRootValidationException.UncUnsupported(),
                ErrorCodes.PROJECT_ROOT_UNC_UNSUPPORTED,
                "projectRoot must be a local path (UNC paths are not supported)",
            ),
            Triple(ProjectAnalysisException.RootNotFound(), ErrorCodes.PROJECT_ROOT_NOT_FOUND, "projectRoot does not exist"),
            Triple(ProjectAnalysisException.RootNotDirectory(), ErrorCodes.PROJECT_ROOT_NOT_DIRECTORY, "projectRoot is not a directory"),
            Triple(
                ProjectAnalysisException.NoSupportedProjects(),
                ErrorCodes.PROJECT_ROOT_NO_SUPPORTED_PROJECTS,
                "projectRoot contains no supported projects",
            ),
            Triple(
                ServerBusyException(),
                ErrorCodes.SERVER_BUSY,
                "Server is busy preparing dependency sources for another operation; retry shortly.",
            ),
            Triple(ProjectAnalysisFailedException(), ErrorCodes.ANALYSIS_FAILED, "Dependency analysis failed."),
        )

        cases.forEach { (failure, code, message) ->
            val error = toolErrorFor(failure, "fallback")
            assertEquals(ToolError(code, message), error)
            assertEquals(ERROR_HINTS.getValue(code), error.hint)
        }
        assertEquals(
            ToolError(ErrorCodes.INTERNAL_ERROR, "fixed fallback"),
            toolErrorFor(IllegalStateException("C:\\private\\project"), "fixed fallback"),
        )
    }

    @Test
    fun hintTableIsCompleteNonblankAndPathFree() {
        assertEquals(ErrorCodes.all, ERROR_HINTS.keys)
        ERROR_HINTS.forEach { (code, hint) ->
            assertTrue(hint.isNotBlank(), "$code must have a nonblank hint")
            assertFalse(Regex("[A-Za-z]:\\\\").containsMatchIn(hint), "$code hint must be path-free")
            assertFalse(hint.startsWith("//") || hint.startsWith("\\\\"), "$code hint must not contain a UNC path")
        }
    }

    @Test
    fun errorResultHasExactlyOneTwoLineTextAndStructuredPayload() {
        val error = ToolError(ErrorCodes.SERVER_BUSY, "busy")
        val result = errorResult(error)

        assertTrue(result.isError == true)
        assertEquals(listOf("Error: busy\nHint: ${error.hint}"), result.content.filterIsInstance<TextContent>().map { it.text })
        assertEquals("error", result.structuredContent?.get("status")?.jsonPrimitive?.content)
        assertEquals(ErrorCodes.SERVER_BUSY, result.structuredContent?.get("errorCode")?.jsonPrimitive?.content)
        assertEquals("busy", result.structuredContent?.get("message")?.jsonPrimitive?.content)
        assertEquals(error.hint, result.structuredContent?.get("hint")?.jsonPrimitive?.content)
    }

    @Test
    fun successResultCarriesTextAndTypedFailedDependenciesPayload() {
        val failures = listOf(
            FailedDependency("Maven:group:name:1.0", DependencyFailureReason.NO_SOURCE_AVAILABLE),
            FailedDependency("Maven:group:other:1.0", DependencyFailureReason.INTERNAL),
        )
        val result = successResult("rendered success output", failures)

        assertFalse(result.isError == true)
        assertEquals(
            listOf("rendered success output"),
            result.content.filterIsInstance<TextContent>().map { it.text },
        )
        assertEquals("success", result.structuredContent?.get("status")?.jsonPrimitive?.content)
        val payload = assertNotNull(result.structuredContent?.get("failedDependencies")?.jsonArray)
        assertEquals(2, payload.size)
        assertEquals("Maven:group:name:1.0", payload[0].jsonObject["id"]?.jsonPrimitive?.content)
        assertEquals("NO_SOURCE_AVAILABLE", payload[0].jsonObject["reason"]?.jsonPrimitive?.content)
        assertEquals("Maven:group:other:1.0", payload[1].jsonObject["id"]?.jsonPrimitive?.content)
        assertEquals("INTERNAL", payload[1].jsonObject["reason"]?.jsonPrimitive?.content)

        val noFailures = successResult("plain", emptyList())
        assertEquals("success", noFailures.structuredContent?.get("status")?.jsonPrimitive?.content)
        assertEquals(
            0,
            assertNotNull(noFailures.structuredContent?.get("failedDependencies")?.jsonArray).size,
        )
    }

    @Test
    fun reasonPhraseMappingIsExhaustive() {
        assertEquals(
            setOf("no source available", "download failed", "internal error"),
            DependencyFailureReason.entries.map(::dependencyFailureReasonPhrase).toSet(),
        )
    }

    @Test
    fun downloadClassifierUsesOnlyNonemptyTransitiveSuppressedMarkers() {
        val id = "Maven:group:name:1.0"
        val allAbsent = DownloadException("Download failed for '$id'.").apply {
            addSuppressed(DownloadException("No VCS URL provided for '$id'. Use a package curation."))
            addSuppressed(DownloadException("No source artifact URL provided."))
        }
        val nested = DownloadException("Download failed for '$id'.").apply {
            addSuppressed(DownloadException("wrapper").apply {
                addSuppressed(DownloadException("No source artifact URL provided."))
            })
        }
        val mixed = DownloadException("Download failed for '$id'.").apply {
            addSuppressed(DownloadException("No source artifact URL provided."))
            addSuppressed(DownloadException("Repository checkout failed."))
        }

        assertEquals(DependencyFailureReason.NO_SOURCE_AVAILABLE, classifyDownloadException(allAbsent))
        assertEquals(DependencyFailureReason.DOWNLOAD_FAILED, classifyDownloadException(nested))
        assertEquals(DependencyFailureReason.DOWNLOAD_FAILED, classifyDownloadException(mixed))
        assertEquals(
            DependencyFailureReason.DOWNLOAD_FAILED,
            classifyDownloadException(DownloadException("Download failed for '$id'.")),
        )
    }

    @Test
    fun downloadClassifierCollectsNestedSuppressedMarkersTransitively() {
        val id = "Maven:group:name:1.0"
        // A suppressed marker nested one level deeper - reached only by walking suppressed
        // transitively - still classifies as NO_SOURCE_AVAILABLE, and null-message wrappers
        // (e.g. exceptions built from a cause-only constructor) are skipped rather than counted.
        val nested = DownloadException("Download failed for '$id'.").apply {
            addSuppressed(RuntimeException().apply {
                addSuppressed(DownloadException("No source artifact URL provided."))
            })
        }
        assertEquals(DependencyFailureReason.NO_SOURCE_AVAILABLE, classifyDownloadException(nested))
    }
}
