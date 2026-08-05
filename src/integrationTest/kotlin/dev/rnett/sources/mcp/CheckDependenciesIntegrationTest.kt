package dev.rnett.sources.mcp

import dev.rnett.sources.mcp.normalization.ExtractionFlatteningStep
import dev.rnett.sources.mcp.normalization.PipelineNormalizationService
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.IOException
import java.nio.file.Path
import java.time.Instant
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class CheckDependenciesIntegrationTest {

    @TempDir
    lateinit var tempDir: Path

    private fun buildService(testEnv: SourcesMcpEnvironment): SourcesViewService {
        val cacheService = DependencyCacheService(testEnv)
        return SourcesViewService(
            dependencyAnalyzer = DependencyAnalyzer(cacheService),
            downloader = DependencySourcesDownloader(
                env = testEnv,
                normalizationPipeline = PipelineNormalizationService(ExtractionFlatteningStep()),
            ),
            env = testEnv
        )
    }

    private fun writeManifest(
        env: SourcesMcpEnvironment,
        projectRoot: Path,
        viewName: String,
        sessionId: String,
        timestamp: String,
        scopes: Set<String>,
        depHash: String,
    ): Path {
        val viewsDir = env.viewsDir
        viewsDir.createDirectories()
        val viewDir = viewsDir.resolve(viewName)
        viewDir.createDirectories()
        val manifest = ViewManifest(
            sessionId = sessionId,
            timestamp = timestamp,
            projectRoot = projectRoot.toAbsolutePath().normalize().toString(),
            scopes = scopes,
            depHash = depHash,
            dependencies = emptyList(),
        )
        viewDir.resolve("manifest.json").writeText(
            Json { prettyPrint = true }.encodeToString(ViewManifest.serializer(), manifest)
        )
        return viewDir
    }

    @Test
    fun testCheckAfterSync() = runTest {
        val projectDir = tempDir.resolve("npm-project")
        createNpmProject(projectDir, "test-check", "lodash" to "4.17.21")

        val testEnv = SourcesMcpEnvironment(tempDir.resolve("sources-mcp-home"))
        val service = buildService(testEnv)

        service.sync(projectDir)

        val check = service.check(projectDir)

        assertTrue(check.viewExists)
        assertTrue(check.fresh)
        assertNotNull(check.age)
        assertNotNull(check.depHash)
        assertTrue(check.depHash == check.currentDepHash)
        assertNotNull(check.dependencyCount)
        assertTrue(check.dependencyCount!! > 0)
    }

    @Test
    fun testCheckAfterManipulation() = runTest {
        val projectDir = tempDir.resolve("npm-project-manipulated")
        createNpmProject(projectDir, "test-manipulate", "lodash" to "4.17.21")

        val testEnv = SourcesMcpEnvironment(tempDir.resolve("sources-mcp-home-manipulated"))
        val service = buildService(testEnv)

        service.sync(projectDir)

        projectDir.resolve("package.json").writeText(
            """
        {
          "name": "test-manipulate",
          "version": "1.0.0",
          "dependencies": {
            "lodash": "4.17.21",
            "chalk": "5.0.0"
          }
        }
            """.trimIndent()
        )

        val check = service.check(projectDir)

        assertTrue(check.viewExists)
        assertFalse(check.fresh)
        assertNotNull(check.depHash)
        assertNotEquals(check.depHash, check.currentDepHash)
        assertNotNull(check.dependencyCount)
        assertTrue(check.dependencyCount!! > 0)
    }

    // --- Scope-aware scenarios (T5.1) ---

    @Test
    fun testScopedCheckSelectsIdenticallyScopedViewNotAllScopes() = runTest {
        val projectDir = tempDir.resolve("npm-project-scoped")
        createNpmProject(projectDir, "test-scoped", "lodash" to "4.17.21")

        val testEnv = SourcesMcpEnvironment(tempDir.resolve("sources-mcp-home-scoped"))
        val service = buildService(testEnv)

        service.sync(projectDir, scopes = setOf("dependencies"))

        val scoped = service.check(projectDir, scopes = setOf("dependencies"))
        assertTrue(scoped.viewExists, "the identically-scoped view should be found")
        assertEquals(setOf("dependencies"), scoped.scopes)
        assertTrue(scoped.fresh)

        // The same check must NOT select the identically-scoped view when the scope set differs
        // (the all-scopes view was never created for this project).
        val unrelated = service.check(projectDir, scopes = setOf("devDependencies"))
        assertFalse(unrelated.viewExists, "a view synced under a different scope set must not be considered")
        assertEquals(emptySet<String>(), unrelated.scopes)
    }

    @Test
    fun testScopedCheckDoesNotMatchAllScopesView() = runTest {
        val projectDir = tempDir.resolve("npm-project-all-scopes")
        createNpmProject(projectDir, "test-all-scopes", "lodash" to "4.17.21")

        val testEnv = SourcesMcpEnvironment(tempDir.resolve("sources-mcp-home-all-scopes"))
        val service = buildService(testEnv)

        service.sync(projectDir)

        val staleness = service.check(projectDir, scopes = setOf("devDependencies"))

        assertFalse(staleness.viewExists, "an all-scopes view must not satisfy a scoped check")
        assertFalse(staleness.fresh)
    }

    @Test
    fun testNewerOnDiskGenerationBeatsOlderCachedViewForScopedCheck() = runTest {
        val projectDir = tempDir.resolve("npm-project-recency-scoped")
        createNpmProject(projectDir, "test-recency-scoped", "lodash" to "4.17.21")

        val testEnv = SourcesMcpEnvironment(tempDir.resolve("sources-mcp-home-recency-scoped"))
        val service = buildService(testEnv)

        // Sync populates the in-memory cache (and disk) with the older generation for this scope set.
        service.sync(projectDir, scopes = setOf("dependencies"))

        // A newer on-disk generation with the same scope set and a distinct depHash marker.
        writeManifest(
            env = testEnv,
            projectRoot = projectDir,
            viewName = "newer-disk-scoped",
            sessionId = "newer-disk-scoped-session",
            timestamp = Instant.now().plusSeconds(3600).toString(),
            scopes = setOf("dependencies"),
            depHash = "newer-disk-scoped-hash",
        )

        val staleness = service.check(projectDir, scopes = setOf("dependencies"))

        assertTrue(staleness.viewExists)
        assertEquals(setOf("dependencies"), staleness.scopes)
        // The newer on-disk generation must win over the older cached view.
        assertEquals("newer-disk-scoped-hash", staleness.depHash)
    }

    @Test
    fun testNewerOnDiskGenerationBeatsOlderCachedViewForEmptyScope() = runTest {
        val projectDir = tempDir.resolve("npm-project-recency-empty")
        createNpmProject(projectDir, "test-recency-empty", "lodash" to "4.17.21")

        val testEnv = SourcesMcpEnvironment(tempDir.resolve("sources-mcp-home-recency-empty"))
        val service = buildService(testEnv)

        // Sync populates the in-memory cache (and disk) with the older empty-scope generation.
        service.sync(projectDir)

        writeManifest(
            env = testEnv,
            projectRoot = projectDir,
            viewName = "newer-disk-empty",
            sessionId = "newer-disk-empty-session",
            timestamp = Instant.now().plusSeconds(3600).toString(),
            scopes = emptySet(),
            depHash = "newer-disk-empty-hash",
        )

        val staleness = service.check(projectDir)

        assertTrue(staleness.viewExists)
        assertEquals(emptySet<String>(), staleness.scopes)
        assertEquals("newer-disk-empty-hash", staleness.depHash)
    }

    // --- Cancellation paths (T5.1) ---

    @Test
    fun testCheckRethrowsCancellationFromHashComputation() = runTest {
        val projectDir = tempDir.resolve("npm-project-cancel")
        createNpmProject(projectDir, "test-cancel", "lodash" to "4.17.21")

        val testEnv = SourcesMcpEnvironment(tempDir.resolve("sources-mcp-home-cancel"))
        val analyzer = mockk<DependencyAnalyzer>()
        every { analyzer.computeDepHash(any<Path>()) } throws CancellationException("cancelled")
        val service = SourcesViewService(
            dependencyAnalyzer = analyzer,
            downloader = mockk(),
            env = testEnv
        )

        val failure = assertFailsWith<CancellationException> { service.check(projectDir) }
        assertEquals("cancelled", failure.message)
    }

    @Test
    fun testCheckReturnsEmptyHashResultOnOrdinaryHashFailure() = runTest {
        val projectDir = tempDir.resolve("npm-project-iofail")
        createNpmProject(projectDir, "test-iofail", "lodash" to "4.17.21")

        val testEnv = SourcesMcpEnvironment(tempDir.resolve("sources-mcp-home-iofail"))
        val analyzer = mockk<DependencyAnalyzer>()
        every { analyzer.computeDepHash(any<Path>()) } throws IOException("io failure")
        val service = SourcesViewService(
            dependencyAnalyzer = analyzer,
            downloader = mockk(),
            env = testEnv
        )

        val staleness = service.check(projectDir)

        assertFalse(staleness.viewExists)
        assertFalse(staleness.fresh)
        assertEquals("", staleness.currentDepHash)
        assertNull(staleness.depHash)
        assertNull(staleness.dependencyCount)
    }
}
