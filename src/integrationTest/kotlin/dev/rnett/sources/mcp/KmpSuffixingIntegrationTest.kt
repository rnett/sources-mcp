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
import java.nio.file.FileVisitOption
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class KmpSuffixingIntegrationTest {

    @TempDir
    lateinit var tempDir: Path

    @Test
    fun `JVM collisions are suffixed while unique paths and common files coexist`() = runTest {
        val commonFiles = mapOf(
            "src/Actuals.kt" to "common actuals",
            "src/README" to "common readme",
            "src/my.utils.file.Data.kt" to "common data",
            "src/Shared.kt" to "identical source",
        )
        val platformFiles = mapOf(
            "src/Actuals.kt" to "jvm actuals",
            "src/README" to "jvm readme",
            "src/my.utils.file.Data.kt" to "jvm data",
            "src/Shared.kt" to "identical source",
            "src/platform/JvmOnly.kt" to "jvm only",
        )

        val fixture = syncFixture(
            commonName = "library",
            platformName = "library-jvm",
            commonFiles = commonFiles,
            platformFiles = platformFiles,
        )

        val expectedTree = mapOf(
            "Maven/org.example/library/1.0.0/src/Actuals.kt" to "common actuals",
            "Maven/org.example/library/1.0.0/src/README" to "common readme",
            "Maven/org.example/library/1.0.0/src/my.utils.file.Data.kt" to "common data",
            "Maven/org.example/library/1.0.0/src/Shared.kt" to "identical source",
            "Maven/org.example/library-jvm/1.0.0/src/Actuals.jvm.kt" to "jvm actuals",
            "Maven/org.example/library-jvm/1.0.0/src/README.jvm" to "jvm readme",
            "Maven/org.example/library-jvm/1.0.0/src/my.utils.file.Data.jvm.kt" to "jvm data",
            "Maven/org.example/library-jvm/1.0.0/src/platform/JvmOnly.kt" to "jvm only",
        )
        assertEquals(expectedTree, listFileContents(fixture.view.sourcesDir))

        val platformView = fixture.view.sourcesDir.resolve("Maven/org.example/library-jvm/1.0.0")
        assertFalse(platformView.resolve("src/Actuals.kt").exists())
        assertFalse(platformView.resolve("src/Shared.kt").exists())
        assertTrue(fixture.platformCas.resolve("src/Actuals.kt").exists(), "Suffixing must not mutate the CAS")
        assertTrue(fixture.platformCas.resolve("src/Shared.kt").exists(), "Exclusion must not mutate the CAS")

        val platformManifest = fixture.view.manifest.dependencies.single { it.name == "library-jvm" }
        assertEquals(
            mapOf(
                "src/Actuals.kt" to "src/Actuals.jvm.kt",
                "src/README" to "src/README.jvm",
                "src/my.utils.file.Data.kt" to "src/my.utils.file.Data.jvm.kt",
            ),
            platformManifest.dedup?.renamedFiles,
        )
    }

    @Test
    fun `hyphenated platform labels are preserved in suffixed names`() = runTest {
        val fixture = syncFixture(
            commonName = "library",
            platformName = "library-ios-arm64",
            commonFiles = mapOf("src/Native.kt" to "common native"),
            platformFiles = mapOf("src/Native.kt" to "ios native"),
        )

        val platformView = fixture.view.sourcesDir.resolve("Maven/org.example/library-ios-arm64/1.0.0")
        assertEquals("ios native", platformView.resolve("src/Native.ios-arm64.kt").readText())
        assertFalse(platformView.resolve("src/Native.kt").exists())
        assertEquals(
            mapOf("src/Native.kt" to "src/Native.ios-arm64.kt"),
            fixture.view.manifest.dependencies.single { it.name == "library-ios-arm64" }.dedup?.renamedFiles,
        )
    }

    private suspend fun syncFixture(
        commonName: String,
        platformName: String,
        commonFiles: Map<String, String>,
        platformFiles: Map<String, String>,
    ): SyncedFixture {
        val common = makePackage(commonName)
        val platform = makePackage(platformName)
        val analyzer = mockk<DependencyAnalyzer>()
        val downloader = mockk<DependencySourcesDownloader>()
        val managedFiles = mockk<Analyzer.ManagedFileInfo>()
        every { managedFiles.managedFiles } returns emptyMap()
        every { analyzer.analyzeDependencies(any(), any(), any(), any(), any()) } returns AnalyzeResult(
            result = makeAnalyzerResult(common, platform),
            managedFiles = managedFiles,
        )
        every { analyzer.computeDepHash(tempDir, managedFiles) } returns "kmp-suffixing-dependencies"

        val env = SourcesMcpEnvironment(tempDir.resolve("sources-mcp-home"))
        val commonCas = env.casDir.resolve("common-cas").also { it.createDirectories() }
        val platformCas = env.casDir.resolve("platform-cas").also { it.createDirectories() }
        writeFiles(commonCas, commonFiles)
        writeFiles(platformCas, platformFiles)
        coEvery { downloader.downloadSources(common, forceRedownload = any()) } returns commonCas
        coEvery { downloader.downloadSources(platform, forceRedownload = any()) } returns platformCas

        val view = SourcesViewService(analyzer, downloader, env).sync(tempDir)
        return SyncedFixture(view, platformCas)
    }

    private fun writeFiles(root: Path, files: Map<String, String>) {
        files.forEach { (relativePath, content) ->
            root.resolve(relativePath).also { it.parent.createDirectories() }.writeText(content)
        }
    }

    private fun listFileContents(root: Path): Map<String, String> =
        Files.walk(root, FileVisitOption.FOLLOW_LINKS).use { paths ->
            paths.filter(Files::isRegularFile)
                .iterator()
                .asSequence()
                .associate { file ->
                    root.relativize(file).toString().replace('\\', '/') to file.readText()
                }
                .toSortedMap()
        }

    private fun makePackage(name: String): Package = Package(
        id = Identifier("Maven", "org.example", name, "1.0.0"),
        declaredLicenses = emptySet(),
        description = "KMP suffixing fixture",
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

    private data class SyncedFixture(
        val view: SessionView,
        val platformCas: Path,
    )
}
