package dev.rnett.sources.mcp

import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.verify
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest

import org.ossreviewtoolkit.analyzer.Analyzer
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
        every { analyzer.analyzeDependencies(tempDir, force = any()) } returns analyzeResult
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
        verify(exactly = 1) { analyzer.analyzeDependencies(tempDir, force = any()) }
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

        verify(exactly = 2) { analyzer.analyzeDependencies(tempDir, force = any()) }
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
        verify(exactly = 2) { analyzer.analyzeDependencies(tempDir, force = any()) }
        coVerify(exactly = 2) { downloader.downloadSources(any(), forceRedownload = any()) }
    }

    @Test
    fun testModeFullRefreshReAnalyzesAndReDownloads() = runTest {
        setupSyncScenario("full-refresh-lib")
        service.sync(tempDir)
        service.sync(tempDir, mode = SyncMode.FULL_REFRESH)

        verify(exactly = 2) { analyzer.analyzeDependencies(tempDir, force = any()) }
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
        every { analyzer.analyzeDependencies(tempDir, force = any()) } returns AnalyzeResult(result, mockMf)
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
        every { analyzer.analyzeDependencies(tempDir, force = any()) } returns AnalyzeResult(result, mockMf)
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
        every { analyzer.analyzeDependencies(tempDir, force = any()) } returns AnalyzeResult(result, mockMf)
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
        every { analyzer.analyzeDependencies(tempDir, force = any()) } returns AnalyzeResult(result, mockMf)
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
        every { analyzer.analyzeDependencies(tempDir, force = any()) } returns AnalyzeResult(result, mockMf)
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
        every { analyzer.analyzeDependencies(tempDir, force = any()) } returns AnalyzeResult(result, mockMf)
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
        every { analyzer.analyzeDependencies(tempDir, force = any()) } returns AnalyzeResult(result, mockMf)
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
        val pkgId = makePkgId("sub/dir")
        val pkg = makePkg(pkgId)
        val mockMf = mockk<Analyzer.ManagedFileInfo>()
        every { mockMf.managedFiles } returns emptyMap()
        val result = makeAnalyzerResult(pkg to setOf("compile"))
        every { analyzer.analyzeDependencies(tempDir, force = any()) } returns AnalyzeResult(result, mockMf)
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
        every { analyzer.analyzeDependencies(tempDir, force = true) } throws exception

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

        verify(exactly = 1) { analyzer.analyzeDependencies(tempDir, force = true) }
        coVerify(exactly = 1) { downloader.downloadSources(any(), forceRedownload = true) }
    }

    @Test
    fun testModeRefreshAnalysisWhenCacheMissing() = runTest {
        setupSyncScenario("cache-miss-lib")
        val view = service.sync(tempDir, mode = SyncMode.REFRESH_ANALYSIS)

        assertNotNull(view)
        verify(exactly = 1) { analyzer.analyzeDependencies(tempDir, force = true) }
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
        verify(exactly = 1) { analyzer.analyzeDependencies(any()) }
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
        every { analyzer.analyzeDependencies(flatProject, force = any()) } returns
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

        val failure = assertFailsWith<IOException> { service.sync(tempDir) }
        assertEquals(
            "Server is busy preparing dependency sources for another operation; retry shortly.",
            failure.message,
        )
        assertNull(failure.cause)
        assertFalse(failure.message.orEmpty().contains(tempDir.toString()))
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
}
