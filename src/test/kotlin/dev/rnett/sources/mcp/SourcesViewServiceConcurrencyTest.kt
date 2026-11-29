package dev.rnett.sources.mcp

import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.ossreviewtoolkit.analyzer.Analyzer
import org.ossreviewtoolkit.model.AnalyzerResult
import org.ossreviewtoolkit.model.DependencyGraph
import org.ossreviewtoolkit.model.Identifier
import org.ossreviewtoolkit.model.Package
import org.ossreviewtoolkit.model.RemoteArtifact
import org.ossreviewtoolkit.model.RootDependencyIndex
import org.ossreviewtoolkit.model.VcsInfo
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicInteger
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class SourcesViewServiceConcurrencyTest {

    @TempDir
    lateinit var tempDir: Path

    private fun makePkgId(name: String) =
        Identifier("Maven", "com.example", name, "1.0.0")

    private fun makePkg(id: Identifier) = Package(
        id = id,
        declaredLicenses = emptySet(),
        description = "Test package",
        homepageUrl = "https://example.com",
        binaryArtifact = RemoteArtifact.EMPTY,
        sourceArtifact = RemoteArtifact.EMPTY,
        vcs = VcsInfo.EMPTY,
    )

    private fun makeMinimalAnalyzerResult(vararg pkgs: Package): AnalyzerResult {
        val pkgIds = pkgs.map { it.id }
        return AnalyzerResult(
            projects = emptySet(),
            packages = pkgs.toSet(),
            dependencyGraphs = mapOf(
                "Maven" to DependencyGraph(
                    packages = pkgIds,
                    scopes = mapOf(
                        DependencyGraph.qualifyScope(Identifier("Maven", "com.example", "fixture", "1.0.0"), "compile") to
                            pkgIds.indices.map { RootDependencyIndex(root = it, fragment = 0) },
                    ),
                    nodes = pkgIds.mapIndexed { i, _ ->
                        org.ossreviewtoolkit.model.DependencyGraphNode(pkg = i, fragment = 0)
                    },
                    edges = emptySet()
                )
            ),
        )
    }

    @Test
    fun testConcurrentSyncSameKeyCreatesOneView() = runTest {
        val testDispatcher = StandardTestDispatcher(testScheduler)

        val pkg = makePkg(makePkgId("concurrent-lib"))
        val result = makeMinimalAnalyzerResult(pkg)
        val mockMf = mockk<Analyzer.ManagedFileInfo>()
        every { mockMf.managedFiles } returns emptyMap()
        val mockAnalyzer = mockk<DependencyAnalyzer> {
            every { analyzeDependencies(any(), any(), any(), any(), any()) } returns AnalyzeResult(result, mockMf)
            every { computeDepHash(any<Path>(), any()) } returns "hash-concurrent"
        }
        val mockDownloader = mockk<DependencySourcesDownloader>(relaxed = true) {
            coEvery { downloadSources(any(), any()) } returns tempDir.resolve("cas").also { it.createDirectories(); it.resolve("File.kt").writeText("") }
        }

        val env = SourcesMcpEnvironment(tempDir)
        val service = SourcesViewService(
            dependencyAnalyzer = mockAnalyzer,
            downloader = mockDownloader,
            env = env,
        )

        val projectDir = tempDir.resolve("project").also { it.createDirectories() }

        // Launch 5 concurrent syncs for same key
        val jobs = (1..5).map {
            async(testDispatcher) {
                service.sync(projectDir)
            }
        }

        // Advance virtual time until all coroutines complete
        testScheduler.advanceUntilIdle()

        val results = jobs.awaitAll()
        val first = results.first()
        results.forEach { assertTrue(it === first, "All results should be the same object") }

        // Analysis must have been called exactly once for this key
        verify(exactly = 1) { mockAnalyzer.analyzeDependencies(any(), any(), any(), any(), any()) }
    }

    @Test
    fun testConcurrentSyncDifferentKeysProceedIndependently() = runTest {
        val testDispatcher = StandardTestDispatcher(testScheduler)

        val pkg = makePkg(makePkgId("diff-key-lib"))
        val result = makeMinimalAnalyzerResult(pkg)
        val mockMf = mockk<Analyzer.ManagedFileInfo>()
        every { mockMf.managedFiles } returns emptyMap()
        val mockAnalyzer = mockk<DependencyAnalyzer> {
            every { analyzeDependencies(any(), any(), any(), any(), any()) } returns AnalyzeResult(result, mockMf)
            every { computeDepHash(any<Path>(), any()) } returns "hash-diff-key"
        }
        val mockDownloader = mockk<DependencySourcesDownloader>(relaxed = true) {
            coEvery { downloadSources(any(), any()) } returns tempDir.resolve("cas").also { it.createDirectories(); it.resolve("File.kt").writeText("") }
        }

        val env = SourcesMcpEnvironment(tempDir)
        val service = SourcesViewService(
            dependencyAnalyzer = mockAnalyzer,
            downloader = mockDownloader,
            env = env,
        )

        val projectDir1 = tempDir.resolve("project1").also { it.createDirectories() }
        val projectDir2 = tempDir.resolve("project2").also { it.createDirectories() }

        val job1 = async(testDispatcher) { service.sync(projectDir1) }
        val job2 = async(testDispatcher) { service.sync(projectDir2) }

        testScheduler.advanceUntilIdle()

        val result1 = job1.await()
        val result2 = job2.await()

        assertNotEquals(result1.sessionId, result2.sessionId)

        // Two different keys → two analyses
        verify(exactly = 2) { mockAnalyzer.analyzeDependencies(any(), any(), any(), any(), any()) }
    }

    @Test
    fun testParallelismLimitIsEnforced() = runTest {
        val testDispatcher = StandardTestDispatcher(testScheduler)

        val numPackages = 10
        val configuredParallelism = 2

        val pkgs = (1..numPackages).map { makePkg(makePkgId("parallel-$it")) }
        val result = makeMinimalAnalyzerResult(*pkgs.toTypedArray())
        val mockMf = mockk<Analyzer.ManagedFileInfo>()
        every { mockMf.managedFiles } returns emptyMap()
        val mockAnalyzer = mockk<DependencyAnalyzer> {
            every { analyzeDependencies(any(), any(), any(), any(), any()) } returns AnalyzeResult(result, mockMf)
            every { computeDepHash(any<Path>(), any()) } returns "hash-parallel"
        }

        val downloadInFlight = AtomicInteger(0)
        val downloadMaxConcurrent = AtomicInteger(0)
        val materializeInFlight = AtomicInteger(0)
        val materializeMaxConcurrent = AtomicInteger(0)
        val env = SourcesMcpEnvironment(tempDir)

        val mockDownloader = mockk<DependencySourcesDownloader>(relaxed = true) {
            coEvery { downloadSources(any(), any()) } coAnswers {
                val current = downloadInFlight.incrementAndGet()
                downloadMaxConcurrent.updateAndGet { maxOf(it, current) }
                try {
                    delay(50)
                    val pkg = invocation.args[0] as Package
                    tempDir.resolve("cas-${pkg.id.name}").also {
                        it.createDirectories()
                        it.resolve("File.kt").writeText("")
                    }
                } finally {
                    downloadInFlight.decrementAndGet()
                }
            }
        }

        val service = SourcesViewService(
            dependencyAnalyzer = mockAnalyzer,
            downloader = mockDownloader,
            env = env,
            parallelism = configuredParallelism,
        )
        val originalMaterializeFn = service.materializeFn
        service.materializeFn = { plan, sourcesDir ->
            val current = materializeInFlight.incrementAndGet()
            materializeMaxConcurrent.updateAndGet { maxOf(it, current) }
            try {
                delay(50)
                originalMaterializeFn(plan, sourcesDir)
            } finally {
                materializeInFlight.decrementAndGet()
            }
        }

        val projectDir = tempDir.resolve("parallel-project").also { it.createDirectories() }
        val syncJob = async(testDispatcher) { service.sync(projectDir) }

        testScheduler.advanceUntilIdle()
        syncJob.await()

        val downloadPeak = downloadMaxConcurrent.get()
        val materializePeak = materializeMaxConcurrent.get()
        assertTrue(
            downloadPeak <= configuredParallelism,
            "Peak concurrent downloads ($downloadPeak) exceeded configured parallelism ($configuredParallelism)",
        )
        assertTrue(downloadPeak > 1, "Downloads did not overlap; observed peak was $downloadPeak")
        assertTrue(
            materializePeak <= configuredParallelism,
            "Peak concurrent materializations ($materializePeak) exceeded configured parallelism ($configuredParallelism)",
        )
        assertTrue(materializePeak > 1, "Materializations did not overlap; observed peak was $materializePeak")
    }
    @Test
    fun testSameKeyConcurrentSyncsShareMutexAndCleanUpRegistry() = runTest {
        val testDispatcher = StandardTestDispatcher(testScheduler)

        val pkg = makePkg(makePkgId("shared-mutex-lib"))
        val result = makeMinimalAnalyzerResult(pkg)
        val mockMf = mockk<Analyzer.ManagedFileInfo>()
        every { mockMf.managedFiles } returns emptyMap()
        val mockAnalyzer = mockk<DependencyAnalyzer> {
            every { analyzeDependencies(any(), any(), any(), any(), any()) } returns AnalyzeResult(result, mockMf)
            every { computeDepHash(any<Path>(), any()) } returns "hash-shared-mutex"
        }
        val mockDownloader = mockk<DependencySourcesDownloader>(relaxed = true) {
            coEvery { downloadSources(any(), any()) } returns tempDir.resolve("cas").also {
                it.createDirectories(); it.resolve("File.kt").writeText("")
            }
        }
        val env = SourcesMcpEnvironment(tempDir)
        val service = SourcesViewService(
            dependencyAnalyzer = mockAnalyzer,
            downloader = mockDownloader,
            env = env,
        )
        val projectDir = tempDir.resolve("shared-mutex-project").also { it.createDirectories() }

        val jobs = (1..5).map { async(testDispatcher) { service.sync(projectDir) } }
        testScheduler.advanceUntilIdle()
        val results = jobs.awaitAll()

        // The per-key mutex serializes same-key syncs: one analysis, one shared view object.
        verify(exactly = 1) { mockAnalyzer.analyzeDependencies(any(), any(), any(), any(), any()) }
        results.forEach { assertTrue(it === results.first()) }

        // Invariant #22: after all in-flight callers depart, the sync-mutex registry is fully cleaned up.
        assertTrue(service.syncMutexKeysSnapshot().isEmpty(), "Sync-mutex registry must be empty after all callers depart")
    }

    @Test
    fun testCancellationPropagatesFromDownloadAndCleansRegistry() = runTest {
        val testDispatcher = StandardTestDispatcher(testScheduler)

        val pkg = makePkg(makePkgId("cancel-lib"))
        val result = makeMinimalAnalyzerResult(pkg)
        val mockMf = mockk<Analyzer.ManagedFileInfo>()
        every { mockMf.managedFiles } returns emptyMap()
        val mockAnalyzer = mockk<DependencyAnalyzer> {
            every { analyzeDependencies(any(), any(), any(), any(), any()) } returns AnalyzeResult(result, mockMf)
            every { computeDepHash(any<Path>(), any()) } returns "hash-cancel"
        }
        val mockDownloader = mockk<DependencySourcesDownloader>(relaxed = true) {
            coEvery { downloadSources(any(), any()) } coAnswers { awaitCancellation() }
        }
        val env = SourcesMcpEnvironment(tempDir)
        val service = SourcesViewService(
            dependencyAnalyzer = mockAnalyzer,
            downloader = mockDownloader,
            env = env,
        )
        val projectDir = tempDir.resolve("cancel-project").also { it.createDirectories() }

        val syncJob = async(testDispatcher) { service.sync(projectDir) }
        testScheduler.advanceUntilIdle()
        syncJob.cancel()
        val thrown = runCatching { syncJob.await() }.exceptionOrNull()

        // Invariant #25: cancellation must propagate through the sync pipeline, not be swallowed.
        assertTrue(thrown is CancellationException, "Cancellation must propagate, got $thrown")
        assertTrue(service.syncMutexKeysSnapshot().isEmpty(), "Sync-mutex registry must be cleaned after cancellation")
    }
}
