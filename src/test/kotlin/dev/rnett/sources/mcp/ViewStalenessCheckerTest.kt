package dev.rnett.sources.mcp

import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ViewStalenessCheckerTest {

    @TempDir
    lateinit var tempDir: Path

    private val json = Json { prettyPrint = true }
    private val isWindows: Boolean = System.getProperty("os.name").lowercase().contains("win")

    private fun makeChecker(depHash: String = "hash"): Pair<ViewStalenessChecker, DependencyAnalyzer> {
        val analyzer = mockk<DependencyAnalyzer> {
            every { computeDepHash(any<Path>()) } returns depHash
        }
        val env = SourcesMcpEnvironment(tempDir.resolve("env").also { it.createDirectories() })
        val checker = ViewStalenessChecker(
            dependencyAnalyzer = analyzer,
            env = env,
            scopeFilterService = ScopeFilterService(),
            viewCacheManager = ViewCacheManager(),
        )
        return checker to analyzer
    }

    private fun dep(id: String) = ViewDependency(
        id = id,
        casKey = "cas/$id",
        ecosystem = "Maven",
        namespace = "com.example",
        name = id,
        version = "1.0.0",
    )

    private fun writeManifest(
        viewsDir: Path,
        projectRoot: Path,
        viewName: String,
        sessionId: String,
        timestamp: String,
        scopes: Set<String>,
        depHash: String = "hash",
        dependencies: List<ViewDependency> = emptyList(),
    ): Path {
        viewsDir.createDirectories()
        val viewDir = viewsDir.resolve(viewName)
        viewDir.createDirectories()
        val manifest = ViewManifest(
            sessionId = sessionId,
            timestamp = timestamp,
            projectRoot = projectRoot.toAbsolutePath().normalize().toString(),
            scopes = scopes,
            depHash = depHash,
            dependencies = dependencies,
        )
        viewDir.resolve("manifest.json").writeText(json.encodeToString(ViewManifest.serializer(), manifest))
        return viewDir
    }

    @Test
    fun testManifestPathGuardRejectsUnsafePaths() {
        val env = SourcesMcpEnvironment(tempDir.resolve("env").also { it.createDirectories() })
        val checker = ViewStalenessChecker(
            dependencyAnalyzer = mockk(),
            env = env,
            scopeFilterService = ScopeFilterService(),
            viewCacheManager = ViewCacheManager(),
        )

        // UNC paths (both prefixes) are rejected regardless of platform.
        assertFalse(checker.validateManifestPath("\\\\server\\share\\path"), "UNC backslash prefix must be rejected")
        assertFalse(checker.validateManifestPath("//server/share/path"), "UNC forward-slash prefix must be rejected")

        // Overlong paths are rejected.
        val overlong = "C".repeat(4097)
        assertFalse(checker.validateManifestPath(overlong))

        // Relative paths are rejected; an absolute local path is accepted.
        assertFalse(checker.validateManifestPath("relative/path"))
        if (isWindows) {
            assertTrue(checker.validateManifestPath("C:\\absolute\\local\\path"))
            assertFalse(checker.validateManifestPath("/unix/absolute/path"), "Unix-style path must not pass on Windows")
        } else {
            assertTrue(checker.validateManifestPath("/unix/absolute/path"))
        }
    }

    @Test
    fun testCandidateCollapseUsesOnDiskAsAuthoritativeForSameSession() = runTest {
        val env = SourcesMcpEnvironment(tempDir.resolve("env").also { it.createDirectories() })
        val projectDir = tempDir.resolve("project").also { it.createDirectories() }
        val key = ViewCacheKey.create(projectDir, emptySet())

        // A cached view for session S with one dependency.
        val cachedBase = env.viewsDir.resolve("cached-s").also { it.createDirectories() }
        cachedBase.resolve("sources").createDirectories()
        val cachedView = SessionView(
            sessionId = "S",
            baseDir = cachedBase,
            sourcesDir = cachedBase.resolve("sources"),
            manifest = ViewManifest(
                sessionId = "S",
                timestamp = "2026-01-01T00:00:00Z",
                projectRoot = projectDir.toAbsolutePath().normalize().toString(),
                scopes = emptySet(),
                depHash = "hash-cache",
                dependencies = listOf(dep("cached-dep")),
            ),
        )
        env.viewsDir.createDirectories()
        val checkerWithCache = ViewStalenessChecker(
            dependencyAnalyzer = mockk { every { computeDepHash(any<Path>()) } returns "hash" },
            env = env,
            scopeFilterService = ScopeFilterService(),
            viewCacheManager = ViewCacheManager().also { it.putView(key, cachedView) },
        )

        // An on-disk manifest for the same session S with two dependencies (authoritative).
        writeManifest(
            viewsDir = env.viewsDir,
            projectRoot = projectDir,
            viewName = "disk-s",
            sessionId = "S",
            timestamp = "2026-01-01T00:00:00Z",
            scopes = emptySet(),
            depHash = "hash-disk",
            dependencies = listOf(dep("disk-dep-1"), dep("disk-dep-2")),
        )

        val result = checkerWithCache.check(projectDir)

        assertTrue(result.viewExists)
        assertEquals(2, result.dependencyCount, "Cached and on-disk candidates share session S; on-disk (disk) must win")
        assertEquals("hash-disk", result.depHash)
    }

    @Test
    fun testDeterministicWinnerIsGreatestTimestampThenSessionId() = runTest {
        val (checker, _) = makeChecker("hash")
        val env = SourcesMcpEnvironment(tempDir.resolve("env").also { it.createDirectories() })
        val projectDir = tempDir.resolve("project").also { it.createDirectories() }

        writeManifest(env.viewsDir, projectDir, "older", "session-old", "2026-01-01T00:00:00Z", emptySet(), "hash-old")
        writeManifest(
            env.viewsDir, projectDir, "newer", "session-new", "2026-06-01T00:00:00Z",
            emptySet(), "hash-new",
            dependencies = listOf(dep("winner-dep")),
        )

        val result = checker.check(projectDir)

        // Winner is the greatest parsed timestamp; here the newer manifest must win deterministically.
        assertTrue(result.viewExists)
        assertEquals("hash-new", result.depHash, "Later timestamp must win deterministically")
    }

    @Test
    fun testHashFailureReturnsEmptyResult() = runTest {
        val analyzer = mockk<DependencyAnalyzer> {
            every { computeDepHash(any<Path>()) } throws RuntimeException("hash boom")
        }
        val env = SourcesMcpEnvironment(tempDir.resolve("env").also { it.createDirectories() })
        val checker = ViewStalenessChecker(
            dependencyAnalyzer = analyzer,
            env = env,
            scopeFilterService = ScopeFilterService(),
            viewCacheManager = ViewCacheManager(),
        )
        val projectDir = tempDir.resolve("project").also { it.createDirectories() }

        val result = checker.check(projectDir)

        assertFalse(result.viewExists)
        assertEquals("", result.currentDepHash, "Ordinary hash failure yields the empty-hash non-error result")
    }

    @Test
    fun testCancellationFromHashIsRethrown() = runTest {
        val analyzer = mockk<DependencyAnalyzer> {
            every { computeDepHash(any<Path>()) } throws CancellationException("test-cancel")
        }
        val env = SourcesMcpEnvironment(tempDir.resolve("env").also { it.createDirectories() })
        val checker = ViewStalenessChecker(
            dependencyAnalyzer = analyzer,
            env = env,
            scopeFilterService = ScopeFilterService(),
            viewCacheManager = ViewCacheManager(),
        )
        val projectDir = tempDir.resolve("project").also { it.createDirectories() }

        assertFailsWith<CancellationException> { checker.check(projectDir) }
    }

    @Test
    fun testCheckInvokesComputeDepHashExactlyOnce() = runTest {
        val (checker, analyzer) = makeChecker("hash")
        val env = SourcesMcpEnvironment(tempDir.resolve("env").also { it.createDirectories() })
        val projectDir = tempDir.resolve("project").also { it.createDirectories() }

        writeManifest(env.viewsDir, projectDir, "v1", "session-v1", "2026-06-01T00:00:00Z", emptySet(), "hash")

        checker.check(projectDir)

        verify(exactly = 1) { analyzer.computeDepHash(any<Path>()) }
    }
}
