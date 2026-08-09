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
import org.ossreviewtoolkit.model.Identifier
import org.ossreviewtoolkit.model.Package
import org.ossreviewtoolkit.model.RemoteArtifact
import org.ossreviewtoolkit.model.RootDependencyIndex
import org.ossreviewtoolkit.model.VcsInfo
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class BuildProvenanceIntegrationTest {

    @TempDir
    lateinit var tempDir: Path

    private fun makePkg(name: String, type: String = "Maven") = Package(id = Identifier(type, "com.example", name, "1.0.0"), declaredLicenses = emptySet(), description = "desc", homepageUrl = "", binaryArtifact = RemoteArtifact.EMPTY, sourceArtifact = RemoteArtifact.EMPTY, vcs = VcsInfo.EMPTY)

    private fun makeResult(vararg pkgs: Package): AnalyzerResult {
        val pkgIds = pkgs.map { it.id }
        return AnalyzerResult(
            projects = emptySet(),
            packages = pkgs.toSet(),
            dependencyGraphs = mapOf(
                "Maven" to DependencyGraph(
                    packages = pkgIds,
                    scopes = mapOf(
                        DependencyGraph.qualifyScope(Identifier("Maven", "com.example", "root", "1.0"), "compile") to pkgIds.indices.map { RootDependencyIndex(root = it, fragment = 0) }
                    ),
                    nodes = pkgIds.mapIndexed { i, _ -> org.ossreviewtoolkit.model.DependencyGraphNode(pkg = i, fragment = 0) },
                    edges = emptySet()
                )
            )
        )
    }

    @Test
    fun includeBuildProvenanceFalseExcludesSupplements() = runTest {
        val primary = makePkg("primary-lib")
        val result = makeResult(primary)
        val mf = mockk<Analyzer.ManagedFileInfo>(); every { mf.managedFiles } returns emptyMap()
        val analyzer = mockk<DependencyAnalyzer>()
        every { analyzer.analyzeDependencies(any(), any(), any()) } returns AnalyzeResult(result, mf)
        every { analyzer.computeDepHash(any<Path>(), any()) } returns "hash1"
        val downloader = mockk<DependencySourcesDownloader>(relaxed = true) { coEvery { downloadSources(any(), any()) } returns tempDir.resolve("cas").also { it.createDirectories(); it.resolve("f").writeText("") } }
        val env = SourcesMcpEnvironment(tempDir.resolve("home1"))
        val svc = SourcesViewService(analyzer, downloader, env)
        val projectDir = tempDir.resolve("proj1").also { it.createDirectories() }
        val view = svc.sync(projectDir, options = DependencyRequestOptions(includeBuildProvenance = false))
        assertFalse(view.manifest.hasSupplementary)
        assertTrue(view.manifest.dependencies.none { it.isSupplementary })
        assertEquals(1, view.manifest.dependencies.size)
    }

    @Test
    fun includeBuildProvenanceTrueIncludesSupplements() = runTest {
        val primary = makePkg("primary-lib")
        val result = makeResult(primary)
        val mf = mockk<Analyzer.ManagedFileInfo>(); every { mf.managedFiles } returns emptyMap()
        val analyzer = mockk<DependencyAnalyzer>()
        every { analyzer.analyzeDependencies(any(), any(), any()) } returns AnalyzeResult(result, mf)
        every { analyzer.computeDepHash(any<Path>(), any()) } returns "hash2"
        val downloader = mockk<DependencySourcesDownloader>(relaxed = true) { coEvery { downloadSources(any(), any()) } returns tempDir.resolve("cas2").also { it.createDirectories(); it.resolve("f").writeText("") } }
        val env = SourcesMcpEnvironment(tempDir.resolve("home2"))
        val projectDir = tempDir.resolve("proj2").also { it.createDirectories() }
        projectDir.resolve("build.gradle").writeText("plugins { id(\"my.plugin\") version \"1.0\" }")
        val svc = SourcesViewService(analyzer, downloader, env)
        val view = svc.sync(projectDir, options = DependencyRequestOptions(includeBuildProvenance = true))
        assertTrue(view.manifest.dependencies.any { it.isSupplementary })
        assertTrue(view.manifest.hasSupplementary)
        assertTrue(view.manifest.dependencies.size >= 2)
    }

    @Test
    fun syntheticScopeFilteringExactMatch() = runTest {
        val filter = ScopeFilterService()
        assertTrue(filter.matchesScopeFilter("build:gradlePlugins", "build:gradlePlugins"))
        assertFalse(filter.matchesScopeFilter("build:gradlePlugins", "gradlePlugins"))
    }
}