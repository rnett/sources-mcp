package dev.rnett.sources.mcp

import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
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
import java.util.concurrent.atomic.AtomicInteger
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame

class KmpConcurrencyHardeningTest {
    @TempDir
    lateinit var tempDir: Path

    @Test
    fun `cache rejects non-positive maximum sizes`() {
        assertFailsWith<IllegalArgumentException> { BoundedLruCache<String, String>(0) }
        assertFailsWith<IllegalArgumentException> { BoundedLruCache<String, String>(-1) }
    }

    @Test
    fun `concurrent sync calls compute a KMP pair once and share the completed view`() = runTest {
        val fixture = serviceFixture()

        val views = List(MAX_CONCURRENT_SYNCS) {
            async { fixture.service.sync(fixture.projectDir) }
        }.awaitAll()

        assertEquals(1, fixture.calculator.calculationCount.get(), "A shared KMP pair must be computed once")
        views.forEach { view -> assertSame(views.first(), view, "Concurrent callers must receive the cached session view") }

        val platformView = views.first().sourcesDir.resolve("Maven/org.example/library-jvm/1.0.0")
        assertEquals(false, platformView.resolve("jvm/Shared.kt").exists(), "Duplicate platform source must be excluded")
        assertEquals(
            setOf("jvm/Shared.kt"),
            views.first().manifest.dependencies.single { it.name == "library-jvm" }.dedup?.excludedFiles,
        )
    }

    @Test
    fun `cancellation from pair calculation propagates through sync`() = runTest {
        val cancellation = CancellationException("cancel pair calculation")
        val fixture = serviceFixture(calculatorFailure = cancellation)

        val thrown = assertFailsWith<CancellationException> {
            fixture.service.sync(fixture.projectDir)
        }

        assertEquals(cancellation.message, thrown.message)
        assertEquals(1, fixture.calculator.calculationCount.get())
    }

    private fun serviceFixture(calculatorFailure: Exception? = null): ServiceFixture {
        val common = makePackage("library")
        val platform = makePackage("library-jvm")
        val analyzer = mockk<DependencyAnalyzer>()
        val downloader = mockk<DependencySourcesDownloader>()
        val managedFiles = mockk<Analyzer.ManagedFileInfo>()
        every { managedFiles.managedFiles } returns emptyMap()

        val projectDir = tempDir.resolve("project-${calculatorFailure != null}").also { it.createDirectories() }
        every { analyzer.analyzeDependencies(any(), any(), any(), any(), any()) } returns AnalyzeResult(
            result = makeAnalyzerResult(common, platform),
            managedFiles = managedFiles,
        )
        every { analyzer.computeDepHash(projectDir, managedFiles) } returns "kmp-hardening"

        val env = SourcesMcpEnvironment(tempDir.resolve("home-${calculatorFailure != null}"))
        val commonCas = env.casDir.resolve("common-cas").also { it.createDirectories() }
        val platformCas = env.casDir.resolve("platform-cas").also { it.createDirectories() }
        commonCas.resolve("common/Shared.kt").also { it.parent.createDirectories() }.writeText("shared")
        platformCas.resolve("jvm/Shared.kt").also { it.parent.createDirectories() }.writeText("shared")
        coEvery { downloader.downloadSources(common, forceRedownload = any()) } returns commonCas
        coEvery { downloader.downloadSources(platform, forceRedownload = any()) } returns platformCas

        val calculator = TrackingCalculator(calculatorFailure)
        val service = SourcesViewService(
            dependencyAnalyzer = analyzer,
            downloader = downloader,
            env = env,
            contentDedupCalculator = calculator,
        )
        return ServiceFixture(projectDir, service, calculator)
    }

    private class TrackingCalculator(
        private val failure: Exception?,
    ) : ContentDedupCalculator(BoundedLruCache()) {
        val calculationCount = AtomicInteger()

        override suspend fun calculate(
            common: ViewDependency,
            platform: ViewDependency,
            platformLabel: String,
            commonCasDir: Path,
            platformCasDir: Path,
        ): DedupResult {
            calculationCount.incrementAndGet()
            failure?.let { throw it }
            return super.calculate(common, platform, platformLabel, commonCasDir, platformCasDir)
        }
    }

    private data class ServiceFixture(
        val projectDir: Path,
        val service: SourcesViewService,
        val calculator: TrackingCalculator,
    )

    private fun makePackage(name: String): Package = Package(
        id = Identifier("Maven", "org.example", name, "1.0.0"),
        declaredLicenses = emptySet(),
        description = "KMP concurrency fixture",
        homepageUrl = "https://example.org",
        binaryArtifact = RemoteArtifact.EMPTY,
        sourceArtifact = RemoteArtifact.EMPTY,
        vcs = VcsInfo.EMPTY,
    )

    private fun makeAnalyzerResult(vararg packages: Package): AnalyzerResult {
        val packageIds = packages.map { it.id }
        val projectId = Identifier("Maven", "org.example", "fixture", "1.0.0")
        val scope = DependencyGraph.qualifyScope(projectId, "compile")
        return AnalyzerResult(
            projects = emptySet(),
            packages = packages.toSet(),
            dependencyGraphs = mapOf(
                "Maven" to DependencyGraph(
                    packages = packageIds,
                    scopes = mapOf(
                        scope to packageIds.indices.map { RootDependencyIndex(root = it, fragment = 0) },
                    ),
                    nodes = packageIds.indices.map { DependencyGraphNode(pkg = it, fragment = 0) },
                    edges = emptySet(),
                ),
            ),
        )
    }

    private companion object {
        const val MAX_CONCURRENT_SYNCS = 4
    }
}
