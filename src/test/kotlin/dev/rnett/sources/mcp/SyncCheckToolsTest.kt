package dev.rnett.sources.mcp

import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.time.Duration
import java.nio.file.Path
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SyncCheckToolsTest {
    @TempDir
    lateinit var tempDir: Path

    private val viewService = mockk<SourcesViewService>()
    private val tools = SyncCheckTools(viewService)

    @Test
    fun orderedValidationRejectsUnsafeRootsWithoutSyncing() = runTest {
        val cases = listOf(
            Triple("x".repeat(4097), "projectRoot exceeds 4096 characters", ErrorCodes.PROJECT_ROOT_TOO_LONG),
            Triple("relative/project", "projectRoot must be an absolute path", ErrorCodes.PROJECT_ROOT_NOT_ABSOLUTE),
            Triple(
                "\\\\server\\share",
                "projectRoot must be a local path (UNC paths are not supported)",
                ErrorCodes.PROJECT_ROOT_UNC_UNSUPPORTED,
            ),
        )

        cases.forEach { (root, message, code) ->
            val result = tools.executeSync(arguments(root))

            assertTrue(result.isError == true)
            assertEquals("Error: $message\nHint: ${ERROR_HINTS.getValue(code)}", result.markdown())
            assertEquals(code, result.structuredContent?.get("errorCode")?.jsonPrimitive?.content)
            assertFalse(result.markdown().contains(root))
        }
        coVerify(exactly = 0) { viewService.sync(any(), any(), any()) }
    }

    @Test
    fun analyzerPreconditionFailuresRemainActionableAndPathFree() = runTest {
        val root = tempDir.toAbsolutePath().normalize().toString()
        val failures = listOf(
            ProjectAnalysisException.RootNotFound() to ErrorCodes.PROJECT_ROOT_NOT_FOUND,
            ProjectAnalysisException.RootNotDirectory() to ErrorCodes.PROJECT_ROOT_NOT_DIRECTORY,
            ProjectAnalysisException.NoSupportedProjects() to ErrorCodes.PROJECT_ROOT_NO_SUPPORTED_PROJECTS,
        )

        failures.forEach { (failure, code) ->
            coEvery { viewService.sync(any(), any(), any()) } throws failure
            val result = tools.executeSync(arguments(root))

            assertTrue(result.isError == true)
            assertEquals("Error: ${failure.message}\nHint: ${ERROR_HINTS.getValue(code)}", result.markdown())
            assertEquals(code, result.structuredContent?.get("errorCode")?.jsonPrimitive?.content)
            assertFalse(result.markdown().contains(root))
        }
    }

    @Test
    fun genericFailureIsSanitized() = runTest {
        val root = tempDir.toAbsolutePath().normalize().toString()
        coEvery { viewService.sync(any(), any(), any()) } throws IllegalStateException("failed at $root")

        val result = tools.executeSync(arguments(root))

        assertTrue(result.isError == true)
        assertEquals(
            "Error: Internal error while syncing dependencies. Check server logs for details.\n" +
                "Hint: ${ERROR_HINTS.getValue(ErrorCodes.INTERNAL_ERROR)}",
            result.markdown(),
        )
        assertEquals(ErrorCodes.INTERNAL_ERROR, result.structuredContent?.get("errorCode")?.jsonPrimitive?.content)
        assertFalse(result.markdown().contains(root))
    }

    @Test
    fun missingScopedViewRendersSortedVerbatimHintAndNoHintForEmptyScopes() = runTest {
        coEvery { viewService.check(any(), any()) } answers {
            StalenessCheck(false, false, null, null, "hash", null)
        }
        val root = tempDir.toAbsolutePath().normalize().toString()

        val multi = tools.executeCheck(arguments(root, listOf("runtime", "compile"))).markdown()
        val delimiter = tools.executeCheck(arguments(root, listOf("a,b[c]"))).markdown()
        val empty = tools.executeCheck(arguments(root, emptyList())).markdown()

        assertEquals(
            "Hint: No view synced for scopes [compile, runtime]; call sync_dependencies with the same scopes first.",
            multi.lineSequence().last { it.isNotEmpty() },
        )
        assertContains(
            delimiter,
            "Hint: No view synced for scopes [a,b[c]]; call sync_dependencies with the same scopes first.",
        )
        assertFalse(empty.contains("Hint: No view synced"))
    }

    @Test
    fun partialFailuresRenderAllReasonPhrasesAndStructuredReasons() = runTest {
        val failures = DependencyFailureReason.entries.map { reason -> FailedDependency("Maven:g:${reason.name}:1", reason) }
        val root = tempDir.toAbsolutePath().normalize().toString()
        val manifest = ViewManifest("s", "now", root, emptySet(), "hash", emptyList(), failures)
        coEvery { viewService.sync(any(), any(), any()) } returns
            SessionView("s", tempDir, tempDir.resolve("sources"), manifest)

        val result = tools.executeSync(arguments(root))

        assertFalse(result.isError == true)
        failures.forEach { failure ->
            assertContains(result.markdown(), "- ${failure.id} — ${dependencyFailureReasonPhrase(failure.reason)}")
        }
        assertEquals("success", result.structuredContent?.get("status")?.jsonPrimitive?.content)
    }

    @Test
    fun syncRendersWarningAboveOutputAndThreadsToStructuredPayload() = runTest {
        val root = tempDir.toAbsolutePath().normalize().toString()
        val sanitized = "Gradle build dependencies unavailable"
        val warning = "Warning: Gradle build dependencies unavailable (PARSE): $sanitized"
        val manifest = ViewManifest("s", "now", root, emptySet(), "hash", emptyList())
        coEvery { viewService.sync(any(), any(), any()) } returns
            SessionView("s", tempDir, tempDir.resolve("sources"), manifest, warning = warning)

        val result = tools.executeSync(arguments(root))

        assertFalse(result.isError == true)
        val markdown = result.markdown()
        assertTrue(
            markdown.startsWith("$warning\n\n## Dependencies Synced"),
            "warning must render above the sync output, got: $markdown",
        )
        assertTrue(markdown.contains("(PARSE)"))
        assertFalse(
            markdown.lineSequence().first().contains(root),
            "warning line must not leak the project root path",
        )
        assertEquals(warning, result.structuredContent?.get("warning")?.jsonPrimitive?.content)
        assertEquals("success", result.structuredContent?.get("status")?.jsonPrimitive?.content)
    }

    @Test
    fun noArgumentsAndBlankRootAreDisjointForSyncAndCheck() = runTest {
        val blank = buildJsonObject { put("projectRoot", " ") }
        listOf(
            tools.executeSync(null) to ErrorCodes.NO_ARGUMENTS,
            tools.executeSync(blank) to ErrorCodes.PROJECT_ROOT_BLANK,
            tools.executeCheck(null) to ErrorCodes.NO_ARGUMENTS,
            tools.executeCheck(blank) to ErrorCodes.PROJECT_ROOT_BLANK,
        ).forEach { (result, code) ->
            assertEquals(code, result.structuredContent?.get("errorCode")?.jsonPrimitive?.content)
        }
    }

    @Test
    fun cancellationPropagates() = runTest {
        coEvery { viewService.sync(any(), any(), any()) } throws CancellationException("cancelled")

        assertFailsWith<CancellationException> {
            tools.executeSync(arguments(tempDir.toAbsolutePath().normalize().toString()))
        }
    }

    @Test
    fun checkRendersFreshViewFieldsSortedScopesAndFailedDependenciesBlock() = runTest {
        val failures = listOf(
            FailedDependency("Maven:group:name:1.0", DependencyFailureReason.NO_SOURCE_AVAILABLE),
            FailedDependency("Maven:group:other:1.0", DependencyFailureReason.INTERNAL),
        )
        coEvery { viewService.check(any(), any()) } returns StalenessCheck(
            viewExists = true,
            fresh = true,
            age = Duration.ofMinutes(5),
            depHash = "stored-hash",
            currentDepHash = "stored-hash",
            dependencyCount = 2,
            scopes = setOf("runtime", "compile"),
            failedDependencies = failures,
        )

        val result = tools.executeCheck(
            arguments(tempDir.toAbsolutePath().normalize().toString(), listOf("compile", "runtime")),
        )
        val markdown = result.markdown()

        assertFalse(result.isError == true)
        assertContains(markdown, "viewExists: true")
        assertContains(markdown, "fresh: true")
        assertContains(markdown, "age: PT5M")
        assertContains(markdown, "depHash: stored-hash")
        assertContains(markdown, "currentDepHash: stored-hash")
        assertContains(markdown, "dependencyCount: 2")
        assertContains(markdown, "scopes: compile, runtime")
        assertContains(markdown, "failedDependencies:")
        failures.forEach { failure ->
            assertContains(markdown, "- ${failure.id} — ${dependencyFailureReasonPhrase(failure.reason)}")
        }
        assertFalse(markdown.contains("error:"), "check output must not contain an error: block")
        assertEquals("success", result.structuredContent?.get("status")?.jsonPrimitive?.content)
        val payload = assertNotNull(result.structuredContent?.get("failedDependencies")?.jsonArray)
        assertEquals(2, payload.size)
        assertEquals("Maven:group:name:1.0", payload[0].jsonObject["id"]?.jsonPrimitive?.content)
        assertEquals("NO_SOURCE_AVAILABLE", payload[0].jsonObject["reason"]?.jsonPrimitive?.content)
    }

    @Test
    fun checkRendersAllScopesMarkerAndNoViewNAFields() = runTest {
        val root = tempDir.toAbsolutePath().normalize().toString()

        coEvery { viewService.check(any(), any()) } returns
            StalenessCheck(true, true, Duration.ofMinutes(1), "h", "h", 0, emptySet())
        val allScopes = tools.executeCheck(arguments(root)).markdown()
        assertContains(allScopes, "scopes: (all)")

        coEvery { viewService.check(any(), any()) } returns
            StalenessCheck(false, false, null, null, "current-hash", null)
        val noView = tools.executeCheck(arguments(root)).markdown()
        assertContains(noView, "viewExists: false")
        assertContains(noView, "fresh: false")
        assertContains(noView, "age: N/A")
        assertContains(noView, "depHash: N/A")
        assertContains(noView, "dependencyCount: N/A")
        assertContains(noView, "scopes: N/A")
        assertContains(noView, "currentDepHash: current-hash")
    }

    @Test
    fun syncMapsServerBusyAndAnalysisFailedToExactTwoLineErrors() = runTest {
        val root = tempDir.toAbsolutePath().normalize().toString()

        coEvery { viewService.sync(any(), any(), any()) } throws ServerBusyException()
        val busy = tools.executeSync(arguments(root))
        assertTrue(busy.isError == true)
        assertEquals(
            "Error: Server is busy preparing dependency sources for another operation; retry shortly.\n" +
                "Hint: ${ERROR_HINTS.getValue(ErrorCodes.SERVER_BUSY)}",
            busy.markdown(),
        )
        assertEquals(ErrorCodes.SERVER_BUSY, busy.structuredContent?.get("errorCode")?.jsonPrimitive?.content)
        assertFalse(busy.markdown().contains(root))

        coEvery { viewService.sync(any(), any(), any()) } throws ProjectAnalysisFailedException()
        val analysis = tools.executeSync(arguments(root))
        assertTrue(analysis.isError == true)
        assertEquals(
            "Error: Dependency analysis failed.\nHint: ${ERROR_HINTS.getValue(ErrorCodes.ANALYSIS_FAILED)}",
            analysis.markdown(),
        )
        assertEquals(ErrorCodes.ANALYSIS_FAILED, analysis.structuredContent?.get("errorCode")?.jsonPrimitive?.content)
        assertFalse(analysis.markdown().contains(root))
    }

    @Test
    fun checkToolMapsTypedFailuresAndRethrowsCancellation() = runTest {
        val root = tempDir.toAbsolutePath().normalize().toString()

        coEvery { viewService.check(any(), any()) } throws ProjectAnalysisException.RootNotFound()
        val notFound = tools.executeCheck(arguments(root))
        assertTrue(notFound.isError == true)
        assertEquals(
            "Error: projectRoot does not exist\nHint: ${ERROR_HINTS.getValue(ErrorCodes.PROJECT_ROOT_NOT_FOUND)}",
            notFound.markdown(),
        )
        assertEquals(
            ErrorCodes.PROJECT_ROOT_NOT_FOUND,
            notFound.structuredContent?.get("errorCode")?.jsonPrimitive?.content,
        )
        assertFalse(notFound.markdown().contains(root))

        coEvery { viewService.check(any(), any()) } throws CancellationException("cancelled-check")
        assertFailsWith<CancellationException> { tools.executeCheck(arguments(root)) }
    }

    @Test
    fun scopeMismatchHintUsesCaseSensitiveNaturalOrdering() = runTest {
        coEvery { viewService.check(any(), any()) } returns StalenessCheck(false, false, null, null, "hash", null)
        val markdown = tools.executeCheck(
            arguments(tempDir.toAbsolutePath().normalize().toString(), listOf("Z", "a", "b")),
        ).markdown()
        assertEquals(
            "Hint: No view synced for scopes [Z, a, b]; call sync_dependencies with the same scopes first.",
            markdown.lineSequence().last { it.isNotEmpty() },
        )
    }
    private fun arguments(projectRoot: String, scopes: List<String>? = null) = buildJsonObject {
        put("projectRoot", projectRoot)
        scopes?.let { values ->
            putJsonArray("scopes") { values.forEach { add(JsonPrimitive(it)) } }
        }
    }

    private fun io.modelcontextprotocol.kotlin.sdk.types.CallToolResult.markdown(): String =
        content.filterIsInstance<io.modelcontextprotocol.kotlin.sdk.types.TextContent>().joinToString("\n") { it.text }
}
