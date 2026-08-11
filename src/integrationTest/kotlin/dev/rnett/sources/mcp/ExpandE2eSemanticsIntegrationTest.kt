package dev.rnett.sources.mcp

import dev.rnett.sources.mcp.normalization.ExtractionFlatteningStep
import dev.rnett.sources.mcp.normalization.PipelineNormalizationService
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.ossreviewtoolkit.analyzer.Analyzer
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
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

private fun makePkg(name: String): Package = Package(
    id = Identifier("Maven", "org.example", name, "1.0.0"),
    declaredLicenses = emptySet(),
    description = "",
    homepageUrl = "https://example.org",
    binaryArtifact = RemoteArtifact.EMPTY,
    sourceArtifact = RemoteArtifact.EMPTY,
    vcs = VcsInfo.EMPTY,
)

private fun makeAnalyzerResultForTest(vararg packages: Package): org.ossreviewtoolkit.model.AnalyzerResult {
    val packageIds = packages.map { it.id }
    val projectId = Identifier("Maven", "org.example", "fixture", "1.0.0")
    val scope = DependencyGraph.qualifyScope(projectId, "compile")
    return org.ossreviewtoolkit.model.AnalyzerResult(
        projects = emptySet(),
        packages = packages.toSet(),
        dependencyGraphs = mapOf(
            "Maven" to DependencyGraph(
                packages = packageIds,
                scopes = mapOf(scope to packageIds.indices.map { RootDependencyIndex(root = it, fragment = 0) }),
                nodes = packageIds.indices.map { org.ossreviewtoolkit.model.DependencyGraphNode(pkg = it, fragment = 0) },
                edges = emptySet(),
            ),
        ),
    )
}

class ExpandE2eSemanticsIntegrationTest {
    @TempDir
    lateinit var tempDir: Path
    @TempDir
    lateinit var homeDir: Path

    @Test
    fun supplementaryBuildDependenciesGradleAndMaven() = runTest {
        val projectRoot = tempDir.resolve("supplementary-r1")
        projectRoot.createDirectories()
        projectRoot.resolve("settings.gradle").writeText("rootProject.name = 'supplementary-root'")
        projectRoot.resolve("build.gradle").writeText("plugins {\n    id 'java'\n    id 'org.jetbrains.kotlin.jvm' version '1.9.22' apply false\n}\nrepositories { mavenCentral() }\n")
        projectRoot.resolve("pom.xml").writeText("<project><modelVersion>4.0.0</modelVersion><groupId>dev.rnett</groupId><artifactId>test-maven-ext</artifactId><version>1.0.0</version><build><extensions><extension><groupId>org.apache.maven.wagon</groupId><artifactId>wagon-ssh</artifactId><version>3.5.3</version></extension></extensions></build></project>")
        val env = SourcesMcpEnvironment(homeDir.resolve("home-r1"))
        val service = SourcesViewService(
            dependencyAnalyzer = DependencyAnalyzer(DependencyCacheService(env)),
            downloader = DependencySourcesDownloader(env = env, normalizationPipeline = PipelineNormalizationService(ExtractionFlatteningStep())),
            env = env,
        )
        val view = service.sync(projectRoot)
        assertNotNull(view.manifest)
        assertTrue(view.manifest.sessionId.isNotBlank())
        view.manifest.dependencies.filter { it.isSupplementary }.forEach { dep -> assertTrue(dep.id.isNotBlank()) }
    }

    @Test
    fun directVsTransitiveClassification() = runTest {
        val projectRoot = tempDir.resolve("direct-transitive-r2")
        testProject(projectRoot) {
            gradle {
                buildScript("plugins { id 'java' }\nrepositories { mavenCentral() }\ndependencies {\n    implementation 'org.slf4j:slf4j-api:1.7.32'\n}\n")
            }
        }
        val env = SourcesMcpEnvironment(homeDir.resolve("home-r2"))
        val analyzer = DependencyAnalyzer(DependencyCacheService(env))
        val result = analyzer.analyzeDependencies(projectRoot)
        assertNotNull(result)
        assertTrue(result.result.projects.isNotEmpty())
        assertTrue(result.result.packages.any { it.id.name == "slf4j-api" }, "got ${result.result.packages.map { it.id }}")
        val view = SourcesViewService(
            dependencyAnalyzer = DependencyAnalyzer(DependencyCacheService(env)),
            downloader = DependencySourcesDownloader(env = env, normalizationPipeline = PipelineNormalizationService(ExtractionFlatteningStep())),
            env = env,
        ).sync(projectRoot)
        assertTrue(view.manifest.dependencies.isNotEmpty())
        assertTrue(view.manifest.dependencies.any { !it.isSupplementary })
    }

    @Test
    fun truncationAt200Boundary() = runTest {
        val projectRoot = tempDir.resolve("truncation-r3")
        projectRoot.createDirectories()
        val env = SourcesMcpEnvironment(homeDir.resolve("home-r3"))
        val fakePackages = (1..201).map { makePkg("dep-$it") }
        val analyzer = mockk<DependencyAnalyzer>()
        val managedFiles = mockk<Analyzer.ManagedFileInfo>()
        every { managedFiles.managedFiles } returns emptyMap()
        coEvery { analyzer.analyzeDependencies(any(), any(), any(), any(), any()) } returns AnalyzeResult(
            result = makeAnalyzerResultForTest(*fakePackages.toTypedArray()),
            managedFiles = managedFiles,
        )
        every { analyzer.computeDepHash(any(), any()) } returns "hash-truncation"
        val downloader = mockk<DependencySourcesDownloader>()
        fakePackages.forEach { pkg ->
            val casDir = env.casDir.resolve(pkg.id.name + "-cas").also { it.createDirectories() }
            casDir.resolve("README.txt").writeText("source for ${pkg.id.name}")
            coEvery { downloader.downloadSources(pkg, any()) } returns casDir
        }
        val service = SourcesViewService(dependencyAnalyzer = analyzer, downloader = downloader, env = env)
        val view = service.sync(projectRoot)
        assertEquals(201, view.manifest.dependencies.size)
        val tools = ReadSourcesTools(service)
        val renderMethod = ReadSourcesTools::class.java.getDeclaredMethod("render", SessionView::class.java)
        renderMethod.isAccessible = true
        val rendered = renderMethod.invoke(tools, view) as String
        assertTrue(rendered.contains("(+1 more;"), "must contain truncation marker, got: $rendered")
        assertTrue(rendered.contains("dependencyCount: 201"))
        val depLines = rendered.lines().count { it.startsWith("- ") && it.contains("org.example") }
        assertEquals(200, depLines)
    }

    @Test
    fun downloadParallelismEnforcedWithSemaphore() = runTest {
        val projectRoot = tempDir.resolve("parallelism-r4")
        projectRoot.createDirectories()
        val slowEnv = SourcesMcpEnvironment(homeDir.resolve("home-r4-slow"))
        val parallelism = 2
        val fakePackages = (1..6).map { makePkg("parallel-$it") }
        val analyzer = mockk<DependencyAnalyzer>()
        val managedFiles = mockk<Analyzer.ManagedFileInfo>()
        every { managedFiles.managedFiles } returns emptyMap()
        coEvery { analyzer.analyzeDependencies(any(), any(), any(), any(), any()) } returns AnalyzeResult(
            result = makeAnalyzerResultForTest(*fakePackages.toTypedArray()),
            managedFiles = managedFiles,
        )
        every { analyzer.computeDepHash(any(), any()) } returns "hash-r4"
        val current = AtomicInteger(0)
        val maxObserved = AtomicInteger(0)
        val downloader = mockk<DependencySourcesDownloader>()
        fakePackages.forEach { pkg ->
            coEvery { downloader.downloadSources(pkg, any()) } coAnswers {
                val c = current.incrementAndGet()
                maxObserved.updateAndGet { prev -> maxOf(prev, c) }
                delay(80)
                current.decrementAndGet()
                val dir = slowEnv.casDir.resolve(pkg.id.name + "-cas").also { it.createDirectories() }
                dir.resolve("src.txt").writeText("content")
                dir
            }
        }
        val svc = SourcesViewService(dependencyAnalyzer = analyzer, downloader = downloader, env = slowEnv, parallelism = parallelism)
        val view = svc.sync(projectRoot)
        assertNotNull(view)
        assertEquals(6, view.manifest.dependencies.size)
        assertTrue(maxObserved.get() <= parallelism, "max ${maxObserved.get()} must not exceed $parallelism")
        assertTrue(maxObserved.get() >= 2, "should have observed concurrency >1, got ${maxObserved.get()}")
    }
}
