package dev.rnett.sources.mcp

import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.readText
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ReadSourcesToolsTest {
    @TempDir
    lateinit var tempDir: Path

    private val viewService = mockk<SourcesViewService>()
    private val tools = ReadSourcesTools(viewService)

    @Test
    fun cachedModeRendersApprovedFieldsAndOrdinalCoordinates() = runTest {
        val view = sessionView(
            coordinates = listOf("pkg:maven/z", "pkg:maven/A", "pkg:maven/a"),
            scopes = setOf(":app:implementation", "implementation"),
        )
        coEvery { viewService.sync(any(), any(), any()) } returns view

        val result = tools.execute(arguments(forceRefresh = false, scopes = listOf("implementation")))
        val markdown = result.markdown()

        assertFalse(result.isError == true)
        assertContains(markdown, "viewPath: ${view.sourcesDir}")
        assertContains(markdown, "sourcesRoot: ${view.sourcesDir}")
        assertFalse(markdown.lineSequence().any { it == "viewPath: ${view.baseDir}" || it == "sourcesRoot: ${view.baseDir}" })
        assertContains(markdown, "sessionId: session-1")
        assertContains(markdown, "createdAt: 2026-07-29T00:00:00Z")
        assertContains(markdown, "depHash: dep-hash")
        assertContains(markdown, "dependencyCount: 3")
        assertContains(markdown, "scopes: :app:implementation, implementation")
        assertContains(markdown, "Search/index is unavailable")
        assertEquals(
            listOf("- pkg:maven/A", "- pkg:maven/a", "- pkg:maven/z"),
            markdown.lineSequence().filter { it.startsWith("- ") }.toList(),
        )
        assertFalse(markdown.contains("fresh:"))
        assertFalse(markdown.contains("reused:"))
        coVerify(exactly = 1) {
            viewService.sync(tempDir.toAbsolutePath().normalize(), setOf("implementation"), SyncMode.CACHED)
        }
    }

    @Test
    fun fullRefreshRendersExactlyTwoHundredCoordinatesAndExactSuffix() = runTest {
        val coordinates = (0..200).map { "pkg:maven/example/lib-${it.toString().padStart(3, '0')}@1.0" }.reversed()
        coEvery { viewService.sync(any(), any(), any()) } returns sessionView(coordinates)

        val result = tools.execute(arguments(forceRefresh = true))
        val markdown = result.markdown()

        assertFalse(result.isError == true)
        assertEquals(200, markdown.lineSequence().count { it.startsWith("- ") })
        assertContains(markdown, "… (+1 more; use search tools to locate specific sources)")
        assertFalse(markdown.contains("REFRESH_ANALYSIS"))
        assertFalse(markdown.contains("REDOWNLOAD_SOURCES"))
        coVerify(exactly = 1) {
            viewService.sync(tempDir.toAbsolutePath().normalize(), emptySet(), SyncMode.FULL_REFRESH)
        }
    }

    @Test
    fun zeroDependenciesAndOmittedOrEmptyScopesSucceed() = runTest {
        coEvery { viewService.sync(any(), any(), any()) } returns sessionView(emptyList())

        val omitted = tools.execute(arguments())
        val empty = tools.execute(arguments(scopes = emptyList()))

        assertContains(omitted.markdown(), "dependencyCount: 0")
        assertContains(omitted.markdown(), "scopes: (all)")
        assertContains(omitted.markdown(), "No dependency sources available.")
        assertFalse(omitted.isError == true)
        assertFalse(empty.isError == true)
        coVerify(exactly = 2) {
            viewService.sync(tempDir.toAbsolutePath().normalize(), emptySet(), SyncMode.CACHED)
        }
    }

    @Test
    fun missingArgumentsAndBlankProjectRootAreDisjoint() = runTest {
        val noArguments = tools.execute(null)
        val blank = tools.execute(buildJsonObject { put("projectRoot", " ") })

        assertEquals(ErrorCodes.NO_ARGUMENTS, noArguments.structuredContent?.get("errorCode")?.jsonPrimitive?.content)
        assertEquals(ErrorCodes.PROJECT_ROOT_BLANK, blank.structuredContent?.get("errorCode")?.jsonPrimitive?.content)
        coVerify(exactly = 0) { viewService.sync(any(), any(), any()) }
    }

    @Test
    fun partialFailuresRenderAllReasonsWithoutBecomingAnError() = runTest {
        val failures = DependencyFailureReason.entries.map { reason ->
            FailedDependency("Maven:g:${reason.name}:1", reason)
        }
        coEvery { viewService.sync(any(), any(), any()) } returns sessionView(emptyList(), failedDependencies = failures)

        val result = tools.execute(arguments())

        assertFalse(result.isError == true)
        failures.forEach { failure ->
            assertContains(result.markdown(), "- ${failure.id} — ${dependencyFailureReasonPhrase(failure.reason)}")
        }
        assertEquals("success", result.structuredContent?.get("status")?.jsonPrimitive?.content)
    }

    @Test
    fun warningRendersAboveOutputAndIsThreadedToStructuredPayload() = runTest {
        val sanitized = "Gradle buildEnvironment timed out"
        val warning = "Warning: Gradle build dependencies unavailable (TIMEOUT): $sanitized"
        coEvery { viewService.sync(any(), any(), any()) } returns sessionView(emptyList(), warning = warning)

        val result = tools.execute(arguments())

        assertFalse(result.isError == true)
        val markdown = result.markdown()
        assertTrue(
            markdown.startsWith("$warning\n\n## Dependency Sources Ready"),
            "warning must render above the view output, got: $markdown",
        )
        // Gap 8: the rendered warning line carries the reason token and the sanitized message, path-free.
        assertTrue(markdown.contains("(TIMEOUT)"))
        assertTrue(markdown.contains(sanitized))
        assertFalse(
            markdown.lineSequence().first().contains(tempDir.toAbsolutePath().normalize().toString()),
            "warning line must not leak the project root path",
        )
        assertEquals("success", result.structuredContent?.get("status")?.jsonPrimitive?.content)
        assertEquals(warning, result.structuredContent?.get("warning")?.jsonPrimitive?.content)
    }

    @Test
    fun orderedProjectRootValidationRejectsBeforeServiceInvocation() = runTest {
        val cases = listOf(
            Triple("x".repeat(4097), "projectRoot exceeds 4096 characters", ErrorCodes.PROJECT_ROOT_TOO_LONG),
            Triple("relative/project", "projectRoot must be an absolute path", ErrorCodes.PROJECT_ROOT_NOT_ABSOLUTE),
            Triple(
                "\\\\server\\share",
                "projectRoot must be a local path (UNC paths are not supported)",
                ErrorCodes.PROJECT_ROOT_UNC_UNSUPPORTED,
            ),
            Triple(
                "//server/share",
                "projectRoot must be a local path (UNC paths are not supported)",
                ErrorCodes.PROJECT_ROOT_UNC_UNSUPPORTED,
            ),
        )

        cases.forEach { (projectRoot, message, code) ->
            val result = tools.execute(buildJsonObject { put("projectRoot", projectRoot) })
            assertTrue(result.isError == true)
            assertEquals("Error: $message\nHint: ${ERROR_HINTS.getValue(code)}", result.markdown())
            assertFalse(result.markdown().contains(projectRoot), "validation must not disclose the rejected path")
        }
        coVerify(exactly = 0) { viewService.sync(any(), any(), any()) }
    }

    @Test
    fun validLocalAbsoluteRootInvokesService() = runTest {
        coEvery { viewService.sync(any(), any(), any()) } returns sessionView(emptyList())

        val result = tools.execute(arguments())

        assertFalse(result.isError == true)
        coVerify(exactly = 1) {
            viewService.sync(tempDir.toAbsolutePath().normalize(), emptySet(), SyncMode.CACHED)
        }
    }

    @Test
    fun serviceFailureIsSanitizedAndCancellationPropagates() = runTest {
        val secretPath = tempDir.resolve("private-project").toString()
        coEvery { viewService.sync(any(), any(), any()) } throws IllegalStateException("failed at $secretPath")

        val failure = tools.execute(arguments())

        assertTrue(failure.isError == true)
        assertContains(failure.markdown(), "Error: Unable to prepare dependency sources.")
        assertContains(failure.markdown(), "Hint: ${ERROR_HINTS.getValue(ErrorCodes.INTERNAL_ERROR)}")
        assertFalse(failure.markdown().contains(secretPath))

        coEvery { viewService.sync(any(), any(), any()) } throws CancellationException("cancelled")
        assertFailsWith<CancellationException> { tools.execute(arguments()) }
    }

    @Test
    fun descriptionStatesTheScopeRuleAsLiteralText() {
        assertContains(READ_SOURCES_TOOL_DESCRIPTION, "depScope == userScope || depScope.endsWith(\":\$userScope\")")
        assertFalse(READ_SOURCES_TOOL_DESCRIPTION.contains("\${'"), "no unexpanded Kotlin template text")
    }

    @Test
    fun metadataAndSkillDiscloseTheSameMaterializingContract() {
        assertEquals(false, READ_SOURCES_TOOL_ANNOTATIONS.readOnlyHint)
        assertEquals(true, READ_SOURCES_TOOL_ANNOTATIONS.destructiveHint)
        assertEquals(false, READ_SOURCES_TOOL_ANNOTATIONS.idempotentHint)
        assertEquals(true, READ_SOURCES_TOOL_ANNOTATIONS.openWorldHint)
        listOf(
            "cache miss", "ORT analysis", "downloads sources to CAS", "session-view directories", "updates caches",
            "FULL_REFRESH", "re-analysis", "re-download", "new view generation", "failedDependencies", "Error/Hint",
            "errorCode", "metadata-only packages",
        ).forEach {
            assertContains(READ_SOURCES_TOOL_DESCRIPTION, it)
        }

        val source = Path.of("src/main/kotlin/dev/rnett/sources/mcp/ReadSourcesTools.kt").readText()
        assertFalse(source.contains("runBlocking"))
        assertFalse(source.contains("ProcessBuilder"))
        val skillPath = Path.of("src/main/skills/read-dependency-sources/SKILL.md")
        val skill = skillPath.readText()
        listOf(
            "readOnlyHint=false", "destructiveHint=true", "idempotentHint=false", "openWorldHint=true", "ORT analysis",
            "downloads sources to CAS", "FULL_REFRESH", "failedDependencies", "errorCode", "Metadata-only packages",
        ).forEach {
            assertContains(skill, it)
        }
        assertContains(Path.of("docs/tools/two-tool-workflow.md").readText(), skillPath.toString().replace('\\', '/'))
    }

    private fun arguments(
        forceRefresh: Boolean? = null,
        scopes: List<String>? = null,
    ) = buildJsonObject {
        put("projectRoot", tempDir.toAbsolutePath().normalize().toString())
        forceRefresh?.let { put("forceRefresh", it) }
        scopes?.let { values ->
            putJsonArray("scopes") {
                values.forEach { add(kotlinx.serialization.json.JsonPrimitive(it)) }
            }
        }
    }

    private fun sessionView(
        coordinates: List<String>,
        scopes: Set<String> = emptySet(),
        failedDependencies: List<FailedDependency> = emptyList(),
        warning: String? = null,
    ): SessionView {
        val baseDir = tempDir.resolve("view")
        return SessionView(
            sessionId = "session-1",
            baseDir = baseDir,
            sourcesDir = baseDir.resolve("sources"),
            manifest = ViewManifest(
                sessionId = "session-1",
                timestamp = "2026-07-29T00:00:00Z",
                projectRoot = tempDir.toString(),
                scopes = scopes,
                depHash = "dep-hash",
                dependencies = coordinates.mapIndexed { index, coordinate ->
                    ViewDependency(
                        id = coordinate,
                        casKey = "cas-$index",
                        ecosystem = "maven",
                        namespace = "example",
                        name = "lib-$index",
                        version = "1.0",
                    )
                },
                failedDependencies = failedDependencies,
            ),
            warning = warning,
        )
    }

    private fun io.modelcontextprotocol.kotlin.sdk.types.CallToolResult.markdown(): String =
        content.filterIsInstance<io.modelcontextprotocol.kotlin.sdk.types.TextContent>().joinToString("\n") { it.text }
}
