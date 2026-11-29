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
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class SourcesViewServiceKmpIntegrationTest {

    @TempDir
    lateinit var tempDir: Path

    @Test
    fun testSyncExcludesDuplicatePlatformFileAndRetainsUniqueFiles() = runTest {
        val common = makePackage("library")
        val platform = makePackage("library-jvm")
        val analyzer = mockk<DependencyAnalyzer>()
        val downloader = mockk<DependencySourcesDownloader>()
        val managedFiles = mockk<Analyzer.ManagedFileInfo>()
        every { managedFiles.managedFiles } returns emptyMap()
        every { analyzer.analyzeDependencies(any(), any(), any(), any(), any()) } returns AnalyzeResult(
            result = makeAnalyzerResult(common, platform),
            managedFiles = managedFiles,
        )
        every { analyzer.computeDepHash(tempDir, managedFiles) } returns "kmp-dependencies"

        val env = SourcesMcpEnvironment(tempDir.resolve("sources-mcp-home"))
        val commonCas = env.casDir.resolve("common-cas").also { it.createDirectories() }
        val platformCas = env.casDir.resolve("platform-cas").also { it.createDirectories() }
        commonCas.resolve("common/Foo.kt").also { it.parent.createDirectories() }.writeText("shared source")
        commonCas.resolve("common/CommonOnly.kt").writeText("common only")
        platformCas.resolve("jvm/Foo.kt").also { it.parent.createDirectories() }.writeText("shared source")
        platformCas.resolve("jvm/JvmOnly.kt").writeText("jvm only")
        coEvery { downloader.downloadSources(common, forceRedownload = any()) } returns commonCas
        coEvery { downloader.downloadSources(platform, forceRedownload = any()) } returns platformCas

        val view = SourcesViewService(analyzer, downloader, env).sync(tempDir)
        val commonView = view.sourcesDir.resolve("Maven/org.example/library/1.0.0")
        val platformView = view.sourcesDir.resolve("Maven/org.example/library-jvm/1.0.0")

        assertTrue(commonView.resolve("common/Foo.kt").exists())
        assertFalse(platformView.resolve("jvm/Foo.kt").exists())
        assertEquals("jvm only", platformView.resolve("jvm/JvmOnly.kt").readText())
        assertTrue(platformCas.resolve("jvm/Foo.kt").exists(), "Deduplication must not mutate the CAS")

        val duplicateCandidates = listOf(
            commonView.resolve("common/Foo.kt"),
            platformView.resolve("jvm/Foo.kt"),
        )
        val sharedCopies = duplicateCandidates.count { it.exists() && it.readText() == "shared source" }
        assertEquals(1, sharedCopies, "The duplicate source should appear once in the assembled view")

        val platformManifest = view.manifest.dependencies.single { it.id == platform.id.toCoordinates() }
        val dedup = assertNotNull(platformManifest.dedup)
        assertEquals(setOf("jvm/Foo.kt"), dedup.excludedFiles)
        assertTrue(dedup.renamedFiles.isEmpty())
    }

    private fun makePackage(name: String): Package = Package(
        id = Identifier("Maven", "org.example", name, "1.0.0"),
        declaredLicenses = emptySet(),
        description = "KMP integration fixture",
        homepageUrl = "https://example.org",
        binaryArtifact = RemoteArtifact.EMPTY,
        sourceArtifact = RemoteArtifact.EMPTY,
        vcs = VcsInfo.EMPTY,
    )

    private fun makeAnalyzerResult(vararg packages: Package): AnalyzerResult {
        val packageIds = packages.map { it.id }
        val nodes = packageIds.mapIndexed { index, _ ->
            DependencyGraphNode(pkg = index, fragment = 0)
        }
        val projectId = Identifier("Maven", "org.example", "fixture", "1.0.0")
        val scope = DependencyGraph.qualifyScope(projectId, "compile")
        val roots = packageIds.indices.map { RootDependencyIndex(root = it, fragment = 0) }
        return AnalyzerResult(
            projects = emptySet(),
            packages = packages.toSet(),
            dependencyGraphs = mapOf(
                "Maven" to DependencyGraph(
                    packages = packageIds,
                    scopes = mapOf(scope to roots),
                    nodes = nodes,
                    edges = emptySet(),
                ),
            ),
        )
    }
}
