package dev.rnett.sources.mcp

import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.verify
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield

import org.ossreviewtoolkit.analyzer.Analyzer
import org.ossreviewtoolkit.downloader.DownloadException
import org.ossreviewtoolkit.model.config.AnalyzerConfiguration
import kotlin.test.assertNull
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.ossreviewtoolkit.model.AnalyzerResult
import org.ossreviewtoolkit.model.DependencyGraph
import org.ossreviewtoolkit.model.DependencyGraphNode
import org.ossreviewtoolkit.model.Identifier
import org.ossreviewtoolkit.model.Package
import org.ossreviewtoolkit.model.PackageLinkage
import org.ossreviewtoolkit.model.RemoteArtifact
import org.ossreviewtoolkit.model.RootDependencyIndex
import org.ossreviewtoolkit.model.VcsInfo
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.io.path.createDirectories
import kotlin.io.path.deleteRecursively
import kotlin.io.path.exists
import kotlin.io.path.isDirectory
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertFailsWith
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.time.Duration.Companion.milliseconds
@OptIn(kotlin.io.path.ExperimentalPathApi::class)
class SourcesViewServiceTest {

    @TempDir
    lateinit var tempDir: Path

    @TempDir
    lateinit var testHomeDir: Path

    private lateinit var env: SourcesMcpEnvironment
    private lateinit var analyzer: DependencyAnalyzer
    private lateinit var downloader: DependencySourcesDownloader
    private lateinit var service: SourcesViewService

    @BeforeEach
    fun setup() {
        env = SourcesMcpEnvironment(testHomeDir)
        analyzer = mockk()
        downloader = mockk()
        service = SourcesViewService(
            dependencyAnalyzer = analyzer,
            downloader = downloader,
            env = env,
        )
    }

    private fun makePkgId(name: String, namespace: String = "com.example", version: String = "1.0.0") =
        Identifier("Maven", namespace, name, version)

    private fun makePkg(id: Identifier) = Package(
        id = id,
        declaredLicenses = emptySet(),
        description = "Test package",
        homepageUrl = "https://example.com",
        binaryArtifact = RemoteArtifact.EMPTY,
        sourceArtifact = RemoteArtifact.EMPTY,
        vcs = VcsInfo.EMPTY,
    )

    private fun makeAnalyzerResult(vararg pkgScopePairs: Pair<Package, Set<String>>): AnalyzerResult {
        val pkgs = pkgScopePairs.map { it.first }
        val pkgIds = pkgs.map { it.id }
        val nodes = pkgIds.mapIndexed { i, _ -> DependencyGraphNode(pkg = i, fragment = 0) }
        val dummyProjectId = Identifier("Maven", "com", "root", "1.0")
        val scopeMap = mutableMapOf<String, MutableList<RootDependencyIndex>>()
        pkgScopePairs.forEachIndexed { i, (_, scopes) ->
            scopes.forEach { scope ->
                val qualified = DependencyGraph.qualifyScope(dummyProjectId, scope)
                scopeMap.getOrPut(qualified) { mutableListOf() } += RootDependencyIndex(root = i, fragment = 0)
            }
        }
        val graph = DependencyGraph(packages = pkgIds, scopes = scopeMap, nodes = nodes, edges = emptySet())
        return AnalyzerResult(
            projects = emptySet(),
            packages = pkgs.toSet(),
            dependencyGraphs = mapOf("Maven" to graph),
        )
    }

    // --- Shared test helper (Step 16) ---
    private fun setupSyncScenario(
        pkgName: String,
        vararg scopes: String = arrayOf("compile"),
        namespace: String = "com.example",
        version: String = "1.0.0",
    ): Pair<Package, String> {
        val pkgId = makePkgId(pkgName, namespace, version)
        val pkg = makePkg(pkgId)
        val result = makeAnalyzerResult(pkg to scopes.toSet())

        // Create ManagedFileInfo mock used by computeDepHash.
        val mockMf = mockk<Analyzer.ManagedFileInfo>()
        every { mockMf.managedFiles } returns emptyMap()
        val analyzeResult = AnalyzeResult(result, mockMf)

        // Sync uses two-arg form; check uses single-arg form.
        every { analyzer.analyzeDependencies(any(), any(), any(), any(), any()) } returns analyzeResult
        every { analyzer.computeDepHash(any<Path>(), any()) } returns "hash-${pkgName}"

        val casKey = "hash-${pkgName}"
        val casDir = env.casDir.resolve(casKey).also { it.createDirectories() }
        casDir.resolve("File.kt").writeText(pkgName)
        coEvery { downloader.downloadSources(pkg, forceRedownload = any()) } returns casDir
        return pkg to casKey
    }

    @Test
    fun testUuidKeyedViewDirectoryCreation() = runTest {
        setupSyncScenario("test-lib")
        val view = service.sync(tempDir)

        assertNotNull(view)
        assertTrue(view.sessionId.isNotEmpty())
        assertTrue(view.baseDir.startsWith(env.viewsDir))
        assertTrue(view.baseDir.exists())
        assertTrue(view.sourcesDir.exists())
        assertTrue(view.baseDir.resolve("manifest.json").exists())
        assertEquals(view.sessionId, view.manifest.sessionId)
        assertEquals(1, view.manifest.dependencies.size)
        assertEquals("Maven:com.example:test-lib:1.0.0", view.manifest.dependencies[0].id)
    }

    @Test
    fun testInMemoryViewCaching() = runTest {
        setupSyncScenario("cached-lib")
        val view1 = service.sync(tempDir)
        val view2 = service.sync(tempDir)

        assertEquals(view1.sessionId, view2.sessionId)
        assertEquals(view1.baseDir, view2.baseDir)
        verify(exactly = 1) { analyzer.analyzeDependencies(any(), any(), any(), any(), any()) }
    }

    @Test
    fun testSymlinkOrJunctionCreation() = runTest {
        setupSyncScenario("linked-lib")
        val view = service.sync(tempDir)

        val linkPath = view.sourcesDir.resolve("Maven/com.example/linked-lib/1.0.0")
        assertTrue(linkPath.exists(), "Link directory should exist at $linkPath")
        assertTrue(linkPath.resolve("File.kt").exists(), "Linked source file should be accessible")
        assertEquals("linked-lib", linkPath.resolve("File.kt").readText())
    }

    @Test
    fun testFreshModeEvictsCacheAndReanalyzes() = runTest {
        setupSyncScenario("fresh-lib")
        val view1 = service.sync(tempDir)

        // Compute pre-change hash
        val hashBefore = view1.manifest.depHash
        tempDir.resolve("build.gradle.kts").writeText("""plugins { id("java") }""")
        every { analyzer.computeDepHash(tempDir, any()) } returns "hash-after-change"
        val hashAfter = service.check(tempDir).currentDepHash

        val view2 = service.sync(tempDir, mode = SyncMode.REFRESH_ANALYSIS)

        verify(exactly = 2) { analyzer.analyzeDependencies(any(), any(), any(), any(), any()) }
        coVerify(exactly = 2) { downloader.downloadSources(any(), forceRedownload = any()) }
        assertTrue(view2.manifest.depHash != view1.manifest.depHash, "fresh sync should produce different depHash when dependency files change")
        assertEquals(view2.manifest.depHash, hashAfter, "New view's depHash should match current file state")
    }

    @Test
    fun testRedownloadModeReDownloads() = runTest {
        setupSyncScenario("redownload-lib")
        service.sync(tempDir)
        service.sync(tempDir, mode = SyncMode.REDOWNLOAD_SOURCES)

        // REDOWNLOAD_SOURCES reuses cached analysis (second call with force=false hits cache)
        // but forces re-download of all sources.
        verify(exactly = 2) { analyzer.analyzeDependencies(any(), any(), any(), any(), any()) }
        coVerify(exactly = 2) { downloader.downloadSources(any(), forceRedownload = any()) }
    }

    @Test
    fun testModeFullRefreshReAnalyzesAndReDownloads() = runTest {
        setupSyncScenario("full-refresh-lib")
        service.sync(tempDir)
        service.sync(tempDir, mode = SyncMode.FULL_REFRESH)

        verify(exactly = 2) { analyzer.analyzeDependencies(any(), any(), any(), any(), any()) }
        coVerify(exactly = 2) { downloader.downloadSources(any(), forceRedownload = any()) }
    }

    @Test
    fun testCheckFreshView() = runTest {
        setupSyncScenario("check-fresh-lib")
        service.sync(tempDir)
        val staleness = service.check(tempDir)

        assertTrue(staleness.viewExists)
        assertTrue(staleness.fresh)
        assertEquals(1, staleness.dependencyCount)
    }

    @Test
    fun testCheckStaleView() = runTest {
        setupSyncScenario("check-stale-lib")
        service.sync(tempDir)

        tempDir.resolve("build.gradle.kts").writeText("""plugins { id("java") }""")
        every { analyzer.computeDepHash(tempDir) } returns "hash-different"

        val staleness = service.check(tempDir)

        assertTrue(staleness.viewExists)
        assertFalse(staleness.fresh)
        assertEquals(1, staleness.dependencyCount)
    }

    @Test
    fun testCheckNoView() = runTest {
        every { analyzer.computeDepHash(tempDir) } returns "hash-no-view"
        val staleness = service.check(tempDir)

        assertFalse(staleness.viewExists)
        assertFalse(staleness.fresh)
    }

    @Test
    fun testCheckViewOnDiskButNotInMemoryCache() = runTest {
        setupSyncScenario("disk-only-lib")
        service.sync(tempDir)
        service.evictView(tempDir)

        val staleness = service.check(tempDir)

        assertTrue(staleness.viewExists, "View should be found on disk despite in-memory eviction")
        assertTrue(staleness.fresh, "View should be fresh since depHash matches")
    }

    @Test
    fun testSyncWithSpecificScopes() = runTest {
        val exactPkg = makePkg(makePkgId("exact-implementation-lib"))
        val qualifiedPkg = makePkg(makePkgId("qualified-implementation-lib"))
        val testPkg = makePkg(makePkgId("test-implementation-lib"))
        val apiPkg = makePkg(makePkgId("api-lib"))
        val mockMf = mockk<Analyzer.ManagedFileInfo>()
        every { mockMf.managedFiles } returns emptyMap()
        val result = makeAnalyzerResult(
            exactPkg to setOf("implementation"),
            qualifiedPkg to setOf(":app:implementation"),
            testPkg to setOf(":app:testImplementation"),
            apiPkg to setOf(":app:api"),
        )
        every { analyzer.analyzeDependencies(any(), any(), any(), any(), any()) } returns AnalyzeResult(result, mockMf)
        every { analyzer.computeDepHash(tempDir, any()) } returns "hash-scope"
        val casDir = env.casDir.resolve("scope-hash").also { it.createDirectories() }
        casDir.resolve("File.kt").writeText("scope")
        coEvery { downloader.downloadSources(any()) } returns casDir

        val view = service.sync(tempDir, scopes = setOf("implementation"))

        assertEquals(
            setOf(exactPkg.id.toCoordinates(), qualifiedPkg.id.toCoordinates()),
            view.manifest.dependencies.map { it.id }.toSet(),
        )
    }

    @Test
    fun testSyncWithEmptyScopesReturnsAllDependencies() = runTest {
        val compilePkg = makePkg(makePkgId("all-compile-lib"))
        val testPkg = makePkg(makePkgId("all-test-lib"))
        val mockMf = mockk<Analyzer.ManagedFileInfo>()
        every { mockMf.managedFiles } returns emptyMap()
        val result = makeAnalyzerResult(
            compilePkg to setOf("compile"),
            testPkg to setOf("test"),
        )
        every { analyzer.analyzeDependencies(any(), any(), any(), any(), any()) } returns AnalyzeResult(result, mockMf)
        every { analyzer.computeDepHash(tempDir, any()) } returns "hash-all"
        val casDir = env.casDir.resolve("all-scopes-hash").also { it.createDirectories() }
        casDir.resolve("File.kt").writeText("all")
        coEvery { downloader.downloadSources(any()) } returns casDir

        val view = service.sync(tempDir, scopes = emptySet())

        assertEquals(2, view.manifest.dependencies.size)
        val depIds = view.manifest.dependencies.map { it.id }.toSet()
        assertTrue(compilePkg.id.toCoordinates() in depIds)
        assertTrue(testPkg.id.toCoordinates() in depIds)
    }

    @Test
    fun testSyncWithUnknownScopeNamesReturnsEmpty() = runTest {
        val pkg = makePkg(makePkgId("known-lib"))
        val mockMf = mockk<Analyzer.ManagedFileInfo>()
        every { mockMf.managedFiles } returns emptyMap()
        val result = makeAnalyzerResult(pkg to setOf("compile"))
        every { analyzer.analyzeDependencies(any(), any(), any(), any(), any()) } returns AnalyzeResult(result, mockMf)
        every { analyzer.computeDepHash(tempDir, any()) } returns "hash-unknown"
        val casDir = env.casDir.resolve("unknown-scope-hash").also { it.createDirectories() }
        casDir.resolve("File.kt").writeText("unknown")
        coEvery { downloader.downloadSources(any()) } returns casDir

        val view = service.sync(tempDir, scopes = setOf("nonexistent"))

        assertEquals(0, view.manifest.dependencies.size)
    }

    @Test
    fun testSyncWithEmptyAnalyzerResult() = runTest {
        val mockMf = mockk<Analyzer.ManagedFileInfo>()
        every { mockMf.managedFiles } returns emptyMap()
        val result = AnalyzerResult.EMPTY
        every { analyzer.analyzeDependencies(any(), any(), any(), any(), any()) } returns AnalyzeResult(result, mockMf)
        every { analyzer.computeDepHash(tempDir, any()) } returns "hash-empty-result"

        val view = service.sync(tempDir)

        assertEquals(0, view.manifest.dependencies.size)
    }

    @Test
    fun testDependencyInMultipleScopesIncludedOnce() = runTest {
        setupSyncScenario("multi-scope-lib", scopes = *arrayOf("compile", "runtime"))

        val view = service.sync(tempDir, scopes = setOf("compile", "runtime"))

        assertEquals(1, view.manifest.dependencies.size)
    }

    @Test
    fun testMissingCasEntrySkipsDependency() = runTest {
        val okPkg = makePkg(makePkgId("ok-lib"))
        val failPkg = makePkg(makePkgId("fail-lib"))
        val mockMf = mockk<Analyzer.ManagedFileInfo>()
        every { mockMf.managedFiles } returns emptyMap()
        val result = makeAnalyzerResult(
            okPkg to setOf("compile"),
            failPkg to setOf("compile"),
        )
        every { analyzer.analyzeDependencies(any(), any(), any(), any(), any()) } returns AnalyzeResult(result, mockMf)
        every { analyzer.computeDepHash(tempDir, any()) } returns "hash-skip"

        val casDir = env.casDir.resolve("skip-hash").also { it.createDirectories() }
        casDir.resolve("File.kt").writeText("ok")
        coEvery { downloader.downloadSources(okPkg) } returns casDir
        coEvery { downloader.downloadSources(failPkg) } throws RuntimeException("CAS entry missing")

        val view = service.sync(tempDir)

        assertEquals(1, view.manifest.dependencies.size)
        assertEquals(okPkg.id.toCoordinates(), view.manifest.dependencies[0].id)
    }

    @Test
    fun testRejectsUnsafeCharactersInDependencyName() = runTest {
        val pkgId = makePkgId("test&cmd")
        val pkg = makePkg(pkgId)
        val mockMf = mockk<Analyzer.ManagedFileInfo>()
        every { mockMf.managedFiles } returns emptyMap()
        val result = makeAnalyzerResult(pkg to setOf("compile"))
        every { analyzer.analyzeDependencies(any(), any(), any(), any(), any()) } returns AnalyzeResult(result, mockMf)
        every { analyzer.computeDepHash(tempDir, any()) } returns "hash-unsafe"
        val casDir = env.casDir.resolve("unsafe-hash").also { it.createDirectories() }
        casDir.resolve("File.kt").writeText("unsafe")
        coEvery { downloader.downloadSources(pkg, forceRedownload = any()) } returns casDir

        val exception = assertFailsWith<IllegalArgumentException> {
            service.sync(tempDir)
        }
        assertTrue(exception.message?.contains("unsafe characters") == true)
    }

    @Test
    fun testRejectsPathTraversalInDependencyName() = runTest {
        val pkgId = Identifier("..", "escape", "test", "1.0")
        val pkg = makePkg(pkgId)
        val mockMf = mockk<Analyzer.ManagedFileInfo>()
        every { mockMf.managedFiles } returns emptyMap()
        val result = makeAnalyzerResult(pkg to setOf("compile"))
        every { analyzer.analyzeDependencies(any(), any(), any(), any(), any()) } returns AnalyzeResult(result, mockMf)
        every { analyzer.computeDepHash(tempDir, any()) } returns "hash-traversal"
        val casDir = env.casDir.resolve("traversal-hash").also { it.createDirectories() }
        casDir.resolve("File.kt").writeText("traversal")
        coEvery { downloader.downloadSources(pkg, forceRedownload = any()) } returns casDir


        val exception = assertFailsWith<IllegalArgumentException> {
            service.sync(tempDir)
        }
        assertTrue(exception.message?.contains("escapes sources directory") == true)
    }

    @Test
    fun testRejectsPathSeparatorInDependencyName() = runTest {
        val pkgId = makePkgId("sub//dir")
        val pkg = makePkg(pkgId)
        val mockMf = mockk<Analyzer.ManagedFileInfo>()
        every { mockMf.managedFiles } returns emptyMap()
        val result = makeAnalyzerResult(pkg to setOf("compile"))
        every { analyzer.analyzeDependencies(any(), any(), any(), any(), any()) } returns AnalyzeResult(result, mockMf)
        every { analyzer.computeDepHash(tempDir, any()) } returns "hash-separator"
        val casDir = env.casDir.resolve("separator-hash").also { it.createDirectories() }
        casDir.resolve("File.kt").writeText("separator")
        coEvery { downloader.downloadSources(pkg, forceRedownload = any()) } returns casDir

        val exception = assertFailsWith<IllegalArgumentException> {
            service.sync(tempDir)
        }
        assertTrue(exception.message?.contains("path separator") == true)
    }

    @Test
    fun testCheckNonExistentProjectRoot() = runTest {
        every { analyzer.computeDepHash(Path.of("/nonexistent/root/path")) } returns "hash-nonexistent"
        val staleness = service.check(Path.of("/nonexistent/root/path"))
        assertFalse(staleness.viewExists, "viewExists should be false")
        assertFalse(staleness.fresh, "fresh should be false")
    }

    @Test
    fun testGetViewReturnsNullAfterDirectoryDeleted() = runTest {
        setupSyncScenario("deleted-dir-lib")
        service.sync(tempDir)

        // Delete the view directory on disk
        val viewDir = service.getView(tempDir)!!.baseDir
        viewDir.deleteRecursively()

        // getView should return null after directory is deleted
        val result2 = service.getView(tempDir)
        assertEquals(null, result2)
    }

    @Test
    fun testSyncCleansUpOnAnalysisFailure() = runTest {
        setupSyncScenario("cleanup-fail-lib")
        service.sync(tempDir)

        // Now force refresh so we get past the early return, then throw
        val exception = RuntimeException("Simulated ORT analysis failure")
        every { analyzer.analyzeDependencies(any(), any(), true, any(), any()) } throws exception

        assertFailsWith<RuntimeException> {
            service.sync(tempDir, mode = SyncMode.REFRESH_ANALYSIS)
        }

        // Verify no orphaned directories remain beyond the original successful view
        val viewsDir = env.viewsDir
        if (viewsDir.exists() && viewsDir.isDirectory()) {
            val remainingDirs = Files.list(viewsDir).use { stream ->
                stream.filter { it.isDirectory() && it.fileName.toString() != "lost+found" }.toList()
            }
            assertEquals(1, remainingDirs.size, "Only the successful sync's view dir should remain")
        }
    }

    // --- getView() tests ---

    @Test
    fun testGetViewReturnsNullWhenNoViewSynced() {
        val view = service.getView(tempDir)
        assertEquals(null, view)
    }

    @Test
    fun testGetViewReturnsSessionViewAfterSync() = runTest {
        setupSyncScenario("getview-lib")
        val synced = service.sync(tempDir)
        val view = service.getView(tempDir)

        assertNotNull(view)
        assertEquals(synced.sessionId, view.sessionId)
        assertTrue(view.sourcesDir.exists())
    }

    @Test
    fun testGetViewWithDifferentScopesReturnsNull() = runTest {
        setupSyncScenario("scope-mismatch-lib")
        service.sync(tempDir) // empty scopes = all
        val view = service.getView(tempDir, setOf("compile"))

        assertEquals(null, view)
    }

    @Test
    fun testGetViewReturnsNullAfterEvictView() = runTest {
        setupSyncScenario("evictview-lib")
        service.sync(tempDir)
        service.evictView(tempDir)
        val view = service.getView(tempDir)

        assertEquals(null, view)
    }

    // --- Spec coverage tests (Step 12 / Finding 14) ---

    @Test
    fun testModeFullRefresh() = runTest {
        setupSyncScenario("full-refresh-lib")
        service.sync(tempDir, mode = SyncMode.FULL_REFRESH)

        verify(exactly = 1) { analyzer.analyzeDependencies(any(), any(), true, any(), any()) }
        coVerify(exactly = 1) { downloader.downloadSources(any(), forceRedownload = true) }
    }

    @Test
    fun testModeRefreshAnalysisWhenCacheMissing() = runTest {
        setupSyncScenario("cache-miss-lib")
        val view = service.sync(tempDir, mode = SyncMode.REFRESH_ANALYSIS)

        assertNotNull(view)
        verify(exactly = 1) { analyzer.analyzeDependencies(any(), any(), true, any(), any()) }
    }

    @Test
    fun testCheckReturnsNoViewWhenNoPriorSync() = runTest {
        every { analyzer.computeDepHash(tempDir) } returns "hash-no-cache"
        val staleness = service.check(tempDir)

        assertFalse(staleness.viewExists)
        assertTrue(staleness.currentDepHash.isNotEmpty())
    }

    @Test
    fun testCheckReturnsStaleWhenViewExistsButAnalysisCacheMissing() = runTest {
        setupSyncScenario("cache-missing-lib")
        val synced = service.sync(tempDir)
        service.evictView(tempDir)

        // Simulate analysis cache being deleted by returning a different hash
        every { analyzer.computeDepHash(tempDir) } returns "hash-different-from-stored"

        val staleness = service.check(tempDir)

        assertTrue(staleness.viewExists, "View should be found on disk")
        assertFalse(staleness.fresh, "View should be stale since depHash does not match")
        assertEquals(synced.manifest.depHash, staleness.depHash)
        assertEquals("hash-different-from-stored", staleness.currentDepHash)
    }

    // --- Scope-aware check tests (T2.5) ---

    private fun writeManifest(
        viewName: String,
        sessionId: String,
        timestamp: String,
        scopes: Set<String>,
        depHash: String = "hash",
    ): Path {
        val viewsDir = env.viewsDir
        viewsDir.createDirectories()
        val viewDir = viewsDir.resolve(viewName)
        viewDir.createDirectories()
        val manifest = ViewManifest(
            sessionId = sessionId,
            timestamp = timestamp,
            projectRoot = tempDir.toAbsolutePath().normalize().toString(),
            scopes = scopes,
            depHash = depHash,
            dependencies = emptyList(),
        )
        val manifestJson = Json { prettyPrint = true }.encodeToString(ViewManifest.serializer(), manifest)
        viewDir.resolve("manifest.json").writeText(manifestJson)
        return viewDir
    }

    @Test
    fun testScopedCheckSelectsIdenticallyScopedViewNotAllScopes() = runTest {
        every { analyzer.computeDepHash(tempDir) } returns "hash-scoped"

        writeManifest("all-scopes", "session-all", Instant.now().toString(), emptySet(), "hash-scoped")
        writeManifest("dev-scoped", "session-dev", Instant.now().toString(), setOf("devDependencies"), "hash-scoped")

        val staleness = service.check(tempDir, scopes = setOf("devDependencies"))

        assertTrue(staleness.viewExists)
        assertEquals(setOf("devDependencies"), staleness.scopes)
    }

    @Test
    fun testOnlyAllScopesViewExistsReturnsNoViewForScopedCheck() = runTest {
        every { analyzer.computeDepHash(tempDir) } returns "hash-scoped"

        writeManifest("all-scopes", "session-all", Instant.now().toString(), emptySet(), "hash-scoped")

        val staleness = service.check(tempDir, scopes = setOf("devDependencies"))

        assertFalse(staleness.viewExists)
        assertEquals(emptySet<String>(), staleness.scopes)
    }

    @Test
    fun testScopeSetIdentityIsOrderInsensitiveAndCaseSensitive() = runTest {
        every { analyzer.computeDepHash(tempDir) } returns "hash-scope-order"

        writeManifest("view-ab", "session-ab", Instant.now().toString(), setOf("a", "b"), "hash-scope-order")

        val orderInsensitive = service.check(tempDir, scopes = setOf("b", "a"))
        assertTrue(orderInsensitive.viewExists, "['b','a'] should match a view synced ['a','b']")

        val caseSensitive = service.check(tempDir, scopes = setOf("A", "b"))
        assertFalse(caseSensitive.viewExists, "['A','b'] should NOT match a view synced ['a','b']")
    }

    @Test
    fun testNewerOnDiskGenerationBeatsOlderCachedViewForSameScopeSet() = runTest {
        setupSyncScenario("newer-disk-scoped")
        service.sync(tempDir, scopes = setOf("devDependencies"))
        // Sync populated the cache (and disk) with the "old" generation for these scopes.

        // Add a newer on-disk generation with a different sessionId and same scope set. Its depHash marker
        // distinguishes it from the cached generation so we can assert it won.
        writeManifest(
            viewName = "newer-disk-gen",
            sessionId = "session-newer",
            timestamp = Instant.now().toString(),
            scopes = setOf("devDependencies"),
            depHash = "hash-newer-disk-scoped-disk",
        )

        val staleness = service.check(tempDir, scopes = setOf("devDependencies"))

        assertTrue(staleness.viewExists)
        assertEquals(setOf("devDependencies"), staleness.scopes)
        // The on-disk generation must not be shadowed by the older cached view.
        assertEquals("hash-newer-disk-scoped-disk", staleness.depHash)
    }

    @Test
    fun testNewerOnDiskGenerationBeatsOlderCachedViewForEmptyScope() = runTest {
        setupSyncScenario("newer-disk-empty")
        service.sync(tempDir)
        // Sync populated the cache (and disk) with the "old" empty-scope generation.

        // Add a newer on-disk generation with a distinct depHash marker and strictly newer timestamp.
        writeManifest(
            viewName = "newer-disk-empty-gen",
            sessionId = "session-newer-empty",
            timestamp = Instant.now().plusSeconds(3600).toString(),
            scopes = emptySet(),
            depHash = "hash-newer-disk-empty-disk",
        )

        val staleness = service.check(tempDir)

        assertTrue(staleness.viewExists)
        assertEquals(emptySet<String>(), staleness.scopes)
        // The newer on-disk generation must win over the older cached view for empty-scope lookups too.
        assertEquals("hash-newer-disk-empty-disk", staleness.depHash)
    }

    @Test
    fun testMultipleSameScopeOnDiskGenerationsGreatestParsedTimestampWins() = runTest {
        every { analyzer.computeDepHash(tempDir) } returns "hash-gen"

        writeManifest("gen-old", "session-old", "2026-01-01T00:00:00Z", setOf("compile"), "hash-old")
        writeManifest("gen-mid", "session-mid", "2026-06-01T00:00:00Z", setOf("compile"), "hash-mid")
        writeManifest("gen-new", "session-new", "2026-12-01T00:00:00Z", setOf("compile"), "hash-new")

        val staleness = service.check(tempDir, scopes = setOf("compile"))

        assertTrue(staleness.viewExists)
        // The greatest parsed timestamp (gen-new) wins, identified via its distinct depHash.
        assertEquals("hash-new", staleness.depHash)
    }

    @Test
    fun testEqualTimestampsBreakTieByLexicographicallyGreaterSessionId() = runTest {
        every { analyzer.computeDepHash(tempDir) } returns "hash-tie"

        val tieTimestamp = "2026-08-03T00:00:00Z"
        writeManifest("tie-a", "session-a", tieTimestamp, setOf("compile"), "hash-a")
        writeManifest("tie-z", "session-z", tieTimestamp, setOf("compile"), "hash-z")

        val first = service.check(tempDir, scopes = setOf("compile"))
        val second = service.check(tempDir, scopes = setOf("compile"))

        // Identical timestamps: the lexicographically greater sessionId ("session-z") wins, identified via depHash.
        assertEquals("hash-z", first.depHash)
        // Repeated checks return the same winner (determinism).
        assertEquals("hash-z", second.depHash)
    }

    @Test
    fun testMixedPrecisionTimestampsCompareChronologically() = runTest {
        every { analyzer.computeDepHash(tempDir) } returns "hash-precision"

        // Lexicographically "T00:00:00Z" > "T00:00:00.500Z", but chronologically the .500 view is newer.
        writeManifest("whole-second", "session-whole", "2026-08-03T00:00:00Z", setOf("compile"), "hash-whole")
        writeManifest("sub-second", "session-sub", "2026-08-03T00:00:00.500Z", setOf("compile"), "hash-sub")

        val staleness = service.check(tempDir, scopes = setOf("compile"))

        // Chronological comparison must select the .500 view, identified via its distinct depHash.
        assertEquals("hash-sub", staleness.depHash)
    }

    @Test
    fun testCheckDoesNotPopulateCache() = runTest {
        every { analyzer.computeDepHash(tempDir) } returns "hash-nocache"

        writeManifest("disk-only", "session-disk", Instant.now().toString(), emptySet(), "hash-nocache")

        val staleness = service.check(tempDir)
        assertTrue(staleness.viewExists)

        // check() must not have populated the in-memory cache.
        assertNull(service.getView(tempDir, emptySet()))
    }

    @Test
    fun testViewCapacityEvictionRetainsInFlightHolderUntilDeparture() = runBlocking {
        setupSyncScenario("capacity-in-flight", "k1", "k2", "k3", "k4")
        service = SourcesViewService(
            dependencyAnalyzer = analyzer,
            downloader = downloader,
            env = env,
            viewCacheMaxEntries = 3,
        )
        val k1Scopes = setOf("k1")
        val k1 = ViewCacheKey.create(tempDir, k1Scopes)
        service.sync(tempDir, k1Scopes)
        service.sync(tempDir, setOf("k2"))
        service.sync(tempDir, setOf("k3"))

        val redownloadEntered = CountDownLatch(1)
        val releaseRedownload = CountDownLatch(1)
        val analysisInvocation = AtomicInteger()
        val analyzeResult = testAnalyzeResult("capacity-in-flight", setOf("k1", "k2", "k3", "k4"))
        every { analyzer.analyzeDependencies(any(), any(), any(), any(), any()) } answers {
            if (analysisInvocation.incrementAndGet() == 1) {
                redownloadEntered.countDown()
                check(releaseRedownload.await(10, TimeUnit.SECONDS))
            }
            analyzeResult
        }
        val inFlight = async(Dispatchers.Default) {
            service.sync(tempDir, k1Scopes, SyncMode.REDOWNLOAD_SOURCES)
        }
        assertTrue(redownloadEntered.await(10, TimeUnit.SECONDS))
        assertEquals(1, service.syncMutexUsersForTest(k1))

        service.capacityEvictionVictimSelectorForTest = { keys, excess ->
            assertTrue(k1 in keys)
            assertEquals(1, excess)
            listOf(k1)
        }
        service.sync(tempDir, setOf("k4"))

        assertTrue(k1 !in service.viewCacheKeysSnapshot())
        assertEquals(1, service.syncMutexUsersForTest(k1))
        assertTrue(service.viewCacheKeysSnapshot().size <= 3)

        releaseRedownload.countDown()
        inFlight.await()
        assertTrue(k1 !in service.syncMutexKeysSnapshot())
        assertTrue(service.viewCacheKeysSnapshot().size <= 3)
    }

    @Test
    fun testViewCapacityEvictionRemovesIdleHolderAndPreservesDiskView() = runTest {
        setupSyncScenario("capacity-idle", "k1", "k2", "k3", "k4")
        service = SourcesViewService(
            dependencyAnalyzer = analyzer,
            downloader = downloader,
            env = env,
            viewCacheMaxEntries = 3,
        )
        val k1Scopes = setOf("k1")
        val k1 = ViewCacheKey.create(tempDir, k1Scopes)
        val evictedView = service.sync(tempDir, k1Scopes)
        service.sync(tempDir, setOf("k2"))
        service.sync(tempDir, setOf("k3"))
        service.installIdleSyncMutexHolderForTest(k1)
        service.capacityEvictionVictimSelectorForTest = { _, _ -> listOf(k1) }

        service.sync(tempDir, setOf("k4"))

        assertTrue(k1 !in service.viewCacheKeysSnapshot())
        assertTrue(k1 !in service.syncMutexKeysSnapshot())
        assertTrue(service.viewCacheKeysSnapshot().size <= 3)
        assertTrue(evictedView.baseDir.exists())
        assertTrue(evictedView.baseDir.resolve("manifest.json").exists())
        val diskCheck = service.check(tempDir, k1Scopes)
        assertTrue(diskCheck.viewExists)
    }

    @Test
    fun testSyncMutexRegistryIsTransientAcrossSuccessFailureAndStaleReplacement() = runTest {
        setupSyncScenario("registry-lifecycle", "success", "stale")
        service.sync(tempDir, setOf("success"))
        assertTrue(service.syncMutexKeysSnapshot().isEmpty())

        every { analyzer.analyzeDependencies(any(), any(), any(), any(), any()) } throws IOException("analysis failed")
        repeat(4) { index ->
            assertFailsWith<IOException> {
                service.sync(tempDir, setOf("failure-$index"))
            }
            assertTrue(service.syncMutexKeysSnapshot().isEmpty())
            assertTrue(ViewCacheKey.create(tempDir, setOf("failure-$index")) !in service.viewCacheKeysSnapshot())
        }

        setupSyncScenario("registry-lifecycle", "success", "stale")
        val staleScopes = setOf("stale")
        val staleKey = ViewCacheKey.create(tempDir, staleScopes)
        val staleView = service.sync(tempDir, staleScopes)
        staleView.baseDir.deleteRecursively()
        assertNull(service.getView(tempDir, staleScopes))
        assertTrue(staleKey !in service.viewCacheKeysSnapshot())
        service.sync(tempDir, staleScopes)
        assertTrue(staleKey in service.viewCacheKeysSnapshot())
        assertTrue(service.syncMutexKeysSnapshot().isEmpty())
    }

    @Test
    fun testOverlappingSameKeySyncsRetainOneMutexAfterFirstCallerDeparts() = runBlocking {
        setupSyncScenario("registry-race", "race")
        val scopes = setOf("race")
        val key = ViewCacheKey.create(tempDir, scopes)
        val firstEntered = CountDownLatch(1)
        val releaseFirst = CountDownLatch(1)
        val secondBeforeOccupancy = CountDownLatch(1)
        val releaseSecondIntoOccupancy = CountDownLatch(1)
        val secondEntered = CountDownLatch(1)
        val releaseSecond = CountDownLatch(1)
        val thirdEntered = CountDownLatch(1)
        val releaseThird = CountDownLatch(1)
        val invocation = AtomicInteger()
        val occupancy = AtomicInteger()
        val maxConcurrent = AtomicInteger()
        val casDir = env.casDir.resolve("hash-registry-race")

        coEvery { downloader.downloadSources(any(), forceRedownload = true) } coAnswers {
            when (invocation.incrementAndGet()) {
                1 -> {
                    enterOccupancy(occupancy, maxConcurrent)
                    firstEntered.countDown()
                    check(releaseFirst.await(10, TimeUnit.SECONDS))
                    occupancy.decrementAndGet()
                }
                2 -> {
                    secondBeforeOccupancy.countDown()
                    check(releaseSecondIntoOccupancy.await(10, TimeUnit.SECONDS))
                    enterOccupancy(occupancy, maxConcurrent)
                    secondEntered.countDown()
                    check(releaseSecond.await(10, TimeUnit.SECONDS))
                    occupancy.decrementAndGet()
                }
                3 -> {
                    enterOccupancy(occupancy, maxConcurrent)
                    thirdEntered.countDown()
                    check(releaseThird.await(10, TimeUnit.SECONDS))
                    occupancy.decrementAndGet()
                }
            }
            casDir
        }

        val first = async(Dispatchers.Default) {
            service.sync(tempDir, scopes, SyncMode.REDOWNLOAD_SOURCES)
        }
        assertTrue(firstEntered.await(10, TimeUnit.SECONDS))
        val second = async(Dispatchers.Default) {
            service.sync(tempDir, scopes, SyncMode.REDOWNLOAD_SOURCES)
        }
        awaitUsers(key, 2)
        assertEquals(1, maxConcurrent.get())

        releaseFirst.countDown()
        assertTrue(secondBeforeOccupancy.await(10, TimeUnit.SECONDS))
        first.await()
        assertEquals(1, service.syncMutexUsersForTest(key))
        releaseSecondIntoOccupancy.countDown()
        assertTrue(secondEntered.await(10, TimeUnit.SECONDS))

        val third = async(Dispatchers.Default) {
            service.sync(tempDir, scopes, SyncMode.REDOWNLOAD_SOURCES)
        }
        awaitUsers(key, 2)
        assertEquals(1L, thirdEntered.count)
        assertEquals(1, maxConcurrent.get())

        releaseSecond.countDown()
        second.await()
        assertTrue(thirdEntered.await(10, TimeUnit.SECONDS))
        releaseThird.countDown()
        third.await()

        assertEquals(1, maxConcurrent.get())
        assertTrue(service.syncMutexKeysSnapshot().isEmpty())
    }

    @Test
    fun testCapacityEvictionKeepsLateSameKeyCallerOnInFlightHolder() = runBlocking {
        setupSyncScenario("eviction-race", "k1", "k2")
        service = SourcesViewService(
            dependencyAnalyzer = analyzer,
            downloader = downloader,
            env = env,
            viewCacheMaxEntries = 1,
        )
        val scopes = setOf("k1")
        val key = ViewCacheKey.create(tempDir, scopes)
        service.sync(tempDir, scopes)
        val firstEntered = CountDownLatch(1)
        val releaseFirst = CountDownLatch(1)
        val lateEntered = CountDownLatch(1)
        val releaseLate = CountDownLatch(1)
        val invocation = AtomicInteger()
        val analyzeResult = testAnalyzeResult("eviction-race", setOf("k1", "k2"))
        every { analyzer.analyzeDependencies(any(), any(), any(), any(), any()) } answers {
            when (invocation.incrementAndGet()) {
                1 -> {
                    firstEntered.countDown()
                    check(releaseFirst.await(10, TimeUnit.SECONDS))
                }
                3 -> {
                    lateEntered.countDown()
                    check(releaseLate.await(10, TimeUnit.SECONDS))
                }
            }
            analyzeResult
        }
        val first = async(Dispatchers.Default) {
            service.sync(tempDir, scopes, SyncMode.REDOWNLOAD_SOURCES)
        }
        assertTrue(firstEntered.await(10, TimeUnit.SECONDS))
        service.capacityEvictionVictimSelectorForTest = { _, _ -> listOf(key) }
        service.sync(tempDir, setOf("k2"))
        assertTrue(key !in service.viewCacheKeysSnapshot())
        assertEquals(1, service.syncMutexUsersForTest(key))

        val late = async(Dispatchers.Default) {
            service.sync(tempDir, scopes, SyncMode.REDOWNLOAD_SOURCES)
        }
        awaitUsers(key, 2)
        assertEquals(1L, lateEntered.count)

        releaseFirst.countDown()
        first.await()
        assertTrue(lateEntered.await(10, TimeUnit.SECONDS))
        releaseLate.countDown()
        late.await()
        assertTrue(key !in service.syncMutexKeysSnapshot())
    }

    private fun testAnalyzeResult(pkgName: String, scopes: Set<String>): AnalyzeResult {
        val managedFiles = mockk<Analyzer.ManagedFileInfo>()
        every { managedFiles.managedFiles } returns emptyMap()
        return AnalyzeResult(makeAnalyzerResult(makePkg(makePkgId(pkgName)) to scopes), managedFiles)
    }

    private suspend fun awaitUsers(key: ViewCacheKey, expected: Int) {
        withTimeout(10_000) {
            while (service.syncMutexUsersForTest(key) != expected) yield()
        }
    }

    private fun enterOccupancy(occupancy: AtomicInteger, maxConcurrent: AtomicInteger) {
        val current = occupancy.incrementAndGet()
        maxConcurrent.updateAndGet { previous -> maxOf(previous, current) }
    }

    // --- Cancellation carve-out tests (T2.7) ---

    @Test
    fun testCheckRethrowsCancellationFromHashComputation() = runTest {
        every { analyzer.computeDepHash(tempDir) } throws CancellationException("cancelled")

        assertFailsWith<CancellationException> { service.check(tempDir) }
    }

    @Test
    fun testCheckReturnsEmptyHashResultOnOrdinaryHashFailure() = runTest {
        every { analyzer.computeDepHash(tempDir) } throws IOException("io failure")

        val staleness = service.check(tempDir)

        assertFalse(staleness.viewExists)
        assertFalse(staleness.fresh)
        assertEquals("", staleness.currentDepHash)
        assertNull(staleness.depHash)
        assertNull(staleness.dependencyCount)
    }

    @Test
    fun testCheckDoesNotDownloadOrAnalyze() = runTest {
        // Sync first to create a view
        setupSyncScenario("no-download-lib")
        service.sync(tempDir)

        // Now check — should not trigger analysis or download
        val staleness = service.check(tempDir)

        assertTrue(staleness.viewExists)
        // Verify only the initial sync called analyzeDependencies, not check()
        verify(exactly = 1) { analyzer.analyzeDependencies(any(), any(), any(), any(), any()) }
        coVerify(exactly = 1) { downloader.downloadSources(any()) }
    }

    // --- Manifest deserialization safety tests ---

    @Test
    fun testCheckRejectsUncPathInManifest() = runTest {
        every { analyzer.computeDepHash(tempDir) } returns "hash-unc"

        val viewsDir = env.viewsDir
        viewsDir.createDirectories()
        val viewDir = viewsDir.resolve("unc-test-view")
        viewDir.createDirectories()

        val manifest = ViewManifest(
            sessionId = "unc-session",
            timestamp = Instant.now().toString(),
            projectRoot = "\\\\server\\share\\project",
            scopes = emptySet(),
            depHash = "hash-unc",
            dependencies = emptyList()
        )
        val manifestJson = Json { prettyPrint = true }.encodeToString(ViewManifest.serializer(), manifest)
        viewDir.resolve("manifest.json").writeText(manifestJson)

        val staleness = service.check(tempDir)

        assertFalse(staleness.viewExists)
    }

    @Test
    fun testCheckRejectsOverlongPathInManifest() = runTest {
        every { analyzer.computeDepHash(tempDir) } returns "hash-overlong"

        val viewsDir = env.viewsDir
        viewsDir.createDirectories()
        val viewDir = viewsDir.resolve("overlong-test-view")
        viewDir.createDirectories()

        val longPath = "C:\\" + "a".repeat(5000) + "\\project"
        val manifest = ViewManifest(
            sessionId = "overlong-session",
            timestamp = Instant.now().toString(),
            projectRoot = longPath,
            scopes = emptySet(),
            depHash = "hash-overlong",
            dependencies = emptyList()
        )
        val manifestJson = Json { prettyPrint = true }.encodeToString(ViewManifest.serializer(), manifest)
        viewDir.resolve("manifest.json").writeText(manifestJson)

        val staleness = service.check(tempDir)

        assertFalse(staleness.viewExists)
    }

    @Test
    fun testCheckRejectsRelativePathInManifest() = runTest {
        every { analyzer.computeDepHash(tempDir) } returns "hash-relative"

        val viewsDir = env.viewsDir
        viewsDir.createDirectories()
        val viewDir = viewsDir.resolve("relative-test-view")
        viewDir.createDirectories()

        val manifest = ViewManifest(
            sessionId = "relative-session",
            timestamp = Instant.now().toString(),
            projectRoot = "..\\..\\etc",
            scopes = emptySet(),
            depHash = "hash-relative",
            dependencies = emptyList()
        )
        val manifestJson = Json { prettyPrint = true }.encodeToString(ViewManifest.serializer(), manifest)
        viewDir.resolve("manifest.json").writeText(manifestJson)

        val staleness = service.check(tempDir)

        assertFalse(staleness.viewExists)
    }

    @Test
    fun testCheckRejectsOversizedManifest() = runTest {
        every { analyzer.computeDepHash(tempDir) } returns "hash-oversize"

        val viewsDir = env.viewsDir
        viewsDir.createDirectories()
        val viewDir = viewsDir.resolve("oversize-test-view")
        viewDir.createDirectories()

        // Create a manifest that exceeds MAX_MANIFEST_SIZE (10MB)
        val manifest = ViewManifest(
            sessionId = "oversize-session",
            timestamp = Instant.now().toString(),
            projectRoot = tempDir.toAbsolutePath().normalize().toString(),
            scopes = emptySet(),
            depHash = "hash-oversize",
            dependencies = emptyList()
        )
        val baseJson = Json { prettyPrint = true }.encodeToString(ViewManifest.serializer(), manifest)
        // Pad the JSON to exceed 10MB
        val paddedJson = baseJson + "{ \"padding\": \"" + "x".repeat(11 * 1024 * 1024 - baseJson.length) + "\" }"
        viewDir.resolve("manifest.json").writeText(paddedJson)

        val staleness = service.check(tempDir)

        assertFalse(staleness.viewExists)
    }

    @Test
    fun testCheckRejectsExcessiveDependencies() = runTest {
        every { analyzer.computeDepHash(tempDir) } returns "hash-many-deps"

        val viewsDir = env.viewsDir
        viewsDir.createDirectories()
        val viewDir = viewsDir.resolve("many-deps-test-view")
        viewDir.createDirectories()

        // Create a manifest with more than MAX_DEPENDENCIES (50,000)
        val deps = (1..50_001).map { i ->
            ViewDependency(
                id = "Maven:com.example:lib$i:1.0.0",
                casKey = "cas-key-$i",
                ecosystem = "Maven",
                namespace = "com.example",
                name = "lib$i",
                version = "1.0.0"
            )
        }
        val manifest = ViewManifest(
            sessionId = "many-deps-session",
            timestamp = Instant.now().toString(),
            projectRoot = tempDir.toAbsolutePath().normalize().toString(),
            scopes = emptySet(),
            depHash = "hash-many-deps",
            dependencies = deps,
            failedDependencies = emptyList()
        )
        val manifestJson = Json { prettyPrint = true }.encodeToString(ViewManifest.serializer(), manifest)
        viewDir.resolve("manifest.json").writeText(manifestJson)

        val staleness = service.check(tempDir)

        assertFalse(staleness.viewExists)
    }

    @Test
    fun testCheckHandlesMalformedJsonManifest() = runTest {
        every { analyzer.computeDepHash(tempDir) } returns "hash-malformed"

        val viewsDir = env.viewsDir
        viewsDir.createDirectories()
        val viewDir = viewsDir.resolve("malformed-test-view")
        viewDir.createDirectories()

        // Write invalid JSON
        viewDir.resolve("manifest.json").writeText("{ this is not valid json [[[")

        val staleness = service.check(tempDir)

        assertFalse(staleness.viewExists)
    }

    // --- Manifest deserialization safety gap tests (Phase 1) ---

    @Test
    fun testCheckRejectsDoubleSlashUncPathInManifest() = runTest {
        every { analyzer.computeDepHash(tempDir) } returns "hash-double-slash-unc"

        val viewsDir = env.viewsDir
        viewsDir.createDirectories()

        // `//` must be rejected on the raw string before any Path.of is constructed. The second
        // fixture is the Linux regression case: without the raw `//` rejection, Path.of collapses
        // `//<tempDir>` to `<tempDir>` and the manifest would be accepted as a match.
        val projectRoots = listOf(
            "//server/share/project",
            "//" + tempDir.toAbsolutePath().normalize().toString(),
        )
        projectRoots.forEachIndexed { index, projectRoot ->
            val viewDir = viewsDir.resolve("double-slash-unc-view-$index")
            viewDir.createDirectories()
            val manifest = ViewManifest(
                sessionId = "double-slash-unc-session-$index",
                timestamp = Instant.now().toString(),
                projectRoot = projectRoot,
                scopes = emptySet(),
                depHash = "hash-double-slash-unc",
                dependencies = emptyList(),
            )
            viewDir.resolve("manifest.json").writeText(
                Json { prettyPrint = true }.encodeToString(ViewManifest.serializer(), manifest),
            )

            val staleness = service.check(tempDir)
            assertFalse(
                staleness.viewExists,
                "manifest with '//'-prefixed projectRoot '$projectRoot' must be rejected",
            )
        }
    }

    @Test
    fun testCheckRejectsSchemaInvalidButParseableManifests() = runTest {
        every { analyzer.computeDepHash(tempDir) } returns "hash-schema-invalid"

        val viewsDir = env.viewsDir
        viewsDir.createDirectories()

        ManifestSafetyFixtures.sharedMalformedManifests.forEachIndexed { index, rawJson ->
            val viewDir = viewsDir.resolve("schema-invalid-view-$index")
            viewDir.createDirectories()
            viewDir.resolve("manifest.json").writeText(rawJson)

            val staleness = service.check(tempDir)
            assertFalse(
                staleness.viewExists,
                "schema-invalid-but-parseable manifest '$rawJson' must exclude the view",
            )
        }
    }

    @Test
    fun testCheckAcceptsManifestAtMaxSizeBoundary() = runTest {
        every { analyzer.computeDepHash(tempDir) } returns "hash-size-boundary"
        val maxManifestSize = 10L * 1024 * 1024

        val viewsDir = env.viewsDir
        viewsDir.createDirectories()
        val viewDir = viewsDir.resolve("size-boundary-accepted-view")
        viewDir.createDirectories()

        val manifest = ViewManifest(
            sessionId = "size-boundary-accepted-session",
            timestamp = Instant.now().toString(),
            projectRoot = tempDir.toAbsolutePath().normalize().toString(),
            scopes = emptySet(),
            depHash = "",
            dependencies = emptyList(),
        )
        val encoder = Json { prettyPrint = true }
        val baseJson = encoder.encodeToString(ViewManifest.serializer(), manifest)
        val fillerLength = (maxManifestSize - baseJson.length).toInt()
        val fullJson = encoder.encodeToString(
            ViewManifest.serializer(),
            manifest.copy(depHash = "x".repeat(fillerLength)),
        )
        val bytes = fullJson.toByteArray()
        assertEquals(
            maxManifestSize,
            bytes.size.toLong(),
            "manifest must land exactly on the 10 MiB boundary",
        )
        Files.write(viewDir.resolve("manifest.json"), bytes)

        val staleness = service.check(tempDir)
        assertTrue(
            staleness.viewExists,
            "a manifest exactly at the 10 MiB boundary must be accepted",
        )
    }

    @Test
    fun testCheckRejectsManifestJustAboveMaxSizeBoundary() = runTest {
        every { analyzer.computeDepHash(tempDir) } returns "hash-size-boundary-plus"

        val viewsDir = env.viewsDir
        viewsDir.createDirectories()
        val viewDir = viewsDir.resolve("size-boundary-rejected-view")
        viewDir.createDirectories()

        val manifest = ViewManifest(
            sessionId = "size-boundary-rejected-session",
            timestamp = Instant.now().toString(),
            projectRoot = tempDir.toAbsolutePath().normalize().toString(),
            scopes = emptySet(),
            depHash = "",
            dependencies = emptyList(),
        )
        val encoder = Json { prettyPrint = true }
        val baseJson = encoder.encodeToString(ViewManifest.serializer(), manifest)
        val fillerLength = (10L * 1024 * 1024 - baseJson.length).toInt() + 1
        val fullJson = encoder.encodeToString(
            ViewManifest.serializer(),
            manifest.copy(depHash = "x".repeat(fillerLength)),
        )
        val bytes = fullJson.toByteArray()
        assertTrue(
            bytes.size.toLong() > 10L * 1024 * 1024,
            "manifest must exceed the 10 MiB boundary",
        )
        Files.write(viewDir.resolve("manifest.json"), bytes)

        val staleness = service.check(tempDir)
        assertFalse(
            staleness.viewExists,
            "a manifest just above the 10 MiB boundary must be rejected",
        )
    }

    @Test
    fun testCheckAcceptsManifestAtMaxDependencyBoundary() = runTest {
        every { analyzer.computeDepHash(tempDir) } returns "hash-dep-boundary"
        val maxDependencies = 50_000

        val viewsDir = env.viewsDir
        viewsDir.createDirectories()
        val viewDir = viewsDir.resolve("dep-boundary-accepted-view")
        viewDir.createDirectories()

        val deps = (1..maxDependencies).map { i ->
            ViewDependency(
                id = "Maven:com.example:lib$i:1.0.0",
                casKey = "cas-key-$i",
                ecosystem = "Maven",
                namespace = "com.example",
                name = "lib$i",
                version = "1.0.0",
            )
        }
        val manifest = ViewManifest(
            sessionId = "dep-boundary-accepted-session",
            timestamp = Instant.now().toString(),
            projectRoot = tempDir.toAbsolutePath().normalize().toString(),
            scopes = emptySet(),
            depHash = "hash-dep-boundary",
            dependencies = deps,
        )
        // Compact encoding keeps the serialized manifest well below the 10 MiB size guard so the
        // dependency-count guard is the only boundary under test.
        val bytes = Json.encodeToString(ViewManifest.serializer(), manifest).toByteArray()
        assertTrue(
            bytes.size.toLong() < 10L * 1024 * 1024,
            "fixture must stay below the manifest size guard",
        )
        Files.write(viewDir.resolve("manifest.json"), bytes)

        val staleness = service.check(tempDir)
        assertTrue(
            staleness.viewExists,
            "a manifest with exactly 50,000 dependencies must be accepted",
        )
        assertEquals(50_000, staleness.dependencyCount)
    }

    @Test
    fun testCheckRejectsManifestAboveMaxDependencyBoundary() = runTest {
        every { analyzer.computeDepHash(tempDir) } returns "hash-dep-boundary-plus"

        val viewsDir = env.viewsDir
        viewsDir.createDirectories()
        val viewDir = viewsDir.resolve("dep-boundary-rejected-view")
        viewDir.createDirectories()

        val deps = (1..50_001).map { i ->
            ViewDependency(
                id = "Maven:com.example:lib$i:1.0.0",
                casKey = "cas-key-$i",
                ecosystem = "Maven",
                namespace = "com.example",
                name = "lib$i",
                version = "1.0.0",
            )
        }
        val manifest = ViewManifest(
            sessionId = "dep-boundary-rejected-session",
            timestamp = Instant.now().toString(),
            projectRoot = tempDir.toAbsolutePath().normalize().toString(),
            scopes = emptySet(),
            depHash = "hash-dep-boundary-plus",
            dependencies = deps,
        )
        Files.write(
            viewDir.resolve("manifest.json"),
            Json.encodeToString(ViewManifest.serializer(), manifest).toByteArray(),
        )

        val staleness = service.check(tempDir)
        assertFalse(
            staleness.viewExists,
            "a manifest with more than 50,000 dependencies must be rejected",
        )
    }

    @Test
    fun testCheckRejectsNonexistentButFormatValidProjectRoot() = runTest {
        every { analyzer.computeDepHash(tempDir) } returns "hash-nonexistent-format-valid"

        val viewsDir = env.viewsDir
        viewsDir.createDirectories()
        val viewDir = viewsDir.resolve("nonexistent-root-view")
        viewDir.createDirectories()

        val nonexistentRoot = tempDir.resolve("missing-project-subdir").toAbsolutePath().normalize().toString()
        val manifest = ViewManifest(
            sessionId = "nonexistent-root-session",
            timestamp = Instant.now().toString(),
            projectRoot = nonexistentRoot,
            scopes = emptySet(),
            depHash = "hash-nonexistent-format-valid",
            dependencies = emptyList(),
        )
        viewDir.resolve("manifest.json").writeText(
            Json { prettyPrint = true }.encodeToString(ViewManifest.serializer(), manifest),
        )

        // Must not throw and must not grant validity: a well-formed but nonexistent root is orphan/invalid.
        val staleness = service.check(tempDir)
        assertFalse(
            staleness.viewExists,
            "a format-valid but nonexistent projectRoot must not grant validity",
        )
    }

    @Test
    fun testStrictScanRejectsUnknownFieldManifest() = runTest {
        every { analyzer.computeDepHash(tempDir) } returns "hash-unknown-field"

        val viewsDir = env.viewsDir
        viewsDir.createDirectories()
        val viewDir = viewsDir.resolve("unknown-field-view")
        viewDir.createDirectories()
        viewDir.resolve("manifest.json").writeText(
            ManifestSafetyFixtures.validManifestWithUnknownField(
                projectRoot = tempDir.toAbsolutePath().normalize().toString(),
            ),
        )

        val staleness = service.check(tempDir)
        assertFalse(
            staleness.viewExists,
            "the strict scan parser must reject a manifest with unknown fields (documented divergence)",
        )
    }

    @Test
    fun testManifestStoresCasDirRelativeKeysForNestedAndFlatEntries() = runTest {
        val (pkg, _) = setupSyncScenario("relative-cas-key")
        val nested = env.casDir.resolve("nested/entry").also { it.createDirectories() }
        nested.resolve("File.kt").writeText("nested")
        coEvery { downloader.downloadSources(pkg, forceRedownload = any()) } returns nested

        val view = service.sync(tempDir)
        assertEquals("nested/entry", view.manifest.dependencies.single().casKey)

        val flatProject = tempDir.resolve("flat-project").also { it.createDirectories() }
        val flatPkg = makePkg(makePkgId("flat-key"))
        val managedFiles = mockk<Analyzer.ManagedFileInfo>()
        every { managedFiles.managedFiles } returns emptyMap()
        every { analyzer.analyzeDependencies(any(), any(), any(), any(), any()) } returns
            AnalyzeResult(makeAnalyzerResult(flatPkg to setOf("compile")), managedFiles)
        every { analyzer.computeDepHash(flatProject, any()) } returns "flat-hash"
        val flat = env.casDir.resolve("flat-entry").also { it.createDirectories() }
        flat.resolve("File.kt").writeText("flat")
        coEvery { downloader.downloadSources(flatPkg, forceRedownload = any()) } returns flat

        val flatView = service.sync(flatProject)
        assertEquals("flat-entry", flatView.manifest.dependencies.single().casKey)
    }

    @Test
    fun testBarrierAcquisitionFailureIsSanitized() = runTest {
        setupSyncScenario("barrier-failure")
        env.casGcBarrierLockFile.createDirectories()
        val service = SourcesViewService(
            dependencyAnalyzer = analyzer,
            downloader = downloader,
            env = env,
            casGcBarrierTimeout = 0.milliseconds,
        )

        val failure = assertFailsWith<ServerBusyException> { service.sync(tempDir) }
        assertEquals(
            "Server is busy preparing dependency sources for another operation; retry shortly.",
            failure.message,
        )
        assertNull(failure.cause)
        assertFalse(failure.message.orEmpty().contains(tempDir.toString()))
    }

    @Test
    fun materializeFailureIsRecordedAndDoesNotAbortTheSync() = runTest {
        val (pkg, _) = setupSyncScenario("materialize-failure")
        val casPath = env.casDir.resolve("materialize-cas").also { it.createDirectories() }
        casPath.resolve("Source.kt").writeText("source")
        coEvery { downloader.downloadSources(pkg, forceRedownload = any()) } coAnswers {
            val viewDir = Files.list(env.viewsDir).use { views -> views.findFirst().orElseThrow() }
            val namespaceDir = viewDir.resolve("sources/Maven/com.example").also { it.createDirectories() }
            namespaceDir.resolve("materialize-failure").writeText("blocks dependency directory")
            casPath
        }

        val view = service.sync(tempDir)

        assertTrue(view.manifest.dependencies.isEmpty())
        assertEquals(
            listOf(FailedDependency(pkg.id.toCoordinates(), DependencyFailureReason.INTERNAL)),
            view.manifest.failedDependencies,
        )
    }

    @Test
    fun testPerKeyAcquisitionFailurePassesThroughBarrierUnchangedAndReleasesIt() = runTest {
        val (pkg, _) = setupSyncScenario("nested-lock-failure")
        val nestedFailure = LockAcquisitionException(IOException("raw key acquisition failed"))
        coEvery { downloader.downloadSources(pkg, forceRedownload = any()) } throws nestedFailure

        val propagated = assertFailsWith<LockAcquisitionException> { service.sync(tempDir) }
        assertSame(nestedFailure, propagated)
        val barrier = FileLockManager.tryAcquireOrNull(env.casGcBarrierLockFile)
        assertTrue(barrier != null, "barrier must be released after a CAS-phase failure")
        barrier.release()
    }

    @Test
    fun downloadStageRecordsTypedReasonsForNoSourceAndDownloadFailures() = runTest {
        val okPkg = makePkg(makePkgId("ok-typed"))
        val noSourcePkg = makePkg(makePkgId("no-source-lib"))
        val failedPkg = makePkg(makePkgId("failed-lib"))
        val mockMf = mockk<Analyzer.ManagedFileInfo>()
        every { mockMf.managedFiles } returns emptyMap()
        val result = makeAnalyzerResult(
            okPkg to setOf("compile"),
            noSourcePkg to setOf("compile"),
            failedPkg to setOf("compile"),
        )
        every { analyzer.analyzeDependencies(any(), any(), any(), any(), any()) } returns AnalyzeResult(result, mockMf)
        every { analyzer.computeDepHash(tempDir, any()) } returns "hash-typed-reasons"

        val casDir = env.casDir.resolve("typed-ok-hash").also { it.createDirectories() }
        casDir.resolve("File.kt").writeText("ok")
        coEvery { downloader.downloadSources(okPkg, forceRedownload = any()) } returns casDir
        coEvery { downloader.downloadSources(noSourcePkg, forceRedownload = any()) } throws
            NoSourceAvailableException(DownloadException("Download failed for '${noSourcePkg.id.toCoordinates()}'."))
        coEvery { downloader.downloadSources(failedPkg, forceRedownload = any()) } throws
            DownloadFailedException(DownloadException("Download failed for '${failedPkg.id.toCoordinates()}'."))

        val view = service.sync(tempDir)

        assertEquals(listOf(okPkg.id.toCoordinates()), view.manifest.dependencies.map { it.id })
        assertEquals(
            listOf(
                FailedDependency(noSourcePkg.id.toCoordinates(), DependencyFailureReason.NO_SOURCE_AVAILABLE),
                FailedDependency(failedPkg.id.toCoordinates(), DependencyFailureReason.DOWNLOAD_FAILED),
            ),
            view.manifest.failedDependencies,
        )
    }

    @Test
    fun checkPassesWinningManifestFailedDependenciesThrough() = runTest {
        every { analyzer.computeDepHash(tempDir) } returns "hash-with-failures"

        val viewsDir = env.viewsDir
        viewsDir.createDirectories()
        val viewDir = viewsDir.resolve("with-failures-view")
        viewDir.createDirectories()
        val failures = listOf(
            FailedDependency("Maven:g:a:1", DependencyFailureReason.NO_SOURCE_AVAILABLE),
            FailedDependency("Maven:g:b:1", DependencyFailureReason.DOWNLOAD_FAILED),
        )
        val manifest = ViewManifest(
            sessionId = "with-failures-session",
            timestamp = Instant.now().toString(),
            projectRoot = tempDir.toAbsolutePath().normalize().toString(),
            scopes = emptySet(),
            depHash = "hash-with-failures",
            dependencies = emptyList(),
            failedDependencies = failures,
        )
        viewDir.resolve("manifest.json").writeText(
            Json { prettyPrint = true }.encodeToString(ViewManifest.serializer(), manifest),
        )

        val staleness = service.check(tempDir)

        assertTrue(staleness.viewExists)
        assertTrue(staleness.fresh)
        assertEquals(failures, staleness.failedDependencies)
    }

    @Test
    fun metadataOnlyPackageMaterializesEmptySourceDirAndIsNotFailed() = runTest {
        val pkg = makePkg(makePkgId("metadata-only-lib"))
        val mockMf = mockk<Analyzer.ManagedFileInfo>()
        every { mockMf.managedFiles } returns emptyMap()
        every { analyzer.analyzeDependencies(any(), any(), any(), any(), any()) } returns
            AnalyzeResult(makeAnalyzerResult(pkg to setOf("compile")), mockMf)
        every { analyzer.computeDepHash(tempDir, any()) } returns "hash-metadata-only"

        // A metadata-only package produces an empty source directory instead of a download failure.
        val casDir = env.casDir.resolve("metadata-only-hash").also { it.createDirectories() }
        coEvery { downloader.downloadSources(pkg, forceRedownload = any()) } returns casDir

        val view = service.sync(tempDir)

        assertEquals(listOf(pkg.id.toCoordinates()), view.manifest.dependencies.map { it.id })
        assertTrue(view.manifest.failedDependencies.isEmpty())
        val linkDir = view.sourcesDir.resolve("Maven/com.example/metadata-only-lib/1.0.0")
        assertTrue(linkDir.isDirectory(), "an empty source directory must still be linked into the view")
        assertEquals(0L, Files.list(linkDir).use { it.count() })
    }
}
