package dev.rnett.sources.mcp

import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.test.assertEquals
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
            "x".repeat(4097) to "Error: projectRoot exceeds 4096 characters",
            "relative/project" to "Error: projectRoot must be an absolute path",
            "\\\\server\\share" to "Error: projectRoot must be a local path (UNC paths are not supported)",
        )

        cases.forEach { (root, expected) ->
            val result = tools.executeSync(arguments(root))

            assertTrue(result.isError == true)
            assertEquals(expected, result.markdown())
            assertFalse(result.markdown().contains(root))
        }
        coVerify(exactly = 0) { viewService.sync(any(), any(), any()) }
    }

    @Test
    fun analyzerPreconditionFailuresRemainActionableAndPathFree() = runTest {
        val root = tempDir.toAbsolutePath().normalize().toString()
        val messages = listOf(
            "projectRoot does not exist",
            "projectRoot is not a directory",
            "projectRoot contains no supported projects",
        )

        messages.forEach { message ->
            coEvery { viewService.sync(any(), any(), any()) } throws ProjectAnalysisException(message)

            val result = tools.executeSync(arguments(root))

            assertTrue(result.isError == true)
            assertEquals("Error: $message", result.markdown())
            assertFalse(result.markdown().contains(root))
        }
    }

    @Test
    fun genericFailureIsSanitized() = runTest {
        val root = tempDir.toAbsolutePath().normalize().toString()
        coEvery { viewService.sync(any(), any(), any()) } throws IllegalStateException("failed at $root")

        val result = tools.executeSync(arguments(root))

        assertTrue(result.isError == true)
        assertEquals("Error: Internal error while syncing dependencies. Check server logs for details.", result.markdown())
        assertFalse(result.markdown().contains(root))
    }

    @Test
    fun cancellationPropagates() = runTest {
        coEvery { viewService.sync(any(), any(), any()) } throws CancellationException("cancelled")

        assertFailsWith<CancellationException> {
            tools.executeSync(arguments(tempDir.toAbsolutePath().normalize().toString()))
        }
    }

    private fun arguments(projectRoot: String) = buildJsonObject {
        put("projectRoot", projectRoot)
    }

    private fun io.modelcontextprotocol.kotlin.sdk.types.CallToolResult.markdown(): String =
        content.filterIsInstance<io.modelcontextprotocol.kotlin.sdk.types.TextContent>().joinToString("\n") { it.text }
}
