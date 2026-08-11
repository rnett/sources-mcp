package dev.rnett.sources.mcp

import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.ossreviewtoolkit.analyzer.Analyzer
import org.ossreviewtoolkit.model.AnalyzerResult
import org.ossreviewtoolkit.model.DependencyGraph
import org.ossreviewtoolkit.model.DependencyGraphNode
import org.ossreviewtoolkit.model.Identifier
import org.ossreviewtoolkit.model.Package
import org.ossreviewtoolkit.model.RemoteArtifact
import org.ossreviewtoolkit.model.RootDependencyIndex
import org.ossreviewtoolkit.model.VcsInfo
import java.nio.file.Path
import java.time.Clock
import java.time.Duration
import java.util.concurrent.atomic.AtomicInteger
import kotlin.io.path.createDirectories
import kotlin.io.path.deleteRecursively
import kotlin.io.path.exists
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(kotlin.io.path.ExperimentalPathApi::class)
class CasGarbageCollectionIntegrationTest {
    @TempDir
    lateinit var tempDir: Path

    @Test
    fun testSyncCollectAndResyncLifecycle() = runTest {
        val env = SourcesMcpEnvironment(tempDir.resolve("home"))
        val project = tempDir.resolve("project").also { it.createDirectories() }
        val pkg = packageFixture()
        val analyzer = mockk<DependencyAnalyzer>()
        val downloader = mockk<DependencySourcesDownloader>()
        val managedFiles = mockk<Analyzer.ManagedFileInfo>()
        every { managedFiles.managedFiles } returns emptyMap()
        every { analyzer.analyzeDependencies(any(), any(), any(), any(), any()) } returns
            AnalyzeResult(analyzerResult(pkg), managedFiles)
        every { analyzer.computeDepHash(project, any()) } returns "integration-hash"

        val downloads = AtomicInteger()
        val casEntry = env.casDir.resolve("norm-v1-integration-entry")
        coEvery { downloader.downloadSources(pkg, forceRedownload = any()) } answers {
            downloads.incrementAndGet()
            casEntry.createDirectories()
            casEntry.resolve("Source.kt").writeText("class Source")
            casEntry
        }

        val service = SourcesViewService(analyzer, downloader, env)
        val collector = CasGarbageCollector(
            env = env,
            enabled = true,
            minEntryAge = Duration.ZERO,
            clock = Clock.systemUTC(),
        )

        val firstView = service.sync(project)
        assertTrue(casEntry.exists())
        assertEquals("norm-v1-integration-entry", firstView.manifest.dependencies.single().casKey)
        assertEquals(CasGcStatus.RAN, collector.collectGarbage().status)
        assertTrue(casEntry.exists(), "live manifest must protect the CAS entry")

        firstView.baseDir.deleteRecursively()
        val collected = collector.collectGarbage()
        assertEquals(1, collected.deletedEntries)
        assertFalse(casEntry.exists())

        val secondView = service.sync(project)
        assertTrue(secondView.sourcesDir.resolve("Maven/example/integration/1.0/Source.kt").exists())
        assertTrue(casEntry.exists())
        assertEquals(2, downloads.get(), "re-sync must re-download a reclaimed entry")
    }

    private fun packageFixture() = Package(
        id = Identifier("Maven", "example", "integration", "1.0"),
        declaredLicenses = emptySet(),
        description = "integration fixture",
        homepageUrl = "https://example.com",
        binaryArtifact = RemoteArtifact.EMPTY,
        sourceArtifact = RemoteArtifact.EMPTY,
        vcs = VcsInfo.EMPTY,
    )

    private fun analyzerResult(pkg: Package): AnalyzerResult {
        val projectId = Identifier("Maven", "example", "root", "1.0")
        val graph = DependencyGraph(
            packages = listOf(pkg.id),
            scopes = mapOf(
                DependencyGraph.qualifyScope(projectId, "compile") to
                    listOf(RootDependencyIndex(root = 0, fragment = 0))
            ),
            nodes = listOf(DependencyGraphNode(pkg = 0, fragment = 0)),
            edges = emptySet(),
        )
        return AnalyzerResult(
            projects = emptySet(),
            packages = setOf(pkg),
            dependencyGraphs = mapOf("Maven" to graph),
        )
    }
}
